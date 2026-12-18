package kz.kaizercore.api.addon;

import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Resolves dynamic {@code <prefix>:<arg>} item elements into live {@link ItemStack}s
 * rendered automatically on both Java (18x18/38x38 custom 2D/3D + vanilla 3D icons) and Bedrock.
 */
@FunctionalInterface
public interface ItemProvider {
    ItemStack resolve(Player player, String arg);
}
