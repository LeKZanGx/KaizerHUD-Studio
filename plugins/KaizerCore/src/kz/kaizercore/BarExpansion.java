package kz.kaizercore;

import me.clip.placeholderapi.PlaceholderAPI;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * %kaizerbar_...% placeholders (from KaizerMultiBar, same names): the HUD's bar steps (hp, food, armor, oxy and
 * custom_status entries), their prefixes (hpprefix, foodprefix) and raw values (currenthp, maxhp ...).
 * Settings come from hud/hud.yml: bar-steps, status-prefix, stats, custom_status.
 * Only loaded when PlaceholderAPI is installed.
 */
final class BarExpansion extends PlaceholderExpansion {

    private static final int DEFAULT_MAX_VALUE = 20;
    private static final ThreadLocal<Set<String>> RESOLVING = ThreadLocal.withInitial(HashSet::new);

    private final Map<String, Function<Player, String>> handlers = new HashMap<>();

    BarExpansion() {
        handlers.put("maxhp", p -> {
            AttributeInstance a = p.getAttribute(Attribute.MAX_HEALTH);
            return String.valueOf(a != null ? a.getValue() : DEFAULT_MAX_VALUE);
        });
        handlers.put("currenthp", p -> String.valueOf(p.getHealth()));
        handlers.put("maxfood", p -> String.valueOf(DEFAULT_MAX_VALUE));
        handlers.put("currentfood", p -> String.valueOf(p.getFoodLevel()));
        handlers.put("maxoxy", p -> String.valueOf(p.getMaximumAir()));
        handlers.put("currentoxy", p -> String.valueOf(p.getRemainingAir()));
        handlers.put("maxarmor", p -> String.valueOf(DEFAULT_MAX_VALUE));
        handlers.put("currentarmor", p -> {
            AttributeInstance a = p.getAttribute(Attribute.ARMOR);
            return String.valueOf(a == null ? 0 : a.getValue());
        });
        handlers.put("hpprefix", this::healthPrefix);
        handlers.put("hp", p -> steps(p, "stats.health.max", "stats.health.current"));
        handlers.put("foodprefix", p -> effectPrefix(p, "status-prefix.food", "f"));
        handlers.put("food", p -> steps(p, "stats.food.max", "stats.food.current"));
        handlers.put("oxy", p -> steps(p, "stats.oxygen.max", "stats.oxygen.current"));
        handlers.put("armor", p -> steps(p, "stats.armor.max", "stats.armor.current"));
    }

    /** registers the placeholders; null when PlaceholderAPI said no. (Static, so callers never load this class
     *  unless PlaceholderAPI is there.) */
    static Object add() {
        BarExpansion ex = new BarExpansion();
        return ex.register() ? ex : null;
    }

    static void remove(Object ex) {
        if (ex instanceof BarExpansion b) b.unregister();
    }

    private static YamlConfiguration cfg() {
        Hud h = Hud.current();
        return h == null ? new YamlConfiguration() : h.config();
    }

    /** "0" for a placeholder that is already being worked out on this thread (one that refers to itself) */
    private static String guarded(String params, Supplier<String> s) {
        Set<String> busy = RESOLVING.get();
        if (!busy.add(params)) return "0";
        try {
            return s.get();
        } finally {
            busy.remove(params);
        }
    }

    /** current / max as a step 0..bar-steps */
    private static String steps(Player p, String maxPath, String currentPath) {
        YamlConfiguration c = cfg();
        boolean debug = c.getBoolean("debug", false);
        double max = number(p, c.getString(maxPath, "100"), 100.0);
        double cur = number(p, c.getString(currentPath, "0"), 0.0);
        if (max <= 0) max = 1.0;
        int steps = c.getInt("bar-steps", 16);
        int out = (int) Math.max(0, Math.min(steps, Math.round(cur / max * steps)));
        if (debug) {
            Hud h = Hud.current();
            if (h != null) h.plugin().getLogger().info("[HUD debug] " + p.getName() + " " + currentPath + ": " + cur + " / " + max + " -> " + out + " of " + steps);
        }
        return String.valueOf(out);
    }

    private static double number(Player p, String raw, double def) {
        try {
            return Double.parseDouble(PlaceholderAPI.setPlaceholders(p, raw).trim());
        } catch (Exception e) {
            return def;
        }
    }

    private String healthPrefix(Player p) {
        YamlConfiguration c = cfg();
        if (c.getBoolean("status-prefix.health.special.FREEZING.enabled", false) && p.getFreezeTicks() > 0) {
            return c.getString("status-prefix.health.special.FREEZING.prefix", "fz");
        }
        return effectPrefix(p, "status-prefix.health", "h");
    }

    private static String effectPrefix(Player p, String path, String fallback) {
        YamlConfiguration c = cfg();
        ConfigurationSection sec = c.getConfigurationSection(path);
        if (sec == null) return fallback;
        String def = sec.getString("default", fallback);
        if (!c.getBoolean(path + ".effects.enabled", true)) return def;
        ConfigurationSection effects = sec.getConfigurationSection("effects");
        if (effects == null) return def;
        for (String name : effects.getKeys(false)) {
            ConfigurationSection e = effects.getConfigurationSection(name);
            if (e == null || !e.getBoolean("enabled", false)) continue;
            if (hasEffect(p, name)) return e.getString("prefix", def);
        }
        return def;
    }

    private static boolean hasEffect(Player p, String name) {
        String want = name.toUpperCase(Locale.ROOT);
        return p.getActivePotionEffects().stream().anyMatch(effect -> {
            NamespacedKey key = effect.getType().getKey();
            return key != null && (key.getKey().toUpperCase(Locale.ROOT).equals(want) || key.toString().toUpperCase(Locale.ROOT).equals(want));
        });
    }

    @Override
    public @NotNull String getIdentifier() { return "kaizerbar"; }

    @Override
    public @NotNull String getAuthor() { return "KaizerMC"; }

    @Override
    public @NotNull String getVersion() { return "1.0"; }

    @Override
    public boolean persist() { return true; }

    @Override
    public @Nullable String onPlaceholderRequest(Player p, @NotNull String params) {
        if (p == null) return "";
        Function<Player, String> h = handlers.get(params);
        if (h != null) return guarded(params, () -> h.apply(p));

        ConfigurationSection custom = cfg().getConfigurationSection("custom_status");
        if (custom == null) return null;
        if (params.startsWith("max")) {
            String key = params.substring(3);
            if (custom.contains(key)) return guarded(params, () -> {
                String v = custom.getString(key + ".max", "100");
                return v.contains("%") ? PlaceholderAPI.setPlaceholders(p, v) : v;
            });
        }
        if (params.startsWith("current")) {
            String key = params.substring(7);
            if (custom.contains(key)) return guarded(params, () -> {
                String v = custom.getString(key + ".papi", "0");
                return v.contains("%") ? PlaceholderAPI.setPlaceholders(p, v) : v;
            });
        }
        if (custom.contains(params)) {
            return guarded(params, () -> steps(p, "custom_status." + params + ".max", "custom_status." + params + ".current"));
        }
        return null;
    }
}
