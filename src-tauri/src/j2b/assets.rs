//! Secondary resource-pack asset converters (all pure Rust, offline, zero external tools):
//! - Custom Blocks (`blockstates/*.json` -> `geyser_block_mappings.json`, `terrain_texture.json`, `flipbook_textures.json`)
//! - Custom Bitmap Fonts (all namespaces, single-char AND multi-char grids -> real Bedrock 16x16 `font/glyph_XX.png`)
//! - Custom Sounds (`assets/*/sounds.json` -> `sounds/sound_definitions.json` + copied `.ogg`)
//! - Language Overrides (`assets/*/lang/*.json` -> `lang/*.json`)

use crate::j2b::atlas::encode_rgba_png;
use crate::j2b::model::{parse_animation_meta, resolve_model_by_ref};
use crate::j2b::types::{
    normalize_ref, sanitize_id, split_ns, stable_short_id, ConversionDiagnostic, ModelElement,
};
use crate::j2b::vfs::PackVfs;
use image::{GenericImageView, ImageBuffer, Rgba, RgbaImage};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashMap};

/* ══════════════════════════ 1. Custom Blocks ══════════════════════════ */

pub struct ConvertedBlocks {
    pub block_mappings: Value,
    pub terrain_textures: BTreeMap<String, String>,
    pub copied_textures: BTreeMap<String, Vec<u8>>,
    pub geometries: BTreeMap<String, Vec<u8>>,
    pub flipbooks: Vec<Value>,
    pub count: usize,
}

pub fn convert_blocks(
    vfs: &PackVfs,
    namespace: &str,
    sprite_aliases: &HashMap<String, String>,
    diagnostics: &mut Vec<ConversionDiagnostic>,
) -> ConvertedBlocks {
    let mut blocks_map = Map::new();
    let mut terrain_textures: BTreeMap<String, String> = BTreeMap::new();
    let mut copied_textures: BTreeMap<String, Vec<u8>> = BTreeMap::new();
    let mut geometries: BTreeMap<String, Vec<u8>> = BTreeMap::new();
    let mut flipbooks: Vec<Value> = Vec::new();
    let mut flipbook_seen = std::collections::HashSet::new();
    let mut tex_render_cache: HashMap<(String, Option<[u8; 3]>), (&'static str, String)> = HashMap::new();
    let mut custom_block_geos: HashMap<String, (String, Vec<(String, String)>)> = HashMap::new();
    let mut needs_cross_geo = false;
    let mut count = 0usize;

    let mut register_block_tex = |tex_ref: &str,
                                  tint_rgb: Option<[u8; 3]>,
                                  terrain_textures: &mut BTreeMap<String, String>,
                                  copied_textures: &mut BTreeMap<String, Vec<u8>>,
                                  flipbooks: &mut Vec<Value>,
                                  flipbook_seen: &mut std::collections::HashSet<String>|
     -> (String, &'static str) {
        let cache_key = (tex_ref.to_string(), tint_rgb);
        if let Some(&(rm, ref key)) = tex_render_cache.get(&cache_key) {
            return (key.clone(), rm);
        }
        let (tns, tpath) = split_ns(tex_ref);
        let tint_suffix = tint_rgb
            .map(|[r, g, b]| format!("_{:02x}{:02x}{:02x}", r, g, b))
            .unwrap_or_default();
        let atlas_key = format!("{}_{}{}", sanitize_id(&tns), sanitize_id(&tpath), tint_suffix);
        let bed_tex_path = format!(
            "textures/zblocks/{}/{}{}",
            sanitize_id(&tns),
            tpath.strip_suffix(".png").unwrap_or(&tpath),
            tint_suffix
        );
        let mut render_method = "opaque";
        if let Some((_, tbytes)) = vfs.get_texture(tex_ref) {
            if let Ok(img) = image::load_from_memory(tbytes) {
                let (w, h) = img.dimensions();
                let mut rgba = img.to_rgba8();
                render_method = detect_render_method(&rgba);
                let out_bytes = if let Some([tr, tg, tb]) = tint_rgb {
                    if is_near_greyscale(&rgba) {
                        for p in rgba.pixels_mut() {
                            if p[3] > 0 {
                                p[0] = ((p[0] as u32 * tr as u32 + 127) / 255) as u8;
                                p[1] = ((p[1] as u32 * tg as u32 + 127) / 255) as u8;
                                p[2] = ((p[2] as u32 * tb as u32 + 127) / 255) as u8;
                            }
                        }
                        encode_rgba_png(&rgba).unwrap_or_else(|| tbytes.to_vec())
                    } else {
                        tbytes.to_vec()
                    }
                } else {
                    tbytes.to_vec()
                };
                if let Some(meta) = parse_animation_meta(vfs, tex_ref, w, h) {
                    if flipbook_seen.insert(atlas_key.clone()) {
                        let mut frames: Vec<u32> = Vec::new();
                        for &(idx, ticks) in &meta.frame_ticks {
                            for _ in 0..ticks.min(40) {
                                frames.push(idx);
                            }
                        }
                        flipbooks.push(json!({
                            "flipbook_texture": bed_tex_path,
                            "atlas_tile": atlas_key,
                            "ticks_per_frame": 1,
                            "frames": frames,
                            "blend_frames": meta.interpolate
                        }));
                    }
                }
                copied_textures.insert(format!("{}.png", bed_tex_path), out_bytes);
            }
        }
        terrain_textures.insert(atlas_key.clone(), bed_tex_path);
        tex_render_cache.insert(cache_key, (render_method, atlas_key.clone()));
        (atlas_key, render_method)
    };

    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !low.ends_with(".json") || !low.contains("/blockstates/") {
            continue;
        }
        let Some((ns, rel)) = extract_after_assets(path, "/blockstates/") else {
            continue;
        };
        let block_id = rel.strip_suffix(".json").unwrap_or(&rel);
        if block_id == "fire" || block_id == "barrier" {
            continue;
        }
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        let Ok(val) = serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')) else {
            continue;
        };
        let Some(variants) = val.get("variants").and_then(|v| v.as_object()) else {
            continue;
        };

        let mut state_overrides = Map::new();
        for (state_key, vdef) in variants {
            let entry = match vdef {
                Value::Array(arr) => arr.first(),
                Value::Object(_) => Some(vdef),
                _ => None,
            };
            let Some(obj) = entry.and_then(|v| v.as_object()) else {
                continue;
            };
            let Some(model_raw) = obj.get("model").and_then(|v| v.as_str()) else {
                continue;
            };
            let model_norm = normalize_ref(model_raw);
            // Skip unmodified vanilla blocks & `minecraft:block/empty`, while KEEPING custom block models
            // shipped in the pack's `assets/minecraft/models/` (e.g. CraftEngine's `block/custom/*`).
            // Also skip ItemsAdder `block/original/*` remaps (vanilla look kept for the real vanilla state)
            // and the block's own vanilla model, so Bedrock keeps native note block / mushroom / chorus behavior.
            let model_path = model_norm.split_once(':').map(|(_, p)| p).unwrap_or(&model_norm);
            if model_norm == "minecraft:block/empty"
                || model_path.starts_with("block/original/")
                || (model_norm.starts_with("minecraft:")
                    && (model_path == format!("block/{}", block_id) || !vfs.has_pack_model(&model_norm)))
            {
                continue;
            }

            let Some(resolved) = resolve_model_by_ref(vfs, &model_norm, sprite_aliases) else {
                diagnostics.push(ConversionDiagnostic {
                    level: "warn".into(),
                    category: "block".into(),
                    subject: format!("{}:{}[{}]", ns, block_id, state_key),
                    message: format!("Block model `{}` not found", model_norm),
                });
                continue;
            };

            let primary_tex = match resolved.used_textures.first() {
                Some(t) => t.clone(),
                None => continue,
            };

            let block_tint = if block_id.ends_with("_leaves")
                && resolved
                    .elements
                    .iter()
                    .any(|e| e.faces.values().any(|f| f.tintindex == Some(0)))
            {
                Some([72u8, 181, 24])
            } else {
                None
            };

            let (primary_atlas, primary_rm) = register_block_tex(
                &primary_tex,
                block_tint,
                &mut terrain_textures,
                &mut copied_textures,
                &mut flipbooks,
                &mut flipbook_seen,
            );

            let is_cross = is_cross_block_geometry(&resolved.elements)
                || matches!(block_id, "sugar_cane" | "oak_sapling");
            let is_custom_shape =
                !is_cross && !resolved.elements.is_empty() && !is_full_cube_block(&resolved.elements);

            let mut mat_instances = Map::new();
            let make_mat = |tex_key: &str, rm: &str, ao: bool, cross: bool| {
                json!({
                    "texture": tex_key,
                    "render_method": if cross && rm == "opaque" { "alpha_test" } else { rm },
                    "ambient_occlusion": if cross { false } else { ao },
                    "face_dimming": !cross
                })
            };

            let geo_id = if is_cross {
                needs_cross_geo = true;
                mat_instances.insert(
                    "*".into(),
                    make_mat(&primary_atlas, primary_rm, resolved.ambient_occlusion, true),
                );
                format!("geometry.{}.cross", namespace)
            } else if is_custom_shape {
                let (gid, mat_list) = custom_block_geos
                    .entry(model_norm.clone())
                    .or_insert_with(|| {
                        let hash = stable_short_id(&model_norm);
                        let gid = format!("geometry.{}.b_{}", namespace, hash);
                        let mut tex_to_key: HashMap<String, String> = HashMap::new();
                        let mut ordered_mats: Vec<(String, String)> = Vec::new();
                        tex_to_key.insert(primary_tex.clone(), "*".into());
                        ordered_mats.push(("*".into(), primary_tex.clone()));
                        let mut extra_idx = 1usize;
                        for el in &resolved.elements {
                            for face in el.faces.values() {
                                if !tex_to_key.contains_key(&face.texture) {
                                    let mk = format!("m{}", extra_idx);
                                    extra_idx += 1;
                                    tex_to_key.insert(face.texture.clone(), mk.clone());
                                    ordered_mats.push((mk, face.texture.clone()));
                                }
                            }
                        }
                        let geo_json = build_custom_block_geometry(&gid, &resolved.elements, &tex_to_key);
                        if let Ok(bytes) = serde_json::to_vec(&geo_json) {
                            geometries.insert(
                                format!("models/blocks/{}_b_{}.geo.json", namespace, hash),
                                bytes,
                            );
                        }
                        (gid, ordered_mats)
                    })
                    .clone();
                for (mk, tref) in mat_list {
                    let (ak, rm) = register_block_tex(
                        &tref,
                        block_tint,
                        &mut terrain_textures,
                        &mut copied_textures,
                        &mut flipbooks,
                        &mut flipbook_seen,
                    );
                    mat_instances.insert(mk, make_mat(&ak, rm, resolved.ambient_occlusion, false));
                }
                gid
            } else {
                mat_instances.insert(
                    "*".into(),
                    make_mat(&primary_atlas, primary_rm, resolved.ambient_occlusion, false),
                );
                if resolved.elements.len() == 1 {
                    let mut distinct: std::collections::HashSet<&str> = std::collections::HashSet::new();
                    for face in resolved.elements[0].faces.values() {
                        distinct.insert(face.texture.as_str());
                    }
                    if distinct.len() > 1 {
                        for (fname, face) in &resolved.elements[0].faces {
                            if matches!(fname.as_str(), "up" | "down" | "north" | "south" | "east" | "west") {
                                let (fk, frm) = register_block_tex(
                                    &face.texture,
                                    block_tint,
                                    &mut terrain_textures,
                                    &mut copied_textures,
                                    &mut flipbooks,
                                    &mut flipbook_seen,
                                );
                                mat_instances.insert(
                                    fname.clone(),
                                    make_mat(&fk, frm, resolved.ambient_occlusion, false),
                                );
                            }
                        }
                    }
                }
                "minecraft:geometry.full_block".to_string()
            };

            let rx = obj.get("x").and_then(|v| v.as_i64()).unwrap_or(0).rem_euclid(360);
            let ry = (-obj.get("y").and_then(|v| v.as_i64()).unwrap_or(0)).rem_euclid(360);

            let mut ov = Map::new();
            ov.insert(
                "name".into(),
                json!(format!(
                    "{}_{}",
                    namespace,
                    stable_short_id(&format!("{}:{}[{}]", ns, block_id, state_key))
                )),
            );
            ov.insert("geometry".into(), json!(geo_id));
            ov.insert("material_instances".into(), Value::Object(mat_instances));
            if is_cross || matches!(block_id, "tripwire" | "sugar_cane" | "oak_sapling") {
                ov.insert("collision_box".into(), json!(false));
            }
            if rx != 0 || ry != 0 {
                ov.insert(
                    "transformation".into(),
                    json!({
                        "rotation": [rx, ry, 0]
                    }),
                );
            }

            state_overrides.insert(state_key.clone(), Value::Object(ov));
            count += 1;
        }

        if !state_overrides.is_empty() {
            let full_block = format!("{}:{}", ns, block_id);
            // Prefix with our pack `namespace` so we NEVER collide with Geyser's built-in
            // `geyser_custom:brown_mushroom_block`, `red_mushroom_block`, or `mushroom_stem`
            // (a duplicate custom block identifier causes Bedrock to drop one and shift the entire world palette!).
            blocks_map.insert(
                full_block,
                json!({
                    "name": format!("{}_{}", namespace, sanitize_id(block_id)),
                    "included_in_creative_inventory": false,
                    "only_override_states": true,
                    "state_overrides": Value::Object(state_overrides)
                }),
            );
        }
    }

    if needs_cross_geo {
        let cross_geo = build_cross_block_geometry(namespace);
        if let Ok(bytes) = serde_json::to_vec(&cross_geo) {
            geometries.insert(format!("models/blocks/{}_cross.geo.json", namespace), bytes);
        }
    }

    ConvertedBlocks {
        block_mappings: json!({
            "format_version": 1,
            "blocks": Value::Object(blocks_map)
        }),
        terrain_textures,
        copied_textures,
        geometries,
        flipbooks,
        count,
    }
}

fn is_cross_block_geometry(elements: &[ModelElement]) -> bool {
    if elements.len() == 2 {
        return elements.iter().all(|e| {
            ((e.to[0] - e.from[0]).abs() < 0.5) || ((e.to[2] - e.from[2]).abs() < 0.5)
        });
    }
    false
}

/// Returns `true` when `elements` represents an unrotated full 16x16x16 unit cube block.
fn is_full_cube_block(elements: &[ModelElement]) -> bool {
    if elements.len() != 1 {
        return false;
    }
    let e = &elements[0];
    if e.rotation.is_some() {
        return false;
    }
    let x1 = e.from[0].min(e.to[0]);
    let y1 = e.from[1].min(e.to[1]);
    let z1 = e.from[2].min(e.to[2]);
    let x2 = e.from[0].max(e.to[0]);
    let y2 = e.from[1].max(e.to[1]);
    let z2 = e.from[2].max(e.to[2]);
    x1.abs() < 0.01
        && y1.abs() < 0.01
        && z1.abs() < 0.01
        && (x2 - 16.0).abs() < 0.01
        && (y2 - 16.0).abs() < 0.01
        && (z2 - 16.0).abs() < 0.01
}

/// Returns `true` when non-transparent pixels in `rgba` are greyscale (e.g. vanilla-tinted leaf masks).
fn is_near_greyscale(rgba: &RgbaImage) -> bool {
    let mut opaque = 0usize;
    let mut grey = 0usize;
    for p in rgba.pixels() {
        if p[3] > 32 {
            opaque += 1;
            let dr = (p[0] as i32 - p[1] as i32).abs();
            let dg = (p[1] as i32 - p[2] as i32).abs();
            let db = (p[0] as i32 - p[2] as i32).abs();
            if dr <= 14 && dg <= 14 && db <= 14 {
                grey += 1;
            }
        }
    }
    opaque > 0 && (grey * 100 / opaque) >= 85
}

fn round4_block(v: f32) -> f64 {
    ((v as f64) * 10000.0).round() / 10000.0
}

/// Build a Bedrock `1.21.0` custom block geometry (`models/blocks/*.geo.json`) from Java block model elements
/// (trapdoors, fence gates, slabs, stairs, doors, anvils, pressure plates, cacti, etc.).
fn build_custom_block_geometry(
    geo_id: &str,
    elements: &[ModelElement],
    tex_to_mat_key: &HashMap<String, String>,
) -> Value {
    let multi_mat = tex_to_mat_key.len() > 1;
    let mut cubes = Vec::with_capacity(elements.len());

    for el in elements {
        let mut x1 = el.from[0].min(el.to[0]);
        let mut y1 = el.from[1].min(el.to[1]);
        let mut z1 = el.from[2].min(el.to[2]);
        let mut x2 = el.from[0].max(el.to[0]);
        let mut y2 = el.from[1].max(el.to[1]);
        let mut z2 = el.from[2].max(el.to[2]);

        if let Some(ref rot) = el.rotation {
            if rot.rescale {
                let c = (rot.angle.to_radians()).cos().abs();
                let s = if c > 0.1 { 1.0 / c } else { 1.0 };
                let [ox, oy, oz] = rot.origin;
                match rot.axis {
                    'x' => {
                        y1 = oy + (y1 - oy) * s;
                        y2 = oy + (y2 - oy) * s;
                        z1 = oz + (z1 - oz) * s;
                        z2 = oz + (z2 - oz) * s;
                    }
                    'y' => {
                        x1 = ox + (x1 - ox) * s;
                        x2 = ox + (x2 - ox) * s;
                        z1 = oz + (z1 - oz) * s;
                        z2 = oz + (z2 - oz) * s;
                    }
                    'z' => {
                        x1 = ox + (x1 - ox) * s;
                        x2 = ox + (x2 - ox) * s;
                        y1 = oy + (y1 - oy) * s;
                        y2 = oy + (y2 - oy) * s;
                    }
                    _ => {}
                }
            }
        }

        let origin = [-x2 + 8.0, y1, z1 - 8.0];
        let size = [x2 - x1, y2 - y1, z2 - z1];

        let mut uv_map = Map::new();
        for (fname, face) in &el.faces {
            if !matches!(fname.as_str(), "up" | "down" | "north" | "south" | "east" | "west") {
                continue;
            }
            let (u, v, uw, vh) = if fname == "up" || fname == "down" {
                (
                    face.uv[2],
                    face.uv[3],
                    face.uv[0] - face.uv[2],
                    face.uv[1] - face.uv[3],
                )
            } else {
                (
                    face.uv[0],
                    face.uv[1],
                    face.uv[2] - face.uv[0],
                    face.uv[3] - face.uv[1],
                )
            };
            let mut face_obj = Map::new();
            face_obj.insert("uv".into(), json!([round4_block(u), round4_block(v)]));
            face_obj.insert("uv_size".into(), json!([round4_block(uw), round4_block(vh)]));
            if face.rotation != 0 {
                face_obj.insert("uv_rotation".into(), json!(face.rotation));
            }
            if multi_mat {
                if let Some(mk) = tex_to_mat_key.get(&face.texture) {
                    if mk != "*" {
                        face_obj.insert("material_instance".into(), json!(mk));
                    }
                }
            }
            uv_map.insert(fname.clone(), Value::Object(face_obj));
        }

        if uv_map.is_empty() {
            continue;
        }

        let mut cube = Map::new();
        cube.insert(
            "origin".into(),
            json!([
                round4_block(origin[0]),
                round4_block(origin[1]),
                round4_block(origin[2])
            ]),
        );
        cube.insert(
            "size".into(),
            json!([
                round4_block(size[0]),
                round4_block(size[1]),
                round4_block(size[2])
            ]),
        );
        if let Some(ref rot) = el.rotation {
            let bed_rot = match rot.axis {
                'x' => [-rot.angle, 0.0, 0.0],
                'y' => [0.0, -rot.angle, 0.0],
                'z' => [0.0, 0.0, rot.angle],
                _ => [0.0, 0.0, 0.0],
            };
            let bed_piv = [-rot.origin[0] + 8.0, rot.origin[1], rot.origin[2] - 8.0];
            cube.insert(
                "pivot".into(),
                json!([
                    round4_block(bed_piv[0]),
                    round4_block(bed_piv[1]),
                    round4_block(bed_piv[2])
                ]),
            );
            cube.insert(
                "rotation".into(),
                json!([
                    round4_block(bed_rot[0]),
                    round4_block(bed_rot[1]),
                    round4_block(bed_rot[2])
                ]),
            );
        }
        cube.insert("uv".into(), Value::Object(uv_map));
        cubes.push(Value::Object(cube));
    }

    json!({
        "format_version": "1.21.0",
        "minecraft:geometry": [{
            "description": {
                "identifier": geo_id,
                "texture_width": 16,
                "texture_height": 16,
                "visible_bounds_width": 2,
                "visible_bounds_height": 2,
                "visible_bounds_offset": [0, 0.5, 0]
            },
            "bones": [{
                "name": "block",
                "pivot": [0, 0, 0],
                "cubes": Value::Array(cubes)
            }]
        }]
    })
}

/// Shared Bedrock `1.12.0` crossed-plane block geometry (`geometry.<ns>.cross`) for custom flowers, crops & plants.
fn build_cross_block_geometry(namespace: &str) -> Value {
    json!({
        "format_version": "1.12.0",
        "minecraft:geometry": [{
            "description": {
                "identifier": format!("geometry.{}.cross", namespace),
                "texture_width": 16,
                "texture_height": 16,
                "visible_bounds_width": 2,
                "visible_bounds_height": 2,
                "visible_bounds_offset": [0, 0.5, 0]
            },
            "bones": [{
                "name": "cross",
                "pivot": [0, 0, 0],
                "cubes": [
                    {
                        "origin": [-8, 0, 0],
                        "size": [16, 16, 0],
                        "pivot": [0, 8, 0],
                        "rotation": [0, 45, 0],
                        "uv": {
                            "north": { "uv": [0, 0], "uv_size": [16, 16] },
                            "south": { "uv": [0, 0], "uv_size": [16, 16] }
                        }
                    },
                    {
                        "origin": [-8, 0, 0],
                        "size": [16, 16, 0],
                        "pivot": [0, 8, 0],
                        "rotation": [0, -45, 0],
                        "uv": {
                            "north": { "uv": [0, 0], "uv_size": [16, 16] },
                            "south": { "uv": [0, 0], "uv_size": [16, 16] }
                        }
                    }
                ]
            }]
        }]
    })
}

fn detect_render_method(img: &RgbaImage) -> &'static str {
    let mut has_zero = false;
    let mut has_semi = false;
    for p in img.pixels() {
        let a = p.0[3];
        if a == 0 {
            has_zero = true;
        } else if a < 250 {
            has_semi = true;
            break;
        }
    }
    if has_semi {
        "blend"
    } else if has_zero {
        "alpha_test"
    } else {
        "opaque"
    }
}

/* ══════════════════════════ 2. Bitmap Fonts (16x16 `font/glyph_XX.png`) ══════════════════════════ */

#[derive(Debug, Clone)]
pub struct ExtractedGlyph {
    pub codepoint: u32,
    pub name: String,
    pub source_font: String,
    pub width: u32,
    pub height: u32,
    pub provider_height: i32,
    pub provider_ascent: i32,
    /// True when the glyph looks like a full Chest GUI background (large height or `gui`/`menu` texture path)
    pub is_gui_candidate: bool,
    /// True when this glyph should be packed into Bedrock `font/glyph_XX.png` as an Emoji/Icon
    pub include_as_emoji: bool,
    pub png_bytes: Vec<u8>,
    /// Set when the Java pack draws this icon on a non-PUA codepoint (e.g. Hyronic `U+1388`, `U+4E20`):
    /// the icon is packed on `codepoint` (a free PUA slot) instead, and KaizerCore swaps the character in
    /// the item text it sends to Bedrock players. Writing the Java page itself would replace a whole native
    /// Bedrock language page (Cherokee, kana, CJK).
    pub java_codepoint: Option<u32>,
}

/// Free PUA slots for non-PUA Java icons (below CraftEngine's `U+F800..` offset characters).
const REMAP_PUA: std::ops::RangeInclusive<u32> = 0xF000..=0xF7FF;

/// Move every non-PUA small icon to a free PUA codepoint (see [`ExtractedGlyph::java_codepoint`]).
/// Deterministic: candidates are allocated in Java codepoint order.
fn remap_non_pua_icons(glyphs: &mut BTreeMap<u32, ExtractedGlyph>, candidates: BTreeMap<u32, ExtractedGlyph>) {
    let mut next = *REMAP_PUA.start();
    for (java_cp, mut g) in candidates {
        while next <= *REMAP_PUA.end() && glyphs.contains_key(&next) {
            next += 1;
        }
        if next > *REMAP_PUA.end() {
            break;
        }
        g.codepoint = next;
        g.java_codepoint = Some(java_cp);
        glyphs.insert(next, g);
        next += 1;
    }
}

/// `(java_codepoint, bedrock_codepoint)` of every remapped icon that is packed as an emoji.
pub fn glyph_remaps(glyphs: &BTreeMap<u32, ExtractedGlyph>) -> Vec<(u32, u32)> {
    let mut v: Vec<(u32, u32)> = glyphs
        .values()
        .filter(|g| g.include_as_emoji)
        .filter_map(|g| g.java_codepoint.map(|j| (j, g.codepoint)))
        .collect();
    v.sort();
    v
}

#[allow(dead_code)]
pub struct ConvertedFonts {
    /// `font/glyph_E0.png` -> PNG bytes
    pub glyph_sheets: BTreeMap<String, Vec<u8>>,
    pub sheet_counts: BTreeMap<String, usize>,
    pub glyph_count: usize,
    pub provider_count: usize,
}

/// Extract all BMP bitmap font glyphs across all namespaces (`assets/*/font/*.json`),
/// automatically classifying small icons as Emojis and large images (`height >= 40` or `gui`/`menu` path)
/// as Chest GUI candidates.
pub fn extract_font_glyphs(
    vfs: &PackVfs,
    diagnostics: &mut Vec<ConversionDiagnostic>,
) -> BTreeMap<u32, ExtractedGlyph> {
    let mut glyphs: BTreeMap<u32, ExtractedGlyph> = BTreeMap::new();
    let mut seen_providers: std::collections::HashSet<(String, String)> =
        std::collections::HashSet::new();
    let mut seen_missing_tex: std::collections::HashSet<String> = std::collections::HashSet::new();
    let mut decoded_grid_cache: HashMap<String, RgbaImage> = HashMap::new();
    let mut non_pua_icons: BTreeMap<u32, ExtractedGlyph> = BTreeMap::new();

    // Detect Java-only KaizerGUI Studio / Dialogue Studio / HUD font namespaces so their
    // internal UI tiles never steal PUA codepoints from `minecraft:default` Chest GUIs/emojis.
    let mut skip_ns: std::collections::HashSet<String> = std::collections::HashSet::new();
    let mut font_files: Vec<(&str, &[u8])> = Vec::new();
    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !low.ends_with(".json") || !low.contains("/font/") {
            continue;
        }
        let rel = low.find("assets/").map(|i| &low[i..]).unwrap_or(&low);
        if let Some(after) = rel.strip_prefix("assets/") {
            if let Some(ns) = after.split('/').next() {
                if ns.starts_with("kaizer")
                    || ns.starts_with("kzdlg")
                    || ns == "betterhud"
                    || ns == "bedrockhex"
                    || ns == "mythichud"
                    || ns == "happyhud"
                    || rel.ends_with("/font/kz_skin.json")
                    || rel.ends_with("/font/kz_map.json")
                    || rel.ends_with("/font/dlg_sp.json")
                    || rel.ends_with("/font/dlg_t0.json")
                    || rel.ends_with("/font/dlg.json")
                {
                    skip_ns.insert(ns.to_string());
                }
            }
        }
        font_files.push((path, bytes));
    }

    // Prioritize `assets/minecraft/font/default.json` FIRST so default Chest GUI & emoji
    // codepoints always win collisions over secondary plugin namespaces.
    font_files.sort_by(|(a, _), (b, _)| {
        let prio = |p: &str| -> u8 {
            let low = p.to_ascii_lowercase();
            let rel = low.find("assets/").map(|i| &low[i..]).unwrap_or(&low);
            if rel == "assets/minecraft/font/default.json" {
                0
            } else if rel == "assets/minecraft/font/uniform.json" {
                4
            } else if rel.starts_with("assets/minecraft/font/") {
                1
            } else if rel.starts_with("assets/_iainternal/font/")
                || rel.starts_with("assets/itemsadder/font/")
                || rel.starts_with("assets/craftengine/font/")
                || rel.starts_with("assets/nexo/font/")
                || rel.starts_with("assets/oraxen/font/")
            {
                2
            } else if rel.ends_with("/font/default.json") {
                3
            } else {
                5
            }
        };
        prio(a).cmp(&prio(b)).then_with(|| a.cmp(b))
    });

    for (path, bytes) in font_files {
        let low = path.to_ascii_lowercase();
        let rel = low.find("assets/").map(|i| &low[i..]).unwrap_or(&low);
        if let Some(after) = rel.strip_prefix("assets/") {
            if let Some(ns) = after.split('/').next() {
                if skip_ns.contains(ns) {
                    continue;
                }
            }
        }
        if rel == "assets/minecraft/font/alt.json" || rel == "assets/minecraft/font/illageralt.json" {
            continue;
        }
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
            let ptype = prov.get("type").and_then(|v| v.as_str()).unwrap_or("");
            if ptype != "bitmap" {
                continue;
            }
            let Some(file_raw) = prov.get("file").and_then(|v| v.as_str()) else {
                continue;
            };
            let Some(chars_arr) = prov.get("chars").and_then(|v| v.as_array()) else {
                continue;
            };
            let rows: Vec<Vec<char>> = chars_arr
                .iter()
                .filter_map(|v| v.as_str().map(|s| s.chars().collect::<Vec<_>>()))
                .collect();
            if rows.is_empty() {
                continue;
            }

            let tex_ref = file_raw.strip_suffix(".png").unwrap_or(file_raw);
            let tex_norm = normalize_ref(tex_ref);
            let row_count = rows.len() as u32;
            let col_count = rows.iter().map(|r| r.len()).max().unwrap_or(1).max(1) as u32;

            // Deduplicate identical providers repeated across `ia_overlay_*` version folders
            let mut hasher = std::collections::hash_map::DefaultHasher::new();
            std::hash::Hash::hash(&rows, &mut hasher);
            let prov_sig = format!(
                "{}x{}:{:016x}",
                row_count,
                col_count,
                std::hash::Hasher::finish(&hasher)
            );
            if !seen_providers.insert((tex_norm.clone(), prov_sig)) {
                continue;
            }

            let provider_height = prov.get("height").and_then(|v| v.as_i64()).unwrap_or(8) as i32;
            let provider_ascent = prov.get("ascent").and_then(|v| v.as_i64()).unwrap_or(7) as i32;
            // Skip negative/zero-height bitmap providers (e.g. CraftEngine `space_split.png` negative-offset hacks)
            if provider_height <= 0 {
                continue;
            }

            let Some((_, png_bytes)) = vfs.get_texture(tex_ref) else {
                if seen_missing_tex.insert(tex_norm) {
                    diagnostics.push(ConversionDiagnostic {
                        level: "warn".into(),
                        category: "font".into(),
                        subject: file_raw.into(),
                        message: "Bitmap font texture not found in pack".into(),
                    });
                }
                continue;
            };
            let file_stem = tex_ref
                .rsplit(['/', ':'])
                .next()
                .unwrap_or("glyph")
                .to_string();
            let low_file = file_raw.to_ascii_lowercase();
            let path_looks_gui = low_file.contains("/gui/")
                || low_file.contains("/guis/")
                || low_file.contains("/menu/")
                || low_file.contains("chest");

            // Fast path: 1x1 single-character provider -> keep original PNG bytes without decode/re-encode!
            // - Unicode Private Use Area (`U+E000..=U+F8FF`) is eligible for both Emojis & Chest GUIs.
            // - Non-PUA BMP codepoints (`U+0080..=U+FFFF`, e.g. CraftEngine `font/gui.json` allocating
            //   `U+4E00..`) are allowed STRICTLY as Chest GUI candidates (`include_as_emoji: false`),
            //   because Chest GUIs export to `ui/chest_screen.json` + `textures/zgui/` and NEVER write
            //   to `font/glyph_XX.png` (so Bedrock's native CJK/language font pages stay untouched).
            if row_count == 1 && col_count == 1 {
                if let Some(&ch) = rows[0].first() {
                    let cp = ch as u32;
                    let is_pua = is_pua_glyph_codepoint(cp);
                    let (w, h) = crate::j2b::atlas::png_dimensions_fast(png_bytes)
                        .or_else(|| {
                            image::load_from_memory(png_bytes)
                                .ok()
                                .map(|i| i.dimensions())
                        })
                        .unwrap_or((16, 16));
                    let is_gui = provider_height >= 40 || h >= 64 || w >= 120 || path_looks_gui;
                    let non_pua = (0x0080..=0xFFFF).contains(&cp) && !is_pua;
                    let allow_non_pua_gui = is_gui && non_pua;
                    let glyph = ExtractedGlyph {
                        codepoint: cp,
                        name: file_stem,
                        source_font: path.to_string(),
                        width: w,
                        height: h,
                        provider_height,
                        provider_ascent,
                        is_gui_candidate: is_gui,
                        include_as_emoji: !is_gui && is_pua,
                        png_bytes: png_bytes.to_vec(),
                        java_codepoint: None,
                    };
                    if is_pua || allow_non_pua_gui {
                        glyphs.insert(cp, glyph);
                    } else if non_pua && !is_gui {
                        // Small icon on a native language page: packed on a free PUA slot instead
                        non_pua_icons.entry(cp).or_insert(ExtractedGlyph { include_as_emoji: true, ..glyph });
                    }
                }
                continue;
            }

            // Skip vanilla text-font grids (ASCII / accented / nonlatin / sga / illageralt) so we never
            // waste time slicing standard text sheets or overwrite Bedrock's global ASCII glyph page.
            if is_vanilla_text_font_sheet(&tex_norm) {
                continue;
            }

            // Pre-check whether this multi-char grid contains any PUA emoji/GUI codepoint (`U+E000..=U+F8FF`)
            // BEFORE decoding its PNG (instantly skips massive custom text/language font sheets!).
            let has_eligible = rows.iter().any(|row| {
                row.iter().any(|&ch| is_pua_glyph_codepoint(ch as u32))
            });
            if !has_eligible {
                continue;
            }

            // Multi-char grid provider -> decode once (cached) & slice only non-empty PUA cells
            if !decoded_grid_cache.contains_key(&tex_norm) {
                let Ok(img) = image::load_from_memory(png_bytes) else {
                    continue;
                };
                decoded_grid_cache.insert(tex_norm.clone(), img.to_rgba8());
            }
            let Some(rgba) = decoded_grid_cache.get(&tex_norm) else {
                continue;
            };
            let (img_w, img_h) = rgba.dimensions();
            if img_w < col_count || img_h < row_count {
                continue;
            }
            let cell_w = (img_w / col_count).max(1);
            let cell_h = (img_h / row_count).max(1);

            for (r_idx, row) in rows.iter().enumerate() {
                for (c_idx, &ch) in row.iter().enumerate() {
                    let cp = ch as u32;
                    if !is_pua_glyph_codepoint(cp) {
                        continue;
                    }
                    let x0 = (c_idx as u32) * cell_w;
                    let y0 = (r_idx as u32) * cell_h;
                    // Skip completely transparent / blank cells without allocating or PNG-encoding!
                    if !cell_has_visible_pixel(rgba, x0, y0, cell_w, cell_h) {
                        continue;
                    }
                    let sub = image::imageops::crop_imm(rgba, x0, y0, cell_w, cell_h).to_image();
                    if let Some(cell_png) = encode_rgba_png(&sub) {
                        let is_gui = provider_height >= 40 || cell_h >= 64 || cell_w >= 120;
                        glyphs.insert(
                            cp,
                            ExtractedGlyph {
                                codepoint: cp,
                                name: format!("{}_{}_{}", file_stem, r_idx, c_idx),
                                source_font: path.to_string(),
                                width: cell_w,
                                height: cell_h,
                                provider_height,
                                provider_ascent,
                                is_gui_candidate: is_gui,
                                include_as_emoji: !is_gui,
                                png_bytes: cell_png,
                                java_codepoint: None,
                            },
                        );
                    }
                }
            }
        }
    }

    // A Java icon that also exists as a real PUA/GUI glyph keeps that one
    non_pua_icons.retain(|cp, _| !glyphs.contains_key(cp));
    remap_non_pua_icons(&mut glyphs, non_pua_icons);
    glyphs
}

fn is_vanilla_text_font_sheet(tex_norm: &str) -> bool {
    let low = tex_norm.to_ascii_lowercase();
    matches!(
        low.as_str(),
        "minecraft:font/ascii"
            | "minecraft:font/accented"
            | "minecraft:font/nonlatin_european"
            | "minecraft:font/ascii_sga"
            | "minecraft:font/sga"
            | "minecraft:font/illageralt"
    ) || low.starts_with("minecraft:font/unicode_page_")
}

fn is_pua_glyph_codepoint(cp: u32) -> bool {
    // Only Unicode Private Use Area (`U+E000..=U+F8FF` -> Bedrock `font/glyph_E0.png`..`glyph_F8.png`)
    // is safe for custom server emojis, icons, ranks, and Chest GUIs without overwriting Bedrock's
    // native language/text glyph pages (`glyph_00`..`glyph_25`, Thai `glyph_0E`, etc.).
    (0xE000..=0xF8FF).contains(&cp)
}

fn cell_has_visible_pixel(rgba: &RgbaImage, x0: u32, y0: u32, w: u32, h: u32) -> bool {
    let img_w = rgba.width();
    let img_h = rgba.height();
    let x1 = (x0 + w).min(img_w);
    let y1 = (y0 + h).min(img_h);
    let raw = rgba.as_raw();
    for y in y0..y1 {
        let row_start = (y as usize * img_w as usize + x0 as usize) * 4;
        let row_end = (y as usize * img_w as usize + x1 as usize) * 4;
        if row_end <= raw.len() {
            for px in raw[row_start..row_end].chunks_exact(4) {
                if px[3] != 0 {
                    return true;
                }
            }
        }
    }
    false
}

/// Compile enabled Emoji glyphs into valid Bedrock 16x16 Unicode page sheets (`font/glyph_XX.png`).
///
/// Tested in game: Bedrock draws one sheet pixel as one GUI pixel whatever the sheet size (a 16 px icon in a
/// 16 px cell showed 16 GUI px tall; the same icon scaled to 32 px in a 64 px cell showed ~32). So a glyph
/// cannot be drawn smaller than its pixels without dropping pixels, and Java's `height` (which shrinks a 16 px
/// icon to 8 GUI px) is not applied: the icons keep every source pixel.
pub fn compile_glyph_sheets(glyphs: &BTreeMap<u32, ExtractedGlyph>) -> ConvertedFonts {
    let mut pages: BTreeMap<u8, HashMap<u8, RgbaImage>> = BTreeMap::new();
    let mut glyph_count = 0usize;

    for (&cp, g) in glyphs {
        if !g.include_as_emoji || !is_pua_glyph_codepoint(cp) {
            continue;
        }
        let Ok(img) = image::load_from_memory(&g.png_bytes) else {
            continue;
        };
        let page = (cp >> 8) as u8;
        let slot = (cp & 0xFF) as u8;
        pages.entry(page).or_default().insert(slot, img.to_rgba8());
        glyph_count += 1;
    }

    let mut glyph_sheets = BTreeMap::new();
    let mut sheet_counts = BTreeMap::new();
    for (page, slots) in pages {
        let count_on_page = slots.len();
        let max_dim = slots
            .values()
            .map(|im| im.width().max(im.height()))
            .max()
            .unwrap_or(16);
        let cell = max_dim.next_power_of_two().clamp(16, 128);
        let sheet_dim = cell * 16;
        let mut sheet: RgbaImage = ImageBuffer::from_pixel(sheet_dim, sheet_dim, Rgba([0, 0, 0, 0]));

        for (slot, img) in slots {
            let gx = (slot % 16) as u32 * cell;
            let gy = (slot / 16) as u32 * cell;
            let fitted = if img.width() == cell && img.height() == cell {
                img
            } else {
                let filter = if img.width() <= cell && img.height() <= cell {
                    image::imageops::FilterType::Nearest
                } else {
                    image::imageops::FilterType::Triangle
                };
                let scale = (cell as f32 / img.width().max(img.height()) as f32).min(1.0);
                let nw = ((img.width() as f32 * scale).round() as u32).clamp(1, cell);
                let nh = ((img.height() as f32 * scale).round() as u32).clamp(1, cell);
                let resized = image::imageops::resize(&img, nw, nh, filter);
                let mut padded = ImageBuffer::from_pixel(cell, cell, Rgba([0, 0, 0, 0]));
                let ox = (cell - nw) / 2;
                let oy = (cell - nh) / 2;
                image::imageops::overlay(&mut padded, &resized, ox as i64, oy as i64);
                padded
            };
            image::imageops::overlay(&mut sheet, &fitted, gx as i64, gy as i64);
        }

        if let Some(png) = encode_rgba_png(&sheet) {
            let key = format!("font/glyph_{:02X}.png", page);
            sheet_counts.insert(key.clone(), count_on_page);
            glyph_sheets.insert(key, png);
        }
    }

    ConvertedFonts {
        glyph_sheets,
        sheet_counts,
        glyph_count,
        provider_count: glyphs.len(),
    }
}

/// Convenience helper used by tests & direct calls: extract and compile all bitmap font glyphs.
#[allow(dead_code)]
pub fn convert_fonts(vfs: &PackVfs, diagnostics: &mut Vec<ConversionDiagnostic>) -> ConvertedFonts {
    let extracted = extract_font_glyphs(vfs, diagnostics);
    compile_glyph_sheets(&extracted)
}

/* ══════════════════════════ 3. Custom Sounds ══════════════════════════ */

pub struct ConvertedSounds {
    pub sound_definitions: Value,
    pub ogg_files: BTreeMap<String, Vec<u8>>,
    pub event_count: usize,
}

pub fn convert_sounds(vfs: &PackVfs) -> ConvertedSounds {
    let mut defs = Map::new();
    let mut ogg_files: BTreeMap<String, Vec<u8>> = BTreeMap::new();
    let mut event_count = 0usize;

    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !low.ends_with("/sounds.json") || !low.contains("assets/") {
            continue;
        }
        let Some((ns, _)) = extract_after_assets(path, "/sounds.json") else {
            continue;
        };
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        let Ok(val) = serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')) else {
            continue;
        };
        let Some(obj) = val.as_object() else {
            continue;
        };

        for (event_name, edef) in obj {
            let Some(sounds_arr) = edef.get("sounds").and_then(|v| v.as_array()) else {
                continue;
            };
            let mut bed_sounds = Vec::new();
            for s in sounds_arr {
                let (s_name, vol, pitch, stream) = match s {
                    Value::String(st) => (st.as_str(), None, None, false),
                    Value::Object(o) => (
                        o.get("name").and_then(|v| v.as_str()).unwrap_or(""),
                        o.get("volume").and_then(|v| v.as_f64()),
                        o.get("pitch").and_then(|v| v.as_f64()),
                        o.get("stream").and_then(|v| v.as_bool()).unwrap_or(false),
                    ),
                    _ => continue,
                };
                if s_name.is_empty() {
                    continue;
                }
                let (sns, spath) = if s_name.contains(':') {
                    split_ns(s_name)
                } else {
                    (ns.clone(), s_name.to_string())
                };
                let ogg_vfs = format!("assets/{}/sounds/{}.ogg", sns, spath);
                if let Some(ogg_bytes) = vfs.get(&ogg_vfs) {
                    let bed_rel = format!("sounds/{}/{}", sns, spath);
                    ogg_files.insert(format!("{}.ogg", bed_rel), ogg_bytes.to_vec());
                    let mut entry = Map::new();
                    entry.insert("name".into(), json!(bed_rel));
                    if let Some(v) = vol {
                        entry.insert("volume".into(), json!(v));
                    }
                    if let Some(p) = pitch {
                        entry.insert("pitch".into(), json!(p));
                    }
                    if stream {
                        entry.insert("stream".into(), json!(true));
                    }
                    bed_sounds.push(Value::Object(entry));
                }
            }
            if !bed_sounds.is_empty() {
                let key = if ns == "minecraft" {
                    event_name.clone()
                } else {
                    format!("{}.{}", ns, event_name)
                };
                defs.insert(
                    key,
                    json!({
                        "category": "neutral",
                        "sounds": bed_sounds
                    }),
                );
                event_count += 1;
            }
        }
    }

    ConvertedSounds {
        sound_definitions: json!({
            "format_version": "1.20.20",
            "sound_definitions": Value::Object(defs)
        }),
        ogg_files,
        event_count,
    }
}

/* ══════════════════════════ 4. Language Overrides ══════════════════════════ */

pub fn collect_lang_overrides(vfs: &PackVfs) -> BTreeMap<String, Value> {
    let mut merged: BTreeMap<String, Map<String, Value>> = BTreeMap::new();
    for (path, bytes) in vfs.iter() {
        let low = path.to_ascii_lowercase();
        if !low.ends_with(".json") || !low.contains("/lang/") || !low.contains("assets/") {
            continue;
        }
        let Some((ns, rel)) = extract_after_assets(path, "/lang/") else {
            continue;
        };
        if ns == "minecraft" {
            continue;
        }
        let lang_code = rel.strip_suffix(".json").unwrap_or(&rel).to_ascii_lowercase();
        let Ok(raw) = std::str::from_utf8(bytes) else {
            continue;
        };
        let Ok(val) = serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')) else {
            continue;
        };
        let Some(obj) = val.as_object() else {
            continue;
        };
        let dst = merged.entry(lang_code).or_default();
        for (k, v) in obj {
            dst.insert(k.clone(), v.clone());
        }
    }
    merged
        .into_iter()
        .map(|(k, m)| (k, Value::Object(m)))
        .collect()
}

fn extract_after_assets(path: &str, marker: &str) -> Option<(String, String)> {
    let low = path.to_ascii_lowercase();
    let idx = low.find("assets/")?;
    let after = &path[idx + "assets/".len()..];
    let (ns, rest) = after.split_once('/')?;
    let with_slash = format!("/{}", rest);
    let m_idx = with_slash.to_ascii_lowercase().find(marker)?;
    let sub = &with_slash[m_idx + marker.len()..];
    Some((ns.to_ascii_lowercase(), sub.to_string()))
}


#[cfg(test)]
mod remap_tests {
    use super::*;

    fn icon(cp: u32) -> ExtractedGlyph {
        ExtractedGlyph {
            codepoint: cp,
            name: format!("i{:X}", cp),
            source_font: "t".into(),
            width: 8,
            height: 8,
            provider_height: 8,
            provider_ascent: 7,
            is_gui_candidate: false,
            include_as_emoji: true,
            png_bytes: Vec::new(),
            java_codepoint: None,
        }
    }

    #[test]
    fn non_pua_icons_move_to_free_pua_slots_and_never_touch_native_pages() {
        let mut glyphs = BTreeMap::new();
        glyphs.insert(0xF000, icon(0xF000)); // already taken by the pack
        let mut cand = BTreeMap::new();
        cand.insert(0x1388, icon(0x1388));
        cand.insert(0x4E20, icon(0x4E20));
        remap_non_pua_icons(&mut glyphs, cand);
        assert_eq!(glyphs[&0xF001].java_codepoint, Some(0x1388));
        assert_eq!(glyphs[&0xF002].java_codepoint, Some(0x4E20));
        assert_eq!(glyph_remaps(&glyphs), vec![(0x1388, 0xF001), (0x4E20, 0xF002)]);
        let sheets = compile_glyph_sheets(&glyphs);
        assert!(!sheets.glyph_sheets.keys().any(|k| k == "font/glyph_13.png" || k == "font/glyph_4E.png"));
        glyphs.get_mut(&0xF002).unwrap().include_as_emoji = false;
        assert_eq!(glyph_remaps(&glyphs), vec![(0x1388, 0xF001)], "a disabled icon is not swapped");
    }

    fn solid_icon(cp: u32, px: u32, java_height: i32) -> ExtractedGlyph {
        let img: RgbaImage = ImageBuffer::from_pixel(px, px, Rgba([200, 50, 50, 255]));
        ExtractedGlyph {
            width: px,
            height: px,
            provider_height: java_height,
            png_bytes: encode_rgba_png(&img).unwrap(),
            ..icon(cp)
        }
    }

    /// Opaque rows of the glyph in cell `slot` of a decoded sheet with `cell` px cells: (first, count)
    fn opaque_rows(sheet: &RgbaImage, cell: u32, slot: u32) -> (u32, u32, u32) {
        let (gx, gy) = ((slot % 16) * cell, (slot / 16) * cell);
        let (mut first, mut count, mut width) = (None, 0, 0);
        for y in 0..cell {
            let row: Vec<u32> = (0..cell).filter(|&x| sheet.get_pixel(gx + x, gy + y)[3] > 0).collect();
            if !row.is_empty() {
                first.get_or_insert(y);
                count += 1;
                width = width.max(row.last().unwrap() + 1);
            }
        }
        (first.unwrap_or(0), count, width)
    }

    #[test]
    fn icons_keep_one_sheet_pixel_per_source_pixel() {
        // Bedrock shows one sheet pixel as one GUI pixel: scaling a 16 px icon up (to shrink it via a bigger
        // sheet) made it 2x BIGGER in game. Java `height` must not change the sheet.
        let mut glyphs = BTreeMap::new();
        glyphs.insert(0xF001, solid_icon(0xF001, 16, 8));
        glyphs.insert(0xF002, solid_icon(0xF002, 16, 12));
        let sheets = compile_glyph_sheets(&glyphs);
        let sheet = image::load_from_memory(&sheets.glyph_sheets["font/glyph_F0.png"]).unwrap().to_rgba8();
        assert_eq!(sheet.width(), 256, "16 px icons stay on a 256 px sheet");
        for slot in [1u32, 2] {
            let (_, rows, width) = opaque_rows(&sheet, 16, slot);
            assert_eq!((rows, width), (16, 16), "glyph {} keeps its 16x16 source pixels", slot);
        }
    }
}