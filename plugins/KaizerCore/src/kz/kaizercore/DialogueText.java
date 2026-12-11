package kz.kaizercore;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.util.ArrayList;
import java.util.List;

/**
 * Rich text for Dialogue Studio lines, speaker names and choices.
 *
 * <p>Understands every colour format used across KaizerHUD Studio:
 * {@code &#RRGGBB}, {@code <#RRGGBB>}, LuxDialogues-style {@code #RRGGBB},
 * {@code &x&R&R&G&G&B&B} / {@code §x§R§R§G§G§B§B}, legacy {@code &0-&f}, {@code &r},
 * and the decorations {@code &l &o &n &m} ({@code &k} is ignored).</p>
 *
 * <ul>
 *   <li><b>Java:</b> text becomes per-run RGB components on the dialogue bitmap fonts.</li>
 *   <li><b>Bedrock:</b> text is converted with {@link BedrockHexConverter} (the same engine as
 *       chat / titles / holograms), so hex colours stay accurate instead of being rounded to the
 *       16 legacy colours.</li>
 * </ul>
 */
final class DialogueText {

    private DialogueText() {}

    static final int DEFAULT_RGB = -1;
    static final int BOLD = 1, ITALIC = 2, UNDERLINE = 4, STRIKE = 8;

    /** One visible character with its resolved colour ({@link #DEFAULT_RGB} = use the default colour). */
    record Glyph(char ch, int rgb, int deco) {}

    private static final int[] LEGACY_RGB = {
            0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF
    };

    /* ───────────── tokenizer ───────────── */

    /** Length of the formatting code starting at {@code i}, or 0 when {@code s[i]} is a visible char. */
    static int codeLen(String s, int i) {
        int len = s.length();
        char c = s.charAt(i);
        if ((c == '&' || c == '§') && i + 1 < len) {
            char n = s.charAt(i + 1);
            if ((n == 'x' || n == 'X') && i + 13 < len && spigotHex(s, i, c) >= 0) return 14;
            if (n == '#' && i + 7 < len && hex6(s, i + 2) >= 0) return 8;
            if ("0123456789abcdefklmnorABCDEFKLMNOR".indexOf(n) >= 0) return 2;
            return 0;
        }
        if (c == '<' && i + 8 < len && s.charAt(i + 1) == '#' && s.charAt(i + 8) == '>' && hex6(s, i + 2) >= 0) return 9;
        if (c == '#' && i + 6 < len && hex6(s, i + 1) >= 0) return 7;
        return 0;
    }

    /** Parses a line into coloured glyphs. Colours reset decorations, like vanilla Minecraft. */
    static List<Glyph> parse(String s) {
        List<Glyph> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        int rgb = DEFAULT_RGB;
        int deco = 0;
        int len = s.length();
        for (int i = 0; i < len; ) {
            int cl = codeLen(s, i);
            if (cl == 0) {
                out.add(new Glyph(s.charAt(i), rgb, deco));
                i++;
                continue;
            }
            char c = s.charAt(i);
            if (cl == 14) {
                rgb = spigotHex(s, i, c);
                deco = 0;
            } else if (cl == 8) {
                rgb = hex6(s, i + 2);
                deco = 0;
            } else if (cl == 9) {
                rgb = hex6(s, i + 2);
                deco = 0;
            } else if (cl == 7) {
                rgb = hex6(s, i + 1);
                deco = 0;
            } else {
                char k = Character.toLowerCase(s.charAt(i + 1));
                int legacy = "0123456789abcdef".indexOf(k);
                if (legacy >= 0) { rgb = LEGACY_RGB[legacy]; deco = 0; }
                else if (k == 'r') { rgb = DEFAULT_RGB; deco = 0; }
                else if (k == 'l') deco |= BOLD;
                else if (k == 'o') deco |= ITALIC;
                else if (k == 'n') deco |= UNDERLINE;
                else if (k == 'm') deco |= STRIKE;
                // &k (obfuscated) is ignored on purpose: it makes dialogue unreadable
            }
            i += cl;
        }
        return out;
    }

    static int visibleLength(String s) {
        if (s == null) return 0;
        int n = 0;
        for (int i = 0; i < s.length(); ) {
            int cl = codeLen(s, i);
            if (cl == 0) { n++; i++; } else i += cl;
        }
        return n;
    }

    /** First {@code maxVisible} visible characters, keeping every formatting code before them. */
    static String slice(String s, int maxVisible) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        int rem = maxVisible;
        for (int i = 0; i < s.length() && rem > 0; ) {
            int cl = codeLen(s, i);
            if (cl == 0) {
                sb.append(s.charAt(i));
                rem--;
                i++;
            } else {
                sb.append(s, i, i + cl);
                i += cl;
            }
        }
        return sb.toString();
    }

    static String strip(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            int cl = codeLen(s, i);
            if (cl == 0) { sb.append(s.charAt(i)); i++; } else i += cl;
        }
        return sb.toString();
    }

    /* ───────────── Java rendering ───────────── */

    static String plain(List<Glyph> glyphs) {
        StringBuilder sb = new StringBuilder(glyphs.size());
        for (Glyph g : glyphs) sb.append(g.ch());
        return sb.toString();
    }

    /** Pixel width on the default-metrics bitmap font; bold adds 1px per character. */
    static double width(List<Glyph> glyphs) {
        if (glyphs.isEmpty()) return 0;
        double w = 0;
        for (Glyph g : glyphs) {
            // one char at a time so a visible '&' / '§' is never read as a colour code
            w += Fonts.width(String.valueOf(g.ch())) + 1;
            if ((g.deco() & BOLD) != 0) w += 1;
        }
        return Math.max(0, w - 1);
    }

    /** Word-wraps already-sliced lines to {@code maxPx}, keeping each glyph's colour. */
    static List<List<Glyph>> wrap(List<String> rawLines, double maxPx, int maxLines) {
        List<List<Glyph>> out = new ArrayList<>();
        for (String raw : rawLines) {
            if (out.size() >= maxLines) break;
            List<Glyph> line = parse(raw);
            if (line.isEmpty()) { out.add(line); continue; }
            List<Glyph> cur = new ArrayList<>();
            int i = 0;
            while (i < line.size()) {
                // next word = optional leading space + non-space run
                int j = i;
                if (line.get(j).ch() == ' ') j++;
                while (j < line.size() && line.get(j).ch() != ' ') j++;
                List<Glyph> word = line.subList(i, j);
                List<Glyph> cand = new ArrayList<>(cur);
                cand.addAll(word);
                if (!cur.isEmpty() && width(cand) > maxPx) {
                    out.add(cur);
                    if (out.size() >= maxLines) return out;
                    cur = new ArrayList<>();
                    for (Glyph g : word) if (!(cur.isEmpty() && g.ch() == ' ')) cur.add(g);
                } else {
                    cur = cand;
                }
                // a single word wider than the line (e.g. "aaaaaaaa…") is broken between characters
                while (cur.size() > 1 && width(cur) > maxPx) {
                    int k = 1;
                    while (k < cur.size() && width(cur.subList(0, k + 1)) <= maxPx) k++;
                    out.add(new ArrayList<>(cur.subList(0, k)));
                    if (out.size() >= maxLines) return out;
                    cur = new ArrayList<>(cur.subList(k, cur.size()));
                }
                i = j;
            }
            if (!cur.isEmpty() && out.size() < maxLines) out.add(cur);
        }
        return out;
    }

    /** Trims glyphs to {@code maxPx}, adding ".." when cut. */
    static List<Glyph> trim(List<Glyph> glyphs, double maxPx) {
        if (width(glyphs) <= maxPx) return glyphs;
        List<Glyph> out = new ArrayList<>();
        for (Glyph g : glyphs) {
            List<Glyph> cand = new ArrayList<>(out);
            cand.add(g);
            cand.add(new Glyph('.', g.rgb(), 0));
            cand.add(new Glyph('.', g.rgb(), 0));
            if (width(cand) > maxPx) break;
            out.add(g);
        }
        int rgb = out.isEmpty() ? DEFAULT_RGB : out.get(out.size() - 1).rgb();
        out.add(new Glyph('.', rgb, 0));
        out.add(new Glyph('.', rgb, 0));
        return out;
    }

    /** Builds one component per colour run, all on {@code font}. */
    static Component component(List<Glyph> glyphs, TextColor defaultColor, Key font) {
        TextComponent.Builder b = Component.text();
        StringBuilder run = new StringBuilder();
        int runRgb = Integer.MIN_VALUE, runDeco = 0;
        for (Glyph g : glyphs) {
            if (run.length() > 0 && (g.rgb() != runRgb || g.deco() != runDeco)) {
                b.append(runComponent(run.toString(), runRgb, runDeco, defaultColor, font));
                run.setLength(0);
            }
            runRgb = g.rgb();
            runDeco = g.deco();
            run.append(g.ch());
        }
        if (run.length() > 0) b.append(runComponent(run.toString(), runRgb, runDeco, defaultColor, font));
        return b.build();
    }

    private static Component runComponent(String text, int rgb, int deco, TextColor def, Key font) {
        Style.Builder st = Style.style().color(rgb == DEFAULT_RGB ? def : TextColor.color(rgb)).font(font);
        st.decoration(TextDecoration.BOLD, (deco & BOLD) != 0);
        st.decoration(TextDecoration.ITALIC, (deco & ITALIC) != 0);
        st.decoration(TextDecoration.UNDERLINED, (deco & UNDERLINE) != 0);
        st.decoration(TextDecoration.STRIKETHROUGH, (deco & STRIKE) != 0);
        return Component.text(text, st.build());
    }

    /** Glyphs → shortest code string ({@code &#RRGGBB}, {@code &l &o &n &m}, {@code &r}); inverse of {@link #parse}. */
    static String serialize(List<Glyph> glyphs) {
        StringBuilder out = new StringBuilder(glyphs.size() + 16);
        int rgb = DEFAULT_RGB, deco = 0;
        for (Glyph g : glyphs) {
            if (g.rgb() != rgb || (deco & ~g.deco()) != 0) {
                out.append(g.rgb() == DEFAULT_RGB ? "&r" : "&#" + String.format("%06x", g.rgb() & 0xFFFFFF));
                rgb = g.rgb();
                deco = 0;
            }
            int add = g.deco() & ~deco;
            if ((add & BOLD) != 0) out.append("&l");
            if ((add & ITALIC) != 0) out.append("&o");
            if ((add & UNDERLINE) != 0) out.append("&n");
            if ((add & STRIKE) != 0) out.append("&m");
            deco = g.deco();
            out.append(g.ch());
        }
        return out.toString();
    }

    /**
     * Splits text that does not fit the dialogue box into parts of {@code linesPerPart} already-wrapped
     * lines (colours kept). Players click to continue from one part to the next.
     */
    static List<List<String>> paginate(List<String> rawLines, double maxPx, int linesPerPart) {
        List<List<Glyph>> wrapped = wrap(rawLines, maxPx, Integer.MAX_VALUE);
        List<List<String>> parts = new ArrayList<>();
        for (int i = 0; i < wrapped.size(); i += linesPerPart) {
            List<String> part = new ArrayList<>();
            for (List<Glyph> line : wrapped.subList(i, Math.min(wrapped.size(), i + linesPerPart))) part.add(serialize(line));
            parts.add(part);
        }
        if (parts.isEmpty()) parts.add(new ArrayList<>(List.of("")));
        return parts;
    }

    /* ───────────── Bedrock rendering ───────────── */

    /**
     * Converts a line to a §-coded Bedrock string. Uses BedrockHex when it is running (accurate RGB);
     * otherwise rounds each hex colour to the nearest of the 16 legacy colours.
     */
    static String bedrock(KaizerCorePlugin plugin, String s, String defaultHex) {
        String normalized = toSection(s, parseHexString(defaultHex));
        BedrockHex hx = plugin.bedrockHex();
        if (hx != null && hx.enabled()) {
            try {
                BedrockHexConverter.ConvertResult res = hx.converter().convert(Component.text(normalized));
                if (res.changed() && res.component() != null) {
                    if (res.component() instanceof TextComponent tc && tc.children().isEmpty()) return tc.content();
                    return LegacyComponentSerializer.legacySection().serialize(res.component());
                }
            } catch (Throwable ignored) {
                // fall back to the legacy approximation below
            }
        }
        return approximate(normalized);
    }

    /** Every format → {@code §x§R§R§G§G§B§B} for hex and {@code §c} for legacy, with a leading default colour. */
    private static String toSection(String s, int defaultRgb) {
        StringBuilder sb = new StringBuilder();
        if (defaultRgb >= 0) appendSectionHex(sb, defaultRgb);
        if (s == null) return sb.toString();
        for (int i = 0; i < s.length(); ) {
            int cl = codeLen(s, i);
            if (cl == 0) { sb.append(s.charAt(i)); i++; continue; }
            char c = s.charAt(i);
            if (cl == 14) appendSectionHex(sb, spigotHex(s, i, c));
            else if (cl == 8 || cl == 9) appendSectionHex(sb, hex6(s, i + 2));
            else if (cl == 7) appendSectionHex(sb, hex6(s, i + 1));
            else {
                char k = Character.toLowerCase(s.charAt(i + 1));
                if (k == 'r' && defaultRgb >= 0) { sb.append("§r"); appendSectionHex(sb, defaultRgb); }
                else if (k != 'k') sb.append('§').append(k);
            }
            i += cl;
        }
        return sb.toString();
    }

    private static void appendSectionHex(StringBuilder sb, int rgb) {
        String hex = String.format("%06x", rgb & 0xFFFFFF);
        sb.append("§x");
        for (int k = 0; k < 6; k++) sb.append('§').append(hex.charAt(k));
    }

    /** §x§R§R§G§G§B§B → nearest §0-§f, used only when BedrockHex is unavailable. */
    private static String approximate(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ) {
            if (s.charAt(i) == '§' && i + 13 < s.length() && (s.charAt(i + 1) == 'x' || s.charAt(i + 1) == 'X')) {
                int rgb = spigotHex(s, i, '§');
                if (rgb >= 0) {
                    sb.append('§').append("0123456789abcdef".charAt(nearestLegacy(rgb)));
                    i += 14;
                    continue;
                }
            }
            sb.append(s.charAt(i));
            i++;
        }
        return sb.toString();
    }

    static int nearestLegacy(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        int best = 15;
        long bestD = Long.MAX_VALUE;
        for (int k = 0; k < 16; k++) {
            int c = LEGACY_RGB[k];
            long dr = r - ((c >> 16) & 0xFF), dg = g - ((c >> 8) & 0xFF), db = b - (c & 0xFF);
            long d = 2 * dr * dr + 4 * dg * dg + 3 * db * db;
            if (d < bestD) { bestD = d; best = k; }
        }
        return best;
    }

    /* ───────────── hex helpers ───────────── */

    static int parseHexString(String hex) {
        if (hex == null) return -1;
        String h = hex.trim();
        if (h.startsWith("#")) h = h.substring(1);
        if (h.length() != 6) return -1;
        return hex6(h, 0);
    }

    private static int hex6(String s, int start) {
        if (start + 6 > s.length()) return -1;
        int rgb = 0;
        for (int n = 0; n < 6; n++) {
            int d = Character.digit(s.charAt(start + n), 16);
            if (d < 0) return -1;
            rgb = (rgb << 4) | d;
        }
        return rgb;
    }

    private static int spigotHex(String s, int start, char prefix) {
        if (start + 14 > s.length()) return -1;
        int rgb = 0;
        for (int n = 0; n < 6; n++) {
            int p = start + 2 + n * 2;
            if (s.charAt(p) != prefix) return -1;
            int d = Character.digit(s.charAt(p + 1), 16);
            if (d < 0) return -1;
            rgb = (rgb << 4) | d;
        }
        return rgb;
    }
}
