//! Blockbench `.bbmodel` Auto-Sanitizer & Bedrock / GeyserModelEngine Pack Builder.
//!
//! Automatically fixes every known Blockbench -> GeyserModelEngine / Bedrock pitfall:
//! 1. Removes dashes (`-`) and invalid chars from texture names and enforces length <= 13 chars.
//! 2. Strips digits, underscores, and brackets from animation names (prevents GeyserModelEngine crashes).
//! 3. Downscales textures larger than 64x64 using nearest-neighbor (`FilterType::Nearest`) when `clamp_64px` is enabled.
//! 4. Extracts PNG textures and generates clean Bedrock `1.12.0` entity geometry + animations ready to merge into `.mcpack`.

use crate::j2b::types::sanitize_id;
use base64::Engine;
use image::imageops::FilterType;
use image::{GenericImageView, ImageFormat, RgbaImage};
use indexmap::IndexMap;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::io::Cursor;
use std::path::Path;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BbModelOptions {
    #[serde(default = "default_true")]
    pub clamp_64px: bool,
    #[serde(default = "default_max_tex_name")]
    pub max_texture_name_len: usize,
    #[serde(default = "default_true")]
    pub sanitize_animation_names: bool,
}

fn default_true() -> bool {
    true
}
fn default_max_tex_name() -> usize {
    13
}

impl Default for BbModelOptions {
    fn default() -> Self {
        Self {
            clamp_64px: true,
            max_texture_name_len: 13,
            sanitize_animation_names: true,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BbModelRename {
    pub from: String,
    pub to: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BbModelResize {
    pub name: String,
    pub from_size: [u32; 2],
    pub to_size: [u32; 2],
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BbModelReport {
    pub model_id: String,
    pub textures_renamed: Vec<BbModelRename>,
    pub animations_renamed: Vec<BbModelRename>,
    pub textures_resized: Vec<BbModelResize>,
    pub exported_files: Vec<String>,
}

pub struct SanitizedBbModel {
    pub model_id: String,
    pub sanitized_bbmodel_json: Vec<u8>,
    pub bedrock_entries: IndexMap<String, Vec<u8>>,
    pub report: BbModelReport,
}

/// Sanitize a single `.bbmodel` JSON payload and build Bedrock entity assets (`models/entity/`, `animations/`, `textures/entity/`).
pub fn sanitize_bbmodel_bytes(
    raw_bytes: &[u8],
    fallback_name: &str,
    opts: &BbModelOptions,
) -> Result<SanitizedBbModel, String> {
    let raw_str = std::str::from_utf8(raw_bytes).map_err(|e| e.to_string())?;
    let mut doc: Value =
        serde_json::from_str(raw_str.trim_start_matches('\u{feff}')).map_err(|e| e.to_string())?;

    let raw_name = doc
        .get("model_identifier")
        .or_else(|| doc.get("name"))
        .and_then(|v| v.as_str())
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(fallback_name);
    let model_id = sanitize_id(raw_name);

    let mut textures_renamed: Vec<BbModelRename> = Vec::new();
    let mut animations_renamed: Vec<BbModelRename> = Vec::new();
    let mut textures_resized: Vec<BbModelResize> = Vec::new();
    let mut bedrock_entries: IndexMap<String, Vec<u8>> = IndexMap::new();

    // 1. Sanitize textures: remove dashes & non-alnum, enforce <= max_texture_name_len (13), optionally clamp <= 64px
    let max_len = opts.max_texture_name_len.clamp(4, 32);
    let mut used_tex_names: HashSet<String> = HashSet::new();
    if let Some(textures) = doc.get_mut("textures").and_then(|v| v.as_array_mut()) {
        for (idx, tex) in textures.iter_mut().enumerate() {
            let orig_name = tex
                .get("name")
                .and_then(|v| v.as_str())
                .unwrap_or("tex")
                .to_string();
            let clean_base = sanitize_texture_name(&orig_name, max_len, &mut used_tex_names, idx);
            let final_name = if orig_name.to_ascii_lowercase().ends_with(".png") {
                format!("{}.png", clean_base)
            } else {
                clean_base.clone()
            };
            if final_name != orig_name {
                textures_renamed.push(BbModelRename {
                    from: orig_name.clone(),
                    to: final_name.clone(),
                });
                tex["name"] = Value::String(final_name);
            }

            // Decode & optionally clamp PNG <= 64x64
            if let Some(src) = tex.get("source").and_then(|v| v.as_str()).map(|s| s.to_string()) {
                let b64 = src.split_once(',').map(|(_, b)| b).unwrap_or(&src);
                if let Ok(mut png_bytes) = base64::engine::general_purpose::STANDARD.decode(b64.trim()) {
                    if let Ok(img) = image::load_from_memory(&png_bytes) {
                        let (w, h) = (img.width(), img.height());
                        if opts.clamp_64px && (w > 64 || h > 64) {
                            let scale = (64.0 / (w.max(h) as f64)).min(1.0);
                            let nw = ((w as f64) * scale).round().max(1.0) as u32;
                            let nh = ((h as f64) * scale).round().max(1.0) as u32;
                            let resized = img.resize_exact(nw, nh, FilterType::Nearest);
                            let mut out_buf = Cursor::new(Vec::new());
                            if resized.write_to(&mut out_buf, ImageFormat::Png).is_ok() {
                                png_bytes = out_buf.into_inner();
                                let new_b64 = base64::engine::general_purpose::STANDARD.encode(&png_bytes);
                                tex["source"] = Value::String(format!("data:image/png;base64,{}", new_b64));
                                tex["width"] = json!(nw);
                                tex["height"] = json!(nh);
                                tex["uv_width"] = json!(nw);
                                tex["uv_height"] = json!(nh);
                                textures_resized.push(BbModelResize {
                                    name: clean_base.clone(),
                                    from_size: [w, h],
                                    to_size: [nw, nh],
                                });
                            }
                        }
                    }
                    bedrock_entries.insert(
                        format!("textures/entity/{}/{}.png", model_id, clean_base),
                        png_bytes,
                    );
                }
            }
        }
    }

    // 2. Sanitize animation names: strip digits, underscores, brackets (GeyserModelEngine constraint)
    let mut used_anim_names: HashSet<String> = HashSet::new();
    let mut bedrock_anims = Map::new();
    if let Some(anims) = doc.get_mut("animations").and_then(|v| v.as_array_mut()) {
        for (idx, anim) in anims.iter_mut().enumerate() {
            let orig = anim
                .get("name")
                .and_then(|v| v.as_str())
                .unwrap_or("idle")
                .to_string();
            let clean = if opts.sanitize_animation_names {
                sanitize_animation_name(&orig, &mut used_anim_names, idx)
            } else {
                orig.clone()
            };
            if clean != orig {
                animations_renamed.push(BbModelRename {
                    from: orig,
                    to: clean.clone(),
                });
                anim["name"] = Value::String(clean.clone());
            }

            let looping = anim
                .get("loop")
                .and_then(|v| v.as_str())
                .map(|s| s.eq_ignore_ascii_case("loop"))
                .unwrap_or(false);
            let length = anim.get("length").and_then(|v| v.as_f64()).unwrap_or(1.0);
            bedrock_anims.insert(
                format!("animation.{}.{}", model_id, clean),
                json!({
                    "loop": looping,
                    "animation_length": length
                }),
            );
        }
    }

    // 3. Emit Bedrock 1.12.0 entity geometry skeleton from `.bbmodel` resolution & elements
    let tex_w = doc
        .pointer("/resolution/width")
        .and_then(|v| v.as_u64())
        .unwrap_or(16);
    let tex_h = doc
        .pointer("/resolution/height")
        .and_then(|v| v.as_u64())
        .unwrap_or(16);
    let mut cubes: Vec<Value> = Vec::new();
    if let Some(elements) = doc.get("elements").and_then(|v| v.as_array()) {
        for el in elements {
            let (Some(from), Some(to)) = (
                el.get("from").and_then(|v| v.as_array()),
                el.get("to").and_then(|v| v.as_array()),
            ) else {
                continue;
            };
            if from.len() < 3 || to.len() < 3 {
                continue;
            }
            let fx = from[0].as_f64().unwrap_or(0.0);
            let fy = from[1].as_f64().unwrap_or(0.0);
            let fz = from[2].as_f64().unwrap_or(0.0);
            let tx = to[0].as_f64().unwrap_or(0.0);
            let ty = to[1].as_f64().unwrap_or(0.0);
            let tz = to[2].as_f64().unwrap_or(0.0);
            let sx = (tx - fx).abs();
            let sy = (ty - fy).abs();
            let sz = (tz - fz).abs();
            cubes.push(json!({
                "origin": [-tx, fy, fz],
                "size": [sx, sy, sz],
                "uv": [0, 0]
            }));
        }
    }
    let geo = json!({
        "format_version": "1.12.0",
        "minecraft:geometry": [{
            "description": {
                "identifier": format!("geometry.{}", model_id),
                "texture_width": tex_w,
                "texture_height": tex_h,
                "visible_bounds_width": 4,
                "visible_bounds_height": 4,
                "visible_bounds_offset": [0, 1.5, 0]
            },
            "bones": [{
                "name": "root",
                "pivot": [0, 0, 0],
                "cubes": cubes
            }]
        }]
    });
    bedrock_entries.insert(
        format!("models/entity/{}.geo.json", model_id),
        serde_json::to_vec_pretty(&geo).map_err(|e| e.to_string())?,
    );
    if !bedrock_anims.is_empty() {
        let anim_doc = json!({
            "format_version": "1.8.0",
            "animations": Value::Object(bedrock_anims)
        });
        bedrock_entries.insert(
            format!("animations/{}.animation.json", model_id),
            serde_json::to_vec_pretty(&anim_doc).map_err(|e| e.to_string())?,
        );
    }

    let exported_files: Vec<String> = bedrock_entries.keys().cloned().collect();
    let sanitized_bbmodel_json = serde_json::to_vec_pretty(&doc).map_err(|e| e.to_string())?;
    Ok(SanitizedBbModel {
        model_id: model_id.clone(),
        sanitized_bbmodel_json,
        bedrock_entries,
        report: BbModelReport {
            model_id,
            textures_renamed,
            animations_renamed,
            textures_resized,
            exported_files,
        },
    })
}

/// Batch-sanitize a list of `.bbmodel` files or directories and write sanitized `.bbmodel` files +
/// an optional combined Bedrock `.mcpack` pack.
pub fn pack_bbmodels_from_paths(
    input_paths: &[String],
    output_dir: &str,
    opts: &BbModelOptions,
) -> Result<(Vec<BbModelReport>, Option<String>), String> {
    let mut files: Vec<std::path::PathBuf> = Vec::new();
    for raw in input_paths {
        let p = Path::new(raw);
        if p.is_file() && p.extension().and_then(|s| s.to_str()).map(|e| e.eq_ignore_ascii_case("bbmodel")).unwrap_or(false) {
            files.push(p.to_path_buf());
        } else if p.is_dir() {
            collect_bbmodels_rec(p, &mut files);
        }
    }
    if files.is_empty() {
        return Err("No .bbmodel files found in the provided paths.".into());
    }

    let out_root = Path::new(output_dir);
    let sanitized_dir = out_root.join("sanitized_bbmodels");
    fs::create_dir_all(&sanitized_dir).map_err(|e| e.to_string())?;

    let mut all_entries: IndexMap<String, Vec<u8>> = IndexMap::new();
    all_entries.insert(
        "manifest.json".into(),
        serde_json::to_vec_pretty(&crate::j2b::pack::build_manifest("KaizerBBModels", "kaizer_bbmodel"))
            .map_err(|e| e.to_string())?,
    );

    let mut reports = Vec::new();
    for f in files {
        let raw = fs::read(&f).map_err(|e| format!("Failed reading {}: {}", f.display(), e))?;
        let stem = f.file_stem().and_then(|s| s.to_str()).unwrap_or("model");
        let res = sanitize_bbmodel_bytes(&raw, stem, opts)?;
        fs::write(
            sanitized_dir.join(format!("{}.bbmodel", res.model_id)),
            &res.sanitized_bbmodel_json,
        )
        .map_err(|e| e.to_string())?;
        for (k, v) in res.bedrock_entries {
            all_entries.insert(k, v);
        }
        reports.push(res.report);
    }

    let mcpack_path = out_root.join("kaizer_bbmodels.mcpack");
    let zip_bytes = crate::j2b::pack::zip_entries(&all_entries, true)?;
    fs::write(&mcpack_path, &zip_bytes).map_err(|e| e.to_string())?;

    Ok((reports, Some(mcpack_path.to_string_lossy().into_owned())))
}

/// Sanitize combined in-memory `.bbmodel` files (auto-detected from Input Sources) plus any
/// extra disk files/folders into a single in-memory `.zip` bundle containing:
/// - `sanitized_bbmodels/<id>.bbmodel`
/// - `kaizer_bbmodels.mcpack`
pub fn build_bbmodels_bundle_zip(
    in_memory: &[(String, Vec<u8>)],
    extra_paths: &[String],
    opts: &BbModelOptions,
) -> Result<(Vec<BbModelReport>, Vec<u8>), String> {
    let mut sources: Vec<(String, Vec<u8>)> = in_memory.to_vec();
    let mut disk_files: Vec<std::path::PathBuf> = Vec::new();
    for raw in extra_paths {
        let p = Path::new(raw);
        if p.is_file()
            && p.extension()
                .and_then(|s| s.to_str())
                .map(|e| e.eq_ignore_ascii_case("bbmodel"))
                .unwrap_or(false)
        {
            disk_files.push(p.to_path_buf());
        } else if p.is_dir() {
            collect_bbmodels_rec(p, &mut disk_files);
        }
    }
    for f in disk_files {
        let raw = fs::read(&f).map_err(|e| format!("Failed reading {}: {}", f.display(), e))?;
        let stem = f
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("model")
            .to_string();
        sources.push((stem, raw));
    }
    if sources.is_empty() {
        return Err("No .bbmodel files found (neither in Input Sources nor added folders).".into());
    }

    let mut mcpack_entries: IndexMap<String, Vec<u8>> = IndexMap::new();
    mcpack_entries.insert(
        "manifest.json".into(),
        serde_json::to_vec_pretty(&crate::j2b::pack::build_manifest(
            "KaizerBBModels",
            "kaizer_bbmodel",
        ))
        .map_err(|e| e.to_string())?,
    );
    crate::j2b::pack::inject_kaizer_display_entity_assets(&mut mcpack_entries);

    let mut bundle_entries: IndexMap<String, Vec<u8>> = IndexMap::new();
    let mut reports = Vec::new();
    for (name_hint, raw) in sources {
        let stem = Path::new(&name_hint)
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or(&name_hint);
        let res = sanitize_bbmodel_bytes(&raw, stem, opts)?;
        bundle_entries.insert(
            format!("sanitized_bbmodels/{}.bbmodel", res.model_id),
            res.sanitized_bbmodel_json,
        );
        for (k, v) in res.bedrock_entries {
            mcpack_entries.insert(k, v);
        }
        reports.push(res.report);
    }

    let mcpack_bytes = crate::j2b::pack::zip_entries(&mcpack_entries, true)?;
    bundle_entries.insert("kaizer_bbmodels.mcpack".into(), mcpack_bytes);
    let zip_bytes = crate::j2b::pack::zip_entries(&bundle_entries, true)?;
    Ok((reports, zip_bytes))
}

/// Collect native `kaizer_meg:<model_id>` Bedrock custom entity assets + `kaizer_models.json`
/// manifest from in-memory + disk `.bbmodel` sources for direct inclusion in J2B `.mcpack`.
pub fn collect_bbmodel_bedrock_entries(
    in_memory: &[(String, Vec<u8>)],
    extra_paths: &[String],
    _opts: &BbModelOptions,
) -> (IndexMap<String, Vec<u8>>, usize) {
    let mut sources: Vec<(String, Vec<u8>)> = in_memory.to_vec();
    let mut disk_files: Vec<std::path::PathBuf> = Vec::new();
    for raw in extra_paths {
        let p = Path::new(raw);
        if p.is_file()
            && p.extension()
                .and_then(|s| s.to_str())
                .map(|e| e.eq_ignore_ascii_case("bbmodel"))
                .unwrap_or(false)
        {
            disk_files.push(p.to_path_buf());
        } else if p.is_dir() {
            collect_bbmodels_rec(p, &mut disk_files);
        }
    }
    for f in disk_files {
        if let Ok(raw) = fs::read(&f) {
            let stem = f
                .file_stem()
                .and_then(|s| s.to_str())
                .unwrap_or("model")
                .to_string();
            sources.push((stem, raw));
        }
    }
    let mut out = IndexMap::new();
    let mut manifest_models: BTreeMap<String, Value> = BTreeMap::new();
    let mut count = 0usize;
    for (name_hint, raw) in sources {
        let stem = Path::new(&name_hint)
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or(&name_hint);
        if let Ok(compiled) = compile_native_bbmodel_bytes(&raw, stem) {
            for (k, v) in compiled.bedrock_entries {
                out.insert(k, v);
            }
            manifest_models.insert(
                compiled.model_id,
                json!({
                    "animations": compiled.animations,
                    "bones": compiled.bones,
                    "hasHead": compiled.has_head
                }),
            );
            count += 1;
        }
    }
    if !manifest_models.is_empty() {
        let manifest = json!({
            "version": 1,
            "namespace": "kaizer_meg",
            "models": manifest_models
        });
        if let Ok(bytes) = serde_json::to_vec_pretty(&manifest) {
            out.insert("kaizer_models.json".into(), bytes);
        }
    }
    (out, count)
}

/// Output of compiling a `.bbmodel` blueprint into a single native Bedrock `kaizer_meg:<id>`
/// custom entity (single stitched atlas + full bone hierarchy + animations + animation controllers
/// + render controller with `overlay_color` hurt/tint support).
pub struct CompiledNativeModel {
    pub model_id: String,
    pub animations: Vec<String>,
    pub bones: Vec<String>,
    pub has_head: bool,
    pub bedrock_entries: IndexMap<String, Vec<u8>>,
}

#[derive(Clone)]
struct AtlasTexRect {
    ox: f64,
    oy: f64,
    tw: f64,
    th: f64,
    uv_w: f64,
    uv_h: f64,
}

fn r4(v: f64) -> f64 {
    (v * 10000.0).round() / 10000.0
}

fn parse_vec3_f64(val: Option<&Value>, def: [f64; 3]) -> [f64; 3] {
    let Some(arr) = val.and_then(|v| v.as_array()) else {
        return def;
    };
    if arr.len() < 3 {
        return def;
    }
    [
        arr[0].as_f64().unwrap_or(def[0]),
        arr[1].as_f64().unwrap_or(def[1]),
        arr[2].as_f64().unwrap_or(def[2]),
    ]
}

fn is_utility_bone(name: &str) -> bool {
    matches!(name, "hitbox" | "shadow" | "mount")
        || name.starts_with("b_")
        || name.starts_with("ob_")
        || name.starts_with("p_")
        || name.starts_with("tag_")
}

fn is_head_bone(name: &str) -> bool {
    name == "head" || name.starts_with("h_") || name.starts_with("hi_")
}

fn unique_bone_name(raw: &str, used: &mut HashSet<String>) -> String {
    let base = sanitize_id(raw);
    let base = if base.is_empty() { "bone".to_string() } else { base };
    if used.insert(base.clone()) {
        return base;
    }
    for i in 1..999usize {
        let cand = format!("{}_{}", base, i);
        if used.insert(cand.clone()) {
            return cand;
        }
    }
    base
}

fn parse_anim_component(v: Option<&Value>, def: f64, negate: bool) -> Value {
    let Some(val) = v else {
        return json!(if negate { r4(-def) } else { r4(def) });
    };
    if let Some(n) = val.as_f64() {
        let out = if negate { -n } else { n };
        return json!(r4(if out.abs() < 1e-6 { 0.0 } else { out }));
    }
    if let Some(s) = val.as_str() {
        let trimmed = s.trim();
        if trimmed.is_empty() {
            return json!(if negate { r4(-def) } else { r4(def) });
        }
        if let Ok(n) = trimmed.parse::<f64>() {
            let out = if negate { -n } else { n };
            return json!(r4(if out.abs() < 1e-6 { 0.0 } else { out }));
        }
        // Molang expression string
        if negate {
            return Value::String(format!("-({})", trimmed));
        }
        return Value::String(trimmed.to_string());
    }
    json!(if negate { r4(-def) } else { r4(def) })
}

fn short_model_hash(model_id: &str) -> String {
    let mut h: u32 = 0x811c_9dc5;
    for b in model_id.as_bytes() {
        h ^= *b as u32;
        h = h.wrapping_mul(0x0100_0193);
    }
    format!("km_{:08x}", h)
}

fn mark_descendant_elements(obj: &Map<String, Value>, assigned: &mut HashSet<String>) {
    if let Some(children) = obj.get("children").and_then(|v| v.as_array()) {
        for ch in children {
            if let Some(u) = ch.as_str() {
                assigned.insert(u.to_string());
            } else if let Some(sub) = ch.as_object() {
                mark_descendant_elements(sub, assigned);
            }
        }
    }
}

fn parse_numeric_anim_component(v: Option<&Value>, def: f64, negate: bool) -> Option<f64> {
    let Some(val) = v else {
        return Some(if negate { -def } else { def });
    };
    let n = if let Some(f) = val.as_f64() {
        f
    } else if let Some(s) = val.as_str() {
        let trimmed = s.trim();
        if trimmed.is_empty() {
            def
        } else {
            trimmed.parse::<f64>().ok()?
        }
    } else {
        def
    };
    let out = if negate { -n } else { n };
    Some(if out.abs() < 1e-6 { 0.0 } else { out })
}

/// Blockbench 5.0 changed `.bbmodel` animation keyframe storage from Bedrock signs (pre-5.0)
/// to Three.js signs (5.0+; see Blockbench `js/formats/bbmodel.js` `processCompatibility`).
/// Pre-5.0 `.bbmodel` files (4.10, 4.9, etc.) ALREADY store `position`/`rotation` in Bedrock signs,
/// so we must only negate `position.x` and `rotation.x`/`rotation.y` when `format_version >= 5.0`.
fn is_bbmodel_v5_or_newer(doc: &Value) -> bool {
    let ver = doc
        .pointer("/meta/format_version")
        .or_else(|| doc.pointer("/meta/format"))
        .and_then(|v| v.as_str())
        .unwrap_or("4.0");
    let major = ver
        .trim()
        .split('.')
        .next()
        .and_then(|s| s.parse::<u32>().ok())
        .unwrap_or(4);
    major >= 5
}

fn try_convert_numeric_dp(dp: &Value, channel: &str, invert_anim_axes: bool) -> Option<[f64; 3]> {
    let def = if channel == "scale" { 1.0 } else { 0.0 };
    let (nx, ny, nz) = if invert_anim_axes {
        match channel {
            "rotation" => (true, true, false),
            "position" => (true, false, false),
            _ => (false, false, false),
        }
    } else {
        (false, false, false)
    };
    Some([
        parse_numeric_anim_component(dp.get("x"), def, nx)?,
        parse_numeric_anim_component(dp.get("y"), def, ny)?,
        parse_numeric_anim_component(dp.get("z"), def, nz)?,
    ])
}

fn fmt_time_key(t: f64) -> String {
    let s = format!("{:.4}", t.max(0.0));
    let trimmed = s.trim_end_matches('0').trim_end_matches('.');
    if trimmed.is_empty() {
        "0".to_string()
    } else {
        trimmed.to_string()
    }
}

fn catmullrom_eval(p0: [f64; 3], p1: [f64; 3], p2: [f64; 3], p3: [f64; 3], t: f64) -> [f64; 3] {
    let t2 = t * t;
    let t3 = t2 * t;
    let mut out = [0.0; 3];
    for i in 0..3 {
        out[i] = 0.5
            * ((2.0 * p1[i])
                + (-p0[i] + p2[i]) * t
                + (2.0 * p0[i] - 5.0 * p1[i] + 4.0 * p2[i] - p3[i]) * t2
                + (-p0[i] + 3.0 * p1[i] - 3.0 * p2[i] + p3[i]) * t3);
    }
    out
}

/// Bake a numeric timeline containing `catmullrom` keyframes into clean linear keyframes
/// (matching GeyserModelEngine's `bakeCatmullromToLinear`), avoiding RenderDragon spline overshoot.
fn bake_catmullrom_channel(
    keyframes: &[(f64, [f64; 3], &str)],
    anim_length: f64,
    is_looping: bool,
) -> Map<String, Value> {
    let mut timeline = Map::new();
    if keyframes.is_empty() {
        return timeline;
    }
    if keyframes.len() == 1 {
        let (t, v, _) = keyframes[0];
        timeline.insert(fmt_time_key(t), json!([r4(v[0]), r4(v[1]), r4(v[2])]));
        return timeline;
    }

    let first_t = keyframes[0].0;
    let last_t = keyframes[keyframes.len() - 1].0;
    let max_t = if anim_length > 0.0 { anim_length.max(last_t) } else { last_t };
    let should_wrap = is_looping && first_t < 0.01 && (last_t - max_t).abs() < 0.01;
    let step = 0.05f64;

    let mut samples: Vec<(f64, [f64; 3])> = Vec::new();
    let mut cur_t = 0.0f64;
    while cur_t <= max_t + 0.001 {
        let time = cur_t.min(max_t);
        let val = if time <= first_t {
            keyframes[0].1
        } else if time >= last_t {
            keyframes[keyframes.len() - 1].1
        } else {
            let mut p1_idx = 0usize;
            for (i, kf) in keyframes.iter().enumerate() {
                if kf.0 <= time {
                    p1_idx = i;
                }
            }
            let p2_idx = (p1_idx + 1).min(keyframes.len() - 1);
            let seg_start = keyframes[p1_idx].0;
            let seg_end = keyframes[p2_idx].0;
            let seg_len = seg_end - seg_start;
            let local_t = if seg_len > 1e-6 { (time - seg_start) / seg_len } else { 0.0 };
            let seg_interp = keyframes[p1_idx].2;

            let p1 = keyframes[p1_idx].1;
            let p2 = keyframes[p2_idx].1;
            if seg_interp == "step" {
                p1
            } else if seg_interp == "catmullrom" || keyframes[p2_idx].2 == "catmullrom" {
                let p0 = if p1_idx > 0 {
                    keyframes[p1_idx - 1].1
                } else if should_wrap {
                    keyframes[keyframes.len() - 1].1
                } else {
                    p1
                };
                let p3 = if p2_idx + 1 < keyframes.len() {
                    keyframes[p2_idx + 1].1
                } else if should_wrap {
                    keyframes[0].1
                } else {
                    p2
                };
                catmullrom_eval(p0, p1, p2, p3, local_t)
            } else {
                [
                    p1[0] + (p2[0] - p1[0]) * local_t,
                    p1[1] + (p2[1] - p1[1]) * local_t,
                    p1[2] + (p2[2] - p1[2]) * local_t,
                ]
            }
        };
        samples.push((r4(time), [r4(val[0]), r4(val[1]), r4(val[2])]));
        cur_t += step;
    }

    // Collinear keyframe reduction (tolerance = 0.05) to keep animation files compact
    let tol = 0.05f64;
    let mut reduced: Vec<(f64, [f64; 3])> = Vec::new();
    if let Some(&first) = samples.first() {
        reduced.push(first);
    }
    for i in 1..samples.len().saturating_sub(1) {
        let prev = *reduced.last().unwrap();
        let curr = samples[i];
        let next = samples[i + 1];
        let dt = next.0 - prev.0;
        if dt <= 1e-6 {
            continue;
        }
        let ratio = (curr.0 - prev.0) / dt;
        let needed = (0..3).any(|c| {
            let lin = prev.1[c] + (next.1[c] - prev.1[c]) * ratio;
            (lin - curr.1[c]).abs() > tol
        });
        if needed {
            reduced.push(curr);
        }
    }
    if samples.len() > 1 {
        reduced.push(*samples.last().unwrap());
    }

    for (t, v) in reduced {
        timeline.insert(fmt_time_key(t), json!([v[0], v[1], v[2]]));
    }
    timeline
}

fn convert_data_point(dp: &Value, channel: &str, invert_anim_axes: bool) -> Value {
    let def = if channel == "scale" { 1.0 } else { 0.0 };
    let (nx, ny, nz) = if invert_anim_axes {
        match channel {
            "rotation" => (true, true, false),
            "position" => (true, false, false),
            _ => (false, false, false),
        }
    } else {
        (false, false, false)
    };
    json!([
        parse_anim_component(dp.get("x"), def, nx),
        parse_anim_component(dp.get("y"), def, ny),
        parse_anim_component(dp.get("z"), def, nz),
    ])
}

/// Compile a Blockbench `.bbmodel` blueprint into a complete native Bedrock custom entity
/// (`kaizer_meg:<model_id>`) with 1 stitched atlas texture, full hierarchical geometry,
/// all bone animations, 19-bit bitmask animation controllers, bone visibility bitmasks,
/// and `overlay_color` hurt/tint support on `minecraft:client_entity`.
pub fn compile_native_bbmodel_bytes(
    raw_bytes: &[u8],
    filename_stem: &str,
) -> Result<CompiledNativeModel, String> {
    let raw_str = std::str::from_utf8(raw_bytes).map_err(|e| e.to_string())?;
    let doc: Value =
        serde_json::from_str(raw_str.trim_start_matches('\u{feff}')).map_err(|e| e.to_string())?;

    // Match ModelEngine blueprint naming: prefer filename stem (lowercased) so ActiveModel lookup matches 1:1
    let stem_clean = sanitize_id(filename_stem);
    let model_id = if !stem_clean.is_empty() && stem_clean != "model" {
        stem_clean
    } else {
        let fallback = doc
            .get("model_identifier")
            .or_else(|| doc.get("name"))
            .and_then(|v| v.as_str())
            .filter(|s| !s.trim().is_empty())
            .unwrap_or(filename_stem);
        sanitize_id(fallback)
    };

    let res_w = doc
        .pointer("/resolution/width")
        .and_then(|v| v.as_f64())
        .unwrap_or(16.0)
        .max(1.0);
    let res_h = doc
        .pointer("/resolution/height")
        .and_then(|v| v.as_f64())
        .unwrap_or(16.0)
        .max(1.0);

    // Pre-scan visible cubes to find which texture indices are actually referenced
    let mut used_tex_indices: HashSet<usize> = HashSet::new();
    if let Some(elements) = doc.get("elements").and_then(|v| v.as_array()) {
        for el in elements {
            let visible = el.get("visibility").and_then(|v| v.as_bool()).unwrap_or(true);
            if !visible {
                continue;
            }
            let el_type = el.get("type").and_then(|v| v.as_str()).unwrap_or("cube");
            if !el_type.eq_ignore_ascii_case("cube") {
                continue;
            }
            if let Some(faces) = el.get("faces").and_then(|v| v.as_object()) {
                for (_, face_val) in faces {
                    if let Some(idx) = face_val.get("texture").and_then(|v| v.as_u64()) {
                        used_tex_indices.insert(idx as usize);
                    }
                }
            }
        }
    }

    // 1. Decode only referenced embedded textures & stitch into a compact height-sorted align4 atlas
    let mut decoded_tex: Vec<Option<(RgbaImage, f64, f64)>> = Vec::new();
    if let Some(textures) = doc.get("textures").and_then(|v| v.as_array()) {
        for (idx, tex) in textures.iter().enumerate() {
            if !used_tex_indices.is_empty() && !used_tex_indices.contains(&idx) {
                decoded_tex.push(None);
                continue;
            }
            let uv_w = tex
                .get("uv_width")
                .or_else(|| tex.get("width"))
                .and_then(|v| v.as_f64())
                .unwrap_or(res_w)
                .max(1.0);
            let uv_h = tex
                .get("uv_height")
                .or_else(|| tex.get("height"))
                .and_then(|v| v.as_f64())
                .unwrap_or(res_h)
                .max(1.0);
            let mut img_opt: Option<RgbaImage> = None;
            if let Some(src) = tex.get("source").and_then(|v| v.as_str()) {
                let b64 = src.split_once(',').map(|(_, b)| b).unwrap_or(src);
                if let Ok(png_bytes) = base64::engine::general_purpose::STANDARD.decode(b64.trim()) {
                    if let Ok(dyn_img) = image::load_from_memory(&png_bytes) {
                        let (aw, ah) = dyn_img.dimensions();
                        // True animated vertical strip (e.g. 32x512 with uv=32x32): strictly taller than wide
                        // and an exact integer multiple of the aspect-scaled single-frame height.
                        // Never crop square skins (e.g. 64x64 with res=64x32) or HD textures (e.g. 512x512 with uv=64x64).
                        let frame_h = ((aw as f64) * (uv_h / uv_w)).round() as u32;
                        let rgba = if ah > aw && frame_h > 0 && ah > frame_h && (ah % frame_h == 0) {
                            dyn_img.crop_imm(0, 0, aw, frame_h).to_rgba8()
                        } else {
                            dyn_img.to_rgba8()
                        };
                        img_opt = Some(rgba);
                    }
                }
            }
            let img = img_opt.unwrap_or_else(|| RgbaImage::from_pixel(16, 16, image::Rgba([255, 255, 255, 255])));
            decoded_tex.push(Some((img, uv_w, uv_h)));
        }
    }

    let (atlas_img, tex_rects) = stitch_model_atlas(&decoded_tex);
    let atlas_w = atlas_img.width().max(1) as u64;
    let atlas_h = atlas_img.height().max(1) as u64;

    // Auto-select `entity_alphablend` for translucent-only VFX models (e.g. poison clouds with 0 opaque pixels),
    // while keeping `entity_alphatest` for solid/cutout mobs so depth sorting & red hurt flash stay crisp.
    let mut opaque_px = 0u64;
    let mut semi_px = 0u64;
    for px in atlas_img.pixels() {
        let a = px[3];
        if a == 255 {
            opaque_px += 1;
        } else if a > 0 {
            semi_px += 1;
        }
    }
    let default_material = if opaque_px == 0 && semi_px > 0 {
        "entity_alphablend"
    } else {
        "entity_alphatest"
    };

    // 2. Index elements by UUID
    let mut elements_by_uuid: HashMap<String, &Value> = HashMap::new();
    let mut all_elements: Vec<&Value> = Vec::new();
    if let Some(elements) = doc.get("elements").and_then(|v| v.as_array()) {
        for el in elements {
            all_elements.push(el);
            if let Some(u) = el.get("uuid").and_then(|v| v.as_str()) {
                elements_by_uuid.insert(u.to_string(), el);
            }
        }
    }

    // 3. Walk `outliner` bone hierarchy -> Bedrock 1.16.0 bones + UUID-to-bone mapping
    let mut used_bone_names: HashSet<String> = HashSet::new();
    let mut uuid_to_bone: HashMap<String, String> = HashMap::new();
    let mut assigned_elems: HashSet<String> = HashSet::new();
    let mut geo_bones: Vec<Value> = Vec::new();
    let mut bone_order: Vec<String> = Vec::new();
    let mut head_bones: Vec<String> = Vec::new();
    let mut bbox_min = [f64::INFINITY; 3];
    let mut bbox_max = [f64::NEG_INFINITY; 3];
    let mut has_uv_rotation = false;

    #[allow(clippy::too_many_arguments)]
    fn walk_outliner(
        nodes: &[Value],
        parent_name: Option<&str>,
        parent_is_head: bool,
        elements_by_uuid: &HashMap<String, &Value>,
        tex_rects: &[AtlasTexRect],
        res_w: f64,
        res_h: f64,
        used_bone_names: &mut HashSet<String>,
        uuid_to_bone: &mut HashMap<String, String>,
        assigned_elems: &mut HashSet<String>,
        geo_bones: &mut Vec<Value>,
        bone_order: &mut Vec<String>,
        head_bones: &mut Vec<String>,
        bbox_min: &mut [f64; 3],
        bbox_max: &mut [f64; 3],
        has_uv_rotation: &mut bool,
        loose_cubes: &mut Vec<Value>,
    ) {
        for node in nodes {
            if let Some(elem_uuid) = node.as_str() {
                if let Some(el) = elements_by_uuid.get(elem_uuid) {
                    assigned_elems.insert(elem_uuid.to_string());
                    if let Some(c) = build_bedrock_cube(el, tex_rects, res_w, res_h, bbox_min, bbox_max, has_uv_rotation) {
                        loose_cubes.push(c);
                    }
                }
                continue;
            }
            let Some(obj) = node.as_object() else { continue };
            let raw_name = obj.get("name").and_then(|v| v.as_str()).unwrap_or("bone");
            let lower_raw = raw_name.trim().to_ascii_lowercase();
            if is_utility_bone(&lower_raw) {
                mark_descendant_elements(obj, assigned_elems);
                continue;
            }
            let bname = unique_bone_name(raw_name, used_bone_names);
            if let Some(u) = obj.get("uuid").and_then(|v| v.as_str()) {
                uuid_to_bone.insert(u.to_string(), bname.clone());
            }
            let this_is_head = is_head_bone(&bname);
            if this_is_head && !parent_is_head {
                head_bones.push(bname.clone());
            }
            let origin = parse_vec3_f64(obj.get("origin"), [0.0, 0.0, 0.0]);
            let rot = parse_vec3_f64(obj.get("rotation"), [0.0, 0.0, 0.0]);

            let mut my_cubes: Vec<Value> = Vec::new();
            let mut child_groups: Vec<Value> = Vec::new();
            if let Some(children) = obj.get("children").and_then(|v| v.as_array()) {
                for ch in children {
                    if let Some(elem_uuid) = ch.as_str() {
                        if let Some(el) = elements_by_uuid.get(elem_uuid) {
                            assigned_elems.insert(elem_uuid.to_string());
                            if let Some(c) = build_bedrock_cube(el, tex_rects, res_w, res_h, bbox_min, bbox_max, has_uv_rotation) {
                                my_cubes.push(c);
                            }
                        }
                    } else if ch.is_object() {
                        child_groups.push(ch.clone());
                    }
                }
            }

            let mut bone_obj = Map::new();
            bone_obj.insert("name".into(), Value::String(bname.clone()));
            if let Some(p) = parent_name {
                bone_obj.insert("parent".into(), Value::String(p.to_string()));
            }
            bone_obj.insert("pivot".into(), json!([r4(-origin[0]), r4(origin[1]), r4(origin[2])]));
            if rot[0].abs() > 1e-4 || rot[1].abs() > 1e-4 || rot[2].abs() > 1e-4 {
                bone_obj.insert("rotation".into(), json!([r4(-rot[0]), r4(-rot[1]), r4(rot[2])]));
            }
            if !my_cubes.is_empty() {
                bone_obj.insert("cubes".into(), Value::Array(my_cubes));
            }
            geo_bones.push(Value::Object(bone_obj));
            bone_order.push(bname.clone());

            if !child_groups.is_empty() {
                let mut ignored_loose = Vec::new();
                walk_outliner(
                    &child_groups,
                    Some(&bname),
                    parent_is_head || this_is_head,
                    elements_by_uuid,
                    tex_rects,
                    res_w,
                    res_h,
                    used_bone_names,
                    uuid_to_bone,
                    assigned_elems,
                    geo_bones,
                    bone_order,
                    head_bones,
                    bbox_min,
                    bbox_max,
                    has_uv_rotation,
                    &mut ignored_loose,
                );
            }
        }
    }

    let mut loose_cubes: Vec<Value> = Vec::new();
    if let Some(outliner) = doc.get("outliner").and_then(|v| v.as_array()) {
        walk_outliner(
            outliner,
            None,
            false,
            &elements_by_uuid,
            &tex_rects,
            res_w,
            res_h,
            &mut used_bone_names,
            &mut uuid_to_bone,
            &mut assigned_elems,
            &mut geo_bones,
            &mut bone_order,
            &mut head_bones,
            &mut bbox_min,
            &mut bbox_max,
            &mut has_uv_rotation,
            &mut loose_cubes,
        );
    }
    // Catch any ungrouped cubes
    for el in &all_elements {
        let u = el.get("uuid").and_then(|v| v.as_str()).unwrap_or("");
        if !u.is_empty() && assigned_elems.contains(u) {
            continue;
        }
        if let Some(c) = build_bedrock_cube(el, &tex_rects, res_w, res_h, &mut bbox_min, &mut bbox_max, &mut has_uv_rotation) {
            loose_cubes.push(c);
        }
    }
    if !loose_cubes.is_empty() || geo_bones.is_empty() {
        let rname = unique_bone_name("root", &mut used_bone_names);
        let mut root_obj = Map::new();
        root_obj.insert("name".into(), Value::String(rname.clone()));
        root_obj.insert("pivot".into(), json!([0, 0, 0]));
        if !loose_cubes.is_empty() {
            root_obj.insert("cubes".into(), Value::Array(loose_cubes));
        }
        geo_bones.insert(0, Value::Object(root_obj));
        bone_order.insert(0, rname);
    }

    mitigate_bbmodel_z_fighting(&mut geo_bones);

    // Compute generous visible bounds in blocks (16 px = 1 block) so bosses never frustum-cull
    let (vb_w, vb_h, vb_oy) = if bbox_min[0].is_finite() {
        let span_x = ((bbox_max[0] - bbox_min[0]) / 16.0).abs();
        let span_y = ((bbox_max[1] - bbox_min[1]) / 16.0).abs();
        let span_z = ((bbox_max[2] - bbox_min[2]) / 16.0).abs();
        let w = (span_x.max(span_z) + 4.0).clamp(4.0, 24.0).ceil();
        let h = (span_y + 4.0).clamp(4.0, 24.0).ceil();
        let oy = r4(((bbox_min[1] + bbox_max[1]) * 0.5) / 16.0);
        (w, h, oy)
    } else {
        (6.0, 6.0, 1.5)
    };

    let geo_id = format!("geometry.kaizer_meg.{}", model_id);
    let geo_format_version = if has_uv_rotation { "1.21.0" } else { "1.16.0" };
    let geo_doc = json!({
        "format_version": geo_format_version,
        "minecraft:geometry": [{
            "description": {
                "identifier": geo_id,
                "texture_width": atlas_w,
                "texture_height": atlas_h,
                "visible_bounds_width": vb_w,
                "visible_bounds_height": vb_h,
                "visible_bounds_offset": [0, vb_oy, 0]
            },
            "bones": geo_bones
        }]
    });

    // 4. Compile `.bbmodel` animations -> Bedrock 1.8.0 animations
    let invert_anim_axes = is_bbmodel_v5_or_newer(&doc);
    let mut anim_map = Map::new();
    let mut anim_ids: Vec<String> = Vec::new();
    let mut seen_anims: HashSet<String> = HashSet::new();

    if let Some(anims) = doc.get("animations").and_then(|v| v.as_array()) {
        for anim in anims {
            let raw_name = anim.get("name").and_then(|v| v.as_str()).unwrap_or("idle");
            let anim_key = sanitize_id(&raw_name.trim().to_ascii_lowercase().replace(' ', "_"));
            if anim_key.is_empty() || !seen_anims.insert(anim_key.clone()) {
                continue;
            }
            let is_override = anim.get("override").and_then(|v| v.as_bool()).unwrap_or(false);
            let raw_loop = anim.get("loop").and_then(|v| v.as_str()).unwrap_or("once");
            let is_looping = raw_loop == "loop";
            let is_hold = raw_loop == "hold" || (is_override && raw_loop == "once");
            let loop_val: Value = if is_looping {
                Value::Bool(true)
            } else if is_hold {
                Value::String("hold_on_last_frame".into())
            } else {
                Value::Bool(false)
            };
            let length = anim.get("length").and_then(|v| v.as_f64()).unwrap_or(0.5).max(0.05);

            let mut anim_bones = Map::new();
            if let Some(animators) = anim.get("animators").and_then(|v| v.as_object()) {
                for (auuid, aobj) in animators {
                    let atype = aobj.get("type").and_then(|v| v.as_str()).unwrap_or("bone");
                    if atype != "bone" {
                        continue;
                    }
                    let bname = uuid_to_bone.get(auuid).cloned().unwrap_or_else(|| {
                        let n = aobj.get("name").and_then(|v| v.as_str()).unwrap_or("");
                        sanitize_id(n)
                    });
                    if bname.is_empty() || is_utility_bone(&bname) {
                        continue;
                    }
                    let Some(kfs) = aobj.get("keyframes").and_then(|v| v.as_array()) else {
                        continue;
                    };
                    if kfs.is_empty() {
                        continue;
                    }

                    let mut by_chan: HashMap<&str, Vec<(f64, &Value)>> = HashMap::new();
                    for kf in kfs {
                        let ch = kf.get("channel").and_then(|v| v.as_str()).unwrap_or("");
                        if matches!(ch, "position" | "rotation" | "scale") {
                            let t = kf.get("time").and_then(|v| v.as_f64()).unwrap_or(0.0);
                            by_chan.entry(ch).or_default().push((t, kf));
                        }
                    }

                    let mut bone_channels = Map::new();
                    for ch in ["position", "rotation", "scale"] {
                        let Some(mut list) = by_chan.remove(ch) else {
                            continue;
                        };
                        list.sort_by(|a, b| a.0.partial_cmp(&b.0).unwrap_or(std::cmp::Ordering::Equal));
                        if list.len() == 1 && list[0].0.abs() < 1e-4 {
                            if let Some(dp) = list[0].1.get("data_points").and_then(|v| v.as_array()).and_then(|a| a.first()) {
                                bone_channels.insert(ch.into(), convert_data_point(dp, ch, invert_anim_axes));
                                continue;
                            }
                        }

                        // If any keyframe uses catmullrom and all points are pure numeric single-dp,
                        // bake to linear keyframes at 0.05s step so Bedrock matches Java curves exactly.
                        let has_catmull = list.iter().any(|(_, kf)| {
                            kf.get("interpolation").and_then(|v| v.as_str()) == Some("catmullrom")
                        });
                        if has_catmull {
                            let numeric_kfs: Option<Vec<(f64, [f64; 3], &str)>> = list
                                .iter()
                                .map(|(t, kf)| {
                                    let dps = kf.get("data_points")?.as_array()?;
                                    if dps.len() != 1 {
                                        return None;
                                    }
                                    let v = try_convert_numeric_dp(&dps[0], ch, invert_anim_axes)?;
                                    let interp = kf.get("interpolation").and_then(|x| x.as_str()).unwrap_or("linear");
                                    Some((t.max(0.0), v, interp))
                                })
                                .collect();
                            if let Some(nkfs) = numeric_kfs {
                                let baked = bake_catmullrom_channel(&nkfs, length, is_looping);
                                if !baked.is_empty() {
                                    bone_channels.insert(ch.into(), Value::Object(baked));
                                    continue;
                                }
                            }
                        }

                        let mut timeline = Map::new();
                        let last_idx = list.len().saturating_sub(1);
                        let mut prev_interp: Option<&str> = None;
                        let mut prev_post_val: Option<Value> = None;
                        for (idx, (t, kf)) in list.iter().enumerate() {
                            let Some(dps) = kf.get("data_points").and_then(|v| v.as_array()) else {
                                continue;
                            };
                            if dps.is_empty() {
                                continue;
                            }
                            let t_key = fmt_time_key(*t);
                            let interp = kf.get("interpolation").and_then(|v| v.as_str()).unwrap_or("linear");
                            let cur_first = convert_data_point(&dps[0], ch, invert_anim_axes);
                            let cur_last = if dps.len() >= 2 {
                                convert_data_point(&dps[1], ch, invert_anim_axes)
                            } else {
                                cur_first.clone()
                            };

                            let entry = if interp == "catmullrom" {
                                let force_linear = is_hold && idx == last_idx;
                                let include_pre = (prev_interp.is_none() && *t > 1e-4)
                                    || matches!(prev_interp, Some(pi) if pi != "catmullrom");
                                let mut obj = Map::new();
                                if include_pre {
                                    obj.insert("pre".into(), cur_first.clone());
                                    obj.insert("post".into(), cur_last.clone());
                                } else {
                                    obj.insert("post".into(), cur_first.clone());
                                }
                                obj.insert(
                                    "lerp_mode".into(),
                                    Value::String(if force_linear { "linear" } else { "catmullrom" }.into()),
                                );
                                Value::Object(obj)
                            } else if dps.len() >= 2 {
                                json!({
                                    "pre": cur_first,
                                    "post": cur_last
                                })
                            } else if prev_interp == Some("step") {
                                if let Some(prev_v) = prev_post_val.clone() {
                                    json!({
                                        "pre": prev_v,
                                        "post": cur_first
                                    })
                                } else {
                                    cur_first
                                }
                            } else {
                                cur_first
                            };
                            timeline.insert(t_key, entry);
                            prev_interp = Some(interp);
                            prev_post_val = Some(cur_last);
                        }
                        if !timeline.is_empty() {
                            bone_channels.insert(ch.into(), Value::Object(timeline));
                        }
                    }
                    if !bone_channels.is_empty() {
                        anim_bones.insert(bname, Value::Object(bone_channels));
                    }
                }
            }

            let mut anim_obj = Map::new();
            anim_obj.insert("loop".into(), loop_val);
            anim_obj.insert("animation_length".into(), json!(r4(length)));
            if !anim_bones.is_empty() {
                anim_obj.insert("bones".into(), Value::Object(anim_bones));
            }
            anim_map.insert(
                format!("animation.kaizer_meg.{}.{}", model_id, anim_key),
                Value::Object(anim_obj),
            );
            anim_ids.push(anim_key);
        }
    }
    anim_ids.sort();
    bone_order.sort();

    let has_head = !head_bones.is_empty();
    if has_head {
        let mut hbones = Map::new();
        for hb in &head_bones {
            hbones.insert(
                hb.clone(),
                json!({
                    "relative_to": { "rotation": "entity" },
                    "rotation": [
                        "query.target_x_rotation - this",
                        "query.target_y_rotation - this",
                        0.0
                    ]
                }),
            );
        }
        anim_map.insert(
            format!("animation.kaizer_meg.{}.look_at_target", model_id),
            json!({
                "loop": true,
                "bones": Value::Object(hbones)
            }),
        );
    }

    // 5. Animation Controllers (1 per animation, 19-bit bitmask in `kaizer:a0..`, <1M for Geyser)
    const BITMASK_BITS: usize = 19;
    let mut anim_controllers = Map::new();
    for (idx, aid) in anim_ids.iter().enumerate() {
        let word = idx / BITMASK_BITS;
        let bit = 1u32 << (idx % BITMASK_BITS);
        let q = format!("math.mod(math.floor(q.property('kaizer:a{}') / {}), 2)", word, bit);
        anim_controllers.insert(
            format!("controller.animation.kaizer_meg.{}.{}", model_id, aid),
            json!({
                "initial_state": "stop",
                "states": {
                    "play": {
                        "animations": [aid],
                        "blend_transition": 0.1,
                        "transitions": [{ "stop": format!("{} == 0", q) }]
                    },
                    "stop": {
                        "blend_transition": 0.1,
                        "transitions": [{ "play": format!("{} != 0", q) }]
                    }
                }
            }),
        );
    }

    // 6. Render Controller (`part_visibility` bitmask `kaizer:b0..` + `overlay_color` via `kaizer:tint`)
    let anim_words = (anim_ids.len() + BITMASK_BITS - 1) / BITMASK_BITS;
    let bone_words = (bone_order.len() + BITMASK_BITS - 1) / BITMASK_BITS;
    let use_part_vis = (anim_words + bone_words + 1) <= 32 && !bone_order.is_empty();
    let rc_id = format!("controller.render.kaizer_meg.{}", model_id);
    let mut rc_body = Map::new();
    rc_body.insert("geometry".into(), json!("Geometry.default"));
    rc_body.insert("materials".into(), json!([{ "*": "Material.default" }]));
    rc_body.insert("textures".into(), json!(["Texture.default"]));
    if use_part_vis {
        let mut pvis: Vec<Value> = Vec::with_capacity(bone_order.len());
        for (idx, bname) in bone_order.iter().enumerate() {
            let word = idx / BITMASK_BITS;
            let bit = 1u32 << (idx % BITMASK_BITS);
            let mut m = Map::new();
            m.insert(
                bname.clone(),
                Value::String(format!(
                    "math.mod(math.floor(q.property('kaizer:b{}') / {}), 2) == 1",
                    word, bit
                )),
            );
            pvis.push(Value::Object(m));
        }
        rc_body.insert("part_visibility".into(), Value::Array(pvis));
    }
    rc_body.insert(
        "overlay_color".into(),
        json!({
            "r": "q.property('kaizer:tint') > 0 ? math.floor((q.property('kaizer:tint') - 1) / 4096) / 63.0 : 0.0",
            "g": "q.property('kaizer:tint') > 0 ? math.mod(math.floor((q.property('kaizer:tint') - 1) / 64), 64) / 63.0 : 0.0",
            "b": "q.property('kaizer:tint') > 0 ? math.mod(q.property('kaizer:tint') - 1, 64) / 63.0 : 0.0",
            "a": "q.property('kaizer:tint') > 0 ? 0.55 : 0.0"
        }),
    );
    let rc_doc = json!({
        "format_version": "1.8.0",
        "render_controllers": {
            rc_id.clone(): Value::Object(rc_body)
        }
    });

    // 7. Client Entity definition (`kaizer_meg:<model_id>`)
    let mut ent_anims = Map::new();
    let mut animate_list: Vec<Value> = Vec::new();
    if has_head {
        ent_anims.insert(
            "look_at_target".into(),
            Value::String(format!("animation.kaizer_meg.{}.look_at_target", model_id)),
        );
        animate_list.push(Value::String("look_at_target".into()));
    }
    for aid in &anim_ids {
        ent_anims.insert(
            aid.clone(),
            Value::String(format!("animation.kaizer_meg.{}.{}", model_id, aid)),
        );
        let ctrl_key = format!("ctrl_{}", aid);
        ent_anims.insert(
            ctrl_key.clone(),
            Value::String(format!("controller.animation.kaizer_meg.{}.{}", model_id, aid)),
        );
        animate_list.push(Value::String(ctrl_key));
    }

    // Use compact deterministic hashed file paths (<= 41 chars) so Bedrock NEVER drops
    // long blueprint names (>= 80-char Bedrock resource pack path limit).
    let file_slug = short_model_hash(&model_id);
    let tex_rel = format!("textures/entity/km/{}", file_slug);
    let entity_doc = json!({
        "format_version": "1.10.0",
        "minecraft:client_entity": {
            "description": {
                "identifier": format!("kaizer_meg:{}", model_id),
                "materials": { "default": default_material },
                "textures": { "default": tex_rel },
                "geometry": { "default": geo_id },
                "animations": Value::Object(ent_anims),
                "scripts": {
                    "animate": Value::Array(animate_list)
                },
                "render_controllers": [rc_id]
            }
        }
    });

    // 8. Package all Bedrock RP entries (all paths strictly < 50 chars)
    let mut bedrock_entries = IndexMap::new();
    let png_bytes = crate::j2b::atlas::encode_rgba_png(&atlas_img)
        .ok_or_else(|| "Failed to encode native model atlas PNG".to_string())?;
    bedrock_entries.insert(format!("{}.png", tex_rel), png_bytes);
    bedrock_entries.insert(
        format!("models/entity/{}.geo.json", file_slug),
        serde_json::to_vec(&geo_doc).map_err(|e| e.to_string())?,
    );
    if !anim_map.is_empty() {
        let anim_doc = json!({
            "format_version": "1.8.0",
            "animations": Value::Object(anim_map)
        });
        bedrock_entries.insert(
            format!("animations/{}.animation.json", file_slug),
            serde_json::to_vec(&anim_doc).map_err(|e| e.to_string())?,
        );
    }
    if !anim_controllers.is_empty() {
        let ac_doc = json!({
            "format_version": "1.10.0",
            "animation_controllers": Value::Object(anim_controllers)
        });
        bedrock_entries.insert(
            format!("animation_controllers/{}.ac.json", file_slug),
            serde_json::to_vec(&ac_doc).map_err(|e| e.to_string())?,
        );
    }
    bedrock_entries.insert(
        format!("render_controllers/{}.rc.json", file_slug),
        serde_json::to_vec(&rc_doc).map_err(|e| e.to_string())?,
    );
    bedrock_entries.insert(
        format!("entity/{}.entity.json", file_slug),
        serde_json::to_vec(&entity_doc).map_err(|e| e.to_string())?,
    );

    Ok(CompiledNativeModel {
        model_id,
        animations: anim_ids,
        bones: if use_part_vis { bone_order } else { Vec::new() },
        has_head,
        bedrock_entries,
    })
}

fn stitch_model_atlas(decoded: &[Option<(RgbaImage, f64, f64)>]) -> (RgbaImage, Vec<AtlasTexRect>) {
    let mut rects = vec![
        AtlasTexRect {
            ox: 0.0,
            oy: 0.0,
            tw: 1.0,
            th: 1.0,
            uv_w: 16.0,
            uv_h: 16.0,
        };
        decoded.len()
    ];
    let mut active: Vec<usize> = decoded
        .iter()
        .enumerate()
        .filter_map(|(i, o)| o.as_ref().map(|_| i))
        .collect();
    if active.is_empty() {
        return (
            RgbaImage::from_pixel(16, 16, image::Rgba([255, 255, 255, 255])),
            rects,
        );
    }
    if active.len() == 1 {
        let idx = active[0];
        let (ref img, uv_w, uv_h) = *decoded[idx].as_ref().unwrap();
        rects[idx] = AtlasTexRect {
            ox: 0.0,
            oy: 0.0,
            tw: img.width() as f64,
            th: img.height() as f64,
            uv_w,
            uv_h,
        };
        return (img.clone(), rects);
    }

    // Height-sorted shelf packing (tallest first) with align4 tight bounds
    active.sort_by(|&a, &b| {
        let (ref ia, _, _) = *decoded[a].as_ref().unwrap();
        let (ref ib, _, _) = *decoded[b].as_ref().unwrap();
        ib.height()
            .cmp(&ia.height())
            .then_with(|| ib.width().cmp(&ia.width()))
            .then_with(|| a.cmp(&b))
    });

    let max_single_w = active
        .iter()
        .map(|&i| decoded[i].as_ref().unwrap().0.width())
        .max()
        .unwrap_or(16);
    let total_area: u64 = active
        .iter()
        .map(|&i| {
            let (ref img, _, _) = *decoded[i].as_ref().unwrap();
            img.width() as u64 * img.height() as u64
        })
        .sum();
    let target_w = ((total_area as f64 * 1.1).sqrt().ceil() as u32).max(max_single_w);

    let mut placements: Vec<(u32, u32)> = Vec::with_capacity(active.len());
    let mut cur_x = 0u32;
    let mut cur_y = 0u32;
    let mut row_h = 0u32;
    let mut used_w = 0u32;

    for &idx in &active {
        let (ref img, _, _) = *decoded[idx].as_ref().unwrap();
        let (w, h) = img.dimensions();
        if cur_x > 0 && cur_x + w > target_w {
            cur_y += row_h;
            cur_x = 0;
            row_h = 0;
        }
        placements.push((cur_x, cur_y));
        cur_x += w;
        if cur_x > used_w {
            used_w = cur_x;
        }
        if h > row_h {
            row_h = h;
        }
    }
    let align4 = |v: u32| -> u32 { ((v + 3) & !3).max(4) };
    let atlas_w = align4(used_w);
    let atlas_h = align4(cur_y + row_h);

    let mut canvas = RgbaImage::from_pixel(atlas_w, atlas_h, image::Rgba([0, 0, 0, 0]));
    for (&orig_idx, (px, py)) in active.iter().zip(placements.iter()) {
        let (ref img, uv_w, uv_h) = *decoded[orig_idx].as_ref().unwrap();
        image::imageops::replace(&mut canvas, img, *px as i64, *py as i64);
        rects[orig_idx] = AtlasTexRect {
            ox: *px as f64,
            oy: *py as f64,
            tw: img.width() as f64,
            th: img.height() as f64,
            uv_w,
            uv_h,
        };
    }
    (canvas, rects)
}

fn build_bedrock_cube(
    el: &Value,
    tex_rects: &[AtlasTexRect],
    res_w: f64,
    res_h: f64,
    bbox_min: &mut [f64; 3],
    bbox_max: &mut [f64; 3],
    has_uv_rotation: &mut bool,
) -> Option<Value> {
    if el.get("visibility").and_then(|v| v.as_bool()) == Some(false) {
        return None;
    }
    if let Some(t) = el.get("type").and_then(|v| v.as_str()) {
        if t != "cube" {
            return None;
        }
    }
    let from = parse_vec3_f64(el.get("from"), [0.0, 0.0, 0.0]);
    let to = parse_vec3_f64(el.get("to"), [0.0, 0.0, 0.0]);
    let sx = (to[0] - from[0]).abs();
    let sy = (to[1] - from[1]).abs();
    let sz = (to[2] - from[2]).abs();

    let bx0 = -to[0].max(from[0]);
    let by0 = from[1].min(to[1]);
    let bz0 = from[2].min(to[2]);
    let corners_min = [bx0, by0, bz0];
    let corners_max = [bx0 + sx, by0 + sy, bz0 + sz];
    for i in 0..3 {
        if corners_min[i] < bbox_min[i] {
            bbox_min[i] = corners_min[i];
        }
        if corners_max[i] > bbox_max[i] {
            bbox_max[i] = corners_max[i];
        }
    }

    let mut cube = Map::new();
    cube.insert("origin".into(), json!([r4(bx0), r4(by0), r4(bz0)]));
    cube.insert("size".into(), json!([r4(sx), r4(sy), r4(sz)]));

    let rot = parse_vec3_f64(el.get("rotation"), [0.0, 0.0, 0.0]);
    if rot[0].abs() > 1e-4 || rot[1].abs() > 1e-4 || rot[2].abs() > 1e-4 {
        let orig = parse_vec3_f64(el.get("origin"), [0.0, 0.0, 0.0]);
        cube.insert("pivot".into(), json!([r4(-orig[0]), r4(orig[1]), r4(orig[2])]));
        cube.insert("rotation".into(), json!([r4(-rot[0]), r4(-rot[1]), r4(rot[2])]));
    }
    if let Some(inf) = el.get("inflate").and_then(|v| v.as_f64()) {
        if inf.abs() > 1e-5 {
            cube.insert("inflate".into(), json!(r4(inf)));
        }
    }

    // Per-face UV remapped into our single stitched atlas
    let mut uv_map = Map::new();
    if let Some(faces) = el.get("faces").and_then(|v| v.as_object()) {
        for dir in ["north", "east", "south", "west", "up", "down"] {
            let Some(face) = faces.get(dir).and_then(|v| v.as_object()) else {
                continue;
            };
            let tex_val = face.get("texture");
            if tex_val.is_none() || tex_val == Some(&Value::Null) {
                continue;
            }
            let tex_idx = tex_val.and_then(|v| v.as_u64()).unwrap_or(0) as usize;
            let Some(uv_arr) = face.get("uv").and_then(|v| v.as_array()) else {
                continue;
            };
            if uv_arr.len() < 4 {
                continue;
            }
            let u1 = uv_arr[0].as_f64().unwrap_or(0.0);
            let v1 = uv_arr[1].as_f64().unwrap_or(0.0);
            let u2 = uv_arr[2].as_f64().unwrap_or(0.0);
            let v2 = uv_arr[3].as_f64().unwrap_or(0.0);
            let (ox, oy, su, sv) = if let Some(rect) = tex_rects.get(tex_idx) {
                (rect.ox, rect.oy, rect.tw / rect.uv_w, rect.th / rect.uv_h)
            } else {
                (0.0, 0.0, 1.0 / res_w * 16.0, 1.0 / res_h * 16.0)
            };
            let au1 = ox + u1 * su;
            let av1 = oy + v1 * sv;
            let au2 = ox + u2 * su;
            let av2 = oy + v2 * sv;
            let (fu, fv, fsu, fsv) = if dir == "up" || dir == "down" {
                (au2, av2, au1 - au2, av1 - av2)
            } else {
                (au1, av1, au2 - au1, av2 - av1)
            };
            let mut fobj = Map::new();
            fobj.insert("uv".into(), json!([r4(fu), r4(fv)]));
            fobj.insert("uv_size".into(), json!([r4(fsu), r4(fsv)]));
            if let Some(frot) = face.get("rotation").and_then(|v| v.as_i64()) {
                let norm = ((frot % 360) + 360) % 360;
                if norm != 0 {
                    *has_uv_rotation = true;
                    fobj.insert("uv_rotation".into(), json!(norm));
                }
            }
            uv_map.insert(dir.into(), Value::Object(fobj));
        }
    }
    if !uv_map.is_empty() {
        cube.insert("uv".into(), Value::Object(uv_map));
    } else {
        cube.insert("uv".into(), json!([0, 0]));
    }

    Some(Value::Object(cube))
}

fn collect_bbmodels_rec(dir: &Path, out: &mut Vec<std::path::PathBuf>) {
    let Ok(rd) = fs::read_dir(dir) else {
        return;
    };
    for ent in rd.flatten() {
        let p = ent.path();
        if p.is_dir() {
            collect_bbmodels_rec(&p, out);
        } else if p
            .extension()
            .and_then(|s| s.to_str())
            .map(|e| e.eq_ignore_ascii_case("bbmodel"))
            .unwrap_or(false)
        {
            out.push(p);
        }
    }
}

/// Remove dashes & non-alnum characters and enforce <= `max_len` (default 13) with collision-safe suffixes.
fn sanitize_texture_name(raw: &str, max_len: usize, used: &mut HashSet<String>, idx: usize) -> String {
    let stem = raw
        .strip_suffix(".png")
        .or_else(|| raw.strip_suffix(".PNG"))
        .unwrap_or(raw);
    let mut clean: String = stem
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| c.to_ascii_lowercase())
        .collect();
    if clean.is_empty() {
        clean = format!("tex{}", idx);
    }
    if clean.len() > max_len {
        clean.truncate(max_len);
    }
    if used.insert(clean.clone()) {
        return clean;
    }
    for n in 1..999usize {
        let suf = n.to_string();
        let keep = max_len.saturating_sub(suf.len());
        let candidate = format!("{}{}", &clean[..clean.len().min(keep)], suf);
        if used.insert(candidate.clone()) {
            return candidate;
        }
    }
    clean
}

/// Strip digits, underscores, and brackets from animation names (`[a-z]` only) for GeyserModelEngine compatibility.
fn sanitize_animation_name(raw: &str, used: &mut HashSet<String>, idx: usize) -> String {
    let mut clean: String = raw
        .chars()
        .filter(|c| c.is_ascii_alphabetic())
        .map(|c| c.to_ascii_lowercase())
        .collect();
    if clean.is_empty() {
        clean = "anim".to_string();
    }
    if used.insert(clean.clone()) {
        return clean;
    }
    // Use alphabetic suffix (never digits/underscores!)
    for i in 0..26usize {
        let c = (b'a' + ((idx + i) % 26) as u8) as char;
        let candidate = format!("{}{}", clean, c);
        if used.insert(candidate.clone()) {
            return candidate;
        }
    }
    format!("{}alt", clean)
}

const ZF_BB_PLANE_EPS: f64 = 0.02;
const ZF_BB_COPLANAR_TOL: f64 = 0.015;
const ZF_BB_OVERLAP_MIN: f64 = 0.01;
const ZF_BB_BIAS: f64 = 0.02;
const ZF_BB_NEG_FACES: [&str; 3] = ["east", "down", "north"];
const ZF_BB_POS_FACES: [&str; 3] = ["west", "up", "south"];

fn bb_read_vec3(obj: &Value, key: &str) -> [f64; 3] {
    let Some(arr) = obj.get(key).and_then(|v| v.as_array()) else {
        return [0.0, 0.0, 0.0];
    };
    if arr.len() < 3 {
        return [0.0, 0.0, 0.0];
    }
    [
        arr[0].as_f64().unwrap_or(0.0),
        arr[1].as_f64().unwrap_or(0.0),
        arr[2].as_f64().unwrap_or(0.0),
    ]
}

fn bb_has_face(cube: &Value, face_name: &str) -> bool {
    match cube.get("uv") {
        Some(Value::Object(m)) => m.contains_key(face_name),
        Some(Value::Array(_)) => true,
        _ => false,
    }
}

fn bb_quantized_cube_rot_key(cube: &Value) -> String {
    let r = bb_read_vec3(cube, "rotation");
    if r[0].abs() <= 1e-4 && r[1].abs() <= 1e-4 && r[2].abs() <= 1e-4 {
        return "0".to_string();
    }
    let p = bb_read_vec3(cube, "pivot");
    format!("{:.2},{:.2},{:.2}@{:.2},{:.2},{:.2}", r[0], r[1], r[2], p[0], p[1], p[2])
}

fn is_zero_rest_rot_chain(
    bone_name: &str,
    bone_meta: &HashMap<String, (bool, Option<String>)>,
    cache: &mut HashMap<String, bool>,
    visiting: &mut HashSet<String>,
) -> bool {
    if bone_name.is_empty() {
        return true;
    }
    if let Some(&v) = cache.get(bone_name) {
        return v;
    }
    if !visiting.insert(bone_name.to_string()) {
        return true;
    }
    let res = if let Some((zero_rot, parent)) = bone_meta.get(bone_name) {
        if !*zero_rot {
            false
        } else if let Some(p) = parent {
            is_zero_rest_rot_chain(p, bone_meta, cache, visiting)
        } else {
            true
        }
    } else {
        true
    };
    cache.insert(bone_name.to_string(), res);
    res
}

fn mitigate_bbmodel_z_fighting(bones: &mut [Value]) {
    if bones.is_empty() {
        return;
    }
    let mut bone_meta: HashMap<String, (bool, Option<String>)> = HashMap::new();
    for b in bones.iter() {
        let Some(name) = b.get("name").and_then(|v| v.as_str()) else {
            continue;
        };
        let r = bb_read_vec3(b, "rotation");
        let zero_rot = r[0].abs() <= 1e-4 && r[1].abs() <= 1e-4 && r[2].abs() <= 1e-4;
        let parent = b.get("parent").and_then(|v| v.as_str()).map(|s| s.to_string());
        bone_meta.insert(name.to_string(), (zero_rot, parent));
    }
    let mut zero_chain_cache: HashMap<String, bool> = HashMap::new();

    let mut coords: Vec<(usize, usize, String)> = Vec::new();
    for (bone_idx, b) in bones.iter_mut().enumerate() {
        let bone_name = b.get("name").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let zero_chain = is_zero_rest_rot_chain(&bone_name, &bone_meta, &mut zero_chain_cache, &mut HashSet::new());
        let Some(cubes) = b.get_mut("cubes").and_then(|v| v.as_array_mut()) else {
            continue;
        };
        for (cube_idx, cube) in cubes.iter_mut().enumerate() {
            if !cube.is_object() {
                continue;
            }
            let mut orig = bb_read_vec3(cube, "origin");
            let mut size = bb_read_vec3(cube, "size");
            let mut flat_axis = None;
            let mut flat_count = 0usize;
            for a in 0..3 {
                if size[a] < 0.001 {
                    flat_axis = Some(a);
                    flat_count += 1;
                }
            }
            if let Some(a) = flat_axis.filter(|_| flat_count == 1) {
                let neg = ZF_BB_NEG_FACES[a];
                let pos = ZF_BB_POS_FACES[a];
                let has_both = cube
                    .get("uv")
                    .and_then(|v| v.as_object())
                    .map(|uv| uv.contains_key(neg) && uv.contains_key(pos))
                    .unwrap_or(false);
                if has_both {
                    orig[a] -= ZF_BB_PLANE_EPS * 0.5;
                    size[a] = ZF_BB_PLANE_EPS;
                    if let Some(obj) = cube.as_object_mut() {
                        obj.insert("origin".into(), json!([r4(orig[0]), r4(orig[1]), r4(orig[2])]));
                        obj.insert("size".into(), json!([r4(size[0]), r4(size[1]), r4(size[2])]));
                        if let Some(Value::Object(uv)) = obj.get_mut("uv") {
                            uv.retain(|k, _| k == neg || k == pos);
                        }
                    }
                }
            }
            let cube_rot = bb_quantized_cube_rot_key(cube);
            let rot_key = if zero_chain && cube_rot == "0" {
                "0".to_string()
            } else {
                format!("{}:{}", bone_idx, cube_rot)
            };
            coords.push((bone_idx, cube_idx, rot_key));
        }
    }

    let count = coords.len();
    if count < 2 {
        return;
    }
    let mut mins = vec![[0.0_f64; 3]; count];
    let mut maxs = vec![[0.0_f64; 3]; count];
    let mut vols = vec![0.0_f64; count];

    for _pass in 0..3 {
        for (idx, (bi, ci, _)) in coords.iter().enumerate() {
            let cube = &bones[*bi]["cubes"][*ci];
            let orig = bb_read_vec3(cube, "origin");
            let size = bb_read_vec3(cube, "size");
            let inf = cube.get("inflate").and_then(|v| v.as_f64()).unwrap_or(0.0);
            let mut v = 1.0;
            for a in 0..3 {
                mins[idx][a] = orig[a] - inf;
                maxs[idx][a] = orig[a] + size[a] + inf;
                v *= (maxs[idx][a] - mins[idx][a]).max(1e-4);
            }
            vols[idx] = v.max(1e-4);
        }

        let mut nudge = vec![[false; 6]; count];
        let mut any = false;
        for i in 0..count {
            let (bi, ci, ref ri) = coords[i];
            for j in (i + 1)..count {
                let (bj, cj, ref rj) = coords[j];
                if ri != rj {
                    continue;
                }
                let cube_i = &bones[bi]["cubes"][ci];
                let cube_j = &bones[bj]["cubes"][cj];
                for a in 0..3 {
                    let o1 = (a + 1) % 3;
                    let o2 = (a + 2) % 3;
                    let ov1 = maxs[i][o1].min(maxs[j][o1]) - mins[i][o1].max(mins[j][o1]);
                    let ov2 = maxs[i][o2].min(maxs[j][o2]) - mins[i][o2].max(mins[j][o2]);
                    if ov1 <= ZF_BB_OVERLAP_MIN || ov2 <= ZF_BB_OVERLAP_MIN {
                        continue;
                    }
                    if bb_has_face(cube_i, ZF_BB_NEG_FACES[a])
                        && bb_has_face(cube_j, ZF_BB_NEG_FACES[a])
                        && (mins[i][a] - mins[j][a]).abs() < ZF_BB_COPLANAR_TOL
                    {
                        let w = if vols[i] < vols[j] - 1e-3 { i } else { j };
                        nudge[w][a * 2] = true;
                        any = true;
                    }
                    if bb_has_face(cube_i, ZF_BB_POS_FACES[a])
                        && bb_has_face(cube_j, ZF_BB_POS_FACES[a])
                        && (maxs[i][a] - maxs[j][a]).abs() < ZF_BB_COPLANAR_TOL
                    {
                        let w = if vols[i] < vols[j] - 1e-3 { i } else { j };
                        nudge[w][a * 2 + 1] = true;
                        any = true;
                    }
                }
            }
        }
        if !any {
            break;
        }
        for (idx, (bi, ci, _)) in coords.iter().enumerate() {
            if !nudge[idx].iter().any(|&b| b) {
                continue;
            }
            let cube = &mut bones[*bi]["cubes"][*ci];
            let mut orig = bb_read_vec3(cube, "origin");
            let mut size = bb_read_vec3(cube, "size");
            for a in 0..3 {
                if nudge[idx][a * 2] {
                    orig[a] -= ZF_BB_BIAS;
                    size[a] += ZF_BB_BIAS;
                }
                if nudge[idx][a * 2 + 1] {
                    size[a] += ZF_BB_BIAS;
                }
            }
            if let Some(obj) = cube.as_object_mut() {
                obj.insert("origin".into(), json!([r4(orig[0]), r4(orig[1]), r4(orig[2])]));
                obj.insert("size".into(), json!([r4(size[0]), r4(size[1]), r4(size[2])]));
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compiles_native_bbmodel_with_hierarchy_uv_animations_and_hurt_overlay() {
        let img = RgbaImage::from_pixel(64, 64, image::Rgba([200, 180, 160, 255]));
        let mut png = Cursor::new(Vec::new());
        img.write_to(&mut png, ImageFormat::Png).unwrap();
        let b64 = base64::engine::general_purpose::STANDARD.encode(png.into_inner());
        let bb = json!({
            "name": "Skeleton Minion",
            "resolution": { "width": 256, "height": 256 },
            "textures": [
                { "name": "skeleton_minion", "width": 64, "height": 64, "uv_width": 64, "uv_height": 64, "source": format!("data:image/png;base64,{}", b64) }
            ],
            "elements": [
                {
                    "uuid": "c1",
                    "type": "cube",
                    "from": [-4, 11, -3],
                    "to": [4, 13, 3],
                    "origin": [0, 12, 0],
                    "faces": {
                        "north": { "uv": [22, 40, 30, 42], "texture": 0 },
                        "up": { "uv": [8, 22, 0, 16], "texture": 0 }
                    }
                }
            ],
            "outliner": [
                {
                    "name": "root",
                    "uuid": "b_root",
                    "origin": [0, 0, 0],
                    "children": [
                        {
                            "name": "hi_head",
                            "uuid": "b_head",
                            "origin": [0, 24, 1],
                            "children": ["c1"]
                        }
                    ]
                }
            ],
            "animations": [
                {
                    "name": "idle",
                    "loop": "loop",
                    "length": 1.0,
                    "animators": {
                        "b_head": {
                            "type": "bone",
                            "name": "hi_head",
                            "keyframes": [
                                { "channel": "rotation", "time": 0.0, "data_points": [{ "x": "10", "y": "20", "z": "5" }] },
                                { "channel": "rotation", "time": 0.5, "data_points": [{ "x": "-10", "y": "-20", "z": "5" }] }
                            ]
                        }
                    }
                }
            ]
        });

        let compiled = compile_native_bbmodel_bytes(&serde_json::to_vec(&bb).unwrap(), "skeleton_minion").unwrap();
        let slug = short_model_hash("skeleton_minion");
        assert_eq!(compiled.model_id, "skeleton_minion");
        assert_eq!(compiled.animations, vec!["idle"]);
        assert!(compiled.has_head);
        assert!(compiled.bones.contains(&"hi_head".to_string()));
        for path in compiled.bedrock_entries.keys() {
            assert!(path.len() < 80, "Path exceeds Bedrock 80-char limit: {}", path);
        }
        let ent_path = format!("entity/{}.entity.json", slug);
        let geo_path = format!("models/entity/{}.geo.json", slug);
        let anim_path = format!("animations/{}.animation.json", slug);
        let ac_path = format!("animation_controllers/{}.ac.json", slug);
        let rc_path = format!("render_controllers/{}.rc.json", slug);
        assert!(compiled.bedrock_entries.contains_key(&ent_path));
        assert!(compiled.bedrock_entries.contains_key(&geo_path));
        assert!(compiled.bedrock_entries.contains_key(&anim_path));
        assert!(compiled.bedrock_entries.contains_key(&ac_path));
        assert!(compiled.bedrock_entries.contains_key(&rc_path));

        // Verify `up` face UV swap: [8,22,0,16] -> uv=[0,16], uv_size=[8,6]
        let geo: Value = serde_json::from_slice(&compiled.bedrock_entries[&geo_path]).unwrap();
        let bones = geo["minecraft:geometry"][0]["bones"].as_array().unwrap();
        let head = bones.iter().find(|b| b["name"] == "hi_head").unwrap();
        assert_eq!(head["cubes"][0]["uv"]["up"]["uv"], json!([0.0, 16.0]));
        assert_eq!(head["cubes"][0]["uv"]["up"]["uv_size"], json!([8.0, 6.0]));

        // Verify `look_at_target` uses entity-relative `- this` rotation and runs first
        let anim_doc: Value = serde_json::from_slice(&compiled.bedrock_entries[&anim_path]).unwrap();
        let look = &anim_doc["animations"]["animation.kaizer_meg.skeleton_minion.look_at_target"]["bones"]["hi_head"];
        assert_eq!(look["relative_to"]["rotation"], json!("entity"));
        assert_eq!(look["rotation"][0], json!("query.target_x_rotation - this"));
        let ent_doc: Value = serde_json::from_slice(&compiled.bedrock_entries[&ent_path]).unwrap();
        assert_eq!(ent_doc["minecraft:client_entity"]["description"]["scripts"]["animate"][0], json!("look_at_target"));

        // Verify pre-5.0 `.bbmodel` preserves Bedrock animation signs `[10, 20, 5]` (no double-flip!)
        let idle_rot0 = &anim_doc["animations"]["animation.kaizer_meg.skeleton_minion.idle"]["bones"]["hi_head"]["rotation"]["0"];
        assert_eq!(idle_rot0, &json!([10.0, 20.0, 5.0]));

        // Verify 5.0+ `.bbmodel` DOES flip X/Y for Bedrock `[-10, -20, 5]`
        let mut bb_v5 = bb.clone();
        bb_v5.as_object_mut().unwrap().insert("meta".into(), json!({ "format_version": "5.0", "model_format": "free" }));
        let compiled_v5 = compile_native_bbmodel_bytes(&serde_json::to_vec(&bb_v5).unwrap(), "skeleton_minion").unwrap();
        let anim_v5: Value = serde_json::from_slice(&compiled_v5.bedrock_entries[&anim_path]).unwrap();
        assert_eq!(
            anim_v5["animations"]["animation.kaizer_meg.skeleton_minion.idle"]["bones"]["hi_head"]["rotation"]["0"],
            json!([-10.0, -20.0, 5.0])
        );

        // Verify render controller has `overlay_color` driven by `kaizer:tint`
        let rc: Value = serde_json::from_slice(&compiled.bedrock_entries[&rc_path]).unwrap();
        let rc_body = &rc["render_controllers"]["controller.render.kaizer_meg.skeleton_minion"];
        assert!(rc_body.get("overlay_color").is_some());
        assert!(rc_body["overlay_color"]["a"].as_str().unwrap().contains("kaizer:tint"));

        // Optional local export helper when KAIZER_BBMODEL_DIR & KAIZER_OUT_MCPACK are provided
        if let (Ok(in_dir), Ok(out_pack)) = (
            std::env::var("KAIZER_BBMODEL_DIR"),
            std::env::var("KAIZER_OUT_MCPACK"),
        ) {
            let (mut entries, count) = collect_bbmodel_bedrock_entries(
                &[],
                &[in_dir],
                &BbModelOptions::default(),
            );
            assert!(count > 0, "Expected at least 1 .bbmodel");
            for path in entries.keys() {
                assert!(path.len() < 80, "Exported path exceeds 80 chars: {} ({})", path, path.len());
            }
            let mut manifest = crate::j2b::pack::build_manifest(
                "KaizerMEGModels",
                "kaizer_meg_models",
            );
            if let Some(h) = manifest.get_mut("header").and_then(|v| v.as_object_mut()) {
                h.insert("version".into(), json!([1, 0, 3]));
            }
            if let Some(m) = manifest.pointer_mut("/modules/0").and_then(|v| v.as_object_mut()) {
                m.insert("version".into(), json!([1, 0, 3]));
            }
            entries.insert(
                "manifest.json".into(),
                serde_json::to_vec_pretty(&manifest).unwrap(),
            );
            let bytes = crate::j2b::pack::zip_entries(&entries, true).unwrap();
            fs::write(&out_pack, &bytes).unwrap();
            println!("Exported {} native models -> {} ({} bytes)", count, out_pack, bytes.len());
        }
    }

    #[test]
    fn test_bbmodel_texture_crop_skins_hd_and_anim_strips() {
        fn encode_png(w: u32, h: u32) -> String {
            let img = RgbaImage::from_pixel(w, h, image::Rgba([60, 160, 60, 255]));
            let mut png = Cursor::new(Vec::new());
            img.write_to(&mut png, ImageFormat::Png).unwrap();
            base64::engine::general_purpose::STANDARD.encode(png.into_inner())
        }

        // 1. Skin with 64x32 res (zombie-style): 64x64 PNG, resolution 64x32, no uv_width/uv_height
        let b64_skin = encode_png(64, 64);
        let bb_skin = json!({
            "meta": { "format_version": "4.0", "model_format": "free" },
            "resolution": { "width": 64, "height": 32 },
            "textures": [
                { "name": "zombie.png", "source": format!("data:image/png;base64,{}", b64_skin) }
            ],
            "elements": [
                {
                    "uuid": "el_h", "name": "head", "type": "cube",
                    "from": [-4, 24, -4], "to": [4, 32, 4], "origin": [0, 24, 0],
                    "faces": { "north": { "uv": [8, 4, 16, 8], "texture": 0 } }
                }
            ],
            "outliner": [
                { "uuid": "b_h", "name": "h_head", "origin": [0, 24, 0], "children": ["el_h"] }
            ]
        });
        let c_skin = compile_native_bbmodel_bytes(&serde_json::to_vec(&bb_skin).unwrap(), "zombie_skin").unwrap();
        let slug_skin = short_model_hash("zombie_skin");
        let skin_png = image::load_from_memory(&c_skin.bedrock_entries[&format!("textures/entity/km/{}.png", slug_skin)]).unwrap();
        assert_eq!(skin_png.dimensions(), (64, 64));
        let skin_geo: Value = serde_json::from_slice(&c_skin.bedrock_entries[&format!("models/entity/{}.geo.json", slug_skin)]).unwrap();
        assert_eq!(skin_geo["minecraft:geometry"][0]["description"]["texture_width"], json!(64));
        assert_eq!(skin_geo["minecraft:geometry"][0]["description"]["texture_height"], json!(64));
        let skin_north = &skin_geo["minecraft:geometry"][0]["bones"][0]["cubes"][0]["uv"]["north"];
        assert_eq!(skin_north["uv"], json!([8.0, 8.0]));
        assert_eq!(skin_north["uv_size"], json!([8.0, 8.0]));

        // 2. HD square texture (m4a1-style): 128x128 PNG with uv_width/uv_height=32
        let b64_hd = encode_png(128, 128);
        let bb_hd = json!({
            "meta": { "format_version": "5.0", "model_format": "free" },
            "resolution": { "width": 32, "height": 32 },
            "textures": [
                { "name": "hd.png", "width": 128, "height": 128, "uv_width": 32, "uv_height": 32, "source": format!("data:image/png;base64,{}", b64_hd) }
            ],
            "elements": [
                {
                    "uuid": "el_g", "name": "gun", "type": "cube",
                    "from": [-1, 0, -1], "to": [1, 2, 1], "origin": [0, 0, 0],
                    "faces": { "north": { "uv": [4, 8, 12, 16], "texture": 0 } }
                }
            ],
            "outliner": [
                { "uuid": "b_g", "name": "root", "origin": [0, 0, 0], "children": ["el_g"] }
            ]
        });
        let c_hd = compile_native_bbmodel_bytes(&serde_json::to_vec(&bb_hd).unwrap(), "hd_gun").unwrap();
        let slug_hd = short_model_hash("hd_gun");
        let hd_png = image::load_from_memory(&c_hd.bedrock_entries[&format!("textures/entity/km/{}.png", slug_hd)]).unwrap();
        assert_eq!(hd_png.dimensions(), (128, 128));
        let hd_geo: Value = serde_json::from_slice(&c_hd.bedrock_entries[&format!("models/entity/{}.geo.json", slug_hd)]).unwrap();
        assert_eq!(hd_geo["minecraft:geometry"][0]["description"]["texture_width"], json!(128));
        assert_eq!(hd_geo["minecraft:geometry"][0]["description"]["texture_height"], json!(128));
        let hd_north = &hd_geo["minecraft:geometry"][0]["bones"][0]["cubes"][0]["uv"]["north"];
        assert_eq!(hd_north["uv"], json!([16.0, 32.0]));
        assert_eq!(hd_north["uv_size"], json!([32.0, 32.0]));

        // 3. True animated vertical strip (skeleton_boss_eyes_anim-style): 16x128 PNG with uv_width/uv_height=16
        let b64_strip = encode_png(16, 128);
        let bb_strip = json!({
            "meta": { "format_version": "4.10", "model_format": "free" },
            "resolution": { "width": 16, "height": 16 },
            "textures": [
                { "name": "eyes_anim", "width": 16, "height": 128, "uv_width": 16, "uv_height": 16, "source": format!("data:image/png;base64,{}", b64_strip) }
            ],
            "elements": [
                {
                    "uuid": "el_e", "name": "eyes", "type": "cube",
                    "from": [-2, 26, -4], "to": [2, 28, -3], "origin": [0, 27, -3.5],
                    "faces": { "north": { "uv": [2, 4, 10, 12], "texture": 0 } }
                }
            ],
            "outliner": [
                { "uuid": "b_e", "name": "h_head", "origin": [0, 24, 0], "children": ["el_e"] }
            ]
        });
        let c_strip = compile_native_bbmodel_bytes(&serde_json::to_vec(&bb_strip).unwrap(), "eyes_anim").unwrap();
        let slug_strip = short_model_hash("eyes_anim");
        let strip_png = image::load_from_memory(&c_strip.bedrock_entries[&format!("textures/entity/km/{}.png", slug_strip)]).unwrap();
        assert_eq!(strip_png.dimensions(), (16, 16));
        let strip_geo: Value = serde_json::from_slice(&c_strip.bedrock_entries[&format!("models/entity/{}.geo.json", slug_strip)]).unwrap();
        assert_eq!(strip_geo["minecraft:geometry"][0]["description"]["texture_width"], json!(16));
        assert_eq!(strip_geo["minecraft:geometry"][0]["description"]["texture_height"], json!(16));
        let strip_north = &strip_geo["minecraft:geometry"][0]["bones"][0]["cubes"][0]["uv"]["north"];
        assert_eq!(strip_north["uv"], json!([2.0, 4.0]));
    }

    #[test]
    fn z_fighting_mitigation_separates_chest_gorget_helm_stack() {
        let b64 = {
            let img = RgbaImage::from_pixel(64, 64, image::Rgba([60, 60, 90, 255]));
            let mut png = Cursor::new(Vec::new());
            img.write_to(&mut png, ImageFormat::Png).unwrap();
            base64::engine::general_purpose::STANDARD.encode(png.into_inner())
        };
        let bb = json!({
            "meta": { "format_version": "4.10", "model_format": "free" },
            "resolution": { "width": 64, "height": 64 },
            "textures": [
                { "name": "boss.png", "width": 64, "height": 64, "uv_width": 64, "uv_height": 64, "source": format!("data:image/png;base64,{}", b64) }
            ],
            "elements": [
                {
                    "uuid": "el_chest", "name": "chest", "type": "cube",
                    "from": [-8, 24, -4.5], "to": [8, 34, 4.5], "origin": [0, 24, 0],
                    "faces": { "north": { "uv": [0, 0, 16, 10], "texture": 0 } }
                },
                {
                    "uuid": "el_gorget", "name": "gorget", "type": "cube",
                    "from": [-5.5, 31.5, -4.5], "to": [5.5, 36.0, 3.5], "origin": [0, 24, 0],
                    "faces": { "north": { "uv": [0, 0, 11, 4], "texture": 0 } }
                },
                {
                    "uuid": "el_helm", "name": "helm", "type": "cube",
                    "from": [-3.5, 34.0, -4.5], "to": [3.5, 40.0, 2.5], "origin": [0, 34, 0],
                    "faces": { "north": { "uv": [0, 0, 7, 6], "texture": 0 } }
                }
            ],
            "outliner": [
                {
                    "uuid": "b_body", "name": "body", "origin": [0, 24, 0],
                    "children": [
                        "el_chest", "el_gorget",
                        { "uuid": "b_head", "name": "h_head", "origin": [0, 34, 0], "children": ["el_helm"] }
                    ]
                }
            ]
        });
        let compiled = compile_native_bbmodel_bytes(&serde_json::to_vec(&bb).unwrap(), "stack_boss").unwrap();
        let slug = short_model_hash("stack_boss");
        let geo: Value = serde_json::from_slice(&compiled.bedrock_entries[&format!("models/entity/{}.geo.json", slug)]).unwrap();
        let bones = geo["minecraft:geometry"][0]["bones"].as_array().unwrap();
        let mut min_zs: Vec<f64> = Vec::new();
        for b in bones {
            if let Some(cubes) = b["cubes"].as_array() {
                for c in cubes {
                    min_zs.push(c["origin"][2].as_f64().unwrap());
                }
            }
        }
        min_zs.sort_by(|a, b| a.partial_cmp(b).unwrap());
        assert_eq!(min_zs.len(), 3);
        assert!((min_zs[0] - (-4.54)).abs() < 1e-4, "helm should move to -4.54, got {:?}", min_zs);
        assert!((min_zs[1] - (-4.52)).abs() < 1e-4, "gorget should move to -4.52, got {:?}", min_zs);
        assert!((min_zs[2] - (-4.50)).abs() < 1e-4, "chest should stay -4.50, got {:?}", min_zs);
    }

    #[test]
    fn bbmodel_splits_animations_at_19_bits_below_1m() {
        let anims: Vec<Value> = (0..22)
            .map(|i| json!({ "name": format!("anim_{}", i), "length": 0.5 }))
            .collect();
        let bb = json!({
            "model_identifier": "bit19_rust_boss",
            "animations": anims,
            "elements": [{ "uuid": "c1", "from": [-4, 0, -4], "to": [4, 8, 4], "faces": {} }],
            "outliner": [{ "uuid": "g1", "name": "root", "children": ["c1"] }]
        });
        let compiled = compile_native_bbmodel_bytes(&serde_json::to_vec(&bb).unwrap(), "bit19_rust_boss").unwrap();
        let slug = short_model_hash("bit19_rust_boss");
        let ac_str = std::str::from_utf8(&compiled.bedrock_entries[&format!("animation_controllers/{}.ac.json", slug)]).unwrap();
        assert!(ac_str.contains("q.property('kaizer:a0') / 262144"));
        assert!(ac_str.contains("q.property('kaizer:a1') / 1"));
        assert!(ac_str.contains("q.property('kaizer:a1') / 4"));
        assert!(!ac_str.contains("524288"));
    }

    #[test]
    fn bbmodel_skips_unused_textures_and_uses_tight_align4_atlas() {
        use base64::Engine as _;
        let make_png = |w: u32, h: u32, c: [u8; 4]| -> String {
            let img = image::RgbaImage::from_pixel(w, h, image::Rgba(c));
            let png = crate::j2b::atlas::encode_rgba_png(&img).unwrap();
            format!("data:image/png;base64,{}", base64::engine::general_purpose::STANDARD.encode(png))
        };
        let bb = json!({
            "model_identifier": "tight_atlas_boss",
            "resolution": { "width": 16, "height": 16 },
            "textures": [
                { "name": "tex_0", "uv_width": 16, "uv_height": 16, "source": make_png(30, 30, [200, 50, 50, 255]) },
                { "name": "unused", "uv_width": 16, "uv_height": 16, "source": make_png(512, 512, [0, 255, 0, 255]) },
                { "name": "tex_2", "uv_width": 16, "uv_height": 16, "source": make_png(18, 50, [50, 50, 220, 255]) }
            ],
            "elements": [{
                "uuid": "c1", "from": [-4, 0, -4], "to": [4, 8, 4],
                "faces": {
                    "north": { "uv": [0, 0, 16, 16], "texture": 0 },
                    "south": { "uv": [0, 0, 16, 16], "texture": 2 }
                }
            }],
            "outliner": [{ "uuid": "g1", "name": "root", "children": ["c1"] }]
        });
        let compiled = compile_native_bbmodel_bytes(&serde_json::to_vec(&bb).unwrap(), "tight_atlas_boss").unwrap();
        let slug = short_model_hash("tight_atlas_boss");
        let geo: Value = serde_json::from_slice(&compiled.bedrock_entries[&format!("models/entity/{}.geo.json", slug)]).unwrap();
        let desc = &geo["minecraft:geometry"][0]["description"];
        let tw = desc["texture_width"].as_u64().unwrap();
        let th = desc["texture_height"].as_u64().unwrap();
        assert_eq!(tw % 4, 0);
        assert_eq!(th % 4, 0);
        // Unused 512x512 texture must NOT bloat atlas!
        assert!(tw <= 128 && th <= 128, "Expected compact align4 atlas without unused 512x512, got {}x{}", tw, th);
    }
}
