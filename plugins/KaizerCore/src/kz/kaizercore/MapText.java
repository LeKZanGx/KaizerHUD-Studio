package kz.kaizercore;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;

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

    private MapText() {}

    static Component text(HudMap.JavaPic pic, Key font) {
        int[][] g = pic.g();
        int rows = Math.min(ROWS, g.length), w = g[0].length;
        TextComponent.Builder out = Component.text().font(font).color(NamedTextColor.WHITE);
        StringBuilder run = new StringBuilder();
        int runColor = -1;
        for (int r = 0; r < rows; r++) {
            int c = 0;
            while (c < w) {
                int col = (g[r][c] >>> 24) == 0 ? -1 : g[r][c] & 0xFFFFFF;
                int end = c + 1;
                while (end < w && ((g[r][end] >>> 24) == 0 ? -1 : g[r][end] & 0xFFFFFF) == col) end++;
                if (col != runColor && run.length() > 0) flush(out, run, runColor);
                runColor = col;
                int len = end - c;
                if (col < 0) forward(run, len);
                else {
                    for (int i = 0; i < RUNS.length; i++) {
                        while (len >= RUNS[i]) {
                            run.append((char) (0xE000 + (RUNS.length - 1 - i) * ROWS + r)).append(BACK1);
                            len -= RUNS[i];
                        }
                    }
                }
                c = end;
            }
            if (r < rows - 1) {
                if (run.length() > 0) flush(out, run, runColor);
                runColor = -1;
                back(run, w);
            }
        }
        if (run.length() > 0) flush(out, run, runColor);
        // the arrow over the player's cell, then on to the right edge again
        int top = pic.pr() - ARROW_H / 2, left = pic.pc() - ARROW_H / 2;
        if (pic.dir() >= 0 && top >= 0 && top <= ROWS - ARROW_H && left >= 0 && left + ARROW_H <= w) {
            StringBuilder a = new StringBuilder();
            back(a, w - left);
            a.append((char) (0xE200 + top * 16 + (pic.dir() & 15))).append(BACK1);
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
        out.append(color < 0 ? Component.text(run.toString()) : Component.text(run.toString(), TextColor.color(color)));
        run.setLength(0);
    }
}
