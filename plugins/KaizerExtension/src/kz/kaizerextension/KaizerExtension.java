package kz.kaizerextension;

import org.geysermc.event.subscribe.Subscribe;
import org.geysermc.geyser.api.event.java.ServerSpawnEntityEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineEntitiesEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineEntityPropertiesEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserDefineResourcePacksEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserPostInitializeEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserPreInitializeEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserShutdownEvent;
import org.geysermc.geyser.api.extension.Extension;
import org.geysermc.geyser.api.pack.PackCodec;
import org.geysermc.geyser.api.pack.ResourcePack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * KaizerExtension — Universal Geyser companion extension for KaizerHUD Studio &amp; KaizerCore.
 *
 * <ul>
 *   <li>Plugin-agnostic: works seamlessly alongside ItemsAdder, Nexo, Oraxen, CraftEngine,
 *       ModelEngine 4, and BetterModel without locking servers to any single content plugin.</li>
 *   <li>Universal Display Entity Mode: registers {@code kaizer:item_display} with 12 float MoLang
 *       properties ({@code tx/ty/tz}, {@code rx/ry/rz}, {@code sx/sy/sz}, {@code rrx/rry/rrz})
 *       so furniture and multi-part display models render with full 3D transforms on Bedrock.</li>
 *   <li>Auto-detects sibling extensions (CraftEngine Bedrock, GeyserDisplayEntity, GeyserModelEngine)
 *       and yields overlapping modules automatically to avoid conflicts.</li>
 *   <li>Auto-loads unified {@code .mcpack} bundles placed in {@code extensions/KaizerExtension/packs/}.</li>
 * </ul>
 */
public final class KaizerExtension implements Extension {

    private final DisplayEntityRegistrar displayRegistrar = new DisplayEntityRegistrar();
    private final ModelEntityRegistrar modelRegistrar = new ModelEntityRegistrar();
    private final ElytraPropertyRegistrar elytraRegistrar = new ElytraPropertyRegistrar();
    private ConfigLoader config;
    private ConflictDetector.ScanResult conflicts;
    private volatile boolean displayEntityActive = true;
    private volatile boolean nativeModelsActive = true;
    private volatile boolean customElytrasActive = true;
    private int loadedPacks;

    @Subscribe
    public void onPreInit(GeyserPreInitializeEvent event) {
        try {
            config = ConfigLoader.load(dataFolder());
            Files.createDirectories(dataFolder().resolve("packs"));
        } catch (IOException e) {
            logger().warning("Could not initialize KaizerExtension config/packs folder: " + e.getMessage());
        }
        displayEntityActive = config == null || config.getBoolean("display-entities", true);
        nativeModelsActive = config == null || config.getBoolean("native-models", true);
        customElytrasActive = config == null || config.getBoolean("custom-elytras", true);
        if (nativeModelsActive) {
            modelRegistrar.scanPacks(dataFolder());
        }
        if (customElytrasActive) {
            elytraRegistrar.scanPacks(dataFolder());
        }
        logger().info("KaizerExtension " + description().version() + " initialized (universal cross-plugin mode).");
    }

    @Subscribe
    public void onDefineEntities(GeyserDefineEntitiesEvent event) {
        if (displayEntityActive) {
            displayRegistrar.registerEntity(event);
        }
        if (nativeModelsActive && !modelRegistrar.modelIds().isEmpty()) {
            modelRegistrar.registerEntities(event);
        }
    }

    @Subscribe
    public void onDefineEntityProperties(GeyserDefineEntityPropertiesEvent event) {
        if (displayEntityActive) {
            displayRegistrar.registerProperties(event);
        }
        if (nativeModelsActive && !modelRegistrar.modelIds().isEmpty()) {
            modelRegistrar.registerProperties(event);
        }
        if (customElytrasActive) {
            try {
                elytraRegistrar.registerProperties(event);
            } catch (Throwable t) {
                logger().warning("Could not register `kaizer:elytra` player property: " + t.getMessage());
            }
        }
    }

    @Subscribe
    public void onServerSpawnEntity(ServerSpawnEntityEvent event) {
        if (ModelEntityRegistrar.inModelRange(event.entityId())) {
            // a KaizerCore model stand-in: its model, or nothing (never the stand-in pig)
            if (nativeModelsActive) modelRegistrar.handleSpawn(event, msg -> logger().warning(msg));
            else event.setCancelled(true);
            return;
        }
        if (displayEntityActive) {
            displayRegistrar.handleSpawn(event);
        }
    }

    @Subscribe
    public void onDefineResourcePacks(GeyserDefineResourcePacksEvent event) {
        if (config != null && !config.getBoolean("auto-load-packs", true)) {
            return;
        }
        Path packsDir = dataFolder().resolve("packs");
        if (!Files.isDirectory(packsDir)) return;

        try (Stream<Path> stream = Files.list(packsDir)) {
            List<Path> files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase();
                        return n.endsWith(".mcpack") || n.endsWith(".zip");
                    })
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();

            for (Path file : files) {
                try {
                    event.register(ResourcePack.create(PackCodec.path(file)));
                    loadedPacks++;
                    logger().info("Loaded Kaizer unified Bedrock pack: " + file.getFileName());
                } catch (Throwable t) {
                    logger().warning("Failed to load pack " + file.getFileName() + ": " + t.getMessage());
                }
            }
        } catch (IOException e) {
            logger().warning("Failed scanning KaizerExtension/packs: " + e.getMessage());
        }
    }

    @Subscribe
    public void onPostInit(GeyserPostInitializeEvent event) {
        boolean autoDetect = config == null || config.getBoolean("auto-detect-conflicts", true);
        conflicts = ConflictDetector.scan(extensionManager(), this);

        if (autoDetect) {
            if (conflicts.craftEngineBedrock()) {
                displayEntityActive = false;
                logger().info("Detected CraftEngine Bedrock Extension — KaizerExtension yields DisplayEntity translation and runs in HUD/GUI/MoreRows companion mode.");
            } else if (conflicts.geyserDisplayEntity()) {
                displayEntityActive = false;
                logger().info("Detected GeyserDisplayEntity — KaizerExtension yields DisplayEntity translation.");
            } else if (displayEntityActive && displayRegistrar.isRegistered()) {
                logger().info("Universal Display Entity Mode active (`kaizer:item_display`, 12 MoLang float transforms + `kaizer:tint` hurt/color overlay) for ItemsAdder/Nexo/Oraxen/CraftEngine/ModelEngine/BetterModel.");
            }
            if (conflicts.geyserModelEngine()) {
                nativeModelsActive = false;
                logger().info("Detected GeyserModelEngine — KaizerExtension yields native ModelEngine entities.");
            } else if (nativeModelsActive && modelRegistrar.registeredCount() > 0) {
                logger().info("Native ModelEngine Mode active (" + modelRegistrar.registeredCount()
                        + " `kaizer_meg:*` custom entities: " + String.join(", ", modelRegistrar.modelIds()) + ").");
            }
            if (conflicts.geyserModelEngine() && conflicts.geyserExtras()) {
                logger().warning("Warning: both GeyserModelEngine and GeyserExtras are installed; GeyserExtras is known to break GeyserModelEngine.");
            }
            if (customElytrasActive && elytraRegistrar.isRegistered()) {
                logger().info("Custom Elytra Mode active (`kaizer:elytra` on `minecraft:player`, range 0.."
                        + elytraRegistrar.registeredMaxId()
                        + ", pack entries=" + elytraRegistrar.scannedMaxId() + ").");
            }
        }
        if (config != null && config.getBoolean("debug", false)) {
            logger().info("KaizerExtension summary: packs=" + loadedPacks
                    + ", displayEntityActive=" + displayEntityActive
                    + ", siblingExtensions=" + conflicts.detectedNames());
        }
    }

    @Subscribe
    public void onShutdown(GeyserShutdownEvent event) {
        logger().info("KaizerExtension shutting down cleanly.");
    }
}
