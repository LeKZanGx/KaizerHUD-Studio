package kz.kaizerconverter.j2b;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.Map;

/**
 * Built-in Zero-PC Vanilla Minecraft Block Geometry Synthesizer.
 * <p>
 * When a server pack (CraftEngine / ItemsAdder / Nexo / Oraxen) defines a custom block whose
 * {@code parent} is a vanilla Minecraft block model (such as {@code block/anvil}, {@code block/stairs},
 * {@code block/slab}, {@code block/template_orientable_trapdoor_bottom}, {@code block/door_bottom_left},
 * {@code block/fence_post}, {@code block/cactus}, {@code block/template_glazed_terracotta}, etc.)
 * without bundling the vanilla client JAR, this class supplies the exact vanilla cuboid {@code elements}
 * so BOTH placed 3D Bedrock custom blocks AND 3D isometric inventory icons render accurately!
 */
public final class VanillaBlockTemplates {

    private VanillaBlockTemplates() {}

    /**
     * Synthesizes cuboid {@code elements} for a vanilla Minecraft parent model name
     * (normalized without {@code minecraft:} prefix, e.g. {@code block/anvil}, {@code block/stairs}),
     * or returns {@code null} if not a known vanilla geometry template.
     *
     * @param forInventoryIcon true when synthesizing for 3D isometric inventory icon rendering (includes full cubes!)
     */
    public static JsonArray synthesize(String cleanParent, Map<String, String> textures, boolean forInventoryIcon) {
        if (cleanParent == null || textures == null || textures.isEmpty()) return null;

        // 1. Anvil (`block/anvil`, `block/template_anvil`) — exact 4-box Minecraft anvil
        if ("block/anvil".equals(cleanParent) || "block/template_anvil".equals(cleanParent)) {
            String body = pick(textures, "body", "all", "side");
            String top = pick(textures, "top", "body", "all");
            JsonArray arr = new JsonArray();
            arr.add(box(2, 0, 2, 14, 4, 14, body, body, body, body, body, body));
            arr.add(box(4, 4, 3, 12, 5, 13, body, body, body, body, body, body));
            arr.add(box(6, 5, 4, 10, 10, 12, body, body, body, body, body, body));
            arr.add(box(3, 10, 0, 13, 16, 16, top, body, body, body, body, body));
            return arr;
        }

        // 2. Trapdoors (`template_orientable_trapdoor_*`, `template_trapdoor_*`) — thin 3px panel
        if (cleanParent.contains("trapdoor_bottom")) {
            String t = pick(textures, "texture", "all", "side");
            return one(box(0, 0, 0, 16, 3, 16, t, t, t, t, t, t));
        }
        if (cleanParent.contains("trapdoor_top")) {
            String t = pick(textures, "texture", "all", "side");
            return one(box(0, 13, 0, 16, 16, 16, t, t, t, t, t, t));
        }
        if (cleanParent.contains("trapdoor_open")) {
            String t = pick(textures, "texture", "all", "side");
            return one(box(0, 0, 13, 16, 16, 16, t, t, t, t, t, t));
        }

        // 3. Doors (`block/door_bottom_left`, `door_top_right`, etc.) — thin 3px door leaf
        if (cleanParent.startsWith("block/door_bottom")) {
            String t = pick(textures, "bottom", "texture", "all");
            return one(box(0, 0, 0, 3, 16, 16, t, t, t, t, t, t));
        }
        if (cleanParent.startsWith("block/door_top")) {
            String t = pick(textures, "top", "texture", "all");
            return one(box(0, 0, 0, 3, 16, 16, t, t, t, t, t, t));
        }

        // 4. Slabs (`block/slab`, `block/slab_top`)
        if ("block/slab".equals(cleanParent)) {
            String top = pick(textures, "top", "all", "side");
            String bot = pick(textures, "bottom", "top", "all");
            String side = pick(textures, "side", "all", "top");
            return one(box(0, 0, 0, 16, 8, 16, top, bot, side, side, side, side));
        }
        if ("block/slab_top".equals(cleanParent)) {
            String top = pick(textures, "top", "all", "side");
            String bot = pick(textures, "bottom", "top", "all");
            String side = pick(textures, "side", "all", "top");
            return one(box(0, 8, 0, 16, 16, 16, top, bot, side, side, side, side));
        }

        // 5. Stairs (`block/stairs`, `block/inner_stairs`, `block/outer_stairs`)
        if ("block/stairs".equals(cleanParent)) {
            String top = pick(textures, "top", "all", "side");
            String bot = pick(textures, "bottom", "top", "all");
            String side = pick(textures, "side", "all", "top");
            JsonArray arr = new JsonArray();
            arr.add(box(0, 0, 0, 16, 8, 16, top, bot, side, side, side, side));
            arr.add(box(8, 8, 0, 16, 16, 16, top, bot, side, side, side, side));
            return arr;
        }
        if ("block/inner_stairs".equals(cleanParent)) {
            String top = pick(textures, "top", "all", "side");
            String bot = pick(textures, "bottom", "top", "all");
            String side = pick(textures, "side", "all", "top");
            JsonArray arr = new JsonArray();
            arr.add(box(0, 0, 0, 16, 8, 16, top, bot, side, side, side, side));
            arr.add(box(8, 8, 0, 16, 16, 16, top, bot, side, side, side, side));
            arr.add(box(0, 8, 8, 8, 16, 16, top, bot, side, side, side, side));
            return arr;
        }
        if ("block/outer_stairs".equals(cleanParent)) {
            String top = pick(textures, "top", "all", "side");
            String bot = pick(textures, "bottom", "top", "all");
            String side = pick(textures, "side", "all", "top");
            JsonArray arr = new JsonArray();
            arr.add(box(0, 0, 0, 16, 8, 16, top, bot, side, side, side, side));
            arr.add(box(8, 8, 8, 16, 16, 16, top, bot, side, side, side, side));
            return arr;
        }

        // 6. Fences & Fence Gates
        if ("block/fence_post".equals(cleanParent)) {
            String t = pick(textures, "texture", "all", "side");
            return one(box(6, 0, 6, 10, 16, 10, t, t, t, t, t, t));
        }
        if ("block/fence_side".equals(cleanParent)) {
            String t = pick(textures, "texture", "all", "side");
            JsonArray arr = new JsonArray();
            arr.add(box(7, 12, 0, 9, 15, 9, t, t, t, t, t, t));
            arr.add(box(7, 6, 0, 9, 9, 9, t, t, t, t, t, t));
            return arr;
        }
        if ("block/fence_inventory".equals(cleanParent)) {
            String t = pick(textures, "texture", "all", "side");
            JsonArray arr = new JsonArray();
            arr.add(box(6, 0, 0, 10, 16, 4, t, t, t, t, t, t));
            arr.add(box(6, 0, 12, 10, 16, 16, t, t, t, t, t, t));
            arr.add(box(7, 12, 0, 9, 15, 16, t, t, t, t, t, t));
            arr.add(box(7, 6, 0, 9, 9, 16, t, t, t, t, t, t));
            return arr;
        }
        if (cleanParent.startsWith("block/template_fence_gate")) {
            String t = pick(textures, "texture", "all", "side");
            boolean open = cleanParent.contains("open");
            int yOff = cleanParent.contains("wall") ? -3 : 0;
            JsonArray arr = new JsonArray();
            arr.add(box(0, 5 + yOff, 7, 2, 16 + yOff, 9, t, t, t, t, t, t));
            arr.add(box(14, 5 + yOff, 7, 16, 16 + yOff, 9, t, t, t, t, t, t));
            if (open) {
                arr.add(box(0, 6 + yOff, 9, 2, 15 + yOff, 15, t, t, t, t, t, t));
                arr.add(box(14, 6 + yOff, 9, 16, 15 + yOff, 15, t, t, t, t, t, t));
            } else {
                arr.add(box(2, 6 + yOff, 7, 14, 15 + yOff, 9, t, t, t, t, t, t));
            }
            return arr;
        }

        // 7. Walls
        if ("block/template_wall_post".equals(cleanParent)) {
            String t = pick(textures, "wall", "texture", "all");
            return one(box(4, 0, 4, 12, 16, 12, t, t, t, t, t, t));
        }
        if ("block/template_wall_side".equals(cleanParent)) {
            String t = pick(textures, "wall", "texture", "all");
            return one(box(5, 0, 0, 11, 14, 8, t, t, t, t, t, t));
        }
        if ("block/template_wall_side_tall".equals(cleanParent)) {
            String t = pick(textures, "wall", "texture", "all");
            return one(box(5, 0, 0, 11, 16, 8, t, t, t, t, t, t));
        }
        if ("block/wall_inventory".equals(cleanParent)) {
            String t = pick(textures, "wall", "texture", "all");
            JsonArray arr = new JsonArray();
            arr.add(box(4, 0, 4, 12, 16, 12, t, t, t, t, t, t));
            arr.add(box(5, 0, 0, 11, 13, 16, t, t, t, t, t, t));
            return arr;
        }

        // 8. Buttons & Pressure Plates & Carpets
        if ("block/button".equals(cleanParent) || "block/button_inventory".equals(cleanParent)) {
            String t = pick(textures, "texture", "all", "side");
            return one(box(5, 0, 6, 11, 2, 10, t, t, t, t, t, t));
        }
        if ("block/button_pressed".equals(cleanParent)) {
            String t = pick(textures, "texture", "all", "side");
            return one(box(5, 0, 6, 11, 1, 10, t, t, t, t, t, t));
        }
        if ("block/pressure_plate_up".equals(cleanParent)) {
            String t = pick(textures, "texture", "all", "side");
            return one(box(1, 0, 1, 15, 1, 15, t, t, t, t, t, t));
        }
        if ("block/pressure_plate_down".equals(cleanParent)) {
            String t = pick(textures, "texture", "all", "side");
            return one(box(1, 0, 1, 15, 0.5, 15, t, t, t, t, t, t));
        }
        if ("block/carpet".equals(cleanParent)) {
            String t = pick(textures, "wool", "texture", "all");
            return one(box(0, 0, 0, 16, 1, 16, t, t, t, t, t, t));
        }

        // 9. Cactus (used by CraftEngine copper_coil!)
        if ("block/cactus".equals(cleanParent)) {
            String top = pick(textures, "top", "all", "side");
            String bot = pick(textures, "bottom", "top", "all");
            String side = pick(textures, "side", "all", "top");
            return one(box(1, 0, 1, 15, 16, 15, top, bot, side, side, side, side));
        }

        // 10. Torches & Lanterns
        if ("block/template_torch".equals(cleanParent)) {
            String t = pick(textures, "torch", "texture", "all");
            return one(box(7, 0, 7, 9, 10, 9, t, t, t, t, t, t));
        }
        if ("block/template_lantern".equals(cleanParent) || "block/template_hanging_lantern".equals(cleanParent)) {
            String t = pick(textures, "lantern", "texture", "all");
            int y = cleanParent.contains("hanging") ? 1 : 0;
            JsonArray arr = new JsonArray();
            arr.add(box(5, y, 5, 11, 7 + y, 11, t, t, t, t, t, t));
            arr.add(box(6, 7 + y, 6, 10, 9 + y, 10, t, t, t, t, t, t));
            return arr;
        }

        // 11. Full-cube vanilla parents (used for 3D isometric inventory icons!)
        if (forInventoryIcon) {
            if ("block/cube_all".equals(cleanParent) || "block/cube_mirrored_all".equals(cleanParent)) {
                String a = pick(textures, "all", "side", "top");
                return one(box(0, 0, 0, 16, 16, 16, a, a, a, a, a, a));
            }
            if ("block/template_glazed_terracotta".equals(cleanParent)) {
                String p = pick(textures, "pattern", "all", "side");
                return one(box(0, 0, 0, 16, 16, 16, p, p, p, p, p, p));
            }
            if ("block/cube".equals(cleanParent)) {
                String up = pick(textures, "up", "top", "all");
                String down = pick(textures, "down", "bottom", "up");
                String north = pick(textures, "north", "front", "side");
                String south = pick(textures, "south", "back", "north");
                String east = pick(textures, "east", "side", "north");
                String west = pick(textures, "west", "side", "east");
                return one(box(0, 0, 0, 16, 16, 16, up, down, north, south, east, west));
            }
            if ("block/cube_column".equals(cleanParent) || "block/cube_column_horizontal".equals(cleanParent)) {
                String side = pick(textures, "side", "end", "all");
                String end = pick(textures, "end", "side", "all");
                return one(box(0, 0, 0, 16, 16, 16, end, end, side, side, side, side));
            }
            if ("block/orientable".equals(cleanParent) || "block/orientable_with_bottom".equals(cleanParent)
                    || "block/orientable_vertical".equals(cleanParent) || "block/cube_bottom_top".equals(cleanParent)) {
                String side = pick(textures, "side", "front", "top");
                String top = pick(textures, "top", "side", "front");
                String bot = pick(textures, "bottom", "top", "side");
                String front = pick(textures, "front", "side", "top");
                return one(box(0, 0, 0, 16, 16, 16, top, bot, front, side, side, side));
            }
        }
        return null;
    }

    private static String pick(Map<String, String> textures, String... keys) {
        for (String k : keys) {
            if (textures.containsKey(k)) return k;
        }
        for (String k : textures.keySet()) {
            if (!"particle".equals(k)) return k;
        }
        return textures.keySet().iterator().next();
    }

    private static JsonArray one(JsonObject box) {
        JsonArray a = new JsonArray();
        a.add(box);
        return a;
    }

    private static JsonObject box(
            double x1, double y1, double z1, double x2, double y2, double z2,
            String up, String down, String north, String south, String east, String west
    ) {
        JsonObject el = new JsonObject();
        JsonArray from = new JsonArray(); from.add(x1); from.add(y1); from.add(z1);
        JsonArray to = new JsonArray(); to.add(x2); to.add(y2); to.add(z2);
        el.add("from", from);
        el.add("to", to);
        JsonObject faces = new JsonObject();
        addFace(faces, "up", "#" + up);
        addFace(faces, "down", "#" + down);
        addFace(faces, "north", "#" + north);
        addFace(faces, "south", "#" + south);
        addFace(faces, "east", "#" + east);
        addFace(faces, "west", "#" + west);
        el.add("faces", faces);
        return el;
    }

    private static void addFace(JsonObject faces, String dir, String tex) {
        JsonObject f = new JsonObject();
        f.addProperty("texture", tex);
        faces.add(dir, f);
    }
}
