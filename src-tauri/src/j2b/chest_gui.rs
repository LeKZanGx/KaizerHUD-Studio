//! Bedrock `ui/chest_screen.json` generator for custom Java chest GUI overlays
//! and structured Emoji / Chest-GUI glyph classification.

use crate::j2b::types::sanitize_id;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChestGuiEntry {
    pub id: String,
    pub name: String,
    /// Unicode character or title marker matched against `$container_title`
    pub symbol: String,
    /// Hex codepoint label (e.g. `U+E100`) if derived from a font glyph
    #[serde(default)]
    pub hex: String,
    /// Container slot count: `9`, `18`, `27` (small_chest) or `36`, `45`, `54` (large_chest)
    #[serde(default = "default_slots")]
    pub slots: u32,
    #[serde(default)]
    pub offset_x: i32,
    #[serde(default)]
    pub offset_y: i32,
    #[serde(default)]
    pub width: u32,
    #[serde(default)]
    pub height: u32,
    #[serde(default = "default_layer")]
    pub layer: i32,
    #[serde(default = "default_alpha")]
    pub alpha: f32,
    /// Strip this symbol from the visible chest title label so Bedrock doesn't show a stray box
    #[serde(default = "default_true")]
    pub strip_from_title: bool,
    /// `data:image/png;base64,...` PNG image payload
    pub image_data_url: String,
}

fn default_slots() -> u32 {
    54
}
fn default_layer() -> i32 {
    12
}
fn default_alpha() -> f32 {
    1.0
}
fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GlyphUiEntry {
    pub codepoint: u32,
    pub hex: String,
    pub ch: String,
    pub sheet: String,
    pub name: String,
    pub source_font: String,
    pub width: u32,
    pub height: u32,
    pub provider_height: i32,
    pub provider_ascent: i32,
    /// Exact horizontal shift (in Java GUI px) parsed from plugin menu YAML (`:offset_N:`, `<shift:N>`, or space font chars)
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub config_shift_x: Option<i32>,
    /// Exact container slot count (`5/9/18/27/36/45/54`) parsed from plugin menu YAML (`size:` / `rows:`)
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub config_slots: Option<u32>,
    /// Source YAML path where menu config metadata was matched
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub config_source: Option<String>,
    pub is_gui_candidate: bool,
    pub include_as_emoji: bool,
    pub data_url: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GlyphSheetPreview {
    pub path: String,
    pub page_hex: String,
    pub glyph_count: usize,
    pub data_url: String,
}

/// Build a complete, clean Bedrock `ui/chest_screen.json` (`namespace: "chest"`)
/// containing all configured `small_chest` (9/18/27) and `large_chest` (36/45/54) custom overlays.
pub fn build_chest_screen_json(entries: &[ChestGuiEntry]) -> (Value, Vec<(String, Vec<u8>)>) {
    use base64::Engine;

    let mut root = Map::new();
    root.insert("namespace".into(), json!("chest"));

    let mut small_refs: Vec<Value> = Vec::new();
    let mut large_refs: Vec<Value> = Vec::new();
    let mut strip_symbols: Vec<String> = Vec::new();
    let mut textures: Vec<(String, Vec<u8>)> = Vec::new();
    let mut seen_ids = std::collections::HashSet::new();

    for (idx, entry) in entries.iter().enumerate() {
        if entry.symbol.is_empty() {
            continue;
        }
        let mut ctrl_id = format!("kz_gui_{}", sanitize_id(&entry.id));
        if !seen_ids.insert(ctrl_id.clone()) {
            ctrl_id = format!("{}_{}", ctrl_id, idx);
            seen_ids.insert(ctrl_id.clone());
        }

        let tex_rel = format!("textures/zgui/chest_gui/{}", ctrl_id);
        let b64 = entry
            .image_data_url
            .split_once(',')
            .map(|(_, b)| b)
            .unwrap_or(&entry.image_data_url);
        if let Ok(bytes) = base64::engine::general_purpose::STANDARD.decode(b64.trim()) {
            textures.push((format!("{}.png", tex_rel), bytes));
        }

        let sym_escaped = escape_molang_single(&entry.symbol);
        let size_val = if entry.width > 0 && entry.height > 0 {
            json!([entry.width, entry.height])
        } else {
            json!(["100%", "100%"])
        };

        root.insert(
            ctrl_id.clone(),
            json!({
                "type": "image",
                "texture": tex_rel,
                "offset": [entry.offset_x, entry.offset_y],
                "size": size_val,
                "layer": entry.layer,
                "alpha": ((entry.alpha as f64) * 100.0).round() / 100.0,
                "$atext": "$container_title",
                "visible": format!("(not ($atext - '{}' = $atext))", sym_escaped)
            }),
        );

        let ref_entry = json!({ format!("{}@chest.{}", ctrl_id, ctrl_id): {} });
        if entry.slots <= 27 {
            small_refs.push(ref_entry);
        } else {
            large_refs.push(ref_entry);
        }

        if entry.strip_from_title && !strip_symbols.contains(&entry.symbol) {
            strip_symbols.push(entry.symbol.clone());
        }
    }

    // Build chest_label text expression stripping row markers + configured GUI symbols
    let mut title_expr = String::from("($chest_title - '§z§1§r' - '§z§2§r' - '§z§3§r' - '§z§4§r' - '§z§5§r' - '§z§6§r'");
    for sym in &strip_symbols {
        title_expr.push_str(&format!(" - '{}'", escape_molang_single(sym)));
    }
    title_expr.push(')');

    root.insert(
        "chest_label".into(),
        json!({
            "type": "label",
            "offset": [7, -1],
            "anchor_from": "top_left",
            "anchor_to": "top_left",
            "$chest_title": "$container_title",
            "text": title_expr,
            "size": ["90%", "default"],
            "color": "$title_text_color",
            "layer": 2
        }),
    );

    root.insert(
        "chest_grid_item@common.container_item".into(),
        json!({ "$item_collection_name": "container_items" }),
    );

    root.insert(
        "small_chest_grid".into(),
        json!({
            "type": "grid",
            "$size": [162, 54],
            "$chest_title": "$container_title",
            "anchor_from": "top_left",
            "anchor_to": "top_left",
            "$grid_dimensions": [9, 3],
            "variables": [
                {
                    "requires": "(not (($chest_title - '§z§2§r') = $chest_title))",
                    "$grid_dimensions": [9, 2],
                    "$size": [162, 36]
                },
                {
                    "requires": "(not (($chest_title - '§z§1§r') = $chest_title))",
                    "$grid_dimensions": [9, 1],
                    "$size": [162, 18]
                }
            ],
            "size": "$size",
            "grid_dimensions": "$grid_dimensions",
            "grid_item_template": "chest.chest_grid_item",
            "collection_name": "container_items"
        }),
    );

    root.insert(
        "large_chest_grid".into(),
        json!({
            "type": "grid",
            "$offset": [7, 10],
            "$size": [162, 108],
            "$chest_title": "$container_title",
            "anchor_from": "top_left",
            "anchor_to": "top_left",
            "$grid_dimensions": [9, 6],
            "variables": [
                {
                    "requires": "(not (($chest_title - '§z§5§r') = $chest_title))",
                    "$grid_dimensions": [9, 5],
                    "$size": [162, 90]
                },
                {
                    "requires": "(not (($chest_title - '§z§4§r') = $chest_title))",
                    "$grid_dimensions": [9, 4],
                    "$size": [162, 72]
                }
            ],
            "offset": "$offset",
            "size": "$size",
            "grid_dimensions": "$grid_dimensions",
            "grid_item_template": "chest.chest_grid_item",
            "collection_name": "container_items"
        }),
    );

    root.insert(
        "small_chest_panel_top_half".into(),
        json!({
            "type": "panel",
            "$size": ["100%", "50%"],
            "$chest_title": "$container_title",
            "variables": [
                {
                    "requires": "(not (($chest_title - '§z§2§r') = $chest_title))",
                    "$size": ["100%", 54]
                },
                {
                    "requires": "(not (($chest_title - '§z§1§r') = $chest_title))",
                    "$size": ["100%", 36]
                }
            ],
            "size": "$size",
            "offset": [0, 12],
            "anchor_to": "top_left",
            "anchor_from": "top_left",
            "controls": [
                { "chest_label@chest.chest_label": {} },
                { "small_chest_grid@chest.small_chest_grid": { "offset": [7, 9] } }
            ]
        }),
    );

    root.insert(
        "large_chest_panel_top_half".into(),
        json!({
            "type": "panel",
            "$size": ["100%", 132],
            "$chest_title": "$container_title",
            "variables": [
                {
                    "requires": "(not (($chest_title - '§z§5§r') = $chest_title))",
                    "$size": ["100%", 114]
                },
                {
                    "requires": "(not (($chest_title - '§z§4§r') = $chest_title))",
                    "$size": ["100%", 96]
                }
            ],
            "offset": [0, 12],
            "anchor_to": "top_left",
            "anchor_from": "top_left",
            "size": "$size",
            "controls": [
                { "chest_label@chest.chest_label": {} },
                { "large_chest_grid@chest.large_chest_grid": {} }
            ]
        }),
    );

    let mut small_controls = vec![
        json!({ "container_gamepad_helpers@common.container_gamepad_helpers": {} }),
        json!({ "flying_item_renderer@common.flying_item_renderer": { "layer": 14 } }),
        json!({ "selected_item_details_factory@common.selected_item_details_factory": {} }),
        json!({ "item_lock_notification_factory@common.item_lock_notification_factory": {} }),
    ];
    small_controls.extend(small_refs);
    small_controls.push(json!({
        "root_panel@common.root_panel": {
            "layer": 1,
            "$size": [176, 166],
            "$chest_title": "$container_title",
            "variables": [
                {
                    "requires": "(not (($chest_title - '§z§2§r') = $chest_title))",
                    "$size": [176, 149]
                },
                {
                    "requires": "(not (($chest_title - '§z§1§r') = $chest_title))",
                    "$size": [176, 132]
                }
            ],
            "size": "$size",
            "controls": [
                { "common_panel@common.common_panel": {} },
                {
                    "chest_panel": {
                        "type": "panel",
                        "layer": 5,
                        "controls": [
                            { "small_chest_panel_top_half@chest.small_chest_panel_top_half": {} },
                            { "inventory_panel_bottom_half_with_label@common.inventory_panel_bottom_half_with_label": {} },
                            { "hotbar_grid@common.hotbar_grid_template": {} },
                            { "inventory_take_progress_icon_button@common.inventory_take_progress_icon_button": {} }
                        ]
                    }
                },
                { "inventory_selected_icon_button@common.inventory_selected_icon_button": {} },
                { "gamepad_cursor@common.gamepad_cursor_button": {} }
            ]
        }
    }));

    root.insert(
        "small_chest_panel".into(),
        json!({ "type": "panel", "controls": small_controls }),
    );

    root.insert(
        "selected_item_details@common.selected_item_details".into(),
        json!({ "offset": [0, 0] }),
    );

    let mut large_controls = vec![
        json!({ "container_gamepad_helpers@common.container_gamepad_helpers": {} }),
        json!({ "flying_item_renderer@common.flying_item_renderer": { "layer": 11 } }),
        json!({ "selected_item_details_factory@common.selected_item_details_factory": { "control_name": "@chest.selected_item_details" } }),
        json!({ "item_lock_notification_factory@common.item_lock_notification_factory": { "control_name": "@common.item_lock_notification" } }),
    ];
    large_controls.extend(large_refs);
    large_controls.push(json!({
        "root_panel@common.root_panel": {
            "$size": [176, 220],
            "$chest_title": "$container_title",
            "variables": [
                {
                    "requires": "(not (($chest_title - '§z§5§r') = $chest_title))",
                    "$size": [176, 203]
                },
                {
                    "requires": "(not (($chest_title - '§z§4§r') = $chest_title))",
                    "$size": [176, 186]
                }
            ],
            "size": "$size",
            "layer": 1,
            "controls": [
                { "common_panel@common.common_panel": {} },
                {
                    "chest_panel": {
                        "type": "panel",
                        "layer": 5,
                        "controls": [
                            { "large_chest_panel_top_half@chest.large_chest_panel_top_half": {} },
                            { "inventory_panel_bottom_half_with_label@common.inventory_panel_bottom_half_with_label": {} },
                            { "hotbar_grid@common.hotbar_grid_template": {} },
                            { "inventory_take_progress_icon_button@common.inventory_take_progress_icon_button": {} }
                        ]
                    }
                },
                { "inventory_selected_icon_button@common.inventory_selected_icon_button": {} },
                { "gamepad_cursor@common.gamepad_cursor_button": {} }
            ]
        }
    }));

    root.insert(
        "large_chest_panel".into(),
        json!({ "type": "panel", "controls": large_controls }),
    );

    root.insert("ender_chest_panel@chest.small_chest_panel".into(), json!({}));
    root.insert("shulker_box_panel@chest.small_chest_panel".into(), json!({}));
    root.insert("barrel_panel@chest.small_chest_panel".into(), json!({}));

    root.insert(
        "small_chest_screen@common.inventory_screen_common".into(),
        json!({
            "$close_on_player_hurt|default": true,
            "close_on_player_hurt": "$close_on_player_hurt",
            "variables": [
                { "requires": "$desktop_screen", "$screen_content": "chest.small_chest_panel", "$screen_bg_content": "common.screen_background" },
                { "requires": "$pocket_screen", "$screen_content": "pocket_containers.small_chest_panel" }
            ]
        }),
    );
    root.insert(
        "large_chest_screen@common.inventory_screen_common".into(),
        json!({
            "$close_on_player_hurt|default": true,
            "close_on_player_hurt": "$close_on_player_hurt",
            "variables": [
                { "requires": "$desktop_screen", "$screen_content": "chest.large_chest_panel", "$screen_bg_content": "common.screen_background" },
                { "requires": "$pocket_screen", "$screen_content": "pocket_containers.large_chest_panel" }
            ]
        }),
    );
    root.insert(
        "ender_chest_screen@common.inventory_screen_common".into(),
        json!({
            "$close_on_player_hurt|default": true,
            "close_on_player_hurt": "$close_on_player_hurt",
            "variables": [
                { "requires": "$desktop_screen", "$screen_content": "chest.ender_chest_panel", "$screen_bg_content": "common.screen_background" },
                { "requires": "$pocket_screen", "$screen_content": "pocket_containers.ender_chest_panel" }
            ]
        }),
    );
    root.insert(
        "shulker_box_screen@chest.small_chest_screen".into(),
        json!({
            "$close_on_player_hurt": true,
            "variables": [
                { "requires": "$desktop_screen", "$screen_content": "chest.shulker_box_panel", "$screen_bg_content": "common.screen_background" },
                { "requires": "$pocket_screen", "$screen_content": "pocket_containers.shulker_box_panel" }
            ]
        }),
    );
    root.insert(
        "barrel_screen@chest.small_chest_screen".into(),
        json!({
            "$close_on_player_hurt": true,
            "variables": [
                { "requires": "$desktop_screen", "$screen_content": "chest.barrel_panel", "$screen_bg_content": "common.screen_background" },
                { "requires": "$pocket_screen", "$screen_content": "pocket_containers.barrel_panel" }
            ]
        }),
    );

    (Value::Object(root), textures)
}

fn escape_molang_single(s: &str) -> String {
    s.replace('\\', "\\\\").replace('\'', "\\'")
}

/* ══════════════════════ Plugin Menu & Space-Font Config Position Extractor ══════════════════════ */

#[derive(Debug, Clone, Default)]
pub struct GuiConfigHint {
    pub shift_x: Option<i32>,
    pub slots: Option<u32>,
    pub source_file: String,
    pub y_override: Option<i32>,
    pub height_override: Option<i32>,
}

/// Extract `char -> advance_px` from every `"type": "space"` font provider across all `assets/*/font/*.json`.
pub fn extract_space_advances(vfs: &crate::j2b::vfs::PackVfs) -> std::collections::HashMap<char, i32> {
    let mut map = std::collections::HashMap::new();
    let mut seen_rel = std::collections::HashSet::new();
    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !low.ends_with(".json") || !low.contains("/font/") {
            continue;
        }
        let rel = low.find("assets/").map(|i| &low[i..]).unwrap_or(&low);
        if !seen_rel.insert(rel.to_string()) {
            continue;
        }
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        // Fast skip: don't JSON-parse huge bitmap-only font files that have no `"space"` provider!
        if !raw.contains("\"space\"") {
            continue;
        }
        let Ok(val) = serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')) else {
            continue;
        };
        let Some(providers) = val.get("providers").and_then(|v| v.as_array()) else {
            continue;
        };
        for prov in providers {
            if prov.get("type").and_then(|v| v.as_str()) != Some("space") {
                continue;
            }
            if let Some(adv) = prov.get("advances").and_then(|v| v.as_object()) {
                for (k, v) in adv {
                    if let (Some(ch), Some(px)) = (k.chars().next(), v.as_f64()) {
                        if k.chars().count() == 1 {
                            map.insert(ch, px.round() as i32);
                        }
                    }
                }
            }
        }
    }
    map
}

/// Scan plugin config YAML files (ItemsAdder, Nexo, Oraxen, CraftEngine, DeluxeMenus, Jobs, AuraSkills, BattlePass, etc.)
/// to extract exact Java chest menu position metadata (`shift_x`, `slots`/`rows`, `y_position`, `scale_ratio`)
/// matched to each glyph codepoint!
pub fn extract_gui_config_hints(
    yaml_sources: &[(String, String)],
    glyphs: &std::collections::BTreeMap<u32, crate::j2b::assets::ExtractedGlyph>,
    space_advances: &std::collections::HashMap<char, i32>,
) -> std::collections::HashMap<u32, GuiConfigHint> {
    use std::collections::HashMap;

    let mut hints: HashMap<u32, GuiConfigHint> = HashMap::new();
    // Map plugin glyph alias names (e.g. `jobs_menu`, `myns:jobs_menu`) -> codepoint
    let mut alias_to_cp: HashMap<String, u32> = HashMap::new();
    // Reverse map from glyph filename stem (lowercase) -> codepoint (for matching ItemsAdder `path:` / Nexo `texture:`)
    let mut stem_to_cp: HashMap<String, u32> = HashMap::new();
    for (&cp, g) in glyphs {
        let stem = g.name.to_ascii_lowercase();
        stem_to_cp.entry(stem.clone()).or_insert(cp);
        alias_to_cp.entry(stem).or_insert(cp);
    }

    // Pre-parse each relevant YAML at most ONCE (instead of parsing every YAML twice across Pass 1 & Pass 2)
    let mut parsed_docs: Vec<(&str, serde_yaml::Value, bool)> = Vec::new();
    for (path, raw) in yaml_sources {
        let looks_font = raw.contains("font_images")
            || raw.contains("images:")
            || (raw.contains("texture:") && (raw.contains("ascent:") || raw.contains("char:")));
        let looks_menu = raw.contains("title")
            || raw.contains("rows:")
            || raw.contains("size:")
            || raw.contains("slots:")
            || raw.contains("inventory_type")
            || raw.contains("inventory-type");
        if !looks_font && !looks_menu {
            continue;
        }
        if let Ok(doc) = serde_yaml::from_str::<serde_yaml::Value>(raw) {
            parsed_docs.push((path.as_str(), doc, looks_menu));
        }
    }

    // Pass 1: Parse font-image / glyph definition YAMLs (ItemsAdder `font_images:`, Nexo/Oraxen `glyphs:`, CraftEngine `images:`)
    for (path, doc, _) in &parsed_docs {
        let Some(root) = doc.as_mapping() else {
            continue;
        };

        // ItemsAdder `font_images:`
        if let Some(fi_map) = root
            .get(serde_yaml::Value::String("font_images".into()))
            .and_then(|v| v.as_mapping())
        {
            let ns = root
                .get(serde_yaml::Value::String("info".into()))
                .and_then(|v| v.as_mapping())
                .and_then(|m| m.get(serde_yaml::Value::String("namespace".into())))
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_ascii_lowercase();

            for (k, v) in fi_map {
                let Some(name) = k.as_str() else { continue };
                let Some(obj) = v.as_mapping() else { continue };
                let sym_cp = obj
                    .get(serde_yaml::Value::String("symbol".into()))
                    .and_then(|s| s.as_str())
                    .and_then(|s| s.chars().next())
                    .map(|c| c as u32);
                let path_stem = obj
                    .get(serde_yaml::Value::String("path".into()))
                    .and_then(|s| s.as_str())
                    .map(|s| {
                        s.rsplit(['/', ':'])
                            .next()
                            .unwrap_or(s)
                            .strip_suffix(".png")
                            .unwrap_or(s)
                            .to_ascii_lowercase()
                    });
                let cp_opt = sym_cp
                    .filter(|cp| glyphs.contains_key(cp))
                    .or_else(|| path_stem.as_deref().and_then(|st| stem_to_cp.get(st).copied()));

                if let Some(cp) = cp_opt {
                    let low_name = name.to_ascii_lowercase();
                    alias_to_cp.insert(low_name.clone(), cp);
                    if !ns.is_empty() {
                        alias_to_cp.insert(format!("{}:{}", ns, low_name), cp);
                    }
                    let y_pos = obj
                        .get(serde_yaml::Value::String("y_position".into()))
                        .and_then(|n| n.as_i64())
                        .map(|n| n as i32);
                    let scale = obj
                        .get(serde_yaml::Value::String("scale_ratio".into()))
                        .and_then(|n| n.as_i64())
                        .map(|n| n as i32);
                    if y_pos.is_some() || scale.is_some() {
                        let e = hints.entry(cp).or_insert_with(|| GuiConfigHint {
                            source_file: (*path).to_string(),
                            ..Default::default()
                        });
                        if e.y_override.is_none() {
                            e.y_override = y_pos;
                        }
                        if e.height_override.is_none() {
                            e.height_override = scale;
                        }
                    }
                }
            }
        }

        // Nexo / Oraxen glyph definitions (top-level entries containing `texture:` + `ascent:` / `char:`)
        for (k, v) in root {
            let Some(name) = k.as_str() else { continue };
            let Some(obj) = v.as_mapping() else { continue };
            let tex = obj
                .get(serde_yaml::Value::String("texture".into()))
                .and_then(|s| s.as_str());
            if tex.is_none() {
                continue;
            }
            let ch_cp = obj
                .get(serde_yaml::Value::String("char".into()))
                .and_then(|s| s.as_str())
                .and_then(|s| s.chars().next())
                .map(|c| c as u32);
            let stem = tex
                .unwrap_or("")
                .rsplit(['/', ':'])
                .next()
                .unwrap_or("")
                .strip_suffix(".png")
                .unwrap_or("")
                .to_ascii_lowercase();
            let cp_opt = ch_cp
                .filter(|cp| glyphs.contains_key(cp))
                .or_else(|| stem_to_cp.get(&stem).copied());
            if let Some(cp) = cp_opt {
                alias_to_cp.insert(name.to_ascii_lowercase(), cp);
            }
        }

        // CraftEngine `images:` map (`ns:id: { file, char, ascent, height }`)
        if let Some(img_map) = root
            .get(serde_yaml::Value::String("images".into()))
            .and_then(|v| v.as_mapping())
        {
            for (k, v) in img_map {
                let Some(full_id) = k.as_str() else { continue };
                let Some(obj) = v.as_mapping() else { continue };
                let ch_cp = obj
                    .get(serde_yaml::Value::String("char".into()))
                    .and_then(|s| s.as_str())
                    .and_then(|s| s.chars().next())
                    .map(|c| c as u32);
                let file_stem = obj
                    .get(serde_yaml::Value::String("file".into()))
                    .and_then(|s| s.as_str())
                    .map(|s| {
                        s.rsplit(['/', ':'])
                            .next()
                            .unwrap_or(s)
                            .strip_suffix(".png")
                            .unwrap_or(s)
                            .to_ascii_lowercase()
                    });
                let cp_opt = ch_cp
                    .filter(|cp| glyphs.contains_key(cp))
                    .or_else(|| file_stem.as_deref().and_then(|st| stem_to_cp.get(st).copied()));
                if let Some(cp) = cp_opt {
                    alias_to_cp.insert(full_id.to_ascii_lowercase(), cp);
                    if let Some((_, short)) = full_id.split_once(':') {
                        alias_to_cp.insert(short.to_ascii_lowercase(), cp);
                    }
                }
            }
        }
    }

    // Pass 2: Scan relevant parsed YAML docs as potential menu configs (DeluxeMenus, Jobs, AuraSkills, BattlePass, Quests, Shops, etc.)
    for (path, doc, looks_menu) in &parsed_docs {
        if *looks_menu {
            walk_menu_yaml(path, doc, glyphs, &alias_to_cp, space_advances, &mut hints);
        }
    }

    hints
}

fn walk_menu_yaml(
    path: &str,
    node: &serde_yaml::Value,
    glyphs: &std::collections::BTreeMap<u32, crate::j2b::assets::ExtractedGlyph>,
    alias_to_cp: &std::collections::HashMap<String, u32>,
    space_advances: &std::collections::HashMap<char, i32>,
    hints: &mut std::collections::HashMap<u32, GuiConfigHint>,
) {
    let Some(map) = node.as_mapping() else {
        if let Some(seq) = node.as_sequence() {
            for item in seq {
                walk_menu_yaml(path, item, glyphs, alias_to_cp, space_advances, hints);
            }
        }
        return;
    };

    // Detect menu title & container size/rows in this YAML mapping block
    let slots = detect_slots_from_mapping(map);
    let mut title_str = [
        "menu_title",
        "title",
        "gui-title",
        "gui_title",
        "inventory-title",
        "inventory_title",
    ]
    .iter()
    .find_map(|&k| {
        map.get(serde_yaml::Value::String(k.into()))
            .and_then(|v| v.as_str())
    });
    if title_str.is_none() && slots.is_some() {
        title_str = map
            .get(serde_yaml::Value::String("name".into()))
            .and_then(|v| v.as_str());
    }

    if let Some(title) = title_str {
        for (cp, shift_opt) in parse_title_glyph_shifts(title, glyphs, alias_to_cp, space_advances) {
            // If this block explicitly declares menu rows/size and no shift token preceded the glyph, shift is 0
            let eff_shift = shift_opt.or_else(|| if slots.is_some() { Some(0) } else { None });
            if eff_shift.is_none() && slots.is_none() {
                continue;
            }
            let entry = hints.entry(cp).or_insert_with(|| GuiConfigHint {
                source_file: path.to_string(),
                ..Default::default()
            });
            if entry.shift_x.is_none() && eff_shift.is_some() {
                entry.shift_x = eff_shift;
                entry.source_file = path.to_string();
            }
            if entry.slots.is_none() && slots.is_some() {
                entry.slots = slots;
                entry.source_file = path.to_string();
            }
        }
    }

    for (_, v) in map {
        if v.is_mapping() || v.is_sequence() {
            walk_menu_yaml(path, v, glyphs, alias_to_cp, space_advances, hints);
        }
    }
}

fn detect_slots_from_mapping(map: &serde_yaml::Mapping) -> Option<u32> {
    if let Some(inv_ty) = map
        .get(serde_yaml::Value::String("inventory_type".into()))
        .or_else(|| map.get(serde_yaml::Value::String("inventory-type".into())))
        .or_else(|| map.get(serde_yaml::Value::String("type".into())))
        .and_then(|v| v.as_str())
    {
        if inv_ty.eq_ignore_ascii_case("HOPPER") {
            return Some(5);
        }
    }
    for key in ["size", "slots", "gui-size", "gui_size", "inventory-size", "inventory_size"] {
        if let Some(sz) = map
            .get(serde_yaml::Value::String(key.into()))
            .and_then(|v| v.as_u64())
        {
            let s = sz as u32;
            if matches!(s, 5 | 9 | 18 | 27 | 36 | 45 | 54) {
                return Some(s);
            }
        }
    }
    for key in ["rows", "chest-rows", "chest_rows", "lines"] {
        if let Some(rows) = map
            .get(serde_yaml::Value::String(key.into()))
            .and_then(|v| v.as_u64())
        {
            let r = rows as u32;
            if (1..=6).contains(&r) {
                return Some(r * 9);
            }
        }
    }
    None
}

/// Parse a Java menu title string and find `(codepoint, Option<shift_x>)` for every GUI glyph referenced inside it.
/// Supports:
/// - Raw Unicode chars (`\uF808\uE035`, with space font advances)
/// - ItemsAdder `:offset_-16::jobs_menu:` & `:myns:jobs_menu:`
/// - PlaceholderAPI `%img_offset_-16%%img_jobs_menu%`, `%nexo_shift_-16%%nexo_jobs_menu%`, `%oraxen_shift_-16%%oraxen_jobs_menu%`
/// - Nexo/Oraxen/MiniMessage `<shift:-16><glyph:jobs_menu>` & `<image:ns:jobs_menu>`
pub fn parse_title_glyph_shifts(
    title: &str,
    glyphs: &std::collections::BTreeMap<u32, crate::j2b::assets::ExtractedGlyph>,
    alias_to_cp: &std::collections::HashMap<String, u32>,
    space_advances: &std::collections::HashMap<char, i32>,
) -> Vec<(u32, Option<i32>)> {
    let mut results = Vec::new();
    let mut acc_shift: i32 = 0;
    let mut saw_shift = false;
    let chars: Vec<char> = title.chars().collect();
    let mut i = 0;

    while i < chars.len() {
        let c = chars[i];
        // Skip legacy color codes (`&f`, `§r`, `&#RRGGBB`)
        if (c == '&' || c == '§') && i + 1 < chars.len() {
            if chars[i + 1] == '#' && i + 7 < chars.len() {
                i += 8;
            } else {
                i += 2;
            }
            continue;
        }
        // MiniMessage tags: `<shift:-16>`, `<glyph:name>`, `<image:ns:name>`, `<white>`, etc.
        if c == '<' {
            if let Some(end_rel) = chars[i + 1..].iter().position(|&x| x == '>') {
                let tag: String = chars[i + 1..i + 1 + end_rel].iter().collect();
                let low = tag.to_ascii_lowercase();
                if let Some(num_s) = low.strip_prefix("shift:") {
                    if let Ok(n) = num_s.trim().parse::<i32>() {
                        acc_shift += n;
                        saw_shift = true;
                    }
                } else if let Some(name) = low
                    .strip_prefix("glyph:")
                    .or_else(|| low.strip_prefix("image:"))
                {
                    if let Some(&cp) = alias_to_cp.get(name.trim()) {
                        results.push((cp, if saw_shift { Some(acc_shift) } else { None }));
                    }
                }
                i += end_rel + 2;
                continue;
            }
        }
        // PlaceholderAPI tokens: `%img_offset_-16%`, `%img_jobs_menu%`, `%nexo_shift_-16%`, `%oraxen_jobs_menu%`
        if c == '%' {
            if let Some(end_rel) = chars[i + 1..].iter().position(|&x| x == '%') {
                let token: String = chars[i + 1..i + 1 + end_rel].iter().collect();
                let low = token.to_ascii_lowercase();
                if let Some(rest) = low
                    .strip_prefix("img_offset_")
                    .or_else(|| low.strip_prefix("nexo_shift_"))
                    .or_else(|| low.strip_prefix("oraxen_shift_"))
                    .or_else(|| low.strip_prefix("shift_"))
                {
                    if let Ok(n) = rest.trim().parse::<i32>() {
                        acc_shift += n;
                        saw_shift = true;
                    }
                    i += end_rel + 2;
                    continue;
                }
                if let Some(rest) = low
                    .strip_prefix("img_")
                    .or_else(|| low.strip_prefix("nexo_"))
                    .or_else(|| low.strip_prefix("oraxen_"))
                    .or_else(|| low.strip_prefix("glyph_"))
                {
                    if let Some(&cp) = alias_to_cp.get(rest.trim()) {
                        results.push((cp, if saw_shift { Some(acc_shift) } else { None }));
                        i += end_rel + 2;
                        continue;
                    }
                }
            }
        }
        // ItemsAdder placeholders: `:offset_-16:`, `:jobs_menu:`, `:myns:jobs_menu:`
        if c == ':' {
            if let Some(end_rel) = chars[i + 1..].iter().position(|&x| x == ':') {
                let token: String = chars[i + 1..i + 1 + end_rel].iter().collect();
                let low = token.to_ascii_lowercase();
                if let Some(num_s) = low.strip_prefix("offset_") {
                    if let Ok(n) = num_s.trim().parse::<i32>() {
                        acc_shift += n;
                        saw_shift = true;
                    }
                    i += end_rel + 2;
                    continue;
                }
                if let Some(&cp) = alias_to_cp.get(low.as_str()) {
                    results.push((cp, if saw_shift { Some(acc_shift) } else { None }));
                    i += end_rel + 2;
                    continue;
                }
                // Check namespaced `:myns:jobs_menu:`
                let after_first = i + 1 + end_rel + 1;
                if after_first < chars.len() && !token.contains(' ') {
                    if let Some(end2) = chars[after_first..].iter().position(|&x| x == ':') {
                        let tok2: String = chars[after_first..after_first + end2].iter().collect();
                        let combined = format!("{}:{}", low, tok2.to_ascii_lowercase());
                        if let Some(&cp) = alias_to_cp.get(combined.as_str()) {
                            results.push((cp, if saw_shift { Some(acc_shift) } else { None }));
                            i = after_first + end2 + 1;
                            continue;
                        }
                    }
                }
            }
        }
        // Raw space-font negative/positive offset character
        if let Some(&adv) = space_advances.get(&c) {
            acc_shift += adv;
            saw_shift = true;
            i += 1;
            continue;
        }
        // Raw BMP Unicode glyph character
        let cp = c as u32;
        if glyphs.contains_key(&cp) {
            results.push((cp, if saw_shift { Some(acc_shift) } else { None }));
        }
        i += 1;
    }

    results
}
