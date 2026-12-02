package kz.kaizercore;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A Java menu map as text in the map font GUI Studio exports (gs_export.js MAP_FONT, same code points):
 * <ul>
 *   <li>row r, a run of w pixels (w = 1, 2, 4, 8 → i = 0..3): U+E000 + i * 64 + r, then -1 (a glyph moves on one
 *       px more than it is wide);</li>
 *   <li>spaces: U+E100 -1, U+E101 -8, U+E102 -16, U+E103 +1, U+E104 +8, U+E105 -32;</li>
 *   <li>the player arrow, 7 rows tall with its top on row t (0..57), turned d (0..15, a = north, clockwise):
 *       U+E200 + t * 16 + d — drawn last, so it lies on the map.</li>
 * </ul>
 * The text ends where the picture's right edge is, so the display centres the picture.
 */
final class MapText {

    static final int ROWS = 64;
    static final int ARROW_H = 7;
    private static final int[] RUNS = {8, 4, 2, 1};
    private static final char BACK1 = '', BACK8 = '', BACK16 = '', FWD1 = '', FWD8 = '', BACK32 = '';
    private static final Map<Integer, TextColor> COLOR_CACHE = new ConcurrentHashMap<>();

    private MapText() {}

    static Component text(HudMap.JavaPic pic, Key font) {
        int[][] g = pic.g();
        int rows = Math.min(ROWS, g.length), w = g[0].length;
        return build(g, 0, 0, rows, w, pic.dir(), pic.pr(), pic.pc(), font);
    }

    /** Zero-copy tile builder reading a {@code tc x tc} slice directly from the full map grid {@code g}. */
    static Component textTile(int[][] g, int rowOff, int colOff, int tc, Key font) {
        int rows = Math.min(ROWS, Math.min(tc, g.length - rowOff));
        int w = rows > 0 ? Math.min(tc, g[rowOff].length - colOff) : 0;
        if (rows <= 0 || w <= 0) return Component.empty();
        return build(g, rowOff, colOff, rows, w, -1, 0, 0, font);
    }

    private static Component build(int[][] g, int rowOff, int colOff, int rows, int w, int dir, int pr, int pc, Key font) {
        TextComponent.Builder out = Component.text().font(font).color(NamedTextColor.WHITE);
        StringBuilder run = new StringBuilder(Math.max(64, rows * w));
        int runColor = -1;
        for (int r = 0; r < rows; r++) {
            int[] rowArr = g[rowOff + r];
            int c = 0;
            while (c < w) {
                int argb = rowArr[colOff + c];
                int col = (argb >>> 24) == 0 ? -1 : argb & 0xFFFFFF;
                int end = c + 1;
                while (end < w) {
                    int a2 = rowArr[colOff + end];
                    int col2 = (a2 >>> 24) == 0 ? -1 : a2 & 0xFFFFFF;
                    if (col2 != col) break;
                    end++;
                }
                int len = end - c;
                if (col < 0) {
                    // Space glyphs render no pixels, so their text colour is invisible: keep in the active run
                    // instead of splitting into extra Adventure/NBT Component nodes.
                    forward(run, len);
                } else {
                    if (col != runColor && run.length() > 0) flush(out, run, runColor);
                    runColor = col;
                    for (int i = 0; i < RUNS.length; i++) {
                        int step = RUNS[i];
                        if (len >= step) {
                            char glyph = (char) (0xE000 + (RUNS.length - 1 - i) * ROWS + r);
                            while (len >= step) {
                                run.append(glyph).append(BACK1);
                                len -= step;
                            }
                        }
                    }
                }
                c = end;
            }
            if (r < rows - 1) {
                // Row rewind uses space glyphs only: append directly to the current run to avoid an extra
                // Component child per row (cuts NBT serialization size by ~30-50%).
                back(run, w);
            }
        }
        if (run.length() > 0) flush(out, run, runColor);
        // the arrow over the player's cell, then on to the right edge again
        int top = pr - ARROW_H / 2, left = pc - ARROW_H / 2;
        if (dir >= 0 && top >= 0 && top <= ROWS - ARROW_H && left >= 0 && left + ARROW_H <= w) {
            StringBuilder a = new StringBuilder(32);
            back(a, w - left);
            a.append((char) (0xE200 + top * 16 + (dir & 15))).append(BACK1);
            forward(a, w - (left + ARROW_H));
            out.append(Component.text(a.toString()));
        }
        return out.build();
    }

    /** the player arrow alone (top row 0 of its display), turned d of 16 */
    static Component arrow(int d, Key font) {
        return Component.text(String.valueOf((char) (0xE200 + (d & 15))) + BACK1).font(font).color(NamedTextColor.WHITE);
    }

    private static void back(StringBuilder sb, int n) {
        while (n >= 32) { sb.append(BACK32); n -= 32; }
        while (n >= 16) { sb.append(BACK16); n -= 16; }
        while (n >= 8) { sb.append(BACK8); n -= 8; }
        while (n-- > 0) sb.append(BACK1);
    }

    private static void forward(StringBuilder sb, int n) {
        while (n >= 8) { sb.append(FWD8); n -= 8; }
        while (n-- > 0) sb.append(FWD1);
    }

    private static void flush(TextComponent.Builder out, StringBuilder run, int color) {
        out.append(color < 0
                ? Component.text(run.toString())
                : Component.text(run.toString(), COLOR_CACHE.computeIfAbsent(color, TextColor::color)));
        run.setLength(0);
    }
}
