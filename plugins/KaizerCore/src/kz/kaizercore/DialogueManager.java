package kz.kaizercore;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.geysermc.cumulus.form.SimpleForm;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Dual-platform RPG Dialogue runtime for {@link KaizerCorePlugin}:
 * <ul>
 *   <li><b>Java Edition:</b> Renders the theme dialogue box, portrait, nameplate, typewriter text, and
 *       interactive answer box via ActionBar negative-space bitmap fonts; hotbar wheel scrolls choices,
 *       click confirms/skips, sneak exits.</li>
 *   <li><b>Bedrock Edition (Hybrid):</b> Streams live typewriter text inside the RPG HUD overlay
 *       ({@code ui/hud_screen.json} via {@code kzdlg|} ActionBar marker), then seamlessly opens a
 *       transparent-backdrop RPG bottom {@link SimpleForm} ({@code ui/server_form.json}) whenever the
 *       page has clickable choices — ideal for both PC and Mobile Bedrock players!</li>
 * </ul>
 */
final class DialogueManager implements Listener {

    private static final String DIR_NAME = "dialogues";

    private final KaizerCorePlugin plugin;
    private final Map<String, DialogueDef> dialogues = new LinkedHashMap<>();
    private final Map<UUID, Session> active = new ConcurrentHashMap<>();
    private volatile boolean started;

    private static final class Session {
        final UUID playerId;
        final boolean bedrock;
        final DialogueDef def;
        final Location origin;
        DialogueDef.Page page;
        List<String> displayLines = List.of();
        List<DialogueDef.Answer> visibleAnswers = List.of();
        boolean showingReply;
        int totalVisibleChars;
        int typedChars;
        int tickCounter;
        int finishedHoldTicks;
        int selectedAnswer;
        boolean formOpen;
        long lastInteractMs;
        ScheduledTask task;

        Session(Player p, boolean bedrock, DialogueDef def, DialogueDef.Page firstPage) {
            this.playerId = p.getUniqueId();
            this.bedrock = bedrock;
            this.def = def;
            this.origin = p.getLocation().clone();
            this.page = firstPage;
        }
    }

    DialogueManager(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        if (started) return;
        started = true;
        File dir = new File(plugin.getDataFolder(), DIR_NAME);
        dir.mkdirs();
        reload();
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    void stop() {
        if (!started) return;
        started = false;
        for (UUID id : new ArrayList<>(active.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) stop(p, false);
            else {
                Session s = active.remove(id);
                if (s != null && s.task != null) s.task.cancel();
            }
        }
        active.clear();
        HandlerList.unregisterAll(this);
    }

    int reload() {
        File dir = new File(plugin.getDataFolder(), DIR_NAME);
        dir.mkdirs();
        dialogues.clear();
        dialogues.putAll(DialogueDef.loadAll(dir));
        return dialogues.size();
    }

    Collection<DialogueDef> all() {
        return Collections.unmodifiableCollection(dialogues.values());
    }

    DialogueDef get(String id) {
        return id == null ? null : dialogues.get(id.trim().toLowerCase(Locale.ROOT));
    }

    boolean isInDialogue(Player p) {
        return p != null && active.containsKey(p.getUniqueId());
    }

    boolean startDialogue(Player p, String dialogueId, String startPageId) {
        DialogueDef def = get(dialogueId);
        if (def == null) return false;
        DialogueDef.Page page = def.page(startPageId);
        if (page == null) return false;
        stop(p, false);

        boolean bedrock = plugin.isBedrock(p);
        Session s = new Session(p, bedrock, def, page);
        active.put(p.getUniqueId(), s);
        applyEffect(p, def.effect, bedrock);
        enterPage(p, s, page, null);

        s.task = Sched.entityRepeat(plugin, p, 1, () -> tick(p, s));
        return true;
    }

    void stop(Player p, boolean runExitActions) {
        if (p == null) return;
        Session s = active.remove(p.getUniqueId());
        if (s == null) return;
        if (s.task != null) {
            try { s.task.cancel(); } catch (Throwable ignored) {}
            s.task = null;
        }
        clearEffect(p, s.def.effect, s.bedrock);
        p.sendActionBar(Component.empty());
        if (runExitActions && s.page != null && !s.page.exitActions.isEmpty()) {
            Actions.runList(plugin, p, null, s.page.exitActions, s.bedrock);
        }
    }

    private void enterPage(Player p, Session s, DialogueDef.Page page, List<String> replyLines) {
        s.page = page;
        s.showingReply = (replyLines != null);
        s.formOpen = false;
        s.selectedAnswer = 0;
        s.typedChars = 0;
        s.tickCounter = 0;
        s.finishedHoldTicks = 0;

        List<String> srcLines = s.showingReply ? replyLines : page.lines;
        List<String> resolved = new ArrayList<>(srcLines.size());
        int total = 0;
        for (String line : srcLines) {
            String r = plugin.resolveText(p, line);
            resolved.add(r);
            total += visibleLength(r);
        }
        s.displayLines = resolved;
        s.totalVisibleChars = total;

        List<DialogueDef.Answer> vis = new ArrayList<>();
        if (!s.showingReply && page.gotoPage.isEmpty()) {
            for (DialogueDef.Answer a : page.answers) {
                if (a.condition.isEmpty() || ConditionEval.evalExpr(plugin, p, a.condition)) {
                    vis.add(a);
                }
            }
        }
        s.visibleAnswers = vis;

        if (!s.showingReply && !page.preActions.isEmpty()) {
            Actions.runList(plugin, p, null, page.preActions, s.bedrock);
        }

        // Bedrock "form"-only mode jumps straight to the transparent RPG Choice Form
        if (s.bedrock && "form".equals(s.def.bedrockMode) && !s.visibleAnswers.isEmpty()) {
            s.typedChars = s.totalVisibleChars;
            openBedrockChoiceForm(p, s);
            return;
        }
        renderFrame(p, s);
    }

    private void tick(Player p, Session s) {
        if (!p.isOnline() || active.get(p.getUniqueId()) != s) {
            stop(p, false);
            return;
        }
        if (s.def.range > 0 && p.getWorld() == s.origin.getWorld()
                && p.getLocation().distanceSquared(s.origin) > s.def.range * s.def.range) {
            stop(p, true);
            return;
        }
        if (s.formOpen) return;

        s.tickCounter++;
        if (s.typedChars < s.totalVisibleChars) {
            if (s.tickCounter % s.def.typingSpeed == 0) {
                s.typedChars++;
                if (s.typedChars % 2 == 1 && !s.def.soundTyping.isEmpty()) {
                    Actions.playSound(p, s.def.soundTyping);
                }
                renderFrame(p, s);
            }
        } else {
            s.finishedHoldTicks++;
            // Bedrock Hybrid Mode: open the transparent RPG Bottom Form shortly after typing completes
            if (s.bedrock && "hybrid".equals(s.def.bedrockMode) && !s.visibleAnswers.isEmpty() && s.finishedHoldTicks >= 6) {
                openBedrockChoiceForm(p, s);
                return;
            }
            // Refresh ActionBar every 15 ticks so Minecraft never fades out the overlay
            if (s.tickCounter % 15 == 0) {
                renderFrame(p, s);
            }
        }
    }

    private void renderFrame(Player p, Session s) {
        String speakerRaw = (s.page.speaker != null && !s.page.speaker.isBlank()) ? s.page.speaker : s.def.speaker;
        String speaker = plugin.resolveText(p, speakerRaw);
        List<String> sliced = sliceLines(s.displayLines, s.typedChars);

        if (s.bedrock) {
            String flags = (s.def.backgroundFog && s.def.showPortrait) ? "f1"
                    : (s.def.showPortrait ? "f2" : (s.def.backgroundFog ? "f3" : "f0"));
            int avatarIdx = Math.max(0, DialogueDef.BUILTIN_THEMES.indexOf(s.def.avatar));
            String headerPrefix = String.format("kzdlg|%02d%s|a%02d|", s.def.themeIndex, flags, avatarIdx); // 15 bytes
            String paddedSpeaker = padUtf8(stripFormatting(speaker), 20); // 20 bytes (bytes 15..35)
            StringBuilder body = new StringBuilder();
            String colCode = legacyColor(s.def.colorDialogue);
            for (int i = 0; i < sliced.size(); i++) {
                if (i > 0) body.append('\n');
                body.append(colCode).append(translateMiniHexToLegacy(sliced.get(i)));
            }
            if (s.typedChars >= s.totalVisibleChars && s.visibleAnswers.isEmpty()) {
                body.append("\n§7§o").append(s.showingReply || s.page.gotoPage.isEmpty() ? "[Tap / Click to close]" : "[Tap / Click to continue ▶]");
            }
            String payload = headerPrefix + paddedSpeaker + "|" + body;
            // NamedTextColor.WHITE ensures Geyser deterministically emits a 3-byte "§f" prefix:
            // bytes 0..3 = "§f", 3..18 = "kzdlg|00f1|a00|", 18..38 = 20-byte speaker, 38 = '|', 39.. = body
            p.sendActionBar(Component.text(payload, NamedTextColor.WHITE));
        } else {
            p.sendActionBar(buildJavaActionBar(p, s, speaker, sliced));
        }
    }

    /**
     * Composes the Java Edition ActionBar overlay using the Dialogue Studio Resource Pack's
     * negative-space bitmap font ({@code <ns>:overlay}, {@code <ns>:name}, {@code <ns>:line_0..3},
     * {@code <ns>:answer_0..3}).
     */
    private Component buildJavaActionBar(Player p, Session s, String speaker, List<String> slicedLines) {
        String ns = s.def.namespace.isEmpty() ? "kzdlg" : s.def.namespace;
        Key overlayFont = Key.key(ns, "overlay");
        TextComponent.Builder b = Component.text();

        int themeBase = 0xE200 + s.def.themeIndex * 16;
        char chDlgBg = (char) (themeBase);
        char chPortrait = (char) (themeBase + 1);
        char chAvatar = (char) (themeBase + 2);
        char chNameplate = (char) (themeBase + 3);

        // 1. Dialogue box background (224px wide, advance = 225)
        b.append(Component.text(String.valueOf(chDlgBg)).font(overlayFont));

        // 2. Portrait frame (36px, adv 37) + avatar (26px, adv 27) at top-left corner
        if (s.def.showPortrait) {
            b.append(space(overlayFont, -234));
            b.append(Component.text(String.valueOf(chPortrait)).font(overlayFont));
            b.append(space(overlayFont, -32));
            b.append(Component.text(String.valueOf(chAvatar)).font(overlayFont));
            b.append(space(overlayFont, 202));
        }

        // 3. Nameplate (92px, adv 93) + speaker text
        if (s.def.showName) {
            b.append(space(overlayFont, -194));
            b.append(Component.text(String.valueOf(chNameplate)).font(overlayFont));
            String cleanName = stripFormatting(speaker);
            int nameW = (int) Math.round(Fonts.width(cleanName));
            b.append(space(overlayFont, -85));
            b.append(Component.text(cleanName).color(parseHexColor(s.def.colorName, 0xFFEA9F)).font(Key.key(ns, "name")));
            b.append(space(overlayFont, 186 - nameW));
        }

        // 4. Dialogue text lines (word-wrapped to 186px, up to 4 lines cleanly inside box)
        TextColor bodyCol = parseHexColor(s.def.colorDialogue, 0xFFF5D6);
        List<String> wrapped = wrapLines(slicedLines, 186, 4);
        for (int i = 0; i < wrapped.size(); i++) {
            String clean = wrapped.get(i);
            int lw = (int) Math.round(Fonts.width(clean));
            b.append(space(overlayFont, -199));
            b.append(Component.text(clean).color(bodyCol).font(Key.key(ns, "line_" + i)));
            b.append(space(overlayFont, 199 - lw));
        }

        // 5. Single floating above-right Answer Box (166x54) + Golden Pointing Hand cursor (16x12)
        if (s.typedChars >= s.totalVisibleChars && !s.visibleAnswers.isEmpty()) {
            int count = Math.min(4, s.visibleAnswers.size());
            int selIdx = Math.max(0, Math.min(s.selectedAnswer, count - 1));
            char chAnsBox = (char) (themeBase + 4);
            char chHand = (char) (themeBase + 5 + selIdx);
            TextColor ansCol = parseHexColor(s.def.colorAnswer, 0xFFF5D6);
            TextColor selCol = parseHexColor(s.def.colorSelected, 0xF5C542);

            // Position answer_box overlapping top-right of dialogue_bg (x = 128..294)
            b.append(space(overlayFont, -97));
            b.append(Component.text(String.valueOf(chAnsBox)).font(overlayFont));

            // Golden pointing hand on the left edge of answer_box pointing at selected choice
            b.append(space(overlayFont, -178));
            b.append(Component.text(String.valueOf(chHand)).font(overlayFont));
            b.append(space(overlayFont, 161));

            // Render choices 1..count inside answer_box (y = -47, -36, -25, -14)
            for (int i = 0; i < count; i++) {
                DialogueDef.Answer a = s.visibleAnswers.get(i);
                boolean sel = (i == selIdx);
                String prefix = s.def.answerNumbers ? ((i + 1) + ". ") : "";
                String label = trimToWidth(prefix + stripFormatting(plugin.resolveText(p, a.text)), 148);
                int aw = (int) Math.round(Fonts.width(label));
                b.append(space(overlayFont, -157));
                b.append(Component.text(label).color(sel ? selCol : ansCol).font(Key.key(ns, "answer_" + i)));
                b.append(space(overlayFont, 157 - aw));
            }
        }

        return b.build();
    }

    private static List<String> wrapLines(List<String> rawLines, double maxPx, int maxLines) {
        List<String> out = new ArrayList<>();
        for (String raw : rawLines) {
            String clean = stripFormatting(raw);
            if (clean.isEmpty()) {
                if (out.size() < maxLines) out.add("");
                continue;
            }
            String[] words = clean.split(" ");
            StringBuilder cur = new StringBuilder();
            for (String w : words) {
                String cand = cur.isEmpty() ? w : cur + " " + w;
                if (!cur.isEmpty() && Fonts.width(cand) > maxPx) {
                    if (out.size() < maxLines) out.add(cur.toString());
                    cur = new StringBuilder(w);
                } else {
                    cur = new StringBuilder(cand);
                }
            }
            if (!cur.isEmpty() && out.size() < maxLines) out.add(cur.toString());
            if (out.size() >= maxLines) break;
        }
        return out;
    }

    private static String trimToWidth(String text, double maxPx) {
        if (Fonts.width(text) <= maxPx) return text;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            String cand = sb.toString() + text.charAt(i) + "..";
            if (Fonts.width(cand) > maxPx) break;
            sb.append(text.charAt(i));
        }
        return sb + "..";
    }

    private void openBedrockChoiceForm(Player p, Session s) {
        BedrockMenus bm = plugin.bedrock();
        if (bm == null || !bm.available()) return;
        s.formOpen = true;
        // Clear HUD ActionBar box while the Hybrid Choice Form is displayed
        p.sendActionBar(Component.empty());

        String speakerRaw = (s.page.speaker != null && !s.page.speaker.isBlank()) ? s.page.speaker : s.def.speaker;
        String speaker = stripFormatting(plugin.resolveText(p, speakerRaw));
        int avatarIdx = Math.max(0, DialogueDef.BUILTIN_THEMES.indexOf(s.def.avatar));
        String title = String.format("kzdlg|%02d|a%02d|%s", s.def.themeIndex, avatarIdx, speaker);

        StringBuilder content = new StringBuilder();
        String colCode = legacyColor(s.def.colorDialogue);
        for (int i = 0; i < s.displayLines.size(); i++) {
            if (i > 0) content.append('\n');
            content.append(colCode).append(translateMiniHexToLegacy(s.displayLines.get(i)));
        }

        SimpleForm.Builder fb = SimpleForm.builder()
                .title(title)
                .content(content.toString());

        List<DialogueDef.Answer> choices = new ArrayList<>(s.visibleAnswers);
        for (int i = 0; i < choices.size(); i++) {
            String prefix = s.def.answerNumbers ? ((i + 1) + ". ") : "";
            String label = prefix + stripFormatting(plugin.resolveText(p, choices.get(i).text));
            fb.button(label);
        }

        fb.validResultHandler(res -> {
            int idx = res.clickedButtonId();
            Sched.entity(plugin, p, () -> {
                if (active.get(p.getUniqueId()) != s) return;
                s.formOpen = false;
                if (idx >= 0 && idx < choices.size()) {
                    confirmAnswer(p, s, choices.get(idx));
                } else {
                    stop(p, true);
                }
            });
        });

        fb.closedOrInvalidResultHandler(() -> Sched.entity(plugin, p, () -> {
            if (active.get(p.getUniqueId()) != s) return;
            s.formOpen = false;
            if (s.def.preventExit) {
                Sched.entityLater(plugin, p, 2, () -> {
                    if (active.get(p.getUniqueId()) == s) openBedrockChoiceForm(p, s);
                });
            } else {
                stop(p, true);
            }
        }));

        if (!bm.sendForm(p.getUniqueId(), fb.build())) {
            s.formOpen = false;
            stop(p, false);
        }
    }

    private void confirmAnswer(Player p, Session s, DialogueDef.Answer ans) {
        String snd = !ans.sound.isEmpty() ? ans.sound : s.def.soundConfirm;
        if (!snd.isEmpty()) Actions.playSound(p, snd);
        if (!s.page.postActions.isEmpty()) {
            Actions.runList(plugin, p, null, s.page.postActions, s.bedrock);
        }
        if (!ans.actions.isEmpty()) {
            Actions.runList(plugin, p, null, ans.actions, s.bedrock);
        }
        if (!ans.gotoPage.isEmpty()) {
            DialogueDef.Page next = s.def.page(ans.gotoPage);
            if (next != null) {
                enterPage(p, s, next, null);
                return;
            }
        }
        if (!ans.reply.isEmpty()) {
            enterPage(p, s, s.page, ans.reply);
            return;
        }
        stop(p, false);
    }

    private void advanceOrSkip(Player p, Session s) {
        long now = System.currentTimeMillis();
        if (now - s.lastInteractMs < 180) return;
        s.lastInteractMs = now;

        if (s.typedChars < s.totalVisibleChars) {
            if (!s.def.preventSkip) {
                s.typedChars = s.totalVisibleChars;
                renderFrame(p, s);
                if (s.bedrock && "hybrid".equals(s.def.bedrockMode) && !s.visibleAnswers.isEmpty()) {
                    openBedrockChoiceForm(p, s);
                }
            }
            return;
        }

        if (!s.visibleAnswers.isEmpty()) {
            if (s.bedrock && "hybrid".equals(s.def.bedrockMode)) {
                openBedrockChoiceForm(p, s);
            } else {
                int idx = Math.max(0, Math.min(s.selectedAnswer, s.visibleAnswers.size() - 1));
                confirmAnswer(p, s, s.visibleAnswers.get(idx));
            }
            return;
        }

        if (!s.showingReply && !s.page.postActions.isEmpty()) {
            Actions.runList(plugin, p, null, s.page.postActions, s.bedrock);
        }
        if (!s.showingReply && !s.page.gotoPage.isEmpty()) {
            DialogueDef.Page next = s.def.page(s.page.gotoPage);
            if (next != null) {
                enterPage(p, s, next, null);
                return;
            }
        }
        stop(p, false);
    }

    /* ───────────── Player Events ───────────── */

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        Session s = active.get(e.getPlayer().getUniqueId());
        if (s == null || s.formOpen) return;
        Action a = e.getAction();
        if (a == Action.RIGHT_CLICK_AIR || a == Action.RIGHT_CLICK_BLOCK
                || a == Action.LEFT_CLICK_AIR || a == Action.LEFT_CLICK_BLOCK) {
            e.setCancelled(true);
            advanceOrSkip(e.getPlayer(), s);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onHotbarScroll(PlayerItemHeldEvent e) {
        Session s = active.get(e.getPlayer().getUniqueId());
        if (s == null || s.formOpen || s.visibleAnswers.isEmpty() || s.typedChars < s.totalVisibleChars) return;
        if (s.bedrock && "hybrid".equals(s.def.bedrockMode)) return;
        e.setCancelled(true);
        int prev = e.getPreviousSlot();
        int next = e.getNewSlot();
        int diff = (next - prev + 9) % 9;
        int dir = (diff <= 4) ? 1 : -1;
        int n = s.visibleAnswers.size();
        s.selectedAnswer = (s.selectedAnswer + dir + n) % n;
        if (!s.def.soundSelection.isEmpty()) Actions.playSound(e.getPlayer(), s.def.soundSelection);
        renderFrame(e.getPlayer(), s);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onSneak(PlayerToggleSneakEvent e) {
        if (!e.isSneaking()) return;
        Session s = active.get(e.getPlayer().getUniqueId());
        if (s == null || s.formOpen) return;
        if (!s.def.preventExit) {
            stop(e.getPlayer(), true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onMove(PlayerMoveEvent e) {
        Session s = active.get(e.getPlayer().getUniqueId());
        if (s == null || "none".equals(s.def.effect)) return;
        if ("freeze".equals(s.def.effect) || "slowness".equals(s.def.effect)) {
            if (e.getFrom().getX() != e.getTo().getX()
                    || e.getFrom().getY() != e.getTo().getY()
                    || e.getFrom().getZ() != e.getTo().getZ()) {
                Location locked = e.getFrom().clone();
                locked.setYaw(e.getTo().getYaw());
                locked.setPitch(e.getTo().getPitch());
                e.setTo(locked);
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        stop(e.getPlayer(), false);
    }

    /* ───────────── Effects & Text Helpers ───────────── */

    private static void applyEffect(Player p, String effect, boolean bedrock) {
        // Bedrock applies extreme FOV zoom on SLOWNESS potion effects; on Bedrock we rely on
        // server-side PlayerMoveEvent X/Y/Z locking so the camera FOV stays 100% normal!
        if (bedrock) return;
        if ("slowness".equals(effect)) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 20 * 600, 10, false, false, false));
        } else if ("freeze".equals(effect)) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 20 * 600, 255, false, false, false));
            p.addPotionEffect(new PotionEffect(PotionEffectType.JUMP_BOOST, 20 * 600, 250, false, false, false));
        }
    }

    private static void clearEffect(Player p, String effect, boolean bedrock) {
        if (bedrock) return;
        if ("slowness".equals(effect) || "freeze".equals(effect)) {
            p.removePotionEffect(PotionEffectType.SLOWNESS);
            p.removePotionEffect(PotionEffectType.JUMP_BOOST);
        }
    }

    private static Component space(Key font, int px) {
        if (px == 0) return Component.empty();
        StringBuilder sb = new StringBuilder();
        boolean neg = px < 0;
        int rem = Math.abs(px);
        int base = neg ? 0xE100 : 0xE110;
        for (int bit = 9; bit >= 0; bit--) {
            int step = 1 << bit;
            while (rem >= step) {
                sb.append((char) (base + bit));
                rem -= step;
            }
        }
        return Component.text(sb.toString()).font(font);
    }

    private static int visibleLength(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c == '&' || c == '§') && i + 1 < s.length()) { i++; continue; }
            if (c == '#' && i + 6 < s.length() && isHex6(s, i + 1)) { i += 6; continue; }
            n++;
        }
        return n;
    }

    private static List<String> sliceLines(List<String> lines, int maxVisible) {
        List<String> out = new ArrayList<>(lines.size());
        int rem = maxVisible;
        for (String line : lines) {
            if (rem <= 0) break;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < line.length() && rem > 0; i++) {
                char c = line.charAt(i);
                if ((c == '&' || c == '§') && i + 1 < line.length()) {
                    sb.append(c).append(line.charAt(i + 1));
                    i++;
                    continue;
                }
                if (c == '#' && i + 6 < line.length() && isHex6(line, i + 1)) {
                    sb.append(line, i, i + 7);
                    i += 6;
                    continue;
                }
                sb.append(c);
                rem--;
            }
            out.add(sb.toString());
        }
        return out;
    }

    private static boolean isHex6(String s, int off) {
        for (int i = 0; i < 6; i++) {
            char c = s.charAt(off + i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    private static String stripFormatting(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c == '&' || c == '§') && i + 1 < s.length()) { i++; continue; }
            if (c == '#' && i + 6 < s.length() && isHex6(s, i + 1)) { i += 6; continue; }
            sb.append(c);
        }
        return sb.toString();
    }

    private static String translateMiniHexToLegacy(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&' && i + 1 < s.length()) {
                sb.append('§').append(s.charAt(i + 1));
                i++;
                continue;
            }
            if (c == '#' && i + 6 < s.length() && isHex6(s, i + 1)) {
                sb.append(legacyColor(s.substring(i, i + 7)));
                i += 6;
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static String padUtf8(String s, int targetBytes) {
        StringBuilder sb = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int cb = String.valueOf(c).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + cb > targetBytes) break;
            sb.append(c);
            bytes += cb;
        }
        while (bytes < targetBytes) {
            sb.append(' ');
            bytes++;
        }
        return sb.toString();
    }

    private static TextColor parseHexColor(String hex, int fallback) {
        if (hex != null && hex.startsWith("#") && hex.length() == 7) {
            try { return TextColor.color(Integer.parseInt(hex.substring(1), 16)); } catch (NumberFormatException ignored) {}
        }
        return TextColor.color(fallback);
    }

    private static String legacyColor(String hex) {
        if (hex == null || !hex.startsWith("#") || hex.length() != 7) return "§f";
        try {
            int rgb = Integer.parseInt(hex.substring(1), 16);
            int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
            if (r > 220 && g > 200 && b < 140) return "§e";
            if (r > 200 && g > 140 && b < 100) return "§6";
            if (r > 200 && g < 110 && b < 110) return "§c";
            if (r < 110 && g > 200 && b > 200) return "§b";
            if (r < 120 && g > 200 && b < 120) return "§a";
            if (r > 160 && g < 130 && b > 180) return "§d";
            if (r < 90 && g < 90 && b < 90) return "§8";
            return "§f";
        } catch (NumberFormatException e) {
            return "§f";
        }
    }
}
