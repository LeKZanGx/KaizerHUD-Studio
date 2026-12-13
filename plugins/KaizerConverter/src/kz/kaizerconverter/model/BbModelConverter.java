package kz.kaizerconverter.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import kz.kaizerconverter.j2b.TextureStitcher;
import kz.kaizerconverter.render.IconPackBuilder;
import kz.kaizerconverter.util.ReportWriter;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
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
 * matching {@code KaizerCore}'s {@code BedrockModelBridge} 24-bit property protocol ({@code kaizer:a*}, {@code kaizer:b*}, {@code kaizer:tint}).
 */
public final class BbModelConverter {

    public record ConvertSummary(int convertedCount, int skippedCount) {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Gson COMPACT = new GsonBuilder().create();
    private static final String NAMESPACE = "kaizer_meg";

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
                String modelId = sanitizeId(rawName.substring(0, rawName.length() - ".bbmodel".length()));
                if (modelId.isEmpty() || !seenIds.add(modelId)) continue;
                try {
                    JsonObject entry = convertSingle(modelId, bbFile, zipFiles);
                    if (entry != null) {
                        modelsManifest.add(modelId, entry);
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
            zipFiles.put("kaizer_models.json", GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
        }

        return new ConvertSummary(converted, skipped);
    }

    private static JsonObject convertSingle(String modelId, Path bbFile, Map<String, byte[]> zipFiles) throws IOException {
        String text = Files.readString(bbFile, StandardCharsets.UTF_8);
        JsonObject bb = JsonParser.parseString(text).getAsJsonObject();

        // 1. Extract and stitch embedded textures
        int resW = 64, resH = 64;
        if (bb.has("resolution") && bb.get("resolution").isJsonObject()) {
            JsonObject res = bb.getAsJsonObject("resolution");
            if (res.has("width")) resW = Math.max(1, res.get("width").getAsInt());
            if (res.has("height")) resH = Math.max(1, res.get("height").getAsInt());
        }

        TextureStitcher stitcher = new TextureStitcher();
        Map<Integer, String> texIdxToKey = new LinkedHashMap<>();
        if (bb.has("textures") && bb.get("textures").isJsonArray()) {
            JsonArray texArr = bb.getAsJsonArray("textures");
            for (int i = 0; i < texArr.size(); i++) {
                if (!texArr.get(i).isJsonObject()) continue;
                JsonObject to = texArr.get(i).getAsJsonObject();
                String src = getStr(to, "source", "");
                int comma = src.indexOf(',');
                if (comma < 0) continue;
                try {
                    byte[] png = Base64.getDecoder().decode(src.substring(comma + 1).replaceAll("\\s+", ""));
                    BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
                    if (img != null) {
                        String key = "t" + i;
                        stitcher.add(key, img);
                        texIdxToKey.put(i, key);
                    }
                } catch (Exception ignored) {}
            }
        }

        TextureStitcher.StitchedAtlas atlas = stitcher.stitch();
        String kmKey = "km_" + IconPackBuilder.shortHash(modelId);
        String texPath = "textures/entity/km/" + kmKey;
        zipFiles.put(texPath + ".png", atlas.toPngBytes());

        // 2. Index elements (cubes) by UUID & groups (Blockbench 5.x stores group metadata in top-level "groups")
        Map<String, JsonObject> cubesByUuid = new LinkedHashMap<>();
        if (bb.has("elements") && bb.get("elements").isJsonArray()) {
            for (JsonElement el : bb.getAsJsonArray("elements")) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                String type = getStr(o, "type", "cube");
                if (!"cube".equalsIgnoreCase(type)) continue;
                String uuid = getStr(o, "uuid", "");
                if (!uuid.isEmpty()) cubesByUuid.put(uuid, o);
            }
        }
        if (cubesByUuid.isEmpty()) return null;

        Map<String, JsonObject> groupsByUuid = new LinkedHashMap<>();
        if (bb.has("groups") && bb.get("groups").isJsonArray()) {
            for (JsonElement el : bb.getAsJsonArray("groups")) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                String uuid = getStr(o, "uuid", "");
                if (!uuid.isEmpty()) groupsByUuid.put(uuid, o);
            }
        }

        // 3. Walk outliner to build Bedrock bones hierarchy
        JsonArray bonesArr = new JsonArray();
        Set<String> boneNames = new LinkedHashSet<>();
        Map<String, String> groupUuidToBoneName = new LinkedHashMap<>();

        // Always create a root bone
        JsonObject rootBone = new JsonObject();
        rootBone.addProperty("name", "root");
        rootBone.add("pivot", vec3(0, 0, 0));
        JsonArray rootCubes = new JsonArray();
        bonesArr.add(rootBone);
        boneNames.add("root");

        if (bb.has("outliner") && bb.get("outliner").isJsonArray()) {
            walkOutliner(bb.getAsJsonArray("outliner"), "root", rootCubes,
                    cubesByUuid, groupsByUuid, bonesArr, boneNames, groupUuidToBoneName,
                    atlas, texIdxToKey, resW, resH);
        } else {
            for (JsonObject cubeObj : cubesByUuid.values()) {
                JsonObject c = convertCube(cubeObj, atlas, texIdxToKey, resW, resH);
                if (c != null) rootCubes.add(c);
            }
        }
        if (!rootCubes.isEmpty()) rootBone.add("cubes", rootCubes);

        List<String> sortedBones = new ArrayList<>(boneNames);
        Collections.sort(sortedBones);
        boolean hasHead = sortedBones.stream().anyMatch(b -> b.equals("head") || b.equals("h_head"));

        // 4. Write geometry JSON
        String geoId = "geometry." + NAMESPACE + "." + modelId;
        JsonObject geoRoot = new JsonObject();
        geoRoot.addProperty("format_version", "1.21.0");
        JsonArray geoList = new JsonArray();
        JsonObject geo = new JsonObject();
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", geoId);
        desc.addProperty("texture_width", atlas.width());
        desc.addProperty("texture_height", atlas.height());
        desc.addProperty("visible_bounds_width", 6.0);
        desc.addProperty("visible_bounds_height", 6.0);
        desc.add("visible_bounds_offset", vec3(0, 1.5, 0));
        geo.add("description", desc);
        geo.add("bones", bonesArr);
        geoList.add(geo);
        geoRoot.add("minecraft:geometry", geoList);
        zipFiles.put("models/entity/" + kmKey + ".geo.json",
                COMPACT.toJson(geoRoot).getBytes(StandardCharsets.UTF_8));

        // 5. Convert animations -> animations/km_*.animation.json & animation_controllers/km_*.ac.json
        JsonObject animsObj = new JsonObject();
        List<String> animNames = new ArrayList<>();
        if (bb.has("animations") && bb.get("animations").isJsonArray()) {
            for (JsonElement ae : bb.getAsJsonArray("animations")) {
                if (!ae.isJsonObject()) continue;
                JsonObject ao = ae.getAsJsonObject();
                String aName = sanitizeId(getStr(ao, "name", ""));
                if (aName.isEmpty() || animNames.contains(aName)) continue;

                JsonObject bAnim = convertAnimation(ao, groupUuidToBoneName);
                animsObj.add("animation." + NAMESPACE + "." + modelId + "." + aName, bAnim);
                animNames.add(aName);
            }
        }
        Collections.sort(animNames);

        if (!animsObj.isEmpty()) {
            JsonObject animRoot = new JsonObject();
            animRoot.addProperty("format_version", "1.8.0");
            animRoot.add("animations", animsObj);
            zipFiles.put("animations/" + kmKey + ".animation.json",
                    COMPACT.toJson(animRoot).getBytes(StandardCharsets.UTF_8));

            // Animation controllers driven by 24-bit kaizer:a<word> property
            JsonObject acRoot = new JsonObject();
            acRoot.addProperty("format_version", "1.10.0");
            JsonObject acs = new JsonObject();
            for (int idx = 0; idx < animNames.size(); idx++) {
                String aName = animNames.get(idx);
                int word = idx / 24;
                int bit = 1 << (idx % 24);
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

        // 6. Render controller driven by 24-bit kaizer:b<word> bone visibility + kaizer:tint overlay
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

        JsonArray partVis = new JsonArray();
        for (int idx = 0; idx < sortedBones.size(); idx++) {
            int word = idx / 24;
            int bit = 1 << (idx % 24);
            JsonObject pv = new JsonObject();
            pv.addProperty(sortedBones.get(idx),
                    "math.mod(math.floor(q.property('kaizer:b" + word + "') / " + bit + "), 2) == 1");
            partVis.add(pv);
        }
        rc.add("part_visibility", partVis);

        JsonObject overlay = new JsonObject();
        overlay.addProperty("r", "q.property('kaizer:tint') > 0 ? math.floor((q.property('kaizer:tint') - 1) / 4096) / 63.0 : 0.0");
        overlay.addProperty("g", "q.property('kaizer:tint') > 0 ? math.mod(math.floor((q.property('kaizer:tint') - 1) / 64), 64) / 63.0 : 0.0");
        overlay.addProperty("b", "q.property('kaizer:tint') > 0 ? math.mod(q.property('kaizer:tint') - 1, 64) / 63.0 : 0.0");
        overlay.addProperty("a", "q.property('kaizer:tint') > 0 ? 0.52 : 0.0");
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
        eMats.addProperty("default", "entity_alphatest");
        ed.add("materials", eMats);
        JsonObject eTex = new JsonObject();
        eTex.addProperty("default", texPath);
        ed.add("textures", eTex);
        JsonObject eGeo = new JsonObject();
        eGeo.addProperty("default", geoId);
        ed.add("geometry", eGeo);

        if (!animNames.isEmpty()) {
            JsonObject eAnims = new JsonObject();
            JsonArray eAnimate = new JsonArray();
            for (String aName : animNames) {
                eAnims.addProperty(aName, "animation." + NAMESPACE + "." + modelId + "." + aName);
                eAnims.addProperty("ctrl_" + aName, "controller.animation." + NAMESPACE + "." + modelId + "." + aName);
                eAnimate.add("ctrl_" + aName);
            }
            ed.add("animations", eAnims);
            JsonObject scripts = new JsonObject();
            scripts.add("animate", eAnimate);
            ed.add("scripts", scripts);
        }

        JsonArray eRcs = new JsonArray();
        eRcs.add(rcId);
        ed.add("render_controllers", eRcs);
        ce.add("description", ed);
        entRoot.add("minecraft:client_entity", ce);
        zipFiles.put("entity/" + kmKey + ".entity.json",
                COMPACT.toJson(entRoot).getBytes(StandardCharsets.UTF_8));

        // 8. kaizer_models.json manifest entry
        JsonObject manEntry = new JsonObject();
        JsonArray animArr = new JsonArray();
        for (String a : animNames) animArr.add(a);
        JsonArray boneArr = new JsonArray();
        for (String b : sortedBones) boneArr.add(b);
        manEntry.add("animations", animArr);
        manEntry.add("bones", boneArr);
        manEntry.addProperty("hasHead", hasHead);
        return manEntry;
    }

    private static void walkOutliner(
            JsonArray nodes,
            String parentBone,
            JsonArray parentCubes,
            Map<String, JsonObject> cubesByUuid,
            Map<String, JsonObject> groupsByUuid,
            JsonArray bonesArr,
            Set<String> boneNames,
            Map<String, String> groupUuidToBoneName,
            TextureStitcher.StitchedAtlas atlas,
            Map<Integer, String> texIdxToKey,
            int resW,
            int resH
    ) {
        for (JsonElement el : nodes) {
            if (el.isJsonPrimitive()) {
                JsonObject cubeObj = cubesByUuid.get(el.getAsString());
                if (cubeObj != null) {
                    JsonObject c = convertCube(cubeObj, atlas, texIdxToKey, resW, resH);
                    if (c != null) parentCubes.add(c);
                }
            } else if (el.isJsonObject()) {
                JsonObject grp = el.getAsJsonObject();
                String uuid = getStr(grp, "uuid", "");
                JsonObject meta = groupsByUuid.getOrDefault(uuid, grp);
                String rawName = getStr(meta, "name", "bone");
                String bName = uniqueBoneName(sanitizeId(rawName), boneNames);
                if (!uuid.isEmpty()) groupUuidToBoneName.put(uuid, bName);

                double[] orig = readVec3(meta.getAsJsonArray("origin"), 0, 0, 0);
                double[] rot = readVec3(meta.getAsJsonArray("rotation"), 0, 0, 0);

                JsonObject bone = new JsonObject();
                bone.addProperty("name", bName);
                bone.addProperty("parent", parentBone);
                bone.add("pivot", vec3(round4(-orig[0]), round4(orig[1]), round4(orig[2])));
                if (Math.abs(rot[0]) > 0.001 || Math.abs(rot[1]) > 0.001 || Math.abs(rot[2]) > 0.001) {
                    bone.add("rotation", vec3(round4(-rot[0]), round4(-rot[1]), round4(rot[2])));
                }
                JsonArray myCubes = new JsonArray();
                bonesArr.add(bone);

                if (grp.has("children") && grp.get("children").isJsonArray()) {
                    walkOutliner(grp.getAsJsonArray("children"), bName, myCubes,
                            cubesByUuid, groupsByUuid, bonesArr, boneNames, groupUuidToBoneName,
                            atlas, texIdxToKey, resW, resH);
                }
                if (!myCubes.isEmpty()) bone.add("cubes", myCubes);
            }
        }
    }

    private static JsonObject convertCube(
            JsonObject cubeObj,
            TextureStitcher.StitchedAtlas atlas,
            Map<Integer, String> texIdxToKey,
            int resW,
            int resH
    ) {
        double[] from = readVec3(cubeObj.getAsJsonArray("from"), 0, 0, 0);
        double[] to = readVec3(cubeObj.getAsJsonArray("to"), 0, 0, 0);
        double minX = Math.min(from[0], to[0]), minY = Math.min(from[1], to[1]), minZ = Math.min(from[2], to[2]);
        double sx = Math.abs(to[0] - from[0]), sy = Math.abs(to[1] - from[1]), sz = Math.abs(to[2] - from[2]);

        JsonObject cube = new JsonObject();
        cube.add("origin", vec3(round4(-(minX + sx)), round4(minY), round4(minZ)));
        cube.add("size", vec3(round4(sx), round4(sy), round4(sz)));

        if (cubeObj.has("inflate") && cubeObj.get("inflate").isJsonPrimitive()) {
            double inf = cubeObj.get("inflate").getAsDouble();
            if (Math.abs(inf) > 0.0001) cube.addProperty("inflate", round4(inf));
        }

        if (cubeObj.has("rotation") && cubeObj.get("rotation").isJsonArray()) {
            double[] rot = readVec3(cubeObj.getAsJsonArray("rotation"), 0, 0, 0);
            if (Math.abs(rot[0]) > 0.001 || Math.abs(rot[1]) > 0.001 || Math.abs(rot[2]) > 0.001) {
                double[] orig = readVec3(cubeObj.getAsJsonArray("origin"), 0, 0, 0);
                cube.add("pivot", vec3(round4(-orig[0]), round4(orig[1]), round4(orig[2])));
                cube.add("rotation", vec3(round4(-rot[0]), round4(-rot[1]), round4(rot[2])));
            }
        }

        JsonObject uvMap = new JsonObject();
        if (cubeObj.has("faces") && cubeObj.get("faces").isJsonObject()) {
            for (Map.Entry<String, JsonElement> fe : cubeObj.getAsJsonObject("faces").entrySet()) {
                if (!fe.getValue().isJsonObject()) continue;
                String dir = fe.getKey().toLowerCase(Locale.ROOT);
                JsonObject face = fe.getValue().getAsJsonObject();
                if (!face.has("texture") || face.get("texture").isJsonNull()) continue;
                int tIdx = face.get("texture").isJsonPrimitive() ? face.get("texture").getAsInt() : 0;
                String tKey = texIdxToKey.get(tIdx);
                TextureStitcher.SpriteRect sprite = tKey == null ? null : atlas.sprites().get(tKey);
                if (sprite == null && !atlas.sprites().isEmpty()) {
                    sprite = atlas.sprites().values().iterator().next();
                }
                if (sprite == null) continue;

                double[] fUv = face.has("uv") && face.get("uv").isJsonArray()
                        ? readVec4(face.getAsJsonArray("uv")) : new double[]{0, 0, resW, resH};

                double sxMul = sprite.width() / (double) resW;
                double syMul = sprite.height() / (double) resH;

                double bu, bv, bsu, bsv;
                if ("up".equals(dir) || "down".equals(dir)) {
                    bu = sprite.x() + fUv[2] * sxMul;
                    bv = sprite.y() + fUv[3] * syMul;
                    bsu = (fUv[0] - fUv[2]) * sxMul;
                    bsv = (fUv[1] - fUv[3]) * syMul;
                } else {
                    bu = sprite.x() + fUv[0] * sxMul;
                    bv = sprite.y() + fUv[1] * syMul;
                    bsu = (fUv[2] - fUv[0]) * sxMul;
                    bsv = (fUv[3] - fUv[1]) * syMul;
                }

                String bDir = switch (dir) {
                    case "east" -> "west";
                    case "west" -> "east";
                    default -> dir;
                };
                JsonObject fObj = new JsonObject();
                fObj.add("uv", vec2(round4(bu), round4(bv)));
                fObj.add("uv_size", vec2(round4(bsu), round4(bsv)));
                uvMap.add(bDir, fObj);
            }
        }
        if (uvMap.isEmpty()) return null;
        cube.add("uv", uvMap);
        return cube;
    }

    private static JsonObject convertAnimation(JsonObject ao, Map<String, String> groupUuidToBoneName) {
        JsonObject out = new JsonObject();
        String loop = getStr(ao, "loop", "once").toLowerCase(Locale.ROOT);
        if ("loop".equals(loop)) out.addProperty("loop", true);
        else if ("hold".equals(loop)) out.addProperty("loop", "hold_on_last_frame");

        double len = ao.has("length") && ao.get("length").isJsonPrimitive() ? ao.get("length").getAsDouble() : 0.0;
        if (len > 0) out.addProperty("animation_length", round4(len));

        JsonObject bonesOut = new JsonObject();
        if (ao.has("animators") && ao.get("animators").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : ao.getAsJsonObject("animators").entrySet()) {
                if (!e.getValue().isJsonObject()) continue;
                JsonObject animator = e.getValue().getAsJsonObject();
                if (!"bone".equalsIgnoreCase(getStr(animator, "type", "bone"))) continue;
                String bName = groupUuidToBoneName.getOrDefault(e.getKey(), sanitizeId(getStr(animator, "name", "")));
                if (bName.isEmpty()) continue;

                JsonArray kfs = animator.getAsJsonArray("keyframes");
                if (kfs == null || kfs.isEmpty()) continue;

                Map<Double, double[]> pos = new TreeMap<>();
                Map<Double, double[]> rot = new TreeMap<>();
                Map<Double, double[]> scl = new TreeMap<>();

                for (JsonElement ke : kfs) {
                    if (!ke.isJsonObject()) continue;
                    JsonObject ko = ke.getAsJsonObject();
                    String ch = getStr(ko, "channel", "").toLowerCase(Locale.ROOT);
                    double time = ko.has("time") ? ko.get("time").getAsDouble() : 0.0;
                    JsonArray dps = ko.getAsJsonArray("data_points");
                    if (dps == null || dps.isEmpty() || !dps.get(0).isJsonObject()) continue;
                    JsonObject dp = dps.get(0).getAsJsonObject();
                    double x = parseNum(dp.get("x")), y = parseNum(dp.get("y")), z = parseNum(dp.get("z"));
                    switch (ch) {
                        case "position" -> pos.put(time, new double[]{round4(-x), round4(y), round4(z)});
                        case "rotation" -> rot.put(time, new double[]{round4(-x), round4(-y), round4(z)});
                        case "scale" -> scl.put(time, new double[]{round4(x), round4(y), round4(z)});
                    }
                }

                JsonObject bObj = new JsonObject();
                if (!pos.isEmpty()) bObj.add("position", toKeyframeMap(pos));
                if (!rot.isEmpty()) bObj.add("rotation", toKeyframeMap(rot));
                if (!scl.isEmpty()) bObj.add("scale", toKeyframeMap(scl));
                if (!bObj.isEmpty()) bonesOut.add(bName, bObj);
            }
        }
        out.add("bones", bonesOut);
        return out;
    }

    private static JsonObject toKeyframeMap(Map<Double, double[]> map) {
        JsonObject o = new JsonObject();
        for (Map.Entry<Double, double[]> e : map.entrySet()) {
            String tk = (e.getKey() == Math.floor(e.getKey()))
                    ? String.valueOf((long) Math.floor(e.getKey()))
                    : String.valueOf(round4(e.getKey()));
            o.add(tk, vec3(e.getValue()[0], e.getValue()[1], e.getValue()[2]));
        }
        return o;
    }

    private static double parseNum(JsonElement el) {
        if (el == null || el.isJsonNull()) return 0.0;
        try {
            return el.getAsDouble();
        } catch (Exception e) {
            try { return Double.parseDouble(el.getAsString().trim()); }
            catch (Exception e2) { return 0.0; }
        }
    }

    private static String uniqueBoneName(String base, Set<String> used) {
        String cand = base.isEmpty() ? "bone" : base;
        if (used.add(cand)) return cand;
        for (int i = 2; ; i++) {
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

    private static double[] readVec4(JsonArray a) {
        if (a == null || a.size() < 4) return new double[]{0, 0, 16, 16};
        return new double[]{a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble(), a.get(3).getAsDouble()};
    }

    private static JsonArray vec2(double x, double y) {
        JsonArray a = new JsonArray(); a.add(x); a.add(y); return a;
    }

    private static JsonArray vec3(double x, double y, double z) {
        JsonArray a = new JsonArray(); a.add(x); a.add(y); a.add(z); return a;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private static String getStr(JsonObject o, String key, String def) {
        return (o != null && o.has(key) && o.get(key).isJsonPrimitive()) ? o.get(key).getAsString() : def;
    }
}
