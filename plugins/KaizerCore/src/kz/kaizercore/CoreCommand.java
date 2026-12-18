package kz.kaizercore;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** /kcore (also /kui) open|close|list|reload|fov|speed|hud|map|link|unlink|live, and /kzbos = /kcore hud */
final class CoreCommand implements TabExecutor {
    private final KaizerCorePlugin plugin;

    CoreCommand(KaizerCorePlugin plugin) { this.plugin = plugin; }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("kzbos")) return hud(sender, label, args, 0);
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        boolean admin = sender.hasPermission("kaizerui.admin");
        switch (sub) {
            case "open" -> {
                if (args.length < 2) { usage(sender, label); return true; }
                Player target = target(sender, args, 2, admin);
                if (target == null) return true;
                MenuDef m = plugin.menuFor(target, args[1]);
                if (m == null) { sender.sendMessage(plugin.msg("no-menu", "%menu%", args[1])); return true; }
                if (target == sender && !sender.hasPermission("kaizerui.use")) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                plugin.open(target, m);
            }
            case "close" -> {
                Player target = target(sender, args, 1, admin);
                if (target != null) plugin.close(target);
            }
            case "list" -> {
                if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                if (plugin.menus().isEmpty()) { sender.sendMessage(Texts.component("&7No menus loaded.")); return true; }
                // one line per GUI set: "<namespace>: id (/cmd), id, ..."
                java.util.Map<String, StringBuilder> bySet = new java.util.LinkedHashMap<>();
                for (MenuDef m : plugin.menus()) {
                    StringBuilder sb = bySet.computeIfAbsent(m.set(), k -> new StringBuilder());
                    if (sb.length() > 0) sb.append("&7, ");
                    sb.append("&f").append(m.id).append(m.command.isEmpty() ? "" : " &8(/" + m.command + ")");
                }
                for (var e : bySet.entrySet()) sender.sendMessage(Texts.component("&7Menus &b" + e.getKey() + "&7: " + e.getValue()));
            }
            case "reload" -> {
                if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                for (Player p : Bukkit.getOnlinePlayers()) if (plugin.javaMenuOpen(p)) plugin.close(p);
                int n = plugin.reloadAll();
                if (plugin.liveSync() != null) plugin.liveSync().start();
                plugin.reloadHud();
                sender.sendMessage(plugin.msg("reloaded", "%count%", String.valueOf(n)));
            }
            case "fov" -> {
                if (!(sender instanceof Player p)) { sender.sendMessage(plugin.msg("players-only")); return true; }
                if (args.length < 2) {
                    sender.sendMessage(Texts.component("&7Menus are sized for FOV &f" + (int) plugin.fovOf(p) + "&7. &f/" + label + " fov <30-110>&7: bigger number = bigger menu · &f/" + label + " fov reset&7: back to the server default"));
                    return true;
                }
                if (args[1].equalsIgnoreCase("reset")) {
                    plugin.clearFov(p);
                    sender.sendMessage(plugin.msg("fov-set", "%fov%", String.valueOf((int) plugin.fovOf(p))));
                    return true;
                }
                double v = parse(args[1], 70);
                v = Math.max(30, Math.min(110, v));
                plugin.setFov(p, v);
                sender.sendMessage(plugin.msg("fov-set", "%fov%", String.valueOf((int) v)));
            }
            case "speed" -> {
                if (!(sender instanceof Player p)) { sender.sendMessage(plugin.msg("players-only")); return true; }
                if (args.length < 2) {
                    int pct = plugin.sensitivity().detectedPercent(p.getUniqueId());
                    String auto = pct >= 0 ? (pct + "%") : "learning (look around in game)";
                    sender.sendMessage(Texts.component("&7Auto-sensitivity: &f" + auto + " &8· &7multiplier: &f" + plugin.speedOf(p) + " &8· &f/" + label + " speed <0.2-5>"));
                    return true;
                }
                double v = Math.max(0.2, Math.min(5, parse(args[1], 1)));
                plugin.setSpeed(p, v);
                sender.sendMessage(plugin.msg("speed-set", "%speed%", String.valueOf(v)));
            }
            case "bhudtest" -> {
                if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                Player target = target(sender, args, 1, admin);
                if (target == null) return true;
                if (plugin.bedrockHud() == null) {
                    sender.sendMessage(Texts.component("&cBedrock HUD menus are not enabled (no Floodgate / Geyser)."));
                    return true;
                }
                if (!plugin.isBedrock(target)) {
                    sender.sendMessage(Texts.component("&eNote: &f" + target.getName() + " &7is not detected as a Bedrock player."));
                }
                plugin.bedrockHud().openPoc(target);
                sender.sendMessage(Texts.component("&aOpened Bedrock Dynamic HUD POC for &f" + target.getName()));
            }
            case "hud" -> { return hud(sender, label, args, 1); }
            case "minimap", "map" -> {
                HudMap mm = plugin.hudMap();
                if (!(sender instanceof Player p)) { sender.sendMessage(plugin.msg("players-only")); return true; }
                if (args.length >= 2 && args[1].equalsIgnoreCase("status")) {
                    String why = mm.whyNot(p);
                    int[] c = mm.running() ? mm.counts(p) : new int[2];
                    int[] st = plugin.channel().stats(p);
                    String homeSrc = Homes.source();
                    int homeTotal = mm.homesOf(p).size();
                    int pinsMax = mm.hudPins();
                    int pinsShown = mm.pinCells(p, p.getWorld(), p.getLocation().getX(), p.getLocation().getZ(), mm.step(), mm.cells(), Math.max(5, pinsMax), mm.hudCircle()).size();
                    sender.sendMessage(Texts.component("&7Minimap: " + (mm.running() ? "&arunning &7(" + (mm.inHud() ? "drawn by the HUD's Minimap element" : "ready - no Minimap element in the HUD yet; GUI Map elements use it") + ")" : "&coff &7(minimap.enabled" + (MapRenderer.folia() ? ", not on Folia" : "") + ")")
                            + "\n&7for you: " + (why == null ? "&ayes" : "&cno &7- " + why)
                            + "\n&7chunks drawn in this world: &f" + c[0] + " &8- &7waiting: &f" + c[1]
                            + "\n&7homes: &f" + homeTotal + " &7(" + (homeSrc.isEmpty() ? "no homes plugin" : homeSrc) + ") &8- &7pins in map: &f" + pinsShown + " &7(hud.yml max " + pinsMax + ")"
                            + (st == null ? "" : "\n&7sent: HUD titles &f" + st[0] + "&7, maps &f" + st[1] + "&7, paused for other titles &f" + st[2] + "&7 times")));
                    return true;
                }
                if (!mm.running()) {
                    sender.sendMessage(Texts.component("&cThe minimap is off on this server."
                            + (admin ? " &7Set &fminimap.enabled: true&7 in config.yml (and add a Minimap element in HUD Studio, or a Map element in GUI Studio), then&f/" + label + " reload&7." : "")));
                    return true;
                }
                if (!sender.hasPermission("kaizerui.minimap")) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                boolean on = args.length >= 2 ? !args[1].equalsIgnoreCase("off") : !mm.isOn(p);
                mm.setOn(p, on);
                sender.sendMessage(Texts.component(on
                        ? "&aMinimap on." + (plugin.isBedrock(p) ? "" : " &7(It shows for Bedrock players.)")
                        : "&7Minimap off. &f/" + label + " minimap&7 turns it back on."));
            }
            case "link" -> {
                if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                LiveSync ls = plugin.liveSync();
                if (ls == null || !ls.listening()) {
                    sender.sendMessage(Texts.component("&cLive Sync is off. &7Set &flive-sync.enabled: true&7 in config.yml, then &f/" + label + " reload&7."));
                    return true;
                }
                String code = ls.newPairCode();
                sender.sendMessage(Texts.component("&bLive Sync &7pairing code: &f&l" + code + " &7(5 minutes)\n"
                        + "&7In KaizerHUD Studio press &fLive&7, enter &f" + ls.address() + "&7 (your server's address and port) and this code."));
            }
            case "unlink" -> {
                if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                int n = plugin.liveSync() == null ? 0 : plugin.liveSync().unlinkAll();
                sender.sendMessage(Texts.component("&7Live Sync: removed &f" + n + "&7 linked Studio" + (n == 1 ? "" : "s") + ". Link again with &f/" + label + " link&7."));
            }
            case "live" -> {
                if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                LiveSync ls = plugin.liveSync();
                boolean on = ls != null && ls.listening();
                sender.sendMessage(Texts.component("&bLive Sync: " + (on ? "&aon &7(listening on &f" + ls.listenAddress() + "&7, Studio uses &f" + ls.address() + "&7)" : "&coff")
                        + " &8· &7linked: &f" + (ls == null ? 0 : ls.linkedCount())
                        + " &8· &7drafts: &f" + (ls == null ? 0 : ls.draftCount())
                        + " &8· &7pack signature: &f" + packSignatures()));
            }
            case "trident" -> {
                if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                double curY = plugin.bedrockTridentYOffset();
                double curBack = plugin.bedrockTridentBackOffset();
                boolean curDbg = plugin.bedrockTridentDebug();
                if (args.length >= 2) {
                    String op = args[1].toLowerCase(Locale.ROOT);
                    switch (op) {
                        case "y" -> {
                            if (args.length < 3) {
                                sender.sendMessage(Texts.component("&7Usage: &f/" + label + " trident y <blocks> &7(now &f" + curY + "&7)"));
                                return true;
                            }
                            double v = Math.max(-5.0, Math.min(8.0, parse(args[2], curY)));
                            plugin.setBedrockTridentOffsets(v, curBack, curDbg);
                            sender.sendMessage(Texts.component("&aBedrock trident Y offset set to &f" + v + "&a (live-updated)."));
                            return true;
                        }
                        case "back" -> {
                            if (args.length < 3) {
                                sender.sendMessage(Texts.component("&7Usage: &f/" + label + " trident back <blocks> &7(now &f" + curBack + "&7)"));
                                return true;
                            }
                            double v = Math.max(-3.0, Math.min(4.0, parse(args[2], curBack)));
                            plugin.setBedrockTridentOffsets(curY, v, curDbg);
                            sender.sendMessage(Texts.component("&aBedrock trident back offset set to &f" + v + "&a (live-updated)."));
                            return true;
                        }
                        case "debug" -> {
                            boolean next = !curDbg;
                            plugin.setBedrockTridentOffsets(curY, curBack, next);
                            sender.sendMessage(Texts.component("&7Bedrock trident debug logging: " + (next ? "&aon" : "&coff")));
                            return true;
                        }
                        case "reset" -> {
                            plugin.setBedrockTridentOffsets(BedrockTridentFix.DEFAULT_Y_OFFSET, BedrockTridentFix.DEFAULT_BACK_OFFSET, false);
                            sender.sendMessage(Texts.component("&aBedrock trident offsets reset to &fy=" + BedrockTridentFix.DEFAULT_Y_OFFSET + " back=" + BedrockTridentFix.DEFAULT_BACK_OFFSET + "&a."));
                            return true;
                        }
                        default -> {
                            sender.sendMessage(Texts.component("&b/" + label + " trident &7[y <num>|back <num>|debug|reset]"));
                            return true;
                        }
                    }
                }
                BedrockTridentFix tf = plugin.tridentFix();
                List<String> active = tf == null ? List.of() : tf.statusLines();
                StringBuilder sb = new StringBuilder("&bBedrock Trident Proxy: ")
                        .append(tf != null && tf.active() ? "&aon" : "&coff")
                        .append(" &8· &7y=&f").append(curY)
                        .append(" &7back=&f").append(curBack)
                        .append(" &7debug=&f").append(curDbg ? "on" : "off")
                        .append(" &8· &7active=&f").append(active.size());
                for (String line : active) sb.append("\n&7  ").append(line);
                sb.append("\n&7Live tune: &f/").append(label).append(" trident y <num> &8| &f/").append(label).append(" trident back <num> &8| &f/").append(label).append(" trident debug");
                sender.sendMessage(Texts.component(sb.toString()));
            }
            case "hex" -> {
                BedrockHex hx = plugin.bedrockHex();
                if (hx == null) {
                    sender.sendMessage(Texts.component("&cBedrockHex is not initialized."));
                    return true;
                }
                String op = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "status";
                switch (op) {
                    case "test" -> hx.sendTestCard(sender);
                    case "preview", "toggle" -> {
                        if (!(sender instanceof Player p)) { sender.sendMessage(plugin.msg("players-only")); return true; }
                        if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                        boolean on = hx.togglePreview(p.getUniqueId());
                        sender.sendMessage(Texts.component(on
                                ? "&aBedrockHex preview &lON&a — you now see the converted Bedrock output."
                                : "&7BedrockHex preview &lOFF&7 — back to native client output."));
                    }
                    case "mode" -> {
                        if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                        if (args.length < 3) {
                            sender.sendMessage(Texts.component("&7Usage: &f/" + label + " hex mode <hybrid|bedrock27|legacy16> &7(now &f" + hx.engine().getMode().name() + "&7)"));
                            return true;
                        }
                        BedrockHexEngine.Mode m = BedrockHexEngine.Mode.parse(args[2]);
                        hx.setMode(m);
                        sender.sendMessage(Texts.component("&aBedrockHex mode set to &f" + m.name() + "&a."));
                    }
                    case "material" -> {
                        if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                        boolean next = args.length >= 3 ? Boolean.parseBoolean(args[2]) : !hx.engine().isUseMaterialColors();
                        hx.setMaterialColors(next);
                        sender.sendMessage(Texts.component("&aBedrockHex material colors (§g-§v): " + (next ? "&aon" : "&coff")));
                    }
                    case "reload" -> {
                        if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                        plugin.reloadConfig();
                        hx.reload();
                        sender.sendMessage(Texts.component("&aBedrockHex reloaded: &7" + hx.statusLine()));
                    }
                    default -> sender.sendMessage(Texts.component("&bBedrockHex: " + hx.statusLine()
                            + "\n&7Commands: &f/" + label + " hex <test|status|mode|material|preview|reload>"));
                }
            }
            case "dialogue", "dlg" -> {
                DialogueManager dm = plugin.dialogueManager();
                if (dm == null) {
                    sender.sendMessage(Texts.component("&cDialogue system is not initialized."));
                    return true;
                }
                String op = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "list";
                switch (op) {
                    case "start", "open", "play" -> {
                        if (args.length < 3) {
                            sender.sendMessage(Texts.component("&7Usage: &f/" + label + " dlg start <id> [page] [player]"));
                            return true;
                        }
                        DialogueDef def = dm.get(args[2]);
                        if (def == null) {
                            sender.sendMessage(Texts.component("&cDialogue not found: &f" + args[2] + " &7(check plugins/KaizerCore/dialogues/)"));
                            return true;
                        }
                        String pageId = null;
                        Player target;
                        if (args.length >= 5) {
                            pageId = args[3];
                            target = target(sender, args, 4, admin);
                        } else if (args.length == 4) {
                            Player maybePlayer = Bukkit.getPlayerExact(args[3]);
                            if (maybePlayer != null && def.page(args[3]) == null) {
                                target = target(sender, args, 3, admin);
                            } else {
                                pageId = args[3];
                                target = target(sender, args, 99, admin);
                            }
                        } else {
                            target = target(sender, args, 99, admin);
                        }
                        if (target == null) return true;
                        if (target == sender && !sender.hasPermission("kaizerui.use")) {
                            sender.sendMessage(plugin.msg("no-permission"));
                            return true;
                        }
                        if (!dm.startDialogue(target, def.id, pageId)) {
                            sender.sendMessage(Texts.component("&cCould not start dialogue &f" + def.id + (pageId == null ? "" : " &7(page: &f" + pageId + "&7)")));
                        }
                    }
                    case "stop", "close" -> {
                        Player target = target(sender, args, 2, admin);
                        if (target != null) dm.stop(target, true);
                    }
                    case "list" -> {
                        StringBuilder sb = new StringBuilder("&bDialogues &7(" + dm.all().size() + "): ");
                        for (DialogueDef d : dm.all()) {
                            sb.append("&f").append(d.id).append(" &8[").append(d.theme).append(", ").append(d.pages.size()).append("p]&7, ");
                        }
                        sender.sendMessage(Texts.component(dm.all().isEmpty()
                                ? "&7No dialogues loaded in &fplugins/KaizerCore/dialogues/&7."
                                : sb.substring(0, sb.length() - 4)));
                    }
                    case "reload" -> {
                        if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                        int count = dm.reload();
                        sender.sendMessage(Texts.component("&aReloaded &f" + count + "&a dialogue(s) from &fplugins/KaizerCore/dialogues/&a."));
                    }
                    default -> sender.sendMessage(Texts.component("&b/" + label + " dlg start <id> [page] [player] &8| &bstop [player] &8| &blist &8| &breload"));
                }
            }
            case "mousetest" -> {
                if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                if (!(sender instanceof Player p)) { sender.sendMessage(plugin.msg("players-only")); return true; }
                JavaDialogs dlg = plugin.dialogs();
                if (dlg == null) {
                    sender.sendMessage(Texts.component("&cReal mouse menus need Paper 1.21.6+ (Dialog API not available on this server)."));
                    return true;
                }
                dlg.openTest(p, args.length >= 2 ? args[1] : "small");
            }
            case "addons", "addon" -> {
                if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                AddonManager am = plugin.addonManager();
                if (am == null) {
                    sender.sendMessage(Texts.component("&cAddon manager is not initialized."));
                    return true;
                }
                String op = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "list";
                switch (op) {
                    case "list" -> {
                        var list = am.list();
                        String sk = plugin.skriptHooked() ? "&aon" : "&7off";
                        if (list.isEmpty()) {
                            sender.sendMessage(Texts.component("&bKaizerCore Addons &7(0) &8| &7Skript: " + sk
                                    + "\n&7Drop addon &f.jar&7 files into &fplugins/KaizerCore/addons/&7 then run &f/" + label + " addons reload&7."));
                        } else {
                            StringBuilder sb = new StringBuilder("&bKaizerCore Addons &7(" + list.size() + ") &8| &7Skript: " + sk);
                            for (AddonManager.LoadedAddon la : list) {
                                sb.append("\n&7 - &a").append(la.desc.name())
                                        .append(" &fv").append(la.desc.version())
                                        .append(" &8[").append(la.desc.id()).append("]");
                                if (!la.desc.author().isEmpty()) sb.append(" &7by &f").append(la.desc.author());
                            }
                            sender.sendMessage(Texts.component(sb.toString()));
                        }
                    }
                    case "reload" -> {
                        if (args.length >= 3) {
                            String id = args[2];
                            boolean ok = am.reloadOne(id);
                            if (ok) {
                                plugin.reloadMenusOnly();
                                sender.sendMessage(Texts.component("&aHot-reloaded addon &f" + id + "&a."));
                            } else {
                                sender.sendMessage(Texts.component("&cCould not reload addon &f" + id + "&c (check console & plugins/KaizerCore/addons/)."));
                            }
                        } else {
                            int count = am.reloadAll();
                            plugin.reloadMenusOnly();
                            sender.sendMessage(Texts.component("&aReloaded &f" + count + "&a addon(s) from &fplugins/KaizerCore/addons/&a."));
                        }
                    }
                    case "info" -> {
                        if (args.length < 3) {
                            sender.sendMessage(Texts.component("&7Usage: &f/" + label + " addons info <id>"));
                            return true;
                        }
                        AddonManager.LoadedAddon la = am.get(args[2]);
                        if (la == null) {
                            sender.sendMessage(Texts.component("&cAddon not loaded: &f" + args[2]));
                            return true;
                        }
                        var reg = plugin.addons();
                        StringBuilder sb = new StringBuilder("&bAddon: &f").append(la.desc.name())
                                .append(" &7v").append(la.desc.version())
                                .append(" &8[").append(la.desc.id()).append("]");
                        if (!la.desc.author().isEmpty()) sb.append("\n&7Author: &f").append(la.desc.author());
                        if (!la.desc.description().isEmpty()) sb.append("\n&7Desc: &f").append(la.desc.description());
                        sb.append("\n&7JAR: &f").append(la.sourceJar.getFileName());
                        if (reg != null) {
                            var hooks = reg.prefixesForOwner(la.desc.id());
                            sb.append("\n&7Registered hooks: &f").append(hooks.isEmpty() ? "(none)" : String.join(", ", hooks));
                        }
                        sender.sendMessage(Texts.component(sb.toString()));
                    }
                    default -> sender.sendMessage(Texts.component("&b/" + label + " addons &7<list|reload [id]|info <id>>"));
                }
            }
            default -> usage(sender, label);
        }
        return true;
    }

    /**
     * /kcore hud [toggle|reload|status], and /kzbos [reload] (KaizerMultiBar's command: no word = toggle).
     * Needs kaizermultibar.command (as before) or kaizerui.admin.
     */
    private boolean hud(CommandSender sender, String label, String[] args, int at) {
        String what = args.length > at ? args[at].toLowerCase(Locale.ROOT) : "toggle";
        if (!sender.hasPermission("kaizermultibar.command") && !sender.hasPermission("kaizerui.admin")) {
            sender.sendMessage(plugin.msg("no-permission"));
            return true;
        }
        Hud hud = plugin.hud();
        String cmd = "/" + label + (at == 0 ? "" : " hud");
        switch (what) {
            case "reload" -> {
                plugin.reloadHud();
                String why = hud.offReason();
                sender.sendMessage(Texts.component("&aHUD reloaded (hud/hud.yml)." + (why == null ? " &7It is on." : " &eThe HUD is off: &7" + why + ".")));
            }
            case "status" -> {
                if (!(sender instanceof Player p)) { sender.sendMessage(plugin.msg("players-only")); return true; }
                int[] st = plugin.channel().stats(p);
                sender.sendMessage(Texts.component("&7HUD: " + (hud.enabled() ? "&aon" : "&coff &7(" + hud.offReason() + ")")
                        + " &8- &7you: " + (plugin.isBedrock(p) ? "Bedrock" : "Java") + (hud.shows(p) ? "&a (gets the HUD)" : "&7 (no HUD: Java players need kaizermultibar.show)")
                        + (hud.isHidden(p) ? " &8- &cturned off (" + cmd + ")" : "")
                        + (st == null ? "" : "\n&7sent: HUD titles &f" + st[0] + "&7, maps &f" + st[1] + "&7, paused for other titles &f" + st[2] + "&7 times")));
            }
            case "toggle" -> {
                if (!(sender instanceof Player p)) { sender.sendMessage(plugin.msg("players-only")); return true; }
                if (!hud.enabled()) { sender.sendMessage(Texts.component("&cThe HUD is off on this server" + (sender.hasPermission("kaizerui.admin") ? ": &7" + hud.offReason() : "") + ".")); return true; }
                boolean on = hud.toggle(p);
                plugin.channel().hudChanged(p);
                sender.sendMessage(Texts.component(on ? "&aHUD on." : "&7HUD off. &f" + cmd + "&7 turns it back on."));
            }
            default -> sender.sendMessage(Texts.component("&b" + cmd + " [toggle|reload|status]"));
        }
        return true;
    }

    private Player target(CommandSender sender, String[] args, int idx, boolean admin) {
        if (args.length > idx) {
            if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return null; }
            Player p = Bukkit.getPlayerExact(args[idx]);
            if (p == null) sender.sendMessage(plugin.msg("player-not-found", "%player%", args[idx]));
            return p;
        }
        if (sender instanceof Player p) return p;
        sender.sendMessage(plugin.msg("players-only"));
        return null;
    }

    private static double parse(String s, double def) {
        try { return Double.parseDouble(s); } catch (NumberFormatException e) { return def; }
    }

    private void usage(CommandSender sender, String label) {
        sender.sendMessage(Texts.component("&b/" + label + " open <menu> [player] &7— open a menu\n"
                + "&b/" + label + " close [player] &7— close it\n"
                + "&b/" + label + " fov <degrees> &7— size menus for your FOV\n"
                + "&b/" + label + " speed <x> &7— cursor speed\n"
                + "&b/" + label + " hud [toggle|reload|status] &7— the Bedrock HUD (also /kzbos)\n"
                + "&b/" + label + " minimap [on|off|status] &7— the map on the Bedrock HUD\n"
                + "&b/" + label + " hex [test|status|mode|material|preview|reload] &7— Bedrock Hex RGB gradients\n"
                + "&b/" + label + " dlg <start|stop|list|reload> &7— Interactive RPG Dialogues (Java + Bedrock)\n"
                + "&b/" + label + " addons <list|reload|info> &7— KaizerCore Addons (plugins/KaizerCore/addons/)\n"
                + "&b/" + label + " list &7| &b/" + label + " reload\n"
                + "&b/" + label + " link &7| &b/" + label + " unlink &7| &b/" + label + " live &7— KaizerHUD Studio Live Sync"));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1 && !command.getName().equalsIgnoreCase("kzbos")) {
            for (String s : List.of("open", "close", "addons", "mousetest", "dlg", "dialogue", "fov", "speed", "hud", "minimap", "trident", "hex", "list", "reload", "link", "unlink", "live")) if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 2 && (args[0].equalsIgnoreCase("addons") || args[0].equalsIgnoreCase("addon"))) {
            for (String s : List.of("list", "reload", "info")) if (s.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 3 && (args[0].equalsIgnoreCase("addons") || args[0].equalsIgnoreCase("addon"))
                && (args[1].equalsIgnoreCase("reload") || args[1].equalsIgnoreCase("info"))) {
            AddonManager am = plugin.addonManager();
            if (am != null) for (AddonManager.LoadedAddon la : am.list()) if (la.desc.id().startsWith(args[2].toLowerCase(Locale.ROOT))) out.add(la.desc.id());
        } else if (args.length == 2 && args[0].equalsIgnoreCase("mousetest")) {
            for (String s : List.of("small", "medium", "large")) if (s.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 2 && (args[0].equalsIgnoreCase("dlg") || args[0].equalsIgnoreCase("dialogue"))) {
            for (String s : List.of("start", "stop", "list", "reload")) if (s.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 3 && (args[0].equalsIgnoreCase("dlg") || args[0].equalsIgnoreCase("dialogue")) && args[1].equalsIgnoreCase("start")) {
            DialogueManager dm = plugin.dialogueManager();
            if (dm != null) for (DialogueDef d : dm.all()) if (d.id.startsWith(args[2].toLowerCase(Locale.ROOT))) out.add(d.id);
        } else if (args.length == 3 && (args[0].equalsIgnoreCase("dlg") || args[0].equalsIgnoreCase("dialogue")) && args[1].equalsIgnoreCase("stop")) {
            if (sender.hasPermission("kaizerui.admin")) for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
        } else if (args.length == 4 && (args[0].equalsIgnoreCase("dlg") || args[0].equalsIgnoreCase("dialogue")) && args[1].equalsIgnoreCase("start")) {
            DialogueManager dm = plugin.dialogueManager();
            DialogueDef d = dm == null ? null : dm.get(args[2]);
            if (d != null) for (String pid : d.pages.keySet()) if (pid.toLowerCase(Locale.ROOT).startsWith(args[3].toLowerCase(Locale.ROOT))) out.add(pid);
            if (sender.hasPermission("kaizerui.admin")) for (Player p : Bukkit.getOnlinePlayers()) if (p.getName().toLowerCase(Locale.ROOT).startsWith(args[3].toLowerCase(Locale.ROOT))) out.add(p.getName());
        } else if (args.length == 2 && args[0].equalsIgnoreCase("hex")) {
            for (String s : List.of("test", "status", "mode", "material", "preview", "reload")) if (s.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 3 && args[0].equalsIgnoreCase("hex") && args[1].equalsIgnoreCase("mode")) {
            for (String s : List.of("hybrid", "bedrock27", "legacy16")) if (s.startsWith(args[2].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 3 && args[0].equalsIgnoreCase("hex") && args[1].equalsIgnoreCase("material")) {
            for (String s : List.of("true", "false")) if (s.startsWith(args[2].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("trident")) {
            for (String s : List.of("y", "back", "debug", "reset")) if (s.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (command.getName().equalsIgnoreCase("kzbos") || (args.length == 2 && args[0].equalsIgnoreCase("hud"))) {
            String a = args[args.length - 1].toLowerCase(Locale.ROOT);
            if (args.length == (command.getName().equalsIgnoreCase("kzbos") ? 1 : 2))
                for (String s : List.of("toggle", "reload", "status")) if (s.startsWith(a)) out.add(s);
        } else if (args.length == 2 && (args[0].equalsIgnoreCase("minimap") || args[0].equalsIgnoreCase("map"))) {
            for (String s : List.of("on", "off", "status")) if (s.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("open")) {
            String a = args[1].toLowerCase(Locale.ROOT);
            for (MenuDef m : plugin.menus()) {
                if (m.id.startsWith(a) && !out.contains(m.id)) out.add(m.id);
                if (m.key().startsWith(a) && plugin.studios().size() > 1) out.add(m.key());
            }
        } else if ((args.length == 3 && args[0].equalsIgnoreCase("open")) || (args.length == 2 && args[0].equalsIgnoreCase("close"))) {
            if (sender.hasPermission("kaizerui.admin")) for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
        }
        return out;
    }

    /** "ns=signature, ..." for every GUI set */
    private String packSignatures() {
        StringBuilder sb = new StringBuilder();
        for (MenuDef.Studio st : plugin.studios()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(st.namespace).append('=').append(st.packSignature.isEmpty() ? "none (export once)" : st.packSignature);
        }
        return sb.length() == 0 ? "none (export once)" : sb.toString();
    }
}
