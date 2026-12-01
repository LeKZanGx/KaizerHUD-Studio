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
| `kaizerhud-portable.exe` | Portable edition *(no install needed)* | Double-click and run directly anywhere (`kaizerhud.exe` in `v1.0.0`) |
| `KaizerCore-1.0.1.jar` | **HUD Studio + GUI Studio** (required on server; replaces KaizerMultiBar + KaizerUI — remove those) | Server `plugins/` folder (Paper / Purpur / Folia 1.21+) |

> **Why does the portable `.exe` work without installing?** KaizerHUD Studio is built with Tauri and bundles the entire app UI into one standalone ~5 MB binary using Windows' built-in WebView2 runtime. Choose `*-setup.exe` if you prefer a classic installer, or `kaizerhud-portable.exe` if you want zero setup.
>
> **Server dependencies:** [GeyserMC](https://geysermc.org/) (+ Floodgate recommended), [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/), and optionally [PacketEvents](https://modrinth.com/plugin/packetevents). See [plugins/README.md](../plugins/README.md) for full plugin configuration.

---

### 2. Using HUD Studio (Bedrock HUD + Optional Java HUD)

1. **Open KaizerHUD Studio** on your computer (from the Start Menu if installed, or double-click `kaizerhud-portable.exe`).
2. **Design your HUD:**
   - Add elements from the left toolbar: **Image (`I`)**, **Scoreboard Text (`T`)**, **Player Head (`H`)**, **Status Bar (`B`)**, **XP Level (`X`)**, **Nameplate (`N`)**, **Minimap (`M`)**, or **Hotbar Widgets**.
   - Or click **HUD Forge (`F`)** to generate a full pixel-art HUD from 95+ built-in templates and color themes.
   - *(Optional)* **File → Import Java HUD Pack…** lets you convert an existing BetterHud / MythicHUD / HappyHUD / CustomNameplates pack into a Bedrock HUD.
   - *(Optional)* Switch to **Code (`Ctrl+2`)** or **Split (`Ctrl+3`)** to inspect/edit generated JSON live, or set up **Live Folder Sync** into your local Minecraft `development_resource_packs` folder.
3. **Export (`Ctrl+E`):**
   - Choose your **Geyser server** type (`Spigot/Paper/Purpur/Folia`, `Velocity`, `BungeeCord/Waterfall`, `Geyser Standalone`, `Fabric`, `NeoForge`, or `ViaProxy`). This setting is shared with GUI Studio so the Bedrock `.mcpack` lands in the exact folder your server uses.
   - Bedrock HUD transport automatically uses hidden **Title (Multi-Bank)** (up to 8 banks / ~2,000 bytes, no bossbar conflicts).
   - *(Optional)* Tick **Also export Java HUD config** if you also run BetterHud or MythicHUD for Java players (saved inside the same zip under `plugins/`).
   - Save `KaizerHUD_<namespace>.zip`.
4. **Install on your server:**
   - For Geyser on Spigot/Paper/Purpur/Folia: drag the zip's `plugins/` folder straight onto your server's `plugins/` folder (`plugins/KaizerCore/hud/hud.yml` + `plugins/Geyser-Spigot/packs/<namespace>.mcpack`).
   - For Geyser on a proxy or Standalone: copy the Geyser pack folder (`plugins/geyser-velocity/`, `plugins/Geyser-BungeeCord/`, or `packs/`) onto Geyser, and `plugins/KaizerCore/` onto the backend server (or use **Live** to push directly).
   - Restart (for Geyser to load a new pack) or run `/kcore hud reload` after editing `hud.yml`.

---

### 3. Using GUI Studio (Interactive Java & Bedrock Menus)

1. Click the **GUI** workspace switch on the top title bar (or **File → Switch to GUI Studio**).
2. Build menu pages using **Images**, **Buttons**, **Texts**, **Shapes (`S`)**, **Icons (`O`)**, **Player Heads / 3D Models**, **Map / World Map**, **Motion animations**, or press **`M`** for **Menu from Template**.
3. Click **File → Export (`Ctrl+E`)**, choose your **Geyser server** type (shared with HUD Studio), and choose your Java resource pack plugin (`ItemsAdder`, `Nexo`, `Oraxen`, `CraftEngine`, or standalone zip).
4. Follow the generated `README_KaizerCore.txt` inside the exported zip:
   - Put `KaizerCore-1.0.1.jar` in `plugins/`.
   - Copy `plugins/KaizerCore/gui/` (`menus/*.yml` and `studio.yml`), the `.mcpack` for Geyser, and the Java resource pack to their folders.
   - Restart the server or run `/kcore reload`.

---

### 4. Built-in Wiki & Community Help

- Press **`F1`** inside the app anytime to open the bilingual **User Guide & Wiki** (`ui/wiki.html`).
- Ask questions or share HUDs on **[GitHub Discussions](https://github.com/tomzangsad/KaizerHUD-Studio/discussions)** or **[Discord](https://discord.gg/rNGH2SpNs5)**.
- Found a bug? Open an issue via **[GitHub Issues](https://github.com/tomzangsad/KaizerHUD-Studio/issues/new/choose)**.

---

## ภาษาไทย

### 1. ไฟล์ที่ต้องดาวน์โหลด (ไม่ต้องคอมไพล์เอง)

ดาวน์โหลดไฟล์พร้อมใช้งานได้ทันทีจากหน้า **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**:

| ไฟล์ | ใช้ทำอะไร | เอาไปวางที่ไหน |
|---|---|---|
| `KaizerHUD Studio_*_x64-setup.exe` | ตัวติดตั้งโปรแกรมบน Windows *(แนะนำ)* | ดับเบิลคลิกเพื่อติดตั้งลงเครื่อง พร้อมสร้างไอคอนหน้า Desktop / Start Menu |
| `kaizerhud-portable.exe` | ตัวโปรแกรมแบบพกพา *(ไม่ต้องติดตั้ง)* | ดับเบิลคลิกเปิดใช้งานได้ทันที (ใน `v1.0.0` จะชื่อ `kaizerhud.exe`) |
| `KaizerCore-1.0.1.jar` | **สำหรับ HUD Studio + GUI Studio** *(จำเป็น ใช้แทน KaizerMultiBar + KaizerUI ให้ถอดสองตัวนั้นออก)* | โฟลเดอร์ `plugins/` ของเซิร์ฟเวอร์ (Paper / Purpur / Folia 1.21+) |

> **ทำไมโหลดแค่ไฟล์ `.exe` เดียวก็เปิดใช้ได้เลย?** เพราะตัวโปรแกรมพัฒนาด้วย Tauri ซึ่งรวมหน้าจอ UI และโค้ดทั้งหมดเข้าไปในไฟล์เดียว (ประมาณ 5 MB) และเรียกใช้ WebView2 ที่มีมาให้แล้วใน Windows 10/11 จึงใช้งานได้ทันทีแบบ Portable ครับ ส่วนใครชอบแบบติดตั้งผ่าน Wizard ก็เลือกโหลดไฟล์ `*-setup.exe` ได้เลยครับ
>
> **ปลั๊กอินพื้นฐานที่เซิร์ฟเวอร์ควรมี:** [GeyserMC](https://geysermc.org/) (+ Floodgate), [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/), และ [PacketEvents](https://modrinth.com/plugin/packetevents) (แนะนำ) — ดูวิธีตั้งค่าและคำสั่งปลั๊กอินทั้งหมดได้ที่ [plugins/README.md](../plugins/README.md)

---

### 2. วิธีใช้งาน HUD Studio (ทำ HUD Bedrock + เสริมฝั่ง Java)

1. **เปิดโปรแกรม KaizerHUD Studio** บนเครื่องของคุณ (จาก Start Menu หรือเปิด `kaizerhud-portable.exe`)
2. **ออกแบบ HUD:**
   - เพิ่มองค์ประกอบจากแถบซ้าย: **Image (`I`)**, **Scoreboard Text (`T`)**, **Player Head (`H`)**, **Status Bar (`B`)**, **XP Level (`X`)**, **Nameplate (`N`)**, **Minimap (`M`)**, หรือ **Hotbar Widgets**
   - หรือกดปุ่ม **HUD Forge (`F`)** เพื่อสร้าง HUD สไตล์ pixel art สำเร็จรูปกว่า 95 แบบพร้อมธีมสี
   - *(ตัวเลือก)* **File → Import Java HUD Pack…** สำหรับนำเข้า pack จาก BetterHud / MythicHUD / HappyHUD / CustomNameplates มาแปลงเป็น HUD Bedrock
   - *(ตัวเลือก)* สลับไปหน้า **Code (`Ctrl+2`)** หรือ **Split (`Ctrl+3`)** เพื่อดู/แก้โค้ด JSON สดๆ หรือเปิด **Live Folder Sync** ซิงก์ลงโฟลเดอร์ `development_resource_packs` ของ Minecraft เพื่อเทสต์ทันที
3. **กด Export (`Ctrl+E`):**
   - เลือกประเภท **Geyser server** ที่ใช้อยู่ (`Spigot/Paper/Purpur/Folia`, `Velocity`, `BungeeCord/Waterfall`, `Geyser Standalone`, `Fabric`, `NeoForge`, หรือ `ViaProxy`) ค่านี้ใช้ร่วมกับ GUI Studio เพื่อให้โฟลเดอร์ `.mcpack` ตรงกับเซิร์ฟจริง
   - ช่องทางส่งข้อมูล Bedrock HUD ใช้ **Hidden Title (Multi-Bank)** อัตโนมัติ (สูงสุด 8 banks / ~2,000 ไบต์ ไม่ชน Bossbar ของปลั๊กอินอื่น)
   - *(ตัวเลือก)* ติ๊ก **Also export Java HUD config** เพื่อรวมคอนฟิก BetterHud / MythicHUD ฝั่ง Java ไว้ใน zip เดียวกันใต้ `plugins/`
   - บันทึกไฟล์ `KaizerHUD_<namespace>.zip`
4. **นำไปติดตั้งบนเซิร์ฟเวอร์:**
   - ถ้าใช้ Geyser บน Spigot/Paper/Purpur/Folia: ลากโฟลเดอร์ `plugins/` ใน zip ไปวางทับ `plugins/` ของเซิร์ฟได้เลย (`plugins/KaizerCore/hud/hud.yml` + `plugins/Geyser-Spigot/packs/<namespace>.mcpack`)
   - ถ้าใช้ Geyser บน Proxy หรือ Standalone: นำโฟลเดอร์ Geyser (`plugins/geyser-velocity/`, `plugins/Geyser-BungeeCord/`, หรือ `packs/`) ไปวางที่ Geyser และนำ `plugins/KaizerCore/` ไปวางที่เซิร์ฟหลัก (หรือกด **Live** เพื่อส่งขึ้นเซิร์ฟ)
   - รีสตาร์ตเซิร์ฟเวอร์ (เพื่อให้ Geyser โหลด pack ใหม่) หรือรัน `/kcore hud reload` หลังแก้ `hud.yml`

---

### 3. วิธีใช้งาน GUI Studio (สร้างเมนูเคอร์เซอร์ Java + Form Bedrock)

1. กดปุ่มสลับโหมด **GUI** บนแถบด้านบนของโปรแกรม (หรือเมนู **File → Switch to GUI Studio**)
2. ออกแบบหน้าเมนูด้วย **Image**, **Button**, **Text**, **Shapes (`S`)**, **Icons (`O`)**, **Player Head / 3D Model**, **Map / World Map**, **Motion animation** หรือกด **`M`** เพื่อใช้ **Menu from Template**
3. กด **File → Export (`Ctrl+E`)** เลือกประเภท **Geyser server** (ใช้ค่าร่วมกับ HUD Studio) และเลือกปลั๊กอิน Resource Pack ฝั่ง Java ที่เซิร์ฟเวอร์ใช้อยู่ (`ItemsAdder`, `Nexo`, `Oraxen`, `CraftEngine`, หรือ zip แยก)
4. ทำตามขั้นตอนในไฟล์ `README_KaizerCore.txt` ที่อยู่ใน zip:
   - ใส่ `KaizerCore-1.0.1.jar` ลงใน `plugins/`
   - นำโฟลเดอร์ `plugins/KaizerCore/gui/` (`menus/*.yml` และ `studio.yml`), ไฟล์ `.mcpack` สำหรับ Geyser, และ Resource Pack ฝั่ง Java ไปวางให้ตรงตำแหน่ง แล้วรีสตาร์ตหรือพิมพ์ `/kcore reload`

---

### 4. คู่มือในโปรแกรมและช่องทางช่วยเหลือ

- กด **`F1`** ในโปรแกรมได้ทุกเมื่อเพื่อเปิด **User Guide & Wiki** (รองรับทั้งไทยและอังกฤษ)
- พูดคุย สอบถาม หรือแชร์ผลงาน HUD/GUI ได้ที่ **[GitHub Discussions](https://github.com/tomzangsad/KaizerHUD-Studio/discussions)** หรือ **[Discord](https://discord.gg/rNGH2SpNs5)**
- พบปัญหาหรือบั๊ก แจ้งได้ที่ **[GitHub Issues](https://github.com/tomzangsad/KaizerHUD-Studio/issues/new/choose)**
