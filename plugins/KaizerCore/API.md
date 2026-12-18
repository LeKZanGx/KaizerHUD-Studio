# KaizerCore Developer API (`kz.kaizercore.api`)

KaizerCore exposes a clean Bukkit API and event system so other plugins can open menus, inject per-player placeholders, swap items/texts dynamically, and handle button clicks (`event:<key>`) on both **Java** and **Bedrock**.

## 1. Obtaining the API

In your `plugin.yml`, add:
```yaml
depend: [KaizerCore] # or softdepend: [KaizerCore]
```

Then retrieve the API either directly or via Bukkit's `ServicesManager`:

```java
import kz.kaizercore.api.KaizerCore;

if (KaizerCore.isAvailable()) {
    KaizerCore ui = KaizerCore.get();
}

// Or via ServicesManager:
KaizerCore ui = Bukkit.getServicesManager().load(KaizerCore.class);
```

## 2. Methods (`kz.kaizercore.api.KaizerCore`)

| Method | Description |
|---|---|
| `open(Player, String menuId)` | Opens a menu (automatically picks Java or Bedrock). Returns `false` if the menu ID does not exist. |
| `open(Player, String menuId, Map<String, String> placeholders)` | Opens a menu with per-player custom placeholders (`%key%` and `{key}`). |
| `close(Player)` | Closes the player's open Java menu. |
| `isOpen(Player)` | Returns `true` if the player currently has a Java or Bedrock KaizerCore menu open. |
| `currentMenuId(Player)` | Returns the currently open menu ID, or `null`. |
| `isBedrock(Player)` *(v1.2.2+)* | Returns `true` if the player is connected via Bedrock (Floodgate / Geyser / KaizerProxy). |
| `menuIds()` / `hasMenu(String)` | Lists loaded menu IDs / checks if a menu exists. |
| `refresh(Player)` | Re-evaluates texts, placeholders, dynamic items, tooltips, and armor outfits immediately (Java + Bedrock). |
| `setPlaceholder(Player, String key, String value)` | Sets a custom placeholder for the player (`null` removes it). |
| `getPlaceholder(Player, String key)` *(v1.2.2+)* | Gets a custom placeholder previously set for the player, or `null`. |
| `clearPlaceholders(Player)` | Clears custom placeholders for the player. |
| `setDynamicText(Player, String elementId, String text)` | Overrides the text/label of a specific `text` or `button` element for this player. |
| `setDynamicItem(Player, String elementId, ItemStack item)` | Overrides the displayed `ItemStack` of an `item` element for this player (Java & Bedrock). |
| `setDynamicTooltip(Player, String elementId, Component\|String)` *(v1.2.2+)* | Overrides the tooltip of a button element for this player (Java & Bedrock). |
| `clearDynamicOverrides(Player)` | Clears dynamic text, item, and tooltip overrides for the player. |
| `openInput(Player, String title, String initial, Consumer<String>)` *(v1.2.2+)* | Opens a native input prompt (Java Dialog / Bedrock CustomForm / Chat fallback). |
| `runEntity(Player, Runnable)` / `runAsync(Runnable)` *(v1.2.2+)* | Paper & Folia-safe scheduling helpers. |
| `registerAction / VarProvider / ItemProvider / TooltipProvider` *(v1.2.2+)* | Registers custom actions, live `{vars}`, dynamic items, and tooltips; call `unregisterOwner(ownerId)` on disable. |
| `reload()` | Reloads `config.yml`, `studio.yml`, and `menus/*.yml`. |

> For drop-in Addon JARs (`plugins/KaizerCore/addons/*.jar`) and Skript integration, see **[docs/ADDONS_AND_SKRIPT.md](../../docs/ADDONS_AND_SKRIPT.md)** and **[plugins/KaizerAddon-Example/](../KaizerAddon-Example/)**.

## 3. Bukkit Events (`kz.kaizercore.api.event`)

- **`MenuOpenEvent`** (`Cancellable`) — Fired right before opening a menu on Java or Bedrock. Listeners can cancel opening or mutate `event.getPlaceholders()`.
- **`MenuClickEvent`** (`Cancellable`) — Fired whenever a player clicks a button. If the button has an `event:<key>` action, `event.getEventKey()` returns `<key>`. Cancelling stops the button's configured actions.
- **`MenuCloseEvent`** — Fired when a menu closes (`Reason`: `PLAYER_SNEAK`, `BUTTON_CLOSE`, `SWITCH_MENU`, `DAMAGED`, `TELEPORT`, `WORLD_CHANGE`, `DEATH`, `QUIT`, `API`, `RELOAD`, `BEDROCK_DISMISSED`).
- **`MenuActionEvent`** *(v1.2.2+)* — Fired when a button runs `sk:<name>` or `sk:<name>:<arg>` (consumed by Skript `on kaizer action` or any Bukkit listener).

## 4. Examples

### Custom Shop Button with `event:buy_vip`
In GUI Studio, add `event:buy_vip` to the button's **Actions**:

```java
import kz.kaizercore.api.KaizerCore;
import kz.kaizercore.api.event.MenuClickEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

public final class ShopListener implements Listener {
    @EventHandler
    public void onMenuClick(MenuClickEvent e) {
        if (!"shop".equals(e.getMenuId())) return;
        if (!"buy_vip".equals(e.getEventKey())) return;

        var player = e.getPlayer();
        if (!hasEnoughCoins(player, 500)) {
            e.setCancelled(true);
            player.sendMessage("§cNot enough coins!");
            return;
        }
        takeCoins(player, 500);
        KaizerCore.get().setPlaceholder(player, "coins", String.valueOf(getCoins(player)));
        KaizerCore.get().refresh(player);
    }
}
```

### Dynamic Auction / Reward Item
```java
KaizerCore ui = KaizerCore.get();
ui.setDynamicItem(player, "featured_slot", auctionItemStack);
ui.setDynamicText(player, "featured_price", "&ePrice: &6" + price + "g");
ui.open(player, "auction", Map.of("seller", sellerName));
```
