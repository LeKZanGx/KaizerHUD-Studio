package kz.kaizerproxy;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.ServerPostConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.scheduler.ScheduledTask;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * The Velocity side of KaizerCore. With Geyser on this proxy, KaizerCore on the backend servers cannot reach the
 * Geyser API: it sends what it would have done over the {@code kaizer:geyser} plugin channel and this plugin does
 * it here (entity properties for custom Elytras / displays / models, live Bedrock packs), and tells each backend
 * which players are Bedrock players.
 *
 * <p>Only messages from backend servers are read; the channel is never forwarded to players, and anything a
 * player sends on it is dropped.</p>
 */
@Plugin(
        id = "kaizerproxy",
        name = "KaizerProxy",
        version = KaizerProxy.VERSION,
        description = "Runs KaizerCore's Geyser work on the proxy's Geyser",
        authors = {"KaizerMC"},
        dependencies = {
                @Dependency(id = "geyser", optional = true),
                @Dependency(id = "floodgate", optional = true)
        }
)
public final class KaizerProxy {

    static final String VERSION = "1.0.1";
    static final MinecraftChannelIdentifier CHANNEL = MinecraftChannelIdentifier.create("kaizer", "geyser");
    static final int PROTOCOL = 1;

    // backend -> proxy
    static final byte T_PROPS = 1;
    static final byte T_PACK_BEGIN = 2;
    static final byte T_PACK_CHUNK = 3;
    static final byte T_PACK_END = 4;
    static final byte T_HELLO_REQ = 5;
    // proxy -> backend
    static final byte T_HELLO = 10;
    static final byte T_BEDROCK = 11;

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDir;

    private GeyserOps geyser;   // null without Geyser on this proxy
    private PackStore packs;
    private ScheduledTask retryTask;

    @Inject
    public KaizerProxy(ProxyServer proxy, Logger logger, @DataDirectory Path dataDir) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDir = dataDir;
    }

    @Subscribe
    public void onInit(ProxyInitializeEvent e) {
        proxy.getChannelRegistrar().register(CHANNEL);
        if (proxy.getPluginManager().getPlugin("geyser").isPresent()) {
            try {
                geyser = new GeyserOps(logger);
            } catch (Throwable t) {
                logger.warn("Geyser is installed but its API could not be used: {}", t.toString());
            }
        }
        packs = new PackStore(dataDir.resolve("packs"), logger);
        packs.loadSaved();
        if (geyser != null) {
            geyser.subscribePacks(this, packs);
            retryTask = proxy.getScheduler().buildTask(this, () -> geyser.retryPending())
                    .repeat(50, TimeUnit.MILLISECONDS).schedule();
            logger.info("KaizerProxy {} ready: KaizerCore's Bedrock features go through this proxy's Geyser ({} saved Bedrock pack(s)).",
                    VERSION, packs.count());
        } else {
            logger.warn("KaizerProxy {}: Geyser is not on this proxy. Install Geyser-Velocity here (KaizerCore needs it for Bedrock players).", VERSION);
        }
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent e) {
        if (retryTask != null) retryTask.cancel();
    }

    @Subscribe
    public void onPluginMessage(PluginMessageEvent e) {
        if (!CHANNEL.equals(e.getIdentifier())) return;
        // never forwarded: not to players, not to servers
        e.setResult(PluginMessageEvent.ForwardResult.handled());
        if (!(e.getSource() instanceof ServerConnection server)) return;   // a player sent it: ignored
        try {
            handle(server, e.getData());
        } catch (Throwable t) {
            logger.warn("Bad KaizerCore message from {}: {}", server.getServerInfo().getName(), t.toString());
        }
    }

    @Subscribe
    public void onServerConnected(ServerPostConnectEvent e) {
        Player p = e.getPlayer();
        p.getCurrentServer().ifPresent(server -> greet(server, p));
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent e) {
        if (geyser != null) geyser.forget(e.getPlayer().getUniqueId());
    }

    private void handle(ServerConnection server, byte[] data) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
        if (in.readByte() != PROTOCOL) return;
        byte type = in.readByte();
        switch (type) {
            case T_HELLO_REQ -> greet(server, server.getPlayer());
            case T_PROPS -> {
                if (geyser == null) return;
                UUID viewer = new UUID(in.readLong(), in.readLong());
                // a server can only touch what its own players see
                if (!viewer.equals(server.getPlayer().getUniqueId())) return;
                int count = in.readInt();
                for (int i = 0; i < count; i++) geyser.apply(viewer, PropOp.read(in));
            }
            case T_PACK_BEGIN -> packs.begin(in.readUTF(), in.readInt(), in.readUTF());
            case T_PACK_CHUNK -> {
                String name = in.readUTF();
                int off = in.readInt();
                int len = in.readInt();
                byte[] bytes = in.readNBytes(len);
                if (packs.chunk(name, off, bytes)) {
                    logger.info("Bedrock pack \"{}\" from {} saved: Bedrock players get it from their next join.",
                            name, server.getServerInfo().getName());
                }
            }
            case T_PACK_END -> {
                String name = in.readUTF();
                if (packs.end(name)) {
                    logger.info("Bedrock pack \"{}\" from {} saved: Bedrock players get it from their next join.",
                            name, server.getServerInfo().getName());
                }
            }
            default -> { }
        }
    }

    /** Hello (Geyser here? which extensions?) + whether this player is a Bedrock player */
    private void greet(ServerConnection server, Player p) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bos);
            out.writeByte(PROTOCOL);
            out.writeByte(T_HELLO);
            out.writeUTF(VERSION);
            out.writeBoolean(geyser != null);
            List<String> ext = geyser != null ? geyser.extensionNames() : List.of();
            out.writeShort(ext.size());
            for (String s : ext) out.writeUTF(s);
            server.sendPluginMessage(CHANNEL, bos.toByteArray());

            bos = new ByteArrayOutputStream();
            out = new DataOutputStream(bos);
            out.writeByte(PROTOCOL);
            out.writeByte(T_BEDROCK);
            UUID id = p.getUniqueId();
            out.writeLong(id.getMostSignificantBits());
            out.writeLong(id.getLeastSignificantBits());
            out.writeBoolean(geyser != null && geyser.isBedrock(id));
            server.sendPluginMessage(CHANNEL, bos.toByteArray());
        } catch (Throwable t) {
            logger.warn("Could not greet {} on {}: {}", p.getUsername(), server.getServerInfo().getName(), t.toString());
        }
    }
}
