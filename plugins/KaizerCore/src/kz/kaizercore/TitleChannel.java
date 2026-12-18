package kz.kaizercore;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.TitlePart;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * The one owner of a Bedrock player's title and subtitle.
 * <ul>
 *   <li>Title: the HUD data ({@link Hud}), one bank per send; a changed bank (or one due again) is queued and the
 *       queue sends one bank every {@code hud.bank-gap-ticks}, so each lands in its own store panel.</li>
 *   <li>Subtitle: the map ({@link HudMap}), only when it changed.</li>
 *   <li>Another plugin's title (seen with PacketEvents) pauses both until it has been on screen, so ours never
 *       replaces it; then the HUD banks and the map are sent again.</li>
 * </ul>
 * One task per player on the player's own scheduler (Paper and Folia).
 */
final class TitleChannel {

    /** extra HUD banks: "@kz1:" ... */
    private static final Pattern HUD_BANK = Pattern.compile("@kz\\d+:");
    /** our own title times (fade in, stay, fade out); a times packet with these is ours */
    private static final int FADE_IN = 0, STAY = 40, FADE_OUT = 0;
    /** Hidden title marker sent while a Bedrock Dynamic HUD menu is open so hud_screen.json hides the 9-slot hotbar. */
    static final String MENU_OPEN_MARK = Hud.PREFIX + "~menu";

    private final KaizerCorePlugin plugin;
    private final Hud hud;
    private final HudMap map;
    /** read from the netty thread (packet listener) too */
    private final Map<UUID, State> states = new ConcurrentHashMap<>();
    private volatile boolean stopped;
    private volatile int bankGapTicks = 2;
    private volatile boolean pauseForOtherTitles = true;
    private volatile long maxPauseMs = 10_000L;
    private volatile boolean logOtherTitles = true;

    private static final class State {
        ScheduledTask task;
        long tick;
        // HUD (player thread only)
        final Map<Integer, String> sent = new HashMap<>();
        final Map<Integer, Long> sentAt = new HashMap<>();
        final LinkedHashMap<Integer, String> queue = new LinkedHashMap<>();
        long nextBank;
        boolean hudOn;
        boolean wantHudCached;
        boolean wantMapCached;
        boolean forceCheck = true;
        volatile boolean menuHidden;
        // map (player thread only)
        String mapLast;
        long lastMapSig = Long.MIN_VALUE;
        boolean mapDue;
        // another plugin's title (netty thread writes)
        volatile long pausedUntil;
        volatile long titleMs = 5000;
        volatile boolean resend;
        boolean wasPaused;
        int[] stats = new int[3];   // titles, subtitles, pauses
    }

    TitleChannel(KaizerCorePlugin plugin, Hud hud, HudMap map) {
        this.plugin = plugin;
        this.hud = hud;
        this.map = map;
        reloadConfig();
    }

    void reloadConfig() {
        var c = plugin.getConfig();
        bankGapTicks = Math.max(1, c.getInt("hud.bank-gap-ticks", 2));
        pauseForOtherTitles = c.getBoolean("hud.pause-for-other-titles", true);
        maxPauseMs = Math.max(0L, c.getLong("hud.max-pause-ticks", 200L)) * 50L;
        logOtherTitles = c.getBoolean("hud.log-other-titles", true);
    }

    /* ───────────── players ───────────── */

    /** starts the player's task when they can get the HUD or the map (join, reload) */
    void join(Player p) {
        if (stopped || states.containsKey(p.getUniqueId())) return;
        if (!hud.shows(p) && !plugin.isBedrock(p)) return;
        State s = new State();
        states.put(p.getUniqueId(), s);
        s.task = Sched.entityRepeat(plugin, p, 1, () -> tick(p, s));
        if (CameraHook.available()) Watch.start(this);
    }

    void quit(UUID id) {
        State s = states.remove(id);
        if (s != null && s.task != null) s.task.cancel();
    }

    /**
     * After a respawn: the player's scheduled task may have ended with their old body (the map was turned off while
     * they were dead and nothing came back, not even with /kcore minimap). A new task sends everything again.
     */
    void restart(Player p) {
        State s = states.get(p.getUniqueId());
        if (s == null) { join(p); return; }
        if (s.task != null) s.task.cancel();
        s.resend = true;
        s.forceCheck = true;
        s.mapLast = null;
        s.lastMapSig = Long.MIN_VALUE;
        s.mapDue = true;
        s.task = Sched.entityRepeat(plugin, p, 1, () -> tick(p, s));
    }

    /** next tick sends everything again (respawn, world change, reload) */
    void refresh(Player p) {
        State s = states.get(p.getUniqueId());
        if (s != null) {
            s.resend = true;
            s.forceCheck = true;
            s.lastMapSig = Long.MIN_VALUE;
        }
    }

    void refreshAll() {
        reloadConfig();
        for (State s : states.values()) {
            s.resend = true;
            s.forceCheck = true;
            s.lastMapSig = Long.MIN_VALUE;
        }
    }

    /** Temporarily hides KaizerHUD, minimap & 9-slot hotbar while a Bedrock Dynamic HUD menu is open. */
    void setMenuHidden(Player p, boolean hidden) {
        if (p == null) return;
        State s = states.get(p.getUniqueId());
        if (s == null) return;
        if (s.menuHidden == hidden) return;
        s.menuHidden = hidden;
        if (hidden) {
            s.queue.clear();
            if (s.hudOn) {
                for (String o : hud.offPayloads()) sendTitle(p, o);
                s.hudOn = false;
                s.sent.clear();
                s.sentAt.clear();
            }
            sendTitle(p, MENU_OPEN_MARK);
            if (s.mapLast != null && !HudMap.OFF.equals(s.mapLast)) {
                sendSubtitle(p, HudMap.OFF);
                s.mapLast = HudMap.OFF;
            }
        } else {
            // Clear ~menu marker immediately so the 9-slot hotbar reappears with 0ms delay even when HUD is off
            sendTitle(p, Hud.PREFIX + "~off");
            s.resend = true;
            s.forceCheck = true;
            s.lastMapSig = Long.MIN_VALUE;
        }
    }

    /** /kzbos: send the change at once */
    void hudChanged(Player p) { refresh(p); }

    /** turns the HUD and the map off on every client (disable) */
    void stop() {
        stopped = true;
        Watch.stop();
        List<String> off = hud.offPayloads();
        for (Map.Entry<UUID, State> e : states.entrySet()) {
            State s = e.getValue();
            if (s.task != null) s.task.cancel();
            Player p = Bukkit.getPlayer(e.getKey());
            if (p == null || !p.isOnline()) continue;
            if (s.hudOn) for (String o : off) sendTitle(p, o);
            if (s.mapLast != null && !HudMap.OFF.equals(s.mapLast)) sendSubtitle(p, HudMap.OFF);
        }
        states.clear();
    }

    /** for /kcore hud status: [titles, subtitles, pauses], or null */
    int[] stats(Player p) {
        State s = states.get(p.getUniqueId());
        return s == null ? null : s.stats.clone();
    }

    /* ───────────── every tick, on the player's thread ───────────── */

    private void tick(Player p, State s) {
        if (stopped || !p.isOnline()) return;
        long t = ++s.tick;
        long now = System.currentTimeMillis();
        if (s.menuHidden) {
            s.wasPaused = true;
            if (t % 20 == 0) sendTitle(p, MENU_OPEN_MARK);
            return;
        }
        if (now < s.pausedUntil) {
            s.wasPaused = true;
            return;
        }
        if (s.wasPaused || s.resend) {
            // the other plugin's title is gone (or the client rebuilt its HUD): send everything again
            s.wasPaused = false;
            s.resend = false;
            s.forceCheck = true;
            s.sent.clear();
            s.sentAt.clear();
            s.queue.clear();
            if (!HudMap.OFF.equals(s.mapLast)) s.mapLast = null;
            s.lastMapSig = Long.MIN_VALUE;
        }

        boolean force = s.forceCheck;
        s.forceCheck = false;

        // HUD on the title: only re-check permissions / build payloads on update ticks (not all 20 ticks/sec)
        long hudInterval = hud.updateTicks();
        boolean hudTick = force || !s.hudOn || (t % hudInterval == 0);
        if (hudTick) {
            s.wantHudCached = hud.enabled() && hud.shows(p);
        }
        if (s.wantHudCached) {
            if (hudTick) {
                List<String> data = hud.payloads(p);
                long resend = hud.resendMillis();
                for (int i = 0; i < data.size(); i++) {
                    String d = data.get(i);
                    if (d == null) continue;
                    Long at = s.sentAt.get(i);
                    boolean changed = !d.equals(s.sent.get(i));
                    boolean due = resend > 0 && (at == null || now - at >= resend);
                    if (changed || due) s.queue.put(i, d);
                    else s.queue.remove(i);
                }
                s.hudOn = true;
            }
        } else if (s.hudOn) {
            s.queue.clear();
            List<String> off = hud.offPayloads();
            for (int i = 0; i < off.size(); i++) s.queue.put(i, off.get(i));
            s.hudOn = false;
        }
        boolean titleSent = false;
        if (!s.queue.isEmpty() && t >= s.nextBank) {
            titleSent = true;
            Iterator<Map.Entry<Integer, String>> it = s.queue.entrySet().iterator();
            Map.Entry<Integer, String> e = it.next();
            it.remove();
            sendTitle(p, e.getValue());
            s.sent.put(e.getKey(), e.getValue());
            s.sentAt.put(e.getKey(), now);
            s.nextBank = t + bankGapTicks;
            s.stats[0]++;
        }

        // map on the subtitle: only check permissions / compute map on interval ticks
        int mapInterval = map.settings().intervalTicks();
        boolean mapTick = force || s.mapLast == null || (t % mapInterval == 0);
        if (mapTick) {
            s.wantMapCached = map.whyNot(p) == null;
            if (s.wantMapCached) s.mapDue = true;
        }
        if (s.wantMapCached) {
            // never in the same tick as a HUD title: the client then redraws once per packet, not twice at once
            if (s.mapDue && !titleSent) {
                s.mapDue = false;
                long sig = mapSignature(p, now);
                if (sig != s.lastMapSig || s.mapLast == null) {
                    s.lastMapSig = sig;
                    String d = map.data(p);
                    if (!d.equals(s.mapLast)) {
                        s.mapLast = d;
                        sendSubtitle(p, d);
                        s.stats[1]++;
                    }
                }
            }
        } else if (s.mapLast != null && !HudMap.OFF.equals(s.mapLast)) {
            s.mapLast = HudMap.OFF;
            s.lastMapSig = Long.MIN_VALUE;
            sendSubtitle(p, HudMap.OFF);
        }
    }

    /** Lightweight dirty-check signature so stationary Bedrock players skip rebuilding the map string. */
    private long mapSignature(Player p, long now) {
        Location loc = p.getLocation();
        World w = p.getWorld();
        int step = map.step(), n = map.cells();
        double u = loc.getX() / step, v = loc.getZ() / step;
        int cellX = (int) Math.floor(u), cellZ = (int) Math.floor(v);
        int sx = Math.min(HudMap.SLIDE - 1, (int) Math.floor((u - cellX) * HudMap.SLIDE));
        int sz = Math.min(HudMap.SLIDE - 1, (int) Math.floor((v - cellZ) * HudMap.SLIDE));
        long sig = w.getUID().getMostSignificantBits();
        sig = sig * 31 + map.band(w, loc.getY());
        sig = sig * 31 + step;
        sig = sig * 31 + n;
        sig = sig * 31 + cellX;
        sig = sig * 31 + cellZ;
        sig = sig * 31 + (sx << 4 | sz);
        sig = sig * 31 + HudMap.direction(loc.getYaw());
        sig = sig * 31 + map.revision();
        sig = sig * 31 + (now / 2000L);
        return sig;
    }

    @SuppressWarnings("deprecation")
    private static void sendTitle(Player p, String data) {
        // the same call KaizerMultiBar used (no subtitle: the subtitle stays the map's); HUD packs are made for it
        p.sendTitle(data, null, FADE_IN, STAY, FADE_OUT);
    }

    private static void sendSubtitle(Player p, String data) {
        try { p.sendTitlePart(TitlePart.SUBTITLE, Component.text(data)); } catch (Throwable ignored) {}
    }

    /* ───────────── other plugins' titles (netty thread) ───────────── */

    private void onTitlePacket(UUID id, String kind, String plain, int fadeIn, int stay, int fadeOut) {
        State s = states.get(id);
        if (s == null || !pauseForOtherTitles) return;
        long maxMs = maxPauseMs;
        switch (kind) {
            case "times" -> {
                if (fadeIn == FADE_IN && stay == STAY && fadeOut == FADE_OUT) return;   // ours
                s.titleMs = Math.min(maxMs, (long) (fadeIn + stay + fadeOut) * 50L);
            }
            case "title" -> {
                if (plain == null || plain.isEmpty() || isHud(plain)) return;
                pause(s, id, "title", plain);
                // our map is still the subtitle and the pack hides the title panel while it is: blank it, so the
                // other plugin's title shows (the map stays on screen from the pack's store)
                if (s.mapLast != null && !HudMap.OFF.equals(s.mapLast)) {
                    Player p = Bukkit.getPlayer(id);
                    if (p != null) Sched.entity(plugin, p, () -> { if (p.isOnline()) sendSubtitle(p, ""); });
                }
            }
            case "subtitle" -> {
                if (plain == null || plain.isEmpty() || plain.startsWith(HudMap.MARK)) return;   // ours, or our blank one
                pause(s, id, "subtitle", plain);
            }
            case "clear" -> s.resend = true;   // a reset wipes our title and subtitle
            default -> { }
        }
    }

    private void pause(State s, UUID id, String kind, String plain) {
        s.pausedUntil = Math.max(s.pausedUntil, System.currentTimeMillis() + s.titleMs + 250);
        s.stats[2]++;
        note(kind, plain, s.titleMs);
    }

    private static boolean isHud(String plain) {
        return plain.contains(Hud.PREFIX) || HUD_BANK.matcher(plain).find();
    }

    /** console: which title paused the HUD (once per text) */
    private final Set<String> noted = ConcurrentHashMap.newKeySet();

    private void note(String kind, String plain, long ms) {
        if (!logOtherTitles) return;
        String head = plain.length() > 40 ? plain.substring(0, 40) + "..." : plain;
        if (noted.size() < 50 && noted.add(kind + head)) {
            plugin.getLogger().info("HUD paused " + (ms / 1000.0) + " s for another plugin's " + kind + ": \"" + head + "\"");
        }
    }

    /** Only this class touches PacketEvents (the plugin runs without it: then nothing is paused) */
    private static final class Watch {
        private static com.github.retrooper.packetevents.event.PacketListenerCommon listener;
        private static volatile TitleChannel owner;

        static synchronized void start(TitleChannel c) {
            owner = c;
            if (listener != null) return;
            try {
                listener = com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().registerListener(
                        new com.github.retrooper.packetevents.event.PacketListenerAbstract(
                                com.github.retrooper.packetevents.event.PacketListenerPriority.MONITOR) {
                            @Override
                            public void onPacketSend(com.github.retrooper.packetevents.event.PacketSendEvent e) {
                                TitleChannel ch = owner;
                                if (ch == null || e.isCancelled() || e.getUser() == null || e.getUser().getUUID() == null) return;
                                UUID id = e.getUser().getUUID();
                                if (!ch.states.containsKey(id)) return;
                                var type = e.getPacketType();
                                try {
                                    if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_TITLE_TEXT) {
                                        var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleText(e);
                                        ch.onTitlePacket(id, "title", plain(w.getTitle()), 0, 0, 0);
                                    } else if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_TITLE_SUBTITLE) {
                                        var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleSubtitle(e);
                                        ch.onTitlePacket(id, "subtitle", plain(w.getSubtitle()), 0, 0, 0);
                                    } else if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_TITLE_TIMES) {
                                        var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleTimes(e);
                                        ch.onTitlePacket(id, "times", null, w.getFadeInTicks(), w.getStayTicks(), w.getFadeOutTicks());
                                    } else if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.CLEAR_TITLES) {
                                        ch.onTitlePacket(id, "clear", null, 0, 0, 0);
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });
            } catch (Throwable t) {
                Bukkit.getLogger().warning("[KaizerCore] Could not watch other plugins' titles: " + t);
            }
        }

        static synchronized void stop() {
            owner = null;
            if (listener != null) {
                try { com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().unregisterListener(listener); } catch (Throwable ignored) {}
                listener = null;
            }
        }

        private static String plain(Component c) {
            return c == null ? "" : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c);
        }
    }
}
