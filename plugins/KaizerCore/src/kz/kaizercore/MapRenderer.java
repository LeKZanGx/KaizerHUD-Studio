package kz.kaizercore;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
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
 * Gives the map colour of any block column around the players, the way a vanilla
 * map would. Chunks are read into a colour cache a few per tick and redrawn after a while or when players break
 * or place blocks; the renderer never loads a chunk. Main thread only (not on Folia: it reads other regions).
 */
final class MapRenderer implements Listener {


    private final KaizerCorePlugin plugin;
    private BukkitTask task;
    private int chunksPerTick = 8;
    private long refreshMs = 30_000L;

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

    boolean running() { return task != null; }

    void start(int chunksPerTick, long refreshSeconds) {
        stop();
        this.chunksPerTick = Math.max(1, chunksPerTick);
        this.refreshMs = Math.max(1, refreshSeconds) * 1000L;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::work, 1L, 1L);
    }

    void stop() {
        if (task != null) { task.cancel(); task = null; }
        HandlerList.unregisterAll(this);
        cache.clear();
        queue.clear();
    }

    /** chunks drawn so far in this world, and chunks waiting (for /kcore map status) */
    int[] counts(World w) {
        Map<Long, Cols> wc = cache.get(w.getUID());
        return new int[]{wc == null ? 0 : wc.size(), queue.size()};
    }

    /**
     * Palette index (base * 4 + shade) of the block column (bx, bz) like a vanilla map draws it, 0 while its chunk
     * is not read yet (it is then asked for). Shade compares the height with the block to the north.
     */
    int pixel(World w, int bx, int bz) {
        Map<Long, Cols> wc = cache.computeIfAbsent(w.getUID(), k -> new HashMap<>());
        long now = System.currentTimeMillis();
        Cols c = cols(wc, w, bx, bz, now);
        if (c == null) return 0;
        int i = ((bz & 15) << 4) | (bx & 15);
        int base = c.base[i] & 0xFF;
        if (base == 0) return 0;
        int shade;
        if (base == waterBase) {
            double v = c.depth[i] * 0.1 + ((bx + bz) & 1) * 0.2;
            shade = v < 0.5 ? 2 : v > 0.9 ? 0 : 1;
        } else {
            Cols n = cols(wc, w, bx, bz - 1, now);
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

    private Cols cols(Map<Long, Cols> wc, World w, int bx, int bz, long now) {
        long key = Chunk.getChunkKey(bx >> 4, bz >> 4);
        Cols c = wc.get(key);
        if (c == null || now - c.time > refreshMs) queue.add(new Pending(w.getUID(), key));
        return c;
    }

    /** Reads the loaded chunks around (cx, cz) that are missing now, at most {@code cap} (a menu map opening) */
    void warm(World w, int cx, int cz, int radius, int cap) {
        if (waterBase < 0) waterBase = baseOf(Material.WATER.createBlockData());
        Map<Long, Cols> wc = cache.computeIfAbsent(w.getUID(), k -> new HashMap<>());
        int r = Math.max(0, radius >> 4);
        int chx0 = cx >> 4, chz0 = cz >> 4;
        for (int d = 0; d <= r && cap > 0; d++) {   // nearest rings first
            for (int dx = -d; dx <= d && cap > 0; dx++) {
                for (int dz = -d; dz <= d && cap > 0; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != d) continue;
                    int chx = chx0 + dx, chz = chz0 + dz;
                    long key = Chunk.getChunkKey(chx, chz);
                    if (wc.containsKey(key) || !w.isChunkLoaded(chx, chz)) continue;
                    wc.put(key, compute(w, w.getChunkAt(chx, chz)));
                    cap--;
                }
            }
        }
    }

    /** computes a few chunks a tick (chunks-per-tick), in the order the maps asked for them */
    private void work() {
        int budget = chunksPerTick;
        Iterator<Pending> it = queue.iterator();
        while (budget > 0 && it.hasNext()) {
            Pending pd = it.next();
            it.remove();
            World w = Bukkit.getWorld(pd.world());
            if (w == null) continue;
            int chx = (int) pd.chunk(), chz = (int) (pd.chunk() >> 32);
            if (!w.isChunkLoaded(chx, chz)) continue;   // never load chunks for the map
            cache.computeIfAbsent(pd.world(), k -> new HashMap<>()).put(pd.chunk(), compute(w, w.getChunkAt(chx, chz)));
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
}
