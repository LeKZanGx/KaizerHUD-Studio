package kz.kaizercore;

import me.clip.placeholderapi.PlaceholderAPI;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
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

    private record StatCfg(String maxExpr, String curExpr, String label) {}
    private record EffectRule(String upperKey, String prefix) {}
    private record PrefixCfg(String def, boolean effectsEnabled, List<EffectRule> rules) {}
    private record CustomCfg(String maxExpr, String curExpr, String papiExpr, String label) {}
    private record Compiled(
            YamlConfiguration src,
            boolean debug,
            int barSteps,
            StatCfg health,
            StatCfg food,
            StatCfg oxy,
            StatCfg armor,
            boolean freezeEnabled,
            String freezePrefix,
            PrefixCfg healthPrefix,
            PrefixCfg foodPrefix,
            Map<String, CustomCfg> custom
    ) {}

    private volatile Compiled compiled;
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
        handlers.put("hp", p -> { Compiled c = state(); return steps(p, c, c.health); });
        handlers.put("foodprefix", p -> { Compiled c = state(); return effectPrefix(p, c.foodPrefix); });
        handlers.put("food", p -> { Compiled c = state(); return steps(p, c, c.food); });
        handlers.put("oxy", p -> { Compiled c = state(); return steps(p, c, c.oxy); });
        handlers.put("armor", p -> { Compiled c = state(); return steps(p, c, c.armor); });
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

    private Compiled state() {
        Hud h = Hud.current();
        YamlConfiguration y = h == null ? null : h.config();
        Compiled cur = compiled;
        if (cur != null && cur.src == y) return cur;
        Compiled next = compile(y);
        compiled = next;
        return next;
    }

    private static Compiled compile(YamlConfiguration y) {
        YamlConfiguration c = y == null ? new YamlConfiguration() : y;
        boolean debug = c.getBoolean("debug", false);
        int barSteps = c.getInt("bar-steps", 16);
        StatCfg health = new StatCfg(c.getString("stats.health.max", "100"), c.getString("stats.health.current", "0"), "stats.health.current");
        StatCfg food = new StatCfg(c.getString("stats.food.max", "100"), c.getString("stats.food.current", "0"), "stats.food.current");
        StatCfg oxy = new StatCfg(c.getString("stats.oxygen.max", "100"), c.getString("stats.oxygen.current", "0"), "stats.oxygen.current");
        StatCfg armor = new StatCfg(c.getString("stats.armor.max", "100"), c.getString("stats.armor.current", "0"), "stats.armor.current");
        boolean freezeEnabled = c.getBoolean("status-prefix.health.special.FREEZING.enabled", false);
        String freezePrefix = c.getString("status-prefix.health.special.FREEZING.prefix", "fz");
        PrefixCfg healthPrefix = compilePrefix(c, "status-prefix.health", "h");
        PrefixCfg foodPrefix = compilePrefix(c, "status-prefix.food", "f");
        Map<String, CustomCfg> customMap = new HashMap<>();
        ConfigurationSection custom = c.getConfigurationSection("custom_status");
        if (custom != null) {
            for (String key : custom.getKeys(false)) {
                customMap.put(key, new CustomCfg(
                        custom.getString(key + ".max", "100"),
                        custom.getString(key + ".current", "0"),
                        custom.getString(key + ".papi", "0"),
                        "custom_status." + key + ".current"
                ));
            }
        }
        return new Compiled(y, debug, barSteps, health, food, oxy, armor, freezeEnabled, freezePrefix, healthPrefix, foodPrefix, Map.copyOf(customMap));
    }

    private static PrefixCfg compilePrefix(YamlConfiguration c, String path, String fallback) {
        ConfigurationSection sec = c.getConfigurationSection(path);
        if (sec == null) return new PrefixCfg(fallback, false, List.of());
        String def = sec.getString("default", fallback);
        boolean enabled = c.getBoolean(path + ".effects.enabled", true);
        List<EffectRule> rules = new ArrayList<>();
        if (enabled) {
            ConfigurationSection effects = sec.getConfigurationSection("effects");
            if (effects != null) {
                for (String name : effects.getKeys(false)) {
                    ConfigurationSection e = effects.getConfigurationSection(name);
                    if (e == null || !e.getBoolean("enabled", false)) continue;
                    rules.add(new EffectRule(name.toUpperCase(Locale.ROOT), e.getString("prefix", def)));
                }
            }
        }
        return new PrefixCfg(def, enabled && !rules.isEmpty(), List.copyOf(rules));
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
    private static String steps(Player p, Compiled c, StatCfg st) {
        return steps(p, c, st.maxExpr, st.curExpr, st.label);
    }

    private static String steps(Player p, Compiled c, String maxExpr, String curExpr, String label) {
        double max = number(p, maxExpr, 100.0);
        double cur = number(p, curExpr, 0.0);
        if (max <= 0) max = 1.0;
        int steps = c.barSteps;
        int out = (int) Math.max(0, Math.min(steps, Math.round(cur / max * steps)));
        if (c.debug) {
            Hud h = Hud.current();
            if (h != null) h.plugin().getLogger().info("[HUD debug] " + p.getName() + " " + label + ": " + cur + " / " + max + " -> " + out + " of " + steps);
        }
        return String.valueOf(out);
    }

    private static double number(Player p, String raw, double def) {
        try {
            String s = raw.indexOf('%') >= 0 ? PlaceholderAPI.setPlaceholders(p, raw) : raw;
            return Double.parseDouble(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private String healthPrefix(Player p) {
        Compiled c = state();
        if (c.freezeEnabled && p.getFreezeTicks() > 0) return c.freezePrefix;
        return effectPrefix(p, c.healthPrefix);
    }

    private static String effectPrefix(Player p, PrefixCfg cfg) {
        if (!cfg.effectsEnabled) return cfg.def;
        Collection<PotionEffect> active = p.getActivePotionEffects();
        if (active.isEmpty()) return cfg.def;
        for (EffectRule rule : cfg.rules) {
            if (hasEffect(active, rule.upperKey)) return rule.prefix;
        }
        return cfg.def;
    }

    private static boolean hasEffect(Collection<PotionEffect> active, String want) {
        for (PotionEffect effect : active) {
            NamespacedKey key = effect.getType().getKey();
            if (key != null && (key.getKey().equalsIgnoreCase(want) || key.toString().equalsIgnoreCase(want))) {
                return true;
            }
        }
        return false;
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

        Compiled c = state();
        if (c.custom.isEmpty()) return null;
        if (params.startsWith("max")) {
            CustomCfg cc = c.custom.get(params.substring(3));
            if (cc != null) return guarded(params, () -> cc.maxExpr.indexOf('%') >= 0 ? PlaceholderAPI.setPlaceholders(p, cc.maxExpr) : cc.maxExpr);
        }
        if (params.startsWith("current")) {
            CustomCfg cc = c.custom.get(params.substring(7));
            if (cc != null) return guarded(params, () -> cc.papiExpr.indexOf('%') >= 0 ? PlaceholderAPI.setPlaceholders(p, cc.papiExpr) : cc.papiExpr);
        }
        CustomCfg cc = c.custom.get(params);
        if (cc != null) {
            return guarded(params, () -> steps(p, c, cc.maxExpr, cc.curExpr, cc.label));
        }
        return null;
    }
}
