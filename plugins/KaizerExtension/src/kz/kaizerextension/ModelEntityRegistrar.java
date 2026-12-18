package kz.kaizerextension;

import org.geysermc.geyser.api.entity.custom.CustomEntityDefinition;
import org.geysermc.geyser.api.entity.data.GeyserEntityDataTypes;
import org.geysermc.geyser.api.event.java.ServerSpawnEntityEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineEntitiesEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineEntityPropertiesEvent;
import org.geysermc.geyser.api.util.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Registers native 1-entity-per-model Bedrock custom entities ({@code kaizer_meg:<model_id>})
 * discovered from {@code kaizer_models.json} inside loaded J2B {@code .mcpack} bundles.
 *
 * <p>Uses 100% official Geyser 2.12+ Custom Entity APIs (zero {@code GeyserUtils} dependency):
 * each model gets a deterministic slot in {@code [1_900_000_000, 2_000_000_000)} so
 * {@code KaizerCore}'s {@code BedrockModelBridge} can spawn 1 single Bedrock entity per
 * ModelEngine mob (instead of 45+ bone entities) with native GPU skeletal animations and
 * {@code overlay_color} red hurt flashes driven by {@code kaizer:tint}.</p>
 */
final class ModelEntityRegistrar {

    static final String NAMESPACE = "kaizer_meg";
    static final int MODEL_ID_MIN = 1_900_000_000;
    static final int MODEL_ID_MAX = 2_000_000_000;
    static final int SLOTS_PER_MODEL = 20_000;
    static final int BITMASK_BITS = 19;
    static final int BITMASK_MAX = (1 << BITMASK_BITS) - 1; // 524,287 (< 1M so Geyser never warns)
    static final int TINT_MAX = 262_144;       // 0 = untinted, 1..262144 = 1 + 18-bit RGB

    record ModelSpec(String modelId, int animCount, int boneCount) {
        int animWords() {
            return Math.max(1, (animCount + BITMASK_BITS - 1) / BITMASK_BITS);
        }

        int boneWords() {
            return boneCount <= 0 ? 0 : (boneCount + BITMASK_BITS - 1) / BITMASK_BITS;
        }
    }

    /**
     * KaizerCore names the model in the proxy entity's UUID: high 64 bits = {@link #modelHash},
     * low 64 bits start with this marker. Keep in step with KaizerCore's {@code BedrockModelBridge}.
     */
    static final long UUID_MARKER = 0x4B5A4D47L; // "KZMG"

    private final TreeMap<String, ModelSpec> specsByModelId = new TreeMap<>();
    private final List<CustomEntityDefinition> defsBySlot = new ArrayList<>();
    private final Map<Long, CustomEntityDefinition> defsByHash = new java.util.HashMap<>();
    private final java.util.Set<Long> warnedHashes = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicInteger hiddenSpawns = new java.util.concurrent.atomic.AtomicInteger();

    /** FNV-1a 64 of {@code kaizer_meg:<model id>} (lower case) */
    static long modelHash(String modelId) {
        long h = 0xcbf29ce484222325L;
        for (byte b : (NAMESPACE + ":" + modelId.toLowerCase(java.util.Locale.ROOT)).getBytes(StandardCharsets.UTF_8)) {
            h ^= (b & 0xff);
            h *= 0x100000001b3L;
        }
        return h;
    }

    static boolean isNamedProxy(java.util.UUID uuid) {
        return uuid != null && (uuid.getLeastSignificantBits() >>> 32) == UUID_MARKER;
    }

    /** True for entity ids KaizerCore uses for its model stand-ins */
    static boolean inModelRange(int entityId) {
        return entityId >= MODEL_ID_MIN && entityId < MODEL_ID_MAX;
    }

    void scanPacks(Path dataFolder) {
        specsByModelId.clear();
        if (dataFolder == null) return;

        // 1. Scan Geyser's main packs/ folder (e.g. plugins/Geyser-Spigot/packs/)
        Path extParent = dataFolder.getParent();
        if (extParent != null && extParent.getParent() != null) {
            scanPacksDir(extParent.getParent().resolve("packs"));
        }
        // 2. Scan extensions/KaizerExtension/packs/ (higher priority overlay)
        scanPacksDir(dataFolder.resolve("packs"));
        // 3. Optional loose kaizer_models.json inside extensions/KaizerExtension/
        Path loose = dataFolder.resolve("kaizer_models.json");
        if (Files.isRegularFile(loose)) {
            try {
                parseManifestJson(Files.readString(loose, StandardCharsets.UTF_8));
            } catch (IOException ignored) {}
        }
    }

    private void scanPacksDir(Path dir) {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase();
                        return n.endsWith(".mcpack") || n.endsWith(".zip");
                    })
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
            for (Path file : files) {
                try (ZipFile zip = new ZipFile(file.toFile())) {
                    ZipEntry entry = zip.getEntry("kaizer_models.json");
                    if (entry != null) {
                        try (InputStream in = zip.getInputStream(entry)) {
                            parseManifestJson(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (IOException ignored) {}
    }

    /**
     * Zero-dependency parser for {@code kaizer_models.json}:
     * <pre>{ "models": { "skeleton_boss": { "animations": [...], "bones": [...] }, ... } }</pre>
     */
    private void parseManifestJson(String json) {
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
            String key = body.substring(q1 + 1, q2).trim();
            int colon = body.indexOf(':', q2 + 1);
            if (colon < 0) break;
            int innerStart = body.indexOf('{', colon + 1);
            if (innerStart < 0) break;
            int innerEnd = findMatchingBrace(body, innerStart);
            if (innerEnd < 0) break;
            String inner = body.substring(innerStart + 1, innerEnd);

            int animCount = countArrayStrings(inner, "\"animations\"");
            int boneCount = countArrayStrings(inner, "\"bones\"");
            if (!key.isEmpty()) {
                specsByModelId.put(key.toLowerCase(), new ModelSpec(key.toLowerCase(), animCount, boneCount));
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

    private static final Pattern QUOTED_STR = Pattern.compile("\"([^\"\\\\]|\\\\.)*\"");

    private static int countArrayStrings(String block, String fieldName) {
        int idx = block.indexOf(fieldName);
        if (idx < 0) return 0;
        int arrStart = block.indexOf('[', idx + fieldName.length());
        if (arrStart < 0) return 0;
        int arrEnd = block.indexOf(']', arrStart + 1);
        if (arrEnd < 0) return 0;
        String slice = block.substring(arrStart + 1, arrEnd);
        int count = 0;
        Matcher m = QUOTED_STR.matcher(slice);
        while (m.find()) count++;
        return count;
    }

    void registerEntities(GeyserDefineEntitiesEvent event) {
        defsBySlot.clear();
        defsByHash.clear();
        for (Map.Entry<String, ModelSpec> entry : specsByModelId.entrySet()) {
            Identifier id = Identifier.of(NAMESPACE + ":" + entry.getKey());
            CustomEntityDefinition def = CustomEntityDefinition.of(id);
            event.register(def);
            defsBySlot.add(def);
            defsByHash.put(modelHash(entry.getKey()), def);
        }
    }

    /** What a KaizerCore model stand-in becomes: the model, or null (= show nothing, never the stand-in pig) */
    CustomEntityDefinition resolve(int entityId, java.util.UUID uuid) {
        if (!inModelRange(entityId)) return null;
        if (isNamedProxy(uuid)) {
            // KaizerCore 1.1.5+: by name, whatever order the packs were scanned in
            return defsByHash.get(uuid.getMostSignificantBits());
        }
        // older KaizerCore: by position in the sorted model list
        int slot = (entityId - MODEL_ID_MIN) / SLOTS_PER_MODEL;
        return slot >= 0 && slot < defsBySlot.size() ? defsBySlot.get(slot) : null;
    }

    void registerProperties(GeyserDefineEntityPropertiesEvent event) {
        for (ModelSpec spec : specsByModelId.values()) {
            Identifier id = Identifier.of(NAMESPACE + ":" + spec.modelId());
            int aWords = spec.animWords();
            int bWords = spec.boneWords();
            // Respect Bedrock's 32-property cap per entity
            if (aWords + bWords + 1 > 32) {
                bWords = 0;
            }
            for (int w = 0; w < aWords; w++) {
                event.registerIntegerProperty(id, Identifier.of("kaizer:a" + w), 0, BITMASK_MAX, 0);
            }
            for (int w = 0; w < bWords; w++) {
                event.registerIntegerProperty(id, Identifier.of("kaizer:b" + w), 0, BITMASK_MAX, BITMASK_MAX);
            }
            event.registerIntegerProperty(id, Identifier.of("kaizer:tint"), 0, TINT_MAX, 0);
        }
    }

    /**
     * A KaizerCore model stand-in: turns it into its {@code kaizer_meg:*} entity, or cancels it when this
     * Geyser does not know the model (pack missing or changed since Geyser started), so Bedrock players never
     * see the stand-in pig. Returns true when the entity id was one of ours.
     */
    boolean handleSpawn(ServerSpawnEntityEvent event, java.util.function.Consumer<String> warn) {
        int id = event.entityId();
        if (!inModelRange(id)) return false;
        CustomEntityDefinition def = resolve(id, event.uuid());
        if (def == null) {
            event.setCancelled(true);
            hiddenSpawns.incrementAndGet();
            long key = isNamedProxy(event.uuid()) ? event.uuid().getMostSignificantBits() : -1L - (id - MODEL_ID_MIN) / SLOTS_PER_MODEL;
            if (warn != null && warnedHashes.add(key)) {
                warn.accept("A KaizerCore model is not registered in Geyser, so Bedrock players do not see it ("
                        + (isNamedProxy(event.uuid()) ? "model hash " + Long.toHexString(key) : "list slot " + ((id - MODEL_ID_MIN) / SLOTS_PER_MODEL))
                        + "; " + defsBySlot.size() + " models registered). Put the same J2B .mcpack in Geyser's packs folder"
                        + " (or extensions/KaizerExtension/packs) and restart Geyser. KaizerCore's log names the model.");
            }
            return true;
        }
        event.definition(def);
        // Zero hitbox so melee attacks hit ModelEngine's real INTERACTION hitbox cleanly
        event.preSpawnConsumer(entity -> {
            entity.override(GeyserEntityDataTypes.WIDTH, 0.0f);
            entity.override(GeyserEntityDataTypes.HEIGHT, 0.0f);
            entity.override(GeyserEntityDataTypes.HITBOXES, List.of());
        });
        return true;
    }

    int hiddenSpawns() {
        return hiddenSpawns.get();
    }

    int registeredCount() {
        return defsBySlot.size();
    }

    List<String> modelIds() {
        return new ArrayList<>(specsByModelId.keySet());
    }
}
