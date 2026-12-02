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

    private record Entry(String text, int pad) {}
    private record Bank(String prefix, List<Entry> slots) {}
    private record Compiled(
            String offReason,
            long updateTicks,
            long resendMillis,
            int barsLength,
            HudText.LengthUnit unit,
            boolean papiEnabled,
            List<Entry> bars,
            List<Entry> bank0Slots,
            List<Bank> extraBanks,
            List<String> prefixes,
            List<String> offPayloads,
            List<Map.Entry<String, Condition>> conditionList
    ) {
        static final Compiled EMPTY = new Compiled(
                "hud/hud.yml has no bossbar.bars (export your HUD from HUD Studio)",
                5L, 5000L, DEFAULT_BARS_LENGTH, HudText.LengthUnit.BYTES, false,
                List.of(), List.of(), List.of(), List.of(PREFIX), List.of(PREFIX + "~off"), List.of()
        );
    }

    private final KaizerCorePlugin plugin;
    private volatile YamlConfiguration cfg = new YamlConfiguration();
    private volatile Compiled compiled = Compiled.EMPTY;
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

    /** (Re)reads hud.yml and pre-compiles all entries so hot ticks never walk YAML sections */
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
        boolean papi = plugin.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI");
        if (expansion == null && papi) {
            try {
                expansion = BarExpansion.add();
            } catch (Throwable t) {
                plugin.getLogger().warning("Could not add the %kaizerbar_...% placeholders: " + t);
            }
        }
        compiled = compile(y, papi);
    }

    private Compiled compile(YamlConfiguration y, boolean papi) {
        String off = null;
        if (!plugin.getConfig().getBoolean("hud.enabled", true)) {
            off = "hud.enabled is false in config.yml";
        } else if (!y.getBoolean("bossbar.enabled", true)) {
            off = "bossbar.enabled is false in hud/hud.yml (the example file: export your HUD from HUD Studio, or Live Sync it)";
        } else if (y.getConfigurationSection("bossbar.bars") == null) {
            off = "hud/hud.yml has no bossbar.bars (export your HUD from HUD Studio)";
        }
        long updateTicks = Math.max(1L, y.getLong("bossbar.update-interval", 5L));
        long resendMillis = Math.max(0L, y.getLong("bossbar.channel-resend-ticks", 100L)) * 50L;
        int barsLength = y.getInt("bossbar.bars-length", DEFAULT_BARS_LENGTH);
        HudText.LengthUnit unit = HudText.LengthUnit.parse(y.getString("bossbar.length-unit", "bytes"));

        List<Entry> bars = new ArrayList<>();
        ConfigurationSection barsSec = y.getConfigurationSection("bossbar.bars");
        if (barsSec != null) {
            for (String key : barsSec.getKeys(false)) {
                bars.add(new Entry(barsSec.getString(key + ".text", ""), barsSec.getInt(key + ".pad-length", 5)));
            }
        }
        List<Entry> bank0Slots = readEntries(y.getConfigurationSection("bossbar.slots"), true);

        List<Bank> extraBanks = new ArrayList<>();
        List<String> prefixes = new ArrayList<>();
        prefixes.add(PREFIX);
        ConfigurationSection banksSec = y.getConfigurationSection("bossbar.banks");
        if (banksSec != null) {
            List<String> bKeys = new ArrayList<>(banksSec.getKeys(false));
            bKeys.sort((a, b) -> Integer.compare(number(a, "bank_"), number(b, "bank_")));
            int idx = 1;
            for (String key : bKeys) {
                ConfigurationSection bank = banksSec.getConfigurationSection(key);
                if (bank == null) continue;
                String prefix = bank.getString("prefix", "@kz" + idx + ":");
                prefixes.add(prefix);
                extraBanks.add(new Bank(prefix, readEntries(bank.getConfigurationSection("slots"), false)));
                idx++;
            }
        }
        List<String> offPayloads = new ArrayList<>(prefixes.size());
        for (String p : prefixes) offPayloads.add(p + "~off");

        Map<String, Condition> conds = readConditions(y);
        return new Compiled(
                off, updateTicks, resendMillis, barsLength, unit, papi,
                List.copyOf(bars), List.copyOf(bank0Slots), List.copyOf(extraBanks),
                List.copyOf(prefixes), List.copyOf(offPayloads), List.copyOf(conds.entrySet())
        );
    }

    private static List<Entry> readEntries(ConfigurationSection slots, boolean sorted) {
        if (slots == null) return List.of();
        List<String> keys = new ArrayList<>(slots.getKeys(false));
        if (sorted) keys.sort((a, b) -> Integer.compare(slotOrder(a), slotOrder(b)));
        List<Entry> out = new ArrayList<>(keys.size());
        for (String key : keys) {
            out.add(new Entry(slots.getString(key + ".text", ""), slots.getInt(key + ".pad-length", 30)));
        }
        return List.copyOf(out);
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

    boolean enabled() { return compiled.offReason == null; }

    /** null when the HUD is on, else why it is off (for /kzbos reload, /kcore hud status and the console) */
    String offReason() { return compiled.offReason; }

    /** ticks between two builds of the data (placeholders are read each time) */
    long updateTicks() { return compiled.updateTicks; }

    /** the data is sent again after this long even when it did not change (0 = only on change) */
    long resendMillis() { return compiled.resendMillis; }

    /** Bedrock players (and players with kaizermultibar.show) get the HUD data */
    boolean shows(Player p) {
        return p != null && (plugin.isBedrock(p) || p.hasPermission("kaizermultibar.show"));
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
        Compiled c = compiled;
        if (hidden.contains(p.getUniqueId())) return c.offPayloads;
        if (c.offReason != null) return List.of();
        String bank0 = bank0(p, c);
        if (c.extraBanks.isEmpty()) return List.of(bank0);
        List<String> out = new ArrayList<>(1 + c.extraBanks.size());
        out.add(bank0);
        for (Bank bank : c.extraBanks) {
            StringBuilder sb = new StringBuilder(bank.prefix.length() + bank.slots.size() * 24);
            sb.append(bank.prefix);
            appendSlots(sb, p, bank.slots, c.unit);
            out.add(sb.toString());
        }
        return out;
    }

    /** "&lt;prefix&gt;~off" for every bank: the pack hides the HUD */
    List<String> offPayloads() { return compiled.offPayloads; }

    List<String> prefixes() { return compiled.prefixes; }

    /** prefix + bars section + bank-0 slots + "@condition" for every visibility condition that is met */
    private static String bank0(Player p, Compiled c) {
        StringBuilder right = new StringBuilder(c.barsLength + 16);
        for (Entry bar : c.bars) {
            String parsed = HudText.format(Texts.papi(p, bar.text));
            right.append(HudText.padRight(parsed, bar.pad, c.unit));
        }
        StringBuilder sb = new StringBuilder(PREFIX.length() + c.barsLength + c.bank0Slots.size() * 24 + 32);
        sb.append(PREFIX);
        sb.append(HudText.padRight(right.toString(), c.barsLength, c.unit));
        appendSlots(sb, p, c.bank0Slots, c.unit);
        if (c.papiEnabled) {
            for (Map.Entry<String, Condition> e : c.conditionList) {
                if (e.getValue().met(p)) sb.append('@').append(e.getKey());
            }
        }
        return sb.toString();
    }

    private static void appendSlots(StringBuilder sb, Player p, List<Entry> slots, HudText.LengthUnit unit) {
        for (Entry slot : slots) {
            String parsed = HudText.format(Texts.papi(p, slot.text));
            sb.append(HudText.padRight(parsed, slot.pad, unit));
        }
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
