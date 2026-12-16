# KaizerHUD Studio

Visual **HUD Studio**, **GUI Studio**, **Dialogue Studio (DLG)**, and **J2B Java-to-Bedrock Pack Converter** for **Minecraft Bedrock Edition** (via GeyserMC) and **Minecraft Java Edition** — 100% free and open source under **GPL-3.0**.

> **[Download Latest Release](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)** (Windows Installer `.exe` / Linux `.AppImage` & `.deb` + `KaizerCore`, `KaizerConverter`, `KaizerProxy` & `KaizerExtension` `.jar`) · **[Wiki (EN / TH)](https://github.com/tomzangsad/KaizerHUD-Studio/wiki)** · **[User Guide (EN / TH)](docs/USER_GUIDE.md)** · **[Dialogue Studio](docs/DIALOGUE_STUDIO.md)** · **[J2B Pack Converter](docs/J2B_PACK_CONVERTER.md)** · **[Zero-PC KaizerConverter](docs/KAIZER_CONVERTER.md)** · **[Plugin Setup (EN / TH)](plugins/README.md)** · **[Addons & Skript](docs/ADDONS_AND_SKRIPT.md)** · **[Developer & Build Guide](docs/DEVELOPMENT.md)**

---

## Start Here — Choose Your Guide

| Who you are | Read this | What you'll find |
|---|---|---|
| **Server Owner / Designer** *(No coding required)* | **[docs/USER_GUIDE.md](docs/USER_GUIDE.md)** | Download Windows Installer `.exe` (or Linux `.AppImage`/`.deb`), design HUDs/GUIs/NPC dialogues, convert Java packs via J2B, and install on your server |
| **Dialogue Studio (DLG)** | **[docs/DIALOGUE_STUDIO.md](docs/DIALOGUE_STUDIO.md)** | RPG NPC dialogues for Java + Bedrock: colored text, page links (Flow), choices, and export for ItemsAdder / Nexo / Oraxen / CraftEngine |
| **Java-to-Bedrock Pack Converter (J2B)** | **[docs/J2B_PACK_CONVERTER.md](docs/J2B_PACK_CONVERTER.md)** | Convert ItemsAdder / Nexo / Oraxen / CraftEngine / ModelEngine 4 packs to Bedrock with BedrockHex, 3D Elytra, Spears & Furniture |
| **Zero-PC Server Converter (`KaizerConverter`)** | **[docs/KAIZER_CONVERTER.md](docs/KAIZER_CONVERTER.md)** | No PC needed — run `/kconvert` directly on your server to convert Resource Packs, `.bbmodel`, LuxDialogues, and BetterHud / MythicHUD / HappyHUD |
| **Server Admin (Plugins)** | **[plugins/README.md](plugins/README.md)** | Installing & configuring `KaizerCore`, `KaizerConverter`, `KaizerProxy`, and `KaizerExtension` |
| **Addon & Skript Creators** | **[docs/ADDONS_AND_SKRIPT.md](docs/ADDONS_AND_SKRIPT.md)** | Build custom Java addons (`plugins/KaizerCore/addons/*.jar`) or Skript (`.sk`) logic for Java & Bedrock menus |
| **Developer / Contributor** *(Fork, Clone & Build)* | **[docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)** | Prerequisites, `git clone`, dev server, unit tests, and building `.exe` / installer / `.jar` from source |

---

## Features

### 1. Visual HUD Studio
- **Drag-and-Drop HUD Canvas** — Images, animated flip-book sprites, status bars (health, food, armor, air, XP, custom bars), PlaceholderAPI text slots, player heads, XP level labels, nameplates, hotbar widgets, and live **Minimap** (Java + Bedrock).
- **Pixel Studio & Creative Art** — Built-in pixel-art sprite/icon editor across HUD, GUI, and Dialogue workspaces (`ui/js/pixelstudio.js`), plus `pixel_*` tools in the local MCP server.
- **Java HUD Import & Export** — Import existing BetterHud / MythicHUD / HappyHUD / CustomNameplates packs and export Java HUD configs alongside your Bedrock `.mcpack`.
- **Live Code View & Folder Sync** — Inspect generated `ui/hud_screen.json`, `manifest.json`, and `hud.yml` in real time, apply non-destructive overrides, and sync directly to a Bedrock `development_resource_packs` folder.

### 2. GUI Studio
- **Real Mouse Java Menus (1.21.6+) & Bedrock Dynamic HUD** — Design pixel-exact menus with real native mouse cursor (Java Dialog API), zero-flicker Bedrock Dynamic HUD overlays (Windows & Mobile touch), inline controls (slider, stepper, segmented, dropdown, switch, checkbox), UI Presets (Ore UI style), and automatic Hologram fallback for older clients.
- **Ready-to-Use Templates** — Includes **Kaizer Market (`/market`)** with live **zAuctionHouse v4** integration & 3D purchase confirmation (`market_confirm`), plus **Kaizer Shop (`/kshop`)** with Vault Buy/Sell and Settings (`/ksettings`).
- **3D Custom & Vanilla Icons (`CustomIconIndex`)** — Auto-builds crisp `18×18` / `38×38` Java icon fonts for **CraftEngine, ItemsAdder, Nexo, and Oraxen** items plus 3D vanilla blocks/items, alongside 3D player doll / mannequin previews, live **Map / World Map**, and animation timelines.
- **Groups, Repeat, Smart Logic & Live Sync** — Shared PAPI visibility conditions, cooldowns (`cooldown:24h`), usage limits (`limit:3/day`), progress bars (`{bar:…}`), countdowns, crate roulettes, and **KaizerLive Sync** (`/kcore link`).

### 3. Dialogue Studio (DLG)
- **RPG NPC Dialogues for Java + Bedrock** — Dialogue box with portrait, name plate, typewriter text and clickable choices; Java ActionBar HUD and Bedrock HUD + bottom choice form via **KaizerCore** (`/kcore dlg start <id>`).
- **Colored Text Without Codes** — Text fields show colors; select text for colors, gradients, bold / italic; paste `&#RRGGBB` / `<#RRGGBB>` / Birdflop codes; click any text in the preview to edit it. Real RGB on Java, BedrockHex on Bedrock.
- **Page Flow** — See every page and link as a map; drag to link, click a line to unlink; rename-safe page IDs; PAPI conditions and actions per choice.
- **Fits the Box** — Preview wraps exactly like the game (4 lines); KaizerCore splits longer text into parts automatically (click to continue).
- **One Export Window** — Geyser server + Java pack for **ItemsAdder**, **Nexo**, **Oraxen**, **CraftEngine** or a standalone zip; Templates and LuxDialogues `.yml` import.

### 4. J2B Pack Converter (Java → Bedrock + Geyser V2)
- **1-Step Auto Convert & 3D WebGL Icon Render** — Drop a Java resource pack (`.zip`) or plugin folder (**ItemsAdder**, **Nexo**, **Oraxen**, **CraftEngine**, or vanilla 1.21.4+ `items/*.json`) to scan, convert, render 3D inventory icons, and export a ready-to-drop server bundle.
- **Built-in BedrockHex V2 (OKLab Collision-Free RGB)** — Automatically avoids existing font pages, Thai, CJK, and Emoji PUA (`E0–F8`), generating crisp native `128×128` proportional font sheets (~1,344+ RGB shades + Small Caps + Symbols) and `plugins/KaizerCore/bedrockhex.json`.
- **Native 1-Entity ModelEngine 4 Compiler (`.bbmodel`)** — Compiles `.bbmodel` blueprints into single native Bedrock `kaizer_meg:*` entities (1 stitched atlas, full bone animations, Catmull-Rom baking, `partvis` bitmasks, and RenderDragon red hurt flash) — cutting entity overhead 30–45×.
- **Custom Elytra System (2D Static, 2D Animated & 3D Animated)** — Full chest-glider rendering on `minecraft:player` with zero vanilla overlap, custom chest-slot icon JSON UI, and 100% native Bedrock gliding physics.
- **Pure-RP 2D Custom Spears** — Hold, left-click stab, and right-click spin/charge/jousting animations via pure resource pack + Geyser V2 `use_modifiers` (zero extension needed).
- **Custom Armor, Blocks, Furniture, Chest GUI Overlays, MoreRows & Emojis** — Full Geyser V2 mappings, inverted backface-outline & Z-fighting mitigation, lossless PNG/JSON compression + SHA-256 icon/asset deduplication, tight `align4` atlases, and pack merging.

### 5. KaizerConverter — Zero-PC Server-Side Auto-Converter Plugin
- **1-Command Conversion & In-Game Settings UI (`/kconvert`)** — Built for server owners without a PC: runs 100% in pure Java headless mode (zero GPU) with SHA-256 incremental caching, lossless PNG/JSON/ZIP optimization, auto-backup cap (max 2), and an in-game `/kconvert` Settings UI (**Paper 1.21.6+ Native Dialog** on Java with zero Java RP collision, **Cumulus CustomForm** on Bedrock) including **per-namespace animation toggles**.
- **Full J2B + Models + Dialogues + Universal HUD** — Auto-detects **CraftEngine / ItemsAdder / Nexo / Oraxen**, **BetterModel / ModelEngine `.bbmodel`**, **LuxDialogues**, and **BetterHud / MythicHUD / HappyHUD** (including custom RPG Mana/Stamina bars, vertical bars, and flipbook strips), and auto-streams `.mcpack` + Geyser V2 mappings directly to local Geyser or `KaizerProxy` on Velocity.

---

## Quick Usage (For Users — No Compiling Needed)

1. **Download** the Windows Installer (`KaizerHUD-Studio_*_x64-setup.exe`) or Linux `.AppImage`/`.deb`, plus **`KaizerCore`**, **`KaizerProxy`** *(Velocity only)*, and **`KaizerExtension`** `.jar` files from **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**.
2. **Choose a workspace** in the top bar (**HUD**, **GUI**, **J2B**, or **DLG**), configure your **Geyser server** type (`Spigot/Paper/Purpur/Folia`, `Velocity`, `BungeeCord/Waterfall`, `Standalone`, `Fabric`, `NeoForge`, `ViaProxy`), and click **Export**.
3. **Install plugins:**
   - Put `KaizerCore-*.jar` in your server's `plugins/` folder.
   - *(For J2B furniture / 3D displays / ModelEngine 4 / Custom Elytra)* Put `KaizerExtension-*.jar` in `plugins/Geyser-Spigot/extensions/` (or your proxy/standalone Geyser `extensions/` folder).
4. Drop the exported `plugins/` files into your server and restart.

👉 Full step-by-step instructions (English & Thai): **[docs/USER_GUIDE.md](docs/USER_GUIDE.md)**

---

## Companion Server Plugins

| Plugin | Version | Purpose | Guide |
|---|---|---|---|
| **KaizerCore** | `1.1.5+` | All-in-one server plugin for Paper / Purpur / Folia `1.21.x–26.x`: **Real Mouse Java Dialogs + Bedrock Dynamic HUD menus**, **zAuctionHouse v4 Market (`/market`)**, **Custom & Vanilla 3D Icon Fonts**, Bedrock HUD, **RPG Dialogues**, Java/Bedrock Minimap & World Map, **BedrockHex RGB**, **Universal Display & FancyHolograms Bridge**, **Native 1-Entity ModelEngine 4**, **Custom Elytra Sync**, **Built-in MoreRows**, and **Thrown Trident Fix**. | [plugins/KaizerCore/README.md](plugins/KaizerCore/README.md) · [plugins/README.md](plugins/README.md) · [Java API](plugins/KaizerCore/API.md) |
| **KaizerConverter** | `1.0.3` | **Zero-PC Server-Side Auto-Converter** for Paper / Purpur / Folia `1.21.x–26.x`: run `/kconvert` directly on your host to convert CraftEngine/IA/Nexo/Oraxen packs, BetterModel/ModelEngine `.bbmodel`, LuxDialogues, and BetterHud/MythicHUD/HappyHUD into Bedrock `.mcpack` + Geyser V2 mappings (pure Java, zero GPU). | [docs/KAIZER_CONVERTER.md](docs/KAIZER_CONVERTER.md) · [plugins/KaizerConverter/README.md](plugins/KaizerConverter/README.md) |
| **KaizerProxy** | `1.0.1+` | Companion **Velocity Proxy Bridge** *(only when Geyser runs on Velocity)*: forwards entity properties, Live Sync Bedrock packs, and `KaizerConverter` packs & Geyser mappings from backend servers to `Geyser-Velocity`. | [plugins/README.md](plugins/README.md) |
| **KaizerExtension** | `1.0.4+` | Companion **Geyser 2.12+ Extension** (zero `GeyserUtils` required): registers `kaizer:item_display` (with 60fps MoLang billboard `kaizer:bb`, vanilla/custom calibration `kaizer:mode`, and `kaizer:tint`), `kaizer_meg:*` ModelEngine 4 entities, and `kaizer:elytra` on `minecraft:player`. | [plugins/KaizerExtension/README.md](plugins/KaizerExtension/README.md) · [plugins/README.md](plugins/README.md) |

## Local MCP Server (AI Assistant Integration)

Use [mcp-server/README.md](mcp-server/README.md) to connect Claude (Desktop / Code), Google Antigravity, Gemini CLI or Cursor directly to GUI Studio projects via MCP (`stdio` JSON-RPC 2.0, zero external npm dependencies).

---

## For Developers & Contributors

- **Setup, Clone & Build Commands:** [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)
- **System Architecture & Roadmap:** [ARCHITECTURE.md](ARCHITECTURE.md)
- **How to Contribute (Code, Templates, Translations):** [CONTRIBUTING.md](CONTRIBUTING.md)
- **Technical Specs Index (EN + TH):** [docs/README.md](docs/README.md)
- **Community & Support:** [Discord](https://discord.gg/rNGH2SpNs5) · [GitHub Discussions](https://github.com/tomzangsad/KaizerHUD-Studio/discussions)

---

## License & Trademarks

- **Source Code:** Licensed under the [GNU General Public License v3.0 (GPL-3.0)](LICENSE). If you modify and distribute this software or its plugins, you must release your modified source code under GPL-3.0 as well.
- **Trademarks:** The names **KaizerHUD Studio**, **KaizerCore**, **KaizerExtension**, and **KaizerMC** refer to this official project. Forks should use a distinct name for modified distributions.

## Credits

- **GUI Studio → UI Presets** (buttons, panels, switches, sliders, icons): every picture is drawn by KaizerHUD Studio's own code (`ui/js/guistudio/gs_presets.js`, GPL-3.0). No image is copied from Minecraft or from other tools, and pictures you make with it are free to use in your packs. Their look follows the new Bedrock UI ("Ore UI") by Mojang Studios. The idea of a ready-made Ore UI preset list comes from [JSON-UI-Maker](https://github.com/SebTheSigma/JSON-UI-Maker) by SebTheSigma; thanks! None of its files are included, because that repository has no licence. You can still use its textures, or any other 9-slice PNG + `.json` textures you own, with **UI Presets → Imported → Import folder…**. Imported textures stay on your computer and keep their own licence.
- **Icons:** Pixelarticons (MIT) and Pixel Icon Library by HackerNoon (CC BY 4.0) are built in. Online icons come from [Iconify](https://iconify.design) open-source sets, and their licence is shown when you pick one.
- **Real mouse Java menus (Minecraft Dialog):** built from scratch in KaizerStudio and KaizerCore (GPL-3.0). The approach of drawing font-based menus with invisible click zones, click nonces, and screen-scale previews was inspired by [dialog-engine](https://github.com/resourcepack-ai/dialog-engine) (GPL-3.0); no code or artwork was copied.
- **ModelEngine animations on Bedrock (KaizerCore `BedrockModelBridge`):** the rule that decides which animations show when several play on the same bones is adapted from [GeyserModelEngine](https://github.com/GeyserExtensionists/GeyserModelEngine) (MIT License, Copyright (c) 2024 zimzaza4).
- KaizerHUD Studio is not affiliated with or endorsed by Mojang Studios or Microsoft. "Minecraft" is a trademark of Mojang Synergies AB.
