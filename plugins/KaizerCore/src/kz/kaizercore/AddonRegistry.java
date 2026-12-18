package kz.kaizercore;

import kz.kaizercore.api.addon.ActionContext;
import kz.kaizercore.api.addon.ActionHandler;
import kz.kaizercore.api.addon.ActionResult;
import kz.kaizercore.api.addon.ItemProvider;
import kz.kaizercore.api.addon.TooltipProvider;
import kz.kaizercore.api.addon.VarProvider;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Thread-safe, exception-isolated registry for KaizerCore Addons, external Bukkit plugins,
 * and Skript hooks: custom actions, live variables, dynamic items, and rich tooltips.
 */
final class AddonRegistry {

    /** Core built-in action prefixes that addons must never override. */
    private static final Set<String> RESERVED_ACTIONS = Set.of(
            "open", "close", "back", "next", "prev", "refresh",
            "cmd", "command", "console", "op", "msg", "message", "sound", "title", "server",
            "cooldown", "limit", "require", "points", "currency", "set", "toggle", "add", "mul",
            "pay", "buy", "sell", "sellhand", "trade", "ah", "sk", "input", "spin", "map",
            "event", "playertime", "playerweather", "delay"
    );

    private static final Set<String> RESERVED_ITEMS = Set.of(
            "minecraft", "slot", "ah", "itemsadder", "ia", "nexo", "oraxen", "craftengine", "ce", "custom", "model"
    );

    private record Entry<T>(String owner, T handler) {}

    private final KaizerCorePlugin plugin;
    private final Map<String, Entry<ActionHandler>> actions = new ConcurrentHashMap<>();
    private final Map<String, Entry<VarProvider>> vars = new ConcurrentHashMap<>();
    private final Map<String, Entry<ItemProvider>> items = new ConcurrentHashMap<>();
    private final Map<String, Entry<TooltipProvider>> tooltips = new ConcurrentHashMap<>();
    private final Map<String, Long> lastErrMs = new ConcurrentHashMap<>();

    AddonRegistry(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    boolean registerAction(String ownerId, String prefix, ActionHandler handler) {
        String p = norm(prefix);
        if (p.isEmpty() || handler == null) return false;
        if (RESERVED_ACTIONS.contains(p)) {
            plugin.getLogger().warning("[Addons] '" + ownerId + "' cannot register reserved action prefix '" + p + "'.");
            return false;
        }
        Entry<ActionHandler> prev = actions.put(p, new Entry<>(norm(ownerId), handler));
        if (prev != null && !prev.owner().equals(norm(ownerId))) {
            plugin.getLogger().warning("[Addons] Action prefix '" + p + "' overwritten by '" + ownerId + "' (was '" + prev.owner() + "').");
        }
        return true;
    }

    boolean registerVarProvider(String ownerId, String prefix, VarProvider provider) {
        String p = norm(prefix);
        if (p.isEmpty() || provider == null) return false;
        if (p.equals("ah_") || p.equals("ah")) {
            plugin.getLogger().warning("[Addons] '" + ownerId + "' cannot register reserved var prefix '" + p + "'.");
            return false;
        }
        Entry<VarProvider> prev = vars.put(p, new Entry<>(norm(ownerId), provider));
        if (prev != null && !prev.owner().equals(norm(ownerId))) {
            plugin.getLogger().warning("[Addons] Var prefix '" + p + "' overwritten by '" + ownerId + "' (was '" + prev.owner() + "').");
        }
        return true;
    }

    boolean registerItemProvider(String ownerId, String prefix, ItemProvider provider) {
        String p = norm(prefix);
        if (p.isEmpty() || provider == null) return false;
        if (RESERVED_ITEMS.contains(p)) {
            plugin.getLogger().warning("[Addons] '" + ownerId + "' cannot register reserved item prefix '" + p + "'.");
            return false;
        }
        Entry<ItemProvider> prev = items.put(p, new Entry<>(norm(ownerId), provider));
        if (prev != null && !prev.owner().equals(norm(ownerId))) {
            plugin.getLogger().warning("[Addons] Item prefix '" + p + "' overwritten by '" + ownerId + "' (was '" + prev.owner() + "').");
        }
        return true;
    }

    boolean registerTooltipProvider(String ownerId, String prefix, TooltipProvider provider) {
        String p = norm(prefix);
        if (p.isEmpty() || provider == null) return false;
        if (p.equals("ah")) {
            plugin.getLogger().warning("[Addons] '" + ownerId + "' cannot register reserved tooltip prefix '" + p + "'.");
            return false;
        }
        Entry<TooltipProvider> prev = tooltips.put(p, new Entry<>(norm(ownerId), provider));
        if (prev != null && !prev.owner().equals(norm(ownerId))) {
            plugin.getLogger().warning("[Addons] Tooltip prefix '" + p + "' overwritten by '" + ownerId + "' (was '" + prev.owner() + "').");
        }
        return true;
    }

    void unregisterOwner(String ownerId) {
        String o = norm(ownerId);
        if (o.isEmpty()) return;
        actions.entrySet().removeIf(e -> o.equals(e.getValue().owner()));
        vars.entrySet().removeIf(e -> o.equals(e.getValue().owner()));
        items.entrySet().removeIf(e -> o.equals(e.getValue().owner()));
        tooltips.entrySet().removeIf(e -> o.equals(e.getValue().owner()));
    }

    void clearAll() {
        actions.clear();
        vars.clear();
        items.clear();
        tooltips.clear();
        lastErrMs.clear();
    }

    boolean hasAction(String prefix) {
        return !actions.isEmpty() && actions.containsKey(norm(prefix));
    }

    boolean hasVarProviders() {
        return !vars.isEmpty();
    }

    boolean hasItemProvider(String prefix) {
        return !items.isEmpty() && items.containsKey(norm(prefix));
    }

    ActionResult invokeAction(Player p, String menuId, String elementId, String prefix, String arg, boolean bedrock) {
        String key = norm(prefix);
        Entry<ActionHandler> entry = actions.get(key);
        if (entry == null) return null;
        try {
            ActionContext ctx = new ActionContext(plugin.api(), p, menuId, elementId, key, arg, bedrock);
            ActionResult res = entry.handler().handle(ctx);
            return res == null ? ActionResult.STAY : res;
        } catch (Throwable t) {
            logThrottled("act:" + entry.owner() + ":" + key, "Addon '" + entry.owner() + "' action '" + key + "' threw an error", t);
            return ActionResult.STAY;
        }
    }

    String resolveVar(Player p, String key) {
        if (vars.isEmpty() || p == null || key == null || key.isEmpty()) return null;
        String low = key.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, Entry<VarProvider>> en : vars.entrySet()) {
            if (low.startsWith(en.getKey())) {
                try {
                    String val = en.getValue().handler().resolve(p, key);
                    if (val != null) return val;
                } catch (Throwable t) {
                    logThrottled("var:" + en.getValue().owner() + ":" + en.getKey(),
                            "Addon '" + en.getValue().owner() + "' var provider '" + en.getKey() + "' threw an error", t);
                }
            }
        }
        return null;
    }

    ItemStack resolveItem(Player p, String prefix, String arg) {
        if (items.isEmpty() || p == null) return null;
        String key = norm(prefix);
        Entry<ItemProvider> entry = items.get(key);
        if (entry == null) return null;
        try {
            return entry.handler().resolve(p, arg == null ? "" : arg);
        } catch (Throwable t) {
            logThrottled("item:" + entry.owner() + ":" + key, "Addon '" + entry.owner() + "' item provider '" + key + "' threw an error", t);
            return null;
        }
    }

    Component resolveTooltip(Player p, String rawTooltip) {
        if (tooltips.isEmpty() || p == null || rawTooltip == null) return null;
        int col = rawTooltip.indexOf(':');
        if (col <= 0) return null;
        String key = norm(rawTooltip.substring(0, col));
        Entry<TooltipProvider> entry = tooltips.get(key);
        if (entry == null) return null;
        try {
            return entry.handler().resolve(p, rawTooltip.substring(col + 1).trim());
        } catch (Throwable t) {
            logThrottled("tip:" + entry.owner() + ":" + key, "Addon '" + entry.owner() + "' tooltip provider '" + key + "' threw an error", t);
            return null;
        }
    }

    List<String> prefixesForOwner(String ownerId) {
        String o = norm(ownerId);
        List<String> out = new ArrayList<>();
        actions.forEach((k, v) -> { if (o.equals(v.owner())) out.add("action:" + k); });
        vars.forEach((k, v) -> { if (o.equals(v.owner())) out.add("var:" + k + "*"); });
        items.forEach((k, v) -> { if (o.equals(v.owner())) out.add("item:" + k); });
        tooltips.forEach((k, v) -> { if (o.equals(v.owner())) out.add("tooltip:" + k); });
        Collections.sort(out);
        return out;
    }

    private void logThrottled(String bucket, String msg, Throwable t) {
        long now = System.currentTimeMillis();
        Long prev = lastErrMs.get(bucket);
        if (prev != null && (now - prev) < 10_000L) return;
        lastErrMs.put(bucket, now);
        plugin.getLogger().log(Level.WARNING, "[Addons] " + msg + ": " + t.getMessage(), t);
    }
}
