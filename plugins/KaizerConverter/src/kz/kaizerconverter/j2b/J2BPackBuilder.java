package kz.kaizerconverter.j2b;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import kz.kaizerconverter.model.BbModelConverter;
import kz.kaizerconverter.pack.PackAssetSource;
import kz.kaizerconverter.render.IconPackBuilder;
import kz.kaizerconverter.render.PureJavaIconRenderer;
import kz.kaizerconverter.util.ReportWriter;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Full server-side J2B Pack Builder — generates the complete unified {@code kaizerj2b.mcpack}
 * plus Geyser v2 {@code geyser_item_mappings.json} and {@code geyser_block_mappings.json}:
 * <ul>
 *   <li>2D & 3D custom items (attachables, Bedrock 1.21.0 geometry, display animations, stitched atlases, rendered zicons)</li>
 *   <li>Custom 2D armor & 2D/3D custom Elytras ({@code attachables/elytra.json} + {@code kaizer_elytras.json})</li>
 *   <li>Custom blocks (blockstate overrides -> {@code geyser_block_mappings.json} + {@code terrain_texture.json} + block geos)</li>
 *   <li>Custom tooltips ({@code textures/kz_tt/} + {@code kaizer_tooltips.json} for {@code BedrockTooltipBridge})</li>
 *   <li>Custom sounds ({@code sound_definitions.json}) & merged locales ({@code texts/en_US.lang})</li>
 *   <li>BetterModel / ModelEngine {@code .bbmodel} 1-Entity Bedrock models ({@code kaizer_models.json} + {@code km_*})</li>
 * </ul>
 */
public final class J2BPackBuilder {

    public record BuildSummary(
            int items2D,
            int items3D,
            int armors,
            int elytras,
            int blocks,
            int tooltips,
            int sounds,
            int bbmodels,
            Path mcpackPath,
            Path itemMappingsPath,
            Path blockMappingsPath
    ) {}

    /** Per-run Bedrock J2B conversion toggles configured in {@code config.yml} or {@code /kconvert}. */
    public record J2BOptions(
            boolean animatedTextures,
            Set<String> disabledAnimationNamespaces,
            boolean armorElytra,
            boolean customBlocks,
            boolean bitmapFonts,
            boolean customSounds,
            boolean moreRowsChests,
            boolean bedrockHex,
            boolean hideBackCosmeticsFp,
            boolean customTooltips
    ) {
        public static final J2BOptions DEFAULTS = new J2BOptions(
                true, Set.of(), true, true, true, true, true, true, true, true);

        public boolean allowAnimForNamespace(String ns) {
            if (!animatedTextures) return false;
            if (ns == null || ns.isEmpty() || disabledAnimationNamespaces == null || disabledAnimationNamespaces.isEmpty()) {
                return true;
            }
            return !disabledAnimationNamespaces.contains(ns.toLowerCase(Locale.ROOT));
        }

        public String cacheKey() {
            List<String> sorted = new ArrayList<>(disabledAnimationNamespaces == null ? Set.of() : disabledAnimationNamespaces);
            Collections.sort(sorted);
            return (animatedTextures ? "1" : "0")
                    + (armorElytra ? "1" : "0")
                    + (customBlocks ? "1" : "0")
                    + (bitmapFonts ? "1" : "0")
                    + (customSounds ? "1" : "0")
                    + (moreRowsChests ? "1" : "0")
                    + (bedrockHex ? "1" : "0")
                    + (hideBackCosmeticsFp ? "1" : "0")
                    + (customTooltips ? "1" : "0")
                    + "|noanim:" + String.join(",", sorted);
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final Gson COMPACT = new GsonBuilder().disableHtmlEscaping().create();

    private final PackAssetSource assets;
    private final int iconSize;
    private final J2BOptions options;

    public J2BPackBuilder(PackAssetSource assets, int iconSize) {
        this(assets, iconSize, J2BOptions.DEFAULTS);
    }

    public J2BPackBuilder(PackAssetSource assets, int iconSize, J2BOptions options) {
        this.assets = assets;
        this.iconSize = iconSize;
        this.options = options != null ? options : J2BOptions.DEFAULTS;
    }

    public BuildSummary build(
            Path outputDir,
            int patchVersion,
            List<ServerItemInspector.InspectedItem> liveItems,
            List<Path> bbmodelDirs,
            ReportWriter report
    ) throws IOException {
        return build(outputDir, patchVersion, liveItems, bbmodelDirs, null, null, report);
    }

    public BuildSummary build(
            Path outputDir,
            int patchVersion,
            List<ServerItemInspector.InspectedItem> liveItems,
            List<Path> bbmodelDirs,
            Path pluginsDir,
            Path kaizerCoreDir,
            ReportWriter report
    ) throws IOException {
        Files.createDirectories(outputDir);
        Path mcpackPath = outputDir.resolve("kaizerj2b.mcpack");
        Path itemMappingsPath = outputDir.resolve("geyser_item_mappings.json");
        Path blockMappingsPath = outputDir.resolve("geyser_block_mappings.json");

        PureJavaIconRenderer iconRenderer = new PureJavaIconRenderer(assets, iconSize);
        Map<String, ServerItemInspector.InspectedItem> liveByModel = ServerItemInspector.indexByModel(liveItems);
        Map<String, ServerItemInspector.InspectedItem> liveByCmd = ServerItemInspector.indexByCmd(liveItems);

        // Output accumulators (written cleanly to zip at the end)
        Map<String, byte[]> zipFiles = new LinkedHashMap<>();
        Map<String, String> itemTextureAtlas = new LinkedHashMap<>();
        Map<String, String> terrainTextureAtlas = new LinkedHashMap<>();
        JsonObject allItemAnims = new JsonObject();
        JsonObject geyserItemsByBase = new JsonObject();
        JsonObject geyserBlocks = new JsonObject();
        JsonArray elytrasArr = new JsonArray();
        JsonArray tooltipPartsArr = new JsonArray();
        Map<String, String> iconManifestModels = new LinkedHashMap<>();
        Map<String, String> iconManifestCmds = new LinkedHashMap<>();

        int items2D = 0, items3D = 0, armors = 0, elytras = 0, blocks = 0, tooltips = 0, sounds = 0;
        int[] stitchSeq = {0};
        int[] animSeq = {0};

        // Track already-processed models/ids & content-hash dedup caches
        Set<String> seenBedrockIds = new LinkedHashSet<>();
        Set<String> writtenAnimRcs = new LinkedHashSet<>();
        Map<String, String> ziconByHash = new HashMap<>();
        Map<String, String> zmodelByHash = new HashMap<>();
        Map<String, String> geoByHash = new HashMap<>();
        Map<String, String> animByBody = new HashMap<>();
        List<String> bowIds = new ArrayList<>();
        List<String> crossbowIds = new ArrayList<>();
        List<String> shieldIds = new ArrayList<>();
        List<String> tridentIds = new ArrayList<>();
        List<String> spear3DIds = new ArrayList<>();
        boolean has2DSpears = false;
        allItemAnims.add("animation.kaizer_j2b.disable", AttachableBuilder.disableAnimation());
        allItemAnims.add(AttachableBuilder.DISPLAY_ENTITY_ANIM, AttachableBuilder.buildDisplayAnimation("tp_m", null));

        // ──────────────── 1. CUSTOM ITEMS (1.21.4+ client items + live inspected items) ────────────────
        for (String itemId : assets.listClientItemIds()) {
            String[] nsKey = PackAssetSource.splitId(itemId);
            // Skip vanilla overrides (handled in CMD step), BetterModel/ModelEngine internal bone items,
            // and internal wardrobe/emote dummy items (player_model / humanoid_equipment).
            if ("minecraft".equals(nsKey[0]) || "bettermodel".equals(nsKey[0]) || "modelengine".equals(nsKey[0])) continue;
            // Skip ItemsAdder internal player-skin emote & humanoid-equipment helper models (not real items)
            if ("_iainternal".equals(nsKey[0])
                    && (nsKey[1].startsWith("player_model") || nsKey[1].startsWith("humanoid_equipment"))) {
                continue;
            }

            Optional<JsonObject> opt = assets.readClientItem(itemId);
            if (opt.isEmpty()) continue;
            JsonObject root = opt.get();
            if (!root.has("model") || !root.get("model").isJsonObject()) continue;
            JsonObject modelDef = root.getAsJsonObject("model");

            ServerItemInspector.InspectedItem live = liveByModel.get(itemId);
            String baseItem = live != null ? live.baseMaterial() : guessBaseItem(itemId, modelDef);
            String displayName = live != null ? live.displayName() : ServerItemInspector.prettifyId(itemId);
            String kzId = "kz_" + IconPackBuilder.shortHash(itemId);
            String bedrockId = "kaizer_j2b:" + kzId;
            if (!seenBedrockIds.add(bedrockId)) continue;

            // Render crisp GUI icon (2D or 3D)
            Optional<PureJavaIconRenderer.RenderResult> rendered = iconRenderer.renderItemModelDef(modelDef, itemId);
            if (rendered.isEmpty()) {
                report.warn("J2B item skipped (no renderable model/texture): " + itemId);
                continue;
            }

            String primaryModelRef = extractPrimaryModelRef(modelDef);
            boolean is3D = rendered.get().is3D();
            String iconTexPath = registerDedupPng(
                    "textures/zicons/" + kzId, rendered.get().toPngBytes(), ziconByHash, zipFiles);
            itemTextureAtlas.put(kzId, iconTexPath);
            iconManifestModels.put(itemId, iconTexPath);

            // Handle Elytra specially (BedrockElytraBridge keeps worn chestplate as vanilla minecraft:elytra for real flight,
            // while we STILL emit the minecraft:elytra Geyser v2 item mapping below so custom icons render in /ce, chests & inventory!)
            boolean isElytra = (live != null && live.isElytra()) || "minecraft:elytra".equals(baseItem);
            if (options.armorElytra() && isElytra) {
                elytras++;
                int eid = elytras;
                JsonObject eObj = new JsonObject();
                eObj.addProperty("id", eid);
                eObj.addProperty("key", "modern|" + baseItem + "|Some(\"" + itemId + "\")");
                eObj.addProperty("item_model", itemId);
                if (live != null && live.equipmentAsset() != null) eObj.addProperty("equipment_asset", live.equipmentAsset());
                else eObj.add("equipment_asset", JsonNull.INSTANCE);
                eObj.add("custom_model_data", JsonNull.INSTANCE);
                eObj.addProperty("base_item", baseItem);
                eObj.addProperty("is_3d", is3D);
                eObj.addProperty("frames", 1);
                eObj.addProperty("icon_texture", iconTexPath);
                eObj.addProperty("_iconTex", iconTexPath);
                elytrasArr.add(eObj);

                // If 3D elytra wings, build chest-worn body-bound geometry & stitched texture
                if (is3D && primaryModelRef != null) {
                    ResolvedModelData rmd = resolveModelData(primaryModelRef);
                    if (rmd != null && rmd.elements != null) {
                        boolean allowAnim = options.allowAnimForNamespace(PackAssetSource.splitId(itemId)[0])
                                && options.allowAnimForNamespace(PackAssetSource.splitId(primaryModelRef)[0]);
                        TextureStitcher.StitchedAtlas atlas = stitchModelTextures(rmd.textures, rmd.elements, allowAnim);
                        List<String> texFrames = registerAtlasFrames(
                                atlas, "textures/zmodels/s_ely_", new int[]{eid - 1}, zmodelByHash, zipFiles);
                        if (texFrames.size() > 1) {
                            JsonArray tf = new JsonArray();
                            for (String fp : texFrames) tf.add(fp);
                            eObj.addProperty("frames", texFrames.size());
                            eObj.add("_texFrames", tf);
                            eObj.addProperty("_texBase", texFrames.get(0));
                            eObj.addProperty("_fps", Math.max(1.0, Math.min(20.0, 20.0 / atlas.frametimeTicks())));
                        } else {
                            eObj.addProperty("_tex", texFrames.get(0));
                        }
                        String geoId = registerItemGeometry(
                                "geometry.kaizer_j2b.ew_" + kzId,
                                "models/entity/ew_" + kzId + ".geo.json",
                                BedrockGeometryBuilder.buildElytraGeometry(
                                        "geometry.kaizer_j2b.ew_" + kzId, rmd.elements, rmd.textures, atlas, rmd.display),
                                geoByHash, zipFiles);
                        eObj.addProperty("_geo", geoId);
                    }
                } else if (live != null && live.equipmentAsset() != null) {
                    String wingTex = copyEquipmentTexture(live.equipmentAsset(), "wings", zipFiles);
                    if (wingTex != null) eObj.addProperty("_tex", wingTex);
                }
            }

            // Handle Custom Armor attachable
            boolean mappedArmor = false;
            if (options.armorElytra() && !isElytra && live != null && live.isArmor() && live.equipmentAsset() != null) {
                String layer = "legs".equals(live.equipSlot()) ? "humanoid_leggings" : "humanoid";
                String armorTex = copyEquipmentTexture(live.equipmentAsset(), layer, zipFiles);
                if (armorTex != null) {
                    JsonObject att = AttachableBuilder.armorAttachable(bedrockId, live.equipSlot(), armorTex);
                    zipFiles.put("attachables/" + kzId + ".attachable.json",
                            COMPACT.toJson(att).getBytes(StandardCharsets.UTF_8));
                    armors++;
                    mappedArmor = true;
                }
            }

            // Handle 3D item geometry + attachable + exact hand/head/bow/trident/spear animations + multi-frame textures
            boolean isBowOnly = "minecraft:bow".equals(baseItem);
            boolean isCrossbow = "minecraft:crossbow".equals(baseItem);
            boolean isBow = isBowOnly || isCrossbow;
            boolean isShield = "minecraft:shield".equals(baseItem);
            boolean isTrident = "minecraft:trident".equals(baseItem);
            boolean isSpear = baseItem.endsWith("_spear");
            boolean mapped2DSpear = false;
            boolean mapped3DSpear = false;

            if (!isElytra && !mappedArmor && is3D && primaryModelRef != null) {
                ResolvedModelData rmd = resolveModelData(primaryModelRef);
                if (rmd != null && rmd.elements != null && !rmd.elements.isEmpty()) {
                    boolean allowAnim = options.allowAnimForNamespace(PackAssetSource.splitId(itemId)[0])
                            && options.allowAnimForNamespace(PackAssetSource.splitId(primaryModelRef)[0]);
                    TextureStitcher.StitchedAtlas atlas = stitchModelTextures(rmd.textures, rmd.elements, allowAnim);
                    List<String> texFrames = registerAtlasFrames(
                            atlas, "textures/zmodels/s_", stitchSeq, zmodelByHash, zipFiles);
                    String rcId = "controller.render.kaizer_j2b_item_default";
                    if (texFrames.size() > 1) {
                        String afKey = "kaizer_j2b_af_" + texFrames.size() + "_" + atlas.frametimeTicks();
                        rcId = "controller.render." + afKey;
                        if (writtenAnimRcs.add(afKey)) {
                            zipFiles.put("render_controllers/" + afKey + ".render_controllers.json",
                                    COMPACT.toJson(AttachableBuilder.animatedItemRenderController(
                                            rcId, texFrames.size(), atlas.frametimeTicks())).getBytes(StandardCharsets.UTF_8));
                        }
                    }

                    String geoId = registerItemGeometry(
                            "geometry.kaizer_j2b." + kzId,
                            "models/entity/" + kzId + ".geo.json",
                            BedrockGeometryBuilder.buildItemGeometry(
                                    "geometry.kaizer_j2b." + kzId, rmd.elements, rmd.textures, atlas, rmd.display),
                            geoByHash, zipFiles);

                    boolean hideFpOff = options.hideBackCosmeticsFp() && isBackCosmetic(itemId, rmd.display);
                    boolean isFurniture = isFurnitureItem(itemId, baseItem, hideFpOff);
                    String tpM = registerDisplayAnim("tp_m", AttachableBuilder.buildDisplayAnimation("tp_m", isFurniture ? null : rmd.display), allItemAnims, animByBody, animSeq);
                    String tpO = registerDisplayAnim("tp_o", AttachableBuilder.buildDisplayAnimation("tp_o", rmd.display), allItemAnims, animByBody, animSeq);
                    String tpH = registerDisplayAnim("tp_h", AttachableBuilder.buildDisplayAnimation("tp_h", rmd.display), allItemAnims, animByBody, animSeq);
                    String fpM = registerDisplayAnim("fp_m", AttachableBuilder.buildDisplayAnimation("fp_m", rmd.display), allItemAnims, animByBody, animSeq);
                    String fpO = hideFpOff
                            ? "animation.kaizer_j2b.disable"
                            : registerDisplayAnim("fp_o", AttachableBuilder.buildDisplayAnimation("fp_o", rmd.display), allItemAnims, animByBody, animSeq);

                    String fpBp = null, tpTrM = null, tpTrO = null, fpTr = null;
                    String tpSpM = null, tpSpO = null, fpSp = null;
                    if (isBow) {
                        fpBp = registerDisplayAnim("fp_bp", AttachableBuilder.buildDisplayAnimation("fp_bp", rmd.display), allItemAnims, animByBody, animSeq);
                    } else if (isTrident) {
                        tpTrM = registerDisplayAnim("tp_tr_m", AttachableBuilder.buildDisplayAnimation("tp_tr_m", rmd.display), allItemAnims, animByBody, animSeq);
                        tpTrO = registerDisplayAnim("tp_tr_o", AttachableBuilder.buildDisplayAnimation("tp_tr_o", rmd.display), allItemAnims, animByBody, animSeq);
                        fpTr = registerDisplayAnim("fp_tr", AttachableBuilder.buildDisplayAnimation("fp_tr", rmd.display), allItemAnims, animByBody, animSeq);
                    } else if (isSpear) {
                        tpSpM = registerDisplayAnim("tp_sp_m", AttachableBuilder.buildDisplayAnimation("tp_sp_m", rmd.display), allItemAnims, animByBody, animSeq);
                        tpSpO = registerDisplayAnim("tp_sp_o", AttachableBuilder.buildDisplayAnimation("tp_sp_o", rmd.display), allItemAnims, animByBody, animSeq);
                        fpSp = registerDisplayAnim("fp_sp", AttachableBuilder.buildDisplayAnimation("fp_sp", rmd.display), allItemAnims, animByBody, animSeq);
                        mapped3DSpear = true;
                        spear3DIds.add(bedrockId);
                    }

                    JsonObject att = AttachableBuilder.item3DAttachable(
                            bedrockId, geoId, texFrames, rcId,
                            tpM, tpO, tpH, fpM, fpO, fpBp, tpTrM, tpTrO, fpTr,
                            tpSpM, tpSpO, fpSp);
                    zipFiles.put("attachables/" + kzId + ".attachable.json",
                            COMPACT.toJson(att).getBytes(StandardCharsets.UTF_8));
                    items3D++;
                } else {
                    items2D++;
                }
            } else if (!isElytra && !mappedArmor && isSpear) {
                // 2D Custom Spear: bind 32x32 texture_meshes spear attachable for native hold/spin-charge/jab/recoil!
                String spearTex = copySpearInHandTexture(modelDef, primaryModelRef, itemId, kzId, iconTexPath, zipFiles);
                JsonObject att = AttachableBuilder.spear2DAttachable(bedrockId, spearTex);
                zipFiles.put("attachables/" + kzId + ".attachable.json",
                        COMPACT.toJson(att).getBytes(StandardCharsets.UTF_8));
                has2DSpears = true;
                mapped2DSpear = true;
                items2D++;
            } else if (!isElytra && !mappedArmor) {
                items2D++;
            }

            if (isBowOnly) bowIds.add(bedrockId);
            if (isCrossbow) crossbowIds.add(bedrockId);
            if (isShield) shieldIds.add(bedrockId);
            if (isTrident) tridentIds.add(bedrockId);

            // Add Geyser v2 mapping entry
            JsonObject entry = new JsonObject();
            entry.addProperty("type", "definition");
            entry.addProperty("bedrock_identifier", bedrockId);
            entry.addProperty("display_name", displayName);
            JsonObject opts = new JsonObject();
            JsonObject icons = new JsonObject();
            icons.addProperty("default", kzId);
            opts.add("icons", icons);
            opts.addProperty("allow_offhand", true);
            if (isBow || isTrident || isSpear || (!is3D && !isElytra && isHandheldModel(primaryModelRef))) {
                opts.addProperty("display_handheld", true);
            }
            if (mapped2DSpear || mapped3DSpear) {
                JsonArray tags = new JsonArray();
                tags.add("minecraft:is_spear");
                if (mapped2DSpear) {
                    tags.add("kaizer:spear_2d");
                    tags.add("kaizer:spear_" + spearTier(baseItem));
                }
                opts.add("tags", tags);
                entry.add("components", buildSpearComponents());
            }
            if (mappedArmor && live != null && live.equipSlot() != null) {
                opts.addProperty("armor_type", switch (live.equipSlot()) {
                    case "head" -> "helmet";
                    case "chest" -> "chestplate";
                    case "legs" -> "leggings";
                    case "feet" -> "boots";
                    default -> "chestplate";
                });
            }
            entry.add("bedrock_options", opts);
            entry.addProperty("model", itemId);
            addGeyserItemEntry(geyserItemsByBase, baseItem, entry);
        }

        // ──────────────── 2. CUSTOM_MODEL_DATA ITEMS (ItemsAdder 4 overlays + MMOItems range_dispatch + legacy overrides) ────────────────
        IaArmorIndex iaArmors = IaArmorIndex.scan(pluginsDir);
        Map<String, Map<Integer, String>> cmdItemsByBase = new LinkedHashMap<>();
        Map<String, Map<Integer, String>> cmdGuiIconsByBase = new LinkedHashMap<>();
        List<String> cmdConflicts = new ArrayList<>();

        // 2A. 1.21.4+ assets/minecraft/items/*.json (merge ALL layers so both root MMOItems AND ia_overlay_* ItemsAdder are included!)
        for (String itemId : assets.listClientItemIds()) {
            String[] nsKey = PackAssetSource.splitId(itemId);
            if (!"minecraft".equals(nsKey[0])) continue;
            String normStem = normalizeVanillaItemStem(nsKey[1]);
            if (normStem == null) continue;
            String baseItem = "minecraft:" + normStem;
            Map<Integer, String> cmdModels = cmdItemsByBase.computeIfAbsent(baseItem, k -> new LinkedHashMap<>());
            Map<Integer, String> cmdGuiIcons = cmdGuiIconsByBase.computeIfAbsent(baseItem, k -> new LinkedHashMap<>());
            for (JsonObject layerObj : assets.readAllJsonLayers("assets/minecraft/items/" + nsKey[1] + ".json")) {
                if (layerObj.has("model") && layerObj.get("model").isJsonObject()) {
                    // Conflicts are judged per document: overlays legitimately repeat the same CMD per MC version.
                    Map<Integer, String> layerModels = new LinkedHashMap<>();
                    List<String> layerConflicts = new ArrayList<>();
                    collectCmdRangeDispatch(layerObj.getAsJsonObject("model"), layerModels, cmdGuiIcons, layerConflicts);
                    layerModels.forEach(cmdModels::putIfAbsent);
                    for (String c : layerConflicts) cmdConflicts.add(baseItem + ": " + c);
                }
            }
        }

        // 2B. Legacy assets/minecraft/models/item/*.json overrides (ItemsAdder 3 / Oraxen / pre-1.21.4 fallback)
        for (String p : assets.listAll("assets/minecraft/models/item/")) {
            if (!p.endsWith(".json")) continue;
            String matKey = p.substring("assets/minecraft/models/item/".length(), p.length() - 5);
            if (matKey.contains("/")) continue;
            String normStem = normalizeVanillaItemStem(matKey);
            if (normStem == null) continue;
            String baseItem = "minecraft:" + normStem;
            Optional<JsonObject> opt = assets.readJson(p);
            if (opt.isEmpty()) continue;
            JsonObject obj = opt.get();
            if (!obj.has("overrides") || !obj.get("overrides").isJsonArray()) continue;
            Map<Integer, String> cmdModels = cmdItemsByBase.computeIfAbsent(baseItem, k -> new LinkedHashMap<>());
            Map<Integer, String> legacyInFile = new LinkedHashMap<>();
            for (JsonElement oe : obj.getAsJsonArray("overrides")) {
                if (!oe.isJsonObject()) continue;
                JsonObject ov = oe.getAsJsonObject();
                if (!ov.has("predicate") || !ov.get("predicate").isJsonObject() || !ov.has("model")) continue;
                JsonObject pred = ov.getAsJsonObject("predicate");
                if (!pred.has("custom_model_data") || !pred.get("custom_model_data").isJsonPrimitive()) continue;
                int cmd = pred.get("custom_model_data").getAsInt();
                String targetModel = ov.get("model").getAsString();
                if (cmd > 0 && targetModel != null && !targetModel.isBlank()) {
                    // Only plain {custom_model_data} predicates can conflict; extra keys (blocking, pulling,
                    // charged ...) are state variants of the same CMD.
                    String kept = pred.size() == 1 ? legacyInFile.putIfAbsent(cmd, targetModel) : null;
                    if (kept != null && !kept.equals(targetModel)) {
                        cmdConflicts.add(baseItem + ": CMD " + cmd + " assigned twice in " + p
                                + ": kept " + kept + ", skipped " + targetModel);
                    }
                    cmdModels.putIfAbsent(cmd, targetModel);
                }
            }
        }

        // Parsed / exported / skipped CMD entries with reasons (a pack whose entries ALL get skipped must not
        // silently produce an empty item map).
        int cmdParsed = 0, cmdExported = 0, skipVanilla = 0, skipEntityBone = 0, skipDuplicate = 0, skipUnrenderable = 0;
        List<String> unrenderable = new ArrayList<>();
        Set<String> seenBaseCmd = new LinkedHashSet<>();
        for (Map.Entry<String, Map<Integer, String>> baseEntry : cmdItemsByBase.entrySet()) {
            String baseItem = baseEntry.getKey();
            for (Map.Entry<Integer, String> ce : baseEntry.getValue().entrySet()) {
                int cmd = ce.getKey();
                String targetModel = ce.getValue();
                if (cmd <= 0 || targetModel == null || targetModel.isBlank()) continue;
                cmdParsed++;
                String[] mNs = PackAssetSource.splitId(targetModel);
                if (isVanillaFallbackModel(baseItem, targetModel)) { skipVanilla++; continue; }
                // ModelEngine/BetterModel bone overrides stay exported (as in v1.2.3): Bedrock needs them to draw
                // those models as display-entity items when the native model bridge is off. IA's player-model
                // helpers never render, so they are only counted.
                if ("_iainternal".equals(mNs[0]) && mNs[1].startsWith("entity/")) { skipEntityBone++; continue; }
                if (!seenBaseCmd.add(baseItem + "|" + cmd)) { skipDuplicate++; continue; }

                String kzId = "kz_" + IconPackBuilder.shortHash(baseItem + "|" + cmd + "|" + targetModel);
                String bedrockId = "kaizer_j2b:" + kzId;
                if (!seenBedrockIds.add(bedrockId)) { skipDuplicate++; continue; }

                String guiIconModel = cmdGuiIconsByBase.getOrDefault(baseItem, Map.of()).get(cmd);
                Optional<PureJavaIconRenderer.RenderResult> rendered = (guiIconModel != null && !guiIconModel.equals(targetModel))
                        ? iconRenderer.renderModelRef(guiIconModel, null)
                        : Optional.empty();
                boolean renderedFromGuiIcon = rendered.isPresent();
                if (rendered.isEmpty()) {
                    rendered = iconRenderer.renderModelRef(targetModel, null);
                }
                if (rendered.isEmpty()) {
                    skipUnrenderable++;
                    if (unrenderable.size() < 15) unrenderable.add(baseItem + " CMD " + cmd + " -> " + targetModel);
                    continue;
                }
                cmdExported++;
                String iconTexPath = registerDedupPng(
                        "textures/zicons/" + kzId, rendered.get().toPngBytes(), ziconByHash, zipFiles);
                itemTextureAtlas.put(kzId, iconTexPath);
                iconManifestCmds.put(baseItem + "|" + cmd, iconTexPath);

                ServerItemInspector.InspectedItem live = liveByCmd.get(baseItem + "|" + cmd);
                String displayName = live != null ? live.displayName() : ServerItemInspector.prettifyId(targetModel);
                boolean is3D = renderedFromGuiIcon ? has3DElements(targetModel) : rendered.get().is3D();
                boolean isElytra = (live != null && live.isElytra()) || "minecraft:elytra".equals(baseItem);
                boolean isBowOnly = "minecraft:bow".equals(baseItem);
                boolean isCrossbow = "minecraft:crossbow".equals(baseItem);
                boolean isBow = isBowOnly || isCrossbow;
                boolean isShield = "minecraft:shield".equals(baseItem);
                boolean isTrident = "minecraft:trident".equals(baseItem);
                boolean isSpear = baseItem.endsWith("_spear");
                boolean mappedArmor = false;
                boolean mapped2DSpear = false;
                boolean mapped3DSpear = false;

                if (options.armorElytra() && isElytra) {
                    elytras++;
                    int eid = elytras;
                    JsonObject eObj = new JsonObject();
                    eObj.addProperty("id", eid);
                    eObj.addProperty("key", "legacy|" + baseItem + "|" + cmd);
                    eObj.add("item_model", JsonNull.INSTANCE);
                    if (live != null && live.equipmentAsset() != null) eObj.addProperty("equipment_asset", live.equipmentAsset());
                    else eObj.add("equipment_asset", JsonNull.INSTANCE);
                    eObj.addProperty("custom_model_data", cmd);
                    eObj.addProperty("base_item", baseItem);
                    eObj.addProperty("is_3d", is3D);
                    eObj.addProperty("frames", 1);
                    eObj.addProperty("icon_texture", iconTexPath);
                    eObj.addProperty("_iconTex", iconTexPath);
                    elytrasArr.add(eObj);

                    if (is3D) {
                        ResolvedModelData rmd = resolveModelData(targetModel);
                        if (rmd != null && rmd.elements != null) {
                            boolean allowAnim = options.allowAnimForNamespace(PackAssetSource.splitId(targetModel)[0]);
                            TextureStitcher.StitchedAtlas atlas = stitchModelTextures(rmd.textures, rmd.elements, allowAnim);
                            List<String> texFrames = registerAtlasFrames(
                                    atlas, "textures/zmodels/s_ely_", new int[]{eid - 1}, zmodelByHash, zipFiles);
                            if (texFrames.size() > 1) {
                                JsonArray tf = new JsonArray();
                                for (String fp : texFrames) tf.add(fp);
                                eObj.addProperty("frames", texFrames.size());
                                eObj.add("_texFrames", tf);
                                eObj.addProperty("_texBase", texFrames.get(0));
                                eObj.addProperty("_fps", Math.max(1.0, Math.min(20.0, 20.0 / atlas.frametimeTicks())));
                            } else {
                                eObj.addProperty("_tex", texFrames.get(0));
                            }
                            String geoId = registerItemGeometry(
                                    "geometry.kaizer_j2b.ew_" + kzId,
                                    "models/entity/ew_" + kzId + ".geo.json",
                                    BedrockGeometryBuilder.buildElytraGeometry(
                                            "geometry.kaizer_j2b.ew_" + kzId, rmd.elements, rmd.textures, atlas, rmd.display),
                                    geoByHash, zipFiles);
                            eObj.addProperty("_geo", geoId);
                        }
                    } else if (live != null && live.equipmentAsset() != null) {
                        String wingTex = copyEquipmentTexture(live.equipmentAsset(), "wings", zipFiles);
                        if (wingTex != null) eObj.addProperty("_tex", wingTex);
                    }
                }

                // Handle Custom Armor attachable (1.21.4+ equipment/*.json OR ItemsAdder armors_rendering leather-shader!)
                String resolvedEquipSlot = (live != null && live.equipSlot() != null) ? live.equipSlot() : slotFromBaseMaterial(baseItem);
                if (options.armorElytra() && !isElytra && resolvedEquipSlot != null) {
                    String armorTex = null;
                    if (live != null && live.equipmentAsset() != null) {
                        String layer = "legs".equals(resolvedEquipSlot) ? "humanoid_leggings" : "humanoid";
                        armorTex = copyEquipmentTexture(live.equipmentAsset(), layer, zipFiles);
                    }
                    if (armorTex == null && live != null && live.pluginItemId() != null) {
                        armorTex = iaArmors.copyArmorTexture(live.pluginItemId(), resolvedEquipSlot, zipFiles);
                    }
                    if (armorTex == null) {
                        armorTex = iaArmors.copyArmorTextureByModel(targetModel, resolvedEquipSlot, zipFiles);
                    }
                    if (armorTex != null) {
                        JsonObject att = AttachableBuilder.armorAttachable(bedrockId, resolvedEquipSlot, armorTex);
                        zipFiles.put("attachables/" + kzId + ".attachable.json",
                                COMPACT.toJson(att).getBytes(StandardCharsets.UTF_8));
                        armors++;
                        mappedArmor = true;
                    }
                }

                if (!isElytra && !mappedArmor && is3D) {
                    ResolvedModelData rmd = resolveModelData(targetModel);
                    if (rmd != null && rmd.elements != null && !rmd.elements.isEmpty()) {
                        boolean allowAnim = options.allowAnimForNamespace(PackAssetSource.splitId(targetModel)[0]);
                        TextureStitcher.StitchedAtlas atlas = stitchModelTextures(rmd.textures, rmd.elements, allowAnim);
                        List<String> texFrames = registerAtlasFrames(
                                atlas, "textures/zmodels/s_", stitchSeq, zmodelByHash, zipFiles);
                        String rcId = "controller.render.kaizer_j2b_item_default";
                        if (texFrames.size() > 1) {
                            String afKey = "kaizer_j2b_af_" + texFrames.size() + "_" + atlas.frametimeTicks();
                            rcId = "controller.render." + afKey;
                            if (writtenAnimRcs.add(afKey)) {
                                zipFiles.put("render_controllers/" + afKey + ".render_controllers.json",
                                        COMPACT.toJson(AttachableBuilder.animatedItemRenderController(
                                                rcId, texFrames.size(), atlas.frametimeTicks())).getBytes(StandardCharsets.UTF_8));
                            }
                        }
                        String geoId = registerItemGeometry(
                                "geometry.kaizer_j2b." + kzId,
                                "models/entity/" + kzId + ".geo.json",
                                BedrockGeometryBuilder.buildItemGeometry(
                                        "geometry.kaizer_j2b." + kzId, rmd.elements, rmd.textures, atlas, rmd.display),
                                geoByHash, zipFiles);

                        boolean hideFpOff = options.hideBackCosmeticsFp() && isBackCosmetic(targetModel, rmd.display);
                        boolean isFurn = isFurnitureItem(targetModel, baseItem, hideFpOff);
                        String tpM = registerDisplayAnim("tp_m", AttachableBuilder.buildDisplayAnimation("tp_m", isFurn ? null : rmd.display), allItemAnims, animByBody, animSeq);
                        String tpO = registerDisplayAnim("tp_o", AttachableBuilder.buildDisplayAnimation("tp_o", rmd.display), allItemAnims, animByBody, animSeq);
                        String tpH = registerDisplayAnim("tp_h", AttachableBuilder.buildDisplayAnimation("tp_h", rmd.display), allItemAnims, animByBody, animSeq);
                        String fpM = registerDisplayAnim("fp_m", AttachableBuilder.buildDisplayAnimation("fp_m", rmd.display), allItemAnims, animByBody, animSeq);
                        String fpO = hideFpOff
                                ? "animation.kaizer_j2b.disable"
                                : registerDisplayAnim("fp_o", AttachableBuilder.buildDisplayAnimation("fp_o", rmd.display), allItemAnims, animByBody, animSeq);

                        String fpBp = isBow ? registerDisplayAnim("fp_bp", AttachableBuilder.buildDisplayAnimation("fp_bp", rmd.display), allItemAnims, animByBody, animSeq) : null;
                        String tpTrM = null, tpTrO = null, fpTr = null;
                        if (isTrident) {
                            tpTrM = registerDisplayAnim("tp_tr_m", AttachableBuilder.buildDisplayAnimation("tp_tr_m", rmd.display), allItemAnims, animByBody, animSeq);
                            tpTrO = registerDisplayAnim("tp_tr_o", AttachableBuilder.buildDisplayAnimation("tp_tr_o", rmd.display), allItemAnims, animByBody, animSeq);
                            fpTr = registerDisplayAnim("fp_tr", AttachableBuilder.buildDisplayAnimation("fp_tr", rmd.display), allItemAnims, animByBody, animSeq);
                        }
                        String tpSpM = null, tpSpO = null, fpSp = null;
                        if (isSpear) {
                            tpSpM = registerDisplayAnim("tp_sp_m", AttachableBuilder.buildDisplayAnimation("tp_sp_m", rmd.display), allItemAnims, animByBody, animSeq);
                            tpSpO = registerDisplayAnim("tp_sp_o", AttachableBuilder.buildDisplayAnimation("tp_sp_o", rmd.display), allItemAnims, animByBody, animSeq);
                            fpSp = registerDisplayAnim("fp_sp", AttachableBuilder.buildDisplayAnimation("fp_sp", rmd.display), allItemAnims, animByBody, animSeq);
                            mapped3DSpear = true;
                            spear3DIds.add(bedrockId);
                        }
                        JsonObject att = AttachableBuilder.item3DAttachable(
                                bedrockId, geoId, texFrames, rcId,
                                tpM, tpO, tpH, fpM, fpO, fpBp, tpTrM, tpTrO, fpTr,
                                tpSpM, tpSpO, fpSp);
                        zipFiles.put("attachables/" + kzId + ".attachable.json",
                                COMPACT.toJson(att).getBytes(StandardCharsets.UTF_8));
                        items3D++;
                    } else {
                        items2D++;
                    }
                } else if (!isElytra && !mappedArmor && isSpear) {
                    String spearTex = copySpearInHandTexture(null, targetModel, targetModel, kzId, iconTexPath, zipFiles);
                    JsonObject att = AttachableBuilder.spear2DAttachable(bedrockId, spearTex);
                    zipFiles.put("attachables/" + kzId + ".attachable.json",
                            COMPACT.toJson(att).getBytes(StandardCharsets.UTF_8));
                    has2DSpears = true;
                    mapped2DSpear = true;
                    items2D++;
                } else if (!isElytra && !mappedArmor) {
                    items2D++;
                }

                if (isBowOnly) bowIds.add(bedrockId);
                if (isCrossbow) crossbowIds.add(bedrockId);
                if (isShield) shieldIds.add(bedrockId);
                if (isTrident) tridentIds.add(bedrockId);

                JsonObject entry = new JsonObject();
                entry.addProperty("type", "legacy");
                entry.addProperty("bedrock_identifier", bedrockId);
                entry.addProperty("display_name", displayName);
                entry.addProperty("custom_model_data", cmd);
                JsonObject opts = new JsonObject();
                JsonObject icons = new JsonObject();
                icons.addProperty("default", kzId);
                opts.add("icons", icons);
                opts.addProperty("allow_offhand", true);
                if (isBow || isTrident || isSpear || (!is3D && !isElytra && isHandheldModel(targetModel))) {
                    opts.addProperty("display_handheld", true);
                }
                if (mapped2DSpear || mapped3DSpear) {
                    JsonArray tags = new JsonArray();
                    tags.add("minecraft:is_spear");
                    if (mapped2DSpear) {
                        tags.add("kaizer:spear_2d");
                        tags.add("kaizer:spear_" + spearTier(baseItem));
                    }
                    opts.add("tags", tags);
                    entry.add("components", buildSpearComponents());
                }
                if (mappedArmor && resolvedEquipSlot != null) {
                    opts.addProperty("armor_type", switch (resolvedEquipSlot) {
                        case "head" -> "helmet";
                        case "chest" -> "chestplate";
                        case "legs" -> "leggings";
                        case "feet" -> "boots";
                        default -> "chestplate";
                    });
                }
                entry.add("bedrock_options", opts);
                addGeyserItemEntry(geyserItemsByBase, baseItem, entry);
            }
        }

        report.info("CustomModelData entries: " + cmdParsed + " parsed, " + cmdExported + " exported, skipped "
                + skipVanilla + " vanilla fallback, " + skipEntityBone + " IA player model, "
                + skipDuplicate + " duplicate, " + skipUnrenderable + " missing model/texture.");
        for (String u : unrenderable) report.warn("CMD model not found or has no texture: " + u);
        for (int i = 0; i < Math.min(cmdConflicts.size(), 30); i++) report.warn("CMD conflict: " + cmdConflicts.get(i));
        if (cmdConflicts.size() > 30) report.warn("CMD conflict: ... " + (cmdConflicts.size() - 30) + " more");
        if (cmdParsed > 0 && cmdExported == 0) {
            report.warn("All " + cmdParsed + " CustomModelData entries were skipped: no CMD item was exported. "
                    + "Check the reasons above.");
        }

        // ──────────────── 3. ELYTRA ATTACHABLE + RENDER CONTROLLER + MANIFEST ────────────────
        if (options.armorElytra() && !elytrasArr.isEmpty()) {
            zipFiles.put("attachables/elytra.json",
                    COMPACT.toJson(buildElytraAttachable(elytrasArr)).getBytes(StandardCharsets.UTF_8));
            zipFiles.put("render_controllers/kaizer_elytra.render_controllers.json",
                    COMPACT.toJson(buildElytraRenderController(elytrasArr)).getBytes(StandardCharsets.UTF_8));
            JsonObject elyManifest = new JsonObject();
            elyManifest.addProperty("version", 1);
            elyManifest.addProperty("max_id", elytrasArr.size());
            JsonArray cleanArr = new JsonArray();
            for (JsonElement el : elytrasArr) {
                JsonObject o = el.getAsJsonObject().deepCopy();
                o.remove("_geo");
                o.remove("_tex");
                o.remove("_texBase");
                o.remove("_texFrames");
                o.remove("_fps");
                o.remove("_iconTex");
                cleanArr.add(o);
            }
            elyManifest.add("elytras", cleanArr);
            zipFiles.put("kaizer_elytras.json", COMPACT.toJson(elyManifest).getBytes(StandardCharsets.UTF_8));
        }

        // ──────────────── 4. CUSTOM BLOCKS (assets/minecraft/blockstates/*.json) ────────────────
        blocks = options.customBlocks() ? convertCustomBlocks(geyserBlocks, terrainTextureAtlas, zipFiles, report) : 0;

        // ──────────────── 5. CUSTOM TOOLTIPS + ELYTRA ARMOR ICONS (kaizer_tooltips.json + ui/ui_common.json) ────────────────
        tooltips = options.customTooltips() ? TooltipConverter.convert(assets, elytrasArr, zipFiles, report) : 0;

        // ──────────────── 5B. AUTO-ALIGNED CHEST GUIs (ui/chest_screen.json from fonts + plugins/ YAMLs) ────────────────
        if (options.moreRowsChests()) {
            ChestGuiConverter.convert(assets, pluginsDir, zipFiles, report);
        }

        // ──────────────── 5C. CUSTOM EMOJI / ICON FONTS + BEDROCKHEX V2 RGB GRADIENT SHEETS ────────────────
        if (options.bitmapFonts()) {
            EmojiFontConverter.convert(assets, zipFiles, report);
        }
        if (options.bedrockHex()) {
            BedrockHexGenerator.generate(assets, zipFiles, kaizerCoreDir, report);
        }

        // ──────────────── 6. CUSTOM SOUNDS & MERGED LANG ────────────────
        sounds = options.customSounds() ? convertSounds(zipFiles) : 0;
        convertMergedLang(zipFiles);

        // ──────────────── 7. BETTERMODEL / MODELENGINE (.bbmodel -> 1-Entity Bedrock) ────────────────
        int bbCount = 0;
        if (bbmodelDirs != null && !bbmodelDirs.isEmpty()) {
            BbModelConverter.ConvertSummary mSum = BbModelConverter.convertAll(bbmodelDirs, zipFiles, report);
            bbCount = mSum.convertedCount();
        }

        // ──────────────── 8. SHARED RENDER CONTROLLER, ITEM DISPLAY BRIDGE, PLAYER ANIMS, ATLASES & MANIFEST ────────────────
        zipFiles.put("render_controllers/kaizer_j2b_item_default.render_controllers.json",
                COMPACT.toJson(AttachableBuilder.defaultItemRenderController()).getBytes(StandardCharsets.UTF_8));
        bundleDisplayBridgeAssets(zipFiles);
        PlayerAnimationBundler.bundle(zipFiles, bowIds, crossbowIds, shieldIds, tridentIds, spear3DIds, has2DSpears);

        if (!allItemAnims.isEmpty()) {
            JsonObject animRoot = new JsonObject();
            animRoot.addProperty("format_version", "1.8.0");
            animRoot.add("animations", allItemAnims);
            zipFiles.put("animations/kaizer_j2b.animation.json",
                    COMPACT.toJson(animRoot).getBytes(StandardCharsets.UTF_8));
        }

        zipFiles.put("textures/item_texture.json",
                COMPACT.toJson(buildItemTextureJson(itemTextureAtlas)).getBytes(StandardCharsets.UTF_8));
        if (!terrainTextureAtlas.isEmpty()) {
            zipFiles.put("textures/terrain_texture.json",
                    COMPACT.toJson(buildTerrainTextureJson(terrainTextureAtlas)).getBytes(StandardCharsets.UTF_8));
        }

        JsonObject iconMan = new JsonObject();
        iconMan.addProperty("version", 1);
        JsonObject im = new JsonObject();
        iconManifestModels.forEach(im::addProperty);
        JsonObject cm = new JsonObject();
        iconManifestCmds.forEach(cm::addProperty);
        iconMan.add("item_models", im);
        iconMan.add("custom_model_data", cm);
        // Must not contain "manifest.json": older Geyser builds treat any entry matching it as the pack manifest.
        zipFiles.put("kaizer_icon_index.json", COMPACT.toJson(iconMan).getBytes(StandardCharsets.UTF_8));
        zipFiles.put("manifest.json", buildManifest(patchVersion).getBytes(StandardCharsets.UTF_8));

        // Write unified kaizerj2b.mcpack atomically
        Path tmpPack = mcpackPath.resolveSibling(mcpackPath.getFileName() + ".tmp");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(tmpPack))) {
            zos.setLevel(Deflater.DEFAULT_COMPRESSION);
            for (Map.Entry<String, byte[]> e : zipFiles.entrySet()) {
                byte[] data = e.getValue();
                ZipEntry ze = new ZipEntry(e.getKey());
                if (isPrecompressedAsset(e.getKey())) {
                    ze.setMethod(ZipEntry.STORED);
                    ze.setSize(data.length);
                    ze.setCompressedSize(data.length);
                    CRC32 crc = new CRC32();
                    crc.update(data);
                    ze.setCrc(crc.getValue());
                }
                zos.putNextEntry(ze);
                zos.write(data);
                zos.closeEntry();
            }
        }
        Files.move(tmpPack, mcpackPath, StandardCopyOption.REPLACE_EXISTING);

        // Write Geyser v2 item mappings
        JsonObject itemMapRoot = new JsonObject();
        itemMapRoot.addProperty("format_version", 2);
        itemMapRoot.add("items", geyserItemsByBase);
        Files.writeString(itemMappingsPath, GSON.toJson(itemMapRoot), StandardCharsets.UTF_8);

        // Write Geyser block mappings
        JsonObject blockMapRoot = new JsonObject();
        blockMapRoot.addProperty("format_version", 1);
        blockMapRoot.add("blocks", geyserBlocks);
        Files.writeString(blockMappingsPath, GSON.toJson(blockMapRoot), StandardCharsets.UTF_8);

        report.info("Built kaizerj2b.mcpack (" + Files.size(mcpackPath) + " B): "
                + items2D + " 2D items, " + items3D + " 3D items, " + armors + " armors, "
                + elytras + " elytras, " + blocks + " block states, " + tooltips + " tooltip parts, "
                + sounds + " sounds, " + bbCount + " 3D entity models.");

        return new BuildSummary(items2D, items3D, armors, elytras, blocks, tooltips, sounds, bbCount,
                mcpackPath, itemMappingsPath, blockMappingsPath);
    }

    /* ───────────────────── sub-converters ───────────────────── */

    private int convertCustomBlocks(
            JsonObject geyserBlocks,
            Map<String, String> terrainTextureAtlas,
            Map<String, byte[]> zipFiles,
            ReportWriter report
    ) {
        int stateCount = 0;
        boolean usedCrossGeo = false;
        Map<String, Boolean> texAlphaCache = new LinkedHashMap<>();

        for (String p : assets.listAll("assets/minecraft/blockstates/")) {
            if (!p.endsWith(".json")) continue;
            String blockKey = p.substring("assets/minecraft/blockstates/".length(), p.length() - 5);
            Optional<JsonObject> opt = assets.readJson(p);
            if (opt.isEmpty()) continue;
            JsonObject obj = opt.get();
            if (!obj.has("variants") || !obj.get("variants").isJsonObject()) continue;

            JsonObject stateOverrides = new JsonObject();
            for (Map.Entry<String, JsonElement> ve : obj.getAsJsonObject("variants").entrySet()) {
                JsonObject vObj = ve.getValue().isJsonObject() ? ve.getValue().getAsJsonObject()
                        : (ve.getValue().isJsonArray() && !ve.getValue().getAsJsonArray().isEmpty()
                        && ve.getValue().getAsJsonArray().get(0).isJsonObject()
                        ? ve.getValue().getAsJsonArray().get(0).getAsJsonObject() : null);
                if (vObj == null || !vObj.has("model")) continue;
                String modelRef = vObj.get("model").getAsString();
                if (isVanillaBlockModel(blockKey, modelRef)) continue;

                ResolvedModelData rmd = resolveModelData(modelRef);
                if (rmd == null || rmd.textures.isEmpty()) continue;

                String stateHash = IconPackBuilder.shortHash(blockKey + "|" + ve.getKey() + "|" + modelRef);
                JsonObject so = new JsonObject();
                so.addProperty("name", "kaizer_j2b_kz_" + stateHash);

                boolean isCross = isCrossBlockModel(modelRef);
                JsonObject matInst = new JsonObject();

                if (isCross) {
                    // Flower / sapling / crop X-cross geometry
                    String crossRef = resolveFirstValidBlockTex(rmd.textures, "cross", "plant", "crop", "all");
                    if (crossRef == null) continue;
                    String slug = registerBlockTexture(crossRef, terrainTextureAtlas, zipFiles);
                    if (slug == null) continue;
                    so.addProperty("geometry", "geometry.kaizer_j2b.cross");
                    matInst.add("*", blockMaterial(slug, "alpha_test", false));
                    so.add("material_instances", matInst);
                    so.addProperty("collision_box", false);
                    usedCrossGeo = true;
                } else if (rmd.elements != null && !rmd.elements.isEmpty()) {
                    // Custom 3D block geometry with per-face material_instances ("*", "m1", "m2", ...)
                    Map<String, String> texRefToMatKey = new LinkedHashMap<>();
                    for (JsonElement el : rmd.elements) {
                        if (!el.isJsonObject()) continue;
                        JsonObject faces = el.getAsJsonObject().getAsJsonObject("faces");
                        if (faces == null) continue;
                        for (Map.Entry<String, JsonElement> fe : faces.entrySet()) {
                            if (!fe.getValue().isJsonObject()) continue;
                            JsonObject face = fe.getValue().getAsJsonObject();
                            String ref = BedrockGeometryBuilder.resolveTex(
                                    rmd.textures, face.has("texture") ? face.get("texture").getAsString() : "");
                            if (ref == null || texRefToMatKey.containsKey(ref)) continue;
                            String slug = registerBlockTexture(ref, terrainTextureAtlas, zipFiles);
                            if (slug == null) continue;
                            String matKey = texRefToMatKey.isEmpty() ? "*" : ("m" + texRefToMatKey.size());
                            texRefToMatKey.put(ref, matKey);
                            boolean alpha = hasTransparency(ref, texAlphaCache);
                            matInst.add(matKey, blockMaterial(slug, alpha ? "alpha_test" : "opaque", true));
                        }
                    }
                    if (texRefToMatKey.isEmpty()) continue;

                    String geoKey = "b_kz_" + IconPackBuilder.shortHash(modelRef);
                    String geoId = "geometry.kaizer_j2b." + geoKey;
                    String geoFile = "models/blocks/kaizer_j2b_" + geoKey + ".geo.json";
                    if (!zipFiles.containsKey(geoFile)) {
                        BedrockGeometryBuilder.BuiltGeometry bg = BedrockGeometryBuilder.buildBlockGeometryMultiMat(
                                geoId, rmd.elements, rmd.textures, texRefToMatKey);
                        zipFiles.put(geoFile, COMPACT.toJson(bg.geometryJson()).getBytes(StandardCharsets.UTF_8));
                    }
                    so.addProperty("geometry", geoId);
                    so.add("material_instances", matInst);
                    // Emit exact unrotated selection_box & collision_box from model elements so Bedrock's
                    // transformation.rotation rotates BOTH geometry AND hitbox identically (fixes double-rotated
                    // vanilla door/trapdoor selection wireframes when Geyser inherits pre-rotated vanilla boxes!).
                    JsonObject box = computeUnrotatedBlockBox(rmd.elements);
                    if (box != null) {
                        so.add("selection_box", box);
                        so.add("collision_box", box.deepCopy());
                    }
                } else {
                    // Standard full cube (cube_all, cube_column, cube_bottom_top, orientable, cube)
                    String defRef = resolveFirstValidBlockTex(rmd.textures, "all", "side", "front", "north", "end", "top", "up");
                    if (defRef == null) continue;
                    String defSlug = registerBlockTexture(defRef, terrainTextureAtlas, zipFiles);
                    if (defSlug == null) continue;

                    so.addProperty("geometry", "minecraft:geometry.full_block");
                    boolean defAlpha = hasTransparency(defRef, texAlphaCache);
                    matInst.add("*", blockMaterial(defSlug, defAlpha ? "alpha_test" : "opaque", true));

                    // Per-face overrides for multi-texture full blocks (drawer_block, chinese_lantern, logs, ores, etc.)
                    Map<String, String[]> faceCandidates = new LinkedHashMap<>();
                    faceCandidates.put("down", new String[]{"down", "bottom", "end"});
                    faceCandidates.put("up", new String[]{"up", "top", "end"});
                    faceCandidates.put("north", new String[]{"north", "front", "side"});
                    faceCandidates.put("south", new String[]{"south", "back", "side"});
                    faceCandidates.put("east", new String[]{"east", "side"});
                    faceCandidates.put("west", new String[]{"west", "side"});

                    for (Map.Entry<String, String[]> fc : faceCandidates.entrySet()) {
                        String faceRef = resolveExactBlockTex(rmd.textures, fc.getValue());
                        if (faceRef != null && !faceRef.equals(defRef)) {
                            String slug = registerBlockTexture(faceRef, terrainTextureAtlas, zipFiles);
                            if (slug != null) {
                                boolean alpha = hasTransparency(faceRef, texAlphaCache);
                                matInst.add(fc.getKey(), blockMaterial(slug, alpha ? "alpha_test" : "opaque", true));
                            }
                        }
                    }
                    so.add("material_instances", matInst);
                }

                int rx = vObj.has("x") ? vObj.get("x").getAsInt() : 0;
                int ry = vObj.has("y") ? vObj.get("y").getAsInt() : 0;
                if (rx != 0 || ry != 0) {
                    JsonObject tr = new JsonObject();
                    JsonArray rot = new JsonArray();
                    rot.add(rx); rot.add((360 - ry) % 360); rot.add(0);
                    tr.add("rotation", rot);
                    so.add("transformation", tr);
                }

                stateOverrides.add(ve.getKey(), so);
                stateCount++;
            }

            if (!stateOverrides.isEmpty()) {
                JsonObject blk = new JsonObject();
                blk.addProperty("name", "kaizer_j2b_" + blockKey);
                blk.addProperty("included_in_creative_inventory", false);
                blk.addProperty("only_override_states", true);
                blk.add("state_overrides", stateOverrides);
                geyserBlocks.add("minecraft:" + blockKey, blk);
            }
        }
        if (usedCrossGeo) {
            zipFiles.put("models/blocks/kaizer_j2b_cross.geo.json",
                    BedrockGeometryBuilder.crossBlockGeometryJson().getBytes(StandardCharsets.UTF_8));
        }
        return stateCount;
    }

    /**
     * Computes a Geyser v1 {@code BoxComponent} ({@code origin} + {@code size} in Bedrock block space
     * {@code [-8..8, 0..16, -8..8]}) covering the unrotated Java model elements, matching Geyser's
     * {@code BlockMappingsReader_v1} formula {@code origin = [8 - maxX, minY, minZ - 8]}.
     */
    private static JsonObject computeUnrotatedBlockBox(JsonArray elements) {
        if (elements == null || elements.isEmpty()) return null;
        double minX = 16.0, minY = 16.0, minZ = 16.0;
        double maxX = 0.0, maxY = 0.0, maxZ = 0.0;
        boolean any = false;
        for (JsonElement el : elements) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            JsonArray fa = o.getAsJsonArray("from");
            JsonArray ta = o.getAsJsonArray("to");
            if (fa == null || ta == null || fa.size() < 3 || ta.size() < 3) continue;
            double x1 = Math.min(fa.get(0).getAsDouble(), ta.get(0).getAsDouble());
            double y1 = Math.min(fa.get(1).getAsDouble(), ta.get(1).getAsDouble());
            double z1 = Math.min(fa.get(2).getAsDouble(), ta.get(2).getAsDouble());
            double x2 = Math.max(fa.get(0).getAsDouble(), ta.get(0).getAsDouble());
            double y2 = Math.max(fa.get(1).getAsDouble(), ta.get(1).getAsDouble());
            double z2 = Math.max(fa.get(2).getAsDouble(), ta.get(2).getAsDouble());
            minX = Math.min(minX, x1); minY = Math.min(minY, y1); minZ = Math.min(minZ, z1);
            maxX = Math.max(maxX, x2); maxY = Math.max(maxY, y2); maxZ = Math.max(maxZ, z2);
            any = true;
        }
        if (!any) return null;
        minX = Math.max(0.0, Math.min(16.0, minX));
        minY = Math.max(0.0, Math.min(16.0, minY));
        minZ = Math.max(0.0, Math.min(16.0, minZ));
        maxX = Math.max(0.0, Math.min(16.0, maxX));
        maxY = Math.max(0.0, Math.min(16.0, maxY));
        maxZ = Math.max(0.0, Math.min(16.0, maxZ));
        double sx = Math.max(0.5, maxX - minX);
        double sy = Math.max(0.5, maxY - minY);
        double sz = Math.max(0.5, maxZ - minZ);
        double ox = Math.max(-8.0, Math.min(8.0 - sx, 8.0 - maxX));
        double oy = Math.max(0.0, Math.min(16.0 - sy, minY));
        double oz = Math.max(-8.0, Math.min(8.0 - sz, minZ - 8.0));
        JsonObject box = new JsonObject();
        JsonArray orig = new JsonArray();
        orig.add(Math.round(ox * 100.0) / 100.0);
        orig.add(Math.round(oy * 100.0) / 100.0);
        orig.add(Math.round(oz * 100.0) / 100.0);
        JsonArray size = new JsonArray();
        size.add(Math.round(sx * 100.0) / 100.0);
        size.add(Math.round(sy * 100.0) / 100.0);
        size.add(Math.round(sz * 100.0) / 100.0);
        box.add("origin", orig);
        box.add("size", size);
        return box;
    }

    private boolean isCrossBlockModel(String modelRef) {
        String cur = modelRef;
        for (int i = 0; i < 12 && cur != null && !cur.isEmpty(); i++) {
            String lo = cur.toLowerCase(Locale.ROOT);
            if (lo.endsWith("/cross") || lo.endsWith(":cross") || lo.contains("tinted_cross") || lo.endsWith("/crop")) {
                return true;
            }
            Optional<JsonObject> opt = assets.readModel(cur);
            if (opt.isEmpty()) break;
            cur = getStr(opt.get(), "parent", "");
        }
        return false;
    }

    private String resolveExactBlockTex(Map<String, String> textures, String... keys) {
        for (String pk : keys) {
            if (textures.containsKey(pk)) {
                String ref = BedrockGeometryBuilder.resolveTex(textures, "#" + pk);
                if (ref != null) return ref;
            }
        }
        return null;
    }

    private String resolveFirstValidBlockTex(Map<String, String> textures, String... preferredKeys) {
        for (String pk : preferredKeys) {
            if (textures.containsKey(pk)) {
                String ref = BedrockGeometryBuilder.resolveTex(textures, "#" + pk);
                if (ref != null) return ref;
            }
        }
        for (String k : textures.keySet()) {
            if ("particle".equals(k)) continue;
            String ref = BedrockGeometryBuilder.resolveTex(textures, "#" + k);
            if (ref != null) return ref;
        }
        for (String k : textures.keySet()) {
            String ref = BedrockGeometryBuilder.resolveTex(textures, "#" + k);
            if (ref != null) return ref;
        }
        return null;
    }

    private String registerBlockTexture(String texRef, Map<String, String> terrainTextureAtlas, Map<String, byte[]> zipFiles) {
        String[] tNs = PackAssetSource.splitId(texRef);
        byte[] texBytes = assets.readTextureBytes(texRef);
        if (texBytes == null) return null;
        String slug = (tNs[0] + "_" + tNs[1]).replace('/', '_').replaceAll("[^a-zA-Z0-9_]+", "_");
        String zblockPath = "textures/zblocks/" + tNs[0] + "/" + tNs[1];
        if ((zblockPath + ".png").length() >= 76) {
            zblockPath = "textures/zblocks/b_" + IconPackBuilder.shortHash(texRef);
        }
        zipFiles.putIfAbsent(zblockPath + ".png", texBytes);
        terrainTextureAtlas.putIfAbsent(slug, zblockPath);
        return slug;
    }

    private boolean hasTransparency(String texRef, Map<String, Boolean> cache) {
        Boolean cached = cache.get(texRef);
        if (cached != null) return cached;
        BufferedImage img = assets.readTexture(texRef);
        boolean alpha = false;
        if (img != null && img.getColorModel().hasAlpha()) {
            int w = img.getWidth(), h = img.getHeight();
            outer:
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    if (((img.getRGB(x, y) >>> 24) & 0xFF) < 250) {
                        alpha = true;
                        break outer;
                    }
                }
            }
        }
        cache.put(texRef, alpha);
        return alpha;
    }

    private static JsonObject blockMaterial(String texSlug, String renderMethod, boolean shaded) {
        JsonObject m = new JsonObject();
        m.addProperty("texture", texSlug);
        m.addProperty("render_method", renderMethod);
        m.addProperty("ambient_occlusion", shaded);
        m.addProperty("face_dimming", shaded);
        return m;
    }

    /**
     * Bundles the Universal Display Entity ({@code kaizer:item_display}) + invisible shulker
     * render controller required by {@code BedrockDisplayBridge} & {@code KaizerExtension} so
     * CraftEngine/ItemsAdder/Nexo/Oraxen 3D Furniture and Item Displays render natively on Bedrock!
     */
    private static void bundleDisplayBridgeAssets(Map<String, byte[]> zipFiles) {
        String animJson = """
                {
                  "format_version": "1.8.0",
                  "animations": {
                    "animation.kaizer.item_display.transform": {
                      "loop": true,
                      "bones": {
                        "bb": {
                          "rotation": [
                            "(q.property('kaizer:bb') == 2 || q.property('kaizer:bb') == 3) ? -q.camera_rotation(0) : 0.0",
                            "(q.property('kaizer:bb') == 1 || q.property('kaizer:bb') == 3) ? (q.camera_rotation(1) + 180.0) : 0.0",
                            0.0
                          ]
                        },
                        "trans": {
                          "position": [
                            "q.property('kaizer:tx') * 16.0",
                            "q.property('kaizer:ty') * 16.0",
                            "q.property('kaizer:tz') * -16.0"
                          ]
                        },
                        "left": {
                          "rotation": [
                            "q.property('kaizer:rx')",
                            "q.property('kaizer:ry')",
                            "q.property('kaizer:rz')"
                          ]
                        },
                        "scale": {
                          "scale": [
                            "q.property('kaizer:sx')",
                            "q.property('kaizer:sy')",
                            "q.property('kaizer:sz')"
                          ]
                        },
                        "right": {
                          "rotation": [
                            "q.property('kaizer:rrx')",
                            "q.property('kaizer:rry')",
                            "q.property('kaizer:rrz')"
                          ]
                        },
                        "mode_adj": {
                          "rotation": [
                            "q.property('kaizer:mode') == 1 ? -35.0 : 0.0",
                            "q.property('kaizer:mode') == 1 ? -45.0 : 0.0",
                            "q.property('kaizer:mode') == 3 ? 45.0 : 0.0"
                          ],
                          "scale": [
                            "q.property('kaizer:mode') == 1 ? 2.0 : (q.property('kaizer:mode') == 2 ? 1.35 : 1.0)",
                            "q.property('kaizer:mode') == 1 ? 2.0 : (q.property('kaizer:mode') == 2 ? 1.35 : 1.0)",
                            "q.property('kaizer:mode') == 1 ? 2.0 : (q.property('kaizer:mode') == 2 ? 1.35 : 1.0)"
                          ]
                        },
                        "rightArm": {
                          "rotation": [
                            "q.property('kaizer:mode') == 1 ? 0.0 : -90.0",
                            0.0,
                            0.0
                          ]
                        },
                        "rightItem": {
                          "position": [
                            0.0,
                            "q.property('kaizer:mode') == 1 ? 0.0 : 3.0",
                            "q.property('kaizer:mode') == 1 ? 0.0 : 3.0"
                          ]
                        }
                      }
                    }
                  }
                }
                """;
        String entityJson = """
                {
                  "format_version": "1.10.0",
                  "minecraft:client_entity": {
                    "description": {
                      "identifier": "kaizer:item_display",
                      "materials": { "default": "entity_alphatest" },
                      "textures": { "default": "textures/entity/kaizer_empty" },
                      "geometry": { "default": "geometry.kaizer.item_display" },
                      "animations": { "transform": "animation.kaizer.item_display.transform" },
                      "scripts": { "animate": [ "transform" ] },
                      "render_controllers": [ "controller.render.kaizer_item_display" ],
                      "enable_attachables": true
                    }
                  }
                }
                """;
        String geoJson = """
                {
                  "format_version": "1.12.0",
                  "minecraft:geometry": [
                    {
                      "description": {
                        "identifier": "geometry.kaizer.item_display",
                        "texture_width": 16,
                        "texture_height": 16,
                        "visible_bounds_width": 8,
                        "visible_bounds_height": 8,
                        "visible_bounds_offset": [ 0, 1.5, 0 ]
                      },
                      "bones": [
                        { "name": "root", "pivot": [ 0, 0, 0 ] },
                        { "name": "bb", "parent": "root", "pivot": [ 0, 0, 0 ] },
                        { "name": "trans", "parent": "bb", "pivot": [ 0, 0, 0 ] },
                        { "name": "left", "parent": "trans", "pivot": [ 0, 0, 0 ] },
                        { "name": "scale", "parent": "left", "pivot": [ 0, 0, 0 ] },
                        { "name": "right", "parent": "scale", "pivot": [ 0, 0, 0 ] },
                        { "name": "mode_adj", "parent": "right", "pivot": [ 0, 0, 0 ] },
                        { "name": "head", "parent": "mode_adj", "pivot": [ 0, 0, 0 ] },
                        { "name": "rightArm", "parent": "mode_adj", "pivot": [ 0, 0, 0 ] },
                        { "name": "rightItem", "parent": "rightArm", "pivot": [ 0, 0, 0 ] }
                      ]
                    }
                  ]
                }
                """;
        String rcDisplayJson = """
                {
                  "format_version": "1.8.0",
                  "render_controllers": {
                    "controller.render.kaizer_item_display": {
                      "geometry": "Geometry.default",
                      "materials": [ { "*": "Material.default" } ],
                      "textures": [ "Texture.default" ]
                    }
                  }
                }
                """;
        String rcShulkerJson = """
                {
                  "format_version": "1.8.0",
                  "render_controllers": {
                    "controller.render.shulker": {
                      "arrays": {
                        "textures": {
                          "Array.variants": [
                            "Texture.black", "Texture.red", "Texture.green", "Texture.brown",
                            "Texture.blue", "Texture.purple", "Texture.cyan", "Texture.silver",
                            "Texture.gray", "Texture.pink", "Texture.lime", "Texture.yellow",
                            "Texture.light_blue", "Texture.magenta", "Texture.orange", "Texture.white",
                            "Texture.undyed"
                          ]
                        }
                      },
                      "geometry": "Geometry.default",
                      "materials": [ { "*": "Material.default" } ],
                      "textures": [ "Array.variants[query.variant]" ],
                      "part_visibility": [ { "*": "!q.is_invisible" } ]
                    }
                  }
                }
                """;

        zipFiles.putIfAbsent("animations/kaizer_item_display.animation.json", animJson.getBytes(StandardCharsets.UTF_8));
        zipFiles.putIfAbsent("entity/kaizer_item_display.entity.json", entityJson.getBytes(StandardCharsets.UTF_8));
        zipFiles.putIfAbsent("models/entity/kaizer_item_display.geo.json", geoJson.getBytes(StandardCharsets.UTF_8));
        zipFiles.putIfAbsent("render_controllers/kaizer_item_display.render_controllers.json", rcDisplayJson.getBytes(StandardCharsets.UTF_8));
        zipFiles.putIfAbsent("render_controllers/shulker.render_controllers.json", rcShulkerJson.getBytes(StandardCharsets.UTF_8));

        if (!zipFiles.containsKey("textures/entity/kaizer_empty.png")) {
            try {
                BufferedImage empty = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
                zipFiles.put("textures/entity/kaizer_empty.png", CompactPngEncoder.encode(empty));
            } catch (IOException ignored) {}
        }
    }

    private int convertCustomTooltips(JsonArray partsArr, Map<String, byte[]> zipFiles) {
        int id = 0;
        for (String p : assets.listAll("assets/")) {
            if (!p.contains("/font/") || !p.endsWith(".json")) continue;
            Optional<JsonObject> opt = assets.readJson(p);
            if (opt.isEmpty()) continue;
            JsonArray providers = opt.get().getAsJsonArray("providers");
            if (providers == null) continue;
            for (JsonElement pe : providers) {
                if (!pe.isJsonObject()) continue;
                JsonObject po = pe.getAsJsonObject();
                if (!"bitmap".equals(getStr(po, "type", ""))) continue;
                String fileRef = getStr(po, "file", "");
                if (!fileRef.toLowerCase(Locale.ROOT).contains("tooltip")) continue;
                JsonArray chars = po.getAsJsonArray("chars");
                if (chars == null || chars.isEmpty()) continue;
                String row = chars.get(0).getAsString();
                if (row.isEmpty()) continue;
                int cp = row.codePointAt(0);
                String[] nsF = PackAssetSource.splitId(fileRef);
                String texPath = "assets/" + nsF[0] + "/textures/" + nsF[1];
                byte[] bytes = assets.readBytes(texPath);
                if (bytes == null) continue;

                id++;
                String code = String.format("%02d", id);
                zipFiles.put("textures/kz_tt/p" + code + ".png", bytes);
                JsonObject part = new JsonObject();
                part.addProperty("cp", cp);
                part.addProperty("id", id);
                part.addProperty("code", code);
                part.addProperty("advance", po.has("height") ? po.get("height").getAsInt() : 16);
                part.addProperty("name", nsF[1].replace(".png", ""));
                partsArr.add(part);
            }
        }
        return id;
    }

    private int convertSounds(Map<String, byte[]> zipFiles) {
        JsonObject soundDefs = new JsonObject();
        int count = 0;
        for (String p : assets.listAll("assets/")) {
            if (!p.endsWith("/sounds.json")) continue;
            String ns = p.substring(7, p.length() - "/sounds.json".length());
            Optional<JsonObject> opt = assets.readJson(p);
            if (opt.isEmpty()) continue;
            for (Map.Entry<String, JsonElement> e : opt.get().entrySet()) {
                if (!e.getValue().isJsonObject()) continue;
                JsonArray sArr = e.getValue().getAsJsonObject().getAsJsonArray("sounds");
                if (sArr == null || sArr.isEmpty()) continue;
                JsonArray outSounds = new JsonArray();
                for (JsonElement se : sArr) {
                    String sName = se.isJsonPrimitive() ? se.getAsString()
                            : (se.isJsonObject() && se.getAsJsonObject().has("name")
                            ? se.getAsJsonObject().get("name").getAsString() : "");
                    if (sName.isEmpty()) continue;
                    String[] sNs = PackAssetSource.splitId(sName);
                    byte[] ogg = assets.readBytes("assets/" + sNs[0] + "/sounds/" + sNs[1] + ".ogg");
                    if (ogg == null) continue;
                    String dst = "sounds/" + sNs[0] + "/" + sNs[1];
                    zipFiles.putIfAbsent(dst + ".ogg", ogg);
                    outSounds.add(dst);
                    count++;
                }
                if (!outSounds.isEmpty()) {
                    JsonObject def = new JsonObject();
                    def.add("sounds", outSounds);
                    soundDefs.add(ns + "." + e.getKey(), def);
                }
            }
        }
        if (!soundDefs.isEmpty()) {
            JsonObject root = new JsonObject();
            root.addProperty("format_version", "1.14.0");
            root.add("sound_definitions", soundDefs);
            zipFiles.put("sounds/sound_definitions.json", COMPACT.toJson(root).getBytes(StandardCharsets.UTF_8));
        }
        return count;
    }

    private void convertMergedLang(Map<String, byte[]> zipFiles) {
        Map<String, String> merged = new LinkedHashMap<>();
        for (String p : assets.listAll("assets/")) {
            if (!p.endsWith("/lang/en_us.json")) continue;
            Optional<JsonObject> opt = assets.readJson(p);
            if (opt.isEmpty()) continue;
            for (Map.Entry<String, JsonElement> e : opt.get().entrySet()) {
                if (e.getValue().isJsonPrimitive()) {
                    merged.put(e.getKey(), e.getValue().getAsString().replace('\n', ' '));
                }
            }
        }
        if (merged.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : merged.entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        zipFiles.put("texts/en_US.lang", sb.toString().getBytes(StandardCharsets.UTF_8));
        zipFiles.put("texts/languages.json", "[\"en_US\"]".getBytes(StandardCharsets.UTF_8));
    }

    /* ───────────────────── helpers ───────────────────── */

    private record ResolvedModelData(Map<String, String> textures, JsonArray elements, JsonObject display) {}

    private ResolvedModelData resolveModelData(String modelRef) {
        Map<String, String> textures = new LinkedHashMap<>();
        JsonArray elements = null;
        JsonObject display = null;
        String cur = modelRef;
        for (int i = 0; i < 20 && cur != null && !cur.isEmpty(); i++) {
            Optional<JsonObject> opt = assets.readModel(cur);
            if (opt.isEmpty()) {
                String clean = cur.startsWith("minecraft:") ? cur.substring(10) : cur;
                if (elements == null && !textures.isEmpty()) {
                    JsonArray synth = VanillaBlockTemplates.synthesize(clean, textures, false);
                    if (synth != null) elements = synth;
                }
                break;
            }
            JsonObject obj = opt.get();
            if (obj.has("textures") && obj.get("textures").isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : obj.getAsJsonObject("textures").entrySet()) {
                    if (e.getValue().isJsonPrimitive()) textures.putIfAbsent(e.getKey(), e.getValue().getAsString());
                }
            }
            if (elements == null && obj.has("elements") && obj.get("elements").isJsonArray()) {
                elements = obj.getAsJsonArray("elements");
            }
            if (display == null && obj.has("display") && obj.get("display").isJsonObject()) {
                display = obj.getAsJsonObject("display");
            }
            cur = getStr(obj, "parent", "");
        }
        return new ResolvedModelData(textures, elements, display);
    }

    private TextureStitcher.StitchedAtlas stitchModelTextures(Map<String, String> textures) {
        return stitchModelTextures(textures, null, false);
    }

    private TextureStitcher.StitchedAtlas stitchModelTextures(Map<String, String> textures, boolean keepAnimFrames) {
        return stitchModelTextures(textures, null, keepAnimFrames);
    }

    private TextureStitcher.StitchedAtlas stitchModelTextures(
            Map<String, String> textures, JsonArray elements, boolean keepAnimFrames) {
        Set<String> usedRefs = new LinkedHashSet<>();
        if (elements != null && !elements.isEmpty()) {
            for (JsonElement el : elements) {
                if (!el.isJsonObject()) continue;
                JsonObject faces = el.getAsJsonObject().getAsJsonObject("faces");
                if (faces == null) continue;
                for (Map.Entry<String, JsonElement> fe : faces.entrySet()) {
                    if (!fe.getValue().isJsonObject()) continue;
                    JsonObject face = fe.getValue().getAsJsonObject();
                    if (!face.has("texture") || !face.get("texture").isJsonPrimitive()) continue;
                    String resolved = BedrockGeometryBuilder.resolveTex(textures, face.get("texture").getAsString());
                    if (resolved != null) usedRefs.add(resolved);
                }
            }
        }
        if (usedRefs.isEmpty()) {
            for (String k : textures.keySet()) {
                String ref = BedrockGeometryBuilder.resolveTex(textures, "#" + k);
                if (ref != null) usedRefs.add(ref);
            }
        }

        TextureStitcher stitcher = new TextureStitcher();
        for (String ref : usedRefs) {
            BufferedImage img = assets.readTexture(ref);
            if (img == null) continue;
            String texNs = PackAssetSource.splitId(ref)[0];
            if (!keepAnimFrames || !options.allowAnimForNamespace(texNs)) {
                int w = img.getWidth();
                int h = img.getHeight();
                if (w > 0 && h > w && (h % w == 0)) {
                    img = img.getSubimage(0, 0, w, w);
                }
            }
            int frametime = readFrametimeTicks(ref);
            stitcher.add(ref, img, frametime);
        }
        return stitcher.stitch(keepAnimFrames);
    }

    private static boolean isPrecompressedAsset(String entryName) {
        String lo = entryName.toLowerCase(Locale.ROOT);
        return lo.endsWith(".png") || lo.endsWith(".ogg") || lo.endsWith(".jpg")
                || lo.endsWith(".jpeg") || lo.endsWith(".fsb");
    }

    private static String sha256Hex(byte[] data) {
        try {
            byte[] dig = MessageDigest.getInstance("SHA-256").digest(data);
            char[] hex = new char[dig.length * 2];
            char[] digits = "0123456789abcdef".toCharArray();
            for (int i = 0; i < dig.length; i++) {
                int v = dig[i] & 0xFF;
                hex[i * 2] = digits[v >>> 4];
                hex[i * 2 + 1] = digits[v & 0x0F];
            }
            return new String(hex);
        } catch (Exception e) {
            return Integer.toHexString(java.util.Arrays.hashCode(data));
        }
    }

    private static String registerDedupPng(
            String preferredBasePath, byte[] pngBytes,
            Map<String, String> byHash, Map<String, byte[]> zipFiles
    ) {
        String h = sha256Hex(pngBytes);
        String existing = byHash.get(h);
        if (existing != null) return existing;
        byHash.put(h, preferredBasePath);
        zipFiles.put(preferredBasePath + ".png", pngBytes);
        return preferredBasePath;
    }

    private static List<String> registerAtlasFrames(
            TextureStitcher.StitchedAtlas atlas,
            String basePrefix,
            int[] seqCounter,
            Map<String, String> byHash,
            Map<String, byte[]> zipFiles
    ) throws IOException {
        if (!atlas.isAnimated()) {
            byte[] png = atlas.toPngBytes();
            String h = sha256Hex(png);
            String existing = byHash.get(h);
            if (existing != null) return List.of(existing);
            String path = basePrefix + (++seqCounter[0]);
            byHash.put(h, path);
            zipFiles.put(path + ".png", png);
            return List.of(path);
        }

        int n = atlas.frameCount();
        List<String> framePaths = new ArrayList<>(n);
        int localSeq = -1;
        for (int f = 0; f < n; f++) {
            byte[] png = atlas.framePngBytes(f);
            String h = sha256Hex(png);
            String path = byHash.get(h);
            if (path == null) {
                if (localSeq < 0) localSeq = ++seqCounter[0];
                path = basePrefix + localSeq + "_f" + f;
                byHash.put(h, path);
                zipFiles.put(path + ".png", png);
            }
            framePaths.add(path);
        }
        String first = framePaths.get(0);
        boolean allSame = true;
        for (int i = 1; i < framePaths.size(); i++) {
            if (!first.equals(framePaths.get(i))) { allSame = false; break; }
        }
        return allSame ? List.of(first) : framePaths;
    }

    private static String registerItemGeometry(
            String preferredGeoId,
            String preferredFileName,
            BedrockGeometryBuilder.BuiltGeometry bg,
            Map<String, String> geoByHash,
            Map<String, byte[]> zipFiles
    ) {
        JsonObject root = bg.geometryJson();
        JsonObject desc = null;
        if (root.has("minecraft:geometry") && root.get("minecraft:geometry").isJsonArray()) {
            JsonArray arr = root.getAsJsonArray("minecraft:geometry");
            if (!arr.isEmpty() && arr.get(0).isJsonObject()) {
                JsonObject g = arr.get(0).getAsJsonObject();
                if (g.has("description") && g.get("description").isJsonObject()) {
                    desc = g.getAsJsonObject("description");
                }
            }
        }
        if (desc == null) {
            zipFiles.put(preferredFileName, COMPACT.toJson(root).getBytes(StandardCharsets.UTF_8));
            return preferredGeoId;
        }
        String origId = getStr(desc, "identifier", preferredGeoId);
        desc.addProperty("identifier", "__KZ_GEO__");
        String hash = sha256Hex(COMPACT.toJson(root).getBytes(StandardCharsets.UTF_8));
        desc.addProperty("identifier", origId);

        String existingId = geoByHash.get(hash);
        if (existingId != null) return existingId;

        geoByHash.put(hash, preferredGeoId);
        zipFiles.put(preferredFileName, COMPACT.toJson(root).getBytes(StandardCharsets.UTF_8));
        return preferredGeoId;
    }

    private static String registerDisplayAnim(
            String prefix,
            JsonObject animObj,
            JsonObject allItemAnims,
            Map<String, String> animByBody,
            int[] animSeq
    ) {
        String body = COMPACT.toJson(animObj);
        return animByBody.computeIfAbsent(body, k -> {
            String id = "animation.kaizer_j2b." + prefix + "_" + (++animSeq[0]);
            allItemAnims.add(id, animObj);
            return id;
        });
    }

    private int readFrametimeTicks(String texRef) {
        Optional<JsonObject> mcmeta = assets.readTextureMcmeta(texRef);
        if (mcmeta.isPresent() && mcmeta.get().has("animation") && mcmeta.get().get("animation").isJsonObject()) {
            JsonObject anim = mcmeta.get().getAsJsonObject("animation");
            if (anim.has("frametime") && anim.get("frametime").isJsonPrimitive()) {
                return Math.max(1, anim.get("frametime").getAsInt());
            }
        }
        return 2;
    }

    private String copyEquipmentTexture(String assetId, String layer, Map<String, byte[]> zipFiles) {
        String[] nsKey = PackAssetSource.splitId(assetId);
        // Check 1.21.4+ equipment JSON first
        Optional<JsonObject> eq = assets.readJson("assets/" + nsKey[0] + "/equipment/" + nsKey[1] + ".json");
        String texRef = null;
        if (eq.isPresent() && eq.get().has("layers") && eq.get().get("layers").isJsonObject()) {
            JsonArray arr = eq.get().getAsJsonObject("layers").getAsJsonArray(layer);
            if (arr != null && !arr.isEmpty() && arr.get(0).isJsonObject()) {
                texRef = getStr(arr.get(0).getAsJsonObject(), "texture", null);
            }
        }
        if (texRef == null) {
            texRef = nsKey[0] + ":entity/equipment/" + layer + "/" + nsKey[1];
        } else {
            String[] t = PackAssetSource.splitId(texRef);
            if (!t[1].contains("/")) texRef = t[0] + ":entity/equipment/" + layer + "/" + t[1];
        }
        String[] tNs = PackAssetSource.splitId(texRef);
        byte[] bytes = assets.readTextureBytes(texRef);
        if (bytes == null) return null;
        String dst = "textures/zarmor/" + tNs[0] + "/" + tNs[1];
        if ((dst + ".png").length() >= 76) {
            dst = "textures/zarmor/a_" + IconPackBuilder.shortHash(tNs[0] + ":" + tNs[1]);
        }
        zipFiles.putIfAbsent(dst + ".png", bytes);
        return dst;
    }

    private static JsonObject buildElytraAttachable(JsonArray elytrasArr) {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.10.0");
        JsonObject att = new JsonObject();
        JsonObject desc = new JsonObject();
        desc.addProperty("identifier", "minecraft:elytra");

        JsonObject mats = new JsonObject();
        mats.addProperty("default", "elytra");
        mats.addProperty("enchanted", "elytra_glint");
        desc.add("materials", mats);

        JsonObject texs = new JsonObject();
        texs.addProperty("default", "textures/models/armor/elytra");
        texs.addProperty("enchanted", "textures/misc/enchanted_actor_glint");

        JsonObject geos = new JsonObject();
        geos.addProperty("default", "geometry.elytra");

        int maxId = elytrasArr.size();
        JsonArray pre = new JsonArray();
        pre.add("v.kz_e = math.clamp(math.floor(q.property('kaizer:elytra')), 0, " + maxId + ");");
        pre.add("v.kz_et = v.kz_e;");
        int extraTexCursor = maxId + 1;

        for (JsonElement el : elytrasArr) {
            JsonObject o = el.getAsJsonObject();
            int id = o.get("id").getAsInt();
            if (o.has("_texFrames") && o.get("_texFrames").isJsonArray()) {
                JsonArray tf = o.getAsJsonArray("_texFrames");
                int frames = Math.max(1, tf.size());
                double fps = o.has("_fps") ? o.get("_fps").getAsDouble() : 10.0;
                texs.addProperty("e" + id, tf.get(0).getAsString());
                for (int f = 1; f < frames; f++) {
                    texs.addProperty("e" + id + "_" + f, tf.get(f).getAsString());
                }
                pre.add("v.kz_et = (v.kz_e == " + id + ") ? (" + extraTexCursor
                        + " + math.mod(math.floor(q.life_time * " + fps + "), " + frames + ")) : v.kz_et;");
                extraTexCursor += frames;
            } else if (o.has("_texBase") && o.has("frames")) {
                String base = o.get("_texBase").getAsString();
                int frames = Math.max(1, o.get("frames").getAsInt());
                double fps = o.has("_fps") ? o.get("_fps").getAsDouble() : 10.0;
                texs.addProperty("e" + id, base + "_f0");
                for (int f = 1; f < frames; f++) {
                    texs.addProperty("e" + id + "_" + f, base + "_f" + f);
                }
                pre.add("v.kz_et = (v.kz_e == " + id + ") ? (" + extraTexCursor
                        + " + math.mod(math.floor(q.life_time * " + fps + "), " + frames + ")) : v.kz_et;");
                extraTexCursor += frames;
            } else if (o.has("_tex")) {
                texs.addProperty("e" + id, o.get("_tex").getAsString());
            }
            if (o.has("_geo")) geos.addProperty("e" + id, o.get("_geo").getAsString());
        }
        desc.add("textures", texs);
        desc.add("geometry", geos);

        JsonObject anims = new JsonObject();
        anims.addProperty("default_controller", "controller.animation.elytra.default");
        anims.addProperty("default", "animation.elytra.default");
        anims.addProperty("gliding", "animation.elytra.gliding");
        anims.addProperty("sneaking", "animation.elytra.sneaking");
        anims.addProperty("sleeping", "animation.elytra.sleeping");
        anims.addProperty("swimming", "animation.elytra.swimming");
        desc.add("animations", anims);

        JsonObject scripts = new JsonObject();
        scripts.addProperty("parent_setup", "variable.chest_layer_visible = 0.0;");
        scripts.add("pre_animation", pre);
        JsonArray animate = new JsonArray();
        animate.add("default_controller");
        scripts.add("animate", animate);
        desc.add("scripts", scripts);

        JsonArray rcs = new JsonArray();
        rcs.add("controller.render.kaizer_elytra");
        desc.add("render_controllers", rcs);

        att.add("description", desc);
        root.add("minecraft:attachable", att);
        return root;
    }

    /** Builds {@code render_controllers/kaizer_elytra.render_controllers.json} switching geo/texture by {@code v.kz_e}/{@code v.kz_et}. */
    private static JsonObject buildElytraRenderController(JsonArray elytrasArr) {
        JsonObject root = new JsonObject();
        root.addProperty("format_version", "1.10.0");
        JsonObject rcs = new JsonObject();
        JsonObject rc = new JsonObject();

        JsonArray skins = new JsonArray();
        JsonArray geos = new JsonArray();
        skins.add("Texture.default");
        geos.add("Geometry.default");

        // Primary slot per elytra ID (1..N)
        for (JsonElement el : elytrasArr) {
            JsonObject o = el.getAsJsonObject();
            int id = o.get("id").getAsInt();
            boolean hasTex = o.has("_texFrames") || o.has("_texBase") || o.has("_tex");
            skins.add(hasTex ? ("Texture.e" + id) : "Texture.default");
            geos.add(o.has("_geo") ? ("Geometry.e" + id) : "Geometry.default");
        }
        // Extra animation frame slots matching extraTexCursor in buildElytraAttachable
        for (JsonElement el : elytrasArr) {
            JsonObject o = el.getAsJsonObject();
            int id = o.get("id").getAsInt();
            int frames = o.has("_texFrames") && o.get("_texFrames").isJsonArray()
                    ? o.getAsJsonArray("_texFrames").size()
                    : ((o.has("_texBase") && o.has("frames")) ? Math.max(1, o.get("frames").getAsInt()) : 0);
            if (frames > 0) {
                skins.add("Texture.e" + id);
                for (int f = 1; f < frames; f++) {
                    skins.add("Texture.e" + id + "_" + f);
                }
            }
        }

        JsonObject arrays = new JsonObject();
        JsonObject texArrs = new JsonObject();
        texArrs.add("Array.skins", skins);
        arrays.add("textures", texArrs);
        JsonObject geoArrs = new JsonObject();
        geoArrs.add("Array.geos", geos);
        arrays.add("geometries", geoArrs);
        rc.add("arrays", arrays);

        rc.addProperty("geometry", "Array.geos[v.kz_e]");
        JsonArray mats = new JsonArray();
        JsonObject m = new JsonObject();
        m.addProperty("*", "variable.is_enchanted ? Material.enchanted : Material.default");
        mats.add(m);
        rc.add("materials", mats);

        JsonArray texs = new JsonArray();
        texs.add("Array.skins[v.kz_et]");
        texs.add("Texture.enchanted");
        rc.add("textures", texs);

        rcs.add("controller.render.kaizer_elytra", rc);
        root.add("render_controllers", rcs);
        return root;
    }

    /** Exact port of KaizerStudio j2b/mod.rs furniture detection so item_display furniture stands upright & full-size! */
    private static boolean isFurnitureItem(String itemId, String baseItem, boolean hideFpOff) {
        if (hideFpOff || baseItem == null) return false;
        boolean furnBase = "minecraft:nether_brick".equals(baseItem)
                || "minecraft:barrier".equals(baseItem)
                || "minecraft:paper".equals(baseItem)
                || "minecraft:flint".equals(baseItem);
        if (!furnBase) return false;
        String lo = itemId == null ? "" : itemId.toLowerCase(Locale.ROOT);
        if (lo.contains("chestplate")) return false;
        return lo.contains("chair") || lo.contains("bench") || lo.contains("sofa")
                || lo.contains("couch") || lo.contains("table") || lo.contains("lamp")
                || lo.contains("globe") || lo.contains("candelabrum") || lo.contains("flower_basket")
                || lo.contains("showcase") || lo.contains("stool") || lo.contains("cabinet")
                || lo.contains("desk") || lo.contains("shelf") || lo.contains("plushie")
                || lo.contains("statue") || lo.contains("furniture")
                || lo.endsWith(":chest") || lo.endsWith("_chest");
    }

    /**
     * Extracts (custom_model_data -> primaryModelRef) and optional dedicated 2D GUI icon refs from 1.21.4+
     * range_dispatch definitions. Geyser legacy mappings only take integer CMD from {@code floats[0]}, so
     * {@code index != 0} dispatches are ignored and fractional / duplicate thresholds that collapse onto the same
     * integer are reported in {@code conflicts} (first entry wins, nothing is renumbered).
     */
    private static void collectCmdRangeDispatch(JsonObject def, Map<Integer, String> out,
                                                Map<Integer, String> guiIconsOut, List<String> conflicts) {
        if (def == null) return;
        String type = getStr(def, "type", "").toLowerCase(Locale.ROOT);
        if (type.endsWith("range_dispatch")) {
            String prop = getStr(def, "property", "").toLowerCase(Locale.ROOT);
            int index = def.has("index") && def.get("index").isJsonPrimitive() ? def.get("index").getAsInt() : 0;
            if (prop.endsWith("custom_model_data") && index == 0
                    && def.has("entries") && def.get("entries").isJsonArray()) {
                Map<Integer, Double> rawByCmd = new LinkedHashMap<>();
                for (JsonElement ee : def.getAsJsonArray("entries")) {
                    if (!ee.isJsonObject()) continue;
                    JsonObject eo = ee.getAsJsonObject();
                    if (!eo.has("threshold") || !eo.get("threshold").isJsonPrimitive()) continue;
                    double raw = eo.get("threshold").getAsDouble();
                    int cmd = (int) Math.round(raw);
                    if (eo.has("model") && eo.get("model").isJsonObject()) {
                        JsonObject mObj = eo.getAsJsonObject("model");
                        String ref = extractPrimaryModelRef(mObj);
                        if (ref != null && !ref.isBlank()) {
                            String kept = out.get(cmd);
                            Double keptRaw = rawByCmd.get(cmd);
                            if (kept == null) {
                                out.put(cmd, ref);
                                rawByCmd.put(cmd, raw);
                            } else if (conflicts != null && keptRaw != null && !kept.equals(ref)) {
                                conflicts.add("CMD " + fmtThreshold(keptRaw) + " and " + fmtThreshold(raw)
                                        + " both map to " + cmd + ": kept " + kept + ", skipped " + ref);
                            }
                            if (conflicts != null && Math.abs(raw - cmd) > 1e-6 && kept == null) {
                                conflicts.add("CMD threshold " + fmtThreshold(raw) + " is fractional; Geyser legacy mapping uses "
                                        + cmd + " (" + ref + ")");
                            }
                        }
                        if (guiIconsOut != null) {
                            String guiRef = extractGuiIconModelRef(mObj);
                            if (guiRef != null && !guiRef.isBlank()) guiIconsOut.putIfAbsent(cmd, guiRef);
                        }
                    }
                }
            }
        }
        if (def.has("fallback") && def.get("fallback").isJsonObject()) {
            collectCmdRangeDispatch(def.getAsJsonObject("fallback"), out, guiIconsOut, conflicts);
        }
        if (def.has("on_false") && def.get("on_false").isJsonObject()) {
            collectCmdRangeDispatch(def.getAsJsonObject("on_false"), out, guiIconsOut, conflicts);
        }
        if (def.has("on_true") && def.get("on_true").isJsonObject()) {
            collectCmdRangeDispatch(def.getAsJsonObject("on_true"), out, guiIconsOut, conflicts);
        }
        if (def.has("cases") && def.get("cases").isJsonArray()) {
            for (JsonElement ce : def.getAsJsonArray("cases")) {
                if (ce.isJsonObject() && ce.getAsJsonObject().has("model")
                        && ce.getAsJsonObject().get("model").isJsonObject()) {
                    collectCmdRangeDispatch(ce.getAsJsonObject().getAsJsonObject("model"), out, guiIconsOut, conflicts);
                }
            }
        }
    }

    /** Extracts a dedicated 2D GUI icon model ref from {@code select(display_context)} cases matching {@code "gui"}. */
    private static String extractGuiIconModelRef(JsonObject def) {
        if (def == null) return null;
        String type = getStr(def, "type", "").toLowerCase(Locale.ROOT);
        if (type.endsWith("select")) {
            String prop = getStr(def, "property", "").toLowerCase(Locale.ROOT);
            if (prop.endsWith("display_context") && def.has("cases") && def.get("cases").isJsonArray()) {
                for (JsonElement ce : def.getAsJsonArray("cases")) {
                    if (!ce.isJsonObject()) continue;
                    JsonObject co = ce.getAsJsonObject();
                    if (!matchesGuiContext(co.get("when"))) continue;
                    if (co.has("model") && co.get("model").isJsonObject()) {
                        String ref = extractPrimaryModelRef(co.getAsJsonObject("model"));
                        if (ref != null && !ref.isBlank()) return ref;
                    }
                }
            }
        }
        return null;
    }

    private static String fmtThreshold(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    private static boolean matchesGuiContext(JsonElement when) {
        if (when == null) return false;
        if (when.isJsonPrimitive()) return "gui".equalsIgnoreCase(when.getAsString());
        if (when.isJsonArray()) {
            for (JsonElement e : when.getAsJsonArray()) {
                if (e.isJsonPrimitive() && "gui".equalsIgnoreCase(e.getAsString())) return true;
            }
        }
        return false;
    }

    private boolean has3DElements(String modelRef) {
        ResolvedModelData rmd = resolveModelData(modelRef);
        return rmd != null && rmd.elements != null && !rmd.elements.isEmpty();
    }

    private static boolean isBackCosmetic(String itemId, JsonObject display) {
        String lo = itemId == null ? "" : itemId.toLowerCase(Locale.ROOT);
        if (lo.contains("wing") || lo.contains("backpack") || lo.contains("cloak") || lo.contains("cape")) {
            return true;
        }
        if (display != null && display.has("thirdperson_lefthand") && display.get("thirdperson_lefthand").isJsonObject()) {
            JsonArray tr = display.getAsJsonObject("thirdperson_lefthand").getAsJsonArray("translation");
            if (tr != null && tr.size() >= 3 && tr.get(2).getAsDouble() > 2.5) return true;
        }
        return false;
    }

    private boolean isHandheldModel(String modelRef) {
        String cur = modelRef;
        for (int i = 0; i < 12 && cur != null && !cur.isEmpty(); i++) {
            String c = cur.toLowerCase(Locale.ROOT);
            if (c.contains("handheld")) return true;
            Optional<JsonObject> opt = assets.readModel(cur);
            if (opt.isEmpty()) break;
            cur = getStr(opt.get(), "parent", "");
        }
        return false;
    }

    private static String extractPrimaryModelRef(JsonObject def) {
        if (def == null) return null;
        String type = getStr(def, "type", "model").toLowerCase(Locale.ROOT);
        if (type.endsWith("model") && def.has("model") && def.get("model").isJsonPrimitive()) {
            return def.get("model").getAsString();
        }
        // minecraft:special (trident / shield / chest ...) keeps its 3D in-hand model in "base"
        if (type.endsWith("special") && def.has("base") && def.get("base").isJsonPrimitive()) {
            return def.get("base").getAsString();
        }
        if (def.has("fallback") && def.get("fallback").isJsonObject()) {
            return extractPrimaryModelRef(def.getAsJsonObject("fallback"));
        }
        if (def.has("on_false") && def.get("on_false").isJsonObject()) {
            String r = extractPrimaryModelRef(def.getAsJsonObject("on_false"));
            if (r != null) return r;
        }
        if (def.has("on_true") && def.get("on_true").isJsonObject()) {
            String r = extractPrimaryModelRef(def.getAsJsonObject("on_true"));
            if (r != null) return r;
        }
        if (def.has("cases") && def.get("cases").isJsonArray() && !def.getAsJsonArray("cases").isEmpty()) {
            JsonObject c0 = def.getAsJsonArray("cases").get(0).getAsJsonObject();
            if (c0.has("model") && c0.get("model").isJsonObject()) return extractPrimaryModelRef(c0.getAsJsonObject("model"));
        }
        if (def.has("entries") && def.get("entries").isJsonArray() && !def.getAsJsonArray("entries").isEmpty()) {
            JsonObject e0 = def.getAsJsonArray("entries").get(0).getAsJsonObject();
            if (e0.has("model") && e0.get("model").isJsonObject()) return extractPrimaryModelRef(e0.getAsJsonObject("model"));
        }
        if (def.has("models") && def.get("models").isJsonArray() && !def.getAsJsonArray("models").isEmpty()) {
            return extractPrimaryModelRef(def.getAsJsonArray("models").get(0).getAsJsonObject());
        }
        return null;
    }

    private static String guessBaseItem(String itemId, JsonObject modelDef) {
        String lo = itemId.toLowerCase(Locale.ROOT);
        if (lo.contains("sword") || lo.contains("blade") || lo.contains("katana") || lo.contains("scythe")) return "minecraft:netherite_sword";
        if (lo.contains("pickaxe")) return "minecraft:netherite_pickaxe";
        if (lo.contains("axe")) return "minecraft:netherite_axe";
        if (lo.contains("shovel")) return "minecraft:netherite_shovel";
        if (lo.contains("hoe")) return "minecraft:netherite_hoe";
        if (lo.contains("bow")) return "minecraft:bow";
        if (lo.contains("crossbow")) return "minecraft:crossbow";
        if (lo.contains("trident")) return "minecraft:trident";
        if (lo.contains("spear")) return "minecraft:netherite_spear";
        if (lo.contains("shield")) return "minecraft:shield";
        if (lo.contains("elytra")) return "minecraft:elytra";
        if (lo.contains("helmet") || lo.contains("hat")) return "minecraft:leather_helmet";
        if (lo.contains("chestplate")) return "minecraft:leather_chestplate";
        if (lo.contains("leggings")) return "minecraft:leather_leggings";
        if (lo.contains("boots")) return "minecraft:leather_boots";
        return "minecraft:paper";
    }

    private static String spearTier(String baseItem) {
        if (baseItem == null) return "iron";
        String lo = baseItem.toLowerCase(Locale.ROOT);
        if (lo.contains("wooden")) return "wooden";
        if (lo.contains("stone")) return "stone";
        if (lo.contains("copper")) return "copper";
        if (lo.contains("golden")) return "golden";
        if (lo.contains("diamond")) return "diamond";
        if (lo.contains("netherite")) return "netherite";
        return "iron";
    }

    private static JsonObject buildSpearComponents() {
        JsonObject comps = new JsonObject();
        JsonObject consumable = new JsonObject();
        consumable.addProperty("consume_seconds", 1000.0);
        consumable.addProperty("animation", "none");
        comps.add("minecraft:consumable", consumable);
        JsonObject useFx = new JsonObject();
        useFx.addProperty("speed_multiplier", 1.0);
        comps.add("minecraft:use_effects", useFx);
        return comps;
    }

    /** Finds a 2D spear's dedicated {@code *_in_hand} texture (32x32 blade) or falls back to the rendered icon texture. */
    private String copySpearInHandTexture(
            JsonObject modelDef, String primaryModelRef, String itemId, String kzId,
            String fallbackIconTexPath, Map<String, byte[]> zipFiles
    ) {
        List<String> candidates = new ArrayList<>();
        collectModelRefs(modelDef, candidates);
        if (primaryModelRef != null) candidates.add(primaryModelRef);
        // Prefer *_in_hand model references first
        String inHandModel = candidates.stream()
                .filter(s -> s != null && s.toLowerCase(Locale.ROOT).contains("in_hand"))
                .findFirst().orElse(null);
        if (inHandModel != null) {
            ResolvedModelData rmd = resolveModelData(inHandModel);
            if (rmd != null && !rmd.textures.isEmpty()) {
                String texRef = BedrockGeometryBuilder.resolveTex(rmd.textures,
                        rmd.textures.containsKey("layer0") ? "#layer0" : ("#" + rmd.textures.keySet().iterator().next()));
                if (texRef != null) {
                    byte[] png = assets.readTextureBytes(texRef);
                    if (png != null) {
                        String dst = "textures/zmodels/sp_" + kzId;
                        zipFiles.put(dst + ".png", png);
                        return dst;
                    }
                }
            }
        }
        // Fallback: try direct <ns>:item/<key>_in_hand texture
        String[] iNs = PackAssetSource.splitId(itemId);
        String bare = iNs[1].contains("/") ? iNs[1].substring(iNs[1].lastIndexOf('/') + 1) : iNs[1];
        byte[] direct = assets.readBytes("assets/" + iNs[0] + "/textures/item/" + bare + "_in_hand.png");
        if (direct != null) {
            String dst = "textures/zmodels/sp_" + kzId;
            zipFiles.put(dst + ".png", direct);
            return dst;
        }
        return fallbackIconTexPath;
    }

    private static void collectModelRefs(JsonObject def, List<String> out) {
        if (def == null) return;
        String type = getStr(def, "type", "model").toLowerCase(Locale.ROOT);
        if (type.endsWith("model") && def.has("model") && def.get("model").isJsonPrimitive()) {
            out.add(def.get("model").getAsString());
        }
        if (def.has("fallback") && def.get("fallback").isJsonObject()) collectModelRefs(def.getAsJsonObject("fallback"), out);
        if (def.has("on_false") && def.get("on_false").isJsonObject()) collectModelRefs(def.getAsJsonObject("on_false"), out);
        if (def.has("on_true") && def.get("on_true").isJsonObject()) collectModelRefs(def.getAsJsonObject("on_true"), out);
        if (def.has("cases") && def.get("cases").isJsonArray()) {
            for (JsonElement ce : def.getAsJsonArray("cases")) {
                if (ce.isJsonObject() && ce.getAsJsonObject().has("model") && ce.getAsJsonObject().get("model").isJsonObject()) {
                    collectModelRefs(ce.getAsJsonObject().getAsJsonObject("model"), out);
                }
            }
        }
    }

    private static void addGeyserItemEntry(JsonObject itemsByBase, String baseItem, JsonObject entry) {
        JsonArray arr = itemsByBase.has(baseItem) ? itemsByBase.getAsJsonArray(baseItem) : new JsonArray();
        arr.add(entry);
        itemsByBase.add(baseItem, arr);
    }

    private static JsonObject buildItemTextureJson(Map<String, String> atlas) {
        JsonObject root = new JsonObject();
        root.addProperty("resource_pack_name", "kaizer_j2b");
        root.addProperty("texture_name", "atlas.items");
        JsonObject td = new JsonObject();
        for (Map.Entry<String, String> e : atlas.entrySet()) {
            JsonObject o = new JsonObject();
            o.addProperty("textures", e.getValue());
            td.add(e.getKey(), o);
        }
        root.add("texture_data", td);
        return root;
    }

    private static JsonObject buildTerrainTextureJson(Map<String, String> atlas) {
        JsonObject root = new JsonObject();
        root.addProperty("resource_pack_name", "kaizer_j2b");
        root.addProperty("texture_name", "atlas.terrain");
        root.addProperty("padding", 8);
        root.addProperty("num_mip_levels", 4);
        JsonObject td = new JsonObject();
        for (Map.Entry<String, String> e : atlas.entrySet()) {
            JsonObject o = new JsonObject();
            o.addProperty("textures", e.getValue());
            td.add(e.getKey(), o);
        }
        root.add("texture_data", td);
        return root;
    }

    private static String buildManifest(int patchVersion) {
        UUID hUuid = UUID.nameUUIDFromBytes("KaizerConverter:J2B:Header".getBytes(StandardCharsets.UTF_8));
        UUID mUuid = UUID.nameUUIDFromBytes("KaizerConverter:J2B:Module".getBytes(StandardCharsets.UTF_8));
        JsonObject root = new JsonObject();
        root.addProperty("format_version", 2);
        JsonObject hdr = new JsonObject();
        hdr.addProperty("name", "KaizerConverter J2B Pack");
        hdr.addProperty("description", "Auto-converted items, 3D models, armor, elytras, blocks & BetterModel entities");
        hdr.addProperty("uuid", hUuid.toString());
        hdr.add("version", verArray(1, 0, Math.max(1, patchVersion)));
        hdr.add("min_engine_version", verArray(1, 20, 0));
        root.add("header", hdr);
        JsonArray mods = new JsonArray();
        JsonObject mod = new JsonObject();
        mod.addProperty("type", "resources");
        mod.addProperty("uuid", mUuid.toString());
        mod.add("version", verArray(1, 0, Math.max(1, patchVersion)));
        mods.add(mod);
        root.add("modules", mods);
        return COMPACT.toJson(root);
    }

    private static JsonArray verArray(int a, int b, int c) {
        JsonArray arr = new JsonArray();
        arr.add(a); arr.add(b); arr.add(c);
        return arr;
    }

    private static String getStr(JsonObject o, String key, String def) {
        return (o != null && o.has(key) && o.get(key).isJsonPrimitive()) ? o.get(key).getAsString() : def;
    }

    /**
     * Normalizes vanilla sub-model stems (e.g. {@code spyglass_in_hand}, {@code shield_blocking})
     * to their real Java item ID stem, or returns {@code null} for non-item templates/helpers so
     * Geyser never logs unknown Java item warnings.
     */
    private static String normalizeVanillaItemStem(String stem) {
        if (stem == null || stem.isEmpty()) return null;
        String lo = stem.toLowerCase(Locale.ROOT);
        if ("generated".equals(lo) || "handheld".equals(lo)
                || "handheld_rod".equals(lo) || "handheld_mace".equals(lo)
                || lo.startsWith("template_") || lo.startsWith("destroy_stage")
                || lo.endsWith("_open_back") || lo.endsWith("_open_front")) {
            return null;
        }
        return switch (lo) {
            case "spyglass_in_hand" -> "spyglass";
            case "trident_in_hand", "trident_throwing" -> "trident";
            case "shield_blocking" -> "shield";
            case "fishing_rod_cast" -> "fishing_rod";
            case "broken_elytra" -> "elytra";
            case "tooting_goat_horn" -> "goat_horn";
            default -> {
                if (lo.startsWith("bow_pulling_")) yield "bow";
                if (lo.startsWith("crossbow_pulling_")
                        || "crossbow_arrow".equals(lo)
                        || "crossbow_firework".equals(lo)
                        || "crossbow_standby".equals(lo)) yield "crossbow";
                if (lo.startsWith("brush_brushing_")) yield "brush";
                if (lo.endsWith("_in_hand") && lo.length() > "_in_hand".length()) {
                    yield lo.substring(0, lo.length() - "_in_hand".length());
                }
                yield lo;
            }
        };
    }

    /**
     * {@code true} for vanilla {@code minecraft:*} fallbacks / CMD range-reset sentinels that must be skipped;
     * {@code false} for custom namespaces and for custom {@code minecraft:} models actually shipped in the pack
     * (Nexo {@code minecraft:default/*}, CraftEngine {@code item/custom/*}). Mirrors Desktop Studio
     * {@code is_vanilla_fallback_model}.
     */
    private boolean isVanillaFallbackModel(String baseItem, String modelRef) {
        String[] mNs = PackAssetSource.splitId(modelRef);
        if (!"minecraft".equals(mNs[0])) return false;
        Optional<JsonObject> json = assets.readJson("assets/minecraft/models/" + mNs[1] + ".json");
        if (json.isEmpty()) return true;
        String baseStem = PackAssetSource.splitId(baseItem)[1];
        if (mNs[1].equals("item/" + baseStem)) return true;
        JsonObject o = json.get();
        return o.has("overrides") && o.get("overrides").isJsonArray() && !o.getAsJsonArray("overrides").isEmpty();
    }

    /** Vanilla block-state models to skip: ItemsAdder {@code block/original/*} remaps, unmodified vanilla models. */
    private boolean isVanillaBlockModel(String blockKey, String modelRef) {
        String[] mNs = PackAssetSource.splitId(modelRef);
        if (mNs[1].startsWith("block/original/") || "block/empty".equals(mNs[1])) return true;
        if (!"minecraft".equals(mNs[0])) return false;
        if (mNs[1].equals("block/" + blockKey)) return true;
        return !assets.exists("assets/minecraft/models/" + mNs[1] + ".json");
    }

    private static String slotFromBaseMaterial(String baseItem) {
        if (baseItem == null) return null;
        String lo = baseItem.toLowerCase(Locale.ROOT);
        if (lo.endsWith("_helmet")) return "head";
        if (lo.endsWith("_chestplate")) return "chest";
        if (lo.endsWith("_leggings")) return "legs";
        if (lo.endsWith("_boots")) return "feet";
        return null;
    }

    /**
     * Scans {@code plugins/ItemsAdder/contents/} for {@code armors_rendering:} (leather-shader custom armor sets
     * whose raw {@code layer_1.png}/{@code layer_2.png} live in contents/ rather than generated.zip) and resolves
     * them directly into Bedrock armor attachable textures.
     */
    private static final class IaArmorIndex {
        private record ArmorLayers(Path layer1, Path layer2) {}
        private final Map<String, ArmorLayers> byItemId = new LinkedHashMap<>();
        private final Map<String, ArmorLayers> byNamespace = new LinkedHashMap<>();

        static IaArmorIndex scan(Path pluginsDir) {
            IaArmorIndex idx = new IaArmorIndex();
            if (pluginsDir == null) return idx;
            Path contents = pluginsDir.resolve("ItemsAdder").resolve("contents");
            if (!Files.isDirectory(contents)) return idx;

            org.yaml.snakeyaml.Yaml yaml = new org.yaml.snakeyaml.Yaml();
            Map<String, ArmorLayers> byArmorKey = new LinkedHashMap<>();
            Map<String, String> itemToArmorKey = new LinkedHashMap<>();

            try (java.util.stream.Stream<Path> walk = Files.walk(contents, 8)) {
                List<Path> ymls = walk.filter(p -> Files.isRegularFile(p)
                        && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".yml")).toList();
                for (Path yml : ymls) {
                    try {
                        String raw = Files.readString(yml, StandardCharsets.UTF_8);
                        if (!raw.contains("armors_rendering") && !raw.contains("custom_armor")) continue;
                        Object parsed = yaml.load(raw);
                        if (!(parsed instanceof Map<?, ?> root)) continue;
                        String ns = "";
                        if (root.get("info") instanceof Map<?, ?> info && info.get("namespace") != null) {
                            ns = String.valueOf(info.get("namespace")).trim().toLowerCase(Locale.ROOT);
                        }
                        if (ns.isEmpty()) continue;

                        // Find enclosing pack root (folder containing resourcepack/assets/)
                        Path packRoot = findIaPackRoot(yml, contents);

                        if (root.get("armors_rendering") instanceof Map<?, ?> arMap) {
                            for (Map.Entry<?, ?> ae : arMap.entrySet()) {
                                if (!(ae.getValue() instanceof Map<?, ?> aDef)) continue;
                                String armorKey = String.valueOf(ae.getKey()).trim().toLowerCase(Locale.ROOT);
                                Path l1 = resolveIaLayer(packRoot, contents, ns, aDef.get("layer_1"));
                                Path l2 = resolveIaLayer(packRoot, contents, ns, aDef.get("layer_2"));
                                if (l1 != null || l2 != null) {
                                    ArmorLayers layers = new ArmorLayers(l1, l2);
                                    byArmorKey.put(ns + ":" + armorKey, layers);
                                    byArmorKey.putIfAbsent(armorKey, layers);
                                    idx.byNamespace.putIfAbsent(ns, layers);
                                }
                            }
                        }
                        if (root.get("items") instanceof Map<?, ?> itemsMap) {
                            for (Map.Entry<?, ?> ie : itemsMap.entrySet()) {
                                if (!(ie.getValue() instanceof Map<?, ?> iDef)) continue;
                                if (!(iDef.get("specific_properties") instanceof Map<?, ?> sp)) continue;
                                if (!(sp.get("armor") instanceof Map<?, ?> arm)) continue;
                                Object ca = arm.get("custom_armor");
                                if (ca == null) continue;
                                String itemKey = ns + ":" + String.valueOf(ie.getKey()).trim().toLowerCase(Locale.ROOT);
                                String caStr = String.valueOf(ca).trim().toLowerCase(Locale.ROOT);
                                itemToArmorKey.put(itemKey, caStr.contains(":") ? caStr : (ns + ":" + caStr));
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            } catch (IOException ignored) {}

            for (Map.Entry<String, String> e : itemToArmorKey.entrySet()) {
                ArmorLayers layers = byArmorKey.get(e.getValue());
                if (layers == null && e.getValue().contains(":")) {
                    layers = byArmorKey.get(e.getValue().substring(e.getValue().indexOf(':') + 1));
                }
                if (layers != null) idx.byItemId.put(e.getKey(), layers);
            }
            return idx;
        }

        private static Path findIaPackRoot(Path yml, Path contentsRoot) {
            Path cur = yml.getParent();
            while (cur != null && !cur.equals(contentsRoot)) {
                if (Files.isDirectory(cur.resolve("resourcepack"))) return cur;
                cur = cur.getParent();
            }
            return yml.getParent();
        }

        private static Path resolveIaLayer(Path packRoot, Path contentsRoot, String defaultNs, Object refObj) {
            if (refObj == null) return null;
            String raw = String.valueOf(refObj).trim().replace('\\', '/');
            if (raw.isEmpty()) return null;
            String[] nsPath = raw.contains(":") ? PackAssetSource.splitId(raw) : new String[]{defaultNs, raw};
            String rel = nsPath[1];
            if (!rel.endsWith(".png")) rel += ".png";
            if (packRoot != null) {
                Path direct = packRoot.resolve("resourcepack/assets/" + nsPath[0] + "/textures/" + rel);
                if (Files.isRegularFile(direct)) return direct;
            }
            // Fallback: check under contents/<ns>/resourcepack/...
            Path alt = contentsRoot.resolve(nsPath[0]).resolve("resourcepack/assets/" + nsPath[0] + "/textures/" + rel);
            return Files.isRegularFile(alt) ? alt : null;
        }

        String copyArmorTexture(String pluginItemId, String slot, Map<String, byte[]> zipFiles) {
            if (pluginItemId == null || slot == null) return null;
            ArmorLayers layers = byItemId.get(pluginItemId.toLowerCase(Locale.ROOT));
            if (layers == null) return null;
            return writeLayer(layers, slot, pluginItemId, zipFiles);
        }

        String copyArmorTextureByModel(String modelRef, String slot, Map<String, byte[]> zipFiles) {
            if (modelRef == null || slot == null) return null;
            String[] nsKey = PackAssetSource.splitId(modelRef);
            // Match exact item id first (e.g., ia_auto/violethelmet -> violetset:violethelmet)
            String leaf = nsKey[1].contains("/") ? nsKey[1].substring(nsKey[1].lastIndexOf('/') + 1) : nsKey[1];
            ArmorLayers layers = byItemId.get(nsKey[0] + ":" + leaf);
            if (layers == null) {
                for (Map.Entry<String, ArmorLayers> e : byItemId.entrySet()) {
                    if (e.getKey().startsWith(nsKey[0] + ":") && (e.getKey().endsWith(leaf) || leaf.contains(e.getKey().substring(e.getKey().indexOf(':') + 1)))) {
                        layers = e.getValue();
                        break;
                    }
                }
            }
            if (layers == null) layers = byNamespace.get(nsKey[0]);
            if (layers == null) return null;
            return writeLayer(layers, slot, nsKey[0] + ":" + leaf, zipFiles);
        }

        private static String writeLayer(ArmorLayers layers, String slot, String keySeed, Map<String, byte[]> zipFiles) {
            Path src = "legs".equals(slot)
                    ? (layers.layer2() != null ? layers.layer2() : layers.layer1())
                    : (layers.layer1() != null ? layers.layer1() : layers.layer2());
            if (src == null || !Files.isRegularFile(src)) return null;
            try {
                byte[] bytes = Files.readAllBytes(src);
                String tag = "legs".equals(slot) ? "l2" : "l1";
                String dst = "textures/zarmor/ia_" + tag + "_" + IconPackBuilder.shortHash(src.toString());
                zipFiles.putIfAbsent(dst + ".png", bytes);
                return dst;
            } catch (IOException ignored) {
                return null;
            }
        }
    }
}
