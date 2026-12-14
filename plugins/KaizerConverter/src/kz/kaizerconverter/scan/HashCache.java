package kz.kaizerconverter.scan;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Persistent SHA-256 module cache ({@code plugins/KaizerConverter/cache.json})
 * so unchanged packs/plugins are skipped in milliseconds.
 */
public final class HashCache {

    public record Entry(String sha256, long updatedAtMs, int assetCount, String outputFile) {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final Path file;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private String buildSignature = "";

    public HashCache(Path file) {
        this.file = file;
    }

    /**
     * Ensures cached hashes belong to the current {@code KaizerConverter} JAR build.
     * When the plugin JAR is updated, stale module hashes are cleared automatically.
     */
    public synchronized boolean ensureBuildSignature(String sig) {
        if (sig == null || sig.isEmpty()) return false;
        if (!sig.equals(this.buildSignature)) {
            boolean hadEntries = !entries.isEmpty();
            this.buildSignature = sig;
            entries.clear();
            save();
            return hadEntries;
        }
        return false;
    }

    public synchronized void load() {
        entries.clear();
        buildSignature = "";
        if (!Files.isRegularFile(file)) return;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.has("_buildSignature") && root.get("_buildSignature").isJsonPrimitive()) {
                buildSignature = root.get("_buildSignature").getAsString();
            }
            for (Map.Entry<String, JsonElement> e : root.entrySet()) {
                if (e.getKey().startsWith("_") || !e.getValue().isJsonObject()) continue;
                JsonObject o = e.getValue().getAsJsonObject();
                entries.put(e.getKey(), new Entry(
                        o.has("sha256") ? o.get("sha256").getAsString() : "",
                        o.has("updatedAtMs") ? o.get("updatedAtMs").getAsLong() : 0L,
                        o.has("assetCount") ? o.get("assetCount").getAsInt() : 0,
                        o.has("outputFile") ? o.get("outputFile").getAsString() : ""
                ));
            }
        } catch (Exception ignored) {
            entries.clear();
        }
    }

    public synchronized boolean isUpToDate(String module, String currentHash, Path expectedOutput) {
        if (currentHash == null || currentHash.isEmpty()) return false;
        Entry prev = entries.get(module);
        if (prev == null || !currentHash.equals(prev.sha256())) return false;
        return expectedOutput == null || Files.isRegularFile(expectedOutput);
    }

    public synchronized Entry get(String module) {
        return entries.get(module);
    }

    public synchronized void record(String module, String sha256, int assetCount, String outputFile) {
        entries.put(module, new Entry(sha256, System.currentTimeMillis(), assetCount, outputFile == null ? "" : outputFile));
        save();
    }

    public synchronized void clear() {
        entries.clear();
        save();
    }

    public synchronized void save() {
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            JsonObject root = new JsonObject();
            if (buildSignature != null && !buildSignature.isEmpty()) {
                root.addProperty("_buildSignature", buildSignature);
            }
            for (Map.Entry<String, Entry> e : entries.entrySet()) {
                JsonObject o = new JsonObject();
                o.addProperty("sha256", e.getValue().sha256());
                o.addProperty("updatedAtMs", e.getValue().updatedAtMs());
                o.addProperty("assetCount", e.getValue().assetCount());
                o.addProperty("outputFile", e.getValue().outputFile());
                root.add(e.getKey(), o);
            }
            Files.writeString(file, GSON.toJson(root), StandardCharsets.UTF_8);
        } catch (IOException ignored) {}
    }
}
