package kz.kaizercore;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.UUID;

/**
 * Gives the map colour of any block column around the players, the way a vanilla map would. Chunks are read into
 * a colour cache a few per tick and read again after a while or when players break or place blocks; the renderer
 * never loads a chunk. Main thread only (not on Folia: it reads other regions).
 * <p>
 * Layers: {@link #SURFACE} is the view from the sky. In worlds with a roof (the Nether) a cave layer is used
 * instead: band = player Y / 8, and each column is the floor found going down from a little above the player
 * (through the rock they are under, then the air). One cache per world and layer.
 * <p>
 * Explored map: what was read once stays known. Chunks are kept in regions of 32 x 32 chunks, saved to
 * plugins/KaizerCore/maps/&lt;world&gt;/&lt;layer&gt;/&lt;rx&gt;_&lt;rz&gt;.bin (every few minutes and on stop), dropped from memory
 * when nobody looked at them for a while and read back when a map needs them again — so the big map shows every
 * place players have been, even where the chunks are not loaded now.
 */
final class MapRenderer implements Listener {

    /** the layer seen from the sky */
    static final int SURFACE = Integer.MIN_VALUE;

    private final KaizerCorePlugin plugin;
    private BukkitTask task;
    private int chunksPerTick = 8;
    private long refreshMs = 30_000L;

    private record Layer(UUID world, int band) {}

    /* chunk colour cache, per world and layer: chunk key -> 16x16 columns */
    private final Map<Layer, Map<Long, Cols>> cache = new HashMap<>();
    private final LinkedHashSet<Pending> queue = new LinkedHashSet<>();
    private final Map<Integer, Integer> baseOfRgb = new HashMap<>();
    private int waterBase = -1;

    /* explored map on disk: regions of 32 x 32 chunks */
    private record Region(Layer layer, int rx, int rz) {}
    private final java.util.Set<Region> loaded = new java.util.HashSet<>();
    private final java.util.Set<Region> dirty = new java.util.HashSet<>();
    private final Map<Region, Long> lastUse = new HashMap<>();
    private long ticks;
    private boolean saveExplored = true;
    private static final long SAVE_EVERY_TICKS = 20L * 60 * 5;
    private static final long FORGET_AFTER_MS = 10L * 60 * 1000;

    private record Pending(Layer layer, long chunk) {}

    /** 256 columns of a chunk: map base colour (0 = nothing) and height / water depth */
    private static final class Cols {
        final byte[] base = new byte[256];
        final short[] height = new short[256];
        final byte[] depth = new byte[256];
        long time;
    }

    MapRenderer(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    static boolean folia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** the cave band for a player's Y in a roofed world */
    static int band(double y) {
        return Math.floorDiv((int) Math.floor(y), 8);
    }

    boolean running() { return task != null; }

    void start(int chunksPerTick, long refreshSeconds) {
        start(chunksPerTick, refreshSeconds, true);
    }

    void start(int chunksPerTick, long refreshSeconds, boolean saveExplored) {
        stop();
        this.saveExplored = saveExplored;
        this.chunksPerTick = Math.max(1, chunksPerTick);
        this.refreshMs = Math.max(1, refreshSeconds) * 1000L;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::work, 1L, 1L);
    }

    void stop() {
        if (task != null) { task.cancel(); task = null; }
        HandlerList.unregisterAll(this);
        saveDirty(false);   // on the calling thread: stop runs on disable too
        cache.clear();
        queue.clear();
        loaded.clear();
        dirty.clear();
        lastUse.clear();
    }

    /** chunks read so far in this world (all layers), and chunks waiting (for /kcore minimap status) */
    int[] counts(World w) {
        int n = 0;
        for (Map.Entry<Layer, Map<Long, Cols>> e : cache.entrySet()) if (e.getKey().world().equals(w.getUID())) n += e.getValue().size();
        return new int[]{n, queue.size()};
    }

    /**
     * Palette index (base * 4 + shade) of the block column (bx, bz) like a vanilla map draws it, 0 while its chunk
     * is not read yet (it is then asked for). Shade compares the height with the block to the north.
     */
    int pixel(World w, int bx, int bz, int band) {
        Layer layer = new Layer(w.getUID(), band);
        Map<Long, Cols> wc = cache.computeIfAbsent(layer, k -> new HashMap<>());
        long now = System.currentTimeMillis();
        Cols c = cols(w, wc, layer, bx, bz, now);
        if (c == null) return 0;
        int i = ((bz & 15) << 4) | (bx & 15);
        int base = c.base[i] & 0xFF;
        if (base == 0) return 0;
        int shade;
        if (base == waterBase) {
            double v = c.depth[i] * 0.1 + ((bx + bz) & 1) * 0.2;
            shade = v < 0.5 ? 2 : v > 0.9 ? 0 : 1;
        } else {
            Cols n = cols(w, wc, layer, bx, bz - 1, now);
            if (n == null) {
                shade = 1;
            } else {
                int j = (((bz - 1) & 15) << 4) | (bx & 15);
                double v = (c.height[i] - n.height[j]) * 4.0 / 5 + (((bx + bz) & 1) - 0.5) * 0.4;
                shade = v > 0.6 ? 2 : v < -0.6 ? 0 : 1;
            }
        }
        return base * 4 + shade;
    }

    private Cols cols(World w, Map<Long, Cols> wc, Layer layer, int bx, int bz, long now) {
        int chx = bx >> 4, chz = bz >> 4;
        long key = Chunk.getChunkKey(chx, chz);
        Region rg = new Region(layer, chx >> 5, chz >> 5);
        lastUse.put(rg, now);
        Cols c = wc.get(key);
        if (c == null && saveExplored && loaded.add(rg)) {
            loadRegion(rg, wc);   // explored before: read back from disk
            c = wc.get(key);
        }
        // read (again) only what is loaded: an explored chunk far away stays as it was saved
        if ((c == null || now - c.time > refreshMs) && (c == null || c.time > 0 || w.isChunkLoaded(chx, chz))) queue.add(new Pending(layer, key));
        return c;
    }

    /* ───────────── explored map on disk ───────────── */

    private java.io.File regionFile(Region rg) {
        World w = Bukkit.getWorld(rg.layer().world());
        String world = (w == null ? rg.layer().world().toString() : w.getName()).replaceAll("[^A-Za-z0-9_.-]", "_");
        String layer = rg.layer().band() == SURFACE ? "surface" : "cave_" + rg.layer().band();
        return new java.io.File(plugin.getDataFolder(), "maps/" + world + "/" + layer + "/" + rg.rx() + "_" + rg.rz() + ".bin");
    }

    private void loadRegion(Region rg, Map<Long, Cols> wc) {
        java.io.File f = regionFile(rg);
        if (!f.isFile()) return;
        try (java.io.DataInputStream in = new java.io.DataInputStream(new java.util.zip.GZIPInputStream(
                new java.io.BufferedInputStream(new java.io.FileInputStream(f))))) {
            if (in.readInt() != 0x4B5A4D31) return;   // "KZM1"
            int n = in.readInt();
            for (int k = 0; k < n; k++) {
                int idx = in.readShort();
                Cols c = new Cols();
                in.readFully(c.base);
                for (int i = 0; i < 256; i++) c.height[i] = in.readShort();
                in.readFully(c.depth);
                c.time = 0;   // known, but read it again when it is loaded
                int chx = (rg.rx() << 5) | (idx & 31), chz = (rg.rz() << 5) | ((idx >> 5) & 31);
                wc.putIfAbsent(Chunk.getChunkKey(chx, chz), c);
            }
        } catch (Exception e) {
            plugin.getLogger().warning("Map: could not read " + f + ": " + e);
        }
    }

    /** writes the regions that changed; async = the file writes go to another thread */
    private void saveDirty(boolean async) {
        if (!saveExplored || dirty.isEmpty()) return;
        Map<java.io.File, byte[]> out = new HashMap<>();
        for (Region rg : dirty) {
            Map<Long, Cols> wc = cache.get(rg.layer());
            if (wc == null) continue;
            try {
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                try (java.io.DataOutputStream o = new java.io.DataOutputStream(new java.util.zip.GZIPOutputStream(bytes))) {
                    java.util.List<Object[]> rows = new java.util.ArrayList<>();
                    for (int lz = 0; lz < 32; lz++) for (int lx = 0; lx < 32; lx++) {
                        Cols c = wc.get(Chunk.getChunkKey((rg.rx() << 5) | lx, (rg.rz() << 5) | lz));
                        if (c != null) rows.add(new Object[]{lz * 32 + lx, c});
                    }
                    o.writeInt(0x4B5A4D31);
                    o.writeInt(rows.size());
                    for (Object[] r : rows) {
                        Cols c = (Cols) r[1];
                        o.writeShort((Integer) r[0]);
                        o.write(c.base);
                        for (int i = 0; i < 256; i++) o.writeShort(c.height[i]);
                        o.write(c.depth);
                    }
                }
                out.put(regionFile(rg), bytes.toByteArray());
            } catch (java.io.IOException e) {
                plugin.getLogger().warning("Map: could not save a region: " + e);
            }
        }
        dirty.clear();
        Runnable write = () -> {
            for (Map.Entry<java.io.File, byte[]> e : out.entrySet()) {
                try {
                    e.getKey().getParentFile().mkdirs();
                    java.nio.file.Files.write(e.getKey().toPath(), e.getValue());
                } catch (java.io.IOException ex) {
                    plugin.getLogger().warning("Map: could not write " + e.getKey() + ": " + ex);
                }
            }
        };
        if (async && plugin.isEnabled()) Bukkit.getAsyncScheduler().runNow(plugin, t -> write.run());
        else write.run();
    }

    /** saves and drops regions nobody looked at for a while (memory stays small) */
    private void forgetOld() {
        long now = System.currentTimeMillis();
        java.util.List<Region> old = new java.util.ArrayList<>();
        for (Map.Entry<Region, Long> e : lastUse.entrySet()) if (now - e.getValue() > FORGET_AFTER_MS) old.add(e.getKey());
        if (old.isEmpty()) return;
        saveDirty(true);
        for (Region rg : old) {
            Map<Long, Cols> wc = cache.get(rg.layer());
            if (wc != null) {
                for (int lz = 0; lz < 32; lz++) for (int lx = 0; lx < 32; lx++) {
                    wc.remove(Chunk.getChunkKey((rg.rx() << 5) | lx, (rg.rz() << 5) | lz));
                }
            }
            lastUse.remove(rg);
            loaded.remove(rg);
        }
    }

    /** Reads the loaded chunks around (cx, cz) that are missing now, at most {@code cap} (a menu map opening) */
    void warm(World w, int cx, int cz, int radius, int cap, int band) {
        Layer layer = new Layer(w.getUID(), band);
        Map<Long, Cols> wc = cache.computeIfAbsent(layer, k -> new HashMap<>());
        int r = Math.max(0, radius >> 4);
        int chx0 = cx >> 4, chz0 = cz >> 4;
        for (int d = 0; d <= r && cap > 0; d++) {   // nearest rings first
            for (int dx = -d; dx <= d && cap > 0; dx++) {
                for (int dz = -d; dz <= d && cap > 0; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != d) continue;
                    int chx = chx0 + dx, chz = chz0 + dz;
                    long key = Chunk.getChunkKey(chx, chz);
                    Cols have = wc.get(key);
                    if ((have != null && have.time > 0) || !w.isChunkLoaded(chx, chz)) continue;
                    wc.put(key, compute(w, w.getChunkAt(chx, chz), band));
                    dirty.add(new Region(layer, chx >> 5, chz >> 5));
                    cap--;
                }
            }
        }
    }

    /** computes a few chunks a tick (chunks-per-tick), in the order the maps asked for them */
    private void work() {
        ticks++;
        if (ticks % SAVE_EVERY_TICKS == 0) saveDirty(true);
        if (ticks % 2400 == 0) forgetOld();
        int budget = chunksPerTick;
        Iterator<Pending> it = queue.iterator();
        while (budget > 0 && it.hasNext()) {
            Pending pd = it.next();
            it.remove();
            World w = Bukkit.getWorld(pd.layer().world());
            if (w == null) continue;
            int chx = (int) pd.chunk(), chz = (int) (pd.chunk() >> 32);
            if (!w.isChunkLoaded(chx, chz)) continue;   // never load chunks for the map
            cache.computeIfAbsent(pd.layer(), k -> new HashMap<>()).put(pd.chunk(), compute(w, w.getChunkAt(chx, chz), pd.layer().band()));
            dirty.add(new Region(pd.layer(), chx >> 5, chz >> 5));
            budget--;
        }
        if (queue.size() > 4096) queue.clear();   // players moved on; what is still needed is asked again
    }

    private Cols compute(World w, Chunk chunk, int band) {
        if (waterBase < 0) waterBase = baseOf(Material.WATER.createBlockData());
        ChunkSnapshot s = chunk.getChunkSnapshot(band == SURFACE, false, false);
        int minY = w.getMinHeight(), maxY = w.getMaxHeight() - 1;
        Cols c = new Cols();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int i = (z << 4) | x;
                int y, base = 0;
                if (band == SURFACE) {
                    y = Math.min(maxY, s.getHighestBlockYAt(x, z));
                    for (; y >= minY; y--) {
                        base = baseOf(s.getBlockData(x, y, z));
                        if (base != 0) break;
                    }
                } else {
                    // cave: from a little above the player down, through the rock above them, then the air,
                    // to the floor
                    y = Math.min(maxY, band * 8 + 12);
                    while (y >= minY && baseOf(s.getBlockData(x, y, z)) != 0) y--;
                    for (; y >= minY; y--) {
                        base = baseOf(s.getBlockData(x, y, z));
                        if (base != 0) break;
                    }
                }
                if (base == 0 || y < minY) continue;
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

    /** RGB of a map palette index, -1 for none */
    @SuppressWarnings("deprecation")
    static int paletteRgb(int idx) {
        if ((idx >> 2) == 0) return -1;
        try {
            java.awt.Color c = org.bukkit.map.MapPalette.getColor((byte) idx);
            return c.getAlpha() < 128 ? -1 : (c.getRGB() & 0xFFFFFF);
        } catch (Throwable t) {
            return -1;
        }
    }

    /* ───────────── cache upkeep ───────────── */

    private void stale(org.bukkit.block.Block b) {
        long key = Chunk.getChunkKey(b.getX() >> 4, b.getZ() >> 4);
        UUID w = b.getWorld().getUID();
        for (Map.Entry<Layer, Map<Long, Cols>> e : cache.entrySet()) {
            if (!e.getKey().world().equals(w)) continue;
            Cols c = e.getValue().get(key);
            if (c != null) c.time = 0;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) { stale(e.getBlock()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) { stale(e.getBlock()); }

    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        if (saveExplored) return;   // explored chunks stay known (saved with their region)
        long key = e.getChunk().getChunkKey();
        UUID w = e.getWorld().getUID();
        for (Map.Entry<Layer, Map<Long, Cols>> en : cache.entrySet()) {
            if (en.getKey().world().equals(w)) en.getValue().remove(key);
        }
    }

    @EventHandler
    public void onWorldUnload(WorldUnloadEvent e) {
        UUID w = e.getWorld().getUID();
        saveDirty(false);
        cache.keySet().removeIf(l -> l.world().equals(w));
        loaded.removeIf(r -> r.layer().world().equals(w));
        lastUse.keySet().removeIf(r -> r.layer().world().equals(w));
    }
}
