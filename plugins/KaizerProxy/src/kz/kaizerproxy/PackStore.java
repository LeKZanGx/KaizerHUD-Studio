package kz.kaizerproxy;

import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Bedrock packs published by KaizerCore's Live Sync (menus, HUD), received in chunks and kept in
 * {@code plugins/kaizerproxy/packs/} so they are handed out again after a proxy restart.
 */
final class PackStore {

    private final Path dir;
    private final Logger logger;
    /** name -> saved pack file */
    private final Map<String, Path> saved = new ConcurrentHashMap<>();
    /** name -> pack being received */
    private final Map<String, Incoming> incoming = new ConcurrentHashMap<>();

    private static final class Incoming {
        byte[] bytes;
        String sha1;
        int expectedSize = -1;
        int receivedBytes = 0;
        boolean endReceived = false;
        final Map<Integer, byte[]> earlyChunks = new java.util.HashMap<>();
    }

    private static final int MAX_PACK = 256 * 1024 * 1024;

    PackStore(Path dir, Logger logger) {
        this.dir = dir;
        this.logger = logger;
    }

    void loadSaved() {
        try {
            Files.createDirectories(dir);
            try (Stream<Path> s = Files.list(dir)) {
                s.filter(p -> p.getFileName().toString().endsWith(".mcpack"))
                        .forEach(p -> saved.put(nameOf(p), p));
            }
        } catch (IOException e) {
            logger.warn("Could not read {}: {}", dir, e.toString());
        }
    }

    int count() {
        return saved.size();
    }

    Iterable<Path> files() {
        return saved.values();
    }

    void begin(String name, int size, String sha1) {
        if (size <= 0 || size > MAX_PACK) return;
        Incoming in = incoming.computeIfAbsent(name, k -> new Incoming());
        synchronized (in) {
            in.bytes = new byte[size];
            in.expectedSize = size;
            in.sha1 = sha1;
            in.receivedBytes = 0;
            if (!in.earlyChunks.isEmpty()) {
                for (Map.Entry<Integer, byte[]> e : in.earlyChunks.entrySet()) {
                    applyChunk(in, e.getKey(), e.getValue());
                }
                in.earlyChunks.clear();
            }
        }
    }

    boolean chunk(String name, int off, byte[] bytes) {
        Incoming in = incoming.computeIfAbsent(name, k -> new Incoming());
        synchronized (in) {
            if (in.bytes == null) {
                if (off >= 0 && bytes.length > 0 && in.earlyChunks.size() < 20000) {
                    in.earlyChunks.put(off, bytes);
                }
                return false;
            }
            applyChunk(in, off, bytes);
            if (in.endReceived && in.receivedBytes >= in.expectedSize) {
                incoming.remove(name, in);
                return finalizePack(name, in);
            }
            return false;
        }
    }

    private static void applyChunk(Incoming in, int off, byte[] bytes) {
        if (off < 0 || off + bytes.length > in.bytes.length) return;
        System.arraycopy(bytes, 0, in.bytes, off, bytes.length);
        in.receivedBytes += bytes.length;
    }

    /** @return true when the pack arrived whole and was saved */
    boolean end(String name) {
        Incoming in = incoming.computeIfAbsent(name, k -> new Incoming());
        synchronized (in) {
            in.endReceived = true;
            if (in.bytes == null || in.receivedBytes < in.expectedSize) {
                // Remaining chunks are still executing on other Velocity threads; finalize when last chunk lands
                return false;
            }
            incoming.remove(name, in);
            return finalizePack(name, in);
        }
    }

    private boolean finalizePack(String name, Incoming in) {
        try {
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(in.bytes));
            if (!sha.equalsIgnoreCase(in.sha1)) {
                logger.warn("Bedrock pack \"{}\" arrived damaged (checksum differs): not used.", name);
                return false;
            }
            // Support Geyser-Velocity/packs/ delivery from KaizerConverter (e.g. "geyserpack:kaizerj2b")
            // so Geyser + KaizerExtension scan kaizer_models.json & kaizer_elytras.json cleanly on boot.
            if (name.startsWith("geyserpack:")) {
                String rawPack = name.substring("geyserpack:".length()).replaceAll("[^A-Za-z0-9_.-]", "_");
                if (!rawPack.endsWith(".mcpack")) rawPack += ".mcpack";
                Path pluginsRoot = dir.getParent() != null ? dir.getParent().getParent() : null;
                if (pluginsRoot == null) return false;
                Path packsDir = pluginsRoot.resolve("Geyser-Velocity").resolve("packs");
                Files.createDirectories(packsDir);
                Path file = packsDir.resolve(rawPack);
                Path tmp = packsDir.resolve(rawPack + ".tmp");
                Files.write(tmp, in.bytes);
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                logger.info("Saved Geyser resource pack \"{}\" ({} B) -> {} (restart proxy to activate)", rawPack, in.bytes.length, file);
                return true;
            }
            // Support Geyser custom_mappings sync from KaizerConverter (e.g. "mapping:geyser_item_mappings.json")
            if (name.startsWith("mapping:")) {
                String rawFile = name.substring("mapping:".length()).replaceAll("[^A-Za-z0-9_.-]", "_");
                if (!rawFile.endsWith(".json") && !rawFile.endsWith(".yml")) return false;
                Path pluginsRoot = dir.getParent() != null ? dir.getParent().getParent() : null;
                if (pluginsRoot == null) return false;
                Path mapDir = pluginsRoot.resolve("Geyser-Velocity").resolve("custom_mappings");
                Files.createDirectories(mapDir);
                Path file = mapDir.resolve(rawFile);
                Path tmp = mapDir.resolve(rawFile + ".tmp");
                Files.write(tmp, in.bytes);
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                logger.info("Saved Geyser custom mapping \"{}\" ({} B) -> {}", rawFile, in.bytes.length, file);
                return true;
            }
            Files.createDirectories(dir);
            Path file = dir.resolve(fileName(name));
            Path tmp = dir.resolve(fileName(name) + ".tmp");
            Files.write(tmp, in.bytes);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            saved.put(nameOf(file), file);   // the same key loadSaved() uses after a restart
            return true;
        } catch (Exception e) {
            logger.warn("Could not save Bedrock pack \"{}\": {}", name, e.toString());
            return false;
        }
    }

    /** "menus:kaizerui" -> "menus_kaizerui.mcpack" */
    private static String fileName(String name) {
        return name.replaceAll("[^A-Za-z0-9_.-]", "_") + ".mcpack";
    }

    private static String nameOf(Path p) {
        String f = p.getFileName().toString();
        return f.substring(0, f.length() - ".mcpack".length());
    }
}
