package kz.kaizercore;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Custom Elytra Bridge for Bedrock (Geyser 2.12+).
 *
 * <p>Geyser's {@code GliderUtils.toBedrockChest} replaces custom gliders in a Bedrock player's
 * own chestplate slot with vanilla {@code minecraft:elytra} so client-side gliding &amp; fireworks
 * work natively. This bridge reads {@code kaizer_elytras.json} exported by KaizerHUD Studio J2B
 * and pushes the matching integer ID to the {@code kaizer:elytra} entity property registered on
 * {@code minecraft:player} by {@code KaizerExtension} — driving our overridden
 * {@code attachables/elytra.json} for 2D static, 2D animated, and 3D custom Elytra wings in
 * F5 self-view, inventory preview, and other players' views with zero extra entities.</p>
 */
final class BedrockElytraBridge implements Listener {

    private static final String PROP_ID = "kaizer:elytra";
    private static final double VIEW_RANGE_SQ = 96.0 * 96.0;

    private final KaizerCorePlugin plugin;
    private volatile boolean started;
    private volatile ScheduledTask syncTask;
    private volatile boolean usedLocalGeyser;
    /** syncAllOnline runs; every {@link #RESEND_EVERY_RUNS}th one sends every value again */
    private int syncRuns;
    /**
     * 10 runs x 10 ticks = every 5 s. The Bedrock client can lose the value while the cache here says it was sent
     * (the player entity re-created on the client, a pack reload): the wings then fell back to vanilla until the
     * Elytra was taken off and put on again. One small property update per visible player every 5 s.
     */
    private static final int RESEND_EVERY_RUNS = 10;

    // Lookup tables populated from kaizer_elytras.json
    private volatile Map<String, Integer> byItemModel = Map.of();
    private volatile Map<String, Integer> byEquipAsset = Map.of();
    private volatile Map<String, Integer> byKeyId = Map.of();
    private volatile Map<String, Integer> byBaseAndCmd = Map.of();
    private volatile int maxElytraId = 0;

    // viewerUuid -> (wearerUuid -> lastSentElytraId)
    private final Map<UUID, Map<UUID, Integer>> lastSent = new ConcurrentHashMap<>();

    // Cached optional 1.21.2+ / 1.21.4+ ItemMeta reflection handles (safe across 1.21.x & 26.x)
    private boolean metaMethodsInit;
    private Method mIsGlider;
    private Method mGetItemModel;
    private Method mGetEquippable;
    private Method mEquipGetAssetId;
    private Method mGetCmdComponent;
    private Method mCmdGetFloats;

    BedrockElytraBridge(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        if (started) return;
        if (!plugin.getConfig().getBoolean("bedrock.custom-elytras", true)) {
            return;
        }
        initMetaMethods();
        reloadManifests();
        started = true;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        if (CameraHook.available()) {
            try {
                PacketHook.register(this);
            } catch (Throwable t) {
                plugin.getLogger().warning("BedrockElytraBridge: chest-slot icon hook skipped: " + t.getMessage());
            }
        }
        // Periodic safety sync (every 10 ticks = 0.5s) catches /give, plugin armor changes, and view-range entry
        try {
            syncTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, t -> syncAllOnline(), 20L, 10L);
        } catch (Throwable t) {
            Bukkit.getScheduler().runTaskTimer(plugin, this::syncAllOnline, 20L, 10L);
        }
        if (maxElytraId > 0) {
            plugin.getLogger().info("BedrockElytraBridge active (" + maxElytraId
                    + " custom Elytra definition(s) loaded from kaizer_elytras.json).");
        }
    }

    void stop() {
        if (!started) return;
        started = false;
        HandlerList.unregisterAll(this);
        try {
            PacketHook.unregister();
        } catch (Throwable ignored) {}
        ScheduledTask task = syncTask;
        syncTask = null;
        if (task != null) {
            try { task.cancel(); } catch (Throwable ignored) {}
        }
        lastSent.clear();
        if (usedLocalGeyser) {
            try { GeyserHook.clearCache(); } catch (Throwable ignored) {}
        }
    }

    void reload() {
        if (!started) return;
        reloadManifests();
        lastSent.clear();
        syncAllOnline();
    }

    private void initMetaMethods() {
        if (metaMethodsInit) return;
        metaMethodsInit = true;
        try { mIsGlider = ItemMeta.class.getMethod("isGlider"); } catch (Throwable ignored) {}
        try { mGetItemModel = ItemMeta.class.getMethod("getItemModel"); } catch (Throwable ignored) {}
        try {
            mGetEquippable = ItemMeta.class.getMethod("getEquippable");
            Class<?> eqCls = mGetEquippable.getReturnType();
            mEquipGetAssetId = eqCls.getMethod("getAssetId");
        } catch (Throwable ignored) {}
        try {
            mGetCmdComponent = ItemMeta.class.getMethod("getCustomModelDataComponent");
            Class<?> cmdCls = mGetCmdComponent.getReturnType();
            mCmdGetFloats = cmdCls.getMethod("getFloats");
        } catch (Throwable ignored) {}
    }

    private void reloadManifests() {
        Map<String, Integer> itemModels = new HashMap<>();
        Map<String, Integer> equipAssets = new HashMap<>();
        Map<String, Integer> keyIds = new HashMap<>();
        Map<String, Integer> baseCmds = new HashMap<>();
        int[] maxId = {0};

        for (Path dir : PackDirs.all(plugin)) {
            scanPacksDir(dir, itemModels, equipAssets, keyIds, baseCmds, maxId);
        }
        Path pluginsDir = plugin.getDataFolder().toPath().getParent();
        if (pluginsDir != null) {
            Path extDir = pluginsDir.resolve("Geyser-Spigot").resolve("extensions").resolve("KaizerExtension");
            readLooseManifest(extDir.resolve("kaizer_elytras.json"), itemModels, equipAssets, keyIds, baseCmds, maxId);
        }
        readLooseManifest(plugin.getDataFolder().toPath().resolve("kaizer_elytras.json"),
                itemModels, equipAssets, keyIds, baseCmds, maxId);

        this.byItemModel = itemModels;
        this.byEquipAsset = equipAssets;
        this.byKeyId = keyIds;
        this.byBaseAndCmd = baseCmds;
        this.maxElytraId = maxId[0];
    }

    private void readLooseManifest(
            Path file,
            Map<String, Integer> itemModels,
            Map<String, Integer> equipAssets,
            Map<String, Integer> keyIds,
            Map<String, Integer> baseCmds,
            int[] maxId
    ) {
        if (!Files.isRegularFile(file)) return;
        try {
            parseManifestJson(Files.readString(file, StandardCharsets.UTF_8),
                    itemModels, equipAssets, keyIds, baseCmds, maxId);
        } catch (IOException ignored) {}
    }

    private void scanPacksDir(
            Path dir,
            Map<String, Integer> itemModels,
            Map<String, Integer> equipAssets,
            Map<String, Integer> keyIds,
            Map<String, Integer> baseCmds,
            int[] maxId
    ) {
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
                    ZipEntry entry = zip.getEntry("kaizer_elytras.json");
                    if (entry != null) {
                        try (InputStream in = zip.getInputStream(entry)) {
                            parseManifestJson(new String(in.readAllBytes(), StandardCharsets.UTF_8),
                                    itemModels, equipAssets, keyIds, baseCmds, maxId);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (IOException ignored) {}
    }

    private static final Pattern FIELD_INT = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*(-?\\d+)");
    private static final Pattern FIELD_STR = Pattern.compile("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    /**
     * Zero-dependency parser for {@code kaizer_elytras.json}:
     * <pre>{ "version": 1, "max_id": 2, "elytras": [ { "id": 1, "item_model": "default:flame_elytra", ... } ] }</pre>
     */
    private static void parseManifestJson(
            String json,
            Map<String, Integer> itemModels,
            Map<String, Integer> equipAssets,
            Map<String, Integer> keyIds,
            Map<String, Integer> baseCmds,
            int[] maxId
    ) {
        if (json == null || json.isBlank()) return;
        int arrKey = json.indexOf("\"elytras\"");
        if (arrKey < 0) return;
        int arrStart = json.indexOf('[', arrKey + 9);
        if (arrStart < 0) return;
        int i = arrStart + 1;
        while (i < json.length()) {
            int objStart = json.indexOf('{', i);
            if (objStart < 0) break;
            int objEnd = findMatchingBrace(json, objStart);
            if (objEnd < 0) break;
            String block = json.substring(objStart + 1, objEnd);

            int id = 0;
            Integer cmd = null;
            String itemModel = null;
            String equipAsset = null;
            String baseItem = null;
            String key = null;

            Matcher mi = FIELD_INT.matcher(block);
            while (mi.find()) {
                String f = mi.group(1);
                try {
                    if ("id".equals(f)) id = Integer.parseInt(mi.group(2));
                    else if ("custom_model_data".equals(f)) cmd = Integer.parseInt(mi.group(2));
                } catch (NumberFormatException ignored) {}
            }
            Matcher ms = FIELD_STR.matcher(block);
            while (ms.find()) {
                String f = ms.group(1);
                String val = ms.group(2).replace("\\\"", "\"").replace("\\\\", "\\");
                switch (f) {
                    case "item_model" -> itemModel = val;
                    case "equipment_asset" -> equipAsset = val;
                    case "base_item" -> baseItem = val;
                    case "key" -> key = val;
                    default -> {}
                }
            }

            if (id > 0) {
                if (id > maxId[0]) maxId[0] = id;
                if (itemModel != null && !itemModel.isEmpty()) {
                    itemModels.put(normId(itemModel), id);
                }
                if (equipAsset != null && !equipAsset.isEmpty()) {
                    equipAssets.put(normId(equipAsset), id);
                }
                if (key != null && !key.isEmpty()) {
                    String normK = key.toLowerCase(Locale.ROOT);
                    keyIds.put(normK, id);
                    // Extract plugin item id from keys like `craftengine|default:flame_elytra|...`
                    String[] parts = normK.split("\\|");
                    if (parts.length >= 2 && parts[1].contains(":")) {
                        keyIds.put(parts[1], id);
                    }
                }
                if (cmd != null && baseItem != null && !baseItem.isEmpty()) {
                    baseCmds.put(normId(baseItem) + "#" + cmd, id);
                }
            }
            i = objEnd + 1;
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

    private static String normId(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return s.contains(":") ? s : "minecraft:" + s;
    }

    /** Resolve the 1-based custom Elytra ID for a chestplate item, or 0 for vanilla / none. */
    int resolveElytraId(ItemStack chest) {
        if (chest == null || chest.getType().isAir() || maxElytraId <= 0) return 0;
        ItemMeta meta = chest.getItemMeta();
        if (meta == null) return 0;

        boolean isGlider = chest.getType() == Material.ELYTRA;
        if (!isGlider && mIsGlider != null) {
            try {
                isGlider = Boolean.TRUE.equals(mIsGlider.invoke(meta));
            } catch (Throwable ignored) {}
        }
        if (!isGlider) return 0;

        // 1. Modern 1.21.4+ `minecraft:item_model` (CraftEngine, ItemsAdder, Nexo, Vanilla)
        if (mGetItemModel != null && !byItemModel.isEmpty()) {
            try {
                Object im = mGetItemModel.invoke(meta);
                if (im instanceof NamespacedKey nk) {
                    Integer hit = byItemModel.get(normId(nk.asString()));
                    if (hit != null) return hit;
                }
            } catch (Throwable ignored) {}
        }

        // 2. Modern 1.21.2+ `minecraft:equippable` asset_id (e.g. `default:flame`)
        if (mGetEquippable != null && mEquipGetAssetId != null && !byEquipAsset.isEmpty()) {
            try {
                Object eq = mGetEquippable.invoke(meta);
                if (eq != null) {
                    Object asset = mEquipGetAssetId.invoke(eq);
                    if (asset instanceof NamespacedKey nk) {
                        Integer hit = byEquipAsset.get(normId(nk.asString()));
                        if (hit != null) return hit;
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 3. Plugin PersistentDataContainer IDs (CraftEngine / ItemsAdder / Nexo / Oraxen)
        if (!byKeyId.isEmpty() || !byItemModel.isEmpty()) {
            try {
                PersistentDataContainer pdc = meta.getPersistentDataContainer();
                for (NamespacedKey k : pdc.getKeys()) {
                    String ks = k.asString().toLowerCase(Locale.ROOT);
                    if (ks.endsWith(":id") || ks.contains("craftengine") || ks.contains("itemsadder")
                            || ks.contains("nexo") || ks.contains("oraxen")) {
                        String val = pdc.get(k, PersistentDataType.STRING);
                        if (val != null && !val.isEmpty()) {
                            String nv = normId(val);
                            Integer hit = byItemModel.get(nv);
                            if (hit == null) hit = byKeyId.get(nv);
                            if (hit != null) return hit;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 4. Legacy / float CustomModelData + base material
        if (!byBaseAndCmd.isEmpty()) {
            String base = "minecraft:" + chest.getType().name().toLowerCase(Locale.ROOT);
            if (meta.hasCustomModelData()) {
                @SuppressWarnings("deprecation")
                int cmd = meta.getCustomModelData();
                Integer hit = byBaseAndCmd.get(base + "#" + cmd);
                if (hit != null) return hit;
            }
            if (mGetCmdComponent != null && mCmdGetFloats != null) {
                try {
                    Object comp = mGetCmdComponent.invoke(meta);
                    if (comp != null) {
                        Object floatsObj = mCmdGetFloats.invoke(comp);
                        if (floatsObj instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Number n) {
                            Integer hit = byBaseAndCmd.get(base + "#" + Math.round(n.floatValue()));
                            if (hit != null) return hit;
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }

        return 0;
    }

    private static boolean hasLocalGeyser() {
        return Bukkit.getPluginManager().isPluginEnabled("Geyser-Spigot");
    }

    private void syncAllOnline() {
        if (!started || maxElytraId <= 0) return;
        if (hasLocalGeyser()) {
            usedLocalGeyser = true;
            if (GeyserHook.syncAllOnline(this)) return;
        }
        if (ProxyLink.active()) syncAllViaProxy();
    }

    private void syncSingleWearerSoon(Player wearer, long delayTicks, boolean refreshHotbarIcon) {
        if (!started || wearer == null) return;
        UUID wearerUid = wearer.getUniqueId();
        Runnable work = () -> {
            if (!started) return;
            Player p = Bukkit.getPlayer(wearerUid);
            if (p == null || !p.isOnline()) return;
            syncSingleWearerNow(p);
            if (refreshHotbarIcon && plugin.isBedrock(p)) {
                p.updateInventory();
            }
        };
        try {
            wearer.getScheduler().runDelayed(plugin, t -> work.run(), null, Math.max(1L, delayTicks));
        } catch (Throwable t) {
            Bukkit.getScheduler().runTaskLater(plugin, work, Math.max(1L, delayTicks));
        }
    }

    private void syncSingleWearerNow(Player wearer) {
        if (!started || maxElytraId <= 0 || wearer == null || !wearer.isOnline()) return;
        UUID wearerId = wearer.getUniqueId();
        int elytraId = resolveElytraId(wearer.getInventory().getChestplate());
        if (hasLocalGeyser()) {
            usedLocalGeyser = true;
            if (GeyserHook.syncSingleWearerNow(this, wearer, wearerId, elytraId)) return;
        }
        if (!ProxyLink.active()) return;
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (!plugin.isBedrock(viewer)) continue;
            Map<UUID, Integer> sentMap = lastSent.computeIfAbsent(viewer.getUniqueId(), k -> new ConcurrentHashMap<>());
            if (viewer.getUniqueId().equals(wearerId)) {
                pushViaProxy(sentMap, wearerId, wearerId, -1, elytraId);
            } else if (viewer.getWorld() == wearer.getWorld()
                    && viewer.getLocation().distanceSquared(wearer.getLocation()) <= VIEW_RANGE_SQ) {
                pushViaProxy(sentMap, viewer.getUniqueId(), wearerId, wearer.getEntityId(), elytraId);
            }
        }
    }

    /** Geyser on the proxy: the same sync as above, Bedrock viewers known from Floodgate / KaizerProxy */
    private void syncAllViaProxy() {
        List<Player> online = new ArrayList<>(Bukkit.getOnlinePlayers());
        if (online.isEmpty()) return;
        if (++syncRuns % RESEND_EVERY_RUNS == 0) {
            for (Map<UUID, Integer> m : lastSent.values()) m.clear();
        }
        Map<UUID, Integer> wearerIds = new HashMap<>(online.size() * 2);
        for (Player p : online) wearerIds.put(p.getUniqueId(), resolveElytraId(p.getInventory().getChestplate()));
        for (Player viewer : online) {
            if (!plugin.isBedrock(viewer)) continue;
            UUID viewerId = viewer.getUniqueId();
            Map<UUID, Integer> sentMap = lastSent.computeIfAbsent(viewerId, k -> new ConcurrentHashMap<>());
            pushViaProxy(sentMap, viewerId, viewerId, -1, wearerIds.getOrDefault(viewerId, 0));
            for (Player other : online) {
                UUID otherId = other.getUniqueId();
                if (otherId.equals(viewerId)) continue;
                if (other.getWorld() != viewer.getWorld()
                        || other.getLocation().distanceSquared(viewer.getLocation()) > VIEW_RANGE_SQ) {
                    sentMap.remove(otherId);
                    continue;
                }
                pushViaProxy(sentMap, viewerId, otherId, other.getEntityId(), wearerIds.getOrDefault(otherId, 0));
            }
        }
    }

    /** javaId -1 = the viewer's own player entity */
    private static void pushViaProxy(Map<UUID, Integer> sentMap, UUID viewer, UUID wearer, int javaId, int elytraId) {
        Integer prev = sentMap.get(wearer);
        if (prev != null && prev == elytraId) return;
        ProxyLink.Op op = ProxyLink.op(viewer);
        if (javaId < 0) op.self();
        else op.entity(wearer, javaId);
        if (op.i(PROP_ID, elytraId).send()) sentMap.put(wearer, elytraId);
    }

    /** Isolated local Geyser-Spigot 2.12+ property sync (never loaded when Geyser runs on a proxy). */
    private static final class GeyserHook {
        private record GeyserViewer(Player player, org.geysermc.geyser.api.connection.GeyserConnection conn) {}

        private static volatile org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty cachedElytraProp;
        private static volatile boolean loggedMissingProp;
        private static volatile boolean loggedPushError;

        static void clearCache() {
            cachedElytraProp = null;
        }

        static boolean syncAllOnline(BedrockElytraBridge bridge) {
            org.geysermc.geyser.api.GeyserApi geyserApi = null;
            try {
                geyserApi = org.geysermc.geyser.api.GeyserApi.api();
            } catch (Throwable ignored) {}
            if (geyserApi == null) return false;

            List<Player> online = new ArrayList<>(Bukkit.getOnlinePlayers());
            if (online.isEmpty()) return true;
            if (++bridge.syncRuns % RESEND_EVERY_RUNS == 0) {
                for (Map<UUID, Integer> m : bridge.lastSent.values()) m.clear();
            }

            List<GeyserViewer> bedrockViewers = new ArrayList<>();
            Map<UUID, Integer> wearerIds = new HashMap<>(online.size() * 2);
            for (Player p : online) {
                int id = bridge.resolveElytraId(p.getInventory().getChestplate());
                wearerIds.put(p.getUniqueId(), id);
                org.geysermc.geyser.api.connection.GeyserConnection conn = geyserApi.connectionByUuid(p.getUniqueId());
                if (conn != null) {
                    bedrockViewers.add(new GeyserViewer(p, conn));
                }
            }
            if (bedrockViewers.isEmpty()) return true;

            for (GeyserViewer viewer : bedrockViewers) {
                UUID viewerId = viewer.player.getUniqueId();
                Map<UUID, Integer> sentMap = bridge.lastSent.computeIfAbsent(viewerId, k -> new ConcurrentHashMap<>());

                int ownId = wearerIds.getOrDefault(viewerId, 0);
                try {
                    org.geysermc.geyser.api.entity.type.GeyserEntity selfEntity = viewer.conn.playerEntity();
                    if (selfEntity != null) {
                        pushIfChanged(bridge, sentMap, viewerId, selfEntity, ownId);
                    }
                } catch (Throwable ignored) {}

                for (Player other : online) {
                    UUID otherId = other.getUniqueId();
                    if (otherId.equals(viewerId)) continue;
                    if (other.getWorld() != viewer.player.getWorld()) {
                        sentMap.remove(otherId);
                        continue;
                    }
                    if (other.getLocation().distanceSquared(viewer.player.getLocation()) > VIEW_RANGE_SQ) {
                        sentMap.remove(otherId);
                        continue;
                    }
                    int targetId = wearerIds.getOrDefault(otherId, 0);
                    try {
                        org.geysermc.geyser.api.entity.type.GeyserEntity target = viewer.conn.entities().byUuid(otherId);
                        if (target == null) {
                            target = viewer.conn.entities().byJavaId(other.getEntityId());
                        }
                        if (target != null) {
                            pushIfChanged(bridge, sentMap, otherId, target, targetId);
                        } else {
                            sentMap.remove(otherId);
                        }
                    } catch (Throwable ignored) {}
                }
            }
            return true;
        }

        static boolean syncSingleWearerNow(BedrockElytraBridge bridge, Player wearer, UUID wearerId, int elytraId) {
            org.geysermc.geyser.api.GeyserApi geyserApi = null;
            try {
                geyserApi = org.geysermc.geyser.api.GeyserApi.api();
            } catch (Throwable ignored) {}
            if (geyserApi == null) return false;

            for (Player viewer : Bukkit.getOnlinePlayers()) {
                org.geysermc.geyser.api.connection.GeyserConnection conn = geyserApi.connectionByUuid(viewer.getUniqueId());
                if (conn == null) continue;
                Map<UUID, Integer> sentMap = bridge.lastSent.computeIfAbsent(viewer.getUniqueId(), k -> new ConcurrentHashMap<>());
                try {
                    if (viewer.getUniqueId().equals(wearerId)) {
                        org.geysermc.geyser.api.entity.type.GeyserEntity self = conn.playerEntity();
                        if (self != null) pushIfChanged(bridge, sentMap, wearerId, self, elytraId);
                    } else if (viewer.getWorld() == wearer.getWorld()
                            && viewer.getLocation().distanceSquared(wearer.getLocation()) <= VIEW_RANGE_SQ) {
                        org.geysermc.geyser.api.entity.type.GeyserEntity target = conn.entities().byUuid(wearerId);
                        if (target == null) target = conn.entities().byJavaId(wearer.getEntityId());
                        if (target != null) pushIfChanged(bridge, sentMap, wearerId, target, elytraId);
                    }
                } catch (Throwable ignored) {}
            }
            return true;
        }

        private static void pushIfChanged(
                BedrockElytraBridge bridge,
                Map<UUID, Integer> sentMap,
                UUID wearerId,
                org.geysermc.geyser.api.entity.type.GeyserEntity entity,
                int elytraId
        ) {
            Integer prev = sentMap.get(wearerId);
            if (prev != null && prev == elytraId) return;
            org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty prop = resolveElytraProperty(bridge, entity);
            if (prop == null) return;
            try {
                entity.updateProperty(prop, elytraId);
            } catch (RuntimeException ex) {
                if (!loggedPushError) {
                    loggedPushError = true;
                    bridge.plugin.getLogger().warning("BedrockElytraBridge: could not set `kaizer:elytra` = " + elytraId
                            + " on a Bedrock player entity: " + ex);
                }
                return;
            }
            sentMap.put(wearerId, elytraId);
        }

        private static org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty resolveElytraProperty(
                BedrockElytraBridge bridge,
                org.geysermc.geyser.api.entity.type.GeyserEntity entity
        ) {
            org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty cached = cachedElytraProp;
            if (cached != null) return cached;
            try {
                for (org.geysermc.geyser.api.entity.property.GeyserEntityProperty<?> prop : entity.definition().properties()) {
                    if (prop instanceof org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty ip
                            && PROP_ID.equalsIgnoreCase(prop.identifier().toString())) {
                        cachedElytraProp = ip;
                        return ip;
                    }
                }
                if (!loggedMissingProp) {
                    loggedMissingProp = true;
                    bridge.plugin.getLogger().warning("BedrockElytraBridge: `kaizer:elytra` property is not registered on `minecraft:player`. "
                            + "Update KaizerExtension to 1.0.2+ in Geyser-Spigot/extensions/ and restart.");
                }
            } catch (Throwable ignored) {}
            return null;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        lastSent.remove(p.getUniqueId());
        // Retry at 5t, 20t, and 45t so Bedrock's SessionPlayerEntity is fully initialized
        syncSingleWearerSoon(p, 5L, false);
        syncSingleWearerSoon(p, 20L, false);
        syncSingleWearerSoon(p, 45L, false);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent e) {
        UUID uid = e.getPlayer().getUniqueId();
        lastSent.remove(uid);
        for (Map<UUID, Integer> m : lastSent.values()) {
            m.remove(uid);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        lastSent.remove(p.getUniqueId());
        syncSingleWearerSoon(p, 5L, false);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent e) {
        Player p = e.getPlayer();
        lastSent.remove(p.getUniqueId());
        syncSingleWearerSoon(p, 5L, false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        boolean involvesArmor = e.getSlotType() == InventoryType.SlotType.ARMOR
                || e.isShiftClick()
                || e.getSlot() == 38;
        boolean involvesElytra = involvesArmor
                || resolveElytraId(e.getCurrentItem()) > 0
                || resolveElytraId(e.getCursor()) > 0;
        if (!involvesElytra) return;
        // Refresh Bedrock inventory 2 ticks later when unequipping an Elytra so hotbar icon restores cleanly
        boolean unequipping = e.getSlotType() == InventoryType.SlotType.ARMOR || e.getSlot() == 38;
        syncSingleWearerSoon(p, 1L, unequipping);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (resolveElytraId(e.getOldCursor()) > 0 || e.getInventorySlots().contains(38)) {
            syncSingleWearerSoon(p, 1L, false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInteract(PlayerInteractEvent e) {
        // Right-clicking a custom Elytra in hand swaps it directly into the chestplate slot
        if (e.getHand() != EquipmentSlot.HAND && e.getHand() != EquipmentSlot.OFF_HAND) return;
        ItemStack item = e.getItem();
        if (item == null || item.getType().isAir()) return;
        if (resolveElytraId(item) > 0 || resolveElytraId(e.getPlayer().getInventory().getChestplate()) > 0) {
            syncSingleWearerSoon(e.getPlayer(), 1L, true);
        }
    }

    /** Start of the slot-icon marker (see {@link #encodeMarker}). The tooltip header uses digit codes only. */
    static final String MARKER_PREFIX = "§e§c§e§c";

    /**
     * Format the 0-width invisible Bedrock UI marker for a 1-based custom Elytra ID (`1..4095`):
     * {@link #MARKER_PREFIX} + the ID as 3 hex digits, each one a {@code §} colour code. Geyser 2.12 writes item
     * names with {@code BedrockStyleWriter}, which drops every code except Java colours and {@code k l o}
     * (the old {@code §z§y§w..} marker vanished there), and colour codes in an undecorated text pass through as
     * they are. Matches `elytra_ui_marker(id)` in KaizerStudio J2B (`ui/ui_common.json`).
     */
    static String encodeMarker(int id) {
        String hex = String.format("%03x", id & 0xFFF);
        StringBuilder sb = new StringBuilder(MARKER_PREFIX);
        for (int k = 0; k < 3; k++) sb.append('§').append(hex.charAt(k));
        return sb.toString();
    }

    int lookupItemModel(String raw) {
        if (raw == null || raw.isEmpty() || byItemModel.isEmpty()) return 0;
        Integer hit = byItemModel.get(normId(raw));
        return hit != null ? hit : 0;
    }

    int lookupEquipAsset(String raw) {
        if (raw == null || raw.isEmpty() || byEquipAsset.isEmpty()) return 0;
        Integer hit = byEquipAsset.get(normId(raw));
        return hit != null ? hit : 0;
    }

    int lookupBaseAndCmd(String baseItem, int cmd) {
        if (baseItem == null || baseItem.isEmpty() || byBaseAndCmd.isEmpty()) return 0;
        Integer hit = byBaseAndCmd.get(normId(baseItem) + "#" + cmd);
        return hit != null ? hit : 0;
    }

    /**
     * Isolated PacketEvents listener that tags outbound chestplate slot 6 items sent to Bedrock
     * players with the invisible {@code §z§e...§r} marker so {@code ui/ui_common.json} replaces
     * Geyser's vanilla gray {@code minecraft:elytra} slot icon with the custom Elytra's real icon
     * without ever mutating the server-side {@link ItemStack} or breaking native gliding.
     */
    private static final class PacketHook {
        private static final int PLAYER_INV_WINDOW = 0;
        private static final int DIRECT_INV_WINDOW = -2;
        private static final int CHESTPLATE_CONTAINER_SLOT = 6;
        private static final int CHESTPLATE_PLAYER_SLOT = 38;
        private static com.github.retrooper.packetevents.event.PacketListenerCommon listener;

        static void register(BedrockElytraBridge bridge) {
            unregister();
            listener = new com.github.retrooper.packetevents.event.PacketListenerAbstract(
                    com.github.retrooper.packetevents.event.PacketListenerPriority.HIGHEST) {
                @Override
                public void onPacketSend(com.github.retrooper.packetevents.event.PacketSendEvent event) {
                    if (!bridge.started || bridge.maxElytraId <= 0) return;
                    var ptype = event.getPacketType();
                    boolean isSetSlot = ptype == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_SLOT;
                    boolean isWindowItems = ptype == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.WINDOW_ITEMS;
                    boolean isSetPlayerInv = ptype == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_PLAYER_INVENTORY;
                    if (!isSetSlot && !isWindowItems && !isSetPlayerInv) return;

                    var user = event.getUser();
                    if (user == null) return;
                    UUID uid = user.getUUID();
                    if (uid == null || !bridge.plugin.isBedrock(uid)) return;

                    try {
                        if (isSetSlot) {
                            var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot(event);
                            boolean isChest = (w.getWindowId() == PLAYER_INV_WINDOW && w.getSlot() == CHESTPLATE_CONTAINER_SLOT)
                                    || (w.getWindowId() == DIRECT_INV_WINDOW && w.getSlot() == CHESTPLATE_PLAYER_SLOT);
                            if (!isChest) return;
                            var peItem = w.getItem();
                            if (tagChestItem(bridge, uid, peItem)) {
                                w.setItem(peItem);
                                event.markForReEncode(true);
                            }
                        } else if (isSetPlayerInv) {
                            var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory(event);
                            if (w.getSlot() != CHESTPLATE_PLAYER_SLOT) return;
                            var peItem = w.getStack();
                            if (tagChestItem(bridge, uid, peItem)) {
                                w.setStack(peItem);
                                event.markForReEncode(true);
                            }
                        } else {
                            var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems(event);
                            if (w.getWindowId() != PLAYER_INV_WINDOW) return;
                            var items = w.getItems();
                            if (items == null || items.size() <= CHESTPLATE_CONTAINER_SLOT) return;
                            if (tagChestItem(bridge, uid, items.get(CHESTPLATE_CONTAINER_SLOT))) {
                                w.setItems(items);
                                event.markForReEncode(true);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            };
            com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().registerListener(listener);
        }

        static void unregister() {
            if (listener != null) {
                try {
                    com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().unregisterListener(listener);
                } catch (Throwable ignored) {}
                listener = null;
            }
        }

        private static boolean tagChestItem(
                BedrockElytraBridge bridge,
                UUID playerUid,
                com.github.retrooper.packetevents.protocol.item.ItemStack peItem
        ) {
            if (peItem == null || peItem.isEmpty()) return false;
            int id = resolveFromPacketItem(bridge, playerUid, peItem);
            if (id <= 0) return false;

            String marker = encodeMarker(id);
            var ctCustom = com.github.retrooper.packetevents.protocol.component.ComponentTypes.CUSTOM_NAME;
            var ctItem = com.github.retrooper.packetevents.protocol.component.ComponentTypes.ITEM_NAME;
            var ctLore = com.github.retrooper.packetevents.protocol.component.ComponentTypes.LORE;
            boolean changed = false;

            // Tag display name (CUSTOM_NAME or ITEM_NAME) using a sibling wrapper so TranslatableComponent
            // items (like CraftEngine's `<lang:item.default.flame_elytra>`) keep the marker intact.
            var customOpt = peItem.getComponent(ctCustom);
            // Always keep a 0-width backup marker in LORE for the worn chestplate slot:
            // Geyser GliderUtils, BedrockHex gradient rewrites, or CraftEngine Netty handlers
            // can rewrite ITEM_NAME on custom-mapped Elytras (e.g. gradient-named 3D Elytras),
            // whereas LORE survives intact in Bedrock's #hover_text!
            boolean needsLoreBackup = true;
            if (customOpt.isPresent()) {
                net.kyori.adventure.text.Component cur = customOpt.get();
                if (!alreadyTagged(cur)) {
                    peItem.setComponent(ctCustom, net.kyori.adventure.text.Component.empty()
                            .append(cur)
                            .append(net.kyori.adventure.text.Component.text(marker)));
                    changed = true;
                }
            } else {
                var itemOpt = peItem.getComponent(ctItem);
                if (itemOpt.isPresent()) {
                    net.kyori.adventure.text.Component cur = itemOpt.get();
                    if (!alreadyTagged(cur)) {
                        peItem.setComponent(ctItem, net.kyori.adventure.text.Component.empty()
                                .append(cur)
                                .append(net.kyori.adventure.text.Component.text(marker)));
                        changed = true;
                    }
                }
            }

            // If downstream plugins (e.g. CraftEngine `<lang:...>`) may rewrite ITEM_NAME after PacketEvents,
            // also embed the 0-width marker in LORE (which Bedrock includes in `#hover_text` for the slot).
            if (needsLoreBackup) {
                var loreOpt = peItem.getComponent(ctLore);
                List<net.kyori.adventure.text.Component> lines = loreOpt.isPresent() && loreOpt.get().getLines() != null
                        ? new ArrayList<>(loreOpt.get().getLines())
                        : new ArrayList<>();
                boolean loreTagged = false;
                for (var line : lines) {
                    if (alreadyTagged(line)) {
                        loreTagged = true;
                        break;
                    }
                }
                if (!loreTagged) {
                    if (lines.isEmpty()) {
                        lines.add(net.kyori.adventure.text.Component.text(marker));
                    } else {
                        int last = lines.size() - 1;
                        lines.set(last, net.kyori.adventure.text.Component.empty()
                                .append(lines.get(last))
                                .append(net.kyori.adventure.text.Component.text(marker)));
                    }
                    peItem.setComponent(ctLore, new com.github.retrooper.packetevents.protocol.component.builtin.item.ItemLore(lines));
                    changed = true;
                }
            }

            return changed;
        }

        private static boolean containsTranslatable(net.kyori.adventure.text.Component comp) {
            if (comp == null) return false;
            if (comp instanceof net.kyori.adventure.text.TranslatableComponent) return true;
            for (var child : comp.children()) {
                if (containsTranslatable(child)) return true;
            }
            return false;
        }

        private static boolean alreadyTagged(net.kyori.adventure.text.Component comp) {
            if (comp == null) return false;
            String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(comp);
            return plain.contains(MARKER_PREFIX);
        }

        private static int resolveFromPacketItem(
                BedrockElytraBridge bridge,
                UUID playerUid,
                com.github.retrooper.packetevents.protocol.item.ItemStack peItem
        ) {
            // 1. PacketEvents ITEM_MODEL component
            try {
                var imOpt = peItem.getComponent(com.github.retrooper.packetevents.protocol.component.ComponentTypes.ITEM_MODEL);
                if (imOpt.isPresent() && imOpt.get() != null) {
                    int hit = bridge.lookupItemModel(imOpt.get().toString());
                    if (hit > 0) return hit;
                }
            } catch (Throwable ignored) {}

            // 2. PacketEvents EQUIPPABLE asset_id component
            try {
                var eqOpt = peItem.getComponent(com.github.retrooper.packetevents.protocol.component.ComponentTypes.EQUIPPABLE);
                if (eqOpt.isPresent() && eqOpt.get() != null && eqOpt.get().getAssetId() != null) {
                    int hit = bridge.lookupEquipAsset(eqOpt.get().getAssetId().toString());
                    if (hit > 0) return hit;
                }
            } catch (Throwable ignored) {}

            // 3. PacketEvents CUSTOM_MODEL_DATA_LISTS / CUSTOM_MODEL_DATA
            try {
                String baseName = peItem.getType() != null && peItem.getType().getName() != null
                        ? peItem.getType().getName().toString()
                        : "minecraft:elytra";
                var cmdListOpt = peItem.getComponent(com.github.retrooper.packetevents.protocol.component.ComponentTypes.CUSTOM_MODEL_DATA_LISTS);
                if (cmdListOpt.isPresent() && cmdListOpt.get() != null && cmdListOpt.get().getFloats() != null
                        && !cmdListOpt.get().getFloats().isEmpty()) {
                    int hit = bridge.lookupBaseAndCmd(baseName, Math.round(cmdListOpt.get().getFloats().get(0)));
                    if (hit > 0) return hit;
                }
            } catch (Throwable ignored) {}

            // 4. Fallback: resolve via live Bukkit chestplate (covers PDC-identified CraftEngine/IA items)
            try {
                Player p = Bukkit.getPlayer(playerUid);
                if (p != null && p.isOnline()) {
                    return bridge.resolveElytraId(p.getInventory().getChestplate());
                }
            } catch (Throwable ignored) {}
            return 0;
        }
    }
}
