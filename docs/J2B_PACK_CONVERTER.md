# J2B Pack Converter (Java → Bedrock + Geyser V2)

[English](#english) · [ภาษาไทย](#ภาษาไทย)

---

## English

**J2B Pack Converter** (`ui/j2b.html` + `src-tauri/src/j2b/`) is KaizerHUD Studio's built-in compiler that turns Java Edition resource packs, custom-content plugin configs, and ModelEngine 4 `.bbmodel` blueprints into compact, high-fidelity **Bedrock `.mcpack`** + **Geyser V2** mappings.

### Supported Input Sources
- **CraftEngine** (items, blocks, armor, templates, furniture, fonts/emojis, GUI overlays, `minecraft:` namespace models)
- **ItemsAdder / Nexo / Oraxen** (custom items, blocks, armor, furniture, fonts, GUIs)
- **Vanilla Java 1.21.4+ packs** (`assets/*/items/*.json` modern `item_model` definitions, composite models, paletted permutations, animated `.mcmeta` textures)
- **ModelEngine 4** (`.bbmodel` blueprints — auto-detected or added manually)
- **Bedrock Pack Merging** (deep-merges existing `.mcpack` / `.zip` packs while preserving registries)

### Core Capabilities

1. **1-Step Auto Convert & 3D WebGL Icon Rendering**
   - Drop a `.zip` or folder and J2B runs **Scan → Convert → Render 3D WebGL Icons** automatically, generating crisp inventory icons for 3D models.
2. **Built-in BedrockHex V2 (`bedrock_hex.rs`) — RGB Gradients + Native Underline & Strikethrough**
   - Scans all existing `font/glyph_XX.png` sheets in converted & merged packs, automatically skipping occupied pages, Emoji PUA (`E0–F8`), Thai (`0E`), CJK/Hangul, and RTL pages.
   - Generates native **`128×128` (`8×8` px/char)** proportional font sheets (fixing Bedrock's `MCPE-184059` windowed/GUI-scale RGB split bug with 4× less VRAM):
     - **Core ASCII:** up to 64 High-Key Bright-Shell base colors (~1,344+ RGB shades in OKLab)
     - **Small Caps (`ᴀ–ᴢ`):** up to 34 base colors
     - **Server Symbols:** up to 12–16 base colors
     - **Native Underline & Strikethrough:** dedicated white decorated ASCII glyph sets (`0x20..=0x7E`) so `<underlined>` / `§n` and `<strikethrough>` / `§m` render with full 26-color Bedrock tinting across Holograms, Chat, Scoreboard, Items, and Lore.
   - Exports `plugins/KaizerCore/bedrockhex.json` automatically inside the server `.zip`.
3. **Native 1-Entity ModelEngine 4 Compiler (`bbmodel.rs`)**
   - Compiles each `.bbmodel` into a single native Bedrock `kaizer_meg:<model_id>` entity (1 stitched atlas, full bone hierarchy, Blockbench `< 5.0` & `>= 5.0` keyframe sign handling, Catmull-Rom spline baking, `step` keyframes, `partvis` bitmasks, and RenderDragon `overlay_color` red hurt flash via `kaizer:tint`).
   - Deterministic 8-char FNV-1a path shortening (`<= 41` chars) avoids Bedrock's 80-char drop limit on long VFX names.
   - Pairs with `KaizerExtension` (`ModelEntityRegistrar`) and `KaizerCore` (`BedrockModelBridge`) to reduce mob/VFX entities 30–45×.
4. **Custom Elytra System (2D Static, 2D Animated & 3D Animated + Chest-Slot Icon UI)**
   - Detects chest gliders (`minecraft:elytra` / `equippable` gliders), renders 2D static, 2D flipbook-animated, and full 3D animated wings directly on `minecraft:player` with zero vanilla gray Elytra overlap, emits `kaizer_elytras.json`, and overrides chest-slot JSON UI so custom Elytra icons appear in the armor slot.
   - Pairs with `KaizerExtension` (`ElytraPropertyRegistrar`) and `KaizerCore` (`BedrockElytraBridge`) while preserving 100% native Bedrock gliding physics.
5. **Pure-RP 2D Custom Spear Animations (Zero Extension Required)**
   - Emits pure resource-pack Bedrock 2D custom spear attachables, animations, and conditional `player.animation_controllers.json` (`has_2d_spears`) supporting hold pose, left-click jab/stab, and right-click hold spin/charge/fatigue.
   - Adds Geyser V2 `minecraft:consumable` (`consume_seconds: 1000.0`, `animation: "none"`) + `minecraft:use_effects` (`speed_multiplier: 1.0`) so Bedrock right-click charge & sprint-jousting work natively on Geyser 2.12+.
6. **Universal Display Entity & Furniture Assets (`pack.rs`, `geometry.rs`)**
   - Injects `kaizer:item_display` with full `T * L * S * R` MoLang transforms, **60fps client-side billboard** (`kaizer:bb`: `FIXED / VERTICAL / HORIZONTAL / CENTER` via `q.camera_rotation`), **vanilla/custom calibration** (`kaizer:mode`: custom attachables, vanilla blocks, vanilla flat items, vanilla swords/tools), and `kaizer:tint`.
   - Automatically filters negative-volume inverted backface-outline cubes (`dx * dy * dz < -1e-6`) so Blockbench outline shells don't obscure inner 3D models on Bedrock.
   - Injects invisible Shulker hitbox hiding (so furniture collision shulkers never poke out) and unified **MoreRows** (`ui/chest_screen.json`) support.
7. **Lossless Pack Compression (`atlas.rs`)**
   - Adaptive PNG filtering, `Rgb8` for opaque images, transparent RGB zeroing, removal of `.next_power_of_two()` empty padding, repeated-frame deduplication, and compact JSON reduce unpacked pack size by **~85%** with zero visual quality loss.

### Server Installation
1. Export from **J2B** (choose your Geyser server folder in the shared selector).
2. Drop the exported files onto your server:
   - `kaizerj2b.mcpack` → Geyser `packs/` folder
   - `geyser_item_mappings.json` (and block mappings if present) → Geyser `custom_mappings/` folder
   - `plugins/KaizerCore/bedrockhex.json` → `plugins/KaizerCore/`
3. Install **`KaizerCore-1.0.7.jar`** in `plugins/` (recommended: PacketEvents 2.14+) and **`KaizerExtension-1.0.2.jar`** in Geyser's `extensions/` folder, then restart.

---

## ภาษาไทย

**J2B Pack Converter** (`ui/j2b.html` + `src-tauri/src/j2b/`) คือตัวแปลงแพ็ก Java → Bedrock และ Geyser V2 ในตัวของ KaizerHUD Studio ที่แปลงแพ็กไอเท็ม บล็อก ชุดเกราะ ปีก หอก เฟอร์นิเจอร์ ฟอนต์ GUI และโมเดล ModelEngine 4 (`.bbmodel`) ให้ใช้งานบน Bedrock ได้ครบและขนาดเล็ก

### แหล่งข้อมูลที่รองรับ
- **CraftEngine** (ไอเท็ม, บล็อก, ชุดเกราะ, template, เฟอร์นิเจอร์, ฟอนต์/อีโมจิ, GUI, โมเดล namespace `minecraft:`)
- **ItemsAdder / Nexo / Oraxen** (ไอเท็ม, บล็อก, ชุดเกราะ, เฟอร์นิเจอร์, ฟอนต์, GUI)
- **แพ็ก Java 1.21.4+ มาตรฐาน** (`items/*.json`, composite model, paletted permutations, อนิเมชัน `.mcmeta`)
- **ModelEngine 4** (`.bbmodel` ตรวจจับอัตโนมัติหรือเพิ่มเองได้)
- **รวมแพ็ก Bedrock (Deep Merge)** รวม `.mcpack` เดิมเข้าด้วยกันโดยไม่ทับ Registry

### ความสามารถหลัก

1. **แปลง + เรนเดอร์ไอคอน 3D WebGL จบในขั้นตอนเดียว** — เพิ่ม `.zip` หรือโฟลเดอร์แล้วระบบสแกน แปลง และเรนเดอร์ไอคอน 3D ให้พร้อมกด Export ทันที
2. **BedrockHex V2 ในตัว (`bedrock_hex.rs`) — สี RGB ไล่เฉด + ขีดเส้นใต้ / ขีดฆ่าบน Bedrock**
   - สแกนและข้ามหน้าฟอนต์ที่มีคนใช้แล้ว, Emoji PUA (`E0–F8`), ภาษาไทย (`0E`), CJK/Hangul อัตโนมัติ
   - สร้างแผ่นฟอนต์มาตรฐาน **`128×128`** แก้บั๊กสีแตกตอนย่อหน้าต่าง (`MCPE-184059`) และประหยัด VRAM 4 เท่า พร้อมชุดสี Core ASCII 64 สีฐาน (~1,344+ เฉด), Small Caps 34 สีฐาน, สัญลักษณ์ 12–16 สีฐาน และ **ชุดอักษรขีดเส้นใต้ (`<underlined>`) + ขีดฆ่า (`<strikethrough>`)** ที่รับสี Bedrock ครบ 26 สี
   - ส่งออก `plugins/KaizerCore/bedrockhex.json` ให้อัตโนมัติ
3. **คอมไพล์ ModelEngine 4 เป็น 1 Entity แท้ (`bbmodel.rs`)** — แปลง `.bbmodel` เป็น `kaizer_meg:<model_id>` 1 ตัวต่อมอนสเตอร์/VFX พร้อมแอนิเมชันทุกกระดูก, Catmull-Rom, `partvis` และเอฟเฟกต์ตีตัวแดงบน RenderDragon ลดอาการแลค 30–45 เท่า
4. **Custom Elytra (2D นิ่ง, 2D อนิเมชัน, 3D อนิเมชัน + ไอคอนช่องเสื้อเกราะ)** — แสดงปีกคัสตอมบนผู้เล่นโดยไม่ซ้อนกับปีกสีเทา Vanilla และร่อนแบบ Bedrock แท้ 100%
5. **แอนิเมชันหอก 2D คัสตอมแบบ Pure-RP (ไม่ต้องใช้ Extension)** — ครบทั้งท่าถือ คลิกซ้ายแทง และคลิกขวาค้างหมุน/ชาร์จ/พุ่งแทง ผ่าน Geyser V2 `use_modifiers`
6. **ระบบ Display Entity / เฟอร์นิเจอร์ / โฮโลแกรม (`pack.rs`, `geometry.rs`)** — ใส่ `kaizer:item_display` พร้อม Billboard 60fps (`kaizer:bb`), โหมดปรับมุมบล็อก/ไอเท็ม (`kaizer:mode`), กรองเปลือก outline กลับด้าน (`dx * dy * dz < -1e-6`), ซ่อนหัว Shulker Hitbox, และ MoreRows
7. **ลดขนาดแพ็กแบบไม่เสียความคมชัด (~85%)** — บีบอัด PNG แบบ Adaptive + `Rgb8`, ตัด padding ว่าง, deduplicate เฟรมซ้ำ, และย่อ JSON แบบ Compact

### การติดตั้งบนเซิร์ฟเวอร์
1. กด **Export** จากแท็บ **J2B** (เลือกโฟลเดอร์ Geyser ให้ตรงกับเซิร์ฟ)
2. วาง `kaizerj2b.mcpack` ในโฟลเดอร์ `packs/` ของ Geyser, วาง `geyser_item_mappings.json` ใน `custom_mappings/`, และวาง `bedrockhex.json` ใน `plugins/KaizerCore/`
3. ใส่ **`KaizerCore-1.0.7.jar`** ใน `plugins/` และ **`KaizerExtension-1.0.2.jar`** ในโฟลเดอร์ `extensions/` ของ Geyser แล้วรีสตาร์ตเซิร์ฟเวอร์
