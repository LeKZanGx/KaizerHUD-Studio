package com.example.daily;

import kz.kaizercore.api.addon.ActionContext;
import kz.kaizercore.api.addon.ActionResult;
import kz.kaizercore.api.addon.KaizerAddon;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Example KaizerCore Addon — drop the compiled JAR into {@code plugins/KaizerCore/addons/}.
 * <p>
 * In GUI Studio you can use:
 * <ul>
 *   <li>Button actions: {@code daily:claim:1} .. {@code daily:claim:7}, {@code daily:note}</li>
 *   <li>Text placeholders: {@code {daily_streak}}, {@code {daily_status_1}}, {@code {daily_note}}</li>
 *   <li>Item elements: {@code daily:1} .. {@code daily:7}</li>
 *   <li>Button tooltips: {@code daily:1} .. {@code daily:7}</li>
 * </ul>
 */
public final class DailyRewardsAddon extends KaizerAddon {

    private static final Material[] REWARD_ICONS = {
            Material.COAL, Material.IRON_INGOT, Material.GOLD_INGOT,
            Material.EMERALD, Material.DIAMOND, Material.AMETHYST_SHARD, Material.NETHERITE_INGOT
    };

    private static final int[] REWARD_AMOUNTS = { 8, 8, 6, 4, 3, 4, 1 };

    private final Map<UUID, Integer> streaks = new ConcurrentHashMap<>();
    private final Map<UUID, String> lastClaimDate = new ConcurrentHashMap<>();
    private final Map<UUID, String> playerNotes = new ConcurrentHashMap<>();
    private File storageFile;

    @Override
    public void onEnable() {
        storageFile = dataFolder().resolve("claims.yml").toFile();
        loadData();

        // 1. Custom button actions: daily:claim:<day> and daily:note
        registerAction("daily", this::handleAction);

        // 2. Live variables: {daily_streak}, {daily_status_1..7}, {daily_claimed_today}, {daily_note}
        registerVarProvider("daily_", this::resolveVar);

        // 3. Dynamic item elements (works on both Java & Bedrock): daily:1 .. daily:7
        registerItemProvider("daily", this::resolveItem);

        // 4. Rich tooltips (Java Adventure Component & Bedrock auto-converted): daily:1 .. daily:7
        registerTooltipProvider("daily", this::resolveTooltip);

        logger().info("DailyRewardsAddon ready! Use daily:claim:<1-7>, {daily_streak}, and item daily:<1-7> in GUI Studio.");
    }

    @Override
    public void onReload() {
        loadData();
    }

    @Override
    public void onDisable() {
        saveData();
        streaks.clear();
        lastClaimDate.clear();
        playerNotes.clear();
    }

    private ActionResult handleAction(ActionContext ctx) {
        Player p = ctx.player();
        String sub = ctx.sub();

        if ("claim".equalsIgnoreCase(sub)) {
            int day = parseDay(ctx.rest());
            if (day < 1 || day > 7) return ActionResult.STAY;
            int nextDay = nextClaimableDay(p.getUniqueId());
            if (hasClaimedToday(p.getUniqueId())) {
                p.sendMessage(Component.text("You already claimed today's reward! Come back tomorrow.", NamedTextColor.YELLOW));
                p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
                return ActionResult.STAY;
            }
            if (day != nextDay) {
                p.sendMessage(Component.text("Claim Day " + nextDay + " first!", NamedTextColor.RED));
                p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.8f, 1.0f);
                return ActionResult.STAY;
            }

            ItemStack reward = new ItemStack(REWARD_ICONS[day - 1], REWARD_AMOUNTS[day - 1]);
            p.getInventory().addItem(reward);
            streaks.put(p.getUniqueId(), day);
            lastClaimDate.put(p.getUniqueId(), LocalDate.now().toString());
            saveDataAsync();

            p.sendMessage(Component.text("Claimed Day " + day + " reward: " + REWARD_AMOUNTS[day - 1]
                    + "x " + REWARD_ICONS[day - 1].name().toLowerCase().replace('_', ' ') + "!", NamedTextColor.GREEN));
            p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.2f);
            ctx.refresh();
            return ActionResult.STAY;
        }

        if ("note".equalsIgnoreCase(sub)) {
            String cur = playerNotes.getOrDefault(p.getUniqueId(), "");
            api().openInput(p, "&bSet Daily Note", cur, value -> {
                playerNotes.put(p.getUniqueId(), value.trim());
                saveDataAsync();
                ctx.refresh();
            });
            return ActionResult.SWITCHED;
        }

        return ActionResult.STAY;
    }

    private String resolveVar(Player p, String key) {
        UUID id = p.getUniqueId();
        if ("daily_streak".equals(key)) {
            return String.valueOf(streaks.getOrDefault(id, 0));
        }
        if ("daily_claimed_today".equals(key)) {
            return hasClaimedToday(id) ? "&aClaimed" : "&eReady";
        }
        if ("daily_note".equals(key)) {
            String note = playerNotes.getOrDefault(id, "");
            return note.isEmpty() ? "&7(none)" : note;
        }
        if (key.startsWith("daily_status_")) {
            int day = parseDay(key.substring("daily_status_".length()));
            if (day < 1 || day > 7) return "";
            int streak = streaks.getOrDefault(id, 0);
            if (day <= streak) return "&aCLAIMED";
            if (day == nextClaimableDay(id) && !hasClaimedToday(id)) return "&eCLAIM!";
            return "&7LOCKED";
        }
        return null;
    }

    private ItemStack resolveItem(Player p, String arg) {
        int day = parseDay(arg);
        if (day < 1 || day > 7) return null;
        int streak = streaks.getOrDefault(p.getUniqueId(), 0);
        if (day <= streak) {
            return new ItemStack(Material.LIME_STAINED_GLASS_PANE, 1);
        }
        return new ItemStack(REWARD_ICONS[day - 1], REWARD_AMOUNTS[day - 1]);
    }

    private Component resolveTooltip(Player p, String arg) {
        int day = parseDay(arg);
        if (day < 1 || day > 7) return null;
        int streak = streaks.getOrDefault(p.getUniqueId(), 0);
        boolean claimed = day <= streak;
        boolean ready = day == nextClaimableDay(p.getUniqueId()) && !hasClaimedToday(p.getUniqueId());

        Component status = claimed
                ? Component.text("Already claimed", NamedTextColor.GREEN)
                : ready
                ? Component.text("Click to claim now!", NamedTextColor.YELLOW)
                : Component.text("Locked (reach Day " + day + ")", NamedTextColor.GRAY);

        return Component.text("Day " + day + " Reward", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text(REWARD_AMOUNTS[day - 1] + "x " + REWARD_ICONS[day - 1].name().toLowerCase().replace('_', ' '), NamedTextColor.AQUA))
                .append(Component.newline())
                .append(status);
    }

    private boolean hasClaimedToday(UUID id) {
        return LocalDate.now().toString().equals(lastClaimDate.get(id));
    }

    private int nextClaimableDay(UUID id) {
        int cur = streaks.getOrDefault(id, 0);
        return (cur >= 7) ? 1 : (cur + 1);
    }

    private static int parseDay(String s) {
        try { return Integer.parseInt(s == null ? "" : s.trim()); }
        catch (NumberFormatException e) { return -1; }
    }

    private void loadData() {
        streaks.clear();
        lastClaimDate.clear();
        playerNotes.clear();
        if (storageFile == null || !storageFile.isFile()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(storageFile);
        for (String key : y.getKeys(false)) {
            try {
                UUID id = UUID.fromString(key);
                streaks.put(id, y.getInt(key + ".streak", 0));
                String date = y.getString(key + ".date", "");
                if (!date.isEmpty()) lastClaimDate.put(id, date);
                String note = y.getString(key + ".note", "");
                if (!note.isEmpty()) playerNotes.put(id, note);
            } catch (IllegalArgumentException ignored) {}
        }
    }

    private void saveDataAsync() {
        api().runAsync(this::saveData);
    }

    private synchronized void saveData() {
        if (storageFile == null) return;
        YamlConfiguration y = new YamlConfiguration();
        for (UUID id : streaks.keySet()) {
            String k = id.toString();
            y.set(k + ".streak", streaks.getOrDefault(id, 0));
            String date = lastClaimDate.get(id);
            if (date != null) y.set(k + ".date", date);
            String note = playerNotes.get(id);
            if (note != null) y.set(k + ".note", note);
        }
        try {
            y.save(storageFile);
        } catch (IOException e) {
            logger().warning("Could not save claims.yml: " + e.getMessage());
        }
    }
}
