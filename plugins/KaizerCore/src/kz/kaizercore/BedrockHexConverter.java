package kz.kaizercore;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.TranslationArgument;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

import java.util.ArrayList;
import java.util.List;

/**
 * Converts Adventure Component trees and embedded Birdflop hex formats
 * ({@code §x§R§R§G§G§B§B}, {@code &x&R&R&G&G&B&B}, {@code &#RRGGBB}) into Bedrock-compatible
 * components using {@link BedrockHexEngine}.
 *
 * <p>Compatible with both Adventure 4 (Paper 1.21.x) and Adventure 5 (Paper 26.x).
 * Non-hex text and Private Use Area ({@code E000-F8FF}) emojis/GUIs are left untouched.</p>
 */
final class BedrockHexConverter {

    private final BedrockHexEngine engine;
    private volatile boolean parseLegacySectionHex = true;
    private volatile boolean parseAmpersandHex = true;

    BedrockHexConverter(BedrockHexEngine engine) {
        this.engine = engine;
    }

    void setParseOptions(boolean parseLegacySectionHex, boolean parseAmpersandHex) {
        this.parseLegacySectionHex = parseLegacySectionHex;
        this.parseAmpersandHex = parseAmpersandHex;
    }

    record ConvertResult(Component component, boolean changed) {}

    /** Bedrock native DebugText (TEXT_DISPLAY hologram) truncates any single line past 128 UTF-8 bytes; keep 4B safety margin. */
    private static final int MAX_DEBUG_TEXT_LINE_BYTES = 124;

    private static final double[] GLYPH_PENALTIES = {0.0008, 0.0025, 0.008, 0.025, 0.08, 0.30, 1.0e6};
    private static final double[] GLYPH_NOBOLD_PENALTIES = {0.0025, 0.015, 0.08, 1.0e6};
    private static final double[] PLAIN_PENALTIES = {0.0, 0.002, 0.01, 0.05, 0.25, 1.0e6};

    ConvertResult convert(Component root) {
        if (root == null) return new ConvertResult(null, false);
        // Fast flat run-coalesced path for pure text trees (Holograms, TextDisplays, Scoreboards,
        // Actionbars, Titles, Item Names/Lore): eliminates redundant §r§f§l prefixes between
        // MiniMessage per-character gradient children, cutting Bedrock UTF-8 length by 2-3x and
        // preventing Bedrock DebugText per-line truncation!
        if (canFlatten(root) && containsHexInTree(root, Style.empty())) {
            StringBuilder out = new StringBuilder(64);
            FlatState state = new FlatState();
            flattenWalk(root, Style.empty(), out, state);
            return new ConvertResult(Component.text(out.toString()), true);
        }
        return walk(root, Style.empty());
    }

    /**
     * Converts a {@code TEXT_DISPLAY} hologram Component while strictly respecting Bedrock's native
     * 128-byte per-line {@code DebugText} limit so long gradient/bold lines never get truncated.
     */
    ConvertResult convertForDebugText(Component root) {
        if (root == null) return new ConvertResult(null, false);
        if (!canFlatten(root) || !containsHexInTree(root, Style.empty())) {
            return walk(root, Style.empty());
        }
        List<List<FlatAtom>> lines = new ArrayList<>();
        lines.add(new ArrayList<>());
        collectAtoms(root, Style.empty(), lines);

        StringBuilder out = new StringBuilder(128);
        FlatState state = new FlatState();
        BedrockHexEngine.Mode mode = engine.getMode();
        boolean glyphsAllowed = (mode == BedrockHexEngine.Mode.HYBRID_GLYPH);

        for (int li = 0; li < lines.size(); li++) {
            if (li > 0) out.append('\n');
            List<FlatAtom> line = lines.get(li);

            // Stage 0: full quality (69 base colors × 26 tints + bold)
            FlatState trialState = state.copy();
            String bestLine = encodeLine(line, trialState, glyphsAllowed, true, 0.0);
            FlatState bestEndState = trialState;
            int bestBytes = utf8Length(bestLine);

            // Stage 1: tint-sticky glyphs (keeps full 69-color OKLab + bold while eliminating ping-pong tint switches)
            if (bestBytes > MAX_DEBUG_TEXT_LINE_BYTES && glyphsAllowed) {
                for (double pen : GLYPH_PENALTIES) {
                    FlatState s = state.copy();
                    String cand = encodeLine(line, s, true, true, pen);
                    int b = utf8Length(cand);
                    if (b < bestBytes) { bestLine = cand; bestEndState = s; bestBytes = b; }
                    if (bestBytes <= MAX_DEBUG_TEXT_LINE_BYTES) break;
                }
            }
            // Stage 2: drop §l re-emission on ultra-dense glyph lines while keeping 69-color OKLab glyphs
            if (bestBytes > MAX_DEBUG_TEXT_LINE_BYTES && glyphsAllowed) {
                for (double pen : GLYPH_NOBOLD_PENALTIES) {
                    FlatState s = state.copy();
                    String cand = encodeLine(line, s, true, false, pen);
                    int b = utf8Length(cand);
                    if (b < bestBytes) { bestLine = cand; bestEndState = s; bestBytes = b; }
                    if (bestBytes <= MAX_DEBUG_TEXT_LINE_BYTES) break;
                }
            }
            // Stage 3: 1-byte plain chars + 26 Bedrock tints (for 42+ char lines where 3-byte glyphs physically cannot fit)
            if (bestBytes > MAX_DEBUG_TEXT_LINE_BYTES) {
                for (double pen : PLAIN_PENALTIES) {
                    FlatState s = state.copy();
                    String cand = encodeLine(line, s, false, true, pen);
                    int b = utf8Length(cand);
                    if (b < bestBytes) { bestLine = cand; bestEndState = s; bestBytes = b; }
                    if (bestBytes <= MAX_DEBUG_TEXT_LINE_BYTES) break;
                }
            }
            // Stage 4: plain chars without bold + max sticky
            if (bestBytes > MAX_DEBUG_TEXT_LINE_BYTES) {
                FlatState s = state.copy();
                String cand = encodeLine(line, s, false, false, 1.0e6);
                int b = utf8Length(cand);
                if (b < bestBytes) { bestLine = cand; bestEndState = s; bestBytes = b; }
            }

            out.append(bestLine);
            state = bestEndState;
        }
        return new ConvertResult(Component.text(out.toString()), true);
    }

    private record FlatAtom(char ch, int rgb, char named, boolean bold, boolean italic, boolean obf) {}

    private void collectAtoms(Component comp, Style inheritedStyle, List<List<FlatAtom>> lines) {
        Style effective = comp.style().merge(inheritedStyle, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        if (comp instanceof TextComponent tc) {
            String content = tc.content();
            if (!content.isEmpty()) {
                TextColor tcColor = effective.color();
                int activeRgb = (tcColor != null && !(tcColor instanceof NamedTextColor)) ? tcColor.value() : -1;
                char activeNamed = (tcColor instanceof NamedTextColor n) ? legacyCodeForNamed(n) : 0;
                boolean curBold = effective.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE;
                boolean curItalic = effective.decoration(TextDecoration.ITALIC) == TextDecoration.State.TRUE;
                boolean curObf = effective.decoration(TextDecoration.OBFUSCATED) == TextDecoration.State.TRUE;

                int len = content.length();
                int i = 0;
                while (i < len) {
                    char c = content.charAt(i);
                    if (parseLegacySectionHex && c == '§' && i + 13 < len
                            && (content.charAt(i + 1) == 'x' || content.charAt(i + 1) == 'X')) {
                        int parsed = parseSpigotHex(content, i, '§');
                        if (parsed >= 0) { activeRgb = parsed; activeNamed = 0; i += 14; continue; }
                    }
                    if (parseAmpersandHex && c == '&' && i + 13 < len
                            && (content.charAt(i + 1) == 'x' || content.charAt(i + 1) == 'X')) {
                        int parsed = parseSpigotHex(content, i, '&');
                        if (parsed >= 0) { activeRgb = parsed; activeNamed = 0; i += 14; continue; }
                    }
                    if (parseAmpersandHex && c == '&' && i + 7 < len && content.charAt(i + 1) == '#') {
                        int parsed = parseSixHex(content, i + 2);
                        if (parsed >= 0) { activeRgb = parsed; activeNamed = 0; i += 8; continue; }
                    }
                    if ((c == '§' || (parseAmpersandHex && c == '&')) && i + 1 < len) {
                        char code = Character.toLowerCase(content.charAt(i + 1));
                        if (isStandardLegacyColorOrReset(code)) {
                            activeRgb = -1;
                            activeNamed = (code == 'r') ? 'f' : code;
                            if (code == 'r') { curBold = false; curItalic = false; curObf = false; }
                            i += 2;
                            continue;
                        } else if (code == 'l') { curBold = true; i += 2; continue; }
                        else if (code == 'o') { curItalic = true; i += 2; continue; }
                        else if (code == 'k') { curObf = true; i += 2; continue; }
                        else if (code == 'n' || code == 'm') { i += 2; continue; }
                    }
                    if (c == '\n') {
                        lines.add(new ArrayList<>());
                        i++;
                        continue;
                    }
                    lines.get(lines.size() - 1).add(new FlatAtom(c, activeRgb, activeNamed, curBold, curItalic, curObf));
                    i++;
                }
            }
        }
        for (Component child : comp.children()) {
            collectAtoms(child, effective, lines);
        }
    }

    private String encodeLine(List<FlatAtom> atoms, FlatState state, boolean useGlyphs, boolean allowBold, double switchPenalty) {
        StringBuilder sb = new StringBuilder(atoms.size() * 4);
        boolean firstRgbOfLine = true;
        for (FlatAtom a : atoms) {
            char c = a.ch();
            boolean wantBold = allowBold && a.bold();
            if (c == ' ' || c == '\u00A0') {
                if (state.bold != wantBold || state.italic != a.italic() || state.obf != a.obf()) {
                    state.transition(sb, state.color != 0 ? state.color : a.named(), wantBold, a.italic(), a.obf());
                }
                sb.append(c);
                continue;
            }
            if (a.rgb() < 0 || BedrockHexEngine.isPrivateUseChar(c)) {
                state.transition(sb, a.named(), wantBold, a.italic(), a.obf());
                sb.append(c);
                continue;
            }
            char stickyTint = firstRgbOfLine ? 0 : state.color;
            firstRgbOfLine = false;
            char tintCode;
            char outChar;
            if (useGlyphs && engine.isMappable(c)) {
                BedrockHexEngine.MatchResult match = engine.matchGlyphForCharSticky(a.rgb(), c, stickyTint, switchPenalty);
                tintCode = match.tint().code();
                outChar = engine.toColoredGlyphChar(c, match.baseIndex());
            } else {
                BedrockHexEngine.MatchResult match = engine.matchPlainSticky(a.rgb(), stickyTint, switchPenalty);
                tintCode = match.tint().code();
                outChar = c;
            }
            state.transition(sb, tintCode, wantBold, a.italic(), a.obf());
            sb.append(outChar);
        }
        return sb.toString();
    }

    private static int utf8Length(CharSequence s) {
        int bytes = 0;
        for (int i = 0, n = s.length(); i < n; i++) {
            char c = s.charAt(i);
            if (c < 0x80) bytes += 1;
            else if (c < 0x800) bytes += 2;
            else if (Character.isHighSurrogate(c) && i + 1 < n && Character.isLowSurrogate(s.charAt(i + 1))) {
                bytes += 4;
                i++;
            } else bytes += 3;
        }
        return bytes;
    }

    private boolean canFlatten(Component comp) {
        if (!(comp instanceof TextComponent)) return false;
        Style s = comp.style();
        if (s.clickEvent() != null || s.hoverEvent() != null || s.insertion() != null || s.font() != null) {
            return false;
        }
        for (Component child : comp.children()) {
            if (!canFlatten(child)) return false;
        }
        return true;
    }

    private boolean containsHexInTree(Component comp, Style inheritedStyle) {
        Style effective = comp.style().merge(inheritedStyle, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        if (comp instanceof TextComponent tc) {
            String content = tc.content();
            if (!content.isEmpty()) {
                TextColor c = effective.color();
                if (c != null && !(c instanceof NamedTextColor)) return true;
                if (containsEmbeddedHex(content)) return true;
            }
        }
        for (Component child : comp.children()) {
            if (containsHexInTree(child, effective)) return true;
        }
        return false;
    }

    private static final class FlatState {
        char color = 0; // 0 = unset/white, '0'..'f', 'g'..'v'
        boolean bold;
        boolean italic;
        boolean obf;

        void resetLine() {
            color = 0;
            bold = false;
            italic = false;
            obf = false;
        }

        FlatState copy() {
            FlatState c = new FlatState();
            c.color = this.color;
            c.bold = this.bold;
            c.italic = this.italic;
            c.obf = this.obf;
            return c;
        }

        void transition(StringBuilder out, char targetColor, boolean wantBold, boolean wantItalic, boolean wantObf) {
            boolean needReset = (bold && !wantBold) || (italic && !wantItalic) || (obf && !wantObf);
            if (needReset) {
                out.append("§r");
                color = 'f';
                bold = false;
                italic = false;
                obf = false;
            }
            char effectiveTarget = (targetColor == 0) ? 'f' : targetColor;
            if (effectiveTarget != color) {
                if (effectiveTarget == 'f') {
                    // Use §r instead of §f when returning to white so Geyser's TextDisplay
                    // convertNoColorMessage (which strips "§f") never loses white resets.
                    if (color != 0) {
                        out.append("§r");
                        bold = false;
                        italic = false;
                        obf = false;
                    }
                    color = 'f';
                } else {
                    out.append('§').append(effectiveTarget);
                    color = effectiveTarget;
                    // Bedrock resets decorations whenever any color code is emitted
                    bold = false;
                    italic = false;
                    obf = false;
                }
            }
            if (wantBold && !bold) {
                out.append("§l");
                bold = true;
            }
            if (wantItalic && !italic) {
                out.append("§o");
                italic = true;
            }
            if (wantObf && !obf) {
                out.append("§k");
                obf = true;
            }
        }
    }

    private static char legacyCodeForNamed(NamedTextColor named) {
        if (named == null) return 0;
        if (named == NamedTextColor.BLACK) return '0';
        if (named == NamedTextColor.DARK_BLUE) return '1';
        if (named == NamedTextColor.DARK_GREEN) return '2';
        if (named == NamedTextColor.DARK_AQUA) return '3';
        if (named == NamedTextColor.DARK_RED) return '4';
        if (named == NamedTextColor.DARK_PURPLE) return '5';
        if (named == NamedTextColor.GOLD) return '6';
        if (named == NamedTextColor.GRAY) return '7';
        if (named == NamedTextColor.DARK_GRAY) return '8';
        if (named == NamedTextColor.BLUE) return '9';
        if (named == NamedTextColor.GREEN) return 'a';
        if (named == NamedTextColor.AQUA) return 'b';
        if (named == NamedTextColor.RED) return 'c';
        if (named == NamedTextColor.LIGHT_PURPLE) return 'd';
        if (named == NamedTextColor.YELLOW) return 'e';
        if (named == NamedTextColor.WHITE) return 'f';
        return 0;
    }

    private void flattenWalk(Component comp, Style inheritedStyle, StringBuilder out, FlatState state) {
        Style effective = comp.style().merge(inheritedStyle, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        if (comp instanceof TextComponent tc) {
            String content = tc.content();
            if (!content.isEmpty()) {
                TextColor tcColor = effective.color();
                int activeRgb = (tcColor != null && !(tcColor instanceof NamedTextColor)) ? tcColor.value() : -1;
                char activeNamed = (tcColor instanceof NamedTextColor n) ? legacyCodeForNamed(n) : 0;
                boolean curBold = effective.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE;
                boolean curItalic = effective.decoration(TextDecoration.ITALIC) == TextDecoration.State.TRUE;
                boolean curObf = effective.decoration(TextDecoration.OBFUSCATED) == TextDecoration.State.TRUE;

                BedrockHexEngine.Mode mode = engine.getMode();
                int len = content.length();
                int i = 0;
                while (i < len) {
                    char c = content.charAt(i);

                    if (parseLegacySectionHex && c == '§' && i + 13 < len
                            && (content.charAt(i + 1) == 'x' || content.charAt(i + 1) == 'X')) {
                        int parsed = parseSpigotHex(content, i, '§');
                        if (parsed >= 0) {
                            activeRgb = parsed;
                            activeNamed = 0;
                            i += 14;
                            continue;
                        }
                    }
                    if (parseAmpersandHex && c == '&' && i + 13 < len
                            && (content.charAt(i + 1) == 'x' || content.charAt(i + 1) == 'X')) {
                        int parsed = parseSpigotHex(content, i, '&');
                        if (parsed >= 0) {
                            activeRgb = parsed;
                            activeNamed = 0;
                            i += 14;
                            continue;
                        }
                    }
                    if (parseAmpersandHex && c == '&' && i + 7 < len && content.charAt(i + 1) == '#') {
                        int parsed = parseSixHex(content, i + 2);
                        if (parsed >= 0) {
                            activeRgb = parsed;
                            activeNamed = 0;
                            i += 8;
                            continue;
                        }
                    }
                    if ((c == '§' || (parseAmpersandHex && c == '&')) && i + 1 < len) {
                        char code = Character.toLowerCase(content.charAt(i + 1));
                        if (isStandardLegacyColorOrReset(code)) {
                            activeRgb = -1;
                            activeNamed = (code == 'r') ? 'f' : code;
                            if (code == 'r') {
                                curBold = false;
                                curItalic = false;
                                curObf = false;
                            }
                            i += 2;
                            continue;
                        } else if (code == 'l') {
                            curBold = true;
                            i += 2;
                            continue;
                        } else if (code == 'o') {
                            curItalic = true;
                            i += 2;
                            continue;
                        } else if (code == 'k') {
                            curObf = true;
                            i += 2;
                            continue;
                        } else if (code == 'n' || code == 'm') {
                            // Bedrock has no §n/§m formatting (they map to Copper/Redstone colors); strip safely
                            i += 2;
                            continue;
                        }
                    }

                    if (c == '\n') {
                        out.append('\n');
                        // Do NOT reset state.color on '\n': Bedrock DebugText carries the previous
                        // line's active color/style across newlines, so keeping state intact ensures
                        // the next line emits §r / §<code> whenever its color differs!
                        i++;
                        continue;
                    }

                    if (c == ' ' || c == '\u00A0') {
                        // Spaces / NBSP are invisible in foreground color: keep current color run intact
                        // so we don't emit pointless §r / §color codes around every word gap.
                        if (state.bold != curBold || state.italic != curItalic || state.obf != curObf) {
                            state.transition(out, state.color != 0 ? state.color : activeNamed, curBold, curItalic, curObf);
                        }
                        out.append(c);
                        i++;
                        continue;
                    }

                    if (activeRgb < 0 || BedrockHexEngine.isPrivateUseChar(c)) {
                        state.transition(out, activeNamed, curBold, curItalic, curObf);
                        out.append(c);
                        i++;
                        continue;
                    }

                    char tintCode;
                    char outChar;
                    if (mode == BedrockHexEngine.Mode.HYBRID_GLYPH && engine.isMappable(c)) {
                        BedrockHexEngine.MatchResult match = engine.matchGlyphForChar(activeRgb, c);
                        tintCode = match.tint().code();
                        outChar = engine.toColoredGlyphChar(c, match.baseIndex());
                    } else {
                        BedrockHexEngine.MatchResult match = engine.matchPlain(activeRgb);
                        tintCode = match.tint().code();
                        outChar = c;
                    }
                    state.transition(out, tintCode, curBold, curItalic, curObf);
                    out.append(outChar);
                    i++;
                }
            }
        }
        for (Component child : comp.children()) {
            flattenWalk(child, effective, out, state);
        }
    }

    private ConvertResult walk(Component comp, Style inheritedStyle) {
        Style ownStyle = comp.style();
        Style effectiveStyle = ownStyle.merge(inheritedStyle, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);

        boolean changed = false;

        List<Component> origChildren = comp.children();
        List<Component> newChildren = null;
        if (!origChildren.isEmpty()) {
            newChildren = new ArrayList<>(origChildren.size());
            for (Component child : origChildren) {
                ConvertResult childRes = walk(child, effectiveStyle);
                newChildren.add(childRes.component());
                if (childRes.changed()) changed = true;
            }
        }

        // Convert translatable arguments safely (Adventure 4 & Adventure 5 compatible)
        if (comp instanceof TranslatableComponent tc) {
            List<TranslationArgument> origArgs = tc.arguments();
            List<TranslationArgument> newArgs = null;
            boolean argsChanged = false;
            if (!origArgs.isEmpty()) {
                newArgs = new ArrayList<>(origArgs.size());
                for (TranslationArgument arg : origArgs) {
                    if (arg.value() instanceof Component argComp) {
                        ConvertResult argRes = walk(argComp, effectiveStyle);
                        if (argRes.changed()) {
                            newArgs.add(TranslationArgument.component(argRes.component()));
                            argsChanged = true;
                        } else {
                            newArgs.add(arg);
                        }
                    } else {
                        newArgs.add(arg);
                    }
                }
            }
            if (!changed && !argsChanged) {
                return new ConvertResult(comp, false);
            }
            TranslatableComponent updated = tc;
            if (argsChanged) updated = updated.arguments(newArgs);
            if (newChildren != null) updated = updated.children(newChildren);
            return new ConvertResult(updated, true);
        }

        if (!(comp instanceof TextComponent textComp)) {
            if (!changed) return new ConvertResult(comp, false);
            return new ConvertResult(comp.children(newChildren), true);
        }

        String content = textComp.content();
        TextColor effectiveColor = effectiveStyle.color();
        boolean isCustomRgb = (effectiveColor != null && !(effectiveColor instanceof NamedTextColor));
        boolean hasEmbeddedHex = containsEmbeddedHex(content);

        if (!isCustomRgb && !hasEmbeddedHex) {
            if (!changed) return new ConvertResult(comp, false);
            return new ConvertResult(textComp.children(newChildren), true);
        }

        List<Component> convertedParts = convertStringContent(content, effectiveStyle, isCustomRgb ? effectiveColor.value() : -1);

        TextComponent.Builder wrapper = Component.text();
        Style wrapperStyle = stripRgbColor(ownStyle);
        wrapper.style(wrapperStyle);
        for (Component part : convertedParts) {
            wrapper.append(part);
        }
        if (newChildren != null) {
            for (Component child : newChildren) {
                wrapper.append(child);
            }
        }
        return new ConvertResult(wrapper.build(), true);
    }

    private static Style stripRgbColor(Style style) {
        TextColor c = style.color();
        if (c != null && !(c instanceof NamedTextColor)) {
            return style.color(null);
        }
        return style;
    }

    private boolean containsEmbeddedHex(String s) {
        if (s == null || s.length() < 8) return false;
        if (parseLegacySectionHex && (s.contains("§x") || s.contains("§X"))) return true;
        if (parseAmpersandHex && (s.contains("&#") || s.contains("&x") || s.contains("&X"))) return true;
        return false;
    }

    private List<Component> convertStringContent(String content, Style baseStyle, int initialRgb) {
        List<Component> out = new ArrayList<>();
        if (content.isEmpty()) return out;

        int activeRgb = initialRgb;
        Style currentDeco = stripRgbColor(baseStyle);

        StringBuilder batchText = new StringBuilder();
        BedrockHexEngine.Tint batchTint = null;
        Style batchStyle = currentDeco;
        boolean batchActive = false;

        int len = content.length();
        int i = 0;
        while (i < len) {
            char c = content.charAt(i);

            // Format 1: §x§R§R§G§G§B§B
            if (parseLegacySectionHex && c == '§' && i + 13 < len && (content.charAt(i + 1) == 'x' || content.charAt(i + 1) == 'X')) {
                int parsed = parseSpigotHex(content, i, '§');
                if (parsed >= 0) {
                    activeRgb = parsed;
                    i += 14;
                    continue;
                }
            }

            // Format 2: &x&R&R&G&G&B&B
            if (parseAmpersandHex && c == '&' && i + 13 < len && (content.charAt(i + 1) == 'x' || content.charAt(i + 1) == 'X')) {
                int parsed = parseSpigotHex(content, i, '&');
                if (parsed >= 0) {
                    activeRgb = parsed;
                    i += 14;
                    continue;
                }
            }

            // Format 3: &#RRGGBB
            if (parseAmpersandHex && c == '&' && i + 7 < len && content.charAt(i + 1) == '#') {
                int parsed = parseSixHex(content, i + 2);
                if (parsed >= 0) {
                    activeRgb = parsed;
                    i += 8;
                    continue;
                }
            }

            // Legacy color / reset / decoration codes
            if ((c == '§' || (parseAmpersandHex && c == '&')) && i + 1 < len) {
                char code = Character.toLowerCase(content.charAt(i + 1));
                if (isStandardLegacyColorOrReset(code)) {
                    if (batchActive) {
                        flushBatch(out, batchText, batchTint, batchStyle);
                        batchActive = false;
                        batchTint = null;
                    }
                    activeRgb = -1;
                    out.add(Component.text("§" + code).style(currentDeco));
                    i += 2;
                    continue;
                } else if (code == 'l' || code == 'o' || code == 'k') {
                    if (batchActive) {
                        flushBatch(out, batchText, batchTint, batchStyle);
                        batchActive = false;
                        batchTint = null;
                    }
                    TextDecoration dec = switch (code) {
                        case 'l' -> TextDecoration.BOLD;
                        case 'o' -> TextDecoration.ITALIC;
                        default -> TextDecoration.OBFUSCATED;
                    };
                    currentDeco = currentDeco.decorate(dec);
                    i += 2;
                    continue;
                }
            }

            // Keep spaces, PUA emojis/GUIs, and non-RGB chars untouched
            if (activeRgb < 0 || c == ' ' || BedrockHexEngine.isPrivateUseChar(c)) {
                if (batchActive) {
                    flushBatch(out, batchText, batchTint, batchStyle);
                    batchActive = false;
                    batchTint = null;
                }
                if (c == ' ' && activeRgb >= 0) {
                    out.add(Component.text(" ").style(currentDeco));
                } else {
                    out.add(Component.text(String.valueOf(c)).style(currentDeco));
                }
                i++;
                continue;
            }

            BedrockHexEngine.Mode mode = engine.getMode();
            BedrockHexEngine.Tint tint;
            char outChar;

            if (mode == BedrockHexEngine.Mode.HYBRID_GLYPH && engine.isMappable(c)) {
                BedrockHexEngine.MatchResult match = engine.matchGlyphForChar(activeRgb, c);
                tint = match.tint();
                outChar = engine.toColoredGlyphChar(c, match.baseIndex());
            } else {
                BedrockHexEngine.MatchResult match = engine.matchPlain(activeRgb);
                tint = match.tint();
                outChar = c;
            }

            if (batchActive && batchTint == tint && batchStyle.equals(currentDeco)) {
                batchText.append(outChar);
            } else {
                if (batchActive) {
                    flushBatch(out, batchText, batchTint, batchStyle);
                }
                batchText.setLength(0);
                batchText.append(outChar);
                batchTint = tint;
                batchStyle = currentDeco;
                batchActive = true;
            }

            i++;
        }

        if (batchActive) {
            flushBatch(out, batchText, batchTint, batchStyle);
        }

        return out;
    }

    private static void flushBatch(List<Component> out, StringBuilder text, BedrockHexEngine.Tint tint, Style decoStyle) {
        if (text.isEmpty()) return;
        String str = text.toString();
        if (tint == null) {
            out.add(Component.text(str).style(decoStyle));
        } else if (tint.namedColor() != null) {
            out.add(Component.text(str).style(decoStyle.color(tint.namedColor())));
        } else {
            // Bedrock material tint (§g, §h, §i, §j, §p, §q, §s, §t, §u, §v):
            // Bedrock resets §l/§o/§k when a color code appears in text, so re-apply active decorations AFTER §<code>
            // and clear bold/italic/obfuscated/color from the Adventure style so Geyser does not prepend redundant §f§l!
            StringBuilder prefix = new StringBuilder(8);
            prefix.append('§').append(tint.code());
            if (decoStyle.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE) prefix.append("§l");
            if (decoStyle.decoration(TextDecoration.ITALIC) == TextDecoration.State.TRUE) prefix.append("§o");
            if (decoStyle.decoration(TextDecoration.OBFUSCATED) == TextDecoration.State.TRUE) prefix.append("§k");
            Style cleanStyle = decoStyle.color(null)
                    .decoration(TextDecoration.BOLD, TextDecoration.State.NOT_SET)
                    .decoration(TextDecoration.ITALIC, TextDecoration.State.NOT_SET)
                    .decoration(TextDecoration.OBFUSCATED, TextDecoration.State.NOT_SET);
            out.add(Component.text(prefix + str).style(cleanStyle));
        }
        text.setLength(0);
    }

    /** Parse Birdflop formats (§x, &x, &#) and legacy &0-&f codes into a native Adventure RGB Component. */
    static Component parseHexToAdventure(String s) {
        TextComponent.Builder root = Component.text();
        StringBuilder buf = new StringBuilder();
        Style style = Style.empty();

        int len = s.length();
        int i = 0;
        while (i < len) {
            char c = s.charAt(i);

            if ((c == '&' || c == '§') && i + 13 < len && (s.charAt(i + 1) == 'x' || s.charAt(i + 1) == 'X')) {
                int rgb = parseSpigotHex(s, i, c);
                if (rgb >= 0) {
                    flushAdv(root, buf, style);
                    style = Style.style(TextColor.color(rgb));
                    i += 14;
                    continue;
                }
            }

            if (c == '&' && i + 7 < len && s.charAt(i + 1) == '#') {
                int rgb = parseSixHex(s, i + 2);
                if (rgb >= 0) {
                    flushAdv(root, buf, style);
                    style = Style.style(TextColor.color(rgb));
                    i += 8;
                    continue;
                }
            }

            if ((c == '&' || c == '§') && i + 1 < len) {
                char code = Character.toLowerCase(s.charAt(i + 1));
                NamedTextColor named = namedFromCode(code);
                if (named != null) {
                    flushAdv(root, buf, style);
                    style = Style.style(named);
                    i += 2;
                    continue;
                } else if (code == 'r') {
                    flushAdv(root, buf, style);
                    style = Style.empty();
                    i += 2;
                    continue;
                } else if (code == 'l' || code == 'o' || code == 'n' || code == 'm' || code == 'k') {
                    flushAdv(root, buf, style);
                    TextDecoration dec = switch (code) {
                        case 'l' -> TextDecoration.BOLD;
                        case 'o' -> TextDecoration.ITALIC;
                        case 'n' -> TextDecoration.UNDERLINED;
                        case 'm' -> TextDecoration.STRIKETHROUGH;
                        default -> TextDecoration.OBFUSCATED;
                    };
                    style = style.decorate(dec);
                    i += 2;
                    continue;
                }
            }

            buf.append(c);
            i++;
        }
        flushAdv(root, buf, style);
        return root.build();
    }

    private static void flushAdv(TextComponent.Builder root, StringBuilder buf, Style style) {
        if (!buf.isEmpty()) {
            root.append(Component.text(buf.toString(), style));
            buf.setLength(0);
        }
    }

    private static NamedTextColor namedFromCode(char code) {
        return switch (code) {
            case '0' -> NamedTextColor.BLACK;
            case '1' -> NamedTextColor.DARK_BLUE;
            case '2' -> NamedTextColor.DARK_GREEN;
            case '3' -> NamedTextColor.DARK_AQUA;
            case '4' -> NamedTextColor.DARK_RED;
            case '5' -> NamedTextColor.DARK_PURPLE;
            case '6' -> NamedTextColor.GOLD;
            case '7' -> NamedTextColor.GRAY;
            case '8' -> NamedTextColor.DARK_GRAY;
            case '9' -> NamedTextColor.BLUE;
            case 'a' -> NamedTextColor.GREEN;
            case 'b' -> NamedTextColor.AQUA;
            case 'c' -> NamedTextColor.RED;
            case 'd' -> NamedTextColor.LIGHT_PURPLE;
            case 'e' -> NamedTextColor.YELLOW;
            case 'f' -> NamedTextColor.WHITE;
            default -> null;
        };
    }

    private static int parseSpigotHex(String s, int start, char prefix) {
        int rgb = 0;
        for (int n = 0; n < 6; n++) {
            int pIdx = start + 2 + n * 2;
            if (s.charAt(pIdx) != prefix) return -1;
            int d = hexDigit(s.charAt(pIdx + 1));
            if (d < 0) return -1;
            rgb = (rgb << 4) | d;
        }
        return rgb;
    }

    private static int parseSixHex(String s, int start) {
        int rgb = 0;
        for (int n = 0; n < 6; n++) {
            int d = hexDigit(s.charAt(start + n));
            if (d < 0) return -1;
            rgb = (rgb << 4) | d;
        }
        return rgb;
    }

    private static int hexDigit(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    private static boolean isStandardLegacyColorOrReset(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || c == 'r';
    }
}
