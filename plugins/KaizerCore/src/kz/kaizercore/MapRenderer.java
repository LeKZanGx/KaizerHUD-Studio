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

import java.util.Arrays;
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

    private static final boolean IS_FOLIA = detectFolia();

    private final KaizerCorePlugin plugin;
    private BukkitTask task;
    private int chunksPerTick = 8;
    private long refreshMs = 30_000L;
    private long revision;

    private record Layer(UUID world, int band) {}

    /* chunk colour cache, per world and layer: primitive long chunk key -> 16x16 columns (no Long boxing / hash collision) */
    private final Map<Layer, LongColsMap> cache = new HashMap<>();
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

    private record Pending(Layer layer, long chunk) {
        @Override
        public int hashCode() {
            return LongColsMap.mix(chunk) * 31 + layer.hashCode();
        }
    }

    /** 256 columns of a chunk: map base colour (0 = nothing) and height / water depth */
    private static final class Cols {
        final byte[] base = new byte[256];
        final short[] height = new short[256];
        final byte[] depth = new byte[256];
        long time;
    }

    /**
     * Open-addressing primitive {@code long -> Cols} map with 64-bit Fibonacci mixing.
     * Avoids {@code Long} boxing and fixes severe {@code HashMap} bucket treeification caused by
     * {@code Long.hashCode(Chunk.getChunkKey(x, z)) == x ^ z} around spawn.
     */
    private static final class LongColsMap {
        private long[] keys;
        private Cols[] vals;
        private boolean hasZero;
        private Cols zeroVal;
        private int size;
        private int mask;
        private int threshold;

        LongColsMap(int initialCapacity) {
            int cap = 16;
            while (cap < initialCapacity) cap <<= 1;
            keys = new long[cap];
            vals = new Cols[cap];
            mask = cap - 1;
            threshold = (cap * 2) / 3;
        }

        private static int mix(long k) {
            k ^= k >>> 33;
            k *= 0xff51afd7ed558ccdL;
            k ^= k >>> 33;
            k *= 0xc4ceb9fe1a85ec53L;
            return (int) (k ^ (k >>> 33));
        }

        int size() { return size + (hasZero ? 1 : 0); }

        Cols get(long key) {
            if (key == 0L) return hasZero ? zeroVal : null;
            int idx = mix(key) & mask;
            while (true) {
                long k = keys[idx];
                if (k == key) return vals[idx];
                if (k == 0L) return null;
                idx = (idx + 1) & mask;
            }
        }

        void put(long key, Cols val) {
            if (key == 0L) {
                hasZero = true;
                zeroVal = val;
                return;
            }
            if (size >= threshold) rehash();
            int idx = mix(key) & mask;
            while (true) {
                long k = keys[idx];
                if (k == 0L) {
                    keys[idx] = key;
                    vals[idx] = val;
                    size++;
                    return;
                }
                if (k == key) {
                    vals[idx] = val;
                    return;
                }
                idx = (idx + 1) & mask;
            }
        }

        void putIfAbsent(long key, Cols val) {
            if (get(key) == null) put(key, val);
        }

        void remove(long key) {
            if (key == 0L) {
                hasZero = false;
                zeroVal = null;
                return;
            }
            int idx = mix(key) & mask;
            while (true) {
                long k = keys[idx];
                if (k == 0L) return;
                if (k == key) {
                    keys[idx] = 0L;
                    vals[idx] = null;
                    size--;
                    // shift back entries in the same cluster
                    int next = (idx + 1) & mask;
                    while (keys[next] != 0L) {
                        long rk = keys[next];
                        Cols rv = vals[next];
                        keys[next] = 0L;
                        vals[next] = null;
                        int slot = mix(rk) & mask;
                        while (keys[slot] != 0L) slot = (slot + 1) & mask;
                        keys[slot] = rk;
                        vals[slot] = rv;
                        next = (next + 1) & mask;
                    }
                    return;
                }
                idx = (idx + 1) & mask;
            }
        }

        private void rehash() {
            long[] oldK = keys;
            Cols[] oldV = vals;
            int newCap = oldK.length << 1;
            keys = new long[newCap];
            vals = new Cols[newCap];
            mask = newCap - 1;
            threshold = (newCap * 2) / 3;
            for (int i = 0; i < oldK.length; i++) {
                long k = oldK[i];
                if (k != 0L) {
                    int idx = mix(k) & mask;
                    while (keys[idx] != 0L) idx = (idx + 1) & mask;
                    keys[idx] = k;
                    vals[idx] = oldV[i];
                }
            }
        }
    }

    /**
     * Reusable per-frame pixel sampler bound to one world + layer. Caches the layer table, timestamp, last chunk,
     * north chunk, and last 32x32 region so rendering a full minimap or World Map does zero per-pixel allocations
     * and skips redundant north-chunk lookups on 15 of every 16 rows.
     */
    final class Sampler {
        private final World w;
        private final Layer layer;
        private final LongColsMap wc;
        private final long now;
        private int lastChx = Integer.MIN_VALUE, lastChz = Integer.MIN_VALUE;
        private Cols lastCols;
        private int lastNChx = Integer.MIN_VALUE, lastNChz = Integer.MIN_VALUE;
        private Cols lastNCols;
        private int lastRx = Integer.MIN_VALUE, lastRz = Integer.MIN_VALUE;

        Sampler(World w, Layer layer, LongColsMap wc, long now) {
            this.w = w;
            this.layer = layer;
            this.wc = wc;
            this.now = now;
        }

        private Cols fetchChunk(int chx, int chz) {
            int rx = chx >> 5, rz = chz >> 5;
            long key = Chunk.getChunkKey(chx, chz);
            Cols c = wc.get(key);
            if (rx != lastRx || rz != lastRz) {
                lastRx = rx;
                lastRz = rz;
                Region rg = new Region(layer, rx, rz);
                lastUse.put(rg, now);
                if (c == null && saveExplored && loaded.add(rg)) {
                    loadRegion(rg, wc);
                    c = wc.get(key);
                }
            } else if (c == null && saveExplored) {
                Region rg = new Region(layer, rx, rz);
                if (loaded.add(rg)) {
                    loadRegion(rg, wc);
                    c = wc.get(key);
                }
            }
            if ((c == null || now - c.time > refreshMs) && (c == null || c.time > 0 || w.isChunkLoaded(chx, chz))) {
                queue.add(new Pending(layer, key));
            }
            return c;
        }

        int pixel(int bx, int bz) {
            int chx = bx >> 4, chz = bz >> 4;
            Cols c;
            if (chx == lastChx && chz == lastChz) {
                c = lastCols;
            } else {
                c = fetchChunk(chx, chz);
                lastChx = chx;
                lastChz = chz;
                lastCols = c;
            }
            if (c == null) return 0;
            int lx = bx & 15, lz = bz & 15;
            int i = (lz << 4) | lx;
            int base = c.base[i] & 0xFF;
            if (base == 0) return 0;
            int shade;
            if (base == waterBase) {
                double v = c.depth[i] * 0.1 + ((bx + bz) & 1) * 0.2;
                shade = v < 0.5 ? 2 : v > 0.9 ? 0 : 1;
            } else {
                Cols n;
                if (lz != 0) {
                    n = c;
                } else {
                    int nchz = chz - 1;
                    if (chx == lastNChx && nchz == lastNChz) {
                        n = lastNCols;
                    } else {
                        n = fetchChunk(chx, nchz);
                        lastNChx = chx;
                        lastNChz = nchz;
                        lastNCols = n;
                    }
                }
                if (n == null) {
                    shade = 1;
                } else {
                    int j = (((bz - 1) & 15) << 4) | lx;
                    double v = (c.height[i] - n.height[j]) * 4.0 / 5 + (((bx + bz) & 1) - 0.5) * 0.4;
                    shade = v > 0.6 ? 2 : v < -0.6 ? 0 : 1;
                }
            }
            return (base << 2) + shade;
        }
    }

    MapRenderer(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    private static boolean detectFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    static boolean folia() {
        return IS_FOLIA;
    }

    /** Increments whenever cached chunk colours change (new chunk computed or block modified). */
    long revision() { return revision; }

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
        revision++;
    }

    /** chunks read so far in this world (all layers), and chunks waiting (for /kcore minimap status) */
    int[] counts(World w) {
        int n = 0;
        for (Map.Entry<Layer, LongColsMap> e : cache.entrySet()) if (e.getKey().world().equals(w.getUID())) n += e.getValue().size();
        return new int[]{n, queue.size()};
    }

    /** Fast per-map pixel sampler for bulk map rendering (main thread). */
    Sampler sampler(World w, int band) {
        Layer layer = new Layer(w.getUID(), band);
        LongColsMap wc = cache.computeIfAbsent(layer, k -> new LongColsMap(256));
        return new Sampler(w, layer, wc, System.currentTimeMillis());
    }

    /**
     * Palette index (base * 4 + shade) of the block column (bx, bz) like a vanilla map draws it, 0 while its chunk
     * is not read yet (it is then asked for). Shade compares the height with the block to the north.
     */
    int pixel(World w, int bx, int bz, int band) {
        return sampler(w, band).pixel(bx, bz);
    }

    /* ───────────── explored map on disk ───────────── */

    private java.io.File regionFile(Region rg) {
        World w = Bukkit.getWorld(rg.layer().world());
        String world = (w == null ? rg.layer().world().toString() : w.getName()).replaceAll("[^A-Za-z0-9_.-]", "_");
        String layer = rg.layer().band() == SURFACE ? "surface" : "cave_" + rg.layer().band();
        return new java.io.File(plugin.getDataFolder(), "maps/" + world + "/" + layer + "/" + rg.rx() + "_" + rg.rz() + ".bin");
    }

    private void loadRegion(Region rg, LongColsMap wc) {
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
            revision++;
        } catch (Exception e) {
            plugin.getLogger().warning("Map: could not read " + f + ": " + e);
        }
    }

    /** writes the regions that changed; async = the file writes go to another thread */
    private void saveDirty(boolean async) {
        if (!saveExplored || dirty.isEmpty()) return;
        Map<java.io.File, byte[]> out = new HashMap<>();
        for (Region rg : dirty) {
            LongColsMap wc = cache.get(rg.layer());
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
            LongColsMap wc = cache.get(rg.layer());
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
        if (cap <= 0) return;
        Layer layer = new Layer(w.getUID(), band);
        LongColsMap wc = cache.computeIfAbsent(layer, k -> new LongColsMap(256));
        int r = Math.max(0, radius >> 4);
        int chx0 = cx >> 4, chz0 = cz >> 4;
        boolean changed = false;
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
                    changed = true;
                    cap--;
                }
            }
        }
        if (changed) revision++;
    }

    /** computes a few chunks a tick (chunks-per-tick), in the order the maps asked for them */
    private void work() {
        ticks++;
        if (ticks % SAVE_EVERY_TICKS == 0) saveDirty(true);
        if (ticks % 2400 == 0) forgetOld();
        int budget = chunksPerTick;
        boolean changed = false;
        Iterator<Pending> it = queue.iterator();
        while (budget > 0 && it.hasNext()) {
            Pending pd = it.next();
            it.remove();
            World w = Bukkit.getWorld(pd.layer().world());
            if (w == null) continue;
            int chx = (int) pd.chunk(), chz = (int) (pd.chunk() >> 32);
            if (!w.isChunkLoaded(chx, chz)) continue;   // never load chunks for the map
            cache.computeIfAbsent(pd.layer(), k -> new LongColsMap(256))
                    .put(pd.chunk(), compute(w, w.getChunkAt(chx, chz), pd.layer().band()));
            dirty.add(new Region(pd.layer(), chx >> 5, chz >> 5));
            changed = true;
            budget--;
        }
        if (changed) revision++;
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
        Integer cached = baseOfRgb.get(rgb);
        if (cached != null) return cached;
        int idx = org.bukkit.map.MapPalette.matchColor((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF) & 0xFF;
        int base = idx >> 2;
        baseOfRgb.put(rgb, base);
        return base;
    }

    /** RGB of a map palette index, -1 for none (cached per palette index 0..255). */
    private static final int[] PALETTE_RGB = new int[256];
    static { Arrays.fill(PALETTE_RGB, Integer.MIN_VALUE); }

    @SuppressWarnings("deprecation")
    static int paletteRgb(int idx) {
        if ((idx >> 2) == 0) return -1;
        int k = idx & 255;
        int cached = PALETTE_RGB[k];
        if (cached != Integer.MIN_VALUE) return cached;
        int rgb;
        try {
            java.awt.Color c = org.bukkit.map.MapPalette.getColor((byte) k);
            rgb = c.getAlpha() < 128 ? -1 : (c.getRGB() & 0xFFFFFF);
        } catch (Throwable t) {
            rgb = -1;
        }
        PALETTE_RGB[k] = rgb;
        return rgb;
    }

    /* ───────────── cache upkeep ───────────── */

    private void stale(org.bukkit.block.Block b) {
        long key = Chunk.getChunkKey(b.getX() >> 4, b.getZ() >> 4);
        UUID w = b.getWorld().getUID();
        for (Map.Entry<Layer, LongColsMap> e : cache.entrySet()) {
            if (!e.getKey().world().equals(w)) continue;
            Cols c = e.getValue().get(key);
            if (c != null) {
                c.time = 0;
                revision++;
            }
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
        for (Map.Entry<Layer, LongColsMap> en : cache.entrySet()) {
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
