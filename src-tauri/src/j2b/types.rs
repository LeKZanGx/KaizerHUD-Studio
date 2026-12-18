//! Core data structures for KaizerHUD Studio's Java-to-Bedrock (J2B) pack converter.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConvertOptions {
    #[serde(default = "default_pack_name")]
    pub pack_name: String,
    #[serde(default = "default_namespace")]
    pub namespace: String,
    /// `"v2"` (default, Geyser format_version 2) or `"v1"` (legacy format_version "1")
    #[serde(default = "default_mapping_version")]
    pub mapping_version: String,
    /// Shared Geyser platform ID (`spigot`, `velocity`, `bungeecord`, `standalone`, `fabric`, `neoforge`, `viaproxy`)
    #[serde(default = "default_geyser_platform")]
    pub geyser_platform: String,
    #[serde(default = "default_true")]
    pub convert_animations: bool,
    #[serde(default = "default_true")]
    pub convert_armor: bool,
    #[serde(default = "default_true")]
    pub convert_blocks: bool,
    #[serde(default = "default_true")]
    pub convert_fonts: bool,
    #[serde(default = "default_true")]
    pub convert_sounds: bool,
    /// Always emit Bedrock MoreRows (`1/2/4/5` row chest resizing via `§z§1§r`..`§z§5§r`) inside `ui/chest_screen.json`
    #[serde(default = "default_true")]
    pub more_rows: bool,
    /// Generate dynamic, collision-free Bedrock Hex RGB gradient font sheets + `plugins/KaizerCore/bedrockhex.json`
    #[serde(default = "default_true")]
    pub bedrock_hex: bool,
    #[serde(default = "default_true")]
    pub hide_back_cosmetics_fp: bool,
    /// Normalize & soft-clamp 1st-person held item position/scale so oversized or extreme-offset models stay on-screen
    #[serde(default = "default_true")]
    pub normalize_firstperson: bool,
    #[serde(default)]
    pub shorten_paths: bool,
    #[serde(default = "default_icon_size")]
    pub icon_size: u32,
    #[serde(default)]
    pub merge_bedrock_pack: Option<String>,
    /// Additional Bedrock `.mcpack`/`.zip` packs to deep-merge (in order)
    #[serde(default)]
    pub merge_bedrock_packs: Vec<String>,
    /// Extra manually added `.bbmodel` files or blueprints folders (combined with auto-detected session `.bbmodel` files)
    #[serde(default)]
    pub extra_bbmodel_paths: Vec<String>,
}

fn default_pack_name() -> String {
    "KaizerJ2B".into()
}
fn default_namespace() -> String {
    "kaizer_j2b".into()
}
fn default_mapping_version() -> String {
    "v2".into()
}
fn default_geyser_platform() -> String {
    "spigot".into()
}
fn default_true() -> bool {
    true
}
fn default_icon_size() -> u32 {
    64
}

impl Default for ConvertOptions {
    fn default() -> Self {
        Self {
            pack_name: default_pack_name(),
            namespace: default_namespace(),
            mapping_version: default_mapping_version(),
            geyser_platform: default_geyser_platform(),
            convert_animations: true,
            convert_armor: true,
            convert_blocks: true,
            convert_fonts: true,
            convert_sounds: true,
            more_rows: true,
            bedrock_hex: true,
            hide_back_cosmetics_fp: true,
            normalize_firstperson: true,
            shorten_paths: false,
            icon_size: default_icon_size(),
            merge_bedrock_pack: None,
            merge_bedrock_packs: Vec::new(),
            extra_bbmodel_paths: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ArmorSlot {
    Helmet,
    Chestplate,
    Leggings,
    Boots,
}

impl ArmorSlot {
    pub fn bedrock_geometry(self) -> &'static str {
        match self {
            ArmorSlot::Helmet => "geometry.player.armor.helmet",
            ArmorSlot::Chestplate => "geometry.player.armor.chestplate",
            ArmorSlot::Leggings => "geometry.player.armor.leggings",
            ArmorSlot::Boots => "geometry.player.armor.boots",
        }
    }

    pub fn bedrock_slot_name(self) -> &'static str {
        match self {
            ArmorSlot::Helmet => "head",
            ArmorSlot::Chestplate => "chest",
            ArmorSlot::Leggings => "legs",
            ArmorSlot::Boots => "feet",
        }
    }

    /// Exact Bedrock player-armor `parent_setup` visibility variable prefix (`variable.<name>_layer_visible = 0.0;`).
    pub fn bedrock_layer_visible_var(self) -> &'static str {
        match self {
            ArmorSlot::Helmet => "helmet",
            ArmorSlot::Chestplate => "chest",
            ArmorSlot::Leggings => "leg",
            ArmorSlot::Boots => "boot",
        }
    }

    pub fn uses_leggings_layer(self) -> bool {
        matches!(self, ArmorSlot::Leggings)
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ItemKind {
    Standard,
    Bow,
    Crossbow,
    Shield,
    Trident,
    Spear,
    FishingRod,
    Armor(ArmorSlot),
    Elytra,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum ItemPredicate {
    Condition {
        property: String,
        #[serde(default)]
        negated: bool,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        index: Option<i32>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        component: Option<String>,
    },
    Match {
        property: String,
        value: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        index: Option<i32>,
    },
    RangeDispatch {
        property: String,
        threshold: f64,
        #[serde(default = "default_scale")]
        scale: f64,
        #[serde(default = "default_true")]
        normalize: bool,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        index: Option<i32>,
    },
}

fn default_scale() -> f64 {
    1.0
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscoveredItem {
    /// Stable unique key for deduplication / UI inspection
    pub key: String,
    /// Deterministic short Bedrock identifier suffix (e.g. `kz_a1b2c3d4`)
    pub bedrock_id: String,
    /// Origin: `vanilla_legacy`, `vanilla_modern`, `itemsadder`, `nexo`, `oraxen`, `craftengine`
    pub source: String,
    /// Vanilla base item ID (`minecraft:paper`, `minecraft:diamond_sword`, etc.)
    pub base_item: String,
    /// Modern 1.21.4+ `minecraft:item_model` identifier if applicable (`ns:path`)
    pub item_model: Option<String>,
    /// Legacy integer CustomModelData if applicable
    pub custom_model_data: Option<i64>,
    /// Legacy damage predicate converted to integer damage
    pub damage: Option<i64>,
    /// Legacy `damaged: 0` -> Unbreakable
    pub unbreakable: bool,
    /// Target Java model reference (`ns:path`, e.g. `myns:item/ruby_sword`)
    pub model_ref: String,
    /// Additional Geyser V2 predicates (from 1.21.4+ `items/` tree)
    pub predicates: Vec<ItemPredicate>,
    /// Human-readable display name
    pub display_name: String,
    /// Classification (standard, bow, crossbow, shield, fishing_rod, armor, elytra)
    pub kind: ItemKind,
    /// Sub-state tag for bow/crossbow/shield/fishing_rod (`pulling_0`, `arrow`, `firework`, `blocking`, `cast`)
    pub state_tag: Option<String>,
    /// Optional equipment asset identifier (`ns:armor_set`)
    pub equipment_asset: Option<String>,
    /// Optional armor protection value
    pub protection_value: Option<i32>,
    /// Whether item supports dyeing
    pub dyeable: bool,
    /// Optional default RGB tint from Java 1.21.4+ `items/*.json` `tints` (`dye.default` or `constant.value`)
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub default_tint: Option<[u8; 3]>,
    /// Optional explicit handheld hint from plugin config
    pub handheld_hint: Option<bool>,
    /// Optional inline textures for synthetic models (Nexo / CraftEngine)
    pub inline_textures: BTreeMap<String, String>,
    /// Optional inline parent model for synthetic models
    pub inline_parent: Option<String>,
    /// Whether this item functions as a chest-slot gliding Elytra (`minecraft:elytra` without a non-chest
    /// `equippable.slot` override, or any item with `glider` + `equippable.slot: chest`).
    #[serde(default)]
    pub is_chest_glider: bool,
    /// Optional dedicated inventory icon model from a 1.21.4+ `select(display_context)` `gui` case,
    /// used when it differs from the in-hand `model_ref` (e.g. ItemsAdder 3D trident + 2D icon).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub gui_model_ref: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ArmorLayerInfo {
    pub asset_id: String,
    pub source: String,
    pub humanoid_texture: Option<String>,
    pub leggings_texture: Option<String>,
    pub wings_texture: Option<String>,
    pub dyeable: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DisplayTransform {
    pub rotation: [f32; 3],
    pub translation: [f32; 3],
    pub scale: [f32; 3],
}

impl DisplayTransform {
    pub fn is_identity(&self) -> bool {
        self.rotation.iter().all(|v| v.abs() < 1e-4)
            && self.translation.iter().all(|v| v.abs() < 1e-4)
            && self.scale.iter().all(|v| (v - 1.0).abs() < 1e-4)
    }
}

impl Default for DisplayTransform {
    fn default() -> Self {
        Self {
            rotation: [0.0, 0.0, 0.0],
            translation: [0.0, 0.0, 0.0],
            scale: [1.0, 1.0, 1.0],
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DisplayMap {
    pub thirdperson_righthand: Option<DisplayTransform>,
    pub thirdperson_lefthand: Option<DisplayTransform>,
    pub firstperson_righthand: Option<DisplayTransform>,
    pub firstperson_lefthand: Option<DisplayTransform>,
    pub head: Option<DisplayTransform>,
    pub gui: Option<DisplayTransform>,
    pub ground: Option<DisplayTransform>,
    pub fixed: Option<DisplayTransform>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ElementRotation {
    pub origin: [f32; 3],
    pub axis: char,
    pub angle: f32,
    pub rescale: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ModelFace {
    pub uv: [f32; 4],
    pub texture: String,
    pub rotation: i32,
    pub tintindex: Option<i32>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ModelElement {
    pub from: [f32; 3],
    pub to: [f32; 3],
    pub rotation: Option<ElementRotation>,
    pub shade: bool,
    pub light_emission: u8,
    pub faces: BTreeMap<String, ModelFace>,
    /// Optional per-sub-model `display.head` / `display.thirdperson_righthand` transform preserved
    /// when merging a Java 1.21.4+ `minecraft:composite` model whose parts have distinct tilt angles.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sub_transform: Option<DisplayTransform>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AnimationMeta {
    pub frametime: u32,
    pub interpolate: bool,
    /// Expanded sequence of frame indices (each repeated by its tick duration or frame spec)
    pub frame_ticks: Vec<(u32, u32)>,
    pub frame_width: Option<u32>,
    pub frame_height: Option<u32>,
}

impl Default for AnimationMeta {
    fn default() -> Self {
        Self {
            frametime: 1,
            interpolate: false,
            frame_ticks: Vec::new(),
            frame_width: None,
            frame_height: None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ResolvedModel {
    pub model_ref: String,
    pub textures: BTreeMap<String, String>,
    pub elements: Vec<ModelElement>,
    pub display: DisplayMap,
    pub is_2d: bool,
    pub is_handheld: bool,
    pub gui_light: String,
    pub ambient_occlusion: bool,
    /// Primary 2D texture (layer0 or first texture) if `is_2d`
    pub primary_texture: Option<String>,
    /// All distinct texture refs (`ns:path`) referenced by faces/layers
    pub used_textures: Vec<String>,
    /// Optional default RGB tint to multiply-bake onto faces with `tintindex == Some(0)`
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub default_tint: Option<[u8; 3]>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConversionDiagnostic {
    pub level: String, // "info" | "warn" | "error"
    pub category: String,
    pub subject: String,
    pub message: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ScanStats {
    pub total_files: usize,
    pub detected_ecosystems: Vec<String>,
    pub items_count: usize,
    pub items_2d: usize,
    pub items_3d: usize,
    pub armor_sets: usize,
    pub blocks_count: usize,
    pub font_providers: usize,
    pub sound_events: usize,
    pub sprite_aliases: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ItemUiRow {
    pub key: String,
    pub bedrock_id: String,
    pub display_name: String,
    pub source: String,
    pub base_item: String,
    pub item_model: Option<String>,
    pub custom_model_data: Option<i64>,
    pub model_ref: String,
    pub kind: ItemKind,
    pub state_tag: Option<String>,
    pub is_3d: bool,
    pub is_handheld: bool,
    #[serde(default)]
    pub hide_fp: bool,
    #[serde(default)]
    pub excluded: bool,
    pub has_animation: bool,
    pub has_armor_layer: bool,
    /// True for internal ModelEngine / BetterModel mob bone models (converted silently for DisplayEntity mode, hidden from normal Items grid)
    #[serde(default)]
    pub is_entity_bone: bool,
    pub needs_webgl_icon: bool,
    /// Data URL (`data:image/png;base64,...`) for 2D items or already-rendered/overridden icons
    pub icon_data_url: Option<String>,
    pub icon_key: String,
    pub predicate_count: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ScanResult {
    pub pack_label: String,
    pub stats: ScanStats,
    pub items: Vec<ItemUiRow>,
    pub armor_layers: Vec<ArmorLayerInfo>,
    #[serde(default)]
    pub bbmodels: Vec<String>,
    pub diagnostics: Vec<ConversionDiagnostic>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConvertSummary {
    pub items_converted: usize,
    pub items_2d: usize,
    pub items_3d: usize,
    pub geometries_generated: usize,
    pub attachables_generated: usize,
    pub atlases_generated: usize,
    pub animated_layers: usize,
    pub armor_attachables: usize,
    pub blocks_converted: usize,
    pub font_glyphs: usize,
    pub font_sheets: usize,
    pub sounds_converted: usize,
    pub lang_files: usize,
    pub webgl_icons_needed: usize,
    pub warnings: usize,
    pub errors: usize,
    pub report_text: String,
    pub items: Vec<ItemUiRow>,
    pub diagnostics: Vec<ConversionDiagnostic>,
}

/// Payload sent to the WebGL renderer in the UI to draw an item/block icon or interactive 3D orbit preview.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PreviewTexAnim {
    /// Total vertical frames in the strip PNG
    pub frame_count: u32,
    /// Sequence of `[frame_index, duration_ticks]` at 20 TPS
    pub frame_ticks: Vec<(u32, u32)>,
    pub interpolate: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PreviewModelPayload {
    pub key: String,
    pub icon_key: String,
    pub model_ref: String,
    pub is_2d: bool,
    pub gui_light: String,
    pub display_gui: Option<DisplayTransform>,
    pub elements: Vec<ModelElement>,
    /// Map of texture ref (`ns:path`) -> `data:image/png;base64,...` (frame 0 for icons, or full strip when `include_animations=true`)
    pub textures: BTreeMap<String, String>,
    /// Optional per-texture `.mcmeta` animation metadata for live 3D preview playback
    #[serde(default)]
    pub texture_anims: BTreeMap<String, PreviewTexAnim>,
    pub primary_texture: Option<String>,
}

/// Deterministic short hash (FNV-1a 64-bit -> `kz_` + 8 hex chars) for Bedrock identifiers.
pub fn stable_short_id(input: &str) -> String {
    let mut h: u64 = 0xcbf29ce484222325;
    for b in input.as_bytes() {
        h ^= *b as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    format!("kz_{:08x}", (h ^ (h >> 32)) as u32)
}

/// Sanitize a string into a valid Bedrock identifier segment (`[a-z0-9_]+`).
pub fn sanitize_id(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        let low = c.to_ascii_lowercase();
        if low.is_ascii_alphanumeric() || low == '_' {
            out.push(low);
        } else {
            out.push('_');
        }
    }
    let trimmed = out.trim_matches('_');
    if trimmed.is_empty() {
        "item".into()
    } else {
        trimmed.to_string()
    }
}

/// Split `"ns:path"` into `(ns, path)`, defaulting namespace to `"minecraft"`.
pub fn split_ns(raw: &str) -> (String, String) {
    let clean = raw.trim().replace('\\', "/");
    if let Some((ns, p)) = clean.split_once(':') {
        (
            ns.trim().to_ascii_lowercase(),
            p.trim_start_matches('/').to_string(),
        )
    } else {
        (
            "minecraft".to_string(),
            clean.trim_start_matches('/').to_string(),
        )
    }
}

/// Normalize `"ns:path"` so `"item/foo"` becomes `"minecraft:item/foo"`.
pub fn normalize_ref(raw: &str) -> String {
    let (ns, p) = split_ns(raw);
    format!("{}:{}", ns, p)
}

/// Build a friendly display name from a model or item path (`myns:item/ruby_sword` -> `"Ruby Sword"`).
pub fn humanize_name(raw: &str) -> String {
    let (_, path) = split_ns(raw);
    let stem = path.rsplit('/').next().unwrap_or(&path);
    let stem = stem.strip_suffix(".json").unwrap_or(stem);
    stem.split(['_', '-', '.'])
        .filter(|s| !s.is_empty())
        .map(|w| {
            let mut ch = w.chars();
            match ch.next() {
                Some(first) => format!("{}{}", first.to_ascii_uppercase(), ch.as_str()),
                None => String::new(),
            }
        })
        .collect::<Vec<_>>()
        .join(" ")
}
