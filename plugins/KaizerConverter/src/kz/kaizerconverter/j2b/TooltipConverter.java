package kz.kaizerconverter.j2b;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import kz.kaizerconverter.pack.PackAssetSource;
import kz.kaizerconverter.util.ReportWriter;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Full Bedrock Custom Tooltip & Elytra Slot Icon Builder (ported from KaizerStudio {@code j2b/tooltip.rs}):
 * <ul>
 *   <li>Detects all Java tooltip art bitmap glyphs ({@code assets/* /font/*.json}) + space-font strip shifts.</li>
 *   <li>Bakes every tooltip art strip onto a uniform shared canvas ({@code textures/kz_tt/p01..pNN.png} +
 *       transparent {@code p00.png} + Java 1.20+ purple-bordered {@code bg.png}).</li>
 *   <li>Writes {@code kaizer_tooltips.json} (v2 manifest with {@code parts} + {@code strip}) for
 *       {@code KaizerCore}'s {@code BedrockTooltipBridge}.</li>
 *   <li>Generates the complete {@code ui/ui_common.json} ({@code kz_elytra_item_renderer} + desktop hover
 *       {@code highlight_slot_panel} + pocket/mobile {@code selected_item_details} + 30-row art decoder).</li>
 * </ul>
 */
public final class TooltipConverter {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String SENTINEL = "\u00A70\u00A79\u00A70\u00A79";
    private static final int ROWS = 30;
    private static final int MAX_PARTS = 63;

    private record TooltipPart(int cp, int id, String code, int advance, String name, BufferedImage img, int height, int ascent) {}

    private TooltipConverter() {}

    public static int convert(
            PackAssetSource assets,
            JsonArray elytrasArr,
            Map<String, byte[]> zipFiles,
            ReportWriter report
    ) {
        List<TooltipPart> parts = new ArrayList<>();
        java.util.Set<Integer> seenPartCps = new java.util.HashSet<>();
        Map<Integer, Integer> stripSpaces = new LinkedHashMap<>();

        // 1. Extract tooltip art bitmap providers & BOTH space-font and bitmap negative-space strip codepoints
        for (String p : assets.listAll("assets/")) {
            if (!p.contains("/font/") || !p.endsWith(".json")) continue;
            String lowP = p.toLowerCase(Locale.ROOT);
            // Skip BetterHud / KaizerCore dynamic icon fonts (they contain 16k unrelated shift glyphs)
            if (lowP.contains("betterhud") || lowP.contains("kaizer_icons") || lowP.contains("kaizer_vicons")) continue;

            Optional<JsonObject> opt = assets.readJson(p);
            if (opt.isEmpty() || !opt.get().has("providers")) continue;
            JsonArray providers = opt.get().getAsJsonArray("providers");
            for (JsonElement pe : providers) {
                if (!pe.isJsonObject()) continue;
                JsonObject po = pe.getAsJsonObject();
                String type = str(po, "type");
                if ("space".equals(type) && po.has("advances") && po.get("advances").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> ae : po.getAsJsonObject("advances").entrySet()) {
                        if (ae.getKey().codePointCount(0, ae.getKey().length()) == 1 && ae.getValue().isJsonPrimitive()) {
                            int cp = ae.getKey().codePointAt(0);
                            if (cp > 0x7F && cp <= 0xFFFF) {
                                try {
                                    int adv = (int) Math.round(ae.getValue().getAsDouble());
                                    if (adv != 0) stripSpaces.putIfAbsent(cp, adv);
                                } catch (Exception ignored) {}
                            }
                        }
                    }
                    continue;
                }
                if (!"bitmap".equals(type)) continue;
                JsonArray chars = po.getAsJsonArray("chars");
                if (chars == null || chars.isEmpty()) continue;
                String fileRef = str(po, "file");
                int height = po.has("height") && po.get("height").isJsonPrimitive() ? po.get("height").getAsInt() : 16;
                int ascent = po.has("ascent") && po.get("ascent").isJsonPrimitive() ? po.get("ascent").getAsInt() : 8;

                // Negative-space / invisible bitmap shift glyphs (AmberWat / ItemsAdder / MMOItems: height < 0 or ascent <= -1000)
                if (height < 0 || ascent <= -1000) {
                    int adv = height < 0 ? (height + 2) : height;
                    for (JsonElement rowEl : chars) {
                        String rowStr = rowEl.getAsString();
                        for (int i = 0; i < rowStr.length(); ) {
                            int cp = rowStr.codePointAt(i);
                            if (cp > 0x7F && cp <= 0xFFFF) stripSpaces.putIfAbsent(cp, adv);
                            i += Character.charCount(cp);
                        }
                    }
                    continue;
                }

                if (parts.size() >= MAX_PARTS) continue;
                if (!fileRef.toLowerCase(Locale.ROOT).contains("tooltip")) continue;
                String row = chars.get(0).getAsString();
                if (row.isEmpty()) continue;
                int cp = row.codePointAt(0);
                if (!seenPartCps.add(cp)) continue;

                String[] nsF = PackAssetSource.splitId(fileRef);
                byte[] bytes = assets.readTextureBytes(fileRef);
                if (bytes == null) {
                    String texPath = "assets/" + nsF[0] + "/textures/" + nsF[1];
                    if (!texPath.endsWith(".png")) texPath += ".png";
                    bytes = assets.readBytes(texPath);
                }
                if (bytes == null) continue;
                BufferedImage img;
                try {
                    img = ImageIO.read(new ByteArrayInputStream(bytes));
                } catch (IOException e) {
                    continue;
                }
                if (img == null) continue;

                int advance = Math.max(8, (int) Math.round(img.getWidth() * (height / (double) Math.max(1, img.getHeight()))));
                int id = parts.size() + 1;
                String code = String.format("%02d", id);
                String name = nsF[1].replace(".png", "");
                parts.add(new TooltipPart(cp, id, code, advance, name, img, height, ascent));
            }
        }

        boolean hasElytras = elytrasArr != null && !elytrasArr.isEmpty();
        if (parts.isEmpty() && !hasElytras) return 0;

        int canvasW = 162;
        int canvasH = 27;

        if (!parts.isEmpty()) {
            // Compute shared canvas dimensions across all tooltip parts
            int maxW = 162;
            int maxH = 27;
            for (TooltipPart tp : parts) {
                maxW = Math.max(maxW, Math.min(256, tp.advance()));
                maxH = Math.max(maxH, Math.min(48, tp.height()));
            }
            canvasW = maxW;
            canvasH = maxH;

            // Write transparent p00.png + dark purple-framed bg.png + baked p01..pNN.png
            zipFiles.put("textures/kz_tt/p00.png", makeTransparentPng(8, 8));
            zipFiles.put("textures/kz_tt/bg.png", makeTooltipBgPng());

            JsonArray partsArr = new JsonArray();
            for (TooltipPart tp : parts) {
                BufferedImage baked = new BufferedImage(canvasW, canvasH, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = baked.createGraphics();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                int dw = Math.min(canvasW, tp.advance());
                int dh = Math.min(canvasH, tp.height());
                int dy = Math.max(0, (canvasH - dh) / 2);
                g.drawImage(tp.img(), 0, dy, dw, dh, null);
                g.dispose();
                zipFiles.put("textures/kz_tt/p" + tp.code() + ".png", toPng(baked));

                JsonObject po = new JsonObject();
                po.addProperty("cp", tp.cp());
                po.addProperty("id", tp.id());
                po.addProperty("code", tp.code());
                po.addProperty("advance", tp.advance());
                po.addProperty("name", tp.name());
                partsArr.add(po);
            }

            JsonArray stripArr = new JsonArray();
            for (Map.Entry<Integer, Integer> se : stripSpaces.entrySet()) {
                JsonObject so = new JsonObject();
                so.addProperty("cp", se.getKey());
                so.addProperty("advance", se.getValue());
                stripArr.add(so);
            }

            JsonObject manifest = new JsonObject();
            manifest.addProperty("version", 2);
            manifest.addProperty("sentinel", SENTINEL);
            manifest.addProperty("rows", ROWS);
            manifest.addProperty("textX", 8);
            manifest.addProperty("spaceWidth", 4);
            manifest.add("parts", partsArr);
            manifest.add("strip", stripArr);
            zipFiles.put("kaizer_tooltips.json", GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
        }

        // Write ui/ui_common.json (Elytra armor slot icons + Desktop/Mobile Custom Tooltip UI!)
        JsonObject uiCommon = buildUiCommonJson(elytrasArr, !parts.isEmpty(), canvasW, canvasH);
        zipFiles.put("ui/ui_common.json", GSON.toJson(uiCommon).getBytes(StandardCharsets.UTF_8));

        if (report != null && !parts.isEmpty()) {
            report.info("Custom Tooltips converted: " + parts.size() + " part(s), "
                    + stripSpaces.size() + " shift glyph(s) -> kaizer_tooltips.json + ui/ui_common.json");
        }
        return parts.size();
    }

    private static JsonObject buildUiCommonJson(JsonArray elytrasArr, boolean hasTooltips, int canvasW, int canvasH) {
        JsonObject root = new JsonObject();
        root.addProperty("namespace", "common");

        // 1. Custom Elytra icon renderer inside armor_items slot
        if (elytrasArr != null && !elytrasArr.isEmpty()) {
            JsonObject contItem = new JsonObject();
            JsonArray mods = new JsonArray();
            JsonObject mod = new JsonObject();
            mod.addProperty("array_name", "variables");
            mod.addProperty("operation", "insert_back");
            JsonArray vals = new JsonArray();
            JsonObject v = new JsonObject();
            v.addProperty("requires", "($item_collection_name = 'armor_items')");
            v.addProperty("$item_renderer", "common.kz_elytra_item_renderer");
            vals.add(v);
            mod.add("value", vals);
            mods.add(mod);
            contItem.add("modifications", mods);
            root.add("container_item", contItem);

            JsonObject renderer = new JsonObject();
            renderer.addProperty("type", "panel");
            renderer.addProperty("size", "$item_renderer_size");
            JsonArray kids = new JsonArray();

            JsonObject vanWrap = new JsonObject();
            vanWrap.addProperty("type", "panel");
            vanWrap.addProperty("size", "$item_renderer_size");
            JsonArray vb = new JsonArray();
            vb.add(collBind("#hover_text"));
            vb.add(viewBind("((#hover_text - '\u00A7e\u00A7c\u00A7e\u00A7c') = #hover_text)", "#visible", null));
            vanWrap.add("bindings", vb);
            JsonArray vk = new JsonArray();
            vk.add(refObj("kz_vanilla_item@common.item_renderer", new JsonObject()));
            vanWrap.add("controls", vk);
            kids.add(refObj("kz_vanilla_wrap", vanWrap));

            for (JsonElement el : elytrasArr) {
                JsonObject o = el.getAsJsonObject();
                int id = o.get("id").getAsInt();
                String iconPath = o.has("_iconTex") ? o.get("_iconTex").getAsString() : null;
                if (iconPath == null || iconPath.isBlank()) continue;
                String code = String.format("\u00A7e\u00A7c\u00A7e\u00A7c\u00A7%d\u00A7%d\u00A7%d",
                        (id / 100) % 10, (id / 10) % 10, id % 10);
                JsonObject img = new JsonObject();
                img.addProperty("type", "image");
                img.addProperty("texture", iconPath);
                img.add("size", numArr(16, 16));
                img.addProperty("layer", 5);
                img.addProperty("anchor_from", "center");
                img.addProperty("anchor_to", "center");
                img.addProperty("bilinear", false);
                JsonArray ib = new JsonArray();
                ib.add(collBind("#hover_text"));
                ib.add(viewBind("(not ((#hover_text - '" + code + "') = #hover_text))", "#visible", null));
                img.add("bindings", ib);
                kids.add(refObj("kz_elytra_icon_" + id, img));
            }
            renderer.add("controls", kids);
            root.add("kz_elytra_item_renderer", renderer);
        }

        if (!hasTooltips) return root;

        // 2. Custom Tooltip controls (Collection-bound for desktop hover + Global-bound for mobile/pocket)
        String cleanExpr = "(('%.288s' * #kz_raw) - '\u00A7a' - '\u00A7b' - '\u00A7c' - '\u00A7d' - '\u00A7e' - '\u00A7f'"
                + " - '\u00A7g' - '\u00A7h' - '\u00A7i' - '\u00A7j' - '\u00A7k' - '\u00A7l' - '\u00A7m' - '\u00A7n'"
                + " - '\u00A7o' - '\u00A7p' - '\u00A7q' - '\u00A7r' - '\u00A7s' - '\u00A7t' - '\u00A7u' - '\u00A7v'"
                + " - '\u00A7w' - '\u00A7x' - '\u00A7y' - '\u00A7z')";

        root.add("kz_tt_row", buildTtRow(false, canvasW, canvasH, cleanExpr));
        root.add("kz_tt_text", buildTtText(false));
        root.add("kz_tt_clip", buildTtClip());
        root.add("kz_tt_bg", buildTtBg(false));
        root.add("kz_tt_root", buildTtRoot(false));

        root.add("highlight_slot_panel", buildHighlightSlotPanel());
        root.add("selected_item_details", buildSelectedItemDetails());
        root.add("item_panel_image", buildItemPanelImage());

        root.add("kz_tt_row_g", buildTtRow(true, canvasW, canvasH, cleanExpr));
        root.add("kz_tt_text_g", buildTtText(true));
        root.add("kz_tt_bg_g", buildTtBg(true));
        root.add("kz_tt_root_g", buildTtRoot(true));

        return root;
    }

    private static JsonObject buildTtRow(boolean global, int w, int h, String cleanExpr) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "image");
        o.addProperty("texture", "#texture");
        o.add("size", numArr(w, h));
        o.addProperty("anchor_from", "top_left");
        o.addProperty("anchor_to", "top_left");
        o.addProperty("layer", 2);
        o.addProperty("allow_clipping", false);
        o.addProperty("$kz_row_code|default", "(('%.18s' * #kz_cln) - ('%.12s' * #kz_cln))");
        JsonArray b = new JsonArray();
        b.add(srcBind(global, "always_when_visible"));
        b.add(viewBind(cleanExpr, "#kz_cln", "always_when_visible"));
        b.add(viewBind("$kz_row_code", "#kz_code", "always_when_visible"));
        b.add(viewBind("(('textures/kz_tt/p' + #kz_code) - '\u00A7')", "#texture", "always_when_visible"));
        o.add("bindings", b);
        return o;
    }

    private static JsonObject buildTtText(boolean global) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "label");
        o.addProperty("text", "#kz_raw");
        JsonArray col = new JsonArray(); col.add(1); col.add(1); col.add(1);
        o.add("color", col);
        o.addProperty("shadow", true);
        o.addProperty("localize", false);
        o.addProperty("line_padding", 0);
        o.add("size", strArr("default", "default"));
        o.addProperty("anchor_from", "top_left");
        o.addProperty("anchor_to", "top_left");
        o.addProperty("layer", 1);
        o.addProperty("allow_clipping", true);
        JsonArray b = new JsonArray();
        b.add(srcBind(global, "always_when_visible"));
        o.add("bindings", b);
        return o;
    }

    private static JsonObject buildTtClip() {
        JsonObject o = new JsonObject();
        o.addProperty("type", "panel");
        o.addProperty("clips_children", true);
        o.addProperty("anchor_from", "top_left");
        o.addProperty("anchor_to", "top_left");
        o.addProperty("layer", 4);
        o.addProperty("allow_clipping", false);
        return o;
    }

    private static JsonObject buildTtBg(boolean global) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "image");
        o.addProperty("texture", "textures/kz_tt/bg");
        o.add("size", strArr("100%c + 16px", "100%c + 19px"));
        o.add("offset", numArr(-4, -4));
        o.addProperty("anchor_from", "top_left");
        o.addProperty("anchor_to", "top_left");
        o.addProperty("layer", 1);
        o.addProperty("allow_clipping", false);

        JsonObject mClip = new JsonObject();
        mClip.addProperty("type", "panel");
        mClip.addProperty("clips_children", true);
        mClip.addProperty("allow_clipping", false);
        mClip.add("size", strArr("100%c", "100%c - 9px"));
        mClip.add("offset", numArr(12, 15));
        mClip.addProperty("anchor_from", "top_left");
        mClip.addProperty("anchor_to", "top_left");
        JsonObject mTxt = new JsonObject();
        mTxt.add("offset", numArr(0, -9));
        mTxt.addProperty("alpha", 0);
        JsonArray mk = new JsonArray();
        mk.add(refObj("kz_measure@common." + (global ? "kz_tt_text_g" : "kz_tt_text"), mTxt));
        mClip.add("controls", mk);

        JsonArray kids = new JsonArray();
        kids.add(refObj("kz_measure_clip", mClip));
        o.add("controls", kids);
        return o;
    }

    private static JsonObject buildTtRoot(boolean global) {
        JsonObject o = new JsonObject();
        o.addProperty("type", "panel");
        o.add("size", numArr(1, 1));
        o.addProperty("layer", 60);
        o.addProperty("allow_clipping", false);
        o.addProperty("anchor_from", "top_left");
        o.addProperty("anchor_to", "top_left");
        if (!global) {
            o.addProperty("$kz_src_type|default", "collection");
            o.addProperty("$kz_src_name|default", "#hover_text");
            o.addProperty("$kz_follow|default", true);
            o.addProperty("follows_cursor", "$kz_follow");
            o.add("offset", numArr(12, -12));
        } else {
            o.add("offset", numArr(-80, -140));
            o.addProperty("visible", false);
        }
        JsonArray b = new JsonArray();
        b.add(srcBind(global, "always"));
        b.add(viewBind("(not ((('%.96s' * #kz_raw) - '" + SENTINEL + "') = ('%.96s' * #kz_raw)))", "#visible", "always"));
        o.add("bindings", b);

        JsonArray kids = new JsonArray();
        kids.add(refObj("kz_bg@common." + (global ? "kz_tt_bg_g" : "kz_tt_bg"), new JsonObject()));

        String rowTpl = global ? "common.kz_tt_row_g" : "common.kz_tt_row";
        for (int r = 0; r < ROWS; r++) {
            int s = 12 + r * 6;
            int e = s + 6;
            int y = (r == 0) ? -12 : ((r - 1) * 10);
            JsonObject row = new JsonObject();
            row.add("offset", numArr(-4, y));
            row.addProperty("$kz_row_code", "(('%." + e + "s' * #kz_cln) - ('%." + s + "s' * #kz_cln))");
            kids.add(refObj("kz_r" + r + "@" + rowTpl, row));
        }

        String txtTpl = global ? "common.kz_tt_text_g" : "common.kz_tt_text";
        JsonObject c0 = new JsonObject();
        c0.add("size", numArr(480, 10));
        c0.add("offset", numArr(8, 0));
        JsonObject t0 = new JsonObject(); t0.add("offset", numArr(0, 0));
        JsonArray c0k = new JsonArray(); c0k.add(refObj("kz_t0@" + txtTpl, t0));
        c0.add("controls", c0k);
        kids.add(refObj("kz_c0@common.kz_tt_clip", c0));

        JsonObject c1 = new JsonObject();
        c1.add("size", numArr(480, 316));
        c1.add("offset", numArr(8, 11));
        JsonObject t1 = new JsonObject(); t1.add("offset", numArr(0, -9));
        JsonArray c1k = new JsonArray(); c1k.add(refObj("kz_t1@" + txtTpl, t1));
        c1.add("controls", c1k);
        kids.add(refObj("kz_c1@common.kz_tt_clip", c1));

        o.add("controls", kids);
        return o;
    }

    private static JsonObject buildHighlightSlotPanel() {
        JsonObject p = new JsonObject();
        p.addProperty("type", "panel");
        JsonArray kids = new JsonArray();

        JsonObject hl = new JsonObject();
        JsonObject van = new JsonObject();
        van.addProperty("type", "panel");
        van.addProperty("allow_clipping", false);
        JsonArray vb = new JsonArray();
        JsonObject s1 = new JsonObject();
        s1.addProperty("binding_type", "collection");
        s1.addProperty("binding_name", "#hover_text");
        s1.addProperty("binding_name_override", "#kz_raw");
        s1.addProperty("binding_collection_name", "$item_collection_name");
        s1.addProperty("binding_condition", "always");
        vb.add(s1);
        vb.add(viewBind("((('%.96s' * #kz_raw) - '" + SENTINEL + "') = ('%.96s' * #kz_raw))", "#visible", "always"));
        van.add("bindings", vb);

        JsonObject ht = new JsonObject();
        ht.addProperty("layer", 29);
        ht.addProperty("$hover_text_binding_name|default", "#hover_text");
        JsonArray htb = new JsonArray();
        JsonObject hb = new JsonObject();
        hb.addProperty("binding_name", "$hover_text_binding_name");
        hb.addProperty("binding_name_override", "#hover_text");
        hb.addProperty("binding_type", "collection");
        hb.addProperty("binding_collection_name", "$item_collection_name");
        htb.add(hb);
        ht.add("bindings", htb);
        JsonArray vk = new JsonArray(); vk.add(refObj("hover_text@common.hover_text", ht));
        van.add("controls", vk);

        JsonArray hlk = new JsonArray(); hlk.add(refObj("kz_vanilla_tt", van));
        hl.add("controls", hlk);
        JsonArray hlb = new JsonArray();
        JsonObject bnd = new JsonObject();
        bnd.addProperty("binding_name", "#show_persistent_bundle_hover_text");
        bnd.addProperty("binding_name_override", "#visible");
        hlb.add(bnd);
        hl.add("bindings", hlb);
        kids.add(refObj("highlight@common.highlight_slot", hl));

        JsonObject wb = new JsonObject();
        wb.add("bindings", hlb.deepCopy());
        kids.add(refObj("white_border@common.white_border_slot", wb));
        kids.add(refObj("kz_tt@common.kz_tt_root", new JsonObject()));

        p.add("controls", kids);
        return p;
    }

    private static JsonObject buildSelectedItemDetails() {
        JsonObject p = new JsonObject();
        p.addProperty("type", "panel");
        p.addProperty("anchor_to", "bottom_middle");
        p.addProperty("anchor_from", "bottom_middle");
        p.add("size", strArr("100%c", "100%c"));
        p.addProperty("offset", "$offset");
        p.addProperty("layer", 30);
        JsonArray defOff = new JsonArray(); defOff.add(0); defOff.add("-16px");
        p.add("$offset|default", defOff);
        p.addProperty("$alpha_anim|default", "@common.anim_item_details_alpha");
        JsonArray kids = new JsonArray();
        kids.add(refObj("item_panel_image@common.item_panel_image", new JsonObject()));
        kids.add(refObj("kz_tt@common.kz_tt_root_g", new JsonObject()));
        p.add("controls", kids);
        JsonArray b = new JsonArray();
        JsonObject b1 = new JsonObject();
        b1.addProperty("binding_name", "#recipe_details_label");
        b1.addProperty("binding_name_override", "#visible");
        b.add(b1);
        p.add("bindings", b);
        return p;
    }

    private static JsonObject buildItemPanelImage() {
        JsonObject p = new JsonObject();
        p.addProperty("type", "image");
        p.add("size", strArr("100%c + 8px", "100%c + 8px"));
        p.addProperty("layer", 30);
        p.addProperty("alpha", "$alpha_anim");
        p.addProperty("texture", "textures/ui/purpleBorder");
        JsonArray kids = new JsonArray();
        kids.add(refObj("item_text_label@common.item_text_label", new JsonObject()));
        p.add("controls", kids);
        JsonArray b = new JsonArray();
        JsonObject b1 = new JsonObject(); b1.addProperty("binding_name", "#selected_hover_text");
        b.add(b1);
        b.add(viewBind("((('%.96s' * #selected_hover_text) - '" + SENTINEL + "') = ('%.96s' * #selected_hover_text))", "#visible", null));
        p.add("bindings", b);
        return p;
    }

    private static JsonObject srcBind(boolean global, String cond) {
        JsonObject o = new JsonObject();
        if (global) {
            o.addProperty("binding_type", "global");
            o.addProperty("binding_name", "#selected_hover_text");
            o.addProperty("binding_name_override", "#kz_raw");
        } else {
            o.addProperty("binding_type", "$kz_src_type");
            o.addProperty("binding_name", "$kz_src_name");
            o.addProperty("binding_name_override", "#kz_raw");
            o.addProperty("binding_collection_name", "$item_collection_name");
        }
        if (cond != null) o.addProperty("binding_condition", cond);
        return o;
    }

    private static JsonObject collBind(String name) {
        JsonObject o = new JsonObject();
        o.addProperty("binding_type", "collection");
        o.addProperty("binding_collection_name", "$item_collection_name");
        o.addProperty("binding_name", name);
        return o;
    }

    private static JsonObject viewBind(String src, String dst, String cond) {
        JsonObject o = new JsonObject();
        o.addProperty("binding_type", "view");
        o.addProperty("source_property_name", src);
        o.addProperty("target_property_name", dst);
        if (cond != null) o.addProperty("binding_condition", cond);
        return o;
    }

    private static byte[] makeTransparentPng(int w, int h) {
        return toPng(new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB));
    }

    /** Java 1.20+ authentic tooltip dark background with purple inner border. */
    private static byte[] makeTooltipBgPng() {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(16, 0, 16, 240));
        g.fillRoundRect(0, 0, 16, 16, 3, 3);
        g.setPaint(new GradientPaint(0, 1, new Color(80, 0, 255, 96), 0, 14, new Color(40, 0, 127, 96)));
        g.drawRect(1, 1, 13, 13);
        g.dispose();
        return toPng(img);
    }

    private static byte[] toPng(BufferedImage img) {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(img, "PNG", bos);
            return bos.toByteArray();
        } catch (IOException e) {
            return new byte[0];
        }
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
