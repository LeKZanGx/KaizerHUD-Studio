package kz.kaizercore;

import kz.kaizercore.api.event.MenuCloseEvent;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bedrock Dynamic HUD Menu engine.
 * <p>
 * Draws menu visuals dynamically on Bedrock {@code hud_screen.json} via per-player virtual
 * Adventure {@link BossBar} packets (prefix {@code KZH1}; inactive slots {@code KZH0}), while
 * an invisible {@code SimpleForm} click-catcher ({@code kz:bhud|}) unlocks the mouse cursor and
 * captures unlimited dynamic hitboxes + hover tooltips with 0% visual blink on every click and
 * page switch. Normal server/plugin bossbars remain untouched.
 */
final class BedrockHudMenus implements Listener {

    static final String WIRE_PREFIX = "KZH1";
    static final String WIRE_HIDDEN = "KZH0";
    static final String BTN_PREFIX = "KZB1";
    static final String FORM_PREFIX = "kz:bhud|";
    private static final double ORIGIN_SHIFT = 2000.0;
    private static final int MAX_HUD_SLOTS = 128;
    private static final double BEDROCK_MAX_W = 420.0;
    private static final double BEDROCK_MAX_H = 250.0;

    private record HitTarget(String kind, MenuDef.Element el, String op, String val,
                             double x, double y, double w, double h, String tooltip, boolean fastRearm) {}

    private static final class Session {
        final List<BossBar> bars;
        final List<String> lastFrames = new ArrayList<>();
        volatile MenuDef menu;          // null when running Phase 0 POC
        volatile boolean isPoc;
        int pocCount = 5;
        boolean pocAlert = true;
        int pocQuality = 1;
        String openDropdownId;
        volatile List<HitTarget> targets = List.of();
        volatile List<String> encodedButtons = List.of();
        final AtomicLong clickGen = new AtomicLong();
        volatile boolean pausedForInput;
        volatile Location openLoc;
        volatile long lastFastRearmMs;
        volatile long openedAtMs;
        volatile int openRetries;

        Session(List<BossBar> bars) {
            this.bars = bars;
        }
    }

    private final KaizerCorePlugin plugin;
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();

    BedrockHudMenus(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void register() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    boolean isOpen(Player p) {
        return p != null && sessions.containsKey(p.getUniqueId());
    }

    /** True if this menu page can be rendered via Bedrock Dynamic HUD. */
    boolean supports(MenuDef menu) {
        if (menu == null || !"mouse".equalsIgnoreCase(menu.javaMode)) return false;
        if (plugin.bedrock() == null || !plugin.bedrock().canSendForms()) return false;
        boolean hasSheet = menu.bedrockSheet != null && !menu.bedrockSheet.isEmpty();
        int estLayers = hasSheet ? 1 : 0;
        int conditionalCount = 0;
        for (MenuDef.Element e : menu.elements) {
            if (e.type == MenuDef.Type.MAP || e.type == MenuDef.Type.ROULETTE || e.type == MenuDef.Type.SCROLL_AREA) {
                return false;
            }
            if (hasSheet && e.bedrockBaked) continue;
            int cost;
            if (e.type == MenuDef.Type.BUTTON) {
                boolean bgLayer = !e.bedrockImage.isEmpty() && !(hasSheet && e.bedrockBakedBg);
                cost = (bgLayer ? 1 : 0) + (!e.label.isEmpty() ? 1 : 0);
            } else if (e.type == MenuDef.Type.INPUT) {
                cost = 2;
            } else {
                cost = 1;
            }
            if (e.visibility != null && !e.visibility.isEmpty()) conditionalCount += cost;
            else estLayers += cost;
        }
        return (estLayers + conditionalCount) > 0 && estLayers < MAX_HUD_SLOTS;
    }

    /** Formats a KZH1 bossbar wire string: KZH1 + kind(1) + x(6) + y(6) + w(6) + h(6) + payload. */
    static String encodeLayer(char kind, double x, double y, double w, double h, String payload) {
        double sx = Math.max(0.0, Math.min(9999.9, x + ORIGIN_SHIFT));
        double sy = Math.max(0.0, Math.min(9999.9, y + ORIGIN_SHIFT));
        double sw = Math.max(0.0, Math.min(9999.9, w));
        double sh = Math.max(0.0, Math.min(9999.9, h));
        return WIRE_PREFIX + kind
                + String.format(Locale.US, "%06.1f%06.1f%06.1f%06.1f", sx, sy, sw, sh)
                + (payload == null ? "" : payload);
    }

    /** Formats a KZB1 button wire string: KZB1 + x(6) + y(6) + w(6) + h(6) + tooltip. */
    static String encodeButton(double x, double y, double w, double h, String tooltip) {
        double sx = Math.max(0.0, Math.min(9999.9, x + ORIGIN_SHIFT));
        double sy = Math.max(0.0, Math.min(9999.9, y + ORIGIN_SHIFT));
        double sw = Math.max(0.0, Math.min(9999.9, w));
        double sh = Math.max(0.0, Math.min(9999.9, h));
        return BTN_PREFIX
                + String.format(Locale.US, "%06.1f%06.1f%06.1f%06.1f", sx, sy, sw, sh)
                + (tooltip == null ? "" : tooltip);
    }

    /* ───────────────────── Real MenuDef Rendering ───────────────────── */

    void open(Player p, MenuDef menu) {
        if (p == null || !p.isOnline() || menu == null) return;
        if (!plugin.fireOpenEvent(p, menu, true)) return;

        plugin.setBedrockMenu(p.getUniqueId(), menu.id);
        plugin.hudMap().openedMenu(p);
        if (plugin.channel() != null) plugin.channel().setMenuHidden(p, true);
        if (plugin.auctions() != null) plugin.auctions().invalidatePlayer(p.getUniqueId());

        Session existing = sessions.get(p.getUniqueId());
        boolean freshOpen = (existing == null);
        Session s = existing;
        if (s == null) {
            s = new Session(new ArrayList<>());
            sessions.put(p.getUniqueId(), s);
        }
        s.isPoc = false;
        s.menu = menu;
        s.openDropdownId = null;
        s.pausedForInput = false;
        s.openLoc = p.getLocation().clone();
        s.openedAtMs = System.currentTimeMillis();
        s.openRetries = 0;
        long openGen = s.clickGen.incrementAndGet();

        if (freshOpen) {
            // Delay fresh open by 5 ticks (250ms) so Bedrock Mobile chat_screen finishes closing before ModalFormRequest arrives
            Session fs = s;
            Sched.entityLater(plugin, p, 5, () -> {
                if (!p.isOnline() || sessions.get(p.getUniqueId()) != fs || fs.menu != menu || fs.clickGen.get() != openGen) return;
                fs.openLoc = p.getLocation().clone();
                fs.openedAtMs = System.currentTimeMillis();
                renderMenu(p, fs, true);
                Actions.playSound(p, menu.openSound);
            });
        } else {
            renderMenu(p, s, true);
            Actions.playSound(p, menu.openSound);
        }
    }

    /** Re-renders and re-sends the invisible click-catcher form (used when an action aborts opening a sub-form). */
    void rearm(Player p) {
        if (p == null || !p.isOnline()) return;
        Session s = sessions.get(p.getUniqueId());
        if (s == null || s.isPoc || s.menu == null) return;
        s.pausedForInput = false;
        s.openLoc = p.getLocation().clone();
        renderMenu(p, s, true);
    }

    void refresh(Player p) {
        if (p == null || !p.isOnline()) return;
        Session s = sessions.get(p.getUniqueId());
        if (s == null || s.isPoc || s.menu == null || s.pausedForInput) return;
        renderMenu(p, s, false);
    }

    void refreshAll() {
        if (sessions.isEmpty()) return;
        for (Map.Entry<UUID, Session> en : sessions.entrySet()) {
            Session s = en.getValue();
            if (s == null || s.isPoc || s.menu == null || s.pausedForInput) continue;
            Player p = Bukkit.getPlayer(en.getKey());
            if (p != null && p.isOnline()) {
                Sched.entity(plugin, p, () -> {
                    if (p.isOnline() && sessions.get(p.getUniqueId()) == s && !s.pausedForInput) {
                        renderMenu(p, s, false);
                    }
                });
            }
        }
    }

    void close(Player p) {
        if (p == null) return;
        Session s = sessions.remove(p.getUniqueId());
        if (s != null) {
            hideBars(p, s);
            if (plugin.channel() != null) plugin.channel().setMenuHidden(p, false);
        }
    }

    void closeAll() {
        for (Map.Entry<UUID, Session> en : sessions.entrySet()) {
            Player p = Bukkit.getPlayer(en.getKey());
            if (p != null && p.isOnline()) {
                hideBars(p, en.getValue());
                if (plugin.channel() != null) plugin.channel().setMenuHidden(p, false);
            }
        }
        sessions.clear();
    }

    private void hideBars(Player p, Session s) {
        for (BossBar bar : s.bars) {
            try { p.hideBossBar(bar); } catch (Throwable ignored) {}
        }
        s.bars.clear();
        s.lastFrames.clear();
    }

    private void blankBars(Session s) {
        Component hidden = Component.text(WIRE_HIDDEN);
        for (int i = 0; i < s.bars.size(); i++) {
            if (!WIRE_HIDDEN.equals(s.lastFrames.get(i))) {
                s.bars.get(i).name(hidden);
                s.lastFrames.set(i, WIRE_HIDDEN);
            }
        }
    }

    /** Diff-only BossBar sync: only sends UPDATE_TITLE for slots whose wire string actually changed. */
    private void applyFrames(Player p, Session s, List<String> frames) {
        int count = Math.min(frames.size(), MAX_HUD_SLOTS);
        for (int i = 0; i < count; i++) {
            String wire = frames.get(i);
            if (i < s.bars.size()) {
                if (!wire.equals(s.lastFrames.get(i))) {
                    s.bars.get(i).name(Component.text(wire));
                    s.lastFrames.set(i, wire);
                }
            } else {
                BossBar bar = BossBar.bossBar(Component.text(wire), 1.0f, BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
                s.bars.add(bar);
                s.lastFrames.add(wire);
                p.showBossBar(bar);
            }
        }
        Component hidden = Component.text(WIRE_HIDDEN);
        for (int i = count; i < s.bars.size(); i++) {
            if (!WIRE_HIDDEN.equals(s.lastFrames.get(i))) {
                s.bars.get(i).name(hidden);
                s.lastFrames.set(i, WIRE_HIDDEN);
            }
        }
    }

    private static double scaleOf(MenuDef m) {
        return Math.min(1.0, Math.min(BEDROCK_MAX_W / Math.max(1, m.width), BEDROCK_MAX_H / Math.max(1, m.height)));
    }

    private static boolean hasThinScript(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x0E00 && c <= 0x109F) return true;
        }
        return false;
    }

    private static char textKind(String align, double scale, String text) {
        String a = align == null ? "center" : align.trim().toLowerCase(Locale.ROOT);
        if (scale <= 0.85 && !hasThinScript(text)) return "left".equals(a) ? 't' : ("right".equals(a) ? 'r' : 'c');
        if (scale >= 1.2) return 'B';
        return "left".equals(a) ? 'T' : ("right".equals(a) ? 'R' : 'C');
    }

    private static double fontHeight(char kind) {
        return switch (kind) {
            case 't', 'c', 'r' -> 7.0;
            case 'B' -> 11.0;
            default -> 9.0;
        };
    }

    private static char nearestBedrockColor(String hex) {
        if (hex == null) return 'f';
        String clean = hex.trim();
        if (clean.startsWith("#")) clean = clean.substring(1);
        if (clean.length() != 6) return 'f';
        int rgb;
        try { rgb = Integer.parseInt(clean, 16); }
        catch (NumberFormatException ex) { return 'f'; }
        int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
        final char[] codes = {'0','1','2','3','4','5','6','7','8','9','a','b','c','d','e','f'};
        final int[][] pal = {
            {0,0,0},{0,0,170},{0,170,0},{0,170,170},{170,0,0},{170,0,170},{255,170,0},{170,170,170},
            {85,85,85},{85,85,255},{85,255,85},{85,255,255},{255,85,85},{255,85,255},{255,255,85},{255,255,255}
        };
        int bestIdx = 15, bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < pal.length; i++) {
            int dr = r - pal[i][0], dg = g - pal[i][1], db = b - pal[i][2];
            int d = dr * dr + dg * dg + db * db;
            if (d < bestDist) { bestDist = d; bestIdx = i; }
        }
        return codes[bestIdx];
    }

    private String styledText(Player p, String raw, String hexColor) {
        String resolved = plugin.resolveText(p, raw == null ? "" : raw);
        if (resolved.isEmpty()) return "";
        String hexOut = plugin.bedrockHex() != null ? plugin.bedrockHex().convertForHud(resolved) : null;
        String s = hexOut != null ? hexOut : Texts.section(resolved);
        if (s.isEmpty()) return "";
        // Always prefix with a § color code (even §f): Bedrock JSON UI's (#bossName - #hd)
        // coerces payloads starting with a digit or '-' (e.g. "1 / 1", "64", "-", "8 ชม. ที่แล้ว")
        // into numbers and blanks the label unless the string starts with a non-numeric char.
        if (s.charAt(0) != '\u00A7') {
            s = "\u00A7" + nearestBedrockColor(hexColor) + s;
        }
        return s;
    }

    void pauseForInput(Player p) {
        if (p == null) return;
        Session s = sessions.get(p.getUniqueId());
        if (s == null) return;
        s.openDropdownId = null;
        s.pausedForInput = true;
        s.clickGen.incrementAndGet();
        blankBars(s);
    }

    private String cleanTooltip(Player p, MenuDef.Element e) {
        if (e == null) return "";
        Component dynTip = plugin.dynamicTooltip(p, e.id);
        if (dynTip != null) {
            return formatBedrockTooltipComponent(dynTip);
        }
        if (e.tooltip == null || e.tooltip.isBlank()) return "";
        String raw = e.tooltip.trim();
        if (raw.toLowerCase(Locale.ROOT).startsWith("ah:")) {
            if (plugin.auctions() != null) {
                Component rich = plugin.auctions().richTooltip(p, raw.substring(3).trim());
                if (rich != null) return formatBedrockTooltipComponent(rich);
            }
            String sub = raw.substring(3).trim().toLowerCase(Locale.ROOT);
            if (sub.startsWith("slot:")) raw = "{ah_s" + sub.substring(5).trim() + "_tip}";
            else if ("selected".equals(sub)) raw = "{ah_sel_tip}";
        } else if (plugin.addons() != null) {
            Component addonTip = plugin.addons().resolveTooltip(p, raw);
            if (addonTip != null) return formatBedrockTooltipComponent(addonTip);
        }
        String resolved = plugin.resolveText(p, raw);
        if (resolved == null || resolved.isBlank()) return "";
        Component comp = Texts.component(resolved);
        return formatBedrockTooltipComponent(comp);
    }

    private static final net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer HEX_LEGACY =
            net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.builder()
                    .character('\u00A7')
                    .hexColors()
                    .useUnusualXRepeatedCharacterHexFormat()
                    .build();

    private String formatBedrockTooltipComponent(Component c) {
        if (c == null) return "";
        String legacy = HEX_LEGACY.serialize(c);
        if (legacy == null || legacy.isEmpty()) return "";
        BedrockHex hx = plugin.bedrockHex();
        boolean useHex = hx != null && hx.enabled();
        String[] rawLines = legacy.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        StringBuilder sb = new StringBuilder();
        int kept = 0;
        boolean prevBlank = false;
        for (String line : rawLines) {
            // Strip custom tooltip-art PUA glyphs BEFORE BedrockHex conversion so BedrockHex PUA glyphs stay intact!
            String cleaned = AuctionHook.stripPua(line).trim();
            String plain = cleaned.replaceAll("\u00A7x(\u00A7[0-9a-fA-F]){6}", "").replaceAll("\u00A7.", "").trim();
            if (plain.isEmpty()) {
                if (kept > 0 && !prevBlank && kept < 13) {
                    sb.append('\n');
                    prevBlank = true;
                    kept++;
                }
                continue;
            }
            if (kept >= 14) break;
            if (useHex) {
                try {
                    String conv = hx.convertForHud(cleaned);
                    if (conv != null && !conv.isEmpty()) cleaned = conv;
                } catch (Throwable ignored) {}
            }
            if (sb.length() > 0 && !prevBlank) sb.append('\n');
            sb.append(cleaned);
            prevBlank = false;
            kept++;
        }
        String res = sb.toString().trim();
        if (res.isEmpty()) return "";
        if (res.charAt(0) != '\u00A7') res = "\u00A7f" + res;
        return res;
    }

    private int resolveControlIndex(Player p, MenuDef.Element e) {
        List<String> vals = e.controlValues;
        if (vals == null || vals.isEmpty()) return 0;
        String raw = plugin.getSessionVar(p.getUniqueId(), e.varName, e.defaultValue);
        if (raw == null) raw = "";
        String t = raw.trim();
        for (int i = 0; i < vals.size(); i++) if (vals.get(i).equals(t)) return i;
        for (int i = 0; i < vals.size(); i++) if (vals.get(i).equalsIgnoreCase(t)) return i;
        if ("switch".equals(e.controlKind) || "checkbox".equals(e.controlKind)) {
            boolean on = "true".equalsIgnoreCase(t) || "1".equals(t) || "yes".equalsIgnoreCase(t) || "on".equalsIgnoreCase(t);
            int onIdx = vals.indexOf("on");
            if (on && onIdx >= 0) return onIdx;
        }
        return 0;
    }

    private static boolean overlaps(double ax, double ay, double aw, double ah,
                                    double bx, double by, double bw, double bh) {
        return ax < bx + bw && ax + aw > bx && ay < by + bh && ay + ah > by;
    }

    private boolean hasMenuClosingOrNavAction(MenuDef.Element e) {
        if (e == null) return true;
        if (e.closeOnClick) return true;
        List<List<String>> lists = List.of(e.actions, e.onActions, e.offActions);
        for (List<String> list : lists) {
            if (list == null) continue;
            for (String raw : list) {
                if (raw == null) continue;
                String low = raw.trim().toLowerCase(Locale.ROOT);
                if (low.equals("close") || low.equals("back") || low.equals("next") || low.equals("prev")
                        || low.equals("ah:sellprompt") || low.equals("ah:action") || low.equals("ah:confirm_buy")
                        || low.startsWith("open:") || low.startsWith("server:") || low.startsWith("input:")
                        || low.startsWith("sk:")) {
                    return true;
                }
                int col = low.indexOf(':');
                if (col > 0 && plugin.addons() != null && plugin.addons().hasAction(low.substring(0, col))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Only clickable hitboxes with conditional visibility prevent 0-tick Netty fastRearm. */
    private static boolean hasConditionalHitbox(MenuDef menu) {
        for (MenuDef.Element e : menu.elements) {
            if (e.visibility != null && !e.visibility.isEmpty()
                    && (e.type == MenuDef.Type.BUTTON || e.type == MenuDef.Type.INPUT || e.type == MenuDef.Type.CONTROL)) {
                return true;
            }
        }
        return false;
    }

    private void renderMenu(Player p, Session s, boolean sendForm) {
        MenuDef menu = s.menu;
        if (menu == null) return;
        double k = scaleOf(menu);
        double ox = -(menu.width * k) / 2.0;
        // Shift slightly upward on Bedrock so bottom action buttons stay clear of mobile touch hotbars
        double oy = -(menu.height * k) / 2.0 - 6.0;
        boolean allowFast = s.openDropdownId == null && !hasConditionalHitbox(menu);

        List<String> frames = new ArrayList<>();
        List<HitTarget> rawTargets = new ArrayList<>();
        boolean hasSheet = menu.bedrockSheet != null && !menu.bedrockSheet.isEmpty();
        if (hasSheet) {
            frames.add(encodeLayer('S', ox, oy, menu.width * k, menu.height * k, menu.bedrockSheet));
        }

        // Track active expanded dropdown popup to render on top + occlude underlying hitboxes
        MenuDef.Element openDdEl = null;
        MenuDef.DlgPopup openDdPop = null;
        int openDdIdx = 0;

        for (MenuDef.Element e : menu.elements) {
            if (!ConditionEval.all(plugin, p, e.visibility)) continue;
            double ex = ox + e.x * k;
            double ey = oy + e.y * k;
            double ew = Math.max(1.0, e.w * k);
            double eh = Math.max(1.0, e.h * k);

            if (hasSheet && e.bedrockBaked) {
                if (e.type == MenuDef.Type.BUTTON) {
                    boolean fastBtn = allowFast && !hasMenuClosingOrNavAction(e);
                    rawTargets.add(new HitTarget("btn", e, "", "", ex, ey, ew, eh, cleanTooltip(p, e), fastBtn));
                } else if (e.type == MenuDef.Type.ITEM) {
                    org.bukkit.inventory.ItemStack dynStack = plugin.dynamicItem(p, e.id);
                    if (dynStack != null && !dynStack.getType().isAir()) {
                        String tex = Items.bedrockTextureOfStack(plugin, dynStack);
                        if (tex != null && !tex.isEmpty()) frames.add(encodeLayer('I', ex, ey, ew, eh, tex));
                    }
                }
                continue;
            }

            switch (e.type) {
                case IMAGE -> {
                    if (!e.bedrockImage.isEmpty()) {
                        frames.add(encodeLayer('I', ex, ey, ew, eh, e.bedrockImage));
                    }
                }
                case ITEM -> {
                    org.bukkit.inventory.ItemStack dynStack = plugin.dynamicItem(p, e.id);
                    String tex = (dynStack != null && !dynStack.getType().isAir())
                            ? Items.bedrockTextureOfStack(plugin, dynStack)
                            : ((e.bedrockTexture != null && !e.bedrockTexture.isEmpty())
                                    ? e.bedrockTexture
                                    : Items.bedrockTextureOf(plugin, p, e.item));
                    if (tex != null && !tex.isEmpty()) {
                        frames.add(encodeLayer('I', ex, ey, ew, eh, tex));
                    }
                }
                case PLAYER_HEAD -> {
                    frames.add(encodeLayer('H', ex, ey, ew, eh, ""));
                }
                case TEXT -> {
                    String dyn = plugin.dynamicText(p, e.id);
                    String txt = styledText(p, dyn != null ? dyn : e.text, e.color);
                    if (!txt.isEmpty()) {
                        char tk = textKind(e.align, e.scale * k, txt);
                        double ly = ey + Math.max(0.0, (eh - fontHeight(tk)) / 2.0);
                        frames.add(encodeLayer(tk, ex, ly, ew, eh, txt));
                    }
                }
                case BUTTON -> {
                    if (!(hasSheet && e.bedrockBakedBg)) {
                        String tex = e.bedrockImage;
                        if (e.isToggle() && !plugin.getToggle(p, e) && !e.bedrockOffImage.isEmpty()) {
                            tex = e.bedrockOffImage;
                        }
                        if (!tex.isEmpty()) {
                            frames.add(encodeLayer('I', ex, ey, ew, eh, tex));
                        }
                    }
                    String dyn = plugin.dynamicText(p, e.id);
                    String lbl = styledText(p, dyn != null ? dyn : e.label, e.labelColor);
                    if (!lbl.isEmpty()) {
                        char tk = textKind("center", e.labelScale * k, lbl);
                        double ly = ey + Math.max(0.0, (eh - fontHeight(tk)) / 2.0);
                        frames.add(encodeLayer(tk, ex, ly, ew, eh, lbl));
                    }
                    boolean fastBtn = allowFast && !hasMenuClosingOrNavAction(e);
                    rawTargets.add(new HitTarget("btn", e, "", "", ex, ey, ew, eh, cleanTooltip(p, e), fastBtn));
                }
                case INPUT -> {
                    frames.add(encodeLayer('I', ex, ey, ew, eh, "textures/kz_bhud/input_bg"));
                    String dyn = plugin.dynamicText(p, e.id);
                    String cur = plugin.getSessionVar(p.getUniqueId(), e.varName, e.defaultValue);
                    boolean empty = (cur == null || cur.isEmpty()) && dyn == null;
                    String raw = dyn != null ? dyn
                            : (empty ? (e.placeholder != null ? e.placeholder : "")
                                     : ((e.prefix != null ? e.prefix : "") + cur + (e.suffix != null ? e.suffix : "")));
                    String txt = styledText(p, raw, empty ? "#8a9ab5" : e.textColor);
                    if (!txt.isEmpty()) {
                        char tk = textKind(e.align, e.scale * k, txt);
                        double pad = "left".equalsIgnoreCase(e.align) ? 4.0 * k : 0.0;
                        double ly = ey + Math.max(0.0, (eh - fontHeight(tk)) / 2.0);
                        frames.add(encodeLayer(tk, ex + pad, ly, Math.max(1.0, ew - pad * 2.0), eh, txt));
                    }
                    rawTargets.add(new HitTarget("input", e, "", "", ex, ey, ew, eh, cleanTooltip(p, e), false));
                }
                case CONTROL -> {
                    int curIdx = resolveControlIndex(p, e);
                    if (e.bedrockControl != null && !e.bedrockControl.texPrefix().isEmpty()) {
                        frames.add(encodeLayer('S', ex, ey, ew, eh, e.bedrockControl.texPrefix() + "_s" + curIdx));
                    }
                    String tip = cleanTooltip(p, e);
                    boolean baseFastCtrl = allowFast && !hasMenuClosingOrNavAction(e);
                    if (e.dlgControl != null && !e.dlgControl.zones().isEmpty()) {
                        for (MenuDef.DlgZone z : e.dlgControl.zones()) {
                            boolean fastZone = baseFastCtrl && !"dropdown".equals(z.op());
                            rawTargets.add(new HitTarget(
                                    "ctrl", e, z.op(), z.val(),
                                    ox + z.x() * k, oy + z.y() * k,
                                    Math.max(1.0, z.w() * k), Math.max(1.0, z.h() * k),
                                    tip, fastZone
                            ));
                        }
                        if ("dropdown".equals(e.controlKind) && e.id.equals(s.openDropdownId)
                                && e.dlgControl.popup() != null && e.bedrockControl != null) {
                            openDdEl = e;
                            openDdPop = e.dlgControl.popup();
                            openDdIdx = curIdx;
                        }
                    } else {
                        rawTargets.add(new HitTarget("ctrl", e, "toggle", "", ex, ey, ew, eh, tip, baseFastCtrl));
                    }
                }
                default -> {}
            }
        }

        // Render expanded dropdown popup ON TOP of everything and filter occluded hitboxes
        List<HitTarget> finalTargets = new ArrayList<>(rawTargets.size() + 8);
        if (openDdEl != null && openDdPop != null) {
            double px = ox + openDdPop.x() * k;
            double py = oy + openDdPop.y() * k;
            double pw = Math.max(1.0, openDdPop.w() * k);
            double ph = Math.max(1.0, openDdPop.h() * k);
            frames.add(encodeLayer('S', px, py, pw, ph, openDdEl.bedrockControl.texPrefix() + "_pop_s" + openDdIdx));
            for (HitTarget ht : rawTargets) {
                if (!overlaps(ht.x, ht.y, ht.w, ht.h, px, py, pw, ph)) {
                    finalTargets.add(ht);
                }
            }
            for (MenuDef.DlgPopupItem it : openDdPop.items()) {
                finalTargets.add(new HitTarget(
                        "dd_opt", openDdEl, "set", it.value(),
                        px, oy + it.y() * k, pw, Math.max(1.0, it.h() * k),
                        "", false
                ));
            }
        } else {
            finalTargets.addAll(rawTargets);
        }

        applyFrames(p, s, frames);
        List<HitTarget> immutableTargets = List.copyOf(finalTargets);
        List<String> enc = new ArrayList<>(immutableTargets.size());
        for (HitTarget ht : immutableTargets) enc.add(encodeButton(ht.x, ht.y, ht.w, ht.h, ht.tooltip));
        List<String> immutableEnc = List.copyOf(enc);
        boolean changed = !immutableEnc.equals(s.encodedButtons);
        s.targets = immutableTargets;
        if (changed) s.encodedButtons = immutableEnc;
        if (sendForm) {
            sendMenuClickForm(p, s);
        }
    }

    /** Thread-safe: re-arms identical click-catcher immediately on Netty thread (0ms gap = zero hand-swing on mobile!). */
    private void sendMenuClickForm(Player p, Session s) {
        MenuDef menu = s.menu;
        if (menu == null) return;
        long gen = s.clickGen.incrementAndGet();
        List<String> buttons = s.encodedButtons;
        Object form = Forms.build(FORM_PREFIX + menu.id, buttons,
                id -> {
                    long nowMs = System.currentTimeMillis();
                    List<HitTarget> curTargets = s.targets;
                    HitTarget hit = (id >= 0 && id < curTargets.size()) ? curTargets.get(id) : null;
                    boolean fastRearmed = hit != null && hit.fastRearm()
                            && (nowMs - s.lastFastRearmMs) >= 80L
                            && sessions.get(p.getUniqueId()) == s && s.menu == menu && !s.pausedForInput;
                    if (fastRearmed) {
                        s.lastFastRearmMs = nowMs;
                        sendMenuClickForm(p, s);
                    }
                    long expectedGen = fastRearmed ? -1L : gen;
                    Sched.entity(plugin, p, () -> handleMenuClick(p, s, menu, expectedGen, id, fastRearmed));
                },
                () -> Sched.entity(plugin, p, () -> {
                    if (sessions.get(p.getUniqueId()) == s && s.clickGen.get() == gen && !s.pausedForInput) {
                        // On slow mobile connections, chat_screen can reject the first form with USER_BUSY within ~400ms; auto-retry up to 2 times
                        if ((System.currentTimeMillis() - s.openedAtMs) < 450L && s.openRetries < 2) {
                            s.openRetries++;
                            long retryGen = s.clickGen.incrementAndGet();
                            Sched.entityLater(plugin, p, 6, () -> {
                                if (p.isOnline() && sessions.get(p.getUniqueId()) == s && s.menu == menu
                                        && s.clickGen.get() == retryGen && !s.pausedForInput) {
                                    sendMenuClickForm(p, s);
                                }
                            });
                            return;
                        }
                        close(p);
                        plugin.fireCloseEvent(p, menu.id, MenuCloseEvent.Reason.BEDROCK_DISMISSED, true);
                        plugin.clearBedrockSession(p.getUniqueId());
                    }
                }));
        if (!plugin.bedrock().sendForm(p.getUniqueId(), form)) {
            Sched.entity(plugin, p, () -> {
                if (sessions.get(p.getUniqueId()) == s) {
                    close(p);
                    plugin.clearBedrockSession(p.getUniqueId());
                }
            });
        }
    }

    private void handleMenuClick(Player p, Session s, MenuDef clickMenu, long expectedGen, int id, boolean alreadyRearmed) {
        if (!p.isOnline() || sessions.get(p.getUniqueId()) != s || s.menu != clickMenu) return;
        if (expectedGen >= 0 && s.clickGen.get() != expectedGen) return;
        List<HitTarget> curTargets = s.targets;
        if (id < 0 || id >= curTargets.size()) {
            if (!alreadyRearmed) renderMenu(p, s, true);
            return;
        }
        MenuDef menu = s.menu;
        HitTarget ht = curTargets.get(id);
        MenuDef.Element el = ht.el;
        MenuDef.Studio st = plugin.studioOf(menu);

        if ("dd_opt".equals(ht.kind)) {
            s.openDropdownId = null;
            Actions.playSound(p, st != null ? st.clickSound : "");
            plugin.setControlValue(p, el, ht.val);
            finishMenuAction(p, s, el, alreadyRearmed);
            return;
        }

        if ("ctrl".equals(ht.kind)) {
            Actions.playSound(p, st != null ? st.clickSound : "");
            if ("dropdown".equals(ht.op)) {
                s.openDropdownId = el.id.equals(s.openDropdownId) ? null : el.id;
                renderMenu(p, s, true);
                return;
            }
            s.openDropdownId = null;
            List<String> vals = el.controlValues;
            if (vals != null && !vals.isEmpty()) {
                int curIdx = resolveControlIndex(p, el);
                String cur = vals.get(curIdx);
                String next = switch (ht.op) {
                    case "prev" -> vals.get(Math.max(0, curIdx - 1));
                    case "next" -> vals.get(Math.min(vals.size() - 1, curIdx + 1));
                    case "toggle" -> "on".equals(cur) && vals.contains("off") ? "off"
                            : (vals.contains("on") ? "on" : vals.get((curIdx + 1) % vals.size()));
                    default -> (ht.val != null && !ht.val.isEmpty()) ? ht.val : cur;
                };
                plugin.setControlValue(p, el, next);
            }
            finishMenuAction(p, s, el, alreadyRearmed);
            return;
        }

        if ("input".equals(ht.kind)) {
            s.openDropdownId = null;
            s.pausedForInput = true;
            s.clickGen.incrementAndGet();
            blankBars(s);
            Actions.playSound(p, st != null ? st.clickSound : "");
            plugin.bedrock().openInputForm(p, menu, el);
            return;
        }

        if ("btn".equals(ht.kind)) {
            s.openDropdownId = null;
            Actions.playSound(p, st != null ? st.clickSound : "");
            Actions.After after = Actions.run(plugin, p, menu, el, true);
            if (sessions.get(p.getUniqueId()) != s || s.menu != menu) return;
            if (after == Actions.After.CLOSE) {
                close(p);
                plugin.fireCloseEvent(p, menu.id, MenuCloseEvent.Reason.BUTTON_CLOSE, true);
                plugin.clearBedrockSession(p.getUniqueId());
            } else if (after == Actions.After.STAY) {
                renderMenu(p, s, !alreadyRearmed);
                Sched.entityLater(plugin, p, 3, () -> {
                    if (p.isOnline() && sessions.get(p.getUniqueId()) == s && s.menu == menu && !s.pausedForInput) {
                        renderMenu(p, s, false);
                    }
                });
            }
        }
    }

    private void finishMenuAction(Player p, Session s, MenuDef.Element el, boolean alreadyRearmed) {
        MenuDef menu = s.menu;
        boolean hasActs = !el.actions.isEmpty() || !el.onActions.isEmpty() || !el.offActions.isEmpty();
        Actions.After after = hasActs ? Actions.run(plugin, p, menu, el, true) : Actions.After.STAY;
        if (sessions.get(p.getUniqueId()) != s || s.menu != menu) return;
        if (after == Actions.After.CLOSE) {
            close(p);
            plugin.fireCloseEvent(p, menu.id, MenuCloseEvent.Reason.BUTTON_CLOSE, true);
            plugin.clearBedrockSession(p.getUniqueId());
        } else if (after == Actions.After.STAY) {
            renderMenu(p, s, !alreadyRearmed);
        }
    }

    /* ───────────────────── Phase 0 Diagnostic POC (/kcore bhudtest) ───────────────────── */

    void openPoc(Player p) {
        if (p == null || !p.isOnline()) return;
        if (plugin.bedrock() == null || !plugin.bedrock().canSendForms()) {
            p.sendMessage(Texts.component("&cBedrock forms bridge is not available."));
            return;
        }
        close(p);
        Session s = new Session(new ArrayList<>());
        s.isPoc = true;
        sessions.put(p.getUniqueId(), s);
        syncPocBars(p, s);
        sendPocClickForm(p, s);
    }

    private void syncPocBars(Player p, Session s) {
        final double ox = -160.0, oy = -90.0;
        String qName = s.pocQuality == 0 ? "Low" : (s.pocQuality == 1 ? "Med" : "High");
        String status = "\u00A77Count: \u00A7b" + s.pocCount
                + "  \u00A78|  \u00A77Alert: " + (s.pocAlert ? "\u00A7aON" : "\u00A7cOFF")
                + "  \u00A78|  \u00A77Quality: \u00A7e" + qName;
        List<String> frames = List.of(
                encodeLayer('I', ox, oy, 320, 180, "textures/kz_bhud/bg"),
                encodeLayer('I', ox, oy, 320, 24, "textures/kz_bhud/hdr"),
                encodeLayer('T', ox + 10, oy + 7, 260, 12, "\u00A7e\u00A7lKAIZER DYNAMIC HUD \u00A77(Phase 0)"),
                encodeLayer('I', ox + 294, oy + 2, 22, 20, "textures/kz_bhud/btn_red"),
                encodeLayer('C', ox + 294, oy + 7, 22, 12, "\u00A7f\u00A7lX"),
                encodeLayer('T', ox + 14, oy + 34, 292, 12, status),
                encodeLayer('T', ox + 14, oy + 62, 110, 12, "\u00A7fStep Counter"),
                encodeLayer('I', ox + 168, oy + 56, 32, 22, "textures/kz_bhud/btn_off"),
                encodeLayer('C', ox + 168, oy + 62, 32, 12, "\u00A7f-"),
                encodeLayer('C', ox + 206, oy + 62, 46, 12, "\u00A7b\u00A7l" + s.pocCount + "x"),
                encodeLayer('I', ox + 258, oy + 56, 32, 22, "textures/kz_bhud/btn_off"),
                encodeLayer('C', ox + 258, oy + 62, 32, 12, "\u00A7f+"),
                encodeLayer('T', ox + 14, oy + 96, 140, 12, "\u00A7fSale Alerts"),
                encodeLayer('I', ox + 226, oy + 90, 64, 22, s.pocAlert ? "textures/kz_bhud/sw_on" : "textures/kz_bhud/sw_off"),
                encodeLayer('C', ox + 226, oy + 96, 64, 12, s.pocAlert ? "\u00A7f\u00A7lON" : "\u00A77OFF"),
                encodeLayer('T', ox + 14, oy + 130, 110, 12, "\u00A7fRender Quality"),
                encodeLayer('I', ox + 150, oy + 124, 44, 22, s.pocQuality == 0 ? "textures/kz_bhud/btn_on" : "textures/kz_bhud/btn_off"),
                encodeLayer('C', ox + 150, oy + 130, 44, 12, s.pocQuality == 0 ? "\u00A7f\u00A7lLow" : "\u00A77Low"),
                encodeLayer('I', ox + 198, oy + 124, 44, 22, s.pocQuality == 1 ? "textures/kz_bhud/btn_on" : "textures/kz_bhud/btn_off"),
                encodeLayer('C', ox + 198, oy + 130, 44, 12, s.pocQuality == 1 ? "\u00A7f\u00A7lMed" : "\u00A77Med"),
                encodeLayer('I', ox + 246, oy + 124, 44, 22, s.pocQuality == 2 ? "textures/kz_bhud/btn_on" : "textures/kz_bhud/btn_off"),
                encodeLayer('C', ox + 246, oy + 130, 44, 12, s.pocQuality == 2 ? "\u00A7f\u00A7lHigh" : "\u00A77High")
        );
        applyFrames(p, s, frames);
    }

    private void sendPocClickForm(Player p, Session s) {
        final double ox = -160.0, oy = -90.0;
        long gen = s.clickGen.incrementAndGet();
        List<String> buttons = List.of(
                encodeButton(ox + 294, oy + 2, 22, 20, "Close Menu"),
                encodeButton(ox + 168, oy + 56, 32, 22, "Decrease Count"),
                encodeButton(ox + 258, oy + 56, 32, 22, "Increase Count"),
                encodeButton(ox + 226, oy + 90, 64, 22, "Toggle Sale Alerts"),
                encodeButton(ox + 150, oy + 124, 44, 22, "Set Quality: Low"),
                encodeButton(ox + 198, oy + 124, 44, 22, "Set Quality: Med"),
                encodeButton(ox + 246, oy + 124, 44, 22, "Set Quality: High")
        );
        Object form = Forms.build(FORM_PREFIX + "poc", buttons,
                id -> {
                    boolean fast = id != 0 && sessions.get(p.getUniqueId()) == s;
                    if (fast) sendPocClickForm(p, s);
                    Sched.entity(plugin, p, () -> {
                        if (!p.isOnline() || sessions.get(p.getUniqueId()) != s) return;
                        if (id == 0) { close(p); return; }
                        switch (id) {
                            case 1 -> s.pocCount = Math.max(1, s.pocCount - 1);
                            case 2 -> s.pocCount = Math.min(99, s.pocCount + 1);
                            case 3 -> s.pocAlert = !s.pocAlert;
                            case 4 -> s.pocQuality = 0;
                            case 5 -> s.pocQuality = 1;
                            case 6 -> s.pocQuality = 2;
                            default -> {}
                        }
                        Actions.playSound(p, "minecraft:ui.button.click");
                        syncPocBars(p, s);
                        if (!fast) sendPocClickForm(p, s);
                    });
                },
                () -> Sched.entity(plugin, p, () -> {
                    if (sessions.get(p.getUniqueId()) == s && s.clickGen.get() == gen) close(p);
                }));
        if (!plugin.bedrock().sendForm(p.getUniqueId(), form)) close(p);
    }

    /** Isolated Cumulus holder so servers without Floodgate/Cumulus never fail class loading. */
    private static final class Forms {
        static Object build(String title, List<String> buttons, java.util.function.IntConsumer onClick, Runnable onClose) {
            org.geysermc.cumulus.form.SimpleForm.Builder b = org.geysermc.cumulus.form.SimpleForm.builder()
                    .title(title)
                    .content("");
            for (String btn : buttons) b.button(btn);
            b.validResultHandler(res -> onClick.accept(res.clickedButtonId()));
            b.closedOrInvalidResultHandler(onClose);
            return b.build();
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent ev) {
        Player p = ev.getPlayer();
        Session s = sessions.get(p.getUniqueId());
        if (s == null || s.pausedForInput || s.openLoc == null) return;
        Location to = ev.getTo();
        if (to == null) return;
        if (to.getWorld() != s.openLoc.getWorld()) {
            close(p);
            plugin.clearBedrockSession(p.getUniqueId());
            return;
        }
        double dx = to.getX() - s.openLoc.getX();
        double dz = to.getZ() - s.openLoc.getZ();
        // If the Bedrock player can walk > 0.55 blocks, their modal click-catcher form is gone — clean up HUD immediately
        if (dx * dx + dz * dz > 0.30) {
            String mid = s.menu != null ? s.menu.id : null;
            close(p);
            if (mid != null) plugin.fireCloseEvent(p, mid, MenuCloseEvent.Reason.BEDROCK_DISMISSED, true);
            plugin.clearBedrockSession(p.getUniqueId());
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent ev) {
        Player p = ev.getEntity();
        if (sessions.containsKey(p.getUniqueId())) {
            close(p);
            plugin.clearBedrockSession(p.getUniqueId());
        } else if (plugin.channel() != null) {
            plugin.channel().setMenuHidden(p, false);
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent ev) {
        Player p = ev.getPlayer();
        if (sessions.containsKey(p.getUniqueId())) {
            close(p);
            plugin.clearBedrockSession(p.getUniqueId());
        } else if (plugin.channel() != null) {
            plugin.channel().setMenuHidden(p, false);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent ev) {
        sessions.remove(ev.getPlayer().getUniqueId());
    }
}
