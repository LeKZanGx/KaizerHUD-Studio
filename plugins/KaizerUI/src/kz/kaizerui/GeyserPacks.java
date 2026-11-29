package kz.kaizerui;

import org.bukkit.Bukkit;

import java.nio.file.Path;

/**
 * Live Sync, Bedrock: a menu pack published from KaizerHUD Studio is given to every Bedrock player at their next
 * join, without restarting Geyser. Geyser reads its packs folder only at start-up, so the file written there is
 * for later restarts; until then {@code SessionLoadResourcePacksEvent} swaps the old pack (same UUID) for the new one.
 *
 * Only {@link Impl} touches the Geyser API (Geyser-Spigot on this server). With Geyser on a proxy, or none,
 * {@link #available()} is false and the published pack must be copied to the proxy by hand.
 */
final class GeyserPacks {

    private GeyserPacks() {}

    private static volatile Path current;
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

    /** The .mcpack Bedrock players get from their next join on; true when Geyser will hand it out */
    static boolean use(KaizerUIPlugin plugin, Path mcpack) {
        current = mcpack;
        if (!available()) return false;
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

    private static final class Impl {
        static void subscribe(KaizerUIPlugin plugin) {
            org.geysermc.geyser.api.GeyserApi.api().eventBus().subscribe(
                    org.geysermc.geyser.api.event.EventRegistrar.of(plugin),
                    org.geysermc.geyser.api.event.bedrock.SessionLoadResourcePacksEvent.class,
                    event -> {
                        Path p = current;
                        if (p == null || !p.toFile().isFile()) return;
                        try {
                            org.geysermc.geyser.api.pack.ResourcePack pack =
                                    org.geysermc.geyser.api.pack.ResourcePack.create(org.geysermc.geyser.api.pack.PackCodec.path(p));
                            event.unregister(pack.uuid());   // the copy Geyser loaded at start-up, if any
                            event.register(pack);
                        } catch (Throwable t) {
                            plugin.getLogger().warning("Live Sync: could not give the Bedrock menu pack to a player: " + t);
                        }
                    });
        }
    }
}
