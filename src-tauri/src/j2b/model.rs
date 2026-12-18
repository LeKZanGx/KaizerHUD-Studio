//! Java JSON model resolver:
//! - Walks full parent chains (depth 32, cycle-safe) with offline vanilla fallbacks
//! - Deep-merges `textures`, `display` slots, `gui_light`, `ambientocclusion`
//! - Resolves multi-hop `#var` texture references and overlay sprite aliases
//! - Computes accurate Minecraft default per-face UVs when omitted
//! - Detects handheld items across the full parent chain and parses `.png.mcmeta` animations

use crate::j2b::types::{
    normalize_ref, AnimationMeta, DiscoveredItem, DisplayMap, DisplayTransform, ElementRotation,
    ModelElement, ModelFace, ResolvedModel,
};
use crate::j2b::vfs::PackVfs;
use serde_json::Value;
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

pub fn resolve_item_model(
    vfs: &PackVfs,
    item: &DiscoveredItem,
    sprite_aliases: &HashMap<String, String>,
) -> Option<ResolvedModel> {
    let mut visited = HashSet::new();
    let mut merged = if !item.inline_textures.is_empty() && vfs.get_model_json(&item.model_ref).is_none()
    {
        // Synthetic model from Nexo / ItemsAdder / CraftEngine YAML
        let parent_ref = item
            .inline_parent
            .as_deref()
            .unwrap_or("minecraft:item/generated");
        let mut base = resolve_chain(vfs, parent_ref, 0, &mut visited).unwrap_or_default();
        for (k, v) in &item.inline_textures {
            base.textures.insert(k.clone(), v.clone());
        }
        base
    } else {
        resolve_chain(vfs, &item.model_ref, 0, &mut visited)?
    };

    if let Some(hint) = item.handheld_hint {
        merged.is_handheld = merged.is_handheld || hint;
    }

    // Resolve all texture variables & sprite aliases
    let resolved_tex_map = resolve_all_textures(&merged.textures, sprite_aliases);

    // Resolve element face textures
    let mut used_set: BTreeSet<String> = BTreeSet::new();
    let mut elements = Vec::with_capacity(merged.elements.len());
    for mut el in merged.elements {
        let mut resolved_faces = BTreeMap::new();
        for (fname, mut face) in el.faces {
            if let Some(tex) = resolve_tex_ref(&face.texture, &resolved_tex_map, sprite_aliases) {
                used_set.insert(tex.clone());
                face.texture = tex;
                resolved_faces.insert(fname, face);
            }
        }
        if !resolved_faces.is_empty() {
            el.faces = resolved_faces;
            elements.push(el);
        }
    }

    let is_2d = elements.is_empty();
    let primary_texture = if is_2d {
        let primary = resolved_tex_map
            .get("layer0")
            .or_else(|| resolved_tex_map.get("all"))
            .or_else(|| resolved_tex_map.values().next())
            .cloned();
        for v in resolved_tex_map.values() {
            used_set.insert(v.clone());
        }
        primary
    } else {
        None
    };

    if is_2d && primary_texture.is_none() {
        return None;
    }

    Some(ResolvedModel {
        model_ref: item.model_ref.clone(),
        textures: resolved_tex_map,
        elements,
        display: merged.display,
        is_2d,
        is_handheld: merged.is_handheld,
        gui_light: merged.gui_light.unwrap_or_else(|| {
            if is_2d {
                "front".into()
            } else {
                "side".into()
            }
        }),
        ambient_occlusion: merged.ambient_occlusion.unwrap_or(true),
        primary_texture,
        used_textures: used_set.into_iter().collect(),
        default_tint: item.default_tint,
    })
}

pub fn resolve_model_by_ref(
    vfs: &PackVfs,
    model_ref: &str,
    sprite_aliases: &HashMap<String, String>,
) -> Option<ResolvedModel> {
    let dummy = DiscoveredItem {
        key: model_ref.into(),
        bedrock_id: String::new(),
        source: "ref".into(),
        base_item: "minecraft:stone".into(),
        item_model: None,
        custom_model_data: None,
        damage: None,
        unbreakable: false,
        model_ref: normalize_ref(model_ref),
        predicates: Vec::new(),
        display_name: String::new(),
        kind: crate::j2b::types::ItemKind::Standard,
        state_tag: None,
        equipment_asset: None,
        protection_value: None,
        dyeable: false,
        default_tint: None,
        handheld_hint: None,
        inline_textures: BTreeMap::new(),
        inline_parent: None,
        is_chest_glider: false,
        gui_model_ref: None,
    };
    resolve_item_model(vfs, &dummy, sprite_aliases)
}

#[derive(Default)]
struct RawMerged {
    textures: BTreeMap<String, String>,
    elements: Vec<ModelElement>,
    display: DisplayMap,
    is_handheld: bool,
    gui_light: Option<String>,
    ambient_occlusion: Option<bool>,
}

fn resolve_chain(
    vfs: &PackVfs,
    model_ref: &str,
    depth: u8,
    visited: &mut HashSet<String>,
) -> Option<RawMerged> {
    if depth > 32 {
        return None;
    }
    let norm = normalize_ref(model_ref);
    if !visited.insert(norm.clone()) {
        return None;
    }

    let val = vfs.get_model_json(&norm)?;
    let mut acc = if let Some(parent_raw) = val.get("parent").and_then(|v| v.as_str()) {
        let parent_norm = normalize_ref(parent_raw);
        let mut parent_acc = resolve_chain(vfs, &parent_norm, depth + 1, visited).unwrap_or_default();
        if is_handheld_parent(&parent_norm) {
            parent_acc.is_handheld = true;
        }
        parent_acc
    } else {
        RawMerged::default()
    };

    if is_handheld_parent(&norm) {
        acc.is_handheld = true;
    }

    // Merge textures
    if let Some(tex_obj) = val.get("textures").and_then(|v| v.as_object()) {
        for (k, v) in tex_obj {
            let s = match v {
                Value::String(s) => Some(s.clone()),
                // MC 26.x texture object `{ "sprite": "...", "force_translucent": true }`
                Value::Object(o) => o.get("sprite").and_then(|x| x.as_str()).map(|x| x.to_string()),
                _ => None,
            };
            if let Some(val_str) = s {
                acc.textures.insert(k.clone(), val_str);
            }
        }
    }

    // Override elements if this model declares them
    if let Some(els) = val.get("elements").and_then(|v| v.as_array()) {
        acc.elements = els.iter().filter_map(parse_element).collect();
    }

    // Deep-merge display slots
    if let Some(disp) = val.get("display").and_then(|v| v.as_object()) {
        merge_display(&mut acc.display, disp);
    }

    if let Some(gl) = val.get("gui_light").and_then(|v| v.as_str()) {
        acc.gui_light = Some(gl.to_ascii_lowercase());
    }
    if let Some(ao) = val.get("ambientocclusion").and_then(|v| v.as_bool()) {
        acc.ambient_occlusion = Some(ao);
    }

    Some(acc)
}

fn is_handheld_parent(norm_ref: &str) -> bool {
    matches!(
        norm_ref,
        "minecraft:item/handheld"
            | "minecraft:item/handheld_rod"
            | "minecraft:item/handheld_mace"
    )
}

/// An element's `rotation`, in either Java model format:
/// - `{ "origin", "axis": "x", "angle": 22.5, "rescale" }` (classic)
/// - `{ "origin", "x": 22.5, "y": 0, "z": 0 }` (26.x, written by Nexo and newer Blockbench exports)
///
/// The newer format names the angle per axis with the same sign as `axis` + `angle`. Every pack
/// seen so far turns one axis per element; when several are non-zero the largest one is kept
/// (Bedrock cubes here carry one axis, see `geometry.rs`), which is close but not exact.
pub(crate) fn parse_element_rotation(r: &Value) -> Option<ElementRotation> {
    let origin = r.get("origin").and_then(parse_vec3).unwrap_or([8.0, 8.0, 8.0]);
    let rescale = r.get("rescale").and_then(|b| b.as_bool()).unwrap_or(false);
    let (axis, angle) = if r.get("axis").is_some() || r.get("angle").is_some() {
        let axis = r
            .get("axis")
            .and_then(|a| a.as_str())
            .and_then(|s| s.chars().next())
            .map(|c| c.to_ascii_lowercase())
            .unwrap_or('y');
        (axis, r.get("angle").and_then(|a| a.as_f64()).unwrap_or(0.0) as f32)
    } else {
        ['x', 'y', 'z']
            .into_iter()
            .map(|a| (a, r.get(a.to_string().as_str()).and_then(|n| n.as_f64()).unwrap_or(0.0) as f32))
            .max_by(|a, b| a.1.abs().total_cmp(&b.1.abs()))
            .unwrap_or(('y', 0.0))
    };
    if angle.abs() < 1e-4 {
        return None;
    }
    Some(ElementRotation { origin, axis, angle, rescale })
}

fn parse_element(v: &Value) -> Option<ModelElement> {
    let from = parse_vec3(v.get("from")?)?;
    let to = parse_vec3(v.get("to")?)?;
    let rotation = v.get("rotation").and_then(parse_element_rotation);
    let shade = v.get("shade").and_then(|b| b.as_bool()).unwrap_or(true);
    let light_emission = v
        .get("light_emission")
        .and_then(|n| n.as_u64())
        .unwrap_or(0)
        .min(15) as u8;

    let mut faces = BTreeMap::new();
    if let Some(fobj) = v.get("faces").and_then(|f| f.as_object()) {
        for (fname, fval) in fobj {
            let Some(tex) = fval.get("texture").and_then(|t| t.as_str()) else {
                continue;
            };
            let uv = fval
                .get("uv")
                .and_then(parse_vec4)
                .unwrap_or_else(|| default_mc_uv(fname, from, to));
            let rot = fval
                .get("rotation")
                .and_then(|r| r.as_i64())
                .unwrap_or(0) as i32;
            let tintindex = fval
                .get("tintindex")
                .and_then(|t| t.as_i64())
                .map(|t| t as i32);
            faces.insert(
                fname.to_ascii_lowercase(),
                ModelFace {
                    uv,
                    texture: tex.to_string(),
                    rotation: rot.rem_euclid(360),
                    tintindex,
                },
            );
        }
    }

    let sub_transform = v.get("_kaizer_sub_transform").and_then(|st| {
        let obj = st.as_object()?;
        let t = DisplayTransform {
            rotation: obj.get("rotation").and_then(parse_vec3).unwrap_or([0.0, 0.0, 0.0]),
            translation: obj
                .get("translation")
                .and_then(parse_vec3)
                .unwrap_or([0.0, 0.0, 0.0]),
            scale: obj.get("scale").and_then(parse_vec3).unwrap_or([1.0, 1.0, 1.0]),
        };
        if t.is_identity() {
            None
        } else {
            Some(t)
        }
    });

    Some(ModelElement {
        from,
        to,
        rotation,
        shade,
        light_emission,
        faces,
        sub_transform,
    })
}

/// Exact Minecraft automatic UV projection when a face omits `uv`.
pub fn default_mc_uv(face: &str, from: [f32; 3], to: [f32; 3]) -> [f32; 4] {
    let x1 = from[0].min(to[0]);
    let x2 = from[0].max(to[0]);
    let y1 = from[1].min(to[1]);
    let y2 = from[1].max(to[1]);
    let z1 = from[2].min(to[2]);
    let z2 = from[2].max(to[2]);
    match face {
        "north" => [16.0 - x2, 16.0 - y2, 16.0 - x1, 16.0 - y1],
        "south" => [x1, 16.0 - y2, x2, 16.0 - y1],
        "west" => [z1, 16.0 - y2, z2, 16.0 - y1],
        "east" => [16.0 - z2, 16.0 - y2, 16.0 - z1, 16.0 - y1],
        "up" => [x1, z1, x2, z2],
        "down" => [x1, 16.0 - z2, x2, 16.0 - z1],
        _ => [0.0, 0.0, 16.0, 16.0],
    }
}

fn merge_display(dst: &mut DisplayMap, src: &serde_json::Map<String, Value>) {
    let parse = |key: &str| -> Option<DisplayTransform> {
        let obj = src.get(key)?.as_object()?;
        Some(DisplayTransform {
            rotation: obj.get("rotation").and_then(parse_vec3).unwrap_or([0.0, 0.0, 0.0]),
            translation: obj
                .get("translation")
                .and_then(parse_vec3)
                .unwrap_or([0.0, 0.0, 0.0]),
            scale: obj.get("scale").and_then(parse_vec3).unwrap_or([1.0, 1.0, 1.0]),
        })
    };
    if let Some(t) = parse("thirdperson_righthand") {
        dst.thirdperson_righthand = Some(t);
    }
    if let Some(t) = parse("thirdperson_lefthand") {
        dst.thirdperson_lefthand = Some(t);
    }
    if let Some(t) = parse("firstperson_righthand") {
        dst.firstperson_righthand = Some(t);
    }
    if let Some(t) = parse("firstperson_lefthand") {
        dst.firstperson_lefthand = Some(t);
    }
    if let Some(t) = parse("head") {
        dst.head = Some(t);
    }
    if let Some(t) = parse("gui") {
        dst.gui = Some(t);
    }
    if let Some(t) = parse("ground") {
        dst.ground = Some(t);
    }
    if let Some(t) = parse("fixed") {
        dst.fixed = Some(t);
    }
}

fn parse_vec3(v: &Value) -> Option<[f32; 3]> {
    let arr = v.as_array()?;
    if arr.len() < 3 {
        return None;
    }
    Some([
        arr[0].as_f64()? as f32,
        arr[1].as_f64()? as f32,
        arr[2].as_f64()? as f32,
    ])
}

fn parse_vec4(v: &Value) -> Option<[f32; 4]> {
    let arr = v.as_array()?;
    if arr.len() < 4 {
        return None;
    }
    Some([
        arr[0].as_f64()? as f32,
        arr[1].as_f64()? as f32,
        arr[2].as_f64()? as f32,
        arr[3].as_f64()? as f32,
    ])
}

fn resolve_all_textures(
    raw: &BTreeMap<String, String>,
    sprite_aliases: &HashMap<String, String>,
) -> BTreeMap<String, String> {
    let mut out = BTreeMap::new();
    for k in raw.keys() {
        let mut cur = format!("#{}", k);
        let mut hops = 0;
        while let Some(var) = cur.strip_prefix('#') {
            if hops > 12 {
                break;
            }
            hops += 1;
            if let Some(next) = raw.get(var) {
                cur = next.clone();
            } else {
                break;
            }
        }
        if !cur.starts_with('#') {
            let norm = normalize_ref(&cur);
            let mapped = sprite_aliases
                .get(&norm)
                .or_else(|| sprite_aliases.get(&cur))
                .cloned()
                .unwrap_or(norm);
            out.insert(k.clone(), mapped);
        }
    }
    out
}

fn resolve_tex_ref(
    raw: &str,
    resolved: &BTreeMap<String, String>,
    sprite_aliases: &HashMap<String, String>,
) -> Option<String> {
    if let Some(var) = raw.strip_prefix('#') {
        resolved.get(var).cloned()
    } else {
        let norm = normalize_ref(raw);
        Some(
            sprite_aliases
                .get(&norm)
                .or_else(|| sprite_aliases.get(raw))
                .cloned()
                .unwrap_or(norm),
        )
    }
}

/// Parse `.png.mcmeta` animation definition (respecting `frametime`, custom `frames`, and `width`/`height`).
pub fn parse_animation_meta(vfs: &PackVfs, tex_ref: &str, img_w: u32, img_h: u32) -> Option<AnimationMeta> {
    let val = vfs.get_texture_mcmeta(tex_ref)?;
    let anim = val.get("animation")?.as_object()?;
    let frametime = anim
        .get("frametime")
        .and_then(|v| v.as_u64())
        .unwrap_or(1)
        .max(1) as u32;
    let interpolate = anim
        .get("interpolate")
        .and_then(|v| v.as_bool())
        .unwrap_or(false);
    let fw = anim.get("width").and_then(|v| v.as_u64()).map(|n| n as u32);
    let fh = anim.get("height").and_then(|v| v.as_u64()).map(|n| n as u32);

    let frame_h = fh.unwrap_or(img_w).max(1);
    let natural_count = (img_h / frame_h).max(1);
    if natural_count <= 1 && anim.get("frames").is_none() {
        return None;
    }

    let mut frame_ticks = Vec::new();
    if let Some(frames) = anim.get("frames").and_then(|v| v.as_array()) {
        for f in frames {
            if let Some(idx) = f.as_u64() {
                frame_ticks.push(((idx as u32) % natural_count, frametime));
            } else if let Some(obj) = f.as_object() {
                let idx = obj.get("index").and_then(|v| v.as_u64()).unwrap_or(0) as u32;
                let time = obj
                    .get("time")
                    .and_then(|v| v.as_u64())
                    .unwrap_or(frametime as u64)
                    .max(1) as u32;
                frame_ticks.push((idx % natural_count, time));
            }
        }
    }
    if frame_ticks.is_empty() {
        for i in 0..natural_count {
            frame_ticks.push((i, frametime));
        }
    }

    Some(AnimationMeta {
        frametime,
        interpolate,
        frame_ticks,
        frame_width: fw,
        frame_height: fh,
    })
}
