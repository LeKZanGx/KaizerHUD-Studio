package kz.kaizercore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * First start after KaizerUI / KaizerMultiBar: their files are copied into plugins/KaizerCore/ (never moved, never
 * over a file KaizerCore already has), so menus, the HUD and Live Sync links keep working.
 * <ul>
 *   <li>plugins/KaizerUI/: config.yml, live-sync.yml; studio.yml and menus/ go into gui/</li>
 *   <li>plugins/KaizerMultiBar/config.yml becomes hud/hud.yml</li>
 * </ul>
 * Player data (FOV, toggles, cooldowns, map on/off) is on the players and keeps KaizerUI's keys.
 */
final class Migrate {

    private Migrate() {}

    static void fromOldPlugins(KaizerCorePlugin plugin) {
        Path data = plugin.getDataFolder().toPath();
        Path pluginsDir = data.getParent();
        Path ui = pluginsDir.resolve("KaizerUI"), kmb = pluginsDir.resolve("KaizerMultiBar");
        List<String> done = new ArrayList<>();
        try {
            Files.createDirectories(data);
            // the first KaizerCore test build kept these at the top of plugins/KaizerCore/
            move(data.resolve("hud.yml"), data.resolve(KaizerCorePlugin.HUD_FILE), "hud.yml -> hud/hud.yml", done);
            move(data.resolve("studio.yml"), data.resolve(KaizerCorePlugin.STUDIO_FILE), "studio.yml -> gui/studio.yml", done);
            moveMenus(data.resolve("menus"), data.resolve(KaizerCorePlugin.MENUS_DIR), done);
            copy(ui.resolve("config.yml"), data.resolve("config.yml"), "KaizerUI/config.yml", done);
            copy(ui.resolve("studio.yml"), data.resolve(KaizerCorePlugin.STUDIO_FILE), "KaizerUI/studio.yml -> gui/studio.yml", done);
            copy(ui.resolve("live-sync.yml"), data.resolve("live-sync.yml"), "KaizerUI/live-sync.yml", done);
            copyMenus(ui.resolve("menus"), data.resolve(KaizerCorePlugin.MENUS_DIR), done);
            copy(kmb.resolve("config.yml"), data.resolve(KaizerCorePlugin.HUD_FILE), "KaizerMultiBar/config.yml -> hud/hud.yml", done);
        } catch (IOException e) {
            plugin.getLogger().warning("Could not copy the old plugins' files: " + e);
        }
        if (!done.isEmpty()) {
            plugin.getLogger().info("Moved / copied into the new folders (KaizerUI's and KaizerMultiBar's own folders are left as they were): " + String.join(", ", done));
        }
    }

    /** settings the minimap no longer has (KaizerUI's off-hand map and map test) */
    private static final List<String> OLD_MINIMAP_KEYS = List.of("java", "bedrock", "zoom", "image-interval-ticks",
            "arrow-interval-ticks", "show-players", "map-id", "item-name", "bedrock-pack", "map-test", "skip-ceiling-worlds");

    /**
     * config.yml's minimap section: KaizerUI's (off-hand map, map test) and the first KaizerCore test build's "map:"
     * become the one minimap section. An old minimap that was on stays on.
     */
    static void minimapSettings(KaizerCorePlugin plugin) {
        java.io.File f = new java.io.File(plugin.getDataFolder(), "config.yml");
        if (!f.isFile()) return;
        org.bukkit.configuration.file.YamlConfiguration y = new org.bukkit.configuration.file.YamlConfiguration();
        y.options().width(10_000);
        try {
            y.load(f);
        } catch (Exception e) {
            return;
        }
        boolean changed = false;
        org.bukkit.configuration.ConfigurationSection map = y.getConfigurationSection("map");
        if (map != null) {
            for (String k : map.getKeys(false)) {
                if (!y.contains("minimap." + k)) y.set("minimap." + k, map.get(k));
            }
            if (map.getBoolean("enabled", false)) y.set("minimap.enabled", true);
            y.set("map", null);
            changed = true;
        }
        org.bukkit.configuration.ConfigurationSection mm = y.getConfigurationSection("minimap");
        if (mm != null) {
            if (mm.getBoolean("map-test", false)) mm.set("enabled", true);
            for (String k : OLD_MINIMAP_KEYS) {
                // the old plain values only ("java" is a section of its own now)
                if (mm.contains(k) && !mm.isConfigurationSection(k)) { mm.set(k, null); changed = true; }
            }
        }
        if (!changed) return;
        try {
            Files.copy(f.toPath(), new java.io.File(plugin.getDataFolder(), "config.yml.bak").toPath(), StandardCopyOption.REPLACE_EXISTING);
            y.save(f);
            plugin.getLogger().info("config.yml: the minimap settings were brought up to date (minimap.enabled: "
                    + y.getBoolean("minimap.enabled") + "; the old file is config.yml.bak).");
        } catch (Exception e) {
            plugin.getLogger().warning("Could not update the minimap settings in config.yml: " + e.getMessage());
        }
    }

    private static void move(Path from, Path to, String label, List<String> done) throws IOException {
        if (!Files.isRegularFile(from) || Files.exists(to)) return;
        Files.createDirectories(to.getParent());
        Files.move(from, to);
        Path bak = from.resolveSibling(from.getFileName() + ".bak");
        if (Files.isRegularFile(bak)) Files.deleteIfExists(bak);
        done.add(label);
    }

    /** our own old menus/ folder into gui/menus (when gui/menus is empty); the old folder is removed when emptied */
    private static void moveMenus(Path from, Path to, List<String> done) throws IOException {
        if (!Files.isDirectory(from)) return;
        if (Files.isDirectory(to)) {
            try (Stream<Path> s = Files.list(to)) {
                if (s.findAny().isPresent()) return;
            }
        }
        Files.createDirectories(to);
        int n = 0;
        try (Stream<Path> s = Files.list(from)) {
            for (Path f : (Iterable<Path>) s::iterator) {
                if (!Files.isRegularFile(f)) continue;
                Files.move(f, to.resolve(f.getFileName().toString()));
                n++;
            }
        }
        try (Stream<Path> s = Files.list(from)) {
            if (s.findAny().isEmpty()) Files.delete(from);
        }
        if (n > 0) done.add("menus -> gui/menus (" + n + " files)");
    }

    private static void copy(Path from, Path to, String label, List<String> done) throws IOException {
        if (!Files.isRegularFile(from) || Files.exists(to)) return;
        Files.createDirectories(to.getParent());
        Files.copy(from, to, StandardCopyOption.COPY_ATTRIBUTES);
        done.add(label);
    }

    /** only into an empty (or missing) menus folder */
    private static void copyMenus(Path from, Path to, List<String> done) throws IOException {
        if (!Files.isDirectory(from)) return;
        if (Files.isDirectory(to)) {
            try (Stream<Path> s = Files.list(to)) {
                if (s.findAny().isPresent()) return;
            }
        }
        Files.createDirectories(to);
        int n = 0;
        try (Stream<Path> s = Files.list(from)) {
            for (Path f : (Iterable<Path>) s::iterator) {
                String name = f.getFileName().toString();
                if (!Files.isRegularFile(f) || !(name.endsWith(".yml") || name.endsWith(".yaml"))) continue;
                Files.copy(f, to.resolve(name), StandardCopyOption.COPY_ATTRIBUTES);
                n++;
            }
        }
        if (n > 0) done.add("KaizerUI/menus -> gui/menus (" + n + " files)");
    }
}
