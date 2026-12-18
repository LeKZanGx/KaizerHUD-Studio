package kz.kaizercore.api.addon;

import kz.kaizercore.api.KaizerCore;
import org.bukkit.entity.Player;

/**
 * Context passed to an addon's {@link ActionHandler} when a player triggers {@code <prefix>:<arg>}.
 */
public final class ActionContext {
    private final KaizerCore api;
    private final Player player;
    private final String menuId;
    private final String elementId;
    private final String prefix;
    private final String arg;
    private final String sub;
    private final String rest;
    private final boolean bedrock;

    public ActionContext(KaizerCore api, Player player, String menuId, String elementId,
                         String prefix, String arg, boolean bedrock) {
        this.api = api;
        this.player = player;
        this.menuId = menuId == null ? "" : menuId;
        this.elementId = elementId == null ? "" : elementId;
        this.prefix = prefix == null ? "" : prefix;
        String clean = arg == null ? "" : arg.trim();
        this.arg = clean;
        int col = clean.indexOf(':');
        this.sub = (col < 0 ? clean : clean.substring(0, col)).trim();
        this.rest = (col < 0 ? "" : clean.substring(col + 1)).trim();
        this.bedrock = bedrock;
    }

    public KaizerCore api() { return api; }

    public Player player() { return player; }

    public String menuId() { return menuId; }

    public String elementId() { return elementId; }

    /** Action prefix (before the first colon, e.g. {@code daily}). */
    public String prefix() { return prefix; }

    /** Full argument string after {@code prefix:} (placeholders already resolved). */
    public String arg() { return arg; }

    /** Sub-command before the next colon (e.g. {@code claim} for {@code daily:claim:3}). */
    public String sub() { return sub; }

    /** Remainder after the sub-command colon (e.g. {@code 3} for {@code daily:claim:3}). */
    public String rest() { return rest; }

    public boolean isBedrock() { return bedrock; }

    /** Convenience: immediately refresh the player's open menu on Java or Bedrock. */
    public void refresh() { api.refresh(player); }

    /** Convenience: switch the player to another menu ID. */
    public boolean open(String targetMenuId) { return api.open(player, targetMenuId); }

    /** Convenience: close the player's open menu. */
    public void close() { api.close(player); }
}
