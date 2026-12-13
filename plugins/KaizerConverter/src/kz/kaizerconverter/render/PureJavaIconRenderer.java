package kz.kaizerconverter.render;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import kz.kaizerconverter.j2b.VanillaBlockTemplates;
import kz.kaizerconverter.pack.PackAssetSource;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Pure Java headless 2D & 3D Minecraft item/block icon renderer ({@code BufferedImage + Graphics2D}).
 * <p>
 * Requires zero GPU, zero OpenGL, and zero Minecraft client — runs safely on Linux VPS/shared hosts
 * with {@code -Djava.awt.headless=true}. Supports:
 * <ul>
 *   <li>2D layered items ({@code layer0..layerN}), animated strip cropping, and tint colors</li>
 *   <li>3D cuboid JSON models ({@code elements[]} + per-element rotation + {@code display.gui} transform + face UVs)</li>
 *   <li>1.21.4+ client item definitions ({@code model}, {@code composite}, {@code select}, {@code condition}, {@code range_dispatch}, {@code special})</li>
 *   <li>Special 3D heads including Ender Dragon, Skeleton, Zombie, Creeper, Piglin, and Player</li>
 * </ul>
 */
public final class PureJavaIconRenderer {

    public record RenderResult(BufferedImage image, boolean is3D, String modelRef) {
        public byte[] toPngBytes() throws IOException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(image, "PNG", bos);
            return bos.toByteArray();
        }
    }

    private record GuiTransform(double[] rot, double[] trans, double[] scale) {
        static final GuiTransform BLOCK_DEFAULT = new GuiTransform(
                new double[]{30, 225, 0}, new double[]{0, 0, 0}, new double[]{0.625, 0.625, 0.625});
        static final GuiTransform IDENTITY = new GuiTransform(
                new double[]{30, 225, 0}, new double[]{0, 0, 0}, new double[]{0.625, 0.625, 0.625});
    }

    private record ResolvedModel(
            String ref,
            Map<String, String> textures,
            JsonArray elements,
            GuiTransform gui,
            boolean generated
    ) {}

    private record Quad(double[][] sp, BufferedImage sub, double light, double depth) {}

    private static final int DEFAULT_LEATHER_TINT = 0xA06540;
    private static final double[] LIGHT_DIR = {-0.35, 0.55, 0.76};

    private final PackAssetSource assets;
    private final int outSize;

    public PureJavaIconRenderer(PackAssetSource assets, int outSize) {
        this.assets = assets;
        this.outSize = Math.max(16, Math.min(128, outSize));
    }

    /** Renders a 1.21.4+ client item ID ("ns:key") from {@code assets/<ns>/items/<key>.json}. */
    public Optional<RenderResult> renderClientItem(String itemId) {
        Optional<JsonObject> opt = assets.readClientItem(itemId);
        if (opt.isEmpty()) return Optional.empty();
        JsonObject root = opt.get();
        if (!root.has("model") || !root.get("model").isJsonObject()) return Optional.empty();
        return renderItemModelDef(root.getAsJsonObject("model"), itemId);
    }

    /** Renders an arbitrary 1.21.4+ item model definition JSON object. */
    public Optional<RenderResult> renderItemModelDef(JsonObject def, String contextId) {
        if (def == null) return Optional.empty();
        String type = stripMc(getStr(def, "type", "model"));
        switch (type) {
            case "model" -> {
                String modelRef = getStr(def, "model", "");
                if (modelRef.isEmpty()) return Optional.empty();
                int[] tints = parseTints(def.getAsJsonArray("tints"));
                return renderModelRef(modelRef, tints);
            }
            case "composite" -> {
                JsonArray models = def.getAsJsonArray("models");
                if (models == null || models.isEmpty()) return Optional.empty();
                BufferedImage combined = null;
                boolean any3d = false;
                String firstRef = contextId;
                for (JsonElement el : models) {
                    if (!el.isJsonObject()) continue;
                    Optional<RenderResult> part = renderItemModelDef(el.getAsJsonObject(), contextId);
                    if (part.isEmpty()) continue;
                    if (combined == null) {
                        combined = new BufferedImage(outSize, outSize, BufferedImage.TYPE_INT_ARGB);
                        firstRef = part.get().modelRef();
                    }
                    any3d |= part.get().is3D();
                    Graphics2D g = combined.createGraphics();
                    g.drawImage(part.get().image(), 0, 0, null);
                    g.dispose();
                }
                return combined == null ? Optional.empty() : Optional.of(new RenderResult(combined, any3d, firstRef));
            }
            case "select" -> {
                String prop = stripMc(getStr(def, "property", ""));
                JsonArray cases = def.getAsJsonArray("cases");
                if ("display_context".equals(prop) && cases != null) {
                    for (JsonElement ce : cases) {
                        if (!ce.isJsonObject()) continue;
                        JsonObject co = ce.getAsJsonObject();
                        if (matchesWhen(co.get("when"), "gui") && co.has("model") && co.get("model").isJsonObject()) {
                            return renderItemModelDef(co.getAsJsonObject("model"), contextId);
                        }
                    }
                }
                if (def.has("fallback") && def.get("fallback").isJsonObject()) {
                    return renderItemModelDef(def.getAsJsonObject("fallback"), contextId);
                }
                if (cases != null && !cases.isEmpty() && cases.get(0).isJsonObject()) {
                    JsonObject first = cases.get(0).getAsJsonObject();
                    if (first.has("model") && first.get("model").isJsonObject()) {
                        return renderItemModelDef(first.getAsJsonObject("model"), contextId);
                    }
                }
                return Optional.empty();
            }
            case "condition" -> {
                if (def.has("on_false") && def.get("on_false").isJsonObject()) {
                    return renderItemModelDef(def.getAsJsonObject("on_false"), contextId);
                }
                if (def.has("on_true") && def.get("on_true").isJsonObject()) {
                    return renderItemModelDef(def.getAsJsonObject("on_true"), contextId);
                }
                return Optional.empty();
            }
            case "range_dispatch" -> {
                if (def.has("fallback") && def.get("fallback").isJsonObject()) {
                    return renderItemModelDef(def.getAsJsonObject("fallback"), contextId);
                }
                JsonArray entries = def.getAsJsonArray("entries");
                if (entries != null && !entries.isEmpty() && entries.get(0).isJsonObject()) {
                    JsonObject first = entries.get(0).getAsJsonObject();
                    if (first.has("model") && first.get("model").isJsonObject()) {
                        return renderItemModelDef(first.getAsJsonObject("model"), contextId);
                    }
                }
                return Optional.empty();
            }
            case "special" -> {
                JsonObject spec = def.has("model") && def.get("model").isJsonObject()
                        ? def.getAsJsonObject("model") : null;
                String baseRef = getStr(def, "base", "");
                ResolvedModel base = baseRef.isEmpty() ? null : resolveModel(baseRef);
                if (spec != null) {
                    Optional<RenderResult> sp = renderSpecial(spec, base, contextId);
                    if (sp.isPresent()) return sp;
                }
                return baseRef.isEmpty() ? Optional.empty() : renderModelRef(baseRef, null);
            }
            default -> {
                return Optional.empty();
            }
        }
    }

    /** Renders a Minecraft model reference ("ns:item/foo" or "ns:block/bar") to a crisp PNG icon. */
    public Optional<RenderResult> renderModelRef(String modelRef, int[] tints) {
        ResolvedModel m = resolveModel(modelRef);
        if (m == null) return Optional.empty();
        if (!m.generated() && m.elements() != null && !m.elements().isEmpty()) {
            BufferedImage img = draw3D(m, tints);
            if (img != null) return Optional.of(new RenderResult(img, true, modelRef));
        }
        BufferedImage flat = draw2D(m, tints);
        if (flat != null) return Optional.of(new RenderResult(flat, false, modelRef));
        return Optional.empty();
    }

    /* ───────────────────── model inheritance resolution ───────────────────── */

    private ResolvedModel resolveModel(String ref) {
        Map<String, String> textures = new HashMap<>();
        JsonArray elements = null;
        GuiTransform gui = null;
        boolean generated = false;
        boolean sawBlockParent = false;

        String cur = ref;
        for (int depth = 0; depth < 24 && cur != null && !cur.isEmpty(); depth++) {
            String clean = stripMc(cur);
            if (clean.equals("builtin/generated") || clean.equals("item/generated")
                    || clean.equals("item/handheld") || clean.equals("item/handheld_rod")
                    || clean.equals("item/handheld_mace")) {
                generated = true;
                break;
            }
            if (clean.equals("block/block") || clean.startsWith("block/cube")) {
                sawBlockParent = true;
            }
            Optional<JsonObject> opt = assets.readModel(cur);
            if (opt.isEmpty()) {
                // Synthesize standard vanilla block parents (anvil, stairs, slab, trapdoor, door, fence, cactus, terracotta, cube_*, etc.)
                if (elements == null && !textures.isEmpty()) {
                    JsonArray synth = VanillaBlockTemplates.synthesize(clean, textures, true);
                    if (synth != null) {
                        elements = synth;
                        sawBlockParent = true;
                    }
                }
                break;
            }
            JsonObject obj = opt.get();
            if (obj.has("textures") && obj.get("textures").isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : obj.getAsJsonObject("textures").entrySet()) {
                    if (e.getValue().isJsonPrimitive()) {
                        textures.putIfAbsent(e.getKey(), e.getValue().getAsString());
                    }
                }
            }
            if (elements == null && obj.has("elements") && obj.get("elements").isJsonArray()) {
                elements = obj.getAsJsonArray("elements");
            }
            if (gui == null && obj.has("display") && obj.get("display").isJsonObject()) {
                JsonObject disp = obj.getAsJsonObject("display");
                if (disp.has("gui") && disp.get("gui").isJsonObject()) {
                    gui = parseGui(disp.getAsJsonObject("gui"));
                }
            }
            cur = getStr(obj, "parent", "");
        }

        if (textures.isEmpty() && elements == null) return null;
        if (gui == null) gui = sawBlockParent ? GuiTransform.BLOCK_DEFAULT : GuiTransform.IDENTITY;
        return new ResolvedModel(ref, textures, elements, gui, generated);
    }

    /** Synthesizes the exact 4 vanilla {@code minecraft:block/template_anvil} cuboid elements. */
    public static JsonArray synthAnvilElements(String bodyKey, String topKey) {
        JsonArray arr = new JsonArray();
        arr.add(anvilBox(2, 0, 2, 14, 4, 14, bodyKey, bodyKey));
        arr.add(anvilBox(4, 4, 3, 12, 5, 13, bodyKey, bodyKey));
        arr.add(anvilBox(6, 5, 4, 10, 10, 12, bodyKey, bodyKey));
        arr.add(anvilBox(3, 10, 0, 13, 16, 16, bodyKey, topKey));
        return arr;
    }

    private static JsonObject anvilBox(int x1, int y1, int z1, int x2, int y2, int z2, String sideKey, String upKey) {
        JsonObject el = new JsonObject();
        JsonArray from = new JsonArray(); from.add(x1); from.add(y1); from.add(z1);
        JsonArray to = new JsonArray(); to.add(x2); to.add(y2); to.add(z2);
        el.add("from", from);
        el.add("to", to);
        JsonObject faces = new JsonObject();
        addFace(faces, "up", "#" + upKey);
        addFace(faces, "down", "#" + sideKey);
        addFace(faces, "north", "#" + sideKey);
        addFace(faces, "south", "#" + sideKey);
        addFace(faces, "east", "#" + sideKey);
        addFace(faces, "west", "#" + sideKey);
        el.add("faces", faces);
        return el;
    }

    private static JsonArray synthUnitCube(String up, String down, String north, String south, String east, String west) {
        JsonArray arr = new JsonArray();
        JsonObject el = new JsonObject();
        JsonArray from = new JsonArray(); from.add(0); from.add(0); from.add(0);
        JsonArray to = new JsonArray(); to.add(16); to.add(16); to.add(16);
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
        arr.add(el);
        return arr;
    }

    private static void addFace(JsonObject faces, String dir, String tex) {
        JsonObject f = new JsonObject();
        f.addProperty("texture", tex);
        faces.add(dir, f);
    }

    private static String resolveTexRef(Map<String, String> textures, String ref) {
        String cur = ref;
        for (int i = 0; i < 12 && cur != null && cur.startsWith("#"); i++) {
            cur = textures.get(cur.substring(1));
        }
        return (cur == null || cur.startsWith("#")) ? null : cur;
    }

    /* ───────────────────── 2D flat renderer ───────────────────── */

    private BufferedImage draw2D(ResolvedModel m, int[] tints) {
        List<BufferedImage> layers = new ArrayList<>();
        List<Integer> layerTints = new ArrayList<>();
        boolean isLeather = stripMc(m.ref()).contains("leather_");
        for (int i = 0; i < 8; i++) {
            String texRef = resolveTexRef(m.textures(), "#layer" + i);
            if (texRef == null) continue;
            BufferedImage raw = assets.readTexture(texRef);
            if (raw == null) continue;
            layers.add(firstFrame(raw));
            int tint = (tints != null && i < tints.length) ? tints[i]
                    : (i == 0 && isLeather ? DEFAULT_LEATHER_TINT : -1);
            layerTints.add(tint);
        }
        if (layers.isEmpty()) {
            // Fallback to particle or first available texture
            String fallbackRef = resolveTexRef(m.textures(), "#particle");
            if (fallbackRef == null) {
                for (String k : m.textures().keySet()) {
                    fallbackRef = resolveTexRef(m.textures(), "#" + k);
                    if (fallbackRef != null) break;
                }
            }
            BufferedImage raw = fallbackRef == null ? null : assets.readTexture(fallbackRef);
            if (raw == null) return null;
            layers.add(firstFrame(raw));
            layerTints.add(-1);
        }

        BufferedImage out = new BufferedImage(outSize, outSize, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        for (int i = 0; i < layers.size(); i++) {
            BufferedImage layer = layers.get(i);
            int tint = layerTints.get(i);
            if (tint >= 0) layer = applyTint(layer, tint);
            g.drawImage(layer, 0, 0, outSize, outSize, null);
        }
        g.dispose();
        return out;
    }

    /* ───────────────────── 3D cuboid JSON renderer ───────────────────── */

    private BufferedImage draw3D(ResolvedModel m, int[] tints) {
        Map<String, BufferedImage> texCache = new HashMap<>();
        List<Quad> quads = new ArrayList<>();
        double scale = outSize / 16.0;
        double cx = outSize / 2.0, cy = outSize / 2.0;
        double[] n0 = applyGui(new double[]{0, 0, 0}, m.gui());

        for (JsonElement elemEl : m.elements()) {
            if (!elemEl.isJsonObject()) continue;
            JsonObject elem = elemEl.getAsJsonObject();
            double[] from = readVec3(elem.getAsJsonArray("from"), 0, 0, 0);
            double[] to = readVec3(elem.getAsJsonArray("to"), 16, 16, 16);
            JsonObject rotObj = elem.has("rotation") && elem.get("rotation").isJsonObject()
                    ? elem.getAsJsonObject("rotation") : null;
            JsonObject faces = elem.has("faces") && elem.get("faces").isJsonObject()
                    ? elem.getAsJsonObject("faces") : null;
            if (faces == null) continue;

            for (Map.Entry<String, JsonElement> fe : faces.entrySet()) {
                if (!fe.getValue().isJsonObject()) continue;
                String dir = fe.getKey().toLowerCase(Locale.ROOT);
                JsonObject face = fe.getValue().getAsJsonObject();
                String texRef = resolveTexRef(m.textures(), getStr(face, "texture", ""));
                if (texRef == null) continue;

                BufferedImage rawTex = texCache.computeIfAbsent(texRef, k -> {
                    BufferedImage bi = assets.readTexture(k);
                    return bi == null ? null : firstFrame(bi);
                });
                if (rawTex == null) continue;

                double[][] corners = faceCorners(dir, from, to);
                double[] normal = faceNormal(dir);
                if (corners == null || normal == null) continue;

                // Apply element-local rotation
                if (rotObj != null) {
                    double[] origin = readVec3(rotObj.getAsJsonArray("origin"), 8, 8, 8);
                    String axis = getStr(rotObj, "axis", "y").toLowerCase(Locale.ROOT);
                    double angle = rotObj.has("angle") ? rotObj.get("angle").getAsDouble() : 0.0;
                    boolean rescale = rotObj.has("rescale") && rotObj.get("rescale").getAsBoolean();
                    for (int i = 0; i < 4; i++) {
                        corners[i] = rotateElementPoint(corners[i], origin, axis, angle, rescale);
                    }
                    normal = rotateVec(normal, axis, angle);
                }

                // Transform normal to GUI view space
                double[] tn1 = applyGui(normal, m.gui());
                double[] n = {tn1[0] - n0[0], tn1[1] - n0[1], tn1[2] - n0[2]};
                double nl = Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
                if (nl < 1e-6) continue;
                n[0] /= nl; n[1] /= nl; n[2] /= nl;
                if (n[2] <= 0.001) continue; // backface cull

                double light = Math.min(1.0,
                        0.50 + 0.45 * Math.max(0.0, n[0] * LIGHT_DIR[0] + n[1] * LIGHT_DIR[1] + n[2] * LIGHT_DIR[2])
                                + (n[1] > 0.5 ? 0.12 : 0.0));

                double[][] sp = new double[4][3];
                double depth = 0.0;
                for (int i = 0; i < 4; i++) {
                    double[] p = applyGui(corners[i], m.gui());
                    sp[i] = new double[]{cx + p[0] * scale, cy - p[1] * scale, p[2]};
                    depth += p[2];
                }
                depth /= 4.0;

                double[] uv = face.has("uv") && face.get("uv").isJsonArray()
                        ? readVec4(face.getAsJsonArray("uv"))
                        : defaultFaceUv(dir, from, to);
                int uvRot = face.has("rotation") ? face.get("rotation").getAsInt() : 0;
                int tintIdx = face.has("tintindex") ? face.get("tintindex").getAsInt() : -1;
                int tint = (tintIdx >= 0 && tints != null && tintIdx < tints.length) ? tints[tintIdx] : -1;

                BufferedImage patch = extractUvPatch(rawTex, uv, uvRot, tint, light);
                if (patch != null) {
                    quads.add(new Quad(sp, patch, light, depth));
                }
            }
        }

        if (quads.isEmpty()) return null;
        quads.sort(Comparator.comparingDouble(Quad::depth));

        // Smart auto-fit: if oversized furniture/weapons clip outside the icon canvas,
        // scale & recenter them cleanly inside a 4% padding margin (leaves normal 16x16 blocks untouched)
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (Quad q : quads) {
            for (double[] p : q.sp()) {
                if (p[0] < minX) minX = p[0];
                if (p[0] > maxX) maxX = p[0];
                if (p[1] < minY) minY = p[1];
                if (p[1] > maxY) maxY = p[1];
            }
        }
        double pad = outSize * 0.04;
        boolean clipped = minX < pad * 0.5 || minY < pad * 0.5 || maxX > outSize - pad * 0.5 || maxY > outSize - pad * 0.5;
        double fitScale = 1.0, shiftX = 0.0, shiftY = 0.0;
        if (clipped && maxX > minX && maxY > minY) {
            double bw = maxX - minX, bh = maxY - minY;
            double avail = outSize - 2.0 * pad;
            fitScale = Math.min(1.0, Math.min(avail / bw, avail / bh));
            double midX = (minX + maxX) * 0.5, midY = (minY + maxY) * 0.5;
            shiftX = outSize * 0.5 - midX * fitScale;
            shiftY = outSize * 0.5 - midY * fitScale;
        }

        BufferedImage out = new BufferedImage(outSize, outSize, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        for (Quad q : quads) {
            if (clipped) {
                double[][] adj = new double[4][3];
                for (int i = 0; i < 4; i++) {
                    adj[i][0] = q.sp()[i][0] * fitScale + shiftX;
                    adj[i][1] = q.sp()[i][1] * fitScale + shiftY;
                    adj[i][2] = q.sp()[i][2];
                }
                drawTexturedQuad(g, adj, q.sub());
            } else {
                drawTexturedQuad(g, q.sp(), q.sub());
            }
        }
        g.dispose();
        return out;
    }

    /* ───────────────────── special 3D entity items (dragon head, etc.) ───────────────────── */

    private Optional<RenderResult> renderSpecial(JsonObject spec, ResolvedModel base, String contextId) {
        String type = stripMc(getStr(spec, "type", ""));
        if (!"head".equals(type) && !"player_head".equals(type)) return Optional.empty();
        String kind = "player_head".equals(type) ? "player" : stripMc(getStr(spec, "kind", ""));

        String texPath;
        int texW = 64;
        double[][] froms;
        double[][] tos;
        int[][] uvs;
        boolean isDragon = false;

        switch (kind) {
            case "dragon" -> {
                texPath = "entity/enderdragon/dragon";
                texW = 256;
                isDragon = true;
                froms = new double[][]{{-8, 0, -8}, {-6, 4, 8}, {-6, 0, 8}, {-5, 16, -2}, {3, 16, -2}, {-5, 9, 18}, {3, 9, 18}};
                tos = new double[][]{{8, 16, 8}, {6, 9, 24}, {6, 4, 24}, {-3, 20, 4}, {5, 20, 4}, {-3, 11, 22}, {5, 11, 22}};
                uvs = new int[][]{{112, 30}, {176, 44}, {176, 65}, {0, 0}, {0, 0}, {112, 0}, {112, 0}};
            }
            case "skeleton" -> {
                texPath = "entity/skeleton/skeleton";
                froms = new double[][]{{4, 0, 4}}; tos = new double[][]{{12, 8, 12}}; uvs = new int[][]{{0, 0}};
            }
            case "wither_skeleton" -> {
                texPath = "entity/skeleton/wither_skeleton";
                froms = new double[][]{{4, 0, 4}}; tos = new double[][]{{12, 8, 12}}; uvs = new int[][]{{0, 0}};
            }
            case "zombie" -> {
                texPath = "entity/zombie/zombie";
                froms = new double[][]{{4, 0, 4}}; tos = new double[][]{{12, 8, 12}}; uvs = new int[][]{{0, 0}};
            }
            case "creeper" -> {
                texPath = "entity/creeper/creeper";
                froms = new double[][]{{4, 0, 4}}; tos = new double[][]{{12, 8, 12}}; uvs = new int[][]{{0, 0}};
            }
            case "piglin" -> {
                texPath = "entity/piglin/piglin";
                froms = new double[][]{{3, 0, 4}}; tos = new double[][]{{13, 8, 12}}; uvs = new int[][]{{0, 0}};
            }
            case "player" -> {
                texPath = "entity/player/wide/steve";
                froms = new double[][]{{4, 0, 4}}; tos = new double[][]{{12, 8, 12}}; uvs = new int[][]{{0, 0}};
            }
            default -> {
                return Optional.empty();
            }
        }

        BufferedImage tex = assets.readTexture("minecraft:" + texPath);
        if (tex == null) return Optional.empty();

        GuiTransform gui = base != null ? base.gui()
                : (isDragon ? new GuiTransform(new double[]{30, 45, 0}, new double[]{-2, 2, 0}, new double[]{0.6, 0.6, 0.6})
                : new GuiTransform(new double[]{30, 45, 0}, new double[]{0, 3, 0}, new double[]{1, 1, 1}));

        double scale = outSize / 16.0;
        double cx = outSize / 2.0, cy = outSize / 2.0;
        double kq = tex.getWidth() / (double) texW;
        double[] n0 = applySpecialPoint(new double[]{0, 0, 0}, isDragon, gui);

        List<Quad> quads = new ArrayList<>();
        for (int b = 0; b < froms.length; b++) {
            double x1 = froms[b][0], y1 = froms[b][1], z1 = froms[b][2];
            double x2 = tos[b][0], y2 = tos[b][1], z2 = tos[b][2];
            int w = (int) Math.round(x2 - x1), h = (int) Math.round(y2 - y1), d = (int) Math.round(z2 - z1);
            int u = uvs[b][0], v = uvs[b][1];
            double[][][] faces = {
                    {{x1, y2, z2}, {x2, y2, z2}, {x2, y1, z2}, {x1, y1, z2}},
                    {{x1, y2, z1}, {x1, y2, z2}, {x1, y1, z2}, {x1, y1, z1}},
                    {{x2, y2, z2}, {x2, y2, z1}, {x2, y1, z1}, {x2, y1, z2}},
                    {{x2, y2, z1}, {x1, y2, z1}, {x1, y1, z1}, {x2, y1, z1}},
                    {{x1, y2, z1}, {x2, y2, z1}, {x2, y2, z2}, {x1, y2, z2}},
                    {{x1, y1, z2}, {x2, y1, z2}, {x2, y1, z1}, {x1, y1, z1}}
            };
            double[][] norms = {{0, 0, 1}, {-1, 0, 0}, {1, 0, 0}, {0, 0, -1}, {0, 1, 0}, {0, -1, 0}};
            int[][] rects = {
                    {u + d, v + d, w, h}, {u, v + d, d, h}, {u + d + w, v + d, d, h},
                    {u + 2 * d + w, v + d, w, h}, {u + d, v, w, d}, {u + d + w, v, w, d}
            };
            for (int f = 0; f < 6; f++) {
                double[] tn1 = applySpecialPoint(norms[f], isDragon, gui);
                double[] n = {tn1[0] - n0[0], tn1[1] - n0[1], tn1[2] - n0[2]};
                double nl = Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
                if (nl < 1e-6) continue;
                n[0] /= nl; n[1] /= nl; n[2] /= nl;
                if (n[2] <= 0.001) continue;
                double light = Math.min(1.0,
                        0.50 + 0.50 * Math.max(0.0, n[0] * LIGHT_DIR[0] + n[1] * LIGHT_DIR[1] + n[2] * LIGHT_DIR[2])
                                + (n[1] > 0.5 ? 0.12 : 0.0));
                double[][] sp = new double[4][3];
                double depth = 0;
                for (int i = 0; i < 4; i++) {
                    double[] p = applySpecialPoint(faces[f][i], isDragon, gui);
                    sp[i] = new double[]{cx + p[0] * scale, cy - p[1] * scale, p[2]};
                    depth += p[2];
                }
                int sx = Math.max(0, Math.min(tex.getWidth() - 1, (int) Math.round(rects[f][0] * kq)));
                int sy = Math.max(0, Math.min(tex.getHeight() - 1, (int) Math.round(rects[f][1] * kq)));
                int sw = Math.max(1, Math.min(tex.getWidth() - sx, (int) Math.round(rects[f][2] * kq)));
                int sh = Math.max(1, Math.min(tex.getHeight() - sy, (int) Math.round(rects[f][3] * kq)));
                BufferedImage patch = shadeCopy(tex.getSubimage(sx, sy, sw, sh), -1, light);
                quads.add(new Quad(sp, patch, light, depth / 4.0));
            }
        }
        if (quads.isEmpty()) return Optional.empty();
        quads.sort(Comparator.comparingDouble(Quad::depth));
        BufferedImage out = new BufferedImage(outSize, outSize, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        for (Quad q : quads) drawTexturedQuad(g, q.sp(), q.sub());
        g.dispose();
        return Optional.of(new RenderResult(out, true, contextId));
    }

    private static double[] applySpecialPoint(double[] raw, boolean isDragon, GuiTransform gui) {
        double[] p = isDragon
                ? new double[]{10 + raw[0] * 0.64, -1 + raw[1] * 0.64, 5 + raw[2] * 0.64}
                : raw;
        return applyGui(p, gui);
    }

    /* ───────────────────── math & image helpers ───────────────────── */

    private static double[] applyGui(double[] raw, GuiTransform gui) {
        double[] p = {raw[0] - 8.0, raw[1] - 8.0, raw[2] - 8.0};
        p = new double[]{p[0] * gui.scale()[0], p[1] * gui.scale()[1], p[2] * gui.scale()[2]};
        if (gui.rot()[2] != 0) p = rotZ(p, gui.rot()[2]);
        if (gui.rot()[1] != 0) p = rotY(p, gui.rot()[1]);
        if (gui.rot()[0] != 0) p = rotX(p, gui.rot()[0]);
        return new double[]{p[0] + gui.trans()[0], p[1] + gui.trans()[1], p[2] + gui.trans()[2]};
    }

    private static double[] rotateElementPoint(double[] p, double[] origin, String axis, double angle, boolean rescale) {
        double[] v = {p[0] - origin[0], p[1] - origin[1], p[2] - origin[2]};
        v = rotateVec(v, axis, angle);
        if (rescale && Math.abs(angle) > 0.01) {
            double inv = 1.0 / Math.cos(Math.toRadians(Math.abs(angle)));
            switch (axis) {
                case "x" -> { v[1] *= inv; v[2] *= inv; }
                case "y" -> { v[0] *= inv; v[2] *= inv; }
                case "z" -> { v[0] *= inv; v[1] *= inv; }
            }
        }
        return new double[]{v[0] + origin[0], v[1] + origin[1], v[2] + origin[2]};
    }

    private static double[] rotateVec(double[] v, String axis, double deg) {
        return switch (axis) {
            case "x" -> rotX(v, deg);
            case "y" -> rotY(v, deg);
            case "z" -> rotZ(v, deg);
            default -> v;
        };
    }

    private static double[] rotX(double[] p, double deg) {
        double a = Math.toRadians(deg), c = Math.cos(a), s = Math.sin(a);
        return new double[]{p[0], p[1] * c - p[2] * s, p[1] * s + p[2] * c};
    }

    private static double[] rotY(double[] p, double deg) {
        double a = Math.toRadians(deg), c = Math.cos(a), s = Math.sin(a);
        return new double[]{p[0] * c + p[2] * s, p[1], -p[0] * s + p[2] * c};
    }

    private static double[] rotZ(double[] p, double deg) {
        double a = Math.toRadians(deg), c = Math.cos(a), s = Math.sin(a);
        return new double[]{p[0] * c - p[1] * s, p[0] * s + p[1] * c, p[2]};
    }

    private static double[][] faceCorners(String dir, double[] f, double[] t) {
        double x1 = f[0], y1 = f[1], z1 = f[2], x2 = t[0], y2 = t[1], z2 = t[2];
        return switch (dir) {
            case "north" -> new double[][]{{x2, y2, z1}, {x1, y2, z1}, {x1, y1, z1}, {x2, y1, z1}};
            case "south" -> new double[][]{{x1, y2, z2}, {x2, y2, z2}, {x2, y1, z2}, {x1, y1, z2}};
            case "west"  -> new double[][]{{x1, y2, z1}, {x1, y2, z2}, {x1, y1, z2}, {x1, y1, z1}};
            case "east"  -> new double[][]{{x2, y2, z2}, {x2, y2, z1}, {x2, y1, z1}, {x2, y1, z2}};
            case "up"    -> new double[][]{{x1, y2, z1}, {x2, y2, z1}, {x2, y2, z2}, {x1, y2, z2}};
            case "down"  -> new double[][]{{x1, y1, z2}, {x2, y1, z2}, {x2, y1, z1}, {x1, y1, z1}};
            default -> null;
        };
    }

    private static double[] faceNormal(String dir) {
        return switch (dir) {
            case "north" -> new double[]{0, 0, -1};
            case "south" -> new double[]{0, 0, 1};
            case "west"  -> new double[]{-1, 0, 0};
            case "east"  -> new double[]{1, 0, 0};
            case "up"    -> new double[]{0, 1, 0};
            case "down"  -> new double[]{0, -1, 0};
            default -> null;
        };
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

    private static BufferedImage extractUvPatch(BufferedImage tex, double[] uv, int rotDeg, int tint, double light) {
        int tw = tex.getWidth(), th = tex.getHeight();
        double u1 = uv[0] * tw / 16.0, v1 = uv[1] * th / 16.0;
        double u2 = uv[2] * tw / 16.0, v2 = uv[3] * th / 16.0;
        boolean flipX = u2 < u1, flipY = v2 < v1;
        int x1 = clamp((int) Math.floor(Math.min(u1, u2)), 0, tw - 1);
        int y1 = clamp((int) Math.floor(Math.min(v1, v2)), 0, th - 1);
        int x2 = clamp((int) Math.ceil(Math.max(u1, u2)), x1 + 1, tw);
        int y2 = clamp((int) Math.ceil(Math.max(v1, v2)), y1 + 1, th);
        int pw = Math.max(1, x2 - x1), ph = Math.max(1, y2 - y1);

        BufferedImage sub = new BufferedImage(pw, ph, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < ph; y++) {
            int sy = flipY ? (y2 - 1 - y) : (y1 + y);
            for (int x = 0; x < pw; x++) {
                int sx = flipX ? (x2 - 1 - x) : (x1 + x);
                sub.setRGB(x, y, shadePixel(tex.getRGB(sx, sy), tint, light));
            }
        }
        int steps = ((rotDeg / 90) % 4 + 4) % 4;
        for (int s = 0; s < steps; s++) sub = rotate90CW(sub);
        return sub;
    }

    private static BufferedImage rotate90CW(BufferedImage src) {
        int w = src.getWidth(), h = src.getHeight();
        BufferedImage dst = new BufferedImage(h, w, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                dst.setRGB(h - 1 - y, x, src.getRGB(x, y));
            }
        }
        return dst;
    }

    private static void drawTexturedQuad(Graphics2D g, double[][] sp, BufferedImage patch) {
        double mcx = (sp[0][0] + sp[2][0]) / 2.0;
        double mcy = (sp[0][1] + sp[2][1]) / 2.0;
        double f = 1.03; // close subpixel seams
        double p0x = mcx + (sp[0][0] - mcx) * f, p0y = mcy + (sp[0][1] - mcy) * f;
        double p1x = mcx + (sp[1][0] - mcx) * f, p1y = mcy + (sp[1][1] - mcy) * f;
        double p3x = mcx + (sp[3][0] - mcx) * f, p3y = mcy + (sp[3][1] - mcy) * f;
        int rw = patch.getWidth(), rh = patch.getHeight();
        AffineTransform at = new AffineTransform(
                (p1x - p0x) / rw, (p1y - p0y) / rw,
                (p3x - p0x) / rh, (p3y - p0y) / rh,
                p0x, p0y
        );
        g.setTransform(at);
        g.drawImage(patch, 0, 0, rw, rh, null);
        g.setTransform(new AffineTransform());
    }

    /** Crops the first square frame of vertical animated textures. */
    private static BufferedImage firstFrame(BufferedImage img) {
        int w = img.getWidth(), h = img.getHeight();
        if (h > w && w > 0 && (h % w == 0)) {
            return img.getSubimage(0, 0, w, w);
        }
        return img;
    }

    private static BufferedImage applyTint(BufferedImage img, int tint) {
        return shadeCopy(img, tint, 1.0);
    }

    private static BufferedImage shadeCopy(BufferedImage src, int tint, double light) {
        int w = src.getWidth(), h = src.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                out.setRGB(x, y, shadePixel(src.getRGB(x, y), tint, light));
            }
        }
        return out;
    }

    private static int shadePixel(int argb, int tint, double light) {
        int a = (argb >>> 24) & 0xFF;
        if (a == 0) return 0;
        double r = (argb >>> 16) & 0xFF;
        double g = (argb >>> 8) & 0xFF;
        double b = argb & 0xFF;
        if (tint >= 0) {
            r = r * ((tint >>> 16) & 0xFF) / 255.0;
            g = g * ((tint >>> 8) & 0xFF) / 255.0;
            b = b * (tint & 0xFF) / 255.0;
        }
        int ri = clamp((int) Math.round(r * light), 0, 255);
        int gi = clamp((int) Math.round(g * light), 0, 255);
        int bi = clamp((int) Math.round(b * light), 0, 255);
        return (a << 24) | (ri << 16) | (gi << 8) | bi;
    }

    private static GuiTransform parseGui(JsonObject gui) {
        double[] rot = readVec3(gui.getAsJsonArray("rotation"), 0, 0, 0);
        double[] trans = readVec3(gui.getAsJsonArray("translation"), 0, 0, 0);
        double[] scale = readVec3(gui.getAsJsonArray("scale"), 1, 1, 1);
        return new GuiTransform(rot, trans, scale);
    }

    private static int[] parseTints(JsonArray arr) {
        if (arr == null || arr.isEmpty()) return null;
        int[] out = new int[arr.size()];
        for (int i = 0; i < arr.size(); i++) {
            out[i] = -1;
            if (!arr.get(i).isJsonObject()) continue;
            JsonObject o = arr.get(i).getAsJsonObject();
            if (o.has("value") && o.get("value").isJsonPrimitive()) {
                out[i] = o.get("value").getAsInt() & 0xFFFFFF;
            } else if (o.has("default") && o.get("default").isJsonPrimitive()) {
                out[i] = o.get("default").getAsInt() & 0xFFFFFF;
            }
        }
        return out;
    }

    private static boolean matchesWhen(JsonElement when, String expected) {
        if (when == null) return false;
        if (when.isJsonPrimitive()) return expected.equalsIgnoreCase(when.getAsString());
        if (when.isJsonArray()) {
            for (JsonElement e : when.getAsJsonArray()) {
                if (e.isJsonPrimitive() && expected.equalsIgnoreCase(e.getAsString())) return true;
            }
        }
        return false;
    }

    private static double[] readVec3(JsonArray a, double dx, double dy, double dz) {
        if (a == null || a.size() < 3) return new double[]{dx, dy, dz};
        return new double[]{a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble()};
    }

    private static double[] readVec4(JsonArray a) {
        if (a == null || a.size() < 4) return new double[]{0, 0, 16, 16};
        return new double[]{a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble(), a.get(3).getAsDouble()};
    }

    private static String getStr(JsonObject o, String key, String def) {
        return (o != null && o.has(key) && o.get(key).isJsonPrimitive()) ? o.get(key).getAsString() : def;
    }

    private static String stripMc(String s) {
        if (s == null) return "";
        String lo = s.trim().toLowerCase(Locale.ROOT);
        return lo.startsWith("minecraft:") ? lo.substring(10) : lo;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
