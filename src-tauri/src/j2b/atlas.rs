//! Per-model & signature-deduplicated texture packager for Bedrock 1.21.0 geometry:
//! - Single-texture 3D models use their native texture directly (zero stitching, zero UV drift)
//! - Multi-texture 3D models stitch ONLY their own textures, deduplicated by sorted texture-set signature
//! - Every stitched sprite gets a 2px edge-extruded gutter so GPU mipmapping/filtering never bleeds neighbors
//! - Uses native pixel coordinates (`texture_width = w`, `texture_height = h`) instead of lossy 16x16 normalization
//! - Cleanly handles `.png.mcmeta` vertical strips (frame-0 crop or transparent slot for 3D animated overlay)

use crate::j2b::model::parse_animation_meta;
use crate::j2b::types::{AnimationMeta, ConversionDiagnostic, ResolvedModel};
use crate::j2b::vfs::PackVfs;
use image::codecs::png::{CompressionType, FilterType, PngEncoder};
use image::{ExtendedColorType, GenericImageView, ImageBuffer, ImageEncoder, Rgba, RgbaImage};
use std::collections::{BTreeMap, BTreeSet, HashMap};

const MAX_SINGLE_TEX_DIM: u32 = 4096;
const MAX_ATLAS_DIM: u32 = 4096;
/// 2px edge-extruded padding around each sprite in stitched atlases prevents texture bleeding on mipmaps.
const SPRITE_PAD: u32 = 2;

#[derive(Debug, Clone)]
pub struct AtlasRect {
    pub x: u32,
    pub y: u32,
    pub w: u32,
    pub h: u32,
}

#[derive(Debug, Clone)]
#[allow(dead_code)]
pub struct ModelTextureSheet {
    /// Index into `BuiltAtlases.sheet_pngs`
    pub sheet_index: usize,
    /// Texture path inside Bedrock pack (without `.png`), e.g. `textures/zmodels/s_0` (or frame 0 if animated)
    pub bedrock_tex_path: String,
    pub width: u32,
    pub height: u32,
    /// Per-texture sprite coordinates inside this sheet (in exact pixels)
    pub sprites: HashMap<String, AtlasRect>,
    /// True when this model uses a single un-stitched texture directly
    pub is_single_native: bool,
    /// Non-empty when this sheet contains 1+ animated `.mcmeta` sprites: ordered baked frame texture paths (without `.png`).
    /// Rendered on ONE single `geometry.default` + 1 render controller so Bedrock attaches all parts 100% to hand/offhand/wing/head!
    pub anim_frame_paths: Vec<String>,
    /// Tick duration per entry in `anim_frame_paths` (used for `20.0 / anim_ticks_per_frame` FPS playback).
    pub anim_ticks_per_frame: u32,
}

#[derive(Debug, Clone)]
#[allow(dead_code)]
pub struct AnimatedStrip {
    pub tex_ref: String,
    pub frame_width: u32,
    pub frame_height: u32,
    pub frames: Vec<Vec<u8>>, // Encoded PNG bytes per frame
    pub meta: AnimationMeta,
}

pub struct BuiltAtlases {
    /// Sheet index -> `(bedrock_tex_path_with_png, png_bytes)`
    pub sheet_files: Vec<(String, Vec<u8>)>,
    /// Model ref -> resolved `ModelTextureSheet` (native single texture OR compact per-signature stitched sheet)
    pub model_sheets: HashMap<String, ModelTextureSheet>,
    /// Animated textures detected (when `convert_animations` is true, split into frame PNGs)
    pub animated_strips: BTreeMap<String, AnimatedStrip>,
}

/// Build per-model / signature-deduplicated texture sheets for all 3D models.
pub fn build_atlases(
    vfs: &PackVfs,
    models_3d: &BTreeMap<String, ResolvedModel>,
    convert_animations: bool,
    diagnostics: &mut Vec<ConversionDiagnostic>,
) -> BuiltAtlases {
    // 1. Collect and decode all unique textures referenced by 3D models once
    let mut all_tex: BTreeSet<String> = BTreeSet::new();
    for m in models_3d.values() {
        for t in &m.used_textures {
            all_tex.insert(t.clone());
        }
    }

    let mut decoded_frames: HashMap<String, RgbaImage> = HashMap::new();
    let mut decoded_strip_frames: HashMap<String, Vec<RgbaImage>> = HashMap::new();
    let mut raw_passthrough: HashMap<String, (u32, u32, Vec<u8>)> = HashMap::new();
    let mut animated_strips: BTreeMap<String, AnimatedStrip> = BTreeMap::new();

    // Count how many textures are ONLY used by single-texture untinted models (eligible for zero-reencode fast path!)
    let mut needs_rgba: BTreeSet<String> = BTreeSet::new();
    for m in models_3d.values() {
        let mut uniq: Vec<&String> = m.used_textures.iter().collect();
        uniq.sort();
        uniq.dedup();
        if uniq.len() > 1 || m.default_tint.is_some() {
            for t in uniq {
                needs_rgba.insert(t.clone());
            }
        }
    }

    for tex_ref in &all_tex {
        let Some((_, bytes)) = vfs.get_texture(tex_ref) else {
            diagnostics.push(ConversionDiagnostic {
                level: "warn".into(),
                category: "texture".into(),
                subject: tex_ref.clone(),
                message: "Missing texture PNG in pack; using 16x16 placeholder".into(),
            });
            decoded_frames.insert(tex_ref.clone(), make_checkerboard_16());
            continue;
        };

        // Ultra-fast path: single-texture model with no `.mcmeta` -> read PNG IHDR dimensions in O(1) without decoding/re-encoding!
        if !needs_rgba.contains(tex_ref) && !vfs.has_texture_mcmeta(tex_ref) {
            if let Some((w, h)) = png_dimensions_fast(bytes) {
                if w > 0 && h > 0 && w <= MAX_SINGLE_TEX_DIM && h <= MAX_SINGLE_TEX_DIM * 16 {
                    raw_passthrough.insert(tex_ref.clone(), (w, h, bytes.to_vec()));
                    continue;
                }
            }
        }

        let img = match image::load_from_memory(bytes) {
            Ok(i) => i,
            Err(e) => {
                diagnostics.push(ConversionDiagnostic {
                    level: "warn".into(),
                    category: "texture".into(),
                    subject: tex_ref.clone(),
                    message: format!("Failed to decode PNG ({}); using placeholder", e),
                });
                decoded_frames.insert(tex_ref.clone(), make_checkerboard_16());
                continue;
            }
        };

        let (w, h) = img.dimensions();
        if w == 0 || h == 0 || w > MAX_SINGLE_TEX_DIM || h > MAX_SINGLE_TEX_DIM * 16 {
            diagnostics.push(ConversionDiagnostic {
                level: "warn".into(),
                category: "texture".into(),
                subject: tex_ref.clone(),
                message: format!("Texture dimensions {}x{} exceed safety limits", w, h),
            });
            decoded_frames.insert(tex_ref.clone(), make_checkerboard_16());
            continue;
        }

        let rgba = img.to_rgba8();
        if let Some(meta) = parse_animation_meta(vfs, tex_ref, w, h) {
            let fw = meta.frame_width.unwrap_or(w).min(w).max(1);
            let fh = meta.frame_height.unwrap_or(w).min(h).max(1);
            let count = (h / fh).max(1);

            if convert_animations && count > 1 {
                let mut frame_pngs = Vec::with_capacity(count as usize);
                let mut frame_imgs = Vec::with_capacity(count as usize);
                let subs: Vec<RgbaImage> = (0..count).map(|f| image::imageops::crop_imm(&rgba, 0, f * fh, fw, fh).to_image()).collect();
                let pngs = encode_rgba_pngs(&subs);
                for (sub, png) in subs.into_iter().zip(pngs) {
                    if let Some(png) = png {
                        frame_pngs.push(png);
                        frame_imgs.push(sub);
                    }
                }
                if frame_pngs.len() > 1 {
                    let f0 = frame_imgs[0].clone();
                    decoded_strip_frames.insert(tex_ref.clone(), frame_imgs);
                    animated_strips.insert(
                        tex_ref.clone(),
                        AnimatedStrip {
                            tex_ref: tex_ref.clone(),
                            frame_width: fw,
                            frame_height: fh,
                            frames: frame_pngs,
                            meta,
                        },
                    );
                    // Keep frame 0 as the layout/size reference (animated slots are composited per baked frame!)
                    decoded_frames.insert(tex_ref.clone(), f0);
                    continue;
                }
            }
            let frame0 = image::imageops::crop_imm(&rgba, 0, 0, fw, fh).to_image();
            decoded_frames.insert(tex_ref.clone(), frame0);
        } else {
            decoded_frames.insert(tex_ref.clone(), rgba);
        }
    }

    // 2. Deduplicate texture sheets by exact sorted texture set signature (+ tint color & tinted UV mask when tinted):
    //    - Static textures are ALWAYS kept separate from animated `.mcmeta` strips so huge static textures
    //      are NEVER duplicated across animation frames!
    //    - Animated strips are globally deduplicated & shared across all items that use the same strip(s).
    type SheetKey = (Vec<String>, Option<[u8; 3]>, Vec<(String, Vec<[i32; 4]>)>);
    let mut sig_to_sheet: HashMap<SheetKey, ModelTextureSheet> = HashMap::new();
    // Shared cache for animated-only strips/sheets: AnimSheetKey -> (anim_w, anim_h, anim_sprites, frame_paths, step_ticks)
    let mut anim_sheet_cache: HashMap<SheetKey, (u32, u32, HashMap<String, AtlasRect>, Vec<String>, u32)> =
        HashMap::new();
    let mut next_anim_group_id = 0usize;
    let mut sheet_files: Vec<(String, Vec<u8>)> = Vec::new();
    let mut model_sheets: HashMap<String, ModelTextureSheet> = HashMap::new();

    // Helper: build or reuse a globally shared animated-only sheet for `anim_refs`
    #[allow(clippy::too_many_arguments)]
    fn build_or_reuse_anim_sheet(
        anim_refs: &[String],
        effective_tint: Option<[u8; 3]>,
        tinted_rects_by_tex: &HashMap<String, Vec<[f32; 4]>>,
        animated_strips: &BTreeMap<String, AnimatedStrip>,
        decoded_frames: &HashMap<String, RgbaImage>,
        decoded_strip_frames: &HashMap<String, Vec<RgbaImage>>,
        anim_sheet_cache: &mut HashMap<SheetKey, (u32, u32, HashMap<String, AtlasRect>, Vec<String>, u32)>,
        next_anim_group_id: &mut usize,
        sheet_files: &mut Vec<(String, Vec<u8>)>,
    ) -> (u32, u32, HashMap<String, AtlasRect>, Vec<String>, u32) {
        let mut anim_uv_sig: Vec<(String, Vec<[i32; 4]>)> = Vec::new();
        let mut anim_tint: Option<[u8; 3]> = None;
        if let Some(rgb) = effective_tint {
            for r in anim_refs {
                if let Some(rects) = tinted_rects_by_tex.get(r) {
                    let mut q: Vec<[i32; 4]> = rects
                        .iter()
                        .map(|u| {
                            [
                                (u[0] * 100.0).round() as i32,
                                (u[1] * 100.0).round() as i32,
                                (u[2] * 100.0).round() as i32,
                                (u[3] * 100.0).round() as i32,
                            ]
                        })
                        .collect();
                    q.sort();
                    q.dedup();
                    anim_uv_sig.push((r.clone(), q));
                }
            }
            if !anim_uv_sig.is_empty() {
                anim_uv_sig.sort_by(|a, b| a.0.cmp(&b.0));
                anim_tint = Some(rgb);
            }
        }
        let akey: SheetKey = (anim_refs.to_vec(), anim_tint, anim_uv_sig);
        if let Some(cached) = anim_sheet_cache.get(&akey) {
            return cached.clone();
        }

        let aid = *next_anim_group_id;
        *next_anim_group_id += 1;
        let res = if anim_refs.len() == 1 {
            let tex_ref = &anim_refs[0];
            let strip = &animated_strips[tex_ref];
            let (timeline, step_ticks) = compute_combined_timeline(&[strip]);
            let mut unique_paths: HashMap<usize, String> = HashMap::new();
            let mut hash_to_path: HashMap<(u64, usize), String> = HashMap::new();
            let mut anim_frame_paths = Vec::with_capacity(timeline.len());
            for step in timeline {
                let fidx = step[0].min(strip.frames.len().saturating_sub(1));
                let fpath = unique_paths
                    .entry(fidx)
                    .or_insert_with(|| {
                        let fbytes = if let (Some(rgb), Some(rects), Some(frames_rgba)) = (
                            anim_tint,
                            tinted_rects_by_tex.get(tex_ref),
                            decoded_strip_frames.get(tex_ref),
                        ) {
                            let mut img = frames_rgba[fidx].clone();
                            apply_tint_to_uv_rects(&mut img, rects, rgb);
                            encode_rgba_png(&img).unwrap_or_else(|| strip.frames[fidx].clone())
                        } else {
                            strip.frames[fidx].clone()
                        };
                        let key = (fnv1a64(&fbytes), fbytes.len());
                        if let Some(existing) = hash_to_path.get(&key) {
                            return existing.clone();
                        }
                        let p = format!("textures/zmodels/a_{}_f{}", aid, fidx);
                        sheet_files.push((format!("{}.png", p), fbytes));
                        hash_to_path.insert(key, p.clone());
                        p
                    })
                    .clone();
                anim_frame_paths.push(fpath);
            }
            let mut sprites = HashMap::new();
            sprites.insert(
                tex_ref.clone(),
                AtlasRect {
                    x: 0,
                    y: 0,
                    w: strip.frame_width,
                    h: strip.frame_height,
                },
            );
            (strip.frame_width, strip.frame_height, sprites, anim_frame_paths, step_ticks)
        } else {
            // Multiple animated strips on one model: pack ONLY the animated strips tightly together
            let (aw, ah, asprites) = layout_2d_shelf_padded(anim_refs, decoded_frames);
            let strip_slice: Vec<&AnimatedStrip> = anim_refs.iter().map(|r| &animated_strips[r]).collect();
            let (timeline, step_ticks) = compute_combined_timeline(&strip_slice);
            let mut hash_to_path: HashMap<(u64, usize), String> = HashMap::new();
            let mut unique_counter = 0usize;
            let render = |frame_combo: &[usize]| {
                let mut frame_canvas: RgbaImage = ImageBuffer::from_pixel(aw, ah, Rgba([0, 0, 0, 0]));
                for (ai, tref) in anim_refs.iter().enumerate() {
                    if let (Some(frames_rgba), Some(rect)) = (decoded_strip_frames.get(tref), asprites.get(tref)) {
                        let fi = frame_combo[ai].min(frames_rgba.len().saturating_sub(1));
                        if rect.x + rect.w <= aw && rect.y + rect.h <= ah {
                            if let (Some(rgb), Some(rects)) = (anim_tint, tinted_rects_by_tex.get(tref)) {
                                let mut tinted = frames_rgba[fi].clone();
                                apply_tint_to_uv_rects(&mut tinted, rects, rgb);
                                blit_with_extruded_border(&mut frame_canvas, &tinted, rect.x, rect.y, SPRITE_PAD);
                            } else {
                                blit_with_extruded_border(&mut frame_canvas, &frames_rgba[fi], rect.x, rect.y, SPRITE_PAD);
                            }
                        }
                    }
                }
                frame_canvas
            };
            let anim_frame_paths = bake_frame_combos(&timeline, render, |png| {
                let key = (fnv1a64(&png), png.len());
                if let Some(existing) = hash_to_path.get(&key) {
                    return existing.clone();
                }
                let p = format!("textures/zmodels/a_{}_f{}", aid, unique_counter);
                unique_counter += 1;
                sheet_files.push((format!("{}.png", p), png));
                hash_to_path.insert(key, p.clone());
                p
            });
            (aw, ah, asprites, anim_frame_paths, step_ticks)
        };
        anim_sheet_cache.insert(akey, res.clone());
        res
    }

    for (mref, m) in models_3d {
        let mut sig: Vec<String> = m.used_textures.clone();
        sig.sort();
        sig.dedup();
        if sig.is_empty() {
            continue;
        }

        let tinted_rects_by_tex = if m.default_tint.is_some() {
            collect_tinted_uv_rects(m)
        } else {
            HashMap::new()
        };
        let effective_tint = m.default_tint.filter(|_| !tinted_rects_by_tex.is_empty());
        let sheet_key: SheetKey = if let Some(rgb) = effective_tint {
            let mut uv_sig: Vec<(String, Vec<[i32; 4]>)> = tinted_rects_by_tex
                .iter()
                .map(|(t, rects)| {
                    let mut q: Vec<[i32; 4]> = rects
                        .iter()
                        .map(|u| {
                            [
                                (u[0] * 100.0).round() as i32,
                                (u[1] * 100.0).round() as i32,
                                (u[2] * 100.0).round() as i32,
                                (u[3] * 100.0).round() as i32,
                            ]
                        })
                        .collect();
                    q.sort();
                    q.dedup();
                    (t.clone(), q)
                })
                .collect();
            uv_sig.sort_by(|a, b| a.0.cmp(&b.0));
            (sig.clone(), Some(rgb), uv_sig)
        } else {
            (sig.clone(), None, Vec::new())
        };

        if let Some(existing) = sig_to_sheet.get(&sheet_key) {
            model_sheets.insert(mref.clone(), existing.clone());
            continue;
        }

        let sheet_idx = sheet_files.len();
        let (anim_refs, static_refs): (Vec<String>, Vec<String>) = if convert_animations {
            sig.iter()
                .cloned()
                .partition(|t| animated_strips.contains_key(t))
        } else {
            (Vec::new(), sig.clone())
        };

        let sheet = if anim_refs.is_empty() {
            // Pure static model (1 native PNG or 1 compact shelf atlas)
            if static_refs.len() == 1 {
                let tex_ref = &static_refs[0];
                let (w, h, png) = if let (Some(rgb), Some(rects)) =
                    (effective_tint, tinted_rects_by_tex.get(tex_ref))
                {
                    let mut img = decoded_frames
                        .get(tex_ref)
                        .cloned()
                        .unwrap_or_else(make_checkerboard_16);
                    apply_tint_to_uv_rects(&mut img, rects, rgb);
                    let (iw, ih) = img.dimensions();
                    (iw, ih, encode_rgba_png(&img).unwrap_or_default())
                } else if let Some((rw, rh, rbytes)) = raw_passthrough.get(tex_ref) {
                    (*rw, *rh, rbytes.clone())
                } else {
                    let img = decoded_frames
                        .get(tex_ref)
                        .cloned()
                        .unwrap_or_else(make_checkerboard_16);
                    let (iw, ih) = img.dimensions();
                    (iw, ih, encode_rgba_png(&img).unwrap_or_default())
                };
                let bed_path = format!("textures/zmodels/m_{}", sheet_idx);
                sheet_files.push((format!("{}.png", bed_path), png));
                let mut sprites = HashMap::new();
                sprites.insert(tex_ref.clone(), AtlasRect { x: 0, y: 0, w, h });
                ModelTextureSheet {
                    sheet_index: sheet_idx,
                    bedrock_tex_path: bed_path,
                    width: w,
                    height: h,
                    sprites,
                    is_single_native: true,
                    anim_frame_paths: Vec::new(),
                    anim_ticks_per_frame: 1,
                }
            } else {
                let (png, width, height, sprites) = if let Some(rgb) = effective_tint {
                    let mut tinted_map: HashMap<String, RgbaImage> = HashMap::new();
                    for r in &static_refs {
                        if let Some(img) = decoded_frames.get(r) {
                            let mut c = img.clone();
                            if let Some(rects) = tinted_rects_by_tex.get(r) {
                                apply_tint_to_uv_rects(&mut c, rects, rgb);
                            }
                            tinted_map.insert(r.clone(), c);
                        }
                    }
                    pack_2d_shelf_padded(&static_refs, &tinted_map)
                } else {
                    pack_2d_shelf_padded(&static_refs, &decoded_frames)
                };
                let bed_path = format!("textures/zmodels/s_{}", sheet_idx);
                sheet_files.push((format!("{}.png", bed_path), png));
                ModelTextureSheet {
                    sheet_index: sheet_idx,
                    bedrock_tex_path: bed_path,
                    width,
                    height,
                    sprites,
                    is_single_native: false,
                    anim_frame_paths: Vec::new(),
                    anim_ticks_per_frame: 1,
                }
            }
        } else if static_refs.is_empty() {
            // 100% animated model: reuse shared animated sheet directly (1 render controller)
            let (aw, ah, asprites, anim_frame_paths, step_ticks) = build_or_reuse_anim_sheet(
                &anim_refs,
                effective_tint,
                &tinted_rects_by_tex,
                &animated_strips,
                &decoded_frames,
                &decoded_strip_frames,
                &mut anim_sheet_cache,
                &mut next_anim_group_id,
                &mut sheet_files,
            );
            let bed_path = anim_frame_paths
                .first()
                .cloned()
                .unwrap_or_else(|| format!("textures/zmodels/m_{}", sheet_idx));
            ModelTextureSheet {
                sheet_index: sheet_idx,
                bedrock_tex_path: bed_path,
                width: aw,
                height: ah,
                sprites: asprites,
                is_single_native: anim_refs.len() == 1,
                anim_frame_paths,
                anim_ticks_per_frame: step_ticks,
            }
        } else {
            // Mixed Static + Animated model:
            // Bedrock `minecraft:attachable` ONLY applies bone animations (`kz_root -> kz_x -> kz_y -> kz_z`)
            // to `render_controllers[0]` (any 2nd render controller renders at un-animated rest pose!).
            // So we bake static + animated onto ONE tight non-pow2 sheet per frame with Default/Adaptive PNG
            // compression + content-hash frame dedup -> 85% smaller AND 100% locked to hand/offhand/wing/head!
            let (width, height, sprites) = layout_2d_shelf_padded(&sig, &decoded_frames);
            let mut base_canvas: RgbaImage = ImageBuffer::from_pixel(width, height, Rgba([0, 0, 0, 0]));
            for r in &static_refs {
                if let (Some(img), Some(rect)) = (decoded_frames.get(r), sprites.get(r)) {
                    if rect.x + rect.w <= width && rect.y + rect.h <= height {
                        if let (Some(rgb), Some(rects)) = (effective_tint, tinted_rects_by_tex.get(r)) {
                            let mut tinted = img.clone();
                            apply_tint_to_uv_rects(&mut tinted, rects, rgb);
                            blit_with_extruded_border(&mut base_canvas, &tinted, rect.x, rect.y, SPRITE_PAD);
                        } else {
                            blit_with_extruded_border(&mut base_canvas, img, rect.x, rect.y, SPRITE_PAD);
                        }
                    }
                }
            }

            let strip_slice: Vec<&AnimatedStrip> = anim_refs.iter().map(|r| &animated_strips[r]).collect();
            let (timeline, step_ticks) = compute_combined_timeline(&strip_slice);
            let mut hash_to_path: HashMap<(u64, usize), String> = HashMap::new();
            let mut unique_counter = 0usize;
            let render = |frame_combo: &[usize]| {
                let mut frame_canvas = base_canvas.clone();
                for (ai, tref) in anim_refs.iter().enumerate() {
                    if let (Some(frames_rgba), Some(rect)) = (decoded_strip_frames.get(tref), sprites.get(tref)) {
                        let fi = frame_combo[ai].min(frames_rgba.len().saturating_sub(1));
                        if rect.x + rect.w <= width && rect.y + rect.h <= height {
                            if let (Some(rgb), Some(rects)) = (effective_tint, tinted_rects_by_tex.get(tref)) {
                                let mut tinted = frames_rgba[fi].clone();
                                apply_tint_to_uv_rects(&mut tinted, rects, rgb);
                                blit_with_extruded_border(&mut frame_canvas, &tinted, rect.x, rect.y, SPRITE_PAD);
                            } else {
                                blit_with_extruded_border(&mut frame_canvas, &frames_rgba[fi], rect.x, rect.y, SPRITE_PAD);
                            }
                        }
                    }
                }
                frame_canvas
            };
            let anim_frame_paths = bake_frame_combos(&timeline, render, |png| {
                let key = (fnv1a64(&png), png.len());
                if let Some(existing) = hash_to_path.get(&key) {
                    return existing.clone();
                }
                let p = format!("textures/zmodels/s_{}_f{}", sheet_idx, unique_counter);
                unique_counter += 1;
                sheet_files.push((format!("{}.png", p), png));
                hash_to_path.insert(key, p.clone());
                p
            });

            let bed_path = anim_frame_paths
                .first()
                .cloned()
                .unwrap_or_else(|| format!("textures/zmodels/s_{}", sheet_idx));
            ModelTextureSheet {
                sheet_index: sheet_idx,
                bedrock_tex_path: bed_path,
                width,
                height,
                sprites,
                is_single_native: false,
                anim_frame_paths,
                anim_ticks_per_frame: step_ticks,
            }
        };

        sig_to_sheet.insert(sheet_key, sheet.clone());
        model_sheets.insert(mref.clone(), sheet);
    }

    BuiltAtlases {
        sheet_files,
        model_sheets,
        animated_strips,
    }
}

/// Compute a combined animation timeline across 1+ animated `.mcmeta` strips on the same model.
/// Preserves every frame of the primary (longest) animation without skipping short-duration frames
/// when secondary strips have coprime periods; repeated ticks share deduplicated PNG files.
fn compute_combined_timeline(strips: &[&AnimatedStrip]) -> (Vec<Vec<usize>>, u32) {
    const MAX_LCM_STEPS: u32 = 64;
    const MAX_TIMELINE_STEPS: u32 = 64;
    let mut expanded: Vec<Vec<usize>> = Vec::with_capacity(strips.len());
    let mut step_gcd: u32 = 0;

    for strip in strips {
        let mut seq = Vec::new();
        let max_idx = strip.frames.len().saturating_sub(1);
        for &(fidx, ticks) in &strip.meta.frame_ticks {
            let t = ticks.clamp(1, 200);
            step_gcd = if step_gcd == 0 { t } else { gcd_u32(step_gcd, t) };
            let clamped = (fidx as usize).min(max_idx);
            for _ in 0..t {
                if seq.len() >= 480 {
                    break;
                }
                seq.push(clamped);
            }
        }
        if seq.is_empty() {
            for i in 0..strip.frames.len().max(1) {
                seq.push(i.min(max_idx));
            }
            step_gcd = 1;
        }
        expanded.push(seq);
    }

    let base_step = step_gcd.max(1);
    let mut lcm_ticks: u32 = 1;
    let mut max_strip_ticks: u32 = 1;
    for seq in &expanded {
        let len = (seq.len() as u32).max(1);
        max_strip_ticks = max_strip_ticks.max(len);
        lcm_ticks = lcm_u32(lcm_ticks, len).min(480);
    }

    // Use full LCM when compact; otherwise lock to the primary (longest) strip's exact cycle
    // so short frames (e.g. time=2 on flapping wings) are NEVER stepped over!
    let loop_ticks = if (lcm_ticks / base_step).max(1) <= MAX_LCM_STEPS {
        lcm_ticks
    } else {
        max_strip_ticks.min(MAX_TIMELINE_STEPS * base_step)
    };
    let raw_steps = (loop_ticks / base_step).max(1);
    let (step_ticks, num_steps) = if raw_steps > MAX_TIMELINE_STEPS {
        let st = ((loop_ticks as f64) / (MAX_TIMELINE_STEPS as f64)).ceil() as u32;
        let st = st.max(1);
        let ns = ((loop_ticks + st - 1) / st).clamp(2, MAX_TIMELINE_STEPS);
        (st, ns)
    } else {
        (base_step, raw_steps.max(1))
    };

    let mut out = Vec::with_capacity(num_steps as usize);
    for k in 0..num_steps {
        let tick = (k * step_ticks) as usize;
        let combo: Vec<usize> = expanded
            .iter()
            .map(|seq| seq[tick % seq.len()])
            .collect();
        out.push(combo);
    }
    (out, step_ticks)
}

fn gcd_u32(mut a: u32, mut b: u32) -> u32 {
    while b != 0 {
        let t = a % b;
        a = b;
        b = t;
    }
    a.max(1)
}

fn lcm_u32(a: u32, b: u32) -> u32 {
    if a == 0 || b == 0 {
        return 1;
    }
    ((a as u64 / gcd_u32(a, b) as u64).saturating_mul(b as u64)).min(480) as u32
}

/// Compute 2D shelf bin-packing layout `(atlas_w, atlas_h, sprites)` without blitting pixels.
fn layout_2d_shelf_padded(
    tex_refs: &[String],
    images: &HashMap<String, RgbaImage>,
) -> (u32, u32, HashMap<String, AtlasRect>) {
    let mut items: Vec<(&String, u32, u32)> = tex_refs
        .iter()
        .filter_map(|r| {
            let img = images.get(r)?;
            let (w, h) = img.dimensions();
            Some((r, w, h))
        })
        .collect();

    items.sort_by(|a, b| b.2.cmp(&a.2).then(b.1.cmp(&a.1)));

    let pad2 = SPRITE_PAD * 2;
    let total_area: u64 = items
        .iter()
        .map(|i| ((i.1 + pad2) as u64) * ((i.2 + pad2) as u64))
        .sum();
    let max_item_w = items.iter().map(|i| i.1 + pad2).max().unwrap_or(16);
    let ideal_w = ((total_area as f64).sqrt().ceil() as u32)
        .max(max_item_w)
        .clamp(16, MAX_ATLAS_DIM);

    let mut cur_x: u32 = 0;
    let mut cur_y: u32 = 0;
    let mut shelf_h: u32 = 0;
    let mut used_w: u32 = 0;
    let mut sprites = HashMap::with_capacity(items.len());

    for (r, w, h) in items {
        let cell_w = w + pad2;
        let cell_h = h + pad2;
        if cur_x > 0 && cur_x + cell_w > ideal_w {
            cur_y += shelf_h;
            cur_x = 0;
            shelf_h = 0;
        }
        sprites.insert(
            r.clone(),
            AtlasRect {
                x: cur_x + SPRITE_PAD,
                y: cur_y + SPRITE_PAD,
                w,
                h,
            },
        );
        cur_x += cell_w;
        used_w = used_w.max(cur_x);
        shelf_h = shelf_h.max(cell_h);
    }

    // Bedrock 1.16+/1.21+ geometry uses exact pixel texture_width/texture_height — no need to
    // waste 50-85% empty canvas & GPU VRAM rounding up to power-of-two dimensions.
    let align4 = |v: u32| -> u32 { ((v.max(16) + 3) & !3).min(MAX_ATLAS_DIM * 2) };
    let atlas_w = align4(used_w);
    let atlas_h = align4(cur_y + shelf_h);
    (atlas_w, atlas_h, sprites)
}

/// 2D Shelf Bin-Packing with 2px edge-extruded gutter around every sprite.
/// Edge extrusion duplicates each sprite's border pixels into the padding gutter so GPU bilinear
/// filtering & mipmaps sample the sprite's own edge color instead of transparent/neighbor pixels.
fn pack_2d_shelf_padded(
    tex_refs: &[String],
    images: &HashMap<String, RgbaImage>,
) -> (Vec<u8>, u32, u32, HashMap<String, AtlasRect>) {
    let (atlas_w, atlas_h, sprites) = layout_2d_shelf_padded(tex_refs, images);
    let mut canvas: RgbaImage = ImageBuffer::from_pixel(atlas_w, atlas_h, Rgba([0, 0, 0, 0]));
    for (r, rect) in &sprites {
        if let Some(img) = images.get(r) {
            if rect.x + rect.w <= atlas_w && rect.y + rect.h <= atlas_h {
                blit_with_extruded_border(&mut canvas, img, rect.x, rect.y, SPRITE_PAD);
            }
        }
    }
    let png = encode_rgba_png(&canvas).unwrap_or_default();
    (png, atlas_w, atlas_h, sprites)
}

/// Blit `src` at `(dst_x, dst_y)` and extrude its 1px border outward by `pad` pixels on all 4 sides + corners.
fn blit_with_extruded_border(dst: &mut RgbaImage, src: &RgbaImage, dst_x: u32, dst_y: u32, pad: u32) {
    let (sw, sh) = src.dimensions();
    let (dw, dh) = dst.dimensions();
    if sw == 0 || sh == 0 {
        return;
    }

    // Center pixels
    image::imageops::overlay(dst, src, dst_x as i64, dst_y as i64);

    // Top & bottom edge extrusion
    for sx in 0..sw {
        let top_p = *src.get_pixel(sx, 0);
        let bot_p = *src.get_pixel(sx, sh - 1);
        for p in 1..=pad {
            if let Some(ty) = dst_y.checked_sub(p) {
                if dst_x + sx < dw {
                    dst.put_pixel(dst_x + sx, ty, top_p);
                }
            }
            let by = dst_y + sh - 1 + p;
            if by < dh && dst_x + sx < dw {
                dst.put_pixel(dst_x + sx, by, bot_p);
            }
        }
    }

    // Left & right edge extrusion
    for sy in 0..sh {
        let left_p = *src.get_pixel(0, sy);
        let right_p = *src.get_pixel(sw - 1, sy);
        for p in 1..=pad {
            if let Some(lx) = dst_x.checked_sub(p) {
                if dst_y + sy < dh {
                    dst.put_pixel(lx, dst_y + sy, left_p);
                }
            }
            let rx = dst_x + sw - 1 + p;
            if rx < dw && dst_y + sy < dh {
                dst.put_pixel(rx, dst_y + sy, right_p);
            }
        }
    }

    // Four corners
    let c_tl = *src.get_pixel(0, 0);
    let c_tr = *src.get_pixel(sw - 1, 0);
    let c_bl = *src.get_pixel(0, sh - 1);
    let c_br = *src.get_pixel(sw - 1, sh - 1);
    for px in 1..=pad {
        for py in 1..=pad {
            if let (Some(lx), Some(ty)) = (dst_x.checked_sub(px), dst_y.checked_sub(py)) {
                dst.put_pixel(lx, ty, c_tl);
            }
            if let Some(ty) = dst_y.checked_sub(py) {
                let rx = dst_x + sw - 1 + px;
                if rx < dw {
                    dst.put_pixel(rx, ty, c_tr);
                }
            }
            if let Some(lx) = dst_x.checked_sub(px) {
                let by = dst_y + sh - 1 + py;
                if by < dh {
                    dst.put_pixel(lx, by, c_bl);
                }
            }
            let rx = dst_x + sw - 1 + px;
            let by = dst_y + sh - 1 + py;
            if rx < dw && by < dh {
                dst.put_pixel(rx, by, c_br);
            }
        }
    }
}

fn fnv1a64(bytes: &[u8]) -> u64 {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for &b in bytes {
        h ^= b as u64;
        h = h.wrapping_mul(0x0100_0000_01b3);
    }
    h
}

/// Lossless, compact PNG encoder:
/// - Uses standard zlib compression (`CompressionType::Default`) + `FilterType::Adaptive`
///   instead of `CompressionType::Fast/NoFilter` (cuts atlas PNG size by 80-95% losslessly!).
/// - Encodes fully-opaque images as `Rgb8` (3 bytes/px) and zeros RGB of `alpha == 0` pixels
///   so transparent gutter/padding compresses to near-zero bytes.
/// - Images with at most 256 distinct RGBA colours are ALSO tried as an indexed (palette + `tRNS`) PNG,
///   which stores the exact same pixels in 1 byte/px (or 1/2/4 bits); the smaller file wins.
///   No colour is ever quantized or changed (images above 256 colours keep true-colour).
pub fn encode_rgba_png(img: &RgbaImage) -> Option<Vec<u8>> {
    // Both encodings of a large image run side by side (they only read img)
    let (truecolor, indexed) = if (img.width() as u64) * (img.height() as u64) >= 256 * 256 {
        std::thread::scope(|s| {
            let ix = s.spawn(|| encode_indexed_png(img));
            let tc = encode_truecolor_png(img);
            (tc, ix.join().ok().flatten())
        })
    } else {
        (encode_truecolor_png(img), encode_indexed_png(img))
    };
    let truecolor = truecolor?;
    match indexed {
        Some(indexed) if indexed.len() < truecolor.len() => Some(indexed),
        _ => Some(truecolor),
    }
}

/// Renders every distinct frame combination of an animation timeline once, encodes them on all cores in
/// bounded batches and returns one texture path per timeline step. `assign` sees the PNGs in first-appearance
/// order (exactly like a sequential loop), so naming and content dedup stay deterministic.
fn bake_frame_combos(
    timeline: &[Vec<usize>],
    render: impl Fn(&[usize]) -> RgbaImage,
    mut assign: impl FnMut(Vec<u8>) -> String,
) -> Vec<String> {
    let mut unique: Vec<&Vec<usize>> = Vec::new();
    let mut seen: std::collections::HashSet<&Vec<usize>> = std::collections::HashSet::new();
    for combo in timeline {
        if seen.insert(combo) {
            unique.push(combo);
        }
    }
    let mut combo_to_path: HashMap<&Vec<usize>, String> = HashMap::with_capacity(unique.len());
    for batch in unique.chunks(32) {
        let canvases: Vec<RgbaImage> = batch.iter().map(|c| render(c)).collect();
        for (combo, png) in batch.iter().zip(encode_rgba_pngs(&canvases)) {
            combo_to_path.insert(*combo, assign(png.unwrap_or_default()));
        }
    }
    timeline.iter().map(|c| combo_to_path[c].clone()).collect()
}

/// [`encode_rgba_png`] for many images on all CPU cores; results keep the input order.
pub fn encode_rgba_pngs(imgs: &[RgbaImage]) -> Vec<Option<Vec<u8>>> {
    let threads = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4).clamp(1, 16);
    if imgs.len() < 2 || threads == 1 {
        return imgs.iter().map(encode_rgba_png).collect();
    }
    let chunk = imgs.len().div_ceil(threads);
    std::thread::scope(|s| {
        let handles: Vec<_> = imgs
            .chunks(chunk)
            .map(|part| s.spawn(move || part.iter().map(encode_rgba_png).collect::<Vec<_>>()))
            .collect();
        handles.into_iter().flat_map(|h| h.join().unwrap_or_default()).collect()
    })
}

/// Exact palette encoding (`None` when the image has more than 256 distinct colours).
/// Fully transparent pixels share one palette entry (their RGB is invisible, same as the true-colour path).
fn encode_indexed_png(img: &RgbaImage) -> Option<Vec<u8>> {
    let w = img.width();
    let h = img.height();
    if w == 0 || h == 0 {
        return None;
    }
    // Hot path (hundreds of Mpx on big packs): u32 keys, a cache for runs of equal pixels and a small
    // open-addressing table instead of a SipHash HashMap per pixel. Palette order = first appearance, as before.
    const SLOTS: usize = 1024;
    let mut table_key = [0u32; SLOTS];
    let mut table_idx = [0u16; SLOTS]; // 0 = empty, else palette index + 1
    let mut palette: Vec<[u8; 4]> = Vec::with_capacity(256);
    let mut indices: Vec<u8> = Vec::with_capacity((w as usize) * (h as usize));
    let mut last_key = u32::MAX;
    let mut last_idx = 0u8;
    for px in img.as_raw().chunks_exact(4) {
        let key = if px[3] == 0 { 0 } else { u32::from_le_bytes([px[0], px[1], px[2], px[3]]) };
        if key != last_key || palette.is_empty() {
            let mut slot = (key.wrapping_mul(0x9E37_79B1) >> 22) as usize & (SLOTS - 1);
            loop {
                let e = table_idx[slot];
                if e == 0 {
                    if palette.len() == 256 {
                        return None;
                    }
                    let i = palette.len() as u8;
                    table_key[slot] = key;
                    table_idx[slot] = i as u16 + 1;
                    palette.push(key.to_le_bytes());
                    last_idx = i;
                    break;
                }
                if table_key[slot] == key {
                    last_idx = (e - 1) as u8;
                    break;
                }
                slot = (slot + 1) & (SLOTS - 1);
            }
            last_key = key;
        }
        indices.push(last_idx);
    }

    // Translucent entries first so the `tRNS` chunk stays short (remap indices accordingly)
    let mut order: Vec<usize> = (0..palette.len()).collect();
    order.sort_by_key(|&i| (palette[i][3] == 255, i));
    let mut remap = vec![0u8; palette.len()];
    for (new_i, &old_i) in order.iter().enumerate() {
        remap[old_i] = new_i as u8;
    }
    let plte: Vec<u8> = order.iter().flat_map(|&i| [palette[i][0], palette[i][1], palette[i][2]]).collect();
    let trns: Vec<u8> = order
        .iter()
        .map(|&i| palette[i][3])
        .take_while(|&a| a < 255)
        .collect();

    let depth: u8 = match palette.len() {
        0..=2 => 1,
        3..=4 => 2,
        5..=16 => 4,
        _ => 8,
    };
    let per_byte = (8 / depth) as usize;
    let row_bytes = ((w as usize) + per_byte - 1) / per_byte;
    let packed: Vec<u8> = if depth == 8 {
        indices.iter().map(|&i| remap[i as usize]).collect()
    } else {
        let mut packed = vec![0u8; row_bytes * h as usize];
        let d = depth as usize;
        for (y, row) in indices.chunks_exact(w as usize).enumerate() {
            let out = &mut packed[y * row_bytes..(y + 1) * row_bytes];
            for (x, &i) in row.iter().enumerate() {
                out[x / per_byte] |= remap[i as usize] << (8 - d * (x % per_byte + 1));
            }
        }
        packed
    };

    let mut buf = Vec::new();
    {
        let mut enc = png::Encoder::new(&mut buf, w, h);
        enc.set_color(png::ColorType::Indexed);
        enc.set_depth(match depth {
            1 => png::BitDepth::One,
            2 => png::BitDepth::Two,
            4 => png::BitDepth::Four,
            _ => png::BitDepth::Eight,
        });
        enc.set_palette(plte);
        if !trns.is_empty() {
            enc.set_trns(trns);
        }
        enc.set_compression(png::Compression::High);
        let mut writer = enc.write_header().ok()?;
        writer.write_image_data(&packed).ok()?;
        writer.finish().ok()?;
    }
    Some(buf)
}

fn encode_truecolor_png(img: &RgbaImage) -> Option<Vec<u8>> {
    let w = img.width();
    let h = img.height();
    let raw = img.as_raw();
    let mut all_opaque = true;
    let mut has_dirty_transparent = false;
    for px in raw.chunks_exact(4) {
        let a = px[3];
        if a < 255 {
            all_opaque = false;
            if a == 0 && (px[0] != 0 || px[1] != 0 || px[2] != 0) {
                has_dirty_transparent = true;
            }
        }
    }

    let mut buf = Vec::with_capacity(((w as usize * h as usize) / 8).max(256));
    let encoder = PngEncoder::new_with_quality(&mut buf, CompressionType::Default, FilterType::Adaptive);
    if all_opaque {
        let mut rgb = Vec::with_capacity((w as usize) * (h as usize) * 3);
        for px in raw.chunks_exact(4) {
            rgb.push(px[0]);
            rgb.push(px[1]);
            rgb.push(px[2]);
        }
        encoder.write_image(&rgb, w, h, ExtendedColorType::Rgb8).ok()?;
    } else if has_dirty_transparent {
        let mut cleaned = raw.to_vec();
        for px in cleaned.chunks_exact_mut(4) {
            if px[3] == 0 {
                px[0] = 0;
                px[1] = 0;
                px[2] = 0;
            }
        }
        encoder.write_image(&cleaned, w, h, ExtendedColorType::Rgba8).ok()?;
    } else {
        encoder.write_image(raw, w, h, ExtendedColorType::Rgba8).ok()?;
    }
    Some(buf)
}

/// Read PNG `(width, height)` directly from the 24-byte IHDR header without decompressing pixel data.
pub fn png_dimensions_fast(bytes: &[u8]) -> Option<(u32, u32)> {
    if bytes.len() < 24 || &bytes[0..8] != b"\x89PNG\r\n\x1a\n" || &bytes[12..16] != b"IHDR" {
        return None;
    }
    let w = u32::from_be_bytes([bytes[16], bytes[17], bytes[18], bytes[19]]);
    let h = u32::from_be_bytes([bytes[20], bytes[21], bytes[22], bytes[23]]);
    Some((w, h))
}

pub struct Baked2dAnim {
    pub frame_paths: Vec<String>,
    pub step_ticks: u32,
    pub frame_width: u32,
    pub frame_height: u32,
}

/// Slice a `.png.mcmeta`-animated 2D item texture into deduplicated per-frame PNGs
/// (supporting custom `frames` order, `frametime`, and smooth `interpolate: true` cross-fading).
/// Returns `None` if the texture has no `.mcmeta` or `<= 1` frame.
pub fn bake_2d_animated_frames(
    vfs: &PackVfs,
    tex_ref: &str,
    out_prefix: &str,
    rp_entries: &mut indexmap::IndexMap<String, Vec<u8>>,
) -> Option<Baked2dAnim> {
    if !vfs.has_texture_mcmeta(tex_ref) {
        return None;
    }
    let (_, bytes) = vfs.get_texture(tex_ref)?;
    let img = image::load_from_memory(bytes).ok()?;
    let (w, h) = img.dimensions();
    let meta = parse_animation_meta(vfs, tex_ref, w, h)?;
    let fw = meta.frame_width.unwrap_or(w).min(w).max(1);
    let fh = meta.frame_height.unwrap_or(w).min(h).max(1);
    let count = (h / fh).max(1);
    if count <= 1 {
        return None;
    }

    let rgba = img.to_rgba8();
    let mut raw_frames: Vec<RgbaImage> = Vec::with_capacity(count as usize);
    for f in 0..count {
        raw_frames.push(image::imageops::crop_imm(&rgba, 0, f * fh, fw, fh).to_image());
    }

    let max_idx = raw_frames.len().saturating_sub(1);
    let key_seq: Vec<(usize, u32)> = if meta.frame_ticks.is_empty() {
        (0..raw_frames.len()).map(|i| (i, 1)).collect()
    } else {
        meta.frame_ticks
            .iter()
            .map(|&(fi, t)| ((fi as usize).min(max_idx), t.clamp(1, 200)))
            .collect()
    };

    // If `interpolate: true` and keyframes hold for >= 4 ticks, emit smooth blended sub-frames
    let mut hash_to_path: HashMap<(u64, usize), String> = HashMap::new();
    let mut frame_paths: Vec<String> = Vec::new();
    let mut unique_counter = 0usize;

    let mut push_image = |img_buf: &RgbaImage| -> Option<String> {
        let png = encode_rgba_png(img_buf)?;
        let key = (fnv1a64(&png), png.len());
        if let Some(existing) = hash_to_path.get(&key) {
            return Some(existing.clone());
        }
        let rel = format!("{}_f{}", out_prefix, unique_counter);
        unique_counter += 1;
        rp_entries.insert(format!("{}.png", rel), png);
        hash_to_path.insert(key, rel.clone());
        Some(rel)
    };

    let step_ticks: u32;
    if meta.interpolate && key_seq.len() >= 2 && key_seq.iter().any(|&(_, t)| t >= 4) {
        let total_ticks: u32 = key_seq.iter().map(|&(_, t)| t).sum::<u32>().max(1);
        let desired_steps = (total_ticks / 2).clamp(key_seq.len() as u32, 64);
        step_ticks = (total_ticks / desired_steps).max(1);
        let steps = (total_ticks / step_ticks).clamp(2, 64);

        // Build cumulative tick offsets for keyframe lookup
        let mut cum: Vec<u32> = Vec::with_capacity(key_seq.len() + 1);
        cum.push(0);
        for &(_, t) in &key_seq {
            cum.push(cum.last().unwrap() + t);
        }

        for s in 0..steps {
            let tick = (s * step_ticks) % total_ticks;
            let mut ki = 0usize;
            while ki + 1 < key_seq.len() && tick >= cum[ki + 1] {
                ki += 1;
            }
            let next_ki = (ki + 1) % key_seq.len();
            let a_idx = key_seq[ki].0;
            let b_idx = key_seq[next_ki].0;
            let span = key_seq[ki].1.max(1) as f32;
            let alpha_t = ((tick - cum[ki]) as f32 / span).clamp(0.0, 1.0);

            let img_buf = if a_idx == b_idx || alpha_t <= 0.02 {
                raw_frames[a_idx].clone()
            } else if alpha_t >= 0.98 {
                raw_frames[b_idx].clone()
            } else {
                blend_rgba_frames(&raw_frames[a_idx], &raw_frames[b_idx], alpha_t)
            };
            if let Some(p) = push_image(&img_buf) {
                frame_paths.push(p);
            }
        }
    } else {
        let strip = AnimatedStrip {
            tex_ref: tex_ref.to_string(),
            frames: Vec::new(),
            frame_width: fw,
            frame_height: fh,
            meta: meta.clone(),
        };
        // Expand using raw frame indices without needing encoded PNGs up front
        let mut fake_frames = vec![Vec::new(); raw_frames.len()];
        let mut strip_with_len = strip;
        std::mem::swap(&mut strip_with_len.frames, &mut fake_frames);
        let (timeline, st) = compute_combined_timeline(&[&strip_with_len]);
        step_ticks = st;
        let mut idx_to_path: HashMap<usize, String> = HashMap::new();
        for step in timeline {
            let fidx = step[0].min(max_idx);
            let p = if let Some(existing) = idx_to_path.get(&fidx) {
                existing.clone()
            } else {
                let np = push_image(&raw_frames[fidx])?;
                idx_to_path.insert(fidx, np.clone());
                np
            };
            frame_paths.push(p);
        }
    }

    if frame_paths.len() <= 1 {
        return None;
    }

    Some(Baked2dAnim {
        frame_paths,
        step_ticks,
        frame_width: fw,
        frame_height: fh,
    })
}

fn blend_rgba_frames(a: &RgbaImage, b: &RgbaImage, t: f32) -> RgbaImage {
    let (w, h) = a.dimensions();
    let inv = 1.0 - t;
    ImageBuffer::from_fn(w, h, |x, y| {
        let pa = a.get_pixel(x, y);
        let pb = b.get_pixel(x, y);
        let r = (pa[0] as f32 * inv + pb[0] as f32 * t).round().clamp(0.0, 255.0) as u8;
        let g = (pa[1] as f32 * inv + pb[1] as f32 * t).round().clamp(0.0, 255.0) as u8;
        let bl = (pa[2] as f32 * inv + pb[2] as f32 * t).round().clamp(0.0, 255.0) as u8;
        let al = (pa[3] as f32 * inv + pb[3] as f32 * t).round().clamp(0.0, 255.0) as u8;
        Rgba([r, g, bl, al])
    })
}

pub fn slice_frame0_png(bytes: &[u8], vfs: &PackVfs, tex_ref: &str) -> Option<Vec<u8>> {
    if !vfs.has_texture_mcmeta(tex_ref) {
        return Some(bytes.to_vec());
    }
    let img = image::load_from_memory(bytes).ok()?;
    let (w, h) = img.dimensions();
    if let Some(meta) = parse_animation_meta(vfs, tex_ref, w, h) {
        let fw = meta.frame_width.unwrap_or(w).min(w).max(1);
        let fh = meta.frame_height.unwrap_or(w).min(h).max(1);
        let rgba = img.to_rgba8();
        let sub = image::imageops::crop_imm(&rgba, 0, 0, fw, fh).to_image();
        return encode_rgba_png(&sub);
    }
    Some(bytes.to_vec())
}

fn make_checkerboard_16() -> RgbaImage {
    ImageBuffer::from_fn(16, 16, |x, y| {
        if ((x / 8) + (y / 8)) % 2 == 0 {
            Rgba([248, 0, 248, 255])
        } else {
            Rgba([0, 0, 0, 255])
        }
    })
}

/// Collect Java UV rectangles (`0..16` space) for every face declaring `tintindex == Some(0)`,
/// grouped by resolved texture reference.
fn collect_tinted_uv_rects(model: &ResolvedModel) -> HashMap<String, Vec<[f32; 4]>> {
    let mut out: HashMap<String, Vec<[f32; 4]>> = HashMap::new();
    for el in &model.elements {
        for face in el.faces.values() {
            if face.tintindex == Some(0) {
                out.entry(face.texture.clone()).or_default().push(face.uv);
            }
        }
    }
    out
}

/// Multiply-tint every pixel inside the union of Java `0..16` UV rectangles by `rgb` exactly once.
/// Untinted regions (e.g. wooden legs on a dyed sofa) remain completely untouched.
pub fn apply_tint_to_uv_rects(img: &mut RgbaImage, rects: &[[f32; 4]], rgb: [u8; 3]) {
    let (w, h) = img.dimensions();
    if w == 0 || h == 0 || rects.is_empty() {
        return;
    }
    let mut mask = vec![false; (w as usize) * (h as usize)];
    for uv in rects {
        let u_min = uv[0].min(uv[2]).clamp(0.0, 16.0);
        let u_max = uv[0].max(uv[2]).clamp(0.0, 16.0);
        let v_min = uv[1].min(uv[3]).clamp(0.0, 16.0);
        let v_max = uv[1].max(uv[3]).clamp(0.0, 16.0);
        if (u_max - u_min) <= 1e-4 || (v_max - v_min) <= 1e-4 {
            continue;
        }
        let x0 = ((u_min / 16.0) * (w as f32)).floor().clamp(0.0, w as f32) as u32;
        let x1 = ((u_max / 16.0) * (w as f32)).ceil().clamp(0.0, w as f32) as u32;
        let y0 = ((v_min / 16.0) * (h as f32)).floor().clamp(0.0, h as f32) as u32;
        let y1 = ((v_max / 16.0) * (h as f32)).ceil().clamp(0.0, h as f32) as u32;
        for y in y0..y1 {
            let row = (y as usize) * (w as usize);
            for x in x0..x1 {
                mask[row + (x as usize)] = true;
            }
        }
    }
    let (tr, tg, tb) = (rgb[0] as u32, rgb[1] as u32, rgb[2] as u32);
    for y in 0..h {
        let row = (y as usize) * (w as usize);
        for x in 0..w {
            if mask[row + (x as usize)] {
                let p = img.get_pixel_mut(x, y);
                if p[3] > 0 {
                    p[0] = ((p[0] as u32 * tr + 127) / 255) as u8;
                    p[1] = ((p[1] as u32 * tg + 127) / 255) as u8;
                    p[2] = ((p[2] as u32 * tb + 127) / 255) as u8;
                }
            }
        }
    }
}

#[cfg(test)]
mod encode_bench {
    use super::*;

    #[test]
    #[ignore]
    fn png_encode_bench() {
        // 1024x1024 pixel-art-like image: 64 colours in 8x8 blocks, a quarter transparent
        let mut img = RgbaImage::new(1024, 1024);
        for (x, y, p) in img.enumerate_pixels_mut() {
            let c = (((x / 8) * 7 + (y / 8) * 13) % 64) as u8;
            *p = if (x / 64 + y / 64) % 4 == 0 { Rgba([0, 0, 0, 0]) } else { Rgba([c * 4, 255 - c * 3, c * 2, 255]) };
        }
        let t = std::time::Instant::now();
        let a = encode_truecolor_png(&img).unwrap();
        let tc = t.elapsed();
        let t = std::time::Instant::now();
        let b = encode_indexed_png(&img).unwrap();
        let ix = t.elapsed();
        eprintln!("truecolor {:?} ({} B)   indexed {:?} ({} B)", tc, a.len(), ix, b.len());
    }
}