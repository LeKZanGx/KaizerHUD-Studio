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
import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.connection.GeyserConnection;
import org.geysermc.geyser.api.entity.data.GeyserEntityDataTypes;
import org.geysermc.geyser.api.entity.property.GeyserEntityProperty;
import org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty;
import org.geysermc.geyser.api.entity.type.GeyserEntity;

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
 *       24-bit integer bitmasks {@code kaizer:a0..} when animation state actually changes).</li>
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
    private static final int BITMASK_ALL = 16_777_215;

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
            this.animWords = Math.max(1, (animations.size() + 23) / 24);
            int bw = bones.isEmpty() ? 0 : (bones.size() + 23) / 24;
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

        TrackedModel(String instanceKey, NativeModelSpec spec, Object modeledEntity, Object activeModel) {
            this.instanceKey = instanceKey;
            this.spec = spec;
            this.modeledEntity = modeledEntity;
            this.activeModel = activeModel;
            this.proxyId = spec.allocateProxyId();
            this.proxyUuid = UUID.randomUUID();
            this.curAnimWords = new int[spec.animWords];
            this.curBoneWords = new int[spec.boneWords];
            Arrays.fill(this.curBoneWords, BITMASK_ALL);
        }
    }

    private final KaizerCorePlugin plugin;
    private volatile boolean started;
    private volatile boolean yieldedToGme;
    private volatile boolean modelEngineAvailable;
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
        if (!initModelEngineReflection()) {
            return;
        }
        modelEngineAvailable = true;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        registerModelEngineEvents();
        tickTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, t -> tick(), 1L, 1L);
        started = true;
        plugin.getLogger().info("BedrockModelBridge active (" + specsByModelId.size()
                + " native 1-entity ModelEngine models: " + String.join(", ", new TreeMap<>(specsByModelId).keySet()) + ").");
    }

    void stop() {
        if (!started) return;
        started = false;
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
        GeyserPropHook.clearCache();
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

    private void detectGeyserModelEngine() {
        yieldedToGme = false;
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
        Path pluginsDir = plugin.getDataFolder().toPath().getParent();
        if (pluginsDir != null) {
            scanPacksDir(pluginsDir.resolve("Geyser-Spigot").resolve("packs"), rawModels);
            scanPacksDir(pluginsDir.resolve("Geyser-Spigot").resolve("extensions").resolve("kaizerextension").resolve("packs"), rawModels);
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
            discoverNearbyModeledEntities(bedrockPlayers);
        }

        if (activeModels.isEmpty()) return;

        GeyserApi geyserApi = null;
        try {
            geyserApi = GeyserApi.api();
        } catch (Throwable ignored) {}

        for (Map.Entry<String, TrackedModel> entry : activeModels.entrySet()) {
            TrackedModel tm = entry.getValue();
            try {
                if (isModelDead(tm)) {
                    activeModels.remove(entry.getKey());
                    destroyForAll(tm);
                    continue;
                }
                if (bedrockPlayers.isEmpty()) {
                    if (!tm.viewers.isEmpty()) destroyForAll(tm);
                    continue;
                }
                syncModelTick(tm, bedrockPlayers, geyserApi);
            } catch (Throwable ignored) {}
        }
    }

    private boolean isModelDead(TrackedModel tm) {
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

    private void syncModelTick(TrackedModel tm, List<Player> bedrockPlayers, GeyserApi geyserApi) throws Exception {
        Object base = mModeledGetBase.invoke(tm.modeledEntity);
        Location loc = (Location) mBaseGetLocation.invoke(base);
        if (loc == null || loc.getWorld() == null) return;

        World world = loc.getWorld();
        double x = loc.getX();
        double y = loc.getY();
        double z = loc.getZ();
        float bodyYaw = ((Number) mBaseGetYBodyRot.invoke(base)).floatValue();
        float headYaw = ((Number) mBaseGetYHeadRot.invoke(base)).floatValue();
        float pitch = ((Number) mBaseGetXHeadRot.invoke(base)).floatValue();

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
        if (tm.viewers.isEmpty() || geyserApi == null) return;

        // 2. Compute live animations, bone visibility, hurt/tint, and scale ONCE per model per tick
        computeModelState(tm);

        // 3. Push delta MoLang properties to each viewer via official Geyser 2.12+ API
        for (Map.Entry<UUID, ViewerSyncState> ve : tm.viewers.entrySet()) {
            GeyserConnection conn = geyserApi.connectionByUuid(ve.getKey());
            if (conn == null) continue;
            GeyserPropHook.pushDelta(conn, tm, ve.getValue());
        }
    }

    private void computeModelState(TrackedModel tm) {
        // Animations bitmask (24 bits per word) — mirrors ModelEngine priority & prevents Bedrock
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
                            tm.curAnimWords[i / 24] |= (1 << (i % 24));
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
                            tm.curBoneWords[i / 24] &= ~(1 << (i % 24));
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

        // Exact bone+channel overlap hiding (ported from GeyserModelEngine ModelEnginePropertyHandler.shownAnimations,
        // plus mutual exclusion for base locomotion states so walk+idle never stack 2x in Bedrock).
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
            final GeyserIntEntityProperty[] animProps;
            final GeyserIntEntityProperty[] boneProps;
            final GeyserIntEntityProperty tintProp;

            ModelProps(GeyserIntEntityProperty[] animProps, GeyserIntEntityProperty[] boneProps, GeyserIntEntityProperty tintProp) {
                this.animProps = animProps;
                this.boneProps = boneProps;
                this.tintProp = tintProp;
            }
        }

        private static final Map<String, ModelProps> CACHE = new ConcurrentHashMap<>();

        static void clearCache() {
            CACHE.clear();
        }

        static void pushDelta(GeyserConnection conn, TrackedModel tm, ViewerSyncState vs) {
            try {
                GeyserEntity entity = conn.entities().byJavaId(tm.proxyId);
                if (entity == null) {
                    vs.retryTicks++;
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
                    entity.override(GeyserEntityDataTypes.SCALE, tm.curScale);
                }

                vs.propsReady = true;
                vs.retryTicks = 0;
            } catch (Throwable ignored) {}
        }

        private static ModelProps resolve(String defId, GeyserEntity entity, NativeModelSpec spec) {
            ModelProps cached = CACHE.get(defId);
            if (cached != null) return cached;
            Map<String, GeyserIntEntityProperty> map = new HashMap<>();
            for (GeyserEntityProperty<?> p : entity.definition().properties()) {
                if (p instanceof GeyserIntEntityProperty ip) {
                    map.put(p.identifier().toString(), ip);
                }
            }
            if (map.isEmpty()) return null;
            GeyserIntEntityProperty[] anims = new GeyserIntEntityProperty[spec.animWords];
            for (int w = 0; w < spec.animWords; w++) anims[w] = map.get("kaizer:a" + w);
            GeyserIntEntityProperty[] bones = new GeyserIntEntityProperty[spec.boneWords];
            for (int w = 0; w < spec.boneWords; w++) bones[w] = map.get("kaizer:b" + w);
            GeyserIntEntityProperty tint = map.get("kaizer:tint");
            ModelProps built = new ModelProps(anims, bones, tint);
            CACHE.put(defId, built);
            return built;
        }
    }
}
