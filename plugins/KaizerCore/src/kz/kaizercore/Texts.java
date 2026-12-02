package kz.kaizercore;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Placeholders and &amp; colour codes. */
public final class Texts {
    private Texts() {}

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character('&').hexColors().useUnusualXRepeatedCharacterHexFormat().build();
    private static final Pattern AMP_COLOR = Pattern.compile("&([0-9a-fk-orA-FK-OR])");
    private static final Map<String, TextColor> HEX_CACHE = new ConcurrentHashMap<>();

    private static volatile Boolean papi;

    static void reset() { papi = null; }

    private static boolean hasPapi() {
        Boolean b = papi;
        if (b == null) {
            b = Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI");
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
                papi = false;
            }
        }
        return out;
    }

    /** &amp;-coded text to a component, with a default colour */
    public static Component component(String s, String hexColor) {
        String raw = s == null ? "" : (s.indexOf('§') >= 0 ? s.replace('§', '&') : s);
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

    /** &amp; codes to § codes (Bedrock forms) */
    public static String section(String s) {
        if (s == null || s.indexOf('&') < 0) return s == null ? "" : s;
        return AMP_COLOR.matcher(s).replaceAll("§$1");
    }

    /** Kept in its own class so PlaceholderAPI classes load only when it is installed */
    private static final class PapiHook {
        static String apply(Player p, String s) {
            return me.clip.placeholderapi.PlaceholderAPI.setPlaceholders(p, s);
        }
    }
}
