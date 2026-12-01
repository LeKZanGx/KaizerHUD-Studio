//! Minimap element (HUD Studio): the map KaizerCore sends as the SUBTITLE, drawn by the HUD pack.
//!
//! Data (KaizerCore `HudMap.data`): `KZMg` + X + Y + D + 2 letters per cell, (n + 1) x (n + 1) cells, row by
//! row (n = 32, 40 or 48: the element's Detail). D (`a`..`p`) = which way the player faces, 16 steps clockwise
//! from north; the player arrow picks `textures/kaizercore_map/arrow_<D>`.
//! * Cells sit on fixed world squares (blocks-per-cell wide), so walking does not change what a cell shows.
//! * X / Y (`a`..`h`) = how far the player is inside the middle cell, in eighths of a cell; the pack slides the
//!   grid by that much (hidden spacer panels in stack panels), so the map glides instead of jumping a cell.
//! * Cell letters: `aa` = nothing, else the Minecraft map palette index `base * 4 + shade` as two letters.
//! * After the cells: PINS home pins, 4 letters each (column hi, column lo, row hi, row lo: base 7, `a`..`g`,
//!   in cells of the (n + 1) grid), `zzzz` = no pin. KaizerCore sends only homes inside the map's frame.
//! * `KZMgOFF` hides the map.
//! The pack:
//! * `kz_map_store` keeps the last map after Bedrock clears the subtitle (same trick as `kz_hud_store`);
//! * the element's box (n cells of `k` px, k = size / n, at least 1) clips an (n + 1) x (n + 1) grid of pictures
//!   (`textures/kaizercore_map/c<2 letters>`); the player arrow is fixed in the middle;
//! * nothing of it (background, ring, arrow) shows until a map arrives, or after `KZMgOFF`;
//! * the vanilla title panel stays hidden while the subtitle is map data (it would show the raw letters).
//! KaizerCore reads `minimap:` in hud.yml (written here) to know the HUD draws the map.
//! Same format as KaizerCore's own fallback pack (HudMap.java): keep both in step.

use crate::codegen::{Files, HudChannel};
use crate::js::*;
use serde_json::{json, Value};
use std::io::Cursor;

/// Cells across the element's box when it has no Detail setting
pub const CELLS: usize = 32;
/// "KZMg" + X + Y + D
pub const HEAD_LEN: usize = 7;
/// directions of the player arrow (letters a..p)
const DIRS: usize = 16;
const MARK: &str = "KZMg";
/// slide steps per cell (letters a..h)
const SLIDE_STEPS: usize = 8;
/// home pins sent after the cells
pub const PINS: usize = 5;
const UI_FILE: &str = "ui/kz_minimap.json";
const NS: &str = "kaizercore_minimap";
const TEX: &str = "textures/kaizercore_map";

/// Minecraft map base colours (MapColor 0..61, 1.21); shades multiply by 180, 220, 255, 135 / 255.
const BASE: [u32; 62] = [
    0x000000, 0x7FB238, 0xF7E9A3, 0xC7C7C7, 0xFF0000, 0xA0A0FF, 0xA7A7A7, 0x007C00, 0xFFFFFF, 0xA4A8B8,
    0x976D4D, 0x707070, 0x4040FF, 0x8F7748, 0xFFFCF5, 0xD87F33, 0xB24CD8, 0x6699D8, 0xE5E533, 0x7FCC19,
    0xF27FA5, 0x4C4C4C, 0x999999, 0x4C7F99, 0x7F3FB2, 0x334CB2, 0x664C33, 0x667F33, 0x993333, 0x191919,
    0xFAEE4D, 0x5CDBD5, 0x4A80FF, 0x00D93A, 0x815631, 0x700200, 0xD1B1A1, 0x9F5224, 0x95576C, 0x706C8A,
    0xBA8524, 0x677535, 0xA04D4E, 0x392923, 0x876B62, 0x575C5C, 0x7A4958, 0x4C3E5C, 0x4C3223, 0x4C522A,
    0x8E3C2E, 0x251610, 0xBD3031, 0x943F61, 0x5C191D, 0x167E86, 0x3A8E8C, 0x562C3E, 0x14B485, 0x646464,
    0xD8AF93, 0x7FA796,
];
const SHADE: [u32; 4] = [180, 220, 255, 135];

/// The project's Minimap element (only the first one is drawn: each one is ~1000 pictures).
pub fn element(elements: &[Value]) -> Option<&Value> {
    elements.iter().find(|e| str_eq(get(e, "type"), "minimap"))
}

/// Blocks per map cell (1, 2 or 4)
pub fn blocks_per_cell(el: &Value) -> i64 {
    let n = get(el, "mapBlocksPerCell").and_then(|v| v.as_f64()).unwrap_or(2.0) as i64;
    if n >= 4 { 4 } else if n >= 2 { 2 } else { 1 }
}

/// Cells across the box (Detail): 32, 40 or 48 — more = sharper, but more pictures and a longer subtitle
pub fn cells(el: &Value) -> usize {
    match get(el, "mapCells").and_then(|v| v.as_f64()).unwrap_or(32.0) as usize {
        n if n >= 48 => 48,
        n if n >= 40 => 40,
        _ => 32,
    }
}

/// Pixels per cell: the element's size (any size the user sets) / cells, at least 1 px
pub fn cell_px(el: &Value) -> f64 {
    let size = match get(el, "size") {
        Some(Value::Array(a)) if !a.is_empty() => a.iter().filter_map(|v| v.as_f64()).fold(f64::MAX, f64::min),
        _ => 96.0,
    };
    let s = if size == f64::MAX { 96.0 } else { size };
    r3((s / cells(el) as f64).max(1.0))
}

fn r3(x: f64) -> f64 { (x * 1000.0).round() / 1000.0 }

/// a size / offset in px: whole numbers stay whole
fn pxv(x: f64) -> Value {
    let r = r3(x);
    if r.fract() == 0.0 { json!(r as i64) } else { json!(r) }
}

/// how far a cell picture reaches over the next one: 1 px, at most half a cell (MAX_OVERLAP)
fn overlap(k: f64) -> f64 { 1.0f64.min(k / 2.0) }

/// "square" or "circle"
pub fn is_circle(el: &Value) -> bool {
    get(el, "mapShape").and_then(|v| v.as_str()) == Some("circle")
}

/* Circle: Bedrock can only clip to rectangles, so the round edge is made by leaving cells out and covering what
   is left with a ring. A cell is drawn only when all its corners stay inside h + 0.9 cells (h = n / 2) wherever the
   grid slides (0..7/8 of a cell each way, +1 px overlap of up to half a cell); the ring's outer edge is h + 1
   cells (one cell outside the box) and its inner edge (h - 2.4) / (h + 1) of that, which the filled area always
   reaches. The test circle_edge_is_covered_by_the_ring checks every slide for every n. */
/// worst overlap, in cells (see overlap())
const MAX_OVERLAP: f64 = 0.5;

/// The ring of a round map, in cells from the centre: (outer edge, inner edge). The element sets it in px:
/// `mapRingWidth` (thickness) and `mapRingOut` (how far its outer edge is outside the map's box); the default is
/// 2.7 cells thick, 0.7 cell outside. A thinner ring may let a little of the background show at its inner edge
/// while the map slides; no cell ever shows outside it.
pub fn ring(el: &Value) -> (f64, f64) {
    let n = cells(el);
    let k = cell_px(el);
    let h = n as f64 / 2.0;
    let out = get(el, "mapRingOut").and_then(|v| v.as_f64()).map(|px| px / k).unwrap_or(0.7).clamp(0.0, 3.0);
    let width = get(el, "mapRingWidth").and_then(|v| v.as_f64()).map(|px| px / k).unwrap_or(2.7).clamp(0.3, h);
    let outer = h + out;
    (outer, (outer - width).max(1.0))
}

/// furthest a drawn cell may reach: just inside the ring's outer edge
fn circle_reach(outer: f64) -> f64 { outer - 0.1 }

/// A grid cell is drawn when it stays under the ring wherever the grid slides
fn cell_in_shape(n: usize, circle: bool, reach: f64, r: usize, c: usize) -> bool {
    if !circle {
        return true;
    }
    let h = n as f64 / 2.0;
    let last = (SLIDE_STEPS - 1) as f64 / SLIDE_STEPS as f64;
    for fx in [0.0, last] {
        for fy in [0.0, last] {
            let (x0, y0) = (c as f64 - fx, r as f64 - fy);
            let (x1, y1) = (x0 + 1.0 + MAX_OVERLAP, y0 + 1.0 + MAX_OVERLAP);
            for (x, y) in [(x0, y0), (x1, y0), (x0, y1), (x1, y1)] {
                if (x - h).powi(2) + (y - h).powi(2) > reach * reach {
                    return false;
                }
            }
        }
    }
    true
}

/// 128 x 128 white shape (antialiased): filled circle, ring, or square outline; tinted with `color` in the UI
fn shape_png(kind: &str) -> Vec<u8> {
    shape_png_ring(kind, 0.8)
}

fn shape_png_ring(kind: &str, inner: f64) -> Vec<u8> {
    let n = 128u32;
    let c = n as f64 / 2.0;
    let border = 5.0;
    let img = image::RgbaImage::from_fn(n, n, |x, y| {
        let (px, py) = (x as f64 + 0.5, y as f64 + 0.5);
        let d = ((px - c).powi(2) + (py - c).powi(2)).sqrt();
        let cover = |edge: f64| (edge + 0.5).clamp(0.0, 1.0);   // 1 inside, 0 outside, soft over 1 px
        let a = match kind {
            "round_bg" => cover(c - d),
            "ring" => cover(c - d).min(cover(d - (c - border))),
            "ring_hud" => cover(c - d).min(cover(d - c * inner)),
            _ => {
                let inner = px.min(py).min(n as f64 - px).min(n as f64 - py);
                if inner <= border { 1.0 } else { 0.0 }
            }
        };
        image::Rgba([255, 255, 255, (a * 255.0).round() as u8])
    });
    encode(img)
}

/// 32 x 32 player arrow (white, dark edge) turned `d` sixteenths clockwise from pointing up (north)
fn arrow_png(d: usize) -> Vec<u8> {
    let a = d as f64 * std::f64::consts::PI * 2.0 / DIRS as f64;
    let (sin, cos) = a.sin_cos();
    // arrow in a 32 x 32 box, pointing up: tip, right wing, notch, left wing
    let pts = [(0.0, -13.0), (10.0, 12.0), (0.0, 6.0), (-10.0, 12.0)];
    let rot: Vec<(f64, f64)> = pts.iter().map(|&(x, y)| (16.0 + x * cos - y * sin, 16.0 + x * sin + y * cos)).collect();
    let inside = |px: f64, py: f64| -> f64 {
        // signed distance-ish: inside the concave arrow = inside one of its two triangles
        let tri = |a: (f64, f64), b: (f64, f64), c: (f64, f64)| -> f64 {
            let e = |p: (f64, f64), q: (f64, f64)| ((q.0 - p.0) * (py - p.1) - (q.1 - p.1) * (px - p.0)) / ((q.0 - p.0).hypot(q.1 - p.1));
            e(a, b).min(e(b, c)).min(e(c, a))
        };
        tri(rot[0], rot[1], rot[2]).max(tri(rot[0], rot[2], rot[3]))
    };
    let img = image::RgbaImage::from_fn(32, 32, |x, y| {
        let mut fill = 0.0f64;
        let mut edge = 0.0f64;
        for sy in 0..4 {
            for sx in 0..4 {
                let (px, py) = (x as f64 + (sx as f64 + 0.5) / 4.0, y as f64 + (sy as f64 + 0.5) / 4.0);
                let v = inside(px, py);
                if v >= 1.6 { fill += 1.0 / 16.0; } else if v >= -0.6 { edge += 1.0 / 16.0; }
            }
        }
        let a = (fill + edge).min(1.0);
        if a <= 0.0 { return image::Rgba([0, 0, 0, 0]); }
        let w = if a > 0.0 { fill / a } else { 0.0 };
        let v = (30.0 + 225.0 * w) as u8;
        image::Rgba([v, v, v, (a * 255.0).round() as u8])
    });
    encode(img)
}

/// A map pin (32 x 32): an orange drop with a white dot, dark outline, its tip at the bottom middle
fn pin_png() -> Vec<u8> {
    // signed distance (>0 inside): a circle (centre 16,12, r 9.5) joined to a triangle down to the tip (16,30)
    let sd = |px: f64, py: f64| -> f64 {
        let circle = 9.5 - ((px - 16.0).powi(2) + (py - 12.0).powi(2)).sqrt();
        let (a, b, c) = ((7.2, 15.5), (24.8, 15.5), (16.0, 30.0));
        let e = |p: (f64, f64), q: (f64, f64)| ((q.0 - p.0) * (py - p.1) - (q.1 - p.1) * (px - p.0)) / ((q.0 - p.0).hypot(q.1 - p.1));
        // inside the triangle whichever way its corners turn
        let tri = e(a, b).min(e(b, c)).min(e(c, a)).max(e(b, a).min(e(c, b)).min(e(a, c)));
        circle.max(tri)
    };
    let img = image::RgbaImage::from_fn(32, 32, |x, y| {
        let (mut fill, mut edge, mut dot) = (0.0f64, 0.0f64, 0.0f64);
        for sy in 0..4 {
            for sx in 0..4 {
                let (px, py) = (x as f64 + (sx as f64 + 0.5) / 4.0, y as f64 + (sy as f64 + 0.5) / 4.0);
                let v = sd(px, py);
                let in_dot = ((px - 16.0).powi(2) + (py - 12.0).powi(2)).sqrt() <= 3.6;
                if v >= 2.0 { if in_dot { dot += 1.0 / 16.0 } else { fill += 1.0 / 16.0 } } else if v >= -0.3 { edge += 1.0 / 16.0; }
            }
        }
        let a = (fill + edge + dot).min(1.0);
        if a <= 0.0 { return image::Rgba([0, 0, 0, 0]); }
        let orange = [255.0, 150.0, 30.0];
        let dark = [40.0, 24.0, 10.0];
        let white = [255.0, 255.0, 255.0];
        let ch = |i: usize| ((orange[i] * fill + dark[i] * edge + white[i] * dot) / a).round().clamp(0.0, 255.0) as u8;
        image::Rgba([ch(0), ch(1), ch(2), (a * 255.0).round() as u8])
    });
    encode(img)
}

/// pin picture size on the map: about 2.8 cells, at least 9 px
pub fn pin_px(k: f64) -> f64 { (2.8 * k).max(9.0).round() }

fn encode(img: image::RgbaImage) -> Vec<u8> {
    let mut buf = Vec::new();
    let _ = image::DynamicImage::ImageRgba8(img).write_to(&mut Cursor::new(&mut buf), image::ImageFormat::Png);
    buf
}

/// Two letters for a palette index: "aa" = nothing (index 0..3)
pub fn code(idx: i32) -> String {
    if idx < 0 {
        return "zz".into();
    }
    let i = if (idx >> 2) == 0 { 0 } else { idx as u32 };
    format!("{}{}", (b'a' + (i / 26) as u8) as char, (b'a' + (i % 26) as u8) as char)
}

/// RGB of a palette index, None for "nothing"
fn rgb(idx: usize) -> Option<[u8; 3]> {
    let base = idx >> 2;
    if base == 0 || base >= BASE.len() {
        return None;
    }
    let c = BASE[base];
    let m = SHADE[idx & 3];
    let ch = |shift: u32| (((c >> shift) & 0xFF) * m / 255) as u8;
    Some([ch(16), ch(8), ch(0)])
}

/// 4 x 4 one-colour PNG (Bedrock showed 1 x 1 pictures as the missing texture)
fn png(rgba: [u8; 4]) -> Vec<u8> {
    encode(image::RgbaImage::from_pixel(4, 4, image::Rgba(rgba)))
}

/// The user's own frame picture (data URL), if any
fn user_frame(el: &Value) -> Option<Vec<u8>> {
    let url = get(el, "mapFrameImage").and_then(|v| v.as_str())?;
    let b64 = url.split_once(";base64,")?.1;
    base64::Engine::decode(&base64::engine::general_purpose::STANDARD, b64).ok()
}

/// The cell pictures, shapes and frame (only when the HUD has a Minimap element)
pub fn textures(elements: &[Value]) -> Vec<(String, Vec<u8>)> {
    let el = match element(elements) {
        Some(e) => e,
        None => return vec![],
    };
    let mut out = vec![
        (format!("{}/c{}.png", TEX, code(0)), png([0, 0, 0, 0])),
        (format!("{}/czz.png", TEX), png([255, 48, 48, 255])),
        (format!("{}/round_bg.png", TEX), shape_png("round_bg")),
        (format!("{}/ring.png", TEX), shape_png("ring")),
        (format!("{}/ring_hud.png", TEX), { let (o, i) = ring(el); shape_png_ring("ring_hud", i / o) }),
        (format!("{}/square_frame.png", TEX), shape_png("square_frame")),
        (format!("{}/pin.png", TEX), pin_png()),
    ];
    if let Some(bytes) = user_frame(el) {
        out.push((format!("{}/user_frame.png", TEX), bytes));
    }
    for d in 0..DIRS {
        out.push((format!("{}/arrow_{}.png", TEX, (b'a' + d as u8) as char), arrow_png(d)));
    }
    for i in 4..(BASE.len() * 4) {
        if let Some([r, g, b]) = rgb(i) {
            out.push((format!("{}/c{}.png", TEX, code(i as i32)), png([r, g, b, 255])));
        }
    }
    out
}

/// hud.yml section that tells KaizerCore the HUD draws the map ("" without a Minimap element)
pub fn config_yml_section(elements: &[Value]) -> String {
    match element(elements) {
        None => String::new(),
        Some(el) => format!(
            "\n# Minimap element: KaizerCore sends the map as the subtitle and this HUD's pack draws it\n\
             # (server settings: minimap: in plugins/KaizerCore/config.yml)\n\
             minimap:\n  enabled: true\n  blocks-per-cell: {}\n  cells: {}\n  shape: {}\n  pins: {}\n",
            blocks_per_cell(el),
            cells(el),
            if is_circle(el) { "circle" } else { "square" },
            PINS
        ),
    }
}

fn num(el: &Value, key: &str, def: f64) -> f64 {
    get(el, key).and_then(|v| v.as_f64()).unwrap_or(def)
}

/// [r, g, b] 0..1 from the element (the editor keeps colours like this), else the default
fn rgb01(el: &Value, key: &str, def: [f64; 3]) -> Value {
    match get(el, key) {
        Some(Value::Array(a)) if a.len() == 3 && a.iter().all(|v| v.is_number()) => Value::Array(a.clone()),
        _ => json!(def),
    }
}

fn store() -> Value {
    json!({
        "type": "panel",
        "size": [0, 0],
        "property_bag": { "#kzm_saved": "" },
        "bindings": [
            { "binding_name": "#hud_subtitle_text_string", "binding_type": "global" },
            {
                "binding_name": "#hud_subtitle_text_string",
                "binding_name_override": "#kzm_saved",
                "binding_type": "global",
                "binding_condition": "visibility_changed"
            },
            {
                "binding_type": "view",
                "source_property_name": format!(
                    "((not (#hud_subtitle_text_string = #kzm_saved)) and (not ((#hud_subtitle_text_string - '{}') = #hud_subtitle_text_string)))",
                    MARK
                ),
                "target_property_name": "#visible"
            }
        ]
    })
}

/// A binding that reads one character of the data from `kzm` (letters only: see HANDOFF_MINIMAP lesson 5)
fn char_expr(at: usize) -> String {
    format!("(('%.{}s' * #s) - ('%.{}s' * #s))", at + 1, at)
}

/// Spacers that slide the grid: spacer j (1..8) is shown while the slide letter is at most 8 - j, and is
/// px(j) - px(j - 1) long (px(j) = j k / 8, whole px when k is), so the shown ones add up to (8 - slide) / 8
/// of a cell. Invisible controls take no room in a stack panel.
fn slide_spacers(k: f64, at: usize, horizontal: bool) -> Vec<Value> {
    let mut out = vec![];
    let whole = k.fract() == 0.0;
    let px = |j: usize| { let v = j as f64 * k / SLIDE_STEPS as f64; if whole { v.round() } else { r3(v) } };
    for j in 1..=SLIDE_STEPS {
        let d = r3(px(j) - px(j - 1));
        if d <= 0.0 {
            continue;
        }
        let letters: Vec<String> = (0..=(SLIDE_STEPS - j)).map(|x| format!("({} = '{}')", char_expr(at), (b'a' + x as u8) as char)).collect();
        let size = if horizontal { json!([pxv(d), 1]) } else { json!([1, pxv(d)]) };
        let mut o = Obj::new();
        o.insert(
            format!("{}{}", if horizontal { "sx" } else { "sy" }, j),
            json!({
                "type": "panel",
                "size": size,
                "bindings": [{
                    "binding_type": "view",
                    "source_control_name": "kzm",
                    "resolve_ancestor_scope": true,
                    "source_property_name": format!("({})", letters.join(" or ")),
                    "target_property_name": "#visible"
                }]
            }),
        );
        out.push(Value::Object(o));
    }
    out
}

/// The element's panel (`kzm`, shown only while a map is there): background, clipped sliding grid, player arrow,
/// frame
fn map_panel(el: &Value) -> Value {
    let n = cells(el);
    let data = n + 1;
    let k = cell_px(el);
    let box_px = k * n as f64;
    let grid_px = k * data as f64;
    let ov = overlap(k);
    let circle = is_circle(el);
    let (outer, _) = ring(el);
    let reach = circle_reach(outer);
    let view = |expr: String, target: &str| json!({
        "binding_type": "view", "source_control_name": "kzm", "resolve_ancestor_scope": true,
        "source_property_name": expr, "target_property_name": target
    });

    let mut cells_v = Vec::with_capacity(data * data);
    for r in 0..data {
        for c in 0..data {
            if !cell_in_shape(n, circle, reach, r, c) {
                continue;   // never drawn (the server still sends its letters: one format for every shape)
            }
            let i = r * data + c;
            let s = HEAD_LEN + 2 * i;
            let e = s + 2;
            let mut o = Obj::new();
            o.insert(
                format!("c{}", i),
                json!({
                    "type": "image",
                    "texture": format!("{}/caa", TEX),
                    "keep_ratio": false,
                    // a little over the next cell: no seams when the GUI scale is not a whole number
                    "size": [pxv(k + ov), pxv(k + ov)],
                    "offset": [pxv(c as f64 * k), pxv(r as f64 * k)],
                    "anchor_from": "top_left",
                    "anchor_to": "top_left",
                    "bindings": [view(format!("('{}/c' + (('%.{}s' * #s) - ('%.{}s' * #s)))", TEX, e, s), "#texture")]
                }),
            );
            cells_v.push(Value::Object(o));
        }
    }

    // grid inside two stack panels: the spacers before it slide it right / down by (8 - slide) / 8 of a cell,
    // and the stack starts one cell up-left, so the grid's left edge is at -(slide / 8) cell
    let mut ycontrols = slide_spacers(k, 5, false);
    // home pins: each a picture moved to its cell by spacers (whole 7-cell steps, then single cells), its tip on
    // the cell's middle; pin0/px/py stay active so Bedrock always re-measures the stack_panel spacers when #s
    // changes, and only the pin image itself toggles #visible when the first coordinate letter is in a..g.
    let ps = pin_px(k);
    let pins_at = HEAD_LEN + 2 * data * data;
    for i in 0..PINS {
        let at = pins_at + 4 * i;
        let digit = |pos: usize, j: usize| -> String {
            let letters: Vec<String> = (j..7).map(|x| format!("({} = '{}')", char_expr(pos), (b'a' + x as u8) as char)).collect();
            format!("({})", letters.join(" or "))
        };
        let has_pin = digit(at, 0);
        let spacers = |pos_hi: usize, pos_lo: usize, horizontal: bool| -> Vec<Value> {
            let mut v = vec![];
            for (pos, step, tag) in [(pos_hi, 7.0, "h"), (pos_lo, 1.0, "l")] {
                for j in 1..7 {
                    let size = if horizontal { json!([pxv(step * k), 1]) } else { json!([1, pxv(step * k)]) };
                    let mut o = Obj::new();
                    o.insert(format!("{}{}{}", if horizontal { "x" } else { "y" }, tag, j), json!({
                        "type": "panel", "size": size, "bindings": [view(digit(pos, j), "#visible")]
                    }));
                    v.push(Value::Object(o));
                }
            }
            v
        };
        let mut col = spacers(at + 2, at + 3, false);
        col.push(json!({ "pin": {
            "type": "image", "texture": format!("{}/pin", TEX), "keep_ratio": false, "size": [pxv(ps), pxv(ps)],
            "bindings": [view(has_pin, "#visible")]
        }}));
        let mut row = spacers(at, at + 1, true);
        row.push(json!({ "py": { "type": "stack_panel", "orientation": "vertical", "size": [pxv(ps), pxv(grid_px + ps)], "controls": col } }));
        let mut o = Obj::new();
        o.insert(format!("pin{}", i), json!({
            "type": "panel", "size": [pxv(grid_px + ps), pxv(grid_px + ps)], "layer": 2,
            "anchor_from": "top_left", "anchor_to": "top_left",
            "offset": [pxv(k / 2.0 - ps / 2.0), pxv(k / 2.0 - ps)],
            "controls": [{ "px": { "type": "stack_panel", "orientation": "horizontal", "anchor_from": "top_left", "anchor_to": "top_left",
                "size": [pxv(grid_px + ps), pxv(grid_px + ps)], "controls": row } }]
        }));
        cells_v.push(Value::Object(o));
    }
    ycontrols.push(json!({ "grid": { "type": "panel", "size": [pxv(grid_px), pxv(grid_px)], "controls": cells_v } }));
    let mut xcontrols = slide_spacers(k, 4, true);
    xcontrols.push(json!({ "sy": {
        "type": "stack_panel", "orientation": "vertical", "size": [pxv(grid_px), pxv(grid_px + k)], "controls": ycontrols
    }}));

    let mut controls = vec![];
    let bg_alpha = num(el, "mapBgAlpha", 0.45).clamp(0.0, 1.0);
    if bg_alpha > 0.0 {
        let tex = if circle { format!("{}/round_bg", TEX) } else { "textures/ui/white_background".to_string() };
        controls.push(json!({ "bg": {
            "type": "image", "texture": tex, "keep_ratio": false, "color": rgb01(el, "mapBgColor", [0.0, 0.0, 0.0]),
            "alpha": bg_alpha, "size": [pxv(box_px + 4.0), pxv(box_px + 4.0)], "layer": 0
        }}));
    }
    controls.push(json!({ "clip": {
        "type": "panel", "size": [pxv(box_px), pxv(box_px)], "clips_children": true, "layer": 1,
        "controls": [{ "sx": {
            "type": "stack_panel", "orientation": "horizontal",
            "anchor_from": "top_left", "anchor_to": "top_left",
            "offset": [pxv(-k), pxv(-k)],
            "size": [pxv(grid_px + k), pxv(grid_px + k)],
            "controls": xcontrols
        }}]
    }}));
    // the player: an arrow turned the way they face (letter 7 of the data)
    let arrow = pxv((3.0 * k).max(9.0));
    controls.push(json!({ "player": {
        "type": "image", "texture": format!("{}/arrow_a", TEX), "size": [arrow, arrow], "layer": 6,
        "bindings": [view(format!("('{}/arrow_' + {})", TEX, char_expr(6)), "#texture")]
    }}));
    // the frame: the user's picture, else a ring for a circle (it also hides the stepped edge) or an outline
    let own_frame = user_frame(el).is_some();
    let border = get(el, "mapBorder").map(|v| truthy(Some(v))).unwrap_or(true);
    // a circle always has its ring (it makes the round edge); "no frame" = the ring in the background colour
    if own_frame || border || circle {
        let (tex, color) = if own_frame {
            (format!("{}/user_frame", TEX), json!([1, 1, 1]))
        } else if circle {
            (format!("{}/ring_hud", TEX), if border { rgb01(el, "mapBorderColor", [0.85, 0.85, 0.85]) } else { rgb01(el, "mapBgColor", [0.0, 0.0, 0.0]) })
        } else {
            (format!("{}/square_frame", TEX), rgb01(el, "mapBorderColor", [0.85, 0.85, 0.85]))
        };
        // the ring is one cell outside the box all round; the outline / own picture a few px
        let pad = if own_frame {
            num(el, "mapFramePad", 6.0).max(0.0)
        } else if circle {
            ((outer - n as f64 / 2.0) * 2.0 * k).round()
        } else {
            6.0
        };
        controls.push(json!({ "frame": {
            "type": "image", "texture": tex, "keep_ratio": false, "color": color,
            "size": [pxv(box_px + pad), pxv(box_px + pad)], "layer": 4
        }}));
    }

    let mut panel = Obj::new();
    panel.insert("type".into(), json!("panel"));
    panel.insert("anchor_from".into(), get(el, "anchor_from").cloned().unwrap_or(json!("top_right")));
    panel.insert("anchor_to".into(), get(el, "anchor_to").cloned().unwrap_or(json!("top_right")));
    panel.insert("size".into(), json!([pxv(box_px), pxv(box_px)]));
    panel.insert("offset".into(), spread(get(el, "offset")));
    let alpha = num(el, "alpha", 1.0);
    if alpha < 1.0 {
        panel.insert("alpha".into(), json!(alpha));
        panel.insert("propagate_alpha".into(), json!(true));
    }
    // background, ring and arrow too only while there is a map (not before the first one, not after KZMgOFF)
    panel.insert("bindings".into(), json!([
        {
            "binding_type": "view",
            "source_control_name": "kz_map_store",
            "source_property_name": "(#kzm_saved - '§r')",
            "target_property_name": "#s"
        },
        {
            "binding_type": "view",
            "source_property_name": format!("((('%.4s' * #s) = '{}') and (not (#s = '{}OFF')))", MARK, MARK),
            "target_property_name": "#visible"
        }
    ]));
    panel.insert("controls".into(), json!(controls));
    let layer = get(el, "layer").cloned().unwrap_or(json!(30));
    json!({
        "type": "panel",
        "size": ["100%", "100%"],
        "layer": layer,
        "controls": [{ "kzm": Value::Object(panel) }]
    })
}

/// Adds the Minimap element to the generated files (title channel only: the map needs KaizerCore)
pub fn apply(files: &mut Files, elements: &[Value], channel: HudChannel) {
    let el = match element(elements) {
        Some(e) if channel == HudChannel::Title => e,
        _ => return,
    };
    files.insert(
        UI_FILE.into(),
        json!({ "namespace": NS, "store": store(), "root": map_panel(el) }),
    );
    if let Some(Value::Object(defs)) = files.get_mut("ui/_ui_defs.json") {
        let list = defs.entry("ui_defs".to_string()).or_insert_with(|| json!([]));
        if let Value::Array(a) = list {
            if !a.iter().any(|v| v == UI_FILE) {
                a.push(json!(UI_FILE));
            }
        }
    }
    let screen = match files.get_mut("ui/hud_screen.json") {
        Some(Value::Object(o)) => o,
        _ => return,
    };
    // the vanilla title panel would show the map letters: hidden while the subtitle is map data too
    if let Some(Value::Object(tt)) = screen.get_mut("hud_title_text") {
        if let Some(Value::Array(b)) = tt.get_mut("bindings") {
            if let Some(Value::Object(view)) = b.iter_mut().find(|x| get(x, "binding_type").and_then(|v| v.as_str()) == Some("view")) {
                let old = view.get("source_property_name").and_then(|v| v.as_str()).unwrap_or("true").to_string();
                view.insert(
                    "source_property_name".into(),
                    json!(format!("({} and ((#hud_subtitle_text_string - '{}') = #hud_subtitle_text_string))", old, MARK)),
                );
            }
            b.push(json!({ "binding_name": "#hud_subtitle_text_string", "binding_type": "global" }));
        }
    }
    // the game's "Position: x, y, z" (top left) would sit over or near the map: hidden (element option)
    if get(el, "mapHideCoords").map(|v| truthy(Some(v))).unwrap_or(true) {
        screen.insert("player_position".into(), json!({
            "bindings": [{ "binding_type": "view", "source_property_name": "(false)", "target_property_name": "#visible" }]
        }));
    }
    let root = screen.entry("root_panel".to_string()).or_insert_with(|| json!({ "modifications": [] }));
    if let Value::Object(r) = root {
        let mods = r.entry("modifications".to_string()).or_insert_with(|| json!([]));
        if let Value::Array(m) = mods {
            m.push(json!({ "array_name": "controls", "operation": "insert_back", "value": { format!("kz_map_store@{}.store", NS): {} } }));
            m.push(json!({ "array_name": "controls", "operation": "insert_back", "value": { format!("kz_minimap@{}.root", NS): {} } }));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn els() -> Vec<Value> {
        vec![json!({ "id": 1, "type": "minimap", "name": "Minimap", "anchor_from": "top_right", "anchor_to": "top_right",
                     "offset": [-6, 30], "size": [96, 96], "layer": 30, "alpha": 1, "mapBlocksPerCell": 4 })]
    }

    fn files_for(e: &[Value]) -> Files {
        crate::codegen::generate_split_files_patched_with("mm_test", e, None, &crate::codegen::HudOptions::default())
    }

    fn panel(f: &Files) -> &Value {
        &f[UI_FILE]["root"]["controls"][0]["kzm"]
    }

    fn part<'a>(f: &'a Files, name: &str) -> &'a Value {
        panel(f)["controls"].as_array().unwrap().iter().find_map(|c| c.get(name)).unwrap()
    }

    fn cell_count(f: &Files) -> usize {
        let sx = &part(f, "clip")["controls"][0]["sx"];
        let sy = &sx["controls"].as_array().unwrap().last().unwrap()["sy"];
        sy["controls"].as_array().unwrap().last().unwrap()["grid"]["controls"].as_array().unwrap().iter()
            .filter(|c| !c.as_object().unwrap().keys().next().unwrap().starts_with("pin")).count()
    }

    #[test]
    fn codes_match_the_plugin() {
        assert_eq!(code(0), "aa");
        assert_eq!(code(3), "aa");
        assert_eq!(code(4), "ae");
        assert_eq!(code(247), "jn");
        // grass, normal shade: 0x7FB238 * 220/255
        assert_eq!(rgb(1 * 4 + 1), Some([0x6D, 0x99, 0x30]));
        assert_eq!(char_expr(4), "(('%.5s' * #s) - ('%.4s' * #s))");
    }

    #[test]
    fn cell_size_follows_the_box() {
        let mut e = els()[0].clone();
        for (size, k) in [(96, 3.0), (80, 2.5), (64, 2.0), (160, 5.0), (300, 9.375), (20, 1.0)] {
            e["size"] = json!([size, size]);
            assert_eq!(cell_px(&e), k, "size {}", size);
        }
        e["mapCells"] = json!(48);
        e["size"] = json!([96, 96]);
        assert_eq!((cells(&e), cell_px(&e)), (48, 2.0));
        e["mapCells"] = json!(41);
        assert_eq!(cells(&e), 40);
    }

    /// For every Detail, ring setting and slide, no drawn cell reaches outside the ring's outer edge
    #[test]
    fn circle_cells_stay_inside_the_ring() {
        for n in [32usize, 40, 48] {
            for (size, width, out) in [(96, None, None), (96, Some(4.0), Some(1.0)), (96, Some(12.0), Some(4.0)), (40, None, None), (75, Some(2.0), Some(0.5))] {
                let mut el = json!({ "type": "minimap", "size": [size, size], "mapCells": n, "mapShape": "circle" });
                if let Some(w) = width { el["mapRingWidth"] = json!(w); }
                if let Some(o) = out { el["mapRingOut"] = json!(o); }
                let (outer, inner) = ring(&el);
                assert!(inner < outer);
                let h = n as f64 / 2.0;
                for sx in 0..SLIDE_STEPS {
                    for sy in 0..SLIDE_STEPS {
                        let (fx, fy) = (sx as f64 / SLIDE_STEPS as f64, sy as f64 / SLIDE_STEPS as f64);
                        for r in 0..=n {
                            for c in 0..=n {
                                if !cell_in_shape(n, true, circle_reach(outer), r, c) { continue; }
                                let (x0, y0) = (c as f64 - fx, r as f64 - fy);
                                let (x1, y1) = (x0 + 1.0 + MAX_OVERLAP, y0 + 1.0 + MAX_OVERLAP);
                                for (x, y) in [(x0, y0), (x1, y0), (x0, y1), (x1, y1)] {
                                    let d = ((x - h).powi(2) + (y - h).powi(2)).sqrt();
                                    assert!(d <= outer, "n {} cell {},{} reaches {:.2} > {:.2}", n, c, r, d, outer);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    #[test]
    fn spacers_add_up_to_the_slide() {
        for k in [1.0, 1.5, 2.0, 2.5, 3.0, 5.0, 2.344] {
            let sp = slide_spacers(k, 4, true);
            let total: f64 = sp.iter().map(|o| o.as_object().unwrap().values().next().unwrap()["size"][0].as_f64().unwrap()).sum();
            assert!((total - k).abs() < 0.01, "k {} total {}", k, total);   // slide 'a' (0): all shown = one whole cell
        }
    }

    #[test]
    fn element_adds_ui_store_textures_and_config() {
        let e = els();
        let files = files_for(&e);
        assert_eq!(files["ui/_ui_defs.json"]["ui_defs"], json!([UI_FILE]));
        let ui = serde_json::to_string(&files[UI_FILE]).unwrap();
        // first cell: letters 8..9 of the data (KZMg + X + Y + D = 7)
        assert!(ui.contains("textures/kaizercore_map/c' + (('%.9s' * #s) - ('%.7s' * #s))"));
        assert!(ui.contains("binding_name_override\":\"#kzm_saved"));
        let mods = serde_json::to_string(&files["ui/hud_screen.json"]["root_panel"]["modifications"]).unwrap();
        assert!(mods.contains("kz_map_store@kaizercore_minimap.store"));
        assert!(mods.contains("kz_minimap@kaizercore_minimap.root"));
        let tt = serde_json::to_string(&files["ui/hud_screen.json"]["hud_title_text"]).unwrap();
        assert!(tt.contains("#hud_subtitle_text_string - 'KZMg'"));
        assert_eq!(tt.matches("hud_title_text_string - '@zelisce").count(), 1);
        // game coordinates hidden by default
        assert!(serde_json::to_string(&files["ui/hud_screen.json"]["player_position"]).unwrap().contains("(false)"));
        // the whole panel (background, ring, arrow) hides without a map
        assert_eq!(panel(&files)["size"], json!([96, 96]));
        assert!(serde_json::to_string(&panel(&files)["bindings"]).unwrap().contains("KZMgOFF"));
        assert_eq!(part(&files, "clip")["clips_children"], json!(true));
        assert!(serde_json::to_string(part(&files, "player")).unwrap().contains("arrow_' + (('%.7s' * #s) - ('%.6s' * #s))"));
        assert_eq!(cell_count(&files), 33 * 33);
        // home pins: PINS pictures after the cells, each read from its 4 letters
        assert!(ui.contains("\"pin4\""));
        assert!(ui.contains("textures/kaizercore_map/pin"));
        let first_pin = HEAD_LEN + 2 * 33 * 33;
        assert!(ui.contains(&char_expr(first_pin)));
        assert!(config_yml_section(&e).contains("shape: square
  pins: 5"));
        let tex = textures(&e);
        assert!(tex.len() > 200);
        assert!(tex.iter().any(|(p, _)| p.ends_with("/arrow_p.png")));
        assert!(config_yml_section(&e).contains("blocks-per-cell: 4\n  cells: 32"));
        // circle: corners left out, ring frame for its Detail
        let mut round = els();
        round[0]["mapShape"] = json!("circle");
        let f2 = files_for(&round);
        let n = cell_count(&f2);
        assert!(n > 700 && n < 900, "{}", n);
        assert!(serde_json::to_string(&f2[UI_FILE]).unwrap().contains("kaizercore_map/ring_hud"));
        // Detail 48: 49 x 49 grid, coordinates option off
        let mut sharp = els();
        sharp[0]["mapCells"] = json!(48);
        sharp[0]["mapHideCoords"] = json!(false);
        let f3 = files_for(&sharp);
        assert_eq!(cell_count(&f3), 49 * 49);
        assert!(f3["ui/hud_screen.json"].get("player_position").is_none());
        // no element: nothing added
        let none = files_for(&[]);
        assert!(none.get(UI_FILE).is_none());
        assert!(textures(&[]).is_empty());
    }
}
