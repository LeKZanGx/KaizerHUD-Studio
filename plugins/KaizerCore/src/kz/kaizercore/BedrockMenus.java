package kz.kaizercore;

import kz.kaizercore.api.event.MenuCloseEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.UUID;

/**
 * Menus for Bedrock players: each menu page is sent as a server form (SimpleForm).
 * The Bedrock pack exported with the menus (ui/server_form.json) sees the title marker
 * {@code kz:<namespace>:<menu>|} and draws the form with the menu's layout; the form's buttons
 * carry the button labels and the text elements (in "bedrock-slot" order).
 */
final class BedrockMenus {

    /** Floodgate or Geyser, whichever is installed on this server */
    interface Bridge {
        boolean isBedrock(UUID id);
        boolean send(UUID id, Object form);
        default boolean canSendForms() { return true; }
        String name();
    }

    private final KaizerCorePlugin plugin;
    private final Bridge bridge;

    BedrockMenus(KaizerCorePlugin plugin) {
        this.plugin = plugin;
        Bridge b = null;
        try {
            if (Bukkit.getPluginManager().isPluginEnabled("floodgate")) b = new FloodgateBridge();
            else if (Bukkit.getPluginManager().isPluginEnabled("Geyser-Spigot")) b = new GeyserBridge();
            else if (ProxyLink.get() != null) b = new ProxyBridge(plugin);
        } catch (Throwable t) {
            plugin.getLogger().warning("Bedrock support is off: " + t);
        }
        this.bridge = b;
        if (b != null) plugin.getLogger().info("Bedrock players get menus as forms through " + b.name() + ".");
    }

    boolean available() { return bridge != null; }

    boolean canSendForms() { return bridge != null && bridge.canSendForms(); }

    boolean isBedrock(Player p) {
        return p != null && isBedrock(p.getUniqueId());
    }

    boolean isBedrock(UUID id) {
        try {
            return bridge != null && id != null && bridge.isBedrock(id);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Send any Cumulus form (used by DialogueManager Hybrid Choice Forms as well as GUI Studio). */
    boolean sendForm(UUID id, Object form) {
        return bridge != null && id != null && form != null && bridge.send(id, form);
    }

    /** Sends the menu as a form. Any thread is fine; results come back on the player's thread. */
    void open(Player p, MenuDef menu) {
        if (!canSendForms()) {
            if (bridge != null) bridge.send(p.getUniqueId(), null);
            return;
        }
        CumulusForms.open(this, p, menu);
    }

    /** Prevents Bedrock JSON UI strtod() / #property expression parsing from swallowing labels starting with #, $, symbols, or digits. */
    private static String safeBedrockText(String text, String hexColor) {
        if (text == null || text.isEmpty()) return "";
        if (text.charAt(0) == '§') return text;
        int idx = 0;
        while (idx < text.length() && Character.isWhitespace(text.charAt(idx))) idx++;
        if (idx >= text.length()) return text;
        char c = text.charAt(idx);
        if (c == '#' || c == '$' || c == '@' || c == '%' || !Character.isLetter(c)) {
            return "§" + nearestBedrockColor(hexColor) + text;
        }
        return text;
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
        int bestIdx = 15;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < pal.length; i++) {
            int dr = r - pal[i][0], dg = g - pal[i][1], db = b - pal[i][2];
            int dist = dr * dr + dg * dg + db * db;
            if (dist < bestDist) { bestDist = dist; bestIdx = i; }
        }
        return codes[bestIdx];
    }

    private void clicked(Player p, MenuDef menu, int slot) {
        if (!p.isOnline()) return;
        MenuDef.Element e = menu.bySlot(slot);
        if (e != null && e.type == MenuDef.Type.INPUT) {
            openInputForm(p, menu, e);
            return;
        }
        if (e == null || e.type != MenuDef.Type.BUTTON || !ConditionEval.all(plugin, p, e.visibility)) {
            // a text slot (not clickable in our pack) or an unknown button: show the menu again
            Sched.entityLater(plugin, p, 1, () -> open(p, menu));
            return;
        }
        Actions.After after = Actions.run(plugin, p, menu, e, true);
        if (after == Actions.After.CLOSE) {
            plugin.fireCloseEvent(p, menu.id, MenuCloseEvent.Reason.BUTTON_CLOSE, true);
            plugin.clearBedrockSession(p.getUniqueId());
        } else if (after == Actions.After.STAY) {
            // a form closes on every click: show the same page again unless the button closes it or opens another
            Sched.entityLater(plugin, p, 1, () -> open(p, menu));
        }
    }

    /** Native Bedrock Cumulus CustomForm dialog for interactive number / slider / text inputs. */
    void openInputForm(Player p, MenuDef menu, MenuDef.Element el) {
        if (!p.isOnline() || !canSendForms()) return;
        CumulusForms.openInputForm(this, p, menu, el);
    }

    /** Opens an in-place animated crate spin on the same Bedrock menu page and awards the server-rolled outcome. */
    void openSpinForm(Player p, MenuDef menu, MenuDef.Element rouletteEl) {
        if (!p.isOnline() || !canSendForms() || rouletteEl.rewards.isEmpty()) return;
        CumulusForms.openSpinForm(this, p, menu, rouletteEl);
    }

    /** Isolated Cumulus form builder (never loaded when neither Floodgate nor Geyser-Spigot is on this server). */
    private static final class CumulusForms {
        static void open(BedrockMenus bm, Player p, MenuDef menu) {
            KaizerCorePlugin plugin = bm.plugin;
            if (!plugin.fireOpenEvent(p, menu, true)) return;
            plugin.setBedrockMenu(p.getUniqueId(), menu.id);
            plugin.hudMap().openedMenu(p);
            org.geysermc.cumulus.form.SimpleForm.Builder b = org.geysermc.cumulus.form.SimpleForm.builder()
                    .title(menu.bedrockTitle)
                    .content("");
            addMenuSlotButtons(bm, b, p, menu);
            b.validResultHandler(res -> {
                int id = res.clickedButtonId();
                Sched.entity(plugin, p, () -> bm.clicked(p, menu, id));
            });
            b.closedOrInvalidResultHandler(() -> Sched.entity(plugin, p, () -> {
                plugin.fireCloseEvent(p, menu.id, MenuCloseEvent.Reason.BEDROCK_DISMISSED, true);
                plugin.clearBedrockSession(p.getUniqueId());
            }));
            org.geysermc.cumulus.form.Form form = b.build();
            if (!bm.bridge.send(p.getUniqueId(), form)) {
                plugin.getLogger().warning("Could not send menu " + menu.id + " to Bedrock player " + p.getName());
                plugin.clearBedrockSession(p.getUniqueId());
                return;
            }
            Actions.playSound(p, menu.openSound);
        }

        private static void addMenuSlotButtons(BedrockMenus bm, org.geysermc.cumulus.form.SimpleForm.Builder b, Player p, MenuDef menu) {
            KaizerCorePlugin plugin = bm.plugin;
            String[] slots = new String[Math.max(0, menu.bedrockSlots)];
            String[] slotImages = new String[slots.length];
            for (int i = 0; i < slots.length; i++) slots[i] = String.format("kzs%02d|", i);
            for (MenuDef.Element e : menu.elements) {
                if (e.bedrockSlot < 0 || e.bedrockSlot >= slots.length) continue;
                if (!ConditionEval.all(plugin, p, e.visibility)) {
                    slots[e.bedrockSlot] = String.format("kzh%02d|", e.bedrockSlot);
                    continue;
                }
                if (e.type == MenuDef.Type.MAP) {
                    slots[e.bedrockSlot] = String.format("kzs%02d|", e.bedrockSlot)
                            + ("world".equalsIgnoreCase(e.mapMode) ? plugin.hudMap().worldSnapshot(p, e) : plugin.hudMap().snapshot(p, e));
                    continue;
                }
                if (e.type == MenuDef.Type.ITEM) {
                    slots[e.bedrockSlot] = String.format("kzs%02d|", e.bedrockSlot);
                    slotImages[e.bedrockSlot] = !e.bedrockTexture.isEmpty() ? e.bedrockTexture : Items.bedrockTextureOf(plugin, p, e.item);
                    continue;
                }
                if (e.type != MenuDef.Type.BUTTON && e.type != MenuDef.Type.TEXT && e.type != MenuDef.Type.INPUT) {
                    slots[e.bedrockSlot] = String.format("kzs%02d|", e.bedrockSlot);
                    continue;
                }
                String dyn = plugin.dynamicText(p, e.id);
                String raw;
                if (e.type == MenuDef.Type.INPUT) {
                    String cur = plugin.getSessionVar(p.getUniqueId(), e.varName, e.defaultValue);
                    raw = dyn != null ? dyn : ((e.prefix != null ? e.prefix : "") + cur + (e.suffix != null ? e.suffix : ""));
                } else {
                    raw = dyn != null ? dyn : (e.type == MenuDef.Type.BUTTON ? e.label : e.text);
                }
                String elCol = e.type == MenuDef.Type.BUTTON ? e.labelColor
                        : (e.type == MenuDef.Type.INPUT ? e.textColor : e.color);
                String resolved = safeBedrockText(Texts.section(plugin.resolveText(p, raw)), elCol);
                if (e.type == MenuDef.Type.BUTTON && e.isToggle()) {
                    boolean isOn = plugin.getToggle(p, e);
                    slots[e.bedrockSlot] = String.format("kzs%02d:%d|", e.bedrockSlot, isOn ? 1 : 0) + resolved;
                } else {
                    slots[e.bedrockSlot] = String.format("kzs%02d|", e.bedrockSlot) + resolved;
                }
            }
            for (int i = 0; i < slots.length; i++) {
                if (slotImages[i] != null && !slotImages[i].isBlank()) {
                    b.button(slots[i], org.geysermc.cumulus.util.FormImage.of(org.geysermc.cumulus.util.FormImage.Type.PATH, slotImages[i]));
                } else {
                    b.button(slots[i]);
                }
            }
        }

        static void openInputForm(BedrockMenus bm, Player p, MenuDef menu, MenuDef.Element el) {
            KaizerCorePlugin plugin = bm.plugin;
            String title = Texts.section(plugin.resolveText(p, el.promptTitle != null && !el.promptTitle.isBlank() ? el.promptTitle : menu.title));
            String curVal = plugin.getSessionVar(p.getUniqueId(), el.varName, el.defaultValue);
            String fieldLabel = Texts.section(plugin.resolveText(p, (el.name != null && !el.name.isBlank() ? el.name : el.varName)));
            boolean sliderMode = "slider".equals(el.inputType);

            org.geysermc.cumulus.form.CustomForm.Builder cb = org.geysermc.cumulus.form.CustomForm.builder().title(title);
            if (sliderMode) {
                float min = (float) el.inputMin;
                float max = (float) Math.max(el.inputMin + 1, el.inputMax);
                float step = (float) Math.max(0.01, el.inputStep);
                float defNum = min;
                try { defNum = Math.max(min, Math.min(max, Float.parseFloat(curVal))); } catch (NumberFormatException ignored) {}
                cb.slider(fieldLabel, min, max, step, defNum);
            } else {
                cb.input(fieldLabel, Texts.section(el.placeholder != null ? el.placeholder : ""), curVal != null ? curVal : "");
            }

            cb.validResultHandler(res -> Sched.entity(plugin, p, () -> {
                String out;
                if (sliderMode) {
                    float fv = res.asSlider(0);
                    out = KaizerCorePlugin.formatNumber(fv);
                } else {
                    String rawIn = res.asInput(0);
                    String trimmed = rawIn == null ? "" : rawIn.trim();
                    if (!"text".equals(el.inputType)) {
                        try {
                            double n = Double.parseDouble(trimmed.replace(",", ""));
                            n = Math.max(el.inputMin, Math.min(el.inputMax, n));
                            out = KaizerCorePlugin.formatNumber(n);
                        } catch (NumberFormatException ex) {
                            out = curVal;
                        }
                    } else {
                        out = trimmed;
                    }
                }
                plugin.setSessionVar(p.getUniqueId(), el.varName, out);
                if (el.actions != null && !el.actions.isEmpty()) {
                    Actions.After after = Actions.run(plugin, p, menu, el, true);
                    if (after == Actions.After.CLOSE) {
                        plugin.fireCloseEvent(p, menu.id, MenuCloseEvent.Reason.BUTTON_CLOSE, true);
                        plugin.clearBedrockSession(p.getUniqueId());
                        return;
                    } else if (after == Actions.After.OPENED_OTHER) {
                        return;
                    }
                }
                Sched.entityLater(plugin, p, 1, () -> bm.open(p, menu));
            }));

            cb.closedOrInvalidResultHandler(() -> Sched.entityLater(plugin, p, 1, () -> bm.open(p, menu)));
            if (!bm.bridge.send(p.getUniqueId(), cb.build())) {
                Sched.entityLater(plugin, p, 1, () -> bm.open(p, menu));
            }
        }

        static void openSpinForm(BedrockMenus bm, Player p, MenuDef menu, MenuDef.Element rouletteEl) {
            KaizerCorePlugin plugin = bm.plugin;
            boolean isWin = RoulettePart.rollIsWin(rouletteEl);
            MenuDef.Reward winner = RoulettePart.rollWinner(rouletteEl.rewards);
            MenuDef.Reward shown = isWin ? winner : RoulettePart.MISS_CARD;
            String winnerTex = Items.bedrockTextureOf(plugin, p, shown.item());
            String ns = !menu.titleNamespace().isEmpty() ? menu.titleNamespace() : plugin.studioOf(menu).namespace;
            String title = "kz:" + ns + ":spin:" + menu.id + ":" + rouletteEl.id + (isWin ? "|" : "|MISS");

            java.util.concurrent.atomic.AtomicBoolean granted = new java.util.concurrent.atomic.AtomicBoolean(false);
            Runnable grant = () -> {
                if (!granted.compareAndSet(false, true)) return;
                if (isWin) {
                    plugin.setSessionVar(p.getUniqueId(), "reward_id", winner.id());
                    plugin.setSessionVar(p.getUniqueId(), "reward_name", winner.name());
                    plugin.setSessionVar(p.getUniqueId(), "reward_item", winner.item());
                    Actions.playSound(p, rouletteEl.winSound);
                    Actions.runList(plugin, p, menu, winner.actions(), true);
                } else {
                    plugin.setSessionVar(p.getUniqueId(), "reward_id", "miss");
                    plugin.setSessionVar(p.getUniqueId(), "reward_name", "MISS");
                    plugin.setSessionVar(p.getUniqueId(), "reward_item", "");
                    Actions.playSound(p, rouletteEl.loseSound);
                    if (rouletteEl.loseMessage != null && !rouletteEl.loseMessage.isBlank()) {
                        p.sendMessage(Texts.component(plugin.resolveText(p, rouletteEl.loseMessage)));
                    }
                }
            };

            long ticks = Math.max(20L, Math.round(rouletteEl.durationSec * 20.0));
            double[] tickFracs = {0.10, 0.22, 0.36, 0.52, 0.70, 0.86};
            for (int i = 0; i < tickFracs.length; i++) {
                final float mul = 0.85f + i * 0.11f;
                long dt = Math.max(2L, Math.round(ticks * tickFracs[i]));
                Sched.entityLater(plugin, p, dt, () -> {
                    if (p.isOnline() && !granted.get()) Actions.playSoundPitch(p, rouletteEl.tickSound, mul);
                });
            }
            Sched.entityLater(plugin, p, ticks, () -> { if (p.isOnline()) grant.run(); });

            org.geysermc.cumulus.form.SimpleForm.Builder b = org.geysermc.cumulus.form.SimpleForm.builder().title(title).content("");
            addMenuSlotButtons(bm, b, p, menu);
            int winSlot = Math.max(0, menu.bedrockSlots);
            String rawResult = isWin ? ("&a&l" + winner.name()) : "&c&lMISS! Try Again";
            String resHex = isWin ? "#55ff55" : "#ff5555";
            String btnText = String.format("kzs%02d|", winSlot) + safeBedrockText(Texts.section(rawResult), resHex);
            if (winnerTex != null && !winnerTex.isBlank()) {
                b.button(btnText, org.geysermc.cumulus.util.FormImage.of(org.geysermc.cumulus.util.FormImage.Type.PATH, winnerTex));
            } else {
                b.button(btnText);
            }

            b.validResultHandler(res -> Sched.entity(plugin, p, () -> {
                grant.run();
                int id = res.clickedButtonId();
                if (id >= 0 && id < menu.bedrockSlots) bm.clicked(p, menu, id);
                else bm.open(p, menu);
            }));
            b.closedOrInvalidResultHandler(() -> Sched.entity(plugin, p, () -> {
                grant.run();
                plugin.fireCloseEvent(p, menu.id, MenuCloseEvent.Reason.BEDROCK_DISMISSED, true);
                plugin.clearBedrockSession(p.getUniqueId());
            }));
            if (!bm.bridge.send(p.getUniqueId(), b.build())) {
                grant.run();
                Sched.entityLater(plugin, p, 1, () -> bm.open(p, menu));
            }
        }
    }

    /* Each bridge is its own class so only the installed plugin's classes are loaded */

    static final class FloodgateBridge implements Bridge {
        public boolean isBedrock(UUID id) { return org.geysermc.floodgate.api.FloodgateApi.getInstance().isFloodgatePlayer(id); }
        public boolean send(UUID id, Object form) { return org.geysermc.floodgate.api.FloodgateApi.getInstance().sendForm(id, (org.geysermc.cumulus.form.Form) form); }
        public String name() { return "Floodgate"; }
    }

    static final class GeyserBridge implements Bridge {
        public boolean isBedrock(UUID id) { return org.geysermc.geyser.api.GeyserApi.api().isBedrockPlayer(id); }
        public boolean send(UUID id, Object form) { return org.geysermc.geyser.api.GeyserApi.api().sendForm(id, (org.geysermc.cumulus.form.Form) form); }
        public String name() { return "Geyser"; }
    }

    /**
     * Geyser on the proxy and no Floodgate here: KaizerProxy says who is a Bedrock player, but forms need
     * Floodgate on this server (Geyser's own proxy setup: Floodgate on the proxy AND every backend). Sending
     * "succeeds" so callers do not retry in a loop; the console says what is missing once.
     */
    static final class ProxyBridge implements Bridge {
        private final KaizerCorePlugin plugin;
        private volatile boolean warned;

        ProxyBridge(KaizerCorePlugin plugin) {
            this.plugin = plugin;
        }

        public boolean isBedrock(UUID id) { return ProxyLink.isBedrock(id); }

        public boolean canSendForms() { return false; }

        public boolean send(UUID id, Object form) {
            if (!warned) {
                warned = true;
                plugin.getLogger().warning("A Bedrock menu/form could not open: Geyser runs on the proxy and Floodgate is not on this server."
                        + " Install Floodgate on this server too (with the proxy's key.pem) - Geyser's standard proxy setup.");
            }
            return true;
        }

        public String name() { return "KaizerProxy (no Floodgate here: forms off)"; }
    }
}
