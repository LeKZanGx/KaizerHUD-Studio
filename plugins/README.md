# Companion Server Plugins (`KaizerCore`, `KaizerConverter`, `KaizerProxy` & `KaizerExtension`)

[English](#english) · [ภาษาไทย](#ภาษาไทย)

> **Looking to just install the plugins?** Start with **Part 1 (For Server Owners)** and download `KaizerCore-*.jar`, `KaizerProxy-*.jar` *(Velocity only)*, & `KaizerExtension-*.jar` from **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**.
> **ต้องการโหลดไปลงเซิร์ฟเวอร์อย่างเดียว?** ดู **ส่วนที่ 1 (สำหรับเจ้าของเซิร์ฟเวอร์)** และดาวน์โหลด `KaizerCore-*.jar`, `KaizerProxy-*.jar` *(เฉพาะ Velocity)* และ `KaizerExtension-*.jar` จาก **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**

---

## English

### Part 1: For Server Owners (Download, Install & Configure)

| Plugin | Version | Used with | Put in |
|---|---|---|---|
| `KaizerCore-1.1.4.jar` | `1.1.4` | **HUD Studio + GUI Studio + J2B + Dialogue Studio** *(Real Mouse Java Dialogs 1.21.6+, Bedrock Dynamic HUD menus, Live Kaizer Market `/market` for zAuctionHouse v4, Custom & Vanilla 3D Icon Fonts, Bedrock HUD, Minimap, RPG Dialogues, BedrockHex, Custom Tooltips, Display/Hologram Bridges, ModelEngine 4 & BetterModel 3.x, Custom Elytra, MoreRows, Trident Fix, Velocity Proxy Link)* | `plugins/` on Paper / Purpur / Folia `1.21.x–26.x` |
| `KaizerConverter-1.0.1.jar` | `1.0.1` | **Zero-PC Server-Side Auto-Converter (`/kconvert`)** *(Pure Java headless J2B converter for CraftEngine / ItemsAdder / Nexo / Oraxen, BetterModel / ModelEngine `.bbmodel`, LuxDialogues, and BetterHud / MythicHUD / HappyHUD — zero PC / GPU required)* | `plugins/` on Paper / Purpur / Folia `1.21.x–26.x` |
| `KaizerProxy-1.0.1.jar` | `1.0.1` | **Velocity Proxy Bridge** *(only when Geyser runs on Velocity — forwards KaizerCore's entity properties, Live Sync packs, and `KaizerConverter` `.mcpack` + Geyser `custom_mappings` to `Geyser-Velocity`)* | `plugins/` on Velocity next to `Geyser-Velocity` |
| `KaizerExtension-1.0.3.jar` | `1.0.3` | **J2B Pack Converter** *(Geyser 2.12+ Extension for `kaizer:item_display`, `kaizer_meg:*` ModelEngine/BetterModel, `kaizer:elytra` — zero `GeyserUtils` needed)* | `plugins/Geyser-Spigot/extensions/` *(or `plugins/Geyser-Velocity/extensions/` on Velocity)* |

**KaizerCore** is the all-in-one server plugin for everything KaizerHUD Studio makes: GUI Studio menus (**Real Mouse Java Dialogs 1.21.6+**, **Bedrock Dynamic HUD** overlays, Hologram fallback, and Bedrock Forms), **Live Kaizer Market (`/market`)** with zAuctionHouse v4 & 3D confirm page, **Custom & Vanilla 3D Icon Fonts**, RPG NPC dialogues from Dialogue Studio, the Bedrock HUD from HUD Studio (hidden Title Multi-Bank up to ~2,000 bytes), live Java/Bedrock Minimap & World Map, plus the full J2B Bedrock Bridge suite.

**Server requirements:**
- **Required:** Paper / Purpur / Folia `1.21.x–26.x` (Java 21+)
- **Recommended:** [PacketEvents 2.14+](https://modrinth.com/plugin/packetevents) (camera lock, HUD title-pause, BedrockHex packets, Display/Hologram bridges, MoreRows, Thrown Trident Fix), [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/), [Geyser 2.12+ & Floodgate](https://geysermc.org/)

**Installation:**
1. Download `KaizerCore-*.jar` into `plugins/` and *(if using J2B furniture/displays/ModelEngine/Elytra)* `KaizerExtension-*.jar` into Geyser's `extensions/` folder.
2. Export from Studio and copy the zip's `plugins/` folder onto your server:

   | File | Made by |
   |---|---|
   | `plugins/KaizerCore/config.yml` | The plugin — your settings, Studio never overwrites it |
   | `plugins/KaizerCore/hud/hud.yml` | HUD Studio (`Ctrl+E` → `KaizerHUD_<namespace>.zip`) |
   | `plugins/KaizerCore/gui/<namespace>/studio.yml` + `menus/*.yml` (one folder per GUI set; older `gui/studio.yml` + `gui/menus/` still read) | GUI Studio (`Ctrl+E` → menu export `.zip`) |
   | `plugins/KaizerCore/dialogues/<id>.yml` | Dialogue Studio (`Ctrl+E` → export window) |
   | `plugins/KaizerCore/bedrockhex.json` | J2B Pack Converter (BedrockHex V2 RGB manifest) |
   | `plugins/Geyser-Spigot/packs/*.mcpack` & `custom_mappings/*.json` *(or chosen Geyser folder)* | Bedrock packs & Geyser V2 mappings for HUD, GUI, and J2B |

3. Restart the server (required for Geyser to load new `.mcpack` / extension changes), or run `/kcore reload`, `/kcore hud reload`, `/kcore hex reload`.

**Commands** (`/kui` still works for `/kcore`):
- `/kcore open <menu> [player]`, `close [player]`, `list`, `reload`, `fov <deg>`, `speed <x>`, `mousetest [small|medium|large]`
- `/kcore addons <list|info <id>|reload [id]>` *(v1.2.2+)* — manage drop-in Java addons & check Skript hook status ([Addons & Skript guide](../docs/ADDONS_AND_SKRIPT.md))
- `/kcore hud [toggle|reload|status]` — same as `/kzbos`
- `/kcore minimap [on|off|status]`
- `/kcore dlg start <id> [page] [player]` · `stop [player]` · `list` · `reload` — RPG dialogues ([Dialogue Studio guide](../docs/DIALOGUE_STUDIO.md))
- `/kcore hex <test|status|mode|material|preview|reload>` — BedrockHex RGB gradient controls
- `/kcore trident <y|back|debug> [value]` — live-tune 3D thrown-trident offsets on Bedrock
- `/kcore link` · `unlink` · `live` — KaizerLive Sync

**Permissions:** `kaizerui.use`, `kaizerui.admin`, `kaizerui.live`, `kaizerui.minimap`, `kaizerui.update`, `kaizerui.hex.chat`, `kaizermultibar.command`, `kaizermultibar.show`. Legacy `%kaizerbar_…%` placeholders remain supported.

**Bedrock J2B & Display Bridges (KaizerCore + KaizerExtension):**
- **BedrockHex V2 (`bedrock.hex`):** Loads `bedrockhex.json` (OKLab perceptual matching, 26 Bedrock tints, run-coalesced minimal strings) across Chat, Scoreboard, Tab, Actionbar, Titles, Bossbar, Items/Lore, GUI Titles, NPCs, and Holograms.
- **Universal Display & FancyHolograms Bridge (`bedrock.display-bridge`):**
  - `BedrockDisplayBridge`: renders `ITEM_DISPLAY` (CraftEngine/IA/Nexo furniture, 3D spinning `type: item` elements like globes, vanilla items/tools) and `BLOCK_DISPLAY` (via Paper runtime `Block.stateById` registry) on `kaizer:item_display` with 60fps MoLang billboard (`FIXED / VERTICAL / HORIZONTAL / CENTER`) and calibrated vanilla/custom modes.
  - `BedrockTextDisplayBridge`: adds pixel-accurate **`LEFT` / `RIGHT` alignment** and smooth **`VERTICAL` / `HORIZONTAL` single-axis billboard tracking** to Geyser 2.12+'s native `TEXT_DISPLAY` renderer.
- **Native 1-Entity ModelEngine 4 (`BedrockModelBridge`):** renders each ModelEngine 4 mob/VFX as 1 single `kaizer_meg:*` Bedrock entity with live hurt red flash, head tracking, scale, and `partvis`.
- **Custom Elytra (`bedrock.custom-elytras`):** syncs `kaizer:elytra` on `minecraft:player` for 2D static, 2D animated, and 3D animated wings while keeping 100% native Bedrock gliding.
- **Built-in MoreRows (`bedrock.more-rows`):** resizes 1/2/4/5-row custom chests cleanly without GeyserMoreRows conflicts.
- **Thrown Trident Fix (`bedrock.fix-thrown-tridents`):** renders custom thrown tridents in 3D on Bedrock.

**Minimap & World Map (Java + Bedrock):** set `minimap.enabled: true` in `config.yml`, then add a **Minimap** element in HUD Studio (square/circle, Detail `32/40/48`, custom frame, 16-direction arrow, Nether cave mode, home pins from **EssentialsX**, **CMI**, or **HuskHomes**). GUI Studio's **Map / World Map** works on both Java menus and Bedrock forms with pan/zoom (`map:up|down|left|right|in|out|home`).

**GUI Studio Button Actions & Tokens:**
- `cooldown:24h@daily | &cCome back in {cooldown:daily}` · `limit:3/day@spins | &cNo spins left` · `require:%player_level% >= 10 | &cLevel 10 needed`
- `{bar:%value%/%max%:20:&a■:&8■}` · `{countdown:daily 20:00}` · `{cooldown:key}` · `{uses:key}` · `{ready:key}`

**KaizerLive Sync:** configure `live-sync:` in `config.yml` (port 28420), run `/kcore link`, and push draft/published menus and HUDs directly from Studio.

**More:** [KaizerCore/README.md](KaizerCore/README.md) · [KaizerConverter/README.md](KaizerConverter/README.md) · [KaizerExtension/README.md](KaizerExtension/README.md) · [Java API](KaizerCore/API.md) · [Zero-PC KaizerConverter](../docs/KAIZER_CONVERTER.md) · [Addons & Skript](../docs/ADDONS_AND_SKRIPT.md) · [J2B Guide](../docs/J2B_PACK_CONVERTER.md) · [GUI Studio](../docs/GUI_STUDIO.md)

---

### Part 2: For Developers (Build from Source)

> Full fork, clone, Rust desktop app, and Java plugin build instructions live in **[docs/DEVELOPMENT.md](../docs/DEVELOPMENT.md)**.

- **Prerequisites:** JDK 21+ and Maven 3.9+ (`build_kaizercore.bat` finds JDK 21+ and downloads portable Maven into `plugins/.tools/` if needed).
- **Build:**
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
- Sources live under `plugins/KaizerCore/src/kz/kaizercore/`, `plugins/KaizerConverter/src/kz/kaizerconverter/`, `plugins/KaizerProxy/src/kz/kaizerproxy/`, and `plugins/KaizerExtension/src/kz/kaizerextension/`.

---

## ภาษาไทย

### ส่วนที่ 1: สำหรับเจ้าของเซิร์ฟเวอร์ (ดาวน์โหลด ติดตั้ง และตั้งค่า)

| ปลั๊กอิน | เวอร์ชัน | ใช้คู่กับ | นำไปวางที่ |
|---|---|---|---|
| `KaizerCore-1.1.4.jar` | `1.1.4` | **HUD Studio + GUI Studio + J2B + Dialogue Studio** *(เมนูเมาส์จริง Java 1.21.6+, Bedrock Dynamic HUD, ตลาด `/market` เชื่อม zAuctionHouse v4, ไอคอน 3D Custom/Vanilla, HUD, มินิแมพ, บทสนทนา RPG, BedrockHex, Custom Tooltip, Display/Hologram Bridge, ModelEngine 4 & BetterModel 3.x, Custom Elytra, MoreRows, สามง่าม 3D, Velocity Proxy Link)* | โฟลเดอร์ `plugins/` บน Paper / Purpur / Folia `1.21.x–26.x` |
| `KaizerConverter-1.0.1.jar` | `1.0.1` | **ปลั๊กอินแปลงไฟล์บนเซิร์ฟโดยตรง (`/kconvert` — ไม่ต้องใช้คอม)** *(แปลง CraftEngine / ItemsAdder / Nexo / Oraxen, โมเดล `.bbmodel`, LuxDialogues, และ BetterHud / MythicHUD / HappyHUD เป็น Bedrock + Geyser V2 ด้วย Pure Java 100%)* | โฟลเดอร์ `plugins/` บน Paper / Purpur / Folia `1.21.x–26.x` |
| `KaizerProxy-1.0.1.jar` | `1.0.1` | **ปลั๊กอินฝั่ง Velocity Proxy** *(เฉพาะกรณีรัน Geyser บน Velocity — รับคำสั่ง entity properties, Live Sync pack, และสตรีมแพ็ก/mapping จาก `KaizerConverter` ส่งเข้า `Geyser-Velocity`)* | โฟลเดอร์ `plugins/` บน Velocity คู่กับ `Geyser-Velocity` |
| `KaizerExtension-1.0.3.jar` | `1.0.3` | **J2B Pack Converter** *(Geyser 2.12+ Extension สำหรับ `kaizer:item_display`, `kaizer_meg:*`, `kaizer:elytra` — ไม่ต้องลง `GeyserUtils`)* | `plugins/Geyser-Spigot/extensions/` *(หรือ `plugins/Geyser-Velocity/extensions/` บน Velocity)* |

**ความต้องการของเซิร์ฟเวอร์:**
- **จำเป็น:** Paper / Purpur / Folia `1.21.x–26.x` (Java 21+)
- **แนะนำ:** [PacketEvents 2.14+](https://modrinth.com/plugin/packetevents), [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/), [Geyser 2.12+ & Floodgate](https://geysermc.org/)

**วิธีติดตั้ง:**
1. โหลด `KaizerCore-*.jar` ใส่ใน `plugins/` และ *(ถ้าใช้ J2B เฟอร์นิเจอร์/Display/ModelEngine/Elytra)* ใส่ `KaizerExtension-*.jar` ในโฟลเดอร์ `extensions/` ของ Geyser
2. Export จาก Studio (HUD / GUI / J2B) แล้วนำไฟล์ลงเซิร์ฟ (`hud.yml`, `gui/`, `bedrockhex.json`, `packs/*.mcpack`, `custom_mappings/*.json`) จากนั้นรีสตาร์ตเซิร์ฟเวอร์

**คำสั่งหลัก** (`/kui` ใช้แทน `/kcore` ได้):
- `/kcore open <menu> [player]`, `close`, `list`, `reload`, `fov`, `speed`, `mousetest [small|medium|large]`
- `/kcore addons <list|info <id>|reload [id]>` *(v1.2.2+)* — จัดการ Java Addon และดูสถานะ Skript ([คู่มือ Addon & Skript](../docs/ADDONS_AND_SKRIPT.md))
- `/kcore hud [toggle|reload|status]` (เหมือน `/kzbos`) · `/kcore minimap [on|off|status]`
- `/kcore hex <test|status|mode|material|preview|reload>` — จัดการ BedrockHex RGB
- `/kcore trident <y|back|debug> [value]` — จูนระยะสามง่าม 3D สดในเกม
- `/kcore link` · `unlink` · `live` — KaizerLive Sync

**ฟีเจอร์ฝั่ง Bedrock ของ KaizerCore + KaizerExtension:**
- **BedrockHex V2:** ไล่สี RGB OKLab ครบทั้งแชท, Scoreboard, Tab, Actionbar, Title, Bossbar, ไอเท็ม/Lore, ชื่อเมนู, NPC และโฮโลแกรม
- **Universal Display & FancyHolograms Bridge:** รองรับครบทั้ง `TEXT_DISPLAY` (จัดแนวซ้าย/ขวาตรงขอบ + หมุน `VERTICAL`/`HORIZONTAL`), `BLOCK_DISPLAY` (อ่านจาก Paper Runtime Registry ตรงเวอร์ชัน), `ITEM_DISPLAY` (เฟอร์นิเจอร์ CraftEngine/IA/Nexo, ลูกโลกหมุน 3D, บล็อก/อาวุธ Vanilla) พร้อม Billboard 60fps ผ่าน MoLang
- **ModelEngine 4 แบบ 1 Entity (`BedrockModelBridge`):** เรนเดอร์มอนสเตอร์/VFX เหลือ 1 ตัว พร้อมตีตัวแดงและ `partvis`
- **Custom 2D/3D Elytra, MoreRows ในตัว, และแก้สามง่ามลอย 3D**

**ดูเพิ่ม:** [KaizerCore/README.md](KaizerCore/README.md) · [KaizerExtension/README.md](KaizerExtension/README.md) · [Java API](KaizerCore/API.md) · [คู่มือ Addon & Skript (v1.2.2)](../docs/ADDONS_AND_SKRIPT.md) · [คู่มือ J2B](../docs/J2B_PACK_CONVERTER.md)

---

### ส่วนที่ 2: สำหรับนักพัฒนา (Build เองจากซอร์สโค้ด)

```powershell
# KaizerCore
cd plugins/KaizerCore
mvn -B clean package

# KaizerExtension
cd ../KaizerExtension
mvn -B clean package
```
