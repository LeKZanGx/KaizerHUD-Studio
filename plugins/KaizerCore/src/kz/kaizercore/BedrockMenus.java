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
    private final java.util.Map<UUID, String> openDropdown = new java.util.concurrent.ConcurrentHashMap<>();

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

    private int resolveControlIndex(Player p, MenuDef.Element e) {
        java.util.List<String> vals = e.controlValues;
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

    private void clicked(Player p, MenuDef menu, int slot) {
        if (!p.isOnline()) return;
        // 1. Check inline control zones & expanded dropdown popup options first (100% in-place parity with Java)
        for (MenuDef.Element ce : menu.elements) {
            if (ce.type != MenuDef.Type.CONTROL || ce.bedrockControl == null || !ConditionEval.all(plugin, p, ce.visibility)) continue;
            MenuDef.BedrockControl bc = ce.bedrockControl;
            if (bc.popup() != null && ce.id.equals(openDropdown.get(p.getUniqueId()))) {
                for (MenuDef.BedrockPopupItem it : bc.popup().items()) {
                    if (it.slot() == slot) {
                        openDropdown.remove(p.getUniqueId());
                        plugin.setControlValue(p, ce, it.val());
                        finishControlClick(p, menu, ce);
                        return;
                    }
                }
            }
            for (MenuDef.BedrockZone z : bc.zones()) {
                if (z.slot() != slot) continue;
                if ("dropdown".equals(z.op())) {
                    if (ce.id.equals(openDropdown.get(p.getUniqueId()))) openDropdown.remove(p.getUniqueId());
                    else openDropdown.put(p.getUniqueId(), ce.id);
                    Sched.entityLater(plugin, p, 1, () -> open(p, menu));
                    return;
                }
                openDropdown.remove(p.getUniqueId());
                java.util.List<String> vals = ce.controlValues;
                if (vals != null && !vals.isEmpty()) {
                    int curIdx = resolveControlIndex(p, ce);
                    String cur = vals.get(curIdx);
                    String next = switch (z.op()) {
                        case "prev" -> vals.get(Math.max(0, curIdx - 1));
                        case "next" -> vals.get(Math.min(vals.size() - 1, curIdx + 1));
                        case "toggle" -> "on".equals(cur) && vals.contains("off") ? "off" : (vals.contains("on") ? "on" : vals.get((curIdx + 1) % vals.size()));
                        default -> (z.val() != null && !z.val().isEmpty()) ? z.val() : cur;
                    };
                    plugin.setControlValue(p, ce, next);
                }
                finishControlClick(p, menu, ce);
                return;
            }
        }
        openDropdown.remove(p.getUniqueId());
        MenuDef.Element e = menu.bySlot(slot);
        if (e != null && e.type == MenuDef.Type.INPUT) {
            openInputForm(p, menu, e);
            return;
        }
        if (e != null && e.type == MenuDef.Type.CONTROL && ConditionEval.all(plugin, p, e.visibility)) {
            if ("switch".equals(e.controlKind) || "checkbox".equals(e.controlKind)) {
                String cur = plugin.getSessionVar(p.getUniqueId(), e.varName, e.defaultValue);
                boolean isOn = "on".equalsIgnoreCase(cur) || "true".equalsIgnoreCase(cur) || "1".equals(cur);
                plugin.setControlValue(p, e, isOn ? "off" : "on");
                finishControlClick(p, menu, e);
                return;
            }
            openControlForm(p, menu, e);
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

    private void finishControlClick(Player p, MenuDef menu, MenuDef.Element e) {
        Actions.After after = e.actions.isEmpty() && e.onActions.isEmpty() && e.offActions.isEmpty()
                ? Actions.After.STAY : Actions.run(plugin, p, menu, e, true);
        if (after == Actions.After.CLOSE) {
            openDropdown.remove(p.getUniqueId());
            plugin.fireCloseEvent(p, menu.id, MenuCloseEvent.Reason.BUTTON_CLOSE, true);
            plugin.clearBedrockSession(p.getUniqueId());
        } else if (after == Actions.After.STAY) {
            Sched.entityLater(plugin, p, 1, () -> open(p, menu));
        } else if (after == Actions.After.OPENED_OTHER) {
            openDropdown.remove(p.getUniqueId());
        }
    }

    /** Native Bedrock Cumulus CustomForm dialog for interactive number / slider / text inputs. */
    void openInputForm(Player p, MenuDef menu, MenuDef.Element el) {
        if (!p.isOnline() || !canSendForms()) return;
        CumulusForms.openInputForm(this, p, menu, el);
    }

    void openSellPriceForm(Player p, MenuDef menu, org.bukkit.inventory.ItemStack hand) {
        if (!p.isOnline() || !canSendForms()) return;
        CumulusForms.openSellPriceForm(this, p, menu, hand);
    }

    boolean openCustomInputForm(Player p, String title, String initial, java.util.function.Consumer<String> onSubmit) {
        if (p == null || !p.isOnline() || !canSendForms() || onSubmit == null) return false;
        return CumulusForms.openCustomInputForm(this, p, title, initial, onSubmit);
    }

    /** Native Bedrock Cumulus CustomForm dialog for inline controls (slider / stepper / segmented / dropdown). */
    void openControlForm(Player p, MenuDef menu, MenuDef.Element el) {
        if (!p.isOnline() || !canSendForms()) return;
        CumulusForms.openControlForm(this, p, menu, el);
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
                bm.openDropdown.remove(p.getUniqueId());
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
                if (e.type == MenuDef.Type.CONTROL && e.bedrockControl != null) {
                    MenuDef.BedrockControl bc = e.bedrockControl;
                    boolean vis = ConditionEval.all(plugin, p, e.visibility);
                    if (!vis) {
                        if (bc.visualSlot() >= 0 && bc.visualSlot() < slots.length) slots[bc.visualSlot()] = String.format("kzh%02d|", bc.visualSlot());
                        for (MenuDef.BedrockZone z : bc.zones()) {
                            if (z.slot() >= 0 && z.slot() < slots.length) slots[z.slot()] = String.format("kzh%02d|", z.slot());
                        }
                        if (bc.popup() != null) {
                            int pv = bc.popup().visualSlot();
                            if (pv >= 0 && pv < slots.length) slots[pv] = String.format("kzh%02d|", pv);
                            for (MenuDef.BedrockPopupItem it : bc.popup().items()) {
                                if (it.slot() >= 0 && it.slot() < slots.length) slots[it.slot()] = String.format("kzh%02d|", it.slot());
                            }
                        }
                        continue;
                    }
                    int curIdx = bm.resolveControlIndex(p, e);
                    if (bc.visualSlot() >= 0 && bc.visualSlot() < slots.length) {
                        slots[bc.visualSlot()] = String.format("kzs%02d|", bc.visualSlot());
                        slotImages[bc.visualSlot()] = bc.texPrefix() + "_s" + curIdx;
                    }
                    for (MenuDef.BedrockZone z : bc.zones()) {
                        if (z.slot() >= 0 && z.slot() < slots.length) slots[z.slot()] = String.format("kzs%02d|", z.slot());
                    }
                    if (bc.popup() != null) {
                        boolean ddOpen = e.id.equals(bm.openDropdown.get(p.getUniqueId()));
                        int pv = bc.popup().visualSlot();
                        if (pv >= 0 && pv < slots.length) {
                            slots[pv] = String.format(ddOpen ? "kzs%02d|" : "kzh%02d|", pv);
                            if (ddOpen) slotImages[pv] = bc.texPrefix() + "_pop_s" + curIdx;
                        }
                        for (MenuDef.BedrockPopupItem it : bc.popup().items()) {
                            if (it.slot() >= 0 && it.slot() < slots.length) {
                                slots[it.slot()] = String.format(ddOpen ? "kzs%02d|" : "kzh%02d|", it.slot());
                            }
                        }
                    }
                    continue;
                }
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
                    org.bukkit.inventory.ItemStack dynStack = plugin.dynamicItem(p, e.id);
                    slotImages[e.bedrockSlot] = (dynStack != null && !dynStack.getType().isAir())
                            ? Items.bedrockTextureOfStack(plugin, dynStack)
                            : (!e.bedrockTexture.isEmpty() ? e.bedrockTexture : Items.bedrockTextureOf(plugin, p, e.item));
                    continue;
                }
                if (e.type != MenuDef.Type.BUTTON && e.type != MenuDef.Type.TEXT && e.type != MenuDef.Type.INPUT && e.type != MenuDef.Type.CONTROL) {
                    slots[e.bedrockSlot] = String.format("kzs%02d|", e.bedrockSlot);
                    continue;
                }
                String dyn = plugin.dynamicText(p, e.id);
                String raw;
                if (e.type == MenuDef.Type.INPUT) {
                    String cur = plugin.getSessionVar(p.getUniqueId(), e.varName, e.defaultValue);
                    raw = dyn != null ? dyn : ((e.prefix != null ? e.prefix : "") + cur + (e.suffix != null ? e.suffix : ""));
                } else if (e.type == MenuDef.Type.CONTROL) {
                    String cur = plugin.getSessionVar(p.getUniqueId(), e.varName, e.defaultValue);
                    if ("switch".equals(e.controlKind)) {
                        boolean isOn = "on".equalsIgnoreCase(cur) || "true".equalsIgnoreCase(cur) || "1".equals(cur);
                        raw = isOn ? ("§a" + e.controlOnLabel) : ("§7" + e.controlOffLabel);
                    } else if ("checkbox".equals(e.controlKind)) {
                        boolean isOn = "on".equalsIgnoreCase(cur) || "true".equalsIgnoreCase(cur) || "1".equals(cur);
                        raw = (isOn ? "§a[✓] " : "§7[ ] ") + (isOn ? e.controlOnLabel : e.controlOffLabel);
                    } else {
                        raw = e.choiceLabel(cur) + (e.controlUnit != null ? e.controlUnit : "");
                    }
                } else {
                    raw = dyn != null ? dyn : (e.type == MenuDef.Type.BUTTON ? e.label : e.text);
                }
                String elCol = e.type == MenuDef.Type.BUTTON ? e.labelColor
                        : ((e.type == MenuDef.Type.INPUT || e.type == MenuDef.Type.CONTROL) ? e.textColor : e.color);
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
                Sched.entityLater(plugin, p, 1, () -> plugin.openBedrock(p, menu));
            }));

            cb.closedOrInvalidResultHandler(() -> Sched.entityLater(plugin, p, 1, () -> plugin.openBedrock(p, menu)));
            if (!bm.bridge.send(p.getUniqueId(), cb.build())) {
                Sched.entityLater(plugin, p, 1, () -> plugin.openBedrock(p, menu));
            }
        }

        static void openSellPriceForm(BedrockMenus bm, Player p, MenuDef menu, org.bukkit.inventory.ItemStack hand) {
            KaizerCorePlugin plugin = bm.plugin;
            String itemName = hand.getType().getKey().getKey().replace('_', ' ');
            org.bukkit.inventory.meta.ItemMeta meta = hand.getItemMeta();
            if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
                String s = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(meta.displayName()).trim();
                if (!s.isEmpty()) itemName = s;
            }
            org.geysermc.cumulus.form.CustomForm.Builder cb = org.geysermc.cumulus.form.CustomForm.builder()
                    .title("Sell Hand Item")
                    .input("Sell price for " + itemName + " x" + hand.getAmount(), "e.g. 5000", "1000");
            cb.validResultHandler(res -> Sched.entity(plugin, p, () -> {
                String raw = res.asInput(0);
                String val = raw == null ? "" : raw.trim();
                if (plugin.auctions() != null && !val.isEmpty()) {
                    plugin.auctions().handleAction(p, "sell:" + val, () -> plugin.refreshOpenForPlayer(p));
                }
                Sched.entityLater(plugin, p, 2, () -> plugin.openBedrock(p, menu));
            }));
            cb.closedOrInvalidResultHandler(() -> Sched.entityLater(plugin, p, 1, () -> plugin.openBedrock(p, menu)));
            if (!bm.bridge.send(p.getUniqueId(), cb.build())) {
                Sched.entityLater(plugin, p, 1, () -> plugin.openBedrock(p, menu));
            }
        }

        static boolean openCustomInputForm(BedrockMenus bm, Player p, String titleRaw, String initial,
                                           java.util.function.Consumer<String> onSubmit) {
            KaizerCorePlugin plugin = bm.plugin;
            String title = Texts.section(plugin.resolveText(p, titleRaw == null || titleRaw.isBlank() ? "Input" : titleRaw));
            org.geysermc.cumulus.form.CustomForm.Builder cb = org.geysermc.cumulus.form.CustomForm.builder()
                    .title(title)
                    .input("", "", initial == null ? "" : initial);
            cb.validResultHandler(res -> Sched.entity(plugin, p, () -> {
                String val = res.asInput(0);
                try { onSubmit.accept(val == null ? "" : val); }
                catch (Throwable t) { plugin.getLogger().warning("openInput callback error: " + t.getMessage()); }
                if (plugin.bedrockHud() != null && plugin.bedrockHud().isOpen(p)) {
                    Sched.entityLater(plugin, p, 1, () -> plugin.bedrockHud().rearm(p));
                }
            }));
            cb.closedOrInvalidResultHandler(() -> Sched.entity(plugin, p, () -> {
                if (plugin.bedrockHud() != null && plugin.bedrockHud().isOpen(p)) {
                    Sched.entityLater(plugin, p, 1, () -> plugin.bedrockHud().rearm(p));
                }
            }));
            return bm.bridge.send(p.getUniqueId(), cb.build());
        }

        static void openControlForm(BedrockMenus bm, Player p, MenuDef menu, MenuDef.Element el) {
            KaizerCorePlugin plugin = bm.plugin;
            java.util.List<String> vals = el.controlValues;
            if (vals == null || vals.isEmpty()) {
                Sched.entityLater(plugin, p, 1, () -> bm.open(p, menu));
                return;
            }
            String title = Texts.section(plugin.resolveText(p, (el.name != null && !el.name.isBlank() ? el.name : menu.title)));
            String curVal = plugin.getSessionVar(p.getUniqueId(), el.varName, el.defaultValue);
            int curIdx = 0;
            for (int i = 0; i < vals.size(); i++) {
                if (vals.get(i).equalsIgnoreCase(curVal)) { curIdx = i; break; }
            }
            boolean isSlider = "slider".equals(el.controlKind) || "stepper".equals(el.controlKind);
            java.util.List<String> labels = new java.util.ArrayList<>(vals.size());
            String unit = el.controlUnit != null ? el.controlUnit : "";
            for (String v : vals) labels.add(isSlider && !unit.isEmpty() ? (v + unit) : el.choiceLabel(v));

            org.geysermc.cumulus.form.CustomForm.Builder cb = org.geysermc.cumulus.form.CustomForm.builder().title(title);
            if (isSlider) {
                cb.stepSlider(title, labels, curIdx);
            } else {
                cb.dropdown(title, labels, curIdx);
            }
            cb.validResultHandler(res -> Sched.entity(plugin, p, () -> {
                int pickedIdx = isSlider ? res.asStepSlider(0) : res.asDropdown(0);
                if (pickedIdx >= 0 && pickedIdx < vals.size()) {
                    plugin.setControlValue(p, el, vals.get(pickedIdx));
                }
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
