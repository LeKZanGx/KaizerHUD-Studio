package kz.kaizercore;

import org.bukkit.plugin.Plugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Folders that hold the Bedrock packs (.mcpack / .zip) KaizerCore reads its J2B manifests from
 * (kaizer_tooltips.json, kaizer_elytras.json, models...).
 *
 * <p>With Geyser on this server they are Geyser's own folders. With Geyser on a Velocity proxy the packs live
 * on the proxy, so a copy goes into {@code plugins/KaizerCore/packs/} on every backend (the J2B export for a
 * proxy puts it there), and {@code bedrock.pack-folders} in config.yml can add more folders.</p>
 */
final class PackDirs {

    private PackDirs() {}

    static List<Path> all(Plugin plugin) {
        Set<Path> out = new LinkedHashSet<>();
        Path data = plugin.getDataFolder().toPath();
        Path pluginsDir = data.getParent();
        if (pluginsDir != null) {
            Path geyser = pluginsDir.resolve("Geyser-Spigot");
            out.add(geyser.resolve("packs"));
            out.add(geyser.resolve("extensions").resolve("KaizerExtension").resolve("packs"));
            out.add(geyser.resolve("extensions").resolve("kaizerextension").resolve("packs"));
        }
        out.add(data.resolve("packs"));
        for (String extra : plugin.getConfig().getStringList("bedrock.pack-folders")) {
            if (extra == null || extra.isBlank()) continue;
            Path p = Path.of(extra.trim());
            out.add(p.isAbsolute() ? p : pluginsDir != null ? pluginsDir.getParent().resolve(p) : p);
        }
        List<Path> existing = new ArrayList<>();
        for (Path p : out) if (Files.isDirectory(p)) existing.add(p);
        return existing;
    }

    /** Where KaizerCore itself keeps Bedrock packs when Geyser is not on this server */
    static Path own(Plugin plugin) {
        return plugin.getDataFolder().toPath().resolve("packs");
    }
}
