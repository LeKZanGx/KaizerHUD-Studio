package kz.kaizercore;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Indexes custom item icons from installed resource packs so dynamic items (e.g. zAuctionHouse
 * listings of CraftEngine / MMOItems / ItemsAdder / Nexo custom gear) render their real custom
 * textures on BOTH Java Real Mouse dialogs (atlas sprites) and Bedrock Dynamic HUD (J2B icons),
 * falling back cleanly to vanilla icons instead of pink/black missing textures.
 */
final class CustomIconIndex {

    private final KaizerCorePlugin plugin;

    // Java: item_model ("ns:key") -> texture sprite ("tns:tpath") verified on minecraft:items atlas
    private volatile Map<String, String> javaModelToSprite = Map.of();
    // Java: "minecraft:iron_axe|1234" -> texture sprite ("tns:tpath")
    private volatile Map<String, String> javaCmdToSprite = Map.of();
    // Java: item_model ("ns:key") -> raw model ref ("mns:item/foo") for Bedrock J2B hash lookup
    private volatile Map<String, String> javaItemToModelRef = Map.of();

    // Bedrock: icon key ("kz_xxxxxxxx") -> texture path ("textures/zicons/kz_xxxxxxxx")
    private volatile Map<String, String> bedrockIconKeyToTex = Map.of();
    // Bedrock: item_model ("ns:key") -> texture path ("textures/zicons/kz_xxxxxxxx")
    private volatile Map<String, String> bedrockModelToTex = Map.of();
    // Bedrock: "minecraft:netherite_sword|1234" -> texture path
    private volatile Map<String, String> bedrockCmdToTex = Map.of();
    record JavaGlyph(String fontNs, char ch, double advance) {}

    // Java bitmap font (kaizer_icons:ic16 / kaizer_icons:ic36): bedrockTexPath -> PUA char (\uE000..)
    private volatile Map<String, Character> bedrockTexToGlyph = Map.of();
    // Java bitmap font fallback for servers without Bedrock J2B pack: javaSprite ("ns:item/foo") -> PUA char
    private volatile Map<String, Character> javaSpriteToGlyph = Map.of();
    // Vanilla 3D/2D icons from KaizerVanillaIcons.mcpack (textures/kz_vi/<key>.png)
    private volatile Set<String> bedrockVanillaIcons = Set.of();
    // Separate Java font (kaizer_vicons:ic16 / ic36) for all ~1,536 3D/2D vanilla blocks & items
    private volatile Map<String, Character> vanillaSheetGlyphs = Map.of();
    // Built-in 166-item vanilla fallback (used only when KaizerVanillaIcons.mcpack is not installed)
    private volatile Map<String, Character> vanillaItemToGlyph = Map.of();

    // Common vanilla market items with exact 16x16 rightmost non-transparent pixel column (1..16) for 0px advance drift
    private static final String[] VANILLA_MARKET_ITEMS = {
            "apple:14", "golden_apple:14", "enchanted_golden_apple:14", "bread:15", "cooked_beef:15", "cooked_porkchop:15",
            "cooked_chicken:15", "cooked_mutton:14", "cooked_salmon:15", "cooked_cod:15", "golden_carrot:16", "carrot:16",
            "potato:14", "baked_potato:15", "melon_slice:14", "sweet_berries:15", "glow_berries:14", "cookie:15", "pumpkin_pie:15", "cake:16",
            "coal:15", "charcoal:15", "raw_iron:16", "iron_ingot:16", "raw_copper:16", "copper_ingot:16", "raw_gold:16", "gold_ingot:16",
            "diamond:14", "emerald:13", "lapis_lazuli:14", "redstone:14", "quartz:15", "amethyst_shard:14", "netherite_scrap:15", "netherite_ingot:16",
            "wooden_sword:16", "stone_sword:16", "iron_sword:16", "golden_sword:16", "diamond_sword:16", "netherite_sword:16",
            "wooden_pickaxe:15", "stone_pickaxe:15", "iron_pickaxe:15", "golden_pickaxe:15", "diamond_pickaxe:15", "netherite_pickaxe:15",
            "wooden_axe:14", "stone_axe:14", "iron_axe:14", "golden_axe:14", "diamond_axe:14", "netherite_axe:14",
            "wooden_shovel:15", "stone_shovel:15", "iron_shovel:15", "golden_shovel:15", "diamond_shovel:15", "netherite_shovel:15",
            "wooden_hoe:14", "stone_hoe:14", "iron_hoe:14", "golden_hoe:14", "diamond_hoe:14", "netherite_hoe:14",
            "bow:16", "crossbow:16", "trident:15", "mace:16", "arrow:15", "spectral_arrow:15", "elytra:15", "totem_of_undying:15",
            "leather_helmet:13", "leather_chestplate:15", "leather_leggings:13", "leather_boots:13",
            "chainmail_helmet:13", "chainmail_chestplate:15", "chainmail_leggings:13", "chainmail_boots:13",
            "iron_helmet:13", "iron_chestplate:15", "iron_leggings:13", "iron_boots:13",
            "golden_helmet:13", "golden_chestplate:15", "golden_leggings:13", "golden_boots:13",
            "diamond_helmet:13", "diamond_chestplate:15", "diamond_leggings:13", "diamond_boots:13",
            "netherite_helmet:13", "netherite_chestplate:15", "netherite_leggings:13", "netherite_boots:13",
            "ender_pearl:15", "ender_eye:15", "blaze_rod:15", "blaze_powder:15", "nether_star:15", "ghast_tear:11",
            "slime_ball:14", "magma_cream:14", "shulker_shell:15", "heart_of_the_sea:15", "nautilus_shell:15", "phantom_membrane:16",
            "echo_shard:15", "breeze_rod:15", "wind_charge:14", "dragon_breath:13", "experience_bottle:14", "glass_bottle:13",
            "book:16", "enchanted_book:16", "writable_book:16", "written_book:16", "paper:16", "name_tag:15", "lead:14", "saddle:15",
            "flint_and_steel:15", "shears:14", "fishing_rod:15", "spyglass:15", "brush:15", "compass:15", "clock:15", "map:16", "filled_map:16",
            "bucket:14", "water_bucket:14", "lava_bucket:14", "milk_bucket:14", "powder_snow_bucket:14",
            "firework_rocket:14", "gunpowder:14", "string:15", "feather:15", "leather:14", "bone:16", "bone_meal:15", "ink_sac:14", "glow_ink_sac:14",
            "wheat:16", "wheat_seeds:14", "sugar_cane:15", "bamboo:15", "stick:15", "flint:15", "clay_ball:14", "brick:16", "nether_brick:16",
            "prismarine_shard:15", "prismarine_crystals:15", "rabbit_foot:14", "honey_bottle:13", "honeycomb:14", "music_disc_cat:15",
            "music_disc_13:15", "music_disc_pigstep:15", "music_disc_otherside:15", "music_disc_relic:15"
    };
    private static final int[] VANILLA_WIDTH_BY_OFFSET = buildVanillaWidths();

    private static int[] buildVanillaWidths() {
        int[] out = new int[VANILLA_MARKET_ITEMS.length];
        for (int i = 0; i < VANILLA_MARKET_ITEMS.length; i++) {
            String s = VANILLA_MARKET_ITEMS[i];
            int c = s.indexOf(':');
            out[i] = c > 0 ? Integer.parseInt(s.substring(c + 1)) : 16;
        }
        return out;
    }

    private static volatile boolean metaChecked;
    private static volatile Method mGetItemModel;
    private static volatile Method mGetCmdComp;
    private static volatile Method mCmdFloats;

    CustomIconIndex(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void reload() {
        Map<String, String> jItemToModel = new HashMap<>();
        Map<String, String> jModelToSpr = new HashMap<>();
        Map<String, String> jCmdToSpr = new HashMap<>();
        loadJavaCraftEnginePack(jItemToModel, jModelToSpr, jCmdToSpr);
        this.javaItemToModelRef = jItemToModel;
        this.javaModelToSprite = jModelToSpr;
        this.javaCmdToSprite = jCmdToSpr;

        Map<String, String> bIconToTex = new HashMap<>();
        Map<String, String> bModelToTex = new HashMap<>();
        Map<String, String> bCmdToTex = new HashMap<>();
        Set<String> bVanillaKeys = new HashSet<>();
        loadBedrockPackIcons(bIconToTex, bModelToTex, bCmdToTex, bVanillaKeys);
        this.bedrockIconKeyToTex = bIconToTex;
        this.bedrockModelToTex = bModelToTex;
        this.bedrockCmdToTex = bCmdToTex;
        this.bedrockVanillaIcons = bVanillaKeys;

        // Build/load Java bitmap icon fonts (18px + 38px):
        //  1) kaizer_icons: custom 2D/3D items (Bedrock J2B + IA/Nexo/Oraxen/CraftEngine 2D sprites)
        //  2) kaizer_vicons: all ~1,536 3D/2D vanilla Minecraft items & blocks from KaizerVanillaIcons.mcpack
        Map<String, Character> allGlyphs = syncJavaCustomIconFont(bModelToTex, bCmdToTex, jModelToSpr, jCmdToSpr);
        Map<String, Character> bGlyphs = new HashMap<>();
        Map<String, Character> jGlyphs = new HashMap<>();
        for (Map.Entry<String, Character> en : allGlyphs.entrySet()) {
            if (en.getKey().startsWith("j:")) jGlyphs.put(en.getKey().substring(2), en.getValue());
            else bGlyphs.put(en.getKey(), en.getValue());
        }
        this.bedrockTexToGlyph = bGlyphs;
        this.javaSpriteToGlyph = jGlyphs;
        this.vanillaSheetGlyphs = syncJavaVanillaIconFont(bVanillaKeys);

        if (!jModelToSpr.isEmpty() || !bIconToTex.isEmpty() || !allGlyphs.isEmpty() || !bVanillaKeys.isEmpty()) {
            plugin.getLogger().info("CustomIconIndex ready: javaSprites=" + (jModelToSpr.size() + jCmdToSpr.size())
                    + ", javaCustomGlyphs=" + allGlyphs.size()
                    + ", vanilla3DIcons=" + bVanillaKeys.size()
                    + ", bedrockIcons=" + bIconToTex.size() + ", mappings=" + (bModelToTex.size() + bCmdToTex.size()));
        }
    }

    /** Exact Bedrock 3D/2D vanilla texture path ("textures/kz_vi/<key>") when KaizerVanillaIcons.mcpack is installed, else null. */
    String bedrockVanillaTextureOf(Material mat) {
        if (mat == null || mat.isAir() || bedrockVanillaIcons.isEmpty()) return null;
        String key = mat.getKey().getKey().toLowerCase(Locale.ROOT);
        return bedrockVanillaIcons.contains(key) ? ("textures/kz_vi/" + key) : null;
    }

    /** Exact Java bitmap font glyph (custom 3D/2D -> full 3D vanilla -> built-in vanilla fallback), or null. */
    JavaGlyph javaGlyphRef(ItemStack stack, int heightPx) {
        if (stack == null || stack.getType().isAir()) return null;
        if (!bedrockTexToGlyph.isEmpty()) {
            String btex = bedrockTextureOf(stack);
            if (btex != null) {
                Character hit = bedrockTexToGlyph.get(btex);
                if (hit != null) return new JavaGlyph("kaizer_icons", hit, heightPx + 1.0);
            }
        }
        if (!javaSpriteToGlyph.isEmpty()) {
            String jspr = javaSpriteOf(stack);
            if (jspr != null) {
                Character hit = javaSpriteToGlyph.get(jspr);
                if (hit != null) return new JavaGlyph("kaizer_icons", hit, heightPx + 1.0);
            }
        }
        String key = stack.getType().getKey().getKey().toLowerCase(Locale.ROOT);
        if (!vanillaSheetGlyphs.isEmpty()) {
            Character hit = vanillaSheetGlyphs.get(key);
            if (hit != null) return new JavaGlyph("kaizer_vicons", hit, heightPx + 1.0);
        }
        if (!vanillaItemToGlyph.isEmpty()) {
            Character hit = vanillaItemToGlyph.get(key);
            if (hit != null) return new JavaGlyph("kaizer_icons", hit, javaGlyphAdvance(hit, heightPx));
        }
        return null;
    }

    /** Exact PUA glyph in {@code kaizer_icons:ic16} / {@code kaizer_icons:ic36} for any custom item (2D or 3D) or vanilla item, or null. */
    Character javaGlyphOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return null;
        if (!bedrockTexToGlyph.isEmpty()) {
            String btex = bedrockTextureOf(stack);
            if (btex != null) {
                Character hit = bedrockTexToGlyph.get(btex);
                if (hit != null) return hit;
            }
        }
        if (!javaSpriteToGlyph.isEmpty()) {
            String jspr = javaSpriteOf(stack);
            if (jspr != null) {
                Character hit = javaSpriteToGlyph.get(jspr);
                if (hit != null) return hit;
            }
        }
        if (!vanillaItemToGlyph.isEmpty()) {
            String key = stack.getType().getKey().getKey().toLowerCase(Locale.ROOT);
            return vanillaItemToGlyph.get(key);
        }
        return null;
    }

    /** Exact horizontal advance (in GUI pixels) Minecraft's BitmapProvider uses for a glyph from {@code kaizer_icons:ic16/ic36}. */
    double javaGlyphAdvance(char ch, int heightPx) {
        if (ch >= 0xF200) {
            int idx = ch - 0xF200;
            int w16 = (idx >= 0 && idx < VANILLA_WIDTH_BY_OFFSET.length) ? VANILLA_WIDTH_BY_OFFSET[idx] : 16;
            return (int) (0.5 + (double) w16 * ((double) heightPx / 16.0)) + 1;
        }
        return heightPx + 1.0;
    }

    /** Exact Java minecraft:items atlas sprite key ("ns:path"), or null if none verified. */
    String javaSpriteOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return null;
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return null;
        String im = readItemModel(meta);
        if (im != null) {
            String hit = javaModelToSprite.get(im);
            if (hit != null) return hit;
        }
        Integer cmd = readCustomModelData(meta);
        if (cmd != null) {
            String matKey = "minecraft:" + stack.getType().getKey().getKey().toLowerCase(Locale.ROOT);
            String hit = javaCmdToSprite.get(matKey + "|" + cmd);
            if (hit != null) return hit;
        }
        return null;
    }

    /** Exact Bedrock resource-pack texture path (no .png), or null if none verified in packs. */
    String bedrockTextureOf(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return null;
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return null;
        String im = readItemModel(meta);
        if (im != null) {
            String direct = bedrockModelToTex.get(im);
            if (direct != null) return direct;
            // Try J2B stable_short_id hashes using the Java model ref
            String mref = javaItemToModelRef.get(im);
            String hit = probeJ2bHash(im, mref);
            if (hit != null) return hit;
        }
        Integer cmd = readCustomModelData(meta);
        if (cmd != null) {
            String matKey = "minecraft:" + stack.getType().getKey().getKey().toLowerCase(Locale.ROOT);
            String direct = bedrockCmdToTex.get(matKey + "|" + cmd);
            if (direct != null) return direct;
        }
        return null;
    }

    private String probeJ2bHash(String fullId, String modelRef) {
        if (bedrockIconKeyToTex.isEmpty()) return null;
        String ns = fullId.contains(":") ? fullId.substring(0, fullId.indexOf(':')) : "minecraft";
        String mr = (modelRef != null && !modelRef.isEmpty()) ? modelRef : fullId;
        String[] candidates = {
                mr + "|",
                "ce|" + fullId + "|" + mr,
                "craftengine|" + fullId + "|" + mr,
                "ia|" + ns + "|" + mr,
                "nexo|" + mr,
                "oraxen|" + mr,
                fullId + "|"
        };
        for (String c : candidates) {
            String key = stableShortId(c);
            String tex = bedrockIconKeyToTex.get(key);
            if (tex != null) return tex;
        }
        return null;
    }

    /** Matches KaizerHUD Studio J2B `types::stable_short_id` (FNV-1a 64-bit -> `kz_` + 8 hex). */
    private static String stableShortId(String input) {
        long h = 0xcbf29ce484222325L;
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) {
            h ^= (b & 0xFFL);
            h *= 0x100000001b3L;
        }
        int u32 = (int) (h ^ (h >>> 32));
        return String.format(Locale.ROOT, "kz_%08x", u32);
    }

    private static void ensureMetaMethods() {
        if (metaChecked) return;
        metaChecked = true;
        try { mGetItemModel = ItemMeta.class.getMethod("getItemModel"); } catch (Throwable ignored) {}
        try {
            mGetCmdComp = ItemMeta.class.getMethod("getCustomModelDataComponent");
            mCmdFloats = mGetCmdComp.getReturnType().getMethod("getFloats");
        } catch (Throwable ignored) {}
    }

    static String readItemModel(ItemMeta meta) {
        if (meta == null) return null;
        ensureMetaMethods();
        if (mGetItemModel == null) return null;
        try {
            Object nk = mGetItemModel.invoke(meta);
            if (nk instanceof NamespacedKey k) {
                return (k.getNamespace() + ":" + k.getKey()).toLowerCase(Locale.ROOT);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    @SuppressWarnings("deprecation")
    static Integer readCustomModelData(ItemMeta meta) {
        if (meta == null) return null;
        ensureMetaMethods();
        if (mGetCmdComp != null && mCmdFloats != null) {
            try {
                Object comp = mGetCmdComp.invoke(meta);
                if (comp != null) {
                    Object list = mCmdFloats.invoke(comp);
                    if (list instanceof java.util.List<?> fl && !fl.isEmpty() && fl.get(0) instanceof Number n) {
                        return Math.round(n.floatValue());
                    }
                }
            } catch (Throwable ignored) {}
        }
        try {
            if (meta.hasCustomModelData()) return meta.getCustomModelData();
        } catch (Throwable ignored) {}
        return null;
    }

    /* ───────────────────── Java Resource Pack Scan ───────────────────── */

    private void loadJavaCraftEnginePack(Map<String, String> itemToModel,
                                         Map<String, String> modelToSprite,
                                         Map<String, String> cmdToSprite) {
        Path pluginsDir = plugin.getDataFolder().getParentFile() != null
                ? plugin.getDataFolder().getParentFile().toPath() : null;
        if (pluginsDir == null) return;
        Path[] candidates = {
                pluginsDir.resolve("CraftEngine/generated/resource_pack.zip"),
                pluginsDir.resolve("ItemsAdder/output/generated.zip"),
                pluginsDir.resolve("Nexo/pack/pack.zip"),
                pluginsDir.resolve("Oraxen/pack/pack.zip")
        };
        for (Path zp : candidates) {
            if (!Files.isRegularFile(zp)) continue;
            scanJavaPackZip(zp, itemToModel, modelToSprite, cmdToSprite);
        }
    }

    private void scanJavaPackZip(Path zipPath,
                                 Map<String, String> itemToModel,
                                 Map<String, String> modelToSprite,
                                 Map<String, String> cmdToSprite) {
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            Set<String> validSprites = new HashSet<>();
            Map<String, String> modelTex = new HashMap<>();      // "ns:item/foo" -> "tns:tpath"
            Map<String, JsonObject> itemDefs = new HashMap<>();  // "ns:key" -> json
            Map<String, JsonArray> legacyOverrides = new HashMap<>(); // "minecraft:paper" -> overrides[]

            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String name = e.getName().replace('\\', '/');
                String norm = name;
                int ai = norm.indexOf("/assets/");
                if (ai >= 0) norm = norm.substring(ai + 1);

                // 1. Collect verified sprites in minecraft:items atlas + textures/item/*.png
                if (norm.equals("assets/minecraft/atlases/items.json")) {
                    try (InputStream in = zip.getInputStream(e)) {
                        JsonObject obj = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                        JsonArray srcs = obj.getAsJsonArray("sources");
                        if (srcs != null) {
                            for (JsonElement se : srcs) {
                                if (!se.isJsonObject()) continue;
                                JsonObject so = se.getAsJsonObject();
                                if (so.has("resource")) {
                                    validSprites.add(so.get("resource").getAsString().toLowerCase(Locale.ROOT));
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                    continue;
                }
                if (norm.startsWith("assets/") && norm.endsWith(".png")) {
                    int ti = norm.indexOf("/textures/");
                    if (ti > 7) {
                        String ns = norm.substring(7, ti).toLowerCase(Locale.ROOT);
                        String rel = norm.substring(ti + 10, norm.length() - 4).toLowerCase(Locale.ROOT);
                        if (rel.startsWith("item/")) validSprites.add(ns + ":" + rel);
                    }
                    continue;
                }

                // 2. Collect model JSON textures ("assets/<ns>/models/<path>.json") + legacy CMD overrides (ItemsAdder / Oraxen / Nexo)
                if (norm.startsWith("assets/") && norm.endsWith(".json")) {
                    int mi = norm.indexOf("/models/");
                    if (mi > 7) {
                        String ns = norm.substring(7, mi).toLowerCase(Locale.ROOT);
                        String rel = norm.substring(mi + 8, norm.length() - 5).toLowerCase(Locale.ROOT);
                        try (InputStream in = zip.getInputStream(e)) {
                            JsonElement el = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                            if (el.isJsonObject()) {
                                JsonObject mo = el.getAsJsonObject();
                                String tex = pickBestModelTexture(mo);
                                if (tex != null) modelTex.put(ns + ":" + rel, tex);
                                if ("minecraft".equals(ns) && rel.startsWith("item/") && mo.has("overrides") && mo.get("overrides").isJsonArray()) {
                                    legacyOverrides.put("minecraft:" + rel.substring(5), mo.getAsJsonArray("overrides"));
                                }
                            }
                        } catch (Throwable ignored) {}
                        continue;
                    }
                    int ii = norm.indexOf("/items/");
                    if (ii > 7) {
                        String ns = norm.substring(7, ii).toLowerCase(Locale.ROOT);
                        String rel = norm.substring(ii + 7, norm.length() - 5).toLowerCase(Locale.ROOT);
                        try (InputStream in = zip.getInputStream(e)) {
                            JsonElement el = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                            if (el.isJsonObject()) itemDefs.put(ns + ":" + rel, el.getAsJsonObject());
                        } catch (Throwable ignored) {}
                    }
                }
            }

            // 2b. Resolve legacy minecraft/models/item/<mat>.json overrides (ItemsAdder / Oraxen / Nexo CustomModelData)
            for (Map.Entry<String, JsonArray> ovEn : legacyOverrides.entrySet()) {
                String matId = ovEn.getKey();
                for (JsonElement oe : ovEn.getValue()) {
                    if (!oe.isJsonObject()) continue;
                    JsonObject oo = oe.getAsJsonObject();
                    if (!oo.has("predicate") || !oo.get("predicate").isJsonObject() || !oo.has("model") || !oo.get("model").isJsonPrimitive()) continue;
                    JsonObject pred = oo.getAsJsonObject("predicate");
                    if (!pred.has("custom_model_data") || !pred.get("custom_model_data").isJsonPrimitive()) continue;
                    int cmd = (int) Math.round(pred.get("custom_model_data").getAsDouble());
                    String ref = oo.get("model").getAsString().trim().toLowerCase(Locale.ROOT);
                    if (!ref.contains(":")) ref = "minecraft:" + ref;
                    String tex = modelTex.get(ref);
                    if (tex != null && validSprites.contains(tex)) {
                        cmdToSprite.putIfAbsent(matId + "|" + cmd, tex);
                    }
                }
            }

            // 3. Resolve item definitions -> model ref -> verified atlas sprite
            for (Map.Entry<String, JsonObject> entry : itemDefs.entrySet()) {
                String fullId = entry.getKey();
                JsonObject def = entry.getValue();
                JsonElement modelEl = def.get("model");
                if (modelEl == null || !modelEl.isJsonObject()) continue;
                JsonObject mObj = modelEl.getAsJsonObject();

                // Recursively collect custom_model_data range_dispatch entries (handles both "range_dispatch" and "minecraft:range_dispatch")
                if (fullId.startsWith("minecraft:")) {
                    collectRangeDispatch(fullId, mObj, modelTex, validSprites, cmdToSprite);
                }

                String ref = firstModelRef(mObj);
                if (ref != null) {
                    itemToModel.putIfAbsent(fullId, ref);
                    String tex = modelTex.get(ref);
                    if (tex != null && validSprites.contains(tex)) {
                        modelToSprite.putIfAbsent(fullId, tex);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void collectRangeDispatch(String fullId, JsonElement el,
                                             Map<String, String> modelTex,
                                             Set<String> validSprites,
                                             Map<String, String> cmdToSprite) {
        if (el == null || !el.isJsonObject()) return;
        JsonObject o = el.getAsJsonObject();
        String type = strField(o, "type");
        if ((type.equals("range_dispatch") || type.equals("minecraft:range_dispatch")) && o.has("entries") && o.get("entries").isJsonArray()) {
            String prop = strField(o, "property");
            if (prop.isEmpty() || prop.endsWith("custom_model_data")) {
                for (JsonElement re : o.getAsJsonArray("entries")) {
                    if (!re.isJsonObject()) continue;
                    JsonObject ro = re.getAsJsonObject();
                    if (!ro.has("threshold") || !ro.get("threshold").isJsonPrimitive()) continue;
                    int cmd = (int) Math.round(ro.get("threshold").getAsDouble());
                    String ref = firstModelRef(ro.get("model"));
                    if (ref == null) continue;
                    String tex = modelTex.get(ref);
                    if (tex != null && validSprites.contains(tex)) {
                        cmdToSprite.putIfAbsent(fullId + "|" + cmd, tex);
                    }
                }
            }
        }
        for (String k : new String[]{"model", "fallback", "on_true", "on_false"}) {
            if (o.has(k)) collectRangeDispatch(fullId, o.get(k), modelTex, validSprites, cmdToSprite);
        }
        if (o.has("cases") && o.get("cases").isJsonArray()) {
            for (JsonElement c : o.getAsJsonArray("cases")) {
                if (c.isJsonObject()) collectRangeDispatch(fullId, c.getAsJsonObject().get("model"), modelTex, validSprites, cmdToSprite);
            }
        }
    }

    private static String firstModelRef(JsonElement el) {
        if (el == null) return null;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String s = el.getAsString().trim().toLowerCase(Locale.ROOT);
            return s.contains(":") ? s : ("minecraft:" + s);
        }
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            if (o.has("model") && o.get("model").isJsonPrimitive()) {
                String s = o.get("model").getAsString().trim().toLowerCase(Locale.ROOT);
                return s.contains(":") ? s : ("minecraft:" + s);
            }
            for (String k : new String[]{"model", "fallback", "on_false", "on_true"}) {
                String r = firstModelRef(o.get(k));
                if (r != null) return r;
            }
            if (o.has("models") && o.get("models").isJsonArray()) {
                for (JsonElement c : o.getAsJsonArray("models")) {
                    String r = firstModelRef(c);
                    if (r != null) return r;
                }
            }
            if (o.has("cases") && o.get("cases").isJsonArray()) {
                for (JsonElement c : o.getAsJsonArray("cases")) {
                    if (c.isJsonObject()) {
                        String r = firstModelRef(c.getAsJsonObject().get("model"));
                        if (r != null) return r;
                    }
                }
            }
        }
        return null;
    }

    private static String pickBestModelTexture(JsonObject obj) {
        JsonObject texs = obj.getAsJsonObject("textures");
        if (texs == null) return null;
        // 3D Blockbench models (elements present without a 2D layer0) use UV atlas sheets that look blank/broken as 8x8 2D sprites
        boolean is3dModel = obj.has("elements") && obj.get("elements").isJsonArray() && obj.getAsJsonArray("elements").size() > 0;
        if (texs.has("layer0") && texs.get("layer0").isJsonPrimitive()) {
            String v = normalizeTexRef(texs.get("layer0").getAsString());
            if (v != null) return v;
        }
        if (is3dModel) return null;
        String fallback = null;
        for (String pref : new String[]{"0", "all", "texture"}) {
            if (texs.has(pref) && texs.get(pref).isJsonPrimitive()) {
                String v = normalizeTexRef(texs.get(pref).getAsString());
                if (v != null) return v;
            }
        }
        for (Map.Entry<String, JsonElement> en : texs.entrySet()) {
            if ("particle".equals(en.getKey())) continue;
            if (!en.getValue().isJsonPrimitive()) continue;
            String v = normalizeTexRef(en.getValue().getAsString());
            if (v == null) continue;
            if (!v.contains("animated")) return v;
            if (fallback == null) fallback = v;
        }
        return fallback;
    }

    private static String normalizeTexRef(String raw) {
        if (raw == null) return null;
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty() || s.startsWith("#")) return null;
        return s.contains(":") ? s : ("minecraft:" + s);
    }

    private static String strField(JsonObject o, String key) {
        if (o == null || !o.has(key) || !o.get(key).isJsonPrimitive()) return "";
        return o.get(key).getAsString().trim().toLowerCase(Locale.ROOT);
    }

    /* ───────────────────── Bedrock Pack & Geyser Mapping Scan ───────────────────── */

    private void loadBedrockPackIcons(Map<String, String> iconToTex,
                                      Map<String, String> modelToTex,
                                      Map<String, String> cmdToTex,
                                      Set<String> vanillaKeys) {
        // 1. Scan all .mcpack / .zip files in PackDirs for textures/item_texture.json + textures/kz_vi/*.png
        for (Path dir : PackDirs.all(plugin)) {
            if (!Files.isDirectory(dir)) continue;
            try (var st = Files.list(dir)) {
                for (Path f : st.toList()) {
                    String low = f.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (Files.isRegularFile(f) && (low.endsWith(".mcpack") || low.endsWith(".zip"))) {
                        readItemTextureFromZip(f, iconToTex, vanillaKeys);
                    } else if (Files.isRegularFile(f) && low.equals("geyser_item_mappings.json")) {
                        readGeyserMappings(f, iconToTex, modelToTex, cmdToTex);
                    }
                }
            } catch (Throwable ignored) {}
        }

        // 2. Also scan geyser_item_mappings.json in standard Geyser / KaizerCore folders
        Path pluginsDir = plugin.getDataFolder().getParentFile() != null
                ? plugin.getDataFolder().getParentFile().toPath() : null;
        Path[] mappingPaths = {
                plugin.getDataFolder().toPath().resolve("geyser_item_mappings.json"),
                plugin.getDataFolder().toPath().resolve("packs/geyser_item_mappings.json"),
                pluginsDir != null ? pluginsDir.resolve("Geyser-Spigot/custom_mappings/geyser_item_mappings.json") : null
        };
        for (Path mp : mappingPaths) {
            if (mp != null && Files.isRegularFile(mp)) {
                readGeyserMappings(mp, iconToTex, modelToTex, cmdToTex);
            }
        }
    }

    private void readItemTextureFromZip(Path zipPath, Map<String, String> iconToTex, Set<String> vanillaKeys) {
        try (ZipFile zip = new ZipFile(zipPath.toFile())) {
            ZipEntry e = zip.getEntry("textures/item_texture.json");
            if (e != null) {
                try (InputStream in = zip.getInputStream(e)) {
                    JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
                    JsonObject td = root.getAsJsonObject("texture_data");
                    if (td != null) {
                        for (Map.Entry<String, JsonElement> en : td.entrySet()) {
                            if (!en.getValue().isJsonObject()) continue;
                            JsonElement texEl = en.getValue().getAsJsonObject().get("textures");
                            String tex = null;
                            if (texEl != null && texEl.isJsonPrimitive()) {
                                tex = texEl.getAsString().trim();
                            } else if (texEl != null && texEl.isJsonArray() && !texEl.getAsJsonArray().isEmpty()) {
                                tex = texEl.getAsJsonArray().get(0).getAsString().trim();
                            }
                            if (tex != null && !tex.isEmpty()) {
                                iconToTex.putIfAbsent(en.getKey().toLowerCase(Locale.ROOT), tex);
                            }
                        }
                    }
                }
            }
            if (vanillaKeys != null) {
                Enumeration<? extends ZipEntry> en = zip.entries();
                while (en.hasMoreElements()) {
                    ZipEntry ze = en.nextElement();
                    if (ze.isDirectory()) continue;
                    String nm = ze.getName().replace('\\', '/');
                    if (nm.startsWith("textures/kz_vi/") && nm.endsWith(".png")) {
                        String key = nm.substring("textures/kz_vi/".length(), nm.length() - 4).toLowerCase(Locale.ROOT);
                        if (!key.isEmpty() && key.indexOf('/') < 0) vanillaKeys.add(key);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private void readGeyserMappings(Path file,
                                    Map<String, String> iconToTex,
                                    Map<String, String> modelToTex,
                                    Map<String, String> cmdToTex) {
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseString(raw).getAsJsonObject();
            JsonObject items = root.getAsJsonObject("items");
            if (items == null) return;
            for (Map.Entry<String, JsonElement> en : items.entrySet()) {
                String mat = en.getKey().toLowerCase(Locale.ROOT);
                if (!en.getValue().isJsonArray()) continue;
                for (JsonElement ie : en.getValue().getAsJsonArray()) {
                    if (!ie.isJsonObject()) continue;
                    indexGeyserEntry(mat, ie.getAsJsonObject(), iconToTex, modelToTex, cmdToTex);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void indexGeyserEntry(String mat, JsonObject obj,
                                         Map<String, String> iconToTex,
                                         Map<String, String> modelToTex,
                                         Map<String, String> cmdToTex) {
        if ("group".equals(strField(obj, "type")) && obj.has("definitions") && obj.get("definitions").isJsonArray()) {
            String groupModel = (obj.has("model") && obj.get("model").isJsonPrimitive())
                    ? obj.get("model").getAsString().trim().toLowerCase(Locale.ROOT) : mat;
            for (JsonElement de : obj.getAsJsonArray("definitions")) {
                if (de.isJsonObject()) {
                    indexGeyserEntry(groupModel, de.getAsJsonObject(), iconToTex, modelToTex, cmdToTex);
                }
            }
            return;
        }
        String iconKey = null;
        if (obj.has("bedrock_options") && obj.get("bedrock_options").isJsonObject()) {
            JsonObject bo = obj.getAsJsonObject("bedrock_options");
            if (bo.has("icons") && bo.get("icons").isJsonObject()) {
                JsonElement def = bo.getAsJsonObject("icons").get("default");
                if (def != null && def.isJsonPrimitive()) {
                    iconKey = def.getAsString().trim().toLowerCase(Locale.ROOT);
                }
            }
        }
        if (iconKey == null || iconKey.isEmpty()) return;
        String tex = iconToTex.getOrDefault(iconKey, "textures/zicons/" + iconKey);
        if (obj.has("model") && obj.get("model").isJsonPrimitive()) {
            String model = obj.get("model").getAsString().trim().toLowerCase(Locale.ROOT);
            if (!model.isEmpty() && !model.equals(mat)) {
                modelToTex.putIfAbsent(model, tex);
            }
        } else if (mat != null && !mat.isEmpty() && !mat.startsWith("minecraft:")) {
            // Custom item group (e.g. custom bows/crossbows/elytras with pull/charge variants): first default definition maps the group model
            modelToTex.putIfAbsent(mat, tex);
        }
        if (obj.has("custom_model_data") && obj.get("custom_model_data").isJsonPrimitive()) {
            int cmd = (int) Math.round(obj.get("custom_model_data").getAsDouble());
            cmdToTex.putIfAbsent(mat + "|" + cmd, tex);
        }
        if (obj.has("predicate") && obj.get("predicate").isJsonObject()) {
            indexGeyserPredicate(mat, obj.getAsJsonObject("predicate"), tex, cmdToTex);
        }
        if (obj.has("predicates") && obj.get("predicates").isJsonArray()) {
            for (JsonElement pe : obj.getAsJsonArray("predicates")) {
                if (pe.isJsonObject()) indexGeyserPredicate(mat, pe.getAsJsonObject(), tex, cmdToTex);
            }
        }
    }

    private static void indexGeyserPredicate(String mat, JsonObject pred, String tex, Map<String, String> cmdToTex) {
        String prop = strField(pred, "property");
        if (!prop.isEmpty() && !prop.endsWith("custom_model_data")) return;
        if (pred.has("threshold") && pred.get("threshold").isJsonPrimitive()) {
            int cmd = (int) Math.round(pred.get("threshold").getAsDouble());
            cmdToTex.putIfAbsent(mat + "|" + cmd, tex);
        } else if (pred.has("value") && pred.get("value").isJsonPrimitive() && pred.get("value").getAsJsonPrimitive().isNumber()) {
            int cmd = (int) Math.round(pred.get("value").getAsDouble());
            cmdToTex.putIfAbsent(mat + "|" + cmd, tex);
        }
    }

    /* ───────────────────── Java Custom Icon Font Sheets (kaizer_icons:ic16 & ic36) ───────────────────── */

    private record HostTarget(String name, Path assetsRoot, Path metaRoot, String metaKind) {}

    private List<HostTarget> detectHostTargets(Path pluginsDir, String namespace) {
        List<HostTarget> targets = new ArrayList<>();
        if (Files.isDirectory(pluginsDir.resolve("CraftEngine/resources"))) {
            Path root = pluginsDir.resolve("CraftEngine/resources/kaizer_dynamic_icons");
            targets.add(new HostTarget("CraftEngine", root.resolve("resourcepack/assets/" + namespace), root, "ce"));
        }
        if (Files.isDirectory(pluginsDir.resolve("ItemsAdder/contents"))) {
            Path root = pluginsDir.resolve("ItemsAdder/contents/kaizer_dynamic_icons");
            targets.add(new HostTarget("ItemsAdder", root.resolve("resourcepack/assets/" + namespace), root, "ia"));
        }
        if (Files.isDirectory(pluginsDir.resolve("Nexo/pack"))) {
            Path root = pluginsDir.resolve("Nexo/pack/external_packs/kaizer_dynamic_icons");
            targets.add(new HostTarget("Nexo", root.resolve("assets/" + namespace), root, "mcmeta"));
        }
        if (Files.isDirectory(pluginsDir.resolve("Oraxen/pack"))) {
            Path root = pluginsDir.resolve("Oraxen/pack");
            targets.add(new HostTarget("Oraxen", root.resolve("assets/" + namespace), root, "none"));
        }
        return targets;
    }

    private List<Path> findBedrockPackZips() {
        List<Path> bedrockZips = new ArrayList<>();
        for (Path dir : PackDirs.all(plugin)) {
            if (!Files.isDirectory(dir)) continue;
            try (var st = Files.list(dir)) {
                for (Path f : st.toList()) {
                    String low = f.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (Files.isRegularFile(f) && (low.endsWith(".mcpack") || low.endsWith(".zip"))) {
                        bedrockZips.add(f);
                    }
                }
            } catch (Throwable ignored) {}
        }
        return bedrockZips;
    }

    private Map<String, Character> syncJavaCustomIconFont(Map<String, String> bModelToTex,
                                                          Map<String, String> bCmdToTex,
                                                          Map<String, String> jModelToSpr,
                                                          Map<String, String> jCmdToSpr) {
        Path pluginsDir = (plugin != null && plugin.getDataFolder().getParentFile() != null)
                ? plugin.getDataFolder().getParentFile().toPath() : null;
        if (pluginsDir == null) return Map.of();

        List<HostTarget> targets = detectHostTargets(pluginsDir, "kaizer_icons");
        if (targets.isEmpty()) return Map.of();
        List<Path> bedrockZips = findBedrockPackZips();
        List<Path> javaZips = new ArrayList<>();
        for (Path jp : new Path[]{
                pluginsDir.resolve("CraftEngine/generated/resource_pack.zip"),
                pluginsDir.resolve("ItemsAdder/output/generated.zip"),
                pluginsDir.resolve("Nexo/pack/pack.zip"),
                pluginsDir.resolve("Oraxen/pack/pack.zip")
        }) {
            if (Files.isRegularFile(jp)) javaZips.add(jp);
        }
        Path cacheDir = plugin.getDataFolder().toPath().resolve("cache/java_icons");
        return syncJavaCustomIconFontTo(cacheDir, targets, bedrockZips, javaZips, bModelToTex, bCmdToTex, jModelToSpr, jCmdToSpr);
    }

    private Map<String, Character> syncJavaVanillaIconFont(Set<String> vanillaKeys) {
        if (vanillaKeys == null || vanillaKeys.isEmpty()) return Map.of();
        Path pluginsDir = (plugin != null && plugin.getDataFolder().getParentFile() != null)
                ? plugin.getDataFolder().getParentFile().toPath() : null;
        if (pluginsDir == null) return Map.of();
        List<HostTarget> targets = detectHostTargets(pluginsDir, "kaizer_vicons");
        if (targets.isEmpty()) return Map.of();
        List<Path> packZips = findBedrockPackZips();
        if (packZips.isEmpty()) return Map.of();
        Path cacheDir = plugin.getDataFolder().toPath().resolve("cache/java_vicons");
        return syncJavaVanillaIconFontTo(cacheDir, targets, packZips, vanillaKeys);
    }

    /** Packs all ~1,536 3D/2D vanilla icons from textures/kz_vi/*.png into kaizer_vicons:ic16 (18px) & ic36 (38px) anchored 512x512 sheets. */
    Map<String, Character> syncJavaVanillaIconFontTo(Path cacheDir, List<HostTarget> targets,
                                                     List<Path> packZips, Set<String> vanillaKeys) {
        if (vanillaKeys == null || vanillaKeys.isEmpty() || targets.isEmpty() || packZips.isEmpty()) return Map.of();
        List<String> keys = new ArrayList<>(vanillaKeys);
        Collections.sort(keys);

        StringBuilder stampSb = new StringBuilder("vv1|").append(keys.size());
        for (HostTarget ht : targets) stampSb.append('|').append(ht.name());
        for (Path p : packZips) {
            try { stampSb.append('|').append(p.getFileName()).append(':').append(Files.size(p)).append(':').append(Files.getLastModifiedTime(p).toMillis()); } catch (Throwable ignored) {}
        }
        String stamp = stampSb.toString();
        Path stampFile = cacheDir.resolve(".stamp");
        Path indexFile = cacheDir.resolve("index.json");

        try {
            boolean allExist = true;
            for (HostTarget ht : targets) {
                if (!Files.isRegularFile(ht.assetsRoot().resolve("font/ic16.json"))) { allExist = false; break; }
            }
            if (allExist && Files.isRegularFile(stampFile) && Files.isRegularFile(indexFile)
                    && stamp.equals(Files.readString(stampFile, StandardCharsets.UTF_8).trim())) {
                return readGlyphIndex(indexFile);
            }
        } catch (Throwable ignored) {}

        final int CELL = 32, GRID = 16, PER_SHEET = GRID * GRID; // 512x512 per sheet (256 icons)
        Map<String, Character> map = new HashMap<>(keys.size());
        List<ZipFile> openZips = new ArrayList<>();
        try {
            for (Path zp : packZips) {
                try { openZips.add(new ZipFile(zp.toFile())); } catch (Throwable ignored) {}
            }
            List<String> foundKeys = new ArrayList<>(keys.size());
            List<BufferedImage> foundImgs = new ArrayList<>(keys.size());
            for (String k : keys) {
                if (foundKeys.size() >= 6000) break;
                BufferedImage img = loadImageFromZips(openZips, "textures/kz_vi/" + k + ".png");
                if (img != null && img.getWidth() > 0 && img.getHeight() > 0) {
                    foundKeys.add(k);
                    foundImgs.add(img);
                }
            }
            if (foundKeys.isEmpty()) return Map.of();

            int sheetCount = (foundKeys.size() + PER_SHEET - 1) / PER_SHEET;
            List<BufferedImage> sheets = new ArrayList<>(sheetCount);
            StringBuilder prov16 = new StringBuilder();
            StringBuilder prov36 = new StringBuilder();

            for (int si = 0; si < sheetCount; si++) {
                int start = si * PER_SHEET;
                int end = Math.min(foundKeys.size(), start + PER_SHEET);
                int rows = (end - start + GRID - 1) / GRID;
                BufferedImage sheet = new BufferedImage(GRID * CELL, rows * CELL, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = sheet.createGraphics();
                try {
                    StringBuilder charsJson = new StringBuilder("[");
                    for (int r = 0; r < rows; r++) {
                        if (r > 0) charsJson.append(',');
                        charsJson.append('"');
                        for (int c = 0; c < GRID; c++) {
                            int idx = start + r * GRID + c;
                            if (idx < end) {
                                char cp = (char) (0xE000 + idx);
                                map.put(foundKeys.get(idx), cp);
                                BufferedImage src = foundImgs.get(idx);
                                int sw = src.getWidth(), sh = src.getHeight();
                                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                                        sw <= CELL ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
                                                   : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                                int dx = c * CELL, dy = r * CELL;
                                g.drawImage(src, dx, dy, dx + CELL, dy + CELL, 0, 0, sw, sh, null);
                                int corner = sheet.getRGB(dx + CELL - 1, dy + CELL - 1);
                                if ((corner >>> 24) == 0) {
                                    sheet.setRGB(dx + CELL - 1, dy + CELL - 1, 0x01000000);
                                }
                                charsJson.append(String.format(Locale.ROOT, "\\u%04X", (int) cp));
                            } else {
                                charsJson.append("\\u0000");
                            }
                        }
                        charsJson.append('"');
                    }
                    charsJson.append(']');

                    if (si > 0) { prov16.append(','); prov36.append(','); }
                    prov16.append("{\"type\":\"bitmap\",\"file\":\"kaizer_vicons:vsheet_").append(si)
                            .append(".png\",\"ascent\":5,\"height\":18,\"chars\":").append(charsJson).append('}');
                    prov36.append("{\"type\":\"bitmap\",\"file\":\"kaizer_vicons:vsheet_").append(si)
                            .append(".png\",\"ascent\":7,\"height\":38,\"chars\":").append(charsJson).append('}');
                } finally {
                    g.dispose();
                }
                sheets.add(sheet);
            }

            String ic16Json = "{\"providers\":[" + prov16 + "]}\n";
            String ic36Json = "{\"providers\":[" + prov36 + "]}\n";
            List<String> hostNames = new ArrayList<>();
            for (HostTarget ht : targets) {
                Path texDir = ht.assetsRoot().resolve("textures");
                Path fontDir = ht.assetsRoot().resolve("font");
                Files.createDirectories(texDir);
                Files.createDirectories(fontDir);
                for (int si = 0; si < sheets.size(); si++) {
                    ImageIO.write(sheets.get(si), "PNG", texDir.resolve("vsheet_" + si + ".png").toFile());
                }
                Files.writeString(fontDir.resolve("ic16.json"), ic16Json, StandardCharsets.UTF_8);
                Files.writeString(fontDir.resolve("ic36.json"), ic36Json, StandardCharsets.UTF_8);
                if ("ce".equals(ht.metaKind())) {
                    Path py = ht.metaRoot().resolve("pack.yml");
                    if (!Files.isRegularFile(py)) {
                        Files.writeString(py,
                                "author: KaizerCore\nversion: 1.0.0\ndescription: Auto-generated Java item icon sheets for Real Mouse menus\nnamespace: kaizer_dynamic_icons\nenable: true\n",
                                StandardCharsets.UTF_8);
                    }
                } else if ("mcmeta".equals(ht.metaKind())) {
                    Path pm = ht.metaRoot().resolve("pack.mcmeta");
                    if (!Files.isRegularFile(pm)) {
                        Files.writeString(pm,
                                "{\"pack\":{\"pack_format\":46,\"min_format\":34,\"max_format\":999,\"description\":\"KaizerCore dynamic item icons\"}}\n",
                                StandardCharsets.UTF_8);
                    }
                }
                hostNames.add(ht.name());
            }

            Files.createDirectories(cacheDir);
            JsonObject idxObj = new JsonObject();
            for (Map.Entry<String, Character> en : map.entrySet()) {
                idxObj.addProperty(en.getKey(), (int) en.getValue());
            }
            Files.writeString(indexFile, idxObj.toString(), StandardCharsets.UTF_8);
            Files.writeString(stampFile, stamp + "\n", StandardCharsets.UTF_8);

            if (plugin != null) {
                plugin.getLogger().info("CustomIconIndex: built Java 3D vanilla icon font (" + map.size()
                        + " items/blocks in " + sheetCount + " sheets) for [" + String.join(", ", hostNames) + "]");
            }
            return map;
        } catch (Throwable t) {
            if (plugin != null) plugin.getLogger().warning("CustomIconIndex: failed building Java vanilla icon font: " + t.getMessage());
            return Map.of();
        } finally {
            for (ZipFile z : openZips) {
                try { z.close(); } catch (Throwable ignored) {}
            }
        }
    }

    Map<String, Character> syncJavaCustomIconFontTo(Path cacheDir, List<HostTarget> targets,
                                                    List<Path> bedrockZips, List<Path> javaZips,
                                                    Map<String, String> bModelToTex, Map<String, String> bCmdToTex,
                                                    Map<String, String> jModelToSpr, Map<String, String> jCmdToSpr) {
        if (targets.isEmpty()) return Map.of();
        Set<String> wantedBedrock = new LinkedHashSet<>();
        wantedBedrock.addAll(bModelToTex.values());
        wantedBedrock.addAll(bCmdToTex.values());
        List<String> bedrockList = new ArrayList<>(wantedBedrock);
        Collections.sort(bedrockList);

        // Only pack Java 2D sprites for items NOT already covered by a Bedrock J2B render (avoids bloat while supporting pure-Java IA/Nexo/Oraxen/CE!)
        Set<String> wantedJava = new LinkedHashSet<>();
        for (Map.Entry<String, String> en : jModelToSpr.entrySet()) {
            if (!bModelToTex.containsKey(en.getKey())) wantedJava.add(en.getValue());
        }
        for (Map.Entry<String, String> en : jCmdToSpr.entrySet()) {
            if (!bCmdToTex.containsKey(en.getKey())) wantedJava.add(en.getValue());
        }
        List<String> javaList = new ArrayList<>(wantedJava);
        Collections.sort(javaList);

        StringBuilder stampSb = new StringBuilder("v4|").append(bedrockList.size()).append('|').append(javaList.size());
        for (HostTarget ht : targets) stampSb.append('|').append(ht.name());
        for (Path p : bedrockZips) {
            try { stampSb.append("|b:").append(p.getFileName()).append(':').append(Files.size(p)).append(':').append(Files.getLastModifiedTime(p).toMillis()); } catch (Throwable ignored) {}
        }
        for (Path p : javaZips) {
            try { stampSb.append("|j:").append(p.getFileName()).append(':').append(Files.size(p)).append(':').append(Files.getLastModifiedTime(p).toMillis()); } catch (Throwable ignored) {}
        }
        String stamp = stampSb.toString();
        Path stampFile = cacheDir.resolve(".stamp");
        Path indexFile = cacheDir.resolve("index.json");

        try {
            boolean allExist = true;
            for (HostTarget ht : targets) {
                if (!Files.isRegularFile(ht.assetsRoot().resolve("font/ic16.json"))) { allExist = false; break; }
            }
            if (allExist && Files.isRegularFile(stampFile) && Files.isRegularFile(indexFile)
                    && stamp.equals(Files.readString(stampFile, StandardCharsets.UTF_8).trim())) {
                this.vanillaItemToGlyph = buildVanillaGlyphMap();
                return readGlyphIndex(indexFile);
            }
        } catch (Throwable ignored) {}

        // Build 1024x1024 sprite sheets (16x16 grid of 64x64 cells = 256 icons per sheet)
        final int CELL = 64, GRID = 16, PER_SHEET = GRID * GRID;
        Map<String, Character> map = new HashMap<>();
        List<ZipFile> openBedrock = new ArrayList<>();
        List<ZipFile> openJava = new ArrayList<>();
        try {
            for (Path zp : bedrockZips) {
                try { openBedrock.add(new ZipFile(zp.toFile())); } catch (Throwable ignored) {}
            }
            for (Path zp : javaZips) {
                try { openJava.add(new ZipFile(zp.toFile())); } catch (Throwable ignored) {}
            }

            List<String> foundKeys = new ArrayList<>();
            List<BufferedImage> foundImgs = new ArrayList<>();
            for (String tex : bedrockList) {
                if (foundKeys.size() >= 4500) break; // stay inside E000..F193 (below vanilla F200)
                String entryPath = tex.endsWith(".png") ? tex : (tex + ".png");
                BufferedImage img = loadImageFromZips(openBedrock, entryPath);
                if (img != null && img.getWidth() > 0 && img.getHeight() > 0) {
                    foundKeys.add(tex);
                    foundImgs.add(img);
                }
            }
            for (String spr : javaList) {
                if (foundKeys.size() >= 4500) break;
                int col = spr.indexOf(':');
                if (col <= 0 || col + 1 >= spr.length()) continue;
                String entryPath = "assets/" + spr.substring(0, col) + "/textures/" + spr.substring(col + 1) + ".png";
                BufferedImage img = loadImageFromZips(openJava, entryPath);
                if (img != null && img.getWidth() > 0 && img.getHeight() > 0) {
                    foundKeys.add("j:" + spr);
                    foundImgs.add(img);
                }
            }

            int sheetCount = foundKeys.isEmpty() ? 0 : (foundKeys.size() + PER_SHEET - 1) / PER_SHEET;
            List<BufferedImage> sheets = new ArrayList<>(sheetCount);
            StringBuilder prov16 = new StringBuilder();
            StringBuilder prov36 = new StringBuilder();

            for (int si = 0; si < sheetCount; si++) {
                int start = si * PER_SHEET;
                int end = Math.min(foundKeys.size(), start + PER_SHEET);
                int rows = (end - start + GRID - 1) / GRID;
                BufferedImage sheet = new BufferedImage(GRID * CELL, rows * CELL, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = sheet.createGraphics();
                try {
                    StringBuilder charsJson = new StringBuilder("[");
                    for (int r = 0; r < rows; r++) {
                        if (r > 0) charsJson.append(',');
                        charsJson.append('"');
                        for (int c = 0; c < GRID; c++) {
                            int idx = start + r * GRID + c;
                            if (idx < end) {
                                char cp = (char) (0xE000 + idx);
                                map.put(foundKeys.get(idx), cp);
                                BufferedImage src = foundImgs.get(idx);
                                int sw = src.getWidth(), sh = src.getHeight();
                                int cropH = (sh >= sw * 2 && sw > 0) ? sw : sh;
                                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                                        sw <= 32 ? RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR
                                                 : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                                int dx = c * CELL, dy = r * CELL;
                                g.drawImage(src, dx, dy, dx + CELL, dy + CELL, 0, 0, sw, cropH, null);
                                int corner = sheet.getRGB(dx + CELL - 1, dy + CELL - 1);
                                if ((corner >>> 24) == 0) {
                                    sheet.setRGB(dx + CELL - 1, dy + CELL - 1, 0x01000000);
                                }
                                charsJson.append(String.format(Locale.ROOT, "\\u%04X", (int) cp));
                            } else {
                                charsJson.append("\\u0000");
                            }
                        }
                        charsJson.append('"');
                    }
                    charsJson.append(']');

                    if (prov16.length() > 0) { prov16.append(','); prov36.append(','); }
                    prov16.append("{\"type\":\"bitmap\",\"file\":\"kaizer_icons:sheet_").append(si)
                            .append(".png\",\"ascent\":5,\"height\":18,\"chars\":").append(charsJson).append('}');
                    prov36.append("{\"type\":\"bitmap\",\"file\":\"kaizer_icons:sheet_").append(si)
                            .append(".png\",\"ascent\":7,\"height\":38,\"chars\":").append(charsJson).append('}');
                } finally {
                    g.dispose();
                }
                sheets.add(sheet);
            }

            // Append direct vanilla minecraft:item/*.png bitmap providers at U+F200.. so vanilla items are also 18x18 / 38x38 on Java!
            Map<String, Character> vMap = buildVanillaGlyphMap();
            for (Map.Entry<String, Character> ve : vMap.entrySet()) {
                String k = ve.getKey();
                String spritePath = switch (k) {
                    case "crossbow" -> "minecraft:item/crossbow_standby.png";
                    case "compass" -> "minecraft:item/compass_16.png";
                    case "clock" -> "minecraft:item/clock_00.png";
                    case "enchanted_golden_apple" -> "minecraft:item/golden_apple.png";
                    default -> "minecraft:item/" + k + ".png";
                };
                String cpEsc = String.format(Locale.ROOT, "\\u%04X", (int) ve.getValue().charValue());
                if (prov16.length() > 0) { prov16.append(','); prov36.append(','); }
                prov16.append("{\"type\":\"bitmap\",\"file\":\"").append(spritePath)
                        .append("\",\"ascent\":5,\"height\":18,\"chars\":[\"").append(cpEsc).append("\"]}");
                prov36.append("{\"type\":\"bitmap\",\"file\":\"").append(spritePath)
                        .append("\",\"ascent\":7,\"height\":38,\"chars\":[\"").append(cpEsc).append("\"]}");
            }
            this.vanillaItemToGlyph = vMap;

            String ic16Json = "{\"providers\":[" + prov16 + "]}\n";
            String ic36Json = "{\"providers\":[" + prov36 + "]}\n";
            List<String> hostNames = new ArrayList<>();
            for (HostTarget ht : targets) {
                Path texDir = ht.assetsRoot().resolve("textures");
                Path fontDir = ht.assetsRoot().resolve("font");
                Files.createDirectories(texDir);
                Files.createDirectories(fontDir);
                for (int si = 0; si < sheets.size(); si++) {
                    ImageIO.write(sheets.get(si), "PNG", texDir.resolve("sheet_" + si + ".png").toFile());
                }
                Files.writeString(fontDir.resolve("ic16.json"), ic16Json, StandardCharsets.UTF_8);
                Files.writeString(fontDir.resolve("ic36.json"), ic36Json, StandardCharsets.UTF_8);
                if ("ce".equals(ht.metaKind())) {
                    Files.writeString(ht.metaRoot().resolve("pack.yml"),
                            "author: KaizerCore\nversion: 1.0.0\ndescription: Auto-generated Java custom item icon sheets for Real Mouse menus\nnamespace: kaizer_dynamic_icons\nenable: true\n",
                            StandardCharsets.UTF_8);
                } else if ("mcmeta".equals(ht.metaKind())) {
                    Files.writeString(ht.metaRoot().resolve("pack.mcmeta"),
                            "{\"pack\":{\"pack_format\":46,\"min_format\":34,\"max_format\":999,\"description\":\"KaizerCore dynamic custom item icons\"}}\n",
                            StandardCharsets.UTF_8);
                }
                hostNames.add(ht.name());
            }

            Files.createDirectories(cacheDir);
            JsonObject idxObj = new JsonObject();
            for (Map.Entry<String, Character> en : map.entrySet()) {
                idxObj.addProperty(en.getKey(), (int) en.getValue());
            }
            Files.writeString(indexFile, idxObj.toString(), StandardCharsets.UTF_8);
            Files.writeString(stampFile, stamp + "\n", StandardCharsets.UTF_8);

            if (plugin != null) {
                plugin.getLogger().info("CustomIconIndex: built Java custom icon font (" + map.size()
                        + " custom + " + vMap.size() + " vanilla icons in " + sheetCount + " sheets) for ["
                        + String.join(", ", hostNames) + "] — reload your pack plugin once to bundle.");
            }
            return map;
        } catch (Throwable t) {
            if (plugin != null) plugin.getLogger().warning("CustomIconIndex: failed building Java icon font: " + t.getMessage());
            return Map.of();
        } finally {
            for (ZipFile z : openBedrock) {
                try { z.close(); } catch (Throwable ignored) {}
            }
            for (ZipFile z : openJava) {
                try { z.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static Map<String, Character> buildVanillaGlyphMap() {
        Map<String, Character> m = new java.util.LinkedHashMap<>(VANILLA_MARKET_ITEMS.length);
        for (int i = 0; i < VANILLA_MARKET_ITEMS.length; i++) {
            String s = VANILLA_MARKET_ITEMS[i];
            int c = s.indexOf(':');
            m.put(c > 0 ? s.substring(0, c) : s, (char) (0xF200 + i));
        }
        return m;
    }

    private static BufferedImage loadImageFromZips(List<ZipFile> zips, String entryPath) {
        for (ZipFile z : zips) {
            ZipEntry e = z.getEntry(entryPath);
            if (e == null) continue;
            try (InputStream in = z.getInputStream(e)) {
                return ImageIO.read(in);
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static Map<String, Character> readGlyphIndex(Path indexFile) throws Exception {
        String raw = Files.readString(indexFile, StandardCharsets.UTF_8);
        JsonObject obj = JsonParser.parseString(raw).getAsJsonObject();
        Map<String, Character> out = new HashMap<>(obj.size());
        for (Map.Entry<String, JsonElement> en : obj.entrySet()) {
            if (en.getValue().isJsonPrimitive()) {
                out.put(en.getKey(), (char) en.getValue().getAsInt());
            }
        }
        return out;
    }
}
