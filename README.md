# KaizerHUD Studio

Visual HUD & GUI Studio for **Minecraft Bedrock JSON UI** (via GeyserMC) and **Minecraft Java Edition** — 100% free and open source under **GPL-3.0**.

> **[Download Latest Release](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)** (Windows Installer / Portable `.exe` + server plugins `.jar`) · **[Wiki (EN / TH)](https://github.com/tomzangsad/KaizerHUD-Studio/wiki)** · **[User Guide (EN / TH)](docs/USER_GUIDE.md)** · **[Plugin Setup (EN / TH)](plugins/README.md)** · **[Developer & Build Guide](docs/DEVELOPMENT.md)**

---

## Start Here — Choose Your Guide

| Who you are | Read this | What you'll find |
|---|---|---|
| **Server Owner / Designer** *(No coding required)* | **[docs/USER_GUIDE.md](docs/USER_GUIDE.md)** | Download Installer or Portable `.exe`, design HUDs/GUIs, export ready-to-drop server zips, and install on your server |
| **Server Admin (Plugins)** | **[plugins/README.md](plugins/README.md)** | Installing & configuring `KaizerCore` |
| **Developer / Contributor** *(Fork, Clone & Build)* | **[docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)** | Prerequisites, `git clone`, dev server, unit tests, and building `.exe` / installer / `.jar` from source |

---

## Features

- **Visual HUD Designer** — Drag-and-drop canvas for images, animated flip-book sprites, status bars (health, food, armor, air, XP, custom bars), PlaceholderAPI text slots, player heads, XP level labels, nameplates, hotbar widgets, and live **Minimap** (Java + Bedrock).
- **HUD Forge & Themes** — 95+ procedural pixel-art HUD presets and themes to kickstart designs in seconds.
- **GUI Studio** — Design mouse-driven menus with 3D player doll / mannequin previews, item pickers, live **Map / World Map** (pan/zoom, explored regions, home pins), and animation timelines that export for both Java (hologram + cursor) and Bedrock (server forms).
- **Groups, Repeat & Components** — Group elements to give them one set of PAPI visibility conditions, repeat a group as a list or grid with `{i}` (top-10s, shop rows), and turn a header or nav bar into a component you edit once for every page.
- **Smart menu logic** — Button cooldowns and usage limits (`cooldown:24h`, `limit:3/day`), progress bars (`{bar:…}`) and countdowns (`{countdown:daily 20:00}`), crate roulettes up to 60 s, and a Preview that shows PAPI conditions with test values or a real player's values.
- **KaizerLive Sync** — Link the app to your server (`/kcore link`) and push menus as drafts for testers, publish them for everyone (Java pack + Bedrock pack at next join), pull server edits back, and send the HUD to KaizerCore from HUD Studio.
- **Live Code View & Folder Sync** — Inspect generated `ui/hud_screen.json`, `manifest.json`, and `config.yml` in real time, apply non-destructive overrides, and sync straight to a Bedrock `development_resource_packs` folder.
- **Unified Export + Geyser Selector** — Both HUD Studio and GUI Studio share one **Geyser server** setting (`Spigot/Paper/Purpur/Folia`, `Velocity`, `BungeeCord/Waterfall`, `Standalone`, `Fabric`, `NeoForge`, `ViaProxy`) plus Java pack hosts (`ItemsAdder`, `Nexo`, `Oraxen`, `CraftEngine`).
- **Java HUD Import & Export** — Import existing BetterHud / MythicHUD / HappyHUD / CustomNameplates packs and export Java HUD configs (including the Java HUD Minimap via BetterHud) alongside your Bedrock `.mcpack`.

---

## Quick Usage (For Users — No Compiling Needed)

1. **Download** the Windows Installer (`KaizerHUD Studio_*_x64-setup.exe`) or Portable (`kaizerhud-portable.exe`), plus the companion plugin `.jar` files from **[GitHub Releases](https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest)**.
2. **Design** your HUD (or switch to **GUI Studio**), choose your **Geyser server** type, and click **Export** (`KaizerHUD_<namespace>.zip` / `KaizerUI_<namespace>.zip`).
3. **Install** `KaizerCore-1.0.1.jar` into `plugins/`, then drop the exported folders into your server (and proxy/standalone Geyser if separate).

👉 Full step-by-step instructions (English & Thai): **[docs/USER_GUIDE.md](docs/USER_GUIDE.md)**

---

## Companion Server Plugins

| Plugin | Purpose | Guide |
|---|---|---|
| **KaizerCore** (`1.0.x`) | One plugin for everything Studio makes: GUI Studio menus (holograms on Java, server forms on Bedrock), the Bedrock HUD from HUD Studio, and live Minimap / World Map for both Java & Bedrock (Paper / Purpur / Folia 1.21.x–26.x; Java Developer API `kz.kaizercore.api`). Replaces KaizerUI and KaizerMultiBar | [plugins/KaizerCore/README.md](plugins/KaizerCore/README.md) · [plugins/README.md](plugins/README.md) · [Java API](plugins/KaizerCore/API.md) |

## Local MCP Server (AI Assistant Integration)

Use [mcp-server/README.md](mcp-server/README.md) to connect Antigravity, Claude Desktop, or Cursor directly to GUI Studio projects via MCP (`stdio` JSON-RPC 2.0, zero external npm dependencies). The server gives the AI working instructions, ready-made prompts (build a menu, review a menu, VIP-only section), a design review tool, groups / repeat, Live Sync, and exports the same plugin YAML as the app.

---

## For Developers & Contributors

Want to fork, clone, modify the code, or build from source?

- **Setup, Clone & Build Commands:** [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)
- **System Architecture & Roadmap:** [ARCHITECTURE.md](ARCHITECTURE.md)
- **How to Contribute (Code, Templates, Translations):** [CONTRIBUTING.md](CONTRIBUTING.md)
- **Technical Specs Index (EN + TH):** [docs/README.md](docs/README.md)
- **Community & Support:** [Discord](https://discord.gg/rNGH2SpNs5) · [GitHub Discussions](https://github.com/tomzangsad/KaizerHUD-Studio/discussions)

---

## License & Trademarks

- **Source Code:** Licensed under the [GNU General Public License v3.0 (GPL-3.0)](LICENSE). If you modify and distribute this software or its plugins, you must release your modified source code under GPL-3.0 as well.
- **Trademarks:** The names **KaizerHUD Studio**, **KaizerCore**, **KaizerMultiBar**, **KaizerUI**, and **KaizerMC** refer to this official project. Forks should use a distinct name for modified distributions.
