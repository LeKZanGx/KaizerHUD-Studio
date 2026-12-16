package kz.kaizerconverter;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import kz.kaizerconverter.deliver.BackupManager;
import kz.kaizerconverter.dialogue.LuxDialogueConverter;
import kz.kaizerconverter.hud.BetterHudConverter;
import kz.kaizerconverter.j2b.CompactPngEncoder;
import kz.kaizerconverter.j2b.ConfigItemReader;
import kz.kaizerconverter.j2b.J2BPackBuilder;
import kz.kaizerconverter.j2b.ServerItemInspector;
import kz.kaizerconverter.j2b.TextureStitcher;
import kz.kaizerconverter.pack.PackAssetSource;
import kz.kaizerconverter.render.IconPackBuilder;
import kz.kaizerconverter.render.PureJavaIconRenderer;
import kz.kaizerconverter.scan.HashCache;
import kz.kaizerconverter.scan.SourceScanner;
import kz.kaizerconverter.util.ConfigUpgrade;
import kz.kaizerconverter.util.ReportWriter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
        assertTrue(saved.contains("config-version: " + ConfigUpgrade.VERSION), saved);
        assertTrue(saved.contains("auto-scan-delay-seconds"), "Keys new to the jar are written: " + saved);
        assertTrue(saved.contains("animated-textures: true"), "v3 j2b toggles must be populated: " + saved);
        assertFalse(old.getBoolean("modules.j2b"), "Admin's own values stay");

        // A size the admin picked stays, and v2->v3 keeps explicit icon-size: 32 while populating j2b.*
        org.bukkit.configuration.file.YamlConfiguration custom = new org.bukkit.configuration.file.YamlConfiguration();
        custom.loadFromString("icon-size: 64\n");
        custom.setDefaults(defaults);
        kz.kaizerconverter.util.ConfigUpgrade.apply(custom);
        assertEquals(64, custom.getInt("icon-size"));

        org.bukkit.configuration.file.YamlConfiguration v2Custom32 = new org.bukkit.configuration.file.YamlConfiguration();
        v2Custom32.loadFromString("config-version: 2\nicon-size: 32\nj2b:\n  animated-textures: false\n");
        v2Custom32.setDefaults(defaults);
        kz.kaizerconverter.util.ConfigUpgrade.apply(v2Custom32);
        assertEquals(32, v2Custom32.getInt("icon-size"), "v2->v3 must keep admin's intentional 32");
        assertFalse(v2Custom32.getBoolean("j2b.animated-textures"), "Admin's own j2b toggle stays");
        assertTrue(v2Custom32.getBoolean("j2b.armor-elytra"), "New j2b toggles copied from defaults");

        // Already current: nothing changes, even 32 set back on purpose
        org.bukkit.configuration.file.YamlConfiguration current = new org.bukkit.configuration.file.YamlConfiguration();
        current.loadFromString("config-version: " + ConfigUpgrade.VERSION + "\nicon-size: 32\n");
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

    @Test
    void bbmodelConverterMatchesDesktopParityForV4AnimationsHitboxAndFaces(@TempDir Path temp) throws Exception {
        String b64 = java.util.Base64.getEncoder().encodeToString(makeSolidPng(64, 32, new Color(40, 140, 90)));
        String bodyAndWalk = """
                {
                  "meta": { "format_version": "%s", "model_format": "free" },
                  "resolution": { "width": 64, "height": 32 },
                  "textures": [
                    { "name": "mob.png", "source": "data:image/png;base64,%s" }
                  ],
                  "elements": [
                    {
                      "uuid": "el_body", "name": "body", "type": "cube",
                      "from": [-4, 12, -2], "to": [4, 24, 2], "origin": [0, 15, 0],
                      "faces": {
                        "east": { "uv": [16, 10, 20, 16], "texture": 0, "rotation": 90 },
                        "west": { "uv": [24, 10, 28, 16], "texture": 0 },
                        "up": { "uv": [8, 22, 0, 16], "texture": 0 }
                      }
                    },
                    {
                      "uuid": "el_head", "name": "head", "type": "cube",
                      "from": [-4, 24, -4], "to": [4, 32, 4], "origin": [0, 24, 0],
                      "faces": { "north": { "uv": [8, 4, 16, 8], "texture": 0 } }
                    },
                    {
                      "uuid": "el_headbox", "name": "b_headbox_cube", "type": "cube",
                      "from": [-4, 24, -4], "to": [4, 32, 4], "origin": [0, 28, 0],
                      "faces": { "north": { "uv": [0, 0, 8, 8], "texture": 0 } }
                    },
                    {
                      "uuid": "el_hitbox", "name": "hitbox_cube", "type": "cube",
                      "from": [-5, 0, -5], "to": [5, 20, 5], "origin": [0, 0, 0],
                      "faces": { "north": { "uv": [0, 0, 10, 20], "texture": 0 } }
                    },
                    {
                      "uuid": "el_hidden", "name": "hidden_part", "type": "cube", "visibility": false,
                      "from": [-2, 0, -2], "to": [2, 4, 2], "origin": [0, 0, 0],
                      "faces": { "north": { "uv": [0, 0, 4, 4], "texture": 0 } }
                    }
                  ],
                  "outliner": [
                    {
                      "uuid": "b_body", "name": "body", "origin": [0, 15, 0],
                      "children": [
                        "el_body", "el_hidden",
                        {
                          "uuid": "b_head", "name": "h_head", "origin": [0, 24, 0],
                          "children": [
                            "el_head",
                            { "uuid": "b_hb", "name": "b_headbox", "origin": [0, 28, 0], "children": ["el_headbox"] }
                          ]
                        }
                      ]
                    },
                    { "uuid": "b_hit", "name": "hitbox", "origin": [0, 0, 0], "children": ["el_hitbox"] }
                  ],
                  "animations": [
                    {
                      "name": "walk", "loop": "loop", "length": 1.0, "override": false,
                      "animators": {
                        "b_body": {
                          "type": "bone", "name": "body",
                          "keyframes": [
                            { "channel": "rotation", "time": 0.0, "interpolation": "catmullrom", "data_points": [{ "x": 25, "y": -10, "z": 5 }] },
                            { "channel": "rotation", "time": 0.5, "interpolation": "catmullrom", "data_points": [{ "x": 35, "y": -10, "z": 5 }] },
                            { "channel": "rotation", "time": 1.0, "interpolation": "catmullrom", "data_points": [{ "x": 25, "y": -10, "z": 5 }] }
                          ]
                        }
                      }
                    },
                    {
                      "name": "attack", "loop": "once", "length": 0.5, "override": true,
                      "animators": {
                        "b_body": {
                          "type": "bone", "name": "body",
                          "keyframes": [
                            { "channel": "rotation", "time": 0.0, "interpolation": "linear", "data_points": [{ "x": -40, "y": 0, "z": 0 }] }
                          ]
                        }
                      }
                    }
                  ]
                }
                """;

        // 1. Pre-5.0 (.bbmodel 4.0): Bedrock signs preserved, utility bones & hidden cubes stripped, east/west kept
        Path dirV4 = temp.resolve("v4");
        Files.createDirectories(dirV4);
        Files.writeString(dirV4.resolve("test_zombie.bbmodel"), bodyAndWalk.formatted("4.0", b64), StandardCharsets.UTF_8);
        java.util.Map<String, byte[]> filesV4 = new java.util.LinkedHashMap<>();
        var sumV4 = kz.kaizerconverter.model.BbModelConverter.convertAll(List.of(dirV4), filesV4, new ReportWriter("bbv4"));
        assertEquals(1, sumV4.convertedCount());

        JsonObject manifest = JsonParser.parseString(new String(filesV4.get("kaizer_models.json"), StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonObject("models").getAsJsonObject("test_zombie");
        assertTrue(manifest.get("hasHead").getAsBoolean());
        String bonesStr = manifest.getAsJsonArray("bones").toString();
        assertFalse(bonesStr.contains("hitbox"), "hitbox utility bone must be filtered: " + bonesStr);
        assertFalse(bonesStr.contains("b_headbox"), "b_* utility bone must be filtered: " + bonesStr);

        String geoKey = filesV4.keySet().stream().filter(k -> k.endsWith(".geo.json")).findFirst().orElseThrow();
        JsonObject geo = JsonParser.parseString(new String(filesV4.get(geoKey), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("1.21.0", geo.get("format_version").getAsString(), "uv_rotation requires 1.21.0 geometry");
        var geoBones = geo.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonArray("bones");
        JsonObject bodyBone = null;
        for (var b : geoBones) {
            if ("body".equals(b.getAsJsonObject().get("name").getAsString())) bodyBone = b.getAsJsonObject();
        }
        assertNotNull(bodyBone);
        assertEquals(1, bodyBone.getAsJsonArray("cubes").size(), "hidden element must be skipped");
        JsonObject cubeUv = bodyBone.getAsJsonArray("cubes").get(0).getAsJsonObject().getAsJsonObject("uv");
        // east stays east (u=16), west stays west (u=24), uv_rotation preserved
        assertEquals(16.0, cubeUv.getAsJsonObject("east").getAsJsonArray("uv").get(0).getAsDouble(), 1e-4);
        assertEquals(90, cubeUv.getAsJsonObject("east").get("uv_rotation").getAsInt());
        assertEquals(24.0, cubeUv.getAsJsonObject("west").getAsJsonArray("uv").get(0).getAsDouble(), 1e-4);

        String animKey = filesV4.keySet().stream().filter(k -> k.endsWith(".animation.json")).findFirst().orElseThrow();
        JsonObject anims = JsonParser.parseString(new String(filesV4.get(animKey), StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonObject("animations");
        assertTrue(anims.has("animation.kaizer_meg.test_zombie.look_at_target"));
        JsonObject walkBodyRot = anims.getAsJsonObject("animation.kaizer_meg.test_zombie.walk")
                .getAsJsonObject("bones").getAsJsonObject("body").getAsJsonObject("rotation");
        // Baked catmullrom at t=0 preserves [25, -10, 5] without double-flipping
        var rot0 = walkBodyRot.getAsJsonArray("0");
        assertEquals(25.0, rot0.get(0).getAsDouble(), 1e-4);
        assertEquals(-10.0, rot0.get(1).getAsDouble(), 1e-4);
        assertEquals(5.0, rot0.get(2).getAsDouble(), 1e-4);
        assertEquals("hold_on_last_frame", anims.getAsJsonObject("animation.kaizer_meg.test_zombie.attack")
                .get("loop").getAsString());

        String entKey = filesV4.keySet().stream().filter(k -> k.endsWith(".entity.json")).findFirst().orElseThrow();
        JsonObject ent = JsonParser.parseString(new String(filesV4.get(entKey), StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("look_at_target", ent.getAsJsonObject("minecraft:client_entity")
                .getAsJsonObject("description").getAsJsonObject("scripts").getAsJsonArray("animate").get(0).getAsString());

        // 2. Blockbench 5.0+: X/Y rotation ARE negated ([-25, 10, 5])
        Path dirV5 = temp.resolve("v5");
        Files.createDirectories(dirV5);
        Files.writeString(dirV5.resolve("test_zombie.bbmodel"), bodyAndWalk.formatted("5.0", b64), StandardCharsets.UTF_8);
        java.util.Map<String, byte[]> filesV5 = new java.util.LinkedHashMap<>();
        kz.kaizerconverter.model.BbModelConverter.convertAll(List.of(dirV5), filesV5, new ReportWriter("bbv5"));
        String animKey5 = filesV5.keySet().stream().filter(k -> k.endsWith(".animation.json")).findFirst().orElseThrow();
        var rot0V5 = JsonParser.parseString(new String(filesV5.get(animKey5), StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonObject("animations")
                .getAsJsonObject("animation.kaizer_meg.test_zombie.walk")
                .getAsJsonObject("bones").getAsJsonObject("body").getAsJsonObject("rotation").getAsJsonArray("0");
        assertEquals(-25.0, rot0V5.get(0).getAsDouble(), 1e-4);
        assertEquals(10.0, rot0V5.get(1).getAsDouble(), 1e-4);
        assertEquals(5.0, rot0V5.get(2).getAsDouble(), 1e-4);
    }

    @Test
    void bbmodelTextureCroppingPreservesSkinsAndHdButCropsAnimStrips(@TempDir Path temp) throws Exception {
        // 1. Skin with 64x32 res (zombie-style): 64x64 PNG, resolution 64x32, no uv_width/uv_height on texture
        String b64Skin = java.util.Base64.getEncoder().encodeToString(makeSolidPng(64, 64, new Color(60, 160, 60)));
        String skinJson = """
                {
                  "meta": { "format_version": "4.0", "model_format": "free" },
                  "resolution": { "width": 64, "height": 32 },
                  "textures": [
                    { "name": "zombie.png", "source": "data:image/png;base64,%s" }
                  ],
                  "elements": [
                    {
                      "uuid": "el_h", "name": "head", "type": "cube",
                      "from": [-4, 24, -4], "to": [4, 32, 4], "origin": [0, 24, 0],
                      "faces": { "north": { "uv": [8, 4, 16, 8], "texture": 0 } }
                    }
                  ],
                  "outliner": [
                    { "uuid": "b_h", "name": "h_head", "origin": [0, 24, 0], "children": ["el_h"] }
                  ]
                }
                """.formatted(b64Skin);
        Path dirSkin = temp.resolve("skin");
        Files.createDirectories(dirSkin);
        Files.writeString(dirSkin.resolve("zombie_skin.bbmodel"), skinJson, StandardCharsets.UTF_8);
        java.util.Map<String, byte[]> filesSkin = new java.util.LinkedHashMap<>();
        var sumSkin = kz.kaizerconverter.model.BbModelConverter.convertAll(List.of(dirSkin), filesSkin, new ReportWriter("skin"));
        assertEquals(1, sumSkin.convertedCount());
        String skinPngKey = filesSkin.keySet().stream().filter(k -> k.endsWith(".png")).findFirst().orElseThrow();
        var skinImg = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(filesSkin.get(skinPngKey)));
        assertEquals(64, skinImg.getWidth());
        assertEquals(64, skinImg.getHeight(), "64x64 skin must not be cropped to res.height=32");
        String skinGeoKey = filesSkin.keySet().stream().filter(k -> k.endsWith(".geo.json")).findFirst().orElseThrow();
        JsonObject skinGeo = JsonParser.parseString(new String(filesSkin.get(skinGeoKey), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject skinDesc = skinGeo.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonObject("description");
        assertEquals(64, skinDesc.get("texture_width").getAsInt());
        assertEquals(64, skinDesc.get("texture_height").getAsInt());
        JsonObject skinHeadNorth = skinGeo.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject()
                .getAsJsonArray("bones").get(0).getAsJsonObject()
                .getAsJsonArray("cubes").get(0).getAsJsonObject()
                .getAsJsonObject("uv").getAsJsonObject("north");
        assertEquals(8.0, skinHeadNorth.getAsJsonArray("uv").get(0).getAsDouble(), 1e-4);
        assertEquals(8.0, skinHeadNorth.getAsJsonArray("uv").get(1).getAsDouble(), 1e-4);
        assertEquals(8.0, skinHeadNorth.getAsJsonArray("uv_size").get(0).getAsDouble(), 1e-4);
        assertEquals(8.0, skinHeadNorth.getAsJsonArray("uv_size").get(1).getAsDouble(), 1e-4);

        // 2. HD square texture (m4a1-style): 128x128 PNG with width/height=128, uv_width/uv_height=32
        String b64Hd = java.util.Base64.getEncoder().encodeToString(makeSolidPng(128, 128, new Color(80, 80, 90)));
        String hdJson = """
                {
                  "meta": { "format_version": "5.0", "model_format": "free" },
                  "resolution": { "width": 32, "height": 32 },
                  "textures": [
                    { "name": "hd.png", "width": 128, "height": 128, "uv_width": 32, "uv_height": 32, "source": "data:image/png;base64,%s" }
                  ],
                  "elements": [
                    {
                      "uuid": "el_g", "name": "gun", "type": "cube",
                      "from": [-1, 0, -1], "to": [1, 2, 1], "origin": [0, 0, 0],
                      "faces": { "north": { "uv": [4, 8, 12, 16], "texture": 0 } }
                    }
                  ],
                  "outliner": [
                    { "uuid": "b_g", "name": "root", "origin": [0, 0, 0], "children": ["el_g"] }
                  ]
                }
                """.formatted(b64Hd);
        Path dirHd = temp.resolve("hd");
        Files.createDirectories(dirHd);
        Files.writeString(dirHd.resolve("hd_gun.bbmodel"), hdJson, StandardCharsets.UTF_8);
        java.util.Map<String, byte[]> filesHd = new java.util.LinkedHashMap<>();
        kz.kaizerconverter.model.BbModelConverter.convertAll(List.of(dirHd), filesHd, new ReportWriter("hd"));
        String hdPngKey = filesHd.keySet().stream().filter(k -> k.endsWith(".png")).findFirst().orElseThrow();
        var hdImg = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(filesHd.get(hdPngKey)));
        assertEquals(128, hdImg.getWidth());
        assertEquals(128, hdImg.getHeight(), "HD square texture must not be cropped to uv_height=32");
        String hdGeoKey = filesHd.keySet().stream().filter(k -> k.endsWith(".geo.json")).findFirst().orElseThrow();
        JsonObject hdGeo = JsonParser.parseString(new String(filesHd.get(hdGeoKey), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject hdDesc = hdGeo.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonObject("description");
        assertEquals(128, hdDesc.get("texture_width").getAsInt());
        assertEquals(128, hdDesc.get("texture_height").getAsInt());
        JsonObject hdNorth = hdGeo.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject()
                .getAsJsonArray("bones").get(0).getAsJsonObject()
                .getAsJsonArray("cubes").get(0).getAsJsonObject()
                .getAsJsonObject("uv").getAsJsonObject("north");
        assertEquals(16.0, hdNorth.getAsJsonArray("uv").get(0).getAsDouble(), 1e-4);
        assertEquals(32.0, hdNorth.getAsJsonArray("uv").get(1).getAsDouble(), 1e-4);
        assertEquals(32.0, hdNorth.getAsJsonArray("uv_size").get(0).getAsDouble(), 1e-4);
        assertEquals(32.0, hdNorth.getAsJsonArray("uv_size").get(1).getAsDouble(), 1e-4);

        // 3. True animated vertical strip (skeleton_boss_eyes_anim-style): 16x128 PNG with uv_width/uv_height=16
        String b64Strip = java.util.Base64.getEncoder().encodeToString(makeSolidPng(16, 128, new Color(200, 40, 40)));
        String stripJson = """
                {
                  "meta": { "format_version": "4.10", "model_format": "free" },
                  "resolution": { "width": 16, "height": 16 },
                  "textures": [
                    { "name": "eyes_anim", "width": 16, "height": 128, "uv_width": 16, "uv_height": 16, "source": "data:image/png;base64,%s" }
                  ],
                  "elements": [
                    {
                      "uuid": "el_e", "name": "eyes", "type": "cube",
                      "from": [-2, 26, -4], "to": [2, 28, -3], "origin": [0, 27, -3.5],
                      "faces": { "north": { "uv": [2, 4, 10, 12], "texture": 0 } }
                    }
                  ],
                  "outliner": [
                    { "uuid": "b_e", "name": "h_head", "origin": [0, 24, 0], "children": ["el_e"] }
                  ]
                }
                """.formatted(b64Strip);
        Path dirStrip = temp.resolve("strip");
        Files.createDirectories(dirStrip);
        Files.writeString(dirStrip.resolve("eyes_anim.bbmodel"), stripJson, StandardCharsets.UTF_8);
        java.util.Map<String, byte[]> filesStrip = new java.util.LinkedHashMap<>();
        kz.kaizerconverter.model.BbModelConverter.convertAll(List.of(dirStrip), filesStrip, new ReportWriter("strip"));
        String stripPngKey = filesStrip.keySet().stream().filter(k -> k.endsWith(".png")).findFirst().orElseThrow();
        var stripImg = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(filesStrip.get(stripPngKey)));
        assertEquals(16, stripImg.getWidth());
        assertEquals(16, stripImg.getHeight(), "16x128 animated vertical strip must be cropped to 16x16 frame 0");
        String stripGeoKey = filesStrip.keySet().stream().filter(k -> k.endsWith(".geo.json")).findFirst().orElseThrow();
        JsonObject stripGeo = JsonParser.parseString(new String(filesStrip.get(stripGeoKey), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject stripDesc = stripGeo.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonObject("description");
        assertEquals(16, stripDesc.get("texture_width").getAsInt());
        assertEquals(16, stripDesc.get("texture_height").getAsInt());
        JsonObject stripNorth = stripGeo.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject()
                .getAsJsonArray("bones").get(0).getAsJsonObject()
                .getAsJsonArray("cubes").get(0).getAsJsonObject()
                .getAsJsonObject("uv").getAsJsonObject("north");
        assertEquals(2.0, stripNorth.getAsJsonArray("uv").get(0).getAsDouble(), 1e-4);
        assertEquals(4.0, stripNorth.getAsJsonArray("uv").get(1).getAsDouble(), 1e-4);
    }

    @Test
    void zFightingMitigationSeparatesFlatPlanesAndCoplanarFaces(@TempDir Path temp) throws Exception {
        // 1. Zero-thickness bench backrest plane + coplanar overlap + side-by-side cubes
        JsonObject allFaces = new JsonObject();
        for (String dir : List.of("north", "east", "south", "west", "up", "down")) {
            JsonObject f = new JsonObject();
            f.addProperty("texture", "#0");
            JsonArray uv = new JsonArray(); uv.add(0); uv.add(0); uv.add(16); uv.add(16);
            f.add("uv", uv);
            allFaces.add(dir, f);
        }
        JsonArray elems = new JsonArray();
        // Flat plane: sizeZ = 0
        JsonObject flat = new JsonObject();
        JsonArray ff = new JsonArray(); ff.add(-6); ff.add(8); ff.add(14);
        JsonArray ft = new JsonArray(); ft.add(22); ft.add(22); ft.add(14);
        flat.add("from", ff); flat.add("to", ft); flat.add("faces", allFaces.deepCopy());
        elems.add(flat);

        JsonObject big = new JsonObject();
        JsonArray bf = new JsonArray(); bf.add(0); bf.add(0); bf.add(0);
        JsonArray bt = new JsonArray(); bt.add(8); bt.add(8); bt.add(8);
        big.add("from", bf); big.add("to", bt); big.add("faces", allFaces.deepCopy());
        elems.add(big);

        JsonObject small = new JsonObject();
        JsonArray sf = new JsonArray(); sf.add(2); sf.add(2); sf.add(0);
        JsonArray st = new JsonArray(); st.add(6); st.add(6); st.add(4);
        small.add("from", sf); small.add("to", st); small.add("faces", allFaces.deepCopy());
        elems.add(small);

        JsonObject side = new JsonObject();
        JsonArray df = new JsonArray(); df.add(8); df.add(0); df.add(0);
        JsonArray dt = new JsonArray(); dt.add(16); dt.add(8); dt.add(8);
        side.add("from", df); side.add("to", dt); side.add("faces", allFaces.deepCopy());
        elems.add(side);

        var built = kz.kaizerconverter.j2b.BedrockGeometryBuilder.buildBlockGeometryMultiMat(
                "geometry.test.zfight", elems, Map.of("0", "minecraft:block/stone"),
                Map.of("minecraft:block/stone", "*"));
        JsonArray cubes = built.geometryJson().getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject()
                .getAsJsonArray("bones").get(0).getAsJsonObject().getAsJsonArray("cubes");
        assertEquals(4, cubes.size());

        JsonObject flatOut = cubes.get(0).getAsJsonObject();
        assertEquals(0.02, flatOut.getAsJsonArray("size").get(2).getAsDouble(), 1e-4);
        assertEquals(5.99, flatOut.getAsJsonArray("origin").get(2).getAsDouble(), 1e-4);
        JsonObject flatUv = flatOut.getAsJsonObject("uv");
        assertEquals(2, flatUv.size());
        assertTrue(flatUv.has("north") && flatUv.has("south"));

        JsonObject bigOut = cubes.get(1).getAsJsonObject();
        assertEquals(-8.0, bigOut.getAsJsonArray("origin").get(2).getAsDouble(), 1e-4);
        assertEquals(8.0, bigOut.getAsJsonArray("size").get(2).getAsDouble(), 1e-4);

        JsonObject smallOut = cubes.get(2).getAsJsonObject();
        assertEquals(-8.02, smallOut.getAsJsonArray("origin").get(2).getAsDouble(), 1e-4);
        assertEquals(4.02, smallOut.getAsJsonArray("size").get(2).getAsDouble(), 1e-4);

        JsonObject sideOut = cubes.get(3).getAsJsonObject();
        assertEquals(-8.0, sideOut.getAsJsonArray("origin").get(0).getAsDouble(), 1e-4);
        assertEquals(8.0, sideOut.getAsJsonArray("size").get(0).getAsDouble(), 1e-4);

        // 2. BbModelConverter 3-cube stack flush at z = -4.5 (chest, gorget, helm across bones)
        String b64 = java.util.Base64.getEncoder().encodeToString(makeSolidPng(64, 64, new Color(60, 60, 90)));
        String bbJson = """
                {
                  "meta": { "format_version": "4.10", "model_format": "free" },
                  "resolution": { "width": 64, "height": 64 },
                  "textures": [
                    { "name": "boss.png", "width": 64, "height": 64, "uv_width": 64, "uv_height": 64, "source": "data:image/png;base64,%s" }
                  ],
                  "elements": [
                    { "uuid": "el_chest", "name": "chest", "type": "cube", "from": [-8, 24, -4.5], "to": [8, 34, 4.5], "origin": [0, 24, 0], "faces": { "north": { "uv": [0, 0, 16, 10], "texture": 0 } } },
                    { "uuid": "el_gorget", "name": "gorget", "type": "cube", "from": [-5.5, 31.5, -4.5], "to": [5.5, 36.0, 3.5], "origin": [0, 24, 0], "faces": { "north": { "uv": [0, 0, 11, 4], "texture": 0 } } },
                    { "uuid": "el_helm", "name": "helm", "type": "cube", "from": [-3.5, 34.0, -4.5], "to": [3.5, 40.0, 2.5], "origin": [0, 34, 0], "faces": { "north": { "uv": [0, 0, 7, 6], "texture": 0 } } }
                  ],
                  "outliner": [
                    { "uuid": "b_body", "name": "body", "origin": [0, 24, 0], "children": ["el_chest", "el_gorget", { "uuid": "b_head", "name": "h_head", "origin": [0, 34, 0], "children": ["el_helm"] }] }
                  ]
                }
                """.formatted(b64);
        Path dir = temp.resolve("bb_zfight");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("stack_boss.bbmodel"), bbJson, StandardCharsets.UTF_8);
        java.util.Map<String, byte[]> files = new java.util.LinkedHashMap<>();
        kz.kaizerconverter.model.BbModelConverter.convertAll(List.of(dir), files, new ReportWriter("zf"));
        String geoKey = files.keySet().stream().filter(k -> k.endsWith(".geo.json")).findFirst().orElseThrow();
        JsonObject geo = JsonParser.parseString(new String(files.get(geoKey), StandardCharsets.UTF_8)).getAsJsonObject();
        List<Double> minZs = new java.util.ArrayList<>();
        for (var b : geo.getAsJsonArray("minecraft:geometry").get(0).getAsJsonObject().getAsJsonArray("bones")) {
            var bo = b.getAsJsonObject();
            if (!bo.has("cubes")) continue;
            for (var c : bo.getAsJsonArray("cubes")) {
                minZs.add(c.getAsJsonObject().getAsJsonArray("origin").get(2).getAsDouble());
            }
        }
        Collections.sort(minZs);
        assertEquals(3, minZs.size());
        assertEquals(-4.54, minZs.get(0), 1e-4, "helm minZ: " + minZs);
        assertEquals(-4.52, minZs.get(1), 1e-4, "gorget minZ: " + minZs);
        assertEquals(-4.50, minZs.get(2), 1e-4, "chest minZ: " + minZs);
    }

    @Test
    void j2bOptionsDisableAnimatedTexturesGloballyAndPerNamespace(@TempDir Path temp) throws Exception {
        Path zip = temp.resolve("anim_ns_test.zip");
        byte[] stripOn = makeDistinctFrameStripPng(16, 4, 40, 200, 120);
        byte[] stripOff = makeDistinctFrameStripPng(16, 4, 180, 60, 220);
        String mcmeta = "{\"animation\":{\"frametime\":2}}";
        String cubeModel = "{\"elements\":[{\"from\":[2,2,2],\"to\":[14,14,14],\"faces\":{\"north\":{\"uv\":[0,0,16,16],\"texture\":\"#0\"}}}],\"textures\":{\"0\":\"%s:item/blade\"}}";
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (String ns : List.of("anim_on", "anim_off")) {
                putStr(zos, "assets/" + ns + "/items/blade.json",
                        "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"" + ns + ":item/blade\"}}");
                putStr(zos, "assets/" + ns + "/models/item/blade.json", cubeModel.formatted(ns));
                putBytes(zos, "assets/" + ns + "/textures/item/blade.png", "anim_on".equals(ns) ? stripOn : stripOff);
                putStr(zos, "assets/" + ns + "/textures/item/blade.png.mcmeta", mcmeta);
            }
        }

        try (PackAssetSource src = new PackAssetSource()) {
            src.addZip(zip);

            // Namespace scanner counts 1 .png.mcmeta in each namespace
            Map<String, Integer> nsCounts = new java.util.TreeMap<>();
            KaizerConverterPlugin.collectNamespaces(src, nsCounts);
            assertEquals(1, nsCounts.getOrDefault("anim_on", 0));
            assertEquals(1, nsCounts.getOrDefault("anim_off", 0));

            // 1. Per-namespace disable: anim_on stays animated (_f0.png), anim_off becomes static (.png)
            var optsPerNs = new J2BPackBuilder.J2BOptions(
                    true, Set.of("anim_off"), true, true, true, true, true, true, true, true);
            J2BPackBuilder b1 = new J2BPackBuilder(src, 32, optsPerNs);
            Path out1 = temp.resolve("out_per_ns");
            var sum1 = b1.build(out1, 1, List.of(), List.of(), temp, temp, new ReportWriter("ns1"));
            try (ZipFile zf = new ZipFile(sum1.mcpackPath().toFile())) {
                long animFrameEntries = zf.stream().map(ZipEntry::getName)
                        .filter(n -> n.startsWith("textures/zmodels/s_") && n.endsWith("_f0.png")).count();
                long staticEntries = zf.stream().map(ZipEntry::getName)
                        .filter(n -> n.startsWith("textures/zmodels/s_") && n.endsWith(".png") && !n.contains("_f")).count();
                assertEquals(1, animFrameEntries, "Only anim_on should keep animated frames");
                assertEquals(1, staticEntries, "anim_off must bake to a single static atlas");
            }

            // 2. Global disable: neither item produces animated frames
            var optsGlobalOff = new J2BPackBuilder.J2BOptions(
                    false, Set.of(), true, true, true, true, true, true, true, true);
            J2BPackBuilder b2 = new J2BPackBuilder(src, 32, optsGlobalOff);
            Path out2 = temp.resolve("out_global_off");
            var sum2 = b2.build(out2, 1, List.of(), List.of(), temp, temp, new ReportWriter("ns2"));
            try (ZipFile zf = new ZipFile(sum2.mcpackPath().toFile())) {
                long animFrameEntries = zf.stream().map(ZipEntry::getName)
                        .filter(n -> n.startsWith("textures/zmodels/s_") && n.endsWith("_f0.png")).count();
                long staticEntries = zf.stream().map(ZipEntry::getName)
                        .filter(n -> n.startsWith("textures/zmodels/s_") && n.endsWith(".png") && !n.contains("_f")).count();
                assertEquals(0, animFrameEntries, "Global animated-textures=false must disable all item frames");
                assertEquals(2, staticEntries, "Both items must bake to static atlases");
            }
        }
    }

    private static byte[] makeDistinctFrameStripPng(int size, int frames, int r0, int g0, int b0) throws Exception {
        BufferedImage img = new BufferedImage(size, size * frames, BufferedImage.TYPE_INT_ARGB);
        for (int f = 0; f < frames; f++) {
            int argb = new Color((r0 + f * 45) & 0xFF, (g0 + f * 30) & 0xFF, (b0 + f * 25) & 0xFF).getRGB();
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    img.setRGB(x, f * size + y, argb);
                }
            }
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(img, "PNG", bos);
        return bos.toByteArray();
    }

    @Test
    void compactPngEncoderIsPixelExactAndSmallerAcrossColorModes() throws Exception {
        int[][] cases = {{64, 64, 2}, {64, 64, 4}, {64, 64, 12}, {64, 64, 120}, {48, 48, 400}, {48, 48, 401}};
        for (int[] c : cases) {
            int w = c[0], h = c[1], mode = c[2];
            BufferedImage src = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int idx = (y * 7 + x * 3) % Math.min(mode, 256);
                    int argb;
                    if (mode == 2) {
                        argb = ((x ^ y) & 1) == 0 ? 0xFF102030 : 0x00123456;
                    } else if (mode <= 12) {
                        int a = idx == 0 ? 0 : (idx == 1 ? 128 : 255);
                        argb = (a << 24) | ((idx * 20) << 16) | ((255 - idx * 15) << 8) | ((idx * 31) & 0xFF);
                    } else if (mode == 120) {
                        argb = (0xFF << 24) | ((idx * 2) << 16) | ((240 - idx * 2) << 8) | ((idx * 5) & 0xFF);
                    } else if (mode == 400) {
                        // Opaque >256 colors
                        argb = (0xFF << 24) | (((x * 5) & 0xFF) << 16) | (((y * 5) & 0xFF) << 8) | (((x + y) * 3) & 0xFF);
                    } else {
                        // Semi-transparent + >256 colors
                        int a = (x + y < 20) ? 0 : ((x % 2 == 0) ? 160 : 255);
                        argb = (a << 24) | (((x * 5) & 0xFF) << 16) | (((y * 5) & 0xFF) << 8) | (((x + y) * 3) & 0xFF);
                    }
                    src.setRGB(x, y, argb);
                }
            }
            byte[] compact = CompactPngEncoder.encode(src);
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(compact));
            assertNotNull(decoded, "Failed to decode compact PNG for mode " + mode);
            assertEquals(w, decoded.getWidth());
            assertEquals(h, decoded.getHeight());
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int p1 = src.getRGB(x, y);
                    int p2 = decoded.getRGB(x, y);
                    if (((p1 >>> 24) & 0xFF) == 0) {
                        assertEquals(0, (p2 >>> 24) & 0xFF, "Transparent alpha mismatch at " + x + "," + y);
                    } else {
                        assertEquals(p1, p2, "Pixel mismatch at " + x + "," + y + " mode=" + mode);
                    }
                }
            }
            if (mode <= 120) {
                ByteArrayOutputStream legacy = new ByteArrayOutputStream();
                ImageIO.write(src, "PNG", legacy);
                assertTrue(compact.length < legacy.size(),
                        "Compact PNG should beat ImageIO for " + mode + " colors: " + compact.length + " vs " + legacy.size());
            }
        }
    }

    @Test
    void textureStitcherUsesTightAlign4Bounds() {
        TextureStitcher stitcher = new TextureStitcher();
        for (int i = 0; i < 3; i++) {
            stitcher.add("ns:tex_" + i, new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB));
        }
        TextureStitcher.StitchedAtlas atlas = stitcher.stitch(false);
        assertEquals(0, atlas.width() % 4);
        assertEquals(0, atlas.height() % 4);
        // 3x 64x64 sprites must NOT blow up to 256x256
        assertTrue((long) atlas.width() * atlas.height() <= 192 * 128,
                "Expected tight bounds instead of pow2 blowup, got " + atlas.width() + "x" + atlas.height());
        assertEquals(3, atlas.sprites().size());
        for (TextureStitcher.SpriteRect r : atlas.sprites().values()) {
            assertTrue(r.x() + r.width() <= atlas.width());
            assertTrue(r.y() + r.height() <= atlas.height());
        }
    }

    @Test
    void j2bPackDeduplicatesTexturesGeosAnimsAndUsesOptimalZip(@TempDir Path temp) throws Exception {
        Path zip = temp.resolve("dedup_pack.zip");
        byte[] swordPng = makeDistinctFrameStripPng(16, 1, 210, 40, 40);
        byte[] unusedParticlePng = makeDistinctFrameStripPng(32, 1, 90, 90, 240);
        // Same cube + UV geometry + display used by two separate items; one has an unused particle texture ref
        String modelA = "{\"textures\":{\"0\":\"dedup:item/blade\",\"particle\":\"dedup:item/unused_particle\"},"
                + "\"display\":{\"thirdperson_righthand\":{\"rotation\":[0,90,45],\"translation\":[0,4,2],\"scale\":[1,1,1]}},"
                + "\"elements\":[{\"from\":[2,2,2],\"to\":[14,14,14],\"faces\":{\"north\":{\"uv\":[0,0,16,16],\"texture\":\"#0\"}}}]}";
        String modelB = "{\"textures\":{\"0\":\"dedup:item/blade\"},"
                + "\"display\":{\"thirdperson_righthand\":{\"rotation\":[0,90,45],\"translation\":[0,4,2],\"scale\":[1,1,1]}},"
                + "\"elements\":[{\"from\":[2,2,2],\"to\":[14,14,14],\"faces\":{\"north\":{\"uv\":[0,0,16,16],\"texture\":\"#0\"}}}]}";
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            putStr(zos, "assets/dedup/items/sword_a.json",
                    "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"dedup:item/sword_a\"}}");
            putStr(zos, "assets/dedup/items/sword_b.json",
                    "{\"model\":{\"type\":\"minecraft:model\",\"model\":\"dedup:item/sword_b\"}}");
            putStr(zos, "assets/dedup/models/item/sword_a.json", modelA);
            putStr(zos, "assets/dedup/models/item/sword_b.json", modelB);
            putBytes(zos, "assets/dedup/textures/item/blade.png", swordPng);
            putBytes(zos, "assets/dedup/textures/item/unused_particle.png", unusedParticlePng);
        }

        try (PackAssetSource src = new PackAssetSource()) {
            src.addZip(zip);
            Path outDir = temp.resolve("out");
            var sum = new J2BPackBuilder(src, 32).build(outDir, 1, List.of(), List.of(), temp, temp, new ReportWriter("dedup"));
            try (ZipFile zf = new ZipFile(sum.mcpackPath().toFile())) {
                long zicons = zf.stream().map(ZipEntry::getName).filter(n -> n.startsWith("textures/zicons/") && n.endsWith(".png")).count();
                long zmodels = zf.stream().map(ZipEntry::getName).filter(n -> n.startsWith("textures/zmodels/") && n.endsWith(".png")).count();
                long geos = zf.stream().map(ZipEntry::getName)
                        .filter(n -> n.startsWith("models/entity/")
                                && !n.contains("kaizer_item_display")
                                && !n.contains("kz_spear_2d"))
                        .count();
                assertEquals(1, zicons, "Identical icons must dedup to 1 PNG");
                assertEquals(1, zmodels, "Identical models (with unused particle skipped) must dedup to 1 PNG");
                assertEquals(1, geos, "Identical 3D item geometries must dedup to 1 .geo.json");

                // PNGs must be STORED, JSONs DEFLATED + compact
                ZipEntry pngEntry = zf.stream().filter(e -> e.getName().startsWith("textures/zicons/")).findFirst().orElseThrow();
                assertEquals(ZipEntry.STORED, pngEntry.getMethod(), "PNG assets should use ZipEntry.STORED");

                ZipEntry manEntry = zf.getEntry("manifest.json");
                assertNotNull(manEntry);
                assertEquals(ZipEntry.DEFLATED, manEntry.getMethod());
                String manStr = new String(zf.getInputStream(manEntry).readAllBytes(), StandardCharsets.UTF_8);
                assertFalse(manStr.contains("\n  "), "Pack JSON must be compact");

                ZipEntry animEntry = zf.getEntry("animations/kaizer_j2b.animation.json");
                assertNotNull(animEntry);
                JsonObject anims = JsonParser.parseString(
                        new String(zf.getInputStream(animEntry).readAllBytes(), StandardCharsets.UTF_8))
                        .getAsJsonObject().getAsJsonObject("animations");
                // Shared animations (disable + display_entity + max 5 display presets, NOT 12 per-item duplicates)
                assertTrue(anims.size() <= 7, "Display animations should deduplicate across identical items, got " + anims.size());
            }
        }
    }

    @Test
    void backupManagerPrunesToMaxTwoAndConfigUpgrades(@TempDir Path temp) throws Exception {
        Path pluginsDir = temp.resolve("plugins");
        Path dataDir = pluginsDir.resolve("KaizerConverter");
        Path outputDir = dataDir.resolve("output");
        Files.createDirectories(dataDir.resolve("backups"));
        Files.createDirectories(outputDir);

        BackupManager bm = new BackupManager(pluginsDir, dataDir, outputDir);
        for (int i = 1; i <= 5; i++) {
            Path b = bm.backupsDir().resolve("backup-20261216-10000" + i);
            Files.createDirectories(b);
            Files.writeString(b.resolve("kaizerj2b.mcpack"), "v" + i, StandardCharsets.UTF_8);
            Files.setLastModifiedTime(b, FileTime.fromMillis(1_700_000_000_000L + i * 1000L));
        }

        int pruned = bm.pruneOldBackups(2);
        assertEquals(3, pruned);
        List<BackupManager.BackupInfo> remaining = bm.listBackups();
        assertEquals(2, remaining.size());
        assertEquals("backup-20261216-100005", remaining.get(0).name());
        assertEquals("backup-20261216-100004", remaining.get(1).name());

        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("config-version", 3);
        cfg.set("backup.max-backups", 5);
        YamlConfiguration def = new YamlConfiguration();
        def.set("config-version", ConfigUpgrade.VERSION);
        def.set("backup.max-backups", ConfigUpgrade.DEFAULT_MAX_BACKUPS);
        cfg.setDefaults(def);
        List<String> changes = ConfigUpgrade.apply(cfg);
        assertEquals(2, cfg.getInt("backup.max-backups"));
        assertEquals(ConfigUpgrade.VERSION, cfg.getInt("config-version"));
        assertTrue(changes.stream().anyMatch(s -> s.contains("backup.max-backups 5 -> 2")));
    }

    @Test
    void spyglassInHandMapsToSpyglassAndBbModelUses19BitBitmask(@TempDir Path temp) throws Exception {
        // 1. Vanilla spyglass_in_hand.json overrides must map to minecraft:spyglass (never minecraft:spyglass_in_hand)
        Path zip = temp.resolve("spyglass_in_hand.zip");
        byte[] tex = makeDistinctFrameStripPng(16, 1, 80, 180, 240);
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            putStr(zos, "assets/minecraft/models/item/spyglass_in_hand.json",
                    "{\"overrides\":[{\"predicate\":{\"custom_model_data\":77},\"model\":\"custom:item/magic_lens\"}]}");
            putStr(zos, "assets/custom/models/item/magic_lens.json",
                    "{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"custom:item/magic_lens\"}}");
            putBytes(zos, "assets/custom/textures/item/magic_lens.png", tex);
        }

        try (PackAssetSource src = new PackAssetSource()) {
            src.addZip(zip);
            var sum = new J2BPackBuilder(src, 32).build(
                    temp.resolve("out"), 1, List.of(), List.of(), temp, temp, new ReportWriter("spy"));
            JsonObject mapRoot = JsonParser.parseString(Files.readString(sum.itemMappingsPath())).getAsJsonObject();
            JsonObject items = mapRoot.getAsJsonObject("items");
            assertFalse(items.has("minecraft:spyglass_in_hand"), "Unknown Java item spyglass_in_hand must never be emitted");
            assertTrue(items.has("minecraft:spyglass"), "spyglass_in_hand overrides must map to minecraft:spyglass");
        }

        // 2. BbModelConverter with 22 animations must split 19-bit per word across kaizer:a0 and kaizer:a1 (< 1M)
        Path bbDir = temp.resolve("bb19");
        Files.createDirectories(bbDir);
        JsonObject bb = new JsonObject();
        bb.addProperty("model_identifier", "bit19_boss");
        JsonArray anims = new JsonArray();
        for (int i = 0; i < 22; i++) {
            JsonObject a = new JsonObject();
            a.addProperty("name", "anim_" + i);
            a.addProperty("length", 0.5);
            anims.add(a);
        }
        bb.add("animations", anims);
        JsonObject el = new JsonObject();
        el.addProperty("uuid", "c1");
        JsonArray from = new JsonArray(); from.add(-4); from.add(0); from.add(-4);
        JsonArray to = new JsonArray(); to.add(4); to.add(8); to.add(4);
        el.add("from", from); el.add("to", to);
        el.add("faces", new JsonObject());
        JsonArray els = new JsonArray(); els.add(el);
        bb.add("elements", els);
        JsonObject grp = new JsonObject();
        grp.addProperty("uuid", "g1");
        grp.addProperty("name", "root");
        JsonArray children = new JsonArray(); children.add("c1");
        grp.add("children", children);
        JsonArray outliner = new JsonArray(); outliner.add(grp);
        bb.add("outliner", outliner);
        Files.writeString(bbDir.resolve("bit19_boss.bbmodel"), bb.toString(), StandardCharsets.UTF_8);

        Map<String, byte[]> zipFiles = new java.util.LinkedHashMap<>();
        kz.kaizerconverter.model.BbModelConverter.convertAll(List.of(bbDir), zipFiles, new ReportWriter("bb19"));
        String acKey = zipFiles.keySet().stream().filter(k -> k.startsWith("animation_controllers/")).findFirst().orElseThrow();
        String acTxt = new String(zipFiles.get(acKey), StandardCharsets.UTF_8);
        assertTrue(acTxt.contains("q.property('kaizer:a0') / 262144"), "19th animation uses bit 18 (262144)");
        assertTrue(acTxt.contains("q.property('kaizer:a1') / 1"), "20th animation spills to kaizer:a1 bit 0");
        assertTrue(acTxt.contains("q.property('kaizer:a1') / 4"), "22nd animation uses kaizer:a1 bit 2");
        assertFalse(acTxt.contains("524288"), "Bitmask divisor must stay < 19 bits");
    }

    /** Older Geyser builds read every zip entry whose name contains "manifest.json" as the pack manifest. */
    private static void assertOnlyRootManifest(ZipFile zf) {
        zf.stream().map(ZipEntry::getName).filter(n -> n.contains("manifest.json"))
                .forEach(n -> assertEquals("manifest.json", n, "extra manifest-like entry breaks Geyser: " + n));
    }
}
