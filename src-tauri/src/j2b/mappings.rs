//! Geyser Custom Item Mappings generator (V2 `format_version: 2` + V1 legacy `format_version: "1"`)
//! and human-readable conversion report builder.

use crate::j2b::types::{ConversionDiagnostic, DiscoveredItem, ItemKind, ItemPredicate};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashSet};

pub struct MappingEntryInput<'a> {
    pub item: &'a DiscoveredItem,
    pub icon_key: &'a str,
    pub is_handheld: bool,
    pub is_armor: bool,
    pub is_3d: bool,
    /// Strip inherited `minecraft:equippable` (e.g. 3D wings/cosmetics placed on `minecraft:elytra`
    /// without a flat wings layer) so Bedrock renders the 3D attachable in mainhand/offhand
    /// instead of falling back to a flat 2D wearable icon!
    pub strip_wearable: bool,
}

fn spear_tier_tag(base_item: &str) -> &'static str {
    let b = base_item.to_ascii_lowercase();
    if b.contains("wooden") {
        "kaizer:spear_wooden"
    } else if b.contains("stone") {
        "kaizer:spear_stone"
    } else if b.contains("copper") {
        "kaizer:spear_copper"
    } else if b.contains("iron") {
        "kaizer:spear_iron"
    } else if b.contains("golden") || b.contains("gold") {
        "kaizer:spear_golden"
    } else if b.contains("diamond") {
        "kaizer:spear_diamond"
    } else {
        "kaizer:spear_netherite"
    }
}

/// Build `geyser_item_mappings.json` (format_version 2 or legacy format_version "1").
pub fn build_item_mappings(
    namespace: &str,
    mapping_version: &str,
    entries: &[MappingEntryInput<'_>],
) -> Value {
    if mapping_version.eq_ignore_ascii_case("v1") {
        build_v1(entries)
    } else {
        build_v2(namespace, entries)
    }
}

fn build_v1(entries: &[MappingEntryInput<'_>]) -> Value {
    let mut by_item: BTreeMap<String, Vec<Value>> = BTreeMap::new();
    for e in entries {
        // V1 only represents primary items (state sub-models like pulling_0 are handled by attachable RC)
        if e.item.state_tag.is_some() {
            continue;
        }
        let mut obj = Map::new();
        obj.insert("name".into(), json!(e.item.bedrock_id));
        obj.insert("allow_offhand".into(), json!(true));
        obj.insert("icon".into(), json!(e.icon_key));
        if e.is_handheld {
            obj.insert("display_handheld".into(), json!(true));
        }
        if let Some(cmd) = e.item.custom_model_data {
            obj.insert("custom_model_data".into(), json!(cmd));
        }
        if let Some(dmg) = e.item.damage {
            obj.insert("damage_predicate".into(), json!(dmg));
        }
        if e.item.unbreakable {
            obj.insert("unbreakable".into(), json!(true));
        }
        by_item
            .entry(e.item.base_item.clone())
            .or_default()
            .push(Value::Object(obj));
    }

    let items_obj: Map<String, Value> = by_item
        .into_iter()
        .map(|(k, v)| (k, Value::Array(v)))
        .collect();

    json!({
        "format_version": "1",
        "items": Value::Object(items_obj)
    })
}

fn build_v2(namespace: &str, entries: &[MappingEntryInput<'_>]) -> Value {
    // base_item -> model_id -> list of child definition objects (without "model")
    let mut grouped: BTreeMap<String, BTreeMap<String, Vec<Map<String, Value>>>> = BTreeMap::new();
    // Guarantee zero Geyser predicate conflicts: `(base_item, model_id, canonical_predicate_json)`
    let mut seen_predicates: HashSet<(String, String, String)> = HashSet::new();

    // Process primary/base items (`state_tag.is_none()`) before any state variants so base items win
    let mut ordered: Vec<&MappingEntryInput<'_>> = entries.iter().collect();
    ordered.sort_by_key(|e| e.item.state_tag.is_some());

    for e in ordered {
        // Bow/crossbow pulling, shield blocking & trident throwing states are handled by Bedrock attachable animations,
        // NOT separate Geyser item mappings (registering them causes duplicate-predicate conflicts!).
        if matches!(
            e.item.state_tag.as_deref(),
            Some("pulling_0" | "pulling_1" | "pulling_2" | "blocking" | "throwing")
        ) {
            continue;
        }
        if e.item.state_tag.is_some() && e.item.predicates.is_empty() {
            continue;
        }

        let bedrock_identifier = format!("{}:{}", namespace, e.item.bedrock_id);
        let mut bedrock_opts = Map::new();
        bedrock_opts.insert("icons".into(), json!({ "default": e.icon_key }));
        bedrock_opts.insert("allow_offhand".into(), json!(true));
        if e.is_handheld {
            bedrock_opts.insert("display_handheld".into(), json!(true));
        }
        if let Some(prot) = e.item.protection_value {
            bedrock_opts.insert("protection_value".into(), json!(prot));
        }
        if e.is_armor {
            bedrock_opts.insert("tags".into(), json!(["minecraft:is_armor"]));
        } else if e.item.kind == ItemKind::Spear {
            let tier_tag = spear_tier_tag(&e.item.base_item);
            if e.is_3d {
                bedrock_opts.insert(
                    "tags".into(),
                    json!(["minecraft:is_spear", "kaizer:custom_spear", tier_tag]),
                );
            } else {
                bedrock_opts.insert(
                    "tags".into(),
                    json!(["minecraft:is_spear", "kaizer:spear_2d", tier_tag]),
                );
            }
        }

        // Build modern Geyser V2 predicates (no deprecated `type: "legacy"` / top-level `custom_model_data`!)
        let mut preds: Vec<Value> = e.item.predicates.iter().map(predicate_to_json).collect();
        if preds.is_empty() && e.item.item_model.is_none() {
            // Translate pre-1.21.4 `models/item/*.json` overrides into modern Geyser V2 predicates
            if let Some(cmd) = e.item.custom_model_data {
                preds.push(json!({
                    "type": "range_dispatch",
                    "property": "custom_model_data",
                    "index": 0,
                    "threshold": cmd as f64,
                    "scale": 1.0
                }));
            }
            if let Some(dmg) = e.item.damage {
                preds.push(json!({
                    "type": "range_dispatch",
                    "property": "damage",
                    "normalize": false,
                    "threshold": dmg as f64,
                    "scale": 1.0
                }));
            }
            if e.item.unbreakable {
                preds.push(json!({
                    "type": "condition",
                    "property": "has_component",
                    "component": "minecraft:unbreakable"
                }));
            }
        }

        let model_id = e
            .item
            .item_model
            .clone()
            .unwrap_or_else(|| e.item.base_item.clone());

        // Canonical order-independent predicate signature to prevent Geyser duplicate-predicate warnings
        let mut pred_parts: Vec<String> = preds
            .iter()
            .map(|p| serde_json::to_string(p).unwrap_or_default())
            .collect();
        pred_parts.sort();
        let pred_sig = pred_parts.join("&&");
        if !seen_predicates.insert((e.item.base_item.clone(), model_id.clone(), pred_sig)) {
            continue;
        }

        let mut def = Map::new();
        def.insert("type".into(), json!("definition"));
        def.insert("bedrock_identifier".into(), json!(bedrock_identifier));
        if !e.item.display_name.is_empty() {
            def.insert("display_name".into(), json!(e.item.display_name));
        }
        if preds.len() == 1 {
            def.insert("predicate".into(), preds.remove(0));
        } else if preds.len() > 1 {
            def.insert("predicate".into(), Value::Array(preds));
        }
        def.insert("bedrock_options".into(), Value::Object(bedrock_opts));

        if e.strip_wearable {
            def.insert(
                "components".into(),
                json!({
                    "!minecraft:equippable": {}
                }),
            );
        } else if let ItemKind::Armor(slot) = e.item.kind {
            def.insert(
                "components".into(),
                json!({
                    "minecraft:equippable": {
                        "slot": slot.bedrock_slot_name()
                    }
                }),
            );
        } else if e.item.kind == ItemKind::Spear {
            // Geyser 2.12+ emits `minecraft:kinetic_weapon` without `minecraft:use_modifiers` unless
            // a consumable/chargeable/throwable component is present; without `use_modifiers`, Bedrock
            // ignores right-click hold on custom spears. `animation: "none"` + `speed_multiplier: 1.0`
            // enables full right-click hold & sprint-jousting with zero eating animation/sound.
            def.insert(
                "components".into(),
                json!({
                    "minecraft:consumable": {
                        "consume_seconds": 1000.0,
                        "animation": "none"
                    },
                    "minecraft:use_effects": {
                        "speed_multiplier": 1.0
                    }
                }),
            );
        }

        grouped
            .entry(e.item.base_item.clone())
            .or_default()
            .entry(model_id)
            .or_default()
            .push(def);
    }

    let mut items_obj: Map<String, Value> = Map::new();
    for (base_item, by_model) in grouped {
        let mut list: Vec<Value> = Vec::new();
        for (model_id, mut defs) in by_model {
            if defs.len() == 1 {
                let mut single = defs.remove(0);
                single.insert("model".into(), json!(model_id));
                list.push(Value::Object(single));
            } else {
                let children: Vec<Value> = defs.into_iter().map(Value::Object).collect();
                list.push(json!({
                    "type": "group",
                    "model": model_id,
                    "definitions": children
                }));
            }
        }
        items_obj.insert(base_item, Value::Array(list));
    }

    json!({
        "format_version": 2,
        "items": Value::Object(items_obj)
    })
}

fn predicate_to_json(p: &ItemPredicate) -> Value {
    match p {
        ItemPredicate::Condition {
            property,
            negated,
            index,
            component,
        } => {
            let mut m = Map::new();
            m.insert("type".into(), json!("condition"));
            m.insert("property".into(), json!(property));
            if *negated {
                m.insert("expected".into(), json!(false));
            }
            if property == "custom_model_data" {
                if let Some(i) = index {
                    m.insert("index".into(), json!(i));
                }
            }
            if property == "has_component" {
                if let Some(c) = component {
                    m.insert("component".into(), json!(c));
                }
            }
            Value::Object(m)
        }
        ItemPredicate::Match {
            property,
            value,
            index,
        } => {
            let mut m = Map::new();
            m.insert("type".into(), json!("match"));
            m.insert("property".into(), json!(property));
            m.insert("value".into(), json!(value));
            if property == "custom_model_data" {
                if let Some(i) = index {
                    m.insert("index".into(), json!(i));
                }
            }
            Value::Object(m)
        }
        ItemPredicate::RangeDispatch {
            property,
            threshold,
            scale,
            normalize,
            index,
        } => {
            let mut m = Map::new();
            m.insert("type".into(), json!("range_dispatch"));
            m.insert("property".into(), json!(property));
            m.insert("threshold".into(), json!(threshold));
            m.insert("scale".into(), json!(scale));
            if matches!(property.as_str(), "damage" | "count") {
                m.insert("normalize".into(), json!(normalize));
            }
            if property == "custom_model_data" {
                if let Some(i) = index {
                    m.insert("index".into(), json!(i));
                }
            }
            Value::Object(m)
        }
    }
}

pub fn build_report_text(
    pack_name: &str,
    items_total: usize,
    items_2d: usize,
    items_3d: usize,
    atlases: usize,
    animated_layers: usize,
    armor_count: usize,
    blocks: usize,
    font_glyphs: usize,
    sounds: usize,
    diagnostics: &[ConversionDiagnostic],
) -> String {
    let mut out = String::new();
    out.push_str(&format!("KaizerHUD Studio — J2B Conversion Report ({})\n", pack_name));
    out.push_str("================================================================\n");
    out.push_str(&format!("Items converted   : {} ({} 2D, {} 3D)\n", items_total, items_2d, items_3d));
    out.push_str(&format!("Texture atlases   : {}\n", atlases));
    out.push_str(&format!("Animated layers   : {}\n", animated_layers));
    out.push_str(&format!("Armor attachables : {}\n", armor_count));
    out.push_str(&format!("Custom blocks     : {}\n", blocks));
    out.push_str(&format!("Font glyphs       : {}\n", font_glyphs));
    out.push_str(&format!("Sound events      : {}\n", sounds));
    out.push_str(&format!("Diagnostics       : {}\n\n", diagnostics.len()));

    for d in diagnostics {
        out.push_str(&format!(
            "[{}] ({}) {}: {}\n",
            d.level.to_ascii_uppercase(),
            d.category,
            d.subject,
            d.message
        ));
    }
    out
}
