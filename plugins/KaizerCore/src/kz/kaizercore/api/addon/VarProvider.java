package kz.kaizercore.api.addon;

import org.bukkit.entity.Player;

/**
 * Resolves live {@code {prefix_*}} variables in menu text, button labels, and visibility conditions.
 * Return {@code null} to fall back to session variables / defaults.
 */
@FunctionalInterface
public interface VarProvider {
    String resolve(Player player, String key);
}
