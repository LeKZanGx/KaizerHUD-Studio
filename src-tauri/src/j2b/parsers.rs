//! Unified Java resource-pack & plugin item/armor/atlas discovery:
//! - Vanilla 1.21.4+ `assets/<ns>/items/**/*.json` (`model`, `condition`, `select`, `range_dispatch`, `composite`)
//! - Vanilla legacy `assets/<ns>/models/item/*.json` (`overrides`)
//! - ItemsAdder (`ia_overlay_*` atlases, CIT leather armor, 1.21.2+ equipment, `contents/*/configs/**/*.yml`)
//! - Nexo (`items/**/*.yml` + `assets/nexo/textures/entity/equipment/`)
//! - Oraxen (`assets/oraxen/items/*.json`, `equipment/*.json`, `items/**/*.yml`)
//! - CraftEngine (`configuration/items/**/*.yml` + `assets/*/items/*.json`)

use crate::j2b::types::{
    humanize_name, normalize_ref, split_ns, stable_short_id, ArmorLayerInfo, ArmorSlot,
    ConversionDiagnostic, DiscoveredItem, ItemKind, ItemPredicate,
};
use crate::j2b::vfs::{infer_armor_slot, infer_item_kind, vanilla_max_damage, PackVfs};
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet, HashMap};

pub struct DiscoveryOutput {
    pub items: Vec<DiscoveredItem>,
    pub armor_layers: BTreeMap<String, ArmorLayerInfo>,
    pub sprite_aliases: HashMap<String, String>,
    pub detected_ecosystems: Vec<String>,
    pub diagnostics: Vec<ConversionDiagnostic>,
}

pub fn discover_all(vfs: &mut PackVfs) -> DiscoveryOutput {
    let mut items: Vec<DiscoveredItem> = Vec::new();
    let mut armor_layers: BTreeMap<String, ArmorLayerInfo> = BTreeMap::new();
    let mut ecosystems: BTreeSet<String> = BTreeSet::new();
    let mut diagnostics: Vec<ConversionDiagnostic> = Vec::new();

    // 0. Synthesize dynamic `paletted_permutations` armor/item trim textures from `atlases/*.json`
    let synth_trims = vfs.synthesize_paletted_permutations();
    if synth_trims > 0 {
        ecosystems.insert("Armor Trims".into());
    }

    // 1. Sprite alias map from Minecraft / ItemsAdder overlay atlases
    let sprite_aliases = build_sprite_aliases(vfs, &mut ecosystems);

    // 2. Discover armor equipment layers across vanilla 1.21.2+, ItemsAdder, Nexo, Oraxen, and Armor Trims
    discover_armor_layers(vfs, &mut armor_layers, &mut ecosystems);

    // 3. Discover plugin YAML definitions (Nexo, ItemsAdder, Oraxen, CraftEngine + cache/custom_model_data)
    //    FIRST so custom-namespace 1.21.4+ `assets/<ns>/items/*.json` trees already know their real
    //    `base_item` (e.g. `minecraft:bow`, `minecraft:shield`, `minecraft:netherite_chestplate`, `minecraft:nether_brick`)
    //    when walking `using_item` / `pulling` / `blocking` condition branches!
    let mut plugin_items: Vec<DiscoveredItem> = Vec::new();
    let ce_default_material = discover_plugin_yamls(
        vfs,
        &mut plugin_items,
        &mut armor_layers,
        &mut ecosystems,
        &mut diagnostics,
    );
    let known_base_by_model = build_known_base_by_model(&plugin_items);

    // 4. Discover 1.21.4+ client item definitions (`assets/<ns>/items/**/*.json`),
    //    including multi-part `composite` & `transformation` models synthesized into VFS.
    let mut synthesized_models: Vec<(String, Vec<u8>)> = Vec::new();
    discover_modern_items(
        vfs,
        &known_base_by_model,
        ce_default_material.as_deref(),
        &mut items,
        &mut ecosystems,
        &mut diagnostics,
        &mut synthesized_models,
    );
    for (p, b) in synthesized_models {
        vfs.insert_virtual_file(p, b);
    }

    // 5. Discover legacy `assets/<ns>/models/item/*.json` overrides
    discover_legacy_overrides(vfs, &mut items, &mut ecosystems, &mut diagnostics);

    // 5b. Enrich pack-discovered items with real base_item, display_name, armor/equipment_asset from plugin configs,
    // and only append plugin items that were not already represented by a pack item definition!
    let consumed = enrich_items_from_plugin_configs(&mut items, &plugin_items);
    for (idx, p) in plugin_items.into_iter().enumerate() {
        if !consumed[idx] {
            items.push(p);
        }
    }

    // 6. Never surface vanilla `minecraft:*` fallback/sentinel models unless the pack actually ships
    //    a custom model JSON at that path (e.g. CraftEngine `assets/minecraft/models/item/custom/*`)
    //    or a plugin config supplied explicit inline textures, then deduplicate cleanly.
    items.retain(|it| {
        !is_vanilla_fallback_model(vfs, &it.base_item, &it.model_ref)
            || !it.inline_textures.is_empty()
    });
    let deduped = deduplicate_items(items);

    DiscoveryOutput {
        items: deduped,
        armor_layers,
        sprite_aliases,
        detected_ecosystems: ecosystems.into_iter().collect(),
        diagnostics,
    }
}

/// Only the items the plugin configs declare (ItemsAdder / Nexo / Oraxen / CraftEngine), with their model,
/// plus the sprite aliases needed to resolve it. Used by GUI Studio's plugin packs.
pub fn discover_plugin_items(vfs: &PackVfs) -> (Vec<DiscoveredItem>, HashMap<String, String>) {
    let mut ecosystems = BTreeSet::new();
    let aliases = build_sprite_aliases(vfs, &mut ecosystems);
    let mut items = Vec::new();
    discover_plugin_yamls(vfs, &mut items, &mut BTreeMap::new(), &mut ecosystems, &mut Vec::new());
    (items, aliases)
}

/* ───────────────────────── 1. Atlas Sprite Remapping ───────────────────────── */

fn build_sprite_aliases(vfs: &PackVfs, ecosystems: &mut BTreeSet<String>) -> HashMap<String, String> {
    let mut map = HashMap::new();
    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !low.ends_with(".json") || !low.contains("/atlases/") {
            continue;
        }
        if low.contains("ia_overlay") {
            ecosystems.insert("ItemsAdder".into());
        }
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        let Ok(val) = serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')) else {
            continue;
        };
        let Some(sources) = val.get("sources").and_then(|v| v.as_array()) else {
            continue;
        };
        for src in sources {
            let ty = src.get("type").and_then(|v| v.as_str()).unwrap_or("");
            if ty.ends_with("single") {
                if let (Some(resource), Some(sprite)) = (
                    src.get("resource").and_then(|v| v.as_str()),
                    src.get("sprite").and_then(|v| v.as_str()),
                ) {
                    map.insert(normalize_ref(sprite), normalize_ref(resource));
                    map.insert(sprite.to_string(), normalize_ref(resource));
                }
            }
        }
    }
    map
}

/* ───────────────────────── 2. Armor & Equipment Layers ───────────────────────── */

fn discover_armor_layers(
    vfs: &PackVfs,
    armor_layers: &mut BTreeMap<String, ArmorLayerInfo>,
    ecosystems: &mut BTreeSet<String>,
) {
    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();

        // A. 1.21.2+ equipment JSON (`assets/<ns>/equipment/<id>.json` or `models/equipment/<id>.json`)
        if low.ends_with(".json")
            && (low.contains("/equipment/") && low.contains("assets/"))
        {
            if let Some((ns, id)) = extract_ns_and_subpath(path, "/equipment/") {
                let id = id.strip_suffix(".json").unwrap_or(&id).to_string();
                let key = format!("{}:{}", ns, id);
                if let Ok(raw) = std::str::from_utf8(bytes) {
                    if let Ok(val) = serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')) {
                        if let Some(layers) = val.get("layers").and_then(|v| v.as_object()) {
                            let humanoid = first_equipment_layer_tex(layers.get("humanoid"), "humanoid");
                            let leggings = first_equipment_layer_tex(layers.get("humanoid_leggings"), "humanoid_leggings");
                            let wings = first_equipment_layer_tex(layers.get("wings"), "wings");
                            let dyeable = layers.values().any(|arr| {
                                arr.as_array()
                                    .map(|a| a.iter().any(|l| l.get("dyeable").is_some()))
                                    .unwrap_or(false)
                            });
                            if humanoid.is_some() || leggings.is_some() || wings.is_some() {
                                let src = if low.contains("ia_overlay") {
                                    ecosystems.insert("ItemsAdder".into());
                                    "itemsadder"
                                } else if ns == "nexo" {
                                    ecosystems.insert("Nexo".into());
                                    "nexo"
                                } else if ns == "oraxen" {
                                    ecosystems.insert("Oraxen".into());
                                    "oraxen"
                                } else {
                                    "vanilla_modern"
                                };
                                armor_layers.insert(
                                    key.clone(),
                                    ArmorLayerInfo {
                                        asset_id: key,
                                        source: src.into(),
                                        humanoid_texture: humanoid,
                                        leggings_texture: leggings,
                                        wings_texture: wings,
                                        dyeable,
                                    },
                                );
                            }
                        }
                    }
                }
            }
        }

        // B. Direct equipment textures (`assets/<ns>/textures/entity/equipment/{humanoid,humanoid_leggings,wings}/*.png`)
        if low.ends_with(".png") && low.contains("/textures/entity/equipment/") {
            for (kind_dir, is_legs, is_wings) in [
                ("/textures/entity/equipment/humanoid/", false, false),
                ("/textures/entity/equipment/humanoid_leggings/", true, false),
                ("/textures/entity/equipment/wings/", false, true),
            ] {
                if let Some((ns, rel)) = extract_ns_and_subpath(path, kind_dir) {
                    let stem = rel.strip_suffix(".png").unwrap_or(&rel);
                    let key = format!("{}:{}", ns, stem);
                    let tex_ref = format!(
                        "{}:entity/equipment/{}/{}",
                        ns,
                        if is_wings {
                            "wings"
                        } else if is_legs {
                            "humanoid_leggings"
                        } else {
                            "humanoid"
                        },
                        stem
                    );
                    let entry = armor_layers.entry(key.clone()).or_insert_with(|| ArmorLayerInfo {
                        asset_id: key,
                        source: if ns == "nexo" {
                            ecosystems.insert("Nexo".into());
                            "nexo".into()
                        } else if ns == "oraxen" {
                            ecosystems.insert("Oraxen".into());
                            "oraxen".into()
                        } else {
                            "equipment_texture".into()
                        },
                        humanoid_texture: None,
                        leggings_texture: None,
                        wings_texture: None,
                        dyeable: false,
                    });
                    if is_wings {
                        entry.wings_texture.get_or_insert(tex_ref);
                    } else if is_legs {
                        entry.leggings_texture.get_or_insert(tex_ref);
                    } else {
                        entry.humanoid_texture.get_or_insert(tex_ref);
                    }
                }
            }
        }

        // B2. Armor-trim equipment textures (`textures/trims/models/armor/*.png` & `textures/trims/entity/humanoid/*.png`)
        if low.ends_with(".png") && low.contains("/textures/trims/") {
            for (kind_dir, force_legs) in [
                ("/textures/trims/entity/humanoid/", false),
                ("/textures/trims/entity/humanoid_leggings/", true),
                ("/textures/trims/models/armor/", false),
            ] {
                if let Some((ns, rel)) = extract_ns_and_subpath(path, kind_dir) {
                    let stem_raw = rel.strip_suffix(".png").unwrap_or(&rel);
                    let is_legs = force_legs || stem_raw.ends_with("_leggings");
                    let stem = stem_raw.strip_suffix("_leggings").unwrap_or(stem_raw);
                    let sub_dir = kind_dir
                        .strip_prefix("/textures/")
                        .unwrap_or("trims/models/armor/")
                        .trim_end_matches('/');
                    let tex_ref = format!("{}:{}/{}", ns, sub_dir, stem_raw);
                    let key = format!("{}:{}", ns, stem);
                    ecosystems.insert("Armor Trims".into());
                    let entry = armor_layers.entry(key.clone()).or_insert_with(|| ArmorLayerInfo {
                        asset_id: key,
                        source: "armor_trim".into(),
                        humanoid_texture: None,
                        leggings_texture: None,
                        wings_texture: None,
                        dyeable: false,
                    });
                    if is_legs {
                        entry.leggings_texture.get_or_insert(tex_ref);
                    } else {
                        entry.humanoid_texture.get_or_insert(tex_ref);
                    }
                }
            }
        }

        // C. ItemsAdder OptiFine CIT leather armor (`.properties`)
        if low.ends_with(".properties") && low.contains("/optifine/cit/") {
            if let Ok(raw) = std::str::from_utf8(bytes) {
                let mut l1 = None;
                let mut l2 = None;
                let mut dyeable = false;
                for line in raw.lines() {
                    let t = line.trim();
                    if t.starts_with('#') || t.is_empty() {
                        continue;
                    }
                    if let Some((k, v)) = t.split_once('=') {
                        let k = k.trim();
                        let v = v.trim();
                        if k == "texture.leather_layer_1" {
                            l1 = Some(resolve_cit_tex(path, v));
                        } else if k == "texture.leather_layer_2" {
                            l2 = Some(resolve_cit_tex(path, v));
                        } else if k.contains("overlay") {
                            dyeable = true;
                        }
                    }
                }
                if l1.is_some() || l2.is_some() {
                    ecosystems.insert("ItemsAdder".into());
                    let stem = path
                        .rsplit('/')
                        .next()
                        .unwrap_or("cit_armor")
                        .strip_suffix(".properties")
                        .unwrap_or("cit_armor");
                    let key = format!("cit:{}", stem);
                    armor_layers.insert(
                        key.clone(),
                        ArmorLayerInfo {
                            asset_id: key,
                            source: "itemsadder_cit".into(),
                            humanoid_texture: l1,
                            leggings_texture: l2,
                            wings_texture: None,
                            dyeable,
                        },
                    );
                }
            }
        }

        // D. Direct `*_layer_1.png` / `*_layer_2.png` armor sheets (`assets/<ns>/textures/.../*_layer_{1,2}.png`)
        if low.ends_with("_layer_1.png") || low.ends_with("_layer_2.png") {
            if let Some((ns, rel)) = extract_ns_and_subpath(path, "/textures/") {
                let rel_no_ext = rel.strip_suffix(".png").unwrap_or(&rel);
                let is_legs = rel_no_ext.to_ascii_lowercase().ends_with("_layer_2");
                let file_stem = rel_no_ext.rsplit('/').next().unwrap_or(rel_no_ext);
                let base_stem = file_stem
                    .strip_suffix("_layer_1")
                    .or_else(|| file_stem.strip_suffix("_layer_2"))
                    .unwrap_or(file_stem)
                    .to_ascii_lowercase();
                if !base_stem.is_empty() && !(ns == "minecraft" && base_stem == "leather") {
                    let key = format!("{}:{}", ns, base_stem);
                    let tex_ref = format!("{}:{}", ns, rel_no_ext);
                    let entry = armor_layers.entry(key.clone()).or_insert_with(|| ArmorLayerInfo {
                        asset_id: key,
                        source: "armor_layer_png".into(),
                        humanoid_texture: None,
                        leggings_texture: None,
                        wings_texture: None,
                        dyeable: false,
                    });
                    if is_legs {
                        entry.leggings_texture.get_or_insert(tex_ref);
                    } else {
                        entry.humanoid_texture.get_or_insert(tex_ref);
                    }
                }
            }
        }
    }
}

fn first_equipment_layer_tex(val: Option<&Value>, layer_folder: &str) -> Option<String> {
    let arr = val?.as_array()?;
    let first = arr.first()?;
    let raw = first.get("texture")?.as_str()?;
    let (ns, p) = split_ns(raw);
    if p.starts_with("entity/equipment/") {
        Some(format!("{}:{}", ns, p))
    } else {
        Some(format!("{}:entity/equipment/{}/{}", ns, layer_folder, p))
    }
}

fn resolve_cit_tex(prop_path: &str, raw_val: &str) -> String {
    let clean = raw_val.strip_suffix(".png").unwrap_or(raw_val).replace('\\', "/");
    if clean.contains(':') {
        return normalize_ref(&clean);
    }
    if let Some((dir, _)) = prop_path.rsplit_once('/') {
        let joined = format!("{}/{}", dir, clean);
        if let Some((_, rel)) = joined.split_once("assets/minecraft/textures/") {
            return format!("minecraft:{}", rel);
        }
        return format!("minecraft:{}", joined);
    }
    format!("minecraft:{}", clean)
}

// ───────────────────────── 3. Vanilla 1.21.4+ items/*.json ─────────────────────────

fn discover_modern_items(
    vfs: &PackVfs,
    known_base_by_model: &HashMap<String, String>,
    ce_default_material: Option<&str>,
    out: &mut Vec<DiscoveredItem>,
    ecosystems: &mut BTreeSet<String>,
    diagnostics: &mut Vec<ConversionDiagnostic>,
    synthesized_models: &mut Vec<(String, Vec<u8>)>,
) {
    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !low.ends_with(".json") || !low.contains("/items/") {
            continue;
        }
        let Some((ns, rel)) = extract_ns_and_subpath(path, "/items/") else {
            continue;
        };
        let item_id = rel.strip_suffix(".json").unwrap_or(&rel).to_string();
        // ItemsAdder internal player-skin emote / humanoid-equipment helper items are not real items.
        if ns == "_iainternal" {
            let low_id = item_id.to_ascii_lowercase();
            if low_id.starts_with("player_model") || low_id.starts_with("humanoid_equipment") {
                continue;
            }
        }
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        let Ok(val) = serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')) else {
            diagnostics.push(ConversionDiagnostic {
                level: "warn".into(),
                category: "parser".into(),
                subject: path.into(),
                message: "Invalid JSON in 1.21.4+ item definition".into(),
            });
            continue;
        };
        let Some(root_model) = val.get("model") else {
            continue;
        };

        ecosystems.insert("Vanilla 1.21.4+".into());
        if ns == "oraxen" {
            ecosystems.insert("Oraxen".into());
        } else if ns == "nexo" {
            ecosystems.insert("Nexo".into());
        } else if ns == "craftengine" {
            ecosystems.insert("CraftEngine".into());
        }

        let is_vanilla_ns = ns == "minecraft";
        let full_model_id = format!("{}:{}", ns, item_id);
        let base_item = if is_vanilla_ns {
            match normalize_vanilla_item_stem(&item_id) {
                Some(norm) => format!("minecraft:{}", norm),
                None => continue,
            }
        } else if ns == "modelengine" || ns == "bettermodel" {
            // ModelEngine 4 (1.21.4+) & BetterModel ALWAYS send `ITEM_DISPLAY` bones on `minecraft:bone`
            // with `minecraft:item_model = "modelengine:..."` (even when legacy `leather_horse_armor.json`
            // overrides also exist in the pack!).
            if ns == "modelengine" {
                ecosystems.insert("ModelEngine".into());
            } else {
                ecosystems.insert("BetterModel".into());
            }
            "minecraft:bone".to_string()
        } else {
            // Custom namespace item_model (e.g. `myns:ruby_sword`) attaches via `minecraft:item_model`.
            // Prefer exact plugin-configured material (e.g. CraftEngine/Nexo/IA/Oraxen YAML),
            // then CraftEngine `item.default-material` (e.g. `minecraft:nether_brick`), else `minecraft:paper`.
            known_base_by_model
                .get(&full_model_id.to_ascii_lowercase())
                .cloned()
                .or_else(|| ce_default_material.map(|s| s.to_string()))
                .unwrap_or_else(|| "minecraft:paper".to_string())
        };
        // Every 1.21.4+ `assets/<ns>/items/<id>.json` defines an item model ID `<ns>:<id>`
        // (both `minecraft:paper` and custom namespaces like `myns:ruby_sword`) for modern Geyser V2!
        let item_model_id = Some(full_model_id);

        let mut acc_preds = Vec::new();
        walk_item_model_tree(
            vfs,
            root_model,
            &base_item,
            item_model_id.as_deref(),
            &ns,
            &item_id,
            None,
            None,
            &mut acc_preds,
            out,
            diagnostics,
            synthesized_models,
        );
    }
}

#[allow(clippy::too_many_arguments)]
fn walk_item_model_tree(
    vfs: &PackVfs,
    node: &Value,
    base_item: &str,
    item_model: Option<&str>,
    ns: &str,
    item_id: &str,
    cmd_legacy: Option<i64>,
    state_tag: Option<&str>,
    preds: &mut Vec<ItemPredicate>,
    out: &mut Vec<DiscoveredItem>,
    diagnostics: &mut Vec<ConversionDiagnostic>,
    synthesized_models: &mut Vec<(String, Vec<u8>)>,
) {
    let raw_ty = node.get("type").and_then(|v| v.as_str()).unwrap_or("");
    let ty = raw_ty.strip_prefix("minecraft:").unwrap_or(raw_ty);

    match ty {
        "model" => {
            let Some(m_ref) = node.get("model").and_then(|v| v.as_str()) else {
                return;
            };
            let norm_model = normalize_ref(m_ref);
            // Skip vanilla `minecraft:*` fallbacks & CMD range-reset sentinels (e.g. `minecraft:item/bow`,
            // `minecraft:item/netherite_chestplate`), while KEEPING custom models shipped inside the pack's
            // `assets/minecraft/models/` (such as CraftEngine's `item/custom/*` & `block/custom/*`).
            if is_vanilla_fallback_model(vfs, base_item, &norm_model) {
                return;
            }
            let dyeable = node
                .get("tints")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter().any(|t| {
                        t.get("type")
                            .and_then(|s| s.as_str())
                            .map(|s| s.ends_with("dye"))
                            .unwrap_or(false)
                    })
                })
                .unwrap_or(false);
            let default_tint = parse_tints_default_rgb(node.get("tints"));

            let key_seed = format!(
                "modern|{}|{:?}|{:?}|{}|{:?}",
                base_item, item_model, cmd_legacy, norm_model, state_tag
            );
            let bedrock_id = stable_short_id(&format!("{}|{}", norm_model, state_tag.unwrap_or("")));
            let kind = infer_item_kind(base_item);
            let src = match ns {
                "oraxen" => "oraxen",
                "nexo" => "nexo",
                "craftengine" => "craftengine",
                _ => "vanilla_modern",
            };
            out.push(DiscoveredItem {
                key: key_seed,
                bedrock_id,
                source: src.into(),
                base_item: base_item.into(),
                item_model: item_model.map(|s| s.to_string()),
                custom_model_data: cmd_legacy,
                damage: None,
                unbreakable: false,
                model_ref: norm_model.clone(),
                predicates: preds.clone(),
                display_name: humanize_name(item_model.unwrap_or(&norm_model)),
                kind,
                state_tag: state_tag.map(|s| s.to_string()),
                equipment_asset: None,
                protection_value: None,
                dyeable,
                default_tint,
                handheld_hint: None,
                inline_textures: BTreeMap::new(),
                inline_parent: None,
                is_chest_glider: matches!(kind, ItemKind::Elytra),
                gui_model_ref: None,
            });
        }
        "range_dispatch" => {
            let prop_raw = node.get("property").and_then(|v| v.as_str()).unwrap_or("");
            let prop = prop_raw.strip_prefix("minecraft:").unwrap_or(prop_raw);
            let index = node.get("index").and_then(|v| v.as_i64()).map(|n| n as i32);
            let scale = node.get("scale").and_then(|v| v.as_f64()).unwrap_or(1.0);
            let normalize = node.get("normalize").and_then(|v| v.as_bool()).unwrap_or(true);
            let geyser_prop = match prop {
                "bundle/fullness" => "bundle_fullness",
                other => other,
            };

            if let Some(entries) = node.get("entries").and_then(|v| v.as_array()) {
                let mut sorted: Vec<(f64, &Value)> = entries
                    .iter()
                    .filter_map(|e| Some((e.get("threshold")?.as_f64()?, e.get("model")?)))
                    .collect();
                sorted.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap_or(std::cmp::Ordering::Equal));

                for (idx_i, (threshold, child)) in sorted.into_iter().enumerate() {
                    if matches!(prop, "use_duration" | "crossbow/pull") {
                        let tag = match idx_i {
                            0 => "pulling_0",
                            1 => "pulling_1",
                            _ => "pulling_2",
                        };
                        walk_item_model_tree(
                            vfs,
                            child,
                            base_item,
                            item_model,
                            ns,
                            item_id,
                            cmd_legacy,
                            Some(tag),
                            preds,
                            out,
                            diagnostics,
                            synthesized_models,
                        );
                    } else if matches!(
                        prop,
                        "custom_model_data" | "damage" | "bundle/fullness" | "count"
                    ) {
                        // Keep `cmd_legacy` only as metadata for V1 legacy export; V2 uses modern `range_dispatch` predicate!
                        let next_cmd = if prop == "custom_model_data" && index.unwrap_or(0) == 0 && cmd_legacy.is_none() {
                            Some(threshold.round() as i64)
                        } else {
                            cmd_legacy
                        };
                        preds.push(ItemPredicate::RangeDispatch {
                            property: geyser_prop.to_string(),
                            threshold,
                            scale,
                            normalize,
                            index,
                        });
                        walk_item_model_tree(
                            vfs,
                            child,
                            base_item,
                            item_model,
                            ns,
                            item_id,
                            next_cmd,
                            state_tag,
                            preds,
                            out,
                            diagnostics,
                            synthesized_models,
                        );
                        preds.pop();
                    }
                }
            }
            if let Some(fb) = node.get("fallback") {
                walk_item_model_tree(
                    vfs,
                    fb,
                    base_item,
                    item_model,
                    ns,
                    item_id,
                    cmd_legacy,
                    state_tag,
                    preds,
                    out,
                    diagnostics,
                    synthesized_models,
                );
            }
        }
        "select" => {
            let prop_raw = node.get("property").and_then(|v| v.as_str()).unwrap_or("");
            let prop = prop_raw.strip_prefix("minecraft:").unwrap_or(prop_raw);
            let index = node.get("index").and_then(|v| v.as_i64()).map(|n| n as i32);

            if prop == "display_context" {
                // Prefer the 3D in-hand model over the 2D "gui" inventory icon!
                // Modern 1.21.4+ / 26.x spears, tridents, and 3D-in-hand weapons put 2D icons under
                // `when: ["gui", "ground", "fixed", "on_shelf"]` and the 3D held model in `fallback`
                // (or in an explicit `firstperson_righthand` / `thirdperson_righthand` case).
                let is_empty_node = |m: &Value| {
                    m.get("type")
                        .and_then(|v| v.as_str())
                        .map(|t| t == "empty" || t == "minecraft:empty")
                        .unwrap_or(false)
                };
                let mut picked_hand: Option<&Value> = None;
                let mut picked_gui: Option<&Value> = None;
                let mut first_case: Option<&Value> = None;
                if let Some(cases) = node.get("cases").and_then(|v| v.as_array()) {
                    for c in cases {
                        let Some(cm) = c.get("model") else { continue };
                        if is_empty_node(cm) {
                            continue;
                        }
                        if first_case.is_none() {
                            first_case = Some(cm);
                        }
                        let when = c.get("when");
                        let matches_any = |targets: &[&str]| match when {
                            Some(Value::String(s)) => targets.contains(&s.as_str()),
                            Some(Value::Array(a)) => a
                                .iter()
                                .any(|v| v.as_str().map(|s| targets.contains(&s)).unwrap_or(false)),
                            _ => false,
                        };
                        if picked_hand.is_none()
                            && matches_any(&["thirdperson_righthand", "firstperson_righthand"])
                        {
                            picked_hand = Some(cm);
                        }
                        if picked_gui.is_none() && matches_any(&["gui"]) {
                            picked_gui = Some(cm);
                        }
                    }
                }
                let fallback_non_empty = node.get("fallback").filter(|m| !is_empty_node(m));
                // Dedicated 2D inventory icon (`when: "gui"`) used when it differs from the in-hand model.
                let gui_ref = picked_gui
                    .and_then(primary_model_ref)
                    .filter(|r| !is_vanilla_fallback_model(vfs, base_item, r));
                let start_len = out.len();
                if let Some(child) = picked_hand
                    .or(fallback_non_empty)
                    .or(picked_gui)
                    .or(first_case)
                {
                    walk_item_model_tree(
                        vfs,
                        child,
                        base_item,
                        item_model,
                        ns,
                        item_id,
                        cmd_legacy,
                        state_tag,
                        preds,
                        out,
                        diagnostics,
                        synthesized_models,
                    );
                }
                if let Some(g) = gui_ref {
                    for it in out[start_len..].iter_mut() {
                        if it.gui_model_ref.is_none() && it.model_ref != g {
                            it.gui_model_ref = Some(g.clone());
                        }
                    }
                }
                return;
            }

            if let Some(cases) = node.get("cases").and_then(|v| v.as_array()) {
                for c in cases {
                    let Some(child) = c.get("model") else {
                        continue;
                    };
                    let when_vals: Vec<String> = match c.get("when") {
                        Some(Value::String(s)) => vec![s.clone()],
                        Some(Value::Array(arr)) => arr
                            .iter()
                            .filter_map(|v| v.as_str().map(|s| s.to_string()))
                            .collect(),
                        _ => Vec::new(),
                    };
                    for w in when_vals {
                        let next_tag = if prop == "charge_type" && (w == "arrow" || w == "rocket") {
                            Some(if w == "rocket" { "firework" } else { "arrow" })
                        } else {
                            state_tag
                        };
                        if matches!(
                            prop,
                            "charge_type" | "trim_material" | "context_dimension" | "custom_model_data"
                        ) {
                            preds.push(ItemPredicate::Match {
                                property: prop.to_string(),
                                value: w,
                                index,
                            });
                            walk_item_model_tree(
                                vfs,
                                child,
                                base_item,
                                item_model,
                                ns,
                                item_id,
                                cmd_legacy,
                                next_tag,
                                preds,
                                out,
                                diagnostics,
                                synthesized_models,
                            );
                            preds.pop();
                        }
                    }
                }
            }
            if let Some(fb) = node.get("fallback") {
                walk_item_model_tree(
                    vfs,
                    fb,
                    base_item,
                    item_model,
                    ns,
                    item_id,
                    cmd_legacy,
                    state_tag,
                    preds,
                    out,
                    diagnostics,
                    synthesized_models,
                );
            }
        }
        "condition" => {
            let prop_raw = node.get("property").and_then(|v| v.as_str()).unwrap_or("");
            let prop = prop_raw.strip_prefix("minecraft:").unwrap_or(prop_raw);
            let index = node.get("index").and_then(|v| v.as_i64()).map(|n| n as i32);
            let component = node
                .get("predicate")
                .or_else(|| node.get("component"))
                .and_then(|v| v.as_str())
                .map(|s| s.to_string());

            let item_id_low = item_id.to_ascii_lowercase();
            let on_true_is_pull_range = node
                .get("on_true")
                .and_then(|n| n.get("type").and_then(|v| v.as_str()))
                .map(|t| t.strip_prefix("minecraft:").unwrap_or(t) == "range_dispatch")
                .unwrap_or(false)
                && node
                    .get("on_true")
                    .and_then(|n| n.get("property").and_then(|v| v.as_str()))
                    .map(|p| {
                        matches!(
                            p.strip_prefix("minecraft:").unwrap_or(p),
                            "use_duration" | "crossbow/pull"
                        )
                    })
                    .unwrap_or(false);

            let mapped_state = match prop {
                "using_item" if base_item.ends_with("shield") || item_id_low.contains("shield") => {
                    Some("blocking")
                }
                "using_item"
                    if base_item.ends_with("bow")
                        || item_id_low.contains("bow")
                        || on_true_is_pull_range =>
                {
                    Some("pulling_0")
                }
                "using_item"
                    if base_item.ends_with("trident") || item_id_low.contains("trident") =>
                {
                    Some("throwing")
                }
                "fishing_rod/cast" => Some("cast"),
                _ => state_tag,
            };

            let geyser_prop = match prop {
                "fishing_rod/cast" => "fishing_rod_cast",
                other => other,
            };
            let supported_geyser_cond = matches!(
                prop,
                "broken" | "damaged" | "custom_model_data" | "has_component" | "fishing_rod/cast"
            );

            if let Some(on_true) = node.get("on_true") {
                if supported_geyser_cond {
                    preds.push(ItemPredicate::Condition {
                        property: geyser_prop.to_string(),
                        negated: false,
                        index,
                        component: component.clone(),
                    });
                    walk_item_model_tree(
                        vfs,
                        on_true,
                        base_item,
                        item_model,
                        ns,
                        item_id,
                        cmd_legacy,
                        mapped_state,
                        preds,
                        out,
                        diagnostics,
                        synthesized_models,
                    );
                    preds.pop();
                } else if mapped_state.is_some() {
                    walk_item_model_tree(
                        vfs,
                        on_true,
                        base_item,
                        item_model,
                        ns,
                        item_id,
                        cmd_legacy,
                        mapped_state,
                        preds,
                        out,
                        diagnostics,
                        synthesized_models,
                    );
                }
            }
            if let Some(on_false) = node.get("on_false") {
                if supported_geyser_cond {
                    preds.push(ItemPredicate::Condition {
                        property: geyser_prop.to_string(),
                        negated: true,
                        index,
                        component,
                    });
                }
                walk_item_model_tree(
                    vfs,
                    on_false,
                    base_item,
                    item_model,
                    ns,
                    item_id,
                    cmd_legacy,
                    state_tag,
                    preds,
                    out,
                    diagnostics,
                    synthesized_models,
                );
                if supported_geyser_cond {
                    preds.pop();
                }
            }
        }
        "composite" => {
            if let Some(models) = node.get("models").and_then(|v| v.as_array()) {
                if models.len() >= 2 {
                    if let Some((synth_ref, synth_path, synth_bytes)) = synthesize_composite_model(
                        vfs,
                        ns,
                        item_id,
                        state_tag,
                        models,
                        node.get("transformation"),
                    ) {
                        synthesized_models.push((synth_path, synth_bytes));
                        let synthetic = serde_json::json!({
                            "type": "minecraft:model",
                            "model": synth_ref
                        });
                        walk_item_model_tree(
                            vfs,
                            &synthetic,
                            base_item,
                            item_model,
                            ns,
                            item_id,
                            cmd_legacy,
                            state_tag,
                            preds,
                            out,
                            diagnostics,
                            synthesized_models,
                        );
                        return;
                    }
                }
                if let Some(first) = models.first() {
                    walk_item_model_tree(
                        vfs,
                        first,
                        base_item,
                        item_model,
                        ns,
                        item_id,
                        cmd_legacy,
                        state_tag,
                        preds,
                        out,
                        diagnostics,
                        synthesized_models,
                    );
                }
            }
        }
        "special" => {
            if let Some(base) = node.get("base").and_then(|v| v.as_str()) {
                let synthetic = serde_json::json!({ "type": "minecraft:model", "model": base });
                walk_item_model_tree(
                    vfs,
                    &synthetic,
                    base_item,
                    item_model,
                    ns,
                    item_id,
                    cmd_legacy,
                    state_tag,
                    preds,
                    out,
                    diagnostics,
                    synthesized_models,
                );
            }
        }
        "empty" => {}
        other => {
            diagnostics.push(ConversionDiagnostic {
                level: "info".into(),
                category: "parser".into(),
                subject: format!("{}:{}", ns, item_id),
                message: format!("Skipped unsupported 1.21.4+ item model node type `{}`", other),
            });
        }
    }
}

/// First concrete model reference of a 1.21.4+ item model node (`model`, `special.base`, then the
/// first branch of `condition` / `select` / `range_dispatch` / `composite`), normalized to `ns:path`.
fn primary_model_ref(node: &Value) -> Option<String> {
    let raw_ty = node.get("type").and_then(|v| v.as_str()).unwrap_or("");
    let ty = raw_ty.strip_prefix("minecraft:").unwrap_or(raw_ty);
    match ty {
        "model" => node.get("model").and_then(|v| v.as_str()).map(normalize_ref),
        "special" => node.get("base").and_then(|v| v.as_str()).map(normalize_ref),
        "condition" => node
            .get("on_false")
            .and_then(primary_model_ref)
            .or_else(|| node.get("on_true").and_then(primary_model_ref)),
        "select" => node
            .get("cases")
            .and_then(|v| v.as_array())
            .and_then(|a| a.first())
            .and_then(|c| c.get("model"))
            .and_then(primary_model_ref)
            .or_else(|| node.get("fallback").and_then(primary_model_ref)),
        "range_dispatch" => node
            .get("entries")
            .and_then(|v| v.as_array())
            .and_then(|a| a.first())
            .and_then(|e| e.get("model"))
            .and_then(primary_model_ref)
            .or_else(|| node.get("fallback").and_then(primary_model_ref)),
        "composite" => node
            .get("models")
            .and_then(|v| v.as_array())
            .and_then(|a| a.first())
            .and_then(primary_model_ref),
        _ => None,
    }
}

/// Merge a Java 1.21.4+ `composite` item model (`{"type":"composite","models":[...]}`)
/// plus optional `transformation` (`translation` / `scale`) into a single virtual Java model JSON.
/// Supports both 3D multi-part models (merging `elements` & prefixed `textures`) and 2D layered
/// models (e.g. armor icon + trim overlay -> `layer0`, `layer1`, `layer2`, ...).
fn synthesize_composite_model(
    vfs: &PackVfs,
    ns: &str,
    item_id: &str,
    state_tag: Option<&str>,
    children: &[Value],
    parent_transform: Option<&Value>,
) -> Option<(String, String, Vec<u8>)> {
    fn extract_model_and_tf<'a>(node: &'a Value) -> Option<(String, Option<&'a Value>)> {
        let ty = node
            .get("type")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .strip_prefix("minecraft:")
            .unwrap_or(node.get("type").and_then(|v| v.as_str()).unwrap_or(""));
        if ty == "model" {
            let m = node.get("model").and_then(|v| v.as_str())?;
            return Some((normalize_ref(m), node.get("transformation")));
        }
        if ty == "special" {
            let m = node.get("base").and_then(|v| v.as_str())?;
            return Some((normalize_ref(m), node.get("transformation")));
        }
        None
    }

    fn parse_vec3(v: Option<&Value>, default: [f64; 3]) -> [f64; 3] {
        let Some(arr) = v.and_then(|x| x.as_array()) else {
            return default;
        };
        if arr.len() < 3 {
            return default;
        }
        [
            arr[0].as_f64().unwrap_or(default[0]),
            arr[1].as_f64().unwrap_or(default[1]),
            arr[2].as_f64().unwrap_or(default[2]),
        ]
    }

    fn parse_display_slot(slot: &Value) -> Option<([f64; 3], [f64; 3], [f64; 3])> {
        let obj = slot.as_object()?;
        Some((
            parse_vec3(obj.get("rotation"), [0.0, 0.0, 0.0]),
            parse_vec3(obj.get("translation"), [0.0, 0.0, 0.0]),
            parse_vec3(obj.get("scale"), [1.0, 1.0, 1.0]),
        ))
    }

    fn is_identity_disp(d: &([f64; 3], [f64; 3], [f64; 3])) -> bool {
        d.0.iter().all(|v| v.abs() < 1e-4)
            && d.1.iter().all(|v| v.abs() < 1e-4)
            && d.2.iter().all(|v| (v - 1.0).abs() < 1e-4)
    }

    fn disp_approx_eq(a: &([f64; 3], [f64; 3], [f64; 3]), b: &([f64; 3], [f64; 3], [f64; 3])) -> bool {
        (0..3).all(|i| {
            (a.0[i] - b.0[i]).abs() < 1e-4
                && (a.1[i] - b.1[i]).abs() < 1e-4
                && (a.2[i] - b.2[i]).abs() < 1e-4
        })
    }

    /// Resolve a sub-model's own `display.head` (or fallback `display.thirdperson_righthand`),
    /// walking `parent` up to depth 8 if inherited.
    fn extract_part_display(vfs: &PackVfs, m_json: &Value) -> ([f64; 3], [f64; 3], [f64; 3]) {
        let mut cur = Some(m_json.clone());
        for _ in 0..8 {
            let Some(val) = cur else { break };
            if let Some(disp) = val.get("display").and_then(|v| v.as_object()) {
                if let Some(slot) = disp.get("head").or_else(|| disp.get("thirdperson_righthand")) {
                    if let Some(parsed) = parse_display_slot(slot) {
                        return parsed;
                    }
                }
            }
            cur = val
                .get("parent")
                .and_then(|v| v.as_str())
                .and_then(|p| vfs.get_model_json(&normalize_ref(p)));
        }
        ([0.0, 0.0, 0.0], [0.0, 0.0, 0.0], [1.0, 1.0, 1.0])
    }

    let mut parts: Vec<(Value, [f64; 3], [f64; 3], ([f64; 3], [f64; 3], [f64; 3]))> = Vec::new();
    let p_trans = parent_transform
        .map(|t| parse_vec3(t.get("translation"), [0.0, 0.0, 0.0]))
        .unwrap_or([0.0, 0.0, 0.0]);
    let p_scale = parent_transform
        .map(|t| parse_vec3(t.get("scale"), [1.0, 1.0, 1.0]))
        .unwrap_or([1.0, 1.0, 1.0]);

    for child in children {
        let Some((m_ref, tf)) = extract_model_and_tf(child) else {
            continue;
        };
        let Some(m_json) = vfs.get_model_json(&m_ref) else {
            continue;
        };
        let c_trans = tf
            .map(|t| parse_vec3(t.get("translation"), [0.0, 0.0, 0.0]))
            .unwrap_or([0.0, 0.0, 0.0]);
        let c_scale = tf
            .map(|t| parse_vec3(t.get("scale"), [1.0, 1.0, 1.0]))
            .unwrap_or([1.0, 1.0, 1.0]);
        let part_disp = extract_part_display(vfs, &m_json);
        parts.push((
            m_json,
            [
                (c_trans[0] + p_trans[0]) * 16.0,
                (c_trans[1] + p_trans[1]) * 16.0,
                (c_trans[2] + p_trans[2]) * 16.0,
            ],
            [
                c_scale[0] * p_scale[0],
                c_scale[1] * p_scale[1],
                c_scale[2] * p_scale[2],
            ],
            part_disp,
        ));
    }
    if parts.len() < 2 {
        return None;
    }

    let has_any_elements = parts
        .iter()
        .any(|(m, _, _, _)| m.get("elements").and_then(|v| v.as_array()).map(|a| !a.is_empty()).unwrap_or(false));

    let mut merged = serde_json::Map::new();
    if has_any_elements {
        let mut merged_textures = serde_json::Map::new();
        let mut merged_elements: Vec<Value> = Vec::new();
        let mut first_display: Option<Value> = None;

        // If composite sub-models declare differing `display.head` / `thirdperson_righthand`
        // transforms (e.g. ModelEngine 4 tilted horns/spikes in `head/1.json`, `head/2.json`),
        // bake each part's own transform into `_kaizer_sub_transform` on its elements and strip
        // conflicting top-level display slots so `kz_x -> kz_y -> kz_z` never double-applies them.
        let has_divergent_sub_displays = parts
            .iter()
            .skip(1)
            .any(|(_, _, _, d)| !disp_approx_eq(d, &parts[0].3));

        for (pidx, (m, trans_px, scale, part_disp)) in parts.iter().enumerate() {
            if first_display.is_none() {
                if let Some(disp) = m.get("display") {
                    first_display = Some(disp.clone());
                }
            }
            let pref = format!("c{}_", pidx);
            if let Some(texs) = m.get("textures").and_then(|v| v.as_object()) {
                for (k, v) in texs {
                    let Some(vs) = v.as_str() else { continue };
                    let mapped_val = if let Some(var) = vs.strip_prefix('#') {
                        format!("#{}{}", pref, var)
                    } else {
                        vs.to_string()
                    };
                    merged_textures.insert(format!("{}{}", pref, k), Value::String(mapped_val));
                }
            }
            if let Some(elems) = m.get("elements").and_then(|v| v.as_array()) {
                let attach_sub_tf = has_divergent_sub_displays && !is_identity_disp(part_disp);
                for el in elems {
                    let mut el_c = el.clone();
                    let transform_pt = |pt: &mut Vec<Value>| {
                        if pt.len() >= 3 {
                            for i in 0..3 {
                                let v = pt[i].as_f64().unwrap_or(8.0);
                                let nv = (v - 8.0) * scale[i] + 8.0 + trans_px[i];
                                pt[i] = serde_json::json!(nv);
                            }
                        }
                    };
                    if let Some(arr) = el_c.get_mut("from").and_then(|v| v.as_array_mut()) {
                        transform_pt(arr);
                    }
                    if let Some(arr) = el_c.get_mut("to").and_then(|v| v.as_array_mut()) {
                        transform_pt(arr);
                    }
                    if let Some(orig) = el_c
                        .get_mut("rotation")
                        .and_then(|r| r.get_mut("origin"))
                        .and_then(|v| v.as_array_mut())
                    {
                        transform_pt(orig);
                    }
                    if let Some(faces) = el_c.get_mut("faces").and_then(|v| v.as_object_mut()) {
                        for (_, face) in faces.iter_mut() {
                            if let Some(t) = face.get("texture").and_then(|v| v.as_str()) {
                                if let Some(var) = t.strip_prefix('#') {
                                    face["texture"] = Value::String(format!("#{}{}", pref, var));
                                }
                            }
                        }
                    }
                    if attach_sub_tf {
                        if let Some(obj) = el_c.as_object_mut() {
                            obj.insert(
                                "_kaizer_sub_transform".into(),
                                serde_json::json!({
                                    "rotation": part_disp.0,
                                    "translation": part_disp.1,
                                    "scale": part_disp.2,
                                }),
                            );
                        }
                    }
                    merged_elements.push(el_c);
                }
            }
        }

        if merged_elements.is_empty() {
            return None;
        }
        merged.insert("textures".into(), Value::Object(merged_textures));
        merged.insert("elements".into(), Value::Array(merged_elements));
        if let Some(mut disp) = first_display {
            if has_divergent_sub_displays {
                if let Some(dobj) = disp.as_object_mut() {
                    for slot in [
                        "head",
                        "thirdperson_righthand",
                        "thirdperson_lefthand",
                        "firstperson_righthand",
                        "firstperson_lefthand",
                    ] {
                        dobj.remove(slot);
                    }
                }
            }
            if disp.as_object().map(|o| !o.is_empty()).unwrap_or(false) {
                merged.insert("display".into(), disp);
            }
        }
    } else {
        // 2D layered composite (e.g. item + trim overlay)
        let mut merged_textures = serde_json::Map::new();
        let mut layer_idx = 0usize;
        for (m, _, _, _) in &parts {
            if let Some(texs) = m.get("textures").and_then(|v| v.as_object()) {
                for l in 0..8 {
                    let lk = format!("layer{}", l);
                    if let Some(tv) = texs.get(&lk).and_then(|v| v.as_str()) {
                        merged_textures.insert(format!("layer{}", layer_idx), Value::String(tv.to_string()));
                        layer_idx += 1;
                    }
                }
            }
        }
        if merged_textures.is_empty() {
            return None;
        }
        merged.insert("parent".into(), Value::String("minecraft:item/generated".into()));
        merged.insert("textures".into(), Value::Object(merged_textures));
    }

    let seed = format!(
        "{}:{}:{}",
        ns,
        item_id,
        state_tag.unwrap_or("base")
    );
    let synth_name = format!("item/kz_comp_{}", stable_short_id(&seed));
    let synth_ref = format!("{}:{}", ns, synth_name);
    let synth_path = format!("assets/{}/models/{}.json", ns, synth_name);
    let bytes = serde_json::to_vec(&Value::Object(merged)).ok()?;
    Some((synth_ref, synth_path, bytes))
}

// ───────────────────────── 4. Legacy models/item/*.json Overrides ─────────────────────────

fn discover_legacy_overrides(
    vfs: &PackVfs,
    out: &mut Vec<DiscoveredItem>,
    ecosystems: &mut BTreeSet<String>,
    _diagnostics: &mut Vec<ConversionDiagnostic>,
) {
    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !low.ends_with(".json") || !low.contains("/models/item/") {
            continue;
        }
        let Some((ns, rel)) = extract_ns_and_subpath(path, "/models/item/") else {
            continue;
        };
        let item_stem = rel.strip_suffix(".json").unwrap_or(&rel);
        // Only direct item model files (not nested helper folders)
        if item_stem.contains('/') {
            continue;
        }
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        let Ok(val) = serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')) else {
            continue;
        };
        let Some(overrides) = val.get("overrides").and_then(|v| v.as_array()) else {
            continue;
        };
        if overrides.is_empty() {
            continue;
        }

        let norm_stem = if ns == "minecraft" {
            match normalize_vanilla_item_stem(item_stem) {
                Some(s) => s,
                None => continue,
            }
        } else {
            item_stem.to_string()
        };

        ecosystems.insert("Vanilla Legacy CMD".into());
        let base_item = format!("{}:{}", ns, norm_stem);
        let max_dmg = vanilla_max_damage(&base_item);
        let kind = infer_item_kind(&base_item);

        for ov in overrides {
            let Some(model_str) = ov.get("model").and_then(|v| v.as_str()) else {
                continue;
            };
            let Some(pred) = ov.get("predicate").and_then(|v| v.as_object()) else {
                continue;
            };
            // Skip vanilla `minecraft:item/*_trim` overrides, but keep custom-namespace trim models
            if pred.contains_key("trim_type") && is_vanilla_fallback_model(vfs, &base_item, &normalize_ref(model_str)) {
                continue;
            }

            let cmd = pred.get("custom_model_data").and_then(|v| v.as_i64());
            let damage = pred.get("damage").and_then(|v| v.as_f64()).map(|frac| {
                if let Some(md) = max_dmg {
                    (frac * (md as f64)).ceil() as i64
                } else {
                    frac.round() as i64
                }
            });
            let unbreakable = pred.get("damaged").and_then(|v| v.as_i64()) == Some(0);

            // Detect bow/crossbow/shield/fishing_rod state tags
            let state_tag = if pred.get("firework").and_then(|v| v.as_i64()) == Some(1) {
                Some("firework".to_string())
            } else if pred.get("charged").and_then(|v| v.as_i64()) == Some(1) {
                Some("arrow".to_string())
            } else if pred.get("blocking").and_then(|v| v.as_i64()) == Some(1) {
                Some("blocking".to_string())
            } else if pred.get("throwing").and_then(|v| v.as_i64()) == Some(1) {
                Some("throwing".to_string())
            } else if pred.get("cast").and_then(|v| v.as_i64()) == Some(1) {
                Some("cast".to_string())
            } else if pred.get("pulling").and_then(|v| v.as_i64()) == Some(1) {
                let pull = pred.get("pull").and_then(|v| v.as_f64()).unwrap_or(0.0);
                let tag = if pull >= 0.9 {
                    "pulling_2"
                } else if pull >= 0.65 {
                    "pulling_1"
                } else {
                    "pulling_0"
                };
                Some(tag.to_string())
            } else {
                None
            };

            if cmd.is_none() && damage.is_none() && !unbreakable && state_tag.is_none() {
                continue;
            }

            let norm_model = normalize_ref(model_str);
            // Skip vanilla `minecraft:*` fallbacks & CMD range-reset sentinels, while keeping custom models in pack VFS
            if is_vanilla_fallback_model(vfs, &base_item, &norm_model) {
                continue;
            }
            let key_seed = format!(
                "legacy|{}|{:?}|{:?}|{}|{:?}|{}",
                base_item, cmd, damage, unbreakable, state_tag, norm_model
            );
            let bedrock_id = stable_short_id(&format!("{}|{}", norm_model, state_tag.as_deref().unwrap_or("")));

            out.push(DiscoveredItem {
                key: key_seed,
                bedrock_id,
                source: "vanilla_legacy".into(),
                base_item: base_item.clone(),
                item_model: None,
                custom_model_data: cmd,
                damage,
                unbreakable,
                model_ref: norm_model.clone(),
                predicates: Vec::new(),
                display_name: humanize_name(&norm_model),
                kind,
                state_tag,
                equipment_asset: None,
                protection_value: None,
                dyeable: base_item.contains("leather_"),
                default_tint: None,
                handheld_hint: None,
                inline_textures: BTreeMap::new(),
                inline_parent: None,
                is_chest_glider: matches!(kind, ItemKind::Elytra),
                gui_model_ref: None,
            });
        }
    }
}

/* ───────────────────────── 5. Plugin YAMLs (Nexo / IA / Oraxen / CraftEngine) ───────────────────────── */

fn discover_plugin_yamls(
    vfs: &PackVfs,
    out: &mut Vec<DiscoveredItem>,
    armor_layers: &mut BTreeMap<String, ArmorLayerInfo>,
    ecosystems: &mut BTreeSet<String>,
    _diagnostics: &mut Vec<ConversionDiagnostic>,
) -> Option<String> {
    // Pre-pass 1: collect CraftEngine `cache/custom_model_data/` mappings (`item_id -> (material_opt, cmd)`)
    let ce_cmd_cache = collect_craftengine_cmd_cache(vfs, ecosystems);
    // Pre-pass 2: read CraftEngine `config.yml` `item.default-material` (e.g. `nether_brick`)
    let ce_default_material = collect_craftengine_default_material(vfs, ecosystems);
    // Pre-pass 3: collect CraftEngine `templates:` definitions across all CraftEngine YAMLs
    let ce_templates = collect_craftengine_templates(vfs);
    let ce_fallback_mat = ce_default_material.as_deref().unwrap_or("minecraft:paper");

    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !(low.ends_with(".yml") || low.ends_with(".yaml")) {
            continue;
        }
        if low.contains("cache/custom_model_data") {
            continue;
        }
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        let Ok(doc) = serde_yaml::from_str::<serde_yaml::Value>(raw.trim_start_matches('\u{feff}')) else {
            continue;
        };
        let Some(root_map) = doc.as_mapping() else {
            continue;
        };

        // A0. ItemsAdder `armors_rendering:` section (registers explicit layer_1 / layer_2 textures!)
        if let Some(ia_armors) = root_map
            .get(serde_yaml::Value::String("armors_rendering".into()))
            .and_then(|v| v.as_mapping())
        {
            let ia_ns = root_map
                .get(serde_yaml::Value::String("info".into()))
                .and_then(|v| v.as_mapping())
                .and_then(|m| yaml_str(m, "namespace"))
                .map(|s| s.to_ascii_lowercase())
                .unwrap_or_else(|| "itemsadder".into());
            ecosystems.insert("ItemsAdder".into());
            parse_itemsadder_armors_rendering(&ia_ns, ia_armors, armor_layers);
        }

        // A1. CraftEngine `equipments:` section (registers 1.21.2+ equipment armor layers!)
        if let Some(ce_equips) = root_map
            .get(serde_yaml::Value::String("equipments".into()))
            .and_then(|v| v.as_mapping())
        {
            ecosystems.insert("CraftEngine".into());
            parse_craftengine_equipments(ce_equips, armor_layers);
        }

        // A2. CraftEngine `config_factory` / `config_factory#*` dynamic blueprint expansion
        for (rk, rv) in root_map {
            let Some(rks) = rk.as_str() else { continue };
            if rks == "config_factory" || rks.starts_with("config_factory#") {
                if let Some(factory_map) = rv.as_mapping() {
                    ecosystems.insert("CraftEngine".into());
                    for expanded in expand_craftengine_config_factory(factory_map) {
                        if let Some(eq) = expanded
                            .get(serde_yaml::Value::String("equipments".into()))
                            .and_then(|v| v.as_mapping())
                        {
                            parse_craftengine_equipments(eq, armor_layers);
                        }
                        if let Some(it) = expanded
                            .get(serde_yaml::Value::String("items".into()))
                            .and_then(|v| v.as_mapping())
                        {
                            parse_craftengine_map(it, &ce_cmd_cache, &ce_templates, ce_fallback_mat, out);
                        }
                    }
                }
            }
        }

        // A. ItemsAdder (`info.namespace` + `items:` section)
        if let Some(ia_items) = root_map
            .get(serde_yaml::Value::String("items".into()))
            .and_then(|v| v.as_mapping())
        {
            let ia_ns = root_map
                .get(serde_yaml::Value::String("info".into()))
                .and_then(|v| v.as_mapping())
                .and_then(|m| m.get(serde_yaml::Value::String("namespace".into())))
                .and_then(|v| v.as_str())
                .map(|s| s.to_ascii_lowercase());

            if let Some(ns) = ia_ns {
                ecosystems.insert("ItemsAdder".into());
                parse_itemsadder_map(&ns, ia_items, out);
                continue;
            }

            // B. CraftEngine (`items:` map where keys are `ns:id` or `$$version:` blocks)
            let looks_ce = low.contains("craftengine")
                || low.contains("/configuration/")
                || low.contains("/resources/")
                || ia_items.keys().any(|k| {
                    k.as_str()
                        .map(|s| s.contains(':') || s.starts_with("$$"))
                        .unwrap_or(false)
                });
            if looks_ce {
                ecosystems.insert("CraftEngine".into());
                parse_craftengine_map(ia_items, &ce_cmd_cache, &ce_templates, ce_fallback_mat, out);
                continue;
            }
        }

        // C. Nexo / Oraxen (`<item_id>:` top-level entries containing `material` + `Pack:`)
        let is_nexo_path = low.contains("nexo/");
        let is_oraxen_path = low.contains("oraxen/");
        let mut found_nexo_or_oraxen = false;
        for (k, v) in root_map {
            let Some(item_id) = k.as_str() else { continue };
            let Some(obj) = v.as_mapping() else { continue };
            let Some(pack_obj) = obj
                .get(serde_yaml::Value::String("Pack".into()))
                .and_then(|p| p.as_mapping())
            else {
                continue;
            };
            found_nexo_or_oraxen = true;
            let src = if is_oraxen_path {
                ecosystems.insert("Oraxen".into());
                "oraxen"
            } else {
                ecosystems.insert("Nexo".into());
                "nexo"
            };
            let mat = yaml_str(obj, "material").unwrap_or_else(|| "PAPER".into());
            let base_item = format!("minecraft:{}", mat.to_ascii_lowercase());
            let cmd = yaml_i64(pack_obj, "custom_model_data");
            let model_str = yaml_str(pack_obj, "model");
            let parent_model = yaml_str(pack_obj, "parent_model");
            let mut inline_textures = BTreeMap::new();
            if let Some(tex_val) = pack_obj.get(serde_yaml::Value::String("textures".into())) {
                match tex_val {
                    serde_yaml::Value::String(s) => {
                        inline_textures.insert("layer0".into(), normalize_ref(s));
                    }
                    serde_yaml::Value::Sequence(seq) => {
                        for (idx, item) in seq.iter().enumerate() {
                            if let Some(s) = item.as_str() {
                                inline_textures.insert(format!("layer{}", idx), normalize_ref(s));
                            }
                        }
                    }
                    serde_yaml::Value::Mapping(m) => {
                        for (tk, tv) in m {
                            if let (Some(ks), Some(vs)) = (tk.as_str(), tv.as_str()) {
                                inline_textures.insert(ks.to_string(), normalize_ref(vs));
                            }
                        }
                    }
                    _ => {}
                }
            } else if let Some(t) = yaml_str(pack_obj, "texture") {
                inline_textures.insert("layer0".into(), normalize_ref(&t));
            }

            let comps = obj
                .get(serde_yaml::Value::String("Components".into()))
                .and_then(|c| c.as_mapping());
            let item_model = comps
                .and_then(|c| yaml_str(c, "item_model"))
                .or_else(|| if is_nexo_path || !is_oraxen_path { Some(format!("{}:{}", src, item_id)) } else { None });
            let equip_obj = comps
                .and_then(|c| c.get(serde_yaml::Value::String("equippable".into())))
                .and_then(|e| e.as_mapping());
            let equip_asset = equip_obj
                .and_then(|e| yaml_str(e, "asset_id").or_else(|| yaml_str(e, "model")))
                .or_else(|| yaml_str(pack_obj, "custom_armor"))
                .map(|a| normalize_ref(&a));
            let equip_slot_raw = equip_obj
                .and_then(|e| yaml_str(e, "slot"))
                .map(|s| s.to_ascii_lowercase());
            let equip_slot = equip_slot_raw.as_deref().and_then(|s| match s {
                "head" => Some(ArmorSlot::Helmet),
                "chest" => Some(ArmorSlot::Chestplate),
                "legs" => Some(ArmorSlot::Leggings),
                "feet" => Some(ArmorSlot::Boots),
                _ => None,
            });
            let has_glider = comps
                .and_then(|c| c.get(serde_yaml::Value::String("glider".into())))
                .is_some();
            let is_chest_glider = (base_item == "minecraft:elytra"
                && !matches!(
                    equip_slot_raw.as_deref(),
                    Some("offhand" | "head" | "legs" | "feet")
                ))
                || (has_glider && matches!(equip_slot_raw.as_deref(), Some("chest")));

            let kind = if is_chest_glider || base_item == "minecraft:elytra" {
                ItemKind::Elytra
            } else if let Some(slot) = equip_slot {
                ItemKind::Armor(slot)
            } else {
                infer_item_kind(&base_item)
            };

            let model_ref = if let Some(m) = model_str {
                normalize_ref(&m)
            } else if !inline_textures.is_empty() {
                format!("{}:generated/{}", src, item_id)
            } else {
                continue;
            };

            let display_name = yaml_str(obj, "itemname")
                .or_else(|| yaml_str(obj, "customname"))
                .or_else(|| yaml_str(obj, "displayname"))
                .map(|s| strip_mc_formatting(&s))
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| humanize_name(item_id));

            let dyeable = comps
                .and_then(|c| c.get(serde_yaml::Value::String("dyed_color".into())))
                .is_some()
                || base_item.contains("leather_");

            let bedrock_id = stable_short_id(&format!("{}|{}", src, model_ref));
            out.push(DiscoveredItem {
                key: format!("{}|{}|{}", src, item_id, model_ref),
                bedrock_id,
                source: src.into(),
                base_item,
                item_model,
                custom_model_data: cmd,
                damage: None,
                unbreakable: false,
                model_ref,
                predicates: Vec::new(),
                display_name,
                kind,
                state_tag: None,
                equipment_asset: equip_asset,
                protection_value: None,
                dyeable,
                default_tint: None,
                handheld_hint: parent_model
                    .as_deref()
                    .map(|p| p.to_ascii_lowercase().contains("handheld")),
                inline_textures,
                inline_parent: parent_model.map(|p| normalize_ref(&p)),
                is_chest_glider,
                gui_model_ref: None,
            });
        }
        let _ = found_nexo_or_oraxen;
    }
    ce_default_material
}

/// Read CraftEngine's `item.default-material` from `CraftEngine/config.yml` (commonly `nether_brick`).
fn collect_craftengine_default_material(
    vfs: &PackVfs,
    ecosystems: &mut BTreeSet<String>,
) -> Option<String> {
    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !(low.ends_with("config.yml") || low.ends_with("config.yaml")) {
            continue;
        }
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        let Ok(doc) = serde_yaml::from_str::<serde_yaml::Value>(raw.trim_start_matches('\u{feff}')) else {
            continue;
        };
        let Some(root) = doc.as_mapping() else {
            continue;
        };
        let is_ce_config = low.contains("craftengine")
            || root.contains_key(serde_yaml::Value::String("resource-pack".into()));
        if !is_ce_config {
            continue;
        }
        if let Some(item_sec) = root
            .get(serde_yaml::Value::String("item".into()))
            .and_then(|v| v.as_mapping())
        {
            if let Some(dm) = yaml_str(item_sec, "default-material")
                .or_else(|| yaml_str(item_sec, "default_material"))
            {
                ecosystems.insert("CraftEngine".into());
                return Some(normalize_ref(&dm.to_ascii_lowercase()));
            }
        }
    }
    None
}

/// Collect CraftEngine `templates:` definitions across all YAML files in VFS.
fn collect_craftengine_templates(vfs: &PackVfs) -> HashMap<String, serde_yaml::Mapping> {
    let mut map: HashMap<String, serde_yaml::Mapping> = HashMap::new();
    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !(low.ends_with(".yml") || low.ends_with(".yaml")) {
            continue;
        }
        if low.contains("cache/custom_model_data") {
            continue;
        }
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        if !raw.contains("templates:") {
            continue;
        }
        let Ok(doc) = serde_yaml::from_str::<serde_yaml::Value>(raw.trim_start_matches('\u{feff}')) else {
            continue;
        };
        let Some(root) = doc.as_mapping() else {
            continue;
        };
        if let Some(tmpls) = root
            .get(serde_yaml::Value::String("templates".into()))
            .and_then(|v| v.as_mapping())
        {
            let flat = flatten_craftengine_mapping(tmpls);
            for (tk, tv) in flat {
                if let (Some(tks), Some(tm)) = (tk.as_str(), tv.as_mapping()) {
                    map.insert(normalize_ref(tks), tm.clone());
                }
            }
        }
    }
    map
}

/// Collect CraftEngine `cache/custom_model_data/*.{yml,yaml,json}` mappings (`item_id -> (material_opt, cmd)`).
fn collect_craftengine_cmd_cache(
    vfs: &PackVfs,
    ecosystems: &mut BTreeSet<String>,
) -> HashMap<String, (Option<String>, i64)> {
    let mut map: HashMap<String, (Option<String>, i64)> = HashMap::new();
    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !low.contains("cache/custom_model_data") {
            continue;
        }
        if !(low.ends_with(".yml") || low.ends_with(".yaml") || low.ends_with(".json")) {
            continue;
        }
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        let Ok(doc) = serde_yaml::from_str::<serde_yaml::Value>(raw.trim_start_matches('\u{feff}')) else {
            continue;
        };
        let Some(root) = doc.as_mapping() else {
            continue;
        };
        ecosystems.insert("CraftEngine".into());
        // Supports both flat `{ "ns:item": 10001 }` and material-grouped `{ "minecraft:paper": { "ns:item": 10001 } }`
        for (k, v) in root {
            let Some(ks) = k.as_str() else { continue };
            if let Some(cmd) = v.as_i64().or_else(|| v.as_f64().map(|f| f.round() as i64)) {
                map.insert(normalize_ref(ks), (None, cmd));
            } else if let Some(sub) = v.as_mapping() {
                let mat = normalize_ref(&ks.to_ascii_lowercase());
                for (sk, sv) in sub {
                    let Some(sks) = sk.as_str() else { continue };
                    if let Some(cmd) = sv.as_i64().or_else(|| sv.as_f64().map(|f| f.round() as i64)) {
                        map.insert(normalize_ref(sks), (Some(mat.clone()), cmd));
                    } else if let Some(cmd_str) = sv.as_str() {
                        // Reverse format `{ "minecraft:paper": { "10001": "ns:item" } }`
                        if let Ok(cmd) = sks.parse::<i64>() {
                            map.insert(normalize_ref(cmd_str), (Some(mat.clone()), cmd));
                        }
                    }
                }
            }
        }
    }
    map
}

fn parse_itemsadder_armors_rendering(
    ns: &str,
    armors: &serde_yaml::Mapping,
    armor_layers: &mut BTreeMap<String, ArmorLayerInfo>,
) {
    for (k, v) in armors {
        let Some(set_id) = k.as_str() else { continue };
        let Some(obj) = v.as_mapping() else { continue };
        let norm_tex = |raw: String| -> String {
            let clean = raw.strip_suffix(".png").unwrap_or(&raw).trim();
            if clean.contains(':') {
                normalize_ref(clean)
            } else {
                format!("{}:{}", ns, clean)
            }
        };
        let l1 = yaml_str(obj, "layer_1").map(norm_tex);
        let l2 = yaml_str(obj, "layer_2").map(norm_tex);
        if l1.is_some() || l2.is_some() {
            let key = format!("{}:{}", ns, set_id.to_ascii_lowercase());
            let entry = armor_layers.entry(key.clone()).or_insert_with(|| ArmorLayerInfo {
                asset_id: key,
                source: "itemsadder_yaml".into(),
                humanoid_texture: None,
                leggings_texture: None,
                wings_texture: None,
                dyeable: false,
            });
            if l1.is_some() {
                entry.humanoid_texture = l1;
            }
            if l2.is_some() {
                entry.leggings_texture = l2;
            }
        }
    }
}

fn parse_craftengine_equipments(
    equips: &serde_yaml::Mapping,
    armor_layers: &mut BTreeMap<String, ArmorLayerInfo>,
) {
    let flat_equips = flatten_craftengine_mapping(equips);
    for (k, v) in &flat_equips {
        let Some(eq_id) = k.as_str() else { continue };
        let Some(obj_raw) = v.as_mapping() else { continue };
        let obj = flatten_craftengine_mapping(obj_raw);
        let key = normalize_ref(eq_id);
        let extract_tex = |layer_key: &str, folder: &str| -> Option<String> {
            let lv = obj.get(serde_yaml::Value::String(layer_key.into()))?;
            let raw = match lv {
                serde_yaml::Value::String(s) => Some(s.as_str()),
                serde_yaml::Value::Sequence(seq) => seq.first().and_then(|first| {
                    first.as_str().or_else(|| {
                        first
                            .as_mapping()
                            .and_then(|m| m.get(serde_yaml::Value::String("texture".into())))
                            .and_then(|t| t.as_str())
                    })
                }),
                serde_yaml::Value::Mapping(m) => m
                    .get(serde_yaml::Value::String("texture".into()))
                    .and_then(|t| t.as_str()),
                _ => None,
            }?;
            let (tns, tp) = split_ns(raw.strip_suffix(".png").unwrap_or(raw));
            if tp.starts_with("entity/equipment/") || tp.contains('/') {
                Some(format!("{}:{}", tns, tp))
            } else {
                Some(format!("{}:entity/equipment/{}/{}", tns, folder, tp))
            }
        };
        let humanoid = extract_tex("humanoid", "humanoid");
        let leggings = extract_tex("humanoid-leggings", "humanoid_leggings")
            .or_else(|| extract_tex("humanoid_leggings", "humanoid_leggings"));
        let wings = extract_tex("wings", "wings");
        if humanoid.is_some() || leggings.is_some() || wings.is_some() {
            armor_layers.insert(
                key.clone(),
                ArmorLayerInfo {
                    asset_id: key,
                    source: "craftengine_yaml".into(),
                    humanoid_texture: humanoid,
                    leggings_texture: leggings,
                    wings_texture: wings,
                    dyeable: false,
                },
            );
        }
    }
}

/// Score plugin item candidates when duplicate IDs exist (e.g. `armor.yml` vs `items.yml`),
/// preferring exact `model_ref` match, explicit `equipment_asset`, and real non-paper materials.
fn plugin_candidate_score(p: &DiscoveredItem, target_model_ref: Option<&str>) -> u8 {
    let mut score = 0u8;
    if let Some(tm) = target_model_ref {
        if p.model_ref.eq_ignore_ascii_case(tm) {
            score += 8;
        }
    }
    if p.equipment_asset.is_some() {
        score += 4;
    }
    if p.base_item != "minecraft:paper" {
        score += 2;
    }
    if matches!(p.kind, ItemKind::Armor(_) | ItemKind::Elytra) {
        score += 1;
    }
    score
}

/// Build an upfront `item_model -> base_item` lookup table from parsed plugin YAML items so
/// `discover_modern_items` knows the true base material before walking `using_item`/state trees.
fn build_known_base_by_model(plugin_items: &[DiscoveredItem]) -> HashMap<String, String> {
    let mut best: HashMap<String, (u8, String)> = HashMap::new();
    for p in plugin_items {
        let Some(ref im) = p.item_model else { continue };
        let key = im.to_ascii_lowercase();
        let score = plugin_candidate_score(p, None);
        match best.get(&key) {
            Some((prev_score, _)) if *prev_score >= score => {}
            _ => {
                best.insert(key, (score, p.base_item.clone()));
            }
        }
    }
    best.into_iter().map(|(k, (_, v))| (k, v)).collect()
}

/// Enrich pack-discovered items (`assets/*/items/*.json` & legacy overrides) using metadata from plugin config folders
/// (`Nexo/items/`, `ItemsAdder/contents/`, `Oraxen/items/`, `CraftEngine/resources/`):
/// upgrades placeholder `base_item` (`minecraft:paper`), generic display names, armor slots & `equipment_asset`.
fn enrich_items_from_plugin_configs(
    pack_items: &mut [DiscoveredItem],
    plugin_items: &[DiscoveredItem],
) -> Vec<bool> {
    let mut consumed = vec![false; plugin_items.len()];
    if plugin_items.is_empty() {
        return consumed;
    }
    let mut by_item_model: HashMap<String, Vec<usize>> = HashMap::new();
    let mut by_base_cmd: HashMap<(String, i64), usize> = HashMap::new();
    let mut by_model_ref: HashMap<String, usize> = HashMap::new();

    for (idx, p) in plugin_items.iter().enumerate() {
        if let Some(ref im) = p.item_model {
            by_item_model
                .entry(im.to_ascii_lowercase())
                .or_default()
                .push(idx);
        }
        if let Some(cmd) = p.custom_model_data {
            by_base_cmd
                .entry((p.base_item.to_ascii_lowercase(), cmd))
                .or_insert(idx);
        }
        by_model_ref
            .entry(p.model_ref.to_ascii_lowercase())
            .or_insert(idx);
    }

    for item in pack_items.iter_mut() {
        let im_candidates = item
            .item_model
            .as_deref()
            .and_then(|im| by_item_model.get(&im.to_ascii_lowercase()));

        let matched_idx = im_candidates
            .and_then(|cands| {
                cands
                    .iter()
                    .copied()
                    .max_by_key(|&i| plugin_candidate_score(&plugin_items[i], Some(&item.model_ref)))
            })
            .or_else(|| {
                item.custom_model_data.and_then(|cmd| {
                    by_base_cmd
                        .get(&(item.base_item.to_ascii_lowercase(), cmd))
                        .copied()
                })
            })
            .or_else(|| by_model_ref.get(&item.model_ref.to_ascii_lowercase()).copied());

        let Some(p_idx) = matched_idx else {
            continue;
        };
        consumed[p_idx] = true;
        // Mark any duplicate YAML entries sharing the exact same `item_model` as consumed so
        // colliding definitions (e.g. duplicate IDs in `armor.yml` + `items.yml`) don't emit phantom items.
        if let Some(cands) = im_candidates {
            for &ci in cands {
                consumed[ci] = true;
            }
        }
        let p = &plugin_items[p_idx];

        // 1. Upgrade placeholder `minecraft:paper` base_item from custom-namespace 1.21.4+ `items/*.json`
        if item.base_item == "minecraft:paper" && p.base_item != "minecraft:paper" {
            item.base_item = p.base_item.clone();
            item.kind = p.kind;
            item.dyeable = item.dyeable || p.dyeable;
        }
        // 2. Upgrade generic vanilla/filename display name to the real plugin config display name
        if !p.display_name.is_empty() {
            item.display_name = p.display_name.clone();
        }
        // 3. Attach real armor/equipment asset & slot from plugin config
        if item.equipment_asset.is_none() && p.equipment_asset.is_some() {
            item.equipment_asset = p.equipment_asset.clone();
        }
        if item.base_item == "minecraft:elytra" || p.is_chest_glider {
            item.kind = ItemKind::Elytra;
        } else if matches!(p.kind, ItemKind::Armor(_) | ItemKind::Elytra)
            && !matches!(item.kind, ItemKind::Armor(_) | ItemKind::Elytra)
        {
            item.kind = p.kind;
        } else if item.kind == ItemKind::Standard && p.kind != ItemKind::Standard {
            item.kind = p.kind;
        }
        item.is_chest_glider = p.is_chest_glider;
        if item.protection_value.is_none() && p.protection_value.is_some() {
            item.protection_value = p.protection_value;
        }
        if item.handheld_hint.is_none() && p.handheld_hint.is_some() {
            item.handheld_hint = p.handheld_hint;
        }
        if p.dyeable {
            item.dyeable = true;
        }
    }
    consumed
}

fn parse_itemsadder_map(
    ns: &str,
    items: &serde_yaml::Mapping,
    out: &mut Vec<DiscoveredItem>,
) {
    for (k, v) in items {
        let Some(item_id) = k.as_str() else { continue };
        let Some(obj) = v.as_mapping() else { continue };
        let Some(res) = obj
            .get(serde_yaml::Value::String("resource".into()))
            .and_then(|r| r.as_mapping())
        else {
            continue;
        };
        let mat = yaml_str(res, "material").unwrap_or_else(|| "PAPER".into());
        let base_item = format!("minecraft:{}", mat.to_ascii_lowercase());
        let cmd = yaml_i64(res, "model_id");
        let model_path = yaml_str(res, "model_path");
        let mut inline_textures = BTreeMap::new();
        if let Some(tex_seq) = res
            .get(serde_yaml::Value::String("textures".into()))
            .and_then(|t| t.as_sequence())
        {
            for (idx, tv) in tex_seq.iter().enumerate() {
                if let Some(s) = tv.as_str() {
                    let clean = s.strip_suffix(".png").unwrap_or(s);
                    let r = if clean.contains(':') {
                        normalize_ref(clean)
                    } else {
                        format!("{}:{}", ns, clean)
                    };
                    inline_textures.insert(format!("layer{}", idx), r);
                }
            }
        }
        let model_ref = if let Some(mp) = model_path {
            if mp.contains(':') {
                normalize_ref(&mp)
            } else {
                format!("{}:{}", ns, mp)
            }
        } else if !inline_textures.is_empty() {
            format!("{}:generated/{}", ns, item_id)
        } else {
            continue;
        };

        let equip_asset = obj
            .get(serde_yaml::Value::String("specific_properties".into()))
            .and_then(|s| s.as_mapping())
            .and_then(|s| s.get(serde_yaml::Value::String("armor".into())))
            .and_then(|a| a.as_mapping())
            .and_then(|a| yaml_str(a, "custom_armor"))
            .map(|a| if a.contains(':') { normalize_ref(&a) } else { format!("{}:{}", ns, a) });

        let kind = if equip_asset.is_some() {
            infer_armor_slot(item_id)
                .map(ItemKind::Armor)
                .unwrap_or_else(|| infer_item_kind(&base_item))
        } else {
            infer_item_kind(&base_item)
        };

        let display_name = yaml_str(obj, "display_name")
            .map(|s| strip_mc_formatting(&s))
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| humanize_name(item_id));

        let bedrock_id = stable_short_id(&format!("ia|{}|{}", ns, model_ref));
        out.push(DiscoveredItem {
            key: format!("itemsadder|{}:{}|{}", ns, item_id, model_ref),
            bedrock_id,
            source: "itemsadder".into(),
            base_item,
            item_model: Some(format!("{}:{}", ns, item_id)),
            custom_model_data: cmd,
            damage: None,
            unbreakable: false,
            model_ref,
            predicates: Vec::new(),
            display_name,
            kind,
            state_tag: None,
            equipment_asset: equip_asset,
            protection_value: None,
            dyeable: false,
            default_tint: None,
            handheld_hint: None,
            inline_textures,
            inline_parent: Some("minecraft:item/generated".into()),
            is_chest_glider: matches!(kind, ItemKind::Elytra),
            gui_model_ref: None,
        });
    }
}

fn parse_craftengine_map(
    items: &serde_yaml::Mapping,
    cmd_cache: &HashMap<String, (Option<String>, i64)>,
    templates: &HashMap<String, serde_yaml::Mapping>,
    default_material: &str,
    out: &mut Vec<DiscoveredItem>,
) {
    let flat_items = flatten_craftengine_mapping(items);
    for (k, v) in &flat_items {
        let Some(full_id) = k.as_str() else { continue };
        let Some(raw_obj) = v.as_mapping() else { continue };
        let obj = expand_craftengine_item(full_id, raw_obj, templates);
        let norm_id = normalize_ref(full_id);
        let (id_ns, id_path) = split_ns(&norm_id);
        let cached = cmd_cache.get(&norm_id);
        let mat = yaml_str(&obj, "material")
            .or_else(|| cached.and_then(|(m, _)| m.clone()))
            .unwrap_or_else(|| default_material.to_string());
        let base_item = normalize_ref(&mat.to_ascii_lowercase());
        let cmd = yaml_i64(&obj, "custom-model-data")
            .or_else(|| yaml_i64(&obj, "custom_model_data"))
            .or_else(|| cached.map(|(_, c)| *c));
        let item_model = yaml_str(&obj, "item-model")
            .or_else(|| yaml_str(&obj, "item_model"))
            .map(|s| normalize_ref(&s))
            .or_else(|| Some(norm_id.clone()));

        let mut model_ref: Option<String> = None;
        let mut inline_textures = BTreeMap::new();
        let mut inline_parent = None;

        // 1. `model:` (string, `{ path, generation }`, or nested 1.21.4+ condition/select/range_dispatch tree)
        if let Some(mval) = obj.get(serde_yaml::Value::String("model".into())) {
            extract_craftengine_model_info(
                mval,
                &mut model_ref,
                &mut inline_textures,
                &mut inline_parent,
            );
        }

        // 2. `models:` (sequence of model paths or model mappings — used by bows, crossbows, shields, rods)
        if model_ref.is_none() {
            if let Some(mseq) = obj
                .get(serde_yaml::Value::String("models".into()))
                .and_then(|v| v.as_sequence())
            {
                if let Some(first) = mseq.first() {
                    extract_craftengine_model_info(
                        first,
                        &mut model_ref,
                        &mut inline_textures,
                        &mut inline_parent,
                    );
                }
            }
        }

        // 3. `texture:` (singular string — used by CraftEngine armor icons, tools, food, simple 2D items)
        if let Some(t) = yaml_str(&obj, "texture") {
            let clean = t.strip_suffix(".png").unwrap_or(&t);
            inline_textures
                .entry("layer0".into())
                .or_insert_with(|| normalize_ref(clean));
            if model_ref.is_none() {
                // CraftEngine auto-generates `assets/<ns>/models/item/<id>.json` for `texture:` items
                model_ref = Some(format!("{}:item/{}", id_ns, id_path));
            }
        }

        // 4. `textures:` (sequence of texture paths — used by 2D bows, crossbows, fishing rods, spears, elytras)
        if let Some(tseq) = obj
            .get(serde_yaml::Value::String("textures".into()))
            .and_then(|v| v.as_sequence())
        {
            if let Some(first) = tseq.first().and_then(|x| x.as_str()) {
                let clean = first.strip_suffix(".png").unwrap_or(first);
                inline_textures
                    .entry("layer0".into())
                    .or_insert_with(|| normalize_ref(clean));
                if model_ref.is_none() {
                    model_ref = Some(format!("{}:item/{}", id_ns, id_path));
                }
            }
        }

        let settings_flat = obj
            .get(serde_yaml::Value::String("settings".into()))
            .and_then(|s| s.as_mapping())
            .map(flatten_craftengine_mapping);
        let data_flat = obj
            .get(serde_yaml::Value::String("data".into()))
            .and_then(|d| d.as_mapping())
            .map(flatten_craftengine_mapping);

        let equip_obj = settings_flat
            .as_ref()
            .and_then(|s| s.get(serde_yaml::Value::String("equipment".into())))
            .and_then(|e| e.as_mapping())
            .or_else(|| {
                data_flat
                    .as_ref()
                    .and_then(|d| d.get(serde_yaml::Value::String("equippable".into())))
                    .and_then(|e| e.as_mapping())
            });
        let equip_asset = equip_obj
            .and_then(|e| yaml_str(e, "asset-id").or_else(|| yaml_str(e, "asset_id")))
            .map(|a| normalize_ref(&a));
        let equip_slot_raw = equip_obj
            .and_then(|e| yaml_str(e, "slot"))
            .map(|s| s.to_ascii_lowercase());
        let equip_slot = equip_slot_raw.as_deref().and_then(|s| match s {
            "head" => Some(ArmorSlot::Helmet),
            "chest" => Some(ArmorSlot::Chestplate),
            "legs" => Some(ArmorSlot::Leggings),
            "feet" => Some(ArmorSlot::Boots),
            _ => None,
        });
        let has_glider = data_flat
            .as_ref()
            .and_then(|d| {
                d.get(serde_yaml::Value::String("glider".into())).or_else(|| {
                    d.get(serde_yaml::Value::String("components".into()))
                        .and_then(|c| c.as_mapping())
                        .and_then(|c| {
                            c.get(serde_yaml::Value::String("glider".into()))
                                .or_else(|| c.get(serde_yaml::Value::String("minecraft:glider".into())))
                        })
                })
            })
            .is_some()
            || settings_flat
                .as_ref()
                .and_then(|s| s.get(serde_yaml::Value::String("glider".into())))
                .and_then(|v| v.as_bool())
                .unwrap_or(false);
        let is_chest_glider = (base_item == "minecraft:elytra"
            && !matches!(
                equip_slot_raw.as_deref(),
                Some("offhand" | "head" | "legs" | "feet")
            ))
            || (has_glider && matches!(equip_slot_raw.as_deref(), Some("chest")));

        // Preserve `ItemKind::Elytra` when base_item is `minecraft:elytra` (even if `equippable.slot: chest/offhand`)
        // or when a custom item explicitly declares `glider` + `equippable.slot: chest`.
        let kind = if is_chest_glider || base_item == "minecraft:elytra" {
            ItemKind::Elytra
        } else if let Some(slot) = equip_slot {
            ItemKind::Armor(slot)
        } else {
            infer_item_kind(&base_item)
        };

        // Even if the YAML didn't declare an explicit model/texture (e.g. template-driven or pack-defined),
        // emit the metadata entry so `enrich_items_from_plugin_configs` can attach its real `base_item` & armor info!
        let model_ref = match model_ref {
            Some(r) => r,
            None if !inline_textures.is_empty() => format!("{}:item/{}", id_ns, id_path),
            None if yaml_str(&obj, "material").is_some()
                || equip_asset.is_some()
                || equip_slot.is_some() =>
            {
                format!("{}:item/{}", id_ns, id_path)
            }
            None => continue,
        };

        let display_name = data_flat
            .as_ref()
            .and_then(|d| {
                yaml_str(d, "item-name")
                    .or_else(|| yaml_str(d, "item_name"))
                    .or_else(|| yaml_str(d, "custom-name"))
                    .or_else(|| yaml_str(d, "custom_name"))
            })
            .map(|s| strip_mc_formatting(&s))
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| humanize_name(full_id));

        let dyeable = base_item.contains("leather_")
            || settings_flat
                .as_ref()
                .and_then(|s| s.get(serde_yaml::Value::String("dyeable".into())))
                .and_then(|v| v.as_bool())
                .unwrap_or(false);

        let bedrock_id = stable_short_id(&format!("ce|{}|{}", full_id, model_ref));
        out.push(DiscoveredItem {
            key: format!("craftengine|{}|{}", full_id, model_ref),
            bedrock_id,
            source: "craftengine".into(),
            base_item: base_item.clone(),
            item_model,
            custom_model_data: cmd,
            damage: None,
            unbreakable: false,
            model_ref,
            predicates: Vec::new(),
            display_name,
            kind,
            state_tag: None,
            equipment_asset: equip_asset,
            protection_value: None,
            dyeable,
            default_tint: None,
            handheld_hint: inline_parent
                .as_deref()
                .map(|p| p.to_ascii_lowercase().contains("handheld")),
            inline_textures,
            inline_parent,
            is_chest_glider,
            gui_model_ref: None,
        });
    }
}

/* ───────────────────────── CraftEngine YAML Helpers ───────────────────────── */

/// Returns `true` when `norm_model` is a vanilla `minecraft:*` fallback or CMD range-reset sentinel
/// that should be skipped, and `false` for custom namespaces or custom models actually shipped
/// inside the user's pack (`assets/minecraft/models/item/custom/*`, `block/custom/*`, etc.).
fn is_vanilla_fallback_model(vfs: &PackVfs, base_item: &str, norm_model: &str) -> bool {
    if !norm_model.starts_with("minecraft:") {
        return false;
    }
    if !vfs.has_pack_model(norm_model) {
        return true;
    }
    let (_, base_stem) = split_ns(base_item);
    let (_, model_path) = split_ns(norm_model);
    if model_path == format!("item/{}", base_stem) {
        return true;
    }
    if let Some(val) = vfs.get_pack_model_json(norm_model) {
        if val
            .get("overrides")
            .and_then(|v| v.as_array())
            .map(|a| !a.is_empty())
            .unwrap_or(false)
        {
            return true;
        }
    }
    false
}

/// Evaluate CraftEngine version-condition keys (e.g. `$$>=1.21.2`, `$$<1.21.2`,
/// `$$>=1.21.4#topaz_trident`, `$$1.20.1~1.21.3#topaz_trident`, `$$>=1.21.11#topaz_spear`)
/// against modern Java 1.21.11 / 26.x.
fn craftengine_version_matches_modern(raw_key: &str) -> bool {
    let Some(rest) = raw_key.strip_prefix("$$") else {
        return true;
    };
    let expr = rest.split('#').next().unwrap_or(rest).trim();
    let target: (u32, u32, u32) = (1, 21, 11);

    let parse_ver = |s: &str| -> Option<(u32, u32, u32)> {
        let mut parts = s.trim().split('.');
        let a = parts.next()?.parse::<u32>().ok()?;
        let b = parts.next().and_then(|p| p.parse::<u32>().ok()).unwrap_or(0);
        let c = parts.next().and_then(|p| p.parse::<u32>().ok()).unwrap_or(0);
        Some((a, b, c))
    };

    if let Some(v) = expr.strip_prefix(">=") {
        return parse_ver(v).map(|pv| target >= pv).unwrap_or(true);
    }
    if let Some(v) = expr.strip_prefix("<=") {
        return parse_ver(v).map(|pv| target <= pv).unwrap_or(false);
    }
    if let Some(v) = expr.strip_prefix('>') {
        return parse_ver(v).map(|pv| target > pv).unwrap_or(true);
    }
    if let Some(v) = expr.strip_prefix('<') {
        return parse_ver(v).map(|pv| target < pv).unwrap_or(false);
    }
    if let Some((lo, hi)) = expr.split_once('~') {
        let lo_ok = lo.trim().is_empty() || parse_ver(lo).map(|pv| target >= pv).unwrap_or(false);
        let hi_ok = hi.trim().is_empty() || parse_ver(hi).map(|pv| target <= pv).unwrap_or(false);
        return lo_ok && hi_ok;
    }
    parse_ver(expr).map(|pv| target == pv).unwrap_or(true)
}

/// Flatten CraftEngine `$$...` version-condition wrapper blocks inside a YAML mapping.
fn flatten_craftengine_mapping(map: &serde_yaml::Mapping) -> serde_yaml::Mapping {
    let mut out = serde_yaml::Mapping::new();
    for (k, v) in map {
        if let Some(ks) = k.as_str() {
            if ks.starts_with("$$") {
                if craftengine_version_matches_modern(ks) {
                    if let Some(sub) = v.as_mapping() {
                        let flat_sub = flatten_craftengine_mapping(sub);
                        for (sk, sv) in flat_sub {
                            out.insert(sk, sv);
                        }
                    }
                }
                continue;
            }
        }
        out.insert(k.clone(), v.clone());
    }
    out
}

/// Deep-merge `src` YAML mapping into `dst` (values in `src` override `dst`; nested mappings merge recursively).
fn merge_yaml_mappings(dst: &mut serde_yaml::Mapping, src: &serde_yaml::Mapping) {
    for (k, v) in src {
        if let Some(src_sub) = v.as_mapping() {
            if let Some(dst_sub) = dst.get_mut(k).and_then(|dv| dv.as_mapping_mut()) {
                merge_yaml_mappings(dst_sub, src_sub);
                continue;
            }
        }
        dst.insert(k.clone(), v.clone());
    }
}

/// Substitute CraftEngine `${var}` and `${var:-default}` placeholders in a string.
fn substitute_ce_str(raw: &str, args: &HashMap<String, String>) -> String {
    if !raw.contains("${") {
        return raw.to_string();
    }
    let mut out = String::with_capacity(raw.len());
    let mut rest = raw;
    while let Some(start) = rest.find("${") {
        out.push_str(&rest[..start]);
        let after = &rest[start + 2..];
        let Some(end) = after.find('}') else {
            out.push_str(&rest[start..]);
            return out;
        };
        let token = &after[..end];
        let (var_name, default_val) = match token.split_once(":-") {
            Some((vn, def)) => (vn.trim(), Some(def.trim().trim_matches('"').trim_matches('\''))),
            None => (token.trim(), None),
        };
        if let Some(val) = args.get(var_name) {
            out.push_str(val);
        } else if let Some(def) = default_val {
            out.push_str(def);
        } else {
            out.push_str(&rest[start..start + 2 + end + 1]);
        }
        rest = &after[end + 1..];
    }
    out.push_str(rest);
    out
}

/// Recursively substitute `${var}` placeholders across any YAML value (both keys and string values).
fn substitute_ce_yaml(val: &serde_yaml::Value, args: &HashMap<String, String>) -> serde_yaml::Value {
    match val {
        serde_yaml::Value::String(s) => serde_yaml::Value::String(substitute_ce_str(s, args)),
        serde_yaml::Value::Sequence(seq) => serde_yaml::Value::Sequence(
            seq.iter().map(|item| substitute_ce_yaml(item, args)).collect(),
        ),
        serde_yaml::Value::Mapping(m) => {
            let mut out = serde_yaml::Mapping::new();
            for (k, v) in m {
                let nk = substitute_ce_yaml(k, args);
                let nv = substitute_ce_yaml(v, args);
                out.insert(nk, nv);
            }
            serde_yaml::Value::Mapping(out)
        }
        other => other.clone(),
    }
}

fn yaml_scalar_to_string(v: &serde_yaml::Value) -> Option<String> {
    match v {
        serde_yaml::Value::String(s) => Some(s.clone()),
        serde_yaml::Value::Number(n) => Some(n.to_string()),
        serde_yaml::Value::Bool(b) => Some(b.to_string()),
        _ => None,
    }
}

/// Expand CraftEngine `template:` / `arguments:` / `merges:` / `overrides:` and flatten `$$` version blocks.
fn expand_craftengine_item(
    full_id: &str,
    raw_obj: &serde_yaml::Mapping,
    templates: &HashMap<String, serde_yaml::Mapping>,
) -> serde_yaml::Mapping {
    let flat = flatten_craftengine_mapping(raw_obj);
    let template_ids: Vec<String> = match flat.get(serde_yaml::Value::String("template".into())) {
        Some(serde_yaml::Value::String(s)) => vec![normalize_ref(s)],
        Some(serde_yaml::Value::Sequence(seq)) => seq
            .iter()
            .filter_map(|v| v.as_str().map(normalize_ref))
            .collect(),
        _ => Vec::new(),
    };
    if template_ids.is_empty() {
        return flat;
    }

    let (id_ns, id_path) = split_ns(&normalize_ref(full_id));
    let mut args: HashMap<String, String> = HashMap::new();
    args.insert("__NAMESPACE__".into(), id_ns);
    args.insert("__ID__".into(), id_path);
    if let Some(arg_map) = flat
        .get(serde_yaml::Value::String("arguments".into()))
        .and_then(|v| v.as_mapping())
    {
        for (ak, av) in arg_map {
            if let (Some(aks), Some(avs)) = (ak.as_str(), yaml_scalar_to_string(av)) {
                args.insert(aks.to_string(), avs);
            }
        }
    }

    let mut merged = serde_yaml::Mapping::new();
    for tid in &template_ids {
        if let Some(tmpl) = templates.get(tid) {
            let sub = substitute_ce_yaml(&serde_yaml::Value::Mapping(tmpl.clone()), &args);
            if let Some(sub_map) = sub.as_mapping() {
                let flat_sub = flatten_craftengine_mapping(sub_map);
                merge_yaml_mappings(&mut merged, &flat_sub);
            }
        }
    }

    // Apply item's own fields (excluding template/arguments/merges/overrides)
    for (k, v) in &flat {
        if matches!(
            k.as_str(),
            Some("template" | "arguments" | "merges" | "overrides")
        ) {
            continue;
        }
        let sub_v = substitute_ce_yaml(v, &args);
        if let Some(sub_m) = sub_v.as_mapping() {
            if let Some(dst_m) = merged.get_mut(k).and_then(|dv| dv.as_mapping_mut()) {
                merge_yaml_mappings(dst_m, sub_m);
                continue;
            }
        }
        merged.insert(k.clone(), sub_v);
    }

    // Apply CraftEngine `merges:` and `overrides:` blocks
    for extra_key in ["merges", "overrides"] {
        if let Some(extra) = flat
            .get(serde_yaml::Value::String(extra_key.into()))
            .and_then(|v| v.as_mapping())
        {
            let sub = substitute_ce_yaml(&serde_yaml::Value::Mapping(extra.clone()), &args);
            if let Some(sub_m) = sub.as_mapping() {
                let flat_extra = flatten_craftengine_mapping(sub_m);
                merge_yaml_mappings(&mut merged, &flat_extra);
            }
        }
    }

    flatten_craftengine_mapping(&merged)
}

/// Expand a CraftEngine `config_factory` (`instances:` × `blueprint:`) into concrete YAML mappings.
fn expand_craftengine_config_factory(factory: &serde_yaml::Mapping) -> Vec<serde_yaml::Mapping> {
    let Some(instances) = factory
        .get(serde_yaml::Value::String("instances".into()))
        .and_then(|v| v.as_sequence())
    else {
        return Vec::new();
    };
    let Some(blueprint) = factory.get(serde_yaml::Value::String("blueprint".into())) else {
        return Vec::new();
    };
    let mut results = Vec::new();
    for inst in instances {
        let Some(inst_map) = inst.as_mapping() else { continue };
        let mut args: HashMap<String, String> = HashMap::new();
        for (ak, av) in inst_map {
            if let (Some(aks), Some(avs)) = (ak.as_str(), yaml_scalar_to_string(av)) {
                args.insert(aks.to_string(), avs);
            }
        }
        let expanded = substitute_ce_yaml(blueprint, &args);
        if let Some(m) = expanded.as_mapping() {
            results.push(m.clone());
        }
    }
    results
}

/// Extract primary `model_ref`, inline textures, and inline parent from a CraftEngine `model` YAML node
/// (handles string, `{ path, generation }`, and nested `condition` / `select` / `range_dispatch` trees).
fn extract_craftengine_model_info(
    node: &serde_yaml::Value,
    model_ref: &mut Option<String>,
    inline_textures: &mut BTreeMap<String, String>,
    inline_parent: &mut Option<String>,
) {
    match node {
        serde_yaml::Value::String(s) => {
            if model_ref.is_none() {
                *model_ref = Some(normalize_ref(s));
            }
        }
        serde_yaml::Value::Mapping(m) => {
            if model_ref.is_none() {
                if let Some(p) = yaml_str(m, "path").or_else(|| yaml_str(m, "model")) {
                    *model_ref = Some(normalize_ref(&p));
                }
            }
            if let Some(gen) = m
                .get(serde_yaml::Value::String("generation".into()))
                .and_then(|g| g.as_mapping())
            {
                if inline_parent.is_none() {
                    if let Some(par) = yaml_str(gen, "parent") {
                        *inline_parent = Some(normalize_ref(&par));
                    }
                }
                if let Some(tx) = gen
                    .get(serde_yaml::Value::String("textures".into()))
                    .and_then(|t| t.as_mapping())
                {
                    for (tk, tv) in tx {
                        if let (Some(ks), Some(vs)) = (tk.as_str(), tv.as_str()) {
                            inline_textures
                                .entry(ks.to_string())
                                .or_insert_with(|| normalize_ref(vs));
                        }
                    }
                }
            }
            // Walk nested 1.21.4+ CraftEngine model nodes (`on_false`, `fallback`, `on_true`, `cases`, `entries`)
            if model_ref.is_none() {
                for key in ["on_false", "fallback", "on_true"] {
                    if let Some(child) = m.get(serde_yaml::Value::String(key.into())) {
                        extract_craftengine_model_info(
                            child,
                            model_ref,
                            inline_textures,
                            inline_parent,
                        );
                        if model_ref.is_some() {
                            return;
                        }
                    }
                }
                for list_key in ["cases", "entries"] {
                    if let Some(seq) = m
                        .get(serde_yaml::Value::String(list_key.into()))
                        .and_then(|v| v.as_sequence())
                    {
                        for entry in seq {
                            if let Some(child) = entry
                                .as_mapping()
                                .and_then(|em| em.get(serde_yaml::Value::String("model".into())))
                            {
                                extract_craftengine_model_info(
                                    child,
                                    model_ref,
                                    inline_textures,
                                    inline_parent,
                                );
                                if model_ref.is_some() {
                                    return;
                                }
                            }
                        }
                    }
                }
            }
        }
        _ => {}
    }
}

/* ───────────────────────── Helpers & Deduplication ───────────────────────── */

fn extract_ns_and_subpath(path: &str, marker: &str) -> Option<(String, String)> {
    let low = path.to_ascii_lowercase();
    let idx = low.find("assets/")?;
    let after_assets = &path[idx + "assets/".len()..];
    let (ns, rest) = after_assets.split_once('/')?;
    let rest_with_slash = format!("/{}", rest);
    let low_rest = rest_with_slash.to_ascii_lowercase();
    let m_idx = low_rest.find(marker)?;
    let sub = &rest_with_slash[m_idx + marker.len()..];
    if sub.is_empty() {
        return None;
    }
    Some((ns.to_ascii_lowercase(), sub.to_string()))
}

fn yaml_str(map: &serde_yaml::Mapping, key: &str) -> Option<String> {
    map.get(serde_yaml::Value::String(key.into()))
        .and_then(|v| v.as_str())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
}

fn yaml_i64(map: &serde_yaml::Mapping, key: &str) -> Option<i64> {
    let v = map.get(serde_yaml::Value::String(key.into()))?;
    v.as_i64().or_else(|| v.as_f64().map(|f| f.round() as i64))
}

fn strip_mc_formatting(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut chars = raw.chars().peekable();
    let mut in_tag = false;
    while let Some(c) = chars.next() {
        if c == '<' {
            in_tag = true;
            continue;
        }
        if in_tag {
            if c == '>' {
                in_tag = false;
            }
            continue;
        }
        if c == '§' || c == '&' {
            let _ = chars.next();
            continue;
        }
        out.push(c);
    }
    out.trim().to_string()
}

fn deduplicate_items(items: Vec<DiscoveredItem>) -> Vec<DiscoveredItem> {
    let mut seen_binding: BTreeSet<String> = BTreeSet::new();
    let mut used_ids: HashMap<String, usize> = HashMap::new();
    let mut out = Vec::with_capacity(items.len());

    for mut item in items {
        let eff_model = item.item_model.as_deref().unwrap_or(&item.base_item);
        let pred_sig = if item.custom_model_data.is_none() && !item.predicates.is_empty() {
            serde_json::to_string(&item.predicates).unwrap_or_default()
        } else {
            String::new()
        };
        let bind_key = format!(
            "{}|{}|{:?}|{:?}|{}|{:?}|{}",
            item.base_item,
            eff_model,
            item.custom_model_data,
            item.damage,
            item.unbreakable,
            item.state_tag,
            pred_sig
        );
        if !seen_binding.insert(bind_key) {
            continue;
        }
        // Guarantee unique bedrock_id across the entire pack
        let base_bid = item.bedrock_id.clone();
        let count = used_ids.entry(base_bid.clone()).or_insert(0);
        if *count > 0 {
            item.bedrock_id = format!("{}_{}", base_bid, *count);
        }
        *count += 1;
        out.push(item);
    }
    out
}

/// Extract default RGB tint from Java 1.21.4+ `items/*.json` `"tints"` array (`tintindex: 0`).
/// Supports `"type": "dye"` (`"default"`) and `"type": "constant"` (`"value"` or `"default"`),
/// encoded as signed/unsigned 24-bit integer (e.g. `-8214477` -> `[130, 168, 51]`) or `[r, g, b]` array.
/// Returns `None` for white (`[255, 255, 255]`, e.g. `-1` / `16777215`) since multiplying by white is a no-op.
fn parse_tints_default_rgb(tints: Option<&Value>) -> Option<[u8; 3]> {
    let first = tints?.as_array()?.first()?;
    let ty_raw = first.get("type").and_then(|v| v.as_str()).unwrap_or("");
    let ty = ty_raw.strip_prefix("minecraft:").unwrap_or(ty_raw);
    let color_val = match ty {
        "dye" | "custom_model_data" => first.get("default").or_else(|| first.get("value")),
        "constant" => first.get("value").or_else(|| first.get("default")),
        _ => None,
    }?;

    let rgb = if let Some(n) = color_val.as_i64() {
        let u = (n as u32) & 0x00FF_FFFF;
        [((u >> 16) & 0xFF) as u8, ((u >> 8) & 0xFF) as u8, (u & 0xFF) as u8]
    } else if let Some(arr) = color_val.as_array() {
        if arr.len() < 3 {
            return None;
        }
        let f0 = arr[0].as_f64()?;
        let f1 = arr[1].as_f64()?;
        let f2 = arr[2].as_f64()?;
        if f0 <= 1.0 && f1 <= 1.0 && f2 <= 1.0 && (f0 < 1.0 || f1 < 1.0 || f2 < 1.0) {
            [
                (f0.clamp(0.0, 1.0) * 255.0).round() as u8,
                (f1.clamp(0.0, 1.0) * 255.0).round() as u8,
                (f2.clamp(0.0, 1.0) * 255.0).round() as u8,
            ]
        } else {
            [
                f0.clamp(0.0, 255.0).round() as u8,
                f1.clamp(0.0, 255.0).round() as u8,
                f2.clamp(0.0, 255.0).round() as u8,
            ]
        }
    } else {
        return None;
    };

    if rgb == [255, 255, 255] {
        None
    } else {
        Some(rgb)
    }
}

/// Maps vanilla sub-model stems (e.g. `spyglass_in_hand`, `shield_blocking`) back to the real Java
/// item stem, or returns `None` for non-item parent templates / stage helpers.
fn normalize_vanilla_item_stem(stem: &str) -> Option<String> {
    if stem.is_empty() {
        return None;
    }
    let lo = stem.to_ascii_lowercase();
    if lo == "generated"
        || lo == "handheld"
        || lo == "handheld_rod"
        || lo == "handheld_mace"
        || lo.starts_with("template_")
        || lo.starts_with("destroy_stage")
        || lo.ends_with("_open_back")
        || lo.ends_with("_open_front")
    {
        return None;
    }
    let mapped = match lo.as_str() {
        "spyglass_in_hand" => "spyglass",
        "trident_in_hand" | "trident_throwing" => "trident",
        "shield_blocking" => "shield",
        "fishing_rod_cast" => "fishing_rod",
        "broken_elytra" => "elytra",
        "tooting_goat_horn" => "goat_horn",
        _ if lo.starts_with("bow_pulling_") => "bow",
        _ if lo.starts_with("crossbow_pulling_")
            || lo == "crossbow_arrow"
            || lo == "crossbow_firework"
            || lo == "crossbow_standby" =>
        {
            "crossbow"
        }
        _ if lo.starts_with("brush_brushing_") => "brush",
        _ if lo.ends_with("_in_hand") && lo.len() > "_in_hand".len() => {
            &lo[..lo.len() - "_in_hand".len()]
        }
        _ => lo.as_str(),
    };
    Some(mapped.to_string())
}

#[cfg(test)]
mod tests {
    use super::normalize_vanilla_item_stem;

    #[test]
    fn normalizes_vanilla_submodel_stems() {
        assert_eq!(normalize_vanilla_item_stem("spyglass_in_hand").as_deref(), Some("spyglass"));
        assert_eq!(normalize_vanilla_item_stem("trident_throwing").as_deref(), Some("trident"));
        assert_eq!(normalize_vanilla_item_stem("shield_blocking").as_deref(), Some("shield"));
        assert_eq!(normalize_vanilla_item_stem("bow_pulling_1").as_deref(), Some("bow"));
        assert_eq!(normalize_vanilla_item_stem("destroy_stage_4"), None);
        assert_eq!(normalize_vanilla_item_stem("handheld"), None);
    }
}
