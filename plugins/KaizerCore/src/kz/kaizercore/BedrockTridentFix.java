package kz.kaizercore;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.entity.Trident;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.Vector;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Renders custom thrown tridents as their real 3D custom item attachable for Bedrock (Geyser) players.
 *
 * <p>On Java servers with custom item plugins, thrown custom tridents hide the vanilla
 * {@code minecraft:trident} entity and attach a packet-only {@code ITEM_DISPLAY} — which Geyser
 * does not currently render. For Bedrock viewers only, this bridge hides the vanilla blue
 * {@code thrown_trident} and tracks a lightweight packet-only invisible marker {@code ARMOR_STAND}
 * holding the exact custom trident {@link ItemStack} in {@code MAIN_HAND}, rotated along the
 * projectile's live flight and impact trajectory. Geyser maps the held item to the custom Bedrock
 * attachable so Bedrock players see the real 3D custom trident flying, sticking in blocks, and
 * returning via Loyalty — with zero server entities and zero impact on Java players.</p>
 *
 * <p>All PacketEvents imports are isolated inside {@link Impl} so KaizerCore still loads without
 * PacketEvents installed.</p>
 */
final class BedrockTridentFix implements Listener {

    private static final double TRACK_RANGE_SQ = 72.0 * 72.0;
    private static final byte ENTITY_FLAG_INVISIBLE = 0x20;
    // ArmorStand flags (index 15): HAS_ARMS (0x04) | NO_BASE_PLATE (0x08) | MARKER (0x10)
    private static final byte ARMOR_STAND_FLAGS = (byte) (0x04 | 0x08 | 0x10);
    private static final int IDX_FLAGS = 0;
    private static final int IDX_SILENT = 4;
    private static final int IDX_NO_GRAVITY = 5;
    private static final int IDX_ARMOR_STAND_FLAGS = 15;
    private static final int IDX_RIGHT_ARM_ROTATION = 19;

    // Exact Geyser armor_stand bone pivots: rightarm=[-5,22,0], rightitem=[-6,15,1] (in 1/16 blocks)
    private static final double SHOULDER_Y = 22.0 / 16.0;    // 1.375 blocks
    private static final double SHOULDER_RIGHT = 6.0 / 16.0; // 0.375 blocks
    private static final double ARM_LEN = 7.0 / 16.0;        // 0.4375 blocks
    static final double DEFAULT_Y_OFFSET = 2.55;
    static final double DEFAULT_BACK_OFFSET = 0.85;

    private final KaizerCorePlugin plugin;
    private final Map<Integer, CustomTridentProxy> customTridents = new ConcurrentHashMap<>();
    private volatile boolean registered;

    private static final class CustomTridentProxy {
        final int realEntityId;
        final int proxyStandId;
        final UUID proxyUuid;
        final Trident entity;
        final ItemStack itemStack;
        final boolean customDisplay;
        final Set<UUID> viewers = ConcurrentHashMap.newKeySet();
        final Set<UUID> rotPending = ConcurrentHashMap.newKeySet();
        volatile float flightYaw;
        volatile float elevDeg;
        volatile double lastStandX;
        volatile double lastStandY;
        volatile double lastStandZ;
        volatile float lastArmRotX = Float.NaN;
        volatile float lastYaw = Float.NaN;
        volatile boolean wasLanded;
        volatile int landedResyncTicks;
        volatile boolean forceSync;
        volatile ScheduledTask syncTask;

        CustomTridentProxy(Trident entity, ItemStack itemStack, int proxyStandId, boolean customDisplay) {
            this.realEntityId = entity.getEntityId();
            this.proxyStandId = proxyStandId;
            this.proxyUuid = UUID.randomUUID();
            this.entity = entity;
            this.itemStack = itemStack;
            this.customDisplay = customDisplay;
            Location loc = entity.getLocation();
            Vector vel = entity.getVelocity();
            updateAnglesFromVelocity(vel, loc.getYaw(), -loc.getPitch());
        }

        void updateAnglesFromVelocity(Vector vel, float fallbackYaw, float fallbackElev) {
            if (vel != null && vel.lengthSquared() > 0.0025) {
                double vx = vel.getX();
                double vy = vel.getY();
                double vz = vel.getZ();
                double horiz = Math.sqrt(vx * vx + vz * vz);
                if (horiz > 0.005) {
                    this.flightYaw = (float) Math.toDegrees(Math.atan2(-vx, vz));
                }
                this.elevDeg = (float) Math.toDegrees(Math.atan2(vy, horiz));
            } else if (Float.isNaN(lastArmRotX)) {
                this.flightYaw = fallbackYaw;
                this.elevDeg = fallbackElev;
            }
        }
    }

    BedrockTridentFix(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        if (registered || !CameraHook.available()) return;
        try {
            Impl.register(this);
            Bukkit.getPluginManager().registerEvents(this, plugin);
            registered = true;
        } catch (Throwable t) {
            plugin.getLogger().warning("Could not start Bedrock thrown-trident 3D proxy: " + t);
        }
    }

    void stop() {
        if (!registered) return;
        registered = false;
        try {
            Impl.unregister();
        } catch (Throwable ignored) {}
        for (CustomTridentProxy proxy : customTridents.values()) {
            cancelSync(proxy);
            destroyForAllViewers(proxy);
        }
        customTridents.clear();
    }

    boolean active() {
        return registered && plugin.bedrockFixThrownTridents();
    }

    /** Force all active trident proxies to re-sync immediately after live offset changes. */
    void refreshAll() {
        for (CustomTridentProxy proxy : customTridents.values()) {
            proxy.forceSync = true;
        }
    }

    /** Human-readable snapshot of active custom tridents for /kcore trident. */
    List<String> statusLines() {
        List<String> out = new java.util.ArrayList<>();
        for (CustomTridentProxy p : customTridents.values()) {
            Trident t = p.entity;
            if (t == null || !t.isValid() || t.isDead()) continue;
            Location loc = t.getLocation();
            out.add(String.format(java.util.Locale.ROOT,
                    "#%d loc=(%.2f, %.2f, %.2f) stand=(%.2f, %.2f, %.2f) elev=%.1f° inBlock=%s pickup=%s viewers=%d",
                    p.realEntityId, loc.getX(), loc.getY(), loc.getZ(),
                    p.lastStandX, p.lastStandY, p.lastStandZ,
                    p.elevDeg, t.isInBlock(), t.getPickupStatus(), p.viewers.size()));
        }
        return out;
    }

    private static boolean isCustomTridentItem(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return false;
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return false;
        try {
            if (meta.hasItemModel()) return true;
        } catch (Throwable ignored) {}
        try {
            if (meta.hasCustomModelDataComponent()) return true;
        } catch (Throwable ignored) {}
        try {
            if (meta.hasCustomModelData()) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onProjectileLaunch(ProjectileLaunchEvent e) {
        if (!active()) return;
        if (!(e.getEntity() instanceof Trident trident)) return;

        ItemStack stack;
        try {
            stack = trident.getItemStack();
        } catch (Throwable t) {
            return;
        }
        if (!isCustomTridentItem(stack)) {
            // Vanilla trident renders natively as minecraft:thrown_trident on Bedrock.
            return;
        }

        boolean useCustomDisplay = useCustomDisplayEntity();
        int realId = trident.getEntityId();
        int standId = useCustomDisplay ? BedrockDisplayBridge.nextProxyId() : Impl.nextEntityId();
        CustomTridentProxy proxy = new CustomTridentProxy(trident, stack.clone(), standId, useCustomDisplay);
        customTridents.put(realId, proxy);
        if (plugin.bedrockTridentDebug()) {
            Location l = trident.getLocation();
            Vector v = trident.getVelocity();
            plugin.getLogger().info(String.format(java.util.Locale.ROOT,
                    "[TridentFix] launched id=%d pickup=%s loc=(%.2f,%.2f,%.2f) vel=(%.2f,%.2f,%.2f)",
                    realId, trident.getPickupStatus(), l.getX(), l.getY(), l.getZ(), v.getX(), v.getY(), v.getZ()));
        }

        // Spawn immediately on the entity's next tick so velocity & position are initialized,
        // and sync smoothly every tick during flight / Loyalty return.
        Sched.entity(plugin, trident, () -> {
            if (!active() || !trident.isValid() || trident.isDead()) {
                cleanup(realId);
                return;
            }
            tickProxy(proxy);
            proxy.syncTask = Sched.entityRepeat(plugin, trident, 1L, () -> tickProxy(proxy));
        });
    }

    private void tickProxy(CustomTridentProxy proxy) {
        Trident trident = proxy.entity;
        if (!active() || !trident.isValid() || trident.isDead()) {
            cleanup(proxy.realEntityId);
            return;
        }

        Location loc = trident.getLocation();
        Vector vel = trident.getVelocity();
        boolean landed = trident.isInBlock();
        boolean justLanded = landed && !proxy.wasLanded;
        if (!landed) {
            proxy.updateAnglesFromVelocity(vel, loc.getYaw(), -loc.getPitch());
        } else if (justLanded) {
            // Re-send final resting pose for 2 ticks so Bedrock interpolation always settles cleanly.
            proxy.landedResyncTicks = 2;
        }

        float yaw = proxy.flightYaw;
        // In Bedrock thirdperson_main_hand, kz_root already tilts +90° X so at armRotX=0° the trident points
        // straight forward horizontally (elevDeg=0°). Positive armRotX tilts prongs downward (-elevDeg),
        // and negative armRotX tilts prongs upward (+elevDeg).
        float armRotX = -proxy.elevDeg;

        // Pull the grip back along the flight axis and apply vertical offset so prongs sit cleanly
        // at the impact surface and the entire trident shaft & head stay visible above the block.
        double backOffset = plugin.bedrockTridentBackOffset();
        double yOffset = plugin.bedrockTridentYOffset();
        double yawRad = Math.toRadians(yaw);
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);

        double elevRad = Math.toRadians(proxy.elevDeg);
        double cosElev = Math.cos(elevRad);
        double sinElev = Math.sin(elevRad);

        double sx, sy, sz;
        float[] displayRot = null;
        if (proxy.customDisplay) {
            // kaizer:item_display pivots directly at (sx, sy, sz) with zero ArmorStand shoulder offset
            // and applies exact 3D flight yaw/pitch via kaizer:rx/ry/rz (no GeyserOptionalPack needed!).
            double pullBack = backOffset * 0.65;
            double yDelta = yOffset - DEFAULT_Y_OFFSET;
            sx = loc.getX() - fwdX * cosElev * pullBack;
            sy = loc.getY() - sinElev * pullBack + yDelta;
            sz = loc.getZ() - fwdZ * cosElev * pullBack;
            displayRot = new float[3];
            computeTridentDisplayRot(yaw, proxy.elevDeg, displayRot);
        } else {
            double targetX = loc.getX() - fwdX * cosElev * backOffset;
            double targetY = loc.getY() - sinElev * backOffset + yOffset;
            double targetZ = loc.getZ() - fwdZ * cosElev * backOffset;

            double armRad = Math.toRadians(armRotX);
            double handUp = SHOULDER_Y - ARM_LEN * Math.cos(armRad);
            double handFwd = -ARM_LEN * Math.sin(armRad);

            sx = targetX - fwdX * handFwd - rightX * SHOULDER_RIGHT;
            sy = targetY - handUp;
            sz = targetZ - fwdZ * handFwd - rightZ * SHOULDER_RIGHT;
        }

        boolean force = proxy.forceSync;
        if (force) proxy.forceSync = false;
        boolean resync = false;
        if (proxy.landedResyncTicks > 0) {
            proxy.landedResyncTicks--;
            resync = true;
        }

        boolean moved = force || resync || justLanded
                || Math.abs(sx - proxy.lastStandX) > 0.005
                || Math.abs(sy - proxy.lastStandY) > 0.005
                || Math.abs(sz - proxy.lastStandZ) > 0.005;
        boolean rotated = force || justLanded
                || Float.isNaN(proxy.lastArmRotX) || Math.abs(armRotX - proxy.lastArmRotX) > 0.5f
                || Float.isNaN(proxy.lastYaw) || Math.abs(yaw - proxy.lastYaw) > 0.5f;

        proxy.lastStandX = sx;
        proxy.lastStandY = sy;
        proxy.lastStandZ = sz;
        proxy.lastArmRotX = armRotX;
        proxy.lastYaw = yaw;
        proxy.wasLanded = landed;

        if (justLanded && plugin.bedrockTridentDebug()) {
            plugin.getLogger().info(String.format(java.util.Locale.ROOT,
                    "[TridentFix] landed id=%d custom=%s pickup=%s loc=(%.2f,%.2f,%.2f) stand=(%.2f,%.2f,%.2f) elev=%.1f armRotX=%.1f yOff=%.2f back=%.2f",
                    proxy.realEntityId, proxy.customDisplay, trident.getPickupStatus(),
                    loc.getX(), loc.getY(), loc.getZ(), sx, sy, sz,
                    proxy.elevDeg, armRotX, yOffset, backOffset));
        }

        World world = trident.getWorld();
        for (Player viewer : world.getPlayers()) {
            if (!plugin.isBedrock(viewer)) continue;
            UUID vid = viewer.getUniqueId();
            boolean inRange = viewer.getLocation().distanceSquared(loc) <= TRACK_RANGE_SQ;
            if (!inRange) {
                if (proxy.viewers.remove(vid)) {
                    proxy.rotPending.remove(vid);
                    Impl.sendDestroy(viewer, proxy.proxyStandId);
                }
                continue;
            }
            if (proxy.viewers.add(vid)) {
                // Hide the vanilla blue trident entity if it was ever spawned for this Bedrock player,
                // then spawn the invisible 3D custom-trident proxy.
                Impl.sendDestroy(viewer, proxy.realEntityId);
                if (proxy.customDisplay) {
                    // Spawn kaizer:item_display with yaw=0 (exact rotation comes from kaizer:rx/ry/rz)
                    Impl.sendSpawn(viewer, proxy.proxyStandId, proxy.proxyUuid, sx, sy, sz, 0.0f, 0.0f, proxy.itemStack);
                    if (!BedrockDisplayBridge.pushCustomDisplayRotation(vid, proxy.proxyStandId,
                            displayRot[0], displayRot[1], displayRot[2])) {
                        proxy.rotPending.add(vid);
                    }
                } else {
                    Impl.sendSpawn(viewer, proxy.proxyStandId, proxy.proxyUuid, sx, sy, sz, yaw, armRotX, proxy.itemStack);
                }
            } else if (proxy.customDisplay) {
                if (moved) {
                    Impl.sendUpdate(viewer, proxy.proxyStandId, sx, sy, sz, 0.0f, 0.0f, true, false, false);
                }
                if (rotated || resync || proxy.rotPending.contains(vid)) {
                    if (BedrockDisplayBridge.pushCustomDisplayRotation(vid, proxy.proxyStandId,
                            displayRot[0], displayRot[1], displayRot[2])) {
                        proxy.rotPending.remove(vid);
                    } else {
                        proxy.rotPending.add(vid);
                    }
                }
            } else if (moved || rotated) {
                // Keep onGround=false so Bedrock never clamps the floating marker ArmorStand onto a block.
                Impl.sendUpdate(viewer, proxy.proxyStandId, sx, sy, sz, yaw, armRotX, moved, rotated, false);
            }
        }
    }

    private boolean useCustomDisplayEntity() {
        BedrockDisplayBridge db = plugin.displayBridge();
        if (db != null && db.hasKaizerExtension()) return true;
        return ProxyLink.active();
    }

    /**
     * Computes Bedrock {@code kaizer:item_display} Euler angles {@code [rx, ry, rz]} so an upright
     * trident attachable ({@code +Y} prongs) points along Java flight vector {@code (yaw, elevDeg)}.
     */
    static void computeTridentDisplayRot(float yawDeg, float elevDeg, float[] out) {
        // 1) Tilt +Y prongs forward by (90 - elevDeg) around Java +X: (0,1,0) -> (0, sin(elev), cos(elev))
        double hp = Math.toRadians(90.0 - elevDeg) * 0.5;
        float lx = (float) Math.sin(hp);
        float ly = 0.0f;
        float lz = 0.0f;
        float lw = (float) Math.cos(hp);
        // 2) Rotate around Java +Y by -yawDeg so South (+Z) aligns with (-sin(yaw), 0, cos(yaw))
        double hy = Math.toRadians(-yawDeg) * 0.5;
        float ay = (float) Math.sin(hy);
        float aw = (float) Math.cos(hy);
        float nw = aw * lw - ay * ly;
        float nx = aw * lx + ay * lz;
        float ny = aw * ly + ay * lw;
        float nz = aw * lz - ay * lx;
        BedrockDisplayBridge.writeBedrockEulerZYX(nx, ny, nz, nw, out, 0);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(PlayerPickupArrowEvent e) {
        if (e.getArrow() instanceof Trident trident) {
            cleanup(trident.getEntityId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityRemove(EntityRemoveEvent e) {
        if (e.getEntity() instanceof Trident trident) {
            cleanup(trident.getEntityId());
        }
    }

    private void cleanup(int realEntityId) {
        CustomTridentProxy proxy = customTridents.remove(realEntityId);
        if (proxy == null) return;
        if (plugin.bedrockTridentDebug()) {
            plugin.getLogger().info("[TridentFix] cleanup id=" + realEntityId + " viewers=" + proxy.viewers.size());
        }
        cancelSync(proxy);
        destroyForAllViewers(proxy);
    }

    private static void destroyForAllViewers(CustomTridentProxy proxy) {
        if (proxy.viewers.isEmpty()) return;
        for (UUID vid : proxy.viewers) {
            Player viewer = Bukkit.getPlayer(vid);
            if (viewer != null && viewer.isOnline()) {
                Impl.sendDestroy(viewer, proxy.proxyStandId);
            }
        }
        proxy.viewers.clear();
    }

    private static void cancelSync(CustomTridentProxy proxy) {
        ScheduledTask task = proxy.syncTask;
        proxy.syncTask = null;
        if (task != null) {
            try { task.cancel(); } catch (Throwable ignored) {}
        }
    }

    /* ══════════════ Isolated PacketEvents Implementation ══════════════ */

    private static final class Impl {
        private static final AtomicInteger FALLBACK_IDS = new AtomicInteger(1_950_000_000);
        private static PacketListenerCommon listener;

        static int nextEntityId() {
            try {
                return SpigotReflectionUtil.generateEntityId();
            } catch (Throwable ignored) {
                return FALLBACK_IDS.incrementAndGet();
            }
        }

        static void register(BedrockTridentFix owner) {
            unregister();
            listener = new PacketListenerAbstract(PacketListenerPriority.HIGHEST) {
                @Override
                public void onPacketSend(PacketSendEvent event) {
                    if (!owner.active() || owner.customTridents.isEmpty()) return;
                    if (event.getPacketType() != PacketType.Play.Server.SPAWN_ENTITY) return;
                    User user = event.getUser();
                    if (user == null) return;
                    UUID uid = user.getUUID();
                    if (uid == null || !owner.plugin.isBedrock(uid)) return;

                    WrapperPlayServerSpawnEntity w = new WrapperPlayServerSpawnEntity(event);
                    if (w.getEntityType() == EntityTypes.TRIDENT && owner.customTridents.containsKey(w.getEntityId())) {
                        // Suppress vanilla blue thrown_trident for custom tridents on Bedrock so only
                        // the 3D custom attachable ArmorStand proxy is shown (no double trident clipping).
                        event.setCancelled(true);
                    }
                }
            };
            PacketEvents.getAPI().getEventManager().registerListener(listener);
        }

        static void unregister() {
            if (listener != null) {
                try {
                    PacketEvents.getAPI().getEventManager().unregisterListener(listener);
                } catch (Throwable ignored) {}
                listener = null;
            }
        }

        static void sendSpawn(
                Player viewer,
                int standId,
                UUID standUuid,
                double x,
                double y,
                double z,
                float yaw,
                float armRotX,
                ItemStack bukkitStack
        ) {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
            if (user == null) return;
            var peLoc = new com.github.retrooper.packetevents.protocol.world.Location(x, y, z, yaw, 0.0f);
            user.writePacketSilently(new WrapperPlayServerSpawnEntity(
                    standId, standUuid, EntityTypes.ARMOR_STAND, peLoc, yaw, 0, new Vector3d()
            ));
            user.writePacketSilently(new WrapperPlayServerEntityMetadata(standId, List.of(
                    new EntityData<>(IDX_FLAGS, EntityDataTypes.BYTE, ENTITY_FLAG_INVISIBLE),
                    new EntityData<>(IDX_SILENT, EntityDataTypes.BOOLEAN, true),
                    new EntityData<>(IDX_NO_GRAVITY, EntityDataTypes.BOOLEAN, true),
                    new EntityData<>(IDX_ARMOR_STAND_FLAGS, EntityDataTypes.BYTE, ARMOR_STAND_FLAGS),
                    new EntityData<>(IDX_RIGHT_ARM_ROTATION, EntityDataTypes.ROTATION, new Vector3f(armRotX, 0.0f, 0.0f))
            )));
            var peItem = SpigotConversionUtil.fromBukkitItemStack(bukkitStack);
            user.writePacketSilently(new WrapperPlayServerEntityEquipment(
                    standId,
                    List.of(new Equipment(EquipmentSlot.MAIN_HAND, peItem))
            ));
            user.writePacketSilently(new WrapperPlayServerEntityHeadLook(standId, yaw));
            user.flushPackets();
        }

        static void sendUpdate(
                Player viewer,
                int standId,
                double x,
                double y,
                double z,
                float yaw,
                float armRotX,
                boolean moved,
                boolean rotated,
                boolean onGround
        ) {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
            if (user == null) return;
            if (moved) {
                var peLoc = new com.github.retrooper.packetevents.protocol.world.Location(x, y, z, yaw, 0.0f);
                user.writePacketSilently(new WrapperPlayServerEntityTeleport(standId, peLoc, onGround));
                user.writePacketSilently(new WrapperPlayServerEntityHeadLook(standId, yaw));
            }
            if (rotated) {
                user.writePacketSilently(new WrapperPlayServerEntityMetadata(standId, List.of(
                        new EntityData<>(IDX_RIGHT_ARM_ROTATION, EntityDataTypes.ROTATION, new Vector3f(armRotX, 0.0f, 0.0f))
                )));
            }
            user.flushPackets();
        }

        static void sendDestroy(Player viewer, int entityId) {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
            if (user == null) return;
            user.sendPacketSilently(new WrapperPlayServerDestroyEntities(entityId));
        }
    }
}
