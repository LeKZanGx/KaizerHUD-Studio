package kz.kaizercore;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** %kaizercore_minimap_...% for BetterHud's Java HUD map (JavaHudMap). Only loaded when PlaceholderAPI is there. */
final class MapExpansion extends PlaceholderExpansion {

    static Object add() {
        MapExpansion ex = new MapExpansion();
        return ex.register() ? ex : null;
    }

    static void remove(Object ex) {
        if (ex instanceof MapExpansion m) m.unregister();
    }

    @Override
    public @NotNull String getIdentifier() { return "kaizercore"; }

    @Override
    public @NotNull String getAuthor() { return "KaizerMC"; }

    @Override
    public @NotNull String getVersion() { return "1.0"; }

    @Override
    public boolean persist() { return true; }

    @Override
    public @Nullable String onPlaceholderRequest(Player p, @NotNull String params) {
        JavaHudMap m = JavaHudMap.current;
        return m == null ? "" : m.request(p, params);
    }
}
