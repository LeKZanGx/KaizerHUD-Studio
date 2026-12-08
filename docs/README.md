# Documentation Index / สารบัญเอกสาร

[English](#english) · [ภาษาไทย](#ภาษาไทย)

---

## English

### 1. User & Server Owner Guides (No coding required)
- **[USER_GUIDE.md](USER_GUIDE.md)** — Download releases, use HUD Studio / GUI Studio / Dialogue Studio / J2B Pack Converter, export server-ready zips, and install on your server.
- **[DIALOGUE_STUDIO.md](DIALOGUE_STUDIO.md)** — Dialogue Studio (DLG): RPG NPC dialogues for Java + Bedrock, colored text, page Flow, the 4-line box, export for ItemsAdder / Nexo / Oraxen / CraftEngine, `/kcore dlg` commands and the `.yml` format.
- **[J2B_PACK_CONVERTER.md](J2B_PACK_CONVERTER.md)** — Complete guide to converting Java resource packs (ItemsAdder, Nexo, Oraxen, CraftEngine, ModelEngine 4) to Bedrock & Geyser V2, including BedrockHex, Custom Elytra, Spears, Furniture & Holograms.
- **[../plugins/README.md](../plugins/README.md)** — Setup, configuration, and commands for `KaizerCore` (`1.0.8+`) and `KaizerExtension` (`1.0.3+`).

### 2. Developer & Technical Reference
- **[DEVELOPMENT.md](DEVELOPMENT.md)** — Fork, clone, dev mode, unit tests, and building `.exe` / `.jar` from source.
- **[../ARCHITECTURE.md](../ARCHITECTURE.md)** — Codebase map, data flow, and contributor roadmap.
- **[../CONTRIBUTING.md](../CONTRIBUTING.md)** — Pull request workflow and asset licensing guidelines.

| Technical Spec | Topic |
|---|---|
| [DIALOGUE_STUDIO.md](DIALOGUE_STUDIO.md) | Dialogue Studio (`ui/dialogue.html`, `src-tauri/src/dialogue.rs`) + KaizerCore runtime (`DialogueManager`, `DialogueText`): pages, colors, auto text parts, export targets, `.yml` format |
| [J2B_PACK_CONVERTER.md](J2B_PACK_CONVERTER.md) | Java-to-Bedrock converter pipeline (`src-tauri/src/j2b/`), BedrockHex V2, ModelEngine 4 `.bbmodel`, Custom Elytra, Pure-RP Spears & Display Bridges |
| [HUD_CHANNEL.md](HUD_CHANNEL.md) | Hidden Title data channel protocol (Multi-Bank HUD transport used by KaizerCore) |
| [HUD_ANIMATION.md](HUD_ANIMATION.md) | Animated image flip-book strips (Bedrock) & sequence export (BetterHud) |
| [HUD_FORGE.md](HUD_FORGE.md) | HUD Forge pixel-art template generator, palettes, kits, and layouts |
| [GUI_STUDIO.md](GUI_STUDIO.md) | GUI Studio & KaizerCore: mouse cursor menus for Java & forms for Bedrock |
| [GUI_TEMPLATES_PLAN.md](GUI_TEMPLATES_PLAN.md) | Player Head, Player Model (Mannequin), and modern style family roadmap |
| [JAVA_HUD_IMPORT.md](JAVA_HUD_IMPORT.md) | BetterHud / HappyHUD / MythicHUD pack importer pipeline |
| [JAVA_HUD_EXPORT.md](JAVA_HUD_EXPORT.md) | BetterHud / MythicHUD config & resource pack exporter pipeline |

---

## ภาษาไทย

### 1. คู่มือผู้ใช้และเจ้าของเซิร์ฟเวอร์ (ไม่ต้องเขียนโค้ด)
- **[USER_GUIDE.md](USER_GUIDE.md)** — วิธีโหลดไฟล์จาก Releases, ใช้งาน HUD Studio / GUI Studio / Dialogue Studio / J2B Pack Converter, Export และนำไปลงเซิร์ฟเวอร์
- **[DIALOGUE_STUDIO.md](DIALOGUE_STUDIO.md)** — Dialogue Studio (DLG): บทสนทนา NPC แบบ RPG ทั้ง Java และ Bedrock, ข้อความสี, มุมมอง Flow, กล่อง 4 บรรทัด, export ให้ ItemsAdder / Nexo / Oraxen / CraftEngine, คำสั่ง `/kcore dlg` และรูปแบบไฟล์ `.yml`
- **[J2B_PACK_CONVERTER.md](J2B_PACK_CONVERTER.md)** — คู่มือแปลงแพ็ก Java → Bedrock (ItemsAdder, Nexo, Oraxen, CraftEngine, ModelEngine 4) พร้อม BedrockHex, Custom Elytra, หอก 2D, เฟอร์นิเจอร์ และโฮโลแกรม
- **[../plugins/README.md](../plugins/README.md)** — วิธีติดตั้ง ตั้งค่า และคำสั่งของปลั๊กอิน `KaizerCore` (`1.0.8+`) และ `KaizerExtension` (`1.0.3+`)

### 2. คู่มือนักพัฒนาและเอกสารเทคนิค
- **[DEVELOPMENT.md](DEVELOPMENT.md)** — วิธี Fork, Clone, รัน Dev Mode, รัน Test และ Build `.exe` / `.jar` เองจากซอร์สโค้ด
- **[../ARCHITECTURE.md](../ARCHITECTURE.md)** — แผนผังสถาปัตยกรรมระบบและงานที่เปิดรับอาสาสมัคร
- **[../CONTRIBUTING.md](../CONTRIBUTING.md)** — ขั้นตอนการส่ง Pull Request และกฎด้านลิขสิทธิ์ไฟล์

| เอกสารสเปกเทคนิค | หัวข้อ |
|---|---|
| [DIALOGUE_STUDIO.md](DIALOGUE_STUDIO.md) | Dialogue Studio (`ui/dialogue.html`, `src-tauri/src/dialogue.rs`) และระบบใน KaizerCore (`DialogueManager`, `DialogueText`): หน้า, สี, แบ่งข้อความยาวอัตโนมัติ, ปลายทาง export, รูปแบบ `.yml` |
| [J2B_PACK_CONVERTER.md](J2B_PACK_CONVERTER.md) | ระบบแปลงแพ็ก Java → Bedrock (`src-tauri/src/j2b/`), BedrockHex V2, ModelEngine 4 `.bbmodel`, Custom Elytra, หอก 2D และ Display Bridge |
| [HUD_CHANNEL.md](HUD_CHANNEL.md) | ช่องทางส่งข้อมูล HUD ผ่าน Title แบบ Multi-Bank ของ KaizerCore |
| [HUD_ANIMATION.md](HUD_ANIMATION.md) | ระบบรูปภาพเคลื่อนไหว (`flip_book` ฝั่ง Bedrock และ `sequence` ฝั่ง BetterHud) |
| [HUD_FORGE.md](HUD_FORGE.md) | ระบบสร้างเทมเพลต pixel art ของ HUD Forge, พาเลตสี และ layout |
| [GUI_STUDIO.md](GUI_STUDIO.md) | ระบบ GUI Studio และ KaizerCore เมนูเคอร์เซอร์ Java + Form Bedrock |
| [GUI_TEMPLATES_PLAN.md](GUI_TEMPLATES_PLAN.md) | แผนเทมเพลต GUI ชุดใหม่ (Player Head, Player Model 3D, สไตล์โมเดิร์น) |
| [JAVA_HUD_IMPORT.md](JAVA_HUD_IMPORT.md) | ระบบนำเข้าแพ็ค BetterHud / HappyHUD / MythicHUD |
| [JAVA_HUD_EXPORT.md](JAVA_HUD_EXPORT.md) | ระบบส่งออกคอนฟิกและ Resource Pack ไปยัง BetterHud / MythicHUD |
