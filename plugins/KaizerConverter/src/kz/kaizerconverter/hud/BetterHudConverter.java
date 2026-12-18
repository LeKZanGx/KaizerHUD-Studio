package kz.kaizerconverter.hud;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import kz.kaizerconverter.pack.PackAssetSource;
import kz.kaizerconverter.util.ReportWriter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Phase 4 — Zero-PC Auto-Converter for {@code BetterHud}:
 * <ol>
 *   <li>Scans {@code plugins/BetterHud/} ({@code huds/}, {@code layouts/}, {@code images/}, {@code assets/}).</li>
 *   <li>Maps BetterHud layout anchors, static/animated images, listener bars ({@code health}, {@code food},
 *       {@code armor}, {@code air}, {@code exp}), visibility conditions (gamemode, compass direction, etc.),
 *       and dynamic text placeholders into KaizerCore's native {@code plugins/KaizerCore/hud/hud.yml} (title channel).</li>
 *   <li>Slices BetterHud bar textures into 16 progressive step PNGs (and flipbook sprite sheets for animated frames)
 *       in Pure Java and builds {@code custom_hud.mcpack} using exact Bedrock JSON-UI {@code kz_hud_store} &
 *       {@code '%.Ns' * #kz_s} slicing syntax!</li>
 * </ol>
 */
public final class BetterHudConverter {

    public record ConvertSummary(int layoutsConverted, int imagesConverted, int barsConverted, int textSlots,
                                 Path hudYamlPath, Path mcpackPath) {}

    private record ImageDef(String name, String type, List<String> files, String listenerClass,
                            String splitType, String listenerValue, String listenerMax, int splitCount,
                            double scale) {}
    private record CustomBarSpec(String channel, String key, String currentExpr, String maxExpr) {}
    private record VisCond(String id, String papi, String operator, String value, boolean invert) {}
    private record PlacedImage(String anchor, int x, int y, int layer, String slug, String barChannel,
                               String barTexBase, int width, int height, int frameCount, List<String> condIds) {}
    private record PlacedHead(String anchor, int x, int y, int layer, int pixelSize, List<String> condIds) {}
    private record PlacedText(String anchor, int x, int y, int layer, String placeholderExpr,
                              double[] colorRgb, String align, boolean shadow, List<String> condIds) {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String TITLE_PREFIX = "@zelisce/custom_bossbars:";
    private static final int BAR_STEPS = 16;
    private static final int SLOT_PAD = 24;
    private static final Pattern BH_ANY_PLACEHOLDER = Pattern.compile("\\[([^\\[\\]]+)]");
    private static final Pattern HEX_TAG = Pattern.compile("<#([0-9a-fA-F]{6})>");
    private static final Pattern GRADIENT_TAG = Pattern.compile("<gradient:#([0-9a-fA-F]{6})[^>]*>");
    private static final Pattern ANY_MM_TAG = Pattern.compile("</?[a-zA-Z0-9_:#!-]+>");

    private BetterHudConverter() {}

    public static ConvertSummary convert(
            Path hudPluginDir,
            Path kaizerCoreHudDir,
            Path outputDir,
            int patchVersion,
            ReportWriter report
    ) throws IOException {
        return convert(hudPluginDir, kaizerCoreHudDir, outputDir, patchVersion, null, report);
    }

    /**
     * Universal Phase 4 HUD converter supporting **BetterHud**, **MythicHUD**, and **HappyHUD** automatically.
     * Detects the plugin layout from {@code hudPluginDir} and converts static/animated images, vanilla + custom RPG
     * listener bars (horizontal, vertical, or flipbook strips), player heads, dynamic PAPI text slots, conditions,
     * and custom 9-slot hotbar into KaizerCore {@code hud/hud.yml} + {@code custom_hud.mcpack}.
     */
    public static ConvertSummary convert(
            Path hudPluginDir,
            Path kaizerCoreHudDir,
            Path outputDir,
            int patchVersion,
            PackAssetSource packAssets,
            ReportWriter report
    ) throws IOException {
        if (hudPluginDir == null || !Files.isDirectory(hudPluginDir)) {
            return new ConvertSummary(0, 0, 0, 0, null, null);
        }
        Files.createDirectories(kaizerCoreHudDir);
        Files.createDirectories(outputDir);

        // Auto-detect MythicHUD / HappyHUD vs BetterHud
        boolean isBetterHud = Files.isDirectory(hudPluginDir.resolve("huds"))
                || Files.isDirectory(hudPluginDir.resolve("images"));
        boolean isMythicOrHappy = !isBetterHud && (
                Files.isDirectory(hudPluginDir.resolve("hud_assets"))
                        || Files.isDirectory(hudPluginDir.resolve("assets").resolve("hud"))
                        || Files.isDirectory(hudPluginDir.resolve("layout"))
                        || Files.isDirectory(hudPluginDir.resolve("layouts"))
        );

        List<PlacedImage> placedImages = new ArrayList<>();
        List<PlacedHead> placedHeads = new ArrayList<>();
        List<PlacedText> placedTexts = new ArrayList<>();
        Map<String, VisCond> visConds = new LinkedHashMap<>();
        Map<String, CustomBarSpec> customBars = new LinkedHashMap<>();
        Map<String, byte[]> packPngs = new LinkedHashMap<>();
        int[] counters = {0, 0}; // [0]=layoutsCount, [1]=barsCount

        if (isMythicOrHappy) {
            parseMythicOrHappyHud(hudPluginDir, packAssets, placedImages, placedTexts, visConds, customBars, packPngs, counters);
        } else {
            parseBetterHud(hudPluginDir, placedImages, placedHeads, placedTexts, visConds, customBars, packPngs, counters);
        }

        if (placedImages.isEmpty() && placedTexts.isEmpty() && placedHeads.isEmpty()) {
            return new ConvertSummary(0, 0, 0, 0, null, null);
        }

        // Slice custom 9-slot Hotbar & bundle mobile inventory button + transparent XP bar assets
        boolean hasCustomHotbar = extractCustomHotbarTextures(packAssets, packPngs);
        packPngs.putIfAbsent("textures/ui/xpbarempty.png", makeTransparentPng(13, 9));
        packPngs.putIfAbsent("textures/ui/elipses.png", makeTransparentPng(13, 5));
        packPngs.putIfAbsent("textures/ui/elipses1.png", makeMobileInvDotsPng());

        int barsLength = 5 * 6 + customBars.size() * 8;

        // Write plugins/KaizerCore/hud/hud.yml
        Path hudYaml = kaizerCoreHudDir.resolve("hud.yml");
        writeKaizerHudYaml(hudYaml, placedTexts, customBars, visConds, barsLength);

        // Build custom_hud.mcpack
        Path mcpack = outputDir.resolve("custom_hud.mcpack");
        buildBedrockHudPack(mcpack, placedImages, placedHeads, placedTexts, packPngs, barsLength, patchVersion);

        String kind = isMythicOrHappy ? "MythicHUD/HappyHUD" : "BetterHud";
        report.info(kind + " converted: " + counters[0] + " layout(s), " + placedImages.size()
                + " image(s), " + counters[1] + " dynamic bar(s) (" + customBars.size() + " custom RPG bar(s)), "
                + placedHeads.size() + " player head(s), " + placedTexts.size() + " text slot(s), "
                + visConds.size() + " condition(s)"
                + (hasCustomHotbar ? ", 9-slot custom hotbar" : "") + " -> hud.yml + " + mcpack.getFileName());
        return new ConvertSummary(counters[0], placedImages.size(), counters[1], placedTexts.size(), hudYaml, mcpack);
    }

    private static void parseBetterHud(
            Path betterHudDir,
            List<PlacedImage> placedImages,
            List<PlacedHead> placedHeads,
            List<PlacedText> placedTexts,
            Map<String, VisCond> visConds,
            Map<String, CustomBarSpec> customBars,
            Map<String, byte[]> packPngs,
            int[] counters
    ) throws IOException {
        Map<String, ImageDef> imageDefs = loadImageDefs(betterHudDir.resolve("images"));
        Map<String, Integer> headPixels = loadHeadPixels(betterHudDir.resolve("heads"));
        Map<String, ConfigurationSection> layouts = loadYamlSections(betterHudDir.resolve("layouts"));
        List<Map.Entry<String, ConfigurationSection>> chosenHuds = loadChosenHuds(betterHudDir.resolve("huds"));

        Path assetsDir = betterHudDir.resolve("assets");
        Map<String, Integer> imageFrameCounts = new LinkedHashMap<>();
        Map<String, Integer> barChannelUseCount = new LinkedHashMap<>();
        Map<String, String> customPlaceholders = loadCustomPlaceholders(betterHudDir.resolve("placeholders"));
        int yShift = legacyOffsetEnabled(betterHudDir.resolve("config.yml")) ? LEGACY_HOTBAR_OFFSET : 0;

        for (var hudEntry : chosenHuds) {
            ConfigurationSection hudSec = hudEntry.getValue();
            ConfigurationSection hudLayouts = hudSec.getConfigurationSection("layouts");
            if (hudLayouts == null) continue;

            for (String lKey : hudLayouts.getKeys(false)) {
                ConfigurationSection hl = hudLayouts.getConfigurationSection(lKey);
                if (hl == null) continue;
                String layoutName = hl.getString("name", "");
                ConfigurationSection layoutSec = layouts.get(layoutName);
                if (layoutSec == null) continue;
                if (layoutSec.isConfigurationSection("layout")) layoutSec = layoutSec.getConfigurationSection("layout");

                // HudImpl: the entry's x/y percent plus an optional nested gui: percent, plus a pixel: offset
                int ax = (int) Math.round(Math.max(0, Math.min(100, hl.getDouble("x", 0) + hl.getDouble("gui.x", 0))));
                int ay = (int) Math.round(Math.max(0, Math.min(100, hl.getDouble("y", 0) + hl.getDouble("gui.y", 0))));
                String anchor = anchorFromPercent(ax, ay);
                counters[0]++;

                // LayoutGroup: `offset` (default CENTER) shifts the whole layout by 0 / -max/2 / -max of its
                // widest image, `align` (default LEFT) moves each image inside that width.
                double maxW = layoutMaxImageWidth(layoutSec, imageDefs, assetsDir);
                String lOffset = layoutSec.getString("offset", "center").toLowerCase(Locale.ROOT);
                String lAlign = layoutSec.getString("align", "left").toLowerCase(Locale.ROOT);
                double lineOff = switch (lOffset) {
                    case "left" -> 0;
                    case "right" -> -maxW;
                    default -> -maxW / 2.0;
                };
                int baseX = (int) Math.round(hl.getDouble("pixel.x", 0) + lineOff);
                int baseY = (int) Math.round(hl.getDouble("pixel.y", 0)) + yShift;

                // Images inside this layout
                ConfigurationSection imgsSec = layoutSec.getConfigurationSection("images");
                if (imgsSec != null) {
                    for (String ik : imgsSec.getKeys(false)) {
                        ConfigurationSection is = imgsSec.getConfigurationSection(ik);
                        if (is == null) continue;
                        String imgName = is.getString("name", "");
                        ImageDef def = imageDefs.get(imgName);
                        if (def == null || def.files().isEmpty()) continue;

                        List<BufferedImage> frames = new ArrayList<>();
                        for (String fp : def.files()) {
                            BufferedImage bi = loadBetterHudImage(assetsDir, fp);
                            if (bi != null) frames.add(bi);
                        }
                        if (frames.isEmpty()) continue;

                        BufferedImage first = frames.get(0);
                        int layer = is.getInt("layer", 100);
                        double scale = is.getDouble("scale", 1.0);
                        if (scale <= 0.05 || scale > 10.0) scale = 1.0;
                        scale *= def.scale();
                        int w = Math.max(2, (int) Math.round(first.getWidth() * scale));
                        int h = Math.max(2, (int) Math.round(first.getHeight() * scale));
                        double moveIn = switch (lAlign) {
                            case "center" -> (maxW - w) / 2.0;
                            case "right" -> maxW - w;
                            default -> 0;
                        };
                        int ix = is.getInt("x", 0) + baseX + (int) Math.round(moveIn);
                        int iy = is.getInt("y", 0) + baseY;
                        List<String> condIds = parseConditions(is.getConfigurationSection("conditions"), visConds);

                        String barCh = null;
                        if ("listener".equals(def.type())) {
                            barCh = resolveBarChannel(def.listenerClass(), def.listenerValue(), def.listenerMax(), customBars);
                        }

                        if (barCh != null) {
                            int useIdx = barChannelUseCount.merge(barCh, 1, Integer::sum);
                            String texBase = useIdx == 1
                                    ? ("textures/hotbar/fill_" + barCh + "/horizontal/16/")
                                    : ("textures/hotbar/fill_" + barCh + "_" + useIdx + "/16/");
                            if (frames.size() > 1) {
                                sliceMultiFrameBar(frames, texBase, packPngs);
                            } else {
                                sliceBarFrames(first, texBase, def.splitType(), def.splitCount(), packPngs);
                            }
                            counters[1]++;
                            placedImages.add(new PlacedImage(anchor, ix, iy, layer, sanitize(def.name()),
                                    barCh, texBase, w, h, 1, condIds));
                        } else {
                            String slug = sanitize(def.name());
                            String texPath = "textures/kz_bh_hud/" + slug + ".png";
                            if (!packPngs.containsKey(texPath)) {
                                if (frames.size() > 1) {
                                    int n = Math.min(frames.size(), 16);
                                    int fw = first.getWidth(), fh = first.getHeight();
                                    BufferedImage sheet = new BufferedImage(fw * n, fh, BufferedImage.TYPE_INT_ARGB);
                                    Graphics2D g = sheet.createGraphics();
                                    for (int f = 0; f < n; f++) {
                                        g.drawImage(frames.get(f), f * fw, 0, fw, fh, null);
                                    }
                                    g.dispose();
                                    packPngs.put(texPath, toPngBytes(sheet));
                                    imageFrameCounts.put(slug, n);
                                } else {
                                    packPngs.put(texPath, toPngBytes(first));
                                    imageFrameCounts.put(slug, 1);
                                }
                            }
                            int frameCount = imageFrameCounts.getOrDefault(slug, 1);
                            placedImages.add(new PlacedImage(anchor, ix, iy, layer, slug,
                                    null, null, w, h, frameCount, condIds));
                        }
                    }
                }

                // Texts inside this layout
                ConfigurationSection textsSec = layoutSec.getConfigurationSection("texts");
                if (textsSec != null) {
                    for (String tk : textsSec.getKeys(false)) {
                        ConfigurationSection ts = textsSec.getConfigurationSection(tk);
                        if (ts == null) continue;
                        String pattern = ts.getString("pattern", "");
                        if (pattern == null || pattern.isBlank()) continue;

                        double[] rgb = extractColorRgb(pattern, ts.getString("color", "#ffffff"));
                        String papi = convertBetterHudPlaceholders(stripMiniMessage(pattern), customPlaceholders);
                        if (papi.isBlank()) continue;

                        int tx = ts.getInt("x", 0) + baseX;
                        int ty = ts.getInt("y", 0) + baseY;
                        int layer = ts.getInt("layer", 101);
                        String align = ts.getString("align", "left").toLowerCase(Locale.ROOT);
                        boolean shadow = ts.getBoolean("outline", false);
                        List<String> condIds = parseConditions(ts.getConfigurationSection("conditions"), visConds);
                        placedTexts.add(new PlacedText(anchor, tx, ty, layer, papi, rgb, align, shadow, condIds));
                    }
                }

                // Live 3D Player Heads inside this layout (`heads:` section)
                ConfigurationSection headsSec = layoutSec.getConfigurationSection("heads");
                if (headsSec != null) {
                    for (String hk : headsSec.getKeys(false)) {
                        ConfigurationSection hs = headsSec.getConfigurationSection(hk);
                        if (hs == null) continue;
                        String headName = hs.getString("name", "");
                        int pixel = headPixels.getOrDefault(headName, 2);
                        int hx = hs.getInt("x", 0) + baseX;
                        int hy = hs.getInt("y", 0) + baseY;
                        int layer = hs.getInt("layer", 100);
                        List<String> condIds = parseConditions(hs.getConfigurationSection("conditions"), visConds);
                        placedHeads.add(new PlacedHead(anchor, hx, hy, layer, Math.max(1, pixel), condIds));
                    }
                }
            }
        }
    }

    /**
     * Unified parser for both **MythicHUD** and **HappyHUD** (identical asset/layout/listener YAML schema).
     * Reads {@code config.yml} default layouts, {@code layout/} or {@code layouts/}, {@code hud_assets/} or
     * {@code assets/hud/}, and custom RPG {@code listeners/*.yml}.
     */
    private static void parseMythicOrHappyHud(
            Path rootDir,
            PackAssetSource packAssets,
            List<PlacedImage> placedImages,
            List<PlacedText> placedTexts,
            Map<String, VisCond> visConds,
            Map<String, CustomBarSpec> customBars,
            Map<String, byte[]> packPngs,
            int[] counters
    ) throws IOException {
        // 1. Load custom listeners from listeners/*.yml (e.g. mana, stamina, mmoexp, absorption)
        Map<String, String[]> customListeners = new LinkedHashMap<>();
        for (var e : loadYamlSections(rootDir.resolve("listeners")).entrySet()) {
            ConfigurationSection s = e.getValue();
            String val = normalizePapiExpr(s.getString("value", ""));
            String max = normalizePapiExpr(s.getString("max", ""));
            if (!val.isEmpty()) {
                customListeners.put(e.getKey().toLowerCase(Locale.ROOT), new String[]{val, max.isEmpty() ? "100" : max});
            }
        }

        // 2. Load HUD assets from hud_assets/ and assets/hud/
        Map<String, ConfigurationSection> hudAssets = new LinkedHashMap<>();
        hudAssets.putAll(loadYamlSections(rootDir.resolve("hud_assets")));
        hudAssets.putAll(loadYamlSections(rootDir.resolve("assets").resolve("hud")));

        // 3. Load layouts from layouts/ and layout/
        Map<String, ConfigurationSection> allLayouts = new LinkedHashMap<>();
        allLayouts.putAll(loadYamlSections(rootDir.resolve("layouts")));
        allLayouts.putAll(loadYamlSections(rootDir.resolve("layout")));

        // Respect config.yml layout.default list when present and matching loaded layouts
        List<String> activeLayoutNames = new ArrayList<>();
        Path cfgFile = rootDir.resolve("config.yml");
        if (Files.isRegularFile(cfgFile)) {
            YamlConfiguration cfg = YamlConfiguration.loadConfiguration(cfgFile.toFile());
            for (String n : cfg.getStringList("layout.default")) {
                if (allLayouts.containsKey(n) && !activeLayoutNames.contains(n)) activeLayoutNames.add(n);
            }
        }
        if (activeLayoutNames.isEmpty()) {
            activeLayoutNames.addAll(allLayouts.keySet());
        }

        // Index all PNG files under rootDir once for fast generic texture lookup
        Map<String, Path> pngIndex = indexPngFiles(rootDir);
        Map<String, Integer> barChannelUseCount = new LinkedHashMap<>();
        int imgCounter = 0;

        for (String layoutName : activeLayoutNames) {
            ConfigurationSection lSec = allLayouts.get(layoutName);
            if (lSec == null) continue;
            ConfigurationSection elems = lSec.getConfigurationSection("elements");
            if (elems == null) continue;
            counters[0]++;

            int elemOrder = 0;
            for (String ek : elems.getKeys(false)) {
                ConfigurationSection es = elems.getConfigurationSection(ek);
                if (es == null) continue;
                elemOrder++;
                String assetName = es.getString("asset", "");
                ConfigurationSection assetSec = hudAssets.get(assetName);
                if (assetSec == null) continue;
                ConfigurationSection layers = assetSec.getConfigurationSection("layers");
                if (layers == null) continue;

                // MythicHUD/HappyHUD: position.y = 0 is bottom, 100 is top; positive offset.y goes UP from bottom!
                double px = es.getDouble("position.x", 50.0);
                double py = es.getDouble("position.y", 0.0);
                String anchor = anchorFromPercent((int) Math.round(px), (int) Math.round(100.0 - py));
                boolean isTop = py >= 75.0;
                double baseOffX = es.getDouble("offset.x", 0.0);
                double baseOffY = es.getDouble("offset.y", 0.0);

                // Pre-scan asset layers for the primary bar listener so sibling text layers can resolve %fill-value% / %fill-max%
                String assetFillVal = "";
                String assetFillMax = "";
                for (String lk : layers.getKeys(false)) {
                    ConfigurationSection ls = layers.getConfigurationSection(lk);
                    if (ls == null || !ls.isConfigurationSection("function")) continue;
                    String ln = ls.getString("function.listener", "").trim().toLowerCase(Locale.ROOT);
                    if (ln.isEmpty()) continue;
                    String[] resolved = resolveListenerValueMax(ln, customListeners);
                    if (resolved != null) {
                        assetFillVal = resolved[0];
                        assetFillMax = resolved[1];
                        break;
                    }
                }

                // In MythicHUD/HappyHUD, earlier layers in YAML render ON TOP of later layers!
                List<String> layerKeys = new ArrayList<>(layers.getKeys(false));
                int totalLayers = layerKeys.size();
                for (int li = 0; li < totalLayers; li++) {
                    String lk = layerKeys.get(li);
                    ConfigurationSection ls = layers.getConfigurationSection(lk);
                    if (ls == null) continue;

                    double lox = ls.getDouble("offset.x", 0.0);
                    double loy = ls.getDouble("offset.y", 0.0);
                    int bx = (int) Math.round(baseOffX + lox);
                    int by = isTop
                            ? (int) Math.round(baseOffY + loy)
                            : -(int) Math.round(baseOffY + loy);
                    int zLayer = 100 + elemOrder * 2 + (totalLayers - li);

                    // Text layer
                    String rawText = ls.getString("text", "");
                    if (rawText != null && !rawText.isBlank()) {
                        double[] rgb = extractColorRgb(rawText, ls.getString("color", "white"));
                        String cleaned = stripMiniMessage(rawText);
                        if (!assetFillVal.isEmpty()) cleaned = cleaned.replace("%fill-value%", assetFillVal);
                        if (!assetFillMax.isEmpty()) cleaned = cleaned.replace("%fill-max%", assetFillMax);
                        String papi = convertBetterHudPlaceholders(cleaned);
                        if (!papi.isBlank()) {
                            String align = ls.getString("align", es.getString("align", "left")).toLowerCase(Locale.ROOT);
                            boolean shadow = ls.getBoolean("outlined", false);
                            placedTexts.add(new PlacedText(anchor, bx, by, zLayer + 5, papi, rgb, align, shadow, List.of()));
                        }
                        continue;
                    }

                    // Texture layer
                    String texRel = ls.isConfigurationSection("texture")
                            ? ls.getString("texture.path", "")
                            : ls.getString("texture", "");
                    if (texRel == null || texRel.isBlank()) continue;
                    BufferedImage bi = resolveMythicTexture(texRel, pngIndex, packAssets);
                    if (bi == null) continue;

                    ConfigurationSection fn = ls.getConfigurationSection("function");
                    String listener = fn != null ? fn.getString("listener", "").trim().toLowerCase(Locale.ROOT) : "";
                    int increment = fn != null ? fn.getInt("increment", 0) : 0;
                    String orientation = fn != null ? fn.getString("orientation", "horizontal").trim().toLowerCase(Locale.ROOT) : "horizontal";
                    boolean reverse = fn != null && fn.getBoolean("reverse", false);

                    String barCh = null;
                    if (!listener.isEmpty()) {
                        String[] customSpec = customListeners.get(listener);
                        if (customSpec != null) {
                            barCh = resolveBarChannel("placeholder", customSpec[0], customSpec[1], customBars);
                        } else {
                            barCh = resolveBarChannel(listener, null, null, customBars);
                        }
                    }

                    if (barCh != null) {
                        int useIdx = barChannelUseCount.merge(barCh, 1, Integer::sum);
                        String texBase = useIdx == 1
                                ? ("textures/hotbar/fill_" + barCh + "/horizontal/16/")
                                : ("textures/hotbar/fill_" + barCh + "_" + useIdx + "/16/");
                        String dir = "vertical".equals(orientation)
                                ? (reverse ? "top" : "bottom")
                                : (reverse ? "right" : "left");
                        int[] frameDims = sliceBarFrames(bi, texBase, dir, increment, packPngs);
                        counters[1]++;
                        placedImages.add(new PlacedImage(anchor, bx, by, zLayer, sanitize(assetName + "_" + lk),
                                barCh, texBase, frameDims[0], frameDims[1], 1, List.of()));
                    } else {
                        imgCounter++;
                        String slug = sanitize(assetName + "_" + lk + "_" + imgCounter);
                        String texPath = "textures/kz_bh_hud/" + slug + ".png";
                        packPngs.putIfAbsent(texPath, toPngBytes(bi));
                        placedImages.add(new PlacedImage(anchor, bx, by, zLayer, slug,
                                null, null, Math.max(2, bi.getWidth()), Math.max(2, bi.getHeight()), 1, List.of()));
                    }
                }
            }
        }
    }

    private static List<Map.Entry<String, ConfigurationSection>> loadChosenHuds(Path hudsDir) {
        List<Map.Entry<String, ConfigurationSection>> custom = new ArrayList<>();
        List<Map.Entry<String, ConfigurationSection>> defaults = new ArrayList<>();
        if (hudsDir == null || !Files.isDirectory(hudsDir)) return custom;
        try (Stream<Path> s = Files.walk(hudsDir)) {
            for (Path p : s.filter(Files::isRegularFile)
                    .filter(f -> {
                        String fn = f.getFileName().toString().toLowerCase(Locale.ROOT);
                        return fn.endsWith(".yml") && !fn.startsWith("-");
                    }).sorted().toList()) {
                String fn = p.getFileName().toString().toLowerCase(Locale.ROOT);
                boolean defaultFile = fn.equals("default-hud.yml") || fn.equals("default_hud.yml");
                YamlConfiguration y = YamlConfiguration.loadConfiguration(p.toFile());
                for (String k : y.getKeys(false)) {
                    if (!y.isConfigurationSection(k)) continue;
                    boolean defaultKey = defaultFile
                            || k.equalsIgnoreCase("default_hud")
                            || k.equalsIgnoreCase("default-hud")
                            || k.equalsIgnoreCase("test_hud");
                    Map.Entry<String, ConfigurationSection> entry = Map.entry(k, y.getConfigurationSection(k));
                    if (defaultKey) defaults.add(entry);
                    else custom.add(entry);
                }
            }
        } catch (IOException ignored) {}
        return custom.isEmpty() ? defaults : custom;
    }

    private static List<String> parseConditions(ConfigurationSection condSec, Map<String, VisCond> registry) {
        List<String> ids = new ArrayList<>();
        if (condSec == null) return ids;
        for (String ck : condSec.getKeys(false)) {
            ConfigurationSection cs = condSec.getConfigurationSection(ck);
            if (cs == null) continue;
            String first = cs.getString("first", "").trim();
            String second = cs.getString("second", "").trim();
            String op = cs.getString("operation", "==").trim();
            if (first.isEmpty()) continue;

            // Convert BetterHud "papi:player_gamemode" -> "%player_gamemode%"
            String papi = first;
            if (papi.startsWith("papi:")) {
                papi = "%" + papi.substring(5).trim() + "%";
            } else if (!papi.startsWith("%")) {
                papi = "%" + papi + "%";
            }
            // Strip surrounding quotes from BetterHud "'SURVIVAL'"
            String val = second;
            if ((val.startsWith("'") && val.endsWith("'")) || (val.startsWith("\"") && val.endsWith("\""))) {
                val = val.substring(1, val.length() - 1);
            }
            boolean invert = "!=".equals(op);
            String normOp = invert ? "==" : op;
            if (!normOp.equals("==") && !normOp.equals("<") && !normOp.equals("<=")
                    && !normOp.equals(">") && !normOp.equals(">=")) {
                normOp = "==";
            }

            String key = papi + "|" + normOp + "|" + val + "|" + invert;
            VisCond vc = registry.get(key);
            if (vc == null) {
                String id = String.format("v%02d", registry.size() + 1);
                vc = new VisCond(id, papi, normOp, val, invert);
                registry.put(key, vc);
            }
            if (!ids.contains(vc.id())) ids.add(vc.id());
        }
        return ids;
    }

    private static void writeKaizerHudYaml(
            Path hudYaml,
            List<PlacedText> texts,
            Map<String, CustomBarSpec> customBars,
            Map<String, VisCond> visConds,
            int barsLength
    ) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# Auto-generated by KaizerConverter Universal HUD Engine (BetterHud / MythicHUD / HappyHUD)\n");
        sb.append("bossbar:\n");
        sb.append("  enabled: true\n");
        sb.append("  update-interval: 5\n");
        sb.append("  length-unit: bytes\n");
        sb.append("  channel: title\n");
        sb.append("  channel-resend-ticks: 100\n");
        sb.append("  bars-length: ").append(barsLength).append("\n");
        sb.append("  bars:\n");
        sb.append("    health_bar:\n");
        sb.append("      text: \"@1%kaizerbar_hpprefix%%kaizerbar_hp%\"\n");
        sb.append("      pad-length: 6\n");
        sb.append("    food_bar:\n");
        sb.append("      text: \"@2%kaizerbar_foodprefix%%kaizerbar_food%\"\n");
        sb.append("      pad-length: 6\n");
        sb.append("    armor_bar:\n");
        sb.append("      text: \"@3ka%kaizerbar_armor%\"\n");
        sb.append("      pad-length: 6\n");
        sb.append("    oxygen_bar:\n");
        sb.append("      text: \"@4ko%kaizerbar_oxy%\"\n");
        sb.append("      pad-length: 6\n");
        sb.append("    exp_bar:\n");
        sb.append("      text: \"@5ex%kaizerbar_exp%\"\n");
        sb.append("      pad-length: 6\n");
        int barIdx = 5;
        for (CustomBarSpec cb : customBars.values()) {
            barIdx++;
            sb.append("    custom_bar_").append(cb.key()).append(":\n");
            sb.append("      text: \"@").append(barIdx).append(cb.channel()).append("%kaizerbar_").append(cb.key()).append("%\"\n");
            sb.append("      pad-length: 8\n");
        }
        sb.append("  slots:\n");
        if (texts.isEmpty()) {
            sb.append("    slot_1:\n");
            sb.append("      text: \"\u00A7z%player_level%\"\n");
            sb.append("      pad-length: ").append(SLOT_PAD).append("\n");
        } else {
            for (int i = 0; i < texts.size(); i++) {
                String expr = texts.get(i).placeholderExpr().replace("\"", "\\\"");
                sb.append("    slot_").append(i + 1).append(":\n");
                sb.append("      text: \"\u00A7z").append(expr).append("\"\n");
                sb.append("      pad-length: ").append(SLOT_PAD).append("\n");
            }
        }
        sb.append("\nbar-steps: ").append(BAR_STEPS).append("\n\n");
        sb.append("status-prefix:\n");
        sb.append("  health:\n");
        sb.append("    default: \"kh\"\n");
        sb.append("  food:\n");
        sb.append("    default: \"kf\"\n\n");
        sb.append("stats:\n");
        sb.append("  health:\n");
        sb.append("    max: \"%kaizerbar_maxhp%\"\n");
        sb.append("    current: \"%kaizerbar_currenthp%\"\n");
        sb.append("  food:\n");
        sb.append("    max: \"%kaizerbar_maxfood%\"\n");
        sb.append("    current: \"%kaizerbar_currentfood%\"\n");
        sb.append("  armor:\n");
        sb.append("    max: \"%kaizerbar_maxarmor%\"\n");
        sb.append("    current: \"%kaizerbar_currentarmor%\"\n");
        sb.append("  oxygen:\n");
        sb.append("    max: \"%kaizerbar_maxoxy%\"\n");
        sb.append("    current: \"%kaizerbar_currentoxy%\"\n\n");
        sb.append("custom_status:\n");
        sb.append("  exp:\n");
        sb.append("    title_pre: \"ex\"\n");
        sb.append("    papi: \"%player_exp%\"\n");
        sb.append("    max: \"1\"\n");
        sb.append("    current: \"%kaizerbar_currentexp%\"\n");
        for (CustomBarSpec cb : customBars.values()) {
            sb.append("  ").append(cb.key()).append(":\n");
            sb.append("    title_pre: \"").append(cb.channel()).append("\"\n");
            sb.append("    papi: \"").append(cb.currentExpr().replace("\"", "\\\"")).append("\"\n");
            sb.append("    max: \"").append(cb.maxExpr().replace("\"", "\\\"")).append("\"\n");
            sb.append("    current: \"").append(cb.currentExpr().replace("\"", "\\\"")).append("\"\n");
        }
        if (!visConds.isEmpty()) {
            sb.append("\nvisibility-conditions:\n");
            for (VisCond vc : visConds.values()) {
                sb.append("  ").append(vc.id()).append(":\n");
                sb.append("    papi: \"").append(vc.papi().replace("\"", "\\\"")).append("\"\n");
                sb.append("    operator: \"").append(vc.operator().replace("\"", "\\\"")).append("\"\n");
                sb.append("    value: \"").append(vc.value().replace("\"", "\\\"")).append("\"\n");
                sb.append("    invert: ").append(vc.invert()).append("\n");
            }
        }
        Files.writeString(hudYaml, sb.toString(), StandardCharsets.UTF_8);
    }

    private static void buildBedrockHudPack(
            Path outMcpack,
            List<PlacedImage> images,
            List<PlacedHead> heads,
            List<PlacedText> texts,
            Map<String, byte[]> packPngs,
            int barsLength,
            int patchVersion
    ) throws IOException {
        Path tmp = outMcpack.resolveSibling(outMcpack.getFileName() + ".tmp");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmp))) {
            writeUtf8(zos, "manifest.json", buildManifest(patchVersion));
            writeUtf8(zos, "ui/hud_screen.json", buildHudScreenJson(images, heads, texts, barsLength));
            for (Map.Entry<String, byte[]> e : packPngs.entrySet()) {
                writeBytes(zos, e.getKey(), e.getValue());
            }
        }
        Files.move(tmp, outMcpack, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Generates {@code ui/hud_screen.json} in namespace {@code hud} using the exact proven
     * KaizerHUD Studio {@code kz_hud_store}, {@code paper_doll_renderer}, 9-slot custom hotbar,
     * mobile {@code kz_inventory_button}, and {@code ('%.Es' * #kz_s) - ('%.Ss' * #kz_s)} slicing.
     */
    private static String buildHudScreenJson(List<PlacedImage> images, List<PlacedHead> heads, List<PlacedText> texts, int barsLength) {
        JsonObject root = new JsonObject();
        root.addProperty("namespace", "hud");

        JsonObject customHudPanel = new JsonObject();
        customHudPanel.addProperty("type", "panel");
        customHudPanel.addProperty("anchor_from", "top_left");
        customHudPanel.addProperty("anchor_to", "top_left");
        customHudPanel.add("size", strArr("100%", "100%"));
        JsonArray controls = new JsonArray();

        int idx = 0;
        int animIdx = 0;
        for (PlacedImage pi : images) {
            idx++;
            String barCh = pi.barChannel();
            if (barCh != null && pi.barTexBase() != null) {
                for (int step = 1; step <= BAR_STEPS; step++) {
                    JsonObject img = new JsonObject();
                    img.addProperty("type", "image");
                    img.addProperty("texture", pi.barTexBase() + step);
                    img.addProperty("anchor_from", pi.anchor());
                    img.addProperty("anchor_to", "top_left");
                    img.add("offset", numArr(pi.x(), pi.y()));
                    img.add("size", numArr(pi.width(), pi.height()));
                    img.addProperty("layer", Math.max(100, pi.layer()));
                    img.addProperty("bilinear", false);

                    String tokAmp = barCh + step + "&";
                    String tokAt = barCh + step + "@";
                    String barExpr = "((not ((#bossName - '" + tokAmp + "') = #bossName)) or (not ((#bossName - '" + tokAt + "') = #bossName)))";
                    String visExpr = combineConditions(barExpr, pi.condIds());

                    JsonArray binds = new JsonArray();
                    binds.add(storeBind());
                    binds.add(viewBind(visExpr, "#visible"));
                    img.add("bindings", binds);

                    JsonObject wrap = new JsonObject();
                    wrap.add("bar_" + idx + "_" + step, img);
                    controls.add(wrap);
                }
            } else {
                String slug = pi.slug();
                JsonObject img = new JsonObject();
                img.addProperty("type", "image");
                img.addProperty("texture", "textures/kz_bh_hud/" + slug);
                img.addProperty("anchor_from", pi.anchor());
                img.addProperty("anchor_to", "top_left");
                img.add("offset", numArr(pi.x(), pi.y()));
                img.add("size", numArr(pi.width(), pi.height()));
                img.addProperty("layer", Math.max(99, pi.layer()));
                img.addProperty("bilinear", false);

                if (pi.frameCount() > 1) {
                    animIdx++;
                    String animName = "kz_bh_anim_" + animIdx;
                    JsonObject anim = new JsonObject();
                    anim.addProperty("anim_type", "flip_book");
                    anim.add("initial_uv", numArr(0, 0));
                    anim.addProperty("frame_count", pi.frameCount());
                    anim.addProperty("frame_step", pi.width());
                    anim.addProperty("fps", 5);
                    anim.addProperty("reversible", false);
                    anim.addProperty("easing", "linear");
                    root.add(animName, anim);

                    img.add("uv_size", numArr(pi.width(), pi.height()));
                    img.addProperty("uv", "@hud." + animName);
                    img.addProperty("disable_anim_fast_forward", true);
                }

                String baseExpr = "(not ((#bossName - '@') = #bossName))";
                String visExpr = combineConditions(baseExpr, pi.condIds());
                JsonArray binds = new JsonArray();
                binds.add(storeBind());
                binds.add(viewBind(visExpr, "#visible"));
                img.add("bindings", binds);

                JsonObject wrap = new JsonObject();
                wrap.add("img_" + idx, img);
                controls.add(wrap);
            }
        }

        // Live 3D Player Heads (clipped paper_doll_renderer matching KaizerHUD Studio codegen.rs)
        for (int i = 0; i < heads.size(); i++) {
            PlacedHead ph = heads.get(i);
            double headW = ph.pixelSize() * 8.0;
            double headH = round2(headW * 0.8856);
            double dollW = round2(headW * 2.143);
            double dollH = round2(headW * 5.857);
            double dollOx = round2(headW * 0.029);
            double dollOy = round2(headW * 0.514);

            JsonObject headPanel = new JsonObject();
            headPanel.addProperty("type", "panel");
            headPanel.addProperty("anchor_from", ph.anchor());
            headPanel.addProperty("anchor_to", "top_left");
            headPanel.addProperty("clips_children", true);
            headPanel.add("size", doubleArr(headW, headH));
            headPanel.addProperty("layer", Math.max(100, ph.layer()));
            headPanel.add("offset", doubleArr(round2(ph.x() - 1.0), round2(ph.y() + 0.92)));

            JsonObject renderer = new JsonObject();
            renderer.addProperty("type", "custom");
            renderer.addProperty("renderer", "paper_doll_renderer");
            renderer.add("size", doubleArr(dollW, dollH));
            renderer.add("offset", doubleArr(dollOx, dollOy));
            JsonArray rKids = new JsonArray();
            JsonObject rw = new JsonObject();
            rw.add("kz_player_head_" + (i + 1) + "_renderer", renderer);
            rKids.add(rw);
            headPanel.add("controls", rKids);

            JsonArray hBinds = new JsonArray();
            hBinds.add(storeBind());
            hBinds.add(viewBind(combineConditions("(not ((#bossName - '@') = #bossName))", ph.condIds()), "#visible"));
            headPanel.add("bindings", hBinds);

            JsonObject wrap = new JsonObject();
            wrap.add("kz_player_head_" + (i + 1), headPanel);
            controls.add(wrap);
        }

        // Dynamic text slots: slice #kz_s starting at barsLength, SLOT_PAD (24) bytes each
        int byteCursor = barsLength;
        for (int i = 0; i < texts.size(); i++) {
            PlacedText pt = texts.get(i);
            int sliceStart = byteCursor;
            int sliceEnd = byteCursor + SLOT_PAD;
            byteCursor = sliceEnd;

            JsonObject slotPanel = new JsonObject();
            slotPanel.addProperty("type", "panel");
            slotPanel.addProperty("anchor_from", pt.anchor());
            slotPanel.addProperty("anchor_to", "top_left");
            slotPanel.add("offset", numArr(pt.x(), pt.y()));
            slotPanel.add("size", numArr(1, 1));

            String lblAnchor = switch (pt.align()) {
                case "center" -> "center";
                case "right" -> "top_right";
                default -> "top_left";
            };
            JsonObject lbl = new JsonObject();
            lbl.addProperty("type", "label");
            lbl.addProperty("text", "#text");
            lbl.add("size", strArr("default", "default"));
            lbl.addProperty("anchor_from", lblAnchor);
            lbl.addProperty("anchor_to", lblAnchor);
            lbl.add("offset", numArr(0, 0));
            lbl.add("color", doubleArr(pt.colorRgb()[0], pt.colorRgb()[1], pt.colorRgb()[2]));
            lbl.addProperty("shadow", pt.shadow());
            lbl.addProperty("font_size", "normal");
            lbl.addProperty("localize", false);
            lbl.addProperty("layer", Math.max(101, pt.layer()));

            JsonArray binds = new JsonArray();
            binds.add(storeBind());
            binds.add(viewBind("((#bossName - '\u00A7r" + TITLE_PREFIX + "') - '" + TITLE_PREFIX + "')", "#kz_s"));
            binds.add(viewBind("(('%." + sliceEnd + "s' * #kz_s) - ('%." + sliceStart + "s' * #kz_s))", "#string"));
            binds.add(viewBind("(#string - '&')", "#text"));
            if (!pt.condIds().isEmpty()) {
                binds.add(viewBind(combineConditions("(not ((#bossName - '@') = #bossName))", pt.condIds()), "#visible"));
            } else {
                binds.add(viewBind("(not ((#bossName - '@') = #bossName))", "#visible"));
            }
            lbl.add("bindings", binds);

            JsonArray pKids = new JsonArray();
            JsonObject lw = new JsonObject();
            lw.add("label", lbl);
            pKids.add(lw);
            slotPanel.add("controls", pKids);

            JsonObject wrap = new JsonObject();
            wrap.add("slot_" + (i + 1), slotPanel);
            controls.add(wrap);
        }

        customHudPanel.add("controls", controls);
        root.add("custom_hud_panel", customHudPanel);

        // Factory wrapper
        JsonObject factory = new JsonObject();
        factory.addProperty("type", "panel");
        factory.add("size", strArr("100%", "100%"));
        JsonArray fKids = new JsonArray();
        JsonObject fInst = new JsonObject();
        fInst.add("kz_hud_instance@hud.custom_hud_panel", new JsonObject());
        fKids.add(fInst);
        factory.add("controls", fKids);
        root.add("custom_hud_factory", factory);

        // Inject custom_hud_factory + kz_hud_store into root_panel
        JsonObject rootPanel = new JsonObject();
        JsonArray mods = new JsonArray();

        JsonObject modHud = new JsonObject();
        modHud.addProperty("array_name", "controls");
        modHud.addProperty("operation", "insert_front");
        JsonObject hudVal = new JsonObject();
        hudVal.add("custom_hud_factory@hud.custom_hud_factory", new JsonObject());
        modHud.add("value", hudVal);
        mods.add(modHud);

        JsonObject modInv = new JsonObject();
        modInv.addProperty("array_name", "controls");
        modInv.addProperty("operation", "insert_front");
        JsonObject invVal = new JsonObject();
        invVal.add("kz_inventory_button@hud.kz_inventory_button", new JsonObject());
        modInv.add("value", invVal);
        mods.add(modInv);

        JsonObject modStore = new JsonObject();
        modStore.addProperty("array_name", "controls");
        modStore.addProperty("operation", "insert_back");
        JsonObject storeVal = new JsonObject();
        storeVal.add("kz_hud_store@hud.kz_hud_store", new JsonObject());
        modStore.add("value", storeVal);
        mods.add(modStore);

        rootPanel.add("modifications", mods);
        root.add("root_panel", rootPanel);

        // Hide vanilla XP bar + configure 9-slot custom hotbar & mobile inventory button (exact Studio codegen.rs)
        addHotbarAndMobileInvControls(root, !heads.isEmpty());

        // Hide the raw @zelisce/custom_bossbars title from vanilla center screen title
        JsonObject titlePanel = new JsonObject();
        JsonArray tBinds = new JsonArray();
        JsonObject tb1 = new JsonObject();
        tb1.addProperty("binding_name", "#hud_title_text_string");
        tb1.addProperty("binding_type", "global");
        tBinds.add(tb1);
        tBinds.add(viewBind("((#hud_title_text_string - '@zelisce/custom_bossbars') = #hud_title_text_string)", "#visible"));
        titlePanel.add("bindings", tBinds);
        root.add("hud_title_text", titlePanel);

        // Persistent store capturing #hud_title_text_string whenever it carries @zelisce/custom_bossbars
        JsonObject store = new JsonObject();
        store.addProperty("type", "panel");
        store.add("size", numArr(0, 0));
        JsonObject bag = new JsonObject();
        bag.addProperty("#kz_saved", "");
        store.add("property_bag", bag);
        JsonArray sBinds = new JsonArray();
        JsonObject sb1 = new JsonObject();
        sb1.addProperty("binding_name", "#hud_title_text_string");
        sb1.addProperty("binding_type", "global");
        sBinds.add(sb1);
        JsonObject sb2 = new JsonObject();
        sb2.addProperty("binding_name", "#hud_title_text_string");
        sb2.addProperty("binding_name_override", "#kz_saved");
        sb2.addProperty("binding_type", "global");
        sb2.addProperty("binding_condition", "visibility_changed");
        sBinds.add(sb2);
        sBinds.add(viewBind(
                "((not (#hud_title_text_string = #kz_saved)) and (not ((#hud_title_text_string - '@zelisce/custom_bossbars') = #hud_title_text_string)))",
                "#visible"));
        store.add("bindings", sBinds);
        root.add("kz_hud_store", store);

        return GSON.toJson(root);
    }

    private static void addHotbarAndMobileInvControls(JsonObject root, boolean hideDefaultPaperDoll) {
        // 1. Hide vanilla XP bar on both desktop and touch/mobile
        JsonObject botDesk = new JsonObject();
        botDesk.addProperty("type", "panel");
        botDesk.addProperty("anchor_from", "bottom_middle");
        botDesk.addProperty("anchor_to", "bottom_middle");
        botDesk.add("size", numArr(180, 50));
        JsonArray deskKids = new JsonArray();
        JsonObject expHide = new JsonObject();
        JsonArray hideB = new JsonArray(); hideB.add(viewBind("(false)", "#visible"));
        expHide.add("bindings", hideB);
        JsonObject expWrap = new JsonObject(); expWrap.add("exp_rend@exp_progress_bar_and_hotbar", expHide);
        deskKids.add(expWrap);
        botDesk.add("controls", deskKids);
        root.add("centered_gui_elements_at_bottom_middle", botDesk);

        JsonObject botTouch = new JsonObject();
        botTouch.addProperty("type", "panel");
        botTouch.addProperty("anchor_from", "bottom_middle");
        botTouch.addProperty("anchor_to", "bottom_middle");
        botTouch.add("size", numArr(180, 51));
        JsonArray touchKids = new JsonArray();
        JsonObject expHideT = new JsonObject();
        expHideT.addProperty("anchor_from", "bottom_middle");
        expHideT.addProperty("anchor_to", "bottom_middle");
        expHideT.add("bindings", hideB.deepCopy());
        JsonObject expWrapT = new JsonObject(); expWrapT.add("exp_rend@exp_progress_bar_and_hotbar", expHideT);
        touchKids.add(expWrapT);
        JsonObject expRes = new JsonObject();
        JsonArray resB = new JsonArray();
        JsonObject rb1 = new JsonObject(); rb1.addProperty("binding_name", "#is_creative_mode"); rb1.addProperty("binding_name_override", "#visible");
        JsonObject rb2 = new JsonObject(); rb2.addProperty("binding_name", "#hotbar_is_resizable"); rb2.addProperty("binding_name_override", "#visible");
        resB.add(rb1); resB.add(rb2); resB.add(viewBind("(false)", "#visible"));
        expRes.add("bindings", resB);
        JsonObject resWrap = new JsonObject(); resWrap.add("exp_rend_resizable@exp_progress_bar_and_hotbar_pocket", expRes);
        touchKids.add(resWrap);
        botTouch.add("controls", touchKids);
        root.add("centered_gui_elements_at_bottom_middle_touch", botTouch);

        // 2. Remove default top-left paper doll when HUD has a custom player head
        if (hideDefaultPaperDoll) {
            JsonObject cge = new JsonObject();
            cge.addProperty("type", "panel");
            JsonArray cgeMods = new JsonArray();
            JsonObject rmDesk = new JsonObject();
            rmDesk.addProperty("array_name", "controls");
            rmDesk.addProperty("operation", "remove");
            rmDesk.addProperty("control_name", "hud_player_rend_desktop");
            cgeMods.add(rmDesk);
            cge.add("modifications", cgeMods);
            root.add("centered_gui_elements", cge);

            JsonObject ncge = new JsonObject();
            JsonArray ncgeMods = new JsonArray();
            JsonObject rmPock = new JsonObject();
            rmPock.addProperty("array_name", "controls");
            rmPock.addProperty("operation", "remove");
            rmPock.addProperty("control_name", "hud_player_rend_pocket");
            ncgeMods.add(rmPock);
            ncge.add("modifications", ncgeMods);
            root.add("not_centered_gui_elements", ncge);
        }

        // 3. Clean hotbar wrapper + transparent XP progress bar textures + selection below item icon
        JsonObject hotbar = new JsonObject();
        hotbar.addProperty("type", "panel");
        hotbar.addProperty("anchor_from", "bottom_middle");
        hotbar.addProperty("anchor_to", "bottom_middle");
        JsonArray hbKids = new JsonArray();
        JsonObject hbCh = new JsonObject(); hbCh.add("hotbar_chooser@hotbar_chooser", new JsonObject());
        hbKids.add(hbCh);
        hotbar.add("controls", hbKids);
        root.add("hotbar", hotbar);

        for (String xpKey : new String[]{"empty_progress_bar", "progress_bar_nub", "full_progress_bar"}) {
            JsonObject xp = new JsonObject();
            xp.addProperty("type", "image");
            xp.addProperty("texture", "textures/ui/xpbarempty");
            root.add(xpKey, xp);
        }

        JsonObject selImg = new JsonObject();
        selImg.addProperty("layer", 2);
        root.add("hotbar_slot_selected_image", selImg);

        // 4. Mobile Inventory "..." button cleanly positioned right of the 9-slot hotbar
        JsonObject invBtn = new JsonObject();
        invBtn.addProperty("type", "panel");
        invBtn.addProperty("anchor_from", "bottom_middle");
        invBtn.addProperty("anchor_to", "bottom_middle");
        invBtn.add("offset", numArr(107, -2));
        invBtn.add("size", numArr(20, 22));
        invBtn.addProperty("layer", 5);
        JsonArray ibBinds = new JsonArray();
        JsonObject ib1 = new JsonObject();
        ib1.addProperty("binding_name", "#is_pocket_screen");
        ib1.addProperty("binding_name_override", "#visible");
        ib1.addProperty("binding_type", "global");
        ibBinds.add(ib1);
        invBtn.add("bindings", ibBinds);

        JsonObject btn = new JsonObject();
        btn.add("size", strArr("100%", "100%"));
        btn.addProperty("prevent_touch_input", true);
        btn.addProperty("draggable", "both");
        JsonArray bMaps = new JsonArray();
        JsonObject bm = new JsonObject();
        bm.addProperty("from_button_id", "button.menu_select");
        bm.addProperty("to_button_id", "button.hotbar_inventory_button");
        bm.addProperty("mapping_type", "pressed");
        bm.addProperty("button_up_right_of_first_refusal", true);
        bMaps.add(bm);
        btn.add("button_mappings", bMaps);
        JsonArray btnKids = new JsonArray();
        JsonObject iconRef = new JsonObject(); iconRef.add("size", numArr(16, 16));
        JsonObject iconW = new JsonObject(); iconW.add("kz_inventory_icon@hud.kz_inventory_icon", iconRef);
        btnKids.add(iconW);
        btn.add("controls", btnKids);
        JsonArray invKids = new JsonArray();
        JsonObject btnW = new JsonObject(); btnW.add("button@common.button", btn);
        invKids.add(btnW);
        invBtn.add("controls", invKids);
        root.add("kz_inventory_button", invBtn);

        JsonObject invIcon = new JsonObject();
        invIcon.addProperty("type", "image");
        invIcon.add("size", numArr(16, 16));
        invIcon.addProperty("texture", "textures/ui/elipses1");
        root.add("kz_inventory_icon", invIcon);

        // Hide default "..." slot inside the 9-slot hotbar so all 9 slots align symmetrically
        JsonObject elip = new JsonObject();
        elip.addProperty("type", "panel");
        JsonObject transp = new JsonObject();
        transp.addProperty("type", "image");
        transp.add("size", strArr("100%", "100%"));
        transp.addProperty("texture", "textures/ui/elipses");
        transp.addProperty("alpha", 0);
        JsonArray ek = new JsonArray();
        JsonObject tw = new JsonObject(); tw.add("transparent_overlay", transp);
        ek.add(tw);
        elip.add("controls", ek);
        JsonArray eb = new JsonArray();
        JsonObject eb1 = new JsonObject();
        eb1.addProperty("binding_name", "#hotbar_elipses_left_visible");
        eb1.addProperty("binding_name_override", "#visible");
        eb1.addProperty("binding_type", "global");
        eb.add(eb1);
        eb.add(viewBind("(false)", "#visible"));
        elip.add("bindings", eb);
        root.add("hotbar_elipses_panel_right_content", elip);
    }

    /** Extracts & slices Java custom hotbar (182x22) + selection (24x24) into Bedrock textures/ui/hotbar_0..8.png. */
    private static boolean extractCustomHotbarTextures(PackAssetSource packAssets, Map<String, byte[]> packPngs) {
        if (packAssets == null) return false;
        try {
            BufferedImage hotbar = packAssets.readTexture("minecraft:gui/sprites/hud/hotbar");
            BufferedImage selection = packAssets.readTexture("minecraft:gui/sprites/hud/hotbar_selection");
            if (hotbar == null) {
                // Fallback to legacy Java widgets.png (top 182x22 = hotbar, (0,22,24,24) = selection)
                BufferedImage widgets = packAssets.readTexture("minecraft:gui/widgets");
                if (widgets != null && widgets.getWidth() >= 182 && widgets.getHeight() >= 46) {
                    hotbar = widgets.getSubimage(0, 0, 182, 22);
                    if (selection == null) selection = widgets.getSubimage(0, 22, 24, 24);
                }
            }
            if (hotbar == null || hotbar.getWidth() < 180 || hotbar.getHeight() < 20) return false;

            int h = Math.min(22, hotbar.getHeight());
            int xStart = hotbar.getWidth() >= 182 ? 1 : 0;
            for (int i = 0; i < 9; i++) {
                int sx = Math.min(hotbar.getWidth() - 1, xStart + i * 20);
                int sw = Math.min(20, hotbar.getWidth() - sx);
                BufferedImage slot = new BufferedImage(20, 22, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = slot.createGraphics();
                g.drawImage(hotbar, 0, 0, sw, h, sx, 0, sx + sw, h, null);
                g.dispose();
                packPngs.put("textures/ui/hotbar_" + i + ".png", toPngBytes(slot));
            }
            if (selection != null) {
                BufferedImage sel = new BufferedImage(24, 24, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = sel.createGraphics();
                g.drawImage(selection, 0, 0, Math.min(24, selection.getWidth()), Math.min(24, selection.getHeight()), null);
                g.dispose();
                packPngs.put("textures/ui/selected_hotbar_slot.png", toPngBytes(sel));
            }
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static Map<String, Integer> loadHeadPixels(Path headsDir) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (var e : loadYamlSections(headsDir).entrySet()) {
            out.put(e.getKey(), Math.max(1, e.getValue().getInt("pixel", 2)));
        }
        return out;
    }

    private static byte[] makeTransparentPng(int w, int h) throws IOException {
        return toPngBytes(new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB));
    }

    /** Crisp 14x4 3-dot icon for the mobile inventory button (matches Studio's elipses1.png). */
    private static byte[] makeMobileInvDotsPng() throws IOException {
        BufferedImage img = new BufferedImage(14, 4, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        int[] xs = {1, 6, 11};
        for (int x : xs) {
            g.setColor(new Color(20, 24, 34, 220));
            g.fillRect(x - 1, 0, 4, 4);
            g.setColor(new Color(240, 244, 255, 255));
            g.fillRect(x, 1, 2, 2);
        }
        g.dispose();
        return toPngBytes(img);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String combineConditions(String baseExpr, List<String> condIds) {
        String cur = baseExpr;
        for (String cid : condIds) {
            cur = "(" + cur + " and (not ((#bossName - '@" + cid + "') = #bossName)))";
        }
        return cur;
    }

    private static JsonObject storeBind() {
        JsonObject o = new JsonObject();
        o.addProperty("binding_type", "view");
        o.addProperty("source_control_name", "kz_hud_store");
        o.addProperty("source_property_name", "(#kz_saved - '@zelisce/custom_bossbars:~off')");
        o.addProperty("target_property_name", "#bossName");
        return o;
    }

    /**
     * Slices either a single bar PNG (left/right/bottom/top fill) OR a vertical flipbook progress strip
     * (e.g. HappyHUD/MythicHUD {@code xp_flipbook.png} with {@code increment > 1}) into 16 Bedrock frames.
     *
     * @return {@code [frameWidth, frameHeight]} of each output step PNG
     */
    private static int[] sliceBarFrames(
            BufferedImage src,
            String texBase,
            String dir,
            int splitHint,
            Map<String, byte[]> packPngs
    ) throws IOException {
        int w = src.getWidth(), h = src.getHeight();

        // Detect pre-baked vertical flipbook progress strip (e.g. increment=50 stacked vertically)
        if (splitHint > 1 && h >= splitHint * 2 && (h % splitHint == 0 || h / (double) Math.max(1, w) >= 2.0)) {
            int frameH = Math.max(1, h / splitHint);
            int totalFrames = Math.max(1, h / frameH);
            if (totalFrames >= 2 && frameH <= h / 2) {
                for (int step = 1; step <= BAR_STEPS; step++) {
                    String path = texBase + step + ".png";
                    if (packPngs.containsKey(path)) continue;
                    int fi = Math.min(totalFrames - 1, (int) Math.round((step / (double) BAR_STEPS) * (totalFrames - 1)));
                    BufferedImage frame = new BufferedImage(w, frameH, BufferedImage.TYPE_INT_ARGB);
                    Graphics2D g = frame.createGraphics();
                    g.drawImage(src, 0, 0, w, frameH, 0, fi * frameH, w, fi * frameH + frameH, null);
                    g.dispose();
                    packPngs.put(path, toPngBytes(frame));
                }
                return new int[]{Math.max(2, w), Math.max(2, frameH)};
            }
        }

        String d = dir == null ? "left" : dir.toLowerCase(Locale.ROOT);
        boolean vertical = "bottom".equals(d) || "up".equals(d) || "top".equals(d) || "down".equals(d);
        boolean reverse = "right".equals(d) || "top".equals(d) || "down".equals(d);

        for (int step = 1; step <= BAR_STEPS; step++) {
            String path = texBase + step + ".png";
            if (packPngs.containsKey(path)) continue;
            BufferedImage frame = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = frame.createGraphics();
            if (vertical) {
                int fillH = Math.max(1, (int) Math.round(h * (step / (double) BAR_STEPS)));
                if (reverse) {
                    // top -> bottom
                    g.drawImage(src, 0, 0, w, fillH, 0, 0, w, fillH, null);
                } else {
                    // bottom -> top
                    int sy = h - fillH;
                    g.drawImage(src, 0, sy, w, h, 0, sy, w, h, null);
                }
            } else {
                int fillW = Math.max(1, (int) Math.round(w * (step / (double) BAR_STEPS)));
                if (reverse) {
                    // right -> left
                    int sx = w - fillW;
                    g.drawImage(src, sx, 0, w, h, sx, 0, w, h, null);
                } else {
                    // left -> right
                    g.drawImage(src, 0, 0, fillW, h, 0, 0, fillW, h, null);
                }
            }
            g.dispose();
            packPngs.put(path, toPngBytes(frame));
        }
        return new int[]{Math.max(2, w), Math.max(2, h)};
    }

    /** Maps a multi-file listener bar sequence onto 16 discrete Bedrock bar steps. */
    private static void sliceMultiFrameBar(List<BufferedImage> frames, String texBase, Map<String, byte[]> packPngs) throws IOException {
        int total = frames.size();
        for (int step = 1; step <= BAR_STEPS; step++) {
            String path = texBase + step + ".png";
            if (packPngs.containsKey(path)) continue;
            int fi = Math.min(total - 1, (int) Math.round((step / (double) BAR_STEPS) * (total - 1)));
            packPngs.put(path, toPngBytes(frames.get(fi)));
        }
    }

    private static Map<String, ImageDef> loadImageDefs(Path imagesDir) {
        Map<String, ImageDef> out = new LinkedHashMap<>();
        for (var e : loadYamlSections(imagesDir).entrySet()) {
            ConfigurationSection s = e.getValue();
            String type = s.getString("type", "single").toLowerCase(Locale.ROOT);
            List<String> files = new ArrayList<>();
            String single = s.getString("file", "");
            if (single != null && !single.isBlank()) {
                files.add(single.trim());
            } else if (s.isList("files")) {
                for (String raw : s.getStringList("files")) {
                    if (raw == null || raw.isBlank()) continue;
                    String f = raw.trim();
                    int col = f.lastIndexOf(':');
                    if (col > 0 && f.substring(col + 1).matches("\\d+")) f = f.substring(0, col);
                    files.add(f);
                }
            }
            String listenerCls = s.getString("setting.listener.class", "");
            String listenerVal = s.getString("setting.listener.value", "");
            String listenerMax = s.getString("setting.listener.max", "");
            String splitType = s.getString("split-type", "left");
            int splitCount = s.getInt("split", 0);
            if (!files.isEmpty()) {
                double defScale = s.getDouble("scale", 1.0);
                if (defScale <= 0.05 || defScale > 10.0) defScale = 1.0;
                out.put(e.getKey(), new ImageDef(e.getKey(), type, files,
                        listenerCls.trim().toLowerCase(Locale.ROOT), splitType,
                        listenerVal, listenerMax, splitCount, defScale));
            }
        }
        return out;
    }

    /**
     * Resolves any vanilla or custom RPG bar listener (BetterHud / MythicHUD / HappyHUD) into a 2-char
     * KaizerCore HUD bar channel ({@code kh, kf, ka, ko, ex} or dynamic {@code c1..c9} registered in {@code custom_status}).
     */
    private static String resolveBarChannel(
            String listenerClass,
            String valueExpr,
            String maxExpr,
            Map<String, CustomBarSpec> customBars
    ) {
        String builtIn = barChannelOf(listenerClass);
        if (builtIn != null) return builtIn;
        if (listenerClass == null || listenerClass.isBlank()) return null;

        String lc = listenerClass.trim().toLowerCase(Locale.ROOT);
        String cur = normalizePapiExpr(valueExpr);
        String max = normalizePapiExpr(maxExpr);

        if (cur.isEmpty()) {
            // Built-in RPG plugin listener shortcuts
            if (lc.contains("mmocore") && lc.contains("mana")) {
                cur = "%mmocore_mana%"; max = "%mmocore_stat_max_mana%";
            } else if (lc.contains("mmocore") && lc.contains("stamina")) {
                cur = "%mmocore_stamina%"; max = "%mmocore_stat_max_stamina%";
            } else if (lc.contains("mmocore") && (lc.contains("exp") || lc.contains("level"))) {
                cur = "%mmocore_experience%"; max = "%mmocore_next_level%";
            } else if ((lc.contains("auraskills") || lc.contains("aurelium")) && lc.contains("mana")) {
                cur = "%auraskills_mana%"; max = "%auraskills_mana_max%";
            } else if (lc.equals("mana")) {
                cur = "%mmocore_mana%"; max = "%mmocore_stat_max_mana%";
            } else if (lc.equals("stamina")) {
                cur = "%mmocore_stamina%"; max = "%mmocore_stat_max_stamina%";
            } else if (lc.equals("saturation")) {
                cur = "%player_saturation%"; max = "20";
            } else if (lc.equals("absorption")) {
                cur = "%player_absorption%"; max = "20";
            } else {
                return null;
            }
        }
        if (max.isEmpty()) max = "100";

        String dedupKey = cur + "|" + max;
        CustomBarSpec existing = customBars.get(dedupKey);
        if (existing != null) return existing.channel();
        int n = customBars.size() + 1;
        String ch = "c" + n;
        customBars.put(dedupKey, new CustomBarSpec(ch, ch, cur, max));
        return ch;
    }

    private static String normalizePapiExpr(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        // Strip BetterHud type casts like "(number)papi:mmocore_mana" or "(int)..."
        s = s.replaceAll("^\\([a-zA-Z]+\\)\\s*", "");
        if (s.startsWith("papi:")) {
            return "%" + s.substring(5).trim() + "%";
        }
        return convertBetterHudPlaceholders(s);
    }

    private static String stripMiniMessage(String raw) {
        if (raw == null) return "";
        return ANY_MM_TAG.matcher(raw).replaceAll("");
    }

    private static Map<String, Path> indexPngFiles(Path rootDir) {
        Map<String, Path> out = new LinkedHashMap<>();
        try (Stream<Path> s = Files.walk(rootDir)) {
            for (Path p : s.filter(Files::isRegularFile)
                    .filter(f -> f.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png"))
                    .sorted().toList()) {
                String rel = rootDir.relativize(p).toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                out.put(rel, p);
            }
        } catch (IOException ignored) {}
        return out;
    }

    private static BufferedImage resolveMythicTexture(String texRel, Map<String, Path> pngIndex, PackAssetSource packAssets) {
        String clean = texRel.replace('\\', '/').toLowerCase(Locale.ROOT);
        while (clean.startsWith("/")) clean = clean.substring(1);
        if (!clean.endsWith(".png")) clean += ".png";
        String bareName = clean.contains("/") ? clean.substring(clean.lastIndexOf('/') + 1) : clean;

        // 1. Exact suffix match inside HUD plugin folder (source-pack/..., pack/..., textures/..., assets/...)
        for (Map.Entry<String, Path> e : pngIndex.entrySet()) {
            if (e.getKey().endsWith("/" + clean) || e.getKey().equals(clean)) {
                try { return ImageIO.read(e.getValue().toFile()); } catch (IOException ignored) {}
            }
        }
        // 2. Strip leading "assets/" prefix and retry suffix match
        if (clean.startsWith("assets/")) {
            String noAssets = clean.substring("assets/".length());
            for (Map.Entry<String, Path> e : pngIndex.entrySet()) {
                if (e.getKey().endsWith("/" + noAssets) || e.getKey().equals(noAssets)) {
                    try { return ImageIO.read(e.getValue().toFile()); } catch (IOException ignored) {}
                }
            }
        }
        // 3. Unique filename match inside HUD plugin folder
        for (Map.Entry<String, Path> e : pngIndex.entrySet()) {
            if (e.getKey().endsWith("/" + bareName) || e.getKey().equals(bareName)) {
                try { return ImageIO.read(e.getValue().toFile()); } catch (IOException ignored) {}
            }
        }
        // 4. Fallback to server resource pack
        if (packAssets != null) {
            String noExt = clean.substring(0, clean.length() - 4);
            BufferedImage bi = packAssets.readTexture("mythichud:" + noExt);
            if (bi == null) bi = packAssets.readTexture("happyhud:" + noExt);
            if (bi != null) return bi;
        }
        return null;
    }

    private static Map<String, ConfigurationSection> loadYamlSections(Path dir) {
        Map<String, ConfigurationSection> out = new LinkedHashMap<>();
        if (dir == null || !Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.filter(Files::isRegularFile)
                    .filter(f -> {
                        String fn = f.getFileName().toString().toLowerCase(Locale.ROOT);
                        return fn.endsWith(".yml") && !fn.startsWith("-");
                    }).sorted().toList()) {
                YamlConfiguration y = YamlConfiguration.loadConfiguration(p.toFile());
                for (String k : y.getKeys(false)) {
                    if (y.isConfigurationSection(k)) out.put(k, y.getConfigurationSection(k));
                }
            }
        } catch (IOException ignored) {}
        return out;
    }

    private static BufferedImage loadBetterHudImage(Path assetsDir, String rel) {
        if (assetsDir == null || rel == null || rel.isBlank()) return null;
        String clean = rel.replace('\\', '/');
        while (clean.startsWith("/")) clean = clean.substring(1);
        Path direct = assetsDir.resolve(clean);
        if (Files.isRegularFile(direct)) {
            try { return ImageIO.read(direct.toFile()); } catch (IOException ignored) {}
        }
        Path inTextures = assetsDir.resolve("textures").resolve(clean);
        if (Files.isRegularFile(inTextures)) {
            try { return ImageIO.read(inTextures.toFile()); } catch (IOException ignored) {}
        }
        return null;
    }

    private static double[] extractColorRgb(String pattern, String fallbackColor) {
        String p = pattern == null ? "" : pattern;
        Matcher m = HEX_TAG.matcher(p);
        String hex = m.find() ? m.group(1) : null;
        if (hex == null) {
            Matcher gm = GRADIENT_TAG.matcher(p);
            if (gm.find()) hex = gm.group(1);
        }
        if (hex == null) {
            String fb = fallbackColor == null ? "ffffff" : fallbackColor.replace("#", "").trim().toLowerCase(Locale.ROOT);
            hex = switch (fb) {
                case "white" -> "ffffff";
                case "black" -> "000000";
                case "red" -> "ff5555";
                case "dark_red" -> "aa0000";
                case "gold" -> "ffaa00";
                case "yellow" -> "ffff55";
                case "green" -> "55ff55";
                case "dark_green" -> "00aa00";
                case "aqua" -> "55ffff";
                case "dark_aqua" -> "00aaaa";
                case "blue" -> "5555ff";
                case "dark_blue" -> "0000aa";
                case "light_purple" -> "ff55ff";
                case "dark_purple" -> "aa00aa";
                case "gray", "grey" -> "aaaaaa";
                case "dark_gray", "dark_grey" -> "555555";
                default -> fb;
            };
        }
        if (hex.length() != 6) return new double[]{1.0, 1.0, 1.0};
        try {
            int rgb = Integer.parseInt(hex, 16);
            double r = Math.round(((rgb >> 16) & 255) / 255.0 * 100.0) / 100.0;
            double g = Math.round(((rgb >> 8) & 255) / 255.0 * 100.0) / 100.0;
            double b = Math.round((rgb & 255) / 255.0 * 100.0) / 100.0;
            return new double[]{r, g, b};
        } catch (NumberFormatException e) {
            return new double[]{1.0, 1.0, 1.0};
        }
    }

    private static String[] resolveListenerValueMax(String listener, Map<String, String[]> customListeners) {
        if (customListeners.containsKey(listener)) return customListeners.get(listener);
        return switch (listener) {
            case "health", "hp" -> new String[]{"%player_health_rounded%", "%player_max_health_rounded%"};
            case "food", "hunger" -> new String[]{"%player_food_level%", "20"};
            case "armor" -> new String[]{"%player_armor%", "20"};
            case "air", "oxygen" -> new String[]{"%player_air%", "%player_max_air%"};
            case "exp", "experience" -> new String[]{"%player_exp%", "100"};
            case "mana", "mmocore_mana" -> new String[]{"%mmocore_mana%", "%mmocore_stat_max_mana%"};
            case "stamina", "mmocore_stamina" -> new String[]{"%mmocore_stamina%", "%mmocore_stat_max_stamina%"};
            case "mmoexp", "mmocore_experience" -> new String[]{"%mmocore_experience%", "%mmocore_next_level%"};
            case "absorption" -> new String[]{"%player_absorption%", "%player_max_health_rounded%"};
            case "saturation" -> new String[]{"%player_saturation%", "20"};
            default -> null;
        };
    }

    private static String convertBetterHudPlaceholders(String pattern) {
        return convertBetterHudPlaceholders(pattern, Map.of());
    }

    /**
     * BetterHud text pattern to a PlaceholderAPI string: {@code [papi:x]} → {@code %x%}; typed
     * {@code [string:x]}/{@code [number:x]}/{@code [boolean:x]} and bare {@code [x]} use the pack's own
     * {@code placeholders/*.yml} definitions first, then BetterHud's built-ins, else {@code %x%}.
     */
    private static String convertBetterHudPlaceholders(String pattern, Map<String, String> custom) {
        Matcher m = BH_ANY_PLACEHOLDER.matcher(pattern);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String inner = m.group(1).trim();
            for (String pre : List.of("(number)", "(string)", "(boolean)")) {
                if (inner.startsWith(pre)) inner = inner.substring(pre.length()).trim();
            }
            int at = inner.indexOf('@');
            if (at >= 0) inner = inner.substring(0, at).trim();   // placeholder math is not supported
            String replacement;
            if (inner.startsWith("papi:")) {
                replacement = "%" + inner.substring(5).trim() + "%";
            } else {
                String name = inner;
                for (String t : List.of("string:", "number:", "boolean:")) {
                    if (name.startsWith(t)) name = name.substring(t.length()).trim();
                }
                String def = custom.get(name);
                replacement = def != null ? def : "%" + builtinPapi(name) + "%";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        return sb.toString().trim();
    }

    /** BetterHud built-in placeholder names → PlaceholderAPI keys (unknown names pass through). */
    private static String builtinPapi(String key) {
        return switch (key.toLowerCase(Locale.ROOT)) {
            case "level" -> "player_level";
            case "health" -> "player_health_rounded";
            case "max_health" -> "player_max_health_rounded";
            case "food", "hunger" -> "player_food_level";
            case "armor" -> "player_armor";
            case "air" -> "player_air";
            case "world" -> "player_world";
            case "name", "player" -> "player_name";
            case "x" -> "player_x";
            case "y" -> "player_y";
            case "z" -> "player_z";
            default -> key;
        };
    }

    /** BetterHud's {@code PixelLocation.hotBarHeight}: every layout moves up 54 px while the legacy offset is on. */
    private static final int LEGACY_HOTBAR_OFFSET = -54;

    /**
     * True when the server's BetterHud draws layouts with its legacy (0, -54) offset, i.e. config.yml sets
     * {@code disable-legacy-offset: false}. BetterHud 2.2 treats a missing key as {@code true} (no offset), so
     * a config without it, or no config at all, converts without the shift — the same picture Java players see.
     */
    public static boolean legacyOffsetEnabled(Path configYml) {
        if (configYml == null || !Files.isRegularFile(configYml)) return false;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(configYml.toFile());
        return !cfg.getBoolean("disable-legacy-offset", true);
    }

    /** {@code placeholders/*.yml}: each entry's key (and its {@code variable}) → its {@code placeholder} string. */
    static Map<String, String> loadCustomPlaceholders(Path dir) {
        Map<String, String> out = new LinkedHashMap<>();
        for (var e : loadYamlSections(dir).entrySet()) {
            ConfigurationSection s = e.getValue();
            String ph = s.getString("placeholder", s.getString("value", null));
            if (ph == null || ph.isBlank()) continue;
            out.put(e.getKey(), ph);
            String var = s.getString("variable", null);
            if (var != null && !var.isBlank()) out.putIfAbsent(var, ph);
        }
        return out;
    }

    /** Widest image (after both scales) in a layout, used by BetterHud's layout offset/align. */
    private static double layoutMaxImageWidth(ConfigurationSection layoutSec, Map<String, ImageDef> imageDefs, Path assetsDir) {
        ConfigurationSection imgs = layoutSec.getConfigurationSection("images");
        if (imgs == null) return 0;
        double max = 0;
        for (String k : imgs.getKeys(false)) {
            ConfigurationSection is = imgs.getConfigurationSection(k);
            if (is == null) continue;
            ImageDef def = imageDefs.get(is.getString("name", ""));
            if (def == null || def.files().isEmpty()) continue;
            BufferedImage bi = loadBetterHudImage(assetsDir, def.files().get(0));
            if (bi == null) continue;
            double scale = is.getDouble("scale", 1.0);
            if (scale <= 0.05 || scale > 10.0) scale = 1.0;
            max = Math.max(max, bi.getWidth() * scale * def.scale());
        }
        return max;
    }

    private static String barChannelOf(String listenerClass) {
        if (listenerClass == null) return null;
        return switch (listenerClass) {
            case "health", "hp" -> "kh";
            case "food", "hunger" -> "kf";
            case "armor" -> "ka";
            case "air", "oxygen" -> "ko";
            case "exp", "experience" -> "ex";
            default -> null;
        };
    }

    private static String anchorFromPercent(int x, int y) {
        String v = y <= 25 ? "top" : (y >= 75 ? "bottom" : "center");
        String h = x <= 25 ? "left" : (x >= 75 ? "right" : "middle");
        if ("center".equals(v) && "middle".equals(h)) return "center";
        if ("center".equals(v)) return h + "_middle";
        return v + "_" + h;
    }

    private static String buildManifest(int patchVersion) {
        UUID hUuid = UUID.nameUUIDFromBytes("KaizerConverter:HUD:Header".getBytes(StandardCharsets.UTF_8));
        UUID mUuid = UUID.nameUUIDFromBytes("KaizerConverter:HUD:Module".getBytes(StandardCharsets.UTF_8));
        JsonObject root = new JsonObject();
        root.addProperty("format_version", 2);
        JsonObject hdr = new JsonObject();
        hdr.addProperty("name", "KaizerConverter HUD");
        hdr.addProperty("description", "Auto-converted BetterHud pack for KaizerCore Bedrock");
        hdr.addProperty("uuid", hUuid.toString());
        hdr.add("version", numArr(1, 0, Math.max(1, patchVersion)));
        hdr.add("min_engine_version", numArr(1, 20, 0));
        root.add("header", hdr);
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("type", "resources");
        mod.addProperty("uuid", mUuid.toString());
        mod.add("version", numArr(1, 0, Math.max(1, patchVersion)));
        mods.add(mod);
        root.add("modules", mods);
        return GSON.toJson(root);
    }

    private static String sanitize(String s) {
        return s == null ? "img" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_");
    }

    private static byte[] toPngBytes(BufferedImage img) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "PNG", bos);
        return bos.toByteArray();
    }

    private static JsonObject viewBind(String src, String dst) {
        JsonObject o = new JsonObject();
        o.addProperty("binding_type", "view");
        o.addProperty("source_property_name", src);
        o.addProperty("target_property_name", dst);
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

    private static JsonArray doubleArr(double... vals) {
        JsonArray a = new JsonArray();
        for (double v : vals) a.add(v);
        return a;
    }

    private static void writeUtf8(ZipOutputStream zos, String name, String s) throws IOException {
        writeBytes(zos, name, s.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytes(ZipOutputStream zos, String name, byte[] b) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(b);
        zos.closeEntry();
    }
}
