package kz.kaizercore;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.entity.EntityPositionData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.teleport.RelativeFlag;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityPositionSync;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Native 1-Entity-Per-Model Bedrock Bridge for ModelEngine 4 (and compatible blueprints compiled
 * by KaizerHUD Studio J2B into {@code kaizer_meg:<model_id>} custom entities).
 *
 * <p>Replaces dozens of per-bone {@code ITEM_DISPLAY} proxies with a SINGLE native Bedrock
 * {@code minecraft:client_entity} per mob:</p>
 * <ul>
 *   <li>30x–45x fewer Bedrock entities &amp; draw calls (1 entity per boss/minion instead of 45+).</li>
 *   <li>Bedrock GPU plays full Blockbench skeletal animations natively at 60–120 FPS (only sends
 *       19-bit integer bitmasks {@code kaizer:a0..} when animation state actually changes).</li>
 *   <li>100% native RenderDragon red hurt flash &amp; custom RGB tints via {@code overlay_color}
 *       driven by {@code kaizer:tint} directly from {@code ActiveModel.isMarkedHurt()}.</li>
 *   <li>Soft-reflects ModelEngine 4 API (zero compile-time dependency) and uses official Geyser
 *       2.12+ Custom Entity APIs (zero {@code GeyserUtils} dependency).</li>
 *   <li>Auto-yields if standalone {@code GeyserModelEngine} is installed, and gracefully lets
 *       {@code BedrockDisplayBridge} handle any non-compiled models &amp; furniture.</li>
 * </ul>
 */
final class BedrockModelBridge implements Listener {

    static final String NAMESPACE = "kaizer_meg";
    static final int MODEL_ID_MIN = 1_900_000_000;
    static final int SLOTS_PER_MODEL = 20_000;
    private static final double VIEW_RANGE_SQ = 64.0 * 64.0;
    private static final int IDX_FLAGS = 0;
    private static final int IDX_SILENT = 4;
    private static final int IDX_NO_GRAVITY = 5;
    private static final int BITMASK_BITS = 19;
    private static final int BITMASK_ALL = (1 << BITMASK_BITS) - 1; // 524,287 (< 1M for Geyser)

    /**
     * The proxy entity's UUID names its model, so KaizerExtension maps it by name and not by list position
     * (the two sides scan their own pack folders; when the lists differed a stand-in pig showed on Bedrock).
     * High 64 bits: {@link #modelHash}; low 64 bits: {@link #UUID_MARKER} + random. Keep in step with
     * KaizerExtension's {@code ModelEntityRegistrar}.
     */
    static final long UUID_MARKER = 0x4B5A4D47L; // "KZMG"

    /** FNV-1a 64 of {@code kaizer_meg:<model id>} (lower case) */
    static long modelHash(String modelId) {
        long h = 0xcbf29ce484222325L;
        for (byte b : (NAMESPACE + ":" + modelId.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8)) {
            h ^= (b & 0xff);
            h *= 0x100000001b3L;
        }
        return h;
    }

    static UUID proxyUuidFor(String modelId) {
        long low = (UUID_MARKER << 32) | (java.util.concurrent.ThreadLocalRandom.current().nextInt() & 0xFFFFFFFFL);
        return new UUID(modelHash(modelId), low);
    }

    static final class NativeModelSpec {
        final String modelId;
        final int slot;
        final List<String> animations;
        final List<String> bones;
        final int animWords;
        final int boneWords;
        final AtomicInteger nextSeq = new AtomicInteger(0);

        NativeModelSpec(String modelId, int slot, List<String> animations, List<String> bones) {
            this.modelId = modelId;
            this.slot = slot;
            this.animations = animations;
            this.bones = bones;
            this.animWords = Math.max(1, (animations.size() + BITMASK_BITS - 1) / BITMASK_BITS);
            int bw = bones.isEmpty() ? 0 : (bones.size() + BITMASK_BITS - 1) / BITMASK_BITS;
            this.boneWords = (this.animWords + bw + 1 <= 32) ? bw : 0;
        }

        int allocateProxyId() {
            int seq = Math.floorMod(nextSeq.getAndIncrement(), SLOTS_PER_MODEL);
            return MODEL_ID_MIN + (slot * SLOTS_PER_MODEL) + seq;
        }
    }

    private static final class ViewerSyncState {
        boolean propsReady;
        int retryTicks;
        int[] lastAnimWords;
        int[] lastBoneWords;
        int lastTint = -1;
        float lastScale = -1f;
    }

    private static final class TrackedModel {
        final String instanceKey;
        final NativeModelSpec spec;
        final Object modeledEntity;
        final Object activeModel;
        /** BetterModel {@code EntityTracker} (null for ModelEngine models) */
        final Object bmTracker;
        /** BetterModel {@code BaseEntity} of {@link #bmTracker} */
        final Object bmBase;
        final int proxyId;
        final UUID proxyUuid;
        final Map<UUID, ViewerSyncState> viewers = new ConcurrentHashMap<>();

        World lastWorld;
        double lastX, lastY, lastZ;
        float lastBodyYaw = Float.NaN;
        float lastHeadYaw = Float.NaN;
        float lastPitch = Float.NaN;
        boolean hasLoc;

        final int[] curAnimWords;
        final int[] curBoneWords;
        int curTint;
        float curScale = 1.0f;
        boolean bmBuiltInAnimated;

        TrackedModel(String instanceKey, NativeModelSpec spec, Object modeledEntity, Object activeModel) {
            this(instanceKey, spec, modeledEntity, activeModel, null, null);
        }

        TrackedModel(String instanceKey, NativeModelSpec spec, Object modeledEntity, Object activeModel,
                     Object bmTracker, Object bmBase) {
            this.instanceKey = instanceKey;
            this.spec = spec;
            this.modeledEntity = modeledEntity;
            this.activeModel = activeModel;
            this.bmTracker = bmTracker;
            this.bmBase = bmBase;
            this.proxyId = spec.allocateProxyId();
            this.proxyUuid = proxyUuidFor(spec.modelId);
            this.curAnimWords = new int[spec.animWords];
            this.curBoneWords = new int[spec.boneWords];
            Arrays.fill(this.curBoneWords, BITMASK_ALL);
        }
    }

    private final KaizerCorePlugin plugin;
    private volatile boolean started;
    private volatile boolean yieldedToGme;
    private volatile boolean modelEngineAvailable;
    private volatile boolean usedLocalGeyser;
    private volatile ScheduledTask tickTask;
    private long tickCounter;

    // modelId (lowercase) -> NativeModelSpec (deterministic sorted slots matching KaizerExtension)
    private final Map<String, NativeModelSpec> specsByModelId = new ConcurrentHashMap<>();
    // modelIds that have had at least one real ModeledEntity/ActiveModel tracked (excludes packet-only VFX)
    private final Set<String> liveNativeModelIds = ConcurrentHashMap.newKeySet();
    // instanceKey ("baseEntityId:modelId") -> TrackedModel
    private final Map<String, TrackedModel> activeModels = new ConcurrentHashMap<>();

    // Cached reflection handles for ModelEngine 4 API
    private Method mApiGetModeledEntity;
    private Method mModeledGetBase;
    private Method mModeledGetModels;
    private Method mModeledIsDestroyed;
    private Method mBaseGetEntityId;
    private Method mBaseGetLocation;
    private Method mBaseGetYBodyRot;
    private Method mBaseGetYHeadRot;
    private Method mBaseGetXHeadRot;
    private Method mBaseIsRemoved;
    private Method mActiveGetBlueprint;
    private Method mActiveGetAnimHandler;
    private Method mActiveGetBones;
    private Method mActiveIsMarkedHurt;
    private Method mActiveGetDamageTint;
    private Method mActiveGetDefaultTint;
    private Method mActiveGetScale;
    private Method mActiveIsDestroyed;
    private Method mActiveIsRemoved;
    private Method mBlueprintGetName;
    private Method mBlueprintGetAnimPriority;
    private Method mAnimHandlerGetAnims;
    private Method mAnimHandlerIsPlaying;
    private Method mAnimHandlerGetAnim;
    private Class<?> clsStateMachineHandler;
    private Method mAnimPropGetName;
    private Method mAnimPropIsEnded;
    private Method mAnimPropIsOverride;
    private Method mAnimPropGetPhase;
    private Method mAnimPropGetBpAnim;
    private Method mAnimPropContainsKf;
    private Method mBpAnimGetTimelines;
    private Object[] boneKeyframeChannels;
    private Method mBoneIsVisible;
    private Method mVecX, mVecY, mVecZ;
    private Method mAddEventGetTarget, mAddEventGetModel;
    private Method mRemoveEventGetTarget, mRemoveEventGetModel;

    // ModelEngine 4 hooked (reflection + events)
    private volatile boolean meHooked;
    // BetterModel 3.x hooked (reflection + model event bus)
    private volatile boolean bmHooked;
    // Cached reflection handles for BetterModel API (kr.toxicity.model.api)
    private Class<?> clsBmEntityTracker;
    private Method mBmTrackerName, mBmTrackerIsClosed, mBmTrackerBones, mBmTrackerScaler, mBmTrackerModifier;
    private Method mBmTrackerPlayerCount, mBmTrackerIsScheduled, mBmTrackerGetPipeline, mBmPipelineTick;
    private Method mBmTrackerAnimate;
    private Object[] bmBuiltInAnims;
    private Method mBmTrackerRemovePlayer, mBmScalerScale, mBmModifierDamageTint;
    private Method mBmEntityTrackerSource, mBmEntityTrackerTintValue;
    private Method mBmBaseId, mBmBaseDead, mBmBaseDamageTick, mBmBaseBodyYaw, mBmBaseHeadYaw, mBmBasePitch;
    private Method mBmBasePlatform, mBmPlatformUuid, mBmPlatformLocation;
    private Method mBmLocX, mBmLocY, mBmLocZ;
    private Method mBmBoneRunning, mBmRunningName;
    private Method mBmRegistries, mBmRegistryTrackers;
    private Method mBmAdaptPlayer, mBmOfflinePlayerUuid;
    private final List<Object> bmListeners = new ArrayList<>();
    // Java entity ids of BetterModel base mobs rendered natively: kept invisible (still hittable) for Bedrock,
    // because cancelling BetterModel's spawn for Bedrock also skips its own base-entity hiding.
    private final Set<Integer> bmBaseIds = ConcurrentHashMap.newKeySet();
    private com.github.retrooper.packetevents.event.PacketListenerCommon bmBaseListener;

    BedrockModelBridge(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        if (started || !CameraHook.available()) return;
        detectGeyserModelEngine();
        if (yieldedToGme) {
            plugin.getLogger().info("BedrockModelBridge detected GeyserModelEngine — yielding native model rendering.");
            return;
        }
        loadManifests();
        if (specsByModelId.isEmpty()) {
            return;
        }
        meHooked = initModelEngineReflection();
        bmHooked = initBetterModelReflection();
        if (!meHooked && !bmHooked) {
            return;
        }
        modelEngineAvailable = true;
        started = true;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        if (meHooked) registerModelEngineEvents();
        if (bmHooked) registerBetterModelEvents();
        tickTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, t -> tick(), 1L, 1L);
        List<String> sources = new ArrayList<>();
        if (meHooked) sources.add("ModelEngine");
        if (bmHooked) sources.add("BetterModel");
        plugin.getLogger().info("BedrockModelBridge active for " + String.join(" + ", sources) + " ("
                + specsByModelId.size() + " native 1-entity models: "
                + String.join(", ", new TreeMap<>(specsByModelId).keySet()) + ").");
    }

    void stop() {
        if (!started) return;
        started = false;
        for (Object l : bmListeners) {
            try {
                l.getClass().getMethod("unregister").invoke(l);
            } catch (Throwable ignored) {}
        }
        bmListeners.clear();
        if (bmBaseListener != null) {
            try {
                PacketEvents.getAPI().getEventManager().unregisterListener(bmBaseListener);
            } catch (Throwable ignored) {}
            bmBaseListener = null;
        }
        bmBaseIds.clear();
        if (tickTask != null) {
            try {
                tickTask.cancel();
            } catch (Throwable ignored) {}
            tickTask = null;
        }
        for (TrackedModel tm : activeModels.values()) {
            destroyForAll(tm);
        }
        activeModels.clear();
        if (usedLocalGeyser) {
            try { GeyserPropHook.clearCache(); } catch (Throwable ignored) {}
        }
    }

    boolean isActive() {
        return started && modelEngineAvailable && !yieldedToGme && !specsByModelId.isEmpty();
    }

    /** Returns true if {@code modelId} (lowercased blueprint name) is rendered natively as 1 Bedrock entity. */
    boolean isNativeModel(String modelId) {
        return isActive() && modelId != null && specsByModelId.containsKey(modelId.toLowerCase(Locale.ROOT));
    }

    /**
     * Fast check used by {@code BedrockDisplayBridge} to suppress Java {@code ITEM_DISPLAY} bones
     * whose {@code minecraft:item_model} belongs to a natively-rendered ModelEngine blueprint
     * (e.g. {@code modelengine:skeleton_boss/head} -> {@code skeleton_boss}).
     */
    boolean isSuppressedDisplayItemModel(String itemModel) {
        if (!isActive() || itemModel == null) return false;
        int colon = itemModel.indexOf(':');
        if (colon <= 0) return false;
        String ns = itemModel.substring(0, colon);
        if (!"modelengine".equalsIgnoreCase(ns) && !"bettermodel".equalsIgnoreCase(ns)) return false;
        String path = itemModel.substring(colon + 1);
        int slash = path.indexOf('/');
        String modelId = (slash > 0 ? path.substring(0, slash) : path).toLowerCase(Locale.ROOT);
        return liveNativeModelIds.contains(modelId);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID uuid = e.getPlayer().getUniqueId();
        for (TrackedModel tm : activeModels.values()) {
            tm.viewers.remove(uuid);
        }
    }

    /** KaizerProxy linked: the proxy's Geyser extensions are known now */
    void onProxyLinked() {
        detectGeyserModelEngine();
    }

    private void detectGeyserModelEngine() {
        yieldedToGme = false;
        for (String ext : ProxyLink.extensions()) {
            if (ext.contains("geysermodelengine")) {
                yieldedToGme = true;
                return;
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
                String name = String.valueOf(desc.getClass().getMethod("name").invoke(desc)).toLowerCase(Locale.ROOT);
                if (name.contains("geysermodelengine")) {
                    yieldedToGme = true;
                    return;
                }
            }
        } catch (Throwable ignored) {}
    }

    private void loadManifests() {
        specsByModelId.clear();
        TreeMap<String, List<String>[]> rawModels = new TreeMap<>();
        for (Path dir : PackDirs.all(plugin)) {
            scanPacksDir(dir, rawModels);
        }
        Path loose = plugin.getDataFolder().toPath().resolve("kaizer_models.json");
        if (Files.isRegularFile(loose)) {
            try {
                parseManifestJson(Files.readString(loose, StandardCharsets.UTF_8), rawModels);
            } catch (IOException ignored) {}
        }
        int slot = 0;
        for (Map.Entry<String, List<String>[]> entry : rawModels.entrySet()) {
            String id = entry.getKey();
            List<String>[] lists = entry.getValue();
            specsByModelId.put(id, new NativeModelSpec(id, slot++, lists[0], lists[1]));
        }
    }

    private static void scanPacksDir(Path dir, TreeMap<String, List<String>[]> out) {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return n.endsWith(".mcpack") || n.endsWith(".zip");
                    })
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
            for (Path file : files) {
                try (ZipFile zip = new ZipFile(file.toFile())) {
                    ZipEntry entry = zip.getEntry("kaizer_models.json");
                    if (entry != null) {
                        try (InputStream in = zip.getInputStream(entry)) {
                            parseManifestJson(new String(in.readAllBytes(), StandardCharsets.UTF_8), out);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (IOException ignored) {}
    }

    private static final Pattern QUOTED_STR = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");

    @SuppressWarnings("unchecked")
    private static void parseManifestJson(String json, TreeMap<String, List<String>[]> out) {
        if (json == null || json.isBlank()) return;
        int modelsIdx = json.indexOf("\"models\"");
        if (modelsIdx < 0) return;
        int objStart = json.indexOf('{', modelsIdx + 8);
        if (objStart < 0) return;
        int objEnd = findMatchingBrace(json, objStart);
        if (objEnd < 0) return;

        String body = json.substring(objStart + 1, objEnd);
        int i = 0;
        while (i < body.length()) {
            int q1 = body.indexOf('"', i);
            if (q1 < 0) break;
            int q2 = body.indexOf('"', q1 + 1);
            if (q2 < 0) break;
            String key = body.substring(q1 + 1, q2).trim().toLowerCase(Locale.ROOT);
            int colon = body.indexOf(':', q2 + 1);
            if (colon < 0) break;
            int innerStart = body.indexOf('{', colon + 1);
            if (innerStart < 0) break;
            int innerEnd = findMatchingBrace(body, innerStart);
            if (innerEnd < 0) break;
            String inner = body.substring(innerStart + 1, innerEnd);

            List<String> anims = parseStringArray(inner, "\"animations\"");
            List<String> bones = parseStringArray(inner, "\"bones\"");
            if (!key.isEmpty()) {
                out.put(key, new List[]{anims, bones});
            }
            i = innerEnd + 1;
        }
    }

    private static int findMatchingBrace(String s, int openIdx) {
        int depth = 0;
        boolean inStr = false;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' && (i == 0 || s.charAt(i - 1) != '\\')) {
                inStr = !inStr;
            } else if (!inStr) {
                if (c == '{') depth++;
                else if (c == '}') {
                    depth--;
                    if (depth == 0) return i;
                }
            }
        }
        return -1;
    }

    private static List<String> parseStringArray(String block, String fieldName) {
        List<String> res = new ArrayList<>();
        int idx = block.indexOf(fieldName);
        if (idx < 0) return res;
        int arrStart = block.indexOf('[', idx + fieldName.length());
        if (arrStart < 0) return res;
        int arrEnd = block.indexOf(']', arrStart + 1);
        if (arrEnd < 0) return res;
        String slice = block.substring(arrStart + 1, arrEnd);
        Matcher m = QUOTED_STR.matcher(slice);
        while (m.find()) {
            res.add(m.group(1));
        }
        return res;
    }

    private boolean initModelEngineReflection() {
        if (Bukkit.getPluginManager().getPlugin("ModelEngine") == null) return false;
        try {
            Class<?> apiCls = Class.forName("com.ticxo.modelengine.api.ModelEngineAPI");
            Class<?> modeledCls = Class.forName("com.ticxo.modelengine.api.model.ModeledEntity");
            Class<?> baseCls = Class.forName("com.ticxo.modelengine.api.entity.BaseEntity");
            Class<?> activeCls = Class.forName("com.ticxo.modelengine.api.model.ActiveModel");
            Class<?> bpCls = Class.forName("com.ticxo.modelengine.api.generator.blueprint.ModelBlueprint");
            Class<?> animHCls = Class.forName("com.ticxo.modelengine.api.animation.handler.AnimationHandler");
            Class<?> animPCls = Class.forName("com.ticxo.modelengine.api.animation.property.IAnimationProperty");
            Class<?> boneCls = Class.forName("com.ticxo.modelengine.api.model.bone.ModelBone");

            mApiGetModeledEntity = apiCls.getMethod("getModeledEntity", Entity.class);
            mModeledGetBase = modeledCls.getMethod("getBase");
            mModeledGetModels = modeledCls.getMethod("getModels");
            mModeledIsDestroyed = modeledCls.getMethod("isDestroyed");
            mBaseGetEntityId = baseCls.getMethod("getEntityId");
            mBaseGetLocation = baseCls.getMethod("getLocation");
            mBaseGetYBodyRot = baseCls.getMethod("getYBodyRot");
            mBaseGetYHeadRot = baseCls.getMethod("getYHeadRot");
            mBaseGetXHeadRot = baseCls.getMethod("getXHeadRot");
            mBaseIsRemoved = baseCls.getMethod("isRemoved");
            mActiveGetBlueprint = activeCls.getMethod("getBlueprint");
            mActiveGetAnimHandler = activeCls.getMethod("getAnimationHandler");
            mActiveGetBones = activeCls.getMethod("getBones");
            mActiveIsMarkedHurt = activeCls.getMethod("isMarkedHurt");
            mActiveGetDamageTint = activeCls.getMethod("getDamageTint");
            mActiveGetDefaultTint = activeCls.getMethod("getDefaultTint");
            mActiveGetScale = activeCls.getMethod("getScale");
            mActiveIsDestroyed = activeCls.getMethod("isDestroyed");
            mActiveIsRemoved = activeCls.getMethod("isRemoved");
            mBlueprintGetName = bpCls.getMethod("getName");
            mAnimHandlerGetAnims = animHCls.getMethod("getAnimations");
            mAnimPropGetName = animPCls.getMethod("getName");
            mAnimPropIsEnded = animPCls.getMethod("isEnded");
            mAnimPropIsOverride = animPCls.getMethod("isOverride");
            mAnimPropGetPhase = animPCls.getMethod("getPhase");
            mBoneIsVisible = boneCls.getMethod("isVisible");

            // Optional priority/channel-overlap reflection (matches GeyserModelEngine shownAnimations)
            try {
                mBlueprintGetAnimPriority = bpCls.getMethod("getAnimationDescendingPriority");
                mAnimHandlerIsPlaying = animHCls.getMethod("isPlayingAnimation", String.class);
                mAnimHandlerGetAnim = animHCls.getMethod("getAnimation", String.class);
                clsStateMachineHandler = Class.forName("com.ticxo.modelengine.api.animation.handler.IStateMachineHandler");
                mAnimPropGetBpAnim = animPCls.getMethod("getBlueprintAnimation");
                Class<?> kfTypeCls = Class.forName("com.ticxo.modelengine.api.animation.keyframe.KeyframeType");
                mAnimPropContainsKf = animPCls.getMethod("containsKeyframe", kfTypeCls, UUID.class);
                Class<?> bpAnimCls = Class.forName("com.ticxo.modelengine.api.animation.BlueprintAnimation");
                mBpAnimGetTimelines = bpAnimCls.getMethod("getTimelines");
                Class<?> kfTypesCls = Class.forName("com.ticxo.modelengine.api.animation.keyframe.KeyframeTypes");
                boneKeyframeChannels = new Object[]{
                        kfTypesCls.getField("POSITION").get(null),
                        kfTypesCls.getField("ROTATION").get(null),
                        kfTypesCls.getField("SCALE").get(null)
                };
            } catch (Throwable ignored) {}

            Class<?> vecCls = mActiveGetScale.getReturnType();
            mVecX = vecCls.getMethod("x");
            mVecY = vecCls.getMethod("y");
            mVecZ = vecCls.getMethod("z");
            return true;
        } catch (Throwable t) {
            plugin.getLogger().warning("BedrockModelBridge could not hook ModelEngine 4 API: " + t.getMessage());
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private void registerModelEngineEvents() {
        try {
            Class<? extends Event> addCls = (Class<? extends Event>) Class.forName("com.ticxo.modelengine.api.events.AddModelEvent");
            Class<? extends Event> remCls = (Class<? extends Event>) Class.forName("com.ticxo.modelengine.api.events.RemoveModelEvent");
            mAddEventGetTarget = addCls.getMethod("getTarget");
            mAddEventGetModel = addCls.getMethod("getModel");
            mRemoveEventGetTarget = remCls.getMethod("getTarget");
            mRemoveEventGetModel = remCls.getMethod("getModel");

            Bukkit.getPluginManager().registerEvent(addCls, this, EventPriority.MONITOR, (l, ev) -> {
                if (!started) return;
                try {
                    Object target = mAddEventGetTarget.invoke(ev);
                    Object model = mAddEventGetModel.invoke(ev);
                    trackActiveModel(target, model);
                } catch (Throwable ignored) {}
            }, plugin, true);

            Bukkit.getPluginManager().registerEvent(remCls, this, EventPriority.MONITOR, (l, ev) -> {
                if (!started) return;
                try {
                    Object target = mRemoveEventGetTarget.invoke(ev);
                    Object model = mRemoveEventGetModel.invoke(ev);
                    untrackActiveModel(target, model);
                } catch (Throwable ignored) {}
            }, plugin, true);
        } catch (Throwable t) {
            plugin.getLogger().warning("BedrockModelBridge event registration fallback (polling only): " + t.getMessage());
        }
    }

    // ------------------------------------------------------------------------------------------------
    // BetterModel 3.x (kr.toxicity.model.api) — soft reflection, zero compile-time dependency
    // ------------------------------------------------------------------------------------------------

    private boolean initBetterModelReflection() {
        if (Bukkit.getPluginManager().getPlugin("BetterModel") == null) return false;
        try {
            Class<?> trackerCls = Class.forName("kr.toxicity.model.api.tracker.Tracker");
            clsBmEntityTracker = Class.forName("kr.toxicity.model.api.tracker.EntityTracker");
            Class<?> registryCls = Class.forName("kr.toxicity.model.api.tracker.EntityTrackerRegistry");
            Class<?> baseCls = Class.forName("kr.toxicity.model.api.entity.BaseEntity");
            Class<?> platEntCls = Class.forName("kr.toxicity.model.api.platform.PlatformEntity");
            Class<?> platLocCls = Class.forName("kr.toxicity.model.api.platform.PlatformLocation");
            Class<?> boneCls = Class.forName("kr.toxicity.model.api.bone.RenderedBone");
            Class<?> runningCls = Class.forName("kr.toxicity.model.api.animation.RunningAnimation");
            Class<?> scalerCls = Class.forName("kr.toxicity.model.api.tracker.ModelScaler");
            Class<?> modifierCls = Class.forName("kr.toxicity.model.api.tracker.TrackerModifier");
            Class<?> platPlayerCls = Class.forName("kr.toxicity.model.api.platform.PlatformPlayer");
            Class<?> offlineCls = Class.forName("kr.toxicity.model.api.platform.PlatformOfflinePlayer");
            Class<?> adapterCls = Class.forName("kr.toxicity.model.api.bukkit.platform.BukkitAdapter");

            mBmTrackerName = trackerCls.getMethod("name");
            mBmTrackerIsClosed = trackerCls.getMethod("isClosed");
            mBmTrackerBones = trackerCls.getMethod("bones");
            mBmTrackerScaler = trackerCls.getMethod("scaler");
            mBmTrackerModifier = trackerCls.getMethod("modifier");
            mBmTrackerRemovePlayer = trackerCls.getMethod("remove", platPlayerCls);
            mBmScalerScale = scalerCls.getMethod("scale", trackerCls);
            mBmModifierDamageTint = modifierCls.getMethod("damageTint");
            mBmEntityTrackerSource = clsBmEntityTracker.getMethod("sourceEntity");
            mBmEntityTrackerTintValue = clsBmEntityTracker.getMethod("damageTintValue");
            mBmBaseId = baseCls.getMethod("id");
            mBmBaseDead = baseCls.getMethod("dead");
            mBmBaseDamageTick = baseCls.getMethod("damageTick");
            mBmBaseBodyYaw = baseCls.getMethod("bodyYaw");
            mBmBaseHeadYaw = baseCls.getMethod("headYaw");
            mBmBasePitch = baseCls.getMethod("pitch");
            mBmBasePlatform = baseCls.getMethod("platform");
            mBmPlatformUuid = platEntCls.getMethod("uuid");
            mBmPlatformLocation = platEntCls.getMethod("location");
            mBmLocX = platLocCls.getMethod("x");
            mBmLocY = platLocCls.getMethod("y");
            mBmLocZ = platLocCls.getMethod("z");
            mBmBoneRunning = boneCls.getMethod("runningAnimation");
            mBmRunningName = runningCls.getMethod("name");
            mBmRegistries = registryCls.getMethod("registries");
            mBmRegistryTrackers = registryCls.getMethod("trackers");
            mBmAdaptPlayer = adapterCls.getMethod("adapt", Player.class);
            mBmOfflinePlayerUuid = offlineCls.getMethod("uuid");
            try {
                Class<?> pipelineCls = Class.forName("kr.toxicity.model.api.data.renderer.RenderPipeline");
                mBmTrackerPlayerCount = trackerCls.getMethod("playerCount");
                mBmTrackerIsScheduled = trackerCls.getMethod("isScheduled");
                mBmTrackerGetPipeline = trackerCls.getMethod("getPipeline");
                mBmPipelineTick = pipelineCls.getMethod("tick");
            } catch (Throwable ignored) {}
            try {
                Class<?> taCls = Class.forName("kr.toxicity.model.api.tracker.TrackerAnimation");
                Class<?> builtInCls = Class.forName("kr.toxicity.model.api.tracker.TrackerBuiltInAnimation");
                mBmTrackerAnimate = trackerCls.getMethod("animate", taCls);
                List<Object> list = new ArrayList<>();
                for (String f : List.of("IDLE", "WALK", "IDLE_FLY", "WALK_FLY", "SPAWN")) {
                    try {
                        Object v = builtInCls.getField(f).get(null);
                        if (v != null) list.add(v);
                    } catch (Throwable ignored) {}
                }
                bmBuiltInAnims = list.toArray();
            } catch (Throwable ignored) {}
            return true;
        } catch (Throwable t) {
            plugin.getLogger().warning("BedrockModelBridge could not hook BetterModel API: " + t);
            return false;
        }
    }

    /**
     * Subscribes to BetterModel's own event bus (its events are not Bukkit events):
     * tracker create/close to follow models, and spawn/show to stop BetterModel from sending its
     * per-bone ITEM_DISPLAY packets to Bedrock players for models KaizerCore renders natively.
     */
    private void registerBetterModelEvents() {
        try {
            Class<?> bmBukkit = Class.forName("kr.toxicity.model.api.bukkit.BetterModelBukkit");
            Object platform = bmBukkit.getMethod("platform").invoke(null);
            Object bus = null;
            for (Method m : platform.getClass().getMethods()) {
                if (m.getName().equals("eventBus") && m.getParameterCount() == 0
                        && m.getReturnType().getName().equals("kr.toxicity.model.api.bukkit.BukkitModelEventBus")) {
                    bus = m.invoke(platform);
                    break;
                }
            }
            if (bus == null) bus = bmBukkit.getMethod("eventBus").invoke(platform);
            Class<?> busCls = Class.forName("kr.toxicity.model.api.bukkit.BukkitModelEventBus");
            Method subscribe = busCls.getMethod("subscribe", org.bukkit.plugin.Plugin.class, Class.class,
                    java.util.function.Consumer.class);

            Class<?> createCls = Class.forName("kr.toxicity.model.api.event.CreateEntityTrackerEvent");
            Class<?> closeCls = Class.forName("kr.toxicity.model.api.event.CloseTrackerEvent");
            Class<?> spawnCls = Class.forName("kr.toxicity.model.api.event.ModelSpawnAtPlayerEvent");
            Class<?> showCls = Class.forName("kr.toxicity.model.api.event.PlayerShowTrackerEvent");
            Class<?> cancellableCls = Class.forName("kr.toxicity.model.api.event.CancellableEvent");
            Method createTracker = createCls.getMethod("tracker");
            Method closeTracker = closeCls.getMethod("tracker");
            Method spawnTracker = spawnCls.getMethod("getTracker");
            Method spawnPlayer = spawnCls.getMethod("getPlayer");
            Method showTracker = showCls.getMethod("getTracker");
            Method showPlayer = showCls.getMethod("getPlayer");
            Method setCancelled = cancellableCls.getMethod("setCancelled", boolean.class);

            java.util.function.Consumer<Object> onCreate = ev -> {
                if (!started) return;
                try {
                    trackBetterModel(createTracker.invoke(ev));
                } catch (Throwable ignored) {}
            };
            java.util.function.Consumer<Object> onClose = ev -> {
                if (!started) return;
                try {
                    untrackBetterModel(closeTracker.invoke(ev));
                } catch (Throwable ignored) {}
            };
            java.util.function.Consumer<Object> onSpawn = ev -> {
                if (!started) return;
                try {
                    if (shouldHideFromPlayer(spawnTracker.invoke(ev), spawnPlayer.invoke(ev))) {
                        setCancelled.invoke(ev, true);
                    }
                } catch (Throwable ignored) {}
            };
            java.util.function.Consumer<Object> onShow = ev -> {
                if (!started) return;
                try {
                    if (shouldHideFromPlayer(showTracker.invoke(ev), showPlayer.invoke(ev))) {
                        setCancelled.invoke(ev, true);
                    }
                } catch (Throwable ignored) {}
            };
            bmListeners.add(subscribe.invoke(bus, plugin, createCls, onCreate));
            bmListeners.add(subscribe.invoke(bus, plugin, closeCls, onClose));
            bmListeners.add(subscribe.invoke(bus, plugin, spawnCls, onSpawn));
            bmListeners.add(subscribe.invoke(bus, plugin, showCls, onShow));
            registerBaseInvisibilityListener();

            // Models created before KaizerCore started (reload / late start)
            discoverBetterModelTrackers(true);
        } catch (Throwable t) {
            plugin.getLogger().warning("BedrockModelBridge BetterModel events unavailable (polling only): " + t);
        }
    }

    /** Forces the invisible flag on BetterModel base mobs in entity metadata sent to Bedrock players. */
    private void registerBaseInvisibilityListener() {
        bmBaseListener = new com.github.retrooper.packetevents.event.PacketListenerAbstract(
                com.github.retrooper.packetevents.event.PacketListenerPriority.HIGH) {
            @Override
            public void onPacketSend(com.github.retrooper.packetevents.event.PacketSendEvent event) {
                if (!started || bmBaseIds.isEmpty()) return;
                if (event.getPacketType() != com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.ENTITY_METADATA) return;
                User user = event.getUser();
                if (user == null || user.getUUID() == null || !plugin.isBedrock(user.getUUID())) return;
                try {
                    WrapperPlayServerEntityMetadata w = new WrapperPlayServerEntityMetadata(event);
                    if (!bmBaseIds.contains(w.getEntityId())) return;
                    boolean changed = false;
                    for (EntityData<?> d : w.getEntityMetadata()) {
                        if (d.getIndex() == IDX_FLAGS && d.getValue() instanceof Byte b && (b & 0x20) == 0) {
                            @SuppressWarnings("unchecked")
                            EntityData<Byte> flags = (EntityData<Byte>) d;
                            flags.setValue((byte) (b | 0x20));
                            changed = true;
                        }
                    }
                    if (changed) {
                        w.setEntityMetadata(w.getEntityMetadata());
                        event.markForReEncode(true);
                    }
                } catch (Throwable ignored) {}
            }
        };
        PacketEvents.getAPI().getEventManager().registerListener(bmBaseListener);
    }

    /** Sends the base mob's flags with the invisible bit to one Bedrock viewer (hitbox stays). */
    private void sendBaseInvisible(TrackedModel tm, Player viewer) {
        try {
            int baseId = ((Number) mBmBaseId.invoke(tm.bmBase)).intValue();
            bmBaseIds.add(baseId);
            Object platform = mBmBasePlatform.invoke(tm.bmBase);
            UUID uuid = platform != null ? (UUID) mBmPlatformUuid.invoke(platform) : null;
            Entity ent = uuid != null ? Bukkit.getEntity(uuid) : null;
            byte flags = 0x20;
            if (ent != null) {
                if (ent.getFireTicks() > 0) flags |= 0x01;
                if (ent.isGlowing()) flags |= 0x40;
            }
            User user = PacketEvents.getAPI().getPlayerManager().getUser(viewer);
            if (user == null) return;
            user.sendPacketSilently(new WrapperPlayServerEntityMetadata(baseId, List.of(
                    new EntityData<>(IDX_FLAGS, EntityDataTypes.BYTE, flags))));
        } catch (Throwable ignored) {}
    }

    /** True for a Bedrock player and a model that J2B compiled into a native {@code kaizer_meg:*} entity. */
    private boolean shouldHideFromPlayer(Object tracker, Object platformPlayer) {
        if (tracker == null || platformPlayer == null || !clsBmEntityTracker.isInstance(tracker)) return false;
        try {
            UUID uuid = (UUID) mBmOfflinePlayerUuid.invoke(platformPlayer);
            if (uuid == null || !plugin.isBedrock(uuid)) return false;
            String modelId = String.valueOf(mBmTrackerName.invoke(tracker)).toLowerCase(Locale.ROOT);
            return specsByModelId.containsKey(modelId);
        } catch (Throwable t) {
            return false;
        }
    }

    private void trackBetterModel(Object tracker) {
        if (tracker == null || !clsBmEntityTracker.isInstance(tracker)) return;
        try {
            String modelId = String.valueOf(mBmTrackerName.invoke(tracker)).toLowerCase(Locale.ROOT);
            NativeModelSpec spec = specsByModelId.get(modelId);
            if (spec == null) return;
            Object base = mBmEntityTrackerSource.invoke(tracker);
            if (base == null) return;
            int baseId = ((Number) mBmBaseId.invoke(base)).intValue();
            String key = baseId + ":" + modelId;
            liveNativeModelIds.add(modelId);
            bmBaseIds.add(baseId);
            activeModels.computeIfAbsent(key, k -> new TrackedModel(k, spec, null, null, tracker, base));
        } catch (Throwable ignored) {}
    }

    private void untrackBetterModel(Object tracker) {
        if (tracker == null) return;
        for (Map.Entry<String, TrackedModel> e : activeModels.entrySet()) {
            if (e.getValue().bmTracker == tracker) {
                activeModels.remove(e.getKey());
                destroyForAll(e.getValue());
                try {
                    bmBaseIds.remove(((Number) mBmBaseId.invoke(e.getValue().bmBase)).intValue());
                } catch (Throwable ignored) {}
            }
        }
    }

    /**
     * Picks up trackers that already exist. With {@code hideFromBedrock}, also despawns BetterModel's
     * displays already sent to online Bedrock players (from before KaizerCore hooked in).
     */
    private void discoverBetterModelTrackers(boolean hideFromBedrock) {
        try {
            Object regs = mBmRegistries.invoke(null);
            if (!(regs instanceof Iterable<?> registries)) return;
            for (Object reg : registries) {
                Object trackers = mBmRegistryTrackers.invoke(reg);
                if (!(trackers instanceof Iterable<?> list)) continue;
                for (Object tracker : list) {
                    trackBetterModel(tracker);
                    if (!hideFromBedrock) continue;
                    for (Player p : Bukkit.getOnlinePlayers()) {
                        if (!plugin.isBedrock(p.getUniqueId())) continue;
                        Object pp = mBmAdaptPlayer.invoke(null, p);
                        if (shouldHideFromPlayer(tracker, pp)) {
                            mBmTrackerRemovePlayer.invoke(tracker, pp);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private boolean isBetterModelDead(TrackedModel tm) {
        try {
            if (Boolean.TRUE.equals(mBmTrackerIsClosed.invoke(tm.bmTracker))) return true;
            return Boolean.TRUE.equals(mBmBaseDead.invoke(tm.bmBase));
        } catch (Throwable t) {
            return true;
        }
    }

    /** World, position and rotations of a BetterModel base entity (null if it is gone). */
    private Location betterModelLocation(TrackedModel tm) throws Exception {
        Object platform = mBmBasePlatform.invoke(tm.bmBase);
        if (platform == null) return null;
        UUID uuid = (UUID) mBmPlatformUuid.invoke(platform);
        Entity ent = uuid != null ? Bukkit.getEntity(uuid) : null;
        if (ent == null || !ent.isValid()) return null;
        Location loc = ent.getLocation();
        Object ploc = mBmPlatformLocation.invoke(platform);
        if (ploc != null) {
            loc.setX(((Number) mBmLocX.invoke(ploc)).doubleValue());
            loc.setY(((Number) mBmLocY.invoke(ploc)).doubleValue());
            loc.setZ(((Number) mBmLocZ.invoke(ploc)).doubleValue());
        }
        return loc;
    }

    private void computeBetterModelState(TrackedModel tm) {
        // BetterModel shuts down its tracker loop when playerCount() == 0 (all viewers are Bedrock
        // players whose BetterModel displays we hid). Tick RenderPipeline's bone AnimationStateHandlers
        // directly (pure state advance, sends no packets) so idle/walk/attack resolve for Bedrock-only viewers.
        if (mBmTrackerPlayerCount != null && mBmTrackerIsScheduled != null
                && mBmTrackerGetPipeline != null && mBmPipelineTick != null) {
            try {
                int javaViewers = ((Number) mBmTrackerPlayerCount.invoke(tm.bmTracker)).intValue();
                boolean scheduled = Boolean.TRUE.equals(mBmTrackerIsScheduled.invoke(tm.bmTracker));
                if (javaViewers == 0 && !scheduled) {
                    if (!tm.bmBuiltInAnimated && mBmTrackerAnimate != null && bmBuiltInAnims != null) {
                        tm.bmBuiltInAnimated = true;
                        for (Object anim : bmBuiltInAnims) {
                            try {
                                mBmTrackerAnimate.invoke(tm.bmTracker, anim);
                            } catch (Throwable ignored) {}
                        }
                    }
                    Object pipeline = mBmTrackerGetPipeline.invoke(tm.bmTracker);
                    if (pipeline != null) {
                        mBmPipelineTick.invoke(pipeline);
                    }
                } else {
                    tm.bmBuiltInAnimated = true;
                }
            } catch (Throwable ignored) {}
        }

        // Animations: BetterModel resolves priority per bone, so the union of every bone's running animation
        // is exactly what is visible (no idle+walk stacking).
        Arrays.fill(tm.curAnimWords, 0);
        try {
            Object bonesObj = mBmTrackerBones.invoke(tm.bmTracker);
            if (bonesObj instanceof Iterable<?> bones) {
                Set<String> playing = new HashSet<>();
                for (Object bone : bones) {
                    Object ra = mBmBoneRunning.invoke(bone);
                    if (ra == null) continue;
                    Object name = mBmRunningName.invoke(ra);
                    if (name != null) {
                        playing.add(String.valueOf(name).trim().toLowerCase(Locale.ROOT).replace(' ', '_'));
                    }
                }
                List<String> specAnims = tm.spec.animations;
                for (int i = 0; i < specAnims.size(); i++) {
                    if (playing.contains(specAnims.get(i))) {
                        tm.curAnimWords[i / BITMASK_BITS] |= (1 << (i % BITMASK_BITS));
                    }
                }
            }
        } catch (Throwable ignored) {}

        // BetterModel keeps every bone visible unless a plugin swaps items: show all
        if (tm.spec.boneWords > 0) Arrays.fill(tm.curBoneWords, BITMASK_ALL);

        // Hurt red flash: entity hurt ticks + the tracker's damage tint colour (if damage tint is enabled)
        try {
            boolean tintOn = Boolean.TRUE.equals(mBmModifierDamageTint.invoke(mBmTrackerModifier.invoke(tm.bmTracker)));
            boolean hurt = tintOn && ((Number) mBmBaseDamageTick.invoke(tm.bmBase)).floatValue() > 0f;
            int packed = 0;
            if (hurt) {
                int rgb = ((Number) mBmEntityTrackerTintValue.invoke(tm.bmTracker)).intValue() & 0xFFFFFF;
                packed = BedrockDisplayBridge.packTint(rgb);
                if (packed == 0) packed = BedrockDisplayBridge.packTint(0xFF6666);
            }
            tm.curTint = packed;
        } catch (Throwable ignored) {
            tm.curTint = 0;
        }

        // Model scale
        try {
            Object scaler = mBmTrackerScaler.invoke(tm.bmTracker);
            if (scaler != null) {
                float s = ((Number) mBmScalerScale.invoke(scaler, tm.bmTracker)).floatValue();
                tm.curScale = Math.max(0.05f, Math.min(16.0f, s));
            }
        } catch (Throwable ignored) {}
    }

    private void trackActiveModel(Object modeledEntity, Object activeModel) {
        if (modeledEntity == null || activeModel == null) return;
        try {
            Object bp = mActiveGetBlueprint.invoke(activeModel);
            if (bp == null) return;
            String modelId = String.valueOf(mBlueprintGetName.invoke(bp)).toLowerCase(Locale.ROOT);
            NativeModelSpec spec = specsByModelId.get(modelId);
            if (spec == null) return;
            Object base = mModeledGetBase.invoke(modeledEntity);
            if (base == null) return;
            int baseId = ((Number) mBaseGetEntityId.invoke(base)).intValue();
            String key = baseId + ":" + modelId;
            liveNativeModelIds.add(modelId);
            activeModels.computeIfAbsent(key, k -> new TrackedModel(k, spec, modeledEntity, activeModel));
        } catch (Throwable ignored) {}
    }

    private void untrackActiveModel(Object modeledEntity, Object activeModel) {
        if (modeledEntity == null || activeModel == null) return;
        try {
            Object bp = mActiveGetBlueprint.invoke(activeModel);
            Object base = mModeledGetBase.invoke(modeledEntity);
            if (bp == null || base == null) return;
            String modelId = String.valueOf(mBlueprintGetName.invoke(bp)).toLowerCase(Locale.ROOT);
            int baseId = ((Number) mBaseGetEntityId.invoke(base)).intValue();
            TrackedModel removed = activeModels.remove(baseId + ":" + modelId);
            if (removed != null) {
                destroyForAll(removed);
            }
        } catch (Throwable ignored) {}
    }

    private void discoverNearbyModeledEntities(List<Player> bedrockPlayers) {
        if (bedrockPlayers.isEmpty()) return;
        Set<Integer> checked = new HashSet<>();
        for (Player p : bedrockPlayers) {
            try {
                for (Entity ent : p.getNearbyEntities(56.0, 56.0, 56.0)) {
                    if (!checked.add(ent.getEntityId())) continue;
                    Object me = mApiGetModeledEntity.invoke(null, ent);
                    if (me == null) continue;
                    if (Boolean.TRUE.equals(mModeledIsDestroyed.invoke(me))) continue;
                    Object modelsObj = mModeledGetModels.invoke(me);
                    if (modelsObj instanceof Map<?, ?> models) {
                        for (Object am : models.values()) {
                            trackActiveModel(me, am);
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private void tick() {
        if (!started) return;
        tickCounter++;

        List<Player> bedrockPlayers = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (plugin.isBedrock(p.getUniqueId())) {
                bedrockPlayers.add(p);
            }
        }

        // Periodically discover any modeled entities spawned before join/reload
        if ((tickCounter % 10L) == 1L && !bedrockPlayers.isEmpty()) {
            if (meHooked) discoverNearbyModeledEntities(bedrockPlayers);
            if (bmHooked) discoverBetterModelTrackers(false);
        }

        if (activeModels.isEmpty()) return;

        boolean localGeyser = Bukkit.getPluginManager().isPluginEnabled("Geyser-Spigot");

        for (Map.Entry<String, TrackedModel> entry : activeModels.entrySet()) {
            TrackedModel tm = entry.getValue();
            try {
                if (isModelDead(tm)) {
                    activeModels.remove(entry.getKey());
                    destroyForAll(tm);
                    if (tm.bmTracker != null) {
                        try {
                            bmBaseIds.remove(((Number) mBmBaseId.invoke(tm.bmBase)).intValue());
                        } catch (Throwable ignored) {}
                    }
                    continue;
                }
                if (bedrockPlayers.isEmpty()) {
                    if (!tm.viewers.isEmpty()) destroyForAll(tm);
                    continue;
                }
                syncModelTick(tm, bedrockPlayers, localGeyser);
            } catch (Throwable ignored) {}
        }
    }

    private boolean isModelDead(TrackedModel tm) {
        if (tm.bmTracker != null) return isBetterModelDead(tm);
        try {
            if (Boolean.TRUE.equals(mModeledIsDestroyed.invoke(tm.modeledEntity))) return true;
            if (Boolean.TRUE.equals(mActiveIsDestroyed.invoke(tm.activeModel))) return true;
            if (Boolean.TRUE.equals(mActiveIsRemoved.invoke(tm.activeModel))) return true;
            Object base = mModeledGetBase.invoke(tm.modeledEntity);
            if (base == null || Boolean.TRUE.equals(mBaseIsRemoved.invoke(base))) return true;
            return false;
        } catch (Throwable t) {
            return true;
        }
    }

    private void syncModelTick(TrackedModel tm, List<Player> bedrockPlayers, boolean localGeyser) throws Exception {
        Location loc;
        float bodyYaw, headYaw, pitch;
        if (tm.bmTracker != null) {
            loc = betterModelLocation(tm);
            if (loc == null || loc.getWorld() == null) return;
            bodyYaw = ((Number) mBmBaseBodyYaw.invoke(tm.bmBase)).floatValue();
            headYaw = ((Number) mBmBaseHeadYaw.invoke(tm.bmBase)).floatValue();
            pitch = ((Number) mBmBasePitch.invoke(tm.bmBase)).floatValue();
        } else {
            Object base = mModeledGetBase.invoke(tm.modeledEntity);
            loc = (Location) mBaseGetLocation.invoke(base);
            if (loc == null || loc.getWorld() == null) return;
            bodyYaw = ((Number) mBaseGetYBodyRot.invoke(base)).floatValue();
            headYaw = ((Number) mBaseGetYHeadRot.invoke(base)).floatValue();
            pitch = ((Number) mBaseGetXHeadRot.invoke(base)).floatValue();
        }

        World world = loc.getWorld();
        double x = loc.getX();
        double y = loc.getY();
        double z = loc.getZ();

        boolean moved = !tm.hasLoc || tm.lastWorld != world
                || sq(x - tm.lastX) + sq(y - tm.lastY) + sq(z - tm.lastZ) > 1e-5
                || Math.abs(bodyYaw - tm.lastBodyYaw) > 0.5f
                || Math.abs(pitch - tm.lastPitch) > 0.5f;
        boolean headMoved = !tm.hasLoc || Math.abs(headYaw - tm.lastHeadYaw) > 0.5f;

        tm.lastWorld = world;
        tm.lastX = x;
        tm.lastY = y;
        tm.lastZ = z;
        tm.lastBodyYaw = bodyYaw;
        tm.lastHeadYaw = headYaw;
        tm.lastPitch = pitch;
        tm.hasLoc = true;

        // 1. Update viewer set (spawn for newly in-range Bedrock viewers, despawn for out-of-range)
        Set<UUID> inRange = new HashSet<>();
        for (Player p : bedrockPlayers) {
            if (p.getWorld() != world) continue;
            Location pl = p.getLocation();
            if (sq(pl.getX() - x) + sq(pl.getY() - y) + sq(pl.getZ() - z) <= VIEW_RANGE_SQ) {
                UUID uid = p.getUniqueId();
                inRange.add(uid);
                if (!tm.viewers.containsKey(uid)) {
                    spawnForViewer(tm, p, x, y, z, bodyYaw, headYaw, pitch);
                    if (tm.bmTracker != null) sendBaseInvisible(tm, p);
                    tm.viewers.put(uid, new ViewerSyncState());
                } else if (moved || headMoved) {
                    moveForViewer(tm, p, x, y, z, bodyYaw, headYaw, pitch, moved, headMoved);
                }
            }
        }
        for (UUID oldUid : List.copyOf(tm.viewers.keySet())) {
            if (!inRange.contains(oldUid)) {
                tm.viewers.remove(oldUid);
                Player p = Bukkit.getPlayer(oldUid);
                if (p != null && p.isOnline()) {
                    destroyForViewer(tm, p);
                }
            }
        }
        if (tm.viewers.isEmpty()) return;
        boolean viaProxy = !localGeyser && ProxyLink.active();
        if (!localGeyser && !viaProxy) return;

        // 2. Compute live animations, bone visibility, hurt/tint, and scale ONCE per model per tick
        computeModelState(tm);

        // 3. Push delta MoLang properties to each viewer via official Geyser 2.12+ API (or KaizerProxy)
        if (localGeyser) {
            usedLocalGeyser = true;
            if (GeyserPropHook.pushAll(tm)) return;
            if (!ProxyLink.active()) return;
        }
        for (Map.Entry<UUID, ViewerSyncState> ve : tm.viewers.entrySet()) {
            pushDeltaViaProxy(ve.getKey(), tm, ve.getValue());
        }
    }

    /**
     * Geyser on the proxy: the delta of {@link GeyserPropHook#pushDelta} sent to KaizerProxy, which waits for the
     * Bedrock entity to exist and only applies it to our {@code NAMESPACE:} model entities.
     */
    private static void pushDeltaViaProxy(UUID viewer, TrackedModel tm, ViewerSyncState vs) {
        if (!vs.propsReady) {
            vs.lastAnimWords = new int[tm.spec.animWords];
            vs.lastBoneWords = new int[tm.spec.boneWords];
            Arrays.fill(vs.lastBoneWords, BITMASK_ALL);
            vs.lastTint = 0;
            vs.lastScale = 1.0f;
        }
        ProxyLink.Op op = ProxyLink.op(viewer).javaId(tm.proxyId).requireDefinition(NAMESPACE + ":");
        for (int w = 0; w < tm.spec.animWords; w++) {
            if (tm.curAnimWords[w] != vs.lastAnimWords[w]) op.i("kaizer:a" + w, tm.curAnimWords[w]);
        }
        for (int w = 0; w < tm.spec.boneWords; w++) {
            if (tm.curBoneWords[w] != vs.lastBoneWords[w]) op.i("kaizer:b" + w, tm.curBoneWords[w]);
        }
        if (tm.curTint != vs.lastTint) op.i("kaizer:tint", tm.curTint);
        if (Math.abs(tm.curScale - vs.lastScale) > 0.002f) op.scale(tm.curScale);
        if (op.empty() || op.send()) {
            System.arraycopy(tm.curAnimWords, 0, vs.lastAnimWords, 0, tm.spec.animWords);
            if (tm.spec.boneWords > 0) System.arraycopy(tm.curBoneWords, 0, vs.lastBoneWords, 0, tm.spec.boneWords);
            vs.lastTint = tm.curTint;
            vs.lastScale = tm.curScale;
            vs.propsReady = true;
            vs.retryTicks = 0;
        }
    }

    private void computeModelState(TrackedModel tm) {
        if (tm.bmTracker != null) {
            computeBetterModelState(tm);
            return;
        }
        // Animations bitmask (19 bits per word, < 1M for Geyser) — mirrors ModelEngine priority & prevents Bedrock
        // from double-adding overlapping bone rotations (e.g. idle + walk or LERPOUT + PLAY).
        Arrays.fill(tm.curAnimWords, 0);
        try {
            Object handler = mActiveGetAnimHandler.invoke(tm.activeModel);
            Object blueprint = mActiveGetBlueprint.invoke(tm.activeModel);
            if (handler != null) {
                Set<String> chosen = resolveShownAnimations(blueprint, handler);
                if (!chosen.isEmpty()) {
                    List<String> specAnims = tm.spec.animations;
                    for (int i = 0; i < specAnims.size(); i++) {
                        if (chosen.contains(specAnims.get(i))) {
                            tm.curAnimWords[i / BITMASK_BITS] |= (1 << (i % BITMASK_BITS));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        // Bone visibility bitmask (handles ModelEngine stripping `h_` / `hi_` from head bone map keys)
        if (tm.spec.boneWords > 0) {
            Arrays.fill(tm.curBoneWords, BITMASK_ALL);
            try {
                Object bonesObj = mActiveGetBones.invoke(tm.activeModel);
                if (bonesObj instanceof Map<?, ?> bonesMap) {
                    List<String> specBones = tm.spec.bones;
                    for (int i = 0; i < specBones.size(); i++) {
                        String bname = specBones.get(i);
                        Object bone = bonesMap.get(bname);
                        if (bone == null) {
                            String stripped = stripHeadPrefix(bname);
                            if (stripped != null) bone = bonesMap.get(stripped);
                        }
                        if (bone != null && Boolean.FALSE.equals(mBoneIsVisible.invoke(bone))) {
                            tm.curBoneWords[i / BITMASK_BITS] &= ~(1 << (i % BITMASK_BITS));
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        // Hurt red flash & custom tint directly from ActiveModel
        try {
            boolean hurt = Boolean.TRUE.equals(mActiveIsMarkedHurt.invoke(tm.activeModel));
            Color col = (Color) (hurt ? mActiveGetDamageTint.invoke(tm.activeModel) : mActiveGetDefaultTint.invoke(tm.activeModel));
            int rgb = col != null ? col.asRGB() : (hurt ? 0xFF6666 : 0xFFFFFF);
            int packed = BedrockDisplayBridge.packTint(rgb);
            if (hurt && packed == 0) {
                packed = BedrockDisplayBridge.packTint(0xFF6666);
            }
            tm.curTint = packed;
        } catch (Throwable ignored) {
            tm.curTint = 0;
        }

        // Model scale
        try {
            Object scaleVec = mActiveGetScale.invoke(tm.activeModel);
            if (scaleVec != null) {
                float sx = ((Number) mVecX.invoke(scaleVec)).floatValue();
                float sy = ((Number) mVecY.invoke(scaleVec)).floatValue();
                float sz = ((Number) mVecZ.invoke(scaleVec)).floatValue();
                tm.curScale = Math.max(0.05f, Math.min(16.0f, (sx + sy + sz) / 3.0f));
            }
        } catch (Throwable ignored) {}
    }

    private static void spawnForViewer(
            TrackedModel tm,
            Player player,
            double x, double y, double z,
            float bodyYaw, float headYaw, float pitch
    ) {
        try {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
            if (user == null) return;
            var peLoc = new com.github.retrooper.packetevents.protocol.world.Location(x, y, z, bodyYaw, pitch);
            user.writePacketSilently(new WrapperPlayServerSpawnEntity(
                    tm.proxyId, tm.proxyUuid, EntityTypes.PIG, peLoc, headYaw, 0, Vector3d.zero()
            ));
            user.writePacketSilently(new WrapperPlayServerEntityMetadata(tm.proxyId, List.of(
                    new EntityData<>(IDX_FLAGS, EntityDataTypes.BYTE, (byte) 0),
                    new EntityData<>(IDX_SILENT, EntityDataTypes.BOOLEAN, true),
                    new EntityData<>(IDX_NO_GRAVITY, EntityDataTypes.BOOLEAN, true)
            )));
            user.writePacketSilently(new WrapperPlayServerEntityHeadLook(tm.proxyId, headYaw));
            user.flushPackets();
        } catch (Throwable ignored) {}
    }

    private static void moveForViewer(
            TrackedModel tm,
            Player player,
            double x, double y, double z,
            float bodyYaw, float headYaw, float pitch,
            boolean moved, boolean headMoved
    ) {
        try {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
            if (user == null) return;
            if (moved) {
                EntityPositionData data = new EntityPositionData(new Vector3d(x, y, z), Vector3d.zero(), bodyYaw, pitch);
                if (PacketEvents.getAPI().getServerManager().getVersion().isNewerThanOrEquals(ServerVersion.V_1_21_2)) {
                    user.writePacketSilently(new WrapperPlayServerEntityPositionSync(tm.proxyId, data, false));
                } else {
                    user.writePacketSilently(new WrapperPlayServerEntityTeleport(tm.proxyId, data, RelativeFlag.NONE, false));
                }
            }
            if (moved || headMoved) {
                user.writePacketSilently(new WrapperPlayServerEntityHeadLook(tm.proxyId, headYaw));
            }
            user.flushPackets();
        } catch (Throwable ignored) {}
    }

    private Set<String> resolveShownAnimations(Object blueprint, Object handler) throws Exception {
        List<Object> playing = strongestFirst(blueprint, handler);
        if (playing.isEmpty()) return Collections.emptySet();

        // Filter out ENDED, STOP, and LERPOUT animations (Bedrock controllers handle fade-out via blend_transition;
        // leaving LERPOUT active causes Bedrock to add 2x bone rotations during idle<->walk<->skill transitions!)
        List<Object> active = new ArrayList<>(playing.size());
        for (Object prop : playing) {
            if (prop == null) continue;
            if (Boolean.TRUE.equals(mAnimPropIsEnded.invoke(prop))) continue;
            Object phaseObj = mAnimPropGetPhase.invoke(prop);
            String phase = phaseObj != null ? String.valueOf(phaseObj) : "";
            if ("STOP".equalsIgnoreCase(phase) || "LERPOUT".equalsIgnoreCase(phase)) continue;
            active.add(prop);
        }
        if (active.isEmpty()) return Collections.emptySet();

        Set<String> shown = new HashSet<>();
        if (mAnimPropGetBpAnim == null || mAnimPropContainsKf == null || mBpAnimGetTimelines == null || boneKeyframeChannels == null) {
            // Simple fallback: if any override is active, keep only overrides; otherwise avoid idle+walk stacking
            boolean hasOverride = false;
            Set<String> overrides = new HashSet<>();
            Set<String> all = new HashSet<>();
            for (Object prop : active) {
                String name = normalizeAnimName(prop);
                all.add(name);
                if (Boolean.TRUE.equals(mAnimPropIsOverride.invoke(prop))) {
                    hasOverride = true;
                    overrides.add(name);
                }
            }
            if (hasOverride) return overrides;
            if (all.size() > 1 && all.contains("idle") && all.contains("walk")) {
                all.remove("idle");
            }
            return all;
        }

        // Exact bone+channel overlap hiding, adapted from GeyserModelEngine ModelEnginePropertyHandler.shownAnimations
        // (MIT License, Copyright (c) 2024 zimzaza4, https://github.com/GeyserExtensionists/GeyserModelEngine),
        // plus mutual exclusion for base locomotion states so walk+idle never stack 2x in Bedrock.
        Map<UUID, Set<Object>> hidden = new HashMap<>();
        boolean hasWalkLike = false;
        for (Object prop : active) {
            String name = normalizeAnimName(prop);
            Map<UUID, Set<Object>> keyed = keyedChannels(prop);
            boolean overlapsHidden = false;
            for (Map.Entry<UUID, Set<Object>> e : keyed.entrySet()) {
                Set<Object> blocked = hidden.get(e.getKey());
                if (blocked != null && !Collections.disjoint(blocked, e.getValue())) {
                    overlapsHidden = true;
                    break;
                }
            }
            if (!overlapsHidden && !(hasWalkLike && "idle".equals(name))) {
                shown.add(name);
                if ("walk".equals(name) || "run".equals(name) || "fly".equals(name) || "swim".equals(name)) {
                    hasWalkLike = true;
                }
                boolean isOv = Boolean.TRUE.equals(mAnimPropIsOverride.invoke(prop));
                Object phaseObj = mAnimPropGetPhase.invoke(prop);
                String phase = phaseObj != null ? String.valueOf(phaseObj) : "";
                // Override animations (or primary locomotion animations) block weaker animations on the same bones
                if ((isOv && ("PLAY".equalsIgnoreCase(phase) || "LERPIN".equalsIgnoreCase(phase)))
                        || "walk".equals(name) || "idle".equals(name)) {
                    for (Map.Entry<UUID, Set<Object>> e : keyed.entrySet()) {
                        hidden.computeIfAbsent(e.getKey(), k -> new HashSet<>()).addAll(e.getValue());
                    }
                }
            }
        }
        return shown;
    }

    private List<Object> strongestFirst(Object blueprint, Object handler) throws Exception {
        if (clsStateMachineHandler != null && clsStateMachineHandler.isInstance(handler)) {
            Object animsObj = mAnimHandlerGetAnims.invoke(handler);
            if (animsObj instanceof Map<?, ?> anims && !anims.isEmpty()) {
                TreeMap<Integer, Object> layers = new TreeMap<>(Comparator.reverseOrder());
                boolean allLayered = true;
                for (Map.Entry<?, ?> entry : anims.entrySet()) {
                    String key = String.valueOf(entry.getKey());
                    int colon = key.indexOf(':');
                    if (colon <= 0) {
                        allLayered = false;
                        break;
                    }
                    try {
                        layers.put(Integer.parseInt(key.substring(0, colon)), entry.getValue());
                    } catch (NumberFormatException nfe) {
                        allLayered = false;
                        break;
                    }
                }
                if (allLayered && !layers.isEmpty()) {
                    return new ArrayList<>(layers.values());
                }
            }
        }
        if (blueprint != null && mBlueprintGetAnimPriority != null && mAnimHandlerIsPlaying != null && mAnimHandlerGetAnim != null) {
            Object prioObj = mBlueprintGetAnimPriority.invoke(blueprint);
            if (prioObj instanceof Iterable<?> prio) {
                List<Object> playing = new ArrayList<>();
                for (Object idObj : prio) {
                    String id = String.valueOf(idObj);
                    if (Boolean.TRUE.equals(mAnimHandlerIsPlaying.invoke(handler, id))) {
                        Object prop = mAnimHandlerGetAnim.invoke(handler, id);
                        if (prop != null) playing.add(prop);
                    }
                }
                if (!playing.isEmpty()) return playing;
            }
        }
        Object animsObj = mAnimHandlerGetAnims.invoke(handler);
        if (animsObj instanceof Map<?, ?> anims && !anims.isEmpty()) {
            return new ArrayList<>(anims.values());
        }
        return Collections.emptyList();
    }

    private Map<UUID, Set<Object>> keyedChannels(Object prop) {
        Map<UUID, Set<Object>> keyed = new HashMap<>();
        try {
            Object bpAnim = mAnimPropGetBpAnim.invoke(prop);
            if (bpAnim == null) return keyed;
            Object tlObj = mBpAnimGetTimelines.invoke(bpAnim);
            if (!(tlObj instanceof Map<?, ?> timelines)) return keyed;
            for (Object boneKey : timelines.keySet()) {
                if (!(boneKey instanceof UUID boneUuid)) continue;
                for (Object chan : boneKeyframeChannels) {
                    if (Boolean.TRUE.equals(mAnimPropContainsKf.invoke(prop, chan, boneUuid))) {
                        keyed.computeIfAbsent(boneUuid, k -> new HashSet<>()).add(chan);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return keyed;
    }

    private String normalizeAnimName(Object prop) throws Exception {
        return String.valueOf(mAnimPropGetName.invoke(prop))
                .trim().toLowerCase(Locale.ROOT).replace(' ', '_');
    }

    private static String stripHeadPrefix(String boneName) {
        if (boneName.startsWith("hi_")) return boneName.substring(3);
        if (boneName.startsWith("h_")) return boneName.substring(2);
        return null;
    }

    private static void destroyForViewer(TrackedModel tm, Player player) {
        try {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(player);
            if (user == null) return;
            user.sendPacketSilently(new WrapperPlayServerDestroyEntities(tm.proxyId));
        } catch (Throwable ignored) {}
    }

    private static void destroyForAll(TrackedModel tm) {
        for (UUID uid : List.copyOf(tm.viewers.keySet())) {
            tm.viewers.remove(uid);
            Player p = Bukkit.getPlayer(uid);
            if (p != null && p.isOnline()) {
                destroyForViewer(tm, p);
            }
        }
    }

    private static double sq(double d) {
        return d * d;
    }

    /** Isolated Geyser 2.12+ property pusher for {@code kaizer_meg:*} native custom entities. */
    private static final class GeyserPropHook {
        private static final class ModelProps {
            final org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty[] animProps;
            final org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty[] boneProps;
            final org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty tintProp;

            ModelProps(
                    org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty[] animProps,
                    org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty[] boneProps,
                    org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty tintProp
            ) {
                this.animProps = animProps;
                this.boneProps = boneProps;
                this.tintProp = tintProp;
            }
        }

        private static final Map<String, ModelProps> CACHE = new ConcurrentHashMap<>();

        static void clearCache() {
            CACHE.clear();
        }

        /** model ids already reported as unknown to Geyser (one warning each) */
        static final Set<String> MISSING_WARNED = ConcurrentHashMap.newKeySet();

        static boolean pushAll(TrackedModel tm) {
            org.geysermc.geyser.api.GeyserApi geyserApi = null;
            try {
                geyserApi = org.geysermc.geyser.api.GeyserApi.api();
            } catch (Throwable ignored) {}
            if (geyserApi == null) return false;
            for (Map.Entry<UUID, ViewerSyncState> ve : tm.viewers.entrySet()) {
                org.geysermc.geyser.api.connection.GeyserConnection conn = geyserApi.connectionByUuid(ve.getKey());
                if (conn == null) continue;
                pushDelta(conn, tm, ve.getValue());
            }
            return true;
        }

        static void pushDelta(org.geysermc.geyser.api.connection.GeyserConnection conn, TrackedModel tm, ViewerSyncState vs) {
            try {
                org.geysermc.geyser.api.entity.type.GeyserEntity entity = conn.entities().byJavaId(tm.proxyId);
                if (entity == null) {
                    // KaizerExtension drops stand-ins of models this Geyser does not know: say which one
                    if (++vs.retryTicks == 100 && MISSING_WARNED.add(tm.spec.modelId)) {
                        org.bukkit.plugin.Plugin kc = Bukkit.getPluginManager().getPlugin("KaizerCore");
                        if (kc != null) kc.getLogger().warning("Bedrock players cannot see model '" + tm.spec.modelId
                                + "': Geyser has no `" + NAMESPACE + ":" + tm.spec.modelId + "` entity. Put the J2B .mcpack that has it"
                                + " in Geyser's packs folder (or extensions/KaizerExtension/packs), update KaizerExtension, and restart Geyser.");
                    }
                    return;
                }
                String defId = entity.definition().identifier().toString();
                if (!defId.startsWith(NAMESPACE + ":")) return;

                ModelProps mp = resolve(defId, entity, tm.spec);
                if (mp == null) return;

                boolean first = !vs.propsReady;
                if (first) {
                    vs.lastAnimWords = new int[tm.spec.animWords];
                    vs.lastBoneWords = new int[tm.spec.boneWords];
                    Arrays.fill(vs.lastBoneWords, BITMASK_ALL);
                    vs.lastTint = 0;
                    vs.lastScale = 1.0f;
                }

                boolean anyProp = false;
                boolean[] animDirty = new boolean[tm.spec.animWords];
                for (int w = 0; w < tm.spec.animWords; w++) {
                    if (tm.curAnimWords[w] != vs.lastAnimWords[w]) {
                        animDirty[w] = true;
                        anyProp = true;
                    }
                }
                boolean[] boneDirty = new boolean[tm.spec.boneWords];
                for (int w = 0; w < tm.spec.boneWords; w++) {
                    if (tm.curBoneWords[w] != vs.lastBoneWords[w]) {
                        boneDirty[w] = true;
                        anyProp = true;
                    }
                }
                boolean tintDirty = mp.tintProp != null && tm.curTint != vs.lastTint;
                if (tintDirty) anyProp = true;

                if (anyProp) {
                    entity.updatePropertiesBatched(u -> {
                        for (int w = 0; w < tm.spec.animWords; w++) {
                            if (animDirty[w] && mp.animProps[w] != null) {
                                u.update(mp.animProps[w], tm.curAnimWords[w]);
                            }
                        }
                        for (int w = 0; w < tm.spec.boneWords; w++) {
                            if (boneDirty[w] && mp.boneProps[w] != null) {
                                u.update(mp.boneProps[w], tm.curBoneWords[w]);
                            }
                        }
                        if (tintDirty && mp.tintProp != null) {
                            u.update(mp.tintProp, tm.curTint);
                        }
                    }, false);
                    System.arraycopy(tm.curAnimWords, 0, vs.lastAnimWords, 0, tm.spec.animWords);
                    if (tm.spec.boneWords > 0) {
                        System.arraycopy(tm.curBoneWords, 0, vs.lastBoneWords, 0, tm.spec.boneWords);
                    }
                    vs.lastTint = tm.curTint;
                }

                if (Math.abs(tm.curScale - vs.lastScale) > 0.002f) {
                    vs.lastScale = tm.curScale;
                    entity.override(org.geysermc.geyser.api.entity.data.GeyserEntityDataTypes.SCALE, tm.curScale);
                }

                vs.propsReady = true;
                vs.retryTicks = 0;
            } catch (Throwable ignored) {}
        }

        private static ModelProps resolve(String defId, org.geysermc.geyser.api.entity.type.GeyserEntity entity, NativeModelSpec spec) {
            ModelProps cached = CACHE.get(defId);
            if (cached != null) return cached;
            Map<String, org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty> map = new HashMap<>();
            for (org.geysermc.geyser.api.entity.property.GeyserEntityProperty<?> p : entity.definition().properties()) {
                if (p instanceof org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty ip) {
                    map.put(p.identifier().toString(), ip);
                }
            }
            if (map.isEmpty()) return null;
            org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty[] anims =
                    new org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty[spec.animWords];
            for (int w = 0; w < spec.animWords; w++) anims[w] = map.get("kaizer:a" + w);
            org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty[] bones =
                    new org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty[spec.boneWords];
            for (int w = 0; w < spec.boneWords; w++) bones[w] = map.get("kaizer:b" + w);
            org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty tint = map.get("kaizer:tint");
            ModelProps built = new ModelProps(anims, bones, tint);
            CACHE.put(defId, built);
            return built;
        }
    }
}
