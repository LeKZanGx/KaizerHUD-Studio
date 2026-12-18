//! KaizerHUD Studio — Java-to-Bedrock (J2B) Resource Pack Converter (Pure Rust, Offline-First).
//!
//! Pipeline:
//! 1. `j2b_scan_sources`: Load one or more Java packs/plugin folders into `PackVfs`, discover items/armor/blocks/fonts/sounds.
//! 2. `j2b_convert`: Compile Bedrock 1.21.0 geometries, per-model edge-extruded texture sheets, attachables,
//!    shared MoLang animations, animated render controllers, armor/elytra, blocks, 16x16 font glyph sheets,
//!    sounds, lang overrides, and Geyser V2/V1 mappings.
//! 3. `j2b_get_preview_models`: Stream resolved 3D model payloads (with base64 frame-0 PNGs) to the WebGL FBO
//!    batch icon renderer & interactive 3D orbit preview in `ui/j2b.html`.
//! 4. `j2b_submit_icons` / `j2b_override_item`: Store rendered or user-replaced PNG icons & per-item tweaks.
//! 5. `j2b_inspect_item`: Return generated mapping/geometry/attachable JSON for any item.
//! 6. `j2b_export_zip`: Package the final `.mcpack` + `custom_mappings/` into a ready-to-drop Geyser server `.zip`.

pub mod assets;
pub mod atlas;
pub mod attachable;
pub mod bbmodel;
pub mod bedrock_hex;
pub mod chest_gui;
pub mod geometry;
pub mod mappings;
pub mod model;
pub mod pack;
pub mod parsers;
pub mod tooltip;
pub mod types;
pub mod vfs;

use crate::j2b::assets::{
    collect_lang_overrides, compile_glyph_sheets, convert_blocks, convert_sounds,
    extract_font_glyphs, ExtractedGlyph,
};
use crate::j2b::atlas::{
    bake_2d_animated_frames, build_atlases, encode_rgba_png, png_dimensions_fast, slice_frame0_png,
};
use crate::j2b::attachable::{
    build_2d_spear_attachable, build_2d_spear_pack_files, build_animated_elytra_attachable,
    build_armor_player_attachable, build_elytra_attachable, build_elytra_slot_ui_json,
    build_item_attachable, build_player_animation_controllers,
    build_player_first_person_animations, build_vanilla_elytra_override, find_armor_layer,
    AttachableSpec, DisplayAnimationRegistry, ElytraOverrideEntry, RenderControllerRegistry,
    StateVariantSpec,
};
use crate::j2b::bedrock_hex::inject_bedrock_hex;
use crate::j2b::chest_gui::{
    build_chest_screen_json, extract_gui_config_hints, extract_space_advances, ChestGuiEntry,
    GlyphSheetPreview, GlyphUiEntry, GuiConfigHint,
};
use crate::j2b::geometry::{
    build_2d_flat_geometry_sized, build_3d_elytra_geometry, build_3d_geometry,
};
use crate::j2b::mappings::{build_item_mappings, build_report_text, MappingEntryInput};
use crate::j2b::model::{parse_animation_meta, resolve_item_model};
use crate::j2b::pack::{
    build_manifest, build_server_bundle_zip, deduplicate_icon_textures,
    inject_kaizer_display_entity_assets, merge_bedrock_packs_to_file, merge_existing_bedrock_pack,
    shorten_pack_paths, zip_entries,
};
use crate::j2b::parsers::{discover_all, DiscoveryOutput};
use crate::j2b::types::{
    sanitize_id, split_ns, ConversionDiagnostic, ConvertOptions, ConvertSummary,
    DiscoveredItem, ItemKind, ItemUiRow, PreviewModelPayload, PreviewTexAnim, ResolvedModel,
    ScanResult, ScanStats,
};
use crate::j2b::vfs::{is_back_cosmetic, is_skipped_model_ref, PackVfs, VanillaAssets};
use base64::Engine;
use indexmap::IndexMap;
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashMap};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use tauri::{Emitter, State};
use tauri_plugin_dialog::DialogExt;

struct ActiveSession {
    _source_paths: Vec<String>,
    vfs: PackVfs,
    discovery: DiscoveryOutput,
    resolved_models: HashMap<String, ResolvedModel>,
    /// Per-item `icon_key` -> raw PNG bytes (from WebGL FBO renderer or manual user override)
    rendered_icons: HashMap<String, Vec<u8>>,
    /// Per-item user overrides (handheld, display_name, hide_fp)
    item_tweaks: HashMap<String, ItemTweak>,
    /// Extracted & user-editable BMP bitmap font glyphs (Emojis & GUI glyph candidates)
    glyphs: BTreeMap<u32, ExtractedGlyph>,
    /// Space-font advance table (`char -> advance_px`) from `assets/*/font/*.json`
    space_advances: HashMap<char, i32>,
    /// Extra plugin YAML files loaded via `+ Menu Configs` (kept so multiple folders cross-reference aliases)
    extra_yaml_sources: Vec<(String, String)>,
    /// Extracted plugin menu position hints (`codepoint -> shift_x / slots / source`)
    gui_config_hints: HashMap<u32, GuiConfigHint>,
    /// User-configured Bedrock `chest_screen.json` GUI overlays
    chest_guis: Vec<ChestGuiEntry>,
    /// Java font-art item tooltips rebuilt for Bedrock (`ui/ui_common.json` + `kaizer_tooltips.json`)
    tooltips: tooltip::TooltipConfig,
    /// Java default-font art & shift glyphs used by the tooltip builder
    tooltip_fonts: BTreeMap<u32, tooltip::FontGlyph>,
    /// Auto-detected `.bbmodel` files (e.g. `ModelEngine/blueprints/*.bbmodel`, `BetterModel/models/*.bbmodel`)
    bbmodels: Vec<(String, Vec<u8>)>,
    /// Latest compiled 16x16 `font/glyph_XX.png` sheets for previewing
    compiled_sheets: Vec<GlyphSheetPreview>,
    /// Latest conversion artifacts kept in memory for instant inspection & export
    built: Option<BuiltOutput>,
}

#[derive(Debug, Clone, Default)]
struct ItemTweak {
    display_name: Option<String>,
    is_handheld: Option<bool>,
    hide_fp: Option<bool>,
    excluded: Option<bool>,
}

struct BuiltOutput {
    opts: ConvertOptions,
    rp_entries: IndexMap<String, Vec<u8>>,
    item_mappings: Value,
    block_mappings: Option<Value>,
    lang_overrides: BTreeMap<String, Value>,
    report_text: String,
    /// Item key -> `(geometry_path, attachable_path)` for inspector view
    item_artifacts: HashMap<String, (Option<String>, Option<String>)>,
    /// Icon key -> Bedrock texture path (`textures/icons/<key>`)
    icon_targets: HashMap<String, String>,
    /// `(item_idx, icon_key, default_is_handheld, is_armor, is_3d, strip_wearable)` for instant live re-mapping on tweaks
    mapping_meta: Vec<(usize, String, bool, bool, bool, bool)>,
    /// Optional `plugins/KaizerCore/bedrockhex.json` manifest produced when `opts.bedrock_hex` is enabled
    bedrock_hex_manifest: Option<Value>,
    /// `font/glyph_XX.png` keys generated by BedrockHex (protected during live emoji glyph recompiles)
    bedrock_hex_sheets: std::collections::HashSet<String>,
}

pub struct J2BState {
    session: Arc<Mutex<Option<ActiveSession>>>,
    vanilla_assets: Arc<Mutex<Option<Arc<VanillaAssets>>>>,
    vanilla_auto_checked: Arc<Mutex<bool>>,
}

impl Default for J2BState {
    fn default() -> Self {
        Self {
            session: Arc::new(Mutex::new(None)),
            vanilla_assets: Arc::new(Mutex::new(None)),
            vanilla_auto_checked: Arc::new(Mutex::new(false)),
        }
    }
}

fn ensure_vanilla_loaded(
    vanilla_arc: &Arc<Mutex<Option<Arc<VanillaAssets>>>>,
    checked_arc: &Arc<Mutex<bool>>,
) -> Option<Arc<VanillaAssets>> {
    if let Some(existing) = vanilla_arc.lock().unwrap().clone() {
        return Some(existing);
    }
    let already_checked = {
        let mut c = checked_arc.lock().unwrap();
        let prev = *c;
        *c = true;
        prev
    };
    if already_checked {
        return None;
    }
    let detected = VanillaAssets::auto_detect().map(Arc::new);
    if let Some(ref v) = detected {
        *vanilla_arc.lock().unwrap() = Some(v.clone());
    }
    detected
}

fn emit_progress(app: Option<&tauri::AppHandle>, pct: u8, text: impl Into<String>) {
    let text = text.into();
    // KZ_J2B_TIMING=1: print how long the previous step took (profiling big packs headless)
    if std::env::var_os("KZ_J2B_TIMING").is_some() {
        static LAST: std::sync::Mutex<Option<std::time::Instant>> = std::sync::Mutex::new(None);
        let mut last = LAST.lock().unwrap();
        let now = std::time::Instant::now();
        let prev = last.map(|t| now.duration_since(t).as_secs_f32()).unwrap_or(0.0);
        eprintln!("[j2b timing] +{:>7.2}s  -> {:>3}% {}", prev, pct, text);
        *last = Some(now);
    }
    if let Some(a) = app {
        let _ = a.emit("j2b-progress", json!({ "pct": pct, "text": text }));
    }
}

/* ══════════════════════════ Core Pipeline (Testable without Tauri) ══════════════════════════ */

fn is_entity_bone_item(base_item: &str, model_ref: &str, item_model: Option<&str>) -> bool {
    let m_low = model_ref.to_ascii_lowercase();
    let im_low = item_model.unwrap_or("").to_ascii_lowercase();
    let is_me_ns = m_low.starts_with("modelengine:")
        || m_low.starts_with("bettermodel:")
        || im_low.starts_with("modelengine:")
        || im_low.starts_with("bettermodel:");
    if is_me_ns {
        return true;
    }
    base_item == "minecraft:leather_horse_armor" && (m_low.contains("modelengine") || m_low.contains("bettermodel"))
}

/// Dedicated 2D inventory icon taken from a `select(display_context)` `gui` case (see
/// `DiscoveredItem::gui_model_ref`). Returns `(texture_ref, frame0_png)` only when that model is flat 2D.
fn gui_icon_png(
    vfs: &PackVfs,
    item: &DiscoveredItem,
    sprite_aliases: &HashMap<String, String>,
) -> Option<(String, Vec<u8>)> {
    let gref = item.gui_model_ref.as_deref()?;
    let mut probe = item.clone();
    probe.model_ref = gref.to_string();
    probe.inline_textures.clear();
    probe.inline_parent = None;
    let m = resolve_item_model(vfs, &probe, sprite_aliases)?;
    if !m.is_2d {
        return None;
    }
    let ptex = m.primary_texture.clone()?;
    let (_, bytes) = vfs.get_texture(&ptex)?;
    let png = slice_frame0_png(bytes, vfs, &ptex).unwrap_or_else(|| bytes.to_vec());
    Some((ptex, png))
}

fn run_scan(
    mut vfs: PackVfs,
    source_paths: Vec<String>,
    app: Option<&tauri::AppHandle>,
) -> (ActiveSession, ScanResult) {
    emit_progress(app, 25, format!("Discovering items & plugins across {} files…", vfs.len()));
    let mut discovery = discover_all(&mut vfs);
    let total_raw = discovery.items.len();
    emit_progress(app, 55, format!("Resolving {} item models & parent chains…", total_raw));

    let mut resolved_models: HashMap<String, ResolvedModel> = HashMap::new();
    let mut model_cache: HashMap<String, Option<ResolvedModel>> = HashMap::new();
    let mut valid_items: Vec<DiscoveredItem> = Vec::with_capacity(total_raw);
    let mut ui_rows: Vec<ItemUiRow> = Vec::with_capacity(total_raw);
    let mut items_2d = 0usize;
    let mut items_3d = 0usize;
    let mut skipped_rig = 0usize;
    let mut skipped_missing = 0usize;

    for item in discovery.items.into_iter() {
        if is_skipped_model_ref(&item.model_ref) {
            skipped_rig += 1;
            continue;
        }
        let resolved_opt = if item.inline_textures.is_empty() {
            model_cache
                .entry(item.model_ref.clone())
                .or_insert_with(|| resolve_item_model(&vfs, &item, &discovery.sprite_aliases))
                .clone()
        } else {
            resolve_item_model(&vfs, &item, &discovery.sprite_aliases)
        };

        let Some(m) = resolved_opt else {
            skipped_missing += 1;
            continue;
        };

        let is_3d = !m.is_2d;
        let is_handheld = m.is_handheld;
        let primary_tex = m.primary_texture.clone();
        let has_anim = m.used_textures.iter().any(|t| vfs.has_texture_mcmeta(t));

        resolved_models.insert(item.key.clone(), m);
        if is_3d {
            items_3d += 1;
        } else {
            items_2d += 1;
        }

        let icon_key = item.bedrock_id.clone();
        let gui_icon = gui_icon_png(&vfs, &item, &discovery.sprite_aliases);
        let has_gui_icon = gui_icon.is_some();
        // Fast path for 2D thumbnails: only decode PNG if it has `.mcmeta`, otherwise base64 raw bytes directly!
        let icon_data_url = if let Some((_, png)) = gui_icon {
            Some(format!(
                "data:image/png;base64,{}",
                base64::engine::general_purpose::STANDARD.encode(png)
            ))
        } else if !is_3d {
            primary_tex
                .as_deref()
                .and_then(|t| vfs.get_texture(t).map(|(_, b)| (t, b)))
                .and_then(|(t, b)| {
                    if vfs.has_texture_mcmeta(t) {
                        slice_frame0_png(b, &vfs, t)
                    } else if b.len() <= 256 * 1024 {
                        Some(b.to_vec())
                    } else {
                        None
                    }
                })
                .map(|png| {
                    format!(
                        "data:image/png;base64,{}",
                        base64::engine::general_purpose::STANDARD.encode(png)
                    )
                })
        } else {
            None
        };

        let has_armor_layer = matches!(item.kind, ItemKind::Armor(_) | ItemKind::Elytra)
            && find_armor_layer(
                item.equipment_asset.as_deref(),
                &item.key,
                &item.model_ref,
                &discovery.armor_layers,
            )
            .is_some();

        let is_entity_bone = is_entity_bone_item(&item.base_item, &item.model_ref, item.item_model.as_deref());

        ui_rows.push(ItemUiRow {
            key: item.key.clone(),
            bedrock_id: item.bedrock_id.clone(),
            display_name: item.display_name.clone(),
            source: item.source.clone(),
            base_item: item.base_item.clone(),
            item_model: item.item_model.clone(),
            custom_model_data: item.custom_model_data,
            model_ref: item.model_ref.clone(),
            kind: item.kind,
            state_tag: item.state_tag.clone(),
            is_3d,
            is_handheld,
            hide_fp: is_back_cosmetic(&item.model_ref),
            excluded: false,
            has_animation: has_anim,
            has_armor_layer,
            is_entity_bone,
            needs_webgl_icon: is_3d && !is_entity_bone && !has_gui_icon,
            icon_data_url,
            icon_key,
            predicate_count: item.predicates.len(),
        });
        valid_items.push(item);
    }

    if skipped_rig > 0 {
        discovery.diagnostics.push(ConversionDiagnostic {
            level: "info".into(),
            category: "filter".into(),
            subject: "Entity / HUD rigs".into(),
            message: format!(
                "Skipped {} HUD/nameplate rig overrides (BetterHUD / Nameplates)",
                skipped_rig
            ),
        });
    }
    if skipped_missing > 0 {
        discovery.diagnostics.push(ConversionDiagnostic {
            level: "warn".into(),
            category: "model".into(),
            subject: "Unresolved models".into(),
            message: format!(
                "Skipped {} item overrides whose target model JSON or texture was missing from the pack",
                skipped_missing
            ),
        });
    }
    discovery.items = valid_items;
    emit_progress(app, 82, "Scanning bitmap fonts, emojis & Chest GUI images…");
    let mut glyphs = extract_font_glyphs(&vfs, &mut discovery.diagnostics);
    emit_progress(app, 88, format!("Extracted {} font glyphs — reading space offsets…", glyphs.len()));
    let space_advances = extract_space_advances(&vfs);
    let vfs_yamls = collect_vfs_yamls(&vfs);
    let tooltip_fonts = tooltip::scan_fonts(&vfs, &vfs_yamls);
    let tooltips = tooltip::auto_config(&tooltip_fonts, &space_advances, &vfs_yamls);
    exclude_tooltip_glyphs(&mut glyphs, &tooltips, &tooltip_fonts, &space_advances);
    emit_progress(app, 91, format!("Matching GUI offsets across {} YAML configs…", vfs_yamls.len()));
    let gui_config_hints = extract_gui_config_hints(&vfs_yamls, &glyphs, &space_advances);
    emit_progress(app, 95, format!("Prepared {} valid items & {} font glyphs", discovery.items.len(), glyphs.len()));

    // Quick counts for blocks, fonts, sounds
    let blocks_count = vfs
        .iter()
        .filter(|(p, _)| p.to_ascii_lowercase().contains("/blockstates/") && p.ends_with(".json"))
        .count();
    let font_providers = glyphs.len();
    let sound_events = vfs
        .iter()
        .filter(|(p, _)| p.to_ascii_lowercase().ends_with("/sounds.json"))
        .count();

    let stats = ScanStats {
        total_files: vfs.len(),
        detected_ecosystems: discovery.detected_ecosystems.clone(),
        items_count: discovery.items.len(),
        items_2d,
        items_3d,
        armor_sets: discovery.armor_layers.len(),
        blocks_count,
        font_providers,
        sound_events,
        sprite_aliases: discovery.sprite_aliases.len(),
    };

    // Auto-detect any `.bbmodel` files inside uploaded bundle zips or folders (e.g. ModelEngine/blueprints, BetterModel/models)
    let mut bbmodels: Vec<(String, Vec<u8>)> = Vec::new();
    let mut bbmodel_names: Vec<String> = Vec::new();
    for (p, b) in vfs.iter() {
        if p.to_ascii_lowercase().ends_with(".bbmodel") {
            bbmodel_names.push(p.to_string());
            bbmodels.push((p.to_string(), b.to_vec()));
        }
    }
    if !bbmodels.is_empty()
        && !discovery
            .detected_ecosystems
            .iter()
            .any(|e| e.contains("BBModel"))
    {
        discovery
            .detected_ecosystems
            .push("ModelEngine / BBModel".into());
    }

    let result = ScanResult {
        pack_label: vfs.label.clone(),
        stats,
        items: ui_rows,
        armor_layers: discovery.armor_layers.values().cloned().collect(),
        bbmodels: bbmodel_names,
        diagnostics: discovery.diagnostics.clone(),
    };

    let session = ActiveSession {
        _source_paths: source_paths,
        vfs,
        discovery,
        resolved_models,
        rendered_icons: HashMap::new(),
        item_tweaks: HashMap::new(),
        glyphs,
        space_advances,
        extra_yaml_sources: Vec::new(),
        gui_config_hints,
        chest_guis: Vec::new(),
        tooltips,
        tooltip_fonts,
        bbmodels,
        compiled_sheets: Vec::new(),
        built: None,
    };

    (session, result)
}

fn run_conversion(
    session: &mut ActiveSession,
    opts: ConvertOptions,
    app: Option<&tauri::AppHandle>,
) -> Result<ConvertSummary, String> {
    emit_progress(app, 8, "Collecting 3D models & building edge-extruded texture sheets…");
    let ns = sanitize_id(&opts.namespace);
    let mut diagnostics = session.discovery.diagnostics.clone();
    let mut rp_entries: IndexMap<String, Vec<u8>> = IndexMap::new();
    let mut item_texture_data = Map::new();
    let mut item_artifacts: HashMap<String, (Option<String>, Option<String>)> = HashMap::new();
    let mut icon_targets: HashMap<String, String> = HashMap::new();

    // 1. Collect unique 3D models (preserving default_tint if any item binding declares one)
    let mut models_3d: BTreeMap<String, ResolvedModel> = BTreeMap::new();
    for item in &session.discovery.items {
        if let Some(m) = session.resolved_models.get(&item.key) {
            if !m.is_2d {
                let entry = models_3d
                    .entry(m.model_ref.clone())
                    .or_insert_with(|| m.clone());
                if entry.default_tint.is_none() && m.default_tint.is_some() {
                    entry.default_tint = m.default_tint;
                }
            }
        }
    }

    // 2. Build per-model / signature-deduplicated texture sheets (with 2px edge extrusion & baked animation frames!)
    let atlases = build_atlases(&session.vfs, &models_3d, opts.convert_animations, &mut diagnostics);
    for (sheet_path, png_bytes) in &atlases.sheet_files {
        rp_entries.insert(sheet_path.clone(), png_bytes.clone());
    }

    // 3. Compile 3D geometries (deduplicated by `model_ref`, single unified `geometry.default` per model)
    emit_progress(app, 22, format!("Compiling {} Bedrock 1.21.0 geometries…", models_3d.len()));
    let mut compiled_geos: HashMap<String, String> = HashMap::new();
    let mut geo_path_by_ref: HashMap<String, String> = HashMap::new();
    let mut geometries_generated = 0usize;
    let mut animated_layers_total = 0usize;

    for (mref, m) in &models_3d {
        let gkey = types::stable_short_id(mref);
        let sheet = atlases.model_sheets.get(mref);
        let built = build_3d_geometry(&ns, &gkey, m, sheet, &atlases.animated_strips);
        let gpath = format!("models/entity/{}.geo.json", gkey);
        rp_entries.insert(
            gpath.clone(),
            serde_json::to_vec(&built.json).map_err(|e| e.to_string())?,
        );
        geo_path_by_ref.insert(mref.clone(), gpath);
        geometries_generated += 1;

        if sheet.map(|s| s.anim_frame_paths.len() > 1).unwrap_or(false) {
            animated_layers_total += 1;
        }
        compiled_geos.insert(mref.clone(), built.identifier);
    }

    // 4. Group bow/crossbow/shield/trident state sub-models onto their parent item `(base_item, item_model, CMD, damage)`
    let mut state_groups: HashMap<(String, Option<String>, Option<i64>, Option<i64>), Vec<&DiscoveredItem>> =
        HashMap::new();
    for item in &session.discovery.items {
        if item.state_tag.is_some()
            && matches!(
                item.kind,
                ItemKind::Bow | ItemKind::Crossbow | ItemKind::Shield | ItemKind::Trident
            )
        {
            state_groups
                .entry((
                    item.base_item.clone(),
                    item.item_model.clone(),
                    item.custom_model_data,
                    item.damage,
                ))
                .or_default()
                .push(item);
        }
    }

    // 5. Compile attachables, 2D textures, icons, armor `.player.json`, and item mappings
    let mut mapping_inputs: Vec<(usize, String, bool, bool, bool, bool)> = Vec::new();
    let mut mapping_meta: Vec<(usize, String, bool, bool, bool, bool)> = Vec::new();
    let mut ui_rows: Vec<ItemUiRow> = Vec::with_capacity(session.discovery.items.len());
    let mut attachables_generated = 0usize;
    let mut armor_attachables = 0usize;
    let mut items_2d = 0usize;
    let mut items_3d = 0usize;
    let mut webgl_icons_needed = 0usize;
    let mut anim_reg = DisplayAnimationRegistry::new(&ns);
    let mut rc_reg = RenderControllerRegistry::new(&ns);
    let mut custom_bow_ids: Vec<String> = Vec::new();
    let mut custom_crossbow_ids: Vec<String> = Vec::new();
    let mut custom_shield_ids: Vec<String> = Vec::new();
    let mut custom_trident_ids: Vec<String> = Vec::new();
    let mut custom_spear_ids: Vec<String> = Vec::new();
    let mut has_2d_spears = false;
    let mut copied_armor_tex: HashMap<String, String> = HashMap::new();
    let mut copied_elytra_wings: HashMap<String, (Vec<String>, u32)> = HashMap::new();
    let mut compiled_3d_elytra_geos: HashMap<String, String> = HashMap::new();
    let mut compiled_flat_geos: HashMap<(u32, u32), String> = HashMap::new();
    let mut baked_2d_anims: HashMap<String, Option<(Vec<String>, u32, u32, u32)>> = HashMap::new();
    let mut elytra_entries: Vec<ElytraOverrideEntry> = Vec::new();
    let mut elytra_dedup: HashMap<String, u32> = HashMap::new();
    let mut lang_lines: Vec<String> = Vec::new();

    for (idx, item) in session.discovery.items.iter().enumerate() {
        let tweak = session.item_tweaks.get(&item.key);
        let resolved = session.resolved_models.get(&item.key);
        let is_3d = resolved.map(|m| !m.is_2d).unwrap_or(false);
        let default_is_handheld = resolved.map(|m| m.is_handheld).unwrap_or(false)
            || is_handheld_base_item(&item.base_item);
        let is_handheld = tweak
            .and_then(|t| t.is_handheld)
            .unwrap_or(default_is_handheld);
        let excluded = tweak.and_then(|t| t.excluded).unwrap_or(false);
        let hide_fp = tweak
            .and_then(|t| t.hide_fp)
            .unwrap_or_else(|| opts.hide_back_cosmetics_fp && is_back_cosmetic(&item.model_ref));
        let display_name = tweak
            .and_then(|t| t.display_name.clone())
            .unwrap_or_else(|| item.display_name.clone());

        if is_3d {
            items_3d += 1;
        } else {
            items_2d += 1;
        }

        let icon_key = item.bedrock_id.clone();
        let mut icon_data_url: Option<String> = None;

        // Register item icon in `item_texture.json`
        let gui_icon = gui_icon_png(&session.vfs, item, &session.discovery.sprite_aliases);
        let has_gui_icon = gui_icon.is_some();
        if let Some((gtex, gpng)) = gui_icon {
            // Dedicated 2D inventory icon (`select(display_context=gui)`) wins over the 3D in-hand render.
            let (tns, tpath) = split_ns(&gtex);
            let rel = format!(
                "textures/zitems/{}/{}",
                sanitize_id(&tns),
                tpath.strip_suffix(".png").unwrap_or(&tpath)
            );
            rp_entries.insert(format!("{}.png", rel), gpng.clone());
            item_texture_data.insert(icon_key.clone(), json!({ "textures": rel }));
            icon_targets.insert(icon_key.clone(), rel);
            icon_data_url = Some(format!(
                "data:image/png;base64,{}",
                base64::engine::general_purpose::STANDARD.encode(&gpng)
            ));
        } else if let Some(rendered_png) = session.rendered_icons.get(&icon_key) {
            let rel = format!("textures/zicons/{}", icon_key);
            rp_entries.insert(format!("{}.png", rel), rendered_png.clone());
            item_texture_data.insert(icon_key.clone(), json!({ "textures": rel }));
            icon_targets.insert(icon_key.clone(), rel);
            icon_data_url = Some(format!(
                "data:image/png;base64,{}",
                base64::engine::general_purpose::STANDARD.encode(rendered_png)
            ));
        } else if !is_3d {
            if let Some(ptex) = resolved.and_then(|m| m.primary_texture.as_deref()) {
                if let Some((_, bytes)) = session.vfs.get_texture(ptex) {
                    let frame0 = slice_frame0_png(bytes, &session.vfs, ptex)
                        .unwrap_or_else(|| bytes.to_vec());
                    let (tns, tpath) = split_ns(ptex);
                    let rel = format!(
                        "textures/zitems/{}/{}",
                        sanitize_id(&tns),
                        tpath.strip_suffix(".png").unwrap_or(&tpath)
                    );
                    rp_entries.insert(format!("{}.png", rel), frame0.clone());
                    item_texture_data.insert(icon_key.clone(), json!({ "textures": rel }));
                    icon_targets.insert(icon_key.clone(), rel);
                    icon_data_url = Some(format!(
                        "data:image/png;base64,{}",
                        base64::engine::general_purpose::STANDARD.encode(&frame0)
                    ));
                }
            }
        } else {
            // 3D item waiting for WebGL FBO batch icon render (still register target path in item_texture.json)
            let rel = format!("textures/zicons/{}", icon_key);
            item_texture_data.insert(icon_key.clone(), json!({ "textures": rel }));
            icon_targets.insert(icon_key.clone(), rel);
            webgl_icons_needed += 1;
        }

        // Armor & Elytra attachables
        let mut has_armor_layer = false;
        let mut att_path_opt: Option<String> = None;
        let geo_path_opt: Option<String> = if is_3d {
            geo_path_by_ref.get(&item.model_ref).cloned()
        } else {
            None
        };

        if opts.convert_armor {
            if let ItemKind::Elytra = item.kind {
                // Only bind a flat 2D `wings_texture` when the item is 2D or explicitly declares `equipment_asset`
                // (prevents 3D custom Elytras / wings in the same namespace from stealing an unrelated flat wings texture).
                if !is_3d || item.equipment_asset.is_some() {
                if let Some(layer) = find_armor_layer(
                    item.equipment_asset.as_deref(),
                    &item.key,
                    &item.model_ref,
                    &session.discovery.armor_layers,
                ) {
                    if let Some(ref wtex) = layer.wings_texture {
                        if let Some((frame_paths, tpf)) = copy_elytra_wings_tex(
                            &session.vfs,
                            wtex,
                            &mut copied_armor_tex,
                            &mut copied_elytra_wings,
                            &mut rp_entries,
                        ) {
                            let ap = format!("attachables/{}.attachable.json", item.bedrock_id);
                            if frame_paths.len() > 1 {
                                let (att, _rc_id, rc_val) = build_animated_elytra_attachable(
                                    &ns,
                                    &item.bedrock_id,
                                    &frame_paths,
                                    tpf,
                                );
                                rp_entries.insert(ap.clone(), serde_json::to_vec(&att).map_err(|e| e.to_string())?);
                                rp_entries.insert(
                                    format!("render_controllers/ew_{}.render_controllers.json", item.bedrock_id),
                                    serde_json::to_vec(&rc_val).map_err(|e| e.to_string())?,
                                );
                            } else if let Some(bed_tex) = frame_paths.first() {
                                let att = build_elytra_attachable(&ns, &item.bedrock_id, bed_tex);
                                rp_entries.insert(ap.clone(), serde_json::to_vec(&att).map_err(|e| e.to_string())?);
                            }
                            att_path_opt = Some(ap);
                            attachables_generated += 1;
                            armor_attachables += 1;
                            has_armor_layer = true;

                            // Register into vanilla `attachables/elytra.json` override (`kaizer:elytra`)
                            if !excluded && item.is_chest_glider {
                                let dkey = format!(
                                    "{}|{}|{:?}|{}",
                                    item.item_model.as_deref().unwrap_or(""),
                                    item.equipment_asset.as_deref().unwrap_or(""),
                                    item.custom_model_data,
                                    if item.item_model.is_none()
                                        && item.equipment_asset.is_none()
                                        && item.custom_model_data.is_none()
                                    {
                                        item.key.as_str()
                                    } else {
                                        ""
                                    }
                                );
                                if !elytra_dedup.contains_key(&dkey) {
                                    let next_id = (elytra_entries.len() as u32) + 1;
                                    elytra_dedup.insert(dkey, next_id);
                                    elytra_entries.push(ElytraOverrideEntry {
                                        id: next_id,
                                        key: item.key.clone(),
                                        item_model: item.item_model.clone(),
                                        equipment_asset: item.equipment_asset.clone(),
                                        custom_model_data: item.custom_model_data,
                                        base_item: item.base_item.clone(),
                                        frame_textures: frame_paths,
                                        ticks_per_frame: tpf,
                                        custom_geo_id: None,
                                        icon_texture: icon_targets.get(&icon_key).cloned(),
                                    });
                                } else if item.state_tag.is_none() {
                                    // Prefer the unbroken variant's icon over a broken variant discovered earlier
                                    if let Some(&eid) = elytra_dedup.get(&dkey) {
                                        if let Some(entry) = elytra_entries.iter_mut().find(|e| e.id == eid) {
                                            if let Some(ic) = icon_targets.get(&icon_key) {
                                                entry.icon_texture = Some(ic.clone());
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                }
            } else if let ItemKind::Armor(slot) = item.kind {
                // Only emit flat player-armor layer attachable for non-3D armor pieces (3D helmets use their 3D model attachable)
                if !is_3d {
                    if let Some(layer) = find_armor_layer(
                        item.equipment_asset.as_deref(),
                        &item.key,
                        &item.model_ref,
                        &session.discovery.armor_layers,
                    ) {
                        let chosen_tex = if slot.uses_leggings_layer() {
                            layer.leggings_texture.as_deref().or(layer.humanoid_texture.as_deref())
                        } else {
                            layer.humanoid_texture.as_deref().or(layer.leggings_texture.as_deref())
                        };
                        if let Some(atex) = chosen_tex {
                            if let Some(bed_tex) = copy_armor_tex(&session.vfs, atex, &mut copied_armor_tex, &mut rp_entries) {
                                let att = build_armor_player_attachable(
                                    &ns,
                                    &item.bedrock_id,
                                    slot,
                                    &bed_tex,
                                    layer.dyeable && item.dyeable,
                                );
                                let ap = format!("attachables/{}.attachable.json", item.bedrock_id);
                                rp_entries.insert(ap.clone(), serde_json::to_vec(&att).map_err(|e| e.to_string())?);
                                att_path_opt = Some(ap);
                                attachables_generated += 1;
                                armor_attachables += 1;
                                has_armor_layer = true;
                            }
                        }
                    }
                }
            }
        }

        // 3D Chest Glider Elytra: compile a body-bound worn 3D wing geometry + register in
        // `attachables/elytra.json` override (`kaizer:elytra`) so equipping it in the chest slot
        // renders the 3D wings on the player's back while preserving native Bedrock gliding!
        if opts.convert_armor
            && !excluded
            && item.is_chest_glider
            && is_3d
            && !has_armor_layer
            && item.state_tag.is_none()
        {
            if let Some(m) = resolved {
                let dkey = format!(
                    "{}|{}|{:?}|{}",
                    item.item_model.as_deref().unwrap_or(""),
                    item.equipment_asset.as_deref().unwrap_or(""),
                    item.custom_model_data,
                    if item.item_model.is_none()
                        && item.equipment_asset.is_none()
                        && item.custom_model_data.is_none()
                    {
                        item.key.as_str()
                    } else {
                        ""
                    }
                );
                if !elytra_dedup.contains_key(&dkey) {
                    let sheet = atlases.model_sheets.get(&m.model_ref);
                    let ew_geo_id = if let Some(existing) = compiled_3d_elytra_geos.get(&m.model_ref) {
                        existing.clone()
                    } else {
                        let ew_key = format!("ew_{}", item.bedrock_id);
                        let built = build_3d_elytra_geometry(&ns, &ew_key, m, sheet);
                        let gpath = format!("models/entity/{}.geo.json", ew_key);
                        rp_entries.insert(gpath, serde_json::to_vec(&built.json).map_err(|e| e.to_string())?);
                        geometries_generated += 1;
                        compiled_3d_elytra_geos.insert(m.model_ref.clone(), built.identifier.clone());
                        built.identifier
                    };
                    let (frame_textures, tpf) = if let Some(sh) = sheet {
                        if !sh.anim_frame_paths.is_empty() {
                            (sh.anim_frame_paths.clone(), sh.anim_ticks_per_frame.max(1))
                        } else {
                            (vec![sh.bedrock_tex_path.clone()], 1)
                        }
                    } else {
                        (vec!["textures/zmodels/m_0".into()], 1)
                    };
                    let next_id = (elytra_entries.len() as u32) + 1;
                    elytra_dedup.insert(dkey, next_id);
                    elytra_entries.push(ElytraOverrideEntry {
                        id: next_id,
                        key: item.key.clone(),
                        item_model: item.item_model.clone(),
                        equipment_asset: item.equipment_asset.clone(),
                        custom_model_data: item.custom_model_data,
                        base_item: item.base_item.clone(),
                        frame_textures,
                        ticks_per_frame: tpf,
                        custom_geo_id: Some(ew_geo_id),
                        icon_texture: icon_targets.get(&icon_key).cloned(),
                    });
                }
            }
        }

        let is_independent_state = matches!(
            item.state_tag.as_deref(),
            None | Some("arrow") | Some("firework") | Some("cast")
        );

        // 2D custom Spears (`ItemKind::Spear` + `!is_3d`): emit a 32x32 `texture_meshes` spear attachable
        // so Bedrock renders the spear pointing properly in-hand with full hold, spin-charge, and stab animations!
        if !is_3d && is_independent_state && item.kind == ItemKind::Spear && !has_armor_layer {
            let tex_path = icon_targets
                .get(&icon_key)
                .cloned()
                .unwrap_or_else(|| format!("textures/zicons/{}", icon_key));
            let spear_att = build_2d_spear_attachable(&ns, &item.bedrock_id, &tex_path);
            let ap = format!("attachables/{}.attachable.json", item.bedrock_id);
            rp_entries.insert(
                ap.clone(),
                serde_json::to_vec(&spear_att).map_err(|e| e.to_string())?,
            );
            att_path_opt = Some(ap);
            attachables_generated += 1;
            has_2d_spears = true;
        }

        // 3D item attachable (or 2D bow/crossbow/shield with state variants)
        let states_for_item = if item.state_tag.is_none() {
            state_groups
                .get(&(
                    item.base_item.clone(),
                    item.item_model.clone(),
                    item.custom_model_data,
                    item.damage,
                ))
                .cloned()
                .unwrap_or_default()
        } else {
            Vec::new()
        };
        // Emit attachable for 3D items (including 3D bows, crossbows, shields, helmets, and 3D wings on elytra)
        // AND for `.mcmeta`-animated 2D items (using `texture_meshes` + `array.frames[...]`).
        // Static 2D items use Bedrock's native 2D item rendering via `item_texture.json`.
        // Skip only if an armor/elytra flat layer or 2D spear attachable was already generated above.
        let baked_2d_opt = if !is_3d
            && opts.convert_animations
            && is_independent_state
            && !has_armor_layer
            && item.kind != ItemKind::Spear
        {
            resolved.and_then(|m| m.primary_texture.as_deref()).and_then(|ptex| {
                baked_2d_anims
                    .entry(ptex.to_string())
                    .or_insert_with(|| {
                        let out_prefix = format!(
                            "textures/zitems/a2d_{}",
                            types::stable_short_id(ptex)
                        );
                        bake_2d_animated_frames(&session.vfs, ptex, &out_prefix, &mut rp_entries)
                            .map(|b| (b.frame_paths, b.step_ticks, b.frame_width, b.frame_height))
                    })
                    .clone()
            })
        } else {
            None
        };
        let is_2d_anim = baked_2d_opt.is_some();
        let needs_attachable = (is_3d || is_2d_anim)
            && is_independent_state
            && !has_armor_layer
            && !(item.kind == ItemKind::Spear && !is_3d);

        if needs_attachable {
            if let Some(m) = resolved {
                let (def_geo_id, def_tex_path, def_anim_frames, def_anim_tpf) = if is_3d {
                    let gid = compiled_geos
                        .get(&m.model_ref)
                        .cloned()
                        .unwrap_or_else(|| format!("geometry.{}.missing", ns));
                    if let Some(sh) = atlases.model_sheets.get(&m.model_ref) {
                        (
                            gid,
                            sh.bedrock_tex_path.clone(),
                            sh.anim_frame_paths.clone(),
                            sh.anim_ticks_per_frame,
                        )
                    } else {
                        (gid, "textures/zmodels/m_0".into(), Vec::new(), 1)
                    }
                } else {
                    let (frames, tpf, fw, fh) = baked_2d_opt.unwrap_or_default();
                    let gid = compiled_flat_geos
                        .entry((fw.max(1), fh.max(1)))
                        .or_insert_with(|| {
                            let gkey = format!("flat_{}x{}", fw.max(1), fh.max(1));
                            let flat_geo = build_2d_flat_geometry_sized(&ns, &gkey, fw.max(1), fh.max(1));
                            let gpath = format!("models/entity/{}.geo.json", gkey);
                            if let Ok(bytes) = serde_json::to_vec(&flat_geo) {
                                rp_entries.insert(gpath, bytes);
                                geometries_generated += 1;
                            }
                            format!("geometry.{}.{}", ns, gkey)
                        })
                        .clone();
                    if frames.len() > 1 {
                        animated_layers_total += 1;
                    }
                    let tex_path = frames
                        .first()
                        .cloned()
                        .or_else(|| icon_targets.get(&icon_key).cloned())
                        .unwrap_or_else(|| format!("textures/zicons/{}", icon_key));
                    (gid, tex_path, frames, tpf.max(1))
                };

                // Build state variants (`pulling_0/1/2` for bow/crossbow, `blocking` for shield) with baked anim frames
                let mut state_variants: Vec<StateVariantSpec> = Vec::new();
                for st_item in &states_for_item {
                    let Some(ref tag) = st_item.state_tag else { continue };
                    if let Some(st_gid) = compiled_geos.get(&st_item.model_ref) {
                        let (st_tex, st_af, st_tpf) = if let Some(sh) = atlases.model_sheets.get(&st_item.model_ref) {
                            (
                                sh.bedrock_tex_path.clone(),
                                sh.anim_frame_paths.clone(),
                                sh.anim_ticks_per_frame,
                            )
                        } else {
                            (def_tex_path.clone(), Vec::new(), 1)
                        };
                        state_variants.push(StateVariantSpec {
                            state_key: tag.clone(),
                            geometry_id: st_gid.clone(),
                            texture_path: st_tex,
                            anim_frames: st_af,
                            anim_ticks_per_frame: st_tpf,
                        });
                    } else if let Some(st_m) = session.resolved_models.get(&st_item.key) {
                        if let Some(ptex) = st_m.primary_texture.as_deref() {
                            if let Some((_, b)) = session.vfs.get_texture(ptex) {
                                let f0 = slice_frame0_png(b, &session.vfs, ptex).unwrap_or_else(|| b.to_vec());
                                let st_rel = format!("textures/zitems/st_{}_{}", item.bedrock_id, tag);
                                rp_entries.insert(format!("{}.png", st_rel), f0);
                                state_variants.push(StateVariantSpec {
                                    state_key: tag.clone(),
                                    geometry_id: def_geo_id.clone(),
                                    texture_path: st_rel,
                                    anim_frames: Vec::new(),
                                    anim_ticks_per_frame: 1,
                                });
                            }
                        }
                    }
                }

                let emissive = m.elements.iter().any(|e| e.light_emission > 0);
                let (model_span, model_center) = compute_model_bounds(&m.elements);
                let blocking_display = if item.kind == ItemKind::Shield {
                    states_for_item
                        .iter()
                        .find(|st| st.state_tag.as_deref() == Some("blocking"))
                        .and_then(|st| session.resolved_models.get(&st.key))
                        .map(|bm| &bm.display)
                } else {
                    None
                };
                let throwing_display = if item.kind == ItemKind::Trident {
                    states_for_item
                        .iter()
                        .find(|st| st.state_tag.as_deref() == Some("throwing"))
                        .and_then(|st| session.resolved_models.get(&st.key))
                        .map(|bm| &bm.display)
                } else {
                    None
                };

                let is_furniture = item.kind == ItemKind::Standard
                    && !hide_fp
                    && matches!(
                        item.base_item.as_str(),
                        "minecraft:nether_brick" | "minecraft:barrier" | "minecraft:paper" | "minecraft:flint"
                    )
                    && {
                        let low = item
                            .item_model
                            .as_deref()
                            .unwrap_or(&item.model_ref)
                            .to_ascii_lowercase();
                        !low.contains("chestplate")
                            && (low.contains("chair")
                                || low.contains("bench")
                                || low.contains("sofa")
                                || low.contains("couch")
                                || low.contains("table")
                                || low.contains("lamp")
                                || low.contains("globe")
                                || low.contains("candelabrum")
                                || low.contains("flower_basket")
                                || low.contains("showcase")
                                || low.contains("stool")
                                || low.contains("cabinet")
                                || low.contains("desk")
                                || low.contains("shelf")
                                || low.contains("plushie")
                                || low.contains("statue")
                                || low.contains("furniture")
                                || low.ends_with(":chest")
                                || low.ends_with("_chest"))
                    };

                let effective_display = if !is_3d && m.display.thirdperson_righthand.is_none() {
                    let mut d = m.display.clone();
                    if is_handheld {
                        d.thirdperson_righthand = Some(crate::j2b::types::DisplayTransform {
                            rotation: [0.0, -90.0, 55.0],
                            translation: [0.0, 4.0, 0.5],
                            scale: [0.85, 0.85, 0.85],
                        });
                        d.thirdperson_lefthand = Some(crate::j2b::types::DisplayTransform {
                            rotation: [0.0, 90.0, -55.0],
                            translation: [0.0, 4.0, 0.5],
                            scale: [0.85, 0.85, 0.85],
                        });
                        d.firstperson_righthand = Some(crate::j2b::types::DisplayTransform {
                            rotation: [0.0, -90.0, 25.0],
                            translation: [1.13, 3.2, 1.13],
                            scale: [0.68, 0.68, 0.68],
                        });
                        d.firstperson_lefthand = Some(crate::j2b::types::DisplayTransform {
                            rotation: [0.0, 90.0, -25.0],
                            translation: [1.13, 3.2, 1.13],
                            scale: [0.68, 0.68, 0.68],
                        });
                    } else {
                        d.thirdperson_righthand = Some(crate::j2b::types::DisplayTransform {
                            rotation: [0.0, 0.0, 0.0],
                            translation: [0.0, 3.0, 1.0],
                            scale: [0.55, 0.55, 0.55],
                        });
                        d.firstperson_righthand = Some(crate::j2b::types::DisplayTransform {
                            rotation: [0.0, -90.0, 25.0],
                            translation: [1.13, 3.2, 1.13],
                            scale: [0.68, 0.68, 0.68],
                        });
                    }
                    if d.head.is_none() {
                        d.head = Some(crate::j2b::types::DisplayTransform {
                            rotation: [0.0, 180.0, 0.0],
                            translation: [0.0, 13.0, 7.0],
                            scale: [1.0, 1.0, 1.0],
                        });
                    }
                    Some(d)
                } else {
                    None
                };

                let att_json = build_item_attachable(
                    &AttachableSpec {
                        namespace: &ns,
                        bedrock_id: &item.bedrock_id,
                        default_geometry: &def_geo_id,
                        default_texture: &def_tex_path,
                        default_anim_frames: &def_anim_frames,
                        default_anim_ticks_per_frame: def_anim_tpf,
                        display: effective_display.as_ref().unwrap_or(&m.display),
                        blocking_display,
                        throwing_display,
                        kind: item.kind,
                        hide_fp_on_head: hide_fp,
                        is_furniture,
                        emissive,
                        model_span,
                        model_center,
                        normalize_firstperson: opts.normalize_firstperson,
                        state_variants,
                    },
                    &mut anim_reg,
                    &mut rc_reg,
                );
                let ap = format!("attachables/{}.attachable.json", item.bedrock_id);
                rp_entries.insert(
                    ap.clone(),
                    serde_json::to_vec(&att_json).map_err(|e| e.to_string())?,
                );
                att_path_opt = Some(ap);
                attachables_generated += 1;
            }
        }

        // Collect custom Bow / Crossbow / Shield / Trident / Spear IDs for `animation_controllers/player.animation_controllers.json`
        if is_independent_state {
            let full_bed_id = format!("{}:{}", ns, item.bedrock_id);
            match item.kind {
                ItemKind::Bow => {
                    if !custom_bow_ids.contains(&full_bed_id) {
                        custom_bow_ids.push(full_bed_id);
                    }
                }
                ItemKind::Crossbow => {
                    if !custom_crossbow_ids.contains(&full_bed_id) {
                        custom_crossbow_ids.push(full_bed_id);
                    }
                }
                ItemKind::Shield => {
                    if !custom_shield_ids.contains(&full_bed_id) {
                        custom_shield_ids.push(full_bed_id);
                    }
                }
                ItemKind::Trident => {
                    if !custom_trident_ids.contains(&full_bed_id) {
                        custom_trident_ids.push(full_bed_id);
                    }
                }
                ItemKind::Spear => {
                    if is_3d && !custom_spear_ids.contains(&full_bed_id) {
                        custom_spear_ids.push(full_bed_id);
                    }
                }
                _ => {}
            }
        }

        item_artifacts.insert(item.key.clone(), (geo_path_opt, att_path_opt));

        let is_armor_flag = matches!(item.kind, ItemKind::Armor(_));
        // 3D cosmetics/wings placed on `minecraft:elytra` (without a flat `wings_texture` armor layer)
        // must strip `minecraft:equippable` on Bedrock — otherwise Bedrock treats them as chest wearables
        // and renders a flat 2D icon in mainhand/offhand instead of their 3D attachable model!
        let strip_wearable_flag = matches!(item.kind, ItemKind::Elytra) && is_3d && !has_armor_layer;
        mapping_meta.push((idx, icon_key.clone(), default_is_handheld, is_armor_flag, is_3d, strip_wearable_flag));
        if !excluded {
            lang_lines.push(format!("item.{}:{}.name={}", ns, item.bedrock_id, display_name));
            mapping_inputs.push((idx, icon_key.clone(), is_handheld, is_armor_flag, is_3d, strip_wearable_flag));
        }

        let has_animation = is_2d_anim
            || resolved
                .map(|m| m.used_textures.iter().any(|t| atlases.animated_strips.contains_key(t)))
                .unwrap_or(false);

        let is_entity_bone = is_entity_bone_item(&item.base_item, &item.model_ref, item.item_model.as_deref());

        ui_rows.push(ItemUiRow {
            key: item.key.clone(),
            bedrock_id: item.bedrock_id.clone(),
            display_name,
            source: item.source.clone(),
            base_item: item.base_item.clone(),
            item_model: item.item_model.clone(),
            custom_model_data: item.custom_model_data,
            model_ref: item.model_ref.clone(),
            kind: item.kind,
            state_tag: item.state_tag.clone(),
            is_3d,
            is_handheld,
            hide_fp,
            excluded,
            has_animation,
            has_armor_layer,
            is_entity_bone,
            needs_webgl_icon: is_3d
                && !is_entity_bone
                && !has_gui_icon
                && !session.rendered_icons.contains_key(&icon_key),
            icon_data_url,
            icon_key,
            predicate_count: item.predicates.len(),
        });
    }

    // 6. Deduplicated static-numeric display animations & static-geometry render controllers
    if attachables_generated > 0 {
        rp_entries.insert(
            format!("animations/{}.animation.json", ns),
            serde_json::to_vec(&anim_reg.to_json()).map_err(|e| e.to_string())?,
        );
        rp_entries.insert(
            "animations/player.first_person.animation.json".into(),
            serde_json::to_vec(&build_player_first_person_animations(&custom_shield_ids))
                .map_err(|e| e.to_string())?,
        );
    }
    for (rc_path, rc_val) in rc_reg.files() {
        rp_entries.insert(
            rc_path,
            serde_json::to_vec(rc_val).map_err(|e| e.to_string())?,
        );
    }
    if has_2d_spears {
        for (spath, sval) in build_2d_spear_pack_files() {
            rp_entries.insert(spath, serde_json::to_vec(&sval).map_err(|e| e.to_string())?);
        }
    }
    if !custom_bow_ids.is_empty()
        || !custom_crossbow_ids.is_empty()
        || !custom_shield_ids.is_empty()
        || !custom_trident_ids.is_empty()
        || !custom_spear_ids.is_empty()
        || has_2d_spears
    {
        let player_ac = build_player_animation_controllers(
            &custom_bow_ids,
            &custom_crossbow_ids,
            &custom_shield_ids,
            &custom_trident_ids,
            &custom_spear_ids,
            has_2d_spears,
        );
        rp_entries.insert(
            "animation_controllers/player.animation_controllers.json".into(),
            serde_json::to_vec(&player_ac).map_err(|e| e.to_string())?,
        );
    }

    // 6b. Vanilla `minecraft:elytra` override + `kaizer_elytras.json` manifest
    // Geyser's `GliderUtils.toBedrockChest` forces vanilla `minecraft:elytra` in the chest slot so
    // Bedrock gliding works; overriding `attachables/elytra.json` with `q.property('kaizer:elytra')`
    // renders every custom 2D, animated, and 3D Elytra seamlessly in F5, inventory preview, and 3rd-person!
    if !elytra_entries.is_empty() {
        let (elytra_att, elytra_rc) = build_vanilla_elytra_override(&elytra_entries);
        rp_entries.insert(
            "attachables/elytra.json".into(),
            serde_json::to_vec(&elytra_att).map_err(|e| e.to_string())?,
        );
        rp_entries.insert(
            "render_controllers/kaizer_elytra.render_controllers.json".into(),
            serde_json::to_vec(&elytra_rc).map_err(|e| e.to_string())?,
        );
        if let Some(ui_common) = build_elytra_slot_ui_json(&elytra_entries) {
            rp_entries.insert(
                "ui/ui_common.json".into(),
                serde_json::to_vec(&ui_common).map_err(|e| e.to_string())?,
            );
        }
        let max_id = elytra_entries.iter().map(|e| e.id).max().unwrap_or(0);
        let manifest_entries: Vec<Value> = elytra_entries
            .iter()
            .map(|e| {
                json!({
                    "id": e.id,
                    "key": e.key,
                    "item_model": e.item_model,
                    "equipment_asset": e.equipment_asset,
                    "custom_model_data": e.custom_model_data,
                    "base_item": e.base_item,
                    "is_3d": e.custom_geo_id.is_some(),
                    "frames": e.frame_textures.len(),
                    "icon_texture": e.icon_texture,
                })
            })
            .collect();
        let manifest = json!({
            "version": 1,
            "max_id": max_id,
            "elytras": manifest_entries,
        });
        rp_entries.insert(
            "kaizer_elytras.json".into(),
            serde_json::to_vec(&manifest).map_err(|e| e.to_string())?,
        );
    }

    // 7. Custom Blocks
    emit_progress(app, 55, "Converting custom blocks, fonts & sounds…");
    let mut blocks_converted = 0usize;
    let mut block_mappings_opt: Option<Value> = None;
    let mut terrain_data = Map::new();
    if opts.convert_blocks {
        let cb = convert_blocks(&session.vfs, &ns, &session.discovery.sprite_aliases, &mut diagnostics);
        blocks_converted = cb.count;
        if cb.count > 0 {
            block_mappings_opt = Some(cb.block_mappings);
            for (k, v) in cb.terrain_textures {
                terrain_data.insert(k, json!({ "textures": v }));
            }
            for (p, b) in cb.copied_textures {
                rp_entries.insert(p, b);
            }
            for (p, b) in cb.geometries {
                rp_entries.insert(p, b);
            }
            if !cb.flipbooks.is_empty() {
                rp_entries.insert(
                    "textures/flipbook_textures.json".into(),
                    serde_json::to_vec(&Value::Array(cb.flipbooks)).map_err(|e| e.to_string())?,
                );
            }
        }
    }

    // 8. Custom Fonts / Emojis (16x16 `font/glyph_XX.png`)
    let mut font_glyphs = 0usize;
    let mut font_sheets = 0usize;
    session.compiled_sheets.clear();
    if opts.convert_fonts {
        let cf = compile_glyph_sheets(&session.glyphs);
        font_glyphs = cf.glyph_count;
        font_sheets = cf.glyph_sheets.len();
        for (p, b) in cf.glyph_sheets {
            let page_hex = p
                .strip_prefix("font/glyph_")
                .and_then(|s| s.strip_suffix(".png"))
                .unwrap_or("00")
                .to_string();
            let gcnt = cf.sheet_counts.get(&p).copied().unwrap_or(0);
            session.compiled_sheets.push(GlyphSheetPreview {
                path: p.clone(),
                page_hex,
                glyph_count: gcnt,
                data_url: format!(
                    "data:image/png;base64,{}",
                    base64::engine::general_purpose::STANDARD.encode(&b)
                ),
            });
            rp_entries.insert(p, b);
        }
    }

    // 8b. Custom Bedrock Chest GUIs + unified MoreRows (`ui/chest_screen.json` + `textures/zgui/chest_gui/*.png`)
    if !session.chest_guis.is_empty() || opts.more_rows {
        let (chest_json, gui_textures) = build_chest_screen_json(&session.chest_guis);
        rp_entries.insert(
            "ui/chest_screen.json".into(),
            serde_json::to_vec(&chest_json).map_err(|e| e.to_string())?,
        );
        for (tpath, tbytes) in gui_textures {
            rp_entries.insert(tpath, tbytes);
        }
    }

    // 8b-2. Java font-art item tooltips (pixel-exact Bedrock rebuild driven by KaizerCore BedrockTooltipBridge)
    let tooltip_parts = tooltip::apply_to_pack(
        &mut rp_entries,
        &session.tooltips,
        &session.tooltip_fonts,
        &session.space_advances,
    );
    add_glyph_remap_to_tooltip_manifest(&mut rp_entries, &session.glyphs);
    if tooltip_parts > 0 {
        diagnostics.push(ConversionDiagnostic {
            level: "info".into(),
            category: "tooltip".into(),
            subject: tooltip::MANIFEST_PATH.into(),
            message: format!(
                "Custom tooltips: {} art strip(s), {} rows — needs KaizerCore BedrockTooltipBridge on the server",
                tooltip_parts, session.tooltips.rows
            ),
        });
    }

    // 8c. Universal `kaizer:item_display` custom Bedrock entity assets (for KaizerExtension + KaizerCore DisplayBridge)
    inject_kaizer_display_entity_assets(&mut rp_entries);

    // 8d. Auto-detected & manually added `.bbmodel` files (ModelEngine / BetterModel)
    if !session.bbmodels.is_empty() || !opts.extra_bbmodel_paths.is_empty() {
        let (bb_entries, bb_count) = bbmodel::collect_bbmodel_bedrock_entries(
            &session.bbmodels,
            &opts.extra_bbmodel_paths,
            &bbmodel::BbModelOptions::default(),
        );
        for (k, v) in bb_entries {
            rp_entries.entry(k).or_insert(v);
        }
        if bb_count > 0 {
            diagnostics.push(ConversionDiagnostic {
                level: "info".into(),
                category: "bbmodel".into(),
                subject: "bbmodel".into(),
                message: format!(
                    "Auto-sanitized & bundled {} ModelEngine/BetterModel .bbmodel file(s) into pack",
                    bb_count
                ),
            });
        }
    }

    // 9. Custom Sounds
    let mut sounds_converted = 0usize;
    if opts.convert_sounds {
        let cs = convert_sounds(&session.vfs);
        sounds_converted = cs.event_count;
        if cs.event_count > 0 {
            rp_entries.insert(
                "sounds/sound_definitions.json".into(),
                serde_json::to_vec(&cs.sound_definitions).map_err(|e| e.to_string())?,
            );
            for (p, b) in cs.ogg_files {
                rp_entries.insert(p, b);
            }
        }
    }

    // 10. Language overrides
    let lang_overrides = collect_lang_overrides(&session.vfs);
    let lang_files = lang_overrides.len();

    // 11. Manifest, item_texture.json, terrain_texture.json, texts/en_US.lang
    rp_entries.insert(
        "manifest.json".into(),
        serde_json::to_vec(&build_manifest(&opts.pack_name, &ns)).map_err(|e| e.to_string())?,
    );
    rp_entries.insert(
        "textures/item_texture.json".into(),
        serde_json::to_vec(&json!({
            "resource_pack_name": opts.pack_name,
            "texture_name": "atlas.items",
            "texture_data": Value::Object(item_texture_data)
        }))
        .map_err(|e| e.to_string())?,
    );
    if !terrain_data.is_empty() {
        rp_entries.insert(
            "textures/terrain_texture.json".into(),
            serde_json::to_vec(&json!({
                "resource_pack_name": opts.pack_name,
                "texture_name": "atlas.terrain",
                "padding": 8,
                "num_mip_levels": 4,
                "texture_data": Value::Object(terrain_data)
            }))
            .map_err(|e| e.to_string())?,
        );
    }
    rp_entries.insert(
        "texts/languages.json".into(),
        serde_json::to_vec(&json!(["en_US"])).map_err(|e| e.to_string())?,
    );
    rp_entries.insert("texts/en_US.lang".into(), lang_lines.join("\n").into_bytes());

    // 12. Optional Bedrock pack merge(s) & AST-safe path shortener
    let mut all_merge_paths: Vec<String> = Vec::new();
    if let Some(ref merge_path) = opts.merge_bedrock_pack {
        if !merge_path.trim().is_empty() {
            all_merge_paths.push(merge_path.clone());
        }
    }
    for mp in &opts.merge_bedrock_packs {
        if !mp.trim().is_empty() && !all_merge_paths.contains(mp) {
            all_merge_paths.push(mp.clone());
        }
    }
    for merge_path in &all_merge_paths {
        if let Err(e) = merge_existing_bedrock_pack(&mut rp_entries, merge_path) {
            diagnostics.push(ConversionDiagnostic {
                level: "warn".into(),
                category: "merge".into(),
                subject: merge_path.clone(),
                message: e,
            });
        }
    }
    deduplicate_icon_textures(&mut rp_entries);
    if opts.shorten_paths {
        shorten_pack_paths(&mut rp_entries);
    }

    // 12b. Dynamic collision-free Bedrock Hex RGB Gradient font sheets + KaizerCore manifest
    let mut bedrock_hex_manifest: Option<Value> = None;
    let mut bedrock_hex_sheets: std::collections::HashSet<String> = std::collections::HashSet::new();
    let mut bedrock_hex_report_line: Option<String> = None;
    if opts.bedrock_hex {
        emit_progress(app, 79, "Generating collision-free Bedrock Hex RGB font sheets…");
        let extra_occupied_pages: std::collections::BTreeSet<u8> = session
            .glyphs
            .keys()
            .map(|&cp| ((cp >> 8) & 0xFF) as u8)
            .collect();
        match inject_bedrock_hex(&mut rp_entries, Some(&session.vfs), &extra_occupied_pages) {
            Ok(hex_res) => {
                for p in &hex_res.used_pages {
                    bedrock_hex_sheets.insert(format!("font/glyph_{}.png", p));
                }
                let summary_msg = format!(
                    "BedrockHex: {} shades ({} base colors × 26 tints), {} chars (ASCII + Small Caps + Symbols), {} sheets [{}], skipped occupied [{}]",
                    hex_res.unique_shades,
                    hex_res.base_colors_count,
                    hex_res.mapped_chars_count,
                    hex_res.sheets_added,
                    hex_res.used_pages.join(","),
                    if hex_res.skipped_pages.is_empty() {
                        "none".to_string()
                    } else {
                        hex_res.skipped_pages.join(",")
                    }
                );
                diagnostics.push(ConversionDiagnostic {
                    level: "info".into(),
                    category: "bedrock_hex".into(),
                    subject: "plugins/KaizerCore/bedrockhex.json".into(),
                    message: summary_msg.clone(),
                });
                bedrock_hex_report_line = Some(summary_msg);
                bedrock_hex_manifest = Some(hex_res.manifest_json);
            }
            Err(e) => {
                diagnostics.push(ConversionDiagnostic {
                    level: "warn".into(),
                    category: "bedrock_hex".into(),
                    subject: "bedrock_hex".into(),
                    message: format!("BedrockHex skipped: {}", e),
                });
            }
        }
    }

    // 13. Build Geyser Item Mappings (V2 or V1)
    emit_progress(app, 82, "Generating Geyser mappings & conversion report…");
    let mut tweaked_items: Vec<DiscoveredItem> = session.discovery.items.clone();
    for it in &mut tweaked_items {
        if let Some(tw) = session.item_tweaks.get(&it.key) {
            if let Some(ref dn) = tw.display_name {
                it.display_name = dn.clone();
            }
        }
    }
    let map_refs: Vec<MappingEntryInput<'_>> = mapping_inputs
        .iter()
        .map(|(i, icon_k, hh, arm, is3d, strip_w)| MappingEntryInput {
            item: &tweaked_items[*i],
            icon_key: icon_k.as_str(),
            is_handheld: *hh,
            is_armor: *arm,
            is_3d: *is3d,
            strip_wearable: *strip_w,
        })
        .collect();
    let item_mappings = build_item_mappings(&ns, &opts.mapping_version, &map_refs);

    let mut report_text = build_report_text(
        &opts.pack_name,
        tweaked_items.len(),
        items_2d,
        items_3d,
        atlases.sheet_files.len(),
        animated_layers_total,
        armor_attachables,
        blocks_converted,
        font_glyphs,
        sounds_converted,
        &diagnostics,
    );
    if let Some(ref line) = bedrock_hex_report_line {
        report_text.push_str("\n");
        report_text.push_str(line);
        report_text.push('\n');
    }

    let warnings = diagnostics.iter().filter(|d| d.level == "warn").count();
    let errors = diagnostics.iter().filter(|d| d.level == "error").count();

    let active_items_count = mapping_inputs.len();
    session.built = Some(BuiltOutput {
        opts,
        rp_entries,
        item_mappings,
        block_mappings: block_mappings_opt,
        lang_overrides,
        report_text: report_text.clone(),
        item_artifacts,
        icon_targets,
        mapping_meta,
        bedrock_hex_manifest,
        bedrock_hex_sheets,
    });

    Ok(ConvertSummary {
        items_converted: active_items_count,
        items_2d,
        items_3d,
        geometries_generated,
        attachables_generated,
        atlases_generated: atlases.sheet_files.len(),
        animated_layers: animated_layers_total,
        armor_attachables,
        blocks_converted,
        font_glyphs,
        font_sheets,
        sounds_converted,
        lang_files,
        webgl_icons_needed,
        warnings,
        errors,
        report_text,
        items: ui_rows,
        diagnostics,
    })
}

fn collect_vfs_yamls(vfs: &PackVfs) -> Vec<(String, String)> {
    let mut out = Vec::new();
    for (p, bytes) in vfs.iter() {
        let low = p.to_ascii_lowercase();
        if (low.ends_with(".yml") || low.ends_with(".yaml")) && bytes.len() <= 2 * 1024 * 1024 {
            if let Ok(s) = std::str::from_utf8(bytes) {
                out.push((p.to_string(), s.trim_start_matches('\u{feff}').to_string()));
            }
        }
    }
    out
}

fn collect_fs_yamls(paths: &[String]) -> Vec<(String, String)> {
    const MAX_FILE_BYTES: u64 = 2 * 1024 * 1024;
    const MAX_DEPTH: usize = 16;
    let mut out = Vec::new();

    fn walk(dir: &std::path::Path, depth: usize, out: &mut Vec<(String, String)>) {
        if depth > MAX_DEPTH {
            return;
        }
        let Ok(rd) = std::fs::read_dir(dir) else {
            return;
        };
        for entry in rd.flatten() {
            let p = entry.path();
            if let Some(name) = p.file_name().and_then(|n| n.to_str()) {
                let low = name.to_ascii_lowercase();
                if matches!(
                    low.as_str(),
                    ".git" | "node_modules" | "logs" | "cache" | "backups" | "world" | "world_nether" | "world_the_end"
                ) {
                    continue;
                }
            }
            if p.is_dir() {
                walk(&p, depth + 1, out);
            } else if p.is_file() {
                let low = p
                    .extension()
                    .and_then(|e| e.to_str())
                    .map(|e| e.to_ascii_lowercase())
                    .unwrap_or_default();
                if low == "yml" || low == "yaml" {
                    if let Ok(meta) = entry.metadata() {
                        if meta.len() > MAX_FILE_BYTES {
                            continue;
                        }
                    }
                    if let Ok(raw) = std::fs::read_to_string(&p) {
                        out.push((
                            p.to_string_lossy().replace('\\', "/"),
                            raw.trim_start_matches('\u{feff}').to_string(),
                        ));
                    }
                }
            }
        }
    }

    for raw_path in paths {
        let p = std::path::Path::new(raw_path);
        if p.is_dir() {
            walk(p, 0, &mut out);
        } else if p.is_file() {
            let low = raw_path.to_ascii_lowercase();
            if low.ends_with(".yml") || low.ends_with(".yaml") {
                if let Ok(raw) = std::fs::read_to_string(p) {
                    out.push((
                        raw_path.replace('\\', "/"),
                        raw.trim_start_matches('\u{feff}').to_string(),
                    ));
                }
            } else if low.ends_with(".zip") {
                if let Ok(file) = std::fs::File::open(p) {
                    if let Ok(mut archive) = zip::ZipArchive::new(file) {
                        for i in 0..archive.len() {
                            let Ok(mut zf) = archive.by_index(i) else { continue };
                            if zf.is_dir() || zf.size() > MAX_FILE_BYTES {
                                continue;
                            }
                            let zname = zf.name().replace('\\', "/");
                            let zlow = zname.to_ascii_lowercase();
                            if zlow.ends_with(".yml") || zlow.ends_with(".yaml") {
                                let mut s = String::new();
                                if std::io::Read::read_to_string(&mut zf, &mut s).is_ok() {
                                    out.push((zname, s.trim_start_matches('\u{feff}').to_string()));
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    out
}

fn is_handheld_base_item(base_item: &str) -> bool {
    let id = base_item.rsplit(':').next().unwrap_or(base_item).to_ascii_lowercase();
    id.ends_with("_sword")
        || id.ends_with("_axe")
        || id.ends_with("_pickaxe")
        || id.ends_with("_shovel")
        || id.ends_with("_hoe")
        || id.ends_with("_spear")
        || matches!(
            id.as_str(),
            "bow" | "crossbow" | "trident" | "spear" | "mace" | "fishing_rod" | "stick" | "blaze_rod"
        )
}

fn compute_model_bounds(elements: &[crate::j2b::types::ModelElement]) -> (f32, [f32; 3]) {
    if elements.is_empty() {
        return (16.0, [8.0, 8.0, 8.0]);
    }
    let mut mn = [f32::INFINITY; 3];
    let mut mx = [f32::NEG_INFINITY; 3];
    for e in elements {
        for a in 0..3 {
            mn[a] = mn[a].min(e.from[a].min(e.to[a]));
            mx[a] = mx[a].max(e.from[a].max(e.to[a]));
        }
    }
    let span = ((mx[0] - mn[0]).max(mx[1] - mn[1]).max(mx[2] - mn[2])).max(1.0);
    let center = [
        (mn[0] + mx[0]) * 0.5,
        (mn[1] + mx[1]) * 0.5,
        (mn[2] + mx[2]) * 0.5,
    ];
    (span, center)
}

fn copy_armor_tex(
    vfs: &PackVfs,
    tex_ref: &str,
    cache: &mut HashMap<String, String>,
    rp_entries: &mut IndexMap<String, Vec<u8>>,
) -> Option<String> {
    if let Some(existing) = cache.get(tex_ref) {
        return Some(existing.clone());
    }
    let (_, bytes) = vfs.get_texture(tex_ref)?;
    let (tns, tpath) = split_ns(tex_ref);
    let stem = tpath.strip_suffix(".png").unwrap_or(&tpath);
    let bed_rel = format!("textures/zarmor/{}/{}", sanitize_id(&tns), stem);
    rp_entries.insert(format!("{}.png", bed_rel), bytes.to_vec());
    cache.insert(tex_ref.to_string(), bed_rel.clone());
    Some(bed_rel)
}

/// Copy a flat or `.mcmeta`-animated Elytra wings texture (`64x32` per frame, 2:1 aspect ratio)
/// into `textures/zarmor/<ns>/...`. When animated, slices individual frames with lossless PNG
/// encoding and content-hash deduplication so duplicate frames share a single PNG file.
fn copy_elytra_wings_tex(
    vfs: &PackVfs,
    tex_ref: &str,
    static_cache: &mut HashMap<String, String>,
    wings_cache: &mut HashMap<String, (Vec<String>, u32)>,
    rp_entries: &mut IndexMap<String, Vec<u8>>,
) -> Option<(Vec<String>, u32)> {
    if let Some(existing) = wings_cache.get(tex_ref) {
        return Some(existing.clone());
    }
    let (_, bytes) = vfs.get_texture(tex_ref)?;

    // Check for `.png.mcmeta` animation metadata (standard Elytra frames are 2:1, e.g. 64x32)
    if let Some(mcmeta) = vfs.get_texture_mcmeta(tex_ref) {
        if let Some(anim) = mcmeta.get("animation").and_then(|v| v.as_object()) {
            if let Ok(dyn_img) = image::load_from_memory(bytes) {
                let rgba = dyn_img.to_rgba8();
                let (w, h) = rgba.dimensions();
                let default_fh = if w >= 2 { w / 2 } else { w }.max(1);
                let frame_h = anim
                    .get("height")
                    .and_then(|v| v.as_u64())
                    .map(|n| n as u32)
                    .unwrap_or(default_fh)
                    .clamp(1, h.max(1));
                let raw_count = (h / frame_h).max(1) as usize;
                let frametime = anim
                    .get("frametime")
                    .and_then(|v| v.as_u64())
                    .unwrap_or(2)
                    .max(1) as u32;

                // Respect optional custom `frames` sequence in `.mcmeta`
                let mut seq: Vec<usize> = Vec::new();
                if let Some(arr) = anim.get("frames").and_then(|v| v.as_array()) {
                    for entry in arr {
                        let idx_opt = entry
                            .as_u64()
                            .map(|n| n as usize)
                            .or_else(|| entry.get("index").and_then(|v| v.as_u64()).map(|n| n as usize));
                        if let Some(fi) = idx_opt {
                            if fi < raw_count {
                                seq.push(fi);
                            }
                        }
                    }
                }
                if seq.is_empty() {
                    seq = (0..raw_count).collect();
                }

                if seq.len() > 1 {
                    let (tns, tpath) = split_ns(tex_ref);
                    let stem = tpath.strip_suffix(".png").unwrap_or(&tpath);
                    let mut unique_paths: HashMap<usize, String> = HashMap::new();
                    let mut bytes_dedup: HashMap<Vec<u8>, String> = HashMap::new();
                    let mut frame_paths: Vec<String> = Vec::with_capacity(seq.len());

                    for &fi in &seq {
                        if let Some(p) = unique_paths.get(&fi) {
                            frame_paths.push(p.clone());
                            continue;
                        }
                        let sub = image::imageops::crop_imm(&rgba, 0, (fi as u32) * frame_h, w, frame_h).to_image();
                        if let Some(encoded) = encode_rgba_png(&sub) {
                            let bed_rel = if let Some(prev) = bytes_dedup.get(&encoded) {
                                prev.clone()
                            } else {
                                let rel = format!("textures/zarmor/{}/{}_f{}", sanitize_id(&tns), stem, fi);
                                rp_entries.insert(format!("{}.png", rel), encoded.clone());
                                bytes_dedup.insert(encoded, rel.clone());
                                rel
                            };
                            unique_paths.insert(fi, bed_rel.clone());
                            frame_paths.push(bed_rel);
                        }
                    }
                    if !frame_paths.is_empty() {
                        let result = (frame_paths, frametime);
                        wings_cache.insert(tex_ref.to_string(), result.clone());
                        return Some(result);
                    }
                }
            }
        }
    }

    // Static fallback
    let bed_rel = copy_armor_tex(vfs, tex_ref, static_cache, rp_entries)?;
    let result = (vec![bed_rel], 1);
    wings_cache.insert(tex_ref.to_string(), result.clone());
    Some(result)
}

/* ══════════════════════════ Tauri Commands ══════════════════════════ */

#[tauri::command]
pub async fn j2b_pick_source(app: tauri::AppHandle, kind: String) -> Result<Option<String>, String> {
    tauri::async_runtime::spawn_blocking(move || {
        let picked = if kind == "folder" || kind == "dir" {
            app.dialog()
                .file()
                .set_title("Choose Folder (Pack, Configs, or ModelEngine Blueprints)")
                .blocking_pick_folder()
        } else if kind == "bbmodel" {
            app.dialog()
                .file()
                .set_title("Choose Blockbench Model (.bbmodel)")
                .add_filter("Blockbench Model", &["bbmodel"])
                .blocking_pick_file()
        } else if kind == "mcpack" {
            app.dialog()
                .file()
                .set_title("Choose Bedrock Resource Pack (.mcpack / .zip)")
                .add_filter("Bedrock Resource Pack", &["mcpack", "zip"])
                .blocking_pick_file()
        } else {
            app.dialog()
                .file()
                .set_title("Choose Java Resource Pack (.zip)")
                .add_filter("Java Resource Pack", &["zip", "mcpack"])
                .blocking_pick_file()
        };
        Ok(picked.and_then(|p| p.into_path().ok()).map(|p| p.to_string_lossy().into_owned()))
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub fn j2b_clear_session(state: State<'_, J2BState>) -> Result<(), String> {
    *state.session.lock().unwrap() = None;
    Ok(())
}

#[tauri::command]
pub async fn j2b_get_vanilla_status(state: State<'_, J2BState>) -> Result<Value, String> {
    let vanilla_arc = state.vanilla_assets.clone();
    let checked_arc = state.vanilla_auto_checked.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let v = ensure_vanilla_loaded(&vanilla_arc, &checked_arc);
        Ok::<_, String>(match v {
            Some(va) => json!({
                "loaded": true,
                "label": va.label,
                "path": va.path,
                "fileCount": va.len(),
            }),
            None => json!({ "loaded": false }),
        })
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub async fn j2b_pick_vanilla_pack(
    app: tauri::AppHandle,
    state: State<'_, J2BState>,
) -> Result<Value, String> {
    let picked = tauri::async_runtime::spawn_blocking(move || {
        app.dialog()
            .file()
            .set_title("Choose Vanilla Minecraft Client (.jar) or Default Resource Pack (.zip)")
            .add_filter("Minecraft Client / Pack", &["jar", "zip"])
            .blocking_pick_file()
            .and_then(|p| p.into_path().ok())
    })
    .await
    .map_err(|e| e.to_string())?;

    let Some(path) = picked else {
        return Ok(json!({ "cancelled": true }));
    };

    let vanilla_arc = state.vanilla_assets.clone();
    let checked_arc = state.vanilla_auto_checked.clone();
    let session_arc = state.session.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let loaded = Arc::new(VanillaAssets::load_from_path(&path)?);
        let label = loaded.label.clone();
        let pstr = loaded.path.clone();
        let count = loaded.len();
        *vanilla_arc.lock().unwrap() = Some(loaded.clone());
        *checked_arc.lock().unwrap() = true;
        if let Some(session) = session_arc.lock().unwrap().as_mut() {
            session.vfs.set_vanilla(Some(loaded));
        }
        Ok::<_, String>(json!({
            "cancelled": false,
            "loaded": true,
            "label": label,
            "path": pstr,
            "fileCount": count,
        }))
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub async fn j2b_scan_sources(
    app: tauri::AppHandle,
    state: State<'_, J2BState>,
    paths: Vec<String>,
) -> Result<ScanResult, String> {
    let session_arc = state.session.clone();
    let vanilla_arc = state.vanilla_assets.clone();
    let checked_arc = state.vanilla_auto_checked.clone();
    let app_bg = app.clone();
    tauri::async_runtime::spawn_blocking(move || {
        emit_progress(Some(&app_bg), 6, "Checking vanilla Minecraft default textures & models…");
        let vanilla = ensure_vanilla_loaded(&vanilla_arc, &checked_arc);
        emit_progress(Some(&app_bg), 12, "Reading archive & indexing files in Rust…");
        let mut vfs = PackVfs::load_paths(&paths)?;
        vfs.set_vanilla(vanilla);
        let (session, result) = run_scan(vfs, paths, Some(&app_bg));
        *session_arc.lock().unwrap() = Some(session);
        emit_progress(Some(&app_bg), 100, "Scan complete");
        Ok::<_, String>(result)
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub async fn j2b_convert(
    app: tauri::AppHandle,
    state: State<'_, J2BState>,
    options: ConvertOptions,
) -> Result<ConvertSummary, String> {
    let session_arc = state.session.clone();
    let app_bg = app.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let mut guard = session_arc.lock().unwrap();
        let Some(session) = guard.as_mut() else {
            return Err("No Java pack loaded. Scan a pack first.".into());
        };
        let summary = run_conversion(session, options, Some(&app_bg))?;
        emit_progress(Some(&app_bg), 98, "Rust conversion complete");
        Ok(summary)
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Fetch resolved model payloads (elements + base64 PNGs) for a batch of item keys,
/// used by the WebGL FBO icon renderer and the interactive animated 3D orbit preview.
#[tauri::command]
pub async fn j2b_get_preview_models(
    state: State<'_, J2BState>,
    keys: Vec<String>,
    include_animations: Option<bool>,
) -> Result<Vec<PreviewModelPayload>, String> {
    let session_arc = state.session.clone();
    let want_anim = include_animations.unwrap_or(false);
    tauri::async_runtime::spawn_blocking(move || {
        let guard = session_arc.lock().unwrap();
        let Some(session) = guard.as_ref() else {
            return Err("No active J2B session".into());
        };

        let mut out = Vec::with_capacity(keys.len());
        for key in keys {
            let Some(item) = session.discovery.items.iter().find(|i| i.key == key) else {
                continue;
            };
            let Some(m) = session.resolved_models.get(&key) else {
                continue;
            };
            let mut textures = BTreeMap::new();
            let mut texture_anims = BTreeMap::new();
            for tref in &m.used_textures {
                if let Some((_, bytes)) = session.vfs.get_texture(tref) {
                    let has_mcmeta = session.vfs.has_texture_mcmeta(tref);
                    if want_anim && has_mcmeta {
                        if let Some((iw, ih)) = png_dimensions_fast(bytes) {
                            if let Some(meta) = parse_animation_meta(&session.vfs, tref, iw, ih) {
                                let fh = meta.frame_height.unwrap_or(iw).max(1);
                                let frame_count = (ih / fh).max(1);
                                if frame_count > 1 {
                                    texture_anims.insert(
                                        tref.clone(),
                                        PreviewTexAnim {
                                            frame_count,
                                            frame_ticks: meta.frame_ticks,
                                            interpolate: meta.interpolate,
                                        },
                                    );
                                    textures.insert(
                                        tref.clone(),
                                        format!(
                                            "data:image/png;base64,{}",
                                            base64::engine::general_purpose::STANDARD.encode(bytes)
                                        ),
                                    );
                                    continue;
                                }
                            }
                        }
                    }
                    let f0 = if has_mcmeta {
                        slice_frame0_png(bytes, &session.vfs, tref).unwrap_or_else(|| bytes.to_vec())
                    } else {
                        bytes.to_vec()
                    };
                    textures.insert(
                        tref.clone(),
                        format!(
                            "data:image/png;base64,{}",
                            base64::engine::general_purpose::STANDARD.encode(f0)
                        ),
                    );
                }
            }
            out.push(PreviewModelPayload {
                key: item.key.clone(),
                icon_key: item.bedrock_id.clone(),
                model_ref: m.model_ref.clone(),
                is_2d: m.is_2d,
                gui_light: m.gui_light.clone(),
                display_gui: m.display.gui.clone(),
                elements: m.elements.clone(),
                textures,
                texture_anims,
                primary_texture: m.primary_texture.clone(),
            });
        }
        Ok(out)
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Receive WebGL-rendered (or manually replaced) PNG icons (`icon_key -> base64 data URL`).
#[tauri::command]
pub fn j2b_submit_icons(
    state: State<'_, J2BState>,
    icons: HashMap<String, String>,
) -> Result<usize, String> {
    let mut guard = state.session.lock().unwrap();
    let Some(session) = guard.as_mut() else {
        return Err("No active J2B session".into());
    };
    let mut saved = 0usize;
    for (icon_key, data_url) in icons {
        let b64 = data_url
            .split_once(',')
            .map(|(_, b)| b)
            .unwrap_or(&data_url);
        if let Ok(raw_bytes) = base64::engine::general_purpose::STANDARD.decode(b64.trim()) {
            let bytes = match image::load_from_memory(&raw_bytes)
                .ok()
                .and_then(|d| encode_rgba_png(&d.to_rgba8()))
            {
                Some(compact) if compact.len() < raw_bytes.len() => compact,
                _ => raw_bytes,
            };
            if let Some(ref mut built) = session.built {
                if let Some(rel) = built.icon_targets.get(&icon_key) {
                    built.rp_entries.insert(format!("{}.png", rel), bytes.clone());
                }
            }
            session.rendered_icons.insert(icon_key, bytes);
            saved += 1;
        }
    }
    Ok(saved)
}

/// Recompile Bedrock `font/glyph_XX.png` sheets in real time and update `built.rp_entries` + `compiled_sheets`.
fn recompile_glyph_sheets_live(session: &mut ActiveSession) -> (usize, Vec<GlyphSheetPreview>) {
    let cf = compile_glyph_sheets(&session.glyphs);
    let glyph_count = cf.glyph_count;
    let mut previews: Vec<GlyphSheetPreview> = Vec::with_capacity(cf.glyph_sheets.len());

    if let Some(ref mut built) = session.built {
        if built.opts.convert_fonts {
            let protected_hex = &built.bedrock_hex_sheets;
            built.rp_entries.retain(|k, _| {
                !(k.starts_with("font/glyph_")
                    && k.ends_with(".png")
                    && !protected_hex.contains(k))
            });
            for (p, b) in &cf.glyph_sheets {
                built.rp_entries.insert(p.clone(), b.clone());
            }
        }
    }

    for (p, b) in cf.glyph_sheets {
        let page_hex = p
            .strip_prefix("font/glyph_")
            .and_then(|s| s.strip_suffix(".png"))
            .unwrap_or("00")
            .to_string();
        let gcnt = cf.sheet_counts.get(&p).copied().unwrap_or(0);
        previews.push(GlyphSheetPreview {
            path: p,
            page_hex,
            glyph_count: gcnt,
            data_url: format!(
                "data:image/png;base64,{}",
                base64::engine::general_purpose::STANDARD.encode(&b)
            ),
        });
    }
    session.compiled_sheets = previews.clone();
    (glyph_count, previews)
}

/// Instantly rebuild `built.item_mappings` and `texts/en_US.lang` from current `item_tweaks` (no full re-convert!).
fn rebuild_live_item_mappings_and_lang(session: &mut ActiveSession) -> usize {
    let Some(ref mut built) = session.built else {
        return session
            .discovery
            .items
            .iter()
            .filter(|it| {
                !session
                    .item_tweaks
                    .get(&it.key)
                    .and_then(|t| t.excluded)
                    .unwrap_or(false)
            })
            .count();
    };
    let ns = sanitize_id(&built.opts.namespace);
    let mut tweaked_items: Vec<DiscoveredItem> = session.discovery.items.clone();
    for it in &mut tweaked_items {
        if let Some(tw) = session.item_tweaks.get(&it.key) {
            if let Some(ref dn) = tw.display_name {
                it.display_name = dn.clone();
            }
        }
    }

    let mut active_rows: Vec<(usize, String, bool, bool, bool, bool)> = Vec::new();
    let mut lang_lines: Vec<String> = Vec::new();
    for (idx, icon_key, default_hh, is_armor, is_3d, strip_wearable) in &built.mapping_meta {
        let Some(it) = tweaked_items.get(*idx) else { continue };
        let tw = session.item_tweaks.get(&it.key);
        if tw.and_then(|t| t.excluded).unwrap_or(false) {
            continue;
        }
        let hh = tw.and_then(|t| t.is_handheld).unwrap_or(*default_hh);
        lang_lines.push(format!("item.{}:{}.name={}", ns, it.bedrock_id, it.display_name));
        active_rows.push((*idx, icon_key.clone(), hh, *is_armor, *is_3d, *strip_wearable));
    }

    let map_refs: Vec<MappingEntryInput<'_>> = active_rows
        .iter()
        .map(|(i, icon_k, hh, arm, is3d, strip_w)| MappingEntryInput {
            item: &tweaked_items[*i],
            icon_key: icon_k.as_str(),
            is_handheld: *hh,
            is_armor: *arm,
            is_3d: *is3d,
            strip_wearable: *strip_w,
        })
        .collect();
    built.item_mappings = build_item_mappings(&ns, &built.opts.mapping_version, &map_refs);
    built
        .rp_entries
        .insert("texts/en_US.lang".into(), lang_lines.join("\n").into_bytes());
    active_rows.len()
}

/// Apply per-item edits from the inspector in real time (display name, handheld flag, 1st-person head hide, include/exclude).
#[tauri::command]
pub fn j2b_tweak_item(
    state: State<'_, J2BState>,
    key: String,
    display_name: Option<String>,
    is_handheld: Option<bool>,
    hide_fp: Option<bool>,
    excluded: Option<bool>,
) -> Result<Value, String> {
    let mut guard = state.session.lock().unwrap();
    let Some(session) = guard.as_mut() else {
        return Err("No active J2B session".into());
    };
    {
        let tw = session.item_tweaks.entry(key.clone()).or_default();
        if display_name.is_some() {
            tw.display_name = display_name;
        }
        if is_handheld.is_some() {
            tw.is_handheld = is_handheld;
        }
        if hide_fp.is_some() {
            tw.hide_fp = hide_fp;
        }
        if excluded.is_some() {
            tw.excluded = excluded;
        }
    }

    // Live-patch attachable `firstperson_head` visibility if `hide_fp` was toggled after conversion
    if let Some(hide) = hide_fp {
        if let Some(ref mut built) = session.built {
            if let Some((_, Some(att_path))) = built.item_artifacts.get(&key).cloned() {
                if let Some(raw) = built.rp_entries.get(&att_path) {
                    if let Ok(mut att_val) = serde_json::from_slice::<Value>(raw) {
                        if let Some(arr) = att_val
                            .pointer_mut("/minecraft:attachable/description/scripts/animate")
                            .and_then(|v| v.as_array_mut())
                        {
                            for entry in arr.iter_mut() {
                                if let Some(obj) = entry.as_object_mut() {
                                    if obj.contains_key("firstperson_head") {
                                        let cond = if hide {
                                            "v.head && c.is_first_person && 0"
                                        } else {
                                            "v.head && c.is_first_person"
                                        };
                                        obj.insert("firstperson_head".into(), json!(cond));
                                    }
                                }
                            }
                        }
                        if let Ok(bytes) = serde_json::to_vec(&att_val) {
                            built.rp_entries.insert(att_path, bytes);
                        }
                    }
                }
            }
        }
    }

    let items_converted = rebuild_live_item_mappings_and_lang(session);
    let (geo_text, att_text) = if let Some(ref built) = session.built {
        let (gp, ap) = built
            .item_artifacts
            .get(&key)
            .cloned()
            .unwrap_or((None, None));
        let gt = gp
            .as_deref()
            .and_then(|p| built.rp_entries.get(p))
            .and_then(|b| std::str::from_utf8(b).ok())
            .map(|s| s.to_string());
        let at = ap
            .as_deref()
            .and_then(|p| built.rp_entries.get(p))
            .and_then(|b| std::str::from_utf8(b).ok())
            .map(|s| s.to_string());
        (gt, at)
    } else {
        (None, None)
    };

    Ok(json!({
        "itemsConverted": items_converted,
        "geometryJson": geo_text,
        "attachableJson": att_text,
    }))
}

/// Live-edit an item's generated Attachable or Geometry JSON directly in memory (validated before applying).
#[tauri::command]
pub fn j2b_update_item_json(
    state: State<'_, J2BState>,
    key: String,
    kind: String,
    json_text: String,
) -> Result<(), String> {
    let parsed: Value = serde_json::from_str(&json_text)
        .map_err(|e| format!("Invalid JSON: {}", e))?;
    let pretty = serde_json::to_vec_pretty(&parsed).map_err(|e| e.to_string())?;

    let mut guard = state.session.lock().unwrap();
    let Some(session) = guard.as_mut() else {
        return Err("No active J2B session".into());
    };
    let Some(ref mut built) = session.built else {
        return Err("Run Convert first before editing generated JSON".into());
    };
    let (gp, ap) = built
        .item_artifacts
        .get(&key)
        .cloned()
        .ok_or_else(|| "Item artifacts not found".to_string())?;
    let target_path = if kind == "geo" { gp } else { ap }
        .ok_or_else(|| "No generated JSON file for this item tab".to_string())?;
    built.rp_entries.insert(target_path, pretty);
    Ok(())
}

/// Inspect generated JSONs (geometry, attachable, mapping snippet) for a selected item.
#[tauri::command]
pub fn j2b_inspect_item(state: State<'_, J2BState>, key: String) -> Result<Value, String> {
    let guard = state.session.lock().unwrap();
    let Some(session) = guard.as_ref() else {
        return Err("No active J2B session".into());
    };
    let Some(item) = session.discovery.items.iter().find(|i| i.key == key) else {
        return Err("Item not found".into());
    };
    let (geo_text, att_text) = if let Some(ref built) = session.built {
        let (gp, ap) = built
            .item_artifacts
            .get(&key)
            .cloned()
            .unwrap_or((None, None));
        let gt = gp
            .as_deref()
            .and_then(|p| built.rp_entries.get(p))
            .and_then(|b| std::str::from_utf8(b).ok())
            .map(|s| s.to_string());
        let at = ap
            .as_deref()
            .and_then(|p| built.rp_entries.get(p))
            .and_then(|b| std::str::from_utf8(b).ok())
            .map(|s| s.to_string());
        (gt, at)
    } else {
        (None, None)
    };

    Ok(json!({
        "item": item,
        "geometryJson": geo_text,
        "attachableJson": att_text,
    }))
}

/// Return extracted bitmap glyphs (Emojis & Chest GUI candidates), configured Chest GUIs, and compiled 16x16 glyph sheets.
#[tauri::command]
pub async fn j2b_get_fonts_and_guis(state: State<'_, J2BState>) -> Result<Value, String> {
    let session_arc = state.session.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let guard = session_arc.lock().unwrap();
        let Some(session) = guard.as_ref() else {
            return Ok(json!({ "glyphs": [], "chestGuis": [], "sheets": [] }));
        };

        let mut glyphs_ui: Vec<GlyphUiEntry> = Vec::with_capacity(session.glyphs.len());
        for (&cp, g) in &session.glyphs {
            let ch = char::from_u32(cp).map(|c| c.to_string()).unwrap_or_default();
            let page = (cp >> 8) as u8;
            let hint = session.gui_config_hints.get(&cp);
            glyphs_ui.push(GlyphUiEntry {
                codepoint: cp,
                hex: format!("U+{:04X}", cp),
                ch,
                sheet: format!("glyph_{:02X}.png", page),
                name: g.name.clone(),
                source_font: g.source_font.clone(),
                width: g.width,
                height: g.height,
                provider_height: hint
                    .and_then(|h| h.height_override)
                    .unwrap_or(g.provider_height),
                provider_ascent: hint
                    .and_then(|h| h.y_override)
                    .unwrap_or(g.provider_ascent),
                config_shift_x: hint.and_then(|h| h.shift_x),
                config_slots: hint.and_then(|h| h.slots),
                config_source: hint
                    .filter(|h| h.shift_x.is_some() || h.slots.is_some() || h.y_override.is_some())
                    .map(|h| h.source_file.clone()),
                is_gui_candidate: g.is_gui_candidate,
                include_as_emoji: g.include_as_emoji,
                data_url: format!(
                    "data:image/png;base64,{}",
                    base64::engine::general_purpose::STANDARD.encode(&g.png_bytes)
                ),
            });
        }

        Ok::<_, String>(json!({
            "glyphs": glyphs_ui,
            "chestGuis": session.chest_guis,
            "sheets": session.compiled_sheets,
            "configHintsCount": session.gui_config_hints.len(),
        }))
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Scan one or more server plugin config folders/zips (e.g. `plugins/`, `plugins/DeluxeMenus`, `plugins/ItemsAdder/contents`)
/// to extract exact Java chest GUI `shift_x`, `slots`/`rows`, `y_position`, and `scale_ratio` hints!
#[tauri::command]
pub async fn j2b_scan_gui_configs(
    state: State<'_, J2BState>,
    paths: Vec<String>,
) -> Result<Value, String> {
    let session_arc = state.session.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let new_yamls = collect_fs_yamls(&paths);
        let yaml_count = new_yamls.len();

        let mut guard = session_arc.lock().unwrap();
        let Some(session) = guard.as_mut() else {
            return Err("Scan a Java resource pack first before loading plugin menu configs.".into());
        };

        // Append newly loaded YAMLs so cross-plugin references (ItemsAdder `font_images` + DeluxeMenus `menus`) resolve together
        session.extra_yaml_sources.extend(new_yamls);

        let mut all_yamls = collect_vfs_yamls(&session.vfs);
        all_yamls.extend(session.extra_yaml_sources.iter().cloned());

        // Plugin configs may bring ItemsAdder `font_images` (tooltip art) and MMOItems item lore samples
        session.tooltip_fonts = tooltip::scan_fonts(&session.vfs, &all_yamls);
        if session.tooltips.parts.is_empty() {
            session.tooltips = tooltip::auto_config(&session.tooltip_fonts, &session.space_advances, &all_yamls);
        }
        exclude_tooltip_glyphs(&mut session.glyphs, &session.tooltips, &session.tooltip_fonts, &session.space_advances);

        let hints = extract_gui_config_hints(&all_yamls, &session.glyphs, &session.space_advances);
        let matched_total = hints
            .values()
            .filter(|h| h.shift_x.is_some() || h.slots.is_some())
            .count();
        let matched_shift = hints.values().filter(|h| h.shift_x.is_some()).count();
        let matched_slots = hints.values().filter(|h| h.slots.is_some()).count();
        session.gui_config_hints = hints;

        Ok::<_, String>(json!({
            "yamlFilesScanned": yaml_count,
            "matchedGuis": matched_total,
            "matchedWithShift": matched_shift,
            "matchedWithSlots": matched_slots,
        }))
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Save configured Chest GUI overlays into the active session (or standalone) and return live `chest_screen.json` preview.
#[tauri::command]
pub fn j2b_save_chest_guis(
    state: State<'_, J2BState>,
    entries: Vec<ChestGuiEntry>,
) -> Result<Value, String> {
    let (chest_json, _) = build_chest_screen_json(&entries);
    let preview_str = serde_json::to_string_pretty(&chest_json).map_err(|e| e.to_string())?;

    let mut guard = state.session.lock().unwrap();
    let mut sheets_out: Vec<GlyphSheetPreview> = Vec::new();
    let mut glyph_count_out: usize = 0;
    if let Some(session) = guard.as_mut() {
        // Auto-exclude symbols used as Chest GUIs from Emoji glyph sheets so they don't show up as tiny boxes
        for e in &entries {
            if let Some(ch) = e.symbol.chars().next() {
                if e.symbol.chars().count() == 1 {
                    if let Some(g) = session.glyphs.get_mut(&(ch as u32)) {
                        g.include_as_emoji = false;
                    }
                }
            }
        }
        session.chest_guis = entries;
        if let Some(ref mut built) = session.built {
            built.rp_entries.retain(|k, _| {
                !k.starts_with("textures/ui/chest_gui/")
                    && !k.starts_with("textures/zgui/chest_gui/")
            });
            let (cj, gtex) = build_chest_screen_json(&session.chest_guis);
            if session.chest_guis.is_empty() && !built.opts.more_rows {
                built.rp_entries.shift_remove("ui/chest_screen.json");
            } else {
                built.rp_entries.insert(
                    "ui/chest_screen.json".into(),
                    serde_json::to_vec(&cj).map_err(|e| e.to_string())?,
                );
                for (tp, tb) in gtex {
                    built.rp_entries.insert(tp, tb);
                }
            }
        }
        let (gc, sh) = recompile_glyph_sheets_live(session);
        glyph_count_out = gc;
        sheets_out = sh;
    }

    Ok(json!({
        "chestScreenJson": preview_str,
        "sheets": sheets_out,
        "glyphCount": glyph_count_out,
    }))
}

/// Tooltip art & shift glyphs never go into Emoji sheets or Chest GUI candidates (they are removed on Bedrock).
fn exclude_tooltip_glyphs(
    glyphs: &mut BTreeMap<u32, ExtractedGlyph>,
    cfg: &tooltip::TooltipConfig,
    fonts: &BTreeMap<u32, tooltip::FontGlyph>,
    space: &HashMap<char, i32>,
) {
    let owned = tooltip::owned_codepoints(cfg, fonts, space);
    for g in glyphs.values_mut() {
        if owned.contains(&g.java_codepoint.unwrap_or(g.codepoint)) {
            g.include_as_emoji = false;
            g.is_gui_candidate = false;
        }
    }
}

/// Add the non-PUA icon swaps ([`ExtractedGlyph::java_codepoint`]) to the tooltip manifest KaizerCore reads.
fn add_glyph_remap_to_tooltip_manifest(rp: &mut IndexMap<String, Vec<u8>>, glyphs: &BTreeMap<u32, ExtractedGlyph>) {
    let Some(mut manifest) = rp.get(tooltip::MANIFEST_PATH).and_then(|b| serde_json::from_slice::<Value>(b).ok()) else {
        return;
    };
    let remap: Vec<Value> = crate::j2b::assets::glyph_remaps(glyphs)
        .into_iter()
        .map(|(from, to)| json!({ "from": from, "to": to }))
        .collect();
    manifest["remap"] = Value::Array(remap);
    if let Ok(b) = serde_json::to_vec(&manifest) {
        rp.insert(tooltip::MANIFEST_PATH.into(), b);
    }
}

fn session_yamls(session: &ActiveSession) -> Vec<(String, String)> {
    let mut y = collect_vfs_yamls(&session.vfs);
    y.extend(session.extra_yaml_sources.iter().cloned());
    y
}

/// Tooltip tab payload: detected art parts, Java/Bedrock layout, sample items, generated JSON preview.
#[tauri::command]
pub async fn j2b_get_tooltips(state: State<'_, J2BState>) -> Result<Value, String> {
    let session_arc = state.session.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let guard = session_arc.lock().unwrap();
        let Some(session) = guard.as_ref() else {
            return Ok(json!({ "empty": true, "config": tooltip::TooltipConfig::default(), "parts": [], "samples": [] }));
        };
        Ok::<_, String>(tooltip::ui_payload(
            &session.tooltips,
            &session.tooltip_fonts,
            &session.space_advances,
            &session_yamls(session),
        ))
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Save the tooltip config, patch the already-built pack live and return the refreshed tab payload.
#[tauri::command]
pub async fn j2b_save_tooltips(
    state: State<'_, J2BState>,
    config: tooltip::TooltipConfig,
) -> Result<Value, String> {
    let session_arc = state.session.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let mut guard = session_arc.lock().unwrap();
        let Some(session) = guard.as_mut() else {
            return Err("Scan a Java resource pack first.".to_string());
        };
        // An empty, uninitialized config = "Auto Detect" from the tab
        let mut config = if !config.initialized && config.parts.is_empty() {
            tooltip::auto_config(&session.tooltip_fonts, &session.space_advances, &session_yamls(session))
        } else {
            config
        };
        config.initialized = true;
        config.rows = config.rows.clamp(1, tooltip::MAX_ROWS);
        exclude_tooltip_glyphs(&mut session.glyphs, &config, &session.tooltip_fonts, &session.space_advances);
        session.tooltips = config;
        if let Some(built) = session.built.as_mut() {
            tooltip::apply_to_pack(
                &mut built.rp_entries,
                &session.tooltips,
                &session.tooltip_fonts,
                &session.space_advances,
            );
            add_glyph_remap_to_tooltip_manifest(&mut built.rp_entries, &session.glyphs);
        }
        if session.built.is_some() {
            recompile_glyph_sheets_live(session);
        }
        Ok(tooltip::ui_payload(
            &session.tooltips,
            &session.tooltip_fonts,
            &session.space_advances,
            &session_yamls(session),
        ))
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Add or replace an Emoji glyph at a BMP Unicode codepoint (`0x0001..=0xFFFF`).
#[tauri::command]
pub fn j2b_upsert_emoji(
    state: State<'_, J2BState>,
    codepoint: u32,
    name: String,
    data_url: String,
    include_as_emoji: bool,
) -> Result<Value, String> {
    if codepoint == 0 || codepoint > 0xFFFF {
        return Err("Codepoint must be in BMP range U+0001..U+FFFF".into());
    }
    let b64 = data_url
        .split_once(',')
        .map(|(_, b)| b)
        .unwrap_or(&data_url);
    let bytes = base64::engine::general_purpose::STANDARD
        .decode(b64.trim())
        .map_err(|e| format!("Invalid PNG base64: {}", e))?;
    let (w, h) = png_dimensions_fast(&bytes).unwrap_or((16, 16));

    let mut guard = state.session.lock().unwrap();
    let Some(session) = guard.as_mut() else {
        return Err("Scan a Java pack first before editing emojis".into());
    };
    session.glyphs.insert(
        codepoint,
        ExtractedGlyph {
            codepoint,
            name,
            source_font: "custom_override".into(),
            width: w,
            height: h,
            provider_height: 8,
            provider_ascent: 7,
            is_gui_candidate: false,
            include_as_emoji,
            png_bytes: bytes,
            java_codepoint: None,
        },
    );
    let (glyph_count, sheets) = recompile_glyph_sheets_live(session);
    Ok(json!({ "glyphCount": glyph_count, "sheets": sheets }))
}

/// Toggle whether a glyph is included in Bedrock `font/glyph_XX.png` sheets (runs PNG sheet recompile off main thread!).
#[tauri::command]
pub async fn j2b_toggle_emoji(
    state: State<'_, J2BState>,
    codepoint: u32,
    include_as_emoji: bool,
) -> Result<Value, String> {
    let session_arc = state.session.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let mut guard = session_arc.lock().unwrap();
        let Some(session) = guard.as_mut() else {
            return Err("No active J2B session".into());
        };
        if let Some(g) = session.glyphs.get_mut(&codepoint) {
            g.include_as_emoji = include_as_emoji;
        }
        let (glyph_count, sheets) = recompile_glyph_sheets_live(session);
        Ok::<_, String>(json!({ "glyphCount": glyph_count, "sheets": sheets }))
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Bulk-set include/exclude for multiple emoji glyphs at once and live-recompile `font/glyph_XX.png` off main thread.
#[tauri::command]
pub async fn j2b_set_emojis_included(
    state: State<'_, J2BState>,
    codepoints: Vec<u32>,
    include_as_emoji: bool,
) -> Result<Value, String> {
    let session_arc = state.session.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let mut guard = session_arc.lock().unwrap();
        let Some(session) = guard.as_mut() else {
            return Err("No active J2B session".into());
        };
        for cp in codepoints {
            if let Some(g) = session.glyphs.get_mut(&cp) {
                g.include_as_emoji = include_as_emoji;
            }
        }
        let (glyph_count, sheets) = recompile_glyph_sheets_live(session);
        Ok::<_, String>(json!({ "glyphCount": glyph_count, "sheets": sheets }))
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Apply a debounced batch of `(codepoint, include_as_emoji)` toggles in one background pass (zero lag on rapid clicks).
#[tauri::command]
pub async fn j2b_sync_emoji_batch(
    state: State<'_, J2BState>,
    updates: Vec<(u32, bool)>,
) -> Result<Value, String> {
    let session_arc = state.session.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let mut guard = session_arc.lock().unwrap();
        let Some(session) = guard.as_mut() else {
            return Err("No active J2B session".into());
        };
        for (cp, inc) in updates {
            if let Some(g) = session.glyphs.get_mut(&cp) {
                g.include_as_emoji = inc;
            }
        }
        let (glyph_count, sheets) = recompile_glyph_sheets_live(session);
        Ok::<_, String>(json!({ "glyphCount": glyph_count, "sheets": sheets }))
    })
    .await
    .map_err(|e| e.to_string())?
}

/// Export the converted Bedrock pack + Geyser mappings into a ready-to-drop server `.zip`.
#[tauri::command]
pub async fn j2b_export_zip(
    app: tauri::AppHandle,
    state: State<'_, J2BState>,
) -> Result<Value, String> {
    let (default_name, zip_bytes) = {
        let guard = state.session.lock().unwrap();
        let Some(session) = guard.as_ref() else {
            return Err("No active J2B session".into());
        };
        let Some(ref built) = session.built else {
            return Err("Run Convert before exporting".into());
        };
        let mut rp_for_zip = built.rp_entries.clone();
        deduplicate_icon_textures(&mut rp_for_zip);
        let mcpack = zip_entries(&rp_for_zip, true)?;
        let bundle = build_server_bundle_zip(
            &built.opts,
            &mcpack,
            &built.item_mappings,
            built.block_mappings.as_ref(),
            &built.lang_overrides,
            &built.report_text,
            built.bedrock_hex_manifest.as_ref(),
        )?;
        let name = format!("KaizerJ2B_{}.zip", sanitize_id(&built.opts.pack_name));
        (name, bundle)
    };

    let saved_path: Option<PathBuf> = tauri::async_runtime::spawn_blocking(move || {
        app.dialog()
            .file()
            .set_title("Export J2B Geyser Bundle (.zip)")
            .set_file_name(&default_name)
            .add_filter("ZIP Archive", &["zip"])
            .blocking_save_file()
            .and_then(|p| p.into_path().ok())
    })
    .await
    .map_err(|e| e.to_string())?;

    let Some(path) = saved_path else {
        return Ok(json!({ "cancelled": true }));
    };

    std::fs::write(&path, &zip_bytes).map_err(|e| format!("Failed to write export: {}", e))?;
    Ok(json!({
        "cancelled": false,
        "path": path.to_string_lossy(),
        "bytes": zip_bytes.len()
    }))
}

/// Merge multiple Bedrock `.mcpack`/`.zip` resource packs (e.g., CraftEngine 26.11 Bedrock pack
/// + KaizerHUD Studio HUD/Minimap/ChestGUI/MoreRows + ModelEngine packs) via a native Save Dialog.
#[tauri::command]
pub async fn j2b_merge_bedrock_packs(
    app: tauri::AppHandle,
    pack_paths: Vec<String>,
    pack_name: Option<String>,
    namespace: Option<String>,
    ensure_more_rows: Option<bool>,
) -> Result<Value, String> {
    if pack_paths.is_empty() {
        return Err("Add at least one Bedrock .mcpack/.zip pack first.".into());
    }
    let name = pack_name.unwrap_or_else(|| "KaizerUnified".into());
    let ns = namespace.unwrap_or_else(|| "kaizer_unified".into());
    let default_file = format!("{}.mcpack", sanitize_id(&name));

    let saved_path: Option<PathBuf> = tauri::async_runtime::spawn_blocking(move || {
        app.dialog()
            .file()
            .set_title("Save Merged Bedrock Pack (.mcpack)")
            .set_file_name(&default_file)
            .add_filter("Bedrock Pack", &["mcpack", "zip"])
            .blocking_save_file()
            .and_then(|p| p.into_path().ok())
    })
    .await
    .map_err(|e| e.to_string())?;

    let Some(path) = saved_path else {
        return Ok(json!({ "cancelled": true }));
    };
    let out_str = path.to_string_lossy().into_owned();
    let (total_files, merged_files) = merge_bedrock_packs_to_file(
        &pack_paths,
        &out_str,
        &name,
        &ns,
        ensure_more_rows.unwrap_or(true),
    )?;
    Ok(json!({
        "cancelled": false,
        "outputPath": out_str,
        "totalFiles": total_files,
        "mergedFiles": merged_files
    }))
}

/// Batch-sanitize `.bbmodel` files (combining auto-detected files from Input Sources + any manual
/// folders/files) and export them as a `.zip` bundle via a native Save Dialog.
#[tauri::command]
pub async fn j2b_pack_bbmodels(
    app: tauri::AppHandle,
    state: State<'_, J2BState>,
    extra_paths: Option<Vec<String>>,
    options: Option<bbmodel::BbModelOptions>,
) -> Result<Value, String> {
    let in_memory: Vec<(String, Vec<u8>)> = {
        let guard = state.session.lock().unwrap();
        guard
            .as_ref()
            .map(|s| s.bbmodels.clone())
            .unwrap_or_default()
    };
    let paths = extra_paths.unwrap_or_default();
    let opts = options.unwrap_or_default();
    let (reports, zip_bytes) = bbmodel::build_bbmodels_bundle_zip(&in_memory, &paths, &opts)?;

    let saved_path: Option<PathBuf> = tauri::async_runtime::spawn_blocking(move || {
        app.dialog()
            .file()
            .set_title("Export Sanitized BBModels & Bedrock Pack (.zip)")
            .set_file_name("KaizerBBModels.zip")
            .add_filter("ZIP Archive", &["zip"])
            .blocking_save_file()
            .and_then(|p| p.into_path().ok())
    })
    .await
    .map_err(|e| e.to_string())?;

    let Some(path) = saved_path else {
        return Ok(json!({ "cancelled": true }));
    };
    std::fs::write(&path, &zip_bytes).map_err(|e| format!("Failed to write export: {}", e))?;
    Ok(json!({
        "cancelled": false,
        "path": path.to_string_lossy(),
        "bytes": zip_bytes.len(),
        "reports": reports
    }))
}

/* ══════════════════════════ Unit Tests ══════════════════════════ */

#[cfg(test)]
mod tests {
    use super::*;
    use image::{ImageBuffer, Rgba};

    fn dummy_png(w: u32, h: u32, color: [u8; 4]) -> Vec<u8> {
        let img = ImageBuffer::from_pixel(w, h, Rgba(color));
        atlas::encode_rgba_png(&img).unwrap()
    }

    fn bundle_names(zip_bytes: &[u8]) -> Vec<String> {
        let mut z = zip::ZipArchive::new(std::io::Cursor::new(zip_bytes)).unwrap();
        (0..z.len()).map(|i| z.by_index(i).unwrap().name().to_string()).collect()
    }

    #[test]
    fn proxy_bundle_also_puts_the_pack_in_kaizercore_for_the_backends() {
        let mcpack = b"PK-fake".to_vec();
        let mut opts = ConvertOptions::default();
        opts.pack_name = "kaizerj2b".into();
        opts.geyser_platform = "velocity".into();
        let zip = pack::build_server_bundle_zip(&opts, &mcpack, &json!({}), None, &Default::default(), "r", None).unwrap();
        let names = bundle_names(&zip);
        assert!(names.contains(&"plugins/geyser-velocity/packs/kaizerj2b.mcpack".to_string()), "{:?}", names);
        assert!(names.contains(&"plugins/KaizerCore/packs/kaizerj2b.mcpack".to_string()), "backend copy: {:?}", names);

        opts.geyser_platform = "spigot".into();
        let zip = pack::build_server_bundle_zip(&opts, &mcpack, &json!({}), None, &Default::default(), "r", None).unwrap();
        assert!(!bundle_names(&zip).iter().any(|n| n.starts_with("plugins/KaizerCore/packs/")),
            "Geyser on the server: one copy in Geyser's folder is enough");
    }

    #[test]
    fn converts_modern_1_21_4_3d_item_and_2d_item_offline() {
        let item_def = json!({
            "model": {
                "type": "minecraft:model",
                "model": "myns:item/ruby_sword"
            }
        });
        let model_3d = json!({
            "parent": "minecraft:item/handheld",
            "textures": {
                "blade": "myns:item/ruby_blade",
                "hilt": "myns:item/ruby_hilt"
            },
            "elements": [{
                "from": [6, 0, 6],
                "to": [10, 16, 10],
                "rotation": { "origin": [8, 8, 8], "axis": "y", "angle": 45, "rescale": true },
                "faces": {
                    "north": { "uv": [0, 0, 16, 16], "texture": "#blade", "rotation": 90 },
                    "up": { "uv": [0, 0, 16, 16], "texture": "#hilt" }
                }
            }]
        });
        let legacy_paper = json!({
            "parent": "minecraft:item/generated",
            "overrides": [{
                "predicate": { "custom_model_data": 1001 },
                "model": "myns:item/coin"
            }]
        });
        let coin_2d = json!({
            "parent": "minecraft:item/generated",
            "textures": { "layer0": "myns:item/coin" }
        });

        let vfs = PackVfs::from_entries(
            "TestPack",
            vec![
                ("pack.mcmeta".into(), b"{}".to_vec()),
                ("assets/myns/items/ruby_sword.json".into(), serde_json::to_vec(&item_def).unwrap()),
                ("assets/myns/models/item/ruby_sword.json".into(), serde_json::to_vec(&model_3d).unwrap()),
                ("assets/myns/textures/item/ruby_blade.png".into(), dummy_png(16, 16, [220, 40, 40, 255])),
                ("assets/myns/textures/item/ruby_hilt.png".into(), dummy_png(16, 16, [180, 140, 40, 255])),
                ("assets/minecraft/models/item/paper.json".into(), serde_json::to_vec(&legacy_paper).unwrap()),
                ("assets/myns/models/item/coin.json".into(), serde_json::to_vec(&coin_2d).unwrap()),
                ("assets/myns/textures/item/coin.png".into(), dummy_png(16, 16, [255, 215, 0, 255])),
            ],
        );

        let (mut session, scan) = run_scan(vfs, vec!["memory".into()], None);
        assert_eq!(scan.stats.items_count, 2);
        assert_eq!(scan.stats.items_3d, 1);
        assert_eq!(scan.stats.items_2d, 1);

        let summary = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        assert_eq!(summary.items_converted, 2);
        assert_eq!(summary.geometries_generated, 1);
        assert_eq!(summary.attachables_generated, 1);
        assert_eq!(summary.atlases_generated, 1);

        let built = session.built.as_ref().unwrap();
        assert_eq!(built.item_mappings["format_version"], 2);
        let paper_defs = built.item_mappings["items"]["minecraft:paper"]
            .as_array()
            .expect("minecraft:paper definitions");
        // Modern 1.21.4+ `myns:ruby_sword` uses `type: "definition"`, `model`, `bedrock_options.icons.default`, NO legacy CMD!
        let ruby_def = paper_defs
            .iter()
            .find(|d| d["model"] == "myns:ruby_sword")
            .expect("ruby_sword definition");
        assert_eq!(ruby_def["type"], "definition");
        assert!(ruby_def.get("custom_model_data").is_none());
        assert!(ruby_def["bedrock_options"]["icons"]["default"].is_string());
        // Legacy override translated into modern V2 `definition` + singular `predicate` (range_dispatch)
        let coin_def = paper_defs
            .iter()
            .find(|d| d["model"] == "minecraft:paper")
            .expect("coin definition");
        assert_eq!(coin_def["type"], "definition");
        assert_eq!(coin_def["predicate"]["type"], "range_dispatch");
        assert_eq!(coin_def["predicate"]["property"], "custom_model_data");
        assert_eq!(coin_def["predicate"]["threshold"], 1001.0);

        // Verify per-cube rotation sign (`-45` on Y due to Bedrock's inverted X axis) and `uv_rotation: 90` in Bedrock 1.21.0 geometry
        let geo_bytes = built
            .rp_entries
            .iter()
            .find(|(k, _)| k.ends_with(".geo.json"))
            .unwrap()
            .1;
        let geo: Value = serde_json::from_slice(geo_bytes).unwrap();
        assert_eq!(geo["format_version"], "1.21.0");
        let bones = geo["minecraft:geometry"][0]["bones"].as_array().unwrap();
        let model_bone = bones.iter().find(|b| b["name"] == "kz_z").unwrap();
        let cube = &model_bone["cubes"][0];
        assert_eq!(cube["rotation"], json!([0.0, -45.0, 0.0]));
        assert_eq!(cube["uv"]["north"]["uv_rotation"], 90);
    }

    /// 26.x models (Nexo writes every pack this way) give the element angle per axis
    /// (`"x": 22.5`) instead of `axis` + `angle`; before this the rotation was dropped and
    /// rotated parts came out flat ("exploded" bows and staffs).
    #[test]
    fn per_axis_element_rotation_is_read_like_axis_angle() {
        use super::model::parse_element_rotation;
        let classic = parse_element_rotation(&json!({ "origin": [8, 8, 8], "axis": "z", "angle": -22.5 })).unwrap();
        let per_axis = parse_element_rotation(&json!({ "origin": [8, 8, 8], "x": 0, "y": 0, "z": -22.5 })).unwrap();
        assert_eq!((classic.axis, classic.angle), (per_axis.axis, per_axis.angle));
        assert_eq!(per_axis.origin, [8.0, 8.0, 8.0]);
        assert!(parse_element_rotation(&json!({ "origin": [8, 8, 8], "x": 0, "y": 0, "z": 0 })).is_none());

        let item_def = json!({ "model": { "type": "minecraft:model", "model": "myns:item/staff" } });
        let model = json!({
            "textures": { "0": "myns:item/staff" },
            "elements": [
                { "from": [7, 0, 7], "to": [9, 16, 9], "rotation": { "origin": [8, 8, 8], "x": 22.5, "y": 0, "z": 0 },
                  "faces": { "north": { "uv": [0, 0, 2, 16], "texture": "#0" } } },
                { "from": [7, 0, 7], "to": [9, 16, 9], "rotation": { "origin": [8, 8, 8], "x": 0, "y": -45, "z": 0 },
                  "faces": { "north": { "uv": [0, 0, 2, 16], "texture": "#0" } } },
                { "from": [7, 0, 7], "to": [9, 16, 9], "rotation": { "origin": [8, 8, 8], "x": 0, "y": 0, "z": 45 },
                  "faces": { "north": { "uv": [0, 0, 2, 16], "texture": "#0" } } }
            ]
        });
        let vfs = PackVfs::from_entries(
            "PerAxis",
            vec![
                ("pack.mcmeta".into(), b"{}".to_vec()),
                ("assets/myns/items/staff.json".into(), serde_json::to_vec(&item_def).unwrap()),
                ("assets/myns/models/item/staff.json".into(), serde_json::to_vec(&model).unwrap()),
                ("assets/myns/textures/item/staff.png".into(), dummy_png(16, 16, [120, 60, 200, 255])),
            ],
        );
        let (mut session, _) = run_scan(vfs, vec!["memory".into()], None);
        run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();
        let geo_bytes = &built.rp_entries.iter().find(|(k, _)| k.ends_with(".geo.json")).unwrap().1;
        let geo: Value = serde_json::from_slice(geo_bytes).unwrap();
        let bone = geo["minecraft:geometry"][0]["bones"].as_array().unwrap().iter().find(|b| b["name"] == "kz_z").unwrap().clone();
        let rots: Vec<Value> = bone["cubes"].as_array().unwrap().iter().map(|c| c["rotation"].clone()).collect();
        // Same Java -> Bedrock signs as `axis` + `angle`: X and Y flip, Z keeps its sign.
        assert_eq!(rots, vec![json!([-22.5, 0.0, 0.0]), json!([0.0, 45.0, 0.0]), json!([0.0, 0.0, 45.0])]);
    }

    #[test]
    fn converts_multi_char_bitmap_font_into_16x16_glyph_sheet() {
        let font_json = json!({
            "providers": [
                {
                    "type": "bitmap",
                    "file": "myns:font/icons.png",
                    "ascent": 7,
                    "height": 8,
                    "chars": ["\u{E001}\u{E002}"]
                },
                {
                    "type": "bitmap",
                    "file": "myns:font/latin_text.png",
                    "ascent": 7,
                    "height": 8,
                    "chars": ["\u{0157}\u{0160}"]
                }
            ]
        });
        let vfs = PackVfs::from_entries(
            "FontPack",
            vec![
                ("assets/myns/font/default.json".into(), serde_json::to_vec(&font_json).unwrap()),
                ("assets/myns/textures/font/icons.png".into(), dummy_png(32, 16, [0, 200, 255, 255])),
                ("assets/myns/textures/font/latin_text.png".into(), dummy_png(32, 16, [255, 255, 255, 255])),
            ],
        );
        let mut diag = Vec::new();
        let fonts = assets::convert_fonts(&vfs, &mut diag);
        // Only PUA emojis (`U+E001`, `U+E002`) are extracted; Latin Extended text letters (`U+0157`, `U+0160`) are skipped!
        assert_eq!(fonts.glyph_count, 2);
        assert!(fonts.glyph_sheets.contains_key("font/glyph_E0.png"));
        assert!(!fonts.glyph_sheets.contains_key("font/glyph_01.png"));
    }

    #[test]
    fn converts_animated_3d_texture_with_exact_frametime() {
        let item_def = json!({
            "model": { "type": "minecraft:model", "model": "myns:item/flame_orb" }
        });
        let model_3d = json!({
            "textures": { "flame": "myns:item/flame" },
            "elements": [{
                "from": [2, 2, 2], "to": [14, 14, 14],
                "faces": { "north": { "uv": [0, 0, 16, 16], "texture": "#flame" } }
            }]
        });
        let mcmeta = json!({ "animation": { "frametime": 3 } });
        let vfs = PackVfs::from_entries(
            "AnimPack",
            vec![
                ("assets/myns/items/flame_orb.json".into(), serde_json::to_vec(&item_def).unwrap()),
                ("assets/myns/models/item/flame_orb.json".into(), serde_json::to_vec(&model_3d).unwrap()),
                ("assets/myns/textures/item/flame.png".into(), dummy_png(16, 64, [255, 100, 0, 255])),
                ("assets/myns/textures/item/flame.png.mcmeta".into(), serde_json::to_vec(&mcmeta).unwrap()),
            ],
        );

        let (mut session, _) = run_scan(vfs, vec!["memory".into()], None);
        let summary = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        assert_eq!(summary.animated_layers, 1);

        let built = session.built.as_ref().unwrap();
        // Single unified `geometry.default` (zero detached `_anim_0.geo.json` overlay!)
        assert!(!built.rp_entries.keys().any(|k| k.contains("_anim_0.geo.json")));
        let rc_bytes = built
            .rp_entries
            .iter()
            .find(|(k, _)| k.contains("_af_default_4_3_") && k.ends_with(".render_controllers.json"))
            .unwrap()
            .1;
        let rc_str = std::str::from_utf8(rc_bytes).unwrap();
        // 4 frames @ 3 ticks/frame = 20/3 = 6.6667 fps, modulo 4 baked directly on `geometry.default`
        let rc_json: Value = serde_json::from_slice(rc_bytes).unwrap();
        let rc_body = rc_json["render_controllers"].as_object().unwrap().values().next().unwrap();
        assert_eq!(rc_body["geometry"], "geometry.default");
        assert!(rc_str.contains("math.mod(math.floor(q.life_time * 6.6667), 4)"));
    }

    #[test]
    fn compresses_tight_baked_animated_atlas_on_single_render_controller() {
        // Mixed static (256x256) + 4-frame animated strip (16x64):
        // Must stay on ONE geometry + ONE render controller (Bedrock only animates render_controllers[0]!)
        // while using tight non-power-of-two atlas dimensions, Adaptive PNG compression, and frame-hash dedup!
        let mut strip_img = image::RgbaImage::new(16, 64);
        for f in 0..4u32 {
            // Make frame 2 identical to frame 0 to verify frame-hash deduplication!
            let color = if f == 0 || f == 2 {
                image::Rgba([255, 100, 0, 255])
            } else {
                image::Rgba([(f * 80) as u8, 255, 255, 255])
            };
            for y in (f * 16)..((f + 1) * 16) {
                for x in 0..16 {
                    strip_img.put_pixel(x, y, color);
                }
            }
        }
        let strip_png = atlas::encode_rgba_png(&strip_img).unwrap();
        let mcmeta = json!({ "animation": { "frametime": 2 } });

        let sword_def = json!({ "model": { "type": "minecraft:model", "model": "myns:item/glow_sword" } });
        let sword_model = json!({
            "textures": { "body": "myns:item/sword_body", "glow": "myns:item/shared_glow" },
            "elements": [
                {
                    "from": [6, 0, 6], "to": [10, 14, 10],
                    "faces": { "north": { "uv": [0, 0, 16, 16], "texture": "#body" } }
                },
                {
                    "from": [5, 10, 5], "to": [11, 16, 11],
                    "faces": { "north": { "uv": [0, 0, 16, 16], "texture": "#glow" } }
                }
            ]
        });

        let vfs = PackVfs::from_entries(
            "TightBakedAnimPack",
            vec![
                ("assets/myns/items/glow_sword.json".into(), serde_json::to_vec(&sword_def).unwrap()),
                ("assets/myns/models/item/glow_sword.json".into(), serde_json::to_vec(&sword_model).unwrap()),
                ("assets/myns/textures/item/sword_body.png".into(), dummy_png(256, 256, [120, 120, 140, 255])),
                ("assets/myns/textures/item/shared_glow.png".into(), strip_png),
                ("assets/myns/textures/item/shared_glow.png.mcmeta".into(), serde_json::to_vec(&mcmeta).unwrap()),
            ],
        );

        let (mut session, _) = run_scan(vfs, vec!["memory".into()], None);
        let summary = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        assert_eq!(summary.animated_layers, 1);

        let built = session.built.as_ref().unwrap();
        let zmodel_pngs: Vec<(&String, &Vec<u8>)> = built
            .rp_entries
            .iter()
            .filter(|(k, _)| k.starts_with("textures/zmodels/") && k.ends_with(".png"))
            .collect();
        // Frame 0 & frame 2 are identical -> deduplicated to 3 unique PNGs instead of 4!
        assert_eq!(zmodel_pngs.len(), 3, "Expected 3 deduplicated baked frame PNGs");
        // Tight non-power-of-two dimensions: 256+4 + 16+4 = 280x260 (NOT bloated 512x512!)
        let (w, h) = atlas::png_dimensions_fast(zmodel_pngs[0].1).unwrap();
        assert!(w <= 300 && h <= 300, "Expected tight non-pow2 atlas, got {}x{}", w, h);
        // Compact PNG compression: 280x260 flat sheet should be < 2 KB!
        assert!(zmodel_pngs[0].1.len() < 4096, "Expected compressed PNG, got {} bytes", zmodel_pngs[0].1.len());

        // Single render controller on `geometry.default` (100% animation-locked in Bedrock!)
        let att_bytes = built
            .rp_entries
            .iter()
            .find(|(k, _)| k.starts_with("attachables/") && k.ends_with(".attachable.json"))
            .unwrap()
            .1;
        let att: Value = serde_json::from_slice(att_bytes).unwrap();
        let rcs = att["minecraft:attachable"]["description"]["render_controllers"].as_array().unwrap();
        assert_eq!(rcs.len(), 1);
    }

    #[test]
    fn generates_bedrock_chest_screen_json_and_separates_gui_from_emoji() {
        let font_json = json!({
            "providers": [
                { "type": "bitmap", "file": "myns:font/smile.png", "ascent": 7, "height": 8, "chars": ["\u{E001}"] },
                { "type": "bitmap", "file": "myns:gui/shop_menu.png", "ascent": 20, "height": 222, "chars": ["\u{E100}"] }
            ]
        });
        let vfs = PackVfs::from_entries(
            "GuiEmojiPack",
            vec![
                ("assets/myns/font/default.json".into(), serde_json::to_vec(&font_json).unwrap()),
                ("assets/myns/textures/font/smile.png".into(), dummy_png(16, 16, [255, 220, 0, 255])),
                ("assets/myns/textures/gui/shop_menu.png".into(), dummy_png(256, 256, [30, 30, 50, 255])),
            ],
        );
        let mut diag = Vec::new();
        let glyphs = extract_font_glyphs(&vfs, &mut diag);
        assert_eq!(glyphs.len(), 2);
        assert!(!glyphs[&0xE001].is_gui_candidate);
        assert!(glyphs[&0xE001].include_as_emoji);
        assert!(glyphs[&0xE100].is_gui_candidate);
        assert!(!glyphs[&0xE100].include_as_emoji);

        let png_b64 = format!(
            "data:image/png;base64,{}",
            base64::engine::general_purpose::STANDARD.encode(dummy_png(176, 220, [40, 40, 60, 255]))
        );
        let entries = vec![ChestGuiEntry {
            id: "shop_menu".into(),
            name: "Shop Menu".into(),
            symbol: "\u{E100}".into(),
            hex: "U+E100".into(),
            slots: 54,
            offset_x: 0,
            offset_y: -12,
            width: 176,
            height: 220,
            layer: 12,
            alpha: 1.0,
            strip_from_title: true,
            image_data_url: png_b64,
        }];
        let (chest_json, textures) = build_chest_screen_json(&entries);
        assert_eq!(chest_json["namespace"], "chest");
        assert!(chest_json.get("kz_gui_shop_menu").is_some());
        assert_eq!(chest_json["kz_gui_shop_menu"]["offset"], json!([0, -12]));
        assert_eq!(textures.len(), 1);
        assert!(chest_json["chest_label"]["text"]
            .as_str()
            .unwrap()
            .contains('\u{E100}'));
    }

    #[test]
    fn extracts_gui_positions_from_plugin_menu_configs_and_space_fonts() {
        let font_json = json!({
            "providers": [
                {
                    "type": "space",
                    "advances": {
                        "\u{F808}": -8,
                        "\u{F809}": -16
                    }
                },
                {
                    "type": "bitmap",
                    "file": "myns:gui/jobs_menu.png",
                    "ascent": 18,
                    "height": 222,
                    "chars": ["\u{E035}"]
                },
                {
                    "type": "bitmap",
                    "file": "myns:gui/forge_menu.png",
                    "ascent": 12,
                    "height": 170,
                    "chars": ["\u{E036}"]
                }
            ]
        });
        let ia_font_yaml = r#"
info:
  namespace: myns
font_images:
  jobs_menu:
    path: gui/jobs_menu.png
    y_position: 18
    scale_ratio: 222
"#;
        let dm_menu_yaml = r#"
menu_title: '&f:offset_-16::myns:jobs_menu:'
size: 54
"#;
        let raw_unicode_menu_yaml = "title: \"&f\u{F808}\u{E036}\"\nrows: 4\n";

        let vfs = PackVfs::from_entries(
            "ConfigHintPack",
            vec![
                ("assets/myns/font/default.json".into(), serde_json::to_vec(&font_json).unwrap()),
                ("assets/myns/textures/gui/jobs_menu.png".into(), dummy_png(256, 256, [30, 30, 30, 255])),
                ("assets/myns/textures/gui/forge_menu.png".into(), dummy_png(256, 256, [40, 40, 40, 255])),
            ],
        );

        let mut diag = Vec::new();
        let glyphs = extract_font_glyphs(&vfs, &mut diag);
        let spaces = extract_space_advances(&vfs);
        assert_eq!(spaces.get(&'\u{F808}'), Some(&-8));
        assert_eq!(spaces.get(&'\u{F809}'), Some(&-16));

        let yamls = vec![
            ("plugins/ItemsAdder/contents/myns/configs/guis.yml".into(), ia_font_yaml.into()),
            ("plugins/DeluxeMenus/gui_menus/jobs.yml".into(), dm_menu_yaml.into()),
            ("plugins/Forge/gui.yml".into(), raw_unicode_menu_yaml.into()),
        ];
        let hints = extract_gui_config_hints(&yamls, &glyphs, &spaces);

        let jobs_hint = hints.get(&0xE035).expect("jobs_menu hint matched");
        assert_eq!(jobs_hint.shift_x, Some(-16));
        assert_eq!(jobs_hint.slots, Some(54));

        let forge_hint = hints.get(&0xE036).expect("forge_menu raw unicode hint matched");
        assert_eq!(forge_hint.shift_x, Some(-8));
        assert_eq!(forge_hint.slots, Some(36));
    }

    #[test]
    fn builds_spec_compliant_geyser_v2_groups_and_predicates_without_legacy_cmd() {
        let modern_paper = json!({
            "model": {
                "type": "minecraft:select",
                "property": "minecraft:custom_model_data",
                "cases": [
                    { "when": "ticket_gold", "model": { "type": "minecraft:model", "model": "myns:item/gold_ticket" } },
                    { "when": "ticket_vip", "model": { "type": "minecraft:model", "model": "myns:item/vip_ticket" } }
                ]
            }
        });
        let ticket_model = json!({
            "parent": "minecraft:item/generated",
            "textures": { "layer0": "myns:item/ticket" }
        });
        let vfs = PackVfs::from_entries(
            "V2GroupPack",
            vec![
                ("assets/minecraft/items/paper.json".into(), serde_json::to_vec(&modern_paper).unwrap()),
                ("assets/myns/models/item/gold_ticket.json".into(), serde_json::to_vec(&ticket_model).unwrap()),
                ("assets/myns/models/item/vip_ticket.json".into(), serde_json::to_vec(&ticket_model).unwrap()),
                ("assets/myns/textures/item/ticket.png".into(), dummy_png(16, 16, [255, 200, 40, 255])),
            ],
        );

        let (mut session, scan) = run_scan(vfs, vec!["memory".into()], None);
        assert_eq!(scan.stats.items_count, 2);

        let _ = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();
        let paper_arr = built.item_mappings["items"]["minecraft:paper"].as_array().unwrap();
        assert_eq!(paper_arr.len(), 1);
        let grp = &paper_arr[0];
        assert_eq!(grp["type"], "group");
        assert_eq!(grp["model"], "minecraft:paper");
        let defs = grp["definitions"].as_array().unwrap();
        assert_eq!(defs.len(), 2);
        for d in defs {
            assert_eq!(d["type"], "definition");
            assert!(d.get("model").is_none());
            assert!(d.get("custom_model_data").is_none());
            assert_eq!(d["predicate"]["type"], "match");
            assert_eq!(d["predicate"]["property"], "custom_model_data");
            assert!(d["bedrock_options"]["icons"]["default"].is_string());
        }
    }

    #[test]
    fn resolves_vanilla_default_textures_and_models_without_polluting_discovery() {
        let item_def = json!({
            "model": { "type": "minecraft:model", "model": "myns:item/iron_crate" }
        });
        let crate_model = json!({
            "textures": {
                "wood": "minecraft:block/oak_planks",
                "trim": "myns:item/crate_trim"
            },
            "elements": [{
                "from": [0, 0, 0], "to": [16, 16, 16],
                "faces": {
                    "north": { "uv": [0, 0, 16, 16], "texture": "#wood" },
                    "up": { "uv": [0, 0, 16, 16], "texture": "#trim" }
                }
            }]
        });
        let mut vfs = PackVfs::from_entries(
            "VanillaFallbackPack",
            vec![
                ("assets/myns/items/iron_crate.json".into(), serde_json::to_vec(&item_def).unwrap()),
                ("assets/myns/models/item/iron_crate.json".into(), serde_json::to_vec(&crate_model).unwrap()),
                ("assets/myns/textures/item/crate_trim.png".into(), dummy_png(16, 16, [200, 180, 60, 255])),
            ],
        );
        let vanilla = Arc::new(VanillaAssets::from_entries(
            "1.21.4.jar",
            vec![
                ("assets/minecraft/textures/block/oak_planks.png".into(), dummy_png(16, 16, [160, 120, 70, 255])),
                ("assets/minecraft/models/item/stick.json".into(), br#"{"parent":"minecraft:item/handheld"}"#.to_vec()),
            ],
        ));
        vfs.set_vanilla(Some(vanilla));

        // Vanilla texture resolves via fallback, while vanilla models do NOT show up as custom pack items!
        assert!(vfs.get_texture("minecraft:block/oak_planks").is_some());
        let (mut session, scan) = run_scan(vfs, vec!["memory".into()], None);
        assert_eq!(scan.stats.items_count, 1);
        let summary = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        assert_eq!(summary.items_converted, 1);
        assert_eq!(summary.atlases_generated, 1);
    }

    #[test]
    fn skips_bow_pulling_conflicts_and_invalid_dyeable_default_color() {
        let bow_def = json!({
            "model": {
                "type": "minecraft:range_dispatch",
                "property": "minecraft:custom_model_data",
                "entries": [{
                    "threshold": 10000,
                    "model": {
                        "type": "minecraft:condition",
                        "property": "minecraft:using_item",
                        "on_true": {
                            "type": "minecraft:range_dispatch",
                            "property": "minecraft:use_duration",
                            "entries": [
                                { "threshold": 0.0, "model": { "type": "minecraft:model", "model": "myns:item/bow_p0" } },
                                { "threshold": 0.65, "model": { "type": "minecraft:model", "model": "myns:item/bow_p1" } }
                            ]
                        },
                        "on_false": {
                            "type": "minecraft:model",
                            "model": "myns:item/bow_idle",
                            "tints": [{ "type": "minecraft:dye" }]
                        }
                    }
                }]
            }
        });
        let m2d = json!({
            "parent": "minecraft:item/generated",
            "textures": { "layer0": "myns:item/bow" }
        });
        let vfs = PackVfs::from_entries(
            "BowNoConflictPack",
            vec![
                ("assets/minecraft/items/bow.json".into(), serde_json::to_vec(&bow_def).unwrap()),
                ("assets/myns/models/item/bow_idle.json".into(), serde_json::to_vec(&m2d).unwrap()),
                ("assets/myns/models/item/bow_p0.json".into(), serde_json::to_vec(&m2d).unwrap()),
                ("assets/myns/models/item/bow_p1.json".into(), serde_json::to_vec(&m2d).unwrap()),
                ("assets/myns/textures/item/bow.png".into(), dummy_png(16, 16, [180, 120, 40, 255])),
            ],
        );

        let (mut session, _) = run_scan(vfs, vec!["memory".into()], None);
        let _ = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();
        let bow_arr = built.item_mappings["items"]["minecraft:bow"].as_array().unwrap();
        // Exactly 1 mapping (no duplicate pulling_0/pulling_1 predicate conflicts!)
        assert_eq!(bow_arr.len(), 1);
        assert_eq!(bow_arr[0]["type"], "definition");
        assert!(bow_arr[0]["bedrock_options"].get("dyeable").is_none());
    }

    #[test]
    fn emits_static_numeric_4bone_display_animations_for_weapons_and_wings() {
        let axe_item = json!({
            "model": { "type": "minecraft:model", "model": "myns:item/custom_axe" }
        });
        let wings_item = json!({
            "model": { "type": "minecraft:model", "model": "myns:item/sky_wings" }
        });
        let axe_model = json!({
            "textures": { "0": "myns:item/tex" },
            "elements": [{
                "from": [7, 0, 7], "to": [9, 28, 9],
                "faces": { "north": { "uv": [0, 0, 16, 16], "texture": "#0" } }
            }],
            "display": {
                "thirdperson_righthand": { "translation": [0, 3, 0.75] },
                "firstperson_righthand": { "rotation": [-5, 0, 0], "translation": [2.25, 2, 0.25], "scale": [0.7, 0.7, 0.7] }
            }
        });
        let wings_model = json!({
            "textures": { "0": "myns:item/tex" },
            "elements": [{
                "from": [-16, -4, 5], "to": [32, 20, 10],
                "faces": { "north": { "uv": [0, 0, 16, 16], "texture": "#0" } }
            }],
            "display": {
                "thirdperson_lefthand": { "rotation": [67.75, 0, 0], "translation": [-5.5, -9.5, 10] },
                "head": { "translation": [0, -50, 13.5], "scale": [2, 2, 2] }
            }
        });
        let vfs = PackVfs::from_entries(
            "HoldAndWingsPack",
            vec![
                ("assets/myns/items/custom_axe.json".into(), serde_json::to_vec(&axe_item).unwrap()),
                ("assets/myns/items/sky_wings.json".into(), serde_json::to_vec(&wings_item).unwrap()),
                ("assets/myns/models/item/custom_axe.json".into(), serde_json::to_vec(&axe_model).unwrap()),
                ("assets/myns/models/item/sky_wings.json".into(), serde_json::to_vec(&wings_model).unwrap()),
                ("assets/myns/textures/item/tex.png".into(), dummy_png(16, 16, [120, 180, 255, 255])),
            ],
        );

        let (mut session, _) = run_scan(vfs, vec!["memory".into()], None);
        let _ = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();

        let anim_bytes = built
            .rp_entries
            .get("animations/kaizer_j2b.animation.json")
            .expect("static animation file generated");
        let anim_json: Value = serde_json::from_slice(anim_bytes).unwrap();
        let anims = anim_json["animations"].as_object().unwrap();
        assert!(anims.contains_key("animation.kaizer_j2b.disable"));

        // Verify attachables use format_version 1.10.0, no scripts.initialize, and exact static numeric animations
        let mut saw_wings = false;
        let mut saw_axe = false;
        for (item_key, (geo_opt, att_opt)) in &built.item_artifacts {
            let geo_json: Value = serde_json::from_slice(&built.rp_entries[geo_opt.as_ref().unwrap()]).unwrap();
            let bones = geo_json["minecraft:geometry"][0]["bones"].as_array().unwrap();
            assert_eq!(bones.len(), 4);
            assert_eq!(bones[0]["name"], "kz_root");
            assert_eq!(bones[0]["pivot"], json!([0.0, 8.0, 0.0]));
            assert_eq!(bones[3]["name"], "kz_z");

            let att_json: Value = serde_json::from_slice(&built.rp_entries[att_opt.as_ref().unwrap()]).unwrap();
            assert_eq!(att_json["format_version"], "1.10.0");
            let desc = &att_json["minecraft:attachable"]["description"];
            assert!(desc["scripts"].get("initialize").is_none());

            if item_key.contains("sky_wings") {
                saw_wings = true;
                let tp_o_id = desc["animations"]["thirdperson_off_hand"].as_str().unwrap();
                let tp_o = &anims[tp_o_id]["bones"];
                assert_eq!(tp_o["kz_root"]["rotation"], json!([90.0, 0.0, 0.0]));
                assert_eq!(tp_o["kz_root"]["position"], json!([0.0, 13.0, -3.0]));
                assert_eq!(tp_o["kz_x"]["position"], json!([-5.5, -9.5, 10.0]));
                assert_eq!(tp_o["kz_x"]["rotation"], json!([-67.75, 0.0, 0.0]));

                let tp_h_id = desc["animations"]["thirdperson_head"].as_str().unwrap();
                let tp_h = &anims[tp_h_id]["bones"];
                assert_eq!(tp_h["kz_root"]["position"], json!([0.0, 19.9, 0.0]));
                assert_eq!(tp_h["kz_x"]["position"], json!([0.0, -31.25, 8.4375]));
                assert_eq!(tp_h["kz_x"]["scale"], json!([1.25, 1.25, 1.25]));

                // Back cosmetics auto-hide in 1st-person offhand & head
                assert_eq!(desc["animations"]["firstperson_off_hand"], "animation.kaizer_j2b.disable");
                assert_eq!(desc["animations"]["firstperson_head"], "animation.kaizer_j2b.disable");
            } else if item_key.contains("custom_axe") {
                saw_axe = true;
                let tp_m_id = desc["animations"]["thirdperson_main_hand"].as_str().unwrap();
                let tp_m = &anims[tp_m_id]["bones"];
                assert_eq!(tp_m["kz_root"]["rotation"], json!([90.0, 0.0, 0.0]));
                assert_eq!(tp_m["kz_root"]["position"], json!([0.0, 13.0, -3.0]));
                assert_eq!(tp_m["kz_x"]["position"], json!([0.0, 3.0, 0.75]));

                let fp_m_id = desc["animations"]["firstperson_main_hand"].as_str().unwrap();
                let fp_m = &anims[fp_m_id]["bones"];
                assert_eq!(fp_m["kz_root"]["rotation"], json!([90.0, 60.0, -40.0]));
                assert_eq!(fp_m["kz_root"]["position"], json!([0.0, 15.0, 2.0]));
                assert_eq!(fp_m["kz_x"]["position"], json!([-2.25, 2.0, 0.25]));
                assert_eq!(fp_m["kz_x"]["rotation"], json!([5.0, 0.0, 0.0]));
                assert_eq!(fp_m["kz_x"]["scale"], json!([0.7, 0.7, 0.7]));

                // Inside kaizer:item_display the hand transform is dropped (Java item displays use none)
                let disp_id = desc["animations"]["thirdperson_display"].as_str().unwrap();
                let disp = &anims[disp_id]["bones"];
                assert_eq!(disp["kz_root"]["rotation"], json!([90.0, 0.0, 0.0]));
                assert!(disp.get("kz_x").map_or(true, |b| b.get("position").is_none()));
                let scripts = &desc["scripts"];
                assert!(scripts["pre_animation"].to_string().contains("!v.kz_disp"));
                assert!(scripts["animate"].to_string().contains("thirdperson_display"));
            }
        }
        assert!(saw_wings && saw_axe);
    }

    #[test]
    fn mirrors_left_hand_wing_rotation_fixes_armor_layers_and_array_shield_rc() {
        let wing_item = json!({
            "model": { "type": "minecraft:model", "model": "demo_wings:wing" }
        });
        let wing_model = json!({
            "textures": { "0": "demo_wings:item/tex" },
            "elements": [{
                "from": [0, 3, -16], "to": [30, 25, 32],
                "rotation": { "angle": 22.5, "axis": "y", "origin": [8, 12, 8] },
                "faces": { "north": { "uv": [0, 0, 16, 16], "texture": "#0" } }
            }],
            "display": {
                "thirdperson_lefthand": { "rotation": [68.75, 90, 0], "translation": [-6, -17.75, 3.25], "scale": [2.14, 2.14, 2.14] },
                "head": { "rotation": [0, -90, 0], "translation": [0.25, -71.25, 18.5], "scale": [3.3, 3.3, 3.3] }
            }
        });
        let armor_item = json!({
            "model": {
                "type": "minecraft:range_dispatch",
                "property": "minecraft:custom_model_data",
                "entries": [{
                    "threshold": 10001,
                    "model": { "type": "minecraft:model", "model": "demo_armor_set:item/auto/rubychestplate" }
                }]
            }
        });
        let armor_model = json!({
            "parent": "minecraft:item/generated",
            "textures": { "layer0": "demo_armor_set:armor/ruby_chestplate_icon" }
        });
        let armor_equip = json!({
            "layers": {
                "humanoid": [{ "texture": "demo_armor_set:rubyarmor" }],
                "humanoid_leggings": [{ "texture": "demo_armor_set:rubyarmor" }]
            }
        });
        let shield_item = json!({
            "model": {
                "type": "minecraft:range_dispatch",
                "property": "minecraft:custom_model_data",
                "entries": [{
                    "threshold": 10000,
                    "model": {
                        "type": "minecraft:condition",
                        "property": "minecraft:using_item",
                        "on_true": { "type": "minecraft:model", "model": "myns:item/shield_blk" },
                        "on_false": { "type": "minecraft:model", "model": "myns:item/shield_idle" }
                    }
                }]
            }
        });
        let shield_model = json!({
            "textures": { "0": "demo_wings:item/tex" },
            "elements": [{
                "from": [2, 0, 7], "to": [14, 20, 9],
                "faces": { "north": { "uv": [0, 0, 16, 16], "texture": "#0" } }
            }]
        });

        let vfs = PackVfs::from_entries(
            "WingsArmorShieldPack",
            vec![
                ("assets/demo_wings/items/wing.json".into(), serde_json::to_vec(&wing_item).unwrap()),
                ("assets/demo_wings/models/wing.json".into(), serde_json::to_vec(&wing_model).unwrap()),
                ("assets/demo_wings/textures/item/tex.png".into(), dummy_png(16, 16, [255, 200, 30, 255])),
                ("assets/minecraft/items/netherite_chestplate.json".into(), serde_json::to_vec(&armor_item).unwrap()),
                ("assets/demo_armor_set/models/item/auto/rubychestplate.json".into(), serde_json::to_vec(&armor_model).unwrap()),
                ("assets/demo_armor_set/textures/armor/ruby_chestplate_icon.png".into(), dummy_png(16, 16, [60, 140, 255, 255])),
                ("overlay_1_21_4/assets/demo_armor_set/equipment/rubyarmor.json".into(), serde_json::to_vec(&armor_equip).unwrap()),
                ("overlay_1_21_2/assets/demo_armor_set/textures/entity/equipment/humanoid/rubyarmor.png".into(), dummy_png(64, 32, [60, 140, 255, 255])),
                ("assets/minecraft/items/shield.json".into(), serde_json::to_vec(&shield_item).unwrap()),
                ("assets/myns/models/item/shield_idle.json".into(), serde_json::to_vec(&shield_model).unwrap()),
                ("assets/myns/models/item/shield_blk.json".into(), serde_json::to_vec(&shield_model).unwrap()),
            ],
        );

        let (mut session, _) = run_scan(vfs, vec!["memory".into()], None);
        let summary = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();

        // 1. Left-hand wing with Java Y=+90 negates ry for leftHand (matching head Y=-90) -> BOTH map to Bedrock +90 deg!
        let anim_json: Value = serde_json::from_slice(&built.rp_entries["animations/kaizer_j2b.animation.json"]).unwrap();
        let wing_att_path = built
            .item_artifacts
            .iter()
            .find(|(k, _)| k.contains("demo_wings:wing"))
            .unwrap()
            .1
            .1
            .as_ref()
            .unwrap();
        let wing_att: Value = serde_json::from_slice(&built.rp_entries[wing_att_path]).unwrap();
        let tp_o_id = wing_att["minecraft:attachable"]["description"]["animations"]["thirdperson_off_hand"].as_str().unwrap();
        let tp_h_id = wing_att["minecraft:attachable"]["description"]["animations"]["thirdperson_head"].as_str().unwrap();
        assert_eq!(anim_json["animations"][tp_o_id]["bones"]["kz_y"]["rotation"], json!([0.0, 90.0, 0.0]));
        assert_eq!(anim_json["animations"][tp_h_id]["bones"]["kz_y"]["rotation"], json!([0.0, 90.0, 0.0]));

        // 1b. Wing cube Y-axis rotation negates angle (`[0, -22.5, 0]`) to keep wing hinges connected in Bedrock!
        let wing_geo_path = built
            .item_artifacts
            .iter()
            .find(|(k, _)| k.contains("demo_wings:wing"))
            .unwrap()
            .1
            .0
            .as_ref()
            .unwrap();
        let wing_geo: Value = serde_json::from_slice(&built.rp_entries[wing_geo_path]).unwrap();
        let wing_cube_rot = &wing_geo["minecraft:geometry"][0]["bones"][3]["cubes"][0]["rotation"];
        assert_eq!(*wing_cube_rot, json!([0.0, -22.5, 0.0]));

        // 2. Custom armor without underscore separator (`rubychestplate` -> `rubyarmor`) matches & emits valid Bedrock armor attachable
        assert_eq!(summary.armor_attachables, 1);
        let armor_att_path = built
            .item_artifacts
            .iter()
            .find(|(k, _)| k.contains("rubychestplate"))
            .unwrap()
            .1
            .1
            .as_ref()
            .unwrap();
        let armor_att: Value = serde_json::from_slice(&built.rp_entries[armor_att_path]).unwrap();
        let armor_desc = &armor_att["minecraft:attachable"]["description"];
        assert!(!armor_desc["identifier"].as_str().unwrap().ends_with(".player"));
        assert_eq!(armor_desc["materials"]["default"], "armor");
        assert_eq!(armor_desc["scripts"]["parent_setup"], "variable.chest_layer_visible = 0.0;");

        // 3. Shield uses plain-string static-geometry render controller (`controller.render.item_default`, zero `arrays.geometries`),
        //    clean unconditional 1st-person slot animations (no `v.is_blocking` in `pre_animation`!), AND `player.animation_controllers.json`!
        let shield_att_path = built
            .item_artifacts
            .iter()
            .find(|(k, _)| k.contains("shield_idle"))
            .unwrap()
            .1
            .1
            .as_ref()
            .unwrap();
        let shield_att: Value = serde_json::from_slice(&built.rp_entries[shield_att_path]).unwrap();
        let shield_desc = &shield_att["minecraft:attachable"]["description"];
        let shield_rcs = shield_desc["render_controllers"].as_array().unwrap();
        assert_eq!(shield_rcs.len(), 1);
        assert_eq!(shield_rcs[0], json!("controller.render.kaizer_j2b_item_default"));
        let default_rc: Value = serde_json::from_slice(
            &built.rp_entries["render_controllers/kaizer_j2b_item_default.render_controllers.json"]
        ).unwrap();
        assert!(default_rc["render_controllers"]["controller.render.kaizer_j2b_item_default"].get("overlay_color").is_some());
        let shield_pre = shield_desc["scripts"]["pre_animation"].to_string();
        assert!(!shield_pre.contains("is_blocking"));
        assert_eq!(
            shield_desc["scripts"]["animate"][3],
            json!({ "firstperson_main_hand": "v.main_hand && c.is_first_person" })
        );
        assert_eq!(
            shield_desc["scripts"]["animate"][4],
            json!({ "firstperson_off_hand": "v.off_hand && c.is_first_person" })
        );
        let pac_bytes = built
            .rp_entries
            .get("animation_controllers/player.animation_controllers.json")
            .expect("player.animation_controllers.json generated for custom shield");
        let pac_str = std::str::from_utf8(pac_bytes).unwrap();
        assert!(pac_str.contains(shield_desc["identifier"].as_str().unwrap()));
        assert!(pac_str.contains("shield_block_main_hand"));
        assert!(pac_str.contains("controller.animation.player.crossbow"));
        let pfp_str = std::str::from_utf8(
            built
                .rp_entries
                .get("animations/player.first_person.animation.json")
                .expect("player.first_person.animation.json generated"),
        )
        .unwrap();
        assert!(pfp_str.contains("animation.player.first_person.shield_block"));
        assert!(pfp_str.contains(shield_desc["identifier"].as_str().unwrap()));
    }

    #[test]
    fn skips_ia_internal_helpers_and_reads_special_base() {
        let helper = json!({ "model": { "type": "minecraft:model", "model": "_iainternal:item/humanoid_equipment_x" } });
        let special_item = json!({
            "model": {
                "type": "minecraft:special",
                "base": "myns:item/relic_base",
                "model": { "type": "minecraft:trident" }
            }
        });
        let base_model = json!({
            "parent": "minecraft:item/generated",
            "textures": { "layer0": "myns:item/relic" }
        });
        let vfs = PackVfs::from_entries(
            "IaInternalPack",
            vec![
                ("assets/_iainternal/items/player_model_head.json".into(), serde_json::to_vec(&helper).unwrap()),
                ("assets/_iainternal/items/humanoid_equipment_x.json".into(), serde_json::to_vec(&helper).unwrap()),
                ("assets/_iainternal/models/item/humanoid_equipment_x.json".into(), serde_json::to_vec(&base_model).unwrap()),
                ("assets/myns/items/relic.json".into(), serde_json::to_vec(&special_item).unwrap()),
                ("assets/myns/models/item/relic_base.json".into(), serde_json::to_vec(&base_model).unwrap()),
                ("assets/myns/textures/item/relic.png".into(), dummy_png(16, 16, [200, 80, 40, 255])),
            ],
        );
        let (_, scan) = run_scan(vfs, vec!["memory".into()], None);
        assert!(scan.items.iter().all(|it| !it.model_ref.starts_with("_iainternal:")));
        assert!(scan.items.iter().all(|it| it.item_model.as_deref().map(|m| !m.starts_with("_iainternal:")).unwrap_or(true)));
        let relic = scan.items.iter().find(|it| it.item_model.as_deref() == Some("myns:relic")).expect("special item");
        assert_eq!(relic.model_ref, "myns:item/relic_base");
    }

    #[test]
    fn converts_custom_spear_and_trident_with_vanilla_style_animations() {
        let spear_item = json!({
            "model": {
                "type": "minecraft:range_dispatch",
                "property": "minecraft:custom_model_data",
                "entries": [{
                    "threshold": 2001,
                    "model": {
                        "type": "minecraft:select",
                        "property": "minecraft:display_context",
                        "cases": [{
                            "when": ["gui", "ground", "fixed", "on_shelf"],
                            "model": { "type": "minecraft:model", "model": "myns:item/jade_spear_icon" }
                        }],
                        "fallback": { "type": "minecraft:model", "model": "myns:item/jade_spear_in_hand" }
                    }
                }]
            }
        });
        let trident_item = json!({
            "model": {
                "type": "minecraft:range_dispatch",
                "property": "minecraft:custom_model_data",
                "entries": [{
                    "threshold": 3001,
                    "model": {
                        "type": "minecraft:select",
                        "property": "minecraft:display_context",
                        "cases": [{
                            "when": ["gui", "ground", "fixed", "on_shelf"],
                            "model": { "type": "minecraft:model", "model": "myns:item/coral_trident_icon" }
                        }],
                        "fallback": {
                            "type": "minecraft:condition",
                            "property": "minecraft:using_item",
                            "on_false": { "type": "minecraft:model", "model": "myns:item/coral_trident_in_hand" },
                            "on_true": { "type": "minecraft:model", "model": "myns:item/coral_trident_throwing" }
                        }
                    }
                }]
            }
        });
        let icon_2d = json!({
            "parent": "minecraft:item/generated",
            "textures": { "layer0": "myns:item/weapon_tex" }
        });
        let spear_3d = json!({
            "textures": { "0": "myns:item/weapon_tex" },
            "elements": [{
                "from": [7, 0, 7],
                "to": [9, 26, 9],
                "faces": { "north": { "uv": [0, 0, 16, 16], "texture": "#0" } }
            }],
            "display": {
                "thirdperson_righthand": { "rotation": [5, 270, -40], "translation": [0, 2, 2], "scale": [1, 1, 1] },
                "firstperson_righthand": { "rotation": [-20, 90, -35], "translation": [2, 2, 0], "scale": [1, 1, 1] }
            }
        });
        let trident_3d = json!({
            "textures": { "0": "myns:item/weapon_tex" },
            "elements": [{
                "from": [7, 0, 7],
                "to": [9, 24, 9],
                "faces": { "north": { "uv": [0, 0, 16, 16], "texture": "#0" } }
            }],
            "display": {
                "thirdperson_righthand": { "rotation": [0, 60, 0], "translation": [0, 2, 0], "scale": [1, 1, 1] },
                "firstperson_righthand": { "rotation": [0, -90, 25], "translation": [0, 2, 0], "scale": [1, 1, 1] }
            }
        });
        let trident_throwing_3d = json!({
            "textures": { "0": "myns:item/weapon_tex" },
            "elements": [{
                "from": [7, 0, 7],
                "to": [9, 24, 9],
                "faces": { "north": { "uv": [0, 0, 16, 16], "texture": "#0" } }
            }],
            "display": {
                "thirdperson_righthand": { "rotation": [0, 90, 180], "translation": [0, -4, 2], "scale": [1, 1, 1] }
            }
        });

        let vfs = PackVfs::from_entries(
            "SpearTridentPack",
            vec![
                ("assets/minecraft/items/diamond_spear.json".into(), serde_json::to_vec(&spear_item).unwrap()),
                ("assets/minecraft/items/trident.json".into(), serde_json::to_vec(&trident_item).unwrap()),
                ("assets/myns/models/item/jade_spear_icon.json".into(), serde_json::to_vec(&icon_2d).unwrap()),
                ("assets/myns/models/item/jade_spear_in_hand.json".into(), serde_json::to_vec(&spear_3d).unwrap()),
                ("assets/myns/models/item/coral_trident_icon.json".into(), serde_json::to_vec(&icon_2d).unwrap()),
                ("assets/myns/models/item/coral_trident_in_hand.json".into(), serde_json::to_vec(&trident_3d).unwrap()),
                ("assets/myns/models/item/coral_trident_throwing.json".into(), serde_json::to_vec(&trident_throwing_3d).unwrap()),
                ("assets/myns/textures/item/weapon_tex.png".into(), dummy_png(16, 16, [40, 200, 180, 255])),
            ],
        );

        let (mut session, _) = run_scan(vfs, vec!["memory".into()], None);
        let summary = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();

        // 1. Both Spear & Trident picked their 3D in-hand fallback models over the 2D gui icon!
        assert!(summary.items_3d >= 2);
        let spear_row = summary.items.iter().find(|r| r.base_item == "minecraft:diamond_spear").expect("spear row");
        assert_eq!(spear_row.kind, ItemKind::Spear);
        assert!(spear_row.is_3d);
        assert!(spear_row.is_handheld);
        assert!(spear_row.model_ref.ends_with("jade_spear_in_hand"));

        let trident_row = summary.items.iter().find(|r| r.base_item == "minecraft:trident" && r.state_tag.is_none()).expect("trident row");
        assert_eq!(trident_row.kind, ItemKind::Trident);
        assert!(trident_row.is_3d);
        assert!(trident_row.is_handheld);
        assert!(trident_row.model_ref.ends_with("coral_trident_in_hand"));
        // 1b. The dedicated 2D `gui` case becomes the inventory icon (no WebGL render of the 3D model needed)
        assert!(!trident_row.needs_webgl_icon);
        assert!(!spear_row.needs_webgl_icon);
        assert!(built.icon_targets[&trident_row.icon_key].starts_with("textures/zitems/myns/"));

        // 2. Geyser V2 mappings emit `minecraft:is_spear` + custom tags for Spear and skip duplicate `throwing` state for Trident
        let spear_maps = built.item_mappings["items"]["minecraft:diamond_spear"].as_array().unwrap();
        assert_eq!(spear_maps.len(), 1);
        assert_eq!(
            spear_maps[0]["bedrock_options"]["tags"],
            json!(["minecraft:is_spear", "kaizer:custom_spear", "kaizer:spear_diamond"])
        );
        assert_eq!(spear_maps[0]["bedrock_options"]["display_handheld"], json!(true));
        let trident_maps = built.item_mappings["items"]["minecraft:trident"].as_array().unwrap();
        assert_eq!(trident_maps.len(), 1);

        // 3. Spear attachable has couched-lance charge animations (`tp_spear_charge`, `fp_spear_charge`) & static RC
        let spear_att_path = built.item_artifacts[&spear_row.key].1.as_ref().unwrap();
        let spear_att: Value = serde_json::from_slice(&built.rp_entries[spear_att_path]).unwrap();
        let spear_desc = &spear_att["minecraft:attachable"]["description"];
        assert_eq!(spear_desc["render_controllers"], json!(["controller.render.kaizer_j2b_item_default"]));
        assert!(spear_desc["animations"].get("tp_spear_charge").is_some());
        assert!(spear_desc["animations"].get("fp_spear_charge").is_some());

        // 4. Trident attachable has throw-raise & charge-shake animations (`tp_trident_raise`, `fp_trident_raise`) & static RC
        let trident_att_path = built.item_artifacts[&trident_row.key].1.as_ref().unwrap();
        let trident_att: Value = serde_json::from_slice(&built.rp_entries[trident_att_path]).unwrap();
        let trident_desc = &trident_att["minecraft:attachable"]["description"];
        assert_eq!(trident_desc["render_controllers"], json!(["controller.render.kaizer_j2b_item_default"]));
        assert!(trident_desc["animations"].get("tp_trident_raise").is_some());
        assert!(trident_desc["animations"].get("fp_trident_raise").is_some());

        // 5. `player.animation_controllers.json` registers Trident in `brandish_spear`, preserves Bedrock 1.21.130+/1.26.x
        //    vanilla `melee_spear` controllers for vanilla spears (diamond_spear, etc.), and excludes 3D custom spears from
        //    double-rotating on top of their own attachable animations.
        let pac_str = std::str::from_utf8(&built.rp_entries["animation_controllers/player.animation_controllers.json"]).unwrap();
        assert!(pac_str.contains(trident_desc["identifier"].as_str().unwrap()));
        assert!(pac_str.contains(spear_desc["identifier"].as_str().unwrap()));
        assert!(pac_str.contains("brandish_spear"));
        assert!(pac_str.contains("first_person_melee_spear_controller"));
        assert!(pac_str.contains("third_person_melee_spear_controller"));
        assert!(pac_str.contains("variable.melee_spear_equipped"));
        assert!(pac_str.contains("swimming.no_right_arm"));
        assert!(pac_str.contains("crawling.no_right_arm"));
        assert!(pac_str.contains("holding_brush"));
        assert!(pac_str.contains("holding_heavy_core"));

        // Without custom 3D or 2D spears, `first_person_melee_spear_controller` uses exact vanilla `variable.melee_spear_equipped`
        let vanilla_pac = attachable::build_player_animation_controllers(&["kz:bow_1".into()], &[], &[], &[], &[], false);
        let fp_anims = vanilla_pac["animation_controllers"]["controller.animation.player.root"]["states"]["first_person"]["animations"]
            .as_array()
            .unwrap();
        assert!(fp_anims.iter().any(|a| a.get("first_person_melee_spear_controller") == Some(&json!("variable.melee_spear_equipped"))));
        let tp_anims = vanilla_pac["animation_controllers"]["controller.animation.player.root"]["states"]["third_person"]["animations"]
            .as_array()
            .unwrap();
        assert!(tp_anims.iter().any(|a| a.get("third_person_melee_spear_controller") == Some(&json!("variable.melee_spear_equipped"))));

        // Also ensure a vanilla `minecraft:trident` `special` fallback (`trident_in_hand`/`trident_throwing`) without CMD is never hijacked
        let vanilla_trident_fallback = json!({
            "model": {
                "type": "minecraft:range_dispatch",
                "property": "minecraft:custom_model_data",
                "entries": [{
                    "threshold": 5001,
                    "model": { "type": "minecraft:model", "model": "myns:item/coral_trident_in_hand" }
                }],
                "fallback": {
                    "type": "minecraft:condition",
                    "property": "minecraft:using_item",
                    "on_false": { "type": "minecraft:special", "base": "minecraft:item/trident_in_hand", "model": { "type": "minecraft:trident" } },
                    "on_true": { "type": "minecraft:special", "base": "minecraft:item/trident_throwing", "model": { "type": "minecraft:trident" } }
                }
            }
        });
        let vfs2 = PackVfs::from_entries(
            "VanillaTridentGuardPack",
            vec![
                ("assets/minecraft/items/trident.json".into(), serde_json::to_vec(&vanilla_trident_fallback).unwrap()),
                ("assets/myns/models/item/coral_trident_in_hand.json".into(), serde_json::to_vec(&trident_3d).unwrap()),
                ("assets/myns/textures/item/weapon_tex.png".into(), dummy_png(16, 16, [40, 210, 240, 255])),
            ],
        );
        let (mut s2, _) = run_scan(vfs2, vec!["memory".into()], None);
        let sum2 = run_conversion(&mut s2, ConvertOptions::default(), None).unwrap();
        assert_eq!(sum2.items.len(), 1, "vanilla trident special fallbacks must be skipped");
        assert_eq!(sum2.items[0].custom_model_data, Some(5001));
    }

    #[test]
    fn converts_2d_custom_spear_with_pure_rp_vanilla_animations() {
        let spear_item = json!({
            "model": {
                "type": "minecraft:select",
                "property": "minecraft:display_context",
                "cases": [{
                    "when": ["gui", "ground", "fixed", "on_shelf"],
                    "model": { "type": "minecraft:model", "model": "minecraft:item/custom/topaz_spear" }
                }],
                "fallback": { "type": "minecraft:model", "model": "minecraft:item/custom/topaz_spear_in_hand" }
            }
        });
        let icon_2d = json!({
            "parent": "minecraft:item/generated",
            "textures": { "layer0": "minecraft:item/custom/topaz_spear" }
        });
        let in_hand_2d = json!({
            "parent": "minecraft:item/spear_in_hand",
            "textures": { "layer0": "minecraft:item/custom/topaz_spear_in_hand" }
        });
        let ce_yml = "items:\n  default:topaz_spear:\n    material: golden_spear\n    data:\n      item-model: default:topaz_spear\n";

        let vfs = PackVfs::from_entries(
            "Spear2DPack",
            vec![
                ("configuration/items/topaz_spear.yml".into(), ce_yml.as_bytes().to_vec()),
                ("assets/default/items/topaz_spear.json".into(), serde_json::to_vec(&spear_item).unwrap()),
                ("assets/minecraft/models/item/custom/topaz_spear.json".into(), serde_json::to_vec(&icon_2d).unwrap()),
                ("assets/minecraft/models/item/custom/topaz_spear_in_hand.json".into(), serde_json::to_vec(&in_hand_2d).unwrap()),
                ("assets/minecraft/textures/item/custom/topaz_spear.png".into(), dummy_png(16, 16, [255, 190, 40, 255])),
                ("assets/minecraft/textures/item/custom/topaz_spear_in_hand.png".into(), dummy_png(32, 32, [255, 190, 40, 255])),
            ],
        );

        let (mut session, _) = run_scan(vfs, vec!["memory".into()], None);
        let summary = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();

        let spear_row = summary
            .items
            .iter()
            .find(|r| r.base_item == "minecraft:golden_spear")
            .expect("2D topaz_spear row");
        assert_eq!(spear_row.kind, ItemKind::Spear);
        assert!(!spear_row.is_3d, "2D spear must remain 2D (not 3D voxel geometry)");

        // 1. Geyser mapping tags include `kaizer:spear_2d` + `kaizer:spear_golden` and right-click `use_modifiers` components
        let maps = built.item_mappings["items"]["minecraft:golden_spear"].as_array().unwrap();
        assert_eq!(maps.len(), 1);
        assert_eq!(
            maps[0]["bedrock_options"]["tags"],
            json!(["minecraft:is_spear", "kaizer:spear_2d", "kaizer:spear_golden"])
        );
        assert_eq!(
            maps[0]["components"]["minecraft:consumable"]["animation"],
            json!("none")
        );
        assert_eq!(
            maps[0]["components"]["minecraft:use_effects"]["speed_multiplier"],
            json!(1.0)
        );

        // 2. 2D spear attachable uses `geometry.kaizer.spear_2d` + `controller.render.kz_spear_2d`
        let att_path = built.item_artifacts[&spear_row.key].1.as_ref().expect("2D spear attachable path");
        let att: Value = serde_json::from_slice(&built.rp_entries[att_path]).unwrap();
        let desc = &att["minecraft:attachable"]["description"];
        assert_eq!(desc["geometry"]["default"], json!("geometry.kaizer.spear_2d"));
        assert_eq!(desc["render_controllers"], json!(["controller.render.kz_spear_2d"]));

        // 3. All 7 pure-RP 2D spear shared files + player AC hooks are emitted
        for expected in [
            "models/entity/kz_spear_2d.geo.json",
            "render_controllers/kz_spear_2d.render_controllers.json",
            "animations/kz_spear_2d.held.json",
            "animation_controllers/kz_spear_2d.held.json",
            "animations/kz_spear_2d.player.json",
            "animation_controllers/kz_spear_2d.player.json",
            "entity/player.entity.json",
            "animation_controllers/player.animation_controllers.json",
        ] {
            assert!(built.rp_entries.contains_key(expected), "missing {}", expected);
        }
        let pac_str = std::str::from_utf8(&built.rp_entries["animation_controllers/player.animation_controllers.json"]).unwrap();
        assert!(pac_str.contains("kz_spear_2d_first_person_controller"));
        assert!(pac_str.contains("kz_spear_2d_third_person_controller"));
    }

    #[test]
    fn skips_vanilla_crossbow_charged_fallbacks_so_vanilla_crossbows_stay_horizontal() {
        let crossbow_item = json!({
            "model": {
                "type": "minecraft:range_dispatch",
                "property": "minecraft:custom_model_data",
                "entries": [{
                    "threshold": 10001,
                    "model": {
                        "type": "minecraft:select",
                        "property": "minecraft:charge_type",
                        "cases": [
                            { "when": "arrow", "model": { "type": "minecraft:model", "model": "myns:item/custom_xbow_arrow" } }
                        ],
                        "fallback": { "type": "minecraft:model", "model": "myns:item/custom_xbow" }
                    }
                }],
                "fallback": {
                    "type": "minecraft:select",
                    "property": "minecraft:charge_type",
                    "cases": [
                        { "when": "arrow", "model": { "type": "minecraft:model", "model": "minecraft:item/crossbow_arrow" } },
                        { "when": "rocket", "model": { "type": "minecraft:model", "model": "minecraft:item/crossbow_firework" } }
                    ],
                    "fallback": { "type": "minecraft:model", "model": "minecraft:item/crossbow" }
                }
            }
        });
        let legacy_crossbow = json!({
            "parent": "item/generated",
            "overrides": [
                { "predicate": { "charged": 1 }, "model": "item/crossbow_arrow" },
                { "predicate": { "charged": 1, "firework": 1 }, "model": "item/crossbow_firework" },
                { "predicate": { "custom_model_data": 10001 }, "model": "myns:item/custom_xbow" }
            ]
        });
        let xbow_model = json!({
            "textures": { "0": "myns:item/xbow_tex" },
            "elements": [{
                "from": [4, 4, 4], "to": [12, 12, 12],
                "faces": { "north": { "uv": [0, 0, 16, 16], "texture": "#0" } }
            }]
        });
        let vfs = PackVfs::from_entries(
            "VanillaCrossbowGuardPack",
            vec![
                ("assets/minecraft/items/crossbow.json".into(), serde_json::to_vec(&crossbow_item).unwrap()),
                ("assets/minecraft/models/item/crossbow.json".into(), serde_json::to_vec(&legacy_crossbow).unwrap()),
                ("assets/myns/models/item/custom_xbow.json".into(), serde_json::to_vec(&xbow_model).unwrap()),
                ("assets/myns/models/item/custom_xbow_arrow.json".into(), serde_json::to_vec(&xbow_model).unwrap()),
                ("assets/myns/textures/item/xbow_tex.png".into(), dummy_png(16, 16, [180, 120, 40, 255])),
            ],
        );

        let (mut session, _) = run_scan(vfs, vec!["memory".into()], None);
        // Zero vanilla `minecraft:item/crossbow_arrow` or `crossbow_firework` items discovered!
        assert!(
            session
                .discovery
                .items
                .iter()
                .all(|it| !it.model_ref.starts_with("minecraft:item/crossbow")),
            "vanilla crossbow fallback states must never be converted into custom items"
        );
        let _ = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();
        let defs = built.item_mappings["items"]["minecraft:crossbow"].as_array().unwrap();
        // Every mapping on minecraft:crossbow MUST require custom_model_data (never hijacking vanilla crossbows!)
        let defs_str = serde_json::to_string(defs).unwrap();
        assert!(defs_str.contains("custom_model_data"));
        assert!(!defs_str.contains("crossbow_firework"));
    }

    #[test]
    fn unpacks_nested_bundle_zip_and_enriches_items_from_plugin_configs() {
        // Inner generated resource pack (`pack.zip`) with 1.21.4+ custom item definitions
        let nexo_sword_def = json!({
            "model": { "type": "minecraft:model", "model": "nexo:item/ruby_sword" }
        });
        let ce_helm_def = json!({
            "model": { "type": "minecraft:model", "model": "myce:item/emerald_helmet" }
        });
        let simple_model = json!({
            "parent": "minecraft:item/handheld",
            "textures": { "layer0": "nexo:item/ruby_sword" }
        });
        let mut inner_entries: IndexMap<String, Vec<u8>> = IndexMap::new();
        inner_entries.insert("pack.mcmeta".into(), br#"{"pack":{"pack_format":46,"description":"inner"}}"#.to_vec());
        inner_entries.insert("assets/nexo/items/ruby_sword.json".into(), serde_json::to_vec(&nexo_sword_def).unwrap());
        inner_entries.insert("assets/myce/items/emerald_helmet.json".into(), serde_json::to_vec(&ce_helm_def).unwrap());
        inner_entries.insert("assets/nexo/models/item/ruby_sword.json".into(), serde_json::to_vec(&simple_model).unwrap());
        inner_entries.insert("assets/myce/models/item/emerald_helmet.json".into(), serde_json::to_vec(&simple_model).unwrap());
        inner_entries.insert("assets/nexo/textures/item/ruby_sword.png".into(), dummy_png(16, 16, [220, 30, 60, 255]));
        inner_entries.insert("assets/myce/textures/entity/equipment/humanoid/emerald_armor.png".into(), dummy_png(64, 32, [30, 220, 90, 255]));
        let inner_zip = zip_entries(&inner_entries, true).unwrap();

        // Outer `upload.zip` bundling `pack.zip` + `Nexo/items/` + `CraftEngine/resources/` + `CraftEngine/cache/custom_model_data/`
        let nexo_yaml = r#"
ruby_sword:
  itemname: "<red>Ruby Greatsword"
  material: NETHERITE_SWORD
  Pack:
    model: nexo:item/ruby_sword
"#;
        let ce_yaml = r#"
items:
  myce:emerald_helmet:
    material: minecraft:diamond_helmet
    data:
      item-name: "<green>Emerald Crown"
    model: myce:item/emerald_helmet
    settings:
      equipment:
        asset-id: myce:emerald_armor
        slot: head
"#;
        let ce_cmd_cache = r#"
minecraft:diamond_helmet:
  myce:emerald_helmet: 10420
"#;
        let mut outer_entries: IndexMap<String, Vec<u8>> = IndexMap::new();
        outer_entries.insert("pack.zip".into(), inner_zip);
        outer_entries.insert("Nexo/items/weapons.yml".into(), nexo_yaml.as_bytes().to_vec());
        outer_entries.insert("CraftEngine/resources/myce/configuration/items.yml".into(), ce_yaml.as_bytes().to_vec());
        outer_entries.insert("CraftEngine/cache/custom_model_data/cache.yml".into(), ce_cmd_cache.as_bytes().to_vec());
        let bundle_zip = zip_entries(&outer_entries, true).unwrap();

        let vfs = PackVfs::from_zip_bytes("upload.zip", &bundle_zip).unwrap();
        let (mut session, scan) = run_scan(vfs, vec!["upload.zip".into()], None);
        assert_eq!(scan.stats.items_count, 2);

        let sword = session
            .discovery
            .items
            .iter()
            .find(|it| it.item_model.as_deref() == Some("nexo:ruby_sword"))
            .expect("ruby_sword discovered");
        assert_eq!(sword.base_item, "minecraft:netherite_sword");
        assert_eq!(sword.display_name, "Ruby Greatsword");

        let helm = session
            .discovery
            .items
            .iter()
            .find(|it| it.item_model.as_deref() == Some("myce:emerald_helmet"))
            .expect("emerald_helmet discovered");
        assert_eq!(helm.base_item, "minecraft:diamond_helmet");
        assert_eq!(helm.display_name, "Emerald Crown");
        assert_eq!(helm.equipment_asset.as_deref(), Some("myce:emerald_armor"));

        let summary = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        assert_eq!(summary.armor_attachables, 1);
    }

    #[test]
    fn skips_vanilla_minecraft_cmd_sentinels_and_supports_live_item_and_emoji_sync() {
        let chestplate_item = json!({
            "model": {
                "type": "minecraft:range_dispatch",
                "property": "minecraft:custom_model_data",
                "entries": [
                    { "threshold": 10002, "model": { "type": "minecraft:model", "model": "myns:item/royal_chest" } },
                    { "threshold": 10003, "model": { "type": "minecraft:model", "model": "minecraft:item/netherite_chestplate" } }
                ],
                "fallback": { "type": "minecraft:model", "model": "minecraft:item/netherite_chestplate" }
            }
        });
        let legacy_bow = json!({
            "parent": "minecraft:item/generated",
            "overrides": [
                { "predicate": { "custom_model_data": 10001 }, "model": "myns:item/royal_bow" },
                { "predicate": { "custom_model_data": 10004 }, "model": "minecraft:item/bow" }
            ]
        });
        let flat_model = json!({
            "parent": "minecraft:item/generated",
            "textures": { "layer0": "myns:item/royal_tex" }
        });
        let font_json = json!({
            "providers": [
                { "type": "bitmap", "file": "myns:font/e1.png", "ascent": 7, "height": 8, "chars": ["\u{E010}"] },
                { "type": "bitmap", "file": "myns:font/e2.png", "ascent": 7, "height": 8, "chars": ["\u{E011}"] }
            ]
        });

        let vfs = PackVfs::from_entries(
            "SentinelFilterPack",
            vec![
                ("assets/minecraft/items/netherite_chestplate.json".into(), serde_json::to_vec(&chestplate_item).unwrap()),
                ("assets/minecraft/models/item/bow.json".into(), serde_json::to_vec(&legacy_bow).unwrap()),
                ("assets/myns/models/item/royal_chest.json".into(), serde_json::to_vec(&flat_model).unwrap()),
                ("assets/myns/models/item/royal_bow.json".into(), serde_json::to_vec(&flat_model).unwrap()),
                ("assets/myns/textures/item/royal_tex.png".into(), dummy_png(16, 16, [255, 200, 40, 255])),
                ("assets/myns/font/default.json".into(), serde_json::to_vec(&font_json).unwrap()),
                ("assets/myns/textures/font/e1.png".into(), dummy_png(16, 16, [255, 0, 0, 255])),
                ("assets/myns/textures/font/e2.png".into(), dummy_png(5, 22, [0, 255, 0, 255])),
            ],
        );

        let (mut session, scan) = run_scan(vfs, vec!["memory".into()], None);
        assert_eq!(scan.items.len(), 2, "only custom items should be discovered (no minecraft:* sentinels)");
        assert!(scan.items.iter().all(|it| !it.model_ref.starts_with("minecraft:")));

        let summary = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        assert_eq!(summary.items_converted, 2);

        // Live-exclude 1 item and verify `geyser_item_mappings` & `en_US.lang` update immediately
        let bow_key = summary.items.iter().find(|i| i.base_item == "minecraft:bow").unwrap().key.clone();
        session.item_tweaks.entry(bow_key).or_default().excluded = Some(true);
        let remaining = rebuild_live_item_mappings_and_lang(&mut session);
        assert_eq!(remaining, 1);
        let built = session.built.as_ref().unwrap();
        assert!(built.item_mappings["items"].get("minecraft:bow").is_none());
        assert!(built.item_mappings["items"].get("minecraft:netherite_chestplate").is_some());

        // Live-exclude bar glyph U+E011 and verify `font/glyph_E0.png` recompiles immediately
        session.glyphs.get_mut(&0xE011).unwrap().include_as_emoji = false;
        let (gc, sheets) = recompile_glyph_sheets_live(&mut session);
        assert_eq!(gc, 1);
        assert_eq!(sheets.len(), 1);
        assert_eq!(sheets[0].glyph_count, 1);
    }

    #[test]
    fn craftengine_full_support_armor_models_templates_default_material_and_minecraft_custom_models() {
        let ce_config = r#"
resource-pack: {}
item:
  default-material: nether_brick
"#;
        let armor_yml = r#"
equipments:
  $$>=1.21.2:
    myce:solar_armor:
      type: component
      humanoid: myce:entity/equipment/humanoid/solar_armor
      humanoid_leggings: myce:entity/equipment/humanoid_leggings/solar_armor
items:
  myce:solar_helmet:
    material: netherite_helmet
    data:
      item_name: "<!i><gold>SOLAR HELMET"
      equippable:
        slot: head
        asset_id: myce:solar_armor
    texture: myce:item/solar_helmet_icon
  myce:solar_chestplate:
    material: netherite_chestplate
    data:
      item_name: "<!i><gold>SOLAR CHESTPLATE"
      equippable:
        slot: chest
        asset_id: myce:solar_armor
    texture: myce:item/solar_chestplate_icon
  myce:solar_leggings:
    material: netherite_leggings
    data:
      item_name: "<!i><gold>SOLAR LEGGINGS"
      equippable:
        slot: legs
        asset_id: myce:solar_armor
    texture: myce:item/solar_leggings_icon
  myce:solar_boots:
    material: netherite_boots
    data:
      item_name: "<!i><gold>SOLAR BOOTS"
      equippable:
        slot: feet
        asset_id: myce:solar_armor
    texture: myce:item/solar_boots_icon
"#;
        let items_yml = r#"
templates:
  myce:armor/topaz:
    material: chainmail_${part}
    settings:
      equipment:
        asset_id: myce:solar_armor
items:
  myce:solar_bow:
    material: bow
    data:
      item_name: "<!i><gold>SOLAR BOW"
    models:
      - myce:item/solar_bow
      - myce:item/solar_bow_0
  myce:solar_shield:
    material: shield
    data:
      item_name: "<!i><gold>SOLAR SHIELD"
    models:
      - myce:item/solar_shield
      - myce:item/solar_shield_blocking
  myce:solar_helmet:
    material: paper
    data:
      item_name: "<!i><gold>DUPLICATE HELMET"
      equippable:
        slot: head
    model: myce:item/solar_helmet_3d
  myce:solar_wings:
    material: elytra
    data:
      item_name: "<!i><gold>SOLAR WINGS"
      equippable:
        slot: offhand
    model: myce:item/solar_wings
  myce:custom_bench:
    data:
      item_name: "<!i>Custom Bench"
    model: minecraft:item/custom/custom_bench
  myce:topaz_boots:
    template:
      - myce:armor/topaz
    arguments:
      part: boots
"#;
        let flat_icon = |tex: &str| {
            serde_json::to_vec(&json!({
                "parent": "minecraft:item/generated",
                "textures": { "layer0": tex }
            }))
            .unwrap()
        };
        let cube_model = |tex: &str| {
            serde_json::to_vec(&json!({
                "textures": { "0": tex },
                "elements": [{
                    "from": [2, 2, 2],
                    "to": [14, 14, 14],
                    "faces": {
                        "north": { "uv": [0, 0, 16, 16], "texture": "#0" }
                    }
                }]
            }))
            .unwrap()
        };
        let item_def = |m: &str| {
            serde_json::to_vec(&json!({
                "model": { "type": "model", "model": m }
            }))
            .unwrap()
        };
        let bow_def = serde_json::to_vec(&json!({
            "model": {
                "type": "condition",
                "property": "using_item",
                "on_true": {
                    "type": "range_dispatch",
                    "property": "use_duration",
                    "entries": [],
                    "fallback": { "type": "model", "model": "myce:item/solar_bow_0" }
                },
                "on_false": { "type": "model", "model": "myce:item/solar_bow" }
            }
        }))
        .unwrap();
        let shield_def = serde_json::to_vec(&json!({
            "model": {
                "type": "condition",
                "property": "using_item",
                "on_true": { "type": "model", "model": "myce:item/solar_shield_blocking" },
                "on_false": { "type": "model", "model": "myce:item/solar_shield" }
            }
        }))
        .unwrap();

        let vfs = PackVfs::from_entries(
            "CraftEngineFullPack",
            vec![
                ("CraftEngine/config.yml".into(), ce_config.as_bytes().to_vec()),
                ("CraftEngine/resources/myce/configuration/armor.yml".into(), armor_yml.as_bytes().to_vec()),
                ("CraftEngine/resources/myce/configuration/items.yml".into(), items_yml.as_bytes().to_vec()),
                // 1.21.4+ client item definitions
                ("assets/myce/items/solar_helmet.json".into(), item_def("myce:item/solar_helmet")),
                ("assets/myce/items/solar_chestplate.json".into(), item_def("myce:item/solar_chestplate")),
                ("assets/myce/items/solar_leggings.json".into(), item_def("myce:item/solar_leggings")),
                ("assets/myce/items/solar_boots.json".into(), item_def("myce:item/solar_boots")),
                ("assets/myce/items/solar_bow.json".into(), bow_def),
                ("assets/myce/items/solar_shield.json".into(), shield_def),
                ("assets/myce/items/solar_wings.json".into(), item_def("myce:item/solar_wings")),
                ("assets/myce/items/custom_bench.json".into(), item_def("item/custom/custom_bench")),
                ("assets/myce/items/topaz_boots.json".into(), item_def("myce:item/topaz_boots")),
                // Models
                ("assets/myce/models/item/solar_helmet.json".into(), flat_icon("myce:item/solar_helmet_icon")),
                ("assets/myce/models/item/solar_chestplate.json".into(), flat_icon("myce:item/solar_chestplate_icon")),
                ("assets/myce/models/item/solar_leggings.json".into(), flat_icon("myce:item/solar_leggings_icon")),
                ("assets/myce/models/item/solar_boots.json".into(), flat_icon("myce:item/solar_boots_icon")),
                ("assets/myce/models/item/solar_bow.json".into(), cube_model("myce:item/solar_tex")),
                ("assets/myce/models/item/solar_bow_0.json".into(), cube_model("myce:item/solar_tex")),
                ("assets/myce/models/item/solar_shield.json".into(), cube_model("myce:item/solar_tex")),
                ("assets/myce/models/item/solar_shield_blocking.json".into(), cube_model("myce:item/solar_tex")),
                ("assets/myce/models/item/solar_wings.json".into(), cube_model("myce:item/solar_tex")),
                ("assets/minecraft/models/item/custom/custom_bench.json".into(), cube_model("myce:item/solar_tex")),
                ("assets/myce/models/item/topaz_boots.json".into(), flat_icon("myce:item/solar_boots_icon")),
                // Textures & equipment layers
                ("assets/myce/textures/item/solar_helmet_icon.png".into(), dummy_png(16, 16, [255, 200, 0, 255])),
                ("assets/myce/textures/item/solar_chestplate_icon.png".into(), dummy_png(16, 16, [255, 200, 0, 255])),
                ("assets/myce/textures/item/solar_leggings_icon.png".into(), dummy_png(16, 16, [255, 200, 0, 255])),
                ("assets/myce/textures/item/solar_boots_icon.png".into(), dummy_png(16, 16, [255, 200, 0, 255])),
                ("assets/myce/textures/item/solar_tex.png".into(), dummy_png(16, 16, [255, 180, 40, 255])),
                ("assets/myce/textures/entity/equipment/humanoid/solar_armor.png".into(), dummy_png(64, 32, [255, 180, 40, 255])),
                ("assets/myce/textures/entity/equipment/humanoid_leggings/solar_armor.png".into(), dummy_png(64, 32, [200, 140, 20, 255])),
            ],
        );

        let (mut session, _scan) = run_scan(vfs, vec!["memory".into()], None);
        let summary = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();
        let items_map = built.item_mappings["items"].as_object().unwrap();

        // 1. All 4 armor pieces mapped to netherite_* (NOT paper!) and all 5 armor pieces (4 solar + 1 template topaz_boots) got armor attachables
        assert!(items_map.contains_key("minecraft:netherite_helmet"));
        assert!(items_map.contains_key("minecraft:netherite_chestplate"));
        assert!(items_map.contains_key("minecraft:netherite_leggings"));
        assert!(items_map.contains_key("minecraft:netherite_boots"));
        assert!(items_map.contains_key("minecraft:chainmail_boots"));
        assert_eq!(summary.armor_attachables, 5, "all 4 solar armor pieces + template topaz_boots must generate armor attachables");

        // 2. Both humanoid and leggings armor textures copied into Bedrock pack
        assert!(built.rp_entries.contains_key("textures/zarmor/myce/entity/equipment/humanoid/solar_armor.png"));
        assert!(built.rp_entries.contains_key("textures/zarmor/myce/entity/equipment/humanoid_leggings/solar_armor.png"));

        // 3. `models:` bow & shield mapped to bow & shield (NOT paper!)
        assert!(items_map.contains_key("minecraft:bow"));
        assert!(items_map.contains_key("minecraft:shield"));

        // 4. `minecraft:item/custom/custom_bench` kept AND mapped to CraftEngine `default-material: nether_brick`
        assert!(items_map.contains_key("minecraft:nether_brick"));

        // 5. 3D wings on `minecraft:elytra` got its 3D attachable AND strips `minecraft:equippable` so Bedrock renders 3D in hand/offhand
        assert!(items_map.contains_key("minecraft:elytra"));
        assert!(items_map["minecraft:elytra"][0]["components"].get("!minecraft:equippable").is_some());
        let wings = session
            .discovery
            .items
            .iter()
            .find(|it| it.item_model.as_deref() == Some("myce:solar_wings"))
            .unwrap();
        assert!(built.rp_entries.contains_key(&format!("attachables/{}.attachable.json", wings.bedrock_id)));

        // 6. Nothing mistakenly fell back to `minecraft:paper`
        assert!(!items_map.contains_key("minecraft:paper"), "no CraftEngine items should wrongly fall back to minecraft:paper");
    }

    #[test]
    fn discovers_craftengine_non_pua_gui_glyphs_without_overwriting_native_font_sheets() {
        let gui_font = json!({
            "providers": [
                {
                    "type": "bitmap",
                    "height": 140,
                    "ascent": 18,
                    "file": "minecraft:font/gui/custom/item_browser.png",
                    "chars": ["\u{4E00}"]
                },
                {
                    "type": "bitmap",
                    "height": 23,
                    "ascent": 20,
                    "file": "minecraft:font/gui/custom/smelting.png",
                    "chars": ["\u{4E04}"]
                },
                {
                    "type": "bitmap",
                    "height": -11,
                    "ascent": -5000,
                    "file": "minecraft:font/offset/space_split.png",
                    "chars": ["\u{F800}"]
                }
            ]
        });
        let ce_gui_yml = r#"
images:
  internal:item_browser:
    height: 140
    ascent: 18
    font: minecraft:gui
    file: minecraft:font/gui/custom/item_browser.png
"#;
        let ce_config_yml = r#"
gui:
  browser:
    main:
      title: "<white><shift:-11><image:internal:item_browser>"
"#;
        let vfs = PackVfs::from_entries(
            "CraftEngineGuiPack",
            vec![
                ("assets/minecraft/font/gui.json".into(), serde_json::to_vec(&gui_font).unwrap()),
                ("assets/minecraft/textures/font/gui/custom/item_browser.png".into(), dummy_png(256, 256, [180, 120, 60, 255])),
                ("assets/minecraft/textures/font/gui/custom/smelting.png".into(), dummy_png(32, 32, [220, 160, 40, 255])),
                ("assets/minecraft/textures/font/offset/space_split.png".into(), dummy_png(1, 1, [0, 0, 0, 0])),
                ("CraftEngine/resources/internal/configuration/gui.yml".into(), ce_gui_yml.as_bytes().to_vec()),
                ("CraftEngine/config.yml".into(), ce_config_yml.as_bytes().to_vec()),
            ],
        );

        let (mut session, _scan) = run_scan(vfs, vec!["memory".into()], None);
        // Both CraftEngine GUI glyphs (`U+4E00`, `U+4E04`) discovered as GUI candidates, while negative-height `space_split` (`U+F800`) is skipped
        let browser = session.glyphs.get(&0x4E00).expect("item_browser GUI glyph U+4E00 discovered");
        assert!(browser.is_gui_candidate);
        assert!(!browser.include_as_emoji, "non-PUA GUI glyph must never be enabled as an emoji");
        assert!(session.glyphs.contains_key(&0x4E04), "path_looks_gui small overlay U+4E04 discovered");
        assert!(!session.glyphs.contains_key(&0xF800), "negative-height space_split offset glyph must be skipped");

        // Config hint auto-matched `<shift:-11><image:internal:item_browser>`!
        let hint = session.gui_config_hints.get(&0x4E00).expect("config hint matched for internal:item_browser");
        assert_eq!(hint.shift_x, Some(-11));

        // Even if include_as_emoji were forced true, `compile_glyph_sheets` must NEVER emit `font/glyph_4E.png`!
        session.glyphs.get_mut(&0x4E00).unwrap().include_as_emoji = true;
        let compiled = compile_glyph_sheets(&session.glyphs);
        assert!(!compiled.glyph_sheets.contains_key("font/glyph_4E.png"));
    }

    #[test]
    fn converts_craftengine_minecraft_namespace_custom_blocks_with_geyser_v1_schema() {
        let mushroom_bs = json!({
            "variants": {
                "down=true,east=false,north=true,south=false,up=true,west=false": {
                    "model": "block/custom/hami_melon",
                    "y": 90
                }
            }
        });
        let sugar_cane_bs = json!({
            "variants": {
                "age=1": { "model": "block/custom/flame_cane_1" },
                "age=7": { "model": "minecraft:block/empty" }
            }
        });
        let hami_model = json!({
            "parent": "minecraft:block/cube_bottom_top",
            "textures": {
                "bottom": "minecraft:block/custom/hami_melon_bottom",
                "side": "minecraft:block/custom/hami_melon",
                "top": "minecraft:block/custom/hami_melon_top"
            }
        });
        let cane_model = json!({
            "parent": "minecraft:block/cross",
            "textures": { "cross": "minecraft:block/custom/flame_cane_1" }
        });
        // ItemsAdder vanilla remap (`block/original/*`) must be skipped; Nexo `minecraft:default/*` kept.
        let note_bs = json!({
            "variants": {
                "instrument=harp": { "model": "block/original/note_block" },
                "instrument=basedrum,note=1,powered=false": { "model": "default/ruby_block" }
            }
        });
        let original_model = json!({ "parent": "block/cube_all", "textures": { "all": "minecraft:block/custom/hami_melon" } });
        let vfs = PackVfs::from_entries(
            "CraftEngineBlocksPack",
            vec![
                ("assets/minecraft/blockstates/note_block.json".into(), serde_json::to_vec(&note_bs).unwrap()),
                ("assets/minecraft/models/block/original/note_block.json".into(), serde_json::to_vec(&original_model).unwrap()),
                ("assets/minecraft/models/default/ruby_block.json".into(), serde_json::to_vec(&original_model).unwrap()),
                ("assets/minecraft/blockstates/brown_mushroom_block.json".into(), serde_json::to_vec(&mushroom_bs).unwrap()),
                ("assets/minecraft/blockstates/sugar_cane.json".into(), serde_json::to_vec(&sugar_cane_bs).unwrap()),
                ("assets/minecraft/models/block/custom/hami_melon.json".into(), serde_json::to_vec(&hami_model).unwrap()),
                ("assets/minecraft/models/block/custom/flame_cane_1.json".into(), serde_json::to_vec(&cane_model).unwrap()),
                ("assets/minecraft/textures/block/custom/hami_melon_bottom.png".into(), dummy_png(16, 16, [80, 150, 40, 255])),
                ("assets/minecraft/textures/block/custom/hami_melon.png".into(), dummy_png(16, 16, [200, 180, 50, 255])),
                ("assets/minecraft/textures/block/custom/hami_melon_top.png".into(), dummy_png(16, 16, [100, 170, 50, 255])),
                ("assets/minecraft/textures/block/custom/flame_cane_1.png".into(), dummy_png(16, 16, [255, 80, 20, 255])),
            ],
        );

        let (mut session, _scan) = run_scan(vfs, vec!["memory".into()], None);
        let summary = run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        assert_eq!(summary.blocks_converted, 3);

        let built = session.built.as_ref().unwrap();
        let bm = built.block_mappings.as_ref().expect("geyser_block_mappings.json emitted");
        assert_eq!(bm["format_version"], 1);
        let note = &bm["blocks"]["minecraft:note_block"]["state_overrides"];
        assert!(note.get("instrument=harp").is_none(), "IA block/original remap must stay vanilla");
        assert!(note.get("instrument=basedrum,note=1,powered=false").is_some());

        let mushroom = &bm["blocks"]["minecraft:brown_mushroom_block"];
        assert_eq!(mushroom["only_override_states"], true);
        assert_eq!(mushroom["name"], "kaizer_j2b_brown_mushroom_block");
        let ov = &mushroom["state_overrides"]["down=true,east=false,north=true,south=false,up=true,west=false"];
        assert_eq!(ov["geometry"], "minecraft:geometry.full_block");
        assert!(ov.get("material_instances").is_some(), "must use Geyser `material_instances` key");
        assert!(ov["material_instances"].get("up").is_some());
        assert!(ov["material_instances"].get("down").is_some());
        assert!(ov["material_instances"].get("north").is_some());
        assert_eq!(ov["transformation"]["rotation"], json!([0, 270, 0]));

        let cane = &bm["blocks"]["minecraft:sugar_cane"]["state_overrides"]["age=1"];
        assert_eq!(cane["geometry"], "geometry.kaizer_j2b.cross");
        assert_eq!(cane["collision_box"], false);
        assert!(built.rp_entries.contains_key("models/blocks/kaizer_j2b_cross.geo.json"));
        assert!(built.rp_entries.contains_key("textures/terrain_texture.json"));
    }

    #[test]
    fn emits_unified_more_rows_chest_screen_even_without_custom_overlays() {
        let vfs = PackVfs::from_entries(
            "more_rows_test",
            vec![
                (
                    "assets/demo/items/gem.json".into(),
                    serde_json::to_vec(&json!({ "model": { "type": "minecraft:model", "model": "demo:item/gem" } })).unwrap(),
                ),
                (
                    "assets/demo/models/item/gem.json".into(),
                    serde_json::to_vec(&json!({ "parent": "minecraft:item/generated", "textures": { "layer0": "demo:item/gem" } })).unwrap(),
                ),
                ("assets/demo/textures/item/gem.png".into(), dummy_png(16, 16, [50, 220, 200, 255])),
            ],
        );
        let (mut session, _scan) = run_scan(vfs, vec!["memory".into()], None);
        run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();
        let cs_bytes = built.rp_entries.get("ui/chest_screen.json").expect("ui/chest_screen.json must be emitted when more_rows=true");
        let cs: Value = serde_json::from_slice(cs_bytes).unwrap();
        assert!(cs["small_chest_panel_top_half"]["variables"].is_array());
        assert!(cs["large_chest_panel_top_half"]["variables"].is_array());
    }

    #[test]
    fn deep_merges_bedrock_packs_preserving_registries() {
        let mut p1: IndexMap<String, Vec<u8>> = IndexMap::new();
        p1.insert("manifest.json".into(), serde_json::to_vec(&build_manifest("P1", "p1")).unwrap());
        p1.insert("textures/item_texture.json".into(), serde_json::to_vec(&json!({
            "resource_pack_name": "p1", "texture_name": "atlas.items",
            "texture_data": { "sword_a": { "textures": "textures/items/a" } }
        })).unwrap());
        p1.insert("ui/_ui_defs.json".into(), serde_json::to_vec(&json!({ "ui_defs": ["ui/hud_a.json"] })).unwrap());
        p1.insert("texts/en_US.lang".into(), b"item.a=Alpha\n".to_vec());

        let mut p2: IndexMap<String, Vec<u8>> = IndexMap::new();
        p2.insert("manifest.json".into(), serde_json::to_vec(&build_manifest("P2", "p2")).unwrap());
        p2.insert("textures/item_texture.json".into(), serde_json::to_vec(&json!({
            "resource_pack_name": "p2", "texture_name": "atlas.items",
            "texture_data": { "sword_b": { "textures": "textures/items/b" } }
        })).unwrap());
        p2.insert("ui/_ui_defs.json".into(), serde_json::to_vec(&json!({ "ui_defs": ["ui/hud_a.json", "ui/hud_b.json"] })).unwrap());
        p2.insert("texts/en_US.lang".into(), b"item.a=Ignored\nitem.b=Beta\n".to_vec());

        let tmp = std::env::temp_dir().join("kaizer_merge_test_p2.mcpack");
        std::fs::write(&tmp, zip_entries(&p2, true).unwrap()).unwrap();
        let merged = merge_existing_bedrock_pack(&mut p1, tmp.to_str().unwrap()).unwrap();
        let _ = std::fs::remove_file(&tmp);
        assert!(merged >= 3);

        let it: Value = serde_json::from_slice(p1.get("textures/item_texture.json").unwrap()).unwrap();
        assert!(it["texture_data"].get("sword_a").is_some());
        assert!(it["texture_data"].get("sword_b").is_some());
        let defs: Value = serde_json::from_slice(p1.get("ui/_ui_defs.json").unwrap()).unwrap();
        assert_eq!(defs["ui_defs"], json!(["ui/hud_a.json", "ui/hud_b.json"]));
        let lang = String::from_utf8(p1.get("texts/en_US.lang").unwrap().clone()).unwrap();
        assert!(lang.contains("item.a=Alpha") && lang.contains("item.b=Beta") && !lang.contains("Ignored"));
    }

    #[test]
    fn synthesizes_paletted_permutations_trims_and_composite_models() {
        // 2x1 palette key (dark gray + light gray) -> gold palette
        let mut key_img = ImageBuffer::new(2, 1);
        key_img.put_pixel(0, 0, Rgba([100, 100, 100, 255]));
        key_img.put_pixel(1, 0, Rgba([200, 200, 200, 255]));
        let mut gold_img = ImageBuffer::new(2, 1);
        gold_img.put_pixel(0, 0, Rgba([220, 170, 20, 255]));
        gold_img.put_pixel(1, 0, Rgba([255, 230, 80, 255]));
        let base_trim = dummy_png(16, 16, [100, 100, 100, 255]);

        let atlas = json!({
            "sources": [{
                "type": "paletted_permutations",
                "textures": ["mytrim:trims/models/armor/royal"],
                "palette_key": "mytrim:trims/color_palettes/key",
                "permutations": { "gold": "mytrim:trims/color_palettes/gold" }
            }]
        });

        let comp_item = json!({
            "model": {
                "type": "minecraft:composite",
                "models": [
                    { "type": "minecraft:model", "model": "mytrim:item/part_a" },
                    {
                        "type": "minecraft:model",
                        "model": "mytrim:item/part_b",
                        "transformation": { "translation": [0.0, 0.25, 0.0], "scale": [1.0, 1.0, 1.0] }
                    }
                ]
            }
        });
        let part_a = json!({
            "textures": { "0": "mytrim:item/tex_a" },
            "elements": [{ "from": [6, 0, 6], "to": [10, 8, 10], "faces": { "north": { "texture": "#0" } } }]
        });
        let part_b = json!({
            "textures": { "0": "mytrim:item/tex_b" },
            "elements": [{ "from": [5, 8, 5], "to": [11, 14, 11], "faces": { "north": { "texture": "#0" } } }]
        });

        let vfs = PackVfs::from_entries(
            "trim_comp_test",
            vec![
                ("assets/minecraft/atlases/armor_trims.json".into(), serde_json::to_vec(&atlas).unwrap()),
                ("assets/mytrim/textures/trims/color_palettes/key.png".into(), atlas::encode_rgba_png(&key_img).unwrap()),
                ("assets/mytrim/textures/trims/color_palettes/gold.png".into(), atlas::encode_rgba_png(&gold_img).unwrap()),
                ("assets/mytrim/textures/trims/models/armor/royal.png".into(), base_trim),
                ("assets/mytrim/items/combo_blade.json".into(), serde_json::to_vec(&comp_item).unwrap()),
                ("assets/mytrim/models/item/part_a.json".into(), serde_json::to_vec(&part_a).unwrap()),
                ("assets/mytrim/models/item/part_b.json".into(), serde_json::to_vec(&part_b).unwrap()),
                ("assets/mytrim/textures/item/tex_a.png".into(), dummy_png(16, 16, [255, 0, 0, 255])),
                ("assets/mytrim/textures/item/tex_b.png".into(), dummy_png(16, 16, [0, 255, 0, 255])),
            ],
        );

        let (session, _scan) = run_scan(vfs, vec!["memory".into()], None);
        // 1. Synthesized gold trim texture exists in VFS & registered in armor_layers
        let (_, gold_trim_bytes) = session
            .vfs
            .get_texture("mytrim:trims/models/armor/royal_gold")
            .expect("paletted_permutations must synthesize royal_gold.png");
        let decoded = image::load_from_memory(gold_trim_bytes).unwrap().to_rgba8();
        assert_eq!(decoded.get_pixel(0, 0).0, [220, 170, 20, 255]);
        assert!(session.discovery.armor_layers.contains_key("mytrim:royal_gold"));

        // 2. Composite model merged both elements (from part_a + transformed part_b)
        let blade = session
            .discovery
            .items
            .iter()
            .find(|i| i.item_model.as_deref() == Some("mytrim:combo_blade"))
            .expect("composite item discovered");
        let resolved = session.resolved_models.get(&blade.key).expect("composite model resolved");
        assert_eq!(resolved.elements.len(), 2, "both composite child models must be merged");
        // part_b had y=[8..14] + translation 0.25*16 (+4) => y=[12..18]
        assert!((resolved.elements[1].from[1] - 12.0).abs() < 0.01);
    }

    #[test]
    fn sanitizes_bbmodel_textures_animations_and_clamps_64px() {
        let big_png = dummy_png(128, 128, [120, 40, 200, 255]);
        let b64 = base64::engine::general_purpose::STANDARD.encode(&big_png);
        let bb = json!({
            "name": "Boss-Dragon_01",
            "resolution": { "width": 128, "height": 128 },
            "textures": [
                { "name": "dragon-body-very-long-name.png", "source": format!("data:image/png;base64,{}", b64) }
            ],
            "animations": [
                { "name": "attack_1[heavy]", "loop": "once", "length": 1.5 },
                { "name": "attack_2(alt)", "loop": "loop", "length": 2.0 }
            ],
            "elements": [
                { "from": [0, 0, 0], "to": [16, 16, 16] }
            ]
        });
        let res = bbmodel::sanitize_bbmodel_bytes(
            &serde_json::to_vec(&bb).unwrap(),
            "boss",
            &bbmodel::BbModelOptions::default(),
        )
        .unwrap();
        assert_eq!(res.report.textures_renamed.len(), 1);
        let new_tex = &res.report.textures_renamed[0].to;
        let stem = new_tex.strip_suffix(".png").unwrap_or(new_tex);
        assert!(!stem.contains('-') && stem.len() <= 13);
        assert_eq!(res.report.textures_resized.len(), 1);
        assert_eq!(res.report.textures_resized[0].to_size, [64, 64]);
        assert_eq!(res.report.animations_renamed.len(), 2);
        for r in &res.report.animations_renamed {
            assert!(r.to.chars().all(|c| c.is_ascii_alphabetic()), "invalid anim name: {}", r.to);
        }
        assert!(res.bedrock_entries.contains_key("models/entity/boss_dragon_01.geo.json"));
        assert!(res.bedrock_entries.contains_key("animations/boss_dragon_01.animation.json"));
    }

    #[test]
    fn preserves_composite_sub_model_3axis_display_rotations_in_geometry() {
        // Reproduces ModelEngine 4 composite bone `abyss_warlock/head`:
        // base `head` (no head/tp rotation) + 3 tilted horns (`head/1`, `head/2`, `head/3`)
        let comp_item = json!({
            "model": {
                "type": "minecraft:composite",
                "models": [
                    { "type": "minecraft:model", "model": "modelengine:abyss_warlock/head" },
                    { "type": "minecraft:model", "model": "modelengine:abyss_warlock/head/1" },
                    { "type": "minecraft:model", "model": "modelengine:abyss_warlock/head/2" },
                    { "type": "minecraft:model", "model": "modelengine:abyss_warlock/head/3" }
                ]
            }
        });
        let base_head = json!({
            "textures": { "0": "modelengine:entity/abyss_warlock" },
            "elements": [{
                "from": [5.0, 8.0, 5.0],
                "to": [11.0, 14.5, 11.0],
                "faces": { "north": { "uv": [0, 0, 8, 8], "texture": "#0" } }
            }],
            "display": { "gui": { "rotation": [-150.0, -45.0, 180.0] } }
        });
        let head_1 = json!({
            "textures": { "0": "modelengine:entity/abyss_warlock" },
            "elements": [{
                "from": [7.537268, 15.717968, 6.367944],
                "to": [8.737268, 19.717968, 7.567944],
                "faces": { "north": { "uv": [0, 0, 4, 8], "texture": "#0" } }
            }],
            "display": {
                "head": { "rotation": [-9.519747, 3.0759826, -17.74381] },
                "thirdperson_righthand": { "rotation": [-9.519747, 3.0759826, -17.74381] }
            }
        });
        let head_2 = json!({
            "textures": { "0": "modelengine:entity/abyss_warlock" },
            "elements": [{
                "from": [7.262732, 15.717968, 6.367944],
                "to": [8.462732, 19.717968, 7.567944],
                "faces": { "north": { "uv": [0, 0, 4, 8], "texture": "#0" } }
            }],
            "display": {
                "head": { "rotation": [-9.519747, -3.0759826, 17.74381] },
                "thirdperson_righthand": { "rotation": [-9.519747, -3.0759826, 17.74381] }
            }
        });
        let head_3 = json!({
            "textures": { "0": "modelengine:entity/abyss_warlock" },
            "elements": [{
                "from": [7.4, 15.306612, 6.2954106],
                "to": [8.6, 21.306612, 7.495411],
                "faces": { "north": { "uv": [0, 0, 4, 8], "texture": "#0" } }
            }],
            "display": {
                "head": { "rotation": [-10.0, 0.0, 0.0] },
                "thirdperson_righthand": { "rotation": [-10.0, 0.0, 0.0] }
            }
        });

        // Also test a composite where part 0 ITSELF has a non-identity display.head != part 1
        let dual_tilt_item = json!({
            "model": {
                "type": "minecraft:composite",
                "models": [
                    { "type": "minecraft:model", "model": "modelengine:dual/a" },
                    { "type": "minecraft:model", "model": "modelengine:dual/b" }
                ]
            }
        });
        let dual_a = json!({
            "textures": { "0": "modelengine:entity/abyss_warlock" },
            "elements": [{
                "from": [6.0, 8.0, 6.0], "to": [10.0, 12.0, 10.0],
                "faces": { "north": { "uv": [0, 0, 4, 4], "texture": "#0" } }
            }],
            "display": {
                "head": { "rotation": [0.0, 0.0, 20.0] },
                "thirdperson_righthand": { "rotation": [0.0, 0.0, 20.0] }
            }
        });
        let dual_b = json!({
            "textures": { "0": "modelengine:entity/abyss_warlock" },
            "elements": [{
                "from": [6.0, 8.0, 6.0], "to": [10.0, 12.0, 10.0],
                "faces": { "north": { "uv": [0, 0, 4, 4], "texture": "#0" } }
            }],
            "display": {
                "head": { "rotation": [0.0, 0.0, -20.0] },
                "thirdperson_righthand": { "rotation": [0.0, 0.0, -20.0] }
            }
        });

        let vfs = PackVfs::from_entries(
            "me_comp_rot_test",
            vec![
                ("assets/modelengine/items/abyss_warlock/head.json".into(), serde_json::to_vec(&comp_item).unwrap()),
                ("assets/modelengine/models/abyss_warlock/head.json".into(), serde_json::to_vec(&base_head).unwrap()),
                ("assets/modelengine/models/abyss_warlock/head/1.json".into(), serde_json::to_vec(&head_1).unwrap()),
                ("assets/modelengine/models/abyss_warlock/head/2.json".into(), serde_json::to_vec(&head_2).unwrap()),
                ("assets/modelengine/models/abyss_warlock/head/3.json".into(), serde_json::to_vec(&head_3).unwrap()),
                ("assets/modelengine/items/dual/tilt.json".into(), serde_json::to_vec(&dual_tilt_item).unwrap()),
                ("assets/modelengine/models/dual/a.json".into(), serde_json::to_vec(&dual_a).unwrap()),
                ("assets/modelengine/models/dual/b.json".into(), serde_json::to_vec(&dual_b).unwrap()),
                ("assets/modelengine/textures/entity/abyss_warlock.png".into(), dummy_png(16, 16, [120, 40, 200, 255])),
            ],
        );

        let (mut session, _scan) = run_scan(vfs, vec!["memory".into()], None);
        let head_item = session
            .discovery
            .items
            .iter()
            .find(|i| i.item_model.as_deref() == Some("modelengine:abyss_warlock/head"))
            .expect("abyss_warlock/head discovered")
            .clone();
        let resolved = session.resolved_models.get(&head_item.key).expect("resolved head");
        assert_eq!(resolved.elements.len(), 4);
        assert!(resolved.elements[0].sub_transform.is_none());
        assert!(resolved.elements[1].sub_transform.is_some());
        assert!(resolved.elements[2].sub_transform.is_some());
        assert!(resolved.elements[3].sub_transform.is_some());
        assert!(resolved.display.head.is_none());
        assert!(resolved.display.thirdperson_righthand.is_none());

        // Dual-tilt composite must also strip top-level head/tp_r so part 0 is not double-rotated
        let dual_item = session
            .discovery
            .items
            .iter()
            .find(|i| i.item_model.as_deref() == Some("modelengine:dual/tilt"))
            .expect("dual/tilt discovered")
            .clone();
        let dual_resolved = session.resolved_models.get(&dual_item.key).expect("resolved dual");
        assert!(dual_resolved.display.head.is_none());
        assert!(dual_resolved.display.thirdperson_righthand.is_none());
        assert!(dual_resolved.elements[0].sub_transform.is_some());
        assert!(dual_resolved.elements[1].sub_transform.is_some());

        // Compile full Bedrock geometry and inspect bones
        run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();
        let head_gpath = format!(
            "models/entity/{}.geo.json",
            types::stable_short_id(&head_item.model_ref)
        );
        let geo_bytes = built
            .rp_entries
            .get(&head_gpath)
            .expect("abyss_warlock/head geo emitted");
        let geo: Value = serde_json::from_slice(geo_bytes).unwrap();
        let bones = geo["minecraft:geometry"][0]["bones"].as_array().unwrap();

        let find_bone = |name: &str| -> &Value {
            bones
                .iter()
                .find(|b| b["name"].as_str() == Some(name))
                .unwrap_or_else(|| panic!("missing bone `{}` in {:?}", name, bones))
        };

        // Base cube stays on kz_z
        assert_eq!(find_bone("kz_z")["cubes"].as_array().unwrap().len(), 1);

        // head/1: Java [-9.519747, 3.0759826, -17.74381] -> Bedrock x=+9.5197, y=-3.076, z=-17.7438
        let s0x = find_bone("kz_s0_x");
        let s0y = find_bone("kz_s0_y");
        let s0z = find_bone("kz_s0_z");
        assert_eq!(s0x["parent"], "kz_z");
        assert_eq!(s0y["parent"], "kz_s0_x");
        assert_eq!(s0z["parent"], "kz_s0_y");
        assert!((s0x["rotation"][0].as_f64().unwrap() - 9.5197).abs() < 0.001);
        assert!((s0y["rotation"][1].as_f64().unwrap() - (-3.076)).abs() < 0.001);
        assert!((s0z["rotation"][2].as_f64().unwrap() - (-17.7438)).abs() < 0.001);
        assert_eq!(s0z["cubes"].as_array().unwrap().len(), 1);

        // head/2: Java [-9.519747, -3.0759826, +17.74381] -> Bedrock x=+9.5197, y=+3.076, z=+17.7438
        let s1x = find_bone("kz_s1_x");
        let s1y = find_bone("kz_s1_y");
        let s1z = find_bone("kz_s1_z");
        assert!((s1x["rotation"][0].as_f64().unwrap() - 9.5197).abs() < 0.001);
        assert!((s1y["rotation"][1].as_f64().unwrap() - 3.076).abs() < 0.001);
        assert!((s1z["rotation"][2].as_f64().unwrap() - 17.7438).abs() < 0.001);
        assert_eq!(s1z["cubes"].as_array().unwrap().len(), 1);

        // head/3: Java [-10.0, 0.0, 0.0] -> single bone kz_s2_x (+10.0) directly under kz_z
        let s2x = find_bone("kz_s2_x");
        assert_eq!(s2x["parent"], "kz_z");
        assert!((s2x["rotation"][0].as_f64().unwrap() - 10.0).abs() < 0.001);
        assert_eq!(s2x["cubes"].as_array().unwrap().len(), 1);
        assert!(bones.iter().all(|b| b["name"].as_str() != Some("kz_s2_y")));
        assert!(bones.iter().all(|b| b["name"].as_str() != Some("kz_s2_z")));

        // Verify dual_tilt geometry: both part 0 (+20 Z) and part 1 (-20 Z) get child bones, kz_z has no cubes
        let dual_gpath = format!(
            "models/entity/{}.geo.json",
            types::stable_short_id(&dual_item.model_ref)
        );
        let dual_geo: Value = serde_json::from_slice(built.rp_entries.get(&dual_gpath).unwrap()).unwrap();
        let dbones = dual_geo["minecraft:geometry"][0]["bones"].as_array().unwrap();
        let dz = dbones.iter().find(|b| b["name"] == "kz_z").unwrap();
        assert!(dz.get("cubes").is_none());
        let ds0 = dbones.iter().find(|b| b["name"] == "kz_s0_z").unwrap();
        let ds1 = dbones.iter().find(|b| b["name"] == "kz_s1_z").unwrap();
        assert!((ds0["rotation"][2].as_f64().unwrap() - 20.0).abs() < 0.001);
        assert!((ds1["rotation"][2].as_f64().unwrap() - (-20.0)).abs() < 0.001);
    }

    #[test]
    fn shulker_render_controller_hides_invisible_shulkers() {
        let mut entries: IndexMap<String, Vec<u8>> = IndexMap::new();
        pack::inject_kaizer_display_entity_assets(&mut entries);
        let raw = entries
            .get("render_controllers/shulker.render_controllers.json")
            .expect("shulker render controller must be emitted");
        let v: Value = serde_json::from_slice(raw).unwrap();
        let rc = &v["render_controllers"]["controller.render.shulker"];
        let variants = rc["arrays"]["textures"]["Array.variants"].as_array().unwrap();
        assert_eq!(variants.len(), 17);
        assert_eq!(variants[0], "Texture.black");
        assert_eq!(variants[15], "Texture.white");
        assert_eq!(variants[16], "Texture.undyed");
        assert_eq!(rc["part_visibility"][0]["*"], "!q.is_invisible");
    }

    #[test]
    fn default_tint_bakes_only_tintindex_zero_faces() {
        // 16x16 white PNG texture
        let white_img: image::RgbaImage =
            image::ImageBuffer::from_pixel(16, 16, image::Rgba([255, 255, 255, 255]));
        let white_png = atlas::encode_rgba_png(&white_img).unwrap();

        let mut vfs = PackVfs::empty("tint_test");
        vfs.insert_virtual_file("assets/minecraft/textures/item/custom/sofa.png".into(), white_png);
        vfs.insert_virtual_file(
            "assets/default/items/sofa.json".into(),
            br#"{"model":{"type":"model","model":"item/custom/sofa","tints":[{"type":"dye","default":-8214477}]}}"#.to_vec(),
        );
        vfs.insert_virtual_file(
            "assets/minecraft/models/item/custom/sofa.json".into(),
            br##"{
                "textures": { "0": "item/custom/sofa" },
                "elements": [
                    {
                        "from": [0, 3, 0], "to": [16, 9, 16],
                        "faces": {
                            "up": { "uv": [0, 0, 8, 16], "texture": "#0", "tintindex": 0 }
                        }
                    },
                    {
                        "from": [0, 0, 0], "to": [2, 3, 2],
                        "faces": {
                            "north": { "uv": [8, 0, 16, 16], "texture": "#0" }
                        }
                    }
                ]
            }"##
            .to_vec(),
        );

        let (mut session, _) = run_scan(vfs, vec!["memory".into()], None);
        let sofa = session
            .discovery
            .items
            .iter()
            .find(|i| i.item_model.as_deref() == Some("default:sofa"))
            .expect("default:sofa discovered");
        assert_eq!(sofa.default_tint, Some([130, 168, 51]));

        run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();
        let sheet_bytes = built
            .rp_entries
            .iter()
            .find(|(k, _)| k.starts_with("textures/zmodels/m_") && k.ends_with(".png"))
            .map(|(_, v)| v)
            .expect("sofa texture sheet emitted");
        let img = image::load_from_memory(sheet_bytes).unwrap().to_rgba8();
        // Left half (x=2, y=4): tintindex=0 cushion -> olive green (130, 168, 51)
        assert_eq!(img.get_pixel(2, 4).0, [130, 168, 51, 255]);
        // Right half (x=12, y=4): untinted leg -> untouched white (255, 255, 255)
        assert_eq!(img.get_pixel(12, 4).0, [255, 255, 255, 255]);
    }

    #[test]
    fn non_full_custom_block_emits_block_geometry() {
        let wood_img: image::RgbaImage =
            image::ImageBuffer::from_pixel(16, 16, image::Rgba([160, 120, 80, 255]));
        let wood_png = atlas::encode_rgba_png(&wood_img).unwrap();

        let mut vfs = PackVfs::empty("block_geo_test");
        vfs.insert_virtual_file(
            "assets/minecraft/textures/block/custom/palm_planks.png".into(),
            wood_png,
        );
        vfs.insert_virtual_file(
            "assets/minecraft/models/block/custom/palm_slab.json".into(),
            br#"{"parent":"block/slab","textures":{"bottom":"block/custom/palm_planks","side":"block/custom/palm_planks","top":"block/custom/palm_planks"}}"#
                .to_vec(),
        );
        vfs.insert_virtual_file(
            "assets/minecraft/blockstates/petrified_oak_slab.json".into(),
            br#"{"variants":{"type=bottom,waterlogged=false":{"model":"block/custom/palm_slab"}}}"#
                .to_vec(),
        );

        let mut diags = Vec::new();
        let converted = assets::convert_blocks(&vfs, "kaizer_j2b", &HashMap::new(), &mut diags);
        assert_eq!(converted.count, 1);
        let ov = &converted.block_mappings["blocks"]["minecraft:petrified_oak_slab"]["state_overrides"]
            ["type=bottom,waterlogged=false"];
        let geo_id = ov["geometry"].as_str().unwrap();
        assert!(
            geo_id.starts_with("geometry.kaizer_j2b.b_"),
            "expected custom block geometry, got {}",
            geo_id
        );
        let (_, geo_bytes) = converted
            .geometries
            .iter()
            .find(|(k, _)| k.starts_with("models/blocks/kaizer_j2b_b_"))
            .expect("custom block geo file emitted");
        let geo: Value = serde_json::from_slice(geo_bytes).unwrap();
        let cube = &geo["minecraft:geometry"][0]["bones"][0]["cubes"][0];
        assert_eq!(cube["origin"], json!([-8.0, 0.0, -8.0]));
        assert_eq!(cube["size"], json!([16.0, 8.0, 16.0]));
    }

    #[test]
    fn elytra_2d_animated_and_3d_override_export() {
        let mut vfs = PackVfs::empty("test_elytra");

        let make_png = |w: u32, h: u32, color: [u8; 4]| -> Vec<u8> {
            let img = image::RgbaImage::from_pixel(w, h, image::Rgba(color));
            atlas::encode_rgba_png(&img).unwrap()
        };
        let make_anim_wings = || -> Vec<u8> {
            let mut img = image::RgbaImage::new(64, 64); // 2 frames of 64x32
            for y in 0..32 {
                for x in 0..64 {
                    img.put_pixel(x, y, image::Rgba([255, 80, 0, 255]));
                }
            }
            for y in 32..64 {
                for x in 0..64 {
                    img.put_pixel(x, y, image::Rgba([255, 220, 40, 255]));
                }
            }
            atlas::encode_rgba_png(&img).unwrap()
        };

        let ce_yaml = r#"
items:
  default:flame_elytra:
    material: elytra
    settings:
      equipment:
        slot: chest
        asset-id: default:flame
    data:
      item_name: "<!i><#FF8C00>Flame Elytra"
    textures:
      - minecraft:item/custom/flame_elytra
      - minecraft:item/custom/flame_elytra_broken
  default:phoenix_elytra:
    material: paper
    data:
      item_name: "<!i><gold>Phoenix Elytra"
      glider: {}
      equippable:
        slot: chest
        asset-id: default:phoenix
    textures:
      - minecraft:item/custom/phoenix_elytra
  default:dragon_glider_3d:
    material: paper
    data:
      item_name: "<!i><red>Dragon Glider 3D"
      glider: {}
      equippable:
        slot: chest
    model: default:item/dragon_glider_3d
  default:offhand_wings:
    material: elytra
    data:
      item_name: "<!i><aqua>Offhand Cosmetic"
      equippable:
        slot: offhand
    model: default:item/dragon_glider_3d
equipments:
  default:flame:
    type: component
    wings: minecraft:entity/equipment/wings/flame
  default:phoenix:
    type: component
    wings: minecraft:entity/equipment/wings/phoenix
"#;
        vfs.insert_virtual_file(
            "CraftEngine/resources/test/configuration/items/elytras.yml".into(),
            ce_yaml.as_bytes().to_vec(),
        );
        // 1.21.4+ modern item definition for flame_elytra with broken condition (like CraftEngine generates)
        vfs.insert_virtual_file(
            "assets/default/items/flame_elytra.json".into(),
            serde_json::to_vec(&json!({
                "model": {
                    "type": "minecraft:condition",
                    "property": "minecraft:broken",
                    "on_true": { "type": "minecraft:model", "model": "minecraft:item/custom/flame_elytra_broken" },
                    "on_false": { "type": "minecraft:model", "model": "minecraft:item/custom/flame_elytra" }
                }
            }))
            .unwrap(),
        );
        for t in [
            "assets/minecraft/textures/item/custom/flame_elytra.png",
            "assets/minecraft/textures/item/custom/flame_elytra_broken.png",
            "assets/minecraft/textures/item/custom/phoenix_elytra.png",
            "assets/default/textures/item/dragon_wing.png",
        ] {
            vfs.insert_virtual_file(t.into(), make_png(16, 16, [255, 120, 0, 255]));
        }
        vfs.insert_virtual_file(
            "assets/minecraft/textures/entity/equipment/wings/flame.png".into(),
            make_png(64, 32, [255, 100, 0, 255]),
        );
        vfs.insert_virtual_file(
            "assets/minecraft/textures/entity/equipment/wings/phoenix.png".into(),
            make_anim_wings(),
        );
        vfs.insert_virtual_file(
            "assets/minecraft/textures/entity/equipment/wings/phoenix.png.mcmeta".into(),
            br#"{"animation":{"frametime":4}}"#.to_vec(),
        );
        vfs.insert_virtual_file(
            "assets/default/models/item/dragon_glider_3d.json".into(),
            serde_json::to_vec(&json!({
                "textures": { "0": "default:item/dragon_wing" },
                "elements": [{
                    "from": [2, 2, 7],
                    "to": [14, 14, 9],
                    "faces": {
                        "north": { "uv": [0, 0, 16, 16], "texture": "#0" },
                        "south": { "uv": [0, 0, 16, 16], "texture": "#0" }
                    }
                }]
            }))
            .unwrap(),
        );

        let (mut session, _scan) = run_scan(vfs, vec!["test_elytra".into()], None);
        let opts = ConvertOptions::default();
        let _summary = run_conversion(&mut session, opts, None).unwrap();
        let out = session.built.as_ref().expect("conversion output");

        // 1. Verify kaizer_elytras.json emitted with 3 chest gliders (flame deduplicated, phoenix animated, dragon 3D)
        //    and offhand_wings EXCLUDED!
        let manifest_bytes = out
            .rp_entries
            .get("kaizer_elytras.json")
            .expect("kaizer_elytras.json should be emitted");
        let manifest: Value = serde_json::from_slice(manifest_bytes).unwrap();
        let elytras = manifest["elytras"].as_array().unwrap();
        assert_eq!(elytras.len(), 3, "expected 3 chest gliders, got: {}", manifest);
        assert_eq!(manifest["max_id"], json!(3));

        let flame = elytras
            .iter()
            .find(|e| e["item_model"] == json!("default:flame_elytra"))
            .expect("flame_elytra entry");
        assert_eq!(flame["equipment_asset"], json!("default:flame"));
        assert_eq!(flame["is_3d"], json!(false));
        assert_eq!(flame["frames"], json!(1));

        let phoenix = elytras
            .iter()
            .find(|e| e["item_model"] == json!("default:phoenix_elytra"))
            .expect("phoenix_elytra entry");
        assert_eq!(phoenix["is_3d"], json!(false));
        assert_eq!(phoenix["frames"], json!(2));

        let dragon = elytras
            .iter()
            .find(|e| e["item_model"] == json!("default:dragon_glider_3d"))
            .expect("dragon_glider_3d entry");
        assert_eq!(dragon["is_3d"], json!(true));

        assert!(
            elytras.iter().all(|e| e["item_model"] != json!("default:offhand_wings")),
            "offhand cosmetic wings must NOT be registered as chest glider"
        );

        // 2. Verify overridden vanilla attachables/elytra.json & render controller
        let att: Value = serde_json::from_slice(
            out.rp_entries
                .get("attachables/elytra.json")
                .expect("attachables/elytra.json emitted"),
        )
        .unwrap();
        let desc = &att["minecraft:attachable"]["description"];
        assert_eq!(desc["identifier"], json!("minecraft:elytra"));
        assert_eq!(desc["render_controllers"], json!(["controller.render.kaizer_elytra"]));
        let pre = desc["scripts"]["pre_animation"].as_array().unwrap();
        assert!(
            pre[0].as_str().unwrap().contains("q.property('kaizer:elytra')"),
            "pre_animation must read kaizer:elytra"
        );
        assert!(
            pre.iter().any(|l| l.as_str().unwrap().contains("q.life_time")),
            "animated phoenix elytra must emit life_time frame expression"
        );

        let rc: Value = serde_json::from_slice(
            out.rp_entries
                .get("render_controllers/kaizer_elytra.render_controllers.json")
                .expect("kaizer_elytra render controller emitted"),
        )
        .unwrap();
        let rc_obj = &rc["render_controllers"]["controller.render.kaizer_elytra"];
        assert_eq!(rc_obj["geometry"], json!("Array.geos[v.kz_e]"));
        assert_eq!(
            rc_obj["textures"],
            json!(["Array.skins[v.kz_et]", "Texture.enchanted"])
        );
        // 3D dragon elytra geometry must bind to `body` bone
        let ew_geo_bytes = out
            .rp_entries
            .iter()
            .find(|(k, _)| k.starts_with("models/entity/ew_") && k.ends_with(".geo.json"))
            .map(|(_, v)| v)
            .expect("3D worn elytra geometry emitted");
        let ew_geo: Value = serde_json::from_slice(ew_geo_bytes).unwrap();
        assert_eq!(ew_geo["minecraft:geometry"][0]["bones"][0]["name"], json!("body"));
        assert!(ew_geo["minecraft:geometry"][0]["bones"][0].get("binding").is_none());

        // 3. Verify `ui/ui_common.json` chest-slot custom Elytra icon override emitted
        let ui_common: Value = serde_json::from_slice(
            out.rp_entries
                .get("ui/ui_common.json")
                .expect("ui/ui_common.json should be emitted for custom elytra chest icons"),
        )
        .unwrap();
        assert_eq!(ui_common["namespace"], json!("common"));
        let controls = ui_common["kz_elytra_item_renderer"]["controls"].as_array().unwrap();
        assert!(controls.len() >= 2, "expected vanilla hide + custom elytra icon controls");
        let ui_str = ui_common.to_string();
        assert!(ui_str.contains("§e§c§e§c§0§0§1"), "expected the colour-code marker for ID 1 in ui_common.json");
        // Geyser 2.12's BedrockStyleWriter keeps only colour codes and k/l/o: the marker must be made of them
        let marker = crate::j2b::attachable::elytra_ui_marker(0xABC);
        assert_eq!(marker, "§e§c§e§c§a§b§c");
        assert!(marker.split('§').skip(1).all(|c| c.len() == 1 && "0123456789abcdef".contains(c)));
    }

    #[test]
    fn converts_2d_animated_item_with_mcmeta_and_interpolation() {
        use image::GenericImageView;
        let mut entries: Vec<(String, Vec<u8>)> = Vec::new();
        entries.push(("pack.mcmeta".into(), br#"{"pack":{"pack_format":46,"description":"2d anim"}}"#.to_vec()));

        // 16x48 vertical strip (3 frames: red -> green -> blue) with interpolate=true & frametime=10
        let strip = image::RgbaImage::from_fn(16, 48, |_x, y| {
            if y < 16 {
                image::Rgba([255, 0, 0, 255])
            } else if y < 32 {
                image::Rgba([0, 255, 0, 255])
            } else {
                image::Rgba([0, 0, 255, 255])
            }
        });
        let strip_png = encode_rgba_png(&strip).unwrap();
        entries.push(("assets/myns/textures/item/topaz_sword.png".into(), strip_png));
        entries.push((
            "assets/myns/textures/item/topaz_sword.png.mcmeta".into(),
            br#"{"animation":{"interpolate":true,"frametime":10}}"#.to_vec(),
        ));
        entries.push((
            "assets/myns/models/item/topaz_sword.json".into(),
            br#"{"parent":"minecraft:item/handheld","textures":{"layer0":"myns:item/topaz_sword"}}"#.to_vec(),
        ));
        entries.push((
            "assets/minecraft/items/netherite_sword.json".into(),
            serde_json::to_vec(&json!({
                "model": {
                    "type": "range_dispatch",
                    "property": "custom_model_data",
                    "entries": [
                        { "threshold": 100, "model": { "type": "model", "model": "myns:item/topaz_sword" } }
                    ]
                }
            }))
            .unwrap(),
        ));

        let vfs = PackVfs::from_entries("test_2d_anim", entries);
        let (mut session, _scan) = run_scan(vfs, vec!["test_2d_anim".into()], None);
        let opts = ConvertOptions {
            namespace: "test2d".into(),
            pack_name: "Test 2D Anim".into(),
            convert_animations: true,
            ..ConvertOptions::default()
        };
        let summary = run_conversion(&mut session, opts, None).unwrap();
        let out = session.built.as_ref().expect("conversion output");

        assert_eq!(summary.attachables_generated, 1, "animated 2D sword must emit attachable");
        assert!(summary.animated_layers >= 1, "animated_layers should count 2D anim");
        assert!(out.rp_entries.contains_key("models/entity/flat_16x16.geo.json"), "flat 16x16 texture_meshes geo emitted");

        let att_bytes = out.rp_entries.iter()
            .find(|(k, _)| k.starts_with("attachables/") && k.ends_with(".attachable.json"))
            .map(|(_, v)| v)
            .expect("attachable emitted");
        let att: Value = serde_json::from_slice(att_bytes).unwrap();
        let texs = att["minecraft:attachable"]["description"]["textures"].as_object().unwrap();
        let af_count = texs.keys().filter(|k| k.starts_with("af_")).count();
        assert!(af_count > 3, "interpolate:true must bake blended transition frames (>3, got {})", af_count);

        // Verify render controller cycles array.frames
        let rc_val = out.rp_entries.iter()
            .find(|(k, _)| k.starts_with("render_controllers/"))
            .map(|(_, v)| serde_json::from_slice::<Value>(v).unwrap())
            .expect("render controller emitted");
        let rc_str = rc_val.to_string();
        assert!(rc_str.contains("array.frames"), "render controller must cycle array.frames: {}", rc_str);

        // Verify static inventory icon in textures/zitems/ is cropped frame 0 (16x16)
        let icon_png = out.rp_entries.get("textures/zitems/myns/item/topaz_sword.png").expect("icon PNG emitted");
        let icon_img = image::load_from_memory(icon_png).unwrap();
        assert_eq!(icon_img.dimensions(), (16, 16), "inventory icon must be cropped frame 0 (16x16)");
    }

    #[test]
    fn png_encoder_is_pixel_exact_for_indexed_and_truecolor() {
        // Every candidate is decoded again and compared pixel by pixel (alpha-0 RGB is invisible -> zero).
        let mut seed: u32 = 7;
        let mut rnd = move || {
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            seed >> 8
        };
        let cases: Vec<(u32, u32, usize)> = vec![(1, 1, 1), (3, 5, 2), (17, 9, 4), (33, 7, 16), (64, 64, 200), (61, 37, 256), (40, 40, 900)];
        for (w, h, ncol) in cases {
            let pal: Vec<[u8; 4]> = (0..ncol)
                .map(|i| {
                    let r = rnd();
                    let a = match i % 5 { 0 => 0, 1 => 128, _ => 255 };
                    [(r >> 16) as u8, (r >> 8) as u8, r as u8, a]
                })
                .collect();
            let mut img = image::RgbaImage::new(w, h);
            for p in img.pixels_mut() {
                *p = image::Rgba(pal[(rnd() as usize) % ncol]);
            }
            let png = atlas::encode_rgba_png(&img).unwrap();
            let back = image::load_from_memory(&png).unwrap().to_rgba8();
            assert_eq!(back.dimensions(), (w, h));
            for (a, b) in img.pixels().zip(back.pixels()) {
                let want = if a[3] == 0 { image::Rgba([0, 0, 0, 0]) } else { *a };
                assert_eq!(want, *b, "{}x{} with {} colours changed a pixel", w, h, ncol);
            }
        }
    }

    /// Size report on a real pack (not run by default):
    /// `$env:KZ_J2B_PACK="C:\path\pack.zip"; cargo test --lib -j 1 j2b_pack_size_report -- --ignored --nocapture`
    #[test]
    #[ignore]
    fn j2b_pack_size_report() {
        let Ok(paths) = std::env::var("KZ_J2B_PACK") else {
            eprintln!("KZ_J2B_PACK not set");
            return;
        };
        let paths: Vec<String> = paths.split(';').filter(|s| !s.is_empty()).map(String::from).collect();
        let vfs = PackVfs::load_paths(&paths).unwrap();
        let (mut session, _) = run_scan(vfs, paths.clone(), None);
        run_conversion(&mut session, ConvertOptions::default(), None).unwrap();
        let built = session.built.as_ref().unwrap();
        let sum = |pred: &dyn Fn(&str) -> bool| -> (usize, usize) {
            built
                .rp_entries
                .iter()
                .filter(|(k, _)| pred(k))
                .fold((0, 0), |(n, b), (_, v)| (n + 1, b + v.len()))
        };
        let all = sum(&|_| true);
        let png = sum(&|k| k.ends_with(".png"));
        let zm = sum(&|k| k.starts_with("textures/zmodels/"));
        let mcpack = crate::j2b::pack::zip_entries(&built.rp_entries, true).unwrap();
        eprintln!(
            "files={} bytes={} | png files={} bytes={} | zmodels bytes={} | mcpack={}",
            all.0, all.1, png.0, png.1, zm.1, mcpack.len()
        );
        if let Ok(out) = std::env::var("KZ_J2B_OUT") {
            std::fs::write(std::path::Path::new(&out).join("j2b.mcpack"), &mcpack).unwrap();
        }
    }
}
