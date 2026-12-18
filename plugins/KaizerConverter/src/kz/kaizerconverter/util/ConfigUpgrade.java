package kz.kaizerconverter.util;

import org.bukkit.configuration.file.FileConfiguration;

import java.util.ArrayList;
import java.util.List;

/**
 * Brings an existing {@code config.yml} up to the current {@link #VERSION}: adds keys new to this jar and
 * moves old default values to new defaults. A value the admin changed is never touched.
 */
public final class ConfigUpgrade {

    public static final int VERSION = 4;
    public static final int DEFAULT_ICON_SIZE = 128;
    public static final int DEFAULT_MAX_BACKUPS = 2;

    private ConfigUpgrade() {}

    /** Upgrades {@code cfg} in place (its defaults must be the jar's config.yml); returns what changed. */
    public static List<String> apply(FileConfiguration cfg) {
        List<String> changes = new ArrayList<>();
        int from = cfg.contains("config-version", true) ? cfg.getInt("config-version") : 1;
        if (from >= VERSION) return changes;

        // v2: 3D icons render at 128 px. 32 was the old default; any other value was picked on purpose.
        if (from < 2 && cfg.contains("icon-size", true) && cfg.getInt("icon-size") == 32) {
            cfg.set("icon-size", DEFAULT_ICON_SIZE);
            try {
                cfg.setComments("icon-size", List.of(
                        "Output icon resolution for headless 3D item rendering (16-128; 128 = sharpest, 64 = smaller pack)"));
            } catch (Throwable ignored) {}
            changes.add("icon-size 32 -> " + DEFAULT_ICON_SIZE);
        }

        // v4: keep at most 2 automatic backups by default instead of 5 so disk usage stays bounded.
        if (from < 4 && cfg.contains("backup.max-backups", true) && cfg.getInt("backup.max-backups") == 5) {
            cfg.set("backup.max-backups", DEFAULT_MAX_BACKUPS);
            changes.add("backup.max-backups 5 -> " + DEFAULT_MAX_BACKUPS);
        }

        cfg.options().copyDefaults(true);
        cfg.set("config-version", VERSION);
        changes.add("config-version " + from + " -> " + VERSION);
        return changes;
    }
}
