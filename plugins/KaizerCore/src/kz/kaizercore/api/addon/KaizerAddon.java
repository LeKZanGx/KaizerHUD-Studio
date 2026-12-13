package kz.kaizercore.api.addon;

import kz.kaizercore.api.KaizerCore;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/**
 * Base class for KaizerCore addons placed in {@code plugins/KaizerCore/addons/*.jar}.
 * All actions, variable/item/tooltip providers, and Bukkit listeners registered through
 * this class are tracked automatically and cleaned up on unload or reload.
 */
public abstract class KaizerAddon {
    private AddonDescription description;
    private KaizerCore api;
    private Plugin plugin;
    private Logger logger;
    private Path dataFolder;
    private Path jarPath;
    private final List<Listener> listeners = new ArrayList<>();

    /** Called internally by KaizerCore's AddonManager before {@link #onEnable()}. */
    public final void initInternal(AddonDescription description, KaizerCore api, Plugin plugin,
                                   Logger logger, Path dataFolder, Path jarPath) {
        if (this.description != null) {
            throw new IllegalStateException("Addon already initialized: " + this.description.id());
        }
        this.description = description;
        this.api = api;
        this.plugin = plugin;
        this.logger = logger;
        this.dataFolder = dataFolder;
        this.jarPath = jarPath;
    }

    /** Called when this addon is enabled. Register actions, providers, and listeners here. */
    public abstract void onEnable();

    /** Called when this addon is disabled or before reloading. */
    public void onDisable() {}

    /** Called when {@code /kcore reload} runs (optional lightweight config reload). */
    public void onReload() {}

    public final String id() { return description.id(); }

    public final AddonDescription description() { return description; }

    public final KaizerCore api() { return api; }

    /** Returns the hosting KaizerCore {@link Plugin} instance (useful for Bukkit/Folia schedulers). */
    public final Plugin plugin() { return plugin; }

    public final Logger logger() { return logger; }

    /** Per-addon data directory ({@code plugins/KaizerCore/addons/<id>/}). */
    public final Path dataFolder() { return dataFolder; }

    /** Path to this addon's JAR file on disk. */
    public final Path jarPath() { return jarPath; }

    protected final void registerAction(String prefix, ActionHandler handler) {
        api.registerAction(id(), prefix, handler);
    }

    protected final void registerVarProvider(String prefix, VarProvider provider) {
        api.registerVarProvider(id(), prefix, provider);
    }

    protected final void registerItemProvider(String prefix, ItemProvider provider) {
        api.registerItemProvider(id(), prefix, provider);
    }

    protected final void registerTooltipProvider(String prefix, TooltipProvider provider) {
        api.registerTooltipProvider(id(), prefix, provider);
    }

    protected final void registerListener(Listener listener) {
        if (listener == null) return;
        Bukkit.getPluginManager().registerEvents(listener, plugin);
        listeners.add(listener);
    }

    /**
     * Copies a bundled file from inside this addon's JAR into {@link #dataFolder()} if it does not exist yet.
     */
    protected final boolean saveResourceIfAbsent(String resourcePath) {
        if (resourcePath == null || resourcePath.isBlank()) return false;
        String norm = resourcePath.replace('\\', '/').replaceAll("^/+", "");
        Path target = dataFolder.resolve(norm);
        if (Files.exists(target)) return false;
        if (jarPath != null && Files.isRegularFile(jarPath)) {
            try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(jarPath.toFile())) {
                var ze = zip.getEntry(norm);
                if (ze != null && !ze.isDirectory()) {
                    Files.createDirectories(target.getParent());
                    try (InputStream in = zip.getInputStream(ze)) {
                        Files.copy(in, target);
                    }
                    return true;
                }
            } catch (IOException e) {
                logger.warning("Failed to save resource " + norm + ": " + e.getMessage());
                return false;
            }
        }
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(norm)) {
            if (in == null) return false;
            Files.createDirectories(target.getParent());
            Files.copy(in, target);
            return true;
        } catch (IOException e) {
            logger.warning("Failed to save resource " + norm + ": " + e.getMessage());
            return false;
        }
    }

    /**
     * Extracts bundled GUI Studio menus from {@code <resourceFolder>/} inside this addon's JAR
     * into {@code plugins/KaizerCore/gui/<addonId>/} (only files that do not already exist).
     * Returns the number of extracted files.
     */
    protected final int extractDefaultMenus(String resourceFolder) {
        if (jarPath == null || !Files.isRegularFile(jarPath)) return 0;
        String prefix = (resourceFolder == null ? "gui" : resourceFolder).replace('\\', '/').replaceAll("^/+|/+$", "") + "/";
        Path destRoot = plugin.getDataFolder().toPath().resolve("gui").resolve(id());
        int count = 0;
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(jarPath.toFile())) {
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                var ze = entries.nextElement();
                if (ze.isDirectory()) continue;
                String nm = ze.getName().replace('\\', '/');
                if (!nm.startsWith(prefix)) continue;
                String rel = nm.substring(prefix.length());
                if (rel.isEmpty() || rel.contains("..")) continue;
                Path out = destRoot.resolve(rel);
                if (Files.exists(out)) continue;
                Files.createDirectories(out.getParent());
                try (InputStream in = zip.getInputStream(ze)) {
                    Files.copy(in, out);
                    count++;
                }
            }
        } catch (IOException e) {
            logger.warning("Failed extracting default menus from " + prefix + ": " + e.getMessage());
        }
        return count;
    }

    /** Called internally by KaizerCore's AddonManager during disable/unload to clean up all listeners & providers. */
    public final void cleanupInternal() {
        for (Listener l : listeners) {
            try { HandlerList.unregisterAll(l); } catch (Throwable ignored) {}
        }
        listeners.clear();
        if (api != null && description != null) {
            api.unregisterOwner(description.id());
        }
    }
}
