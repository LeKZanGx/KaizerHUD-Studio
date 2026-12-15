package kz.kaizerconverter;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import kz.kaizerconverter.dialogue.LuxDialogueConverter;
import kz.kaizerconverter.hud.BetterHudConverter;
import kz.kaizerconverter.j2b.ConfigItemReader;
import kz.kaizerconverter.j2b.J2BPackBuilder;
import kz.kaizerconverter.j2b.ServerItemInspector;
import kz.kaizerconverter.pack.PackAssetSource;
import kz.kaizerconverter.render.IconPackBuilder;
import kz.kaizerconverter.render.PureJavaIconRenderer;
import kz.kaizerconverter.scan.HashCache;
import kz.kaizerconverter.scan.SourceScanner;
import kz.kaizerconverter.util.ReportWriter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

final class KaizerConverterHeadlessTest {

    @Test
    void autoScannerAndSha256CacheWorkDeterministically(@TempDir Path temp) throws Exception {
        Path plugins = temp.resolve("plugins");
        Path input = plugins.resolve("KaizerConverter").resolve("input");
        Files.createDirectories(input);

        // Mock CraftEngine generated zip, BetterModel .bbmodel, LuxDialogues, BetterHud
        Path ceZip = plugins.resolve("CraftEngine").resolve("generated").resolve("resource_pack.zip");
        Files.createDirectories(ceZip.getParent());
        createSamplePackZip(ceZip);

        Path bm = plugins.resolve("BetterModel").resolve("models").resolve("boss.bbmodel");
        Files.createDirectories(bm.getParent());
        Files.writeString(bm, "{\"name\":\"boss\"}", StandardCharsets.UTF_8);

        Files.createDirectories(plugins.resolve("LuxDialogues").resolve("dialogues"));
        Files.createDirectories(plugins.resolve("BetterHud").resolve("huds"));

        SourceScanner scanner = new SourceScanner(plugins, input, List.of());
        SourceScanner.ScanResult r1 = scanner.scan();
        assertTrue(r1.hasResourcePacks());
        assertEquals(1, r1.resourcePacks().size());
        assertEquals("CraftEngine", r1.resourcePacks().get(0).sourceName());
        assertTrue(r1.hasModels());
        assertEquals(1, r1.bbmodelCount());
        assertTrue(r1.hasLuxDialogues());
        assertTrue(r1.hasBetterHud());

        HashCache cache = new HashCache(temp.resolve("cache.json"));
        Path fakeOut = temp.resolve("out.mcpack");
        Files.writeString(fakeOut, "zip", StandardCharsets.UTF_8);
        cache.record("icons", r1.moduleHashes().get("icons"), 3, "out.mcpack");

        HashCache reloaded = new HashCache(temp.resolve("cache.json"));
        reloaded.load();
        assertTrue(reloaded.isUpToDate("icons", r1.moduleHashes().get("icons"), fakeOut));

        // Mutating the zip invalidates SHA-256 cache
        Files.writeString(ceZip, "changed-bytes", StandardCharsets.UTF_8);
        SourceScanner.ScanResult r2 = scanner.scan();
        assertFalse(reloaded.isUpToDate("icons", r2.moduleHashes().get("icons"), fakeOut));
    }

    @Test
    void headlessPureJavaRendererHandles2D3DAnimatedAndLegacyOverrides(@TempDir Path temp) throws Exception {
        Path packZip = temp.resolve("sample_pack.zip");
        createSamplePackZip(packZip);

        try (PackAssetSource source = new PackAssetSource()) {
            source.addZip(packZip);
            PureJavaIconRenderer renderer = new PureJavaIconRenderer(source, 32);

            // 1. 2D animated strip item
            Optional<PureJavaIconRenderer.RenderResult> flat = renderer.renderClientItem("kaizer:ruby_blade");
            assertTrue(flat.isPresent(), "2D animated item should render");
            assertFalse(flat.get().is3D());
            assertTrue(countOpaquePixels(flat.get().image()) > 100);

            // 2. 3D custom cuboid model with rotation + gui transform
            Optional<PureJavaIconRenderer.RenderResult> model3d = renderer.renderClientItem("kaizer:crown_3d");
            assertTrue(model3d.isPresent(), "3D cuboid item should render");
            assertTrue(model3d.get().is3D());
            assertTrue(countOpaquePixels(model3d.get().image()) > 100);

            // 3. Synthetic cube_all block model without vanilla parent present
            Optional<PureJavaIconRenderer.RenderResult> block3d = renderer.renderClientItem("kaizer:neon_block");
            assertTrue(block3d.isPresent(), "Custom block inheriting block/cube_all should render in 3D");
            assertTrue(block3d.get().is3D());
            assertTrue(countOpaquePixels(block3d.get().image()) > 150);

            // 4. Full IconPackBuilder streaming to .mcpack (including legacy CMD override)
            Path outMcpack = temp.resolve("KaizerConverter_icons.mcpack");
            ReportWriter report = new ReportWriter("Unit Test");
            IconPackBuilder.BuildSummary sum = new IconPackBuilder(source, 32).build(outMcpack, 1, report);

            assertEquals(6, sum.mappingsCount(), "Should map 5 client items + 1 legacy CMD override");
            assertTrue(sum.rendered3D() >= 2);
            assertTrue(sum.rendered2D() >= 1);
            assertTrue(Files.isRegularFile(outMcpack));

            try (ZipFile zf = new ZipFile(outMcpack.toFile())) {
                assertNotNull(zf.getEntry("manifest.json"));
                assertNotNull(zf.getEntry("textures/item_texture.json"));
                assertOnlyRootManifest(zf);
                ZipEntry im = zf.getEntry("kaizer_icon_index.json");
                assertNotNull(im);
                JsonObject manifest = JsonParser.parseString(
                        new String(zf.getInputStream(im).readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                assertTrue(manifest.getAsJsonObject("item_models").has("kaizer:ruby_blade"));
                assertTrue(manifest.getAsJsonObject("item_models").has("kaizer:crown_3d"));
                assertTrue(manifest.getAsJsonObject("item_models").has("kaizer:neon_block"));
                assertTrue(manifest.getAsJsonObject("custom_model_data").has("minecraft:paper|1001"));

                // Verify every PNG starts with valid PNG signature
                var en = zf.entries();
                int pngs = 0;
                while (en.hasMoreElements()) {
                    ZipEntry ze = en.nextElement();
                    if (!ze.getName().endsWith(".png")) continue;
                    byte[] b = zf.getInputStream(ze).readAllBytes();
                    assertTrue(b.length > 32);
                    assertEquals((byte) 0x89, b[0]);
                    assertEquals((byte) 0x50, b[1]);
                    assertEquals((byte) 0x4E, b[2]);
                    assertEquals((byte) 0x47, b[3]);
                    pngs++;
                }
                assertTrue(pngs >= 3);
            }
        }
    }

    @Test
    void phase2J2BAndBbModelConverterProduceValidBedrockPackAndGeyserMappings(@TempDir Path temp) throws Exception {
        Path packZip = temp.resolve("sample_pack.zip");
        createSamplePackZip(packZip);

        // Create a mock .bbmodel with embedded PNG texture, 1 bone, 1 cube, 1 animation
        Path modelsDir = temp.resolve("bbmodels");
        Files.createDirectories(modelsDir);
        String b64 = java.util.Base64.getEncoder().encodeToString(makeSolidPng(16, 16, new Color(180, 90, 255)));
        String bbJson = "{"
                + "\"resolution\":{\"width\":16,\"height\":16},"
                + "\"textures\":[{\"source\":\"data:image/png;base64," + b64 + "\"}],"
                + "\"elements\":[{\"type\":\"cube\",\"uuid\":\"c1\",\"from\":[-4,0,-4],\"to\":[4,8,4],"
                + "\"faces\":{\"north\":{\"uv\":[0,0,8,8],\"texture\":0},\"south\":{\"uv\":[0,0,8,8],\"texture\":0},"
                + "\"up\":{\"uv\":[0,0,8,8],\"texture\":0}}}],"
                + "\"outliner\":[{\"uuid\":\"g1\",\"name\":\"head\",\"origin\":[0,4,0],\"children\":[\"c1\"]}],"
                + "\"animations\":[{\"name\":\"idle\",\"loop\":\"loop\",\"length\":1.0,"
                + "\"animators\":{\"g1\":{\"type\":\"bone\",\"name\":\"head\",\"keyframes\":[{\"channel\":\"rotation\",\"time\":0.0,\"data_points\":[{\"x\":0,\"y\":15,\"z\":0}]}]}}}]"
                + "}";
        Files.writeString(modelsDir.resolve("void_boss.bbmodel"), bbJson, StandardCharsets.UTF_8);

        List<ServerItemInspector.InspectedItem> live = List.of(
                new ServerItemInspector.InspectedItem("CraftEngine", "kaizer:crown_3d", "minecraft:elytra",
                        "kaizer:crown_3d", null, "Crown Wings", "chest", null, true)
        );

        Path outDir = temp.resolve("out");
        ReportWriter report = new ReportWriter("Phase 2 Test");
        try (PackAssetSource src = new PackAssetSource()) {
            src.addZip(packZip);
            J2BPackBuilder.BuildSummary sum = new J2BPackBuilder(src, 32).build(outDir, 1, live, List.of(modelsDir), report);

            assertEquals(2, sum.elytras());
            assertEquals(1, sum.bbmodels());
            assertTrue(sum.items2D() + sum.items3D() >= 2);
            assertTrue(Files.isRegularFile(sum.mcpackPath()));
            assertTrue(Files.isRegularFile(sum.itemMappingsPath()));
            assertTrue(Files.isRegularFile(sum.blockMappingsPath()));

            // Verify Geyser v2 item mappings parse cleanly
            JsonObject im = JsonParser.parseString(Files.readString(sum.itemMappingsPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            assertEquals(2, im.get("format_version").getAsInt());
            assertTrue(im.getAsJsonObject("items").size() >= 1);

            // Verify kaizerj2b.mcpack contains elytras, bbmodel manifest, display bridge, shulker rc
            try (ZipFile zf = new ZipFile(sum.mcpackPath().toFile())) {
                assertNotNull(zf.getEntry("manifest.json"));
                assertNotNull(zf.getEntry("kaizer_elytras.json"));
                assertOnlyRootManifest(zf);
                assertNotNull(zf.getEntry("attachables/elytra.json"));
                assertNotNull(zf.getEntry("render_controllers/kaizer_elytra.render_controllers.json"));
                assertNotNull(zf.getEntry("kaizer_models.json"));
                assertNotNull(zf.getEntry("entity/kaizer_item_display.entity.json"));
                assertNotNull(zf.getEntry("animations/kaizer_item_display.animation.json"));
                assertNotNull(zf.getEntry("models/entity/kaizer_item_display.geo.json"));
                assertNotNull(zf.getEntry("render_controllers/kaizer_item_display.render_controllers.json"));
                assertNotNull(zf.getEntry("render_controllers/shulker.render_controllers.json"));
                assertNotNull(zf.getEntry("textures/entity/kaizer_empty.png"));
                assertNotNull(zf.getEntry("ui/ui_common.json"));
                assertNotNull(zf.getEntry("bedrockhex.json"));
                assertNotNull(zf.getEntry("font/glyph_14.png"));
                assertNotNull(zf.getEntry("entity/player.entity.json"));
                assertNotNull(zf.getEntry("animations/player.first_person.animation.json"));
                assertNotNull(zf.getEntry("animation_controllers/player.animation_controllers.json"));
                assertNotNull(zf.getEntry("models/entity/kz_spear_2d.geo.json"));
                assertNotNull(zf.getEntry("render_controllers/kz_spear_2d.render_controllers.json"));
                assertNotNull(zf.getEntry("animations/kz_spear_2d.held.json"));
                assertNotNull(zf.getEntry("animations/kz_spear_2d.player.json"));
                // Verify VanillaBlockTemplates covers anvil, trapdoor, door, stairs, terracotta, cactus
                java.util.Map<String, String> sampleTex = java.util.Map.of("body", "a", "top", "b", "bottom", "c", "side", "d", "texture", "e", "pattern", "f");
                assertNotNull(kz.kaizerconverter.j2b.VanillaBlockTemplates.synthesize("block/anvil", sampleTex, false));
                assertNotNull(kz.kaizerconverter.j2b.VanillaBlockTemplates.synthesize("block/template_orientable_trapdoor_bottom", sampleTex, false));
                assertNotNull(kz.kaizerconverter.j2b.VanillaBlockTemplates.synthesize("block/door_bottom_left", sampleTex, false));
                assertNotNull(kz.kaizerconverter.j2b.VanillaBlockTemplates.synthesize("block/stairs", sampleTex, false));
                assertNotNull(kz.kaizerconverter.j2b.VanillaBlockTemplates.synthesize("block/template_glazed_terracotta", sampleTex, true));
                assertNotNull(kz.kaizerconverter.j2b.VanillaBlockTemplates.synthesize("block/cactus", sampleTex, true));
                // Verify 2D spear & Elytra Geyser v2 item mappings
                JsonObject itemMap = JsonParser.parseString(Files.readString(sum.itemMappingsPath(), StandardCharsets.UTF_8)).getAsJsonObject();
                JsonObject itemsObj = itemMap.getAsJsonObject("items");
                assertTrue(itemsObj.has("minecraft:netherite_spear"), "Expected custom 2D spear mapping");
                JsonObject spEntry = itemsObj.getAsJsonArray("minecraft:netherite_spear").get(0).getAsJsonObject();
                assertTrue(spEntry.has("components") && spEntry.getAsJsonObject("components").has("minecraft:consumable"));
                assertTrue(spEntry.getAsJsonObject("bedrock_options").getAsJsonArray("tags").toString().contains("kaizer:spear_2d"));
                assertTrue(itemsObj.has("minecraft:elytra"), "Expected custom Elytra mapping for /ce & chest icons");
                JsonObject km = JsonParser.parseString(
                        new String(zf.getInputStream(zf.getEntry("kaizer_models.json")).readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                assertTrue(km.getAsJsonObject("models").has("void_boss"));
                assertTrue(km.getAsJsonObject("models").getAsJsonObject("void_boss").get("hasHead").getAsBoolean());
            }
        }
    }

    @Test
    void phase3And4LuxDialoguesAndBetterHudConvertCleanly(@TempDir Path temp) throws Exception {
        // Phase 3: Mock LuxDialogues
        Path lux = temp.resolve("LuxDialogues");
        Path dlgs = lux.resolve("Dialogues");
        Files.createDirectories(dlgs);
        Files.writeString(dlgs.resolve("king_test.yml"),
                "Settings:\n  typing-speed: 1\n  range: 4\n  effect: Freeze\n"
                        + "Character:\n  name: King Test\n"
                        + "Images:\n  dialogue-background: kingdom-dlg\n"
                        + "Colors:\n  name: '#f2e399'\n  dialogue: '#ffffff'\n"
                        + "Pages:\n  '1':\n    lines:\n      - '#f2e399Welcome hero!'\n"
                        + "    answers:\n      '1':\n        text: 'Accept'\n        reply:\n          - 'Good luck!'\n",
                StandardCharsets.UTF_8);

        Path kcDlgOut = temp.resolve("kc_dialogues");
        Path outDir = temp.resolve("out");
        ReportWriter report = new ReportWriter("Phase 3 & 4 Test");
        LuxDialogueConverter.ConvertSummary dSum = LuxDialogueConverter.convert(lux, kcDlgOut, outDir, 1, report);
        assertEquals(1, dSum.dialoguesConverted());
        assertEquals(1, dSum.pagesConverted());
        assertTrue(Files.isRegularFile(kcDlgOut.resolve("king_test.yml")));
        assertNotNull(dSum.mcpackPath());
        assertTrue(Files.isRegularFile(dSum.mcpackPath()));
        try (ZipFile zf = new ZipFile(dSum.mcpackPath().toFile())) {
            assertNotNull(zf.getEntry("ui/hud_screen.json"));
            assertNotNull(zf.getEntry("ui/server_form.json"));
            String dlgHud = new String(zf.getInputStream(zf.getEntry("ui/hud_screen.json")).readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(dlgHud.contains("\"#kzdlg_raw\": \"$actionbar_text\""));
            assertTrue(dlgHud.contains("'%.39s' * #kzdlg_raw"));
            String dlgForm = new String(zf.getInputStream(zf.getEntry("ui/server_form.json")).readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(dlgForm.contains("kz_form_router"));
            assertTrue(dlgForm.contains("kz_dlg_forms"));
        }

        // Phase 4: Mock BetterHud
        Path bh = temp.resolve("BetterHud");
        Files.createDirectories(bh.resolve("huds"));
        Files.createDirectories(bh.resolve("layouts"));
        Files.createDirectories(bh.resolve("images"));
        Files.createDirectories(bh.resolve("assets"));
        Files.write(bh.resolve("assets").resolve("hp_bar.png"), makeSolidPng(64, 8, new Color(220, 40, 40)));
        Files.write(bh.resolve("assets").resolve("frame.png"), makeSolidPng(96, 20, new Color(30, 40, 60)));
        Files.writeString(bh.resolve("images").resolve("my.yml"),
                "my_frame:\n  type: single\n  file: frame.png\n"
                        + "my_hp:\n  type: listener\n  file: hp_bar.png\n  split: 64\n  split-type: left\n  setting:\n    listener:\n      class: health\n",
                StandardCharsets.UTF_8);
        Files.writeString(bh.resolve("layouts").resolve("my.yml"),
                "my_bottom:\n  images:\n    1:\n      name: my_frame\n      x: 0\n      y: -20\n    2:\n      name: my_hp\n      x: 4\n      y: -16\n"
                        + "  texts:\n    1:\n      pattern: '[papi:vault_eco_balance_formatted]'\n      x: 8\n      y: -30\n",
                StandardCharsets.UTF_8);
        Files.writeString(bh.resolve("huds").resolve("my.yml"),
                "my_hud:\n  layouts:\n    1:\n      name: my_bottom\n      x: 50\n      y: 100\n",
                StandardCharsets.UTF_8);

        Path kcHudOut = temp.resolve("kc_hud");
        BetterHudConverter.ConvertSummary hSum = BetterHudConverter.convert(bh, kcHudOut, outDir, 1, report);
        assertEquals(1, hSum.layoutsConverted());
        assertEquals(2, hSum.imagesConverted());
        assertEquals(1, hSum.barsConverted());
        assertEquals(1, hSum.textSlots());
        assertTrue(Files.isRegularFile(hSum.hudYamlPath()));
        String hudYml = Files.readString(hSum.hudYamlPath(), StandardCharsets.UTF_8);
        assertTrue(hudYml.contains("stats:"));
        assertTrue(hudYml.contains("custom_status:"));
        assertTrue(hudYml.contains("%kaizerbar_currenthp%"));
        assertTrue(Files.isRegularFile(hSum.mcpackPath()));
        try (ZipFile zf = new ZipFile(hSum.mcpackPath().toFile())) {
            assertNotNull(zf.getEntry("manifest.json"));
            assertNotNull(zf.getEntry("ui/hud_screen.json"));
            assertNotNull(zf.getEntry("textures/hotbar/fill_kh/horizontal/16/16.png"));
            assertNotNull(zf.getEntry("textures/ui/xpbarempty.png"));
            assertNotNull(zf.getEntry("textures/ui/elipses.png"));
            assertNotNull(zf.getEntry("textures/ui/elipses1.png"));
            String hudUi = new String(zf.getInputStream(zf.getEntry("ui/hud_screen.json")).readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(hudUi.contains("\"kz_hud_store\""));
            assertTrue(hudUi.contains("\"kz_inventory_button\""));
            assertTrue(hudUi.contains("'%.54s' * #kz_s"));
            assertTrue(hudUi.contains("kh16&"));
        }
    }

    @Test
    void universalHudConverterHandlesCustomRpgBarsVerticalBarsMythicHudAndHappyHud(@TempDir Path temp) throws Exception {
        ReportWriter report = new ReportWriter("Universal HUD Test");

        // 1. BetterHud with custom RPG placeholder bar + MMOCore mana + vertical bar + scale + numeric condition
        Path bh = temp.resolve("BetterHud_RPG");
        Files.createDirectories(bh.resolve("huds"));
        Files.createDirectories(bh.resolve("layouts"));
        Files.createDirectories(bh.resolve("images"));
        Files.createDirectories(bh.resolve("assets"));
        Files.write(bh.resolve("assets").resolve("mana.png"), makeSolidPng(64, 8, new Color(50, 140, 255)));
        Files.write(bh.resolve("assets").resolve("mmo_exp.png"), makeSolidPng(10, 48, new Color(180, 90, 255)));
        Files.writeString(bh.resolve("images").resolve("rpg.yml"),
                "mana_bar:\n  type: listener\n  file: mana.png\n  split-type: left\n  setting:\n    listener:\n      class: mmocore_mana\n"
                        + "mmo_exp:\n  type: listener\n  file: mmo_exp.png\n  split-type: bottom\n  setting:\n    listener:\n      class: placeholder\n      value: '(number)papi:mmocore_experience'\n      max: '(number)papi:mmocore_next_level'\n",
                StandardCharsets.UTF_8);
        Files.writeString(bh.resolve("layouts").resolve("rpg.yml"),
                "rpg_layout:\n  images:\n    1:\n      name: mana_bar\n      x: 10\n      y: -24\n      scale: 0.5\n      conditions:\n        1:\n          first: 'papi:mmocore_level'\n          operation: '>='\n          second: '1'\n    2:\n      name: mmo_exp\n      x: -40\n      y: -60\n  texts:\n    1:\n      pattern: '<#55ffff>[papi:mmocore_mana]'\n      x: 12\n      y: -34\n",
                StandardCharsets.UTF_8);
        Files.writeString(bh.resolve("huds").resolve("rpg.yml"),
                "rpg_hud:\n  layouts:\n    1:\n      name: rpg_layout\n      x: 50\n      y: 100\n",
                StandardCharsets.UTF_8);

        BetterHudConverter.ConvertSummary bhSum = BetterHudConverter.convert(
                bh, temp.resolve("kc_bh"), temp.resolve("out_bh"), 1, report);
        assertEquals(2, bhSum.barsConverted());
        String bhYml = Files.readString(bhSum.hudYamlPath(), StandardCharsets.UTF_8);
        assertTrue(bhYml.contains("bars-length: 46"), "5 vanilla (30) + 2 custom RPG bars (16) = 46 bytes");
        assertTrue(bhYml.contains("custom_bar_c1:"));
        assertTrue(bhYml.contains("%mmocore_mana%"));
        assertTrue(bhYml.contains("%mmocore_experience%"));
        assertTrue(bhYml.contains("operator: \">=\""));
        try (ZipFile zf = new ZipFile(bhSum.mcpackPath().toFile())) {
            assertNotNull(zf.getEntry("textures/hotbar/fill_c1/horizontal/16/16.png"));
            assertNotNull(zf.getEntry("textures/hotbar/fill_c2/horizontal/16/16.png"));
            String ui = new String(zf.getInputStream(zf.getEntry("ui/hud_screen.json")).readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(ui.contains("c116&"));
            assertTrue(ui.contains("c216&"));
            assertTrue(ui.contains("'%.70s' * #kz_s"), "Slot 1 starts at 46 and ends at 70");
        }

        // 2. MythicHUD / HappyHUD with listeners/*.yml + flipbook bar strip + text layer
        Path mh = temp.resolve("MythicHUD_Test");
        Files.createDirectories(mh.resolve("layouts"));
        Files.createDirectories(mh.resolve("hud_assets"));
        Files.createDirectories(mh.resolve("listeners"));
        Files.createDirectories(mh.resolve("textures").resolve("assets").resolve("demo"));
        Files.write(mh.resolve("textures/assets/demo/bg.png"), makeSolidPng(80, 20, new Color(25, 25, 40)));
        Files.write(mh.resolve("textures/assets/demo/mana_flip.png"), makeSolidPng(64, 80, new Color(40, 160, 255))); // 10 frames x 8px
        Files.writeString(mh.resolve("listeners/custom.yml"),
                "mana:\n  value: '%mmocore_mana%'\n  max: '%mmocore_stat_max_mana%'\n", StandardCharsets.UTF_8);
        Files.writeString(mh.resolve("hud_assets/demo.yml"),
                "demo_hud:\n  layers:\n    mana_text:\n      text: '<aqua>%mmocore_mana%'\n      offset:\n        x: 10\n        y: 12\n    mana_fill:\n      texture:\n        path: assets/demo/mana_flip.png\n      offset:\n        x: 4\n        y: 4\n      function:\n        listener: mana\n        increment: 10\n        orientation: horizontal\n    bg:\n      texture:\n        path: assets/demo/bg.png\n      offset:\n        x: 0\n        y: 0\n",
                StandardCharsets.UTF_8);
        Files.writeString(mh.resolve("layouts/main.yml"),
                "main_layout:\n  elements:\n    mana_box:\n      asset: 'demo_hud'\n      align: left\n      position:\n        x: 50.0\n        y: 0.0\n      offset:\n        x: -90\n        y: 30\n",
                StandardCharsets.UTF_8);

        BetterHudConverter.ConvertSummary mhSum = BetterHudConverter.convert(
                mh, temp.resolve("kc_mh"), temp.resolve("out_mh"), 1, report);
        assertEquals(1, mhSum.layoutsConverted());
        assertEquals(2, mhSum.imagesConverted());
        assertEquals(1, mhSum.barsConverted());
        assertEquals(1, mhSum.textSlots());
        assertTrue(Files.readString(mhSum.hudYamlPath(), StandardCharsets.UTF_8).contains("%mmocore_mana%"));
        try (ZipFile zf = new ZipFile(mhSum.mcpackPath().toFile())) {
            assertNotNull(zf.getEntry("textures/hotbar/fill_c1/horizontal/16/16.png"));
            assertNotNull(zf.getEntry("ui/hud_screen.json"));
        }
    }

    private static void createSamplePackZip(Path zipPath) throws Exception {
        byte[] animTex = makeSolidPng(16, 48, new Color(220, 40, 80)); // 3-frame vertical animated strip
        byte[] goldTex = makeSolidPng(16, 16, new Color(245, 197, 66));
        byte[] cyanTex = makeSolidPng(16, 16, new Color(56, 189, 248));

        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipPath))) {
            putBytes(zos, "assets/kaizer/textures/item/ruby_blade.png", animTex);
            putBytes(zos, "assets/kaizer/textures/item/crown.png", goldTex);
            putBytes(zos, "assets/kaizer/textures/block/neon.png", cyanTex);

            // 1.21.4+ client items
            putStr(zos, "assets/kaizer/items/ruby_blade.json",
                    "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"kaizer:item/ruby_blade\"}}");
            putStr(zos, "assets/kaizer/items/crown_3d.json",
                    "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"kaizer:item/crown_3d\"}}");
            putStr(zos, "assets/kaizer/items/neon_block.json",
                    "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"kaizer:block/neon_block\"}}");
            putStr(zos, "assets/kaizer/items/solar_spear.json",
                    "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"kaizer:item/solar_spear\"}}");
            putStr(zos, "assets/kaizer/items/star_elytra.json",
                    "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"kaizer:item/star_elytra\"}}");

            // Models
            putStr(zos, "assets/kaizer/models/item/ruby_blade.json",
                    "{\"parent\":\"minecraft:item/handheld\",\"textures\":{\"layer0\":\"kaizer:item/ruby_blade\"}}");
            putStr(zos, "assets/kaizer/models/item/solar_spear.json",
                    "{\"parent\":\"minecraft:item/handheld\",\"textures\":{\"layer0\":\"kaizer:item/crown\"}}");
            putStr(zos, "assets/kaizer/models/item/star_elytra.json",
                    "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"kaizer:item/crown\"}}");
            putStr(zos, "assets/kaizer/models/item/crown_3d.json",
                    "{\"textures\":{\"0\":\"kaizer:item/crown\"},"
                            + "\"elements\":[{\"from\":[2,0,2],\"to\":[14,8,14],"
                            + "\"rotation\":{\"origin\":[8,4,8],\"axis\":\"y\",\"angle\":22.5},"
                            + "\"faces\":{\"north\":{\"texture\":\"#0\"},\"south\":{\"texture\":\"#0\"},"
                            + "\"east\":{\"texture\":\"#0\"},\"west\":{\"texture\":\"#0\"},\"up\":{\"texture\":\"#0\"}}}],"
                            + "\"display\":{\"gui\":{\"rotation\":[30,45,0],\"translation\":[0,0,0],\"scale\":[0.8,0.8,0.8]}}}");
            putStr(zos, "assets/kaizer/models/block/neon_block.json",
                    "{\"parent\":\"minecraft:block/cube_all\",\"textures\":{\"all\":\"kaizer:block/neon\"}}");

            // Legacy override
            putStr(zos, "assets/minecraft/models/item/paper.json",
                    "{\"parent\":\"minecraft:item/generated\",\"overrides\":[{\"predicate\":{\"custom_model_data\":1001},\"model\":\"kaizer:item/ruby_blade\"}]}");
        }
    }

    @Test
    void bedrockHexOklabPaletteMatchesStudioQuality(@TempDir Path temp) throws Exception {
        java.util.Map<String, byte[]> zipFiles = new java.util.LinkedHashMap<>();
        Path kcDir = temp.resolve("KaizerCore");
        Files.createDirectories(kcDir);
        long t0 = System.currentTimeMillis();
        kz.kaizerconverter.j2b.BedrockHexGenerator.HexResult res =
                kz.kaizerconverter.j2b.BedrockHexGenerator.generate(null, zipFiles, kcDir, new ReportWriter("HexTest"));
        long elapsed = System.currentTimeMillis() - t0;
        System.out.println("BedrockHex OKLab generated in " + elapsed + " ms: bases=" + res.baseColors() + ", sheets=" + res.sheetsAdded());
        assertTrue(res.baseColors() >= 69, "Should allocate >=69 bright-shell base colors (was " + res.baseColors() + ")");
        assertTrue(res.sheetsAdded() >= 30);
        assertNotNull(res.manifestPath());
        JsonObject manifest = JsonParser.parseString(Files.readString(res.manifestPath(), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("oklab", manifest.get("colorSpace").getAsString());
        assertTrue(manifest.get("uniqueShades").getAsInt() >= 1000);
        var bases = manifest.getAsJsonArray("baseColors");
        assertEquals("#FFFFFF", bases.get(0).getAsString());
        // Must NOT be the old crude HSV Ring-1 sequence (#FFFFFF, #FF0000, #FF4000, #FF8000...)
        assertNotEquals("#FF0000", bases.get(1).getAsString());
        assertNotEquals("#FF4000", bases.get(2).getAsString());
        // Verify first 12 bases cover diverse hues (reds, blues, cyans, yellows, pastels) for symbols tier
        boolean hasBlue = false, hasWarm = false, hasPastel = false;
        for (int i = 1; i < Math.min(12, bases.size()); i++) {
            int rgb = Integer.parseInt(bases.get(i).getAsString().substring(1), 16);
            int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
            if (b >= 200 && r < 160) hasBlue = true;
            if (r >= 200 && b < 160) hasWarm = true;
            if (Math.min(r, Math.min(g, b)) >= 85) hasPastel = true;
        }
        assertTrue(hasBlue && hasWarm && hasPastel, "First 12 OKLab bases must cover warm, blue, and pastel shades");
    }

    @Test
    void itemsAdderOverlaysAndAtlasAliasesConvertCleanly(@TempDir Path temp) throws Exception {
        Path iaZip = temp.resolve("ia_generated.zip");
        byte[] png = makeSolidPng(16, 16, new Color(80, 210, 255));
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(iaZip))) {
            putStr(zos, "pack.mcmeta",
                    "{\"pack\":{\"pack_format\":46},\"overlays\":{\"entries\":[{\"directory\":\"ia_overlay_1_21_6_plus\",\"min_format\":63,\"max_format\":9999}]}}");
            putStr(zos, "assets/minecraft/atlases/blocks.json",
                    "{\"sources\":[{\"type\":\"single\",\"resource\":\"test_ia:sword\",\"sprite\":\"ia:641\"}]}");
            putBytes(zos, "assets/test_ia/textures/sword.png", png);
            putStr(zos, "assets/test_ia/models/sword.json",
                    "{\"textures\":{\"0\":\"ia:641\"},\"elements\":[{\"from\":[6,0,6],\"to\":[10,16,10],\"faces\":{\"north\":{\"uv\":[0,0,16,16],\"texture\":\"#0\"}}}]}");
            putStr(zos, "ia_overlay_1_21_6_plus/assets/minecraft/items/netherite_sword.json",
                    "{\"model\":{\"type\":\"range_dispatch\",\"property\":\"custom_model_data\",\"entries\":[{\"threshold\":10000,\"model\":{\"type\":\"model\",\"model\":\"test_ia:sword\"}}]}}");
        }
        try (PackAssetSource assets = new PackAssetSource()) {
            assets.addZip(iaZip);
            assertNotNull(assets.readTexture("ia:641"), "Atlas sprite alias ia:641 must resolve to test_ia:sword");
            J2BPackBuilder builder = new J2BPackBuilder(assets, 32);
            J2BPackBuilder.BuildSummary sum = builder.build(temp.resolve("out"), 1, List.of(), List.of(), new ReportWriter("IA"));
            assertEquals(1, sum.items3D(), "ItemsAdder 4 overlay + atlas 3D item must convert!");
            String mapJson = Files.readString(sum.itemMappingsPath(), StandardCharsets.UTF_8);
            assertTrue(mapJson.contains("\"minecraft:netherite_sword\""));
            assertTrue(mapJson.contains("\"custom_model_data\": 10000"));
        }
    }

    @Test
    void iaOriginalBlocksSkippedAndNexoMinecraftNamespaceModelsKept(@TempDir Path temp) throws Exception {
        Path zip = temp.resolve("mixed.zip");
        byte[] png = makeSolidPng(16, 16, new Color(200, 40, 60));
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            putBytes(zos, "assets/minecraft/textures/default/ruby.png", png);
            // ItemsAdder vanilla remap + Nexo custom note block state (model in minecraft namespace)
            putStr(zos, "assets/minecraft/blockstates/note_block.json",
                    "{\"variants\":{\"instrument=harp\":{\"model\":\"block/original/note_block\"},"
                            + "\"instrument=basedrum,note=1,powered=false\":{\"model\":\"default/ruby_block\"}}}");
            putStr(zos, "assets/minecraft/models/block/original/note_block.json",
                    "{\"parent\":\"block/cube_all\",\"textures\":{\"all\":\"minecraft:default/ruby\"}}");
            putStr(zos, "assets/minecraft/models/default/ruby_block.json",
                    "{\"parent\":\"block/cube_all\",\"textures\":{\"all\":\"minecraft:default/ruby\"}}");
            // Nexo CMD item whose model lives in minecraft:default/* + vanilla reset sentinel
            putStr(zos, "assets/minecraft/models/default/ruby_sword.json",
                    "{\"parent\":\"item/handheld\",\"textures\":{\"layer0\":\"minecraft:default/ruby\"}}");
            putStr(zos, "assets/minecraft/items/diamond_sword.json",
                    "{\"model\":{\"type\":\"range_dispatch\",\"property\":\"custom_model_data\",\"entries\":["
                            + "{\"threshold\":1,\"model\":{\"type\":\"model\",\"model\":\"minecraft:default/ruby_sword\"}},"
                            + "{\"threshold\":2,\"model\":{\"type\":\"model\",\"model\":\"minecraft:item/diamond_sword\"}}]}}");
            // ItemsAdder internal helpers must never become items
            putStr(zos, "assets/_iainternal/items/player_model_head.json",
                    "{\"model\":{\"type\":\"model\",\"model\":\"minecraft:default/ruby_sword\"}}");
            putStr(zos, "assets/_iainternal/items/humanoid_equipment_chest.json",
                    "{\"model\":{\"type\":\"model\",\"model\":\"minecraft:default/ruby_sword\"}}");
        }
        try (PackAssetSource assets = new PackAssetSource()) {
            assets.addZip(zip);
            J2BPackBuilder.BuildSummary sum = new J2BPackBuilder(assets, 32)
                    .build(temp.resolve("out"), 1, List.of(), List.of(), new ReportWriter("Mixed"));
            assertEquals(1, sum.blocks(), "Only the Nexo custom state converts; IA block/original stays vanilla");
            String blocks = Files.readString(sum.blockMappingsPath(), StandardCharsets.UTF_8);
            assertFalse(blocks.contains("\"instrument=harp\""));
            assertTrue(blocks.contains("instrument=basedrum,note=1,powered=false"));
            String items = Files.readString(sum.itemMappingsPath(), StandardCharsets.UTF_8);
            assertTrue(items.contains("\"custom_model_data\": 1"), "Nexo minecraft:default/* CMD model must convert");
            assertFalse(items.contains("\"custom_model_data\": 2"), "Vanilla reset sentinel must be skipped");
            assertFalse(items.contains("_iainternal"), "ItemsAdder internal helper items must be skipped");
        }
    }

    @Test
    void nexoItemConfigsGiveRealBaseMaterialWhenLiveReadIsEmpty(@TempDir Path temp) throws Exception {
        Path items = temp.resolve("plugins/Nexo/items/set");
        Files.createDirectories(items);
        Files.writeString(items.resolve("weapons.yml"), String.join("\n",
                "bee_staff:",
                "  itemname: <gold>Bee Staff",
                "  material: IRON_SWORD",
                "  Pack:",
                "    model: bee_set:beestaff",
                "    custom_model_data: 10023",
                "forest_boots:",
                "  material: CHAINMAIL_BOOTS",
                "  Pack:",
                "    texture: nexo:item/forest_boots",
                "  Components:",
                "    equippable:",
                "      slot: FEET",
                "      asset_id: nexo:forest",
                "not_an_item: 5",
                ""), StandardCharsets.UTF_8);
        Files.writeString(items.resolve("weapons.yml.bak"), "ignored_item:\n  material: STONE\n  Pack:\n    model: x:y\n");
        Files.writeString(items.resolve("broken.yml"), "a: [unclosed\n");
        // Loaded before weapons.yml, so its forest_boots is replaced (last definition wins, as in Nexo)
        Files.writeString(items.resolve("a_first.yml"), "forest_boots:\n  material: PAPER\n  Pack:\n    model: x:y\n");

        List<String> errors = new java.util.ArrayList<>();
        List<ServerItemInspector.InspectedItem> fromConfig = ConfigItemReader.read(temp.resolve("plugins"), errors);
        assertEquals(2, fromConfig.size(), "Only entries with a Pack section; .bak files ignored");
        assertEquals(1, errors.size(), "Broken YAML is reported, not thrown");
        ServerItemInspector.InspectedItem staff = fromConfig.stream()
                .filter(i -> i.pluginItemId().equals("bee_staff")).findFirst().orElseThrow();
        assertEquals("minecraft:iron_sword", staff.baseMaterial());
        assertEquals("nexo:bee_staff", staff.itemModel());
        assertEquals(10023, staff.customModelData());
        assertEquals("Bee Staff", staff.displayName());
        ServerItemInspector.InspectedItem boots = fromConfig.stream()
                .filter(i -> i.pluginItemId().equals("forest_boots")).findFirst().orElseThrow();
        assertEquals("minecraft:chainmail_boots", boots.baseMaterial());
        assertEquals("feet", boots.equipSlot());
        assertEquals("nexo:forest", boots.equipmentAsset());
        assertTrue(boots.isArmor());

        // A live read wins; config only fills what the live read missed
        ServerItemInspector.InspectedItem liveStaff = new ServerItemInspector.InspectedItem(
                "Nexo", "bee_staff", "minecraft:golden_sword", "nexo:bee_staff", null, "Live", null, null, true);
        List<ServerItemInspector.InspectedItem> merged = ConfigItemReader.mergeMissing(List.of(liveStaff), fromConfig);
        assertEquals(2, merged.size());
        assertEquals("minecraft:golden_sword", merged.get(0).baseMaterial());

        // With no live items at all, the pack maps nexo:bee_staff under iron_sword, not a name-guessed paper
        Path zip = temp.resolve("nexo.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            putBytes(zos, "assets/nexo/textures/item/bee_staff.png", makeSolidPng(16, 16, new Color(230, 190, 40)));
            putStr(zos, "assets/nexo/models/item/bee_staff.json",
                    "{\"parent\":\"item/handheld\",\"textures\":{\"layer0\":\"nexo:item/bee_staff\"}}");
            putStr(zos, "assets/nexo/items/bee_staff.json",
                    "{\"model\":{\"type\":\"model\",\"model\":\"nexo:item/bee_staff\"}}");
        }
        try (PackAssetSource assets = new PackAssetSource()) {
            assets.addZip(zip);
            J2BPackBuilder.BuildSummary sum = new J2BPackBuilder(assets, 32).build(temp.resolve("out"), 1,
                    ConfigItemReader.mergeMissing(List.of(), fromConfig), List.of(), new ReportWriter("NexoConfig"));
            JsonObject mapping = JsonParser.parseString(
                    Files.readString(sum.itemMappingsPath(), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject byBase = mapping.getAsJsonObject("items");
            assertTrue(byBase.has("minecraft:iron_sword"), "Mapped under the config's material: " + byBase.keySet());
            assertTrue(byBase.getAsJsonArray("minecraft:iron_sword").toString().contains("nexo:bee_staff"));
            assertFalse(byBase.has("minecraft:paper"), "Nothing falls back to paper");
        }
    }

    /** 26.x models give element rotation per axis ({@code "x": 22.5}); it must convert like axis + angle. */
    @Test
    void perAxisElementRotationConvertsLikeAxisAngle(@TempDir Path temp) throws Exception {
        JsonObject classic = JsonParser.parseString("{\"origin\":[8,8,8],\"axis\":\"z\",\"angle\":-22.5}").getAsJsonObject();
        JsonObject perAxis = kz.kaizerconverter.j2b.ModelRotation.classic(
                JsonParser.parseString("{\"origin\":[8,8,8],\"x\":0,\"y\":0,\"z\":-22.5}").getAsJsonObject());
        assertEquals(classic.get("axis").getAsString(), perAxis.get("axis").getAsString());
        assertEquals(classic.get("angle").getAsDouble(), perAxis.get("angle").getAsDouble());
        assertSame(classic, kz.kaizerconverter.j2b.ModelRotation.classic(classic), "classic rotation is left alone");

        Path zip = temp.resolve("peraxis.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            putBytes(zos, "assets/myns/textures/item/staff.png", makeSolidPng(16, 16, new Color(120, 60, 200)));
            putStr(zos, "assets/myns/items/staff.json", "{\"model\":{\"type\":\"model\",\"model\":\"myns:item/staff\"}}");
            String face = "\"faces\":{\"north\":{\"uv\":[0,0,2,16],\"texture\":\"#0\"}}";
            putStr(zos, "assets/myns/models/item/staff.json", "{\"textures\":{\"0\":\"myns:item/staff\"},\"elements\":["
                    + "{\"from\":[7,0,7],\"to\":[9,16,9],\"rotation\":{\"origin\":[8,8,8],\"x\":22.5,\"y\":0,\"z\":0}," + face + "},"
                    + "{\"from\":[7,0,7],\"to\":[9,16,9],\"rotation\":{\"origin\":[8,8,8],\"x\":0,\"y\":-45,\"z\":0}," + face + "},"
                    + "{\"from\":[7,0,7],\"to\":[9,16,9],\"rotation\":{\"origin\":[8,8,8],\"x\":0,\"y\":0,\"z\":45}," + face + "}]}");
        }
        try (PackAssetSource assets = new PackAssetSource()) {
            assets.addZip(zip);
            J2BPackBuilder.BuildSummary sum = new J2BPackBuilder(assets, 32)
                    .build(temp.resolve("out"), 1, List.of(), List.of(), new ReportWriter("PerAxis"));
            java.util.List<String> rotations = new java.util.ArrayList<>();
            try (ZipFile zf = new ZipFile(sum.mcpackPath().toFile())) {
                var entries = zf.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry e = entries.nextElement();
                    if (!e.getName().endsWith(".geo.json")) continue;
                    JsonObject geo = JsonParser.parseString(new String(zf.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                    for (var bone : geo.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonArray("bones")) {
                        JsonObject b = bone.getAsJsonObject();
                        if (!b.has("cubes")) continue;
                        for (var cube : b.getAsJsonArray("cubes")) {
                            JsonObject c = cube.getAsJsonObject();
                            if (c.has("rotation")) rotations.add(c.get("rotation").toString());
                        }
                    }
                }
            }
            // Same Java -> Bedrock signs as axis + angle: X and Y flip, Z keeps its sign.
            assertTrue(rotations.contains("[-22.5,0.0,0.0]"), rotations.toString());
            assertTrue(rotations.contains("[0.0,45.0,0.0]"), rotations.toString());
            assertTrue(rotations.contains("[0.0,0.0,45.0]"), rotations.toString());
        }
    }

    @Test
    void oldConfigIsUpgradedButAdminValuesAreKept() throws Exception {
        org.bukkit.configuration.file.YamlConfiguration defaults = new org.bukkit.configuration.file.YamlConfiguration();
        try (var in = getClass().getResourceAsStream("/config.yml")) {
            assertNotNull(in, "config.yml must be on the classpath");
            defaults.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertEquals(kz.kaizerconverter.util.ConfigUpgrade.VERSION, defaults.getInt("config-version"));
        assertEquals(kz.kaizerconverter.util.ConfigUpgrade.DEFAULT_ICON_SIZE, defaults.getInt("icon-size"));

        // A pre-v2 config on the old default: icon-size moves to 128, missing keys are added
        org.bukkit.configuration.file.YamlConfiguration old = new org.bukkit.configuration.file.YamlConfiguration();
        old.loadFromString("icon-size: 32\nmodules:\n  j2b: false\n");
        old.setDefaults(defaults);
        List<String> changes = kz.kaizerconverter.util.ConfigUpgrade.apply(old);
        assertFalse(changes.isEmpty());
        String saved = old.saveToString();
        assertTrue(saved.contains("icon-size: 128"), saved);
        assertTrue(saved.contains("config-version: 2"), saved);
        assertTrue(saved.contains("auto-scan-delay-seconds"), "Keys new to the jar are written: " + saved);
        assertFalse(old.getBoolean("modules.j2b"), "Admin's own values stay");

        // A size the admin picked stays
        org.bukkit.configuration.file.YamlConfiguration custom = new org.bukkit.configuration.file.YamlConfiguration();
        custom.loadFromString("icon-size: 64\n");
        custom.setDefaults(defaults);
        kz.kaizerconverter.util.ConfigUpgrade.apply(custom);
        assertEquals(64, custom.getInt("icon-size"));

        // Already current: nothing changes, even 32 set back on purpose
        org.bukkit.configuration.file.YamlConfiguration current = new org.bukkit.configuration.file.YamlConfiguration();
        current.loadFromString("config-version: 2\nicon-size: 32\n");
        current.setDefaults(defaults);
        assertTrue(kz.kaizerconverter.util.ConfigUpgrade.apply(current).isEmpty());
        assertEquals(32, current.getInt("icon-size"));
    }

    @Test
    void cmdThresholdCollisionsAreReportedAndSkipsAreCounted(@TempDir Path temp) throws Exception {
        Path zip = temp.resolve("cmd.zip");
        byte[] png = makeSolidPng(16, 16, new Color(90, 60, 30));
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            putBytes(zos, "assets/demo/textures/item/a.png", png);
            putStr(zos, "assets/demo/models/item/backpack.json",
                    "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"demo:item/a\"}}");
            putStr(zos, "assets/demo/models/item/bag.json",
                    "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"demo:item/a\"}}");
            putStr(zos, "assets/minecraft/items/paper.json",
                    "{\"model\":{\"type\":\"range_dispatch\",\"property\":\"custom_model_data\",\"entries\":["
                            + "{\"threshold\":1.1,\"model\":{\"type\":\"model\",\"model\":\"demo:item/backpack\"}},"
                            + "{\"threshold\":1.4,\"model\":{\"type\":\"model\",\"model\":\"demo:item/bag\"}},"
                            + "{\"threshold\":7,\"model\":{\"type\":\"model\",\"model\":\"demo:item/missing\"}}],"
                            + "\"fallback\":{\"type\":\"model\",\"model\":\"minecraft:item/paper\"}}}");
        }
        ReportWriter report = new ReportWriter("Cmd");
        try (PackAssetSource assets = new PackAssetSource()) {
            assets.addZip(zip);
            J2BPackBuilder.BuildSummary sum = new J2BPackBuilder(assets, 32)
                    .build(temp.resolve("out"), 1, List.of(), List.of(), report);
            assertEquals(1, sum.items2D(), "First entry for CMD 1 wins, nothing renumbered");
            String r = report.render();
            assertTrue(r.contains("both map to 1"), r);
            assertTrue(r.contains("demo:item/bag"), r);
            assertTrue(r.contains("1 missing model/texture"), r);
            assertTrue(r.contains("demo:item/missing"), r);
            assertEquals(1, KaizerConverterPlugin.countMappedItems(sum.itemMappingsPath()));
        }
        assertEquals(0, KaizerConverterPlugin.countMappedItems(temp.resolve("nope.json")));
    }

    @Test
    void chestGuiNoNpeAndDefaultFontBeatsKaizerUiFonts(@TempDir Path temp) throws Exception {
        // Reproduce Apex's exact Integer.intValue() NPE (menu title with glyph, no shift, no slots)
        // AND verify KaizerGUI Studio font (auraskills_ui with kz_skin.json) never steals U+E003 from minecraft:default!
        Path pluginsDir = temp.resolve("plugins");
        Path menuDir = pluginsDir.resolve("MyMenus");
        Files.createDirectories(menuDir);
        Files.writeString(menuDir.resolve("shop.yml"),
                "title: \"\uE003\"\n", StandardCharsets.UTF_8); // No shift, no size/rows!

        Path packZip = temp.resolve("collision.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(packZip))) {
            // KaizerGUI Studio font (alphabetically BEFORE minecraft!)
            putStr(zos, "assets/auraskills_ui/font/kz_skin.json", "{\"providers\":[]}");
            putStr(zos, "assets/auraskills_ui/font/gui.json",
                    "{\"providers\":[{\"type\":\"bitmap\",\"file\":\"auraskills_ui:mod_card.png\",\"height\":122,\"ascent\":60,\"chars\":[\"\\uE003\"]}]}");
            putBytes(zos, "assets/auraskills_ui/textures/mod_card.png", makeSolidPng(126, 122, Color.BLUE));

            // Actual server Chest GUI in minecraft:default
            putStr(zos, "assets/minecraft/font/default.json",
                    "{\"providers\":[{\"type\":\"bitmap\",\"file\":\"_iainternal:gui/blank_menu.png\",\"height\":170,\"ascent\":47,\"chars\":[\"\\uE003\"]}]}");
            putBytes(zos, "assets/_iainternal/textures/gui/blank_menu.png", makeSolidPng(192, 170, Color.DARK_GRAY));
        }

        try (PackAssetSource src = new PackAssetSource()) {
            src.addZip(packZip);
            java.util.Map<String, byte[]> out = new java.util.LinkedHashMap<>();
            ReportWriter rep = new ReportWriter("ChestGUI Collision Test");
            int cnt = kz.kaizerconverter.j2b.ChestGuiConverter.convert(src, pluginsDir, out, rep);
            assertEquals(1, cnt);
            String chestJson = new String(out.get("ui/chest_screen.json"), StandardCharsets.UTF_8);
            assertTrue(chestJson.contains("kz_gui_blank_menu"), "minecraft:default blank_menu must win U+E003");
            assertFalse(chestJson.contains("mod_card"), "KaizerGUI Studio font must be ignored");
        }
    }

    @Test
    void backupManagerCreatesPrunesAndRestoresManagedFilesOnly(@TempDir Path temp) throws Exception {
        Path pluginsDir = temp.resolve("plugins");
        Path dataDir = pluginsDir.resolve("KaizerConverter");
        Path outDir = dataDir.resolve("output");
        Path gsPacks = pluginsDir.resolve("Geyser-Spigot").resolve("packs");
        Path kcHud = pluginsDir.resolve("KaizerCore").resolve("hud");
        Files.createDirectories(outDir);
        Files.createDirectories(gsPacks);
        Files.createDirectories(kcHud);

        Files.writeString(outDir.resolve("kaizerj2b.mcpack"), "OLD_J2B", StandardCharsets.UTF_8);
        Files.writeString(gsPacks.resolve("kaizerj2b.mcpack"), "OLD_J2B", StandardCharsets.UTF_8);
        Files.writeString(gsPacks.resolve("KaizerUI_shop.mcpack"), "USER_UI_PACK", StandardCharsets.UTF_8);
        Files.writeString(kcHud.resolve("hud.yml"), "old_hud: true\n", StandardCharsets.UTF_8);

        kz.kaizerconverter.deliver.BackupManager bm =
                new kz.kaizerconverter.deliver.BackupManager(pluginsDir, dataDir, outDir);
        assertTrue(bm.listExistingOutputs("all").contains("kaizerj2b.mcpack"));
        assertTrue(bm.listExistingOutputs("all").contains("KaizerCore/hud/hud.yml"));

        Path b1 = bm.createBackup(2, null);
        assertNotNull(b1);
        Files.writeString(outDir.resolve("kaizerj2b.mcpack"), "NEW_J2B", StandardCharsets.UTF_8);
        Files.writeString(gsPacks.resolve("kaizerj2b.mcpack"), "NEW_J2B", StandardCharsets.UTF_8);
        Files.writeString(kcHud.resolve("hud.yml"), "new_hud: true\n", StandardCharsets.UTF_8);

        // Restore latest backup -> brings back OLD_J2B & old_hud while preserving KaizerUI_shop.mcpack
        var res = bm.restoreBackup("latest", null);
        assertTrue(res.ok());
        assertEquals("OLD_J2B", Files.readString(gsPacks.resolve("kaizerj2b.mcpack"), StandardCharsets.UTF_8));
        assertEquals("old_hud: true\n", Files.readString(kcHud.resolve("hud.yml"), StandardCharsets.UTF_8));
        assertEquals("USER_UI_PACK", Files.readString(gsPacks.resolve("KaizerUI_shop.mcpack"), StandardCharsets.UTF_8));

        // Prune test: creating 3 backups with maxBackups=2 keeps only 2
        bm.createBackup(2, null);
        bm.createBackup(2, null);
        assertEquals(2, bm.listBackups().size());
    }

    private static byte[] makeSolidPng(int w, int h, Color color) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(color);
        g.fillRect(2, 2, w - 4, h - 4);
        g.dispose();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "PNG", bos);
        return bos.toByteArray();
    }

    private static int countOpaquePixels(BufferedImage img) {
        int count = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                if (((img.getRGB(x, y) >>> 24) & 0xFF) > 10) count++;
            }
        }
        return count;
    }

    private static void putStr(ZipOutputStream zos, String name, String s) throws Exception {
        putBytes(zos, name, s.getBytes(StandardCharsets.UTF_8));
    }

    private static void putBytes(ZipOutputStream zos, String name, byte[] b) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(b);
        zos.closeEntry();
    }

    @Test
    void betterHudLegacyOffsetCenteringAndTypedPlaceholders(@TempDir Path temp) throws Exception {
        // HudGraveyard-style pack: made for BetterHud's legacy (0,-54) offset, `[string:x]` from placeholders/*.yml
        Path bh = temp.resolve("BetterHud");
        for (String d : List.of("huds", "layouts", "images", "assets", "placeholders")) Files.createDirectories(bh.resolve(d));
        Files.writeString(bh.resolve("config.yml"), "disable-legacy-offset: false\n", StandardCharsets.UTF_8);
        Files.writeString(bh.resolve("placeholders").resolve("p.yml"),
                "time:\n  variable: time\n  placeholder: \"%localtime_time_H%:%localtime_time_mm%\"\n", StandardCharsets.UTF_8);
        Files.write(bh.resolve("assets").resolve("panel.png"), makeSolidPng(100, 40, new Color(30, 40, 60)));
        Files.writeString(bh.resolve("images").resolve("i.yml"), "panel:\n  type: single\n  file: panel.png\n", StandardCharsets.UTF_8);
        Files.writeString(bh.resolve("layouts").resolve("l.yml"),
                "top_left:\n  images:\n    0:\n      name: panel\n      x: 60\n      y: 60\n"
                        + "  texts:\n    1:\n      name: font\n      x: 112\n      y: 69\n      pattern: \"<white>[string:time] [string:vault_eco_balance_formatted]\"\n",
                StandardCharsets.UTF_8);
        Files.writeString(bh.resolve("huds").resolve("h.yml"),
                "h:\n  layouts:\n    1:\n      name: top_left\n      x: 0\n      y: 0\n", StandardCharsets.UTF_8);

        BetterHudConverter.ConvertSummary sum = BetterHudConverter.convert(
                bh, temp.resolve("kc_hud"), temp.resolve("out"), 1, new ReportWriter("t"));
        String hudYml = Files.readString(sum.hudYamlPath(), StandardCharsets.UTF_8);
        assertTrue(hudYml.contains("%localtime_time_H%:%localtime_time_mm%"), hudYml);
        assertTrue(hudYml.contains("%vault_eco_balance_formatted%"), hudYml);
        assertFalse(hudYml.contains("string:"), hudYml);
        try (ZipFile zf = new ZipFile(sum.mcpackPath().toFile())) {
            JsonObject ui = JsonParser.parseString(new String(
                    zf.getInputStream(zf.getEntry("ui/hud_screen.json")).readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject img = ui.getAsJsonObject("custom_hud_panel").getAsJsonArray("controls").get(0)
                    .getAsJsonObject().entrySet().iterator().next().getValue().getAsJsonObject();
            // x: 60 - 100/2 (layout offset CENTER), y: 60 - 54 (legacy offset)
            assertEquals(10, img.getAsJsonArray("offset").get(0).getAsInt());
            assertEquals(6, img.getAsJsonArray("offset").get(1).getAsInt());
        }
        assertFalse(BetterHudConverter.legacyOffsetEnabled(temp.resolve("missing.yml")));
    }

    /** Older Geyser builds read every zip entry whose name contains "manifest.json" as the pack manifest. */
    private static void assertOnlyRootManifest(ZipFile zf) {
        zf.stream().map(ZipEntry::getName).filter(n -> n.contains("manifest.json"))
                .forEach(n -> assertEquals("manifest.json", n, "extra manifest-like entry breaks Geyser: " + n));
    }
}
