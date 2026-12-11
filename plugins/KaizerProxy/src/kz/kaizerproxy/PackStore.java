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

    private record Incoming(byte[] bytes, String sha1) {}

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
        incoming.put(name, new Incoming(new byte[size], sha1));
    }

    void chunk(String name, int off, byte[] bytes) {
        Incoming in = incoming.get(name);
        if (in == null || off < 0 || off + bytes.length > in.bytes.length) return;
        System.arraycopy(bytes, 0, in.bytes, off, bytes.length);
    }

    /** @return true when the pack arrived whole and was saved */
    boolean end(String name) {
        Incoming in = incoming.remove(name);
        if (in == null) return false;
        try {
            String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(in.bytes));
            if (!sha.equalsIgnoreCase(in.sha1)) {
                logger.warn("Bedrock pack \"{}\" arrived damaged (checksum differs): not used.", name);
                return false;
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
