package kz.kaizercore.api.addon;

/**
 * Return value from an addon {@link ActionHandler} telling KaizerCore what to do with the open menu.
 */
public enum ActionResult {
    /** Keep the current menu open (and refresh its visuals if needed). */
    STAY,
    /** Close the current menu cleanly. */
    CLOSE,
    /** The handler already opened another menu or input prompt; do not re-send the previous menu. */
    SWITCHED
}
