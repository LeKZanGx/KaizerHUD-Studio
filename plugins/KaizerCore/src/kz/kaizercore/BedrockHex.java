package kz.kaizercore;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.chat.message.ChatMessage;
import com.github.retrooper.packetevents.protocol.chat.message.ChatMessage_v1_19_3;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.component.builtin.item.ItemLore;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.recipe.data.MerchantOffer;
import com.github.retrooper.packetevents.protocol.score.FixedScoreFormat;
import com.github.retrooper.packetevents.protocol.score.ScoreFormat;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerActionBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBossBar;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChatMessage;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisconnect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisguisedChat;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMerchantOffers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerListHeaderAndFooter;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetCursorItem;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleSubtitle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleText;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSystemChatMessage;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateScore;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Built-in Bedrock Hex RGB Gradient engine for KaizerCore.
 *
 * <p>Pairs dynamically with KaizerHUD Studio J2B's {@code plugins/KaizerCore/bedrockhex.json}
 * manifest so Bedrock (Geyser/Floodgate) players see smooth 560–960+ RGB hex gradients across
 * Chat, Scoreboard, Tab, Actionbar, Titles, Bossbar, Items/Lore, GUI Titles, NPCs/Holograms,
 * and Disconnect screens — with zero font collisions and zero impact on Java players or
 * KaizerCore's own Bedrock HUD / Minimap title channels.</p>
 *
 * <p>All PacketEvents classes are strictly isolated inside {@link Impl} so KaizerCore still loads
 * cleanly without PacketEvents installed.</p>
 */
final class BedrockHex implements Listener {

    static final String MANIFEST_FILE = "bedrockhex.json";
    /** Start of the J2B tooltip header (kaizer_tooltips.json "sentinel", tooltip.rs SENTINEL) */
    static final String TOOLTIP_HEADER_SENTINEL = "§0§9§0§9";
    private static final Pattern HUD_BANK = Pattern.compile("@kz\\d+:");
    private static final Pattern LEGACY_AMP_CODE = Pattern.compile("&[0-9a-fA-Fk-oK-OrR]");

    private final KaizerCorePlugin plugin;
    private final BedrockHexEngine engine = new BedrockHexEngine();
    private final BedrockHexConverter converter = new BedrockHexConverter(engine);
    /**
     * Item names and lore only: Geyser 2.12 writes them with BedrockStyleWriter, which keeps Java colour codes
     * 0-9 a-f and drops Bedrock's material codes (§g §p §s ...). A glyph tinted with one of those showed its raw
     * sheet colour (Guillotine's red "The" came out magenta), so items match with the 16 Java tints only. Chat
     * and the rest go through Geyser's older writer, which keeps every code.
     */
    private final BedrockHexEngine itemEngine = new BedrockHexEngine();
    private final BedrockHexConverter itemConverter = new BedrockHexConverter(itemEngine);
    private volatile boolean itemGlyphs = true;
    private final Set<UUID> previewPlayers = ConcurrentHashMap.newKeySet();

    private volatile boolean started;
    private volatile boolean enabled = true;
    private volatile boolean formatPlayerChatHex = true;
    private volatile boolean convertChat = true;
    private volatile boolean convertActionbar = true;
    private volatile boolean convertTitles = true;
    private volatile boolean convertBossbar = true;
    private volatile boolean convertScoreboard = true;
    private volatile boolean convertTablist = true;
    private volatile boolean convertItemNames = true;
    private volatile boolean convertItemLore = true;
    private volatile boolean convertMenuTitles = true;
    private volatile boolean convertEntities = true;
    private volatile boolean debug = false;

    BedrockHex(KaizerCorePlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    void start() {
        if (started) return;
        started = true;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        if (CameraHook.available()) {
            try {
                Impl.register(this);
            } catch (Throwable t) {
                plugin.getLogger().warning("BedrockHex packet listener could not start: " + t.getMessage());
            }
        }
    }

    void stop() {
        if (!started) return;
        started = false;
        HandlerList.unregisterAll(this);
        try {
            Impl.unregister();
        } catch (Throwable ignored) {}
        previewPlayers.clear();
    }

    void reload() {
        var c = plugin.getConfig();
        enabled = c.getBoolean("bedrock.enabled", true) && c.getBoolean("bedrock.hex.enabled", true);
        BedrockHexEngine.Mode mode = BedrockHexEngine.Mode.parse(c.getString("bedrock.hex.mode", "HYBRID_GLYPH"));
        boolean useMaterial = c.getBoolean("bedrock.hex.use-material-colors", true);
        formatPlayerChatHex = c.getBoolean("bedrock.hex.format-player-chat-hex", true);
        boolean parseSectionHex = c.getBoolean("bedrock.hex.parse-legacy-section-hex", true);
        boolean parseAmpHex = c.getBoolean("bedrock.hex.parse-ampersand-hex", true);
        debug = c.getBoolean("bedrock.hex.debug", false);

        convertChat = c.getBoolean("bedrock.hex.packets.chat", true);
        convertActionbar = c.getBoolean("bedrock.hex.packets.actionbar", true);
        convertTitles = c.getBoolean("bedrock.hex.packets.titles", true);
        convertBossbar = c.getBoolean("bedrock.hex.packets.bossbar", true);
        convertScoreboard = c.getBoolean("bedrock.hex.packets.scoreboard", true);
        convertTablist = c.getBoolean("bedrock.hex.packets.tablist", true);
        convertItemNames = c.getBoolean("bedrock.hex.packets.item-names", true);
        convertItemLore = c.getBoolean("bedrock.hex.packets.item-lore", true);
        convertMenuTitles = c.getBoolean("bedrock.hex.packets.menu-titles", true);
        convertEntities = c.getBoolean("bedrock.hex.packets.entities", true);

        engine.loadManifest(new File(plugin.getDataFolder(), MANIFEST_FILE), plugin.getLogger());
        engine.configure(mode, useMaterial);
        converter.setParseOptions(parseSectionHex, parseAmpHex);
        itemGlyphs = c.getBoolean("bedrock.hex.item-glyphs", true);
        itemEngine.loadManifest(new File(plugin.getDataFolder(), MANIFEST_FILE), null);
        itemEngine.configure(itemMode(mode), false);
        itemConverter.setParseOptions(parseSectionHex, parseAmpHex);
    }

    /**
     * Glyph mode draws hex words with J2B's own letters (vanilla Minecraft shapes), which are bigger and bolder
     * than the font the Bedrock client uses for item text, so coloured words stand out. With
     * {@code bedrock.hex.item-glyphs: false} items use the client's font and the 16 Java colours instead.
     */
    private BedrockHexEngine.Mode itemMode(BedrockHexEngine.Mode mode) {
        return itemGlyphs ? mode : BedrockHexEngine.Mode.LEGACY_16;
    }

    boolean enabled() { return enabled; }

    BedrockHexEngine engine() { return engine; }

    BedrockHexConverter converter() { return converter; }

    private static final LegacyComponentSerializer LEGACY_SEC = LegacyComponentSerializer.legacySection();

    /**
     * Converts hex-colored text into Bedrock RGB glyph/material-color section string for Dynamic HUD payloads
     * (applied ONLY to the text payload after the fixed 29-char KZH1 header so wire framing stays untouched).
     */
    String convertForHud(String raw) {
        if (!enabled || raw == null || raw.isEmpty()) return null;
        if (raw.indexOf('#') < 0 && raw.indexOf("<gradient") < 0 && raw.indexOf("<GRADIENT") < 0
                && raw.indexOf("&x") < 0 && raw.indexOf("&X") < 0 && raw.indexOf("§x") < 0 && raw.indexOf("§X") < 0) {
            return null;
        }
        try {
            Component comp = Texts.component(raw);
            var res = converter.convert(comp);
            if (res != null && res.component() != null) {
                return LEGACY_SEC.serialize(res.component());
            }
        } catch (Throwable ignored) {}
        return null;
    }

    boolean togglePreview(UUID uuid) {
        if (previewPlayers.remove(uuid)) return false;
        previewPlayers.add(uuid);
        return true;
    }

    boolean isTarget(UUID uuid) {
        if (uuid == null) return false;
        return plugin.isBedrock(uuid) || previewPlayers.contains(uuid);
    }

    void setMode(BedrockHexEngine.Mode mode) {
        engine.configure(mode, engine.isUseMaterialColors());
        itemEngine.configure(itemMode(mode), false);
        plugin.getConfig().set("bedrock.hex.mode", mode.name());
        plugin.saveConfig();
    }

    void setMaterialColors(boolean use) {
        engine.configure(engine.getMode(), use);
        plugin.getConfig().set("bedrock.hex.use-material-colors", use);
        plugin.saveConfig();
    }

    String statusLine() {
        return (enabled ? "&aon" : "&coff")
                + " &8· &7" + engine.statusSummary()
                + " &8· &7packets=" + (CameraHook.available() ? "&aPacketEvents" : "&echat-only (no PacketEvents)");
    }

    /** Send a rich multi-gradient test card (ASCII + Small Caps + Symbols + Thai). */
    void sendTestCard(CommandSender sender) {
        sender.sendMessage(Texts.component("&8&m----------------------------------------"));
        sender.sendMessage(gradient("KaizerCore BedrockHex — Live Gradient Test", 0xFF3366, 0x33EEFF));
        sender.sendMessage(gradient("Smooth Fire: ABCDEFGHIJKLMNOPQRSTUVWXYZ 0123456789", 0xFF1E00, 0xFFEE00));
        sender.sendMessage(gradient("Smooth Ocean: ✦ Welcome to KaizerMC Survival ✦", 0x0044FF, 0x00FFAA));
        sender.sendMessage(gradient("Small Caps: « ᴋᴀɪᴢᴇʀᴍᴄ ★ ᴛᴇꜱᴛ • ꜱᴜʀᴠɪᴠᴀʟ »", 0xAA00FF, 0xFF55AA));
        sender.sendMessage(gradient("Thai Fallback: ทดสอบภาษาไทยไล่เฉดสีบน Bedrock", 0xFF5555, 0x55FFFF));
        sender.sendMessage(Texts.component("&7Status: " + statusLine()));
        sender.sendMessage(Texts.component("&8&m----------------------------------------"));
    }

    private static Component gradient(String text, int startRgb, int endRgb) {
        int r1 = (startRgb >> 16) & 0xFF, g1 = (startRgb >> 8) & 0xFF, b1 = startRgb & 0xFF;
        int r2 = (endRgb >> 16) & 0xFF, g2 = (endRgb >> 8) & 0xFF, b2 = endRgb & 0xFF;
        var builder = Component.text();
        int len = Math.max(1, text.length() - 1);
        for (int i = 0; i < text.length(); i++) {
            float t = (float) i / len;
            int r = Math.round(r1 + (r2 - r1) * t);
            int g = Math.round(g1 + (g2 - g1) * t);
            int b = Math.round(b1 + (b2 - b1) * t);
            builder.append(Component.text(String.valueOf(text.charAt(i)), TextColor.color(r, g, b)));
        }
        return builder.build();
    }

    /**
     * Player chat handler at HIGHEST priority (runs after EssentialsChat / LPC / Chat plugins):
     * 1. Parses &x&R&R&G&G&B&B and &#RRGGBB typed by players into native Adventure RGB.
     * 2. Wraps Paper's ChatRenderer per-viewer so Bedrock players always see smooth RGB chat.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAsyncChat(AsyncChatEvent event) {
        if (!enabled) return;

        if (formatPlayerChatHex && (event.getPlayer().hasPermission("kaizerui.hex.chat")
                || event.getPlayer().hasPermission("kaizerui.admin"))) {
            String raw = PlainTextComponentSerializer.plainText().serialize(event.message());
            if (!raw.isEmpty() && (raw.contains("&#") || raw.contains("&x") || raw.contains("&X")
                    || raw.contains("§x") || raw.contains("§X")
                    || (raw.indexOf('&') >= 0 && LEGACY_AMP_CODE.matcher(raw).find()))) {
                event.message(BedrockHexConverter.parseHexToAdventure(raw));
            }
        }

        if (!convertChat) return;

        final ChatRenderer original = event.renderer();
        event.renderer((source, sourceDisplayName, message, viewer) -> {
            Component rendered = original.render(source, sourceDisplayName, message, viewer);
            if (viewer instanceof Player vp && isTarget(vp.getUniqueId())) {
                BedrockHexConverter.ConvertResult res = converter.convert(rendered);
                if (res.changed()) return res.component();
            }
            return rendered;
        });
    }

    /** Returns true if a title belongs to KaizerCore's own Bedrock HUD (must NEVER be altered). */
    private static boolean isKaizerHudTitle(Component c) {
        if (c == null) return false;
        String plain = PlainTextComponentSerializer.plainText().serialize(c);
        return plain.contains(Hud.PREFIX) || HUD_BANK.matcher(plain).find();
    }

    /** Returns true if a subtitle belongs to KaizerCore's own Bedrock Minimap (must NEVER be altered). */
    private static boolean isKaizerMinimapSubtitle(Component c) {
        if (c == null) return false;
        String plain = PlainTextComponentSerializer.plainText().serialize(c);
        return plain.startsWith(HudMap.MARK);
    }

    /** Isolated PacketEvents implementation so KaizerCore still loads cleanly without PacketEvents. */
    private static final class Impl {
        private static PacketListenerCommon listener;

        static void register(BedrockHex hex) {
            unregister();
            listener = new PacketListenerAbstract(PacketListenerPriority.HIGH) {
                @Override
                public void onPacketSend(PacketSendEvent event) {
                    if (!hex.enabled || event.isCancelled()) return;
                    User user = event.getUser();
                    if (user == null) return;
                    UUID uuid = user.getUUID();
                    if (!hex.isTarget(uuid)) return;

                    PacketTypeCommon type = event.getPacketType();
                    try {
                        if (type == PacketType.Play.Server.SYSTEM_CHAT_MESSAGE) {
                            handleSystemChat(hex, event);
                        } else if (type == PacketType.Play.Server.CHAT_MESSAGE) {
                            if (hex.convertChat) handlePlayerChat(hex, event);
                        } else if (type == PacketType.Play.Server.DISGUISED_CHAT) {
                            if (hex.convertChat) handleDisguisedChat(hex, event);
                        } else if (type == PacketType.Play.Server.ACTION_BAR) {
                            if (hex.convertActionbar) handleActionBar(hex, event);
                        } else if (type == PacketType.Play.Server.SET_TITLE_TEXT) {
                            if (hex.convertTitles) handleTitleText(hex, event);
                        } else if (type == PacketType.Play.Server.SET_TITLE_SUBTITLE) {
                            if (hex.convertTitles) handleSubtitleText(hex, event);
                        } else if (type == PacketType.Play.Server.BOSS_BAR) {
                            if (hex.convertBossbar) handleBossBar(hex, event);
                        } else if (type == PacketType.Play.Server.SCOREBOARD_OBJECTIVE) {
                            if (hex.convertScoreboard) handleScoreboardObjective(hex, event);
                        } else if (type == PacketType.Play.Server.UPDATE_SCORE) {
                            if (hex.convertScoreboard) handleUpdateScore(hex, event);
                        } else if (type == PacketType.Play.Server.TEAMS) {
                            if (hex.convertScoreboard) handleTeams(hex, event);
                        } else if (type == PacketType.Play.Server.PLAYER_LIST_HEADER_AND_FOOTER) {
                            if (hex.convertTablist) handleTablist(hex, event);
                        } else if (type == PacketType.Play.Server.PLAYER_INFO_UPDATE) {
                            if (hex.convertTablist) handlePlayerInfoUpdate(hex, event);
                        } else if (type == PacketType.Play.Server.SET_SLOT) {
                            if (hex.convertItemNames || hex.convertItemLore) handleSetSlot(hex, event);
                        } else if (type == PacketType.Play.Server.WINDOW_ITEMS) {
                            if (hex.convertItemNames || hex.convertItemLore) handleWindowItems(hex, event);
                        } else if (type == PacketType.Play.Server.SET_CURSOR_ITEM) {
                            if (hex.convertItemNames || hex.convertItemLore) handleSetCursorItem(hex, event);
                        } else if (type == PacketType.Play.Server.MERCHANT_OFFERS) {
                            if (hex.convertItemNames || hex.convertItemLore) handleMerchantOffers(hex, event);
                        } else if (type == PacketType.Play.Server.OPEN_WINDOW) {
                            if (hex.convertMenuTitles) handleOpenWindow(hex, event);
                        } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
                            if (hex.convertEntities) handleEntityMetadata(hex, event);
                        } else if (type == PacketType.Play.Server.DISCONNECT) {
                            if (hex.convertChat) handleDisconnect(hex, event);
                        }
                    } catch (Throwable t) {
                        if (hex.debug) {
                            hex.plugin.getLogger().warning("BedrockHex error on " + type + ": " + t.getMessage());
                        }
                    }
                }
            };
            PacketEvents.getAPI().getEventManager().registerListener(listener);
        }

        static void unregister() {
            if (listener != null) {
                try {
                    PacketEvents.getAPI().getEventManager().unregisterListener(listener);
                } catch (Throwable ignored) {}
                listener = null;
            }
        }

        private static void handleSystemChat(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerSystemChatMessage w = new WrapperPlayServerSystemChatMessage(event);
            boolean overlay = w.isOverlay();
            if (overlay && !hex.convertActionbar) return;
            if (!overlay && !hex.convertChat) return;
            var res = hex.converter.convert(w.getMessage());
            if (res.changed()) {
                w.setMessage(res.component());
                event.markForReEncode(true);
            }
        }

        private static void handlePlayerChat(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerChatMessage w = new WrapperPlayServerChatMessage(event);
            ChatMessage msg = w.getMessage();
            if (msg == null) return;
            boolean changed = false;
            if (msg instanceof ChatMessage_v1_19_3 m193) {
                Optional<Component> unsigned = m193.getUnsignedChatContent();
                if (unsigned.isPresent()) {
                    var res = hex.converter.convert(unsigned.get());
                    if (res.changed()) {
                        m193.setUnsignedChatContent(res.component());
                        changed = true;
                    }
                } else {
                    String plain = m193.getPlainContent();
                    if (plain != null && !plain.isEmpty()) {
                        var res = hex.converter.convert(Component.text(plain));
                        if (res.changed()) {
                            m193.setUnsignedChatContent(res.component());
                            changed = true;
                        }
                    }
                }
                if (m193.getChatFormatting() != null && m193.getChatFormatting().getName() != null) {
                    var nameRes = hex.converter.convert(m193.getChatFormatting().getName());
                    if (nameRes.changed()) {
                        m193.getChatFormatting().setName(nameRes.component());
                        changed = true;
                    }
                }
            } else {
                var res = hex.converter.convert(msg.getChatContent());
                if (res.changed()) {
                    msg.setChatContent(res.component());
                    changed = true;
                }
            }
            if (changed) event.markForReEncode(true);
        }

        private static void handleDisguisedChat(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerDisguisedChat w = new WrapperPlayServerDisguisedChat(event);
            boolean changed = false;
            var res = hex.converter.convert(w.getMessage());
            if (res.changed()) {
                w.setMessage(res.component());
                changed = true;
            }
            if (w.getChatFormatting() != null && w.getChatFormatting().getName() != null) {
                var nameRes = hex.converter.convert(w.getChatFormatting().getName());
                if (nameRes.changed()) {
                    w.getChatFormatting().setName(nameRes.component());
                    changed = true;
                }
            }
            if (changed) event.markForReEncode(true);
        }

        private static void handleActionBar(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerActionBar w = new WrapperPlayServerActionBar(event);
            Component ab = w.getActionBarText();
            if (ab != null && PlainTextComponentSerializer.plainText().serialize(ab).contains("kzdlg|")) return;
            var res = hex.converter.convert(ab);
            if (res.changed()) {
                w.setActionBarText(res.component());
                event.markForReEncode(true);
            }
        }

        private static void handleTitleText(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerSetTitleText w = new WrapperPlayServerSetTitleText(event);
            Component title = w.getTitle();
            if (isKaizerHudTitle(title)) return; // Preserve KaizerCore HUD bank payloads!
            var res = hex.converter.convert(title);
            if (res.changed()) {
                w.setTitle(res.component());
                event.markForReEncode(true);
            }
        }

        private static void handleSubtitleText(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerSetTitleSubtitle w = new WrapperPlayServerSetTitleSubtitle(event);
            Component sub = w.getSubtitle();
            if (isKaizerMinimapSubtitle(sub)) return; // Preserve KaizerCore Minimap payloads!
            var res = hex.converter.convert(sub);
            if (res.changed()) {
                w.setSubtitle(res.component());
                event.markForReEncode(true);
            }
        }

        private static void handleBossBar(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerBossBar w = new WrapperPlayServerBossBar(event);
            var action = w.getAction();
            if (action == WrapperPlayServerBossBar.Action.ADD || action == WrapperPlayServerBossBar.Action.UPDATE_TITLE) {
                if (w.getTitle() instanceof net.kyori.adventure.text.TextComponent tc
                        && tc.content().startsWith("KZH")) {
                    return;
                }
                var res = hex.converter.convert(w.getTitle());
                if (res.changed()) {
                    w.setTitle(res.component());
                    event.markForReEncode(true);
                }
            }
        }

        private static void handleScoreboardObjective(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerScoreboardObjective w = new WrapperPlayServerScoreboardObjective(event);
            if (w.getMode() == WrapperPlayServerScoreboardObjective.ObjectiveMode.REMOVE) return;
            boolean changed = false;
            var res = hex.converter.convert(w.getDisplayName());
            if (res.changed()) {
                w.setDisplayName(res.component());
                changed = true;
            }
            ScoreFormat sf = w.getScoreFormat();
            if (sf instanceof FixedScoreFormat fsf) {
                var sfRes = hex.converter.convert(fsf.getValue());
                if (sfRes.changed()) {
                    w.setScoreFormat(new FixedScoreFormat(sfRes.component()));
                    changed = true;
                }
            }
            if (changed) event.markForReEncode(true);
        }

        private static void handleUpdateScore(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerUpdateScore w = new WrapperPlayServerUpdateScore(event);
            if (w.getAction() == WrapperPlayServerUpdateScore.Action.REMOVE_ITEM) return;
            boolean changed = false;
            Component disp = w.getEntityDisplayName();
            if (disp != null) {
                var res = hex.converter.convert(disp);
                if (res.changed()) {
                    w.setEntityDisplayName(res.component());
                    changed = true;
                }
            }
            ScoreFormat sf = w.getScoreFormat();
            if (sf instanceof FixedScoreFormat fsf) {
                var sfRes = hex.converter.convert(fsf.getValue());
                if (sfRes.changed()) {
                    w.setScoreFormat(new FixedScoreFormat(sfRes.component()));
                    changed = true;
                }
            }
            if (changed) event.markForReEncode(true);
        }

        private static void handleTeams(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerTeams w = new WrapperPlayServerTeams(event);
            var optInfo = w.getTeamInfo();
            if (optInfo.isEmpty()) return;
            var info = optInfo.get();
            boolean changed = false;

            var disp = hex.converter.convert(info.getDisplayName());
            if (disp.changed()) { info.setDisplayName(disp.component()); changed = true; }
            var pref = hex.converter.convert(info.getPrefix());
            if (pref.changed()) { info.setPrefix(pref.component()); changed = true; }
            var suff = hex.converter.convert(info.getSuffix());
            if (suff.changed()) { info.setSuffix(suff.component()); changed = true; }

            if (changed) event.markForReEncode(true);
        }

        private static void handleTablist(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerPlayerListHeaderAndFooter w = new WrapperPlayServerPlayerListHeaderAndFooter(event);
            boolean changed = false;
            var h = hex.converter.convert(w.getHeader());
            if (h.changed()) { w.setHeader(h.component()); changed = true; }
            var f = hex.converter.convert(w.getFooter());
            if (f.changed()) { w.setFooter(f.component()); changed = true; }
            if (changed) event.markForReEncode(true);
        }

        private static void handlePlayerInfoUpdate(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerPlayerInfoUpdate w = new WrapperPlayServerPlayerInfoUpdate(event);
            if (!w.getActions().contains(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME)) return;
            boolean changed = false;
            var entries = w.getEntries();
            if (entries != null) {
                for (var entry : entries) {
                    Component dn = entry.getDisplayName();
                    if (dn != null) {
                        var res = hex.converter.convert(dn);
                        if (res.changed()) {
                            entry.setDisplayName(res.component());
                            changed = true;
                        }
                    }
                }
            }
            if (changed) event.markForReEncode(true);
        }

        private static boolean isCreativePlayer(PacketSendEvent event) {
            return event.getPlayer() instanceof Player bp && bp.getGameMode() == org.bukkit.GameMode.CREATIVE;
        }

        private static void handleSetSlot(BedrockHex hex, PacketSendEvent event) {
            if (isCreativePlayer(event)) return;
            WrapperPlayServerSetSlot w = new WrapperPlayServerSetSlot(event);
            ItemStack item = w.getItem();
            if (convertItemStack(hex, item)) {
                w.setItem(item);
                event.markForReEncode(true);
            }
        }

        private static void handleWindowItems(BedrockHex hex, PacketSendEvent event) {
            if (isCreativePlayer(event)) return;
            WrapperPlayServerWindowItems w = new WrapperPlayServerWindowItems(event);
            boolean changed = false;
            List<ItemStack> items = w.getItems();
            if (items != null) {
                for (ItemStack item : items) {
                    if (convertItemStack(hex, item)) changed = true;
                }
            }
            Optional<ItemStack> carried = w.getCarriedItem();
            if (carried.isPresent() && convertItemStack(hex, carried.get())) changed = true;
            if (changed) event.markForReEncode(true);
        }

        private static void handleSetCursorItem(BedrockHex hex, PacketSendEvent event) {
            if (isCreativePlayer(event)) return;
            WrapperPlayServerSetCursorItem w = new WrapperPlayServerSetCursorItem(event);
            ItemStack item = w.getStack();
            if (convertItemStack(hex, item)) {
                w.setStack(item);
                event.markForReEncode(true);
            }
        }

        private static void handleMerchantOffers(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerMerchantOffers w = new WrapperPlayServerMerchantOffers(event);
            List<MerchantOffer> offers = w.getMerchantOffers();
            if (offers == null || offers.isEmpty()) return;
            boolean changed = false;
            for (MerchantOffer offer : offers) {
                if (convertItemStack(hex, offer.getFirstInputItem())) changed = true;
                if (convertItemStack(hex, offer.getSecondInputItem())) changed = true;
                if (convertItemStack(hex, offer.getOutputItem())) changed = true;
            }
            if (changed) event.markForReEncode(true);
        }

        private static void handleOpenWindow(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerOpenWindow w = new WrapperPlayServerOpenWindow(event);
            var res = hex.converter.convert(w.getTitle());
            if (res.changed()) {
                w.setTitle(res.component());
                event.markForReEncode(true);
            }
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static void handleEntityMetadata(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerEntityMetadata w = new WrapperPlayServerEntityMetadata(event);
            List<EntityData<?>> metaList = w.getEntityMetadata();
            if (metaList == null || metaList.isEmpty()) return;
            boolean changed = false;
            for (EntityData<?> rawData : metaList) {
                if (rawData == null || rawData.getValue() == null) continue;
                EntityData data = rawData;
                if (data.getType() == EntityDataTypes.OPTIONAL_ADV_COMPONENT) {
                    Optional<Component> opt = (Optional<Component>) data.getValue();
                    if (opt.isPresent()) {
                        var res = hex.converter.convert(opt.get());
                        if (res.changed()) {
                            data.setValue(Optional.of(res.component()));
                            changed = true;
                        }
                    }
                } else if (data.getType() == EntityDataTypes.ADV_COMPONENT) {
                    Component comp = (Component) data.getValue();
                    var res = hex.converter.convertForDebugText(comp);
                    if (res.changed()) {
                        data.setValue(res.component());
                        changed = true;
                    }
                } else if (data.getType() == EntityDataTypes.ITEMSTACK) {
                    ItemStack stack = (ItemStack) data.getValue();
                    if (convertItemStack(hex, stack)) changed = true;
                }
            }
            if (changed) event.markForReEncode(true);
        }

        private static void handleDisconnect(BedrockHex hex, PacketSendEvent event) {
            WrapperPlayServerDisconnect w = new WrapperPlayServerDisconnect(event);
            var res = hex.converter.convert(w.getReason());
            if (res.changed()) {
                w.setReason(res.component());
                event.markForReEncode(true);
            }
        }

        /**
         * Converts an item name, keeping the J2B tooltip header that {@link BedrockTooltipBridge} put in front of it
         * (its first child, "§0§9§0§9" + a digit code per row) exactly as it is. The flat conversion reads those
         * digit codes as colour changes and drops them, so every item with a hex-coloured name lost its tooltip card
         * on Bedrock (Cobra, The Daedalus, Last Breath...). Returns null when nothing changed.
         */
        private static Component convertName(BedrockHex hex, Component name) {
            List<Component> kids = name.children();
            if (!kids.isEmpty() && kids.get(0) instanceof net.kyori.adventure.text.TextComponent head
                    && head.content().startsWith(TOOLTIP_HEADER_SENTINEL)) {
                var res = hex.itemConverter.convert(name.children(kids.subList(1, kids.size())));
                if (!res.changed()) return null;
                return Component.empty().style(name.style()).append(head).append(itemText(res.component()));
            }
            var res = hex.itemConverter.convert(name);
            return res.changed() ? itemText(res.component()) : null;
        }

        /** Base style of item text: what the flat conversion assumes (white, no decorations) */
        private static final net.kyori.adventure.text.format.Style ITEM_TEXT_BASE = net.kyori.adventure.text.format.Style.style()
                .color(net.kyori.adventure.text.format.NamedTextColor.WHITE)
                .decoration(net.kyori.adventure.text.format.TextDecoration.ITALIC, false)
                .decoration(net.kyori.adventure.text.format.TextDecoration.BOLD, false)
                .decoration(net.kyori.adventure.text.format.TextDecoration.OBFUSCATED, false)
                .build();

        /**
         * The flat conversion returns unstyled text that writes no code while it is white. On an item the Bedrock
         * client puts its own style in front (lore: dark purple + italic, custom name: italic), so the white parts
         * of a hex line came out purple and italic ("Attack Damage: 27", "Defense: +50"). The flat text gets the
         * white, undecorated base it assumes; Geyser then writes the reset itself.
         */
        private static Component itemText(Component converted) {
            if (converted instanceof net.kyori.adventure.text.TextComponent t
                    && t.style().isEmpty() && t.children().isEmpty()) {
                return t.style(ITEM_TEXT_BASE);
            }
            return converted;
        }

        private static boolean convertItemStack(BedrockHex hex, ItemStack item) {
            if (item == null || item.isEmpty()) return false;
            boolean changed = false;

            if (hex.convertItemNames) {
                Optional<Component> customName = item.getComponent(ComponentTypes.CUSTOM_NAME);
                if (customName.isPresent()) {
                    Component conv = convertName(hex, customName.get());
                    if (conv != null) {
                        item.setComponent(ComponentTypes.CUSTOM_NAME, conv);
                        changed = true;
                    }
                }
                Optional<Component> itemName = item.getComponent(ComponentTypes.ITEM_NAME);
                if (itemName.isPresent()) {
                    Component conv = convertName(hex, itemName.get());
                    if (conv != null) {
                        item.setComponent(ComponentTypes.ITEM_NAME, conv);
                        changed = true;
                    }
                }
            }

            if (hex.convertItemLore) {
                Optional<ItemLore> loreOpt = item.getComponent(ComponentTypes.LORE);
                if (loreOpt.isPresent()) {
                    List<Component> lines = loreOpt.get().getLines();
                    if (lines != null && !lines.isEmpty()) {
                        boolean loreChanged = false;
                        List<Component> newLines = new ArrayList<>(lines.size());
                        for (Component line : lines) {
                            var res = hex.itemConverter.convert(line);
                            newLines.add(res.changed() ? itemText(res.component()) : res.component());
                            if (res.changed()) loreChanged = true;
                        }
                        if (loreChanged) {
                            item.setComponent(ComponentTypes.LORE, new ItemLore(newLines));
                            changed = true;
                        }
                    }
                }
            }

            return changed;
        }
    }
}
