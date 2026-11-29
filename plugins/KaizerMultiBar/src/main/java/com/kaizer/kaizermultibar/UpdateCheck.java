package com.kaizer.kaizermultibar;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tells the console (and players with kaizermultibar.update) when GitHub Releases has a newer KaizerMultiBar jar.
 * One request at start-up to api.github.com, no data about the server is sent. Off with {@code update-check: false}.
 */
final class UpdateCheck implements Listener {

    private static final String RELEASES = "https://api.github.com/repos/tomzangsad/KaizerHUD-Studio/releases/latest";

    private final JavaPlugin plugin;
    private volatile String latest;
    private volatile String url;

    private UpdateCheck(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    static void start(JavaPlugin plugin) {
        if (!plugin.getConfig().getBoolean("update-check", true)) return;
        UpdateCheck uc = new UpdateCheck(plugin);
        Bukkit.getAsyncScheduler().runNow(plugin, task -> uc.check());
    }

    private void check() {
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
            HttpRequest req = HttpRequest.newBuilder(URI.create(RELEASES))
                    .timeout(Duration.ofSeconds(10))
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", plugin.getName() + "/" + plugin.getPluginMeta().getVersion())
                    .GET().build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) return;
            JsonObject rel = JsonParser.parseString(res.body()).getAsJsonObject();
            JsonArray assets = rel.has("assets") ? rel.getAsJsonArray("assets") : new JsonArray();
            Pattern jar = Pattern.compile("^" + Pattern.quote(plugin.getName()) + "-(\\d+(?:\\.\\d+)*)\\.jar$");
            String found = null;
            for (JsonElement a : assets) {
                Matcher m = jar.matcher(a.getAsJsonObject().get("name").getAsString());
                if (m.matches()) { found = m.group(1); break; }
            }
            String mine = plugin.getPluginMeta().getVersion();
            if (found == null || compare(found, mine) <= 0) return;
            latest = found;
            url = rel.has("html_url") ? rel.get("html_url").getAsString() : "https://github.com/tomzangsad/KaizerHUD-Studio/releases/latest";
            plugin.getLogger().warning(plugin.getName() + " " + found + " is out (you have " + mine + "): " + url);
            Bukkit.getGlobalRegionScheduler().execute(plugin, () -> Bukkit.getPluginManager().registerEvents(this, plugin));
        } catch (Exception e) {
            // offline or rate-limited: try again at the next start
        }
    }

    /** 1.2.10 > 1.2.9 */
    static int compare(String a, String b) {
        String[] x = a.split("\\."), y = b.replaceAll("[^0-9.].*$", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length && !x[i].isEmpty() ? Integer.parseInt(x[i]) : 0;
            int q = i < y.length && !y[i].isEmpty() ? Integer.parseInt(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (latest == null || !e.getPlayer().hasPermission("kaizermultibar.update")) return;
        e.getPlayer().sendMessage(Component.text("[" + plugin.getName() + "] " + latest + " is out (you have " + plugin.getPluginMeta().getVersion() + ") — ", NamedTextColor.GOLD)
                .append(Component.text("download", NamedTextColor.AQUA).clickEvent(ClickEvent.openUrl(url))));
    }
}
