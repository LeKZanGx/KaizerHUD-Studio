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
        private final Map<String, ZipEntry> index = new LinkedHashMap<>();

        ZipLayer(Path zipPath) throws IOException {
            this.zip = new ZipFile(zipPath.toFile());
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry ze = en.nextElement();
                if (ze.isDirectory()) continue;
                String norm = norm(ze.getName());
                if (!norm.isEmpty()) index.put(norm, ze);
            }
        }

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

        @Override public void close() throws IOException { zip.close(); }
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

    public void addZip(Path zipPath) throws IOException {
        if (Files.isRegularFile(zipPath)) {
            layers.add(new ZipLayer(zipPath));
        }
    }

    public void addDirectory(Path dirPath) throws IOException {
        if (Files.isDirectory(dirPath)) {
            layers.add(new DirLayer(dirPath));
        }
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

    /** Reads a PNG texture by Minecraft texture reference ("ns:path" or "path" -> assets/<ns>/textures/<path>.png). */
    public BufferedImage readTexture(String ref) {
        if (ref == null || ref.isBlank()) return null;
        String[] nsPath = splitId(ref);
        String p = nsPath[1];
        if (p.endsWith(".png")) p = p.substring(0, p.length() - 4);
        String full = "assets/" + nsPath[0] + "/textures/" + p + ".png";
        byte[] bytes = readBytes(full);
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
