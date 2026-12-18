package kz.kaizercore.api.addon;

/**
 * Handles custom GUI Studio button actions matching {@code <prefix>:<arg>}.
 */
@FunctionalInterface
public interface ActionHandler {
    ActionResult handle(ActionContext ctx);
}
