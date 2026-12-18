package kz.kaizerconverter.dialogue;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import kz.kaizerconverter.util.ReportWriter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Phase 3 — Zero-PC Auto-Converter for {@code LuxDialogues}:
 * <ol>
 *   <li>Scans {@code plugins/LuxDialogues/Dialogues/*.yml} and converts every dialogue into
 *       KaizerCore-native {@code plugins/KaizerCore/dialogues/<id>.yml}.</li>
 *   <li>Extracts custom LuxDialogues textures from {@code plugins/LuxDialogues/Output/assets/luxdialogues/textures/}
 *       (falling back to Pure Java synthesized RPG panels) and builds a complete Bedrock
 *       {@code KaizerDialogue_kzdlg.mcpack} supporting {@code kzdlg|} Hybrid ActionBar + Choice Form
 *       with exact {@code property_bag: { "#kzdlg_raw": "$actionbar_text" }} visibility gating!</li>
 * </ol>
 */
public final class LuxDialogueConverter {

    public record ConvertSummary(int dialoguesConverted, int pagesConverted, int themesPacked, Path mcpackPath, List<Path> yamlFiles) {}

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Pattern BARE_HEX = Pattern.compile("(?<!&)#([0-9a-fA-F]{6})");

    private LuxDialogueConverter() {}

    public static ConvertSummary convert(
            Path luxDir,
            Path kaizerCoreDialoguesDir,
            Path outputDir,
            int patchVersion,
            ReportWriter report
    ) throws IOException {
        Path dlgFolder = resolveCaseInsensitiveDir(luxDir, "Dialogues");
        if (dlgFolder == null || !Files.isDirectory(dlgFolder)) {
            return new ConvertSummary(0, 0, 0, null, List.of());
        }
        Files.createDirectories(kaizerCoreDialoguesDir);
        Files.createDirectories(outputDir);

        Path texRoot = resolveLuxTexturesRoot(luxDir);
        List<Path> ymlSources;
        try (Stream<Path> s = Files.list(dlgFolder)) {
            ymlSources = s.filter(p -> Files.isRegularFile(p)
                    && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".yml"))
                    .sorted()
                    .toList();
        }

        List<Path> writtenYamls = new ArrayList<>();
        Map<String, ThemeImages> themes = new LinkedHashMap<>();
        int totalPages = 0;

        for (Path src : ymlSources) {
            String rawName = src.getFileName().toString();
            String id = sanitizeId(rawName.substring(0, rawName.length() - 4));
            if (id.isEmpty()) continue;

            YamlConfiguration in = YamlConfiguration.loadConfiguration(src.toFile());
            ConfigurationSection pagesSec = in.getConfigurationSection("Pages");
            if (pagesSec == null) pagesSec = in.getConfigurationSection("pages");
            if (pagesSec == null || pagesSec.getKeys(false).isEmpty()) continue;

            String themeName = sanitizeId(in.getString("Images.dialogue-background", id));
            if (themeName.isEmpty()) themeName = id;
            int themeIdx = indexOfOrAdd(themes, themeName, new ThemeImages(
                    themeName,
                    in.getString("Images.dialogue-background", ""),
                    in.getString("Images.answer-background", ""),
                    in.getString("Images.character-background", ""),
                    in.getString("Images.arrow", ""),
                    in.getString("Colors.dialogue-background", "#1b2436"),
                    in.getString("Colors.name", "#f5c542")
            ));

            YamlConfiguration out = new YamlConfiguration();
            out.set("id", id);
            out.set("namespace", "kzdlg");
            out.set("theme", themeName);
            out.set("theme-index", themeIdx);
            out.set("speaker", in.getString("Character.name", prettify(id)));
            out.set("avatar", themeName);
            out.set("bedrock-theme-index", themeIdx);
            out.set("bedrock-avatar-index", themeIdx);

            // Settings
            out.set("settings.typing-speed", Math.max(1, in.getInt("Settings.typing-speed", 1)));
            out.set("settings.range", in.getDouble("Settings.range", 4.0));
            String eff = in.getString("Settings.effect", "Slowness").toLowerCase(Locale.ROOT);
            out.set("settings.effect", eff.contains("freeze") ? "freeze" : (eff.contains("none") ? "none" : "slowness"));
            out.set("settings.answer-numbers", in.getBoolean("Settings.answer-numbers", true));
            out.set("settings.prevent-exit", in.getBoolean("Settings.prevent-exit", false));
            out.set("settings.prevent-skip", in.getBoolean("Settings.prevent-skip", false));
            out.set("settings.character-name", in.getBoolean("Settings.character-name", true));
            out.set("settings.character-image", in.getBoolean("Settings.character-image", true));
            out.set("settings.background-fog", in.getBoolean("Settings.background-fog", true));
            out.set("settings.bedrock-mode", "hybrid");

            // Sounds
            out.set("sounds.typing", convertSound(in.getConfigurationSection("Sounds.typing"), "block.note_block.hat;0.45;1.5"));
            out.set("sounds.selection", convertSound(in.getConfigurationSection("Sounds.selection"), "ui.button.click;0.6;1.3"));
            out.set("sounds.confirm", "entity.experience_orb.pickup;0.7;1.2");

            // Colors
            out.set("colors.name", in.getString("Colors.name", "#ffea9f"));
            out.set("colors.dialogue", in.getString("Colors.dialogue", "#fff5d6"));
            out.set("colors.answer", in.getString("Colors.answer", "#fff5d6"));
            out.set("colors.selected", in.getString("Colors.selected", "#f5c542"));

            // Pages
            for (String pageId : pagesSec.getKeys(false)) {
                ConfigurationSection ps = pagesSec.getConfigurationSection(pageId);
                if (ps == null) continue;
                String base = "pages." + pageId;
                List<String> lines = new ArrayList<>();
                for (String l : ps.getStringList("lines")) lines.add(convertColors(l));
                out.set(base + ".lines", lines);

                String gotoPage = ps.getString("goto", "");
                if (gotoPage != null && !gotoPage.isBlank()) out.set(base + ".goto", gotoPage.trim());

                List<String> preActs = convertActions(ps.getConfigurationSection("pre-actions"));
                if (!preActs.isEmpty()) out.set(base + ".pre-actions", preActs);
                List<String> postActs = convertActions(ps.getConfigurationSection("post-actions"));
                if (!postActs.isEmpty()) out.set(base + ".post-actions", postActs);
                List<String> exitActs = convertActions(ps.getConfigurationSection("exit-actions"));
                if (!exitActs.isEmpty()) out.set(base + ".exit-actions", exitActs);

                ConfigurationSection ansSec = ps.getConfigurationSection("answers");
                if (ansSec != null) {
                    for (String aKey : ansSec.getKeys(false)) {
                        ConfigurationSection as = ansSec.getConfigurationSection(aKey);
                        if (as == null) continue;
                        String ab = base + ".answers." + aKey;
                        out.set(ab + ".text", convertColors(as.getString("text", "Continue")));
                        String aGoto = as.getString("goto", "");
                        if (aGoto != null && !aGoto.isBlank()) out.set(ab + ".goto", aGoto.trim());
                        String cond = as.getString("condition", "");
                        if (cond != null && !cond.isBlank()) out.set(ab + ".condition", cond.trim());
                        List<String> reply = new ArrayList<>();
                        for (String r : as.getStringList("reply")) reply.add(convertColors(r));
                        if (!reply.isEmpty()) out.set(ab + ".reply", reply);
                        if (as.isConfigurationSection("sound")) {
                            out.set(ab + ".sound", convertSound(as.getConfigurationSection("sound"), "ui.button.click;0.6;1.3"));
                        }
                        List<String> aActs = convertActions(as.getConfigurationSection("actions"));
                        if (!aActs.isEmpty()) out.set(ab + ".actions", aActs);
                    }
                }
                totalPages++;
            }

            Path dstYaml = kaizerCoreDialoguesDir.resolve(id + ".yml");
            out.save(dstYaml.toFile());
            writtenYamls.add(dstYaml);
        }

        if (writtenYamls.isEmpty()) {
            return new ConvertSummary(0, 0, 0, null, List.of());
        }

        Path mcpack = outputDir.resolve("KaizerDialogue_kzdlg.mcpack");
        buildBedrockDialoguePack(mcpack, themes, texRoot, patchVersion);

        report.info("LuxDialogues converted: " + writtenYamls.size() + " dialogue(s), " + totalPages
                + " page(s), " + themes.size() + " theme(s) -> " + mcpack.getFileName());
        return new ConvertSummary(writtenYamls.size(), totalPages, themes.size(), mcpack, writtenYamls);
    }

    private record ThemeImages(
            String name, String dlgBg, String ansBg, String charBg, String arrow, String bgHex, String accentHex
    ) {}

    private static void buildBedrockDialoguePack(
            Path outMcpack,
            Map<String, ThemeImages> themes,
            Path texRoot,
            int patchVersion
    ) throws IOException {
        Path tmp = outMcpack.resolveSibling(outMcpack.getFileName() + ".tmp");
        List<ThemeImages> themeList = new ArrayList<>(themes.values());

        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmp))) {
            writeUtf8(zos, "manifest.json", buildManifest(patchVersion));
            writeUtf8(zos, "ui/hud_screen.json", buildHudScreenJson(themeList));
            writeUtf8(zos, "ui/server_form.json", buildServerFormJson(themeList));
            writeBytes(zos, "textures/kzdlg/fog.png", synthFogPng(32, 64));

            for (ThemeImages ti : themeList) {
                int bgColor = parseColor(ti.bgHex(), 0x161D2B);
                int accentColor = parseColor(ti.accentHex(), 0xF5C542);

                byte[] dlgPng = findLuxPng(texRoot, ti.dlgBg());
                if (dlgPng == null) dlgPng = synthPanelPng(240, 68, bgColor, accentColor);
                writeBytes(zos, "textures/kzdlg/" + ti.name() + "/dialogue_bg.png", dlgPng);

                byte[] ansPng = findLuxPng(texRoot, ti.ansBg());
                if (ansPng == null) ansPng = synthPanelPng(180, 22, 0x1E293B, accentColor);
                writeBytes(zos, "textures/kzdlg/" + ti.name() + "/answer_bg.png", ansPng);

                byte[] hovPng = synthPanelPng(180, 22, 0x2B3B55, 0xFDE047);
                writeBytes(zos, "textures/kzdlg/" + ti.name() + "/answer_hover.png", hovPng);

                byte[] namePng = synthPanelPng(100, 16, 0x0F172A, accentColor);
                writeBytes(zos, "textures/kzdlg/" + ti.name() + "/nameplate.png", namePng);

                byte[] charPng = findLuxPng(texRoot, ti.charBg());
                if (charPng == null) charPng = synthPanelPng(48, 48, 0x1E293B, accentColor);
                writeBytes(zos, "textures/kzdlg/avatars/" + ti.name() + ".png", charPng);
            }
        }
        Files.move(tmp, outMcpack, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Generates Bedrock ActionBar HUD overlay for {@code kzdlg|TTfX|aAA|<speaker20>|<body>}
     * using {@code property_bag: { "#kzdlg_raw": "$actionbar_text" }} so it is 100% hidden when idle!
     */
    private static String buildHudScreenJson(List<ThemeImages> themes) {
        JsonObject root = new JsonObject();
        root.addProperty("namespace", "hud");

        JsonObject area = new JsonObject();
        area.add("size", strArr("100%", "100%"));
        root.add("hud_actionbar_text_area", area);

        JsonObject ab = new JsonObject();
        ab.addProperty("type", "panel");
        ab.add("size", strArr("100%", "100%"));
        ab.add("offset", numArr(0, 0));
        ab.addProperty("anchor_from", "center");
        ab.addProperty("anchor_to", "center");
        ab.addProperty("alpha", 1.0);

        JsonArray controls = new JsonArray();

        // Standard vanilla actionbar (hidden whenever $actionbar_text contains kzdlg|)
        JsonObject vanWrap = new JsonObject();
        JsonObject van = new JsonObject();
        van.addProperty("type", "image");
        van.add("size", strArr("100%c + 12px", "100%c + 5px"));
        van.addProperty("anchor_from", "bottom_middle");
        van.addProperty("anchor_to", "bottom_middle");
        van.add("offset", numArr(0, -68));
        van.addProperty("texture", "textures/ui/hud_tip_text_background");
        van.addProperty("alpha", "@hud.anim_actionbar_text_background_alpha_out");
        van.add("property_bag", actionbarBag());
        JsonArray vanBind = new JsonArray();
        vanBind.add(alwaysViewBind("((#kzdlg_raw - 'kzdlg|') = #kzdlg_raw)", "#visible"));
        van.add("bindings", vanBind);

        JsonArray vanKids = new JsonArray();
        JsonObject vanLblWrap = new JsonObject();
        JsonObject vanLbl = new JsonObject();
        vanLbl.addProperty("type", "label");
        vanLbl.addProperty("anchor_from", "center");
        vanLbl.addProperty("anchor_to", "center");
        vanLbl.addProperty("color", "$tool_tip_text");
        vanLbl.addProperty("layer", 31);
        vanLbl.addProperty("text", "$actionbar_text");
        vanLbl.addProperty("localize", false);
        vanLbl.addProperty("alpha", "@hud.anim_actionbar_text_alpha_out");
        vanLblWrap.add("actionbar_message", vanLbl);
        vanKids.add(vanLblWrap);
        van.add("controls", vanKids);
        vanWrap.add("vanilla_actionbar", van);
        controls.add(vanWrap);

        // Reference to kz_dialogue_hud
        JsonObject dlgRef = new JsonObject();
        dlgRef.add("kz_dialogue_hud@hud.kz_dialogue_hud", new JsonObject());
        controls.add(dlgRef);

        ab.add("controls", controls);
        root.add("hud_actionbar_text", ab);

        // Kaizer RPG Dialogue overlay (visible ONLY when $actionbar_text contains kzdlg|)
        JsonObject dlgHud = new JsonObject();
        dlgHud.addProperty("type", "panel");
        dlgHud.add("size", strArr("100%", "100%"));
        dlgHud.addProperty("layer", 40);
        dlgHud.add("property_bag", actionbarBag());
        JsonArray dlgBind = new JsonArray();
        dlgBind.add(alwaysViewBind("(not ((#kzdlg_raw - 'kzdlg|') = #kzdlg_raw))", "#visible"));
        dlgHud.add("bindings", dlgBind);

        JsonArray hudKids = new JsonArray();

        // Optional subtle bottom fog vignette (when f1 or f3 flag is present)
        JsonObject fogW = new JsonObject();
        JsonObject fog = new JsonObject();
        fog.addProperty("type", "image");
        fog.addProperty("texture", "textures/kzdlg/fog");
        fog.addProperty("anchor_from", "bottom_middle");
        fog.addProperty("anchor_to", "bottom_middle");
        fog.add("size", strArr("100%", "55%"));
        fog.addProperty("layer", 1);
        fog.add("property_bag", actionbarBag());
        JsonArray fogB = new JsonArray();
        fogB.add(alwaysViewBind("((not ((#kzdlg_raw - 'f1') = #kzdlg_raw)) or (not ((#kzdlg_raw - 'f3') = #kzdlg_raw)))", "#visible"));
        fog.add("bindings", fogB);
        fogW.add("fog_vignette", fog);
        hudKids.add(fogW);

        // Dialogue box container
        JsonObject boxW = new JsonObject();
        JsonObject box = new JsonObject();
        box.addProperty("type", "panel");
        box.add("size", numArr(280, 74));
        box.addProperty("anchor_from", "bottom_middle");
        box.addProperty("anchor_to", "bottom_middle");
        box.add("offset", numArr(0, -34));
        box.addProperty("layer", 2);

        JsonArray boxKids = new JsonArray();
        for (int i = 0; i < themes.size(); i++) {
            ThemeImages ti = themes.get(i);
            String code = String.format("kzdlg|%02d", i);
            JsonObject bgW = new JsonObject();
            JsonObject bg = new JsonObject();
            bg.addProperty("type", "image");
            bg.add("size", strArr("100%", "100%"));
            bg.addProperty("layer", 2);
            bg.addProperty("texture", "textures/kzdlg/" + ti.name() + "/dialogue_bg");
            bg.add("property_bag", actionbarBag());
            JsonArray b = new JsonArray();
            b.add(alwaysViewBind("(not ((#kzdlg_raw - '" + code + "') = #kzdlg_raw))", "#visible"));
            bg.add("bindings", b);
            bgW.add("bg_" + i, bg);
            boxKids.add(bgW);

            JsonObject avW = new JsonObject();
            JsonObject av = new JsonObject();
            av.addProperty("type", "image");
            av.add("size", numArr(46, 46));
            av.addProperty("anchor_from", "left_middle");
            av.addProperty("anchor_to", "left_middle");
            av.add("offset", numArr(10, 0));
            av.addProperty("layer", 4);
            av.addProperty("texture", "textures/kzdlg/avatars/" + ti.name());
            av.add("property_bag", actionbarBag());
            JsonArray abind = new JsonArray();
            abind.add(alwaysViewBind("(not ((#kzdlg_raw - '|a" + String.format("%02d", i) + "|') = #kzdlg_raw))", "#visible"));
            av.add("bindings", abind);
            avW.add("av_" + i, av);
            boxKids.add(avW);
        }

        // Body text label (slices after the 39-byte header using proper Bedrock '*' slicing!)
        JsonObject bodyW = new JsonObject();
        JsonObject body = new JsonObject();
        body.addProperty("type", "label");
        body.add("size", numArr(204, 54));
        body.addProperty("anchor_from", "top_left");
        body.addProperty("anchor_to", "top_left");
        body.add("offset", numArr(64, 12));
        body.addProperty("layer", 6);
        body.addProperty("localize", false);
        body.addProperty("shadow", true);
        body.addProperty("text", "#kz_body");
        body.add("property_bag", actionbarBag());
        JsonArray bodyB = new JsonArray();
        bodyB.add(alwaysViewBind("(#kzdlg_raw - ('%.39s' * #kzdlg_raw))", "#kz_body"));
        body.add("bindings", bodyB);
        bodyW.add("dlg_body", body);
        boxKids.add(bodyW);

        box.add("controls", boxKids);
        boxW.add("box_root", box);
        hudKids.add(boxW);

        dlgHud.add("controls", hudKids);
        root.add("kz_dialogue_hud", dlgHud);

        return GSON.toJson(root);
    }

    /**
     * Generates {@code ui/server_form.json} wired cleanly into KaizerStudio's shared
     * {@code kz_form_router} + {@code kz_dlg_forms} slot so it coexists with all {@code KaizerUI_*.mcpack} packs.
     */
    private static String buildServerFormJson(List<ThemeImages> themes) {
        ThemeImages first = themes.isEmpty() ? new ThemeImages("default", "", "", "", "", "#161D2B", "#F5C542") : themes.get(0);
        JsonObject root = new JsonObject();
        root.addProperty("namespace", "server_form");

        // Shared router compatible with KaizerUI packs
        JsonObject mainContent = new JsonObject();
        mainContent.addProperty("type", "panel");
        mainContent.add("size", strArr("100%", "100%"));
        JsonArray mainKids = new JsonArray();
        JsonObject facW = new JsonObject();
        JsonObject fac = new JsonObject();
        fac.addProperty("type", "factory");
        JsonObject cids = new JsonObject();
        cids.addProperty("long_form", "@server_form.kz_form_router");
        cids.addProperty("custom_form", "@server_form.custom_form");
        fac.add("control_ids", cids);
        facW.add("server_form_factory", fac);
        mainKids.add(facW);
        mainContent.add("controls", mainKids);
        root.add("main_screen_content", mainContent);

        JsonObject router = new JsonObject();
        router.addProperty("type", "panel");
        router.add("size", strArr("100%", "100%"));
        JsonArray rKids = new JsonArray();

        JsonObject vanW = new JsonObject();
        JsonObject van = new JsonObject();
        van.addProperty("type", "panel");
        van.add("size", strArr("100%", "100%"));
        van.addProperty("visible", false);
        JsonArray vb = new JsonArray();
        vb.add(onceBindingName("#title_text"));
        vb.add(onceViewBind("(((#title_text - 'kz:') = #title_text) and ((#title_text - 'kzdlg|') = #title_text))", "#visible"));
        van.add("bindings", vb);
        JsonArray vKids = new JsonArray();
        JsonObject lf = new JsonObject();
        lf.add("long_form@server_form.long_form", new JsonObject());
        vKids.add(lf);
        van.add("controls", vKids);
        vanW.add("kz_form_vanilla", van);
        rKids.add(vanW);

        // Preserve GUI form slots for coexistence with KaizerUI_*.mcpack
        JsonObject g0 = new JsonObject();
        g0.add("kz_gui_forms@server_form.kz_gui_forms", new JsonObject());
        rKids.add(g0);
        for (int s = 1; s <= 15; s++) {
            JsonObject gs = new JsonObject();
            gs.add("kz_gui_forms_" + s + "@server_form.kz_gui_forms_" + s, new JsonObject());
            rKids.add(gs);
        }
        JsonObject dSlot = new JsonObject();
        dSlot.add("kz_dlg_forms@server_form.kz_dlg_forms", new JsonObject());
        rKids.add(dSlot);
        router.add("controls", rKids);
        root.add("kz_form_router", router);

        // Stub panels for kz_gui_forms..15 (overridden by KaizerUI packs when loaded)
        root.add("kz_gui_forms", emptyPanel());
        for (int s = 1; s <= 15; s++) {
            root.add("kz_gui_forms_" + s, emptyPanel());
        }

        // Dialogue form wrapper
        JsonObject dlgSlot = new JsonObject();
        dlgSlot.addProperty("type", "panel");
        dlgSlot.add("size", strArr("100%", "100%"));
        JsonArray dsKids = new JsonArray();
        JsonObject dfRef = new JsonObject();
        dfRef.add("kz_dialogue_form@server_form.kz_dialogue_form", new JsonObject());
        dsKids.add(dfRef);
        dlgSlot.add("controls", dsKids);
        root.add("kz_dlg_forms", dlgSlot);

        // Actual dialogue choice form (visible ONLY when #title_text contains kzdlg|)
        JsonObject dlgForm = new JsonObject();
        dlgForm.addProperty("type", "panel");
        dlgForm.add("size", strArr("100%", "100%"));
        dlgForm.addProperty("layer", 30);
        dlgForm.addProperty("visible", false);
        JsonArray dfBinds = new JsonArray();
        dfBinds.add(onceBindingName("#title_text"));
        dfBinds.add(onceViewBind("(not ((#title_text - 'kzdlg|') = #title_text))", "#visible"));
        dlgForm.add("bindings", dfBinds);

        JsonArray dfKids = new JsonArray();

        JsonObject boxW = new JsonObject();
        JsonObject box = new JsonObject();
        box.addProperty("type", "panel");
        box.add("size", numArr(300, 140));
        box.addProperty("anchor_from", "bottom_middle");
        box.addProperty("anchor_to", "bottom_middle");
        box.add("offset", numArr(0, -18));
        box.addProperty("layer", 2);

        JsonArray kids = new JsonArray();
        JsonObject bgW = new JsonObject();
        JsonObject bg = new JsonObject();
        bg.addProperty("type", "image");
        bg.add("size", strArr("100%", "100%"));
        bg.addProperty("layer", 1);
        bg.addProperty("texture", "textures/kzdlg/" + first.name() + "/dialogue_bg");
        bgW.add("bg", bg);
        kids.add(bgW);

        JsonObject txtW = new JsonObject();
        JsonObject txt = new JsonObject();
        txt.addProperty("type", "label");
        txt.add("size", numArr(276, 48));
        txt.addProperty("anchor_from", "top_left");
        txt.addProperty("anchor_to", "top_left");
        txt.add("offset", numArr(12, 10));
        txt.addProperty("layer", 4);
        txt.addProperty("text", "#form_text");
        txt.addProperty("localize", false);
        txt.addProperty("shadow", true);
        JsonArray tb = new JsonArray();
        tb.add(bindingName("#form_text"));
        txt.add("bindings", tb);
        txtW.add("body", txt);
        kids.add(txtW);

        JsonObject btnsW = new JsonObject();
        JsonObject btns = new JsonObject();
        btns.addProperty("type", "stack_panel");
        btns.addProperty("orientation", "vertical");
        btns.add("size", numArr(276, 74));
        btns.addProperty("anchor_from", "bottom_middle");
        btns.addProperty("anchor_to", "bottom_middle");
        btns.add("offset", numArr(0, -8));
        btns.addProperty("layer", 5);
        btns.addProperty("collection_name", "form_buttons");
        JsonObject bfac = new JsonObject();
        bfac.addProperty("name", "buttons");
        bfac.addProperty("control_name", "server_form.dynamic_button");
        btns.add("factory", bfac);
        JsonArray bb = new JsonArray();
        bb.add(bindingName("#form_button_length"));
        btns.add("bindings", bb);
        btnsW.add("choices", btns);
        kids.add(btnsW);

        box.add("controls", kids);
        boxW.add("dlg_container", box);
        dfKids.add(boxW);

        dlgForm.add("controls", dfKids);
        root.add("kz_dialogue_form", dlgForm);
        return GSON.toJson(root);
    }

    private static JsonObject actionbarBag() {
        JsonObject bag = new JsonObject();
        bag.addProperty("#kzdlg_raw", "$actionbar_text");
        return bag;
    }

    private static JsonObject emptyPanel() {
        JsonObject p = new JsonObject();
        p.addProperty("type", "panel");
        p.add("size", strArr("100%", "100%"));
        return p;
    }

    private static byte[] findLuxPng(Path texRoot, String imageName) {
        if (texRoot == null || imageName == null || imageName.isBlank()) return null;
        String clean = imageName.trim().toLowerCase(Locale.ROOT);
        if (clean.endsWith(".png")) clean = clean.substring(0, clean.length() - 4);
        try (Stream<Path> s = Files.walk(texRoot)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                String fn = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (fn.equals(clean + ".png") || (fn.contains(clean) && fn.endsWith(".png"))) {
                    return Files.readAllBytes(p);
                }
            }
        } catch (IOException ignored) {}
        return null;
    }

    private static byte[] synthPanelPng(int w, int h, int bgRgb, int borderRgb) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        Color top = new Color((bgRgb >> 16) & 255, (bgRgb >> 8) & 255, bgRgb & 255, 232);
        Color bot = new Color(Math.max(0, top.getRed() - 16), Math.max(0, top.getGreen() - 16), Math.max(0, top.getBlue() - 16), 240);
        g.setPaint(new GradientPaint(0, 0, top, 0, h, bot));
        g.fillRoundRect(1, 1, w - 2, h - 2, 8, 8);
        g.setColor(new Color((borderRgb >> 16) & 255, (borderRgb >> 8) & 255, borderRgb & 255, 220));
        g.drawRoundRect(1, 1, w - 3, h - 3, 8, 8);
        g.dispose();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "PNG", bos);
        return bos.toByteArray();
    }

    private static byte[] synthFogPng(int w, int h) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setPaint(new GradientPaint(0, 0, new Color(0, 0, 0, 0), 0, h, new Color(0, 0, 0, 150)));
        g.fillRect(0, 0, w, h);
        g.dispose();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "PNG", bos);
        return bos.toByteArray();
    }

    private static String buildManifest(int patchVersion) {
        UUID hUuid = UUID.nameUUIDFromBytes("KaizerConverter:Dialogue:Header".getBytes(StandardCharsets.UTF_8));
        UUID mUuid = UUID.nameUUIDFromBytes("KaizerConverter:Dialogue:Module".getBytes(StandardCharsets.UTF_8));
        JsonObject root = new JsonObject();
        root.addProperty("format_version", 2);
        JsonObject hdr = new JsonObject();
        hdr.addProperty("name", "KaizerConverter Dialogues");
        hdr.addProperty("description", "Auto-converted LuxDialogues pack for KaizerCore Bedrock");
        hdr.addProperty("uuid", hUuid.toString());
        hdr.add("version", numArr(1, 0, Math.max(1, patchVersion)));
        hdr.add("min_engine_version", numArr(1, 20, 0));
        root.add("header", hdr);
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("type", "resources");
        mod.addProperty("uuid", mUuid.toString());
        mod.add("version", numArr(1, 0, Math.max(1, patchVersion)));
        mods.add(mod);
        root.add("modules", mods);
        return GSON.toJson(root);
    }

    private static List<String> convertActions(ConfigurationSection sec) {
        List<String> out = new ArrayList<>();
        if (sec == null) return out;
        for (String key : sec.getKeys(false)) {
            List<String> vals = sec.isList(key) ? sec.getStringList(key)
                    : (sec.isString(key) ? List.of(sec.getString(key, "")) : List.of());
            String lo = key.toLowerCase(Locale.ROOT);
            for (String v : vals) {
                if (v == null || v.isBlank()) continue;
                if (lo.contains("console")) out.add("console:" + v.trim());
                else if (lo.contains("player") || lo.contains("command")) out.add("player:" + v.trim());
                else if (lo.contains("message") || lo.contains("chat")) out.add("message:" + convertColors(v.trim()));
                else out.add(v.trim());
            }
        }
        return out;
    }

    private static String convertSound(ConfigurationSection sec, String def) {
        if (sec == null) return def;
        String id = sec.getString("id", "");
        if (id == null || id.isBlank()) return def;
        double vol = sec.getDouble("volume", 1.0);
        double pitch = sec.getDouble("pitch", 1.0);
        return id.trim() + ";" + vol + ";" + pitch;
    }

    private static String convertColors(String s) {
        if (s == null) return "";
        return BARE_HEX.matcher(s).replaceAll("&#$1");
    }

    private static Path resolveLuxTexturesRoot(Path luxDir) {
        Path out = resolveCaseInsensitiveDir(luxDir, "Output");
        if (out == null) return null;
        Path t = out.resolve("assets").resolve("luxdialogues").resolve("textures");
        return Files.isDirectory(t) ? t : null;
    }

    private static Path resolveCaseInsensitiveDir(Path parent, String name) {
        if (parent == null || !Files.isDirectory(parent)) return null;
        Path direct = parent.resolve(name);
        if (Files.isDirectory(direct)) return direct;
        try (Stream<Path> s = Files.list(parent)) {
            return s.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().equalsIgnoreCase(name))
                    .findFirst().orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    private static int indexOfOrAdd(Map<String, ThemeImages> map, String key, ThemeImages val) {
        int i = 0;
        for (String k : map.keySet()) {
            if (k.equals(key)) return i;
            i++;
        }
        map.put(key, val);
        return i;
    }

    private static int parseColor(String hex, int fallback) {
        if (hex == null) return fallback;
        String s = hex.trim().replace("#", "");
        if (s.length() != 6) return fallback;
        try { return Integer.parseInt(s, 16); } catch (NumberFormatException e) { return fallback; }
    }

    private static String sanitizeId(String s) {
        if (s == null) return "";
        return s.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_").replaceAll("^_+|_+$", "");
    }

    private static String prettify(String s) {
        String[] parts = s.split("_");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
        }
        return sb.isEmpty() ? "NPC" : sb.toString();
    }

    private static JsonObject bindingName(String name) {
        JsonObject o = new JsonObject();
        o.addProperty("binding_name", name);
        return o;
    }

    private static JsonObject onceBindingName(String name) {
        JsonObject o = new JsonObject();
        o.addProperty("binding_name", name);
        o.addProperty("binding_condition", "once");
        return o;
    }

    private static JsonObject alwaysViewBind(String src, String dst) {
        JsonObject o = new JsonObject();
        o.addProperty("binding_type", "view");
        o.addProperty("binding_condition", "always");
        o.addProperty("source_property_name", src);
        o.addProperty("target_property_name", dst);
        return o;
    }

    private static JsonObject onceViewBind(String src, String dst) {
        JsonObject o = new JsonObject();
        o.addProperty("binding_type", "view");
        o.addProperty("source_property_name", src);
        o.addProperty("target_property_name", dst);
        o.addProperty("binding_condition", "once");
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

    private static void writeUtf8(ZipOutputStream zos, String name, String s) throws IOException {
        writeBytes(zos, name, s.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytes(ZipOutputStream zos, String name, byte[] b) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(b);
        zos.closeEntry();
    }
}
