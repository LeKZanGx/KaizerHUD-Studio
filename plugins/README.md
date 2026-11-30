# Companion Server Plugin (`KaizerCore`)

[English](#english) · [ภาษาไทย](#ภาษาไทย)

> **Looking to just install the plugins?** Start with **Part 1 (For Server Owners)** and download prebuilt `.jar` files from **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**.
> **ต้องการโหลดไปลงเซิร์ฟเวอร์อย่างเดียว?** ดู **ส่วนที่ 1 (สำหรับเจ้าของเซิร์ฟเวอร์)** และดาวน์โหลดไฟล์ `.jar` สำเร็จรูปจาก **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**

---

## English

### Part 1: For Server Owners (Download, Install & Configure)

#### Overview — Which Plugin Do You Need?

| Plugin | Version | Used with | Put in |
|---|---|---|---|
| `KaizerCore-1.0.0.jar` | `1.0.0` | **HUD Studio + GUI Studio** *(Bedrock HUD, minimap, menus)* | `plugins/` on Paper / Purpur / Folia `1.21.x–26.x` |

**KaizerCore replaces KaizerUI and KaizerMultiBar** (Studio 1.1.0+). Remove `KaizerUI-*.jar` and `KaizerMultiBar-*.jar`, put `KaizerCore-*.jar` in `plugins/` and restart: the first start copies their settings, menus and HUD into `plugins/KaizerCore/`. Studio exports go to `plugins/KaizerCore/hud/hud.yml` (HUD Studio) and `plugins/KaizerCore/gui/` (GUI Studio); `plugins/KaizerCore/config.yml` stays yours. Commands are `/kcore` (`/kui` and `/kzbos` still work), permissions and `%kaizerbar_…%` placeholders keep their names. Minimap: `minimap.enabled: true`, then add a **Minimap** element in HUD Studio. More: [KaizerCore/README.md](KaizerCore/README.md).

The sections below describe the two older plugins; what they say about HUDs and menus also holds for KaizerCore (read `plugins/KaizerUI/` as `plugins/KaizerCore/gui/` and `plugins/KaizerMultiBar/config.yml` as `plugins/KaizerCore/hud/hud.yml`).

---

#### 1. `KaizerMultiBar` 2.2 (HUD Data Streamer)

Streams HUD data (HP / Food / Armor / Oxygen / EXP / PlaceholderAPI text / visibility flags, including Multi-Bank overflow up to 8 banks / ~2,000 bytes) to Bedrock players via hidden **title**, read by the `.mcpack` exported from KaizerHUD Studio. No license or loader plugin is required.

**Server Requirements:**
- **Required:** Paper / Purpur / Folia `1.21.x–26.x` (Java 21+), [GeyserMC](https://geysermc.org/) (+ Floodgate recommended)
- **Recommended:** [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/) (for PAPI placeholders & custom bars)

**Installation:**
1. Download `KaizerMultiBar-2.2.1.jar` from **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)** and place it into your server's `plugins/` folder (remove any older `KaizerMultiBar-*.jar`).
2. Export your HUD from **KaizerHUD Studio** (`Ctrl+E` → `output.zip`):
   - Copy `GeyserMC/packs/<namespace>.mcpack` into your Geyser `packs/` folder.
   - Copy `plugins/KaizerMultiBar/config.yml` into your server's `plugins/KaizerMultiBar/` folder.
3. Restart the server (or run `/kzbos reload` and reload Geyser).

**Data Channel (`bossbar.channel` in `config.yml`):**

- `title` *(default & recommended)*: Uses a hidden title (`channel: title`) with automatic Multi-Bank overflow (up to 8 banks / ~2,000 bytes), avoids conflicts with other plugins' boss bars, and does not require PacketEvents. `config.yml` exported from KaizerHUD Studio configures this automatically.
- Repeats every `channel-resend-ticks` (default `100` = 5s; `0` = change-only).
- **Commands:** `/kzbos` (toggle HUD visibility per player), `/kzbos reload` (reload `config.yml`).

---

#### 2. `KaizerUI` 1.2 (GUI Studio Menu Plugin)

Renders menus exported from **GUI Studio**: Java players see TextDisplay holograms + mouse cursor; Bedrock players receive Geyser server forms.

**Server Requirements:**
- **Required:** Paper / Purpur / Folia `1.21+`
- **Recommended:** [PacketEvents](https://modrinth.com/plugin/packetevents) (locks camera so mouse moves cursor), [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/), [Geyser + Floodgate](https://geysermc.org/) (Bedrock server forms)

**Installation:**
1. Download the latest `KaizerUI-1.2.x.jar` from **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)** into `plugins/`.
2. Export your menu from **GUI Studio** (`Ctrl+E`) and follow `README_KaizerUI.txt` inside the exported zip to copy `plugins/KaizerUI/` (`menus/*.yml`, `studio.yml`), Geyser `.mcpack`, and Java resource pack.
3. Restart the server or run `/kui reload`.

**Commands:** `/kui open <menu> [player]`, `/kui close`, `/kui fov <deg>`, `/kui speed <x>`, `/kui list`, `/kui reload`, `/kui link` · `/kui unlink` · `/kui live` (KaizerLive Sync).

**Button actions worth knowing** (set them in GUI Studio's Action Builder):

| Action | What it does |
|---|---|
| `cooldown:24h@daily \| &cCome back in {cooldown:daily}` | Per-player wait between uses (s / m / h / d / w), kept after restarts |
| `limit:3/day@spins \| &cNo spins left` | Uses per day / week / month / ever |
| `require:%player_level% >= 10 \| &cLevel 10 needed` | Gate on a condition or `perm:<node>` |

A cooldown or limit counts only when every action of the button went through (a failed purchase is not counted).

**Text placeholders** (any menu text, after PlaceholderAPI): `{bar:%value%/%max%:20:&a■:&8■}` progress bar · `{countdown:2026-12-31 20:00|Started!}`, `{countdown:daily 20:00}`, `{countdown:weekly sat 20:00}` · `{cooldown:key}`, `{uses:key}`, `{ready:key}`.

**KaizerLive Sync:** `live-sync:` in `config.yml` (port 28420, `public-address`, `allowed-ips`). Run `/kui link` in game and enter the code in GUI Studio → **Live**. Drafts are seen only by players with `kaizerui.live`; Publish writes the files (backups in `plugins/KaizerUI/backups/`), updates the ItemsAdder / CraftEngine pack and gives Bedrock players the new pack at their next join. HUD Studio's **Live** button sends the HUD to KaizerMultiBar the same way.

**Updates:** the plugin tells the console and ops (`kaizerui.update`) when a newer jar is on GitHub Releases (`update-check: false` to turn off).  
**Technical spec:** [docs/GUI_STUDIO.md](../docs/GUI_STUDIO.md)

---

### Part 2: For Developers (Build Plugins from Source)

> Full fork, clone, Rust desktop app, and Java plugin build instructions live in **[docs/DEVELOPMENT.md](../docs/DEVELOPMENT.md)**.

- **Prerequisites:** JDK 21+ and Maven 3.9+ (Windows helpers `build_kaizermultibar.bat` and `build_kaizerui.bat` detect JDK 21+ and download portable Maven into `plugins/.tools/` automatically).
- **Commands:**
  ```powershell
  # KaizerMultiBar -> plugins/KaizerMultiBar/target/KaizerMultiBar-2.2.1.jar
  cd plugins/KaizerMultiBar
  mvn -B clean package

  # KaizerUI -> plugins/KaizerUI/target/KaizerUI-1.2.4.jar
  cd ../KaizerUI
  mvn -B clean package
  ```
- **Note on `KaizerUI` source layout:** Java sources live under `plugins/KaizerUI/src/kz/kaizerui/` (configured via `sourceDirectory` in `pom.xml`, not `src/main/java`). If Maven fails resolving Floodgate API, update `org.geysermc.floodgate:api` in `plugins/KaizerUI/pom.xml` to `2.2.4-SNAPSHOT`.

---

## ภาษาไทย

### ส่วนที่ 1: สำหรับเจ้าของเซิร์ฟเวอร์ (ดาวน์โหลด ติดตั้ง และตั้งค่า)

#### ภาพรวม — ต้องใช้ปลั๊กอินไหนบ้าง?

| ปลั๊กอิน | เวอร์ชัน | ใช้คู่กับ | นำไปวางที่ |
|---|---|---|---|
| `KaizerCore-1.0.0.jar` | `1.0.0` | **HUD Studio + GUI Studio** *(HUD Bedrock, มินิแมพ, เมนู)* | โฟลเดอร์ `plugins/` บน Paper / Purpur / Folia `1.21.x–26.x` |

**KaizerCore ใช้แทน KaizerUI และ KaizerMultiBar** (Studio 1.1.0 ขึ้นไป) ให้ถอด `KaizerUI-*.jar` และ `KaizerMultiBar-*.jar` ออก ใส่ `KaizerCore-*.jar` ใน `plugins/` แล้วรีสตาร์ต ครั้งแรกจะคัดลอกค่าตั้ง เมนู และ HUD เดิมมาไว้ที่ `plugins/KaizerCore/` ไฟล์จาก Studio อยู่ที่ `plugins/KaizerCore/hud/hud.yml` (HUD Studio) และ `plugins/KaizerCore/gui/` (GUI Studio) ส่วน `plugins/KaizerCore/config.yml` เป็นค่าตั้งของคุณเอง คำสั่ง `/kcore` (ใช้ `/kui` และ `/kzbos` ได้เหมือนเดิม) permission และ `%kaizerbar_…%` ใช้ชื่อเดิม มินิแมพ: ตั้ง `minimap.enabled: true` แล้วเพิ่ม element **Minimap** ใน HUD Studio ดูเพิ่มที่ [KaizerCore/README.md](KaizerCore/README.md)

หัวข้อด้านล่างเป็นของปลั๊กอินรุ่นเก่าสองตัว เนื้อหาเรื่อง HUD และเมนูใช้กับ KaizerCore ได้เหมือนกัน (อ่าน `plugins/KaizerUI/` เป็น `plugins/KaizerCore/gui/` และ `plugins/KaizerMultiBar/config.yml` เป็น `plugins/KaizerCore/hud/hud.yml`)

---

#### 1. `KaizerMultiBar` 2.2 (ปลั๊กอินส่งข้อมูล HUD)

ส่งข้อมูล HUD (HP / อาหาร / เกราะ / อากาศ / EXP / ข้อความ PAPI / เงื่อนไขแสดงผล รวมถึง Multi-Bank สูงสุด 8 Banks / ~2,000 ไบต์) ให้ผู้เล่น Bedrock ผ่าน hidden **title** เพื่อให้ HUD pack จาก KaizerHUD Studio อ่านไปแสดงผล — ไม่ต้องใช้คีย์/ไลเซนส์ และใช้ `.jar` เดียวจบ (ไม่มี Loader แยกแล้ว)

**ปลั๊กอินที่เซิร์ฟเวอร์ต้องมี:**
- **จำเป็น:** Paper / Purpur / Folia `1.21.x–26.x` (Java 21+), [GeyserMC](https://geysermc.org/) (+ Floodgate แนะนำ)
- **แนะนำ:** [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/) (สำหรับแสดงค่า PAPI / Custom bar)

**วิธีติดตั้ง:**
1. ดาวน์โหลด `KaizerMultiBar-2.2.1.jar` จากหน้า **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)** ไปใส่ในโฟลเดอร์ `plugins/` ของเซิร์ฟเวอร์ (ลบ `.jar` เวอร์ชันเก่าออก)
2. กด Export จาก **KaizerHUD Studio** (`Ctrl+E` → `output.zip`):
   - นำ `GeyserMC/packs/<namespace>.mcpack` ไปใส่ในโฟลเดอร์ `packs/` ของ Geyser
   - นำ `plugins/KaizerMultiBar/config.yml` ไปใส่ในโฟลเดอร์ `plugins/KaizerMultiBar/` ของเซิร์ฟเวอร์
3. รีสตาร์ตเซิร์ฟเวอร์ (หรือรัน `/kzbos reload`)

**ช่องทางส่งข้อมูล (`bossbar.channel` ใน `config.yml`):**

- `title` *(ค่าเริ่มและแนะนำ)*: ส่งผ่าน hidden title พร้อมรองรับ Multi-Bank อัตโนมัติสูงสุด 8 Banks (~2,000 ไบต์) ไม่มีปัญหาชน bossbar ของปลั๊กอินอื่น และไม่ต้องใช้ `PacketEvents` (`config.yml` ที่ export ออกมาจาก KaizerHUD Studio ตั้งค่านี้ให้แล้วอัตโนมัติ)
- ส่งซ้ำทุก `channel-resend-ticks` (ค่าเริ่ม `100` = 5 วินาที, `0` = ส่งเฉพาะตอนเปลี่ยน)
- **คำสั่ง:** `/kzbos` (เปิด/ปิด HUD รายบุคคล), `/kzbos reload` (โหลด `config.yml` ใหม่)

---

#### 2. `KaizerUI` 1.2 (ปลั๊กอินเมนูจาก GUI Studio)

แสดงเมนูที่ออกแบบจาก **GUI Studio** (สลับด้วยปุ่ม **GUI** บนแถบด้านบนของโปรแกรม): ผู้เล่น Java เห็นเป็น TextDisplay hologram + เคอร์เซอร์เมาส์, ผู้เล่น Bedrock ได้รับเป็น Geyser server form

**ปลั๊กอินที่เซิร์ฟเวอร์ต้องมี:**
- **จำเป็น:** Paper / Purpur / Folia `1.21+`
- **แนะนำ:** [PacketEvents](https://modrinth.com/plugin/packetevents) (ล็อคกล้องให้ขยับเมาส์เป็นเคอร์เซอร์), [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/), [Geyser + Floodgate](https://geysermc.org/) (สำหรับ Bedrock)

**วิธีติดตั้ง:**
1. ดาวน์โหลด `KaizerUI-1.2.x.jar` ตัวล่าสุดจาก **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)** ไปวางใน `plugins/`
2. Export จาก **GUI Studio** (`Ctrl+E`) แล้วทำตามไฟล์ `README_KaizerUI.txt` ด้านใน zip เพื่อคัดลอก `plugins/KaizerUI/` (`menus/*.yml` และ `studio.yml`), ไฟล์ `.mcpack` ของ Geyser, และ Resource Pack ฝั่ง Java
3. รีสตาร์ตเซิร์ฟเวอร์ หรือพิมพ์ `/kui reload`

**คำสั่ง:** `/kui open <menu> [player]`, `/kui close`, `/kui fov <องศา>`, `/kui speed <x>`, `/kui list`, `/kui reload`, `/kui link` · `/kui unlink` · `/kui live` (KaizerLive Sync)

**Action ของปุ่มที่ควรรู้** (ตั้งได้ใน Action Builder ของ GUI Studio):

| Action | ทำอะไร |
|---|---|
| `cooldown:24h@daily \| &cกลับมาใหม่ใน {cooldown:daily}` | เวลารอระหว่างการกดของผู้เล่นแต่ละคน (s / m / h / d / w) อยู่ต่อแม้รีสตาร์ต |
| `limit:3/day@spins \| &cวันนี้หมุนครบแล้ว` | จำนวนครั้งต่อวัน / สัปดาห์ / เดือน / ตลอดไป |
| `require:%player_level% >= 10 \| &cต้องเลเวล 10` | เงื่อนไขก่อนกด หรือ `perm:<node>` |

คูลดาวน์และจำนวนครั้งนับเฉพาะตอนที่ action ทั้งหมดของปุ่มทำงานสำเร็จ (ซื้อไม่สำเร็จจะไม่นับ)

**Placeholder ในข้อความ** (ใช้ได้ทุกข้อความ หลัง PlaceholderAPI): `{bar:%value%/%max%:20:&a■:&8■}` หลอดความคืบหน้า · `{countdown:2026-12-31 20:00|เริ่มแล้ว!}`, `{countdown:daily 20:00}`, `{countdown:weekly sat 20:00}` · `{cooldown:key}`, `{uses:key}`, `{ready:key}`

**KaizerLive Sync:** ตั้งค่าใน `live-sync:` ของ `config.yml` (พอร์ต 28420, `public-address`, `allowed-ips`) พิมพ์ `/kui link` ในเกมแล้วใส่รหัสใน GUI Studio → **Live** · Draft เห็นเฉพาะผู้เล่นที่มี `kaizerui.live` · Publish เขียนไฟล์ลงเซิร์ฟ (backup อยู่ใน `plugins/KaizerUI/backups/`) อัปเดต pack ของ ItemsAdder / CraftEngine และส่ง pack ใหม่ให้ผู้เล่น Bedrock ตอนเข้าเซิร์ฟครั้งถัดไป · ปุ่ม **Live** ใน HUD Studio ส่ง HUD ไปที่ KaizerMultiBar แบบเดียวกัน

**อัปเดต:** ปลั๊กอินแจ้ง console และ op (`kaizerui.update`) เมื่อมี jar ใหม่บน GitHub Releases (ปิดได้ด้วย `update-check: false`)  
**รายละเอียดสเปก:** [docs/GUI_STUDIO.md](../docs/GUI_STUDIO.md)

---

### ส่วนที่ 2: สำหรับนักพัฒนา (Build ปลั๊กอินเองจากซอร์สโค้ด)

> ดูคู่มือนักพัฒนาฉบับเต็ม (Fork, Clone, Desktop App และ Plugins) ได้ที่ **[docs/DEVELOPMENT.md](../docs/DEVELOPMENT.md)**

- **เครื่องมือที่ต้องมี:** JDK 21+ และ Maven 3.9+ (บน Windows สามารถดับเบิลคลิก `build_kaizermultibar.bat` หรือ `build_kaizerui.bat` ได้เลย สคริปต์จะหา JDK 21+ และโหลด Maven พกพาไว้ใน `plugins/.tools/` ให้อัตโนมัติ)
- **คำสั่ง Build:**
  ```powershell
  # KaizerMultiBar -> plugins/KaizerMultiBar/target/KaizerMultiBar-2.2.1.jar
  cd plugins/KaizerMultiBar
  mvn -B clean package

  # KaizerUI -> plugins/KaizerUI/target/KaizerUI-1.2.4.jar
  cd ../KaizerUI
  mvn -B clean package
  ```
- **หมายเหตุโครงสร้าง `KaizerUI`:** ซอร์สโค้ด Java อยู่ที่ `plugins/KaizerUI/src/kz/kaizerui/` (กำหนดผ่าน `sourceDirectory` ใน `pom.xml` ไม่ใช่ `src/main/java`) และหาก Maven หา Floodgate API ไม่เจอ ให้ปรับ `<version>` ของ `org.geysermc.floodgate:api` ใน `pom.xml` เป็น `2.2.4-SNAPSHOT`
