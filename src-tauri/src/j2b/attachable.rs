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
    /// Pose inside `kaizer:item_display` (Java item displays): `tp_m` with no hand transform.
    pub tp_display: String,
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
        let tp_display = self.insert_thirdperson("tp_m", &identity, false);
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
            tp_display,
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

    // `kaizer:mode` exists only on `kaizer:item_display`, the stand-in for Java item displays
    // (furniture, floating items). Java draws those with no hand transform, so they get `tp_display`.
    let pre_anim: Vec<String> = vec![
        "v.kz_disp = q.has_property('kaizer:mode');".into(),
        "v.main_hand = c.item_slot == 'main_hand' && !v.kz_disp;".into(),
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
    animations.insert("thirdperson_display".into(), json!(anims.tp_display));

    let mut animate_list: Vec<Value> = if is_shield {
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
    animate_list.push(json!({ "thirdperson_display": "v.kz_disp && c.item_slot == 'main_hand'" }));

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

/// Build a Bedrock `format_version: "1.10.0"` Elytra attachable (static 2D wings texture).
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
                    "enchanted": "textures/misc/enchanted_actor_glint"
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

/// Build an animated Bedrock Elytra attachable + render controller for a single custom item ID
/// (used when other Bedrock players receive the custom item directly via `MobArmorEquipmentPacket`).
pub fn build_animated_elytra_attachable(
    ns: &str,
    bedrock_id: &str,
    frame_paths: &[String],
    ticks_per_frame: u32,
) -> (Value, String, Value) {
    let mut textures = Map::new();
    let mut skin_refs = Vec::with_capacity(frame_paths.len());
    for (i, path) in frame_paths.iter().enumerate() {
        let k = if i == 0 { "default".to_string() } else { format!("f{}", i) };
        textures.insert(k.clone(), json!(path));
        skin_refs.push(json!(format!("Texture.{}", k)));
    }
    textures.insert("enchanted".into(), json!("textures/misc/enchanted_actor_glint"));

    let n = frame_paths.len().max(1);
    let fps = 20.0 / (ticks_per_frame.max(1) as f64);
    let rc_id = format!("controller.render.{}.ew_{}", ns, bedrock_id);

    let att = json!({
        "format_version": "1.10.0",
        "minecraft:attachable": {
            "description": {
                "identifier": format!("{}:{}", ns, bedrock_id),
                "materials": {
                    "default": "elytra",
                    "enchanted": "elytra_glint"
                },
                "textures": Value::Object(textures),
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
                    "pre_animation": [
                        format!("v.kz_ef = math.mod(math.floor(q.life_time * {:.4}), {});", fps, n)
                    ],
                    "animate": ["default_controller"]
                },
                "render_controllers": [rc_id]
            }
        }
    });

    let rc = json!({
        "format_version": "1.10.0",
        "render_controllers": {
            rc_id.clone(): {
                "arrays": {
                    "textures": {
                        "Array.skins": Value::Array(skin_refs)
                    }
                },
                "geometry": "Geometry.default",
                "materials": [
                    { "*": "variable.is_enchanted ? Material.enchanted : Material.default" }
                ],
                "textures": [
                    "Array.skins[v.kz_ef]",
                    "Texture.enchanted"
                ]
            }
        }
    });

    (att, rc_id, rc)
}

/// Entry registered into the overridden vanilla `attachables/elytra.json` and `kaizer_elytras.json`.
/// Index `id` is 1-based (`0` is always reserved for vanilla `minecraft:elytra`).
#[derive(Debug, Clone)]
pub struct ElytraOverrideEntry {
    pub id: u32,
    pub key: String,
    pub item_model: Option<String>,
    pub equipment_asset: Option<String>,
    pub custom_model_data: Option<i64>,
    pub base_item: String,
    /// Texture path(s) for this Elytra (1 entry for static, N entries for animated wings/3D sheets).
    pub frame_textures: Vec<String>,
    pub ticks_per_frame: u32,
    /// Optional custom 3D worn-elytra geometry identifier (`None` = vanilla `geometry.elytra`).
    pub custom_geo_id: Option<String>,
    /// Optional 2D item icon texture path (without `.png`) for displaying in the chestplate armor slot UI.
    pub icon_texture: Option<String>,
}

/// Build the overridden vanilla `attachables/elytra.json` (`identifier: "minecraft:elytra"`)
/// and `render_controllers/kaizer_elytra.render_controllers.json` driven by the official Geyser
/// player entity property `kaizer:elytra` (`0` = vanilla elytra, `1..=N` = custom 2D/animated/3D elytras).
///
/// Uses ONE single render controller so Bedrock animates every bone and frame cleanly in F5 self-view,
/// inventory character preview, and other players' view while keeping 100% native Bedrock gliding.
pub fn build_vanilla_elytra_override(entries: &[ElytraOverrideEntry]) -> (Value, Value) {
    let max_id = entries.iter().map(|e| e.id).max().unwrap_or(0);

    let mut textures = Map::new();
    textures.insert("default".into(), json!("textures/models/armor/elytra"));
    textures.insert("enchanted".into(), json!("textures/misc/enchanted_actor_glint"));

    let mut geometries = Map::new();
    geometries.insert("default".into(), json!("geometry.elytra"));

    // Array.skins[0..=max_id]: index 0 = vanilla, index k = entry k's frame 0
    // Array.geos[0..=max_id]:  index 0 = vanilla geometry.elytra, index k = Geometry.default or Geometry.e<k>
    let mut skin_array: Vec<Value> = vec![json!("Texture.default"); (max_id as usize) + 1];
    let mut geo_array: Vec<Value> = vec![json!("Geometry.default"); (max_id as usize) + 1];

    // Pre-animation MoLang:
    //   v.kz_e  = clamped integer property kaizer:elytra in [0, max_id] (defaults safely to 0 if unregistered)
    //   v.kz_et = skin array index (equals v.kz_e for all static entries; overridden per animated entry)
    let mut pre_anim: Vec<String> = vec![
        format!("v.kz_e = math.clamp(math.floor(q.property('kaizer:elytra')), 0, {});", max_id),
        "v.kz_et = v.kz_e;".into(),
    ];

    // First populate slot 1..=max_id (frame 0 + geometry)
    for e in entries {
        let idx = e.id as usize;
        if let Some(first_tex) = e.frame_textures.first() {
            let tkey = format!("e{}", e.id);
            textures.insert(tkey.clone(), json!(first_tex));
            skin_array[idx] = json!(format!("Texture.{}", tkey));
        }
        if let Some(ref gid) = e.custom_geo_id {
            let gkey = format!("e{}", e.id);
            geometries.insert(gkey.clone(), json!(gid));
            geo_array[idx] = json!(format!("Geometry.{}", gkey));
        }
    }

    // Then append contiguous frame blocks for animated elytras so pre_animation computes
    // `base + math.mod(math.floor(q.life_time * fps), N)` in a single expression.
    for e in entries {
        if e.frame_textures.len() <= 1 {
            continue;
        }
        let base_idx = skin_array.len();
        let n = e.frame_textures.len();
        for (fi, fpath) in e.frame_textures.iter().enumerate() {
            if fi == 0 {
                // Reuse Texture.e<id> so we don't duplicate keys
                skin_array.push(json!(format!("Texture.e{}", e.id)));
            } else {
                let fkey = format!("e{}_{}", e.id, fi);
                textures.insert(fkey.clone(), json!(fpath));
                skin_array.push(json!(format!("Texture.{}", fkey)));
            }
        }
        let fps = 20.0 / (e.ticks_per_frame.max(1) as f64);
        pre_anim.push(format!(
            "v.kz_et = (v.kz_e == {}) ? ({} + math.mod(math.floor(q.life_time * {:.4}), {})) : v.kz_et;",
            e.id, base_idx, fps, n
        ));
    }

    let att = json!({
        "format_version": "1.10.0",
        "minecraft:attachable": {
            "description": {
                "identifier": "minecraft:elytra",
                "materials": {
                    "default": "elytra",
                    "enchanted": "elytra_glint"
                },
                "textures": Value::Object(textures),
                "geometry": Value::Object(geometries),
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
                    "pre_animation": pre_anim,
                    "animate": ["default_controller"]
                },
                "render_controllers": ["controller.render.kaizer_elytra"]
            }
        }
    });

    let rc = json!({
        "format_version": "1.10.0",
        "render_controllers": {
            "controller.render.kaizer_elytra": {
                "arrays": {
                    "textures": {
                        "Array.skins": Value::Array(skin_array)
                    },
                    "geometries": {
                        "Array.geos": Value::Array(geo_array)
                    }
                },
                "geometry": "Array.geos[v.kz_e]",
                "materials": [
                    { "*": "variable.is_enchanted ? Material.enchanted : Material.default" }
                ],
                "textures": [
                    "Array.skins[v.kz_et]",
                    "Texture.enchanted"
                ]
            }
        }
    });

    (att, rc)
}

/// Start of the chest-slot Elytra marker. Colour codes only: the J2B tooltip header uses digit codes alone, so
/// the two never match each other.
pub const ELYTRA_MARKER_PREFIX: &str = "§e§c§e§c";

/// Format the 0-width invisible Bedrock UI marker for a 1-based custom Elytra ID (`1..=4095`):
/// [`ELYTRA_MARKER_PREFIX`] + the ID as 3 hex digits, each one a `§` colour code.
/// Geyser 2.12 writes item names with `BedrockStyleWriter`, which drops every code except Java colours and
/// `k l o` (the old `§z§y§w..` letters vanished there, and the custom slot icon with them); colour codes in an
/// undecorated text pass through as they are. Matches `BedrockElytraBridge.encodeMarker(id)` in `KaizerCore`.
pub fn elytra_ui_marker(id: u32) -> String {
    let mut out = String::from(ELYTRA_MARKER_PREFIX);
    for c in format!("{:03x}", id & 0xFFF).chars() {
        out.push('§');
        out.push(c);
    }
    out
}

/// Build `ui/ui_common.json` override that swaps the chestplate armor slot's 2D icon from vanilla
/// gray `minecraft:elytra` to each custom Elytra's real icon whenever `KaizerCore`'s
/// `BedrockElytraBridge` tags slot 6 with its invisible `§z§y...` marker.
///
/// Only activates on `$item_collection_name = 'armor_items'` so hotbar/chests/menus have zero overhead,
/// works identically on Classic PC, Pocket/Mobile, and Recipe Book inventories, and keeps the
/// durability bar rendering on top of the custom icon while preserving 100% native Bedrock gliding.
pub fn build_elytra_slot_ui_json(entries: &[ElytraOverrideEntry]) -> Option<Value> {
    let with_icons: Vec<&ElytraOverrideEntry> = entries
        .iter()
        .filter(|e| e.icon_texture.is_some())
        .collect();
    if with_icons.is_empty() {
        return None;
    }

    let mut controls: Vec<Value> = Vec::with_capacity(with_icons.len() + 1);
    // Wrap `common.item_renderer` inside a panel with direct `#visible` bindings so Bedrock hides
    // the gray vanilla `minecraft:elytra` cleanly behind the custom icon without touching vanilla bindings.
    controls.push(json!({
        "kz_vanilla_wrap": {
            "type": "panel",
            "size": "$item_renderer_size",
            "bindings": [
                {
                    "binding_type": "collection",
                    "binding_collection_name": "$item_collection_name",
                    "binding_name": "#hover_text"
                },
                {
                    "binding_type": "view",
                    "source_property_name": format!("((#hover_text - '{}') = #hover_text)", ELYTRA_MARKER_PREFIX),
                    "target_property_name": "#visible"
                }
            ],
            "controls": [
                {
                    "kz_vanilla_item@common.item_renderer": {}
                }
            ]
        }
    }));

    for e in with_icons {
        let Some(ref icon_tex) = e.icon_texture else { continue };
        let marker = elytra_ui_marker(e.id);
        controls.push(json!({
            format!("kz_elytra_icon_{}", e.id): {
                "type": "image",
                "texture": icon_tex,
                "size": [16, 16],
                "layer": 5,
                "anchor_from": "center",
                "anchor_to": "center",
                "bilinear": false,
                "bindings": [
                    {
                        "binding_type": "collection",
                        "binding_collection_name": "$item_collection_name",
                        "binding_name": "#hover_text"
                    },
                    {
                        "binding_type": "view",
                        "source_property_name": format!("(not ((#hover_text - '{}') = #hover_text))", marker),
                        "target_property_name": "#visible"
                    }
                ]
            }
        }));
    }

    Some(json!({
        "namespace": "common",
        "container_item": {
            "modifications": [
                {
                    "array_name": "variables",
                    "operation": "insert_back",
                    "value": [
                        {
                            "requires": "($item_collection_name = 'armor_items')",
                            "$item_renderer": "common.kz_elytra_item_renderer"
                        }
                    ]
                }
            ]
        },
        "kz_elytra_item_renderer": {
            "type": "panel",
            "size": "$item_renderer_size",
            "controls": Value::Array(controls)
        }
    }))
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
    has_2d_spears: bool,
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
    if has_2d_spears {
        use_item_cond.push_str(" && !v.kz_spear_2d");
    }
    if !trident_ids.is_empty() {
        use_item_cond.push_str(&format!(" && !{}", is_trident_main));
    }
    if let Some(ref sp_expr) = is_spear_main_opt {
        use_item_cond.push_str(&format!(" && !{}", sp_expr));
    }

    // Preserve Mojang Bedrock 1.21.130+ / 1.26.x vanilla melee-spear animations for all vanilla spears
    // (`minecraft:wooden_spear`..`minecraft:netherite_spear`), route 2D custom spears (`v.kz_spear_2d`)
    // through `kz_spear_2d_*` player controllers so spin/charge/stab animations run with exact tier timings,
    // and exclude 3D custom spear attachables (`spear_ids`) so they don't double-rotate `rightitem`.
    let (
        melee_spear_ctrl_cond,
        fp_attack_cond,
        tp_attack_cond,
        tp_swim_cond,
        tp_swim_no_arm_cond,
        tp_crawl_cond,
        tp_crawl_no_arm_cond,
    ) = match (is_spear_main_opt.as_deref(), has_2d_spears) {
        (Some(sp_expr), true) => {
            let vanilla_melee_spear = format!("variable.melee_spear_equipped && !v.kz_spear_2d && !({})", sp_expr);
            let any_melee_spear = format!("(variable.melee_spear_equipped || v.kz_spear_2d) && !({})", sp_expr);
            (
                vanilla_melee_spear,
                format!(
                    "variable.attack_time > 0.0 && query.get_equipped_item_name != 'filled_map' && !({})",
                    any_melee_spear
                ),
                format!("variable.attack_time >= 0.0 && !({})", any_melee_spear),
                format!("variable.swim_amount > 0.0 && !({})", any_melee_spear),
                format!("variable.swim_amount > 0.0 && ({})", any_melee_spear),
                format!("query.is_crawling && !({})", any_melee_spear),
                format!("query.is_crawling && ({})", any_melee_spear),
            )
        }
        (Some(sp_expr), false) => {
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
        }
        (None, true) => (
            "variable.melee_spear_equipped && !v.kz_spear_2d".to_string(),
            "variable.attack_time > 0.0 && query.get_equipped_item_name != 'filled_map' && !variable.melee_spear_equipped && !v.kz_spear_2d".to_string(),
            "variable.attack_time >= 0.0 && !variable.melee_spear_equipped && !v.kz_spear_2d".to_string(),
            "variable.swim_amount > 0.0 && !variable.melee_spear_equipped && !v.kz_spear_2d".to_string(),
            "variable.swim_amount > 0.0 && (variable.melee_spear_equipped || v.kz_spear_2d)".to_string(),
            "query.is_crawling && !variable.melee_spear_equipped && !v.kz_spear_2d".to_string(),
            "query.is_crawling && (variable.melee_spear_equipped || v.kz_spear_2d)".to_string(),
        ),
        (None, false) => (
            "variable.melee_spear_equipped".to_string(),
            "variable.attack_time > 0.0 && query.get_equipped_item_name != 'filled_map' && !variable.melee_spear_equipped".to_string(),
            "variable.attack_time >= 0.0 && !variable.melee_spear_equipped".to_string(),
            "variable.swim_amount > 0.0 && !variable.melee_spear_equipped".to_string(),
            "variable.swim_amount > 0.0 && variable.melee_spear_equipped".to_string(),
            "query.is_crawling && !variable.melee_spear_equipped".to_string(),
            "query.is_crawling && variable.melee_spear_equipped".to_string(),
        ),
    };

    let mut fp_anims = vec![
        json!("first_person_base_pose"),
        json!("first_person_breathing_bob"),
        json!({ "first_person_swap_item": "!query.blocking" }),
        json!({ "first_person_shield_block": "query.blocking" }),
        json!({ "first_person_attack_controller": fp_attack_cond }),
        json!({ "first_person_empty_hand": "query.get_equipped_item_name(0, 1) != 'filled_map'" }),
        json!({ "first_person_walk": "variable.bob_animation" }),
        json!({ "first_person_map_controller": "query.get_equipped_item_name(0, 1) == 'filled_map' || query.get_equipped_item_name('off_hand') == 'filled_map'" }),
        json!({ "first_person_crossbow_equipped": format!("{} && variable.item_use_normalized > 0.0 && variable.item_use_normalized < 1.0", is_xbow_main) }),
        json!({ "first_person_melee_spear_controller": melee_spear_ctrl_cond }),
    ];
    if has_2d_spears {
        fp_anims.push(json!({ "kz_spear_2d_first_person_controller": "v.kz_spear_2d" }));
    }

    let mut tp_anims = vec![
        json!("humanoid_base_pose"),
        json!({ "look_at_target": "!query.is_sleeping && !query.is_emoting" }),
        json!("move.arms"),
        json!("move.legs"),
        json!("cape"),
        json!({ "riding.root": "query.is_riding" }),
        json!({ "riding.arms": "query.is_riding" }),
        json!({ "riding.legs": "query.is_riding" }),
        json!("holding"),
        json!({ "brandish_spear": brandish_cond }),
        json!({ "holding_spyglass": "variable.is_holding_spyglass" }),
        json!({ "charging": "query.is_charging" }),
        json!({ "sneaking": "query.is_sneaking && !query.is_sleeping" }),
        json!({ "bob": "!variable.is_holding_spyglass && !variable.is_tooting_goat_horn && !variable.is_using_brush" }),
        json!({ "damage_nearby_mobs": "variable.damage_nearby_mobs" }),
        json!({ "swimming": tp_swim_cond }),
        json!({ "swimming.no_right_arm": tp_swim_no_arm_cond }),
        json!({ "swimming.legs": "variable.swim_amount > 0.0" }),
        json!({ "crawling": tp_crawl_cond }),
        json!({ "crawling.no_right_arm": tp_crawl_no_arm_cond }),
        json!({ "crawling.legs": "query.is_crawling" }),
        json!({ "use_item_progress": use_item_cond }),
        json!({ "sleeping": "query.is_sleeping && query.is_alive" }),
        json!({ "attack.positions": tp_attack_cond }),
        json!({ "attack.rotations": tp_attack_cond }),
        json!({ "shield_block_main_hand": format!("query.blocking && !{} && {}", is_shield_off, is_shield_main) }),
        json!({ "shield_block_off_hand": format!("query.blocking && {}", is_shield_off) }),
        json!({ "crossbow_controller": is_xbow_main }),
        json!({ "third_person_bow_equipped": format!("{} && q.is_using_item", is_bow_main) }),
        json!({ "tooting_goat_horn": "variable.is_tooting_goat_horn" }),
        json!({ "holding_brush": "query.get_equipped_item_name == 'brush'" }),
        json!({ "brushing": "variable.is_using_brush" }),
        json!({ "holding_heavy_core": "query.is_item_name_any('slot.weapon.mainhand', 'minecraft:heavy_core')" }),
        json!({ "third_person_melee_spear_controller": melee_spear_ctrl_cond }),
    ];
    if has_2d_spears {
        tp_anims.push(json!({ "kz_spear_2d_third_person_controller": "v.kz_spear_2d" }));
    }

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
                        "animations": fp_anims,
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
                        "animations": tp_anims,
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

/// Build a Bedrock `format_version: "1.10.0"` attachable for a 2D custom Spear (`ItemKind::Spear`,
/// `kaizer:spear_2d` tag) using the 32x32 `texture_meshes` spear geometry and vanilla-matching
/// hold / spin-charge / jab / kinetic-hit-recoil animations (100% pure Resource Pack, zero extension).
pub fn build_2d_spear_attachable(ns: &str, bedrock_id: &str, texture_path: &str) -> Value {
    json!({
        "format_version": "1.10.0",
        "minecraft:attachable": {
            "description": {
                "identifier": format!("{}:{}", ns, bedrock_id),
                "materials": {
                    "default": "entity_alphatest",
                    "enchanted": "entity_alphatest_glint"
                },
                "textures": {
                    "default": texture_path,
                    "enchanted": "textures/misc/enchanted_actor_glint"
                },
                "geometry": {
                    "default": "geometry.kaizer.spear_2d"
                },
                "animations": {
                    "held_controller": "controller.animation.kz_spear_2d.held",
                    "hit_controller": "controller.animation.kz_spear_2d.hit",
                    "held_first_person": "animation.kz_spear_2d.held_first_person",
                    "held_third_person": "animation.kz_spear_2d.held_third_person",
                    "hit": "animation.kz_spear_2d.hit"
                },
                "scripts": {
                    "pre_animation": [
                        "v.is_enchanted = c.is_enchanted;"
                    ],
                    "animate": [
                        "held_controller",
                        "hit_controller"
                    ]
                },
                "render_controllers": [
                    "controller.render.kz_spear_2d"
                ]
            }
        }
    })
}

/// Build the shared pure-Resource-Pack files for 2D custom Spears (Bedrock 1.21.130+ / 1.26.x):
/// - `models/entity/kz_spear_2d.geo.json` (32x32 `texture_meshes` spear blade)
/// - `render_controllers/kz_spear_2d.render_controllers.json` (glint-aware spear renderer)
/// - `animations/kz_spear_2d.held.json` & `animation_controllers/kz_spear_2d.held.json`
/// - `animations/kz_spear_2d.player.json` & `animation_controllers/kz_spear_2d.player.json`
/// - `entity/player.entity.json` (computes exact vanilla Mojang spear hold/spin/sway/lower/stab public variables)
pub fn build_2d_spear_pack_files() -> Vec<(String, Value)> {
    let spear_geo = json!({
        "format_version": "1.16.0",
        "minecraft:geometry": [
            {
                "description": {
                    "identifier": "geometry.kaizer.spear_2d",
                    "texture_width": 32.0,
                    "texture_height": 32.0
                },
                "bones": [
                    {
                        "name": "spear",
                        "binding": "c.item_slot == 'head' ? 'head' : q.item_slot_to_bone_name(c.item_slot)",
                        "texture_meshes": [
                            {
                                "local_pivot": [0.0, 0.5, 0.0],
                                "rotation": [0.0, -45.0, 90.0],
                                "use_pixel_depth": false,
                                "texture": "default"
                            }
                        ]
                    }
                ]
            }
        ]
    });

    let spear_rc = json!({
        "format_version": "1.10.0",
        "render_controllers": {
            "controller.render.kz_spear_2d": {
                "geometry": "Geometry.default",
                "materials": [
                    { "*": "variable.is_enchanted ? Material.enchanted : Material.default" }
                ],
                "textures": [
                    "Texture.default",
                    "Texture.enchanted"
                ]
            }
        }
    });

    let held_anims = json!({
        "format_version": "1.10.0",
        "animations": {
            "animation.kz_spear_2d.held_first_person": {
                "loop": true,
                "bones": {
                    "spear": {
                        "position": [0.0, 24.0, -27.0],
                        "rotation": [
                            0.0,
                            0.0,
                            "-20.0 + c.owning_entity->v.fp_melee_spear_use_attachable_rotation_z + c.owning_entity->v.fp_melee_spear_attack_attachable_rotation_z"
                        ]
                    }
                }
            },
            "animation.kz_spear_2d.held_third_person": {
                "loop": true,
                "bones": {
                    "spear": {
                        "position": [
                            0.0,
                            24.0,
                            "-27.0 + c.owning_entity->v.tp_melee_spear_attack_attachable_position_z"
                        ],
                        "rotation": [
                            0.0,
                            0.0,
                            "-c.owning_entity->v.tp_melee_spear_use_attachable_rotation_z"
                        ]
                    }
                }
            },
            "animation.kz_spear_2d.hit": {
                "loop": false,
                "animation_length": 0.5,
                "override_previous_animation": false,
                "bones": {
                    "spear": {
                        "position": {
                            "0.0": [0.0, 0.0, 0.0],
                            "0.05": [0.0, 0.0, 1.5],
                            "0.1": [0.0, 0.0, 7.5],
                            "0.2": [0.0, 0.0, 6.0],
                            "0.5": [0.0, 0.0, 0.0]
                        }
                    }
                }
            }
        }
    });

    let held_ac = json!({
        "format_version": "1.10.0",
        "animation_controllers": {
            "controller.animation.kz_spear_2d.held": {
                "initial_state": "first_person",
                "states": {
                    "first_person": {
                        "animations": ["held_first_person"],
                        "transitions": [
                            { "third_person": "!c.is_first_person" }
                        ]
                    },
                    "third_person": {
                        "animations": ["held_third_person"],
                        "transitions": [
                            { "first_person": "c.is_first_person" }
                        ]
                    }
                }
            },
            "controller.animation.kz_spear_2d.hit": {
                "initial_state": "default",
                "states": {
                    "default": {
                        "transitions": [
                            {
                                "hit": "c.owning_entity->query.ticks_since_last_kinetic_weapon_hit >= 0.0 && c.owning_entity->query.ticks_since_last_kinetic_weapon_hit <= 5.0"
                            }
                        ]
                    },
                    "hit": {
                        "animations": ["hit"],
                        "transitions": [
                            { "default": "query.all_animations_finished" }
                        ]
                    }
                }
            }
        }
    });

    let player_anims = json!({
        "format_version": "1.10.0",
        "animations": {
            "animation.kz_spear_2d_player.first_hold": {
                "loop": true,
                "override_previous_animation": false,
                "bones": {
                    "rightitem": {
                        "position": [-1.5, 2.0, 3.5],
                        "rotation": [45.0, 55.0, -12.5]
                    }
                }
            },
            "animation.kz_spear_2d_player.first_use": {
                "loop": true,
                "override_previous_animation": false,
                "bones": {
                    "rightitem": {
                        "position": [
                            "-1.5 + v.fp_melee_spear_use_item_position_x",
                            "2.0 + v.fp_melee_spear_use_item_position_y",
                            "3.5 + v.fp_melee_spear_use_item_position_z"
                        ],
                        "rotation": [
                            45.0,
                            "55.0 + v.fp_melee_spear_use_item_rotation_y",
                            "-12.5 + v.fp_melee_spear_use_item_rotation_z"
                        ]
                    }
                }
            },
            "animation.kz_spear_2d_player.first_attack": {
                "loop": true,
                "override_previous_animation": false,
                "bones": {
                    "rightitem": {
                        "position": [
                            "-1.5 + v.fp_melee_spear_attack_item_position_x",
                            "2.0 + v.fp_melee_spear_attack_item_position_y",
                            "3.5 + v.fp_melee_spear_attack_item_position_z"
                        ],
                        "rotation": [
                            45.0,
                            "55.0 + v.fp_melee_spear_attack_item_rotation_y",
                            "-12.5 + v.fp_melee_spear_attack_item_rotation_z"
                        ]
                    }
                }
            },
            "animation.kz_spear_2d_player.third_hold": {
                "loop": true,
                "bones": {
                    "rightarm": {
                        "rotation": [
                            "v.tp_melee_spear_base_arm_rotation_x + q.target_x_rotation - q.is_sneaking * 27.0 - this",
                            "math.clamp(q.target_y_rotation, -60.0, 45.0) - this",
                            0.0
                        ]
                    },
                    "rightitem": {
                        "position": [0.0, -1.5, -1.5]
                    }
                }
            },
            "animation.kz_spear_2d_player.third_use": {
                "loop": true,
                "bones": {
                    "rightarm": {
                        "rotation": [
                            "v.tp_melee_spear_base_arm_rotation_x + q.target_x_rotation - q.is_sneaking * 27.0 - this + v.tp_melee_spear_use_arm_rotation_x",
                            "math.clamp(q.target_y_rotation, -60.0, 45.0) - this + v.tp_melee_spear_use_arm_rotation_y",
                            "v.tp_melee_spear_use_arm_rotation_z"
                        ]
                    },
                    "rightitem": {
                        "position": [0.0, -1.5, -1.5],
                        "rotation": ["v.tp_melee_spear_use_item_rotation_x", 0.0, 0.0]
                    }
                }
            },
            "animation.kz_spear_2d_player.third_attack": {
                "loop": true,
                "bones": {
                    "body": {
                        "rotation": [0.0, "v.attack_body_rot_y", 0.0]
                    },
                    "rightarm": {
                        "rotation": [
                            "v.tp_melee_spear_base_arm_rotation_x + q.target_x_rotation - q.is_sneaking * 27.0 - this + v.tp_melee_spear_attack_arm_rotation_x",
                            "math.clamp(q.target_y_rotation, -60.0, 45.0) - this - v.attack_body_rot_y",
                            0.0
                        ]
                    },
                    "rightitem": {
                        "position": [0.0, -1.5, -1.5],
                        "rotation": ["v.tp_melee_spear_attack_item_rotation_x", 0.0, 0.0]
                    }
                }
            }
        }
    });

    let player_ac = json!({
        "format_version": "1.10.0",
        "animation_controllers": {
            "controller.animation.kz_spear_2d_player.first": {
                "initial_state": "hold",
                "states": {
                    "hold": {
                        "animations": ["kz_spear_2d_first_person_hold"],
                        "transitions": [
                            { "use": "variable.item_use_normalized > 0.0" },
                            { "attack": "variable.attack_time > 0.0" }
                        ]
                    },
                    "use": {
                        "animations": ["kz_spear_2d_first_person_use"],
                        "transitions": [
                            { "hold": "variable.item_use_normalized == 0.0" }
                        ]
                    },
                    "attack": {
                        "animations": ["kz_spear_2d_first_person_attack"],
                        "transitions": [
                            { "hold": "variable.attack_time == 0.0" },
                            { "use": "variable.item_use_normalized > 0.0" }
                        ],
                        "blend_transition": 0.2,
                        "blend_via_shortest_path": true
                    }
                }
            },
            "controller.animation.kz_spear_2d_player.third": {
                "initial_state": "hold",
                "states": {
                    "hold": {
                        "animations": ["kz_spear_2d_third_person_hold"],
                        "transitions": [
                            { "use": "variable.item_use_normalized > 0.0" },
                            { "attack": "variable.attack_time > 0.0" }
                        ]
                    },
                    "use": {
                        "animations": ["kz_spear_2d_third_person_use"],
                        "transitions": [
                            { "hold": "variable.item_use_normalized == 0.0" }
                        ]
                    },
                    "attack": {
                        "animations": ["kz_spear_2d_third_person_attack"],
                        "transitions": [
                            { "hold": "variable.attack_time == 0.0" },
                            { "use": "variable.item_use_normalized > 0.0" }
                        ]
                    }
                }
            }
        }
    });

    let player_entity: Value = serde_json::from_str(r#"{
        "format_version": "1.26.0",
        "minecraft:client_entity": {
            "description": {
                "identifier": "minecraft:player",
                "materials": {
                    "default": "entity_alphatest",
                    "cape": "entity_alphatest",
                    "animated": "player_animated",
                    "spectator": "player_spectator"
                },
                "textures": {
                    "default": "textures/entity/steve",
                    "cape": "textures/entity/cape_invisible"
                },
                "geometry": {
                    "default": "geometry.humanoid.custom",
                    "cape": "geometry.cape"
                },
                "scripts": {
                    "scale": "0.9375",
                    "initialize": [
                        "v.is_holding_right = 0.0;",
                        "v.is_blinking = 0.0;",
                        "v.last_blink_time = 0.0;",
                        "v.hand_bob = 0.0;",
                        "v.melee_spear_java_to_bedrock_scale = 40.0;",
                        "v.kz_spear_2d = 0.0;",
                        "v.kz_spear_was_using = 0.0;",
                        "v.kz_spear_charge_ticks = 0.0;",
                        "v.kz_spear_charge_start = 0.0;",
                        "v.melee_spear_equipped = 0.0;",
                        "v.attack_body_rot_y = 0.0;",
                        "v.tp_melee_spear_base_arm_rotation_x = 0.0;",
                        "v.tp_melee_spear_use_arm_rotation_x = 0.0;",
                        "v.tp_melee_spear_use_arm_rotation_y = 0.0;",
                        "v.tp_melee_spear_use_arm_rotation_z = 0.0;",
                        "v.tp_melee_spear_use_item_rotation_x = 0.0;",
                        "v.tp_melee_spear_use_attachable_rotation_z = 0.0;",
                        "v.tp_melee_spear_attack_arm_rotation_x = 0.0;",
                        "v.tp_melee_spear_attack_item_rotation_x = 0.0;",
                        "v.tp_melee_spear_attack_attachable_position_z = 0.0;",
                        "v.fp_melee_spear_use_item_position_x = 0.0;",
                        "v.fp_melee_spear_use_item_position_y = 0.0;",
                        "v.fp_melee_spear_use_item_position_z = 0.0;",
                        "v.fp_melee_spear_use_item_rotation_y = 0.0;",
                        "v.fp_melee_spear_use_item_rotation_z = 0.0;",
                        "v.fp_melee_spear_use_attachable_rotation_z = 0.0;",
                        "v.fp_melee_spear_attack_item_position_x = 0.0;",
                        "v.fp_melee_spear_attack_item_position_y = 0.0;",
                        "v.fp_melee_spear_attack_item_position_z = 0.0;",
                        "v.fp_melee_spear_attack_item_rotation_y = 0.0;",
                        "v.fp_melee_spear_attack_item_rotation_z = 0.0;",
                        "v.fp_melee_spear_attack_attachable_rotation_z = 0.0;"
                    ],
                    "pre_animation": [
                        "v.kz_spear_2d = q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_2d');",
                        "v.kz_spear_2d_swing_seconds = q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_wooden') ? 0.65 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_stone') ? 0.75 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_copper') ? 0.85 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_iron') ? 0.95 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_golden') ? 0.95 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_diamond') ? 1.05 : 1.15;",
                        "v.helmet_layer_visible = !query.has_head_gear;",
                        "v.leg_layer_visible = 1.0;",
                        "v.boot_layer_visible = 1.0;",
                        "v.chest_layer_visible = 1.0;",
                        "v.melee_spear_equipped = v.kz_spear_2d || query.equipped_item_any_tag('slot.weapon.mainhand', 'minecraft:is_spear');",
                        "v.kz_spear_using = query.main_hand_item_use_duration > 0.0 || query.is_using_item || query.item_remaining_use_duration > 0.0;",
                        "v.kz_spear_charge_start = v.kz_spear_2d && v.kz_spear_using ? (v.kz_spear_was_using ? v.kz_spear_charge_start : query.life_time) : 0.0;",
                        "v.kz_spear_charge_ticks = v.kz_spear_2d && v.kz_spear_using ? math.min((query.life_time - v.kz_spear_charge_start) * 20.0, 400.0) : 0.0;",
                        "v.attack_body_rot_y = Math.sin(360 * Math.sqrt(v.attack_time)) * 10.0;",
                        "variable.attack_body_rot_y = v.attack_body_rot_y;",
                        "variable.tcos0 = math.cos(query.modified_distance_moved * 38.17) * query.modified_move_speed / variable.gliding_speed_value * 57.3;",
                        "v.tcos0 = variable.tcos0;",
                        "v.first_person_rotation_factor = math.sin((1 - v.attack_time) * 180.0);",
                        "v.first_person_item_rotation_factor = math.sin((1 - v.attack_time) * 180.0);",
                        "v.hand_bob = query.life_time < 0.01 ? 0.0 : v.hand_bob + ((query.is_on_ground && query.is_alive ? math.clamp(math.sqrt(math.pow(query.position_delta(0), 2.0) + math.pow(query.position_delta(2), 2.0)), 0.0, 0.1) : 0.0) - v.hand_bob) * 0.02;",
                        "v.map_angle = math.clamp(1 - v.player_x_rotation / 45.1, 0.0, 1.0);",
                        "v.item_use_duration = v.kz_spear_2d ? (v.kz_spear_using ? v.kz_spear_charge_ticks : 0.0) : (query.main_hand_item_use_duration > 0.0 ? (query.main_hand_item_max_duration - (query.main_hand_item_use_duration - query.frame_alpha + 1.0)) : 0.0);",
                        "v.item_use_normalized = v.kz_spear_2d ? (v.kz_spear_using ? math.clamp(v.kz_spear_charge_ticks / 100.0, 0.0, 1.0) : 0.0) : (query.main_hand_item_max_duration > 0.0 ? (query.main_hand_item_use_duration / query.main_hand_item_max_duration) : 0.0);",
                        "v.riding_y_offset = query.is_riding_any_entity_of_type('minecraft:minecart', 'minecraft:boat', 'minecraft:chest_boat', 'minecraft:strider') ? -3.0 : 0.0;",
                        "v.kz_spear_kinetic_hit = v.kz_spear_2d && q.ticks_since_last_kinetic_weapon_hit >= 0.0 && q.ticks_since_last_kinetic_weapon_hit <= 8.0;",
                        "v.kz_spear_attack_driver = math.max(v.attack_time, v.kz_spear_kinetic_hit ? q.ticks_since_last_kinetic_weapon_hit / 8.0 : 0.0);",
                        "v.tp_melee_spear_base_arm_rotation_x = (query.is_swimming || query.is_gliding) ? (-115.0 - query.target_x_rotation) : (query.is_crawling ? -115.0 : -30.0);",
                        "t.melee_spear_kw_delay = v.kz_spear_2d ? (q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_wooden') ? 15 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_stone') ? 14 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_copper') ? 13 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_iron') ? 12 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_golden') ? 14 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_diamond') ? 10 : 8.0) : query.kinetic_weapon_delay;",
                        "t.melee_spear_kw_dismount = v.kz_spear_2d ? (q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_wooden') ? 100 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_stone') ? 90 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_copper') ? 80 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_iron') ? 50 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_golden') ? 70 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_diamond') ? 60 : 50.0) : query.kinetic_weapon_dismount_duration;",
                        "t.melee_spear_kw_knockback = v.kz_spear_2d ? (q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_wooden') ? 200 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_stone') ? 180 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_copper') ? 165 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_iron') ? 135 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_golden') ? 170 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_diamond') ? 130 : 110.0) : query.kinetic_weapon_knockback_duration;",
                        "t.melee_spear_kw_damage = v.kz_spear_2d ? (q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_wooden') ? 300 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_stone') ? 275 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_copper') ? 250 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_iron') ? 225 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_golden') ? 275 : q.equipped_item_any_tag('slot.weapon.mainhand', 'kaizer:spear_diamond') ? 200 : 175.0) : query.kinetic_weapon_damage_duration;",
                        "t.melee_spear_use_finish_raise_tick = v.melee_spear_equipped ? t.melee_spear_kw_delay : 0.0;",
                        "t.melee_spear_use_finish_sway_tick = t.melee_spear_use_finish_raise_tick + t.melee_spear_kw_dismount;",
                        "t.melee_spear_use_finish_raise_back_tick = t.melee_spear_use_finish_raise_tick + t.melee_spear_kw_damage;",
                        "t.melee_spear_use_start_raise_back_tick = t.melee_spear_use_finish_raise_back_tick - 5.0;",
                        "t.melee_spear_use_start_sway_tick = t.melee_spear_use_finish_sway_tick - 20.0;",
                        "t.melee_spear_use_start_lower_tick = t.melee_spear_use_finish_raise_tick + t.melee_spear_kw_knockback - 40.0;",
                        "t.melee_spear_use_finish_lower_tick = t.melee_spear_use_finish_raise_tick + t.melee_spear_kw_knockback;",
                        "t.melee_spear_use_raise_progress = math.clamp(math.inverse_lerp(0.0, t.melee_spear_use_finish_raise_tick, v.item_use_duration), 0.0, 1.0);",
                        "t.melee_spear_use_raise_progress_start = math.clamp(math.inverse_lerp(0.0, 0.5, t.melee_spear_use_raise_progress), 0.0, 1.0);",
                        "t.melee_spear_use_raise_progress_middle = math.clamp(math.inverse_lerp(0.5, 0.8, t.melee_spear_use_raise_progress), 0.0, 1.0);",
                        "t.melee_spear_use_raise_progress_end = math.clamp(math.inverse_lerp(0.8, 1.0, t.melee_spear_use_raise_progress), 0.0, 1.0);",
                        "t.melee_spear_use_sway_progress = math.clamp(math.inverse_lerp(t.melee_spear_use_start_sway_tick, t.melee_spear_use_finish_sway_tick, v.item_use_duration), 0.0, 1.0);",
                        "t.melee_spear_use_lower_progress = math.ease_in_out_elastic(0.0, 1.0, math.clamp(math.inverse_lerp(t.melee_spear_use_start_lower_tick, t.melee_spear_use_finish_lower_tick, v.item_use_duration - 20.0), 0.0, 1.0));",
                        "t.melee_spear_use_raise_back_progress = math.clamp(math.inverse_lerp(t.melee_spear_use_start_raise_back_tick, t.melee_spear_use_finish_raise_back_tick, v.item_use_duration), 0.0, 1.0);",
                        "t.melee_spear_use_sway_intensity = math.ease_out_circ(0.0, 2.4, t.melee_spear_use_sway_progress) + math.ease_in_circ(0.0, -2.4, t.melee_spear_use_raise_back_progress);",
                        "t.melee_spear_use_sway_scale_slow = math.sin(v.item_use_duration * 19.0) * t.melee_spear_use_sway_intensity;",
                        "t.melee_spear_use_sway_scale_fast = math.sin(v.item_use_duration * 30.0) * t.melee_spear_use_sway_intensity;",
                        "v.fp_melee_spear_use_item_position_x = !v.melee_spear_equipped ? 0.0 : (t.melee_spear_use_raise_progress_start * 0.05 + t.melee_spear_use_raise_progress_end * -0.05 + t.melee_spear_use_sway_scale_slow * 0.005) * v.melee_spear_java_to_bedrock_scale;",
                        "v.fp_melee_spear_use_item_position_y = !v.melee_spear_equipped ? 0.0 : (t.melee_spear_use_raise_progress_start * -0.075 + t.melee_spear_use_raise_progress_middle * 0.075 + t.melee_spear_use_sway_scale_fast * 0.01) * v.melee_spear_java_to_bedrock_scale;",
                        "v.fp_melee_spear_use_item_position_z = !v.melee_spear_equipped ? 0.0 : (t.melee_spear_use_raise_progress_start * 0.05 + t.melee_spear_use_raise_progress_end * -0.05 + t.melee_spear_use_sway_scale_slow * 0.005) * v.melee_spear_java_to_bedrock_scale;",
                        "v.fp_melee_spear_use_item_rotation_y = !v.melee_spear_equipped ? 0.0 : (t.melee_spear_use_raise_progress * 20.0 + t.melee_spear_use_lower_progress * 20.0 + t.melee_spear_use_sway_scale_slow * 0.5 + t.melee_spear_use_raise_back_progress * -40.0);",
                        "v.fp_melee_spear_use_item_rotation_z = !v.melee_spear_equipped ? 0.0 : (math.ease_in_out_back(0.0, -60.0, t.melee_spear_use_raise_progress) + t.melee_spear_use_lower_progress * -25.0 + t.melee_spear_use_raise_back_progress * 85.0 + t.melee_spear_use_sway_scale_fast * 0.5);",
                        "v.fp_melee_spear_use_attachable_rotation_z = !v.melee_spear_equipped ? 0.0 : (math.clamp(math.inverse_lerp(0.5, 0.55, t.melee_spear_use_raise_progress), 0.0, 1.0) * -50.0 + t.melee_spear_use_sway_progress * 90.0 + t.melee_spear_use_raise_back_progress * -40.0);",
                        "v.tp_melee_spear_use_arm_rotation_x = v.melee_spear_equipped ? (t.melee_spear_use_raise_progress_start * -40.0 + t.melee_spear_use_raise_progress_middle * 30.0 + t.melee_spear_use_raise_progress_end * -20.0 + t.melee_spear_use_lower_progress * 20.0 + t.melee_spear_use_raise_back_progress * 10.0 + t.melee_spear_use_sway_scale_slow * 0.45) : 0.0;",
                        "v.tp_melee_spear_use_arm_rotation_y = v.melee_spear_equipped ? t.melee_spear_use_sway_scale_fast * 0.55 : 0.0;",
                        "v.tp_melee_spear_use_arm_rotation_z = v.melee_spear_equipped ? t.melee_spear_use_sway_scale_slow * 0.4 : 0.0;",
                        "v.tp_melee_spear_use_item_rotation_x = !v.melee_spear_equipped ? 0.0 : (t.melee_spear_use_raise_progress * 60.0 + t.melee_spear_use_raise_back_progress * -60.0);",
                        "v.tp_melee_spear_use_attachable_rotation_z = !v.melee_spear_equipped ? 0.0 : (t.melee_spear_use_raise_progress * 90.0 + t.melee_spear_use_sway_progress * -90.0);",
                        "t.melee_spear_attack_duration_ratio = v.melee_spear_equipped ? 1.0 / (v.kz_spear_2d ? v.kz_spear_2d_swing_seconds : query.base_swing_duration) : 0.0;",
                        "t.melee_spear_attack_raise_end = 0.05 * t.melee_spear_attack_duration_ratio;",
                        "t.melee_spear_attack_thrust_end = 0.2 * t.melee_spear_attack_duration_ratio;",
                        "t.melee_spear_attack_recover_start = 1.0 - (0.6 * t.melee_spear_attack_duration_ratio);",
                        "t.melee_spear_attack_raise_progress = math.clamp(math.inverse_lerp(0.0, t.melee_spear_attack_raise_end, v.kz_spear_attack_driver), 0.0, 1.0);",
                        "t.melee_spear_attack_thrust_progress = math.clamp(math.inverse_lerp(t.melee_spear_attack_raise_end, t.melee_spear_attack_thrust_end, v.kz_spear_attack_driver), 0.0, 1.0);",
                        "t.melee_spear_attack_recover_progress = math.clamp(math.inverse_lerp(t.melee_spear_attack_recover_start, 1.0, v.kz_spear_attack_driver), 0.0, 1.0);",
                        "t.melee_spear_attack_raise_scale = math.ease_in_out_sine(0.0, 1.0, t.melee_spear_attack_raise_progress);",
                        "t.melee_spear_attack_thrust_scale = math.ease_in_quad(0.0, 1.0, t.melee_spear_attack_thrust_progress);",
                        "t.melee_spear_attack_recover_scale = math.ease_in_out_expo(0.0, 1.0, t.melee_spear_attack_recover_progress);",
                        "v.fp_melee_spear_attack_item_position_x = v.melee_spear_equipped ? (t.melee_spear_attack_raise_scale * 0.1 + t.melee_spear_attack_thrust_scale * -0.1) * v.melee_spear_java_to_bedrock_scale : 0.0;",
                        "v.fp_melee_spear_attack_item_position_y = v.melee_spear_equipped ? (t.melee_spear_attack_raise_scale * -0.075 + t.melee_spear_attack_recover_scale * 0.075) * v.melee_spear_java_to_bedrock_scale : 0.0;",
                        "v.fp_melee_spear_attack_item_position_z = v.melee_spear_equipped ? (t.melee_spear_attack_raise_scale * 0.65 + t.melee_spear_attack_thrust_scale * -0.65) * v.melee_spear_java_to_bedrock_scale : 0.0;",
                        "v.fp_melee_spear_attack_item_rotation_y = v.melee_spear_equipped ? t.melee_spear_attack_raise_scale * 20.0 + t.melee_spear_attack_recover_scale * -20.0 : 0.0;",
                        "v.fp_melee_spear_attack_item_rotation_z = v.melee_spear_equipped ? t.melee_spear_attack_raise_scale * -60.0 + t.melee_spear_attack_recover_scale * 60.0 : 0.0;",
                        "v.fp_melee_spear_attack_attachable_rotation_z = v.melee_spear_equipped ? t.melee_spear_attack_raise_scale * 40.0 + t.melee_spear_attack_recover_scale * -40.0 : 0.0;",
                        "v.tp_melee_spear_attack_arm_rotation_x = v.melee_spear_equipped ? t.melee_spear_attack_raise_scale * 90.0 + t.melee_spear_attack_thrust_scale * -120.0 + t.melee_spear_attack_recover_scale * 30.0 : 0.0;",
                        "v.tp_melee_spear_attack_item_rotation_x = v.melee_spear_equipped ? t.melee_spear_attack_thrust_scale * 60.0 + t.melee_spear_attack_recover_scale * -60.0 : 0.0;",
                        "v.tp_melee_spear_attack_attachable_position_z = v.melee_spear_equipped ? (t.melee_spear_attack_thrust_scale * -0.15 + t.melee_spear_attack_recover_scale * 0.15) * v.melee_spear_java_to_bedrock_scale : 0.0;",
                        "v.kz_spear_was_using = v.kz_spear_2d && v.kz_spear_using;"
                    ],
                    "animate": ["root"],
                    "variables": {
                        "variable.fp_melee_spear_use_attachable_rotation_z": "public",
                        "variable.tp_melee_spear_use_attachable_rotation_z": "public",
                        "variable.tp_melee_spear_use_item_rotation_x": "public",
                        "variable.fp_melee_spear_use_item_position_x": "public",
                        "variable.fp_melee_spear_use_item_position_y": "public",
                        "variable.fp_melee_spear_use_item_position_z": "public",
                        "variable.fp_melee_spear_use_item_rotation_y": "public",
                        "variable.fp_melee_spear_use_item_rotation_z": "public",
                        "variable.fp_melee_spear_attack_attachable_rotation_z": "public",
                        "variable.tp_melee_spear_attack_attachable_position_z": "public",
                        "variable.tp_melee_spear_attack_arm_rotation_x": "public",
                        "variable.tp_melee_spear_attack_item_rotation_x": "public",
                        "variable.tp_melee_spear_base_arm_rotation_x": "public",
                        "variable.fp_melee_spear_attack_item_position_x": "public",
                        "variable.fp_melee_spear_attack_item_position_y": "public",
                        "variable.fp_melee_spear_attack_item_position_z": "public",
                        "variable.fp_melee_spear_attack_item_rotation_y": "public",
                        "variable.fp_melee_spear_attack_item_rotation_z": "public",
                        "variable.attack_body_rot_y": "public",
                        "variable.first_person_rotation_factor": "public",
                        "variable.attack_time": "public",
                        "variable.item_use_normalized": "public",
                        "variable.melee_spear_equipped": "public",
                        "variable.kz_spear_2d": "public"
                    },
                    "should_update_effects_offscreen": "1.0"
                },
                "animations": {
                    "root": "controller.animation.player.root",
                    "base_controller": "controller.animation.player.base",
                    "hudplayer": "controller.animation.player.hudplayer",
                    "humanoid_base_pose": "animation.humanoid.base_pose",
                    "look_at_target": "controller.animation.humanoid.look_at_target",
                    "look_at_target_ui": "animation.player.look_at_target.ui",
                    "look_at_target_default": "animation.humanoid.look_at_target.default",
                    "look_at_target_gliding": "animation.humanoid.look_at_target.gliding",
                    "look_at_target_swimming": "animation.humanoid.look_at_target.swimming",
                    "look_at_target_inverted": "animation.player.look_at_target.inverted",
                    "cape": "animation.player.cape",
                    "move.arms": "animation.player.move.arms",
                    "move.legs": "animation.player.move.legs",
                    "swimming": "animation.player.swim",
                    "swimming.no_right_arm": "animation.player.swim.no_right_arm",
                    "swimming.legs": "animation.player.swim.legs",
                    "crawling": "animation.player.crawl",
                    "crawling.no_right_arm": "animation.player.crawl.no_right_arm",
                    "crawling.legs": "animation.player.crawl.legs",
                    "riding.root": "animation.player.riding.root",
                    "riding.arms": "animation.player.riding.arms",
                    "riding.legs": "animation.player.riding.legs",
                    "holding": "animation.player.holding",
                    "holding_heavy_core": "animation.player.holding_heavy_core",
                    "brandish_spear": "animation.humanoid.brandish_spear",
                    "holding_spyglass": "animation.humanoid.holding_spyglass",
                    "charging": "animation.humanoid.charging",
                    "attack.positions": "animation.player.attack.positions",
                    "attack.rotations": "animation.player.attack.rotations",
                    "sneaking": "animation.player.sneaking",
                    "bob": "animation.player.bob",
                    "damage_nearby_mobs": "animation.humanoid.damage_nearby_mobs",
                    "bow_and_arrow": "animation.humanoid.bow_and_arrow",
                    "use_item_progress": "animation.humanoid.use_item_progress",
                    "skeleton_attack": "animation.skeleton.attack",
                    "sleeping": "animation.player.sleeping",
                    "first_person_base_pose": "animation.player.first_person.base_pose",
                    "first_person_empty_hand": "animation.player.first_person.empty_hand",
                    "first_person_swap_item": "animation.player.first_person.swap_item",
                    "first_person_shield_block": "animation.player.first_person.shield_block",
                    "first_person_attack_controller": "controller.animation.player.first_person_attack",
                    "first_person_attack_rotation": "animation.player.first_person.attack_rotation",
                    "first_person_vr_attack_rotation": "animation.player.first_person.vr_attack_rotation",
                    "first_person_walk": "animation.player.first_person.walk",
                    "first_person_map_controller": "controller.animation.player.first_person_map",
                    "first_person_map_hold": "animation.player.first_person.map_hold",
                    "first_person_map_hold_attack": "animation.player.first_person.map_hold_attack",
                    "first_person_map_hold_off_hand": "animation.player.first_person.map_hold_off_hand",
                    "first_person_map_hold_main_hand": "animation.player.first_person.map_hold_main_hand",
                    "first_person_crossbow_equipped": "animation.player.first_person.crossbow_equipped",
                    "third_person_crossbow_equipped": "animation.player.crossbow_equipped",
                    "third_person_bow_equipped": "animation.player.bow_equipped",
                    "first_person_melee_spear_use": "animation.player.first_person.melee_spear_use",
                    "first_person_melee_spear_hold": "animation.player.first_person.melee_spear_hold",
                    "first_person_melee_spear_attack": "animation.player.first_person.melee_spear_attack",
                    "first_person_melee_spear_controller": "controller.animation.player.first_person_melee_spear",
                    "third_person_melee_spear_use": "animation.humanoid.melee_spear_use",
                    "third_person_melee_spear_hold": "animation.humanoid.melee_spear_hold",
                    "third_person_melee_spear_attack": "animation.player.melee_spear_attack",
                    "third_person_melee_spear_controller": "controller.animation.player.melee_spear",
                    "kz_spear_2d_first_person_hold": "animation.kz_spear_2d_player.first_hold",
                    "kz_spear_2d_first_person_use": "animation.kz_spear_2d_player.first_use",
                    "kz_spear_2d_first_person_attack": "animation.kz_spear_2d_player.first_attack",
                    "kz_spear_2d_first_person_controller": "controller.animation.kz_spear_2d_player.first",
                    "kz_spear_2d_third_person_hold": "animation.kz_spear_2d_player.third_hold",
                    "kz_spear_2d_third_person_use": "animation.kz_spear_2d_player.third_use",
                    "kz_spear_2d_third_person_attack": "animation.kz_spear_2d_player.third_attack",
                    "kz_spear_2d_third_person_controller": "controller.animation.kz_spear_2d_player.third",
                    "crossbow_hold": "animation.player.crossbow_hold",
                    "crossbow_controller": "controller.animation.player.crossbow",
                    "shield_block_main_hand": "animation.player.shield_block_main_hand",
                    "shield_block_off_hand": "animation.player.shield_block_off_hand",
                    "blink": "controller.animation.persona.blink",
                    "tooting_goat_horn": "animation.humanoid.tooting_goat_horn",
                    "holding_brush": "animation.humanoid.holding_brush",
                    "brushing": "animation.humanoid.brushing",
                    "first_person_breathing_bob": "animation.player.first_person.breathing_bob"
                },
                "render_controllers": [
                    { "controller.render.player.first_person_spectator": "variable.is_first_person && query.is_spectator" },
                    { "controller.render.player.third_person_spectator": "!variable.is_first_person && !variable.map_face_icon && query.is_spectator" },
                    { "controller.render.player.first_person": "variable.is_first_person && !query.is_spectator" },
                    { "controller.render.player.third_person": "!variable.is_first_person && !variable.map_face_icon && !query.is_spectator" },
                    { "controller.render.player.map": "variable.map_face_icon" }
                ],
                "enable_attachables": true
            }
        }
    }"#).expect("valid player_entity JSON");

    vec![
        ("models/entity/kz_spear_2d.geo.json".into(), spear_geo),
        ("render_controllers/kz_spear_2d.render_controllers.json".into(), spear_rc),
        ("animations/kz_spear_2d.held.json".into(), held_anims),
        ("animation_controllers/kz_spear_2d.held.json".into(), held_ac),
        ("animations/kz_spear_2d.player.json".into(), player_anims),
        ("animation_controllers/kz_spear_2d.player.json".into(), player_ac),
        ("entity/player.entity.json".into(), player_entity),
    ]
}

fn r4(v: f32) -> f64 {
    let out = ((v as f64) * 10000.0).round() / 10000.0;
    if out == 0.0 {
        0.0
    } else {
        out
    }
}
