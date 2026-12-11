package kz.kaizerproxy;

import org.geysermc.geyser.api.GeyserApi;
import org.geysermc.geyser.api.connection.GeyserConnection;
import org.geysermc.geyser.api.entity.property.GeyserEntityProperty;
import org.geysermc.geyser.api.entity.property.type.GeyserFloatEntityProperty;
import org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty;
import org.geysermc.geyser.api.entity.type.GeyserEntity;
import org.geysermc.geyser.api.entity.type.player.GeyserPlayerEntity;
import org.geysermc.geyser.api.event.EventRegistrar;
import org.geysermc.geyser.api.event.bedrock.SessionLoadResourcePacksEvent;
import org.geysermc.geyser.api.extension.Extension;
import org.geysermc.geyser.api.pack.PackCodec;
import org.geysermc.geyser.api.pack.ResourcePack;
import org.slf4j.Logger;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Everything that touches the Geyser API (only loaded when Geyser is on this proxy). Mirrors what KaizerCore
 * does with Geyser-Spigot: property updates on Bedrock entities, the uniform scale fallback, and the
 * resource pack hook that hands out live packs at join.
 */
final class GeyserOps {

    /** How long an update waits for its entity to appear in Geyser's cache (right after a spawn) */
    private static final long WAIT_MS = 2000;

    private final Logger logger;
    /** definition id -> property id -> property */
    private final Map<String, Map<String, GeyserEntityProperty<?>>> propsByDefinition = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<Pending> pending = new ConcurrentLinkedQueue<>();
    private volatile boolean loggedPushError;

    private record Pending(UUID viewer, PropOp op, long until) {}

    GeyserOps(Logger logger) {
        this.logger = logger;
        GeyserApi.api();   // fails here (caught by the caller) when the API is missing
    }

    boolean isBedrock(UUID id) {
        try {
            return GeyserApi.api().isBedrockPlayer(id);
        } catch (Throwable t) {
            return false;
        }
    }

    List<String> extensionNames() {
        List<String> out = new ArrayList<>();
        try {
            for (Extension ext : GeyserApi.api().extensionManager().extensions()) {
                out.add(ext.description().name());
            }
        } catch (Throwable ignored) {}
        return out;
    }

    void forget(UUID viewer) {
        pending.removeIf(p -> p.viewer.equals(viewer));
    }

    /** Applies an update now, or keeps it for a moment when Geyser does not know the entity yet */
    void apply(UUID viewer, PropOp op) {
        if (!tryApply(viewer, op)) pending.add(new Pending(viewer, op, System.currentTimeMillis() + WAIT_MS));
    }

    void retryPending() {
        if (pending.isEmpty()) return;
        long now = System.currentTimeMillis();
        int n = pending.size();
        for (int i = 0; i < n; i++) {
            Pending p = pending.poll();
            if (p == null) break;
            if (tryApply(p.viewer, p.op)) continue;
            if (now < p.until) pending.add(p);
        }
    }

    /** @return false when the entity is not in Geyser's cache yet (worth retrying) */
    private boolean tryApply(UUID viewer, PropOp op) {
        GeyserConnection conn;
        try {
            conn = GeyserApi.api().connectionByUuid(viewer);
        } catch (Throwable t) {
            return true;
        }
        if (conn == null) return true;   // left, or not a Bedrock player: nothing to do
        GeyserEntity entity = find(conn, op);
        if (entity == null) return false;
        try {
            String def = entity.definition().identifier().toString();
            if (!op.defPrefix().isEmpty() && !def.startsWith(op.defPrefix())) {
                if (!Float.isNaN(op.fallbackScale())) {
                    entity.override(org.geysermc.geyser.api.entity.data.GeyserEntityDataTypes.SCALE, op.fallbackScale());
                }
                return true;
            }
            if (op.ids().length > 0) {
                Map<String, GeyserEntityProperty<?>> props = properties(def, entity);
                entity.updatePropertiesBatched(u -> {
                    for (int i = 0; i < op.ids().length; i++) {
                        GeyserEntityProperty<?> p = props.get(op.ids()[i]);
                        if (p == null) continue;   // an older KaizerExtension without this property
                        if (op.floats()[i] && p instanceof GeyserFloatEntityProperty fp) {
                            u.update(fp, Float.intBitsToFloat(op.values()[i]));
                        } else if (!op.floats()[i] && p instanceof GeyserIntEntityProperty ip) {
                            u.update(ip, op.values()[i]);
                        }
                    }
                }, false);
            }
            if (!Float.isNaN(op.scale())) {
                entity.override(org.geysermc.geyser.api.entity.data.GeyserEntityDataTypes.SCALE, op.scale());
            }
        } catch (Throwable t) {
            if (!loggedPushError) {
                loggedPushError = true;
                logger.warn("Could not update a Bedrock entity for KaizerCore: {}", t.toString());
            }
        }
        return true;
    }

    private static GeyserEntity find(GeyserConnection conn, PropOp op) {
        try {
            return switch (op.target()) {
                case PropOp.TARGET_SELF -> {
                    GeyserPlayerEntity self = conn.playerEntity();
                    yield self;
                }
                case PropOp.TARGET_UUID -> {
                    GeyserEntity e = conn.entities().byUuid(op.uuid());
                    yield e != null ? e : conn.entities().byJavaId(op.javaId());
                }
                default -> conn.entities().byJavaId(op.javaId());
            };
        } catch (Throwable t) {
            return null;
        }
    }

    private Map<String, GeyserEntityProperty<?>> properties(String def, GeyserEntity entity) {
        Map<String, GeyserEntityProperty<?>> cached = propsByDefinition.get(def);
        if (cached != null) return cached;
        Map<String, GeyserEntityProperty<?>> map = new HashMap<>();
        for (GeyserEntityProperty<?> p : entity.definition().properties()) {
            map.put(p.identifier().toString(), p);
        }
        propsByDefinition.put(def, map);
        return map;
    }

    /* ───────────── live Bedrock packs ───────────── */

    /** packs read once per file version (path + size + time), not at every join */
    private final Map<Path, Object[]> loaded = new ConcurrentHashMap<>();

    private ResourcePack load(Path p) {
        File f = p.toFile();
        long size = f.length(), time = f.lastModified();
        Object[] c = loaded.get(p);
        if (c != null && (long) c[1] == size && (long) c[2] == time) return (ResourcePack) c[0];
        ResourcePack pack = ResourcePack.create(PackCodec.path(p));
        loaded.put(p, new Object[]{pack, size, time});
        return pack;
    }

    /**
     * At each Bedrock join, the packs KaizerCore published replace a copy of the same pack (same UUID) that
     * Geyser loaded from its packs folder, like KaizerCore's own hook does with Geyser-Spigot.
     */
    void subscribePacks(Object plugin, PackStore store) {
        GeyserApi.api().eventBus().subscribe(EventRegistrar.of(plugin), SessionLoadResourcePacksEvent.class, event -> {
            try {
                Set<UUID> mine = new HashSet<>();
                for (Path p : store.files()) {
                    if (p == null || !p.toFile().isFile()) continue;
                    try {
                        ResourcePack pack = load(p);
                        UUID id = pack.uuid();
                        if (!mine.add(id)) continue;
                        boolean there = false;
                        for (ResourcePack rp : event.resourcePacks()) {
                            if (id.equals(rp.uuid())) {
                                there = true;
                                break;
                            }
                        }
                        if (there) event.unregister(id);
                        if (!event.register(pack)) logger.warn("Geyser did not take {} for a Bedrock player.", p.getFileName());
                    } catch (Throwable t) {
                        logger.warn("Could not give {} to a Bedrock player: {}", p.getFileName(), t.toString());
                    }
                }
            } catch (Throwable t) {
                logger.warn("Bedrock packs: {}", t.toString());
            }
        });
    }
}
