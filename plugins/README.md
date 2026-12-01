# Companion Server Plugin (`KaizerCore`)

[English](#english) · [ภาษาไทย](#ภาษาไทย)

> **Looking to just install the plugin?** Start with **Part 1 (For Server Owners)** and download `KaizerCore-*.jar` from **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**.
> **ต้องการโหลดไปลงเซิร์ฟเวอร์อย่างเดียว?** ดู **ส่วนที่ 1 (สำหรับเจ้าของเซิร์ฟเวอร์)** และดาวน์โหลด `KaizerCore-*.jar` จาก **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**

---

## English

### Part 1: For Server Owners (Download, Install & Configure)

| Plugin | Version | Used with | Put in |
|---|---|---|---|
| `KaizerCore-1.0.1.jar` | `1.0.1` | **HUD Studio + GUI Studio** *(Bedrock HUD, minimap, menus)* | `plugins/` on Paper / Purpur / Folia `1.21.x–26.x` |

**KaizerCore** is the one plugin for everything KaizerHUD Studio makes: GUI Studio menus (TextDisplay holograms + a mouse cursor for Java, server forms for Bedrock), the Bedrock HUD from HUD Studio (sent as a hidden title, Multi-Bank up to ~2,000 bytes), and the Bedrock minimap. It replaces **KaizerUI** and **KaizerMultiBar** (Studio 1.1.0+).

**Server requirements:**
- **Required:** Paper / Purpur / Folia `1.21.x–26.x` (Java 21+)
- **Recommended:** [PacketEvents](https://modrinth.com/plugin/packetevents) (camera lock so the mouse moves a cursor; pauses the Bedrock HUD while other plugins' titles show), [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/), [Geyser + Floodgate](https://geysermc.org/) (Bedrock forms, HUD and minimap)

**Installation:**
1. Download `KaizerCore-*.jar` from **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)** into `plugins/`. Moving from the old plugins: remove `KaizerUI-*.jar` and `KaizerMultiBar-*.jar` — the first start copies their settings, menus and HUD into `plugins/KaizerCore/` (their folders are left as they were).
2. Export from Studio and drag the zip's `plugins/` folder onto your server's (`README_KaizerCore.txt` in the GUI export says where each file goes):

   | File | Made by |
   |---|---|
   | `plugins/KaizerCore/config.yml` | the plugin — your settings, Studio never writes it |
   | `plugins/KaizerCore/hud/hud.yml` | HUD Studio (`Ctrl+E` → `KaizerHUD_<namespace>.zip`) |
   | `plugins/KaizerCore/gui/studio.yml`, `gui/menus/*.yml` | GUI Studio (`Ctrl+E` → `KaizerUI_<namespace>.zip`) |
   | `plugins/Geyser-Spigot/packs/*.mcpack` *(or your chosen Geyser server folder)* | Bedrock packs for HUD and GUI (shared Geyser selector supports Spigot/Paper, Velocity, BungeeCord, Standalone, Fabric, NeoForge, ViaProxy) |

3. Restart the server, or `/kcore reload` (menus) and `/kcore hud reload` (HUD).

**Commands** (`/kui` still works for `/kcore`):
- `/kcore open <menu> [player]`, `close [player]`, `list`, `reload`, `fov <deg>`, `speed <x>`
- `/kcore hud [toggle|reload|status]` — same as `/kzbos` (toggle the HUD per player / reload `hud/hud.yml`)
- `/kcore minimap [on|off|status]`
- `/kcore link` · `unlink` · `live` — KaizerLive Sync

**Permissions** keep their old names: `kaizerui.use`, `kaizerui.admin`, `kaizerui.live`, `kaizerui.minimap`, `kaizerui.update`, `kaizermultibar.command`, `kaizermultibar.show`. The `%kaizerbar_…%` placeholders are unchanged too.

**Bedrock HUD:** the HUD data goes out as a hidden title, sent when it changes and again every `bossbar.channel-resend-ticks` (`hud/hud.yml`, default `100`). Another plugin's title pauses it until that title is gone (`hud.pause-for-other-titles` in `config.yml`, needs PacketEvents).

**Minimap & World Map (Java + Bedrock):** set `minimap.enabled: true` in `config.yml`, then add a **Minimap** element in HUD Studio (position, `Size (px)`, square / circle, Detail `32 / 40 / 48`, custom frame, rotating 16-direction arrow, and up to 5 nearest home pins from **EssentialsX**, **CMI**, or **HuskHomes**).
- **Bedrock HUD:** drawn by the exported HUD pack (or `minimap.own-pack` fallback at top-right).
- **Java HUD:** export the Java HUD for **BetterHud** (uses `%kaizercore_minimap_...%` via PlaceholderAPI), otherwise Java players get an off-hand map (`minimap.java`).
- **Nether / roofed worlds:** draws a cave layer around the player's Y level (`minimap.roofed-worlds: cave|off`).
- **GUI Studio Map / World Map:** shows live area or explored per-world maps (saved in `plugins/KaizerCore/maps/`) on both Java holograms and Bedrock forms, with pan/zoom actions (`map:up|down|left|right|in|out|home`) and `{home_*}` / `{world_*}` tokens. Not on Folia.

**Button actions worth knowing** (set them in GUI Studio's Action Builder):

| Action | What it does |
|---|---|
| `cooldown:24h@daily \| &cCome back in {cooldown:daily}` | Per-player wait between uses (s / m / h / d / w), kept after restarts |
| `limit:3/day@spins \| &cNo spins left` | Uses per day / week / month / ever |
| `require:%player_level% >= 10 \| &cLevel 10 needed` | Gate on a condition or `perm:<node>` |

A cooldown or limit counts only when every action of the button went through (a failed purchase is not counted).

**Text placeholders** (any menu text, after PlaceholderAPI): `{bar:%value%/%max%:20:&a■:&8■}` progress bar · `{countdown:2026-12-31 20:00|Started!}`, `{countdown:daily 20:00}`, `{countdown:weekly sat 20:00}` · `{cooldown:key}`, `{uses:key}`, `{ready:key}`.

**KaizerLive Sync:** `live-sync:` in `config.yml` (port 28420, `public-address`, `allowed-ips`). Run `/kcore link` in game and enter the code in Studio → **Live**. Drafts are seen only by players with `kaizerui.live`; Publish writes the files (backups in `plugins/KaizerCore/backups/`), updates the ItemsAdder / CraftEngine pack and gives Bedrock players the new pack at their next join. HUD Studio's **Live** button sends the HUD (`hud/hud.yml` + its Bedrock pack) the same way.

**Updates:** the plugin tells the console and ops (`kaizerui.update`) when a newer jar is on GitHub Releases (`update-check: false` to turn off).
**More:** [KaizerCore/README.md](KaizerCore/README.md) · [Java API](KaizerCore/API.md) · [docs/GUI_STUDIO.md](../docs/GUI_STUDIO.md)

---

### Part 2: For Developers (Build from Source)

> Full fork, clone, Rust desktop app, and Java plugin build instructions live in **[docs/DEVELOPMENT.md](../docs/DEVELOPMENT.md)**.

- **Prerequisites:** JDK 21+ and Maven 3.9+ (the Windows helper `build_kaizercore.bat` finds JDK 21+ and downloads a portable Maven into `plugins/.tools/` if needed).
- **Build:**
  ```powershell
  # KaizerCore -> plugins/KaizerCore/target/KaizerCore-<version>.jar
  cd plugins/KaizerCore
  mvn -B clean package
  ```
- Sources live under `plugins/KaizerCore/src/kz/kaizercore/` (`sourceDirectory` in `pom.xml`, not `src/main/java`).
- `plugins/KaizerUI/` and `plugins/KaizerMultiBar/` are the two older plugins KaizerCore replaces; they stay in the repo but are no longer built by CI or released.

---

## ภาษาไทย

### ส่วนที่ 1: สำหรับเจ้าของเซิร์ฟเวอร์ (ดาวน์โหลด ติดตั้ง และตั้งค่า)

| ปลั๊กอิน | เวอร์ชัน | ใช้คู่กับ | นำไปวางที่ |
|---|---|---|---|
| `KaizerCore-1.0.1.jar` | `1.0.1` | **HUD Studio + GUI Studio** *(HUD Bedrock, มินิแมพ, เมนู)* | โฟลเดอร์ `plugins/` บน Paper / Purpur / Folia `1.21.x–26.x` |

**KaizerCore** คือปลั๊กอินตัวเดียวสำหรับทุกอย่างที่ KaizerHUD Studio สร้าง: เมนูจาก GUI Studio (Java เป็น TextDisplay hologram + เคอร์เซอร์เมาส์, Bedrock เป็น server form), HUD ฝั่ง Bedrock จาก HUD Studio (ส่งผ่าน hidden title แบบ Multi-Bank สูงสุด ~2,000 ไบต์) และมินิแมพฝั่ง Bedrock ใช้แทน **KaizerUI** และ **KaizerMultiBar** (Studio 1.1.0 ขึ้นไป)

**ปลั๊กอินที่เซิร์ฟเวอร์ต้องมี:**
- **จำเป็น:** Paper / Purpur / Folia `1.21.x–26.x` (Java 21+)
- **แนะนำ:** [PacketEvents](https://modrinth.com/plugin/packetevents) (ล็อคกล้องให้เมาส์เป็นเคอร์เซอร์ และหยุด HUD Bedrock ชั่วคราวตอนปลั๊กอินอื่นส่ง title), [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/), [Geyser + Floodgate](https://geysermc.org/) (form, HUD และมินิแมพของ Bedrock)

**วิธีติดตั้ง:**
1. ดาวน์โหลด `KaizerCore-*.jar` จาก **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)** ไปใส่ใน `plugins/` ถ้าย้ายจากปลั๊กอินเก่า ให้ถอด `KaizerUI-*.jar` และ `KaizerMultiBar-*.jar` ออก ครั้งแรกที่เปิดจะคัดลอกค่าตั้ง เมนู และ HUD เดิมมาไว้ที่ `plugins/KaizerCore/` ให้เอง (โฟลเดอร์เก่าไม่ถูกแตะ)
2. Export จาก Studio แล้วลากโฟลเดอร์ `plugins/` ใน zip ไปวางทับ `plugins/` ของเซิร์ฟ (ไฟล์ `README_KaizerCore.txt` ใน zip ของ GUI บอกว่าแต่ละไฟล์ไปที่ไหน):

   | ไฟล์ | มาจาก |
   |---|---|
   | `plugins/KaizerCore/config.yml` | ตัวปลั๊กอิน — ค่าตั้งของคุณ Studio ไม่เขียนทับ |
   | `plugins/KaizerCore/hud/hud.yml` | HUD Studio (`Ctrl+E` → `KaizerHUD_<namespace>.zip`) |
   | `plugins/KaizerCore/gui/studio.yml`, `gui/menus/*.yml` | GUI Studio (`Ctrl+E` → `KaizerUI_<namespace>.zip`) |
   | `plugins/Geyser-Spigot/packs/*.mcpack` *(หรือโฟลเดอร์ Geyser ที่เลือกไว้)* | pack Bedrock ของทั้ง HUD และ GUI (เลือกเซิร์ฟ Geyser ร่วมกันได้: Spigot/Paper, Velocity, BungeeCord, Standalone, Fabric, NeoForge, ViaProxy) |

3. รีสตาร์ตเซิร์ฟ หรือพิมพ์ `/kcore reload` (เมนู) และ `/kcore hud reload` (HUD)

**คำสั่ง** (`/kui` ใช้แทน `/kcore` ได้):
- `/kcore open <menu> [player]`, `close [player]`, `list`, `reload`, `fov <องศา>`, `speed <x>`
- `/kcore hud [toggle|reload|status]` — เหมือน `/kzbos` (เปิด/ปิด HUD รายคน / โหลด `hud/hud.yml` ใหม่)
- `/kcore minimap [on|off|status]`
- `/kcore link` · `unlink` · `live` — KaizerLive Sync

**Permission** ใช้ชื่อเดิม: `kaizerui.use`, `kaizerui.admin`, `kaizerui.live`, `kaizerui.minimap`, `kaizerui.update`, `kaizermultibar.command`, `kaizermultibar.show` และ placeholder `%kaizerbar_…%` ก็เหมือนเดิม

**HUD ฝั่ง Bedrock:** ส่งผ่าน hidden title ตอนข้อมูลเปลี่ยน และส่งซ้ำทุก `bossbar.channel-resend-ticks` (ใน `hud/hud.yml` ค่าเริ่ม `100`) ถ้าปลั๊กอินอื่นส่ง title มา HUD จะหยุดรอจนข้อความนั้นหายไป (`hud.pause-for-other-titles` ใน `config.yml` ต้องมี PacketEvents)

**มินิแมพและ World Map (Java + Bedrock):** ตั้ง `minimap.enabled: true` ใน `config.yml` แล้วเพิ่ม element **Minimap** ใน HUD Studio (ตำแหน่ง, `Size (px)`, สี่เหลี่ยม/วงกลม, Detail `32 / 40 / 48`, กรอบเอง, ลูกศรหมุน 16 ทิศ, และหมุดบ้านสูงสุด 5 จุดใกล้สุดจาก **EssentialsX**, **CMI**, หรือ **HuskHomes**)
- **HUD ฝั่ง Bedrock:** วาดด้วย pack ของ HUD ที่ export ออกมา (ถ้าไม่มีจะใช้ `minimap.own-pack` มุมขวาบน)
- **HUD ฝั่ง Java:** export Java HUD สำหรับ **BetterHud** (ใช้ `%kaizercore_minimap_...%` ผ่าน PlaceholderAPI) หรือถ้าไม่ใช้ BetterHud จะได้แผนที่มือซ้าย (`minimap.java`)
- **Nether / โลกมีเพดาน:** วาดแผนที่ถ้ำตามระดับความสูงของผู้เล่น (`minimap.roofed-worlds: cave|off`)
- **Map / World Map ใน GUI Studio:** แสดงแผนที่รอบตัวหรือแผนที่โลกที่สำรวจแล้ว (เก็บลง `plugins/KaizerCore/maps/`) ทั้งเมนู hologram Java และ form Bedrock พร้อมปุ่มเลื่อน/ซูม (`map:up|down|left|right|in|out|home`) และตัวแปร `{home_*}` / `{world_*}` (ยังไม่รองรับ Folia)

**Action ของปุ่มที่ควรรู้** (ตั้งได้ใน Action Builder ของ GUI Studio):

| Action | ทำอะไร |
|---|---|
| `cooldown:24h@daily \| &cกลับมาใหม่ใน {cooldown:daily}` | เวลารอระหว่างการกดของผู้เล่นแต่ละคน (s / m / h / d / w) อยู่ต่อแม้รีสตาร์ต |
| `limit:3/day@spins \| &cวันนี้หมุนครบแล้ว` | จำนวนครั้งต่อวัน / สัปดาห์ / เดือน / ตลอดไป |
| `require:%player_level% >= 10 \| &cต้องเลเวล 10` | เงื่อนไขก่อนกด หรือ `perm:<node>` |

คูลดาวน์และจำนวนครั้งนับเฉพาะตอนที่ action ทั้งหมดของปุ่มทำงานสำเร็จ (ซื้อไม่สำเร็จจะไม่นับ)

**Placeholder ในข้อความ** (ใช้ได้ทุกข้อความ หลัง PlaceholderAPI): `{bar:%value%/%max%:20:&a■:&8■}` หลอดความคืบหน้า · `{countdown:2026-12-31 20:00|เริ่มแล้ว!}`, `{countdown:daily 20:00}`, `{countdown:weekly sat 20:00}` · `{cooldown:key}`, `{uses:key}`, `{ready:key}`

**KaizerLive Sync:** ตั้งค่าใน `live-sync:` ของ `config.yml` (พอร์ต 28420, `public-address`, `allowed-ips`) พิมพ์ `/kcore link` ในเกมแล้วใส่รหัสใน Studio → **Live** · Draft เห็นเฉพาะผู้เล่นที่มี `kaizerui.live` · Publish เขียนไฟล์ลงเซิร์ฟ (backup อยู่ใน `plugins/KaizerCore/backups/`) อัปเดต pack ของ ItemsAdder / CraftEngine และส่ง pack ใหม่ให้ผู้เล่น Bedrock ตอนเข้าเซิร์ฟครั้งถัดไป · ปุ่ม **Live** ใน HUD Studio ส่ง HUD (`hud/hud.yml` + pack Bedrock) แบบเดียวกัน

**อัปเดต:** ปลั๊กอินแจ้ง console และ op (`kaizerui.update`) เมื่อมี jar ใหม่บน GitHub Releases (ปิดได้ด้วย `update-check: false`)
**ดูเพิ่ม:** [KaizerCore/README.md](KaizerCore/README.md) · [Java API](KaizerCore/API.md) · [docs/GUI_STUDIO.md](../docs/GUI_STUDIO.md)

---

### ส่วนที่ 2: สำหรับนักพัฒนา (Build เองจากซอร์สโค้ด)

> คู่มือนักพัฒนาฉบับเต็ม (Fork, Clone, Desktop App และปลั๊กอิน) อยู่ที่ **[docs/DEVELOPMENT.md](../docs/DEVELOPMENT.md)**

- **เครื่องมือที่ต้องมี:** JDK 21+ และ Maven 3.9+ (บน Windows ดับเบิลคลิก `build_kaizercore.bat` ได้เลย สคริปต์จะหา JDK 21+ และโหลด Maven พกพาไว้ใน `plugins/.tools/` ให้)
- **คำสั่ง Build:**
  ```powershell
  # KaizerCore -> plugins/KaizerCore/target/KaizerCore-<version>.jar
  cd plugins/KaizerCore
  mvn -B clean package
  ```
- ซอร์สโค้ดอยู่ที่ `plugins/KaizerCore/src/kz/kaizercore/` (กำหนดผ่าน `sourceDirectory` ใน `pom.xml` ไม่ใช่ `src/main/java`)
- `plugins/KaizerUI/` และ `plugins/KaizerMultiBar/` เป็นปลั๊กอินรุ่นเก่าสองตัวที่ KaizerCore ใช้แทน เก็บไว้ใน repo แต่ไม่ build ใน CI และไม่ปล่อยแล้ว
