package kz.kaizercore;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text placeholders filled after PlaceholderAPI (so they can use its values), in any menu text:
 * <pre>
 *   {bar:%player_exp%/%player_exp_to_level%:20:&amp;a■:&amp;8■}   progress bar: value/max, length, fill, empty
 *   {countdown:2026-12-31 20:00|Started!}                     time left (server time zone); text once over
 *   {countdown:daily 20:00} · {countdown:weekly sat 20:00} · {countdown:1767200000}
 * </pre>
 * GS.Model.applyTextTokens in GUI Studio does the same for Preview.
 */
final class TextTokens {

    private TextTokens() {}

    private static final Pattern BAR = Pattern.compile("\\{bar:([^{}]+)\\}");
    private static final Pattern COUNTDOWN = Pattern.compile("\\{countdown:([^{}|]+)(?:\\|([^{}]*))?\\}");
    private static final Pattern COLORS = Pattern.compile("^((?:[&§](?:#[0-9a-fA-F]{6}|[0-9a-fk-orA-FK-OR]))*)(.*)$");

    static String apply(String s) {
        if (s == null || s.indexOf('{') < 0) return s;
        if (s.contains("{bar:")) s = replace(BAR, s, m -> bar(m.group(1)));
        if (s.contains("{countdown:")) s = replace(COUNTDOWN, s, m -> countdown(m.group(1), m.group(2), System.currentTimeMillis()));
        return s;
    }

    private interface Fn { String run(Matcher m); }

    private static String replace(Pattern p, String s, Fn fn) {
        Matcher m = p.matcher(s);
        StringBuilder sb = new StringBuilder();
        while (m.find()) m.appendReplacement(sb, Matcher.quoteReplacement(fn.run(m)));
        m.appendTail(sb);
        return sb.toString();
    }

    private static Double num(String s) {
        String c = s == null ? "" : s.trim().replace(",", "").replace("$", "");
        if (c.isEmpty()) return null;
        try {
            double v = Double.parseDouble(c);
            return Double.isFinite(v) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String bar(String spec) {
        String[] parts = spec.split(":", -1);
        String[] vm = parts[0].split("/", 2);
        Double value = num(vm[0]);
        Double max = vm.length > 1 ? num(vm[1]) : Double.valueOf(100);
        int len = 10;
        if (parts.length > 1 && num(parts[1]) != null) len = (int) Math.max(1, Math.min(100, Math.round(num(parts[1]))));
        String fill = parts.length > 2 && !parts[2].isEmpty() ? parts[2] : "&a■";
        String empty = parts.length > 3 && !parts[3].isEmpty() ? parts[3] : "&8■";
        double ratio = value == null || max == null || max <= 0 ? 0 : Math.max(0, Math.min(1, value / max));
        int on = (int) Math.round(ratio * len);
        return run(fill, on) + run(empty, len - on);
    }

    /** "&a■" × n → "&a■■■" (the colour once) */
    private static String run(String cell, int n) {
        if (n <= 0) return "";
        Matcher m = COLORS.matcher(cell);
        String color = "", ch = cell;
        if (m.matches()) { color = m.group(1); ch = m.group(2).isEmpty() ? "■" : m.group(2); }
        return color + ch.repeat(n);
    }

    static String countdown(String target, String done, long nowMs) {
        Long at = targetMs(target.trim(), nowMs);
        if (at == null) return "{countdown:" + target + (done == null ? "" : "|" + done) + "}";
        long left = (at - nowMs) / 1000L;
        if (left <= 0) return done == null ? "" : done;
        return format(left);
    }

    /** "2d 3h" · "3h 4m" · "4m 5s" · "5s" · "" when over */
    static String format(long seconds) {
        if (seconds <= 0) return "";
        long d = seconds / 86400, h = seconds % 86400 / 3600, m = seconds % 3600 / 60, s = seconds % 60;
        if (d > 0) return d + "d " + h + "h";
        if (h > 0) return h + "h " + m + "m";
        if (m > 0) return m + "m " + s + "s";
        return s + "s";
    }

    private static final ZoneId ZONE = ZoneId.systemDefault();

    static Long targetMs(String t, long nowMs) {
        String low = t.toLowerCase(Locale.ROOT);
        ZonedDateTime now = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(nowMs), ZONE);
        try {
            if (low.matches("\\d{9,13}")) {
                long v = Long.parseLong(low);
                return v > 99_999_999_999L ? v : v * 1000L;
            }
            if (low.startsWith("daily ")) {
                LocalTime lt = LocalTime.parse(pad(low.substring(6).trim()));
                ZonedDateTime next = now.with(lt);
                if (!next.isAfter(now)) next = next.plusDays(1);
                return next.toInstant().toEpochMilli();
            }
            if (low.startsWith("weekly ")) {
                String[] p = low.substring(7).trim().split("\\s+");
                DayOfWeek dow = day(p[0]);
                LocalTime lt = p.length > 1 ? LocalTime.parse(pad(p[1])) : LocalTime.MIDNIGHT;
                if (dow == null) return null;
                ZonedDateTime next = now.with(lt);
                int diff = (dow.getValue() - now.getDayOfWeek().getValue() + 7) % 7;
                next = next.plusDays(diff);
                if (!next.isAfter(now)) next = next.plusWeeks(1);
                return next.toInstant().toEpochMilli();
            }
            String iso = t.trim().replace(' ', 'T');
            if (iso.length() == 10) return LocalDate.parse(iso).atStartOfDay(ZONE).toInstant().toEpochMilli();
            return LocalDateTime.parse(iso.length() == 16 ? iso : iso).atZone(ZONE).toInstant().toEpochMilli();
        } catch (DateTimeParseException | ArrayIndexOutOfBoundsException e) {
            return null;
        }
    }

    private static String pad(String hm) {
        return hm.length() == 4 ? "0" + hm : hm;   // 8:00 → 08:00
    }

    private static DayOfWeek day(String s) {
        String k = s.length() >= 3 ? s.substring(0, 3) : s;
        return switch (k) {
            case "mon" -> DayOfWeek.MONDAY;
            case "tue" -> DayOfWeek.TUESDAY;
            case "wed" -> DayOfWeek.WEDNESDAY;
            case "thu" -> DayOfWeek.THURSDAY;
            case "fri" -> DayOfWeek.FRIDAY;
            case "sat" -> DayOfWeek.SATURDAY;
            case "sun" -> DayOfWeek.SUNDAY;
            default -> null;
        };
    }
}
