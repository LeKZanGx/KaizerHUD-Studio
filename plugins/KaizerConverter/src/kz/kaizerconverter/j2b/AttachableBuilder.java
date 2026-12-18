package kz.kaizerconverter.j2b;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Generates exact Bedrock attachables, hand/head/bow-pull/trident-raise display animations,
 * animated flipbook render controllers, 2D armor attachables, and 2D/3D custom Elytra attachables
 * matching {@code KaizerCore} & Geyser's bone coordinates byte-for-byte.
 */
public final class AttachableBuilder {

    private AttachableBuilder() {}

    /** Builds the shared {@code render_controllers/kaizer_j2b_item_default.render_controllers.json}. */
    public static JsonObject defaultItemRenderController() {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.10.0");
        JsonObject rcs = new JsonObject();
        JsonObject rc = new JsonObject();
        rc.addProperty("geometry", "geometry.default");
        JsonArray mats = new JsonArray();
        JsonObject m = new JsonObject();
        m.addProperty("*", "v.is_enchanted ? material.enchanted : material.default");
        mats.add(m);
        rc.add("materials", mats);
        JsonArray texs = new JsonArray();
        texs.add("texture.default");
        texs.add("texture.enchanted");
        rc.add("textures", texs);
        rc.add("overlay_color", tintOverlayColor());
        rcs.add("controller.render.kaizer_j2b_item_default", rc);
        root.add("render_controllers", rcs);
        return root;
    }

    /** Builds a multi-frame animated render controller ({@code af_0..af_(N-1)}) driven by {@code q.life_time}. */
    public static JsonObject animatedItemRenderController(String rcId, int frameCount, int frametimeTicks) {
        double fps = Math.max(1.0, Math.min(20.0, 20.0 / Math.max(1, frametimeTicks)));
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.10.0");
        JsonObject rcs = new JsonObject();
        JsonObject rc = new JsonObject();

        JsonObject arrays = new JsonObject();
        JsonObject texArrays = new JsonObject();
        JsonArray framesArr = new JsonArray();
        for (int i = 0; i < frameCount; i++) framesArr.add("texture.af_" + i);
        texArrays.add("array.frames", framesArr);
        arrays.add("textures", texArrays);
        rc.add("arrays", arrays);

        rc.addProperty("geometry", "geometry.default");
        JsonArray mats = new JsonArray();
        JsonObject m = new JsonObject();
        m.addProperty("*", "v.is_enchanted ? material.enchanted : material.default");
        mats.add(m);
        rc.add("materials", mats);

        JsonArray texs = new JsonArray();
        texs.add("array.frames[math.mod(math.floor(q.life_time * " + round4(fps) + "), " + frameCount + ")]");
        texs.add("texture.enchanted");
        rc.add("textures", texs);
        rc.add("overlay_color", tintOverlayColor());

        rcs.add(rcId, rc);
        root.add("render_controllers", rcs);
        return root;
    }

    /**
     * Pose for an item held by {@code kaizer:item_display} (the Bedrock stand-in for Java item displays:
     * furniture, floating items, model parts). Java renders those with no hand transform, so this is
     * {@code tp_m} without {@code thirdperson_righthand}. Picked when the owner has {@code kaizer:mode},
     * a property only that entity registers.
     */
    public static final String DISPLAY_ENTITY_ANIM = "animation.kaizer_j2b.tp_display";

    /** Builds the {@code animation.kaizer_j2b.disable} animation (hides head items in 1st person). */
    public static JsonObject disableAnimation() {
        JsonObject anim = new JsonObject();
        anim.addProperty("loop", true);
        anim.addProperty("override_previous_animation", true);
        JsonObject bones = new JsonObject();
        JsonObject root = new JsonObject();
        root.addProperty("scale", 0.0);
        bones.add("kz_root", root);
        anim.add("bones", bones);
        return anim;
    }

    /** Overload without 3D spear charge animations. */
    public static JsonObject item3DAttachable(
            String bedrockId,
            String geoIdentifier,
            String baseTexturePath,
            int frameCount,
            String renderControllerId,
            String tpMainAnim,
            String tpOffAnim,
            String tpHeadAnim,
            String fpMainAnim,
            String fpOffAnim,
            String fpBowPullAnim,
            String tpTridentMainAnim,
            String tpTridentOffAnim,
            String fpTridentAnim
    ) {
        return item3DAttachable(bedrockId, geoIdentifier, baseTexturePath, frameCount, renderControllerId,
                tpMainAnim, tpOffAnim, tpHeadAnim, fpMainAnim, fpOffAnim,
                fpBowPullAnim, tpTridentMainAnim, tpTridentOffAnim, fpTridentAnim,
                null, null, null);
    }

    /**
     * Builds a complete 3D item attachable with exact main-hand / off-hand / head / 1st-person /
     * bow-pull / trident-raise / spear-charge bindings and optional multi-frame animated textures.
     */
    public static JsonObject item3DAttachable(
            String bedrockId,
            String geoIdentifier,
            String baseTexturePath,
            int frameCount,
            String renderControllerId,
            String tpMainAnim,
            String tpOffAnim,
            String tpHeadAnim,
            String fpMainAnim,
            String fpOffAnim,
            String fpBowPullAnim,
            String tpTridentMainAnim,
            String tpTridentOffAnim,
            String fpTridentAnim,
            String tpSpearMainAnim,
            String tpSpearOffAnim,
            String fpSpearAnim
    ) {
        List<String> paths = new ArrayList<>(Math.max(1, frameCount));
        if (frameCount > 1) {
            for (int f = 0; f < frameCount; f++) {
                paths.add(baseTexturePath + "_f" + f);
            }
        } else {
            paths.add(baseTexturePath);
        }
        return item3DAttachable(
                bedrockId, geoIdentifier, paths, renderControllerId,
                tpMainAnim, tpOffAnim, tpHeadAnim, fpMainAnim, fpOffAnim,
                fpBowPullAnim, tpTridentMainAnim, tpTridentOffAnim, fpTridentAnim,
                tpSpearMainAnim, tpSpearOffAnim, fpSpearAnim);
    }

    public static JsonObject item3DAttachable(
            String bedrockId,
            String geoIdentifier,
            List<String> frameTexturePaths,
            String renderControllerId,
            String tpMainAnim,
            String tpOffAnim,
            String tpHeadAnim,
            String fpMainAnim,
            String fpOffAnim,
            String fpBowPullAnim,
            String tpTridentMainAnim,
            String tpTridentOffAnim,
            String fpTridentAnim,
            String tpSpearMainAnim,
            String tpSpearOffAnim,
            String fpSpearAnim
    ) {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.10.0");
        JsonObject att = new JsonObject();
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", bedrockId);

        JsonObject mats = new JsonObject();
        mats.addProperty("default", "entity_alphatest");
        mats.addProperty("enchanted", "entity_alphatest_glint");
        desc.add("materials", mats);

        JsonObject texs = new JsonObject();
        if (frameTexturePaths != null && frameTexturePaths.size() > 1) {
            texs.addProperty("default", frameTexturePaths.get(0));
            texs.addProperty("enchanted", "textures/misc/enchanted_item_glint");
            for (int f = 0; f < frameTexturePaths.size(); f++) {
                texs.addProperty("af_" + f, frameTexturePaths.get(f));
            }
        } else {
            String single = (frameTexturePaths == null || frameTexturePaths.isEmpty()) ? "" : frameTexturePaths.get(0);
            texs.addProperty("default", single);
            texs.addProperty("enchanted", "textures/misc/enchanted_item_glint");
        }
        desc.add("textures", texs);

        JsonObject geos = new JsonObject();
        geos.addProperty("default", geoIdentifier);
        desc.add("geometry", geos);

        JsonObject anims = new JsonObject();
        anims.addProperty("thirdperson_main_hand", tpMainAnim);
        anims.addProperty("thirdperson_off_hand", tpOffAnim);
        anims.addProperty("thirdperson_head", tpHeadAnim);
        anims.addProperty("firstperson_main_hand", fpMainAnim);
        anims.addProperty("firstperson_off_hand", fpOffAnim);
        anims.addProperty("firstperson_head", "animation.kaizer_j2b.disable");
        anims.addProperty("thirdperson_display", DISPLAY_ENTITY_ANIM);
        if (fpBowPullAnim != null) anims.addProperty("firstperson_pull", fpBowPullAnim);
        if (tpTridentMainAnim != null) anims.addProperty("tp_trident_raise", tpTridentMainAnim);
        if (tpTridentOffAnim != null) anims.addProperty("tp_trident_raise_off", tpTridentOffAnim);
        if (fpTridentAnim != null) anims.addProperty("fp_trident_raise", fpTridentAnim);
        if (tpSpearMainAnim != null) anims.addProperty("tp_spear_charge", tpSpearMainAnim);
        if (tpSpearOffAnim != null) anims.addProperty("tp_spear_charge_off", tpSpearOffAnim);
        if (fpSpearAnim != null) anims.addProperty("fp_spear_charge", fpSpearAnim);
        desc.add("animations", anims);

        JsonObject scripts = new JsonObject();
        JsonArray pre = new JsonArray();
        pre.add("v.kz_disp = q.has_property('kaizer:mode');");
        pre.add("v.main_hand = c.item_slot == 'main_hand' && !v.kz_disp;");
        pre.add("v.off_hand = c.item_slot == 'off_hand';");
        pre.add("v.head = c.item_slot == 'head';");
        pre.add("v.is_enchanted = c.is_enchanted;");
        pre.add("v.kz_t = q.has_property('kaizer:tint') ? q.property('kaizer:tint') : 0;");
        scripts.add("pre_animation", pre);

        JsonArray animate = new JsonArray();
        if (tpTridentMainAnim != null) {
            animate.add(condObj("thirdperson_main_hand", "v.main_hand && !c.is_first_person && !q.is_using_item"));
            animate.add(condObj("tp_trident_raise", "v.main_hand && !c.is_first_person && q.is_using_item"));
            animate.add(condObj("thirdperson_off_hand", "v.off_hand && !c.is_first_person && !q.is_using_item"));
            animate.add(condObj("tp_trident_raise_off", "v.off_hand && !c.is_first_person && q.is_using_item"));
        } else if (tpSpearMainAnim != null) {
            animate.add(condObj("thirdperson_main_hand", "v.main_hand && !c.is_first_person && !q.is_using_item"));
            animate.add(condObj("tp_spear_charge", "v.main_hand && !c.is_first_person && q.is_using_item"));
            animate.add(condObj("thirdperson_off_hand", "v.off_hand && !c.is_first_person && !q.is_using_item"));
            animate.add(condObj("tp_spear_charge_off", "v.off_hand && !c.is_first_person && q.is_using_item"));
        } else {
            animate.add(condObj("thirdperson_main_hand", "v.main_hand && !c.is_first_person"));
            animate.add(condObj("thirdperson_off_hand", "v.off_hand && !c.is_first_person"));
        }
        animate.add(condObj("thirdperson_head", "v.head && !c.is_first_person"));
        animate.add(condObj("thirdperson_display", "v.kz_disp && c.item_slot == 'main_hand'"));

        if (fpBowPullAnim != null) {
            animate.add(condObj("firstperson_main_hand", "v.main_hand && c.is_first_person && !q.is_using_item"));
            animate.add(condObj("firstperson_pull", "v.main_hand && c.is_first_person && q.is_using_item"));
        } else if (fpTridentAnim != null) {
            animate.add(condObj("firstperson_main_hand", "v.main_hand && c.is_first_person && !q.is_using_item"));
            animate.add(condObj("fp_trident_raise", "v.main_hand && c.is_first_person && q.is_using_item"));
        } else if (fpSpearAnim != null) {
            animate.add(condObj("firstperson_main_hand", "v.main_hand && c.is_first_person && !q.is_using_item"));
            animate.add(condObj("fp_spear_charge", "v.main_hand && c.is_first_person && q.is_using_item"));
        } else {
            animate.add(condObj("firstperson_main_hand", "v.main_hand && c.is_first_person"));
        }
        animate.add(condObj("firstperson_off_hand", "v.off_hand && c.is_first_person"));
        animate.add(condObj("firstperson_head", "v.head && c.is_first_person"));

        scripts.add("animate", animate);
        desc.add("scripts", scripts);

        JsonArray rcs = new JsonArray();
        rcs.add(renderControllerId != null ? renderControllerId : "controller.render.kaizer_j2b_item_default");
        desc.add("render_controllers", rcs);

        att.add("description", desc);
        root.add("minecraft:attachable", att);
        return root;
    }

    /**
     * Builds a Bedrock {@code format_version: "1.10.0"} attachable for a 2D custom Spear ({@code kaizer:spear_2d} tag)
     * using the 32x32 {@code texture_meshes} spear geometry and vanilla-matching hold / spin-charge / jab / recoil animations.
     */
    public static JsonObject spear2DAttachable(String bedrockId, String texturePath) {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.10.0");
        JsonObject att = new JsonObject();
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", bedrockId);

        JsonObject mats = new JsonObject();
        mats.addProperty("default", "entity_alphatest");
        mats.addProperty("enchanted", "entity_alphatest_glint");
        desc.add("materials", mats);

        JsonObject texs = new JsonObject();
        texs.addProperty("default", texturePath);
        texs.addProperty("enchanted", "textures/misc/enchanted_actor_glint");
        desc.add("textures", texs);

        JsonObject geos = new JsonObject();
        geos.addProperty("default", "geometry.kaizer.spear_2d");
        desc.add("geometry", geos);

        JsonObject anims = new JsonObject();
        anims.addProperty("held_controller", "controller.animation.kz_spear_2d.held");
        anims.addProperty("hit_controller", "controller.animation.kz_spear_2d.hit");
        anims.addProperty("held_first_person", "animation.kz_spear_2d.held_first_person");
        anims.addProperty("held_third_person", "animation.kz_spear_2d.held_third_person");
        anims.addProperty("hit", "animation.kz_spear_2d.hit");
        desc.add("animations", anims);

        JsonObject scripts = new JsonObject();
        JsonArray pre = new JsonArray();
        pre.add("v.is_enchanted = c.is_enchanted;");
        scripts.add("pre_animation", pre);
        JsonArray animate = new JsonArray();
        animate.add("held_controller");
        animate.add("hit_controller");
        scripts.add("animate", animate);
        desc.add("scripts", scripts);

        JsonArray rcs = new JsonArray();
        rcs.add("controller.render.kz_spear_2d");
        desc.add("render_controllers", rcs);

        att.add("description", desc);
        root.add("minecraft:attachable", att);
        return root;
    }

    /** Builds a 2D custom armor attachable (helmet/chestplate/leggings/boots). */
    public static JsonObject armorAttachable(String bedrockId, String slot, String armorTexturePath) {
        String geo = switch (slot) {
            case "helmet", "head" -> "geometry.player.armor.helmet";
            case "leggings", "legs" -> "geometry.player.armor.leggings";
            case "boots", "feet" -> "geometry.player.armor.boots";
            default -> "geometry.player.armor.chestplate";
        };
        String parentSetup = switch (slot) {
            case "helmet", "head" -> "variable.helmet_layer_visible = 0.0;";
            case "leggings", "legs" -> "variable.leg_layer_visible = 0.0;";
            case "boots", "feet" -> "variable.boot_layer_visible = 0.0;";
            default -> "variable.chest_layer_visible = 0.0;";
        };

        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.10.0");
        JsonObject att = new JsonObject();
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", bedrockId);

        JsonObject mats = new JsonObject();
        mats.addProperty("default", "armor");
        mats.addProperty("enchanted", "armor_enchanted");
        desc.add("materials", mats);

        JsonObject texs = new JsonObject();
        texs.addProperty("default", armorTexturePath);
        texs.addProperty("enchanted", "textures/misc/enchanted_actor_glint");
        desc.add("textures", texs);

        JsonObject geos = new JsonObject();
        geos.addProperty("default", geo);
        desc.add("geometry", geos);

        JsonObject scripts = new JsonObject();
        scripts.addProperty("parent_setup", parentSetup);
        desc.add("scripts", scripts);

        JsonArray rcs = new JsonArray();
        rcs.add("controller.render.armor");
        desc.add("render_controllers", rcs);

        att.add("description", desc);
        root.add("minecraft:attachable", att);
        return root;
    }

    /**
     * Exact Bedrock bone animations for every Java display context:
     * {@code tp_m}, {@code tp_o}, {@code tp_h}, {@code fp_m}, {@code fp_o}, {@code fp_bp} (bow pull),
     * {@code tp_tr_m}, {@code tp_tr_o}, {@code fp_tr} (trident raise).
     */
    public static JsonObject buildDisplayAnimation(String mode, JsonObject displayObj) {
        JsonObject anim = new JsonObject();
        anim.addProperty("loop", true);
        JsonObject bones = new JsonObject();

        String javaCtx = switch (mode) {
            case "tp_m", "tp_tr_m", "tp_sp_m" -> "thirdperson_righthand";
            case "tp_o", "tp_tr_o", "tp_sp_o" -> hasCtx(displayObj, "thirdperson_lefthand") ? "thirdperson_lefthand" : "thirdperson_righthand";
            case "tp_h" -> "head";
            case "fp_m", "fp_bp", "fp_tr", "fp_sp" -> "firstperson_righthand";
            case "fp_o" -> hasCtx(displayObj, "firstperson_lefthand") ? "firstperson_lefthand" : "firstperson_righthand";
            default -> "thirdperson_righthand";
        };
        // Matches KaizerStudio j2b/attachable.rs: Java ItemTransform.apply(leftHand=true) ALWAYS negates tx, ry, rz!
        boolean isLeft = "tp_o".equals(mode) || "tp_tr_o".equals(mode) || "tp_sp_o".equals(mode) || "fp_o".equals(mode);

        double[] rot = {0, 0, 0};
        double[] trans = {0, 0, 0};
        double[] scale = {1, 1, 1};
        if (displayObj != null && displayObj.has(javaCtx) && displayObj.get(javaCtx).isJsonObject()) {
            JsonObject ctx = displayObj.getAsJsonObject(javaCtx);
            rot = readVec3(ctx.getAsJsonArray("rotation"), 0, 0, 0);
            trans = readVec3(ctx.getAsJsonArray("translation"), 0, 0, 0);
            scale = readVec3(ctx.getAsJsonArray("scale"), 1, 1, 1);
        }

        JsonObject bRoot = new JsonObject();
        switch (mode) {
            case "tp_m", "tp_o" -> {
                bRoot.add("rotation", vec3(90.0, 0.0, 0.0));
                bRoot.add("position", vec3(0.0, 13.0, -3.0));
            }
            case "tp_tr_m", "tp_tr_o" -> {
                bRoot.add("rotation", vec3(-75.0, 0.0, 0.0));
                bRoot.add("position", vec3(0.0, 13.0, -3.0));
            }
            case "tp_h" -> {
                bRoot.add("position", vec3(0.0, 19.9, 0.0));
                trans = new double[]{trans[0] * 0.625, trans[1] * 0.625, trans[2] * 0.625};
                scale = new double[]{scale[0] * 0.625, scale[1] * 0.625, scale[2] * 0.625};
            }
            case "fp_m" -> {
                bRoot.add("rotation", vec3(90.0, 60.0, -40.0));
                bRoot.add("position", vec3(0.0, 15.0, 2.0));
                bRoot.addProperty("scale", 1.4);
            }
            case "fp_o" -> {
                bRoot.add("rotation", vec3(180.0, 0.0, 180.0));
                bRoot.add("position", vec3(-16.5, 21.0, 15.5));
                bRoot.addProperty("scale", 1.05);
            }
            case "fp_bp" -> {
                bRoot.add("rotation", vec3(135.0, 60.0, -15.0));
                bRoot.add("position", vec3(-4.5, 19.5, -5.5));
                bRoot.addProperty("scale", 1.4);
            }
            case "fp_tr" -> {
                bRoot.add("rotation", vec3(125.0, 50.0, -25.0));
                bRoot.add("position", vec3(-2.0, 18.0, 0.0));
                bRoot.addProperty("scale", 1.4);
            }
            case "tp_sp_m", "tp_sp_o" -> {
                JsonArray sRot = new JsonArray();
                sRot.add("90.0 + math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 42.0");
                sRot.add(isLeft ? 10.0 : -10.0);
                sRot.add(0.0);
                bRoot.add("rotation", sRot);
                JsonArray sPos = new JsonArray();
                sPos.add(0.0);
                sPos.add(12.5);
                sPos.add("-3.0 - math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 3.0");
                bRoot.add("position", sPos);
            }
            case "fp_sp" -> {
                JsonArray sRot = new JsonArray();
                sRot.add("90.0 + math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 28.0");
                sRot.add("60.0 - math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 18.0");
                sRot.add("-40.0 + math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 14.0");
                bRoot.add("rotation", sRot);
                JsonArray sPos = new JsonArray();
                sPos.add("-3.0 * math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0)");
                sPos.add("15.0 - math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 2.5");
                sPos.add("2.0 + math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 3.5");
                bRoot.add("position", sPos);
                bRoot.addProperty("scale", 1.4);
            }
        }
        bones.add("kz_root", bRoot);

        double tx = isLeft ? trans[0] : -trans[0];
        double ty = trans[1];
        double tz = trans[2];
        double rx = -rot[0];
        double ry = isLeft ? rot[1] : -rot[1];
        double rz = isLeft ? -rot[2] : rot[2];

        JsonObject bX = new JsonObject();
        if ("fp_bp".equals(mode)) {
            JsonArray pos = new JsonArray();
            pos.add(round4(tx - 2.5));
            pos.add(round4(ty + 1.5) + " + (math.sin(q.life_time * 1200.0) * 0.12 - math.sin(q.life_time * 45.0) * 0.35)");
            pos.add(round4(tz - 4.0));
            bX.add("position", pos);
        } else if ("fp_sp".equals(mode)) {
            JsonArray pos = new JsonArray();
            pos.add(round4(tx) + " + (q.item_in_use_duration >= 1.5 ? math.sin(q.life_time * 1300.0) * 0.16 : 0.0)");
            pos.add(round4(ty) + " + (q.item_in_use_duration >= 1.5 ? math.sin(q.life_time * 1600.0) * 0.2 : 0.0)");
            pos.add(round4(tz));
            bX.add("position", pos);
        } else if (Math.abs(tx) > 0.001 || Math.abs(ty) > 0.001 || Math.abs(tz) > 0.001) {
            bX.add("position", vec3(round4(tx), round4(ty), round4(tz)));
        }
        if (Math.abs(rx) > 0.001) bX.add("rotation", vec3(round4(rx), 0.0, 0.0));
        if (Math.abs(scale[0] - 1.0) > 0.001 || Math.abs(scale[1] - 1.0) > 0.001 || Math.abs(scale[2] - 1.0) > 0.001) {
            bX.add("scale", vec3(round4(scale[0]), round4(scale[1]), round4(scale[2])));
        }
        if (!bX.isEmpty()) bones.add("kz_x", bX);

        if (Math.abs(ry) > 0.001) {
            JsonObject bY = new JsonObject();
            bY.add("rotation", vec3(0.0, round4(ry), 0.0));
            bones.add("kz_y", bY);
        }
        if (Math.abs(rz) > 0.001) {
            JsonObject bZ = new JsonObject();
            bZ.add("rotation", vec3(0.0, 0.0, round4(rz)));
            bones.add("kz_z", bZ);
        }

        anim.add("bones", bones);
        return anim;
    }

    private static JsonObject tintOverlayColor() {
        JsonObject ov = new JsonObject();
        ov.addProperty("r", "v.kz_t > 0 ? math.floor((v.kz_t - 1) / 4096) / 63.0 : 0.0");
        ov.addProperty("g", "v.kz_t > 0 ? math.mod(math.floor((v.kz_t - 1) / 64), 64) / 63.0 : 0.0");
        ov.addProperty("b", "v.kz_t > 0 ? math.mod(v.kz_t - 1, 64) / 63.0 : 0.0");
        ov.addProperty("a", "v.kz_t > 0 ? 0.52 : 0.0");
        return ov;
    }

    private static boolean hasCtx(JsonObject displayObj, String key) {
        return displayObj != null && displayObj.has(key) && displayObj.get(key).isJsonObject();
    }

    private static JsonObject condObj(String animKey, String expr) {
        JsonObject o = new JsonObject();
        o.addProperty(animKey, expr);
        return o;
    }

    private static double[] readVec3(JsonArray a, double dx, double dy, double dz) {
        if (a == null || a.size() < 3) return new double[]{dx, dy, dz};
        return new double[]{a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble()};
    }

    private static JsonArray vec3(double x, double y, double z) {
        JsonArray a = new JsonArray(); a.add(x); a.add(y); a.add(z); return a;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
