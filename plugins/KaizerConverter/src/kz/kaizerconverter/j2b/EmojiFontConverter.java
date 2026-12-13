package kz.kaizerconverter.j2b;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import kz.kaizerconverter.pack.PackAssetSource;
import kz.kaizerconverter.util.ReportWriter;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Extracts custom Java bitmap emojis, rank badges, UI icons, and custom ASCII fonts from
 * {@code assets/* /font/*.json} and packs them onto native Bedrock {@code font/glyph_XX.png}
 * 16x16 Unicode page sheets inside {@code kaizerj2b.mcpack}.
 * <p>
 * Runs BEFORE {@link BedrockHexGenerator} so BedrockHex automatically detects and avoids every
 * occupied glyph page with zero collisions!
 */
public final class EmojiFontConverter {

    public record ConvertResult(int glyphsPacked, int pagesWritten) {}

    private record GlyphImg(int cp, BufferedImage img) {}

    private EmojiFontConverter() {}

    public static ConvertResult convert(
            PackAssetSource assets,
            Map<String, byte[]> zipFiles,
            ReportWriter report
    ) {
        Map<Integer, Map<Integer, BufferedImage>> byPage = new TreeMap<>();
        int glyphCount = 0;

        for (String p : assets.listAll("assets/")) {
            if (!p.contains("/font/") || !p.endsWith(".json")) continue;
            String lowPath = p.toLowerCase(Locale.ROOT);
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
                if (lowFile.contains("tooltip") || lowFile.contains("betterhud")
                        || lowFile.contains("hud/") || lowFile.contains("kzdlg")) {
                    continue;
                }
                int providerH = po.has("height") && po.get("height").isJsonPrimitive() ? po.get("height").getAsInt() : 8;
                // Large panels (>= 48px) are Chest GUIs handled by ChestGuiConverter, not inline emojis
                if (providerH >= 48) continue;

                JsonArray chars = po.getAsJsonArray("chars");
                if (chars == null || chars.isEmpty()) continue;

                String[] nsF = PackAssetSource.splitId(fileRef);
                String texPath = "assets/" + nsF[0] + "/textures/" + nsF[1];
                if (!texPath.endsWith(".png")) texPath += ".png";
                byte[] bytes = assets.readBytes(texPath);
                if (bytes == null) continue;
                BufferedImage sheet;
                try {
                    sheet = ImageIO.read(new ByteArrayInputStream(bytes));
                } catch (IOException e) {
                    continue;
                }
                if (sheet == null || sheet.getWidth() < 2 || sheet.getHeight() < 2) continue;

                int rows = chars.size();
                int cellH = Math.max(1, sheet.getHeight() / rows);
                for (int r = 0; r < rows; r++) {
                    String rowStr = chars.get(r).getAsString();
                    int[] cps = rowStr.codePoints().toArray();
                    if (cps.length == 0) continue;
                    int cellW = Math.max(1, sheet.getWidth() / cps.length);
                    for (int c = 0; c < cps.length; c++) {
                        int cp = cps[c];
                        // Only pack BMP non-ASCII custom glyphs (skip ASCII 0x00..0x7F and null U+0000)
                        if (cp <= 0x7F || cp > 0xFFFF) continue;
                        // Skip Thai page (0x0E00..0x0EFF) & Surrogates
                        int page = (cp >> 8) & 0xFF;
                        if (page == 0x0E || (page >= 0xD8 && page <= 0xDF)) continue;

                        int sx = c * cellW;
                        int sy = r * cellH;
                        int sw = Math.min(cellW, sheet.getWidth() - sx);
                        int sh = Math.min(cellH, sheet.getHeight() - sy);
                        if (sw <= 0 || sh <= 0) continue;

                        BufferedImage cell = sheet.getSubimage(sx, sy, sw, sh);
                        if (isFullyTransparent(cell)) continue;

                        Map<Integer, BufferedImage> pageMap = byPage.computeIfAbsent(page, k -> new LinkedHashMap<>());
                        if (!pageMap.containsKey(cp & 0xFF)) {
                            pageMap.put(cp & 0xFF, cell);
                            glyphCount++;
                        }
                    }
                }
            }
        }

        int pagesWritten = 0;
        for (Map.Entry<Integer, Map<Integer, BufferedImage>> pe : byPage.entrySet()) {
            int page = pe.getKey();
            Map<Integer, BufferedImage> cells = pe.getValue();
            if (cells.isEmpty()) continue;

            // Choose clean 16px or 32px cell resolution (256x256 or 512x512 sheet)
            int maxDim = 16;
            for (BufferedImage img : cells.values()) {
                maxDim = Math.max(maxDim, Math.max(img.getWidth(), img.getHeight()));
            }
            int cellSize = maxDim > 16 ? 32 : 16;
            int sheetDim = cellSize * 16;

            BufferedImage pageImg = new BufferedImage(sheetDim, sheetDim, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = pageImg.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);

            for (Map.Entry<Integer, BufferedImage> ce : cells.entrySet()) {
                int local = ce.getKey();
                int dstX = (local & 0x0F) * cellSize;
                int dstY = ((local >> 4) & 0x0F) * cellSize;
                BufferedImage src = ce.getValue();

                // Aspect-preserving fit inside cellSize x cellSize
                double scale = Math.min(cellSize / (double) src.getWidth(), cellSize / (double) src.getHeight());
                int dw = Math.max(1, (int) Math.round(src.getWidth() * scale));
                int dh = Math.max(1, (int) Math.round(src.getHeight() * scale));
                int ox = dstX + (cellSize - dw) / 2;
                int oy = dstY + (cellSize - dh) / 2;
                g.drawImage(src, ox, oy, dw, dh, null);
            }
            g.dispose();

            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                ImageIO.write(pageImg, "PNG", bos);
                String entryName = String.format("font/glyph_%02X.png", page);
                zipFiles.put(entryName, bos.toByteArray());
                pagesWritten++;
            } catch (IOException ignored) {}
        }

        if (report != null && glyphCount > 0) {
            report.info("Custom Font/Emojis packed: " + glyphCount + " glyph(s) across "
                    + pagesWritten + " Bedrock font/glyph_XX.png sheet(s).");
        }
        return new ConvertResult(glyphCount, pagesWritten);
    }

    private static boolean isFullyTransparent(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (((img.getRGB(x, y) >>> 24) & 0xFF) > 10) return false;
            }
        }
        return true;
    }

    private static String str(JsonObject o, String k) {
        return (o != null && o.has(k) && o.get(k).isJsonPrimitive()) ? o.get(k).getAsString() : "";
    }
}
