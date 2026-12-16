package kz.kaizerconverter.j2b;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Converts Java JSON cuboid models ({@code elements[]}) into Bedrock {@code format_version: 1.21.0}
 * geometry JSON for both 3D attachable items ({@code kz_root/kz_x/kz_y/kz_z}) and custom blocks
 * ({@code b_kz_*}), using exact Rainbow/Blockbench coordinate inversion & Y-axis UV flip math.
 */
public final class BedrockGeometryBuilder {

    private BedrockGeometryBuilder() {}

    public record BuiltGeometry(JsonObject geometryJson, JsonObject displayMap, int cubeCount) {}

    /**
     * Builds a Bedrock 3D item geometry with {@code kz_root -> kz_x -> kz_y -> kz_z} bone chain
     * for clean per-context display transform animations (first-person, third-person, head).
     */
    public static BuiltGeometry buildItemGeometry(
            String geoIdentifier,
            JsonArray elements,
            Map<String, String> textures,
            TextureStitcher.StitchedAtlas atlas,
            JsonObject displayObj
    ) {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.21.0");
        JsonArray geoArr = new JsonArray();
        JsonObject geo = new JsonObject();

        JsonArray cubes = buildCubes(elements, textures, atlas, true);
        double[] bounds = computeBounds(elements);

        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", geoIdentifier);
        desc.addProperty("texture_width", atlas.width());
        desc.addProperty("texture_height", atlas.height());
        desc.addProperty("visible_bounds_width", Math.max(2.0, Math.ceil(bounds[0] / 16.0) + 1.0));
        desc.addProperty("visible_bounds_height", Math.max(2.0, Math.ceil(bounds[1] / 16.0) + 1.0));
        desc.add("visible_bounds_offset", vec3(0.0, 0.5, 0.0));
        geo.add("description", desc);

        JsonArray bones = new JsonArray();

        JsonObject bRoot = new JsonObject();
        bRoot.addProperty("name", "kz_root");
        bRoot.addProperty("binding", "c.item_slot == 'head' ? 'head' : q.item_slot_to_bone_name(c.item_slot)");
        bRoot.add("pivot", vec3(0.0, 8.0, 0.0));
        bones.add(bRoot);

        JsonObject bX = new JsonObject();
        bX.addProperty("name", "kz_x");
        bX.addProperty("parent", "kz_root");
        bX.add("pivot", vec3(0.0, 8.0, 0.0));
        bones.add(bX);

        JsonObject bY = new JsonObject();
        bY.addProperty("name", "kz_y");
        bY.addProperty("parent", "kz_x");
        bY.add("pivot", vec3(0.0, 8.0, 0.0));
        bones.add(bY);

        JsonObject bZ = new JsonObject();
        bZ.addProperty("name", "kz_z");
        bZ.addProperty("parent", "kz_y");
        bZ.add("pivot", vec3(0.0, 8.0, 0.0));
        bZ.add("cubes", cubes);
        bones.add(bZ);

        geo.add("bones", bones);
        geoArr.add(geo);
        root.add("minecraft:geometry", geoArr);

        return new BuiltGeometry(root, displayObj, cubes.size());
    }

    /**
     * Builds a chest-worn 3D Elytra geometry bound to the player's {@code body} bone
     * (direct port of KaizerStudio {@code j2b/geometry.rs::build_3d_elytra_geometry}).
     */
    public static BuiltGeometry buildElytraGeometry(
            String geoIdentifier,
            JsonArray elements,
            Map<String, String> textures,
            TextureStitcher.StitchedAtlas atlas,
            JsonObject displayObj
    ) {
        JsonArray cubes = buildCubes(elements, textures, atlas, true);

        double sx = 1.0, sy = 1.0, sz = 1.0;
        double dx = 0.0, dy = 10.0, dz = 2.5;
        double rx = 0.0, ry = 0.0, rz = 0.0;

        if (displayObj != null && displayObj.has("head") && displayObj.get("head").isJsonObject()) {
            JsonObject ht = displayObj.getAsJsonObject("head");
            double[] tr = readVec3(ht.getAsJsonArray("translation"), 0, 0, 0);
            double[] sc = readVec3(ht.getAsJsonArray("scale"), 1, 1, 1);
            double[] rt = readVec3(ht.getAsJsonArray("rotation"), 0, 0, 0);
            if (tr[2] > 2.0) {
                double headBase = 0.625;
                sx = Math.max(0.1, Math.min(4.0, sc[0] * headBase));
                sy = Math.max(0.1, Math.min(4.0, sc[1] * headBase));
                sz = Math.max(0.1, Math.min(4.0, sc[2] * headBase));
                dx = -tr[0] * headBase;
                dy = 20.0 + tr[1] * headBase;
                dz = tr[2] * headBase;
                rx = -rt[0];
                ry = -rt[1];
                rz = rt[2];
            }
        } else if (elements != null) {
            double minZ = Double.POSITIVE_INFINITY;
            for (JsonElement el : elements) {
                if (!el.isJsonObject()) continue;
                JsonObject o = el.getAsJsonObject();
                double[] f = readVec3(o.getAsJsonArray("from"), 0, 0, 0);
                double[] t = readVec3(o.getAsJsonArray("to"), 16, 16, 16);
                minZ = Math.min(minZ, Math.min(f[2], t[2]) - 8.0);
            }
            if (Double.isFinite(minZ)) {
                dz = Math.max(2.5, Math.min(10.0, 2.0 - minZ));
            }
        }

        // Scale and shift every cube's origin, size, and pivot around [0, 8, 0]
        double[] scaleArr = {sx, sy, sz};
        double[] deltaArr = {dx, dy, dz};
        double[] center = {0.0, 8.0, 0.0};
        for (JsonElement ce : cubes) {
            if (!ce.isJsonObject()) continue;
            JsonObject c = ce.getAsJsonObject();
            if (c.has("origin") && c.get("origin").isJsonArray()) {
                double[] o = readVec3(c.getAsJsonArray("origin"), 0, 0, 0);
                c.add("origin", vec3(
                        round4((o[0] - center[0]) * scaleArr[0] + center[0] + deltaArr[0]),
                        round4((o[1] - center[1]) * scaleArr[1] + center[1] + deltaArr[1]),
                        round4((o[2] - center[2]) * scaleArr[2] + center[2] + deltaArr[2])
                ));
            }
            if (c.has("size") && c.get("size").isJsonArray()) {
                double[] s = readVec3(c.getAsJsonArray("size"), 0, 0, 0);
                c.add("size", vec3(round4(s[0] * scaleArr[0]), round4(s[1] * scaleArr[1]), round4(s[2] * scaleArr[2])));
            }
            if (c.has("pivot") && c.get("pivot").isJsonArray()) {
                double[] pv = readVec3(c.getAsJsonArray("pivot"), 0, 0, 0);
                c.add("pivot", vec3(
                        round4((pv[0] - center[0]) * scaleArr[0] + center[0] + deltaArr[0]),
                        round4((pv[1] - center[1]) * scaleArr[1] + center[1] + deltaArr[1]),
                        round4((pv[2] - center[2]) * scaleArr[2] + center[2] + deltaArr[2])
                ));
            }
        }

        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.21.0");
        JsonArray geoArr = new JsonArray();
        JsonObject geo = new JsonObject();

        double[] bounds = computeBounds(elements);
        double maxScale = Math.max(sx, Math.max(sy, sz));
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", geoIdentifier);
        desc.addProperty("texture_width", atlas.width());
        desc.addProperty("texture_height", atlas.height());
        desc.addProperty("visible_bounds_width", Math.max(4.0, Math.ceil((bounds[0] / 16.0) * maxScale) + 1.0));
        desc.addProperty("visible_bounds_height", Math.max(4.0, Math.ceil((bounds[1] / 16.0) * maxScale) + 1.0));
        desc.add("visible_bounds_offset", vec3(round4(dx / 16.0), round4(0.5 + dy / 16.0), round4(dz / 16.0)));
        geo.add("description", desc);

        JsonArray bones = new JsonArray();
        JsonObject bBody = new JsonObject();
        bBody.addProperty("name", "body");
        bBody.add("pivot", vec3(0.0, 24.0, 0.0));
        bones.add(bBody);

        JsonObject bEw = new JsonObject();
        bEw.addProperty("name", "kz_ew");
        bEw.addProperty("parent", "body");
        bEw.add("pivot", vec3(round4(dx), round4(8.0 + dy), round4(dz)));
        if (Math.abs(rx) > 1e-4 || Math.abs(ry) > 1e-4 || Math.abs(rz) > 1e-4) {
            bEw.add("rotation", vec3(round4(rx), round4(ry), round4(rz)));
        }
        bEw.add("cubes", cubes);
        bones.add(bEw);

        geo.add("bones", bones);
        geoArr.add(geo);
        root.add("minecraft:geometry", geoArr);
        return new BuiltGeometry(root, displayObj, cubes.size());
    }

    /** Builds a Bedrock custom block geometry (single centered bone with per-face {@code material_instance} support). */
    public static BuiltGeometry buildBlockGeometryMultiMat(
            String geoIdentifier,
            JsonArray elements,
            Map<String, String> textures,
            Map<String, String> texRefToMatKey
    ) {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.21.0");
        JsonArray geoArr = new JsonArray();
        JsonObject geo = new JsonObject();

        JsonArray cubes = buildBlockCubesMultiMat(elements, textures, texRefToMatKey);
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", geoIdentifier);
        desc.addProperty("texture_width", 16);
        desc.addProperty("texture_height", 16);
        desc.addProperty("visible_bounds_width", 2);
        desc.addProperty("visible_bounds_height", 2);
        desc.add("visible_bounds_offset", vec3(0.0, 0.5, 0.0));
        geo.add("description", desc);

        JsonArray bones = new JsonArray();
        JsonObject b = new JsonObject();
        b.addProperty("name", "block");
        b.add("pivot", vec3(0.0, 0.0, 0.0));
        b.add("cubes", cubes);
        bones.add(b);
        geo.add("bones", bones);

        geoArr.add(geo);
        root.add("minecraft:geometry", geoArr);
        return new BuiltGeometry(root, null, cubes.size());
    }

    /** Standard X-shaped cross geometry for custom flowers, crops, and saplings ({@code geometry.kaizer_j2b.cross}). */
    public static String crossBlockGeometryJson() {
        return "{\"format_version\":\"1.12.0\",\"minecraft:geometry\":[{\"description\":"
                + "{\"identifier\":\"geometry.kaizer_j2b.cross\",\"texture_width\":16,\"texture_height\":16,"
                + "\"visible_bounds_width\":2,\"visible_bounds_height\":2,\"visible_bounds_offset\":[0,0.5,0]},"
                + "\"bones\":[{\"name\":\"cross\",\"pivot\":[0,0,0],\"cubes\":["
                + "{\"origin\":[-8,0,0],\"size\":[16,16,0],\"pivot\":[0,8,0],\"rotation\":[0,45,0],"
                + "\"uv\":{\"north\":{\"uv\":[0,0],\"uv_size\":[16,16]},\"south\":{\"uv\":[0,0],\"uv_size\":[16,16]}}},"
                + "{\"origin\":[-8,0,0],\"size\":[16,16,0],\"pivot\":[0,8,0],\"rotation\":[0,-45,0],"
                + "\"uv\":{\"north\":{\"uv\":[0,0],\"uv_size\":[16,16]},\"south\":{\"uv\":[0,0],\"uv_size\":[16,16]}}}"
                + "]}]}]}";
    }

    private static JsonArray buildBlockCubesMultiMat(
            JsonArray elements,
            Map<String, String> textures,
            Map<String, String> texRefToMatKey
    ) {
        JsonArray cubes = new JsonArray();
        if (elements == null) return cubes;

        boolean hasPositiveCube = false;
        for (JsonElement el : elements) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            double[] f = readVec3(obj.getAsJsonArray("from"), 0, 0, 0);
            double[] t = readVec3(obj.getAsJsonArray("to"), 16, 16, 16);
            if ((t[0] - f[0]) * (t[1] - f[1]) * (t[2] - f[2]) >= -1e-6) {
                hasPositiveCube = true;
                break;
            }
        }

        for (JsonElement el : elements) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            double[] from = readVec3(obj.getAsJsonArray("from"), 0, 0, 0);
            double[] to = readVec3(obj.getAsJsonArray("to"), 16, 16, 16);

            // Skip Java inverted-normal outline/rim shells (negative signed volume) when normal cubes exist
            double signedVol = (to[0] - from[0]) * (to[1] - from[1]) * (to[2] - from[2]);
            if (hasPositiveCube && signedVol < -1e-6) continue;

            double x1 = Math.min(from[0], to[0]), y1 = Math.min(from[1], to[1]), z1 = Math.min(from[2], to[2]);
            double x2 = Math.max(from[0], to[0]), y2 = Math.max(from[1], to[1]), z2 = Math.max(from[2], to[2]);

            // Apply Java `rescale: true` compensation around rotation origin
            if (obj.has("rotation") && obj.get("rotation").isJsonObject()) {
                JsonObject rot = ModelRotation.classic(obj.getAsJsonObject("rotation"));
                if (rot.has("rescale") && rot.get("rescale").isJsonPrimitive() && rot.get("rescale").getAsBoolean()) {
                    double angle = rot.has("angle") ? rot.get("angle").getAsDouble() : 0.0;
                    double c = Math.abs(Math.cos(Math.toRadians(angle)));
                    double s = c > 0.1 ? (1.0 / c) : 1.0;
                    double[] orig = readVec3(rot.getAsJsonArray("origin"), 8, 8, 8);
                    String axis = rot.has("axis") ? rot.get("axis").getAsString().toLowerCase(Locale.ROOT) : "y";
                    switch (axis) {
                        case "x" -> {
                            y1 = orig[1] + (y1 - orig[1]) * s; y2 = orig[1] + (y2 - orig[1]) * s;
                            z1 = orig[2] + (z1 - orig[2]) * s; z2 = orig[2] + (z2 - orig[2]) * s;
                        }
                        case "y" -> {
                            x1 = orig[0] + (x1 - orig[0]) * s; x2 = orig[0] + (x2 - orig[0]) * s;
                            z1 = orig[2] + (z1 - orig[2]) * s; z2 = orig[2] + (z2 - orig[2]) * s;
                        }
                        case "z" -> {
                            x1 = orig[0] + (x1 - orig[0]) * s; x2 = orig[0] + (x2 - orig[0]) * s;
                            y1 = orig[1] + (y1 - orig[1]) * s; y2 = orig[1] + (y2 - orig[1]) * s;
                        }
                    }
                }
            }

            // Studio exact Java -> Bedrock coordinate conversion (j2b/geometry.rs):
            // origin = [-x2 + 8, y1, z1 - 8], size = [x2 - x1, y2 - y1, z2 - z1]
            double originX = -x2 + 8.0;
            double originY = y1;
            double originZ = z1 - 8.0;
            double sizeX = x2 - x1, sizeY = y2 - y1, sizeZ = z2 - z1;

            JsonObject cube = new JsonObject();
            cube.add("origin", vec3(round4(originX), round4(originY), round4(originZ)));
            cube.add("size", vec3(round4(sizeX), round4(sizeY), round4(sizeZ)));

            if (obj.has("rotation") && obj.get("rotation").isJsonObject()) {
                JsonObject rot = ModelRotation.classic(obj.getAsJsonObject("rotation"));
                double[] orig = readVec3(rot.getAsJsonArray("origin"), 8, 8, 8);
                String axis = rot.has("axis") ? rot.get("axis").getAsString().toLowerCase(Locale.ROOT) : "y";
                double angle = rot.has("angle") ? rot.get("angle").getAsDouble() : 0.0;
                if (Math.abs(angle) > 0.001) {
                    cube.add("pivot", vec3(round4(-(orig[0] - 8.0)), round4(orig[1]), round4(orig[2] - 8.0)));
                    double rx = 0, ry = 0, rz = 0;
                    switch (axis) {
                        case "x" -> rx = -angle;
                        case "y" -> ry = -angle;
                        case "z" -> rz = angle;
                    }
                    cube.add("rotation", vec3(round4(rx), round4(ry), round4(rz)));
                }
            }

            JsonObject uvMap = new JsonObject();
            if (obj.has("faces") && obj.get("faces").isJsonObject()) {
                for (Map.Entry<String, JsonElement> fe : obj.getAsJsonObject("faces").entrySet()) {
                    if (!fe.getValue().isJsonObject()) continue;
                    String dir = fe.getKey().toLowerCase(Locale.ROOT);
                    JsonObject face = fe.getValue().getAsJsonObject();
                    String texRef = resolveTex(textures, face.has("texture") ? face.get("texture").getAsString() : "");
                    String matKey = texRef == null ? "*" : texRefToMatKey.getOrDefault(texRef, "*");

                    double[] jUv = face.has("uv") && face.get("uv").isJsonArray()
                            ? readVec4(face.getAsJsonArray("uv"))
                            : defaultFaceUv(dir, from, to);

                    double uOrigin, vOrigin, uSize, vSize;
                    if ("up".equals(dir) || "down".equals(dir)) {
                        uOrigin = jUv[2];
                        vOrigin = jUv[3];
                        uSize = jUv[0] - jUv[2];
                        vSize = jUv[1] - jUv[3];
                    } else {
                        uOrigin = jUv[0];
                        vOrigin = jUv[1];
                        uSize = jUv[2] - jUv[0];
                        vSize = jUv[3] - jUv[1];
                    }

                    // Keep original Java face direction (matches KaizerStudio j2b/geometry.rs — NO east<->west swap!)
                    JsonObject faceUv = new JsonObject();
                    faceUv.add("uv", vec2(round4(uOrigin), round4(vOrigin)));
                    faceUv.add("uv_size", vec2(round4(uSize), round4(vSize)));
                    if (face.has("rotation") && face.get("rotation").isJsonPrimitive()) {
                        int uvRot = face.get("rotation").getAsInt();
                        if (uvRot != 0) faceUv.addProperty("uv_rotation", uvRot);
                    }
                    if (!"*".equals(matKey)) {
                        faceUv.addProperty("material_instance", matKey);
                    }
                    uvMap.add(dir, faceUv);
                }
            }
            if (!uvMap.isEmpty()) {
                cube.add("uv", uvMap);
                cubes.add(cube);
            }
        }
        mitigateZFighting(cubes);
        return cubes;
    }

    /** Builds a Bedrock custom block geometry (legacy single-atlas helper). */
    public static BuiltGeometry buildBlockGeometry(
            String geoIdentifier,
            JsonArray elements,
            Map<String, String> textures,
            TextureStitcher.StitchedAtlas atlas
    ) {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.21.0");
        JsonArray geoArr = new JsonArray();
        JsonObject geo = new JsonObject();

        JsonArray cubes = buildCubes(elements, textures, atlas, false);
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", geoIdentifier);
        desc.addProperty("texture_width", atlas.width());
        desc.addProperty("texture_height", atlas.height());
        desc.addProperty("visible_bounds_width", 2.0);
        desc.addProperty("visible_bounds_height", 2.0);
        desc.add("visible_bounds_offset", vec3(0.0, 0.5, 0.0));
        geo.add("description", desc);

        JsonArray bones = new JsonArray();
        JsonObject b = new JsonObject();
        b.addProperty("name", "block");
        b.add("pivot", vec3(0.0, 0.0, 0.0));
        b.add("cubes", cubes);
        bones.add(b);
        geo.add("bones", bones);

        geoArr.add(geo);
        root.add("minecraft:geometry", geoArr);
        return new BuiltGeometry(root, null, cubes.size());
    }

    private static JsonArray buildCubes(
            JsonArray elements,
            Map<String, String> textures,
            TextureStitcher.StitchedAtlas atlas,
            boolean itemMode
    ) {
        JsonArray cubes = new JsonArray();
        if (elements == null) return cubes;

        boolean hasPositiveCube = false;
        for (JsonElement el : elements) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            double[] f = readVec3(obj.getAsJsonArray("from"), 0, 0, 0);
            double[] t = readVec3(obj.getAsJsonArray("to"), 16, 16, 16);
            if ((t[0] - f[0]) * (t[1] - f[1]) * (t[2] - f[2]) >= -1e-6) {
                hasPositiveCube = true;
                break;
            }
        }

        for (JsonElement el : elements) {
            if (!el.isJsonObject()) continue;
            JsonObject obj = el.getAsJsonObject();
            double[] from = readVec3(obj.getAsJsonArray("from"), 0, 0, 0);
            double[] to = readVec3(obj.getAsJsonArray("to"), 16, 16, 16);

            // Skip Java Blockbench inverted-normal outline/dark shells when normal cubes exist (j2b/geometry.rs)
            double signedVol = (to[0] - from[0]) * (to[1] - from[1]) * (to[2] - from[2]);
            if (hasPositiveCube && signedVol < -1e-6) continue;

            double x1 = Math.min(from[0], to[0]), y1 = Math.min(from[1], to[1]), z1 = Math.min(from[2], to[2]);
            double x2 = Math.max(from[0], to[0]), y2 = Math.max(from[1], to[1]), z2 = Math.max(from[2], to[2]);

            // Apply Java `rescale: true` compensation around rotation origin
            if (obj.has("rotation") && obj.get("rotation").isJsonObject()) {
                JsonObject rot = ModelRotation.classic(obj.getAsJsonObject("rotation"));
                if (rot.has("rescale") && rot.get("rescale").isJsonPrimitive() && rot.get("rescale").getAsBoolean()) {
                    double angle = rot.has("angle") ? rot.get("angle").getAsDouble() : 0.0;
                    double c = Math.abs(Math.cos(Math.toRadians(angle)));
                    double s = c > 0.1 ? (1.0 / c) : 1.0;
                    double[] orig = readVec3(rot.getAsJsonArray("origin"), 8, 8, 8);
                    String axis = rot.has("axis") ? rot.get("axis").getAsString().toLowerCase(Locale.ROOT) : "y";
                    switch (axis) {
                        case "x" -> {
                            y1 = orig[1] + (y1 - orig[1]) * s; y2 = orig[1] + (y2 - orig[1]) * s;
                            z1 = orig[2] + (z1 - orig[2]) * s; z2 = orig[2] + (z2 - orig[2]) * s;
                        }
                        case "y" -> {
                            x1 = orig[0] + (x1 - orig[0]) * s; x2 = orig[0] + (x2 - orig[0]) * s;
                            z1 = orig[2] + (z1 - orig[2]) * s; z2 = orig[2] + (z2 - orig[2]) * s;
                        }
                        case "z" -> {
                            x1 = orig[0] + (x1 - orig[0]) * s; x2 = orig[0] + (x2 - orig[0]) * s;
                            y1 = orig[1] + (y1 - orig[1]) * s; y2 = orig[1] + (y2 - orig[1]) * s;
                        }
                    }
                }
            }

            // Studio exact Java -> Bedrock coordinate conversion (j2b/geometry.rs):
            // origin = [-x2 + 8, y1, z1 - 8], size = [x2 - x1, y2 - y1, z2 - z1]
            double originX = -x2 + 8.0;
            double originY = y1;
            double originZ = z1 - 8.0;
            double sizeX = x2 - x1, sizeY = y2 - y1, sizeZ = z2 - z1;

            JsonObject cube = new JsonObject();
            cube.add("origin", vec3(round4(originX), round4(originY), round4(originZ)));
            cube.add("size", vec3(round4(sizeX), round4(sizeY), round4(sizeZ)));

            if (obj.has("rotation") && obj.get("rotation").isJsonObject()) {
                JsonObject rot = ModelRotation.classic(obj.getAsJsonObject("rotation"));
                double[] orig = readVec3(rot.getAsJsonArray("origin"), 8, 8, 8);
                String axis = rot.has("axis") ? rot.get("axis").getAsString().toLowerCase(Locale.ROOT) : "y";
                double angle = rot.has("angle") ? rot.get("angle").getAsDouble() : 0.0;
                if (Math.abs(angle) > 0.001) {
                    cube.add("pivot", vec3(round4(-(orig[0] - 8.0)), round4(orig[1]), round4(orig[2] - 8.0)));
                    double rx = 0, ry = 0, rz = 0;
                    switch (axis) {
                        case "x" -> rx = -angle;
                        case "y" -> ry = -angle;
                        case "z" -> rz = angle;
                    }
                    cube.add("rotation", vec3(round4(rx), round4(ry), round4(rz)));
                }
            }

            JsonObject uvMap = new JsonObject();
            if (obj.has("faces") && obj.get("faces").isJsonObject()) {
                for (Map.Entry<String, JsonElement> fe : obj.getAsJsonObject("faces").entrySet()) {
                    if (!fe.getValue().isJsonObject()) continue;
                    String dir = fe.getKey().toLowerCase(Locale.ROOT);
                    JsonObject face = fe.getValue().getAsJsonObject();
                    String texRef = resolveTex(textures, face.has("texture") ? face.get("texture").getAsString() : "");
                    TextureStitcher.SpriteRect sprite = texRef == null ? null : atlas.sprites().get(texRef);
                    if (sprite == null && !atlas.sprites().isEmpty()) {
                        sprite = atlas.sprites().values().iterator().next();
                    }
                    if (sprite == null) continue;

                    double[] jUv = face.has("uv") && face.get("uv").isJsonArray()
                            ? readVec4(face.getAsJsonArray("uv"))
                            : defaultFaceUv(dir, from, to);

                    double uOrigin, vOrigin, uSize, vSize;
                    if ("up".equals(dir) || "down".equals(dir)) {
                        // Y-axis faces flip UV in Bedrock per Rainbow GeometryMapper
                        uOrigin = jUv[2];
                        vOrigin = jUv[3];
                        uSize = jUv[0] - jUv[2];
                        vSize = jUv[1] - jUv[3];
                    } else {
                        uOrigin = jUv[0];
                        vOrigin = jUv[1];
                        uSize = jUv[2] - jUv[0];
                        vSize = jUv[3] - jUv[1];
                    }

                    double wMul = sprite.width() / 16.0;
                    double hMul = sprite.height() / 16.0;
                    double bu = sprite.x() + uOrigin * wMul;
                    double bv = sprite.y() + vOrigin * hMul;
                    double bsu = uSize * wMul;
                    double bsv = vSize * hMul;

                    // Keep original Java face direction (matches KaizerStudio j2b/geometry.rs — NO east<->west swap!)
                    JsonObject faceUv = new JsonObject();
                    faceUv.add("uv", vec2(round4(bu), round4(bv)));
                    faceUv.add("uv_size", vec2(round4(bsu), round4(bsv)));
                    if (face.has("rotation") && face.get("rotation").isJsonPrimitive()) {
                        int uvRot = face.get("rotation").getAsInt();
                        if (uvRot != 0) faceUv.addProperty("uv_rotation", uvRot);
                    }
                    uvMap.add(dir, faceUv);
                }
            }
            if (!uvMap.isEmpty()) {
                cube.add("uv", uvMap);
                cubes.add(cube);
            }
        }
        mitigateZFighting(cubes);
        return cubes;
    }

    private static double[] computeBounds(JsonArray elements) {
        double maxSpanXZ = 16.0, maxSpanY = 16.0;
        if (elements == null) return new double[]{maxSpanXZ, maxSpanY};
        for (JsonElement el : elements) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            double[] f = readVec3(o.getAsJsonArray("from"), 0, 0, 0);
            double[] t = readVec3(o.getAsJsonArray("to"), 16, 16, 16);
            maxSpanXZ = Math.max(maxSpanXZ, Math.max(Math.abs(f[0] - 8), Math.abs(t[0] - 8)) * 2);
            maxSpanXZ = Math.max(maxSpanXZ, Math.max(Math.abs(f[2] - 8), Math.abs(t[2] - 8)) * 2);
            maxSpanY = Math.max(maxSpanY, Math.max(Math.abs(f[1]), Math.abs(t[1])));
        }
        return new double[]{maxSpanXZ, maxSpanY};
    }

    public static String resolveTex(Map<String, String> textures, String ref) {
        String cur = ref;
        for (int i = 0; i < 12 && cur != null && cur.startsWith("#"); i++) {
            cur = textures.get(cur.substring(1));
        }
        return (cur == null || cur.startsWith("#")) ? null : cur;
    }

    private static double[] defaultFaceUv(String dir, double[] f, double[] t) {
        return switch (dir) {
            case "north" -> new double[]{16 - t[0], 16 - t[1], 16 - f[0], 16 - f[1]};
            case "south" -> new double[]{f[0], 16 - t[1], t[0], 16 - f[1]};
            case "west"  -> new double[]{f[2], 16 - t[1], t[2], 16 - f[1]};
            case "east"  -> new double[]{16 - t[2], 16 - t[1], 16 - f[2], 16 - f[1]};
            case "up"    -> new double[]{f[0], f[2], t[0], t[2]};
            case "down"  -> new double[]{f[0], 16 - t[2], t[0], 16 - f[2]};
            default -> new double[]{0, 0, 16, 16};
        };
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

    private static final double PLANE_EPS = 0.02;
    private static final double COPLANAR_TOL = 0.015;
    private static final double OVERLAP_MIN = 0.01;
    private static final double ZFIGHT_BIAS = 0.02;
    private static final String[] NEG_FACES = {"east", "down", "north"};
    private static final String[] POS_FACES = {"west", "up", "south"};

    /**
     * Prevents Bedrock Z-fighting on converted cubes:
     * 1) Expands zero-thickness double-sided planes (`size[a] == 0` with both opposite faces) by 0.02 px
     *    and strips the 4 degenerate zero-width edge faces.
     * 2) Separates coplanar overlapping outward faces across up to 3 passes so smaller detail cubes nudge
     *    outward by 0.02 px without altering side-by-side touching cubes.
     */
    public static void mitigateZFighting(JsonArray cubes) {
        if (cubes == null || cubes.isEmpty()) return;

        // Pass 0: zero-thickness double-sided planes
        for (JsonElement el : cubes) {
            if (!el.isJsonObject()) continue;
            JsonObject cube = el.getAsJsonObject();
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
            if (flatCount != 1) continue;
            if (!cube.has("uv") || !cube.get("uv").isJsonObject()) continue;
            JsonObject uv = cube.getAsJsonObject("uv");
            String neg = NEG_FACES[flatAxis];
            String pos = POS_FACES[flatAxis];
            if (!uv.has(neg) || !uv.has(pos)) continue;

            orig[flatAxis] -= PLANE_EPS * 0.5;
            size[flatAxis] = PLANE_EPS;
            cube.add("origin", vec3(round4(orig[0]), round4(orig[1]), round4(orig[2])));
            cube.add("size", vec3(round4(size[0]), round4(size[1]), round4(size[2])));
            for (String k : List.copyOf(uv.keySet())) {
                if (!k.equals(neg) && !k.equals(pos)) {
                    uv.remove(k);
                }
            }
        }

        // Pass 1..3: coplanar overlapping faces
        int n = cubes.size();
        if (n < 2) return;
        List<JsonObject> objs = new ArrayList<>(n);
        List<String> rotKeys = new ArrayList<>(n);
        for (JsonElement el : cubes) {
            if (!el.isJsonObject()) continue;
            JsonObject c = el.getAsJsonObject();
            objs.add(c);
            rotKeys.add(quantizedRotKey(c));
        }
        int count = objs.size();
        if (count < 2) return;

        double[][] mins = new double[count][3];
        double[][] maxs = new double[count][3];
        double[] vols = new double[count];
        for (int pass = 0; pass < 3; pass++) {
            for (int i = 0; i < count; i++) {
                JsonObject c = objs.get(i);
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
                JsonObject ci = objs.get(i);
                String ri = rotKeys.get(i);
                for (int j = i + 1; j < count; j++) {
                    if (!ri.equals(rotKeys.get(j))) continue;
                    JsonObject cj = objs.get(j);
                    for (int a = 0; a < 3; a++) {
                        int o1 = (a + 1) % 3;
                        int o2 = (a + 2) % 3;
                        double ov1 = Math.min(maxs[i][o1], maxs[j][o1]) - Math.max(mins[i][o1], mins[j][o1]);
                        double ov2 = Math.min(maxs[i][o2], maxs[j][o2]) - Math.max(mins[i][o2], mins[j][o2]);
                        if (ov1 <= OVERLAP_MIN || ov2 <= OVERLAP_MIN) continue;

                        if (hasCubeFace(ci, NEG_FACES[a]) && hasCubeFace(cj, NEG_FACES[a])
                                && Math.abs(mins[i][a] - mins[j][a]) < COPLANAR_TOL) {
                            int w = vols[i] < vols[j] - 1e-3 ? i : j;
                            nudge[w][a * 2] = true;
                            any = true;
                        }
                        if (hasCubeFace(ci, POS_FACES[a]) && hasCubeFace(cj, POS_FACES[a])
                                && Math.abs(maxs[i][a] - maxs[j][a]) < COPLANAR_TOL) {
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
                    if (nudge[i][s]) {
                        mod = true;
                        break;
                    }
                }
                if (!mod) continue;
                JsonObject c = objs.get(i);
                double[] orig = readVec3(c.getAsJsonArray("origin"), 0, 0, 0);
                double[] size = readVec3(c.getAsJsonArray("size"), 0, 0, 0);
                for (int a = 0; a < 3; a++) {
                    if (nudge[i][a * 2]) {
                        orig[a] -= ZFIGHT_BIAS;
                        size[a] += ZFIGHT_BIAS;
                    }
                    if (nudge[i][a * 2 + 1]) {
                        size[a] += ZFIGHT_BIAS;
                    }
                }
                c.add("origin", vec3(round4(orig[0]), round4(orig[1]), round4(orig[2])));
                c.add("size", vec3(round4(size[0]), round4(size[1]), round4(size[2])));
            }
        }
    }

    private static boolean hasCubeFace(JsonObject cube, String faceName) {
        if (!cube.has("uv")) return false;
        if (cube.get("uv").isJsonObject()) {
            return cube.getAsJsonObject("uv").has(faceName);
        }
        return cube.get("uv").isJsonArray();
    }

    private static String quantizedRotKey(JsonObject cube) {
        if (!cube.has("rotation") || !cube.get("rotation").isJsonArray()) return "0";
        double[] r = readVec3(cube.getAsJsonArray("rotation"), 0, 0, 0);
        if (Math.abs(r[0]) <= 1e-4 && Math.abs(r[1]) <= 1e-4 && Math.abs(r[2]) <= 1e-4) return "0";
        double[] p = cube.has("pivot") && cube.get("pivot").isJsonArray()
                ? readVec3(cube.getAsJsonArray("pivot"), 0, 0, 0) : new double[]{0, 0, 0};
        return String.format(Locale.ROOT, "%.2f,%.2f,%.2f@%.2f,%.2f,%.2f", r[0], r[1], r[2], p[0], p[1], p[2]);
    }
}
