package kz.kaizerextension;

import java.util.List;

import org.geysermc.geyser.api.entity.custom.CustomEntityDefinition;
import org.geysermc.geyser.api.entity.data.GeyserEntityDataTypes;
import org.geysermc.geyser.api.entity.property.type.GeyserFloatEntityProperty;
import org.geysermc.geyser.api.entity.property.type.GeyserIntEntityProperty;
import org.geysermc.geyser.api.event.java.ServerSpawnEntityEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineEntitiesEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineEntityPropertiesEvent;
import org.geysermc.geyser.api.util.Identifier;

/**
 * Registers the universal {@code kaizer:item_display} custom Bedrock entity and its 13 MoLang
 * properties (12 float transforms {@code tx/ty/tz}, {@code rx/ry/rz}, {@code sx/sy/sz},
 * {@code rrx/rry/rrz} + 1 packed 18-bit RGB integer {@code kaizer:tint} for ModelEngine hurt red
 * flashes and dynamic bone tints) via official Geyser 2.12+ APIs.
 *
 * <p>When {@code KaizerCore}'s {@code BedrockDisplayBridge} spawns a packet-only proxy armor stand
 * in the reserved ID range {@code [1_860_000_000, 1_900_000_000)} for any Java {@code ITEM_DISPLAY}
 * (ItemsAdder, Nexo, Oraxen, CraftEngine furniture, ModelEngine 4, BetterModel), this registrar
 * swaps its Bedrock entity definition to {@code kaizer:item_display} so Bedrock applies full
 * 3D translation, Euler rotation, non-uniform scale, and hurt/tint color overlays via MoLang
 * entity properties.</p>
 */
final class DisplayEntityRegistrar {

    static final Identifier ENTITY_ID = Identifier.of("kaizer:item_display");
    static final int PROXY_ID_MIN = 1_860_000_000;
    static final int PROXY_ID_MAX = 1_900_000_000;
    // 0 = untinted, 1..262144 = 1 + 18-bit RGB (6 bits per channel: R<<12 | G<<6 | B)
    static final int TINT_MAX = 262_144;

    private CustomEntityDefinition displayDef;
    private GeyserFloatEntityProperty propTx;
    private GeyserFloatEntityProperty propTy;
    private GeyserFloatEntityProperty propTz;
    private GeyserFloatEntityProperty propRx;
    private GeyserFloatEntityProperty propRy;
    private GeyserFloatEntityProperty propRz;
    private GeyserFloatEntityProperty propSx;
    private GeyserFloatEntityProperty propSy;
    private GeyserFloatEntityProperty propSz;
    private GeyserFloatEntityProperty propRrx;
    private GeyserFloatEntityProperty propRry;
    private GeyserFloatEntityProperty propRrz;
    private GeyserIntEntityProperty propTint;
    private GeyserIntEntityProperty propBillboard;
    private GeyserIntEntityProperty propMode;

    void registerEntity(GeyserDefineEntitiesEvent event) {
        displayDef = CustomEntityDefinition.of(ENTITY_ID);
        event.register(displayDef);
    }

    void registerProperties(GeyserDefineEntityPropertiesEvent event) {
        propTx = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:tx"), -16.0f, 16.0f, 0.0f);
        propTy = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:ty"), -16.0f, 16.0f, 0.0f);
        propTz = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:tz"), -16.0f, 16.0f, 0.0f);
        propRx = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:rx"), -180.0f, 180.0f, 0.0f);
        propRy = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:ry"), -180.0f, 180.0f, 0.0f);
        propRz = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:rz"), -180.0f, 180.0f, 0.0f);
        propSx = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:sx"), 0.0f, 16.0f, 1.0f);
        propSy = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:sy"), 0.0f, 16.0f, 1.0f);
        propSz = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:sz"), 0.0f, 16.0f, 1.0f);
        propRrx = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:rrx"), -180.0f, 180.0f, 0.0f);
        propRry = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:rry"), -180.0f, 180.0f, 0.0f);
        propRrz = event.registerFloatProperty(ENTITY_ID, Identifier.of("kaizer:rrz"), -180.0f, 180.0f, 0.0f);
        propTint = event.registerIntegerProperty(ENTITY_ID, Identifier.of("kaizer:tint"), 0, TINT_MAX, 0);
        // Billboard constraint: 0=FIXED, 1=VERTICAL, 2=HORIZONTAL, 3=CENTER (client-side 60fps MoLang)
        propBillboard = event.registerIntegerProperty(ENTITY_ID, Identifier.of("kaizer:bb"), 0, 3, 0);
        // Render calibration mode: 0=custom attachable, 1=vanilla block, 2=vanilla flat item, 3=vanilla tool/sword
        propMode = event.registerIntegerProperty(ENTITY_ID, Identifier.of("kaizer:mode"), 0, 3, 0);
    }

    boolean handleSpawn(ServerSpawnEntityEvent event) {
        if (displayDef == null) return false;
        int id = event.entityId();
        if (id < PROXY_ID_MIN || id >= PROXY_ID_MAX) return false;
        event.definition(displayDef);
        // Proxies must NEVER intercept Bedrock melee/interaction raycasts: zero size + no hitboxes.
        event.preSpawnConsumer(entity -> {
            entity.override(GeyserEntityDataTypes.WIDTH, 0.0f);
            entity.override(GeyserEntityDataTypes.HEIGHT, 0.0f);
            entity.override(GeyserEntityDataTypes.HITBOXES, List.of());
        });
        return true;
    }

    boolean isRegistered() {
        return displayDef != null && propSx != null && propRx != null && propTx != null
                && propRrx != null && propTint != null;
    }
}
