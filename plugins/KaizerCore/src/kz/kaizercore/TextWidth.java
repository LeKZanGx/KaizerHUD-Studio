package kz.kaizercore;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.TextDecoration;

import java.util.ArrayList;
import java.util.List;

/**
 * Character advance widths (in GUI pixels, including the 1 px inter-glyph gap) measured from
 * Minecraft 26.2 vanilla ASCII + Unifont 17.0.01 Thai block.
 * Unsupported characters are replaced with '?' before rendering so pen math stays exact.
 */
final class TextWidth {
    private TextWidth() {}

    /** Prepared styled text component ready to place on a {@link DialogCanvas}. */
    record Prepared(Component component, double width, boolean hadUnsupported) {}

    /** ASCII 32..126 */
    private static final double[] ASCII = {
        4,2,4,6,6,6,6,2,4,4,4,6,2,6,2,6,
        6,6,6,6,6,6,6,6,6,6,2,2,5,6,5,6,
        7,6,6,6,6,6,6,6,6,4,6,6,6,6,6,6,
        6,6,6,6,6,6,6,6,6,6,6,4,6,4,6,6,
        3,6,6,6,6,6,5,6,6,2,6,5,3,6,6,6,
        6,6,6,6,4,6,6,6,6,6,6,4,2,4,7
    };

    /** Thai U+0E01..U+0E5B (0E3B..0E3E are unassigned = -1) */
    private static final double[] THAI = {
        4, 3.5, 4, 4, 4, 4, 3.5, 4, 4, 3.5, 4, 4.5, 4, 4, 4, 3.5,
        4, 4.5, 4.5, 4, 4, 4, 4, 3.5, 4, 3.5, 3.5, 4.5, 4.5, 4.5, 4.5, 4,
        4, 4, 3.5, 4, 4, 4, 3.5, 4, 4.5, 4.5, 4, 4.5, 4, 4.5, 3.5, 3,
        4, 3.5, 4, 4, 4, 4, 4, 2, 3, 2,
        -1, -1, -1, -1,
        4, 2,
        3.5, 4.5, 4, 4, 3.5, 4, 4, 1.5, 3.5, 4.5, 2.5, 3, 2, 3, 4, 4,
        4, 4, 4, 4, 4, 4, 4, 4.5, 4, 4.5, 8
    };

    /** Returns the advance width of {@code c}, or -1 if unsupported. */
    static double charWidth(char c, boolean bold) {
        if (c >= 32 && c <= 126) {
            return ASCII[c - 32] + (bold ? 1.0 : 0.0);
        }
        if (c >= 0x0E01 && c <= 0x0E5B) {
            double w = THAI[c - 0x0E01];
            return w < 0 ? -1 : w + (bold ? 0.5 : 0.0);
        }
        if (c == '\u00B7') return 2.0 + (bold ? 0.5 : 0.0);
        if (c == '\u2022') return 4.0 + (bold ? 0.5 : 0.0);
        if (c == '\u2013' || c == '\u2014') return 6.0 + (bold ? 0.5 : 0.0);
        return -1;
    }

    /** Replaces unsupported characters with '?' so rendered width matches {@link #measure}. */
    static String sanitize(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char clean = (c == '\r' || c == '\n' || c == '\t') ? ' ' : c;
            if (charWidth(clean, false) < 0) clean = '?';
            if (clean != c) {
                if (sb == null) {
                    sb = new StringBuilder(s.length());
                    sb.append(s, 0, i);
                }
                sb.append(clean);
            } else if (sb != null) {
                sb.append(clean);
            }
        }
        return sb == null ? s : sb.toString();
    }

    /** Measures the advance width of {@code s} (treating unsupported characters as '?'). */
    static double measure(String s, boolean bold) {
        if (s == null || s.isEmpty()) return 0;
        double total = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t') c = ' ';
            double w = charWidth(c, bold);
            total += w < 0 ? charWidth('?', bold) : w;
        }
        return total;
    }

    /** True when every character in the component tree is printable ASCII (32..126 or whitespace). */
    static boolean isAsciiOnly(Component c) {
        if (c == null) return true;
        if (c instanceof TextComponent tc) {
            String s = tc.content();
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                if (ch == '\r' || ch == '\n' || ch == '\t') continue;
                if (ch < 32 || ch > 126) return false;
            }
        }
        for (Component child : c.children()) {
            if (!isAsciiOnly(child)) return false;
        }
        return true;
    }

    /**
     * Sanitizes and measures an Adventure component tree (preserving colours and bold), optionally
     * applying {@code font} on the root and clamping advance to {@code maxWidth} (&le; 0 = unlimited).
     * When text exceeds {@code maxWidth} and space allows, appends {@code "..."} cleanly.
     */
    static Prepared prepare(Component root, Key font, double maxWidth) {
        if (root == null) return new Prepared(Component.empty(), 0, false);
        double[] width = {0};
        boolean[] hadBad = {false};
        boolean[] full = {false};
        Component out = walk(root, false, maxWidth, width, hadBad, full);
        if (full[0] && maxWidth >= 6.0) {
            // Re-run reserving 6 px for "..." (3 ASCII dots = 2 px each) so overflow ends with an ellipsis
            width[0] = 0;
            hadBad[0] = false;
            full[0] = false;
            Component trimmed = walk(root, false, maxWidth - 6.0, width, hadBad, full);
            out = Component.text().style(root.style()).append(trimmed).append(Component.text("...")).build();
            width[0] += 6.0;
        }
        if (font != null) out = out.font(font);
        return new Prepared(out, width[0], hadBad[0]);
    }

    private static Component walk(Component node, boolean parentBold, double maxWidth,
                                  double[] width, boolean[] hadBad, boolean[] full) {
        TextDecoration.State bs = node.decoration(TextDecoration.BOLD);
        boolean bold = bs == TextDecoration.State.TRUE || (parentBold && bs != TextDecoration.State.FALSE);

        String content = "";
        if (node instanceof TextComponent tc && !full[0]) {
            String raw = tc.content();
            if (!raw.isEmpty()) {
                StringBuilder sb = new StringBuilder(raw.length());
                for (int i = 0; i < raw.length(); i++) {
                    char ch = raw.charAt(i);
                    if (ch == '\r' || ch == '\n' || ch == '\t') ch = ' ';
                    double cw = charWidth(ch, bold);
                    if (cw < 0) {
                        ch = '?';
                        cw = charWidth('?', bold);
                        hadBad[0] = true;
                    }
                    if (maxWidth > 0 && width[0] + cw > maxWidth) {
                        full[0] = true;
                        break;
                    }
                    sb.append(ch);
                    width[0] += cw;
                }
                content = sb.toString();
            }
        }

        List<Component> origChildren = node.children();
        List<Component> newChildren = origChildren.isEmpty() ? List.of() : new ArrayList<>(origChildren.size());
        for (Component child : origChildren) {
            if (full[0]) break;
            newChildren.add(walk(child, bold, maxWidth, width, hadBad, full));
        }

        TextComponent.Builder b = Component.text().content(content).style(node.style());
        if (!newChildren.isEmpty()) b.append(newChildren);
        return b.build();
    }
}
