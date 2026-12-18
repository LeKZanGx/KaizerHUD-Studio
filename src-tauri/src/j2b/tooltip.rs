//! Custom item tooltips: Java "font-art" tooltips (MMOItems / ItemsAdder / Nexo / Oraxen packs that draw
//! a framed card by putting wide bitmap glyphs at the start of the item name and every lore line)
//! rebuilt for Bedrock (Geyser) pixel-for-pixel.
//!
//! Java draws one art strip per line. Bedrock JSON UI cannot split `#hover_text` into lines, so KaizerCore
//! (`BedrockTooltipBridge`) rewrites items sent to Bedrock players: it removes the art/shift glyphs and puts an
//! invisible layout header (`§0§9§0§9` + 2 digit colour codes per row) at the start of the name. The UI reads the k-th row
//! code with byte slicing (`'%.Ns' * text`) and shows the matching pre-baked strip at the exact Java row.
//!
//! Every strip is baked onto one shared canvas (same size/offset for every row) so a row needs one image
//! control with a bound `#texture`. Controls per slot stay fixed (`rows + 7`) no matter how many items exist.

use crate::j2b::vfs::PackVfs;
use base64::Engine;
use image::{imageops, Rgba, RgbaImage};
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashMap, HashSet};

/// Invisible header start written by KaizerCore. Geyser's item name/lore writer (`BedrockStyleWriter`) drops
/// every legacy code except Java colours `0-9 a-f` and `k l o r`, so the header uses DIGIT colour codes only:
/// the codes Geyser and the client put in front of it are letters (white `f`, rarity `b/d/e`, italic `o`,
/// reset `r`), which the decoder strips before reading the header at fixed byte offsets.
pub const SENTINEL: &str = "§0§9§0§9";
const SENTINEL_BYTES: usize = 12;
/// 2 digit codes (`§` + digit) per row = 6 UTF-8 bytes.
const ROW_BYTES: usize = 6;
/// Room for the client's own name prefix (italic + rarity colour) and Geyser's style codes. Only letter codes
/// may stand there (the decoder strips them); the window is wide so a longer run of them still finds the header.
const PREFIX_SLACK: usize = 96;
/// Every letter code that may precede the header (digits are the header itself).
const STRIP_CODES: &str = "abcdefghijklmnopqrstuvwxyz";
pub const TEX_DIR: &str = "textures/kz_tt";
pub const MANIFEST_PATH: &str = "kaizer_tooltips.json";
pub const UI_COMMON_PATH: &str = "ui/ui_common.json";
const MAX_PARTS: usize = 63;
pub const MAX_ROWS: u32 = 48;
/// Keys this module owns inside `ui/ui_common.json` (removed before a re-merge).
const OWNED_KEYS: &[&str] = &[
    "highlight_slot_panel",
    "selected_item_details",
    "item_panel_image",
    "kz_tt_root",
    "kz_tt_row",
    "kz_tt_text",
    "kz_tt_bg",
    "kz_tt_clip",
    "kz_tt_root_g",
    "kz_tt_row_g",
    "kz_tt_text_g",
    "kz_tt_bg_g",
];

// Java 1.20+ tooltip colours (`TooltipRenderUtil`): background 0xF0100010, frame gradient 0x505000FF -> 0x5028007F.
const JAVA_BG: [u8; 4] = [16, 0, 16, 240];
const JAVA_BORDER_TOP: [u8; 4] = [80, 0, 255, 80];
const JAVA_BORDER_BOTTOM: [u8; 4] = [40, 0, 127, 80];

/* ───────────────────────────── Config ───────────────────────────── */

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TooltipPartCfg {
    pub codepoint: u32,
    #[serde(default = "d_true")]
    pub enabled: bool,
    /// Java pen x where the art is drawn (relative to the tooltip text origin). `None` = auto from configs.
    #[serde(default)]
    pub glyph_x: Option<i32>,
    #[serde(default)]
    pub role: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TooltipConfig {
    #[serde(default)]
    pub enabled: bool,
    /// Set once the user (or auto-detect) produced this config, so a re-scan does not override edits.
    #[serde(default)]
    pub initialized: bool,
    #[serde(default = "d_rows")]
    pub rows: u32,
    /// Bedrock label x (Java text start). `None` = most common Java text x found in the configs.
    #[serde(default)]
    pub text_x: Option<i32>,
    #[serde(default)]
    pub text_y: i32,
    /// Java tooltip line pitch (10) and the extra gap after the name line (2).
    #[serde(default = "d_line_height")]
    pub line_height: i32,
    #[serde(default = "d_gap")]
    pub first_line_gap: i32,
    /// Bedrock label `line_padding` (calibrate in game so Bedrock line pitch equals `line_height`).
    #[serde(default)]
    pub line_padding: f32,
    /// Bedrock width of a space, used by KaizerCore to re-create Java text indents.
    #[serde(default = "d_space")]
    pub space_width: i32,
    /// Java places the text origin at mouse + (12, -12).
    #[serde(default = "d_cursor")]
    pub cursor_offset: [i32; 2],
    #[serde(default = "d_true")]
    pub bake_shadow: bool,
    #[serde(default = "d_true")]
    pub java_background: bool,
    /// Also replace the touch / controller "selected item" details popup.
    #[serde(default = "d_true")]
    pub touch: bool,
    #[serde(default = "d_touch")]
    pub touch_offset: [i32; 2],
    #[serde(default)]
    pub parts: Vec<TooltipPartCfg>,
    /// In-game diagnostics: always show the card and print what Bedrock received (`§` removed so codes are visible).
    #[serde(default)]
    pub debug: bool,
}

fn d_true() -> bool {
    true
}
fn d_rows() -> u32 {
    24
}
fn d_line_height() -> i32 {
    10
}
fn d_gap() -> i32 {
    2
}
fn d_space() -> i32 {
    4
}
fn d_cursor() -> [i32; 2] {
    [12, -12]
}
fn d_touch() -> [i32; 2] {
    [-84, -150]
}

impl Default for TooltipConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            initialized: false,
            rows: d_rows(),
            text_x: None,
            text_y: 0,
            line_height: d_line_height(),
            first_line_gap: d_gap(),
            line_padding: 0.0,
            space_width: d_space(),
            cursor_offset: d_cursor(),
            bake_shadow: true,
            java_background: true,
            touch: true,
            touch_offset: d_touch(),
            parts: Vec::new(),
            debug: false,
        }
    }
}

/* ───────────────────────────── Java font model ───────────────────────────── */

#[derive(Debug, Clone)]
pub struct FontGlyph {
    pub codepoint: u32,
    pub name: String,
    pub source: String,
    pub height: i32,
    pub ascent: i32,
    pub cell: RgbaImage,
    pub advance: i32,
}

impl FontGlyph {
    /// On-screen width in Java GUI pixels (`cellWidth * height / cellHeight`).
    pub fn scaled_width(&self) -> i32 {
        let (w, h) = self.cell.dimensions();
        ((w as f64) * (self.height as f64) / (h.max(1) as f64)).round() as i32
    }

    /// Glyph top relative to the line top (Java baseline sits 7px below the line top).
    pub fn top(&self) -> i32 {
        7 - self.ascent
    }

    pub fn is_shift(&self) -> bool {
        self.ascent <= -1000 || self.cell.pixels().all(|p| p[3] == 0)
    }
}

/// Java `BitmapProvider` advance: `(int)(0.5 + actualWidth * height / cellHeight) + 1`.
pub fn java_advance(cell: &RgbaImage, height: i32) -> i32 {
    let (w, h) = cell.dimensions();
    let mut actual = 0u32;
    'cols: for x in (0..w).rev() {
        for y in 0..h {
            if cell.get_pixel(x, y)[3] != 0 {
                actual = x + 1;
                break 'cols;
            }
        }
    }
    let f = height as f32 / h.max(1) as f32;
    (0.5 + (actual as f32 * f) as f64) as i32 + 1
}

/// Last two path segments (`mythic/tooltip_top`) so per-rarity parts with the same file name stay distinct.
fn file_stem(r: &str) -> String {
    let segs: Vec<&str> = r.split(['/', ':']).filter(|s| !s.is_empty()).collect();
    segs[segs.len().saturating_sub(2)..].join("/")
}

/// Collect single-character bitmap glyphs (art) and offscreen shift glyphs of the Java default font from
/// `assets/*/font/*.json` plus ItemsAdder `font_images:` configs (plugin folders without a generated pack).
pub fn scan_fonts(vfs: &PackVfs, yamls: &[(String, String)]) -> BTreeMap<u32, FontGlyph> {
    let mut out: BTreeMap<u32, FontGlyph> = BTreeMap::new();
    let mut fonts: Vec<(&str, &[u8])> = vfs
        .iter()
        .filter(|(p, _)| {
            let l = p.to_ascii_lowercase();
            l.ends_with(".json") && l.contains("/font/")
        })
        .collect();
    // `minecraft:default` (where lore text resolves) wins over any other font namespace.
    fonts.sort_by_key(|(p, _)| !p.to_ascii_lowercase().ends_with("minecraft/font/default.json"));

    for (path, bytes) in fonts {
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        if !raw.contains("bitmap") {
            continue;
        }
        let Ok(val) = serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')) else {
            continue;
        };
        let Some(providers) = val.get("providers").and_then(|v| v.as_array()) else {
            continue;
        };
        for prov in providers {
            if prov.get("type").and_then(|v| v.as_str()) != Some("bitmap") {
                continue;
            }
            let Some(file) = prov.get("file").and_then(|v| v.as_str()) else {
                continue;
            };
            let rows: Vec<Vec<char>> = prov
                .get("chars")
                .and_then(|v| v.as_array())
                .map(|a| a.iter().filter_map(|r| r.as_str().map(|s| s.chars().collect())).collect())
                .unwrap_or_default();
            if rows.is_empty() {
                continue;
            }
            let height = prov.get("height").and_then(|v| v.as_i64()).unwrap_or(8) as i32;
            let ascent = prov.get("ascent").and_then(|v| v.as_i64()).unwrap_or(7) as i32;
            let real = rows.iter().flatten().filter(|c| **c != '\0' && **c != ' ').count();
            // Single-char art providers and offscreen shift grids only (skips text/emoji sheets cheaply).
            if real != 1 && ascent > -1000 {
                continue;
            }
            let tex = file.strip_suffix(".png").unwrap_or(file);
            let Some((_, png)) = vfs.get_texture(tex) else {
                continue;
            };
            let Ok(img) = image::load_from_memory(png) else {
                continue;
            };
            let img = img.to_rgba8();
            let cols = rows.iter().map(|r| r.len()).max().unwrap_or(1).max(1) as u32;
            let (cw, ch) = (img.width() / cols, img.height() / rows.len() as u32);
            if cw == 0 || ch == 0 {
                continue;
            }
            for (ri, row) in rows.iter().enumerate() {
                for (ci, &c) in row.iter().enumerate() {
                    if c == '\0' || c == ' ' {
                        continue;
                    }
                    let cell = imageops::crop_imm(&img, ci as u32 * cw, ri as u32 * ch, cw, ch).to_image();
                    let advance = java_advance(&cell, height);
                    out.entry(c as u32).or_insert(FontGlyph {
                        codepoint: c as u32,
                        name: file_stem(tex),
                        source: format!("{} ({})", tex, path),
                        height,
                        ascent,
                        cell,
                        advance,
                    });
                }
            }
        }
    }

    for (path, text) in yamls {
        if !text.contains("font_images") {
            continue;
        }
        let Ok(doc) = serde_yaml::from_str::<serde_yaml::Value>(text) else {
            continue;
        };
        let ns = doc
            .get("info")
            .and_then(|i| i.get("namespace"))
            .and_then(|v| v.as_str())
            .unwrap_or("minecraft")
            .to_string();
        let Some(images) = doc.get("font_images").and_then(|v| v.as_mapping()) else {
            continue;
        };
        for (key, entry) in images {
            let Some(sym) = entry.get("symbol").and_then(|v| v.as_str()).and_then(|s| s.chars().next()) else {
                continue;
            };
            let Some(p) = entry.get("path").and_then(|v| v.as_str()) else {
                continue;
            };
            let p = p.strip_suffix(".png").unwrap_or(p);
            let tex = if p.contains(':') { p.to_string() } else { format!("{}:{}", ns, p) };
            let Some((_, png)) = vfs.get_texture(&tex) else {
                continue;
            };
            let Ok(img) = image::load_from_memory(png) else {
                continue;
            };
            let cell = img.to_rgba8();
            let height = entry.get("scale_ratio").and_then(|v| v.as_i64()).unwrap_or(16) as i32;
            let ascent = entry.get("y_position").and_then(|v| v.as_i64()).unwrap_or(8) as i32;
            let advance = java_advance(&cell, height);
            out.entry(sym as u32).or_insert(FontGlyph {
                codepoint: sym as u32,
                name: key.as_str().map(str::to_string).unwrap_or_else(|| file_stem(&tex)),
                source: format!("{} ({})", tex, path),
                height,
                ascent,
                cell,
                advance,
            });
        }
    }
    out
}

pub fn is_part_candidate(g: &FontGlyph) -> bool {
    if g.is_shift() {
        return false;
    }
    let w = g.scaled_width();
    let named = format!("{} {}", g.name, g.source).to_ascii_lowercase().contains("tooltip");
    (named && w >= 48 && g.height <= 64) || (w >= 120 && g.height <= 40)
}

pub fn guess_role(name: &str) -> String {
    let l = name.to_ascii_lowercase();
    if l.contains("top") || l.contains("header") {
        "top"
    } else if l.contains("bottom") || l.contains("footer") {
        "bottom"
    } else if l.contains("middle") || l.contains("mid") || l.contains("body") {
        "middle"
    } else {
        "section"
    }
    .into()
}

/* ───────────────────────────── Java line layout ───────────────────────────── */

/// Advance lookup for everything KaizerCore removes from a tooltip line.
pub struct StripTable {
    pub parts: HashMap<u32, i32>,
    pub strip: HashMap<u32, i32>,
}

impl StripTable {
    pub fn build(cfg: &TooltipConfig, fonts: &BTreeMap<u32, FontGlyph>, space: &HashMap<char, i32>) -> Self {
        let mut parts = HashMap::new();
        for p in cfg.parts.iter().filter(|p| p.enabled) {
            if let Some(g) = fonts.get(&p.codepoint) {
                parts.insert(p.codepoint, g.advance);
            }
        }
        let mut strip = HashMap::new();
        for g in fonts.values().filter(|g| g.is_shift()) {
            strip.insert(g.codepoint, g.advance);
        }
        for (&c, &a) in space {
            if c != ' ' {
                strip.insert(c as u32, a);
            }
        }
        for p in cfg.parts.iter().filter(|p| !p.enabled) {
            strip.remove(&p.codepoint);
        }
        Self { parts, strip }
    }

    fn advance(&self, cp: u32) -> Option<i32> {
        self.parts.get(&cp).or_else(|| self.strip.get(&cp)).copied()
    }
}

#[derive(Debug, Clone, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LineLayout {
    pub part: Option<u32>,
    pub glyph_x: Option<i32>,
    /// Java x where the visible text starts (`None` for art-only lines).
    pub text_x: Option<i32>,
    /// The line without art / shift glyphs and without the leading spaces (colour codes kept).
    pub text: String,
}

/// Length of a legacy formatting token starting at `i` (`&a`, `§l`, `&#RRGGBB`, `<#hex>`, `<gradient:..>`).
fn format_token_len(chars: &[char], i: usize) -> usize {
    let c = chars[i];
    if (c == '&' || c == '§') && i + 1 < chars.len() {
        let n = chars[i + 1];
        if n == '#' && i + 8 <= chars.len() && chars[i + 2..i + 8].iter().all(|h| h.is_ascii_hexdigit()) {
            return 8;
        }
        if n.is_ascii_alphanumeric() {
            return 2;
        }
    }
    if c == '<' {
        if let Some(end) = chars[i..].iter().take(64).position(|&x| x == '>') {
            let inner: String = chars[i + 1..i + end].iter().collect();
            let low = inner.to_ascii_lowercase();
            let tag = low.trim_start_matches('/');
            if tag.starts_with('#')
                || ["gradient", "color", "c:", "bold", "b>", "italic", "i>", "reset", "r>", "rainbow", "shadow"]
                    .iter()
                    .any(|t| tag.starts_with(t.trim_end_matches('>')))
            {
                return end + 1;
            }
        }
    }
    0
}

/// Simulate the Java pen over the line prefix (art glyph, shifts, spaces) exactly like KaizerCore does.
pub fn layout_line(line: &str, table: &StripTable) -> LineLayout {
    let chars: Vec<char> = line.chars().collect();
    let mut out = LineLayout::default();
    let mut pen = 0i32;
    let mut text = String::new();
    let mut i = 0;
    let mut in_prefix = true;
    while i < chars.len() {
        let fmt = format_token_len(&chars, i);
        if fmt > 0 {
            text.extend(&chars[i..i + fmt]);
            i += fmt;
            continue;
        }
        let c = chars[i];
        let cp = c as u32;
        if in_prefix {
            if table.parts.contains_key(&cp) {
                if out.part.is_none() {
                    out.part = Some(cp);
                    out.glyph_x = Some(pen);
                }
                pen += table.advance(cp).unwrap_or(0);
            } else if let Some(a) = table.strip.get(&cp) {
                pen += a;
            } else if c == ' ' {
                pen += 4;
            } else {
                in_prefix = false;
                out.text_x = Some(pen);
                text.push(c);
            }
        } else if table.advance(cp).is_none() {
            text.push(c);
        }
        i += 1;
    }
    out.text = text;
    out
}

/* ───────────────────────────── Samples from plugin configs ───────────────────────────── */

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TooltipSample {
    pub id: String,
    pub source: String,
    pub lines: Vec<String>,
}

/// Find `name` + `lore` item definitions (MMOItems `base:`, ItemsAdder `display_name`/`lore`, Nexo/Oraxen
/// `itemname`/`lore`) that use tooltip art glyphs.
pub fn collect_samples(yamls: &[(String, String)], parts: &HashSet<u32>, limit: usize) -> Vec<TooltipSample> {
    fn has_part(s: &str, parts: &HashSet<u32>) -> bool {
        s.chars().any(|c| parts.contains(&(c as u32)))
    }
    fn walk(v: &serde_yaml::Value, key: &str, src: &str, parts: &HashSet<u32>, out: &mut Vec<TooltipSample>, limit: usize) {
        if out.len() >= limit {
            return;
        }
        let Some(map) = v.as_mapping() else {
            return;
        };
        let name = ["name", "display_name", "itemname", "displayname"]
            .iter()
            .find_map(|k| map.get(serde_yaml::Value::String((*k).into())).and_then(|x| x.as_str()));
        let lore: Vec<String> = map
            .get(serde_yaml::Value::String("lore".into()))
            .and_then(|x| x.as_sequence())
            .map(|s| s.iter().filter_map(|l| l.as_str().map(str::to_string)).collect())
            .unwrap_or_default();
        if let Some(n) = name {
            if has_part(n, parts) || lore.iter().any(|l| has_part(l, parts)) {
                let mut lines = vec![n.to_string()];
                lines.extend(lore);
                out.push(TooltipSample { id: key.to_string(), source: src.to_string(), lines });
                return;
            }
        }
        for (k, child) in map {
            let k = k.as_str().unwrap_or("");
            let next = if k == "base" || k.is_empty() { key } else { k };
            walk(child, next, src, parts, out, limit);
        }
    }
    let mut out = Vec::new();
    if parts.is_empty() {
        return out;
    }
    for (path, text) in yamls {
        if !text.chars().any(|c| parts.contains(&(c as u32))) {
            continue;
        }
        if let Ok(doc) = serde_yaml::from_str::<serde_yaml::Value>(text) {
            walk(&doc, "", path, parts, &mut out, limit);
        }
        if out.len() >= limit {
            break;
        }
    }
    out
}

fn mode<I: Iterator<Item = i32>>(it: I) -> Option<i32> {
    let mut counts: BTreeMap<i32, usize> = BTreeMap::new();
    for v in it {
        *counts.entry(v).or_default() += 1;
    }
    counts.into_iter().max_by_key(|(v, n)| (*n, -v.abs())).map(|(v, _)| v)
}

/// Per-part most common Java glyph x and the most common text x across all sample lines.
pub fn measure_samples(samples: &[TooltipSample], table: &StripTable) -> (HashMap<u32, i32>, Option<i32>) {
    let mut glyph_xs: HashMap<u32, Vec<i32>> = HashMap::new();
    let mut text_xs = Vec::new();
    for s in samples {
        for l in &s.lines {
            let lay = layout_line(l, table);
            if let (Some(cp), Some(x)) = (lay.part, lay.glyph_x) {
                glyph_xs.entry(cp).or_default().push(x);
                if let Some(tx) = lay.text_x {
                    text_xs.push(tx);
                }
            }
        }
    }
    let gx = glyph_xs.into_iter().filter_map(|(cp, v)| mode(v.into_iter()).map(|m| (cp, m))).collect();
    (gx, mode(text_xs.into_iter()))
}

/// Detect tooltip parts from the pack and build a ready-to-export config.
pub fn auto_config(fonts: &BTreeMap<u32, FontGlyph>, space: &HashMap<char, i32>, yamls: &[(String, String)]) -> TooltipConfig {
    let mut cfg = TooltipConfig::default();
    for g in fonts.values().filter(|g| is_part_candidate(g)).take(MAX_PARTS) {
        cfg.parts.push(TooltipPartCfg { codepoint: g.codepoint, enabled: true, glyph_x: None, role: guess_role(&g.name) });
    }
    let table = StripTable::build(&cfg, fonts, space);
    let ids: HashSet<u32> = table.parts.keys().copied().collect();
    let samples = collect_samples(yamls, &ids, 400);
    let (gx, tx) = measure_samples(&samples, &table);
    let common_x = mode(gx.values().copied());
    for p in &mut cfg.parts {
        p.glyph_x = gx.get(&p.codepoint).copied().or(common_x);
    }
    cfg.text_x = tx;
    let longest = samples.iter().map(|s| s.lines.len() as u32).max().unwrap_or(0);
    cfg.rows = (longest + 8).clamp(d_rows(), 40);
    cfg.enabled = !cfg.parts.is_empty();
    cfg.initialized = true;
    cfg
}

/* ───────────────────────────── Resolved layout ───────────────────────────── */

#[derive(Debug, Clone)]
pub struct ResolvedPart {
    pub codepoint: u32,
    pub id: u32,
    pub code: String,
    pub glyph_x: i32,
    pub glyph: FontGlyph,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CanvasBox {
    pub left: i32,
    pub top: i32,
    pub width: i32,
    pub height: i32,
    pub scale: u32,
}

pub struct Resolved {
    pub parts: Vec<ResolvedPart>,
    pub canvas: CanvasBox,
    pub text_x: i32,
    pub rows: u32,
}

/// Two-digit code of a part id (`00` = no art on that row).
pub fn id_code(id: u32) -> String {
    format!("{:02}", id.min(99))
}

pub fn resolve(cfg: &TooltipConfig, fonts: &BTreeMap<u32, FontGlyph>) -> Option<Resolved> {
    let mut parts = Vec::new();
    for p in cfg.parts.iter().filter(|p| p.enabled) {
        let Some(g) = fonts.get(&p.codepoint) else {
            continue;
        };
        if parts.len() >= MAX_PARTS {
            break;
        }
        let id = parts.len() as u32 + 1;
        parts.push(ResolvedPart {
            codepoint: p.codepoint,
            id,
            code: id_code(id),
            glyph_x: p.glyph_x.unwrap_or(0),
            glyph: g.clone(),
        });
    }
    if parts.is_empty() {
        return None;
    }
    let shadow = if cfg.bake_shadow { 1 } else { 0 };
    let left = parts.iter().map(|p| p.glyph_x).min().unwrap_or(0);
    let top = parts.iter().map(|p| p.glyph.top()).min().unwrap_or(0);
    let right = parts.iter().map(|p| p.glyph_x + p.glyph.scaled_width() + shadow).max().unwrap_or(1);
    let bottom = parts.iter().map(|p| p.glyph.top() + p.glyph.height + shadow).max().unwrap_or(1);
    let scale = parts
        .iter()
        .map(|p| (p.glyph.cell.height() as f32 / p.glyph.height.max(1) as f32).ceil() as u32)
        .max()
        .unwrap_or(1)
        .clamp(1, 4);
    Some(Resolved {
        parts,
        canvas: CanvasBox { left, top, width: (right - left).max(1), height: (bottom - top).max(1), scale },
        text_x: cfg.text_x.unwrap_or(0),
        rows: cfg.rows.clamp(1, MAX_ROWS),
    })
}

fn blend_over(dst: &mut Rgba<u8>, src: [u8; 4]) {
    let sa = src[3] as f32 / 255.0;
    if sa <= 0.0 {
        return;
    }
    let da = dst[3] as f32 / 255.0;
    let oa = sa + da * (1.0 - sa);
    for i in 0..3 {
        let c = (src[i] as f32 * sa + dst[i] as f32 * da * (1.0 - sa)) / oa.max(1e-6);
        dst[i] = c.round().clamp(0.0, 255.0) as u8;
    }
    dst[3] = (oa * 255.0).round() as u8;
}

/// Bake one part onto the shared canvas: Java drop shadow (`(rgb & 0xFCFCFC) >> 2` at +1,+1) then the art.
pub fn compose_part(p: &ResolvedPart, canvas: &CanvasBox, shadow: bool) -> RgbaImage {
    let s = canvas.scale;
    let mut img = RgbaImage::new(canvas.width as u32 * s, canvas.height as u32 * s);
    let dw = (p.glyph.scaled_width().max(1) as u32) * s;
    let dh = (p.glyph.height.max(1) as u32) * s;
    let art = imageops::resize(&p.glyph.cell, dw, dh, imageops::FilterType::Nearest);
    let ox = ((p.glyph_x - canvas.left) as u32) * s;
    let oy = ((p.glyph.top() - canvas.top) as u32) * s;
    let mut draw = |dx: u32, dy: u32, dark: bool| {
        for (x, y, px) in art.enumerate_pixels() {
            if px[3] == 0 {
                continue;
            }
            let (tx, ty) = (x + dx, y + dy);
            if tx >= img.width() || ty >= img.height() {
                continue;
            }
            let c = if dark {
                [(px[0] & 0xFC) >> 2, (px[1] & 0xFC) >> 2, (px[2] & 0xFC) >> 2, px[3]]
            } else {
                px.0
            };
            blend_over(img.get_pixel_mut(tx, ty), c);
        }
    };
    if shadow {
        draw(ox + s, oy + s, true);
    }
    draw(ox, oy, false);
    img
}

/// Java tooltip background + gradient frame as a 5x64 nine-slice (slice 2): corners cut like Java, the
/// stretched edge columns keep the vertical frame gradient.
pub fn java_background_png() -> RgbaImage {
    let (w, h) = (5u32, 64u32);
    let mut img = RgbaImage::new(w, h);
    let lerp = |t: f32| -> [u8; 4] {
        let mut c = [0u8; 4];
        for i in 0..4 {
            c[i] = (JAVA_BORDER_TOP[i] as f32 + (JAVA_BORDER_BOTTOM[i] as f32 - JAVA_BORDER_TOP[i] as f32) * t).round() as u8;
        }
        c
    };
    for y in 0..h {
        for x in 0..w {
            let outer_x = x == 0 || x == w - 1;
            let outer_y = y == 0 || y == h - 1;
            if outer_x && outer_y {
                continue;
            }
            let px = img.get_pixel_mut(x, y);
            *px = Rgba(JAVA_BG);
            if outer_x || outer_y {
                continue;
            }
            if y == 1 {
                blend_over(px, JAVA_BORDER_TOP);
            } else if y == h - 2 {
                blend_over(px, JAVA_BORDER_BOTTOM);
            } else if x == 1 || x == w - 2 {
                blend_over(px, lerp((y - 2) as f32 / (h - 5) as f32));
            }
        }
    }
    img
}

fn png_bytes(img: &RgbaImage) -> Vec<u8> {
    let mut out = Vec::new();
    let _ = image::DynamicImage::ImageRgba8(img.clone())
        .write_to(&mut std::io::Cursor::new(&mut out), image::ImageFormat::Png);
    out
}

pub fn data_url(img: &RgbaImage) -> String {
    format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(png_bytes(img)))
}

/* ───────────────────────────── JSON UI ───────────────────────────── */

fn row_top(cfg: &TooltipConfig, k: u32) -> i32 {
    if k == 0 {
        0
    } else {
        cfg.first_line_gap + cfg.line_height * k as i32
    }
}

fn clean_prefix_expr(rows: u32) -> String {
    let m = PREFIX_SLACK + SENTINEL_BYTES + ROW_BYTES * rows as usize;
    let mut e = format!("('%.{}s' * #kz_raw)", m);
    for c in STRIP_CODES.chars() {
        e.push_str(&format!(" - '§{}'", c));
    }
    format!("({})", e)
}

/// The two `§`-digit codes of row k (`'§1§2'`), cut by byte slicing from `#kz_cln`, the cleaned header.
///
/// Tested in game: the one-expression form (cleaned header computed twice inline, ~650 chars) comes out
/// blank, while the cleaned header alone (~330 chars) evaluates fine. So the cleaned header is first stored
/// in its own property by a binding of its own ([`row_chain_bindings`]) and the slicing stays short.
pub fn row_code_expr(k: u32) -> String {
    let s = SENTINEL_BYTES + ROW_BYTES * k as usize;
    let e = s + ROW_BYTES;
    format!("(('%.{}s' * #kz_cln) - ('%.{}s' * #kz_cln))", e, s)
}

/// Bindings that end with `target` = `final_expr`, which may read `#kz_code` (the row's `§`-digit codes).
/// Order matters: each view binding reads the property the one before it wrote.
fn row_chain_bindings(rows: u32, code_expr: &str, final_expr: &str, target: &str, condition: &str) -> Vec<Value> {
    vec![
        src_binding(condition),
        json!({ "binding_type": "view", "source_property_name": clean_prefix_expr(rows), "target_property_name": "#kz_cln", "binding_condition": condition }),
        json!({ "binding_type": "view", "source_property_name": code_expr, "target_property_name": "#kz_code", "binding_condition": condition }),
        json!({ "binding_type": "view", "source_property_name": final_expr, "target_property_name": target, "binding_condition": condition }),
    ]
}

/// `textures/kz_tt/pNN` from `#kz_code`. `§` is removed after joining the path: a bare digit string ("12")
/// turns into a number on Bedrock and the string concatenation then fails.
fn row_texture_from_code() -> String {
    format!("(('{}/p' + #kz_code) - '§')", TEX_DIR)
}

fn has_header_expr(prop: &str) -> String {
    format!("(not ((('%.{n}s' * {p}) - '{s}') = ('%.{n}s' * {p})))", n = PREFIX_SLACK, p = prop, s = SENTINEL)
}

fn no_header_expr(prop: &str) -> String {
    format!("((('%.{n}s' * {p}) - '{s}') = ('%.{n}s' * {p}))", n = PREFIX_SLACK, p = prop, s = SENTINEL)
}

fn src_binding(condition: &str) -> Value {
    json!({
        "binding_type": "$kz_src_type",
        "binding_name": "$kz_src_name",
        "binding_name_override": "#kz_raw",
        "binding_collection_name": "$item_collection_name",
        "binding_condition": condition
    })
}

/// Global-scope binding for Bedrock Mobile touch (`selected_item_details` has no `$item_collection_name`).
fn src_binding_global(condition: &str) -> Value {
    json!({
        "binding_type": "global",
        "binding_name": "#selected_hover_text",
        "binding_name_override": "#kz_raw",
        "binding_condition": condition
    })
}

fn row_chain_bindings_global(rows: u32, code_expr: &str, final_expr: &str, target: &str, condition: &str) -> Vec<Value> {
    vec![
        src_binding_global(condition),
        json!({ "binding_type": "view", "source_property_name": clean_prefix_expr(rows), "target_property_name": "#kz_cln", "binding_condition": condition }),
        json!({ "binding_type": "view", "source_property_name": code_expr, "target_property_name": "#kz_code", "binding_condition": condition }),
        json!({ "binding_type": "view", "source_property_name": final_expr, "target_property_name": target, "binding_condition": condition }),
    ]
}

/// All `ui/ui_common.json` (`namespace: common`) elements for the tooltip.
pub fn build_ui_common(cfg: &TooltipConfig, r: &Resolved) -> Map<String, Value> {
    let mut ui = Map::new();
    let pitch = cfg.line_height;
    let line1 = row_top(cfg, 1);
    let clip1_top = line1 - 1;

    ui.insert("kz_tt_row".into(), json!({
        "type": "image",
        // Must reference the bound property: a literal texture is never replaced by the view binding below
        "texture": "#texture",
        "size": [r.canvas.width, r.canvas.height],
        "anchor_from": "top_left",
        "anchor_to": "top_left",
        "layer": 2,
        "allow_clipping": false,
        "$kz_row_code|default": row_code_expr(0),
        "bindings": row_chain_bindings(r.rows, "$kz_row_code", &row_texture_from_code(), "#texture", "always_when_visible")
    }));
    ui.insert("kz_tt_text".into(), json!({
        "type": "label",
        "text": "#kz_raw",
        "color": [1.0, 1.0, 1.0],
        "shadow": true,
        "localize": false,
        "line_padding": cfg.line_padding,
        "size": ["default", "default"],
        "anchor_from": "top_left",
        "anchor_to": "top_left",
        "layer": 1,
        // Must stay clippable: every instance sits in a clip panel (kz_c0 = name row only, kz_c1 = rows >= 1,
        // kz_measure_clip). Tested in game: with "allow_clipping": false the label ignored its clip panel, so
        // kz_t0 drew ALL lines and kz_t1 drew them again first_line_gap px lower (the 2px "doubled" text).
        // The clip panels themselves keep allow_clipping false, so the card still escapes the container's clip.
        "allow_clipping": true,
        "bindings": [src_binding("always_when_visible")]
    }));
    ui.insert("kz_tt_clip".into(), json!({
        "type": "panel",
        "clips_children": true,
        "anchor_from": "top_left",
        "anchor_to": "top_left",
        "layer": 4,
        "allow_clipping": false
    }));
    // The background is sized by a copy of the text. Tested in game: `alpha: 0` does not hide a label, so the
    // copy is drawn. It is placed so that its lines from row 1 on fall exactly on `kz_t1`'s lines, and its name
    // line (which sits higher than row 1 by the gap) is clipped away; nothing shows twice.
    let hidden_top = pitch - 1;
    ui.insert("kz_tt_bg".into(), json!({
        "type": "image",
        "texture": format!("{}/bg", TEX_DIR),
        "size": [
            format!("100%c + {}px", 8 + r.text_x.max(0)),
            format!("100%c + {}px", 8 + cfg.first_line_gap + hidden_top)
        ],
        "offset": [-4, -4],
        "anchor_from": "top_left",
        "anchor_to": "top_left",
        "layer": 1,
        "allow_clipping": false,
        "controls": [
            { "kz_measure_clip": {
                "type": "panel",
                "clips_children": true,
                "allow_clipping": false,
                "size": ["100%c", format!("100%c - {}px", hidden_top)],
                "offset": [4 + r.text_x.max(0), 4 + cfg.text_y + cfg.first_line_gap + hidden_top],
                "anchor_from": "top_left",
                "anchor_to": "top_left",
                "controls": [
                    { "kz_measure@common.kz_tt_text": { "offset": [0, -hidden_top], "alpha": 0.0 } }
                ]
            } }
        ]
    }));

    let mut controls: Vec<Value> = Vec::new();
    if cfg.java_background {
        controls.push(json!({ "kz_bg@common.kz_tt_bg": {} }));
    }
    for k in 0..r.rows {
        let mut row = Map::new();
        row.insert("offset".into(), json!([r.canvas.left, row_top(cfg, k) + r.canvas.top]));
        row.insert("$kz_row_code".into(), json!(row_code_expr(k)));
        let mut wrap = Map::new();
        wrap.insert(format!("kz_r{}@common.kz_tt_row", k), Value::Object(row));
        controls.push(Value::Object(wrap));
    }
    controls.push(json!({ "kz_c0@common.kz_tt_clip": {
        "size": [480, pitch],
        "offset": [r.text_x, cfg.text_y],
        "controls": [ { "kz_t0@common.kz_tt_text": { "offset": [0, 0] } } ]
    }}));
    controls.push(json!({ "kz_c1@common.kz_tt_clip": {
        "size": [480, pitch * r.rows as i32 + 16],
        "offset": [r.text_x, cfg.text_y + clip1_top],
        "controls": [ { "kz_t1@common.kz_tt_text": { "offset": [0, line1 - pitch - clip1_top] } } ]
    }}));

    let mut root_bindings = vec![src_binding("always")];
    if cfg.debug {
        // Always visible; two lines with every § removed: the first 160 chars of the raw text and the
        // 48-unit window the header check reads (shows the client/Geyser prefix and how %.Ns counts).
        let dbg = |k: &str, expr: String, y: i32, color: [f32; 3]| {
            let mut m = Map::new();
            m.insert(format!("kz_dbg_{}", k), json!({
                "type": "label",
                "text": "#kz_dbg",
                "color": color,
                "shadow": true,
                "localize": false,
                "layer": 30,
                "max_size": [400, 40],
                "size": ["default", "default"],
                "anchor_from": "top_left",
                "anchor_to": "top_left",
                "offset": [0, y],
                "bindings": [
                    src_binding("always"),
                    { "binding_type": "view", "source_property_name": expr, "target_property_name": "#kz_dbg", "binding_condition": "always" }
                ]
            }));
            Value::Object(m)
        };
        // Spaced for wrapping: RAW takes up to 4 lines, CLN up to 2.
        controls.push(dbg("raw", "('RAW:' + ('%.160s' * (#kz_raw - '§')))".into(), -160, [1.0, 1.0, 0.3]));
        controls.push(dbg("win", format!("('W{}:' + (('%.{}s' * #kz_raw) - '§'))", PREFIX_SLACK, PREFIX_SLACK), -116, [0.4, 1.0, 1.0]));
        controls.push(dbg("cln", format!("('CLN:' + ({} - '§'))", clean_prefix_expr(r.rows)), -100, [0.5, 1.0, 0.5]));
        // Row 0 and row 1 through the same binding chain the art rows use: codes, then the texture path
        let chain_dbg = |k: &str, row: u32, final_expr: String, y: i32| {
            let mut m = Map::new();
            m.insert(format!("kz_dbg_{}", k), json!({
                "type": "label", "text": "#kz_dbg", "color": [1.0, 0.6, 1.0], "shadow": true, "localize": false,
                "layer": 30, "max_size": [400, 20], "size": ["default", "default"],
                "anchor_from": "top_left", "anchor_to": "top_left", "offset": [0, y],
                "bindings": row_chain_bindings(r.rows, &row_code_expr(row), &final_expr, "#kz_dbg", "always")
            }));
            Value::Object(m)
        };
        controls.push(chain_dbg("row0", 0, format!("(('ROW0:' + #kz_code + ' TEX:{}/p' + #kz_code) - '§')", TEX_DIR), -66));
        controls.push(chain_dbg("row1", 1, format!("(('ROW1:' + #kz_code + ' TEX:{}/p' + #kz_code) - '§')", TEX_DIR), -54));
        // Image probes to the right of the text lines: 1 literal texture (proved OK), 2 view binding of a
        // fixed path to #texture that re-runs with #kz_raw (bindings on constants never fire), 3 a real art
        // row (row 0 through the binding chain).
        let probe_tex = format!("(('{}/p12' + #kz_raw) - #kz_raw)", TEX_DIR);
        let tag = |n: u32, y: i32| {
            let mut m = Map::new();
            m.insert(format!("kz_dbg_tag{}", n), json!({
                "type": "label", "text": n.to_string(), "color": [1.0, 1.0, 0.3], "shadow": true,
                "localize": false, "layer": 30, "anchor_from": "top_left", "anchor_to": "top_left",
                "offset": [404, y + 8]
            }));
            Value::Object(m)
        };
        let probe_view = |n: u32, y: i32, src: String| {
            let mut m = Map::new();
            m.insert(format!("kz_dbg_img{}", n), json!({
                "type": "image", "texture": "#texture", "size": [r.canvas.width, r.canvas.height],
                "anchor_from": "top_left", "anchor_to": "top_left", "layer": 30, "offset": [412, y],
                "bindings": [
                    src_binding("always"),
                    { "binding_type": "view", "source_property_name": src, "target_property_name": "#texture", "binding_condition": "always" }
                ]
            }));
            Value::Object(m)
        };
        let mut lit = Map::new();
        lit.insert("kz_dbg_img1".into(), json!({
            "type": "image", "texture": format!("{}/p12", TEX_DIR), "size": [r.canvas.width, r.canvas.height],
            "anchor_from": "top_left", "anchor_to": "top_left", "layer": 30, "offset": [412, -120]
        }));
        controls.push(Value::Object(lit));
        controls.push(tag(1, -120));
        controls.push(probe_view(2, -90, probe_tex));
        controls.push(tag(2, -90));
        let mut real_row = Map::new();
        real_row.insert("kz_dbg_img3@common.kz_tt_row".into(), json!({
            "offset": [412, -60], "layer": 30, "$kz_row_code": row_code_expr(0)
        }));
        controls.push(Value::Object(real_row));
        controls.push(tag(3, -60));
    } else {
        root_bindings.push(json!({ "binding_type": "view", "source_property_name": has_header_expr("#kz_raw"), "target_property_name": "#visible", "binding_condition": "always" }));
    }
    ui.insert("kz_tt_root".into(), json!({
        "type": "panel",
        "size": [1, 1],
        "layer": 60,
        "visible": false,
        "allow_clipping": false,
        "anchor_from": "top_left",
        "anchor_to": "top_left",
        "$kz_src_type|default": "collection",
        "$kz_src_name|default": "#hover_text",
        "$kz_follow|default": true,
        "follows_cursor": "$kz_follow",
        "offset": cfg.cursor_offset,
        "bindings": root_bindings,
        "controls": controls
    }));

    // Vanilla hover control of every container slot (`container_slot_button_prototype.hover_control`)
    // with the vanilla tooltip hidden for rewritten items.
    ui.insert("highlight_slot_panel".into(), json!({
        "type": "panel",
        "controls": [
            {
                "highlight@common.highlight_slot": {
                    // Tested in game: `#visible` bound on the hover_text custom renderer itself does not hide
                    // it (the vanilla box still drew under the card), so the renderer sits in a panel whose
                    // visibility is bound instead; a hidden parent never renders its children.
                    "controls": [
                        {
                            "kz_vanilla_tt": {
                                "type": "panel",
                                "allow_clipping": false,
                                "bindings": [
                                    {
                                        "binding_type": "collection",
                                        "binding_name": "#hover_text",
                                        "binding_name_override": "#kz_raw",
                                        "binding_collection_name": "$item_collection_name",
                                        "binding_condition": "always"
                                    },
                                    { "binding_type": "view", "source_property_name": no_header_expr("#kz_raw"), "target_property_name": "#visible", "binding_condition": "always" }
                                ],
                                "controls": [
                                    {
                                        "hover_text@common.hover_text": {
                                            "layer": 29,
                                            "$hover_text_binding_name|default": "#hover_text",
                                            "bindings": [
                                                {
                                                    "binding_name": "$hover_text_binding_name",
                                                    "binding_name_override": "#hover_text",
                                                    "binding_type": "collection",
                                                    "binding_collection_name": "$item_collection_name"
                                                }
                                            ]
                                        }
                                    }
                                ]
                            }
                        }
                    ],
                    "bindings": [ { "binding_name": "#show_persistent_bundle_hover_text", "binding_name_override": "#visible" } ]
                }
            },
            {
                "white_border@common.white_border_slot": {
                    "bindings": [ { "binding_name": "#show_persistent_bundle_hover_text", "binding_name_override": "#visible" } ]
                }
            },
            { "kz_tt@common.kz_tt_root": {} }
        ]
    }));

    if cfg.touch {
        // Dedicated global-scope touch tooltip controls (no binding_collection_name: Bedrock ignores global bindings that carry an unresolved $item_collection_name, which caused kz_tt_root to stay visible on non-custom items on mobile!)
        ui.insert("kz_tt_row_g".into(), json!({
            "type": "image",
            "texture": "#texture",
            "size": [r.canvas.width, r.canvas.height],
            "anchor_from": "top_left",
            "anchor_to": "top_left",
            "layer": 2,
            "allow_clipping": false,
            "$kz_row_code|default": row_code_expr(0),
            "bindings": row_chain_bindings_global(r.rows, "$kz_row_code", &row_texture_from_code(), "#texture", "always_when_visible")
        }));
        ui.insert("kz_tt_text_g".into(), json!({
            "type": "label",
            "text": "#kz_raw",
            "color": [1.0, 1.0, 1.0],
            "shadow": true,
            "localize": false,
            "line_padding": cfg.line_padding,
            "size": ["default", "default"],
            "anchor_from": "top_left",
            "anchor_to": "top_left",
            "layer": 1,
            "allow_clipping": true,
            "bindings": [src_binding_global("always_when_visible")]
        }));
        ui.insert("kz_tt_bg_g".into(), json!({
            "type": "image",
            "texture": format!("{}/bg", TEX_DIR),
            "size": [
                format!("100%c + {}px", 8 + r.text_x.max(0)),
                format!("100%c + {}px", 8 + cfg.first_line_gap + hidden_top)
            ],
            "offset": [-4, -4],
            "anchor_from": "top_left",
            "anchor_to": "top_left",
            "layer": 1,
            "allow_clipping": false,
            "controls": [
                { "kz_measure_clip": {
                    "type": "panel",
                    "clips_children": true,
                    "allow_clipping": false,
                    "size": ["100%c", format!("100%c - {}px", hidden_top)],
                    "offset": [4 + r.text_x.max(0), 4 + cfg.text_y + cfg.first_line_gap + hidden_top],
                    "anchor_from": "top_left",
                    "anchor_to": "top_left",
                    "controls": [
                        { "kz_measure@common.kz_tt_text_g": { "offset": [0, -hidden_top], "alpha": 0.0 } }
                    ]
                } }
            ]
        }));
        let mut g_controls: Vec<Value> = Vec::new();
        if cfg.java_background {
            g_controls.push(json!({ "kz_bg@common.kz_tt_bg_g": {} }));
        }
        for k in 0..r.rows {
            let mut m = Map::new();
            m.insert(format!("kz_r{}@common.kz_tt_row_g", k), json!({
                "offset": [r.canvas.left, row_top(cfg, k) + r.canvas.top],
                "$kz_row_code": row_code_expr(k)
            }));
            g_controls.push(Value::Object(m));
        }
        g_controls.push(json!({
            "kz_c0@common.kz_tt_clip": {
                "size": [480, pitch],
                "offset": [r.text_x, cfg.text_y],
                "controls": [ { "kz_t0@common.kz_tt_text_g": { "offset": [0, 0] } } ]
            }
        }));
        g_controls.push(json!({
            "kz_c1@common.kz_tt_clip": {
                "size": [480, (r.rows as i32) * pitch + 16],
                "offset": [r.text_x, clip1_top],
                "controls": [ { "kz_t1@common.kz_tt_text_g": { "offset": [0, -hidden_top] } } ]
            }
        }));
        ui.insert("kz_tt_root_g".into(), json!({
            "type": "panel",
            "size": [1, 1],
            "layer": 60,
            "visible": false,
            "allow_clipping": false,
            "anchor_from": "top_left",
            "anchor_to": "top_left",
            "offset": cfg.touch_offset,
            "bindings": [
                src_binding_global("always"),
                { "binding_type": "view", "source_property_name": has_header_expr("#kz_raw"), "target_property_name": "#visible", "binding_condition": "always" }
            ],
            "controls": g_controls
        }));
        ui.insert("selected_item_details".into(), json!({
            "type": "panel",
            "anchor_to": "bottom_middle",
            "anchor_from": "bottom_middle",
            "size": ["100%c", "100%c"],
            "offset": "$offset",
            "layer": 30,
            "$offset|default": [0, "-16px"],
            "$alpha_anim|default": "@common.anim_item_details_alpha",
            "controls": [
                { "item_panel_image@common.item_panel_image": {} },
                { "kz_tt@common.kz_tt_root_g": {} }
            ],
            "bindings": [ { "binding_name": "#recipe_details_label", "binding_name_override": "#visible" } ]
        }));
        ui.insert("item_panel_image".into(), json!({
            "type": "image",
            "size": ["100%c + 8px", "100%c + 8px"],
            "layer": 30,
            "alpha": "$alpha_anim",
            "texture": "textures/ui/purpleBorder",
            "controls": [ { "item_text_label@common.item_text_label": {} } ],
            "bindings": [
                { "binding_name": "#selected_hover_text" },
                { "binding_type": "view", "source_property_name": no_header_expr("#selected_hover_text"), "target_property_name": "#visible" }
            ]
        }));
    }
    ui
}

/// KaizerCore `BedrockTooltipBridge` manifest (shipped inside the `.mcpack`, read from Geyser's `packs/`).
pub fn build_manifest(cfg: &TooltipConfig, r: &Resolved, table: &StripTable) -> Value {
    let parts: Vec<Value> = r
        .parts
        .iter()
        .map(|p| json!({ "cp": p.codepoint, "id": p.id, "code": p.code, "advance": p.glyph.advance, "name": p.glyph.name }))
        .collect();
    let mut strip: Vec<(u32, i32)> = table.strip.iter().map(|(&c, &a)| (c, a)).collect();
    strip.sort();
    json!({
        "version": 2,
        "sentinel": SENTINEL,
        "rows": r.rows,
        "textX": r.text_x,
        "spaceWidth": cfg.space_width.max(1),
        "parts": parts,
        "strip": strip.iter().map(|(c, a)| json!({ "cp": c, "advance": a })).collect::<Vec<_>>(),
    })
}

pub fn controls_per_slot(cfg: &TooltipConfig) -> u32 {
    cfg.rows.clamp(1, MAX_ROWS) + 6 + if cfg.java_background { 2 } else { 0 }
}

/// Remove every tooltip output from the pack (before a rebuild or when disabled).
pub fn remove_from_pack(rp: &mut indexmap::IndexMap<String, Vec<u8>>) {
    rp.retain(|k, _| !k.starts_with(&format!("{}/", TEX_DIR)) && k != MANIFEST_PATH);
    if let Some(bytes) = rp.get(UI_COMMON_PATH) {
        if let Ok(Value::Object(mut obj)) = serde_json::from_slice::<Value>(bytes) {
            for k in OWNED_KEYS {
                obj.remove(*k);
            }
            if obj.keys().all(|k| k == "namespace") {
                rp.shift_remove(UI_COMMON_PATH);
            } else if let Ok(b) = serde_json::to_vec_pretty(&Value::Object(obj)) {
                rp.insert(UI_COMMON_PATH.into(), b);
            }
        }
    }
}

/// Write the tooltip textures, `ui/ui_common.json` elements (merged with other J2B overrides such as the
/// custom Elytra slot icon) and `kaizer_tooltips.json`. Returns the number of baked parts.
pub fn apply_to_pack(
    rp: &mut indexmap::IndexMap<String, Vec<u8>>,
    cfg: &TooltipConfig,
    fonts: &BTreeMap<u32, FontGlyph>,
    space: &HashMap<char, i32>,
) -> usize {
    remove_from_pack(rp);
    if !cfg.enabled {
        return 0;
    }
    let Some(r) = resolve(cfg, fonts) else {
        return 0;
    };
    for p in &r.parts {
        rp.insert(format!("{}/p{}.png", TEX_DIR, p.code), png_bytes(&compose_part(p, &r.canvas, cfg.bake_shadow)));
    }
    rp.insert(format!("{}/p00.png", TEX_DIR), png_bytes(&RgbaImage::new(1, 1)));
    rp.insert(format!("{}/bg.png", TEX_DIR), png_bytes(&java_background_png()));
    rp.insert(
        format!("{}/bg.json", TEX_DIR),
        serde_json::to_vec_pretty(&json!({ "nineslice_size": 2, "base_size": [5, 64] })).unwrap_or_default(),
    );

    let mut obj = rp
        .get(UI_COMMON_PATH)
        .and_then(|b| serde_json::from_slice::<Value>(b).ok())
        .and_then(|v| v.as_object().cloned())
        .unwrap_or_default();
    obj.insert("namespace".into(), json!("common"));
    obj.extend(build_ui_common(cfg, &r));
    if let Ok(b) = serde_json::to_vec_pretty(&Value::Object(obj)) {
        rp.insert(UI_COMMON_PATH.into(), b);
    }
    let table = StripTable::build(cfg, fonts, space);
    if let Ok(b) = serde_json::to_vec_pretty(&build_manifest(cfg, &r, &table)) {
        rp.insert(MANIFEST_PATH.into(), b);
    }
    r.parts.len()
}

/// Every codepoint the tooltip removes on Bedrock (art + shifts): kept out of the Emoji glyph sheets so
/// Bedrock language pages (U+B0xx is Hangul) stay untouched.
pub fn owned_codepoints(cfg: &TooltipConfig, fonts: &BTreeMap<u32, FontGlyph>, space: &HashMap<char, i32>) -> HashSet<u32> {
    if !cfg.enabled {
        return HashSet::new();
    }
    let t = StripTable::build(cfg, fonts, space);
    t.parts.keys().chain(t.strip.keys()).copied().collect()
}

/* ───────────────────────────── Studio tab payload ───────────────────────────── */

pub fn ui_payload(
    cfg: &TooltipConfig,
    fonts: &BTreeMap<u32, FontGlyph>,
    space: &HashMap<char, i32>,
    yamls: &[(String, String)],
) -> Value {
    let table = StripTable::build(cfg, fonts, space);
    let mut auto_cfg = cfg.clone();
    for p in &mut auto_cfg.parts {
        p.enabled = true;
    }
    let all_table = StripTable::build(&auto_cfg, fonts, space);
    let all_ids: HashSet<u32> = all_table.parts.keys().copied().collect();
    let samples = collect_samples(yamls, &all_ids, 120);
    let (auto_gx, auto_tx) = measure_samples(&samples, &all_table);
    let resolved = resolve(cfg, fonts);

    let candidates: HashSet<u32> = fonts.values().filter(|g| is_part_candidate(g)).map(|g| g.codepoint).collect();
    let mut listed: Vec<u32> = cfg.parts.iter().map(|p| p.codepoint).collect();
    for cp in &candidates {
        if !listed.contains(cp) {
            listed.push(*cp);
        }
    }
    let parts: Vec<Value> = listed
        .iter()
        .filter_map(|cp| fonts.get(cp).map(|g| (cp, g)))
        .map(|(cp, g)| {
            let pc = cfg.parts.iter().find(|p| p.codepoint == *cp);
            let rp = resolved.as_ref().and_then(|r| r.parts.iter().find(|p| p.codepoint == *cp));
            json!({
                "codepoint": cp,
                "hex": format!("U+{:04X}", cp),
                "ch": char::from_u32(*cp).map(|c| c.to_string()).unwrap_or_default(),
                "name": g.name,
                "source": g.source,
                "role": pc.map(|p| p.role.clone()).unwrap_or_else(|| guess_role(&g.name)),
                "configured": pc.is_some(),
                "enabled": pc.map(|p| p.enabled).unwrap_or(false),
                "glyphX": pc.and_then(|p| p.glyph_x),
                "autoGlyphX": auto_gx.get(cp),
                "advance": g.advance,
                "height": g.height,
                "ascent": g.ascent,
                "top": g.top(),
                "width": g.scaled_width(),
                "cellW": g.cell.width(),
                "cellH": g.cell.height(),
                "code": rp.map(|p| p.code.clone()),
                "dataUrl": data_url(&g.cell),
                "canvasUrl": rp.zip(resolved.as_ref()).map(|(p, r)| data_url(&compose_part(p, &r.canvas, cfg.bake_shadow))),
            })
        })
        .collect();

    let sample_out: Vec<Value> = samples
        .iter()
        .map(|s| {
            json!({
                "id": s.id,
                "source": s.source,
                "lines": s.lines.iter().map(|l| layout_line(l, &table)).collect::<Vec<_>>(),
            })
        })
        .collect();

    let mut ui_preview = String::new();
    if let Some(r) = &resolved {
        let mut ui = build_ui_common(cfg, r);
        if let Some(Value::Object(root)) = ui.get_mut("kz_tt_root") {
            if let Some(Value::Array(c)) = root.get_mut("controls") {
                let n = c.len();
                if n > 6 {
                    let keep_tail = c.split_off(n - 2);
                    c.truncate(if cfg.java_background { 3 } else { 2 });
                    c.push(json!(format!("... {} more rows ...", r.rows.saturating_sub(2))));
                    c.extend(keep_tail);
                }
            }
        }
        ui_preview = serde_json::to_string_pretty(&Value::Object(ui)).unwrap_or_default();
    }

    json!({
        "config": cfg,
        "parts": parts,
        "shiftCount": fonts.values().filter(|g| g.is_shift()).count() + space.keys().filter(|c| **c != ' ').count(),
        "samples": sample_out,
        "autoTextX": auto_tx,
        "canvas": resolved.as_ref().map(|r| &r.canvas),
        "textX": resolved.as_ref().map(|r| r.text_x),
        "rows": resolved.as_ref().map(|r| r.rows),
        "controlsPerSlot": controls_per_slot(cfg),
        "backgroundUrl": data_url(&java_background_png()),
        "uiPreview": ui_preview,
        "manifestPreview": resolved
            .as_ref()
            .map(|r| serde_json::to_string_pretty(&build_manifest(cfg, r, &table)).unwrap_or_default()),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn opaque(w: u32, h: u32) -> RgbaImage {
        RgbaImage::from_pixel(w, h, Rgba([255, 255, 255, 255]))
    }

    fn glyph(cp: u32, name: &str, w: u32, h: i32, ascent: i32) -> FontGlyph {
        let cell = opaque(w, h.max(1) as u32);
        FontGlyph { codepoint: cp, name: name.into(), source: name.into(), height: h, ascent, advance: java_advance(&cell, h), cell }
    }

    #[test]
    fn java_advance_matches_vanilla_formula_for_shift_glyphs() {
        let null = opaque(1, 1);
        // ItemsAdder / Hyronic `required/null` shifts (1x1 opaque, height = scale_ratio)
        assert_eq!(java_advance(&null, -3), -1);
        assert_eq!(java_advance(&null, -10), -8);
        assert_eq!(java_advance(&null, -130), -128);
        assert_eq!(java_advance(&null, -1), 1);
        assert_eq!(java_advance(&opaque(161, 10), 10), 162);
        let mut half = RgbaImage::new(16, 16);
        half.put_pixel(7, 3, Rgba([1, 1, 1, 255]));
        assert_eq!(java_advance(&half, 8), 5, "actual width 8 * 0.5 + 1");
    }

    fn hyronic_fonts() -> BTreeMap<u32, FontGlyph> {
        let mut f = BTreeMap::new();
        for (cp, h) in [(0xEA6E, -10), (0xEA72, -130), (0xEA6F, -18), (0xEA6C, -4)] {
            let cell = opaque(1, 1);
            f.insert(cp, FontGlyph { codepoint: cp, name: "null".into(), source: "required/null".into(), height: h, ascent: -32768, advance: java_advance(&cell, h), cell });
        }
        f.insert(0xB001, glyph(0xB001, "tooltip_middle", 161, 10, 8));
        f.insert(0xB00A, glyph(0xB00A, "rare_tooltip_top", 161, 23, 19));
        f.insert(0xB00B, glyph(0xB00B, "rare_tooltip_bottom", 161, 21, 14));
        f
    }

    #[test]
    fn hyronic_line_layout_puts_art_at_minus_4_and_text_at_8() {
        let fonts = hyronic_fonts();
        let space = HashMap::new();
        let cfg = auto_config(&fonts, &space, &[]);
        assert_eq!(cfg.parts.len(), 3, "middle/top/bottom detected, shifts excluded");
        let table = StripTable::build(&cfg, &fonts, &space);
        let line = "&f\u{EA6E} \u{B001} \u{EA72}\u{EA6F}\u{EA6E}\u{EA6C}&7For each <#7D8F69>Uranium";
        let lay = layout_line(line, &table);
        assert_eq!(lay.part, Some(0xB001));
        assert_eq!(lay.glyph_x, Some(-4));
        assert_eq!(lay.text_x, Some(8));
        assert_eq!(lay.text, "&f&7For each <#7D8F69>Uranium");
        let art_only = layout_line("&f\u{EA6E} \u{B00B} \u{EA72}\u{EA6F}\u{EA6E}\u{EA6C}", &table);
        assert_eq!(art_only.part, Some(0xB00B));
        assert_eq!(art_only.text_x, None);
    }

    #[test]
    fn samples_drive_auto_glyph_x_text_x_and_rows() {
        let fonts = hyronic_fonts();
        let yml = "URANIUM_RING:\n  base:\n    name: \"&f\u{EA6E} \u{B00A} \u{EA72}\u{EA6F}\u{EA6E}\u{EA6C}<GRADIENT:#7D8F69:#E6E5A3>Uranium Rings\"\n    lore:\n    - '&f\u{EA6E} \u{B001} \u{EA72}\u{EA6F}\u{EA6E}\u{EA6C}&7line one'\n    - '&f\u{EA6E} \u{B00B} \u{EA72}\u{EA6F}\u{EA6E}\u{EA6C}'\n";
        let cfg = auto_config(&fonts, &HashMap::new(), &[("item/accessory.yml".into(), yml.into())]);
        assert_eq!(cfg.text_x, Some(8));
        assert!(cfg.parts.iter().all(|p| p.glyph_x == Some(-4)), "{:?}", cfg.parts);
        assert!(cfg.enabled && cfg.initialized);
        assert!(cfg.rows >= 24);
    }

    #[test]
    fn canvas_covers_every_part_with_shadow() {
        let fonts = hyronic_fonts();
        let mut cfg = auto_config(&fonts, &HashMap::new(), &[]);
        for p in &mut cfg.parts {
            p.glyph_x = Some(-4);
        }
        let r = resolve(&cfg, &fonts).unwrap();
        // top: 7 - 19 = -12 ; bottom part ends 7 - 14 + 21 + 1 shadow = 15
        assert_eq!((r.canvas.left, r.canvas.top), (-4, -12));
        assert_eq!((r.canvas.width, r.canvas.height), (162, 27));
        let img = compose_part(&r.parts[0], &r.canvas, true);
        assert_eq!(img.dimensions(), (162, 27));
        // middle (top = -1): art pixel at canvas y = 11, shadow below-right at x = 161, y = 21
        assert_eq!(img.get_pixel(0, 11)[3], 255);
        let sh = img.get_pixel(161, 21);
        assert_eq!((sh[0], sh[3]), (63, 255), "Java shadow = (255 & 0xFC) >> 2");
    }

    #[test]
    fn row_codes_and_byte_slices_match_kaizercore_header() {
        assert_eq!(id_code(0), "00");
        assert_eq!(id_code(1), "01");
        assert_eq!(id_code(63), "63");
        assert_eq!(SENTINEL.len(), SENTINEL_BYTES);
        assert_eq!("§1§2".len(), ROW_BYTES);
        assert_eq!(row_code_expr(2), "(('%.30s' * #kz_cln) - ('%.24s' * #kz_cln))");
        assert_eq!(row_texture_from_code(), "(('textures/kz_tt/p' + #kz_code) - '§')",
            "strip § only after joining the path: digits alone become a number");
        let c = clean_prefix_expr(24);
        assert!(c.contains("('%.252s' * #kz_raw)"), "96 + 12 + 6*24");
        assert!(!c.contains("'§0'") && c.contains("'§a'") && c.contains("'§r'"), "digits are the header, letters are stripped");
        // The chain writes #kz_cln, then #kz_code, then the target, in that order
        let b = row_chain_bindings(24, "$kz_row_code", &row_texture_from_code(), "#texture", "always_when_visible");
        let targets: Vec<&str> = b.iter().skip(1).map(|v| v["target_property_name"].as_str().unwrap()).collect();
        assert_eq!(targets, ["#kz_cln", "#kz_code", "#texture"]);
        assert!(b.iter().skip(1).all(|v| v["source_property_name"].as_str().unwrap().len() < 400),
            "every expression stays short: the long one-expression form came out blank in game");
    }

    #[test]
    fn ui_common_merges_with_existing_elytra_override_and_is_removable() {
        let fonts = hyronic_fonts();
        let mut cfg = auto_config(&fonts, &HashMap::new(), &[]);
        cfg.rows = 4;
        let mut rp = indexmap::IndexMap::new();
        rp.insert(UI_COMMON_PATH.to_string(), serde_json::to_vec(&json!({ "namespace": "common", "container_item": { "a": 1 } })).unwrap());
        assert_eq!(apply_to_pack(&mut rp, &cfg, &fonts, &HashMap::new()), 3);
        let ui: Value = serde_json::from_slice(&rp[UI_COMMON_PATH]).unwrap();
        assert!(ui.get("container_item").is_some(), "elytra override kept");
        let root = &ui["kz_tt_root"];
        assert_eq!(root["controls"].as_array().unwrap().len(), 1 + 4 + 2);
        assert_eq!(root["follows_cursor"], "$kz_follow");
        assert!(ui["highlight_slot_panel"].to_string().contains("kz_tt@common.kz_tt_root"));
        assert!(rp.contains_key("textures/kz_tt/p01.png") && rp.contains_key("textures/kz_tt/bg.json"));
        let manifest: Value = serde_json::from_slice(&rp[MANIFEST_PATH]).unwrap();
        assert_eq!(manifest["parts"].as_array().unwrap().len(), 3);
        assert_eq!(manifest["strip"].as_array().unwrap().len(), 4);
        assert_eq!(manifest["sentinel"], SENTINEL);

        cfg.enabled = false;
        apply_to_pack(&mut rp, &cfg, &fonts, &HashMap::new());
        let ui: Value = serde_json::from_slice(&rp[UI_COMMON_PATH]).unwrap();
        assert!(ui.get("kz_tt_root").is_none() && ui.get("container_item").is_some());
        assert!(!rp.keys().any(|k| k.starts_with(TEX_DIR)) && !rp.contains_key(MANIFEST_PATH));
    }

    /// The background's sizing copy of the text is drawn in game (`alpha: 0` does not hide a label), so its
    /// lines from row 1 on must land exactly on the real text (`kz_t1`) and its name line must be clipped away.
    #[test]
    fn text_labels_are_clipped_by_their_row_panels() {
        let fonts = hyronic_fonts();
        let cfg = auto_config(&fonts, &HashMap::new(), &[]);
        let r = resolve(&cfg, &fonts).unwrap();
        let ui = build_ui_common(&cfg, &r);
        // allow_clipping false let kz_t0 draw every line on top of kz_t1 (2px doubled text, seen in game)
        assert_eq!(ui["kz_tt_text"]["allow_clipping"], true);
        let root = ui["kz_tt_root"]["controls"].as_array().unwrap();
        for key in ["kz_c0@common.kz_tt_clip", "kz_c1@common.kz_tt_clip"] {
            let clip = root.iter().find_map(|c| c.get(key)).unwrap();
            assert!(clip["size"][1].as_i64().unwrap() > 0, "{} must have a height to clip to", key);
        }
        assert_eq!(ui["kz_tt_clip"]["clips_children"], true);
    }

    #[test]
    fn background_measure_text_lines_up_with_the_real_text() {
        let fonts = hyronic_fonts();
        let mut cfg = auto_config(&fonts, &HashMap::new(), &[]);
        cfg.rows = 4;
        cfg.text_y = 1;
        let r = resolve(&cfg, &fonts).unwrap();
        let ui = build_ui_common(&cfg, &r);
        let px = |v: &Value| v.as_i64().unwrap() as i32;
        let bg = &ui["kz_tt_bg"];
        let clip = &bg["controls"][0]["kz_measure_clip"];
        assert_eq!(clip["clips_children"], true);
        let label = &clip["controls"][0]["kz_measure@common.kz_tt_text"];
        // Row 0 of the measure copy (pitch lines from here) relative to the card root
        let measure_y0 = px(&bg["offset"][1]) + px(&clip["offset"][1]) + px(&label["offset"][1]);
        let measure_x = px(&bg["offset"][0]) + px(&clip["offset"][0]) + px(&label["offset"][0]);
        let controls = ui["kz_tt_root"]["controls"].as_array().unwrap();
        let c1 = controls.iter().find_map(|c| c.get("kz_c1@common.kz_tt_clip")).unwrap();
        let t1 = &c1["controls"][0]["kz_t1@common.kz_tt_text"];
        let real_y0 = px(&c1["offset"][1]) + px(&t1["offset"][1]);
        assert_eq!(measure_y0, real_y0, "rows >= 1 coincide");
        assert_eq!(measure_x, px(&c1["offset"][0]));
        // Both clip at the same top: the name line of either copy is cut at the same place
        assert_eq!(px(&bg["offset"][1]) + px(&clip["offset"][1]), px(&c1["offset"][1]));
        // Background height still = text height + 8 + gap (the clip is `pitch - 1` shorter than the text)
        let hidden = cfg.line_height - 1;
        assert_eq!(clip["size"][1], format!("100%c - {}px", hidden));
        assert_eq!(bg["size"][1], format!("100%c + {}px", 8 + cfg.first_line_gap + hidden));
    }

    #[test]
    fn java_background_has_cut_corners_and_gradient_frame() {
        let bg = java_background_png();
        assert_eq!(bg.get_pixel(0, 0)[3], 0);
        assert_eq!(bg.get_pixel(2, 0).0, JAVA_BG);
        assert_eq!(bg.get_pixel(2, 30).0, JAVA_BG);
        let top = bg.get_pixel(1, 2).0;
        let bottom = bg.get_pixel(1, 61).0;
        assert!(top[2] > bottom[2], "frame darkens toward the bottom: {:?} {:?}", top, bottom);
    }

    /// `KZ_TT_PACK=<folder or zip> cargo test --lib -j 1 tooltip_pack_report -- --ignored --nocapture`
    #[test]
    #[ignore]
    fn tooltip_pack_report() {
        let Ok(path) = std::env::var("KZ_TT_PACK") else {
            return;
        };
        let vfs = PackVfs::load_paths(&[path]).expect("load pack");
        let yamls: Vec<(String, String)> = vfs
            .iter()
            .filter(|(p, _)| p.to_ascii_lowercase().ends_with(".yml"))
            .filter_map(|(p, b)| std::str::from_utf8(b).ok().map(|s| (p.to_string(), s.to_string())))
            .collect();
        let fonts = scan_fonts(&vfs, &yamls);
        let space = crate::j2b::chest_gui::extract_space_advances(&vfs);
        let cfg = auto_config(&fonts, &space, &yamls);
        println!("glyphs={} shifts={} parts={} textX={:?} rows={}", fonts.len(), fonts.values().filter(|g| g.is_shift()).count(), cfg.parts.len(), cfg.text_x, cfg.rows);
        for p in &cfg.parts {
            let g = &fonts[&p.codepoint];
            println!("  U+{:04X} {:<28} role={:<8} x={:?} top={} w={} h={} adv={}", p.codepoint, g.name, p.role, p.glyph_x, g.top(), g.scaled_width(), g.height, g.advance);
        }
        let mut rp = indexmap::IndexMap::new();
        let n = apply_to_pack(&mut rp, &cfg, &fonts, &space);
        println!("baked parts={} controls/slot={}", n, controls_per_slot(&cfg));
        if let Ok(out) = std::env::var("KZ_TT_OUT") {
            let dir = std::path::Path::new(&out);
            let _ = std::fs::create_dir_all(dir);
            let _ = std::fs::write(dir.join("payload.json"), ui_payload(&cfg, &fonts, &space, &yamls).to_string());
            for (k, v) in &rp {
                let p = dir.join(k);
                let _ = std::fs::create_dir_all(p.parent().unwrap());
                let _ = std::fs::write(p, v);
            }
        }
    }
}
