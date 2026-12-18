# KaizerCore Addon & Skript Starter Kit

Build custom interactive GUI features for **both Java & Bedrock** using either:

1. **Java Addon JAR** — drop into `plugins/KaizerCore/addons/*.jar` (hot-reloadable via `/kcore addons reload`, zero server restart needed).
2. **Skript (`.sk`)** — drop into `plugins/Skript/scripts/*.sk` (zero overhead when Skript is not installed).

---

## 1. Building the Example Java Addon

First install `KaizerCore` to your local Maven repo (or depend on `KaizerCore-1.1.1.jar` as `provided`):

```bash
cd plugins/KaizerCore
mvn clean install

cd ../KaizerAddon-Example
mvn clean package
```

Copy `target/KaizerAddon-Example-1.0.0.jar` into `plugins/KaizerCore/addons/`, then run:

```
/kcore addons reload
/kcore addons list
/kcore addons info daily_rewards
```

### Addon Hooks Available (`KaizerAddon`)

| Hook | GUI Studio Syntax | Example |
|---|---|---|
| `registerAction("daily", ctx -> ...)` | Button Action: `daily:<sub[:rest]>` | `daily:claim:1`, `daily:note` |
| `registerVarProvider("daily_", (p, key) -> ...)` | Text / Label / Tooltip: `{daily_*}` | `{daily_streak}`, `{daily_status_1}` |
| `registerItemProvider("daily", (p, arg) -> ...)` | Item element: `daily:<arg>` | `daily:1` (renders on Java + Bedrock!) |
| `registerTooltipProvider("daily", (p, arg) -> ...)` | Button Tooltip: `daily:<arg>` | `daily:1` |
| `api().openInput(p, title, initial, val -> ...)` | Native Java Dialog / Bedrock CustomForm | Text input prompt |

---

## 2. Using Skript (`daily_rewards.sk`)

Install [Skript](https://github.com/skriptlang/skript/releases) alongside `KaizerCore` — KaizerCore automatically detects Skript and registers:

- **Events**: `on kaizer menu open [of "<id>"]`, `on kaizer menu click [of "<id>"]`, `on kaizer menu close [of "<id>"]`, `on kaizer action ["<name>"]` (triggered by button action `sk:<name>` or `sk:<name>:<arg>`)
- **Effects**: `open kaizer menu %string% to %player%`, `close kaizer menu of %player%`, `refresh kaizer menu of %player%`, `clear kaizer vars of %player%`, `set kaizer text/item/tooltip %string% of %player% to ...`
- **Expressions**: `kaizer var %string% of %player%` (get / set / delete), `current kaizer menu of %player%`, `event-kaizer-menu`, `event-kaizer-element`, `event-kaizer-action`, `event-kaizer-arg`
- **Conditions**: `%player% has a kaizer menu open`, `%player% is a bedrock player`
