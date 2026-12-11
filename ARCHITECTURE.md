# Architecture Overview / ภาพรวมสถาปัตยกรรมระบบ

[English](#english) · [ภาษาไทย](#ภาษาไทย)

---

## English

This document maps out how **KaizerHUD Studio** and its companion plugins (`KaizerCore` + `KaizerExtension`) fit together so new contributors can quickly find where changes belong.

### High-Level Data Flow

```text
+-------------------------------------------------------------------+
|  Frontend (ui/) — Vanilla HTML/CSS/JS inside Tauri WebView        |
|  - HUD Studio (ui/index.html)                                     |
|  - GUI Studio (ui/gui.html)                                       |
|  - Dialogue Studio (ui/dialogue.html, js/dialogue_app.js)         |
|  - J2B Pack Converter (ui/j2b.html + WebGL 3D icon renderer)      |
+-------------------------------+-----------------------------------+
                                | Tauri IPC (invoke)
                                v
+-------------------------------------------------------------------+
|  Desktop Backend (src-tauri/src/) — Rust                          |
|  - lib.rs        : Tauri commands & AppState (projects storage)   |
|  - storage.rs    : Local JSON project CRUD (%APPDATA%/.../projects)|
|  - codegen.rs    : Bedrock JSON UI + KaizerCore hud/hud.yml       |
|  - overrides.rs  : Non-destructive user JSON patch application    |
|  - minimap.rs    : Live Bedrock HUD minimap UI & textures         |
|  - export.rs     : Builds HUD zip (.mcpack + hud.yml) & sync      |
|  - javahud.rs    : BetterHud / MythicHUD / HappyHUD importer      |
|  - javaexport.rs : BetterHud / MythicHUD config generator         |
|  - guistudio.rs  : GUI Studio project storage & export            |
|  - dialogue.rs   : Dialogue Studio themes, Lux .yml import, export |
|                    (dialogue .yml + Bedrock .mcpack + Java pack   |
|                    for ItemsAdder / Nexo / Oraxen / CraftEngine)  |
|  - j2b/          : Full Java-to-Bedrock & Geyser V2 compiler:     |
|      parsers.rs  : ItemsAdder / Nexo / Oraxen / CraftEngine / 1.21|
|      model.rs    : Java model resolver, composite & glider detect |
|      geometry.rs : 3D Bedrock geo + inverted-outline shell filter |
|      attachable.rs: Armor, 2D/3D Elytra, Pure-RP 2D/3D Spears     |
|      mappings.rs : Geyser V2 custom items/blocks + use_modifiers  |
|      bbmodel.rs  : Native 1-entity ModelEngine 4 (.bbmodel)       |
|      bedrock_hex.rs: OKLab 128x128 RGB proportional fonts         |
|      atlas.rs    : Lossless PNG compression & frame deduplication |
|      pack.rs     : Bedrock .mcpack builder & kaizer:item_display  |
+-------------------------------+-----------------------------------+
                                | Exports HUD / GUI Studio / Dialogue Studio / J2B .zip
                                v
+-------------------------------------------------------------------+
|  Minecraft Server (plugins/) — Java 21 / Paper / Folia / Geyser   |
|  - KaizerCore (plugins/KaizerCore/):                              |
|      Menus (Java holograms + Bedrock forms), RPG Dialogues        |
|      (DialogueManager + DialogueText: ActionBar box, Bedrock HUD  |
|      + choice form, hex colors, auto 4-line parts), Bedrock HUD   |
|      (hidden title), Minimap / World Map, KaizerLive Sync,        |
|      BedrockHex (OKLab RGB gradients), BedrockDisplayBridge       |
|      (ITEM_DISPLAY + BLOCK_DISPLAY + CraftEngine furniture),      |
|      BedrockTextDisplayBridge (LEFT/RIGHT align + V/H billboard), |
|      BedrockModelBridge (1-entity ModelEngine 4),                 |
|      BedrockElytraBridge (2D/3D Elytra sync), BedrockMoreRows,    |
|      BedrockTridentFix. Unified server plugin for KaizerHUD Studio. |
|  - KaizerExtension (plugins/KaizerExtension/):                    |
|      Geyser 2.12+ Extension registering `kaizer:item_display`     |
|      (tx..rrz, tint, bb, mode), `kaizer_meg:*` entities, and      |
|      `kaizer:elytra` on `minecraft:player`.                       |
+-------------------------------------------------------------------+
```

### Key Subsystems & Documentation

Detailed specs and notes live in `docs/` ([docs/README.md](docs/README.md)):
- [docs/DIALOGUE_STUDIO.md](docs/DIALOGUE_STUDIO.md) — Dialogue Studio (DLG) + KaizerCore dialogue runtime: pages, colors, auto text parts, export targets, `.yml` format
- [docs/J2B_PACK_CONVERTER.md](docs/J2B_PACK_CONVERTER.md) — Java-to-Bedrock Pack Converter, BedrockHex V2, ModelEngine 4, Custom Elytra, Spears & Display Bridges
- [docs/HUD_CHANNEL.md](docs/HUD_CHANNEL.md) — Hidden Title data channel protocol
- [docs/HUD_ANIMATION.md](docs/HUD_ANIMATION.md) — Flip-book sprite strips & animation encoding
- [docs/HUD_FORGE.md](docs/HUD_FORGE.md) — Template & theme generator system
- [docs/GUI_STUDIO.md](docs/GUI_STUDIO.md) — GUI Studio architecture & 3D doll / cursor menus
- [docs/GUI_TEMPLATES_PLAN.md](docs/GUI_TEMPLATES_PLAN.md) — GUI template roadmap
- [docs/JAVA_HUD_IMPORT.md](docs/JAVA_HUD_IMPORT.md) — BetterHud / MythicHUD import pipeline
- [docs/JAVA_HUD_EXPORT.md](docs/JAVA_HUD_EXPORT.md) — Java HUD export pipeline

### Contributor Roadmap / Good First Issues

1. **Cross-platform support:** Replace Windows-only `explorer` / `rundll32` calls in `src-tauri/src/lib.rs` with `tauri-plugin-opener` so macOS and Linux contributors can run the desktop app natively.
2. **Internationalization (i18n):** Extract UI strings in `ui/` to JSON locale files (EN, TH, ZH, ES, etc.).
3. **Frontend modularization:** Split large vanilla JS files (`ui/js/hudforge*.js`, `ui/js/controls.js`, `ui/js/guistudio/gs_editor.js`) into clean ES modules.
4. **Rust codegen modularization:** Break `src-tauri/src/codegen.rs` and `src-tauri/src/javahud.rs` into smaller focused submodules.
5. **Additional Java resource pack / HUD adapters:** Expand parser coverage for community resource-pack & hologram plugins.

---

## ภาษาไทย

เอกสารนี้อธิบายโครงสร้างและการทำงานร่วมกันระหว่างโปรแกรม **KaizerHUD Studio** และปลั๊กอินฝั่งเซิร์ฟเวอร์ (**KaizerCore** + **KaizerExtension**) เพื่อให้นักพัฒนาใหม่หาจุดแก้โค้ดได้ทันที

### ภาพรวมการไหลของข้อมูล

- **Frontend (`ui/`):** เขียนด้วย HTML / CSS / Vanilla JS รันใน Tauri WebView แยกเป็น 4 โหมดคือ **HUD Studio** (`ui/index.html`), **GUI Studio** (`ui/gui.html`), **Dialogue Studio** (`ui/dialogue.html`), และ **J2B Pack Converter** (`ui/j2b.html` พร้อมตัวเรนเดอร์ไอคอน 3D WebGL)
- **Desktop Backend (`src-tauri/src/`):** เขียนด้วย Rust
  - `lib.rs` & `storage.rs`: จุดรวม Tauri commands และบันทึก/โหลดโปรเจกต์
  - `codegen.rs`, `overrides.rs`, `minimap.rs`, `export.rs`: สร้าง Bedrock JSON UI, มินิแมพ, `hud.yml`, และส่งออก `.zip`
  - `javahud.rs` & `javaexport.rs`: นำเข้า/ส่งออกคอนฟิก BetterHud / MythicHUD / HappyHUD
  - `guistudio.rs`: ระบบจัดการโปรเจกต์และ export ของ GUI Studio
  - `dialogue.rs`: ธีม, นำเข้า LuxDialogues `.yml` และ export ของ Dialogue Studio (ไฟล์ `.yml` ของบทสนทนา + `.mcpack` Bedrock + pack Java ให้ ItemsAdder / Nexo / Oraxen / CraftEngine)
  - `j2b/`: เอนจินแปลงแพ็ก Java → Bedrock และ Geyser V2 ครบวงจร (`parsers`, `model`, `geometry`, `attachable`, `mappings`, `bbmodel` สำหรับ ModelEngine 4, `bedrock_hex` ฟอนต์ไล่สี 128×128, `atlas` บีบอัด PNG, และ `pack`)
- **Server Plugins (`plugins/`):** เขียนด้วย Java 21 (Paper / Purpur / Folia / Geyser 2.12+)
  - `KaizerCore`: เมนู GUI Studio, **บทสนทนา RPG** (`DialogueManager` + `DialogueText`: กล่องบน ActionBar, HUD + หน้าต่าง choice ของ Bedrock, สี hex, แบ่งข้อความ 4 บรรทัดอัตโนมัติ), HUD Bedrock, มินิแมพ/World Map, KaizerLive Sync, **BedrockHex** (RGB ไล่เฉด), **BedrockDisplayBridge** (`ITEM_DISPLAY` + `BLOCK_DISPLAY` + เฟอร์นิเจอร์ CraftEngine), **BedrockTextDisplayBridge** (จัดแนวซ้าย/ขวา + หมุนแกนเดี่ยว `VERTICAL`/`HORIZONTAL`), **BedrockModelBridge** (ModelEngine 4 แบบ 1 Entity), **BedrockElytraBridge** (ปีก 2D/3D), **MoreRows**, และแก้สามง่ามลอย
  - `KaizerExtension`: Extension ของ Geyser 2.12+ สำหรับลงทะเบียน `kaizer:item_display` (รวม MoLang Billboard `kaizer:bb`, โหมด `kaizer:mode`, สี `kaizer:tint`), `kaizer_meg:*` และ `kaizer:elytra` บน `minecraft:player`
