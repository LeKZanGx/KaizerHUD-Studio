package kz.kaizercore;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Quaternion4f;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityPositionSync;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.connection.GeyserConnection;
import org.geysermc.geyser.api.entity.data.GeyserEntityDataTypes;
import org.geysermc.geyser.api.entity.property.GeyserEntityProperty;
import org.geysermc.geyser.api.entity.property.type.GeyserFloatEntityProperty;
import org.geysermc.geyser.api.entity.type.GeyserEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Universal Plugin-Agnostic Bedrock {@code ITEM_DISPLAY} Furniture &amp; Model Bridge.
 *
 * <p>Works with ANY Java custom-content plugin (ItemsAdder, Nexo, Oraxen, CraftEngine,
 * ModelEngine 4, BetterModel) without per-plugin Geyser extensions:</p>
 * <ul>
 *   <li>Intercepts Java {@code ITEM_DISPLAY} spawns, full 9-DOF transform metadata
 *       (translation, left/right quaternion rotation, 3D scale), displayed item, movement,
 *       and {@code SET_PASSENGERS} (for ModelEngine/BetterModel multi-bone riding).</li>
 *   <li>Spawns a packet-only proxy in ID range {@code [1_860_000_000, 1_900_000_000)}.</li>
 *   <li>When {@code KaizerExtension} is installed on Geyser, Geyser swaps the proxy to
 *       {@code kaizer:item_display} and this bridge pushes all 9 float MoLang properties
 *       ({@code tx/ty/tz}, {@code rx/ry/rz}, {@code sx/sy/sz}) in a single atomic batch.</li>
 *   <li>Without {@code KaizerExtension}, gracefully falls back to an invisible marker armor stand
 *       with {@code GeyserEntityDataTypes.SCALE}.</li>
 *   <li>Auto-yields if CraftEngine Bedrock Extension or GeyserDisplayEntity is already loaded.</li>
 * </ul>
 */
final class BedrockDisplayBridge implements Listener {

    private static final byte ENTITY_FLAG_INVISIBLE = 0x20;
    // HAS_ARMS (0x04) | NO_BASE_PLATE (0x08) | MARKER (0x10) so MAIN_HAND renders on both custom entity and fallback armor stand
    private static final byte ARMOR_STAND_MARKER_FLAGS = (byte) (0x04 | 0x08 | 0x10);
    private static final int IDX_FLAGS = 0;
    private static final int IDX_SILENT = 4;
    private static final int IDX_NO_GRAVITY = 5;
    private static final int IDX_ARMOR_STAND_FLAGS = 15;

    // Java 1.21+ Display / ItemDisplay entity metadata indices:
    private static final int DISPLAY_IDX_TRANSLATION = 11;
    private static final int DISPLAY_IDX_SCALE = 12;
    private static final int DISPLAY_IDX_LEFT_ROT = 13;
    private static final int DISPLAY_IDX_RIGHT_ROT = 14;
    private static final int DISPLAY_IDX_VIEW_RANGE = 17;
    private static final int ITEM_DISPLAY_IDX_ITEM = 23;
    private static final double FALLBACK_HEAD_PIVOT_Y = 1.4375;

    private static final int PROXY_ID_MIN = 1_860_000_000;
    private static final int PROXY_ID_MAX = 1_899_999_999;
    private static final AtomicInteger NEXT_PROXY_ID = new AtomicInteger(PROXY_ID_MIN);

    private final KaizerCorePlugin plugin;
    private volatile boolean started;
    private volatile boolean yieldedToExternalExtension;
    private volatile boolean kaizerExtensionDetected;
    private volatile String detectedExternalExtension;

    // viewerUuid -> (sourceDisplayEntityId -> TrackedDisplay)
    private final Map<UUID, Map<Integer, TrackedDisplay>> trackedByViewer = new ConcurrentHashMap<>();
    // viewerUuid -> (vehicleEntityId -> sourceDisplayEntityIds riding it)
    private final Map<UUID, Map<Integer, List<Integer>>> vehiclePassengersByViewer = new ConcurrentHashMap<>();
    // viewerUuid -> (pivotEntityId -> direct non-display entityIds riding an AREA_EFFECT_CLOUD pivot, e.g. ModelEngine INTERACTION hitbox)
    private final Map<UUID, Map<Integer, List<Integer>>> pivotDirectRidersByViewer = new ConcurrentHashMap<>();
    // viewerUuid -> (pivotEntityId -> PivotState) for AREA_EFFECT_CLOUD / INTERACTION pivots (ModelEngine/BetterModel)
    private final Map<UUID, Map<Integer, PivotState>> pivotsByViewer = new ConcurrentHashMap<>();

    private static final class PivotState {
        volatile double x;
        volatile double y;
        volatile double z;
        final boolean areaEffectCloud;
        volatile boolean hiddenOnBedrock;
        final java.util.concurrent.atomic.AtomicBoolean finalizePending = new java.util.concurrent.atomic.AtomicBoolean();
        // ModelEngine: AREA_EFFECT_CLOUD spawn is at (y - 0.5); ENTITY_POSITION_SYNC / teleport is at (y - 0.375)
        volatile double yOffset = 0.5;

        PivotState(double x, double y, double z, boolean areaEffectCloud) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.areaEffectCloud = areaEffectCloud;
        }

        double mountY() {
            return areaEffectCloud ? (y + yOffset) : y;
        }
    }

    private static final class TrackedDisplay {
        final int proxyId;
        final UUID proxyUuid;
        volatile double baseX;
        volatile double baseY;
        volatile double baseZ;
        volatile float yaw;
        volatile float tx;
        volatile float ty;
        volatile float tz;
        volatile float sx = 1.0f;
        volatile float sy = 1.0f;
        volatile float sz = 1.0f;
        volatile float lqx = 0f, lqy = 0f, lqz = 0f, lqw = 1f;
        volatile float rqx = 0f, rqy = 0f, rqz = 0f, rqw = 1f;
        volatile boolean spawned;
        volatile boolean destroyed;
        volatile boolean visible = true;
        volatile boolean equipped;
        volatile ItemStack lastItem;
        volatile int vehicleId = -1;

        TrackedDisplay(int proxyId, double x, double y, double z, float yaw) {
            this.proxyId = proxyId;
            this.proxyUuid = UUID.randomUUID();
            this.baseX = x;
            this.baseY = y;
            this.baseZ = z;
            this.yaw = yaw;
        }

        /** Effective Java yaw rotation in radians applied to the whole display: rotY(-yaw). */
        private double yawTheta() {
            return Math.toRadians(-yaw);
        }

        /** Translation rotated by rotY(-yaw) so the proxy can always be spawned with yaw = 0. Returns [tx, ty, tz]. */
        float[] effectiveTranslation() {
            if (yaw == 0.0f) return new float[]{tx, ty, tz};
            double th = yawTheta();
            double c = Math.cos(th), s = Math.sin(th);
            return new float[]{
                    (float) (tx * c + tz * s),
                    ty,
                    (float) (-tx * s + tz * c)
            };
        }

        /**
         * Compute all 12 Bedrock properties in exact {@code T * L * S * R} order:
         * {@code [tx, ty, tz, rx, ry, rz, sx, sy, sz, rrx, rry, rrz]} (translation in blocks).
         * Entity yaw is folded in as {@code rotY(-yaw) * T * L * S * R}.
         */
        float[] bedrockProps() {
            float[] t = effectiveTranslation();

            float lx = lqx, ly = lqy, lz = lqz, lw = lqw;
            if (yaw != 0.0f) {
                double h = yawTheta() * 0.5;
                float ay = (float) Math.sin(h);
                float aw = (float) Math.cos(h);
                // qY (0, ay, 0, aw) * qL
                float nw = aw * lw - ay * ly;
                float nx = aw * lx + ay * lz;
                float ny = aw * ly + ay * lw;
                float nz = aw * lz - ay * lx;
                lx = nx; ly = ny; lz = nz; lw = nw;
            }
            // Non-unit quaternion q has matrix |q|^2 * R(q/|q|): fold into uniform scale factor
            float nl2 = lx * lx + ly * ly + lz * lz + lw * lw;
            float nr2 = rqx * rqx + rqy * rqy + rqz * rqz + rqw * rqw;
            float f = (nl2 > 1e-12f ? nl2 : 1f) * (nr2 > 1e-12f ? nr2 : 1f);

            float[] le = toBedrockEulerZYX(lx, ly, lz, lw);
            float[] re = toBedrockEulerZYX(rqx, rqy, rqz, rqw);
            return new float[]{
                    t[0], t[1], t[2],
                    le[0], le[1], le[2],
                    sx * f, sy * f, sz * f,
                    re[0], re[1], re[2]
            };
        }
    }

    /**
     * Java quaternion -> Bedrock bone Euler degrees. Conjugates the normalized quaternion into
     * Bedrock space {@code (+qx, -qy, -qz, +qw)} FIRST, then extracts ZYX Euler with gimbal-lock guard.
     */
    static float[] toBedrockEulerZYX(float qx, float qy, float qz, float qw) {
        double n = Math.sqrt((double) qx * qx + (double) qy * qy + (double) qz * qz + (double) qw * qw);
        if (n < 1e-6) return new float[]{0f, 0f, 0f};
        double x = qx / n, y = -qy / n, z = -qz / n, w = qw / n;
        double sy = Math.max(-1.0, Math.min(1.0, 2.0 * (w * y - z * x)));
        double rx, ry, rz;
        if (Math.abs(sy) >= 0.9999999) {
            rx = 0.0;
            ry = Math.toDegrees(Math.copySign(Math.PI / 2.0, sy));
            rz = Math.toDegrees(2.0 * Math.atan2(z, w));
        } else {
            rx = Math.toDegrees(Math.atan2(2.0 * (w * x + y * z), 1.0 - 2.0 * (x * x + y * y)));
            ry = Math.toDegrees(Math.asin(sy));
            rz = Math.toDegrees(Math.atan2(2.0 * (w * z + x * y), 1.0 - 2.0 * (y * y + z * z)));
        }
        return new float[]{
                clamp((float) rx, -180f, 180f),
                clamp((float) ry, -180f, 180f),
                clamp((float) rz, -180f, 180f)
        };
    }

    BedrockDisplayBridge(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        if (started || !CameraHook.available()) return;
        detectSiblingExtensions();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        try {
            Impl.register(this);
            started = true;
            if (yieldedToExternalExtension) {
                plugin.getLogger().info("BedrockDisplayBridge detected `" + detectedExternalExtension
                        + "` on Geyser — auto-yielding DisplayEntity translation to avoid duplicates.");
            } else if (kaizerExtensionDetected) {
                plugin.getLogger().info("BedrockDisplayBridge linked with KaizerExtension (`kaizer:item_display`, full 9-DOF 3D transforms active).");
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("BedrockDisplayBridge could not start: " + t.getMessage());
        }
    }

    void stop() {
        if (!started) return;
        started = false;
        try {
            Impl.unregister();
        } catch (Throwable ignored) {}
        trackedByViewer.clear();
        vehiclePassengersByViewer.clear();
        pivotDirectRidersByViewer.clear();
        pivotsByViewer.clear();
    }

    boolean active() {
        if (!plugin.bedrockDisplayBridge()) return false;
        if (plugin.bedrockAutoDetectConflicts() && yieldedToExternalExtension) return false;
        return true;
    }

    boolean hasKaizerExtension() {
        return kaizerExtensionDetected;
    }

    boolean isBedrock(UUID uuid) {
        return uuid != null && plugin.isBedrock(uuid);
    }

    private static int nextProxyId() {
        int id = NEXT_PROXY_ID.getAndIncrement();
        if (id >= PROXY_ID_MAX) {
            NEXT_PROXY_ID.set(PROXY_ID_MIN);
            id = PROXY_ID_MIN;
        }
        return id;
    }

    private static float clamp(float v, float min, float max) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return 0f;
        return Math.max(min, Math.min(max, v));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        trackedByViewer.remove(id);
        vehiclePassengersByViewer.remove(id);
        pivotDirectRidersByViewer.remove(id);
        pivotsByViewer.remove(id);
    }

    private void detectSiblingExtensions() {
        yieldedToExternalExtension = false;
        kaizerExtensionDetected = false;
        detectedExternalExtension = null;
        try {
            Class<?> apiClass = Class.forName("org.geysermc.geyser.api.GeyserApi");
            Object api = apiClass.getMethod("api").invoke(null);
            if (api == null) return;
            Object extMgr = apiClass.getMethod("extensionManager").invoke(api);
            if (extMgr == null) return;
            Object extsObj = extMgr.getClass().getMethod("extensions").invoke(extMgr);
            if (!(extsObj instanceof Iterable<?> exts)) return;
            for (Object ext : exts) {
                Object desc = ext.getClass().getMethod("description").invoke(ext);
                String name = String.valueOf(desc.getClass().getMethod("name").invoke(desc));
                String low = name.toLowerCase();
                if (low.contains("kaizerextension")) {
                    kaizerExtensionDetected = true;
                }
                if (low.contains("geyserdisplayentity") || low.contains("craftengine")) {
                    yieldedToExternalExtension = true;
                    detectedExternalExtension = name;
                }
            }
        } catch (Throwable ignored) {
            // Remote proxy Geyser without local GeyserApi
        }
    }

    /** Isolated Geyser 2.12+ property/scale pusher (never loaded if Geyser-Spigot is absent). */
    private static final class GeyserHook {
        private static volatile Map<String, GeyserFloatEntityProperty> cachedProps;

        static boolean pushTransform(KaizerCorePlugin plugin, UUID viewerUuid, TrackedDisplay td) {
            if (td.destroyed) return true;
            try {
                GeyserApi api = GeyserApi.api();
                if (api == null) return false;
                GeyserConnection conn = api.connectionByUuid(viewerUuid);
                if (conn == null) return false;
                GeyserEntity entity = conn.entities().byJavaId(td.proxyId);
                if (entity == null) {
                    return false;
                }

                String defId = entity.definition().identifier().toString();
                if ("kaizer:item_display".equals(defId)) {
                    Map<String, GeyserFloatEntityProperty> props = resolveProps(entity);
                    if (props != null && !props.isEmpty()) {
                        // Exact T * L * S * R: left (rx/ry/rz) and right (rrx/rry/rrz) rotations kept separate
                        float[] p = td.bedrockProps();
                        float tx = clamp(p[0], -16f, 16f);
                        float ty = clamp(p[1], -16f, 16f);
                        float tz = clamp(p[2], -16f, 16f);
                        float sx = clamp(p[6], 0f, 64f);
                        float sy = clamp(p[7], 0f, 64f);
                        float sz = clamp(p[8], 0f, 64f);
                        entity.updatePropertiesBatched(u -> {
                            put(u, props, "kaizer:tx", tx);
                            put(u, props, "kaizer:ty", ty);
                            put(u, props, "kaizer:tz", tz);
                            put(u, props, "kaizer:rx", p[3]);
                            put(u, props, "kaizer:ry", p[4]);
                            put(u, props, "kaizer:rz", p[5]);
                            put(u, props, "kaizer:sx", sx);
                            put(u, props, "kaizer:sy", sy);
                            put(u, props, "kaizer:sz", sz);
                            put(u, props, "kaizer:rrx", p[9]);
                            put(u, props, "kaizer:rry", p[10]);
                            put(u, props, "kaizer:rrz", p[11]);
                        }, false);
                        return true;
                    }
                }
                // Fallback without KaizerExtension: apply uniform average scale on armor_stand
                float[] fp = td.bedrockProps();
                float avgScale = clamp((fp[6] + fp[7] + fp[8]) / 3.0f, 0.05f, 8.0f);
                entity.override(GeyserEntityDataTypes.SCALE, avgScale);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        static void scheduleTransformRetry(KaizerCorePlugin plugin, UUID viewerUuid, TrackedDisplay td, int attempt) {
            long[] delays = {2L, 5L, 12L, 25L};
            if (attempt >= delays.length || td.destroyed) return;
            Bukkit.getGlobalRegionScheduler().runDelayed(plugin, t -> {
                if (td.destroyed) return;
                if (!pushTransform(plugin, viewerUuid, td)) {
                    scheduleTransformRetry(plugin, viewerUuid, td, attempt + 1);
                }
            }, delays[attempt]);
        }

        private static void put(
                org.geysermc.geyser.api.entity.property.BatchPropertyUpdater u,
                Map<String, GeyserFloatEntityProperty> props,
                String key,
                float val
        ) {
            GeyserFloatEntityProperty p = props.get(key);
            if (p != null) u.update(p, val);
        }

        private static Map<String, GeyserFloatEntityProperty> resolveProps(GeyserEntity entity) {
            Map<String, GeyserFloatEntityProperty> map = cachedProps;
            if (map != null) return map;
            Map<String, GeyserFloatEntityProperty> built = new HashMap<>();
            for (GeyserEntityProperty<?> prop : entity.definition().properties()) {
                if (prop instanceof GeyserFloatEntityProperty fp) {
                    built.put(prop.identifier().toString(), fp);
                }
            }
            if (!built.isEmpty()) {
                cachedProps = built;
            }
            return built;
        }
    }

    private static final class Impl {
        private static PacketListenerCommon listener;

        static void register(BedrockDisplayBridge bridge) {
            unregister();
            listener = new PacketListenerAbstract(PacketListenerPriority.MONITOR) {
                @Override
                public void onPacketSend(PacketSendEvent event) {
                    if (!bridge.active()) return;
                    User user = event.getUser();
                    if (user == null) return;
                    UUID uuid = user.getUUID();
                    if (!bridge.isBedrock(uuid)) return;

                    var type = event.getPacketType();
                    if (type == PacketType.Play.Server.SPAWN_ENTITY) {
                        handleSpawn(bridge, uuid, event);
                    } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
                        handleMetadata(bridge, user, uuid, event);
                    } else if (type == PacketType.Play.Server.ENTITY_POSITION_SYNC) {
                        handlePositionSync(bridge, user, uuid, event);
                    } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
                        handleTeleport(bridge, user, uuid, event);
                    } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE) {
                        handleRelMove(bridge, user, uuid, event);
                    } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
                        handleRelMoveRot(bridge, user, uuid, event);
                    } else if (type == PacketType.Play.Server.SET_PASSENGERS) {
                        handleSetPassengers(bridge, user, uuid, event);
                    } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
                        handleDestroy(bridge, user, uuid, event);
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

        private static void handleSpawn(BedrockDisplayBridge bridge, UUID uuid, PacketSendEvent event) {
            WrapperPlayServerSpawnEntity pkt = new WrapperPlayServerSpawnEntity(event);
            var et = pkt.getEntityType();
            int id = pkt.getEntityId();
            if (id >= 1_800_000_000) return;

            var pos = pkt.getPosition();
            if (et == EntityTypes.AREA_EFFECT_CLOUD || et == EntityTypes.INTERACTION) {
                bridge.pivotsByViewer
                        .computeIfAbsent(uuid, k -> new ConcurrentHashMap<>())
                        .put(id, new PivotState(pos.getX(), pos.getY(), pos.getZ(), et == EntityTypes.AREA_EFFECT_CLOUD));
                return;
            }
            if (et != EntityTypes.ITEM_DISPLAY) return;

            TrackedDisplay td = new TrackedDisplay(
                    nextProxyId(),
                    pos.getX(), pos.getY(), pos.getZ(),
                    pkt.getYaw()
            );
            bridge.trackedByViewer
                    .computeIfAbsent(uuid, k -> new ConcurrentHashMap<>())
                    .put(id, td);
        }

        private static void handleMetadata(
                BedrockDisplayBridge bridge,
                User user,
                UUID uuid,
                PacketSendEvent event
        ) {
            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            if (map == null || map.isEmpty()) return;
            WrapperPlayServerEntityMetadata pkt = new WrapperPlayServerEntityMetadata(event);
            TrackedDisplay td = map.get(pkt.getEntityId());
            if (td == null) return;

            boolean itemUpdated = false;
            boolean visibilityUpdated = false;
            boolean transformChanged = false;
            for (EntityData<?> data : pkt.getEntityMetadata()) {
                int idx = data.getIndex();
                Object val = data.getValue();
                if (idx == DISPLAY_IDX_TRANSLATION && val instanceof Vector3f v) {
                    td.tx = v.getX();
                    td.ty = v.getY();
                    td.tz = v.getZ();
                    transformChanged = true;
                } else if (idx == DISPLAY_IDX_SCALE && val instanceof Vector3f v) {
                    td.sx = v.getX();
                    td.sy = v.getY();
                    td.sz = v.getZ();
                    transformChanged = true;
                } else if (idx == DISPLAY_IDX_LEFT_ROT && val instanceof Quaternion4f q) {
                    td.lqx = q.getX();
                    td.lqy = q.getY();
                    td.lqz = q.getZ();
                    td.lqw = q.getW();
                    transformChanged = true;
                } else if (idx == DISPLAY_IDX_RIGHT_ROT && val instanceof Quaternion4f q) {
                    td.rqx = q.getX();
                    td.rqy = q.getY();
                    td.rqz = q.getZ();
                    td.rqw = q.getW();
                    transformChanged = true;
                } else if (idx == DISPLAY_IDX_VIEW_RANGE && val instanceof Float vr) {
                    boolean vis = vr > 0.0f;
                    if (td.visible != vis) {
                        td.visible = vis;
                        visibilityUpdated = true;
                    }
                } else if (idx == ITEM_DISPLAY_IDX_ITEM && val instanceof ItemStack stack) {
                    td.lastItem = stack;
                    itemUpdated = true;
                }
            }

            boolean customEntity = bridge.hasKaizerExtension();
            boolean shouldShow = td.visible && td.lastItem != null && !td.lastItem.isEmpty();

            if (!shouldShow) {
                // Hidden bone (e.g. ModelEngine view_range=0.0f for internal_fire / inactive VFX) or AIR item:
                // Never spawn until visible, and clear MAIN_HAND immediately if already spawned.
                if (td.spawned && td.equipped) {
                    td.equipped = false;
                    user.writePacketSilently(new WrapperPlayServerEntityEquipment(
                            td.proxyId,
                            List.of(new Equipment(EquipmentSlot.MAIN_HAND, ItemStack.EMPTY))
                    ));
                    user.flushPackets();
                }
                return;
            }

            if (itemUpdated || visibilityUpdated || !td.spawned || !td.equipped) {
                boolean newlySpawned = false;
                if (!td.spawned) {
                    td.spawned = true;
                    newlySpawned = true;
                    float[] et = td.effectiveTranslation();
                    double px = customEntity ? td.baseX : td.baseX + et[0];
                    double py = customEntity ? td.baseY : td.baseY + et[1] - FALLBACK_HEAD_PIVOT_Y;
                    double pz = customEntity ? td.baseZ : td.baseZ + et[2];
                    // ALWAYS spawn with yaw = 0: Geyser ArmorStandEntity.bedrockRotation() = (yaw, yaw, yaw) would corrupt pitch/roll.
                    // Java entity yaw is folded into translation + left rotation instead (see TrackedDisplay.bedrockProps).
                    var peLoc = new com.github.retrooper.packetevents.protocol.world.Location(px, py, pz, 0.0f, 0.0f);
                    user.writePacketSilently(new WrapperPlayServerSpawnEntity(
                            td.proxyId, td.proxyUuid, EntityTypes.ARMOR_STAND, peLoc, 0.0f, 0, new Vector3d()
                    ));
                    // CRITICAL: Do NOT set ENTITY_FLAG_INVISIBLE on custom Bedrock entity `kaizer:item_display`!
                    // Bedrock hides attachables on custom entities when INVISIBLE=true; `kaizer:item_display`
                    // already has 0 cubes and a 1x1 transparent texture (`kaizer_empty.png`).
                    byte flags = customEntity ? (byte) 0 : ENTITY_FLAG_INVISIBLE;
                    user.writePacketSilently(new WrapperPlayServerEntityMetadata(td.proxyId, List.of(
                            new EntityData<>(IDX_FLAGS, EntityDataTypes.BYTE, flags),
                            new EntityData<>(IDX_SILENT, EntityDataTypes.BOOLEAN, true),
                            new EntityData<>(IDX_NO_GRAVITY, EntityDataTypes.BOOLEAN, true),
                            new EntityData<>(IDX_ARMOR_STAND_FLAGS, EntityDataTypes.BYTE, ARMOR_STAND_MARKER_FLAGS)
                    )));
                    user.writePacketSilently(new WrapperPlayServerEntityHeadLook(td.proxyId, 0.0f));
                }
                // Use MAIN_HAND (MobEquipmentPacket) instead of HELMET (MobArmorEquipmentPacket) because
                // non-helmet custom items (bone, leather_horse_armor, paper, nether_brick, sticks)
                // have no `minecraft:wearable` head component and Bedrock silently skips them in HELMET.
                td.equipped = true;
                user.writePacketSilently(new WrapperPlayServerEntityEquipment(
                        td.proxyId,
                        List.of(new Equipment(EquipmentSlot.MAIN_HAND, td.lastItem))
                ));
                if (newlySpawned && td.vehicleId >= 0) {
                    flushVehiclePassengers(bridge, user, uuid, td.vehicleId);
                }
                user.flushPackets();
                if (!GeyserHook.pushTransform(bridge.plugin, uuid, td) && newlySpawned) {
                    GeyserHook.scheduleTransformRetry(bridge.plugin, uuid, td, 0);
                }
            } else if (transformChanged && td.spawned) {
                if (!customEntity && td.vehicleId < 0) {
                    sendMove(user, td, false);
                }
                GeyserHook.pushTransform(bridge.plugin, uuid, td);
            }
        }

        private static void handleSetPassengers(
                BedrockDisplayBridge bridge,
                User user,
                UUID uuid,
                PacketSendEvent event
        ) {
            WrapperPlayServerSetPassengers pkt = new WrapperPlayServerSetPassengers(event);
            int vehicleId = pkt.getEntityId();
            int[] rawPassengers = pkt.getPassengers();

            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            PivotState pivot = pivots != null ? pivots.get(vehicleId) : null;
            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);

            if ((map == null || map.isEmpty()) && pivot == null) return;

            Map<Integer, List<Integer>> vehMap = bridge.vehiclePassengersByViewer
                    .computeIfAbsent(uuid, k -> new ConcurrentHashMap<>());
            Map<Integer, List<Integer>> directMap = bridge.pivotDirectRidersByViewer
                    .computeIfAbsent(uuid, k -> new ConcurrentHashMap<>());

            if (rawPassengers == null || rawPassengers.length == 0) {
                vehMap.remove(vehicleId);
                directMap.remove(vehicleId);
                return;
            }

            List<Integer> trackedSourceIds = null;
            List<Integer> directRiderIds = null;
            for (int pid : rawPassengers) {
                TrackedDisplay td = map != null ? map.get(pid) : null;
                if (td != null) {
                    td.vehicleId = vehicleId;
                    if (trackedSourceIds == null) trackedSourceIds = new ArrayList<>();
                    trackedSourceIds.add(pid);
                } else if (pivot != null && pivot.areaEffectCloud) {
                    // Non-display rider on an AREA_EFFECT_CLOUD pivot (e.g. ModelEngine INTERACTION hitbox!)
                    if (directRiderIds == null) directRiderIds = new ArrayList<>();
                    directRiderIds.add(pid);
                }
            }
            boolean dirty = false;
            if (trackedSourceIds != null && !trackedSourceIds.isEmpty()) {
                vehMap.put(vehicleId, trackedSourceIds);
                dirty = true;
            }
            if (directRiderIds != null && !directRiderIds.isEmpty()) {
                directMap.put(vehicleId, directRiderIds);
                dirty = true;
            }
            if (dirty) {
                flushVehiclePassengers(bridge, user, uuid, vehicleId);
                user.flushPackets();
                if (pivot != null && pivot.areaEffectCloud) {
                    // The spawn + SET_PASSENGERS arrive inside ONE ClientboundBundlePacket; Geyser has not spawned the
                    // pivot / INTERACTION yet, so DESTROY/TELEPORT here would be silently ignored. Defer by 1 tick.
                    scheduleFinalizePivot(bridge, user, uuid, vehicleId, pivot);
                }
            }
        }

        private static void scheduleFinalizePivot(
                BedrockDisplayBridge bridge,
                User user,
                UUID uuid,
                int vehicleId,
                PivotState pivot
        ) {
            if (!pivot.finalizePending.compareAndSet(false, true)) return;
            try {
                Bukkit.getGlobalRegionScheduler().runDelayed(bridge.plugin, t -> {
                    pivot.finalizePending.set(false);
                    try {
                        finalizePivot(bridge, user, uuid, vehicleId, pivot);
                    } catch (Throwable ignored) {}
                }, 1L);
            } catch (Throwable th) {
                pivot.finalizePending.set(false);
            }
        }

        /**
         * Runs one tick after the bundle: dismount riders from the AREA_EFFECT_CLOUD pivot, destroy the pivot on Bedrock
         * (Bedrock renders it as a particle swirl and ignores passengers), then teleport all direct riders
         * (INTERACTION hitbox) and proxy bones to the pivot's true (x, mountY, z).
         */
        private static void finalizePivot(
                BedrockDisplayBridge bridge,
                User user,
                UUID uuid,
                int vehicleId,
                PivotState pivot
        ) {
            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            if (pivots == null || pivots.get(vehicleId) != pivot) return; // Java already destroyed it
            if (!bridge.isBedrock(uuid)) return;

            if (pivot.areaEffectCloud && !pivot.hiddenOnBedrock) {
                pivot.hiddenOnBedrock = true;
                user.writePacketSilently(new WrapperPlayServerSetPassengers(vehicleId, new int[0]));
                user.writePacketSilently(new WrapperPlayServerDestroyEntities(vehicleId));
            }
            Map<Integer, List<Integer>> directMap = bridge.pivotDirectRidersByViewer.get(uuid);
            List<Integer> directIds = directMap != null ? directMap.get(vehicleId) : null;
            if (directIds != null && !directIds.isEmpty()) {
                var peLoc = new com.github.retrooper.packetevents.protocol.world.Location(pivot.x, pivot.mountY(), pivot.z, 0.0f, 0.0f);
                for (int rid : List.copyOf(directIds)) {
                    user.writePacketSilently(new WrapperPlayServerEntityTeleport(rid, peLoc, false));
                }
            }
            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            Map<Integer, List<Integer>> vehMap = bridge.vehiclePassengersByViewer.get(uuid);
            List<Integer> srcIds = vehMap != null ? vehMap.get(vehicleId) : null;
            if (srcIds != null && map != null) {
                boolean customEntity = bridge.hasKaizerExtension();
                double my = pivot.mountY();
                for (int sid : List.copyOf(srcIds)) {
                    TrackedDisplay td = map.get(sid);
                    if (td == null) continue;
                    td.baseX = pivot.x;
                    td.baseY = my;
                    td.baseZ = pivot.z;
                    if (td.spawned) writeMove(user, td, customEntity);
                }
            }
            user.flushPackets();
        }

        private static void flushVehiclePassengers(
                BedrockDisplayBridge bridge,
                User user,
                UUID uuid,
                int vehicleId
        ) {
            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            Map<Integer, List<Integer>> vehMap = bridge.vehiclePassengersByViewer.get(uuid);
            Map<Integer, List<Integer>> directMap = bridge.pivotDirectRidersByViewer.get(uuid);
            List<Integer> srcIds = vehMap != null ? vehMap.get(vehicleId) : null;
            List<Integer> directIds = directMap != null ? directMap.get(vehicleId) : null;

            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            PivotState pivot = pivots != null ? pivots.get(vehicleId) : null;
            if (pivot != null) {
                // ModelEngine/BetterModel mounts ITEM_DISPLAY bones AND INTERACTION hitboxes on an AREA_EFFECT_CLOUD pivot.
                // Bedrock renders AREA_EFFECT_CLOUD as black swirl particles AND ignores passengers riding it!
                // Hide the cloud pivot on Bedrock and mirror its live coordinates directly to both proxy bones and hitboxes.
                // NOTE: pivot DESTROY / hitbox TELEPORT are deferred to finalizePivot() (1 tick later) to avoid the bundle race.
                boolean customEntity = bridge.hasKaizerExtension();
                double my = pivot.mountY();
                if (srcIds != null && map != null) {
                    for (int sid : srcIds) {
                        TrackedDisplay td = map.get(sid);
                        if (td == null) continue;
                        td.baseX = pivot.x;
                        td.baseY = my;
                        td.baseZ = pivot.z;
                        if (td.spawned) {
                            writeMove(user, td, customEntity);
                        }
                    }
                }
                return;
            }

            if (srcIds == null || srcIds.isEmpty() || map == null) return;
            List<Integer> proxyIds = new ArrayList<>(srcIds.size());
            for (int sid : srcIds) {
                TrackedDisplay td = map.get(sid);
                if (td != null && td.spawned) {
                    proxyIds.add(td.proxyId);
                }
            }
            if (!proxyIds.isEmpty()) {
                int[] arr = proxyIds.stream().mapToInt(Integer::intValue).toArray();
                user.writePacketSilently(new WrapperPlayServerSetPassengers(vehicleId, arr));
            }
        }

        private static void syncPivotRiders(
                BedrockDisplayBridge bridge,
                User user,
                UUID uuid,
                int vehicleId,
                PivotState pivot
        ) {
            Map<Integer, List<Integer>> vehMap = bridge.vehiclePassengersByViewer.get(uuid);
            Map<Integer, List<Integer>> directMap = bridge.pivotDirectRidersByViewer.get(uuid);
            List<Integer> srcIds = vehMap != null ? vehMap.get(vehicleId) : null;
            List<Integer> directIds = directMap != null ? directMap.get(vehicleId) : null;
            if ((srcIds == null || srcIds.isEmpty()) && (directIds == null || directIds.isEmpty())) return;

            boolean customEntity = bridge.hasKaizerExtension();
            double my = pivot.mountY();
            boolean any = false;

            if (srcIds != null && !srcIds.isEmpty()) {
                Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
                if (map != null) {
                    for (int sid : srcIds) {
                        TrackedDisplay td = map.get(sid);
                        if (td == null) continue;
                        td.baseX = pivot.x;
                        td.baseY = my;
                        td.baseZ = pivot.z;
                        if (td.spawned) {
                            writeMove(user, td, customEntity);
                            any = true;
                        }
                    }
                }
            }
            if (directIds != null && !directIds.isEmpty()) {
                var peLoc = new com.github.retrooper.packetevents.protocol.world.Location(pivot.x, my, pivot.z, 0.0f, 0.0f);
                for (int rid : directIds) {
                    user.writePacketSilently(new WrapperPlayServerEntityTeleport(rid, peLoc, false));
                    any = true;
                }
            }
            if (any) {
                user.flushPackets();
            }
        }

        private static void handlePositionSync(BedrockDisplayBridge bridge, User user, UUID uuid, PacketSendEvent event) {
            WrapperPlayServerEntityPositionSync pkt = new WrapperPlayServerEntityPositionSync(event);
            int id = pkt.getId();
            var vals = pkt.getValues();
            if (vals == null || vals.getPosition() == null) return;
            var pos = vals.getPosition();

            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            if (pivots != null) {
                PivotState pv = pivots.get(id);
                if (pv != null) {
                    pv.x = pos.getX();
                    pv.y = pos.getY();
                    pv.z = pos.getZ();
                    pv.yOffset = 0.375; // ModelEngine createPivotTeleport subtracts 0.375
                    syncPivotRiders(bridge, user, uuid, id, pv);
                    return;
                }
            }

            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            if (map == null || map.isEmpty()) return;
            TrackedDisplay td = map.get(id);
            if (td == null) return;
            td.baseX = pos.getX();
            td.baseY = pos.getY();
            td.baseZ = pos.getZ();
            boolean yawChanged = td.yaw != vals.getYaw();
            td.yaw = vals.getYaw();
            applyMove(bridge, user, uuid, td, yawChanged);
        }

        private static void handleTeleport(BedrockDisplayBridge bridge, User user, UUID uuid, PacketSendEvent event) {
            WrapperPlayServerEntityTeleport pkt = new WrapperPlayServerEntityTeleport(event);
            int id = pkt.getEntityId();
            var pos = pkt.getPosition();

            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            if (pivots != null) {
                PivotState pv = pivots.get(id);
                if (pv != null) {
                    pv.x = pos.getX();
                    pv.y = pos.getY();
                    pv.z = pos.getZ();
                    pv.yOffset = 0.375; // ModelEngine createPivotTeleport subtracts 0.375
                    syncPivotRiders(bridge, user, uuid, id, pv);
                    return;
                }
            }

            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            if (map == null || map.isEmpty()) return;
            TrackedDisplay td = map.get(id);
            if (td == null) return;
            td.baseX = pos.getX();
            td.baseY = pos.getY();
            td.baseZ = pos.getZ();
            boolean yawChanged = td.yaw != pkt.getYaw();
            td.yaw = pkt.getYaw();
            applyMove(bridge, user, uuid, td, yawChanged);
        }

        private static void handleRelMove(BedrockDisplayBridge bridge, User user, UUID uuid, PacketSendEvent event) {
            WrapperPlayServerEntityRelativeMove pkt = new WrapperPlayServerEntityRelativeMove(event);
            int id = pkt.getEntityId();

            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            if (pivots != null) {
                PivotState pv = pivots.get(id);
                if (pv != null) {
                    pv.x += pkt.getDeltaX();
                    pv.y += pkt.getDeltaY();
                    pv.z += pkt.getDeltaZ();
                    syncPivotRiders(bridge, user, uuid, id, pv);
                    return;
                }
            }

            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            if (map == null || map.isEmpty()) return;
            TrackedDisplay td = map.get(id);
            if (td == null) return;
            td.baseX += pkt.getDeltaX();
            td.baseY += pkt.getDeltaY();
            td.baseZ += pkt.getDeltaZ();
            if (td.spawned) sendMove(user, td, bridge.hasKaizerExtension());
        }

        private static void handleRelMoveRot(BedrockDisplayBridge bridge, User user, UUID uuid, PacketSendEvent event) {
            WrapperPlayServerEntityRelativeMoveAndRotation pkt = new WrapperPlayServerEntityRelativeMoveAndRotation(event);
            int id = pkt.getEntityId();

            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            if (pivots != null) {
                PivotState pv = pivots.get(id);
                if (pv != null) {
                    pv.x += pkt.getDeltaX();
                    pv.y += pkt.getDeltaY();
                    pv.z += pkt.getDeltaZ();
                    syncPivotRiders(bridge, user, uuid, id, pv);
                    return;
                }
            }

            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            if (map == null || map.isEmpty()) return;
            TrackedDisplay td = map.get(id);
            if (td == null) return;
            td.baseX += pkt.getDeltaX();
            td.baseY += pkt.getDeltaY();
            td.baseZ += pkt.getDeltaZ();
            boolean yawChanged = td.yaw != pkt.getYaw();
            td.yaw = pkt.getYaw();
            applyMove(bridge, user, uuid, td, yawChanged);
        }

        private static void handleDestroy(BedrockDisplayBridge bridge, User user, UUID uuid, PacketSendEvent event) {
            WrapperPlayServerDestroyEntities pkt = new WrapperPlayServerDestroyEntities(event);
            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            Map<Integer, List<Integer>> vehMap = bridge.vehiclePassengersByViewer.get(uuid);
            Map<Integer, List<Integer>> directMap = bridge.pivotDirectRidersByViewer.get(uuid);
            List<Integer> toDestroy = null;
            for (int id : pkt.getEntityIds()) {
                if (pivots != null) pivots.remove(id);
                if (vehMap != null) vehMap.remove(id);
                if (directMap != null) directMap.remove(id);
                if (map != null) {
                    TrackedDisplay td = map.remove(id);
                    if (td != null) {
                        td.destroyed = true;
                        if (td.spawned) {
                            if (toDestroy == null) toDestroy = new ArrayList<>();
                            toDestroy.add(td.proxyId);
                        }
                    }
                }
            }
            if (toDestroy != null && !toDestroy.isEmpty()) {
                int[] ids = toDestroy.stream().mapToInt(Integer::intValue).toArray();
                user.sendPacketSilently(new WrapperPlayServerDestroyEntities(ids));
            }
        }

        private static void writeMove(User user, TrackedDisplay td, boolean customEntity) {
            float[] et = td.effectiveTranslation();
            double px = customEntity ? td.baseX : td.baseX + et[0];
            double py = customEntity ? td.baseY : td.baseY + et[1] - FALLBACK_HEAD_PIVOT_Y;
            double pz = customEntity ? td.baseZ : td.baseZ + et[2];
            var peLoc = new com.github.retrooper.packetevents.protocol.world.Location(px, py, pz, 0.0f, 0.0f);
            user.writePacketSilently(new WrapperPlayServerEntityTeleport(td.proxyId, peLoc, false));
        }

        /** Move proxy; if entity yaw changed (folded into translation/left rotation) re-push the transform. */
        private static void applyMove(BedrockDisplayBridge bridge, User user, UUID uuid, TrackedDisplay td, boolean yawChanged) {
            if (!td.spawned) return;
            sendMove(user, td, bridge.hasKaizerExtension());
            if (yawChanged) {
                GeyserHook.pushTransform(bridge.plugin, uuid, td);
            }
        }

        private static void sendMove(User user, TrackedDisplay td, boolean customEntity) {
            writeMove(user, td, customEntity);
            user.flushPackets();
        }
    }
}
