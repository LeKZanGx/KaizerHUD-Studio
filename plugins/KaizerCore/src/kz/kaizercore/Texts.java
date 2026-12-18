package kz.kaizercore;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Placeholders and &amp; colour codes. */
public final class Texts {
    private Texts() {}

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character('&').hexColors().useUnusualXRepeatedCharacterHexFormat().build();
    private static final Pattern AMP_COLOR = Pattern.compile("&([0-9a-fk-orA-FK-OR])");
    private static final Pattern BARE_HEX = Pattern.compile("(?<![&§<#])#([0-9a-fA-F]{6})");
    private static final Pattern AMP_HEX = Pattern.compile("[&§]#([0-9a-fA-F]{6})");
    private static final Pattern X_HEX = Pattern.compile("[&§][xX][&§]([0-9a-fA-F])[&§]([0-9a-fA-F])[&§]([0-9a-fA-F])[&§]([0-9a-fA-F])[&§]([0-9a-fA-F])[&§]([0-9a-fA-F])");
    private static final Map<String, TextColor> HEX_CACHE = new ConcurrentHashMap<>();

    private static volatile Boolean papi;
    /** when a "PlaceholderAPI is not there" answer was cached (it is asked again after a while) */
    private static volatile long papiMissingAt;
    private static final long PAPI_RECHECK_MS = 10_000L;

    private static final Pattern PAPI_TOKEN = Pattern.compile("%[^%\\s]+%");
    /** placeholder -> when its error was last logged */
    private static final Map<String, Long> WARNED = new ConcurrentHashMap<>();
    private static final long WARN_EVERY_MS = 10 * 60_000L;

    static void reset() {
        papi = null;
        WARNED.clear();
    }

    private static boolean hasPapi() {
        Boolean b = papi;
        if (b == null || (!b && System.currentTimeMillis() - papiMissingAt > PAPI_RECHECK_MS)) {
            b = Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI");
            if (!b) papiMissingAt = System.currentTimeMillis();
            papi = b;
        }
        return b;
    }

    /** %placeholders% for this player (PlaceholderAPI if installed, %player_name% always) */
    public static String papi(Player p, String s) {
        if (s == null || s.isEmpty()) return "";
        if (s.indexOf('%') < 0) return s;
        String out = s;
        if (p != null) {
            if (out.contains("%player_name%")) out = out.replace("%player_name%", p.getName());
            if (out.contains("%player%")) out = out.replace("%player%", p.getName());
        }
        if (hasPapi() && out.indexOf('%') >= 0) {
            try {
                out = PapiHook.apply(p, out);
            } catch (Throwable t) {
                // One expansion threw (e.g. its data was not loaded yet): fill the others one by one and leave only
                // the failing placeholder as it is, this time only. (Turning PlaceholderAPI off here left every
                // placeholder raw until /kcore reload.)
                out = perToken(p, out);
            }
        }
        return out;
    }

    private static String perToken(Player p, String s) {
        Matcher m = PAPI_TOKEN.matcher(s);
        StringBuilder sb = new StringBuilder(s.length() + 16);
        int last = 0;
        while (m.find()) {
            String token = m.group();
            String val = token;
            try {
                val = PapiHook.apply(p, token);
            } catch (LinkageError e) {
                // PlaceholderAPI itself is gone (unloaded): ask the plugin manager again on the next call
                papi = null;
                return s;
            } catch (Throwable t) {
                warn(token, t);
            }
            sb.append(s, last, m.start()).append(val);
            last = m.end();
        }
        return sb.append(s, last, s.length()).toString();
    }

    private static void warn(String token, Throwable t) {
        long now = System.currentTimeMillis();
        Long at = WARNED.get(token);
        if (at != null && now - at < WARN_EVERY_MS) return;
        WARNED.put(token, now);
        var plugin = Bukkit.getPluginManager().getPlugin("KaizerCore");
        if (plugin != null) {
            plugin.getLogger().warning("Placeholder " + token + " threw " + t
                    + " - shown as is this time (its PlaceholderAPI expansion failed, not KaizerCore).");
        }
    }

    /** MiniMessage tags (e.g. a LuckPerms prefix "&lt;gray&gt;[Member]") to Bedrock '§' codes */
    public static String bedrock(String s) {
        return MiniText.hasTag(s) ? MiniText.toLegacy(s, MiniText.Target.BEDROCK) : s;
    }

    /** &amp;-coded text (including &#RRGGBB and bare #RRGGBB) to a component, with a default colour */
    public static Component component(String s, String hexColor) {
        String src = MiniText.hasTag(s) ? MiniText.toLegacy(s, MiniText.Target.JAVA) : s;
        String raw = src == null ? "" : (src.indexOf('§') >= 0 ? src.replace('§', '&') : src);
        if (raw.indexOf('#') >= 0) {
            raw = BARE_HEX.matcher(raw).replaceAll("&#$1");
        }
        Component c = LEGACY.deserialize(raw);
        if (hexColor == null || hexColor.isEmpty()) return c;
        TextColor col = HEX_CACHE.get(hexColor);
        if (col == null) {
            col = TextColor.fromHexString(hexColor.startsWith("#") ? hexColor : "#" + hexColor);
            if (col == null) return c;
            HEX_CACHE.put(hexColor, col);
        }
        return c.colorIfAbsent(col);
    }

    public static Component component(String s) { return component(s, null); }

    /** &amp; / hex codes to § codes (Bedrock forms & Dynamic HUD) */
    public static String section(String s) {
        s = bedrock(s);
        if (s == null || s.isEmpty()) return "";
        if (s.indexOf('x') >= 0 || s.indexOf('X') >= 0) {
            Matcher xm = X_HEX.matcher(s);
            if (xm.find()) {
                StringBuilder sb = new StringBuilder(s.length());
                xm.reset();
                while (xm.find()) {
                    String hex = xm.group(1) + xm.group(2) + xm.group(3) + xm.group(4) + xm.group(5) + xm.group(6);
                    xm.appendReplacement(sb, "§" + nearestLegacyCode(hex));
                }
                xm.appendTail(sb);
                s = sb.toString();
            }
        }
        if (s.indexOf('#') >= 0) {
            s = BARE_HEX.matcher(s).replaceAll("&#$1");
            Matcher hm = AMP_HEX.matcher(s);
            if (hm.find()) {
                StringBuilder sb = new StringBuilder(s.length());
                hm.reset();
                while (hm.find()) {
                    hm.appendReplacement(sb, "§" + nearestLegacyCode(hm.group(1)));
                }
                hm.appendTail(sb);
                s = sb.toString();
            }
        }
        if (s.indexOf('&') < 0) return s;
        return AMP_COLOR.matcher(s).replaceAll("§$1");
    }

    static char nearestLegacyCode(String hex6) {
        if (hex6 == null || hex6.length() != 6) return 'f';
        int rgb;
        try { rgb = Integer.parseInt(hex6, 16); }
        catch (NumberFormatException ex) { return 'f'; }
        int r = (rgb >> 16) & 255, g = (rgb >> 8) & 255, b = rgb & 255;
        final char[] codes = {'0','1','2','3','4','5','6','7','8','9','a','b','c','d','e','f'};
        final int[][] pal = {
            {0,0,0},{0,0,170},{0,170,0},{0,170,170},{170,0,0},{170,0,170},{255,170,0},{170,170,170},
            {85,85,85},{85,85,255},{85,255,85},{85,255,255},{255,85,85},{255,85,255},{255,255,85},{255,255,255}
        };
        int bestIdx = 15, bestDist = Integer.MAX_VALUE;
        for (int i = 0; i < pal.length; i++) {
            int dr = r - pal[i][0], dg = g - pal[i][1], db = b - pal[i][2];
            int d = dr * dr + dg * dg + db * db;
            if (d < bestDist) { bestDist = d; bestIdx = i; }
        }
        return codes[bestIdx];
    }

    /** Kept in its own class so PlaceholderAPI classes load only when it is installed */
    private static final class PapiHook {
        static String apply(Player p, String s) {
            return me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(p, s);
        }
    }
}
