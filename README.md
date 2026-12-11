# KaizerHUD Studio

Visual **HUD Studio**, **GUI Studio**, **Dialogue Studio (DLG)**, and **J2B Java-to-Bedrock Pack Converter** for **Minecraft Bedrock Edition** (via GeyserMC) and **Minecraft Java Edition** — 100% free and open source under **GPL-3.0**.

> **[Download Latest Release](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)** (Windows Installer `.exe` / Linux `.AppImage` & `.deb` + `KaizerCore`, `KaizerProxy` & `KaizerExtension` `.jar`) · **[Wiki (EN / TH)](https://github.com/tomzangsad/KaizerHUD-Studio/wiki)** · **[User Guide (EN / TH)](docs/USER_GUIDE.md)** · **[Dialogue Studio](docs/DIALOGUE_STUDIO.md)** · **[J2B Pack Converter](docs/J2B_PACK_CONVERTER.md)** · **[Plugin Setup (EN / TH)](plugins/README.md)** · **[Developer & Build Guide](docs/DEVELOPMENT.md)**

---

## Start Here — Choose Your Guide

| Who you are | Read this | What you'll find |
|---|---|---|
| **Server Owner / Designer** *(No coding required)* | **[docs/USER_GUIDE.md](docs/USER_GUIDE.md)** | Download Windows Installer `.exe` (or Linux `.AppImage`/`.deb`), design HUDs/GUIs/NPC dialogues, convert Java packs via J2B, and install on your server |
| **Dialogue Studio (DLG)** | **[docs/DIALOGUE_STUDIO.md](docs/DIALOGUE_STUDIO.md)** | RPG NPC dialogues for Java + Bedrock: colored text, page links (Flow), choices, and export for ItemsAdder / Nexo / Oraxen / CraftEngine |
| **Java-to-Bedrock Pack Converter (J2B)** | **[docs/J2B_PACK_CONVERTER.md](docs/J2B_PACK_CONVERTER.md)** | Convert ItemsAdder / Nexo / Oraxen / CraftEngine / ModelEngine 4 packs to Bedrock with BedrockHex, 3D Elytra, Spears & Furniture |
| **Server Admin (Plugins)** | **[plugins/README.md](plugins/README.md)** | Installing & configuring `KaizerCore` (`1.0.8+`) and `KaizerExtension` (`1.0.3+`) |
| **Developer / Contributor** *(Fork, Clone & Build)* | **[docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)** | Prerequisites, `git clone`, dev server, unit tests, and building `.exe` / installer / `.jar` from source |

---

## Features

### 1. Visual HUD Studio
- **Drag-and-Drop HUD Canvas** — Images, animated flip-book sprites, status bars (health, food, armor, air, XP, custom bars), PlaceholderAPI text slots, player heads, XP level labels, nameplates, hotbar widgets, and live **Minimap** (Java + Bedrock).
- **HUD Forge & Themes** — 95+ procedural pixel-art HUD presets and themes to kickstart designs in seconds.
- **Java HUD Import & Export** — Import existing BetterHud / MythicHUD / HappyHUD / CustomNameplates packs and export Java HUD configs alongside your Bedrock `.mcpack`.
- **Live Code View & Folder Sync** — Inspect generated `ui/hud_screen.json`, `manifest.json`, and `hud.yml` in real time, apply non-destructive overrides, and sync directly to a Bedrock `development_resource_packs` folder.

### 2. GUI Studio
- **Cross-Platform Interactive Menus** — Design mouse-driven menus with 3D player doll / mannequin previews, item pickers, live **Map / World Map** (pan/zoom, explored regions, home pins), and animation timelines that export for both Java (hologram + cursor) and Bedrock (server forms).
- **Groups, Repeat & Components** — Group elements with shared PAPI visibility conditions, repeat lists/grids with `{i}`, and reuse shared header/nav components across pages.
- **Smart Menu Logic** — Button cooldowns (`cooldown:24h`), usage limits (`limit:3/day`), progress bars (`{bar:…}`), countdowns (`{countdown:daily 20:00}`), crate roulettes up to 60 s, and live PAPI preview.
- **KaizerLive Sync** — Link Studio to your server (`/kcore link`) to push draft menus for testers, publish Java + Bedrock packs live, pull server edits back, and push HUD updates directly.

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
- **Custom Armor, Blocks, Furniture, Chest GUI Overlays, MoreRows & Emojis** — Full Geyser V2 mappings, inverted backface-outline shell filtering, 85% lossless PNG/JSON compression, and pack merging.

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
| **KaizerCore** | `1.0.8+` | All-in-one server plugin for Paper / Purpur / Folia `1.21.x–26.x`: GUI Studio menus, Bedrock HUD, **RPG Dialogues (Dialogue Studio)**, Java/Bedrock Minimap & World Map, **BedrockHex RGB**, **Universal `ITEM_DISPLAY` / `BLOCK_DISPLAY` / `TEXT_DISPLAY` & FancyHolograms Bridge**, **Native 1-Entity ModelEngine 4**, **Custom Elytra Sync**, **Built-in MoreRows**, and **Thrown Trident Fix**. | [plugins/KaizerCore/README.md](plugins/KaizerCore/README.md) · [plugins/README.md](plugins/README.md) · [Java API](plugins/KaizerCore/API.md) |
| **KaizerExtension** | `1.0.3+` | Companion **Geyser 2.12+ Extension** (zero `GeyserUtils` required): registers `kaizer:item_display` (with 60fps MoLang billboard `kaizer:bb`, vanilla/custom calibration `kaizer:mode`, and `kaizer:tint`), `kaizer_meg:*` ModelEngine 4 entities, and `kaizer:elytra` on `minecraft:player`. | [plugins/KaizerExtension/README.md](plugins/KaizerExtension/README.md) · [plugins/README.md](plugins/README.md) |

## Local MCP Server (AI Assistant Integration)

Use [mcp-server/README.md](mcp-server/README.md) to connect Antigravity, Claude Desktop, or Cursor directly to GUI Studio projects via MCP (`stdio` JSON-RPC 2.0, zero external npm dependencies).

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
