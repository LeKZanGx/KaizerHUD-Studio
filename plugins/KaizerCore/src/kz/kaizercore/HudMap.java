package kz.kaizercore;

import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The minimap on the Bedrock HUD, drawn by JSON UI only (no glyphs, no add-on). The HUD pack from HUD Studio draws
 * it when the HUD has a Minimap element (src-tauri/src/minimap.rs); else the small pack this class writes.
 * Both read the same SUBTITLE (keep them in step):
 * <pre>"KZMg" + X + Y + 2 letters per cell, 33 x 33 cells, row by row (~2.2 KB)</pre>
 * <ul>
 *   <li>Cells sit on fixed world squares (blocks-per-cell wide): walking does not change what a cell shows.</li>
 *   <li>X / Y ("a".."h"): how far the player is inside the middle cell, in eighths; the pack slides the grid by
 *       that much, so the map glides instead of jumping a whole cell. The player is a dot fixed in the middle.</li>
 *   <li>"aa" = nothing, else the map palette index (base * 4 + shade) as two letters; "KZMgOFF" hides the map.</li>
 * </ul>
 * The HUD goes out as the title with no subtitle, so the subtitle is the map's own; {@link TitleChannel} sends
 * both and pauses them while another plugin's title is on screen. A store panel in the pack keeps the last map
 * after the game clears the subtitle, so only a changed map is sent.
 * Letters only, and no "#": JSON UI read slices that looked like numbers ("00") or began with "#" wrongly.
 */
final class HudMap {

    /** cells across the map's box */
    static final int CELLS = 32;
    /** cells in the data: one more, so the sliding grid never shows a gap */
    static final int DATA_CELLS = 33;
    /** "KZMg" + X + Y */
    static final int HEAD_LEN = 6;
    /** slide steps per cell (letters a..h) */
    static final int SLIDE = 8;
    /** what every map string starts with (the pack's store keeps only these) */
    static final String MARK = "KZMg";
    static final String OFF = MARK + "OFF";
    private static final String PACK_UUID = "3f6b2d71-8c4e-4a19-b5d0-7e2a9c1f4b68";
    private static final String MODULE_UUID = "c2a8e5f3-4b7d-4e61-9a3c-5d1f0b8e2a97";

    private final KaizerCorePlugin plugin;
    private final MapRenderer renderer;
    private Settings cfg = Settings.read(null);

    record Settings(boolean enabled, boolean defaultOn, int step, int intervalTicks, int chunksPerTick,
                    long refreshSeconds, Set<String> worlds, boolean skipCeiling, boolean ownPack) {

        static Settings read(ConfigurationSection c) {
            if (c == null) c = new org.bukkit.configuration.MemoryConfiguration();
            Set<String> worlds = new HashSet<>();
            for (String w : c.getStringList("worlds")) worlds.add(w.toLowerCase(Locale.ROOT));
            return new Settings(
                    c.getBoolean("enabled", false),
                    c.getBoolean("default-on", true),
                    Math.max(1, Math.min(4, c.getInt("blocks-per-cell", 2))),
                    Math.max(2, c.getInt("interval-ticks", 3)),
                    Math.max(1, c.getInt("chunks-per-tick", 8)),
                    Math.max(1, c.getLong("refresh-seconds", 30)),
                    worlds,
                    c.getBoolean("skip-ceiling-worlds", true),
                    c.getBoolean("own-pack", true));
        }
    }

    HudMap(KaizerCorePlugin plugin) {
        this.plugin = plugin;
        this.renderer = new MapRenderer(plugin);
    }

    Settings settings() { return cfg; }

    boolean running() { return renderer.running(); }

    /**
     * (Re)reads config.yml's minimap section and starts or stops the renderer.
     * Who draws the map on Bedrock: the HUD pack, when the HUD made in HUD Studio has a Minimap element (hud.yml
     * says so: minimap.enabled, with its place and size in the pack); else our own small pack (top-right corner)
     * when minimap.own-pack is true.
     */
    void reload() {
        cfg = Settings.read(plugin.getConfig().getConfigurationSection("minimap"));
        renderer.stop();
        GeyserPacks.forget("map");   // handed out only while it is used (from the next join on)
        if (!cfg.enabled()) return;
        if (MapRenderer.folia()) { plugin.getLogger().warning("The minimap is not available on Folia yet."); return; }
        if (!inHud()) {
            if (!cfg.ownPack()) {
                plugin.getLogger().info("Minimap: the HUD has no Minimap element (add one in HUD Studio) and minimap.own-pack is false, so it is off.");
                return;
            }
            writePack();
        }
        renderer.start(cfg.chunksPerTick(), cfg.refreshSeconds());
    }

    /** the HUD from HUD Studio has a Minimap element: its pack draws the map */
    boolean inHud() {
        Hud h = plugin.hud();
        return h != null && h.config().getBoolean("minimap.enabled", false);
    }

    /** blocks per map cell: the Minimap element's setting, else config.yml's */
    int step() {
        Hud h = plugin.hud();
        int s = inHud() ? h.config().getInt("minimap.blocks-per-cell", cfg.step()) : cfg.step();
        return Math.max(1, Math.min(4, s));
    }

    void stop() { renderer.stop(); }

    /* ───────────── per player ───────────── */

    boolean isOn(Player p) {
        Byte b = p.getPersistentDataContainer().get(KaizerCorePlugin.key("map"), PersistentDataType.BYTE);
        return b == null ? cfg.defaultOn() : b != 0;
    }

    void setOn(Player p, boolean on) {
        p.getPersistentDataContainer().set(KaizerCorePlugin.key("map"), PersistentDataType.BYTE, (byte) (on ? 1 : 0));
    }

    /** null when the player should see the map, else why not (for /kcore map status) */
    String whyNot(Player p) {
        if (!running()) return "the minimap is off on this server (minimap.enabled, or no Minimap element in the HUD and minimap.own-pack: false)";
        if (!plugin.isBedrock(p)) return "the minimap is for Bedrock players";
        if (!p.isOnline() || p.isDead()) return "dead";
        if (!p.hasPermission("kaizerui.minimap")) return "no permission kaizerui.minimap";
        if (p.getGameMode() == GameMode.SPECTATOR) return "spectator mode";
        World w = p.getWorld();
        if (cfg.skipCeiling() && w.hasCeiling()) return "this world has a roof (minimap.skip-ceiling-worlds)";
        if (!cfg.worlds().isEmpty() && !cfg.worlds().contains(w.getName().toLowerCase(Locale.ROOT))) return "world " + w.getName() + " is not in minimap.worlds";
        return isOn(p) ? null : "turned off with /kcore minimap off";
    }

    /** the map string for this player now (main thread) */
    String data(Player p) {
        org.bukkit.Location loc = p.getLocation();
        return dataAt(p.getWorld(), loc.getX(), loc.getZ(), step());
    }

    /**
     * The map string around (x, z): 33 x 33 cells on fixed world squares of {@code step} blocks, the middle one
     * holding (x, z), and the slide letters for where (x, z) is inside it.
     */
    String dataAt(World w, double x, double z, int step) {
        double u = x / step, v = z / step;
        int cellX = (int) Math.floor(u), cellZ = (int) Math.floor(v);
        int sx = Math.min(SLIDE - 1, (int) Math.floor((u - cellX) * SLIDE));
        int sz = Math.min(SLIDE - 1, (int) Math.floor((v - cellZ) * SLIDE));
        int half = CELLS / 2;
        StringBuilder sb = new StringBuilder(HEAD_LEN + DATA_CELLS * DATA_CELLS * 2)
                .append(MARK).append((char) ('a' + sx)).append((char) ('a' + sz));
        for (int r = 0; r < DATA_CELLS; r++) {
            for (int c = 0; c < DATA_CELLS; c++) {
                // the block in the middle of world cell (cellX + c - 16, cellZ + r - 16)
                int bx = (cellX + c - half) * step + step / 2, bz = (cellZ + r - half) * step + step / 2;
                sb.append(code(renderer.pixel(w, bx, bz)));
            }
        }
        return sb.toString();
    }

    /**
     * A Map element of a menu (Bedrock form), when the page opens: the area around the player or a fixed point.
     * The renderer runs from now on even when the HUD minimap is off; nearby chunks are read at once (up to 48),
     * the rest fill in for the next opening.
     */
    String snapshot(Player p, MenuDef.Element e) {
        if (MapRenderer.folia()) return OFF;
        if (!renderer.running()) renderer.start(cfg.chunksPerTick(), cfg.refreshSeconds());
        World w = p.getWorld();
        double x = p.getLocation().getX(), z = p.getLocation().getZ();
        if ("point".equalsIgnoreCase(e.mapCenter)) {
            if (!e.mapWorld.isEmpty()) {
                World named = org.bukkit.Bukkit.getWorld(e.mapWorld);
                if (named != null) w = named;
            }
            x = e.mapX + 0.5;
            z = e.mapZ + 0.5;
        }
        int step = e.mapBlocksPerCell;
        renderer.warm(w, (int) Math.floor(x), (int) Math.floor(z), (DATA_CELLS / 2 + 1) * step, 48);
        return dataAt(w, x, z, step);
    }

    int[] counts(Player p) { return renderer.counts(p.getWorld()); }

    /** Two letters per cell ("aa" = nothing) */
    private static String code(int idx) {
        if (idx < 0) return "zz";
        if ((idx >> 2) == 0) idx = 0;
        return "" + (char) ('a' + idx / 26) + (char) ('a' + idx % 26);
    }

    /* ───────────── the pack ───────────── */

    /** plugins/KaizerCore/bedrock/KaizerCore_map.mcpack, handed to Bedrock players by Geyser at join */
    private void writePack() {
        File out = new File(new File(plugin.getDataFolder(), "bedrock"), "KaizerCore_map.mcpack");
        String manifestTpl = "{\"format_version\":2,\"header\":{\"name\":\"KaizerCore Map\",\"description\":\"Live map on the HUD\","
                + "\"uuid\":\"" + PACK_UUID + "\",\"version\":[VER],\"min_engine_version\":[1,21,0]},"
                + "\"modules\":[{\"type\":\"resources\",\"uuid\":\"" + MODULE_UUID + "\",\"version\":[VER]}]}";
        // The game's title panel shows the subtitle as text: hide it while the subtitle is map data. The rule
        // keeps the HUD pack's own one (hide while the title is HUD data), so whichever pack's copy wins,
        // the HUD and the map both stay hidden and other plugins' titles still show.
        String hud = "{\"namespace\":\"hud\","
                + "\"hud_title_text\":{\"bindings\":["
                + "{\"binding_name\":\"#hud_title_text_string\",\"binding_type\":\"global\"},"
                + "{\"binding_name\":\"#hud_subtitle_text_string\",\"binding_type\":\"global\"},"
                + "{\"binding_type\":\"view\",\"source_property_name\":\"((((#hud_title_text_string - '" + Hud.PREFIX.substring(0, Hud.PREFIX.length() - 1) + "') = #hud_title_text_string)"
                + " and ((#hud_title_text_string - '@kz') = #hud_title_text_string))"
                + " and ((#hud_subtitle_text_string - '" + MARK + "') = #hud_subtitle_text_string))\",\"target_property_name\":\"#visible\"}]},"
                + "\"root_panel\":{\"modifications\":[{\"array_name\":\"controls\",\"operation\":\"insert_back\",\"value\":[{\"kz_map_store@kaizercore_map.store\":{}}]},"
                + "{\"array_name\":\"controls\",\"operation\":\"insert_back\",\"value\":[{\"kz_map@kaizercore_map.root\":{}}]}]}}";
        try {
            Map<String, byte[]> files = new LinkedHashMap<>();
            files.put("ui/_ui_defs.json", "{\"ui_defs\":[\"ui/kaizercore_map.json\"]}".getBytes(StandardCharsets.UTF_8));
            files.put("ui/hud_screen.json", hud.getBytes(StandardCharsets.UTF_8));
            files.put("ui/kaizercore_map.json", uiJson().getBytes(StandardCharsets.UTF_8));
            files.put("textures/kaizercore_map/c" + code(0) + ".png", png(0x00000000));
            files.put("textures/kaizercore_map/czz.png", png(0xFFFF3030));
            for (int i = 4; i < 256; i++) {
                int rgb = MapRenderer.paletteRgb(i);
                if (rgb >= 0) files.put("textures/kaizercore_map/c" + code(i) + ".png", png(0xFF000000 | rgb));
            }
            // the version follows every file, small parts only (large ones stopped Bedrock from joining)
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            for (Map.Entry<String, byte[]> e : files.entrySet()) { crc.update(e.getKey().getBytes(StandardCharsets.UTF_8)); crc.update(e.getValue()); }
            String ver = "1," + (crc.getValue() / 1000 % 1000) + "," + (crc.getValue() % 1000);
            Map<String, byte[]> all = new LinkedHashMap<>();
            all.put("manifest.json", manifestTpl.replace("VER", ver).getBytes(StandardCharsets.UTF_8));
            all.putAll(files);
            GeyserPacks.writeZip(out.toPath(), all);
        } catch (IOException e) {
            plugin.getLogger().warning("Minimap: could not write " + out + ": " + e);
            return;
        }
        if (!GeyserPacks.use(plugin, "map", out.toPath())) {
            plugin.getLogger().info("Minimap: copy plugins/KaizerCore/bedrock/KaizerCore_map.mcpack into Geyser's packs folder"
                    + " (Geyser is not on this server) so Bedrock players see the map.");
        }
    }

    private static byte[] png(int argb) throws IOException {
        // 4 x 4: Bedrock showed 1 x 1 pictures as the missing texture
        BufferedImage im = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) im.setRGB(x, y, argb);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        ImageIO.write(im, "png", b);
        return b.toByteArray();
    }

    /** one character of the data, read from "kzm" */
    private static String charExpr(int at) {
        return "(('%." + (at + 1) + "s' * #s) - ('%." + at + "s' * #s))";
    }

    private static final String VIEW_KZM = "{\"binding_type\":\"view\",\"source_control_name\":\"kzm\",\"resolve_ancestor_scope\":true,";

    /** spacers that slide the grid (see minimap.rs slide_spacers) */
    private static void spacers(StringBuilder sb, int k, int at, boolean horizontal) {
        for (int j = 1; j <= SLIDE; j++) {
            int d = Math.round((float) j * k / SLIDE) - Math.round((float) (j - 1) * k / SLIDE);
            if (d == 0) continue;
            StringBuilder or = new StringBuilder();
            for (int x = 0; x <= SLIDE - j; x++) {
                if (x > 0) or.append(" or ");
                or.append('(').append(charExpr(at)).append(" = '").append((char) ('a' + x)).append("')");
            }
            sb.append("{\"").append(horizontal ? "sx" : "sy").append(j).append("\":{\"type\":\"panel\",\"size\":")
                    .append(horizontal ? "[" + d + ",1]" : "[1," + d + "]")
                    .append(",\"bindings\":[").append(VIEW_KZM).append("\"source_property_name\":\"(").append(or)
                    .append(")\",\"target_property_name\":\"#visible\"}]}},");
        }
    }

    /** the fallback pack's map: 96 x 96 px (3 px cells) at the top right, square, no frame */
    static String uiJson() {
        int k = 3, box = k * CELLS, grid = k * DATA_CELLS;
        StringBuilder sb = new StringBuilder(1 << 19);
        sb.append("{\"namespace\":\"kaizercore_map\",");
        // the store (as the HUD pack keeps its title): copies the subtitle when it is a new map, and keeps it
        // after the game clears the subtitle (the copy runs only on visibility_changed)
        sb.append("\"store\":{\"type\":\"panel\",\"size\":[0,0],\"property_bag\":{\"#kzm_saved\":\"\"},\"bindings\":[")
                .append("{\"binding_name\":\"#hud_subtitle_text_string\",\"binding_type\":\"global\"},")
                .append("{\"binding_name\":\"#hud_subtitle_text_string\",\"binding_name_override\":\"#kzm_saved\",\"binding_type\":\"global\",\"binding_condition\":\"visibility_changed\"},")
                .append("{\"binding_type\":\"view\",\"source_property_name\":\"((not (#hud_subtitle_text_string = #kzm_saved)) and (not ((#hud_subtitle_text_string - '")
                .append(MARK).append("') = #hud_subtitle_text_string)))\",\"target_property_name\":\"#visible\"}]},");
        sb.append("\"root\":{\"type\":\"panel\",\"size\":[\"100%\",\"100%\"],\"layer\":30,\"controls\":[");
        sb.append("{\"grid_map\":{\"type\":\"panel\",\"size\":[").append(box).append(',').append(box)
                .append("],\"anchor_from\":\"top_right\",\"anchor_to\":\"top_right\",\"offset\":[-6,30],\"controls\":[");
        sb.append("{\"bg\":{\"type\":\"image\",\"texture\":\"textures/ui/white_background\",\"color\":[0,0,0],\"alpha\":0.45,\"size\":[")
                .append(box + 4).append(',').append(box + 4).append("],\"layer\":0}},");
        sb.append("{\"kzm\":{\"type\":\"panel\",\"size\":[").append(box).append(',').append(box)
                .append("],\"clips_children\":true,\"layer\":1,\"bindings\":[");
        sb.append("{\"binding_type\":\"view\",\"source_control_name\":\"kz_map_store\",\"source_property_name\":\"(#kzm_saved - '§r')\",\"target_property_name\":\"#s\"},");
        sb.append("{\"binding_type\":\"view\",\"source_property_name\":\"((('%.4s' * #s) = '").append(MARK)
                .append("') and (not (#s = '").append(OFF).append("')))\",\"target_property_name\":\"#visible\"}");
        sb.append("],\"controls\":[");
        sb.append("{\"sx\":{\"type\":\"stack_panel\",\"orientation\":\"horizontal\",\"anchor_from\":\"top_left\",\"anchor_to\":\"top_left\",\"offset\":[")
                .append(-k).append(',').append(-k).append("],\"size\":[").append(grid + k).append(',').append(grid + k).append("],\"controls\":[");
        spacers(sb, k, HEAD_LEN - 2, true);
        sb.append("{\"sy\":{\"type\":\"stack_panel\",\"orientation\":\"vertical\",\"size\":[").append(grid).append(',').append(grid + k)
                .append("],\"controls\":[");
        spacers(sb, k, HEAD_LEN - 1, false);
        sb.append("{\"grid\":{\"type\":\"panel\",\"size\":[").append(grid).append(',').append(grid).append("],\"controls\":[");
        for (int r = 0; r < DATA_CELLS; r++) {
            for (int c = 0; c < DATA_CELLS; c++) {
                int i = r * DATA_CELLS + c, s0 = HEAD_LEN + 2 * i, e = s0 + 2;
                if (i > 0) sb.append(',');
                sb.append("{\"c").append(i).append("\":{\"type\":\"image\",\"texture\":\"textures/kaizercore_map/caa\",\"keep_ratio\":false,\"size\":[")
                        .append(k + 1).append(',').append(k + 1).append("],\"offset\":[").append(c * k).append(',').append(r * k)
                        .append("],\"anchor_from\":\"top_left\",\"anchor_to\":\"top_left\",\"bindings\":[").append(VIEW_KZM)
                        .append("\"source_property_name\":\"('textures/kaizercore_map/c' + (('%.").append(e).append("s' * #s) - ('%.")
                        .append(s0).append("s' * #s)))\",\"target_property_name\":\"#texture\"}]}}");
            }
        }
        sb.append("]}}]}}]}},");   // grid, sy, sx
        sb.append("{\"player\":{\"type\":\"image\",\"texture\":\"textures/kaizercore_map/czz\",\"size\":[").append(k).append(',').append(k)
                .append("],\"layer\":5}}");
        sb.append("]}}]}}]}}");   // kzm, grid_map, root
        return sb.toString();
    }
}
