package kz.kaizercore;

import java.util.List;

import java.util.concurrent.ConcurrentHashMap;

import java.util.UUID;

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
 * <pre>"KZMg" + X + Y + D + 2 letters per cell, (n + 1) x (n + 1) cells, row by row (n = 32: ~2.2 KB)</pre>
 * <ul>
 *   <li>Cells sit on fixed world squares (blocks-per-cell wide): walking does not change what a cell shows.</li>
 *   <li>X / Y ("a".."h"): how far the player is inside the middle cell, in eighths; the pack slides the grid by
 *       that much, so the map glides instead of jumping a whole cell. The player is a dot fixed in the middle.</li>
 *   <li>D ("a".."p"): which way the player faces, 16 steps clockwise from north (the arrow's picture).</li>
 *   <li>"aa" = nothing, else the map palette index (base * 4 + shade) as two letters; "KZMgOFF" hides the map.</li>
 *   <li>n (cells across, 32 / 40 / 48) is the Minimap element's Detail, in hud.yml (minimap.cells).</li>
 * </ul>
 * The HUD goes out as the title with no subtitle, so the subtitle is the map's own; {@link TitleChannel} sends
 * both and pauses them while another plugin's title is on screen. A store panel in the pack keeps the last map
 * after the game clears the subtitle, so only a changed map is sent.
 * Letters only, and no "#": JSON UI read slices that looked like numbers ("00") or began with "#" wrongly.
 */
final class HudMap {

    /** cells across the map's box (own pack, menu maps); a HUD Minimap element may set 40 or 48 */
    static final int CELLS = 32;
    /** "KZMg" + X + Y + D */
    static final int HEAD_LEN = 7;
    /** directions of the player arrow (letters a..p) */
    static final int DIRS = 16;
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
    /** a Bedrock pack draws the HUD map (the HUD's Minimap element, or our own pack) */
    private boolean bedrockDrawn;

    record Settings(boolean enabled, boolean defaultOn, int step, int intervalTicks, int chunksPerTick,
                    long refreshSeconds, Set<String> worlds, boolean caves, boolean ownPack) {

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
                    !"off".equalsIgnoreCase(c.getString("roofed-worlds", "cave")),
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
    private final Map<UUID, Boolean> onCache = new ConcurrentHashMap<>();
    private volatile org.bukkit.configuration.file.YamlConfiguration cachedHudCfg;
    private volatile boolean cachedInHud;
    private volatile int cachedStep = 2;
    private volatile int cachedCells = CELLS;
    private volatile int cachedPins;
    private volatile boolean cachedCircle;

    private void syncHudCache() {
        Hud h = plugin.hud();
        org.bukkit.configuration.file.YamlConfiguration y = h != null ? h.config() : null;
        if (y == cachedHudCfg && y != null) return;
        boolean in = y != null && y.getBoolean("minimap.enabled", false);
        int st = in ? y.getInt("minimap.blocks-per-cell", cfg.step()) : cfg.step();
        int n = in ? y.getInt("minimap.cells", CELLS) : CELLS;
        cachedInHud = in;
        cachedStep = Math.max(1, Math.min(4, st));
        cachedCells = n >= 48 ? 48 : n >= 40 ? 40 : 32;
        cachedPins = in ? Math.max(0, Math.min(5, y.getInt("minimap.pins", 5))) : 0;
        cachedCircle = in && "circle".equalsIgnoreCase(y.getString("minimap.shape", "square"));
        cachedHudCfg = y;
    }

    void reload() {
        cfg = Settings.read(plugin.getConfig().getConfigurationSection("minimap"));
        cachedHudCfg = null;
        onCache.clear();
        syncHudCache();
        renderer.stop();
        GeyserPacks.forget("map");   // handed out only while it is used (from the next join on)
        if (!cfg.enabled()) return;
        if (MapRenderer.folia()) { plugin.getLogger().warning("The minimap is not available on Folia yet."); return; }
        bedrockDrawn = inHud() || cfg.ownPack();
        if (!inHud()) {
            if (cfg.ownPack()) writePack();
            else plugin.getLogger().info("Minimap: the HUD has no Minimap element (add one in HUD Studio) and minimap.own-pack is false, so Bedrock players get none.");
        }
        // the renderer also feeds the Java off-hand map and the menus' maps
        renderer.start(cfg.chunksPerTick(), cfg.refreshSeconds());
    }

    /** the HUD from HUD Studio has a Minimap element: its pack draws the map */
    boolean inHud() {
        syncHudCache();
        return cachedInHud;
    }

    /** blocks per map cell: the Minimap element's setting, else config.yml's */
    int step() {
        syncHudCache();
        return cachedStep;
    }

    void stop() { renderer.stop(); }

    /* ───────────── per player ───────────── */

    boolean isOn(Player p) {
        UUID id = p.getUniqueId();
        Boolean cached = onCache.get(id);
        if (cached != null) return cached;
        Byte b = p.getPersistentDataContainer().get(KaizerCorePlugin.key("map"), PersistentDataType.BYTE);
        boolean on = b == null ? cfg.defaultOn() : b != 0;
        onCache.put(id, on);
        return on;
    }

    void setOn(Player p, boolean on) {
        p.getPersistentDataContainer().set(KaizerCorePlugin.key("map"), PersistentDataType.BYTE, (byte) (on ? 1 : 0));
        onCache.put(p.getUniqueId(), on);
    }

    /** null when the player should see the map, else why not (for /kcore map status) */
    String whyNot(Player p) {
        if (!running() || !bedrockDrawn) return "the minimap is off on this server (minimap.enabled, or no Minimap element in the HUD and minimap.own-pack: false)";
        if (!plugin.isBedrock(p)) return JavaHudMap.drawing(p) ? "Java: BetterHud draws it on the HUD" : "Java players get the map in their off hand (minimap.java), or on the HUD with BetterHud";
        if (!p.isOnline() || p.isDead()) return "dead";
        if (!p.hasPermission("kaizerui.minimap")) return "no permission kaizerui.minimap";
        if (p.getGameMode() == GameMode.SPECTATOR) return "spectator mode";
        String world = whyNotWorld(p.getWorld());
        if (world != null) return world;
        return isOn(p) ? null : "turned off with /kcore minimap off";
    }

    /** null when the minimap may show in this world */
    String whyNotWorld(World w) {
        if (!cfg.caves() && w.hasCeiling()) return "this world has a roof (minimap.roofed-worlds: off)";
        if (!cfg.worlds().isEmpty() && !cfg.worlds().contains(w.getName().toLowerCase(Locale.ROOT))) return "world " + w.getName() + " is not in minimap.worlds";
        return null;
    }

    /** a map colour for the Java off-hand map */
    int pixel(World w, int x, int z, int band) {
        return renderer.pixel(w, x, z, band);
    }

    MapRenderer renderer() { return renderer; }

    long revision() { return renderer.revision(); }

    /** cells across for the HUD map: the Minimap element's Detail (hud.yml minimap.cells), else 32 */
    int cells() {
        syncHudCache();
        return cachedCells;
    }

    /** the cave band in a roofed world (the Nether), else the view from the sky */
    int band(World w, double y) {
        return w.hasCeiling() && cfg.caves() ? MapRenderer.band(y) : MapRenderer.SURFACE;
    }

    /** the map string for this player now (main thread); home pins after the cells when the HUD draws them */
    String data(Player p) {
        org.bukkit.Location loc = p.getLocation();
        World w = p.getWorld();
        int step = step(), n = cells();
        String s = dataAt(w, loc.getX(), loc.getZ(), step, n, loc.getYaw(), band(w, loc.getY()));
        int pins = hudPins();
        if (pins <= 0) return s;
        StringBuilder sb = new StringBuilder(s);
        List<int[]> cells = pinCells(p, w, loc.getX(), loc.getZ(), step, n, pins, hudCircle());
        for (int[] c : cells) {
            sb.append((char) ('a' + c[0] / 7)).append((char) ('a' + c[0] % 7)).append((char) ('a' + c[1] / 7)).append((char) ('a' + c[1] % 7));
        }
        for (int i = cells.size(); i < pins; i++) sb.append("zzzz");
        return sb.toString();
    }

    /** home pins the HUD's Minimap element draws (hud.yml minimap.pins; defaults to 5 when inHud so older hud.yml still gets pins) */
    int hudPins() {
        syncHudCache();
        return cachedPins;
    }

    boolean hudCircle() {
        syncHudCache();
        return cachedCircle;
    }

    /** the player's homes, read at most every 2 s (the HUD asks several times a second) */
    private final Map<UUID, Object[]> homeCache = new ConcurrentHashMap<>();

    @SuppressWarnings("unchecked")
    List<Homes.Home> homesOf(Player p) {
        Object[] c = homeCache.get(p.getUniqueId());
        long now = System.currentTimeMillis();
        if (c != null && now - (long) c[0] < 2000) return (List<Homes.Home>) c[1];
        List<Homes.Home> list = Homes.of(p);
        homeCache.put(p.getUniqueId(), new Object[]{now, list});
        return list;
    }

    /**
     * Homes inside the map's frame, nearest first (at most max): {column, row} in the (n + 1) grid of
     * {@link #dataAt}, whose middle cell holds (x, z). A pin only shows while its home is on the visible map.
     */
    List<int[]> pinCells(Player p, World w, double x, double z, int step, int n, int max, boolean circle) {
        List<int[]> out = new java.util.ArrayList<>();
        if (max <= 0) return out;
        double u = x / step, v = z / step;
        int cellX = (int) Math.floor(u), cellZ = (int) Math.floor(v), half = n / 2;
        // the map's middle in grid cells (the player, a part of the way into the middle cell)
        double cx = half + (u - cellX), cz = half + (v - cellZ), reach = n / 2.0 - 1.2;
        List<double[]> found = new java.util.ArrayList<>();
        for (Homes.Home h : homesOf(p)) {
            if (!h.world().equalsIgnoreCase(w.getName())) continue;
            int hc = Math.floorDiv((int) Math.floor(h.x()), step) - cellX + half;
            int hr = Math.floorDiv((int) Math.floor(h.z()), step) - cellZ + half;
            double dx = hc + 0.5 - cx, dz = hr + 0.5 - cz;
            boolean inside = circle ? dx * dx + dz * dz <= reach * reach : Math.abs(dx) <= n / 2.0 - 0.6 && Math.abs(dz) <= n / 2.0 - 0.6;
            if (!inside || hc < 0 || hr < 0 || hc > n || hr > n) continue;
            found.add(new double[]{dx * dx + dz * dz, hc, hr});
        }
        found.sort(java.util.Comparator.comparingDouble(a -> a[0]));
        for (int i = 0; i < Math.min(max, found.size()); i++) out.add(new int[]{(int) found.get(i)[1], (int) found.get(i)[2]});
        return out;
    }

    void forgetHomes(UUID id) { homeCache.remove(id); }

    /** arrow letter: yaw 180 = north = "a", then clockwise (east "e", south "i", west "m") */
    static char direction(float yaw) {
        double a = ((yaw + 180.0) % 360.0 + 360.0) % 360.0;
        return (char) ('a' + ((int) Math.round(a / (360.0 / DIRS)) % DIRS));
    }

    /**
     * The map string around (x, z): (n + 1) x (n + 1) cells on fixed world squares of {@code step} blocks, the
     * middle one holding (x, z), the slide letters for where (x, z) is inside it, and the facing letter.
     */
    String dataAt(World w, double x, double z, int step, int n, float yaw, int band) {
        double u = x / step, v = z / step;
        int cellX = (int) Math.floor(u), cellZ = (int) Math.floor(v);
        int sx = Math.min(SLIDE - 1, (int) Math.floor((u - cellX) * SLIDE));
        int sz = Math.min(SLIDE - 1, (int) Math.floor((v - cellZ) * SLIDE));
        int half = n / 2, data = n + 1;
        MapRenderer.Sampler sampler = renderer.sampler(w, band);
        StringBuilder sb = new StringBuilder(HEAD_LEN + data * data * 2)
                .append(MARK).append((char) ('a' + sx)).append((char) ('a' + sz)).append(direction(yaw));
        for (int r = 0; r < data; r++) {
            int bz = (cellZ + r - half) * step + step / 2;
            for (int c = 0; c < data; c++) {
                // the block in the middle of world cell (cellX + c - n/2, cellZ + r - n/2)
                int bx = (cellX + c - half) * step + step / 2;
                sb.append(code(sampler.pixel(bx, bz)));
            }
        }
        return sb.toString();
    }

    /**
     * A Map element of a menu (Bedrock form), when the page opens: the area around the player or a fixed point.
     * The renderer runs from now on even when the HUD minimap is off; nearby chunks are read at once (up to 16),
     * the rest fill in for the next opening.
     */
    String snapshot(Player p, MenuDef.Element e) {
        if (MapRenderer.folia()) return OFF;
        if (!renderer.running()) renderer.start(cfg.chunksPerTick(), cfg.refreshSeconds());
        World w = p.getWorld();
        double x = p.getLocation().getX(), y = p.getLocation().getY(), z = p.getLocation().getZ();
        if ("point".equalsIgnoreCase(e.mapCenter)) {
            if (!e.mapWorld.isEmpty()) {
                World named = org.bukkit.Bukkit.getWorld(e.mapWorld);
                if (named != null) w = named;
            }
            x = e.mapX + 0.5;
            z = e.mapZ + 0.5;
        }
        int step = e.mapBlocksPerCell, band = band(w, y);
        renderer.warm(w, (int) Math.floor(x), (int) Math.floor(z), (CELLS / 2 + 1) * step, 16, band);
        return dataAt(w, x, z, step, CELLS, p.getLocation().getYaw(), band);
    }

    /**
     * The big map of a menu ("world" mode): (2 x view) x (2 x view) cells around the player, or the world's spawn
     * when the page shows another world (map-world, e.g. "{world}" from open:page?world=world_nether). Homes in
     * that world are painted in as 3 x 3 pins (orange "zh" with a dark "zk" edge). Facing letter "z" = the player
     * is not in this world (no arrow). Only explored places have colours (the renderer's map on disk).
     */
    String worldSnapshot(Player p, MenuDef.Element e) {
        int[] v = bedrockView(p, e);
        String s = worldSnapshot(p, e, e.mapDataCells, v[0], v[1], v[2], true);
        if ((v[0] == 0 && v[1] == 0) || s.length() < HEAD_LEN) return s;
        // moved away from the player: the pack's arrow sits in the middle, so it goes, and the player is a red cell
        char[] out = s.toCharArray();
        boolean here = out[6] != 'z';
        out[6] = 'z';
        if (here) {
            int n = e.mapDataCells, data = n + 1;
            int r = n / 2 - v[1], c = n / 2 - v[0];
            if (r >= 0 && c >= 0 && r < data && c < data) {
                int at = HEAD_LEN + 2 * (r * data + c);
                out[at] = 'z';
                out[at + 1] = 'z';
            }
        }
        return new String(out);
    }

    /* ───────────── map buttons (map:up / down / left / right / in / out / home) ───────────── */

    private static final int[] ZOOMS = {1, 2, 4, 8, 16};
    private final Map<UUID, Map<String, int[]>> bedrockViews = new ConcurrentHashMap<>();
    private final Set<UUID> keepViews = ConcurrentHashMap.newKeySet();

    /** a Bedrock player's big map: {pan x, pan z (cells), blocks per cell} */
    int[] bedrockView(Player p, MenuDef.Element e) {
        return bedrockViews.computeIfAbsent(p.getUniqueId(), k -> new ConcurrentHashMap<>())
                .computeIfAbsent(e.id, k -> new int[]{0, 0, Math.max(1, Math.min(16, e.mapBlocksPerCell))});
    }

    /** the next opening of a page is a map button's reopen: keep where the map was */
    void keepViews(Player p) { keepViews.add(p.getUniqueId()); }

    /** a Bedrock page opens: the map starts on the player again, unless a map button reopened it */
    void openedMenu(Player p) {
        if (!keepViews.remove(p.getUniqueId())) bedrockViews.remove(p.getUniqueId());
    }

    void forgetViews(UUID id) { bedrockViews.remove(id); keepViews.remove(id); onCache.remove(id); }

    /** one map button on a view {pan x, pan z, blocks per cell}; move = cells per press */
    static void mapAction(int[] v, String what, int move) {
        switch (what.trim().toLowerCase(Locale.ROOT)) {
            case "up", "north" -> v[1] -= move;
            case "down", "south" -> v[1] += move;
            case "left", "west" -> v[0] -= move;
            case "right", "east" -> v[0] += move;
            case "home", "center", "centre", "me" -> { v[0] = 0; v[1] = 0; }
            case "in", "zoomin", "zoom_in", "out", "zoomout", "zoom_out" -> {
                boolean in = what.trim().toLowerCase(Locale.ROOT).contains("in");
                int at = 0;
                for (int i = 0; i < ZOOMS.length; i++) if (ZOOMS[i] <= v[2]) at = i;
                int next = ZOOMS[Math.max(0, Math.min(ZOOMS.length - 1, at + (in ? -1 : 1)))];
                if (next != v[2]) {
                    v[0] = (int) Math.round(v[0] * (double) v[2] / next);
                    v[1] = (int) Math.round(v[1] * (double) v[2] / next);
                    v[2] = next;
                }
            }
            default -> { }
        }
        v[0] = Math.max(-1_000_000, Math.min(1_000_000, v[0]));
        v[1] = Math.max(-1_000_000, Math.min(1_000_000, v[1]));
    }

    /** a map button on Bedrock: every big map of the page moves (the page is then opened again) */
    void bedrockMapAction(Player p, MenuDef menu, String what) {
        for (MenuDef.Element e : menu.elements) {
            if (e.type != MenuDef.Type.MAP || !"world".equalsIgnoreCase(e.mapMode)) continue;
            mapAction(bedrockView(p, e), what, Math.max(1, e.mapViewCells / 2));
        }
    }

    /** The big map's data, n x n cells, its middle moved by (panX, panZ) cells from the player / spawn (Java panning) */
    String worldSnapshot(Player p, MenuDef.Element e, int n, int panX, int panZ, int step, boolean pins) {
        if (MapRenderer.folia()) return OFF;
        if (!renderer.running()) renderer.start(cfg.chunksPerTick(), cfg.refreshSeconds());
        World w = p.getWorld();
        String wanted = plugin.resolveText(p, e.mapWorld).trim();
        if (!wanted.isEmpty() && !wanted.contains("{")) {
            World named = org.bukkit.Bukkit.getWorld(wanted);
            if (named != null) w = named;
        }
        boolean here = w.equals(p.getWorld());
        org.bukkit.Location c = here ? p.getLocation() : w.getSpawnLocation();
        if ("point".equalsIgnoreCase(e.mapCenter)) c = new org.bukkit.Location(w, e.mapX + 0.5, c.getY(), e.mapZ + 0.5);
        int band = band(w, c.getY());
        double x = c.getX() + (double) panX * step, z = c.getZ() + (double) panZ * step;
        renderer.warm(w, (int) Math.floor(x), (int) Math.floor(z), (n / 2 + 1) * step, 16, band);
        String s = dataAt(w, x, z, step, n, c.getYaw(), band);
        char[] out = s.toCharArray();
        if (!here) out[6] = 'z';
        if (!pins) return new String(out);
        // homes as pins
        int cellX = Math.floorDiv((int) Math.floor(x), step), cellZ = Math.floorDiv((int) Math.floor(z), step);
        int half = n / 2, data = n + 1;
        for (Homes.Home h : homesOf(p)) {
            if (!h.world().equalsIgnoreCase(w.getName())) continue;
            int hc = Math.floorDiv((int) Math.floor(h.x()), step) - cellX + half, hr = Math.floorDiv((int) Math.floor(h.z()), step) - cellZ + half;
            for (int dr = -1; dr <= 1; dr++) for (int dc = -1; dc <= 1; dc++) {
                int r = hr + dr, col = hc + dc;
                if (r < 0 || col < 0 || r >= data || col >= data) continue;
                int at = HEAD_LEN + 2 * (r * data + col);
                out[at] = 'z';
                out[at + 1] = dr == 0 && dc == 0 ? 'h' : 'k';
            }
        }
        return new String(out);
    }

    /**
     * The Map element as a 32 x 32 picture (ARGB) for Java menus, drawn as text like the player heads: the same
     * letters as Bedrock (area or big map, pins included), the player as a red dot with a lighter pixel the way
     * they face, nothing outside a circle when the element is round. The big map is drawn around its own middle,
     * moved by (panX, panZ) cells, step blocks per cell (Java players click / scroll it).
     */
    int[][] javaPicture(Player p, MenuDef.Element e) { return javaPicture(p, e, 0, 0, e.mapBlocksPerCell); }

    int[][] javaPicture(Player p, MenuDef.Element e, int panX, int panZ, int step) {
        boolean big = "world".equalsIgnoreCase(e.mapMode);
        String s = big ? worldSnapshot(p, e, CELLS, panX, panZ, step, true) : snapshot(p, e);
        if (!big) { panX = 0; panZ = 0; }
        int n = CELLS, data = n + 1, from = 0;
        // Java text has no see-through colours: places not explored yet are empty (or the background when it is
        // mostly solid)
        int bgA = e.mapBgAlpha >= 0.5 ? 0xFF : 0;
        int bg = 0xFFFFFF & parseHex(e.mapBgColor);
        boolean circle = "circle".equalsIgnoreCase(e.mapShape);
        int[][] g = new int[CELLS][CELLS];
        for (int r = 0; r < CELLS; r++) {
            for (int c = 0; c < CELLS; c++) {
                double dx = c + 0.5 - CELLS / 2.0, dy = r + 0.5 - CELLS / 2.0;
                if (circle && dx * dx + dy * dy > (CELLS / 2.0) * (CELLS / 2.0)) { g[r][c] = 0; continue; }
                int at = HEAD_LEN + 2 * ((r + from) * data + (c + from));
                int argb = (bgA << 24) | bg;
                if (s.length() >= at + 2) {
                    char a = s.charAt(at), b = s.charAt(at + 1);
                    if (a == 'z') argb = b == 'h' ? 0xFFFF961E : 0xFF1C1C1C;
                    else {
                        int idx = (a - 'a') * 26 + (b - 'a');
                        int rgb = MapRenderer.paletteRgb(idx);
                        if (rgb >= 0) argb = 0xFF000000 | rgb;
                    }
                }
                g[r][c] = argb;
            }
        }
        int pr = CELLS / 2 - panZ, pc = CELLS / 2 - panX;
        if (s.length() > 6 && s.charAt(6) != 'z' && pr >= 1 && pc >= 1 && pr < CELLS - 1 && pc < CELLS - 1) {
            g[pr][pc] = 0xFFFF3030;
            // a lighter pixel next to it, the way the player faces (8 ways)
            int d = ((s.charAt(6) - 'a') + 1) / 2 % 8;
            int[][] way = {{0, -1}, {1, -1}, {1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}};
            g[pr + way[d][1]][pc + way[d][0]] = 0xFFFFC0C0;
        }
        return g;
    }

    /** A Java menu map: n x n colours (ARGB, 0 = empty), the player's cell and the way they face (dir -1 = none) */
    record JavaPic(int[][] g, int dir, int pr, int pc) {}

    /**
     * The Map element for Java menus drawn with the map font (MapText): gw x gh cells around the player / the
     * point / the other world's spawn, moved by (panX, panZ) cells, step blocks per cell (read straight from the
     * renderer, no data string); homes as pins on the big map; the frame (map-border) as a 1 px edge; places not
     * explored yet are empty (Java text has no see-through colours) unless the background is mostly solid.
     */
    JavaPic javaMap(Player p, MenuDef.Element e, int gw, int gh, int panX, int panZ, int step) {
        return javaMap(p, e, gw, gh, panX, panZ, step, 12);
    }

    JavaPic javaMap(Player p, MenuDef.Element e, int gw, int gh, int panX, int panZ, int step, int warmCap) {
        int[][] g = new int[gh][gw];
        if (MapRenderer.folia()) return new JavaPic(g, -1, 0, 0);
        if (!renderer.running()) renderer.start(cfg.chunksPerTick(), cfg.refreshSeconds());
        boolean big = "world".equalsIgnoreCase(e.mapMode);
        World w = p.getWorld();
        String wanted = plugin.resolveText(p, e.mapWorld).trim();
        if ((big || "point".equalsIgnoreCase(e.mapCenter)) && !wanted.isEmpty() && !wanted.contains("{")) {
            World named = org.bukkit.Bukkit.getWorld(wanted);
            if (named != null) w = named;
        }
        boolean here = w.equals(p.getWorld());
        org.bukkit.Location c = here ? p.getLocation() : w.getSpawnLocation();
        if ("point".equalsIgnoreCase(e.mapCenter)) c = new org.bukkit.Location(w, e.mapX + 0.5, c.getY(), e.mapZ + 0.5);
        int band = band(w, c.getY());
        double x = c.getX() + (double) panX * step, z = c.getZ() + (double) panZ * step;
        if (warmCap > 0) renderer.warm(w, (int) Math.floor(x), (int) Math.floor(z), (Math.max(gw, gh) / 2 + 1) * step, warmCap, band);
        int cellX = Math.floorDiv((int) Math.floor(x), step), cellZ = Math.floorDiv((int) Math.floor(z), step);
        int hx = gw / 2, hz = gh / 2;
        int bg = e.mapBgAlpha >= 0.5 ? 0xFF000000 | (0xFFFFFF & parseHex(e.mapBgColor)) : 0;
        MapRenderer.Sampler sampler = renderer.sampler(w, band);
        for (int r = 0; r < gh; r++) {
            int bz = (cellZ + r - hz) * step + step / 2;
            int[] row = g[r];
            for (int col = 0; col < gw; col++) {
                int bx = (cellX + col - hx) * step + step / 2;
                int rgb = MapRenderer.paletteRgb(sampler.pixel(bx, bz));
                row[col] = rgb < 0 ? bg : 0xFF000000 | rgb;
            }
        }
        if (big) {
            for (Homes.Home h : homesOf(p)) {
                if (!h.world().equalsIgnoreCase(w.getName())) continue;
                int hc = Math.floorDiv((int) Math.floor(h.x()), step) - cellX + hx, hr = Math.floorDiv((int) Math.floor(h.z()), step) - cellZ + hz;
                for (int dr = -2; dr <= 2; dr++) for (int dc = -2; dc <= 2; dc++) {
                    int rr = hr + dr, cc = hc + dc;
                    if (rr < 0 || cc < 0 || rr >= gh || cc >= gw || Math.abs(dr) + Math.abs(dc) > 2) continue;
                    g[rr][cc] = Math.abs(dr) + Math.abs(dc) == 2 ? 0xFF1C1C1C : 0xFFFF961E;   // an orange diamond, dark edge
                }
            }
        }
        boolean circle = gw == gh && "circle".equalsIgnoreCase(e.mapShape);
        int edge = 0xFF000000 | (0xFFFFFF & parseHex(e.mapBorderColor));
        if (circle) {
            double half = gw / 2.0, halfSq = half * half, innerSq = (half - 1.1) * (half - 1.1);
            for (int r = 0; r < gh; r++) {
                double dy = r + 0.5 - half, dySq = dy * dy;
                int[] row = g[r];
                for (int col = 0; col < gw; col++) {
                    double dx = col + 0.5 - half, dSq = dx * dx + dySq;
                    if (dSq > halfSq) row[col] = 0;
                    else if (e.mapBorder && dSq > innerSq) row[col] = edge;
                }
            }
        } else if (e.mapBorder && gh > 0 && gw > 0) {
            java.util.Arrays.fill(g[0], edge);
            java.util.Arrays.fill(g[gh - 1], edge);
            for (int r = 1; r < gh - 1; r++) {
                g[r][0] = edge;
                g[r][gw - 1] = edge;
            }
        }
        int pr = Math.floorDiv((int) Math.floor(c.getZ()), step) - cellZ + hz, pc = Math.floorDiv((int) Math.floor(c.getX()), step) - cellX + hx;
        int dir = here && !"point".equalsIgnoreCase(e.mapCenter) ? direction(c.getYaw()) - 'a' : -1;
        if (here && "point".equalsIgnoreCase(e.mapCenter)) {
            org.bukkit.Location me = p.getLocation();
            pr = Math.floorDiv(me.getBlockZ(), step) - cellZ + hz;
            pc = Math.floorDiv(me.getBlockX(), step) - cellX + hx;
            dir = direction(me.getYaw()) - 'a';
        }
        return new JavaPic(g, dir, pr, pc);
    }

    /** map colour index → RGB, -1 = nothing (cached) */
    static int rgbOf(int idx) {
        return MapRenderer.paletteRgb(idx);
    }

    private static final String[] CODE_CACHE = new String[256];
    static {
        for (int i = 0; i < 256; i++) {
            int k = (i >> 2) == 0 ? 0 : i;
            CODE_CACHE[i] = "" + (char) ('a' + k / 26) + (char) ('a' + k % 26);
        }
    }

    private static int parseHex(String hex) {
        try {
            return Integer.parseInt(hex.replace("#", "").trim(), 16);
        } catch (Exception ex) {
            return 0;
        }
    }

    int[] counts(Player p) { return renderer.counts(p.getWorld()); }

    /** Two letters per cell ("aa" = nothing) */
    private static String code(int idx) {
        if (idx < 0) return "zz";
        return CODE_CACHE[idx & 255];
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
            for (int d = 0; d < DIRS; d++) files.put("textures/kaizercore_map/arrow_" + (char) ('a' + d) + ".png", arrowPng(d));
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

    /** 32 x 32 player arrow (white, dark edge) turned d sixteenths clockwise from up (as minimap.rs arrow_png) */
    private static byte[] arrowPng(int d) throws IOException {
        BufferedImage im = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = im.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        g.rotate(d * Math.PI * 2 / DIRS, 16, 16);
        java.awt.geom.Path2D.Double arrow = new java.awt.geom.Path2D.Double();
        arrow.moveTo(16, 3); arrow.lineTo(26, 28); arrow.lineTo(16, 22); arrow.lineTo(6, 28); arrow.closePath();
        g.setColor(new java.awt.Color(255, 255, 255));
        g.fill(arrow);
        g.setStroke(new java.awt.BasicStroke(2f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
        g.setColor(new java.awt.Color(30, 30, 30));
        g.draw(arrow);
        g.dispose();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        ImageIO.write(im, "png", b);
        return b.toByteArray();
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
        int k = 3, data = CELLS + 1, box = k * CELLS, grid = k * data;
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
        // kzm: the whole map (background, cells, arrow) shows only while there is a map
        sb.append("{\"kzm\":{\"type\":\"panel\",\"size\":[").append(box).append(',').append(box)
                .append("],\"anchor_from\":\"top_right\",\"anchor_to\":\"top_right\",\"offset\":[-6,30],\"bindings\":[");
        sb.append("{\"binding_type\":\"view\",\"source_control_name\":\"kz_map_store\",\"source_property_name\":\"(#kzm_saved - '§r')\",\"target_property_name\":\"#s\"},");
        sb.append("{\"binding_type\":\"view\",\"source_property_name\":\"((('%.4s' * #s) = '").append(MARK)
                .append("') and (not (#s = '").append(OFF).append("')))\",\"target_property_name\":\"#visible\"}");
        sb.append("],\"controls\":[");
        sb.append("{\"bg\":{\"type\":\"image\",\"texture\":\"textures/ui/white_background\",\"color\":[0,0,0],\"alpha\":0.45,\"size\":[")
                .append(box + 4).append(',').append(box + 4).append("],\"layer\":0}},");
        sb.append("{\"clip\":{\"type\":\"panel\",\"size\":[").append(box).append(',').append(box)
                .append("],\"clips_children\":true,\"layer\":1,\"controls\":[");
        sb.append("{\"sx\":{\"type\":\"stack_panel\",\"orientation\":\"horizontal\",\"anchor_from\":\"top_left\",\"anchor_to\":\"top_left\",\"offset\":[")
                .append(-k).append(',').append(-k).append("],\"size\":[").append(grid + k).append(',').append(grid + k).append("],\"controls\":[");
        spacers(sb, k, 4, true);
        sb.append("{\"sy\":{\"type\":\"stack_panel\",\"orientation\":\"vertical\",\"size\":[").append(grid).append(',').append(grid + k)
                .append("],\"controls\":[");
        spacers(sb, k, 5, false);
        sb.append("{\"grid\":{\"type\":\"panel\",\"size\":[").append(grid).append(',').append(grid).append("],\"controls\":[");
        for (int r = 0; r < data; r++) {
            for (int c = 0; c < data; c++) {
                int i = r * data + c, s0 = HEAD_LEN + 2 * i, e = s0 + 2;
                if (i > 0) sb.append(',');
                sb.append("{\"c").append(i).append("\":{\"type\":\"image\",\"texture\":\"textures/kaizercore_map/caa\",\"keep_ratio\":false,\"size\":[")
                        .append(k + 1).append(',').append(k + 1).append("],\"offset\":[").append(c * k).append(',').append(r * k)
                        .append("],\"anchor_from\":\"top_left\",\"anchor_to\":\"top_left\",\"bindings\":[").append(VIEW_KZM)
                        .append("\"source_property_name\":\"('textures/kaizercore_map/c' + (('%.").append(e).append("s' * #s) - ('%.")
                        .append(s0).append("s' * #s)))\",\"target_property_name\":\"#texture\"}]}}");
            }
        }
        sb.append("]}}]}}]}}]}},");   // grid, sy, sx, clip
        sb.append("{\"player\":{\"type\":\"image\",\"texture\":\"textures/kaizercore_map/arrow_a\",\"size\":[").append(3 * k).append(',').append(3 * k)
                .append("],\"layer\":5,\"bindings\":[").append(VIEW_KZM).append("\"source_property_name\":\"('textures/kaizercore_map/arrow_' + ")
                .append(charExpr(6)).append(")\",\"target_property_name\":\"#texture\"}]}}");
        sb.append("]}}]}}");   // kzm, root
        return sb.toString();
    }
}
