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
    /** Dialogue box text area: 186 px wide (Java line fonts; Bedrock HUD 196 px / form 188 px), 4 lines. */
    private static final double BOX_WRAP_PX = 186;
    private static final int BOX_LINES = 4;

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
        /** Page text split into box-sized parts (auto "click to continue" for long text). */
        List<List<String>> parts = List.of();
        int partIdx;
        List<DialogueDef.Answer> pageAnswers = List.of();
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

        List<String> srcLines = s.showingReply ? replyLines : page.lines;
        List<String> resolved = new ArrayList<>(srcLines.size());
        for (String line : srcLines) resolved.add(plugin.resolveText(p, line));
        // Wrap after placeholders are filled in; text longer than the box becomes several parts
        s.parts = DialogueText.paginate(resolved, BOX_WRAP_PX, BOX_LINES);
        s.partIdx = 0;

        List<DialogueDef.Answer> vis = new ArrayList<>();
        if (!s.showingReply && page.gotoPage.isEmpty()) {
            for (DialogueDef.Answer a : page.answers) {
                if (a.condition.isEmpty() || ConditionEval.evalExpr(plugin, p, a.condition)) {
                    vis.add(a);
                }
            }
        }
        s.pageAnswers = vis;

        if (!s.showingReply && !page.preActions.isEmpty()) {
            Actions.runList(plugin, p, null, page.preActions, s.bedrock);
        }
        showPart(p, s);
    }

    /** Shows the current part of the page; choices only come with the last part. */
    private void showPart(Player p, Session s) {
        s.formOpen = false;
        s.selectedAnswer = 0;
        s.typedChars = 0;
        s.tickCounter = 0;
        s.finishedHoldTicks = 0;
        s.displayLines = s.parts.get(Math.min(s.partIdx, s.parts.size() - 1));
        int total = 0;
        for (String l : s.displayLines) total += DialogueText.visibleLength(l);
        s.totalVisibleChars = total;
        s.visibleAnswers = hasMoreParts(s) ? List.of() : s.pageAnswers;

        // Bedrock "form"-only mode jumps straight to the transparent RPG Choice Form
        if (s.bedrock && "form".equals(s.def.bedrockMode) && !s.visibleAnswers.isEmpty()) {
            s.typedChars = s.totalVisibleChars;
            openBedrockChoiceForm(p, s);
            return;
        }
        renderFrame(p, s);
    }

    private static boolean hasMoreParts(Session s) {
        return s.partIdx < s.parts.size() - 1;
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
            String headerPrefix = String.format("kzdlg|%02d%s|a%02d|", s.def.bedrockThemeIndex, flags, s.def.bedrockAvatarIndex); // 15 bytes
            String paddedSpeaker = padUtf8(DialogueText.strip(speaker), 20); // 20 bytes (bytes 15..35)
            StringBuilder body = new StringBuilder();
            for (int i = 0; i < sliced.size(); i++) {
                if (i > 0) body.append('\n');
                // BedrockHex keeps &#RRGGBB / <#RRGGBB> / #RRGGBB accurate on Bedrock
                body.append(DialogueText.bedrock(plugin, sliced.get(i), s.def.colorDialogue));
            }
            if (s.typedChars >= s.totalVisibleChars && s.visibleAnswers.isEmpty()) {
                boolean more = hasMoreParts(s) || (!s.showingReply && !s.page.gotoPage.isEmpty());
                body.append("\n§7§o").append(more ? "[Tap / Click to continue ▶]" : "[Tap / Click to close]");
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

        // the dialogue's own pictures: its own font (glyphs from U+E200); else the theme's block in <ns>:overlay
        boolean skin = !s.def.javaSkinFont.isEmpty() && s.def.javaSkinFont.indexOf(':') > 0;
        Key boxFont = skin ? Key.key(s.def.javaSkinFont) : overlayFont;
        int themeBase = skin ? 0xE200 : 0xE200 + s.def.themeIndex * 16;
        char chDlgBg = (char) (themeBase);
        char chPortrait = (char) (themeBase + 1);
        char chAvatar = (char) (themeBase + 2);
        char chNameplate = (char) (themeBase + 3);

        // 1. Dialogue box background (224px wide, advance = 225)
        b.append(Component.text(String.valueOf(chDlgBg)).font(boxFont));

        // 2. Portrait frame (36px, adv 37) + avatar (26px, adv 27) at top-left corner
        if (s.def.showPortrait) {
            b.append(space(overlayFont, -234));
            b.append(Component.text(String.valueOf(chPortrait)).font(boxFont));
            b.append(space(overlayFont, -32));
            b.append(Component.text(String.valueOf(chAvatar)).font(boxFont));
            b.append(space(overlayFont, 202));
        }

        // 3. Nameplate (92px, adv 93) + speaker text
        if (s.def.showName) {
            b.append(space(overlayFont, -194));
            b.append(Component.text(String.valueOf(chNameplate)).font(boxFont));
            List<DialogueText.Glyph> name = DialogueText.trim(DialogueText.parse(speaker), 80);
            int nameW = (int) Math.round(DialogueText.width(name));
            b.append(space(overlayFont, -85));
            b.append(DialogueText.component(name, parseHexColor(s.def.colorName, 0xFFEA9F), Key.key(ns, "name")));
            b.append(space(overlayFont, 186 - nameW));
        }

        // 4. Dialogue text lines (word-wrapped to 186px, up to 4 lines, inline hex / legacy colours kept)
        TextColor bodyCol = parseHexColor(s.def.colorDialogue, 0xFFF5D6);
        List<List<DialogueText.Glyph>> wrapped = DialogueText.wrap(slicedLines, 186, 4);
        for (int i = 0; i < wrapped.size(); i++) {
            List<DialogueText.Glyph> line = wrapped.get(i);
            int lw = (int) Math.round(DialogueText.width(line));
            b.append(space(overlayFont, -199));
            b.append(DialogueText.component(line, bodyCol, Key.key(ns, "line_" + i)));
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
            b.append(Component.text(String.valueOf(chAnsBox)).font(boxFont));

            // Golden pointing hand on the left edge of answer_box pointing at selected choice
            b.append(space(overlayFont, -178));
            b.append(Component.text(String.valueOf(chHand)).font(boxFont));
            b.append(space(overlayFont, 161));

            // Render choices 1..count inside answer_box (y = -47, -36, -25, -14)
            for (int i = 0; i < count; i++) {
                DialogueDef.Answer a = s.visibleAnswers.get(i);
                boolean sel = (i == selIdx);
                String prefix = s.def.answerNumbers ? ((i + 1) + ". ") : "";
                List<DialogueText.Glyph> label = DialogueText.trim(
                        DialogueText.parse(prefix + plugin.resolveText(p, a.text)), 148);
                int aw = (int) Math.round(DialogueText.width(label));
                b.append(space(overlayFont, -157));
                b.append(DialogueText.component(label, sel ? selCol : ansCol, Key.key(ns, "answer_" + i)));
                b.append(space(overlayFont, 157 - aw));
            }
        }

        return b.build();
    }

    private void openBedrockChoiceForm(Player p, Session s) {
        BedrockMenus bm = plugin.bedrock();
        if (bm == null || !bm.canSendForms()) return;
        BedrockChoiceForm.open(this, bm, p, s);
    }

    /** Isolated Cumulus choice form (never loaded when Floodgate/Geyser are absent on this server). */
    private static final class BedrockChoiceForm {
        static void open(DialogueManager dm, BedrockMenus bm, Player p, Session s) {
            KaizerCorePlugin plugin = dm.plugin;
            s.formOpen = true;
            // Clear HUD ActionBar box while the Hybrid Choice Form is displayed
            p.sendActionBar(Component.empty());

            String speakerRaw = (s.page.speaker != null && !s.page.speaker.isBlank()) ? s.page.speaker : s.def.speaker;
            String speaker = DialogueText.strip(plugin.resolveText(p, speakerRaw));
            String title = String.format("kzdlg|%02d|a%02d|%s", s.def.bedrockThemeIndex, s.def.bedrockAvatarIndex, speaker);

            StringBuilder content = new StringBuilder();
            for (int i = 0; i < s.displayLines.size(); i++) {
                if (i > 0) content.append('\n');
                content.append(DialogueText.bedrock(plugin, s.displayLines.get(i), s.def.colorDialogue));
            }

            org.geysermc.cumulus.form.SimpleForm.Builder fb = org.geysermc.cumulus.form.SimpleForm.builder()
                    .title(title)
                    .content(content.toString());

            List<DialogueDef.Answer> choices = new ArrayList<>(s.visibleAnswers);
            for (int i = 0; i < choices.size(); i++) {
                String prefix = s.def.answerNumbers ? ((i + 1) + ". ") : "";
                String label = DialogueText.bedrock(plugin, prefix + plugin.resolveText(p, choices.get(i).text), null);
                fb.button(label);
            }

            fb.validResultHandler(res -> {
                int idx = res.clickedButtonId();
                Sched.entity(plugin, p, () -> {
                    if (dm.active.get(p.getUniqueId()) != s) return;
                    s.formOpen = false;
                    if (idx >= 0 && idx < choices.size()) {
                        dm.confirmAnswer(p, s, choices.get(idx));
                    } else {
                        dm.stop(p, true);
                    }
                });
            });

            fb.closedOrInvalidResultHandler(() -> Sched.entity(plugin, p, () -> {
                if (dm.active.get(p.getUniqueId()) != s) return;
                s.formOpen = false;
                if (s.def.preventExit) {
                    Sched.entityLater(plugin, p, 2, () -> {
                        if (dm.active.get(p.getUniqueId()) == s) dm.openBedrockChoiceForm(p, s);
                    });
                } else {
                    dm.stop(p, true);
                }
            }));

            if (!bm.sendForm(p.getUniqueId(), fb.build())) {
                s.formOpen = false;
                dm.stop(p, false);
            }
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

        // Long text: next part of the same page
        if (hasMoreParts(s)) {
            s.partIdx++;
            if (!s.def.soundSelection.isEmpty()) Actions.playSound(p, s.def.soundSelection);
            showPart(p, s);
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

    /** Typewriter: the first {@code maxVisible} visible characters across all lines (colour codes kept). */
    private static List<String> sliceLines(List<String> lines, int maxVisible) {
        List<String> out = new ArrayList<>(lines.size());
        int rem = maxVisible;
        for (String line : lines) {
            if (rem <= 0) break;
            out.add(DialogueText.slice(line, rem));
            rem -= DialogueText.visibleLength(line);
        }
        return out;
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
}
