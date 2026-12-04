package kz.kaizerui;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** /kui open|close|list|reload|fov|speed|minimap|link|unlink|live */
final class KuiCommand implements TabExecutor {
    private final KaizerUIPlugin plugin;

    KuiCommand(KaizerUIPlugin plugin) { this.plugin = plugin; }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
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
                StringBuilder sb = new StringBuilder("&7Menus: ");
                for (MenuDef m : plugin.menus()) sb.append("&f").append(m.id).append(m.command.isEmpty() ? "" : " &8(/" + m.command + ")").append("&7, ");
                sender.sendMessage(Texts.component(sb.length() > 9 ? sb.substring(0, sb.length() - 4) : "&7No menus loaded."));
            }
            case "reload" -> {
                if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                for (Player p : Bukkit.getOnlinePlayers()) if (plugin.java().isOpen(p)) plugin.close(p);
                int n = plugin.reloadAll();
                if (plugin.liveSync() != null) plugin.liveSync().start();
                if (plugin.minimap() != null) plugin.minimap().reload();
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
            case "minimap" -> {
                if (!(sender instanceof Player p)) { sender.sendMessage(plugin.msg("players-only")); return true; }
                Minimap mm = plugin.minimap();
                if (mm == null || mm.settings() == null || !mm.settings().enabled()) {
                    sender.sendMessage(Texts.component("&cThe minimap is off on this server."
                            + (admin ? " &7Set &fminimap.enabled: true&7 in config.yml, then &f/" + label + " reload&7." : "")));
                    return true;
                }
                if (args.length >= 2 && args[1].equalsIgnoreCase("status")) {
                    for (String line : mm.status(p)) sender.sendMessage(Texts.component(line));
                    return true;
                }
                if (!sender.hasPermission("kaizerui.minimap")) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                boolean on = args.length >= 2 ? !args[1].equalsIgnoreCase("off") : !mm.isOn(p);
                mm.setOn(p, on);
                sender.sendMessage(Texts.component(on
                        ? "&aMinimap on. &7It shows in your off hand while that hand is empty."
                        : "&7Minimap off. &f/" + label + " minimap&7 turns it back on."));
            }
            case "maptest" -> {
                if (!admin) { sender.sendMessage(plugin.msg("no-permission")); return true; }
                if (!(sender instanceof Player p)) { sender.sendMessage(plugin.msg("players-only")); return true; }
                Minimap mm = plugin.minimap();
                if (mm == null || !mm.running()) { sender.sendMessage(Texts.component("&cTurn the minimap on first (minimap.enabled: true, /" + label + " reload).")); return true; }
                String mode = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "both";
                if (!List.of("on", "grid", "both", "off").contains(mode)) { sender.sendMessage(Texts.component("&7/" + label + " maptest <on|off> [blocks per cell 1-4]")); return true; }
                int step = args.length >= 3 ? (int) parse(args[2], 2) : 2;
                sender.sendMessage(Texts.component(mm.test.set(p, mode, step)));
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
                        + " &8· &7pack signature: &f" + (plugin.studio() == null || plugin.studio().packSignature.isEmpty() ? "none (export once)" : plugin.studio().packSignature)));
            }
            default -> usage(sender, label);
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
                + "&b/" + label + " minimap [on|off|status] &7— the map in your off hand\n"
                + "&b/" + label + " list &7| &b/" + label + " reload\n"
                + "&b/" + label + " link &7| &b/" + label + " unlink &7| &b/" + label + " live &7— KaizerHUD Studio Live Sync"));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            for (String s : List.of("open", "close", "fov", "speed", "minimap", "maptest", "list", "reload", "link", "unlink", "live")) if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("maptest")) {
            for (String s : List.of("on", "off")) if (s.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("minimap")) {
            for (String s : List.of("on", "off", "status")) if (s.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(s);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("open")) {
            for (MenuDef m : plugin.menus()) if (m.id.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(m.id);
        } else if ((args.length == 3 && args[0].equalsIgnoreCase("open")) || (args.length == 2 && args[0].equalsIgnoreCase("close"))) {
            if (sender.hasPermission("kaizerui.admin")) for (Player p : Bukkit.getOnlinePlayers()) out.add(p.getName());
        }
        return out;
    }
}
