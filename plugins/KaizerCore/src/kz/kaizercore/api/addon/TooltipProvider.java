package kz.kaizercore.api.addon;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * Resolves dynamic {@code <prefix>:<arg>} button tooltips into rich Adventure {@link Component}s
 * (multi-line &amp; RGB hex on Java; cleanly flattened for Bedrock Dynamic HUD).
 */
@FunctionalInterface
public interface TooltipProvider {
    Component resolve(Player player, String arg);
}
