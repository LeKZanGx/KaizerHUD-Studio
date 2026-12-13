package kz.kaizerconverter;

import kz.kaizerconverter.deliver.DeliveryManager;
import kz.kaizerconverter.dialogue.LuxDialogueConverter;
import kz.kaizerconverter.hud.BetterHudConverter;
import kz.kaizerconverter.j2b.J2BPackBuilder;
import kz.kaizerconverter.j2b.ServerItemInspector;
import kz.kaizerconverter.pack.PackAssetSource;
import kz.kaizerconverter.render.IconPackBuilder;
import kz.kaizerconverter.scan.HashCache;
import kz.kaizerconverter.scan.SourceScanner;
import kz.kaizerconverter.util.ReportWriter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * KaizerConverter — Zero-PC Server-Side Auto-Converter & Headless 2D/3D Icon Renderer.
 * <p>
 * Runs asynchronously in a single-worker pipeline to protect server TPS and keep peak memory low
 * on budget 2–4 GB Minecraft hosts.
 */
public final class KaizerConverterPlugin extends JavaPlugin {

    private Path pluginsDir;
    private Path inputDir;
    private Path outputDir;
    private HashCache hashCache;
    private DeliveryManager delivery;

    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final AtomicInteger packVersionCounter = new AtomicInteger(1);

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Path data = getDataFolder().toPath();
        this.pluginsDir = data.getParent() != null ? data.getParent() : Path.of("plugins");
        this.inputDir = data.resolve("input");
        this.outputDir = data.resolve("output");
        try {
            Files.createDirectories(inputDir);
            Files.createDirectories(outputDir);
        } catch (Exception ignored) {}

        this.hashCache = new HashCache(data.resolve("cache.json"));
        this.hashCache.load();

        this.delivery = new DeliveryManager(this, pluginsDir);
        this.delivery.start();

        ConvertCommand cmd = new ConvertCommand(this);
        PluginCommand pc = getCommand("kconvert");
        if (pc != null) {
            pc.setExecutor(cmd);
            pc.setTabCompleter(cmd);
        }

        int autoDelay = getConfig().getInt("auto-scan-delay-seconds", 0);
        if (autoDelay > 0) {
            Sched.globalLater(this, autoDelay * 20L, () -> runConversion(Bukkit.getConsoleSender(), "all", false));
        }

        getLogger().info("KaizerConverter v" + getDescription().getVersion()
                + " ready (Zero-PC server-side converter). Run /kconvert or /kconvert status.");
    }

    @Override
    public void onDisable() {
        if (delivery != null) delivery.stop();
        if (hashCache != null) hashCache.save();
    }

    public SourceScanner createScanner() {
        List<String> extra = getConfig().getStringList("extra-packs");
        return new SourceScanner(pluginsDir, inputDir, extra);
    }

    public HashCache hashCache() { return hashCache; }
    public Path outputDir() { return outputDir; }

    public void runConversion(CommandSender sender, String moduleFilter, boolean force) {
        if (!busy.compareAndSet(false, true)) {
            sender.sendMessage(Component.text("[KaizerConverter] A conversion job is already running. Please wait...", NamedTextColor.YELLOW));
            return;
        }

        long freeMb = (Runtime.getRuntime().maxMemory()
                - (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())) / (1024L * 1024L);
        int minHeap = getConfig().getInt("min-free-heap-mb", 128);
        if (freeMb < minHeap) {
            sender.sendMessage(Component.text("[KaizerConverter] Low free heap (~" + freeMb
                    + " MB < " + minHeap + " MB). Running carefully in streaming mode...", NamedTextColor.YELLOW));
        }

        sender.sendMessage(Component.text("[KaizerConverter] Scanning server packs & plugins...", NamedTextColor.AQUA));
        int iconSize = getConfig().getInt("icon-size", 32);
        boolean doJ2b = getConfig().getBoolean("modules.j2b", true)
                && ("all".equals(moduleFilter) || "j2b".equals(moduleFilter));
        boolean doModels = getConfig().getBoolean("modules.models", true)
                && ("all".equals(moduleFilter) || "j2b".equals(moduleFilter));
        boolean doDialogues = getConfig().getBoolean("modules.dialogues", true)
                && ("all".equals(moduleFilter) || "dialogues".equals(moduleFilter) || "dialogue".equals(moduleFilter));
        boolean doHud = getConfig().getBoolean("modules.hud", true)
                && ("all".equals(moduleFilter) || "hud".equals(moduleFilter));
        boolean doIconsOnly = getConfig().getBoolean("modules.icons", true) && "icons".equals(moduleFilter);

        // Inspect live server ItemStacks safely on the main/global thread before launching async conversion
        List<ServerItemInspector.InspectedItem> liveItems = doJ2b
                ? ServerItemInspector.inspectLiveServer()
                : List.of();

        Sched.async(this, () -> {
            ReportWriter report = new ReportWriter("KaizerConverter v" + getDescription().getVersion() + " Run Report");
            try {
                SourceScanner.ScanResult scan = createScanner().scan();
                report.info("Detected resource packs: " + scan.resourcePacks().size()
                        + ", live server items: " + liveItems.size()
                        + ", .bbmodel files: " + scan.bbmodelCount()
                        + ", LuxDialogues: " + scan.hasLuxDialogues()
                        + ", BetterHud: " + scan.hasBetterHud());

                boolean anyChanged = false;
                boolean restartNeeded = false;

                if (doJ2b) {
                    if (!scan.hasResourcePacks() && !scan.hasModels()) {
                        msg(sender, "  [--] No Java resource packs or .bbmodel files found.", NamedTextColor.GRAY);
                    } else {
                        String j2bHash = scan.moduleHashes().getOrDefault("j2b", "")
                                + "|" + (doModels ? scan.moduleHashes().getOrDefault("models", "") : "");
                        Path outPack = outputDir.resolve("kaizerj2b.mcpack");
                        if (!force && hashCache.isUpToDate("j2b", j2bHash, outPack)) {
                            msg(sender, "  [SKIP] J2B + Models unchanged (SHA-256 cached). Use /kconvert force to rebuild.", NamedTextColor.GRAY);
                            report.info("J2B module up-to-date (SHA-256 cached).");
                        } else {
                            msg(sender, "  [RUN] Converting J2B pack (" + scan.resourcePacks().size() + " pack(s), "
                                    + liveItems.size() + " live items, " + (doModels ? scan.bbmodelCount() : 0) + " .bbmodels)...",
                                    NamedTextColor.YELLOW);
                            List<Path> modelDirs = new ArrayList<>();
                            if (doModels) {
                                modelDirs.addAll(scan.betterModelDirs());
                                modelDirs.addAll(scan.modelEngineDirs());
                            }
                            try (PackAssetSource source = new PackAssetSource()) {
                                source.addDetected(scan.resourcePacks());
                                J2BPackBuilder builder = new J2BPackBuilder(source, iconSize);
                                int ver = packVersionCounter.getAndIncrement();
                                Path kcDir = pluginsDir.resolve("KaizerCore");
                                J2BPackBuilder.BuildSummary sum = builder.build(
                                        outputDir, ver, liveItems, modelDirs, pluginsDir, kcDir, report);
                                int totalAssets = sum.items2D() + sum.items3D() + sum.armors() + sum.elytras()
                                        + sum.blocks() + sum.bbmodels();
                                hashCache.record("j2b", j2bHash, totalAssets, outPack.getFileName().toString());
                                anyChanged = true;

                                DeliveryManager.DeliveryReport dr = delivery.deliverMcpack("geyserpack:kaizerj2b", sum.mcpackPath(), report);
                                delivery.deliverMapping(sum.itemMappingsPath(), report);
                                delivery.deliverMapping(sum.blockMappingsPath(), report);
                                restartNeeded |= dr.restartRecommended() || dr.queuedForProxy();
                                msg(sender, "  [OK] J2B: " + (sum.items2D() + sum.items3D()) + " items ("
                                        + sum.items3D() + " 3D), " + sum.armors() + " armors, " + sum.elytras()
                                        + " elytras, " + sum.blocks() + " blocks, " + sum.tooltips() + " tooltips, "
                                        + sum.bbmodels() + " 3D models -> "
                                        + (dr.targets().isEmpty() ? outPack.getFileName() : String.join(", ", dr.targets())),
                                        NamedTextColor.GREEN);
                            }
                        }
                    }
                } else if (doIconsOnly) {
                    if (!scan.hasResourcePacks()) {
                        msg(sender, "  [--] No Java resource packs found (CraftEngine / ItemsAdder / Nexo / Oraxen / input/*.zip).", NamedTextColor.GRAY);
                    } else {
                        String hash = scan.moduleHashes().get("icons");
                        Path outPack = outputDir.resolve("KaizerConverter_icons.mcpack");
                        if (!force && hashCache.isUpToDate("icons", hash, outPack)) {
                            msg(sender, "  [SKIP] Custom Icons unchanged (SHA-256 cached). Use /kconvert force to rebuild.", NamedTextColor.GRAY);
                            report.info("Icons module up-to-date (SHA-256 cached).");
                        } else {
                            msg(sender, "  [RUN] Rendering 2D/3D custom icons (" + iconSize + "x" + iconSize + ") from "
                                    + scan.resourcePacks().size() + " pack(s)...", NamedTextColor.YELLOW);
                            try (PackAssetSource source = new PackAssetSource()) {
                                source.addDetected(scan.resourcePacks());
                                IconPackBuilder builder = new IconPackBuilder(source, iconSize);
                                int ver = packVersionCounter.getAndIncrement();
                                IconPackBuilder.BuildSummary sum = builder.build(outPack, ver, report);
                                hashCache.record("icons", hash, sum.totalRendered(), outPack.getFileName().toString());
                                anyChanged = true;

                                DeliveryManager.DeliveryReport dr = delivery.deliverMcpack("kaizerconverter_icons", outPack, report);
                                restartNeeded |= dr.restartRecommended();
                                msg(sender, "  [OK] Icons: " + sum.totalRendered() + " rendered ("
                                        + sum.rendered2D() + " 2D, " + sum.rendered3D() + " 3D, "
                                        + sum.mappingsCount() + " mappings) -> "
                                        + (dr.targets().isEmpty() ? outPack.getFileName() : String.join(", ", dr.targets())),
                                        NamedTextColor.GREEN);
                            }
                        }
                    }
                }

                // Phase 3: LuxDialogues -> KaizerCore dialogues + KaizerDialogue_kzdlg.mcpack
                if (doDialogues && scan.hasLuxDialogues()) {
                    String dHash = scan.moduleHashes().get("dialogues");
                    Path outPack = outputDir.resolve("KaizerDialogue_kzdlg.mcpack");
                    if (!force && hashCache.isUpToDate("dialogues", dHash, outPack)) {
                        msg(sender, "  [SKIP] LuxDialogues unchanged (SHA-256 cached).", NamedTextColor.GRAY);
                    } else {
                        msg(sender, "  [RUN] Converting LuxDialogues -> KaizerCore & Bedrock...", NamedTextColor.YELLOW);
                        Path kcDialogues = pluginsDir.resolve("KaizerCore").resolve("dialogues");
                        int ver = packVersionCounter.getAndIncrement();
                        LuxDialogueConverter.ConvertSummary dSum = LuxDialogueConverter.convert(
                                scan.luxDialoguesDir(), kcDialogues, outputDir, ver, report);
                        if (dSum.dialoguesConverted() > 0 && dSum.mcpackPath() != null) {
                            hashCache.record("dialogues", dHash, dSum.dialoguesConverted(), outPack.getFileName().toString());
                            anyChanged = true;
                            DeliveryManager.DeliveryReport dr = delivery.deliverMcpack("geyserpack:KaizerDialogue_kzdlg", dSum.mcpackPath(), report);
                            restartNeeded |= dr.restartRecommended() || dr.queuedForProxy();
                            msg(sender, "  [OK] Dialogues: " + dSum.dialoguesConverted() + " dialogue(s), "
                                    + dSum.pagesConverted() + " page(s), " + dSum.themesPacked() + " theme(s) -> "
                                    + (dr.targets().isEmpty() ? outPack.getFileName() : String.join(", ", dr.targets())),
                                    NamedTextColor.GREEN);
                        }
                    }
                }

                // Phase 4: Universal HUD (BetterHud / MythicHUD / HappyHUD) -> KaizerCore hud/hud.yml + custom_hud.mcpack
                if (doHud && scan.hasHud()) {
                    String hudName = scan.hudPluginName() != null ? scan.hudPluginName() : "HUD";
                    String hHash = scan.moduleHashes().get("hud");
                    Path outPack = outputDir.resolve("custom_hud.mcpack");
                    if (!force && hashCache.isUpToDate("hud", hHash, outPack)) {
                        msg(sender, "  [SKIP] " + hudName + " unchanged (SHA-256 cached).", NamedTextColor.GRAY);
                    } else {
                        msg(sender, "  [RUN] Converting " + hudName + " -> KaizerCore HUD & Bedrock...", NamedTextColor.YELLOW);
                        Path kcHud = pluginsDir.resolve("KaizerCore").resolve("hud");
                        int ver = packVersionCounter.getAndIncrement();
                        BetterHudConverter.ConvertSummary hSum;
                        try (PackAssetSource hudPackSrc = new PackAssetSource()) {
                            if (scan.hasResourcePacks()) hudPackSrc.addDetected(scan.resourcePacks());
                            hSum = BetterHudConverter.convert(
                                    scan.hudDir(), kcHud, outputDir, ver, hudPackSrc, report);
                        }
                        if (hSum.mcpackPath() != null) {
                            hashCache.record("hud", hHash, hSum.imagesConverted(), outPack.getFileName().toString());
                            anyChanged = true;
                            DeliveryManager.DeliveryReport dr = delivery.deliverMcpack("geyserpack:custom_hud", hSum.mcpackPath(), report);
                            restartNeeded |= dr.restartRecommended() || dr.queuedForProxy();
                            msg(sender, "  [OK] " + hudName + ": " + hSum.layoutsConverted() + " layout(s), "
                                    + hSum.imagesConverted() + " image(s), " + hSum.barsConverted() + " bar(s), "
                                    + hSum.textSlots() + " text slot(s) -> "
                                    + (dr.targets().isEmpty() ? outPack.getFileName() : String.join(", ", dr.targets())),
                                    NamedTextColor.GREEN);
                        }
                    }
                }

                report.writeTo(getDataFolder().toPath().resolve("report.txt"));

                if (anyChanged) {
                    delivery.reloadKaizerCoreIfConfigured();
                }

                String tail = "Done in " + report.elapsedMs() + " ms ("
                        + report.warningCount() + " warnings, see plugins/KaizerConverter/report.txt).";
                msg(sender, "[KaizerConverter] " + tail, NamedTextColor.AQUA);
                if (restartNeeded) {
                    msg(sender, "[KaizerConverter] Restart server/Geyser once so Bedrock clients load the updated .mcpack!", NamedTextColor.GOLD);
                }
            } catch (Throwable t) {
                report.error("Conversion failed: " + t);
                getLogger().severe("Conversion failed: " + t.getMessage());
                msg(sender, "[KaizerConverter] Conversion failed: " + t.getMessage(), NamedTextColor.RED);
                try { report.writeTo(getDataFolder().toPath().resolve("report.txt")); } catch (Exception ignored) {}
            } finally {
                busy.set(false);
            }
        });
    }

    private void msg(CommandSender sender, String text, NamedTextColor color) {
        Sched.global(this, () -> sender.sendMessage(Component.text(text, color)));
    }
}
