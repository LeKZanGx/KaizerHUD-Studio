# Developer & Build Guide / คู่มือนักพัฒนา (Fork, Clone & Build)

[English](#english) · [ภาษาไทย](#ภาษาไทย)

---

## English

This guide is for **developers and contributors** who want to fork/clone the repository, run the editor in dev mode, run tests, or build the desktop app and server plugins from source.

> Looking to **just use** the app and plugins? Go to **[USER_GUIDE.md](USER_GUIDE.md)** and download prebuilt binaries from **[Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**.

### 1. Fork & Clone

1. Click **Fork** on [tomzangsad/KaizerHUD-Studio](https://github.com/tomzangsad/KaizerHUD-Studio).
2. Clone your fork locally:
   ```powershell
   git clone https://github.com/<your-username>/KaizerHUD-Studio.git
   cd KaizerHUD-Studio
   ```

### 2. Repository Layout

| Path | Description |
|---|---|
| `src-tauri/` | Rust / Tauri desktop backend (HUD JSON UI codegen, `.mcpack` export, GUI Studio, Dialogue Studio export (`src-tauri/src/dialogue.rs`), Java HUD import/export, and `src-tauri/src/j2b/` Java-to-Bedrock converter) |
| `ui/` | Desktop editor frontend (vanilla HTML, CSS, JavaScript: `index.html` HUD Studio, `gui.html` GUI Studio, `dialogue.html` Dialogue Studio, `j2b.html` J2B Pack Converter) |
| `plugins/KaizerCore/` | Main server plugin (Paper/Purpur/Folia `1.21.x–26.x`): GUI Studio menus, Bedrock HUD, RPG Dialogues (`DialogueManager`, `DialogueText`), Minimap, BedrockHex, Display/Hologram Bridges, ModelEngine 4, Custom Elytra, MoreRows, Thrown Trident Fix |
| `plugins/KaizerConverter/` | Zero-PC server-side auto-converter (`/kconvert`, Paper/Purpur/Folia): pure-Java headless J2B, `.bbmodel` models, LuxDialogues, and BetterHud / MythicHUD / HappyHUD → Bedrock `.mcpack` + Geyser V2 mappings |
| `plugins/KaizerProxy/` | Velocity proxy bridge plugin: forwards entity properties, Live Sync packs, and `KaizerConverter` `.mcpack` + Geyser `custom_mappings` from backend servers to `Geyser-Velocity` |
| `plugins/KaizerExtension/` | Geyser 2.12+ Extension registering `kaizer:item_display`, `kaizer_meg:*` ModelEngine 4 entities, and `kaizer:elytra` on `minecraft:player` |
| `mcp-server/` | Local zero-dependency Node.js MCP server for AI-assisted GUI Studio workflows |
| `docs/` | Technical specs and contributor notes ([docs/README.md](README.md)) |

### 3. Desktop App (Rust / Tauri)

**Prerequisites:**
- [Rust toolchain](https://rustup.rs/) (`stable`)
- Windows: Visual Studio C++ Build Tools (WebView2 is included in Windows 10/11)

**Run unit tests & check:**
```powershell
cd src-tauri
cargo test --lib
cargo test j2b
cargo test dialogue
cargo check
```

**Run in dev mode** (loads `ui/` from a local dev server for fast frontend edits):
```powershell
.\dev_kaizerhud.bat
```

**Build release executable (`src-tauri/target/release/kaizerhud.exe`) and Windows NSIS installer (`src-tauri/target/release/bundle/nsis/*-setup.exe`):**
```powershell
cd src-tauri
cargo build --release   # standalone .exe only
cargo tauri build       # builds both standalone .exe and NSIS installer (requires tauri-cli)
```
*(Or double-click `build_kaizerhud.bat`. On low-RAM machines, add `-j 1` or set `$env:CARGO_PROFILE_RELEASE_LTO = "false"` temporarily.)*

### 4. Server Plugins (Java 21 + Maven)

**Prerequisites:** JDK 21+ and Maven 3.9+ (the Windows helper `build_kaizercore.bat` locates JDK 21+ and downloads portable Maven into `plugins/.tools/` automatically if needed).

```powershell
# KaizerCore -> plugins/KaizerCore/target/KaizerCore-<version>.jar
cd plugins/KaizerCore
mvn -B clean package

# KaizerConverter -> plugins/KaizerConverter/target/KaizerConverter-<version>.jar
cd ../KaizerConverter
mvn -B clean test package

# KaizerProxy -> plugins/KaizerProxy/target/KaizerProxy-<version>.jar
cd ../KaizerProxy
mvn -B clean package

# KaizerExtension -> plugins/KaizerExtension/target/KaizerExtension-<version>.jar
cd ../KaizerExtension
mvn -B clean package
```

### 5. Next Steps for Contributors

- Architecture & data flow: [ARCHITECTURE.md](../ARCHITECTURE.md)
- Technical specs: [docs/README.md](README.md)
- Contribution workflow & rules: [CONTRIBUTING.md](../CONTRIBUTING.md)

---

## ภาษาไทย

คู่มือนี้สำหรับ **นักพัฒนาและผู้ที่ต้องการร่วมแก้ไขโค้ด** (Fork, Clone, รัน Dev Mode, รัน Test และ Build `.exe` / `.jar` เองจากซอร์สโค้ด)

> ถ้าต้องการ **ดาวน์โหลดไปใช้งานอย่างเดียว** ดูคู่มือผู้ใช้ได้ที่ **[USER_GUIDE.md](USER_GUIDE.md)** และโหลดไฟล์สำเร็จรูปจาก **[Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**

### 1. Fork และ Clone โปรเจกต์

1. กดปุ่ม **Fork** ที่หน้า [tomzangsad/KaizerHUD-Studio](https://github.com/tomzangsad/KaizerHUD-Studio)
2. Clone ลงเครื่อง:
   ```powershell
   git clone https://github.com/<your-username>/KaizerHUD-Studio.git
   cd KaizerHUD-Studio
   ```

### 2. โครงสร้างโฟลเดอร์หลัก

| โฟลเดอร์ | หน้าที่ |
|---|---|
| `src-tauri/` | หลังบ้านฝั่ง Desktop (Rust / Tauri — HUD JSON UI, Export `.mcpack`, GUI Studio, Export ของ Dialogue Studio (`src-tauri/src/dialogue.rs`), Java HUD Import/Export, และ `src-tauri/src/j2b/` ตัวแปลงแพ็ก Java → Bedrock) |
| `ui/` | หน้าจอ Editor ทั้งหมด (HTML / CSS / Vanilla JS: `index.html` HUD, `gui.html` GUI, `dialogue.html` DLG, `j2b.html` J2B) |
| `plugins/KaizerCore/` | ปลั๊กอินเซิร์ฟเวอร์หลัก (Paper / Purpur / Folia `1.21.x–26.x`): เมนู GUI, HUD, บทสนทนา RPG (`DialogueManager`, `DialogueText`), มินิแมพ, BedrockHex, Display/Hologram Bridge, ModelEngine 4, Custom Elytra, MoreRows, แก้สามง่าม |
| `plugins/KaizerConverter/` | ปลั๊กอินแปลงไฟล์บนเซิร์ฟเวอร์โดยตรง (`/kconvert`, Paper / Purpur / Folia): แปลง J2B ด้วย Pure Java, โมเดล `.bbmodel`, LuxDialogues และ BetterHud / MythicHUD / HappyHUD → `.mcpack` + Geyser V2 |
| `plugins/KaizerProxy/` | ปลั๊กอินฝั่ง Velocity Proxy: ส่งต่อ entity properties, Live Sync pack และ `.mcpack` + `custom_mappings` จาก `KaizerConverter` บนเซิร์ฟ Backend เข้า `Geyser-Velocity` |
| `plugins/KaizerExtension/` | Geyser 2.12+ Extension สำหรับลงทะเบียน `kaizer:item_display`, `kaizer_meg:*` และ `kaizer:elytra` |
| `mcp-server/` | Local MCP Server (Node.js ไม่ต้องลงแพ็กเกจเพิ่ม) สำหรับเชื่อมต่อ AI ช่วยสร้าง GUI |
| `docs/` | เอกสารสเปกเทคนิคทั้งหมด ([docs/README.md](README.md)) |

### 3. ฝั่ง Desktop App (Rust / Tauri)

**เครื่องมือที่ต้องมี:**
- [Rust](https://rustup.rs/) (`stable`)
- บน Windows: Visual Studio C++ Build Tools (Windows 10/11 มี WebView2 มาให้อยู่แล้ว)

**รัน Unit Tests และตรวจคอมไพล์:**
```powershell
cd src-tauri
cargo test --lib
cargo test j2b
cargo test dialogue
cargo check
```

**รันโหมดพัฒนา (Dev Mode):**
```powershell
.\dev_kaizerhud.bat
```

**Build ไฟล์ `.exe` ตัวจริงและตัวติดตั้ง Windows NSIS Installer:**
```powershell
cd src-tauri
cargo build --release   # สร้างเฉพาะ .exe แบบพกพา
cargo tauri build       # สร้างทั้ง .exe และตัวติดตั้ง *-setup.exe (ต้องมี tauri-cli)
```
*(หรือดับเบิลคลิก `build_kaizerhud.bat` — หากเครื่อง RAM น้อยให้ใส่ `-j 1` หรือตั้ง `$env:CARGO_PROFILE_RELEASE_LTO = "false"` ชั่วคราว)*

### 4. ฝั่ง Server Plugins (Java 21 + Maven)

**เครื่องมือที่ต้องมี:** JDK 21+ และ Maven 3.9+ (หรือดับเบิลคลิก `build_kaizercore.bat` บน Windows)

```powershell
# KaizerCore
cd plugins/KaizerCore
mvn -B clean package

# KaizerConverter
cd ../KaizerConverter
mvn -B clean test package

# KaizerProxy
cd ../KaizerProxy
mvn -B clean package

# KaizerExtension
cd ../KaizerExtension
mvn -B clean package
```

### 5. อ่านต่อสำหรับผู้ร่วมพัฒนา

- ผังการทำงานและจุดเริ่มแก้โค้ด: [ARCHITECTURE.md](../ARCHITECTURE.md)
- สารบัญสเปกเทคนิค: [docs/README.md](README.md)
- กติกาการส่ง Pull Request: [CONTRIBUTING.md](../CONTRIBUTING.md)
