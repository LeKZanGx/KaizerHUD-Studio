package kz.kaizercore;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Java HUD minimap, drawn by BetterHud (HUD Studio's Java HUD export writes the layout). KaizerCore only gives
 * the map as placeholders; BetterHud puts them on the screen with its own shader, so nothing clashes with it.
 * <ul>
 *   <li>{@code %kaizercore_minimap_<n>_<s|c>_<blocks>_<px>_<row>%}: one row of an n x n map (s = square,
 *       c = circle), blocks per cell, px per cell. MiniMessage: each run of one colour is a BetterHud text image
 *       {@code <image:kzm<L>>} (L cells wide, made by the export) followed by {@code <space:-1>} (a glyph moves on
 *       1 px more than it is wide); places nobody has seen yet, and outside the circle, are {@code <space:L*px>}.</li>
 *   <li>{@code %kaizercore_minimap_arrow%}: {@code <image:kza_<a..p>>}, the player turned the way they face.</li>
 *   <li>{@code %kaizercore_minimap_on%}: true / false — the export shows the background and frame only while true.</li>
 * </ul>
 * BetterHud may ask from any thread and every tick: the rows are worked out on the main thread every
 * {@code minimap.java.hud-interval-ticks} for the players it asked about, and the answer is the last result.
 * A player BetterHud asked about in the last few seconds gets no off-hand map (JavaMinimap).
 */
final class JavaHudMap {

    private static final long ASKED_MS = 4000;
    static volatile JavaHudMap current;

    private record Spec(int n, boolean circle, int step, int px) {}

    private static final class View {
        volatile Spec spec;
        volatile String[] rows = new String[0];
        volatile String arrow = "";
        volatile String pins = "";
        volatile boolean on;
        volatile long asked;
    }

    private final KaizerCorePlugin plugin;
    private final HudMap map;
    private final Map<UUID, View> views = new ConcurrentHashMap<>();
    private BukkitTask task;

    JavaHudMap(KaizerCorePlugin plugin, HudMap map) {
        this.plugin = plugin;
        this.map = map;
    }

    void reload() {
        stop();
        current = this;
        if (MapRenderer.folia()) return;
        long every = Math.max(1, plugin.getConfig().getLong("minimap.java.hud-interval-ticks", 4));
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 5L, every);
    }

    void stop() {
        if (task != null) { task.cancel(); task = null; }
        views.clear();
        if (current == this) current = null;
    }

    void forget(UUID id) { views.remove(id); }

    /** BetterHud asked for this player's map lately: it draws the map, so no off-hand map */
    static boolean drawing(Player p) {
        JavaHudMap m = current;
        if (m == null) return false;
        View v = m.views.get(p.getUniqueId());
        return v != null && System.currentTimeMillis() - v.asked < ASKED_MS;
    }

    /** a %kaizercore_...% placeholder (any thread) */
    String request(Player p, String params) {
        if (p == null) return "";
        String s = params.toLowerCase(java.util.Locale.ROOT);
        if (!s.startsWith("minimap")) return null;
        View v = views.computeIfAbsent(p.getUniqueId(), k -> new View());
        v.asked = System.currentTimeMillis();
        if (s.equals("minimap_on")) return v.on ? "true" : "false";
        if (s.equals("minimap_arrow")) return v.arrow;
        if (s.equals("minimap_pins")) return v.pins;
        String[] a = s.split("_");
        // minimap _ n _ shape _ blocks _ px _ row
        if (a.length != 6) return "";
        try {
            int n = Integer.parseInt(a[1]), step = Integer.parseInt(a[3]), px = Integer.parseInt(a[4]), row = Integer.parseInt(a[5]);
            n = Math.max(16, Math.min(64, n));
            Spec spec = new Spec(n, "c".equals(a[2]), Math.max(1, Math.min(16, step)), Math.max(1, Math.min(8, px)));
            if (!spec.equals(v.spec)) v.spec = spec;
            String[] rows = v.rows;
            return row >= 0 && row < rows.length ? rows[row] : "";
        } catch (NumberFormatException e) {
            return "";
        }
    }

    /** null when this Java player should see the HUD map */
    String whyNot(Player p) {
        if (!map.running()) return "the minimap is off on this server (minimap.enabled)";
        if (plugin.isBedrock(p)) return "Bedrock players get the Bedrock HUD minimap";
        if (!p.isOnline() || p.isDead()) return "dead";
        if (!p.hasPermission("kaizerui.minimap")) return "no permission kaizerui.minimap";
        if (p.getGameMode() == GameMode.SPECTATOR) return "spectator mode";
        String w = map.whyNotWorld(p.getWorld());
        if (w != null) return w;
        return map.isOn(p) ? null : "turned off with /kcore minimap off";
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, View> en : views.entrySet()) {
            View v = en.getValue();
            Player p = Bukkit.getPlayer(en.getKey());
            if (p == null) { views.remove(en.getKey()); continue; }
            if (now - v.asked > ASKED_MS) continue;   // BetterHud stopped asking (no HUD, or it is hidden)
            boolean on = whyNot(p) == null;
            v.on = on;
            Spec spec = v.spec;
            if (!on || spec == null) {
                v.rows = new String[0];
                v.arrow = "";
                v.pins = "";
                continue;
            }
            draw(p, v, spec);
        }
    }

    private void draw(Player p, View v, Spec s) {
        Location loc = p.getLocation();
        World w = p.getWorld();
        int band = map.band(w, loc.getY());
        String data = map.dataAt(w, loc.getX(), loc.getZ(), s.step(), s.n(), loc.getYaw(), band);
        int n = s.n(), cols = n + 1;
        double h = n / 2.0;
        String[] rows = new String[n];
        int[] line = new int[n];
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                int rgb = -1;
                double dx = c + 0.5 - h, dy = r + 0.5 - h;
                if (!s.circle() || dx * dx + dy * dy <= h * h) {
                    int at = HudMap.HEAD_LEN + 2 * (r * cols + c);
                    if (data.length() >= at + 2) {
                        char a = data.charAt(at), b = data.charAt(at + 1);
                        if (a >= 'a' && a <= 'z' && b >= 'a' && b <= 'z' && !(a == 'a' && b == 'a')) {
                            rgb = MapRenderer.paletteRgb((a - 'a') * 26 + (b - 'a'));
                        }
                    }
                }
                line[c] = rgb;
            }
            rows[r] = row(line, s.px());
        }
        v.rows = rows;
        v.arrow = "<image:kza_" + HudMap.direction(loc.getYaw()) + ">";
        // home pins inside the frame: kzpin_<row> pictures (each made for its row by the export), moved along the
        // line with spaces; the pin's tip on the cell's middle
        StringBuilder pins = new StringBuilder();
        int ps = pinPx(s.px()), cursor = 0;
        for (int[] c : map.pinCells(p, w, loc.getX(), loc.getZ(), s.step(), n, 5, s.circle())) {
            if (c[0] >= n || c[1] >= n) continue;
            int x = c[0] * s.px() + s.px() / 2 - ps / 2;
            if (x != cursor) pins.append("<space:").append(x - cursor).append('>');
            pins.append("<image:kzpin_").append(c[1]).append("><space:-1>");
            cursor = x + ps;
        }
        v.pins = pins.toString();
    }

    /** the pin picture's size for px per cell (same as the Java HUD export: about 2.8 cells, at least 9 px) */
    static int pinPx(int px) { return (int) Math.max(9, Math.round(2.8 * px)); }

    /** one row as MiniMessage: runs of one colour as wide images, empty places as spaces */
    static String row(int[] line, int px) {
        StringBuilder sb = new StringBuilder(line.length * 12);
        int i = 0;
        while (i < line.length) {
            int c = line[i], j = i + 1;
            while (j < line.length && line[j] == c) j++;
            int len = j - i;
            if (c < 0) {
                sb.append("<space:").append(len * px).append('>');
            } else {
                sb.append("<color:#").append(String.format("%06x", c & 0xFFFFFF)).append("><image:kzm").append(len)
                  .append("></color><space:-1>");
            }
            i = j;
        }
        return sb.toString();
    }
}
