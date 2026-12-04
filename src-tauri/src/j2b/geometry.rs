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
    /// Optional animated sub-geometries `(sub_geo_id, tex_ref, json)` for 3D animated textures
    pub animated_sub_geos: Vec<(String, String, Value)>,
}

/// Compile a 3D Java `ResolvedModel` into a single Bedrock `1.21.0` geometry.
/// Animated textures are baked directly into per-frame texture sheets (`atlas.rs`) so all faces
/// remain on the single animated `geometry.default` bone hierarchy (never detached in hand/offhand/head).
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
        None,
    );

    BuiltGeometry {
        identifier,
        json: main_json,
        animated_sub_geos: Vec::new(),
    }
}

/// Compile a flat 2D item (used when a 2D item needs an attachable, e.g. animated 2D items or custom bows/shields).
pub fn build_2d_flat_geometry(namespace: &str, geo_key: &str) -> Value {
    let identifier = format!("geometry.{}.{}", namespace, geo_key);
    json!({
        "format_version": "1.21.0",
        "minecraft:geometry": [{
            "description": {
                "identifier": identifier,
                "texture_width": 16,
                "texture_height": 16,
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
                    "texture_meshes": [{
                        "texture": "default",
                        "position": [0.0, 8.0, 0.0],
                        "rotation": [90.0, 0.0, -180.0],
                        "local_pivot": [8.0, 0.5, 8.0]
                    }]
                }
            ]
        }]
    })
}

fn build_geometry_json<F>(
    identifier: &str,
    elements: &[ModelElement],
    tex_w: u32,
    tex_h: u32,
    uv_mapper: F,
    only_texture: Option<&str>,
) -> Value
where
    F: Fn(&str, [f32; 4]) -> [f32; 4],
{
    let compiled = compile_cubes(elements, uv_mapper, only_texture);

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

fn compile_cubes<F>(
    elements: &[ModelElement],
    uv_mapper: F,
    only_texture: Option<&str>,
) -> CompiledCubes
where
    F: Fn(&str, [f32; 4]) -> [f32; 4],
{
    let mut base_cubes = Vec::with_capacity(elements.len());
    let mut sub_groups: Vec<SubTransformGroup> = Vec::new();
    let mut min_v = [f32::INFINITY; 3];
    let mut max_v = [f32::NEG_INFINITY; 3];

    for el in elements {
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

        // Tiny inflate for animated overlay sub-geometry so it never z-fights static faces
        let inflate = if only_texture.is_some() { 0.004_f32 } else { 0.0 };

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
            if let Some(target_tex) = only_texture {
                if face.texture != target_tex {
                    continue;
                }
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
        if inflate > 0.0 {
            cube.insert("inflate".into(), json!(round4(inflate)));
        }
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
