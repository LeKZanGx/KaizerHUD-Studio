//! Minimap element (HUD Studio): the map KaizerCore sends as the SUBTITLE, drawn by the HUD pack.
//!
//! Data (KaizerCore `HudMap.data`): `KZMg` + X + Y + 2 letters per cell, 33 x 33 cells, row by row.
//! * Cells sit on fixed world squares (blocks-per-cell wide), so walking does not change what a cell shows.
//! * X / Y (`a`..`h`) = how far the player is inside the middle cell, in eighths of a cell; the pack slides the
//!   grid by that much (hidden spacer panels in stack panels), so the map glides instead of jumping a cell.
//! * Cell letters: `aa` = nothing, else the Minecraft map palette index `base * 4 + shade` as two letters.
//! * `KZMgOFF` hides the map.
//! The pack:
//! * `kz_map_store` keeps the last map after Bedrock clears the subtitle (same trick as `kz_hud_store`);
//! * the element's box (32 cells of `k` px, k = 2..5) clips a 33 x 33 grid of pictures
//!   (`textures/kaizercore_map/c<2 letters>`); the player is a red dot fixed in the middle;
//! * the vanilla title panel stays hidden while the subtitle is map data (it would show the raw letters).
//! KaizerCore reads `minimap:` in hud.yml (written here) to know the HUD draws the map.
//! Same format as KaizerCore's own fallback pack (HudMap.java): keep both in step.

use crate::codegen::{Files, HudChannel};
use crate::js::*;
use serde_json::{json, Value};
use std::io::Cursor;

/// Cells across the element's box
pub const CELLS: usize = 32;
/// Cells in the data (one more, so the sliding grid never shows a gap)
pub const DATA_CELLS: usize = 33;
/// "KZMg" + X + Y
pub const HEAD_LEN: usize = 6;
const MARK: &str = "KZMg";
/// slide steps per cell (letters a..h)
const SLIDE_STEPS: usize = 8;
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

/// Pixels per cell: the element's size snapped to 32 x 2..5 (64, 96, 128, 160 px), so every cell is whole pixels
pub fn cell_px(el: &Value) -> usize {
    let size = match get(el, "size") {
        Some(Value::Array(a)) if !a.is_empty() => a.iter().filter_map(|v| v.as_f64()).fold(f64::MAX, f64::min),
        _ => 96.0,
    };
    let s = if size == f64::MAX { 96.0 } else { size };
    ((s / CELLS as f64).round() as usize).clamp(2, 5)
}

/// "square" or "circle"
pub fn is_circle(el: &Value) -> bool {
    get(el, "mapShape").and_then(|v| v.as_str()) == Some("circle")
}

/* Circle: Bedrock can only clip to rectangles, so the round edge is made by leaving cells out and covering what
   is left with a ring. A cell is drawn only when all its corners stay inside CIRCLE_REACH wherever the grid
   slides (0..7/8 of a cell each way, +1 px overlap of up to half a cell); then the filled area never stops
   before 0.808 x RING_OUTER (worked out over every slide). The ring (outer edge RING_OUTER cells, one cell
   outside the box) covers from RING_INNER x RING_OUTER outwards: no cell sticks out, no gap shows inside.
   The test circle_edge_is_covered_by_the_ring checks both. */
/// furthest a drawn cell may reach from the centre, in cells
const CIRCLE_REACH: f64 = 16.9;
/// outer edge of the ring, in cells from the centre (the frame is one cell bigger than the box all round)
const RING_OUTER: f64 = 17.0;
/// inner edge of the ring as a share of its outer edge (below the 0.808 worked out above)
const RING_INNER: f64 = 0.8;
/// worst +1 px overlap, in cells (2 px cells)
const MAX_OVERLAP: f64 = 0.5;

/// A grid cell is drawn when it stays under the ring wherever the grid slides
fn cell_in_shape(circle: bool, r: usize, c: usize) -> bool {
    if !circle {
        return true;
    }
    let h = CELLS as f64 / 2.0;
    let last = (SLIDE_STEPS - 1) as f64 / SLIDE_STEPS as f64;
    for fx in [0.0, last] {
        for fy in [0.0, last] {
            let (x0, y0) = (c as f64 - fx, r as f64 - fy);
            let (x1, y1) = (x0 + 1.0 + MAX_OVERLAP, y0 + 1.0 + MAX_OVERLAP);
            for (x, y) in [(x0, y0), (x1, y0), (x0, y1), (x1, y1)] {
                if (x - h).powi(2) + (y - h).powi(2) > CIRCLE_REACH * CIRCLE_REACH {
                    return false;
                }
            }
        }
    }
    true
}

/// 128 x 128 white shape (antialiased): filled circle, ring, or square outline; tinted with `color` in the UI
fn shape_png(kind: &str) -> Vec<u8> {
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
            "ring_hud" => cover(c - d).min(cover(d - c * RING_INNER)),
            _ => {
                let inner = px.min(py).min(n as f64 - px).min(n as f64 - py);
                if inner <= border { 1.0 } else { 0.0 }
            }
        };
        image::Rgba([255, 255, 255, (a * 255.0).round() as u8])
    });
    encode(img)
}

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
        (format!("{}/ring_hud.png", TEX), shape_png("ring_hud")),
        (format!("{}/square_frame.png", TEX), shape_png("square_frame")),
    ];
    if let Some(bytes) = user_frame(el) {
        out.push((format!("{}/user_frame.png", TEX), bytes));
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
             minimap:\n  enabled: true\n  blocks-per-cell: {}\n",
            blocks_per_cell(el)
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
/// round(j k / 8) - round((j - 1) k / 8) px long, so the shown ones add up to (8 - slide) / 8 of a cell.
/// Invisible controls take no room in a stack panel.
fn slide_spacers(k: usize, at: usize, horizontal: bool) -> Vec<Value> {
    let mut out = vec![];
    let px = |j: usize| ((j * k) as f64 / SLIDE_STEPS as f64).round() as usize;
    for j in 1..=SLIDE_STEPS {
        let d = px(j) - px(j - 1);
        if d == 0 {
            continue;
        }
        let letters: Vec<String> = (0..=(SLIDE_STEPS - j)).map(|x| format!("({} = '{}')", char_expr(at), (b'a' + x as u8) as char)).collect();
        let size = if horizontal { json!([d, 1]) } else { json!([1, d]) };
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

/// The element's panel: background, clipped sliding grid, player dot, frame
fn map_panel(el: &Value) -> Value {
    let k = cell_px(el);
    let box_px = k * CELLS;
    let grid_px = k * DATA_CELLS;
    let circle = is_circle(el);

    let mut cells = Vec::with_capacity(DATA_CELLS * DATA_CELLS);
    for r in 0..DATA_CELLS {
        for c in 0..DATA_CELLS {
            if !cell_in_shape(circle, r, c) {
                continue;   // never drawn (the server still sends its letters: one format for every shape)
            }
            let i = r * DATA_CELLS + c;
            let s = HEAD_LEN + 2 * i;
            let e = s + 2;
            let mut o = Obj::new();
            o.insert(
                format!("c{}", i),
                json!({
                    "type": "image",
                    "texture": format!("{}/caa", TEX),
                    "keep_ratio": false,
                    // +1 px over the next cell: no seams when the GUI scale is not a whole number
                    "size": [k + 1, k + 1],
                    "offset": [c * k, r * k],
                    "anchor_from": "top_left",
                    "anchor_to": "top_left",
                    "bindings": [{
                        "binding_type": "view",
                        "source_control_name": "kzm",
                        "resolve_ancestor_scope": true,
                        "source_property_name": format!("('{}/c' + (('%.{}s' * #s) - ('%.{}s' * #s)))", TEX, e, s),
                        "target_property_name": "#texture"
                    }]
                }),
            );
            cells.push(Value::Object(o));
        }
    }

    // grid inside two stack panels: the spacers before it slide it right / down by (8 - slide) / 8 of a cell,
    // and the stack starts one cell up-left, so the grid's left edge is at -(slide / 8) cell
    let mut ycontrols = slide_spacers(k, HEAD_LEN - 1, false);
    ycontrols.push(json!({ "grid": { "type": "panel", "size": [grid_px, grid_px], "controls": cells } }));
    let mut xcontrols = slide_spacers(k, HEAD_LEN - 2, true);
    xcontrols.push(json!({ "sy": {
        "type": "stack_panel", "orientation": "vertical", "size": [grid_px, grid_px + k], "controls": ycontrols
    }}));
    let dot = k.max(2);
    let kzm = json!({ "kzm": {
        "type": "panel",
        "size": [box_px, box_px],
        "clips_children": true,
        "layer": 1,
        "bindings": [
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
        ],
        "controls": [
            { "sx": {
                "type": "stack_panel", "orientation": "horizontal",
                "anchor_from": "top_left", "anchor_to": "top_left",
                "offset": [-(k as i64), -(k as i64)],
                "size": [grid_px + k, grid_px + k],
                "controls": xcontrols
            }},
            { "player": {
                "type": "image", "texture": format!("{}/czz", TEX), "size": [dot, dot], "layer": 5
            }}
        ]
    }});

    let bg_alpha = num(el, "mapBgAlpha", 0.45).clamp(0.0, 1.0);
    let mut controls = vec![];
    if bg_alpha > 0.0 {
        let tex = if circle { format!("{}/round_bg", TEX) } else { "textures/ui/white_background".to_string() };
        controls.push(json!({ "bg": {
            "type": "image", "texture": tex, "keep_ratio": false, "color": rgb01(el, "mapBgColor", [0.0, 0.0, 0.0]),
            "alpha": bg_alpha, "size": [box_px + 4, box_px + 4], "layer": 0
        }}));
    }
    controls.push(kzm);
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
        // the ring is one cell outside the box all round (RING_OUTER); the outline / own picture a few px
        let pad = if own_frame {
            num(el, "mapFramePad", 6.0).max(0.0) as usize
        } else if circle {
            ((RING_OUTER - CELLS as f64 / 2.0) * 2.0 * k as f64).round() as usize
        } else {
            6
        };
        controls.push(json!({ "frame": {
            "type": "image", "texture": tex, "keep_ratio": false, "color": color,
            "size": [box_px + pad, box_px + pad], "layer": 3
        }}));
    }

    let mut panel = Obj::new();
    panel.insert("type".into(), json!("panel"));
    panel.insert("anchor_from".into(), get(el, "anchor_from").cloned().unwrap_or(json!("top_right")));
    panel.insert("anchor_to".into(), get(el, "anchor_to").cloned().unwrap_or(json!("top_right")));
    panel.insert("size".into(), json!([box_px, box_px]));
    panel.insert("offset".into(), spread(get(el, "offset")));
    let alpha = num(el, "alpha", 1.0);
    if alpha < 1.0 {
        panel.insert("alpha".into(), json!(alpha));
    }
    panel.insert("controls".into(), json!(controls));
    let layer = get(el, "layer").cloned().unwrap_or(json!(30));
    json!({
        "type": "panel",
        "size": ["100%", "100%"],
        "layer": layer,
        "controls": [{ "grid_map": Value::Object(panel) }]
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

    fn kzm(f: &Files) -> &Value {
        f[UI_FILE]["root"]["controls"][0]["grid_map"]["controls"].as_array().unwrap().iter()
            .find_map(|c| c.get("kzm")).unwrap()
    }

    fn cell_count(f: &Files) -> usize {
        let sy = &kzm(f)["controls"][0]["sx"]["controls"].as_array().unwrap().last().unwrap()["sy"];
        sy["controls"].as_array().unwrap().last().unwrap()["grid"]["controls"].as_array().unwrap().len()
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
    fn size_snaps_to_whole_pixel_cells() {
        let mut e = els()[0].clone();
        for (size, k) in [(96, 3), (100, 3), (60, 2), (130, 4), (300, 5), (20, 2)] {
            e["size"] = json!([size, size]);
            assert_eq!(cell_px(&e), k, "size {}", size);
        }
    }

    /// Wherever the grid slides, every drawn cell stays inside the ring's outer edge and the area up to the ring's
    /// inner edge is filled (checked on a fine grid of points, slides 0..7 / 8 both ways)
    #[test]
    fn circle_edge_is_covered_by_the_ring() {
        let h = CELLS as f64 / 2.0;
        let overlap = MAX_OVERLAP;
        for sx in 0..SLIDE_STEPS {
            for sy in 0..SLIDE_STEPS {
                let (fx, fy) = (sx as f64 / SLIDE_STEPS as f64, sy as f64 / SLIDE_STEPS as f64);
                let mut covered = vec![false; 200 * 200];
                for r in 0..DATA_CELLS {
                    for c in 0..DATA_CELLS {
                        if !cell_in_shape(true, r, c) {
                            continue;
                        }
                        // the cell's box on screen, in cells from the box's top left
                        let (x0, y0) = (c as f64 - fx, r as f64 - fy);
                        let (x1, y1) = (x0 + 1.0 + overlap, y0 + 1.0 + overlap);
                        for (x, y) in [(x0, y0), (x1, y0), (x0, y1), (x1, y1)] {
                            let d = ((x - h).powi(2) + (y - h).powi(2)).sqrt();
                            assert!(d <= RING_OUTER, "cell {},{} slide {},{} reaches {:.2}", c, r, sx, sy, d);
                        }
                        for py in 0..200 {
                            for px in 0..200 {
                                let (x, y) = (px as f64 / 200.0 * 34.0 - 1.0, py as f64 / 200.0 * 34.0 - 1.0);
                                if x >= x0 && x < x0 + 1.0 && y >= y0 && y < y0 + 1.0 {
                                    covered[py * 200 + px] = true;
                                }
                            }
                        }
                    }
                }
                for py in 0..200 {
                    for px in 0..200 {
                        let (x, y) = (px as f64 / 200.0 * 34.0 - 1.0, py as f64 / 200.0 * 34.0 - 1.0);
                        let d = ((x - h).powi(2) + (y - h).powi(2)).sqrt();
                        if d < RING_OUTER * RING_INNER {
                            assert!(covered[py * 200 + px], "gap at {:.2},{:.2} (r {:.2}) slide {},{}", x, y, d, sx, sy);
                        }
                    }
                }
            }
        }
    }

    #[test]
    fn spacers_add_up_to_the_slide() {
        for k in 2..=5 {
            let sp = slide_spacers(k, 4, true);
            let total: u64 = sp.iter().map(|o| o.as_object().unwrap().values().next().unwrap()["size"][0].as_u64().unwrap()).sum();
            assert_eq!(total as usize, k, "k {}", k);   // slide 'a' (0): all shown = one whole cell
        }
    }

    #[test]
    fn element_adds_ui_store_textures_and_config() {
        let e = els();
        let files = files_for(&e);
        assert_eq!(files["ui/_ui_defs.json"]["ui_defs"], json!([UI_FILE]));
        let ui = serde_json::to_string(&files[UI_FILE]).unwrap();
        assert!(ui.contains("textures/kaizercore_map/c' + (('%.8s' * #s) - ('%.6s' * #s))"));
        assert!(ui.contains("binding_name_override\":\"#kzm_saved"));
        let mods = serde_json::to_string(&files["ui/hud_screen.json"]["root_panel"]["modifications"]).unwrap();
        assert!(mods.contains("kz_map_store@kaizercore_minimap.store"));
        assert!(mods.contains("kz_minimap@kaizercore_minimap.root"));
        let tt = serde_json::to_string(&files["ui/hud_screen.json"]["hud_title_text"]).unwrap();
        assert!(tt.contains("#hud_subtitle_text_string - 'KZMg'"));
        assert_eq!(tt.matches("hud_title_text_string - '@zelisce").count(), 1);
        assert_eq!(files[UI_FILE]["root"]["controls"][0]["grid_map"]["size"], json!([96, 96]));
        assert_eq!(kzm(&files)["clips_children"], json!(true));
        assert_eq!(cell_count(&files), DATA_CELLS * DATA_CELLS);
        assert!(textures(&e).len() > 200);
        assert!(config_yml_section(&e).contains("blocks-per-cell: 4"));
        // circle: corners left out, ring frame
        let mut round = els();
        round[0]["mapShape"] = json!("circle");
        let f2 = files_for(&round);
        let n = cell_count(&f2);
        assert!(n > 700 && n < 800, "{}", n);
        assert!(serde_json::to_string(&f2[UI_FILE]).unwrap().contains("kaizercore_map/ring_hud"));
        // no element: nothing added
        let none = files_for(&[]);
        assert!(none.get(UI_FILE).is_none());
        assert!(textures(&[]).is_empty());
    }
}
