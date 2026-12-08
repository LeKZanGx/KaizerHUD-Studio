//! Dialogue Studio backend (`ui/dialogue.html`):
//! - 6 original procedural RPG UI templates (`royal_kingdom`, `warm_parchment`,
//!   `emerald_grove`, `cyber_neon`, `void_arcane`, `frost_citadel`)
//!   rendered cleanly into crisp RGBA PNGs (100% original art).
//! - LuxDialogues `.yml` importer (`dialogue_import_lux`) converting existing dialogues into
//!   Dialogue Studio projects.
//! - Dual Java + Bedrock Hybrid bundle exporter (`dialogue_export_bundle`):
//!     * `plugins/KaizerCore/dialogues/<id>.yml`
//!     * `<geyser_packs>/KaizerDialogue_<ns>.mcpack` (Bedrock Hybrid: `hud_screen.json` actionbar
//!       typewriter RPG box + `server_form.json` transparent-backdrop clickable RPG bottom form)
//!     * `KaizerDialogue_<ns>_java_pack.zip` (Java resource pack with negative-space font,
//!       bitmap overlays, and shifted ASCII line fonts)

use base64::Engine;
use image::{ImageBuffer, Rgba, RgbaImage};
use indexmap::IndexMap;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::io::Write;
use std::path::PathBuf;
use std::sync::Mutex;
use tauri_plugin_dialog::DialogExt;

use crate::storage::Storage;

/// Dialogue Studio projects live in their own folder `<app data>/dlg_projects/`
/// (HUD projects stay in `projects/`, GUI projects in `gui_projects/`) so the MCP
/// server can read and write them even while the Studio is closed.
pub struct DlgState {
    storage: Mutex<Storage>,
}

impl DlgState {
    pub fn new(dir: PathBuf) -> Result<Self, String> {
        Ok(Self { storage: Mutex::new(Storage::new(dir)?) })
    }
}

const BASE_ATLAS_PNG: &[u8] = include_bytes!("../assets/bedrockhex_atlas.png");

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ThemeInfo {
    pub id: String,
    pub name: String,
    pub accent: String,
    pub text_color: String,
    pub name_color: String,
    pub bg_preview: String,
    pub portrait_preview: String,
    pub answer_preview: String,
    pub answer_box_preview: String,
    pub hand_preview: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DialogueExportPayload {
    pub namespace: Option<String>,
    pub geyser_platform: Option<String>,
    pub file_name: Option<String>,
    /// Java resource pack target: `craftengine` (default), `itemsadder`, `nexo`, `oraxen` or `zip`.
    #[serde(default)]
    pub pack_host: Option<String>,
    /// The dialogue (single export). Ignored when `projects` has entries.
    #[serde(default)]
    pub project: Value,
    /// Several dialogues (the open tabs) exported together: one .mcpack + one Java pack for all of them.
    #[serde(default)]
    pub projects: Vec<Value>,
}

/// Dialogues with their own pictures ("skins") each get one of these Bedrock slots, so packs exported
/// separately never overwrite each other: every pack lists all slots in its UI (real for its own skins,
/// a type + size stub for the rest, like the shared form router). Index sent by KaizerCore = 60 + slot.
pub const SKIN_SLOTS: usize = 32;
pub const SKIN_INDEX_BASE: usize = 60;

/// A dialogue's own pictures (custom box parts and/or NPC avatar) in the export.
#[derive(Debug, Clone)]
struct DlgSkin {
    slot: usize,
    dlg_id: String,
    /// own box pictures (dialogue bg / portrait frame / nameplate / answer box)
    theme: bool,
    /// own NPC avatar
    avatar: bool,
}

impl DlgSkin {
    fn index(&self) -> usize { SKIN_INDEX_BASE + self.slot }
    fn tex(&self, part: &str) -> String { format!("textures/kzdlg/skins/{}/{}", self.dlg_id, part) }
}

/// The skin slot of a dialogue: its saved `bedrockSkinSlot`, else one picked from its id (stable).
fn skin_slot_of(project: &Value, dlg_id: &str) -> usize {
    if let Some(s) = project.get("bedrockSkinSlot").and_then(|v| v.as_u64()) {
        if (s as usize) < SKIN_SLOTS {
            return s as usize;
        }
    }
    let mut h: u32 = 0;
    for b in dlg_id.bytes() {
        h = h.wrapping_mul(31).wrapping_add(b as u32);
    }
    (h as usize) % SKIN_SLOTS
}

/// The hud / server_form element of one skin slot: a panel with the slot's picture when this pack owns
/// the slot, else only type + size (a stub layered on top never hides the real one).
fn skin_slot_panel(img: Option<Value>) -> Value {
    match img {
        Some(i) => json!({ "type": "panel", "size": ["100%", "100%"], "controls": [{ "img": i }] }),
        None => form_branch_stub(),
    }
}

/// Java resource-pack plugins the dialogue pack can be merged into
/// (same folders as the HUD Java export and GUI Studio, see `ui/js/guistudio/gs_export.js`).
const PACK_HOSTS: &[&str] = &["craftengine", "itemsadder", "nexo", "oraxen"];

/// Adds the Java pack files for one pack plugin to the bundle; returns (label, folder, how to apply).
fn add_java_pack_for_host(
    bundle: &mut IndexMap<String, Vec<u8>>,
    host: &str,
    ns: &str,
    java_pack: &IndexMap<String, Vec<u8>>,
) -> (&'static str, String, &'static str) {
    let (label, dir, with_mcmeta, apply) = match host {
        "itemsadder" => (
            "ItemsAdder",
            format!("plugins/ItemsAdder/contents/{}_dialogue/resourcepack", ns),
            false,
            "Run /iazip - ItemsAdder rebuilds its pack and sends it to players.",
        ),
        "nexo" => (
            "Nexo",
            format!("plugins/Nexo/pack/external_packs/{}_dialogue", ns),
            true,
            "Reload Nexo (or restart) so it rebuilds its pack.",
        ),
        "oraxen" => (
            "Oraxen",
            "plugins/Oraxen/pack".to_string(),
            false,
            "Reload Oraxen (or restart) so it rebuilds its pack.",
        ),
        _ => (
            "CraftEngine",
            format!("plugins/CraftEngine/resources/kaizer_dialogue_{}/resourcepack", ns),
            false,
            "Run /ce reload all - CraftEngine rebuilds its pack and sends it to players.",
        ),
    };
    for (k, v) in java_pack {
        if k.starts_with("assets/") || (with_mcmeta && k == "pack.mcmeta") {
            bundle.insert(format!("{}/{}", dir, k), v.clone());
        }
    }
    if host == "craftengine" {
        let pack_yml = format!(
            "author: KaizerHUD Studio\nversion: 1.0.0\ndescription: KaizerCore RPG Dialogue pack ({ns})\nnamespace: {ns}\nenable: true\n",
            ns = ns
        );
        bundle.insert(
            format!("plugins/CraftEngine/resources/kaizer_dialogue_{}/pack.yml", ns),
            pack_yml.into_bytes(),
        );
    }
    let shown = if host == "craftengine" {
        format!("plugins/CraftEngine/resources/kaizer_dialogue_{}", ns)
    } else {
        dir
    };
    (label, shown, apply)
}

pub const BUILTIN_THEMES: &[&str] = &[
    "royal_kingdom",
    "warm_parchment",
    "emerald_grove",
    "cyber_neon",
    "void_arcane",
    "frost_citadel",
];

struct ThemePalette {
    id: &'static str,
    name: &'static str,
    accent: &'static str,
    text_color: &'static str,
    name_color: &'static str,
    fill_top: [u8; 4],
    fill_bot: [u8; 4],
    border_outer: [u8; 4],
    border_mid: [u8; 4],
    border_inner: [u8; 4],
    ornament: [u8; 4],
    ans_top: [u8; 4],
    ans_bot: [u8; 4],
    ans_hover_top: [u8; 4],
    ans_hover_bot: [u8; 4],
    chamfer: bool,
    crown: bool,
    top_gem: bool,
}

fn palette_for(id: &str) -> ThemePalette {
    match id {
        "warm_parchment" => ThemePalette {
            id: "warm_parchment",
            name: "Warm Parchment",
            accent: "#d97706",
            text_color: "#3f2e1d",
            name_color: "#fef3c7",
            fill_top: [242, 229, 198, 246],
            fill_bot: [226, 206, 168, 250],
            border_outer: [58, 36, 18, 255],
            border_mid: [138, 88, 42, 255],
            border_inner: [196, 154, 96, 255],
            ornament: [184, 52, 42, 255],
            ans_top: [238, 223, 189, 244],
            ans_bot: [220, 198, 158, 248],
            ans_hover_top: [252, 238, 196, 252],
            ans_hover_bot: [236, 214, 158, 255],
            chamfer: false,
            crown: false,
            top_gem: false,
        },
        "emerald_grove" => ThemePalette {
            id: "emerald_grove",
            name: "Emerald Grove",
            accent: "#a8e063",
            text_color: "#eefbe2",
            name_color: "#dcf7a8",
            fill_top: [34, 88, 50, 244],
            fill_bot: [20, 62, 34, 248],
            border_outer: [16, 28, 16, 255],
            border_mid: [110, 168, 82, 255],
            border_inner: [58, 102, 46, 255],
            ornament: [198, 238, 142, 255],
            ans_top: [30, 78, 44, 242],
            ans_bot: [18, 56, 30, 248],
            ans_hover_top: [44, 104, 56, 250],
            ans_hover_bot: [28, 74, 40, 255],
            chamfer: false,
            crown: false,
            top_gem: true,
        },
        "cyber_neon" => ThemePalette {
            id: "cyber_neon",
            name: "Cyber Neon",
            accent: "#22d3ee",
            text_color: "#d9f6ff",
            name_color: "#7ef0ff",
            fill_top: [16, 28, 44, 240],
            fill_bot: [9, 16, 28, 248],
            border_outer: [4, 8, 14, 255],
            border_mid: [34, 180, 216, 255],
            border_inner: [18, 84, 110, 255],
            ornament: [126, 240, 255, 255],
            ans_top: [14, 24, 40, 242],
            ans_bot: [8, 14, 24, 248],
            ans_hover_top: [20, 38, 60, 250],
            ans_hover_bot: [12, 24, 40, 255],
            chamfer: true,
            crown: false,
            top_gem: false,
        },
        "void_arcane" => ThemePalette {
            id: "void_arcane",
            name: "Void Arcane",
            accent: "#c084fc",
            text_color: "#f0e4ff",
            name_color: "#e3b3ff",
            fill_top: [56, 24, 80, 244],
            fill_bot: [32, 14, 50, 248],
            border_outer: [12, 5, 20, 255],
            border_mid: [168, 92, 220, 255],
            border_inner: [96, 46, 136, 255],
            ornament: [230, 150, 255, 255],
            ans_top: [48, 20, 70, 242],
            ans_bot: [28, 12, 44, 248],
            ans_hover_top: [66, 30, 94, 250],
            ans_hover_bot: [42, 20, 62, 255],
            chamfer: false,
            crown: false,
            top_gem: true,
        },
        "frost_citadel" => ThemePalette {
            id: "frost_citadel",
            name: "Frost Citadel",
            accent: "#0369a1",
            text_color: "#122c44",
            name_color: "#0e2a40",
            fill_top: [172, 206, 236, 246],
            fill_bot: [128, 168, 210, 250],
            border_outer: [18, 38, 62, 255],
            border_mid: [84, 140, 196, 255],
            border_inner: [214, 236, 252, 255],
            ornament: [255, 255, 255, 255],
            ans_top: [158, 194, 228, 244],
            ans_bot: [120, 160, 202, 248],
            ans_hover_top: [188, 218, 244, 252],
            ans_hover_bot: [148, 186, 224, 255],
            chamfer: true,
            crown: false,
            top_gem: false,
        },
        _ => ThemePalette {
            id: "royal_kingdom",
            name: "Royal Kingdom",
            accent: "#f5c542",
            text_color: "#fff5d6",
            name_color: "#ffea9f",
            fill_top: [194, 72, 58, 244],
            fill_bot: [148, 44, 38, 248],
            border_outer: [42, 16, 14, 255],
            border_mid: [236, 186, 78, 255],
            border_inner: [166, 98, 36, 255],
            ornament: [255, 228, 128, 255],
            ans_top: [168, 56, 46, 242],
            ans_bot: [128, 36, 32, 248],
            ans_hover_top: [212, 88, 62, 250],
            ans_hover_bot: [168, 56, 42, 255],
            chamfer: false,
            crown: true,
            top_gem: false,
        },
    }
}

fn lerp_u8(a: u8, b: u8, t: f32) -> u8 {
    (a as f32 + (b as f32 - a as f32) * t)
        .round()
        .clamp(0.0, 255.0) as u8
}

fn encode_png(img: &RgbaImage) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    let enc = image::codecs::png::PngEncoder::new(&mut out);
    image::ImageEncoder::write_image(
        enc,
        img.as_raw(),
        img.width(),
        img.height(),
        image::ExtendedColorType::Rgba8,
    )
    .map_err(|e| format!("PNG encode failed: {}", e))?;
    Ok(out)
}

fn draw_panel(
    w: u32,
    h: u32,
    pal: &ThemePalette,
    top_col: [u8; 4],
    bot_col: [u8; 4],
    with_crown: bool,
) -> RgbaImage {
    let mut img = ImageBuffer::from_pixel(w, h, Rgba([0, 0, 0, 0]));
    let top_pad: u32 = if with_crown { 5 } else { 0 };
    let bh = h.saturating_sub(top_pad);

    for y in 0..bh {
        let py = y + top_pad;
        let t = if bh <= 1 { 0.0 } else { y as f32 / (bh - 1) as f32 };
        let fill = Rgba([
            lerp_u8(top_col[0], bot_col[0], t),
            lerp_u8(top_col[1], bot_col[1], t),
            lerp_u8(top_col[2], bot_col[2], t),
            lerp_u8(top_col[3], bot_col[3], t),
        ]);
        for x in 0..w {
            let dx = x.min(w - 1 - x);
            let dy = y.min(bh - 1 - y);
            if pal.chamfer && (dx + dy) < 4 {
                continue;
            }
            if !pal.chamfer && dx == 0 && dy == 0 {
                continue;
            }
            let px = if (pal.chamfer && (dx + dy) == 4) || dx == 0 || dy == 0 {
                Rgba(pal.border_outer)
            } else if (pal.chamfer && (dx + dy) == 5) || dx == 1 || dy == 1 {
                Rgba(pal.border_mid)
            } else if (pal.chamfer && (dx + dy) == 6) || dx == 2 || dy == 2 {
                Rgba(pal.border_inner)
            } else {
                fill
            };
            img.put_pixel(x, py, px);
        }
    }

    // Ornate 4-corner filigree L-brackets for RPG panels (100% original procedural pixel art)
    if w >= 24 && bh >= 20 {
        let orn = Rgba(pal.ornament);
        let mid_c = Rgba(pal.border_mid);
        let out = Rgba(pal.border_outer);
        let hi = Rgba([
            lerp_u8(pal.ornament[0], 255, 0.55),
            lerp_u8(pal.ornament[1], 255, 0.55),
            lerp_u8(pal.ornament[2], 255, 0.55),
            255,
        ]);
        if !pal.chamfer && w >= 64 && bh >= 32 {
            // Symmetric corner filigree brackets (4px arms + bright specular corner gem)
            let corners: &[(u32, u32, i32, i32)] = &[
                (0, top_pad, 1, 1),
                (w - 1, top_pad, -1, 1),
                (0, h - 1, 1, -1),
                (w - 1, h - 1, -1, -1),
            ];
            for &(cx, cy, sx, sy) in corners {
                let put = |img: &mut RgbaImage, dx: i32, dy: i32, c: Rgba<u8>| {
                    let px = cx as i32 + dx * sx;
                    let py = cy as i32 + dy * sy;
                    if px >= 0 && py >= 0 && (px as u32) < w && (py as u32) < h {
                        img.put_pixel(px as u32, py as u32, c);
                    }
                };
                // Outer corner cap
                put(&mut img, 0, 0, out);
                put(&mut img, 1, 0, orn);
                put(&mut img, 0, 1, orn);
                put(&mut img, 1, 1, hi);
                put(&mut img, 2, 1, orn);
                put(&mut img, 1, 2, orn);
                put(&mut img, 2, 2, mid_c);
                put(&mut img, 3, 1, orn);
                put(&mut img, 1, 3, orn);
                put(&mut img, 4, 2, out);
                put(&mut img, 2, 4, out);
            }
        } else {
            for &(cx, cy) in &[
                (2u32, top_pad + 2),
                (w - 3, top_pad + 2),
                (2, h - 3),
                (w - 3, h - 3),
            ] {
                if cx < w && cy < h {
                    img.put_pixel(cx, cy, orn);
                }
            }
        }
        // Crown crest for Royal Kingdom, or a small centered diamond gem for gem themes
        if with_crown && w >= 60 && !pal.crown && pal.top_gem {
            let mid = w / 2;
            // Crisp 5-row diamond (widths 1,3,5,3,1) with a bright center spark
            for (row, half) in [(0i32, 0i32), (1, 1), (2, 2), (3, 1), (4, 0)] {
                for ox in -half..=half {
                    let x = (mid as i32 + ox) as u32;
                    let y = row as u32;
                    if x < w && y < h {
                        let c = if row == 2 && ox == 0 { hi } else { orn };
                        img.put_pixel(x, y, c);
                    }
                }
            }
        }
        if with_crown && w >= 60 && pal.crown {
            let mid = w / 2;
            let crown_rows: &[(i32, i32, bool)] = &[
                (0, 0, true),
                (-4, 1, true), (0, 1, true), (4, 1, true),
                (-5, 2, true), (-4, 2, true), (-2, 2, false), (0, 2, true), (2, 2, false), (4, 2, true), (5, 2, true),
                (-5, 3, true), (-3, 3, true), (-1, 3, true), (0, 3, true), (1, 3, true), (3, 3, true), (5, 3, true),
                (-6, 4, false), (-5, 4, true), (-4, 4, true), (-3, 4, true), (-2, 4, true), (-1, 4, true),
                (0, 4, true), (1, 4, true), (2, 4, true), (3, 4, true), (4, 4, true), (5, 4, true), (6, 4, false),
                (-6, 5, true), (-5, 5, true), (-4, 5, true), (-3, 5, true), (-2, 5, true), (-1, 5, true),
                (0, 5, true), (1, 5, true), (2, 5, true), (3, 5, true), (4, 5, true), (5, 5, true), (6, 5, true),
            ];
            for &(ox, oy, gold) in crown_rows {
                let x = (mid as i32 + ox) as u32;
                let y = oy as u32;
                if x < w && y < h {
                    img.put_pixel(x, y, if gold { orn } else { out });
                }
            }
            // Ruby center jewel
            if mid < w && 4 < h {
                img.put_pixel(mid, 4, Rgba([225, 48, 62, 255]));
            }
        }
    }

    img
}

fn draw_fog_png(w: u32, h: u32) -> RgbaImage {
    ImageBuffer::from_fn(w, h, |_x, y| {
        let t = (y as f32 / (h.saturating_sub(1).max(1) as f32)).powf(1.5);
        let a = (t * 175.0).round().clamp(0.0, 210.0) as u8;
        Rgba([8, 8, 12, a])
    })
}

fn draw_pointer_hand_png(pal: &ThemePalette) -> RgbaImage {
    // Original 16x12 pixel-art golden pointing hand cursor (pointing right toward the active choice)
    let mut img = ImageBuffer::from_pixel(16, 12, Rgba([0, 0, 0, 0]));
    let out = Rgba(pal.border_outer);
    let mid = Rgba(pal.border_mid);
    let hi = Rgba(pal.ornament);
    let pattern = [
        ".....#####......",
        "....#*****#.....",
        "...#**+++**#####",
        ".###**++++++++*#",
        "#***++++++++++*#",
        "#**++++++******#",
        "#***+++++#######",
        ".#**+++++#......",
        "..#**++**#......",
        "...#****#.......",
        "....####........",
        "................",
    ];
    for (y, row) in pattern.iter().enumerate() {
        for (x, ch) in row.chars().enumerate() {
            let col = match ch {
                '#' => out,
                '*' => mid,
                '+' => hi,
                _ => continue,
            };
            img.put_pixel(x as u32, y as u32, col);
        }
    }
    img
}

fn draw_pointer_hand_tall_png(pal: &ThemePalette) -> RgbaImage {
    // 16x64 tall glyph variant (hand at y=0..12, transparent below) so Java bitmap font
    // can place the hand up to y=-49 above ActionBar baseline while obeying ascent <= height (64).
    let hand = draw_pointer_hand_png(pal);
    let mut tall = ImageBuffer::from_pixel(16, 64, Rgba([0, 0, 0, 0]));
    for y in 0..12u32 {
        for x in 0..16u32 {
            tall.put_pixel(x, y, *hand.get_pixel(x, y));
        }
    }
    tall
}

fn draw_arrow_png(pal: &ThemePalette) -> RgbaImage {
    let mut img = ImageBuffer::from_pixel(10, 10, Rgba([0, 0, 0, 0]));
    let out = Rgba(pal.border_outer);
    let fill = Rgba(pal.ornament);
    let pattern = [
        "..#.......",
        "..##......",
        "..#*#.....",
        "..#**#....",
        "..#***#...",
        "..#***#...",
        "..#**#....",
        "..#*#.....",
        "..##......",
        "..#.......",
    ];
    for (y, row) in pattern.iter().enumerate() {
        for (x, ch) in row.chars().enumerate() {
            if ch == '#' {
                img.put_pixel(x as u32, y as u32, out);
            } else if ch == '*' {
                img.put_pixel(x as u32, y as u32, fill);
            }
        }
    }
    img
}

fn draw_default_avatar_png(pal: &ThemePalette) -> RgbaImage {
    // Crisp 24x24 stylized RPG emblem/silhouette placeholder (user can upload any custom NPC portrait)
    let mut img = ImageBuffer::from_pixel(24, 24, Rgba([0, 0, 0, 0]));
    let bg_top = pal.fill_top;
    let bg_bot = pal.fill_bot;
    for y in 0..24u32 {
        let t = y as f32 / 23.0;
        let bg = Rgba([
            lerp_u8(bg_top[0], bg_bot[0], t),
            lerp_u8(bg_top[1], bg_bot[1], t),
            lerp_u8(bg_top[2], bg_bot[2], t),
            220,
        ]);
        for x in 0..24u32 {
            img.put_pixel(x, y, bg);
        }
    }
    let gold = Rgba(pal.ornament);
    let shade = Rgba(pal.border_mid);
    let out = Rgba(pal.border_outer);
    // Simple pixel bust silhouette (head + shoulders)
    for y in 5..13u32 {
        for x in 8..16u32 {
            let edge = x == 8 || x == 15 || y == 5 || y == 12;
            img.put_pixel(x, y, if edge { out } else { gold });
        }
    }
    // Eyes
    img.put_pixel(10, 9, out);
    img.put_pixel(13, 9, out);
    // Shoulders
    for y in 14..22u32 {
        for x in 5..19u32 {
            if y == 14 && (x == 5 || x == 18) {
                continue;
            }
            let edge = x == 5 || x == 18 || y == 14 || y == 21;
            img.put_pixel(x, y, if edge { out } else { shade });
        }
    }
    img
}

struct ThemeAssets {
    dialogue_bg: Vec<u8>,
    portrait_frame: Vec<u8>,
    default_avatar: Vec<u8>,
    nameplate: Vec<u8>,
    answer_box: Vec<u8>,
    answer_bg: Vec<u8>,
    answer_hover: Vec<u8>,
    pointer_hand: Vec<u8>,
    pointer_hand_tall: Vec<u8>,
    arrow: Vec<u8>,
    fog: Vec<u8>,
}

fn generate_theme_assets(theme_id: &str) -> Result<ThemeAssets, String> {
    let pal = palette_for(theme_id);
    Ok(ThemeAssets {
        dialogue_bg: encode_png(&draw_panel(224, 68, &pal, pal.fill_top, pal.fill_bot, pal.crown || pal.top_gem))?,
        portrait_frame: encode_png(&draw_panel(36, 36, &pal, pal.fill_top, pal.fill_bot, false))?,
        default_avatar: encode_png(&draw_default_avatar_png(&pal))?,
        nameplate: encode_png(&draw_panel(92, 16, &pal, pal.ans_top, pal.ans_bot, false))?,
        answer_box: encode_png(&draw_panel(166, 54, &pal, pal.fill_top, pal.fill_bot, false))?,
        answer_bg: encode_png(&draw_panel(168, 22, &pal, pal.ans_top, pal.ans_bot, false))?,
        answer_hover: encode_png(&draw_panel(
            168,
            22,
            &pal,
            pal.ans_hover_top,
            pal.ans_hover_bot,
            false,
        ))?,
        pointer_hand: encode_png(&draw_pointer_hand_png(&pal))?,
        pointer_hand_tall: encode_png(&draw_pointer_hand_tall_png(&pal))?,
        arrow: encode_png(&draw_arrow_png(&pal))?,
        fog: encode_png(&draw_fog_png(64, 64))?,
    })
}

fn decode_data_url_png(raw: &str) -> Option<Vec<u8>> {
    let s = raw.trim();
    if s.is_empty() {
        return None;
    }
    let b64 = s.strip_prefix("data:image/png;base64,").unwrap_or(s);
    base64::engine::general_purpose::STANDARD.decode(b64).ok()
}

fn safe_id(s: &str, fallback: &str) -> String {
    let out: String = s
        .trim()
        .to_ascii_lowercase()
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '_' || c == '-' {
                c
            } else {
                '_'
            }
        })
        .collect();
    let trimmed = out.trim_matches('_').to_string();
    if trimmed.is_empty() {
        fallback.to_string()
    } else {
        trimmed
    }
}

fn geyser_pack_dir(platform: &str) -> &'static str {
    match platform {
        "velocity" => "plugins/geyser-velocity/packs",
        "bungeecord" => "plugins/Geyser-BungeeCord/packs",
        "standalone" => "packs",
        "fabric" => "config/Geyser-Fabric/packs",
        "neoforge" => "config/Geyser-NeoForge/packs",
        "viaproxy" => "plugins/Geyser-ViaProxy/packs",
        _ => "plugins/Geyser-Spigot/packs",
    }
}

/// Extract clean 128x128 white ASCII sheet (`0x20..0x7E`) from bundled `bedrockhex_atlas.png`
/// so Java dialogue text fonts (`name.json`, `line_0..3.json`) render crisp Minecraft pixels at exact ascents.
fn build_java_ascii_sheet() -> Result<Vec<u8>, String> {
    let atlas = image::load_from_memory(BASE_ATLAS_PNG)
        .map_err(|e| format!("Failed to decode base font atlas: {}", e))?
        .to_rgba8();
    let mut sheet = ImageBuffer::from_pixel(128, 48, Rgba([0, 0, 0, 0]));
    // 6 rows x 16 cols = 96 slots covering 0x20 (' ') .. 0x7F (128x48 => 48 % 6 == 0 for MC Java!)
    for code in 0x21u32..=0x7Eu32 {
        let src_idx = (code - 0x21) as u32;
        let scol = (src_idx % 16) * 16;
        let srow = (src_idx / 16) * 16;

        let dst_idx = code - 0x20;
        let dcol = (dst_idx % 16) * 8;
        let drow = (dst_idx / 16) * 8;
        for y in 0..8u32 {
            for x in 0..8u32 {
                let px = atlas.get_pixel(scol + x * 2, srow + y * 2);
                if px[3] > 0 {
                    sheet.put_pixel(dcol + x, drow + y, Rgba([255, 255, 255, 255]));
                }
            }
        }
    }
    encode_png(&sheet)
}

/// 128x384 tall-cell ASCII sheet (6 rows x 64px cells, 8x8 glyph at top y=0..8 of each cell).
/// Keeps pixel scale 1:1 (height=64 / cell=64) while allowing high ascents (up to +64) above the
/// ActionBar baseline for the floating above-right Answer Box without violating MC's ascent <= height rule.
fn build_java_ascii_tall_sheet() -> Result<Vec<u8>, String> {
    let atlas = image::load_from_memory(BASE_ATLAS_PNG)
        .map_err(|e| format!("Failed to decode base font atlas: {}", e))?
        .to_rgba8();
    let mut sheet = ImageBuffer::from_pixel(128, 384, Rgba([0, 0, 0, 0]));
    for code in 0x21u32..=0x7Eu32 {
        let src_idx = (code - 0x21) as u32;
        let scol = (src_idx % 16) * 16;
        let srow = (src_idx / 16) * 16;

        let dst_idx = code - 0x20;
        let dcol = (dst_idx % 16) * 8;
        let drow = (dst_idx / 16) * 64;
        for y in 0..8u32 {
            for x in 0..8u32 {
                let px = atlas.get_pixel(scol + x * 2, srow + y * 2);
                if px[3] > 0 {
                    sheet.put_pixel(dcol + x, drow + y, Rgba([255, 255, 255, 255]));
                }
            }
        }
    }
    encode_png(&sheet)
}

fn build_java_space_provider() -> Value {
    // Powers-of-two negative & positive advance spaces in PUA U+E100..U+E11F
    let mut advances = Map::new();
    let offsets: &[(u32, i32)] = &[
        (0xE100, -1), (0xE101, -2), (0xE102, -4), (0xE103, -8),
        (0xE104, -16), (0xE105, -32), (0xE106, -64), (0xE107, -128),
        (0xE108, -256), (0xE109, -512),
        (0xE110, 1), (0xE111, 2), (0xE112, 4), (0xE113, 8),
        (0xE114, 16), (0xE115, 32), (0xE116, 64), (0xE117, 128),
        (0xE118, 256), (0xE119, 512),
    ];
    for &(cp, adv) in offsets {
        if let Some(ch) = char::from_u32(cp) {
            advances.insert(ch.to_string(), json!(adv));
        }
    }
    json!({
        "type": "space",
        "advances": advances
    })
}

fn build_java_line_font_json(ns: &str, ascent: i32) -> Value {
    build_java_sheet_font_json(ns, "ascii.png", ascent, 8)
}

fn build_java_tall_line_font_json(ns: &str, ascent: i32) -> Value {
    build_java_sheet_font_json(ns, "ascii_tall.png", ascent, 64)
}

fn build_java_sheet_font_json(ns: &str, file_name: &str, ascent: i32, height: i32) -> Value {
    let mut rows: Vec<String> = Vec::with_capacity(6);
    for r in 0..6u32 {
        let mut s = String::with_capacity(16);
        for c in 0..16u32 {
            let cp = 0x20 + r * 16 + c;
            if cp == 0x20 || cp == 0x7F {
                s.push('\u{0000}');
            } else if let Some(ch) = char::from_u32(cp) {
                s.push(ch);
            }
        }
        rows.push(s);
    }
    json!({
        "providers": [
            build_java_space_provider(),
            {
                "type": "bitmap",
                "file": format!("{}:dialogue/{}", ns, file_name),
                "ascent": ascent,
                "height": height,
                "chars": rows
            },
            {
                "type": "reference",
                "id": "minecraft:default"
            }
        ]
    })
}

/// `(not ((#kzdlg_raw - '<tag>') = #kzdlg_raw))` visibility binding of the HUD dialogue box
fn hud_tag_bindings(tag: &str) -> Value {
    json!([{
        "binding_type": "view",
        "binding_condition": "always",
        "source_property_name": format!("(not ((#kzdlg_raw - '{}') = #kzdlg_raw))", tag),
        "target_property_name": "#visible"
    }])
}

fn build_bedrock_hud_screen_json(theme_ids: &[String], avatar_ids: &[String], skins: &[DlgSkin]) -> Value {
    // Hook inside `hud_actionbar_text` (created ONLY by `hud_actionbar_text_factory` when an ActionBar
    // is active, with `$actionbar_text` bound into each control's `property_bag.#kzdlg_raw`):
    // - When idle (no ActionBar), `hud_actionbar_text` does not exist => dialogue box is 100% invisible!
    // - Normal ActionBar (no "kzdlg|") => `vanilla_actionbar` renders identically to vanilla.
    // - Dialogue ActionBar ("kzdlg|...") => `vanilla_actionbar` hides and `kz_dialogue_hud` renders:
    //     Marker format (exact 40-byte fixed header):
    //       "kzdlg|<2-char themeIdx><2-char flags>|a<2-char avatarIdx>|<24-byte padded speaker>|<body>"
    //       bytes 0..15  = prefix "kzdlg|00f1|a00|"
    //       bytes 15..39 = speaker (24 UTF-8 bytes)
    //       byte  39     = '|'
    //       bytes 40..   = body

    let mut bg_controls: Vec<Value> = Vec::new();
    for (ti, tid) in theme_ids.iter().enumerate() {
        let tag = format!("kzdlg|{:02}", ti);
        bg_controls.push(json!({
            format!("bg_{}", tid): {
                "type": "image",
                "texture": format!("textures/kzdlg/{}/dialogue_bg", tid),
                "size": ["100%", "100%"],
                "layer": 2,
                "property_bag": { "#kzdlg_raw": "$actionbar_text" },
                "bindings": [
                    {
                        "binding_type": "view",
                        "binding_condition": "always",
                        "source_property_name": format!("(not ((#kzdlg_raw - '{}') = #kzdlg_raw))", tag),
                        "target_property_name": "#visible"
                    }
                ]
            }
        }));
    }

    let mut portrait_frame_controls: Vec<Value> = Vec::new();
    for (ti, tid) in theme_ids.iter().enumerate() {
        let tag = format!("kzdlg|{:02}", ti);
        portrait_frame_controls.push(json!({
            format!("pf_{}", tid): {
                "type": "image",
                "texture": format!("textures/kzdlg/{}/portrait_frame", tid),
                "size": ["100%", "100%"],
                "layer": 5,
                "property_bag": { "#kzdlg_raw": "$actionbar_text" },
                "bindings": [
                    {
                        "binding_type": "view",
                        "binding_condition": "always",
                        "source_property_name": format!("(not ((#kzdlg_raw - '{}') = #kzdlg_raw))", tag),
                        "target_property_name": "#visible"
                    }
                ]
            }
        }));
    }
    for (ai, aid) in avatar_ids.iter().enumerate() {
        let atag = format!("|a{:02}|", ai);
        portrait_frame_controls.push(json!({
            format!("av_{}", aid): {
                "type": "image",
                "texture": format!("textures/kzdlg/avatars/{}", aid),
                "size": [26, 26],
                "anchor_from": "center",
                "anchor_to": "center",
                "layer": 6,
                "property_bag": { "#kzdlg_raw": "$actionbar_text" },
                "bindings": [
                    {
                        "binding_type": "view",
                        "binding_condition": "always",
                        "source_property_name": format!("(not ((#kzdlg_raw - '{}') = #kzdlg_raw))", atag),
                        "target_property_name": "#visible"
                    }
                ]
            }
        }));
    }

    // skin slots: every slot listed (real in the pack that owns it, a stub elsewhere)
    let mut slot_elems: Vec<(String, Value)> = Vec::new();
    for s in 0..SKIN_SLOTS {
        let own = skins.iter().find(|k| k.slot == s);
        let theme_tag = format!("kzdlg|{:02}", SKIN_INDEX_BASE + s);
        let av_tag = format!("|a{:02}|", SKIN_INDEX_BASE + s);
        let img = |part: &str, layer: i32, tag: &str, want: bool| -> Option<Value> {
            own.filter(|_| want).map(|k| json!({
                "type": "image",
                "texture": k.tex(part),
                "size": ["100%", "100%"],
                "layer": layer,
                "property_bag": { "#kzdlg_raw": "$actionbar_text" },
                "bindings": hud_tag_bindings(tag)
            }))
        };
        let has_theme = own.map(|k| k.theme).unwrap_or(false);
        let has_av = own.map(|k| k.avatar).unwrap_or(false);
        slot_elems.push((format!("kzdlg_hud_skin_bg_{}", s), skin_slot_panel(img("dialogue_bg", 2, &theme_tag, has_theme))));
        slot_elems.push((format!("kzdlg_hud_skin_pf_{}", s), skin_slot_panel(img("portrait_frame", 5, &theme_tag, has_theme))));
        slot_elems.push((format!("kzdlg_hud_skin_np_{}", s), skin_slot_panel(img("nameplate", 6, &theme_tag, has_theme))));
        let av_img = own.filter(|_| has_av).map(|k| json!({
            "type": "image",
            "texture": k.tex("avatar"),
            "size": [26, 26],
            "anchor_from": "center",
            "anchor_to": "center",
            "layer": 6,
            "property_bag": { "#kzdlg_raw": "$actionbar_text" },
            "bindings": hud_tag_bindings(&av_tag)
        }));
        slot_elems.push((format!("kzdlg_hud_skin_av_{}", s), skin_slot_panel(av_img)));
        bg_controls.push(json!({ format!("kzdlg_hud_skin_bg_{s}@hud.kzdlg_hud_skin_bg_{s}", s = s): {} }));
        portrait_frame_controls.push(json!({ format!("kzdlg_hud_skin_pf_{s}@hud.kzdlg_hud_skin_pf_{s}", s = s): {} }));
        portrait_frame_controls.push(json!({ format!("kzdlg_hud_skin_av_{s}@hud.kzdlg_hud_skin_av_{s}", s = s): {} }));
    }

    let mut nameplate_controls: Vec<Value> = Vec::new();
    for s in 0..SKIN_SLOTS {
        nameplate_controls.push(json!({ format!("kzdlg_hud_skin_np_{s}@hud.kzdlg_hud_skin_np_{s}", s = s): {} }));
    }
    for (ti, tid) in theme_ids.iter().enumerate() {
        let tag = format!("kzdlg|{:02}", ti);
        nameplate_controls.push(json!({
            format!("np_{}", tid): {
                "type": "image",
                "texture": format!("textures/kzdlg/{}/nameplate", tid),
                "size": ["100%", "100%"],
                "layer": 6,
                "property_bag": { "#kzdlg_raw": "$actionbar_text" },
                "bindings": [
                    {
                        "binding_type": "view",
                        "binding_condition": "always",
                        "source_property_name": format!("(not ((#kzdlg_raw - '{}') = #kzdlg_raw))", tag),
                        "target_property_name": "#visible"
                    }
                ]
            }
        }));
    }
    nameplate_controls.push(json!({
        "speaker_label": {
            "type": "label",
            "anchor_from": "left_middle",
            "anchor_to": "left_middle",
            "offset": [8, 0],
            "size": ["100% - 12px", 12],
            "text_alignment": "left",
            "color": [1.0, 0.92, 0.62],
            "font_size": "normal",
            "shadow": true,
            "localize": false,
            "layer": 10,
            "text": "#speaker",
            "property_bag": { "#kzdlg_raw": "$actionbar_text" },
            "bindings": [
                {
                    "binding_type": "view",
                    "binding_condition": "always",
                    "source_property_name": "(('%.38s' * #kzdlg_raw) - ('%.18s' * #kzdlg_raw))",
                    "target_property_name": "#speaker"
                }
            ]
        }
    }));

    let vanilla_actionbar = json!({
        "type": "image",
        "size": ["100%c + 12px", "100%c + 5px"],
        "anchor_from": "bottom_middle",
        "anchor_to": "bottom_middle",
        "offset": [0, -68],
        "texture": "textures/ui/hud_tip_text_background",
        "alpha": "@hud.anim_actionbar_text_background_alpha_out",
        "property_bag": { "#kzdlg_raw": "$actionbar_text" },
        "bindings": [
            {
                "binding_type": "view",
                "binding_condition": "always",
                "source_property_name": "((#kzdlg_raw - 'kzdlg|') = #kzdlg_raw)",
                "target_property_name": "#visible"
            }
        ],
        "controls": [
            {
                "actionbar_message": {
                    "type": "label",
                    "anchor_from": "center",
                    "anchor_to": "center",
                    "color": "$tool_tip_text",
                    "layer": 31,
                    "text": "$actionbar_text",
                    "localize": false,
                    "alpha": "@hud.anim_actionbar_text_alpha_out"
                }
            }
        ]
    });

    let box_root = json!({
        "type": "panel",
        "anchor_from": "bottom_middle",
        "anchor_to": "bottom_middle",
        "offset": [0, -34],
        "size": [236, 74],
        "layer": 2,
        "controls": [
            {
                "box_bg": {
                    "type": "panel",
                    "size": ["100%", "100%"],
                    "controls": bg_controls
                }
            },
            {
                "portrait_box": {
                    "type": "panel",
                    "anchor_from": "top_left",
                    "anchor_to": "top_left",
                    "offset": [-12, -10],
                    "size": [34, 34],
                    "layer": 5,
                    "property_bag": { "#kzdlg_raw": "$actionbar_text" },
                    "bindings": [
                        {
                            "binding_type": "view",
                            "binding_condition": "always",
                            "source_property_name": "((not ((#kzdlg_raw - 'f1') = #kzdlg_raw)) or (not ((#kzdlg_raw - 'f2') = #kzdlg_raw)))",
                            "target_property_name": "#visible"
                        }
                    ],
                    "controls": portrait_frame_controls
                }
            },
            {
                "nameplate_box": {
                    "type": "panel",
                    "anchor_from": "top_left",
                    "anchor_to": "top_left",
                    "offset": [26, -3],
                    "size": [96, 16],
                    "layer": 6,
                    "controls": nameplate_controls
                }
            },
            {
                "body_label": {
                    "type": "label",
                    "anchor_from": "top_left",
                    "anchor_to": "top_left",
                    "offset": [26, 18],
                    "size": [196, 48],
                    "font_size": "normal",
                    "shadow": true,
                    "localize": false,
                    "layer": 7,
                    "text": "#body",
                    "property_bag": { "#kzdlg_raw": "$actionbar_text" },
                    "bindings": [
                        {
                            "binding_type": "view",
                            "binding_condition": "always",
                            "source_property_name": "(#kzdlg_raw - ('%.39s' * #kzdlg_raw))",
                            "target_property_name": "#body"
                        }
                    ]
                }
            }
        ]
    });

    let kz_dialogue_hud = json!({
        "type": "panel",
        "size": ["100%", "100%"],
        "layer": 40,
        "property_bag": { "#kzdlg_raw": "$actionbar_text" },
        "bindings": [
            {
                "binding_type": "view",
                "binding_condition": "always",
                "source_property_name": "(not ((#kzdlg_raw - 'kzdlg|') = #kzdlg_raw))",
                "target_property_name": "#visible"
            }
        ],
        "controls": [
            {
                "fog_vignette": {
                    "type": "image",
                    "texture": "textures/kzdlg/fog",
                    "anchor_from": "bottom_middle",
                    "anchor_to": "bottom_middle",
                    "size": ["100%", "55%"],
                    "layer": 1,
                    "property_bag": { "#kzdlg_raw": "$actionbar_text" },
                    "bindings": [
                        {
                            "binding_type": "view",
                            "binding_condition": "always",
                            "source_property_name": "((not ((#kzdlg_raw - 'f1') = #kzdlg_raw)) or (not ((#kzdlg_raw - 'f3') = #kzdlg_raw)))",
                            "target_property_name": "#visible"
                        }
                    ]
                }
            },
            { "box_root": box_root }
        ]
    });

    let mut out = json!({
        "namespace": "hud",
        "hud_actionbar_text_area": {
            "size": ["100%", "100%"]
        },
        "hud_actionbar_text": {
            "type": "panel",
            "size": ["100%", "100%"],
            "offset": [0, 0],
            "anchor_from": "center",
            "anchor_to": "center",
            "alpha": 1.0,
            "controls": [
                { "vanilla_actionbar": vanilla_actionbar },
                { "kz_dialogue_hud@hud.kz_dialogue_hud": {} }
            ]
        },
        "kz_dialogue_hud": kz_dialogue_hud
    });
    if let Some(m) = out.as_object_mut() {
        for (k, v) in slot_elems {
            m.insert(k, v);
        }
    }
    out
}

fn build_bedrock_server_form_json(theme_ids: &[String], avatar_ids: &[String], skins: &[DlgSkin]) -> Value {
    // Hybrid Choice Screen (true full-screen transparent RPG bottom form, matching HUD box 1:1):
    // Triggered when SimpleForm title starts with "kzdlg|" (e.g., "kzdlg|00|a00|The King", 13-byte prefix).
    // Routed through the shared KaizerHUD form router (`kz_form_router.json`): `kz_dlg_forms` holds this
    // form; non-kzdlg forms go to the GUI branch or the game's own `@server_form.long_form`.
    let mut bg_controls: Vec<Value> = Vec::new();
    let mut pf_controls: Vec<Value> = Vec::new();
    let mut np_controls: Vec<Value> = Vec::new();
    let mut ans_box_bg: Vec<Value> = Vec::new();
    let mut hand_controls: Vec<Value> = Vec::new();

    for (ti, tid) in theme_ids.iter().enumerate() {
        let tag = format!("kzdlg|{:02}|", ti);
        let vis_expr = format!("(not ((#title_text - '{}') = #title_text))", tag);
        let vis_bind = json!([
            { "binding_name": "#title_text" },
            {
                "binding_type": "view",
                "source_property_name": vis_expr,
                "target_property_name": "#visible"
            }
        ]);
        bg_controls.push(json!({
            format!("sf_bg_{}", tid): {
                "type": "image",
                "texture": format!("textures/kzdlg/{}/dialogue_bg", tid),
                "size": ["100%", "100%"],
                "layer": 2,
                "bindings": vis_bind.clone()
            }
        }));
        pf_controls.push(json!({
            format!("sf_pf_{}", tid): {
                "type": "image",
                "texture": format!("textures/kzdlg/{}/portrait_frame", tid),
                "size": ["100%", "100%"],
                "layer": 5,
                "bindings": vis_bind.clone()
            }
        }));
        np_controls.push(json!({
            format!("sf_np_{}", tid): {
                "type": "image",
                "texture": format!("textures/kzdlg/{}/nameplate", tid),
                "size": ["100%", "100%"],
                "layer": 6,
                "bindings": vis_bind.clone()
            }
        }));
        ans_box_bg.push(json!({
            format!("sf_abox_{}", tid): {
                "type": "image",
                "texture": format!("textures/kzdlg/{}/answer_box", tid),
                "size": ["100%", "100%"],
                "layer": 1,
                "bindings": vis_bind.clone()
            }
        }));
        hand_controls.push(json!({
            format!("sf_hand_{}", tid): {
                "type": "image",
                "texture": format!("textures/kzdlg/{}/pointer_hand", tid),
                "size": [16, 12],
                "anchor_from": "left_middle",
                "anchor_to": "left_middle",
                "offset": [-19, 0],
                "layer": 14,
                "bindings": [
                    { "binding_name": "#title_text", "binding_type": "global" },
                    {
                        "binding_type": "view",
                        "source_property_name": format!("(not ((#title_text - '{}') = #title_text))", tag),
                        "target_property_name": "#visible"
                    }
                ]
            }
        }));
    }

    for (ai, aid) in avatar_ids.iter().enumerate() {
        let atag = format!("|a{:02}|", ai);
        pf_controls.push(json!({
            format!("sf_av_{}", aid): {
                "type": "image",
                "texture": format!("textures/kzdlg/avatars/{}", aid),
                "size": [26, 26],
                "anchor_from": "center",
                "anchor_to": "center",
                "layer": 6,
                "bindings": [
                    { "binding_name": "#title_text" },
                    {
                        "binding_type": "view",
                        "source_property_name": format!("(not ((#title_text - '{}') = #title_text))", atag),
                        "target_property_name": "#visible"
                    }
                ]
            }
        }));
    }

    // skin slots (same scheme as the HUD box): every slot listed, real only for this pack's skins
    let mut slot_elems: Vec<(String, Value)> = Vec::new();
    for s in 0..SKIN_SLOTS {
        let own = skins.iter().find(|k| k.slot == s);
        let has_theme = own.map(|k| k.theme).unwrap_or(false);
        let has_av = own.map(|k| k.avatar).unwrap_or(false);
        let tag = format!("kzdlg|{:02}|", SKIN_INDEX_BASE + s);
        let atag = format!("|a{:02}|", SKIN_INDEX_BASE + s);
        let vis = |t: &str| json!([
            { "binding_name": "#title_text" },
            {
                "binding_type": "view",
                "source_property_name": format!("(not ((#title_text - '{}') = #title_text))", t),
                "target_property_name": "#visible"
            }
        ]);
        let full = |part: &str, layer: i32| -> Option<Value> {
            own.filter(|_| has_theme).map(|k| json!({
                "type": "image", "texture": k.tex(part), "size": ["100%", "100%"], "layer": layer, "bindings": vis(&tag)
            }))
        };
        slot_elems.push((format!("kzdlg_sf_skin_bg_{}", s), skin_slot_panel(full("dialogue_bg", 2))));
        slot_elems.push((format!("kzdlg_sf_skin_pf_{}", s), skin_slot_panel(full("portrait_frame", 5))));
        slot_elems.push((format!("kzdlg_sf_skin_np_{}", s), skin_slot_panel(full("nameplate", 6))));
        slot_elems.push((format!("kzdlg_sf_skin_abox_{}", s), skin_slot_panel(full("answer_box", 1))));
        slot_elems.push((format!("kzdlg_sf_skin_av_{}", s), skin_slot_panel(own.filter(|_| has_av).map(|k| json!({
            "type": "image", "texture": k.tex("avatar"), "size": [26, 26],
            "anchor_from": "center", "anchor_to": "center", "layer": 6, "bindings": vis(&atag)
        })))));
        slot_elems.push((format!("kzdlg_sf_skin_hand_{}", s), skin_slot_panel(own.filter(|_| has_theme).map(|k| json!({
            "type": "image", "texture": k.tex("pointer_hand"), "size": [16, 12],
            "anchor_from": "left_middle", "anchor_to": "left_middle", "offset": [-19, 0], "layer": 14,
            "bindings": [
                { "binding_name": "#title_text", "binding_type": "global" },
                {
                    "binding_type": "view",
                    "source_property_name": format!("(not ((#title_text - '{}') = #title_text))", tag),
                    "target_property_name": "#visible"
                }
            ]
        })))));
        let r = |n: &str| json!({ format!("{n}_{s}@server_form.{n}_{s}", n = n, s = s): {} });
        bg_controls.push(r("kzdlg_sf_skin_bg"));
        pf_controls.push(r("kzdlg_sf_skin_pf"));
        pf_controls.push(r("kzdlg_sf_skin_av"));
        np_controls.push(r("kzdlg_sf_skin_np"));
        ans_box_bg.push(r("kzdlg_sf_skin_abox"));
        hand_controls.push(r("kzdlg_sf_skin_hand"));
    }

    np_controls.push(json!({
        "sf_speaker_label": {
            "type": "label",
            "anchor_from": "center",
            "anchor_to": "center",
            "color": [1.0, 0.92, 0.62],
            "font_size": "normal",
            "shadow": true,
            "localize": false,
            "layer": 10,
            "text": "#speaker",
            "bindings": [
                { "binding_name": "#title_text" },
                {
                    "binding_type": "view",
                    "source_property_name": "(#title_text - ('%.13s' * #title_text))",
                    "target_property_name": "#speaker"
                }
            ]
        }
    }));

    let dialogue_box = json!({
        "type": "panel",
        "anchor_from": "bottom_left",
        "anchor_to": "bottom_left",
        "size": [224, 68],
        "controls": [
            { "bg_layer": { "type": "panel", "size": ["100%", "100%"], "controls": bg_controls } },
            {
                "portrait_box": {
                    "type": "panel",
                    "anchor_from": "top_left",
                    "anchor_to": "top_left",
                    "offset": [-12, -10],
                    "size": [34, 34],
                    "layer": 5,
                    "controls": pf_controls
                }
            },
            {
                "nameplate_box": {
                    "type": "panel",
                    "anchor_from": "top_left",
                    "anchor_to": "top_left",
                    "offset": [26, -4],
                    "size": [96, 16],
                    "layer": 6,
                    "controls": np_controls
                }
            },
            {
                "dialogue_text": {
                    "type": "label",
                    "anchor_from": "top_left",
                    "anchor_to": "top_left",
                    "offset": [26, 16],
                    "size": [188, 46],
                    "font_size": "normal",
                    "shadow": true,
                    "localize": false,
                    "layer": 7,
                    "text": "#form_text",
                    "bindings": [{ "binding_name": "#form_text" }]
                }
            }
        ]
    });

    // Single floating ornate RPG Answer Box sitting directly above-right of the Dialogue Box
    let answers_panel = json!({
        "type": "panel",
        "anchor_from": "bottom_right",
        "anchor_to": "bottom_right",
        "offset": [0, -64],
        "size": [172, 62],
        "layer": 10,
        "controls": [
            { "ans_box_bg": { "type": "panel", "size": ["100%", "100%"], "controls": ans_box_bg } },
            {
                "ans_stack": {
                    "type": "stack_panel",
                    "orientation": "vertical",
                    "anchor_from": "top_left",
                    "anchor_to": "top_left",
                    "offset": [10, 6],
                    "size": ["100% - 16px", 50],
                    "layer": 4,
                    "factory": {
                        "name": "buttons",
                        "control_name": "server_form.kz_dlg_answer_button"
                    },
                    "collection_name": "form_buttons",
                    "bindings": [{
                        "binding_name": "#form_button_length",
                        "binding_name_override": "#collection_length"
                    }]
                }
            }
        ]
    });

    let kz_dialogue_form = json!({
        "type": "panel",
        "size": ["100%", "100%"],
        "layer": 30,
        "visible": false,
        "bindings": [
            { "binding_name": "#title_text", "binding_condition": "once" },
            {
                "binding_type": "view",
                "source_property_name": "(not ((#title_text - 'kzdlg|') = #title_text))",
                "target_property_name": "#visible",
                "binding_condition": "once"
            }
        ],
        "controls": [
            {
                "fog_vignette": {
                    "type": "image",
                    "texture": "textures/kzdlg/fog",
                    "anchor_from": "bottom_middle",
                    "anchor_to": "bottom_middle",
                    "size": ["100%", "55%"],
                    "layer": 1
                }
            },
            {
                "dlg_container": {
                    "type": "panel",
                    "anchor_from": "bottom_middle",
                    "anchor_to": "bottom_middle",
                    "offset": [0, -26],
                    "size": [292, 134],
                    "layer": 2,
                    "controls": [
                        { "dialogue_box": dialogue_box },
                        { "answers_panel": answers_panel }
                    ]
                }
            }
        ]
    });

    let btn_label_default = json!({
        "type": "label",
        "anchor_from": "left_middle",
        "anchor_to": "left_middle",
        "offset": [2, 0],
        "size": ["100% - 4px", 12],
        "font_size": "normal",
        "font_scale_factor": 0.9,
        "color": [1.0, 0.95, 0.82],
        "shadow": true,
        "localize": false,
        "layer": 5,
        "text": "#form_button_text",
        "bindings": [{
            "binding_type": "collection",
            "binding_name": "#form_button_text",
            "binding_collection_name": "form_buttons"
        }]
    });

    let btn_label_hover = json!({
        "type": "label",
        "anchor_from": "left_middle",
        "anchor_to": "left_middle",
        "offset": [4, 0],
        "size": ["100% - 4px", 12],
        "font_size": "normal",
        "font_scale_factor": 0.9,
        "color": [1.0, 0.88, 0.32],
        "shadow": true,
        "localize": false,
        "layer": 5,
        "text": "#form_button_text",
        "bindings": [{
            "binding_type": "collection",
            "binding_name": "#form_button_text",
            "binding_collection_name": "form_buttons"
        }]
    });

    let mut hover_face_ctrls = hand_controls;
    hover_face_ctrls.push(json!({ "lbl": btn_label_hover }));

    let answer_btn = json!({
        "type": "panel",
        "size": ["100%", 14],
        "controls": [{
            "btn@common.button": {
                "size": ["100%", 14],
                "$pressed_button_name": "button.form_button_click",
                "default_control": "def_face",
                "hover_control": "hov_face",
                "pressed_control": "prs_face",
                "bindings": [{
                    "binding_type": "collection_details",
                    "binding_collection_name": "form_buttons"
                }],
                "controls": [
                    { "def_face": { "type": "panel", "size": ["100%", "100%"], "controls": [{ "lbl": btn_label_default }] } },
                    { "hov_face": { "type": "panel", "size": ["100%", "100%"], "controls": hover_face_ctrls.clone() } },
                    { "prs_face": { "type": "panel", "size": ["100%", "100%"], "controls": hover_face_ctrls } }
                ]
            }
        }]
    });

    // Shared router (identical in the GUI Studio pack) + our real branch + a stub for the GUI branch,
    // so GUI menus and dialogue choice forms both work whichever pack Geyser puts on top.
    let mut sf = shared_form_router();
    sf.insert("namespace".into(), json!("server_form"));
    sf.insert(
        "kz_dlg_forms".into(),
        json!({
            "type": "panel",
            "size": ["100%", "100%"],
            "controls": [{ "kz_dialogue_form@server_form.kz_dialogue_form": {} }]
        }),
    );
    for b in gui_form_branches() {
        sf.insert(b, form_branch_stub());
    }
    sf.insert("kz_dialogue_form".into(), kz_dialogue_form);
    sf.insert("kz_dlg_answer_button".into(), answer_btn);
    for (k, v) in slot_elems {
        sf.insert(k, v);
    }
    Value::Object(sf)
}

/// The Bedrock form router every KaizerHUD Studio pack that edits `ui/server_form.json` writes,
/// value for value (GUI Studio: `sharedFormRouter()` in `ui/js/guistudio/gs_export.js`, checked by
/// `tests/studio_export.test.mjs`). Bedrock layers packs element by element, so whichever pack is on top
/// `main_screen_content` → `kz_form_router` is the same and sends each form to its branch:
/// `kz_gui_forms` (titles `kz:<ns>:<menu>|`) or `kz_dlg_forms` (titles `kzdlg|`); other forms keep the
/// game's own `long_form`. Before this, GUI and DLG each replaced `main_screen_content` and only the
/// top pack's forms were drawn.
fn shared_form_router() -> serde_json::Map<String, Value> {
    match serde_json::from_str::<Value>(include_str!("kz_form_router.json")) {
        Ok(Value::Object(m)) => m,
        _ => serde_json::Map::new(),
    }
}

/// The router's 16 GUI slots (`kz_gui_forms`, `kz_gui_forms_1` … `kz_gui_forms_15`): every GUI set uses
/// one, so a dialogue pack stubs them all.
fn gui_form_branches() -> Vec<String> {
    (0..16)
        .map(|i| if i == 0 { "kz_gui_forms".to_string() } else { format!("kz_gui_forms_{}", i) })
        .collect()
}

/// A branch of the shared router the pack does not provide: only type + size (the same values as the
/// real branch), so if this stub is layered on top it never hides the real branch's controls.
fn form_branch_stub() -> Value {
    json!({ "type": "panel", "size": ["100%", "100%"] })
}

fn yaml_quote(s: &str) -> String {
    let escaped = s.replace('\\', "\\\\").replace('"', "\\\"");
    format!("\"{}\"", escaped)
}

fn dialogue_project_to_yml(project: &Value, ns: &str, skin: Option<&DlgSkin>) -> String {
    let id = safe_id(
        project.get("id").and_then(|v| v.as_str()).unwrap_or("dialogue_1"),
        "dialogue_1",
    );
    let theme = safe_id(
        project.get("theme").and_then(|v| v.as_str()).unwrap_or("royal_kingdom"),
        "royal_kingdom",
    );
    let theme_index = BUILTIN_THEMES.iter().position(|&t| t == theme).unwrap_or(0);
    let speaker = project.get("speaker").and_then(|v| v.as_str()).unwrap_or("NPC");
    let avatar_id = safe_id(
        project.get("avatarId").and_then(|v| v.as_str()).unwrap_or(&theme),
        &theme,
    );

    let settings = project.get("settings");
    let typing_speed = settings
        .and_then(|s| s.get("typingSpeed"))
        .and_then(|v| v.as_u64())
        .unwrap_or(1)
        .max(1);
    let range = settings
        .and_then(|s| s.get("range"))
        .and_then(|v| v.as_f64())
        .unwrap_or(4.0);
    let effect = settings
        .and_then(|s| s.get("effect"))
        .and_then(|v| v.as_str())
        .unwrap_or("freeze");
    let answer_numbers = settings
        .and_then(|s| s.get("answerNumbers"))
        .and_then(|v| v.as_bool())
        .unwrap_or(true);
    let prevent_exit = settings
        .and_then(|s| s.get("preventExit"))
        .and_then(|v| v.as_bool())
        .unwrap_or(false);
    let prevent_skip = settings
        .and_then(|s| s.get("preventSkip"))
        .and_then(|v| v.as_bool())
        .unwrap_or(false);
    let show_name = settings
        .and_then(|s| s.get("showName"))
        .and_then(|v| v.as_bool())
        .unwrap_or(true);
    let show_portrait = settings
        .and_then(|s| s.get("showPortrait"))
        .and_then(|v| v.as_bool())
        .unwrap_or(true);
    let background_fog = settings
        .and_then(|s| s.get("backgroundFog"))
        .and_then(|v| v.as_bool())
        .unwrap_or(true);
    let bedrock_mode = settings
        .and_then(|s| s.get("bedrockMode"))
        .and_then(|v| v.as_str())
        .unwrap_or("hybrid");

    let sounds = project.get("sounds");
    let sound_typing = sounds
        .and_then(|s| s.get("typing"))
        .and_then(|v| v.as_str())
        .unwrap_or("block.note_block.hat;0.45;1.5");
    let sound_select = sounds
        .and_then(|s| s.get("selection"))
        .and_then(|v| v.as_str())
        .unwrap_or("ui.button.click;0.6;1.3");
    let sound_confirm = sounds
        .and_then(|s| s.get("confirm"))
        .and_then(|v| v.as_str())
        .unwrap_or("entity.experience_orb.pickup;0.7;1.2");

    let colors = project.get("colors");
    let pal = palette_for(&theme);
    let col_name = colors
        .and_then(|c| c.get("name"))
        .and_then(|v| v.as_str())
        .unwrap_or(pal.name_color);
    let col_dialogue = colors
        .and_then(|c| c.get("dialogue"))
        .and_then(|v| v.as_str())
        .unwrap_or(pal.text_color);
    let col_answer = colors
        .and_then(|c| c.get("answer"))
        .and_then(|v| v.as_str())
        .unwrap_or(pal.text_color);
    let col_selected = colors
        .and_then(|c| c.get("selected"))
        .and_then(|v| v.as_str())
        .unwrap_or(pal.accent);

    let mut y = String::new();
    y.push_str(&format!("# KaizerCore Dialogue — generated by KaizerHUD Studio\n"));
    y.push_str(&format!("id: {}\n", yaml_quote(&id)));
    y.push_str(&format!("namespace: {}\n", yaml_quote(ns)));
    y.push_str(&format!("theme: {}\n", yaml_quote(&theme)));
    y.push_str(&format!("theme-index: {}\n", theme_index));
    y.push_str(&format!("speaker: {}\n", yaml_quote(speaker)));
    y.push_str(&format!("avatar: {}\n", yaml_quote(&avatar_id)));
    // Bedrock box / avatar picked by index (built-in theme, or 60 + skin slot for the dialogue's own pictures);
    // Java: the dialogue's own pictures are a font of their own, so dialogues never overwrite each other
    let avatar_builtin = BUILTIN_THEMES.iter().position(|&t| t == avatar_id).unwrap_or(theme_index);
    let bedrock_theme = skin.filter(|k| k.theme).map(|k| k.index()).unwrap_or(theme_index);
    let bedrock_avatar = skin.filter(|k| k.avatar).map(|k| k.index()).unwrap_or(avatar_builtin);
    y.push_str(&format!("bedrock-theme-index: {}\n", bedrock_theme));
    y.push_str(&format!("bedrock-avatar-index: {}\n", bedrock_avatar));
    if let Some(k) = skin {
        y.push_str(&format!("java-skin-font: {}\n", yaml_quote(&format!("{}:skin_{}", ns, k.dlg_id))));
    }
    y.push_str("settings:\n");
    y.push_str(&format!("  typing-speed: {}\n", typing_speed));
    y.push_str(&format!("  range: {}\n", range));
    y.push_str(&format!("  effect: {}\n", yaml_quote(effect)));
    y.push_str(&format!("  answer-numbers: {}\n", answer_numbers));
    y.push_str(&format!("  prevent-exit: {}\n", prevent_exit));
    y.push_str(&format!("  prevent-skip: {}\n", prevent_skip));
    y.push_str(&format!("  character-name: {}\n", show_name));
    y.push_str(&format!("  character-image: {}\n", show_portrait));
    y.push_str(&format!("  background-fog: {}\n", background_fog));
    y.push_str(&format!("  bedrock-mode: {}\n", yaml_quote(bedrock_mode)));
    y.push_str("sounds:\n");
    y.push_str(&format!("  typing: {}\n", yaml_quote(sound_typing)));
    y.push_str(&format!("  selection: {}\n", yaml_quote(sound_select)));
    y.push_str(&format!("  confirm: {}\n", yaml_quote(sound_confirm)));
    y.push_str("colors:\n");
    y.push_str(&format!("  name: {}\n", yaml_quote(col_name)));
    y.push_str(&format!("  dialogue: {}\n", yaml_quote(col_dialogue)));
    y.push_str(&format!("  answer: {}\n", yaml_quote(col_answer)));
    y.push_str(&format!("  selected: {}\n", yaml_quote(col_selected)));
    y.push_str("pages:\n");

    if let Some(pages) = project.get("pages").and_then(|v| v.as_array()) {
        for (pi, page) in pages.iter().enumerate() {
            let pid = page
                .get("id")
                .and_then(|v| v.as_str())
                .filter(|s| !s.trim().is_empty())
                .map(|s| s.trim().to_string())
                .unwrap_or_else(|| format!("page_{}", pi + 1));
            y.push_str(&format!("  {}:\n", yaml_quote(&pid)));
            if let Some(sp) = page.get("speaker").and_then(|v| v.as_str()) {
                if !sp.trim().is_empty() {
                    y.push_str(&format!("    speaker: {}\n", yaml_quote(sp)));
                }
            }
            y.push_str("    lines:\n");
            if let Some(lines) = page.get("lines").and_then(|v| v.as_array()) {
                for l in lines {
                    if let Some(ls) = l.as_str() {
                        y.push_str(&format!("      - {}\n", yaml_quote(ls)));
                    }
                }
            }
            let goto = page.get("goto").and_then(|v| v.as_str()).unwrap_or("");
            if !goto.is_empty() {
                y.push_str(&format!("    goto: {}\n", yaml_quote(goto)));
            }
            for (json_key, yml_key) in [
                ("preActions", "pre-actions"),
                ("postActions", "post-actions"),
                ("exitActions", "exit-actions"),
            ] {
                if let Some(arr) = page.get(json_key).and_then(|v| v.as_array()) {
                    let clean: Vec<&str> = arr
                        .iter()
                        .filter_map(|v| v.as_str())
                        .filter(|s| !s.trim().is_empty())
                        .collect();
                    if !clean.is_empty() {
                        y.push_str(&format!("    {}:\n", yml_key));
                        for act in clean {
                            y.push_str(&format!("      - {}\n", yaml_quote(act)));
                        }
                    }
                }
            }
            if let Some(answers) = page.get("answers").and_then(|v| v.as_array()) {
                if !answers.is_empty() {
                    y.push_str("    answers:\n");
                    for (ai, ans) in answers.iter().enumerate() {
                        let aid = ans
                            .get("id")
                            .and_then(|v| v.as_str())
                            .filter(|s| !s.trim().is_empty())
                            .map(|s| s.trim().to_string())
                            .unwrap_or_else(|| format!("{}", ai + 1));
                        let text = ans.get("text").and_then(|v| v.as_str()).unwrap_or("Continue");
                        y.push_str(&format!("      {}:\n", yaml_quote(&aid)));
                        y.push_str(&format!("        text: {}\n", yaml_quote(text)));
                        let agoto = ans.get("goto").and_then(|v| v.as_str()).unwrap_or("");
                        if !agoto.is_empty() {
                            y.push_str(&format!("        goto: {}\n", yaml_quote(agoto)));
                        }
                        let cond = ans.get("condition").and_then(|v| v.as_str()).unwrap_or("");
                        if !cond.is_empty() {
                            y.push_str(&format!("        condition: {}\n", yaml_quote(cond)));
                        }
                        let asound = ans.get("sound").and_then(|v| v.as_str()).unwrap_or("");
                        if !asound.is_empty() {
                            y.push_str(&format!("        sound: {}\n", yaml_quote(asound)));
                        }
                        if let Some(reply) = ans.get("reply").and_then(|v| v.as_array()) {
                            let clean: Vec<&str> = reply
                                .iter()
                                .filter_map(|v| v.as_str())
                                .filter(|s| !s.trim().is_empty())
                                .collect();
                            if !clean.is_empty() {
                                y.push_str("        reply:\n");
                                for r in clean {
                                    y.push_str(&format!("          - {}\n", yaml_quote(r)));
                                }
                            }
                        }
                        if let Some(acts) = ans.get("actions").and_then(|v| v.as_array()) {
                            let clean: Vec<&str> = acts
                                .iter()
                                .filter_map(|v| v.as_str())
                                .filter(|s| !s.trim().is_empty())
                                .collect();
                            if !clean.is_empty() {
                                y.push_str("        actions:\n");
                                for a in clean {
                                    y.push_str(&format!("          - {}\n", yaml_quote(a)));
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    y
}

fn zip_map(entries: &IndexMap<String, Vec<u8>>) -> Result<Vec<u8>, String> {
    let mut buf = Vec::new();
    {
        let mut zw = zip::ZipWriter::new(std::io::Cursor::new(&mut buf));
        let opts = zip::write::SimpleFileOptions::default()
            .compression_method(zip::CompressionMethod::Deflated);
        for (name, data) in entries {
            zw.start_file(name, opts)
                .map_err(|e| format!("zip start {}: {}", name, e))?;
            zw.write_all(data)
                .map_err(|e| format!("zip write {}: {}", name, e))?;
        }
        zw.finish().map_err(|e| format!("zip finish: {}", e))?;
    }
    Ok(buf)
}

/// One dialogue's custom pictures (data-URL PNGs from Dialogue Studio)
struct CustomPics {
    dialogue_bg: Option<Vec<u8>>,
    portrait_frame: Option<Vec<u8>>,
    avatar: Option<Vec<u8>>,
    nameplate: Option<Vec<u8>>,
    answer_bg: Option<Vec<u8>>,
}

impl CustomPics {
    fn of(project: &Value) -> Self {
        let c = project.get("customTextures");
        let get = |k: &str| c.and_then(|c| c.get(k)).and_then(|v| v.as_str()).and_then(decode_data_url_png);
        CustomPics {
            dialogue_bg: get("dialogueBg"),
            portrait_frame: get("portraitFrame"),
            avatar: get("avatar"),
            nameplate: get("nameplate"),
            answer_bg: get("answerBg"),
        }
    }
    fn theme(&self) -> bool {
        self.dialogue_bg.is_some() || self.portrait_frame.is_some() || self.nameplate.is_some() || self.answer_bg.is_some()
    }
}

/// The dialogues of an export payload: `projects` (several open tabs) or the single `project`
fn payload_projects(payload: &DialogueExportPayload) -> Vec<&Value> {
    if !payload.projects.is_empty() {
        payload.projects.iter().collect()
    } else {
        vec![&payload.project]
    }
}

fn dialogue_id_of(project: &Value) -> String {
    safe_id(project.get("id").and_then(|v| v.as_str()).unwrap_or("dialogue_1"), "dialogue_1")
}

/// Problems that stop dialogues from being exported / installed together: the same dialogue id twice,
/// or two dialogues with their own pictures in the same skin slot.
pub fn dialogue_bundle_problems(projects: &[&Value]) -> Vec<String> {
    let mut out = Vec::new();
    let mut ids: Vec<String> = Vec::new();
    let mut slots: Vec<(usize, String)> = Vec::new();
    for p in projects {
        let id = dialogue_id_of(p);
        if ids.contains(&id) {
            out.push(format!("Two dialogues use the id \"{}\": give every dialogue its own id.", id));
        }
        ids.push(id.clone());
        let pics = CustomPics::of(p);
        if pics.theme() || pics.avatar.is_some() {
            let s = skin_slot_of(p, &id);
            if let Some((_, other)) = slots.iter().find(|(x, _)| *x == s) {
                out.push(format!(
                    "\"{}\" and \"{}\" both use Bedrock picture slot {}: pick another slot for one of them.",
                    other, id, s
                ));
            }
            slots.push((s, id));
        }
    }
    out
}

/// Build the complete Dual Java + Bedrock Dialogue bundle bytes in memory (used by Tauri export + unit tests).
/// One dialogue (`project`) or several (`projects`, the open tabs): every dialogue gets its yml; the Bedrock
/// .mcpack and the Java pack hold the built-in themes once plus each dialogue's own pictures in paths of its
/// own (Bedrock skin slot, Java font `<ns>:skin_<id>`), so separate exports never overwrite each other.
pub fn build_dialogue_bundle_zip(payload: &DialogueExportPayload) -> Result<Vec<u8>, String> {
    let ns = safe_id(payload.namespace.as_deref().unwrap_or("kzdlg"), "kzdlg");
    let platform = payload.geyser_platform.as_deref().unwrap_or("spigot");
    let projects = payload_projects(payload);
    let problems = dialogue_bundle_problems(&projects);
    if !problems.is_empty() {
        return Err(problems.join("\n"));
    }

    // every dialogue: id, base theme, own pictures, skin slot
    struct Item<'a> {
        project: &'a Value,
        id: String,
        theme: String,
        pics: CustomPics,
        skin: Option<DlgSkin>,
    }
    let mut items: Vec<Item> = Vec::new();
    for p in &projects {
        let id = dialogue_id_of(p);
        let theme = safe_id(p.get("theme").and_then(|v| v.as_str()).unwrap_or("royal_kingdom"), "royal_kingdom");
        let pics = CustomPics::of(p);
        let skin = if pics.theme() || pics.avatar.is_some() {
            Some(DlgSkin { slot: skin_slot_of(p, &id), dlg_id: id.clone(), theme: pics.theme(), avatar: pics.avatar.is_some() })
        } else {
            None
        };
        items.push(Item { project: p, id, theme, pics, skin });
    }
    let skins: Vec<DlgSkin> = items.iter().filter_map(|i| i.skin.clone()).collect();

    let theme_ids: Vec<String> = BUILTIN_THEMES.iter().map(|s| s.to_string()).collect();
    let avatar_ids: Vec<String> = theme_ids.clone();

    // 1. Build Bedrock `.mcpack`
    let mut bed: IndexMap<String, Vec<u8>> = IndexMap::new();
    let hdr_uuid = uuid::Uuid::new_v4();
    let mod_uuid = uuid::Uuid::new_v4();
    let names: Vec<&str> = items.iter().map(|i| i.id.as_str()).collect();
    let manifest = json!({
        "format_version": 2,
        "header": {
            "name": format!("KaizerDialogue ({})", ns),
            "description": format!("RPG Dialogue UI for KaizerCore: {}", names.join(", ")),
            "uuid": hdr_uuid.to_string(),
            "version": [1, 0, 0],
            "min_engine_version": [1, 20, 0]
        },
        "modules": [{
            "type": "resources",
            "uuid": mod_uuid.to_string(),
            "version": [1, 0, 0]
        }]
    });
    bed.insert(
        "manifest.json".into(),
        serde_json::to_vec_pretty(&manifest).map_err(|e| e.to_string())?,
    );

    let mut shared_fog: Option<Vec<u8>> = None;
    // Also build Java pack entries at the same time
    let mut java_pack: IndexMap<String, Vec<u8>> = IndexMap::new();
    java_pack.insert(
        "pack.mcmeta".into(),
        serde_json::to_vec_pretty(&json!({
            "pack": {
                "pack_format": 46,
                "supported_formats": [34, 99],
                "description": format!("KaizerDialogue ({}) — KaizerHUD Studio", ns)
            }
        }))
        .map_err(|e| e.to_string())?,
    );

    let mut java_overlay_providers: Vec<Value> = vec![build_java_space_provider()];
    // Every bitmap provider strictly keeps ascent <= height (Minecraft 1.21+ / 26.2 + CraftEngine requirement)
    let glyphs: &[(u32, &str, i32, i32)] = &[
        (0, "dialogue_bg", 6, 68),
        (1, "portrait_frame", 22, 36),
        (2, "avatar", 17, 26),
        (3, "nameplate", 13, 16),
        (4, "answer_box", 54, 54),
        (5, "pointer_hand_tall", 49, 64),
        (6, "pointer_hand_tall", 38, 64),
        (7, "pointer_hand_tall", 27, 64),
        (8, "pointer_hand_tall", 16, 64),
        (9, "arrow", -48, 10),
    ];

    // built-in themes: the same files in every dialogue pack (identical bytes, so packs may overlap)
    for (ti, tid) in theme_ids.iter().enumerate() {
        let assets = generate_theme_assets(tid)?;
        if shared_fog.is_none() {
            shared_fog = Some(assets.fog.clone());
        }
        bed.insert(format!("textures/kzdlg/{}/dialogue_bg.png", tid), assets.dialogue_bg.clone());
        bed.insert(format!("textures/kzdlg/{}/portrait_frame.png", tid), assets.portrait_frame.clone());
        bed.insert(format!("textures/kzdlg/{}/nameplate.png", tid), assets.nameplate.clone());
        bed.insert(format!("textures/kzdlg/{}/answer_box.png", tid), assets.answer_box.clone());
        bed.insert(format!("textures/kzdlg/{}/answer_bg.png", tid), assets.answer_bg.clone());
        bed.insert(format!("textures/kzdlg/{}/answer_hover.png", tid), assets.answer_hover.clone());
        bed.insert(format!("textures/kzdlg/{}/pointer_hand.png", tid), assets.pointer_hand.clone());
        bed.insert(format!("textures/kzdlg/{}/arrow.png", tid), assets.arrow.clone());
        bed.insert(format!("textures/kzdlg/avatars/{}.png", tid), assets.default_avatar.clone());

        // Java textures + bitmap glyphs in PUA block U+E200 + ti * 16
        let jt = |part: &str| format!("assets/{}/textures/dialogue/{}/{}.png", ns, tid, part);
        java_pack.insert(jt("dialogue_bg"), assets.dialogue_bg);
        java_pack.insert(jt("portrait_frame"), assets.portrait_frame);
        java_pack.insert(jt("avatar"), assets.default_avatar);
        java_pack.insert(jt("nameplate"), assets.nameplate);
        java_pack.insert(jt("answer_box"), assets.answer_box);
        java_pack.insert(jt("pointer_hand_tall"), assets.pointer_hand_tall);
        java_pack.insert(jt("arrow"), assets.arrow);

        let base_cp = 0xE200u32 + (ti as u32) * 16;
        for &(off, gname, ascent, height) in glyphs {
            if let Some(ch) = char::from_u32(base_cp + off) {
                java_overlay_providers.push(json!({
                    "type": "bitmap",
                    "file": format!("{}:dialogue/{}/{}.png", ns, tid, gname),
                    "ascent": ascent,
                    "height": height,
                    "chars": [ch.to_string()]
                }));
            }
        }
    }

    // each dialogue's own pictures: the base theme with the custom parts swapped in, in paths of its own
    for it in &items {
        let Some(skin) = &it.skin else { continue };
        let mut a = generate_theme_assets(&it.theme)?;
        if let Some(ref b) = it.pics.dialogue_bg { a.dialogue_bg = b.clone(); }
        if let Some(ref b) = it.pics.portrait_frame { a.portrait_frame = b.clone(); }
        if let Some(ref b) = it.pics.nameplate { a.nameplate = b.clone(); }
        if let Some(ref b) = it.pics.answer_bg { a.answer_box = b.clone(); }
        if let Some(ref b) = it.pics.avatar { a.default_avatar = b.clone(); }
        for (part, data) in [
            ("dialogue_bg", &a.dialogue_bg),
            ("portrait_frame", &a.portrait_frame),
            ("nameplate", &a.nameplate),
            ("answer_box", &a.answer_box),
            ("pointer_hand", &a.pointer_hand),
            ("avatar", &a.default_avatar),
        ] {
            bed.insert(format!("{}.png", skin.tex(part)), data.clone());
        }
        let dir = format!("skin_{}", skin.dlg_id);
        let jt = |part: &str| format!("assets/{}/textures/dialogue/{}/{}.png", ns, dir, part);
        java_pack.insert(jt("dialogue_bg"), a.dialogue_bg);
        java_pack.insert(jt("portrait_frame"), a.portrait_frame);
        java_pack.insert(jt("avatar"), a.default_avatar);
        java_pack.insert(jt("nameplate"), a.nameplate);
        java_pack.insert(jt("answer_box"), a.answer_box);
        java_pack.insert(jt("pointer_hand_tall"), a.pointer_hand_tall);
        java_pack.insert(jt("arrow"), a.arrow);
        // font <ns>:skin_<id>: the same 10 glyphs as a theme block, from U+E200 (KaizerCore java-skin-font)
        let mut prov: Vec<Value> = Vec::new();
        for &(off, gname, ascent, height) in glyphs {
            if let Some(ch) = char::from_u32(0xE200 + off) {
                prov.push(json!({
                    "type": "bitmap",
                    "file": format!("{}:dialogue/{}/{}.png", ns, dir, gname),
                    "ascent": ascent,
                    "height": height,
                    "chars": [ch.to_string()]
                }));
            }
        }
        java_pack.insert(
            format!("assets/{}/font/skin_{}.json", ns, skin.dlg_id),
            serde_json::to_vec_pretty(&json!({ "providers": prov })).map_err(|e| e.to_string())?,
        );
    }

    if let Some(ref fog_png) = shared_fog {
        bed.insert("textures/kzdlg/fog.png".into(), fog_png.clone());
        java_pack.insert(format!("assets/{}/textures/dialogue/fog.png", ns), fog_png.clone());
        java_overlay_providers.push(json!({
            "type": "bitmap",
            "file": format!("{}:dialogue/fog.png", ns),
            "ascent": 160,
            "height": 256,
            "chars": ["\u{E1F0}"]
        }));
    }

    bed.insert(
        "ui/hud_screen.json".into(),
        serde_json::to_vec_pretty(&build_bedrock_hud_screen_json(&theme_ids, &avatar_ids, &skins))
            .map_err(|e| e.to_string())?,
    );
    bed.insert(
        "ui/server_form.json".into(),
        serde_json::to_vec_pretty(&build_bedrock_server_form_json(&theme_ids, &avatar_ids, &skins))
            .map_err(|e| e.to_string())?,
    );

    // Java font sheets (overlay + shifted line_0..3 + name + tall answer_0..3)
    java_pack.insert(
        format!("assets/{}/textures/dialogue/ascii.png", ns),
        build_java_ascii_sheet()?,
    );
    java_pack.insert(
        format!("assets/{}/textures/dialogue/ascii_tall.png", ns),
        build_java_ascii_tall_sheet()?,
    );
    java_pack.insert(
        format!("assets/{}/font/overlay.json", ns),
        serde_json::to_vec_pretty(&json!({ "providers": java_overlay_providers }))
            .map_err(|e| e.to_string())?,
    );
    java_pack.insert(
        format!("assets/{}/font/name.json", ns),
        serde_json::to_vec_pretty(&build_java_line_font_json(&ns, 8)).map_err(|e| e.to_string())?,
    );
    for (li, ascent) in [(0, -10), (1, -21), (2, -32), (3, -43)] {
        java_pack.insert(
            format!("assets/{}/font/line_{}.json", ns, li),
            serde_json::to_vec_pretty(&build_java_line_font_json(&ns, ascent))
                .map_err(|e| e.to_string())?,
        );
    }
    for (ai, ascent) in [(0, 47), (1, 36), (2, 25), (3, 14)] {
        java_pack.insert(
            format!("assets/{}/font/answer_{}.json", ns, ai),
            serde_json::to_vec_pretty(&build_java_tall_line_font_json(&ns, ascent))
                .map_err(|e| e.to_string())?,
        );
    }

    let bedrock_mcpack_bytes = zip_map(&bed)?;

    // file names: several dialogues or none with own pictures = the namespace's pack; one dialogue with
    // its own pictures = a pack of its own, so it can sit next to the others
    let pack_label = if items.len() == 1 && items[0].skin.is_some() {
        format!("{}_{}", ns, items[0].id)
    } else {
        ns.clone()
    };

    let mut bundle: IndexMap<String, Vec<u8>> = IndexMap::new();
    let mut yml_lines = String::new();
    let mut cmd_lines = String::new();
    for it in &items {
        bundle.insert(
            format!("plugins/KaizerCore/dialogues/{}.yml", it.id),
            dialogue_project_to_yml(it.project, &ns, it.skin.as_ref()).into_bytes(),
        );
        yml_lines.push_str(&format!("         plugins/KaizerCore/dialogues/{}.yml\r\n", it.id));
        cmd_lines.push_str(&format!("           /kcore dlg start {} [page] [player]\r\n", it.id));
    }
    let mcpack_path = format!("{}/KaizerDialogue_{}.mcpack", geyser_pack_dir(platform), pack_label);
    bundle.insert(mcpack_path.clone(), bedrock_mcpack_bytes);

    // Java pack: merged into the server's pack plugin (ItemsAdder / Nexo / Oraxen / CraftEngine)
    // one target only (picked in the Export window); unknown / missing = CraftEngine
    let host = payload.pack_host.as_deref().unwrap_or("craftengine").to_ascii_lowercase();
    let hosts: Vec<&str> = match host.as_str() {
        "zip" => vec![],
        h => vec![PACK_HOSTS.iter().copied().find(|x| *x == h).unwrap_or("craftengine")],
    };
    let mut host_lines = String::new();
    for h in &hosts {
        let (label, dir, apply) = add_java_pack_for_host(&mut bundle, h, &ns, &java_pack);
        host_lines.push_str(&format!("   - {}: {}/\r\n       {}\r\n", label, dir, apply));
    }
    // The standalone zip is only for servers without a pack plugin ("Zip only")
    if hosts.is_empty() {
        host_lines.push_str(&format!(
            "   - KaizerDialogue_{label}_java_pack.zip\r\n       \
             No pack plugin: set it as the server resource pack (server.properties resource-pack,\r\n       \
             or resource-pack.url in plugins/KaizerCore/config.yml), or merge assets/{ns} into your own pack.\r\n",
            label = pack_label,
            ns = ns
        ));
    }

    let readme = format!(
        "KaizerCore — Dialogue Studio Export ({ns}: {count} dialogue(s))\r\n\
         =========================================\r\n\r\n\
         Contents:\r\n\
         1. Dialogue files -> plugins/KaizerCore/dialogues/ on your Paper / Purpur / Folia server:\r\n\
         {ymls}\
         2. {mcpack}\r\n\
            -> Drop into your Geyser packs folder (restart Geyser so Bedrock downloads the UI pack).\r\n\
            Dialogues with their own pictures use their own Bedrock slot and Java font, so several dialogue\r\n\
            packs can be installed side by side. Re-export packs made with KaizerHUD Studio 1.1.8 or older.\r\n\
         3. Java resource pack for your pack plugin:\r\n\
         {hosts}\r\n\
         Needs KaizerCore 1.0.9+.\r\n\r\n\
         In-Game Commands:\r\n\
         {cmds}\
           /kcore dlg stop [player]\r\n\
           /kcore dlg list\r\n\
           /kcore dlg reload\r\n\r\n\
         Controls:\r\n\
           - Java: Scroll Hotbar to pick answer, Right-Click/Left-Click to skip or confirm, Sneak to exit.\r\n\
           - Bedrock (Hybrid): Live RPG Typewriter box on HUD; Right-Click/Tap/Jump to advance, clickable RPG Bottom Form for choices!\r\n",
        ns = ns,
        count = items.len(),
        ymls = yml_lines,
        mcpack = mcpack_path,
        hosts = host_lines,
        cmds = cmd_lines,
    );

    if hosts.is_empty() {
        bundle.insert(
            format!("KaizerDialogue_{}_java_pack.zip", pack_label),
            zip_map(&java_pack)?,
        );
    }
    bundle.insert("README_KaizerDialogue.txt".into(), readme.into_bytes());

    zip_map(&bundle)
}

/// Convert a LuxDialogues action string (e.g. `msg %player_name% hi @console` or `say ok @delay.5`)
/// into KaizerCore `Actions` syntax (`console:msg %player_name% hi` / `player:say ok`).
fn convert_lux_action(raw: &str) -> String {
    let mut s = raw.trim().to_string();
    let mut is_console = false;
    if let Some(pos) = s.find("@console") {
        is_console = true;
        s = format!("{}{}", &s[..pos], &s[pos + "@console".len()..]).trim().to_string();
    }
    // Strip trailing @delay.N tokens cleanly
    if let Some(pos) = s.find("@delay.") {
        s = s[..pos].trim().to_string();
    }
    if s.starts_with("console:") || s.starts_with("player:") || s.starts_with("message:") || s.starts_with("sound:") {
        s
    } else if is_console {
        format!("console:{}", s)
    } else {
        format!("player:{}", s)
    }
}

/// Parse a LuxDialogues YAML string into a Dialogue Studio JSON project.
pub fn parse_lux_dialogue_yaml(yml_text: &str, file_stem: &str) -> Result<Value, String> {
    let root: serde_yaml::Value =
        serde_yaml::from_str(yml_text).map_err(|e| format!("Invalid YAML: {}", e))?;

    fn get_map<'a>(parent: &'a serde_yaml::Value, k1: &str, k2: &str) -> Option<&'a serde_yaml::Mapping> {
        parent
            .get(k1)
            .or_else(|| parent.get(k2))
            .and_then(|v| v.as_mapping())
    }

    let settings = get_map(&root, "Settings", "settings");
    let sounds = get_map(&root, "Sounds", "sounds");
    let colors = get_map(&root, "Colors", "colors");
    let images = get_map(&root, "Images", "images");
    let character = get_map(&root, "Character", "character");
    let pages_map = get_map(&root, "Pages", "pages");

    let speaker = character
        .and_then(|m| m.get(&serde_yaml::Value::String("name".into())))
        .and_then(|v| v.as_str())
        .or_else(|| root.get("speaker").and_then(|v| v.as_str()))
        .unwrap_or("NPC")
        .to_string();

    // Auto-detect closest built-in theme from LuxDialogues image names
    let bg_img = images
        .and_then(|m| m.get(&serde_yaml::Value::String("dialogue-background".into())))
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    let theme = if bg_img.contains("parchment") || bg_img.contains("scroll") {
        "warm_parchment"
    } else {
        "royal_kingdom"
    };

    let get_bool = |m: Option<&serde_yaml::Mapping>, key: &str, def: bool| -> bool {
        m.and_then(|mp| mp.get(&serde_yaml::Value::String(key.into())))
            .and_then(|v| v.as_bool())
            .unwrap_or(def)
    };
    let get_u64 = |m: Option<&serde_yaml::Mapping>, key: &str, def: u64| -> u64 {
        m.and_then(|mp| mp.get(&serde_yaml::Value::String(key.into())))
            .and_then(|v| v.as_u64())
            .unwrap_or(def)
    };
    let get_str = |m: Option<&serde_yaml::Mapping>, key: &str, def: &str| -> String {
        m.and_then(|mp| mp.get(&serde_yaml::Value::String(key.into())))
            .and_then(|v| v.as_str())
            .unwrap_or(def)
            .to_string()
    };

    let pal = palette_for(theme);
    let mut pages_out: Vec<Value> = Vec::new();
    if let Some(pm) = pages_map {
        for (pk, pv) in pm {
            let pid = match pk {
                serde_yaml::Value::String(s) => s.clone(),
                serde_yaml::Value::Number(n) => n.to_string(),
                _ => continue,
            };
            let Some(pobj) = pv.as_mapping() else { continue };
            let read_str_list = |key: &str| -> Vec<String> {
                pobj.get(&serde_yaml::Value::String(key.into()))
                    .and_then(|v| v.as_sequence())
                    .map(|seq| {
                        seq.iter()
                            .filter_map(|x| x.as_str().map(|s| s.to_string()))
                            .collect()
                    })
                    .unwrap_or_default()
            };
            let lines = read_str_list("lines");
            let goto = pobj
                .get(&serde_yaml::Value::String("goto".into()))
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            let pre_actions: Vec<String> = read_str_list("pre-actions")
                .into_iter()
                .map(|a| convert_lux_action(&a))
                .collect();
            let post_actions: Vec<String> = read_str_list("post-actions")
                .into_iter()
                .map(|a| convert_lux_action(&a))
                .collect();
            let exit_actions: Vec<String> = read_str_list("exit-actions")
                .into_iter()
                .map(|a| convert_lux_action(&a))
                .collect();

            let mut answers_out: Vec<Value> = Vec::new();
            if let Some(ans_map) = pobj
                .get(&serde_yaml::Value::String("answers".into()))
                .and_then(|v| v.as_mapping())
            {
                for (ak, av) in ans_map {
                    let aid = match ak {
                        serde_yaml::Value::String(s) => s.clone(),
                        serde_yaml::Value::Number(n) => n.to_string(),
                        _ => format!("{}", answers_out.len() + 1),
                    };
                    let Some(aobj) = av.as_mapping() else { continue };
                    let text = aobj
                        .get(&serde_yaml::Value::String("text".into()))
                        .and_then(|v| v.as_str())
                        .unwrap_or("Option")
                        .to_string();
                    let agoto = aobj
                        .get(&serde_yaml::Value::String("goto".into()))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let cond = aobj
                        .get(&serde_yaml::Value::String("condition".into()))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let reply: Vec<String> = aobj
                        .get(&serde_yaml::Value::String("reply".into()))
                        .and_then(|v| v.as_sequence())
                        .map(|seq| {
                            seq.iter()
                                .filter_map(|x| x.as_str().map(|s| s.to_string()))
                                .collect()
                        })
                        .unwrap_or_default();
                    let actions: Vec<String> = aobj
                        .get(&serde_yaml::Value::String("actions".into()))
                        .and_then(|v| v.as_sequence())
                        .map(|seq| {
                            seq.iter()
                                .filter_map(|x| x.as_str().map(convert_lux_action))
                                .collect()
                        })
                        .unwrap_or_default();
                    answers_out.push(json!({
                        "id": aid,
                        "text": text,
                        "goto": agoto,
                        "condition": cond,
                        "reply": reply,
                        "sound": "entity.experience_orb.pickup;0.7;1.2",
                        "actions": actions
                    }));
                }
            }

            pages_out.push(json!({
                "id": pid,
                "speaker": "",
                "lines": lines,
                "goto": goto,
                "preActions": pre_actions,
                "postActions": post_actions,
                "exitActions": exit_actions,
                "answers": answers_out
            }));
        }
    }

    let _ = sounds;
    Ok(json!({
        "id": safe_id(file_stem, "imported_dialogue"),
        "theme": theme,
        "speaker": speaker,
        "avatarId": theme,
        "settings": {
            "typingSpeed": get_u64(settings, "typing-speed", 1).max(1),
            "range": get_u64(settings, "range", 4),
            "effect": get_str(settings, "effect", "slowness").to_ascii_lowercase(),
            "answerNumbers": get_bool(settings, "answer-numbers", true),
            "preventExit": get_bool(settings, "prevent-exit", false),
            "preventSkip": get_bool(settings, "prevent-skip", false),
            "showName": get_bool(settings, "character-name", true),
            "showPortrait": get_bool(settings, "character-image", true),
            "backgroundFog": get_bool(settings, "background-fog", true),
            "bedrockMode": "hybrid"
        },
        "sounds": {
            "typing": "block.note_block.hat;0.45;1.5",
            "selection": "ui.button.click;0.6;1.3",
            "confirm": "entity.experience_orb.pickup;0.7;1.2"
        },
        "colors": {
            "name": get_str(colors, "name", pal.name_color),
            "dialogue": get_str(colors, "dialogue", pal.text_color),
            "answer": get_str(colors, "answer", pal.text_color),
            "selected": get_str(colors, "selected", pal.accent)
        },
        "pages": pages_out
    }))
}

#[tauri::command]
pub fn dialogue_list_themes() -> Result<Vec<ThemeInfo>, String> {
    let mut out = Vec::with_capacity(BUILTIN_THEMES.len());
    for &tid in BUILTIN_THEMES {
        let pal = palette_for(tid);
        let assets = generate_theme_assets(tid)?;
        let b64 = |bytes: &[u8]| {
            format!(
                "data:image/png;base64,{}",
                base64::engine::general_purpose::STANDARD.encode(bytes)
            )
        };
        out.push(ThemeInfo {
            id: pal.id.into(),
            name: pal.name.into(),
            accent: pal.accent.into(),
            text_color: pal.text_color.into(),
            name_color: pal.name_color.into(),
            bg_preview: b64(&assets.dialogue_bg),
            portrait_preview: b64(&assets.portrait_frame),
            answer_preview: b64(&assets.answer_bg),
            answer_box_preview: b64(&assets.answer_box),
            hand_preview: b64(&assets.pointer_hand),
        });
    }
    Ok(out)
}

// ── Dialogue project storage (multi-project, same pattern as GUI Studio) ──

#[tauri::command]
pub fn dlg_list_projects(state: tauri::State<DlgState>) -> Result<Vec<Value>, String> {
    state.storage.lock().unwrap().list()
}

#[tauri::command]
pub fn dlg_get_project(state: tauri::State<DlgState>, id: String) -> Result<Value, String> {
    state.storage.lock().unwrap().get(&id)
}

#[tauri::command]
pub fn dlg_create_project(state: tauri::State<DlgState>, name: String, data: Value) -> Result<Value, String> {
    state.storage.lock().unwrap().create(&name, data)
}

#[tauri::command]
pub fn dlg_update_project(state: tauri::State<DlgState>, id: String, name: Option<String>, data: Value) -> Result<Value, String> {
    state.storage.lock().unwrap().update(&id, name.as_deref(), data)
}

#[tauri::command]
pub fn dlg_delete_project(state: tauri::State<DlgState>, id: String) -> Result<Value, String> {
    state.storage.lock().unwrap().delete(&id)
}

#[tauri::command]
pub fn dlg_open_projects_folder(state: tauri::State<DlgState>) -> Result<(), String> {
    let dir = state.storage.lock().unwrap().dir().to_path_buf();
    crate::open_path_in_system(&dir)
}

#[tauri::command]
pub async fn dialogue_import_lux(app: tauri::AppHandle) -> Result<Option<Value>, String> {
    let picked = app
        .dialog()
        .file()
        .set_title("Import LuxDialogues / KaizerCore Dialogue YAML")
        .add_filter("Dialogue YAML", &["yml", "yaml"])
        .blocking_pick_file();
    let Some(fp) = picked else {
        return Ok(None);
    };
    let path: PathBuf = fp
        .into_path()
        .map_err(|e| format!("Invalid file path: {}", e))?;
    let stem = path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("imported_dialogue")
        .to_string();
    let text = std::fs::read_to_string(&path)
        .map_err(|e| format!("Failed to read {}: {}", path.display(), e))?;
    let parsed = parse_lux_dialogue_yaml(&text, &stem)?;
    Ok(Some(parsed))
}

#[tauri::command]
pub async fn dialogue_export_bundle(
    app: tauri::AppHandle,
    payload: DialogueExportPayload,
) -> Result<Option<String>, String> {
    let ns = safe_id(payload.namespace.as_deref().unwrap_or("kzdlg"), "kzdlg");
    let default_name = payload
        .file_name
        .as_deref()
        .map(|s| {
            if s.ends_with(".zip") {
                s.to_string()
            } else {
                format!("{}.zip", s)
            }
        })
        .unwrap_or_else(|| format!("KaizerDialogue_{}.zip", ns));

    let save = app
        .dialog()
        .file()
        .set_title("Export Dual Java + Bedrock Dialogue Bundle")
        .set_file_name(&default_name)
        .add_filter("ZIP Archive", &["zip"])
        .blocking_save_file();
    let Some(fp) = save else {
        return Ok(None);
    };
    let path: PathBuf = fp
        .into_path()
        .map_err(|e| format!("Invalid save path: {}", e))?;
    let bytes = build_dialogue_bundle_zip(&payload)?;
    std::fs::write(&path, bytes).map_err(|e| format!("Failed to write {}: {}", path.display(), e))?;
    Ok(Some(path.display().to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Read;

    #[test]
    #[ignore = "dev utility: run with --ignored to dump theme PNGs into %TEMP%/kzdlg_themes"]
    fn dump_theme_previews() {
        let dir = std::env::temp_dir().join("kzdlg_themes");
        std::fs::create_dir_all(&dir).unwrap();
        // composite each PNG 3x-upscaled over the dark modal-preview background (#1c1f24)
        let save = |bytes: &[u8], name: String| {
            let img = image::load_from_memory(bytes).unwrap().to_rgba8();
            let scale = 3u32;
            let mut out = ImageBuffer::from_pixel(
                img.width() * scale,
                img.height() * scale,
                Rgba([0x1c, 0x1f, 0x24, 255]),
            );
            for y in 0..img.height() {
                for x in 0..img.width() {
                    let p = img.get_pixel(x, y);
                    if p[3] == 0 {
                        continue;
                    }
                    let a = p[3] as f32 / 255.0;
                    for dy in 0..scale {
                        for dx in 0..scale {
                            let ox = x * scale + dx;
                            let oy = y * scale + dy;
                            let bg = out.get_pixel(ox, oy);
                            let blended = Rgba([
                                lerp_u8(bg[0], p[0], a),
                                lerp_u8(bg[1], p[1], a),
                                lerp_u8(bg[2], p[2], a),
                                255,
                            ]);
                            out.put_pixel(ox, oy, blended);
                        }
                    }
                }
            }
            std::fs::write(dir.join(name), encode_png(&out).unwrap()).unwrap();
        };
        for &tid in BUILTIN_THEMES {
            let a = generate_theme_assets(tid).unwrap();
            save(&a.dialogue_bg, format!("{}_bg.png", tid));
            save(&a.answer_box, format!("{}_ansbox.png", tid));
            save(&a.answer_hover, format!("{}_anshov.png", tid));
            save(&a.portrait_frame, format!("{}_pf.png", tid));
            save(&a.default_avatar, format!("{}_avatar.png", tid));
            save(&a.pointer_hand, format!("{}_hand.png", tid));
            save(&a.nameplate, format!("{}_name.png", tid));
        }
        println!("dumped to {}", dir.display());
    }

    #[test]
    fn generates_builtin_themes_and_valid_dual_bundle() {
        let themes = dialogue_list_themes().expect("themes should render");
        assert_eq!(themes.len(), BUILTIN_THEMES.len());
        for t in &themes {
            assert!(t.bg_preview.starts_with("data:image/png;base64,"));
        }

        let payload = DialogueExportPayload {
            namespace: Some("kzdlg".into()),
            geyser_platform: Some("spigot".into()),
            file_name: None,
            pack_host: None,
            project: json!({
                "id": "kingdom_demo",
                "theme": "royal_kingdom",
                "speaker": "The King",
                "avatarId": "royal_kingdom",
                "settings": {
                    "typingSpeed": 1,
                    "range": 5,
                    "effect": "slowness",
                    "answerNumbers": true,
                    "showName": true,
                    "showPortrait": true,
                    "backgroundFog": true,
                    "bedrockMode": "hybrid"
                },
                "pages": [{
                    "id": "intro",
                    "lines": ["Welcome to KaizerMC!", "Ready for your quest?"],
                    "answers": [{
                        "id": "1",
                        "text": "Yes, I'm ready!",
                        "goto": "",
                        "reply": ["Splendid! Good luck, hero."],
                        "actions": ["console:say %player_name% accepted the quest!"]
                    }]
                }]
            }),
            projects: vec![],
        };

        let zip_bytes = build_dialogue_bundle_zip(&payload).expect("bundle build failed");
        let mut z = zip::ZipArchive::new(std::io::Cursor::new(zip_bytes)).unwrap();
        let mut names = Vec::new();
        for i in 0..z.len() {
            names.push(z.by_index(i).unwrap().name().to_string());
        }
        assert!(names.contains(&"plugins/KaizerCore/dialogues/kingdom_demo.yml".to_string()));
        assert!(names.contains(&"plugins/Geyser-Spigot/packs/KaizerDialogue_kzdlg.mcpack".to_string()));
        assert!(names.contains(&"plugins/CraftEngine/resources/kaizer_dialogue_kzdlg/pack.yml".to_string()));
        assert!(names.contains(&"plugins/CraftEngine/resources/kaizer_dialogue_kzdlg/resourcepack/assets/kzdlg/font/overlay.json".to_string()));
        // default target is CraftEngine only: no other plugin folders, no standalone zip
        assert!(!names.contains(&"KaizerDialogue_kzdlg_java_pack.zip".to_string()));
        assert!(names.contains(&"README_KaizerDialogue.txt".to_string()));
        assert!(!names.iter().any(|n| n.starts_with("plugins/ItemsAdder/") || n.starts_with("plugins/Nexo/") || n.starts_with("plugins/Oraxen/")));

        // the Bedrock .mcpack ships every built-in theme (textures + avatar) keyed by stable index order
        let mut mcpack_bytes = Vec::new();
        z.by_name("plugins/Geyser-Spigot/packs/KaizerDialogue_kzdlg.mcpack")
            .unwrap()
            .read_to_end(&mut mcpack_bytes)
            .unwrap();
        let mc = zip::ZipArchive::new(std::io::Cursor::new(mcpack_bytes)).unwrap();
        let mc_names: Vec<String> = mc.file_names().map(|s| s.to_string()).collect();
        for &tid in BUILTIN_THEMES {
            for part in ["dialogue_bg", "answer_box", "answer_hover", "portrait_frame", "pointer_hand"] {
                assert!(
                    mc_names.iter().any(|n| n == &format!("textures/kzdlg/{}/{}.png", tid, part)),
                    "mcpack missing {}/{}",
                    tid,
                    part
                );
            }
            assert!(
                mc_names.iter().any(|n| n == &format!("textures/kzdlg/avatars/{}.png", tid)),
                "mcpack missing avatar {}",
                tid
            );
        }
        // the dialogue yml keeps the royal_kingdom index at 0 (appending themes must never shift indexes)
        let mut yml = String::new();
        z.by_name("plugins/KaizerCore/dialogues/kingdom_demo.yml")
            .unwrap()
            .read_to_string(&mut yml)
            .unwrap();
        assert!(yml.contains("theme-index: 0"), "royal_kingdom index shifted!\n{}", yml);
        // the old "all" value falls back to CraftEngine too
        let mut old_all = payload.clone();
        old_all.pack_host = Some("all".into());
        let za = zip::ZipArchive::new(std::io::Cursor::new(build_dialogue_bundle_zip(&old_all).unwrap())).unwrap();
        let na: Vec<String> = za.file_names().map(|s| s.to_string()).collect();
        assert!(na.iter().any(|n| n.starts_with("plugins/CraftEngine/resources/kaizer_dialogue_kzdlg/")));
        assert!(!na.iter().any(|n| n.starts_with("plugins/ItemsAdder/") || n.starts_with("plugins/Nexo/") || n.starts_with("plugins/Oraxen/")));

        // each pack plugin gets exactly its own folder layout
        for (host, must) in [
            ("nexo", "plugins/Nexo/pack/external_packs/kzdlg_dialogue/pack.mcmeta"),
            ("nexo", "plugins/Nexo/pack/external_packs/kzdlg_dialogue/assets/kzdlg/font/overlay.json"),
            ("oraxen", "plugins/Oraxen/pack/assets/kzdlg/font/overlay.json"),
            ("itemsadder", "plugins/ItemsAdder/contents/kzdlg_dialogue/resourcepack/assets/kzdlg/font/overlay.json"),
        ] {
            let mut pl = payload.clone();
            pl.pack_host = Some(host.into());
            let zh = zip::ZipArchive::new(std::io::Cursor::new(build_dialogue_bundle_zip(&pl).unwrap())).unwrap();
            assert!(zh.file_names().any(|n| n == must), "{} missing {}", host, must);
        }

        // a single host only writes that plugin's folder
        let mut only_ia = payload.clone();
        only_ia.pack_host = Some("itemsadder".into());
        let z2 = zip::ZipArchive::new(std::io::Cursor::new(build_dialogue_bundle_zip(&only_ia).unwrap())).unwrap();
        let n2: Vec<String> = z2.file_names().map(|s| s.to_string()).collect();
        assert!(n2.iter().any(|n| n.starts_with("plugins/ItemsAdder/contents/kzdlg_dialogue/resourcepack/assets/")));
        assert!(!n2.contains(&"KaizerDialogue_kzdlg_java_pack.zip".to_string()));
        assert!(!n2.iter().any(|n| n.starts_with("plugins/CraftEngine/") || n.starts_with("plugins/Nexo/") || n.starts_with("plugins/Oraxen/")));

        // "Zip only": standalone java pack zip and no plugin folders
        let mut zip_only = payload.clone();
        zip_only.pack_host = Some("zip".into());
        let mut zz = zip::ZipArchive::new(std::io::Cursor::new(build_dialogue_bundle_zip(&zip_only).unwrap())).unwrap();
        assert!(!zz.file_names().any(|n| n.starts_with("plugins/ItemsAdder/") || n.starts_with("plugins/Nexo/")
            || n.starts_with("plugins/Oraxen/") || n.starts_with("plugins/CraftEngine/")));

        // Verify every Java bitmap font provider obeys Minecraft's strict ascent <= height rule
        let mut jpack_bytes = Vec::new();
        std::io::Read::read_to_end(
            &mut zz.by_name("KaizerDialogue_kzdlg_java_pack.zip").unwrap(),
            &mut jpack_bytes,
        )
        .unwrap();
        let mut jz = zip::ZipArchive::new(std::io::Cursor::new(jpack_bytes)).unwrap();
        for i in 0..jz.len() {
            let mut jf = jz.by_index(i).unwrap();
            let jname = jf.name().to_string();
            if jname.starts_with("assets/kzdlg/font/") && jname.ends_with(".json") {
                let mut raw = String::new();
                std::io::Read::read_to_string(&mut jf, &mut raw).unwrap();
                let doc: Value = serde_json::from_str(&raw).unwrap();
                for prov in doc["providers"].as_array().unwrap() {
                    if prov["type"] == "bitmap" {
                        let asc = prov["ascent"].as_i64().unwrap();
                        let h = prov["height"].as_i64().unwrap();
                        assert!(
                            asc <= h,
                            "{}: bitmap ascent {} > height {}",
                            jname,
                            asc,
                            h
                        );
                    }
                }
            }
        }

        // Verify ascii.png dimensions (128x48 => 48 % 6 == 0)
        let mut ascii_bytes = Vec::new();
        std::io::Read::read_to_end(
            &mut jz.by_name("assets/kzdlg/textures/dialogue/ascii.png").unwrap(),
            &mut ascii_bytes,
        )
        .unwrap();
        let ascii_img = image::load_from_memory(&ascii_bytes).unwrap();
        assert_eq!(ascii_img.width(), 128);
        assert_eq!(ascii_img.height(), 48);

        // Verify nested Bedrock .mcpack has valid JSON UI files
        let mut mcpack_bytes = Vec::new();
        std::io::Read::read_to_end(
            &mut z.by_name("plugins/Geyser-Spigot/packs/KaizerDialogue_kzdlg.mcpack").unwrap(),
            &mut mcpack_bytes,
        )
        .unwrap();
        let mut mz = zip::ZipArchive::new(std::io::Cursor::new(&mcpack_bytes)).unwrap();
        let mut hud_raw = String::new();
        std::io::Read::read_to_string(&mut mz.by_name("ui/hud_screen.json").unwrap(), &mut hud_raw).unwrap();
        assert!(hud_raw.contains("$actionbar_text"));
        assert!(!hud_raw.contains("#actionbar_text"));
        let hud_json: Value = serde_json::from_str(&hud_raw).unwrap();
        assert_eq!(hud_json["namespace"], "hud");

        let mut sf_raw = String::new();
        std::io::Read::read_to_string(&mut mz.by_name("ui/server_form.json").unwrap(), &mut sf_raw).unwrap();
        let sf_json: Value = serde_json::from_str(&sf_raw).unwrap();
        assert_eq!(sf_json["namespace"], "server_form");
        assert!(sf_raw.contains("server_form_factory"));
        assert!(sf_raw.contains("pointer_hand"));

        // GUI + DLG coexistence: the shared router is written value for value, our branch is real,
        // the GUI branch is only a type + size stub (never hides the GUI pack's real branch)
        let shared: Value = serde_json::from_str(include_str!("kz_form_router.json")).unwrap();
        assert_eq!(sf_json["main_screen_content"], shared["main_screen_content"]);
        assert_eq!(sf_json["kz_form_router"], shared["kz_form_router"]);
        for b in gui_form_branches() {
            assert_eq!(sf_json[&b], json!({ "type": "panel", "size": ["100%", "100%"] }), "GUI slot {} must be a stub", b);
            assert!(shared["kz_form_router"].to_string().contains(&format!("\"{}@server_form.{}\"", b, b)));
        }
        assert_eq!(sf_json["kz_dlg_forms"]["type"], "panel");
        assert_eq!(sf_json["kz_dlg_forms"]["size"], json!(["100%", "100%"]));
        assert!(sf_json["kz_dlg_forms"]["controls"].to_string().contains("kz_dialogue_form@server_form.kz_dialogue_form"));
        assert!(sf_json.get("kzdlg_long_form").is_none(), "old private router must be gone");
        assert!(shared["kz_form_router"].to_string().contains("kzdlg|") && shared["kz_form_router"].to_string().contains("kz:"));

        // HUD + DLG coexistence: DLG's hud_screen.json only touches the actionbar, never the elements
        // the HUD Studio pack owns (root_panel modifications, hud_title_text, kz_* stores)
        let hud_keys: Vec<&String> = hud_json.as_object().unwrap().keys().collect();
        for k in &hud_keys {
            assert!(
                ["namespace", "hud_actionbar_text_area", "hud_actionbar_text", "kz_dialogue_hud"].contains(&k.as_str())
                    || k.starts_with("kzdlg_hud_skin_"),
                "DLG hud_screen.json defines unexpected element {}", k
            );
        }
        // no own pictures: every skin slot is only a stub, and no skin font / skin textures are written
        for s in 0..SKIN_SLOTS {
            assert_eq!(hud_json[&format!("kzdlg_hud_skin_bg_{}", s)], form_branch_stub());
            assert_eq!(sf_json[&format!("kzdlg_sf_skin_abox_{}", s)], form_branch_stub());
        }
        assert!(yml.contains("bedrock-theme-index: 0") && yml.contains("bedrock-avatar-index: 0"));
        assert!(!yml.contains("java-skin-font"));
    }

    /// A tiny valid PNG as a data URL (Dialogue Studio sends uploads this way)
    fn png_data_url(rgb: [u8; 3]) -> String {
        use base64::Engine;
        let img = image::RgbaImage::from_pixel(4, 4, image::Rgba([rgb[0], rgb[1], rgb[2], 255]));
        format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(encode_png(&img).unwrap()))
    }

    fn dlg(id: &str, slot: Option<u64>, pics: bool) -> Value {
        let mut p = json!({
            "id": id, "theme": "royal_kingdom", "speaker": "NPC", "avatarId": "royal_kingdom",
            "pages": [{ "id": "p1", "lines": ["Hi"], "answers": [] }]
        });
        if pics {
            p["customTextures"] = json!({ "dialogueBg": png_data_url([200, 10, 10]), "avatar": png_data_url([10, 200, 10]) });
        }
        if let Some(s) = slot {
            p["bedrockSkinSlot"] = json!(s);
        }
        p
    }

    fn unzip(bytes: Vec<u8>) -> IndexMap<String, Vec<u8>> {
        let mut z = zip::ZipArchive::new(std::io::Cursor::new(bytes)).unwrap();
        let mut out = IndexMap::new();
        for i in 0..z.len() {
            let mut f = z.by_index(i).unwrap();
            let mut b = Vec::new();
            f.read_to_end(&mut b).unwrap();
            out.insert(f.name().to_string(), b);
        }
        out
    }

    #[test]
    fn dialogues_with_own_pictures_never_overwrite_each_other() {
        let base = DialogueExportPayload {
            namespace: Some("kzdlg".into()),
            geyser_platform: Some("spigot".into()),
            file_name: None,
            pack_host: None,
            project: Value::Null,
            projects: vec![],
        };
        // one dialogue with its own pictures: its own pack name, skin slot, textures and Java font
        let mut one = base.clone();
        one.project = dlg("guard", Some(3), true);
        let z = unzip(build_dialogue_bundle_zip(&one).unwrap());
        let mc = unzip(z["plugins/Geyser-Spigot/packs/KaizerDialogue_kzdlg_guard.mcpack"].clone());
        assert!(mc.contains_key("textures/kzdlg/skins/guard/dialogue_bg.png"));
        assert!(mc.contains_key("textures/kzdlg/skins/guard/avatar.png"));
        // the built-in theme pictures stay untouched (another dialogue pack may ship the same files)
        assert_eq!(
            mc["textures/kzdlg/royal_kingdom/dialogue_bg.png"],
            generate_theme_assets("royal_kingdom").unwrap().dialogue_bg
        );
        let hud: Value = serde_json::from_slice(&mc["ui/hud_screen.json"]).unwrap();
        let sf: Value = serde_json::from_slice(&mc["ui/server_form.json"]).unwrap();
        assert!(hud["kzdlg_hud_skin_bg_3"]["controls"].to_string().contains("textures/kzdlg/skins/guard/dialogue_bg"));
        assert!(hud["kzdlg_hud_skin_bg_3"]["controls"].to_string().contains("kzdlg|63"));
        assert!(hud["kzdlg_hud_skin_av_3"]["controls"].to_string().contains("|a63|"));
        assert!(sf["kzdlg_sf_skin_av_3"]["controls"].to_string().contains("|a63|"));
        assert_eq!(hud["kzdlg_hud_skin_bg_4"], form_branch_stub());
        let yml = String::from_utf8(z["plugins/KaizerCore/dialogues/guard.yml"].clone()).unwrap();
        assert!(yml.contains("bedrock-theme-index: 63"), "{}", yml);
        assert!(yml.contains("bedrock-avatar-index: 63"), "{}", yml);
        assert!(yml.contains("java-skin-font: \"kzdlg:skin_guard\""), "{}", yml);
        let ce = "plugins/CraftEngine/resources/kaizer_dialogue_kzdlg/resourcepack/assets/kzdlg/";
        assert!(z.contains_key(&format!("{}font/skin_guard.json", ce)));
        assert!(z.contains_key(&format!("{}textures/dialogue/skin_guard/dialogue_bg.png", ce)));
        // the shared Java font files are the same with or without own pictures (safe to overwrite)
        let mut plain = base.clone();
        plain.project = dlg("villager", None, false);
        let zp = unzip(build_dialogue_bundle_zip(&plain).unwrap());
        assert!(zp.contains_key("plugins/Geyser-Spigot/packs/KaizerDialogue_kzdlg.mcpack"));
        assert_eq!(z[&format!("{}font/overlay.json", ce)], zp[&format!("{}font/overlay.json", ce)]);

        // several dialogues (open tabs) in one export: every yml, one pack with every skin
        let mut all = base.clone();
        all.projects = vec![dlg("guard", Some(3), true), dlg("merchant", Some(7), true), dlg("villager", None, false)];
        let za = unzip(build_dialogue_bundle_zip(&all).unwrap());
        for id in ["guard", "merchant", "villager"] {
            assert!(za.contains_key(&format!("plugins/KaizerCore/dialogues/{}.yml", id)));
        }
        let ma = unzip(za["plugins/Geyser-Spigot/packs/KaizerDialogue_kzdlg.mcpack"].clone());
        assert!(ma.contains_key("textures/kzdlg/skins/guard/dialogue_bg.png") && ma.contains_key("textures/kzdlg/skins/merchant/dialogue_bg.png"));
        let ha: Value = serde_json::from_slice(&ma["ui/hud_screen.json"]).unwrap();
        assert!(ha["kzdlg_hud_skin_bg_7"]["controls"].to_string().contains("skins/merchant/"));

        // two dialogues in one skin slot, or the same id twice, are refused
        let mut clash = base.clone();
        clash.projects = vec![dlg("guard", Some(3), true), dlg("merchant", Some(3), true)];
        assert!(build_dialogue_bundle_zip(&clash).unwrap_err().contains("slot 3"));
        let mut dup = base.clone();
        dup.projects = vec![dlg("guard", None, false), dlg("guard", None, false)];
        assert!(build_dialogue_bundle_zip(&dup).unwrap_err().contains("guard"));
    }

    #[test]
    fn imports_luxdialogues_yaml_cleanly() {
        let sample = r#"
Settings:
  typing-speed: 2
  range: 4
  effect: Freeze
  character-name: true
  character-image: true
  background-fog: true
Character:
  name: The King
Images:
  dialogue-background: kingdom-dialogue
Colors:
  name: '#f2e399'
  dialogue: '#f2e399'
Pages:
  '1a':
    lines:
      - 'Hello adventurer!'
    goto: ''
    answers:
      '1':
        text: 'Accept Quest'
        goto: ''
        condition: '%player_level% >= 5'
        reply:
          - '#f2e399Good luck!'
        actions:
          - 'give %player_name% diamond 1 @console'
"#;
        let proj = parse_lux_dialogue_yaml(sample, "kingdom_example").unwrap();
        assert_eq!(proj["theme"], "royal_kingdom");
        assert_eq!(proj["speaker"], "The King");
        assert_eq!(proj["settings"]["effect"], "freeze");
        assert_eq!(proj["pages"].as_array().unwrap().len(), 1);
        assert_eq!(
            proj["pages"][0]["answers"][0]["actions"][0],
            "console:give %player_name% diamond 1"
        );
    }
}
