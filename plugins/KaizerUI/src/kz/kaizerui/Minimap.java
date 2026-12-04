package kz.kaizerui;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.CRC32;

/**
 * Minimap: a map drawn by the server around the player, shown in their off hand.
 *
 * The map item exists on the player's client only. When the server tells the client that the off-hand slot is
 * empty, the packet is changed to show the map instead; the server's inventory is never touched, so nothing the
 * player owns can be replaced or lost, and as soon as they put something in their off hand the real item shows.
 * Geyser turns the map into a Bedrock map; the Bedrock pack this class writes (KaizerUI_minimap.mcpack) moves the
 * off-hand map to a corner of the screen. Needs PacketEvents. Not on Folia (the map reads chunks of other regions).
 */
final class Minimap implements Listener {

    static final int SIZE = 128;

    private final KaizerUIPlugin plugin;
    private final NamespacedKey toggleKey;
    private Settings cfg;
    private BukkitTask task;
    final MapTest test;
    private long tick;

    /** players whose empty off hand is shown as the map (read from the netty thread) */
    final Set<UUID> active = ConcurrentHashMap.newKeySet();
    private final Map<UUID, View> views = new HashMap<>();

    /* chunk colour cache, per world: chunk key -> 16x16 columns */
    private final Map<UUID, Map<Long, Cols>> cache = new HashMap<>();
    private final LinkedHashSet<Pending> queue = new LinkedHashSet<>();
    private final Map<Integer, Integer> baseOfRgb = new HashMap<>();
    private int waterBase = -1;

    private record Pending(UUID world, long chunk) {}

    /** 256 columns of a chunk: map base colour (0 = nothing) and height / water depth */
    private static final class Cols {
        final byte[] base = new byte[256];
        final short[] height = new short[256];
        final byte[] depth = new byte[256];
        long time;
    }

    private static final class View {
        byte[] sent;            // last image the client has
        UUID world;
        long lastFull;
        int lastDecoHash = Integer.MIN_VALUE;
        long lastDeco;
    }

    record Settings(boolean enabled, boolean java, boolean bedrock, boolean defaultOn, int zoom,
                    int imageTicks, int arrowTicks, int chunksPerTick, long refreshMs, boolean showPlayers,
                    Set<String> worlds, boolean skipCeiling, int mapId, String itemName,
                    double[] bPos, double[] bRot, double bScale, boolean bHideArm, boolean bPack, boolean mapTest) {

        static Settings read(ConfigurationSection c) {
            if (c == null) c = new org.bukkit.configuration.MemoryConfiguration();
            Set<String> worlds = new HashSet<>();
            for (String w : c.getStringList("worlds")) worlds.add(w.toLowerCase(Locale.ROOT));
            ConfigurationSection b = c.getConfigurationSection("bedrock-pack");
            if (b == null) b = new org.bukkit.configuration.MemoryConfiguration();
            int zoom = c.getInt("zoom", 1);
            zoom = zoom >= 4 ? 4 : zoom >= 2 ? 2 : 1;
            return new Settings(
                    c.getBoolean("enabled", false),
                    c.getBoolean("java", true),
                    c.getBoolean("bedrock", true),
                    c.getBoolean("default-on", true),
                    zoom,
                    Math.max(2, c.getInt("image-interval-ticks", 10)),
                    Math.max(1, c.getInt("arrow-interval-ticks", 2)),
                    Math.max(1, c.getInt("chunks-per-tick", 8)),
                    Math.max(1, c.getLong("refresh-seconds", 30)) * 1000L,
                    c.getBoolean("show-players", false),
                    worlds,
                    c.getBoolean("skip-ceiling-worlds", true),
                    c.getInt("map-id", 2_000_000_000),
                    c.getString("item-name", "Minimap"),
                    triple(b.getDoubleList("position"), 0, 10, 0),
                    triple(b.getDoubleList("rotation"), 0, 0, 0),
                    b.getDouble("scale", 0.6),
                    b.getBoolean("hide-arm", false),
                    b.getBoolean("enabled", true),
                    c.getBoolean("map-test", false));
        }

        private static double[] triple(List<Double> l, double x, double y, double z) {
            return l != null && l.size() == 3 ? new double[]{l.get(0), l.get(1), l.get(2)} : new double[]{x, y, z};
        }
    }

    Minimap(KaizerUIPlugin plugin) {
        this.plugin = plugin;
        this.toggleKey = new NamespacedKey(plugin, "minimap");
        this.test = new MapTest(plugin, this);
    }

    static boolean folia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    Settings settings() { return cfg; }

    /** (Re)reads config.yml's minimap section, writes the Bedrock pack and starts or stops the map */
    void reload() {
        cfg = Settings.read(plugin.getConfig().getConfigurationSection("minimap"));
        stop();
        // packs are handed out only while their part is on (from the next join on)
        GeyserPacks.forget("minimap");
        GeyserPacks.forget("maptest");
        if (!cfg.enabled()) return;
        if (folia()) { plugin.getLogger().warning("Minimap is not available on Folia yet."); return; }
        if (!CameraHook.available()) { plugin.getLogger().warning("Minimap needs PacketEvents."); return; }
        try {
            Impl.init(this);
        } catch (Throwable t) {
            plugin.getLogger().warning("Minimap could not hook PacketEvents: " + t);
            return;
        }
        if (cfg.bedrock() && cfg.bPack()) writeBedrockPack();
        if (cfg.bedrock() && cfg.mapTest()) test.writePack();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    void stop() {
        test.stop();
        if (task != null) { task.cancel(); task = null; }
        HandlerList.unregisterAll(this);
        List<UUID> was = new ArrayList<>(active);
        active.clear();
        for (UUID id : was) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) p.updateInventory();   // the client shows the real (empty) off hand again
        }
        views.clear();
        cache.clear();
        queue.clear();
        try { Impl.shutdown(); } catch (Throwable ignored) {}
    }

    /* ───────────── per player ───────────── */

    /** what /kui minimap status shows */
    List<String> status(Player p) {
        List<String> out = new ArrayList<>();
        out.add("&7running: " + (running() ? "&ayes" : "&cno &7(" + (folia() ? "Folia" : !CameraHook.available() ? "PacketEvents missing" : "see console") + ")"));
        String why = running() ? whyNot(p) : "not running";
        out.add("&7you: " + (plugin.isBedrock(p) ? "Bedrock" : "Java") + " &8· &7map for you: " + (why == null ? "&ayes" : "&cno &7- " + why));
        out.add("&7off hand: " + (p.getInventory().getItemInOffHand().getType().isAir() ? "&aempty" : "&e" + p.getInventory().getItemInOffHand().getType().name().toLowerCase(Locale.ROOT) + " &7(the map shows when it is empty)"));
        int[] st = stats.getOrDefault(p.getUniqueId(), new int[3]);
        out.add("&7packets: off hand changed to map &f" + st[0] + "&7, pictures &f" + st[1] + "&7, arrows &f" + st[2]);
        Map<Long, Cols> wc = cache.get(p.getWorld().getUID());
        out.add("&7chunks drawn in this world: &f" + (wc == null ? 0 : wc.size()) + " &8· &7waiting: &f" + queue.size());
        if (plugin.isBedrock(p)) out.add("&7Bedrock pack: &f" + (GeyserPacks.available() ? "handed out by Geyser on this server (rejoin to get changes)" : "Geyser is not on this server: copy bedrock/KaizerUI_minimap.mcpack into Geyser's packs folder"));
        return out;
    }

    boolean isOn(Player p) {
        Byte b = p.getPersistentDataContainer().get(toggleKey, PersistentDataType.BYTE);
        return b == null ? cfg.defaultOn() : b != 0;
    }

    void setOn(Player p, boolean on) {
        p.getPersistentDataContainer().set(toggleKey, PersistentDataType.BYTE, (byte) (on ? 1 : 0));
    }

    private boolean wanted(Player p) { return whyNot(p) == null; }

    /** null when the player should see the map, else why not (for /kui minimap status) */
    String whyNot(Player p) {
        if (!p.isOnline() || p.isDead()) return "dead";
        if (!p.hasPermission("kaizerui.minimap")) return "no permission kaizerui.minimap";
        GameMode gm = p.getGameMode();
        if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR) return "game mode " + gm.name().toLowerCase(Locale.ROOT) + " (survival / adventure only)";   // creative clients can make items
        boolean bedrock = plugin.isBedrock(p);
        if (bedrock ? !cfg.bedrock() : !cfg.java()) return "minimap." + (bedrock ? "bedrock" : "java") + " is false";
        if (plugin.java() != null && plugin.java().isOpen(p)) return "a menu is open";      // a Java menu hides the hands
        World w = p.getWorld();
        if (cfg.skipCeiling() && w.hasCeiling()) return "this world has a roof (skip-ceiling-worlds)";
        if (!cfg.worlds().isEmpty() && !cfg.worlds().contains(w.getName().toLowerCase(Locale.ROOT))) return "world " + w.getName() + " is not in minimap.worlds";
        return isOn(p) ? null : "turned off with /kui minimap off";
    }

    boolean running() { return task != null; }

    /** per player: [off-hand packets changed to the map, map pictures sent, map arrows sent] */
    final Map<UUID, int[]> stats = new ConcurrentHashMap<>();

    void count(UUID id, int what) { stats.computeIfAbsent(id, k -> new int[3])[what]++; }

    private void tick() {
        tick++;
        Set<UUID> online = new HashSet<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            online.add(id);
            boolean want = wanted(p);
            boolean was = active.contains(id);
            if (want != was) {
                if (want) active.add(id); else active.remove(id);
                boolean menuOpen = plugin.java() != null && plugin.java().isOpen(p);
                // menu open: CameraHook already shows empty hands, and the menu brings the real ones back on close
                if (!menuOpen) p.updateInventory();
                if (want) views.put(id, new View());
                else views.remove(id);
            }
            if (!want) continue;
            if (!p.getInventory().getItemInOffHand().getType().isAir()) continue;   // the real item shows
            View v = views.computeIfAbsent(id, k -> new View());
            boolean image = (tick + (id.hashCode() & 7)) % cfg.imageTicks() == 0 || v.sent == null;
            if (image) sendImage(p, v);
            else if (tick % cfg.arrowTicks() == 0) sendDecorations(p, v, false);
        }
        views.keySet().removeIf(id -> !online.contains(id));
        active.removeIf(id -> !online.contains(id));
        test.tick(tick);
        work();
    }

    private void sendImage(Player p, View v) {
        World w = p.getWorld();
        byte[] img = frame(p);
        boolean worldChanged = !w.getUID().equals(v.world);
        boolean full = v.sent == null || worldChanged || tick - v.lastFull > 600 || plugin.isBedrock(p);
        List<Object> deco = decorations(p);
        if (full) {
            if (v.sent != null && !worldChanged && Arrays.equals(img, v.sent) && tick - v.lastFull <= 600) {
                sendDecorations(p, v, false);
                return;
            }
            Impl.sendMap(p, cfg.mapId(), deco, 0, 0, SIZE, SIZE, img);
            count(p.getUniqueId(), 1);
            v.lastFull = tick;
        } else {
            int minX = SIZE, minY = SIZE, maxX = -1, maxY = -1;
            for (int y = 0; y < SIZE; y++) {
                int row = y * SIZE;
                for (int x = 0; x < SIZE; x++) {
                    if (img[row + x] != v.sent[row + x]) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }
            if (maxX < 0) {
                sendDecorations(p, v, false);
                return;
            }
            int cw = maxX - minX + 1, ch = maxY - minY + 1;
            byte[] patch = new byte[cw * ch];
            for (int y = 0; y < ch; y++) System.arraycopy(img, (minY + y) * SIZE + minX, patch, y * cw, cw);
            Impl.sendMap(p, cfg.mapId(), deco, minX, minY, cw, ch, patch);
            count(p.getUniqueId(), 1);
        }
        v.sent = img;
        v.world = w.getUID();
        v.lastDecoHash = decoHash(p);
        v.lastDeco = tick;
    }

    private void sendDecorations(Player p, View v, boolean force) {
        int h = decoHash(p);
        if (!force && h == v.lastDecoHash && tick - v.lastDeco < 40) return;
        Impl.sendMap(p, cfg.mapId(), decorations(p), 0, 0, 0, 0, null);
        count(p.getUniqueId(), 2);
        v.lastDecoHash = h;
        v.lastDeco = tick;
    }

    private static byte rotation(float yaw) {
        double d = yaw < 0 ? yaw - 8.0 : yaw + 8.0;
        return (byte) (((int) (d * 16.0 / 360.0)) & 15);
    }

    private int decoHash(Player p) {
        int h = rotation(p.getLocation().getYaw());
        if (cfg.showPlayers()) {
            for (Player o : p.getWorld().getPlayers()) {
                if (o == p || !p.canSee(o)) continue;
                int[] xy = mapPos(p, o.getLocation().getX(), o.getLocation().getZ());
                if (xy == null) continue;
                h = h * 31 + xy[0] * 257 + xy[1] * 7 + rotation(o.getLocation().getYaw());
            }
        }
        return h;
    }

    /** decoration position (-128..127, two steps per map pixel) of a world point, or null when off the map */
    private int[] mapPos(Player p, double wx, double wz) {
        int cx = p.getLocation().getBlockX(), cz = p.getLocation().getBlockZ();
        double dx = (wx - (cx + 0.5)) / cfg.zoom() * 2.0, dz = (wz - (cz + 0.5)) / cfg.zoom() * 2.0;
        if (dx < -127 || dx > 127 || dz < -127 || dz > 127) return null;
        return new int[]{(int) Math.round(dx), (int) Math.round(dz)};
    }

    private List<Object> decorations(Player p) {
        List<Object> out = new ArrayList<>();
        if (cfg.showPlayers()) {
            for (Player o : p.getWorld().getPlayers()) {
                if (o == p || !p.canSee(o)) continue;
                int[] xy = mapPos(p, o.getLocation().getX(), o.getLocation().getZ());
                if (xy == null) continue;
                out.add(Impl.deco(false, xy[0], xy[1], rotation(o.getLocation().getYaw())));
            }
        }
        out.add(Impl.deco(true, 0, 0, rotation(p.getLocation().getYaw())));   // the player, last = drawn on top
        return out;
    }

    /* ───────────── drawing ───────────── */

    byte[] frameFor(Player p) { return frame(p); }

    /** 128x128 map colours (palette index = base * 4 + shade), the player in the middle, north up */
    private byte[] frame(Player p) {
        World w = p.getWorld();
        Map<Long, Cols> wc = cache.computeIfAbsent(w.getUID(), k -> new HashMap<>());
        int zoom = cfg.zoom();
        int cx = p.getLocation().getBlockX(), cz = p.getLocation().getBlockZ();
        int x0 = cx - (SIZE / 2) * zoom, z0 = cz - (SIZE / 2) * zoom;
        long now = System.currentTimeMillis();
        byte[] img = new byte[SIZE * SIZE];
        for (int px = 0; px < SIZE; px++) {
            int bx = x0 + px * zoom;
            double prevH = Double.NaN;
            long lastKey = Long.MIN_VALUE;
            Cols c = null;
            for (int py = -1; py < SIZE; py++) {
                int bz = z0 + py * zoom;
                long key = Chunk.getChunkKey(bx >> 4, bz >> 4);
                if (key != lastKey) {
                    lastKey = key;
                    c = wc.get(key);
                    if (c == null || now - c.time > cfg.refreshMs()) queue.add(new Pending(w.getUID(), key));
                }
                if (c == null) { prevH = Double.NaN; continue; }
                int i = ((bz & 15) << 4) | (bx & 15);
                int base = c.base[i] & 0xFF;
                double h = c.height[i];
                if (py >= 0 && base != 0) {
                    int shade;
                    if (base == waterBase) {
                        int d = c.depth[i];
                        double v = d * 0.1 + ((px + py) & 1) * 0.2;
                        shade = v < 0.5 ? 2 : v > 0.9 ? 0 : 1;
                    } else if (Double.isNaN(prevH)) {
                        shade = 1;
                    } else {
                        double v = (h - prevH) * 4.0 / (zoom + 4) + (((px + py) & 1) - 0.5) * 0.4;
                        shade = v > 0.6 ? 2 : v < -0.6 ? 0 : 1;
                    }
                    img[py * SIZE + px] = (byte) (base * 4 + shade);
                }
                prevH = h;
            }
        }
        return img;
    }

    /** computes a few chunks a tick (chunks-per-tick), in the order the maps asked for them */
    private void work() {
        int budget = cfg.chunksPerTick();
        Iterator<Pending> it = queue.iterator();
        while (budget > 0 && it.hasNext()) {
            Pending pd = it.next();
            it.remove();
            World w = Bukkit.getWorld(pd.world());
            if (w == null) continue;
            int chx = (int) pd.chunk(), chz = (int) (pd.chunk() >> 32);
            if (!w.isChunkLoaded(chx, chz)) continue;   // never load chunks for the map
            Cols c = compute(w, w.getChunkAt(chx, chz));
            cache.computeIfAbsent(pd.world(), k -> new HashMap<>()).put(pd.chunk(), c);
            budget--;
        }
        if (queue.size() > 4096) queue.clear();   // players moved on; what is still needed is asked again
    }

    private Cols compute(World w, Chunk chunk) {
        if (waterBase < 0) waterBase = baseOf(Material.WATER.createBlockData());
        ChunkSnapshot s = chunk.getChunkSnapshot(true, false, false);
        int minY = w.getMinHeight(), maxY = w.getMaxHeight() - 1;
        Cols c = new Cols();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int i = (z << 4) | x;
                int y = Math.min(maxY, s.getHighestBlockYAt(x, z));
                int base = 0;
                for (; y >= minY; y--) {
                    base = baseOf(s.getBlockData(x, y, z));
                    if (base != 0) break;
                }
                if (base == 0) continue;
                c.base[i] = (byte) base;
                c.height[i] = (short) y;
                if (base == waterBase) {
                    int d = 0;
                    for (int yy = y - 1; yy >= minY && d < 12; yy--, d++) {
                        if (baseOf(s.getBlockData(x, yy, z)) != waterBase) break;
                    }
                    c.depth[i] = (byte) d;
                }
            }
        }
        c.time = System.currentTimeMillis();
        return c;
    }

    @SuppressWarnings("deprecation")
    private int baseOf(BlockData data) {
        int rgb = data.getMapColor().asRGB();
        if (rgb == 0) return 0;   // MapColor.NONE: air, glass, plants the map looks through
        return baseOfRgb.computeIfAbsent(rgb, k -> {
            int idx = org.bukkit.map.MapPalette.matchColor((k >> 16) & 0xFF, (k >> 8) & 0xFF, k & 0xFF) & 0xFF;
            return idx >> 2;
        });
    }

    /* ───────────── cache upkeep ───────────── */

    private void stale(org.bukkit.block.Block b) {
        Map<Long, Cols> wc = cache.get(b.getWorld().getUID());
        if (wc == null) return;
        Cols c = wc.get(Chunk.getChunkKey(b.getX() >> 4, b.getZ() >> 4));
        if (c != null) c.time = 0;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) { stale(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) { stale(e.getBlock()); }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        Map<Long, Cols> wc = cache.get(e.getWorld().getUID());
        if (wc != null) wc.remove(e.getChunk().getChunkKey());
    }

    @EventHandler
    public void onWorldUnload(WorldUnloadEvent e) { cache.remove(e.getWorld().getUID()); }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        stats.remove(e.getPlayer().getUniqueId());
        active.remove(e.getPlayer().getUniqueId());
        views.remove(e.getPlayer().getUniqueId());
    }

    /* ───────────── the map item ───────────── */

    ItemStack mapItem() {
        ItemStack it = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) it.getItemMeta();
        meta.setMapId(cfg.mapId());
        if (cfg.itemName() != null && !cfg.itemName().isBlank()) meta.itemName(Texts.component(cfg.itemName()));
        it.setItemMeta(meta);
        return it;
    }

    /* ───────────── Bedrock pack ───────────── */

    private static final String PACK_UUID = "7c1f3f0e-5a2b-4d6e-9b8a-4e2f6a1d9c31";
    private static final String MODULE_UUID = "b3e9d2a4-1f6c-4a7b-8e5d-2c9f0a6b7e14";

    /** plugins/KaizerUI/bedrock/KaizerUI_minimap.mcpack, handed to Bedrock players by Geyser at join */
    private void writeBedrockPack() {
        double[] p = cfg.bPos(), r = cfg.bRot();
        double s = cfg.bScale();
        String anim = "{\n"
                + "  \"format_version\": \"1.8.0\",\n"
                + "  \"animations\": {\n"
                + "    \"animation.player.first_person.map_hold_off_hand\": {\n"
                + "      \"loop\": true,\n"
                + "      \"bones\": {\n"
                + "        \"leftarm\": {\n"
                + "          \"position\": [ \"-14.50 + variable.is_horizontal_splitscreen * 2.0 + variable.is_vertical_splitscreen * 8.7 + (" + num(p[0]) + ")\", "
                + "\"-8.250 + variable.short_arm_offset_left + (" + num(p[1]) + ")\", "
                + "\"11.50 + variable.is_horizontal_splitscreen * 0.5 + (" + num(p[2]) + ")\" ],\n"
                + "          \"rotation\": [ " + num(195.0 + r[0]) + ", " + num(182.5 + r[1]) + ", " + num(2.5 + r[2]) + " ],\n"
                + "          \"scale\": [ " + num(s) + ", " + num(s) + ", " + num(s) + " ]\n"
                + "        }\n"
                + "      }\n"
                + "    }\n"
                + "  }\n"
                + "}\n";
        // vanilla controller.render.player.first_person (Bedrock 1.26.60) without the arm for an off-hand map
        String render = "{\n"
                + "  \"format_version\": \"1.8.0\",\n"
                + "  \"render_controllers\": {\n"
                + "    \"controller.render.player.first_person\": {\n"
                + "      \"geometry\": \"Geometry.default\",\n"
                + "      \"materials\": [ { \"*\": \"Material.default\" } ],\n"
                + "      \"textures\": [ \"Texture.default\" ],\n"
                + "      \"part_visibility\": [\n"
                + "        { \"*\": false },\n"
                + "        { \"rightArm\": \"query.get_equipped_item_name(0, 1) == '' || query.get_equipped_item_name(0, 1) == 'filled_map'\" },\n"
                + "        { \"rightSleeve\": \"query.get_equipped_item_name(0, 1) == '' || query.get_equipped_item_name(0, 1) == 'filled_map'\" },\n"
                + "        { \"leftArm\": \"(query.get_equipped_item_name(0, 1) == 'filled_map' && query.get_equipped_item_name('off_hand') != 'shield') || (!query.item_is_charged && (variable.item_use_normalized > 0 && variable.item_use_normalized < 1.0))\" },\n"
                + "        { \"leftSleeve\": \"(query.get_equipped_item_name(0, 1) == 'filled_map' && query.get_equipped_item_name('off_hand') != 'shield') || (!query.item_is_charged && (variable.item_use_normalized > 0 && variable.item_use_normalized < 1.0))\" }\n"
                + "      ]\n"
                + "    }\n"
                + "  }\n"
                + "}\n";
        CRC32 crc = new CRC32();
        crc.update(anim.getBytes(StandardCharsets.UTF_8));
        if (cfg.bHideArm()) crc.update(render.getBytes(StandardCharsets.UTF_8));
        // a new version whenever the pack changes, so clients reload it; every part stays small (under 1000),
        // as large numbers in a pack version stopped Bedrock from joining
        String ver = "1, " + (crc.getValue() / 1000 % 1000) + ", " + (crc.getValue() % 1000);
        String manifest = "{\n"
                + "  \"format_version\": 2,\n"
                + "  \"header\": {\n"
                + "    \"name\": \"KaizerUI Minimap\",\n"
                + "    \"description\": \"Shows the off-hand map as a minimap in a corner of the screen.\",\n"
                + "    \"uuid\": \"" + PACK_UUID + "\",\n"
                + "    \"version\": [" + ver + "],\n"
                + "    \"min_engine_version\": [1, 21, 0]\n"
                + "  },\n"
                + "  \"modules\": [ { \"type\": \"resources\", \"uuid\": \"" + MODULE_UUID + "\", \"version\": [" + ver + "] } ]\n"
                + "}\n";
        File out = new File(new File(plugin.getDataFolder(), "bedrock"), "KaizerUI_minimap.mcpack");
        try {
            Map<String, byte[]> files = new java.util.LinkedHashMap<>();
            files.put("manifest.json", manifest.getBytes(StandardCharsets.UTF_8));
            files.put("animations/kaizerui_minimap.animation.json", anim.getBytes(StandardCharsets.UTF_8));
            if (cfg.bHideArm()) files.put("render_controllers/kaizerui_minimap.render_controllers.json", render.getBytes(StandardCharsets.UTF_8));
            GeyserPacks.writeZip(out.toPath(), files);
        } catch (IOException e) {
            plugin.getLogger().warning("Minimap: could not write " + out + ": " + e);
            return;
        }
        if (!GeyserPacks.use(plugin, "minimap", out.toPath())) {
            plugin.getLogger().info("Minimap: copy plugins/KaizerUI/bedrock/KaizerUI_minimap.mcpack into Geyser's packs folder"
                    + " (Geyser is not on this server) so Bedrock players see the map in a corner.");
        }
    }

    private static String num(double d) {
        if (d == Math.rint(d)) return String.valueOf((long) d) + ".0";
        return String.valueOf(d);
    }

    /* ───────────── PacketEvents ───────────── */

    private static final class Impl {
        private static com.github.retrooper.packetevents.event.PacketListenerCommon listener;
        private static volatile Minimap owner;
        private static volatile com.github.retrooper.packetevents.protocol.item.ItemStack item;

        static void init(Minimap m) {
            owner = m;
            item = io.github.retrooper.packetevents.util.SpigotConversionUtil.fromBukkitItemStack(m.mapItem());
            if (listener != null) return;
            listener = com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().registerListener(
                    new com.github.retrooper.packetevents.event.PacketListenerAbstract(
                            com.github.retrooper.packetevents.event.PacketListenerPriority.HIGH) {
                        @Override
                        public void onPacketSend(com.github.retrooper.packetevents.event.PacketSendEvent e) {
                            Minimap mm = owner;
                            if (mm == null || e.getUser() == null || e.getUser().getUUID() == null) return;
                            if (!mm.active.contains(e.getUser().getUUID())) return;
                            var type = e.getPacketType();
                            if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_SLOT) {
                                var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot(e);
                                if (w.getWindowId() == 0 && w.getSlot() == 45 && w.getItem().isEmpty()) {
                                    w.setItem(item);
                                    e.markForReEncode(true);
                                    mm.count(e.getUser().getUUID(), 0);
                                }
                            } else if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.WINDOW_ITEMS) {
                                var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems(e);
                                var items = w.getItems();
                                if (w.getWindowId() == 0 && items != null && items.size() > 45 && items.get(45).isEmpty()) {
                                    List<com.github.retrooper.packetevents.protocol.item.ItemStack> copy = new ArrayList<>(items);
                                    copy.set(45, item);
                                    w.setItems(copy);
                                    e.markForReEncode(true);
                                    mm.count(e.getUser().getUUID(), 0);
                                }
                            } else if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_PLAYER_INVENTORY) {
                                var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory(e);
                                if (w.getSlot() == 40 && w.getStack().isEmpty()) {   // player inventory index of the off hand
                                    w.setStack(item);
                                    e.markForReEncode(true);
                                    mm.count(e.getUser().getUUID(), 0);
                                }
                            }
                        }

                        @Override
                        public void onPacketReceive(com.github.retrooper.packetevents.event.PacketReceiveEvent e) {
                            // a creative client can send any item back as real: never let the map become one
                            if (e.getPacketType() != com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Client.CREATIVE_INVENTORY_ACTION) return;
                            Minimap mm = owner;
                            if (mm == null) return;
                            var w = new com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCreativeInventoryAction(e);
                            var st = w.getItemStack();
                            if (st != null && !st.isEmpty()
                                    && st.getType() == com.github.retrooper.packetevents.protocol.item.type.ItemTypes.FILLED_MAP
                                    && st.getComponentOr(com.github.retrooper.packetevents.protocol.component.ComponentTypes.MAP_ID, -1) == mm.cfg.mapId()) {
                                e.setCancelled(true);
                            }
                        }
                    });
        }

        static void shutdown() {
            owner = null;
            if (listener != null) {
                com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().unregisterListener(listener);
                listener = null;
            }
        }

        static Object deco(boolean self, int x, int y, byte rot) {
            return new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData.MapDecoration(
                    self ? com.github.retrooper.packetevents.protocol.item.mapdecoration.MapDecorationTypes.PLAYER
                         : com.github.retrooper.packetevents.protocol.item.mapdecoration.MapDecorationTypes.BLUE_MARKER,
                    (byte) x, (byte) y, rot, null);
        }

        @SuppressWarnings("unchecked")
        static void sendMap(Player p, int mapId, List<Object> decorations, int x, int z, int cols, int rows, byte[] data) {
            List<com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData.MapDecoration> d = new ArrayList<>();
            for (Object o : decorations) d.add((com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData.MapDecoration) o);
            var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData(
                    mapId, (byte) 0, true, true, d, cols, rows, x, z, data);
            com.github.retrooper.packetevents.PacketEvents.getAPI().getPlayerManager().sendPacketSilently(p, w);
        }
    }
}
