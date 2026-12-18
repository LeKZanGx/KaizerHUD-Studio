package kz.kaizercore;

import kz.kaizercore.api.KaizerCore;
import kz.kaizercore.api.addon.ActionHandler;
import kz.kaizercore.api.addon.ItemProvider;
import kz.kaizercore.api.addon.TooltipProvider;
import kz.kaizercore.api.addon.VarProvider;
import kz.kaizercore.api.event.MenuCloseEvent;
import kz.kaizercore.api.event.MenuOpenEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * KaizerCore: everything KaizerHUD Studio makes, in one plugin (was KaizerUI + KaizerMultiBar).
 * <ul>
 *   <li>Menus (GUI Studio): Java players see holograms and a cursor; Bedrock players get the same menu as a form.</li>
 *   <li>Bedrock HUD (HUD Studio): hud/hud.yml, sent as the title ({@link Hud}, {@link TitleChannel}).</li>
 *   <li>Bedrock HUD map: sent as the subtitle ({@link HudMap}).</li>
 * </ul>
 */
public final class KaizerCorePlugin extends JavaPlugin implements Listener {

    /** Every page of every GUI set, by "set:id" */
    private final Map<String, MenuDef> menus = new LinkedHashMap<>();
    /** Pages by their plain id (several when two sets use the same id) */
    private final Map<String, List<MenuDef>> menusById = new LinkedHashMap<>();
    /** GUI sets by namespace: each has its own studio.yml (font, cursor, camera, sounds) */
    private final Map<String, MenuDef.Studio> studios = new LinkedHashMap<>();
    private final Map<String, String> commandAliases = new LinkedHashMap<>();
    /** The first set's studio: used where no page is involved */
    private MenuDef.Studio studio;
    private JavaMenus javaMenus;
    private JavaDialogs javaDialogs;
    private BedrockMenus bedrock;
    private BedrockHudMenus bedrockHud;
    private io.papermc.paper.threadedregions.scheduler.ScheduledTask bedrockHudTicker;
    private DialogueManager dialogueManager;
    private BedrockTridentFix tridentFix;
    private BedrockMoreRows moreRows;
    private BedrockDisplayBridge displayBridge;
    private BedrockTextDisplayBridge textDisplayBridge;
    private BedrockModelBridge modelBridge;
    private BedrockElytraBridge elytraBridge;
    private BedrockTooltipBridge tooltipBridge;
    private ProxyLink proxyLink;
    private BedrockHex bedrockHex;
    private AuctionHook auctionHook;
    private CustomIconIndex customIcons;
    private LiveSync liveSync;
    private Hud hud;
    private HudMap hudMap;
    private JavaMinimap javaMinimap;
    private JavaHudMap javaHudMap;
    private Object mapExpansion;
    private TitleChannel channel;
    private KaizerCore api;
    private AddonRegistry addonRegistry;
    private AddonManager addonManager;
    private volatile boolean skriptHooked;
    private final SensitivityTracker sensitivity = new SensitivityTracker();
    private final Map<UUID, Deque<String>> navHistory = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, String>> customPlaceholders = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, String>> sessionVars = new ConcurrentHashMap<>();
    private final Map<UUID, PendingChatInput> pendingChatInputs = new ConcurrentHashMap<>();
    private final Map<UUID, Consumer<String>> pendingCustomChatInputs = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, String>> dynamicTexts = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, org.bukkit.inventory.ItemStack>> dynamicItems = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, Component>> dynamicTooltips = new ConcurrentHashMap<>();
    private final Map<UUID, String> bedrockOpenMenu = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> bedrockCache = new ConcurrentHashMap<>();
    private NamespacedKey fovKey, speedKey, hintKey;
    private UUID packId;

    // Cached config.yml hot-path values (refreshed in reloadAll)
    private volatile boolean cfgJavaRealMouse = true;
    private volatile boolean cfgFlipFacing;
    private volatile boolean cfgItemFlip;
    private volatile boolean cfgModels3d = true;
    private volatile double cfgOffsetY;
    private volatile String cfgLabelHoverColor = "#ffff55";
    private volatile long cfgClickCooldownMs = 150L;
    private volatile long cfgSneakExitHoldMs = 5000L;
    private volatile double cfgFullscreenFill = 0.94;
    private volatile double cfgDefaultFov = 70.0;
    private volatile boolean cfgHorseVehicle = true;
    private volatile boolean cfgLight3dModels = true;
    private volatile boolean cfgAutoSensitivity = true;
    private volatile boolean cfgPacketDisplays = true;
    private volatile boolean cfgHideActionBar = true;
    private volatile boolean cfgHideBossBars = true;
    private volatile boolean cfgHideScoreboard = true;
    private volatile boolean cfgBedrockFixThrownTridents = true;
    private volatile boolean cfgBedrockDynamicHud = true;
    private volatile boolean cfgBedrockMoreRows = true;
    private volatile boolean cfgBedrockDisplayBridge = true;
    private volatile boolean cfgBedrockAutoDetectConflicts = true;
    private volatile double cfgBedrockTridentYOffset = 2.55;
    private volatile double cfgBedrockTridentBackOffset = 0.85;
    private volatile boolean cfgBedrockTridentDebug = false;
    private volatile boolean cfgBedrockDisplayDebug = false;

    private static final Pattern MATH_EXPR = Pattern.compile("\\{([A-Za-z0-9_.\\-]+)\\s*([+\\-*/])\\s*([A-Za-z0-9_.\\-]+)\\}");
    private static final Pattern VAR_TOKEN = Pattern.compile("\\{([A-Za-z0-9_.\\-]+)\\}");
    private record PendingChatInput(MenuDef menu, MenuDef.Element element) {}

    /** HUD Studio's file (KaizerMultiBar called it config.yml), in its own folder so it never meets config.yml */
    static final String HUD_FILE = "hud/hud.yml";
    /**
     * GUI Studio's folder. Every GUI set has gui/&lt;namespace&gt;/studio.yml + gui/&lt;namespace&gt;/menus/;
     * STUDIO_FILE / MENUS_DIR are the older single-set layout, still read.
     */
    static final String GUI_DIR = "gui";
    static final String STUDIO_FILE = GUI_DIR + "/studio.yml";
    static final String MENUS_DIR = GUI_DIR + "/menus";

    /** the old plugins KaizerCore replaces: they use the same commands, placeholders and title channel */
    private static final List<String> REPLACES = List.of("KaizerUI", "KaizerMultiBar");

    /** Player data (FOV, toggles, cooldowns ...) keeps KaizerUI's namespace, so nothing is lost when moving over */
    static NamespacedKey key(String name) {
        return new NamespacedKey("kaizerui", name);
    }

    @Override
    public void onEnable() {
        for (String old : REPLACES) {
            if (getServer().getPluginManager().getPlugin(old) != null) {
                getLogger().severe(old + " is installed: KaizerCore replaces it. Remove " + old + "'s jar from plugins/ and restart"
                        + " (its settings, menus and HUD are copied into plugins/KaizerCore/ at the first start without it).");
                getServer().getPluginManager().disablePlugin(this);
                return;
            }
        }
        Migrate.fromOldPlugins(this);
        Migrate.minimapSettings(this);
        saveDefaultConfig();
        fovKey = KaizerCorePlugin.key("fov");
        speedKey = KaizerCorePlugin.key("speed");
        hintKey = KaizerCorePlugin.key("fov_hint");
        new File(getDataFolder(), GUI_DIR).mkdirs();
        addonRegistry = new AddonRegistry(this);
        addonManager = new AddonManager(this);
        reloadAll();
        UpdateCheck.start(this);

        javaMenus = new JavaMenus(this);
        getServer().getPluginManager().registerEvents(javaMenus, this);
        if (DialogCanvas.available()) {
            javaDialogs = new JavaDialogs(this);
            javaDialogs.register();
        }
        getServer().getPluginManager().registerEvents(this, this);
        if (CameraHook.available()) {
            CameraHook.init((uuid, yaw, pitch) -> {
                sensitivity.observe(uuid, pitch);
                if (javaMenus != null) javaMenus.onPacketRotation(uuid, yaw, pitch);
            });
        }
        // Geyser on a Velocity proxy: Geyser API work goes to KaizerProxy over a plugin channel
        if (!Bukkit.getPluginManager().isPluginEnabled("Geyser-Spigot") && getConfig().getBoolean("bedrock.proxy-link", true)) {
            proxyLink = ProxyLink.start(this);
        }
        if (Bukkit.getPluginManager().isPluginEnabled("floodgate") || Bukkit.getPluginManager().isPluginEnabled("Geyser-Spigot")
                || proxyLink != null) {
            bedrock = new BedrockMenus(this);
            bedrockHud = new BedrockHudMenus(this);
            bedrockHud.register();
            bedrockHudTicker = Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, t -> {
                if (bedrockHud != null) bedrockHud.refreshAll();
            }, 20L, 20L);
            GeyserPacks.warnDuplicates(this);
            if (bedrock.available()) {
                elytraBridge = new BedrockElytraBridge(this);
                elytraBridge.start();
                tooltipBridge = new BedrockTooltipBridge(this);
                tooltipBridge.start();
            }
            if (bedrock.available() && CameraHook.available()) {
                tridentFix = new BedrockTridentFix(this);
                tridentFix.start();
                moreRows = new BedrockMoreRows(this);
                moreRows.start();
                displayBridge = new BedrockDisplayBridge(this);
                displayBridge.start();
                textDisplayBridge = new BedrockTextDisplayBridge(this);
                textDisplayBridge.start();
                if (getConfig().getBoolean("bedrock.model-bridge", true)) {
                    modelBridge = new BedrockModelBridge(this);
                    modelBridge.start();
                } else {
                    getLogger().info("BedrockModelBridge disabled (bedrock.model-bridge: false).");
                }
            }
        }
        bedrockHex = new BedrockHex(this);
        bedrockHex.start();
        auctionHook = new AuctionHook(this);
        getServer().getPluginManager().registerEvents(auctionHook, this);
        customIcons = new CustomIconIndex(this);
        customIcons.reload();
        // Re-scan once after startup in case CraftEngine/ItemsAdder finishes writing its generated pack late
        Bukkit.getGlobalRegionScheduler().runDelayed(this, t -> {
            if (customIcons != null) customIcons.reload();
        }, 60L);
        dialogueManager = new DialogueManager(this);
        dialogueManager.start();
        getServer().getMessenger().registerOutgoingPluginChannel(this, "BungeeCord");

        api = new ApiImpl();
        KaizerCore.Holder.set(api);
        getServer().getServicesManager().register(KaizerCore.class, api, this, ServicePriority.Normal);

        try { java.nio.file.Files.createDirectories(addonManager.addonsDir()); } catch (Throwable ignored) {}
        if (getServer().getPluginManager().isPluginEnabled("Skript")) {
            try {
                skriptHooked = SkriptBridge.tryRegister(this);
            } catch (Throwable t) {
                getLogger().warning("Could not hook Skript: " + t.getMessage());
            }
        }
        // Load addons on tick 1 so every other plugin (Vault, Economy, etc.) is already enabled
        Bukkit.getGlobalRegionScheduler().runDelayed(this, t -> {
            if (addonManager == null) return;
            int loadedAddons = addonManager.loadAll();
            if (loadedAddons > 0) reloadMenusOnly();
        }, 1L);

        liveSync = new LiveSync(this);
        liveSync.start();

        CoreCommand cmd = new CoreCommand(this);
        for (String name : List.of("kcore", "kzbos")) {
            var pc = getCommand(name);
            if (pc != null) { pc.setExecutor(cmd); pc.setTabCompleter(cmd); }
        }

        hud = new Hud(this);
        hud.reload();
        hudMap = new HudMap(this);
        hudMap.reload();
        javaMinimap = new JavaMinimap(this, hudMap);
        javaMinimap.reload();
        javaHudMap = new JavaHudMap(this, hudMap);
        javaHudMap.reload();
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            try {
                mapExpansion = MapExpansion.add();
            } catch (Throwable t) {
                getLogger().warning("Could not add the %kaizercore_minimap_...% placeholders: " + t);
            }
        }
        channel = new TitleChannel(this, hud, hudMap);
        for (Player p : Bukkit.getOnlinePlayers()) channel.join(p);

        getLogger().info("Loaded " + menus.size() + " menus. Camera lock: "
                + (CameraHook.available() ? "on (PacketEvents)" : "off — install PacketEvents for a mouse cursor; the crosshair is used instead")
                + ". Displays: " + (PacketDisplays.enabled(this) ? "packet (0 server entities)" : "bukkit")
                + ". Bedrock: " + (bedrock != null && bedrock.available()
                        ? (proxyLink != null ? "on (Geyser on the proxy: install KaizerProxy there)" : "on") : "off (no Floodgate / Geyser)")
                + ". BedrockHex: " + (bedrockHex != null && bedrockHex.enabled() ? bedrockHex.engine().getMode().name() : "off")
                + ". HUD: " + (hud.enabled() ? "on" : "off (" + hud.offReason() + ")")
                + ". Dialogues: " + (dialogueManager != null ? dialogueManager.all().size() : 0)
                + ". Skript: " + (skriptHooked ? "on" : "off")
                + ". Minimap: " + (!hudMap.running() ? "off" : hudMap.inHud() ? "on (the HUD's Minimap element)" : "on (own pack, top-right)"));
    }

    @Override
    public void onDisable() {
        if (liveSync != null) liveSync.stop();
        if (channel != null) channel.stop();
        if (javaMinimap != null) javaMinimap.stop();
        if (javaHudMap != null) javaHudMap.stop();
        if (mapExpansion != null) {
            try { MapExpansion.remove(mapExpansion); } catch (Throwable ignored) {}
            mapExpansion = null;
        }
        if (hudMap != null) hudMap.stop();
        if (hud != null) hud.shutdown();
        if (addonManager != null) addonManager.unloadAll();
        if (addonRegistry != null) addonRegistry.clearAll();
        getServer().getServicesManager().unregisterAll(this);
        KaizerCore.Holder.set(null);
        api = null;
        if (javaMenus != null) javaMenus.closeAll();
        if (javaDialogs != null) javaDialogs.closeAll();
        if (bedrockHudTicker != null) { bedrockHudTicker.cancel(); bedrockHudTicker = null; }
        if (bedrockHud != null) { bedrockHud.closeAll(); bedrockHud = null; }
        if (dialogueManager != null) { dialogueManager.stop(); dialogueManager = null; }
        if (tridentFix != null) { tridentFix.stop(); tridentFix = null; }
        if (moreRows != null) { moreRows.stop(); moreRows = null; }
        if (displayBridge != null) { displayBridge.stop(); displayBridge = null; }
        if (textDisplayBridge != null) { textDisplayBridge.stop(); textDisplayBridge = null; }
        if (modelBridge != null) { modelBridge.stop(); modelBridge = null; }
        if (elytraBridge != null) { elytraBridge.stop(); elytraBridge = null; }
        if (tooltipBridge != null) { tooltipBridge.stop(); tooltipBridge = null; }
        if (bedrockHex != null) { bedrockHex.stop(); bedrockHex = null; }
        if (proxyLink != null) { proxyLink.stop(); proxyLink = null; }
        CameraHook.shutdown();
        navHistory.clear();
        customPlaceholders.clear();
        sessionVars.clear();
        pendingChatInputs.clear();
        pendingCustomChatInputs.clear();
        dynamicTexts.clear();
        dynamicItems.clear();
        dynamicTooltips.clear();
        bedrockOpenMenu.clear();
        bedrockCache.clear();
    }

    /** Reads config.yml, gui/studio.yml and gui/menus/*.yml. Returns the number of menus. */
    private void refreshConfigCache() {
        var c = getConfig();
        cfgJavaRealMouse = c.getBoolean("java.real-mouse", true);
        cfgFlipFacing = c.getBoolean("java.flip-facing", false);
        cfgItemFlip = c.getBoolean("java.item-flip", false);
        cfgModels3d = c.getBoolean("java.models-3d", true);
        cfgOffsetY = c.getDouble("java.offset-y", 0);
        cfgLabelHoverColor = c.getString("java.label-hover-color", "#ffff55");
        cfgClickCooldownMs = c.getLong("java.click-cooldown-ms", 150);
        cfgSneakExitHoldMs = Math.max(0L, Math.round(c.getDouble("java.sneak-exit-hold-seconds", 5.0) * 1000.0));
        cfgFullscreenFill = Math.max(0.5, Math.min(1.0, c.getDouble("java.fullscreen-fill", 0.94)));
        cfgDefaultFov = c.getDouble("java.default-fov", 70);
        cfgHorseVehicle = "horse".equalsIgnoreCase(c.getString("java.vehicle", "horse"));
        cfgLight3dModels = c.getBoolean("java.light-3d-models", true);
        cfgAutoSensitivity = c.getBoolean("java.auto-sensitivity", true);
        cfgPacketDisplays = c.getBoolean("java.packet-displays", true);
        cfgHideActionBar = c.getBoolean("java.hide-hud.action-bar", true);
        cfgHideBossBars = c.getBoolean("java.hide-hud.boss-bars", true);
        cfgHideScoreboard = c.getBoolean("java.hide-hud.scoreboard", true);
        cfgBedrockFixThrownTridents = c.getBoolean("bedrock.fix-thrown-tridents", true);
        cfgBedrockDynamicHud = c.getBoolean("bedrock.dynamic-hud", true);
        cfgBedrockMoreRows = c.getBoolean("bedrock.more-rows", true);
        cfgBedrockDisplayBridge = c.getBoolean("bedrock.display-bridge", true);
        cfgBedrockAutoDetectConflicts = c.getBoolean("bedrock.auto-detect-conflicts", true);
        cfgBedrockTridentYOffset = c.getDouble("bedrock.trident-y-offset", 2.55);
        cfgBedrockTridentBackOffset = c.getDouble("bedrock.trident-back-offset", 0.85);
        cfgBedrockTridentDebug = c.getBoolean("bedrock.trident-debug", false);
        cfgBedrockDisplayDebug = c.getBoolean("bedrock.display-debug", false);
    }

    int reloadAll() {
        ConfigUpdate.addMissing(this, Set.of());   // settings a newer jar brought, written into the old config.yml
        reloadConfig();
        refreshConfigCache();
        bedrockCache.clear();
        Texts.reset();
        Skins.clear();
        loadGuiSets();
        UseLimits.index(menus.values());
        String url = getConfig().getString("resource-pack.url", "");
        packId = url.isBlank() ? null : UUID.nameUUIDFromBytes(("kaizerui:" + url).getBytes(StandardCharsets.UTF_8));
        if (tridentFix != null) tridentFix.refreshAll();
        if (bedrockHex != null) bedrockHex.reload();
        if (auctionHook != null) auctionHook.resetProbe();
        if (customIcons != null) customIcons.reload();
        if (tooltipBridge != null) tooltipBridge.reload();
        if (dialogueManager != null) dialogueManager.reload();
        if (addonManager != null) addonManager.notifySoftReload();
        if (!cfgBedrockDynamicHud && bedrockHud != null) bedrockHud.closeAll();
        return menus.size();
    }

    void reloadMenusOnly() {
        loadGuiSets();
        UseLimits.index(menus.values());
    }

    /**
     * GUI sets: every folder gui/&lt;namespace&gt;/ with a studio.yml is one set (its pages in gui/&lt;namespace&gt;/menus/).
     * The older layout (gui/studio.yml + gui/menus/) is read as one more set, unless a folder set has the same namespace.
     */
    private void loadGuiSets() {
        menus.clear();
        menusById.clear();
        studios.clear();
        commandAliases.clear();
        File gui = new File(getDataFolder(), GUI_DIR);
        File[] dirs = gui.listFiles(f -> f.isDirectory() && !f.getName().equals("menus") && !f.getName().startsWith(".")
                && new File(f, "studio.yml").isFile());
        if (dirs != null) {
            Arrays.sort(dirs);
            for (File d : dirs) loadGuiSet(new File(d, "studio.yml"), new File(d, "menus"), GUI_DIR + "/" + d.getName() + "/");
        }
        File legacyStudio = new File(getDataFolder(), STUDIO_FILE);
        File legacyMenus = new File(getDataFolder(), MENUS_DIR);
        File[] legacyFiles = legacyMenus.listFiles((d, n) -> n.endsWith(".yml") || n.endsWith(".yaml"));
        if (legacyStudio.isFile() || (legacyFiles != null && legacyFiles.length > 0)) {
            MenuDef.Studio st = new MenuDef.Studio(YamlConfiguration.loadConfiguration(legacyStudio));
            if (studios.containsKey(st.namespace)) {
                getLogger().warning("gui/studio.yml + gui/menus/ are an older export of the GUI set '" + st.namespace
                        + "', which is now in gui/" + st.namespace + "/ — the old files are ignored: delete them.");
            } else {
                if (!legacyStudio.isFile()) getLogger().warning("gui/studio.yml is missing: export your menus from KaizerHUD Studio (GUI Studio) again");
                loadGuiSet(legacyStudio, legacyMenus, GUI_DIR + "/");
            }
        }
        studio = studios.isEmpty() ? new MenuDef.Studio(new YamlConfiguration()) : studios.values().iterator().next();
        if (studios.isEmpty()) getLogger().info("No GUI menus yet: export them from KaizerHUD Studio (GUI Studio) into plugins/KaizerCore/gui/");
        for (Map.Entry<String, List<MenuDef>> e : menusById.entrySet()) {
            if (e.getValue().size() < 2) continue;
            List<String> keys = new ArrayList<>();
            for (MenuDef m : e.getValue()) keys.add(m.key());
            getLogger().warning("Menu id '" + e.getKey() + "' is in more than one GUI set " + keys
                    + ": /kcore open " + e.getKey() + " opens " + keys.get(0) + " — use the full name (set:id) to pick one.");
        }
        if (studios.size() > 1) getLogger().info("GUI sets: " + String.join(", ", studios.keySet()));
    }

    private void loadGuiSet(File studioFile, File menusDir, String where) {
        MenuDef.Studio st = new MenuDef.Studio(YamlConfiguration.loadConfiguration(studioFile));
        if (studios.containsKey(st.namespace)) {
            getLogger().warning(where + "studio.yml uses the namespace '" + st.namespace + "' of another GUI set: skipped. Give every set its own namespace in GUI Studio.");
            return;
        }
        studios.put(st.namespace, st);
        File[] files = menusDir.listFiles((d, n) -> n.endsWith(".yml") || n.endsWith(".yaml"));
        if (files == null) return;
        Arrays.sort(files);
        for (File f : files) {
            try {
                MenuDef m = MenuDef.load(f);
                m.set = st.namespace;
                m.studio = st;
                menus.put(m.key().toLowerCase(Locale.ROOT), m);
                menusById.computeIfAbsent(m.id.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(m);
                if (!m.command.isEmpty()) {
                    String cmd = m.command.toLowerCase(Locale.ROOT);
                    if (commandAliases.containsKey(cmd)) {
                        getLogger().warning("/" + cmd + " is the command of both " + commandAliases.get(cmd) + " and " + m.key() + ": the first one keeps it.");
                    } else commandAliases.put(cmd, m.key());
                }
            } catch (Exception e) {
                getLogger().warning("Could not read " + where + "menus/" + f.getName() + ": " + e.getMessage());
            }
        }
    }

    /* ───────────── opening menus ───────────── */

    MenuDef menu(String id) { return menu(id, null); }

    /**
     * A page by "set:id" or plain id. A plain id that more than one set has gives the page of preferSet
     * (the set of the page the player is on), else the first one.
     */
    MenuDef menu(String id, String preferSet) {
        if (id == null) return null;
        String k = id.trim().toLowerCase(Locale.ROOT);
        MenuDef m = menus.get(k);
        if (m != null) return m;
        List<MenuDef> list = menusById.get(k);
        if (list == null || list.isEmpty()) return null;
        if (preferSet != null) for (MenuDef x : list) if (x.set.equals(preferSet)) return x;
        return list.get(0);
    }

    /** Live Sync testers (kaizerui.live) see the draft version of a menu when there is one */
    MenuDef menuFor(Player p, String id) { return menuFor(p, id, null); }

    MenuDef menuFor(Player p, String id, String preferSet) {
        if (id == null) return null;
        MenuDef m = menu(id, preferSet);
        if (p != null && liveSync != null && p.hasPermission("kaizerui.live")) {
            MenuDef d = liveSync.draft(m != null ? m.key() : id.trim().toLowerCase(Locale.ROOT), preferSet);
            if (d != null) return d;
        }
        return m;
    }

    Collection<MenuDef> menus() { return menus.values(); }

    /** The first GUI set's studio.yml (use {@link #studioOf(MenuDef)} for a page) */
    MenuDef.Studio studio() { return studio; }

    /** The studio.yml of the page's GUI set */
    MenuDef.Studio studioOf(MenuDef m) {
        if (m != null && m.studio != null) return m.studio;
        if (m != null) {
            MenuDef.Studio s = studios.get(m.set.isEmpty() ? m.titleNamespace() : m.set);
            if (s != null) return s;
        }
        return studio;
    }

    /** The studio.yml of a set, or null */
    MenuDef.Studio studioNamed(String namespace) { return namespace == null ? null : studios.get(namespace.toLowerCase(Locale.ROOT)); }

    Collection<MenuDef.Studio> studios() { return studios.values(); }

    JavaMenus java() { return javaMenus; }

    JavaDialogs dialogs() { return javaDialogs; }

    boolean javaRealMouse() { return cfgJavaRealMouse; }

    boolean javaMenuOpen(Player p) {
        return p != null && ((javaMenus != null && javaMenus.isOpen(p))
                || (javaDialogs != null && javaDialogs.isOpen(p)));
    }

    BedrockMenus bedrock() { return bedrock; }

    BedrockHudMenus bedrockHud() { return bedrockHud; }

    DialogueManager dialogueManager() { return dialogueManager; }

    BedrockHex bedrockHex() { return bedrockHex; }

    AuctionHook auctions() { return auctionHook; }

    CustomIconIndex customIcons() { return customIcons; }

    AddonRegistry addons() { return addonRegistry; }

    AddonManager addonManager() { return addonManager; }

    KaizerCore api() { return api; }

    boolean skriptHooked() { return skriptHooked; }

    void openCustomInput(Player p, String title, String initial, Consumer<String> onSubmit) {
        if (p == null || !p.isOnline() || onSubmit == null) return;
        Sched.entity(this, p, () -> {
            if (!p.isOnline()) return;
            if (isBedrock(p) && bedrock != null && bedrock.canSendForms()) {
                if (bedrockHud != null && bedrockHud.isOpen(p)) bedrockHud.pauseForInput(p);
                if (bedrock.openCustomInputForm(p, title, initial, onSubmit)) return;
            }
            if (!isBedrock(p) && javaDialogs != null && javaDialogs.supports(p)) {
                javaDialogs.openCustomInputDialog(p, title, initial, onSubmit);
                return;
            }
            pendingCustomChatInputs.put(p.getUniqueId(), onSubmit);
            String t = (title == null || title.isBlank()) ? "Input" : resolveText(p, title);
            p.sendMessage(Texts.component("&b" + t + " &7— type your answer in chat (or &fcancel&7):"));
        });
    }

    void refreshOpenForPlayer(Player p) {
        if (p == null || !p.isOnline()) return;
        if (isBedrock(p)) {
            if (bedrockHud != null && bedrockHud.isOpen(p)) bedrockHud.refresh(p);
        } else {
            if (javaDialogs != null && javaDialogs.isOpen(p)) javaDialogs.refresh(p);
            else if (javaMenus != null) {
                JavaSession s = javaMenus.session(p);
                if (s != null) s.refreshNow();
            }
        }
    }

    void openAuctionSellPrompt(Player p, MenuDef menu) {
        if (p == null || !p.isOnline() || menu == null) return;
        if (auctionHook == null || !auctionHook.available()) {
            p.sendMessage(Texts.component("&cPlugin zAuctionHouse is not installed."));
            Actions.playSound(p, "minecraft:entity.villager.no;0.9;1.0");
            if (isBedrock(p) && bedrockHud != null && bedrockHud.isOpen(p)) bedrockHud.rearm(p);
            else refreshOpenForPlayer(p);
            return;
        }
        org.bukkit.inventory.ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType().isAir()) {
            p.sendMessage(Texts.component("&cPlease hold an item in your main hand before clicking + SELL."));
            Actions.playSound(p, "minecraft:entity.villager.no;0.9;1.0");
            if (isBedrock(p) && bedrockHud != null && bedrockHud.isOpen(p)) bedrockHud.rearm(p);
            else refreshOpenForPlayer(p);
            return;
        }
        if (isBedrock(p) && bedrock != null && bedrock.canSendForms()) {
            if (bedrockHud != null) bedrockHud.pauseForInput(p);
            bedrock.openSellPriceForm(p, menu, hand);
        } else if (javaDialogs != null && javaDialogs.isOpen(p)) {
            javaDialogs.openSellPriceDialog(p, menu, hand);
        } else {
            p.sendMessage(Texts.component("&eType &f/ah sell <price> &eto list the item in your hand."));
        }
    }

    LiveSync liveSync() { return liveSync; }

    Hud hud() { return hud; }

    HudMap hudMap() { return hudMap; }

    TitleChannel channel() { return channel; }

    /** hud/hud.yml and the map settings again; every Bedrock HUD and map is sent again */
    void reloadHud() {
        if (hud == null) return;
        hud.reload();
        hudMap.reload();
        javaMinimap.reload();
        javaHudMap.reload();
        for (Player p : Bukkit.getOnlinePlayers()) channel.join(p);
        channel.refreshAll();
    }

    boolean isBedrock(Player p) {
        return p != null && isBedrock(p.getUniqueId());
    }

    boolean isBedrock(UUID id) {
        if (bedrock == null || id == null) return false;
        Boolean cached = bedrockCache.get(id);
        if (cached != null) return cached;
        boolean res = bedrock.isBedrock(id) || ProxyLink.isBedrock(id);
        bedrockCache.put(id, res);
        return res;
    }

    /** KaizerProxy linked (first hello): re-check what depends on the proxy's Geyser */
    void onProxyLinked() {
        Sched.global(this, () -> {
            if (displayBridge != null) displayBridge.onProxyLinked();
            if (modelBridge != null) modelBridge.onProxyLinked();
        });
    }

    /**
     * KaizerProxy said a player is (or is not) a Bedrock player. Without Floodgate on this server that answer
     * arrives a moment after the join, so what was sent at the join is sent again the Bedrock way.
     */
    void onProxyBedrock(UUID id, boolean isBedrockPlayer) {
        Boolean before = bedrockCache.remove(id);
        if (before != null && before == isBedrockPlayer) {
            bedrockCache.put(id, before);
            return;
        }
        Player p = Bukkit.getPlayer(id);
        if (p == null || !isBedrockPlayer) return;
        Sched.entity(this, p, () -> {
            if (!p.isOnline()) return;
            p.updateInventory();
            if (channel != null) channel.join(p);
        });
    }

    boolean bedrockFixThrownTridents() {
        return cfgBedrockFixThrownTridents;
    }

    boolean bedrockMoreRows() {
        return cfgBedrockMoreRows;
    }

    boolean bedrockDisplayBridge() {
        return cfgBedrockDisplayBridge;
    }

    boolean isSuppressedNativeDisplayModel(String itemModel) {
        return modelBridge != null && modelBridge.isSuppressedDisplayItemModel(itemModel);
    }

    boolean bedrockAutoDetectConflicts() {
        return cfgBedrockAutoDetectConflicts;
    }

    double bedrockTridentYOffset() {
        return cfgBedrockTridentYOffset;
    }

    double bedrockTridentBackOffset() {
        return cfgBedrockTridentBackOffset;
    }

    boolean bedrockTridentDebug() {
        return cfgBedrockTridentDebug;
    }

    boolean bedrockDisplayDebug() {
        return cfgBedrockDisplayDebug;
    }

    void setBedrockTridentOffsets(double yOffset, double backOffset, boolean debug) {
        cfgBedrockTridentYOffset = yOffset;
        cfgBedrockTridentBackOffset = backOffset;
        cfgBedrockTridentDebug = debug;
        getConfig().set("bedrock.trident-y-offset", yOffset);
        getConfig().set("bedrock.trident-back-offset", backOffset);
        getConfig().set("bedrock.trident-debug", debug);
        saveConfig();
        if (tridentFix != null) tridentFix.refreshAll();
    }

    BedrockTridentFix tridentFix() {
        return tridentFix;
    }

    BedrockDisplayBridge displayBridge() {
        return displayBridge;
    }

    /** Opens a menu for the player (any thread). */
    void open(Player p, MenuDef menu) {
        open(p, menu, true);
    }

    void open(Player p, MenuDef menu, boolean resetHistory) {
        open(p, menu, resetHistory, null);
    }

    void open(Player p, MenuDef menu, boolean resetHistory, Map<String, String> extraPlaceholders) {
        pendingChatInputs.remove(p.getUniqueId());
        if (extraPlaceholders != null && !extraPlaceholders.isEmpty()) {
            Map<String, String> map = customPlaceholders.computeIfAbsent(p.getUniqueId(), k -> new ConcurrentHashMap<>());
            extraPlaceholders.forEach((k, v) -> {
                if (k != null && v != null) map.put(k, v);
            });
        }
        Sched.entity(this, p, () -> {
            if (!p.isOnline()) return;
            if (resetHistory && !javaMenuOpen(p)) clearHistory(p.getUniqueId());
            initMenuVarDefaults(p, menu);
            if (isBedrock(p)) {
                openBedrock(p, menu);
            } else if (getConfig().getBoolean("java.enabled", true)) {
                if (javaDialogs != null && cfgJavaRealMouse && menu.isMouse(studioOf(menu)) && javaDialogs.supports(p)) {
                    javaMenus.pauseForInput(p);
                    javaDialogs.open(p, menu);
                } else {
                    if (javaDialogs != null) javaDialogs.forget(p);
                    javaMenus.open(p, menu);
                }
            }
        });
    }

    void initMenuVarDefaults(Player p, MenuDef m) {
        if (p == null || m == null) return;
        Map<String, String> vars = sessionVars.computeIfAbsent(p.getUniqueId(), k -> new ConcurrentHashMap<>());
        m.vars.forEach(vars::putIfAbsent);
        for (MenuDef.Element e : m.elements) {
            if ((e.type == MenuDef.Type.INPUT || e.type == MenuDef.Type.CONTROL) && e.varName != null && !e.varName.isEmpty()) {
                String kept = e.controlRemember ? rememberedChoice(p, e.varName) : null;
                vars.putIfAbsent(e.varName, kept != null ? kept : (e.defaultValue != null ? e.defaultValue : "1"));
            }
            if (e.type == MenuDef.Type.BUTTON && e.isToggle() && !e.toggleVar.isEmpty()) {
                boolean on = getToggle(p, e);
                vars.put(e.toggleVar, on ? "true" : "false");
                vars.put(e.toggleVar + "_state", on ? "ON" : "OFF");
            }
        }
    }

    private NamespacedKey toggleKey(String varName) {
        String clean = String.valueOf(varName == null ? "" : varName).trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]+", "_");
        if (clean.isEmpty()) clean = "flag";
        return KaizerCorePlugin.key("tg_" + clean);
    }

    boolean getToggle(Player p, MenuDef.Element e) {
        if (e == null) return true;
        if (!e.togglePapi.isEmpty() && p != null) {
            String res = resolveText(p, e.togglePapi).trim();
            if (!res.equals(e.togglePapi)) {
                return e.toggleOnValue.isEmpty()
                        ? ConditionEval.matchBoolOrPositive(res)
                        : ConditionEval.matchValue(res, e.toggleOnValue);
            }
        }
        return getToggle(p, e.toggleVar, e.toggleDefault);
    }

    boolean getToggle(Player p, String varName, boolean def) {
        if (p == null || varName == null || varName.isBlank()) return def;
        Byte stored = p.getPersistentDataContainer().get(toggleKey(varName), PersistentDataType.BYTE);
        return stored == null ? def : stored != 0;
    }

    void setToggle(Player p, String varName, boolean on) {
        if (p == null || varName == null || varName.isBlank()) return;
        String v = varName.trim();
        p.getPersistentDataContainer().set(toggleKey(v), PersistentDataType.BYTE, (byte) (on ? 1 : 0));
        setSessionVar(p.getUniqueId(), v, on ? "true" : "false");
        setSessionVar(p.getUniqueId(), v + "_state", on ? "ON" : "OFF");
    }

    boolean flipToggle(Player p, String varName, boolean def) {
        boolean next = !getToggle(p, varName, def);
        setToggle(p, varName, next);
        return next;
    }

    /* choices made with inline controls (sliders, switches…) that are kept on the player */

    private NamespacedKey choiceKey(String varName) {
        String clean = String.valueOf(varName == null ? "" : varName).trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]+", "_");
        return KaizerCorePlugin.key("cv_" + (clean.isEmpty() ? "value" : clean));
    }

    String rememberedChoice(Player p, String varName) {
        if (p == null || varName == null || varName.isBlank()) return null;
        return p.getPersistentDataContainer().get(choiceKey(varName), PersistentDataType.STRING);
    }

    /** The player changed an inline control: its variable, and (with "remember") the copy kept on the player. */
    void setControlValue(Player p, MenuDef.Element e, String value) {
        if (p == null || e == null || e.varName == null || e.varName.isEmpty()) return;
        setSessionVar(p.getUniqueId(), e.varName, value);
        if (e.controlRemember) p.getPersistentDataContainer().set(choiceKey(e.varName), PersistentDataType.STRING, value);
    }

    /** Kept choices marked "apply on join" run their actions again (a relog or a death undoes effects, own time and weather). */
    private void applyRememberedSoon(Player p, long ticks) {
        Sched.entityLater(this, p, ticks, () -> {
            if (!p.isOnline() || p.isDead()) return;
            Set<String> done = new java.util.HashSet<>();
            for (MenuDef m : new ArrayList<>(menus.values())) {
                for (MenuDef.Element e : m.elements) {
                    if (!e.controlOnJoin || e.type != MenuDef.Type.CONTROL || done.contains(e.varName)) continue;
                    String kept = rememberedChoice(p, e.varName);
                    if (kept == null) continue;
                    done.add(e.varName);
                    boolean hadVar = getSessionVar(p.getUniqueId(), e.varName, null) != null;
                    if (!hadVar) setSessionVar(p.getUniqueId(), e.varName, kept);
                    Actions.reapply(this, p, m, e, kept);
                    if (!hadVar) setSessionVar(p.getUniqueId(), e.varName, null);
                }
            }
        });
    }

    void setSessionVar(UUID id, String key, String value) {
        if (id == null || key == null || key.isBlank()) return;
        Map<String, String> vars = sessionVars.computeIfAbsent(id, k -> new ConcurrentHashMap<>());
        if (value == null) vars.remove(key.trim());
        else vars.put(key.trim(), value);
    }

    String getSessionVar(UUID id, String key, String def) {
        if (id == null || key == null || key.isBlank()) return def;
        String k = key.trim();
        if (k.startsWith("ah_") && auctionHook != null) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                String av = auctionHook.resolveVar(p, k);
                if (av != null) return av;
            }
        }
        Map<String, String> vars = sessionVars.get(id);
        if (vars == null) return def;
        return vars.getOrDefault(k, def);
    }

    void clearSessionVars(UUID id) {
        if (id != null) sessionVars.remove(id);
    }

    void openInputPrompt(Player p, MenuDef menu, MenuDef.Element inputEl) {
        if (p == null || menu == null || inputEl == null) return;
        if (isBedrock(p) && bedrock != null && bedrock.available()) {
            bedrock.openInputForm(p, menu, inputEl);
        } else {
            beginJavaChatInput(p, menu, inputEl);
        }
    }

    void beginJavaChatInput(Player p, MenuDef menu, MenuDef.Element inputEl) {
        if (p == null || !p.isOnline() || menu == null || inputEl == null) return;
        if (javaMenus != null) javaMenus.pauseForInput(p);
        if (javaDialogs != null) javaDialogs.forget(p);
        pendingChatInputs.put(p.getUniqueId(), new PendingChatInput(menu, inputEl));
        String title = resolveText(p, inputEl.promptTitle != null && !inputEl.promptTitle.isBlank() ? inputEl.promptTitle : ("Enter " + inputEl.varName));
        String hint = "text".equals(inputEl.inputType)
                ? "&7(Type in chat, or &ccancel &7to go back)"
                : "&7(" + formatNumber(inputEl.inputMin) + " - " + formatNumber(inputEl.inputMax) + ", or type &ccancel&7)";
        p.sendMessage(Texts.component("&b[KaizerCore] &f" + title + " " + hint));
    }

    static String formatNumber(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-9) return Long.toString(Math.round(v));
        DecimalFormat df = new DecimalFormat("0.##", DecimalFormatSymbols.getInstance(Locale.US));
        return df.format(v);
    }

    private static Double lookupNumber(String token, Map<String, String> vars, Map<String, String> ph) {
        String s = null;
        if (vars != null && vars.containsKey(token)) s = vars.get(token);
        else if (ph != null && ph.containsKey(token)) s = ph.get(token);
        if (s == null) s = token;
        try {
            return Double.parseDouble(s.trim().replace(",", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    boolean fireOpenEvent(Player p, MenuDef m, boolean isBedrock) {
        Map<String, String> ph = customPlaceholders.computeIfAbsent(p.getUniqueId(), k -> new ConcurrentHashMap<>());
        MenuOpenEvent ev = new MenuOpenEvent(p, m.id, isBedrock, ph);
        getServer().getPluginManager().callEvent(ev);
        return !ev.isCancelled();
    }

    void fireCloseEvent(Player p, String menuId, MenuCloseEvent.Reason reason, boolean isBedrock) {
        getServer().getPluginManager().callEvent(new MenuCloseEvent(p, menuId, reason, isBedrock));
    }

    String resolveText(Player p, String raw) {
        if (raw == null || raw.isEmpty()) return "";
        Map<String, String> ph = p == null ? null : customPlaceholders.get(p.getUniqueId());
        boolean hasBrace = raw.indexOf('{') >= 0;
        boolean hasPct = raw.indexOf('%') >= 0;
        if (!hasBrace && !hasPct && (ph == null || ph.isEmpty())) return raw;

        String out = hasBrace ? UseLimits.fill(this, p, raw) : raw;
        Map<String, String> vars = p == null ? null : sessionVars.get(p.getUniqueId());
        for (int pass = 0; pass < 2; pass++) {
            String before = out;
            if (ph != null && !ph.isEmpty()) {
                for (Map.Entry<String, String> en : ph.entrySet()) {
                    String k = en.getKey(), v = en.getValue();
                    if (k == null || v == null) continue;
                    boolean matched = false;
                    if (!k.startsWith("%") && !k.endsWith("%") && out.indexOf('%') >= 0) {
                        String pk = "%" + k + "%";
                        if (out.contains(pk)) { out = out.replace(pk, v); matched = true; }
                    }
                    if (!k.startsWith("{") && !k.endsWith("}") && out.indexOf('{') >= 0) {
                        String bk = "{" + k + "}";
                        if (out.contains(bk)) { out = out.replace(bk, v); matched = true; }
                    }
                    if (!matched && out.contains(k)) out = out.replace(k, v);
                }
            }
            if (out.indexOf('{') >= 0 && ((vars != null && !vars.isEmpty())
                    || (p != null && auctionHook != null && out.contains("{ah_"))
                    || (p != null && addonRegistry != null && addonRegistry.hasVarProviders()))) {
                Matcher vm = VAR_TOKEN.matcher(out);
                if (vm.find()) {
                    StringBuilder sb = new StringBuilder(out.length() + 16);
                    do {
                        String key = vm.group(1);
                        String val = null;
                        if (p != null && auctionHook != null && key.startsWith("ah_")) {
                            val = auctionHook.resolveVar(p, key);
                        }
                        if (val == null && p != null && addonRegistry != null && addonRegistry.hasVarProviders()) {
                            val = addonRegistry.resolveVar(p, key);
                        }
                        if (val == null && vars != null) {
                            val = vars.get(key);
                        }
                        vm.appendReplacement(sb, val != null ? Matcher.quoteReplacement(val) : Matcher.quoteReplacement(vm.group(0)));
                    } while (vm.find());
                    vm.appendTail(sb);
                    out = sb.toString();
                }
            }
            if (out.indexOf('{') >= 0) {
                Matcher mm = MATH_EXPR.matcher(out);
                if (mm.find()) {
                    StringBuilder sb = new StringBuilder(out.length() + 16);
                    do {
                        Double a = lookupNumber(mm.group(1), vars, ph);
                        Double b = lookupNumber(mm.group(3), vars, ph);
                        if (a != null && b != null) {
                            double res = switch (mm.group(2)) {
                                case "+" -> a + b;
                                case "-" -> a - b;
                                case "*" -> a * b;
                                case "/" -> b == 0 ? 0 : a / b;
                                default -> 0;
                            };
                            mm.appendReplacement(sb, Matcher.quoteReplacement(formatNumber(res)));
                        } else {
                            mm.appendReplacement(sb, Matcher.quoteReplacement(mm.group(0)));
                        }
                    } while (mm.find());
                    mm.appendTail(sb);
                    out = sb.toString();
                }
            }
            if (out.equals(before)) break;
        }
        if (p != null && out.indexOf('{') >= 0) out = Homes.tokens(p, out);
        if (out.indexOf('%') >= 0) out = Texts.papi(p, out);
        return out.indexOf('{') >= 0 ? TextTokens.apply(out) : out;
    }

    String dynamicText(Player p, String elementId) {
        Map<String, String> map = dynamicTexts.get(p.getUniqueId());
        return map == null ? null : map.get(elementId);
    }

    ItemStack dynamicItem(Player p, String elementId) {
        Map<String, ItemStack> map = dynamicItems.get(p.getUniqueId());
        ItemStack s = map == null ? null : map.get(elementId);
        return s == null ? null : s.clone();
    }

    Component dynamicTooltip(Player p, String elementId) {
        if (p == null || elementId == null) return null;
        Map<String, Component> map = dynamicTooltips.get(p.getUniqueId());
        return map == null ? null : map.get(elementId);
    }

    void setBedrockMenu(UUID id, String menuId) {
        if (id == null) return;
        if (menuId == null) bedrockOpenMenu.remove(id);
        else bedrockOpenMenu.put(id, menuId);
    }

    void clearBedrockSession(UUID id) {
        if (id == null) return;
        bedrockOpenMenu.remove(id);
        clearHistory(id);
        clearSessionVars(id);
        clearPlayerOverrides(id);
        if (auctionHook != null) auctionHook.clearPlayer(id);
    }

    void clearPlayerOverrides(UUID id) {
        if (id == null) return;
        customPlaceholders.remove(id);
        dynamicTexts.remove(id);
        dynamicItems.remove(id);
        dynamicTooltips.remove(id);
    }

    void pushHistory(UUID id, String fromMenuId) {
        if (id == null || fromMenuId == null || fromMenuId.isBlank()) return;
        Deque<String> stack = navHistory.computeIfAbsent(id, k -> new ArrayDeque<>());
        synchronized (stack) {
            if (fromMenuId.equals(stack.peekFirst())) return;
            while (stack.size() >= 16) stack.removeLast();
            stack.addFirst(fromMenuId);
        }
    }

    String popHistory(UUID id) {
        if (id == null) return null;
        Deque<String> stack = navHistory.get(id);
        if (stack == null) return null;
        synchronized (stack) {
            return stack.pollFirst();
        }
    }

    void clearHistory(UUID id) {
        if (id != null) navHistory.remove(id);
    }

    SensitivityTracker sensitivity() { return sensitivity; }

    void openBedrock(Player p, MenuDef menu) {
        if (p == null || !p.isOnline() || menu == null) return;
        if (!getConfig().getBoolean("bedrock.enabled", true)) return;
        if (cfgBedrockDynamicHud && bedrockHud != null && bedrockHud.supports(menu)) {
            bedrockHud.open(p, menu);
        } else {
            if (bedrockHud != null) bedrockHud.close(p);
            if (bedrock != null) bedrock.open(p, menu);
        }
    }

    void close(Player p) {
        Sched.entity(this, p, () -> {
            javaMenus.close(p);
            if (javaDialogs != null) javaDialogs.close(p);
            if (bedrockHud != null) bedrockHud.close(p);
        });
    }

    /* ───────────── settings ───────────── */

    double fovOf(Player p) {
        Double v = p.getPersistentDataContainer().get(fovKey, PersistentDataType.DOUBLE);
        return v != null ? v : cfgDefaultFov;
    }

    void setFov(Player p, double fov) { p.getPersistentDataContainer().set(fovKey, PersistentDataType.DOUBLE, fov); }

    void clearFov(Player p) { p.getPersistentDataContainer().remove(fovKey); }

    double speedOf(Player p) {
        Double v = p.getPersistentDataContainer().get(speedKey, PersistentDataType.DOUBLE);
        return v != null ? v : 1.0;
    }

    void setSpeed(Player p, double speed) { p.getPersistentDataContainer().set(speedKey, PersistentDataType.DOUBLE, speed); }

    boolean flipFacing() { return cfgFlipFacing; }
    /** Items (ItemDisplay) seen from behind in game? turn them around */
    boolean itemFlip() { return cfgItemFlip; }
    /** Player Model: real 3D player (Mannequin, 1.21.9+) when the menu asks for it */
    boolean models3d() { return cfgModels3d; }

    double offsetY() { return cfgOffsetY; }

    String labelHoverColor() { return cfgLabelHoverColor; }

    long clickCooldownMs() { return cfgClickCooldownMs; }

    long sneakExitHoldMs() { return cfgSneakExitHoldMs; }

    /** Share of the screen height a full-screen menu uses */
    double fullscreenFill() { return cfgFullscreenFill; }

    boolean hasOwnFov(Player p) { return p.getPersistentDataContainer().has(fovKey, PersistentDataType.DOUBLE); }

    /** Tells a player once that menus are sized for a FOV they can change */
    void fovHintOnce(Player p) {
        if (hasOwnFov(p) || p.getPersistentDataContainer().has(hintKey, PersistentDataType.BYTE)) return;
        p.getPersistentDataContainer().set(hintKey, PersistentDataType.BYTE, (byte) 1);
        p.sendMessage(msg("fov-hint", "%fov%", String.valueOf((int) fovOf(p))));
    }

    /** Ride an invisible horse (blocks the E key) instead of a display entity */
    boolean horseVehicle() { return cfgHorseVehicle; }

    boolean light3dModels() { return cfgLight3dModels; }

    boolean autoSensitivity() { return cfgAutoSensitivity; }

    boolean packetDisplays() { return cfgPacketDisplays; }

    boolean hideActionBar() { return cfgHideActionBar; }

    boolean hideBossBars() { return cfgHideBossBars; }

    boolean hideScoreboard() { return cfgHideScoreboard; }

    Component msg(String key, String... pairs) {
        String s = getConfig().getString("messages." + key, key);
        for (int i = 0; i + 1 < pairs.length; i += 2) s = s.replace(pairs[i], pairs[i + 1]);
        return Texts.component(getConfig().getString("messages.prefix", "") + s);
    }

    /* ───────────── menu commands (/shop …) and resource pack ───────────── */

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        String msg = e.getMessage();
        if (msg.length() < 2) return;
        String label = msg.substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        String id = commandAliases.get(label);
        if (id == null) return;
        MenuDef m = menuFor(e.getPlayer(), id);
        if (m == null) return;
        e.setCancelled(true);
        if (!e.getPlayer().hasPermission("kaizerui.use")) { e.getPlayer().sendMessage(msg("no-permission")); return; }
        open(e.getPlayer(), m);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (proxyLink != null) proxyLink.onJoin(e.getPlayer());
        if (liveSync != null) liveSync.onJoin(e.getPlayer());
        if (channel != null) channel.join(e.getPlayer());
        applyRememberedSoon(e.getPlayer(), 40);
        String url = getConfig().getString("resource-pack.url", "");
        if (url.isBlank() || packId == null) return;
        Player p = e.getPlayer();
        Sched.entityLater(this, p, 20, () -> {
            if (!p.isOnline() || isBedrock(p)) return;
            byte[] hash = null;
            String sha1 = getConfig().getString("resource-pack.sha1", "").trim();
            if (sha1.length() == 40) {
                try { hash = HexFormat.of().parseHex(sha1); } catch (IllegalArgumentException ignored) { /* bad hash: send without */ }
            }
            p.addResourcePack(packId, url, hash, getConfig().getString("resource-pack.prompt", ""),
                    getConfig().getBoolean("resource-pack.required", false));
        });
    }

    @EventHandler
    public void onQuitCleanup(org.bukkit.event.player.PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        pendingChatInputs.remove(id);
        pendingCustomChatInputs.remove(id);
        sensitivity.forget(id);
        CameraHook.forget(id);
        clearHistory(id);
        clearSessionVars(id);
        bedrockOpenMenu.remove(id);
        bedrockCache.remove(id);
        if (proxyLink != null) proxyLink.onQuit(id);
        clearPlayerOverrides(id);
        if (channel != null) channel.quit(id);
        Homes.forget(id);
        if (javaHudMap != null) javaHudMap.forget(id);
        if (hudMap != null) { hudMap.forgetViews(id); hudMap.forgetHomes(id); }
        if (hud != null) hud.forget(id);
        if (auctionHook != null) auctionHook.clearPlayer(id);
    }

    /** the client may have rebuilt its HUD: send the HUD and the map again */
    @EventHandler
    public void onRespawn(org.bukkit.event.player.PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        applyRememberedSoon(p, 10);
        if (channel == null) return;
        channel.refresh(p);
        // a tick later, on the new body: a fresh task (the old one can end with the death)
        Sched.entityLater(this, p, 2, () -> { if (p.isOnline() && channel != null) channel.restart(p); });
    }

    @EventHandler
    public void onWorldChange(org.bukkit.event.player.PlayerChangedWorldEvent e) {
        if (channel != null) channel.refresh(e.getPlayer());
    }

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.LOWEST)
    public void onChatInput(org.bukkit.event.player.AsyncPlayerChatEvent e) {
        Player p = e.getPlayer();
        Consumer<String> customCb = pendingCustomChatInputs.remove(p.getUniqueId());
        if (customCb != null) {
            e.setCancelled(true);
            String msg = e.getMessage().trim();
            if ("cancel".equalsIgnoreCase(msg) || "-cancel".equalsIgnoreCase(msg)) return;
            Sched.entity(this, p, () -> {
                if (!p.isOnline()) return;
                try { customCb.accept(msg); }
                catch (Throwable t) { getLogger().warning("openInput callback error: " + t.getMessage()); }
            });
            return;
        }
        PendingChatInput pending = pendingChatInputs.get(p.getUniqueId());
        if (pending == null) return;
        e.setCancelled(true);
        String msg = e.getMessage().trim();
        Sched.entity(this, p, () -> {
            if (!p.isOnline()) {
                pendingChatInputs.remove(p.getUniqueId());
                return;
            }
            PendingChatInput cur = pendingChatInputs.get(p.getUniqueId());
            if (cur == null) return;
            if ("cancel".equalsIgnoreCase(msg) || "-cancel".equalsIgnoreCase(msg)) {
                pendingChatInputs.remove(p.getUniqueId());
                open(p, cur.menu(), false);
                return;
            }
            MenuDef.Element el = cur.element();
            if (!applyJavaInputValue(p, cur.menu(), el, msg, false)) return;
            pendingChatInputs.remove(p.getUniqueId());
        });
    }

    /**
     * Shared Java input validator & applier used by both chat input prompts and native Real mouse dialog inputs.
     * Returns false only if validation failed (chat mode asks the player to re-type; dialog mode reopens the page).
     */
    boolean applyJavaInputValue(Player p, MenuDef menu, MenuDef.Element el, String rawInput, boolean fromDialog) {
        String msg = rawInput == null ? "" : rawInput.trim();
        String finalVal = msg;
        if (!"text".equals(el.inputType)) {
            try {
                double n = Double.parseDouble(msg.replace(",", ""));
                n = Math.max(el.inputMin, Math.min(el.inputMax, n));
                finalVal = formatNumber(n);
            } catch (NumberFormatException ex) {
                p.sendMessage(Texts.component("&cPlease enter a valid number (" + formatNumber(el.inputMin) + " - " + formatNumber(el.inputMax) + ")" + (fromDialog ? "." : ", or type &fcancel&c.")));
                if (fromDialog) open(p, menu, false);
                return false;
            }
        }
        setSessionVar(p.getUniqueId(), el.varName, finalVal);
        Actions.playSound(p, studioOf(menu) != null ? studioOf(menu).clickSound : "");
        if (el.actions != null && !el.actions.isEmpty()) {
            Actions.After after = Actions.run(this, p, menu, el, false);
            if (after == Actions.After.STAY) open(p, menu, false);
            else if (after == Actions.After.CLOSE && fromDialog && javaDialogs != null) javaDialogs.close(p, MenuCloseEvent.Reason.BUTTON_CLOSE);
        } else {
            open(p, menu, false);
        }
        return true;
    }

    private final class ApiImpl implements KaizerCore {
        @Override
        public boolean open(Player player, String menuId) {
            return open(player, menuId, null);
        }

        @Override
        public boolean open(Player player, String menuId, Map<String, String> placeholders) {
            if (player == null || menuId == null) return false;
            MenuDef m = menu(menuId);
            if (m == null) return false;
            KaizerCorePlugin.this.open(player, m, true, placeholders);
            return true;
        }

        @Override
        public void close(Player player) {
            if (player != null) KaizerCorePlugin.this.close(player);
        }

        @Override
        public boolean isOpen(Player player) {
            if (player == null) return false;
            return javaMenuOpen(player) || bedrockOpenMenu.containsKey(player.getUniqueId());
        }

        @Override
        public String currentMenuId(Player player) {
            if (player == null) return null;
            JavaSession s = javaMenus.session(player);
            if (s != null && !s.closed) return s.menu.id;
            if (javaDialogs != null) {
                String dm = javaDialogs.currentMenuId(player);
                if (dm != null) return dm;
            }
            return bedrockOpenMenu.get(player.getUniqueId());
        }

        @Override
        public boolean isBedrock(Player player) {
            return KaizerCorePlugin.this.isBedrock(player);
        }

        @Override
        public Set<String> menuIds() {
            Set<String> out = new LinkedHashSet<>();
            for (MenuDef m : menus.values()) out.add(m.id);
            return Collections.unmodifiableSet(out);
        }

        @Override
        public boolean hasMenu(String menuId) {
            return menu(menuId) != null;
        }

        @Override
        public void refresh(Player player) {
            if (player == null || !player.isOnline()) return;
            Sched.entity(KaizerCorePlugin.this, player, () -> {
                JavaSession s = javaMenus.session(player);
                if (s != null && !s.closed) {
                    s.refreshNow();
                    return;
                }
                if (javaDialogs != null && javaDialogs.isOpen(player)) {
                    javaDialogs.refresh(player);
                    return;
                }
                if (bedrockHud != null && bedrockHud.isOpen(player)) {
                    bedrockHud.refresh(player);
                    return;
                }
                String bm = bedrockOpenMenu.get(player.getUniqueId());
                MenuDef m = menu(bm);
                if (m != null && isBedrock(player)) openBedrock(player, m);
            });
        }

        @Override
        public void setPlaceholder(Player player, String key, String value) {
            if (player == null || key == null) return;
            Map<String, String> map = customPlaceholders.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>());
            if (value == null) map.remove(key);
            else map.put(key, value);
        }

        @Override
        public String getPlaceholder(Player player, String key) {
            if (player == null || key == null) return null;
            Map<String, String> map = customPlaceholders.get(player.getUniqueId());
            return map == null ? null : map.get(key);
        }

        @Override
        public void clearPlaceholders(Player player) {
            if (player != null) customPlaceholders.remove(player.getUniqueId());
        }

        @Override
        public void setDynamicText(Player player, String elementId, String text) {
            if (player == null || elementId == null) return;
            Map<String, String> map = dynamicTexts.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>());
            if (text == null) map.remove(elementId);
            else map.put(elementId, text);
        }

        @Override
        public void setDynamicItem(Player player, String elementId, ItemStack item) {
            if (player == null || elementId == null) return;
            Map<String, ItemStack> map = dynamicItems.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>());
            if (item == null) map.remove(elementId);
            else map.put(elementId, item.clone());
        }

        @Override
        public void setDynamicTooltip(Player player, String elementId, Component tooltip) {
            if (player == null || elementId == null) return;
            Map<String, Component> map = dynamicTooltips.computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>());
            if (tooltip == null) map.remove(elementId);
            else map.put(elementId, tooltip);
        }

        @Override
        public void setDynamicTooltip(Player player, String elementId, String text) {
            if (player == null || elementId == null) return;
            if (text == null || text.isBlank()) {
                Map<String, Component> map = dynamicTooltips.get(player.getUniqueId());
                if (map != null) map.remove(elementId);
                return;
            }
            setDynamicTooltip(player, elementId, Texts.component(resolveText(player, text)));
        }

        @Override
        public void clearDynamicOverrides(Player player) {
            if (player == null) return;
            dynamicTexts.remove(player.getUniqueId());
            dynamicItems.remove(player.getUniqueId());
            dynamicTooltips.remove(player.getUniqueId());
        }

        @Override
        public void openInput(Player player, String title, String initial, Consumer<String> onSubmit) {
            openCustomInput(player, title, initial, onSubmit);
        }

        @Override
        public void runEntity(Player player, Runnable task) {
            if (player == null || task == null) return;
            Sched.entity(KaizerCorePlugin.this, player, task);
        }

        @Override
        public void runAsync(Runnable task) {
            if (task == null) return;
            Bukkit.getAsyncScheduler().runNow(KaizerCorePlugin.this, t -> task.run());
        }

        @Override
        public boolean registerAction(String ownerId, String prefix, ActionHandler handler) {
            return addonRegistry != null && addonRegistry.registerAction(ownerId, prefix, handler);
        }

        @Override
        public boolean registerVarProvider(String ownerId, String prefix, VarProvider provider) {
            return addonRegistry != null && addonRegistry.registerVarProvider(ownerId, prefix, provider);
        }

        @Override
        public boolean registerItemProvider(String ownerId, String prefix, ItemProvider provider) {
            return addonRegistry != null && addonRegistry.registerItemProvider(ownerId, prefix, provider);
        }

        @Override
        public boolean registerTooltipProvider(String ownerId, String prefix, TooltipProvider provider) {
            return addonRegistry != null && addonRegistry.registerTooltipProvider(ownerId, prefix, provider);
        }

        @Override
        public void unregisterOwner(String ownerId) {
            if (addonRegistry != null) addonRegistry.unregisterOwner(ownerId);
        }

        @Override
        public int reload() {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (javaMenus.isOpen(p)) javaMenus.close(p, MenuCloseEvent.Reason.RELOAD);
                if (javaDialogs != null && javaDialogs.isOpen(p)) javaDialogs.close(p, MenuCloseEvent.Reason.RELOAD);
            }
            return reloadAll();
        }
    }
}
