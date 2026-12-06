package kz.kaizerextension;

import org.geysermc.geyser.api.event.lifecycle.GeyserDefineEntityPropertiesEvent;
import org.geysermc.geyser.api.util.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Registers the {@code kaizer:elytra} integer entity property on {@code minecraft:player} via
 * Geyser 2.12+ {@link GeyserDefineEntityPropertiesEvent}.
 *
 * <p>Because Geyser's {@code GliderUtils.toBedrockChest} replaces custom gliders in the chest
 * armor slot with vanilla {@code minecraft:elytra} so Bedrock client-side gliding works,
 * J2B overrides {@code attachables/elytra.json} to read {@code q.property('kaizer:elytra')}
 * and swap textures (static/animated) and 3D wing geometries seamlessly.</p>
 */
final class ElytraPropertyRegistrar {

    static final Identifier PLAYER_ID = Identifier.of("minecraft:player");
    static final Identifier PROP_ELYTRA = Identifier.of("kaizer:elytra");
    static final int DEFAULT_MAX_ID = 1024;
    private static final Pattern MAX_ID_PAT = Pattern.compile("\"max_id\"\\s*:\\s*(\\d+)");

    private int scannedMaxId = 0;
    private int registeredMaxId = 0;
    private boolean registered = false;

    void scanPacks(Path dataFolder) {
        scannedMaxId = 0;
        if (dataFolder == null) return;

        // 1. Scan Geyser's main packs/ folder (e.g. plugins/Geyser-Spigot/packs/)
        Path extParent = dataFolder.getParent();
        if (extParent != null && extParent.getParent() != null) {
            scanPacksDir(extParent.getParent().resolve("packs"));
        }
        // 2. Scan extensions/KaizerExtension/packs/
        scanPacksDir(dataFolder.resolve("packs"));
        // 3. Optional loose kaizer_elytras.json inside extensions/KaizerExtension/
        Path loose = dataFolder.resolve("kaizer_elytras.json");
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
                    ZipEntry entry = zip.getEntry("kaizer_elytras.json");
                    if (entry != null) {
                        try (InputStream in = zip.getInputStream(entry)) {
                            parseManifestJson(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (IOException ignored) {}
    }

    private void parseManifestJson(String json) {
        if (json == null || json.isBlank()) return;
        Matcher m = MAX_ID_PAT.matcher(json);
        if (m.find()) {
            try {
                int v = Integer.parseInt(m.group(1));
                if (v > scannedMaxId) {
                    scannedMaxId = v;
                }
            } catch (NumberFormatException ignored) {}
        }
    }

    boolean registerProperties(GeyserDefineEntityPropertiesEvent event) {
        int max = Math.max(DEFAULT_MAX_ID, scannedMaxId);
        event.registerIntegerProperty(PLAYER_ID, PROP_ELYTRA, 0, max, 0);
        registeredMaxId = max;
        registered = true;
        return true;
    }

    boolean isRegistered() {
        return registered;
    }

    int scannedMaxId() {
        return scannedMaxId;
    }

    int registeredMaxId() {
        return registeredMaxId;
    }
}
