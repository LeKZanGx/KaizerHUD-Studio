package kz.kaizercore;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.color.Color;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemCustomModelData;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemDyeColor;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemModel;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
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
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Universal Plugin-Agnostic Bedrock {@code ITEM_DISPLAY} Furniture &amp; Model Bridge.
 *
 * <p>Works with ANY Java custom-content plugin (ItemsAdder, Nexo, Oraxen, CraftEngine,
 * ModelEngine 4, BetterModel) without per-plugin Geyser extensions:</p>
 * <ul>
 *   <li>Intercepts and cancels duplicate Java {@code ITEM_DISPLAY} packets for Bedrock viewers
 *       (halving Geyser entity tracking &amp; translation CPU overhead).</li>
 *   <li>Spawns a packet-only proxy in ID range {@code [1_860_000_000, 1_900_000_000)} swapped by
 *       {@code KaizerExtension} to {@code kaizer:item_display}.</li>
 *   <li>Pushes only changed MoLang transform properties ({@code tx..rrz}) via per-property delta
 *       dirty-checking with epsilon quantization, batched once per tick with adaptive distance LOD.</li>
 *   <li>Extracts ModelEngine 4 / BetterModel hurt &amp; bone tint colors from
 *       {@code CUSTOM_MODEL_DATA_LISTS.colors[0]} and {@code DYED_COLOR}, suppresses redundant
 *       {@code MobEquipmentPacket} attachable rebuilds, and drives {@code kaizer:tint} for instant
 *       red hurt flashes and RGB bone overlays.</li>
 *   <li>Uses position dirty-checking and exact quantized {@code ENTITY_RELATIVE_MOVE} for smooth,
 *       low-bandwidth pivot movement.</li>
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

    // Java 1.21+ Display / ItemDisplay / BlockDisplay entity metadata indices:
    private static final int DISPLAY_IDX_TRANSLATION = 11;
    private static final int DISPLAY_IDX_SCALE = 12;
    private static final int DISPLAY_IDX_LEFT_ROT = 13;
    private static final int DISPLAY_IDX_RIGHT_ROT = 14;
    private static final int DISPLAY_IDX_BILLBOARD = 15;
    private static final int DISPLAY_IDX_VIEW_RANGE = 17;
    private static final int ITEM_DISPLAY_IDX_ITEM = 23;
    private static final int BLOCK_DISPLAY_IDX_STATE = 23;
    // Java 1.21+/26.2 ItemEntity metadata index for its ItemStack:
    private static final int ITEM_ENTITY_IDX_ITEM = 8;
    private static final double FALLBACK_HEAD_PIVOT_Y = 1.4375;

    // Property delta thresholds to eliminate micro-jitter packet floods (GeyserModelEngine PR #76 style)
    private static final float EPS_POS = 0.002f;   // 2 mm (~1/32 px)
    private static final float EPS_ROT = 0.25f;    // 0.25 deg
    private static final float EPS_SCALE = 0.002f;
    private static final double EPS_MOVE_SQ = 1e-6;
    private static final int MAX_REL_MOVES_BEFORE_ABS = 40;
    private static final int MAX_SPAWN_RETRY_TICKS = 30;

    // Adaptive Distance LOD squared thresholds (blocks^2)
    private static final double LOD_NEAR_SQ = 20.0 * 20.0; // <= 20 blocks: 20 Hz (every tick)
    private static final double LOD_MID_SQ = 40.0 * 40.0;  // 20-40 blocks: 10 Hz; > 40 blocks: 5 Hz

    private static final String[] FLOAT_PROP_KEYS = {
            "kaizer:tx", "kaizer:ty", "kaizer:tz",
            "kaizer:rx", "kaizer:ry", "kaizer:rz",
            "kaizer:sx", "kaizer:sy", "kaizer:sz",
            "kaizer:rrx", "kaizer:rry", "kaizer:rrz"
    };
    private static final float[] PROP_EPS = {
            EPS_POS, EPS_POS, EPS_POS,
            EPS_ROT, EPS_ROT, EPS_ROT,
            EPS_SCALE, EPS_SCALE, EPS_SCALE,
            EPS_ROT, EPS_ROT, EPS_ROT
    };

    private static final int PROXY_ID_MIN = 1_860_000_000;
    private static final int PROXY_ID_MAX = 1_899_999_999;
    private static final AtomicInteger NEXT_PROXY_ID = new AtomicInteger(PROXY_ID_MIN);

    private final KaizerCorePlugin plugin;
    private volatile boolean started;
    private volatile boolean yieldedToExternalExtension;
    private volatile boolean kaizerExtensionDetected;
    private volatile boolean craftEnginePresent;
    private volatile String detectedExternalExtension;
    private volatile ScheduledTask flushTask;
    private long flushTickCounter;
    private final AtomicInteger debugLogBudget = new AtomicInteger(30);

    private void dbg(String msg) {
        if (plugin.bedrockDisplayDebug() && debugLogBudget.getAndDecrement() > 0) {
            plugin.getLogger().info("[DisplayDebug] " + msg);
        }
    }

    // viewerUuid -> (sourceDisplayEntityId -> TrackedDisplay)
    private final Map<UUID, Map<Integer, TrackedDisplay>> trackedByViewer = new ConcurrentHashMap<>();
    // viewerUuid -> set of TrackedDisplay awaiting batched MoLang property push
    private final Map<UUID, Set<TrackedDisplay>> dirtyByViewer = new ConcurrentHashMap<>();
    // viewerUuid -> (vehicleEntityId -> sourceDisplayEntityIds riding it)
    private final Map<UUID, Map<Integer, List<Integer>>> vehiclePassengersByViewer = new ConcurrentHashMap<>();
    // viewerUuid -> (pivotEntityId -> direct non-display entityIds riding an AREA_EFFECT_CLOUD pivot, e.g. ModelEngine INTERACTION hitbox)
    private final Map<UUID, Map<Integer, List<Integer>>> pivotDirectRidersByViewer = new ConcurrentHashMap<>();
    // viewerUuid -> (pivotEntityId -> PivotState) for AREA_EFFECT_CLOUD / INTERACTION pivots (ModelEngine/BetterModel)
    private final Map<UUID, Map<Integer, PivotState>> pivotsByViewer = new ConcurrentHashMap<>();
    // viewerUuid -> (itemEntityId -> PendingItem) for CraftEngine `type: item` furniture elements riding an ITEM_DISPLAY
    private final Map<UUID, Map<Integer, PendingItem>> pendingItemsByViewer = new ConcurrentHashMap<>();
    // viewerUuid -> set of promoted 3D spinning `type: item` furniture displays animated at 20 Hz (with distance LOD)
    private final Map<UUID, Set<TrackedDisplay>> spinningByViewer = new ConcurrentHashMap<>();

    private static final class PendingItem {
        final int entityId;
        volatile double baseX;
        volatile double baseY;
        volatile double baseZ;
        volatile int vehicleId = -1;
        volatile ItemStack item;
        volatile ItemVisualKey visualKey;
        volatile boolean promoted;

        PendingItem(int entityId, double x, double y, double z) {
            this.entityId = entityId;
            this.baseX = x;
            this.baseY = y;
            this.baseZ = z;
        }

        boolean isCustomItem() {
            ItemVisualKey k = visualKey;
            if (k == null) return false;
            return k.itemModel != null
                    || k.legacyCmd != null
                    || (k.cmdFloats != null && !k.cmdFloats.isEmpty())
                    || (k.cmdStrings != null && !k.cmdStrings.isEmpty());
        }
    }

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

    /**
     * Visual identity of an ItemDisplay's item EXCLUDING tint/dye color, so tint-only updates
     * (ModelEngine hurt red flash `#FF6666` <-> `#FFFFFF`) never trigger redundant MobEquipmentPacket
     * attachable rebuilds on Bedrock.
     */
    private static final class ItemVisualKey {
        final int typeId;
        final String itemModel;
        final Integer legacyCmd;
        final List<Float> cmdFloats;
        final List<String> cmdStrings;
        final List<Boolean> cmdFlags;
        final boolean enchanted;

        ItemVisualKey(
                int typeId,
                String itemModel,
                Integer legacyCmd,
                List<Float> cmdFloats,
                List<String> cmdStrings,
                List<Boolean> cmdFlags,
                boolean enchanted
        ) {
            this.typeId = typeId;
            this.itemModel = itemModel;
            this.legacyCmd = legacyCmd;
            this.cmdFloats = cmdFloats;
            this.cmdStrings = cmdStrings;
            this.cmdFlags = cmdFlags;
            this.enchanted = enchanted;
        }

        static ItemVisualKey of(ItemStack stack) {
            if (stack == null || stack.isEmpty()) return null;
            int typeId = stack.getType() != null ? stack.getType().getId(PacketEvents.getAPI().getServerManager().getVersion().toClientVersion()) : -1;
            Object rawModel = stack.getComponentOr(ComponentTypes.ITEM_MODEL, null);
            String modelStr = (rawModel instanceof ItemModel im && im.getModelLocation() != null)
                    ? im.getModelLocation().toString() : null;
            // In PacketEvents 2.14+ on 1.21.4+, CUSTOM_MODEL_DATA and CUSTOM_MODEL_DATA_LISTS share the same
            // component slot and store ItemCustomModelData (never cast directly to Integer!).
            Integer legacy = null;
            List<Float> floats = null;
            List<String> strings = null;
            List<Boolean> flags = null;
            Object rawCmd = stack.getComponentOr(ComponentTypes.CUSTOM_MODEL_DATA_LISTS, null);
            if (rawCmd instanceof ItemCustomModelData cmdLists) {
                legacy = cmdLists.getLegacyId();
                floats = cmdLists.getFloats();
                strings = cmdLists.getStrings();
                flags = cmdLists.getFlags();
            } else if (rawCmd instanceof Integer i) {
                legacy = i;
            }
            Object rawGlint = stack.getComponentOr(ComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, null);
            Boolean glintOverride = rawGlint instanceof Boolean b ? b : null;
            boolean ench = Boolean.TRUE.equals(glintOverride)
                    || (glintOverride == null && !stack.getEnchantments().isEmpty());
            return new ItemVisualKey(typeId, modelStr, legacy, floats, strings, flags, ench);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof ItemVisualKey k)) return false;
            return typeId == k.typeId
                    && enchanted == k.enchanted
                    && Objects.equals(itemModel, k.itemModel)
                    && Objects.equals(legacyCmd, k.legacyCmd)
                    && Objects.equals(cmdFloats, k.cmdFloats)
                    && Objects.equals(cmdStrings, k.cmdStrings)
                    && Objects.equals(cmdFlags, k.cmdFlags);
        }

        @Override
        public int hashCode() {
            return Objects.hash(typeId, itemModel, legacyCmd, cmdFloats, cmdStrings, cmdFlags, enchanted);
        }
    }

    private static final class TrackedDisplay {
        final int proxyId;
        final UUID proxyUuid;
        final boolean isBlockDisplay;
        volatile double baseX;
        volatile double baseY;
        volatile double baseZ;
        volatile double sentX;
        volatile double sentY;
        volatile double sentZ;
        volatile int relMovesSinceAbs;
        volatile float yaw;
        volatile float pitch;
        volatile int billboard;   // 0=FIXED, 1=VERTICAL, 2=HORIZONTAL, 3=CENTER
        volatile int displayMode; // 0=custom attachable, 1=vanilla block, 2=vanilla flat item, 3=vanilla tool/sword
        volatile float tx;
        volatile float ty;
        volatile float tz;
        volatile float sx = 1.0f;
        volatile float sy = 1.0f;
        volatile float sz = 1.0f;
        volatile float lqx = 0f, lqy = 0f, lqz = 0f, lqw = 1f;
        volatile float rqx = 0f, rqy = 0f, rqz = 0f, rqw = 1f;
        volatile int tintPacked;
        volatile int lastPushedTint = -1;
        volatile int lastPushedBb = -1;
        volatile int lastPushedMode = -1;
        volatile float lastFallbackScale = -1f;
        volatile boolean propsInitialized;
        volatile boolean transformDirty;
        volatile boolean tintDirty;
        volatile int retryTicks;
        volatile boolean spawned;
        volatile boolean destroyed;
        volatile boolean visible = true;
        volatile boolean suppressedByNative;
        volatile boolean equipped;
        volatile ItemStack lastItem;
        volatile ItemVisualKey lastVisualKey;
        volatile int vehicleId = -1;
        volatile boolean spinningItem;
        volatile float spinBaseTy;
        volatile float spinPhase;

        // Reusable buffers owned by the single-threaded flusher (zero per-tick heap allocations)
        final float[] scratchProps = new float[12];
        final float[] lastProps = new float[12];

        TrackedDisplay(int proxyId, double x, double y, double z, float yaw, float pitch, boolean isBlockDisplay) {
            this.proxyId = proxyId;
            this.proxyUuid = UUID.randomUUID();
            this.isBlockDisplay = isBlockDisplay;
            this.baseX = x;
            this.baseY = y;
            this.baseZ = z;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        /** Compute translation (including Java BLOCK_DISPLAY [0.5,0.5,0.5] center offset) rotated by entity yaw/pitch. */
        void effectiveTranslation(float[] out) {
            float curTx = tx, curTy = ty, curTz = tz;
            if (isBlockDisplay) {
                // Java BLOCK_DISPLAY spans [0..1]^3 in local space; Bedrock held blocks are centered at [0,0,0].
                float hx = 0.5f * sx, hy = 0.5f * sy, hz = 0.5f * sz;
                float[] rc = rotateVecByQuat(lqx, lqy, lqz, lqw, hx, hy, hz);
                curTx += rc[0];
                curTy += rc[1];
                curTz += rc[2];
            }
            int bb = billboard;
            float effYaw = (bb == 0 || bb == 2) ? yaw : 0.0f;
            float effPitch = (bb == 0 || bb == 1) ? pitch : 0.0f;
            if (effPitch != 0.0f) {
                double ph = Math.toRadians(effPitch);
                double cp = Math.cos(ph), sp = Math.sin(ph);
                float ny = (float) (curTy * cp - curTz * sp);
                float nz = (float) (curTy * sp + curTz * cp);
                curTy = ny;
                curTz = nz;
            }
            if (effYaw != 0.0f) {
                double th = Math.toRadians(-effYaw);
                double c = Math.cos(th), s = Math.sin(th);
                out[0] = (float) (curTx * c + curTz * s);
                out[1] = curTy;
                out[2] = (float) (-curTx * s + curTz * c);
            } else {
                out[0] = curTx;
                out[1] = curTy;
                out[2] = curTz;
            }
        }

        /**
         * Fill all 12 Bedrock properties into {@code out[0..11]} in exact {@code T * L * S * R} order:
         * {@code [tx, ty, tz, rx, ry, rz, sx, sy, sz, rrx, rry, rrz]}. Zero heap allocations.
         */
        void computeBedrockProps(float[] out) {
            effectiveTranslation(out);

            float lx = lqx, ly = lqy, lz = lqz, lw = lqw;
            int bb = billboard;
            float effYaw = (bb == 0 || bb == 2) ? yaw : 0.0f;
            float effPitch = (bb == 0 || bb == 1) ? pitch : 0.0f;
            if (effPitch != 0.0f) {
                double hp = Math.toRadians(effPitch) * 0.5;
                float ax = (float) Math.sin(hp);
                float aw = (float) Math.cos(hp);
                float nw = aw * lw - ax * lx;
                float nx = aw * lx + ax * lw;
                float ny = aw * ly - ax * lz;
                float nz = aw * lz + ax * ly;
                lx = nx; ly = ny; lz = nz; lw = nw;
            }
            if (effYaw != 0.0f) {
                double h = Math.toRadians(-effYaw) * 0.5;
                float ay = (float) Math.sin(h);
                float aw = (float) Math.cos(h);
                float nw = aw * lw - ay * ly;
                float nx = aw * lx + ay * lz;
                float ny = aw * ly + ay * lw;
                float nz = aw * lz - ay * lx;
                lx = nx; ly = ny; lz = nz; lw = nw;
            }
            float rx = rqx, ry = rqy, rz = rqz, rw = rqw;
            float nl2 = lx * lx + ly * ly + lz * lz + lw * lw;
            float nr2 = rx * rx + ry * ry + rz * rz + rw * rw;
            float f = (nl2 > 1e-12f ? nl2 : 1f) * (nr2 > 1e-12f ? nr2 : 1f);

            out[0] = clamp(out[0], -16f, 16f);
            out[1] = clamp(out[1], -16f, 16f);
            out[2] = clamp(out[2], -16f, 16f);
            writeBedrockEulerZYX(lx, ly, lz, lw, out, 3);
            out[6] = clamp(sx * f, 0f, 16f);
            out[7] = clamp(sy * f, 0f, 16f);
            out[8] = clamp(sz * f, 0f, 16f);
            writeBedrockEulerZYX(rx, ry, rz, rw, out, 9);
        }
    }

    private static float[] rotateVecByQuat(float qx, float qy, float qz, float qw, float vx, float vy, float vz) {
        if (qx == 0f && qy == 0f && qz == 0f) return new float[]{vx, vy, vz};
        float n = (float) Math.sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
        if (n < 1e-6f) return new float[]{vx, vy, vz};
        float x = qx / n, y = qy / n, z = qz / n, w = qw / n;
        float tx = 2f * (y * vz - z * vy);
        float ty = 2f * (z * vx - x * vz);
        float tz = 2f * (x * vy - y * vx);
        return new float[]{
                vx + w * tx + (y * tz - z * ty),
                vy + w * ty + (z * tx - x * tz),
                vz + w * tz + (x * ty - y * tx)
        };
    }

    private static final java.lang.reflect.Method NMS_STATE_BY_ID;
    private static final java.lang.reflect.Method NMS_GET_BUKKIT_MATERIAL;

    static {
        java.lang.reflect.Method stateById = null;
        java.lang.reflect.Method getMat = null;
        try {
            Class<?> blockCls = Class.forName("net.minecraft.world.level.block.Block");
            Class<?> stateCls = Class.forName("net.minecraft.world.level.block.state.BlockState");
            stateById = blockCls.getMethod("stateById", int.class);
            getMat = stateCls.getMethod("getBukkitMaterial");
        } catch (Throwable ignored) {}
        NMS_STATE_BY_ID = stateById;
        NMS_GET_BUKKIT_MATERIAL = getMat;
    }

    private static ItemStack resolveBlockDisplayItem(User user, int stateId) {
        // Prefer Paper's own runtime BlockState registry so Paper 26.x / newer MC versions never suffer
        // from shifted global blockstate IDs in PacketEvents' static version tables.
        if (NMS_STATE_BY_ID != null && NMS_GET_BUKKIT_MATERIAL != null) {
            try {
                Object nmsState = NMS_STATE_BY_ID.invoke(null, stateId);
                if (nmsState != null) {
                    Object matObj = NMS_GET_BUKKIT_MATERIAL.invoke(nmsState);
                    if (matObj instanceof org.bukkit.Material mat && !mat.isAir()) {
                        String key = mat.getKey().toString();
                        ItemType it = ItemTypes.getByName(key);
                        if (it == null && key.startsWith("minecraft:wall_")) {
                            it = ItemTypes.getByName("minecraft:" + key.substring("minecraft:wall_".length()));
                        }
                        if (it != null) {
                            return ItemStack.builder().type(it).amount(1).build();
                        }
                    }
                    return ItemStack.EMPTY;
                }
            } catch (Throwable ignored) {}
        }
        WrappedBlockState wbs = WrappedBlockState.getByGlobalId(user.getClientVersion(), stateId);
        if (wbs != null && !wbs.getType().isAir()) {
            ItemType it = ItemTypes.getByName(wbs.getType().getName());
            if (it != null) {
                return ItemStack.builder().type(it).amount(1).build();
            }
        }
        return ItemStack.EMPTY;
    }

    private static boolean isFlatSpriteBlock(String key) {
        if (key == null) return false;
        String k = key.startsWith("minecraft:") ? key.substring(10) : key;
        return k.equals("amethyst_cluster") || k.endsWith("_amethyst_bud")
                || k.endsWith("_torch") || k.equals("torch")
                || k.endsWith("lantern") || k.endsWith("_sapling")
                || k.endsWith("_rail") || k.equals("rail")
                || k.endsWith("_bars") || k.endsWith("_pane")
                || k.endsWith("_candle") || k.equals("candle")
                || k.endsWith("campfire") || k.endsWith("_coral") || k.endsWith("_coral_fan")
                || k.endsWith("_mushroom") || k.endsWith("_fungus") || k.endsWith("_roots")
                || k.equals("cobweb") || k.equals("ladder") || k.equals("vine")
                || k.equals("lever") || k.equals("tripwire_hook") || k.equals("chain")
                || k.equals("pointed_dripstone") || k.equals("bell") || k.equals("brewing_stand")
                || k.equals("flower_pot") || k.equals("cauldron") || k.equals("hopper")
                || k.equals("repeater") || k.equals("comparator") || k.equals("lily_pad")
                || k.equals("kelp") || k.equals("seagrass") || k.equals("bamboo")
                || k.equals("sugar_cane") || k.equals("short_grass") || k.equals("tall_grass")
                || k.equals("fern") || k.equals("large_fern") || k.equals("dead_bush")
                || k.equals("dandelion") || k.equals("poppy") || k.equals("blue_orchid")
                || k.equals("allium") || k.equals("azure_bluet") || k.endsWith("_tulip")
                || k.equals("oxeye_daisy") || k.equals("cornflower") || k.equals("lily_of_the_valley")
                || k.equals("wither_rose") || k.equals("sunflower") || k.equals("lilac")
                || k.equals("rose_bush") || k.equals("peony") || k.equals("torchflower")
                || k.equals("pitcher_plant") || k.equals("pink_petals") || k.equals("spore_blossom")
                || k.equals("hanging_roots") || k.equals("glow_lichen") || k.equals("sculk_vein")
                || k.equals("barrier") || k.equals("light") || k.equals("structure_void");
    }

    private static int classifyItemMode(ItemStack stack, ItemVisualKey key) {
        if (stack == null || stack.isEmpty()) return 0;
        // Custom items (J2B attachables: CraftEngine furniture, ModelEngine, custom weapons/models) stay mode 0!
        if (key != null && (key.itemModel != null || key.legacyCmd != null
                || (key.cmdFloats != null && !key.cmdFloats.isEmpty())
                || (key.cmdStrings != null && !key.cmdStrings.isEmpty()))) {
            return 0;
        }
        ItemType type = stack.getType();
        if (type == null) return 0;
        String name = type.getName().getKey();
        if (type.getPlacedType() != null) {
            return isFlatSpriteBlock(name) ? 2 : 1; // Flat-sprite blocks render upright as mode 2; 3D cubes as mode 1
        }
        // Trident is a 3D upright model in Bedrock hand (mode 0 keeps it straight upright matching Java)
        if (name.equals("trident")) return 0;
        if (name.endsWith("_sword") || name.endsWith("_pickaxe") || name.endsWith("_axe")
                || name.endsWith("_shovel") || name.endsWith("_hoe") || name.endsWith("_spear")
                || name.equals("stick") || name.equals("blaze_rod") || name.equals("breeze_rod")
                || name.equals("bone") || name.equals("mace")
                || name.equals("fishing_rod") || name.equals("carrot_on_a_stick")
                || name.equals("warped_fungus_on_a_stick") || name.equals("brush")) {
            return 3; // Vanilla handheld tool/weapon
        }
        return 2; // Vanilla flat 2D item (nether_star, apple, diamond, etc.)
    }

    /**
     * Java quaternion -> Bedrock bone Euler degrees written directly into {@code out[offset..offset+2]}.
     * Conjugates the normalized quaternion into Bedrock space {@code (+qx, -qy, -qz, +qw)} FIRST,
     * then extracts ZYX Euler with gimbal-lock guard.
     */
    static void writeBedrockEulerZYX(float qx, float qy, float qz, float qw, float[] out, int offset) {
        // Fast path for identity quaternion (99%+ of right rotations)
        if (qx == 0f && qy == 0f && qz == 0f && (qw == 1f || qw == -1f)) {
            out[offset] = 0f;
            out[offset + 1] = 0f;
            out[offset + 2] = 0f;
            return;
        }
        double n = Math.sqrt((double) qx * qx + (double) qy * qy + (double) qz * qz + (double) qw * qw);
        if (n < 1e-6) {
            out[offset] = 0f;
            out[offset + 1] = 0f;
            out[offset + 2] = 0f;
            return;
        }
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
        out[offset] = clamp((float) rx, -180f, 180f);
        out[offset + 1] = clamp((float) ry, -180f, 180f);
        out[offset + 2] = clamp((float) rz, -180f, 180f);
    }

    /**
     * Extract bone/item tint RGB from Java 1.21.4+ {@code CUSTOM_MODEL_DATA_LISTS.colors[0]}
     * (used by ModelEngine 4.1+ for red hurt flashes and dynamic bone tints) or legacy
     * {@code DYED_COLOR} (used by older ModelEngine / BetterModel / furniture).
     */
    static int extractTintRgb(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0xFFFFFF;
        Object rawCmd = stack.getComponentOr(ComponentTypes.CUSTOM_MODEL_DATA_LISTS, null);
        if (rawCmd instanceof ItemCustomModelData cmd) {
            List<Color> colors = cmd.getColors();
            if (colors != null && !colors.isEmpty() && colors.get(0) != null) {
                return colors.get(0).asRGB() & 0xFFFFFF;
            }
        }
        Object rawDyed = stack.getComponentOr(ComponentTypes.DYED_COLOR, null);
        if (rawDyed instanceof ItemDyeColor dyed) {
            return dyed.getRgb() & 0xFFFFFF;
        }
        return 0xFFFFFF;
    }

    /**
     * Pack a 24-bit Java tint RGB into {@code kaizer:tint}:
     * {@code 0} = untinted ({@code #FFFFFF}); {@code 1..262144} = {@code 1 + (r6<<12 | g6<<6 | b6)}.
     *
     * <p>Java model tints are multiplicative (so ModelEngine's hurt tint is {@code #FF6666}),
     * whereas Bedrock's {@code overlay_color} alpha-blends over the texture. Removing 85% of the
     * neutral white floor while preserving peak brightness maps {@code #FF6666} cleanly to vivid
     * vanilla hurt red {@code #FF1717} so hits read immediately on Bedrock.</p>
     */
    static int packTint(int rawRgb) {
        int rgb = rawRgb & 0xFFFFFF;
        if (rgb == 0xFFFFFF) return 0;
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;

        int maxC = Math.max(r, Math.max(g, b));
        int minC = Math.min(r, Math.min(g, b));
        if (maxC > minC && minC > 0) {
            float floor = minC * 0.85f;
            float scale = (float) maxC / (float) (maxC - floor);
            r = Math.min(255, Math.max(0, Math.round((r - floor) * scale)));
            g = Math.min(255, Math.max(0, Math.round((g - floor) * scale)));
            b = Math.min(255, Math.max(0, Math.round((b - floor) * scale)));
        }
        int r6 = Math.round(r * 63.0f / 255.0f);
        int g6 = Math.round(g * 63.0f / 255.0f);
        int b6 = Math.round(b * 63.0f / 255.0f);
        return 1 + ((r6 << 12) | (g6 << 6) | b6);
    }

    BedrockDisplayBridge(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        if (started || !CameraHook.available()) return;
        craftEnginePresent = Bukkit.getPluginManager().getPlugin("CraftEngine") != null;
        detectSiblingExtensions();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        try {
            Impl.register(this);
            flushTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, t -> flushDirtyTransforms(), 1L, 1L);
            started = true;
            if (yieldedToExternalExtension) {
                plugin.getLogger().info("BedrockDisplayBridge detected `" + detectedExternalExtension
                        + "` on Geyser — auto-yielding DisplayEntity translation to avoid duplicates.");
            } else if (kaizerExtensionDetected) {
                plugin.getLogger().info("BedrockDisplayBridge linked with KaizerExtension (`kaizer:item_display`, delta-batched 12-DOF transforms + hurt/tint overlay active).");
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("BedrockDisplayBridge could not start: " + t.getMessage());
        }
    }

    void stop() {
        if (!started) return;
        started = false;
        if (flushTask != null) {
            try {
                flushTask.cancel();
            } catch (Throwable ignored) {}
            flushTask = null;
        }
        try {
            Impl.unregister();
        } catch (Throwable ignored) {}
        trackedByViewer.clear();
        dirtyByViewer.clear();
        vehiclePassengersByViewer.clear();
        pivotDirectRidersByViewer.clear();
        pivotsByViewer.clear();
        pendingItemsByViewer.clear();
        spinningByViewer.clear();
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

    private void markDirty(UUID uuid, TrackedDisplay td) {
        if (td.destroyed) return;
        dirtyByViewer.computeIfAbsent(uuid, k -> ConcurrentHashMap.newKeySet()).add(td);
    }

    private void flushDirtyTransforms() {
        if (!active()) return;
        flushTickCounter++;

        // Advance smooth 3D spin + gentle vertical bob for promoted `type: item` furniture (e.g. CraftEngine globe_earth)
        if (!spinningByViewer.isEmpty()) {
            for (Map.Entry<UUID, Set<TrackedDisplay>> se : spinningByViewer.entrySet()) {
                Set<TrackedDisplay> set = se.getValue();
                if (set.isEmpty()) continue;
                UUID uuid = se.getKey();
                for (TrackedDisplay td : set) {
                    if (td.destroyed) {
                        set.remove(td);
                        continue;
                    }
                    if (!td.spawned) continue;
                    td.yaw = (td.yaw + 3.0f) % 360.0f;
                    td.ty = td.spinBaseTy + (float) Math.sin(flushTickCounter * 0.1 + td.spinPhase) * 0.05f;
                    td.transformDirty = true;
                    markDirty(uuid, td);
                }
            }
        }

        if (dirtyByViewer.isEmpty()) return;
        if (Bukkit.getPluginManager().isPluginEnabled("Geyser-Spigot")) {
            if (GeyserHook.flushLocal(this)) return;
        }
        if (ProxyLink.active()) flushViaProxy();
    }

    /**
     * Geyser on the proxy: the same delta properties as {@link GeyserHook#pushDelta}, sent to KaizerProxy, which
     * applies them once the Bedrock entity exists (it retries for a moment after a spawn) and uses the uniform
     * scale on entities that are not {@code kaizer:item_display} (no KaizerExtension on the proxy's Geyser).
     */
    private void flushViaProxy() {
        for (Map.Entry<UUID, Set<TrackedDisplay>> entry : dirtyByViewer.entrySet()) {
            Set<TrackedDisplay> dirtySet = entry.getValue();
            if (dirtySet.isEmpty()) continue;
            UUID uuid = entry.getKey();
            Player viewer = Bukkit.getPlayer(uuid);
            if (viewer == null || !viewer.isOnline()) {
                dirtySet.clear();
                continue;
            }
            Location loc = viewer.getLocation();
            for (TrackedDisplay td : dirtySet) {
                if (td.destroyed || !td.spawned) {
                    dirtySet.remove(td);
                    continue;
                }
                if (!td.tintDirty && td.propsInitialized) {
                    double dx = td.baseX - loc.getX(), dy = td.baseY - loc.getY(), dz = td.baseZ - loc.getZ();
                    double distSq = dx * dx + dy * dy + dz * dz;
                    if (distSq > LOD_MID_SQ) {
                        if ((flushTickCounter & 3L) != 0L) continue;
                    } else if (distSq > LOD_NEAR_SQ) {
                        if ((flushTickCounter & 1L) != 0L) continue;
                    }
                }
                td.transformDirty = false;
                td.tintDirty = false;
                pushDeltaViaProxy(uuid, td);
                dirtySet.remove(td);
                if (td.transformDirty || td.tintDirty) dirtySet.add(td);
            }
        }
    }

    private static void pushDeltaViaProxy(UUID viewer, TrackedDisplay td) {
        float[] cur = td.scratchProps;
        float[] prev = td.lastProps;
        td.computeBedrockProps(cur);
        boolean first = !td.propsInitialized;
        ProxyLink.Op op = ProxyLink.op(viewer).javaId(td.proxyId).requireDefinition("kaizer:item_display");
        for (int i = 0; i < 12; i++) {
            float def = (i >= 6 && i <= 8) ? 1.0f : 0.0f;
            boolean dirty = first ? Math.abs(cur[i] - def) > PROP_EPS[i] : Math.abs(cur[i] - prev[i]) > PROP_EPS[i];
            if (dirty || first) prev[i] = cur[i];
            if (dirty) op.f(FLOAT_PROP_KEYS[i], cur[i]);
        }
        if (first ? td.tintPacked != 0 : td.tintPacked != td.lastPushedTint) op.i("kaizer:tint", td.tintPacked);
        td.lastPushedTint = td.tintPacked;
        if (first ? td.billboard != 0 : td.billboard != td.lastPushedBb) op.i("kaizer:bb", td.billboard);
        td.lastPushedBb = td.billboard;
        if (first ? td.displayMode != 0 : td.displayMode != td.lastPushedMode) op.i("kaizer:mode", td.displayMode);
        td.lastPushedMode = td.displayMode;
        // Without KaizerExtension the proxy falls back to one uniform scale on the armor stand
        float avgScale = clamp((cur[6] + cur[7] + cur[8]) / 3.0f, 0.05f, 8.0f);
        if (first || Math.abs(avgScale - td.lastFallbackScale) > EPS_SCALE) {
            td.lastFallbackScale = avgScale;
            op.fallbackScale(avgScale);
        }
        td.propsInitialized = true;
        if (!op.empty()) op.send();
    }

    static int nextProxyId() {
        int id = NEXT_PROXY_ID.getAndIncrement();
        if (id >= PROXY_ID_MAX) {
            NEXT_PROXY_ID.set(PROXY_ID_MIN);
            id = PROXY_ID_MIN;
        }
        return id;
    }

    /**
     * Pushes Euler rotation {@code (rx, ry, rz)} onto a {@code kaizer:item_display} proxy entity
     * (used by {@link BedrockTridentFix} so thrown 3D tridents tilt accurately without GeyserOptionalPack).
     * Returns {@code true} once applied on Geyser or dispatched via {@link ProxyLink}.
     */
    static boolean pushCustomDisplayRotation(UUID viewerId, int proxyId, float rx, float ry, float rz) {
        if (Bukkit.getPluginManager().isPluginEnabled("Geyser-Spigot")) {
            return GeyserHook.pushRotationOnly(viewerId, proxyId, rx, ry, rz);
        }
        if (ProxyLink.active()) {
            ProxyLink.op(viewerId)
                    .javaId(proxyId)
                    .requireDefinition("kaizer:item_display")
                    .f("kaizer:rx", rx)
                    .f("kaizer:ry", ry)
                    .f("kaizer:rz", rz)
                    .send();
            return true;
        }
        return false;
    }

    private static float clamp(float v, float min, float max) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return 0f;
        return Math.max(min, Math.min(max, v));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        trackedByViewer.remove(id);
        dirtyByViewer.remove(id);
        vehiclePassengersByViewer.remove(id);
        pivotDirectRidersByViewer.remove(id);
        pivotsByViewer.remove(id);
        pendingItemsByViewer.remove(id);
        spinningByViewer.remove(id);
    }

    /** KaizerProxy linked: the proxy's Geyser extensions are known now */
    void onProxyLinked() {
        detectSiblingExtensions();
    }

    private void detectSiblingExtensions() {
        yieldedToExternalExtension = false;
        kaizerExtensionDetected = false;
        detectedExternalExtension = null;
        for (String low : ProxyLink.extensions()) {
            if (low.contains("kaizerextension")) kaizerExtensionDetected = true;
            if (low.contains("geyserdisplayentity") || low.contains("craftengine")) {
                yieldedToExternalExtension = true;
                detectedExternalExtension = low;
            }
        }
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

    /** Isolated Geyser 2.12+ delta property/tint pusher (never loaded if Geyser-Spigot is absent). */
    private static final class GeyserHook {
        private static final class PropCache {
            final org.geysermc.geyser.api.entity.property.type.GeyserFloatEntityProperty[] floats; // indexed 0..11 matching FLOAT_PROP_KEYS
            final org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty tint;       // nullable if running older KaizerExtension 1.0.0
            final org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty billboard;  // nullable if running older KaizerExtension < 1.0.3
            final org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty mode;       // nullable if running older KaizerExtension < 1.0.3

            PropCache(
                    org.geysermc.geyser.api.entity.property.type.GeyserFloatEntityProperty[] floats,
                    org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty tint,
                    org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty billboard,
                    org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty mode
            ) {
                this.floats = floats;
                this.tint = tint;
                this.billboard = billboard;
                this.mode = mode;
            }
        }

        private static volatile PropCache cachedProps;

        static boolean flushLocal(BedrockDisplayBridge bridge) {
            org.geysermc.geyser.api.GeyserApi api = null;
            try {
                api = org.geysermc.geyser.api.GeyserApi.api();
            } catch (Throwable ignored) {}
            if (api == null) return false;

            for (Map.Entry<UUID, Set<TrackedDisplay>> entry : bridge.dirtyByViewer.entrySet()) {
                Set<TrackedDisplay> dirtySet = entry.getValue();
                if (dirtySet.isEmpty()) continue;
                UUID uuid = entry.getKey();
                org.geysermc.geyser.api.connection.GeyserConnection conn = api.connectionByUuid(uuid);
                if (conn == null) {
                    dirtySet.clear();
                    continue;
                }

                Player viewer = Bukkit.getPlayer(uuid);
                boolean hasLoc = viewer != null && viewer.isOnline();
                double vx = 0.0, vy = 0.0, vz = 0.0;
                if (hasLoc) {
                    Location loc = viewer.getLocation();
                    vx = loc.getX();
                    vy = loc.getY();
                    vz = loc.getZ();
                }

                for (TrackedDisplay td : dirtySet) {
                    if (td.destroyed || !td.spawned) {
                        dirtySet.remove(td);
                        continue;
                    }
                    if (hasLoc && !td.tintDirty && td.propsInitialized) {
                        double dx = td.baseX - vx;
                        double dy = td.baseY - vy;
                        double dz = td.baseZ - vz;
                        double distSq = dx * dx + dy * dy + dz * dz;
                        if (distSq > LOD_MID_SQ) {
                            if ((bridge.flushTickCounter & 3L) != 0L) continue;
                        } else if (distSq > LOD_NEAR_SQ) {
                            if ((bridge.flushTickCounter & 1L) != 0L) continue;
                        }
                    }

                    td.transformDirty = false;
                    td.tintDirty = false;
                    boolean pushed = pushDelta(conn, td);
                    if (pushed) {
                        if (td.retryTicks > 0 || bridge.plugin.bedrockDisplayDebug()) {
                            org.geysermc.geyser.api.entity.type.GeyserEntity ge = conn.entities().byJavaId(td.proxyId);
                            bridge.dbg("PUSH_OK proxy=" + td.proxyId + " def=" + (ge != null ? ge.definition().identifier() : "null")
                                    + " props=(" + td.lastProps[0] + "," + td.lastProps[1] + "," + td.lastProps[2]
                                    + ") scale=(" + td.lastProps[6] + "," + td.lastProps[7] + "," + td.lastProps[8] + ")");
                        }
                        td.retryTicks = 0;
                        dirtySet.remove(td);
                        if (td.transformDirty || td.tintDirty) {
                            dirtySet.add(td);
                        }
                    } else {
                        if (++td.retryTicks > MAX_SPAWN_RETRY_TICKS) {
                            bridge.dbg("PUSH_TIMEOUT proxy=" + td.proxyId + " (entity never appeared in Geyser cache!)");
                            dirtySet.remove(td);
                        }
                    }
                }
            }
            return true;
        }

        static boolean pushDelta(org.geysermc.geyser.api.connection.GeyserConnection conn, TrackedDisplay td) {
            if (td.destroyed) return true;
            try {
                org.geysermc.geyser.api.entity.type.GeyserEntity entity = conn.entities().byJavaId(td.proxyId);
                if (entity == null) return false;

                String defId = entity.definition().identifier().toString();
                if ("kaizer:item_display".equals(defId)) {
                    PropCache cache = resolveProps(entity);
                    if (cache != null) {
                        float[] cur = td.scratchProps;
                        float[] prev = td.lastProps;
                        td.computeBedrockProps(cur);
                        int curTint = td.tintPacked;
                        int curBb = td.billboard;
                        int curMode = td.displayMode;
                        boolean first = !td.propsInitialized;

                        int dirtyMask = 0;
                        if (first) {
                            for (int i = 0; i < 12; i++) {
                                float def = (i >= 6 && i <= 8) ? 1.0f : 0.0f;
                                if (Math.abs(cur[i] - def) > PROP_EPS[i]) {
                                    dirtyMask |= (1 << i);
                                }
                                prev[i] = cur[i];
                            }
                        } else {
                            for (int i = 0; i < 12; i++) {
                                if (Math.abs(cur[i] - prev[i]) > PROP_EPS[i]) {
                                    dirtyMask |= (1 << i);
                                    prev[i] = cur[i];
                                }
                            }
                        }

                        boolean tintChanged = cache.tint != null
                                && (first ? curTint != 0 : curTint != td.lastPushedTint);
                        if (tintChanged || first) {
                            td.lastPushedTint = curTint;
                        }
                        boolean bbChanged = cache.billboard != null
                                && (first ? curBb != 0 : curBb != td.lastPushedBb);
                        if (bbChanged || first) {
                            td.lastPushedBb = curBb;
                        }
                        boolean modeChanged = cache.mode != null
                                && (first ? curMode != 0 : curMode != td.lastPushedMode);
                        if (modeChanged || first) {
                            td.lastPushedMode = curMode;
                        }
                        td.propsInitialized = true;

                        if (dirtyMask == 0 && !tintChanged && !bbChanged && !modeChanged) {
                            return true; // Nothing changed — zero Bedrock packets sent!
                        }

                        final int mask = dirtyMask;
                        final boolean pushTint = tintChanged;
                        final boolean pushBb = bbChanged;
                        final boolean pushMode = modeChanged;
                        entity.updatePropertiesBatched(u -> {
                            for (int i = 0; i < 12; i++) {
                                if ((mask & (1 << i)) != 0) {
                                    org.geysermc.geyser.api.entity.property.type.GeyserFloatEntityProperty p = cache.floats[i];
                                    if (p != null) u.update(p, cur[i]);
                                }
                            }
                            if (pushTint && cache.tint != null) {
                                u.update(cache.tint, curTint);
                            }
                            if (pushBb && cache.billboard != null) {
                                u.update(cache.billboard, curBb);
                            }
                            if (pushMode && cache.mode != null) {
                                u.update(cache.mode, curMode);
                            }
                        }, false);
                        return true;
                    }
                }
                // Fallback without KaizerExtension: apply uniform average scale on armor_stand only when changed
                float[] cur = td.scratchProps;
                td.computeBedrockProps(cur);
                float avgScale = clamp((cur[6] + cur[7] + cur[8]) / 3.0f, 0.05f, 8.0f);
                if (Math.abs(avgScale - td.lastFallbackScale) > EPS_SCALE) {
                    td.lastFallbackScale = avgScale;
                    entity.override(org.geysermc.geyser.api.entity.data.GeyserEntityDataTypes.SCALE, avgScale);
                }
                td.propsInitialized = true;
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        static boolean pushRotationOnly(UUID viewerId, int proxyId, float rx, float ry, float rz) {
            try {
                org.geysermc.geyser.api.GeyserApi api = org.geysermc.geyser.api.GeyserApi.api();
                if (api == null) return false;
                org.geysermc.geyser.api.connection.GeyserConnection conn = api.connectionByUuid(viewerId);
                if (conn == null) return false;
                org.geysermc.geyser.api.entity.type.GeyserEntity entity = conn.entities().byJavaId(proxyId);
                if (entity == null) return false;
                if (!"kaizer:item_display".equals(entity.definition().identifier().toString())) return false;
                PropCache cache = resolveProps(entity);
                if (cache == null) return false;
                entity.updatePropertiesBatched(u -> {
                    if (cache.floats[3] != null) u.update(cache.floats[3], rx);
                    if (cache.floats[4] != null) u.update(cache.floats[4], ry);
                    if (cache.floats[5] != null) u.update(cache.floats[5], rz);
                }, false);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        private static PropCache resolveProps(org.geysermc.geyser.api.entity.type.GeyserEntity entity) {
            PropCache c = cachedProps;
            if (c != null) return c;
            Map<String, org.geysermc.geyser.api.entity.property.type.GeyserFloatEntityProperty> fMap = new HashMap<>();
            org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty tintProp = null;
            org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty bbProp = null;
            org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty modeProp = null;
            for (org.geysermc.geyser.api.entity.property.GeyserEntityProperty<?> prop : entity.definition().properties()) {
                String id = prop.identifier().toString();
                if (prop instanceof org.geysermc.geyser.api.entity.property.type.GeyserFloatEntityProperty fp) {
                    fMap.put(id, fp);
                } else if (prop instanceof org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty ip) {
                    if ("kaizer:tint".equals(id)) tintProp = ip;
                    else if ("kaizer:bb".equals(id)) bbProp = ip;
                    else if ("kaizer:mode".equals(id)) modeProp = ip;
                }
            }
            if (fMap.isEmpty()) return null;
            org.geysermc.geyser.api.entity.property.type.GeyserFloatEntityProperty[] arr =
                    new org.geysermc.geyser.api.entity.property.type.GeyserFloatEntityProperty[12];
            for (int i = 0; i < 12; i++) {
                arr[i] = fMap.get(FLOAT_PROP_KEYS[i]);
            }
            PropCache built = new PropCache(arr, tintProp, bbProp, modeProp);
            cachedProps = built;
            return built;
        }
    }

    private static final class Impl {
        private static PacketListenerCommon listener;

        static void register(BedrockDisplayBridge bridge) {
            unregister();
            // NORMAL priority so we can cancel duplicate Java ITEM_DISPLAY packets for Bedrock viewers
            // (cuts Geyser entity tracking and Java->Bedrock metadata decoding overhead by 50%).
            listener = new PacketListenerAbstract(PacketListenerPriority.NORMAL) {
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
            if (et == EntityTypes.ITEM) {
                bridge.pendingItemsByViewer
                        .computeIfAbsent(uuid, k -> new ConcurrentHashMap<>())
                        .put(id, new PendingItem(id, pos.getX(), pos.getY(), pos.getZ()));
                return;
            }
            boolean isBlock = (et == EntityTypes.BLOCK_DISPLAY);
            if (et != EntityTypes.ITEM_DISPLAY && !isBlock) return;

            TrackedDisplay td = new TrackedDisplay(
                    nextProxyId(),
                    pos.getX(), pos.getY(), pos.getZ(),
                    pkt.getYaw(), pkt.getPitch(),
                    isBlock
            );
            bridge.trackedByViewer
                    .computeIfAbsent(uuid, k -> new ConcurrentHashMap<>())
                    .put(id, td);
            bridge.dbg("SPAWN src=" + id + " proxy=" + td.proxyId + (isBlock ? " [BLOCK]" : " [ITEM]")
                    + " pos=(" + String.format("%.2f,%.2f,%.2f", pos.getX(), pos.getY(), pos.getZ())
                    + ") yaw=" + pkt.getYaw() + " pitch=" + pkt.getPitch() + " ext=" + bridge.hasKaizerExtension());
            // Suppress vanilla Geyser DisplayBaseEntity spawn for BLOCK_DISPLAY (Geyser doesn't render it)
            // and for ITEM_DISPLAY when CraftEngine is absent.
            // When CraftEngine is installed, its downstream `craftengine_encoder` triggers
            // `FurniturePacketHandler.synchronize(player)` when it sees the base `ITEM_DISPLAY`
            // spawn packet (and cancels the base entity itself via `hide-base-entity: true`), so
            // cancelling `SPAWN_ENTITY` for ITEM_DISPLAY here would prevent CraftEngine furniture from spawning!
            if (isBlock || !bridge.craftEnginePresent) {
                event.setCancelled(true);
            }
        }

        private static void handleMetadata(
                BedrockDisplayBridge bridge,
                User user,
                UUID uuid,
                PacketSendEvent event
        ) {
            WrapperPlayServerEntityMetadata pkt = new WrapperPlayServerEntityMetadata(event);
            int eid = pkt.getEntityId();

            // Check if this is a CraftEngine `type: item` furniture element (EntityTypes.ITEM)
            Map<Integer, PendingItem> pendingMap = bridge.pendingItemsByViewer.get(uuid);
            PendingItem pi = pendingMap != null ? pendingMap.get(eid) : null;
            if (pi != null) {
                for (EntityData<?> data : pkt.getEntityMetadata()) {
                    if (data.getIndex() == ITEM_ENTITY_IDX_ITEM && data.getValue() instanceof ItemStack stack) {
                        pi.item = stack;
                        pi.visualKey = ItemVisualKey.of(stack);
                    }
                }
                if (pi.vehicleId >= 0 && !pi.promoted && pi.isCustomItem()) {
                    event.setCancelled(true);
                    promotePendingItem(bridge, user, uuid, pi);
                }
                return;
            }

            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            if (map == null || map.isEmpty()) return;
            TrackedDisplay td = map.get(eid);
            if (td == null) return;

            // Cancel original Java ITEM_DISPLAY metadata so Geyser does zero redundant work
            event.setCancelled(true);

            boolean itemVisuallyChanged = false;
            boolean visibilityUpdated = false;
            boolean transformChanged = false;
            boolean tintChanged = false;
            for (EntityData<?> data : pkt.getEntityMetadata()) {
                int idx = data.getIndex();
                Object val = data.getValue();
                if (idx == DISPLAY_IDX_TRANSLATION && val instanceof Vector3f v) {
                    if (td.tx != v.getX() || td.ty != v.getY() || td.tz != v.getZ()) {
                        td.tx = v.getX();
                        td.ty = v.getY();
                        td.tz = v.getZ();
                        transformChanged = true;
                    }
                } else if (idx == DISPLAY_IDX_SCALE && val instanceof Vector3f v) {
                    if (td.sx != v.getX() || td.sy != v.getY() || td.sz != v.getZ()) {
                        td.sx = v.getX();
                        td.sy = v.getY();
                        td.sz = v.getZ();
                        transformChanged = true;
                    }
                } else if (idx == DISPLAY_IDX_LEFT_ROT && val instanceof Quaternion4f q) {
                    if (td.lqx != q.getX() || td.lqy != q.getY() || td.lqz != q.getZ() || td.lqw != q.getW()) {
                        td.lqx = q.getX();
                        td.lqy = q.getY();
                        td.lqz = q.getZ();
                        td.lqw = q.getW();
                        transformChanged = true;
                    }
                } else if (idx == DISPLAY_IDX_RIGHT_ROT && val instanceof Quaternion4f q) {
                    if (td.rqx != q.getX() || td.rqy != q.getY() || td.rqz != q.getZ() || td.rqw != q.getW()) {
                        td.rqx = q.getX();
                        td.rqy = q.getY();
                        td.rqz = q.getZ();
                        td.rqw = q.getW();
                        transformChanged = true;
                    }
                } else if (idx == DISPLAY_IDX_BILLBOARD && val instanceof Byte bb) {
                    int clamped = Math.max(0, Math.min(3, bb.intValue()));
                    if (td.billboard != clamped) {
                        td.billboard = clamped;
                        transformChanged = true;
                    }
                } else if (idx == DISPLAY_IDX_VIEW_RANGE && val instanceof Float vr) {
                    boolean vis = vr > 0.0f;
                    if (td.visible != vis) {
                        td.visible = vis;
                        visibilityUpdated = true;
                    }
                } else if (td.isBlockDisplay && idx == BLOCK_DISPLAY_IDX_STATE && val instanceof Integer stateId) {
                    ItemStack blockItem = resolveBlockDisplayItem(user, stateId);
                    ItemVisualKey newKey = ItemVisualKey.of(blockItem);
                    int blockMode = (!blockItem.isEmpty() && blockItem.getType() != null
                            && isFlatSpriteBlock(blockItem.getType().getName().getKey())) ? 2 : 1;
                    if (td.displayMode != blockMode) {
                        td.displayMode = blockMode;
                        transformChanged = true;
                    }
                    if (!Objects.equals(newKey, td.lastVisualKey)) {
                        itemVisuallyChanged = true;
                        td.lastVisualKey = newKey;
                    }
                    td.lastItem = blockItem;
                } else if (!td.isBlockDisplay && idx == ITEM_DISPLAY_IDX_ITEM && val instanceof ItemStack stack) {
                    ItemVisualKey newKey = ItemVisualKey.of(stack);
                    if (newKey != null && bridge.plugin.isSuppressedNativeDisplayModel(newKey.itemModel)) {
                        td.suppressedByNative = true;
                        if (td.spawned) {
                            td.spawned = false;
                            td.equipped = false;
                            user.sendPacketSilently(new WrapperPlayServerDestroyEntities(td.proxyId));
                        }
                        return;
                    }
                    int newMode = classifyItemMode(stack, newKey);
                    if (td.displayMode != newMode) {
                        td.displayMode = newMode;
                        transformChanged = true;
                    }
                    int packedTint = packTint(extractTintRgb(stack));
                    if (packedTint != td.tintPacked) {
                        td.tintPacked = packedTint;
                        tintChanged = true;
                    }
                    if (!Objects.equals(newKey, td.lastVisualKey)) {
                        itemVisuallyChanged = true;
                        td.lastVisualKey = newKey;
                    }
                    td.lastItem = stack;
                }
            }

            if (td.suppressedByNative) return;

            boolean customEntity = bridge.hasKaizerExtension();
            boolean shouldShow = td.visible && td.lastItem != null && !td.lastItem.isEmpty();
            bridge.dbg("META src=" + pkt.getEntityId() + " proxy=" + td.proxyId
                    + " entries=" + pkt.getEntityMetadata().size()
                    + " show=" + shouldShow + " vis=" + td.visible
                    + " item=" + (td.lastItem != null ? td.lastItem.getType() : "null")
                    + " model=" + (td.lastVisualKey != null ? td.lastVisualKey.itemModel : "null")
                    + " cmd=" + (td.lastVisualKey != null ? td.lastVisualKey.legacyCmd : "null")
                    + " t=(" + td.tx + "," + td.ty + "," + td.tz + ") s=(" + td.sx + "," + td.sy + "," + td.sz + ")");

            if (!shouldShow) {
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

            if (itemVisuallyChanged || visibilityUpdated || !td.spawned || !td.equipped) {
                boolean newlySpawned = false;
                if (!td.spawned) {
                    td.spawned = true;
                    newlySpawned = true;
                    float[] et = new float[3];
                    td.effectiveTranslation(et);
                    double px = customEntity ? td.baseX : td.baseX + et[0];
                    double py = customEntity ? td.baseY : td.baseY + et[1] - FALLBACK_HEAD_PIVOT_Y;
                    double pz = customEntity ? td.baseZ : td.baseZ + et[2];
                    td.sentX = px;
                    td.sentY = py;
                    td.sentZ = pz;
                    td.relMovesSinceAbs = 0;
                    // ALWAYS spawn with yaw = 0: Geyser ArmorStandEntity.bedrockRotation() = (yaw, yaw, yaw) would corrupt pitch/roll.
                    var peLoc = new com.github.retrooper.packetevents.protocol.world.Location(px, py, pz, 0.0f, 0.0f);
                    user.writePacketSilently(new WrapperPlayServerSpawnEntity(
                            td.proxyId, td.proxyUuid, EntityTypes.ARMOR_STAND, peLoc, 0.0f, 0, new Vector3d()
                    ));
                    // CRITICAL: Do NOT set ENTITY_FLAG_INVISIBLE on custom Bedrock entity `kaizer:item_display`!
                    byte flags = customEntity ? (byte) 0 : ENTITY_FLAG_INVISIBLE;
                    user.writePacketSilently(new WrapperPlayServerEntityMetadata(td.proxyId, List.of(
                            new EntityData<>(IDX_FLAGS, EntityDataTypes.BYTE, flags),
                            new EntityData<>(IDX_SILENT, EntityDataTypes.BOOLEAN, true),
                            new EntityData<>(IDX_NO_GRAVITY, EntityDataTypes.BOOLEAN, true),
                            new EntityData<>(IDX_ARMOR_STAND_FLAGS, EntityDataTypes.BYTE, ARMOR_STAND_MARKER_FLAGS)
                    )));
                    user.writePacketSilently(new WrapperPlayServerEntityHeadLook(td.proxyId, 0.0f));
                }
                td.equipped = true;
                user.writePacketSilently(new WrapperPlayServerEntityEquipment(
                        td.proxyId,
                        List.of(new Equipment(EquipmentSlot.MAIN_HAND, td.lastItem))
                ));
                if (newlySpawned && td.vehicleId >= 0) {
                    flushVehiclePassengers(bridge, user, uuid, td.vehicleId);
                }
                user.flushPackets();
                td.transformDirty = true;
                if (tintChanged || td.tintPacked != 0) td.tintDirty = true;
                bridge.markDirty(uuid, td);
            } else if ((transformChanged || tintChanged) && td.spawned) {
                if (transformChanged && !customEntity && td.vehicleId < 0) {
                    sendMove(user, td, false);
                }
                if (transformChanged) td.transformDirty = true;
                if (tintChanged) td.tintDirty = true;
                bridge.markDirty(uuid, td);
            }
        }

        /**
         * Promote a CraftEngine {@code type: item} furniture element (a dropped {@code minecraft:item}
         * riding an {@code item_display} vehicle, e.g. {@code default:globe_earth}) into a 3D spinning,
         * bobbing {@code kaizer:item_display} proxy because Bedrock renders dropped custom items as
         * 2D flat sprites rather than their 3D attachable models.
         */
        private static void promotePendingItem(
                BedrockDisplayBridge bridge,
                User user,
                UUID uuid,
                PendingItem pi
        ) {
            if (pi.promoted || pi.item == null || pi.item.isEmpty()) return;
            pi.promoted = true;

            // Remove the vanilla 2D dropped-item entity on Bedrock
            user.writePacketSilently(new WrapperPlayServerDestroyEntities(pi.entityId));

            boolean customEntity = bridge.hasKaizerExtension();
            TrackedDisplay td = new TrackedDisplay(nextProxyId(), pi.baseX, pi.baseY, pi.baseZ, 0.0f, 0.0f, false);
            td.spinningItem = true;
            td.spinBaseTy = 0.08f;
            td.spinPhase = (float) ((pi.entityId * 1.37) % (Math.PI * 2.0));
            td.ty = td.spinBaseTy;
            td.sx = 0.85f;
            td.sy = 0.85f;
            td.sz = 0.85f;
            td.lastItem = pi.item;
            td.lastVisualKey = pi.visualKey;
            td.tintPacked = packTint(extractTintRgb(pi.item));
            td.spawned = true;
            td.equipped = true;

            double px = td.baseX;
            double py = customEntity ? td.baseY : td.baseY + td.ty - FALLBACK_HEAD_PIVOT_Y;
            double pz = td.baseZ;
            td.sentX = px;
            td.sentY = py;
            td.sentZ = pz;

            var peLoc = new com.github.retrooper.packetevents.protocol.world.Location(px, py, pz, 0.0f, 0.0f);
            user.writePacketSilently(new WrapperPlayServerSpawnEntity(
                    td.proxyId, td.proxyUuid, EntityTypes.ARMOR_STAND, peLoc, 0.0f, 0, new Vector3d()
            ));
            byte flags = customEntity ? (byte) 0 : ENTITY_FLAG_INVISIBLE;
            user.writePacketSilently(new WrapperPlayServerEntityMetadata(td.proxyId, List.of(
                    new EntityData<>(IDX_FLAGS, EntityDataTypes.BYTE, flags),
                    new EntityData<>(IDX_SILENT, EntityDataTypes.BOOLEAN, true),
                    new EntityData<>(IDX_NO_GRAVITY, EntityDataTypes.BOOLEAN, true),
                    new EntityData<>(IDX_ARMOR_STAND_FLAGS, EntityDataTypes.BYTE, ARMOR_STAND_MARKER_FLAGS)
            )));
            user.writePacketSilently(new WrapperPlayServerEntityHeadLook(td.proxyId, 0.0f));
            user.writePacketSilently(new WrapperPlayServerEntityEquipment(
                    td.proxyId,
                    List.of(new Equipment(EquipmentSlot.MAIN_HAND, td.lastItem))
            ));
            user.flushPackets();

            bridge.trackedByViewer
                    .computeIfAbsent(uuid, k -> new ConcurrentHashMap<>())
                    .put(pi.entityId, td);
            bridge.spinningByViewer
                    .computeIfAbsent(uuid, k -> ConcurrentHashMap.newKeySet())
                    .add(td);
            td.transformDirty = true;
            if (td.tintPacked != 0) td.tintDirty = true;
            bridge.markDirty(uuid, td);
            bridge.dbg("PROMOTE_ITEM src=" + pi.entityId + " veh=" + pi.vehicleId
                    + " proxy=" + td.proxyId + " model=" + (pi.visualKey != null ? pi.visualKey.itemModel : "null"));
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
            Map<Integer, PendingItem> pendingMap = bridge.pendingItemsByViewer.get(uuid);

            // Detect CraftEngine `type: item` furniture elements (EntityTypes.ITEM mounted on an ITEM_DISPLAY)
            TrackedDisplay vehicleDisplay = map != null ? map.get(vehicleId) : null;
            if (vehicleDisplay != null && pendingMap != null && rawPassengers != null && rawPassengers.length > 0) {
                boolean promotedAll = true;
                boolean matchedAny = false;
                for (int pid : rawPassengers) {
                    PendingItem pi = pendingMap.get(pid);
                    if (pi != null) {
                        matchedAny = true;
                        pi.vehicleId = vehicleId;
                        pi.baseX = vehicleDisplay.baseX;
                        pi.baseY = vehicleDisplay.baseY;
                        pi.baseZ = vehicleDisplay.baseZ;
                        if (!pi.promoted && pi.isCustomItem()) {
                            promotePendingItem(bridge, user, uuid, pi);
                        } else if (!pi.promoted) {
                            promotedAll = false;
                        }
                    } else {
                        promotedAll = false;
                    }
                }
                if (matchedAny) {
                    if (promotedAll) event.setCancelled(true);
                    return;
                }
            }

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

        private static void finalizePivot(
                BedrockDisplayBridge bridge,
                User user,
                UUID uuid,
                int vehicleId,
                PivotState pivot
        ) {
            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            if (pivots == null || pivots.get(vehicleId) != pivot) return;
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
                    if (td.spawned) writeMove(user, td, customEntity, true);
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
            List<Integer> srcIds = vehMap != null ? vehMap.get(vehicleId) : null;

            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            PivotState pivot = pivots != null ? pivots.get(vehicleId) : null;
            if (pivot != null) {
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
                            writeMove(user, td, customEntity, false);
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
                        if (td.spawned && writeMove(user, td, customEntity, false)) {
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

        private static boolean updatePivotPos(PivotState pv, double nx, double ny, double nz, double newYOff) {
            double dx = nx - pv.x;
            double dy = ny - pv.y;
            double dz = nz - pv.z;
            double doff = newYOff - pv.yOffset;
            if (dx * dx + dy * dy + dz * dz < EPS_MOVE_SQ && Math.abs(doff) < 1e-4) {
                return false;
            }
            pv.x = nx;
            pv.y = ny;
            pv.z = nz;
            pv.yOffset = newYOff;
            return true;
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
                    if (updatePivotPos(pv, pos.getX(), pos.getY(), pos.getZ(), 0.375)) {
                        syncPivotRiders(bridge, user, uuid, id, pv);
                    }
                    return;
                }
            }

            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            if (map == null || map.isEmpty()) return;
            TrackedDisplay td = map.get(id);
            if (td == null) return;
            if (!bridge.craftEnginePresent || td.spawned) event.setCancelled(true);
            td.baseX = pos.getX();
            td.baseY = pos.getY();
            td.baseZ = pos.getZ();
            boolean rotChanged = td.yaw != vals.getYaw() || td.pitch != vals.getPitch();
            td.yaw = vals.getYaw();
            td.pitch = vals.getPitch();
            applyMove(bridge, user, uuid, td, rotChanged);
        }

        private static void handleTeleport(BedrockDisplayBridge bridge, User user, UUID uuid, PacketSendEvent event) {
            WrapperPlayServerEntityTeleport pkt = new WrapperPlayServerEntityTeleport(event);
            int id = pkt.getEntityId();
            var pos = pkt.getPosition();

            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            if (pivots != null) {
                PivotState pv = pivots.get(id);
                if (pv != null) {
                    if (updatePivotPos(pv, pos.getX(), pos.getY(), pos.getZ(), 0.375)) {
                        syncPivotRiders(bridge, user, uuid, id, pv);
                    }
                    return;
                }
            }

            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            if (map == null || map.isEmpty()) return;
            TrackedDisplay td = map.get(id);
            if (td == null) return;
            if (!bridge.craftEnginePresent || td.spawned) event.setCancelled(true);
            td.baseX = pos.getX();
            td.baseY = pos.getY();
            td.baseZ = pos.getZ();
            boolean rotChanged = td.yaw != pkt.getYaw() || td.pitch != pkt.getPitch();
            td.yaw = pkt.getYaw();
            td.pitch = pkt.getPitch();
            applyMove(bridge, user, uuid, td, rotChanged);
        }

        private static void handleRelMove(BedrockDisplayBridge bridge, User user, UUID uuid, PacketSendEvent event) {
            WrapperPlayServerEntityRelativeMove pkt = new WrapperPlayServerEntityRelativeMove(event);
            int id = pkt.getEntityId();

            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            if (pivots != null) {
                PivotState pv = pivots.get(id);
                if (pv != null) {
                    double dx = pkt.getDeltaX(), dy = pkt.getDeltaY(), dz = pkt.getDeltaZ();
                    if (dx * dx + dy * dy + dz * dz >= EPS_MOVE_SQ) {
                        pv.x += dx;
                        pv.y += dy;
                        pv.z += dz;
                        syncPivotRiders(bridge, user, uuid, id, pv);
                    }
                    return;
                }
            }

            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            if (map == null || map.isEmpty()) return;
            TrackedDisplay td = map.get(id);
            if (td == null) return;
            if (!bridge.craftEnginePresent || td.spawned) event.setCancelled(true);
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
                    double dx = pkt.getDeltaX(), dy = pkt.getDeltaY(), dz = pkt.getDeltaZ();
                    if (dx * dx + dy * dy + dz * dz >= EPS_MOVE_SQ) {
                        pv.x += dx;
                        pv.y += dy;
                        pv.z += dz;
                        syncPivotRiders(bridge, user, uuid, id, pv);
                    }
                    return;
                }
            }

            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            if (map == null || map.isEmpty()) return;
            TrackedDisplay td = map.get(id);
            if (td == null) return;
            if (!bridge.craftEnginePresent || td.spawned) event.setCancelled(true);
            td.baseX += pkt.getDeltaX();
            td.baseY += pkt.getDeltaY();
            td.baseZ += pkt.getDeltaZ();
            boolean rotChanged = td.yaw != pkt.getYaw() || td.pitch != pkt.getPitch();
            td.yaw = pkt.getYaw();
            td.pitch = pkt.getPitch();
            applyMove(bridge, user, uuid, td, rotChanged);
        }

        private static void handleDestroy(BedrockDisplayBridge bridge, User user, UUID uuid, PacketSendEvent event) {
            WrapperPlayServerDestroyEntities pkt = new WrapperPlayServerDestroyEntities(event);
            Map<Integer, TrackedDisplay> map = bridge.trackedByViewer.get(uuid);
            Map<Integer, PivotState> pivots = bridge.pivotsByViewer.get(uuid);
            Map<Integer, List<Integer>> vehMap = bridge.vehiclePassengersByViewer.get(uuid);
            Map<Integer, List<Integer>> directMap = bridge.pivotDirectRidersByViewer.get(uuid);
            Map<Integer, PendingItem> pendingMap = bridge.pendingItemsByViewer.get(uuid);
            Set<TrackedDisplay> dirtySet = bridge.dirtyByViewer.get(uuid);
            Set<TrackedDisplay> spinSet = bridge.spinningByViewer.get(uuid);

            int[] origIds = pkt.getEntityIds();
            List<Integer> toDestroyProxies = null;
            int[] remaining = null;
            int remCount = 0;
            boolean strippedAny = false;

            for (int i = 0; i < origIds.length; i++) {
                int id = origIds[i];
                if (pivots != null) pivots.remove(id);
                if (vehMap != null) vehMap.remove(id);
                if (directMap != null) directMap.remove(id);
                if (pendingMap != null) pendingMap.remove(id);
                TrackedDisplay td = map != null ? map.remove(id) : null;
                if (td != null) {
                    td.destroyed = true;
                    if (dirtySet != null) dirtySet.remove(td);
                    if (spinSet != null) spinSet.remove(td);
                    if (td.spawned) {
                        if (toDestroyProxies == null) toDestroyProxies = new ArrayList<>();
                        toDestroyProxies.add(td.proxyId);
                    }
                    // Keep unspawned CraftEngine base entities in DESTROY_ENTITIES so CraftEngine cleans up furniture!
                    if (!bridge.craftEnginePresent || td.spawned) {
                        if (!strippedAny) {
                            strippedAny = true;
                            remaining = new int[origIds.length - 1];
                            System.arraycopy(origIds, 0, remaining, 0, i);
                            remCount = i;
                        }
                    } else if (strippedAny) {
                        remaining[remCount++] = id;
                    }
                } else if (strippedAny) {
                    remaining[remCount++] = id;
                }
            }

            if (strippedAny) {
                if (remCount == 0) {
                    event.setCancelled(true);
                } else {
                    int[] trimmed = new int[remCount];
                    System.arraycopy(remaining, 0, trimmed, 0, remCount);
                    pkt.setEntityIds(trimmed);
                    event.markForReEncode(true);
                }
            }
            if (toDestroyProxies != null && !toDestroyProxies.isEmpty()) {
                int[] ids = toDestroyProxies.stream().mapToInt(Integer::intValue).toArray();
                user.sendPacketSilently(new WrapperPlayServerDestroyEntities(ids));
            }
        }

        /**
         * Move proxy smoothly via exact 1/4096-quantized {@code ENTITY_RELATIVE_MOVE} for small steps
         * (compact packet + smooth Bedrock client interpolation), falling back to absolute
         * {@code ENTITY_TELEPORT} for large jumps or periodic drift guard. Returns true if a packet was written.
         */
        private static boolean writeMove(User user, TrackedDisplay td, boolean customEntity, boolean forceAbsolute) {
            double px, py, pz;
            if (customEntity) {
                px = td.baseX;
                py = td.baseY;
                pz = td.baseZ;
            } else {
                float[] et = new float[3];
                td.effectiveTranslation(et);
                px = td.baseX + et[0];
                py = td.baseY + et[1] - FALLBACK_HEAD_PIVOT_Y;
                pz = td.baseZ + et[2];
            }
            double dx = px - td.sentX;
            double dy = py - td.sentY;
            double dz = pz - td.sentZ;
            if (!forceAbsolute && dx * dx + dy * dy + dz * dz < EPS_MOVE_SQ) {
                return false;
            }
            if (!forceAbsolute
                    && Math.abs(dx) < 7.5 && Math.abs(dy) < 7.5 && Math.abs(dz) < 7.5
                    && td.relMovesSinceAbs < MAX_REL_MOVES_BEFORE_ABS) {
                double qdx = Math.round(dx * 4096.0) / 4096.0;
                double qdy = Math.round(dy * 4096.0) / 4096.0;
                double qdz = Math.round(dz * 4096.0) / 4096.0;
                if (qdx == 0.0 && qdy == 0.0 && qdz == 0.0) {
                    return false;
                }
                user.writePacketSilently(new WrapperPlayServerEntityRelativeMove(td.proxyId, qdx, qdy, qdz, false));
                td.sentX += qdx;
                td.sentY += qdy;
                td.sentZ += qdz;
                td.relMovesSinceAbs++;
                return true;
            }
            var peLoc = new com.github.retrooper.packetevents.protocol.world.Location(px, py, pz, 0.0f, 0.0f);
            user.writePacketSilently(new WrapperPlayServerEntityTeleport(td.proxyId, peLoc, false));
            td.sentX = px;
            td.sentY = py;
            td.sentZ = pz;
            td.relMovesSinceAbs = 0;
            return true;
        }

        private static void applyMove(BedrockDisplayBridge bridge, User user, UUID uuid, TrackedDisplay td, boolean yawChanged) {
            if (!td.spawned) return;
            sendMove(user, td, bridge.hasKaizerExtension());
            if (yawChanged) {
                td.transformDirty = true;
                bridge.markDirty(uuid, td);
            }
        }

        private static void sendMove(User user, TrackedDisplay td, boolean customEntity) {
            if (writeMove(user, td, customEntity, false)) {
                user.flushPackets();
            }
        }
    }
}
