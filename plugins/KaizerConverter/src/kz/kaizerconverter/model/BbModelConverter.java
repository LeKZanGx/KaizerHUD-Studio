package kz.kaizerconverter.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import kz.kaizerconverter.j2b.CompactPngEncoder;
import kz.kaizerconverter.render.IconPackBuilder;
import kz.kaizerconverter.util.ReportWriter;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Converts BetterModel / ModelEngine Blockbench ({@code .bbmodel}) files directly into
 * native 1-Entity Bedrock models ({@code geometry}, {@code animations}, {@code animation_controllers},
 * {@code render_controllers}, {@code client_entity}, stitched textures, and {@code kaizer_models.json})
 * matching KaizerHUD Studio's {@code j2b/bbmodel.rs} and {@code KaizerCore}'s {@code BedrockModelBridge}
 * 19-bit property protocol ({@code kaizer:a*}, {@code kaizer:b*}, {@code kaizer:tint}).
 */
public final class BbModelConverter {

    public record ConvertSummary(int convertedCount, int skippedCount) {}

    private record AtlasTexRect(double ox, double oy, double tw, double th, double uvW, double uvH) {}

    private record KeyframeEntry(double time, JsonObject kf) {}

    private record NumericKeyframe(double time, double[] val, String interp) {}

    private record SampledPoint(double time, double[] val) {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();
    private static final String NAMESPACE = "kaizer_meg";
    private static final int BITMASK_BITS = 19;

    private BbModelConverter() {}

    public static ConvertSummary convertAll(List<Path> modelDirs, Map<String, byte[]> zipFiles, ReportWriter report) {
        JsonObject modelsManifest = new JsonObject();
        int converted = 0, skipped = 0;
        Set<String> seenIds = new LinkedHashSet<>();

        for (Path dir : modelDirs) {
            if (!Files.isDirectory(dir)) continue;
            List<Path> files;
            try (Stream<Path> s = Files.walk(dir)) {
                files = s.filter(p -> Files.isRegularFile(p)
                        && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".bbmodel"))
                        .sorted()
                        .toList();
            } catch (IOException e) {
                report.warn("Could not scan bbmodel dir " + dir + ": " + e.getMessage());
                continue;
            }

            for (Path bbFile : files) {
                String rawName = bbFile.getFileName().toString();
                String stem = rawName.substring(0, rawName.length() - ".bbmodel".length());
                String modelId = sanitizeId(stem);
                if (modelId.isEmpty() || !seenIds.add(modelId)) continue;
                try {
                    JsonObject entry = convertSingle(stem, bbFile, zipFiles);
                    if (entry != null) {
                        String finalId = entry.has("_model_id") ? entry.remove("_model_id").getAsString() : modelId;
                        modelsManifest.add(finalId, entry);
                        converted++;
                    } else {
                        skipped++;
                        report.warn("Skipped empty .bbmodel: " + bbFile.getFileName());
                    }
                } catch (Exception e) {
                    skipped++;
                    report.warn("Failed converting .bbmodel " + bbFile.getFileName() + ": " + e.getMessage());
                }
            }
        }

        if (!modelsManifest.isEmpty()) {
            JsonObject root = new JsonObject();
            root.addProperty("version", 1);
            root.addProperty("namespace", NAMESPACE);
            root.add("models", modelsManifest);
            zipFiles.put("kaizer_models.json", COMPACT.toJson(root).getBytes(StandardCharsets.UTF_8));
        }

        return new ConvertSummary(converted, skipped);
    }

    private static JsonObject convertSingle(String filenameStem, Path bbFile, Map<String, byte[]> zipFiles) throws IOException {
        String text = Files.readString(bbFile, StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        JsonObject bb = JsonParser.parseString(text).getAsJsonObject();

        String stemClean = sanitizeId(filenameStem);
        String modelId;
        if (!stemClean.isEmpty() && !"model".equals(stemClean)) {
            modelId = stemClean;
        } else {
            String fb = getStr(bb, "model_identifier", "");
            if (fb.trim().isEmpty()) fb = getStr(bb, "name", filenameStem);
            if (fb.trim().isEmpty()) fb = filenameStem;
            modelId = sanitizeId(fb);
        }

        // 1. Extract and shelf-pack embedded textures with per-texture uv_width/uv_height
        double resW = 16.0, resH = 16.0;
        if (bb.has("resolution") && bb.get("resolution").isJsonObject()) {
            JsonObject res = bb.getAsJsonObject("resolution");
            if (res.has("width") && res.get("width").isJsonPrimitive()) {
                resW = Math.max(1.0, res.get("width").getAsDouble());
            }
            if (res.has("height") && res.get("height").isJsonPrimitive()) {
                resH = Math.max(1.0, res.get("height").getAsDouble());
            }
        }

        // Pre-scan visible cubes to find which texture indices are actually referenced
        Set<Integer> usedTexIndices = new HashSet<>();
        if (bb.has("elements") && bb.get("elements").isJsonArray()) {
            for (JsonElement el : bb.getAsJsonArray("elements")) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                if (o.has("visibility") && o.get("visibility").isJsonPrimitive()
                        && !o.get("visibility").getAsBoolean()) {
                    continue;
                }
                String type = getStr(o, "type", "cube");
                if (!"cube".equalsIgnoreCase(type)) continue;
                if (o.has("faces") && o.get("faces").isJsonObject()) {
                    JsonObject faces = o.getAsJsonObject("faces");
                    for (Map.Entry<String, JsonElement> fe : faces.entrySet()) {
                        if (!fe.getValue().isJsonObject()) continue;
                        JsonObject face = fe.getValue().getAsJsonObject();
                        if (face.has("texture") && face.get("texture").isJsonPrimitive()
                                && face.get("texture").getAsJsonPrimitive().isNumber()) {
                            usedTexIndices.add(face.get("texture").getAsInt());
                        }
                    }
                }
            }
        }

        List<DecodedTex> decodedTex = new ArrayList<>();
        if (bb.has("textures") && bb.get("textures").isJsonArray()) {
            int texIdx = 0;
            for (JsonElement el : bb.getAsJsonArray("textures")) {
                if (!el.isJsonObject()) continue;
                int curTexIdx = texIdx++;
                if (!usedTexIndices.isEmpty() && !usedTexIndices.contains(curTexIdx)) {
                    decodedTex.add(null);
                    continue;
                }
                JsonObject to = el.getAsJsonObject();
                double uvW = positiveDouble(to, "uv_width", positiveDouble(to, "width", resW));
                double uvH = positiveDouble(to, "uv_height", positiveDouble(to, "height", resH));
                BufferedImage img = null;
                String src = getStr(to, "source", "");
                int comma = src.indexOf(',');
                String b64 = (comma >= 0 ? src.substring(comma + 1) : src).replaceAll("\\s+", "");
                if (!b64.isEmpty()) {
                    try {
                        byte[] png = Base64.getDecoder().decode(b64);
                        BufferedImage raw = ImageIO.read(new ByteArrayInputStream(png));
                        if (raw != null) {
                            int aw = raw.getWidth(), ah = raw.getHeight();
                            // True animated vertical strip (e.g. 32x512 with uv=32x32): strictly taller than wide
                            // and an exact integer multiple of the aspect-scaled single-frame height.
                            // Never crop square skins (e.g. 64x64 with res=64x32) or HD textures (e.g. 512x512 with uv=64x64).
                            int frameH = (int) Math.round(aw * (uvH / uvW));
                            if (ah > aw && frameH > 0 && ah > frameH && (ah % frameH == 0)) {
                                img = raw.getSubimage(0, 0, aw, frameH);
                            } else {
                                img = raw;
                            }
                        }
                    } catch (Exception ignored) {}
                }
                if (img == null) {
                    img = makeSolidWhite16();
                }
                decodedTex.add(new DecodedTex(img, uvW, uvH));
            }
        }

        List<AtlasTexRect> texRects = new ArrayList<>();
        BufferedImage atlasImg = stitchModelAtlas(decodedTex, usedTexIndices, texRects);
        int atlasW = Math.max(1, atlasImg.getWidth());
        int atlasH = Math.max(1, atlasImg.getHeight());

        long opaquePx = 0L, semiPx = 0L;
        for (int y = 0; y < atlasH; y++) {
            for (int x = 0; x < atlasW; x++) {
                int a = (atlasImg.getRGB(x, y) >>> 24) & 0xFF;
                if (a == 255) opaquePx++;
                else if (a > 0) semiPx++;
            }
        }
        String defaultMaterial = (opaquePx == 0 && semiPx > 0) ? "entity_alphablend" : "entity_alphatest";

        String kmKey = "km_" + IconPackBuilder.shortHash(modelId);
        String texPath = "textures/entity/km/" + kmKey;
        zipFiles.put(texPath + ".png", toPngBytes(atlasImg));

        // 2. Index elements (cubes) by UUID & groups (Blockbench 5.x stores group metadata in top-level "groups")
        Map<String, JsonObject> cubesByUuid = new LinkedHashMap<>();
        List<JsonObject> allElements = new ArrayList<>();
        if (bb.has("elements") && bb.get("elements").isJsonArray()) {
            for (JsonElement el : bb.getAsJsonArray("elements")) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                allElements.add(o);
                String uuid = getStr(o, "uuid", "");
                if (!uuid.isEmpty()) cubesByUuid.put(uuid, o);
            }
        }
        if (allElements.isEmpty()) return null;

        Map<String, JsonObject> groupsByUuid = new LinkedHashMap<>();
        if (bb.has("groups") && bb.get("groups").isJsonArray()) {
            for (JsonElement el : bb.getAsJsonArray("groups")) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                String uuid = getStr(o, "uuid", "");
                if (!uuid.isEmpty()) groupsByUuid.put(uuid, o);
            }
        }

        // 3. Walk outliner to build Bedrock bones hierarchy (filtering utility bones & invisible cubes)
        JsonArray bonesArr = new JsonArray();
        Set<String> boneNames = new LinkedHashSet<>();
        List<String> boneOrder = new ArrayList<>();
        List<String> headBones = new ArrayList<>();
        Map<String, String> groupUuidToBoneName = new LinkedHashMap<>();
        Set<String> assignedElems = new HashSet<>();
        double[] bboxMin = {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
        double[] bboxMax = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY};
        boolean[] hasUvRotation = {false};
        JsonArray looseCubes = new JsonArray();

        if (bb.has("outliner") && bb.get("outliner").isJsonArray()) {
            walkOutliner(
                    bb.getAsJsonArray("outliner"), null, false,
                    cubesByUuid, groupsByUuid, bonesArr, boneNames, boneOrder, headBones,
                    groupUuidToBoneName, assignedElems, texRects, resW, resH,
                    bboxMin, bboxMax, hasUvRotation, looseCubes
            );
        }

        // Catch any ungrouped cubes
        for (JsonObject el : allElements) {
            String u = getStr(el, "uuid", "");
            if (!u.isEmpty() && assignedElems.contains(u)) continue;
            JsonObject c = convertCube(el, texRects, resW, resH, bboxMin, bboxMax, hasUvRotation);
            if (c != null) looseCubes.add(c);
        }

        if (!looseCubes.isEmpty() || bonesArr.isEmpty()) {
            String rName = uniqueBoneName("root", boneNames);
            JsonObject rootBone = new JsonObject();
            rootBone.addProperty("name", rName);
            rootBone.add("pivot", vec3(0, 0, 0));
            if (!looseCubes.isEmpty()) {
                rootBone.add("cubes", looseCubes);
            }
            JsonArray rebuilt = new JsonArray();
            rebuilt.add(rootBone);
            for (JsonElement be : bonesArr) rebuilt.add(be);
            bonesArr = rebuilt;
            boneOrder.add(0, rName);
        }

        mitigateZFighting(bonesArr);

        // Compute generous visible bounds in blocks (16 px = 1 block)
        double vbW = 6.0, vbH = 6.0, vbOy = 1.5;
        if (Double.isFinite(bboxMin[0])) {
            double spanX = Math.abs(bboxMax[0] - bboxMin[0]) / 16.0;
            double spanY = Math.abs(bboxMax[1] - bboxMin[1]) / 16.0;
            double spanZ = Math.abs(bboxMax[2] - bboxMin[2]) / 16.0;
            vbW = Math.ceil(Math.max(4.0, Math.min(24.0, Math.max(spanX, spanZ) + 4.0)));
            vbH = Math.ceil(Math.max(4.0, Math.min(24.0, spanY + 4.0)));
            vbOy = round4(((bboxMin[1] + bboxMax[1]) * 0.5) / 16.0);
        }

        // 4. Write geometry JSON (1.21.0 when uv_rotation is used, 1.16.0 otherwise)
        String geoId = "geometry." + NAMESPACE + "." + modelId;
        JsonObject geoRoot = new JsonObject();
        geoRoot.addProperty("format_version", hasUvRotation[0] ? "1.21.0" : "1.16.0");
        JsonArray geoList = new JsonArray();
        JsonObject geo = new JsonObject();
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", geoId);
        desc.addProperty("texture_width", atlasW);
        desc.addProperty("texture_height", atlasH);
        desc.addProperty("visible_bounds_width", vbW);
        desc.addProperty("visible_bounds_height", vbH);
        desc.add("visible_bounds_offset", vec3(0, vbOy, 0));
        geo.add("description", desc);
        geo.add("bones", bonesArr);
        geoList.add(geo);
        geoRoot.add("minecraft:geometry", geoList);
        zipFiles.put("models/entity/" + kmKey + ".geo.json",
                COMPACT.toJson(geoRoot).getBytes(StandardCharsets.UTF_8));

        // 5. Compile animations -> animations/km_*.animation.json & animation_controllers/km_*.ac.json
        boolean invertAnimAxes = isBbmodelV5OrNewer(bb);
        JsonObject animsObj = new JsonObject();
        List<String> animNames = new ArrayList<>();
        Set<String> seenAnims = new HashSet<>();
        if (bb.has("animations") && bb.get("animations").isJsonArray()) {
            for (JsonElement ae : bb.getAsJsonArray("animations")) {
                if (!ae.isJsonObject()) continue;
                JsonObject ao = ae.getAsJsonObject();
                String rawName = getStr(ao, "name", "idle");
                String aName = sanitizeId(rawName.trim().toLowerCase(Locale.ROOT).replace(' ', '_'));
                if (aName.isEmpty() || !seenAnims.add(aName)) continue;

                JsonObject bAnim = convertAnimation(ao, groupUuidToBoneName, invertAnimAxes);
                animsObj.add("animation." + NAMESPACE + "." + modelId + "." + aName, bAnim);
                animNames.add(aName);
            }
        }
        Collections.sort(animNames);
        Collections.sort(boneOrder);

        boolean hasHead = !headBones.isEmpty();
        if (hasHead) {
            JsonObject hBones = new JsonObject();
            for (String hb : headBones) {
                JsonObject ho = new JsonObject();
                JsonObject rel = new JsonObject();
                rel.addProperty("rotation", "entity");
                ho.add("relative_to", rel);
                JsonArray rotArr = new JsonArray();
                rotArr.add("query.target_x_rotation - this");
                rotArr.add("query.target_y_rotation - this");
                rotArr.add(0.0);
                ho.add("rotation", rotArr);
                hBones.add(hb, ho);
            }
            JsonObject lookAnim = new JsonObject();
            lookAnim.addProperty("loop", true);
            lookAnim.add("bones", hBones);
            animsObj.add("animation." + NAMESPACE + "." + modelId + ".look_at_target", lookAnim);
        }

        if (!animsObj.isEmpty()) {
            JsonObject animRoot = new JsonObject();
            animRoot.addProperty("format_version", "1.8.0");
            animRoot.add("animations", animsObj);
            zipFiles.put("animations/" + kmKey + ".animation.json",
                    COMPACT.toJson(animRoot).getBytes(StandardCharsets.UTF_8));
        }

        if (!animNames.isEmpty()) {
            JsonObject acRoot = new JsonObject();
            acRoot.addProperty("format_version", "1.10.0");
            JsonObject acs = new JsonObject();
            for (int idx = 0; idx < animNames.size(); idx++) {
                String aName = animNames.get(idx);
                int word = idx / BITMASK_BITS;
                int bit = 1 << (idx % BITMASK_BITS);
                String propExpr = "math.mod(math.floor(q.property('kaizer:a" + word + "') / " + bit + "), 2)";

                JsonObject ctrl = new JsonObject();
                ctrl.addProperty("initial_state", "stop");
                JsonObject states = new JsonObject();

                JsonObject stPlay = new JsonObject();
                JsonArray playAnims = new JsonArray();
                playAnims.add(aName);
                stPlay.add("animations", playAnims);
                stPlay.addProperty("blend_transition", 0.1);
                JsonArray toStop = new JsonArray();
                JsonObject t1 = new JsonObject();
                t1.addProperty("stop", propExpr + " == 0");
                toStop.add(t1);
                stPlay.add("transitions", toStop);

                JsonObject stStop = new JsonObject();
                stStop.addProperty("blend_transition", 0.1);
                JsonArray toPlay = new JsonArray();
                JsonObject t2 = new JsonObject();
                t2.addProperty("play", propExpr + " != 0");
                toPlay.add(t2);
                stStop.add("transitions", toPlay);

                states.add("play", stPlay);
                states.add("stop", stStop);
                ctrl.add("states", states);
                acs.add("controller.animation." + NAMESPACE + "." + modelId + "." + aName, ctrl);
            }
            acRoot.add("animation_controllers", acs);
            zipFiles.put("animation_controllers/" + kmKey + ".ac.json",
                    COMPACT.toJson(acRoot).getBytes(StandardCharsets.UTF_8));
        }

        // 6. Render controller driven by 19-bit kaizer:b<word> bone visibility (within Bedrock 32-property limit)
        int animWords = (animNames.size() + BITMASK_BITS - 1) / BITMASK_BITS;
        int boneWords = (boneOrder.size() + BITMASK_BITS - 1) / BITMASK_BITS;
        boolean usePartVis = (animWords + boneWords + 1) <= 32 && !boneOrder.isEmpty();

        String rcId = "controller.render." + NAMESPACE + "." + modelId;
        JsonObject rcRoot = new JsonObject();
        rcRoot.addProperty("format_version", "1.8.0");
        JsonObject rcs = new JsonObject();
        JsonObject rc = new JsonObject();
        rc.addProperty("geometry", "Geometry.default");
        JsonArray mats = new JsonArray();
        JsonObject matStar = new JsonObject();
        matStar.addProperty("*", "Material.default");
        mats.add(matStar);
        rc.add("materials", mats);
        JsonArray rTex = new JsonArray();
        rTex.add("Texture.default");
        rc.add("textures", rTex);

        if (usePartVis) {
            JsonArray partVis = new JsonArray();
            for (int idx = 0; idx < boneOrder.size(); idx++) {
                int word = idx / BITMASK_BITS;
                int bit = 1 << (idx % BITMASK_BITS);
                JsonObject pv = new JsonObject();
                pv.addProperty(boneOrder.get(idx),
                        "math.mod(math.floor(q.property('kaizer:b" + word + "') / " + bit + "), 2) == 1");
                partVis.add(pv);
            }
            rc.add("part_visibility", partVis);
        }

        JsonObject overlay = new JsonObject();
        overlay.addProperty("r", "q.property('kaizer:tint') > 0 ? math.floor((q.property('kaizer:tint') - 1) / 4096) / 63.0 : 0.0");
        overlay.addProperty("g", "q.property('kaizer:tint') > 0 ? math.mod(math.floor((q.property('kaizer:tint') - 1) / 64), 64) / 63.0 : 0.0");
        overlay.addProperty("b", "q.property('kaizer:tint') > 0 ? math.mod(q.property('kaizer:tint') - 1, 64) / 63.0 : 0.0");
        overlay.addProperty("a", "q.property('kaizer:tint') > 0 ? 0.55 : 0.0");
        rc.add("overlay_color", overlay);

        rcs.add(rcId, rc);
        rcRoot.add("render_controllers", rcs);
        zipFiles.put("render_controllers/" + kmKey + ".rc.json",
                COMPACT.toJson(rcRoot).getBytes(StandardCharsets.UTF_8));

        // 7. Client entity definition
        JsonObject entRoot = new JsonObject();
        entRoot.addProperty("format_version", "1.10.0");
        JsonObject ce = new JsonObject();
        JsonObject ed = new JsonObject();
        ed.addProperty("identifier", NAMESPACE + ":" + modelId);
        JsonObject eMats = new JsonObject();
        eMats.addProperty("default", defaultMaterial);
        ed.add("materials", eMats);
        JsonObject eTex = new JsonObject();
        eTex.addProperty("default", texPath);
        ed.add("textures", eTex);
        JsonObject eGeo = new JsonObject();
        eGeo.addProperty("default", geoId);
        ed.add("geometry", eGeo);

        JsonObject eAnims = new JsonObject();
        JsonArray eAnimate = new JsonArray();
        if (hasHead) {
            eAnims.addProperty("look_at_target", "animation." + NAMESPACE + "." + modelId + ".look_at_target");
            eAnimate.add("look_at_target");
        }
        for (String aName : animNames) {
            eAnims.addProperty(aName, "animation." + NAMESPACE + "." + modelId + "." + aName);
            eAnims.addProperty("ctrl_" + aName, "controller.animation." + NAMESPACE + "." + modelId + "." + aName);
            eAnimate.add("ctrl_" + aName);
        }
        ed.add("animations", eAnims);
        JsonObject scripts = new JsonObject();
        scripts.add("animate", eAnimate);
        ed.add("scripts", scripts);

        JsonArray eRcs = new JsonArray();
        eRcs.add(rcId);
        ed.add("render_controllers", eRcs);
        ce.add("description", ed);
        entRoot.add("minecraft:client_entity", ce);
        zipFiles.put("entity/" + kmKey + ".entity.json",
                COMPACT.toJson(entRoot).getBytes(StandardCharsets.UTF_8));

        // 8. kaizer_models.json manifest entry
        JsonObject manEntry = new JsonObject();
        manEntry.addProperty("_model_id", modelId);
        JsonArray animArr = new JsonArray();
        for (String a : animNames) animArr.add(a);
        JsonArray boneArr = new JsonArray();
        if (usePartVis) {
            for (String b : boneOrder) boneArr.add(b);
        }
        manEntry.add("animations", animArr);
        manEntry.add("bones", boneArr);
        manEntry.addProperty("hasHead", hasHead);
        return manEntry;
    }

    private record DecodedTex(BufferedImage image, double uvW, double uvH) {}

    private static BufferedImage stitchModelAtlas(
            List<DecodedTex> decoded, Set<Integer> usedIndices, List<AtlasTexRect> outRects) {
        outRects.clear();
        for (int i = 0; i < decoded.size(); i++) {
            outRects.add(new AtlasTexRect(0, 0, 1, 1, 16.0, 16.0));
        }

        List<Integer> active = new ArrayList<>();
        for (int i = 0; i < decoded.size(); i++) {
            if (decoded.get(i) != null && (usedIndices == null || usedIndices.isEmpty() || usedIndices.contains(i))) {
                active.add(i);
            }
        }
        if (active.isEmpty()) {
            return makeSolidWhite16();
        }
        if (active.size() == 1) {
            int idx = active.get(0);
            DecodedTex dt = decoded.get(idx);
            outRects.set(idx, new AtlasTexRect(0, 0, dt.image().getWidth(), dt.image().getHeight(), dt.uvW(), dt.uvH()));
            return dt.image();
        }

        // Height-sorted shelf packing (largest height first) minimizes vertical waste
        active.sort((a, b) -> {
            DecodedTex da = decoded.get(a);
            DecodedTex db = decoded.get(b);
            int cmpH = Integer.compare(db.image().getHeight(), da.image().getHeight());
            if (cmpH != 0) return cmpH;
            int cmpW = Integer.compare(db.image().getWidth(), da.image().getWidth());
            return cmpW != 0 ? cmpW : Integer.compare(a, b);
        });

        int maxSingleW = 16;
        long totalArea = 0;
        for (int idx : active) {
            DecodedTex dt = decoded.get(idx);
            int w = dt.image().getWidth(), h = dt.image().getHeight();
            if (w > maxSingleW) maxSingleW = w;
            totalArea += (long) w * h;
        }
        int targetW = Math.max(maxSingleW, (int) Math.ceil(Math.sqrt(totalArea * 1.1)));

        List<int[]> placements = new ArrayList<>(active.size());
        int curX = 0, curY = 0, rowH = 0, usedW = 0;
        for (int idx : active) {
            DecodedTex dt = decoded.get(idx);
            int w = dt.image().getWidth(), h = dt.image().getHeight();
            if (curX > 0 && curX + w > targetW) {
                curY += rowH;
                curX = 0;
                rowH = 0;
            }
            placements.add(new int[]{curX, curY});
            curX += w;
            if (curX > usedW) usedW = curX;
            if (h > rowH) rowH = h;
        }
        int atlasW = ((usedW + 3) & ~3);
        if (atlasW < 4) atlasW = 4;
        int atlasH = ((curY + rowH + 3) & ~3);
        if (atlasH < 4) atlasH = 4;

        BufferedImage canvas = new BufferedImage(atlasW, atlasH, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = canvas.createGraphics();
        for (int i = 0; i < active.size(); i++) {
            int origIdx = active.get(i);
            DecodedTex dt = decoded.get(origIdx);
            int[] pos = placements.get(i);
            g.drawImage(dt.image(), pos[0], pos[1], null);
            outRects.set(origIdx, new AtlasTexRect(pos[0], pos[1], dt.image().getWidth(), dt.image().getHeight(), dt.uvW(), dt.uvH()));
        }
        g.dispose();
        return canvas;
    }

    private static BufferedImage makeSolidWhite16() {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                img.setRGB(x, y, 0xFFFFFFFF);
            }
        }
        return img;
    }

    private static byte[] toPngBytes(BufferedImage img) throws IOException {
        return CompactPngEncoder.encode(img);
    }

    private static void walkOutliner(
            JsonArray nodes,
            String parentBone,
            boolean parentIsHead,
            Map<String, JsonObject> cubesByUuid,
            Map<String, JsonObject> groupsByUuid,
            JsonArray bonesArr,
            Set<String> boneNames,
            List<String> boneOrder,
            List<String> headBones,
            Map<String, String> groupUuidToBoneName,
            Set<String> assignedElems,
            List<AtlasTexRect> texRects,
            double resW,
            double resH,
            double[] bboxMin,
            double[] bboxMax,
            boolean[] hasUvRotation,
            JsonArray looseCubes
    ) {
        for (JsonElement el : nodes) {
            if (el.isJsonPrimitive()) {
                String u = el.getAsString();
                assignedElems.add(u);
                JsonObject cubeObj = cubesByUuid.get(u);
                if (cubeObj != null) {
                    JsonObject c = convertCube(cubeObj, texRects, resW, resH, bboxMin, bboxMax, hasUvRotation);
                    if (c != null) looseCubes.add(c);
                }
            } else if (el.isJsonObject()) {
                JsonObject grp = el.getAsJsonObject();
                String uuid = getStr(grp, "uuid", "");
                JsonObject meta = groupsByUuid.getOrDefault(uuid, grp);
                String rawName = getStr(meta, "name", "bone");
                String lowerRaw = rawName.trim().toLowerCase(Locale.ROOT);
                if (isUtilityBone(lowerRaw)) {
                    markDescendantElements(grp, assignedElems);
                    continue;
                }

                String bName = uniqueBoneName(sanitizeId(rawName), boneNames);
                if (!uuid.isEmpty()) groupUuidToBoneName.put(uuid, bName);

                boolean thisIsHead = isHeadBone(bName);
                if (thisIsHead && !parentIsHead) {
                    headBones.add(bName);
                }

                double[] orig = readVec3(meta.getAsJsonArray("origin"), 0, 0, 0);
                double[] rot = readVec3(meta.getAsJsonArray("rotation"), 0, 0, 0);

                JsonArray myCubes = new JsonArray();
                JsonArray childGroups = new JsonArray();
                JsonArray children = grp.has("children") && grp.get("children").isJsonArray()
                        ? grp.getAsJsonArray("children")
                        : (meta.has("children") && meta.get("children").isJsonArray() ? meta.getAsJsonArray("children") : null);
                if (children != null) {
                    for (JsonElement ch : children) {
                        if (ch.isJsonPrimitive()) {
                            String cu = ch.getAsString();
                            assignedElems.add(cu);
                            JsonObject cubeObj = cubesByUuid.get(cu);
                            if (cubeObj != null) {
                                JsonObject c = convertCube(cubeObj, texRects, resW, resH, bboxMin, bboxMax, hasUvRotation);
                                if (c != null) myCubes.add(c);
                            }
                        } else if (ch.isJsonObject()) {
                            childGroups.add(ch);
                        }
                    }
                }

                JsonObject bone = new JsonObject();
                bone.addProperty("name", bName);
                if (parentBone != null) {
                    bone.addProperty("parent", parentBone);
                }
                bone.add("pivot", vec3(round4(-orig[0]), round4(orig[1]), round4(orig[2])));
                if (Math.abs(rot[0]) > 1e-4 || Math.abs(rot[1]) > 1e-4 || Math.abs(rot[2]) > 1e-4) {
                    bone.add("rotation", vec3(round4(-rot[0]), round4(-rot[1]), round4(rot[2])));
                }
                if (!myCubes.isEmpty()) bone.add("cubes", myCubes);
                bonesArr.add(bone);
                boneOrder.add(bName);

                if (!childGroups.isEmpty()) {
                    walkOutliner(
                            childGroups, bName, parentIsHead || thisIsHead,
                            cubesByUuid, groupsByUuid, bonesArr, boneNames, boneOrder, headBones,
                            groupUuidToBoneName, assignedElems, texRects, resW, resH,
                            bboxMin, bboxMax, hasUvRotation, new JsonArray()
                    );
                }
            }
        }
    }

    private static void markDescendantElements(JsonObject grp, Set<String> assigned) {
        if (!grp.has("children") || !grp.get("children").isJsonArray()) return;
        for (JsonElement ch : grp.getAsJsonArray("children")) {
            if (ch.isJsonPrimitive()) {
                assigned.add(ch.getAsString());
            } else if (ch.isJsonObject()) {
                markDescendantElements(ch.getAsJsonObject(), assigned);
            }
        }
    }

    private static boolean isUtilityBone(String lowerRaw) {
        return lowerRaw.equals("hitbox")
                || lowerRaw.equals("shadow")
                || lowerRaw.equals("mount")
                || lowerRaw.equals("subhitbox")
                || lowerRaw.startsWith("b_")
                || lowerRaw.startsWith("ob_")
                || lowerRaw.startsWith("p_")
                || lowerRaw.startsWith("tag_");
    }

    private static boolean isHeadBone(String bName) {
        return bName.equals("head") || bName.startsWith("h_") || bName.startsWith("hi_");
    }

    private static JsonObject convertCube(
            JsonObject cubeObj,
            List<AtlasTexRect> texRects,
            double resW,
            double resH,
            double[] bboxMin,
            double[] bboxMax,
            boolean[] hasUvRotation
    ) {
        if (cubeObj.has("visibility") && cubeObj.get("visibility").isJsonPrimitive()
                && !cubeObj.get("visibility").getAsBoolean()) {
            return null;
        }
        String type = getStr(cubeObj, "type", "cube");
        if (!"cube".equalsIgnoreCase(type)) {
            return null;
        }

        double[] from = readVec3(cubeObj.getAsJsonArray("from"), 0, 0, 0);
        double[] to = readVec3(cubeObj.getAsJsonArray("to"), 0, 0, 0);
        double sx = Math.abs(to[0] - from[0]);
        double sy = Math.abs(to[1] - from[1]);
        double sz = Math.abs(to[2] - from[2]);

        double bx0 = -Math.max(from[0], to[0]);
        double by0 = Math.min(from[1], to[1]);
        double bz0 = Math.min(from[2], to[2]);

        double[] cMin = {bx0, by0, bz0};
        double[] cMax = {bx0 + sx, by0 + sy, bz0 + sz};
        for (int i = 0; i < 3; i++) {
            if (cMin[i] < bboxMin[i]) bboxMin[i] = cMin[i];
            if (cMax[i] > bboxMax[i]) bboxMax[i] = cMax[i];
        }

        JsonObject cube = new JsonObject();
        cube.add("origin", vec3(round4(bx0), round4(by0), round4(bz0)));
        cube.add("size", vec3(round4(sx), round4(sy), round4(sz)));

        if (cubeObj.has("rotation") && cubeObj.get("rotation").isJsonArray()) {
            double[] rot = readVec3(cubeObj.getAsJsonArray("rotation"), 0, 0, 0);
            if (Math.abs(rot[0]) > 1e-4 || Math.abs(rot[1]) > 1e-4 || Math.abs(rot[2]) > 1e-4) {
                double[] orig = readVec3(cubeObj.getAsJsonArray("origin"), 0, 0, 0);
                cube.add("pivot", vec3(round4(-orig[0]), round4(orig[1]), round4(orig[2])));
                cube.add("rotation", vec3(round4(-rot[0]), round4(-rot[1]), round4(rot[2])));
            }
        }
        if (cubeObj.has("inflate") && cubeObj.get("inflate").isJsonPrimitive()) {
            double inf = cubeObj.get("inflate").getAsDouble();
            if (Math.abs(inf) > 1e-5) cube.addProperty("inflate", round4(inf));
        }

        JsonObject uvMap = new JsonObject();
        if (cubeObj.has("faces") && cubeObj.get("faces").isJsonObject()) {
            JsonObject faces = cubeObj.getAsJsonObject("faces");
            for (String dir : List.of("north", "east", "south", "west", "up", "down")) {
                if (!faces.has(dir) || !faces.get(dir).isJsonObject()) continue;
                JsonObject face = faces.getAsJsonObject(dir);
                if (!face.has("texture") || face.get("texture").isJsonNull()) continue;
                int tIdx = face.get("texture").isJsonPrimitive() ? face.get("texture").getAsInt() : 0;
                if (!face.has("uv") || !face.get("uv").isJsonArray()) continue;
                JsonArray uvArr = face.getAsJsonArray("uv");
                if (uvArr.size() < 4) continue;

                double u1 = uvArr.get(0).getAsDouble();
                double v1 = uvArr.get(1).getAsDouble();
                double u2 = uvArr.get(2).getAsDouble();
                double v2 = uvArr.get(3).getAsDouble();

                double ox = 0.0, oy = 0.0, su = 1.0, sv = 1.0;
                if (tIdx >= 0 && tIdx < texRects.size()) {
                    AtlasTexRect r = texRects.get(tIdx);
                    ox = r.ox();
                    oy = r.oy();
                    su = r.tw() / r.uvW();
                    sv = r.th() / r.uvH();
                } else {
                    su = 16.0 / resW;
                    sv = 16.0 / resH;
                }

                double au1 = ox + u1 * su;
                double av1 = oy + v1 * sv;
                double au2 = ox + u2 * su;
                double av2 = oy + v2 * sv;

                double bu, bv, bsu, bsv;
                if ("up".equals(dir) || "down".equals(dir)) {
                    bu = au2;
                    bv = av2;
                    bsu = au1 - au2;
                    bsv = av1 - av2;
                } else {
                    bu = au1;
                    bv = av1;
                    bsu = au2 - au1;
                    bsv = av2 - av1;
                }

                JsonObject fObj = new JsonObject();
                fObj.add("uv", vec2(round4(bu), round4(bv)));
                fObj.add("uv_size", vec2(round4(bsu), round4(bsv)));
                if (face.has("rotation") && face.get("rotation").isJsonPrimitive()) {
                    int frot = face.get("rotation").getAsInt();
                    int norm = ((frot % 360) + 360) % 360;
                    if (norm != 0) {
                        hasUvRotation[0] = true;
                        fObj.addProperty("uv_rotation", norm);
                    }
                }
                uvMap.add(dir, fObj);
            }
        }
        if (!uvMap.isEmpty()) {
            cube.add("uv", uvMap);
        } else {
            cube.add("uv", vec2(0, 0));
        }
        return cube;
    }

    /**
     * Blockbench 5.0 changed {@code .bbmodel} animation keyframe storage from Bedrock signs (pre-5.0)
     * to Three.js signs (5.0+). Pre-5.0 files already store position/rotation in Bedrock signs, so we
     * only negate {@code position.x} and {@code rotation.x}/{@code rotation.y} when {@code format_version >= 5.0}.
     */
    private static boolean isBbmodelV5OrNewer(JsonObject doc) {
        String ver = "4.0";
        if (doc.has("meta") && doc.get("meta").isJsonObject()) {
            JsonObject meta = doc.getAsJsonObject("meta");
            if (meta.has("format_version") && meta.get("format_version").isJsonPrimitive()) {
                ver = meta.get("format_version").getAsString();
            } else if (meta.has("format") && meta.get("format").isJsonPrimitive()) {
                ver = meta.get("format").getAsString();
            }
        }
        String first = ver.trim().split("\\.")[0];
        try {
            return Integer.parseInt(first) >= 5;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static JsonObject convertAnimation(JsonObject ao, Map<String, String> groupUuidToBoneName, boolean invertAnimAxes) {
        JsonObject out = new JsonObject();
        boolean isOverride = ao.has("override") && ao.get("override").isJsonPrimitive() && ao.get("override").getAsBoolean();
        String rawLoop = getStr(ao, "loop", "once").toLowerCase(Locale.ROOT);
        boolean isLooping = "loop".equals(rawLoop);
        boolean isHold = "hold".equals(rawLoop) || (isOverride && "once".equals(rawLoop));
        if (isLooping) {
            out.addProperty("loop", true);
        } else if (isHold) {
            out.addProperty("loop", "hold_on_last_frame");
        } else {
            out.addProperty("loop", false);
        }

        double len = ao.has("length") && ao.get("length").isJsonPrimitive() ? ao.get("length").getAsDouble() : 0.5;
        len = Math.max(0.05, len);
        out.addProperty("animation_length", round4(len));

        JsonObject bonesOut = new JsonObject();
        if (ao.has("animators") && ao.get("animators").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : ao.getAsJsonObject("animators").entrySet()) {
                if (!e.getValue().isJsonObject()) continue;
                JsonObject animator = e.getValue().getAsJsonObject();
                if (!"bone".equalsIgnoreCase(getStr(animator, "type", "bone"))) continue;

                String rawBoneName = getStr(animator, "name", "");
                if (isUtilityBone(rawBoneName.trim().toLowerCase(Locale.ROOT))) continue;

                String bName = groupUuidToBoneName.getOrDefault(e.getKey(), sanitizeId(rawBoneName));
                if (bName.isEmpty() || isUtilityBone(bName)) continue;

                JsonArray kfs = animator.getAsJsonArray("keyframes");
                if (kfs == null || kfs.isEmpty()) continue;

                Map<String, List<KeyframeEntry>> byChan = new HashMap<>();
                for (JsonElement ke : kfs) {
                    if (!ke.isJsonObject()) continue;
                    JsonObject ko = ke.getAsJsonObject();
                    String ch = getStr(ko, "channel", "").toLowerCase(Locale.ROOT);
                    if ("position".equals(ch) || "rotation".equals(ch) || "scale".equals(ch)) {
                        double t = ko.has("time") && ko.get("time").isJsonPrimitive() ? ko.get("time").getAsDouble() : 0.0;
                        byChan.computeIfAbsent(ch, k -> new ArrayList<>()).add(new KeyframeEntry(t, ko));
                    }
                }

                JsonObject boneChannels = new JsonObject();
                for (String ch : List.of("position", "rotation", "scale")) {
                    List<KeyframeEntry> list = byChan.get(ch);
                    if (list == null || list.isEmpty()) continue;
                    list.sort(Comparator.comparingDouble(KeyframeEntry::time));

                    if (list.size() == 1 && Math.abs(list.get(0).time()) < 1e-4) {
                        JsonArray dps = list.get(0).kf().getAsJsonArray("data_points");
                        if (dps != null && !dps.isEmpty() && dps.get(0).isJsonObject()) {
                            boneChannels.add(ch, convertDataPoint(dps.get(0).getAsJsonObject(), ch, invertAnimAxes));
                            continue;
                        }
                    }

                    boolean hasCatmull = list.stream()
                            .anyMatch(ke -> "catmullrom".equals(getStr(ke.kf(), "interpolation", "linear")));
                    if (hasCatmull) {
                        List<NumericKeyframe> numericKfs = tryBuildNumericKeyframes(list, ch, invertAnimAxes);
                        if (numericKfs != null) {
                            JsonObject baked = bakeCatmullromChannel(numericKfs, len, isLooping);
                            if (!baked.isEmpty()) {
                                boneChannels.add(ch, baked);
                                continue;
                            }
                        }
                    }

                    JsonObject timeline = new JsonObject();
                    int lastIdx = list.size() - 1;
                    String prevInterp = null;
                    JsonArray prevPostVal = null;
                    for (int idx = 0; idx < list.size(); idx++) {
                        KeyframeEntry ke = list.get(idx);
                        JsonArray dps = ke.kf().getAsJsonArray("data_points");
                        if (dps == null || dps.isEmpty() || !dps.get(0).isJsonObject()) continue;

                        double t = ke.time();
                        String tKey = fmtTimeKey(t);
                        String interp = getStr(ke.kf(), "interpolation", "linear");
                        JsonArray curFirst = convertDataPoint(dps.get(0).getAsJsonObject(), ch, invertAnimAxes);
                        JsonArray curLast = (dps.size() >= 2 && dps.get(1).isJsonObject())
                                ? convertDataPoint(dps.get(1).getAsJsonObject(), ch, invertAnimAxes)
                                : curFirst;

                        JsonElement entry;
                        if ("catmullrom".equals(interp)) {
                            boolean forceLinear = isHold && idx == lastIdx;
                            boolean includePre = (prevInterp == null && t > 1e-4)
                                    || (prevInterp != null && !"catmullrom".equals(prevInterp));
                            JsonObject obj = new JsonObject();
                            if (includePre) {
                                obj.add("pre", curFirst);
                                obj.add("post", curLast);
                            } else {
                                obj.add("post", curFirst);
                            }
                            obj.addProperty("lerp_mode", forceLinear ? "linear" : "catmullrom");
                            entry = obj;
                        } else if (dps.size() >= 2 && dps.get(1).isJsonObject()) {
                            JsonObject obj = new JsonObject();
                            obj.add("pre", curFirst);
                            obj.add("post", curLast);
                            entry = obj;
                        } else if ("step".equals(prevInterp) && prevPostVal != null) {
                            JsonObject obj = new JsonObject();
                            obj.add("pre", prevPostVal);
                            obj.add("post", curFirst);
                            entry = obj;
                        } else {
                            entry = curFirst;
                        }
                        timeline.add(tKey, entry);
                        prevInterp = interp;
                        prevPostVal = curLast;
                    }
                    if (!timeline.isEmpty()) {
                        boneChannels.add(ch, timeline);
                    }
                }
                if (!boneChannels.isEmpty()) {
                    bonesOut.add(bName, boneChannels);
                }
            }
        }
        out.add("bones", bonesOut);
        return out;
    }

    private static List<NumericKeyframe> tryBuildNumericKeyframes(
            List<KeyframeEntry> list, String channel, boolean invertAnimAxes) {
        List<NumericKeyframe> out = new ArrayList<>(list.size());
        for (KeyframeEntry ke : list) {
            JsonArray dps = ke.kf().getAsJsonArray("data_points");
            if (dps == null || dps.size() != 1 || !dps.get(0).isJsonObject()) return null;
            double[] v = tryConvertNumericDp(dps.get(0).getAsJsonObject(), channel, invertAnimAxes);
            if (v == null) return null;
            String interp = getStr(ke.kf(), "interpolation", "linear");
            out.add(new NumericKeyframe(Math.max(0.0, ke.time()), v, interp));
        }
        return out;
    }

    private static double[] tryConvertNumericDp(JsonObject dp, String channel, boolean invertAnimAxes) {
        double def = "scale".equals(channel) ? 1.0 : 0.0;
        boolean nx = invertAnimAxes && ("rotation".equals(channel) || "position".equals(channel));
        boolean ny = invertAnimAxes && "rotation".equals(channel);
        Double x = parseNumericAnimComponent(dp.get("x"), def, nx);
        Double y = parseNumericAnimComponent(dp.get("y"), def, ny);
        Double z = parseNumericAnimComponent(dp.get("z"), def, false);
        if (x == null || y == null || z == null) return null;
        return new double[]{x, y, z};
    }

    private static Double parseNumericAnimComponent(JsonElement val, double def, boolean negate) {
        double n;
        if (val == null || val.isJsonNull()) {
            n = def;
        } else if (val.isJsonPrimitive()) {
            JsonPrimitive p = val.getAsJsonPrimitive();
            if (p.isNumber()) {
                n = p.getAsDouble();
            } else if (p.isString()) {
                String trimmed = p.getAsString().trim();
                if (trimmed.isEmpty()) {
                    n = def;
                } else {
                    try {
                        n = Double.parseDouble(trimmed);
                    } catch (NumberFormatException e) {
                        return null;
                    }
                }
            } else {
                n = def;
            }
        } else {
            n = def;
        }
        double out = negate ? -n : n;
        return Math.abs(out) < 1e-6 ? 0.0 : out;
    }

    private static JsonArray convertDataPoint(JsonObject dp, String channel, boolean invertAnimAxes) {
        double def = "scale".equals(channel) ? 1.0 : 0.0;
        boolean nx = invertAnimAxes && ("rotation".equals(channel) || "position".equals(channel));
        boolean ny = invertAnimAxes && "rotation".equals(channel);
        JsonArray arr = new JsonArray();
        arr.add(parseAnimComponent(dp.get("x"), def, nx));
        arr.add(parseAnimComponent(dp.get("y"), def, ny));
        arr.add(parseAnimComponent(dp.get("z"), def, false));
        return arr;
    }

    private static JsonElement parseAnimComponent(JsonElement val, double def, boolean negate) {
        if (val == null || val.isJsonNull()) {
            return new JsonPrimitive(round4(negate ? -def : def));
        }
        if (val.isJsonPrimitive()) {
            JsonPrimitive p = val.getAsJsonPrimitive();
            if (p.isNumber()) {
                double out = negate ? -p.getAsDouble() : p.getAsDouble();
                return new JsonPrimitive(round4(Math.abs(out) < 1e-6 ? 0.0 : out));
            }
            if (p.isString()) {
                String trimmed = p.getAsString().trim();
                if (trimmed.isEmpty()) {
                    return new JsonPrimitive(round4(negate ? -def : def));
                }
                try {
                    double n = Double.parseDouble(trimmed);
                    double out = negate ? -n : n;
                    return new JsonPrimitive(round4(Math.abs(out) < 1e-6 ? 0.0 : out));
                } catch (NumberFormatException e) {
                    return new JsonPrimitive(negate ? "-(" + trimmed + ")" : trimmed);
                }
            }
        }
        return new JsonPrimitive(round4(negate ? -def : def));
    }

    private static double[] catmullromEval(double[] p0, double[] p1, double[] p2, double[] p3, double t) {
        double t2 = t * t;
        double t3 = t2 * t;
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            out[i] = 0.5 * ((2.0 * p1[i])
                    + (-p0[i] + p2[i]) * t
                    + (2.0 * p0[i] - 5.0 * p1[i] + 4.0 * p2[i] - p3[i]) * t2
                    + (-p0[i] + 3.0 * p1[i] - 3.0 * p2[i] + p3[i]) * t3);
        }
        return out;
    }

    private static JsonObject bakeCatmullromChannel(
            List<NumericKeyframe> keyframes, double animLength, boolean isLooping) {
        JsonObject timeline = new JsonObject();
        if (keyframes.isEmpty()) return timeline;
        if (keyframes.size() == 1) {
            NumericKeyframe k = keyframes.get(0);
            timeline.add(fmtTimeKey(k.time()), vec3(round4(k.val()[0]), round4(k.val()[1]), round4(k.val()[2])));
            return timeline;
        }

        double firstT = keyframes.get(0).time();
        double lastT = keyframes.get(keyframes.size() - 1).time();
        double maxT = animLength > 0.0 ? Math.max(animLength, lastT) : lastT;
        boolean shouldWrap = isLooping && firstT < 0.01 && Math.abs(lastT - maxT) < 0.01;
        double step = 0.05;

        List<SampledPoint> samples = new ArrayList<>();
        double curT = 0.0;
        while (curT <= maxT + 0.001) {
            double time = Math.min(curT, maxT);
            double[] val;
            if (time <= firstT) {
                val = keyframes.get(0).val();
            } else if (time >= lastT) {
                val = keyframes.get(keyframes.size() - 1).val();
            } else {
                int p1Idx = 0;
                for (int i = 0; i < keyframes.size(); i++) {
                    if (keyframes.get(i).time() <= time) p1Idx = i;
                }
                int p2Idx = Math.min(p1Idx + 1, keyframes.size() - 1);
                double segStart = keyframes.get(p1Idx).time();
                double segEnd = keyframes.get(p2Idx).time();
                double segLen = segEnd - segStart;
                double localT = segLen > 1e-6 ? (time - segStart) / segLen : 0.0;
                String segInterp = keyframes.get(p1Idx).interp();

                double[] p1 = keyframes.get(p1Idx).val();
                double[] p2 = keyframes.get(p2Idx).val();
                if ("step".equals(segInterp)) {
                    val = p1;
                } else if ("catmullrom".equals(segInterp) || "catmullrom".equals(keyframes.get(p2Idx).interp())) {
                    double[] p0 = (p1Idx > 0) ? keyframes.get(p1Idx - 1).val()
                            : (shouldWrap ? keyframes.get(keyframes.size() - 1).val() : p1);
                    double[] p3 = (p2Idx + 1 < keyframes.size()) ? keyframes.get(p2Idx + 1).val()
                            : (shouldWrap ? keyframes.get(0).val() : p2);
                    val = catmullromEval(p0, p1, p2, p3, localT);
                } else {
                    val = new double[]{
                            p1[0] + (p2[0] - p1[0]) * localT,
                            p1[1] + (p2[1] - p1[1]) * localT,
                            p1[2] + (p2[2] - p1[2]) * localT
                    };
                }
            }
            samples.add(new SampledPoint(round4(time), new double[]{round4(val[0]), round4(val[1]), round4(val[2])}));
            curT += step;
        }

        double tol = 0.05;
        List<SampledPoint> reduced = new ArrayList<>();
        if (!samples.isEmpty()) reduced.add(samples.get(0));
        for (int i = 1; i < samples.size() - 1; i++) {
            SampledPoint prev = reduced.get(reduced.size() - 1);
            SampledPoint curr = samples.get(i);
            SampledPoint next = samples.get(i + 1);
            double dt = next.time() - prev.time();
            if (dt <= 1e-6) continue;
            double ratio = (curr.time() - prev.time()) / dt;
            boolean needed = false;
            for (int c = 0; c < 3; c++) {
                double lin = prev.val()[c] + (next.val()[c] - prev.val()[c]) * ratio;
                if (Math.abs(lin - curr.val()[c]) > tol) {
                    needed = true;
                    break;
                }
            }
            if (needed) reduced.add(curr);
        }
        if (samples.size() > 1) reduced.add(samples.get(samples.size() - 1));

        for (SampledPoint sp : reduced) {
            timeline.add(fmtTimeKey(sp.time()), vec3(sp.val()[0], sp.val()[1], sp.val()[2]));
        }
        return timeline;
    }

    private static String fmtTimeKey(double t) {
        String s = String.format(Locale.ROOT, "%.4f", Math.max(0.0, t));
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '0') end--;
        if (end > 0 && s.charAt(end - 1) == '.') end--;
        String trimmed = s.substring(0, end);
        return trimmed.isEmpty() ? "0" : trimmed;
    }

    private static double positiveDouble(JsonObject obj, String key, double fallback) {
        if (obj.has(key) && obj.get(key).isJsonPrimitive()) {
            double v = obj.get(key).getAsDouble();
            if (v > 0.0) return v;
        }
        return fallback;
    }

    private static String uniqueBoneName(String base, Set<String> used) {
        String cand = base.isEmpty() ? "bone" : base;
        if (used.add(cand)) return cand;
        for (int i = 1; ; i++) {
            String next = cand + "_" + i;
            if (used.add(next)) return next;
        }
    }

    private static String sanitizeId(String s) {
        if (s == null) return "";
        return s.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_").replaceAll("^_+|_+$", "");
    }

    private static double[] readVec3(JsonArray a, double dx, double dy, double dz) {
        if (a == null || a.size() < 3) return new double[]{dx, dy, dz};
        return new double[]{a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble()};
    }

    private static JsonArray vec2(double x, double y) {
        JsonArray a = new JsonArray(); a.add(x); a.add(y); return a;
    }

    private static JsonArray vec3(double x, double y, double z) {
        JsonArray a = new JsonArray(); a.add(x); a.add(y); a.add(z); return a;
    }

    private static double round4(double v) {
        double r = Math.round(v * 10000.0) / 10000.0;
        return r == 0.0 ? 0.0 : r;
    }

    private static String getStr(JsonObject o, String key, String def) {
        return (o != null && o.has(key) && o.get(key).isJsonPrimitive()) ? o.get(key).getAsString() : def;
    }

    private static final double ZF_PLANE_EPS = 0.02;
    private static final double ZF_COPLANAR_TOL = 0.015;
    private static final double ZF_OVERLAP_MIN = 0.01;
    private static final double ZF_BIAS = 0.02;
    private static final String[] ZF_NEG_FACES = {"east", "down", "north"};
    private static final String[] ZF_POS_FACES = {"west", "up", "south"};

    private static void mitigateZFighting(JsonArray bonesArr) {
        if (bonesArr == null || bonesArr.isEmpty()) return;

        // Compute rest-pose zero-rotation ancestor chain per bone
        Map<String, JsonObject> boneByName = new LinkedHashMap<>();
        for (JsonElement be : bonesArr) {
            if (!be.isJsonObject()) continue;
            JsonObject b = be.getAsJsonObject();
            String bn = getStr(b, "name", "");
            if (!bn.isEmpty()) boneByName.put(bn, b);
        }
        Map<String, Boolean> zeroChainCache = new HashMap<>();

        List<JsonObject> cubeObjs = new ArrayList<>();
        List<String> rotKeys = new ArrayList<>();

        int boneIdx = 0;
        for (JsonElement be : bonesArr) {
            if (!be.isJsonObject()) {
                boneIdx++;
                continue;
            }
            JsonObject b = be.getAsJsonObject();
            String bn = getStr(b, "name", "");
            boolean zeroChain = isZeroRestRotChain(bn, boneByName, zeroChainCache, new HashSet<>());
            if (b.has("cubes") && b.get("cubes").isJsonArray()) {
                for (JsonElement ce : b.getAsJsonArray("cubes")) {
                    if (!ce.isJsonObject()) continue;
                    JsonObject cube = ce.getAsJsonObject();

                    // Pass 0: zero-thickness double-sided plane separation
                    double[] orig = readVec3(cube.getAsJsonArray("origin"), 0, 0, 0);
                    double[] size = readVec3(cube.getAsJsonArray("size"), 0, 0, 0);
                    int flatAxis = -1;
                    int flatCount = 0;
                    for (int a = 0; a < 3; a++) {
                        if (size[a] < 0.001) {
                            flatAxis = a;
                            flatCount++;
                        }
                    }
                    if (flatCount == 1 && cube.has("uv") && cube.get("uv").isJsonObject()) {
                        JsonObject uv = cube.getAsJsonObject("uv");
                        String neg = ZF_NEG_FACES[flatAxis];
                        String pos = ZF_POS_FACES[flatAxis];
                        if (uv.has(neg) && uv.has(pos)) {
                            orig[flatAxis] -= ZF_PLANE_EPS * 0.5;
                            size[flatAxis] = ZF_PLANE_EPS;
                            cube.add("origin", vec3(round4(orig[0]), round4(orig[1]), round4(orig[2])));
                            cube.add("size", vec3(round4(size[0]), round4(size[1]), round4(size[2])));
                            for (String k : List.copyOf(uv.keySet())) {
                                if (!k.equals(neg) && !k.equals(pos)) uv.remove(k);
                            }
                        }
                    }

                    cubeObjs.add(cube);
                    String cubeRot = quantizedCubeRotKey(cube);
                    if (zeroChain && "0".equals(cubeRot)) {
                        rotKeys.add("0");
                    } else {
                        rotKeys.add(boneIdx + ":" + cubeRot);
                    }
                }
            }
            boneIdx++;
        }

        // Pass 1..3: coplanar overlapping faces
        int count = cubeObjs.size();
        if (count < 2) return;
        double[][] mins = new double[count][3];
        double[][] maxs = new double[count][3];
        double[] vols = new double[count];
        for (int pass = 0; pass < 3; pass++) {
            for (int i = 0; i < count; i++) {
                JsonObject c = cubeObjs.get(i);
                double[] orig = readVec3(c.getAsJsonArray("origin"), 0, 0, 0);
                double[] size = readVec3(c.getAsJsonArray("size"), 0, 0, 0);
                double inf = c.has("inflate") && c.get("inflate").isJsonPrimitive() ? c.get("inflate").getAsDouble() : 0.0;
                double v = 1.0;
                for (int a = 0; a < 3; a++) {
                    mins[i][a] = orig[a] - inf;
                    maxs[i][a] = orig[a] + size[a] + inf;
                    v *= Math.max(1e-4, maxs[i][a] - mins[i][a]);
                }
                vols[i] = Math.max(1e-4, v);
            }

            boolean[][] nudge = new boolean[count][6];
            boolean any = false;
            for (int i = 0; i < count; i++) {
                JsonObject ci = cubeObjs.get(i);
                String ri = rotKeys.get(i);
                for (int j = i + 1; j < count; j++) {
                    if (!ri.equals(rotKeys.get(j))) continue;
                    JsonObject cj = cubeObjs.get(j);
                    for (int a = 0; a < 3; a++) {
                        int o1 = (a + 1) % 3;
                        int o2 = (a + 2) % 3;
                        double ov1 = Math.min(maxs[i][o1], maxs[j][o1]) - Math.max(mins[i][o1], mins[j][o1]);
                        double ov2 = Math.min(maxs[i][o2], maxs[j][o2]) - Math.max(mins[i][o2], mins[j][o2]);
                        if (ov1 <= ZF_OVERLAP_MIN || ov2 <= ZF_OVERLAP_MIN) continue;

                        if (hasCubeFace(ci, ZF_NEG_FACES[a]) && hasCubeFace(cj, ZF_NEG_FACES[a])
                                && Math.abs(mins[i][a] - mins[j][a]) < ZF_COPLANAR_TOL) {
                            int w = vols[i] < vols[j] - 1e-3 ? i : j;
                            nudge[w][a * 2] = true;
                            any = true;
                        }
                        if (hasCubeFace(ci, ZF_POS_FACES[a]) && hasCubeFace(cj, ZF_POS_FACES[a])
                                && Math.abs(maxs[i][a] - maxs[j][a]) < ZF_COPLANAR_TOL) {
                            int w = vols[i] < vols[j] - 1e-3 ? i : j;
                            nudge[w][a * 2 + 1] = true;
                            any = true;
                        }
                    }
                }
            }
            if (!any) break;

            for (int i = 0; i < count; i++) {
                boolean mod = false;
                for (int s = 0; s < 6; s++) {
                    if (nudge[i][s]) { mod = true; break; }
                }
                if (!mod) continue;
                JsonObject c = cubeObjs.get(i);
                double[] orig = readVec3(c.getAsJsonArray("origin"), 0, 0, 0);
                double[] size = readVec3(c.getAsJsonArray("size"), 0, 0, 0);
                for (int a = 0; a < 3; a++) {
                    if (nudge[i][a * 2]) {
                        orig[a] -= ZF_BIAS;
                        size[a] += ZF_BIAS;
                    }
                    if (nudge[i][a * 2 + 1]) {
                        size[a] += ZF_BIAS;
                    }
                }
                c.add("origin", vec3(round4(orig[0]), round4(orig[1]), round4(orig[2])));
                c.add("size", vec3(round4(size[0]), round4(size[1]), round4(size[2])));
            }
        }
    }

    private static boolean isZeroRestRotChain(String boneName, Map<String, JsonObject> boneByName,
                                              Map<String, Boolean> cache, Set<String> visiting) {
        if (boneName == null || boneName.isEmpty()) return true;
        Boolean cached = cache.get(boneName);
        if (cached != null) return cached;
        if (!visiting.add(boneName)) return true;
        JsonObject b = boneByName.get(boneName);
        if (b == null) {
            cache.put(boneName, true);
            return true;
        }
        boolean ok = true;
        if (b.has("rotation") && b.get("rotation").isJsonArray()) {
            double[] r = readVec3(b.getAsJsonArray("rotation"), 0, 0, 0);
            if (Math.abs(r[0]) > 1e-4 || Math.abs(r[1]) > 1e-4 || Math.abs(r[2]) > 1e-4) ok = false;
        }
        if (ok) {
            String parent = getStr(b, "parent", "");
            if (!parent.isEmpty()) ok = isZeroRestRotChain(parent, boneByName, cache, visiting);
        }
        cache.put(boneName, ok);
        return ok;
    }

    private static boolean hasCubeFace(JsonObject cube, String faceName) {
        if (!cube.has("uv")) return false;
        if (cube.get("uv").isJsonObject()) return cube.getAsJsonObject("uv").has(faceName);
        return cube.get("uv").isJsonArray();
    }

    private static String quantizedCubeRotKey(JsonObject cube) {
        if (!cube.has("rotation") || !cube.get("rotation").isJsonArray()) return "0";
        double[] r = readVec3(cube.getAsJsonArray("rotation"), 0, 0, 0);
        if (Math.abs(r[0]) <= 1e-4 && Math.abs(r[1]) <= 1e-4 && Math.abs(r[2]) <= 1e-4) return "0";
        double[] p = cube.has("pivot") && cube.get("pivot").isJsonArray()
                ? readVec3(cube.getAsJsonArray("pivot"), 0, 0, 0) : new double[]{0, 0, 0};
        return String.format(Locale.ROOT, "%.2f,%.2f,%.2f@%.2f,%.2f,%.2f", r[0], r[1], r[2], p[0], p[1], p[2]);
    }
}
