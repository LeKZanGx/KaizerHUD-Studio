package kz.kaizerconverter;

import kz.kaizerconverter.scan.HashCache;
import kz.kaizerconverter.scan.SourceScanner;
import kz.kaizerconverter.ui.KConvertGui;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Locale;

/**
 * {@code /kconvert} admin command — designed for fast one-tap use from mobile panels or in-game chat.
 */
public final class ConvertCommand implements CommandExecutor, TabCompleter {

    private final KaizerConverterPlugin plugin;

    public ConvertCommand(KaizerConverterPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command,
                             @NotNull String label, @NotNull String[] args) {
        if (!sender.hasPermission("kaizerconverter.admin")) {
            sender.sendMessage(Component.text("[KaizerConverter] No permission.", NamedTextColor.RED));
            return true;
        }

        if (args.length == 0) {
            if (sender instanceof Player player) {
                KConvertGui.openMain(plugin, player);
            } else {
                plugin.runConversion(sender, "all", false, false);
            }
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "gui", "settings", "ui" -> {
                if (sender instanceof Player player) {
                    KConvertGui.openMain(plugin, player);
                } else {
                    sender.sendMessage(Component.text("[KaizerConverter] The settings UI is for in-game players. Use /kconvert auto or edit config.yml.", NamedTextColor.YELLOW));
                }
            }
            case "anim", "anims", "animation", "animations" -> {
                if (sender instanceof Player player) {
                    KConvertGui.openAnimationNamespaces(plugin, player);
                } else {
                    sender.sendMessage(Component.text("[KaizerConverter] Use j2b.disabled-animation-namespaces in config.yml from console.", NamedTextColor.YELLOW));
                }
            }
            case "auto", "run" -> plugin.runConversion(sender, "all", false, false);
            case "j2b" -> plugin.runConversion(sender, "j2b", false, false);
            case "dialogue", "dialogues" -> plugin.runConversion(sender, "dialogues", false, false);
            case "hud" -> plugin.runConversion(sender, "hud", false, false);
            case "icons" -> plugin.runConversion(sender, "icons", false, false);
            case "force" -> {
                String mod = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "all";
                plugin.runConversion(sender, mod, true, false);
            }
            case "confirm" -> plugin.confirmPendingConversion(sender);
            case "backups" -> plugin.showBackups(sender);
            case "restore" -> {
                String target = args.length >= 2 ? args[1] : "latest";
                plugin.restoreBackup(sender, target);
            }
            case "status" -> showStatus(sender);
            case "reload" -> {
                plugin.reloadConfig();
                plugin.hashCache().load();
                sender.sendMessage(Component.text("[KaizerConverter] Reloaded config.yml & cache.", NamedTextColor.GREEN));
            }
            default -> {
                sender.sendMessage(Component.text("KaizerConverter Commands:", NamedTextColor.AQUA));
                sender.sendMessage(Component.text("  /kconvert            - Open converter Settings UI (auto-run from console)", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert anim       - Open per-namespace Animation Settings UI", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert run        - Auto-scan & convert all changed packs/plugins immediately", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert confirm    - Confirm overwriting existing converted packs (auto-backups old files)", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert j2b        - Convert J2B + BetterModel + Geyser mappings", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert dialogues  - Convert LuxDialogues -> KaizerCore + Bedrock", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert hud        - Convert BetterHud -> KaizerCore + Bedrock HUD", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert icons      - Render 2D/3D custom item icons only", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert status     - Show detected sources & cache status", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert force      - Force full rebuild (ignore SHA-256 cache)", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert backups    - List automatic backups in plugins/KaizerConverter/backups/", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert restore    - Restore previous backup (latest or backup name)", NamedTextColor.GRAY));
                sender.sendMessage(Component.text("  /kconvert reload     - Reload config.yml", NamedTextColor.GRAY));
            }
        }
        return true;
    }

    private void showStatus(CommandSender sender) {
        sender.sendMessage(Component.text("[KaizerConverter] Scanning plugins/ ...", NamedTextColor.GRAY));
        Sched.async(plugin, () -> {
            SourceScanner.ScanResult scan = plugin.createScanner().scan();
            HashCache cache = plugin.hashCache();
            Sched.global(plugin, () -> {
                sender.sendMessage(Component.text("=== KaizerConverter Status ===", NamedTextColor.AQUA));
                if (scan.hasResourcePacks()) {
                    StringBuilder sb = new StringBuilder();
                    for (SourceScanner.DetectedPack dp : scan.resourcePacks()) {
                        if (!sb.isEmpty()) sb.append(", ");
                        sb.append(dp.sourceName());
                    }
                    boolean upToDate = cache.isUpToDate("icons", plugin.iconsHash(scan, plugin.iconSize()),
                            plugin.outputDir().resolve("KaizerConverter_icons.mcpack"));
                    sender.sendMessage(Component.text("  [OK] Resource Packs: " + sb
                            + (upToDate ? " (cached)" : " (needs convert)"), NamedTextColor.GREEN));
                } else {
                    sender.sendMessage(Component.text("  [--] Resource Packs: none detected (drop .zip in plugins/KaizerConverter/input/)", NamedTextColor.DARK_GRAY));
                }

                if (scan.hasModels()) {
                    sender.sendMessage(Component.text("  [OK] 3D Entity Models (.bbmodel): " + scan.bbmodelCount() + " ready for J2B conversion", NamedTextColor.GREEN));
                } else {
                    sender.sendMessage(Component.text("  [--] 3D Entity Models: none detected", NamedTextColor.DARK_GRAY));
                }

                if (scan.hasLuxDialogues()) {
                    boolean up = cache.isUpToDate("dialogues", scan.moduleHashes().get("dialogues"),
                            plugin.outputDir().resolve("KaizerDialogue_kzdlg.mcpack"));
                    sender.sendMessage(Component.text("  [OK] LuxDialogues: ready" + (up ? " (cached)" : " (needs convert)"), NamedTextColor.GREEN));
                } else {
                    sender.sendMessage(Component.text("  [--] LuxDialogues: not installed", NamedTextColor.DARK_GRAY));
                }

                if (scan.hasHud()) {
                    String hudName = scan.hudPluginName() != null ? scan.hudPluginName() : "HUD";
                    boolean up = cache.isUpToDate("hud", scan.moduleHashes().get("hud"),
                            plugin.outputDir().resolve("custom_hud.mcpack"));
                    sender.sendMessage(Component.text("  [OK] " + hudName + ": ready" + (up ? " (cached)" : " (needs convert)"), NamedTextColor.GREEN));
                } else {
                    sender.sendMessage(Component.text("  [--] HUD (BetterHud / MythicHUD / HappyHUD): not installed", NamedTextColor.DARK_GRAY));
                }

                long freeMb = (Runtime.getRuntime().maxMemory()
                        - (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())) / (1024L * 1024L);
                sender.sendMessage(Component.text("  Heap available: ~" + freeMb + " MB", NamedTextColor.GRAY));
            });
        });
    }

    @Override
    public @NotNull List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
                                               @NotNull String alias, @NotNull String[] args) {
        if (!sender.hasPermission("kaizerconverter.admin")) return List.of();
        if (args.length == 1) {
            return List.of("gui", "settings", "anim", "animations", "run", "auto", "confirm", "j2b", "dialogues", "hud", "icons", "status", "force", "backups", "restore", "reload").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && "force".equalsIgnoreCase(args[0])) {
            return List.of("all", "j2b", "dialogues", "hud", "icons").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 && "restore".equalsIgnoreCase(args[0])) {
            List<String> opts = new java.util.ArrayList<>();
            opts.add("latest");
            for (var b : plugin.backupManager().listBackups()) opts.add(b.name());
            return opts.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
        }
        return List.of();
    }
}
