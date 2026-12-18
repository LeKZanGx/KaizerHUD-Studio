# KaizerCore

The all-in-one server plugin for **KaizerHUD Studio** (Paper / Purpur / Folia `1.21.x–26.x`, Java 21+): **Real Mouse Java Dialogs (1.21.6+) & Bedrock Dynamic HUD menus**, **Live Kaizer Market (`/market`, zAuctionHouse v4)**, **Custom & Vanilla 3D Icon Fonts (`CustomIconIndex`)**, **RPG Dialogues (Dialogue Studio)**, Bedrock HUD, Java & Bedrock Minimap / World Map, **BedrockHex RGB**, **Universal Display & FancyHolograms Bridge (`ITEM_DISPLAY`, `BLOCK_DISPLAY`, `TEXT_DISPLAY`)**, **Native 1-Entity ModelEngine 4**, **Custom 2D/3D Elytra Sync**, **Built-in MoreRows**, and **Thrown Trident Fix**. *(Upcoming in v1.2.2: Drop-in Addon System + optional Skript bridge — see [ADDONS_AND_SKRIPT.md](../../docs/ADDONS_AND_SKRIPT.md).)*

## Install
1. **Required:** Paper / Purpur / Folia `1.21.x–26.x` (Java 21+).
   **Recommended:** [PacketEvents 2.14+](https://modrinth.com/plugin/packetevents), [PlaceholderAPI](https://www.spigotmc.org/resources/placeholderapi.6245/), [Geyser 2.12+ & Floodgate](https://geysermc.org/), and **[KaizerExtension](../KaizerExtension/README.md)** (for 3D furniture/displays, ModelEngine 4, and Custom Elytra).
2. Put `KaizerCore-*.jar` in `plugins/` (and `KaizerExtension-*.jar` in `plugins/Geyser-Spigot/extensions/` for J2B displays/ModelEngine/Elytra), then restart the server.
3. Export from Studio and copy the exported `plugins/` folder onto your server:

| File | Made by |
|---|---|
| `plugins/KaizerCore/config.yml` | The plugin (your settings; Studio never overwrites it) |
| `plugins/KaizerCore/hud/hud.yml` | HUD Studio |
| `plugins/KaizerCore/gui/<namespace>/studio.yml` + `menus/*.yml` (one folder per GUI set; older `gui/studio.yml` + `gui/menus/` still read) | GUI Studio |
| `plugins/KaizerCore/dialogues/<id>.yml` | Dialogue Studio ([guide](../../docs/DIALOGUE_STUDIO.md)) |
| `plugins/KaizerCore/bedrockhex.json` | J2B Pack Converter (BedrockHex V2 manifest) |
| `plugins/KaizerCore/addons/*.jar` *(v1.2.2+)* | Third-party / custom KaizerCore Addons ([guide](../../docs/ADDONS_AND_SKRIPT.md)) |

## Commands
- `/kcore open <menu> [player]`, `close`, `list`, `reload`, `fov`, `speed`, `mousetest [small|medium|large]`, `link` · `unlink` · `live` (KaizerLive Sync) — `/kui` works too
- `/kcore addons <list|info <id>|reload [id]>` *(v1.2.2+)* — manage Addon JARs and check Skript hook status
- `/kcore hud [toggle|reload|status]` — same as `/kzbos`
- `/kcore minimap [on|off|status]`
- `/kcore dlg start <id> [page] [player]` · `stop [player]` · `list` · `reload` — RPG dialogues from Dialogue Studio
- `/kcore hex <test|status|mode|material|preview|reload>` — BedrockHex RGB gradient controls
- `/kcore trident <y|back|debug> [value]` — live-tune 3D thrown-trident offsets on Bedrock

Permissions keep legacy names (`kaizerui.*`, `kaizermultibar.*`) alongside `kaizerui.hex.chat`, and `%kaizerbar_…%` / `%kaizercore_minimap_…%` placeholders work out of the box.

## Bedrock Bridges (Requires PacketEvents + Geyser)
- **BedrockHex (`bedrock.hex`):** Loads `bedrockhex.json` (OKLab perceptual matching, 26 Bedrock tints, run-coalesced minimal packets) across Chat, Scoreboard, Tab, Actionbar, Titles, Bossbar, Items/Lore, GUI Titles, NPCs, and Holograms.
- **Universal Display & Hologram Bridge (`bedrock.display-bridge`):**
  - `BedrockDisplayBridge`: renders `ITEM_DISPLAY` (CraftEngine/IA/Nexo furniture + vanilla items/tools + 3D spinning `type: item` furniture like globes) and `BLOCK_DISPLAY` (via Paper runtime `Block.stateById` registry) on `kaizer:item_display` with 60fps MoLang billboard (`FIXED / VERTICAL / HORIZONTAL / CENTER`) and full 3D transforms.
  - `BedrockTextDisplayBridge`: enhances Geyser 2.12+'s `TEXT_DISPLAY` with pixel-accurate **`LEFT` / `RIGHT` text alignment** and smooth **`VERTICAL` / `HORIZONTAL` single-axis billboard tracking** (works seamlessly with **FancyHolograms**, DecentHolograms, etc.).
- **Native 1-Entity ModelEngine 4 (`BedrockModelBridge`):** renders each ModelEngine 4 mob/VFX as 1 single `kaizer_meg:*` Bedrock entity with live hurt red flash, head look, scale, and `partvis`.
- **Custom Elytra (`bedrock.custom-elytras`):** reads `kaizer_elytras.json` and syncs `kaizer:elytra` on `minecraft:player` via `KaizerExtension`.
- **Built-in MoreRows (`bedrock.more-rows`):** resizes 1/2/4/5-row chests cleanly without standalone GeyserMoreRows conflicts.
- **Thrown Trident Fix (`bedrock.fix-thrown-tridents`):** keeps custom thrown tridents visible in 3D on Bedrock.

## Minimap & World Map (Java + Bedrock)
Set `minimap.enabled: true` in `config.yml` and add a **Minimap** element in HUD Studio (16-direction arrow, Nether cave maps, EssentialsX / CMI / HuskHomes home pins). GUI Studio's **Map / World Map** works on both Java menus and Bedrock forms with pan/zoom.

## Thai / ภาษาไทย
ปลั๊กอินเซิร์ฟเวอร์ครบวงจรของ KaizerHUD Studio: รองรับเมนู GUI Studio, HUD Bedrock, มินิแมพ/World Map, **BedrockHex** (ไล่สี RGB OKLab), **Display & FancyHolograms Bridge** (`TEXT_DISPLAY` จัดซ้าย/ขวา + หมุนแกนเดี่ยว, `BLOCK_DISPLAY`, `ITEM_DISPLAY`, เฟอร์นิเจอร์ CraftEngine), **ModelEngine 4 แบบ 1 Entity**, **Custom 2D/3D Elytra**, **MoreRows ในตัว**, และแก้สามง่ามลอย ใช้คำสั่ง `/kcore` (รวมถึง `/kcore hex`, `/kcore hud`, `/kcore minimap`, `/kcore trident`)
