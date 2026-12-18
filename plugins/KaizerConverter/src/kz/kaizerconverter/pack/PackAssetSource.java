package kz.kaizerconverter.pack;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import kz.kaizerconverter.scan.SourceScanner;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Server-side layered Java Resource Pack resolver (Rainbow {@code AssetResolver} equivalent,
 * pure Java with zero Minecraft client dependency).
 * <p>
 * Merges multiple ZIPs and/or folders in order — later layers override earlier ones just like
 * Minecraft's resource pack stack. Reads lazily on demand and caches parsed JSON models safely.
 */
public final class PackAssetSource implements Closeable {

    private interface Layer extends Closeable {
        boolean has(String path);
        byte[] read(String path) throws IOException;
        Set<String> listPrefix(String prefix);
    }

    private static final class ZipLayer implements Layer {
        private final ZipFile zip;
        private final boolean ownsZip;
        private final String stripPrefix;
        private final Map<String, ZipEntry> index = new LinkedHashMap<>();

        ZipLayer(Path zipPath) throws IOException {
            this(new ZipFile(zipPath.toFile()), true, "");
        }

        ZipLayer(ZipFile sharedZip, boolean ownsZip, String stripPrefix) {
            this.zip = sharedZip;
            this.ownsZip = ownsZip;
            this.stripPrefix = norm(stripPrefix);
            String pfx = this.stripPrefix.isEmpty() ? "" : (this.stripPrefix.endsWith("/") ? this.stripPrefix : this.stripPrefix + "/");
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                if (ze.isDirectory()) continue;
                String norm = norm(ze.getName());
                if (norm.isEmpty()) continue;
                if (pfx.isEmpty()) {
                    index.put(norm, ze);
                } else if (norm.startsWith(pfx)) {
                    String stripped = norm.substring(pfx.length());
                    if (!stripped.isEmpty()) index.put(stripped, ze);
                }
            }
        }

        boolean isEmpty() { return index.isEmpty(); }
        ZipFile zipFile() { return zip; }

        @Override public boolean has(String path) { return index.containsKey(norm(path)); }

        @Override
        public byte[] read(String path) throws IOException {
            ZipEntry ze = index.get(norm(path));
            if (ze == null) return null;
            try (InputStream in = zip.getInputStream(ze)) {
                return in.readAllBytes();
            }
        }

        @Override
        public Set<String> listPrefix(String prefix) {
            String p = norm(prefix);
            Set<String> out = new LinkedHashSet<>();
            for (String k : index.keySet()) {
                if (k.startsWith(p)) out.add(k);
            }
            return out;
        }

        @Override
        public void close() throws IOException {
            if (ownsZip) zip.close();
        }
    }

    private static final class DirLayer implements Layer {
        private final Path root;
        private final Set<String> index = new LinkedHashSet<>();

        DirLayer(Path root) throws IOException {
            this.root = root;
            if (Files.isDirectory(root)) {
                try (Stream<Path> s = Files.walk(root)) {
                    s.filter(Files::isRegularFile).forEach(f -> {
                        String rel = norm(root.relativize(f).toString());
                        if (!rel.isEmpty()) index.add(rel);
                    });
                }
            }
        }

        boolean isEmpty() { return index.isEmpty(); }

        @Override public boolean has(String path) { return index.contains(norm(path)); }

        @Override
        public byte[] read(String path) throws IOException {
            String n = norm(path);
            if (!index.contains(n)) return null;
            return Files.readAllBytes(root.resolve(n));
        }

        @Override
        public Set<String> listPrefix(String prefix) {
            String p = norm(prefix);
            Set<String> out = new LinkedHashSet<>();
            for (String k : index) {
                if (k.startsWith(p)) out.add(k);
            }
            return out;
        }

        @Override public void close() {}
    }

    private final List<Layer> layers = new ArrayList<>();
    private final Map<String, Optional<JsonObject>> jsonCache = new ConcurrentHashMap<>();
    private volatile Map<String, String> spriteAliases;

    public void addZip(Path zipPath) throws IOException {
        if (Files.isRegularFile(zipPath)) {
            ZipLayer root = new ZipLayer(zipPath);
            layers.add(root);
            mountPackOverlays(root, null);
            invalidateCaches();
        }
    }

    public void addDirectory(Path dirPath) throws IOException {
        if (Files.isDirectory(dirPath)) {
            DirLayer root = new DirLayer(dirPath);
            layers.add(root);
            mountPackOverlays(root, dirPath);
            invalidateCaches();
        }
    }

    private void invalidateCaches() {
        jsonCache.clear();
        spriteAliases = null;
    }

    /**
     * Reads {@code pack.mcmeta} {@code overlays.entries[]} (ItemsAdder 4 {@code ia_overlay_*}, Nexo, etc.)
     * and mounts modern 1.21.4+ overlay directories as layered virtual {@code assets/} overrides.
     */
    private void mountPackOverlays(Layer rootLayer, Path dirRoot) {
        if (!rootLayer.has("pack.mcmeta")) return;
        try {
            byte[] b = rootLayer.read("pack.mcmeta");
            if (b == null) return;
            JsonElement el = JsonParser.parseString(new String(b, StandardCharsets.UTF_8));
            if (!el.isJsonObject()) return;
            JsonObject meta = el.getAsJsonObject();
            if (!meta.has("overlays") || !meta.get("overlays").isJsonObject()) return;
            JsonObject overlays = meta.getAsJsonObject("overlays");
            if (!overlays.has("entries") || !overlays.get("entries").isJsonArray()) return;

            for (JsonElement ee : overlays.getAsJsonArray("entries")) {
                if (!ee.isJsonObject()) continue;
                JsonObject eo = ee.getAsJsonObject();
                if (!eo.has("directory") || !eo.get("directory").isJsonPrimitive()) continue;
                String dir = norm(eo.get("directory").getAsString());
                if (dir.isEmpty()) continue;
                // Skip pre-1.21.2 legacy overlays (e.g., modelengine_1_19_4) and pure shader/hud overlays
                int maxFmt = parseMaxOverlayFormat(eo);
                if (maxFmt > 0 && maxFmt < 42) continue;
                String loDir = dir.toLowerCase(Locale.ROOT);
                if (loDir.startsWith("betterhud_") || loDir.startsWith("modelengine_")) continue;

                if (rootLayer instanceof ZipLayer zl) {
                    ZipLayer ov = new ZipLayer(zl.zipFile(), false, dir);
                    if (!ov.isEmpty()) layers.add(ov);
                } else if (dirRoot != null) {
                    Path ovDir = dirRoot.resolve(dir);
                    if (Files.isDirectory(ovDir)) {
                        DirLayer ov = new DirLayer(ovDir);
                        if (!ov.isEmpty()) layers.add(ov);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static int parseMaxOverlayFormat(JsonObject eo) {
        if (eo.has("max_format") && eo.get("max_format").isJsonPrimitive()) {
            try { return eo.get("max_format").getAsInt(); } catch (Exception ignored) {}
        }
        if (eo.has("formats")) {
            JsonElement f = eo.get("formats");
            if (f.isJsonPrimitive()) {
                try { return f.getAsInt(); } catch (Exception ignored) {}
            } else if (f.isJsonArray() && f.getAsJsonArray().size() >= 2) {
                try { return f.getAsJsonArray().get(1).getAsInt(); } catch (Exception ignored) {}
            } else if (f.isJsonObject() && f.getAsJsonObject().has("max_inclusive")) {
                try { return f.getAsJsonObject().get("max_inclusive").getAsInt(); } catch (Exception ignored) {}
            }
        }
        return 9999;
    }

    private Map<String, String> getSpriteAliases() {
        Map<String, String> cached = this.spriteAliases;
        if (cached != null) return cached;
        Map<String, String> map = new LinkedHashMap<>();
        // Scan all atlases/*.json across EVERY layer (bottom -> top) so ItemsAdder 4 "ia:641" aliases resolve cleanly
        for (Layer layer : layers) {
            for (String p : layer.listPrefix("assets/")) {
                if (!p.contains("/atlases/") || !p.endsWith(".json")) continue;
                try {
                    byte[] b = layer.read(p);
                    if (b == null) continue;
                    JsonElement el = JsonParser.parseString(new String(b, StandardCharsets.UTF_8));
                    if (!el.isJsonObject()) continue;
                    JsonObject root = el.getAsJsonObject();
                    if (!root.has("sources") || !root.get("sources").isJsonArray()) continue;
                    for (JsonElement se : root.getAsJsonArray("sources")) {
                        if (!se.isJsonObject()) continue;
                        JsonObject so = se.getAsJsonObject();
                        String type = so.has("type") && so.get("type").isJsonPrimitive()
                                ? so.get("type").getAsString().toLowerCase(Locale.ROOT) : "";
                        if (!type.equals("single") && !type.equals("minecraft:single")) continue;
                        if (!so.has("sprite") || !so.has("resource")) continue;
                        String sprite = canonicalTexRef(so.get("sprite").getAsString());
                        String resource = canonicalTexRef(so.get("resource").getAsString());
                        if (!sprite.isEmpty() && !resource.isEmpty() && !sprite.equals(resource)) {
                            map.put(sprite, resource);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        this.spriteAliases = map;
        return map;
    }

    private static String canonicalTexRef(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String[] nsPath = splitId(raw);
        String p = nsPath[1];
        if (p.endsWith(".png")) p = p.substring(0, p.length() - 4);
        return nsPath[0] + ":" + p;
    }

    /**
     * Resolves a Minecraft texture reference (including ItemsAdder 4 {@code atlases/*.json} sprite aliases
     * like {@code "ia:641" -> "plny_aurion_set:sword"}) to its actual {@code assets/<ns>/textures/<path>.png} path.
     */
    public String resolveTexturePath(String ref) {
        if (ref == null || ref.isBlank()) return null;
        String cur = canonicalTexRef(ref);
        Map<String, String> aliases = getSpriteAliases();
        for (int hop = 0; hop < 4; hop++) {
            String next = aliases.get(cur);
            if (next == null || next.equals(cur)) break;
            cur = next;
        }
        String[] nsPath = splitId(cur);
        return "assets/" + nsPath[0] + "/textures/" + nsPath[1] + ".png";
    }

    /** Reads JSON objects for {@code path} across ALL layers (bottom to top) for merging multi-overlay item maps. */
    public List<JsonObject> readAllJsonLayers(String path) {
        String n = norm(path);
        List<JsonObject> out = new ArrayList<>();
        for (Layer layer : layers) {
            if (!layer.has(n)) continue;
            try {
                byte[] b = layer.read(n);
                if (b == null) continue;
                JsonElement el = JsonParser.parseString(new String(b, StandardCharsets.UTF_8));
                if (el.isJsonObject()) out.add(el.getAsJsonObject());
            } catch (Throwable ignored) {}
        }
        return out;
    }

    public void addDetected(List<SourceScanner.DetectedPack> packs) throws IOException {
        for (SourceScanner.DetectedPack dp : packs) {
            if (dp.isZip()) addZip(dp.path());
            else addDirectory(dp.path());
        }
    }

    public boolean exists(String path) {
        String n = norm(path);
        for (int i = layers.size() - 1; i >= 0; i--) {
            if (layers.get(i).has(n)) return true;
        }
        return false;
    }

    public byte[] readBytes(String path) {
        String n = norm(path);
        for (int i = layers.size() - 1; i >= 0; i--) {
            if (layers.get(i).has(n)) {
                try {
                    return layers.get(i).read(n);
                } catch (IOException ignored) {}
            }
        }
        return null;
    }

    public Optional<JsonObject> readJson(String path) {
        String n = norm(path);
        return jsonCache.computeIfAbsent(n, k -> {
            byte[] b = readBytes(k);
            if (b == null) return Optional.empty();
            try {
                JsonElement el = JsonParser.parseString(new String(b, StandardCharsets.UTF_8));
                return el.isJsonObject() ? Optional.of(el.getAsJsonObject()) : Optional.empty();
            } catch (Exception e) {
                return Optional.empty();
            }
        });
    }

    /** Reads raw PNG bytes for a Minecraft texture reference (auto-resolving ItemsAdder 4 atlas sprite aliases). */
    public byte[] readTextureBytes(String ref) {
        String full = resolveTexturePath(ref);
        return full == null ? null : readBytes(full);
    }

    /** Reads the {@code .png.mcmeta} JSON for a texture reference (auto-resolving atlas sprite aliases). */
    public Optional<JsonObject> readTextureMcmeta(String ref) {
        String full = resolveTexturePath(ref);
        return full == null ? Optional.empty() : readJson(full + ".mcmeta");
    }

    /** Reads a PNG texture by Minecraft texture reference ("ns:path" or "ia:641" -> assets/<ns>/textures/<path>.png). */
    public BufferedImage readTexture(String ref) {
        byte[] bytes = readTextureBytes(ref);
        if (bytes == null) return null;
        try {
            return ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (IOException e) {
            return null;
        }
    }

    /** Reads a JSON model ("ns:item/foo" -> assets/<ns>/models/item/foo.json). */
    public Optional<JsonObject> readModel(String ref) {
        if (ref == null || ref.isBlank()) return Optional.empty();
        String[] nsPath = splitId(ref);
        String p = nsPath[1];
        if (p.endsWith(".json")) p = p.substring(0, p.length() - 5);
        return readJson("assets/" + nsPath[0] + "/models/" + p + ".json");
    }

    /** Reads a 1.21.4+ client item definition ("ns:foo" -> assets/<ns>/items/foo.json). */
    public Optional<JsonObject> readClientItem(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        String[] nsPath = splitId(id);
        String p = nsPath[1];
        if (p.endsWith(".json")) p = p.substring(0, p.length() - 5);
        return readJson("assets/" + nsPath[0] + "/items/" + p + ".json");
    }

    /** Lists all paths across all layers matching a prefix (e.g., "assets/"). */
    public Set<String> listAll(String prefix) {
        Set<String> out = new LinkedHashSet<>();
        for (Layer l : layers) {
            out.addAll(l.listPrefix(prefix));
        }
        return Collections.unmodifiableSet(out);
    }

    /** Lists every 1.21.4+ client item ID ("ns:key") found in {@code assets/<ns>/items/<key>.json}. */
    public List<String> listClientItemIds() {
        List<String> out = new ArrayList<>();
        for (String p : listAll("assets/")) {
            if (!p.endsWith(".json")) continue;
            int idx = p.indexOf("/items/");
            if (idx <= 7) continue;
            String ns = p.substring(7, idx);
            String key = p.substring(idx + 7, p.length() - 5);
            if (!ns.isEmpty() && !key.isEmpty()) {
                out.add(ns + ":" + key);
            }
        }
        Collections.sort(out);
        return out;
    }

    /** Lists every model ID ("ns:path") found in {@code assets/<ns>/models/<path>.json}. */
    public List<String> listModelIds() {
        List<String> out = new ArrayList<>();
        for (String p : listAll("assets/")) {
            if (!p.endsWith(".json")) continue;
            int idx = p.indexOf("/models/");
            if (idx <= 7) continue;
            String ns = p.substring(7, idx);
            String key = p.substring(idx + 8, p.length() - 5);
            if (!ns.isEmpty() && !key.isEmpty()) {
                out.add(ns + ":" + key);
            }
        }
        Collections.sort(out);
        return out;
    }

    public static String[] splitId(String raw) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        int col = s.indexOf(':');
        if (col < 0) return new String[]{"minecraft", s};
        return new String[]{s.substring(0, col), s.substring(col + 1)};
    }

    public static String norm(String p) {
        if (p == null) return "";
        String s = p.replace('\\', '/');
        while (s.startsWith("/")) s = s.substring(1);
        return s;
    }

    @Override
    public void close() {
        jsonCache.clear();
        for (Layer l : layers) {
            try { l.close(); } catch (IOException ignored) {}
        }
        layers.clear();
    }
}
