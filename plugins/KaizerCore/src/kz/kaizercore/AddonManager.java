package kz.kaizercore;

import kz.kaizercore.api.addon.AddonDescription;
import kz.kaizercore.api.addon.KaizerAddon;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Discovers, loads, hot-reloads, and cleanly unloads {@link KaizerAddon} JARs placed in
 * {@code plugins/KaizerCore/addons/*.jar}.
 * <p>
 * Uses per-addon isolated {@link AddonClassLoader} backed by a shadow copy in {@code .runtime/}
 * so addon JARs can be replaced on Windows while the server is running and hot-reloaded cleanly.
 */
final class AddonManager {

    static final class LoadedAddon {
        final AddonDescription desc;
        final KaizerAddon instance;
        final AddonClassLoader classLoader;
        final Path sourceJar;
        final Path shadowJar;

        LoadedAddon(AddonDescription desc, KaizerAddon instance, AddonClassLoader classLoader,
                    Path sourceJar, Path shadowJar) {
            this.desc = desc;
            this.instance = instance;
            this.classLoader = classLoader;
            this.sourceJar = sourceJar;
            this.shadowJar = shadowJar;
        }
    }

    /** Child-aware URLClassLoader that delegates Paper/KaizerCore/depend plugins to parent cleanly. */
    static final class AddonClassLoader extends URLClassLoader {
        private final List<ClassLoader> depLoaders;

        AddonClassLoader(URL jarUrl, ClassLoader parent, List<ClassLoader> depLoaders) {
            super(new URL[]{jarUrl}, parent);
            this.depLoaders = depLoaders;
        }

        @Override
        public URL getResource(String name) {
            URL own = findResource(name);
            return own != null ? own : super.getResource(name);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            try {
                return super.findClass(name);
            } catch (ClassNotFoundException primary) {
                for (ClassLoader dl : depLoaders) {
                    try { return dl.loadClass(name); } catch (ClassNotFoundException ignored) {}
                }
                throw primary;
            }
        }
    }

    private final KaizerCorePlugin plugin;
    private final Path addonsDir;
    private final Path runtimeDir;
    private final Map<String, LoadedAddon> loaded = new LinkedHashMap<>();

    AddonManager(KaizerCorePlugin plugin) {
        this.plugin = plugin;
        this.addonsDir = plugin.getDataFolder().toPath().resolve("addons");
        this.runtimeDir = addonsDir.resolve(".runtime");
    }

    Path addonsDir() { return addonsDir; }

    synchronized int loadAll() {
        try {
            Files.createDirectories(addonsDir);
            cleanupRuntimeDir();
        } catch (IOException e) {
            plugin.getLogger().warning("[Addons] Could not prepare addons folder: " + e.getMessage());
            return 0;
        }
        List<Path> jars = new ArrayList<>();
        try (var st = Files.list(addonsDir)) {
            for (Path p : st.toList()) {
                if (Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    jars.add(p);
                }
            }
        } catch (IOException e) {
            plugin.getLogger().warning("[Addons] Failed scanning addons folder: " + e.getMessage());
            return 0;
        }
        jars.sort(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)));
        int ok = 0;
        for (Path jar : jars) {
            if (loadJar(jar)) ok++;
        }
        if (ok > 0) {
            plugin.getLogger().info("[Addons] Loaded " + ok + " addon(s) from plugins/KaizerCore/addons/.");
        }
        return ok;
    }

    synchronized boolean loadJar(Path jarPath) {
        AddonDescription desc;
        try {
            desc = readDescription(jarPath);
        } catch (Throwable t) {
            plugin.getLogger().warning("[Addons] Skipping " + jarPath.getFileName() + ": " + t.getMessage());
            return false;
        }
        if (desc.id().isEmpty() || desc.mainClass().isEmpty()) {
            plugin.getLogger().warning("[Addons] Skipping " + jarPath.getFileName() + ": addon.yml requires 'id' and 'main'.");
            return false;
        }
        if (loaded.containsKey(desc.id())) {
            plugin.getLogger().warning("[Addons] Duplicate addon id '" + desc.id() + "' in " + jarPath.getFileName() + " — skipped.");
            return false;
        }

        // Check hard dependencies and collect soft/hard plugin ClassLoaders
        List<ClassLoader> depLoaders = new ArrayList<>();
        for (String dep : desc.depend()) {
            Plugin p = Bukkit.getPluginManager().getPlugin(dep);
            if (p == null || !p.isEnabled()) {
                plugin.getLogger().warning("[Addons] Skipping '" + desc.name() + "' (" + desc.id() + "): missing required plugin '" + dep + "'.");
                return false;
            }
            depLoaders.add(p.getClass().getClassLoader());
        }
        for (String sdep : desc.softDepend()) {
            Plugin p = Bukkit.getPluginManager().getPlugin(sdep);
            if (p != null && p.isEnabled()) depLoaders.add(p.getClass().getClassLoader());
        }

        Path shadow = null;
        AddonClassLoader cl = null;
        try {
            Files.createDirectories(runtimeDir);
            shadow = runtimeDir.resolve(desc.id() + "-" + System.nanoTime() + ".jar");
            Files.copy(jarPath, shadow, StandardCopyOption.REPLACE_EXISTING);

            cl = new AddonClassLoader(shadow.toUri().toURL(), plugin.getClass().getClassLoader(), depLoaders);
            Class<?> raw = Class.forName(desc.mainClass(), true, cl);
            if (!KaizerAddon.class.isAssignableFrom(raw)) {
                throw new IllegalArgumentException(desc.mainClass() + " does not extend kz.kaizercore.api.addon.KaizerAddon");
            }
            KaizerAddon instance = raw.asSubclass(KaizerAddon.class).getDeclaredConstructor().newInstance();
            Path dataDir = addonsDir.resolve(desc.id());
            Files.createDirectories(dataDir);
            Logger log = Logger.getLogger("KaizerCore:" + desc.id());
            log.setParent(plugin.getLogger());

            instance.initInternal(desc, plugin.api(), plugin, log, dataDir, jarPath);
            instance.onEnable();

            loaded.put(desc.id(), new LoadedAddon(desc, instance, cl, jarPath, shadow));
            plugin.getLogger().info("[Addons] Enabled " + desc.name() + " v" + desc.version()
                    + (desc.author().isEmpty() ? "" : (" by " + desc.author())) + " [" + desc.id() + "]");
            return true;
        } catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING, "[Addons] Failed loading " + jarPath.getFileName() + ": " + t.getMessage(), t);
            plugin.addons().unregisterOwner(desc.id());
            if (cl != null) { try { cl.close(); } catch (Throwable ignored) {} }
            if (shadow != null) { try { Files.deleteIfExists(shadow); } catch (Throwable ignored) {} }
            return false;
        }
    }

    synchronized void notifySoftReload() {
        for (LoadedAddon la : loaded.values()) {
            try { la.instance.onReload(); }
            catch (Throwable t) {
                plugin.getLogger().log(Level.WARNING, "[Addons] Error in onReload() for '" + la.desc.id() + "': " + t.getMessage(), t);
            }
        }
    }

    synchronized boolean reloadOne(String addonId) {
        String key = addonId == null ? "" : addonId.trim().toLowerCase(Locale.ROOT);
        LoadedAddon existing = loaded.get(key);
        Path jar = existing != null ? existing.sourceJar : null;
        if (existing != null) unload(existing);
        if (jar != null && Files.isRegularFile(jar)) {
            return loadJar(jar);
        }
        // Fallback: look for any jar whose addon.yml id matches
        try (var st = Files.list(addonsDir)) {
            for (Path p : st.toList()) {
                if (!Files.isRegularFile(p) || !p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
                try {
                    if (key.equals(readDescription(p).id())) return loadJar(p);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return false;
    }

    synchronized int reloadAll() {
        unloadAll();
        return loadAll();
    }

    synchronized void unloadAll() {
        List<LoadedAddon> list = new ArrayList<>(loaded.values());
        Collections.reverse(list);
        for (LoadedAddon la : list) unload(la);
        loaded.clear();
        cleanupRuntimeDir();
    }

    private void unload(LoadedAddon la) {
        loaded.remove(la.desc.id());
        try { la.instance.onDisable(); }
        catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING, "[Addons] Error in onDisable() for '" + la.desc.id() + "': " + t.getMessage(), t);
        }
        try { la.instance.cleanupInternal(); } catch (Throwable ignored) {}
        try { la.classLoader.close(); } catch (Throwable ignored) {}
        try { Files.deleteIfExists(la.shadowJar); } catch (Throwable ignored) {}
    }

    private void cleanupRuntimeDir() {
        if (!Files.isDirectory(runtimeDir)) return;
        try (var st = Files.list(runtimeDir)) {
            for (Path p : st.toList()) {
                try { Files.deleteIfExists(p); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    synchronized Collection<LoadedAddon> list() {
        return List.copyOf(loaded.values());
    }

    synchronized LoadedAddon get(String id) {
        return id == null ? null : loaded.get(id.trim().toLowerCase(Locale.ROOT));
    }

    static AddonDescription readDescription(Path jarPath) throws IOException {
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            ZipEntry ze = zip.getEntry("addon.yml");
            if (ze == null) throw new IOException("missing addon.yml");
            try (InputStream in = zip.getInputStream(ze);
                 InputStreamReader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                YamlConfiguration y = YamlConfiguration.loadConfiguration(r);
                return new AddonDescription(
                        y.getString("id", ""),
                        y.getString("name", ""),
                        y.getString("version", "1.0.0"),
                        y.getString("main", ""),
                        y.getString("author", ""),
                        y.getString("description", ""),
                        y.getString("api-version", "1.2"),
                        y.getStringList("depend"),
                        y.getStringList("softdepend")
                );
            }
        }
    }
}
