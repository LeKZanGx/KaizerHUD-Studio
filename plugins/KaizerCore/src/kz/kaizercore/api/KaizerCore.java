package kz.kaizercore.api;

import kz.kaizercore.api.addon.ActionHandler;
import kz.kaizercore.api.addon.ItemProvider;
import kz.kaizercore.api.addon.TooltipProvider;
import kz.kaizercore.api.addon.VarProvider;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Public Developer API for KaizerCore.
 * Obtain an instance via {@link #get()} or Bukkit's {@code ServicesManager}.
 */
public interface KaizerCore {

    /** Returns the active KaizerCore API instance. Throws if KaizerCore is not enabled. */
    static KaizerCore get() {
        KaizerCore api = Holder.instance;
        if (api == null) throw new IllegalStateException("KaizerCore is not enabled");
        return api;
    }

    static boolean isAvailable() {
        return Holder.instance != null;
    }

    /** Internal holder set by KaizerCorePlugin on enable/disable. */
    final class Holder {
        private static volatile KaizerCore instance;
        private Holder() {}
        public static void set(KaizerCore api) { instance = api; }
    }

    boolean open(Player player, String menuId);

    boolean open(Player player, String menuId, Map<String, String> placeholders);

    void close(Player player);

    boolean isOpen(Player player);

    /** Returns the active menu ID for this player, or null if none is open. */
    String currentMenuId(Player player);

    /** True if the player is connected via Bedrock (Floodgate / Geyser). */
    boolean isBedrock(Player player);

    Set<String> menuIds();

    boolean hasMenu(String menuId);

    /** Immediately refreshes texts, placeholders, items, and tooltips in an open menu (Java or Bedrock). */
    void refresh(Player player);

    /** Sets a per-player placeholder (supports %key% and {key} in texts, labels, actions, tooltips). */
    void setPlaceholder(Player player, String key, String value);

    /** Gets a per-player placeholder set via {@link #setPlaceholder}, or null. */
    String getPlaceholder(Player player, String key);

    void clearPlaceholders(Player player);

    /** Overrides the text/label of a text or button element for this player. */
    void setDynamicText(Player player, String elementId, String text);

    /** Overrides the displayed ItemStack of an item element for this player (Java and Bedrock). */
    void setDynamicItem(Player player, String elementId, ItemStack item);

    /** Overrides the tooltip of a button element for this player (Adventure Component). */
    void setDynamicTooltip(Player player, String elementId, Component tooltip);

    /** Overrides the tooltip of a button element for this player (legacy &amp;/hex/MiniMessage string). */
    void setDynamicTooltip(Player player, String elementId, String text);

    void clearDynamicOverrides(Player player);

    /**
     * Opens a native input prompt (Java Dialog input / Bedrock CustomForm / chat fallback)
     * and invokes {@code onSubmit} on the player's entity thread with the entered value.
     */
    void openInput(Player player, String title, String initial, Consumer<String> onSubmit);

    /** Runs a task safely on the player's entity thread (Paper &amp; Folia safe). */
    void runEntity(Player player, Runnable task);

    /** Runs a task asynchronously (Paper &amp; Folia safe). */
    void runAsync(Runnable task);

    /* ───────────────────── Addon / Extension Registry ───────────────────── */

    /** Registers a custom button action handler for {@code <prefix>:<arg>}. */
    boolean registerAction(String ownerId, String prefix, ActionHandler handler);

    /** Registers a live variable resolver for {@code {<prefix>*}} (e.g. {@code daily_}). */
    boolean registerVarProvider(String ownerId, String prefix, VarProvider provider);

    /** Registers a dynamic {@link ItemStack} resolver for {@code <prefix>:<arg>}. */
    boolean registerItemProvider(String ownerId, String prefix, ItemProvider provider);

    /** Registers a dynamic tooltip resolver for {@code <prefix>:<arg>}. */
    boolean registerTooltipProvider(String ownerId, String prefix, TooltipProvider provider);

    /** Removes all actions and providers registered under {@code ownerId}. */
    void unregisterOwner(String ownerId);

    int reload();
}
