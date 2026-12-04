package com.kaizer.kaizermultibar;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A newer jar can bring new settings. This writes the ones the server's config.yml does not have yet into it,
 * with the comments that explain them, and leaves every setting the owner already has as it is.
 * The file as it was is kept as config.yml.bak. Sections in {@code skip} hold the owner's own entries and are
 * never filled in.
 */
final class ConfigUpdate {

    private ConfigUpdate() {}

    /** @return the settings that were added (top-most path of each), empty when nothing was missing */
    static List<String> addMissing(JavaPlugin plugin, Set<String> skip) {
        try (InputStream in = plugin.getResource("config.yml")) {
            if (in == null) return List.of();
            return addMissing(plugin.getDataFolder(), in, plugin.getLogger(), skip);
        } catch (Exception e) {
            return List.of();
        }
    }

    static List<String> addMissing(File folder, InputStream defaults, java.util.logging.Logger log, Set<String> skip) {
        File file = new File(folder, "config.yml");
        if (!file.isFile()) return List.of();
        YamlConfiguration def = YamlConfiguration.loadConfiguration(new InputStreamReader(defaults, StandardCharsets.UTF_8));
        YamlConfiguration cur = new YamlConfiguration();
        cur.options().width(10_000);   // long messages stay on one line
        try {
            cur.load(file);
        } catch (Exception e) {
            log.warning("config.yml could not be read, so new settings were not added to it: " + e.getMessage());
            return List.of();
        }

        List<String> added = new ArrayList<>();
        for (String key : def.getKeys(true)) {
            if (skipped(key, skip) || cur.contains(key, true)) continue;
            int dot = key.lastIndexOf('.');
            String parent = dot < 0 ? null : key.substring(0, dot);
            if (parent != null && cur.contains(parent, true) && !cur.isConfigurationSection(parent)) continue;
            if (def.isConfigurationSection(key)) cur.createSection(key);
            else cur.set(key, def.get(key));
            cur.setComments(key, def.getComments(key));
            cur.setInlineComments(key, def.getInlineComments(key));
            if (parent == null || !added.contains(parent) && added.stream().noneMatch(a -> parent.startsWith(a + "."))) added.add(key);
        }
        if (added.isEmpty()) return added;

        try {
            Files.copy(file.toPath(), new File(folder, "config.yml.bak").toPath(), StandardCopyOption.REPLACE_EXISTING);
            cur.save(file);
            log.info("Added new settings to config.yml: " + String.join(", ", added) + " (the old file is config.yml.bak)");
        } catch (Exception e) {
            log.warning("Could not add new settings to config.yml: " + e.getMessage());
            return List.of();
        }
        return added;
    }

    private static boolean skipped(String key, Set<String> skip) {
        for (String s : skip) if (key.equals(s) || key.startsWith(s + ".")) return true;
        return false;
    }
}
