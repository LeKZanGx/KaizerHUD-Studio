package kz.kaizerconverter.deliver;

import kz.kaizerconverter.KaizerConverterPlugin;
import kz.kaizerconverter.Sched;
import kz.kaizerconverter.util.ReportWriter;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Automatically delivers generated Bedrock {@code .mcpack} files and Geyser {@code custom_mappings}
 * to:
 * <ol>
 *   <li>{@code plugins/KaizerCore/packs/} (so KaizerCore bridges & {@code CustomIconIndex} read them)</li>
 *   <li>{@code plugins/Geyser-Spigot/packs/} + {@code custom_mappings/} (standalone servers)</li>
 *   <li>Velocity Geyser via {@code KaizerProxy} over the {@code kaizer:geyser} chunked channel</li>
 * </ol>
 */
public final class DeliveryManager implements Listener {

    private static final String PROXY_CHANNEL = "kaizer:geyser";
    private static final byte PROTOCOL = 1;
    private static final byte T_PACK_BEGIN = 2;
    private static final byte T_PACK_CHUNK = 3;
    private static final byte T_PACK_END = 4;
    private static final int CHUNK_SIZE = 28_000;

    public record DeliveryReport(List<String> targets, boolean restartRecommended, boolean queuedForProxy) {}

    private final KaizerConverterPlugin plugin;
    private final Path pluginsDir;
    private final Map<String, Path> pendingProxyPacks = new ConcurrentHashMap<>();
    private volatile boolean channelRegistered;

    public DeliveryManager(KaizerConverterPlugin plugin, Path pluginsDir) {
        this.plugin = plugin;
        this.pluginsDir = pluginsDir;
    }

    public void start() {
        try {
            Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, PROXY_CHANNEL);
            channelRegistered = true;
        } catch (Throwable t) {
            plugin.getLogger().warning("Could not register outgoing " + PROXY_CHANNEL + " channel: " + t.getMessage());
        }
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    public void stop() {
        pendingProxyPacks.clear();
        if (channelRegistered) {
            try {
                Bukkit.getMessenger().unregisterOutgoingPluginChannel(plugin, PROXY_CHANNEL);
            } catch (Throwable ignored) {}
            channelRegistered = false;
        }
    }

    /** Delivers a generated .mcpack file to all enabled targets. Safe to call from async thread. */
    public DeliveryReport deliverMcpack(String packKey, Path mcpack, ReportWriter report) {
        List<String> delivered = new ArrayList<>();
        boolean restartNeeded = false;
        boolean queuedProxy = false;

        if (!Files.isRegularFile(mcpack)) {
            return new DeliveryReport(delivered, false, false);
        }
        String fileName = mcpack.getFileName().toString();

        // 1. plugins/KaizerCore/packs/
        if (plugin.getConfig().getBoolean("delivery.kaizercore-packs", true)) {
            Path kcDir = pluginsDir.resolve("KaizerCore");
            if (Files.isDirectory(kcDir) || Bukkit.getPluginManager().getPlugin("KaizerCore") != null) {
                Path target = kcDir.resolve("packs").resolve(fileName);
                if (copyAtomic(mcpack, target, report)) {
                    delivered.add("KaizerCore/packs/" + fileName);
                }
            }
        }

        // 2. Standalone Geyser-Spigot (only when Geyser-Spigot plugin is ACTUALLY loaded, ignoring leftover folders!)
        if (plugin.getConfig().getBoolean("delivery.geyser-spigot", true) && isStandaloneGeyserLoaded()) {
            Path geyserDir = pluginsDir.resolve("Geyser-Spigot");
            Path target = geyserDir.resolve("packs").resolve(fileName);
            if (copyAtomic(mcpack, target, report)) {
                delivered.add("Geyser-Spigot/packs/" + fileName);
                restartNeeded = true;
            }
        }

        // 3. Velocity via KaizerProxy chunked channel
        if (plugin.getConfig().getBoolean("delivery.kaizer-proxy", true) && channelRegistered && isProxyModeHint()) {
            pendingProxyPacks.put(packKey, mcpack);
            queuedProxy = true;
            delivered.add("KaizerProxy -> Velocity (" + packKey + ")");
            Sched.global(plugin, this::flushProxyPacks);
        }

        return new DeliveryReport(delivered, restartNeeded, queuedProxy);
    }

    /** Delivers a Geyser custom_mappings JSON file (KaizerCore/packs, standalone Geyser-Spigot, OR Velocity via KaizerProxy). */
    public boolean deliverMapping(Path mappingFile, ReportWriter report) {
        if (!Files.isRegularFile(mappingFile)) return false;
        boolean ok = false;
        if (plugin.getConfig().getBoolean("delivery.kaizercore-packs", true)) {
            Path kcDir = pluginsDir.resolve("KaizerCore");
            if (Files.isDirectory(kcDir) || Bukkit.getPluginManager().getPlugin("KaizerCore") != null) {
                ok |= copyAtomic(mappingFile, kcDir.resolve("packs").resolve(mappingFile.getFileName()), report);
            }
        }
        if (plugin.getConfig().getBoolean("delivery.geyser-spigot", true) && isStandaloneGeyserLoaded()) {
            Path geyserDir = pluginsDir.resolve("Geyser-Spigot");
            Path target = geyserDir.resolve("custom_mappings").resolve(mappingFile.getFileName());
            ok |= copyAtomic(mappingFile, target, report);
        }
        if (plugin.getConfig().getBoolean("delivery.kaizer-proxy", true) && channelRegistered && isProxyModeHint()) {
            String key = "mapping:" + mappingFile.getFileName().toString();
            pendingProxyPacks.put(key, mappingFile);
            Sched.global(plugin, this::flushProxyPacks);
            ok = true;
        }
        return ok;
    }

    /** Triggers a gentle KaizerCore reload on the global thread so new icons/configs activate. */
    public void reloadKaizerCoreIfConfigured() {
        if (!plugin.getConfig().getBoolean("delivery.reload-kaizercore", true)) return;
        if (Bukkit.getPluginManager().getPlugin("KaizerCore") == null) return;
        Sched.global(plugin, () -> {
            try {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "kcore reload");
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "kcore hud reload");
            } catch (Throwable ignored) {}
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (pendingProxyPacks.isEmpty()) return;
        // Wait briefly so KaizerProxy channel is ready on the player's connection
        Sched.globalLater(plugin, 20L, this::flushProxyPacks);
    }

    private void flushProxyPacks() {
        if (!channelRegistered || pendingProxyPacks.isEmpty()) return;
        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        if (online.isEmpty()) return;
        Player carrier = online.iterator().next();
        if (carrier == null || !carrier.isOnline()) return;

        // Claim entries atomically so concurrent flush calls never double-stream the same pack
        List<Map.Entry<String, Path>> batch = new ArrayList<>();
        for (String key : new ArrayList<>(pendingProxyPacks.keySet())) {
            Path p = pendingProxyPacks.remove(key);
            if (p != null && Files.isRegularFile(p)) {
                batch.add(Map.entry(key, p));
            }
        }
        for (Map.Entry<String, Path> e : batch) {
            if (streamPackToProxy(carrier, e.getKey(), e.getValue())) {
                plugin.getLogger().info("[Delivery] Streamed " + e.getValue().getFileName() + " to KaizerProxy!");
            } else {
                pendingProxyPacks.put(e.getKey(), e.getValue());
            }
        }
    }

    /** Streams a .mcpack file in 28 KB chunks without allocating the whole file twice. */
    private boolean streamPackToProxy(Player carrier, String packKey, Path file) {
        try {
            long sizeL = Files.size(file);
            if (sizeL <= 0 || sizeL > 256L * 1024L * 1024L) return false;
            int totalSize = (int) sizeL;
            String sha1 = computeSha1(file);

            // T_PACK_BEGIN
            ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
            DataOutputStream out = new DataOutputStream(bos);
            out.writeByte(PROTOCOL);
            out.writeByte(T_PACK_BEGIN);
            out.writeUTF(packKey);
            out.writeInt(totalSize);
            out.writeUTF(sha1);
            carrier.sendPluginMessage(plugin, PROXY_CHANNEL, bos.toByteArray());

            // T_PACK_CHUNK (streaming from disk)
            byte[] buf = new byte[CHUNK_SIZE];
            int offset = 0;
            try (InputStream in = Files.newInputStream(file)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos = new ByteArrayOutputStream(n + 64);
                    out = new DataOutputStream(bos);
                    out.writeByte(PROTOCOL);
                    out.writeByte(T_PACK_CHUNK);
                    out.writeUTF(packKey);
                    out.writeInt(offset);
                    out.writeInt(n);
                    out.write(buf, 0, n);
                    carrier.sendPluginMessage(plugin, PROXY_CHANNEL, bos.toByteArray());
                    offset += n;
                }
            }

            // T_PACK_END
            bos = new ByteArrayOutputStream(64);
            out = new DataOutputStream(bos);
            out.writeByte(PROTOCOL);
            out.writeByte(T_PACK_END);
            out.writeUTF(packKey);
            carrier.sendPluginMessage(plugin, PROXY_CHANNEL, bos.toByteArray());
            return true;
        } catch (Throwable t) {
            plugin.getLogger().warning("[Delivery] Could not stream " + file.getFileName() + " to KaizerProxy: " + t.getMessage());
            return false;
        }
    }

    private static boolean isStandaloneGeyserLoaded() {
        return Bukkit.getPluginManager().getPlugin("Geyser-Spigot") != null;
    }

    private boolean isProxyModeHint() {
        // Standalone Geyser-Spigot does not need proxy pack streaming
        if (isStandaloneGeyserLoaded()) return false;
        return Bukkit.getPluginManager().getPlugin("KaizerCore") != null;
    }

    private static boolean copyAtomic(Path src, Path dst, ReportWriter report) {
        try {
            if (dst.getParent() != null) Files.createDirectories(dst.getParent());
            Path tmp = dst.resolveSibling(dst.getFileName() + ".tmp");
            Files.copy(src, tmp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            if (report != null) report.warn("Could not copy to " + dst + ": " + e.getMessage());
            return false;
        }
    }

    private static String computeSha1(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        byte[] buf = new byte[65536];
        try (InputStream in = Files.newInputStream(file)) {
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(md.digest());
    }
}
