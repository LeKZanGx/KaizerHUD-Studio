# KaizerExtension (Geyser 2.12+ Extension)

[English](#english) · [ภาษาไทย](#ภาษาไทย)

---

## English

**KaizerExtension** (`1.0.2+`) is the companion **GeyserMC 2.12+ Extension** for **KaizerHUD Studio (J2B)** and **KaizerCore** — built exclusively on official Geyser 2.12+ Custom Entity & Entity Property APIs (**zero `GeyserUtils` required**).

### What It Registers
1. **Universal `kaizer:item_display` (`DisplayEntityRegistrar`)**
   - Swaps packet-only proxy entities spawned by `KaizerCore`'s `BedrockDisplayBridge` (ID range `1,860,000,000..1,899,999,999`) to `kaizer:item_display` with zero-size non-blocking hitboxes.
   - Registers **15 MoLang entity properties**:
     - `kaizer:tx/ty/tz`, `kaizer:rx/ry/rz`, `kaizer:sx/sy/sz`, `kaizer:rrx/rry/rrz` (full 12-DOF `T * L * S * R` transforms)
     - `kaizer:tint` (18-bit packed RGB hurt/bone overlay tint)
     - `kaizer:bb` (`0=FIXED, 1=VERTICAL, 2=HORIZONTAL, 3=CENTER` — native 60fps client-side billboard)
     - `kaizer:mode` (`0=custom attachable, 1=vanilla block, 2=vanilla flat item, 3=vanilla tool/sword`)
2. **Native 1-Entity ModelEngine 4 Entities (`ModelEntityRegistrar`)**
   - Scans `kaizer_models.json` from loaded Geyser resource packs and registers every `kaizer_meg:<model_id>` entity + 24-bit animation/visibility bitmask properties (`kaizer:a*`, `kaizer:b*`, `kaizer:tint`).
   - Automatically yields if `GeyserModelEngine` is installed.
3. **Custom 2D & 3D Elytra Property (`ElytraPropertyRegistrar`)**
   - Scans `kaizer_elytras.json` from loaded Geyser packs and registers `kaizer:elytra` on `minecraft:player` so `KaizerCore`'s `BedrockElytraBridge` can sync custom 2D static, 2D animated, and 3D animated chest gliders with 100% native Bedrock gliding.

### Installation
1. Download `KaizerExtension-*.jar` from **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**.
2. Place it in your Geyser `extensions/` folder:
   - Spigot/Paper/Purpur/Folia: `plugins/Geyser-Spigot/extensions/KaizerExtension-*.jar`
   - Velocity / BungeeCord / Standalone: `<geyser>/extensions/KaizerExtension-*.jar`
3. Install **`KaizerCore-1.0.7.jar`** in your Paper/Purpur/Folia server's `plugins/` folder and export your pack via **KaizerHUD Studio → J2B**.
4. Restart the server.

### Configuration (`extensions/KaizerExtension/config.yml`)
```yaml
display-entity: true
model-entities: true
custom-elytras: true
auto-detect-conflicts: true
```

### Build from Source
```powershell
cd plugins/KaizerExtension
mvn -B clean package
```

---

## ภาษาไทย

**KaizerExtension** (`1.0.2+`) คือ **Geyser 2.12+ Extension** คู่หูของ **KaizerHUD Studio (J2B)** และ **KaizerCore** ที่ใช้ API แท้ของ Geyser 2.12+ (**ไม่ต้องลง `GeyserUtils`**)

### สิ่งที่ลงทะเบียนให้ Bedrock
1. **`kaizer:item_display`** — Entity กลางสำหรับแสดงเฟอร์นิเจอร์ 3D (CraftEngine / IA / Nexo / Oraxen), `BLOCK_DISPLAY`, และ `ITEM_DISPLAY` (FancyHolograms ฯลฯ) พร้อม property 15 ตัว (`tx..rrz`, `tint`, `bb` หมุน Billboard 60fps ฝั่ง Client, และ `mode` ปรับมุมบล็อก/ไอเท็ม)
2. **`kaizer_meg:*` (ModelEngine 4)** — สแกน `kaizer_models.json` ในแพ็ก Geyser เพื่อลงทะเบียนมอนสเตอร์และสกิล VFX แบบ 1 Entity ต่อตัว (หลบให้อัตโนมัติถ้าลง `GeyserModelEngine` ไว้)
3. **`kaizer:elytra`** — สแกน `kaizer_elytras.json` และลงทะเบียน property ปีกบน `minecraft:player` เพื่อให้ปีก 2D/3D แสดงครบทั้ง F5, หน้ากระเป๋า และคนอื่นโดยยังคงการร่อนแบบ Bedrock แท้ 100%

### วิธีติดตั้ง
1. นำไฟล์ `KaizerExtension-*.jar` ไปวางในโฟลเดอร์ `extensions/` ของ Geyser (เช่น `plugins/Geyser-Spigot/extensions/`)
2. ลง `KaizerCore-*.jar` ใน `plugins/` ของเซิร์ฟเวอร์และใช้แพ็กที่ Export จากแท็บ **J2B**
3. รีสตาร์ตเซิร์ฟเวอร์
