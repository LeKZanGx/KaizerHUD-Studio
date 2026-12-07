package kz.kaizercore;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityPositionSync;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Enhances Geyser 2.12+'s native Bedrock {@code DebugText} renderer for Java {@code TEXT_DISPLAY}
 * entities (FancyHolograms, DecentHolograms, CraftEngine, etc.) by filling the two remaining
 * Java-vs-Bedrock gaps:
 * <ol>
 *   <li><b>LEFT / RIGHT Text Alignment:</b> Geyser ignores {@code TEXT_DISPLAY} style-flag alignment
 *       bits ({@code 0x08 = LEFT}, {@code 0x10 = RIGHT}) because Bedrock {@code DebugText} always
 *       centers lines. This bridge runs at {@code LOW} priority (before {@link BedrockHex}) so it
 *       measures exact pixel widths on the original readable characters and pads shorter lines with
 *       calibrated spaces so left/right edges align cleanly.</li>
 *   <li><b>VERTICAL / HORIZONTAL Single-Axis Billboards:</b> Geyser's {@code TextDisplayEntity}
 *       treats {@code VERTICAL} and {@code HORIZONTAL} as static {@code FIXED} rotations. When a
 *       Bedrock viewer moves or looks around, this bridge smoothly updates ONLY that viewer's
 *       per-axis yaw ({@code VERTICAL}) or pitch ({@code HORIZONTAL}) via silent teleport packets,
 *       triggering Geyser's native {@code updatePrimitiveText()} without touching Java players.</li>
 * </ol>
 */
final class BedrockTextDisplayBridge implements Listener {

    private static final int DISPLAY_IDX_BILLBOARD = 15;
    private static final int TEXT_DISPLAY_IDX_TEXT = 23;
    private static final int TEXT_DISPLAY_IDX_STYLE_FLAGS = 27;

    private static final byte BILLBOARD_FIXED = 0;
    private static final byte BILLBOARD_VERTICAL = 1;
    private static final byte BILLBOARD_HORIZONTAL = 2;
    private static final byte BILLBOARD_CENTER = 3;

    private static final int ALIGN_CENTER = 0;
    private static final int ALIGN_LEFT = 1;
    private static final int ALIGN_RIGHT = 2;

    private static final double TRACK_RANGE_SQ = 48.0 * 48.0;
    private static final float ANGLE_EPS = 1.5f;

    private final KaizerCorePlugin plugin;
    private volatile boolean started;
    private volatile ScheduledTask trackTask;

    // viewer UUID -> (entityId -> TrackedText)
    private final Map<UUID, Map<Integer, TrackedText>> trackedByViewer = new ConcurrentHashMap<>();
    // viewer UUID -> active PacketEvents User for silent billboard rotation updates
    private final Map<UUID, User> usersByViewer = new ConcurrentHashMap<>();

    private static final class TrackedText {
        final int entityId;
        volatile double x, y, z;
        volatile float origYaw, origPitch;
        volatile float sentYaw, sentPitch;
        volatile boolean sentRotInit;
        volatile byte billboard = BILLBOARD_FIXED;
        volatile int alignment = ALIGN_CENTER;
        volatile Component lastRawText;

        TrackedText(int entityId, double x, double y, double z, float yaw, float pitch) {
            this.entityId = entityId;
            this.x = x;
            this.y = y;
            this.z = z;
            this.origYaw = yaw;
            this.origPitch = pitch;
            this.sentYaw = yaw;
            this.sentPitch = pitch;
        }
    }

    BedrockTextDisplayBridge(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        if (started) return;
        started = true;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        if (CameraHook.available()) {
            try {
                Impl.register(this);
            } catch (Throwable t) {
                plugin.getLogger().warning("BedrockTextDisplayBridge could not start: " + t.getMessage());
            }
        }
        // 10 Hz lightweight loop for VERTICAL / HORIZONTAL single-axis TEXT_DISPLAY billboards
        trackTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, task -> tickBillboards(), 4L, 2L);
    }

    void stop() {
        if (!started) return;
        started = false;
        if (trackTask != null) {
            try { trackTask.cancel(); } catch (Throwable ignored) {}
            trackTask = null;
        }
        HandlerList.unregisterAll(this);
        if (CameraHook.available()) {
            try { Impl.unregister(); } catch (Throwable ignored) {}
        }
        trackedByViewer.clear();
        usersByViewer.clear();
    }

    private boolean active() {
        return started && plugin.bedrockDisplayBridge();
    }

    private boolean isBedrock(UUID uuid) {
        return uuid != null && plugin.isBedrock(uuid);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID uuid = e.getPlayer().getUniqueId();
        trackedByViewer.remove(uuid);
        usersByViewer.remove(uuid);
    }

    private void tickBillboards() {
        if (!active() || trackedByViewer.isEmpty()) return;
        for (var entry : trackedByViewer.entrySet()) {
            UUID uuid = entry.getKey();
            Map<Integer, TrackedText> map = entry.getValue();
            if (map == null || map.isEmpty()) continue;

            Player viewer = Bukkit.getPlayer(uuid);
            User user = usersByViewer.get(uuid);
            if (viewer == null || !viewer.isOnline() || user == null) continue;

            Location loc = viewer.getLocation();
            double vx = loc.getX(), vy = loc.getY(), vz = loc.getZ();
            float camYaw = loc.getYaw();
            float camPitch = loc.getPitch();

            boolean flushed = false;
            for (TrackedText tt : map.values()) {
                byte bb = tt.billboard;
                if (bb != BILLBOARD_VERTICAL && bb != BILLBOARD_HORIZONTAL) continue;

                double dx = tt.x - vx, dy = tt.y - vy, dz = tt.z - vz;
                if (dx * dx + dy * dy + dz * dz > TRACK_RANGE_SQ) continue;

                float targetYaw = (bb == BILLBOARD_VERTICAL) ? normalizeYaw(camYaw + 180.0f) : tt.origYaw;
                float targetPitch = (bb == BILLBOARD_HORIZONTAL) ? clamp(-camPitch, -90.0f, 90.0f) : tt.origPitch;

                if (!tt.sentRotInit
                        || angleDiff(targetYaw, tt.sentYaw) > ANGLE_EPS
                        || Math.abs(targetPitch - tt.sentPitch) > ANGLE_EPS) {
                    tt.sentYaw = targetYaw;
                    tt.sentPitch = targetPitch;
                    tt.sentRotInit = true;
                    var peLoc = new com.github.retrooper.packetevents.protocol.world.Location(
                            tt.x, tt.y, tt.z, targetYaw, targetPitch
                    );
                    user.writePacketSilently(new WrapperPlayServerEntityTeleport(tt.entityId, peLoc, false));
                    flushed = true;
                }
            }
            if (flushed) {
                user.flushPackets();
            }
        }
    }

    private static float normalizeYaw(float yaw) {
        float y = yaw % 360.0f;
        if (y > 180.0f) y -= 360.0f;
        if (y < -180.0f) y += 360.0f;
        return y;
    }

    private static float angleDiff(float a, float b) {
        float d = Math.abs(normalizeYaw(a - b));
        return Math.min(d, 360.0f - d);
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Pixel-accurate LEFT / RIGHT alignment padding for multi-line Components
    // ─────────────────────────────────────────────────────────────────────────

    private record StyledRun(String text, Style style) {}

    static Component padForAlignment(Component root, int alignment) {
        if (root == null || (alignment != ALIGN_LEFT && alignment != ALIGN_RIGHT)) return root;

        List<List<StyledRun>> lines = new ArrayList<>();
        lines.add(new ArrayList<>());
        collectLines(root, Style.empty(), lines);
        if (lines.size() <= 1) return root;

        int[] widths = new int[lines.size()];
        int maxW = 0;
        for (int i = 0; i < lines.size(); i++) {
            int w = measureLineWidth(lines.get(i));
            widths[i] = w;
            if (w > maxW) maxW = w;
        }
        if (maxW <= 0) return root;

        boolean anyPadded = false;
        TextComponent.Builder out = Component.text();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) out.append(Component.text("\n"));
            int diff = maxW - widths[i];
            int spaces = (diff >= 2) ? (int) Math.round(diff / 4.0) : 0;
            if (spaces > 0) anyPadded = true;

            if (alignment == ALIGN_LEFT) {
                for (StyledRun run : lines.get(i)) {
                    out.append(Component.text(run.text(), run.style()));
                }
                if (spaces > 0) {
                    // \u00A0 renders at 0px width in Bedrock DebugText and prevents trailing-space trimming
                    out.append(Component.text(" ".repeat(spaces) + "\u00A0"));
                }
            } else {
                if (spaces > 0) {
                    out.append(Component.text(" ".repeat(spaces)));
                }
                for (StyledRun run : lines.get(i)) {
                    out.append(Component.text(run.text(), run.style()));
                }
            }
        }
        return anyPadded ? out.build() : root;
    }

    private static void collectLines(Component comp, Style inherited, List<List<StyledRun>> lines) {
        Style eff = comp.style().merge(inherited, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        if (comp instanceof TextComponent tc) {
            String content = tc.content();
            if (!content.isEmpty()) {
                int start = 0;
                int nl;
                while ((nl = content.indexOf('\n', start)) >= 0) {
                    if (nl > start) {
                        lines.get(lines.size() - 1).add(new StyledRun(content.substring(start, nl), eff));
                    }
                    lines.add(new ArrayList<>());
                    start = nl + 1;
                }
                if (start < content.length()) {
                    lines.get(lines.size() - 1).add(new StyledRun(content.substring(start), eff));
                }
            }
        }
        for (Component child : comp.children()) {
            collectLines(child, eff, lines);
        }
    }

    private static int measureLineWidth(List<StyledRun> runs) {
        int total = 0;
        for (StyledRun run : runs) {
            boolean bold = run.style().decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE;
            // Bedrock DebugText does NOT add +1px advance width for bold on BedrockHex custom glyph sheets
            boolean isCustomRgb = run.style().color() != null
                    && !(run.style().color() instanceof net.kyori.adventure.text.format.NamedTextColor);
            String s = run.text();
            int len = s.length();
            for (int i = 0; i < len; i++) {
                char c = s.charAt(i);
                if (c == '§' && i + 1 < len) {
                    char code = Character.toLowerCase(s.charAt(i + 1));
                    if (code == 'l') bold = true;
                    else if (code == 'r' || (code >= '0' && code <= '9') || (code >= 'a' && code <= 'f')) bold = false;
                    i++;
                    continue;
                }
                int cw = charPixelWidth(c);
                total += cw + (bold && !isCustomRgb && c != ' ' ? 1 : 0);
            }
        }
        return total;
    }

    private static int charPixelWidth(char c) {
        return switch (c) {
            case '!', ',', ':', ';', '|', 'i', '¡' -> 2;
            case '.', '\'', '`', 'l', '·' -> 3;
            case ' ', 'I', '[', ']', 't', '•', '°' -> 4;
            case '"', '(', ')', '*', '<', '>', 'f', 'k', '{', '}' -> 5;
            case '@', '~', '®' -> 7;
            default -> 6;
        };
    }

    private static final class Impl {
        private static PacketListenerCommon listener;
        private static final ThreadLocal<Boolean> REENTERING = ThreadLocal.withInitial(() -> Boolean.FALSE);

        static void register(BedrockTextDisplayBridge bridge) {
            unregister();
            // LOW priority runs BEFORE BedrockHex (NORMAL) so we measure exact original char widths
            listener = new PacketListenerAbstract(PacketListenerPriority.LOW) {
                @Override
                public void onPacketSend(PacketSendEvent event) {
                    if (!bridge.active() || Boolean.TRUE.equals(REENTERING.get())) return;
                    User user = event.getUser();
                    if (user == null) return;
                    UUID uuid = user.getUUID();
                    if (!bridge.isBedrock(uuid)) return;

                    var type = event.getPacketType();
                    if (type == PacketType.Play.Server.SPAWN_ENTITY) {
                        WrapperPlayServerSpawnEntity pkt = new WrapperPlayServerSpawnEntity(event);
                        if (pkt.getEntityType() != EntityTypes.TEXT_DISPLAY) return;
                        var pos = pkt.getPosition();
                        bridge.usersByViewer.put(uuid, user);
                        bridge.trackedByViewer
                                .computeIfAbsent(uuid, k -> new ConcurrentHashMap<>())
                                .put(pkt.getEntityId(), new TrackedText(
                                        pkt.getEntityId(), pos.getX(), pos.getY(), pos.getZ(),
                                        pkt.getYaw(), pkt.getPitch()
                                ));
                    } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
                        handleMetadata(bridge, user, uuid, event);
                    } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
                        Map<Integer, TrackedText> map = bridge.trackedByViewer.get(uuid);
                        if (map == null || map.isEmpty()) return;
                        WrapperPlayServerEntityTeleport pkt = new WrapperPlayServerEntityTeleport(event);
                        TrackedText tt = map.get(pkt.getEntityId());
                        if (tt != null) {
                            var pos = pkt.getPosition();
                            tt.x = pos.getX(); tt.y = pos.getY(); tt.z = pos.getZ();
                            tt.origYaw = pkt.getYaw(); tt.origPitch = pkt.getPitch();
                            tt.sentRotInit = false;
                        }
                    } else if (type == PacketType.Play.Server.ENTITY_POSITION_SYNC) {
                        Map<Integer, TrackedText> map = bridge.trackedByViewer.get(uuid);
                        if (map == null || map.isEmpty()) return;
                        WrapperPlayServerEntityPositionSync pkt = new WrapperPlayServerEntityPositionSync(event);
                        TrackedText tt = map.get(pkt.getId());
                        if (tt != null) {
                            var v = pkt.getValues();
                            if (v != null && v.getPosition() != null) {
                                tt.x = v.getPosition().getX();
                                tt.y = v.getPosition().getY();
                                tt.z = v.getPosition().getZ();
                                tt.origYaw = v.getYaw();
                                tt.origPitch = v.getPitch();
                                tt.sentRotInit = false;
                            }
                        }
                    } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE) {
                        Map<Integer, TrackedText> map = bridge.trackedByViewer.get(uuid);
                        if (map == null || map.isEmpty()) return;
                        WrapperPlayServerEntityRelativeMove pkt = new WrapperPlayServerEntityRelativeMove(event);
                        TrackedText tt = map.get(pkt.getEntityId());
                        if (tt != null) {
                            tt.x += pkt.getDeltaX(); tt.y += pkt.getDeltaY(); tt.z += pkt.getDeltaZ();
                        }
                    } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
                        Map<Integer, TrackedText> map = bridge.trackedByViewer.get(uuid);
                        if (map == null || map.isEmpty()) return;
                        WrapperPlayServerEntityRelativeMoveAndRotation pkt = new WrapperPlayServerEntityRelativeMoveAndRotation(event);
                        TrackedText tt = map.get(pkt.getEntityId());
                        if (tt != null) {
                            tt.x += pkt.getDeltaX(); tt.y += pkt.getDeltaY(); tt.z += pkt.getDeltaZ();
                            tt.origYaw = pkt.getYaw(); tt.origPitch = pkt.getPitch();
                            tt.sentRotInit = false;
                        }
                    } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
                        Map<Integer, TrackedText> map = bridge.trackedByViewer.get(uuid);
                        if (map == null || map.isEmpty()) return;
                        WrapperPlayServerDestroyEntities pkt = new WrapperPlayServerDestroyEntities(event);
                        for (int id : pkt.getEntityIds()) {
                            map.remove(id);
                        }
                    }
                }
            };
            PacketEvents.getAPI().getEventManager().registerListener(listener);
        }

        static void unregister() {
            if (listener != null) {
                try { PacketEvents.getAPI().getEventManager().unregisterListener(listener); } catch (Throwable ignored) {}
                listener = null;
            }
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static void handleMetadata(BedrockTextDisplayBridge bridge, User user, UUID uuid, PacketSendEvent event) {
            Map<Integer, TrackedText> map = bridge.trackedByViewer.get(uuid);
            if (map == null || map.isEmpty()) return;
            WrapperPlayServerEntityMetadata pkt = new WrapperPlayServerEntityMetadata(event);
            TrackedText tt = map.get(pkt.getEntityId());
            if (tt == null) return;

            List<EntityData<?>> list = pkt.getEntityMetadata();
            if (list == null || list.isEmpty()) return;

            EntityData textData = null;
            boolean alignChanged = false;

            // Pass 1: read billboard & styleFlags first so alignment is known before padding text
            for (EntityData<?> raw : list) {
                if (raw == null || raw.getValue() == null) continue;
                int idx = raw.getIndex();
                Object val = raw.getValue();
                if (idx == DISPLAY_IDX_BILLBOARD && val instanceof Byte b) {
                    if (tt.billboard != b) {
                        tt.billboard = b;
                        tt.sentRotInit = false;
                    }
                } else if (idx == TEXT_DISPLAY_IDX_STYLE_FLAGS && val instanceof Byte flags) {
                    int bits = flags & 0x18;
                    int newAlign = (bits == 0x08) ? ALIGN_LEFT : (bits == 0x10 ? ALIGN_RIGHT : ALIGN_CENTER);
                    if (tt.alignment != newAlign) {
                        tt.alignment = newAlign;
                        alignChanged = true;
                    }
                } else if (idx == TEXT_DISPLAY_IDX_TEXT && raw.getType() == EntityDataTypes.ADV_COMPONENT) {
                    textData = raw;
                }
            }

            if (textData != null) {
                Component rawComp = (Component) textData.getValue();
                tt.lastRawText = rawComp;
                if (tt.alignment == ALIGN_LEFT || tt.alignment == ALIGN_RIGHT) {
                    Component padded = padForAlignment(rawComp, tt.alignment);
                    if (padded != rawComp) {
                        textData.setValue(padded);
                        event.markForReEncode(true);
                    }
                }
            } else if (alignChanged && tt.lastRawText != null && (tt.alignment == ALIGN_LEFT || tt.alignment == ALIGN_RIGHT)) {
                Component padded = padForAlignment(tt.lastRawText, tt.alignment);
                if (padded != tt.lastRawText) {
                    // Send through pipeline so BedrockHex converts colors cleanly
                    REENTERING.set(Boolean.TRUE);
                    try {
                        user.sendPacket(new WrapperPlayServerEntityMetadata(
                                tt.entityId,
                                List.of(new EntityData<>(TEXT_DISPLAY_IDX_TEXT, EntityDataTypes.ADV_COMPONENT, padded))
                        ));
                    } finally {
                        REENTERING.set(Boolean.FALSE);
                    }
                }
            }
        }
    }
}
