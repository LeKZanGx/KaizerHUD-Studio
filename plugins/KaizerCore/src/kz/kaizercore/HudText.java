package kz.kaizercore;

/**
 * Lays out the HUD data string: every section is padded or cut to an exact raw length, so it starts where the
 * HUD pack's slices expect it. (From KaizerMultiBar's TextFormatter.)
 */
final class HudText {

    private HudText() {}

    /** Length unit of every pad-length (must match how the HUD pack slices the title) */
    enum LengthUnit {
        /** UTF-8 bytes: what Bedrock's {@code '%.Ns'} counts */
        BYTES,
        /** Unicode code points */
        CHARS;

        static LengthUnit parse(String value) {
            return value != null && value.trim().equalsIgnoreCase("chars") ? CHARS : BYTES;
        }
    }

    /** Pads or cuts {@code s} to exactly {@code n} raw units (colour codes included), filling with '&amp;' */
    static String padRight(String s, int n, LengthUnit unit) {
        if (s == null) s = "";
        int len = rawLength(s, unit);
        if (len > n) return truncateRaw(s, n, unit);
        StringBuilder sb = new StringBuilder(s);
        for (; len < n; len++) sb.append('&');
        return sb.toString();
    }

    /** Raw length of {@code s} in {@code unit}, counting '§' codes like any other character */
    static int rawLength(String s, LengthUnit unit) {
        if (s == null || s.isEmpty()) return 0;
        if (unit == LengthUnit.CHARS) return s.codePointCount(0, s.length());
        int bytes = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            bytes += utf8Length(cp);
            i += Character.charCount(cp);
        }
        return bytes;
    }

    /**
     * Cuts {@code s} to at most {@code max} raw units, without splitting a character and without leaving a '§'
     * whose code character was cut off. Pads the rest with '&amp;'.
     */
    static String truncateRaw(String s, int max, LengthUnit unit) {
        StringBuilder out = new StringBuilder();
        int used = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            int step = Character.charCount(cp);
            int size = unit == LengthUnit.CHARS ? 1 : utf8Length(cp);
            if (cp == '§' && i + step < s.length()) {
                int code = s.codePointAt(i + step);
                int pair = size + (unit == LengthUnit.CHARS ? 1 : utf8Length(code));
                if (used + pair > max) break;
                out.appendCodePoint(cp).appendCodePoint(code);
                used += pair;
                i += step + Character.charCount(code);
                continue;
            }
            if (used + size > max) break;
            out.appendCodePoint(cp);
            used += size;
            i += step;
        }
        for (; used < max; used++) out.append('&');
        return out.toString();
    }

    private static int utf8Length(int cp) {
        if (cp < 0x80) return 1;
        if (cp < 0x800) return 2;
        if (cp < 0x10000) return 3;
        return 4;
    }

    /** '&amp;' colour codes and the HUD's invisible markers (&amp;z &amp;y &amp;w &amp;v) to '§' codes */
    static String format(String text) {
        if (text == null || text.isEmpty()) return "";
        // MiniMessage tags from placeholder values (LuckPerms prefix "<gray>[Member]") before the '&' codes
        text = Texts.bedrock(text);
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '&' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (isInvisibleMarkerCode(next) || isLegacyColorCode(next)) {
                    result.append('§').append(Character.toLowerCase(next));
                    i++;
                    continue;
                }
            }
            result.append(c);
        }
        return result.toString();
    }

    static boolean isLegacyColorCode(char code) {
        char n = Character.toLowerCase(code);
        return (n >= '0' && n <= '9') || (n >= 'a' && n <= 'f')
                || (n >= 'k' && n <= 'o') || n == 'r' || n == 'x';
    }

    static boolean isInvisibleMarkerCode(char code) {
        char n = Character.toLowerCase(code);
        return n == 'z' || n == 'y' || n == 'w' || n == 'v';
    }
}
