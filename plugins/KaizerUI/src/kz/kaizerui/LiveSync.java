package kz.kaizerui;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * KaizerLive Sync: KaizerHUD Studio pushes menu YAML straight to the server, and open menus update in place.
 *
 * <ul>
 *   <li>A small HTTP server (JDK built-in, off by default: {@code live-sync.enabled}).</li>
 *   <li>Pairing: {@code /kui link} shows a 6-digit code for 5 minutes; Studio trades it for a key + secret
 *       (stored in {@code live-sync.yml}; {@code /kui unlink} removes them).</li>
 *   <li>Every other request is signed: {@code X-KUI-Sig = HMAC-SHA256(secret, method \n path \n time \n body)},
 *       so the secret never travels again and a captured request cannot be replayed.</li>
 *   <li>Only {@code menus/<id>.yml} and {@code studio.yml} can be written (old ones kept as {@code .bak}).</li>
 *   <li>Optional folder watch ({@code live-sync.watch-folder}): files uploaded by SFTP / a panel's file manager
 *       are reloaded the same way, for hosts that cannot open another port.</li>
 * </ul>
 */
final class LiveSync {

    private static final Pattern MENU_ID = Pattern.compile("[a-z0-9_]{1,32}");
    private static final int MAX_BODY = 8 * 1024 * 1024;
    private static final long CODE_LIFETIME_MS = 5 * 60_000L;
    private static final long CLOCK_SKEW_MS = 120_000L;
    private static final int MAX_CODE_TRIES = 5;

    private final KaizerUIPlugin plugin;
    private final Gson gson = new Gson();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, String> secrets = new ConcurrentHashMap<>();      // key id -> secret (hex)
    private final Map<String, Long> seenSignatures = new ConcurrentHashMap<>(); // replay guard
    private HttpServer server;
    private ExecutorService pool;
    private Thread watcher;
    private volatile boolean running;
    private volatile String pairCode;
    private volatile long pairCodeUntil;
    private volatile int pairCodeTries;
    /** Folder-watch events before this time come from our own writes */
    private volatile long ownWriteUntil;
    private String bind = "127.0.0.1";
    private int port = 28420;
    /** What Studio should connect to (config public-address), for the /kui link message */
    private String publicAddress = "";

    LiveSync(KaizerUIPlugin plugin) { this.plugin = plugin; }

    /* ───────────── lifecycle ───────────── */

    /** (Re)starts from config.yml; safe to call on every reload. */
    void start() {
        stop();
        ConfigurationSection c = plugin.getConfig().getConfigurationSection("live-sync");
        boolean enabled = c != null && c.getBoolean("enabled", false);
        boolean watch = c != null && c.getBoolean("watch-folder", false);
        bind = c == null ? "127.0.0.1" : c.getString("bind", "127.0.0.1").trim();
        port = c == null ? 28420 : c.getInt("port", 28420);
        publicAddress = c == null ? "" : c.getString("public-address", "").trim();
        if (bind.isEmpty()) bind = "127.0.0.1";
        if (!isIpLiteral(bind) && !"localhost".equalsIgnoreCase(bind)) {
            // a domain is where Studio connects TO; the server listens on one of its own network cards
            plugin.getLogger().warning("live-sync.bind is \"" + bind + "\": bind must be an IP of this machine (127.0.0.1 = this PC only, 0.0.0.0 = every network). "
                    + "Using 0.0.0.0 — put \"" + bind + "\" in live-sync.public-address instead.");
            if (publicAddress.isEmpty()) publicAddress = bind;
            bind = "0.0.0.0";
        }
        loadKeys();
        running = true;
        if (enabled) {
            try {
                server = HttpServer.create(new InetSocketAddress(bind, port), 0);
                server.createContext("/api/", this::handle);
                pool = Executors.newFixedThreadPool(2, r -> {
                    Thread t = new Thread(r, "KaizerUI-LiveSync");
                    t.setDaemon(true);
                    return t;
                });
                server.setExecutor(pool);
                server.start();
                plugin.getLogger().info("Live Sync listening on " + bind + ":" + port + " — Studio connects to " + address() + " (" + secrets.size() + " linked Studio"
                        + (secrets.size() == 1 ? "" : "s") + "). Link KaizerHUD Studio with /kui link.");
                if (!"127.0.0.1".equals(bind) && !"localhost".equalsIgnoreCase(bind)) {
                    plugin.getLogger().info("Live Sync is reachable from other machines: requests are signed, but not encrypted (use an SSH tunnel or a reverse proxy for HTTPS if you need that).");
                }
            } catch (IOException e) {
                server = null;
                String why = String.valueOf(e.getMessage());
                String hint = why.contains("in use") ? " Another program (or a second server) already uses this port: pick another live-sync.port."
                        : why.contains("assign") ? " This machine has no network card with that IP: use 0.0.0.0 (or 127.0.0.1) for live-sync.bind." : "";
                plugin.getLogger().warning("Live Sync could not listen on " + bind + ":" + port + " — " + why + "." + hint);
            }
        }
        if (watch) startWatcher();
    }

    void stop() {
        running = false;
        if (server != null) { server.stop(0); server = null; }
        if (pool != null) { pool.shutdownNow(); pool = null; }
        if (watcher != null) { watcher.interrupt(); watcher = null; }
    }

    boolean listening() { return server != null; }

    /** The address Studio should enter (public-address, or this machine's own when it only listens locally) */
    String address() {
        if (!publicAddress.isEmpty()) return publicAddress.contains(":") ? publicAddress : publicAddress + ":" + port;
        return ("0.0.0.0".equals(bind) || "::".equals(bind) ? "<server IP>" : bind) + ":" + port;
    }

    String listenAddress() { return bind + ":" + port; }

    static boolean isIpLiteral(String s) {
        return s.matches("\\d{1,3}(\\.\\d{1,3}){3}") || s.contains(":");
    }

    int linkedCount() { return secrets.size(); }

    /* ───────────── pairing (/kui link, /kui unlink) ───────────── */

    /** A new 6-digit code, valid for 5 minutes and a few tries */
    String newPairCode() {
        pairCode = String.format("%06d", random.nextInt(1_000_000));
        pairCodeUntil = System.currentTimeMillis() + CODE_LIFETIME_MS;
        pairCodeTries = 0;
        return pairCode;
    }

    /** Forgets every linked Studio; returns how many there were */
    int unlinkAll() {
        int n = secrets.size();
        secrets.clear();
        saveKeys();
        return n;
    }

    private File keysFile() { return new File(plugin.getDataFolder(), "live-sync.yml"); }

    private void loadKeys() {
        secrets.clear();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(keysFile());
        ConfigurationSection keys = y.getConfigurationSection("keys");
        if (keys == null) return;
        for (String id : keys.getKeys(false)) {
            String s = keys.getString(id + ".secret", "");
            if (s.length() == 64) secrets.put(id, s);
        }
    }

    private synchronized void saveKeys() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(keysFile());
        y.set("keys", null);
        y.options().setHeader(List.of("KaizerUI Live Sync: Studios linked with /kui link. Keep this file private.",
                "/kui unlink removes them all."));
        for (Map.Entry<String, String> e : secrets.entrySet()) y.set("keys." + e.getKey() + ".secret", e.getValue());
        try { y.save(keysFile()); } catch (IOException e) { plugin.getLogger().warning("Could not save live-sync.yml: " + e.getMessage()); }
    }

    /* ───────────── HTTP ───────────── */

    private void handle(HttpExchange ex) {
        try {
            if ("OPTIONS".equals(ex.getRequestMethod())) { send(ex, 204, null); return; }
            String path = ex.getRequestURI().getPath();
            byte[] raw = readBody(ex);
            if (raw == null) { error(ex, 413, "too_large", "Request is too large"); return; }
            String body = new String(raw, StandardCharsets.UTF_8);
            if (path.equals("/api/pair") && "POST".equals(ex.getRequestMethod())) { pair(ex, body); return; }
            if (!verify(ex, path, body)) { error(ex, 401, "unauthorized", "Not linked or the signature is wrong — link again with /kui link"); return; }
            switch (ex.getRequestMethod() + " " + path) {
                case "GET /api/status" -> status(ex);
                case "POST /api/sync/menus" -> syncMenus(ex, body);
                case "POST /api/open" -> open(ex, body);
                default -> error(ex, 404, "not_found", "Unknown request " + path);
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("Live Sync request failed: " + t);
            try { error(ex, 500, "server_error", String.valueOf(t.getMessage())); } catch (IOException ignored) { /* client gone */ }
        } finally {
            ex.close();
        }
    }

    private void pair(HttpExchange ex, String body) throws IOException {
        JsonObject in = parse(body);
        String code = in == null || !in.has("code") ? "" : in.get("code").getAsString().trim();
        String expected = pairCode;
        if (expected == null || System.currentTimeMillis() > pairCodeUntil) { error(ex, 403, "no_code", "No pairing code is active — type /kui link in game or the console"); return; }
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), code.getBytes(StandardCharsets.UTF_8))) {
            if (++pairCodeTries >= MAX_CODE_TRIES) pairCode = null;
            error(ex, 403, "bad_code", "Wrong pairing code");
            return;
        }
        pairCode = null;
        byte[] sec = new byte[32];
        random.nextBytes(sec);
        byte[] idBytes = new byte[4];
        random.nextBytes(idBytes);
        String id = HexFormat.of().formatHex(idBytes);
        String secret = HexFormat.of().formatHex(sec);
        secrets.put(id, secret);
        saveKeys();
        plugin.getLogger().info("Live Sync: KaizerHUD Studio linked (key " + id + ").");
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("key", id);
        out.addProperty("secret", secret);
        out.addProperty("server", Bukkit.getName() + " " + Bukkit.getMinecraftVersion());
        out.addProperty("plugin", plugin.getPluginMeta().getVersion());
        send(ex, 200, out);
    }

    /** HMAC check + 2 minute clock window + each signature only once */
    private boolean verify(HttpExchange ex, String path, String body) {
        String key = ex.getRequestHeaders().getFirst("X-KUI-Key");
        String time = ex.getRequestHeaders().getFirst("X-KUI-Time");
        String sig = ex.getRequestHeaders().getFirst("X-KUI-Sig");
        if (key == null || time == null || sig == null) return false;
        String secret = secrets.get(key);
        if (secret == null) return false;
        long t;
        try { t = Long.parseLong(time); } catch (NumberFormatException e) { return false; }
        long now = System.currentTimeMillis();
        if (Math.abs(now - t) > CLOCK_SKEW_MS) return false;
        String canon = ex.getRequestMethod() + "\n" + path + "\n" + time + "\n" + body;
        byte[] want = hmac(secret, canon);
        byte[] got;
        try { got = HexFormat.of().parseHex(sig.trim().toLowerCase(java.util.Locale.ROOT)); } catch (IllegalArgumentException e) { return false; }
        if (!MessageDigest.isEqual(want, got)) return false;
        seenSignatures.values().removeIf(exp -> exp < now);
        return seenSignatures.putIfAbsent(sig, now + CLOCK_SKEW_MS * 2) == null;
    }

    static byte[] hmac(String secretHex, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(HexFormat.of().parseHex(secretHex), "HmacSHA256"));
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void status(HttpExchange ex) throws IOException {
        JsonObject out = onMain(() -> {
            JsonObject o = new JsonObject();
            o.addProperty("ok", true);
            o.addProperty("server", Bukkit.getName() + " " + Bukkit.getMinecraftVersion());
            o.addProperty("plugin", plugin.getPluginMeta().getVersion());
            o.addProperty("signature", plugin.studio() == null ? "" : plugin.studio().packSignature);
            JsonArray menus = new JsonArray();
            for (MenuDef m : plugin.menus()) menus.add(m.id);
            o.add("menus", menus);
            JsonArray players = new JsonArray();
            for (Player p : Bukkit.getOnlinePlayers()) {
                JsonObject pj = new JsonObject();
                pj.addProperty("name", p.getName());
                pj.addProperty("bedrock", plugin.isBedrock(p));
                players.add(pj);
            }
            o.add("players", players);
            return o;
        });
        send(ex, 200, out);
    }

    /**
     * {menus: [{id, yml}], studio: yml, signature}: writes the files, reloads, and refreshes open menus.
     * Refused (409 pack_changed) when the pictures differ from the pack players have: export the pack first.
     */
    private void syncMenus(HttpExchange ex, String body) throws IOException {
        JsonObject in = parse(body);
        if (in == null || !in.has("menus") || !in.get("menus").isJsonArray()) { error(ex, 400, "bad_request", "menus is missing"); return; }
        String sig = in.has("signature") ? in.get("signature").getAsString() : "";
        String installed = plugin.studio() == null ? "" : plugin.studio().packSignature;
        boolean force = in.has("force") && in.get("force").getAsBoolean();
        if (!force && (installed.isEmpty() || !installed.equals(sig))) {
            error(ex, 409, "pack_changed", installed.isEmpty()
                    ? "The server's menus come from an export without a pack signature: export once (menus + pack), then Live Sync works"
                    : "Pictures changed since the last export: export again so players get the new pack");
            return;
        }
        Map<String, String> files = new LinkedHashMap<>();
        for (JsonElement el : in.getAsJsonArray("menus")) {
            if (!el.isJsonObject()) continue;
            JsonObject mo = el.getAsJsonObject();
            String id = mo.has("id") ? mo.get("id").getAsString() : "";
            String yml = mo.has("yml") ? mo.get("yml").getAsString() : "";
            if (!MENU_ID.matcher(id).matches() || yml.isBlank()) { error(ex, 400, "bad_menu", "Bad menu id \"" + id + "\""); return; }
            files.put("menus/" + id + ".yml", yml);
        }
        String studio = in.has("studio") && !in.get("studio").isJsonNull() ? in.get("studio").getAsString() : null;
        if (studio != null && !studio.isBlank()) files.put("studio.yml", studio);
        int changed = write(files);
        Refresh r = onMain(() -> applyReload(files.containsKey("studio.yml") && changedStudio));
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("written", changed);
        out.addProperty("menus", r.menus);
        out.addProperty("refreshed", r.refreshed);
        send(ex, 200, out);
    }

    private void open(HttpExchange ex, String body) throws IOException {
        JsonObject in = parse(body);
        String menuId = in != null && in.has("menu") ? in.get("menu").getAsString() : "";
        String name = in != null && in.has("player") ? in.get("player").getAsString() : "";
        MenuDef m = plugin.menu(menuId);
        if (m == null) { error(ex, 404, "no_menu", "There is no menu \"" + menuId + "\" on the server (push first)"); return; }
        Player p = Bukkit.getPlayerExact(name);
        if (p == null) { error(ex, 404, "no_player", "Player \"" + name + "\" is not online"); return; }
        plugin.open(p, m);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        send(ex, 200, out);
    }

    /* ───────────── writing + reloading ───────────── */

    private volatile boolean changedStudio;

    /** Writes only files whose text changed (old copy kept as .bak); returns how many changed */
    private synchronized int write(Map<String, String> files) throws IOException {
        int n = 0;
        changedStudio = false;
        Path base = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        ownWriteUntil = System.currentTimeMillis() + 3000;
        for (Map.Entry<String, String> f : files.entrySet()) {
            Path dest = base.resolve(f.getKey()).normalize();
            if (!dest.startsWith(base)) throw new IOException("Path outside the plugin folder");
            byte[] data = f.getValue().getBytes(StandardCharsets.UTF_8);
            if (Files.exists(dest) && java.util.Arrays.equals(Files.readAllBytes(dest), data)) continue;
            Files.createDirectories(dest.getParent());
            if (Files.exists(dest)) Files.copy(dest, dest.resolveSibling(dest.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING);
            Path tmp = dest.resolveSibling(dest.getFileName() + ".tmp");
            Files.write(tmp, data);
            try {
                Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
            }
            if (f.getKey().equals("studio.yml")) changedStudio = true;
            n++;
        }
        ownWriteUntil = System.currentTimeMillis() + 1500;
        return n;
    }

    record Refresh(int menus, int refreshed) {}

    /** Main thread: reload every menu file and show the new version to players who have one open */
    private Refresh applyReload(boolean studioChanged) {
        int count = plugin.reloadAll();
        int refreshed = plugin.java() == null ? 0 : plugin.java().refreshOpen(studioChanged);
        return new Refresh(count, refreshed);
    }

    /* ───────────── folder watch (SFTP / panel uploads) ───────────── */

    private void startWatcher() {
        Path menusDir = new File(plugin.getDataFolder(), "menus").toPath();
        Path dataDir = plugin.getDataFolder().toPath();
        watcher = new Thread(() -> {
            try (WatchService ws = FileSystems.getDefault().newWatchService()) {
                Files.createDirectories(menusDir);
                menusDir.register(ws, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_DELETE);
                dataDir.register(ws, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
                plugin.getLogger().info("Live Sync is watching plugins/KaizerUI/menus/ and studio.yml for uploaded files.");
                while (running && !Thread.currentThread().isInterrupted()) {
                    WatchKey k = ws.poll(1, TimeUnit.SECONDS);
                    if (k == null) continue;
                    boolean relevant = false, studio = false;
                    for (var ev : k.pollEvents()) {
                        String name = String.valueOf(ev.context());
                        if (name.endsWith(".yml") || name.endsWith(".yaml")) {
                            if (k.watchable().equals(dataDir)) {
                                if (name.equals("studio.yml")) { relevant = true; studio = true; }
                            } else relevant = true;
                        }
                    }
                    k.reset();
                    if (!relevant || System.currentTimeMillis() < ownWriteUntil) continue;
                    // let the upload finish, then collect the rest of the burst
                    Thread.sleep(700);
                    WatchKey more;
                    while ((more = ws.poll(300, TimeUnit.MILLISECONDS)) != null) { more.pollEvents(); more.reset(); }
                    final boolean st = studio;
                    Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
                        Refresh r = applyReload(st);
                        plugin.getLogger().info("Live Sync: menu files changed on disk — reloaded " + r.menus + " menus, refreshed " + r.refreshed + " open.");
                    });
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                plugin.getLogger().warning("Live Sync folder watch stopped: " + e.getMessage());
            }
        }, "KaizerUI-LiveSync-Watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    /* ───────────── helpers ───────────── */

    /** Runs on the global region thread and waits for it (Paper / Folia) */
    private <T> T onMain(java.util.function.Supplier<T> work) throws IOException {
        CompletableFuture<T> f = new CompletableFuture<>();
        Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
            try { f.complete(work.get()); } catch (Throwable t) { f.completeExceptionally(t); }
        });
        try {
            return f.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IOException("The server did not answer in time: " + e.getMessage());
        }
    }

    private static byte[] readBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r, total = 0;
            while ((r = in.read(buf)) != -1) {
                total += r;
                if (total > MAX_BODY) return null;
                out.write(buf, 0, r);
            }
            return out.toByteArray();
        }
    }

    private JsonObject parse(String body) {
        try {
            JsonElement el = JsonParser.parseString(body.isBlank() ? "{}" : body);
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private void error(HttpExchange ex, int code, String error, String message) throws IOException {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", error);
        o.addProperty("message", message);
        send(ex, code, o);
    }

    private void send(HttpExchange ex, int code, JsonObject json) throws IOException {
        var h = ex.getResponseHeaders();
        // the desktop app talks through Rust; browsers (Studio in dev mode) need CORS. Requests are signed anyway.
        h.set("Access-Control-Allow-Origin", "*");
        h.set("Access-Control-Allow-Headers", "Content-Type, X-KUI-Key, X-KUI-Time, X-KUI-Sig");
        h.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        if (json == null) { ex.sendResponseHeaders(code, -1); return; }
        byte[] data = gson.toJson(json).getBytes(StandardCharsets.UTF_8);
        h.set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(code, data.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(data); }
    }

    /** Names of menus on disk (for /kui live) */
    List<String> menuFiles() {
        List<String> out = new ArrayList<>();
        File[] fs = new File(plugin.getDataFolder(), "menus").listFiles((d, n) -> n.endsWith(".yml"));
        if (fs != null) for (File f : fs) out.add(f.getName());
        return out;
    }
}
