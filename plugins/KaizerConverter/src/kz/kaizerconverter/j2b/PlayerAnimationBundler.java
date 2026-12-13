package kz.kaizerconverter.j2b;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Bundles KaizerStudio's player combat & weapon animation pack assets into {@code kaizerj2b.mcpack}:
 * <ul>
 *   <li>{@code animations/player.first_person.animation.json}: Java-style tip-down 1st-person sword attack swing + shield block.</li>
 *   <li>{@code animation_controllers/player.animation_controllers.json}: Routes custom bows, crossbows, shields, tridents,
 *       2D spears ({@code kaizer:spear_2d}), and 3D spears cleanly through Bedrock's player pose controllers.</li>
 *   <li>{@code entity/player.entity.json} + {@code kz_spear_2d} held/player animations, controllers, geo, and render controller.</li>
 * </ul>
 */
public final class PlayerAnimationBundler {

    private static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();

    private PlayerAnimationBundler() {}

    public static void bundle(
            Map<String, byte[]> zipFiles,
            List<String> bowIds,
            List<String> crossbowIds,
            List<String> shieldIds,
            List<String> tridentIds,
            List<String> spear3DIds,
            boolean has2DSpears
    ) {
        // 1. Copy universal player entity & 2D spear templates from resources/j2b_templates/
        copyTemplate(zipFiles, "entity__player.entity.json", "entity/player.entity.json");
        copyTemplate(zipFiles, "animations__kz_spear_2d.held.json", "animations/kz_spear_2d.held.json");
        copyTemplate(zipFiles, "animations__kz_spear_2d.player.json", "animations/kz_spear_2d.player.json");
        copyTemplate(zipFiles, "animation_controllers__kz_spear_2d.held.json", "animation_controllers/kz_spear_2d.held.json");
        copyTemplate(zipFiles, "animation_controllers__kz_spear_2d.player.json", "animation_controllers/kz_spear_2d.player.json");
        copyTemplate(zipFiles, "models__entity__kz_spear_2d.geo.json", "models/entity/kz_spear_2d.geo.json");
        copyTemplate(zipFiles, "render_controllers__kz_spear_2d.render_controllers.json", "render_controllers/kz_spear_2d.render_controllers.json");

        // 2. Build animations/player.first_person.animation.json (Java-style tip-down attack swing + shield block)
        zipFiles.put("animations/player.first_person.animation.json",
                COMPACT.toJson(buildFirstPersonAnim(shieldIds)).getBytes(StandardCharsets.UTF_8));

        // 3. Build animation_controllers/player.animation_controllers.json (bows, xbows, shields, tridents, 2D & 3D spears)
        zipFiles.put("animation_controllers/player.animation_controllers.json",
                COMPACT.toJson(buildPlayerControllers(bowIds, crossbowIds, shieldIds, tridentIds, spear3DIds, has2DSpears))
                        .getBytes(StandardCharsets.UTF_8));
    }

    private static void copyTemplate(Map<String, byte[]> zipFiles, String resName, String zipPath) {
        try (InputStream is = PlayerAnimationBundler.class.getResourceAsStream("/j2b_templates/" + resName)) {
            if (is != null) {
                zipFiles.put(zipPath, is.readAllBytes());
            }
        } catch (IOException ignored) {}
    }

    private static JsonObject buildFirstPersonAnim(List<String> shieldIds) {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.8.0");
        JsonObject anims = new JsonObject();

        // Java-style tip-down 1st-person melee attack swing
        JsonObject atk = new JsonObject();
        atk.addProperty("loop", true);
        JsonObject atkBones = new JsonObject();
        JsonObject atkArm = new JsonObject();
        atkArm.add("position", strArr(
                "math.sin(variable.attack_time * 180.0) * -12.0",
                "math.sin((1.0 - variable.attack_time) * (1.0 - variable.attack_time) * 200.0) * 8.0 - variable.attack_time * 10.0",
                "math.sin(variable.attack_time * 150.0) * 3.0"
        ));
        atkArm.add("rotation", strArr(
                "math.sin((1.0 - variable.attack_time) * (1.0 - variable.attack_time) * 250.0) * -50.0",
                "math.sin((1.0 - variable.attack_time) * (1.0 - variable.attack_time) * 250.0) * 80.0",
                "math.sin((1.0 - variable.attack_time) * (1.0 - variable.attack_time) * 250.0) * -30.0"
        ));
        atkBones.add("rightarm", atkArm);
        atk.add("bones", atkBones);
        anims.add("animation.player.first_person.attack_rotation", atk);

        JsonObject vrAtk = new JsonObject();
        vrAtk.addProperty("loop", true);
        JsonObject vrBones = new JsonObject();
        JsonObject vrArm = new JsonObject();
        vrArm.add("position", strArr(
                "6.0 * math.sin(variable.attack_time * 130.0)",
                "(math.sin((1.0 - variable.attack_time) * (1.0 - variable.attack_time) * 190.0) - 0.7) * 9.0 + 5.0",
                "math.sin(variable.attack_time * 130.0) * 14.0"
        ));
        vrArm.add("rotation", strArr(
                "32.0 * math.sin(variable.attack_time * -170.0 - 45.0) * 1.4",
                "15.0 * math.sin(variable.attack_time * 160.0)",
                "28.0 * math.sin(variable.attack_time * 190.0 + 25.0) * 1.3"
        ));
        vrBones.add("rightarm", vrArm);
        vrAtk.add("bones", vrBones);
        anims.add("animation.player.first_person.vr_attack_rotation", vrAtk);

        // Shield block animation (supports custom shields)
        String mainSh = customItemAnyExpr("slot.weapon.mainhand", shieldIds);
        String offSh = customItemAnyExpr("slot.weapon.offhand", shieldIds);
        if (mainSh != null && offSh != null) {
            JsonObject sb = new JsonObject();
            sb.addProperty("loop", "hold_on_last_frame");
            sb.addProperty("animation_length", 0.12);
            JsonObject sbBones = new JsonObject();

            String mainOnly = "(" + mainSh + " && !" + offSh + ")";
            JsonObject rArm = new JsonObject();
            JsonObject rPos = new JsonObject();
            rPos.add("0.0", numArr(0.0, 0.0, 0.0));
            rPos.add("0.12", strArr(mainOnly + " ? -6.5 : 0.0", mainOnly + " ? 2.5 : 0.0", mainOnly + " ? -2.0 : 0.0"));
            rArm.add("position", rPos);
            JsonObject rRot = new JsonObject();
            rRot.add("0.0", numArr(0.0, 0.0, 0.0));
            rRot.add("0.12", strArr(mainOnly + " ? 10.0 : 0.0", mainOnly + " ? -18.0 : 0.0", mainOnly + " ? 12.0 : 0.0"));
            rArm.add("rotation", rRot);
            sbBones.add("rightarm", rArm);

            JsonObject lArm = new JsonObject();
            JsonObject lPos = new JsonObject();
            lPos.add("0.0", numArr(0.0, 0.0, 0.0));
            lPos.add("0.12", strArr(offSh + " ? 6.5 : 0.0", offSh + " ? 2.5 : 0.0", offSh + " ? -2.0 : 0.0"));
            lArm.add("position", lPos);
            JsonObject lRot = new JsonObject();
            lRot.add("0.0", numArr(0.0, 0.0, 0.0));
            lRot.add("0.12", strArr(offSh + " ? 10.0 : 0.0", offSh + " ? 18.0 : 0.0", offSh + " ? -12.0 : 0.0"));
            lArm.add("rotation", lRot);
            sbBones.add("leftarm", lArm);

            sb.add("bones", sbBones);
            anims.add("animation.player.first_person.shield_block", sb);
        }

        root.add("animations", anims);
        return root;
    }

    private static JsonObject buildPlayerControllers(
            List<String> bowIds,
            List<String> crossbowIds,
            List<String> shieldIds,
            List<String> tridentIds,
            List<String> spear3DIds,
            boolean has2DSpears
    ) {
        String isBowMain = itemNameAnyExpr("slot.weapon.mainhand", "minecraft:bow", bowIds);
        String isXbowMain = itemNameAnyExpr("slot.weapon.mainhand", "minecraft:crossbow", crossbowIds);
        String isShieldMain = itemNameAnyExpr("slot.weapon.mainhand", "minecraft:shield", shieldIds);
        String isShieldOff = itemNameAnyExpr("slot.weapon.offhand", "minecraft:shield", shieldIds);
        String isTridentMain = itemNameAnyExpr("slot.weapon.mainhand", "minecraft:trident", tridentIds);
        String isSpearMainOpt = customItemAnyExpr("slot.weapon.mainhand", spear3DIds);

        String brandishCond = tridentIds.isEmpty()
                ? "variable.is_brandishing_spear"
                : ("variable.is_brandishing_spear || (" + isTridentMain + " && q.is_using_item)");

        StringBuilder useItemCond = new StringBuilder(
                "( variable.use_item_interval_progress > 0.0 ) || ( variable.use_item_startup_progress > 0.0 )"
                        + " && !variable.is_brandishing_spear && !variable.is_holding_spyglass"
                        + " && !variable.is_tooting_goat_horn && !variable.is_using_brush && !" + isBowMain);
        if (has2DSpears) useItemCond.append(" && !v.kz_spear_2d");
        if (!tridentIds.isEmpty()) useItemCond.append(" && !").append(isTridentMain);
        if (isSpearMainOpt != null) useItemCond.append(" && !").append(isSpearMainOpt);

        String meleeSpearCtrlCond, fpAttackCond, tpAttackCond, tpSwimCond, tpSwimNoArmCond, tpCrawlCond, tpCrawlNoArmCond;
        if (isSpearMainOpt != null && has2DSpears) {
            meleeSpearCtrlCond = "variable.melee_spear_equipped && !v.kz_spear_2d && !(" + isSpearMainOpt + ")";
            String anySp = "(variable.melee_spear_equipped || v.kz_spear_2d) && !(" + isSpearMainOpt + ")";
            fpAttackCond = "variable.attack_time > 0.0 && query.get_equipped_item_name != 'filled_map' && !(" + anySp + ")";
            tpAttackCond = "variable.attack_time >= 0.0 && !(" + anySp + ")";
            tpSwimCond = "variable.swim_amount > 0.0 && !(" + anySp + ")";
            tpSwimNoArmCond = "variable.swim_amount > 0.0 && (" + anySp + ")";
            tpCrawlCond = "query.is_crawling && !(" + anySp + ")";
            tpCrawlNoArmCond = "query.is_crawling && (" + anySp + ")";
        } else if (isSpearMainOpt != null) {
            meleeSpearCtrlCond = "variable.melee_spear_equipped && !(" + isSpearMainOpt + ")";
            fpAttackCond = "variable.attack_time > 0.0 && query.get_equipped_item_name != 'filled_map' && !(" + meleeSpearCtrlCond + ")";
            tpAttackCond = "variable.attack_time >= 0.0 && !(" + meleeSpearCtrlCond + ")";
            tpSwimCond = "variable.swim_amount > 0.0 && !(" + meleeSpearCtrlCond + ")";
            tpSwimNoArmCond = "variable.swim_amount > 0.0 && (" + meleeSpearCtrlCond + ")";
            tpCrawlCond = "query.is_crawling && !(" + meleeSpearCtrlCond + ")";
            tpCrawlNoArmCond = "query.is_crawling && (" + meleeSpearCtrlCond + ")";
        } else if (has2DSpears) {
            meleeSpearCtrlCond = "variable.melee_spear_equipped && !v.kz_spear_2d";
            fpAttackCond = "variable.attack_time > 0.0 && query.get_equipped_item_name != 'filled_map' && !variable.melee_spear_equipped && !v.kz_spear_2d";
            tpAttackCond = "variable.attack_time >= 0.0 && !variable.melee_spear_equipped && !v.kz_spear_2d";
            tpSwimCond = "variable.swim_amount > 0.0 && !variable.melee_spear_equipped && !v.kz_spear_2d";
            tpSwimNoArmCond = "variable.swim_amount > 0.0 && (variable.melee_spear_equipped || v.kz_spear_2d)";
            tpCrawlCond = "query.is_crawling && !variable.melee_spear_equipped && !v.kz_spear_2d";
            tpCrawlNoArmCond = "query.is_crawling && (variable.melee_spear_equipped || v.kz_spear_2d)";
        } else {
            meleeSpearCtrlCond = "variable.melee_spear_equipped";
            fpAttackCond = "variable.attack_time > 0.0 && query.get_equipped_item_name != 'filled_map' && !variable.melee_spear_equipped";
            tpAttackCond = "variable.attack_time >= 0.0 && !variable.melee_spear_equipped";
            tpSwimCond = "variable.swim_amount > 0.0 && !variable.melee_spear_equipped";
            tpSwimNoArmCond = "variable.swim_amount > 0.0 && variable.melee_spear_equipped";
            tpCrawlCond = "query.is_crawling && !variable.melee_spear_equipped";
            tpCrawlNoArmCond = "query.is_crawling && variable.melee_spear_equipped";
        }

        // First-person animations array
        JsonArray fpAnims = new JsonArray();
        fpAnims.add("first_person_base_pose");
        fpAnims.add("first_person_breathing_bob");
        fpAnims.add(condObj("first_person_swap_item", "!query.blocking"));
        fpAnims.add(condObj("first_person_shield_block", "query.blocking"));
        fpAnims.add(condObj("first_person_attack_controller", fpAttackCond));
        fpAnims.add(condObj("first_person_empty_hand", "query.get_equipped_item_name(0, 1) != 'filled_map'"));
        fpAnims.add(condObj("first_person_walk", "variable.bob_animation"));
        fpAnims.add(condObj("first_person_map_controller", "query.get_equipped_item_name(0, 1) == 'filled_map' || query.get_equipped_item_name('off_hand') == 'filled_map'"));
        fpAnims.add(condObj("first_person_crossbow_equipped", isXbowMain + " && variable.item_use_normalized > 0.0 && variable.item_use_normalized < 1.0"));
        fpAnims.add(condObj("first_person_melee_spear_controller", meleeSpearCtrlCond));
        if (has2DSpears) fpAnims.add(condObj("kz_spear_2d_first_person_controller", "v.kz_spear_2d"));

        // Third-person animations array
        JsonArray tpAnims = new JsonArray();
        tpAnims.add("humanoid_base_pose");
        tpAnims.add(condObj("look_at_target", "!query.is_sleeping && !query.is_emoting"));
        tpAnims.add("move.arms");
        tpAnims.add("move.legs");
        tpAnims.add("cape");
        tpAnims.add(condObj("riding.root", "query.is_riding"));
        tpAnims.add(condObj("riding.arms", "query.is_riding"));
        tpAnims.add(condObj("riding.legs", "query.is_riding"));
        tpAnims.add("holding");
        tpAnims.add(condObj("brandish_spear", brandishCond));
        tpAnims.add(condObj("holding_spyglass", "variable.is_holding_spyglass"));
        tpAnims.add(condObj("charging", "query.is_charging"));
        tpAnims.add(condObj("sneaking", "query.is_sneaking && !query.is_sleeping"));
        tpAnims.add(condObj("bob", "!variable.is_holding_spyglass && !variable.is_tooting_goat_horn && !variable.is_using_brush"));
        tpAnims.add(condObj("damage_nearby_mobs", "variable.damage_nearby_mobs"));
        tpAnims.add(condObj("swimming", tpSwimCond));
        tpAnims.add(condObj("swimming.no_right_arm", tpSwimNoArmCond));
        tpAnims.add(condObj("swimming.legs", "variable.swim_amount > 0.0"));
        tpAnims.add(condObj("crawling", tpCrawlCond));
        tpAnims.add(condObj("crawling.no_right_arm", tpCrawlNoArmCond));
        tpAnims.add(condObj("crawling.legs", "query.is_crawling"));
        tpAnims.add(condObj("use_item_progress", useItemCond.toString()));
        tpAnims.add(condObj("sleeping", "query.is_sleeping && query.is_alive"));
        tpAnims.add(condObj("attack.positions", tpAttackCond));
        tpAnims.add(condObj("attack.rotations", tpAttackCond));
        tpAnims.add(condObj("shield_block_main_hand", "query.blocking && !" + isShieldOff + " && " + isShieldMain));
        tpAnims.add(condObj("shield_block_off_hand", "query.blocking && " + isShieldOff));
        tpAnims.add(condObj("crossbow_controller", isXbowMain));
        tpAnims.add(condObj("third_person_bow_equipped", isBowMain + " && q.is_using_item"));
        tpAnims.add(condObj("tooting_goat_horn", "variable.is_tooting_goat_horn"));
        tpAnims.add(condObj("holding_brush", "query.get_equipped_item_name == 'brush'"));
        tpAnims.add(condObj("brushing", "variable.is_using_brush"));
        tpAnims.add(condObj("third_person_melee_spear_controller", meleeSpearCtrlCond));
        if (has2DSpears) tpAnims.add(condObj("kz_spear_2d_third_person_controller", "v.kz_spear_2d"));

        // Assemble controller.animation.player.root
        JsonObject fpState = new JsonObject();
        fpState.add("animations", fpAnims);
        JsonArray fpTrans = new JsonArray();
        fpTrans.add(condObj("paperdoll", "variable.is_paperdoll"));
        fpTrans.add(condObj("map_player", "variable.map_face_icon"));
        fpTrans.add(condObj("third_person", "!variable.is_first_person"));
        fpState.add("transitions", fpTrans);

        JsonObject tpState = new JsonObject();
        tpState.add("animations", tpAnims);
        JsonArray tpTrans = new JsonArray();
        tpTrans.add(condObj("paperdoll", "variable.is_paperdoll"));
        tpTrans.add(condObj("first_person", "variable.is_first_person"));
        tpTrans.add(condObj("map_player", "variable.map_face_icon"));
        tpState.add("transitions", tpTrans);

        JsonObject paperdollState = new JsonObject();
        JsonArray pdAnims = new JsonArray();
        pdAnims.add("humanoid_base_pose"); pdAnims.add("look_at_target_ui");
        pdAnims.add("move.arms"); pdAnims.add("move.legs"); pdAnims.add("cape");
        paperdollState.add("animations", pdAnims);
        JsonArray pdTrans = new JsonArray();
        pdTrans.add(condObj("first_person", "!variable.is_paperdoll && variable.is_first_person"));
        pdTrans.add(condObj("map_player", "variable.map_face_icon"));
        pdTrans.add(condObj("third_person", "!variable.is_paperdoll && !variable.is_first_person"));
        paperdollState.add("transitions", pdTrans);

        JsonObject mapState = new JsonObject();
        JsonArray mpTrans = new JsonArray();
        mpTrans.add(condObj("paperdoll", "variable.is_paperdoll"));
        mpTrans.add(condObj("first_person", "!variable.map_face_icon && variable.is_first_person"));
        mpTrans.add(condObj("third_person", "!variable.map_face_icon && !variable.is_first_person"));
        mapState.add("transitions", mpTrans);

        JsonObject rootStates = new JsonObject();
        rootStates.add("first_person", fpState);
        rootStates.add("third_person", tpState);
        rootStates.add("paperdoll", paperdollState);
        rootStates.add("map_player", mapState);

        JsonObject rootCtrl = new JsonObject();
        rootCtrl.addProperty("initial_state", "first_person");
        rootCtrl.add("states", rootStates);

        // Assemble controller.animation.player.crossbow
        JsonObject xbStates = new JsonObject();
        JsonObject xbDef = new JsonObject();
        JsonArray xbDefTr = new JsonArray();
        xbDefTr.add(condObj("charge", "query.item_remaining_use_duration > 0.0"));
        xbDefTr.add(condObj("hold", "query.item_is_charged"));
        xbDef.add("transitions", xbDefTr);
        xbStates.add("default", xbDef);

        JsonObject xbCh = new JsonObject();
        JsonArray xbChA = new JsonArray(); xbChA.add("third_person_crossbow_equipped");
        xbCh.add("animations", xbChA);
        JsonArray xbChTr = new JsonArray();
        xbChTr.add(condObj("hold", "query.item_is_charged"));
        xbChTr.add(condObj("default", "query.item_remaining_use_duration <= 0.0"));
        xbCh.add("transitions", xbChTr);
        xbStates.add("charge", xbCh);

        JsonObject xbH = new JsonObject();
        JsonArray xbHA = new JsonArray(); xbHA.add("crossbow_hold");
        xbH.add("animations", xbHA);
        JsonArray xbHTr = new JsonArray();
        xbHTr.add(condObj("default", "!query.item_is_charged"));
        xbH.add("transitions", xbHTr);
        xbStates.add("hold", xbH);

        JsonObject xbCtrl = new JsonObject();
        xbCtrl.addProperty("initial_state", "default");
        xbCtrl.add("states", xbStates);

        JsonObject ctrls = new JsonObject();
        ctrls.add("controller.animation.player.crossbow", xbCtrl);
        ctrls.add("controller.animation.player.root", rootCtrl);

        JsonObject out = new JsonObject();
        out.addProperty("format_version", "1.10.0");
        out.add("animation_controllers", ctrls);
        return out;
    }

    private static String itemNameAnyExpr(String slot, String vanilla, List<String> customIds) {
        List<String> all = new ArrayList<>();
        all.add(vanilla);
        if (customIds != null) all.addAll(customIds);
        return chunkedItemAny(slot, all);
    }

    private static String customItemAnyExpr(String slot, List<String> customIds) {
        if (customIds == null || customIds.isEmpty()) return null;
        return chunkedItemAny(slot, customIds);
    }

    private static String chunkedItemAny(String slot, List<String> ids) {
        List<String> chunks = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += 32) {
            int end = Math.min(ids.size(), i + 32);
            StringBuilder sb = new StringBuilder("query.is_item_name_any('").append(slot).append("', 0");
            for (int j = i; j < end; j++) {
                sb.append(", '").append(ids.get(j)).append("'");
            }
            sb.append(")");
            chunks.add(sb.toString());
        }
        return chunks.size() == 1 ? chunks.get(0) : ("(" + String.join(" || ", chunks) + ")");
    }

    private static JsonObject condObj(String k, String v) {
        JsonObject o = new JsonObject();
        o.addProperty(k, v);
        return o;
    }

    private static JsonArray strArr(String... vals) {
        JsonArray a = new JsonArray();
        for (String v : vals) a.add(v);
        return a;
    }

    private static JsonArray numArr(double... vals) {
        JsonArray a = new JsonArray();
        for (double v : vals) a.add(v);
        return a;
    }
}
