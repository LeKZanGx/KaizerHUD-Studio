# CHANGELOG — KaizerHUD Studio

> เริ่มไฟล์นี้ 2026-11-23 (ก่อนหน้านี้บันทึกอยู่ใน `HANDOFF.md` และ `docs/*.md`)

## v1.2.6 (2026-12-16)

### English

#### Plugins Updated
- **Updated `KaizerConverter-1.0.3.jar`**, **`KaizerCore-1.1.5.jar`**, and **`KaizerExtension-1.0.4.jar`** (`KaizerProxy-1.0.1.jar` unchanged)
- **Upgrade note:** update `KaizerConverter 1.0.3`, `KaizerCore 1.1.5`, and `KaizerExtension 1.0.4` together, then run `/kconvert force` and restart — 3D entity model bitmasks moved from 24-bit to 19-bit (`0..524,287`).

#### Desktop Studio & MCP Server
- **Pixel Studio**: built-in pixel-art sprite and icon editor integrated across HUD, GUI, and Dialogue workspaces (`ui/js/pixelstudio.js`, `ui/css/pixelstudio.css`), plus `pixel_*` tools in the local MCP server (`mcp-server/pixel_engine.mjs`).
- **Lossless J2B Pack Optimizer (`src-tauri/src/j2b/`)**: SHA-256 deduplication for `zicons`/`zitems` PNGs (`deduplicate_icon_textures`), lossless PNG compression on WebGL-rendered icons, unused-texture skipping & height-sorted `align4` atlas packing in `.bbmodel`, compact JSON inside `.mcpack`, and `STORED` binary ZIP entries for PNG/OGG assets.
- **Fixed — `.bbmodel` Z-fighting & flickering planes (`j2b/geometry.rs`, `j2b/bbmodel.rs`)**: expands flat double-sided planes (`size == 0`) to `0.02` px and separates coplanar overlapping faces (up to 3 passes) without shifting side-by-side cubes; fixes false animated-strip cropping on square skins (`64x64`) and HD textures (`512x512`).
- **Fixed — Geyser startup warnings (`j2b/bbmodel.rs`, `j2b/parsers.rs`)**: uses 19-bit (`< 1M`) animation/bone bitmasks and normalizes vanilla sub-model stems (`spyglass_in_hand`, `trident_in_hand`, `shield_blocking`, etc.) to their real Java item IDs while skipping non-item helper templates.

#### KaizerConverter 1.0.3
- **In-game `/kconvert` Settings UI + Per-Namespace Animation Control**: opens a native Paper `1.21.6+` Dialog on Java (zero Java resource pack, zero pack collision) and a Cumulus `CustomForm` on Bedrock via Floodgate/Geyser, with full J2B toggles and a dedicated Animation Namespaces page listing `.png.mcmeta` counts per pack (`config-version: 4`).
- **Lossless J2B Resource Pack Optimizer**: pure-Java `CompactPngEncoder` (1/2/4/8-bit `PLTE+tRNS` indexed PNG + adaptive RGB/RGBA), SHA-256 deduplication for `zicons`, `zmodels` (including `_f*` frames), `.geo.json`, and display animations, unused-texture skipping, tight `align4` atlas packing, compact pack JSON, and `ZipEntry.STORED` for binary assets.
- **Auto-Backup Cap (Max 2)**: lowers default `backup.max-backups` from `5` to `2` (auto-upgraded via `ConfigUpgrade`) with automatic pruning on plugin startup and conversion.
- **Fixed — `.bbmodel` Z-fighting, texture crop, 19-bit bitmasks & `*_in_hand` mapping** (matching Desktop Studio).

#### KaizerCore 1.1.5 & KaizerExtension 1.0.4
- **Fixed — BetterModel T-pose when only Bedrock viewers are present (`BedrockModelBridge`)**: bootstraps built-in animations and ticks `RenderPipeline` when no Java viewer is attached.
- **Fixed — Standby pig glitch on pack mismatch**: proxy entities identify models via FNV-1a 64-bit UUID hash (`KZMG` marker) instead of list slot index, and `KaizerExtension` suppresses unknown spawns cleanly.
- **Fixed — Geyser `+- 1 million` int property WARN spam**: `ModelEntityRegistrar` and `BedrockModelBridge` use 19-bit (`0..524,287`) property bitmasks.

### ภาษาไทย

#### ปลั๊กอินที่อัปเดตในเวอร์ชันนี้
- **อัปเดต `KaizerConverter-1.0.3.jar`**, **`KaizerCore-1.1.5.jar`** และ **`KaizerExtension-1.0.4.jar`** (`KaizerProxy-1.0.1.jar` ไม่เปลี่ยน)
- **หมายเหตุการอัปเดต:** กรุณาอัปเดตทั้ง 3 ไฟล์นี้พร้อมกัน แล้วสั่ง `/kconvert force` + รีสตาร์ทเซิร์ฟเวอร์ เพราะระบบ bitmask ของโมเดล 3D ปรับจาก 24-bit เป็น 19-bit (`0..524,287`)

#### Desktop Studio & MCP Server
- **Pixel Studio**: เครื่องมือวาดและแก้ไขภาพพิกเซลในตัว ใช้งานได้จาก HUD, GUI และ Dialogue Studio (`ui/js/pixelstudio.js`) พร้อมเครื่องมือ `pixel_*` บน MCP Server (`mcp-server/pixel_engine.mjs`)
- **Optimize แพ็ก J2B แบบ Lossless (`src-tauri/src/j2b/`)**: แชร์ไฟล์ไอคอน `zicons`/`zitems` ที่เหมือนกันอัตโนมัติ, บีบอัดไอคอน WebGL แบบ Lossless PNG, ข้าม texture ที่ไม่ถูกใช้และเรียง Atlas แบบ `align4` ใน `.bbmodel`, ย่อ JSON ใน `.mcpack` และเก็บไฟล์ภาพ/เสียงใน ZIP แบบ `STORED`
- **แก้ — โมเดล `.bbmodel` แผ่นกระพริบ/Z-fighting และตัด texture ผิด**: ขยายแผ่นแบนสองด้าน (`size == 0`) เป็น `0.02` px และแยกผิวที่ซ้อนระนาบเดียวกันออก (สูงสุด 3 รอบ) โดยไม่ขยับบล็อกข้างเคียง พร้อมแก้การตัดภาพสกินจัตุรัส/HD (`64x64`, `512x512`) ผิดเป็นแผ่น animation
- **แก้ — คำเตือน Geyser ตอนเปิดเซิร์ฟ**: ปรับ bitmask ของแอนิเมชัน/ชิ้นส่วนโมเดล 3D เป็น 19-bit (`< 1,000,000`) และแปลงชื่อ sub-model ของ vanilla (`spyglass_in_hand`, `trident_in_hand`, `shield_blocking` ฯลฯ) กลับเป็นชื่อไอเทมจริงของ Java

#### KaizerConverter 1.0.3
- **หน้าตั้งค่า `/kconvert` ในเกม + ปิดแอนิเมชันรายแพ็ก**: ฝั่ง Java (`1.21.6+`) ใช้ Dialog แท้แบบไม่พึ่ง RP และฝั่ง Bedrock ใช้ Cumulus `CustomForm` มีสวิตช์ปรับ J2B ครบพร้อมหน้าแยก **Animation Namespaces** ให้เลือกเปิด/ปิดแอนิเมชันแยกตามแพ็ก (`config-version: 4`)
- **Optimize แพ็ก J2B แบบ Lossless**: เพิ่ม `CompactPngEncoder` (Indexed PNG `1/2/4/8-bit` + Adaptive RGB/RGBA), แชร์ไฟล์ PNG/geo/animation ที่เหมือนกันด้วย SHA-256, ข้าม texture ที่ไม่ได้ใช้งานจริง, จัดหน้า Atlas แบบ `align4` ไม่พองตัวเป็นกำลังสอง, และเขียน JSON แบบย่อพร้อมเก็บไฟล์ภาพ/เสียงใน ZIP แบบ `STORED`
- **จำกัด Auto-Backup สูงสุด 2 ชุด**: ปรับค่าเริ่มต้น `backup.max-backups` เป็น `2` (อัปเกรดจาก `5` ให้อัตโนมัติ) และลบของเก่าอัตโนมัติทั้งตอนเปิดเซิร์ฟและหลังแปลงไฟล์
- **แก้ — `.bbmodel` Z-fighting, ตัด texture ผิด, bitmask 19-bit และ `*_in_hand`** ให้ตรงกับ Desktop Studio

#### KaizerCore 1.1.5 & KaizerExtension 1.0.4
- **แก้ — โมเดล BetterModel ยืนตรง (T-pose) เมื่อมีแต่ผู้เล่น Bedrock**: ให้ `BedrockModelBridge` กระตุ้นแอนิเมชันและ tick `RenderPipeline` อัตโนมัติแม้ไม่มีผู้เล่น Java อยู่ใกล้
- **แก้ — โมเดลขึ้นเป็นหมูเมื่อแพ็กไม่ตรง**: ระบุตัวโมเดลผ่าน UUID hash (FNV-1a 64-bit, `KZMG`) แทนลำดับลิสต์ และให้ `KaizerExtension` ซ่อน entity ที่ยังไม่รู้จักอย่างปลอดภัย
- **แก้ — สแปม WARN `+- 1 million` ใน Geyser**: ใช้ bitmask 19-bit (`0..524,287`) แทน 24-bit

## v1.2.5 (2026-12-15)

### English

#### Plugins Updated
- **Updated `KaizerConverter-1.0.2.jar`** (`KaizerCore-1.1.4.jar`, `KaizerExtension-1.0.3.jar`, and `KaizerProxy-1.0.1.jar` unchanged)

#### Desktop Studio
- **Pixel Theme (default)**: clean Bedrock OreUI-inspired slate theme with crisp pixel typography (`KzPixel.ttf`) scaled cleanly to the display's DPI; switch anytime via `View > Pixel Theme`.
- **Interactive Guided Tour**: step-by-step walkthroughs (`Help > Guided Tour`) across HUD Studio, GUI Studio, J2B Converter, and Dialogue Studio with hands-on highlighted actions.
- **Fixed — Java 26.x 3D model rotations**: J2B model compilation and GUI Studio's 3D item preview now parse both classic (`axis`/`angle`) and per-axis (`{origin, x, y, z}`) element rotations so bows, staves, and multi-part weapons keep their angles intact.
- **Fixed — J2B 3D Preview & icon UV orientation**: corrected face UV rotation direction (90°/270° clockwise) and enabled 3D backface culling so animated/layered effects match Java Edition.
- **Fixed — `kaizer:item_display` orientation**: attachables rendered inside `kaizer:item_display` (furniture & floating parts) now use the `thirdperson_display` pose without hand transforms.
- **MCP Server**: added GUI Studio `control` and `map` element support in the bridge and safer recovery when `catalog.json` is malformed.

#### KaizerConverter 1.0.2
- **Fixed — Java 26.x 3D model rotations**: `BedrockGeometryBuilder` and `PureJavaIconRenderer` now read per-axis `{origin, x, y, z}` element rotations as well as `axis`/`angle`.
- **Fixed — `kaizer:item_display` orientation**: attachables on `kaizer:item_display` use `thirdperson_display` without hand rotation/scaling.
- **Item config fallback**: when live server item inspection returns 0 items or fails, reads base material, CustomModelData, `item_model`, and `equippable` from Nexo/Oraxen YAML item configs and reports any scan warnings clearly.
- **Higher-resolution icons (`icon-size: 128`)**: raised default rendered icon size from `32` to `128` (`config-version: 2`) with automatic upgrade for unmodified existing configs.

### ภาษาไทย

#### ปลั๊กอินที่อัปเดตในเวอร์ชันนี้
- **อัปเดต `KaizerConverter-1.0.2.jar`** (`KaizerCore-1.1.4.jar`, `KaizerExtension-1.0.3.jar` และ `KaizerProxy-1.0.1.jar` ไม่เปลี่ยน)

#### Desktop Studio
- **Pixel Theme (ค่าเริ่มต้น)**: ธีมโทน OreUI พร้อมฟอนต์พิกเซลคมชัด (`KzPixel.ttf`) ที่ปรับสเกลตาม DPI หน้าจออัตโนมัติ สลับกลับได้ตลอดที่ `View > Pixel Theme`
- **Guided Tour พาทำทีละขั้น**: คู่มือแนะนำการใช้งานแบบโต้ตอบ (`Help > Guided Tour`) ครบทั้ง HUD Studio, GUI Studio, J2B Converter และ Dialogue Studio
- **แก้ — โมเดล 3D รุ่น Java 26.x ชิ้นส่วนแตก**: ตัวแปลง J2B และพรีวิว 3D ใน GUI Studio รองรับการหมุนแบบแยกแกน `{origin, x, y, z}` ควบคู่กับ `axis`/`angle` เดิมแล้ว ทำให้ธนู คทา และอาวุธ 3D ไม่ตั้งตรงผิดมุม
- **แก้ — ทิศ UV และหน้าหลังใน J2B 3D Preview**: แก้ทิศทางการหมุน UV ของ face (90°/270° ตามเข็มนาฬิกา) และเปิด backface culling สำหรับโมเดล 3D ให้แสดงผลตรงกับ Java
- **แก้ — ทิศของ `kaizer:item_display`**: attachable ที่แสดงบน `kaizer:item_display` (เฟอร์นิเจอร์และชิ้นส่วนลอย) ใช้ท่า `thirdperson_display` ที่ไม่มีการหมุนของมือแล้ว
- **MCP Server**: รองรับ element ชนิด `control` และ `map` ใน GUI Studio bridge และป้องกันการเขียนทับเมื่อ `catalog.json` เสียหาย

#### KaizerConverter 1.0.2
- **แก้ — โมเดล 3D รุ่น Java 26.x ชิ้นส่วนแตก**: `BedrockGeometryBuilder` และ `PureJavaIconRenderer` รองรับการหมุนแบบแยกแกน `{origin, x, y, z}` แล้ว
- **แก้ — ทิศของ `kaizer:item_display`**: attachable บน `kaizer:item_display` ใช้ท่า `thirdperson_display` โดยไม่ติดท่าถือในมือ
- **Fallback อ่านค่าไอเทมจาก YAML**: เมื่อการดึงข้อมูลไอเทมสดจากเซิร์ฟเวอร์ได้ 0 หรือเกิด error จะเติมข้อมูล base material, CustomModelData, `item_model` และ `equippable` จากไฟล์ YAML ของ Nexo/Oraxen พร้อมแจ้งเตือนในรายงาน
- **ไอคอนคมชัดขึ้น (`icon-size: 128`)**: ปรับค่าเริ่มต้นความละเอียดไอคอนจาก `32` เป็น `128` (`config-version: 2`) พร้อมอัปเกรด config เดิมที่ยังไม่เคยแก้ให้อัตโนมัติ

## v1.2.4 (2026-12-14)

### English

#### Plugins Updated
- **Updated `KaizerConverter-1.0.1.jar`** & **`KaizerCore-1.1.4.jar`** (`KaizerExtension-1.0.3.jar` and `KaizerProxy-1.0.1.jar` unchanged)

#### KaizerConverter 1.0.1 — ItemsAdder 4 & Nexo support, safer `/kconvert`
- **ItemsAdder 4 packs**: reads `pack.mcmeta` overlays, `range_dispatch` items, the `gui` model of `select(display_context)` as the inventory icon, and `minecraft:special` models (`base`), so tridents and other special items convert. IA internal helpers (`_iainternal:player_model*`, `humanoid_equipment*`) and IA's remapped vanilla blocks (`block/original/*`) are skipped.
- **Nexo packs**: CustomModelData items whose models use the `minecraft:` namespace (e.g. `minecraft:default/ruby_sword`) now convert; custom block models shipped by the pack are kept.
- **Clearer report**: CustomModelData entries are counted as parsed / exported / skipped with the reason, fractional thresholds and duplicate CMDs are warned about, and a run that exports 0 items no longer replaces the previous working pack (use `/kconvert force` to override).
- **Confirm, backup & restore**: `/kconvert confirm` before overwriting converted packs, automatic timestamped backups, `/kconvert backups`, and `/kconvert restore [latest|name]`.
- **Fixed — Geyser rejected `kaizerj2b.mcpack`**: the icon index is now `kaizer_icon_index.json`; older Geyser builds read any zip entry whose name contains `manifest.json` as the pack manifest.
- **Chest GUIs**: KaizerCore GUI Studio menu artwork is no longer mistaken for chest GUIs, ItemsAdder's `font_images` unicode cache is used to match menus, and frames snap to the 18×18 slot grid; fixed an NPE on menus without slots.
- **Emoji fonts**: KaizerCore / GUI Studio / Dialogue internal fonts are no longer packed as Bedrock emoji (they used to overwrite glyph pages).
- **BetterHud → Bedrock HUD**: honours `disable-legacy-offset: false` (layouts move up 54 px), layout `offset`/`align` centering, `pixel:`/`gui:` offsets, image scale, and `[string:x]` / `[number:x]` placeholders from `placeholders/*.yml` — matching Desktop Studio's HUD import.

#### KaizerCore 1.1.4
- **Thrown custom tridents** fly as `kaizer:item_display` with exact Bedrock rotation instead of an armor-stand proxy.
- New `bedrock.model-bridge` option (default `true`) to turn the native BetterModel/ModelEngine Bedrock bridge off when diagnosing connection problems.

#### Desktop Studio (J2B)
- Same ItemsAdder 4 handling as KaizerConverter: skips `_iainternal` helper items, reads `minecraft:special` base models, uses the `gui` display-context model as the 2D icon, and applies the new block rules (skip `block/original/*`, keep `minecraft:` block models the pack ships).

### ภาษาไทย

#### ปลั๊กอินที่อัปเดตในเวอร์ชันนี้
- **อัปเดต `KaizerConverter-1.0.1.jar`** และ **`KaizerCore-1.1.4.jar`** (`KaizerExtension-1.0.3.jar` และ `KaizerProxy-1.0.1.jar` ไม่เปลี่ยน)

#### KaizerConverter 1.0.1 — รองรับ ItemsAdder 4 และ Nexo, `/kconvert` ปลอดภัยขึ้น
- **แพ็ก ItemsAdder 4**: อ่าน overlay ใน `pack.mcmeta`, ไอเท็มแบบ `range_dispatch`, ใช้โมเดล `gui` ของ `select(display_context)` เป็นไอคอนในช่องเก็บของ และอ่านโมเดล `minecraft:special` (`base`) ทำให้สามง่ามและไอเท็มพิเศษแปลงได้ ข้ามไอเท็มภายในของ IA (`_iainternal:player_model*`, `humanoid_equipment*`) และบล็อก vanilla ที่ IA ย้ายไว้ (`block/original/*`)
- **แพ็ก Nexo**: ไอเท็ม CustomModelData ที่โมเดลอยู่ใน namespace `minecraft:` (เช่น `minecraft:default/ruby_sword`) แปลงได้แล้ว และเก็บโมเดลบล็อกคัสตอมที่แพ็กมีมาให้
- **รายงานชัดขึ้น**: นับ CustomModelData ว่าอ่านได้ / แปลงได้ / ข้ามกี่ตัวพร้อมเหตุผล เตือน threshold ทศนิยมและ CMD ซ้ำ และถ้ารอบไหนแปลงได้ 0 ไอเท็ม จะไม่เอาไปทับแพ็กเดิมที่ใช้ได้ (สั่ง `/kconvert force` ถ้าต้องการทับ)
- **ยืนยัน สำรอง และกู้คืน**: ต้องพิมพ์ `/kconvert confirm` ก่อนเขียนทับแพ็กเดิม, สำรองไฟล์อัตโนมัติพร้อมเวลา, `/kconvert backups` และ `/kconvert restore [latest|ชื่อ]`
- **แก้ — Geyser ไม่ยอมโหลด `kaizerj2b.mcpack`**: เปลี่ยนชื่อไฟล์ดัชนีไอคอนเป็น `kaizer_icon_index.json` เพราะ Geyser รุ่นเก่าอ่านทุกไฟล์ที่ชื่อมีคำว่า `manifest.json` เป็นไฟล์หลักของแพ็ก
- **Chest GUI**: ไม่เข้าใจผิดว่ารูปเมนูของ KaizerCore GUI Studio เป็น chest GUI แล้ว, ใช้ unicode cache ของ `font_images` ใน ItemsAdder จับคู่เมนู, จัดกรอบให้ตรงช่อง 18×18 และแก้ NPE ของเมนูที่ไม่มีจำนวนช่อง
- **ฟอนต์อิโมจิ**: ไม่เอาฟอนต์ภายในของ KaizerCore / GUI Studio / Dialogue ไปทำเป็นอิโมจิ Bedrock อีก (เดิมไปทับหน้า glyph)
- **BetterHud → HUD Bedrock**: รองรับ `disable-legacy-offset: false` (ยก layout ขึ้น 54px), การจัดกลางด้วย `offset`/`align` ของ layout, ระยะ `pixel:`/`gui:`, scale ของรูป และ placeholder `[string:x]` / `[number:x]` จาก `placeholders/*.yml` ให้ตรงกับการนำเข้า HUD ของ Desktop Studio

#### KaizerCore 1.1.4
- **สามง่ามคัสตอมที่ปาออกไป** บินด้วย `kaizer:item_display` หมุนตรงทิศบน Bedrock แทน armor stand
- เพิ่มตัวเลือก `bedrock.model-bridge` (ค่าเริ่มต้น `true`) ไว้ปิดสะพานโมเดล BetterModel/ModelEngine ฝั่ง Bedrock ตอนไล่หาสาเหตุผู้เล่นหลุด

#### Desktop Studio (J2B)
- รองรับ ItemsAdder 4 แบบเดียวกับ KaizerConverter: ข้ามไอเท็มภายใน `_iainternal`, อ่านโมเดล `minecraft:special` แบบ base, ใช้โมเดล display-context `gui` เป็นไอคอน 2D และใช้กฎบล็อกใหม่ (ข้าม `block/original/*`, เก็บโมเดลบล็อก `minecraft:` ที่แพ็กมีมาให้)

## v1.2.3 (2026-12-13)

### English

#### Plugins Updated
- **New `KaizerConverter-1.0.0.jar`** (Zero-PC Server-Side Auto-Converter — Set 2 / Plugins Only)
- **Updated `KaizerCore-1.1.3.jar`** & **`KaizerProxy-1.0.1.jar`** (`KaizerExtension-1.0.3.jar` unchanged)

#### New Plugin — `KaizerConverter-1.0.0.jar` (Zero-PC Server-Side Auto-Converter)
- **1-command server-side conversion (`/kconvert`)** for Paper / Purpur / Folia (`1.21.x–26.x`, Java 21+) — built for server owners without a PC (100% pure Java headless rendering, zero GPU, zero external host, SHA-256 incremental cache; requires **Geyser + Floodgate**):
  - **J2B Resource Packs & Headless 3D Icons**: auto-detects **CraftEngine**, **ItemsAdder**, **Nexo**, **Oraxen**, and drop-in `input/*.zip` packs → renders 2D/3D icons (`PureJavaIconRenderer`) and generates `kaizerj2b.mcpack`, `geyser_item_mappings.json`, and `geyser_block_mappings.json`.
  - **Full Combat, Armor, Elytra, Block & Furniture Parity**: supports 1.21.4+ client items + `range_dispatch` CMD (MMOItems), multi-frame animated textures, Java-style tip-down 1st-person sword swing (`PlayerAnimationBundler`), 2D/3D custom Spears (`kaizer:spear_2d` + jab/charge/recoil), 2D armor, 3D wings, 2D/3D custom Elytras (with `minecraft:elytra` icons in chests/inventory + native gliding), `kaizer:item_display` furniture, and built-in **Vanilla Block Geometry Templates** (`anvil`, `trapdoor`, `door`, `stairs`, `slab`, `fence`, `wall`, `cactus`, `glazed_terracotta`, etc.) with matched unrotated `selection_box` & `collision_box`.
  - **3D Entity Models (`.bbmodel`)**: compiles **BetterModel** & **ModelEngine 4** `.bbmodel` blueprints into single-entity Bedrock `kaizer_meg:*` models + `kaizer_models.json`.
  - **Auto-Aligned Chest GUIs, Tooltips, Emoji Fonts & Studio-Grade OKLab BedrockHex V2**: generates `ui/chest_screen.json`, `kaizer_tooltips.json` + `ui/ui_common.json`, emoji/icon font sheets, and Desktop Studio's parallelized **OKLab High-Key Bright-Shell Optimizer** (`69 base colors / 36 sheets / 1,300+ shades`) for smooth gradients across Chat, Holograms, Item Names, and Lore.
  - **NPC Dialogues**: converts **LuxDialogues** into `KaizerCore/dialogues/*.yml` + `KaizerDialogue_kzdlg.mcpack`.
  - **Universal Multi-Plugin HUD Engine**: auto-detects and converts **BetterHud**, **MythicHUD**, and **HappyHUD** into `KaizerCore/hud/hud.yml` + `custom_hud.mcpack` (5 vanilla bars + unlimited custom RPG bars via `placeholder`/`listeners/*.yml`, 4 fill directions, flipbook bar strips, `scale:`, 6 condition operators, 9-slot custom hotbar, mobile inventory button, and live 3D player head).
  - Full documentation added at `docs/KAIZER_CONVERTER.md`, `plugins/KaizerConverter/README.md`, and the GitHub Wiki (`Plugin-KaizerConverter`), including Floodgate, `send-floodgate-data: true`, and `key.pem` setup for Velocity.

#### Plugin, Release & Studio Fixes
- **Fixed (`KaizerCore 1.1.3` `BedrockHex` / `DebugText` Holograms)**: added a 4-stage **124-byte per-line Tint-Sticky Budget Optimizer** (`convertForDebugText`) so long bold/gradient `TEXT_DISPLAY` holograms never get silently truncated by Bedrock's 128-byte `DebugText` line limit.
- **Fixed (`KaizerCore 1.1.3` `BedrockElytraBridge`)**: raised PacketEvents listener priority to `HIGHEST` (runs after `BedrockHex`) and always embeds the 0-width marker in chest-slot lore so 3D gradient-named custom Elytras keep their custom armor-slot icon on Bedrock.
- **Fixed (`KaizerCore 1.1.3` `AddonManager` & `KaizerAddon`)**: child-first `getResource()` and direct JAR resource extraction in `saveResource()` so standalone addons load their own bundled `config.yml` instead of `KaizerCore`'s.
- **Upgraded (`KaizerProxy 1.0.1`)**: supports chunked streaming of `geyserpack:*` `.mcpack` files and `custom_mappings/geyser_{item,block}_mappings.json` from `KaizerConverter` directly into `Geyser-Velocity`.
- **GUI Studio (`gs_mcrender.js`)**: added 3D Ender Dragon head rendering support in the icon previewer.
- **Releases & Discord**: split download tables into two clear sets — **Set 1 (Desktop App + Plugins)** and **Set 2 (Plugins Only — Zero-PC `/kconvert`)**.

### ภาษาไทย

#### ปลั๊กอินที่อัปเดตในเวอร์ชันนี้
- **ปลั๊กอินใหม่ `KaizerConverter-1.0.0.jar`** (ตัวแปลงบนเซิร์ฟไม่ง้อคอม — ชุดที่ 2 ปลั๊กอินล้วน)
- **อัปเดต `KaizerCore-1.1.3.jar`** และ **`KaizerProxy-1.0.1.jar`** (`KaizerExtension-1.0.3.jar` ไม่มีการเปลี่ยนแปลง)

#### ปลั๊กอินใหม่ — `KaizerConverter-1.0.0.jar` (แปลงไฟล์บนเซิร์ฟโดยตรง ไม่ต้องใช้คอม)
- **แปลงไฟล์จบในคำสั่งเดียว (`/kconvert`)** บน Paper / Purpur / Folia (`1.21.x–26.x`, Java 21+) สำหรับเจ้าของเซิร์ฟเวอร์ที่ไม่มีคอมพิวเตอร์ (ทำงานด้วย Pure Java 100%, ไม่ต้องใช้ GPU, ไม่ต้องมีเซิร์ฟเวอร์กลาง, มีแคช SHA-256 ข้ามไฟล์ที่ไม่เปลี่ยน; ต้องมี **Geyser + Floodgate**):
  - **แปลง J2B และเรนเดอร์ไอคอน 3D อัตโนมัติ:** ตรวจจับ **CraftEngine**, **ItemsAdder**, **Nexo**, **Oraxen** และ `.zip` ใน `input/` → สร้าง `kaizerj2b.mcpack`, `geyser_item_mappings.json`, และ `geyser_block_mappings.json`
  - **ฟีเจอร์เทียบเท่าโปรแกรมคอมครบ:** รองรับไอเทม 1.21.4+ และ `range_dispatch` (MMOItems), ภาพเคลื่อนไหวหลายเฟรม, ท่าตีดาบมุมมองบุคคลที่ 1 แบบ Java (ปลายดาบงุ้มลง), หอก 2D/3D (แทง/คลิกค้างชาร์จ/ท่าแทงค้าง), ชุดเกราะ 2D, ปีก 3D, Elytra 2D/3D (เห็นไอคอนครบทั้งใน `/ce` หีบ และช่องสวมใส่ พร้อมบินได้ปกติ), เฟอร์นิเจอร์ `item_display`, และทรงบล็อค Vanilla 3D (`anvil`, `trapdoor`, `door`, `stairs`, `slab`, `fence`, `cactus`, `glazed_terracotta` ฯลฯ) พร้อม `selection_box`/`collision_box` ตรงบานทุกทิศ
  - **โมเดล 3D Entity (`.bbmodel`):** แปลงโมเดลจาก **BetterModel** และ **ModelEngine 4** เป็น 1-Entity `kaizer_meg:*` + `kaizer_models.json`
  - **Chest GUI, Tooltip, Emoji & BedrockHex OKLab ระดับโปรแกรมคอม:** จัดตำแหน่ง `ui/chest_screen.json` อัตโนมัติ, สร้าง `kaizer_tooltips.json`, ฟอนต์อิโมจิ และพอร์ต **OKLab High-Key Bright-Shell Optimizer (69 สี / 36 แผ่น / 1,300+ เฉด)** จาก Desktop Studio มาไล่เฉดสีเนียนทั้งแชท Hologram ชื่อไอเท็ม และ Lore
  - **บทสนทนา NPC:** แปลง **LuxDialogues** → `KaizerCore/dialogues/*.yml` + `KaizerDialogue_kzdlg.mcpack`
  - **ระบบแปลง HUD อเนกประสงค์:** รองรับอัตโนมัติทั้ง **BetterHud**, **MythicHUD** และ **HappyHUD** → `KaizerCore/hud/hud.yml` + `custom_hud.mcpack` (หลอด Vanilla 5 ตัว + หลอด Custom RPG ไม่จำกัด, หลอด 4 ทิศ, Flipbook strip, `scale:`, เงื่อนไข 6 ตัว, Hotbar 9 ช่อง, ปุ่มเปิดช่องเก็บของมือถือ, และหัวผู้เล่น 3D)
  - เพิ่มคู่มือฉบับเต็ม (EN + TH) ที่ `docs/KAIZER_CONVERTER.md`, `plugins/KaizerConverter/README.md` และ GitHub Wiki (`Plugin-KaizerConverter`) พร้อมขั้นตอนตั้งค่า Floodgate, `send-floodgate-data: true` และ `key.pem` สำหรับ Velocity

#### อัปเดตปลั๊กอินและแก้บั๊ก
- **แก้ (`KaizerCore 1.1.3` Hologram / `DebugText` ข้อความขาดท้ายบรรทัด):** เพิ่มระบบ **124-byte Per-Line Tint-Sticky Budget Optimizer** (`convertForDebugText`) กัน Bedrock ตัดข้อความท้ายบรรทัดของ Hologram ที่ไล่สี/ตัวหนาเกิน 128 bytes
- **แก้ (`KaizerCore 1.1.3` `BedrockElytraBridge`):** ยกระดับ PacketEvents priority เป็น `HIGHEST` (รันหลัง `BedrockHex`) และฝังรหัส 0-width ใน Lore ช่องอกเสมอ เพื่อไม่ให้ไอคอนปีก 3D ชื่อสี Gradient หายตอนสวมใส่
- **แก้ (`KaizerCore 1.1.3` `AddonManager` & `KaizerAddon`):** แก้ `getResource()` แบบ child-first และแตกไฟล์ทรัพยากรจาก JAR ของ Addon โดยตรง เพื่อให้ Addon โหลด `config.yml` ของตัวเองได้ถูกต้อง
- **อัปเกรด `KaizerProxy 1.0.1`:** รองรับการสตรีมไฟล์ `.mcpack` (`geyserpack:*`) และ `custom_mappings/geyser_{item,block}_mappings.json` จาก `KaizerConverter` เข้า `Geyser-Velocity` โดยตรง
- **GUI Studio (`gs_mcrender.js`):** เพิ่มการเรนเดอร์ 3D หัวมังกร (Ender Dragon Head) ในพรีวิวไอคอน
- **หน้าดาวน์โหลด GitHub Release & Discord:** แยกไฟล์ดาวน์โหลดเป็น 2 ชุดชัดเจน (**Set 1: โปรแกรมบนคอม + ปลั๊กอิน** และ **Set 2: ปลั๊กอินล้วน ไม่ง้อคอม `/kconvert`**)

---

## v1.2.2 (2026-12-12)

### English

#### Plugins
- **Update `KaizerCore-1.1.2.jar`** (`KaizerProxy-1.0.0.jar` and `KaizerExtension-1.0.3.jar` unchanged).

#### Addon System & Skript Bridge
- **KaizerCore Addon System (`plugins/KaizerCore/addons/*.jar`)**: drop-in Java addon JARs that add custom interactive logic working across both **Java (Real Mouse Dialog / Hologram)** and **Bedrock (Dynamic HUD / Forms)** with zero server restart:
  - Public API package `kz.kaizercore.api.addon`: `KaizerAddon`, `AddonDescription`, `ActionContext`, `ActionResult`, `ActionHandler`, `VarProvider`, `ItemProvider`, `TooltipProvider`, plus `MenuActionEvent`.
  - Register custom button actions (`prefix:sub:arg`), live text/placeholder providers (`{prefix_*}`), dynamic items (`prefix:arg`, Java + Bedrock), rich tooltips (`prefix:arg`), and native cross-platform text prompts (`api().openInput(...)`).
  - Thread-safe, exception-isolated `AddonRegistry` with reserved built-in prefix protection (`open`, `close`, `ah`, `sk`, `minecraft`, etc.).
  - `AddonManager` with `.runtime/` shadow-copy loading (100% Windows lock-free hot-reload) and new `/kcore addons <list|info <id>|reload [id]>` commands.
  - Starter template project included at `plugins/KaizerAddon-Example/` (`DailyRewardsAddon`, `kaizer_daily.json`, `daily_rewards.sk`) and full guide at `docs/ADDONS_AND_SKRIPT.md`.
- **Optional Skript Bridge (`softdepend: [Skript]`, zero overhead when absent)**:
  - Automatically registers **4 events** (`on kaizer menu open/click/close [of "<id>"]`, `on kaizer action ["<name>"]`), **7 effects** (`open/close/refresh kaizer menu`, `clear kaizer vars`, `set kaizer text/item/tooltip`), **6 expressions** (`kaizer var` with get/set/delete, `current kaizer menu`, `event-kaizer-menu/element/action/arg`), and **2 conditions** (`has a kaizer menu open`, `is a bedrock player`).
  - Completely isolated inside `SkriptBridge.java` — zero Skript classloading when Skript is not installed.

#### Bedrock Dynamic HUD, Tooltip Styles & GUI Studio
- **Bedrock Tooltip Style Picker (GUI Studio Export)**: added 5 built-in 9-slice tooltip designs (**Kaizer Slate**, **Amethyst**, **Emerald**, **Crimson**, **Frosted**) plus **Custom PNG** 9-slice upload (`textures/kz_bhud/tip_bg.png`) with live preview, crisp 1:1 pixel rendering (`bilinear: false`, `font_scale_factor: 1.0`), and full multi-line rich lore tooltips (with `BedrockHex` RGB support) on Bedrock.
- **Auto-hidden 9-slot hotbar & translucent backdrop**: opening a Bedrock Dynamic HUD menu now automatically hides the 9-slot hotbar (`hotbar_chooser`) and adds a smooth dark translucent backdrop (`alpha: 0.52`) behind the menu window.
- **Crisp Thai & thin-script text rendering**: thin-script glyphs (Thai, Lao, etc.) render natively at 1:1 scale on Bedrock Dynamic HUD instead of downscaling to `0.75` or rasterizing small baked labels, plus higher-resolution `4x` baked sheets.
- **GUI Studio JSON Project Import & Download**: added **`Import .json…`** directly inside the **Open GUI Project** window, **`File → Import JSON Project…`**, and **`File → Download JSON Project`**, plus direct support in desktop storage (`storage.rs`) for raw `.json` files and `_`/`-` filenames dropped into `gui_projects/`.
- **English-first built-in templates & market UI**: translated `kaizer_market`, `kaizer_shop`, and `AuctionHook` runtime labels/messages to clean English for international servers.

#### Fixes
- **Fixed: vanilla item tooltips missing and hex-gradient title letters dropping on Bedrock Dynamic HUD** (`BedrockHudMenus.formatBedrockTooltipComponent`).
- **Fixed: custom placeholders wrapped in `{key}`** (e.g. `{sk_clicks}`) previously left literal braces (`{2}`) when `setPlaceholder(p, "sk_clicks", "2")` matched bare `key` before `{key}`.
- **Fixed: custom addon item prefixes (`daily:1`, etc.)** are now treated as dynamic items in GUI Studio export (`gs_items.js`, `gs_export.js`), `JavaDialogs`, `BedrockHudMenus`, and `BedrockMenus` (and `setDynamicItem` renders even over baked sheets).
- **Fixed: blank pink BossBars lingering after player death on Bedrock**: added `PlayerDeathEvent`/`PlayerRespawnEvent` cleanup in `BedrockHudMenus` and empty-title BossBar filter (`not (#bossName = '')`) in `ui/hud_screen.json`.

### ภาษาไทย

#### ปลั๊กอินเซิร์ฟเวอร์
- **อัปเดตปลั๊กอิน `KaizerCore-1.1.2.jar`** (`KaizerProxy-1.0.0.jar` และ `KaizerExtension-1.0.3.jar` ไม่มีการเปลี่ยนแปลง)

#### ระบบ Addon และ Skript
- **ระบบ Addon ของ KaizerCore (`plugins/KaizerCore/addons/*.jar`)**: นำไฟล์ `.jar` Addon มาวางเพื่อเพิ่มระบบเกม/เชื่อมต่อปลั๊กอินอื่นเข้ากับเมนูของ KaizerCore ได้ทั้ง **Java (Real Mouse / Hologram)** และ **Bedrock (Dynamic HUD / Forms)** โดยไม่ต้องแก้โค้ด KaizerCore:
  - เพิ่ม Public API `kz.kaizercore.api.addon` (`KaizerAddon`, `ActionContext`, `ActionResult`, `ActionHandler`, `VarProvider`, `ItemProvider`, `TooltipProvider`) และ `MenuActionEvent`
  - ลงทะเบียน Action ปุ่ม (`prefix:sub:arg`), ตัวแปรสด (`{prefix_*}`), ไอเทมสด (`prefix:arg` ขึ้นทั้ง Java + Bedrock), Tooltip สด (`prefix:arg`), และกล่องรับข้อความข้ามแพลตฟอร์ม (`api().openInput(...)`)
  - ป้องกันการทับคำสั่งหลัก (`open`, `ah`, `sk`, `minecraft` ฯลฯ) แยก try/catch ไม่ให้ Addon พาเซิร์ฟล่ม และใช้ shadow copy (`.runtime/`) ทำให้ **Hot-Reload บน Windows ได้ไม่ติด File Lock**
  - คำสั่งใหม่ `/kcore addons list`, `/kcore addons info <id>`, `/kcore addons reload [id]`
  - มีโปรเจกต์ตัวอย่างครบชุดที่ `plugins/KaizerAddon-Example/` พร้อมคู่มือ EN + TH ที่ `docs/ADDONS_AND_SKRIPT.md`
- **เชื่อมต่อ Skript อัตโนมัติ (`softdepend: [Skript]` — ไม่ลง Skript = ไม่กินเครื่องเลย)**:
  - ลงทะเบียน **4 Events** (`on kaizer menu open/click/close`, `on kaizer action`), **7 Effects** (`open/close/refresh`, `set kaizer text/item/tooltip`, `clear kaizer vars`), **6 Expressions** (`kaizer var`, `current kaizer menu`, `event-kaizer-*`), และ **2 Conditions** (`has a kaizer menu open`, `is a bedrock player`)
  - แยกคลาสไว้ใน `SkriptBridge.java` 100% — ถ้าเซิร์ฟไม่ได้ลง Skript จะไม่โหลดคลาส Skript เลย

#### Bedrock Dynamic HUD, ดีไซน์ Tooltip และ GUI Studio
- **เพิ่มดีไซน์และตัวเลือกกรอบ Tooltip ฝั่ง Bedrock ใน GUI Studio (หน้า Export)**: เพิ่มกรอบ Tooltip แบบ 9-slice 5 ธีม (**Kaizer Slate**, **Amethyst**, **Emerald**, **Crimson**, **Frosted**) พร้อมพรีวิวสด หรืออัปโหลดไฟล์ PNG 9-slice ของตัวเองได้, แสดงผลคมชัดระดับ 1:1 (`bilinear: false`, `font_scale_factor: 1.0`), และรองรับ Tooltip หลายบรรทัดพร้อมสี RGB `BedrockHex` เต็มรูปแบบ
- **ซ่อน Hotbar 9 ช่องและเพิ่มพื้นหลังดำโปร่งแสงอัตโนมัติ**: ตอนเปิดเมนู Bedrock Dynamic HUD จะซ่อนแถบ Hotbar 9 ช่องและแสดงฉากหลังดำโปร่งแสง (`alpha: 0.52`) ให้หน้าต่างเมนูดูคมชัดเหมือนเกมแท้
- **แสดงฟอนต์ภาษาไทยคมชัดในหน้า UI ฝั่ง Bedrock**: ข้อความภาษาไทยเรนเดอร์ด้วยฟอนต์ native ขนาด `1.0` ไม่ถูกย่อเป็น `0.75` หรือเบลอในภาพพื้นหลัง พร้อมอัปความละเอียดแผ่นพื้นหลังเป็น `4x`
- **เพิ่มการ Import / Download ไฟล์โปรเจกต์ `.json` ใน GUI Studio**: เพิ่มปุ่ม **`Import .json…`** ในหน้า Open GUI Project, เมนู **`File → Import JSON Project…`** และ **`File → Download JSON Project`** รวมถึงแก้ให้เปิดไฟล์ `.json` ดิบที่วางตรงใน `gui_projects/` ได้ทันที
- **ปรับ Template (`kaizer_market`, `kaizer_shop`) และข้อความ Market เป็นภาษาอังกฤษ (EN)** เป็นค่าเริ่มต้นเพื่อรองรับผู้ใช้ทั่วโลก

#### แก้บั๊ก
- **แก้ Tooltip ไอเทม Vanilla ไม่ขึ้นและชื่อไอเทมสี Gradient ตัวอักษรหายบน Bedrock Dynamic HUD** (`BedrockHudMenus`)
- **แก้ตัวแปร `{key}` เหลือปีกกา `{ค่า}`** เมื่อตั้งค่าผ่าน `setPlaceholder` / Skript `set kaizer var`
- **แก้ไอเทม Addon (`daily:1` ฯลฯ) และ `setDynamicItem`** ให้แสดงผลครบทั้ง Java Dialog, Bedrock Dynamic HUD และ Bedrock Form
- **แก้แถบ BossBar สีชมพูว่างค้างหลังผู้เล่นตายบน Bedrock**: เพิ่มการเคลียร์เมนูเมื่อตาย/เกิดใหม่ใน `BedrockHudMenus` และกรอง BossBar ที่ชื่อว่างใน `ui/hud_screen.json`

---

## v1.2.1 (2026-12-12)

### English

#### Plugins
- **Update `KaizerCore-1.1.1.jar`** (`KaizerProxy-1.0.0.jar` and `KaizerExtension-1.0.3.jar` unchanged).

#### Real Mouse Menus (Java 1.21.6+) & Bedrock Dynamic HUD
- **Real mouse Java menus (Minecraft 1.21.6+ Dialog window)**: pick **Hologram** (default) or **Real mouse** per menu page in GUI Studio Properties.
  - Opens in Minecraft's native window with a real cursor and blurred background, while keeping the exact same page working on Bedrock and falling back to Hologram automatically for older Java players (< 1.21.6) or servers (`java.real-mouse: true` in `config.yml`).
  - Unsupported tools and properties on a Real mouse page are greyed out with a clear reason (Bedrock-only properties are tagged `Bedrock only`); includes **Fit to 388 wide**, 9 px click-row snapping & green click-zone overlay, toggleable **Fold** screen-scroll guide (`1080p · Auto ▾` monitor / GUI scale simulator), and **Hide the yellow warning button `[!]`** in Export.
  - Supports flattened 4× static layers (crisp English & Thai text), ON/OFF toggles, visibility conditions, live ASCII/Thai text with overflow ellipsis, multi-line tooltips, **8×8 Player Heads**, and **native Dialog Input Boxes** (text field or number slider, no chat typing needed).
  - **Inline controls** have a Pixel look like the game's own new screens, can **remember each player's choice** (and reapply on join/respawn), support `Label=value` choices (`Night=midnight`), separate On/Off switch actions, **Item picture** control, page **Starting values** (`{variables}`), and new actions `playertime:day|noon|sunset|night|midnight|reset` and `playerweather:clear|rain|reset`.
- **Bedrock Dynamic HUD menus (`bedrock.dynamic-hud: true`)**: Real mouse pages now render on Bedrock (Windows and Mobile touch) as zero-flicker, pixel-exact HUD overlays with in-place tab/page switching, true RGB hex gradients (`BedrockHex.convertForHud`), hover tooltips, auto-hidden KaizerHUD/minimap while open, and mobile touch stability (cancel-only exit, chat-close grace delay + auto-retry, zero hand-swing).

#### Templates & Live Market
- **Live Kaizer Market (`/market`) + Purchase Confirm page (`market_confirm`)**: complete zAuctionHouse v4 integration (`AuctionHook`) with live listings, search, categories, sorting, pagination, native sell dialog/form (`+ SELL`), dedicated 3D item confirmation page (`market_confirm`), and vanilla chest suppression so players stay inside Kaizer Market on both Java and Bedrock.
- **New template Kaizer Shop + Settings (`/kshop`, `/ksettings`)**: works right away with 6 categories, 120 items, amount selector, Buy and Sell with Vault money, and a Settings page (**M** → Complete Sets).
- **New Real mouse Smart Blocks** (**Product Grid**, **Settings Card**, **Sidebar / Tabs**, **Header Bar**) and a 2-page 388×243 **Real Mouse Market + Settings** template set.

#### 3D Icons & Visual Fixes
- **Full-size (`18×18` & `38×38`) Java Custom 2D/3D + Vanilla 3D Icons (`CustomIconIndex`)**: automatically builds anchored bitmap icon fonts (`kaizer_icons` for 2D/3D custom items and `kaizer_vicons` for 3D vanilla blocks/items when `KaizerVanillaIcons.mcpack` is installed) and syncs them automatically to **CraftEngine, ItemsAdder, Nexo, and Oraxen**.
- **Fixed: Bedrock Mobile vertical pink/black stripe on non-custom item tooltips** (`j2b/tooltip.rs` dedicated global-scope tooltip controls).
- **Fixed: Bedrock Creative-mode `BedrockHex` NBT corruption** on item lore/names, plus an automatic reverse decoder (`BedrockHexEngine`) that heals previously garbled item text on Java.
- **Fixed: Bedrock HUD labels starting with a digit or `-`** (e.g. `1 / 1`, `64`, `-`) being hidden by JSON UI numeric coercion, and **Java Dialog line-wrap row alignment & bare `#RRGGBB` hex colors**.
- **Fixed: a Buy or Sell price that was never filled in counted as 0**, so the item was free. It is refused now.

#### GUI Studio Redesign, UI Presets & Plugin Packs
- **Image tool is now Panel (I)**: one click adds a ready-made empty frame with style, colour, and opacity in Properties (redrawn crisp on every resize). Shape, Icon, and UI Preset are unified under **Panel / Shape / Icon / Picture** (`Shift+I` adds a picture file directly).
- **Buttons are styled like panels**: new buttons have a ready-made look with auto-generated hover/off states and auto-contrast labels (**None** = transparent).
- **Item and 3D Model merged into one tool (K)**; **Smart Block window** now has a live preview + **New Confirm Page block** (replaces Qty Stepper); changing the item in Shop Item Card updates its name automatically.
- **UI Presets (Bedrock Ore UI style)**: procedural buttons, panels, controls, and 18 pixel icons in 15+ custom colours across normal/hover/pressed/disabled and on/off states, plus **Import your own 9-slice textures** (`nineslice_size`, `base_size`). Built-in presets are GPL-3.0 code-drawn.
- **Plugin Packs & Canvas Improvements**:
  - **Import a server's whole `plugins` folder** in one click (reads ItemsAdder, Nexo, Oraxen, CraftEngine, ModelEngine, and BetterModel separately).
  - **Fixed:** Scan Path freezing the app (now runs in the background), plugin items (bows, crossbows, shields, fishing rods) showing raw texture sheets instead of rendered models, 3D plugin items drawing outside selection frames, stretched 3D models on canvas, and Properties fields overflowing.
  - **Resizing:** corners keep aspect ratio (hold Shift for free resize); sides stretch.
- **Auto-download Minecraft assets**: first-run corner card ("Download from Mojang now? ~41 MB, once") with background progress, offline retry guard, and automatic updates for new Minecraft versions.

#### MCP Server
- **MCP `gui_design_brief` (MCP server 2.2.0)**: AI asks about purpose, style, mood, colour, density, size, Java/Bedrock target, and motion before building a menu or HUD (native MCP elicitation form `2025-06-18` or single-message chat fallback; say "just build it" to skip).
- **New art kit theme `bedrock_ore`** for `art_generate_ui_kit` matching GUI Studio's UI Presets.

### ภาษาไทย

#### ปลั๊กอินเซิร์ฟเวอร์
- **อัปเดตปลั๊กอิน `KaizerCore-1.1.1.jar`** (`KaizerProxy-1.0.0.jar` และ `KaizerExtension-1.0.3.jar` ไม่มีการเปลี่ยนแปลง)

#### เมนูเมาส์จริง (Java 1.21.6+) และ Bedrock Dynamic HUD
- **เมนู Java แบบ "เมาส์จริง" (หน้าต่าง Dialog ใน Minecraft 1.21.6+)**: เลือกต่อหน้าได้ใน Properties ระหว่าง **Hologram** (ค่าเริ่มต้น) กับ **Real mouse**
  - เปิดเป็นหน้าต่างของเกมพร้อมเมาส์จริงและฉากหลังเบลอ หน้าเดียวกันใช้บน Bedrock ได้ทันที และผู้เล่น/เซิร์ฟเวอร์รุ่นเก่ากว่า 1.21.6 ตกกลับไปเป็นโฮโลแกรมอัตโนมัติ (`java.real-mouse: true` ใน `config.yml`)
  - ช่อง/เครื่องมือที่ใช้ไม่ได้ในโหมดเมาส์จริงขึ้นสีทึบพร้อมเหตุผล (ช่องเฉพาะ Bedrock ติดป้าย `Bedrock only`) มีปุ่ม **Fit to 388 wide**, เส้นแถวคลิก 9 px + กรอบเขียวพื้นที่คลิก, เส้นบอกระยะเลื่อน **Fold** + ตัวจำลองขนาดจอ/GUI Scale, และตัวเลือก **ซ่อนปุ่มเตือนสีเหลือง `[!]`** ตอน Export
  - รองรับภาพนิ่งความละเอียด 4× (ไทย/อังกฤษคมชัด), ปุ่ม Toggle ON/OFF, เงื่อนไข Visibility, ข้อความสดพร้อมตัดคำด้วย `...`, Tooltip หลายบรรทัด, **หัวผู้เล่น 8×8**, และ **ช่องป้อนค่า Input Box แบบหน้าต่างพิมพ์/สไลเดอร์ของเกมจริง**
  - **ตัวควบคุมแบบพิกเซล (Inline Controls)** จำค่าที่ผู้เล่นเลือกได้ข้ามการเข้าเกม/เกิดใหม่, สวิตช์แยก Action เปิด/ปิด, ตัวเลือกแบบ `ชื่อแสดง=ค่าจริง`, ตัวควบคุม **Item picture**, ค่าเริ่มต้น `{variables}` ต่อหน้า, และ Action ใหม่ `playertime:...` / `playerweather:...`
- **เมนู Bedrock แบบ Dynamic HUD (`bedrock.dynamic-hud: true`)**: หน้าเมนูโหมด Real mouse แสดงผลบน Bedrock (ทั้ง Windows และมือถือ) แบบไม่กระพริบ สลับแท็บ/หน้าได้ทันที รองรับสี RGB Hex ไล่เฉด (`BedrockHex.convertForHud`), Tooltip, ซ่อน HUD/Minimap อัตโนมัติตอนเปิดเมนู และปรับเสถียรภาพสำหรับมือถือ (ไม่ค้างตอนเปิด ไม่ตีลม ไม่หลุดง่าย)

#### เทมเพลตพร้อมใช้และตลาดผู้เล่นจริง
- **เทมเพลตตลาดผู้เล่นจริง Kaizer Market (`/market`) พร้อมหน้ายืนยันการซื้อ (`market_confirm`)**: เชื่อมต่อ zAuctionHouse v4 จริงครบทุกระบบ (ค้นหา แยกหมวด เรียงลำดับ แบ่งหน้า ลงขาย `+ SELL` ด้วยหน้าต่างพิมพ์/Dialog หน้ายืนยันการซื้อพร้อมไอเทม 3D และไม่เด้งกลับหน้ากล่องเดิมทั้ง Java และ Bedrock)
- **เทมเพลตใหม่ Kaizer Shop + Settings (`/kshop`, `/ksettings`)**: ใช้งานได้ทันที 6 หมวด 120 ไอเทม เลือกจำนวน ซื้อขายด้วยเงิน Vault พร้อมหน้าตั้งค่า (**M** → Complete Sets)
- **Smart Block ใหม่สำหรับโหมดเมาส์จริง** (**Product Grid**, **Settings Card**, **Sidebar / Tabs**, **Header Bar**) และเทมเพลต **Real Mouse Market + Settings** ขนาด 388×243 (2 หน้า)

#### ไอคอน 3D และการแก้บั๊ก
- **ไอคอนขนาดใหญ่ (`18×18` และ `38×38`) ฝั่ง Java สำหรับไอเทม Custom 2D/3D และ Vanilla 3D (`CustomIconIndex`)**: สร้างชีตฟอนต์ไอคอนอัตโนมัติ (รองรับทั้ง **CraftEngine, ItemsAdder, Nexo และ Oraxen**) รวมถึงรองรับแพ็กไอคอน Vanilla 3D (`KaizerVanillaIcons.mcpack`) ให้บล็อกและไอเทมขึ้นเป็น 3D เหมือนกันทั้ง Java และ Bedrock
- **แก้แถบม่วงดำแนวตั้งบน Tooltip ของ Bedrock มือถือ** (`j2b/tooltip.rs`)
- **แก้ `BedrockHex` ทำให้ชื่อ/คำอธิบายไอเทมเพี้ยนเมื่ออยู่โหมด Creative** พร้อมระบบถอดรหัสย้อนกลับอัตโนมัติให้แสดงผลปกติบน Java
- **แก้ข้อความบน Bedrock HUD ที่ขึ้นต้นด้วยตัวเลขหรือขีด `-` หายไป** (เช่น `1 / 1`, `64`, เวลาลงขาย) และแก้การจัดแถว/สี `#RRGGBB` บน Java Dialog
- **แก้ราคาซื้อหรือขายที่ไม่ได้ใส่ค่าถูกนับเป็น 0** (ของฟรี) — ตอนนี้จะปฏิเสธการซื้ออัตโนมัติ

#### GUI Studio โฉมใหม่, UI Presets และ Plugin Packs
- **เครื่องมือ Image เปลี่ยนเป็น Panel (I)**: กดครั้งเดียวได้กรอบสำเร็จรูป เลือกสไตล์/สี/ความโปร่งใสได้ ขอบคมทุกขนาด ยุบรวม Shape, Icon และ UI Preset มาที่ **Panel / Shape / Icon / Picture** (`Shift+I` เพิ่มไฟล์รูปโดยตรง)
- **ปุ่มเลือกหน้าตาได้แบบ Panel**: สร้างภาพ hover / off และปรับสีตัวหนังสือให้อัตโนมัติ (**None** = โปร่งใส)
- **รวม Item กับ 3D Model เป็นเครื่องมือเดียว (K)**, หน้าต่าง Smart Block มีพรีวิวสด + **บล็อกใหม่ Confirm Page** (แทน Qty Stepper) และเปลี่ยนชื่อตามไอเทมใน Shop Item Card อัตโนมัติ
- **UI Presets (สไตล์ Bedrock Ore UI)**: ปุ่ม แผง ตัวควบคุม และไอคอนพิกเซล 18 แบบ เลือกสีได้ 15+ สีครบทุกสถานะ + **นำเข้า 9-slice ของคุณเอง** (PNG + `.json`) โดย Preset ในตัวทั้งหมดวาดด้วยโค้ด GPL-3.0 ใช้งานฟรี
- **Plugin Packs และ Canvas**:
  - **นำเข้าทั้งโฟลเดอร์ `plugins` ในปุ่มเดียว** แยก ItemsAdder, Nexo, Oraxen, CraftEngine, ModelEngine และ BetterModel อัตโนมัติ
  - **แก้บั๊ก:** Scan Path ไม่ทำให้แอปค้าง (รันเบื้องหลัง), ไอเทมปลั๊กอิน (ธนู หน้าไม้ โล่ คันเบ็ด) แสดงผลเป็นโมเดลถูกต้อง, ไอเทม 3D ไม่ล้นกรอบเลือก, โมเดล 3D ไม่ยืดบน Canvas, ช่อง Properties ไม่ล้นแผง
  - **ปรับขนาด:** ลากมุมคงสัดส่วน (กด Shift เพื่อปรับอิสระ) ลากขอบเพื่อยืด
- **โหลด Minecraft assets อัตโนมัติ**: แจ้งเตือนมุมจอครั้งแรก (~41 MB ครั้งเดียว) โหลดเบื้องหลังไม่บล็อกการทำงาน พร้อมอัปเดตอัตโนมัติเมื่อเกมออกเวอร์ชันใหม่

#### MCP Server
- **MCP `gui_design_brief` (MCP server 2.2.0)**: AI ถามความต้องการ (สไตล์ โทนสี ขนาด เป้าหมาย Java/Bedrock อนิเมชัน) ก่อนลงมือสร้างเมนู/HUD รองรับทั้งฟอร์ม MCP (`2025-06-18`) และแบบข้อความเดียว (พิมพ์ "สร้างเลย" เพื่อข้ามได้)
- **ธีม art kit ใหม่ `bedrock_ore`** สำหรับ `art_generate_ui_kit` เข้าชุดกับ UI Presets ใน GUI Studio

## v1.2.0 (2026-12-10)

### English
- **Update `KaizerCore-1.1.0.jar` and new Velocity plugin `KaizerProxy-1.0.0.jar`** (`KaizerExtension-1.0.3.jar` unchanged).
- **Velocity / Proxy support (Geyser on the proxy):**
  - **New `KaizerProxy-1.0.0.jar` for Velocity**: place next to `Geyser-Velocity` and `KaizerExtension` on your Velocity proxy. Backend servers running `KaizerCore 1.1.0` talk to `KaizerProxy` over the `kaizer:geyser` plugin channel (`bedrock.proxy-link: true`), so custom Elytras, Display/Furniture entities, BetterModel/ModelEngine 1-entity models, and Live Sync Bedrock packs all work through Velocity just like single-server Geyser.
  - **Shared pack folder lookup (`PackDirs`)**: `KaizerCore` reads J2B manifests (`kaizer_tooltips.json`, `kaizer_elytras.json`, `kaizer_models.json`) from `plugins/KaizerCore/packs/` and `bedrock.pack-folders` in `config.yml`, and isolates all Geyser/Cumulus API calls so backend servers without `Geyser-Spigot` (or without Floodgate) never fail to start.
  - **J2B Export for Velocity / BungeeCord**: automatically includes a backend copy of the `.mcpack` under `plugins/KaizerCore/packs/` in the server bundle zip along with proxy + backend install instructions.
- **J2B → new Tooltip tab: Java font-art item tooltips on Bedrock, pixel for pixel.** Packs such as MMOItems / ItemsAdder / Nexo / Oraxen draw framed tooltip cards with wide font glyphs at the start of the item name and every lore line (plus negative-space shift glyphs). J2B now detects these art parts and their exact Java position (from `font/*.json` or ItemsAdder `font_images`, plus item lore in the plugin configs), shows Java and Bedrock side by side, and exports:
  - `ui/ui_common.json` tooltip elements (merged with the custom Elytra slot override) and one pre-baked art strip per part in `textures/kz_tt/` with the Java text shadow baked in, plus the Java tooltip background.
  - `kaizer_tooltips.json` inside the `.mcpack` for KaizerCore.
  - The art and shift glyphs are kept out of the Emoji glyph sheets and the Chest GUI candidates.
- **KaizerCore `BedrockTooltipBridge`** (`bedrock.custom-tooltips: true`, needs PacketEvents): for Bedrock players only, items are rewritten in the packets (never the real item): art and shift glyphs are removed, the Java text indent is rebuilt, and an invisible row header is put in front of the name, so the Bedrock card is built row by row exactly like Java (top, sections, middle, bottom). Creative-mode players are skipped. Every slot uses a fixed `rows + 8` controls (38 for 30 rows) so there is no extra lag as more items are added.
- **J2B converts big packs about 6x faster**: a 148 MB pack with 1,700 items went from about 220 s to about 32 s. Textures and animation frames are now saved on all CPU cores, and the Bedrock Hex RGB colour search runs on all cores and only once per app start.
- **Model texture size optimization (~10–20% smaller, with more to come)**: model textures exported by J2B previously took up a large amount of pack space. `v1.2.0` introduces an initial optimization pass that reduces model texture size by roughly **10–20%** without losing visual quality, and future versions will continue to optimize pack size further.
- **BetterModel 3.x native 1-entity Bedrock support (`BedrockModelBridge`)**: soft-reflects BetterModel 3.x alongside ModelEngine 4, rendering compiled blueprints as a single native Bedrock entity with full skeletal animations, hurt/tint flash, scale sync, and automatic base-mob hiding for Bedrock viewers.
- **Fixed: Java 26.x players kicked (`Cannot interact with self!`) on left-click in menus (`CameraHook`)**: Java 26.x clients send entity left-clicks as a separate `ATTACK` packet; `CameraHook` now filters both `INTERACT_ENTITY` and `ATTACK` on self.
- **Fixed: HUD placeholders turned into raw `%placeholder%` text after a while** until `/kcore reload`. One PlaceholderAPI expansion throwing an error once switched placeholders off for every text. Now only that placeholder stays as is for that one update, the rest are filled, and the console names the expansion that failed.
- **MiniMessage colours in placeholder values** (a LuckPerms prefix like `<gray>[Member]`, `<#55ff55>`, `<gradient:...>`, `<bold>`) now show as colours on the Bedrock HUD and in menus instead of raw tags. Hex colours use the nearest Bedrock colour.
- **Fixed: Custom Elytra & BedrockHex on Geyser 2.12+**:
  - Updated the custom Elytra chest-slot marker to colour codes (`§e§c§e§c` + 3 hex digits) so Geyser 2.12's `BedrockStyleWriter` preserves it, and added a 5 s periodic `kaizer:elytra` resend so worn wings never revert to vanilla.
  - Preserved the J2B tooltip header on hex-coloured item names, fixed white text in hex lore turning purple/italic, added a dedicated 16-tint item converter for Geyser 2.12+ item names/lore, restored native SmallCaps (`ꜰ`/`ꜱ`) on replaced `glyph_A7` sheets, and added `bedrock.hex.item-glyphs` in `config.yml`.

### ภาษาไทย
- **อัปเดตปลั๊กอิน `KaizerCore-1.1.0.jar` และเพิ่มปลั๊กอินใหม่สำหรับ Velocity `KaizerProxy-1.0.0.jar`** (`KaizerExtension-1.0.3.jar` ไม่มีการเปลี่ยนแปลง)
- **รองรับ Velocity / Proxy (กรณีรัน Geyser บน Proxy):**
  - **ใหม่ `KaizerProxy-1.0.0.jar` สำหรับ Velocity**: วางคู่กับ `Geyser-Velocity` และ `KaizerExtension` บน Velocity proxy เพื่อให้เซิร์ฟเวอร์ backend ที่ลง `KaizerCore 1.1.0` สื่อสารผ่านช่อง `kaizer:geyser` (`bedrock.proxy-link: true`) ทำให้ปีก Elytra, Display/Furniture, โมเดล BetterModel/ModelEngine 1-entity และ Live Sync Bedrock pack ทำงานผ่าน Velocity ได้เหมือนอยู่เครื่องเดียวกัน
  - **ค้นหาไฟล์ pack ร่วมกัน (`PackDirs`)**: `KaizerCore` อ่าน manifest ของ J2B (`kaizer_tooltips.json`, `kaizer_elytras.json`, `kaizer_models.json`) จาก `plugins/KaizerCore/packs/` และ `bedrock.pack-folders` ใน `config.yml` พร้อมแยกการเรียก Geyser/Cumulus API ออกจากกัน ทำให้ backend ที่ไม่มี `Geyser-Spigot` (หรือไม่มี Floodgate) เปิดเซิร์ฟเวอร์ได้ปกติไม่ติด `NoClassDefFoundError`
  - **J2B Export สำหรับ Velocity / BungeeCord**: ใส่สำเนา `.mcpack` ลงใน `plugins/KaizerCore/packs/` ของ zip bundle ให้อัตโนมัติพร้อมคู่มือติดตั้งฝั่ง proxy + backend
- **J2B → แท็บใหม่ Tooltip: tooltip ไอเทมแบบวาดด้วยฟอนต์ของ Java แสดงบน Bedrock ได้ตรงทุกพิกเซล** pack อย่าง MMOItems / ItemsAdder / Nexo / Oraxen วาดการ์ด tooltip ด้วย glyph ฟอนต์กว้าง ๆ ไว้หน้าชื่อไอเทมและทุกบรรทัด lore (บวก glyph ขยับระยะติดลบ) ตอนนี้ J2B ตรวจหาชิ้นส่วนพวกนี้และตำแหน่งที่ Java วาดจริงให้เอง แสดง Java กับ Bedrock เทียบกันในแท็บ ปรับระยะ/offset ได้ แล้ว export:
  - element tooltip ใน `ui/ui_common.json` (รวมกับ override ช่อง Elytra ไฟล์เดียว) และภาพแถบของแต่ละชิ้นใน `textures/kz_tt/` ที่อบเงาตัวอักษรแบบ Java ไว้แล้ว พร้อมพื้นหลัง tooltip แบบ Java
  - `kaizer_tooltips.json` ใน `.mcpack` ให้ KaizerCore อ่าน และกัน glyph ภาพ/ขยับระยะไม่ให้ปนเข้า Emoji หรือ Chest GUI
- **KaizerCore `BedrockTooltipBridge`** (`bedrock.custom-tooltips: true` ต้องมี PacketEvents): เฉพาะผู้เล่น Bedrock ไอเทมจะถูกแก้ในแพ็กเก็ต (ไม่แตะไอเทมจริง) โดยเอา glyph ภาพและ glyph ขยับระยะออก สร้างระยะย่อหน้าแบบ Java ใหม่ และใส่หัวข้อมูลแถวที่มองไม่เห็นไว้หน้าชื่อ การ์ดบน Bedrock จึงต่อทีละแถวเหมือน Java เป๊ะ (ข้ามโหมด Creative และใช้จำนวน control คงที่ `rows + 8` ตัวต่อช่อง ไม่แลคเพิ่มตามจำนวนไอเทม)
- **J2B แปลง pack ใหญ่เร็วขึ้นประมาณ 6 เท่า**: pack ขนาด 148 MB ที่มี 1,700 ไอเทม จากประมาณ 220 วินาที เหลือประมาณ 32 วินาที เพราะบันทึก texture/เฟรมแอนิเมชันและคำนวณสี Bedrock Hex RGB ด้วย CPU ทุก core พร้อม cache การหาสีไว้ครั้งเดียวต่อการเปิดแอป
- **ปรับแต่งลดขนาด Texture ของโมเดลลงประมาณ 10–20% (เริ่มเฟสแรก)**: ก่อนหน้านี้ไฟล์ texture ของโมเดลต่างๆ จาก J2B กินพื้นที่ใน pack ค่อนข้างมาก ในเวอร์ชัน `1.2.0` ได้เริ่มปรับแต่งเพื่อลดขนาดลงแล้วประมาณ **10–20%** โดยยังคงคุณภาพภาพเท่าเดิม และในเวอร์ชันถัดๆ ไปจะมีการ Optimize เพื่อลดขนาดลงอีก
- **รองรับ BetterModel 3.x แบบ 1-entity บน Bedrock (`BedrockModelBridge`)**: เชื่อมต่อ BetterModel 3.x ควบคู่กับ ModelEngine 4 แสดงโมเดลเป็น 1 entity บน Bedrock พร้อมแอนิเมชันเต็มรูปแบบ, แฟลชแดงตอนโดนตี/tint, scale และซ่อนตัวม็อบต้นทางให้ผู้เล่น Bedrock อัตโนมัติ
- **แก้แล้ว: ผู้เล่น Java 26.x คลิกซ้ายในเมนูแล้วโดนเตะ (`Cannot interact with self!`)**: client 26.x ส่งการคลิกซ้ายใส่ entity แยกเป็นแพ็กเก็ต `ATTACK` ตอนนี้ `CameraHook` ดักทั้ง `INTERACT_ENTITY` และ `ATTACK` ที่ยิงใส่ตัวเองแล้ว
- **แก้แล้ว: placeholder ใน HUD กลายเป็นข้อความ `%placeholder%` ดิบหลังเปิดไปสักพัก** จนกว่าจะ `/kcore reload` ตอนนี้ถ้า expansion ของ PlaceholderAPI ตัวไหน error จะค้างแค่ตัวนั้นในรอบนั้น ตัวอื่นแสดงปกติ และ console จะบอกชื่อ placeholder ที่มีปัญหา
- **สี MiniMessage ในค่า placeholder** (เช่น prefix ของ LuckPerms แบบ `<gray>[Member]`, `<#55ff55>`, `<gradient:...>`, `<bold>`) แสดงเป็นสีบน HUD และเมนูของ Bedrock แล้ว ไม่โชว์เป็นแท็กดิบ
- **แก้บัค Custom Elytra และ BedrockHex บน Geyser 2.12+**:
  - เปลี่ยน marker ช่องเสื้อ Elytra เป็นโค้ดสี (`§e§c§e§c` + เลขฐานสิบหก 3 หลัก) เพื่อไม่ให้ `BedrockStyleWriter` ของ Geyser 2.12 ตัดทิ้ง และส่งค่า `kaizer:elytra` ซ้ำทุก 5 วินาทีกันปีกหลุดกลับเป็น vanilla
  - เก็บหัวแถว tooltip ไว้หน้าชื่อไอเทมที่มีสี hex ไม่ให้ถูกกลืน, แก้ข้อความสีขาวใน lore กลายเป็นสีม่วงเอียง, แยกตัวแปลงสี 16 สีเฉพาะชื่อ/lore ไอเทมให้เข้ากับ Geyser 2.12+, วาดอักษร SmallCaps (`ꜰ`/`ꜱ`) คืนบนหน้า `glyph_A7` และเพิ่มตัวเลือก `bedrock.hex.item-glyphs` ใน `config.yml`

## v1.1.9 (2026-12-08)

### English
- **HUD + GUI + DLG Bedrock packs work together on one server**: GUI Studio and Dialogue Studio now write the same shared form router in `ui/server_form.json` (`src-tauri/src/kz_form_router.json`; branches `kz_gui_forms` / `kz_dlg_forms`, stubs that never hide the real branch). Before, each replaced `main_screen_content`, so only the top pack's forms were styled. **Re-export both the GUI and DLG packs** made with v1.1.8 or older. The GUI validator and tests check that both copies stay identical; DLG's `hud_screen.json` is checked to touch only the actionbar (never the HUD pack's elements).
- **Several GUI sets and several dialogues on one server (KaizerCore 1.0.9)**:
  - **GUI Studio tabs**: the **+** in the tab bar opens a new GUI set (its own menus, namespace and Bedrock form slot). Open tabs come back on the next start.
  - **Export window**: "All open tabs together" makes one zip with ONE Bedrock pack for every set; "Only this tab" makes its own pack.
  - **16 Bedrock form slots** (`kz_gui_forms`, `kz_gui_forms_1` … `_15`) in the shared router. Every GUI set fills only its own slot, so GUI packs installed side by side keep their look. The slot is picked in Export and saved with the project.
  - **KaizerCore**: every GUI set has its own folder `gui/<namespace>/` with its own `studio.yml` (font, cursor, camera, sounds) and `menus/`, so a second set no longer overwrites the first one's settings. The old `gui/studio.yml` + `gui/menus/` are still read.
    - `/kcore open <id>`, or `<namespace>:<id>` when two sets share an id. `open:` / back / next / prev look in the same set first. `/kcore list` shows each set on its own line.
    - Live Sync publishes into the set's folder and moves an older export of the same namespace to the backup.
  - **Dialogue Studio tabs** work the same way: **+** opens a new dialogue, and the Export window offers all open tabs together or only this tab.
  - **Dialogues with their own PNGs** get their own Bedrock picture slot (32 in all) and their own Java font `<ns>:skin_<id>`. Before, they replaced the theme's pictures, so two dialogues overwrote each other. This also fixes an uploaded NPC avatar never showing on Bedrock.
  - **Re-export** GUI and DLG packs, and update KaizerCore to 1.0.9.
- **Dialogue Studio saves like other programs**:
  - **File → Save (Ctrl+S)** and **Save As (Ctrl+Shift+S)**, plus a Save button.
  - An unsaved mark (●) on the title and the tab, and the save state in the status bar.
  - Closing a tab, the window or switching workspace with unsaved dialogues asks **Save / Don't Save / Cancel**.
  - **File → Auto Save** saves every change by itself. It is **off by default**.
- **File → Auto Save in HUD and GUI Studio too** (off by default, remembered per studio). When on, a project that is already saved is saved again about 1 s after each change; a new project still waits for Save, which asks for its name.
- **Fixed: Dialogue Studio never saved in the desktop app** — the backend project store (dlg_projects/) was never registered in the app, so every save silently failed (only the browser preview worked). The first Save of a new dialogue now asks for its id (like GUI Studio's Save As), and save errors stay visible in red in the status bar instead of disappearing silently.

### ภาษาไทย
- **pack Bedrock ของ HUD + GUI + DLG ใช้บนเซิร์ฟเดียวกันได้แล้ว**: GUI Studio และ Dialogue Studio เขียนตัวจัดเส้นทางฟอร์มร่วมชุดเดียวกันใน `ui/server_form.json` (`src-tauri/src/kz_form_router.json`; branch `kz_gui_forms` / `kz_dlg_forms` และ stub ที่ไม่ลบของจริง) ก่อนหน้านี้ต่างคนต่างแทน `main_screen_content` เลยมีแค่ pack บนสุดที่หน้าตาถูก **ต้อง export pack ของ GUI และ DLG ใหม่ทั้งคู่** ถ้าทำจาก v1.1.8 หรือเก่ากว่า มี validator และ test คอยเช็คว่าสองฝั่งตรงกัน และ `hud_screen.json` ของ DLG แตะแค่ actionbar ไม่ยุ่งกับของ HUD
- **ลง GUI หลายชุดและ DLG หลายบทบนเซิร์ฟเดียวกันได้ (KaizerCore 1.0.9)**:
  - **แท็บใน GUI Studio**: กด **+** ที่แถบแท็บเพื่อเพิ่มชุด GUI ใหม่ แต่ละแท็บมีเมนู namespace และ slot ฟอร์ม Bedrock ของตัวเอง เปิดโปรแกรมรอบหน้าแท็บเดิมจะกลับมาเอง
  - **หน้า Export**: เลือก "ทุกแท็บที่เปิดอยู่รวมกัน" ได้ zip เดียวและ pack Bedrock ไฟล์เดียวรวมทุกชุด หรือเลือก "เฉพาะแท็บนี้" ได้ pack แยก
  - **slot ฟอร์ม Bedrock 16 ช่อง** (`kz_gui_forms`, `kz_gui_forms_1` … `_15`) ในตัวจัดเส้นทางร่วม แต่ละชุดใส่แค่ช่องของตัวเอง ลง pack GUI หลายไฟล์พร้อมกันหน้าตาก็ไม่หาย เลือก slot ได้ในหน้า Export และบันทึกไว้กับโปรเจกต์
  - **KaizerCore**: แต่ละชุดมีโฟลเดอร์ `gui/<namespace>/` ของตัวเอง มี `studio.yml` (font, cursor, กล้อง, เสียง) และ `menus/` แยกกัน ชุดที่สองจึงไม่ทับการตั้งค่าของชุดแรกอีก ส่วน `gui/studio.yml` + `gui/menus/` แบบเก่ายังอ่านได้
    - `/kcore open <id>` ใช้ได้เหมือนเดิม ถ้าชื่อซ้ำกันให้ใช้ `<namespace>:<id>` ปุ่ม `open:` / back / next / prev หาในชุดเดียวกันก่อน และ `/kcore list` แสดงทีละชุด
    - Live Sync publish ลงโฟลเดอร์ของชุดนั้น และย้ายไฟล์ export เก่าที่ namespace เดียวกันไปไว้ใน backup
  - **แท็บใน Dialogue Studio** ใช้แบบเดียวกัน: กด **+** เพื่อเพิ่มบทสนทนาใหม่ หน้า Export เลือกได้ว่ารวมทุกแท็บหรือเฉพาะแท็บนี้
  - **บทสนทนาที่ใช้ PNG ของตัวเอง** ได้ slot รูป Bedrock ของตัวเอง (มี 32 ช่อง) และ font Java ของตัวเอง `<ns>:skin_<id>` ก่อนหน้านี้รูปพวกนี้ไปแทนรูปของธีม สองบทเลยทับกัน แก้พร้อมกันไปด้วยว่ารูป NPC ที่อัปโหลดเองไม่ขึ้นบน Bedrock
  - **ต้อง export** pack GUI และ DLG ใหม่ และอัปเดต KaizerCore เป็น 1.0.9
- **Dialogue Studio บันทึกแบบโปรแกรมทั่วไป**:
  - **File → Save (Ctrl+S)** และ **Save As (Ctrl+Shift+S)** มีปุ่ม Save บนแถบด้วย
  - มีจุด ● บอกว่ายังไม่บันทึกที่ชื่อเรื่องและที่แท็บ และแถบสถานะด้านล่างบอกสถานะการบันทึก
  - ถ้ายังไม่บันทึกแล้วปิดแท็บ ปิดหน้าต่าง หรือสลับ workspace จะถาม **Save / Don't Save / Cancel**
  - **File → Auto Save** บันทึกทุกการแก้ให้อัตโนมัติ **ค่าเริ่มต้นปิด**
- **HUD และ GUI Studio ก็มี File → Auto Save แล้ว** (ค่าเริ่มต้นปิด แต่ละ studio จำค่าแยกกัน) ถ้าเปิดไว้ โปรเจกต์ที่เคยบันทึกแล้วจะบันทึกเองประมาณ 1 วินาทีหลังแก้ ส่วนโปรเจกต์ใหม่ยังต้องกด Save ครั้งแรกเพื่อตั้งชื่อก่อน
- **แก้บั๊ก: Dialogue Studio เซฟในแอปไม่ได้เลย** — ตัวเก็บโปรเจกต์ฝั่ง backend (dlg_projects/) ไม่เคยถูกลงทะเบียนในแอป การเซฟทุกครั้งจึงพังเงียบ ๆ (เฉพาะ preview ในเบราว์เซอร์เท่านั้นที่เซฟได้) ตอนนี้การ Save ครั้งแรกของบทสนทนาใหม่จะถาม id ก่อน (เหมือน Save As ของ GUI Studio) และถ้าเซฟพลาดจะแสดงสีแดงค้างไว้ในแถบสถานะ ไม่หายไปเงียบ ๆ อีก

## v1.1.8 (2026-12-08)

### English
- Update **`KaizerCore-1.0.8.jar`** and **`KaizerExtension-1.0.3.jar`** to match `KaizerHUD Studio 1.1.8`
- **New: Dialogue Studio (DLG workspace) — RPG NPC dialogues for Java + Bedrock**:
  - Same layout as HUD / GUI / J2B (`shell.css`): pages list, canvas, Page / Style inspector, Template Gallery (Royal Kingdom, Warm Parchment), custom PNG overrides, LuxDialogues `.yml` importer.
  - **Page Flow view**: every page as a card with arrows; drag a choice port onto a page to link it, drop on empty space to create a linked page, click a line + Delete to unlink, Auto Layout. Renaming a Page ID keeps every link; the page list flags the start page, broken links and unlinked pages.
  - **WYSIWYG colored text**: fields show colors instead of codes; select text → color swatches, hex picker, gradient, bold / italic (floating bubble too); pasted `&#RRGGBB`, `<#RRGGBB>`, `&x&R&R…` (Birdflop) codes turn into colors; `</>` shows raw codes. Click any text in the preview to edit it in place.
  - One **▶ Play** button (Canvas): play the dialogue like a player (typewriter, clickable choices, click to continue).
  - Preview wraps text exactly like the game (186 px, Minecraft font widths, 4 lines per box); long pages show "Part 1/2".
  - **Export window** like GUI Studio: summary, file list, Geyser server (shared with HUD / GUI), Java pack target **ItemsAdder / Nexo / Oraxen / CraftEngine / Zip only**, and problems to fix first (missing / duplicate page IDs, broken links, unlinked pages).
- **KaizerCore 1.0.8 dialogue runtime (`/kcore dlg start|stop|list|reload`)**:
  - Java ActionBar bitmap HUD (hotbar scroll / click / sneak) + Bedrock Hybrid typewriter HUD + bottom Choice Form, PAPI conditions, branching, actions, sounds, movement lock.
  - **Hex colors** in text, speaker and choices (`DialogueText`): real RGB on Java; Bedrock uses BedrockHex (nearest legacy color if BedrockHex is off). `Tom & Jerry` no longer loses a character.
  - **Long text splits into 4-line parts automatically** (after placeholders are filled in); players click to continue; choices / the Bedrock form only come with the last part, so the form never shows "…". Words wider than a line break between characters.
- **KaizerCore no longer builds its own minimap pack** (`plugins/KaizerCore/bedrock/KaizerCore_map.mcpack`, `minimap.own-pack` removed): the map comes from HUD Studio's Minimap element and GUI Studio's Map element; `minimap.enabled` keeps it ready for them. The old file and empty `bedrock/` folder are removed on start.
- **Display / Hologram Bridge** (`TEXT_DISPLAY`, `ITEM_DISPLAY`, `BLOCK_DISPLAY` for Bedrock, KaizerExtension 1.0.3 `DisplayEntityRegistrar`), SmallCaps fix and 70-base 128×128 BedrockHex sheets; font-based Bedrock underline / strikethrough workaround removed.
- **J2B**: `.mcmeta` 2D animated items with `interpolate` blending (texture_meshes attachables).
- Removed the legacy KaizerMultiBar and KaizerUI plugins (KaizerCore + KaizerExtension only).
- Fixed: the window X / Alt+F4 did nothing on DLG and J2B after switching from HUD or GUI.

### ภาษาไทย
- อัปเดต **`KaizerCore-1.0.8.jar`** และ **`KaizerExtension-1.0.3.jar`** ให้ตรงกับ **KaizerHUD Studio 1.1.8**
- **ใหม่: Dialogue Studio (DLG) — บทสนทนา NPC แบบ RPG ทั้ง Java และ Bedrock**:
  - หน้าตาเดียวกับ HUD / GUI / J2B: รายการหน้า, Canvas, แท็บ Page / Style, Template Gallery (Royal Kingdom, Warm Parchment), เปลี่ยน PNG เองได้, นำเข้า LuxDialogues `.yml`
  - **มุมมอง Flow**: ทุกหน้าเป็นการ์ดพร้อมลูกศร ลากจุด ● ไปวางบนหน้าเพื่อ link, ปล่อยที่ว่างเพื่อสร้างหน้าใหม่, คลิกเส้นแล้วกด Delete เพื่อลบ link, Auto Layout; เปลี่ยน Page ID แล้ว link ไม่พัง; รายการหน้ามีป้าย Start, link เสีย และหน้าที่ไม่มีใคร link มา
  - **แก้ข้อความแบบเห็นสีจริง**: เลือกข้อความแล้วกดสี / hex / ไล่สี / ตัวหนา / ตัวเอียง (มีแถบลอยเหนือข้อความด้วย); paste โค้ด `&#RRGGBB`, `<#RRGGBB>`, `&x&R&R…` (Birdflop) แล้วกลายเป็นสีทันที; ปุ่ม `</>` ดูโค้ดดิบ; คลิกข้อความใน preview เพื่อแก้ตรงนั้นได้เลย
  - ปุ่ม **▶ Play** ปุ่มเดียว: เล่นแบบผู้เล่นจริง (พิมพ์ทีละตัว, คลิก choice, คลิกเพื่อไปต่อ)
  - Preview ตัดบรรทัดตรงกับในเกม (186 px, ความกว้างตัวอักษร Minecraft, 4 บรรทัดต่อกล่อง); หน้าที่ยาวขึ้น "Part 1/2"
  - **หน้าต่าง Export** แบบ GUI Studio: สรุป, รายการไฟล์, Geyser server (ใช้ร่วมกับ HUD / GUI), เลือก Java pack เป็น **ItemsAdder / Nexo / Oraxen / CraftEngine / Zip only** และแจ้งปัญหาที่ต้องแก้ก่อน (Page ID หาย / ซ้ำ, link เสีย, หน้าที่ไม่มีใคร link มา)
- **ระบบบทสนทนาใน KaizerCore 1.0.8 (`/kcore dlg start|stop|list|reload`)**:
  - Java: กล่องบน ActionBar (เลื่อน hotbar / คลิก / ย่อตัว); Bedrock: กล่องพิมพ์ทีละตัว + หน้าต่างเลือก choice ด้านล่าง, เงื่อนไข PAPI, แตกเส้นทาง, action, เสียง, ล็อกการเดิน
  - **สี Hex** ในข้อความ ชื่อ NPC และ choice: Java เป็น RGB จริง; Bedrock ผ่าน BedrockHex (ถ้าปิด BedrockHex จะปัดเป็นสีใกล้สุด); แก้ `Tom & Jerry` ตัวอักษรหาย
  - **ข้อความยาวแบ่งเป็นส่วนละ 4 บรรทัดอัตโนมัติ** (หลังแทน placeholder แล้ว) ผู้เล่นคลิกเพื่อไปต่อ choice / หน้าต่าง Bedrock ขึ้นเฉพาะส่วนสุดท้าย เลยไม่ขึ้น "…" อีก; คำที่ยาวเกินบรรทัดตัดกลางคำ
- **KaizerCore ไม่สร้าง pack มินิแมพเองแล้ว** (`plugins/KaizerCore/bedrock/KaizerCore_map.mcpack`, ตัด `minimap.own-pack`): แผนที่มาจาก Minimap element ของ HUD Studio และ Map element ของ GUI Studio; `minimap.enabled` เปิดไว้รอใช้งาน; ไฟล์เก่าและโฟลเดอร์ `bedrock/` ที่ว่างจะถูกลบตอนเปิดเซิร์ฟ
- **Display / Hologram Bridge** (`TEXT_DISPLAY`, `ITEM_DISPLAY`, `BLOCK_DISPLAY` บน Bedrock, KaizerExtension 1.0.3 `DisplayEntityRegistrar`), แก้ SmallCaps และชีท BedrockHex 70 สีหลัก 128×128; ตัดวิธีขีดเส้นใต้ / ขีดฆ่าแบบใช้ฟอนต์บน Bedrock ออก
- **J2B**: ไอเทม 2D อนิเมชัน `.mcmeta` พร้อม `interpolate`
- ลบปลั๊กอินเก่า KaizerMultiBar และ KaizerUI (เหลือ KaizerCore + KaizerExtension)
- แก้: กด X / Alt+F4 ไม่ปิดหน้าต่างในหน้า DLG และ J2B หลังสลับมาจาก HUD หรือ GUI

## v1.1.7 (2026-12-06)

### English
- Update **`KaizerCore-1.0.7.jar`** and **`KaizerExtension-1.0.2.jar`** to match `KaizerHUD Studio 1.1.7`
- **Custom Elytra System (2D Static, 2D Animated & 3D Animated Chest Gliders + Custom Chest-Slot Icon UI)**:
  - **J2B Elytra Pipeline (`attachable.rs`, `geometry.rs`, `model.rs`, `parsers.rs`, `mod.rs`)**: detects custom chest gliders (`is_chest_glider` / `minecraft:elytra` & `equippable` gliders), compiles 2D static, 2D animated (`mcmeta` flipbook), and full 3D animated wing geometries attached directly to `minecraft:player` with zero vanilla gray Elytra overlap, emits `kaizer_elytras.json` + Bedrock chest-slot JSON UI override so custom Elytra icons appear correctly inside the equipped chest armor slot.
  - **KaizerExtension 1.0.2 (`ElytraPropertyRegistrar`) + KaizerCore 1.0.7 (`BedrockElytraBridge`)**: registers `kaizer:elytra` on `minecraft:player` via official Geyser 2.12+ APIs and syncs each player's equipped custom Elytra across F5, inventory preview, and other players while keeping 100% native Bedrock gliding physics.
- **Pure-RP 2D Custom Spear Animations (Zero Extension Required)**:
  - **J2B Spear Pipeline (`attachable.rs`, `mappings.rs`, `mod.rs`)**: generates pure resource-pack Bedrock 2D custom spear attachables, animations, and conditional `player.animation_controllers.json` (`has_2d_spears`) supporting full hold pose, left-click jab/stab, and right-click hold spin/charge/sway/lower/raise-back.
  - Emits Geyser V2 `minecraft:consumable` (`consume_seconds: 1000.0`, `animation: "none"`) + `minecraft:use_effects` (`speed_multiplier: 1.0`) alongside `minecraft:kinetic_weapon` so Bedrock right-click charge & sprint-jousting trigger natively on Geyser 2.12+ with zero eating animation/sound and no extension needed.
- **CraftEngine Furniture `ITEM_DISPLAY` Compatibility, 3D Spinning `type: item` Furniture & Inverted-Outline Shell Filter**:
  - **KaizerCore 1.0.7 (`BedrockDisplayBridge`)**: preserves base `ITEM_DISPLAY` `SPAWN_ENTITY`, unspawned movement packets, and unspawned `DESTROY_ENTITIES` IDs when CraftEngine is installed (preventing `pe-encoder` from blocking CraftEngine's `FurniturePacketHandler`), so CraftEngine furniture (`bench`, `wooden_chair`, `safe`, `showcase`, `globe_base`, etc.) spawns and breaks cleanly on Bedrock.
  - Automatically promotes CraftEngine `type: item` furniture elements (`EntityTypes.ITEM` riding an `ITEM_DISPLAY`, e.g., `default:globe_earth`) into 3D spinning & bobbing `kaizer:item_display` proxies instead of flat 2D Bedrock dropped sprites, and adds toggleable `bedrock.display-debug` (default `false`).
  - **J2B Geometry (`geometry.rs`)**: automatically filters negative-volume inverted backface-outline cubes (`dx * dy * dz < -1e-6`) when positive geometry exists, preventing opaque Blockbench outline shells from covering inner 3D models on Bedrock.

### ภาษาไทย
- อัปเดต **`KaizerCore-1.0.7.jar`** และ **`KaizerExtension-1.0.2.jar`** ให้ตรงกับ **KaizerHUD Studio 1.1.7**
- **ระบบ Custom Elytra ครบวงจร (2D นิ่ง, 2D อนิเมชัน, 3D อนิเมชัน + ไอคอนช่องเสื้อเกราะ)**:
  - **J2B Elytra Pipeline (`attachable.rs`, `geometry.rs`, `model.rs`, `parsers.rs`, `mod.rs`)**: ตรวจจับ Elytra / Chest Glider อัตโนมัติ รองรับทั้งปีก 2D นิ่ง, 2D อนิเมชัน (`mcmeta`), และปีก 3D เต็มรูปแบบบน `minecraft:player` แบบไม่ซ้อนกับปีกสีเทา Vanilla พร้อมส่งออก `kaizer_elytras.json` และ JSON UI ช่องอกให้แสดงไอคอนปีกคัสตอมในช่องสวมใส่ถูกต้อง
  - **KaizerExtension 1.0.2 (`ElytraPropertyRegistrar`) + KaizerCore 1.0.7 (`BedrockElytraBridge`)**: ลงทะเบียน `kaizer:elytra` บนผู้เล่นผ่าน Geyser 2.12+ API แท้ และซิงก์ปีกให้เห็นครบทั้งมุมมอง F5, หน้ากระเป๋า และผู้เล่นคนอื่น โดยยังคงการร่อนแบบ Native Bedrock 100%
- **แอนิเมชันหอก 2D Custom แบบ Pure-RP (ไม่ต้องใช้ Extension)**:
  - **J2B Spear Pipeline (`attachable.rs`, `mappings.rs`, `mod.rs`)**: สร้างไฟล์หอก 2D คัสตอมฝั่ง Bedrock ครบทั้งท่าถือ, คลิกซ้ายแทง, และคลิกขวาค้างหมุน/ชาร์จ/แทงค้าง พร้อมเงื่อนไข `has_2d_spears` ใน `player.animation_controllers.json` ไม่รบกวนแพ็กที่ไม่มีหอก
  - เพิ่ม Geyser V2 `components` (`minecraft:consumable` แบบ `animation: "none"` + `minecraft:use_effects` `speed_multiplier: 1.0`) เพื่อให้คลิกขวาชาร์จและพุ่งแทงทำงานได้จริงบน Geyser 2.12+ โดยไม่มีท่ากิน/เสียงกิน และไม่ต้องลง Extension เพิ่ม
- **แก้เฟอร์นิเจอร์ CraftEngine `ITEM_DISPLAY` หาย + เฟอร์นิเจอร์ `type: item` หมุน 3D + กรองเปลือก Outline กลับด้าน**:
  - **KaizerCore 1.0.7 (`BedrockDisplayBridge`)**: เลิกตัดแพ็กเก็ต `SPAWN_ENTITY` / เคลื่อนที่ / `DESTROY_ENTITIES` ของ `ITEM_DISPLAY` ที่ยังไม่สปอนเมื่อมี CraftEngine ทำให้ `FurniturePacketHandler` ของ CraftEngine สร้างและทุบเฟอร์นิเจอร์ (`bench`, `wooden_chair`, `safe`, `showcase`, `globe_base` ฯลฯ) บน Bedrock ได้ครบทุกชิ้น พร้อมเพิ่มตัวเลือก `bedrock.display-debug: false`
  - ยกระดับชิ้นส่วนเฟอร์นิเจอร์แบบ `type: item` (`EntityTypes.ITEM` ที่ขี่อยู่บน `ITEM_DISPLAY` เช่นลูกโลก `default:globe_earth`) ให้แสดงเป็นโมเดล **3D หมุนและลอยขึ้นลง** ผ่าน `kaizer:item_display` แทนภาพ 2D แบนของ Bedrock
  - **J2B Geometry (`geometry.rs`)**: กรองกล่องเส้นขอบแบบกลับด้าน (negative-volume inverted backface-outline cubes `dx * dy * dz < -1e-6`) ออกอัตโนมัติเมื่อโมเดลมีกล่องปกติอยู่ เพื่อไม่ให้เปลือก outline ทึบคลุมโมเดล 3D ด้านในบน Bedrock

## v1.1.6 (2026-12-06)

### English
- Update **`KaizerCore-1.0.6.jar`** and **`KaizerExtension-1.0.1.jar`** to match `KaizerHUD Studio 1.1.6`
- **Native 1-Entity-Per-Model ModelEngine 4 Pipeline (Zero Bone-Entity Lag + Native Hurt Red Flash)**:
  - **J2B `.bbmodel` Native Compiler (`bbmodel.rs`)**: compiles ModelEngine 4 `.bbmodel` blueprints directly into single native Bedrock `kaizer_meg:<model_id>` custom entities (1 stitched atlas texture, full hierarchical geometry, all bone animations with automatic Blockbench `< 5.0` vs `>= 5.0` keyframe sign handling, Catmull-Rom spline baking to linear keyframes, `step` keyframes, `override+once -> hold_on_last_frame`, entity-relative `look_at_target` head tracking, `part_visibility` bitmasks, and RenderDragon `overlay_color` red hurt flash via `kaizer:tint`). Shortens all internal pack paths via deterministic 8-char FNV-1a hashes (`<= 41` chars, preventing Bedrock's 80-char drop limit on long VFX model names), auto-selects `entity_alphablend` for translucent-only VFX models, and excludes utility bone cubes (`hitbox`/`shadow`/`mount`).
  - **KaizerExtension 1.0.1 (`ModelEntityRegistrar` + `DisplayEntityRegistrar`)**: scans `kaizer_models.json` from Geyser packs, registers all `kaizer_meg:*` custom entities & 24-bit bitmask properties (`kaizer:a*`, `kaizer:b*`, `kaizer:tint`) using official Geyser 2.12+ APIs (zero `GeyserUtils` required, auto-yields if `GeyserModelEngine` is installed), and adds `kaizer:tint` to `kaizer:item_display`.
  - **KaizerCore 1.0.6 (`BedrockModelBridge` + Optimized `BedrockDisplayBridge`)**: soft-reflects ModelEngine 4 API to render each mob/VFX as **1 single Bedrock entity** instead of 40–50 per-bone `ITEM_DISPLAY` entities, mirrors ModelEngine's animation priority / `IStateMachineHandler` layers & anti-stacking rules (`LERPOUT` filtering + bone/channel override hiding), syncs live hurt red flash (`ActiveModel.isMarkedHurt()`), head look, scale, and `partvis` bone visibility. Also optimizes `BedrockDisplayBridge` with duplicate Java packet cancellation, per-property delta dirty-checking, `ItemVisualKey` caching (fixing PacketEvents 2.14 `ItemCustomModelData` cast on Paper 26.2), and adaptive distance LOD.
- **J2B Lossless Pack Size Optimization (~85% Smaller Unpacked Packs)**:
  - Upgraded `encode_rgba_png` (`atlas.rs`) to `CompressionType::Default` + `FilterType::Adaptive` + `Rgb8` for opaque images + transparent RGB zeroing, removed `.next_power_of_two()` empty canvas padding in stitched atlases (50–85% less mobile GPU VRAM), added content-hash deduplication for repeated animation frames, and switched heavy Bedrock geometry/animation/attachable/controller JSON outputs to compact serialization (`kaizerj2b` unpacked size reduced from ~110 MB to ~16.4 MB with zero quality loss).

### ภาษาไทย
- อัปเดต **`KaizerCore-1.0.6.jar`** และ **`KaizerExtension-1.0.1.jar`** ให้ตรงกับ **KaizerHUD Studio 1.1.6**
- **ระบบ ModelEngine 4 แบบ Native 1-Entity ต่อตัว (ลดอาการแลค 30–45 เท่า + ตีตัวแดงได้จริง)**:
  - **J2B `.bbmodel` Compiler (`bbmodel.rs`)**: คอมไพล์ไฟล์ `.bbmodel` เป็น Custom Entity ฝั่ง Bedrock (`kaizer_meg:<model_id>`) แบบ **1 entity ต่อ 1 โมเดล** รวมเท็กซ์เจอร์เป็น atlas เดียว พร้อมแอนิเมชันครบทุกกระดูก (รองรับเครื่องหมาย keyframe ทั้ง Blockbench `< 5.0` และ `>= 5.0`, bake `catmullrom` เป็น linear โค้งเนียนตรง Java, รองรับ `step`, หันหัว `look_at_target` แบบ `relative_to: entity`, ซ่อน/แสดงชิ้นส่วน `partvis`, และเอฟเฟกต์ **ตีตัวแดง** ผ่าน `overlay_color` บน RenderDragon) พร้อมย่อชื่อไฟล์ในแพ็กให้สั้นกว่า 45 ตัวอักษรแก้ปัญหา Bedrock ทิ้งไฟล์สกิล VFX ที่ชื่อยาวเกิน 80 ตัวอักษร และเลือก `entity_alphablend` อัตโนมัติสำหรับ VFX โปร่งแสง
  - **KaizerExtension 1.0.1 (`ModelEntityRegistrar` + `DisplayEntityRegistrar`)**: สแกน `kaizer_models.json` จากแพ็ก Geyser และลงทะเบียน `kaizer_meg:*` พร้อม property bitmask (`kaizer:a*`, `kaizer:b*`, `kaizer:tint`) ผ่าน Geyser 2.12+ API แท้ (ไม่ต้องลง `GeyserUtils` และหลบให้อัตโนมัติหากมี `GeyserModelEngine`)
  - **KaizerCore 1.0.6 (`BedrockModelBridge` + อัปเกรด `BedrockDisplayBridge`)**: เรนเดอร์มอนสเตอร์และสกิล VFX ของ ModelEngine 4 เหลือ **1 entity ต่อตัว** แทน 40–50 ชิ้นกระดูก, คัดกรอง priority / `IStateMachineHandler` และตัด `LERPOUT` กันแอนิเมชันซ้อนทับ 2 เท่า, ซิงก์ตีตัวแดง, สเกล, หันหัว และ `partvis` ครบถ้วน พร้อมอัปเกรด `BedrockDisplayBridge` (ตัดแพ็กเก็ตซ้ำ, delta dirty-check, `ItemVisualKey` แก้บั๊ก `ClassCastException` บน PacketEvents 2.14 / Paper 26.2, และ Adaptive Distance LOD)
- **ลดขนาดไฟล์แพ็ก J2B แบบไม่เสียความคมชัด (เล็กลง ~85%)**:
  - อัปเกรดตัวบีบอัด PNG (`atlas.rs`) เป็น `Default + Adaptive` + `Rgb8` สำหรับภาพทึบ + ล้างค่า RGB ใต้พิกเซลโปร่งใส, ตัดช่องว่าง `next_power_of_two()` ทิ้ง (ลดการใช้แรม GPU มือถือ 50–85%), deduplicate เฟรมอนิเมชันที่พิกเซลซ้ำกัน และย่อ JSON โมเดล/แอนิเมชันเป็น Compact (ลดขนาดแพ็กตอนแตกไฟล์จาก ~110 MB เหลือ ~16.4 MB)

## v1.1.5 (2026-12-05)

### English
- Update **`KaizerCore-1.0.5.jar`** to match `KaizerHUD Studio 1.1.5`
- **BedrockHex Native `128×128` Font Sheets (Windowed / GUI Scale 1× Fix)**:
  - J2B now generates BedrockHex `font/glyph_XX.png` sheets at Minecraft's native **`128×128` (`8×8` px/char)** resolution with crisp 2×2 opaque sampling, completely fixing Bedrock's `MCPE-184059` RGB channel-splitting glitch when resizing windows or playing at GUI Scale 1× / small mobile screens — while cutting font VRAM usage by **4×** with zero sharpness loss
- **KaizerCore 1.0.5 Chat Legacy Color Fix**:
  - `BedrockHex.onAsyncChat` now parses standard legacy `&0–&f` and `&l`/`&o`/`&n`/`&m`/`&k`/`&r` codes in player chat alongside `&#RRGGBB` / `&x` Hex gradients (so servers without a separate chat plugin can use both normal and Hex colors seamlessly on Java & Bedrock)

### ภาษาไทย
- อัปเดต **`KaizerCore-1.0.5.jar`** ให้ตรงกับ **KaizerHUD Studio 1.1.5**
- **แก้บั๊กสีฟอนต์แตกตอนย่อหน้าต่าง / GUI Scale 1× (`128×128` Native Font Sheets)**:
  - ปรับให้ J2B เจนแผ่นฟอนต์ `font/glyph_XX.png` ของ BedrockHex ที่ขนาดมาตรฐานดั้งเดิม **`128×128` (8×8 พิกเซล/ตัว)** แก้อาการสีแตกเป็นแดง/เขียว/ขาวเวลาลดขนาดหน้าต่างบน Windows หรือเล่นบนมือถือจอเล็ก (`MCPE-184059`) หายขาด พร้อมลดการใช้ VRAM ลง **4 เท่า** โดยความคมชัดของตัวอักษรเท่าเดิม 100%
- **KaizerCore 1.0.5 รองรับโค้ดสีปกติในแชท (`&0–&f` / `&l–&r`)**:
  - แก้ `BedrockHex.onAsyncChat` ให้แปลงโค้ดสีปกติอย่าง `&a`, `&b`, `&l` ในแชทผู้เล่นได้พร้อมกับสี Hex (`&#`, `&x`) ทั้งฝั่ง Java และ Bedrock แม้ไม่ได้ลงปลั๊กอินแชทแยก

## v1.1.4 (2026-12-05)

### English
- Update **`KaizerCore-1.0.4.jar`** to match `KaizerHUD Studio 1.1.4`
- **Built-in BedrockHex V2 (OKLab Collision-Free Hex RGB Gradients for Bedrock)**:
  - **Dynamic Zero-Collision Font Generator in J2B (`bedrock_hex.rs`)**: scans every existing `font/glyph_XX.png` in converted and merged packs, automatically skips occupied pages, Emoji PUA (`E0–F8`), Thai (`0E`), CJK/Hangul, and RTL blocks, then generates 3-Tier High-Key Bright-Shell proportional sheets (**up to 64 Core ASCII base colors ≈ 1,344 RGB shades**, **34 Small Caps `ᴀ–ᴢ` base colors** such as `ᴛᴇꜱᴛ`, and **12–16 Symbol base colors**) plus `plugins/KaizerCore/bedrockhex.json` inside the exported server `.zip`
  - **KaizerCore 1.0.4 Native `BedrockHex` Engine**: loads `plugins/KaizerCore/bedrockhex.json` dynamically (V2 3-tier & V1 fallback), uses **OKLab (`wL = 1.25`)** perceptual matching calibrated for Minecraft Bedrock 1.21+ 26 `§` tints (fixing CIE76 blue-to-purple distortion and muddy brightness dips), preserves `§l`/`§o`/`§k` formatting after Material color codes (`§g–§v`), intercepts Chat, Scoreboard, Tab, Actionbar, Titles, Bossbar, Items/Lore, GUI Titles, NPCs/Holograms, and Disconnect packets without touching KaizerCore's HUD/Minimap titles, and adds `/kcore hex <test|status|mode|material|preview|reload>`
- **J2B Pack Converter — Easy Use & Unified Studio UI**:
  - **1-Step Auto Convert & Render**: adding a Java pack (`.zip`) or plugin folder now automatically runs **Scan → Convert → Render 3D WebGL Icons** in one seamless flow so you can inspect and click **Export** immediately (with smart auto re-convert on Export if options changed)
  - **Unified Studio Design (`shell.css`)**: redesigned `j2b.html` and `j2b.css` to match HUD Editor and GUI Studio with the left `#toolstrip` icon rail, flush resizable docked panels (`.dock-head`, `.doc-tabs`, `.kz-resizer-v`), signature blue **Export** button, and unified `#statusbar`

### ภาษาไทย
- อัปเดต **`KaizerCore-1.0.4.jar`** ให้ตรงกับ **KaizerHUD Studio 1.1.4**
- **ระบบใหม่ในตัว — BedrockHex V2 (ไล่สี Hex RGB บน Bedrock แบบไม่ชนอีโมจิด้วยสูตร OKLab)**:
  - **J2B สร้างแผ่นฟอนต์เลี่ยงหน้าซ้ำอัตโนมัติ (`bedrock_hex.rs`)**: สแกน `font/glyph_XX.png` ที่มีอยู่ทั้งหมดในแพ็ก (รวมถึงแพ็กที่ merge), ข้ามหน้าที่มีคนใช้แล้ว, ไม่แตะ Emoji PUA (`E0–F8`), ภาษาไทย (`0E`), และ CJK/Hangul จากนั้นจัดสรรแบบ 3-Tier High-Key Bright-Shell (**Core ASCII สูงสุด 64 สีฐาน ≈ 1,344 เฉดสี RGB**, **Small Caps `ᴀ–ᴢ` เช่น `ᴛᴇꜱᴛ` 34 สีฐาน**, **สัญลักษณ์ 12–16 สีฐาน**) พร้อมส่งออก `plugins/KaizerCore/bedrockhex.json` ในไฟล์ `.zip` อัตโนมัติ
  - **KaizerCore 1.0.4 รองรับ `BedrockHex` ในตัว**: โหลด `bedrockhex.json` อัตโนมัติ, ใช้สูตร **OKLab (`wL = 1.25`)** คู่กับตารางสี Bedrock 1.21+ 26 สี (แก้สีน้ำเงินเพี้ยนเป็นม่วงและหลุมสีหม่นกลางคำ), คงตัวหนา/เอียง (`§l`/`§o`/`§k`) หลังสี Material (`§g–§v`), รองรับครบ Chat, Scoreboard, Tab, Actionbar, Title, Bossbar, ชื่อไอเท็ม/Lore, ชื่อเมนู, NPC/Hologram โดยไม่ชนกับ HUD/Minimap ของ KaizerCore พร้อมคำสั่ง `/kcore hex <test|status|mode|material|preview|reload>`
- **J2B Pack Converter — Easy Use และหน้าตา UI เข้าชุดกับ HUD / GUI**:
  - **อัปโหลดแล้วแปลง + เรนเดอร์ไอคอนจบในขั้นตอนเดียว**: เพิ่มแพ็ก (`.zip`) หรือโฟลเดอร์แล้วระบบรัน **Scan → Convert → Render 3D Icons** ให้อัตโนมัติทันที เหลือแค่ตรวจเช็กแล้วกด **Export** (หากแก้ตั้งค่าหลังแปลง ระบบจะ Re-Convert ให้อัตโนมัติก่อน Export ด้วย)
  - **ปรับหน้าตาเข้าชุด Studio Shell เดียวกับ HUD & GUI**: เพิ่มแถบเครื่องมือซ้าย `#toolstrip`, แผง Dock ซ้าย–ขวาแบบเรียบลากปรับขนาดได้, แถบแท็บ `.doc-tabs`, ปุ่ม **Export** สีฟ้า และแถบสถานะ `#statusbar` ด้านล่าง

## v1.1.3 (2026-12-05)

### English
- Update **`KaizerCore-1.0.3.jar`** and introduce **`KaizerExtension-1.0.0.jar`** (Universal Geyser Extension) to match `KaizerHUD Studio 1.1.3`
- **New Workspace — J2B Pack Converter (Java-to-Bedrock)**:
  - Converts Java Resource Packs & plugin configs (**ItemsAdder, Nexo, Oraxen, CraftEngine, ModelEngine 4, BetterModel**) into ready-to-drop Geyser bundles (`.mcpack`, `geyser_item_mappings.json` V2/V1, `geyser_block_mappings.json`, bitmap fonts, and sounds) with built-in WebGL 3D icon rendering
  - **Full 3D Models, Animations & Composite Sub-Models**: supports `.png.mcmeta` baked frame animations, multi-axis per-part tilts for Java 1.21.4+ `minecraft:composite` models, and upright full-size furniture display without breaking 3rd-person player held weapons
  - **Java `tints` Default Color Baking**: parses `tints` (`dye.default` & `constant.value`) and multiply-tints only `tintindex: 0` face UVs so tinted cushions/clothing/leaves match Java while leaving untinted parts (e.g. wooden legs) untouched
  - **Real Non-Full Custom Block Geometries**: generates Bedrock `1.21.0` `models/blocks/*.geo.json` for trapdoors, fence gates, slabs, stairs, doors, anvils, pressure plates, and cacti (with multi-`material_instance`, `uv_rotation`, and greyscale leaf foliage tinting) instead of `1x1x1` cubes
  - **Invisible Shulker Hitbox Hide**: injects `render_controllers/shulker.render_controllers.json` (`!q.is_invisible`) so invisible Shulker furniture hitboxes no longer show peeking heads on Bedrock while keeping all 17 vanilla End Shulker colors intact
  - **Custom Chest GUI & Emoji Classifier + `.bbmodel` Auto-Sanitizer**: classifies chest overlays/emojis into unified `ui/chest_screen.json`, sanitizes Blockbench `.bbmodel` texture/animation names for Bedrock, and includes an updated Zip Guide showing how to bundle `ModelEngine/resource pack` & `BetterModel/build`
- **New Geyser Companion — `KaizerExtension-1.0.0.jar`**:
  - Registers universal `kaizer:item_display` entity with 12 MoLang float properties (`tx/ty/tz`, `rx/ry/rz`, `sx/sy/sz`, `rrx/rry/rrz`) and zero-hitbox spawning (`preSpawnConsumer`) so 3D display parts never block melee hits
  - Auto-detects overlapping Geyser extensions (`ConflictDetector`) and loads packs from `extensions/KaizerExtension/packs/`
- **KaizerCore 1.0.3 Upgrades**:
  - **Universal `BedrockDisplayBridge`**: packet-only `ITEM_DISPLAY` bridge rendering ModelEngine 4 / BetterModel 3D mobs and custom furniture accurately on Bedrock (quaternion-conjugated ZYX Euler + separate left/right rotations, `view_range <= 0` bone hiding, invisible `AREA_EFFECT_CLOUD` pivot cleanup, and synced `INTERACTION` hitboxes)
  - **Built-in `BedrockMoreRows`**: native 1, 2, 4, and 5-row Bedrock chest resizing integrated with `ui/chest_screen.json` (no separate MoreRows plugin needed)
  - **Custom 3D Thrown Trident Fix (`BedrockTridentFix`)**: renders custom thrown tridents as their real 3D attachable in flight, stuck in blocks, and returning with Loyalty on Bedrock

### ภาษาไทย
- อัปเดต **`KaizerCore-1.0.3.jar`** และเปิดตัว **`KaizerExtension-1.0.0.jar`** (Universal Geyser Extension) คู่กับ **KaizerHUD Studio 1.1.3**
- **โหมดใหม่ — J2B Pack Converter (แปลง Java Pack เป็น Bedrock ครบวงจร)**:
  - แปลง Resource Pack Java และคอนฟิกจาก **ItemsAdder, Nexo, Oraxen, CraftEngine, ModelEngine 4, BetterModel** เป็นชุดไฟล์พร้อมลง Geyser (`.mcpack`, `geyser_item_mappings.json` V2/V1, `geyser_block_mappings.json`, ฟอนต์, เสียง) พร้อมเรนเดอร์ไอคอน 3D ในตัว
  - **โมเดล 3D, อนิเมชัน และ Composite Sub-Models**: รองรับอนิเมชัน `.png.mcmeta` แบบ baked frame, การเอียง 3 แกนรายชิ้นส่วนของ `minecraft:composite` (Java 1.21.4+), และเฟอร์นิเจอร์ตั้งตรงขนาดเต็มโดยไม่กระทบมุมถืออาวุธบุคคลที่ 3 ของผู้เล่น
  - **รองรับสีเริ่มต้น Java `tints`**: อ่านค่า `tints` (`dye.default` และ `constant.value`) แล้วลงสีเฉพาะหน้า `tintindex: 0` (เช่น เบาะโซฟาสีเขียวมะกอก ขาไม้ยังคงสีน้ำตาลเหมือน Java)
  - **รูปทรงบล็อก Custom ไม่เต็มก้อน**: สร้างไฟล์ `models/blocks/*.geo.json` (`1.21.0`) จริงสำหรับประตูกับดัก, ประตูรั้ว, สแล็บ, บันได, ประตู, ทั่ง, แป้นเหยียบ และกระบองเพชร (รองรับหลายพื้นผิว `material_instance`, `uv_rotation` และลงสีใบไม้ขาวดำอัตโนมัติ) ไม่เป็นก้อนสี่เหลี่ยมแล้ว
  - **ซ่อนหัว Shulker ล่องหนในเฟอร์นิเจอร์**: เพิ่ม `render_controllers/shulker.render_controllers.json` (`!q.is_invisible`) ซ่อนหัว Shulker ที่ใช้เป็น hitbox เฟอร์นิเจอร์บน Bedrock โดยยังคง Shulker ปกติครบทั้ง 17 สี
  - **ตัวจัดการ Chest GUI / Emoji + `.bbmodel` Auto-Sanitizer**: แยกภาพ GUI หีบและอีโมจิเข้า `ui/chest_screen.json`, ทำความสะอาดชื่อไฟล์/อนิเมชัน `.bbmodel`, และเพิ่มคู่มือ Zip Guide สำหรับการรวม `ModelEngine/resource pack` และ `BetterModel/build`
- **ปลั๊กอินเสริมใหม่สำหรับ Geyser — `KaizerExtension-1.0.0.jar`**:
  - ลงทะเบียน `kaizer:item_display` พร้อม 12 MoLang properties และตั้ง hitbox เป็นศูนย์เพื่อไม่ให้ชิ้นส่วนโมเดลบังการตีมอนสเตอร์
  - ตรวจจับ extension ที่ซ้ำซ้อนอัตโนมัติและโหลด `.mcpack` จาก `extensions/KaizerExtension/packs/`
- **อัปเกรด `KaizerCore-1.0.3.jar`**:
  - **Universal `BedrockDisplayBridge`**: สะพานส่ง `ITEM_DISPLAY` แบบ packet-only แสดงมอนสเตอร์ 3D (ModelEngine 4 / BetterModel) และเฟอร์นิเจอร์บน Bedrock ตรงกับ Java (หมุน 3 แกนซ้าย/ขวาแม่นยำ, ซ่อนกระดูก `view_range <= 0`, ลบควันดำจาก pivot ล่องหน, ซิงก์ hitbox ตีได้ปกติ)
  - **Built-in `BedrockMoreRows`**: รองรับหีบ 1, 2, 4, 5 แถวบน Bedrock ในตัว (ไม่ต้องลง GeyserMoreRows แยก)
  - **แก้ตรีศูล Custom ตอนปา (`BedrockTridentFix`)**: แสดงโมเดล 3D จริงของตรีศูล custom ทั้งตอนพุ่ง ปักบล็อก และบินกลับ (Loyalty) บน Bedrock

## v1.1.2 (2026-12-02)

### English
- Update **`KaizerCore-1.0.2.jar`** to match `KaizerHUD Studio 1.1.2`
- **Critical Fix — Client `Network Protocol Error` (`clientbound/minecraft:boss_event` NPE) on UI Close**:
  - Synchronized `CameraHook.hideHud()` / `showHud()` BossBar `REMOVE`/`ADD` packets directly on each player's Netty EventLoop (`ChannelHelper.runInEventLoop`) with `clientBossBars` tracking and `ADD`-before-unhide ordering
  - Added an `onPacketSend` safety guard that cancels any orphan `UPDATE_*` BossBar packet (e.g. async BetterHud updates) and replaces it with a full `ADD` packet so `BossHealthOverlay` can never crash on menu close
- **KaizerCore Server Performance Overhaul (Spark-verified ~10×–48× faster hot paths)**:
  - `MapRenderer`: replaced boxed `HashMap<Long, Cols>` with primitive open-addressing `LongColsMap` + 64-bit Fibonacci mixing, added per-frame `Sampler` caching (chunk/north-chunk/region), cached `IS_FOLIA` & `PALETTE_RGB`, and added `revision` tracking (`MapRenderer.pixel()` `3.88 ms → 0.08 ms`, `HashMap$TreeNode` collisions eliminated)
  - `MapText`, `HudMap`, `JavaSession`, `PacketDisplays`: zero-copy `textTile()`, merged space runs (`-30–50%` Component/NBT nodes), async World Map tile building with epoch-guarded entity-thread apply, `PacketDisplays` dirty-batch skip (`0.83 ms → 0.02 ms`), cached font keys & `hud.yml` minimap config (`HudMap.javaMap()` `2.42 ms → 0.05 ms`, World Map drag spikes eliminated)
  - `Hud`, `TitleChannel`, `BarExpansion`: pre-compiled `hud.yml` structures, cached config, stationary map signature skip, idle-tick permission skip (`TitleChannel.tick()` `2.09 ms → 0.32 ms`)
  - `JavaHudMap` & `JavaMinimap`: direct `Sampler`, fast hex lookup, dirty-check skip, and player staggering across `intervalTicks` buckets
  - `RoulettePart`, `Items`, `Homes`, `Texts`, `KaizerCorePlugin`: cached reward items/components, cached reflection `Method` handles (ItemsAdder/Nexo/Oraxen/CraftEngine/Essentials/CMI/HuskHomes), 2s `Homes.of(p)` cache, cached `isBedrock(UUID)` & config getters
- **Silent Hold-Sneak Exit for Java Menus**: added `java.sneak-exit-hold-seconds` (default `5.0`, `0` = instant) so accidental Shift taps do not close Java 3D menus; exits silently after holding Sneak continuously
- **GUI Studio Bedrock `server_form.json` Validator & Control-Budget Guard**: validates `_ui_defs.json`, `server_form_factory` routing, `@ns.control` refs, control properties, balanced parentheses, 300 KB single-line limit, and per-menu/pack control budgets live inside the Export modal and `validate_project`
- **KaizerHUD Studio MCP v2.1 Pro Design Upgrade**:
  - New `design_critic.mjs` engine with WCAG 2.1 contrast auditing (hex + Minecraft `&`/`§` codes), hitbox overlap & size checks, row alignment/spacing consistency, typography hierarchy, and HUD `480×270` safe-zone audits
  - Inline `designAudit` (`score 0..100`) returned automatically on `gui_batch_elements` / `hud_batch_elements` and `gui_review_menu` / `hud_validate`, plus a session **Preview Gate** warning when edits skip `studio_capture_preview`
  - New `art_generate_ui_kit` tool: generates 8 matching textures (`panel`, `header`, `card`, `button_normal/hover`, `button_accent_normal/hover`, `divider`) + Design Tokens in 6 curated themes (`dark_fantasy`, `cyberpunk`, `anime_glass`, `cozy_pixel`, `esports_minimal`, `parchment_rpg`) in one call
  - Upgraded `studio_capture_preview` with visual debug overlays (`grid`, `hitboxes` with red `OVERLAP:` highlights, `safezones`, `all`) and live AI activity indicator on the titlebar MCP pill + 40-entry timestamped session log

### ภาษาไทย
- อัปเดตปลั๊กอิน **`KaizerCore-1.0.2.jar`** ให้ตรงกับ **KaizerHUD Studio 1.1.2**
- **แก้บั๊กสำคัญ — ผู้เล่นเด้งหลุด `Network Protocol Error` (`clientbound/minecraft:boss_event` NPE) ตอนปิด UI**:
  - ย้ายการซ่อน/คืน BossBar (`REMOVE`/`ADD`) ใน `CameraHook` ไปรันบน Netty EventLoop ของผู้เล่นโดยตรง (`ChannelHelper.runInEventLoop`) พร้อมส่ง `ADD` ให้ครบก่อนปลด `hideBossBars`
  - เพิ่มเกราะชั้นที่ 2 ใน `onPacketSend` ยกเลิกแพ็กเก็ต `UPDATE_*` ที่หลุดคิวมาก่อน `ADD` (เช่นจาก BetterHud) แล้วส่ง `ADD` แทน ทำให้ client ไม่แครช `BossHealthOverlay` ตอนปิดเมนูอีกต่อไป
- **ยกเครื่องประสิทธิภาพเซิร์ฟเวอร์ KaizerCore (วัดผลด้วย Spark เร็วขึ้น 10–48 เท่าในจุดหนัก)**:
  - `MapRenderer`: เปลี่ยน `HashMap<Long, Cols>` เป็น primitive open-addressing `LongColsMap`, เพิ่ม `Sampler` cache ต่อเฟรม (`MapRenderer.pixel()` ลดจาก `3.88 ms → 0.08 ms`)
  - `MapText`, `HudMap`, `JavaSession`, `PacketDisplays`: สร้าง tile แผนที่แบบ zero-copy + รวมช่องว่างลด Component/NBT ลง 30–50%, สร้างแผนที่ World Map บน async thread แล้วส่งแพ็กเก็ตบน entity thread, ข้าม batch ที่ไม่เปลี่ยน (`PacketDisplays.endBatch()` `0.83 ms → 0.02 ms`, `HudMap.javaMap()` `2.42 ms → 0.05 ms`, แก้อาการกระตุกตอนเลื่อน World Map)
  - `Hud`, `TitleChannel`, `BarExpansion`: pre-compile ค่า `hud.yml`, ข้ามคำนวณแผนที่ตอนผู้เล่นยืนนิ่ง (`TitleChannel.tick()` `2.09 ms → 0.32 ms`)
  - `JavaHudMap` & `JavaMinimap`: แบ่งคิวอัปเดตผู้เล่นกระจายหลาย tick (staggering) เพื่อรองรับคนเล่นพร้อมกันจำนวนมาก
  - `RoulettePart`, `Items`, `Homes`, `Texts`, `KaizerCorePlugin`: แคช ItemStack/Component, reflection `Method` handles, แคชบ้าน 2 วิ และแคชค่าคอนฟิกหลัก
- **กดย่อ (Shift) ค้าง 5 วิเพื่อออก Java UI แบบเงียบ**: เพิ่มค่า `java.sneak-exit-hold-seconds: 5.0` (`0` = ออกทันที) กันผู้เล่นเผลอกดย่อแล้วเมนูหลุด โดยไม่แสดงข้อความหรือตัวนับใดๆ
- **ตัวตรวจสอบ Bedrock `server_form.json` & Control Budget ใน GUI Studio**: แสดงจำนวนคอนโทรลและเตือนข้อผิดพลาดก่อน Export ทันทีในหน้าต่าง Export และผ่าน MCP `validate_project`
- **อัปเกรด KaizerHUD Studio MCP v2.1 (Pro Design Engine)**:
  - เพิ่มตัวตรวจดีไซน์ `design_critic.mjs` เช็ก WCAG 2.1 Contrast (รองรับโค้ดสี `&`/`§`), ปุ่มซ้อนทับ/ขนาดเล็กเกิน, ระยะห่างแถวไม่เท่ากัน, ลำดับชั้นฟอนต์ และ Safe Zone ของ HUD `480×270`
  - แนบผล `designAudit` (`0..100`) กลับไปอัตโนมัติใน `gui_batch_elements` / `hud_batch_elements` พร้อมระบบ **Preview Gate** เตือนถ้า AI แก้งานแล้วข้ามการแคปภาพตรวจ
  - เพิ่ม `art_generate_ui_kit`: คำสั่งเดียวสร้างชุด texture เข้าชุดกัน 8 ชิ้น (panel/header/card/ปุ่ม normal+hover/divider) + Design Tokens ใน 6 ธีมคุมโทนทุกหน้า
  - เพิ่ม `overlay` ใน `studio_capture_preview` (`grid`, `hitboxes` ไฮไลต์สีแดงเมื่อปุ่มทับกัน, `safezones`, `all`) และโชว์ชื่อคำสั่งที่ AI เรียกสดๆ บนปุ่ม **MCP** มุมบนขวาของแอปพร้อมประวัติ 40 รายการ

## v1.1.1 (2026-12-01)

### English
- Update **`KaizerCore-1.0.1.jar`** to match `KaizerHUD Studio 1.1.1`
- **Security fix (Shop Input)**: clamped `+/-` and `set:` input actions to the Input element's Min–Max range and rejected negative prices or quantities `< 1` in `buy` / `sell` / `trade`
- **Unified HUD & GUI Export + Geyser Server Selector**: both HUD Studio (`KaizerHUD_<ns>.zip`) and GUI Studio (`KaizerUI_<ns>.zip`) now share one **Geyser on** server setting (`Spigot/Paper/Purpur/Folia`, `Velocity`, `BungeeCord/Waterfall`, `Geyser Standalone`, `Fabric`, `NeoForge`, `ViaProxy`) so exported `.mcpack` and `plugins/KaizerCore/` folders drop straight onto your server
- **Minimap & World Map (Java + Bedrock)**:
  - Java HUD Minimap via BetterHud (`%kaizercore_minimap_...%`) and off-hand fallback, plus Java hologram menu maps (`kz_map` font)
  - Java BetterHud minimap now matches the exact `Size (px)` set in HUD Studio using an isolated layout and 1:1 grid cells (same size as Bedrock)
  - 16-direction rotating player arrow, Detail options (`32 / 40 / 48`), custom `Size (px)`, Nether cave map (`minimap.roofed-worlds`), hide game coordinates option, and hide frame/background on `/kcore minimap off`
  - Home pins on Minimap (up to 5 nearest homes from EssentialsX, CMI, or HuskHomes) and explored per-world **World Map** with pan/zoom actions (`map:up|down|left|right|in|out|home`) and `{home_*}` / `{world_*}` tokens
  - Fixed: Bedrock minimap home pins visibility & stack-panel layout, multi-plugin home fallback (EssentialsX + CMI), and minimap disappearing permanently after death/respawn
  - Fixed: Bedrock World Map freeze on large menus (capped Bedrock large map grid to `24×24`, disabled hidden-page updates, added duplicate Geyser pack warning)
- **Bedrock UI polish**: moved mobile touch hotbar `⋯` button outside the 9-slot bar, upscaled Bedrock menu textures up to 4× nearest-neighbor for sharper images, and dropped invalid self-interact packets before Paper kicks

### ภาษาไทย
- อัปเดตปลั๊กอิน **`KaizerCore-1.0.1.jar`** ให้ตรงกับ **KaizerHUD Studio 1.1.1**
- **แก้ช่องโหว่ร้านค้า (Shop Input)**: ล็อกค่า `+/-` และ `set:` ให้อยู่ในช่วง Min–Max ของ Input และปฏิเสธการซื้อ/ขาย/แลกที่จำนวน `< 1` หรือราคาติดลบ
- **รวมโครงสร้าง Export ของ HUD และ GUI + ตัวเลือกเซิร์ฟ Geyser**: ทั้ง HUD Studio (`KaizerHUD_<ns>.zip`) และ GUI Studio (`KaizerUI_<ns>.zip`) ใช้การตั้งค่า **Geyser on** ร่วมกัน (`Spigot/Paper/Purpur/Folia`, `Velocity`, `BungeeCord/Waterfall`, `Geyser Standalone`, `Fabric`, `NeoForge`, `ViaProxy`) เพื่อให้โฟลเดอร์ `.mcpack` และ `plugins/KaizerCore/` ตรงกับเซิร์ฟเวอร์จริง
- **มินิแมพและ World Map (Java + Bedrock)**:
  - รองรับ Java HUD Minimap ผ่าน BetterHud (`%kaizercore_minimap_...%`) และแผนที่มือซ้าย พร้อมแผนที่ในเมนู hologram Java (ฟอนต์ `kz_map`)
  - ปรับขนาด Minimap ฝั่ง Java BetterHud ให้ตรงตามค่า `Size (px)` ใน HUD Studio ด้วย layout แยกและช่องกริด 1:1 (ขนาดเท่ากับ Bedrock แล้ว)
  - ลูกศรผู้เล่นหมุน 16 ทิศ, ตัวเลือก Detail (`32 / 40 / 48`), ช่องปรับ `Size (px)`, แผนที่ถ้ำ Nether (`minimap.roofed-worlds`), ตัวเลือกซ่อนพิกัดเกม และซ่อนกรอบ/พื้นหลังเมื่อพิมพ์ `/kcore minimap off`
  - หมุดบ้านบน Minimap (สูงสุด 5 จุดใกล้สุดจาก EssentialsX, CMI, หรือ HuskHomes) และ **World Map** บันทึกพื้นที่ที่สำรวจแยกตามโลก พร้อมปุ่มเลื่อน/ซูม (`map:up|down|left|right|in|out|home`) และตัวแปร `{home_*}` / `{world_*}`
  - แก้: หมุดบ้านฝั่ง Bedrock ไม่ขึ้น (ย้ายการซ่อนไปที่ตัวหมุด + fallback หลายปลั๊กอิน EssentialsX/CMI + ส่งหมุดแม้ `hud.yml` เก่า) และแก้บั๊กตายแล้วเกิดใหม่มินิแมพหายถาวรใน Bedrock
  - แก้: Bedrock World Map ค้าง/จอดำบนเมนูใหญ่ (จำกัดกริดใหญ่ Bedrock ที่ `24×24`, หยุดอัปเดตหน้าที่ซ่อนอยู่, เพิ่มคำเตือนไฟล์ Geyser pack ซ้ำ)
- **ปรับปรุง UI ฝั่ง Bedrock**: ย้ายปุ่ม `⋯` บน hotbar มือถือออกนอก 9 ช่อง, ขยายรูปเมนู Bedrock สูงสุด 4× แบบคมชัด และดรอปแพ็กเก็ต interact ตัวเองก่อนโดน Paper เตะ

## v1.1.0 (2026-11-30)

### English
- **New server plugin `KaizerCore-1.0.0.jar`**: KaizerUI + KaizerMultiBar in one plugin. Remove the two old jars; KaizerCore copies their settings, menus and HUD at its first start. Commands `/kcore` (`/kui` and `/kzbos` still work); permissions and `%kaizerbar_…%` placeholders keep their names
- Studio exports for KaizerCore in their own folders: HUD → `plugins/KaizerCore/hud/hud.yml`, GUI → `plugins/KaizerCore/gui/` (the plugin's `config.yml` is never replaced)
- **Minimap (HUD Studio, Bedrock)**: new element — place it like any other, square or circle, 32–128 blocks; the map moves smoothly as you walk. Turn on with `minimap.enabled: true`
- **Map (GUI Studio, Bedrock)**: new element showing the area around the player or a fixed point
- Fixed: Bedrock players kept an old cached HUD after a new export
- Fixed: some Bedrock menu item icons (wheat, enchanting table, shield) showed the missing texture

### ภาษาไทย
- **ปลั๊กอินใหม่ `KaizerCore-1.0.0.jar`**: รวม KaizerUI + KaizerMultiBar เป็นตัวเดียว ให้ถอด jar เก่าทั้งสองออก KaizerCore จะคัดลอกค่าตั้ง เมนู และ HUD เดิมมาให้ตอนเปิดครั้งแรก คำสั่ง `/kcore` (ยังใช้ `/kui` และ `/kzbos` ได้) permission และ `%kaizerbar_…%` ใช้ชื่อเดิม
- Studio export ลงโฟลเดอร์ของ KaizerCore แยกกัน: HUD → `plugins/KaizerCore/hud/hud.yml`, GUI → `plugins/KaizerCore/gui/` (ไม่ทับ `config.yml` ของปลั๊กอิน)
- **Minimap (HUD Studio, Bedrock)**: element ใหม่ วางตำแหน่งได้เหมือน element อื่น ทรงสี่เหลี่ยมหรือวงกลม 32–128 บล็อก แผนที่เลื่อนลื่นตอนเดิน เปิดด้วย `minimap.enabled: true`
- **Map (GUI Studio, Bedrock)**: element ใหม่ แสดงแผนที่รอบตัวผู้เล่นหรือจุดที่กำหนด
- แก้: ผู้เล่น Bedrock ค้าง HUD เก่าหลัง export ใหม่
- แก้: ไอคอนไอเทมบางตัวในเมนู Bedrock (wheat, enchanting table, shield) ขึ้นรูปม่วงดำ

## v1.0.9 (2026-11-29)

### English
- Update `KaizerUI-1.2.4.jar` and `KaizerMultiBar-2.2.1.jar` to match `KaizerHUD Studio 1.0.9`
- **AuraSkills Suite template (GUI Studio)**: a ready-made 8-page set in **Menu from Template → Complete Sets** that mirrors AuraSkills' own menus with its PlaceholderAPI placeholders — Skills (`/skills`), Skill details (level, rank, XP, stats it raises, mana ability, top 3), Abilities, a horizontal **Level road 1-100**, Stats & Traits (`/stats`), Top 10 and Profile. One detail page serves every skill (`open:as_skill?skill=mining`)
- **Button cooldowns & usage limits**: `cooldown:24h@daily | message` and `limit:3/day@spins | message` (day / week / month / ever), kept per player after restarts and counted only when every action of the button went through. Show them with `{cooldown:key}`, `{uses:key}`, `{ready:key}`
- **Progress bars & countdowns in any text**: `{bar:%value%/%max%:20:&a■:&8■}` and `{countdown:2026-12-31 20:00|Started!}`, `{countdown:daily 20:00}`, `{countdown:weekly sat 20:00}`; new **Progress Bar** and **Countdown** Smart Blocks
- **Repeat**: draw a group as a list or grid (count, per row, step); `{i}` / `{i0}` in texts, placeholders, items, actions and conditions become the copy number — a top-10 in one row
- **Components**: make a group a component, insert it on any page, edit one use and every use updates; **Detach** to make it independent again. Canvas click selects the whole group, double-click enters it; copy / paste / duplicate keep groups
- **Preview with PAPI**: Preview hides elements whose conditions fail, with test values for every placeholder and permission of the page; with KaizerLive Sync, **Use their values** takes a real online player's placeholders
- **HUD Live Sync**: **Live** in HUD Studio sends the HUD to the linked server — KaizerUI writes the KaizerMultiBar config (with backup), reloads it and hands the `.mcpack` to Bedrock players at their next join
- **Update check**: KaizerUI and KaizerMultiBar tell the console and ops (`kaizerui.update` / `kaizermultibar.update`) when a newer jar is on GitHub Releases (`update-check: false` to turn off)
- **MCP**: `export_plugin_yaml` now runs GUI Studio's own exporter (same YAML as the app); server instructions and prompts; new `gui_review_menu` (design review) and `gui_live` (Live Sync) tools; `gui_group` takes `repeat`
- **Element Groups**: `Ctrl+G` groups elements into a Layers folder with shared **PAPI Visibility** conditions; MCP `gui_group` tool
- **Longer Crate Roulette spins** (up to 60 s) and an easier **Reward Pool** editor (real chance %, Make total 100, rarity presets, Give Amount)
- **AuraSkills action bar hidden while a Java menu is open**; `java.hide-hud.debug` logs the packets a player gets after opening a menu
- Fixed: Bedrock item icons of items shown by a condition (e.g. beds) showed the missing texture; the menu file now carries the picture packed by the export
- GUI Studio uses the same layout as HUD Studio (Live next to Save / Export, Layers footer, panel sizes, status bar); Thai text in the preview no longer looks raised
- Export regression tests for every template set run in CI

### ภาษาไทย
- อัปเดตปลั๊กอิน **`KaizerUI-1.2.4.jar`** และ **`KaizerMultiBar-2.2.1.jar`** ให้ตรงกับ **KaizerHUD Studio 1.0.9**
- **เทมเพลต AuraSkills Suite (GUI Studio)**: ชุดเมนูสำเร็จรูป 8 หน้าใน **Menu from Template → Complete Sets** ทำเลียนแบบเมนูของ AuraSkills โดยใช้ PAPI ของปลั๊กอิน — หน้า Skills (`/skills`), รายละเอียดสกิล (เลเวล อันดับ XP stat ที่ได้ mana ability และ top 3), Abilities, **ถนนเลเวล 1-100** แบบเลื่อนซ้ายขวา, Stats พร้อมค่า Trait (`/stats`), Top 10 และ Profile หน้ารายละเอียดหน้าเดียวใช้ได้กับทุกสกิล (`open:as_skill?skill=mining`)
- **คูลดาวน์และจำกัดจำนวนครั้งของปุ่ม**: `cooldown:24h@daily | ข้อความ` และ `limit:3/day@spins | ข้อความ` (วัน / สัปดาห์ / เดือน / ตลอดไป) จำแยกต่อผู้เล่นแม้รีสตาร์ท และนับเฉพาะเมื่อทุก action ของปุ่มทำสำเร็จ แสดงผลด้วย `{cooldown:key}`, `{uses:key}`, `{ready:key}`
- **แถบความคืบหน้าและนับถอยหลังในข้อความ**: `{bar:%value%/%max%:20:&a■:&8■}` และ `{countdown:2026-12-31 20:00|Started!}`, `{countdown:daily 20:00}`, `{countdown:weekly sat 20:00}` พร้อม Smart Block ใหม่ **Progress Bar** และ **Countdown**
- **Repeat**: วาดกลุ่มซ้ำเป็นรายการหรือตาราง (จำนวน, ต่อแถว, ระยะห่าง) ใส่ `{i}` / `{i0}` ในข้อความ placeholder ไอเทม action และเงื่อนไข แล้วจะกลายเป็นเลขลำดับ — ทำ top 10 ได้จากแถวเดียว
- **Components**: ทำกลุ่มเป็น component ใส่ได้ทุกหน้า แก้ที่เดียวอัปเดตทุกที่ กด **Detach** เพื่อแยกออก คลิกบน canvas เลือกทั้งกลุ่ม ดับเบิลคลิกเข้าไปในกลุ่ม และคัดลอก / วาง / ทำสำเนายังคงเป็นกลุ่ม
- **Preview แบบมี PAPI**: Preview ซ่อนชิ้นที่เงื่อนไขไม่ผ่าน พร้อมช่องใส่ค่าทดสอบของทุก placeholder และสิทธิ์ในหน้านั้น และเมื่อเชื่อม KaizerLive Sync กด **Use their values** เพื่อใช้ค่าจริงของผู้เล่นที่ออนไลน์อยู่
- **HUD Live Sync**: ปุ่ม **Live** ใน HUD Studio ส่ง HUD ขึ้นเซิร์ฟที่เชื่อมไว้ — KaizerUI เขียน config ของ KaizerMultiBar (มี backup) รีโหลด และส่ง `.mcpack` ให้ผู้เล่น Bedrock ตอนเข้าเซิร์ฟครั้งถัดไป
- **เช็คอัปเดต**: KaizerUI และ KaizerMultiBar แจ้งใน console และแจ้ง op (`kaizerui.update` / `kaizermultibar.update`) เมื่อมี jar ใหม่บน GitHub Releases (ปิดได้ด้วย `update-check: false`)
- **MCP**: `export_plugin_yaml` ใช้ตัว export ของ GUI Studio เอง (YAML ตรงกับแอป) มีคำแนะนำและ prompt ของเซิร์ฟเวอร์ และเครื่องมือใหม่ `gui_review_menu` (ตรวจดีไซน์) กับ `gui_live` (Live Sync) ส่วน `gui_group` รับ `repeat` ได้
- **จัดกลุ่มองค์ประกอบ**: `Ctrl+G` จัดหลายชิ้นเป็นโฟลเดอร์ใน Layers ใส่เงื่อนไข **PAPI Visibility** ที่กลุ่มครั้งเดียว และมีเครื่องมือ MCP `gui_group`
- **วงล้อหมุนได้นานขึ้น** (สูงสุด 60 วินาที) และตั้งค่า **Reward Pool** ง่ายขึ้น (% โอกาสจริง, Make total 100, ระดับความหายาก, Give Amount)
- **ซ่อน action bar ของ AuraSkills ตอนเปิดเมนู Java** และเพิ่ม `java.hide-hud.debug` สำหรับดู packet ที่ผู้เล่นได้รับหลังเปิดเมนู
- แก้: ไอคอนไอเทมบน Bedrock ของไอเทมที่โชว์ตามเงื่อนไข (เช่น เตียง) ขึ้นรูปม่วงดำ ตอนนี้ไฟล์เมนูบอกรูปที่ export แพ็กไว้ให้ปลั๊กอินด้วย
- GUI Studio จัด layout เหมือน HUD Studio (ปุ่ม Live อยู่ข้าง Save / Export, footer ของ Layers, ขนาดแผง, status bar) และตัวหนังสือไทยใน preview ไม่ลอยสูงแล้ว
- เพิ่มเทสต์ export ของเทมเพลตทุกชุด รันใน CI

## v1.0.8 (2026-11-29)

### English
- Update `KaizerUI-1.2.3.jar` to match `KaizerHUD Studio 1.0.8` (`KaizerMultiBar` remains `2.2.0` — unchanged)
- **KaizerLive Sync (GUI Studio ↔ KaizerUI 1.2.3)**: link the Studio to a running server with `/kui link` (6-digit code, HMAC-SHA256 signed requests with replay guard, `allowed-ips`, works across machines via `public-address`) and edit menus live without Export or restart
- **Draft & Publish**: drafts are shown only to players with `kaizerui.live` (op by default) while everyone else keeps the published menus; open menus refresh in place without replaying the intro, keep their scroll, and wait for a spinning roulette. **Publish** writes menus + `studio.yml` with timestamped backups (last 10 in `plugins/KaizerUI/backups/`), moves removed pages into the backup and logs to `live-sync.log`
- **Draft pictures (Java)**: changed images are zipped by the plugin and sent as a temporary resource pack to testers only — no Export, no `/iazip`
- **Bedrock at next join**: Publish places the `.mcpack` in `plugins/Geyser-Spigot/packs/` and hands it to Bedrock players on their next join through Geyser's `SessionLoadResourcePacksEvent` (no Geyser restart); online Bedrock players are told to rejoin
- **Pack host & Pull**: Publish writes the Java pack into the ItemsAdder / CraftEngine folder and runs `iazip` / `ce reload all` (Nexo/Oraxen commands configurable in `publish-commands`); **Pull from server** merges menus edited on the server back into the Studio project
- New `live-sync:` config keys: `public-address`, `allowed-ips`, `send-published-pack`, `publish-commands.*`

### ภาษาไทย
- อัปเดตปลั๊กอิน **`KaizerUI-1.2.3.jar`** ให้ตรงกับ **KaizerHUD Studio 1.0.8** (ส่วน `KaizerMultiBar` ยังเป็น `2.2.0` ไม่มีการแก้ไข)
- **KaizerLive Sync (GUI Studio ↔ KaizerUI 1.2.3)**: เชื่อม Studio เข้ากับเซิร์ฟเวอร์ที่กำลังรันด้วย `/kui link` (รหัส 6 หลัก, ทุกคำขอเซ็นด้วย HMAC-SHA256 กันส่งซ้ำ, จำกัด IP ด้วย `allowed-ips`, ใช้ข้ามเครื่องได้ผ่าน `public-address`) แล้วแก้เมนูแบบสดได้ทันทีโดยไม่ต้อง Export หรือรีสตาร์ท
- **Draft & Publish**: Draft จะเห็นเฉพาะผู้เล่นที่มีสิทธิ์ `kaizerui.live` (op มีอยู่แล้ว) ผู้เล่นทั่วไปยังเห็นเมนูเดิม เมนูที่เปิดค้างอยู่จะอัปเดตทันทีโดยไม่เล่นแอนิเมชันเปิดซ้ำ ตำแหน่ง scroll คงเดิม และรอ roulette หมุนเสร็จก่อน ส่วน **Publish** จะเขียนเมนูและ `studio.yml` ลงเซิร์ฟพร้อม backup ตามเวลา (เก็บ 10 ชุดใน `plugins/KaizerUI/backups/`) ย้ายหน้าที่ถูกลบเข้า backup และบันทึกลง `live-sync.log`
- **เปลี่ยนรูประหว่าง Draft (Java)**: ปลั๊กอินแพ็กรูปที่เปลี่ยนเป็น resource pack ชั่วคราวส่งให้เฉพาะผู้ทดสอบ ไม่ต้อง Export และไม่ต้อง `/iazip`
- **Bedrock อัปเดตเมื่อเข้าเซิร์ฟใหม่**: Publish จะวาง `.mcpack` ลง `plugins/Geyser-Spigot/packs/` และส่งให้ผู้เล่น Bedrock ตอนเข้าเซิร์ฟครั้งถัดไปผ่าน `SessionLoadResourcePacksEvent` ของ Geyser (ไม่ต้องรีสตาร์ท Geyser) ผู้เล่น Bedrock ที่ออนไลน์อยู่จะได้ข้อความให้ออกแล้วเข้าใหม่
- **Pack Host & Pull**: Publish เขียน Java pack ลงโฟลเดอร์ ItemsAdder / CraftEngine แล้วรัน `iazip` / `ce reload all` ให้อัตโนมัติ (Nexo/Oraxen ตั้งคำสั่งได้ใน `publish-commands`) และปุ่ม **Pull from server** ดึงเมนูที่ถูกแก้บนเซิร์ฟกลับมารวมในโปรเจกต์
- คีย์ config ใหม่ในส่วน `live-sync:`: `public-address`, `allowed-ips`, `send-published-pack`, `publish-commands.*`

## v1.0.7 (2026-11-28)

### English
- Update `KaizerUI-1.2.2.jar` to match `KaizerHUD Studio 1.0.7` (`KaizerMultiBar` remains `2.2.0` — unchanged)
- **Packet-Only Virtual Displays (`KaizerUI 1.2.2`)**: replaced Bukkit `TextDisplay` and `ItemDisplay` server entities across Java hologram menus (panels, buttons, labels, tooltips, cursors, scroll areas, and Gacha/Slot roulette cards) with zero-server-entity PacketEvents packets featuring Netty write/flush batching, single bulk `DestroyEntities` teardown, metadata diff caching, exact `1.40625°` protocol yaw alignment (fixing half-clipped multi-tile button text), `java.packet-displays: true` toggle, and automatic Bukkit fallback when PacketEvents is absent
- **WebGL 3D Model & Custom Assets Overhaul (GUI Studio)**: replaced the Canvas 2D painter renderer with an offscreen hardware Z-buffer WebGL renderer (`DEPTH_TEST` + shader alpha cutout `discard` + `gl.NEAREST`), fixed inverted backface winding, added Blockbench `.bbmodel` `outliner`/`groups` bone hierarchy & ModelEngine helper-bone filtering, applied Minecraft `display.gui` (`rotZ -> rotY -> rotX` + `rescale`) and `defaultMcUv`, cropped `.mcmeta` animation strips to Frame 0, added ItemsAdder 1.21.4+ `assets/<ns>/items/*.json` + `resource.textures`/`graphics.textures`/stem icon fallbacks, added live high-res WebGL rendering on the editor canvas, and added a **Rebuild 3D Icons** button in `Plugin Packs…`
- **Linux `.AppImage` & `.deb` Support + Smart Release Versioning**: added cross-platform `xdg-open` folder/browser helpers, WebKitGTK NVIDIA+Wayland DMABUF guard, `ubuntu-22.04` CI checks and `.AppImage`/`.deb` release jobs, unified multi-platform `latest.json` (`windows-x86_64` + `linux-x86_64`), and smart per-plugin patch auto-bump with `Updated`/`Unchanged` release notes markers

### ภาษาไทย
- อัปเดตปลั๊กอิน **`KaizerUI-1.2.2.jar`** ให้ตรงกับ **KaizerHUD Studio 1.0.7** (ส่วน `KaizerMultiBar` ยังเป็น `2.2.0` ไม่มีการแก้ไข)
- **Packet-Only Virtual Displays (`KaizerUI 1.2.2`)**: เปลี่ยนการแสดงผล Display ฝั่ง Java ทั้งหมด (`TextDisplay`, `ItemDisplay`, `camera`, `cursor`, `backdrop`, `tooltip`, `scroll_area` และการ์ด Gacha/Slot) จาก Entity จริงบนเซิร์ฟเวอร์เป็น Virtual Packet ผ่าน PacketEvents ทำให้ **ไม่สร้าง Display Entity บนเซิร์ฟเวอร์เลย (0 entities)** ลดภาระ TPS อย่างมาก พร้อม Netty Batching, รวมแพ็กเก็ตลบทั้งหมดครั้งเดียว, แคชค่า metadata, ล็อกมุมโปรโตคอล `1.40625°` แก้ปัญหาตัวอักษรปุ่มใหญ่ขาดครึ่งคำ, เพิ่มตั้งค่า `java.packet-displays: true` และ fallback อัตโนมัติเมื่อไม่มี PacketEvents
- **ยกเครื่องระบบเรนเดอร์โมเดล 3D ด้วย WebGL (GUI Studio)**: เปลี่ยนตัวเรนเดอร์ 3D เป็น **Offscreen WebGL** (`DEPTH_TEST` + alpha cutout `discard` + `gl.NEAREST`) แก้กล่องดำโปร่งแสงและหน้าโมเดลกลับด้านใน-นอก, รองรับโครงสร้างกระดูก `.bbmodel` (`outliner` + `groups` + ซ่อน helper bones ของ ModelEngine), รองรับ `display.gui` (`rotZ -> rotY -> rotX` + `rescale`), ตัดภาพ animation strip `.mcmeta` เหลือ Frame 0, แก้การดึงไอคอน/โมเดล ItemsAdder 1.21.4+ (`items/*.json`, `resource.textures`, `graphics.textures`, stem fallback), แสดงผลโมเดล 3D แบบ WebGL สดบน Canvas และเพิ่มปุ่ม **Rebuild 3D Icons** ใน `Plugin Packs…`
- **รองรับ Linux (`.AppImage` & `.deb`) + ระบบเวอร์ชันอัจฉริยะ**: เพิ่มตัวเปิดโฟลเดอร์/ลิงก์แบบ cross-platform (`xdg-open`), ตัวกันจอดำ WebKitGTK บน Wayland+NVIDIA, งาน CI/Release สำหรับสร้างไฟล์ `.AppImage` + `.deb` บน `ubuntu-22.04`, รองรับ Auto-Updater หลายระบบใน `latest.json` (`windows-x86_64` + `linux-x86_64`) และระบบเช็ก bump เวอร์ชันปลั๊กอินเฉพาะตัวที่มีการแก้ไขพร้อมป้าย `Updated`/`Unchanged`

## v1.0.6 (2026-11-27)

### English
- Update `KaizerUI-1.2.1.jar` to match `KaizerHUD Studio 1.0.6` (`KaizerMultiBar` remains `2.2.0`)
- Added full **CraftEngine** support across HUD Studio (BetterHud, MythicHUD & hotbar export with automatic `pack.yml` generation + Java HUD bitmap font importer), GUI Studio (pack host export, Custom Assets scanner, Item Picker CraftEngine tab, and action command preset), and `KaizerUI 1.2.1` (`craftengine:` / `ce:` item reflection & Bedrock custom texture mapping)
- Added unified HUD-style **Placeholders (`PAPI`) Modal** in GUI Studio, live **PAPI Visibility Conditions** across Java & Bedrock (including items/images/models), click **Requirements (`require:`)**, and native **PlayerPoints** (`points:`) & **CoinsEngine** (`currency:`) actions
- Added **Real Persistent Toggle Switches** (`toggleVar` PDC storage + live `togglePapi` sync, separate ON/OFF sprites & actions) across Java, Bedrock, and Studio Preview
- **Silky-smooth Java mouse control**: automatic horizontal pitch recentering via `WrapperPlayServerFacePlayer` so the cursor never gets vertically stuck at `±90°`, plus fixed default Java `ItemDisplay` front-facing orientation (`item-flip: false`)
- **High-suspense Crate Gacha & Multi-Reel Slot Miss**: added configurable `winChance` (`1–100%`), `loseSound`, `loseMessage`, near-miss mismatching reels on 2+ reel slots, Legendary bait neighbors/overshoot/decoy-first flips across Java, Bedrock, and Studio Preview
- Added **Modular Bedrock JSON UI export**, self-contained bundled MCP server, and 3 new suites: **Network RPG Suite** (Pixel OreUI + 3-Path Skill Tree), **Modern Realm Suite**, and **Kaizer Release QA Suite (`/qatest`)**
- Fixed Bedrock missing button/label text starting with `#`, `$`, `@`, or symbols (e.g. `#1 Iron Blade` in scroll lists) and fixed `GS.Model.num(null)` coercion resetting default roulette win chance

### ภาษาไทย
- อัปเดตปลั๊กอิน **`KaizerUI-1.2.1.jar`** ให้เข้าคู่กับ **KaizerHUD Studio 1.0.6** (ส่วน `KaizerMultiBar` ยังเป็น `2.2.0`)
- เพิ่มการรองรับ **CraftEngine** เต็มรูปแบบทั้งฝั่ง HUD Studio (Export ไป `CraftEngine/resources/` สำหรับ BetterHud, MythicHUD และ Hotbar พร้อมสร้าง `pack.yml` อัตโนมัติ + ตัวอ่าน bitmap font `images:`), ฝั่ง GUI Studio (Pack Host Export, สแกนแพ็ก CraftEngine, แท็บเลือกไอเท็ม CraftEngine และ Action Preset) และฝั่งปลั๊กอิน `KaizerUI 1.2.1` (`craftengine:` / `ce:`)
- เพิ่มหน้าต่าง **Placeholders (`PAPI`) Modal** รูปแบบเดียวกับ HUD Studio เข้าใน GUI Studio พร้อม **เงื่อนไขแสดง/ซ่อนด้วย PAPI (`visibility`)** ทั้ง Java และ Bedrock, เงื่อนไขก่อนคลิก **`require:`**, และคำสั่งตัด/ให้เงินในตัวสำหรับ **PlayerPoints** (`points:`) และ **CoinsEngine** (`currency:`)
- เพิ่ม **สวิตช์ Toggle ที่จำค่าจริง (`toggleVar` PDC + ซิงก์ `togglePapi`)** พร้อมรูป/Action แยกสถานะ ON/OFF ทั้งใน Java, Bedrock และ Studio Preview
- **ปรับปรุงเม้าส์ฝั่ง Java ให้ลื่นไหล**: รีเซ็ตมุมก้ม-เงย (`pitch`) อัตโนมัติผ่าน `WrapperPlayServerFacePlayer` ไม่ให้เคอร์เซอร์ค้างกลางจอเวลาชนขอบ `±90°` พร้อมแก้ไอเท็ม `ItemDisplay` ในเกม Java หันหน้าผิดด้านให้หันหน้าถูกต้องแล้ว
- **อัปเกรดมินิเกม Gacha & Slot Machine ให้ลุ้นกว่าเดิม + มีโอกาสพลาดไม่ได้ของ**: ปรับ `Win Chance (%)` (`1–100%`), `Lose Sound`, `Lose Message` ได้ใน Inspector; ตู้ Slot 2 แถวขึ้นไปมีจังหวะแถวท้ายหมุนช้าลุ้นและออกไม่ตรงกันพร้อมหลอกใกล้เคียง; และเพิ่มความลุ้นใน CS:GO / Tease / Flip / Flash ทั้ง Java, Bedrock และ Studio Preview
- ปรับการ **Export Bedrock JSON UI แบบแยกโมดูล**, รวม MCP Server ไว้ในตัวโปรแกรม, และเพิ่มเทมเพลต **Network RPG Suite (Pixel OreUI + 3-Path Skill Tree)**, **Modern Realm Suite**, และชุดทดสอบครบระบบ **Kaizer Release QA Suite (`/qatest`)**
- แก้ปัญหาข้อความปุ่มบน Bedrock หายเมื่อขึ้นต้นด้วย `#` / `$` / สัญลักษณ์ (เช่น `#1 Iron Blade`) และแก้บั๊ก `GS.Model.num(null)` ที่ทำให้ค่าสุ่มเริ่มต้นเพี้ยนเป็น `1%`

## v1.0.5 (2026-11-27)

### English
- Update `KaizerUI-1.2.0.jar` to match `KaizerHUD Studio 1.0.5` (`KaizerMultiBar` remains `2.2.0`)
- Overhauled GUI Studio no-code UX with Visual Action Builder, `{ }` Variable Picker, 3-Tab Properties (`General` / `Actions` / `Effects`), Smart Blocks generator (Shop cards, Menu cards, Qty steppers, Navbars), Layer Lock, and Smart Alignment Guides
- Added 5 Crate Roulette (`roulette`) spin styles (`csgo`, `tease`, `slot_v` with 1–5 vertical casino reels, `flash` random reward shuffling across 3–9 cards, and `flip` multi-card mystery `?` pick & reveal) with auto-frame sizing and Bedrock in-place same-page spin animations
- Added in-page Scrollable & 2D Pannable Viewport (`scroll_area` + `scrollGroup`) across Studio Preview, Java Holograms (mouse wheel + click-drag panning), and Bedrock JSON UI
- Added optional built-in Vault Economy actions (`buy:`, `sell:`, `sellhand:`, `pay:`, `trade:`) alongside full external plugin command compatibility (`player:` / `console:`), parameterized links (`open:menu?k=v`), Interactive Input (`input`), and 3 bundled Complete Template Sets
- Added Bedrock Live Player Armor rendering (`live_player_renderer`), dynamic Bedrock item textures (`slot:*`, `{item_id}`), and Custom Plugin Items & 3D Models (`ItemsAdder`, `Nexo`, `Oraxen`, `ModelEngine 4`, `BetterModel`)
- Fixed Java hologram basis-vector mutation in multi-roulette menus, fixed Bedrock digit/symbol label stripping (`§` prefix) & `keep_ratio: false` on buttons, prevented duplicate tile filenames on export, and expanded the Unified MCP Server (HUD + GUI + Creative Art Engine + Live Bridge)

### ภาษาไทย
- อัปเดตปลั๊กอิน **`KaizerUI-1.2.0.jar`** ให้ตรงกับ **KaizerHUD Studio 1.0.5** (ส่วน `KaizerMultiBar` ยังเป็น `2.2.0`)
- ยกเครื่อง UX ฝั่ง GUI Studio ให้ทำเมนูได้ง่ายโดยไม่ต้องเขียนโค้ด: เพิ่ม **Visual Action Builder**, ตัวเลือกตัวแปร `{ }`, แยก Properties เป็น **3 แท็บ** (`General` · `Actions` · `Effects`), ปุ่ม **Smart Blocks** สร้างการ์ดร้านค้า/การ์ดเมนู/ตัวบวกลบจำนวน/แถบนำทางในคลิกเดียว, ระบบล็อกเลเยอร์ (`🔒`) และเส้นแม่เหล็กจัดแนวอัจฉริยะ
- เพิ่ม **Crate Roulette (`roulette`)** พร้อมลูกเล่นสุ่ม **5 รูปแบบ** (`csgo`, `tease`, `slot_v` เลือก 1–5 แถวแนวตั้งแบบคาสิโน, `flash` สุ่มไอเท็มทุกช่องระหว่างไฟวิ่ง 3–9 ช่อง, `flip` การ์ดคว่ำหน้า `?` 3–9 ใบสุ่มพลิกเปิดรางวัล) ปรับขนาดกรอบอัตโนมัติ และฝั่ง Bedrock หมุนอยู่บนหน้าเดิมโดยไม่สลับหน้า
- เพิ่ม **Scrollable & 2D Map Viewport (`scroll_area` + `scrollGroup`)** เลื่อนสกอร์ล/ลากแผนที่ 2D ได้ทั้งใน Studio Preview, Java Hologram และ Bedrock JSON UI
- เพิ่มระบบ **Vault Economy ในตัวแบบเลือกใช้ได้** (`buy:`, `sell:`, `sellhand:`, `pay:`, `trade:`) คู่กับการสั่งคำสั่งปลั๊กอินภายนอก (`player:`/`console:`), ลิงก์ส่งค่าพารามิเตอร์ (`open:menu?k=v`), ช่องกรอกค่า `input` และชุดเทมเพลตสมบูรณ์ 3 ชุดในโปรแกรม
- รองรับ **เกราะผู้เล่นบน Bedrock (`live_player_renderer`)**, ไอเทมแบบ dynamic (`slot:*`, `{item_id}`), ไอเทม/โมเดล 3D จาก `ItemsAdder`, `Nexo`, `Oraxen`, `ModelEngine 4`, `BetterModel` และอัปเกรด **Unified MCP Server** ครบวงจร
- แก้บั๊ก Java Hologram กองรวมกลางจอเมื่อมีหลาย Roulette, แก้ข้อความขึ้นต้นด้วยตัวเลข/สัญลักษณ์บน Bedrock หายและปุ่มโดนบีบครึ่ง, แก้ชื่อไฟล์ tile ซ้ำตอน Export และจัดตัวอักษรใน Studio Preview ให้อยู่กลางกรอบ

## v1.0.4 (2026-11-26)

### English
- Recommended install: use the v1.0.4 Windows Installer once to unlock one-click In-App Auto-Updates for all future releases
- Update both server plugins (`KaizerMultiBar 2.2.0` and `KaizerUI 1.1.0`) to match v1.0.4
- Switched Bedrock HUD transport to Hidden Title with automatic Multi-Bank overflow (up to 8 banks / ~2,000 bytes) and removed the conflicting Bossbar channel
- Added in-app software updater via GitHub Releases with background check, download progress, and manual Restart & Apply
- Upgraded GUI Studio UI Flow and Link UI with existing-button binding, Confirm popup flow (Yes/No/Back), pagination, arrow labels, and one-click unlink
- Made all sidebars, docks, splitters, code file tree, and split view panels resizable by dragging borders (double-click divider to reset)
- Fixed YAML code preview syntax highlighting, standardized in-app UI to English, and restyled the HUD Wiki to match the graphite dark theme

### ภาษาไทย
- แนะนำให้ติดตั้งเวอร์ชัน `v1.0.4` ผ่านตัวติดตั้ง Windows (`-setup.exe`) เพื่อให้เวอร์ชันถัดไปสามารถกดอัปเดตได้ทันทีผ่านตัวโปรแกรมในแอป (In-App Auto-Updater)
- ปรับเลขเวอร์ชันปลั๊กอินเซิร์ฟเวอร์ทั้งสองตัวเป็น `KaizerMultiBar 2.2.0` และ `KaizerUI 1.1.0` เพื่อให้รู้ได้ง่ายว่าควรอัปเดตให้ครบทั้งหมด
- ถอดช่องทาง Bossbar ที่ชนกับปลั๊กอินอื่นออก ใช้ช่องทาง Hidden Title พร้อมรองรับข้อมูลเกิน 255 ไบต์อัตโนมัติ (Multi-Bank สูงสุด 8 Banks / ~2,000 ไบต์)
- เพิ่มระบบอัปเดตในตัวโปรแกรมผ่าน GitHub Releases (เช็กพื้นหลัง + ปุ่มมุมบนขึ้นเฉพาะตอนมีอัปเดต + หน้าต่างดาวน์โหลดพร้อมหลอด % + กด Restart & Apply)
- อัปเกรด UI Flow & Link UI ใน GUI Studio ให้ผูกกับปุ่มเดิมได้โดยไม่สร้างกล่องเทาซ้อน, รองรับ Confirm flow (`Yes`/`No`/`Back`), Pagination, ป้ายชื่อบนลูกศร, ปุ่ม Unlink และ `+ Ask Confirm`
- เพิ่มการลากยืด-หดขอบทุกหน้าต่างข้างใน HUD Studio และ GUI Studio (ขอบ Dock, เมนู, Tree โค้ด, Split View และเส้นแบ่ง Properties/Layers พร้อมจำขนาดไว้และดับเบิลคลิกเพื่อรีเซ็ต)
- แก้บั๊กไฮไลต์สีไฟล์ `.yml` ใน Code Preview, ปรับข้อความในโปรแกรมเป็นภาษาอังกฤษทั้งหมด และปรับธีมหน้า HUD Wiki เป็น Graphite Dark

## v1.0.3 (2026-11-26)

### English
- Added 5 Modern RPG 2x high-resolution GUI Studio themes (Astral Gold, Crimson Sanctum, Verdant Relic, Glacier Glass, Arcane Velvet)
- Added UI Flow & Connections view, Quick Link navigation, menu history (`back`), and scroll-wheel pagination (`prev-page` / `next-page`)
- Added hover tooltips for buttons, items, player heads, and 3D player models on Java and in GUI Studio preview
- Added client-side lighting for 3D player models, deferred opening reveal, temporary HUD hiding, and click-drag 3D model rotation on Java
- Improved Java cursor responsiveness using direct Netty rotation packets and automatic mouse sensitivity tracking
- Added KaizerUI Java Developer API (`kz.kaizerui.api`) with `MenuOpenEvent`, `MenuClickEvent` (`event:<key>`), `MenuCloseEvent`, per-player placeholders, and dynamic text/item overrides
- Added zero-dependency local MCP Server (`mcp-server/`) with 17 tools and 2 resources for AI-assisted GUI editing
- Added automatic release version syncing and Discord Embed release notifications

### ภาษาไทย
- เพิ่มชุดสี High-Res 2x สไตล์ Modern RPG 5 ชุดใน GUI Studio (Astral Gold, Crimson Sanctum, Verdant Relic, Glacier Glass, Arcane Velvet)
- เพิ่มหน้าต่าง UI Flow & Connections, Quick Link บนปุ่ม, ประวัติย้อนกลับเมนู (`back`) และเลื่อนลูกกลิ้งเมาส์เปลี่ยนหน้า (`prev-page` / `next-page`)
- เพิ่ม Hover Tooltip สำหรับปุ่ม, ไอเทม, หัวผู้เล่น และตัวละคร 3D ทั้งบน Java และในโหมด Preview ของ GUI Studio
- เพิ่มแสงสว่างรอบตัวละคร 3D ฝั่ง client, ชะลอการโชว์โมเดล 3D/ไอเทมให้พร้อม Opening, ซ่อน HUD ชั่วคราวระหว่างเปิดเมนู และหมุนตัวละคร 3D บน Java ด้วยการคลิก-ลาก
- ปรับปรุงความลื่นของเคอร์เซอร์ฝั่ง Java โดยอ่าน rotation packet ตรงจาก Netty พร้อมคำนวณ sensitivity เมาส์อัตโนมัติ
- เพิ่ม KaizerUI Java Developer API (`kz.kaizerui.api`) รองรับ `MenuOpenEvent`, `MenuClickEvent` (`event:<key>`), `MenuCloseEvent`, placeholder รายผู้เล่น และ override ข้อความ/ไอเทมแบบ dynamic
- เพิ่ม Local MCP Server (`mcp-server/`) แบบ zero-dependency (17 tools, 2 resources) สำหรับสร้างและจัดการโปรเจกต์ GUI Studio ผ่าน AI
- เพิ่มระบบซิงก์เลขเวอร์ชันจาก Tag และส่งการ์ดแจ้งเตือน Release เข้า Discord อัตโนมัติ

## v1.0.1 (2026-11-25)

### English
- **Windows Installer + Portable builds:** GitHub Releases now include both the Windows NSIS Installer (`KaizerHUD-Studio_1.0.1_x64-setup.exe`) and the standalone Portable executable (`kaizerhud-portable.exe`).
- **Automatic bilingual Release Notes:** Every tagged release now includes an English/Thai download table explaining what each `.exe` and `.jar` file is for alongside generated commit notes.
- **Streamlined server plugins:** Removed the optional `KaizerMultiBarGeyser` extension; only `KaizerMultiBar` (`2.1.0`) and `KaizerUI` (`1.0.0`) are shipped and maintained.
- **Clearer audience-separated documentation:** `README.md` is now English-only as a clean entry point, while [docs/USER_GUIDE.md](docs/USER_GUIDE.md), [plugins/README.md](plugins/README.md), and [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) separate non-developer setup from developer build instructions (bilingual EN + TH).

### ภาษาไทย
- **เพิ่มตัวติดตั้ง Windows คู่กับตัวพกพา:** หน้า GitHub Releases จะสร้างให้ทั้งไฟล์ติดตั้ง (`KaizerHUD-Studio_1.0.1_x64-setup.exe`) และไฟล์แบบพกพา (`kaizerhud-portable.exe`)
- **คำอธิบายไฟล์ดาวน์โหลดอัตโนมัติ (ไทย + อังกฤษ):** หน้า Release จะแนบตารางอธิบายหน้าที่ของแต่ละไฟล์ (`.exe` / `.jar`) ให้อัตโนมัติทุกครั้งที่อัปเดตเวอร์ชัน
- **ตัด `KaizerMultiBarGeyser` ออก:** เหลือปลั๊กอินที่ต้องใช้งานและดูแลเพียง 2 ตัว คือ `KaizerMultiBar` (`2.1.0`) และ `KaizerUI` (`1.0.0`)
- **แยกเอกสารตามกลุ่มผู้ใช้งาน:** หน้าแรก `README.md` ปรับเป็นภาษาอังกฤษล้วนสำหรับนำทาง และแยกคู่มือผู้ใช้ทั่วไป ([docs/USER_GUIDE.md](docs/USER_GUIDE.md)), ปลั๊กอิน ([plugins/README.md](plugins/README.md)), และนักพัฒนา ([docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)) ออกจากกันอย่างชัดเจน (ไทย + อังกฤษ)

## 2026-11-24 (41) — Import Java HUD: รองรับแพ็กชุดใหม่ 3 ตัว (PrimeHUD v2, SeasonsBossbar, HappyHUD-erocavontic-anime)
- **SeasonsBossbar (`CustomNameplates` boss bar ใหม่ใน `javahud.rs`):**
  - เพิ่ม `Plugin::Nameplates` ตรวจจับ `CustomNameplates/configs/bossbar.yml` (และ `bossbars/*.yml`) ได้ทั้งฝั่ง ItemsAdder และ Oraxen
  - อ่านรูปฟอนต์จาก `font_images` (ItemsAdder) และ `glyphs/*.yml` (Oraxen/Nexo), อ่าน `ascent` ของฟอนต์ `.json` ใต้ `assets/<ns>/font/*.json` (เปิดรับไฟล์ `.json` ของฟอนต์ใน `Vfs`), คำนวณความกว้างเลื่อนเคอร์เซอร์จากคอลัมน์ทึบขวาสุดของ PNG + ระยะเลื่อน `%img_offset_*%` / `%oraxen_[neg_]shift_*%` / `%nexo_[neg_]shift_*%`
  - แตก `%conditionaltext_*%` จาก `ConditionalTextPlaceholders` เป็นรูปที่มี Visibility Condition ตามกฎ (`Spring` / `Summer` / `Autumn` / `Winter`) ซ้อนตรงกรอบเดิมพอดี 0 px และวางข้อความ 2 ช่องตาม `ascent` (`-7`, `-35`)
  - bossbar ที่ดันไปมุมจอสำหรับ GUI scale กว้าง (`%img_offset_440%` ซึ่งจะล้นขอบจอ 480) ถูกยึดเข้ากับ `top_right` / `top_left` อัตโนมัติให้ไม่หลุดขอบจอ และแจ้งเตือน `%nameplates_*%`
- **HappyHUD-erocavontic-anime (`HappyHUD`):**
  - รองรับ action `show` (`effect{e=poison} true show` ฯลฯ) และเงื่อนไข `gamemode{gm=creative,spectator} false hide` (เพิ่มคีย์ `gm`/`g`/`gamemode`/`mode` ใน `parse_cond` + `CondResult::Many` แยกเป็น `!= CREATIVE` และ `!= SPECTATOR`)
  - เรียงลำดับ layer ตอนสร้าง element จากล่างขึ้นบน เพื่อให้หลอดหลัก (`hp-fill`, `food-fill`) ได้ชนิด `hp` / `food` ก่อนหลอดสถานะ (`fill-poison`, `fill-hunger`) ที่ทับอยู่ด้านบน
  - `find_widgets` รองรับ path `pack/minecraft/textures/gui/...` ของ HappyHUD (เจอทั้ง `hotbar.png` และ `widgets.png`) และเตือน `popup/` (เอกพจน์)
- **PrimeHUD v2 (`BetterHud`):**
  - ตัดตัวแปลงชนิด `(number)` / `(string)` / `(boolean)` ออกจากค่าฝั่ง `second` ใน `conditions:` (เช่น `second: "'(number)120'"` → `"120"`) เดิมติดข้อความ `(number)` ไปในค่าเงื่อนไข
  - ข้อความที่วางซ้ำตำแหน่งเดียวกันหลายสีตามเงื่อนไข (`ping`, `tps`, `ram` เขียว/เหลือง/แดง) รวมเหลือข้อความเดียว (Bedrock ซ่อนข้อความด้วยเงื่อนไขไม่ได้ และลดจำนวนข้อความจาก 18 เหลือ 12 ไม่เกินเพดาน 16 ช่อง) ส่วนไอคอน `<image:...>` ข้างหน้าข้อความยังเก็บ Visibility Condition ครบทุกสี
  - ข้ามโฟลเดอร์แคช `BetterHud/build/` และข้าม `hotbar.png` ใสว่างขนาดผิดรูป (`256×56`) ใน `find_widgets` (เลือก `widgets.png` จริงแทน ไม่ error ตอนกด Import) · ปิดติ๊กเริ่มต้นของ HUD `hotbar` เดี่ยวที่ทึบซ้ำกับ `Widgets` เพื่อไม่ให้ทับไอคอนไอเท็มในช่อง hotbar บน Bedrock · แจ้งเตือน `background:` ของข้อความ
- **ไฟล์:** `src-tauri/src/javahud.rs`, `docs/JAVA_HUD_IMPORT.md`, `HANDOFF.md` · **สำรอง:** `_backup_hud_packs3_2026-11-24/`
- **ทดสอบ:** `cargo test --lib` 48 ตัวผ่าน (รวม `real_packs` ครบทั้ง 10 แพ็ก + zip ใน `z_zipbackup` ไม่มี regression)

## 2026-11-24 (40) — Bedrock: ตัว Player Model ใหญ่เท่าในโปรแกรม
- ในเกม paper doll วาดตัวผู้เล่นแค่ ~75% ของความสูงกล่อง (เท้าชิดขอบล่าง, วัดจากภาพในเกม: กล่อง 96 → ตัวสูง ~72) เลยเล็กกว่าในโปรแกรม
- `dollBox()` (Player Model) ค่าเริ่ม: กล่อง doll = ขนาด element ÷ 0.75 และเลื่อนขึ้นครึ่งส่วนที่เพิ่ม (เท้ายังอยู่ขอบล่าง) → 48×96 ได้ doll 64×128 offset (0, −16) · ถ้าตั้ง Doll W/H/X/Y เองยังใช้ค่าที่ตั้ง · Player Head ไม่เปลี่ยน
- ลองในเกมแล้วขนาดพอดี แต่เท้าต่ำกว่าเส้นพื้น ~5 px (มุมกล้องก้ม) → ยกขึ้นอีก 5.5% ของความสูง (`DOLL_LIFT`): 48×96 → offset (0, −21.3)
- **ไฟล์:** `gs_model.js` · **สำรอง:** `_backup_gui_doll_size_2026-11-24/`

## 2026-11-24 (39) — Player Model: Drag to turn (Java + Bedrock แบบหน้า pause)
- **Turn ใหม่ `drag` (Drag to turn)** — แบบ `turnable: true` ของ HexaCore
  - **Java (ปลั๊กอิน):** คลิกที่ตัวผู้เล่น = จับไว้ → ขยับเมาส์ซ้าย/ขวาหมุนรอบตัว (3° ต่อ 1° ของเมาส์, เคอร์เซอร์ค้างอยู่ที่เดิม) → คลิกอีกครั้ง = ปล่อย · Java ไม่ส่งสถานะ "กดค้าง" เลยใช้คลิกจับ/คลิกปล่อย (กดแล้วลากก็ใช้ได้ ปล่อยด้วยอีกคลิก) · ปุ่มที่อยู่ใต้เคอร์เซอร์ยังได้ก่อน · `JavaSession`: `grabbed`, `dragYaw`, `turn()` ใช้ yaw ที่ลาก
  - **Bedrock:** ใช้วิธีเดียวกับตัวผู้เล่นในหน้า pause (`pause_screen.json` ของ Mojang): `input_panel` + `gesture_tracking_button: button.turn_doll` + paper doll `rotation: gesture_x` ผูก `#gesture_delta_source` / `#gesture_mouse_delta_x` → กดค้างแล้วลากหมุนได้ · ใช้กับ Turn = drag / mouse / cursor (Bedrock ตามเมาส์ไม่ได้ จึงเป็นลากแทน) · ทุก Player Model บน Bedrock ได้ `starting_rotation` = Angle และ `camera_tilt_degrees: -10` แบบหน้า pause
  - **Preview (P):** กดค้างที่ตัวแล้วลาก = หมุน ปล่อย = วาง · คลิกเฉย ๆ = จับไว้ (แบบ Java) จนคลิกอีกครั้ง
- เทมเพลต Wardrobe ใช้ `drag` + ข้อความ "Drag to turn" · เทมเพลตได้ Angle จากเทมเพลตจริง (เดิมถูกตั้ง 0 ทับ)
- **ไฟล์:** `JavaSession.java`, `gs_export.js`, `gs_editor.js`, `gs_model.js`, `gs_templates.js`, `gs_template_dialog.js` · **สำรอง:** `_backup_gui_doll_drag_2026-11-24/`
- **ทดสอบ:** คอมไพล์ JavaSession กับ stub ผ่าน · Playwright: Wardrobe → Preview ลาก 120px = yaw 20→−124, คลิกจับ/คลิกปล่อยทำงาน, export Bedrock มี input_panel + gesture_x ไม่มี error · **ยังไม่ได้ลองในเกม** (Bedrock: input_panel ในหน้าฟอร์มเซิร์ฟเวอร์ยังไม่เคยทดสอบ)

## 2026-11-24 (38) — ไอคอน: ทิศตามเกมจริง + สีจาก item definition + banner/shield
- **ทิศ:** รอบ (37) ผมกลับแกน Y เอง (−ry) ทำให้ของที่มีด้านหน้า (furnace, หีบ, หัว, บันได, เตียง) กลับด้าน → ใช้สูตรเดียวกับเกม (`rotationXYZ` มือขวา) ตรวจด้วยกล่องทดสอบสีต่างกันทุกด้าน: ที่ 225° ด้าน north อยู่ขวา east อยู่ซ้าย, texture ไม่กลับข้าง
- **สี:** อ่าน `tints` ของ item definition (1.21.4+): constant (ใบไม้แต่ละชนิด), dye default (หนัง), potion, grass → สุ่มจาก `colormap/grass.png` ตาม temperature/downfall · ไม่มี tints ค่อยเดาตามชื่อ texture แบบเดิม
- **Banner** วาด 3D (เสา/คาน + ผ้าย้อมสีตาม `color` 16 สี) · **Shield** ใช้ `shield_base_nopattern` (ถ้าไม่พบ = รูปแบน)
- `VERSION` = 3 → หน้า Choose an item จะบอกให้กด Download Minecraft assets อีกครั้ง
- **ไฟล์:** `gs_mcrender.js` · **สำรอง:** `_backup_gui_3d_doll_2026-11-24/` (รุ่นก่อนหน้าเก็บใน container) · **ทดสอบ:** กล่องทดสอบ + ของจริง 26.3 ในเบราว์เซอร์ (ใบไม้สีถูก, banner แดง/ขาว), Playwright .jar ทดสอบ ไม่มี error

## 2026-11-24 (37) — ไอคอนบล็อก 3D แบบในกระเป๋า + Player Model 3D หมุนได้ 360° ในโปรแกรม
- **ไอคอนไอเท็ม/บล็อกเหมือนในเกม:** ไฟล์ใหม่ `gs_mcrender.js` อ่าน `assets/minecraft/items/*.json` + models ของเกม แล้ววาดทุกไอเท็มแบบช่องกระเป๋า: บล็อกเป็นลูกบาศก์ 3D (มุม GUI 30/225 ตาม model, แสงบน/ซ้าย/ขวา, สีหญ้า/ใบไม้/น้ำ), ไอเท็มแบนวาดตาม layer
  - ของพิเศษที่เกมวาดด้วยโค้ด: หีบทุกแบบ (รวม ender/copper/christmas), shulker box, หัว (player/zombie/creeper/skeleton/wither/piglin), เตียง (composite หัว+ท้าย) · banner/shield/conduit/pot/trident ยังเป็นรูปแบน
  - รายการใน Choose an item = **id ไอเท็มจริงของเกม** (ไม่มี bed_feet / campfire_log / _top ฯลฯ อีก) แยก Items / Blocks ตามชนิด model · 26.3: 1,657 ชิ้น (บล็อก 869) วาด ~5–12 วิ ครั้งเดียวตอน Download / โหลด .jar
  - เก็บเฉพาะไอคอนที่วาดแล้ว (~2.4 ล้านตัวอักษรใน localStorage) + ชื่อ texture สำหรับ Bedrock · pack ที่มีแต่ texture ยังโหลดได้ (รูปไอเท็มของ pack ทับของเดิม) · ใครโหลดไว้แบบเก่าจะมีข้อความให้กด Download อีกครั้ง
  - ในเกม: Java ItemDisplay (GUI) วาดบล็อก 3D เองอยู่แล้ว · Bedrock ฟอร์มยังเป็น texture แบน
- **Player Model 3D ในโปรแกรม:** วาดสกินเป็นกล่อง (หัว ตัว แขน ขา + ชั้นหมวก/เสื้อ/แขนเสื้อ/กางเกง) แทนภาพหน้าตรงแบน · หมุนตาม **Angle** · เลือก Player Model แล้วมี **ปุ่มกลมใต้ตัว ลากซ้าย/ขวาเพื่อหมุนรอบตัว 360°** (บันทึกเป็น Angle)
  - Preview (P): Turn = spin หมุนเอง, cursor หัวมองตามเมาส์, mouse หมุนตามตำแหน่งเมาส์ ขอบซ้ายถึงขวา = รอบตัว
  - ค่าเริ่ม Angle = 20° (เห็นด้านข้างเล็กน้อย) ทั้งตอนเพิ่มใหม่และในเทมเพลต · รูปตัวอย่างเทมเพลตเป็น 3D ด้วย · Java 3D ปิดอยู่ = แสดงหน้าตรง
- **ปลั๊กอิน:** Turn = mouse หมุนได้ ±180° (เดิม ±150°) และหน้าหันตามฝั่งที่เคอร์เซอร์อยู่ (`JavaSession.turn()`)
- **ไฟล์:** ใหม่ `ui/js/guistudio/gs_mcrender.js` · แก้ `gui.html`, `gs_items.js`, `gs_editor.js`, `gs_templates.js`, `gs_model.js`, `guistudio.css`, `JavaSession.java` · **สำรอง:** `_backup_gui_3d_doll_2026-11-24/`
- **แก้ตามมา:** รอบแรกไฟล์ `gs_mcrender.js` ที่ส่งไปเครื่องเป็นรุ่นเก่า (เห็นด้านในกล่อง ไม่มีด้านบน, กระจก 17 ชิ้นหาย) → ส่งรุ่นถูกใหม่ + `GS.McRender.VERSION` (= 2) เก็บใน `iconVer` ถ้ารูปที่เก็บไว้วาดด้วยรุ่นเก่า หน้า Choose an item จะบอกให้กด Download Minecraft assets อีกครั้ง
- **ทดสอบ:** วาดไอคอนจาก client 26.3 จริงในเบราว์เซอร์ (เทียบด้านหน้า furnace/pumpkin/chest อยู่ซ้ายแบบในเกม) · Playwright: เพิ่ม Player Model, ลากหมุน (Angle 20→92), Preview หมุนตามเมาส์, เทมเพลต Wardrobe, โหลด .jar ทดสอบ → Items 1 / Blocks 3 ไม่มี error · ปลั๊กอินยังไม่ได้ build ใหม่

## 2026-11-24 (36) — Choose an item: แสดงทุกไอเท็ม
- ไม่จำกัด 240 ชิ้นแล้ว: แสดง **ทุกไอเท็ม + ทุกบล็อก** แบ่งหัวข้อ (หัวข้อติดด้านบนตอนเลื่อน) + จำนวน · แท็บ **All / Items / Blocks / Worn** · ค้นหาพิมพ์เว้นวรรคหรือ `minecraft:` ได้
- `catalog()`: รวมเฟรม `compass_00…` เป็น `compass`, ตัด texture ที่ไม่ใช่ไอเท็ม (`_top`, `_side`, `_stage0` ฯลฯ) ออกจากบล็อก · รูปโหลดแบบ lazy
- หน้าต่างกว้างขึ้น (xwide), ช่องเล็กลงให้เห็นต่อแถวมากขึ้น
- **ไฟล์:** `gs_items.js`, `guistudio.css` · **สำรอง:** `_backup_gui_item_picker_2026-11-24/` · **ทดสอบ:** Playwright กับ .jar ทดสอบ 2,163 รูป (แสดง 1,704 ช่อง, แท็บ/ค้นหา/เลือก ใช้ได้)

## 2026-11-24 (35) — เทมเพลตใช้ไอเท็มจริงแทนไอคอนวาด
- ปุ่ม/การ์ดในเทมเพลตที่ใส่ไอคอน `minecraft:…` จะไม่วาดไอคอนลงรูปปุ่ม แต่ได้ **element Item ซ้อนอยู่บนปุ่ม** (`_item` → `build()` แตกเป็น Item) — Java = ไอเท็มจริง, Bedrock = texture ของเกม
  - Main Menu: ender_pearl / emerald / name_tag / gold_ingot / compass / redstone · Shop: diamond, gold_ingot, iron_sword, golden_apple, diamond_pickaxe, ender_pearl, nether_star, totem_of_undying (ราคา/คำสั่ง give ตามไอเท็ม) · Warps: compass, iron_sword, emerald, wheat, iron_pickaxe, ender_eye · Servers: diamond_pickaxe, heart_of_the_sea, fire_charge · Profile: แถวละไอเท็ม (name_tag, experience_bottle, gold_nugget, iron_sword, bone) · Daily Rewards: bread → nether_star
  - ไอคอนวาดยังใช้ที่ปุ่ม Close/Back/Yes/No, สเตตัสของ Character/Duel
- หน้าต่างเทมเพลต: ถ้ายังไม่มีรูปไอเท็ม มีลิงก์ **download Minecraft assets** ในหน้าต่างเลย
- รูปไอเท็มที่มีหลายเฟรม (compass, clock) ใช้ `_00` · พรีวิวแทน `%statistic_deaths%`
- **ไฟล์:** `gs_templates.js`, `gs_template_dialog.js`, `gs_items.js`, `gs_editor.js` · **สำรอง:** `_backup_gui_real_items_2026-11-24/`
- **ทดสอบ:** 14 layout × 23 kit (322 หน้า, Item 1,495 ชิ้น) ไม่ล้น/ไม่ซ้ำชื่อ, Playwright Shop / Main Menu / Profile (ชุดสี Midnight)

## 2026-11-24 (34) — Download Minecraft assets + ชุดสี Flat + เทมเพลต Wardrobe (outfits)
- **Download Minecraft assets** (Insert → Download Minecraft assets… / ปุ่มในหน้าต่าง Choose item…): ทำแบบเดียวกับ GameUI Editor ของ HexaCoreDev — `piston-meta.mojang.com/.../version_manifest_v2.json` → version json → `downloads.client.url` (.jar ของเวอร์ชันล่าสุด ~40 MB ครั้งเดียว) → แตกใน JS → เก็บรูป item/block (≤32px) + skin Steve/Alex ใน localStorage · ทดสอบจริงใน browser: Minecraft 26.3, item 831 + block 1300 รูป, skin `entity/player/wide/steve.png` ~2 วิ · ไม่ใส่ texture ลง export
- **หัว/ตัวผู้เล่นในโปรแกรมใช้ skin Steve จริงของเกม** (`GS.Items.skinArt`) เมื่อโหลด assets แล้ว (ยังไม่โหลด = รูปแทนเดิม) — ทั้ง canvas และพรีวิวเทมเพลต
- **ชุดสี Flat 5 ชุด** (Midnight, Carbon Red, Jade, Dusk Violet, Amber Line): พื้นสีเดียว + เส้นขอบ 1px มุมตัด, หัวเรื่องชิดซ้าย + เส้นคั่น, ปุ่มหลักสี / ปุ่มรอง (Close/Back, การ์ด) สีเข้ม — ใช้ได้กับทุก layout (`flatKit`, `flatBox`, `kit.flat` ใน panel/well/button/rimWell)
- **เทมเพลตใหม่ Wardrobe (outfits)** แบบตัวอย่างของ HexaCoreDev: ชื่อเมนูซ้าย + `%player_name%` ขวา, เวทีตัวผู้เล่น 3D, Hats / Capes / Pets / Emotes, Close · ตัวผู้เล่นใช้ **turn: mouse** = หมุนตัวตามเคอร์เซอร์ซ้าย-ขวา (±150°) — ใหม่ใน Properties + `JavaSession.turn`
- รวม **14 layout × 23 kit** (322 หน้า ไม่มีชิ้นล้น)
- **ไฟล์:** `gs_items.js`, `gs_templates.js`, `gs_editor.js`, `gs_model.js`, `gs_shell.js`, `gui.html`, `guistudio.css`, KaizerUI `JavaSession.java` · **สำรอง:** `_backup_gui_assets_flat_2026-11-24/`
- **ทดสอบ:** ดาวน์โหลดจริงจาก Mojang ใน browser pane, Playwright (เทมเพลต outfits ทุก kit, flat shop/leaderboard/wardrobe), ปลั๊กอิน compile กับ stub · ยังไม่ได้ลองใน exe/ในเกม

## 2026-11-24 (33) — Player Model 3D (Mannequin) + element Item (ไอเท็มจริงจากเกม) + เทมเพลต Wardrobe
- **Player Model บน Java = ตัวผู้เล่น 3D จริง** (แบบ NPC mirror ของปลั๊กอินอื่น): entity **Mannequin** (1.21.9+) ใน `ModelPart.java` — skin ของใครก็ได้ (`ResolvableProfile`, client โหลด skin เอง), **ใส่ชุดเกราะ/ของในมือของผู้เล่นคนนั้น** (`outfit: own`, อัปเดตทุก refresh และหลังกดปุ่ม 3 tick), ท่า standing/crouching, หมุน `turn: spin` / มองตามเคอร์เซอร์ `cursor`, มุม `angle` · ขนาดพอดีกล่อง (โมเดล 0.9375 × 1.875 บล็อก × attribute SCALE) วางหน้าเมนูเล็กน้อย · เห็นคนเดียว · เซิร์ฟเก่า/`java.models-3d: false`/ติ๊ก Real 3D ออก = แบบแบน (pixel) เหมือนเดิม · ⚠ แสงตามจุดที่ยืน (ถ้ำ/กลางคืนมืด)
- **element Item (K)**: `item` = `minecraft:…` / `itemsadder:ns:id` / `nexo:id` / `oraxen:id` / `slot:head|chest|legs|feet|hand|offhand` (ของที่ผู้เล่นใส่/ถือ) + placeholder · Enchant glint · Look: inventory (GUI) / 3D · Spin
  - Java: `ItemDisplay` ของจริง (`Items.java`, ปลั๊กอิน item ผ่าน reflection ไม่ต้อง depend) แบบ flat ถูกบีบแบนให้อยู่หน้าเมนู · config `java.item-flip` ถ้าเห็นด้านหลัง
  - Bedrock: texture ของเกมเอง `textures/items/<ชื่อ>` (ตารางชื่อที่ต่างจาก Java เช่น golden_* → gold_*, cooked_beef → beef_cooked) หรือใส่ Bedrock texture เอง · slot:/ไอเท็มปลั๊กอิน = ไม่แสดงบน Bedrock
- **รูปไอเท็มในโปรแกรม** (`gs_items.js` ใหม่): หน้าต่าง **Choose item…** ค้นหา + โหลดรูปจากไฟล์ของผู้ใช้เอง — `.jar` ของเกม (`%APPDATA%\.minecraft\versions\<ver>\<ver>.jar`) / resource pack `.zip` / โฟลเดอร์ (อ่าน zip ใน JS ด้วย DecompressionStream, ย่อ ≤32px, เก็บใน localStorage) — **ไม่ฝัง texture ของ Mojang ในโปรแกรม**
- **เทมเพลต:** ใหม่ **Wardrobe** (ปุ่มชุดเกราะ 4 ส่วน × leather…netherite + ถอด → `console:item replace entity %player_name% armor.<slot> with …`, ตัว 3D หมุน, ข้อมูลผู้เล่น) · Character: ตัว 3D มองตามเคอร์เซอร์ + ช่องเกราะ/มือแสดงของที่ใส่จริง (`slot:`) · รวม 13 layout × 18 kit
- **ไฟล์:** UI `gs_items.js` (ใหม่), `gs_model.js`, `gs_editor.js`, `gs_export.js`, `gs_shell.js`, `gs_templates.js`, `gs_template_dialog.js`, `gui.html`, `guistudio.css` · KaizerUI `ModelPart.java`, `Items.java` (ใหม่), `JavaSession.java`, `MenuDef.java`, `KaizerUIPlugin.java`, `resources/config.yml` (`item-flip`, `models-3d`), `plugin.yml` (softdepend ItemsAdder/Nexo/Oraxen), `pom.xml` (**paper-api 1.21.11** สำหรับ Mannequin)
- **สำรอง:** `_backup_gui_items_mannequin_2026-11-24/`
- **ทดสอบ:** Playwright (เพิ่ม Item + โหลด .jar ปลอม 26 รูป + เลือก, เก็บข้ามการเปิดใหม่, เทมเพลต Wardrobe/Character, export yml/Bedrock texture), ทุก layout × kit ไม่ล้น, ปลั๊กอิน compile `-Xlint:all` กับ stub ตามลายเซ็นจริง (Paper 1.21.11 javadoc) · **ยังไม่ได้ build ด้วย Maven และยังไม่ได้ลองในเกม** — จุดที่ต้องดู: ทิศ Mannequin/ItemDisplay, ขนาดตัว 3D, แสง, `paper_doll_renderer` ใน form

## 2026-11-24 (32) — GUI Studio: element Player Head / Player Model (วิธีเดียวกับ HUD)
- **element ใหม่** `player_head` (H) / `player_model` (L) — Insert, tool strip, Properties: **Whose skin** (`%player_name%` = คนที่เปิดเมนู หรือชื่อ / placeholder เช่น ajLeaderboards), Hat layer, Bedrock Doll W/H/X/Y (เว้นว่าง = คำนวณจากขนาด) · ในโปรแกรมแสดงรูปแทน `img/player_head.png` (ของ HUD) / `img/player_model.png` (ใหม่) · หัว/ตัวของคนอื่นมีกรอบประเหลือง
- **Bedrock** (เหมือน `codegen.rs` ของ HUD): `custom` `paper_doll_renderer` ใน panel — หัว = clip + doll 75×205 @ (1,18) ต่อกล่อง 35×31 (ปรับตามขนาด), ตัว = doll เต็มกล่อง · **คนอื่น = Steve** ตัดจาก `textures/entity/steve` ของเกมเอง (หน้า + hat / ทั้งตัว 7 ชิ้น) · ย่อ 640→480 ย่อ doll ด้วย · ⚠ ต้องลองในเกมว่า paper doll ใช้ใน server form ได้
- **Java** (แบบ BetterHud `heads`): font `<ns>:kz_skin` = pixel ขาว 1×1 แถวละ glyph (U+E000+r, ascent 1−r) + space −1/−8/−16/+1 · KaizerUI `Skins.java` โหลด skin (profile ของคนออนไลน์ / Mojang ตามชื่อ, cache 10 นาที) แล้วสร้างข้อความสีตาม skin: หัว 8×8 (+hat), ตัว 16×32 ด้านหน้า (แขน slim 3px, skin เก่า 64×32 ใช้ด้านขวากลับด้าน, jacket/sleeve/pants) · Steve ระหว่างรอ/ไม่มี skin · ชื่อจาก placeholder เปลี่ยน → โหลด skin ใหม่ตอน refresh · Motion ใช้ได้
- `MenuDef`: `PLAYER_HEAD` / `PLAYER_MODEL`, `player`, `hat`, studio `skin-font` · `JavaSession.playerPart/showSkin` · `/kui reload` ล้าง cache
- **เทมเพลตชุดผู้เล่น 5 layout** (Leaderboard, Friends, Character, Party, Duel — ใช้ได้ทั้ง 18 kit) ใช้ element จริงแทนรูป Steve ที่วาด (ลบ `skinArt/drawHead/drawBody` ออกแล้ว) · พรีวิวเทมเพลต/canvas แทนค่า placeholder ตัวอย่าง (ajLeaderboards ฯลฯ)
- **ไฟล์:** `gs_model.js`, `gs_editor.js`, `gs_export.js`, `gs_shell.js`, `gs_templates.js`, `gs_template_dialog.js`, `gui.html`, `guistudio.css`, `img/player_model.png` (ใหม่), KaizerUI `Skins.java` (ใหม่), `MenuDef.java`, `JavaSession.java`, `KaizerUIPlugin.java`
- **สำรอง:** `_backup_gui_templates_players_2026-11-24/`, `_backup_gui_player_elements_2026-11-24/`
- **ทดสอบ:** Playwright (เพิ่ม H/L, Properties, เทมเพลต Leaderboard/Character, export: `kz_skin.json`, paper doll 3, Steve), template 12 layout × 18 kit ไม่ล้น, `Skins` + `MenuDef` compile กับ stub และเทสต์วาง pixel (Steve/skin 64×64/slim/64×32 ตรงทุกจุด, ความกว้างบรรทัด = W) · JavaSession ยังไม่ได้ compile เต็ม (ไม่มี stub ครบ) · **ต้อง build ปลั๊กอินใหม่ + export ใหม่ + ลองในเกม**

## 2026-11-24 (31) — เอา Action bar ออก เหลือ Boss bar / Title
- ผลทดสอบ (30) ยืนยันว่า pack อ่านอะไรใน control ของ action bar ไม่ได้ จึงแยกข้อมูลจาก action bar ของปลั๊กอินอื่นไม่ได้ → **เอาตัวเลือก Action bar ออก** (ผู้ใช้ตัดสินใจ)
- `codegen.rs`: `HudChannel` เหลือ `Bossbar` / `Title` (`hudChannel: "actionbar"` ของโปรเจกต์เก่า → Bossbar), ลบ store/probe/data panel ของ action bar, Debug text ใช้กับ Title (บรรทัดเหลือง `in` / `saved`)
- UI: ลบ radio Action bar, `HUD_CHANNELS = ['bossbar','title']`
- KaizerMultiBar: `ChannelBarStrategy` เหลือ `TITLE` (`channel: actionbar` → bossbar + warning), ลบโค้ด action bar — **ไม่จำเป็นต้อง build ใหม่** (jar 2.1.0 เดิมใช้กับ title ได้เหมือนกัน)
- ทำงานบนเครื่อง desktop-o8a0sed ที่ `02-Convert\JsonUIMaker\desktop` (สำเนาเดียวกับ `01-Convert\desktop`)
- **สำรอง:** `_backup_remove_actionbar_2026-11-24/` · `cargo test` 26 ตัวผ่าน

## 2026-11-23 (30) — ทดสอบช่องทางในเกม + หลอด (bar) ที่มีเงื่อนไขไม่เคยขึ้น
- **ผลทดสอบในเกม:** **Title ใช้ได้** (HUD ขึ้น, `/title @s title hello` ขึ้นปกติและ HUD ไม่หาย) · **Action bar ใช้ไม่ได้:** pack อ่านอะไรที่อยู่ใน control ของ action bar ไม่ได้เลย (probe ค่าคงที่ `LIT` ก็ว่าง, `R=ROOT` นอก action bar อ่านได้) — `$actionbar_text` ใช้ได้แค่ข้างในตัวมันเอง (`T=` ขึ้น) จึงเก็บข้อมูลแยกจาก action bar ของปลั๊กอินอื่นไม่ได้
- **Export → Debug text** (เฉพาะ Action bar / Title, ไม่จำค่า): บรรทัดเหลืองบนจอ `in:` / `saved:` (+ probe R/L/V/B/D/T ของ action bar) และไม่ซ่อน title / action bar ของเกม — project field `hudChannelDebug`
- **Action bar:** data panel ย้ายไปอยู่ใน `hud_actionbar_text` ของเกม (modifications) แทน factory ของเราเอง (ก็ยังอ่านไม่ได้ตามข้างบน)
- **บั๊กเดิม (ทุกช่องทาง รวม Boss bar):** หลอดที่มี Visibility Condition ไม่เคยขึ้น — `codegen.rs` เอา expression ของเงื่อนไขทั้งก้อนไปใส่ในเครื่องหมาย `'…'` เหมือนเป็นข้อความ (ตั้งแต่ (8)) → แก้เป็น `(ระดับหลอด) and (เงื่อนไข)` · และ element ที่ไม่มีฟิลด์ `visibilityPapi` ได้เงื่อนไขปลอม `undefined == ''` (หลอดเลยต้องมี marker ที่ปลั๊กอินไม่เคยส่ง) → ถือว่าไม่มีเงื่อนไข
- ต้อง export .mcpack **และ** config.yml ใหม่ · เทสต์ใหม่ `bar_visibility_expressions`, `debug_overlay_keeps_vanilla_visible` (`cargo test` 26 ตัวผ่าน)
- **สำรอง:** `_backup_hudchannel2_2026-11-23/`, `_backup_hudchannel3_…`, `_backup_hudchannel4_…`

## 2026-11-23 (29) — HUD: เลือกช่องทางส่งข้อมูล Bedrock (Boss bar / Action bar / Title)
- **Export → Bedrock data channel:** Boss bar (เดิม, ค่าเริ่ม) / **Action bar** / **Title** — เก็บกับโปรเจกต์ (`hudChannel`) และ config.yml ได้ `bossbar.channel` ตรงกันอัตโนมัติ
- **Pack (`codegen.rs` `apply_hud_channel`):** Action bar / Title อ่านข้อความเดิมจาก panel `kz_hud_store` ที่จำข้อความล่าสุดที่มี prefix ของเรา (เทคนิค Preserve Title Texts) แทน `boss_bars` → HUD ไม่หายเมื่อปลั๊กอินอื่นส่ง title/action bar · ซ่อน title/action bar ของเราใน vanilla · ไม่ยุ่ง bossbar ของปลั๊กอินอื่นแล้ว (ไม่ใส่ override bossbar และ texture bar ใส) · Boss bar = output เหมือนเดิมทุก byte
- **KaizerMultiBar 2.1:** `ChannelBarStrategy` ส่งข้อความเดียวกับ bossbar (`CombinedBarStrategy.buildTitle`) ทาง action bar / title เฉพาะตอนข้อมูลเปลี่ยน + ทุก `channel-resend-ticks` (100) + join/respawn/เปลี่ยนโลก · `/kzbos` ใช้ได้ · ไม่เปิด PacketEvents priority ตอนไม่ใช้ bossbar
- **ต้อง build ปลั๊กอินใหม่ (2.1.0) และ export pack + config.yml ใหม่** · รายละเอียด + จุดที่ต้องดูในเกม: `docs/HUD_CHANNEL.md`
- **ไฟล์:** `codegen.rs`, `export.rs`, `ui/index.html`, `ui/js/{export,app,api,auth,codeview}.js`, KaizerMultiBar: `KaizerMultiBarCore.java`, `bar/BossBarManager.java`, `bar/strategy/{BarRenderStrategy,CombinedBarStrategy,ChannelBarStrategy(ใหม่)}.java`, `resources/{config,plugin}.yml`, `pom.xml` (2.1.0), `plugins-tool/README.md`
- **สำรอง:** `_backup_hudchannel_2026-11-23/`
- **ทดสอบ:** `cargo test --lib` (harness codegen+export) 24 ตัวผ่าน, `javac -Xlint:all` กับ stub ผ่าน, Playwright หน้าต่าง Export (เลือก/จำค่า/ส่ง `hudChannel`) · **ยังไม่ได้ทดสอบในเกม**

## 2026-11-23 (28) — Bedrock มีขนาดของตัวเอง (ย่อให้พอดีอัตโนมัติ)
- หน้าเมนูที่ใหญ่กว่า 480 × 270 ถูกย่อ **เฉพาะฝั่ง Bedrock** ตอน export (`bedrockScale`, `scaledMenu`, `scaledClips` ใน `gs_export.js`): ตำแหน่ง/ขนาด/ขนาดตัวหนังสือ/ระยะ animation × k (640×360 → 75% = 480×270) · Java ใช้ขนาดเดิม
- เอาคำเตือน "ใหญ่เกิน Bedrock" ออก · มุมมอง Bedrock ในโปรแกรมบอก "shown at 75% (480 × 270)" · ชื่อ preset: 640 × 360 — default
- **ไฟล์:** `gs_export.js`, `gs_model.js`, `gs_editor.js`

## 2026-11-23 (27) — ขนาดหน้าเริ่มต้น 640 × 360
- โปรเจกต์ใหม่ / หน้าใหม่ = 640×360 + Full screen (`DEFAULT_W/H` ใน `gs_model.js`) · New Menu Page ใช้ขนาดของหน้าปัจจุบัน
- เทมเพลต (ออกแบบที่ 320×180) วางกลางหน้า 640×360 ขนาดเท่าเดิม ไม่ขยาย · Replace ใช้ขนาดหน้าปัจจุบัน
- **ไฟล์:** `gs_model.js`, `gs_template_dialog.js`

## 2026-11-23 (26) — เอาคำถาม "ขยาย 2×" ตอนเปลี่ยน Size preset ออก
- ผู้ใช้ต้องการให้ของในหน้าขนาดเท่าเดิมเสมอ → เปลี่ยน Size preset แล้วของแค่เลื่อนไปอยู่กลางหน้า ไม่ถาม ไม่ขยาย
- **ไฟล์:** `gs_editor.js`

## 2026-11-23 (25) — Full screen เป็นค่าเริ่มต้น + เตือนเมื่อหน้าเมนูตั้งไม่เหมือนกัน
- เมนูใหม่ (และ New Menu Page) เปิด Full screen เป็นค่าเริ่มต้น (หน้าใหม่ใช้ค่าเดียวกับหน้าปัจจุบัน) · เลือก Size preset ไม่แอบเปิด Full screen เองแล้ว
- ถ้ามีบางหน้าเป็น Full screen แต่บางหน้าไม่ใช่:
  - หน้าที่ต่างมี ⚠ ในรายการ Menus
  - Properties ของหน้านั้นมีกล่องเตือน + ปุ่ม "Make this page full screen" / "All pages full screen"
  - ตอน Export มีคำเตือน (validate)
- ชื่อ Size preset ใหม่: 320×180 big pixels · 400×225 · 480×270 recommended (Java + Bedrock) · 640×360 fine detail (too big for Bedrock)
- **ไฟล์:** `gs_model.js`, `gs_editor.js`, `guistudio.css`

## 2026-11-23 (24) — `/kui fov reset` + ข้อความ FOV ที่ไม่ชวนเข้าใจผิด
- ผู้ใช้ตั้ง `/kui fov 110` (ค่าใน Options) แล้วเมนูใหญ่เกินจอมาก — ขนาดที่ได้จริงตรงกับ FOV ประมาณ 90 ไม่ใช่ 110 จึงไม่ควรบอกให้ "ใส่ค่า FOV ของตัวเอง" ตรง ๆ
- ข้อความ hint ใหม่: "เมนูใหญ่/เล็กไป → `/kui fov <ตัวเลข>` ตัวเลขมาก = เมนูใหญ่" · `/kui fov` เฉย ๆ บอกค่าปัจจุบัน · **`/kui fov reset`** กลับไปค่า default ของเซิร์ฟ (70)
- **ไฟล์:** `KuiCommand.java`, `KaizerUIPlugin.java`, `resources/config.yml`

## 2026-11-23 (23) — Full screen: เคอร์เซอร์ไปได้ทั้งจอ + ขยายเนื้อหา 2× ตามหน้า
- **อาการ:** เปิด Full screen แล้วเคอร์เซอร์ไปได้แค่กรอบกลางจอ (~75% ของจอ)
- **สาเหตุ:** (1) เคอร์เซอร์ถูกจำกัดในกรอบหน้าเมนู (640×360) เสมอ (2) ปลั๊กอินคิดขนาดเมนูจาก FOV 70 (เกมไม่ส่ง FOV มาให้เซิร์ฟ) ถ้าผู้เล่นตั้ง FOV กว้างกว่า หน้าเมนูก็เล็กกว่าจอ
- **แก้ (ปลั๊กอิน):** เมนู Full screen ให้เคอร์เซอร์ไปได้ทั้งจอที่คำนวณจาก FOV (`minX..maxX`, `minY..maxY` ใน `JavaSession`) ไม่ใช่แค่กรอบเมนู · ยังต้องตั้ง `/kui fov <ค่า FOV ของตัวเอง>` ให้ตรง เมนูจึงเต็มจอจริง
- **แก้ (GUI Studio):** เปลี่ยน Size preset เป็น 2× / 3× ของเดิมพอดี (เช่น 320×180 → 640×360) จะถามว่าขยายทุกชิ้นตามด้วยไหม (ตำแหน่ง, ขนาด, ขนาดตัวหนังสือ ×k — pixel art ยังคม)
- **ไฟล์:** `JavaSession.java`, `gs_editor.js`

## 2026-11-23 (22) — หน้าตา GUI Studio ให้เป็นชุดเดียวกับ HUD editor
- **สาเหตุที่ดูต่างกัน:** HUD โหลด `style.css` ก่อน `shell.css` ซึ่งมี reset (`* { margin:0; padding:0; box-sizing:border-box }`) แต่ `gui.html` ไม่มี → ปุ่ม/แถบ/แผงสูงกว่า ฟอนต์และระยะไม่ตรง
- **แก้:** ใส่ reset ชุดเดียวกันใน `guistudio.css` → ขนาดตรงกับ HUD แล้ว (title bar 32, options bar 38, tool strip 44, dock 340, status bar 24)
- เพิ่มแถบแท็บเอกสารแบบ HUD (ชื่อโปรเจกต์ + จุดยังไม่บันทึก) และย้าย **Java / Bedrock** ไปอยู่ตรงนั้นแบบเดียวกับ Canvas / Code / Split ของ HUD + ข้อมูลขนาดด้านขวา
- พื้นหลัง canvas (pasteboard ลายตาราง) และกรอบหน้าจอ (ขอบดำ + เงา) เหมือน HUD แทนลายเฉียง + เส้นประฟ้า
- แท็บ Menus / Properties / Layers มีไอคอนแบบ HUD · ปุ่ม Guide (?) ล่างสุดของ tool strip · title "— KaizerHUD Studio" · status bar แสดงขนาด GUI
- **ไฟล์:** `gui.html`, `guistudio.css`, `gs_shell.js`, `gs_editor.js`

## 2026-11-23 (21) — ซูมด้วยลูกกลิ้งเมาส์ + เลื่อนจอ
- **ลูกกลิ้ง = ซูม** ตรงจุดที่เมาส์ชี้ (จุดใต้เมาส์อยู่ที่เดิม) · Shift+ลูกกลิ้ง = เลื่อนซ้าย-ขวา · Ctrl +/− และปุ่มซูม = ซูมรอบกลางจอ
- **เลื่อนจอ:** กด Space ค้างแล้วลาก หรือกดลูกกลิ้ง (ปุ่มกลาง) ค้างแล้วลาก
- รอบหน้าเมนูมีพื้นที่ว่างครึ่งจอทุกด้าน จึงซูมเข้าที่ขอบ/มุมได้ · Fit (Ctrl+0) จัดหน้าไว้กลางจอ
- **ไฟล์:** `gs_editor.js`, `gs_shell.js`, `guistudio.css`

## 2026-11-23 (20) — ขอบ Shape 2D เบลอ: ต้นเหตุคือเงา
- **สาเหตุ:** "Soft shadow" ของ 2D ใช้ `shadowBlur` / `shadowOffset` ของ canvas ซึ่ง **ไม่โดน scale** → พอวาดละเอียด 4–16× เงากลายเป็นวงฟุ้งบาง ๆ รอบขอบทุกด้าน ดูเหมือนขอบเบลอ (และเงาเปิดอยู่เป็นค่าเริ่มต้น เพราะใช้ค่าเดียวกับ Drop shadow ของ Pixel)
- **แก้:** 2D มีสวิตช์ของตัวเอง `soft` (ปิดเป็นค่าเริ่มต้น) · ขนาดเงาคูณ res · offset มากกว่า blur จึงไม่ล้นขอบบน/ซ้าย · รูปเก่าที่มี `shadow` ยังมีเงา (แบบใหม่) — กด Edit shape แล้วเอา Soft shadow ออก/Apply เพื่ออัปเดตรูปที่ export
- **ไฟล์:** `gs_assets.js`

## 2026-11-23 (19) — Shape 2D / Icon smooth คมทุกระดับซูมในโปรแกรม
- ในโปรแกรม รูปที่ทำจาก Shapes 2D / Icons Smooth ถูกวาดใหม่ตามระดับซูม (× ความละเอียดจอ, สูงสุด 16×) จึงคมเหมือน vector ไม่เบลอตอนซูมเข้า (`Editor.liveArt`, มี cache) — เฉพาะการแสดงผล รูปที่ export ยังเป็นตาม Detail ของ element
- **ไฟล์:** `gs_editor.js`, `gs_assets.js` (`o.res` บังคับความละเอียดตอนวาด)

## 2026-11-23 (18) — รูปเนียน (Detail 2–8×) + รูปที่ขอบขวาใสไม่เบี้ยวแล้ว
- **ทำไมของ NxGui เนียน:** เขาวาดรูปละเอียดกว่าขนาดที่แสดง ส่วนของเราเดิมวาดรูป 1 pixel ต่อ 1 GUI px เสมอ (วงกลม 32 px = 32 จุด พอขยายบนจอเลยเป็นขั้นบันได)
- **แก้:** element รูป/ปุ่มมี **Detail in game** 1× / 2× / 4× / 8×
  - Java: texture ของ glyph ใหญ่ขึ้น d เท่า แต่ `height` ใน font เท่าเดิม → เกมย่อลงมา ได้ขอบเนียน (pack ใหญ่ขึ้น, 1 glyph ≤ 256 px จริง → 4× = ชิ้นละ ≤ 64 GUI px, validate เตือนถ้ารูปใหญ่ถูกตัดเกิน 6 ชิ้น)
  - Bedrock ใช้รูปตามจริงอยู่แล้ว
  - Shape 2D / Icon แบบ Smooth วาด 4× เป็นค่าเริ่มต้น (เลือก 1/2/4/8 ได้), Pixel ยังเป็น 1× · ในโปรแกรมแสดงแบบเนียนเมื่อ Detail > 1
  - รูปเก่าที่ทำไว้: กด **Edit shape… → Apply** เพื่อวาดใหม่แบบละเอียด · รูปที่ import เอง (เช่นรูปถ่าย) ตั้ง Detail 4× ได้
- **Java: รูปที่ด้านขวาโปร่งใสจะเลื่อนไปทางขวา** (เกมวัดความกว้าง glyph ถึงคอลัมน์สุดท้ายที่มีสี แล้ว TextDisplay จัดกึ่งกลางตามนั้น) → ใส่จุด alpha 1/255 ที่คอลัมน์ขวาสุดของทุก glyph (มองไม่เห็น เพราะ shader ทิ้ง alpha < 10%)
- หน้าต่าง Shapes & Icons: พิมพ์ช่องกว้างแล้วคลิกช่องสูงต่อ ช่องไม่หลุดแล้ว
- **ไฟล์:** `gs_assets.js`, `gs_editor.js`, `gs_export.js`, `gs_model.js`, `guistudio.css`

## 2026-11-23 (17) — เลือกหลายชิ้นแล้วย้ายพร้อมกัน (แบบ HUD editor)
- **เลือกหลายชิ้น:** Ctrl/Shift + คลิก (canvas หรือ Layers), ลากกรอบบนที่ว่าง (box-select, Ctrl/Shift = เพิ่ม), Ctrl+A ทั้งหมด, Shift+คลิกใน Layers = เลือกช่วง, Esc = ยกเลิก
- ลากชิ้นไหนก็ได้ = ย้ายทั้งกลุ่ม (snap ตามชิ้นที่จับ) · ลูกศร = ขยับทั้งกลุ่ม · Del / Ctrl+D / Ctrl+C / Ctrl+V / ขึ้น-ลง layer ทำกับทุกชิ้น
- คลิกเฉย ๆ (ไม่ลาก) ที่ชิ้นหนึ่งในกลุ่ม = เหลือชิ้นนั้นชิ้นเดียว
- แผง Properties ตอนเลือกหลายชิ้น: X/Y ของกลุ่ม, จัดแนว ซ้าย/กลาง/ขวา/บน/กลาง/ล่าง, เว้นระยะเท่ากัน ↔ ↕, กลางหน้า, กว้าง/สูงเท่าชิ้นหลัก, Motion ทีเดียวทุกชิ้น + "Delay between each" ให้โผล่ทีละชิ้น, ซ่อนทั้งหมด
- canvas: กรอบบางรอบทุกชิ้น, ชิ้นหลักกรอบหนา, กรอบประรอบทั้งกลุ่ม
- **ไฟล์:** `gs_editor.js`, `gs_shell.js`, `gui.html`, `guistudio.css`

## 2026-11-23 (16) — Shapes & Icons, Bedrock ไม่มีแถบมืดแล้ว
- **Shapes (S):** 15 รูปทรง (สี่เหลี่ยม, มุมมน, วงกลม, วงแหวน, สามเหลี่ยม, ข้าวหลามตัด, 5/6/8 เหลี่ยม, ดาว, หัวใจ, บวก, ลูกศร, chevron, เส้น)
  - **Pixel:** 1 px = 1 px ในเกม, ramp 6 เฉด (ชุดสีเดียวกับเทมเพลต หรือสร้างจากสีเดียว), ขอบดำ, นูน/บุ๋ม/แบน, จุดแสง, เงา 1 px
  - **2D:** ขอบเนียน, สีเดียว/ไล่สี, ความทึบ, เส้นขอบ, เงานุ่ม
  - ปุ่ม → Picture → **Shape…** วาดรูปปุ่มตามขนาดปุ่ม + ทำ hover ให้สว่างขึ้น 1 เฉด
- **Icons (O):** Pixelarticons (MIT, 1306) + Pixel Icon Library ของ HackerNoon (CC BY 4.0, 578) ใช้ได้แบบออฟไลน์ + ค้นทุกชุดฟรีของ Iconify ออนไลน์ (~275k, กรอง license: ไม่ต้องให้เครดิต / CC BY ได้, เฉพาะชุด pixel)
  - ตั้งขนาด/สี, Pixel (ขอบคม) หรือ Smooth, ขอบ, เงา · icon ที่ต้องให้เครดิตถูกเขียนลง README ของ export ให้
- รูปที่ทำในโปรแกรมเก็บค่าไว้ (`e.gen`) → **Edit shape… / Edit icon…** แก้ได้ภายหลัง
- **Bedrock:** แถบมืดตรงกลางจอมาจาก backdrop ของ Full screen ซึ่งกว้างได้แค่พื้นที่ของ form → ปิดไว้เป็นค่าเริ่มต้น เปิดได้ที่ "Dim the screen on Bedrock too" (ถ้าเปิดจะขยายให้คลุมทั้งจอ)
- เลือก Size preset แล้วชิ้นงานเลื่อนไปอยู่กลางขนาดใหม่ (ไม่ค้างมุมซ้ายบน)
- **ไฟล์:** `gs_assets.js` (ใหม่), `gs_iconsets.js` (ใหม่), `gs_editor.js`, `gs_export.js`, `gs_model.js`, `gs_shell.js`, `gs_templates.js`, `gui.html`, `guistudio.css`

## 2026-11-23 (15) — Motion: animation แบบ NxGui แต่เป็นแบบของเรา
- ดู NxGui Demo แล้ว (open animation, keyframe 5 track + easing 9 แบบ, loop/attention preset, hover/click animation, GIF) — ทำชุดของเราเอง
- **GUI Studio**
  - เมนู → **Opening** ทั้งหน้า 12 แบบ (รวม **Screen on (CRT)** แบบจอเก่าเปิด) + **Cascade** ให้ชิ้นต่าง ๆ ทยอยโผล่ตามลำดับ layer
  - element → **Motion**: Appear, Loop 10 แบบ (ปรับแรง/ความเร็วได้), ปุ่ม: Hover 5 แบบ + Click 4 แบบ (ปุ่มใหม่ตั้ง Grow + Squish ไว้ให้)
  - **Animated picture**: หลายรูป หรือ GIF (แตกเฟรมอัตโนมัติ) + fps
  - Preview (P) เล่น animation ทั้งหมด · ปุ่ม ▶ Play · เทมเพลตมีตัวเลือก **Animated**
- **Export:** clip เป็น keyframe ใน `menus/<id>.yml` · Bedrock เป็น JSON UI anim (offset/size/alpha) + `flip_book` สำหรับรูปเคลื่อนไหว
- **KaizerUI:** `Motion.java` ใหม่ · `JavaSession` ส่ง transformation + opacity ของ TextDisplay ทุก tick พร้อม interpolation (ลื่นฝั่ง client), รูปเคลื่อนไหวสลับ glyph, ฉากหลังจางเข้า
- รายละเอียด: `docs/GUI_STUDIO.md` ข้อ 7
- **ไฟล์:** `gs_motion.js` (ใหม่), `gs_model.js`, `gs_editor.js`, `gs_export.js`, `gs_template_dialog.js`, `gs_shell.js`, `gui.html`, `guistudio.css`, `Motion.java` (ใหม่), `MenuDef.java`, `JavaSession.java`

## 2026-11-23 (14) — เมนูเต็มจอ (Java) + บอกผู้เล่นให้ตั้ง FOV
- **Menu → Full screen:** ปลั๊กอินขยายเมนูให้สูง `java.fullscreen-fill` (0.94) ของจอ และกว้างได้ถึง ~98% ของจอ 16:9
  - ข้างหลังมีแผ่นมืดคลุมทั้งจอ: TextDisplay `" "` ยืดพื้นหลัง กว้าง 8d × สูง 5d บล็อก จึงครอบได้ทุก FOV/สัดส่วนจอ
  - ตั้งสี/ความทึบได้ (`backdrop`, `backdrop-alpha`)
  - Bedrock: มีแผ่นมืดเต็มจอ ส่วนเมนูขนาดเท่าที่ออกแบบ
- **Size preset:** 320×180 / 400×225 / 480×270 / 640×360 (ขนาดสูงสุด 960) — 480×270 + Full screen ≈ GUI scale 4 ที่ 1080p
- **เทมเพลต:** มีตัวเลือก "Full screen on Java" (เปิดไว้เป็นค่าเริ่มต้น)
- **ปลั๊กอินบอกผู้เล่นครั้งเดียว** ว่าเมนูคิดขนาดตาม FOV เท่าไร และให้ใช้ `/kui fov <ค่า>` (เกมไม่ส่ง FOV มาให้เซิร์ฟ)
- Bedrock เตือนเมื่อเมนูใหญ่เกิน 480×270
- **ไฟล์:** `gs_model.js`, `gs_editor.js`, `gs_export.js`, `gs_template_dialog.js`, `guistudio.css`, `MenuDef.java`, `JavaSession.java`, `JavaMenus.java`, `KaizerUIPlugin.java`, `resources/config.yml`

## 2026-11-23 (13) — KaizerUI ทดสอบรอบ 2: รอยต่อ, มือบัง, กด E ได้, เปิดครั้งแรกเคอร์เซอร์ค้าง, layer ในโปรแกรม
- **Java: เห็นเส้นตรงรอยต่อของ tile (กลางหน้าต่าง)**
  - **แก้:** tile ซ้อนกับ tile ขวา/ล่าง 1px (ขนาดสูงสุดจึงเป็น 255+1) ขอบเลยไม่ชนกันพอดีจนเกิดช่อง
- **Java: แขน/มือเหวี่ยงมาบังเมนู**
  - **สาเหตุ:** client วาดมือเปล่าของตัวเองเสมอ ยกเว้นตอนตัวเองล่องหน (`ItemInHandRenderer`: `!player.isInvisible()`)
  - **แก้:** ส่ง metadata flag "invisible" ให้ client ของผู้เล่นคนเดียว (คนอื่นยังเห็นปกติ) ส่งซ้ำทุก 20 tick แล้วคืนตอนปิด
- **Java: กด E เปิดกระเป๋าได้ระหว่างเปิดเมนู**
  - **สาเหตุ:** client เปิดกระเป๋าเอง ยกเว้นตอนขี่ entity ที่มี inventory ของตัวเอง (`isServerControlledInventory` → ส่งคำขอไปเซิร์ฟแทน)
  - **แก้:**
    - พาหนะเปลี่ยนเป็นม้าที่ยังไม่เชื่อง ล่องหน เงียบ ไม่มี AI ตกไม่ได้ และอมตะ → กด E แล้วไม่มีอะไรเปิด
    - ถ้ามีปลั๊กอินกันม้า spawn จะใช้ display entity แทน
    - config `java.vehicle: horse|display`
    - `InventoryOpenEvent` ถูกยกเลิกระหว่างเปิดเมนู
- **Java: เปิดเมนูครั้งแรกหลังเข้าเกม เคอร์เซอร์ไม่ขยับ (ครั้งต่อไปปกติ)**
  - **แก้:**
    - ขึ้นพาหนะช้าลง 1 tick
    - ส่ง packet ขึ้นพาหนะ (SetPassengers) + camera + ซ่อนมือซ้ำที่ 3 / 10 / 30 tick
- **GUI Studio: คลิกรูปพื้นหลังแล้วมันขึ้นมาบังทุกอย่าง**
  - **สาเหตุ:** CSS ตั้ง `z-index: 9999` ให้ element ที่เลือก
  - **แก้:**
    - ลำดับบน canvas ตรงกับ Layers เสมอ ส่วนกรอบเลือก + จุดย่อขยายวาดเป็นชั้นแยกด้านบน
    - **Alt+คลิก** = เลือกชิ้นที่อยู่ข้างใต้ (กดซ้ำวนลงไปเรื่อย ๆ)
- **ไฟล์:** `gs_export.js`, `gs_editor.js`, `gs_shell.js`, `guistudio.css`, `JavaSession.java`, `JavaMenus.java`, `CameraHook.java`, `KaizerUIPlugin.java`, `resources/config.yml`

## 2026-11-23 (12) — KaizerUI ทดสอบในเกมครั้งแรก: แก้ 3 อาการ
- **Bedrock: ทุกปุ่ม/ข้อความขึ้นข้อความของปุ่มแรก ("Warps")**
  - **สาเหตุ:** `collection_index` บน control ที่วางเองไม่มีผล (อ่าน index 0 เสมอ)
  - **แก้:** สร้างปุ่มด้วย factory ของเกม (`stack_panel` + `factory` + `#collection_length`) แล้วแต่ละ item แสดงเฉพาะ element ที่ marker ตรง (`kzs03|ข้อความ` → `#visible` / `#kz_text`) ปลั๊กอินใส่ marker นำหน้าข้อความปุ่มให้แล้ว
  - **ต้อง export pack ใหม่และใช้ปลั๊กอินใหม่คู่กัน**
- **Java: พื้นหลังหน้าต่างหายเหลือแต่ปุ่ม (มีกล่องสี่เหลี่ยมโผล่เหนือหัวเรื่อง)**
  - **สาเหตุ:** font atlas ของ client มีขนาด 256×256 (`FontTexture.SIZE`) glyph ที่ใหญ่กว่านี้จึงกลายเป็น missing glyph
  - **แก้:** รูปที่เกิน 256px ถูกแบ่งเป็น tile (เช่น 320×180 → 2 × 160×180) โดย yml ใช้ `tiles:` / `hover-tiles:` และปลั๊กอินสร้าง TextDisplay ต่อ tile
- **Java: เคอร์เซอร์ไม่ขยับ แต่ของในมือส่าย**
  - **สาเหตุ:** client ที่กล้องอยู่ entity อื่นจะไม่ส่ง rotation (`LocalPlayer.sendPosition` → `isControlledCamera`) ยกเว้นตอนขี่ entity ซึ่งจะส่ง `Rot` ทุก tick
  - **แก้:**
    - ให้ผู้เล่นขี่ ItemDisplay ที่มองไม่เห็นตรงจุดที่ยืน แล้วอ่าน yaw/pitch ทุก tick
    - ย่อตัว (ลงจากพาหนะ) = ออกเมนู
    - ซ่อนของในมือฝั่ง client ด้วย SetSlot ว่าง แล้วคืนด้วย `updateInventory()` ตอนปิด
    - ปิดเมนูแล้ววาร์ปกลับจุดเดิม
- **ไฟล์:** `gs_export.js`, `MenuDef.java`, `JavaSession.java`, `JavaMenus.java`, `CameraHook.java`, `BedrockMenus.java`
- **ทดสอบ:** `javac -Xlint:all` กับ stub ผ่าน, export/เทมเพลตผ่าน · ต้อง build ปลั๊กอินใหม่และลองในเกมอีกรอบ

## 2026-11-23 (11) — GUI Studio: Java pack ลง ItemsAdder / Nexo / Oraxen ได้เลย
- **หน้าต่าง Export เลือกปลายทาง Java pack ได้:**
  - **ItemsAdder** (ค่าเริ่มต้น) → `plugins/ItemsAdder/contents/<ns>_gui/resourcepack/` จากนั้นสั่ง `/iazip`
  - Nexo → `plugins/Nexo/pack/external_packs/<ns>_gui/`
  - Oraxen → `plugins/Oraxen/pack/assets/`
  - แบบ zip แยก (แบบเดิม)
  - ใช้โฟลเดอร์เดียวกับ Java HUD export · ค่าที่เลือกเก็บไว้กับโปรเจกต์
- **Rust `guistudio.rs`:** `java_pack` / `java_pack_name` ไม่บังคับแล้ว (ไม่มี = ไม่ทำ zip ซ้อน) + เทสต์ใหม่ → `cargo test --lib` 42 ตัวผ่าน
- **`build_kaizerui.bat`:** หา JDK 21+ เอง (JDK 25 ใช้ได้) และถ้าไม่มี Maven จะดาวน์โหลด Maven 3.9.9 แบบพกพาไว้ที่ `plugins-tool\.tools\` ครั้งเดียว

## 2026-11-23 (10) — GUI Studio: เทมเพลตเมนู
- **Insert → Menu from Template…** (คีย์ M / ปุ่มบน tool strip)
  - **Layout 7 แบบ:** Main Menu, Shop, Warps, Server Selector, Profile, Daily Rewards, Confirm
  - **สี:** kit 18 ชุดเดียวกับ HUD Forge
  - **พรีวิว:** ภาพใหญ่ที่ชี้เมาส์ดู hover ได้
- **ตัวเลือก:** เพิ่มเป็นหน้าใหม่ / แทนหน้าปัจจุบัน / **สร้างชุด 6 หน้าที่เชื่อมกันแล้ว** (`open:` + ปุ่ม Back, `/menu` และ `/shop`)
- **รูปเป็น pixel art 1:1:**
  - กรอบหน้าต่าง, ป้ายหัวเรื่อง, ปุ่มนูน + hover, ช่องยุบ
  - ไอคอน 19 แบบ วาดตามกฎเดียวกับ HUD Forge
- **ไฟล์ใหม่:** `ui/js/guistudio/gs_templates.js`, `gs_template_dialog.js`
- **แก้:** `gui.html`, `guistudio.css`, `gs_shell.js` (คำสั่ง templates, `modal` รับ `cls`), `gs_editor.js` (ลิงก์ในช่อง Layers ว่าง)
- **ทดสอบ:** Playwright ทุก layout × 6 kit, หน้าต่างเลือก, สร้างชุดเชื่อม 6 หน้า + Undo, export (60 glyph) ผ่าน · ยังไม่ได้ดูในเกม

## 2026-11-23 (9) — GUI Studio + ปลั๊กอิน KaizerUI (ใหม่ แยกจาก HUD)
- **GUI Studio** (`ui/gui.html`): workspace ใหม่สำหรับเมนูแบบใช้เมาส์ ไม่ใช่ chest
  - สลับได้ด้วยปุ่ม **HUD / GUI** บน title bar หรือ File → Switch to GUI Studio
  - มีหลายหน้าเมนู, ใส่รูป / ปุ่ม (รูปปกติ + hover, label, action) / ข้อความ (PAPI) ได้
  - ลาก/ย่อขยาย, snap, undo, copy/paste, Preview (P) เล่นได้เหมือนในเกม, สลับดูแบบ Java/Bedrock
  - ตั้งค่า cursor และค่าในเกมได้
- **Export zip เดียว:**
  - `plugins/KaizerUI/menus/*.yml` + `studio.yml`
  - Bedrock `.mcpack` อยู่ใน `plugins/Geyser-Spigot/packs/` (`server_form.json` วาด form ใหม่ตามเมนู)
  - Java resource pack (font glyph)
  - README
- **ปลั๊กอินใหม่ `plugins-tool/KaizerUI`:**
  - Java: hologram TextDisplay + ล็อคกล้องด้วย PacketEvents (หันหัว = ขยับเคอร์เซอร์, ตี = กด, ย่อ = ออก) ถ้าไม่มี PacketEvents ใช้ crosshair แทน
  - Bedrock: SimpleForm ผ่าน Floodgate/Geyser
  - action: player/console/open/close/message/sound/server
  - คำสั่ง `/kui open|close|list|reload|fov|speed` และคำสั่งของแต่ละเมนูเอง
- **แยกจาก HUD:**
  - โปรเจกต์เก็บที่ `%APPDATA%\xyz.kaizermc.hudmaker\gui_projects\`
  - Rust `guistudio.rs` ใช้ command `gui_*` ของตัวเอง
  - HUD editor แก้แค่ `index.html` (+1 script) และ `lib.rs` (ลงทะเบียน module)
- **ไฟล์ใหม่:**
  - `ui/gui.html`, `ui/css/guistudio.css`, `ui/js/guistudio/gs_{model,editor,export,shell}.js`, `ui/js/workspace_switch.js`
  - `src-tauri/src/guistudio.rs`
  - `plugins-tool/KaizerUI/**`, `build_kaizerui.bat`
  - `docs/GUI_STUDIO.md`
- **สำรอง:** `_backup_guistudio_2026-11-23/` (lib.rs, index.html, HANDOFF.md, CHANGELOG, plugins-tool/README.md)
- **ทดสอบแล้ว:**
  - `cargo check` + `cargo test --lib` 41 ตัวผ่าน (container Linux)
  - Playwright UI + export
  - zip จริงผ่าน `build_export`
  - ปลั๊กอิน compile ผ่านกับ stub API (ยังไม่ได้ build ด้วย Maven จริง)
  - **ยังไม่ได้ build exe และยังไม่ได้ทดสอบในเกม**

## 2026-11-23 (8) — Visibility Condition หลายข้อ (ต้องจริงทุกข้อ)
- **Properties → Visibility Condition:** ปุ่ม **+ Add condition** เพิ่มเงื่อนไข AND ได้ไม่จำกัด (แต่ละข้อมี PAPI / Operator / Value / Invert + ปุ่ม ✕ ลบ) · เก็บใน `visibilityExtra: [{ papi, op, value, invert }]` (เงื่อนไขแรกยังเป็นช่องเดิม — โปรเจกต์เก่าเปิดได้เหมือนเดิม) · Duplicate คัดลอกไปด้วย
- **Import:** เงื่อนไขทุกข้อของ pack มาครบอัตโนมัติ (เดิมเก็บข้อแรก ที่เหลือเป็นคำเตือน) — Fantasy HUD 150 ชิ้น (ไอคอนเกราะแยกวัสดุ 7–8 ข้อ/ชิ้น), เงื่อนไขของ layout BetterHud ต่อท้ายเงื่อนไขของชิ้น (HudGraveyard 8 ชิ้น = ของชิ้น + gamemode), MythicHUD/HappyHUD: ของ asset + ของ layer
- **Export Bedrock (`codegen.rs`):** ชิ้นแสดงเมื่อ marker ครบทุกข้อ (`(a and b) and c`) · `!=` และ Invert ใช้ marker เดียวกับ `==` ของมันแบบ "ต้องไม่มี" → config.yml มีแต่ `==` / `invert: false` และ marker อยู่ในชื่อ bossbar เฉพาะตอน `==` จริง (ชุดเกราะ Fantasy: แต่ละช่องมีจริงได้ทีละ 1 แทน 5) — ปลั๊กอินไม่ต้องแก้
- **Export Java (`javaexport.js`):** BetterHud `conditions` 1..n, MythicHUD `conditions` หลายบรรทัด · เงื่อนไขที่ตั้งเองในโปรแกรม (ไม่ได้มาจาก import) ส่งออกด้วยแล้ว (เดิมต้องมี `visibilityEnabled` ซึ่ง UI ไม่เคยตั้ง)
- คำเตือนความยาว bossbar (`export.js`): นับ marker เท่าที่จริงพร้อมกันได้มากสุด (`==` ของ placeholder เดียวกันจริงได้ทีละค่า)
- ต้อง export ใหม่ทั้ง .mcpack และ config.yml · ข้อความ (text) ยังซ่อนด้วยเงื่อนไขไม่ได้ใน Bedrock เหมือนเดิม

## 2026-11-23 (7) — แก้ค่าคงที่ข้อความรอบ (6): ในเกมต่ำกว่าพรีวิว 2px
- **อาการ:** หลัง (6) พรีวิวตรงกับไอคอนแล้ว แต่ในเกมข้อความแถวบนต่ำกว่า 2px ทุกตัว (ยึดบนและยึดล่างเท่ากัน) และข้อความกึ่งกลางสูงกว่า 1px
- **สาเหตุ:** ค่าคงที่ของ (6) คำนวณจากสมมติฐานว่า WebView2 วาง Minecraftia ต่างจาก Linux ~1.7px ซึ่งไม่จริง (ภาพรอบนี้วัดได้ว่า pivot ถูกแล้ว ผิดแค่ค่าคงที่)
- **แก้ (`preview.js` `BEDROCK_TEXT`):** normal = label สูง 10, ตัวเลขเริ่ม 1px ใต้ขอบบน label (`boxH 10`, `inkTop 1`) — ตรงทั้งแถวบน แถวล่าง และกึ่งกลางจากภาพเดียวกัน · small `5 / 1.25` · large `15 / 1.5` (ยังไม่ได้วัด)
- offset ที่ import ได้ตอนนี้ตรงกับค่า default เดิมของโปรแกรมพอดี (ชิดซ้าย/ขวา ยึดล่าง `-4.1`, ยึดบน `-5.1`, center `1.4`)
- โปรเจกต์ที่ import ด้วย (6) (text_offset `-2.1` ฯลฯ): เปิดแล้วพรีวิวจะแสดงต่ำลง 2px ตามที่เห็นในเกม — import ใหม่ หรือเลื่อนขึ้นให้ตรงในพรีวิว

## 2026-11-23 (6) — พรีวิวข้อความ = ในเกม (ทุกข้อความ) + กรอบเลือก hotbar ทับไอเท็ม
- **อาการ:** ข้อความในพรีวิวกับในเกมไม่ตรงกัน ทั้งที่สร้างเองและที่ import (Simple HUD: แถวบนในเกมสูงกว่า ~1px, ยึดล่างสูงกว่า ~2px, ข้อความกึ่งกลางต่ำกว่า ~2.7px)
- **สาเหตุ:** (1) พรีวิวไม่คิด pivot ของ panel 1×1 (ยึดล่าง/ขวา Bedrock เลื่อนขึ้น/ซ้าย 1px) (2) ค่าชดเชยเดิมคิดจากเมตริกฟอนต์ของ Linux แต่ WebView2 บน Windows วาง Minecraftia ต่างกัน ~1.7px — แก้ทีละ pack จึงไม่มีวันตรงทุกกรณี
- **แก้ (`preview.js` `BEDROCK_TEXT` / `KzTextModel`):** คำนวณตำแหน่งที่เกมวาดจริงจากสิ่งที่ export (panel pivot + label anchor + offset เดียวกับ `codegen.rs text_offset_delta`) แล้ววางยอดตัวเลขด้วยเมตริกฟอนต์ที่วัดตอนรัน → ผลเท่ากันทั้ง Windows/Linux, ทุก anchor, ทุก alignment · ลบ `PREVIEW_TEXT_Y_CAL` · ขนาดฟอนต์พรีวิว default = normal ตรงกับ export
- **Import (`javaimport.js`):** ตั้ง `text_offset` ให้ยอดตัวเลข (ซ้าย/ขวา) หรือกึ่งกลาง (center) ลงที่จุดของ pack Java พอดีในเกม (ทุกขนาดฟอนต์ใน `text_offsets`) — ไม่ต้องเลื่อนเองหลัง import
- export (ตำแหน่งในเกม) ไม่เปลี่ยน — ข้อความที่เคยเลื่อนตามพรีวิวเก่า ให้ดูตำแหน่งใหม่ในพรีวิวแล้วเลื่อนกลับ หรือ import ใหม่ · ค่า large ยังเป็นค่าประมาณ (ยังไม่ได้วัดในเกม)
- **Hotbar (`codegen.rs`):** `hotbar_slot_selected_image` layer 8 → 2 (ใต้ไอคอนไอเท็ม layer 3 เหมือน Java) — กรอบเลือกแบบทึบ (Simple HUD) ไม่บังไอเท็มแล้ว ต้อง export .mcpack ใหม่

## 2026-11-23 (5) — เงื่อนไข effect ทำให้เซิร์ฟ error ทุก tick
- **อาการ:** log เซิร์ฟเวอร์ (Paper 26.2) ขึ้น `IllegalArgumentException ... CraftPotionEffectType ... PlayerExpansion` จาก `VisibilityConditionManager.evaluate` ซ้ำทุกรอบ
- **สาเหตุ:** importer แปลง MythicHUD `effect{e=damage_resistance}` เป็น `%player_has_potioneffect_DAMAGE_RESISTANCE%` — ชื่อ Bukkit แบบเก่าที่ Paper 26 ไม่รู้จักแล้ว ปลั๊กอินไม่ได้ดัก error จึงข้ามการส่ง bossbar ทั้งรอบ
- **แก้ (`javahud.rs` `modern_effect_name`):** แปลงชื่อเก่าเป็น key ปัจจุบัน (DAMAGE_RESISTANCE→RESISTANCE, SLOW→SLOWNESS, FAST_DIGGING→HASTE, SLOW_DIGGING→MINING_FATIGUE, INCREASE_DAMAGE→STRENGTH, HEAL→INSTANT_HEALTH, HARM→INSTANT_DAMAGE, JUMP→JUMP_BOOST, CONFUSION→NAUSEA, UNLUCK→BAD_LUCK)
- โปรเจกต์ที่ import ไปแล้วต้องแก้ Visibility PAPI ของชิ้นนั้นเอง (หรือ import ใหม่)
- **ค้าง:** KaizerMultiBar ควรดัก exception ต่อเงื่อนไข (placeholder พังตัวเดียวไม่ควรหยุด HUD ทั้งแถบ) — ต้องแก้ `VisibilityConditionManager.java` แล้ว build ด้วย Maven

## 2026-11-23 (4) — ทดสอบเร็ว + ป้ายข้อความสั้นลง
- พรีวิวข้อความแสดง `text1`, `text2` … แทน `text_score #1` (เลข = Index ของ slot)
- **`dev_kaizerhud.bat`**: เปิดโปรแกรมแบบ debug (`cargo run --no-default-features`) ที่โหลด UI จาก `ui\` ผ่าน `http://localhost:8765` (`dev_ui_server.ps1` — PowerShell มีในทุก Windows ไม่ต้องลง Python; เดิมใช้ python แล้วเปิดไม่ขึ้นบนเครื่องผู้ใช้) — แก้ html/js/css แล้วกด **F5** ในโปรแกรมได้ทันที ไม่ต้อง build · แก้ Rust = ปิดแล้วรันไฟล์นี้ใหม่ (คอมไพล์เฉพาะส่วนที่แก้) · รอบแรกคอมไพล์ทั้งหมดครั้งเดียว
- `tauri.conf.json`: เพิ่ม `build.devUrl` (ใช้เฉพาะ build ที่ไม่มี feature `custom-protocol` — exe release ยังฝัง ui/ เหมือนเดิม)
- `shell.js`: F5 / Ctrl+R ใช้ได้เฉพาะ dev mode (port 8765 บน localhost) · ทดสอบบนเครื่องผู้ใช้แล้ว: เปิดได้ คอมไพล์ซ้ำ 25 วินาที · release ยังบล็อกเหมือนเดิม

## 2026-11-23 (3) — พรีวิวข้อความ normal ไม่ตรงกับในเกม
- **อาการ:** ข้อความที่ import มา (HudGraveyard ซ้ายบน) ในพรีวิวดูลอยสูงกว่าไอคอน ผู้ใช้เลื่อนลงให้ตรง → ในเกมต่ำเกินและตัวใหญ่กว่า
- **สาเหตุ:** พรีวิววาดฟอนต์ normal ที่ 6px (ตัวเลขสูง 5.3) แต่ Bedrock สูง 7 และไม่มีค่าชดเชยแนวตั้งของ normal แถวบน (วาดสูงกว่าเกม 4.4px) — วัดจากภาพในเกม GUI scale 3
- **แก้ (`preview.js`):** `PREVIEW_FONT_PX` small 4 / normal 8 / large 12 (Minecraftia 8px = ตัวเลข 7px, "10:08" กว้าง 25 เท่าในเกม) + `PREVIEW_TEXT_Y_CAL.top.normal = 3.9` · ใช้กับ XP Level Number ด้วย · large ยังไม่ได้วัด
- export ไม่เปลี่ยน: ตำแหน่งในเกมเหมือนเดิม แค่พรีวิวตรงกับเกมแล้ว — ข้อความที่เคยเลื่อนตามพรีวิวเก่าต้องเลื่อนกลับ (หรือ import ใหม่)

## 2026-11-23 (2) — แก้ HUD ที่มีเงื่อนไขเยอะแล้วชิ้นส่วนหายในเกม
- **อาการ:** HudGraveyard ในเกมเห็นแค่บางชิ้น (กรอบล่างซ้าย, ตัว S มุมขวาบน) ส่วนกรอบอื่น / หัว / ไส้หลอด bar หายหมด
- **สาเหตุ:** ทุกชิ้นที่มี Visibility ได้ marker ของตัวเอง (`vib_img_12` ฯลฯ 11–12 byte) และปลั๊กอินต่อ `@marker` ทุกตัวที่จริงไว้ท้ายชื่อ bossbar — 18 เงื่อนไขทำให้ชื่อยาวเกินที่ Bedrock อ่าน marker ท้าย ๆ ถูกตัด (ในภาพเกมตัดราว ๆ byte ที่ 150) ลำดับ marker มาจาก HashSet จึงหายแบบสุ่ม ๆ
- **แก้ (`codegen.rs` `visibility_keys`):** เงื่อนไขเดียวกันใช้ marker ร่วมกัน + ชื่อสั้นความยาวเท่ากัน `v01`, `v02` … (`@v01` ไม่ชนกับ `@v010`) → HudGraveyard เหลือ 9 marker ตัวละ 4 byte (เดิม 18 ตัว) จริงพร้อมกันสูงสุด 2 ตัว
- คำเตือนความยาว bossbar ตอน Export (`export.js`) นับ marker ของเงื่อนไขด้วยแล้ว
- ต้อง export ใหม่ทั้ง .mcpack **และ** config.yml (ชื่อ marker เปลี่ยน)

## 2026-11-23 — Image Animation + import pack ชุดใหม่
**เพิ่ม**
- รูปเคลื่อนไหว (Properties → Image → Animation): เลือกหลายเฟรม / GIF / WebP / APNG / sprite sheet, ตั้ง FPS, พรีวิวเล่นบน canvas, Pause/Play
- Export Bedrock: แถบเฟรมแนวนอน + `flip_book` (`uv` / `uv_size`) · Export Java: BetterHud `sequence`
- Import BetterHud `sequence` เป็น animation (HudGraveyard: 11 ชิ้น 8 เฟรม 5 fps)
- Import: `placeholders/*.yml`, เงื่อนไขระดับ layout, MythicHUD `effect{}`, add-on ที่มีแค่ `layouts/`

**แก้บั๊ก**
- Import ไฟล์ YAML ที่มี key ซ้ำ ทิ้งทั้งไฟล์ (Fantasy HUD ได้ 0 ชิ้น → 123)
- BetterHud config ที่ไม่มีคีย์ `disable-legacy-offset` วางต่ำไป 54px (HudGraveyard)
- hotbar ซ้ำจาก cache ของ Nexo/ItemsAdder ในรายการ import
- Change Image: เพิ่ม element ใหม่ซ้อน และ texture path มีช่องว่าง (`textures / ns /name `)
- รูป JPEG/WebP ถูกเขียนลง pack เป็นไฟล์ .png ทั้งที่ไม่ใช่ PNG
- Java export ข้าม bar XP

**ไฟล์ที่แก้:** `src-tauri/src/{codegen,export,javahud}.rs`, `ui/index.html`, `ui/css/shell.css`, `ui/js/{app,controls,preview,codeview,javaimport,javaexport}.js` · ใหม่: `ui/js/animation.js`, `docs/HUD_ANIMATION.md`
**สำรอง:** `_backup_animation_2026-11-23/`
**ทดสอบ:** `cargo test --lib` 34 ตัวผ่าน (ใน container แยก ไม่มี Tauri), Playwright UI · **ยังไม่ได้ build exe และยังไม่ได้ทดสอบในเกม**
