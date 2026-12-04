package kz.kaizercore;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import java.util.UUID;

/**
 * Built-in Bedrock MoreRows support (replaces standalone GeyserMoreRows so there is
 * zero conflict with KaizerHUD Studio's unified {@code ui/chest_screen.json}).
 *
 * <p>Intercepts {@code OPEN_WINDOW} packets sent to Bedrock (Floodgate/Geyser) players
 * and prepends the invisible row marker ({@code §z§1§r}, {@code §z§2§r}, {@code §z§4§r},
 * {@code §z§5§r}) for non-standard chest row counts (1, 2, 4, 5 rows). KaizerHUD Studio's
 * {@code ui/chest_screen.json} reads the marker to resize the chest grid & panel and strips
 * the marker from the visible title label. Java players are never modified.</p>
 *
 * <p>All PacketEvents imports are isolated inside {@link Impl} so KaizerCore still loads
 * cleanly without PacketEvents installed.</p>
 */
final class BedrockMoreRows {

    // Vanilla Minecraft menu type IDs (1.14 – 1.21.11+):
    // 0 = generic_9x1, 1 = generic_9x2, 2 = generic_9x3, 3 = generic_9x4, 4 = generic_9x5, 5 = generic_9x6
    private static final int TYPE_GENERIC_9X1 = 0;
    private static final int TYPE_GENERIC_9X2 = 1;
    private static final int TYPE_GENERIC_9X4 = 3;
    private static final int TYPE_GENERIC_9X5 = 4;

    private final KaizerCorePlugin plugin;
    private volatile boolean started;

    BedrockMoreRows(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        if (started || !CameraHook.available()) return;
        try {
            Impl.register(this);
            started = true;
        } catch (Throwable t) {
            plugin.getLogger().warning("BedrockMoreRows could not start: " + t.getMessage());
        }
    }

    void stop() {
        if (!started) return;
        started = false;
        try {
            Impl.unregister();
        } catch (Throwable ignored) {}
    }

    boolean enabled() {
        return plugin.bedrockMoreRows();
    }

    boolean isBedrock(UUID uuid) {
        return uuid != null && plugin.isBedrock(uuid);
    }

    static String markerForContainerType(int containerType) {
        return switch (containerType) {
            case TYPE_GENERIC_9X1 -> "§z§1§r";
            case TYPE_GENERIC_9X2 -> "§z§2§r";
            case TYPE_GENERIC_9X4 -> "§z§4§r";
            case TYPE_GENERIC_9X5 -> "§z§5§r";
            default -> null;
        };
    }

    private static final class Impl {
        private static PacketListenerCommon listener;

        static void register(BedrockMoreRows bridge) {
            unregister();
            listener = new PacketListenerAbstract(PacketListenerPriority.NORMAL) {
                @Override
                public void onPacketSend(PacketSendEvent event) {
                    if (event.getPacketType() != PacketType.Play.Server.OPEN_WINDOW) return;
                    if (!bridge.enabled()) return;
                    var user = event.getUser();
                    if (user == null) return;
                    UUID uuid = user.getUUID();
                    if (!bridge.isBedrock(uuid)) return;

                    WrapperPlayServerOpenWindow pkt = new WrapperPlayServerOpenWindow(event);
                    String marker = markerForContainerType(pkt.getType());
                    if (marker == null) return;

                    Component title = pkt.getTitle();
                    if (title == null) {
                        pkt.setTitle(Component.text(marker));
                        event.markForReEncode(true);
                        return;
                    }
                    String plain = PlainTextComponentSerializer.plainText().serialize(title);
                    if (plain.contains("§z§")) return;

                    pkt.setTitle(Component.text(marker).append(title));
                    event.markForReEncode(true);
                }
            };
            PacketEvents.getAPI().getEventManager().registerListener(listener);
        }

        static void unregister() {
            if (listener != null) {
                try {
                    PacketEvents.getAPI().getEventManager().unregisterListener(listener);
                } catch (Throwable ignored) {}
                listener = null;
            }
        }
    }
}
