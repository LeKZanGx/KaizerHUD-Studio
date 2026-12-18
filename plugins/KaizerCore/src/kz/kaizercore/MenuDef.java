package kz.kaizercore;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * One menu page, read from plugins/KaizerCore/gui/menus/&lt;id&gt;.yml (written by GUI Studio).
 * Coordinates are GUI pixels with (0, 0) at the menu's top-left corner.
 */
public final class MenuDef {

    public enum Type { IMAGE, BUTTON, TEXT, PLAYER_HEAD, PLAYER_MODEL, ITEM, CUSTOM_MODEL, INPUT, CONTROL, ROULETTE, SCROLL_AREA, MAP }

    public record Reward(String id, String name, String item, String color, double weight, List<String> actions) {}

    public record Condition(String papi, String op, String value, boolean invert) {}

    /**
     * One glyph of a picture. Pictures bigger than 256 px are split into tiles because the
     * client's font atlas is 256×256 (a bigger glyph shows as a "missing" box).
     * x, y are relative to the element's top-left corner.
     */
    public record Tile(int x, int y, int w, int h, String glyph, int ascent) {}

    /** One bitmap glyph in a "real mouse" (Minecraft Dialog) menu; its font already places it at the right y. */
    public record DlgGlyph(int x, int w, String g) {}

    /** Live text placement on a "real mouse" menu page (y = top of the text in GUI px). */
    public record DlgText(int x, int y, int w, boolean live) {}

    /** 8x8 Player Head pixel glyphs on a "real mouse" menu page (k = GUI px per skin pixel, 8 row glyphs). */
    public record DlgHead(int x, int k, List<String> rows) {}

    /** Clickable sub-zone inside an inline Real mouse control (slider step, arrow, segmented choice, dropdown). */
    public record DlgZone(int x, int y, int w, int h, String op, String val) {}

    /** One selectable row inside an expanded inline dropdown popup. */
    public record DlgPopupItem(String value, int y, int h, List<DlgGlyph> sel) {}

    /** Expanded popup overlay for an inline dropdown control. */
    public record DlgPopup(int x, int y, int w, int h, List<DlgGlyph> bg, List<DlgPopupItem> items) {}

    /** Pre-rendered state sprites and click zones for an inline Real mouse control. */
    public record DlgControl(List<String> values, Map<String, List<DlgGlyph>> states, List<DlgZone> zones, DlgPopup popup) {}

    /** Clickable Bedrock form button slot belonging to an inline control. */
    public record BedrockZone(int slot, String op, String val) {}

    /** Clickable Bedrock form button slot for one expanded dropdown option. */
    public record BedrockPopupItem(int slot, String val) {}

    /** Expanded Bedrock inline dropdown popup overlay (visual slot + option click slots). */
    public record BedrockPopup(int visualSlot, List<BedrockPopupItem> items) {}

    /** Bedrock visual + click-zone slot mapping for an inline control (100% visual parity with Java). */
    public record BedrockControl(int visualSlot, String texPrefix, List<BedrockZone> zones, BedrockPopup popup) {}

    /** One layer in {@code mouse.layers}: either flattened static background glyphs, or a dynamic element id. */
    public record MouseLayer(List<DlgGlyph> bg, String elementId) {}

    /** Settings under {@code mouse:} for a "real mouse" menu page. */
    public record MouseDef(int width, int lines, String closeLabel, boolean showTitle, List<MouseLayer> layers) {}

    static List<DlgGlyph> dlgGlyphs(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) return List.of();
        List<DlgGlyph> out = new ArrayList<>(list.size());
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m)) continue;
            String g = blankToNull(str(m.get("g"), null));
            if (g == null) continue;
            out.add(new DlgGlyph(num(m.get("x"), 0), Math.max(1, num(m.get("w"), 1)), g));
        }
        return out.isEmpty() ? List.of() : Collections.unmodifiableList(out);
    }

    static List<Tile> tiles(Map<?, ?> m, String listKey, String glyphKey, int w, int h) {
        List<Tile> out = new ArrayList<>();
        if (m.get(listKey) instanceof List<?> list) {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> t)) continue;
                String g = blankToNull(str(t.get("glyph"), null));
                if (g == null) continue;
                int th = Math.max(1, num(t.get("h"), 1));
                out.add(new Tile(num(t.get("x"), 0), num(t.get("y"), 0), Math.max(1, num(t.get("w"), 1)), th, g, num(t.get("ascent"), Math.min(7, th))));
            }
        } else {
            String g = blankToNull(str(m.get(glyphKey), null));
            if (g != null) out.add(new Tile(0, 0, w, h, g, num(m.get(glyphKey + "-ascent"), Math.min(7, h))));
        }
        return Collections.unmodifiableList(out);
    }

    /** One element of a menu, in drawing order (first = bottom). */
    public static final class Element {
        public final String id;
        public final Type type;
        public final String name;
        public final int x, y, w, h;
        /** Java font glyphs of the picture (empty = no picture) and of the hover picture */
        public final List<Tile> tiles;
        public final List<Tile> hoverTiles;
        // button
        public final String label;
        public final String labelColor;
        public final double labelScale;
        public final boolean labelShadow;
        public final boolean closeOnClick;
        public final String hoverSound;
        public final List<String> actions;
        // optional persistent ON/OFF toggle state + optional PAPI state sync
        public final String toggleVar, togglePapi, toggleOnValue;
        public final boolean toggleDefault;
        public final List<Tile> offTiles;
        public final List<Tile> offHoverTiles;
        public final List<String> onActions;
        public final List<String> offActions;
        public final List<Condition> visibility;
        // text
        public final String text;
        public final String color;
        public final double scale;
        public final boolean shadow;
        public final String align;
        // player head / model: whose skin (placeholders allowed) and the hat / jacket layer
        public final String player;
        public final boolean hat;
        // player model on Java: real 3D player (Mannequin) or flat pixels; outfit, pose, turning
        public final boolean java3d;
        public final boolean outfit;
        public final boolean crouch;
        public final String turn;
        public final double angle, spinSpeed;
        // item: id (minecraft:x, itemsadder:ns:id, nexo:id, slot:head…), glint, flat / 3d, spin
        public final String item;
        public final boolean glint, item3d, spin;
        // custom_model: meg:<id> or bm:<id>
        public final String modelId, animation;
        public final double scale3d, hitboxW, hitboxH;
        // input: interactive field (Java chat prompt, Bedrock Cumulus CustomForm)
        public final String varName, inputType, defaultValue, prefix, suffix, promptTitle, placeholder, textColor, bgColor, borderColor;
        public final double inputMin, inputMax, inputStep;
        // scroll_area container & membership
        public final String scrollGroup, scrollMode;
        public final int contentW, contentH, stepPx;
        public final boolean showScrollbar;
        // roulette: CS:GO crate roller
        public final int slotSize, slotGap, reels, cardCount;
        public final double durationSec, winChance;
        public final String spinStyle, pointerColor, tickSound, winSound, loseSound, loseMessage;
        public final List<Reward> rewards;
        /** Index of this element among the Bedrock form buttons (-1 = not a form button) */
        public final int bedrockSlot;
        /** Optional hover tooltip text (Java) */
        public final String tooltip;
        /** Bedrock picture Studio packed for this item (bedrock-texture), "" = work it out from the item */
        public final String bedrockTexture;
        /** Map: centred on the player ("player") or a fixed point ("point": mapWorld, mapX, mapZ); blocks per cell */
        public final String mapCenter, mapWorld, mapMode, mapShape, mapBgColor, mapBorderColor;
        public final boolean mapBorder;
        public final double mapBgAlpha;
        public final int mapX, mapZ, mapBlocksPerCell, mapViewCells, mapDataCells;
        /** Java: the map as tiles x tiles pictures of 64 x 64 (1..4; GUI Studio "Java detail") */
        public final int mapJavaTiles;
        /** Animated picture: every frame laid out like {@link #tiles} (empty = still picture) */
        public final List<List<Tile>> frames;
        public final double fps;
        /** Motion (null = none): entrance, repeating loop, hover state and click */
        public final Motion.Clip intro, loop, press;
        public final Motion.Hover hover;
        /** "Real mouse" (Dialog) glyphs and live text placement (empty/null for static elements or hologram pages) */
        public final List<DlgGlyph> dlg;
        public final List<DlgGlyph> dlgOff;
        public final DlgText dlgText;
        public final DlgHead dlgHead;
        public final String controlKind;
        public final String controlUnit, controlOnLabel, controlOffLabel;
        public final List<String> controlValues;
        /** The player's choice is kept (saved on the player) instead of starting over each time the menu opens */
        public final boolean controlRemember;
        /** What each choice is called on screen (value -> words), where the two differ */
        public final Map<String, String> choiceLabels;
        /** A kept choice runs its actions again when the player joins or respawns */
        public final boolean controlOnJoin;
        public final DlgControl dlgControl;
        public final BedrockControl bedrockControl;
        /** Bedrock texture paths for Dynamic HUD rendering (emitted on Real mouse pages only). */
        public final String bedrockImage, bedrockOffImage;
        /** True when this element (or a button's background image) is flattened into {@link MenuDef#bedrockSheet}. */
        public final boolean bedrockBaked, bedrockBakedBg;

        Element(Map<?, ?> m) {
            this.id = str(m.get("id"), "");
            this.type = switch (str(m.get("type"), "image").toLowerCase()) {
                case "button" -> Type.BUTTON;
                case "text" -> Type.TEXT;
                case "player_head" -> Type.PLAYER_HEAD;
                case "player_model" -> Type.PLAYER_MODEL;
                case "item" -> Type.ITEM;
                case "custom_model" -> Type.CUSTOM_MODEL;
                case "input" -> Type.INPUT;
                case "control" -> Type.CONTROL;
                case "roulette" -> Type.ROULETTE;
                case "scroll_area" -> Type.SCROLL_AREA;
                case "map" -> Type.MAP;
                default -> Type.IMAGE;
            };
            this.name = str(m.get("name"), id);
            this.x = num(m.get("x"), 0);
            this.y = num(m.get("y"), 0);
            this.w = Math.max(1, num(m.get("w"), 1));
            this.h = Math.max(1, num(m.get("h"), 1));
            this.tiles = tiles(m, "tiles", "glyph", w, h);
            List<Tile> hov = tiles(m, "hover-tiles", "hover-glyph", w, h);
            // hover tiles must line up with the normal ones to be swapped one by one
            this.hoverTiles = hov.size() == tiles.size() ? hov : List.of();
            this.label = str(m.get("label"), "");
            this.labelColor = str(m.get("label-color"), "#ffffff");
            this.labelScale = dbl(m.get("label-scale"), 1.0);
            this.labelShadow = bool(m.get("label-shadow"), true);
            this.closeOnClick = bool(m.get("close-on-click"), false);
            this.hoverSound = str(m.get("hover-sound"), "");
            List<String> acts = new ArrayList<>();
            if (m.get("actions") instanceof List<?> list) for (Object o : list) if (o != null && !o.toString().isBlank()) acts.add(o.toString().trim());
            this.actions = Collections.unmodifiableList(acts);
            this.toggleVar = str(m.get("toggle-var"), "").trim();
            this.togglePapi = str(m.get("toggle-papi"), "").trim();
            this.toggleOnValue = str(m.get("toggle-on-value"), "").trim();
            this.toggleDefault = bool(m.get("toggle-default"), true);
            List<Tile> offT = tiles(m, "off-tiles", "off-glyph", w, h);
            this.offTiles = offT.size() == tiles.size() ? offT : List.of();
            List<Tile> offHov = tiles(m, "off-hover-tiles", "off-hover-glyph", w, h);
            this.offHoverTiles = offHov.size() == tiles.size() ? offHov : List.of();
            List<String> onActs = new ArrayList<>();
            if (m.get("on-actions") instanceof List<?> list) for (Object o : list) if (o != null && !o.toString().isBlank()) onActs.add(o.toString().trim());
            this.onActions = Collections.unmodifiableList(onActs);
            List<String> offActs = new ArrayList<>();
            if (m.get("off-actions") instanceof List<?> list) for (Object o : list) if (o != null && !o.toString().isBlank()) offActs.add(o.toString().trim());
            this.offActions = Collections.unmodifiableList(offActs);
            List<Condition> vis = new ArrayList<>();
            if (m.get("visibility") instanceof List<?> vList) {
                for (Object vo : vList) {
                    if (!(vo instanceof Map<?, ?> vm)) continue;
                    String vp = str(vm.get("papi"), "").trim();
                    String vop = str(vm.get("op"), "==").trim();
                    if (!vp.isEmpty() && !"always".equalsIgnoreCase(vop)) {
                        Object rawVal = vm.get("value") != null ? vm.get("value") : vm.get("val");
                        vis.add(new Condition(vp, vop, str(rawVal, ""), bool(vm.get("invert"), false)));
                    }
                }
            }
            this.visibility = Collections.unmodifiableList(vis);
            this.text = str(m.get("text"), "");
            this.color = str(m.get("color"), "#ffffff");
            this.scale = dbl(m.get("scale"), 1.0);
            this.shadow = bool(m.get("shadow"), true);
            this.align = str(m.get("align"), "center");
            this.player = str(m.get("player"), "%player_name%");
            this.hat = bool(m.get("hat"), true);
            this.java3d = bool(m.get("java-3d"), true);
            this.outfit = !"none".equalsIgnoreCase(str(m.get("outfit"), "own"));
            this.crouch = "crouching".equalsIgnoreCase(str(m.get("pose"), "standing"));
            this.turn = str(m.get("turn"), "none").toLowerCase(java.util.Locale.ROOT);
            this.angle = dbl(m.get("angle"), 0);
            this.spinSpeed = Math.max(1, Math.min(720, dbl(m.get("spin-speed"), 45)));
            this.item = str(m.get("item"), "");
            this.glint = bool(m.get("glint"), false);
            this.item3d = "3d".equalsIgnoreCase(str(m.get("look"), "flat"));
            this.spin = bool(m.get("spin"), false);
            this.modelId = str(m.get("model-id"), "");
            this.animation = str(m.get("animation"), "idle");
            this.scale3d = Math.max(0.1, Math.min(10, dbl(m.get("scale-3d"), 1.0)));
            this.hitboxW = Math.max(0.2, Math.min(8, dbl(m.get("hitbox-w"), 1.0)));
            this.hitboxH = Math.max(0.2, Math.min(8, dbl(m.get("hitbox-h"), 2.0)));
            this.varName = str(m.get("var-name"), "qty").trim();
            this.inputType = str(m.get("input-type"), "number").toLowerCase(java.util.Locale.ROOT);
            this.defaultValue = str(m.get("default-value"), "1");
            this.inputMin = dbl(m.get("min"), 1);
            this.inputMax = dbl(m.get("max"), 64);
            this.inputStep = Math.max(0.01, dbl(m.get("step"), 1));
            this.prefix = str(m.get("prefix"), "");
            this.suffix = str(m.get("suffix"), "");
            this.promptTitle = str(m.get("prompt-title"), "Enter value");
            this.placeholder = str(m.get("placeholder"), "Type value...");
            this.textColor = str(m.get("text-color"), "#ffffff");
            this.bgColor = str(m.get("bg-color"), "#161b26");
            this.borderColor = str(m.get("border-color"), "#52a0f0");
            this.scrollGroup = str(m.get("scroll-group"), "").trim();
            this.scrollMode = str(m.get("scroll-mode"), "pan2d").toLowerCase(java.util.Locale.ROOT);
            this.contentW = Math.max(w, num(m.get("content-w"), w));
            this.contentH = Math.max(h, num(m.get("content-h"), h));
            this.stepPx = Math.max(4, Math.min(200, num(m.get("step-px"), 28)));
            this.showScrollbar = bool(m.get("show-scrollbar"), true);
            this.slotSize = Math.max(16, Math.min(128, num(m.get("slot-size"), 44)));
            this.slotGap = Math.max(0, Math.min(32, num(m.get("slot-gap"), 6)));
            this.durationSec = Math.max(1.0, Math.min(60.0, dbl(m.get("duration"), 4.2)));
            this.spinStyle = str(m.get("spin-style"), "csgo").toLowerCase(java.util.Locale.ROOT);
            this.reels = Math.max(1, Math.min(5, num(m.get("reels"), 3)));
            this.cardCount = Math.max(3, Math.min(9, num(m.get("card-count"), 5)));
            double defaultWinChance = ("slot_v".equals(this.spinStyle) && this.reels >= 2) ? 65.0 : 100.0;
            this.winChance = Math.max(1.0, Math.min(100.0, dbl(m.get("win-chance"), defaultWinChance)));
            this.pointerColor = str(m.get("pointer-color"), "#ff4d4f");
            this.tickSound = str(m.get("tick-sound"), "minecraft:block.note_block.hat;0.7;1.4");
            this.winSound = str(m.get("win-sound"), "minecraft:entity.player.levelup;1.0;1.1");
            this.loseSound = str(m.get("lose-sound"), "minecraft:entity.villager.no;1.0;0.82");
            this.loseMessage = str(m.get("lose-message"), "&c&lMISS! &7No match this time — try again!");
            List<Reward> rws = new ArrayList<>();
            if (m.get("rewards") instanceof List<?> rList) {
                int rIdx = 1;
                for (Object ro : rList) {
                    if (!(ro instanceof Map<?, ?> rm)) continue;
                    String rid = str(rm.get("id"), "r" + rIdx++);
                    String rname = str(rm.get("name"), "Prize");
                    String ritem = str(rm.get("item"), "minecraft:diamond");
                    String rcol = str(rm.get("color"), "#3b82f6");
                    double rwt = Math.max(0.01, dbl(rm.get("weight"), 10));
                    List<String> racts = new ArrayList<>();
                    if (rm.get("actions") instanceof List<?> al) {
                        for (Object ao : al) if (ao != null && !ao.toString().isBlank()) racts.add(ao.toString().trim());
                    }
                    rws.add(new Reward(rid, rname, ritem, rcol, rwt, Collections.unmodifiableList(racts)));
                }
            }
            this.rewards = Collections.unmodifiableList(rws);
            this.bedrockSlot = num(m.get("bedrock-slot"), -1);
            this.bedrockTexture = str(m.get("bedrock-texture"), "").trim();
            this.mapCenter = str(m.get("map-center"), "player").trim();
            this.mapWorld = str(m.get("map-world"), "").trim();
            this.mapX = num(m.get("map-x"), 0);
            this.mapZ = num(m.get("map-z"), 0);
            this.mapBlocksPerCell = Math.max(1, Math.min(16, num(m.get("map-blocks-per-cell"), 2)));
            this.mapMode = str(m.get("map-mode"), "area").trim();
            this.mapShape = str(m.get("map-shape"), "square").trim();
            this.mapBgColor = str(m.get("map-bg-color"), "#000000").trim();
            this.mapBgAlpha = dbl(m.get("map-bg-alpha"), 0.45);
            this.mapBorder = !"false".equalsIgnoreCase(str(m.get("map-border"), "true").trim());
            this.mapJavaTiles = Math.max(1, Math.min(4, num(m.get("map-java-tiles"), 1)));
            this.mapBorderColor = str(m.get("map-border-color"), "#d9d9d9").trim();
            int view = num(m.get("map-view-cells"), 32);
            this.mapViewCells = view >= 40 ? 40 : view >= 32 ? 32 : 24;
            // cells across the big map's data (GUI Studio bigMapSize: 24 -> 32, else 2 x view)
            int data = num(m.get("map-data-cells"), mapViewCells == 24 ? 32 : 2 * mapViewCells);
            this.mapDataCells = Math.max(mapViewCells, Math.min(96, data));
            this.tooltip = str(m.get("tooltip"), "");
            this.bedrockImage = str(m.get("bedrock-image"), "").trim();
            this.bedrockOffImage = str(m.get("bedrock-off-image"), "").trim();
            List<List<Tile>> fr = new ArrayList<>();
            if (m.get("frames") instanceof List<?> list) {
                for (Object o : list) {
                    if (!(o instanceof List<?> one)) continue;
                    List<Tile> ts = tiles(Map.of("tiles", one), "tiles", "glyph", w, h);
                    // every frame must line up with the still picture to be swapped tile by tile
                    if (ts.size() == tiles.size() && !ts.isEmpty()) fr.add(ts);
                }
            }
            this.frames = fr.size() > 1 ? Collections.unmodifiableList(fr) : List.of();
            this.fps = Math.max(1, Math.min(20, dbl(m.get("fps"), 8)));
            Map<?, ?> mo = Motion.map(m.get("motion"));
            this.intro = mo == null ? null : Motion.clip(mo.get("intro"));
            this.loop = mo == null ? null : Motion.clip(mo.get("loop"));
            this.press = mo == null ? null : Motion.clip(mo.get("press"));
            this.hover = mo == null ? null : Motion.hover(mo.get("hover"));
            this.dlg = dlgGlyphs(m.get("dlg"));
            this.dlgOff = dlgGlyphs(m.get("dlg-off"));
            if (m.get("dlg-text") instanceof Map<?, ?> dt) {
                int tx = num(dt.get("x"), this.x);
                int ty = num(dt.get("y"), this.y + (int) Math.round((this.h - 8) / 2.0));
                int tw = Math.max(1, num(dt.get("w"), this.w));
                this.dlgText = new DlgText(tx, ty, tw, bool(dt.get("live"), true));
            } else {
                this.dlgText = null;
            }
            if (m.get("dlg-head") instanceof Map<?, ?> dh && dh.get("rows") instanceof List<?> rl && rl.size() >= 8) {
                List<String> rows = new ArrayList<>(8);
                for (int ri = 0; ri < 8; ri++) rows.add(str(rl.get(ri), ""));
                this.dlgHead = new DlgHead(num(dh.get("x"), this.x), Math.max(1, num(dh.get("k"), 1)), Collections.unmodifiableList(rows));
            } else {
                this.dlgHead = null;
            }
            this.controlKind = str(m.get("control-kind"), "slider").trim().toLowerCase(java.util.Locale.ROOT);
            this.controlUnit = str(m.get("unit"), "");
            this.controlOnLabel = str(m.get("on-label"), "On");
            this.controlOffLabel = str(m.get("off-label"), "Off");
            Map<String, String> words = new java.util.HashMap<>();
            if (m.get("choice-labels") instanceof Map<?, ?> clm) {
                clm.forEach((k, v) -> { if (k != null && v != null) words.put(k.toString(), v.toString()); });
            }
            this.choiceLabels = Collections.unmodifiableMap(words);
            this.controlRemember = bool(m.get("remember"), false);
            this.controlOnJoin = this.controlRemember && bool(m.get("apply-on-join"), false);
            List<String> cValsTop = new ArrayList<>();
            if (m.get("control-values") instanceof List<?> cvl) {
                for (Object vo : cvl) if (vo != null) cValsTop.add(vo.toString());
            }
            if (m.get("dlg-control") instanceof Map<?, ?> dcm) {
                List<String> vals = new ArrayList<>();
                if (dcm.get("values") instanceof List<?> vl) {
                    for (Object vo : vl) if (vo != null) vals.add(vo.toString());
                }
                Map<String, List<DlgGlyph>> stMap = new java.util.LinkedHashMap<>();
                if (dcm.get("states") instanceof Map<?, ?> sm) {
                    for (Map.Entry<?, ?> en : sm.entrySet()) {
                        if (en.getKey() != null) stMap.put(en.getKey().toString(), dlgGlyphs(en.getValue()));
                    }
                }
                List<DlgZone> zList = new ArrayList<>();
                if (dcm.get("zones") instanceof List<?> zl) {
                    for (Object zo : zl) {
                        if (!(zo instanceof Map<?, ?> zm)) continue;
                        zList.add(new DlgZone(
                                num(zm.get("x"), this.x), num(zm.get("y"), this.y),
                                Math.max(1, num(zm.get("w"), 1)), Math.max(1, num(zm.get("h"), 1)),
                                str(zm.get("op"), "set").trim().toLowerCase(java.util.Locale.ROOT),
                                str(zm.get("val"), "")
                        ));
                    }
                }
                DlgPopup pop = null;
                if (dcm.get("popup") instanceof Map<?, ?> pm) {
                    List<DlgGlyph> pbg = dlgGlyphs(pm.get("bg"));
                    List<DlgPopupItem> pitems = new ArrayList<>();
                    if (pm.get("items") instanceof List<?> pil) {
                        for (Object pio : pil) {
                            if (!(pio instanceof Map<?, ?> pim)) continue;
                            pitems.add(new DlgPopupItem(
                                    str(pim.get("value"), ""),
                                    num(pim.get("y"), 0),
                                    Math.max(1, num(pim.get("h"), DialogCanvas.ROW * 2)),
                                    dlgGlyphs(pim.get("sel"))
                            ));
                        }
                    }
                    if (!pbg.isEmpty() && !pitems.isEmpty()) {
                        pop = new DlgPopup(
                                num(pm.get("x"), this.x), num(pm.get("y"), this.y),
                                Math.max(1, num(pm.get("w"), this.w)), Math.max(1, num(pm.get("h"), this.h)),
                                pbg, Collections.unmodifiableList(pitems)
                        );
                    }
                }
                this.dlgControl = new DlgControl(
                        Collections.unmodifiableList(vals),
                        Collections.unmodifiableMap(stMap),
                        Collections.unmodifiableList(zList),
                        pop
                );
            } else {
                this.dlgControl = null;
            }
            if (!cValsTop.isEmpty()) this.controlValues = Collections.unmodifiableList(cValsTop);
            else if (this.dlgControl != null && !this.dlgControl.values().isEmpty()) this.controlValues = this.dlgControl.values();
            else this.controlValues = List.of();
            if (m.get("bedrock-ctrl") instanceof Map<?, ?> bcm) {
                int vSlot = num(bcm.get("visual-slot"), this.bedrockSlot);
                String tPref = str(bcm.get("tex-prefix"), "").trim();
                List<BedrockZone> bZones = new ArrayList<>();
                if (bcm.get("zones") instanceof List<?> bzl) {
                    for (Object bzo : bzl) {
                        if (!(bzo instanceof Map<?, ?> bzm)) continue;
                        bZones.add(new BedrockZone(
                                num(bzm.get("slot"), -1),
                                str(bzm.get("op"), "set").trim().toLowerCase(java.util.Locale.ROOT),
                                str(bzm.get("val"), "")
                        ));
                    }
                }
                BedrockPopup bPop = null;
                if (bcm.get("popup") instanceof Map<?, ?> bpm) {
                    int pVis = num(bpm.get("visual-slot"), -1);
                    List<BedrockPopupItem> pItems = new ArrayList<>();
                    if (bpm.get("items") instanceof List<?> bpil) {
                        for (Object bpio : bpil) {
                            if (!(bpio instanceof Map<?, ?> bpim)) continue;
                            pItems.add(new BedrockPopupItem(num(bpim.get("slot"), -1), str(bpim.get("val"), "")));
                        }
                    }
                    if (pVis >= 0 && !pItems.isEmpty()) {
                        bPop = new BedrockPopup(pVis, Collections.unmodifiableList(pItems));
                    }
                }
                this.bedrockControl = (vSlot >= 0 && !tPref.isEmpty())
                        ? new BedrockControl(vSlot, tPref, Collections.unmodifiableList(bZones), bPop)
                        : null;
            } else {
                this.bedrockControl = null;
            }
            this.bedrockBaked = bool(m.get("bedrock-baked"), false);
            this.bedrockBakedBg = bool(m.get("bedrock-baked-bg"), false);
        }

        public String choiceLabel(String value) { return choiceLabels.getOrDefault(value, value); }

        public boolean isPlayer() { return type == Type.PLAYER_HEAD || type == Type.PLAYER_MODEL; }

        public boolean hasHover() { return !hoverTiles.isEmpty(); }

        public boolean isToggle() { return !toggleVar.isEmpty() || !togglePapi.isEmpty(); }

        public boolean hasOffTiles() { return !offTiles.isEmpty(); }

        public boolean hasOffHover() { return !offHoverTiles.isEmpty(); }

        public boolean animated() { return intro != null || loop != null || press != null || hover != null || !frames.isEmpty(); }

        public boolean contains(double px, double py) {
            return px >= x && py >= y && px < x + w && py < y + h;
        }
    }

    public final String id;
    public final String title;
    public final String command;
    public final int width, height;
    public final int refreshTicks;
    public final String openSound;
    public final String bedrockTitle;
    public final int bedrockSlots;
    /** Optional single baked static PNG sheet for Bedrock Dynamic HUD (textures/<ns>_gui/bhud_<menu>). */
    public final String bedrockSheet;
    /** Java: size the menu to (almost) the whole screen and dim everything around it */
    public final boolean fullscreen;
    public final String backdrop;
    public final double backdropAlpha;
    public final String nextPage, prevPage;
    /** Opening animation of the whole page (null = appears at once) */
    public final Motion.Clip open;
    /** "hologram" (default) or "mouse" (Minecraft Dialog window) */
    public final String javaMode;
    /** Parsed {@code mouse:} block when {@code java-mode: mouse}, else null */
    public final MouseDef mouse;
    /** Starting values of the page's own {variables} (set when the menu opens, unless they already have one) */
    public final Map<String, String> vars;
    public final List<Element> elements;
    private final Map<String, Element> elementsById;
    /**
     * The GUI set this page belongs to (its namespace, e.g. "auraskills_ui") and that set's studio.yml.
     * Set by KaizerCorePlugin when the page is loaded: every set has its own font, cursor and camera settings.
     */
    volatile String set = "";
    volatile Studio studio;

    /** "set:id" — unique across every GUI set (plain id when the page has no set) */
    public String key() { return set.isEmpty() ? id : set + ":" + id; }

    public String set() { return set; }

    /** True when this page is configured for "real mouse" mode and its studio has the required dialog fonts. */
    public boolean isMouse() { return isMouse(studio); }

    public boolean isMouse(Studio st) {
        return "mouse".equalsIgnoreCase(javaMode) && mouse != null
                && st != null && !st.dialogFont.isEmpty() && !st.dialogSpaceFont.isEmpty();
    }

    public Element byId(String elementId) {
        return elementId == null ? null : elementsById.get(elementId);
    }

    /** The namespace in the Bedrock title ("kz:&lt;ns&gt;:&lt;id&gt;|..."), or "" */
    public String titleNamespace() {
        if (bedrockTitle == null || !bedrockTitle.startsWith("kz:")) return "";
        int end = bedrockTitle.indexOf(':', 3);
        return end < 0 ? "" : bedrockTitle.substring(3, end).toLowerCase(java.util.Locale.ROOT);
    }

    private MenuDef(YamlConfiguration y, String fallbackId) {
        this.id = y.getString("id", fallbackId);
        this.title = y.getString("title", id);
        this.command = y.getString("command", "").trim().replaceFirst("^/", "");
        this.width = Math.max(1, y.getInt("width", 320));
        this.height = Math.max(1, y.getInt("height", 180));
        this.refreshTicks = Math.max(0, y.getInt("refresh-ticks", 20));
        this.openSound = y.getString("open-sound", "");
        this.bedrockTitle = y.getString("bedrock-title", "kz::" + id + "|" + title);
        this.bedrockSlots = y.getInt("bedrock-slots", 0);
        this.bedrockSheet = y.getString("bedrock-sheet", "").trim();
        this.fullscreen = y.getBoolean("fullscreen", false);
        this.backdrop = y.getString("backdrop", "#000000");
        this.backdropAlpha = Math.max(0, Math.min(1, y.getDouble("backdrop-alpha", 0.6)));
        this.nextPage = y.getString("next-page", "").trim();
        this.prevPage = y.getString("prev-page", "").trim();
        Map<?, ?> mo = Motion.map(y.get("motion"));
        this.open = mo == null ? null : Motion.clip(mo.get("open"));
        this.javaMode = y.getString("java-mode", "hologram").trim().toLowerCase(java.util.Locale.ROOT);
        ConfigurationSection ms = y.getConfigurationSection("mouse");
        if (ms != null) {
            int mw = Math.max(1, ms.getInt("width", this.width));
            int ml = Math.max(1, ms.getInt("lines", (this.height + DialogCanvas.ROW - 1) / DialogCanvas.ROW));
            String mClose = ms.getString("close-label", "Close");
            boolean mTitle = ms.getBoolean("title", false);
            List<MouseLayer> mLayers = new ArrayList<>();
            for (Map<?, ?> lm : ms.getMapList("layers")) {
                List<DlgGlyph> bg = dlgGlyphs(lm.get("bg"));
                String elId = str(lm.get("el"), "").trim();
                if (!bg.isEmpty()) mLayers.add(new MouseLayer(bg, ""));
                else if (!elId.isEmpty()) mLayers.add(new MouseLayer(List.of(), elId));
            }
            this.mouse = new MouseDef(mw, ml, mClose, mTitle, Collections.unmodifiableList(mLayers));
        } else {
            this.mouse = null;
        }
        Map<String, String> startVars = new java.util.LinkedHashMap<>();
        ConfigurationSection vs = y.getConfigurationSection("vars");
        if (vs != null) for (String k : vs.getKeys(false)) startVars.put(k, String.valueOf(vs.get(k)));
        this.vars = Collections.unmodifiableMap(startVars);
        List<Element> els = new ArrayList<>();
        Map<String, Element> byId = new java.util.HashMap<>();
        for (Map<?, ?> m : y.getMapList("elements")) {
            Element el = new Element(m);
            els.add(el);
            if (!el.id.isEmpty()) byId.putIfAbsent(el.id, el);
        }
        this.elements = Collections.unmodifiableList(els);
        this.elementsById = Collections.unmodifiableMap(byId);
    }

    /** A menu from YAML text (Live Sync drafts: nothing is written to disk) */
    public static MenuDef fromYaml(String text, String fallbackId) throws org.bukkit.configuration.InvalidConfigurationException {
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString(text);
        return new MenuDef(y, fallbackId);
    }

    public static MenuDef load(File file) {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        String fallback = file.getName().replaceFirst("\\.ya?ml$", "");
        return new MenuDef(y, fallback);
    }

    /** Topmost button or input box under (px, py), or null */
    public Element buttonAt(double px, double py) {
        for (int i = elements.size() - 1; i >= 0; i--) {
            Element e = elements.get(i);
            if ((e.type == Type.BUTTON || e.type == Type.INPUT) && e.contains(px, py)) return e;
        }
        return null;
    }

    /** Topmost element with a non-blank tooltip under (px, py), or null */
    public Element tooltipAt(double px, double py) {
        for (int i = elements.size() - 1; i >= 0; i--) {
            Element e = elements.get(i);
            if (!e.tooltip.isBlank() && e.contains(px, py)) return e;
        }
        return null;
    }

    public Element bySlot(int slot) {
        for (Element e : elements) if (e.bedrockSlot == slot) return e;
        return null;
    }

    /* ── small YAML helpers ── */

    static String str(Object o, String def) { return o == null ? def : o.toString(); }

    static String blankToNull(String s) { return s == null || s.isEmpty() ? null : s; }

    static int num(Object o, int def) {
        if (o instanceof Number n) return (int) Math.round(n.doubleValue());
        try { return o == null ? def : (int) Math.round(Double.parseDouble(o.toString())); } catch (NumberFormatException e) { return def; }
    }

    static double dbl(Object o, double def) {
        if (o instanceof Number n) return n.doubleValue();
        try { return o == null ? def : Double.parseDouble(o.toString()); } catch (NumberFormatException e) { return def; }
    }

    static boolean bool(Object o, boolean def) {
        if (o instanceof Boolean b) return b;
        return o == null ? def : Boolean.parseBoolean(o.toString());
    }

    /** Settings GUI Studio writes to studio.yml */
    public static final class Studio {
        /** The set's namespace (folder gui/&lt;namespace&gt;/, Java font namespace, Bedrock title marker) */
        public final String namespace;
        public final String font;
        /** Font of Player Head / Model pixels (see {@link Skins}) */
        public final String skinFont;
        /** Java map font (64 x 64 pictures and an arrow, see MapText); empty for an export older than it */
        public final String mapFont;
        /** "Real mouse" (Dialog) fonts: pictures, space steps, and ASCII y-shifted text prefix (0..8) */
        public final String dialogFont, dialogSpaceFont, dialogTextFont;
        public final String cursorGlyph;
        public final int cursorAscent, cursorW, cursorH, hotX, hotY;
        public final boolean cameraLock, exitOnSneak;
        public final double distance, fill, sensitivity;
        public final String clickSound, hoverSound;
        public final int packVersion;
        /** Fingerprint of the exported pictures (glyph table); Live Sync only pushes menus that match it */
        public final String packSignature;

        public Studio(YamlConfiguration y) {
            this.font = y.getString("font", y.getString("namespace", "kaizerui") + ":gui");
            this.namespace = y.getString("namespace", font.contains(":") ? font.substring(0, font.indexOf(':')) : "kaizerui")
                    .trim().toLowerCase(java.util.Locale.ROOT);
            this.skinFont = y.getString("skin-font", y.getString("namespace", "kaizerui") + ":kz_skin");
            this.mapFont = y.getString("map-font", "");
            this.dialogFont = y.getString("dialog-font", "").trim();
            this.dialogSpaceFont = y.getString("dialog-space-font", "").trim();
            this.dialogTextFont = y.getString("dialog-text-font", "").trim();
            ConfigurationSection c = y.getConfigurationSection("cursor");
            this.cursorGlyph = c == null ? null : blankToNull(c.getString("glyph", null));
            this.cursorAscent = c == null ? 7 : c.getInt("glyph-ascent", 7);
            this.cursorW = c == null ? 8 : c.getInt("width", 8);
            this.cursorH = c == null ? 12 : c.getInt("height", 12);
            this.hotX = c == null ? 0 : c.getInt("hot-x", 0);
            this.hotY = c == null ? 0 : c.getInt("hot-y", 0);
            this.cameraLock = y.getBoolean("java.camera-lock", true);
            this.exitOnSneak = y.getBoolean("java.exit-on-sneak", true);
            this.distance = Math.max(0.3, y.getDouble("java.distance", 1.2));
            this.fill = Math.min(1.0, Math.max(0.1, y.getDouble("java.fill", 0.85)));
            this.sensitivity = Math.max(0.05, y.getDouble("java.sensitivity", 1.0));
            this.clickSound = y.getString("sounds.click", "minecraft:ui.button.click");
            this.hoverSound = y.getString("sounds.hover", "");
            this.packVersion = y.getInt("pack-version", 0);
            this.packSignature = y.getString("pack-signature", "").trim();
        }
    }
}
