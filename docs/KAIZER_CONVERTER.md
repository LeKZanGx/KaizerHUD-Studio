# KaizerConverter — Zero-PC Server-Side Auto-Converter (`KaizerConverter-1.0.3.jar`)

[English](#english) · [ภาษาไทย](#ภาษาไทย)

> **No computer? No problem.** Drop `KaizerConverter` onto your Minecraft host, run **`/kconvert`**, and your server automatically converts your existing Java resource packs, 3D models, dialogues, and HUDs into Bedrock `.mcpack` + Geyser V2 mappings — **100% pure Java, zero GPU, zero external host**.

---

## English

### Overview

**KaizerConverter** is a companion Paper / Purpur / Folia (`1.21.x–26.x`, Java 21+) plugin built for server owners who manage their server from a phone, tablet, or hosting panel without running the desktop **KaizerHUD Studio** app.

It scans your server's `plugins/` folder, detects what you already have installed, and converts everything asynchronously in pure Java:

| Module | Auto-Detected Sources | Output Generated |
|---|---|---|
| **J2B Pack & Headless 3D Icons** | **CraftEngine**, **ItemsAdder**, **Nexo**, **Oraxen**, or any `.zip` in `plugins/KaizerConverter/input/` | `kaizerj2b.mcpack` + `geyser_item_mappings.json` + `geyser_block_mappings.json` |
| **3D Entity Models** | **BetterModel** (`models/*.bbmodel`), **ModelEngine 4** (`blueprints/*.bbmodel`) | Single-entity Bedrock `kaizer_meg:*` models + `kaizer_models.json` inside `kaizerj2b.mcpack` |
| **UI, Fonts, Tooltips & RGB** | Java fonts, chest GUI overlays, plugin YAMLs | Auto-aligned `ui/chest_screen.json`, Custom Tooltips (`kaizer_tooltips.json` + `ui/ui_common.json`), Emoji/Icon font sheets, and **BedrockHex V2** (`bedrockhex.json` + `font/glyph_*.png`) |
| **NPC Dialogues** | **LuxDialogues** (`plugins/LuxDialogues/Dialogues/`) | `plugins/KaizerCore/dialogues/*.yml` + `KaizerDialogue_kzdlg.mcpack` |
| **Universal HUD Engine** | **BetterHud**, **MythicHUD**, **HappyHUD** | `plugins/KaizerCore/hud/hud.yml` + `custom_hud.mcpack` (vanilla + unlimited custom RPG bars, 4 fill directions, flipbook strips, 9-slot custom hotbar, mobile inventory button, 3D player head) |

### Full J2B Feature Parity
- **Pure Java Headless 3D Renderer** (`BufferedImage` + `Graphics2D`, zero OpenGL/GPU required) for 2D/3D custom items and isometric 3D blocks.
- **Items & Combat**: 1.21.4+ client items (`assets/<ns>/items/*.json`), legacy & `range_dispatch` `custom_model_data` (MMOItems / IA-to-CE), multi-frame animated textures, Java-style tip-down 1st-person sword swing, bow pull, trident raise, and **2D/3D custom Spears** (jab, hold-charge, couched-lance, recoil).
- **Armor, Wings & Elytras**: 2D custom armor, offhand 3D wings/cosmetics, and 2D/3D custom Elytras with `kaizer_elytras.json` + `attachables/elytra.json` + `minecraft:elytra` Geyser icons (keeping 100% native Bedrock gliding).
- **Custom Blocks & Furniture**: Cross crops/flowers, full multi-face blocks, custom 3D blocks, `kaizer:item_display` furniture, plus built-in **Vanilla Block Geometry Templates** (`anvil`, `trapdoor`, `door`, `stairs`, `slab`, `fence`, `wall`, `button`, `pressure_plate`, `cactus`, `glazed_terracotta`, `torch`, `lantern`) with matched unrotated `selection_box` & `collision_box`.
- **Lossless J2B Pack Optimizer & Auto-Backup Cap**: encodes indexed/truecolor PNGs losslessly (`CompactPngEncoder`), SHA-256 deduplicates icons, 3D atlases/frames, `.geo.json`, and display animations, skips unused textures, packs tight `align4` atlases, compacts pack JSONs, and automatically caps backups to 2 (`backup.max-backups: 2`).
- **SHA-256 Incremental Caching**: Unchanged modules are automatically skipped (`plugins/KaizerConverter/cache.json`); run `/kconvert force` to rebuild everything.

### Requirements
- **Required on Backend (Paper / Purpur / Folia `1.21.x–26.x`, Java 21+):** `KaizerCore`, `KaizerConverter`, **`Floodgate`** *(required so `KaizerCore` can detect Bedrock players for HUD, Dialogues, Tooltips, Elytra, Models, and BedrockHex)*, and `Geyser 2.12+` *(either local `Geyser-Spigot` or on Velocity)*.
- **Recommended on Backend:** `PacketEvents 2.14+` and `PlaceholderAPI`.
- **On Velocity Proxy (if using Geyser-Velocity):** `Geyser-Velocity`, **`Floodgate-Velocity`** *(copy `plugins/floodgate/key.pem` to every backend's `plugins/floodgate/key.pem`!)*, `KaizerProxy`, and `KaizerExtension`.

### Installation

#### Option A — Single Server (Paper / Purpur / Folia with Geyser-Spigot)
1. Install `Geyser-Spigot`, **`Floodgate-Spigot`**, `KaizerCore-*.jar`, and `KaizerConverter-*.jar` in `plugins/`.
2. *(Recommended for 3D furniture / BetterModel / ModelEngine / Custom Elytra)* Install `KaizerExtension-*.jar` in `plugins/Geyser-Spigot/extensions/`.
3. Start the server and run **`/kconvert`** in console or in-game.
4. `KaizerConverter` writes the converted `.mcpack` and `custom_mappings/*.json` files straight into `plugins/Geyser-Spigot/` and reloads `KaizerCore`.
5. **Restart the server once** so Geyser loads the new `.mcpack` and `custom_mappings`.

#### Option B — Velocity Proxy Network (Paper Backend + Geyser-Velocity)
1. On **Backend (Paper/Purpur/Folia)**: install **`Floodgate-Spigot`**, `KaizerCore-*.jar`, and `KaizerConverter-*.jar` in `plugins/`.
2. On **Velocity Proxy**: install `Geyser-Velocity`, **`Floodgate-Velocity`**, and upgraded **`KaizerProxy-*.jar`** in `plugins/`, plus `KaizerExtension-*.jar` in `plugins/Geyser-Velocity/extensions/`.
3. **Configure Floodgate (Required!):**
   - On **Velocity**, open `plugins/floodgate/config.yml` and set:
     ```yaml
     send-floodgate-data: true
     ```
   - Copy **`plugins/floodgate/key.pem`** from **Velocity** into **`plugins/floodgate/key.pem`** on every backend server (replace the backend's auto-generated `key.pem` so they share the exact same key).
4. Start both servers, join with any player (or keep a player online so the Velocity plugin messaging channel is active), and run **`/kconvert`** on the backend.
5. `KaizerConverter` automatically streams `kaizerj2b.mcpack`, `custom_hud.mcpack`, `KaizerDialogue_kzdlg.mcpack`, `geyser_item_mappings.json`, and `geyser_block_mappings.json` directly into `Geyser-Velocity` via `KaizerProxy`.
6. **Restart Velocity once** so `Geyser-Velocity` loads the updated packs and mappings.

### Commands & Permissions

Permission: `kaizerconverter.admin` (default: OP)

| Command | Description |
|---|---|
| `/kconvert` *(players)* / `/kconvert gui` (`settings`) | Open the in-game Settings UI (Paper `1.21.6+` Native Dialog on Java with zero RP collision; Cumulus `CustomForm` on Bedrock) |
| `/kconvert anim` (`animations`) | Open the **Animation Namespaces** sub-page to toggle `.png.mcmeta` / item animations per pack namespace |
| `/kconvert auto` *(or console `/kconvert`)* | Auto-detect and convert all changed modules (uses SHA-256 cache) |
| `/kconvert j2b` | Convert J2B packs + BetterModel/ModelEngine `.bbmodel` + Geyser mappings |
| `/kconvert dialogues` | Convert LuxDialogues → KaizerCore + Bedrock |
| `/kconvert hud` | Convert BetterHud / MythicHUD / HappyHUD → KaizerCore + Bedrock HUD |
| `/kconvert icons` | Convert/render custom icons only (`KaizerConverter_icons.mcpack`) |
| `/kconvert status` | Scan `plugins/` and report detected packs, `.bbmodel` count, dialogue/HUD plugins, cache status & free heap |
| `/kconvert force [all\|j2b\|dialogues\|hud\|icons]` | Force rebuild ignoring cache — all modules or one module |
| `/kconvert confirm` | Confirm overwriting existing converted packs (auto-backed up, keeping latest 2) |
| `/kconvert backups` | List automatic backups in `plugins/KaizerConverter/backups/` |
| `/kconvert restore [latest\|<name>]` | Restore a previous backup (latest or a specific backup name) |
| `/kconvert reload` | Reload `plugins/KaizerConverter/config.yml` |

### When to Use Desktop Studio vs KaizerConverter
- Use **`KaizerConverter`** when you **already have** Java resource packs, models, dialogues, or HUDs on your server and want instant 1-command Bedrock conversion without needing a PC.
- Use **KaizerHUD Studio (Desktop)** when you want to **design brand-new** HUDs, Real Mouse GUI menus, RPG dialogues, or fine-tune layouts visually.

---

## ภาษาไทย

### ภาพรวม

**KaizerConverter** คือปลั๊กอินฝั่งเซิร์ฟเวอร์ (Paper / Purpur / Folia `1.21.x–26.x`, Java 21+) สำหรับเจ้าของเซิร์ฟเวอร์ที่ **ไม่มีคอมพิวเตอร์** (ดูแลเซิร์ฟผ่านมือถือหรือหน้าเว็บโฮสต์) — เพียงลงปลั๊กอินแล้วพิมพ์ **`/kconvert`** เซิร์ฟเวอร์จะสแกนของที่มีอยู่ในโฟลเดอร์ `plugins/` แล้วแปลงเป็นไฟล์ฝั่ง Bedrock + Geyser V2 ให้อัตโนมัติ **ด้วย Pure Java 100% ไม่ต้องใช้การ์ดจอ (GPU) และไม่ต้องมีเซิร์ฟเวอร์กลาง**

| โมดูล | สแกนอัตโนมัติจาก | ไฟล์ที่สร้างให้ |
|---|---|---|
| **J2B Pack & เรนเดอร์ไอคอน 3D** | **CraftEngine**, **ItemsAdder**, **Nexo**, **Oraxen** หรือไฟล์ `.zip` ใน `plugins/KaizerConverter/input/` | `kaizerj2b.mcpack` + `geyser_item_mappings.json` + `geyser_block_mappings.json` |
| **โมเดล 3D Entity** | **BetterModel** (`models/*.bbmodel`), **ModelEngine 4** (`blueprints/*.bbmodel`) | แปลงเป็น 1-Entity `kaizer_meg:*` + `kaizer_models.json` อยู่ใน `kaizerj2b.mcpack` |
| **Chest GUI, Tooltip, Emoji & สี RGB** | ฟอนต์ Java, ภาพ Chest GUI, ไฟล์ YAML ของปลั๊กอินในเซิร์ฟ | `ui/chest_screen.json` จัดตำแหน่งอัตโนมัติ, Custom Tooltips (`kaizer_tooltips.json` + `ui/ui_common.json`), ฟอนต์อิโมจิ และ **BedrockHex V2** (`bedrockhex.json` + `font/glyph_*.png`) |
| **บทสนทนา NPC** | **LuxDialogues** (`plugins/LuxDialogues/Dialogues/`) | `plugins/KaizerCore/dialogues/*.yml` + `KaizerDialogue_kzdlg.mcpack` |
| **ระบบแปลง HUD อเนกประสงค์** | **BetterHud**, **MythicHUD**, **HappyHUD** | `plugins/KaizerCore/hud/hud.yml` + `custom_hud.mcpack` (หลอด Vanilla 5 ตัว + หลอด Custom RPG เช่น Mana/Stamina ไม่จำกัด, หลอด 4 ทิศ, Flipbook strip, Hotbar 9 ช่อง, ปุ่มเปิดช่องเก็บของมือถือ, หัวผู้เล่น 3D) |

### ฟีเจอร์หลักที่รองรับเทียบเท่าโปรแกรมคอม
- **เรนเดอร์ไอคอน 2D/3D ด้วย Pure Java** (ไม่ต้องใช้ GPU) ทั้งไอเทมและบล็อค 3D มุม Isometric
- **อาวุธและแอนิเมชันครบ:** รองรับไอเทม 1.21.4+ และ `range_dispatch` (MMOItems), ภาพเคลื่อนไหวหลายเฟรม, ท่าตีดาบมุมมองบุคคลที่ 1 แบบ Java (ปลายดาบงุ้มลง), ง้างธนู, ยกสามง่าม, และ **หอก 2D/3D** (แทง, กดคลิกค้างชาร์จ, ท่าแทงค้าง)
- **ชุดเกราะ ปีก และ Elytra:** เกราะ 2D, ปีก 3D มือซ้าย, และปีก Elytra 2D/3D ที่เห็นไอคอนจริงทั้งใน `/ce` หีบ และช่องสวมใส่ พร้อมบินได้เหมือนของแท้ 100%
- **บล็อค Custom และเฟอร์นิเจอร์:** บล็อคดอกไม้/พืช, บล็อคหลายหน้า, บล็อค 3D, เฟอร์นิเจอร์ `item_display`, พร้อมทรงบล็อค Vanilla 3D (`anvil`, `trapdoor`, `door`, `stairs`, `slab`, `fence`, `cactus`, `glazed_terracotta` ฯลฯ) และกรอบ `selection_box` / `collision_box` ตรงบานทุกทิศ
- **Lossless J2B Optimizer & จำกัด Backup อัตโนมัติ:** บีบอัด PNG แบบ Lossless (`CompactPngEncoder`), แชร์ไฟล์ PNG/geo/animation ที่ซ้ำกันด้วย SHA-256, ข้าม texture ที่ไม่ถูกใช้งาน, จัด Atlas แบบ `align4` และลบไฟล์สำรองอัตโนมัติให้เหลือสูงสุด 2 ชุด
- **แคช SHA-256 อัจฉริยะ:** ถ้าไฟล์เดิมไม่เปลี่ยนจะข้ามให้อัตโนมัติ (ใช้ `/kconvert force` เพื่อบังคับแปลงใหม่ทั้งหมด)

### ปลั๊กอินที่ต้องมี (Requirements)
- **ฝั่งเซิร์ฟหลัก (Paper / Purpur / Folia `1.21.x–26.x`, Java 21+):** `KaizerCore`, `KaizerConverter`, **`Floodgate`** *(จำเป็นมาก เพื่อให้ `KaizerCore` รู้ว่าใครคือผู้เล่น Bedrock สำหรับแสดง HUD, บทสนทนา, Tooltip, ปีก Elytra, โมเดล 3D และสี BedrockHex)* และ `Geyser 2.12+` *(รันบนเซิร์ฟเดี่ยวหรือบน Velocity ก็ได้)*
- **แนะนำให้ลงเพิ่มฝั่งเซิร์ฟหลัก:** `PacketEvents 2.14+` และ `PlaceholderAPI`
- **ฝั่ง Velocity (กรณีใช้ Geyser-Velocity):** `Geyser-Velocity`, **`Floodgate-Velocity`** *(อย่าลืมก๊อปปี้ไฟล์ `plugins/floodgate/key.pem` จาก Velocity ไปวางใน `plugins/floodgate/key.pem` ของเซิร์ฟ Backend ด้วย!)*, `KaizerProxy` และ `KaizerExtension`

### วิธีติดตั้ง

#### แบบที่ 1 — เซิร์ฟเวอร์เดี่ยว (Paper / Purpur / Folia + Geyser-Spigot)
1. วาง `Geyser-Spigot`, **`Floodgate-Spigot`**, `KaizerCore-*.jar` และ `KaizerConverter-*.jar` ในโฟลเดอร์ `plugins/`
2. *(แนะนำสำหรับเฟอร์นิเจอร์ / BetterModel / ModelEngine / Custom Elytra)* วาง `KaizerExtension-*.jar` ใน `plugins/Geyser-Spigot/extensions/`
3. เปิดเซิร์ฟเวอร์แล้วพิมพ์ **`/kconvert`**
4. ปลั๊กอินจะส่ง `.mcpack` และ `custom_mappings/*.json` เข้า `plugins/Geyser-Spigot/` และรีโหลด `KaizerCore` ให้อัตโนมัติ
5. **รีสตาร์ทเซิร์ฟเวอร์ 1 รอบ** เพื่อให้ Geyser โหลดแพ็กใหม่

#### แบบที่ 2 — เซิร์ฟเวอร์ Velocity (Backend Paper + Geyser-Velocity)
1. **ฝั่ง Backend (Paper/Purpur/Folia):** วาง **`Floodgate-Spigot`**, `KaizerCore-*.jar` และ `KaizerConverter-*.jar` ใน `plugins/`
2. **ฝั่ง Velocity:** วาง `Geyser-Velocity`, **`Floodgate-Velocity`** และ **`KaizerProxy-*.jar`** (เวอร์ชันอัปเกรด) ใน `plugins/` และวาง `KaizerExtension-*.jar` ใน `plugins/Geyser-Velocity/extensions/`
3. **ตั้งค่า Floodgate (สำคัญมาก!):**
   - บน **Velocity** เปิดไฟล์ `plugins/floodgate/config.yml` แล้วตั้งค่าเป็น:
     ```yaml
     send-floodgate-data: true
     ```
   - ก๊อปปี้ไฟล์ **`plugins/floodgate/key.pem`** จากฝั่ง **Velocity** ไปวางทับที่ **`plugins/floodgate/key.pem`** บนทุกเซิร์ฟ Backend ให้ตรงกัน (แทนที่ไฟล์เดิมที่เซิร์ฟสร้างเอง) เพื่อให้ Floodgate ตรวจจับผู้เล่น Bedrock ได้
4. เปิดเซิร์ฟทั้งคู่ (ต้องมีผู้เล่นออนไลน์อยู่ 1 คนเพื่อให้ช่องส่งข้อมูล Velocity ทำงาน) แล้วพิมพ์ **`/kconvert`** ฝั่ง Backend
5. `KaizerConverter` จะสตรีมไฟล์ `.mcpack` และ `geyser_*_mappings.json` ส่งเข้า `Geyser-Velocity` ผ่าน `KaizerProxy` ให้อัตโนมัติ
6. **รีสตาร์ทแค่ Velocity 1 รอบ** เพื่อให้ Geyser โหลดไฟล์ใหม่

### คำสั่งและสิทธิ์

สิทธิ์: `kaizerconverter.admin` (ค่าเริ่มต้น: OP)

- `/kconvert` *(ผู้เล่น)* / `/kconvert gui` (`settings`) — เปิดหน้าตั้งค่าในเกม (Java `1.21.6+` ใช้ Native Dialog ไม่พึ่ง RP ไม่ชนแพ็ก; Bedrock ใช้ Cumulus `CustomForm`)
- `/kconvert anim` (`animations`) — เปิดหน้า **Animation Namespaces** เลือกเปิด/ปิดแอนิเมชันแยกตามแพ็ก
- `/kconvert auto` *(หรือ `/kconvert` บน Console)* — สแกนและแปลงเฉพาะส่วนที่มีการเปลี่ยนแปลง (ใช้แคช SHA-256)
- `/kconvert j2b` — แปลง J2B + โมเดล `.bbmodel` (BetterModel / ModelEngine) + Geyser mappings
- `/kconvert dialogues` — แปลง LuxDialogues → KaizerCore + Bedrock
- `/kconvert hud` — แปลง BetterHud / MythicHUD / HappyHUD → KaizerCore + Bedrock HUD
- `/kconvert icons` — แปลงเฉพาะไอคอน (`KaizerConverter_icons.mcpack`)
- `/kconvert status` — ตรวจดูปลั๊กอินแพ็ก, จำนวน `.bbmodel`, ปลั๊กอิน Dialogue/HUD, สถานะแคช และแรมคงเหลือ
- `/kconvert force [all|j2b|dialogues|hud|icons]` — บังคับแปลงใหม่ทั้งหมดหรือเฉพาะโมดูล (ข้ามแคช SHA-256)
- `/kconvert confirm` — ยืนยันเขียนทับไฟล์ที่แปลงไว้แล้ว (สำรองไฟล์เก่าให้อัตโนมัติ เก็บสูงสุด 2 ชุดล่าสุด)
- `/kconvert backups` — ดูรายการไฟล์สำรองใน `plugins/KaizerConverter/backups/`
- `/kconvert restore [latest|<ชื่อ>]` — กู้ไฟล์จากสำรอง (ล่าสุดหรือระบุชื่อ)
- `/kconvert reload` — โหลด `config.yml` ใหม่
