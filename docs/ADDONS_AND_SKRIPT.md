# KaizerCore Addons & Skript Guide / คู่มือระบบ Addon และ Skript

[English](#english) · [ภาษาไทย](#ภาษาไทย)

> **Status:** Available since **v1.2.2** (`KaizerCore 1.1.2+`).
> **สถานะ:** ใช้งานได้ตั้งแต่ **v1.2.2** (`KaizerCore 1.1.2+`)

---

## English

### What Is a KaizerCore Addon?
- **KaizerHUD Studio** designs the visual UI (Java + Bedrock).
- **KaizerCore** renders that UI on your server (Real Mouse Java Dialogs, Holograms, Bedrock Dynamic HUD, and Bedrock Forms).
- **Addons (`plugins/KaizerCore/addons/*.jar`)** and **Skript (`.sk`)** supply the **custom game logic** behind buttons, text placeholders, dynamic items, tooltips, and input prompts — working automatically on **both Java and Bedrock** without touching KaizerCore's source code.

**Who is this for?**
- **Server Developers**: connect your server's custom systems (guilds, upgrades, dungeons, custom shops) to KaizerHUD Studio menus without dealing with Resource Packs, Java Dialogs, or Bedrock JSON UI.
- **Community Creators**: publish drop-in bridge addons (e.g. `KaizerAddon-Quests.jar`, `KaizerAddon-Jobs.jar`, `KaizerAddon-ShopGUIPlus.jar`) that pair with GUI Studio templates.
- **Server Admins (No Java required)**: write concise `.sk` scripts with Skript to wire live UI interactions in minutes.

---

### Part 1: Java Addons (`plugins/KaizerCore/addons/*.jar`)

#### 1.1 Quick Start

A complete working starter project (with a 2-page GUI Studio project `kaizer_daily.json`) lives in [`plugins/KaizerAddon-Example/`](../plugins/KaizerAddon-Example/).

1. Depend on `KaizerCore` (`provided`) and `paper-api` (`provided`) in Maven:

```xml
<dependency>
    <groupId>kz.kaizercore</groupId>
    <artifactId>KaizerCore</artifactId>
    <version>1.1.1</version>
    <scope>provided</scope>
</dependency>
```

2. Create `src/main/resources/addon.yml`:

```yaml
id: my_addon
name: My Custom Addon
version: "1.0.0"
main: com.example.myaddon.MyAddon
author: YourName
description: Custom interactive menu logic for KaizerCore.
api-version: "1.2"
depend: []        # optional hard plugin dependencies (e.g. [Vault])
softdepend: []    # optional soft plugin dependencies
```

3. Extend `kz.kaizercore.api.addon.KaizerAddon`:

```java
package com.example.myaddon;

import kz.kaizercore.api.addon.ActionResult;
import kz.kaizercore.api.addon.KaizerAddon;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

public final class MyAddon extends KaizerAddon {

    @Override
    public void onEnable() {
        // 1. Custom button action: myaddon:<sub[:rest]>
        registerAction("myaddon", ctx -> {
            if ("claim".equalsIgnoreCase(ctx.sub())) {
                ctx.player().getInventory().addItem(new ItemStack(Material.DIAMOND, 1));
                ctx.refresh();
            }
            return ActionResult.STAY; // STAY | CLOSE | SWITCHED
        });

        // 2. Live placeholder variables: {myaddon_*}
        registerVarProvider("myaddon_", (player, key) -> {
            if ("myaddon_points".equals(key)) return "1,250";
            return null;
        });

        // 3. Dynamic item elements (Java + Bedrock): myaddon:<arg>
        registerItemProvider("myaddon", (player, arg) -> new ItemStack(Material.EMERALD, 3));

        // 4. Dynamic button tooltips (Java + Bedrock): myaddon:<arg>
        registerTooltipProvider("myaddon", (player, arg) ->
                Component.text("Click to claim!", NamedTextColor.GOLD));
    }

    @Override
    public void onReload() {
        // Called on /kcore reload (reload your addon config files here)
    }

    @Override
    public void onDisable() {
        // All registered hooks and Bukkit listeners are cleaned up automatically
    }
}
```

4. Drop the compiled `.jar` into `plugins/KaizerCore/addons/` and run:

```
/kcore addons reload
/kcore addons list
/kcore addons info my_addon
```

#### 1.2 Addon Hooks & GUI Studio Syntax

| Hook Method | GUI Studio Field | Example |
|---|---|---|
| `registerAction(prefix, handler)` | Button Action | `daily:claim:1`, `daily:note` |
| `registerVarProvider(prefix, provider)` | Text / Label / Tooltip | `{daily_streak}`, `{daily_status_1}` |
| `registerItemProvider(prefix, provider)` | Item Element (`item`) | `daily:1` (Java + Bedrock) |
| `registerTooltipProvider(prefix, provider)` | Button Tooltip (`tooltip`) | `daily:1` (Adventure Component) |
| `registerListener(listener)` | Bukkit `Listener` | Auto-unregistered on unload |
| `api().openInput(p, title, initial, cb)` | Native Input Prompt | Java Dialog / Bedrock CustomForm / Chat |
| `extractDefaultMenus(dir)` | Bundled Menus | Extracts default YAML into `gui/` if absent |

#### 1.3 `ActionContext` & `ActionResult`

Inside `registerAction(prefix, ctx -> ...)`:
- `ctx.player()` — clicking `Player`
- `ctx.menuId()` / `ctx.elementId()` — current menu & element ID
- `ctx.prefix()` / `ctx.arg()` — prefix and placeholder-resolved argument
- `ctx.sub()` / `ctx.rest()` — splits `arg()` at the first `:` (`claim:5` → `sub="claim"`, `rest="5"`)
- `ctx.isBedrock()` — `true` for Bedrock players
- `ctx.refresh()` — refreshes the open menu in place (Java + Bedrock)
- `ctx.open(menuId)` / `ctx.close()` — navigate or close
- Return `ActionResult.STAY`, `ActionResult.CLOSE`, or `ActionResult.SWITCHED` (when opening another menu or `openInput`).

#### 1.4 Safety, Reserved Prefixes & Hot-Reload
- Core prefixes (`open`, `close`, `back`, `next`, `prev`, `cmd`, `console`, `buy`, `sell`, `ah`, `sk`, `input`, `minecraft`, `ia`, `nexo`, `oraxen`, `ce`, etc.) are protected and cannot be overwritten.
- Every hook executes inside an exception-isolated wrapper with 10 s throttled warnings — one buggy addon cannot crash KaizerCore.
- JARs run from shadow copies in `plugins/KaizerCore/addons/.runtime/`, so replacing a `.jar` on Windows and running `/kcore addons reload <id>` works without file locks.

#### 1.5 Admin Commands

| Command | Permission | Description |
|---|---|---|
| `/kcore addons list` | `kaizerui.admin` | List loaded addons + Skript hook status |
| `/kcore addons info <id>` | `kaizerui.admin` | Show metadata, JAR file, and registered hooks |
| `/kcore addons reload [id]` | `kaizerui.admin` | Hot-reload one addon or all addons from disk |

---

### Part 2: Skript Integration (`softdepend: [Skript]`)

When [Skript](https://github.com/skriptlang/skript) is installed, KaizerCore automatically hooks it. When Skript is **not** installed, `SkriptBridge` is never loaded by the JVM (**zero RAM / CPU overhead**).

#### 2.1 Connecting GUI Studio to Skript
1. Create a menu in GUI Studio (e.g. `daily_skript`).
2. Put `{your_var}` in Text elements and `{your_item}` in dynamic Item elements.
3. Note the **Element ID** of items/buttons you want to override (`sk_icon`, `btn_sk_gift`).
4. Set Button Actions to `sk:<name>` or `sk:<name>:<arg>` (e.g. `sk:click:plus`, `sk:gift:emerald`).

#### 2.2 Skript Syntax Reference

- **Events**
  - `on kaizer menu open [of "<menu_id>"]:` *(cancellable; `player`, `event-kaizer-menu`)*
  - `on kaizer menu click [of "<menu_id>"]:` *(cancellable; `player`, `event-kaizer-menu`, `event-kaizer-element`)*
  - `on kaizer menu close [of "<menu_id>"]:` *(`player`, `event-kaizer-menu`)*
  - `on kaizer action ["<action_name>"]:` *(fires on `sk:<name>[:<arg>]`; `player`, `event-kaizer-menu`, `event-kaizer-element`, `event-kaizer-action`, `event-kaizer-arg`)*
- **Effects**
  - `open kaizer menu %string% (to|for) %player%`
  - `close kaizer menu (of|for) %player%`
  - `refresh kaizer menu (of|for) %player%`
  - `clear kaizer (vars|placeholders) of %player%`
  - `set kaizer text %string% of %player% to %string%`
  - `set kaizer item %string% of %player% to %itemstack%`
  - `set kaizer tooltip %string% of %player% to %string%`
- **Expressions**
  - `[the] kaizer (var|placeholder) %string% of %player%` *(supports `get`, `set`, `delete`, `reset`)*
  - `[the] current kaizer menu of %player%`
  - `event-kaizer-menu`, `event-kaizer-element`, `event-kaizer-action`, `event-kaizer-arg`
- **Conditions**
  - `%player% has [a] kaizer menu open` / `%player% does not have [a] kaizer menu open`
  - `%player% is [a] bedrock player` / `%player% is not [a] bedrock player`

#### 2.3 Example Skript (`kaizer_daily_test.sk`)

```skript
on kaizer menu open of "daily_skript":
    set {_clicks} to {kzd::clicks::%player's uuid%} ? 0
    set kaizer var "sk_clicks" of player to "%{_clicks}%"
    set kaizer var "sk_status" of player to "&aReady!"
    set kaizer var "sk_last" of player to "menu open"
    if player is a bedrock player:
        set kaizer var "sk_platform" of player to "&bBedrock"
    else:
        set kaizer var "sk_platform" of player to "&aJava"
    set kaizer item "sk_icon" of player to diamond

on kaizer action "click":
    add 1 to {kzd::clicks::%player's uuid%}
    set kaizer var "sk_clicks" of player to "%{kzd::clicks::%player's uuid%}%"
    set kaizer var "sk_last" of player to "sk:%event-kaizer-action%:%event-kaizer-arg%"
    set kaizer var "sk_status" of player to "&eClicked!"
    refresh kaizer menu of player

on kaizer action "gift":
    give 1 emerald to player
    set kaizer item "sk_icon" of player to emerald
    set kaizer var "sk_status" of player to "&aEmerald Given!"
    set kaizer tooltip "btn_sk_gift" of player to "&aYou received an Emerald!"
    refresh kaizer menu of player
```

---

### Part 3: Regular Bukkit Plugins (Without an Addon JAR)

Any normal Paper/Spigot plugin can register the exact same hooks via `KaizerCore.get()` (see [plugins/KaizerCore/API.md](../plugins/KaizerCore/API.md)):

```java
KaizerCore api = KaizerCore.get();
api.registerAction("myplugin", "quest", ctx -> { ... });
api.registerVarProvider("myplugin", "quest_", (p, key) -> ...);
// On plugin disable:
api.unregisterOwner("myplugin");
```

---

## ภาษาไทย

### ระบบ Addon ของ KaizerCore คืออะไร?
- **KaizerHUD Studio** คือโปรแกรม **ออกแบบหน้าตา UI** (สวยครบทั้ง Java และ Bedrock)
- **KaizerCore** คือปลั๊กอิน **แสดงผล UI** บนเซิร์ฟเวอร์ (Java Real Mouse Dialog, Hologram, Bedrock Dynamic HUD, และ Bedrock Forms)
- **Addon (`plugins/KaizerCore/addons/*.jar`)** และ **Skript (`.sk`)** คือ **"ระบบหลังบ้าน / ลอจิกเกม"** ที่นักพัฒนาหรือแอดมินเขียนมาเสียบเพิ่ม เพื่อให้ปุ่ม ข้อความ ไอเทม Tooltip และกล่องกรอกข้อความในเมนูของ KaizerCore ทำงานจริงได้ทั้ง **Java และ Bedrock อัตโนมัติ** โดยไม่ต้องแก้โค้ดของ KaizerCore

**เหมาะกับใครบ้าง?**
- **Dev ประจำเซิร์ฟเวอร์**: เชื่อมระบบเฉพาะของเซิร์ฟตัวเอง (กิลด์, ตีบวก, ดันเจี้ยน, ร้านค้า, อาชีพ) เข้ากับ UI ของ KaizerCore โดยไม่ต้องยุ่งกับ Resource Pack, Java Dialog หรือ Bedrock JSON UI
- **ผู้สร้าง Addon แจก/ขายในชุมชน**: ทำไฟล์ `.jar` เชื่อมปลั๊กอินยอดนิยม (เช่น Quests, Jobs, ShopGUI+, Crates) วางขาย/แจกคู่กับเทมเพลต UI ของ KaizerHUD Studio
- **แอดมินเซิร์ฟที่ไม่ได้เขียน Java (สาย Skript)**: เขียนไฟล์ `.sk` สั้นๆ ก็ควบคุมเมนูและอัปเดตหน้าจอสดได้ทันที

---

### ส่วนที่ 1: การทำ Java Addon (`plugins/KaizerCore/addons/*.jar`)

ดูโปรเจกต์ต้นแบบพร้อมบิลด์ได้ที่ [`plugins/KaizerAddon-Example/`](../plugins/KaizerAddon-Example/) (มีทั้งโค้ด `DailyRewardsAddon.java`, ไฟล์เมนู `kaizer_daily.json`, และสคริปต์ตัวอย่าง `daily_rewards.sk`)

1. **เพิ่ม dependency `KaizerCore`** แบบ `<scope>provided</scope>` ใน `pom.xml`
2. **สร้างไฟล์ `src/main/resources/addon.yml`**:
   ```yaml
   id: daily_rewards
   name: Daily Rewards Example
   version: "1.0.0"
   main: com.example.daily.DailyRewardsAddon
   author: KaizerMC
   description: ระบบรับของรายวันตัวอย่าง
   api-version: "1.2"
   depend: []
   softdepend: []
   ```
3. **สร้างคลาสที่ `extends KaizerAddon`** แล้วลงทะเบียน Hook ใน `onEnable()`:

| เมธอดใน `KaizerAddon` | ช่องที่ใช้ใน GUI Studio | ตัวอย่างการใส่ค่า |
|---|---|---|
| `registerAction("daily", ctx -> ...)` | Button Action | `daily:claim:1`, `daily:note` |
| `registerVarProvider("daily_", (p, k) -> ...)` | Text / Label / Tooltip | `{daily_streak}`, `{daily_status_1}` |
| `registerItemProvider("daily", (p, arg) -> ...)` | Item Element | `daily:1` (แสดงทั้ง Java + Bedrock) |
| `registerTooltipProvider("daily", (p, arg) -> ...)` | Button Tooltip | `daily:1` (รองรับ Adventure Component) |
| `api().openInput(p, title, init, val -> ...)` | กล่องพิมพ์ข้อความ | Java Dialog / Bedrock CustomForm / Chat |

4. **บิลด์ `.jar` แล้วนำไปวางใน `plugins/KaizerCore/addons/`** จากนั้นพิมพ์คำสั่งในเกม:
   - `/kcore addons list` — ดู Addon ที่โหลดอยู่และสถานะ Skript (`Skript: on/off`)
   - `/kcore addons info <id>` — ดูข้อมูลไฟล์ JAR และ hooks ที่ลงทะเบียนไว้
   - `/kcore addons reload [id]` — รีโหลด Addon สดโดยไม่ต้องรีเซิร์ฟ (รองรับ Windows ไม่ติดล็อกไฟล์)

---

### ส่วนที่ 2: การใช้งานร่วมกับ Skript (`.sk`)

เพียงแค่เซิร์ฟเวอร์มีปลั๊กอิน [Skript](https://github.com/skriptlang/skript) ติดตั้งอยู่ `KaizerCore` จะเชื่อมให้อัตโนมัติ (ถ้าไม่ได้ลง Skript จะไม่โหลดคลาสเลย **ไม่กิน RAM / CPU เพิ่ม**)

**ขั้นตอนใน GUI Studio:**
1. สร้างเมนูและตั้ง ID (เช่น `daily_skript`)
2. ใส่ตัวแปร `{ชื่อตัวแปร}` ใน Text และ `{ชื่อไอเทม}` ใน Item ที่ต้องการเปลี่ยนรูปสด
3. จำ **Element ID** ของปุ่มหรือไอเทมไว้ (เช่น `sk_icon`, `btn_sk_gift`)
4. ใส่ Action ให้ปุ่มเป็น `sk:ชื่อaction` หรือ `sk:ชื่อaction:ค่าส่ง` (เช่น `sk:click:plus`)

**คำสั่ง Skript ที่ใช้งานได้:**
- **Events**: `on kaizer menu open [of "<menu_id>"]`, `on kaizer menu click [of "<menu_id>"]`, `on kaizer menu close [of "<menu_id>"]`, `on kaizer action ["<name>"]`
- **Effects**: `open kaizer menu %string% to %player%`, `close kaizer menu of %player%`, `refresh kaizer menu of %player%`, `clear kaizer vars of %player%`, `set kaizer text/item/tooltip %string% of %player% to ...`
- **Expressions**: `kaizer var %string% of %player%` (อ่าน/ตั้ง/ลบได้), `current kaizer menu of %player%`, `event-kaizer-menu`, `event-kaizer-element`, `event-kaizer-action`, `event-kaizer-arg`
- **Conditions**: `%player% has a kaizer menu open`, `%player% is a bedrock player`

**ตัวอย่างสคริปต์สั้นๆ (`plugins/Skript/scripts/kaizer_daily_test.sk`):**
```skript
on kaizer menu open of "daily_skript":
    set kaizer var "sk_clicks" of player to "%{kzd::clicks::%player's uuid%} ? 0%"
    set kaizer var "sk_platform" of player to "&bBedrock" if player is a bedrock player else "&aJava"
    set kaizer item "sk_icon" of player to diamond

on kaizer action "click":
    add 1 to {kzd::clicks::%player's uuid%}
    set kaizer var "sk_clicks" of player to "%{kzd::clicks::%player's uuid%}%"
    refresh kaizer menu of player
```
