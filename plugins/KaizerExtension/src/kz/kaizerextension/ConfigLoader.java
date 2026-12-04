package kz.kaizerextension;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Dependency-free simple YAML key/value reader for {@code config.yml} so KaizerExtension stays
 * lightweight with zero shaded dependencies.
 */
final class ConfigLoader {

    private final Map<String, String> values = new HashMap<>();

    static ConfigLoader load(Path dataFolder) throws IOException {
        Files.createDirectories(dataFolder);
        Path cfg = dataFolder.resolve("config.yml");
        if (!Files.exists(cfg)) {
            try (InputStream in = ConfigLoader.class.getResourceAsStream("/config.yml")) {
                if (in != null) {
                    Files.copy(in, cfg);
                }
            }
        }
        ConfigLoader loader = new ConfigLoader();
        if (Files.exists(cfg)) {
            for (String line : Files.readAllLines(cfg, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                int colon = trimmed.indexOf(':');
                if (colon <= 0) continue;
                String key = trimmed.substring(0, colon).trim().toLowerCase();
                String val = trimmed.substring(colon + 1).trim();
                int hash = val.indexOf('#');
                if (hash >= 0) val = val.substring(0, hash).trim();
                if ((val.startsWith("\"") && val.endsWith("\"")) || (val.startsWith("'") && val.endsWith("'"))) {
                    val = val.substring(1, val.length() - 1);
                }
                loader.values.put(key, val);
            }
        }
        return loader;
    }

    boolean getBoolean(String key, boolean def) {
        String v = values.get(key.toLowerCase());
        if (v == null || v.isEmpty()) return def;
        return "true".equalsIgnoreCase(v) || "yes".equalsIgnoreCase(v) || "1".equals(v);
    }
}
