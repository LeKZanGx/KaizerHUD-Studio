package kz.kaizercore;

import kz.kaizercore.api.event.MenuClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Button actions written in GUI Studio, one per line:
 * <pre>
 *   player:&lt;command&gt;     run as the player          console:&lt;command&gt;   run as the console
 *   open:&lt;menu&gt;          open another menu page      back                  return to previous menu
 *   next / prev          go to next / prev page      close                 close the menu
 *   event:&lt;key&gt;          fire MenuClickEvent with key
 *   message:&lt;text&gt;       chat message                sound:&lt;id&gt;[;volume;pitch]
 *   server:&lt;name&gt;        send to a proxy server (BungeeCord / Velocity)
 * </pre>
 */
public final class Actions {
    private Actions() {}

    /** What the menu should do after the actions ran */
    public enum After { STAY, CLOSE, OPENED_OTHER }

    public static After run(KaizerCorePlugin plugin, Player p, MenuDef menu, MenuDef.Element el) {
        return run(plugin, p, menu, el, plugin.isBedrock(p));
    }

    /** Runs the actions on the player's thread. Returns what happened to the menu. */
    public static After run(KaizerCorePlugin plugin, Player p, MenuDef menu, MenuDef.Element el, boolean bedrock) {
        String eventKey = "";
        for (String raw : el.actions) {
            String a = raw.trim();
            if (a.length() >= 6 && a.regionMatches(true, 0, "event:", 0, 6)) {
                eventKey = a.substring(6).trim();
                break;
            }
        }
        MenuClickEvent clickEvent = new MenuClickEvent(p, menu.id, el.id, el.name, eventKey, el.actions, bedrock);
        Bukkit.getPluginManager().callEvent(clickEvent);
        if (clickEvent.isCancelled()) return After.STAY;

        if (el.isToggle()) {
            boolean wasOn = plugin.getToggle(p, el);
            boolean nowOn = !wasOn;
            if (!el.toggleVar.isEmpty()) plugin.setToggle(p, el.toggleVar, nowOn);
            List<String> combined = new ArrayList<>(el.actions);
            combined.addAll(nowOn ? el.onActions : el.offActions);
            return runList(plugin, p, menu, combined, bedrock, el.closeOnClick, menu.id + "." + el.id);
        }
        return runList(plugin, p, menu, withChoice(plugin, p, el, null), bedrock, el.closeOnClick, menu.id + "." + el.id);
    }

    /** An inline switch / checkbox: its actions plus the ones for the state it is in now (On / Off). */
    private static List<String> withChoice(KaizerCorePlugin plugin, Player p, MenuDef.Element el, String value) {
        if (el.type != MenuDef.Type.CONTROL || (el.onActions.isEmpty() && el.offActions.isEmpty())) return el.actions;
        if (!"switch".equals(el.controlKind) && !"checkbox".equals(el.controlKind)) return el.actions;
        String v = value != null ? value : plugin.getSessionVar(p.getUniqueId(), el.varName, el.defaultValue);
        List<String> all = new ArrayList<>(el.actions);
        all.addAll(ConditionEval.matchBoolOrPositive(v) ? el.onActions : el.offActions);
        return all;
    }

    /** Runs a kept choice's actions again (join, respawn): only what changes the player, no chat, sounds or pages. */
    static void reapply(KaizerCorePlugin plugin, Player p, MenuDef menu, MenuDef.Element el, String value) {
        List<String> quiet = new ArrayList<>();
        for (String raw : withChoice(plugin, p, el, value)) {
            String a = raw.trim().toLowerCase(java.util.Locale.ROOT);
            if (a.equals("close") || a.equals("back") || a.equals("next") || a.equals("prev")) continue;
            if (a.startsWith("open:") || a.startsWith("message:") || a.startsWith("msg:") || a.startsWith("sound:")
                    || a.startsWith("buy:") || a.startsWith("sell:") || a.startsWith("trade:") || a.startsWith("pay:")) continue;
            quiet.add(raw);
        }
        if (!quiet.isEmpty()) runList(plugin, p, menu, quiet, plugin.isBedrock(p), false, menu.id + "." + el.id);
    }

    static After runList(KaizerCorePlugin plugin, Player p, MenuDef menu, List<String> actionList, boolean bedrock) {
        return runList(plugin, p, menu, actionList, bedrock, false, menu == null ? "menu" : menu.id);
    }

    private static After runList(KaizerCorePlugin plugin, Player p, MenuDef menu, List<String> actionList, boolean bedrock, boolean closeDefault, String gateKey) {
        String elId = (gateKey != null && gateKey.indexOf('.') >= 0) ? gateKey.substring(gateKey.indexOf('.') + 1) : "";
        After after = closeDefault ? After.CLOSE : After.STAY;
        // cooldown / limit lines passed: counted once every action went through
        List<UseLimits.Gate> passedGates = new ArrayList<>(1);
        boolean willClose = closeDefault || has(actionList, "close");
        List<String> deferredPlayerCmds = new ArrayList<>();
        List<String> deferredConsoleCmds = new ArrayList<>();
        for (String raw : actionList) {
            String a = raw.trim();
            int c = a.indexOf(':');
            String kind = (c < 0 ? a : a.substring(0, c)).trim().toLowerCase();
            String arg = c < 0 ? "" : a.substring(c + 1).trim();
            switch (kind) {
                case "close" -> after = After.CLOSE;
                case "event" -> { /* handled by MenuClickEvent above */ }
                case "back" -> {
                    String prevId = plugin.popHistory(p.getUniqueId());
                    MenuDef prev = prevId != null ? plugin.menuFor(p, prevId, menu.set()) : null;
                    if (prev != null) {
                        after = After.OPENED_OTHER;
                        if (bedrock) Sched.entityLater(plugin, p, 1, () -> plugin.open(p, prev, false));
                        else plugin.open(p, prev, false);
                    } else {
                        after = After.CLOSE;
                    }
                }
                case "next" -> {
                    MenuDef next = !menu.nextPage.isEmpty() ? plugin.menuFor(p, menu.nextPage, menu.set()) : null;
                    if (next != null) {
                        after = After.OPENED_OTHER;
                        if (bedrock) Sched.entityLater(plugin, p, 1, () -> plugin.open(p, next, false));
                        else plugin.open(p, next, false);
                    }
                }
                case "prev" -> {
                    MenuDef prev = !menu.prevPage.isEmpty() ? plugin.menuFor(p, menu.prevPage, menu.set()) : null;
                    if (prev != null) {
                        after = After.OPENED_OTHER;
                        if (bedrock) Sched.entityLater(plugin, p, 1, () -> plugin.open(p, prev, false));
                        else plugin.open(p, prev, false);
                    }
                }
                case "cooldown", "limit" -> {
                    UseLimits.Gate g = UseLimits.parse(kind, arg, gateKey);
                    if (g == null) {
                        plugin.getLogger().warning("Bad " + kind + " action in menu " + (menu == null ? "?" : menu.id) + ": " + a);
                        break;
                    }
                    String deny = UseLimits.check(plugin, p, g);
                    if (deny != null) {
                        if (!deny.isEmpty()) p.sendMessage(Texts.component(plugin.resolveText(p, deny)));
                        playSound(p, "minecraft:entity.villager.no;0.9;1.0");
                        return After.STAY;
                    }
                    passedGates.add(g);
                }
                case "require" -> {
                    int bar = arg.indexOf('|');
                    String expr = (bar >= 0 ? arg.substring(0, bar) : arg).trim();
                    String deny = bar >= 0 ? arg.substring(bar + 1).trim() : "&cYou do not meet the requirements.";
                    if (!ConditionEval.evalExpr(plugin, p, expr)) {
                        if (!deny.isEmpty()) p.sendMessage(Texts.component(plugin.resolveText(p, deny)));
                        playSound(p, "minecraft:entity.villager.no;0.9;1.0");
                        return After.STAY;
                    }
                }
                case "points" -> {
                    int pc = arg.indexOf(':');
                    String mode = pc < 0 ? "take" : arg.substring(0, pc).trim().toLowerCase(java.util.Locale.ROOT);
                    int amt = (int) Math.max(0, Math.round(parseAmt(plugin.resolveText(p, pc < 0 ? arg : arg.substring(pc + 1)), 0)));
                    boolean ok = "give".equals(mode) ? CurrencyHook.givePoints(p, amt) : CurrencyHook.takePoints(p, amt);
                    if (!ok) {
                        econFail(p, CurrencyHook.hasPlayerPoints() ? "&cNot enough Points!" : "&cPlayerPoints plugin is not installed.");
                        return After.STAY;
                    }
                }
                case "currency" -> {
                    String[] cp = arg.split(":", 3);
                    if (cp.length < 3) {
                        econFail(p, "&cInvalid currency action (expected currency:<id>:take|give:<amount>).");
                        return After.STAY;
                    }
                    String cid = plugin.resolveText(p, cp[0]).trim();
                    String mode = cp[1].trim().toLowerCase(java.util.Locale.ROOT);
                    double amt = Math.max(0, parseAmt(plugin.resolveText(p, cp[2]), 0));
                    boolean ok = "give".equals(mode) ? CurrencyHook.giveCurrency(p, cid, amt) : CurrencyHook.takeCurrency(p, cid, amt);
                    if (!ok) {
                        econFail(p, CurrencyHook.hasCoinsEngine() ? ("&cNot enough " + cid + "!") : "&cCoinsEngine plugin is not installed.");
                        return After.STAY;
                    }
                }
                case "set" -> {
                    int eq = arg.indexOf('=');
                    if (eq > 0) {
                        String k = arg.substring(0, eq).trim();
                        String v = plugin.resolveText(p, arg.substring(eq + 1).trim());
                        plugin.setSessionVar(p.getUniqueId(), k, clampToInput(menu, k, v));
                    }
                }
                case "toggle" -> {
                    if (!arg.isEmpty()) {
                        int tc = arg.indexOf(':');
                        String tv = (tc < 0 ? arg : arg.substring(0, tc)).trim();
                        if (!tv.isEmpty()) {
                            String mode = tc < 0 ? "" : arg.substring(tc + 1).trim().toLowerCase(java.util.Locale.ROOT);
                            if ("on".equals(mode) || "true".equals(mode)) plugin.setToggle(p, tv, true);
                            else if ("off".equals(mode) || "false".equals(mode)) plugin.setToggle(p, tv, false);
                            else plugin.flipToggle(p, tv, true);
                        }
                    }
                }
                case "add" -> mutateNumericVar(plugin, p, menu, arg, true);
                case "mul" -> mutateNumericVar(plugin, p, menu, arg, false);
                case "pay" -> {
                    if (!execPay(plugin, p, arg)) return After.STAY;
                }
                case "buy" -> {
                    if (!execBuy(plugin, p, arg)) return After.STAY;
                }
                case "sell" -> {
                    if (!execSell(plugin, p, arg)) return After.STAY;
                }
                case "sellhand" -> {
                    if (!execSellHand(plugin, p, arg)) return After.STAY;
                }
                case "trade" -> {
                    if (!execTrade(plugin, p, arg)) return After.STAY;
                }
                case "ah" -> {
                    String resolved = plugin.resolveText(p, arg).trim();
                    if ("sellprompt".equalsIgnoreCase(resolved)) {
                        after = After.OPENED_OTHER;
                        Sched.entityLater(plugin, p, 1, () -> plugin.openAuctionSellPrompt(p, menu));
                    } else if ("action".equalsIgnoreCase(resolved)
                            && plugin.auctions() != null
                            && plugin.auctions().shouldConfirmBuy(p)) {
                        MenuDef confirm = plugin.menuFor(p, "market_confirm", menu.set());
                        if (confirm != null) {
                            after = After.OPENED_OTHER;
                            if (bedrock) Sched.entityLater(plugin, p, 1, () -> plugin.open(p, confirm, false));
                            else plugin.open(p, confirm, false);
                        } else {
                            plugin.auctions().handleAction(p, resolved, () -> plugin.refreshOpenForPlayer(p));
                        }
                    } else if ("confirm_buy".equalsIgnoreCase(resolved) && plugin.auctions() != null) {
                        plugin.auctions().handleAction(p, "action", () -> plugin.refreshOpenForPlayer(p));
                        MenuDef back = plugin.menuFor(p, "market", menu.set());
                        if (back != null) {
                            after = After.OPENED_OTHER;
                            if (bedrock) Sched.entityLater(plugin, p, 1, () -> plugin.open(p, back, false));
                            else plugin.open(p, back, false);
                        }
                    } else if (plugin.auctions() != null) {
                        plugin.auctions().handleAction(p, resolved, () -> plugin.refreshOpenForPlayer(p));
                    }
                }
                case "sk" -> {
                    String resolved = plugin.resolveText(p, arg).trim();
                    int sc = resolved.indexOf(':');
                    String actName = (sc < 0 ? resolved : resolved.substring(0, sc)).trim();
                    String actArg = (sc < 0 ? "" : resolved.substring(sc + 1)).trim();
                    if (!actName.isEmpty()) {
                        plugin.getServer().getPluginManager().callEvent(
                                new kz.kaizercore.api.event.MenuActionEvent(
                                        p, menu != null ? menu.id : "", elId, actName, actArg, bedrock));
                    }
                }
                case "input" -> {
                    MenuDef.Element targetEl = findInputElement(menu, arg);
                    if (targetEl != null) {
                        after = After.OPENED_OTHER;
                        Sched.entityLater(plugin, p, 1, () -> plugin.openInputPrompt(p, menu, targetEl));
                    }
                }
                case "spin" -> {
                    if (bedrock) {
                        MenuDef.Element rEl = findElementByType(menu, MenuDef.Type.ROULETTE, arg);
                        if (rEl != null && plugin.bedrock() != null) {
                            after = After.OPENED_OTHER;
                            Sched.entityLater(plugin, p, 1, () -> plugin.bedrock().openSpinForm(p, menu, rEl));
                        }
                    } else {
                        JavaSession s = plugin.java() != null ? plugin.java().session(p) : null;
                        if (s != null) s.spinRoulette(arg);
                    }
                }
                case "map" -> {
                    // map:up / down / left / right / in / out / home — the page's big maps
                    if (bedrock) {
                        plugin.hudMap().bedrockMapAction(p, menu, arg);
                        plugin.hudMap().keepViews(p);
                        after = After.OPENED_OTHER;
                        Sched.entityLater(plugin, p, 1, () -> plugin.open(p, menu, false));
                    } else {
                        JavaSession s = plugin.java() != null ? plugin.java().session(p) : null;
                        if (s != null) s.mapAction(arg);
                    }
                }
                case "scroll" -> {
                    if (!bedrock && !arg.isEmpty()) {
                        JavaSession s = plugin.java() != null ? plugin.java().session(p) : null;
                        if (s != null) s.scrollByAction(arg);
                    }
                }
                case "open" -> {
                    int q = arg.indexOf('?');
                    String menuId = plugin.resolveText(p, (q < 0 ? arg : arg.substring(0, q))).trim();
                    if (q >= 0) applyQueryParams(plugin, p, arg.substring(q + 1));
                    MenuDef next = plugin.menuFor(p, menuId, menu.set());
                    if (next != null) {
                        plugin.pushHistory(p.getUniqueId(), menu.key());
                        after = After.OPENED_OTHER;
                        if (bedrock) Sched.entityLater(plugin, p, 1, () -> plugin.open(p, next, false));
                        else plugin.open(p, next, false);
                    } else {
                        plugin.getLogger().warning("Menu " + menu.id + ": opens unknown menu '" + menuId + "'");
                    }
                }
                case "player", "cmd", "command" -> {
                    String cmd = stripSlash(plugin.resolveText(p, arg));
                    if (!cmd.isEmpty()) {
                        if (!bedrock && willClose) deferredPlayerCmds.add(cmd);
                        else runPlayerCommand(plugin, p, menu, cmd);
                    }
                }
                case "console" -> {
                    String cmd = stripSlash(plugin.resolveText(p, arg));
                    if (!cmd.isEmpty()) {
                        if (!bedrock && willClose) deferredConsoleCmds.add(cmd);
                        else Sched.global(plugin, () -> runConsoleCommand(plugin, p, menu, cmd));
                    }
                }
                case "message", "msg" -> p.sendMessage(Texts.component(plugin.resolveText(p, arg)));
                case "sound" -> playSound(p, arg);
                case "playertime" -> setPlayerTime(p, plugin.resolveText(p, arg));
                case "playerweather" -> setPlayerWeather(p, plugin.resolveText(p, arg));
                case "server" -> sendToServer(plugin, p, arg);
                default -> {
                    if (plugin.addons() != null && plugin.addons().hasAction(kind)) {
                        String resolvedArg = plugin.resolveText(p, arg);
                        kz.kaizercore.api.addon.ActionResult res = plugin.addons().invokeAction(
                                p, menu != null ? menu.id : "", elId, kind, resolvedArg, bedrock);
                        if (res == kz.kaizercore.api.addon.ActionResult.CLOSE) after = After.CLOSE;
                        else if (res == kz.kaizercore.api.addon.ActionResult.SWITCHED) after = After.OPENED_OTHER;
                    } else if (!a.isEmpty()) {
                        // A line without a known prefix is treated as a player command
                        String cmd = stripSlash(plugin.resolveText(p, a));
                        if (!cmd.isEmpty()) {
                            if (!bedrock && willClose) deferredPlayerCmds.add(cmd);
                            else runPlayerCommand(plugin, p, menu, cmd);
                        }
                    }
                }
            }
        }
        if (!passedGates.isEmpty()) UseLimits.record(plugin, p, passedGates);
        if (!deferredPlayerCmds.isEmpty() || !deferredConsoleCmds.isEmpty()) {
            Sched.entityLater(plugin, p, 2, () -> {
                if (!p.isOnline()) return;
                for (String cmd : deferredPlayerCmds) runPlayerCommand(plugin, p, menu, cmd);
                for (String cmd : deferredConsoleCmds) Sched.global(plugin, () -> runConsoleCommand(plugin, p, menu, cmd));
            });
        }
        return after;
    }

    private static void runPlayerCommand(KaizerCorePlugin plugin, Player p, MenuDef menu, String cmd) {
        boolean ok = p.performCommand(cmd);
        if (!ok) {
            plugin.getLogger().warning("Menu '" + menu.id + "': unknown/failed player command '/" + cmd + "'");
            if (p.hasPermission("kaizerui.admin")) {
                p.sendMessage(Texts.component("&e[KaizerCore] &cCommand not found: &f/" + cmd));
            }
        }
    }

    private static void runConsoleCommand(KaizerCorePlugin plugin, Player p, MenuDef menu, String cmd) {
        boolean ok = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        if (!ok) {
            plugin.getLogger().warning("Menu '" + menu.id + "': unknown/failed console command '/" + cmd + "'");
            if (p != null && p.isOnline() && p.hasPermission("kaizerui.admin")) {
                Sched.entity(plugin, p, () -> p.sendMessage(Texts.component("&e[KaizerCore] &cConsole command not found: &f/" + cmd)));
            }
        }
    }

    private static void applyQueryParams(KaizerCorePlugin plugin, Player p, String query) {
        if (query == null || query.isBlank()) return;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = decodeUrl(pair.substring(0, eq).trim());
            String v = decodeUrl(pair.substring(eq + 1).trim());
            if (!k.isEmpty()) plugin.setSessionVar(p.getUniqueId(), k, plugin.resolveText(p, v));
        }
    }

    private static String decodeUrl(String s) {
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return s;
        }
    }

    /**
     * A number for a variable that belongs to an Input box of the page stays inside that box's Min / Max
     * (a -1 button on a quantity of 1 kept going to 0, -1 ... and buy / sell got a quantity under 1).
     */
    private static String clampToInput(MenuDef menu, String var, String value) {
        MenuDef.Element in = findInputElement(menu, var);
        if (in == null || "text".equals(in.inputType)) return value;
        try {
            double v = Double.parseDouble(value.trim().replace(",", ""));
            return KaizerCorePlugin.formatNumber(Math.max(in.inputMin, Math.min(in.inputMax, v)));
        } catch (NumberFormatException e) {
            return value;
        }
    }

    private static void mutateNumericVar(KaizerCorePlugin plugin, Player p, MenuDef menu, String arg, boolean addMode) {
        int eq = arg.indexOf('=');
        if (eq <= 0) return;
        String k = arg.substring(0, eq).trim();
        String rhs = plugin.resolveText(p, arg.substring(eq + 1).trim());
        String curS = plugin.getSessionVar(p.getUniqueId(), k, addMode ? "0" : "1");
        try {
            double cur = Double.parseDouble(curS.replace(",", ""));
            double val = Double.parseDouble(rhs.replace(",", ""));
            double next = addMode ? (cur + val) : (cur * val);
            plugin.setSessionVar(p.getUniqueId(), k, clampToInput(menu, k, KaizerCorePlugin.formatNumber(next)));
        } catch (NumberFormatException ignored) {}
    }

    private static MenuDef.Element findInputElement(MenuDef menu, String target) {
        if (menu == null || target == null) return null;
        String t = target.trim();
        for (MenuDef.Element e : menu.elements) {
            if (e.type == MenuDef.Type.INPUT && (e.id.equalsIgnoreCase(t) || e.varName.equalsIgnoreCase(t))) return e;
        }
        return null;
    }

    private static MenuDef.Element findElementByType(MenuDef menu, MenuDef.Type type, String id) {
        if (menu == null) return null;
        String t = id == null ? "" : id.trim();
        for (MenuDef.Element e : menu.elements) {
            if (e.type == type && (t.isEmpty() || e.id.equalsIgnoreCase(t))) return e;
        }
        return null;
    }

    private static String elRefName(MenuDef.Element e) { return e == null ? "" : e.id; }

    private static boolean econFail(Player p, String msg) {
        if (p != null && p.isOnline()) {
            p.sendMessage(Texts.component("&e[KaizerCore] " + msg));
            playSound(p, "minecraft:entity.villager.no;0.9;1.0");
        }
        return false;
    }

    private static double parseAmt(String s, double def) {
        if (s == null || s.isBlank()) return def;
        try { return Double.parseDouble(s.trim().replace(",", "")); }
        catch (NumberFormatException e) { return def; }
    }

    private static String prettyItemName(KaizerCorePlugin plugin, Player p, org.bukkit.inventory.ItemStack stack, String itemId) {
        if (stack != null && stack.hasItemMeta() && stack.getItemMeta().hasDisplayName()) {
            return stack.getItemMeta().getDisplayName();
        }
        String custom = plugin.getSessionVar(p.getUniqueId(), "item_name", "");
        if (custom != null && !custom.isBlank()) return custom;
        String clean = itemId.contains(":") ? itemId.substring(itemId.lastIndexOf(':') + 1) : itemId;
        return clean.replace('_', ' ');
    }

    /** Right-splits "<item_id>:<qty>:<total_price>" because item_id itself may contain colons. */
    private static String[] splitItemQtyPrice(KaizerCorePlugin plugin, Player p, String raw) {
        String resolved = plugin.resolveText(p, raw == null ? "" : raw).trim();
        int last = resolved.lastIndexOf(':');
        if (last <= 0) return null;
        int mid = resolved.lastIndexOf(':', last - 1);
        if (mid <= 0) return null;
        return new String[]{
            resolved.substring(0, mid).trim(),
            resolved.substring(mid + 1, last).trim(),
            resolved.substring(last + 1).trim()
        };
    }

    private static boolean execPay(KaizerCorePlugin plugin, Player p, String arg) {
        if (!VaultHook.available()) return econFail(p, "&cVault + an economy plugin is required.");
        double amt = Math.max(0, parseAmt(plugin.resolveText(p, arg), 0));
        if (amt <= 0) return true;
        if (VaultHook.balance(p) < amt) return econFail(p, "&cNot enough money! Need &e" + VaultHook.format(amt) + "&c.");
        if (!VaultHook.withdraw(p, amt)) return econFail(p, "&cCould not withdraw &e" + VaultHook.format(amt) + "&c.");
        return true;
    }

    private static boolean execBuy(KaizerCorePlugin plugin, Player p, String arg) {
        if (!VaultHook.available()) return econFail(p, "&cVault + an economy plugin is required.");
        String[] parts = splitItemQtyPrice(plugin, p, arg);
        if (parts == null) return econFail(p, "&cInvalid buy syntax (expected buy:<item>:<qty>:<price>).");
        // never round a bad amount into a free item / free money: -1 used to become 1 item for $0
        int qty = (int) Math.round(parseAmt(parts[1], 1));
        double price = parseAmt(parts[2], -1);   // "{price}" that was never filled in is refused, not free
        if (qty < 1) return econFail(p, "&cChoose an amount of at least 1.");
        if (price < 0) return econFail(p, "&cInvalid price.");
        org.bukkit.inventory.ItemStack stack = Items.resolve(plugin, p, parts[0], false);
        if (stack == null) return econFail(p, "&cUnknown item: &f" + parts[0]);
        if (price > 0) {
            if (VaultHook.balance(p) < price) return econFail(p, "&cNot enough money! Need &e" + VaultHook.format(price) + "&c.");
            if (!VaultHook.withdraw(p, price)) return econFail(p, "&cCould not withdraw &e" + VaultHook.format(price) + "&c.");
        }
        Items.give(p, stack, qty);
        String name = prettyItemName(plugin, p, stack, parts[0]);
        p.sendMessage(Texts.component("&aBought &f" + qty + "x " + name + " &afor &e" + VaultHook.format(price) + "&a!"));
        return true;
    }

    private static boolean execSell(KaizerCorePlugin plugin, Player p, String arg) {
        if (!VaultHook.available()) return econFail(p, "&cVault + an economy plugin is required.");
        String[] parts = splitItemQtyPrice(plugin, p, arg);
        if (parts == null) return econFail(p, "&cInvalid sell syntax (expected sell:<item>:<qty>:<price>).");
        // never round a bad amount into a free item / free money: -1 used to become 1 item for $0
        int qty = (int) Math.round(parseAmt(parts[1], 1));
        double price = parseAmt(parts[2], -1);   // "{price}" that was never filled in is refused, not free
        if (qty < 1) return econFail(p, "&cChoose an amount of at least 1.");
        if (price < 0) return econFail(p, "&cInvalid price.");
        org.bukkit.inventory.ItemStack stack = Items.resolve(plugin, p, parts[0], false);
        if (stack == null) return econFail(p, "&cUnknown item: &f" + parts[0]);
        int have = Items.count(p, stack);
        if (have < qty) return econFail(p, "&cNeed &e" + qty + "x &c(you have &f" + have + "&c).");
        if (!Items.remove(p, stack, qty)) return econFail(p, "&cCould not remove items from inventory.");
        if (price > 0 && !VaultHook.deposit(p, price)) {
            Items.give(p, stack, qty);
            return econFail(p, "&cCould not deposit &e" + VaultHook.format(price) + "&c.");
        }
        String name = prettyItemName(plugin, p, stack, parts[0]);
        p.sendMessage(Texts.component("&aSold &f" + qty + "x " + name + " &afor &e+" + VaultHook.format(price) + "&a!"));
        return true;
    }

    private static boolean execSellHand(KaizerCorePlugin plugin, Player p, String arg) {
        if (!VaultHook.available()) return econFail(p, "&cVault + an economy plugin is required.");
        org.bukkit.inventory.ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType().isAir() || hand.getAmount() <= 0) {
            return econFail(p, "&cHold an item in your hand to sell!");
        }
        double unitPrice = Math.max(0, parseAmt(plugin.resolveText(p, arg), 25));
        int amt = hand.getAmount();
        double total = amt * unitPrice;
        String name = hand.hasItemMeta() && hand.getItemMeta().hasDisplayName()
                ? hand.getItemMeta().getDisplayName()
                : hand.getType().name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
        org.bukkit.inventory.ItemStack backup = hand.clone();
        p.getInventory().setItemInMainHand(null);
        if (total > 0 && !VaultHook.deposit(p, total)) {
            p.getInventory().setItemInMainHand(backup);
            return econFail(p, "&cCould not deposit &e" + VaultHook.format(total) + "&c.");
        }
        p.sendMessage(Texts.component("&aSold &f" + amt + "x " + name + " &afor &e+" + VaultHook.format(total) + "&a!"));
        return true;
    }

    private static boolean execTrade(KaizerCorePlugin plugin, Player p, String arg) {
        int c = arg == null ? -1 : arg.indexOf(':');
        if (c <= 0) return econFail(p, "&cInvalid trade syntax (expected trade:<mode>:<item>:<qty>:<price>).");
        String mode = plugin.resolveText(p, arg.substring(0, c)).trim().toUpperCase(java.util.Locale.ROOT);
        String rest = arg.substring(c + 1);
        if (mode.contains("HAND")) {
            String[] parts = splitItemQtyPrice(plugin, p, rest);
            double unit = 25;
            if (parts != null) {
                int q = Math.max(1, (int) Math.round(parseAmt(parts[1], 1)));
                double pr = Math.max(0, parseAmt(parts[2], 25));
                unit = pr > 0 ? pr / q : 25;
            }
            return execSellHand(plugin, p, Double.toString(unit));
        }
        if (mode.startsWith("SELL")) return execSell(plugin, p, rest);
        return execBuy(plugin, p, rest);
    }

    /** playertime:day / noon / sunset / night / midnight / reset / <ticks> — the time only this player sees */
    private static void setPlayerTime(Player p, String arg) {
        String a = arg == null ? "" : arg.trim().toLowerCase(java.util.Locale.ROOT);
        long ticks = switch (a) {
            case "day", "morning" -> 1000L;
            case "noon" -> 6000L;
            case "sunset", "evening" -> 12500L;
            case "night" -> 14000L;
            case "midnight" -> 18000L;
            default -> (long) parseAmt(a, -1);
        };
        if (ticks < 0) p.resetPlayerTime();
        else p.setPlayerTime(ticks, false);
    }

    /** playerweather:clear / rain / reset — the weather only this player sees */
    private static void setPlayerWeather(Player p, String arg) {
        String a = arg == null ? "" : arg.trim().toLowerCase(java.util.Locale.ROOT);
        switch (a) {
            case "clear", "sun", "sunny" -> p.setPlayerWeather(org.bukkit.WeatherType.CLEAR);
            case "rain", "storm", "downfall" -> p.setPlayerWeather(org.bukkit.WeatherType.DOWNFALL);
            default -> p.resetPlayerWeather();
        }
    }

    static String stripSlash(String s) {
        s = s.trim();
        return s.startsWith("/") ? s.substring(1) : s;
    }

    /** "id", "id;volume", "id;volume;pitch" */
    public static void playSound(Player p, String spec) {
        playSoundPitch(p, spec, 1f);
    }

    public static void playSoundPitch(Player p, String spec, float pitchMul) {
        if (spec == null || spec.isBlank()) return;
        String[] parts = spec.split(";");
        float vol = 1f, pitch = 1f;
        try { if (parts.length > 1) vol = Float.parseFloat(parts[1].trim()); } catch (NumberFormatException ignored) {}
        try { if (parts.length > 2) pitch = Float.parseFloat(parts[2].trim()); } catch (NumberFormatException ignored) {}
        float finalPitch = Math.max(0.5f, Math.min(2.0f, pitch * pitchMul));
        p.playSound(p.getLocation(), parts[0].trim(), vol, finalPitch);
    }

    static void sendToServer(KaizerCorePlugin plugin, Player p, String server) {
        if (server.isEmpty()) return;
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeUTF("Connect");
            out.writeUTF(server);
            p.sendPluginMessage(plugin, "BungeeCord", bytes.toByteArray());
        } catch (IOException e) {
            plugin.getLogger().warning("Could not send " + p.getName() + " to " + server + ": " + e.getMessage());
        }
    }

    public static boolean has(List<String> actions, String kind) {
        for (String a : actions) if (a.trim().toLowerCase().startsWith(kind)) return true;
        return false;
    }
}
