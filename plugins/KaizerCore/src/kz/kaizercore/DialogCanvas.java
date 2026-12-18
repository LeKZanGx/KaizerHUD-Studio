package kz.kaizercore;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextColor;

import java.util.function.IntFunction;

/**
 * Builds the single text component a "real mouse" menu is made of: pictures, live text, invisible click zones.
 * Kept free of Paper Dialog API imports so {@link #available()} can safely probe on older servers (e.g. 1.21.4).
 */
final class DialogCanvas {
    static final int ROW = 9;

    private final int width, lines;
    private final Key spaceFont;
    private final TextComponent.Builder[] rows;
    private final double[] pen;        // how far each line has been written
    private final int[][] owner;       // click zones: element index + 1, 0 = none

    private static volatile boolean checked;
    private static volatile boolean supported;

    /** True when the server has Paper's Dialog API and PlayerCustomClickEvent (1.21.6+). */
    static boolean available() {
        if (checked) return supported;
        boolean ok = false;
        try {
            Class.forName("io.papermc.paper.dialog.Dialog");
            Class.forName("io.papermc.paper.event.player.PlayerCustomClickEvent");
            ok = true;
        } catch (Throwable ignored) {}
        supported = ok;
        checked = true;
        return ok;
    }

    DialogCanvas(int width, int lines, Key spaceFont) {
        this.width = width;
        this.lines = lines;
        this.spaceFont = spaceFont;
        this.rows = new TextComponent.Builder[lines];
        for (int i = 0; i < lines; i++) rows[i] = Component.text();
        this.pen = new double[lines];
        this.owner = new int[lines][width];
    }

    /** A picture: always on line 0, its font already puts it at the right height. */
    void picture(int x, int w, String glyph, Key font) {
        put(0, x, Component.text(glyph, NamedTextColor.WHITE).font(font).shadowColor(ShadowColor.none()), w + 1);
    }

    /** A tinted picture pixel (used for 8x8 Player Heads on Real mouse pages). */
    void pictureColored(int x, int w, String glyph, Key font, TextColor color) {
        put(0, x, Component.text(glyph, color == null ? NamedTextColor.WHITE : color).font(font).shadowColor(ShadowColor.none()), w + 1);
    }

    /** Live text (or an inline glyph) on a specific row whose advance is already known. */
    void text(int line, double x, Component c, double advance) {
        if (line >= 0 && line < lines) put(line, x, c, advance);
    }

    private void put(int line, double x, Component c, double advance) {
        rows[line].append(move(x - pen[line])).append(c);
        pen[line] = x + advance;
    }

    void zone(int index, int x, int y, int w, int h) {
        int best = -1, bestOverlap = 0;
        boolean any = false;
        for (int l = 0; l < lines; l++) {
            int over = Math.min(y + h, (l + 1) * ROW) - Math.max(y, l * ROW);
            if (over > bestOverlap) {
                bestOverlap = over;
                best = l;
            }
            if (over >= 5) {
                fill(l, x, w, index + 1);
                any = true;
            }
        }
        if (!any && best >= 0) fill(best, x, w, index + 1);
    }

    private void fill(int line, int x, int w, int v) {
        int from = Math.max(0, x);
        int to = Math.min(width, x + w);
        for (int i = from; i < to; i++) owner[line][i] = v;
    }

    Component build(IntFunction<ClickEvent> click, IntFunction<Component> tooltip) {
        TextComponent.Builder out = Component.text();
        for (int l = 0; l < lines; l++) {
            if (l > 0) out.append(Component.newline());
            out.append(mark());
            rows[l].append(move(0 - pen[l]));
            for (int x = 0; x < width; ) {
                int o = owner[l][x], s = x;
                while (x < width && owner[l][x] == o) x++;
                Component run = Component.text(space(x - s)).font(spaceFont);
                if (o > 0) {
                    run = run.clickEvent(click.apply(o - 1));
                    Component tip = tooltip.apply(o - 1);
                    if (tip != null) run = run.hoverEvent(HoverEvent.showText(tip));
                }
                rows[l].append(run);
            }
            out.append(rows[l].build()).append(mark());
        }
        return out.build();
    }

    /** A nearly invisible glyph at both ends of a line: gives lines made of spaces only something the game can measure. */
    private Component mark() {
        return Component.text("\uE130", NamedTextColor.WHITE).font(spaceFont).shadowColor(ShadowColor.none());
    }

    private Component move(double d) {
        return d == 0 ? Component.empty() : Component.text(space(d)).font(spaceFont);
    }

    /** Characters of the space font that move the pen by d (whole or half pixels). */
    static String space(double d) {
        StringBuilder b = new StringBuilder();
        d = Math.rint(d * 2) / 2;
        if (d != Math.rint(d)) {
            b.append('\uE120');
            d -= 0.5;
        }
        int n = (int) Math.abs(d);
        char base = d < 0 ? '\uE110' : '\uE100';
        for (int i = 9; i >= 0; i--) {
            while (n >= (1 << i)) {
                b.append((char) (base + i));
                n -= 1 << i;
            }
        }
        return b.toString();
    }
}
