package kz.kaizerui;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Button cooldowns and usage limits, kept per player in their persistent data (survive restarts).
 *
 * <pre>
 *   cooldown:86400@daily | &cCome back in {cooldown:daily}
 *   limit:3/day@spins    | &cNo spins left today
 * </pre>
 * The key after {@code @} names the counter (shared by every button that uses it); without one it is
 * {@code <menu>.<button>}. Periods: day, week, month, ever. A use counts only when the button's actions all went
 * through (a failed purchase does not use up a try). Text placeholders: {@code {cooldown:key}} (time left, empty when
 * ready), {@code {ready:key}} (true / false), {@code {uses:key}} (uses left this period).
 */
final class UseLimits {

    private UseLimits() {}

    /** One cooldown or limit line of a button */
    record Gate(boolean cooldown, long seconds, int max, String period, String key, String deny) {}

    private static final Pattern COOLDOWN = Pattern.compile("^\\s*(\\d+(?:\\.\\d+)?)\\s*([smhdw]?)\\s*(?:@\\s*([A-Za-z0-9_.\\-]+))?\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern LIMIT = Pattern.compile("^\\s*(\\d+)\\s*(?:/\\s*([a-z]+))?\\s*(?:@\\s*([A-Za-z0-9_.\\-]+))?\\s*$", Pattern.CASE_INSENSITIVE);
    static final Pattern TOKEN = Pattern.compile("\\{(cooldown|ready|uses):([A-Za-z0-9_.\\-]+)\\}");

    /** gates seen in the loaded menus, by key (for the placeholders) */
    private static final Map<String, Gate> KNOWN = new ConcurrentHashMap<>();

    /** "cooldown" / "limit" action → gate, or null when the line is not one */
    static Gate parse(String kind, String arg, String defaultKey) {
        int bar = arg.indexOf('|');
        String spec = (bar >= 0 ? arg.substring(0, bar) : arg).trim();
        String deny = bar >= 0 ? arg.substring(bar + 1).trim() : "";
        if ("cooldown".equals(kind)) {
            Matcher m = COOLDOWN.matcher(spec);
            if (!m.matches()) return null;
            double n = Double.parseDouble(m.group(1));
            long mult = switch (m.group(2).toLowerCase(Locale.ROOT)) {
                case "m" -> 60L;
                case "h" -> 3600L;
                case "d" -> 86400L;
                case "w" -> 604800L;
                default -> 1L;
            };
            String key = m.group(3) != null ? m.group(3) : defaultKey;
            if (deny.isEmpty()) deny = "&cYou can use this again in {cooldown:" + key + "}.";
            return new Gate(true, Math.max(1L, Math.round(n * mult)), 0, "", key, deny);
        }
        Matcher m = LIMIT.matcher(spec);
        if (!m.matches()) return null;
        String period = m.group(2) == null ? "ever" : normPeriod(m.group(2));
        String key = m.group(3) != null ? m.group(3) : defaultKey;
        if (deny.isEmpty()) deny = "ever".equals(period) ? "&cYou have used this already." : "&cNo uses left — resets next " + period + ".";
        return new Gate(false, 0, Math.max(1, Integer.parseInt(m.group(1))), period, key, deny);
    }

    private static String normPeriod(String p) {
        return switch (p.toLowerCase(Locale.ROOT)) {
            case "d", "day", "daily" -> "day";
            case "w", "week", "weekly" -> "week";
            case "m", "month", "monthly" -> "month";
            default -> "ever";
        };
    }

    /** Remembers the gates of the loaded menus (placeholders work before the first use) */
    static void index(Collection<MenuDef> menus) {
        KNOWN.clear();
        for (MenuDef m : menus) {
            for (MenuDef.Element e : m.elements) {
                for (String raw : e.actions) remember(raw, m.id + "." + e.id);
            }
        }
    }

    private static void remember(String raw, String defaultKey) {
        String a = raw.trim();
        int c = a.indexOf(':');
        if (c < 0) return;
        String kind = a.substring(0, c).trim().toLowerCase(Locale.ROOT);
        if (!"cooldown".equals(kind) && !"limit".equals(kind)) return;
        Gate g = parse(kind, a.substring(c + 1), defaultKey);
        if (g != null) KNOWN.put(g.key() + (g.cooldown() ? "#cd" : "#lim"), g);
    }

    /* ───────────── storage ───────────── */

    private static NamespacedKey nk(KaizerUIPlugin plugin, String prefix, String key) {
        String clean = key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.\\-]+", "_");
        return new NamespacedKey(plugin, prefix + clean);
    }

    private static String periodId(String period) {
        LocalDate d = LocalDate.now(ZoneId.systemDefault());
        return switch (period) {
            case "day" -> d.toString();
            case "week" -> d.get(IsoFields.WEEK_BASED_YEAR) + "-W" + d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
            case "month" -> d.getYear() + "-" + d.getMonthValue();
            default -> "ever";
        };
    }

    /** seconds until the cooldown is over (0 = ready) */
    static long cooldownLeft(KaizerUIPlugin plugin, Player p, Gate g) {
        Long last = p.getPersistentDataContainer().get(nk(plugin, "cd_", g.key()), PersistentDataType.LONG);
        if (last == null) return 0;
        long left = last / 1000L + g.seconds() - System.currentTimeMillis() / 1000L;
        return Math.max(0, left);
    }

    /** uses taken in the current period */
    static int usesTaken(KaizerUIPlugin plugin, Player p, Gate g) {
        String v = p.getPersistentDataContainer().get(nk(plugin, "lim_", g.key()), PersistentDataType.STRING);
        if (v == null) return 0;
        int semi = v.indexOf(';');
        if (semi < 0 || !v.substring(0, semi).equals(periodId(g.period()))) return 0;
        try {
            return Integer.parseInt(v.substring(semi + 1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** null when the gate lets the player through, else the message to show */
    static String check(KaizerUIPlugin plugin, Player p, Gate g) {
        remember(g);
        if (g.cooldown()) return cooldownLeft(plugin, p, g) > 0 ? g.deny() : null;
        return usesTaken(plugin, p, g) >= g.max() ? g.deny() : null;
    }

    private static void remember(Gate g) {
        KNOWN.putIfAbsent(g.key() + (g.cooldown() ? "#cd" : "#lim"), g);
    }

    /** the button's actions all went through: start the cooldowns, count the uses */
    static void record(KaizerUIPlugin plugin, Player p, List<Gate> gates) {
        PersistentDataContainer pdc = p.getPersistentDataContainer();
        for (Gate g : gates) {
            if (g.cooldown()) {
                pdc.set(nk(plugin, "cd_", g.key()), PersistentDataType.LONG, System.currentTimeMillis());
            } else {
                int n = usesTaken(plugin, p, g) + 1;
                pdc.set(nk(plugin, "lim_", g.key()), PersistentDataType.STRING, periodId(g.period()) + ";" + n);
            }
        }
    }

    /* ───────────── placeholders ───────────── */

    static String format(long seconds) {
        if (seconds <= 0) return "";
        long d = seconds / 86400, h = seconds % 86400 / 3600, m = seconds % 3600 / 60, s = seconds % 60;
        if (d > 0) return d + "d " + h + "h";
        if (h > 0) return h + "h " + m + "m";
        if (m > 0) return m + "m " + s + "s";
        return s + "s";
    }

    /** fills {cooldown:key}, {ready:key} and {uses:key} */
    static String fill(KaizerUIPlugin plugin, Player p, String text) {
        if (p == null || text.indexOf('{') < 0 || !text.contains(":")) return text;
        Matcher m = TOKEN.matcher(text);
        if (!m.find()) return text;
        m.reset();
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String what = m.group(1), key = m.group(2);
            Gate cd = KNOWN.get(key + "#cd"), lim = KNOWN.get(key + "#lim");
            String val;
            switch (what) {
                case "cooldown" -> val = cd == null ? "" : format(cooldownLeft(plugin, p, cd));
                case "uses" -> val = lim == null ? "" : String.valueOf(Math.max(0, lim.max() - usesTaken(plugin, p, lim)));
                default -> {
                    boolean ready = (cd == null || cooldownLeft(plugin, p, cd) == 0) && (lim == null || usesTaken(plugin, p, lim) < lim.max());
                    val = ready ? "true" : "false";
                }
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(val));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
