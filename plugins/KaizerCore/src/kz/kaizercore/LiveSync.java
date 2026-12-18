package kz.kaizercore;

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
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * KaizerLive Sync: KaizerHUD Studio sends menus straight to the server.
 *
 * <ul>
 *   <li><b>Drafts</b> ({@code /api/sync/menus}, {@code /api/sync/pack}): kept in memory and shown only to players with
 *       {@code kaizerui.live}; open menus update in place. Changed pictures come as a temporary pack for those players.</li>
 *   <li><b>Publish</b> ({@code /api/publish}): writes gui/menus + gui/studio.yml (timestamped backups, pages removed from the
 *       project are moved to the backup), writes the Java pack into the pack host's folder and runs its reload
 *       command, hands the Bedrock pack to Geyser for players' next join, and refreshes everyone.</li>
 *   <li><b>Pull</b> ({@code GET /api/menus}): the menu files on the server, for Studio to merge back.</li>
 *   <li>Pairing with {@code /kui link}; every request signed with HMAC-SHA256 (method \n path \n time \n body),
 *       replay-guarded, optional IP allow-list, publishes logged to live-sync.log.</li>
 * </ul>
 */
final class LiveSync {

    private static final Pattern MENU_ID = Pattern.compile("[a-z0-9_]{1,32}");
    private static final Pattern PROJECT_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final int MAX_BODY = 96 * 1024 * 1024;
    private static final long CODE_LIFETIME_MS = 5 * 60_000L;
    private static final long CLOCK_SKEW_MS = 120_000L;
    private static final int MAX_CODE_TRIES = 5;
    private static final int KEEP_BACKUPS = 10;
    /** Pack ids on the client: the draft pack (testers) and the published one (zip host) */
    private static final UUID DRAFT_PACK = UUID.nameUUIDFromBytes("kaizerui:live-draft".getBytes(StandardCharsets.UTF_8));
    private static final UUID PUBLISHED_PACK = UUID.nameUUIDFromBytes("kaizerui:live-published".getBytes(StandardCharsets.UTF_8));
    /** Where a published Java pack may be written (relative to the server folder), and the command that applies it */
    private static final Map<String, String[]> HOSTS = Map.of(
            "itemsadder", new String[]{"plugins/ItemsAdder/contents/", "iazip"},
            "nexo", new String[]{"plugins/Nexo/pack/", ""},
            "oraxen", new String[]{"plugins/Oraxen/pack/", ""},
            "craftengine", new String[]{"plugins/CraftEngine/resources/", "ce reload all"});

    private final KaizerCorePlugin plugin;
    private final Gson gson = new Gson();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, String> secrets = new ConcurrentHashMap<>();      // key id -> secret (hex)
    private final Map<String, Long> seenSignatures = new ConcurrentHashMap<>(); // replay guard
    /** Draft menus (id -> menu) shown to kaizerui.live players until the next publish */
    private final Map<String, MenuDef> drafts = new ConcurrentHashMap<>();
    private volatile String draftSignature = "";
    private volatile byte[] draftPack, publishedPack;
    private volatile String draftPackSha = "", publishedPackSha = "";
    /** The host name Studio reached us with: players download packs from the same address */
    private volatile String lastHost = "";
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
    /** What Studio should connect to (config public-address), for the /kui link message and pack URLs */
    private String publicAddress = "";
    private List<String> allowedIps = List.of();
    private boolean sendPublishedPack = true;
    private Map<String, String> hostCommands = new LinkedHashMap<>();

    LiveSync(KaizerCorePlugin plugin) { this.plugin = plugin; }

    /* ───────────── lifecycle ───────────── */

    /** (Re)starts from config.yml; safe to call on every reload. Drafts survive a restart of the listener. */
    void start() {
        stop();
        ConfigurationSection c = plugin.getConfig().getConfigurationSection("live-sync");
        boolean enabled = c != null && c.getBoolean("enabled", false);
        boolean watch = c != null && c.getBoolean("watch-folder", false);
        bind = c == null ? "127.0.0.1" : c.getString("bind", "127.0.0.1").trim();
        port = c == null ? 28420 : c.getInt("port", 28420);
        publicAddress = c == null ? "" : c.getString("public-address", "").trim();
        allowedIps = c == null ? List.of() : c.getStringList("allowed-ips").stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
        sendPublishedPack = c == null || c.getBoolean("send-published-pack", true);
        hostCommands = new LinkedHashMap<>();
        for (Map.Entry<String, String[]> h : HOSTS.entrySet()) {
            hostCommands.put(h.getKey(), c == null ? h.getValue()[1] : c.getString("publish-commands." + h.getKey(), h.getValue()[1]).trim());
        }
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
                server.createContext("/pack/", this::servePack);
                pool = Executors.newFixedThreadPool(3, r -> {
                    Thread t = new Thread(r, "KaizerCore-LiveSync");
                    t.setDaemon(true);
                    return t;
                });
                server.setExecutor(pool);
                server.start();
                plugin.getLogger().info("Live Sync listening on " + bind + ":" + port + " — Studio connects to " + address() + " (" + secrets.size() + " linked Studio"
                        + (secrets.size() == 1 ? "" : "s") + "). Link KaizerHUD Studio with /kui link.");
                if (!"127.0.0.1".equals(bind) && !"localhost".equalsIgnoreCase(bind)) {
                    plugin.getLogger().info("Live Sync is reachable from other machines: requests are signed, but not encrypted"
                            + (allowedIps.isEmpty() ? " (tip: limit it with live-sync.allowed-ips)." : " — only from " + String.join(", ", allowedIps) + "."));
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

    int draftCount() { return drafts.size(); }

    /** The draft version of a menu (only for kaizerui.live players), or null */
    /** A draft by "set:id" or plain id (the draft of preferSet first when several sets have that id) */
    MenuDef draft(String id, String preferSet) {
        if (id == null || drafts.isEmpty()) return null;
        MenuDef d = drafts.get(id);
        if (d != null || id.indexOf(':') >= 0) return d;
        MenuDef any = null;
        for (MenuDef m : drafts.values()) {
            if (!m.id.equalsIgnoreCase(id)) continue;
            if (preferSet == null || m.set().equals(preferSet)) return m;
            if (any == null) any = m;
        }
        return any;
    }

    /** A player joined: testers get the draft pack, everyone the published one (zip host) */
    void onJoin(Player p) {
        if (plugin.isBedrock(p)) return;
        Sched.entityLater(plugin, p, 40, () -> {
            if (!p.isOnline()) return;
            if (publishedPack != null && sendPublishedPack) sendPack(p, PUBLISHED_PACK, publishedPackSha);
            if (draftPack != null && p.hasPermission("kaizerui.live")) sendPack(p, DRAFT_PACK, draftPackSha);
        });
    }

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
        y.options().setHeader(List.of("KaizerCore Live Sync: Studios linked with /kui link, and the menu pages each Studio project published.",
                "Keep this file private. /kui unlink removes the keys."));
        for (Map.Entry<String, String> e : secrets.entrySet()) y.set("keys." + e.getKey() + ".secret", e.getValue());
        try { y.save(keysFile()); } catch (IOException e) { plugin.getLogger().warning("Could not save live-sync.yml: " + e.getMessage()); }
    }

    private synchronized List<String> projectMenus(String project) {
        return YamlConfiguration.loadConfiguration(keysFile()).getStringList("projects." + project + ".menus");
    }

    private synchronized void setProjectMenus(String project, List<String> ids) {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(keysFile());
        y.set("projects." + project + ".menus", ids);
        y.set("projects." + project + ".published", LocalDateTime.now().toString());
        try { y.save(keysFile()); } catch (IOException e) { plugin.getLogger().warning("Could not save live-sync.yml: " + e.getMessage()); }
    }

    /* ───────────── HTTP ───────────── */

    private boolean ipAllowed(HttpExchange ex) {
        if (allowedIps.isEmpty()) return true;
        String ip = ex.getRemoteAddress().getAddress().getHostAddress();
        return allowedIps.contains(ip) || ip.equals("127.0.0.1") || ip.equals("0:0:0:0:0:0:0:1");
    }

    private void handle(HttpExchange ex) {
        try {
            if ("OPTIONS".equals(ex.getRequestMethod())) { send(ex, 204, null); return; }
            if (!ipAllowed(ex)) { error(ex, 403, "ip_not_allowed", "This IP is not in live-sync.allowed-ips"); return; }
            String path = ex.getRequestURI().getPath();
            byte[] raw = readBody(ex);
            if (raw == null) { error(ex, 413, "too_large", "Request is too large"); return; }
            String body = new String(raw, StandardCharsets.UTF_8);
            String host = ex.getRequestHeaders().getFirst("Host");
            if (host != null && !host.isBlank()) lastHost = host.trim();
            if (path.equals("/api/pair") && "POST".equals(ex.getRequestMethod())) { pair(ex, body); return; }
            String key = verify(ex, path, body);
            if (key == null) { error(ex, 401, "unauthorized", "Not linked or the signature is wrong — link again with /kui link"); return; }
            switch (ex.getRequestMethod() + " " + path) {
                case "GET /api/status" -> status(ex);
                case "GET /api/menus" -> menus(ex);
                case "POST /api/sync/menus" -> syncDraft(ex, body);
                case "POST /api/sync/pack" -> syncPack(ex, body);
                case "POST /api/publish" -> publish(ex, body, key);
                case "POST /api/open" -> open(ex, body);
            case "POST /api/papi" -> papi(ex, body);
            case "POST /api/hud/publish" -> hudPublish(ex, body, key);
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
        log("link", id, ex, "");
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("key", id);
        out.addProperty("secret", secret);
        out.addProperty("server", Bukkit.getName() + " " + Bukkit.getMinecraftVersion());
        out.addProperty("plugin", plugin.getPluginMeta().getVersion());
        send(ex, 200, out);
    }

    /** HMAC check + 2 minute clock window + each signature only once; returns the key id or null */
    private String verify(HttpExchange ex, String path, String body) {
        String key = ex.getRequestHeaders().getFirst("X-KUI-Key");
        String time = ex.getRequestHeaders().getFirst("X-KUI-Time");
        String sig = ex.getRequestHeaders().getFirst("X-KUI-Sig");
        if (key == null || time == null || sig == null) return null;
        String secret = secrets.get(key);
        if (secret == null) return null;
        long t;
        try { t = Long.parseLong(time); } catch (NumberFormatException e) { return null; }
        long now = System.currentTimeMillis();
        if (Math.abs(now - t) > CLOCK_SKEW_MS) return null;
        String canon = ex.getRequestMethod() + "\n" + path + "\n" + time + "\n" + body;
        byte[] want = hmac(secret, canon);
        byte[] got;
        try { got = HexFormat.of().parseHex(sig.trim().toLowerCase(Locale.ROOT)); } catch (IllegalArgumentException e) { return null; }
        if (!MessageDigest.isEqual(want, got)) return null;
        seenSignatures.values().removeIf(exp -> exp < now);
        return seenSignatures.putIfAbsent(sig, now + CLOCK_SKEW_MS * 2) == null ? key : null;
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

    /** The pack signature of the first GUI set (older Studios read only this one) */
    private String publishedSignature() { return plugin.studio() == null ? "" : plugin.studio().packSignature; }

    /** True when sig is the published pack signature of any GUI set */
    private boolean isPublishedSignature(String sig) {
        for (MenuDef.Studio st : plugin.studios()) if (!st.packSignature.isEmpty() && st.packSignature.equals(sig)) return true;
        return false;
    }

    private boolean anyPublishedSignature() {
        for (MenuDef.Studio st : plugin.studios()) if (!st.packSignature.isEmpty()) return true;
        return false;
    }

    /** gui/&lt;ns&gt;/ for a GUI set */
    static String setDir(String ns) { return KaizerCorePlugin.GUI_DIR + "/" + ns; }

    /** The namespace in a studio.yml text, or "" */
    private static String namespaceOf(String studioYml) {
        try {
            YamlConfiguration y = new YamlConfiguration();
            y.loadFromString(studioYml);
            return new MenuDef.Studio(y).namespace;
        } catch (Exception e) {
            return "";
        }
    }

    private void status(HttpExchange ex) throws IOException {
        JsonObject out = onMain(() -> {
            JsonObject o = new JsonObject();
            o.addProperty("ok", true);
            o.addProperty("server", Bukkit.getName() + " " + Bukkit.getMinecraftVersion());
            o.addProperty("plugin", plugin.getPluginMeta().getVersion());
            o.addProperty("signature", publishedSignature());
            JsonObject sets = new JsonObject();   // namespace -> pack signature, one per GUI set
            for (MenuDef.Studio st : plugin.studios()) sets.addProperty(st.namespace, st.packSignature);
            o.add("sets", sets);
            o.addProperty("draftSignature", draftSignature);
            o.addProperty("drafts", drafts.size());
            o.addProperty("geyser", GeyserPacks.available());
            JsonArray menus = new JsonArray();
            for (MenuDef m : plugin.menus()) menus.add(m.id);
            o.add("menus", menus);
            JsonArray players = new JsonArray();
            for (Player p : Bukkit.getOnlinePlayers()) {
                JsonObject pj = new JsonObject();
                pj.addProperty("name", p.getName());
                pj.addProperty("bedrock", plugin.isBedrock(p));
                pj.addProperty("tester", p.hasPermission("kaizerui.live"));
                players.add(pj);
            }
            o.add("players", players);
            return o;
        });
        send(ex, 200, out);
    }

    /** Menu files on the server (Pull) */
    private void menus(HttpExchange ex) throws IOException {
        JsonArray arr = new JsonArray();
        // every GUI set folder (gui/<ns>/menus) and the older gui/menus; each file says its set
        File gui = new File(plugin.getDataFolder(), KaizerCorePlugin.GUI_DIR);
        File[] dirs = gui.listFiles(f -> f.isDirectory() && !f.getName().equals("menus") && new File(f, "studio.yml").isFile());
        List<File[]> sets = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (dirs != null) {
            java.util.Arrays.sort(dirs);
            for (File d : dirs) { sets.add(new File(d, "menus").listFiles((x, n) -> n.endsWith(".yml"))); names.add(d.getName()); }
        }
        sets.add(new File(plugin.getDataFolder(), KaizerCorePlugin.MENUS_DIR).listFiles((d, n) -> n.endsWith(".yml")));
        names.add(namespaceOf(readOr(new File(plugin.getDataFolder(), KaizerCorePlugin.STUDIO_FILE))));
        for (int i = 0; i < sets.size(); i++) {
            File[] fs = sets.get(i);
            if (fs == null) continue;
            java.util.Arrays.sort(fs);
            for (File f : fs) {
                JsonObject o = new JsonObject();
                o.addProperty("id", f.getName().replaceFirst("\\.yml$", ""));
                o.addProperty("set", names.get(i));
                o.addProperty("yml", Files.readString(f.toPath(), StandardCharsets.UTF_8));
                arr.add(o);
            }
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("menus", arr);
        send(ex, 200, out);
    }

    private static String readOr(File f) {
        try { return f.isFile() ? Files.readString(f.toPath(), StandardCharsets.UTF_8) : ""; } catch (IOException e) { return ""; }
    }

    /** Accepted when the menus' pictures match the published pack or the draft pack testers have */
    private boolean signatureOk(JsonObject in) {
        if (in.has("force") && in.get("force").getAsBoolean()) return true;
        String sig = in.has("signature") ? in.get("signature").getAsString() : "";
        return !sig.isEmpty() && (isPublishedSignature(sig) || sig.equals(draftSignature));
    }

    /** Draft: {menus: [{id, yml}], signature} — parsed in memory, shown to kaizerui.live players only */
    private void syncDraft(HttpExchange ex, String body) throws IOException {
        JsonObject in = parse(body);
        if (in == null || !in.has("menus") || !in.get("menus").isJsonArray()) { error(ex, 400, "bad_request", "menus is missing"); return; }
        if (!signatureOk(in)) {
            error(ex, 409, "pack_changed", !anyPublishedSignature() && draftSignature.isEmpty()
                    ? "The server's menus come from an export without a pack signature: send the pictures (or publish once)"
                    : "Pictures changed: send the pictures first");
            return;
        }
        Map<String, MenuDef> parsed = new LinkedHashMap<>();
        for (JsonElement el : in.getAsJsonArray("menus")) {
            if (!el.isJsonObject()) continue;
            JsonObject mo = el.getAsJsonObject();
            String id = mo.has("id") ? mo.get("id").getAsString() : "";
            String yml = mo.has("yml") ? mo.get("yml").getAsString() : "";
            if (!MENU_ID.matcher(id).matches() || yml.isBlank()) { error(ex, 400, "bad_menu", "Bad menu id \"" + id + "\""); return; }
            try {
                MenuDef d = MenuDef.fromYaml(yml, id);
                // the draft belongs to the GUI set named in its Bedrock title (kz:<ns>:<id>|)
                String ns = d.titleNamespace();
                if (ns.isEmpty() && plugin.studio() != null) ns = plugin.studio().namespace;
                d.set = ns;
                d.studio = plugin.studioNamed(ns);
                parsed.put(d.key(), d);
            } catch (Exception e) {
                error(ex, 400, "bad_yaml", "Menu \"" + id + "\" could not be read: " + e.getMessage());
                return;
            }
        }
        Set<String> changed = new HashSet<>();
        for (MenuDef d : parsed.values()) changed.add(d.id.toLowerCase(Locale.ROOT));
        int refreshed = onMain(() -> {
            drafts.putAll(parsed);
            int n = plugin.java() == null ? 0 : plugin.java().refreshOpen(false, p -> p.hasPermission("kaizerui.live"), changed);
            if (plugin.dialogs() != null) n += plugin.dialogs().refreshOpen(false, p -> p.hasPermission("kaizerui.live"), changed);
            return n;
        });
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("draft", true);
        out.addProperty("menus", parsed.size());
        out.addProperty("refreshed", refreshed);
        send(ex, 200, out);
    }

    /** Draft pictures: {files: [{path, text | base64}], signature} → a pack for kaizerui.live players */
    private void syncPack(HttpExchange ex, String body) throws IOException {
        JsonObject in = parse(body);
        if (in == null || !in.has("files") || !in.has("signature")) { error(ex, 400, "bad_request", "files / signature missing"); return; }
        byte[] zip = zip(in.getAsJsonArray("files"));
        draftPack = zip;
        draftPackSha = sha1(zip);
        draftSignature = in.get("signature").getAsString();
        int sent = onMain(() -> {
            int n = 0;
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (plugin.isBedrock(p) || !p.hasPermission("kaizerui.live")) continue;
                sendPack(p, DRAFT_PACK, draftPackSha);
                n++;
            }
            return n;
        });
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("size", zip.length);
        out.addProperty("sentTo", sent);
        send(ex, 200, out);
    }

    /**
     * Publish: {project, menus: [{id, yml}], studio, signature, javaPack: [files], host: {id, dir, extra: [files]},
     * bedrock: {files: [files]}}.
     */
    private void publish(HttpExchange ex, String body, String key) throws IOException {
        JsonObject in = parse(body);
        if (in == null || !in.has("menus") || !in.has("studio")) { error(ex, 400, "bad_request", "menus / studio missing"); return; }
        String project = in.has("project") ? in.get("project").getAsString() : "";
        if (!PROJECT_ID.matcher(project).matches()) { error(ex, 400, "bad_project", "Bad project id"); return; }
        // every GUI set is written to its own folder: gui/<namespace>/studio.yml + gui/<namespace>/menus/
        String studioYml = in.get("studio").getAsString();
        String ns = namespaceOf(studioYml);
        if (!MENU_ID.matcher(ns).matches()) { error(ex, 400, "bad_namespace", "studio.yml has no usable namespace (a-z, 0-9, _)"); return; }
        String menusDir = setDir(ns) + "/menus";
        String projectKey = project + "__" + ns;
        Map<String, String> files = new LinkedHashMap<>();
        List<String> ids = new ArrayList<>();
        for (JsonElement el : in.getAsJsonArray("menus")) {
            JsonObject mo = el.getAsJsonObject();
            String id = mo.get("id").getAsString();
            String yml = mo.get("yml").getAsString();
            if (!MENU_ID.matcher(id).matches() || yml.isBlank()) { error(ex, 400, "bad_menu", "Bad menu id \"" + id + "\""); return; }
            try { MenuDef.fromYaml(yml, id); } catch (Exception e) { error(ex, 400, "bad_yaml", "Menu \"" + id + "\" could not be read: " + e.getMessage()); return; }
            files.put(menusDir + "/" + id + ".yml", yml);
            ids.add(id);
        }
        files.put(setDir(ns) + "/studio.yml", studioYml);

        Path data = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Path serverDir = data.getParent().getParent();
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path backup = data.resolve("backups").resolve(stamp);
        JsonObject out = new JsonObject();

        synchronized (this) {
            ownWriteUntil = System.currentTimeMillis() + 5000;
            // 1. back up what is replaced, move pages this project no longer has into the backup
            List<String> removed = new ArrayList<>();
            for (String rel : files.keySet()) copyToBackup(data, rel, backup);
            for (String old : projectMenus(projectKey)) {
                if (ids.contains(old) || !MENU_ID.matcher(old).matches()) continue;
                Path f = data.resolve(menusDir + "/" + old + ".yml");
                if (Files.exists(f)) {
                    Files.createDirectories(backup.resolve(menusDir));
                    Files.move(f, backup.resolve(menusDir + "/" + old + ".yml"), StandardCopyOption.REPLACE_EXISTING);
                    removed.add(old);
                }
            }
            // the older single-set layout (gui/studio.yml + gui/menus/) of this namespace moves into the backup
            Path legacyStudio = data.resolve(KaizerCorePlugin.STUDIO_FILE);
            if (Files.isRegularFile(legacyStudio) && ns.equals(namespaceOf(Files.readString(legacyStudio, StandardCharsets.UTF_8)))) {
                Files.createDirectories(backup.resolve(KaizerCorePlugin.MENUS_DIR));
                Files.move(legacyStudio, backup.resolve(KaizerCorePlugin.STUDIO_FILE), StandardCopyOption.REPLACE_EXISTING);
                File[] olds = data.resolve(KaizerCorePlugin.MENUS_DIR).toFile().listFiles((d, n) -> n.endsWith(".yml") || n.endsWith(".yaml"));
                if (olds != null) for (File o : olds) Files.move(o.toPath(), backup.resolve(KaizerCorePlugin.MENUS_DIR + "/" + o.getName()), StandardCopyOption.REPLACE_EXISTING);
                out.addProperty("movedLegacy", true);
            }
            // 2. gui/<ns>/menus + gui/<ns>/studio.yml
            for (Map.Entry<String, String> f : files.entrySet()) writeAtomic(data.resolve(f.getKey()), f.getValue().getBytes(StandardCharsets.UTF_8));
            setProjectMenus(projectKey, ids);
            pruneBackups(data.resolve("backups"));
            out.add("removed", gson.toJsonTree(removed));
            out.addProperty("backup", "plugins/KaizerCore/backups/" + stamp);

            // 3. Java pack: into the pack host's folder (A4), or served by us (zip host)
            String hostId = "";
            if (in.has("javaPack") && in.get("javaPack").isJsonArray()) {
                JsonObject host = in.has("host") && in.get("host").isJsonObject() ? in.getAsJsonObject("host") : new JsonObject();
                hostId = host.has("id") ? host.get("id").getAsString() : "zip";
                String dir = host.has("dir") && !host.get("dir").isJsonNull() ? host.get("dir").getAsString() : "";
                String[] allowed = HOSTS.get(hostId);
                if (allowed != null && !dir.isEmpty()) {
                    Path target = serverDir.resolve(dir).normalize();
                    if (!target.startsWith(serverDir.resolve(allowed[0]).normalize())) { error(ex, 400, "bad_host_dir", "Pack folder " + dir + " is not allowed for " + hostId); return; }
                    int n = writeFiles(target, in.getAsJsonArray("javaPack"));
                    if (host.has("extra") && host.get("extra").isJsonArray()) {
                        for (JsonElement e : host.getAsJsonArray("extra")) {
                            JsonObject f = e.getAsJsonObject();
                            Path p = serverDir.resolve(f.get("path").getAsString()).normalize();
                            if (!p.startsWith(serverDir.resolve(allowed[0]).normalize())) continue;
                            writeAtomic(p, fileBytes(f));
                        }
                    }
                    out.addProperty("javaPack", n + " files → " + dir);
                    publishedPack = null;
                } else {
                    byte[] zip = zip(in.getAsJsonArray("javaPack"));
                    publishedPack = zip;
                    publishedPackSha = sha1(zip);
                    Files.createDirectories(data.resolve("live-pack"));
                    writeAtomic(data.resolve("live-pack/KaizerUI_live_pack.zip"), zip);
                    out.addProperty("javaPack", "served by Live Sync (" + zip.length / 1024 + " KB)");
                }
            }

            // 4. Bedrock pack: Geyser's packs folder + handed out at players' next join (A3)
            if (in.has("bedrock") && in.get("bedrock").isJsonObject() && in.getAsJsonObject("bedrock").has("files")) {
                byte[] mcpack = zip(in.getAsJsonObject("bedrock").getAsJsonArray("files"));
                Path packsDir = serverDir.resolve("plugins/Geyser-Spigot/packs");
                Path mc = Files.isDirectory(packsDir) ? packsDir.resolve("KaizerUI_" + ns + ".mcpack") : data.resolve("live-pack/KaizerUI_" + ns + ".mcpack");
                Files.createDirectories(mc.getParent());
                writeAtomic(mc, mcpack);
                boolean live = GeyserPacks.use(plugin, "menus:" + ns, mc);   // one pack per GUI set
                out.addProperty("bedrock", live ? "next join" : (Files.isDirectory(packsDir) ? "after a Geyser restart" : "saved to plugins/KaizerCore/live-pack (copy it to your proxy's Geyser packs folder)"));
            }
            ownWriteUntil = System.currentTimeMillis() + 1500;
            log("publish", key, ex, "project=" + project + " set=" + ns + " menus=" + ids + " removed=" + removed + " host=" + hostId);
        }

        // 5. reload, refresh everyone, apply the pack host, drop drafts and the draft pack
        final String hostId = in.has("host") && in.get("host").isJsonObject() && in.getAsJsonObject("host").has("id") ? in.getAsJsonObject("host").get("id").getAsString() : "";
        String command = onMain(() -> {
            drafts.clear();
            draftSignature = "";
            int count = plugin.reloadAll();
            plugin.java().refreshOpen(true);
            if (plugin.dialogs() != null) plugin.dialogs().refreshOpen(true);
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (plugin.isBedrock(p)) {
                    p.sendMessage(Texts.component("&7[KaizerCore] Menus were updated — rejoin to see the new Bedrock look."));
                    continue;
                }
                if (draftPack != null && p.hasPermission("kaizerui.live")) p.removeResourcePack(DRAFT_PACK);
                if (publishedPack != null && sendPublishedPack) sendPack(p, PUBLISHED_PACK, publishedPackSha);
            }
            draftPack = null;
            String cmd = hostCommands.getOrDefault(hostId, "");
            if (!cmd.isEmpty() && Bukkit.getPluginManager().getPlugin(pluginOf(hostId)) != null) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
            }
            return (cmd.isEmpty() ? "" : "/" + cmd) + "|" + count;
        });
        String[] parts = command.split("\\|", 2);
        out.addProperty("ok", true);
        out.addProperty("menus", ids.size());
        out.addProperty("hostCommand", parts[0]);
        out.addProperty("loaded", Integer.parseInt(parts[1]));
        send(ex, 200, out);
    }

    private static String pluginOf(String hostId) {
        return switch (hostId) {
            case "itemsadder" -> "ItemsAdder";
            case "nexo" -> "Nexo";
            case "oraxen" -> "Oraxen";
            case "craftengine" -> "CraftEngine";
            default -> "-";
        };
    }

    private void open(HttpExchange ex, String body) throws IOException {
        JsonObject in = parse(body);
        String menuId = in != null && in.has("menu") ? in.get("menu").getAsString() : "";
        String name = in != null && in.has("player") ? in.get("player").getAsString() : "";
        Player p = Bukkit.getPlayerExact(name);
        if (p == null) { error(ex, 404, "no_player", "Player \"" + name + "\" is not online"); return; }
        MenuDef m = plugin.menuFor(p, menuId);
        if (m == null) { error(ex, 404, "no_menu", "There is no menu \"" + menuId + "\" on the server (push first)"); return; }
        plugin.open(p, m);
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("draft", draft(m.key(), m.set()) != null && p.hasPermission("kaizerui.live"));
        send(ex, 200, out);
    }

    /**
     * POST /api/papi {player, texts: ["%vault_rank%"…], perms: ["kaizer.vip"…]} — what the placeholders read and
     * which permissions the player has right now, so GUI Studio's Preview shows the menu as that player sees it.
     */
    private void papi(HttpExchange ex, String body) throws IOException {
        JsonObject in = parse(body);
        String name = in != null && in.has("player") ? in.get("player").getAsString() : "";
        Player p = Bukkit.getPlayerExact(name);
        if (p == null) { error(ex, 404, "no_player", "Player \"" + name + "\" is not online"); return; }
        java.util.List<String> texts = new java.util.ArrayList<>(), perms = new java.util.ArrayList<>();
        if (in.has("texts") && in.get("texts").isJsonArray()) in.getAsJsonArray("texts").forEach(e -> { if (texts.size() < 200) texts.add(e.getAsString()); });
        if (in.has("perms") && in.get("perms").isJsonArray()) in.getAsJsonArray("perms").forEach(e -> { if (perms.size() < 100) perms.add(e.getAsString()); });
        CompletableFuture<JsonObject> f = new CompletableFuture<>();
        // on the player's own thread (Folia): placeholders read the player's world
        p.getScheduler().run(plugin, task -> {
            try {
                JsonObject values = new JsonObject(), has = new JsonObject();
                for (String t : texts) values.addProperty(t, plugin.resolveText(p, t.length() > 256 ? t.substring(0, 256) : t));
                for (String n : perms) has.addProperty(n, p.hasPermission(n));
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("player", p.getName());
                out.add("values", values);
                out.add("perms", has);
                f.complete(out);
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        }, () -> f.completeExceptionally(new IllegalStateException("player left")));
        try {
            send(ex, 200, f.get(10, TimeUnit.SECONDS));
        } catch (Exception e) {
            error(ex, 500, "papi_failed", "Could not read the placeholders: " + e.getMessage());
        }
    }

    /**
     * POST /api/hud/publish {namespace, mcpack (base64), configYml} — from HUD Studio: our hud/hud.yml (what
     * KaizerMultiBar called config.yml; old one backed up) + reload, and the HUD's Bedrock pack in Geyser's packs
     * folder, handed out at next join.
     */
    private void hudPublish(HttpExchange ex, String body, String key) throws IOException {
        JsonObject in = parse(body);
        String ns = in != null && in.has("namespace") ? in.get("namespace").getAsString() : "";
        if (!ns.matches("[a-z0-9_]{1,40}")) { error(ex, 400, "bad_namespace", "Bad HUD namespace \"" + ns + "\""); return; }
        String yml = in.has("configYml") ? in.get("configYml").getAsString() : "";
        if (!yml.isBlank()) {
            try { new org.bukkit.configuration.file.YamlConfiguration().loadFromString(yml); } catch (Exception e) { error(ex, 400, "bad_yaml", "config.yml could not be read: " + e.getMessage()); return; }
        }
        byte[] mcpack;
        try {
            mcpack = in.has("mcpack") ? java.util.Base64.getDecoder().decode(in.get("mcpack").getAsString()) : null;
        } catch (IllegalArgumentException e) { error(ex, 400, "bad_pack", "The HUD pack is not valid base64"); return; }

        Path data = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        Path serverDir = data.getParent().getParent();
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path backup = data.resolve("backups").resolve("hud-" + stamp);
        JsonObject out = new JsonObject();
        synchronized (this) {
            if (!yml.isBlank()) {
                Path cfg = data.resolve(KaizerCorePlugin.HUD_FILE);
                if (Files.isRegularFile(cfg)) {
                    Files.createDirectories(backup);
                    Files.copy(cfg, backup.resolve("hud.yml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                Files.createDirectories(cfg.getParent());
                writeAtomic(cfg, yml.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.addProperty("config", "KaizerCore hud/hud.yml written");
            }
            if (mcpack != null && mcpack.length > 0) {
                Path packsDir = serverDir.resolve("plugins/Geyser-Spigot/packs");
                Path mc = Files.isDirectory(packsDir) ? packsDir.resolve(ns + ".mcpack") : data.resolve("live-pack/" + ns + ".mcpack");
                if (Files.isRegularFile(mc)) {
                    Files.createDirectories(backup);
                    Files.copy(mc, backup.resolve(ns + ".mcpack"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
                Files.createDirectories(mc.getParent());
                writeAtomic(mc, mcpack);
                boolean live = GeyserPacks.use(plugin, "hud:" + ns, mc);
                out.addProperty("bedrock", live ? "Bedrock players get it at their next join"
                        : (Files.isDirectory(packsDir) ? "Bedrock pack saved (restart Geyser to load it)" : "saved to plugins/KaizerCore/live-pack (copy it to your proxy's Geyser packs folder)"));
            }
            pruneBackups(data.resolve("backups"));
            log("hud-publish", key, ex, "namespace=" + ns + " pack=" + (mcpack == null ? 0 : mcpack.length) + " config=" + !yml.isBlank());
        }
        String reloaded = onMain(() -> {
            if (!yml.isBlank()) plugin.reloadHud();
            if (mcpack != null && mcpack.length > 0) {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (plugin.isBedrock(p)) p.sendMessage(Texts.component("&7[KaizerCore] The HUD was updated — rejoin to see it."));
                }
            }
            return yml.isBlank() ? "" : "/kcore hud reload";
        });
        out.addProperty("ok", true);
        if (!reloaded.isEmpty()) out.addProperty("reload", reloaded);
        if (Files.isDirectory(backup)) out.addProperty("backup", "plugins/KaizerCore/backups/hud-" + stamp);
        send(ex, 200, out);
    }

    /* ───────────── packs ───────────── */

    /** GET /pack/<sha1>.zip — the draft or published pack (players download it; no signature, the name is its hash) */
    private void servePack(HttpExchange ex) {
        try {
            String name = ex.getRequestURI().getPath().substring("/pack/".length()).replaceFirst("\\.zip$", "");
            byte[] data = name.equals(draftPackSha) ? draftPack : name.equals(publishedPackSha) ? publishedPack : null;
            if (data == null || name.isEmpty()) { ex.sendResponseHeaders(404, -1); return; }
            ex.getResponseHeaders().set("Content-Type", "application/zip");
            ex.sendResponseHeaders(200, data.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(data); }
        } catch (IOException ignored) {
            // player left mid-download
        } finally {
            ex.close();
        }
    }

    private void sendPack(Player p, UUID id, String sha) {
        String host = !publicAddress.isEmpty() ? publicAddress.replaceFirst(":\\d+$", "") : lastHost.replaceFirst(":\\d+$", "");
        if (host.isEmpty() || sha.isEmpty()) return;
        String url = "http://" + host + ":" + port + "/pack/" + sha + ".zip";
        p.addResourcePack(id, url, HexFormat.of().parseHex(sha), "KaizerCore menu pictures", false);
    }

    /* ───────────── files ───────────── */

    private static byte[] fileBytes(JsonObject f) {
        if (f.has("base64") && !f.get("base64").isJsonNull()) {
            String b = f.get("base64").getAsString();
            int comma = b.startsWith("data:") ? b.indexOf(',') : -1;
            return Base64.getDecoder().decode(comma >= 0 ? b.substring(comma + 1) : b);
        }
        return (f.has("text") ? f.get("text").getAsString() : "").getBytes(StandardCharsets.UTF_8);
    }

    private static String safeRel(String rel) throws IOException {
        String r = rel.replace('\\', '/');
        if (r.startsWith("/") || r.contains("..") || r.isBlank()) throw new IOException("Bad file path " + rel);
        return r;
    }

    private static byte[] zip(JsonArray files) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bos)) {
            Set<String> seen = new HashSet<>();
            for (JsonElement e : files) {
                JsonObject f = e.getAsJsonObject();
                String rel = safeRel(f.get("path").getAsString());
                if (!seen.add(rel)) continue;
                z.putNextEntry(new ZipEntry(rel));
                z.write(fileBytes(f));
                z.closeEntry();
            }
        }
        return bos.toByteArray();
    }

    private int writeFiles(Path dir, JsonArray files) throws IOException {
        int n = 0;
        for (JsonElement e : files) {
            JsonObject f = e.getAsJsonObject();
            Path p = dir.resolve(safeRel(f.get("path").getAsString())).normalize();
            if (!p.startsWith(dir)) throw new IOException("Path outside the pack folder");
            writeAtomic(p, fileBytes(f));
            n++;
        }
        return n;
    }

    private static void writeAtomic(Path dest, byte[] data) throws IOException {
        Files.createDirectories(dest.getParent());
        if (Files.exists(dest) && java.util.Arrays.equals(Files.readAllBytes(dest), data)) return;
        Path tmp = dest.resolveSibling(dest.getFileName() + ".tmp");
        Files.write(tmp, data);
        try {
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, dest, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void copyToBackup(Path data, String rel, Path backup) throws IOException {
        Path src = data.resolve(rel);
        if (!Files.exists(src)) return;
        Path dst = backup.resolve(rel);
        Files.createDirectories(dst.getParent());
        Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
    }

    /** Keeps the newest KEEP_BACKUPS backup folders */
    private static void pruneBackups(Path dir) {
        try (var list = Files.list(dir)) {
            List<Path> all = list.filter(Files::isDirectory).sorted(Comparator.comparing(Path::getFileName).reversed()).toList();
            for (int i = KEEP_BACKUPS; i < all.size(); i++) {
                try (var walk = Files.walk(all.get(i))) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                }
            }
        } catch (IOException ignored) { /* nothing to prune */ }
    }

    private static String sha1(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void log(String action, String key, HttpExchange ex, String detail) {
        String line = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME) + " " + action + " key=" + key
                + " ip=" + ex.getRemoteAddress().getAddress().getHostAddress() + (detail.isEmpty() ? "" : " " + detail) + System.lineSeparator();
        try {
            Files.writeString(new File(plugin.getDataFolder(), "live-sync.log").toPath(), line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) { /* logging must never break a publish */ }
    }

    /* ───────────── folder watch (SFTP / panel uploads) ───────────── */

    private void startWatcher() {
        Path dataDir = new File(plugin.getDataFolder(), KaizerCorePlugin.GUI_DIR).toPath();   // gui/, gui/<ns>/, gui/<ns>/menus/, gui/menus/
        watcher = new Thread(() -> {
            try (WatchService ws = FileSystems.getDefault().newWatchService()) {
                Files.createDirectories(dataDir);
                watchTree(ws, dataDir, 0);
                plugin.getLogger().info("Live Sync is watching plugins/KaizerCore/gui/ (every GUI set's studio.yml and menus/) for uploaded files.");
                while (running && !Thread.currentThread().isInterrupted()) {
                    WatchKey k = ws.poll(1, TimeUnit.SECONDS);
                    if (k == null) continue;
                    boolean relevant = false, studio = false;
                    Path dir = (Path) k.watchable();
                    for (var ev : k.pollEvents()) {
                        String name = String.valueOf(ev.context());
                        Path child = dir.resolve(name);
                        if (ev.kind() == StandardWatchEventKinds.ENTRY_CREATE && Files.isDirectory(child)) {
                            // a new GUI set folder (or its menus/) uploaded: watch it too
                            int depth = dataDir.relativize(child).getNameCount();
                            if (depth <= 2) { watchTree(ws, child, depth); relevant = true; }
                            continue;
                        }
                        if (name.endsWith(".yml") || name.endsWith(".yaml")) {
                            if (name.equals("studio.yml")) { relevant = true; studio = true; }
                            else if (dir.getFileName() != null && dir.getFileName().toString().equals("menus")) relevant = true;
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
                        int count = plugin.reloadAll();
                        int n = plugin.java() == null ? 0 : plugin.java().refreshOpen(st);
                        if (plugin.dialogs() != null) n += plugin.dialogs().refreshOpen(st);
                        plugin.getLogger().info("Live Sync: menu files changed on disk — reloaded " + count + " menus, refreshed " + n + " open.");
                    });
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                plugin.getLogger().warning("Live Sync folder watch stopped: " + e.getMessage());
            }
        }, "KaizerCore-LiveSync-Watch");
        watcher.setDaemon(true);
        watcher.start();
    }

    /** Watches dir and its folders down to gui/&lt;ns&gt;/menus (depth 2 below gui/) */
    private static void watchTree(WatchService ws, Path dir, int depth) throws IOException {
        dir.register(ws, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_DELETE);
        if (depth >= 2) return;
        try (var s = Files.list(dir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                String n = p.getFileName().toString();
                if (Files.isDirectory(p) && !n.startsWith(".") && !n.equals("backups")) watchTree(ws, p, depth + 1);
            }
        }
    }

    /* ───────────── helpers ───────────── */

    /** Runs on the global region thread and waits for it (Paper / Folia) */
    private <T> T onMain(java.util.function.Supplier<T> work) throws IOException {
        CompletableFuture<T> f = new CompletableFuture<>();
        Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
            try { f.complete(work.get()); } catch (Throwable t) { f.completeExceptionally(t); }
        });
        try {
            return f.get(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IOException("The server did not answer in time: " + e.getMessage());
        }
    }

    private static byte[] readBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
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
}
