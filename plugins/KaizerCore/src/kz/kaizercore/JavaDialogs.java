package kz.kaizercore;

import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import kz.kaizercore.api.event.MenuCloseEvent;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.api.BinaryTagHolder;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.Input;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInputEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Real mouse" Java menus built on Minecraft's native Dialog screen (Paper 1.21.6+).
 * Also hosts the Phase 0 {@code /kcore mousetest} harness.
 */
final class JavaDialogs implements Listener {

    static final Key CLICK = Key.key("kaizercore", "menu");
    private static final Key TEST_FONT = Key.key("kztest", "dlg");
    private static final Key TEST_SPACE_FONT = Key.key("kztest", "dlg_sp");

    private static final Pattern N = Pattern.compile("n:\"?([0-9a-zA-Z]+)\"?");
    private static final Pattern I = Pattern.compile("i:(-?\\d+)");

    private static final String THAI_SAMPLE = "ผู้ขาย ราคา เวลาที่เหลือ 1,500";

    private static final int CT_ELEMENT = 0;
    private static final int CT_CONTROL = 1;
    private static final int CT_DROPDOWN_PICK = 2;
    private static final int CT_DROPDOWN_DISMISS = 3;

    private record ClickTarget(int kind, int elIdx, String op, String val) {}

    private static final class Open {
        MenuDef menu;
        final String nonce;
        Component last;
        long lastClickMs;
        long sentMs;
        boolean alive = true;
        String openDropdownId;
        List<ClickTarget> zones = List.of();

        Open(MenuDef menu, String nonce) {
            this.menu = menu;
            this.nonce = nonce;
        }
    }

    private record CustomInputPending(String nonce, java.util.function.Consumer<String> onSubmit) {}

    private final Map<UUID, CustomInputPending> customInputs = new ConcurrentHashMap<>();

    private enum TestSize {
        SMALL("small", 388, 162),
        MEDIUM("medium", 388, 243),
        LARGE("large", 600, 279);

        final String name;
        final int width, height, lines;

        TestSize(String name, int width, int height) {
            this.name = name;
            this.width = width;
            this.height = height;
            this.lines = height / DialogCanvas.ROW;
        }

        static TestSize parse(String raw) {
            if (raw == null) return SMALL;
            return switch (raw.toLowerCase(Locale.ROOT)) {
                case "medium", "med", "m" -> MEDIUM;
                case "large", "big", "l" -> LARGE;
                default -> SMALL;
            };
        }
    }

    private static final class TestSession {
        final TestSize size;
        final String nonce;
        int clicks;
        String lastClicked = "none";
        long lastClickMs;

        TestSession(TestSize size, String nonce) {
            this.size = size;
            this.nonce = nonce;
        }
    }

    private final KaizerCorePlugin plugin;
    private final Map<UUID, Open> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, TestSession> testSessions = new ConcurrentHashMap<>();
    private final Set<String> warnedMenus = ConcurrentHashMap.newKeySet();

    JavaDialogs(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void register() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** True when the player's client version supports Minecraft's Dialog screen (1.21.6+). */
    boolean supports(Player p) {
        if (p == null) return false;
        if (CameraHook.available()) {
            try {
                Boolean ok = PeVersionHook.isAtLeast1_21_6(p);
                if (ok != null) return ok;
            } catch (Throwable ignored) {}
        }
        // Without PacketEvents (or unknown version), assume supported unless ViaVersion may admit older clients
        return !Bukkit.getPluginManager().isPluginEnabled("ViaVersion");
    }

    /** Isolated PacketEvents version check (never loaded when PacketEvents is absent). */
    private static final class PeVersionHook {
        static Boolean isAtLeast1_21_6(Player p) {
            var cv = com.github.retrooper.packetevents.PacketEvents.getAPI().getPlayerManager().getClientVersion(p);
            if (cv == null || cv == com.github.retrooper.packetevents.protocol.player.ClientVersion.UNKNOWN) return null;
            return cv.isNewerThanOrEquals(com.github.retrooper.packetevents.protocol.player.ClientVersion.V_1_21_6);
        }
    }

    boolean isOpen(Player p) {
        if (p == null) return false;
        Open o = sessions.get(p.getUniqueId());
        return o != null && o.alive;
    }

    String currentMenuId(Player p) {
        if (p == null) return null;
        Open o = sessions.get(p.getUniqueId());
        return o != null && o.alive ? o.menu.id : null;
    }

    /** Must run on the player's thread. */
    void open(Player p, MenuDef menu) {
        testSessions.remove(p.getUniqueId());
        if (!plugin.fireOpenEvent(p, menu, false)) return;
        Open prev = sessions.get(p.getUniqueId());
        if (prev != null && prev.alive) {
            prev.alive = false;
            if (!prev.menu.id.equals(menu.id)) {
                plugin.fireCloseEvent(p, prev.menu.id, MenuCloseEvent.Reason.SWITCH_MENU, false);
            }
        }
        Open o = new Open(menu, newNonce());
        sessions.put(p.getUniqueId(), o);
        send(p, o, true);
        Actions.playSound(p, menu.openSound);
    }

    /** Redraws the current menu and sends it only if the rendered component actually changed. */
    void refresh(Player p) {
        if (p == null || !p.isOnline()) return;
        Open o = sessions.get(p.getUniqueId());
        if (o == null || !o.alive) return;
        send(p, o, false);
    }

    /** Must run on the player's thread. Closes the game window and clears session data. */
    void close(Player p) {
        close(p, MenuCloseEvent.Reason.API);
    }

    void close(Player p, MenuCloseEvent.Reason reason) {
        if (p == null) return;
        testSessions.remove(p.getUniqueId());
        Open o = sessions.remove(p.getUniqueId());
        if (o == null) return;
        boolean wasAlive = o.alive;
        o.alive = false;
        if (p.isOnline()) {
            try { p.closeDialog(); } catch (Throwable ignored) {}
        }
        if (wasAlive) {
            plugin.fireCloseEvent(p, o.menu.id, reason, false);
        }
        clearPlayerSession(p.getUniqueId());
    }

    /**
     * Closes the game window quietly without clearing nav history or session vars
     * (used when switching from a mouse page to a hologram page or pausing for chat input).
     */
    void forget(Player p) {
        if (p == null) return;
        testSessions.remove(p.getUniqueId());
        Open o = sessions.remove(p.getUniqueId());
        if (o == null) return;
        o.alive = false;
        if (p.isOnline()) {
            try { p.closeDialog(); } catch (Throwable ignored) {}
        }
    }

    /** Marks the dialog closed locally without calling closeDialog() (e.g. inventory opened or player walked). */
    private void markDismissed(Player p, MenuCloseEvent.Reason reason, boolean fireEvent) {
        if (p == null) return;
        testSessions.remove(p.getUniqueId());
        Open o = sessions.remove(p.getUniqueId());
        if (o == null) return;
        boolean wasAlive = o.alive;
        o.alive = false;
        if (wasAlive && fireEvent) {
            plugin.fireCloseEvent(p, o.menu.id, reason, false);
        }
        clearPlayerSession(p.getUniqueId());
    }

    private void clearPlayerSession(UUID id) {
        plugin.clearHistory(id);
        plugin.clearSessionVars(id);
        plugin.clearPlayerOverrides(id);
        if (plugin.auctions() != null) plugin.auctions().clearPlayer(id);
    }

    void closeAll() {
        for (Map.Entry<UUID, Open> en : sessions.entrySet()) {
            en.getValue().alive = false;
            Player p = Bukkit.getPlayer(en.getKey());
            if (p != null && p.isOnline()) {
                try { p.closeDialog(); } catch (Throwable ignored) {}
                try { plugin.fireCloseEvent(p, en.getValue().menu.id, MenuCloseEvent.Reason.RELOAD, false); } catch (Throwable ignored) {}
            }
        }
        sessions.clear();
        for (UUID id : testSessions.keySet()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                try { p.closeDialog(); } catch (Throwable ignored) {}
            }
        }
        testSessions.clear();
    }

    /** Live Sync: reloads and redraws every open real-mouse menu matching the filter. */
    int refreshOpen(boolean studioChanged) {
        return refreshOpen(studioChanged, null, null);
    }

    int refreshOpen(boolean studioChanged, Predicate<Player> who, Set<String> ids) {
        int n = 0;
        for (Map.Entry<UUID, Open> en : sessions.entrySet()) {
            Open o = en.getValue();
            if (!o.alive) continue;
            Player p = Bukkit.getPlayer(en.getKey());
            if (p == null || !p.isOnline()) continue;
            if (who != null && !who.test(p)) continue;
            if (ids != null && !ids.contains(o.menu.id.toLowerCase(Locale.ROOT))) continue;
            MenuDef next = plugin.menuFor(p, o.menu.key(), o.menu.set());
            n++;
            Sched.entity(plugin, p, () -> {
                if (!p.isOnline() || !o.alive || sessions.get(p.getUniqueId()) != o) return;
                if (next == null) {
                    close(p, MenuCloseEvent.Reason.RELOAD);
                    return;
                }
                MenuDef.Studio st = plugin.studioOf(next);
                if (!plugin.javaRealMouse() || !next.isMouse(st) || !supports(p)) {
                    forget(p);
                    plugin.java().open(p, next);
                    return;
                }
                o.menu = next;
                o.last = null;
                send(p, o, true);
            });
        }
        return n;
    }

    /* ───────────── rendering a MenuDef ───────────── */

    private void send(Player p, Open o, boolean force) {
        MenuDef menu = o.menu;
        MenuDef.Studio st = plugin.studioOf(menu);
        if (menu.mouse == null || st == null || st.dialogFont.isEmpty() || st.dialogSpaceFont.isEmpty()) return;

        Component body = render(p, o, st);
        if (!force && body.equals(o.last)) return;
        o.last = body;
        o.sentMs = System.currentTimeMillis();

        Component title = menu.mouse.showTitle()
                ? Texts.component(plugin.resolveText(p, menu.title))
                : Component.text(" ");
        String closeLabel = menu.mouse.closeLabel();
        if (closeLabel == null || closeLabel.isEmpty()) closeLabel = "Close";
        show(p, title, body, menu.mouse.width(), closeLabel, o.nonce);
    }

    private String resolveControlValue(Player p, MenuDef.Element e) {
        MenuDef.DlgControl dc = e.dlgControl;
        if (dc == null || dc.values().isEmpty()) return "";
        String raw = plugin.getSessionVar(p.getUniqueId(), e.varName, e.defaultValue);
        if (raw == null) raw = "";
        String trimmed = raw.trim();
        for (String v : dc.values()) if (v.equals(trimmed)) return v;
        for (String v : dc.values()) if (v.equalsIgnoreCase(trimmed)) return v;
        if ("switch".equals(e.controlKind) || "checkbox".equals(e.controlKind)) {
            boolean on = "true".equalsIgnoreCase(trimmed) || "1".equals(trimmed) || "yes".equalsIgnoreCase(trimmed) || "on".equalsIgnoreCase(trimmed);
            return on && dc.values().contains("on") ? "on" : dc.values().get(0);
        }
        return dc.values().get(0);
    }

    private Component render(Player p, Open o, MenuDef.Studio st) {
        MenuDef menu = o.menu;
        MenuDef.MouseDef md = menu.mouse;
        Key dlgFont = Key.key(st.dialogFont);
        Key spaceFont = Key.key(st.dialogSpaceFont);
        DialogCanvas canvas = new DialogCanvas(md.width(), md.lines(), spaceFont);

        // 1. Draw layers bottom -> top (flattened static backgrounds + dynamic elements)
        for (MenuDef.MouseLayer layer : md.layers()) {
            if (!layer.bg().isEmpty()) {
                for (MenuDef.DlgGlyph g : layer.bg()) {
                    canvas.picture(g.x(), g.w(), g.g(), dlgFont);
                }
                continue;
            }
            if (layer.elementId().isEmpty()) continue;
            MenuDef.Element e = menu.byId(layer.elementId());
            if (e == null || !ConditionEval.all(plugin, p, e.visibility)) continue;

            if (e.type == MenuDef.Type.CONTROL && e.dlgControl != null) {
                String cur = resolveControlValue(p, e);
                List<MenuDef.DlgGlyph> stateGlyphs = e.dlgControl.states().get(cur);
                if (stateGlyphs != null) {
                    for (MenuDef.DlgGlyph g : stateGlyphs) {
                        canvas.picture(g.x(), g.w(), g.g(), dlgFont);
                    }
                }
                continue;
            }

            List<MenuDef.DlgGlyph> glyphs = (e.type == MenuDef.Type.BUTTON && e.isToggle()
                    && !plugin.getToggle(p, e) && !e.dlgOff.isEmpty())
                    ? e.dlgOff
                    : e.dlg;
            for (MenuDef.DlgGlyph g : glyphs) {
                canvas.picture(g.x(), g.w(), g.g(), dlgFont);
            }

            if (e.type == MenuDef.Type.PLAYER_HEAD && e.dlgHead != null) {
                drawPlayerHead(p, canvas, e, dlgFont);
            }

            if (e.type == MenuDef.Type.ITEM && (Items.dynamic(plugin, e.item) || plugin.dynamicItem(p, e.id) != null)) {
                drawDynamicItem(p, canvas, e, md.width(), md.lines());
            }

            if (e.dlgText != null) {
                drawLiveText(p, menu, st, canvas, e, md.width(), md.lines());
            }
        }

        // 2. Active dropdown popup overlay (drawn ON TOP of every menu layer)
        MenuDef.Element openDd = null;
        int openDdIdx = -1;
        if (o.openDropdownId != null) {
            for (int i = 0; i < menu.elements.size(); i++) {
                MenuDef.Element e = menu.elements.get(i);
                if (o.openDropdownId.equals(e.id) && e.type == MenuDef.Type.CONTROL
                        && e.dlgControl != null && e.dlgControl.popup() != null
                        && ConditionEval.all(plugin, p, e.visibility)) {
                    openDd = e;
                    openDdIdx = i;
                    break;
                }
            }
            if (openDd == null) o.openDropdownId = null;
        }

        List<ClickTarget> frameZones = new ArrayList<>();
        if (openDd != null) {
            MenuDef.DlgPopup pop = openDd.dlgControl.popup();
            String cur = resolveControlValue(p, openDd);
            for (MenuDef.DlgGlyph g : pop.bg()) {
                canvas.picture(g.x(), g.w(), g.g(), dlgFont);
            }
            for (MenuDef.DlgPopupItem it : pop.items()) {
                if (it.value().equals(cur)) {
                    for (MenuDef.DlgGlyph g : it.sel()) {
                        canvas.picture(g.x(), g.w(), g.g(), dlgFont);
                    }
                    break;
                }
            }
            // Full-canvas dismiss zone behind dropdown options, then each option on top
            int dismissId = frameZones.size();
            frameZones.add(new ClickTarget(CT_DROPDOWN_DISMISS, openDdIdx, "dismiss", ""));
            canvas.zone(dismissId, 0, 0, md.width(), md.lines() * DialogCanvas.ROW);
            for (MenuDef.DlgPopupItem it : pop.items()) {
                int zId = frameZones.size();
                frameZones.add(new ClickTarget(CT_DROPDOWN_PICK, openDdIdx, "set", it.value()));
                canvas.zone(zId, pop.x(), it.y(), pop.w(), it.h());
            }
        } else {
            // 3. Normal click zones (BUTTON, INPUT, CONTROL; top overwrites bottom)
            for (int i = 0; i < menu.elements.size(); i++) {
                MenuDef.Element e = menu.elements.get(i);
                if (!ConditionEval.all(plugin, p, e.visibility)) continue;
                if (e.type == MenuDef.Type.BUTTON || e.type == MenuDef.Type.INPUT) {
                    int zId = frameZones.size();
                    frameZones.add(new ClickTarget(CT_ELEMENT, i, "", ""));
                    canvas.zone(zId, e.x, e.y, e.w, e.h);
                } else if (e.type == MenuDef.Type.CONTROL && e.dlgControl != null) {
                    for (MenuDef.DlgZone dz : e.dlgControl.zones()) {
                        int zId = frameZones.size();
                        frameZones.add(new ClickTarget(CT_CONTROL, i, dz.op(), dz.val()));
                        canvas.zone(zId, dz.x(), dz.y(), dz.w(), dz.h());
                    }
                }
            }
        }

        o.zones = frameZones;
        return canvas.build(
                idx -> ClickEvent.custom(CLICK, tag(o.nonce, idx)),
                idx -> {
                    if (idx < 0 || idx >= frameZones.size()) return null;
                    ClickTarget ct = frameZones.get(idx);
                    if (ct.kind() == CT_DROPDOWN_DISMISS || ct.kind() == CT_DROPDOWN_PICK) return null;
                    return tooltipOf(p, menu.elements.get(ct.elIdx()));
                }
        );
    }

    private void drawLiveText(Player p, MenuDef menu, MenuDef.Studio st, DialogCanvas canvas,
                              MenuDef.Element e, int menuW, int menuLines) {
        String dyn = plugin.dynamicText(p, e.id);
        String raw;
        if (e.type == MenuDef.Type.INPUT) {
            String cur = plugin.getSessionVar(p.getUniqueId(), e.varName, e.defaultValue);
            raw = dyn != null ? dyn : ((e.prefix != null ? e.prefix : "") + cur + (e.suffix != null ? e.suffix : ""));
        } else {
            raw = dyn != null ? dyn : (e.type == MenuDef.Type.BUTTON ? e.label : e.text);
        }
        String resolved = plugin.resolveText(p, raw);
        if (resolved.isEmpty()) return;

        String color = e.type == MenuDef.Type.BUTTON ? e.labelColor
                : (e.type == MenuDef.Type.INPUT ? e.textColor : e.color);
        boolean shadow = e.type == MenuDef.Type.BUTTON ? e.labelShadow
                : (e.type == MenuDef.Type.INPUT || e.shadow);
        String align = e.type == MenuDef.Type.TEXT ? e.align : "center";

        Component comp = Texts.component(resolved, color);
        if (!shadow) comp = comp.shadowColor(ShadowColor.none());

        MenuDef.DlgText dt = e.dlgText;
        int top = dt.y();
        boolean ascii = TextWidth.isAsciiOnly(comp);
        int line;
        Key textFont = null;
        if (ascii && !st.dialogTextFont.isEmpty()) {
            line = Math.floorDiv(top, DialogCanvas.ROW);
            int shift = top - line * DialogCanvas.ROW;
            textFont = Key.key(st.dialogTextFont + shift);
        } else {
            line = (int) Math.round(top / (double) DialogCanvas.ROW);
        }
        if (line < 0 || line >= menuLines) return;

        double boxMax = Math.max(6, Math.min(dt.w(), menuW - Math.max(0, dt.x())));
        TextWidth.Prepared prep = TextWidth.prepare(comp, textFont, boxMax);
        if (prep.hadUnsupported() && warnedMenus.add(menu.key())) {
            plugin.getLogger().warning("Menu '" + menu.key()
                    + "' has live text characters outside the ASCII/Thai width table (replaced with '?').");
        }
        if (prep.width() <= 0) return;

        double x = switch (align == null ? "center" : align.toLowerCase(Locale.ROOT)) {
            case "left" -> dt.x();
            case "right" -> dt.x() + Math.max(0, dt.w() - prep.width());
            default -> dt.x() + Math.max(0, (dt.w() - prep.width()) / 2.0);
        };
        if (x < 0) x = 0;
        if (x + prep.width() > menuW) x = Math.max(0, menuW - prep.width());
        canvas.text(line, x, prep.component(), prep.width());
    }

    private void drawPlayerHead(Player p, DialogCanvas canvas, MenuDef.Element e, Key dlgFont) {
        String who = plugin.resolveText(p, (e.player == null || e.player.isEmpty()) ? "%player_name%" : e.player).trim();
        if (who.isEmpty()) who = p.getName();
        Skins.Skin skin = Skins.cached(who);
        if (!Skins.fresh(who)) {
            Skins.load(plugin, who, loaded -> Sched.entity(plugin, p, () -> refresh(p)));
        }
        int[][] px = Skins.head(skin, e.hat);
        int x0 = e.dlgHead.x();
        int k = e.dlgHead.k();
        List<String> rows = e.dlgHead.rows();
        for (int r = 0; r < 8 && r < rows.size(); r++) {
            String glyph = rows.get(r);
            if (glyph == null || glyph.isEmpty()) continue;
            for (int col = 0; col < 8; col++) {
                int argb = px[r][col];
                if ((argb >>> 24) == 0) continue;
                canvas.pictureColored(x0 + col * k, k, glyph, dlgFont, TextColor.color(argb & 0xFFFFFF));
            }
        }
    }

    private static volatile boolean spriteChecked;
    private static volatile java.lang.reflect.Method mObjectSprite;
    private static volatile java.lang.reflect.Method mCompObject;
    private static volatile java.lang.reflect.Method mGetItemModel;

    private static Component buildSpriteComponent(Key atlas, Key sprite) {
        if (!spriteChecked) {
            spriteChecked = true;
            try {
                Class<?> oc = Class.forName("net.kyori.adventure.text.object.ObjectContents");
                Class<?> ocl = Class.forName("net.kyori.adventure.text.object.ObjectContentsLike");
                mObjectSprite = oc.getMethod("sprite", Key.class, Key.class);
                mCompObject = Component.class.getMethod("object", ocl);
            } catch (Throwable ignored) {}
            try {
                mGetItemModel = org.bukkit.inventory.meta.ItemMeta.class.getMethod("getItemModel");
            } catch (Throwable ignored) {}
        }
        if (mObjectSprite == null || mCompObject == null) return null;
        try {
            Object contents = mObjectSprite.invoke(null, atlas, sprite);
            return (Component) mCompObject.invoke(null, contents);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final java.util.Set<String> ITEM_ATLAS_BLOCKS = java.util.Set.of(
            "lantern", "soul_lantern", "campfire", "soul_campfire", "cake", "candle",
            "flower_pot", "hopper", "repeater", "comparator", "brewing_stand", "cauldron",
            "bell", "chain", "pointed_dripstone", "kelp", "seagrass", "bamboo", "sugar_cane",
            "wheat", "nether_wart", "sweet_berries", "glow_berries", "amethyst_shard",
            "redstone", "string", "item_frame", "glow_item_frame", "armor_stand", "painting"
    );

    private static final java.util.Map<String, String> ITEM_SPRITE_OVERRIDES = java.util.Map.ofEntries(
            java.util.Map.entry("crossbow", "item/crossbow_standby"),
            java.util.Map.entry("compass", "item/compass_16"),
            java.util.Map.entry("recovery_compass", "item/recovery_compass_16"),
            java.util.Map.entry("clock", "item/clock_00"),
            java.util.Map.entry("light", "item/light_15"),
            java.util.Map.entry("shield", "item/iron_ingot"),
            java.util.Map.entry("player_head", "item/totem_of_undying"),
            java.util.Map.entry("skeleton_skull", "item/bone"),
            java.util.Map.entry("wither_skeleton_skull", "item/bone"),
            java.util.Map.entry("zombie_head", "item/rotten_flesh"),
            java.util.Map.entry("creeper_head", "item/gunpowder"),
            java.util.Map.entry("dragon_head", "item/dragon_breath"),
            java.util.Map.entry("piglin_head", "item/gold_ingot")
    );

    private static final java.util.Map<String, String> BLOCK_SPRITE_OVERRIDES = java.util.Map.ofEntries(
            java.util.Map.entry("grass_block", "block/grass_block_side"),
            java.util.Map.entry("tnt", "block/tnt_side"),
            java.util.Map.entry("crafting_table", "block/crafting_table_front"),
            java.util.Map.entry("furnace", "block/furnace_front"),
            java.util.Map.entry("blast_furnace", "block/blast_furnace_front"),
            java.util.Map.entry("smoker", "block/smoker_front"),
            java.util.Map.entry("barrel", "block/barrel_side"),
            java.util.Map.entry("chest", "block/oak_planks"),
            java.util.Map.entry("ender_chest", "block/obsidian"),
            java.util.Map.entry("piston", "block/piston_side"),
            java.util.Map.entry("sticky_piston", "block/piston_top_sticky"),
            java.util.Map.entry("dispenser", "block/dispenser_front"),
            java.util.Map.entry("dropper", "block/dropper_front"),
            java.util.Map.entry("observer", "block/observer_front"),
            java.util.Map.entry("pumpkin", "block/pumpkin_side"),
            java.util.Map.entry("carved_pumpkin", "block/carved_pumpkin"),
            java.util.Map.entry("melon", "block/melon_side"),
            java.util.Map.entry("hay_block", "block/hay_block_side"),
            java.util.Map.entry("cactus", "block/cactus_side"),
            java.util.Map.entry("ancient_debris", "block/ancient_debris_side"),
            java.util.Map.entry("quartz_block", "block/quartz_block_side"),
            java.util.Map.entry("shulker_box", "block/shulker_box"),
            java.util.Map.entry("daylight_detector", "block/daylight_detector_top")
    );

    private void drawDynamicItem(Player p, DialogCanvas canvas, MenuDef.Element e, int menuW, int menuLines) {
        org.bukkit.inventory.ItemStack stack = plugin.dynamicItem(p, e.id);
        if (stack == null || stack.getType().isAir()) {
            stack = Items.resolve(plugin, p, e.item, e.glint);
        }
        if (stack == null || stack.getType().isAir()) return;

        // 0. Full-size bitmap icon glyph from kaizer_icons (custom 2D/3D) or kaizer_vicons (all 1,536 3D/2D vanilla items & blocks)
        boolean big = e.w >= 32 && e.h >= 32;
        int sz = big ? 38 : 18;
        CustomIconIndex.JavaGlyph iconGlyph = plugin.customIcons() != null ? plugin.customIcons().javaGlyphRef(stack, sz) : null;
        if (iconGlyph != null) {
            Key font = Key.key(iconGlyph.fontNs(), big ? "ic36" : "ic16");
            int cx = Math.max(0, Math.min(menuW - sz, e.x + (e.w - sz) / 2));
            int targetTop = e.y + (e.h - sz) / 2;
            double offsetY = big ? 0.0 : 2.0; // ic16 ascent=5 draws at L*9+2; ic36 ascent=7 draws at L*9
            int line = Math.max(0, Math.min(menuLines - 1, (int) Math.round((targetTop - offsetY) / (double) DialogCanvas.ROW)));
            Component comp = Component.text(String.valueOf(iconGlyph.ch()), NamedTextColor.WHITE)
                    .font(font).shadowColor(ShadowColor.none());
            canvas.text(line, cx, comp, iconGlyph.advance());
            return;
        }

        Key atlas = Key.key("minecraft:items");
        Key sprite = null;
        if (!spriteChecked) {
            buildSpriteComponent(atlas, Key.key("minecraft:item/diamond"));
        }
        // 1. Verified custom sprite from CraftEngine / resource_pack.zip minecraft:items atlas (zero pink/black!)
        if (plugin.customIcons() != null) {
            String cs = plugin.customIcons().javaSpriteOf(stack);
            if (cs != null) {
                int col = cs.indexOf(':');
                if (col > 0 && col + 1 < cs.length()) {
                    atlas = Key.key("minecraft:items");
                    sprite = Key.key(cs.substring(0, col), cs.substring(col + 1));
                }
            }
        }
        // 2. Clean vanilla material sprite fallback (never guess an unverified custom namespace)
        if (sprite == null) {
            org.bukkit.Material mat = stack.getType();
            String k = mat.getKey().getKey().toLowerCase(Locale.ROOT);
            String itemOv = ITEM_SPRITE_OVERRIDES.get(k);
            if (itemOv != null) {
                atlas = Key.key("minecraft:items");
                sprite = Key.key("minecraft", itemOv);
            } else if (!mat.isBlock() || ITEM_ATLAS_BLOCKS.contains(k) || k.endsWith("_door") || k.endsWith("_sign") || k.endsWith("_bed")) {
                atlas = Key.key("minecraft:items");
                sprite = Key.key("minecraft", "item/" + k);
            } else {
                atlas = Key.key("minecraft:blocks");
                String ov = BLOCK_SPRITE_OVERRIDES.get(k);
                sprite = Key.key("minecraft", ov != null ? ov : ("block/" + k));
            }
        }
        Component comp = buildSpriteComponent(atlas, sprite);
        if (comp == null) return;
        comp = comp.color(NamedTextColor.WHITE).shadowColor(ShadowColor.none());
        int cx = Math.max(0, Math.min(menuW - 8, e.x + (e.w - 8) / 2));
        int cy = e.y + (e.h - 8) / 2;
        int line = (int) Math.round(cy / (double) DialogCanvas.ROW);
        if (line >= 0 && line < menuLines) {
            canvas.text(line, cx, comp, 9.0);
        }
    }

    private Component tooltipOf(Player p, MenuDef.Element e) {
        if (e == null) return null;
        Component dynTip = plugin.dynamicTooltip(p, e.id);
        if (dynTip != null) return dynTip;
        if (e.tooltip == null || e.tooltip.isBlank()) return null;
        String raw = e.tooltip.trim();
        if (raw.toLowerCase(Locale.ROOT).startsWith("ah:") && plugin.auctions() != null) {
            return plugin.auctions().richTooltip(p, raw.substring(3));
        }
        if (plugin.addons() != null) {
            Component addonTip = plugin.addons().resolveTooltip(p, raw);
            if (addonTip != null) return addonTip;
        }
        String resolved = plugin.resolveText(p, raw);
        if (resolved.isBlank()) return null;
        return Texts.component(resolved);
    }

    /** Native Java dialog text prompt for KaizerCore API / Addons / Skript. */
    void openCustomInputDialog(Player p, String titleRaw, String initial, java.util.function.Consumer<String> onSubmit) {
        if (p == null || !p.isOnline() || onSubmit == null) return;
        String nonce = newNonce();
        customInputs.put(p.getUniqueId(), new CustomInputPending(nonce, onSubmit));
        Component title = Texts.component(plugin.resolveText(p, titleRaw == null || titleRaw.isBlank() ? "Input" : titleRaw));
        DialogInput input = DialogInput.text("v", Component.text("Value:", NamedTextColor.WHITE))
                .width(200).initial(initial == null ? "" : initial).maxLength(160).build();
        ActionButton ok = ActionButton.builder(Component.text("OK")).width(100)
                .action(DialogAction.customClick(CLICK, tag(nonce, 400000))).build();
        ActionButton cancel = ActionButton.builder(Component.text("Cancel")).width(100)
                .action(DialogAction.customClick(CLICK, tag(nonce, 400001))).build();
        Dialog d = Dialog.create(f -> f.empty()
                .base(DialogBase.builder(title).canCloseWithEscape(true).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.NONE)
                        .inputs(List.of(input)).build())
                .type(DialogType.confirmation(ok, cancel)));
        p.showDialog(d);
    }

    /** Native Java dialog prompt for listing the held item on zAuctionHouse (+ SELL). */
    void openSellPriceDialog(Player p, MenuDef menu, org.bukkit.inventory.ItemStack hand) {
        Open o = sessions.get(p.getUniqueId());
        if (o == null || !o.alive) return;
        String itemName = hand.getType().getKey().getKey().replace('_', ' ');
        org.bukkit.inventory.meta.ItemMeta meta = hand.getItemMeta();
        if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
            String s = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(meta.displayName()).trim();
            if (!s.isEmpty()) itemName = s;
        }
        Component title = Component.text("Sell Hand Item (zAuctionHouse)", NamedTextColor.GOLD);
        Component label = Component.text("Sell price for " + itemName + " x" + hand.getAmount() + ":", NamedTextColor.WHITE);
        DialogInput input = DialogInput.text("v", label).width(200).initial("1000").maxLength(24).build();
        ActionButton ok = ActionButton.builder(Component.text("Sell")).width(100)
                .action(DialogAction.customClick(CLICK, tag(o.nonce, 300000))).build();
        ActionButton cancel = ActionButton.builder(Component.text("Cancel")).width(100)
                .action(DialogAction.customClick(CLICK, tag(o.nonce, 300001))).build();
        Dialog d = Dialog.create(f -> f.empty()
                .base(DialogBase.builder(title).canCloseWithEscape(true).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.NONE)
                        .inputs(List.of(input)).build())
                .type(DialogType.confirmation(ok, cancel)));
        p.showDialog(d);
    }

    /** Native Minecraft confirmation dialog with text or numberRange input for INPUT elements. */
    private void openInputDialog(Player p, Open o, int index, MenuDef.Element el) {
        String titleRaw = el.promptTitle != null && !el.promptTitle.isBlank() ? el.promptTitle : ("Enter " + el.varName);
        Component title = Texts.component(plugin.resolveText(p, titleRaw));
        String labelRaw = el.name != null && !el.name.isBlank() ? el.name : el.varName;
        Component label = Texts.component(plugin.resolveText(p, labelRaw));
        String curVal = plugin.getSessionVar(p.getUniqueId(), el.varName, el.defaultValue);
        if (curVal == null) curVal = "";

        DialogInput input;
        boolean useRange = !"text".equals(el.inputType)
                && el.inputMax > el.inputMin
                && el.inputStep > 0
                && ((el.inputMax - el.inputMin) / el.inputStep) <= 200.0;
        if (useRange) {
            float start = (float) el.inputMin;
            float end = (float) el.inputMax;
            float step = (float) el.inputStep;
            float init = start;
            try { init = Math.max(start, Math.min(end, Float.parseFloat(curVal.replace(",", "")))); } catch (NumberFormatException ignored) {}
            input = DialogInput.numberRange("v", label, start, end)
                    .width(200)
                    .step(step)
                    .initial(init)
                    .build();
        } else {
            input = DialogInput.text("v", label)
                    .width(200)
                    .initial(curVal)
                    .maxLength(128)
                    .build();
        }

        ActionButton ok = ActionButton.builder(Component.text("OK")).width(100)
                .action(DialogAction.customClick(CLICK, tag(o.nonce, 100000 + index))).build();
        ActionButton cancel = ActionButton.builder(Component.text("Cancel")).width(100)
                .action(DialogAction.customClick(CLICK, tag(o.nonce, 200000 + index))).build();

        Dialog d = Dialog.create(f -> f.empty()
                .base(DialogBase.builder(title).canCloseWithEscape(true).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.NONE)
                        .inputs(List.of(input)).build())
                .type(DialogType.confirmation(ok, cancel)));
        p.showDialog(d);
    }

    /* ───────────── dialog packet + click routing ───────────── */

    private static String newNonce() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static BinaryTagHolder tag(String nonce, int index) {
        return BinaryTagHolder.binaryTagHolder("{n:\"" + nonce + "\",i:" + index + "}");
    }

    void show(Player p, Component title, Component body, int width, String closeLabel, String nonce) {
        ActionButton close = ActionButton.builder(Component.text(closeLabel)).width(100)
                .action(DialogAction.customClick(CLICK, tag(nonce, -1))).build();
        // Give plainMessage extra horizontal headroom so no canvas row ever auto-wraps and shifts rows below it down
        int bodyWidth = Math.max(width + 64, 512);
        Dialog d = Dialog.create(f -> f.empty()
                .base(DialogBase.builder(title).canCloseWithEscape(true).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.NONE)
                        .body(List.of(DialogBody.plainMessage(body, bodyWidth))).build())
                .type(DialogType.notice(close)));
        p.showDialog(d);
    }

    @EventHandler
    public void onClick(PlayerCustomClickEvent e) {
        if (!CLICK.equals(e.getIdentifier()) || !(e.getCommonConnection() instanceof PlayerGameConnection gc)) return;
        String raw = e.getTag() == null ? "" : e.getTag().string();
        Matcher n = N.matcher(raw), i = I.matcher(raw);
        if (!n.find() || !i.find()) return;
        Player p = gc.getPlayer();
        String nonce = n.group(1);
        int index = Integer.parseInt(i.group(1));
        // Read dialog input response inside the event BEFORE crossing threads
        String inputText = null;
        Float inputFloat = null;
        if ((index >= 100000 && index < 200000) || index == 300000 || index == 400000) {
            DialogResponseView view = e.getDialogResponseView();
            if (view != null) {
                inputText = view.getText("v");
                inputFloat = view.getFloat("v");
            }
        }
        final String fText = inputText;
        final Float fFloat = inputFloat;
        Sched.entity(plugin, p, () -> clicked(p, nonce, index, fText, fFloat));
    }

    private void clicked(Player p, String nonce, int index, String inputText, Float inputFloat) {
        if (!p.isOnline()) return;

        TestSession ts = testSessions.get(p.getUniqueId());
        if (ts != null && ts.nonce.equals(nonce)) {
            clickedTest(p, ts, index);
            return;
        }

        CustomInputPending ci = customInputs.get(p.getUniqueId());
        if (ci != null && ci.nonce().equals(nonce)) {
            customInputs.remove(p.getUniqueId(), ci);
            if (index == 400000) {
                try { ci.onSubmit().accept(inputText != null ? inputText : ""); }
                catch (Throwable t) { plugin.getLogger().warning("openInput callback error: " + t.getMessage()); }
            }
            Open openBack = sessions.get(p.getUniqueId());
            if (openBack != null && openBack.alive && p.isOnline()) {
                openBack.last = null;
                send(p, openBack, true);
            } else {
                try { p.closeDialog(); } catch (Throwable ignored) {}
            }
            return;
        }

        Open o = sessions.get(p.getUniqueId());
        if (o == null || !o.alive) {
            // a window of ours with no menu behind it any more: its buttons would do nothing, so take it away
            try { p.closeDialog(); } catch (Throwable ignored) {}
            return;
        }
        if (!o.nonce.equals(nonce)) return;

        // Esc / Close always counts, however soon after another click (else the next refresh would bring the menu back)
        if (index == -1) {
            close(p, MenuCloseEvent.Reason.BUTTON_CLOSE);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - o.lastClickMs < 100L) return;
        o.lastClickMs = now;

        // Auction sell price dialog OK / Cancel
        if (index == 300001) {
            o.last = null;
            send(p, o, true);
            return;
        }
        if (index == 300000) {
            String val = inputText != null ? inputText.trim() : "";
            if (plugin.auctions() != null && !val.isEmpty()) {
                plugin.auctions().handleAction(p, "sell:" + val, () -> refresh(p));
            }
            o.last = null;
            send(p, o, true);
            return;
        }

        // Input dialog Cancel -> reopen the parent page seamlessly
        if (index >= 200000 && index < 300000) {
            o.last = null;
            send(p, o, true);
            return;
        }

        // Input dialog OK -> apply value through shared KaizerCorePlugin helper
        if (index >= 100000 && index < 200000) {
            int elIdx = index - 100000;
            if (elIdx < 0 || elIdx >= o.menu.elements.size()) return;
            MenuDef.Element el = o.menu.elements.get(elIdx);
            if (el.type != MenuDef.Type.INPUT) return;
            String val = inputFloat != null ? KaizerCorePlugin.formatNumber(inputFloat) : (inputText != null ? inputText : "");
            plugin.applyJavaInputValue(p, o.menu, el, val, true);
            return;
        }

        MenuDef menu = o.menu;
        if (index < 0 || index >= o.zones.size()) return;
        ClickTarget ct = o.zones.get(index);
        MenuDef.Studio st = plugin.studioOf(menu);

        if (ct.kind() == CT_DROPDOWN_DISMISS) {
            o.openDropdownId = null;
            o.last = null;
            send(p, o, true);
            return;
        }

        if (ct.elIdx() < 0 || ct.elIdx() >= menu.elements.size()) return;
        MenuDef.Element el = menu.elements.get(ct.elIdx());
        if (!ConditionEval.all(plugin, p, el.visibility)) return;

        if (ct.kind() == CT_DROPDOWN_PICK) {
            o.openDropdownId = null;
            Actions.playSound(p, st != null ? st.clickSound : "");
            plugin.setControlValue(p, el, ct.val());
            if (!el.actions.isEmpty()) {
                Actions.After after = Actions.run(plugin, p, menu, el, false);
                if (!o.alive || sessions.get(p.getUniqueId()) != o) return;
                if (after == Actions.After.CLOSE) {
                    close(p, MenuCloseEvent.Reason.BUTTON_CLOSE);
                    return;
                }
            }
            o.last = null;
            send(p, o, true);
            return;
        }

        if (ct.kind() == CT_CONTROL && el.type == MenuDef.Type.CONTROL && el.dlgControl != null) {
            Actions.playSound(p, st != null ? st.clickSound : "");
            if ("dropdown".equals(ct.op())) {
                o.openDropdownId = el.id;
                o.last = null;
                send(p, o, true);
                return;
            }
            List<String> vals = el.dlgControl.values();
            if (!vals.isEmpty()) {
                String cur = resolveControlValue(p, el);
                int curIdx = Math.max(0, vals.indexOf(cur));
                String next = switch (ct.op()) {
                    case "prev" -> vals.get(Math.max(0, curIdx - 1));
                    case "next" -> vals.get(Math.min(vals.size() - 1, curIdx + 1));
                    case "toggle" -> "on".equals(cur) && vals.contains("off") ? "off" : (vals.contains("on") ? "on" : vals.get((curIdx + 1) % vals.size()));
                    default -> (ct.val() != null && !ct.val().isEmpty()) ? ct.val() : cur;
                };
                plugin.setControlValue(p, el, next);
            }
            if (!el.actions.isEmpty() || !el.onActions.isEmpty() || !el.offActions.isEmpty()) {
                Actions.After after = Actions.run(plugin, p, menu, el, false);
                if (!o.alive || sessions.get(p.getUniqueId()) != o) return;
                if (after == Actions.After.CLOSE) {
                    close(p, MenuCloseEvent.Reason.BUTTON_CLOSE);
                    return;
                }
            }
            refresh(p);
            return;
        }

        if (el.type != MenuDef.Type.BUTTON && el.type != MenuDef.Type.INPUT) return;

        Actions.playSound(p, st != null ? st.clickSound : "");

        if (el.type == MenuDef.Type.INPUT) {
            openInputDialog(p, o, ct.elIdx(), el);
            return;
        }

        Actions.After after = Actions.run(plugin, p, menu, el, false);
        if (!o.alive || sessions.get(p.getUniqueId()) != o) return;
        if (after == Actions.After.CLOSE) {
            close(p, MenuCloseEvent.Reason.BUTTON_CLOSE);
        } else if (after == Actions.After.STAY) {
            refresh(p);
            Sched.entityLater(plugin, p, 3, () -> {
                if (p.isOnline() && o.alive && sessions.get(p.getUniqueId()) == o) refresh(p);
            });
        }
    }

    /* ───────────── lifecycle guards (keep alive accurate) ───────────── */

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent e) {
        if (e.getPlayer() instanceof Player p) {
            markDismissed(p, MenuCloseEvent.Reason.API, false);
        }
    }

    @EventHandler
    public void onInput(PlayerInputEvent e) {
        Player p = e.getPlayer();
        Open o = sessions.get(p.getUniqueId());
        if (o == null) return;
        // keys still held while the window is on its way to the player do not mean it was closed
        if (System.currentTimeMillis() - o.sentMs < 1500L) return;
        Input in = e.getInput();
        if (in.isForward() || in.isBackward() || in.isLeft() || in.isRight()
                || in.isJump() || in.isSneak() || in.isSprint()) {
            // Walking is impossible while a Dialog is open -> player already closed it
            markDismissed(p, MenuCloseEvent.Reason.BUTTON_CLOSE, true);
        }
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent e) {
        markDismissed(e.getPlayer(), MenuCloseEvent.Reason.WORLD_CHANGE, true);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        markDismissed(e.getEntity(), MenuCloseEvent.Reason.DEATH, true);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        markDismissed(e.getPlayer(), MenuCloseEvent.Reason.QUIT, true);
    }

    /* ───────────── Phase 0 test harness (/kcore mousetest) ───────────── */

    void openTest(Player p, String sizeArg) {
        forget(p);
        TestSize size = TestSize.parse(sizeArg);
        TestSession s = new TestSession(size, newNonce());
        testSessions.put(p.getUniqueId(), s);
        sendTest(p, s);
    }

    private void sendTest(Player p, TestSession s) {
        TestSize sz = s.size;
        DialogCanvas c = new DialogCanvas(sz.width, sz.lines, TEST_SPACE_FONT);

        int[] xs = sz.width == 600
                ? new int[]{0, 81, 162, 243, 324, 405, 486, 519}
                : new int[]{0, 81, 162, 243, 307};
        for (int x : xs) c.picture(x, 81, "\uE000", TEST_FONT);
        for (int x : xs) c.picture(x, 81, "\uE001", TEST_FONT);
        if (sz.height >= 243) for (int x : xs) c.picture(x, 81, "\uE002", TEST_FONT);
        if (sz.height >= 279) for (int x : xs) c.picture(x, 81, "\uE003", TEST_FONT);

        c.picture(18, 36, "\uE010", TEST_FONT);
        c.picture(72, 36, "\uE011", TEST_FONT);
        c.picture(126, 36, "\uE012", TEST_FONT);
        c.picture(180, 36, "\uE013", TEST_FONT);

        c.picture(234, 27, "\uE020", TEST_FONT);
        c.picture(261, 27, "\uE020", TEST_FONT);
        c.picture(306, 27, "\uE021", TEST_FONT);
        c.picture(333, 27, "\uE021", TEST_FONT);

        c.picture(18, 27, "\uE022", TEST_FONT);
        c.picture(45, 27, "\uE022", TEST_FONT);
        c.picture(72, 27, "\uE022", TEST_FONT);
        c.picture(99, 27, "\uE023", TEST_FONT);
        c.picture(126, 27, "\uE023", TEST_FONT);
        c.picture(153, 27, "\uE023", TEST_FONT);

        int bottomY = -1;
        if (sz == TestSize.MEDIUM) {
            bottomY = 198;
            c.picture(18, 27, "\uE024", TEST_FONT);
            c.picture(45, 27, "\uE024", TEST_FONT);
            c.picture(72, 27, "\uE024", TEST_FONT);
        } else if (sz == TestSize.LARGE) {
            bottomY = 234;
            c.picture(18, 27, "\uE025", TEST_FONT);
            c.picture(45, 27, "\uE025", TEST_FONT);
            c.picture(72, 27, "\uE025", TEST_FONT);
            c.picture(486, 27, "\uE020", TEST_FONT);
            c.picture(513, 27, "\uE020", TEST_FONT);
            c.picture(540, 27, "\uE020", TEST_FONT);
        }

        putTestText(c, 0, 12, "KaizerCore Mouse Test [" + sz.name + " " + sz.width + "x" + sz.height + "]", TextColor.color(0xFFD56A));
        putTestText(c, 1, 12, "Clicks: " + s.clicks + "  |  Last: " + s.lastClicked, NamedTextColor.AQUA);

        putTestCentered(c, 4, 234, 54, "Green", NamedTextColor.WHITE);
        putTestCentered(c, 4, 306, 54, "Close", NamedTextColor.WHITE);
        putTestCentered(c, 7, 18, 36, "Slot 1", NamedTextColor.WHITE);
        putTestCentered(c, 7, 72, 36, "Slot 2", NamedTextColor.WHITE);
        putTestCentered(c, 7, 126, 36, "Slot 3", NamedTextColor.WHITE);
        putTestCentered(c, 7, 180, 36, "Slot 4", NamedTextColor.WHITE);
        putTestCentered(c, 10, 18, 81, "Left", NamedTextColor.WHITE);
        putTestCentered(c, 10, 99, 81, "Right", NamedTextColor.WHITE);
        putTestText(c, 10, 190, "<- 0px gap edge test", NamedTextColor.GRAY);

        Component refBlock = Component.text("\uE030", NamedTextColor.WHITE).font(TEST_FONT).shadowColor(ShadowColor.none());
        c.text(13, 300, refBlock, 10);
        putTestText(c, 13, 314, "<- Ref x=300", NamedTextColor.YELLOW);

        putTestText(c, 14, 18, THAI_SAMPLE, NamedTextColor.WHITE);
        Component thaiBlock = Component.text("\uE031", NamedTextColor.WHITE).font(TEST_FONT).shadowColor(ShadowColor.none());
        c.text(14, 300, thaiBlock, 10);
        putTestText(c, 14, 314, "<- Thai", NamedTextColor.AQUA);

        putTestText(c, 16, 18, "Sizes: small / medium / large  |  Esc or Red Close", NamedTextColor.GRAY);

        if (bottomY > 0) {
            putTestCentered(c, (bottomY / DialogCanvas.ROW) + 1, 18, 81, "Bottom", NamedTextColor.WHITE);
            putTestText(c, (bottomY / DialogCanvas.ROW) + 1, 110, "<- Scroll test button", NamedTextColor.GRAY);
        }
        if (sz == TestSize.LARGE) {
            putTestCentered(c, 4, 486, 81, "Far Right", NamedTextColor.WHITE);
        }

        c.zone(0, 18, 27, 36, 36);
        c.zone(1, 72, 27, 36, 36);
        c.zone(2, 126, 27, 36, 36);
        c.zone(3, 180, 27, 36, 36);
        c.zone(4, 234, 27, 54, 27);
        c.zone(5, 306, 27, 54, 27);
        c.zone(6, 18, 81, 81, 27);
        c.zone(7, 99, 81, 81, 27);
        if (bottomY > 0) c.zone(8, 18, bottomY, 81, 27);
        if (sz == TestSize.LARGE) c.zone(9, 486, 27, 81, 27);

        Component body = c.build(
                idx -> ClickEvent.custom(CLICK, tag(s.nonce, idx == 5 ? -1 : idx)),
                JavaDialogs::testTooltip
        );
        show(p, Component.text(" "), body, sz.width, "Close", s.nonce);
    }

    private void clickedTest(Player p, TestSession s, int index) {
        long now = System.currentTimeMillis();
        if (now - s.lastClickMs < 100L) return;
        s.lastClickMs = now;

        if (index == -1) {
            testSessions.remove(p.getUniqueId());
            try { p.closeDialog(); } catch (Throwable ignored) {}
            p.sendMessage(Texts.component("&7[mousetest] closed (total clicks: &f" + s.clicks + "&7)."));
            return;
        }

        String clickSound = plugin.studio() != null && !plugin.studio().clickSound.isEmpty()
                ? plugin.studio().clickSound
                : "minecraft:ui.button.click;0.6;1.0";
        Actions.playSound(p, clickSound);

        String name = switch (index) {
            case 0 -> "slot 1";
            case 1 -> "slot 2";
            case 2 -> "slot 3";
            case 3 -> "slot 4";
            case 4 -> "green";
            case 6 -> "left";
            case 7 -> "right";
            case 8 -> "bottom";
            case 9 -> "far-right";
            default -> "btn " + index;
        };
        s.clicks++;
        s.lastClicked = name;
        p.sendMessage(Texts.component("&aclicked: &f" + name + " &7(Clicks: " + s.clicks + ")"));
        sendTest(p, s);
    }

    private static void putTestText(DialogCanvas c, int line, double x, String raw, TextColor color) {
        String clean = TextWidth.sanitize(raw);
        double w = TextWidth.measure(clean, false);
        c.text(line, x, Component.text(clean, color), w);
    }

    private static void putTestCentered(DialogCanvas c, int line, int boxX, int boxW, String raw, TextColor color) {
        String clean = TextWidth.sanitize(raw);
        double w = TextWidth.measure(clean, false);
        double x = boxX + Math.max(0, (boxW - w) / 2.0);
        c.text(line, x, Component.text(clean, color), w);
    }

    private static Component testTooltip(int idx) {
        String title = switch (idx) {
            case 0 -> "Slot 1 — Diamond";
            case 1 -> "Slot 2 — Gold";
            case 2 -> "Slot 3 — Emerald";
            case 3 -> "Slot 4 — Redstone";
            case 4 -> "Green Button";
            case 5 -> "Red Close Button";
            case 6 -> "Adjacent Left (x: 18..99)";
            case 7 -> "Adjacent Right (x: 99..180)";
            case 8 -> "Bottom Scroll Button";
            case 9 -> "Far Right Button (600px)";
            default -> "Button " + idx;
        };
        String hint = idx == 5 ? "Click to close this window" : "Click to test precision & counter";
        return Component.text(title, TextColor.color(0xFFD56A))
                .append(Component.newline())
                .append(Component.text(hint, TextColor.color(0xA8A8B3)));
    }
}
