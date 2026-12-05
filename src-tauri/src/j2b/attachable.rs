//! Bedrock `format_version: "1.10.0"` attachables, deduplicated static-numeric 4-bone display animations,
//! Bow/Crossbow/Shield state render controllers, animated texture render controllers,
//! and player armor / elytra attachables.

use crate::j2b::types::{ArmorLayerInfo, ArmorSlot, DisplayMap, DisplayTransform, ItemKind};
use serde_json::{json, Map, Value};
use std::collections::BTreeMap;

/// Deduplicated registry of pure static-numeric Bedrock `format_version: "1.8.0"` animations.
///
/// Emits concrete numeric `[x, y, z]` arrays (no `scripts.initialize` or `v.*` bone variables)
/// targeting the 4-bone hierarchy (`kz_root` -> `kz_x` -> `kz_y` -> `kz_z`) at pivot `[0, 8, 0]`,
/// guaranteeing 100% deterministic evaluation across all Minecraft Bedrock Edition versions.
pub struct DisplayAnimationRegistry {
    ns: String,
    animations: BTreeMap<String, Value>,
}

/// Animation identifiers assigned to a single attachable.
pub struct RegisteredDisplayAnims {
    pub tp_main: String,
    pub tp_off: String,
    pub tp_head: String,
    pub fp_main: String,
    pub fp_off: String,
    pub fp_head: String,
}

impl DisplayAnimationRegistry {
    pub fn new(ns: &str) -> Self {
        let mut animations = BTreeMap::new();
        animations.insert(
            format!("animation.{}.disable", ns),
            json!({
                "loop": true,
                "override_previous_animation": true,
                "bones": {
                    "kz_root": { "scale": 0.0 }
                }
            }),
        );
        Self {
            ns: ns.to_string(),
            animations,
        }
    }

    pub fn disable_id(&self) -> String {
        format!("animation.{}.disable", self.ns)
    }

    /// Register deduplicated static-numeric display animations for all 6 attachable slots.
    pub fn register(
        &mut self,
        disp: &DisplayMap,
        hide_fp_back_cosmetic: bool,
        model_span: f32,
        model_center: [f32; 3],
        normalize_fp: bool,
        is_shield: bool,
        is_furniture: bool,
    ) -> RegisteredDisplayAnims {
        let identity = DisplayTransform {
            rotation: [0.0, 0.0, 0.0],
            translation: [0.0, 0.0, 0.0],
            scale: [1.0, 1.0, 1.0],
        };
        let mut tp_r = if is_furniture {
            identity.clone()
        } else {
            disp.thirdperson_righthand.clone().unwrap_or_else(|| identity.clone())
        };
        let mut tp_l = disp.thirdperson_lefthand.clone().unwrap_or_else(|| tp_r.clone());
        if is_shield {
            // Clamp visual center Y (accounting for model origin offset!) so shields stay centered on the forearm
            let cy_off = model_center[1] - 8.0;
            for tp in [&mut tp_r, &mut tp_l] {
                let eff_y = cy_off * tp.scale[1] + tp.translation[1];
                let clamped_eff = eff_y.clamp(-5.0, 4.0);
                tp.translation[1] = clamped_eff - cy_off * tp.scale[1];
            }
        }

        let fp_r_raw = disp.firstperson_righthand.as_ref().unwrap_or(&identity);
        let fp_l_raw = disp.firstperson_lefthand.as_ref().unwrap_or(fp_r_raw);
        let fp_r = if normalize_fp && !hide_fp_back_cosmetic {
            normalize_firstperson_transform(fp_r_raw, model_span, model_center, is_shield, false)
        } else {
            fp_r_raw.clone()
        };
        let fp_l = if normalize_fp && !hide_fp_back_cosmetic {
            normalize_firstperson_transform(fp_l_raw, model_span, model_center, is_shield, true)
        } else {
            fp_l_raw.clone()
        };
        let head = disp.head.as_ref().unwrap_or(&identity);

        let tp_main = self.insert_thirdperson("tp_m", &tp_r, false);
        let tp_off = self.insert_thirdperson("tp_o", &tp_l, true);
        let tp_head = self.insert_head("tp_h", head);
        let fp_main = self.insert_firstperson("fp_m", &fp_r, false, is_shield);
        let fp_off = if hide_fp_back_cosmetic {
            self.disable_id()
        } else {
            self.insert_firstperson("fp_o", &fp_l, true, is_shield)
        };
        let fp_head = self.disable_id();

        RegisteredDisplayAnims {
            tp_main,
            tp_off,
            tp_head,
            fp_main,
            fp_off,
            fp_head,
        }
    }

    /// Register a gentle 1st-person shield blocking lift (retained for future opt-in).
    #[allow(dead_code)]
    pub fn register_shield_fp_block(
        &mut self,
        disp: &DisplayMap,
        model_span: f32,
        model_center: [f32; 3],
        normalize_fp: bool,
        is_left: bool,
    ) -> String {
        let identity = DisplayTransform::default();
        let raw = if is_left {
            disp.firstperson_lefthand
                .as_ref()
                .or(disp.firstperson_righthand.as_ref())
                .unwrap_or(&identity)
        } else {
            disp.firstperson_righthand.as_ref().unwrap_or(&identity)
        };
        let mut t = if normalize_fp {
            normalize_firstperson_transform(raw, model_span, model_center, true, is_left)
        } else {
            raw.clone()
        };
        // Smooth inward + upward raise toward center crosshair (Bedrock `first_person_shield_block` handles the arm turn)
        if is_left {
            // For `leftitem` (Ry=180), decreasing `translation[0]` shifts `+px` inward toward screen center
            t.translation[0] -= 3.5;
            t.translation[1] += 3.0;
        } else {
            t.translation[0] -= 3.0;
            t.translation[1] += 3.5;
        }
        let tag = if is_left { "fp_sb_o" } else { "fp_sb_m" };
        self.insert_firstperson(tag, &t, is_left, true)
    }

    /// Register a 1st-person bow/crossbow aiming & draw animation (lifts weapon toward center-screen + draw wobble).
    pub fn register_firstperson_pull(
        &mut self,
        disp: &DisplayMap,
        model_span: f32,
        model_center: [f32; 3],
        normalize_fp: bool,
        is_crossbow: bool,
    ) -> String {
        let identity = DisplayTransform::default();
        let fp_r_raw = disp.firstperson_righthand.as_ref().unwrap_or(&identity);
        let mut t = if normalize_fp {
            normalize_firstperson_transform(fp_r_raw, model_span, model_center, false, false)
        } else {
            fp_r_raw.clone()
        };
        if is_crossbow {
            t.translation[1] = (t.translation[1] - 1.0).clamp(-4.0, 6.0);
            t.translation[2] = (t.translation[2] + 2.5).clamp(-4.5, 5.5);
        } else {
            t.rotation[0] += 18.0;
            t.rotation[1] += 16.0;
            t.translation[0] = (t.translation[0] + 0.25).clamp(-4.5, 4.5);
            t.translation[1] = (t.translation[1] - 2.25).clamp(-4.0, 6.0);
            t.translation[2] = (t.translation[2] - 3.5).clamp(-5.5, 4.5);
        }
        let px = r4(-t.translation[0]);
        let py = r4(t.translation[1]);
        let pz = r4(t.translation[2]);
        let rx = r4(-t.rotation[0]);
        let ry = r4(-t.rotation[1]);
        let rz = r4(t.rotation[2]);
        let sx = r4(t.scale[0]);
        let sy = r4(t.scale[1]);
        let sz = r4(t.scale[2]);
        let tag = if is_crossbow { "fp_xp" } else { "fp_bp" };
        let sig = anim_sig(tag, [px, py, pz, rx, ry, rz, sx, sy, sz]);
        let anim_id = format!("animation.{}.{}_{}", self.ns, tag, sig);
        self.animations.entry(anim_id.clone()).or_insert_with(|| {
            let root_bone = if is_crossbow {
                json!({ "rotation": [65.0, 60.0, -71.0], "position": [0.0, 22.5, -12.25], "scale": 1.4 })
            } else {
                json!({ "rotation": [135.0, 60.0, -15.0], "position": [-4.5, 19.5, -5.5], "scale": 1.4 })
            };
            let mut val = build_4bone_anim(root_bone, [px, py, pz], [rx, ry, rz], [sx, sy, sz]);
            if !is_crossbow {
                // Add subtle bow draw-tension tremor on Y axis while pulling
                if let Some(bx) = val["bones"].as_object_mut().and_then(|b| b.get_mut("kz_x")).and_then(|v| v.as_object_mut()) {
                    bx.insert(
                        "position".into(),
                        json!([
                            px,
                            format!("{} + (math.sin(q.life_time * 1200.0) * 0.12 - math.sin(q.life_time * 45.0) * 0.35)", py),
                            pz
                        ]),
                    );
                }
            }
            val
        });
        anim_id
    }

    /// Register 3rd-person Trident throwing-raise pose (flips prongs forward over the raised `brandish_spear` arm,
    /// or uses explicit `throwing_display` when authored in the Java pack).
    pub fn register_trident_tp_raise(
        &mut self,
        disp: &DisplayMap,
        throwing_disp: Option<&DisplayMap>,
        is_left: bool,
    ) -> String {
        let identity = DisplayTransform::default();
        if let Some(td) = throwing_disp {
            let t = if is_left {
                td.thirdperson_lefthand
                    .as_ref()
                    .or(td.thirdperson_righthand.as_ref())
                    .unwrap_or(&identity)
            } else {
                td.thirdperson_righthand.as_ref().unwrap_or(&identity)
            };
            let tag = if is_left { "tp_tr_o" } else { "tp_tr_m" };
            return self.insert_thirdperson(tag, t, is_left);
        }
        let t = if is_left {
            disp.thirdperson_lefthand
                .as_ref()
                .or(disp.thirdperson_righthand.as_ref())
                .unwrap_or(&identity)
        } else {
            disp.thirdperson_righthand.as_ref().unwrap_or(&identity)
        };
        let px = if is_left { r4(t.translation[0]) } else { r4(-t.translation[0]) };
        let py = r4(t.translation[1]);
        let pz = r4(t.translation[2]);
        let rx = r4(-t.rotation[0]);
        let ry = if is_left { r4(t.rotation[1]) } else { r4(-t.rotation[1]) };
        let rz = if is_left { r4(-t.rotation[2]) } else { r4(t.rotation[2]) };
        let sx = r4(t.scale[0]);
        let sy = r4(t.scale[1]);
        let sz = r4(t.scale[2]);
        let tag = if is_left { "tp_tr_o" } else { "tp_tr_m" };
        let sig = anim_sig(tag, [px, py, pz, rx, ry, rz, sx, sy, sz]);
        let anim_id = format!("animation.{}.{}_{}", self.ns, tag, sig);
        self.animations.entry(anim_id.clone()).or_insert_with(|| {
            // Vanilla `brandish_spear` raises `rightarm` overhead (-180 deg X); flipping `kz_root`
            // from `[90, 0, 0]` to `[-75, 0, 0]` aims the prongs cleanly forward over the shoulder.
            build_4bone_anim(
                json!({ "rotation": [-75.0, 0.0, 0.0], "position": [0.0, 13.0, -3.0] }),
                [px, py, pz],
                [rx, ry, rz],
                [sx, sy, sz],
            )
        });
        anim_id
    }

    /// Register 1st-person Trident charge-raise + charge-shake tremor animation (vanilla `wield_first_person_raise` + `raise_shake`).
    pub fn register_trident_fp_raise(
        &mut self,
        disp: &DisplayMap,
        model_span: f32,
        model_center: [f32; 3],
        normalize_fp: bool,
    ) -> String {
        let identity = DisplayTransform::default();
        let fp_r_raw = disp.firstperson_righthand.as_ref().unwrap_or(&identity);
        let t = if normalize_fp {
            normalize_firstperson_transform(fp_r_raw, model_span, model_center, false, false)
        } else {
            fp_r_raw.clone()
        };
        let px = r4(-t.translation[0]);
        let py = r4(t.translation[1]);
        let pz = r4(t.translation[2]);
        let rx = r4(-t.rotation[0]);
        let ry = r4(-t.rotation[1]);
        let rz = r4(t.rotation[2]);
        let sx = r4(t.scale[0]);
        let sy = r4(t.scale[1]);
        let sz = r4(t.scale[2]);
        let sig = anim_sig("fp_tr", [px, py, pz, rx, ry, rz, sx, sy, sz]);
        let anim_id = format!("animation.{}.fp_tr_{}", self.ns, sig);
        self.animations.entry(anim_id.clone()).or_insert_with(|| {
            let root_bone = json!({
                "rotation": [
                    "90.0 - math.clamp(q.item_in_use_duration / 0.5, 0.0, 1.0) * 18.0 + (q.is_swimming ? 35.0 : 0.0)",
                    "60.0 + math.clamp(q.item_in_use_duration / 0.5, 0.0, 1.0) * 10.0",
                    "-40.0 + math.clamp(q.item_in_use_duration / 0.5, 0.0, 1.0) * 12.0"
                ],
                "position": [
                    0.0,
                    "15.0 + math.clamp(q.item_in_use_duration / 0.5, 0.0, 1.0) * 6.5",
                    "2.0 - math.clamp(q.item_in_use_duration / 0.5, 0.0, 1.0) * 4.0"
                ],
                "scale": 1.4
            });
            let mut val = build_4bone_anim(root_bone, [px, py, pz], [rx, ry, rz], [sx, sy, sz]);
            if let Some(bx) = val["bones"].as_object_mut().and_then(|b| b.get_mut("kz_x")).and_then(|v| v.as_object_mut()) {
                bx.insert(
                    "position".into(),
                    json!([
                        format!("{} + (q.item_in_use_duration >= 0.45 ? math.sin(q.life_time * 1500.0) * 0.14 : 0.0)", px),
                        format!("{} + (q.item_in_use_duration >= 0.45 ? math.sin(q.life_time * 1800.0) * 0.24 : 0.0)", py),
                        pz
                    ]),
                );
            }
            val
        });
        anim_id
    }

    /// Register 3rd-person Spear couched-lance charging pose (lowers spear horizontally forward for joust/charge).
    pub fn register_spear_tp_charge(&mut self, disp: &DisplayMap, is_left: bool) -> String {
        let identity = DisplayTransform::default();
        let t = if is_left {
            disp.thirdperson_lefthand
                .as_ref()
                .or(disp.thirdperson_righthand.as_ref())
                .unwrap_or(&identity)
        } else {
            disp.thirdperson_righthand.as_ref().unwrap_or(&identity)
        };
        let px = if is_left { r4(t.translation[0]) } else { r4(-t.translation[0]) };
        let py = r4(t.translation[1]);
        let pz = r4(t.translation[2]);
        let rx = r4(-t.rotation[0]);
        let ry = if is_left { r4(t.rotation[1]) } else { r4(-t.rotation[1]) };
        let rz = if is_left { r4(-t.rotation[2]) } else { r4(t.rotation[2]) };
        let sx = r4(t.scale[0]);
        let sy = r4(t.scale[1]);
        let sz = r4(t.scale[2]);
        let tag = if is_left { "tp_sp_o" } else { "tp_sp_m" };
        let sig = anim_sig(tag, [px, py, pz, rx, ry, rz, sx, sy, sz]);
        let anim_id = format!("animation.{}.{}_{}", self.ns, tag, sig);
        self.animations.entry(anim_id.clone()).or_insert_with(|| {
            build_4bone_anim(
                json!({
                    "rotation": [
                        "90.0 + math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 42.0",
                        if is_left { 10.0 } else { -10.0 },
                        0.0
                    ],
                    "position": [
                        0.0,
                        12.5,
                        "-3.0 - math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 3.0"
                    ]
                }),
                [px, py, pz],
                [rx, ry, rz],
                [sx, sy, sz],
            )
        });
        anim_id
    }

    /// Register 1st-person Spear couched-lance charging pose (angles spear forward toward crosshair + fatigue tremor).
    pub fn register_spear_fp_charge(
        &mut self,
        disp: &DisplayMap,
        model_span: f32,
        model_center: [f32; 3],
        normalize_fp: bool,
    ) -> String {
        let identity = DisplayTransform::default();
        let fp_r_raw = disp.firstperson_righthand.as_ref().unwrap_or(&identity);
        let t = if normalize_fp {
            normalize_firstperson_transform(fp_r_raw, model_span, model_center, false, false)
        } else {
            fp_r_raw.clone()
        };
        let px = r4(-t.translation[0]);
        let py = r4(t.translation[1]);
        let pz = r4(t.translation[2]);
        let rx = r4(-t.rotation[0]);
        let ry = r4(-t.rotation[1]);
        let rz = r4(t.rotation[2]);
        let sx = r4(t.scale[0]);
        let sy = r4(t.scale[1]);
        let sz = r4(t.scale[2]);
        let sig = anim_sig("fp_sp", [px, py, pz, rx, ry, rz, sx, sy, sz]);
        let anim_id = format!("animation.{}.fp_sp_{}", self.ns, sig);
        self.animations.entry(anim_id.clone()).or_insert_with(|| {
            let root_bone = json!({
                "rotation": [
                    "90.0 + math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 28.0",
                    "60.0 - math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 18.0",
                    "-40.0 + math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 14.0"
                ],
                "position": [
                    "-3.0 * math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0)",
                    "15.0 - math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 2.5",
                    "2.0 + math.clamp(q.item_in_use_duration / 0.25, 0.0, 1.0) * 3.5"
                ],
                "scale": 1.4
            });
            let mut val = build_4bone_anim(root_bone, [px, py, pz], [rx, ry, rz], [sx, sy, sz]);
            if let Some(bx) = val["bones"].as_object_mut().and_then(|b| b.get_mut("kz_x")).and_then(|v| v.as_object_mut()) {
                bx.insert(
                    "position".into(),
                    json!([
                        format!("{} + (q.item_in_use_duration >= 1.5 ? math.sin(q.life_time * 1300.0) * 0.16 : 0.0)", px),
                        format!("{} + (q.item_in_use_duration >= 1.5 ? math.sin(q.life_time * 1600.0) * 0.2 : 0.0)", py),
                        pz
                    ]),
                );
            }
            val
        });
        anim_id
    }

    fn insert_thirdperson(&mut self, tag: &str, t: &DisplayTransform, is_left: bool) -> String {
        // Parent `kz_root` brings Bedrock hand bone into Java upright thirdperson hand space:
        //   rotation = [90, 0, 0], position = [0, 13, -3]
        // Child `kz_x` -> `kz_y` -> `kz_z` match Java `ItemTransform.apply(leftHand)` conjugated into Bedrock:
        //   right hand: pos = [-tx, +ty, +tz], rot = [-rx, -ry, +rz]
        //   left hand:  pos = [+tx, +ty, +tz], rot = [-rx, +ry, -rz]  (Java negates tx, ry, rz for leftHand!)
        let px = if is_left { r4(t.translation[0]) } else { r4(-t.translation[0]) };
        let py = r4(t.translation[1]);
        let pz = r4(t.translation[2]);
        let rx = r4(-t.rotation[0]);
        let ry = if is_left { r4(t.rotation[1]) } else { r4(-t.rotation[1]) };
        let rz = if is_left { r4(-t.rotation[2]) } else { r4(t.rotation[2]) };
        let sx = r4(t.scale[0]);
        let sy = r4(t.scale[1]);
        let sz = r4(t.scale[2]);

        let sig = anim_sig(tag, [px, py, pz, rx, ry, rz, sx, sy, sz]);
        let anim_id = format!("animation.{}.{}_{}", self.ns, tag, sig);
        self.animations.entry(anim_id.clone()).or_insert_with(|| {
            build_4bone_anim(
                json!({ "rotation": [90.0, 0.0, 0.0], "position": [0.0, 13.0, -3.0] }),
                [px, py, pz],
                [rx, ry, rz],
                [sx, sy, sz],
            )
        });
        anim_id
    }

    fn insert_firstperson(&mut self, tag: &str, t: &DisplayTransform, is_left: bool, is_shield: bool) -> String {
        // Parent `kz_root` aligns Bedrock 1st-person hand bone to Java's 1st-person viewport:
        //   right hand: rotation = [90, 60, -40], position = [0, 15, 2], scale = 1.4 (0.95 for wide shields)
        //   left hand:  rotation = [180, 0, 180], position = [-18.5, 18.3, 15], scale = 1.2 (0.85 for wide shields)
        // Child `kz_x` -> `kz_y` -> `kz_z` match Java `ItemTransform.apply(leftHand)`:
        //   right hand: pos = [-tx, +ty, +tz], rot = [-rx, -ry, +rz]
        //   left hand:  pos = [+tx, +ty, +tz], rot = [-rx, +ry, -rz]
        let px = if is_left { r4(t.translation[0]) } else { r4(-t.translation[0]) };
        let py = r4(t.translation[1]);
        let pz = r4(t.translation[2]);
        let rx = r4(-t.rotation[0]);
        let ry = if is_left { r4(t.rotation[1]) } else { r4(-t.rotation[1]) };
        let rz = if is_left { r4(-t.rotation[2]) } else { r4(t.rotation[2]) };
        let sx = r4(t.scale[0]);
        let sy = r4(t.scale[1]);
        let sz = r4(t.scale[2]);

        let eff_tag = if is_shield { format!("{}_s", tag) } else { tag.to_string() };
        let sig = anim_sig(&eff_tag, [px, py, pz, rx, ry, rz, sx, sy, sz]);
        let anim_id = format!("animation.{}.{}_{}", self.ns, eff_tag, sig);
        let root_bone = if is_left {
            if is_shield {
                // `leftitem` sits at `[+6, 15, 1]` with unrotated `leftarm` in 1st-person;
                // `[-16.5, 21.0, 16.0]` places the offhand shield cleanly in the visible lower-left frustum.
                json!({ "rotation": [180.0, 0.0, 180.0], "position": [-16.5, 21.0, 16.0], "scale": 1.0 })
            } else {
                json!({ "rotation": [180.0, 0.0, 180.0], "position": [-16.5, 21.0, 15.5], "scale": 1.05 })
            }
        } else {
            let root_s = if is_shield { 1.15 } else { 1.4 };
            json!({ "rotation": [90.0, 60.0, -40.0], "position": [0.0, 15.0, 2.0], "scale": root_s })
        };
        self.animations.entry(anim_id.clone()).or_insert_with(|| {
            build_4bone_anim(root_bone, [px, py, pz], [rx, ry, rz], [sx, sy, sz])
        });
        anim_id
    }

    fn insert_head(&mut self, tag: &str, t: &DisplayTransform) -> String {
        // Java ItemRenderer head display factor is exactly 0.625 (10/16) with Bedrock head offset Y = +19.9.
        let px = r4(-t.translation[0] * 0.625);
        let py = r4(t.translation[1] * 0.625);
        let pz = r4(t.translation[2] * 0.625);
        let rx = r4(-t.rotation[0]);
        let ry = r4(-t.rotation[1]);
        let rz = r4(t.rotation[2]);
        let sx = r4(t.scale[0] * 0.625);
        let sy = r4(t.scale[1] * 0.625);
        let sz = r4(t.scale[2] * 0.625);

        let sig = anim_sig(tag, [px, py, pz, rx, ry, rz, sx, sy, sz]);
        let anim_id = format!("animation.{}.{}_{}", self.ns, tag, sig);
        self.animations.entry(anim_id.clone()).or_insert_with(|| {
            build_4bone_anim(
                json!({ "position": [0.0, 19.9, 0.0] }),
                [px, py, pz],
                [rx, ry, rz],
                [sx, sy, sz],
            )
        });
        anim_id
    }

    pub fn to_json(&self) -> Value {
        let mut map = Map::new();
        for (k, v) in &self.animations {
            map.insert(k.clone(), v.clone());
        }
        json!({
            "format_version": "1.8.0",
            "animations": Value::Object(map)
        })
    }
}

fn build_4bone_anim(root_bone: Value, pos: [f64; 3], rot: [f64; 3], scale: [f64; 3]) -> Value {
    let mut bones = Map::new();
    bones.insert("kz_root".into(), root_bone);

    let mut bx = Map::new();
    if pos[0].abs() > 1e-4 || pos[1].abs() > 1e-4 || pos[2].abs() > 1e-4 {
        bx.insert("position".into(), json!(pos));
    }
    if rot[0].abs() > 1e-4 {
        bx.insert("rotation".into(), json!([rot[0], 0.0, 0.0]));
    }
    if (scale[0] - 1.0).abs() > 1e-4 || (scale[1] - 1.0).abs() > 1e-4 || (scale[2] - 1.0).abs() > 1e-4 {
        bx.insert("scale".into(), json!(scale));
    }
    if !bx.is_empty() {
        bones.insert("kz_x".into(), Value::Object(bx));
    }
    if rot[1].abs() > 1e-4 {
        bones.insert("kz_y".into(), json!({ "rotation": [0.0, rot[1], 0.0] }));
    }
    if rot[2].abs() > 1e-4 {
        bones.insert("kz_z".into(), json!({ "rotation": [0.0, 0.0, rot[2]] }));
    }

    json!({
        "loop": true,
        "bones": Value::Object(bones)
    })
}

fn anim_sig(tag: &str, vals: [f64; 9]) -> String {
    let mut h: u64 = 0xcbf29ce484222325;
    for b in tag.as_bytes() {
        h ^= *b as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    for v in vals {
        let q = (v * 10000.0).round() as i64;
        for b in q.to_le_bytes() {
            h ^= b as u64;
            h = h.wrapping_mul(0x100000001b3);
        }
    }
    format!("{:08x}", (h ^ (h >> 32)) as u32)
}

/// Deduplicated registry of static-geometry Bedrock `1.10.0` render controllers.
/// Never emits `arrays.geometries` (which fails on Bedrock attachables); instead pairs static
/// `"geometry": "geometry.<slot>"` controllers with conditional entries in the attachable's `render_controllers` list.
pub struct RenderControllerRegistry {
    ns: String,
    /// `(file_stem, json_value)` per unique controller
    controllers: BTreeMap<String, Value>,
}

/// Dynamic `overlay_color` block driven by `v.kz_t` (packed 18-bit RGB from `kaizer:tint` on
/// `kaizer:item_display` entities). Evaluates to transparent `(0,0,0,0)` on players and untinted
/// bones, and flashes crisp red / custom RGB when ModelEngine or BetterModel tints a bone.
fn tint_overlay_color_json() -> Value {
    json!({
        "r": "v.kz_t > 0 ? math.floor((v.kz_t - 1) / 4096) / 63.0 : 0.0",
        "g": "v.kz_t > 0 ? math.mod(math.floor((v.kz_t - 1) / 64), 64) / 63.0 : 0.0",
        "b": "v.kz_t > 0 ? math.mod(v.kz_t - 1, 64) / 63.0 : 0.0",
        "a": "v.kz_t > 0 ? 0.52 : 0.0"
    })
}

impl RenderControllerRegistry {
    pub fn new(ns: &str) -> Self {
        Self {
            ns: ns.to_string(),
            controllers: BTreeMap::new(),
        }
    }

    /// Return a static-geometry, static-texture render controller ID for `geo_slot` / `tex_slot`
    /// with dynamic `overlay_color` tint support (replaces vanilla `controller.render.item_default`).
    pub fn register_static(&mut self, geo_slot: &str, tex_slot: &str) -> String {
        let stem = if geo_slot == "default" && tex_slot == "default" {
            format!("{}_item_default", self.ns)
        } else {
            format!("{}_st_{}", self.ns, geo_slot)
        };
        let rc_id = format!("controller.render.{}", stem);
        self.controllers.entry(stem).or_insert_with(|| {
            json!({
                "format_version": "1.10.0",
                "render_controllers": {
                    rc_id.clone(): {
                        "geometry": format!("geometry.{}", geo_slot),
                        "materials": [{ "*": "v.is_enchanted ? material.enchanted : material.default" }],
                        "textures": [
                            format!("texture.{}", tex_slot),
                            "texture.enchanted"
                        ],
                        "overlay_color": tint_overlay_color_json()
                    }
                }
            })
        });
        rc_id
    }

    /// Return a static-geometry, frame-baked animated texture render controller ID for `geo_slot`.
    /// `frame_slot_seq` holds per-tick-step indices into deduplicated `texture.<tex_prefix>_<idx>` slots,
    /// preserving exact non-uniform `.mcmeta` frame timings without duplicating PNG textures.
    pub fn register_baked_anim(
        &mut self,
        geo_slot: &str,
        tex_prefix: &str,
        frame_slot_seq: &[usize],
        ticks_per_frame: u32,
    ) -> String {
        let tpf = ticks_per_frame.max(1);
        let seq_len = frame_slot_seq.len().max(1);
        let mut h: u64 = 0xcbf29ce484222325;
        for &idx in frame_slot_seq {
            for b in (idx as u32).to_le_bytes() {
                h ^= b as u64;
                h = h.wrapping_mul(0x100000001b3);
            }
        }
        let sig = format!("{:08x}", (h ^ (h >> 32)) as u32);
        let stem = format!("{}_af_{}_{}_{}_{}", self.ns, geo_slot, seq_len, tpf, sig);
        let rc_id = format!("controller.render.{}", stem);
        self.controllers.entry(stem).or_insert_with(|| {
            let seq: Vec<String> = frame_slot_seq
                .iter()
                .map(|&i| format!("texture.{}_{}", tex_prefix, i))
                .collect();
            let fps = r4(20.0 / (tpf as f32));
            json!({
                "format_version": "1.10.0",
                "render_controllers": {
                    rc_id.clone(): {
                        "arrays": {
                            "textures": {
                                "array.frames": seq
                            }
                        },
                        "geometry": format!("geometry.{}", geo_slot),
                        "materials": [{ "*": "v.is_enchanted ? material.enchanted : material.default" }],
                        "textures": [
                            format!("array.frames[math.mod(math.floor(q.life_time * {}), {})]", fps, seq_len),
                            "texture.enchanted"
                        ],
                        "overlay_color": tint_overlay_color_json()
                    }
                }
            })
        });
        rc_id
    }

    /// Register a plain-string stateful render controller using `arrays.geometries` (retained for future opt-in).
    #[allow(dead_code)]
    pub fn register_stateful_rc(
        &mut self,
        geo_slots: &[&str],
        anim_slot_seq: Option<(&[usize], u32)>,
        tex_slots: &[&str],
    ) -> String {
        let mut h: u64 = 0xcbf29ce484222325;
        for g in geo_slots {
            for b in g.as_bytes() {
                h ^= *b as u64;
                h = h.wrapping_mul(0x100000001b3);
            }
        }
        if let Some((seq, tpf)) = anim_slot_seq {
            for &idx in seq {
                for b in (idx as u32).to_le_bytes() {
                    h ^= b as u64;
                    h = h.wrapping_mul(0x100000001b3);
                }
            }
            for b in tpf.to_le_bytes() {
                h ^= b as u64;
                h = h.wrapping_mul(0x100000001b3);
            }
        } else {
            for t in tex_slots {
                for b in t.as_bytes() {
                    h ^= *b as u64;
                    h = h.wrapping_mul(0x100000001b3);
                }
            }
        }
        let sig = format!("{:08x}", (h ^ (h >> 32)) as u32);
        let kind_tag = if geo_slots.len() == 2 { "sh" } else { "bw" };
        let stem = format!("{}_st_{}_{}", self.ns, kind_tag, sig);
        let rc_id = format!("controller.render.{}", stem);
        self.controllers.entry(stem).or_insert_with(|| {
            let geo_arr: Vec<String> = geo_slots.iter().map(|s| format!("geometry.{}", s)).collect();
            let (tex_arrays, tex_expr) = if let Some((seq, tpf)) = anim_slot_seq {
                let tpf = tpf.max(1);
                let seq_len = seq.len().max(1);
                let fps = r4(20.0 / (tpf as f32));
                let frames: Vec<String> = seq.iter().map(|&i| format!("texture.af_{}", i)).collect();
                (
                    json!({ "array.frames": frames }),
                    format!("array.frames[math.mod(math.floor(q.life_time * {}), {})]", fps, seq_len),
                )
            } else {
                let tex_arr: Vec<String> = tex_slots.iter().map(|s| format!("texture.{}", s)).collect();
                (
                    json!({ "array.texs": tex_arr }),
                    "array.texs[v.kz_fr]".to_string(),
                )
            };
            json!({
                "format_version": "1.10.0",
                "render_controllers": {
                    rc_id.clone(): {
                        "arrays": {
                            "geometries": {
                                "array.geos": geo_arr
                            },
                            "textures": tex_arrays
                        },
                        "geometry": "array.geos[v.kz_fr]",
                        "materials": [{ "*": "v.is_enchanted ? material.enchanted : material.default" }],
                        "textures": [tex_expr, "texture.enchanted"]
                    }
                }
            })
        });
        rc_id
    }

    /// Yield `(pack_relative_path, json_value)` for every generated render controller file.
    pub fn files(&self) -> impl Iterator<Item = (String, &Value)> {
        self.controllers
            .iter()
            .map(|(stem, val)| (format!("render_controllers/{}.render_controllers.json", stem), val))
    }
}

#[allow(dead_code)]
pub struct StateVariantSpec {
    pub state_key: String,
    pub geometry_id: String,
    pub texture_path: String,
    pub anim_frames: Vec<String>,
    pub anim_ticks_per_frame: u32,
}

pub struct AttachableSpec<'a> {
    pub namespace: &'a str,
    pub bedrock_id: &'a str,
    pub default_geometry: &'a str,
    pub default_texture: &'a str,
    /// Optional baked per-frame texture paths for `geometry.default` (all cubes stay on ONE animated geometry & 1 render controller!)
    pub default_anim_frames: &'a [String],
    pub default_anim_ticks_per_frame: u32,
    pub display: &'a DisplayMap,
    #[allow(dead_code)]
    pub blocking_display: Option<&'a DisplayMap>,
    pub throwing_display: Option<&'a DisplayMap>,
    pub kind: ItemKind,
    pub hide_fp_on_head: bool,
    pub is_furniture: bool,
    pub emissive: bool,
    /// Largest axis span of the 3D model in Java units (used for 1st-person viewport normalization)
    pub model_span: f32,
    /// Geometric bounding-box center `[cx, cy, cz]` in Java 0..16 units (prevents high-origin shields from being pushed upward!)
    pub model_center: [f32; 3],
    /// Whether to soft-fit & clamp 1st-person held transforms so all items remain cleanly on-screen
    pub normalize_firstperson: bool,
    /// Optional state overrides (retained for future state-specific metadata)
    #[allow(dead_code)]
    pub state_variants: Vec<StateVariantSpec>,
}

/// Normalize & soft-clamp a Java 1st-person display transform so oversized models or extreme offsets
/// never clip off-screen or block the entire Bedrock 1st-person viewport, accounting for each model's
/// actual bounding-box center (`model_center`) so shields authored above `Y=8` sit cleanly in the lower corner.
fn normalize_firstperson_transform(
    t: &DisplayTransform,
    model_span: f32,
    model_center: [f32; 3],
    is_shield: bool,
    is_left: bool,
) -> DisplayTransform {
    let mut out = t.clone();
    let span = model_span.max(12.0);
    let max_s = out.scale[0].abs().max(out.scale[1].abs()).max(out.scale[2].abs()).max(0.01);
    let eff_span = span * max_s;
    let target_max_span: f32 = if is_shield { 16.0 } else { 22.0 };
    let min_factor: f32 = if is_shield { 0.30 } else { 0.32 };
    if eff_span > target_max_span {
        let factor = (target_max_span / eff_span).max(min_factor);
        out.scale[0] *= factor;
        out.scale[1] *= factor;
        out.scale[2] *= factor;
    } else if max_s < 0.35 {
        let factor = 0.5 / max_s;
        out.scale[0] *= factor;
        out.scale[1] *= factor;
        out.scale[2] *= factor;
    }
    // Clamp into the safe on-screen Bedrock 1st-person hand box
    if is_shield {
        let cx_off = (model_center[0] - 8.0) * out.scale[0];
        let cy_off = (model_center[1] - 8.0) * out.scale[1];
        let cz_off = (model_center[2] - 8.0) * out.scale[2];
        if is_left {
            // `leftitem` `kz_root` sits at `Y=28, Z=17` (eye=28, bottom of 70° FOV = 16.8);
            // keep visual center cleanly inside the lower-left viewport!
            out.translation[0] = (cx_off + out.translation[0]).clamp(-2.5, 2.5) - cx_off;
            out.translation[1] = (cy_off + out.translation[1]).clamp(-4.5, 1.0) - cy_off;
            out.translation[2] = (cz_off + out.translation[2]).clamp(-2.5, 2.5) - cz_off;
        } else {
            // Match proven 1st-person right-hand reference frame, tucked neatly in lower-right
            out.translation[0] = (cx_off + out.translation[0]).clamp(-2.0, 4.5) - cx_off;
            out.translation[1] = (cy_off + out.translation[1]).clamp(-5.5, 0.5) - cy_off;
            out.translation[2] = (cz_off + out.translation[2]).clamp(-3.0, 2.5) - cz_off;
        }
    } else if is_left {
        out.translation[0] = out.translation[0].clamp(-3.0, 3.0);
        out.translation[1] = out.translation[1].clamp(-4.0, 4.0);
        out.translation[2] = out.translation[2].clamp(-3.0, 3.0);
    } else {
        out.translation[0] = out.translation[0].clamp(-4.5, 4.5);
        out.translation[1] = out.translation[1].clamp(-4.0, 6.0);
        out.translation[2] = out.translation[2].clamp(-4.5, 4.5);
    }
    out
}

/// Build a Bedrock `format_version: "1.10.0"` item attachable JSON using static-numeric display animations
/// and plain-string render controllers (static, frame-baked animated, or stateful bow/crossbow/shield).
pub fn build_item_attachable(
    spec: &AttachableSpec<'_>,
    anim_reg: &mut DisplayAnimationRegistry,
    rc_reg: &mut RenderControllerRegistry,
) -> Value {
    let ns = spec.namespace;
    let identifier = format!("{}:{}", ns, spec.bedrock_id);

    let (mat_default, mat_enchanted) = if spec.emissive {
        ("entity_emissive_alpha", "entity_alphatest_glint")
    } else {
        ("entity_alphatest", "entity_alphatest_glint")
    };

    let mut textures = Map::new();
    textures.insert("default".into(), json!(spec.default_texture));
    textures.insert("enchanted".into(), json!("textures/misc/enchanted_item_glint"));

    let mut geometries = Map::new();
    geometries.insert("default".into(), json!(spec.default_geometry));

    // Register deduplicated animated frame texture slots if default model is animated
    let default_slot_seq: Vec<usize> = if spec.default_anim_frames.len() > 1 {
        let mut path_to_slot: std::collections::HashMap<&str, usize> =
            std::collections::HashMap::new();
        let mut slot_seq: Vec<usize> = Vec::with_capacity(spec.default_anim_frames.len());
        let mut next_slot = 0usize;
        for fpath in spec.default_anim_frames {
            let slot = *path_to_slot.entry(fpath.as_str()).or_insert_with(|| {
                let s = next_slot;
                next_slot += 1;
                textures.insert(format!("af_{}", s), json!(fpath));
                s
            });
            slot_seq.push(slot);
        }
        slot_seq
    } else {
        Vec::new()
    };

    // Always emit a plain-string static-geometry render controller (`geometry.default` + either
    // `controller.render.item_default` or frame-baked `array.frames[...]`).
    // Bedrock 1.21+ attachables paired with 1.21.0 geometry drop items that use `arrays.geometries`;
    // bow/crossbow/shield arm aiming, charging, pullback, and blocking poses are handled cleanly by
    // `player.animation_controllers.json` + attachable animations (`firstperson_pull`, `tp_*_block`, `fp_*_block`),
    // while charged crossbows (`arrow` / `firework`) swap models via Geyser V2 `match: charge_type`.
    let chosen_rc = if default_slot_seq.len() > 1 {
        rc_reg.register_baked_anim(
            "default",
            "af",
            &default_slot_seq,
            spec.default_anim_ticks_per_frame,
        )
    } else {
        rc_reg.register_static("default", "default")
    };

    let render_controllers: Vec<Value> = vec![json!(chosen_rc)];

    // Register pure static-numeric display animations in the pack's animation file (no `scripts.initialize`!)
    let is_shield = spec.kind == ItemKind::Shield;
    let anims = anim_reg.register(
        spec.display,
        spec.hide_fp_on_head,
        spec.model_span,
        spec.model_center,
        spec.normalize_firstperson,
        is_shield,
        spec.is_furniture,
    );

    let pre_anim: Vec<String> = vec![
        "v.main_hand = c.item_slot == 'main_hand';".into(),
        "v.off_hand = c.item_slot == 'off_hand';".into(),
        "v.head = c.item_slot == 'head';".into(),
        "v.is_enchanted = c.is_enchanted;".into(),
        "v.kz_t = q.has_property('kaizer:tint') ? q.property('kaizer:tint') : 0;".into(),
    ];

    let mut animations = Map::new();
    animations.insert("thirdperson_main_hand".into(), json!(anims.tp_main));
    animations.insert("thirdperson_off_hand".into(), json!(anims.tp_off));
    animations.insert("thirdperson_head".into(), json!(anims.tp_head));
    animations.insert("firstperson_main_hand".into(), json!(anims.fp_main));
    animations.insert("firstperson_off_hand".into(), json!(anims.fp_off));
    animations.insert("firstperson_head".into(), json!(anims.fp_head));

    let animate_list: Vec<Value> = if is_shield {
        // Bedrock's native `first_person_shield_block`, `shield_block_main_hand`, and `shield_block_off_hand`
        // (via `player.animation_controllers.json`) already animate the player's blocking arm in both 1st-person
        // and 3rd-person! Keeping clean slot-only conditions (never gating on `v.is_blocking = q.is_sneaking || ...`
        // in `1.10.0` attachable `pre_animation`) guarantees `firstperson_main_hand` & `firstperson_off_hand` ALWAYS run.
        vec![
            json!({ "thirdperson_main_hand": "v.main_hand && !c.is_first_person" }),
            json!({ "thirdperson_off_hand": "v.off_hand && !c.is_first_person" }),
            json!({ "thirdperson_head": "v.head && !c.is_first_person" }),
            json!({ "firstperson_main_hand": "v.main_hand && c.is_first_person" }),
            json!({ "firstperson_off_hand": "v.off_hand && c.is_first_person" }),
            json!({ "firstperson_head": "v.head && c.is_first_person" }),
        ]
    } else if matches!(spec.kind, ItemKind::Bow | ItemKind::Crossbow) {
        let fp_pull_id = anim_reg.register_firstperson_pull(
            spec.display,
            spec.model_span,
            spec.model_center,
            spec.normalize_firstperson,
            spec.kind == ItemKind::Crossbow,
        );
        animations.insert("firstperson_pull".into(), json!(fp_pull_id));
        vec![
            json!({ "thirdperson_main_hand": "v.main_hand && !c.is_first_person" }),
            json!({ "thirdperson_off_hand": "v.off_hand && !c.is_first_person" }),
            json!({ "thirdperson_head": "v.head && !c.is_first_person" }),
            json!({ "firstperson_main_hand": "v.main_hand && c.is_first_person && !q.is_using_item" }),
            json!({ "firstperson_pull": "v.main_hand && c.is_first_person && q.is_using_item" }),
            json!({ "firstperson_off_hand": "v.off_hand && c.is_first_person" }),
            json!({ "firstperson_head": "v.head && c.is_first_person" }),
        ]
    } else if spec.kind == ItemKind::Trident {
        let tp_raise = anim_reg.register_trident_tp_raise(spec.display, spec.throwing_display, false);
        let tp_raise_off = anim_reg.register_trident_tp_raise(spec.display, spec.throwing_display, true);
        let fp_raise = anim_reg.register_trident_fp_raise(
            spec.display,
            spec.model_span,
            spec.model_center,
            spec.normalize_firstperson,
        );
        animations.insert("tp_trident_raise".into(), json!(tp_raise));
        animations.insert("tp_trident_raise_off".into(), json!(tp_raise_off));
        animations.insert("fp_trident_raise".into(), json!(fp_raise));
        vec![
            json!({ "thirdperson_main_hand": "v.main_hand && !c.is_first_person && !q.is_using_item" }),
            json!({ "tp_trident_raise": "v.main_hand && !c.is_first_person && q.is_using_item" }),
            json!({ "thirdperson_off_hand": "v.off_hand && !c.is_first_person && !q.is_using_item" }),
            json!({ "tp_trident_raise_off": "v.off_hand && !c.is_first_person && q.is_using_item" }),
            json!({ "thirdperson_head": "v.head && !c.is_first_person" }),
            json!({ "firstperson_main_hand": "v.main_hand && c.is_first_person && !q.is_using_item" }),
            json!({ "fp_trident_raise": "v.main_hand && c.is_first_person && q.is_using_item" }),
            json!({ "firstperson_off_hand": "v.off_hand && c.is_first_person" }),
            json!({ "firstperson_head": "v.head && c.is_first_person" }),
        ]
    } else if spec.kind == ItemKind::Spear {
        let tp_charge = anim_reg.register_spear_tp_charge(spec.display, false);
        let tp_charge_off = anim_reg.register_spear_tp_charge(spec.display, true);
        let fp_charge = anim_reg.register_spear_fp_charge(
            spec.display,
            spec.model_span,
            spec.model_center,
            spec.normalize_firstperson,
        );
        animations.insert("tp_spear_charge".into(), json!(tp_charge));
        animations.insert("tp_spear_charge_off".into(), json!(tp_charge_off));
        animations.insert("fp_spear_charge".into(), json!(fp_charge));
        vec![
            json!({ "thirdperson_main_hand": "v.main_hand && !c.is_first_person && !q.is_using_item" }),
            json!({ "tp_spear_charge": "v.main_hand && !c.is_first_person && q.is_using_item" }),
            json!({ "thirdperson_off_hand": "v.off_hand && !c.is_first_person && !q.is_using_item" }),
            json!({ "tp_spear_charge_off": "v.off_hand && !c.is_first_person && q.is_using_item" }),
            json!({ "thirdperson_head": "v.head && !c.is_first_person" }),
            json!({ "firstperson_main_hand": "v.main_hand && c.is_first_person && !q.is_using_item" }),
            json!({ "fp_spear_charge": "v.main_hand && c.is_first_person && q.is_using_item" }),
            json!({ "firstperson_off_hand": "v.off_hand && c.is_first_person" }),
            json!({ "firstperson_head": "v.head && c.is_first_person" }),
        ]
    } else {
        vec![
            json!({ "thirdperson_main_hand": "v.main_hand && !c.is_first_person" }),
            json!({ "thirdperson_off_hand": "v.off_hand && !c.is_first_person" }),
            json!({ "thirdperson_head": "v.head && !c.is_first_person" }),
            json!({ "firstperson_main_hand": "v.main_hand && c.is_first_person" }),
            json!({ "firstperson_off_hand": "v.off_hand && c.is_first_person" }),
            json!({ "firstperson_head": "v.head && c.is_first_person" }),
        ]
    };

    json!({
        "format_version": "1.10.0",
        "minecraft:attachable": {
            "description": {
                "identifier": identifier,
                "materials": {
                    "default": mat_default,
                    "enchanted": mat_enchanted
                },
                "textures": Value::Object(textures),
                "geometry": Value::Object(geometries),
                "animations": Value::Object(animations),
                "scripts": {
                    "pre_animation": pre_anim,
                    "animate": animate_list
                },
                "render_controllers": render_controllers
            }
        }
    })
}

/// Build a Bedrock `format_version: "1.10.0"` custom armor attachable.
pub fn build_armor_player_attachable(
    ns: &str,
    bedrock_id: &str,
    slot: ArmorSlot,
    texture_path: &str,
    dyeable: bool,
) -> Value {
    let (mat_default, mat_enchanted) = if dyeable {
        ("armor_leather", "armor_leather_enchanted")
    } else {
        ("armor", "armor_enchanted")
    };
    json!({
        "format_version": "1.10.0",
        "minecraft:attachable": {
            "description": {
                "identifier": format!("{}:{}", ns, bedrock_id),
                "materials": {
                    "default": mat_default,
                    "enchanted": mat_enchanted
                },
                "textures": {
                    "default": texture_path,
                    "enchanted": "textures/misc/enchanted_actor_glint"
                },
                "geometry": {
                    "default": slot.bedrock_geometry()
                },
                "scripts": {
                    "parent_setup": format!("variable.{}_layer_visible = 0.0;", slot.bedrock_layer_visible_var())
                },
                "render_controllers": ["controller.render.armor"]
            }
        }
    })
}

/// Build a Bedrock `format_version: "1.10.0"` Elytra attachable.
pub fn build_elytra_attachable(ns: &str, bedrock_id: &str, wings_texture_path: &str) -> Value {
    json!({
        "format_version": "1.10.0",
        "minecraft:attachable": {
            "description": {
                "identifier": format!("{}:{}", ns, bedrock_id),
                "materials": {
                    "default": "elytra",
                    "enchanted": "elytra_glint"
                },
                "textures": {
                    "default": wings_texture_path,
                    "enchanted": "textures/misc/enchanted_item_glint"
                },
                "geometry": {
                    "default": "geometry.elytra"
                },
                "animations": {
                    "default_controller": "controller.animation.elytra.default",
                    "default": "animation.elytra.default",
                    "gliding": "animation.elytra.gliding",
                    "sneaking": "animation.elytra.sneaking",
                    "sleeping": "animation.elytra.sleeping",
                    "swimming": "animation.elytra.swimming"
                },
                "scripts": {
                    "parent_setup": "variable.chest_layer_visible = 0.0;",
                    "animate": ["default_controller"]
                },
                "render_controllers": ["controller.render.armor"]
            }
        }
    })
}

/// Normalize an armor item or equipment-layer stem by stripping slot/armor suffixes (with or without `_`).
fn normalize_armor_stem(raw: &str) -> String {
    let mut s = raw.rsplit([':', '/']).next().unwrap_or(raw).to_ascii_lowercase();
    for suf in [
        "_icon",
        "icon",
        "_helmet",
        "helmet",
        "_chestplate",
        "chestplate",
        "_leggings",
        "leggings",
        "_boots",
        "boots",
        "_armor",
        "armor",
        "_set",
    ] {
        if let Some(trimmed) = s.strip_suffix(suf) {
            if trimmed.len() >= 2 {
                s = trimmed.trim_matches('_').to_string();
            }
        }
    }
    s.trim_matches('_').to_string()
}

/// Match an armor item against discovered `ArmorLayerInfo` sets (explicit `equipment_asset`, normalized stem, or namespace match).
pub fn find_armor_layer<'a>(
    equipment_asset: Option<&str>,
    item_key: &str,
    model_ref: &str,
    layers: &'a std::collections::BTreeMap<String, ArmorLayerInfo>,
) -> Option<&'a ArmorLayerInfo> {
    if let Some(eq) = equipment_asset {
        if let Some(found) = layers.get(eq) {
            return Some(found);
        }
        let stem = eq.rsplit(':').next().unwrap_or(eq).to_ascii_lowercase();
        if let Some(found) = layers
            .values()
            .find(|l| l.asset_id.to_ascii_lowercase().ends_with(&stem))
        {
            return Some(found);
        }
    }

    let model_ns = model_ref
        .split_once(':')
        .map(|(ns, _)| ns.to_ascii_lowercase())
        .unwrap_or_default();
    let set_stem = normalize_armor_stem(if model_ref.is_empty() { item_key } else { model_ref });

    // 1. Exact or prefix match on normalized stems (handles both `foo_chestplate` and `foochestplate` -> `fooarmor`)
    if set_stem.len() >= 2 {
        let mut best: Option<(u8, &'a ArmorLayerInfo)> = None;
        for l in layers.values() {
            let l_low = l.asset_id.to_ascii_lowercase();
            let l_ns = l_low.split_once(':').map(|(ns, _)| ns).unwrap_or("");
            let l_stem = normalize_armor_stem(&l_low);
            if l_stem.len() < 2 {
                continue;
            }
            let same_ns = !model_ns.is_empty() && model_ns != "minecraft" && l_ns == model_ns;
            let score = if l_stem == set_stem && same_ns {
                4
            } else if l_stem == set_stem {
                3
            } else if (l_stem.starts_with(&set_stem) || set_stem.starts_with(&l_stem)) && same_ns {
                2
            } else if l_stem.starts_with(&format!("{}_", set_stem)) || set_stem.starts_with(&format!("{}_", l_stem)) {
                1
            } else {
                0
            };
            if score > 0 && best.map(|(bs, _)| score > bs).unwrap_or(true) {
                best = Some((score, l));
            }
        }
        if let Some((_, found)) = best {
            return Some(found);
        }
    }

    // 2. Fallback: same custom namespace (e.g. `my_pack:*` -> `my_pack:my_armor`)
    if !model_ns.is_empty() && model_ns != "minecraft" {
        let prefix = format!("{}:", model_ns);
        if let Some(found) = layers
            .values()
            .find(|l| l.asset_id.to_ascii_lowercase().starts_with(&prefix))
        {
            return Some(found);
        }
    }

    None
}

/// Build `animation_controllers/player.animation_controllers.json` extending Bedrock's vanilla
/// `controller.animation.player.root` so custom Bows, Crossbows, Shields, Tridents, and Spears trigger
/// Bedrock's native player arm-aiming, crossbow-holding/charging, shield-blocking, and trident-brandishing poses.
pub fn build_player_animation_controllers(
    bow_ids: &[String],
    crossbow_ids: &[String],
    shield_ids: &[String],
    trident_ids: &[String],
    spear_ids: &[String],
) -> Value {
    fn item_name_any_expr(slot: &str, vanilla: &str, custom_ids: &[String]) -> String {
        let mut all: Vec<&str> = Vec::with_capacity(1 + custom_ids.len());
        all.push(vanilla);
        for id in custom_ids {
            all.push(id.as_str());
        }
        let mut chunks: Vec<String> = Vec::new();
        for group in all.chunks(32) {
            let quoted: Vec<String> = group.iter().map(|s| format!("'{}'", s)).collect();
            chunks.push(format!(
                "query.is_item_name_any('{}', 0, {})",
                slot,
                quoted.join(", ")
            ));
        }
        if chunks.len() == 1 {
            chunks.remove(0)
        } else {
            format!("({})", chunks.join(" || "))
        }
    }

    fn custom_item_any_expr(slot: &str, custom_ids: &[String]) -> Option<String> {
        if custom_ids.is_empty() {
            return None;
        }
        let mut chunks: Vec<String> = Vec::new();
        for group in custom_ids.chunks(32) {
            let quoted: Vec<String> = group.iter().map(|s| format!("'{}'", s)).collect();
            chunks.push(format!(
                "query.is_item_name_any('{}', 0, {})",
                slot,
                quoted.join(", ")
            ));
        }
        if chunks.len() == 1 {
            Some(chunks.remove(0))
        } else {
            Some(format!("({})", chunks.join(" || ")))
        }
    }

    let is_bow_main = item_name_any_expr("slot.weapon.mainhand", "minecraft:bow", bow_ids);
    let is_xbow_main = item_name_any_expr("slot.weapon.mainhand", "minecraft:crossbow", crossbow_ids);
    let is_shield_main = item_name_any_expr("slot.weapon.mainhand", "minecraft:shield", shield_ids);
    let is_shield_off = item_name_any_expr("slot.weapon.offhand", "minecraft:shield", shield_ids);
    let is_trident_main = item_name_any_expr("slot.weapon.mainhand", "minecraft:trident", trident_ids);
    let is_spear_main_opt = custom_item_any_expr("slot.weapon.mainhand", spear_ids);

    let brandish_cond = if trident_ids.is_empty() {
        "variable.is_brandishing_spear".to_string()
    } else {
        format!("variable.is_brandishing_spear || ({} && q.is_using_item)", is_trident_main)
    };
    let mut use_item_cond = format!(
        "( variable.use_item_interval_progress > 0.0 ) || ( variable.use_item_startup_progress > 0.0 ) && !variable.is_brandishing_spear && !variable.is_holding_spyglass && !variable.is_tooting_goat_horn && !variable.is_using_brush && !{}",
        is_bow_main
    );
    if !trident_ids.is_empty() {
        use_item_cond.push_str(&format!(" && !{}", is_trident_main));
    }
    if let Some(ref sp_expr) = is_spear_main_opt {
        use_item_cond.push_str(&format!(" && !{}", sp_expr));
    }

    // Preserve Mojang Bedrock 1.21.130+ / 1.26.x vanilla melee-spear animations for all vanilla spears
    // (`minecraft:wooden_spear`..`minecraft:netherite_spear`) and 2D custom spears, while excluding
    // 3D custom spear attachables (`spear_ids`) so they don't double-rotate `rightitem` on top of
    // their own display/charge attachable animations. On older clients (<1.21.130), unknown
    // `variable.melee_spear_equipped` evaluates to 0.0 (false), remaining 100% backwards-compatible.
    let (
        melee_spear_ctrl_cond,
        fp_attack_cond,
        tp_attack_cond,
        tp_swim_cond,
        tp_swim_no_arm_cond,
        tp_crawl_cond,
        tp_crawl_no_arm_cond,
    ) = if let Some(ref sp_expr) = is_spear_main_opt {
        let vanilla_melee_spear = format!("variable.melee_spear_equipped && !({})", sp_expr);
        (
            vanilla_melee_spear.clone(),
            format!(
                "variable.attack_time > 0.0 && query.get_equipped_item_name != 'filled_map' && !({})",
                vanilla_melee_spear
            ),
            format!("variable.attack_time >= 0.0 && !({})", vanilla_melee_spear),
            format!("variable.swim_amount > 0.0 && !({})", vanilla_melee_spear),
            format!("variable.swim_amount > 0.0 && ({})", vanilla_melee_spear),
            format!("query.is_crawling && !({})", vanilla_melee_spear),
            format!("query.is_crawling && ({})", vanilla_melee_spear),
        )
    } else {
        (
            "variable.melee_spear_equipped".to_string(),
            "variable.attack_time > 0.0 && query.get_equipped_item_name != 'filled_map' && !variable.melee_spear_equipped".to_string(),
            "variable.attack_time >= 0.0 && !variable.melee_spear_equipped".to_string(),
            "variable.swim_amount > 0.0 && !variable.melee_spear_equipped".to_string(),
            "variable.swim_amount > 0.0 && variable.melee_spear_equipped".to_string(),
            "query.is_crawling && !variable.melee_spear_equipped".to_string(),
            "query.is_crawling && variable.melee_spear_equipped".to_string(),
        )
    };

    json!({
        "format_version": "1.10.0",
        "animation_controllers": {
            "controller.animation.player.crossbow": {
                "initial_state": "default",
                "states": {
                    "default": {
                        "transitions": [
                            { "hold": "query.item_is_charged" },
                            { "charge": "query.item_remaining_use_duration > 0.0" }
                        ]
                    },
                    "charge": {
                        "animations": ["third_person_crossbow_equipped"],
                        "transitions": [
                            { "default": format!("!{} || (query.item_remaining_use_duration <= 0.0 && !query.item_is_charged)", is_xbow_main) },
                            { "hold": "query.item_is_charged" }
                        ]
                    },
                    "hold": {
                        "animations": ["crossbow_hold"],
                        "transitions": [
                            { "default": format!("!{} || (query.item_remaining_use_duration <= 0.0 && !query.item_is_charged)", is_xbow_main) },
                            { "charge": "query.item_remaining_use_duration > 0.0" }
                        ]
                    }
                }
            },
            "controller.animation.player.root": {
                "initial_state": "first_person",
                "states": {
                    "first_person": {
                        "animations": [
                            "first_person_base_pose",
                            "first_person_breathing_bob",
                            { "first_person_swap_item": "!query.blocking" },
                            { "first_person_shield_block": "query.blocking" },
                            { "first_person_attack_controller": fp_attack_cond },
                            { "first_person_empty_hand": "query.get_equipped_item_name(0, 1) != 'filled_map'" },
                            { "first_person_walk": "variable.bob_animation" },
                            { "first_person_map_controller": "query.get_equipped_item_name(0, 1) == 'filled_map' || query.get_equipped_item_name('off_hand') == 'filled_map'" },
                            { "first_person_crossbow_equipped": format!("{} && variable.item_use_normalized > 0.0 && variable.item_use_normalized < 1.0", is_xbow_main) },
                            { "first_person_melee_spear_controller": melee_spear_ctrl_cond }
                        ],
                        "transitions": [
                            { "paperdoll": "variable.is_paperdoll" },
                            { "map_player": "variable.map_face_icon" },
                            { "third_person": "!variable.is_first_person" }
                        ]
                    },
                    "map_player": {
                        "transitions": [
                            { "paperdoll": "variable.is_paperdoll" },
                            { "first_person": "variable.is_first_person" },
                            { "third_person": "!variable.map_face_icon && !variable.is_first_person" }
                        ]
                    },
                    "paperdoll": {
                        "animations": ["humanoid_base_pose", "look_at_target_ui", "move.arms", "move.legs", "cape"],
                        "transitions": [
                            { "first_person": "!variable.is_paperdoll && variable.is_first_person" },
                            { "map_player": "variable.map_face_icon" },
                            { "third_person": "!variable.is_paperdoll && !variable.is_first_person" }
                        ]
                    },
                    "third_person": {
                        "animations": [
                            "humanoid_base_pose",
                            { "look_at_target": "!query.is_sleeping && !query.is_emoting" },
                            "move.arms",
                            "move.legs",
                            "cape",
                            { "riding.root": "query.is_riding" },
                            { "riding.arms": "query.is_riding" },
                            { "riding.legs": "query.is_riding" },
                            "holding",
                            { "brandish_spear": brandish_cond },
                            { "holding_spyglass": "variable.is_holding_spyglass" },
                            { "charging": "query.is_charging" },
                            { "sneaking": "query.is_sneaking && !query.is_sleeping" },
                            { "bob": "!variable.is_holding_spyglass && !variable.is_tooting_goat_horn && !variable.is_using_brush" },
                            { "damage_nearby_mobs": "variable.damage_nearby_mobs" },
                            { "swimming": tp_swim_cond },
                            { "swimming.no_right_arm": tp_swim_no_arm_cond },
                            { "swimming.legs": "variable.swim_amount > 0.0" },
                            { "crawling": tp_crawl_cond },
                            { "crawling.no_right_arm": tp_crawl_no_arm_cond },
                            { "crawling.legs": "query.is_crawling" },
                            { "use_item_progress": use_item_cond },
                            { "sleeping": "query.is_sleeping && query.is_alive" },
                            { "attack.positions": tp_attack_cond },
                            { "attack.rotations": tp_attack_cond },
                            { "shield_block_main_hand": format!("query.blocking && !{} && {}", is_shield_off, is_shield_main) },
                            { "shield_block_off_hand": format!("query.blocking && {}", is_shield_off) },
                            { "crossbow_controller": is_xbow_main },
                            { "third_person_bow_equipped": format!("{} && q.is_using_item", is_bow_main) },
                            { "tooting_goat_horn": "variable.is_tooting_goat_horn" },
                            { "holding_brush": "query.get_equipped_item_name == 'brush'" },
                            { "brushing": "variable.is_using_brush" },
                            { "holding_heavy_core": "query.is_item_name_any('slot.weapon.mainhand', 'minecraft:heavy_core')" },
                            { "third_person_melee_spear_controller": melee_spear_ctrl_cond }
                        ],
                        "transitions": [
                            { "paperdoll": "variable.is_paperdoll" },
                            { "first_person": "variable.is_first_person" },
                            { "map_player": "variable.map_face_icon" }
                        ]
                    }
                }
            }
        }
    })
}

/// Build `animations/player.first_person.animation.json`:
/// - `attack_rotation` / `vr_attack_rotation`: proper downward-forward Minecraft weapon slash for 3D swords/axes/tools
/// - `shield_block`: smooth 0.12s 1st-person blocking raise for custom shields in either main hand (`rightarm`)
///   or offhand (`leftarm`), triggered by Bedrock's native `{ "first_person_shield_block": "query.blocking" }`!
pub fn build_player_first_person_animations(shield_ids: &[String]) -> Value {
    fn custom_any(slot: &str, ids: &[String]) -> String {
        let mut chunks: Vec<String> = Vec::new();
        for group in ids.chunks(32) {
            let quoted: Vec<String> = group.iter().map(|s| format!("'{}'", s)).collect();
            chunks.push(format!(
                "query.is_item_name_any('{}', 0, {})",
                slot,
                quoted.join(", ")
            ));
        }
        if chunks.len() == 1 {
            chunks.remove(0)
        } else {
            format!("({})", chunks.join(" || "))
        }
    }

    let mut anims = Map::new();
    anims.insert(
        "animation.player.first_person.attack_rotation".into(),
        json!({
            "loop": true,
            "bones": {
                "rightarm": {
                    "position": [
                        "math.sin(variable.attack_time * 180.0) * -12.0",
                        "math.sin((1.0 - variable.attack_time) * (1.0 - variable.attack_time) * 200.0) * 8.0 - variable.attack_time * 10.0",
                        "math.sin(variable.attack_time * 150.0) * 3.0"
                    ],
                    "rotation": [
                        "math.sin((1.0 - variable.attack_time) * (1.0 - variable.attack_time) * 250.0) * -50.0",
                        "math.sin((1.0 - variable.attack_time) * (1.0 - variable.attack_time) * 250.0) * 80.0",
                        "math.sin((1.0 - variable.attack_time) * (1.0 - variable.attack_time) * 250.0) * -30.0"
                    ]
                }
            }
        }),
    );
    anims.insert(
        "animation.player.first_person.vr_attack_rotation".into(),
        json!({
            "loop": true,
            "bones": {
                "rightarm": {
                    "position": [
                        "6.0 * math.sin(variable.attack_time * 130.0)",
                        "(math.sin((1.0 - variable.attack_time) * (1.0 - variable.attack_time) * 190.0) - 0.7) * 9.0 + 5.0",
                        "math.sin(variable.attack_time * 130.0) * 14.0"
                    ],
                    "rotation": [
                        "32.0 * math.sin(variable.attack_time * -170.0 - 45.0) * 1.4",
                        "15.0 * math.sin(variable.attack_time * 160.0)",
                        "28.0 * math.sin(variable.attack_time * 190.0 + 25.0) * 1.3"
                    ]
                }
            }
        }),
    );

    if !shield_ids.is_empty() {
        let is_off = custom_any("slot.weapon.offhand", shield_ids);
        let is_main = custom_any("slot.weapon.mainhand", shield_ids);
        let main_only = format!("({} && !{})", is_main, is_off);
        anims.insert(
            "animation.player.first_person.shield_block".into(),
            json!({
                "loop": "hold_on_last_frame",
                "animation_length": 0.12,
                "bones": {
                    "rightarm": {
                        "position": {
                            "0.0": [0.0, 0.0, 0.0],
                            "0.12": [
                                format!("{} ? -6.5 : 0.0", main_only),
                                format!("{} ? 5.5 : 0.0", main_only),
                                format!("{} ? 2.0 : 0.0", main_only)
                            ]
                        },
                        "rotation": {
                            "0.0": [0.0, 0.0, 0.0],
                            "0.12": [
                                format!("{} ? -8.0 : 0.0", main_only),
                                format!("{} ? 12.0 : 0.0", main_only),
                                format!("{} ? 14.0 : 0.0", main_only)
                            ]
                        }
                    },
                    "leftarm": {
                        "position": {
                            "0.0": [0.0, 0.0, 0.0],
                            "0.12": [
                                format!("{} ? 5.5 : 0.0", is_off),
                                format!("{} ? 4.5 : 0.0", is_off),
                                format!("{} ? -2.0 : 0.0", is_off)
                            ]
                        },
                        "rotation": {
                            "0.0": [0.0, 0.0, 0.0],
                            "0.12": [
                                0.0,
                                format!("{} ? 10.0 : 0.0", is_off),
                                format!("{} ? -12.0 : 0.0", is_off)
                            ]
                        }
                    }
                }
            }),
        );
    }

    json!({
        "format_version": "1.8.0",
        "animations": Value::Object(anims)
    })
}

fn r4(v: f32) -> f64 {
    let out = ((v as f64) * 10000.0).round() / 10000.0;
    if out == 0.0 {
        0.0
    } else {
        out
    }
}
