package kz.kaizerconverter;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * Paper + Folia safe scheduler utility.
 */
public final class Sched {

    private Sched() {}

    public static void global(Plugin plugin, Runnable task) {
        try {
            Bukkit.getGlobalRegionScheduler().execute(plugin, task);
        } catch (Throwable ignored) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    public static void globalLater(Plugin plugin, long delayTicks, Runnable task) {
        long ticks = Math.max(1L, delayTicks);
        try {
            Bukkit.getGlobalRegionScheduler().runDelayed(plugin, t -> task.run(), ticks);
        } catch (Throwable ignored) {
            Bukkit.getScheduler().runTaskLater(plugin, task, ticks);
        }
    }

    public static void async(Plugin plugin, Runnable task) {
        try {
            Bukkit.getAsyncScheduler().runNow(plugin, t -> task.run());
        } catch (Throwable ignored) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
        }
    }
}
