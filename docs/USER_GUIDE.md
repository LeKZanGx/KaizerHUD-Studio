# User & Server Owner Guide / คู่มือการใช้งานโปรแกรมสำหรับผู้ใช้และเจ้าของเซิร์ฟเวอร์

[English](#english) · [ภาษาไทย](#ภาษาไทย)

> **No coding or compiling required!** If you are a developer looking to fork, clone, or build from source, see [DEVELOPMENT.md](DEVELOPMENT.md).
> **ไม่ต้องเขียนโค้ดและไม่ต้องคอมไพล์เอง!** ถ้าคุณเป็นนักพัฒนาที่ต้องการ Fork / Clone / Build โค้ดเอง ดูที่ [DEVELOPMENT.md](DEVELOPMENT.md)

---

## English

### 1. What to Download

Download ready-to-use files directly from **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**:

| File | Needed for | Where it goes |
|---|---|---|
| `KaizerHUD Studio_*_x64-setup.exe` | Windows Installer *(recommended)* | Run to install with Start Menu / Desktop shortcut |
| `kaizerhud-portable.exe` | Portable edition *(no install needed)* | Double-click and run directly anywhere |
| `KaizerCore-*.jar` (`1.0.8+`) | **HUD Studio + GUI Studio + Dialogue Studio + J2B Server Features** *(required on server)* | Server `plugins/` folder (Paper / Purpur / Folia `1.21.x–26.x`) |
| `KaizerExtension-*.jar` (`1.0.3+`) | **Geyser Extension for J2B** *(3D Furniture/Displays, ModelEngine 4, Custom 2D/3D Elytra — optional if only using HUD/GUI/DLG)* | `plugins/Geyser-Spigot/extensions/` *(or proxy/standalone Geyser `extensions/`)* |

> **Why does the portable `.exe` work without installing?** KaizerHUD Studio is built with Tauri and bundles the entire app UI into one standalone binary using Windows' built-in WebView2 runtime.
>
> **Server dependencies:** [GeyserMC 2.12+](https://geysermc.org/) (+ Floodgate recommended), [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/), and [PacketEvents 2.14+](https://modrinth.com/plugin/packetevents) (recommended for GUI camera lock, BedrockHex packets, Display/Hologram bridges, MoreRows, and Thrown Trident Fix). See [plugins/README.md](../plugins/README.md) for full details.

---

### 2. Using HUD Studio (Bedrock HUD + Optional Java HUD)

1. **Open KaizerHUD Studio** on your computer (from the Start Menu or `kaizerhud-portable.exe`).
2. **Design your HUD:**
   - Add elements from the left toolbar: **Image (`I`)**, **Scoreboard Text (`T`)**, **Player Head (`H`)**, **Status Bar (`B`)**, **XP Level (`X`)**, **Nameplate (`N`)**, **Minimap (`M`)**, or **Hotbar Widgets**.
   - Or click **HUD Forge (`F`)** to generate a full pixel-art HUD from 95+ built-in templates and color themes.
   - *(Optional)* **File → Import Java HUD Pack…** converts an existing BetterHud / MythicHUD / HappyHUD / CustomNameplates pack into a Bedrock HUD.
   - *(Optional)* Switch to **Code (`Ctrl+2`)** or **Split (`Ctrl+3`)** to inspect/edit generated JSON live, or set up **Live Folder Sync** into your local Minecraft `development_resource_packs` folder.
3. **Export (`Ctrl+E`):**
   - Choose your **Geyser server** type (`Spigot/Paper/Purpur/Folia`, `Velocity`, `BungeeCord/Waterfall`, `Geyser Standalone`, `Fabric`, `NeoForge`, or `ViaProxy`). This setting is shared across HUD Studio, GUI Studio, Dialogue Studio, and J2B.
   - Bedrock HUD transport automatically uses hidden **Title (Multi-Bank)** (up to 8 banks / ~2,000 bytes, no bossbar conflicts).
   - *(Optional)* Tick **Also export Java HUD config** if you also run BetterHud or MythicHUD for Java players.
   - Save `KaizerHUD_<namespace>.zip`.
4. **Install on your server:**
   - Drag the zip's `plugins/` folder onto your server's `plugins/` folder (`plugins/KaizerCore/hud/hud.yml` + `plugins/Geyser-Spigot/packs/<namespace>.mcpack`), or copy the Geyser pack to your proxy/standalone Geyser.
   - Restart (for Geyser to load a new pack) or run `/kcore hud reload` after editing `hud.yml`.

---

### 3. Using GUI Studio (Interactive Java & Bedrock Menus)

1. Click **GUI** on the top workspace switcher.
2. Build menu pages using **Images**, **Buttons**, **Texts**, **Shapes (`S`)**, **Icons (`O`)**, **Player Heads / 3D Models**, **Map / World Map**, **Motion animations**, or press **`M`** for **Menu from Template**.
3. Click **File → Export (`Ctrl+E`)**, choose your **Geyser server** type and Java resource pack plugin (`ItemsAdder`, `Nexo`, `Oraxen`, `CraftEngine`, or standalone zip).
4. Copy `plugins/KaizerCore/gui/` (`menus/*.yml` and `studio.yml`), the `.mcpack` for Geyser, and the Java resource pack to their folders, then restart or run `/kcore reload`.

---

### 4. Using Dialogue Studio (RPG NPC Dialogues for Java + Bedrock)

1. Click **DLG** on the top workspace switcher.
2. **Write the pages:** each page has a speaker, up to 4 lines of NPC text, and what happens next (**Choices**, **Next Page**, or **End**). Select text to color it (swatches, hex, gradient, bold / italic), paste `&#RRGGBB` / Birdflop codes, or click any text in the preview to edit it there.
3. **Link pages** in the **Flow** view: drag a choice's ● onto a page; click a line and press **Delete** to unlink.
4. Pick a look in **Templates** / **Style**, then press **▶ Play** to try it like a player. Text longer than the 4-line box is shown in parts automatically.
5. Click **Export (`Ctrl+E`)**: choose your **Geyser server** and the Java pack plugin (**ItemsAdder**, **Nexo**, **Oraxen**, **CraftEngine**, or **Zip only**).
6. Extract the zip onto your server (`plugins/KaizerCore/dialogues/<id>.yml`, the Bedrock `.mcpack`, and the Java pack for your pack plugin), apply the pack (`/iazip`, `/ce reload all`, …), then `/kcore dlg reload` and `/kcore dlg start <id>`. Requires **KaizerCore 1.0.8+**.

👉 Detailed Dialogue Studio guide: **[docs/DIALOGUE_STUDIO.md](DIALOGUE_STUDIO.md)**

---

### 5. Using J2B Pack Converter (Java → Bedrock + Geyser V2)

1. Click **J2B** on the top workspace switcher.
2. **Add your Java pack(s):** Drag-and-drop a Java resource pack `.zip` or plugin folder (**ItemsAdder**, **Nexo**, **Oraxen**, **CraftEngine**, or vanilla 1.21.4+ `items/*.json`), plus optional ModelEngine 4 `.bbmodel` blueprints or existing Bedrock `.mcpack` files to merge.
   - J2B automatically runs **Scan → Convert → Render 3D WebGL Icons** in one step.
3. **Configure options** (BedrockHex RGB font sheets, MoreRows chest UI, Custom Elytra, Pure-RP 2D Spears, ModelEngine 4 native entities, Geyser server folder) and click **Export**.
4. **Install on your server:**
   - Extract the exported zip onto your server (`plugins/Geyser-Spigot/packs/kaizerj2b.mcpack`, `custom_mappings/geyser_item_mappings.json`, and `plugins/KaizerCore/bedrockhex.json`).
   - Install `KaizerCore-*.jar` in `plugins/` and `KaizerExtension-*.jar` in Geyser's `extensions/` folder, then restart.

👉 Detailed J2B guide: **[docs/J2B_PACK_CONVERTER.md](J2B_PACK_CONVERTER.md)**

---

### 6. Built-in Wiki & Community Help

- Press **`F1`** inside the app anytime to open the bilingual **User Guide & Wiki** (`ui/wiki.html`).
- Ask questions or share creations on **[GitHub Discussions](https://github.com/tomzangsad/KaizerHUD-Studio/discussions)** or **[Discord](https://discord.gg/rNGH2SpNs5)**.
- Found a bug? Open an issue via **[GitHub Issues](https://github.com/tomzangsad/KaizerHUD-Studio/issues/new/choose)**.

---

## ภาษาไทย

### 1. ไฟล์ที่ต้องดาวน์โหลด (ไม่ต้องคอมไพล์เอง)

ดาวน์โหลดไฟล์พร้อมใช้งานได้ทันทีจากหน้า **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**:

| ไฟล์ | ใช้ทำอะไร | เอาไปวางที่ไหน |
|---|---|---|
| `KaizerHUD Studio_*_x64-setup.exe` | ตัวติดตั้งโปรแกรมบน Windows *(แนะนำ)* | ดับเบิลคลิกเพื่อติดตั้งลงเครื่อง พร้อมสร้างไอคอน Desktop / Start Menu |
| `kaizerhud-portable.exe` | ตัวโปรแกรมแบบพกพา *(ไม่ต้องติดตั้ง)* | ดับเบิลคลิกเปิดใช้งานได้ทันที |
| `KaizerCore-*.jar` (`1.0.8+`) | **ปลั๊กอินหลักสำหรับ HUD + GUI + DLG + J2B** *(จำเป็นสำหรับเซิร์ฟเวอร์)* | โฟลเดอร์ `plugins/` ของเซิร์ฟเวอร์ (Paper / Purpur / Folia `1.21.x–26.x`) |
| `KaizerExtension-*.jar` (`1.0.3+`) | **Geyser Extension สำหรับ J2B** *(เฟอร์นิเจอร์ 3D/Display, ModelEngine 4, Custom 2D/3D Elytra — ลงเฉพาะเมื่อใช้ J2B)* | `plugins/Geyser-Spigot/extensions/` *(หรือโฟลเดอร์ `extensions/` ของ Geyser Proxy/Standalone)* |

> **ปลั๊กอินพื้นฐานที่เซิร์ฟเวอร์ควรมี:** [GeyserMC 2.12+](https://geysermc.org/) (+ Floodgate), [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/), และ [PacketEvents 2.14+](https://modrinth.com/plugin/packetevents) — ดูรายละเอียดการตั้งค่าทั้งหมดได้ที่ [plugins/README.md](../plugins/README.md)

---

### 2. วิธีใช้งาน HUD Studio (ทำ HUD Bedrock + เสริมฝั่ง Java)

1. **เปิดโปรแกรม KaizerHUD Studio** (จาก Start Menu หรือ `kaizerhud-portable.exe`)
2. **ออกแบบ HUD:**
   - เพิ่มองค์ประกอบจากแถบซ้าย: **Image (`I`)**, **Scoreboard Text (`T`)**, **Player Head (`H`)**, **Status Bar (`B`)**, **XP Level (`X`)**, **Nameplate (`N`)**, **Minimap (`M`)**, หรือ **Hotbar Widgets**
   - หรือกด **HUD Forge (`F`)** สร้าง HUD pixel art สำเร็จรูปกว่า 95 แบบพร้อมธีมสี
   - *(ตัวเลือก)* **File → Import Java HUD Pack…** สำหรับนำเข้า pack จาก BetterHud / MythicHUD / HappyHUD / CustomNameplates
3. **กด Export (`Ctrl+E`):** เลือกประเภท **Geyser server** ที่ใช้อยู่ (แชร์ค่าร่วมกับ GUI, DLG และ J2B) แล้วบันทึก `KaizerHUD_<namespace>.zip`
4. **นำไปติดตั้งบนเซิร์ฟเวอร์:** ลากโฟลเดอร์ `plugins/` ใน zip ไปวางทับ `plugins/` ของเซิร์ฟ (หรือแยกแพ็กไปไว้ที่ Geyser Proxy/Standalone) แล้วรีสตาร์ต หรือพิมพ์ `/kcore hud reload`

---

### 3. วิธีใช้งาน GUI Studio (สร้างเมนูเคอร์เซอร์ Java + Form Bedrock)

1. กดสลับโหมด **GUI** บนแถบด้านบน
2. ออกแบบหน้าเมนูด้วย **Image**, **Button**, **Text**, **Shapes (`S`)**, **Icons (`O`)**, **Player Head / 3D Model**, **Map / World Map**, **Motion animation** หรือกด **`M`** ใช้เทมเพลตสำเร็จรูป
3. กด **Export (`Ctrl+E`)** เลือกเซิร์ฟ Geyser และปลั๊กอิน Resource Pack ฝั่ง Java (`ItemsAdder`, `Nexo`, `Oraxen`, `CraftEngine`, หรือ zip แยก)
4. นำไฟล์ `plugins/KaizerCore/gui/`, `.mcpack` และ Resource Pack Java ไปวางตามตำแหน่ง แล้วรีสตาร์ตหรือพิมพ์ `/kcore reload`

---

### 4. วิธีใช้งาน Dialogue Studio (บทสนทนา NPC แบบ RPG ทั้ง Java และ Bedrock)

1. กดสลับโหมด **DLG** บนแถบด้านบน
2. **เขียนแต่ละหน้า:** ใส่ชื่อคนพูด ข้อความ NPC ได้สูงสุด 4 บรรทัด และเลือกว่าหลังหน้านี้จะทำอะไร (**Choices**, **Next Page** หรือ **End**) เลือกข้อความแล้วกดสีได้ (สีสำเร็จรูป, hex, ไล่สี, ตัวหนา / ตัวเอียง), paste โค้ด `&#RRGGBB` / Birdflop ได้ หรือคลิกข้อความใน preview เพื่อแก้ตรงนั้น
3. **Link หน้า** ในมุมมอง **Flow**: ลากจุด ● ของ choice ไปวางบนหน้า คลิกเส้นแล้วกด **Delete** เพื่อลบ link
4. เลือกหน้าตาที่ **Templates** / **Style** แล้วกด **▶ Play** เพื่อลองเล่นแบบผู้เล่น ข้อความที่ยาวเกินกล่อง 4 บรรทัดจะแบ่งเป็นส่วนให้อัตโนมัติ
5. กด **Export (`Ctrl+E`)** เลือกเซิร์ฟ Geyser และปลั๊กอิน pack ฝั่ง Java (**ItemsAdder**, **Nexo**, **Oraxen**, **CraftEngine** หรือ **Zip only**)
6. แตก zip ลงเซิร์ฟ (`plugins/KaizerCore/dialogues/<id>.yml`, `.mcpack` ของ Bedrock และ pack ฝั่ง Java ของปลั๊กอินที่เลือก) สั่งให้ pack plugin สร้าง pack ใหม่ (`/iazip`, `/ce reload all`, …) แล้ว `/kcore dlg reload` และ `/kcore dlg start <id>` ต้องใช้ **KaizerCore 1.0.8 ขึ้นไป**

👉 คู่มือ Dialogue Studio ฉบับเต็ม: **[docs/DIALOGUE_STUDIO.md](DIALOGUE_STUDIO.md)**

---

### 5. วิธีใช้งาน J2B Pack Converter (แปลงแพ็ก Java → Bedrock + Geyser V2)

1. กดสลับโหมด **J2B** บนแถบด้านบน
2. **เพิ่มแพ็ก Java:** ลากไฟล์ `.zip` หรือโฟลเดอร์ปลั๊กอิน (**ItemsAdder**, **Nexo**, **Oraxen**, **CraftEngine**, หรือแพ็ก 1.21.4+) รวมถึงไฟล์ `.bbmodel` ของ ModelEngine 4 หรือ `.mcpack` เดิมที่ต้องการรวมแพ็ก
   - โปรแกรมจะรัน **Scan → Convert → Render 3D WebGL Icons** ให้อัตโนมัติในขั้นตอนเดียว
3. **ปรับตั้งค่า** (BedrockHex RGB, MoreRows, Custom Elytra, หอก 2D, ModelEngine 4, โฟลเดอร์ Geyser) แล้วกด **Export**
4. **นำไปลงเซิร์ฟเวอร์:** แตกไฟล์ zip ลงเซิร์ฟ (`kaizerj2b.mcpack`, `geyser_item_mappings.json`, `bedrockhex.json`), ลง `KaizerCore-*.jar` ใน `plugins/` และ `KaizerExtension-*.jar` ใน `extensions/` ของ Geyser แล้วรีสตาร์ต

👉 คู่มือ J2B ฉบับเต็ม: **[docs/J2B_PACK_CONVERTER.md](J2B_PACK_CONVERTER.md)**

---

### 6. คู่มือในโปรแกรมและช่องทางช่วยเหลือ

- กด **`F1`** ในโปรแกรมได้ทุกเมื่อเพื่อเปิด **User Guide & Wiki** (ไทย/อังกฤษ)
- พูดคุย สอบถาม หรือแชร์ผลงานได้ที่ **[GitHub Discussions](https://github.com/tomzangsad/KaizerHUD-Studio/discussions)** หรือ **[Discord](https://discord.gg/rNGH2SpNs5)**
- แจ้งบั๊กได้ที่ **[GitHub Issues](https://github.com/tomzangsad/KaizerHUD-Studio/issues/new/choose)**
