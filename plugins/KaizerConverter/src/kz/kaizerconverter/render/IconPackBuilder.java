package kz.kaizerconverter.render;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import kz.kaizerconverter.pack.PackAssetSource;
import kz.kaizerconverter.util.ReportWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Scans all custom items in detected Java resource packs (both 1.21.4+ {@code items/*.json}
 * and legacy {@code custom_model_data} overrides), renders 2D/3D icons headlessly in Pure Java,
 * and streams them into {@code KaizerConverter_icons.mcpack} with {@code kaizer_icon_manifest.json}
 * so {@code KaizerCore}'s {@code CustomIconIndex} + Bedrock UIs display every custom icon automatically.
 */
public final class IconPackBuilder {

    public record BuildSummary(int rendered2D, int rendered3D, int mappingsCount, int skipped, Path mcpackPath) {
        public int totalRendered() { return rendered2D + rendered3D; }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final PackAssetSource assets;
    private final int iconSize;

    public IconPackBuilder(PackAssetSource assets, int iconSize) {
        this.assets = assets;
        this.iconSize = iconSize;
    }

    public BuildSummary build(Path outputMcpack, int patchVersion, ReportWriter report) throws IOException {
        PureJavaIconRenderer renderer = new PureJavaIconRenderer(assets, iconSize);
        if (outputMcpack.getParent() != null) Files.createDirectories(outputMcpack.getParent());

        Map<String, String> itemModelToKey = new LinkedHashMap<>();
        Map<String, String> cmdToKey = new LinkedHashMap<>();
        Map<String, byte[]> renderedPngs = new LinkedHashMap<>();
        int count2D = 0, count3D = 0, skipped = 0;

        // 1. Scan 1.21.4+ assets/<ns>/items/*.json
        for (String itemId : assets.listClientItemIds()) {
            String[] nsKey = PackAssetSource.splitId(itemId);
            if ("bettermodel".equals(nsKey[0]) || "modelengine".equals(nsKey[0])) continue;
            Optional<JsonObject> opt = assets.readClientItem(itemId);
            if (opt.isEmpty()) continue;
            JsonObject root = opt.get();
            if (!root.has("model") || !root.get("model").isJsonObject()) continue;
            JsonObject modelDef = root.getAsJsonObject("model");

            if ("minecraft".equals(nsKey[0])) {
                // Inside minecraft namespace, extract custom range_dispatch custom_model_data entries
                int added = collectCmdRangeEntries(nsKey[1], modelDef, renderer, cmdToKey, renderedPngs, report);
                count2D += added; // counted inside helper summary below
                continue;
            }

            Optional<PureJavaIconRenderer.RenderResult> res = renderer.renderItemModelDef(modelDef, itemId);
            if (res.isEmpty()) {
                skipped++;
                report.warn("Icon skipped (missing texture/model): " + itemId);
                continue;
            }
            String iconKey = "kz_" + shortHash(res.get().modelRef());
            itemModelToKey.put(itemId, iconKey);
            if (!renderedPngs.containsKey(iconKey)) {
                renderedPngs.put(iconKey, res.get().toPngBytes());
                if (res.get().is3D()) count3D++; else count2D++;
            }
        }

        // 2. Scan legacy overrides (assets/minecraft/models/item/*.json -> overrides[].predicate.custom_model_data)
        for (String p : assets.listAll("assets/minecraft/models/item/")) {
            if (!p.endsWith(".json")) continue;
            String matKey = p.substring("assets/minecraft/models/item/".length(), p.length() - 5);
            Optional<JsonObject> opt = assets.readJson(p);
            if (opt.isEmpty()) continue;
            JsonObject obj = opt.get();
            if (!obj.has("overrides") || !obj.get("overrides").isJsonArray()) continue;
            for (JsonElement oe : obj.getAsJsonArray("overrides")) {
                if (!oe.isJsonObject()) continue;
                JsonObject ov = oe.getAsJsonObject();
                if (!ov.has("predicate") || !ov.get("predicate").isJsonObject() || !ov.has("model")) continue;
                JsonObject pred = ov.getAsJsonObject("predicate");
                if (!pred.has("custom_model_data") || !pred.get("custom_model_data").isJsonPrimitive()) continue;
                int cmd = pred.get("custom_model_data").getAsInt();
                String targetModel = ov.get("model").getAsString();
                String cmdKey = "minecraft:" + matKey + "|" + cmd;
                if (cmdToKey.containsKey(cmdKey)) continue;

                Optional<PureJavaIconRenderer.RenderResult> res = renderer.renderModelRef(targetModel, null);
                if (res.isEmpty()) {
                    skipped++;
                    report.warn("Legacy CMD icon skipped (" + cmdKey + " -> " + targetModel + ")");
                    continue;
                }
                String iconKey = "kz_" + shortHash(targetModel);
                cmdToKey.put(cmdKey, iconKey);
                if (!renderedPngs.containsKey(iconKey)) {
                    renderedPngs.put(iconKey, res.get().toPngBytes());
                    if (res.get().is3D()) count3D++; else count2D++;
                }
            }
        }

        // Stream directly into .mcpack zip
        Path tmp = outputMcpack.resolveSibling(outputMcpack.getFileName() + ".tmp");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmp))) {
            writeUtf8(zos, "manifest.json", buildManifest(patchVersion));
            writeUtf8(zos, "textures/item_texture.json", buildItemTextureAtlas(renderedPngs.keySet()));
            writeUtf8(zos, "kaizer_icon_manifest.json", buildIconManifest(itemModelToKey, cmdToKey));
            for (Map.Entry<String, byte[]> e : renderedPngs.entrySet()) {
                zos.putNextEntry(new ZipEntry("textures/zicons/" + e.getKey() + ".png"));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
        Files.move(tmp, outputMcpack, java.nio.file.StandardCopyOption.REPLACE_EXISTING);

        int totalMappings = itemModelToKey.size() + cmdToKey.size();
        report.info("Rendered " + renderedPngs.size() + " unique custom icons (" + count2D + " 2D, " + count3D + " 3D) covering "
                + totalMappings + " item mappings -> " + outputMcpack.getFileName());
        return new BuildSummary(count2D, count3D, totalMappings, skipped, outputMcpack);
    }

    private int collectCmdRangeEntries(
            String matKey,
            JsonObject def,
            PureJavaIconRenderer renderer,
            Map<String, String> cmdToKey,
            Map<String, byte[]> renderedPngs,
            ReportWriter report
    ) throws IOException {
        int added = 0;
        if (def == null) return 0;
        String type = def.has("type") ? def.get("type").getAsString().toLowerCase(Locale.ROOT) : "";
        if ((type.equals("range_dispatch") || type.equals("minecraft:range_dispatch"))
                && def.has("property") && def.get("property").getAsString().contains("custom_model_data")
                && def.has("entries") && def.get("entries").isJsonArray()) {
            for (JsonElement ee : def.getAsJsonArray("entries")) {
                if (!ee.isJsonObject()) continue;
                JsonObject eo = ee.getAsJsonObject();
                if (!eo.has("threshold") || !eo.has("model") || !eo.get("model").isJsonObject()) continue;
                int cmd = (int) Math.round(eo.get("threshold").getAsDouble());
                String cmdKey = "minecraft:" + matKey + "|" + cmd;
                Optional<PureJavaIconRenderer.RenderResult> res = renderer.renderItemModelDef(eo.getAsJsonObject("model"), cmdKey);
                if (res.isEmpty()) {
                    report.warn("CMD range icon skipped: " + cmdKey);
                    continue;
                }
                String iconKey = "kz_" + shortHash(res.get().modelRef());
                cmdToKey.put(cmdKey, iconKey);
                if (!renderedPngs.containsKey(iconKey)) {
                    renderedPngs.put(iconKey, res.get().toPngBytes());
                    added++;
                }
            }
        }
        return added;
    }

    private static String buildManifest(int patchVersion) {
        UUID hUuid = UUID.nameUUIDFromBytes("KaizerConverter:Icons:Header".getBytes(StandardCharsets.UTF_8));
        UUID mUuid = UUID.nameUUIDFromBytes("KaizerConverter:Icons:Module".getBytes(StandardCharsets.UTF_8));
        JsonObject root = new JsonObject();
        root.addProperty("format_version", 2);
        JsonObject hdr = new JsonObject();
        hdr.addProperty("name", "KaizerConverter Icons");
        hdr.addProperty("description", "Auto-rendered 2D/3D custom item icons (Zero-PC server-side)");
        hdr.addProperty("uuid", hUuid.toString());
        hdr.add("version", verArray(1, 0, Math.max(1, patchVersion)));
        hdr.add("min_engine_version", verArray(1, 20, 0));
        root.add("header", hdr);
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("type", "resources");
        mod.addProperty("uuid", mUuid.toString());
        mod.add("version", verArray(1, 0, Math.max(1, patchVersion)));
        mods.add(mod);
        root.add("modules", mods);
        return GSON.toJson(root);
    }

    private static String buildItemTextureAtlas(Iterable<String> keys) {
        JsonObject root = new JsonObject();
        root.addProperty("resource_pack_name", "kaizerconverter_icons");
        root.addProperty("texture_name", "atlas.items");
        JsonObject td = new JsonObject();
        for (String k : keys) {
            JsonObject entry = new JsonObject();
            entry.addProperty("textures", "textures/zicons/" + k);
            td.add(k, entry);
        }
        root.add("texture_data", td);
        return GSON.toJson(root);
    }

    private static String buildIconManifest(Map<String, String> itemModelToKey, Map<String, String> cmdToKey) {
        JsonObject root = new JsonObject();
        root.addProperty("version", 1);
        JsonObject im = new JsonObject();
        for (Map.Entry<String, String> e : itemModelToKey.entrySet()) {
            im.addProperty(e.getKey(), "textures/zicons/" + e.getValue());
        }
        JsonObject cm = new JsonObject();
        for (Map.Entry<String, String> e : cmdToKey.entrySet()) {
            cm.addProperty(e.getKey(), "textures/zicons/" + e.getValue());
        }
        root.add("item_models", im);
        root.add("custom_model_data", cm);
        return GSON.toJson(root);
    }

    private static JsonArray verArray(int a, int b, int c) {
        JsonArray arr = new JsonArray();
        arr.add(a); arr.add(b); arr.add(c);
        return arr;
    }

    private static void writeUtf8(ZipOutputStream zos, String name, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    public static String shortHash(String input) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 4);
        } catch (Exception e) {
            return String.format("%08x", input.hashCode());
        }
    }
}
