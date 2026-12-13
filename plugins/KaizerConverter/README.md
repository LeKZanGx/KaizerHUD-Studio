# KaizerConverter (`KaizerConverter-1.0.0.jar`)

[English](#english) · [ภาษาไทย](#ภาษาไทย)

> Full guide & feature reference: **[docs/KAIZER_CONVERTER.md](../../docs/KAIZER_CONVERTER.md)**

---

## English

**Zero-PC server-side converter plugin** for Paper / Purpur / Folia (`1.21.x–26.x`, Java 21+). Run `/kconvert` directly on your server to convert:
- **Resource Packs** (CraftEngine, ItemsAdder, Nexo, Oraxen, or `input/*.zip`) → `kaizerj2b.mcpack` + Geyser V2 `geyser_item_mappings.json` / `geyser_block_mappings.json`
- **3D Entity Models** (BetterModel / ModelEngine `.bbmodel`) → native 1-Entity Bedrock models
- **Chest GUIs, Tooltips, Emoji Fonts & BedrockHex V2** → auto-aligned `ui/chest_screen.json`, `kaizer_tooltips.json`, `bedrockhex.json`
- **Dialogues** (LuxDialogues) → `KaizerCore/dialogues/*.yml` + `KaizerDialogue_kzdlg.mcpack`
- **HUDs** (BetterHud, MythicHUD, HappyHUD) → `KaizerCore/hud/hud.yml` + `custom_hud.mcpack`

**Requires:** `KaizerCore`, `Geyser 2.12+`, and **`Floodgate`** (on Velocity networks: install `Floodgate-Velocity` + `KaizerProxy` on Velocity, set `send-floodgate-data: true` in Velocity's `plugins/floodgate/config.yml`, and copy `plugins/floodgate/key.pem` to `Floodgate-Spigot` on every Backend).

### Build & Test from Source
```powershell
cd plugins/KaizerConverter
mvn -B clean test package
# Output: plugins/KaizerConverter/target/KaizerConverter-1.0.0.jar
```

---

## ภาษาไทย

**ปลั๊กอินแปลงไฟล์ Java → Bedrock บนเซิร์ฟเวอร์โดยตรง (ไม่ต้องใช้คอมพิวเตอร์)** สำหรับ Paper / Purpur / Folia (`1.21.x–26.x`, Java 21+) พิมพ์ `/kconvert` คำสั่งเดียวเพื่อแปลง:
- **Resource Pack** (CraftEngine, ItemsAdder, Nexo, Oraxen หรือ `input/*.zip`) → `kaizerj2b.mcpack` + `geyser_item_mappings.json` / `geyser_block_mappings.json`
- **โมเดล 3D** (BetterModel / ModelEngine `.bbmodel`) → โมเดล 1-Entity ฝั่ง Bedrock
- **Chest GUI, Tooltip, Emoji Font และ BedrockHex V2** → จัดตำแหน่ง GUI อัตโนมัติ + สร้าง `bedrockhex.json`
- **บทสนทนา** (LuxDialogues) → `KaizerCore/dialogues/*.yml` + `KaizerDialogue_kzdlg.mcpack`
- **HUD** (BetterHud, MythicHUD, HappyHUD) → `KaizerCore/hud/hud.yml` + `custom_hud.mcpack`

**ปลั๊กอินที่ต้องมีคู่กัน:** `KaizerCore`, `Geyser 2.12+` และ **`Floodgate`** (ถ้าใช้ Velocity: ลง `Floodgate-Velocity` + `KaizerProxy` บน Velocity, ตั้ง `send-floodgate-data: true` ใน `plugins/floodgate/config.yml` บน Velocity, และก๊อปปี้ `plugins/floodgate/key.pem` ไปวางให้ตรงกันที่ `Floodgate-Spigot` บน Backend)

อ่านคู่มือเต็ม (วิธีติดตั้งแบบเซิร์ฟเดี่ยว / Velocity และคำสั่งทั้งหมด) ได้ที่ **[docs/KAIZER_CONVERTER.md](../../docs/KAIZER_CONVERTER.md)**
