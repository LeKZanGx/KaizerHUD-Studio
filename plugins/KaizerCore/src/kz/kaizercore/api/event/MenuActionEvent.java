package kz.kaizercore.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * Fired when a button executes a {@code sk:<name>} or {@code sk:<name>:<arg>} action
 * (consumed by Skript {@code on kaizer action} or any Bukkit listener).
 */
public final class MenuActionEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final String menuId;
    private final String elementId;
    private final String actionName;
    private final String arg;
    private final boolean bedrock;

    public MenuActionEvent(Player player, String menuId, String elementId,
                           String actionName, String arg, boolean bedrock) {
        this.player = player;
        this.menuId = menuId == null ? "" : menuId;
        this.elementId = elementId == null ? "" : elementId;
        this.actionName = actionName == null ? "" : actionName;
        this.arg = arg == null ? "" : arg;
        this.bedrock = bedrock;
    }

    public Player getPlayer() { return player; }

    public String getMenuId() { return menuId; }

    public String getElementId() { return elementId; }

    /** Action name after {@code sk:} (before any second colon). */
    public String getActionName() { return actionName; }

    /** Optional argument after {@code sk:<name>:}, or empty string. */
    public String getArg() { return arg; }

    public boolean isBedrock() { return bedrock; }

    @Override
    public HandlerList getHandlers() { return HANDLERS; }

    public static HandlerList getHandlerList() { return HANDLERS; }
}
