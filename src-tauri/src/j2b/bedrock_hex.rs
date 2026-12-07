//! Dynamic, zero-collision Bedrock Hex RGB Gradient font generator (V2: 3-Tier High-Key Bright-Shell)
//! for KaizerHUD Studio J2B.
//!
//! Scans all existing `font/glyph_XX.png` files already present in the Bedrock resource pack
//! (both from J2B's Java font extraction AND from any merged Bedrock packs), automatically
//! avoids every occupied page plus all Emoji PUA (`E0-F8`), Thai (`0E`), CJK/Hangul (`30-9F`,
//! `AC-D7`, `F9-FF`), and RTL pages, then allocates clean proportional non-PUA pages using a
//! 3-tier priority budget:
//!   - Tier 0 (`core`, 69 chars: `A-Z a-z 0-9 . : - ! ? $ %`): up to 64 High-Key Bright-Shell base colors (~1,350+ shades)
//!   - Tier 1 (`smallcaps`, 25 chars: `ᴀ`..`ᴢ` e.g. `ᴛᴇꜱᴛ`): up to 34 base colors (~800+ shades)
//!   - Tier 2 (`symbols`, 51 chars: remaining ASCII punctuation + 26 server symbols): up to 12–16 base colors (~310–400 shades)
//!
//! All base colors lie on the bright outer RGB shell (`max(R,G,B) == 255`, fine 16-level grid step 17)
//! with extra perceptual weight on bright/pastel gradients and luminance-preserving CIELAB (`wL = 1.5`),
//! eliminating muddy dark dips and banding along smooth gradients.

use crate::j2b::atlas::encode_rgba_png;
use crate::j2b::vfs::PackVfs;
use image::{GenericImageView, ImageBuffer, Rgba, RgbaImage};
use indexmap::IndexMap;
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

const BASE_ATLAS_PNG: &[u8] = include_bytes!("../../assets/bedrockhex_atlas.png");

const ASCII_START: u32 = 0x21;
const ASCII_END: u32 = 0x7E;
const LUMINANCE_WEIGHT: f32 = 1.25;

const TARGET_CORE_BASES: usize = 64;
const TARGET_SMALLCAPS_BASES: usize = 34;
const TARGET_SYMBOLS_BASES: usize = 12;

/// 25 Small Caps + 26 Popular Server Symbols (exact order matching `bedrockhex_atlas.png`).
const SMALLCAPS_CHARS: &[char] = &[
    '\u{1D00}', '\u{0299}', '\u{1D04}', '\u{1D05}', '\u{1D07}', '\u{A730}', '\u{0262}', '\u{029C}',
    '\u{026A}', '\u{1D0A}', '\u{1D0B}', '\u{029F}', '\u{1D0D}', '\u{0274}', '\u{1D0F}', '\u{1D18}',
    '\u{01EB}', '\u{0280}', '\u{A731}', '\u{1D1B}', '\u{1D1C}', '\u{1D20}', '\u{1D21}', '\u{028F}',
    '\u{1D22}',
];

const SERVER_SYMBOL_CHARS: &[char] = &[
    '\u{00AB}', '\u{00BB}', '\u{2022}', '\u{2039}', '\u{203A}', '\u{2605}', '\u{2606}', '\u{2726}',
    '\u{2727}', '\u{2756}', '\u{2666}', '\u{2665}', '\u{2764}', '\u{2714}', '\u{2718}', '\u{26A1}',
    '\u{2694}', '\u{25B8}', '\u{25B9}', '\u{279C}', '\u{27A4}', '\u{2502}', '\u{2503}', '\u{2501}',
    '\u{2500}', '\u{2550}',
];

/// Exact calibrated Minecraft Bedrock 1.21+ § tint RGB table (26 safe colors, excluding §m/§n).
const BEDROCK_TINTS_26: &[(char, u8, u8, u8)] = &[
    ('0', 0x00, 0x00, 0x00),
    ('1', 0x00, 0x00, 0xAA),
    ('2', 0x00, 0xAA, 0x00),
    ('3', 0x00, 0xAA, 0xAA),
    ('4', 0xAA, 0x00, 0x00),
    ('5', 0xAA, 0x00, 0xAA),
    ('6', 0xFF, 0xAA, 0x00),
    ('7', 0xC6, 0xC6, 0xC6),
    ('8', 0x55, 0x55, 0x55),
    ('9', 0x44, 0x7F, 0xFF),
    ('a', 0x55, 0xFF, 0x55),
    ('b', 0x55, 0xFF, 0xFF),
    ('c', 0xFF, 0x55, 0x55),
    ('d', 0xFF, 0x55, 0xFF),
    ('e', 0xFF, 0xFF, 0x55),
    ('f', 0xFF, 0xFF, 0xFF),
    ('g', 0xEF, 0xCE, 0x16),
    ('h', 0xD9, 0xCC, 0xB8),
    ('i', 0xA9, 0xB4, 0xB7),
    ('j', 0x8F, 0x72, 0x7D),
    ('p', 0xFF, 0xBF, 0x1E),
    ('q', 0x13, 0xA0, 0x45),
    ('s', 0x5F, 0xEC, 0xFF),
    ('t', 0x57, 0x7B, 0xFF),
    ('u', 0xB6, 0x6C, 0xDD),
    ('v', 0xFF, 0x6A, 0x00),
];

/// Candidate proportional, non-CJK, non-PUA, non-Thai, non-RTL Unicode 7.0+ page tables (34 safe pages, ~5,900 slots).
/// Any page already present in `rp_entries/font/glyph_XX.png` is skipped automatically!
const CANDIDATE_PAGES: &[(u8, &[(u32, u32)])] = &[
    // Tier 1: Ultra-clean zero-shaping pages (preferred first)
    (0x14, &[(0x1400, 0x14FF)]),
    (0x15, &[(0x1500, 0x15FF)]),
    (0x28, &[(0x2800, 0x28FF)]),
    (0x29, &[(0x2900, 0x29FF)]),
    (0x2A, &[(0x2A00, 0x2AFF)]),
    (0xA5, &[(0xA500, 0xA5FF)]),
    (0x12, &[
        (0x1200, 0x1248), (0x124A, 0x124D), (0x1250, 0x1256), (0x125A, 0x125D),
        (0x1260, 0x1288), (0x128A, 0x128D), (0x1290, 0x12B0), (0x12B2, 0x12B5),
        (0x12B8, 0x12BE), (0x12C2, 0x12C5), (0x12C8, 0x12D6), (0x12D8, 0x12FF),
    ]),
    (0x13, &[
        (0x1300, 0x1310), (0x1312, 0x1315), (0x1318, 0x135A), (0x1360, 0x137C),
        (0x1380, 0x1399), (0x13A0, 0x13F4),
    ]),
    (0x1F, &[
        (0x1F00, 0x1F15), (0x1F18, 0x1F1D), (0x1F20, 0x1F45), (0x1F48, 0x1F4D),
        (0x1F50, 0x1F57), (0x1F5F, 0x1F7D), (0x1F80, 0x1FB4), (0x1FB6, 0x1FBC),
        (0x1FC2, 0x1FC4), (0x1FC6, 0x1FCC), (0x1FD0, 0x1FD3), (0x1FD6, 0x1FDB),
        (0x1FE0, 0x1FEC), (0x1FF2, 0x1FF4), (0x1FF6, 0x1FFC),
    ]),
    (0x1E, &[(0x1E00, 0x1EFF)]),
    (0x22, &[(0x2200, 0x22FF)]), // Mathematical Operators (256 clean narrow proportional LTR slots)
    (0x23, &[(0x2300, 0x2319), (0x231C, 0x2328), (0x232B, 0x23E8)]), // Narrow Misc Technical (skips wide emojis)
    (0x24, &[(0x2400, 0x2426), (0x2440, 0x244A), (0x2460, 0x24FF)]),
    (0xA4, &[(0xA4D0, 0xA4FF)]), // Lisu (48 clean narrow LTR; skips Yi Radicals A490..A4C6 which are Fullwidth)
    (0xA6, &[(0xA600, 0xA62B), (0xA640, 0xA66E), (0xA680, 0xA69D)]),
    (0xAB, &[
        (0xAB01, 0xAB06), (0xAB09, 0xAB0E), (0xAB11, 0xAB16), (0xAB20, 0xAB26),
        (0xAB28, 0xAB2E), (0xAB30, 0xAB5A), (0xAB5C, 0xAB5F), (0xAB70, 0xABBF),
    ]),
    (0x05, &[(0x0531, 0x0556), (0x0561, 0x0587)]), // Armenian only (skips Cyrillic Supp & Hebrew RTL)
    (0x10, &[
        // Georgian only (skips Myanmar 1000..109F which triggers complex shaping / wide spacing on Bedrock)
        (0x10A0, 0x10C5), (0x10D0, 0x10FA),
    ]),
    // Tier 2: Strictly Lo/Nd/So LTR pages (auto-skipped if occupied in pack)
    (0x16, &[(0x1600, 0x167F), (0x1681, 0x169A), (0x16A0, 0x16EA)]),
    (0x17, &[
        (0x1700, 0x1711), (0x1720, 0x1731), (0x1740, 0x1751), (0x1760, 0x176C),
        (0x176E, 0x1770), (0x1780, 0x17B3), (0x17DC, 0x17DC), (0x17E0, 0x17E9),
    ]),
    (0x18, &[
        (0x1810, 0x1819), (0x1820, 0x1842), (0x1844, 0x1877), (0x1880, 0x1884),
        (0x1887, 0x18A8), (0x18AA, 0x18AA), (0x18B0, 0x18F5),
    ]),
    (0x19, &[
        (0x1900, 0x191E), (0x1946, 0x196D), (0x1970, 0x1974), (0x1980, 0x19AB),
        (0x19B0, 0x19C9), (0x19D0, 0x19D9),
    ]),
    (0x1A, &[
        (0x1A00, 0x1A16), (0x1A20, 0x1A54), (0x1A80, 0x1A89), (0x1A90, 0x1A99),
    ]),
    (0x1B, &[
        (0x1B05, 0x1B33), (0x1B45, 0x1B4B), (0x1B50, 0x1B59), (0x1B83, 0x1BA0),
        (0x1BAE, 0x1BE5),
    ]),
    (0x1C, &[
        (0x1C00, 0x1C23), (0x1C40, 0x1C49), (0x1C4D, 0x1C77), (0x1CE9, 0x1CEC),
        (0x1CEE, 0x1CF1), (0x1CF5, 0x1CF6),
    ]),
    (0x2B, &[(0x2B00, 0x2B1A), (0x2B1D, 0x2B4C)]), // Skips wide emoji squares/stars 2B1B..2B1C, 2B50, 2B55
    (0x2C, &[
        (0x2C00, 0x2C2E), (0x2C30, 0x2C5E), (0x2C60, 0x2CE4), (0x2CEB, 0x2CEE),
        (0x2CF2, 0x2CF3),
    ]),
    (0x2D, &[
        (0x2D00, 0x2D25), (0x2D30, 0x2D67), (0x2D80, 0x2D96), (0x2DA0, 0x2DA6),
        (0x2DA8, 0x2DAE), (0x2DB0, 0x2DB6), (0x2DB8, 0x2DBE), (0x2DC0, 0x2DC6),
        (0x2DC8, 0x2DCE), (0x2DD0, 0x2DD6), (0x2DD8, 0x2DDE),
    ]),
    // Latin Extended-D (strictly skips SmallCaps A730, A731, A7AF)
    (0xA7, &[
        (0xA722, 0xA72F), (0xA732, 0xA76F), (0xA771, 0xA787), (0xA78B, 0xA78E),
        (0xA790, 0xA793), (0xA7A0, 0xA7AA),
    ]),
    (0xA8, &[
        (0xA800, 0xA801), (0xA803, 0xA805), (0xA807, 0xA80A), (0xA80C, 0xA822),
        (0xA840, 0xA873), (0xA882, 0xA8B3), (0xA8D0, 0xA8D9), (0xA8F2, 0xA8F7),
    ]),
    // Skips Hangul Jamo Extended-A (A960..A97F = Fullwidth) & Myanmar Extended-B (A9E0..A9FE)
    (0xA9, &[
        (0xA900, 0xA925), (0xA930, 0xA946), (0xA984, 0xA9B2),
        (0xA9D0, 0xA9D9),
    ]),
    // Skips Myanmar Extended-A (AA60..AA7F)
    (0xAA, &[
        (0xAA00, 0xAA28), (0xAA40, 0xAA42), (0xAA44, 0xAA4B), (0xAA50, 0xAA59),
        (0xAA80, 0xAAAF), (0xAAB1, 0xAAB1), (0xAAB5, 0xAAB6), (0xAAB9, 0xAABD),
        (0xAAC0, 0xAAC0), (0xAAC2, 0xAAC2), (0xAADB, 0xAADC), (0xAAE0, 0xAAEA),
        (0xAAF2, 0xAAF2),
    ]),
    // Tier 3: Additional clean LTR Indic fallback pages (only used when many Tier 1/2 pages are occupied)
    (0x09, &[
        (0x0904, 0x0939), (0x0958, 0x0961), (0x0966, 0x096F), (0x0985, 0x098C),
        (0x098F, 0x0990), (0x0993, 0x09A8), (0x09AA, 0x09B0), (0x09B2, 0x09B2),
        (0x09B6, 0x09B9), (0x09DC, 0x09DD), (0x09DF, 0x09E1), (0x09E6, 0x09F1),
    ]),
    (0x0A, &[
        (0x0A05, 0x0A0A), (0x0A0F, 0x0A10), (0x0A13, 0x0A28), (0x0A2A, 0x0A30),
        (0x0A32, 0x0A33), (0x0A35, 0x0A36), (0x0A38, 0x0A39), (0x0A59, 0x0A5C),
        (0x0A66, 0x0A6F), (0x0A85, 0x0A8D), (0x0A8F, 0x0A91), (0x0A93, 0x0AA8),
        (0x0AAA, 0x0AB0), (0x0AB2, 0x0AB3), (0x0AB5, 0x0AB9), (0x0AE6, 0x0AEF),
    ]),
    (0x0B, &[
        (0x0B05, 0x0B0C), (0x0B0F, 0x0B10), (0x0B13, 0x0B28), (0x0B2A, 0x0B30),
        (0x0B32, 0x0B33), (0x0B35, 0x0B39), (0x0B5C, 0x0B5D), (0x0B5F, 0x0B61),
        (0x0B66, 0x0B6F), (0x0B85, 0x0B8A), (0x0B8E, 0x0B90), (0x0B92, 0x0B95),
        (0x0B99, 0x0B9A), (0x0B9C, 0x0B9C), (0x0B9E, 0x0B9F), (0x0BA3, 0x0BA4),
        (0x0BA8, 0x0BAA), (0x0BAE, 0x0BB9), (0x0BE6, 0x0BEF),
    ]),
    (0x0C, &[
        (0x0C05, 0x0C0C), (0x0C0E, 0x0C10), (0x0C12, 0x0C28), (0x0C2A, 0x0C39),
        (0x0C66, 0x0C6F), (0x0C85, 0x0C8C), (0x0C8E, 0x0C90), (0x0C92, 0x0CA8),
        (0x0CAA, 0x0CB3), (0x0CB5, 0x0CB9), (0x0CE6, 0x0CEF),
    ]),
    (0x0D, &[
        (0x0D05, 0x0D0C), (0x0D0E, 0x0D10), (0x0D12, 0x0D3A), (0x0D66, 0x0D6F),
        (0x0D85, 0x0D96), (0x0D9A, 0x0DB1), (0x0DB3, 0x0DBB), (0x0DBD, 0x0DBD),
        (0x0DC0, 0x0DC6),
    ]),
];

#[derive(Debug, Clone)]
pub struct BedrockHexResult {
    pub manifest_json: Value,
    pub sheets_added: usize,
    pub base_colors_count: usize,
    pub unique_shades: usize,
    pub mapped_chars_count: usize,
    pub used_pages: Vec<String>,
    pub skipped_pages: Vec<String>,
}

/// Detect all `font/glyph_XX.png` pages already occupied in `rp_entries` (plus any extra detected pages).
pub fn detect_occupied_glyph_pages(
    rp_entries: &IndexMap<String, Vec<u8>>,
    extra_occupied: &BTreeSet<u8>,
) -> BTreeSet<u8> {
    let mut occupied = extra_occupied.clone();
    // Always protect ASCII (00), Thai (0E), Surrogates (D8-DF), and Emoji PUA (E0-F8)
    occupied.insert(0x00);
    occupied.insert(0x0E);
    for p in 0xD8..=0xF8 {
        occupied.insert(p);
    }
    for key in rp_entries.keys() {
        let low = key.to_ascii_lowercase();
        if let Some(rest) = low.strip_prefix("font/glyph_") {
            if let Some(hex_str) = rest.strip_suffix(".png") {
                if hex_str.len() == 2 {
                    if let Ok(page) = u8::from_str_radix(hex_str, 16) {
                        occupied.insert(page);
                    }
                }
            }
        }
    }
    occupied
}

fn is_core_ascii(ch: char) -> bool {
    ch.is_ascii_alphanumeric() || matches!(ch, '.' | ':' | '-' | '!' | '?' | '$' | '%')
}

/// Compress a sorted/ordered list of codepoints into minimal `[start, end]` inclusive ranges.
fn compress_ranges(cps: &[u32]) -> Vec<[u32; 2]> {
    let mut out: Vec<[u32; 2]> = Vec::new();
    for &cp in cps {
        if let Some(last) = out.last_mut() {
            if cp == last[1] + 1 {
                last[1] = cp;
                continue;
            }
        }
        out.push([cp, cp]);
    }
    out
}

/// Dynamically allocate collision-free non-PUA proportional glyph sheets for Bedrock Hex RGB (V2 3-Tier),
/// inject the generated `font/glyph_XX.png` files into `rp_entries`, and return the manifest
/// JSON for `plugins/KaizerCore/bedrockhex.json`.
pub fn inject_bedrock_hex(
    rp_entries: &mut IndexMap<String, Vec<u8>>,
    vfs: Option<&PackVfs>,
    extra_occupied_pages: &BTreeSet<u8>,
) -> Result<BedrockHexResult, String> {
    let occupied = detect_occupied_glyph_pages(rp_entries, extra_occupied_pages);

    // 1. Build the 3 priority character tiers (sum = 145 chars, matching `bedrockhex_atlas.png`)
    let mut core_chars: Vec<char> = Vec::with_capacity(69);
    let mut rare_ascii_chars: Vec<char> = Vec::with_capacity(25);
    for cp in ASCII_START..=ASCII_END {
        if let Some(ch) = char::from_u32(cp) {
            if is_core_ascii(ch) {
                core_chars.push(ch);
            } else {
                rare_ascii_chars.push(ch);
            }
        }
    }
    let smallcaps_chars: Vec<char> = SMALLCAPS_CHARS.to_vec();
    let mut symbol_chars: Vec<char> = Vec::with_capacity(rare_ascii_chars.len() + SERVER_SYMBOL_CHARS.len());
    symbol_chars.extend_from_slice(&rare_ascii_chars);
    symbol_chars.extend_from_slice(SERVER_SYMBOL_CHARS);

    let total_mapped_chars = core_chars.len() + smallcaps_chars.len() + symbol_chars.len();

    // Build char -> atlas index map (94 ASCII 0x21..=0x7E -> 0..94, SmallCaps -> 94..119, Symbols -> 119..145)
    let mut atlas_index_map: HashMap<char, usize> = HashMap::with_capacity(total_mapped_chars);
    for cp in ASCII_START..=ASCII_END {
        if let Some(ch) = char::from_u32(cp) {
            atlas_index_map.insert(ch, (cp - ASCII_START) as usize);
        }
    }
    for (i, &ch) in SMALLCAPS_CHARS.iter().enumerate() {
        atlas_index_map.insert(ch, 94 + i);
    }
    for (i, &ch) in SERVER_SYMBOL_CHARS.iter().enumerate() {
        atlas_index_map.insert(ch, 94 + SMALLCAPS_CHARS.len() + i);
    }

    // 2. Collect free proportional slots by dynamically skipping every occupied page.
    //    Reserve the first clean page with >= 190 slots exclusively as a dedicated pure-white 256x256
    //    decoration page (16x16 per cell gives a clean transparent gap above the underline and exact
    //    Java-aligned strikethrough height, while keeping all colored BedrockHex sheets at native 128x128).
    let mut deco_chars: Vec<char> = Vec::with_capacity(95);
    deco_chars.push(' ');
    for cp in ASCII_START..=ASCII_END {
        if let Some(ch) = char::from_u32(cp) {
            deco_chars.push(ch);
        }
    }
    let deco_needed = deco_chars.len() * 2;

    let mut deco_page: Option<(u8, Vec<u32>)> = None;
    let mut all_slots: Vec<u32> = Vec::with_capacity(6000);
    let mut skipped_pages: Vec<String> = Vec::new();
    for &(page, ranges) in CANDIDATE_PAGES {
        if occupied.contains(&page) {
            skipped_pages.push(format!("{:02X}", page));
            continue;
        }
        let mut page_slots: Vec<u32> = Vec::new();
        for &(start, end) in ranges {
            for cp in start..=end {
                page_slots.push(cp);
            }
        }
        if deco_page.is_none() && page_slots.len() >= deco_needed {
            deco_page = Some((page, page_slots));
        } else {
            all_slots.extend_from_slice(&page_slots);
        }
    }

    // If the pack is extremely tight on font pages, fall back to reclaiming the decoration page for colors
    if all_slots.len() < total_mapped_chars * 8 {
        if let Some((_, page_slots)) = deco_page.take() {
            let mut combined = page_slots;
            combined.extend_from_slice(&all_slots);
            all_slots = combined;
        }
    }

    let avail = all_slots.len();
    if avail < total_mapped_chars * 8 {
        return Err(format!(
            "Not enough free proportional font pages for BedrockHex (found {} slots, need >= {})",
            avail,
            total_mapped_chars * 8
        ));
    }

    // 3. Compute dynamic 3-tier base-color budgets that fit cleanly into `avail`
    let (core_bases, smallcaps_bases, symbols_bases) = compute_tier_budgets(
        avail,
        core_chars.len(),
        smallcaps_chars.len(),
        symbol_chars.len(),
    );
    let max_bases = core_bases.max(smallcaps_bases).max(symbols_bases);

    // 4. Optimize `max_bases` High-Key Bright-Shell base colors in luminance-weighted CIELAB
    let (base_colors, unique_shades) = build_optimal_base_colors(max_bases);

    // 5. Load base 8x8 glyph masks (native vanilla 128x128 sheet resolution — prevents Bedrock MCPE-184059
    //    RGB channel-splitting bug when downscaling 256x256 sheets at GUI Scale 1x / windowed mode, and uses 4x less VRAM)
    let base_atlas = image::load_from_memory(BASE_ATLAS_PNG)
        .map_err(|e| format!("Failed to decode bundled bedrockhex_atlas.png: {}", e))?
        .to_rgba8();
    let custom_ascii_img: Option<RgbaImage> = find_pack_ascii_font(rp_entries, vfs);

    let mut mask_cache: HashMap<char, RgbaImage> = HashMap::with_capacity(total_mapped_chars);
    for (&ch, &atlas_idx) in &atlas_index_map {
        let mut cell8 = ImageBuffer::from_pixel(8, 8, Rgba([0, 0, 0, 0]));
        let code = ch as u32;
        if (ASCII_START..=ASCII_END).contains(&code) {
            if let Some(ref custom) = custom_ascii_img {
                let cw = (custom.width() / 16).max(1);
                let ch_h = (custom.height() / 16).max(1);
                let scol = (code & 0x0F) * cw;
                let srow = ((code >> 4) & 0x0F) * ch_h;
                for y in 0..8u32 {
                    let sy = srow + (y * ch_h) / 8;
                    for x in 0..8u32 {
                        let sx = scol + (x * cw) / 8;
                        if sx < custom.width() && sy < custom.height() {
                            let px = *custom.get_pixel(sx, sy);
                            if px[3] > 0 {
                                cell8.put_pixel(x, y, Rgba([px[0], px[1], px[2], 255]));
                            }
                        }
                    }
                }
                mask_cache.insert(ch, cell8);
                continue;
            }
        }
        let acol = ((atlas_idx % 16) as u32) * 16;
        let arow = ((atlas_idx / 16) as u32) * 16;
        for y in 0..8u32 {
            for x in 0..8u32 {
                // Sample 2x2 block cleanly so thin 1px strokes in symbols never vanish
                let mut picked = *base_atlas.get_pixel(acol + x * 2, arow + y * 2);
                if picked[3] == 0 {
                    for &(ox, oy) in &[(1u32, 0u32), (0, 1), (1, 1)] {
                        let cand = *base_atlas.get_pixel(acol + x * 2 + ox, arow + y * 2 + oy);
                        if cand[3] > 0 {
                            picked = cand;
                            break;
                        }
                    }
                }
                if picked[3] > 0 {
                    cell8.put_pixel(x, y, Rgba([picked[0], picked[1], picked[2], 255]));
                }
            }
        }
        mask_cache.insert(ch, cell8);
    }

    // 6. Partition `all_slots` cleanly across the 3 tiers and render tinted 128x128 `font/glyph_XX.png` sheets
    let tier_defs: [(&str, &[char], usize); 3] = [
        ("core", &core_chars, core_bases),
        ("smallcaps", &smallcaps_chars, smallcaps_bases),
        ("symbols", &symbol_chars, symbols_bases),
    ];

    let mut page_sheets: BTreeMap<u8, RgbaImage> = BTreeMap::new();
    let mut tiers_json: Vec<Value> = Vec::with_capacity(3);
    let mut cursor = 0usize;

    // 6a. Render dedicated pure-white 256x256 (16x16 per cell) Underlined & Strikethrough ASCII sheet.
    //     Using 16x16 cells (pure white = immune to RGB subpixel fringing) gives:
    //       - Underline at row 15 with row 14 transparent -> clean visible gap below letters (rows 0..13)
    //       - Strikethrough at rows 8..=9 -> exact Java y=4 strike height, keeping 'e' loop (rows 6..7),
    //         't' crossbar (rows 4..5), and 'r' arch (rows 4..7) crisp and open!
    let decorations_json: Option<Value> = if let Some((deco_page_id, ref deco_slots)) = deco_page {
        let under_slots = &deco_slots[0..deco_chars.len()];
        let strike_slots = &deco_slots[deco_chars.len()..deco_chars.len() * 2];
        let mut deco_sheet: RgbaImage = ImageBuffer::from_pixel(256, 256, Rgba([0, 0, 0, 0]));

        for (ci, &ch) in deco_chars.iter().enumerate() {
            let mut cell16: RgbaImage = ImageBuffer::from_pixel(16, 16, Rgba([0, 0, 0, 0]));
            let mut max_x: u32 = if ch == ' ' { 7 } else { 0 };
            let code = ch as u32;
            if (ASCII_START..=ASCII_END).contains(&code) {
                if let Some(ref custom) = custom_ascii_img {
                    let cw = (custom.width() / 16).max(1);
                    let ch_h = (custom.height() / 16).max(1);
                    let scol = (code & 0x0F) * cw;
                    let srow = ((code >> 4) & 0x0F) * ch_h;
                    for y in 0..16u32 {
                        let sy = srow + (y * ch_h) / 16;
                        for x in 0..16u32 {
                            let sx = scol + (x * cw) / 16;
                            if sx < custom.width() && sy < custom.height() {
                                let px = *custom.get_pixel(sx, sy);
                                if px[3] > 0 {
                                    cell16.put_pixel(x, y, Rgba([255, 255, 255, 255]));
                                    if x > max_x {
                                        max_x = x;
                                    }
                                }
                            }
                        }
                    }
                } else if let Some(&atlas_idx) = atlas_index_map.get(&ch) {
                    let acol = ((atlas_idx % 16) as u32) * 16;
                    let arow = ((atlas_idx / 16) as u32) * 16;
                    for y in 0..16u32 {
                        for x in 0..16u32 {
                            let px = *base_atlas.get_pixel(acol + x, arow + y);
                            if px[3] > 0 {
                                cell16.put_pixel(x, y, Rgba([255, 255, 255, 255]));
                                if x > max_x {
                                    max_x = x;
                                }
                            }
                        }
                    }
                }
            }
            let bar_end = max_x.min(15);

            // Underline: row 15 (leaves row 14 cleanly transparent below normal glyph baseline 0..13)
            {
                let local = (under_slots[ci] & 0xFF) as u32;
                let dst_x = (local & 0x0F) * 16;
                let dst_y = ((local >> 4) & 0x0F) * 16;
                for y in 0..16u32 {
                    for x in 0..16u32 {
                        let px = *cell16.get_pixel(x, y);
                        if px[3] > 0 {
                            deco_sheet.put_pixel(dst_x + x, dst_y + y, px);
                        }
                    }
                }
                for x in 0..=bar_end {
                    deco_sheet.put_pixel(dst_x + x, dst_y + 15, Rgba([255, 255, 255, 255]));
                }
            }

            // Strikethrough: rows 8..=9 (exact Java y=4 height -> keeps 'e' loop & 't' crossbar open!)
            {
                let local = (strike_slots[ci] & 0xFF) as u32;
                let dst_x = (local & 0x0F) * 16;
                let dst_y = ((local >> 4) & 0x0F) * 16;
                for y in 0..16u32 {
                    for x in 0..16u32 {
                        let px = *cell16.get_pixel(x, y);
                        if px[3] > 0 {
                            deco_sheet.put_pixel(dst_x + x, dst_y + y, px);
                        }
                    }
                }
                for y in 8..=9u32 {
                    for x in 0..=bar_end {
                        deco_sheet.put_pixel(dst_x + x, dst_y + y, Rgba([255, 255, 255, 255]));
                    }
                }
            }
        }

        page_sheets.insert(deco_page_id, deco_sheet);
        let deco_chars_str: String = deco_chars.iter().collect();
        Some(json!({
            "chars": deco_chars_str,
            "underlineRanges": compress_ranges(under_slots),
            "strikethroughRanges": compress_ranges(strike_slots)
        }))
    } else {
        None
    };

    for (tier_name, chars, base_count) in tier_defs {
        let count = base_count * chars.len();
        let tier_slots = &all_slots[cursor..cursor + count];
        cursor += count;

        for color_idx in 0..base_count {
            let [br, bg, bb] = base_colors[color_idx];
            for (ci, &ch) in chars.iter().enumerate() {
                let cp = tier_slots[color_idx * chars.len() + ci];
                let page = ((cp >> 8) & 0xFF) as u8;
                let local = (cp & 0xFF) as u32;
                let dst_x = (local & 0x0F) * 8;
                let dst_y = ((local >> 4) & 0x0F) * 8;

                let sheet = page_sheets
                    .entry(page)
                    .or_insert_with(|| ImageBuffer::from_pixel(128, 128, Rgba([0, 0, 0, 0])));
                let mask = &mask_cache[&ch];

                for y in 0..8u32 {
                    for x in 0..8u32 {
                        let px = mask.get_pixel(x, y);
                        if px[3] == 0 {
                            continue;
                        }
                        let nr = ((px[0] as u32 * br as u32) / 255) as u8;
                        let ng = ((px[1] as u32 * bg as u32) / 255) as u8;
                        let nb = ((px[2] as u32 * bb as u32) / 255) as u8;
                        sheet.put_pixel(dst_x + x, dst_y + y, Rgba([nr, ng, nb, 255]));
                    }
                }
            }
        }

        let tier_chars_str: String = chars.iter().collect();
        let tier_ranges = compress_ranges(tier_slots);
        tiers_json.push(json!({
            "name": tier_name,
            "chars": tier_chars_str,
            "baseCount": base_count,
            "ranges": tier_ranges
        }));
    }

    let mut used_pages: Vec<String> = Vec::with_capacity(page_sheets.len());
    for (page, sheet) in &page_sheets {
        let key = format!("font/glyph_{:02X}.png", page);
        if let Some(png) = encode_rgba_png(sheet) {
            rp_entries.insert(key, png);
            used_pages.push(format!("{:02X}", page));
        }
    }

    // 7. Build V2 `bedrockhex.json` manifest for KaizerCore
    let base_hex_list: Vec<String> = base_colors
        .iter()
        .map(|&[r, g, b]| format!("#{:02X}{:02X}{:02X}", r, g, b))
        .collect();

    let mut manifest_json = json!({
        "version": 2,
        "generator": "KaizerHUD Studio J2B",
        "colorSpace": "oklab",
        "luminanceWeight": LUMINANCE_WEIGHT,
        "aliases": {
            "\u{A7AF}": "\u{01EB}"
        },
        "baseColors": base_hex_list,
        "tiers": tiers_json,
        "pagesUsed": used_pages,
        "skippedOccupiedPages": skipped_pages,
        "uniqueShades": unique_shades
    });
    if let Some(deco) = decorations_json {
        if let Some(obj) = manifest_json.as_object_mut() {
            obj.insert("decorations".into(), deco);
        }
    }

    Ok(BedrockHexResult {
        manifest_json,
        sheets_added: page_sheets.len(),
        base_colors_count: core_bases,
        unique_shades,
        mapped_chars_count: total_mapped_chars,
        used_pages,
        skipped_pages,
    })
}

fn compute_tier_budgets(
    avail_slots: usize,
    core_len: usize,
    sc_len: usize,
    sym_len: usize,
) -> (usize, usize, usize) {
    let target_total =
        TARGET_CORE_BASES * core_len + TARGET_SMALLCAPS_BASES * sc_len + TARGET_SYMBOLS_BASES * sym_len;
    let (mut core, mut sc, mut sym) = if avail_slots >= target_total {
        (TARGET_CORE_BASES, TARGET_SMALLCAPS_BASES, TARGET_SYMBOLS_BASES)
    } else {
        let scale = avail_slots as f64 / target_total as f64;
        (
            ((TARGET_CORE_BASES as f64 * scale).floor() as usize).max(8),
            ((TARGET_SMALLCAPS_BASES as f64 * scale).floor() as usize).max(8),
            ((TARGET_SYMBOLS_BASES as f64 * scale).floor() as usize).max(6),
        )
    };

    // Trim if rounding exceeded `avail_slots`
    while core * core_len + sc * sc_len + sym * sym_len > avail_slots {
        if core > 8 {
            core -= 1;
        } else if sc > 8 {
            sc -= 1;
        } else if sym > 4 {
            sym -= 1;
        } else {
            break;
        }
    }

    // Spend any leftover slots to boost Core -> SmallCaps -> Symbols!
    loop {
        let used = core * core_len + sc * sc_len + sym * sym_len;
        let rem = avail_slots.saturating_sub(used);
        if core < 72 && rem >= core_len {
            core += 1;
        } else if sc < 44 && rem >= sc_len {
            sc += 1;
        } else if sym < 24 && rem >= sym_len {
            sym += 1;
        } else {
            break;
        }
    }

    (core, sc, sym)
}

fn find_pack_ascii_font(
    rp_entries: &IndexMap<String, Vec<u8>>,
    vfs: Option<&PackVfs>,
) -> Option<RgbaImage> {
    if let Some(bytes) = rp_entries.get("font/default8.png") {
        if let Ok(img) = image::load_from_memory(bytes) {
            let (w, h) = img.dimensions();
            if w >= 128 && h >= 128 && w == h {
                return Some(img.to_rgba8());
            }
        }
    }
    if let Some(vfs) = vfs {
        for path in [
            "assets/minecraft/textures/font/ascii.png",
            "assets/minecraft/textures/font/default8.png",
        ] {
            if let Some(bytes) = vfs.get(path) {
                if let Ok(img) = image::load_from_memory(bytes) {
                    let (w, h) = img.dimensions();
                    if w >= 128 && h >= 128 && w == h {
                        return Some(img.to_rgba8());
                    }
                }
            }
        }
    }
    None
}

/// High-Key Bright-Shell CIELAB greedy optimizer:
/// - All candidates strictly live on the bright outer shell `max(R,G,B) == 255` (16-level fine grid, step 17)
///   because Bedrock `§` tint multiplication can only darken/saturate — never brighten!
/// - Reference samples heavily prioritize bright/pastel/vivid gradient colors (`max >= 200`),
///   using luminance-weighted CIELAB (`wL = 1.5`) so smooth gradients never dip into dark muddy tones.
fn build_optimal_base_colors(target_count: usize) -> (Vec<[u8; 3]>, usize) {
    // 1. Build weighted reference targets (pre-scaled L by LUMINANCE_WEIGHT for fast inner loop)
    let mut sample_labs: Vec<([f32; 3], f32)> = Vec::with_capacity(1100);
    // General 8x8x8 RGB cube (weight 0.4)
    for r in 0..=7u32 {
        for g in 0..=7u32 {
            for b in 0..=7u32 {
                let mut lab = rgb_to_lab(
                    ((r * 255) / 7) as u8,
                    ((g * 255) / 7) as u8,
                    ((b * 255) / 7) as u8,
                );
                lab[0] *= LUMINANCE_WEIGHT;
                sample_labs.push((lab, 0.4));
            }
        }
    }
    // Bright / Pastel High-Key shell (11x11x11 where max >= 204): weight 2.0–3.5!
    // This is the exact zone where non-white § tints cannot reach!
    for r in 0..=10u32 {
        for g in 0..=10u32 {
            for b in 0..=10u32 {
                let rv = ((r * 255) / 10) as u8;
                let gv = ((g * 255) / 10) as u8;
                let bv = ((b * 255) / 10) as u8;
                let mx = rv.max(gv).max(bv);
                let mn = rv.min(gv).min(bv);
                if mx >= 204 {
                    let mut lab = rgb_to_lab(rv, gv, bv);
                    lab[0] *= LUMINANCE_WEIGHT;
                    let w = if mn >= 55 { 3.5 } else { 2.0 };
                    sample_labs.push((lab, w));
                }
            }
        }
    }

    // 2. Candidate base colors strictly on outer bright shell `max(R,G,B) == 255` (16-level grid, step 17 -> 721 cands)
    let mut candidates: Vec<[u8; 3]> = Vec::with_capacity(721);
    for r in 0..=15u8 {
        for g in 0..=15u8 {
            for b in 0..=15u8 {
                if r == 15 || g == 15 || b == 15 {
                    candidates.push([r * 17, g * 17, b * 17]);
                }
            }
        }
    }

    // Precompute candidate multiplied Lab tables (L pre-scaled by LUMINANCE_WEIGHT)
    let cand_labs: Vec<[[f32; 3]; 26]> = candidates
        .iter()
        .map(|&[br, bg, bb]| {
            let mut arr = [[0.0f32; 3]; 26];
            for (ti, &(_, tr, tg, tb)) in BEDROCK_TINTS_26.iter().enumerate() {
                let mut lab = rgb_to_lab(
                    ((br as u32 * tr as u32) / 255) as u8,
                    ((bg as u32 * tg as u32) / 255) as u8,
                    ((bb as u32 * tb as u32) / 255) as u8,
                );
                lab[0] *= LUMINANCE_WEIGHT;
                arr[ti] = lab;
            }
            arr
        })
        .collect();

    let mut best_dist_sq = vec![f32::MAX; sample_labs.len()];
    let mut chosen: Vec<[u8; 3]> = Vec::with_capacity(target_count);
    let mut used_cand = vec![false; candidates.len()];

    // Always seed index 0 with pure white (#FFFFFF)
    if let Some(white_idx) = candidates.iter().position(|&c| c == [255, 255, 255]) {
        used_cand[white_idx] = true;
        chosen.push([255, 255, 255]);
        update_best(&mut best_dist_sq, &sample_labs, &cand_labs[white_idx]);
    }

    while chosen.len() < target_count {
        let mut best_idx = None;
        let mut best_gain = -1.0f32;

        for (ci, pls) in cand_labs.iter().enumerate() {
            if used_cand[ci] {
                continue;
            }
            let mut gain = 0.0f32;
            for (si, &(sl, weight)) in sample_labs.iter().enumerate() {
                let cur = best_dist_sq[si];
                let mut m = cur;
                for pl in pls {
                    let dl = sl[0] - pl[0];
                    let da = sl[1] - pl[1];
                    let db = sl[2] - pl[2];
                    let d = dl * dl + da * da + db * db;
                    if d < m {
                        m = d;
                    }
                }
                gain += (cur - m) * weight;
            }
            if gain > best_gain {
                best_gain = gain;
                best_idx = Some(ci);
            }
        }

        let Some(idx) = best_idx else {
            break;
        };
        used_cand[idx] = true;
        chosen.push(candidates[idx]);
        update_best(&mut best_dist_sq, &sample_labs, &cand_labs[idx]);
    }

    let mut unique: HashSet<u32> = HashSet::new();
    for &[br, bg, bb] in &chosen {
        for &(_, tr, tg, tb) in BEDROCK_TINTS_26 {
            let pr = (br as u32 * tr as u32) / 255;
            let pg = (bg as u32 * tg as u32) / 255;
            let pb = (bb as u32 * tb as u32) / 255;
            unique.insert((pr << 16) | (pg << 8) | pb);
        }
    }

    (chosen, unique.len())
}

fn update_best(best_dist_sq: &mut [f32], sample_labs: &[([f32; 3], f32)], pls: &[[f32; 3]; 26]) {
    for (si, &(sl, _)) in sample_labs.iter().enumerate() {
        let mut m = best_dist_sq[si];
        for pl in pls {
            let dl = sl[0] - pl[0];
            let da = sl[1] - pl[1];
            let db = sl[2] - pl[2];
            let d = dl * dl + da * da + db * db;
            if d < m {
                m = d;
            }
        }
        best_dist_sq[si] = m;
    }
}

/// Convert sRGB (0..255) to perceptual OKLab (Björn Ottosson 2020) — fixes CIE76 blue-turns-purple distortion.
fn rgb_to_lab(r8: u8, g8: u8, b8: u8) -> [f32; 3] {
    let r = pivot_rgb(r8 as f64 / 255.0);
    let g = pivot_rgb(g8 as f64 / 255.0);
    let b = pivot_rgb(b8 as f64 / 255.0);

    let l = (0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b).cbrt();
    let m = (0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b).cbrt();
    let s = (0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b).cbrt();

    [
        (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s) as f32,
        (1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s) as f32,
        (0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s) as f32,
    ]
}

#[inline]
fn pivot_rgb(n: f64) -> f64 {
    if n > 0.04045 {
        ((n + 0.055) / 1.055).powf(2.4)
    } else {
        n / 12.92
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn avoids_all_occupied_pages_and_pua() {
        let mut rp = IndexMap::new();
        // Simulate a heavy pack occupying E0-E5, F8, 10, 16, 1E, 2B, 2C, 2D
        for page in [0xE0u8, 0xE2, 0xE3, 0xE5, 0xF8, 0x10, 0x16, 0x1E, 0x2B, 0x2C, 0x2D] {
            rp.insert(format!("font/glyph_{:02X}.png", page), vec![1, 2, 3]);
        }
        let res = inject_bedrock_hex(&mut rp, None, &BTreeSet::new()).expect("bedrock_hex failed");
        println!(
            "BedrockHex V2 test: core_bases={}, unique_shades={}, sheets={}, skipped={:?}",
            res.base_colors_count, res.unique_shades, res.sheets_added, res.skipped_pages
        );
        assert!(res.base_colors_count >= 45, "expected >=45 core base colors, got {}", res.base_colors_count);
        assert!(res.unique_shades >= 1000, "expected >=1000 unique shades, got {}", res.unique_shades);
        assert_eq!(res.mapped_chars_count, 145);
        assert_eq!(res.manifest_json["version"], 2);
        assert_eq!(res.manifest_json["tiers"].as_array().unwrap().len(), 3);
        for used in &res.used_pages {
            let p = u8::from_str_radix(used, 16).unwrap();
            assert!(!(0xE0..=0xF8).contains(&p), "must never touch PUA page {:02X}", p);
            assert!(
                !matches!(p, 0x00 | 0x0E | 0x10 | 0x16 | 0x1E | 0x2B | 0x2C | 0x2D),
                "collided with occupied page {:02X}",
                p
            );
        }
        assert_eq!(rp.get("font/glyph_10.png").unwrap(), &vec![1, 2, 3]);
        assert_eq!(rp.get("font/glyph_E2.png").unwrap(), &vec![1, 2, 3]);
    }

    #[test]
    fn clean_pack_reaches_full_64_core_bases() {
        let mut rp = IndexMap::new();
        let res = inject_bedrock_hex(&mut rp, None, &BTreeSet::new()).expect("bedrock_hex failed");
        println!(
            "BedrockHex V2 clean pack: core_bases={}, unique_shades={}, sheets={}",
            res.base_colors_count, res.unique_shades, res.sheets_added
        );
        assert!(res.base_colors_count >= 64, "expected >=64 core base colors, got {}", res.base_colors_count);
        assert!(res.unique_shades >= 1300, "expected >=1300 unique shades, got {}", res.unique_shades);
        let sheet14 = image::load_from_memory(rp.get("font/glyph_14.png").unwrap()).unwrap();
        assert_eq!(sheet14.dimensions(), (256, 256), "Dedicated pure-white decoration sheet must be 256x256");
        let sheet15 = image::load_from_memory(rp.get("font/glyph_15.png").unwrap()).unwrap();
        assert_eq!(sheet15.dimensions(), (128, 128), "Colored BedrockHex sheets must be native 128x128");
        let deco = res.manifest_json.get("decorations").expect("decorations must be exported");
        assert!(deco["underlineRanges"].as_array().unwrap().len() >= 1);
        assert!(deco["strikethroughRanges"].as_array().unwrap().len() >= 1);
        // Verify no Hangul Jamo Extended-A (A960..A97F) or Myanmar (1000..109F) slots are allocated
        for tier in res.manifest_json["tiers"].as_array().unwrap() {
            for r in tier["ranges"].as_array().unwrap() {
                let s = r[0].as_u64().unwrap() as u32;
                let e = r[1].as_u64().unwrap() as u32;
                assert!(e < 0xA960 || s > 0xA97F, "must not allocate Hangul Jamo Fullwidth {:X}..{:X}", s, e);
                assert!(e < 0x1000 || s > 0x109F, "must not allocate Myanmar {:X}..{:X}", s, e);
            }
        }
    }
}
