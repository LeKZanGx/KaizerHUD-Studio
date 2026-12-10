package kz.kaizercore;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Geyser on a Velocity proxy: what KaizerCore normally does through the Geyser API in this JVM (entity
 * properties for Elytras / displays / models, live Bedrock packs, which Geyser extensions are installed) is sent
 * to the KaizerProxy plugin on the proxy over the {@code kaizer:geyser} plugin channel, and KaizerProxy runs it
 * against Geyser there. KaizerProxy also tells this server which players are Bedrock players.
 *
 * <p>Nothing here is used while Geyser runs on this server (Geyser-Spigot): the bridges call the Geyser API
 * directly then. The link is "active" once KaizerProxy said hello, which it does when a player connects.</p>
 */
final class ProxyLink implements PluginMessageListener {

    static final String CHANNEL = "kaizer:geyser";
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

    static final byte TARGET_SELF = 0;
    static final byte TARGET_UUID = 1;
    static final byte TARGET_JAVA_ID = 2;

    private static final int MAX_MESSAGE = 30_000;

    private static volatile ProxyLink instance;

    private final KaizerCorePlugin plugin;
    private volatile boolean hello;
    private volatile boolean geyserOnProxy;
    private volatile List<String> extensions = List.of();
    private final Set<UUID> bedrock = ConcurrentHashMap.newKeySet();
    /** viewer -> encoded ops waiting for the next flush */
    private final Map<UUID, ByteArrayOutputStream> pending = new ConcurrentHashMap<>();
    /** packs waiting for a player to carry them to the proxy: name -> file */
    private final Map<String, Path> pendingPacks = new ConcurrentHashMap<>();
    private Object flushTask;

    private ProxyLink(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    static ProxyLink start(KaizerCorePlugin plugin) {
        ProxyLink link = new ProxyLink(plugin);
        try {
            Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
            Bukkit.getMessenger().registerIncomingPluginChannel(plugin, CHANNEL, link);
        } catch (Throwable t) {
            plugin.getLogger().warning("Proxy link channel could not be registered: " + t);
            return null;
        }
        try {
            link.flushTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, t -> link.flush(), 1L, 1L);
        } catch (Throwable t) {
            link.flushTask = Bukkit.getScheduler().runTaskTimer(plugin, link::flush, 1L, 1L);
        }
        instance = link;
        return link;
    }

    void stop() {
        try {
            Bukkit.getMessenger().unregisterIncomingPluginChannel(plugin, CHANNEL, this);
            Bukkit.getMessenger().unregisterOutgoingPluginChannel(plugin, CHANNEL);
        } catch (Throwable ignored) {}
        try {
            if (flushTask instanceof io.papermc.paper.threadedregions.scheduler.ScheduledTask st) st.cancel();
            else if (flushTask instanceof org.bukkit.scheduler.BukkitTask bt) bt.cancel();
        } catch (Throwable ignored) {}
        pending.clear();
        if (instance == this) instance = null;
    }

    /** The link to KaizerProxy, or null when it is not started */
    static ProxyLink get() {
        return instance;
    }

    /** True once KaizerProxy said hello: Geyser features go to the proxy */
    static boolean active() {
        ProxyLink l = instance;
        return l != null && l.hello && l.geyserOnProxy;
    }

    /** What KaizerProxy reported as a Bedrock player (used when Floodgate is not on this server) */
    static boolean isBedrock(UUID id) {
        ProxyLink l = instance;
        return l != null && id != null && l.bedrock.contains(id);
    }

    /** Geyser extensions installed on the proxy's Geyser (lower-case names) */
    static List<String> extensions() {
        ProxyLink l = instance;
        return l == null ? List.of() : l.extensions;
    }

    /* ───────────── entity properties ───────────── */

    /** One property update for one entity, as seen by one Bedrock viewer */
    static final class Op {
        private final UUID viewer;
        private byte target = TARGET_SELF;
        private UUID uuid;
        private int javaId;
        private String defPrefix = "";
        private float scale = Float.NaN;
        private float fallbackScale = Float.NaN;
        private final List<Object[]> props = new ArrayList<>(4);

        private Op(UUID viewer) {
            this.viewer = viewer;
        }

        Op self() {
            target = TARGET_SELF;
            return this;
        }

        /** By UUID first, then by Java entity id (players) */
        Op entity(UUID uuid, int javaId) {
            target = TARGET_UUID;
            this.uuid = uuid;
            this.javaId = javaId;
            return this;
        }

        Op javaId(int javaId) {
            target = TARGET_JAVA_ID;
            this.javaId = javaId;
            return this;
        }

        /** Only when the Bedrock entity's definition id starts with this (else fallbackScale, if any) */
        Op requireDefinition(String prefix) {
            defPrefix = prefix == null ? "" : prefix;
            return this;
        }

        Op scale(float s) {
            scale = s;
            return this;
        }

        Op fallbackScale(float s) {
            fallbackScale = s;
            return this;
        }

        Op i(String id, int value) {
            props.add(new Object[]{id, value});
            return this;
        }

        Op f(String id, float value) {
            props.add(new Object[]{id, value});
            return this;
        }

        boolean empty() {
            return props.isEmpty() && Float.isNaN(scale) && Float.isNaN(fallbackScale);
        }

        /** Queues the update; it goes to the proxy within a tick. False when no proxy link is active. */
        boolean send() {
            ProxyLink l = instance;
            if (l == null || !active() || empty()) return false;
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(64);
                DataOutputStream out = new DataOutputStream(bos);
                out.writeByte(target);
                if (target == TARGET_UUID) {
                    out.writeLong(uuid.getMostSignificantBits());
                    out.writeLong(uuid.getLeastSignificantBits());
                }
                if (target != TARGET_SELF) out.writeInt(javaId);
                out.writeUTF(defPrefix);
                out.writeFloat(scale);
                out.writeFloat(fallbackScale);
                out.writeShort(props.size());
                for (Object[] p : props) {
                    out.writeUTF((String) p[0]);
                    if (p[1] instanceof Float fv) {
                        out.writeByte(1);
                        out.writeFloat(fv);
                    } else {
                        out.writeByte(0);
                        out.writeInt((Integer) p[1]);
                    }
                }
                out.flush();
                l.queue(viewer, bos.toByteArray());
                return true;
            } catch (IOException e) {
                return false;
            }
        }
    }

    static Op op(UUID viewer) {
        return new Op(viewer);
    }

    private void queue(UUID viewer, byte[] op) {
        ByteArrayOutputStream buf = pending.computeIfAbsent(viewer, k -> new ByteArrayOutputStream(256));
        synchronized (buf) {
            buf.writeBytes(op);
        }
    }

    /** Every tick: one T_PROPS message per viewer (split when large), sent through that viewer's connection */
    private void flush() {
        if (pending.isEmpty()) return;
        for (Map.Entry<UUID, ByteArrayOutputStream> e : pending.entrySet()) {
            ByteArrayOutputStream buf = e.getValue();
            byte[] ops;
            synchronized (buf) {
                if (buf.size() == 0) continue;
                ops = buf.toByteArray();
                buf.reset();
            }
            Player viewer = Bukkit.getPlayer(e.getKey());
            if (viewer == null || !viewer.isOnline()) {
                pending.remove(e.getKey());
                continue;
            }
            sendProps(viewer, ops);
        }
    }

    private void sendProps(Player viewer, byte[] ops) {
        // ops are self-delimiting records: split on record boundaries by re-reading them
        List<byte[]> records = splitRecords(ops);
        ByteArrayOutputStream chunk = new ByteArrayOutputStream();
        int count = 0;
        for (byte[] r : records) {
            if (count > 0 && chunk.size() + r.length > MAX_MESSAGE) {
                sendPropsMessage(viewer, count, chunk.toByteArray());
                chunk.reset();
                count = 0;
            }
            chunk.writeBytes(r);
            count++;
        }
        if (count > 0) sendPropsMessage(viewer, count, chunk.toByteArray());
    }

    private void sendPropsMessage(Player viewer, int count, byte[] records) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(records.length + 32);
            DataOutputStream out = new DataOutputStream(bos);
            header(out, T_PROPS);
            UUID v = viewer.getUniqueId();
            out.writeLong(v.getMostSignificantBits());
            out.writeLong(v.getLeastSignificantBits());
            out.writeInt(count);
            out.write(records);
            out.flush();
            viewer.sendPluginMessage(plugin, CHANNEL, bos.toByteArray());
        } catch (Throwable ignored) {}
    }

    /** Cuts a run of encoded Op records into single records (mirrors the layout written by Op.send) */
    static List<byte[]> splitRecords(byte[] ops) {
        List<byte[]> out = new ArrayList<>();
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(ops));
            int pos = 0;
            while (in.available() > 0) {
                int start = pos;
                byte target = in.readByte();
                int n = 1;
                if (target == TARGET_UUID) {
                    in.readLong();
                    in.readLong();
                    n += 16;
                }
                if (target != TARGET_SELF) {
                    in.readInt();
                    n += 4;
                }
                String def = in.readUTF();
                n += 2 + utfLen(def);
                in.readFloat();
                in.readFloat();
                n += 8;
                int props = in.readUnsignedShort();
                n += 2;
                for (int i = 0; i < props; i++) {
                    String id = in.readUTF();
                    n += 2 + utfLen(id);
                    in.readByte();
                    in.readInt();
                    n += 5;
                }
                pos = start + n;
                byte[] rec = new byte[n];
                System.arraycopy(ops, start, rec, 0, n);
                out.add(rec);
            }
        } catch (IOException ignored) {}
        return out;
    }

    private static int utfLen(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            n += (c >= 0x0001 && c <= 0x007F) ? 1 : (c > 0x07FF ? 3 : 2);
        }
        return n;
    }

    /* ───────────── Bedrock packs (Live Sync) ───────────── */

    /**
     * Hands a Bedrock pack to the proxy's Geyser: Bedrock players get it from their next join on, and KaizerProxy
     * keeps it for later restarts. Needs one online player to carry it (waits for the next join otherwise).
     */
    boolean sendPack(String name, Path mcpack) {
        pendingPacks.put(name, mcpack);
        Player carrier = anyPlayer();
        // before KaizerProxy's hello nothing is sent: without KaizerProxy the bytes would go nowhere useful
        if (carrier == null || !hello) return true;
        return pushPacks(carrier);
    }

    private boolean pushPacks(Player carrier) {
        boolean ok = true;
        for (Map.Entry<String, Path> e : pendingPacks.entrySet()) {
            try {
                byte[] bytes = Files.readAllBytes(e.getValue());
                String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes));
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                DataOutputStream out = new DataOutputStream(bos);
                header(out, T_PACK_BEGIN);
                out.writeUTF(e.getKey());
                out.writeInt(bytes.length);
                out.writeUTF(sha);
                carrier.sendPluginMessage(plugin, CHANNEL, bos.toByteArray());
                for (int off = 0; off < bytes.length; off += MAX_MESSAGE) {
                    int len = Math.min(MAX_MESSAGE, bytes.length - off);
                    bos = new ByteArrayOutputStream(len + 64);
                    out = new DataOutputStream(bos);
                    header(out, T_PACK_CHUNK);
                    out.writeUTF(e.getKey());
                    out.writeInt(off);
                    out.writeInt(len);
                    out.write(bytes, off, len);
                    carrier.sendPluginMessage(plugin, CHANNEL, bos.toByteArray());
                }
                bos = new ByteArrayOutputStream();
                out = new DataOutputStream(bos);
                header(out, T_PACK_END);
                out.writeUTF(e.getKey());
                carrier.sendPluginMessage(plugin, CHANNEL, bos.toByteArray());
                pendingPacks.remove(e.getKey());
            } catch (Throwable t) {
                ok = false;
                plugin.getLogger().warning("Could not send " + e.getValue().getFileName() + " to KaizerProxy: " + t);
            }
        }
        return ok;
    }

    private static Player anyPlayer() {
        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        return online.isEmpty() ? null : online.iterator().next();
    }

    /** A player joined: ask the proxy who is Bedrock (and carry packs that waited for a player) */
    void onJoin(Player p) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bos);
            header(out, T_HELLO_REQ);
            p.sendPluginMessage(plugin, CHANNEL, bos.toByteArray());
        } catch (Throwable ignored) {}
        if (!pendingPacks.isEmpty() && hello) pushPacks(p);
    }

    void onQuit(UUID id) {
        bedrock.remove(id);
        pending.remove(id);
    }

    private static void header(DataOutputStream out, byte type) throws IOException {
        out.writeByte(PROTOCOL);
        out.writeByte(type);
    }

    /* ───────────── from the proxy ───────────── */

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!CHANNEL.equals(channel)) return;
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(message));
            if (in.readByte() != PROTOCOL) return;
            byte type = in.readByte();
            if (type == T_HELLO) {
                String version = in.readUTF();
                geyserOnProxy = in.readBoolean();
                int n = in.readUnsignedShort();
                List<String> ext = new ArrayList<>(n);
                for (int i = 0; i < n; i++) ext.add(in.readUTF().toLowerCase(java.util.Locale.ROOT));
                extensions = List.copyOf(ext);
                boolean first = !hello;
                hello = true;
                if (first) {
                    plugin.getLogger().info("KaizerProxy " + version + " linked: Geyser " + (geyserOnProxy ? "on the proxy" : "NOT found on the proxy")
                            + (ext.isEmpty() ? "" : ", extensions " + ext) + ".");
                    plugin.onProxyLinked();
                }
                if (!pendingPacks.isEmpty() && player != null) pushPacks(player);
            } else if (type == T_BEDROCK) {
                UUID id = new UUID(in.readLong(), in.readLong());
                boolean isBedrockPlayer = in.readBoolean();
                boolean changed = isBedrockPlayer ? bedrock.add(id) : bedrock.remove(id);
                if (changed) plugin.onProxyBedrock(id, isBedrockPlayer);
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("Bad message from KaizerProxy: " + t);
        }
    }
}
