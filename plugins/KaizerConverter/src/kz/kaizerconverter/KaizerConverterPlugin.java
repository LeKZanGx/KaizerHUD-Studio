package kz.kaizerconverter;

import kz.kaizerconverter.deliver.BackupManager;
import kz.kaizerconverter.deliver.DeliveryManager;
import kz.kaizerconverter.dialogue.LuxDialogueConverter;
import kz.kaizerconverter.hud.BetterHudConverter;
import kz.kaizerconverter.j2b.ConfigItemReader;
import kz.kaizerconverter.j2b.J2BPackBuilder;
import kz.kaizerconverter.j2b.ServerItemInspector;
import kz.kaizerconverter.pack.PackAssetSource;
import kz.kaizerconverter.render.IconPackBuilder;
import kz.kaizerconverter.scan.HashCache;
import kz.kaizerconverter.scan.SourceScanner;
import kz.kaizerconverter.util.ConfigUpgrade;
import kz.kaizerconverter.util.ReportWriter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * KaizerConverter — Zero-PC Server-Side Auto-Converter & Headless 2D/3D Icon Renderer.
 * <p>
 * Runs asynchronously in a single-worker pipeline to protect server TPS and keep peak memory low
 * on budget 2–4 GB Minecraft hosts.
 */
public final class KaizerConverterPlugin extends JavaPlugin {

    private record PendingConfirm(String moduleFilter, boolean force, long expiresAtMs) {}

    private Path pluginsDir;
    private Path inputDir;
    private Path outputDir;
    private HashCache hashCache;
    private DeliveryManager delivery;
    private BackupManager backupManager;

    private final AtomicBoolean busy = new AtomicBoolean(false);
    private final AtomicInteger packVersionCounter = new AtomicInteger(1);
    private final Map<String, PendingConfirm> pendingConfirms = new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        List<String> upgraded = ConfigUpgrade.apply(getConfig());
        if (!upgraded.isEmpty()) {
            saveConfig();
            getLogger().info("Updated config.yml: " + String.join(", ", upgraded));
        }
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
        if (this.hashCache.ensureBuildSignature(computeBuildSignature())) {
            getLogger().info("Detected KaizerConverter plugin update — cleared stale SHA-256 cache.");
        }

        this.delivery = new DeliveryManager(this, pluginsDir);
        this.delivery.start();
        this.backupManager = new BackupManager(pluginsDir, data, outputDir);
        int startupMaxBackups = Math.max(1, getConfig().getInt("backup.max-backups", 2));
        int pruned = this.backupManager.pruneOldBackups(startupMaxBackups);
        if (pruned > 0) {
            getLogger().info("Auto-pruned " + pruned + " old backup(s) (keeping latest " + startupMaxBackups + ").");
        }

        ConvertCommand cmd = new ConvertCommand(this);
        PluginCommand pc = getCommand("kconvert");
        if (pc != null) {
            pc.setExecutor(cmd);
            pc.setTabCompleter(cmd);
        }

        int autoDelay = getConfig().getInt("auto-scan-delay-seconds", 0);
        if (autoDelay > 0) {
            Sched.globalLater(this, autoDelay * 20L, () -> runConversion(Bukkit.getConsoleSender(), "all", false, true));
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
    public BackupManager backupManager() { return backupManager; }

    private String computeBuildSignature() {
        String ver = getDescription().getVersion();
        try {
            Path jar = Path.of(getClass().getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(jar)) {
                return ver + ":" + Files.size(jar) + ":" + Files.getLastModifiedTime(jar).toMillis();
            }
        } catch (Throwable ignored) {}
        return ver;
    }

    private static String senderKey(CommandSender sender) {
        return sender == null ? "console" : sender.getName().toLowerCase(Locale.ROOT);
    }

    public void confirmPendingConversion(CommandSender sender) {
        String key = senderKey(sender);
        PendingConfirm pending = pendingConfirms.remove(key);
        if (pending == null || System.currentTimeMillis() > pending.expiresAtMs()) {
            sender.sendMessage(Component.text(
                    "[KaizerConverter] No pending conversion to confirm (or confirmation expired). Run /kconvert first.",
                    NamedTextColor.YELLOW));
            return;
        }
        runConversion(sender, pending.moduleFilter(), pending.force(), true);
    }

    public void showBackups(CommandSender sender) {
        List<BackupManager.BackupInfo> list = backupManager.listBackups();
        if (list.isEmpty()) {
            sender.sendMessage(Component.text("[KaizerConverter] No backups yet. Backups are created automatically whenever /kconvert replaces existing packs.", NamedTextColor.GRAY));
            return;
        }
        sender.sendMessage(Component.text("=== KaizerConverter Backups (" + list.size() + ") ===", NamedTextColor.AQUA));
        for (int i = 0; i < list.size(); i++) {
            BackupManager.BackupInfo b = list.get(i);
            String mb = String.format(Locale.ROOT, "%.2f MB", b.totalBytes() / (1024.0 * 1024.0));
            String tag = i == 0 ? " (latest)" : "";
            sender.sendMessage(Component.text("  - " + b.name() + tag + "  [" + b.fileCount() + " file(s), " + mb + "]", NamedTextColor.GREEN));
        }
        sender.sendMessage(Component.text("Use /kconvert restore [latest|<name>] to roll back.", NamedTextColor.GRAY));
    }

    public void restoreBackup(CommandSender sender, String target) {
        if (!busy.compareAndSet(false, true)) {
            sender.sendMessage(Component.text("[KaizerConverter] Another job is currently running. Please wait...", NamedTextColor.YELLOW));
            return;
        }
        sender.sendMessage(Component.text("[KaizerConverter] Restoring backup '" + target + "'...", NamedTextColor.AQUA));
        Sched.async(this, () -> {
            try {
                BackupManager.RestoreResult res = backupManager.restoreBackup(target, delivery);
                if (!res.ok()) {
                    msg(sender, "[KaizerConverter] " + res.message(), NamedTextColor.RED);
                } else {
                    hashCache.clear();
                    msg(sender, "[KaizerConverter] " + res.message(), NamedTextColor.GREEN);
                    if (res.restartRecommended()) {
                        msg(sender, "[KaizerConverter] Restart server/Geyser once so Bedrock clients load the restored .mcpack!", NamedTextColor.GOLD);
                    }
                }
            } finally {
                busy.set(false);
            }
        });
    }

    public void runConversion(CommandSender sender, String moduleFilter, boolean force) {
        runConversion(sender, moduleFilter, force, false);
    }

    public void runConversion(CommandSender sender, String moduleFilter, boolean force, boolean confirmed) {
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
        int iconSize = getConfig().getInt("icon-size", ConfigUpgrade.DEFAULT_ICON_SIZE);
        J2BPackBuilder.J2BOptions j2bOpts = readJ2BOptions();
        boolean doJ2b = getConfig().getBoolean("modules.j2b", true)
                && ("all".equals(moduleFilter) || "j2b".equals(moduleFilter));
        boolean doModels = getConfig().getBoolean("modules.models", true)
                && ("all".equals(moduleFilter) || "j2b".equals(moduleFilter));
        boolean doDialogues = getConfig().getBoolean("modules.dialogues", true)
                && ("all".equals(moduleFilter) || "dialogues".equals(moduleFilter) || "dialogue".equals(moduleFilter));
        boolean doHud = getConfig().getBoolean("modules.hud", true)
                && ("all".equals(moduleFilter) || "hud".equals(moduleFilter));
        boolean doIconsOnly = getConfig().getBoolean("modules.icons", true) && "icons".equals(moduleFilter);

        boolean requireConfirm = !confirmed && getConfig().getBoolean("backup.require-confirm-overwrite", true);
        int confirmTimeoutSec = Math.max(10, getConfig().getInt("backup.confirm-timeout-seconds", 60));
        int maxBackups = Math.max(1, getConfig().getInt("backup.max-backups", 2));
        boolean autoCleanStale = getConfig().getBoolean("backup.auto-clean-stale", true);

        // Inspect live server ItemStacks safely on the main/global thread before launching async conversion
        ServerItemInspector.LiveScan liveScan = doJ2b
                ? ServerItemInspector.inspect()
                : new ServerItemInspector.LiveScan(List.of(), List.of());

        Sched.async(this, () -> {
            ReportWriter report = new ReportWriter("KaizerConverter v" + getDescription().getVersion() + " Run Report");
            try {
                SourceScanner.ScanResult scan = createScanner().scan();
                List<ServerItemInspector.InspectedItem> liveItems = doJ2b
                        ? withConfigFallback(liveScan, report)
                        : List.of();
                report.info("Detected resource packs: " + scan.resourcePacks().size()
                        + ", live server items: " + liveScan.items().size()
                        + (liveItems.size() > liveScan.items().size()
                            ? " (+" + (liveItems.size() - liveScan.items().size()) + " from item configs)" : "")
                        + ", .bbmodel files: " + scan.bbmodelCount()
                        + ", LuxDialogues: " + scan.hasLuxDialogues()
                        + ", BetterHud: " + scan.hasBetterHud());

                // Pre-check which modules will actually rebuild (so unchanged runs never nag for confirmation)
                // The icon size is part of both hashes, so changing icon-size rebuilds without /kconvert force
                String j2bHash = scan.moduleHashes().getOrDefault("j2b", "")
                        + "|" + (doModels ? scan.moduleHashes().getOrDefault("models", "") : "")
                        + "|icon" + iconSize
                        + "|opts:" + j2bOpts.cacheKey();
                String iconsHash = iconsHash(scan, iconSize);
                boolean willRunJ2b = doJ2b && (scan.hasResourcePacks() || scan.hasModels())
                        && (force || !hashCache.isUpToDate("j2b", j2bHash, outputDir.resolve("kaizerj2b.mcpack")));
                boolean willRunIcons = !doJ2b && doIconsOnly && scan.hasResourcePacks()
                        && (force || !hashCache.isUpToDate("icons", iconsHash,
                        outputDir.resolve("KaizerConverter_icons.mcpack")));
                boolean willRunDialogues = doDialogues && scan.hasLuxDialogues()
                        && (force || !hashCache.isUpToDate("dialogues", scan.moduleHashes().get("dialogues"),
                        outputDir.resolve("KaizerDialogue_kzdlg.mcpack")));
                boolean willRunHud = doHud && scan.hasHud()
                        && (force || !hashCache.isUpToDate("hud", scan.moduleHashes().get("hud"),
                        outputDir.resolve("custom_hud.mcpack")));

                if (requireConfirm && (willRunJ2b || willRunIcons || willRunDialogues || willRunHud)) {
                    List<String> existing = backupManager.listExistingOutputs(moduleFilter);
                    if (!existing.isEmpty()) {
                        pendingConfirms.put(senderKey(sender), new PendingConfirm(
                                moduleFilter, force, System.currentTimeMillis() + confirmTimeoutSec * 1000L));
                        msg(sender, "[KaizerConverter] Existing converted pack(s) detected: " + String.join(", ", existing), NamedTextColor.GOLD);
                        msg(sender, "[KaizerConverter] Old files will be automatically backed up to plugins/KaizerConverter/backups/ before replacing.", NamedTextColor.GRAY);
                        msg(sender, "[KaizerConverter] Run /kconvert confirm within " + confirmTimeoutSec + "s to proceed.", NamedTextColor.AQUA);
                        return;
                    }
                }

                // Stage all new artifacts in a clean temp folder first so existing packs remain untouched if any step throws
                Path stagingDir = getDataFolder().toPath().resolve(".staging");
                cleanDirectory(stagingDir);
                Files.createDirectories(stagingDir);

                Path stagedJ2bPack = null, stagedItemMap = null, stagedBlockMap = null;
                int stagedJ2bAssets = 0;
                J2BPackBuilder.BuildSummary j2bSum = null;

                Path stagedIconsPack = null;
                IconPackBuilder.BuildSummary iconsSum = null;

                Path stagedDlgPack = null;
                Path stagedDlgKcDir = stagingDir.resolve("kc_dialogues");
                LuxDialogueConverter.ConvertSummary dlgSum = null;

                Path stagedHudPack = null;
                Path stagedHudKcDir = stagingDir.resolve("kc_hud");
                BetterHudConverter.ConvertSummary hudSum = null;

                boolean anyChanged = false;
                boolean restartNeeded = false;

                if (doJ2b) {
                    if (!scan.hasResourcePacks() && !scan.hasModels()) {
                        msg(sender, "  [--] No Java resource packs or .bbmodel files found.", NamedTextColor.GRAY);
                    } else if (!willRunJ2b) {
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
                            J2BPackBuilder builder = new J2BPackBuilder(source, iconSize, j2bOpts);
                            int ver = packVersionCounter.getAndIncrement();
                            Path kcDir = pluginsDir.resolve("KaizerCore");
                            j2bSum = builder.build(
                                    stagingDir, ver, liveItems, modelDirs, pluginsDir, kcDir, report);
                            stagedJ2bAssets = j2bSum.items2D() + j2bSum.items3D() + j2bSum.armors() + j2bSum.elytras()
                                    + j2bSum.blocks() + j2bSum.bbmodels();
                            stagedJ2bPack = j2bSum.mcpackPath();
                            stagedItemMap = j2bSum.itemMappingsPath();
                            stagedBlockMap = j2bSum.blockMappingsPath();
                        }
                    }
                } else if (doIconsOnly) {
                    if (!scan.hasResourcePacks()) {
                        msg(sender, "  [--] No Java resource packs found (CraftEngine / ItemsAdder / Nexo / Oraxen / input/*.zip).", NamedTextColor.GRAY);
                    } else if (!willRunIcons) {
                        msg(sender, "  [SKIP] Custom Icons unchanged (SHA-256 cached). Use /kconvert force to rebuild.", NamedTextColor.GRAY);
                        report.info("Icons module up-to-date (SHA-256 cached).");
                    } else {
                        msg(sender, "  [RUN] Rendering 2D/3D custom icons (" + iconSize + "x" + iconSize + ") from "
                                + scan.resourcePacks().size() + " pack(s)...", NamedTextColor.YELLOW);
                        try (PackAssetSource source = new PackAssetSource()) {
                            source.addDetected(scan.resourcePacks());
                            IconPackBuilder builder = new IconPackBuilder(source, iconSize);
                            int ver = packVersionCounter.getAndIncrement();
                            Path stIcons = stagingDir.resolve("KaizerConverter_icons.mcpack");
                            iconsSum = builder.build(stIcons, ver, report);
                            stagedIconsPack = stIcons;
                        }
                    }
                }

                // Phase 3: LuxDialogues -> staged KaizerCore dialogues + KaizerDialogue_kzdlg.mcpack
                if (doDialogues && scan.hasLuxDialogues()) {
                    if (!willRunDialogues) {
                        msg(sender, "  [SKIP] LuxDialogues unchanged (SHA-256 cached).", NamedTextColor.GRAY);
                    } else {
                        msg(sender, "  [RUN] Converting LuxDialogues -> KaizerCore & Bedrock...", NamedTextColor.YELLOW);
                        int ver = packVersionCounter.getAndIncrement();
                        dlgSum = LuxDialogueConverter.convert(
                                scan.luxDialoguesDir(), stagedDlgKcDir, stagingDir, ver, report);
                        if (dlgSum.dialoguesConverted() > 0 && dlgSum.mcpackPath() != null) {
                            stagedDlgPack = dlgSum.mcpackPath();
                        }
                    }
                }

                // Phase 4: Universal HUD (BetterHud / MythicHUD / HappyHUD) -> staged hud/hud.yml + custom_hud.mcpack
                if (doHud && scan.hasHud()) {
                    String hudName = scan.hudPluginName() != null ? scan.hudPluginName() : "HUD";
                    if (!willRunHud) {
                        msg(sender, "  [SKIP] " + hudName + " unchanged (SHA-256 cached).", NamedTextColor.GRAY);
                    } else {
                        msg(sender, "  [RUN] Converting " + hudName + " -> KaizerCore HUD & Bedrock...", NamedTextColor.YELLOW);
                        int ver = packVersionCounter.getAndIncrement();
                        try (PackAssetSource hudPackSrc = new PackAssetSource()) {
                            if (scan.hasResourcePacks()) hudPackSrc.addDetected(scan.resourcePacks());
                            hudSum = BetterHudConverter.convert(
                                    scan.hudDir(), stagedHudKcDir, stagingDir, ver, hudPackSrc, report);
                        }
                        if (hudSum.mcpackPath() != null) {
                            stagedHudPack = hudSum.mcpackPath();
                        }
                    }
                }

                // Never let a build that exported zero items replace a working item map (unless forced).
                if (stagedJ2bPack != null && stagedItemMap != null && !force) {
                    int newItems = countMappedItems(stagedItemMap);
                    int oldItems = countMappedItems(outputDir.resolve("geyser_item_mappings.json"));
                    if (newItems == 0 && oldItems > 0) {
                        report.warn("J2B build exported 0 items but the current geyser_item_mappings.json has "
                                + oldItems + "; kept the previous J2B pack and mappings.");
                        msg(sender, "  [WARN] J2B produced 0 items (current mappings have " + oldItems
                                + "). Kept the previous pack. See report.txt, or use /kconvert force to replace anyway.",
                                NamedTextColor.RED);
                        stagedJ2bPack = null;
                        stagedItemMap = null;
                        stagedBlockMap = null;
                    }
                }

                boolean hasStagedOutputs = stagedJ2bPack != null || stagedIconsPack != null
                        || stagedDlgPack != null || stagedHudPack != null;
                boolean staleDlg = autoCleanStale && "all".equals(moduleFilter) && doDialogues && !scan.hasLuxDialogues();
                boolean staleHud = autoCleanStale && "all".equals(moduleFilter) && doHud && !scan.hasHud();

                // All conversions succeeded! Now auto-backup old managed files once before replacing them.
                if (hasStagedOutputs || staleDlg || staleHud) {
                    Path backedUp = backupManager.createBackup(maxBackups, report);
                    if (backedUp != null) {
                        msg(sender, "  [BACKUP] Saved previous packs to backups/" + backedUp.getFileName()
                                + " (use /kconvert restore to roll back).", NamedTextColor.GRAY);
                    }
                }

                // Commit & deliver staged outputs atomically
                if (stagedJ2bPack != null && j2bSum != null) {
                    Path outPack = moveAtomic(stagedJ2bPack, outputDir.resolve("kaizerj2b.mcpack"));
                    Path outItem = moveAtomic(stagedItemMap, outputDir.resolve("geyser_item_mappings.json"));
                    Path outBlock = moveAtomic(stagedBlockMap, outputDir.resolve("geyser_block_mappings.json"));
                    hashCache.record("j2b", j2bHash, stagedJ2bAssets, outPack.getFileName().toString());
                    anyChanged = true;

                    DeliveryManager.DeliveryReport dr = delivery.deliverMcpack("geyserpack:kaizerj2b", outPack, report);
                    delivery.deliverMapping(outItem, report);
                    delivery.deliverMapping(outBlock, report);
                    restartNeeded |= dr.restartRecommended() || dr.queuedForProxy();
                    msg(sender, "  [OK] J2B: " + (j2bSum.items2D() + j2bSum.items3D()) + " items ("
                            + j2bSum.items3D() + " 3D), " + j2bSum.armors() + " armors, " + j2bSum.elytras()
                            + " elytras, " + j2bSum.blocks() + " blocks, " + j2bSum.tooltips() + " tooltips, "
                            + j2bSum.bbmodels() + " 3D models -> "
                            + (dr.targets().isEmpty() ? outPack.getFileName() : String.join(", ", dr.targets())),
                            NamedTextColor.GREEN);
                }

                if (stagedIconsPack != null && iconsSum != null) {
                    Path outPack = moveAtomic(stagedIconsPack, outputDir.resolve("KaizerConverter_icons.mcpack"));
                    hashCache.record("icons", iconsHash, iconsSum.totalRendered(), outPack.getFileName().toString());
                    anyChanged = true;

                    DeliveryManager.DeliveryReport dr = delivery.deliverMcpack("kaizerconverter_icons", outPack, report);
                    restartNeeded |= dr.restartRecommended();
                    msg(sender, "  [OK] Icons: " + iconsSum.totalRendered() + " rendered ("
                            + iconsSum.rendered2D() + " 2D, " + iconsSum.rendered3D() + " 3D, "
                            + iconsSum.mappingsCount() + " mappings) -> "
                            + (dr.targets().isEmpty() ? outPack.getFileName() : String.join(", ", dr.targets())),
                            NamedTextColor.GREEN);
                }

                if (stagedDlgPack != null && dlgSum != null) {
                    copyDirContents(stagedDlgKcDir, pluginsDir.resolve("KaizerCore").resolve("dialogues"));
                    Path outPack = moveAtomic(stagedDlgPack, outputDir.resolve("KaizerDialogue_kzdlg.mcpack"));
                    hashCache.record("dialogues", scan.moduleHashes().get("dialogues"), dlgSum.dialoguesConverted(), outPack.getFileName().toString());
                    anyChanged = true;

                    DeliveryManager.DeliveryReport dr = delivery.deliverMcpack("geyserpack:KaizerDialogue_kzdlg", outPack, report);
                    restartNeeded |= dr.restartRecommended() || dr.queuedForProxy();
                    msg(sender, "  [OK] Dialogues: " + dlgSum.dialoguesConverted() + " dialogue(s), "
                            + dlgSum.pagesConverted() + " page(s), " + dlgSum.themesPacked() + " theme(s) -> "
                            + (dr.targets().isEmpty() ? outPack.getFileName() : String.join(", ", dr.targets())),
                            NamedTextColor.GREEN);
                } else if (staleDlg && backupManager.removeStalePack("KaizerDialogue_kzdlg.mcpack")) {
                    msg(sender, "  [CLEAN] Removed stale KaizerDialogue_kzdlg.mcpack (backed up).", NamedTextColor.GRAY);
                    restartNeeded = true;
                }

                if (stagedHudPack != null && hudSum != null) {
                    String hudName = scan.hudPluginName() != null ? scan.hudPluginName() : "HUD";
                    copyDirContents(stagedHudKcDir, pluginsDir.resolve("KaizerCore").resolve("hud"));
                    Path outPack = moveAtomic(stagedHudPack, outputDir.resolve("custom_hud.mcpack"));
                    hashCache.record("hud", scan.moduleHashes().get("hud"), hudSum.imagesConverted(), outPack.getFileName().toString());
                    anyChanged = true;

                    DeliveryManager.DeliveryReport dr = delivery.deliverMcpack("geyserpack:custom_hud", outPack, report);
                    restartNeeded |= dr.restartRecommended() || dr.queuedForProxy();
                    msg(sender, "  [OK] " + hudName + ": " + hudSum.layoutsConverted() + " layout(s), "
                            + hudSum.imagesConverted() + " image(s), " + hudSum.barsConverted() + " bar(s), "
                            + hudSum.textSlots() + " text slot(s) -> "
                            + (dr.targets().isEmpty() ? outPack.getFileName() : String.join(", ", dr.targets())),
                            NamedTextColor.GREEN);
                } else if (staleHud && backupManager.removeStalePack("custom_hud.mcpack")) {
                    msg(sender, "  [CLEAN] Removed stale custom_hud.mcpack (backed up).", NamedTextColor.GRAY);
                    restartNeeded = true;
                }

                cleanDirectory(stagingDir);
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

    /** Number of Geyser v2 item mapping entries in a {@code geyser_item_mappings.json}; 0 when missing/unreadable. */
    static int countMappedItems(Path mappingFile) {
        if (mappingFile == null || !Files.isRegularFile(mappingFile)) return 0;
        try {
            com.google.gson.JsonElement root = com.google.gson.JsonParser.parseString(
                    Files.readString(mappingFile, java.nio.charset.StandardCharsets.UTF_8));
            if (!root.isJsonObject() || !root.getAsJsonObject().has("items")
                    || !root.getAsJsonObject().get("items").isJsonObject()) return 0;
            int n = 0;
            for (Map.Entry<String, com.google.gson.JsonElement> e : root.getAsJsonObject().getAsJsonObject("items").entrySet()) {
                if (e.getValue().isJsonArray()) n += e.getValue().getAsJsonArray().size();
            }
            return n;
        } catch (Exception e) {
            return 0;
        }
    }

    private static Path moveAtomic(Path src, Path dst) throws java.io.IOException {
        if (src == null || !Files.isRegularFile(src)) return dst;
        if (dst.getParent() != null) Files.createDirectories(dst.getParent());
        Path tmp = dst.resolveSibling(dst.getFileName() + ".tmp");
        Files.copy(src, tmp, StandardCopyOption.REPLACE_EXISTING);
        Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
        return dst;
    }

    private static void copyDirContents(Path srcDir, Path dstDir) throws java.io.IOException {
        if (!Files.isDirectory(srcDir)) return;
        Files.createDirectories(dstDir);
        try (var walk = Files.walk(srcDir)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) {
                Path rel = srcDir.relativize(p);
                moveAtomic(p, dstDir.resolve(rel));
            }
        }
    }

    /** Cache key of the icons-only module: the source hash plus the configured icon size. */
    String iconsHash(SourceScanner.ScanResult scan, int iconSize) {
        return scan.moduleHashes().get("icons") + "|icon" + iconSize;
    }

    public int iconSize() {
        return getConfig().getInt("icon-size", ConfigUpgrade.DEFAULT_ICON_SIZE);
    }

    public J2BPackBuilder.J2BOptions readJ2BOptions() {
        var cfg = getConfig();
        java.util.Set<String> disabledNs = new java.util.LinkedHashSet<>();
        for (String s : cfg.getStringList("j2b.disabled-animation-namespaces")) {
            if (s != null && !s.isBlank()) {
                disabledNs.add(s.trim().toLowerCase(Locale.ROOT));
            }
        }
        return new J2BPackBuilder.J2BOptions(
                cfg.getBoolean("j2b.animated-textures", true),
                java.util.Collections.unmodifiableSet(disabledNs),
                cfg.getBoolean("j2b.armor-elytra", true),
                cfg.getBoolean("j2b.custom-blocks", true),
                cfg.getBoolean("j2b.bitmap-fonts", true),
                cfg.getBoolean("j2b.custom-sounds", true),
                cfg.getBoolean("j2b.more-rows-chests", true),
                cfg.getBoolean("j2b.bedrock-hex", true),
                cfg.getBoolean("j2b.hide-back-cosmetics-fp", true),
                cfg.getBoolean("j2b.custom-tooltips", true)
        );
    }

    public record NamespaceAnimInfo(String namespace, int animatedCount) {}

    /** Scans all detected resource packs (and configured disabled entries) for namespaces & animated texture counts. */
    public List<NamespaceAnimInfo> scanPackNamespaces(SourceScanner.ScanResult scan) {
        Map<String, Integer> animCounts = new java.util.TreeMap<>();
        if (scan != null && scan.hasResourcePacks()) {
            try (PackAssetSource source = new PackAssetSource()) {
                source.addDetected(scan.resourcePacks());
                collectNamespaces(source, animCounts);
            } catch (Exception ignored) {}
        }
        for (String ns : getConfig().getStringList("j2b.disabled-animation-namespaces")) {
            if (ns != null && !ns.isBlank()) {
                animCounts.putIfAbsent(ns.trim().toLowerCase(Locale.ROOT), 0);
            }
        }
        List<NamespaceAnimInfo> list = new ArrayList<>();
        for (Map.Entry<String, Integer> e : animCounts.entrySet()) {
            list.add(new NamespaceAnimInfo(e.getKey(), e.getValue()));
        }
        list.sort((a, b) -> {
            int ha = a.animatedCount() > 0 ? 0 : 1;
            int hb = b.animatedCount() > 0 ? 0 : 1;
            if (ha != hb) return Integer.compare(ha, hb);
            int cmpCount = Integer.compare(b.animatedCount(), a.animatedCount());
            return cmpCount != 0 ? cmpCount : a.namespace().compareTo(b.namespace());
        });
        return list;
    }

    public static void collectNamespaces(PackAssetSource source, Map<String, Integer> outAnimCounts) {
        if (source == null || outAnimCounts == null) return;
        for (String p : source.listAll("assets/")) {
            if (!p.startsWith("assets/")) continue;
            String rest = p.substring(7);
            int slash = rest.indexOf('/');
            if (slash <= 0) continue;
            String ns = rest.substring(0, slash).toLowerCase(Locale.ROOT);
            String sub = rest.substring(slash + 1);
            if (sub.startsWith("textures/") || sub.startsWith("models/") || sub.startsWith("items/")) {
                outAnimCounts.putIfAbsent(ns, 0);
                if (sub.startsWith("textures/") && sub.endsWith(".png.mcmeta")) {
                    outAnimCounts.merge(ns, 1, Integer::sum);
                }
            }
        }
    }

    /**
     * Live items plus whatever the Nexo / Oraxen item configs add that the live read missed, with a report
     * warning for every item plugin that is installed but gave back nothing or threw on some items.
     */
    private List<ServerItemInspector.InspectedItem> withConfigFallback(ServerItemInspector.LiveScan liveScan,
                                                                       ReportWriter report) {
        for (ServerItemInspector.PluginStats s : liveScan.plugins()) {
            if (s.apiError() != null) {
                report.warn(s.plugin() + " is installed but its item API failed: " + s.apiError());
            } else if (s.read() == 0 && s.failed() == 0) {
                report.warn(s.plugin() + " is installed but returned 0 items. It may still have been loading:"
                        + " run /kconvert force again once the server has fully started.");
            }
            if (s.failed() > 0) {
                report.warn(s.failed() + " " + s.plugin() + " item(s) could not be read and were skipped (first: "
                        + s.firstError() + ")");
            }
        }
        List<String> errors = new ArrayList<>();
        List<ServerItemInspector.InspectedItem> fromConfig = ConfigItemReader.read(pluginsDir, errors);
        for (String e : errors) report.warn("Item config not readable: " + e);
        List<ServerItemInspector.InspectedItem> merged = ConfigItemReader.mergeMissing(liveScan.items(), fromConfig);
        int added = merged.size() - liveScan.items().size();
        if (added > 0) {
            report.info("Item configs filled in " + added + " item(s) the live server did not return"
                    + " (base material from Nexo/Oraxen items/*.yml).");
        }
        return merged;
    }

    private static void cleanDirectory(Path dir) {
        if (!Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }

    private void msg(CommandSender sender, String text, NamedTextColor color) {
        Sched.global(this, () -> sender.sendMessage(Component.text(text, color)));
    }
}
