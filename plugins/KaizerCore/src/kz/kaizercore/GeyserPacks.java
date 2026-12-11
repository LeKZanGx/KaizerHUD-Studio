package kz.kaizercore;

import org.bukkit.Bukkit;

import java.nio.file.Path;

/**
 * Live Sync, Bedrock: a menu pack published from KaizerHUD Studio is given to every Bedrock player at their next
 * join, without restarting Geyser. Geyser reads its packs folder only at start-up, so the file written there is
 * for later restarts; until then {@code SessionLoadResourcePacksEvent} swaps the old pack (same UUID) for the new one.
 *
 * Only {@link Impl} touches the Geyser API (Geyser-Spigot on this server). With Geyser on a Velocity proxy the
 * pack goes to KaizerProxy over {@link ProxyLink}, which hands it out there the same way.
 */
final class GeyserPacks {

    private GeyserPacks() {}

    /**
     * Two copies of one pack (same uuid) in Geyser's packs folder — an old export next to the new one, a
     * "name (2).zip" download, an unzipped folder — and Bedrock players get only one of them, often the old
     * one. Said once at start-up, with every copy and its version.
     */
    static void warnDuplicates(KaizerCorePlugin plugin) {
        java.io.File dir = new java.io.File(plugin.getDataFolder().getParentFile(), "Geyser-Spigot/packs");
        java.io.File[] files = dir.listFiles();
        if (files == null) return;
        java.util.Map<String, java.util.List<String>> byUuid = new java.util.TreeMap<>();
        for (java.io.File f : files) {
            try {
                String json = null;
                if (f.isDirectory()) {
                    java.io.File m = new java.io.File(f, "manifest.json");
                    if (m.isFile()) json = java.nio.file.Files.readString(m.toPath());
                } else if (f.getName().matches("(?i).*[.](zip|mcpack)")) {
                    try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(f)) {
                        java.util.zip.ZipEntry e = z.getEntry("manifest.json");
                        if (e != null) json = new String(z.getInputStream(e).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    }
                }
                if (json == null) continue;
                com.google.gson.JsonObject h = com.google.gson.JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("header");
                String uuid = h.get("uuid").getAsString();
                String ver = h.has("version") ? h.get("version").toString() : "?";
                String name = h.has("name") ? h.get("name").getAsString() : "";
                byUuid.computeIfAbsent(uuid, k -> new java.util.ArrayList<>()).add(f.getName() + (f.isDirectory() ? "/" : "") + " (version " + ver + (name.isEmpty() ? "" : ", " + name) + ")");
            } catch (Throwable ignored) {
                // not a pack, or a broken one: Geyser says so itself
            }
        }
        byUuid.forEach((uuid, list) -> {
            if (list.size() < 2) return;
            plugin.getLogger().warning("Geyser-Spigot/packs has " + list.size() + " copies of the same pack (" + uuid + "): "
                    + String.join(", ", list) + ". Bedrock players get only one of them, maybe an old one — keep the newest, delete the others, restart.");
        });
    }

    /** the packs handed out at join, by name ("menus", "hud:<namespace>") */
    private static final java.util.Map<String, Path> PACKS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean subscribed;

    static boolean available() {
        if (!Bukkit.getPluginManager().isPluginEnabled("Geyser-Spigot")) return false;
        try {
            Class.forName("org.geysermc.geyser.api.event.bedrock.SessionLoadResourcePacksEvent");
            Class.forName("org.geysermc.geyser.api.pack.PackCodec");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The menu .mcpack Bedrock players get from their next join on; true when Geyser will hand it out */
    static boolean use(KaizerCorePlugin plugin, Path mcpack) {
        return use(plugin, "menus", mcpack);
    }

    /** Another pack (the HUD) handed out the same way, under its own name */
    static boolean use(KaizerCorePlugin plugin, String name, Path mcpack) {
        PACKS.put(name, mcpack);
        if (!available()) {
            // Geyser on the proxy: KaizerProxy hands the pack out there (it waits for KaizerProxy's hello)
            ProxyLink link = ProxyLink.get();
            return link != null && link.sendPack(name, mcpack);
        }
        if (subscribed) return true;
        try {
            Impl.subscribe(plugin);
            subscribed = true;
            return true;
        } catch (Throwable t) {
            plugin.getLogger().warning("Live Sync could not hook Geyser's resource pack event (" + t + "); restart Geyser to load the new Bedrock pack.");
            return false;
        }
    }

    /** Stop handing out a pack added with {@link #use} (from the next join on) */
    static void forget(String name) {
        PACKS.remove(name);
    }

    /**
     * Writes a pack's zip only when its bytes changed. Entries get a fixed time, so the same content gives the
     * same file (and the same hash) after every restart and Bedrock players don't download it again.
     * @param entries name -> bytes, in the order they go into the zip
     * @return true when the file on disk is new or changed
     */
    static boolean writeZip(Path out, java.util.Map<String, byte[]> entries) throws java.io.IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(bos)) {
            for (java.util.Map.Entry<String, byte[]> e : entries.entrySet()) {
                java.util.zip.ZipEntry z = new java.util.zip.ZipEntry(e.getKey());
                z.setTime(1_577_836_800_000L);   // 2020-01-01, the same every time
                zip.putNextEntry(z);
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        byte[] bytes = bos.toByteArray();
        java.io.File f = out.toFile();
        if (f.isFile() && f.length() == bytes.length && java.util.Arrays.equals(java.nio.file.Files.readAllBytes(out), bytes)) return false;
        f.getParentFile().mkdirs();
        java.nio.file.Files.write(out, bytes);
        return true;
    }

    private static final class Impl {
        /** packs read once per file version (path + size + time), not at every join */
        private static final java.util.Map<Path, Object[]> LOADED = new java.util.concurrent.ConcurrentHashMap<>();

        private static org.geysermc.geyser.api.pack.ResourcePack load(Path p) {
            java.io.File f = p.toFile();
            long size = f.length(), time = f.lastModified();
            Object[] c = LOADED.get(p);
            if (c != null && (long) c[1] == size && (long) c[2] == time) return (org.geysermc.geyser.api.pack.ResourcePack) c[0];
            org.geysermc.geyser.api.pack.ResourcePack pack =
                    org.geysermc.geyser.api.pack.ResourcePack.create(org.geysermc.geyser.api.pack.PackCodec.path(p));
            LOADED.put(p, new Object[]{pack, size, time});
            return pack;
        }

        static void subscribe(KaizerCorePlugin plugin) {
            org.geysermc.geyser.api.GeyserApi.api().eventBus().subscribe(
                    org.geysermc.geyser.api.event.EventRegistrar.of(plugin),
                    org.geysermc.geyser.api.event.bedrock.SessionLoadResourcePacksEvent.class,
                    event -> {
                        // nothing here may break a player's login: every failure is logged and skipped
                        try {
                            java.util.Set<java.util.UUID> mine = new java.util.HashSet<>();
                            for (Path p : PACKS.values()) {
                                if (p == null || !p.toFile().isFile()) continue;
                                try {
                                    org.geysermc.geyser.api.pack.ResourcePack pack = load(p);
                                    java.util.UUID id = pack.uuid();
                                    if (!mine.add(id)) continue;   // two of our names on one pack
                                    // a copy Geyser loaded from its packs folder, or one an earlier hook (before
                                    // /geyser reload) put in: take it out so the UUID is there once
                                    boolean there = false;
                                    for (org.geysermc.geyser.api.pack.ResourcePack rp : event.resourcePacks()) {
                                        if (id.equals(rp.uuid())) { there = true; break; }
                                    }
                                    if (there) event.unregister(id);
                                    if (!event.register(pack)) plugin.getLogger().warning("Geyser did not take " + p.getFileName() + " for a Bedrock player.");
                                } catch (Throwable t) {
                                    plugin.getLogger().warning("Could not give " + p.getFileName() + " to a Bedrock player: " + t);
                                }
                            }
                        } catch (Throwable t) {
                            plugin.getLogger().warning("Bedrock packs: " + t);
                        }
                    });
        }
    }
}
