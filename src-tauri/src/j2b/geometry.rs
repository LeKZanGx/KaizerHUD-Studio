//! Bedrock `format_version: "1.21.0"` geometry compiler.
//! - Native pixel-space UV mapping (`texture_width = sheet.width`, `texture_height = sheet.height`)
//!   paired with 2px edge-extruded sprite gutters (eliminates fp16 UV drift & edge bleed seams!)
//! - Exact Bedrock 1.21.0 per-cube `pivot` + `rotation` (`[-x, +y, +z]`), no redundant rotation bones
//! - Proper Java `rescale: true` compensation, per-face `uv_rotation` (0/90/180/270), and `up`/`down` UV flip
//! - Real bounding-box computation (`visible_bounds_width/height/offset`)
//! - Per-face animated sub-geometry extraction (`.anim_<idx>`) and 2D flat quad geometry

use crate::j2b::atlas::{AnimatedStrip, AtlasRect, ModelTextureSheet};
use crate::j2b::types::{DisplayTransform, ModelElement, ResolvedModel};
use serde_json::{json, Map, Value};
use std::collections::BTreeMap;

pub struct BuiltGeometry {
    pub identifier: String,
    pub json: Value,
}

/// Compile a 3D Java `ResolvedModel` into a single Bedrock `1.21.0` geometry.
/// All static + animated faces remain on ONE single `geometry.default` + 1 render controller
/// so Bedrock animates every part together on hand/offhand/wing/head slots.
pub fn build_3d_geometry(
    namespace: &str,
    geo_key: &str,
    model: &ResolvedModel,
    sheet: Option<&ModelTextureSheet>,
    _animated_strips: &BTreeMap<String, AnimatedStrip>,
) -> BuiltGeometry {
    let identifier = format!("geometry.{}.{}", namespace, geo_key);

    let (tex_w, tex_h) = sheet.map(|s| (s.width, s.height)).unwrap_or((16, 16));

    let main_json = build_geometry_json(
        &identifier,
        &model.elements,
        tex_w,
        tex_h,
        |tex_ref, face_uv| {
            let rect = sheet.and_then(|s| s.sprites.get(tex_ref));
            map_uv_to_sheet(face_uv, rect)
        },
        |_| true,
    );

    BuiltGeometry {
        identifier,
        json: main_json,
    }
}

/// Scale and shift every cube's `origin`, `size`, and optional `pivot` around `[0, 8, 0]` by `scale`,
/// then translate by `delta` (all in Bedrock pixel units).
fn transform_compiled_cubes(cubes: &mut [Value], scale: [f64; 3], delta: [f64; 3]) {
    const CENTER: [f64; 3] = [0.0, 8.0, 0.0];
    for cube in cubes.iter_mut() {
        let Some(obj) = cube.as_object_mut() else { continue };
        let scaled_size = if let Some(sarr) = obj.get("size").and_then(|v| v.as_array()) {
            if sarr.len() == 3 {
                Some([
                    sarr[0].as_f64().unwrap_or(0.0) * scale[0],
                    sarr[1].as_f64().unwrap_or(0.0) * scale[1],
                    sarr[2].as_f64().unwrap_or(0.0) * scale[2],
                ])
            } else {
                None
            }
        } else {
            None
        };
        if let Some(arr) = obj.get_mut("origin").and_then(|v| v.as_array_mut()) {
            if arr.len() == 3 {
                for i in 0..3 {
                    if let Some(n) = arr[i].as_f64() {
                        let v = (n - CENTER[i]) * scale[i] + CENTER[i] + delta[i];
                        arr[i] = json!(round4(v as f32));
                    }
                }
            }
        }
        if let Some(ss) = scaled_size {
            obj.insert(
                "size".into(),
                json!([round4(ss[0] as f32), round4(ss[1] as f32), round4(ss[2] as f32)]),
            );
        }
        if let Some(arr) = obj.get_mut("pivot").and_then(|v| v.as_array_mut()) {
            if arr.len() == 3 {
                for i in 0..3 {
                    if let Some(n) = arr[i].as_f64() {
                        let v = (n - CENTER[i]) * scale[i] + CENTER[i] + delta[i];
                        arr[i] = json!(round4(v as f32));
                    }
                }
            }
        }
    }
}

/// Compile a 3D Java `ResolvedModel` as a chest-worn Bedrock Elytra geometry bound to the player's
/// `body` bone.
///
/// When the model authors a back-mounted `display.head` transform (standard for 3D wings packs like
/// CraftEngine / ItemsAdder / Nexo where `head.translation[2] > 2.0`), converts Java's exact
/// head-item space (`0.625` head scale centered at `[0, 28, 0]`) directly onto `body` so the 3D
/// wings sit at the exact artist-intended height, depth, and scale behind the player's back.
/// Otherwise places the model cleanly behind the torso at `[0, 18, max(2.5, 2.0 - min_z)]`.
pub fn build_3d_elytra_geometry(
    namespace: &str,
    geo_key: &str,
    model: &ResolvedModel,
    sheet: Option<&ModelTextureSheet>,
) -> BuiltGeometry {
    let identifier = format!("geometry.{}.{}", namespace, geo_key);
    let (tex_w, tex_h) = sheet.map(|s| (s.width, s.height)).unwrap_or((16, 16));
    let mut compiled = compile_cubes(
        &model.elements,
        |tex_ref, face_uv| {
            let rect = sheet.and_then(|s| s.sprites.get(tex_ref));
            map_uv_to_sheet(face_uv, rect)
        },
        |_| true,
    );

    // Derive back-mount scale, shift, and optional rotation from `display.head` if back-mounted,
    // otherwise auto-position behind the torso (`z >= +2.0`) so wings never clip into the chest.
    let (scale, back_delta, head_rot) = if let Some(ht) = model.display.head.as_ref() {
        if ht.translation[2] > 2.0 {
            const HEAD_BASE: f64 = 0.625;
            let sx = (ht.scale[0] as f64 * HEAD_BASE).clamp(0.1, 4.0);
            let sy = (ht.scale[1] as f64 * HEAD_BASE).clamp(0.1, 4.0);
            let sz = (ht.scale[2] as f64 * HEAD_BASE).clamp(0.1, 4.0);
            // Java head item center is `[0, 28, 0]`, whereas our compiled model center is `[0, 8, 0]`
            let dx = -(ht.translation[0] as f64) * HEAD_BASE;
            let dy = 20.0 + (ht.translation[1] as f64) * HEAD_BASE;
            let dz = (ht.translation[2] as f64) * HEAD_BASE;
            let rot = [-ht.rotation[0] as f64, -ht.rotation[1] as f64, ht.rotation[2] as f64];
            ([sx, sy, sz], [dx, dy, dz], rot)
        } else {
            ([1.0, 1.0, 1.0], [0.0, 10.0, 2.5], [0.0, 0.0, 0.0])
        }
    } else {
        let min_z = model
            .elements
            .iter()
            .map(|e| e.from[2].min(e.to[2]) as f64 - 8.0)
            .fold(f64::INFINITY, f64::min);
        let dz = if min_z.is_finite() {
            (2.0 - min_z).clamp(2.5, 10.0)
        } else {
            2.5
        };
        ([1.0, 1.0, 1.0], [0.0, 10.0, dz], [0.0, 0.0, 0.0])
    };

    transform_compiled_cubes(&mut compiled.base_cubes, scale, back_delta);

    let ew_pivot = [
        round4(back_delta[0] as f32),
        round4((8.0 + back_delta[1]) as f32),
        round4(back_delta[2] as f32),
    ];

    let mut bone_ew = Map::new();
    bone_ew.insert("name".into(), json!("kz_ew"));
    bone_ew.insert("parent".into(), json!("body"));
    bone_ew.insert("pivot".into(), json!(ew_pivot));
    if head_rot[0].abs() > 1e-4 || head_rot[1].abs() > 1e-4 || head_rot[2].abs() > 1e-4 {
        bone_ew.insert(
            "rotation".into(),
            json!([
                round4(head_rot[0] as f32),
                round4(head_rot[1] as f32),
                round4(head_rot[2] as f32)
            ]),
        );
    }
    if !compiled.base_cubes.is_empty() {
        bone_ew.insert("cubes".into(), Value::Array(compiled.base_cubes));
    }

    // Armor/Elytra attachable geometries auto-bind bones named `body` directly to the player's
    // torso without a `binding` field (unquoted `"binding": "body"` is invalid Molang in 1.21.0!).
    let mut bones = vec![
        json!({
            "name": "body",
            "pivot": [0.0, 24.0, 0.0]
        }),
        Value::Object(bone_ew),
    ];

    for (gidx, mut group) in compiled.sub_groups.into_iter().enumerate() {
        if group.cubes.is_empty() {
            continue;
        }
        transform_compiled_cubes(&mut group.cubes, scale, back_delta);
        let sub_pivot = [
            round4((group.shift[0] as f64 * scale[0] + back_delta[0]) as f32),
            round4((8.0 + group.shift[1] as f64 * scale[1] + back_delta[1]) as f32),
            round4((group.shift[2] as f64 * scale[2] + back_delta[2]) as f32),
        ];
        let mut axes: Vec<(&str, [f64; 3])> = Vec::with_capacity(3);
        if group.java_rot[0].abs() > 1e-4 {
            axes.push(("x", [round4(-group.java_rot[0]), 0.0, 0.0]));
        }
        if group.java_rot[1].abs() > 1e-4 {
            axes.push(("y", [0.0, round4(-group.java_rot[1]), 0.0]));
        }
        if group.java_rot[2].abs() > 1e-4 {
            axes.push(("z", [0.0, 0.0, round4(group.java_rot[2])]));
        }
        let mut parent_name = "kz_ew".to_string();
        let last_idx = axes.len().saturating_sub(1);
        for (ai, (suffix, rot_vec)) in axes.into_iter().enumerate() {
            let bname = format!("kz_ews{}_{}", gidx, suffix);
            let mut bobj = Map::new();
            bobj.insert("name".into(), json!(bname));
            bobj.insert("parent".into(), json!(parent_name));
            bobj.insert("pivot".into(), json!(sub_pivot));
            bobj.insert("rotation".into(), json!(rot_vec));
            if ai == last_idx {
                bobj.insert("cubes".into(), Value::Array(group.cubes.clone()));
            }
            bones.push(Value::Object(bobj));
            parent_name = bname;
        }
    }

    let max_scale = scale[0].max(scale[1]).max(scale[2]);
    let bounds_offset = [
        round4((compiled.bounds.offset[0] + back_delta[0] / 16.0) as f32),
        round4((compiled.bounds.offset[1] + back_delta[1] / 16.0) as f32),
        round4((compiled.bounds.offset[2] + back_delta[2] / 16.0) as f32),
    ];

    let geo_json = json!({
        "format_version": "1.21.0",
        "minecraft:geometry": [{
            "description": {
                "identifier": identifier,
                "texture_width": tex_w,
                "texture_height": tex_h,
                "visible_bounds_width": (compiled.bounds.width * max_scale).max(4.0),
                "visible_bounds_height": (compiled.bounds.height * max_scale).max(4.0),
                "visible_bounds_offset": bounds_offset
            },
            "bones": Value::Array(bones)
        }]
    });

    BuiltGeometry {
        identifier,
        json: geo_json,
    }
}

/// Compile a flat 2D item (used when a 2D item needs an attachable, e.g. animated 2D items or custom bows/shields).
#[allow(dead_code)]
pub fn build_2d_flat_geometry(namespace: &str, geo_key: &str) -> Value {
    build_2d_flat_geometry_sized(namespace, geo_key, 16, 16)
}

/// Compile a flat 2D `texture_meshes` geometry scaled to match `16x16` world units regardless of
/// whether the animated 2D sprite is `16x16`, `32x32`, or `64x64` per frame.
pub fn build_2d_flat_geometry_sized(namespace: &str, geo_key: &str, tex_w: u32, tex_h: u32) -> Value {
    let identifier = format!("geometry.{}.{}", namespace, geo_key);
    let tw = tex_w.max(1);
    let th = tex_h.max(1);
    let mut mesh = json!({
        "texture": "default",
        "position": [0.0, 8.0, 0.0],
        "rotation": [90.0, 0.0, -180.0],
        "local_pivot": [tw as f64 * 0.5, 0.5, th as f64 * 0.5]
    });
    if tw != 16 || th != 16 {
        if let Some(obj) = mesh.as_object_mut() {
            obj.insert(
                "scale".into(),
                json!([16.0 / (tw as f64), 1.0, 16.0 / (th as f64)]),
            );
        }
    }
    json!({
        "format_version": "1.21.0",
        "minecraft:geometry": [{
            "description": {
                "identifier": identifier,
                "texture_width": tw,
                "texture_height": th,
                "visible_bounds_width": 4.0,
                "visible_bounds_height": 4.5,
                "visible_bounds_offset": [0.0, 0.75, 0.0]
            },
            "bones": [
                {
                    "name": "kz_root",
                    "binding": "c.item_slot == 'head' ? 'head' : q.item_slot_to_bone_name(c.item_slot)",
                    "pivot": [0.0, 8.0, 0.0]
                },
                {
                    "name": "kz_x",
                    "parent": "kz_root",
                    "pivot": [0.0, 8.0, 0.0]
                },
                {
                    "name": "kz_y",
                    "parent": "kz_x",
                    "pivot": [0.0, 8.0, 0.0]
                },
                {
                    "name": "kz_z",
                    "parent": "kz_y",
                    "pivot": [0.0, 8.0, 0.0],
                    "texture_meshes": [mesh]
                }
            ]
        }]
    })
}

fn build_geometry_json<F, P>(
    identifier: &str,
    elements: &[ModelElement],
    tex_w: u32,
    tex_h: u32,
    uv_mapper: F,
    face_filter: P,
) -> Value
where
    F: Fn(&str, [f32; 4]) -> [f32; 4],
    P: Fn(&str) -> bool,
{
    let compiled = compile_cubes(elements, uv_mapper, face_filter);

    // 4-bone display-transform hierarchy pivoting around Java's exact block center `[8, 8, 8]` -> Bedrock `[0, 8, 0]`:
    // `kz_root` (slot binding + hand/head base pose) -> `kz_x` (translation, X-rot, scale) -> `kz_y` (Y-rot) -> `kz_z` (Z-rot + base cubes).
    // Any composite sub-models with distinct 3-axis `display.head` / `thirdperson_righthand` rotations get
    // nested single-axis child bones under `kz_z` (`kz_s{g}_x -> kz_s{g}_y -> kz_s{g}_z`) so Bedrock applies
    // the exact conjugated Java `ItemTransform.apply()` order `Rx_B(-rx) * Ry_B(-ry) * Rz_B(+rz)`.
    let mut bone_z = Map::new();
    bone_z.insert("name".into(), json!("kz_z"));
    bone_z.insert("parent".into(), json!("kz_y"));
    bone_z.insert("pivot".into(), json!([0.0, 8.0, 0.0]));
    if !compiled.base_cubes.is_empty() {
        bone_z.insert("cubes".into(), Value::Array(compiled.base_cubes));
    }

    let mut bones = vec![
        json!({
            "name": "kz_root",
            "binding": "c.item_slot == 'head' ? 'head' : q.item_slot_to_bone_name(c.item_slot)",
            "pivot": [0.0, 8.0, 0.0]
        }),
        json!({
            "name": "kz_x",
            "parent": "kz_root",
            "pivot": [0.0, 8.0, 0.0]
        }),
        json!({
            "name": "kz_y",
            "parent": "kz_x",
            "pivot": [0.0, 8.0, 0.0]
        }),
        Value::Object(bone_z),
    ];

    for (gidx, group) in compiled.sub_groups.into_iter().enumerate() {
        if group.cubes.is_empty() {
            continue;
        }
        let sub_pivot = [
            round4(group.shift[0]),
            round4(8.0 + group.shift[1]),
            round4(group.shift[2]),
        ];
        // Conjugated Java -> Bedrock single-axis angles: bx = -rx, by = -ry, bz = +rz
        let mut axes: Vec<(&str, [f64; 3])> = Vec::with_capacity(3);
        if group.java_rot[0].abs() > 1e-4 {
            axes.push(("x", [round4(-group.java_rot[0]), 0.0, 0.0]));
        }
        if group.java_rot[1].abs() > 1e-4 {
            axes.push(("y", [0.0, round4(-group.java_rot[1]), 0.0]));
        }
        if group.java_rot[2].abs() > 1e-4 {
            axes.push(("z", [0.0, 0.0, round4(group.java_rot[2])]));
        }

        let mut parent_name = "kz_z".to_string();
        let last_idx = axes.len().saturating_sub(1);
        for (ai, (suffix, rot_vec)) in axes.into_iter().enumerate() {
            let bname = format!("kz_s{}_{}", gidx, suffix);
            let mut bobj = Map::new();
            bobj.insert("name".into(), json!(bname));
            bobj.insert("parent".into(), json!(parent_name));
            bobj.insert("pivot".into(), json!(sub_pivot));
            bobj.insert("rotation".into(), json!(rot_vec));
            if ai == last_idx {
                bobj.insert("cubes".into(), Value::Array(group.cubes.clone()));
            }
            bones.push(Value::Object(bobj));
            parent_name = bname;
        }
    }

    json!({
        "format_version": "1.21.0",
        "minecraft:geometry": [{
            "description": {
                "identifier": identifier,
                "texture_width": tex_w,
                "texture_height": tex_h,
                "visible_bounds_width": compiled.bounds.width,
                "visible_bounds_height": compiled.bounds.height,
                "visible_bounds_offset": compiled.bounds.offset
            },
            "bones": Value::Array(bones)
        }]
    })
}

struct Bounds {
    width: f64,
    height: f64,
    offset: [f64; 3],
}

struct SubTransformGroup {
    key: [i64; 6],
    java_rot: [f32; 3],
    shift: [f32; 3],
    cubes: Vec<Value>,
}

struct CompiledCubes {
    base_cubes: Vec<Value>,
    sub_groups: Vec<SubTransformGroup>,
    bounds: Bounds,
}

fn quantize_sub_rot_shift(st: &DisplayTransform) -> [i64; 6] {
    [
        (st.rotation[0] as f64 * 10000.0).round() as i64,
        (st.rotation[1] as f64 * 10000.0).round() as i64,
        (st.rotation[2] as f64 * 10000.0).round() as i64,
        (st.translation[0] as f64 * 10000.0).round() as i64,
        (st.translation[1] as f64 * 10000.0).round() as i64,
        (st.translation[2] as f64 * 10000.0).round() as i64,
    ]
}

fn rot_bed_x(p: [f32; 3], piv: [f32; 3], deg: f32) -> [f32; 3] {
    let r = deg.to_radians();
    let (s, c) = r.sin_cos();
    let dy = p[1] - piv[1];
    let dz = p[2] - piv[2];
    [p[0], piv[1] + dy * c + dz * s, piv[2] - dy * s + dz * c]
}

fn rot_bed_y(p: [f32; 3], piv: [f32; 3], deg: f32) -> [f32; 3] {
    let r = deg.to_radians();
    let (s, c) = r.sin_cos();
    let dx = p[0] - piv[0];
    let dz = p[2] - piv[2];
    [piv[0] + dx * c + dz * s, p[1], piv[2] - dx * s + dz * c]
}

fn rot_bed_z(p: [f32; 3], piv: [f32; 3], deg: f32) -> [f32; 3] {
    let r = deg.to_radians();
    let (s, c) = r.sin_cos();
    let dx = p[0] - piv[0];
    let dy = p[1] - piv[1];
    [piv[0] + dx * c + dy * s, piv[1] - dx * s + dy * c, p[2]]
}

fn compile_cubes<F, P>(
    elements: &[ModelElement],
    uv_mapper: F,
    face_filter: P,
) -> CompiledCubes
where
    F: Fn(&str, [f32; 4]) -> [f32; 4],
    P: Fn(&str) -> bool,
{
    let mut base_cubes = Vec::with_capacity(elements.len());
    let mut sub_groups: Vec<SubTransformGroup> = Vec::new();
    let mut min_v = [f32::INFINITY; 3];
    let mut max_v = [f32::NEG_INFINITY; 3];

    // Java Blockbench outline/hologram shells invert cube `from > to` on an odd number of axes
    // (strictly negative signed volume -> inward-facing normals) so Java backface culling renders only
    // the rear rim behind the real model. Bedrock `cubes` always render outward-facing, so converting
    // an inverted-normal shell turns it into an opaque solid box covering the inner model (e.g.
    // CraftEngine `globe_earth`). Skip negative-volume inverted cubes when normal cubes are present.
    let is_inverted_shell = |el: &ModelElement| -> bool {
        let dx = el.to[0] - el.from[0];
        let dy = el.to[1] - el.from[1];
        let dz = el.to[2] - el.from[2];
        (dx * dy * dz) < -1e-6
    };
    let has_positive_cube = elements.iter().any(|el| !is_inverted_shell(el));

    for el in elements {
        if has_positive_cube && is_inverted_shell(el) {
            continue;
        }
        // Normalize from/to so size is always non-negative
        let mut x1 = el.from[0].min(el.to[0]);
        let mut y1 = el.from[1].min(el.to[1]);
        let mut z1 = el.from[2].min(el.to[2]);
        let mut x2 = el.from[0].max(el.to[0]);
        let mut y2 = el.from[1].max(el.to[1]);
        let mut z2 = el.from[2].max(el.to[2]);

        // Apply Java `rescale: true` compensation around rotation origin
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

        // If this element belongs to a composite sub-model with a per-part `display` transform,
        // apply its `scale` around Java block center `[8, 8, 8]` FIRST (Java `ItemTransform.apply()`
        // evaluates `T * Rx * Ry * Rz * S * v`), then apply post-rotation shift `[-tx, +ty, +tz]`
        // jointly to the cube origin and sub-bone pivot `[0, 8, 0] + shift`.
        let sub_tf = el.sub_transform.as_ref().filter(|t| !t.is_identity());
        let mut rot_origin_j = el.rotation.as_ref().map(|r| r.origin);
        let sub_shift = if let Some(st) = sub_tf {
            let sx = st.scale[0];
            let sy = st.scale[1];
            let sz = st.scale[2];
            if (sx - 1.0).abs() > 1e-4 || (sy - 1.0).abs() > 1e-4 || (sz - 1.0).abs() > 1e-4 {
                let nx1 = (x1 - 8.0) * sx + 8.0;
                let nx2 = (x2 - 8.0) * sx + 8.0;
                let ny1 = (y1 - 8.0) * sy + 8.0;
                let ny2 = (y2 - 8.0) * sy + 8.0;
                let nz1 = (z1 - 8.0) * sz + 8.0;
                let nz2 = (z2 - 8.0) * sz + 8.0;
                x1 = nx1.min(nx2);
                x2 = nx1.max(nx2);
                y1 = ny1.min(ny2);
                y2 = ny1.max(ny2);
                z1 = nz1.min(nz2);
                z2 = nz1.max(nz2);
                if let Some(ref mut ro) = rot_origin_j {
                    ro[0] = (ro[0] - 8.0) * sx + 8.0;
                    ro[1] = (ro[1] - 8.0) * sy + 8.0;
                    ro[2] = (ro[2] - 8.0) * sz + 8.0;
                }
            }
            [-st.translation[0], st.translation[1], st.translation[2]]
        } else {
            [0.0, 0.0, 0.0]
        };

        // Java -> Bedrock coordinate conversion:
        // Bedrock X is inverted around 8 (`-(x2 - 8)`), Y is unchanged, Z is shifted by -8.
        let origin = [
            -x2 + 8.0 + sub_shift[0],
            y1 + sub_shift[1],
            z1 - 8.0 + sub_shift[2],
        ];
        let size = [x2 - x1, y2 - y1, z2 - z1];

        let mut uv_map = Map::new();
        for (fname, face) in &el.faces {
            if !face_filter(&face.texture) {
                continue;
            }
            let mapped = uv_mapper(&face.texture, face.uv);
            // Bedrock flips up & down face UVs relative to Java
            let (u, v, uw, vh) = if fname == "up" || fname == "down" {
                (mapped[2], mapped[3], mapped[0] - mapped[2], mapped[1] - mapped[3])
            } else {
                (mapped[0], mapped[1], mapped[2] - mapped[0], mapped[3] - mapped[1])
            };
            let mut face_obj = Map::new();
            face_obj.insert("uv".into(), json!([round4(u), round4(v)]));
            face_obj.insert("uv_size".into(), json!([round4(uw), round4(vh)]));
            if face.rotation != 0 {
                face_obj.insert("uv_rotation".into(), json!(face.rotation));
            }
            uv_map.insert(fname.clone(), Value::Object(face_obj));
        }

        if uv_map.is_empty() {
            continue;
        }

        let mut cube = Map::new();
        cube.insert(
            "origin".into(),
            json!([round4(origin[0]), round4(origin[1]), round4(origin[2])]),
        );
        cube.insert(
            "size".into(),
            json!([round4(size[0]), round4(size[1]), round4(size[2])]),
        );
        // Native Bedrock 1.21.0 per-cube `pivot` & `rotation` (`[-x, -y, +z]` to match Bedrock's inverted X axis)
        let cube_rot_info = if let Some(ref rot) = el.rotation {
            let bed_rot = match rot.axis {
                'x' => [-rot.angle, 0.0, 0.0],
                'y' => [0.0, -rot.angle, 0.0],
                'z' => [0.0, 0.0, rot.angle],
                _ => [0.0, 0.0, 0.0],
            };
            let ro = rot_origin_j.unwrap_or(rot.origin);
            let bed_piv = [
                -ro[0] + 8.0 + sub_shift[0],
                ro[1] + sub_shift[1],
                ro[2] - 8.0 + sub_shift[2],
            ];
            cube.insert(
                "pivot".into(),
                json!([round4(bed_piv[0]), round4(bed_piv[1]), round4(bed_piv[2])]),
            );
            cube.insert(
                "rotation".into(),
                json!([round4(bed_rot[0]), round4(bed_rot[1]), round4(bed_rot[2])]),
            );
            Some((rot.axis, bed_rot, bed_piv))
        } else {
            None
        };
        cube.insert("uv".into(), Value::Object(uv_map));

        // Update visible bounds using all 8 corners after element rotation + sub-transform rotation
        let sub_has_rot = sub_tf
            .map(|st| st.rotation.iter().any(|a| a.abs() > 1e-4))
            .unwrap_or(false);
        let sub_piv_f = [sub_shift[0], 8.0 + sub_shift[1], sub_shift[2]];
        for dx in [0.0_f32, size[0]] {
            for dy in [0.0_f32, size[1]] {
                for dz in [0.0_f32, size[2]] {
                    let mut p = [origin[0] + dx, origin[1] + dy, origin[2] + dz];
                    if let Some((axis, bed_rot, bed_piv)) = cube_rot_info {
                        p = match axis {
                            'x' => rot_bed_x(p, bed_piv, bed_rot[0]),
                            'y' => rot_bed_y(p, bed_piv, bed_rot[1]),
                            'z' => rot_bed_z(p, bed_piv, bed_rot[2]),
                            _ => p,
                        };
                    }
                    if let Some(st) = sub_tf.filter(|_| sub_has_rot) {
                        if st.rotation[2].abs() > 1e-4 {
                            p = rot_bed_z(p, sub_piv_f, st.rotation[2]);
                        }
                        if st.rotation[1].abs() > 1e-4 {
                            p = rot_bed_y(p, sub_piv_f, -st.rotation[1]);
                        }
                        if st.rotation[0].abs() > 1e-4 {
                            p = rot_bed_x(p, sub_piv_f, -st.rotation[0]);
                        }
                    }
                    for axis in 0..3 {
                        min_v[axis] = min_v[axis].min(p[axis]);
                        max_v[axis] = max_v[axis].max(p[axis]);
                    }
                }
            }
        }

        let cube_val = Value::Object(cube);
        if let Some(st) = sub_tf.filter(|_| sub_has_rot) {
            let key = quantize_sub_rot_shift(st);
            if let Some(grp) = sub_groups.iter_mut().find(|g| g.key == key) {
                grp.cubes.push(cube_val);
            } else {
                sub_groups.push(SubTransformGroup {
                    key,
                    java_rot: st.rotation,
                    shift: sub_shift,
                    cubes: vec![cube_val],
                });
            }
        } else {
            base_cubes.push(cube_val);
        }
    }

    let bounds = if min_v[0].is_finite() {
        let wx = ((max_v[0] - min_v[0]) / 16.0).max(1.0);
        let wz = ((max_v[2] - min_v[2]) / 16.0).max(1.0);
        let wy = ((max_v[1] - min_v[1]) / 16.0).max(1.0);
        let cx = ((min_v[0] + max_v[0]) * 0.5) / 16.0;
        let cy = ((min_v[1] + max_v[1]) * 0.5) / 16.0;
        let cz = ((min_v[2] + max_v[2]) * 0.5) / 16.0;
        Bounds {
            width: round2(wx.max(wz).ceil().max(2.0)),
            height: round2(wy.ceil().max(2.0)),
            offset: [round2(cx), round2(cy), round2(cz)],
        }
    } else {
        Bounds {
            width: 2.0,
            height: 2.0,
            offset: [0.0, 0.5, 0.0],
        }
    };

    mitigate_z_fighting(&mut base_cubes);
    for grp in &mut sub_groups {
        mitigate_z_fighting(&mut grp.cubes);
    }

    CompiledCubes {
        base_cubes,
        sub_groups,
        bounds,
    }
}

/// Map Java `[0..16]` UV directly into exact pixel coordinates on the model's native/stitched texture sheet.
/// Because stitched sheets use 2px edge-extruded gutters around every sprite, no destructive UV shrinking is needed!
fn map_uv_to_sheet(face_uv: [f32; 4], rect: Option<&AtlasRect>) -> [f32; 4] {
    let Some(r) = rect else {
        return face_uv;
    };
    let rx = r.x as f32;
    let ry = r.y as f32;
    let rw = r.w as f32;
    let rh = r.h as f32;
    [
        rx + (face_uv[0] / 16.0) * rw,
        ry + (face_uv[1] / 16.0) * rh,
        rx + (face_uv[2] / 16.0) * rw,
        ry + (face_uv[3] / 16.0) * rh,
    ]
}

fn round4(v: f32) -> f64 {
    let r = ((v as f64) * 10000.0).round() / 10000.0;
    if r == 0.0 { 0.0 } else { r }
}

fn round2(v: f32) -> f64 {
    let r = ((v as f64) * 100.0).round() / 100.0;
    if r == 0.0 { 0.0 } else { r }
}

const ZF_PLANE_EPS: f64 = 0.02;
const ZF_COPLANAR_TOL: f64 = 0.015;
const ZF_OVERLAP_MIN: f64 = 0.01;
const ZF_BIAS: f64 = 0.02;
const ZF_NEG_FACES: [&str; 3] = ["east", "down", "north"];
const ZF_POS_FACES: [&str; 3] = ["west", "up", "south"];

fn zf_round4(v: f64) -> f64 {
    let r = (v * 10000.0).round() / 10000.0;
    if r == 0.0 { 0.0 } else { r }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::j2b::types::{ModelElement, ModelFace};

    fn make_face() -> ModelFace {
        ModelFace {
            uv: [0.0, 0.0, 16.0, 16.0],
            texture: "#0".into(),
            rotation: 0,
            tintindex: None,
        }
    }

    fn all_faces() -> BTreeMap<String, ModelFace> {
        let mut m = BTreeMap::new();
        for k in ["north", "east", "south", "west", "up", "down"] {
            m.insert(k.to_string(), make_face());
        }
        m
    }

    #[test]
    fn z_fighting_mitigation_expands_flat_planes_and_separates_coplanar_without_touching_side_by_side() {
        let el_flat = ModelElement {
            from: [-6.0, 8.0, 14.0],
            to: [22.0, 22.0, 14.0],
            rotation: None,
            shade: true,
            light_emission: 0,
            faces: all_faces(),
            sub_transform: None,
        };
        let compiled_flat = compile_cubes(&[el_flat], |_t, uv| uv, |_| true);
        assert_eq!(compiled_flat.base_cubes.len(), 1);
        let fc = &compiled_flat.base_cubes[0];
        assert_eq!(fc["size"], json!([28.0, 14.0, 0.02]));
        assert!((fc["origin"][2].as_f64().unwrap() - 5.99).abs() < 1e-4);
        let uv_obj = fc["uv"].as_object().unwrap();
        assert_eq!(uv_obj.len(), 2);
        assert!(uv_obj.contains_key("north") && uv_obj.contains_key("south"));

        // Coplanar overlapping chest + badge at z=0, plus a side-by-side cube touching at x=8
        let el_big = ModelElement {
            from: [0.0, 0.0, 0.0],
            to: [8.0, 8.0, 8.0],
            rotation: None,
            shade: true,
            light_emission: 0,
            faces: all_faces(),
            sub_transform: None,
        };
        let el_small = ModelElement {
            from: [2.0, 2.0, 0.0],
            to: [6.0, 6.0, 4.0],
            rotation: None,
            shade: true,
            light_emission: 0,
            faces: all_faces(),
            sub_transform: None,
        };
        let el_side = ModelElement {
            from: [8.0, 0.0, 0.0],
            to: [16.0, 8.0, 8.0],
            rotation: None,
            shade: true,
            light_emission: 0,
            faces: all_faces(),
            sub_transform: None,
        };
        let compiled = compile_cubes(&[el_big, el_small, el_side], |_t, uv| uv, |_| true);
        assert_eq!(compiled.base_cubes.len(), 3);
        // el_big untouched at z=-8, size z=8
        assert_eq!(compiled.base_cubes[0]["origin"], json!([0.0, 0.0, -8.0]));
        assert_eq!(compiled.base_cubes[0]["size"], json!([8.0, 8.0, 8.0]));
        // el_small nudged on north (-0.02)
        assert_eq!(compiled.base_cubes[1]["origin"], json!([2.0, 2.0, -8.02]));
        assert_eq!(compiled.base_cubes[1]["size"], json!([4.0, 4.0, 4.02]));
        // el_side (touching side-by-side at x=8, non-overlapping on Y/Z vs el_small? wait el_side shares z=0 with el_big with no X overlap!) untouched!
        assert_eq!(compiled.base_cubes[2]["origin"], json!([-8.0, 0.0, -8.0]));
        assert_eq!(compiled.base_cubes[2]["size"], json!([8.0, 8.0, 8.0]));
    }
}

fn read_vec3_f64(cube: &Value, key: &str) -> [f64; 3] {
    let Some(arr) = cube.get(key).and_then(|v| v.as_array()) else {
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

fn has_cube_face(cube: &Value, face_name: &str) -> bool {
    match cube.get("uv") {
        Some(Value::Object(m)) => m.contains_key(face_name),
        Some(Value::Array(_)) => true,
        _ => false,
    }
}

fn quantized_cube_rot_key(cube: &Value) -> String {
    let r = read_vec3_f64(cube, "rotation");
    if r[0].abs() <= 1e-4 && r[1].abs() <= 1e-4 && r[2].abs() <= 1e-4 {
        return "0".to_string();
    }
    let p = read_vec3_f64(cube, "pivot");
    format!("{:.2},{:.2},{:.2}@{:.2},{:.2},{:.2}", r[0], r[1], r[2], p[0], p[1], p[2])
}

/// Prevent Bedrock Z-fighting on compiled cubes:
/// 1) Expand zero-thickness double-sided planes (`size[a] == 0` with both opposite faces) by 0.02 px
///    and strip the 4 degenerate zero-width edge faces.
/// 2) Separate coplanar overlapping outward faces across up to 3 passes so smaller detail cubes nudge
///    outward by 0.02 px while leaving side-by-side touching cubes untouched.
pub(crate) fn mitigate_z_fighting(cubes: &mut [Value]) {
    if cubes.is_empty() {
        return;
    }

    // Pass 0: zero-thickness double-sided planes
    for cube in cubes.iter_mut() {
        let mut orig = read_vec3_f64(cube, "origin");
        let mut size = read_vec3_f64(cube, "size");
        let mut flat_axis = None;
        let mut flat_count = 0usize;
        for a in 0..3 {
            if size[a] < 0.001 {
                flat_axis = Some(a);
                flat_count += 1;
            }
        }
        let Some(a) = flat_axis.filter(|_| flat_count == 1) else {
            continue;
        };
        let neg = ZF_NEG_FACES[a];
        let pos = ZF_POS_FACES[a];
        let has_both = cube
            .get("uv")
            .and_then(|v| v.as_object())
            .map(|uv| uv.contains_key(neg) && uv.contains_key(pos))
            .unwrap_or(false);
        if !has_both {
            continue;
        }
        orig[a] -= ZF_PLANE_EPS * 0.5;
        size[a] = ZF_PLANE_EPS;
        if let Some(obj) = cube.as_object_mut() {
            obj.insert("origin".into(), json!([zf_round4(orig[0]), zf_round4(orig[1]), zf_round4(orig[2])]));
            obj.insert("size".into(), json!([zf_round4(size[0]), zf_round4(size[1]), zf_round4(size[2])]));
            if let Some(Value::Object(uv)) = obj.get_mut("uv") {
                uv.retain(|k, _| k == neg || k == pos);
            }
        }
    }

    // Pass 1..3: coplanar overlapping faces
    let count = cubes.len();
    if count < 2 {
        return;
    }
    let rot_keys: Vec<String> = cubes.iter().map(quantized_cube_rot_key).collect();
    let mut mins = vec![[0.0_f64; 3]; count];
    let mut maxs = vec![[0.0_f64; 3]; count];
    let mut vols = vec![0.0_f64; count];

    for _pass in 0..3 {
        for i in 0..count {
            let orig = read_vec3_f64(&cubes[i], "origin");
            let size = read_vec3_f64(&cubes[i], "size");
            let inf = cubes[i].get("inflate").and_then(|v| v.as_f64()).unwrap_or(0.0);
            let mut v = 1.0;
            for a in 0..3 {
                mins[i][a] = orig[a] - inf;
                maxs[i][a] = orig[a] + size[a] + inf;
                v *= (maxs[i][a] - mins[i][a]).max(1e-4);
            }
            vols[i] = v.max(1e-4);
        }

        let mut nudge = vec![[false; 6]; count];
        let mut any = false;
        for i in 0..count {
            for j in (i + 1)..count {
                if rot_keys[i] != rot_keys[j] {
                    continue;
                }
                for a in 0..3 {
                    let o1 = (a + 1) % 3;
                    let o2 = (a + 2) % 3;
                    let ov1 = maxs[i][o1].min(maxs[j][o1]) - mins[i][o1].max(mins[j][o1]);
                    let ov2 = maxs[i][o2].min(maxs[j][o2]) - mins[i][o2].max(mins[j][o2]);
                    if ov1 <= ZF_OVERLAP_MIN || ov2 <= ZF_OVERLAP_MIN {
                        continue;
                    }
                    if has_cube_face(&cubes[i], ZF_NEG_FACES[a])
                        && has_cube_face(&cubes[j], ZF_NEG_FACES[a])
                        && (mins[i][a] - mins[j][a]).abs() < ZF_COPLANAR_TOL
                    {
                        let w = if vols[i] < vols[j] - 1e-3 { i } else { j };
                        nudge[w][a * 2] = true;
                        any = true;
                    }
                    if has_cube_face(&cubes[i], ZF_POS_FACES[a])
                        && has_cube_face(&cubes[j], ZF_POS_FACES[a])
                        && (maxs[i][a] - maxs[j][a]).abs() < ZF_COPLANAR_TOL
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
        for i in 0..count {
            if !nudge[i].iter().any(|&b| b) {
                continue;
            }
            let mut orig = read_vec3_f64(&cubes[i], "origin");
            let mut size = read_vec3_f64(&cubes[i], "size");
            for a in 0..3 {
                if nudge[i][a * 2] {
                    orig[a] -= ZF_BIAS;
                    size[a] += ZF_BIAS;
                }
                if nudge[i][a * 2 + 1] {
                    size[a] += ZF_BIAS;
                }
            }
            if let Some(obj) = cubes[i].as_object_mut() {
                obj.insert("origin".into(), json!([zf_round4(orig[0]), zf_round4(orig[1]), zf_round4(orig[2])]));
                obj.insert("size".into(), json!([zf_round4(size[0]), zf_round4(size[1]), zf_round4(size[2])]));
            }
        }
    }
}
