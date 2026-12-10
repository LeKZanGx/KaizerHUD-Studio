package kz.kaizercore;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MiniMessage tags to '§' codes, for text that ends up as legacy text: placeholder values such as a LuckPerms
 * prefix {@code <gray>[Member]} would otherwise show their tags raw. Plain Java with no Adventure parser, so text
 * that also holds '§' / '&amp;' codes keeps them, and unknown tags stay as they are.
 *
 * <p>Handles colours ({@code <gray>}, {@code <#55ff55>}, {@code <color:...>}), {@code <gradient>},
 * {@code <rainbow>}, {@code <transition>} (its first colour), bold / italic / obfuscated / underlined /
 * strikethrough, {@code <reset>} and closing tags. Tags legacy text cannot show ({@code <hover>}, {@code <click>},
 * {@code <font>}, ...) are removed.</p>
 */
final class MiniText {

    private MiniText() {}

    enum Target {
        /** Bedrock: hex colours become the nearest Bedrock code (with 1.19.80's material colours) */
        BEDROCK,
        /** Java: hex colours stay exact as §x§r§r§g§g§b§b */
        JAVA
    }

    private static final Map<String, Character> NAMED = Map.ofEntries(
            Map.entry("black", '0'), Map.entry("dark_blue", '1'), Map.entry("dark_green", '2'),
            Map.entry("dark_aqua", '3'), Map.entry("dark_red", '4'), Map.entry("dark_purple", '5'),
            Map.entry("gold", '6'), Map.entry("gray", '7'), Map.entry("grey", '7'),
            Map.entry("dark_gray", '8'), Map.entry("dark_grey", '8'), Map.entry("blue", '9'),
            Map.entry("green", 'a'), Map.entry("aqua", 'b'), Map.entry("red", 'c'),
            Map.entry("light_purple", 'd'), Map.entry("yellow", 'e'), Map.entry("white", 'f'));

    /** Decoration tag to its legacy code. Bedrock has no underline / strikethrough (its §n and §m are colours). */
    private static final Map<String, Character> DECO = Map.ofEntries(
            Map.entry("bold", 'l'), Map.entry("b", 'l'), Map.entry("italic", 'o'), Map.entry("i", 'o'),
            Map.entry("em", 'o'), Map.entry("obfuscated", 'k'), Map.entry("obf", 'k'),
            Map.entry("underlined", 'n'), Map.entry("u", 'n'), Map.entry("strikethrough", 'm'), Map.entry("st", 'm'));

    private static final String DECO_ORDER = "klmno";

    /** Tags legacy text has nothing for: dropped (with their closing tags) */
    private static final List<String> DROPPED = List.of("hover", "click", "insert", "font", "shadow", "!shadow");

    /** Java's 16 colours, then Bedrock's material colours (g h i j m n p q s t u v) */
    private static final char[] CODES = "0123456789abcdefghijmnpqstuv".toCharArray();
    private static final int[] RGB = {
            0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF,
            0xDDD605, 0xE3D4D1, 0xCECACA, 0x443A3B, 0x971607, 0xB4684D, 0xDEB12D, 0x11A036,
            0x2CBAA8, 0x21497B, 0x9A5CC6, 0xEB7214};

    /** One open tag */
    private record Frame(String name, Integer rgb, int[] gradient, boolean rainbow, int decos, int start, int span) {}

    /** True when {@code s} may hold a MiniMessage tag (cheap pre-check) */
    static boolean hasTag(String s) {
        return s != null && s.indexOf('<') >= 0 && s.indexOf('>') > s.indexOf('<');
    }

    static String toLegacy(String s, Target target) {
        if (!hasTag(s)) return s == null ? "" : s;
        StringBuilder out = new StringBuilder(s.length() + 16);
        List<Frame> stack = new ArrayList<>();
        // What the text currently shows, as far as tags set it: rgb (-1 none) + decoration bits; null = unknown
        int[] last = {-1, 0};
        boolean lastKnown = true;
        boolean dirty = false;
        int visible = 0;
        for (int i = 0; i < s.length(); ) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length() && s.charAt(i + 1) == '<') {
                // escaped '<'
                int[] st = state(stack, visible);
                if (dirty || st[2] == 1) {
                    lastKnown = emit(out, last, lastKnown, st, target);
                    dirty = false;
                }
                out.append('<');
                visible++;
                i += 2;
                continue;
            }
            if ((c == '§' || c == '&') && i + 1 < s.length() && isLegacy(s.charAt(i + 1))) {
                out.append(c).append(s.charAt(i + 1));
                lastKnown = false;
                i += 2;
                continue;
            }
            if (c == '<') {
                int end = s.indexOf('>', i + 1);
                int nextOpen = s.indexOf('<', i + 1);
                if (end > i + 1 && (nextOpen < 0 || nextOpen > end)) {
                    Tag tag = parse(s.substring(i + 1, end));
                    if (tag != null) {
                        if (tag.closing) {
                            close(stack, tag.name);
                        } else if (tag.reset) {
                            stack.clear();
                        } else if (!tag.dropped) {
                            int span = tag.gradient != null || tag.rainbow ? spanLength(s, end + 1, tag.name) : 0;
                            stack.add(new Frame(tag.name, tag.rgb, tag.gradient, tag.rainbow, tag.deco, visible, span));
                        }
                        if (!tag.dropped) dirty = true;
                        i = end + 1;
                        continue;
                    }
                }
            }
            int cp = s.codePointAt(i);
            int[] st = state(stack, visible);
            if (dirty || st[2] == 1) {
                lastKnown = emit(out, last, lastKnown, st, target);
                dirty = false;
            }
            out.appendCodePoint(cp);
            visible++;
            i += Character.charCount(cp);
        }
        if (dirty && !stack.isEmpty()) {
            // trailing open tags with no text after them change nothing
            return out.toString();
        }
        if (dirty) {
            int[] st = {-1, 0, 0};
            emit(out, last, lastKnown, st, target);
        }
        return out.toString();
    }

    /** rgb (-1 = none), decoration bits, 1 if a gradient/rainbow colours this char */
    private static int[] state(List<Frame> stack, int visible) {
        int rgb = -1, decos = 0, per = 0;
        for (Frame f : stack) {
            decos |= f.decos;
            if (f.rgb != null) {
                rgb = f.rgb;
                per = 0;
            } else if (f.gradient != null || f.rainbow) {
                int idx = visible - f.start;
                double t = f.span <= 1 ? 0 : Math.min(1.0, Math.max(0.0, idx / (double) (f.span - 1)));
                rgb = f.rainbow ? rainbow(t) : gradient(f.gradient, t);
                per = 1;
            }
        }
        return new int[] {rgb, decos, per};
    }

    /** Writes the codes that switch the text to {@code st}; returns whether the state is known afterwards */
    private static boolean emit(StringBuilder out, int[] last, boolean lastKnown, int[] st, Target target) {
        int rgb = st[0], decos = st[1];
        if (target == Target.BEDROCK) {
            decos &= ~((1 << DECO_ORDER.indexOf('m')) | (1 << DECO_ORDER.indexOf('n')));
            // compare by the code it will get: a gradient's neighbouring chars often share one (HUD bytes are tight)
            if (rgb >= 0) rgb = RGB[nearest(rgb)];
        }
        if (lastKnown && last[0] == rgb && last[1] == decos) return true;
        boolean reset = !lastKnown || (last[1] & ~decos) != 0 || (rgb < 0 && last[0] >= 0);
        if (reset) out.append("§r");
        boolean colour = rgb >= 0 && (reset || last[0] != rgb);
        if (colour) appendColour(out, rgb, target);
        for (int k = 0; k < DECO_ORDER.length(); k++) {
            int bit = 1 << k;
            // a Java colour code turns decorations off, so they are written again after one
            if ((decos & bit) != 0 && (colour || reset || (last[1] & bit) == 0)) {
                out.append('§').append(DECO_ORDER.charAt(k));
            }
        }
        last[0] = rgb;
        last[1] = decos;
        return true;
    }

    private static void appendColour(StringBuilder out, int rgb, Target target) {
        int exact = -1;
        for (int k = 0; k < 16; k++) if (RGB[k] == rgb) exact = k;
        if (exact >= 0) {
            out.append('§').append(CODES[exact]);
        } else if (target == Target.JAVA) {
            String hex = String.format("%06x", rgb & 0xFFFFFF);
            out.append("§x");
            for (int k = 0; k < 6; k++) out.append('§').append(hex.charAt(k));
        } else {
            out.append('§').append(CODES[nearest(rgb)]);
        }
    }

    static int nearest(int rgb) {
        int best = 15;
        double bestD = Double.MAX_VALUE;
        int r = rgb >> 16 & 0xFF, g = rgb >> 8 & 0xFF, b = rgb & 0xFF;
        for (int k = 0; k < RGB.length; k++) {
            int r2 = RGB[k] >> 16 & 0xFF, g2 = RGB[k] >> 8 & 0xFF, b2 = RGB[k] & 0xFF;
            // "redmean" weighted distance: close to how far apart colours look
            double rm = (r + r2) / 2.0;
            double dr = r - r2, dg = g - g2, db = b - b2;
            double d = (2 + rm / 256) * dr * dr + 4 * dg * dg + (2 + (255 - rm) / 256) * db * db;
            if (d < bestD) {
                bestD = d;
                best = k;
            }
        }
        return best;
    }

    private static int gradient(int[] stops, double t) {
        if (stops.length == 1) return stops[0];
        double pos = t * (stops.length - 1);
        int a = Math.min(stops.length - 2, (int) Math.floor(pos));
        double f = pos - a;
        int c1 = stops[a], c2 = stops[a + 1];
        int r = (int) Math.round((c1 >> 16 & 0xFF) + ((c2 >> 16 & 0xFF) - (c1 >> 16 & 0xFF)) * f);
        int g = (int) Math.round((c1 >> 8 & 0xFF) + ((c2 >> 8 & 0xFF) - (c1 >> 8 & 0xFF)) * f);
        int b = (int) Math.round((c1 & 0xFF) + ((c2 & 0xFF) - (c1 & 0xFF)) * f);
        return r << 16 | g << 8 | b;
    }

    private static int rainbow(double t) {
        return java.awt.Color.HSBtoRGB((float) t, 1f, 1f) & 0xFFFFFF;
    }

    private static void close(List<Frame> stack, String name) {
        for (int k = stack.size() - 1; k >= 0; k--) {
            if (stack.get(k).name.equals(name)) {
                while (stack.size() > k) stack.remove(stack.size() - 1);
                return;
            }
        }
        // </> or an unmatched closing tag: the last open tag ends
        if (name.isEmpty() && !stack.isEmpty()) stack.remove(stack.size() - 1);
    }

    /** Visible characters from {@code from} to the matching closing tag (or the end) */
    private static int spanLength(String s, int from, String name) {
        int n = 0, depth = 1;
        for (int i = from; i < s.length(); ) {
            char c = s.charAt(i);
            if ((c == '§' || c == '&') && i + 1 < s.length() && isLegacy(s.charAt(i + 1))) {
                i += 2;
                continue;
            }
            if (c == '<') {
                int end = s.indexOf('>', i + 1);
                if (end > i + 1) {
                    Tag tag = parse(s.substring(i + 1, end));
                    if (tag != null) {
                        if (tag.name.equals(name)) {
                            if (tag.closing && --depth == 0) break;
                            if (!tag.closing) depth++;
                        }
                        i = end + 1;
                        continue;
                    }
                }
            }
            if (c == '\\' && i + 1 < s.length() && s.charAt(i + 1) == '<') i++;
            n++;
            i += Character.charCount(s.codePointAt(i));
        }
        return n;
    }

    private static boolean isLegacy(char c) {
        char n = Character.toLowerCase(c);
        return (n >= '0' && n <= '9') || (n >= 'a' && n <= 'f') || (n >= 'k' && n <= 'o') || n == 'r' || n == 'x';
    }

    private record Tag(String name, boolean closing, boolean reset, boolean dropped, Integer rgb, int[] gradient,
                       boolean rainbow, int deco) {}

    /** null when the text between '&lt;' and '&gt;' is not a tag this class knows (it then stays as text) */
    private static Tag parse(String body) {
        if (body.isEmpty()) return null;
        boolean closing = body.charAt(0) == '/';
        String b = closing ? body.substring(1) : body;
        String[] args = b.split(":", -1);
        String name = args[0].toLowerCase(Locale.ROOT);
        if (closing && name.isEmpty()) return new Tag("", true, false, false, null, null, false, 0);
        if (name.equals("reset")) return closing ? null : new Tag(name, false, true, false, null, null, false, 0);
        if (DROPPED.contains(name)) return new Tag(name, closing, false, true, null, null, false, 0);
        Character named = NAMED.get(name);
        if (named != null) return new Tag(name, closing, false, false, RGB["0123456789abcdef".indexOf(named)], null, false, 0);
        if (name.startsWith("#")) {
            Integer rgb = hex(name);
            return rgb == null ? null : new Tag(name, closing, false, false, rgb, null, false, 0);
        }
        Character deco = DECO.get(name);
        if (deco != null) return new Tag(name, closing, false, false, null, null, false, 1 << DECO_ORDER.indexOf(deco));
        switch (name) {
            case "color", "colour", "c" -> {
                if (closing) return new Tag(name, true, false, false, null, null, false, 0);
                Integer rgb = args.length > 1 ? colour(args[1]) : null;
                return rgb == null ? null : new Tag(name, false, false, false, rgb, null, false, 0);
            }
            case "gradient", "transition" -> {
                if (closing) return new Tag(name, true, false, false, null, null, false, 0);
                List<Integer> stops = new ArrayList<>();
                for (int k = 1; k < args.length; k++) {
                    Integer rgb = colour(args[k]);
                    if (rgb != null) stops.add(rgb);
                }
                if (stops.isEmpty()) stops.add(0xFFFFFF);
                if (stops.size() == 1 && name.equals("gradient")) stops.add(stops.get(0));
                if (name.equals("transition")) return new Tag(name, false, false, false, stops.get(0), null, false, 0);
                int[] arr = stops.stream().mapToInt(Integer::intValue).toArray();
                return new Tag(name, false, false, false, null, arr, false, 0);
            }
            case "rainbow" -> {
                return new Tag(name, closing, false, false, null, null, !closing, 0);
            }
            default -> {
                return null;
            }
        }
    }

    private static Integer colour(String arg) {
        String a = arg.trim().toLowerCase(Locale.ROOT);
        Character named = NAMED.get(a);
        if (named != null) return RGB["0123456789abcdef".indexOf(named)];
        return a.startsWith("#") ? hex(a) : null;
    }

    private static Integer hex(String s) {
        if (s.length() != 7) return null;
        try {
            return Integer.parseInt(s.substring(1), 16);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
