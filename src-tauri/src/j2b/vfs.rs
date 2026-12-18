//! Offline in-memory Virtual File System (VFS) for Java resource packs & plugin configs,
//! plus built-in offline Minecraft vanilla item/model knowledge (zero internet required).

use crate::j2b::types::{normalize_ref, split_ns, ArmorSlot, ItemKind};
use serde_json::{json, Value};
use std::collections::HashMap;
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::Arc;

/// Cached vanilla Minecraft default assets (`assets/minecraft/textures/*` & `assets/minecraft/models/*`)
/// loaded lazily from local Minecraft client `.jar` (`.minecraft/versions/<ver>/<ver>.jar`) or a user-selected default pack.
/// Kept strictly separate from `PackVfs::files` so vanilla items are NEVER mistaken for custom pack items!
pub struct VanillaAssets {
    pub label: String,
    pub path: String,
    files: HashMap<String, Vec<u8>>,
}

impl VanillaAssets {
    pub fn from_entries(label: impl Into<String>, entries: Vec<(String, Vec<u8>)>) -> Self {
        let mut files = HashMap::with_capacity(entries.len());
        for (p, b) in entries {
            let norm = p.replace('\\', "/").trim_start_matches('/').to_ascii_lowercase();
            files.insert(norm, b);
        }
        Self {
            label: label.into(),
            path: "memory".into(),
            files,
        }
    }

    pub fn len(&self) -> usize {
        self.files.len()
    }

    pub fn get(&self, lower_assets_path: &str) -> Option<&[u8]> {
        self.files.get(lower_assets_path).map(|v| v.as_slice())
    }

    /// Load vanilla `assets/minecraft/{textures,models}/` from a Minecraft client `.jar`, `.zip`, or extracted folder.
    pub fn load_from_path(path: &Path) -> Result<Self, String> {
        let label = path
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("vanilla")
            .to_string();
        let mut files = HashMap::new();

        if path.is_file() {
            let f = fs::File::open(path).map_err(|e| format!("Failed to open {}: {}", path.display(), e))?;
            let mut archive = zip::ZipArchive::new(f).map_err(|e| format!("Invalid jar/zip {}: {}", path.display(), e))?;
            for i in 0..archive.len() {
                let Ok(mut entry) = archive.by_index(i) else { continue };
                if entry.is_dir() {
                    continue;
                }
                let raw_name = entry.name().replace('\\', "/");
                let low = raw_name.trim_start_matches('/').to_ascii_lowercase();
                let rel = match low.find("assets/minecraft/") {
                    Some(pos) => &low[pos..],
                    None => continue,
                };
                if !is_needed_vanilla_asset(rel) {
                    continue;
                }
                let mut buf = Vec::with_capacity(entry.size().min(1024 * 1024) as usize);
                if entry.read_to_end(&mut buf).is_ok() {
                    files.insert(rel.to_string(), buf);
                }
            }
        } else if path.is_dir() {
            fn walk_vanilla(dir: &Path, files: &mut HashMap<String, Vec<u8>>, depth: usize) {
                if depth > 14 {
                    return;
                }
                let Ok(rd) = fs::read_dir(dir) else { return };
                for entry in rd.flatten() {
                    let p = entry.path();
                    if p.is_dir() {
                        walk_vanilla(&p, files, depth + 1);
                    } else if p.is_file() {
                        let s = p.to_string_lossy().replace('\\', "/").to_ascii_lowercase();
                        if let Some(pos) = s.find("assets/minecraft/") {
                            let rel = &s[pos..];
                            if is_needed_vanilla_asset(rel) {
                                if let Ok(bytes) = fs::read(&p) {
                                    files.insert(rel.to_string(), bytes);
                                }
                            }
                        }
                    }
                }
            }
            walk_vanilla(path, &mut files, 0);
        } else {
            return Err(format!("Path does not exist: {}", path.display()));
        }

        if files.is_empty() {
            return Err(format!(
                "No assets/minecraft/textures or models found in {}",
                path.display()
            ));
        }

        Ok(Self {
            label,
            path: path.to_string_lossy().into_owned(),
            files,
        })
    }

    /// Auto-detect the newest installed Minecraft Java client `.jar` from standard launcher locations (offline).
    pub fn auto_detect() -> Option<Self> {
        let mut roots: Vec<PathBuf> = Vec::new();
        if let Ok(appdata) = std::env::var("APPDATA") {
            let base = PathBuf::from(&appdata);
            roots.push(base.join(".minecraft").join("versions"));
            roots.push(base.join("PrismLauncher").join("libraries").join("com").join("mojang").join("minecraft"));
            roots.push(base.join("com.modrinth.theseus").join("meta").join("versions"));
        }
        if let Ok(home) = std::env::var("HOME") {
            let base = PathBuf::from(&home);
            roots.push(base.join(".minecraft").join("versions"));
            roots.push(base.join("Library").join("Application Support").join("minecraft").join("versions"));
        }

        let mut jars: Vec<(std::time::SystemTime, u64, PathBuf)> = Vec::new();
        for root in roots {
            if !root.is_dir() {
                continue;
            }
            let Ok(rd) = fs::read_dir(&root) else { continue };
            for entry in rd.flatten() {
                let p = entry.path();
                if p.is_dir() {
                    if let Ok(sub) = fs::read_dir(&p) {
                        for se in sub.flatten() {
                            let sp = se.path();
                            if sp.is_file()
                                && sp
                                    .extension()
                                    .and_then(|e| e.to_str())
                                    .map(|e| e.eq_ignore_ascii_case("jar"))
                                    .unwrap_or(false)
                            {
                                if let Ok(meta) = se.metadata() {
                                    // Real Minecraft client jars are >= 8 MB (skip tiny wrapper/mod jars)
                                    if meta.len() >= 8 * 1024 * 1024 {
                                        let mtime = meta.modified().unwrap_or(std::time::UNIX_EPOCH);
                                        jars.push((mtime, meta.len(), sp));
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Prefer newest modified client jar
        jars.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| b.1.cmp(&a.1)));
        for (_, _, jar_path) in jars.into_iter().take(6) {
            if let Ok(loaded) = Self::load_from_path(&jar_path) {
                return Some(loaded);
            }
        }
        None
    }
}

fn is_needed_vanilla_asset(rel: &str) -> bool {
    if rel.starts_with("assets/minecraft/textures/") {
        return rel.ends_with(".png") || rel.ends_with(".png.mcmeta");
    }
    if rel.starts_with("assets/minecraft/models/") {
        return rel.ends_with(".json");
    }
    false
}

pub struct PackVfs {
    /// Original normalized paths (`assets/...`, `pack.mcmeta`, `items/...`) -> raw bytes
    files: Vec<(String, Vec<u8>)>,
    /// Lowercase normalized path -> index into `files`
    by_lower: HashMap<String, usize>,
    /// Lowercase `assets/...` suffix -> index into `files` (O(1) fallback for nested/overlay folders)
    by_assets_rel: HashMap<String, usize>,
    /// Optional vanilla Minecraft fallback assets (textures + models ONLY — never yielded by `iter()`)
    vanilla: Option<Arc<VanillaAssets>>,
    pub label: String,
}

/// Folders that are HUD/nameplate overlays rather than custom items/blocks/display-entity bones.
/// Note: `modelengine` and `bettermodel` are intentionally NOT skipped so their `item_display` bone models
/// convert cleanly for KaizerCore + KaizerExtension Universal Display Entity Mode!
const SKIP_ASSET_NAMESPACES: &[&str] = &[
    "betterhud",
    "nameplates",
    "customnameplates",
    "hwmobanimate",
];

pub fn is_skipped_model_ref(model_ref: &str) -> bool {
    let (ns, path) = split_ns(model_ref);
    if SKIP_ASSET_NAMESPACES
        .iter()
        .any(|skip| ns.eq_ignore_ascii_case(skip))
    {
        return true;
    }
    let low_p = path.to_ascii_lowercase();
    low_p.contains("player_model")
        || low_p.starts_with("entity/")
        || low_p.contains("destroy_stage_")
        || (ns == "_iainternal"
            && (low_p.contains("gui") || low_p.contains("icon_blank") || low_p.contains("humanoid_equipment")))
}

impl PackVfs {
    pub fn empty(label: impl Into<String>) -> Self {
        Self {
            files: Vec::new(),
            by_lower: HashMap::new(),
            by_assets_rel: HashMap::new(),
            vanilla: None,
            label: label.into(),
        }
    }

    pub fn set_vanilla(&mut self, vanilla: Option<Arc<VanillaAssets>>) {
        self.vanilla = vanilla;
    }

    pub fn vanilla_label(&self) -> Option<String> {
        self.vanilla
            .as_ref()
            .map(|v| format!("{} ({} files)", v.label, v.len()))
    }

    /// Load one or more sources (`.zip` archives or directories) into a unified VFS.
    /// Later sources overlay earlier ones cleanly.
    pub fn load_paths(paths: &[String]) -> Result<Self, String> {
        if paths.is_empty() {
            return Err("No source pack or folder selected".into());
        }
        let first_label = Path::new(&paths[0])
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or("JavaPack")
            .to_string();
        let mut vfs = Self::empty(first_label);
        for raw in paths {
            let p = Path::new(raw);
            if p.is_file() {
                vfs.overlay_zip(p)?;
            } else if p.is_dir() {
                vfs.overlay_dir(p)?;
            } else {
                return Err(format!("Source path not found: {}", raw));
            }
        }
        Ok(vfs)
    }

    #[allow(dead_code)]
    pub fn from_entries(label: impl Into<String>, entries: Vec<(String, Vec<u8>)>) -> Self {
        let mut vfs = Self::empty(label);
        vfs.ingest_entries(entries);
        vfs
    }

    #[allow(dead_code)]
    pub fn from_zip_bytes(label: impl Into<String>, zip_bytes: &[u8]) -> Result<Self, String> {
        let mut vfs = Self::empty(label);
        vfs.ingest_zip_bytes(zip_bytes, 0)?;
        Ok(vfs)
    }

    fn overlay_zip(&mut self, path: &Path) -> Result<(), String> {
        let bytes = fs::read(path).map_err(|e| format!("Cannot open {}: {}", path.display(), e))?;
        self.ingest_zip_bytes(&bytes, 0)
            .map_err(|e| format!("Invalid ZIP archive {}: {}", path.display(), e))
    }

    fn ingest_zip_bytes(&mut self, zip_bytes: &[u8], depth: u8) -> Result<(), String> {
        let mut archive = zip::ZipArchive::new(std::io::Cursor::new(zip_bytes))
            .map_err(|e| e.to_string())?;
        let mut regular_entries: Vec<(String, Vec<u8>)> = Vec::with_capacity(archive.len());
        let mut nested_zips: Vec<(String, Vec<u8>)> = Vec::new();

        for i in 0..archive.len() {
            let mut entry = archive.by_index(i).map_err(|e| e.to_string())?;
            if entry.is_dir() {
                continue;
            }
            let name = entry.name().replace('\\', "/");
            if is_junk_path(&name) {
                continue;
            }
            let low = name.to_ascii_lowercase();
            let is_nested_zip = depth < 2 && low.ends_with(".zip");
            let max_size: u64 = if is_nested_zip {
                192 * 1024 * 1024
            } else {
                64 * 1024 * 1024
            };
            if entry.size() > max_size {
                continue;
            }
            let mut buf = Vec::with_capacity(entry.size().min(4 * 1024 * 1024) as usize);
            if entry.read_to_end(&mut buf).is_ok() {
                if is_nested_zip {
                    nested_zips.push((name, buf));
                } else {
                    regular_entries.push((name, buf));
                }
            }
        }

        // Unpack nested generated packs (`pack.zip`, `generated.zip`, `resource_pack.zip`) FIRST so their
        // `assets/...` take primary priority in `by_assets_rel`, then overlay outer plugin config folders!
        for (_zname, zbuf) in nested_zips {
            let _ = self.ingest_zip_bytes(&zbuf, depth + 1);
        }
        self.ingest_entries(regular_entries);
        Ok(())
    }

    fn overlay_dir(&mut self, dir: &Path) -> Result<(), String> {
        let mut raw_entries = Vec::new();
        walk_dir(dir, dir, &mut raw_entries)?;
        let mut regular = Vec::with_capacity(raw_entries.len());
        let mut nested_zips = Vec::new();
        for (name, buf) in raw_entries {
            if name.to_ascii_lowercase().ends_with(".zip") && buf.len() <= 192 * 1024 * 1024 {
                nested_zips.push(buf);
            } else {
                regular.push((name, buf));
            }
        }
        for zbuf in nested_zips {
            let _ = self.ingest_zip_bytes(&zbuf, 1);
        }
        self.ingest_entries(regular);
        Ok(())
    }

    fn ingest_entries(&mut self, raw_entries: Vec<(String, Vec<u8>)>) {
        // Detect if `pack.mcmeta` sits inside a single top-level wrapper folder (e.g. `MyPack/pack.mcmeta`)
        let wrapper_prefix = detect_pack_wrapper(&raw_entries);
        for (raw_name, bytes) in raw_entries {
            let trimmed = raw_name.trim_start_matches("./").trim_start_matches('/');
            let norm = if let Some(ref pref) = wrapper_prefix {
                trimmed.strip_prefix(pref.as_str()).unwrap_or(trimmed).to_string()
            } else {
                trimmed.to_string()
            };
            if norm.is_empty() || is_junk_path(&norm) {
                continue;
            }
            let low = norm.to_ascii_lowercase();
            // Skip known non-item overlay namespaces under ANY `assets/<ns>/...` (root, `ia_overlay_*`, or plugin folders)
            if let Some(pos) = low.find("assets/") {
                let after = &low[pos + "assets/".len()..];
                if let Some((ns, _)) = after.split_once('/') {
                    if SKIP_ASSET_NAMESPACES
                        .iter()
                        .any(|skip| ns.eq_ignore_ascii_case(skip))
                    {
                        continue;
                    }
                }
            }
            let idx = if let Some(&existing) = self.by_lower.get(&low) {
                self.files[existing] = (norm, bytes);
                existing
            } else {
                let i = self.files.len();
                self.by_lower.insert(low.clone(), i);
                self.files.push((norm, bytes));
                i
            };
            // O(1) index for any path containing `assets/` (e.g. `ia_overlay_*/assets/...`, `pack/assets/...`)
            if let Some(pos) = low.find("assets/") {
                let rel = &low[pos..];
                // Prefer direct root `assets/...` over overlay copies, otherwise keep latest overlay
                if pos == 0 || !self.by_assets_rel.contains_key(rel) {
                    self.by_assets_rel.insert(rel.to_string(), idx);
                }
            }
        }
    }

    pub fn len(&self) -> usize {
        self.files.len()
    }

    /// Insert a synthesized virtual file (e.g. a `paletted_permutations` trim texture or a merged
    /// Java 1.21.4+ `composite` item model JSON) into the VFS without overwriting existing real pack files.
    pub fn insert_virtual_file(&mut self, path: String, bytes: Vec<u8>) {
        let norm = path.replace('\\', "/").trim_start_matches('/').to_string();
        let low = norm.to_ascii_lowercase();
        if self.by_lower.contains_key(&low) || self.by_assets_rel.contains_key(&low) {
            return;
        }
        let idx = self.files.len();
        self.by_lower.insert(low.clone(), idx);
        if let Some(pos) = low.find("assets/") {
            self.by_assets_rel
                .entry(low[pos..].to_string())
                .or_insert(idx);
        }
        self.files.push((norm, bytes));
    }

    /// Synthesize dynamic Java armor-trim & item-trim textures declared via `paletted_permutations`
    /// in `assets/*/atlases/*.json` (e.g. `armor_trims.json`, `blocks.json`).
    /// Recolors grayscale/keyed trim textures using `palette_key` -> `permutations[name]` pixel lookup.
    pub fn synthesize_paletted_permutations(&mut self) -> usize {
        use image::{ImageFormat, RgbaImage};
        use std::io::Cursor;

        // Collect all paletted_permutations specs first so we don't hold immutable borrows while inserting.
        struct PermJob {
            textures: Vec<String>,
            palette_key: String,
            permutations: Vec<(String, String)>,
        }
        let mut jobs: Vec<PermJob> = Vec::new();
        for (path, bytes) in self.iter() {
            let low = path.to_ascii_lowercase();
            if !low.ends_with(".json") || !low.contains("/atlases/") {
                continue;
            }
            let Ok(raw) = std::str::from_utf8(bytes) else {
                continue;
            };
            let Ok(val) = serde_json::from_str::<Value>(raw.trim_start_matches('\u{feff}')) else {
                continue;
            };
            let Some(sources) = val.get("sources").and_then(|v| v.as_array()) else {
                continue;
            };
            for src in sources {
                let ty = src.get("type").and_then(|v| v.as_str()).unwrap_or("");
                if ty != "paletted_permutations" && ty != "minecraft:paletted_permutations" {
                    continue;
                }
                let Some(pk) = src.get("palette_key").and_then(|v| v.as_str()) else {
                    continue;
                };
                let textures: Vec<String> = src
                    .get("textures")
                    .and_then(|v| v.as_array())
                    .map(|a| {
                        a.iter()
                            .filter_map(|v| v.as_str().map(|s| s.to_string()))
                            .collect()
                    })
                    .unwrap_or_default();
                let permutations: Vec<(String, String)> = src
                    .get("permutations")
                    .and_then(|v| v.as_object())
                    .map(|m| {
                        m.iter()
                            .filter_map(|(k, v)| v.as_str().map(|s| (k.clone(), s.to_string())))
                            .collect()
                    })
                    .unwrap_or_default();
                if !textures.is_empty() && !permutations.is_empty() {
                    jobs.push(PermJob {
                        textures,
                        palette_key: pk.to_string(),
                        permutations,
                    });
                }
            }
        }

        if jobs.is_empty() {
            return 0;
        }

        let mut synthesized: Vec<(String, Vec<u8>)> = Vec::new();
        for job in jobs {
            let Some((_, key_bytes)) = self.get_texture(&job.palette_key) else {
                continue;
            };
            let Ok(key_img) = image::load_from_memory(key_bytes) else {
                continue;
            };
            let key_rgba = key_img.to_rgba8();
            let mut key_rgb_index: HashMap<[u8; 3], usize> = HashMap::new();
            for (idx, px) in key_rgba.pixels().enumerate() {
                if px[3] > 0 {
                    key_rgb_index.entry([px[0], px[1], px[2]]).or_insert(idx);
                }
            }
            if key_rgb_index.is_empty() {
                continue;
            }

            // Decode each permutation palette once per job
            let mut perm_palettes: Vec<(String, Vec<[u8; 4]>)> = Vec::new();
            for (perm_name, perm_ref) in &job.permutations {
                let Some((_, p_bytes)) = self.get_texture(perm_ref) else {
                    continue;
                };
                let Ok(p_img) = image::load_from_memory(p_bytes) else {
                    continue;
                };
                let p_rgba = p_img.to_rgba8();
                let cols: Vec<[u8; 4]> = p_rgba.pixels().map(|p| p.0).collect();
                if !cols.is_empty() {
                    perm_palettes.push((perm_name.clone(), cols));
                }
            }

            for base_ref in &job.textures {
                let Some((_, base_bytes)) = self.get_texture(base_ref) else {
                    continue;
                };
                let Ok(base_img) = image::load_from_memory(base_bytes) else {
                    continue;
                };
                let base_rgba = base_img.to_rgba8();
                let (ns, raw_p) = split_ns(base_ref);
                let stem = raw_p.strip_suffix(".png").unwrap_or(&raw_p);

                for (perm_name, cols) in &perm_palettes {
                    let target_path = format!("assets/{}/textures/{}_{}.png", ns, stem, perm_name);
                    if self.get_texture(&format!("{}:{}_{}", ns, stem, perm_name)).is_some() {
                        continue;
                    }
                    let mut out_img = RgbaImage::new(base_rgba.width(), base_rgba.height());
                    for (x, y, px) in base_rgba.enumerate_pixels() {
                        if px[3] == 0 {
                            out_img.put_pixel(x, y, *px);
                            continue;
                        }
                        if let Some(&kidx) = key_rgb_index.get(&[px[0], px[1], px[2]]) {
                            if let Some(target_px) = cols.get(kidx) {
                                out_img.put_pixel(
                                    x,
                                    y,
                                    image::Rgba([target_px[0], target_px[1], target_px[2], px[3]]),
                                );
                                continue;
                            }
                        }
                        out_img.put_pixel(x, y, *px);
                    }
                    let mut png_buf = Cursor::new(Vec::new());
                    if out_img.write_to(&mut png_buf, ImageFormat::Png).is_ok() {
                        synthesized.push((target_path, png_buf.into_inner()));
                    }
                }
            }
        }

        let count = synthesized.len();
        for (p, b) in synthesized {
            self.insert_virtual_file(p, b);
        }
        count
    }

    pub fn iter(&self) -> impl Iterator<Item = (&str, &[u8])> {
        self.files.iter().map(|(p, b)| (p.as_str(), b.as_slice()))
    }

    pub fn get(&self, path: &str) -> Option<&[u8]> {
        let low = path
            .replace('\\', "/")
            .trim_start_matches("./")
            .trim_start_matches('/')
            .to_ascii_lowercase();
        self.by_lower.get(&low).map(|&i| self.files[i].1.as_slice())
    }

    pub fn text(&self, path: &str) -> Option<String> {
        self.get(path)
            .and_then(|b| std::str::from_utf8(b).ok())
            .map(|s| s.trim_start_matches('\u{feff}').to_string())
    }

    pub fn json(&self, path: &str) -> Option<Value> {
        let raw = self.text(path)?;
        serde_json::from_str(&raw).ok()
    }

    /// Fast O(1) check whether a model JSON was explicitly shipped inside the user's pack
    /// (never matching vanilla client `.jar` fallback or built-in offline parent models).
    pub fn has_pack_model(&self, model_ref: &str) -> bool {
        let (ns, raw_p) = split_ns(model_ref);
        let p = raw_p.strip_suffix(".json").unwrap_or(&raw_p);
        let primary = format!("assets/{}/models/{}.json", ns, p).to_ascii_lowercase();
        self.by_lower.contains_key(&primary) || self.by_assets_rel.contains_key(&primary)
    }

    /// Resolve a model JSON ONLY if shipped inside the user's pack (no vanilla fallback).
    pub fn get_pack_model_json(&self, model_ref: &str) -> Option<Value> {
        let (ns, raw_p) = split_ns(model_ref);
        let p = raw_p.strip_suffix(".json").unwrap_or(&raw_p);
        let primary = format!("assets/{}/models/{}.json", ns, p).to_ascii_lowercase();
        if let Some(&idx) = self.by_lower.get(&primary).or_else(|| self.by_assets_rel.get(&primary)) {
            if let Ok(s) = std::str::from_utf8(&self.files[idx].1) {
                if let Ok(v) = serde_json::from_str::<Value>(s.trim_start_matches('\u{feff}')) {
                    return Some(v);
                }
            }
        }
        None
    }

    /// Resolve a Java model JSON (`ns:path` -> `assets/<ns>/models/<path>.json`) in O(1),
    /// checking root, overlay folders (`ia_overlay_*/assets/...`, `pack/assets/...`), vanilla client jar fallback, and built-in offline parents.
    pub fn get_model_json(&self, model_ref: &str) -> Option<Value> {
        let (ns, raw_p) = split_ns(model_ref);
        let p = raw_p.strip_suffix(".json").unwrap_or(&raw_p);
        let primary = format!("assets/{}/models/{}.json", ns, p).to_ascii_lowercase();
        if let Some(&idx) = self.by_lower.get(&primary).or_else(|| self.by_assets_rel.get(&primary)) {
            if let Ok(s) = std::str::from_utf8(&self.files[idx].1) {
                if let Ok(v) = serde_json::from_str::<Value>(s.trim_start_matches('\u{feff}')) {
                    return Some(v);
                }
            }
        }
        // Fallback to cached local Minecraft client `.jar` / vanilla default pack (for `minecraft:*` models)
        if ns == "minecraft" {
            if let Some(bytes) = self.vanilla.as_ref().and_then(|v| v.get(&primary)) {
                if let Ok(s) = std::str::from_utf8(bytes) {
                    if let Ok(v) = serde_json::from_str::<Value>(s.trim_start_matches('\u{feff}')) {
                        return Some(v);
                    }
                }
            }
        }
        // Built-in offline vanilla parent models
        vanilla_parent_model(&normalize_ref(model_ref))
    }

    /// Resolve a Java texture PNG (`ns:path` -> `assets/<ns>/textures/<path>.png`) in O(1), returning `(vfs_path, bytes)`.
    /// Falls back to local Minecraft vanilla assets when a custom model references `minecraft:*` textures!
    pub fn get_texture(&self, tex_ref: &str) -> Option<(String, &[u8])> {
        let (ns, raw_p) = split_ns(tex_ref);
        let p = raw_p.strip_suffix(".png").unwrap_or(&raw_p);
        let primary = format!("assets/{}/textures/{}.png", ns, p).to_ascii_lowercase();
        if let Some(&idx) = self.by_lower.get(&primary).or_else(|| self.by_assets_rel.get(&primary)) {
            let (path, bytes) = &self.files[idx];
            return Some((path.clone(), bytes.as_slice()));
        }
        if ns == "minecraft" {
            if let Some(bytes) = self.vanilla.as_ref().and_then(|v| v.get(&primary)) {
                return Some((primary, bytes));
            }
        }
        None
    }

    /// Fast O(1) check whether `.png.mcmeta` exists for a texture ref (without parsing JSON).
    pub fn has_texture_mcmeta(&self, tex_ref: &str) -> bool {
        let (ns, raw_p) = split_ns(tex_ref);
        let p = raw_p.strip_suffix(".png").unwrap_or(&raw_p);
        let primary = format!("assets/{}/textures/{}.png.mcmeta", ns, p).to_ascii_lowercase();
        if self.by_lower.contains_key(&primary) || self.by_assets_rel.contains_key(&primary) {
            return true;
        }
        if ns == "minecraft" {
            return self
                .vanilla
                .as_ref()
                .and_then(|v| v.get(&primary))
                .is_some();
        }
        false
    }

    /// Resolve `.png.mcmeta` for a texture ref in O(1) if present.
    pub fn get_texture_mcmeta(&self, tex_ref: &str) -> Option<Value> {
        let (ns, raw_p) = split_ns(tex_ref);
        let p = raw_p.strip_suffix(".png").unwrap_or(&raw_p);
        let primary = format!("assets/{}/textures/{}.png.mcmeta", ns, p).to_ascii_lowercase();
        if let Some(&idx) = self.by_lower.get(&primary).or_else(|| self.by_assets_rel.get(&primary)) {
            let s = std::str::from_utf8(&self.files[idx].1).ok()?;
            return serde_json::from_str::<Value>(s.trim_start_matches('\u{feff}')).ok();
        }
        if ns == "minecraft" {
            if let Some(bytes) = self.vanilla.as_ref().and_then(|v| v.get(&primary)) {
                let s = std::str::from_utf8(bytes).ok()?;
                return serde_json::from_str::<Value>(s.trim_start_matches('\u{feff}')).ok();
            }
        }
        None
    }
}

fn is_junk_path(name: &str) -> bool {
    let low = name.to_ascii_lowercase();
    low.starts_with("__macosx/")
        || low.contains("/__macosx/")
        || low.ends_with("/.ds_store")
        || low == ".ds_store"
        || low.ends_with("/thumbs.db")
        || low == "thumbs.db"
}

fn detect_pack_wrapper(entries: &[(String, Vec<u8>)]) -> Option<String> {
    // If `pack.mcmeta` or `assets/` already exists at root, no stripping needed.
    let has_root = entries.iter().any(|(p, _)| {
        let l = p.trim_start_matches("./").to_ascii_lowercase();
        l == "pack.mcmeta" || l.starts_with("assets/")
    });
    if has_root {
        return None;
    }
    // Look for shortest `.../pack.mcmeta`
    entries
        .iter()
        .filter_map(|(p, _)| {
            let t = p.trim_start_matches("./").trim_start_matches('/');
            if t.to_ascii_lowercase().ends_with("/pack.mcmeta") {
                Some(t[..t.len() - "pack.mcmeta".len()].to_string())
            } else {
                None
            }
        })
        .min_by_key(|s| s.len())
}

fn walk_dir(root: &Path, current: &Path, out: &mut Vec<(String, Vec<u8>)>) -> Result<(), String> {
    let rd = fs::read_dir(current).map_err(|e| format!("Read dir {}: {}", current.display(), e))?;
    for entry in rd {
        let entry = entry.map_err(|e| e.to_string())?;
        let p = entry.path();
        if p.is_dir() {
            let name = entry.file_name().to_string_lossy().to_ascii_lowercase();
            if matches!(name.as_str(), ".git" | "node_modules" | "target" | "__macosx") {
                continue;
            }
            walk_dir(root, &p, out)?;
        } else if p.is_file() {
            let rel = p
                .strip_prefix(root)
                .unwrap_or(&p)
                .to_string_lossy()
                .replace('\\', "/");
            if is_junk_path(&rel) {
                continue;
            }
            let meta = entry.metadata().map_err(|e| e.to_string())?;
            if meta.len() > 64 * 1024 * 1024 {
                continue;
            }
            if let Ok(bytes) = fs::read(&p) {
                out.push((rel, bytes));
            }
        }
    }
    Ok(())
}

/* ══════════════════════ Offline Vanilla Knowledge Base ══════════════════════ */

/// Offline Minecraft vanilla durability (`max_damage`) table for tools, weapons, armor & gear.
pub fn vanilla_max_damage(item: &str) -> Option<u32> {
    let (_, id) = split_ns(item);
    let v = match id.as_str() {
        // Swords, pickaxes, axes, shovels, hoes
        "wooden_sword" | "wooden_pickaxe" | "wooden_axe" | "wooden_shovel" | "wooden_hoe" => 59,
        "stone_sword" | "stone_pickaxe" | "stone_axe" | "stone_shovel" | "stone_hoe" => 131,
        "copper_sword" | "copper_pickaxe" | "copper_axe" | "copper_shovel" | "copper_hoe" => 190,
        "iron_sword" | "iron_pickaxe" | "iron_axe" | "iron_shovel" | "iron_hoe" => 250,
        "golden_sword" | "golden_pickaxe" | "golden_axe" | "golden_shovel" | "golden_hoe" => 32,
        "diamond_sword" | "diamond_pickaxe" | "diamond_axe" | "diamond_shovel" | "diamond_hoe" => 1561,
        "netherite_sword" | "netherite_pickaxe" | "netherite_axe" | "netherite_shovel" | "netherite_hoe" => 2031,
        // Spears (Minecraft 1.21.11 / 26.x)
        "wooden_spear" => 59,
        "stone_spear" => 131,
        "copper_spear" => 190,
        "iron_spear" => 250,
        "golden_spear" => 32,
        "diamond_spear" => 1561,
        "netherite_spear" => 2031,
        // Ranged / special tools
        "bow" => 384,
        "crossbow" => 465,
        "shield" => 336,
        "trident" => 250,
        "mace" => 500,
        "fishing_rod" => 64,
        "carrot_on_a_stick" => 25,
        "warped_fungus_on_a_stick" => 100,
        "flint_and_steel" => 64,
        "shears" => 238,
        "brush" => 64,
        "elytra" => 432,
        // Armor
        "leather_helmet" => 55,
        "leather_chestplate" => 80,
        "leather_leggings" => 75,
        "leather_boots" => 65,
        "chainmail_helmet" | "iron_helmet" => 165,
        "chainmail_chestplate" | "iron_chestplate" => 240,
        "chainmail_leggings" | "iron_leggings" => 225,
        "chainmail_boots" | "iron_boots" => 195,
        "golden_helmet" => 77,
        "golden_chestplate" => 112,
        "golden_leggings" => 105,
        "golden_boots" => 91,
        "diamond_helmet" => 363,
        "diamond_chestplate" => 528,
        "diamond_leggings" => 495,
        "diamond_boots" => 429,
        "netherite_helmet" => 407,
        "netherite_chestplate" => 592,
        "netherite_leggings" => 555,
        "netherite_boots" => 481,
        "turtle_helmet" => 275,
        "wolf_armor" => 64,
        _ => return None,
    };
    Some(v)
}

pub fn infer_armor_slot(name: &str) -> Option<ArmorSlot> {
    let low = name.to_ascii_lowercase();
    if low.contains("helmet") || low.ends_with("_hat") || low.ends_with("_crown") {
        Some(ArmorSlot::Helmet)
    } else if low.contains("chestplate") || low.ends_with("_chest") || low.ends_with("_tunic") {
        Some(ArmorSlot::Chestplate)
    } else if low.contains("leggings") || low.ends_with("_legs") || low.ends_with("_pants") {
        Some(ArmorSlot::Leggings)
    } else if low.contains("boots") || low.ends_with("_feet") || low.ends_with("_shoes") {
        Some(ArmorSlot::Boots)
    } else {
        None
    }
}

pub fn is_vanilla_armor_item(base_item: &str) -> Option<ArmorSlot> {
    let (_, id) = split_ns(base_item);
    if id.ends_with("_helmet") {
        Some(ArmorSlot::Helmet)
    } else if id.ends_with("_chestplate") {
        Some(ArmorSlot::Chestplate)
    } else if id.ends_with("_leggings") {
        Some(ArmorSlot::Leggings)
    } else if id.ends_with("_boots") {
        Some(ArmorSlot::Boots)
    } else {
        None
    }
}

pub fn infer_item_kind(base_item: &str) -> ItemKind {
    let (_, id) = split_ns(base_item);
    match id.as_str() {
        "bow" => ItemKind::Bow,
        "crossbow" => ItemKind::Crossbow,
        "shield" => ItemKind::Shield,
        "trident" => ItemKind::Trident,
        "fishing_rod" => ItemKind::FishingRod,
        "elytra" => ItemKind::Elytra,
        s if s.ends_with("_spear") || s == "spear" => ItemKind::Spear,
        _ => {
            if let Some(slot) = is_vanilla_armor_item(&id) {
                ItemKind::Armor(slot)
            } else {
                ItemKind::Standard
            }
        }
    }
}

pub fn is_back_cosmetic(name: &str) -> bool {
    let low = name.to_ascii_lowercase();
    ["wing", "backpack", "cape", "tail", "balloon", "halo", "horns", "quiver"]
        .iter()
        .any(|kw| low.contains(kw))
}

/// Built-in offline vanilla parent models so standard Java models resolve even without a client `.jar`.
pub fn vanilla_parent_model(normalized_ref: &str) -> Option<Value> {
    let (_, path) = split_ns(normalized_ref);
    match path.as_str() {
        "builtin/generated" | "item/generated" => Some(json!({
            "gui_light": "front",
            "display": {
                "ground": { "rotation": [0, 0, 0], "translation": [0, 2, 0], "scale": [0.5, 0.5, 0.5] },
                "head": { "rotation": [0, 180, 0], "translation": [0, 13, 7], "scale": [1, 1, 1] },
                "thirdperson_righthand": { "rotation": [0, 0, 0], "translation": [0, 3, 1], "scale": [0.55, 0.55, 0.55] },
                "firstperson_righthand": { "rotation": [0, -90, 25], "translation": [1.13, 3.2, 1.13], "scale": [0.68, 0.68, 0.68] },
                "fixed": { "rotation": [0, 180, 0], "scale": [1, 1, 1] }
            }
        })),
        "item/handheld" | "item/handheld_rod" | "item/handheld_mace" => Some(json!({
            "parent": "minecraft:item/generated",
            "display": {
                "thirdperson_righthand": { "rotation": [0, -90, 55], "translation": [0, 4.0, 0.5], "scale": [0.85, 0.85, 0.85] },
                "thirdperson_lefthand": { "rotation": [0, 90, -55], "translation": [0, 4.0, 0.5], "scale": [0.85, 0.85, 0.85] },
                "firstperson_righthand": { "rotation": [0, -90, 25], "translation": [1.13, 3.2, 1.13], "scale": [0.68, 0.68, 0.68] },
                "firstperson_lefthand": { "rotation": [0, 90, -25], "translation": [1.13, 3.2, 1.13], "scale": [0.68, 0.68, 0.68] }
            }
        })),
        "item/spear_in_hand" | "item/handheld_spear" => Some(json!({
            "gui_light": "front",
            "parent": "minecraft:item/generated",
            "display": {
                "firstperson_righthand": { "rotation": [-20, 90, -35], "translation": [3.13, 2.0, 0.13], "scale": [1.36, 1.36, 0.68] },
                "firstperson_lefthand": { "rotation": [-20, -90, 35], "translation": [3.13, 2.0, 0.13], "scale": [1.36, 1.36, 0.68] },
                "thirdperson_righthand": { "rotation": [5, 270, -40], "translation": [0, 2, 2], "scale": [1.7, 1.7, 0.85] },
                "thirdperson_lefthand": { "rotation": [5, -270, 40], "translation": [0, 2, 2], "scale": [1.7, 1.7, 0.85] }
            }
        })),
        "block/block" => Some(json!({
            "gui_light": "side",
            "display": {
                "gui": { "rotation": [30, 225, 0], "translation": [0, 0, 0], "scale": [0.625, 0.625, 0.625] },
                "ground": { "rotation": [0, 0, 0], "translation": [0, 3, 0], "scale": [0.25, 0.25, 0.25] },
                "fixed": { "rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [0.5, 0.5, 0.5] },
                "thirdperson_righthand": { "rotation": [75, 45, 0], "translation": [0, 2.5, 0], "scale": [0.375, 0.375, 0.375] },
                "firstperson_righthand": { "rotation": [0, 45, 0], "translation": [0, 0, 0], "scale": [0.40, 0.40, 0.40] },
                "firstperson_lefthand": { "rotation": [0, 225, 0], "translation": [0, 0, 0], "scale": [0.40, 0.40, 0.40] }
            }
        })),
        "block/cube" => Some(json!({
            "parent": "minecraft:block/block",
            "elements": [{
                "from": [0, 0, 0],
                "to": [16, 16, 16],
                "faces": {
                    "down":  { "texture": "#down" },
                    "up":    { "texture": "#up" },
                    "north": { "texture": "#north" },
                    "south": { "texture": "#south" },
                    "west":  { "texture": "#west" },
                    "east":  { "texture": "#east" }
                }
            }]
        })),
        "block/cube_all" | "block/leaves" => Some(json!({
            "parent": "minecraft:block/cube",
            "textures": {
                "particle": "#all",
                "down": "#all", "up": "#all",
                "north": "#all", "south": "#all",
                "west": "#all", "east": "#all"
            }
        })),
        "block/template_glazed_terracotta" => Some(json!({
            "parent": "minecraft:block/cube",
            "textures": {
                "particle": "#pattern",
                "down": "#pattern", "up": "#pattern",
                "north": "#pattern", "south": "#pattern",
                "west": "#pattern", "east": "#pattern"
            }
        })),
        "block/cube_column" | "block/cube_column_horizontal" => Some(json!({
            "parent": "minecraft:block/cube",
            "textures": {
                "particle": "#side",
                "down": "#end", "up": "#end",
                "north": "#side", "south": "#side",
                "west": "#side", "east": "#side"
            }
        })),
        "block/cube_bottom_top" => Some(json!({
            "parent": "minecraft:block/cube",
            "textures": {
                "particle": "#side",
                "down": "#bottom", "up": "#top",
                "north": "#side", "south": "#side",
                "west": "#side", "east": "#side"
            }
        })),
        "block/slab" => Some(json!({
            "parent": "minecraft:block/block",
            "textures": { "particle": "#side" },
            "elements": [{
                "from": [0, 0, 0], "to": [16, 8, 16],
                "faces": {
                    "down":  { "texture": "#bottom" },
                    "up":    { "texture": "#top" },
                    "north": { "texture": "#side" },
                    "south": { "texture": "#side" },
                    "west":  { "texture": "#side" },
                    "east":  { "texture": "#side" }
                }
            }]
        })),
        "block/slab_top" => Some(json!({
            "parent": "minecraft:block/block",
            "textures": { "particle": "#side" },
            "elements": [{
                "from": [0, 8, 0], "to": [16, 16, 16],
                "faces": {
                    "down":  { "texture": "#bottom" },
                    "up":    { "texture": "#top" },
                    "north": { "texture": "#side" },
                    "south": { "texture": "#side" },
                    "west":  { "texture": "#side" },
                    "east":  { "texture": "#side" }
                }
            }]
        })),
        "block/orientable" => Some(json!({
            "parent": "minecraft:block/cube",
            "textures": {
                "particle": "#front",
                "down": "#top", "up": "#top",
                "north": "#front", "south": "#side",
                "west": "#side", "east": "#side"
            }
        })),
        "block/cross" | "block/tinted_cross" | "block/sugar_cane" => Some(json!({
            "ambientocclusion": false,
            "parent": "minecraft:block/block",
            "textures": { "particle": "#cross" },
            "elements": [
                {
                    "from": [0.8, 0, 8], "to": [15.2, 16, 8],
                    "rotation": { "origin": [8, 8, 8], "axis": "y", "angle": 45, "rescale": true },
                    "shade": false,
                    "faces": {
                        "north": { "uv": [0, 0, 16, 16], "texture": "#cross" },
                        "south": { "uv": [0, 0, 16, 16], "texture": "#cross" }
                    }
                },
                {
                    "from": [8, 0, 0.8], "to": [8, 16, 15.2],
                    "rotation": { "origin": [8, 8, 8], "axis": "y", "angle": 45, "rescale": true },
                    "shade": false,
                    "faces": {
                        "west": { "uv": [0, 0, 16, 16], "texture": "#cross" },
                        "east": { "uv": [0, 0, 16, 16], "texture": "#cross" }
                    }
                }
            ]
        })),
        _ => None,
    }
}
