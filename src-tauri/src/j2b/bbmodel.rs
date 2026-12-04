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
use image::ImageFormat;
use indexmap::IndexMap;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::collections::HashSet;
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

/// Collect Bedrock entity entries from in-memory + disk `.bbmodel` sources for direct inclusion in J2B `.mcpack`.
pub fn collect_bbmodel_bedrock_entries(
    in_memory: &[(String, Vec<u8>)],
    extra_paths: &[String],
    opts: &BbModelOptions,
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
    let mut count = 0usize;
    for (name_hint, raw) in sources {
        let stem = Path::new(&name_hint)
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or(&name_hint);
        if let Ok(res) = sanitize_bbmodel_bytes(&raw, stem, opts) {
            for (k, v) in res.bedrock_entries {
                out.insert(k, v);
            }
            count += 1;
        }
    }
    (out, count)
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
