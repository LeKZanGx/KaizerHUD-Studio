package kz.kaizerconverter.j2b;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import kz.kaizerconverter.pack.PackAssetSource;
import kz.kaizerconverter.util.ReportWriter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Auto-detecting, Pixel-Accurate Bedrock Chest GUI Converter (ported directly from KaizerStudio
 * {@code j2b/chest_gui.rs} + {@code j2b_gui_emoji.js}):
 * <ol>
 *   <li>Extracts large Chest GUI bitmap font glyphs from Java resource packs ({@code assets/* /font/*.json}).</li>
 *   <li>Scans server plugin configs ({@code plugins/} — CraftEngine, ItemsAdder, Nexo, Oraxen, zMenu,
 *       zAuctionHouse, DeluxeMenus, AuraSkills, Jobs, etc.) to match glyph aliases, menu {@code shift_x}
 *       offsets, and container {@code slots} ({@code 9/18/27/36/45/54}).</li>
 *   <li>Runs Studio's 5-pass alpha-frame + Java ascent auto-alignment to calculate exact Bedrock
 *       {@code offsetX}, {@code offsetY}, {@code width}, {@code height}, and {@code slots}.</li>
 *   <li>Generates {@code ui/chest_screen.json} and {@code textures/zgui/chest_gui/*.png} into {@code kaizerj2b.mcpack}.</li>
 * </ol>
 */
public final class ChestGuiConverter {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static final Map<Integer, Integer> CHEST_HEIGHTS = Map.of(
            9, 130, 18, 148, 27, 166, 36, 184, 45, 202, 54, 220
    );

    private record ExtractedGlyph(
            int codepoint, String symbol, String name, String sourceFont,
            BufferedImage image, byte[] pngBytes, int providerHeight, int providerAscent
    ) {}

    private static final class ConfigHint {
        Integer shiftX;
        Integer slots;
        Integer yOverride;
        Integer heightOverride;
        String sourceFile = "";
    }

    private record ChestGuiEntry(
            String id, String symbol, int slots, int offsetX, int offsetY,
            int width, int height, int layer, byte[] pngBytes
    ) {}

    private ChestGuiConverter() {}

    /**
     * Converts all detected custom Chest GUIs and writes {@code ui/chest_screen.json} + textures
     * into {@code zipFiles}. Returns the number of Chest GUIs converted.
     */
    public static int convert(
            PackAssetSource assets,
            Path pluginsDir,
            Map<String, byte[]> zipFiles,
            ReportWriter report
    ) {
        // 1. Extract space font advances & candidate Chest GUI glyphs from Java font JSONs
        Map<Character, Integer> spaceAdvances = extractSpaceAdvances(assets);
        Map<Integer, ExtractedGlyph> glyphs = extractGuiGlyphs(assets);
        if (glyphs.isEmpty()) return 0;

        // 2. Scan server plugins/ YAML configs for exact shift_x, slots, and aliases
        Map<Integer, ConfigHint> hints = (pluginsDir != null && Files.isDirectory(pluginsDir))
                ? extractGuiConfigHints(pluginsDir, glyphs, spaceAdvances)
                : Map.of();

        // 3. Auto-align every candidate GUI using Studio's 5-pass pixel + config algorithm
        List<ChestGuiEntry> entries = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        int idx = 0;
        for (ExtractedGlyph g : glyphs.values()) {
            ConfigHint hint = hints.get(g.codepoint());
            ChestGuiEntry entry = autoAlignGlyph(g, hint, idx++, seenIds);
            if (entry != null) {
                entries.add(entry);
            }
        }
        if (entries.isEmpty()) return 0;

        // 4. Generate ui/chest_screen.json & write PNGs into zipFiles
        JsonObject chestScreen = buildChestScreenJson(entries, zipFiles);
        zipFiles.put("ui/chest_screen.json", GSON.toJson(chestScreen).getBytes(StandardCharsets.UTF_8));

        if (report != null) {
            int cfgMatched = 0;
            for (ExtractedGlyph g : glyphs.values()) {
                ConfigHint h = hints.get(g.codepoint());
                if (h != null && (h.shiftX != null || h.slots != null)) cfgMatched++;
            }
            report.info("Chest GUI auto-converted: " + entries.size() + " custom chest GUI(s) ("
                    + cfgMatched + " matched from server YAML configs) -> ui/chest_screen.json");
        }
        return entries.size();
    }

    private static Map<Character, Integer> extractSpaceAdvances(PackAssetSource assets) {
        Map<Character, Integer> map = new HashMap<>();
        for (String p : assets.listAll("assets/")) {
            if (!p.contains("/font/") || !p.endsWith(".json")) continue;
            Optional<JsonObject> opt = assets.readJson(p);
            if (opt.isEmpty() || !opt.get().has("providers")) continue;
            JsonArray providers = opt.get().getAsJsonArray("providers");
            for (JsonElement pe : providers) {
                if (!pe.isJsonObject()) continue;
                JsonObject po = pe.getAsJsonObject();
                if (!"space".equals(str(po, "type"))) continue;
                if (!po.has("advances") || !po.get("advances").isJsonObject()) continue;
                for (Map.Entry<String, JsonElement> ae : po.getAsJsonObject("advances").entrySet()) {
                    if (ae.getKey().length() == 1 && ae.getValue().isJsonPrimitive()) {
                        try {
                            map.put(ae.getKey().charAt(0), (int) Math.round(ae.getValue().getAsDouble()));
                        } catch (Exception ignored) {}
                    }
                }
            }
        }
        return map;
    }

    private static Map<Integer, ExtractedGlyph> extractGuiGlyphs(PackAssetSource assets) {
        Map<Integer, ExtractedGlyph> out = new LinkedHashMap<>();
        for (String p : assets.listAll("assets/")) {
            if (!p.contains("/font/") || !p.endsWith(".json")) continue;
            String lowPath = p.toLowerCase(Locale.ROOT);
            // Skip KaizerCore / BetterHud / BedrockHex internal non-chest fonts
            if (lowPath.contains("betterhud") || lowPath.contains("bedrockhex")
                    || lowPath.contains("kaizer_dynamic_icons") || lowPath.contains("kaizer_vanilla_icons")
                    || lowPath.contains("kaizer_dialogue") || lowPath.contains("/kzdlg/")) {
                continue;
            }
            Optional<JsonObject> opt = assets.readJson(p);
            if (opt.isEmpty() || !opt.get().has("providers")) continue;
            JsonArray providers = opt.get().getAsJsonArray("providers");
            for (JsonElement pe : providers) {
                if (!pe.isJsonObject()) continue;
                JsonObject po = pe.getAsJsonObject();
                if (!"bitmap".equals(str(po, "type"))) continue;
                String fileRef = str(po, "file");
                if (fileRef.isEmpty()) continue;
                String lowFile = fileRef.toLowerCase(Locale.ROOT);
                // Skip tooltips, HUDs, icons, and font character sheets
                if (lowFile.contains("tooltip") || lowFile.contains("betterhud")
                        || lowFile.contains("hud/") || lowFile.contains("zicons")
                        || lowFile.contains("font/ascii") || lowFile.contains("kzdlg")) {
                    continue;
                }
                JsonArray chars = po.getAsJsonArray("chars");
                if (chars == null || chars.size() != 1) continue;
                String row = chars.get(0).getAsString();
                if (row.codePointCount(0, row.length()) != 1) continue;
                int cp = row.codePointAt(0);
                // Must be PUA or non-ASCII custom glyph
                if (cp < 0xE000 && cp < 0x2000) continue;

                int providerH = po.has("height") && po.get("height").isJsonPrimitive() ? po.get("height").getAsInt() : 8;
                int providerAscent = po.has("ascent") && po.get("ascent").isJsonPrimitive() ? po.get("ascent").getAsInt() : 7;
                // Only large GUI panels (height >= 48)
                if (providerH < 48) continue;

                String[] nsF = PackAssetSource.splitId(fileRef);
                String texPath = "assets/" + nsF[0] + "/textures/" + nsF[1];
                if (!texPath.endsWith(".png")) texPath += ".png";
                byte[] bytes = assets.readBytes(texPath);
                if (bytes == null) continue;
                BufferedImage img;
                try {
                    img = ImageIO.read(new java.io.ByteArrayInputStream(bytes));
                } catch (IOException e) {
                    continue;
                }
                if (img == null || img.getWidth() < 80 || img.getHeight() < 40) continue;

                String stem = nsF[1];
                int sl = stem.lastIndexOf('/');
                if (sl >= 0) stem = stem.substring(sl + 1);
                if (stem.endsWith(".png")) stem = stem.substring(0, stem.length() - 4);
                String sym = new String(Character.toChars(cp));
                out.putIfAbsent(cp, new ExtractedGlyph(cp, sym, stem, p, img, bytes, providerH, providerAscent));
            }
        }
        return out;
    }

    private static Map<Integer, ConfigHint> extractGuiConfigHints(
            Path pluginsDir,
            Map<Integer, ExtractedGlyph> glyphs,
            Map<Character, Integer> spaceAdvances
    ) {
        Map<Integer, ConfigHint> hints = new HashMap<>();
        Map<String, Integer> aliasToCp = new HashMap<>();
        Map<String, Integer> stemToCp = new HashMap<>();
        for (ExtractedGlyph g : glyphs.values()) {
            String stem = g.name().toLowerCase(Locale.ROOT);
            stemToCp.putIfAbsent(stem, g.codepoint());
            aliasToCp.putIfAbsent(stem, g.codepoint());
        }

        List<Path> yamlPaths = new ArrayList<>();
        Set<String> skipDirs = Set.of(
                "kaizerconverter", "betterhud", "bettermodel", "modelengine", "mythicmobs",
                "worldedit", "worldguard", "coreprotect", "essentials", "viaversion",
                "protocollib", "packetevents", "placeholderapi", "spark", "geyser-spigot", "floodgate"
        );
        try (Stream<Path> dirs = Files.list(pluginsDir)) {
            for (Path sub : dirs.filter(Files::isDirectory).toList()) {
                String dn = sub.getFileName().toString().toLowerCase(Locale.ROOT);
                if (skipDirs.contains(dn)) continue;
                try (Stream<Path> walk = Files.walk(sub, 6)) {
                    walk.filter(Files::isRegularFile)
                            .filter(f -> {
                                String fn = f.getFileName().toString().toLowerCase(Locale.ROOT);
                                if (!fn.endsWith(".yml") && !fn.endsWith(".yaml")) return false;
                                try { return Files.size(f) <= 512_000L; } catch (IOException e) { return false; }
                            })
                            .forEach(yamlPaths::add);
                } catch (IOException ignored) {}
            }
        } catch (IOException ignored) {}

        record ParsedYaml(String relPath, YamlConfiguration yaml, boolean looksMenu) {}
        List<ParsedYaml> parsed = new ArrayList<>();

        for (Path yp : yamlPaths) {
            try {
                String raw = Files.readString(yp, StandardCharsets.UTF_8);
                boolean looksFont = raw.contains("font_images") || raw.contains("images:")
                        || (raw.contains("texture:") && (raw.contains("ascent:") || raw.contains("char:")));
                boolean looksMenu = raw.contains("title") || raw.contains("rows:") || raw.contains("size:")
                        || raw.contains("slots:") || raw.contains("inventory_type") || raw.contains("inventory-type");
                if (!looksFont && !looksMenu) continue;
                YamlConfiguration y = new YamlConfiguration();
                y.loadFromString(raw);
                String rel = pluginsDir.relativize(yp).toString().replace('\\', '/');
                parsed.add(new ParsedYaml(rel, y, looksMenu));
            } catch (Exception ignored) {}
        }

        // Pass 1: Glyph alias definitions (ItemsAdder font_images, CraftEngine images, Nexo/Oraxen glyphs)
        for (ParsedYaml py : parsed) {
            YamlConfiguration y = py.yaml();
            // ItemsAdder font_images
            if (y.isConfigurationSection("font_images")) {
                String ns = y.getString("info.namespace", "").toLowerCase(Locale.ROOT);
                ConfigurationSection fi = y.getConfigurationSection("font_images");
                for (String k : fi.getKeys(false)) {
                    ConfigurationSection o = fi.getConfigurationSection(k);
                    if (o == null) continue;
                    Integer cp = matchGlyphCp(o.getString("symbol"), o.getString("path"), glyphs, stemToCp);
                    if (cp == null) continue;
                    String lowK = k.toLowerCase(Locale.ROOT);
                    aliasToCp.put(lowK, cp);
                    if (!ns.isEmpty()) aliasToCp.put(ns + ":" + lowK, cp);
                    if (o.contains("y_position") || o.contains("scale_ratio")) {
                        ConfigHint h = hints.computeIfAbsent(cp, c -> new ConfigHint());
                        if (h.yOverride == null && o.isInt("y_position")) h.yOverride = o.getInt("y_position");
                        if (h.heightOverride == null && o.isInt("scale_ratio")) h.heightOverride = o.getInt("scale_ratio");
                        if (h.sourceFile.isEmpty()) h.sourceFile = py.relPath();
                    }
                }
            }
            // CraftEngine images:
            if (y.isConfigurationSection("images")) {
                ConfigurationSection im = y.getConfigurationSection("images");
                for (String fullId : im.getKeys(false)) {
                    ConfigurationSection o = im.getConfigurationSection(fullId);
                    if (o == null) continue;
                    Integer cp = matchGlyphCp(o.getString("char"), o.getString("file"), glyphs, stemToCp);
                    if (cp == null) continue;
                    String low = fullId.toLowerCase(Locale.ROOT);
                    aliasToCp.put(low, cp);
                    int col = low.indexOf(':');
                    if (col >= 0) aliasToCp.put(low.substring(col + 1), cp);
                }
            }
            // Nexo / Oraxen top-level glyph definitions
            for (String k : y.getKeys(false)) {
                ConfigurationSection o = y.getConfigurationSection(k);
                if (o == null || !o.isString("texture")) continue;
                Integer cp = matchGlyphCp(o.getString("char"), o.getString("texture"), glyphs, stemToCp);
                if (cp != null) aliasToCp.put(k.toLowerCase(Locale.ROOT), cp);
            }
        }

        // Pass 2: Menu YAML scan (DeluxeMenus, zMenu, zAuctionHouse, AuraSkills, CraftEngine, etc.)
        for (ParsedYaml py : parsed) {
            if (py.looksMenu()) {
                walkMenuSection(py.relPath(), py.yaml(), glyphs, aliasToCp, spaceAdvances, hints);
            }
        }
        return hints;
    }

    private static Integer matchGlyphCp(
            String symStr, String pathStr, Map<Integer, ExtractedGlyph> glyphs, Map<String, Integer> stemToCp
    ) {
        if (symStr != null && !symStr.isEmpty()) {
            int cp = symStr.codePointAt(0);
            if (glyphs.containsKey(cp)) return cp;
        }
        if (pathStr != null && !pathStr.isEmpty()) {
            String st = pathStr.replace('\\', '/');
            int sl = Math.max(st.lastIndexOf('/'), st.lastIndexOf(':'));
            if (sl >= 0) st = st.substring(sl + 1);
            if (st.endsWith(".png")) st = st.substring(0, st.length() - 4);
            return stemToCp.get(st.toLowerCase(Locale.ROOT));
        }
        return null;
    }

    private static void walkMenuSection(
            String relPath,
            ConfigurationSection sec,
            Map<Integer, ExtractedGlyph> glyphs,
            Map<String, Integer> aliasToCp,
            Map<Character, Integer> spaceAdvances,
            Map<Integer, ConfigHint> hints
    ) {
        Integer slots = detectSlots(sec);
        String title = null;
        for (String tk : new String[]{"menu_title", "title", "gui-title", "gui_title", "inventory-title", "inventory_title"}) {
            if (sec.isString(tk)) {
                title = sec.getString(tk);
                break;
            }
        }
        if (title == null && slots != null && sec.isString("name")) {
            title = sec.getString("name");
        }
        if (title != null && !title.isEmpty()) {
            for (int[] hit : parseTitleGlyphShifts(title, glyphs, aliasToCp, spaceAdvances)) {
                int cp = hit[0];
                Integer shift = hit[1] == Integer.MIN_VALUE ? (slots != null ? 0 : null) : hit[1];
                if (shift == null && slots == null) continue;
                ConfigHint h = hints.computeIfAbsent(cp, c -> new ConfigHint());
                if (h.shiftX == null && shift != null) {
                    h.shiftX = shift;
                    h.sourceFile = relPath;
                }
                if (h.slots == null && slots != null) {
                    h.slots = slots;
                    h.sourceFile = relPath;
                }
            }
        }
        for (String k : sec.getKeys(false)) {
            if (sec.isConfigurationSection(k)) {
                walkMenuSection(relPath, sec.getConfigurationSection(k), glyphs, aliasToCp, spaceAdvances, hints);
            }
        }
    }

    private static Integer detectSlots(ConfigurationSection sec) {
        for (String k : new String[]{"size", "slots", "gui-size", "gui_size", "inventory-size", "inventory_size"}) {
            if (sec.isInt(k)) {
                int s = sec.getInt(k);
                if (s == 9 || s == 18 || s == 27 || s == 36 || s == 45 || s == 54) return s;
            }
        }
        for (String k : new String[]{"rows", "chest-rows", "chest_rows", "lines"}) {
            if (sec.isInt(k)) {
                int r = sec.getInt(k);
                if (r >= 1 && r <= 6) return r * 9;
            }
        }
        return null;
    }

    private static List<int[]> parseTitleGlyphShifts(
            String title,
            Map<Integer, ExtractedGlyph> glyphs,
            Map<String, Integer> aliasToCp,
            Map<Character, Integer> spaceAdvances
    ) {
        List<int[]> out = new ArrayList<>();
        int accShift = 0;
        boolean sawShift = false;
        int i = 0;
        int len = title.length();
        while (i < len) {
            char c = title.charAt(i);
            if ((c == '&' || c == '\u00A7') && i + 1 < len) {
                i += (title.charAt(i + 1) == '#' && i + 7 < len) ? 8 : 2;
                continue;
            }
            if (c == '<') {
                int end = title.indexOf('>', i + 1);
                if (end > i) {
                    String low = title.substring(i + 1, end).toLowerCase(Locale.ROOT);
                    if (low.startsWith("shift:")) {
                        try { accShift += Integer.parseInt(low.substring(6).trim()); sawShift = true; } catch (NumberFormatException ignored) {}
                    } else if (low.startsWith("glyph:") || low.startsWith("image:")) {
                        String name = low.substring(low.indexOf(':') + 1).trim();
                        Integer cp = aliasToCp.get(name);
                        if (cp != null) out.add(new int[]{cp, sawShift ? accShift : Integer.MIN_VALUE});
                    }
                    i = end + 1;
                    continue;
                }
            }
            if (c == '%') {
                int end = title.indexOf('%', i + 1);
                if (end > i) {
                    String low = title.substring(i + 1, end).toLowerCase(Locale.ROOT);
                    String numRest = stripAnyPrefix(low, "img_offset_", "nexo_shift_", "oraxen_shift_", "shift_");
                    if (numRest != null) {
                        try { accShift += Integer.parseInt(numRest.trim()); sawShift = true; } catch (NumberFormatException ignored) {}
                        i = end + 1;
                        continue;
                    }
                    String aliasRest = stripAnyPrefix(low, "img_", "nexo_", "oraxen_", "glyph_");
                    if (aliasRest != null) {
                        Integer cp = aliasToCp.get(aliasRest.trim());
                        if (cp != null) {
                            out.add(new int[]{cp, sawShift ? accShift : Integer.MIN_VALUE});
                            i = end + 1;
                            continue;
                        }
                    }
                }
            }
            if (c == ':') {
                int end = title.indexOf(':', i + 1);
                if (end > i) {
                    String low = title.substring(i + 1, end).toLowerCase(Locale.ROOT);
                    if (low.startsWith("offset_")) {
                        try { accShift += Integer.parseInt(low.substring(7).trim()); sawShift = true; } catch (NumberFormatException ignored) {}
                        i = end + 1;
                        continue;
                    }
                    Integer cp = aliasToCp.get(low);
                    if (cp != null) {
                        out.add(new int[]{cp, sawShift ? accShift : Integer.MIN_VALUE});
                        i = end + 1;
                        continue;
                    }
                    if (!low.contains(" ") && end + 1 < len) {
                        int end2 = title.indexOf(':', end + 1);
                        if (end2 > end) {
                            String combined = low + ":" + title.substring(end + 1, end2).toLowerCase(Locale.ROOT);
                            Integer cp2 = aliasToCp.get(combined);
                            if (cp2 != null) {
                                out.add(new int[]{cp2, sawShift ? accShift : Integer.MIN_VALUE});
                                i = end2 + 1;
                                continue;
                            }
                        }
                    }
                }
            }
            Integer adv = spaceAdvances.get(c);
            if (adv != null) {
                accShift += adv;
                sawShift = true;
                i++;
                continue;
            }
            int cp = title.codePointAt(i);
            if (glyphs.containsKey(cp)) {
                out.add(new int[]{cp, sawShift ? accShift : Integer.MIN_VALUE});
            }
            i += Character.charCount(cp);
        }
        return out;
    }

    /** Exact port of KaizerStudio's 5-pass alpha-frame + Java ascent Chest GUI auto-alignment. */
    private static ChestGuiEntry autoAlignGlyph(
            ExtractedGlyph g, ConfigHint hint, int idx, Set<String> seenIds
    ) {
        int effHeight = (hint != null && hint.heightOverride != null && hint.heightOverride > 0)
                ? hint.heightOverride : g.providerHeight();
        int effAscent = (hint != null && hint.yOverride != null)
                ? hint.yOverride : g.providerAscent();

        int srcW = g.image().getWidth();
        int srcH = g.image().getHeight();
        int renderH = Math.max(48, Math.min(320, effHeight));
        int renderW = Math.max(48, Math.min(400, (int) Math.round(srcW * (renderH / (double) srcH))));

        // Scale to rendered pixel space for exact frame scanning
        BufferedImage scaled = new BufferedImage(renderW, renderH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D gg = scaled.createGraphics();
        gg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        gg.drawImage(g.image(), 0, 0, renderW, renderH, null);
        gg.dispose();

        // Pass 1: Row horizontal extents (ignoring noise < 24px wide)
        int[] rowLeft = new int[renderH];
        int[] rowRight = new int[renderH];
        int[] rowSpan = new int[renderH];
        int maxSpan = 0, visMinY = renderH, visMaxY = -1;

        for (int y = 0; y < renderH; y++) {
            int bestS = -1, bestE = -1, bestLen = 0;
            int curS = -1, curE = -1, gap = 0;
            for (int x = 0; x < renderW; x++) {
                int alpha = (scaled.getRGB(x, y) >>> 24) & 0xFF;
                if (alpha > 24) {
                    if (curS < 0) curS = x;
                    curE = x;
                    gap = 0;
                } else if (curS >= 0) {
                    gap++;
                    if (gap > 14) {
                        int span = curE - curS + 1;
                        if (span > bestLen) { bestLen = span; bestS = curS; bestE = curE; }
                        curS = -1; curE = -1; gap = 0;
                    }
                }
            }
            if (curS >= 0) {
                int span = curE - curS + 1;
                if (span > bestLen) { bestLen = span; bestS = curS; bestE = curE; }
            }
            if (bestLen >= 24) {
                rowLeft[y] = bestS;
                rowRight[y] = bestE;
                rowSpan[y] = bestLen;
                if (bestLen > maxSpan) maxSpan = bestLen;
                if (y < visMinY) visMinY = y;
                if (y > visMaxY) visMaxY = y;
            }
        }
        if (maxSpan < 100 || visMaxY < visMinY) return null; // Not a full chest GUI frame

        // Pass 2: Main 176px container frame bounds (rows >= 86% of max width)
        int frameMinY = visMinY, frameMaxY = visMaxY;
        double sumLeft = 0, sumRight = 0;
        int frameRows = 0, visMinX = renderW, visMaxX = -1;
        int wideThresh = Math.max(100, (int) Math.round(maxSpan * 0.86));
        for (int y = visMinY; y <= visMaxY; y++) {
            if (rowSpan[y] >= 24) {
                if (rowLeft[y] < visMinX) visMinX = rowLeft[y];
                if (rowRight[y] > visMaxX) visMaxX = rowRight[y];
            }
            if (rowSpan[y] >= wideThresh) {
                if (frameRows == 0) frameMinY = y;
                frameMaxY = y;
                sumLeft += rowLeft[y];
                sumRight += rowRight[y];
                frameRows++;
            }
        }
        double frameLeft, frameRight;
        if (frameRows >= 16) {
            frameLeft = sumLeft / frameRows;
            frameRight = sumRight / frameRows;
        } else {
            frameMinY = visMinY;
            frameMaxY = visMaxY;
            frameLeft = visMinX < renderW ? visMinX : rowLeft[visMinY];
            frameRight = visMaxX >= 0 ? visMaxX : rowRight[visMinY];
        }
        double frameCenterX = (frameLeft + frameRight + 1.0) * 0.5;
        int frameH = frameMaxY - frameMinY + 1;
        boolean hasPlayerInv = detectBottomPlayerInventory(scaled, renderW, renderH, frameLeft, frameMaxY, frameH);

        // Pass 3 & 4: Auto-detect slots (server YAML config takes priority, then visual height)
        int slots = 54;
        if (hint != null && hint.slots != null) {
            slots = hint.slots;
        } else if (hasPlayerInv) {
            int bestDiff = 999;
            for (int sKey : new int[]{9, 18, 27, 36, 45, 54}) {
                int diff = Math.abs(frameH - CHEST_HEIGHTS.get(sKey));
                if (diff < bestDiff) { bestDiff = diff; slots = sKey; }
            }
        } else {
            int estRows = Math.max(1, Math.min(6, (int) Math.round((frameH - 26.0) / 18.0)));
            slots = estRows * 9;
        }
        int chestH = CHEST_HEIGHTS.getOrDefault(slots, 220);

        // Pass 5: Exact Java -> Bedrock offsetX & offsetY
        boolean hasCfgX = hint != null && hint.shiftX != null;
        int ox = hasCfgX
                ? (int) Math.round((8 + hint.shiftX) + renderW * 0.5 - 88.0)
                : (int) Math.round(renderW * 0.5 - frameCenterX);

        int oy;
        int yTop = 17 - effAscent;
        int drawnTop = yTop + frameMinY;
        int drawnBot = yTop + frameMaxY + 1;
        boolean topOk = drawnTop >= -34 && drawnTop <= 26;
        boolean botOk = hasPlayerInv ? Math.abs(drawnBot - chestH) <= 22 : drawnBot >= 42;
        if (topOk && botOk) {
            oy = (int) Math.round(yTop + renderH * 0.5 - chestH * 0.5);
        } else if (hasPlayerInv) {
            int imgTop = chestH - (frameMaxY + 1);
            oy = (int) Math.round(imgTop + renderH * 0.5 - chestH * 0.5);
        } else {
            oy = (int) Math.round(renderH * 0.5 - frameMinY - chestH * 0.5);
        }

        String id = sanitize(g.name());
        if (id.isEmpty()) id = String.format("u%04x", g.codepoint());
        if (!seenIds.add(id)) {
            id = id + "_" + idx;
            seenIds.add(id);
        }
        return new ChestGuiEntry(id, g.symbol(), slots, ox, oy, renderW, renderH, 12, g.pngBytes());
    }

    /** Exact port of KaizerStudio j2b_gui_emoji.js::detectBottomPlayerInventory (bevel check on bottom 3x9 + hotbar). */
    private static boolean detectBottomPlayerInventory(
            BufferedImage img, int rw, int rh, double frameLeft, int frameMaxY, int frameH
    ) {
        if (frameH < 120) return false;
        int baseX = (int) Math.round(frameLeft) + 7;
        int[] relYs = {frameMaxY - 79, frameMaxY - 61, frameMaxY - 43, frameMaxY - 22};
        int matchedRows = 0;
        for (int targetY : relYs) {
            int bestRowHits = 0;
            for (int dy = -4; dy <= 4; dy++) {
                int sy = targetY + dy;
                if (sy < 1 || sy + 17 >= rh) continue;
                int colHits = 0;
                for (int c = 0; c < 9; c++) {
                    int sx = baseX + c * 18;
                    if (sx < 1 || sx + 17 >= rw) continue;
                    double tl = pixelLum(img, rw, rh, sx, sy);
                    double top = pixelLum(img, rw, rh, sx + 8, sy);
                    double mid = pixelLum(img, rw, rh, sx + 8, sy + 8);
                    double bot = pixelLum(img, rw, rh, sx + 8, sy + 17);
                    double br = pixelLum(img, rw, rh, sx + 17, sy + 17);
                    if (tl < 0 || mid < 0 || br < 0) continue;
                    if (top < mid - 12 && bot > mid + 12 && tl < br - 20) colHits++;
                }
                if (colHits > bestRowHits) bestRowHits = colHits;
            }
            if (bestRowHits >= 6) matchedRows++;
        }
        return matchedRows >= 3;
    }

    private static double pixelLum(BufferedImage img, int rw, int rh, int x, int y) {
        if (x < 0 || y < 0 || x >= rw || y >= rh) return -1;
        int argb = img.getRGB(x, y);
        if (((argb >>> 24) & 0xFF) < 40) return -1;
        return ((argb >> 16) & 0xFF) * 0.3 + ((argb >> 8) & 0xFF) * 0.59 + (argb & 0xFF) * 0.11;
    }

    private static JsonObject buildChestScreenJson(List<ChestGuiEntry> entries, Map<String, byte[]> zipFiles) {
        JsonObject root = new JsonObject();
        root.addProperty("namespace", "chest");

        JsonArray smallRefs = new JsonArray();
        JsonArray largeRefs = new JsonArray();
        List<String> stripSymbols = new ArrayList<>();

        for (ChestGuiEntry e : entries) {
            String ctrlId = "kz_gui_" + e.id();
            String texRel = "textures/zgui/chest_gui/" + ctrlId;
            zipFiles.put(texRel + ".png", e.pngBytes());

            String symEsc = escapeMolang(e.symbol());
            JsonObject img = new JsonObject();
            img.addProperty("type", "image");
            img.addProperty("texture", texRel);
            img.add("offset", numArr(e.offsetX(), e.offsetY()));
            img.add("size", numArr(e.width(), e.height()));
            img.addProperty("layer", e.layer());
            img.addProperty("alpha", 1.0);
            img.addProperty("$atext", "$container_title");
            img.addProperty("visible", "(not ($atext - '" + symEsc + "' = $atext))");
            root.add(ctrlId, img);

            JsonObject ref = new JsonObject();
            ref.add(ctrlId + "@chest." + ctrlId, new JsonObject());
            if (e.slots() <= 27) smallRefs.add(ref);
            else largeRefs.add(ref);

            if (!stripSymbols.contains(e.symbol())) stripSymbols.add(e.symbol());
        }

        // Strip row markers + custom GUI glyph chars from chest title label
        StringBuilder titleExpr = new StringBuilder(
                "($chest_title - '\u00A7z\u00A71\u00A7r' - '\u00A7z\u00A72\u00A7r' - '\u00A7z\u00A73\u00A7r'"
                        + " - '\u00A7z\u00A74\u00A7r' - '\u00A7z\u00A75\u00A7r' - '\u00A7z\u00A76\u00A7r'");
        for (String sym : stripSymbols) {
            titleExpr.append(" - '").append(escapeMolang(sym)).append("'");
        }
        titleExpr.append(')');

        JsonObject chestLabel = new JsonObject();
        chestLabel.addProperty("type", "label");
        chestLabel.add("offset", numArr(7, -1));
        chestLabel.addProperty("anchor_from", "top_left");
        chestLabel.addProperty("anchor_to", "top_left");
        chestLabel.addProperty("$chest_title", "$container_title");
        chestLabel.addProperty("text", titleExpr.toString());
        chestLabel.add("size", strArr("90%", "default"));
        chestLabel.addProperty("color", "$title_text_color");
        chestLabel.addProperty("layer", 2);
        root.add("chest_label", chestLabel);

        JsonObject gridItem = new JsonObject();
        gridItem.addProperty("$item_collection_name", "container_items");
        root.add("chest_grid_item@common.container_item", gridItem);

        // small_chest_grid & large_chest_grid
        root.add("small_chest_grid", buildChestGrid(false));
        root.add("large_chest_grid", buildChestGrid(true));
        root.add("small_chest_panel_top_half", buildTopHalf(false));
        root.add("large_chest_panel_top_half", buildTopHalf(true));

        // small_chest_panel & large_chest_panel
        root.add("small_chest_panel", buildChestPanel(false, smallRefs));
        root.add("large_chest_panel", buildChestPanel(true, largeRefs));

        JsonObject sid = new JsonObject();
        sid.add("offset", numArr(0, 0));
        root.add("selected_item_details@common.selected_item_details", sid);

        root.add("ender_chest_panel@chest.small_chest_panel", new JsonObject());
        root.add("shulker_box_panel@chest.small_chest_panel", new JsonObject());
        root.add("barrel_panel@chest.small_chest_panel", new JsonObject());

        root.add("small_chest_screen@common.inventory_screen_common", buildScreenDef("small_chest_panel", false));
        root.add("large_chest_screen@common.inventory_screen_common", buildScreenDef("large_chest_panel", false));
        root.add("ender_chest_screen@common.inventory_screen_common", buildScreenDef("ender_chest_panel", false));
        root.add("shulker_box_screen@chest.small_chest_screen", buildScreenDef("shulker_box_panel", true));
        root.add("barrel_screen@chest.small_chest_screen", buildScreenDef("barrel_panel", true));

        return root;
    }

    private static JsonObject buildChestGrid(boolean large) {
        JsonObject g = new JsonObject();
        g.addProperty("type", "grid");
        if (large) g.add("$offset", numArr(7, 10));
        g.add("$size", numArr(162, large ? 108 : 54));
        g.addProperty("$chest_title", "$container_title");
        g.addProperty("anchor_from", "top_left");
        g.addProperty("anchor_to", "top_left");
        g.add("$grid_dimensions", numArr(9, large ? 6 : 3));
        JsonArray vars = new JsonArray();
        if (large) {
            vars.add(gridVar("\u00A7z\u00A75\u00A7r", 5, 90));
            vars.add(gridVar("\u00A7z\u00A74\u00A7r", 4, 72));
        } else {
            vars.add(gridVar("\u00A7z\u00A72\u00A7r", 2, 36));
            vars.add(gridVar("\u00A7z\u00A71\u00A7r", 1, 18));
        }
        g.add("variables", vars);
        if (large) g.addProperty("offset", "$offset");
        g.addProperty("size", "$size");
        g.addProperty("grid_dimensions", "$grid_dimensions");
        g.addProperty("grid_item_template", "chest.chest_grid_item");
        g.addProperty("collection_name", "container_items");
        return g;
    }

    private static JsonObject gridVar(String marker, int rows, int h) {
        JsonObject v = new JsonObject();
        v.addProperty("requires", "(not (($chest_title - '" + marker + "') = $chest_title))");
        v.add("$grid_dimensions", numArr(9, rows));
        v.add("$size", numArr(162, h));
        return v;
    }

    private static JsonObject buildTopHalf(boolean large) {
        JsonObject p = new JsonObject();
        p.addProperty("type", "panel");
        JsonArray sz = new JsonArray();
        sz.add("100%");
        if (large) sz.add(132); else sz.add("50%");
        p.add("$size", sz);
        p.addProperty("$chest_title", "$container_title");
        JsonArray vars = new JsonArray();
        if (large) {
            vars.add(topHalfVar("\u00A7z\u00A75\u00A7r", 114));
            vars.add(topHalfVar("\u00A7z\u00A74\u00A7r", 96));
        } else {
            vars.add(topHalfVar("\u00A7z\u00A72\u00A7r", 54));
            vars.add(topHalfVar("\u00A7z\u00A71\u00A7r", 36));
        }
        p.add("variables", vars);
        p.addProperty("size", "$size");
        p.add("offset", numArr(0, 12));
        p.addProperty("anchor_to", "top_left");
        p.addProperty("anchor_from", "top_left");
        JsonArray kids = new JsonArray();
        kids.add(refObj("chest_label@chest.chest_label", new JsonObject()));
        if (large) {
            kids.add(refObj("large_chest_grid@chest.large_chest_grid", new JsonObject()));
        } else {
            JsonObject go = new JsonObject();
            go.add("offset", numArr(7, 9));
            kids.add(refObj("small_chest_grid@chest.small_chest_grid", go));
        }
        p.add("controls", kids);
        return p;
    }

    private static JsonObject topHalfVar(String marker, int h) {
        JsonObject v = new JsonObject();
        v.addProperty("requires", "(not (($chest_title - '" + marker + "') = $chest_title))");
        JsonArray sz = new JsonArray();
        sz.add("100%"); sz.add(h);
        v.add("$size", sz);
        return v;
    }

    private static JsonObject buildChestPanel(boolean large, JsonArray overlayRefs) {
        JsonObject p = new JsonObject();
        p.addProperty("type", "panel");
        JsonArray ctrls = new JsonArray();
        ctrls.add(refObj("container_gamepad_helpers@common.container_gamepad_helpers", new JsonObject()));
        JsonObject fly = new JsonObject(); fly.addProperty("layer", large ? 11 : 14);
        ctrls.add(refObj("flying_item_renderer@common.flying_item_renderer", fly));
        if (large) {
            JsonObject sd = new JsonObject(); sd.addProperty("control_name", "@chest.selected_item_details");
            ctrls.add(refObj("selected_item_details_factory@common.selected_item_details_factory", sd));
            JsonObject lk = new JsonObject(); lk.addProperty("control_name", "@common.item_lock_notification");
            ctrls.add(refObj("item_lock_notification_factory@common.item_lock_notification_factory", lk));
        } else {
            ctrls.add(refObj("selected_item_details_factory@common.selected_item_details_factory", new JsonObject()));
            ctrls.add(refObj("item_lock_notification_factory@common.item_lock_notification_factory", new JsonObject()));
        }
        for (JsonElement r : overlayRefs) ctrls.add(r);

        JsonObject rp = new JsonObject();
        rp.addProperty("layer", 1);
        rp.add("$size", numArr(176, large ? 220 : 166));
        rp.addProperty("$chest_title", "$container_title");
        JsonArray vars = new JsonArray();
        if (large) {
            vars.add(rootVar("\u00A7z\u00A75\u00A7r", 203));
            vars.add(rootVar("\u00A7z\u00A74\u00A7r", 186));
        } else {
            vars.add(rootVar("\u00A7z\u00A72\u00A7r", 149));
            vars.add(rootVar("\u00A7z\u00A71\u00A7r", 132));
        }
        rp.add("variables", vars);
        rp.addProperty("size", "$size");

        JsonArray rpKids = new JsonArray();
        rpKids.add(refObj("common_panel@common.common_panel", new JsonObject()));
        JsonObject cp = new JsonObject();
        cp.addProperty("type", "panel");
        cp.addProperty("layer", 5);
        JsonArray cpKids = new JsonArray();
        cpKids.add(refObj(large ? "large_chest_panel_top_half@chest.large_chest_panel_top_half"
                : "small_chest_panel_top_half@chest.small_chest_panel_top_half", new JsonObject()));
        cpKids.add(refObj("inventory_panel_bottom_half_with_label@common.inventory_panel_bottom_half_with_label", new JsonObject()));
        cpKids.add(refObj("hotbar_grid@common.hotbar_grid_template", new JsonObject()));
        cpKids.add(refObj("inventory_take_progress_icon_button@common.inventory_take_progress_icon_button", new JsonObject()));
        cp.add("controls", cpKids);
        rpKids.add(refObj("chest_panel", cp));
        rpKids.add(refObj("inventory_selected_icon_button@common.inventory_selected_icon_button", new JsonObject()));
        rpKids.add(refObj("gamepad_cursor@common.gamepad_cursor_button", new JsonObject()));
        rp.add("controls", rpKids);

        ctrls.add(refObj("root_panel@common.root_panel", rp));
        p.add("controls", ctrls);
        return p;
    }

    private static JsonObject rootVar(String marker, int h) {
        JsonObject v = new JsonObject();
        v.addProperty("requires", "(not (($chest_title - '" + marker + "') = $chest_title))");
        v.add("$size", numArr(176, h));
        return v;
    }

    private static JsonObject buildScreenDef(String panelName, boolean derived) {
        JsonObject s = new JsonObject();
        if (derived) {
            s.addProperty("$close_on_player_hurt", true);
        } else {
            s.addProperty("$close_on_player_hurt|default", true);
            s.addProperty("close_on_player_hurt", "$close_on_player_hurt");
        }
        JsonArray vars = new JsonArray();
        JsonObject desk = new JsonObject();
        desk.addProperty("requires", "$desktop_screen");
        desk.addProperty("$screen_content", "chest." + panelName);
        desk.addProperty("$screen_bg_content", "common.screen_background");
        vars.add(desk);
        JsonObject pock = new JsonObject();
        pock.addProperty("requires", "$pocket_screen");
        pock.addProperty("$screen_content", "pocket_containers." + panelName);
        vars.add(pock);
        s.add("variables", vars);
        return s;
    }

    private static String stripAnyPrefix(String s, String... prefixes) {
        for (String p : prefixes) {
            if (s.startsWith(p)) return s.substring(p.length());
        }
        return null;
    }

    private static String escapeMolang(String s) {
        return s.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static String sanitize(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_").replaceAll("^_+|_+$", "");
    }

    private static String str(JsonObject o, String k) {
        return (o != null && o.has(k) && o.get(k).isJsonPrimitive()) ? o.get(k).getAsString() : "";
    }

    private static JsonObject refObj(String key, JsonObject body) {
        JsonObject o = new JsonObject();
        o.add(key, body);
        return o;
    }

    private static JsonArray strArr(String... vals) {
        JsonArray a = new JsonArray();
        for (String v : vals) a.add(v);
        return a;
    }

    private static JsonArray numArr(int... vals) {
        JsonArray a = new JsonArray();
        for (int v : vals) a.add(v);
        return a;
    }
}
