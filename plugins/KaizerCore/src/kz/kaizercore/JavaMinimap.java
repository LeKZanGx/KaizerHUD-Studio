package kz.kaizercore;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Minimap for Java players: a real map in their empty off hand, drawn by the server (128 x 128, the area around
 * them, north up, their arrow turning with them). The map item exists only on the player's client: when the
 * server tells the client the off-hand slot is empty, the packet shows the map instead; the inventory is never
 * touched, and anything the player puts in the off hand shows normally. A creative client can't turn it into a
 * real item. Needs PacketEvents; not on Folia. Bedrock players use the HUD minimap instead ({@link HudMap}).
 * (Port of KaizerUI's off-hand map, now on {@link MapRenderer}.)
 */
final class JavaMinimap {

    static final int SIZE = 128;

    private final KaizerCorePlugin plugin;
    private final HudMap map;
    private BukkitTask task;
    private long tick;
    private int mapId = 2_000_000_000, zoom = 1, imageTicks = 10, arrowTicks = 2;

    /** players whose empty off hand shows the map (read from the netty thread) */
    final Set<UUID> active = ConcurrentHashMap.newKeySet();
    private final Map<UUID, View> views = new HashMap<>();

    private static final class View {
        byte[] sent;
        UUID world;
        long lastFull;
        int lastDeco = Integer.MIN_VALUE;
        long lastDecoAt;
    }

    JavaMinimap(KaizerCorePlugin plugin, HudMap map) {
        this.plugin = plugin;
        this.map = map;
    }

    boolean running() { return task != null; }

    /** (re)starts with config.yml's minimap.java settings */
    void reload() {
        stop();
        var c = plugin.getConfig();
        if (!c.getBoolean("minimap.enabled", false) || !c.getBoolean("minimap.java.enabled", true)) return;
        if (MapRenderer.folia() || !CameraHook.available()) {
            plugin.getLogger().info("Java minimap: needs PacketEvents and is not on Folia, so it is off.");
            return;
        }
        int z = c.getInt("minimap.java.zoom", 1);
        zoom = z >= 4 ? 4 : z >= 2 ? 2 : 1;
        imageTicks = Math.max(2, c.getInt("minimap.java.image-interval-ticks", 10));
        arrowTicks = Math.max(1, c.getInt("minimap.java.arrow-interval-ticks", 2));
        mapId = c.getInt("minimap.java.map-id", 2_000_000_000);
        try {
            Impl.init(this);
        } catch (Throwable t) {
            plugin.getLogger().warning("Java minimap could not hook PacketEvents: " + t);
            return;
        }
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
    }

    void stop() {
        if (task != null) { task.cancel(); task = null; }
        List<UUID> was = new ArrayList<>(active);
        active.clear();
        for (UUID id : was) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) p.updateInventory();   // the client shows the real (empty) off hand again
        }
        views.clear();
        try { Impl.shutdown(); } catch (Throwable ignored) {}
    }

    /** null when this Java player should see the off-hand map, else why not */
    String whyNot(Player p) {
        if (!running()) return "the Java minimap is off (minimap.enabled / minimap.java.enabled, PacketEvents)";
        if (plugin.isBedrock(p)) return "Bedrock players get the HUD minimap";
        if (JavaHudMap.drawing(p)) return "BetterHud draws the map on the HUD (Java HUD export)";
        if (!p.isOnline() || p.isDead()) return "dead";
        if (!p.hasPermission("kaizerui.minimap")) return "no permission kaizerui.minimap";
        GameMode gm = p.getGameMode();
        if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR) return "game mode " + gm.name().toLowerCase() + " (survival / adventure only)";
        if (plugin.java() != null && plugin.java().isOpen(p)) return "a menu is open";
        String hud = map.whyNotWorld(p.getWorld());
        if (hud != null) return hud;
        return map.isOn(p) ? null : "turned off with /kcore minimap off";
    }

    private void tick() {
        tick++;
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            boolean was = active.contains(id);
            // Only re-probe inactive players every 5 ticks (staggered) to avoid per-tick permission/Floodgate lookups
            if (!was && ((tick + (id.hashCode() & 3)) % 5 != 0)) continue;
            boolean want = whyNot(p) == null;
            if (want != was) {
                if (want) active.add(id); else active.remove(id);
                boolean menuOpen = plugin.java() != null && plugin.java().isOpen(p);
                if (!menuOpen) p.updateInventory();
                if (want) views.put(id, new View()); else views.remove(id);
            }
            if (!want) continue;
            if (!p.getInventory().getItemInOffHand().getType().isAir()) continue;   // the real item shows
            View v = views.computeIfAbsent(id, k -> new View());
            boolean image = (tick + (id.hashCode() & 7)) % imageTicks == 0 || v.sent == null;
            if (image) sendImage(p, v);
            else if (tick % arrowTicks == 0) sendArrow(p, v);
        }
        if (tick % 40 == 0 && (!views.isEmpty() || !active.isEmpty())) {
            views.keySet().removeIf(id -> Bukkit.getPlayer(id) == null);
            active.removeIf(id -> Bukkit.getPlayer(id) == null);
        }
    }

    /** 128 x 128 map colours around the player (zoom blocks per pixel), north up */
    private byte[] frame(Player p) {
        World w = p.getWorld();
        int band = map.band(w, p.getLocation().getY());
        int cx = p.getLocation().getBlockX(), cz = p.getLocation().getBlockZ();
        int x0 = cx - (SIZE / 2) * zoom, z0 = cz - (SIZE / 2) * zoom;
        MapRenderer.Sampler sampler = map.renderer().sampler(w, band);
        byte[] img = new byte[SIZE * SIZE];
        for (int py = 0; py < SIZE; py++) {
            int bz = z0 + py * zoom;
            int row = py * SIZE;
            for (int px = 0; px < SIZE; px++) {
                img[row + px] = (byte) sampler.pixel(x0 + px * zoom, bz);
            }
        }
        return img;
    }

    private void sendImage(Player p, View v) {
        World w = p.getWorld();
        byte[] img = frame(p);
        boolean worldChanged = !w.getUID().equals(v.world);
        boolean full = v.sent == null || worldChanged || tick - v.lastFull > 600;
        List<Object> deco = List.of(Impl.deco(0, 0, rotation(p.getLocation().getYaw())));
        if (full) {
            Impl.sendMap(p, mapId, deco, 0, 0, SIZE, SIZE, img);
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
                sendArrow(p, v);
                return;
            }
            int cw = maxX - minX + 1, ch = maxY - minY + 1;
            byte[] patch = new byte[cw * ch];
            for (int y = 0; y < ch; y++) System.arraycopy(img, (minY + y) * SIZE + minX, patch, y * cw, cw);
            Impl.sendMap(p, mapId, deco, minX, minY, cw, ch, patch);
        }
        v.sent = img;
        v.world = w.getUID();
        v.lastDeco = rotation(p.getLocation().getYaw());
        v.lastDecoAt = tick;
    }

    private void sendArrow(Player p, View v) {
        int r = rotation(p.getLocation().getYaw());
        if (r == v.lastDeco && tick - v.lastDecoAt < 40) return;
        Impl.sendMap(p, mapId, List.of(Impl.deco(0, 0, (byte) r)), 0, 0, 0, 0, null);
        v.lastDeco = r;
        v.lastDecoAt = tick;
    }

    private static byte rotation(float yaw) {
        double d = yaw < 0 ? yaw - 8.0 : yaw + 8.0;
        return (byte) (((int) (d * 16.0 / 360.0)) & 15);
    }

    ItemStack mapItem() {
        ItemStack it = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) it.getItemMeta();
        meta.setMapId(mapId);
        meta.itemName(Texts.component(plugin.getConfig().getString("minimap.java.item-name", "Minimap")));
        it.setItemMeta(meta);
        return it;
    }

    /* ───────────── PacketEvents (only this class touches it) ───────────── */

    private static final class Impl {
        private static com.github.retrooper.packetevents.event.PacketListenerCommon listener;
        private static volatile JavaMinimap owner;
        private static volatile com.github.retrooper.packetevents.protocol.item.ItemStack item;

        static void init(JavaMinimap m) {
            owner = m;
            item = io.github.retrooper.packetevents.util.SpigotConversionUtil.fromBukkitItemStack(m.mapItem());
            if (listener != null) return;
            listener = com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().registerListener(
                    new com.github.retrooper.packetevents.event.PacketListenerAbstract(
                            com.github.retrooper.packetevents.event.PacketListenerPriority.HIGH) {
                        @Override
                        public void onPacketSend(com.github.retrooper.packetevents.event.PacketSendEvent e) {
                            JavaMinimap mm = owner;
                            if (mm == null || e.getUser() == null || e.getUser().getUUID() == null) return;
                            if (!mm.active.contains(e.getUser().getUUID())) return;
                            var type = e.getPacketType();
                            if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_SLOT) {
                                var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot(e);
                                if (w.getWindowId() == 0 && w.getSlot() == 45 && w.getItem().isEmpty()) {
                                    w.setItem(item);
                                    e.markForReEncode(true);
                                }
                            } else if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.WINDOW_ITEMS) {
                                var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems(e);
                                var items = w.getItems();
                                if (w.getWindowId() == 0 && items != null && items.size() > 45 && items.get(45).isEmpty()) {
                                    List<com.github.retrooper.packetevents.protocol.item.ItemStack> copy = new ArrayList<>(items);
                                    copy.set(45, item);
                                    w.setItems(copy);
                                    e.markForReEncode(true);
                                }
                            } else if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_PLAYER_INVENTORY) {
                                var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory(e);
                                if (w.getSlot() == 40 && w.getStack().isEmpty()) {   // player inventory index of the off hand
                                    w.setStack(item);
                                    e.markForReEncode(true);
                                }
                            }
                        }

                        @Override
                        public void onPacketReceive(com.github.retrooper.packetevents.event.PacketReceiveEvent e) {
                            // a creative client can send any item back as real: never let the map become one
                            if (e.getPacketType() != com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Client.CREATIVE_INVENTORY_ACTION) return;
                            JavaMinimap mm = owner;
                            if (mm == null) return;
                            var w = new com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCreativeInventoryAction(e);
                            var st = w.getItemStack();
                            if (st != null && !st.isEmpty()
                                    && st.getType() == com.github.retrooper.packetevents.protocol.item.type.ItemTypes.FILLED_MAP
                                    && st.getComponentOr(com.github.retrooper.packetevents.protocol.component.ComponentTypes.MAP_ID, -1) == mm.mapId) {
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

        static Object deco(int x, int y, byte rot) {
            return new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData.MapDecoration(
                    com.github.retrooper.packetevents.protocol.item.mapdecoration.MapDecorationTypes.PLAYER,
                    (byte) x, (byte) y, rot, null);
        }

        static void sendMap(Player p, int mapId, List<Object> decorations, int x, int z, int cols, int rows, byte[] data) {
            List<com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData.MapDecoration> d = new ArrayList<>();
            for (Object o : decorations) d.add((com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData.MapDecoration) o);
            var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMapData(
                    mapId, (byte) 0, true, true, d, cols, rows, x, z, data);
            com.github.retrooper.packetevents.PacketEvents.getAPI().getPlayerManager().sendPacketSilently(p, w);
        }
    }
}
