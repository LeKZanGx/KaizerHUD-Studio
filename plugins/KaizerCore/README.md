# KaizerCore

The server plugin for **KaizerHUD Studio**: GUI Studio menus (holograms for Java, forms for Bedrock), the Bedrock HUD from HUD Studio, and live Minimap / World Map for Java & Bedrock. It replaces **KaizerUI** and **KaizerMultiBar**.

## Install
1. Paper / Purpur / Folia 1.21+ (Java 21). Recommended: PacketEvents, PlaceholderAPI, Geyser + Floodgate.
2. Remove `KaizerUI-*.jar` and `KaizerMultiBar-*.jar`, put `KaizerCore-*.jar` in `plugins/`, restart. The first start copies their settings, menus and HUD into `plugins/KaizerCore/` (the old folders are left as they were).
3. Export from Studio and drag the zip's `plugins/` folder onto the server's:

| File | Made by |
|---|---|
| `plugins/KaizerCore/config.yml` | the plugin (your settings; Studio never writes it) |
| `plugins/KaizerCore/hud/hud.yml` | HUD Studio |
| `plugins/KaizerCore/gui/studio.yml`, `gui/menus/*.yml` | GUI Studio |

## Commands
- `/kcore open <menu> [player]`, `close`, `list`, `reload`, `fov`, `speed`, `link` · `unlink` · `live` (KaizerLive Sync) — `/kui` works too
- `/kcore hud [toggle|reload|status]` — same as `/kzbos`
- `/kcore minimap [on|off|status]`

Permissions keep the old names (`kaizerui.*`, `kaizermultibar.*`), and so do the `%kaizerbar_…%` placeholders.

## Minimap & World Map (Java + Bedrock)
Set `minimap.enabled: true` in `config.yml`. Add a **Minimap** element in HUD Studio (Bedrock HUD pack + optional Java BetterHud HUD via `%kaizercore_minimap_...%`, or Java off-hand map fallback). Includes 16-direction arrow, Nether cave maps (`minimap.roofed-worlds`), and home pins (EssentialsX / CMI / HuskHomes). GUI Studio's **Map / World Map** element renders on both Java menus and Bedrock forms with pan/zoom (`map:up|down|left|right|in|out|home`). Not on Folia.

## Thai / ภาษาไทย
ปลั๊กอินเซิร์ฟเวอร์ของ KaizerHUD Studio ใช้แทน KaizerUI และ KaizerMultiBar: ถอด jar เก่าทั้งสองออก ใส่ `KaizerCore-*.jar` แล้วรีสตาร์ต ครั้งแรกจะคัดลอกค่าตั้ง เมนู และ HUD เดิมมาให้ ไฟล์จาก HUD Studio อยู่ที่ `plugins/KaizerCore/hud/hud.yml` ไฟล์จาก GUI Studio อยู่ที่ `plugins/KaizerCore/gui/` คำสั่ง `/kcore` (ใช้ `/kui` และ `/kzbos` ได้เหมือนเดิม) เปิดมินิแมพด้วย `minimap.enabled: true`
