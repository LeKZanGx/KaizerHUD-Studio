package kz.kaizerconverter.j2b;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import kz.kaizerconverter.pack.PackAssetSource;
import kz.kaizerconverter.util.ReportWriter;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Pure-Java V2 3-Tier High-Key Bright-Shell BedrockHex RGB Gradient Font Generator
 * (ported directly from KaizerStudio {@code j2b/bedrock_hex.rs}):
 * <ul>
 *   <li>Auto-detects every occupied {@code font/glyph_XX.png} already in the pack (plus Thai {@code 0E},
 *       ASCII {@code 00}, Surrogates, and PUA {@code E0..F8}) so there are ZERO collisions.</li>
 *   <li>Generates up to 64 High-Key Bright-Shell base colors (covering ~1,300+ smooth RGB gradient shades
 *       across Bedrock's 26 safe {@code §} tints) for Core ASCII (69 chars), SmallCaps (25 chars), and
 *       Server Symbols (51 chars).</li>
 *   <li>Renders native 128x128 {@code font/glyph_XX.png} sheets into {@code kaizerj2b.mcpack} AND writes
 *       {@code plugins/KaizerCore/bedrockhex.json} (V2 manifest) so Zero-PC servers get full RGB hex gradients!</li>
 * </ul>
 */
public final class BedrockHexGenerator {

    public record HexResult(int sheetsAdded, int baseColors, int mappedChars, Path manifestPath) {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final int ASCII_START = 0x21;
    private static final int ASCII_END = 0x7E;
    private static final double LUMINANCE_WEIGHT = 1.25;
    private static final int TARGET_CORE_BASES = 64;
    private static final int TARGET_SMALLCAPS_BASES = 34;
    private static final int TARGET_SYMBOLS_BASES = 12;

    private static final char[] SMALLCAPS_CHARS = {
            '\u1D00', '\u0299', '\u1D04', '\u1D05', '\u1D07', '\uA730', '\u0262', '\u029C',
            '\u026A', '\u1D0A', '\u1D0B', '\u029F', '\u1D0D', '\u0274', '\u1D0F', '\u1D18',
            '\u01EB', '\u0280', '\uA731', '\u1D1B', '\u1D1C', '\u1D20', '\u1D21', '\u028F',
            '\u1D22'
    };

    private static final char[] SERVER_SYMBOL_CHARS = {
            '\u00AB', '\u00BB', '\u2022', '\u2039', '\u203A', '\u2605', '\u2606', '\u2726',
            '\u2727', '\u2756', '\u2666', '\u2665', '\u2764', '\u2714', '\u2718', '\u26A1',
            '\u2694', '\u25B8', '\u25B9', '\u279C', '\u27A4', '\u2502', '\u2503', '\u2501',
            '\u2500', '\u2550'
    };

    private record PageSpec(int page, int[][] ranges) {}

    private static final PageSpec[] CANDIDATE_PAGES = {
            new PageSpec(0x14, new int[][]{{0x1400, 0x14FF}}),
            new PageSpec(0x15, new int[][]{{0x1500, 0x15FF}}),
            new PageSpec(0x28, new int[][]{{0x2800, 0x28FF}}),
            new PageSpec(0x29, new int[][]{{0x2900, 0x29FF}}),
            new PageSpec(0x2A, new int[][]{{0x2A00, 0x2AFF}}),
            new PageSpec(0xA5, new int[][]{{0xA500, 0xA5FF}}),
            new PageSpec(0x12, new int[][]{{0x1200, 0x1248}, {0x124A, 0x124D}, {0x1250, 0x1256}, {0x125A, 0x125D},
                    {0x1260, 0x1288}, {0x128A, 0x128D}, {0x1290, 0x12B0}, {0x12B2, 0x12B5}, {0x12B8, 0x12BE},
                    {0x12C2, 0x12C5}, {0x12C8, 0x12D6}, {0x12D8, 0x12FF}}),
            new PageSpec(0x13, new int[][]{{0x1300, 0x1310}, {0x1312, 0x1315}, {0x1318, 0x135A}, {0x1360, 0x137C},
                    {0x1380, 0x1399}, {0x13A0, 0x13F4}}),
            new PageSpec(0x1F, new int[][]{{0x1F00, 0x1F15}, {0x1F18, 0x1F1D}, {0x1F20, 0x1F45}, {0x1F48, 0x1F4D},
                    {0x1F50, 0x1F57}, {0x1F5F, 0x1F7D}, {0x1F80, 0x1FB4}, {0x1FB6, 0x1FBC}, {0x1FC2, 0x1FC4},
                    {0x1FC6, 0x1FCC}, {0x1FD0, 0x1FD3}, {0x1FD6, 0x1FDB}, {0x1FE0, 0x1FEC}, {0x1FF2, 0x1FF4},
                    {0x1FF6, 0x1FFC}}),
            new PageSpec(0x1E, new int[][]{{0x1E00, 0x1EFF}}),
            new PageSpec(0x22, new int[][]{{0x2200, 0x22FF}}),
            new PageSpec(0x23, new int[][]{{0x2300, 0x2319}, {0x231C, 0x2328}, {0x232B, 0x23E8}}),
            new PageSpec(0x24, new int[][]{{0x2400, 0x2426}, {0x2440, 0x244A}, {0x2460, 0x24FF}}),
            new PageSpec(0xA4, new int[][]{{0xA4D0, 0xA4FF}}),
            new PageSpec(0xA6, new int[][]{{0xA600, 0xA62B}, {0xA640, 0xA66E}, {0xA680, 0xA69D}}),
            new PageSpec(0xAB, new int[][]{{0xAB01, 0xAB06}, {0xAB09, 0xAB0E}, {0xAB11, 0xAB16}, {0xAB20, 0xAB26},
                    {0xAB28, 0xAB2E}, {0xAB30, 0xAB5A}, {0xAB5C, 0xAB5F}, {0xAB70, 0xABBF}}),
            new PageSpec(0x05, new int[][]{{0x0531, 0x0556}, {0x0561, 0x0587}}),
            new PageSpec(0x10, new int[][]{{0x10A0, 0x10C5}, {0x10D0, 0x10FA}}),
            new PageSpec(0x16, new int[][]{{0x1600, 0x167F}, {0x1681, 0x169A}, {0x16A0, 0x16EA}}),
            new PageSpec(0x17, new int[][]{{0x1700, 0x1711}, {0x1720, 0x1731}, {0x1740, 0x1751}, {0x1760, 0x176C},
                    {0x176E, 0x1770}, {0x1780, 0x17B3}, {0x17DC, 0x17DC}, {0x17E0, 0x17E9}}),
            new PageSpec(0x18, new int[][]{{0x1810, 0x1819}, {0x1820, 0x1842}, {0x1844, 0x1877}, {0x1880, 0x1884},
                    {0x1887, 0x18A8}, {0x18AA, 0x18AA}, {0x18B0, 0x18F5}}),
            new PageSpec(0x19, new int[][]{{0x1900, 0x191E}, {0x1946, 0x196D}, {0x1970, 0x1974}, {0x1980, 0x19AB},
                    {0x19B0, 0x19C9}, {0x19D0, 0x19D9}}),
            new PageSpec(0x1A, new int[][]{{0x1A00, 0x1A16}, {0x1A20, 0x1A54}, {0x1A80, 0x1A89}, {0x1A90, 0x1A99}}),
            new PageSpec(0x1B, new int[][]{{0x1B05, 0x1B33}, {0x1B45, 0x1B4B}, {0x1B50, 0x1B59}, {0x1B83, 0x1BA0},
                    {0x1BAE, 0x1BE5}}),
            new PageSpec(0x1C, new int[][]{{0x1C00, 0x1C23}, {0x1C40, 0x1C49}, {0x1C4D, 0x1C77}, {0x1CE9, 0x1CEC},
                    {0x1CEE, 0x1CF1}, {0x1CF5, 0x1CF6}}),
            new PageSpec(0x2B, new int[][]{{0x2B00, 0x2B1A}, {0x2B1D, 0x2B4C}}),
            new PageSpec(0x2C, new int[][]{{0x2C00, 0x2C2E}, {0x2C30, 0x2C5E}, {0x2C60, 0x2CE4}, {0x2CEB, 0x2CEE},
                    {0x2CF2, 0x2CF3}}),
            new PageSpec(0x2D, new int[][]{{0x2D00, 0x2D25}, {0x2D30, 0x2D67}, {0x2D80, 0x2D96}, {0x2DA0, 0x2DA6},
                    {0x2DA8, 0x2DAE}, {0x2DB0, 0x2DB6}, {0x2DB8, 0x2DBE}, {0x2DC0, 0x2DC6}, {0x2DC8, 0x2DCE},
                    {0x2DD0, 0x2DD6}, {0x2DD8, 0x2DDE}}),
            new PageSpec(0xA7, new int[][]{{0xA722, 0xA72F}, {0xA732, 0xA76F}, {0xA771, 0xA787}, {0xA78B, 0xA78E},
                    {0xA790, 0xA793}, {0xA7A0, 0xA7AA}}),
            new PageSpec(0xA8, new int[][]{{0xA800, 0xA801}, {0xA803, 0xA805}, {0xA807, 0xA80A}, {0xA80C, 0xA822},
                    {0xA840, 0xA873}, {0xA882, 0xA8B3}, {0xA8D0, 0xA8D9}, {0xA8F2, 0xA8F7}}),
            new PageSpec(0xA9, new int[][]{{0xA900, 0xA925}, {0xA930, 0xA946}, {0xA984, 0xA9B2}, {0xA9D0, 0xA9D9}}),
            new PageSpec(0xAA, new int[][]{{0xAA00, 0xAA28}, {0xAA40, 0xAA42}, {0xAA44, 0xAA4B}, {0xAA50, 0xAA59},
                    {0xAA80, 0xAAAF}, {0xAAB1, 0xAAB1}, {0xAAB5, 0xAAB6}, {0xAAB9, 0xAABD}, {0xAAC0, 0xAAC0},
                    {0xAAC2, 0xAAC2}, {0xAADB, 0xAADC}, {0xAAE0, 0xAAEA}, {0xAAF2, 0xAAF2}}),
            new PageSpec(0x09, new int[][]{{0x0904, 0x0939}, {0x0958, 0x0961}, {0x0966, 0x096F}, {0x0985, 0x098C},
                    {0x098F, 0x0990}, {0x0993, 0x09A8}, {0x09AA, 0x09B0}, {0x09B2, 0x09B2}, {0x09B6, 0x09B9},
                    {0x09DC, 0x09DD}, {0x09DF, 0x09E1}, {0x09E6, 0x09F1}}),
            new PageSpec(0x0A, new int[][]{{0x0A05, 0x0A0A}, {0x0A0F, 0x0A10}, {0x0A13, 0x0A28}, {0x0A2A, 0x0A30},
                    {0x0A32, 0x0A33}, {0x0A35, 0x0A36}, {0x0A38, 0x0A39}, {0x0A59, 0x0A5C}, {0x0A66, 0x0A6F},
                    {0x0A85, 0x0A8D}, {0x0A8F, 0x0A91}, {0x0A93, 0x0AA8}, {0x0AAA, 0x0AB0}, {0x0AB2, 0x0AB3},
                    {0x0AB5, 0x0AB9}, {0x0AE6, 0x0AEF}}),
            new PageSpec(0x0B, new int[][]{{0x0B05, 0x0B0C}, {0x0B0F, 0x0B10}, {0x0B13, 0x0B28}, {0x0B2A, 0x0B30},
                    {0x0B32, 0x0B33}, {0x0B35, 0x0B39}, {0x0B5C, 0x0B5D}, {0x0B5F, 0x0B61}, {0x0B66, 0x0B6F},
                    {0x0B85, 0x0B8A}, {0x0B8E, 0x0B90}, {0x0B92, 0x0B95}, {0x0B99, 0x0B9A}, {0x0B9C, 0x0B9C},
                    {0x0B9E, 0x0B9F}, {0x0BA3, 0x0BA4}, {0x0BA8, 0x0BAA}, {0x0BAE, 0x0BB9}, {0x0BE6, 0x0BEF}}),
            new PageSpec(0x0C, new int[][]{{0x0C05, 0x0C0C}, {0x0C0E, 0x0C10}, {0x0C12, 0x0C28}, {0x0C2A, 0x0C39},
                    {0x0C66, 0x0C6F}, {0x0C85, 0x0C8C}, {0x0C8E, 0x0C90}, {0x0C92, 0x0CA8}, {0x0CAA, 0x0CB3},
                    {0x0CB5, 0x0CB9}, {0x0CE6, 0x0CEF}}),
            new PageSpec(0x0D, new int[][]{{0x0D05, 0x0D0C}, {0x0D0E, 0x0D10}, {0x0D12, 0x0D3A}, {0x0D66, 0x0D6F},
                    {0x0D85, 0x0D96}, {0x0D9A, 0x0DB1}, {0x0DB3, 0x0DBB}, {0x0DBD, 0x0DBD}, {0x0DC0, 0x0DC6}})
    };

    private BedrockHexGenerator() {}

    public static HexResult generate(
            PackAssetSource assets,
            Map<String, byte[]> zipFiles,
            Path kaizerCoreDir,
            ReportWriter report
    ) {
        BufferedImage baseAtlas;
        try (InputStream is = BedrockHexGenerator.class.getResourceAsStream("/bedrockhex_atlas.png")) {
            if (is == null) return new HexResult(0, 0, 0, null);
            baseAtlas = ImageIO.read(is);
        } catch (IOException e) {
            return new HexResult(0, 0, 0, null);
        }
        if (baseAtlas == null) return new HexResult(0, 0, 0, null);

        // 1. Detect already-occupied font/glyph_XX.png pages (plus always protect 00, 0E, D8..F8, A4)
        Set<Integer> occupied = new TreeSet<>();
        occupied.add(0x00);
        occupied.add(0x0E);
        occupied.add(0xA4); // Keep A4 free for KaizerCore custom icons / legacy compatibility
        for (int p = 0xD8; p <= 0xF8; p++) occupied.add(p);
        for (String key : zipFiles.keySet()) {
            String low = key.toLowerCase(Locale.ROOT);
            if (low.startsWith("font/glyph_") && low.endsWith(".png") && low.length() == 17) {
                try { occupied.add(Integer.parseInt(low.substring(11, 13), 16)); } catch (NumberFormatException ignored) {}
            }
        }

        // 2. Build 3 priority character tiers (145 chars matching bedrockhex_atlas.png)
        List<Character> coreChars = new ArrayList<>();
        List<Character> rareAscii = new ArrayList<>();
        for (int cp = ASCII_START; cp <= ASCII_END; cp++) {
            char ch = (char) cp;
            if (isCoreAscii(ch)) coreChars.add(ch);
            else rareAscii.add(ch);
        }
        List<Character> smallcaps = new ArrayList<>();
        for (char c : SMALLCAPS_CHARS) smallcaps.add(c);
        List<Character> symbols = new ArrayList<>(rareAscii);
        for (char c : SERVER_SYMBOL_CHARS) symbols.add(c);

        Map<Character, Integer> atlasIndex = new HashMap<>();
        for (int cp = ASCII_START; cp <= ASCII_END; cp++) atlasIndex.put((char) cp, cp - ASCII_START);
        for (int i = 0; i < SMALLCAPS_CHARS.length; i++) atlasIndex.put(SMALLCAPS_CHARS[i], 94 + i);
        for (int i = 0; i < SERVER_SYMBOL_CHARS.length; i++) atlasIndex.put(SERVER_SYMBOL_CHARS[i], 94 + SMALLCAPS_CHARS.length + i);

        // 3. Collect free slots across safe candidate pages
        List<Integer> allSlots = new ArrayList<>(6000);
        List<String> skippedPages = new ArrayList<>();
        for (PageSpec spec : CANDIDATE_PAGES) {
            if (occupied.contains(spec.page())) {
                skippedPages.add(String.format("%02X", spec.page()));
                continue;
            }
            for (int[] rng : spec.ranges()) {
                for (int cp = rng[0]; cp <= rng[1]; cp++) allSlots.add(cp);
            }
        }

        int totalMapped = coreChars.size() + smallcaps.size() + symbols.size();
        int avail = allSlots.size();
        if (avail < totalMapped * 8) return new HexResult(0, 0, 0, null);

        // 4. Compute dynamic tier budgets (exact port of KaizerStudio bedrock_hex.rs compute_tier_budgets:
        //    boosts Core up to 72, SmallCaps up to 44, Symbols up to 24 using every available free slot!)
        int[] budgets = computeTierBudgets(avail, coreChars.size(), smallcaps.size(), symbols.size());
        int coreBases = budgets[0];
        int scBases = budgets[1];
        int symBases = budgets[2];
        int maxBases = Math.max(coreBases, Math.max(scBases, symBases));

        // 5. Optimize maxBases High-Key Bright-Shell base colors in luminance-weighted OKLab
        //    (exact port of KaizerStudio bedrock_hex.rs build_optimal_base_colors — smooth gradients
        //     even on 16-tint item names/lore & holograms, zero sudden color jumps!)
        OptimalPalette optPal = buildOptimalBaseColors(maxBases);
        List<int[]> baseColors = optPal.colors();

        // 6. Extract 8x8 masks (prefer custom pack ascii.png for ASCII if present!)
        BufferedImage customAscii = assets != null ? assets.readTexture("minecraft:font/ascii") : null;
        Map<Character, int[][]> maskCache = new HashMap<>();
        for (Map.Entry<Character, Integer> e : atlasIndex.entrySet()) {
            char ch = e.getKey();
            int idx = e.getValue();
            int[][] cell = new int[8][8];
            if (ch >= ASCII_START && ch <= ASCII_END && customAscii != null) {
                int cw = Math.max(1, customAscii.getWidth() / 16);
                int chH = Math.max(1, customAscii.getHeight() / 16);
                int scol = (ch & 0x0F) * cw;
                int srow = ((ch >> 4) & 0x0F) * chH;
                for (int y = 0; y < 8; y++) {
                    int sy = srow + (y * chH) / 8;
                    for (int x = 0; x < 8; x++) {
                        int sx = scol + (x * cw) / 8;
                        if (sx < customAscii.getWidth() && sy < customAscii.getHeight()) {
                            int argb = customAscii.getRGB(sx, sy);
                            if (((argb >>> 24) & 0xFF) > 0) cell[y][x] = 0xFF000000 | (argb & 0xFFFFFF);
                        }
                    }
                }
            } else {
                int acol = (idx % 16) * 16;
                int arow = (idx / 16) * 16;
                for (int y = 0; y < 8; y++) {
                    for (int x = 0; x < 8; x++) {
                        int picked = baseAtlas.getRGB(acol + x * 2, arow + y * 2);
                        if (((picked >>> 24) & 0xFF) == 0) {
                            int[][] offs = {{1, 0}, {0, 1}, {1, 1}};
                            for (int[] of : offs) {
                                int c = baseAtlas.getRGB(acol + x * 2 + of[0], arow + y * 2 + of[1]);
                                if (((c >>> 24) & 0xFF) > 0) { picked = c; break; }
                            }
                        }
                        if (((picked >>> 24) & 0xFF) > 0) cell[y][x] = 0xFF000000 | (picked & 0xFFFFFF);
                    }
                }
            }
            maskCache.put(ch, cell);
        }

        // 7. Render 128x128 tinted sheets per page
        Map<Integer, BufferedImage> pageSheets = new TreeMap<>();
        JsonArray tiersJson = new JsonArray();
        int cursor = 0;

        Object[][] tierDefs = {
                {"core", coreChars, coreBases},
                {"smallcaps", smallcaps, scBases},
                {"symbols", symbols, symBases}
        };

        for (Object[] td : tierDefs) {
            String tierName = (String) td[0];
            @SuppressWarnings("unchecked")
            List<Character> chars = (List<Character>) td[1];
            int bCount = (Integer) td[2];
            int slotCount = bCount * chars.size();
            List<Integer> tierSlots = allSlots.subList(cursor, cursor + slotCount);
            cursor += slotCount;

            for (int ci = 0; ci < bCount; ci++) {
                int[] rgb = baseColors.get(ci);
                for (int k = 0; k < chars.size(); k++) {
                    int cp = tierSlots.get(ci * chars.size() + k);
                    int page = (cp >> 8) & 0xFF;
                    int local = cp & 0xFF;
                    int dstX = (local & 0x0F) * 8;
                    int dstY = ((local >> 4) & 0x0F) * 8;

                    BufferedImage sheet = pageSheets.computeIfAbsent(page,
                            p -> new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB));
                    int[][] mask = maskCache.get(chars.get(k));
                    for (int y = 0; y < 8; y++) {
                        for (int x = 0; x < 8; x++) {
                            int px = mask[y][x];
                            if (px == 0) continue;
                            int nr = (((px >> 16) & 0xFF) * rgb[0]) / 255;
                            int ng = (((px >> 8) & 0xFF) * rgb[1]) / 255;
                            int nb = ((px & 0xFF) * rgb[2]) / 255;
                            sheet.setRGB(dstX + x, dstY + y, (0xFF << 24) | (nr << 16) | (ng << 8) | nb);
                        }
                    }
                }
            }

            StringBuilder charStr = new StringBuilder();
            for (char c : chars) charStr.append(c);
            JsonObject to = new JsonObject();
            to.addProperty("name", tierName);
            to.addProperty("chars", charStr.toString());
            to.addProperty("baseCount", bCount);
            to.add("ranges", compressRanges(tierSlots));
            tiersJson.add(to);
        }

        // Preserve untinted source chars living on allocated sheets (e.g. SmallCaps U+A730 / U+A731 on page A7)
        for (Map.Entry<Character, int[][]> e : maskCache.entrySet()) {
            int cp = e.getKey();
            BufferedImage sheet = pageSheets.get((cp >> 8) & 0xFF);
            if (sheet == null) continue;
            int local = cp & 0xFF;
            int dstX = (local & 0x0F) * 8;
            int dstY = ((local >> 4) & 0x0F) * 8;
            int[][] mask = e.getValue();
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    if (mask[y][x] != 0) sheet.setRGB(dstX + x, dstY + y, mask[y][x]);
                }
            }
        }

        JsonArray usedPages = new JsonArray();
        int sheetsAdded = 0;
        for (Map.Entry<Integer, BufferedImage> e : pageSheets.entrySet()) {
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                ImageIO.write(e.getValue(), "PNG", bos);
                String hex = String.format("%02X", e.getKey());
                zipFiles.put("font/glyph_" + hex + ".png", bos.toByteArray());
                usedPages.add(hex);
                sheetsAdded++;
            } catch (IOException ignored) {}
        }

        // 8. Build V2 bedrockhex.json manifest for KaizerCore
        JsonObject manifest = new JsonObject();
        manifest.addProperty("version", 2);
        manifest.addProperty("generator", "KaizerConverter J2B");
        manifest.addProperty("colorSpace", "oklab");
        manifest.addProperty("luminanceWeight", LUMINANCE_WEIGHT);
        JsonObject aliases = new JsonObject();
        aliases.addProperty("\uA7AF", "\u01EB");
        manifest.add("aliases", aliases);
        JsonArray baseHexArr = new JsonArray();
        for (int[] rgb : baseColors) {
            baseHexArr.add(String.format("#%02X%02X%02X", rgb[0], rgb[1], rgb[2]));
        }
        manifest.add("baseColors", baseHexArr);
        manifest.add("tiers", tiersJson);
        manifest.add("pagesUsed", usedPages);
        JsonArray skipArr = new JsonArray();
        for (String sp : skippedPages) skipArr.add(sp);
        manifest.add("skippedOccupiedPages", skipArr);
        manifest.addProperty("uniqueShades", optPal.uniqueShades());

        String manifestJson = GSON.toJson(manifest);
        zipFiles.put("bedrockhex.json", manifestJson.getBytes(StandardCharsets.UTF_8));

        Path writtenManifest = null;
        if (kaizerCoreDir != null && Files.isDirectory(kaizerCoreDir)) {
            try {
                writtenManifest = kaizerCoreDir.resolve("bedrockhex.json");
                Files.writeString(writtenManifest, manifestJson, StandardCharsets.UTF_8);
            } catch (IOException ignored) {}
        }

        if (report != null) {
            report.info("BedrockHex V2 generated: " + sheetsAdded + " font sheet(s), "
                    + baseColors.size() + " bright-shell base colors, " + totalMapped + " chars.");
        }
        return new HexResult(sheetsAdded, baseColors.size(), totalMapped, writtenManifest);
    }

    /** Exact calibrated Minecraft Bedrock 1.21+ § tint RGB table (26 safe colors, excluding §m/§n). */
    private static final int[][] BEDROCK_TINTS_26 = {
            {0x00, 0x00, 0x00}, {0x00, 0x00, 0xAA}, {0x00, 0xAA, 0x00}, {0x00, 0xAA, 0xAA},
            {0xAA, 0x00, 0x00}, {0xAA, 0x00, 0xAA}, {0xFF, 0xAA, 0x00}, {0xC6, 0xC6, 0xC6},
            {0x55, 0x55, 0x55}, {0x44, 0x7F, 0xFF}, {0x55, 0xFF, 0x55}, {0x55, 0xFF, 0xFF},
            {0xFF, 0x55, 0x55}, {0xFF, 0x55, 0xFF}, {0xFF, 0xFF, 0x55}, {0xFF, 0xFF, 0xFF},
            {0xEF, 0xCE, 0x16}, {0xD9, 0xCC, 0xB8}, {0xA9, 0xB4, 0xB7}, {0x8F, 0x72, 0x7D},
            {0xFF, 0xBF, 0x1E}, {0x13, 0xA0, 0x45}, {0x5F, 0xEC, 0xFF}, {0x57, 0x7B, 0xFF},
            {0xB6, 0x6C, 0xDD}, {0xFF, 0x6A, 0x00}
    };

    private record OptimalPalette(List<int[]> colors, int uniqueShades) {}
    private static final Map<Integer, OptimalPalette> PALETTE_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    private static int[] computeTierBudgets(int availSlots, int coreLen, int scLen, int symLen) {
        int targetTotal = TARGET_CORE_BASES * coreLen + TARGET_SMALLCAPS_BASES * scLen + TARGET_SYMBOLS_BASES * symLen;
        int core, sc, sym;
        if (availSlots >= targetTotal) {
            core = TARGET_CORE_BASES;
            sc = TARGET_SMALLCAPS_BASES;
            sym = TARGET_SYMBOLS_BASES;
        } else {
            double scale = availSlots / (double) targetTotal;
            core = Math.max(8, (int) Math.floor(TARGET_CORE_BASES * scale));
            sc = Math.max(8, (int) Math.floor(TARGET_SMALLCAPS_BASES * scale));
            sym = Math.max(6, (int) Math.floor(TARGET_SYMBOLS_BASES * scale));
        }
        while (core * coreLen + sc * scLen + sym * symLen > availSlots) {
            if (core > 8) core--;
            else if (sc > 8) sc--;
            else if (sym > 4) sym--;
            else break;
        }
        // Spend leftover free page slots to boost Core (up to 72) -> SmallCaps (up to 44) -> Symbols (up to 24)
        while (true) {
            int rem = Math.max(0, availSlots - (core * coreLen + sc * scLen + sym * symLen));
            if (core < 72 && rem >= coreLen) core++;
            else if (sc < 44 && rem >= scLen) sc++;
            else if (sym < 24 && rem >= symLen) sym++;
            else break;
        }
        return new int[]{core, sc, sym};
    }

    /**
     * Exact port of KaizerStudio {@code bedrock_hex.rs} {@code build_optimal_base_colors}:
     * greedy farthest-gain optimizer in luminance-weighted OKLab over all 721 outer bright-shell RGB candidates
     * ({@code max(R,G,B) == 255}, step 17) × 26 calibrated Bedrock {@code §} tints.
     */
    private static OptimalPalette buildOptimalBaseColors(int targetCount) {
        return PALETTE_CACHE.computeIfAbsent(targetCount, BedrockHexGenerator::computeOptimalBaseColors);
    }

    private static OptimalPalette computeOptimalBaseColors(int targetCount) {
        final float wL = (float) LUMINANCE_WEIGHT;

        // 1. Weighted OKLab reference targets (1,331 samples: 8x8x8 cube + bright/pastel 11x11x11 outer shell)
        float[] sL = new float[1400];
        float[] sA = new float[1400];
        float[] sB = new float[1400];
        float[] sW = new float[1400];
        int sCount = 0;

        for (int r = 0; r <= 7; r++) {
            for (int g = 0; g <= 7; g++) {
                for (int b = 0; b <= 7; b++) {
                    float[] lab = rgbToOklab((r * 255) / 7, (g * 255) / 7, (b * 255) / 7);
                    sL[sCount] = lab[0] * wL;
                    sA[sCount] = lab[1];
                    sB[sCount] = lab[2];
                    sW[sCount] = 0.4f;
                    sCount++;
                }
            }
        }
        for (int r = 0; r <= 10; r++) {
            for (int g = 0; g <= 10; g++) {
                for (int b = 0; b <= 10; b++) {
                    int rv = (r * 255) / 10;
                    int gv = (g * 255) / 10;
                    int bv = (b * 255) / 10;
                    int mx = Math.max(rv, Math.max(gv, bv));
                    int mn = Math.min(rv, Math.min(gv, bv));
                    if (mx >= 204) {
                        float[] lab = rgbToOklab(rv, gv, bv);
                        sL[sCount] = lab[0] * wL;
                        sA[sCount] = lab[1];
                        sB[sCount] = lab[2];
                        sW[sCount] = mn >= 55 ? 3.5f : 2.0f;
                        sCount++;
                    }
                }
            }
        }

        // 2. 721 bright-shell candidates: max(R,G,B) == 255 (16-level grid, step 17)
        int[][] cands = new int[721][3];
        int cCount = 0;
        int whiteIdx = -1;
        for (int r = 0; r <= 15; r++) {
            for (int g = 0; g <= 15; g++) {
                for (int b = 0; b <= 15; b++) {
                    if (r == 15 || g == 15 || b == 15) {
                        if (r == 15 && g == 15 && b == 15) whiteIdx = cCount;
                        cands[cCount][0] = r * 17;
                        cands[cCount][1] = g * 17;
                        cands[cCount][2] = b * 17;
                        cCount++;
                    }
                }
            }
        }

        // Precompute flat candidate OKLab tables [cand * 26 + tint] for cache-friendly inner loop
        int tintN = BEDROCK_TINTS_26.length;
        float[] cL = new float[cCount * tintN];
        float[] cA = new float[cCount * tintN];
        float[] cB = new float[cCount * tintN];
        for (int ci = 0; ci < cCount; ci++) {
            int br = cands[ci][0], bg = cands[ci][1], bb = cands[ci][2];
            int baseOff = ci * tintN;
            for (int ti = 0; ti < tintN; ti++) {
                int[] t = BEDROCK_TINTS_26[ti];
                float[] lab = rgbToOklab((br * t[0]) / 255, (bg * t[1]) / 255, (bb * t[2]) / 255);
                cL[baseOff + ti] = lab[0] * wL;
                cA[baseOff + ti] = lab[1];
                cB[baseOff + ti] = lab[2];
            }
        }

        float[] bestDistSq = new float[sCount];
        java.util.Arrays.fill(bestDistSq, Float.MAX_VALUE);
        boolean[] used = new boolean[cCount];
        List<int[]> chosen = new ArrayList<>(targetCount);

        // Always seed index 0 with pure white (#FFFFFF)
        if (whiteIdx >= 0) {
            used[whiteIdx] = true;
            chosen.add(cands[whiteIdx]);
            updateBestDist(bestDistSq, sL, sA, sB, sCount, cL, cA, cB, whiteIdx * tintN, tintN);
        }

        final int samplesN = sCount;
        final int candsN = cCount;
        final float[] candGains = new float[candsN];
        while (chosen.size() < targetCount) {
            java.util.stream.IntStream.range(0, candsN).parallel().forEach(ci -> {
                if (used[ci]) {
                    candGains[ci] = -1.0f;
                    return;
                }
                int off = ci * tintN;
                float gain = 0.0f;
                for (int si = 0; si < samplesN; si++) {
                    float cur = bestDistSq[si];
                    float m = cur;
                    float sl = sL[si], sa = sA[si], sb = sB[si];
                    for (int ti = 0; ti < tintN; ti++) {
                        float dl = sl - cL[off + ti];
                        float da = sa - cA[off + ti];
                        float db = sb - cB[off + ti];
                        float d = dl * dl + da * da + db * db;
                        if (d < m) m = d;
                    }
                    gain += (cur - m) * sW[si];
                }
                candGains[ci] = gain;
            });
            int bestIdx = -1;
            float bestGain = -1.0f;
            for (int ci = 0; ci < candsN; ci++) {
                if (!used[ci] && candGains[ci] > bestGain) {
                    bestGain = candGains[ci];
                    bestIdx = ci;
                }
            }
            if (bestIdx < 0) break;
            used[bestIdx] = true;
            chosen.add(cands[bestIdx]);
            updateBestDist(bestDistSq, sL, sA, sB, samplesN, cL, cA, cB, bestIdx * tintN, tintN);
        }

        java.util.Set<Integer> unique = new java.util.HashSet<>();
        for (int[] rgb : chosen) {
            for (int[] t : BEDROCK_TINTS_26) {
                int pr = (rgb[0] * t[0]) / 255;
                int pg = (rgb[1] * t[1]) / 255;
                int pb = (rgb[2] * t[2]) / 255;
                unique.add((pr << 16) | (pg << 8) | pb);
            }
        }
        return new OptimalPalette(List.copyOf(chosen), unique.size());
    }

    private static void updateBestDist(
            float[] bestDistSq, float[] sL, float[] sA, float[] sB, int samplesN,
            float[] cL, float[] cA, float[] cB, int off, int tintN
    ) {
        for (int si = 0; si < samplesN; si++) {
            float m = bestDistSq[si];
            float sl = sL[si], sa = sA[si], sb = sB[si];
            for (int ti = 0; ti < tintN; ti++) {
                float dl = sl - cL[off + ti];
                float da = sa - cA[off + ti];
                float db = sb - cB[off + ti];
                float d = dl * dl + da * da + db * db;
                if (d < m) m = d;
            }
            bestDistSq[si] = m;
        }
    }

    /** Exact sRGB (0..255) to perceptual OKLab (Björn Ottosson 2020), matching KaizerStudio bedrock_hex.rs. */
    private static float[] rgbToOklab(int r8, int g8, int b8) {
        double r = pivotSrgb(r8 / 255.0);
        double g = pivotSrgb(g8 / 255.0);
        double b = pivotSrgb(b8 / 255.0);
        double l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
        double m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
        double s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
        return new float[]{
                (float) (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s),
                (float) (1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s),
                (float) (0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s)
        };
    }

    private static double pivotSrgb(double n) {
        return n > 0.04045 ? Math.pow((n + 0.055) / 1.055, 2.4) : (n / 12.92);
    }

    private static JsonArray compressRanges(List<Integer> cps) {
        JsonArray arr = new JsonArray();
        int start = -1, end = -1;
        for (int cp : cps) {
            if (start < 0) { start = end = cp; }
            else if (cp == end + 1) { end = cp; }
            else {
                arr.add(pair(start, end));
                start = end = cp;
            }
        }
        if (start >= 0) arr.add(pair(start, end));
        return arr;
    }

    private static JsonArray pair(int a, int b) {
        JsonArray p = new JsonArray();
        p.add(a); p.add(b);
        return p;
    }

    private static boolean isCoreAscii(char ch) {
        return (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                || ch == '.' || ch == ':' || ch == '-' || ch == '!' || ch == '?' || ch == '$' || ch == '%';
    }
}
