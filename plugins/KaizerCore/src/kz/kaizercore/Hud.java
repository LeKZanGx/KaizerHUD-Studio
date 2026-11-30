package kz.kaizercore;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Bedrock HUD made in KaizerHUD Studio (from KaizerMultiBar): hud/hud.yml (the same file KaizerMultiBar called
 * config.yml) says which placeholders go where; this builds the HUD data strings, one per bank. The first bank
 * starts with {@link #PREFIX}, the others with their own prefix ("@kz1:" ...). {@link TitleChannel} sends them as
 * the title.
 */
final class Hud {

    /** The marker every HUD data string starts with. The HUD resource pack looks for it: never change it. */
    static final String PREFIX = "@zelisce/custom_bossbars:";
    /** Bars-section length used by packs exported before {@code bossbar.bars-length} existed */
    private static final int DEFAULT_BARS_LENGTH = 100;
    /** hud.yml sections that hold the HUD's own entries: never filled in from the jar's example */
    private static final Set<String> MERGE_SKIP = Set.of("bossbar.bars", "bossbar.slots", "bossbar.banks",
            "visibility-conditions", "stats", "custom_status", "status-prefix");

    private static volatile Hud current;

    private final KaizerCorePlugin plugin;
    private volatile YamlConfiguration cfg = new YamlConfiguration();
    private volatile Map<String, Condition> conditions = Map.of();
    /** players who turned their HUD off (/kzbos), until they leave */
    private final Set<UUID> hidden = ConcurrentHashMap.newKeySet();
    private Object expansion;

    Hud(KaizerCorePlugin plugin) {
        this.plugin = plugin;
        current = this;
    }

    /** the running HUD (the PlaceholderAPI expansion reads its hud.yml) */
    static Hud current() { return current; }

    YamlConfiguration config() { return cfg; }

    KaizerCorePlugin plugin() { return plugin; }

    /** (Re)reads hud.yml */
    void reload() {
        File f = new File(plugin.getDataFolder(), KaizerCorePlugin.HUD_FILE);
        if (!f.isFile()) plugin.saveResource(KaizerCorePlugin.HUD_FILE, false);
        else ConfigUpdate.addMissing(plugin, KaizerCorePlugin.HUD_FILE, MERGE_SKIP);
        YamlConfiguration y = new YamlConfiguration();
        try {
            y.load(f);
        } catch (Exception e) {
            plugin.getLogger().warning("hud/hud.yml could not be read (the HUD is off until it is fixed): " + e.getMessage());
            y = new YamlConfiguration();
            y.set("bossbar.enabled", false);
        }
        cfg = y;
        conditions = readConditions(y);
        if (expansion == null && plugin.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                expansion = BarExpansion.add();
            } catch (Throwable t) {
                plugin.getLogger().warning("Could not add the %kaizerbar_...% placeholders: " + t);
            }
        }
    }

    void shutdown() {
        if (expansion != null) {
            try { BarExpansion.remove(expansion); } catch (Throwable ignored) {}
            expansion = null;
        }
        hidden.clear();
        if (current == this) current = null;
    }

    /* ───────────── settings ───────────── */

    boolean enabled() { return offReason() == null; }

    /** null when the HUD is on, else why it is off (for /kzbos reload, /kcore hud status and the console) */
    String offReason() {
        if (!plugin.getConfig().getBoolean("hud.enabled", true)) return "hud.enabled is false in config.yml";
        if (!cfg.getBoolean("bossbar.enabled", true)) {
            return "bossbar.enabled is false in hud/hud.yml (the example file: export your HUD from HUD Studio, or Live Sync it)";
        }
        if (cfg.getConfigurationSection("bossbar.bars") == null) return "hud/hud.yml has no bossbar.bars (export your HUD from HUD Studio)";
        return null;
    }

    /** ticks between two builds of the data (placeholders are read each time) */
    long updateTicks() { return Math.max(1L, cfg.getLong("bossbar.update-interval", 5L)); }

    /** the data is sent again after this long even when it did not change (0 = only on change) */
    long resendMillis() { return Math.max(0L, cfg.getLong("bossbar.channel-resend-ticks", 100L)) * 50L; }

    /** Bedrock players (and players with kaizermultibar.show) get the HUD data */
    boolean shows(Player p) {
        return p != null && (p.hasPermission("kaizermultibar.show") || plugin.isBedrock(p));
    }

    boolean isHidden(Player p) { return hidden.contains(p.getUniqueId()); }

    /** /kzbos: the player's HUD off / on; returns true when it is now on */
    boolean toggle(Player p) {
        UUID id = p.getUniqueId();
        if (hidden.remove(id)) return true;
        hidden.add(id);
        return false;
    }

    void forget(UUID id) { hidden.remove(id); }

    /* ───────────── the data ───────────── */

    /** One data string per bank for this player; the "~off" strings while they turned the HUD off */
    List<String> payloads(Player p) {
        if (hidden.contains(p.getUniqueId())) return offPayloads();
        String bank0 = bank0(p);
        if (bank0 == null) return List.of();
        List<String> out = new ArrayList<>();
        out.add(bank0);
        ConfigurationSection banks = cfg.getConfigurationSection("bossbar.banks");
        if (banks == null) return out;
        HudText.LengthUnit unit = unit();
        int idx = 1;
        for (String key : bankKeys()) {
            ConfigurationSection bank = banks.getConfigurationSection(key);
            if (bank == null) continue;
            StringBuilder sb = new StringBuilder(bank.getString("prefix", "@kz" + idx + ":"));
            appendSlots(sb, p, bank.getConfigurationSection("slots"), unit, false);
            out.add(sb.toString());
            idx++;
        }
        return out;
    }

    /** "&lt;prefix&gt;~off" for every bank: the pack hides the HUD */
    List<String> offPayloads() {
        List<String> out = new ArrayList<>();
        for (String prefix : prefixes()) out.add(prefix + "~off");
        return out;
    }

    List<String> prefixes() {
        List<String> out = new ArrayList<>();
        out.add(PREFIX);
        ConfigurationSection banks = cfg.getConfigurationSection("bossbar.banks");
        if (banks != null) for (String key : bankKeys()) out.add(banks.getString(key + ".prefix", "@kz" + out.size() + ":"));
        return out;
    }

    /** prefix + bars section + bank-0 slots + "@condition" for every visibility condition that is met */
    private String bank0(Player p) {
        ConfigurationSection bars = cfg.getConfigurationSection("bossbar.bars");
        if (bars == null) return null;
        HudText.LengthUnit unit = unit();
        StringBuilder right = new StringBuilder();
        for (String key : bars.getKeys(false)) {
            String parsed = HudText.format(Texts.papi(p, bars.getString(key + ".text", "")));
            right.append(HudText.padRight(parsed, bars.getInt(key + ".pad-length", 5), unit));
        }
        StringBuilder sb = new StringBuilder(PREFIX);
        sb.append(HudText.padRight(right.toString(), cfg.getInt("bossbar.bars-length", DEFAULT_BARS_LENGTH), unit));
        appendSlots(sb, p, cfg.getConfigurationSection("bossbar.slots"), unit, true);
        for (Map.Entry<String, Condition> e : conditions.entrySet()) {
            if (e.getValue().met(p)) sb.append('@').append(e.getKey());
        }
        return sb.toString();
    }

    private static void appendSlots(StringBuilder sb, Player p, ConfigurationSection slots, HudText.LengthUnit unit, boolean sorted) {
        if (slots == null) return;
        List<String> keys = new ArrayList<>(slots.getKeys(false));
        if (sorted) keys.sort((a, b) -> Integer.compare(slotOrder(a), slotOrder(b)));
        for (String key : keys) {
            String parsed = HudText.format(Texts.papi(p, slots.getString(key + ".text", "")));
            sb.append(HudText.padRight(parsed, slots.getInt(key + ".pad-length", 30), unit));
        }
    }

    private HudText.LengthUnit unit() { return HudText.LengthUnit.parse(cfg.getString("bossbar.length-unit", "bytes")); }

    private List<String> bankKeys() {
        ConfigurationSection banks = cfg.getConfigurationSection("bossbar.banks");
        if (banks == null) return List.of();
        List<String> keys = new ArrayList<>(banks.getKeys(false));
        keys.sort((a, b) -> Integer.compare(number(a, "bank_"), number(b, "bank_")));
        return keys;
    }

    private static int slotOrder(String key) {
        if (key != null && key.startsWith("slot_")) return number(key, "slot_");
        if (key != null && key.startsWith("nameplate_slot_")) {
            int n = number(key, "nameplate_slot_");
            return n == Integer.MAX_VALUE ? n : 1_000_000 + n;
        }
        return Integer.MAX_VALUE;
    }

    private static int number(String key, String prefix) {
        if (key == null || !key.startsWith(prefix)) return Integer.MAX_VALUE;
        try { return Integer.parseInt(key.substring(prefix.length())); } catch (NumberFormatException e) { return Integer.MAX_VALUE; }
    }

    /* ───────────── visibility conditions ───────────── */

    private Map<String, Condition> readConditions(YamlConfiguration y) {
        Map<String, Condition> out = new LinkedHashMap<>();
        ConfigurationSection sec = y.getConfigurationSection("visibility-conditions");
        if (sec == null) return out;
        for (String prefix : sec.getKeys(false)) {
            String papi = sec.getString(prefix + ".papi", "");
            if (papi.isEmpty()) continue;
            out.put(prefix, new Condition(papi, sec.getString(prefix + ".operator", "=="),
                    sec.getString(prefix + ".value", ""), sec.getBoolean(prefix + ".invert", false)));
        }
        return out;
    }

    /** A HUD part shows while its placeholder compares true (a "@prefix" marker in the data) */
    private record Condition(String papi, String operator, String value, boolean invert) {

        boolean met(Player p) {
            // as in KaizerMultiBar: without PlaceholderAPI no condition is met (inverted ones neither)
            if (!org.bukkit.Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) return false;
            boolean ok = check(Texts.papi(p, papi), operator, value);
            return invert != ok;
        }

        private static boolean check(String actual, String op, String expected) {
            if ("in".equals(op)) {
                for (String part : expected.split(",")) if (actual.equals(part.trim())) return true;
                return false;
            }
            try {
                double a = Double.parseDouble(actual.trim()), b = Double.parseDouble(expected.trim());
                return switch (op) {
                    case "==" -> Math.abs(a - b) < 0.0001;
                    case "!=" -> Math.abs(a - b) >= 0.0001;
                    case ">" -> a > b;
                    case "<" -> a < b;
                    case ">=" -> a >= b;
                    case "<=" -> a <= b;
                    default -> false;
                };
            } catch (NumberFormatException e) {
                int c = actual.compareTo(expected);
                return switch (op) {
                    case "==" -> c == 0;
                    case "!=" -> c != 0;
                    case ">" -> c > 0;
                    case "<" -> c < 0;
                    case ">=" -> c >= 0;
                    case "<=" -> c <= 0;
                    default -> false;
                };
            }
        }
    }
}
