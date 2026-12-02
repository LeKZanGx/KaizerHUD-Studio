package kz.kaizercore;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A player's homes (sethome) from whichever homes plugin the server has: EssentialsX, CMI or HuskHomes (all by
 * reflection, none needed to build or run). Used for the big map's pins and the {home_...} tokens in menus.
 * Teleporting stays the homes plugin's own job: a button runs "player:home &lt;name&gt;".
 * HuskHomes answers later (its API is async): the first call starts the request and later calls get the result.
 */
final class Homes {

    private Homes() {}

    record Home(String name, String world, double x, double y, double z) {}

    private static final long CACHE_MS = 2000L;
    private record Cached(long at, List<Home> homes) {}

    private static final Map<UUID, Cached> CACHE = new ConcurrentHashMap<>();
    private static final Map<UUID, List<Home>> HUSK_CACHE = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> HUSK_ASKED = new ConcurrentHashMap<>();

    // Cached reflection handles (avoids getMethod() scans on every call)
    private static volatile Method essGetUser, essGetHomes, essGetHome;
    private static volatile Method cmiGetInstance, cmiGetPm, cmiGetUser, cmiGetHomes;
    private static volatile Method huskGetInstance, huskAdaptUser, huskGetUserHomes;

    /** which plugin(s) give the homes, or "" */
    static String source() {
        List<String> found = new ArrayList<>();
        if (Bukkit.getPluginManager().isPluginEnabled("Essentials")) found.add("EssentialsX");
        if (Bukkit.getPluginManager().isPluginEnabled("CMI")) found.add("CMI");
        if (Bukkit.getPluginManager().isPluginEnabled("HuskHomes")) found.add("HuskHomes");
        return String.join(", ", found);
    }

    /** the player's homes (cached 2s per player), trying every enabled homes plugin until one returns homes */
    static List<Home> of(Player p) {
        if (p == null) return List.of();
        UUID id = p.getUniqueId();
        long now = System.currentTimeMillis();
        Cached cached = CACHE.get(id);
        if (cached != null && now - cached.at < CACHE_MS) return cached.homes;
        List<Home> list = fetch(p);
        CACHE.put(id, new Cached(now, list));
        return list;
    }

    private static List<Home> fetch(Player p) {
        if (Bukkit.getPluginManager().isPluginEnabled("Essentials")) {
            try {
                List<Home> list = essentials(p);
                if (!list.isEmpty()) return list;
            } catch (Throwable ignored) {
                // try the next homes plugin
            }
        }
        if (Bukkit.getPluginManager().isPluginEnabled("CMI")) {
            try {
                List<Home> list = cmi(p);
                if (!list.isEmpty()) return list;
            } catch (Throwable ignored) {
                // try the next homes plugin
            }
        }
        if (Bukkit.getPluginManager().isPluginEnabled("HuskHomes")) {
            try {
                List<Home> list = husk(p);
                if (!list.isEmpty()) return list;
            } catch (Throwable ignored) {
                // no homes rather than a broken menu
            }
        }
        return List.of();
    }

    private static Home home(String name, Location l) {
        return l == null || l.getWorld() == null ? null : new Home(name, l.getWorld().getName(), l.getX(), l.getY(), l.getZ());
    }

    /** EssentialsX: Essentials#getUser(Player) -> User#getHomes() / getHome(name) */
    private static List<Home> essentials(Player p) throws Exception {
        Object ess = Bukkit.getPluginManager().getPlugin("Essentials");
        if (ess == null) return List.of();
        Method gu = essGetUser;
        if (gu == null || !gu.getDeclaringClass().isInstance(ess)) {
            essGetUser = gu = ess.getClass().getMethod("getUser", Player.class);
        }
        Object user = gu.invoke(ess, p);
        if (user == null) return List.of();
        Method ghs = essGetHomes;
        Method gh = essGetHome;
        if (ghs == null || gh == null || !ghs.getDeclaringClass().isInstance(user)) {
            essGetHomes = ghs = user.getClass().getMethod("getHomes");
            essGetHome = gh = user.getClass().getMethod("getHome", String.class);
        }
        Object raw = ghs.invoke(user);
        if (!(raw instanceof Collection<?> names) || names.isEmpty()) return List.of();
        List<Home> out = new ArrayList<>(names.size());
        for (Object item : names) {
            String n = String.valueOf(item);
            try {
                Home h = home(n, (Location) gh.invoke(user, n));
                if (h != null) out.add(h);
            } catch (Exception ignored) {
                // a home in a world that is not loaded
            }
        }
        return out;
    }

    /** CMI: CMI.getInstance().getPlayerManager().getUser(Player).getHomes() -> name -> CmiHome#getLoc() */
    private static List<Home> cmi(Player p) throws Exception {
        Method gi = cmiGetInstance;
        if (gi == null) {
            Class<?> cmiCls = Class.forName("com.Zrips.CMI.CMI");
            cmiGetInstance = gi = cmiCls.getMethod("getInstance");
        }
        Object cmi = gi.invoke(null);
        if (cmi == null) return List.of();
        Method gpm = cmiGetPm;
        if (gpm == null) cmiGetPm = gpm = cmi.getClass().getMethod("getPlayerManager");
        Object pm = gpm.invoke(cmi);
        if (pm == null) return List.of();
        Method gu = cmiGetUser;
        if (gu == null) cmiGetUser = gu = pm.getClass().getMethod("getUser", Player.class);
        Object user = gu.invoke(pm, p);
        if (user == null) return List.of();
        Method ghs = cmiGetHomes;
        if (ghs == null) cmiGetHomes = ghs = user.getClass().getMethod("getHomes");
        Object homes = ghs.invoke(user);
        List<Home> out = new ArrayList<>();
        if (homes instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                Home h = homeFromObject(String.valueOf(e.getKey()), e.getValue());
                if (h != null) out.add(h);
            }
        }
        return out;
    }

    /** a Home from a Location, CmiHome, or CMILocation (falls back to getWorldName() if getWorld() is null) */
    private static Home homeFromObject(String name, Object o) {
        if (o == null) return null;
        Object locObj = o;
        if (!(o instanceof Location)) {
            for (String m : new String[]{"getLoc", "getLocation", "getBukkitLoc", "getBukkitLocation"}) {
                try {
                    Object r = o.getClass().getMethod(m).invoke(o);
                    if (r != null) { locObj = r; break; }
                } catch (Exception ignored) {
                    // try the next name
                }
            }
        }
        if (locObj instanceof Location l) {
            if (l.getWorld() != null) return new Home(name, l.getWorld().getName(), l.getX(), l.getY(), l.getZ());
            // CMILocation extends Location; its getWorld() can be null until getWorldName() is read
            try {
                Object wn = locObj.getClass().getMethod("getWorldName").invoke(locObj);
                if (wn != null && !String.valueOf(wn).isEmpty()) {
                    return new Home(name, String.valueOf(wn), l.getX(), l.getY(), l.getZ());
                }
            } catch (Exception ignored) {
                // no world name
            }
            return null;
        }
        try {
            Object wn = locObj.getClass().getMethod("getWorldName").invoke(locObj);
            double x = ((Number) locObj.getClass().getMethod("getX").invoke(locObj)).doubleValue();
            double y = ((Number) locObj.getClass().getMethod("getY").invoke(locObj)).doubleValue();
            double z = ((Number) locObj.getClass().getMethod("getZ").invoke(locObj)).doubleValue();
            if (wn != null && !String.valueOf(wn).isEmpty()) return new Home(name, String.valueOf(wn), x, y, z);
        } catch (Exception ignored) {
            // unreadable object
        }
        return null;
    }

    /** HuskHomes: HuskHomesAPI.getInstance().getUserHomes(adaptUser(p)) -> CompletableFuture<List<Home>> (cached) */
    private static List<Home> husk(Player p) throws Exception {
        UUID id = p.getUniqueId();
        long now = System.currentTimeMillis();
        Long asked = HUSK_ASKED.get(id);
        if (asked == null || now - asked > 10_000) {
            HUSK_ASKED.put(id, now);
            Method gi = huskGetInstance, au = huskAdaptUser, gh = huskGetUserHomes;
            if (gi == null || au == null || gh == null) {
                Class<?> apiCls = Class.forName("net.william278.huskhomes.api.HuskHomesAPI");
                huskGetInstance = gi = apiCls.getMethod("getInstance");
                huskAdaptUser = au = apiCls.getMethod("adaptUser", Player.class);
                for (Method m : apiCls.getMethods()) {
                    if (m.getName().equals("getUserHomes") && m.getParameterCount() == 1) { huskGetUserHomes = gh = m; break; }
                }
            }
            Object api = gi.invoke(null);
            Object user = au.invoke(api, p);
            if (gh != null) {
                Object future = gh.invoke(api, user);
                if (future instanceof java.util.concurrent.CompletableFuture<?> f) {
                    f.thenAccept(list -> {
                        List<Home> out = new ArrayList<>();
                        if (list instanceof Collection<?> c) {
                            for (Object h : c) {
                                try {
                                    String name = String.valueOf(h.getClass().getMethod("getName").invoke(h));
                                    Object world = h.getClass().getMethod("getWorld").invoke(h);
                                    String wname = String.valueOf(world.getClass().getMethod("getName").invoke(world));
                                    double x = ((Number) h.getClass().getMethod("getX").invoke(h)).doubleValue();
                                    double y = ((Number) h.getClass().getMethod("getY").invoke(h)).doubleValue();
                                    double z = ((Number) h.getClass().getMethod("getZ").invoke(h)).doubleValue();
                                    out.add(new Home(name, wname, x, y, z));
                                } catch (Exception ignored) {
                                    // skip a home we cannot read
                                }
                            }
                        }
                        HUSK_CACHE.put(id, out);
                    });
                }
            }
        }
        return HUSK_CACHE.getOrDefault(id, List.of());
    }

    static void forget(UUID id) {
        CACHE.remove(id);
        HUSK_CACHE.remove(id);
        HUSK_ASKED.remove(id);
    }

    /**
     * {home_count}, {home_N} (name), {home_N_world}, {home_N_x} / _y / _z (N from 1), {homes_plugin};
     * {world_count}, {world_N} (loaded worlds), {world} = the player's world when not set by the page.
     */
    static String tokens(Player p, String text) {
        if (text == null || text.indexOf('{') < 0 || (!text.contains("{home") && !text.contains("{world"))) return text;
        String out = text;
        if (out.contains("{home")) {
            List<Home> hs = of(p);
            out = out.replace("{home_count}", String.valueOf(hs.size())).replace("{homes_plugin}", source());
            for (int i = hs.size(); i >= 1; i--) {   // longest numbers first ({home_12} before {home_1})
                Home h = hs.get(i - 1);
                String k = "{home_" + i;
                if (!out.contains(k)) continue;
                out = out.replace(k + "_world}", h.world())
                        .replace(k + "_x}", String.valueOf((int) Math.floor(h.x())))
                        .replace(k + "_y}", String.valueOf((int) Math.floor(h.y())))
                        .replace(k + "_z}", String.valueOf((int) Math.floor(h.z())))
                        .replace(k + "}", h.name());
            }
        }
        if (out.contains("{world")) {
            List<org.bukkit.World> ws = Bukkit.getWorlds();
            out = out.replace("{world_count}", String.valueOf(ws.size()));
            for (int i = ws.size(); i >= 1; i--) out = out.replace("{world_" + i + "}", ws.get(i - 1).getName());
            out = out.replace("{world}", p.getWorld().getName());
        }
        return out;
    }
}
