package kz.kaizercore;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Java "font-art" item tooltips (MMOItems / ItemsAdder / Nexo / Oraxen packs that draw a framed card with wide
 * bitmap glyphs at the start of the name and every lore line) for Bedrock players.
 *
 * <p>Bedrock JSON UI cannot split {@code #hover_text} into lines, so items sent to Bedrock players are rewritten
 * (packets only, the server-side item is never touched): the art and negative-space glyphs are removed, the Java
 * text indent is rebuilt with spaces, and an invisible layout header ({@code §0§9§0§9} + one 2-digit code per
 * row) is put in front of the name. KaizerHUD Studio's J2B {@code ui/ui_common.json} reads the row codes and shows
 * the matching pre-baked art strip at the exact Java row. The layout comes from {@code kaizer_tooltips.json}
 * inside the J2B {@code .mcpack} (Geyser {@code packs/}).</p>
 */
final class BedrockTooltipBridge {

    private static final String MANIFEST = "kaizer_tooltips.json";
    private static final String NO_ART = "00";

    record Part(String code, int advance) {}

    /** {@code remap}: Java icon codepoint on a native language page -> the PUA codepoint J2B packed it on. */
    record Manifest(String sentinel, int rows, int textX, int spaceWidth, Map<Integer, Part> parts, Map<Integer, Integer> strip,
                    Map<Integer, Integer> remap) {}

    private final KaizerCorePlugin plugin;
    private volatile Manifest manifest;
    private volatile boolean started;
    private volatile boolean debug;
    private final AtomicInteger debugBudget = new AtomicInteger();

    BedrockTooltipBridge(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        if (started || !plugin.getConfig().getBoolean("bedrock.custom-tooltips", true)) return;
        if (!CameraHook.available()) return;
        started = true;
        reload();
        try {
            PacketHook.register(this);
        } catch (Throwable t) {
            started = false;
            plugin.getLogger().warning("BedrockTooltipBridge: packet hook skipped: " + t.getMessage());
        }
    }

    void stop() {
        if (!started) return;
        started = false;
        try {
            PacketHook.unregister();
        } catch (Throwable ignored) {}
    }

    void reload() {
        if (!started) return;
        debug = plugin.getConfig().getBoolean("bedrock.custom-tooltips-debug", false);
        // One /mi browse page alone is ~60 lines (2 per item), so 80 never reached the later items
        debugBudget.set(400);
        Manifest m = loadManifests();
        manifest = m;
        if (m != null) {
            plugin.getLogger().info("BedrockTooltipBridge active (" + m.parts().size() + " tooltip art part(s), "
                    + m.rows() + " rows from " + MANIFEST + ")" + (debug ? " - debug ON." : "."));
        } else if (debug) {
            plugin.getLogger().info("[TooltipDebug] no " + MANIFEST + " found in Geyser packs/ - bridge idle.");
        }
    }

    void dbg(String msg) {
        if (debug && debugBudget.getAndDecrement() > 0) plugin.getLogger().info("[TooltipDebug] " + msg);
    }

    static String cps(Component c) {
        String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c);
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (int i = 0; i < plain.length() && n < 6; n++) {
            int cp = plain.codePointAt(i);
            sb.append(String.format("U+%04X ", cp));
            i += Character.charCount(cp);
        }
        return sb.toString().trim() + " \"" + (plain.length() > 40 ? plain.substring(0, 40) + "…" : plain) + "\"";
    }

    /* ───────────────────────── manifest ───────────────────────── */

    private Manifest loadManifests() {
        List<String> found = new ArrayList<>();
        for (Path dir : PackDirs.all(plugin)) {
            List<String> here = new ArrayList<>();
            scanPacksDir(dir, here);
            // the same pack in two folders (Geyser's and KaizerCore's copy) counts once
            for (String json : here) if (!found.contains(json)) found.add(json);
        }
        Path loose = plugin.getDataFolder().toPath().resolve(MANIFEST);
        if (Files.isRegularFile(loose)) {
            try {
                found.add(0, Files.readString(loose, StandardCharsets.UTF_8));
            } catch (IOException ignored) {}
        }
        for (String json : found) {
            Manifest m = parse(json);
            if (m != null) {
                if (found.size() > 1) {
                    plugin.getLogger().warning("BedrockTooltipBridge: " + found.size() + " packs ship " + MANIFEST
                            + " - only the first one is used. Export all tooltip packs from one J2B project.");
                }
                return m;
            }
        }
        if (!found.isEmpty()) {
            plugin.getLogger().warning("BedrockTooltipBridge: " + MANIFEST + " is from an older KaizerHUD Studio - "
                    + "re-export the J2B pack (tooltip header format v2).");
        }
        return null;
    }

    private static void scanPacksDir(Path dir, List<String> out) {
        if (!Files.isDirectory(dir)) return;
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> files = stream
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return n.endsWith(".mcpack") || n.endsWith(".zip");
                    })
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
            for (Path file : files) {
                try (ZipFile zip = new ZipFile(file.toFile())) {
                    ZipEntry entry = zip.getEntry(MANIFEST);
                    if (entry == null) continue;
                    try (InputStream in = zip.getInputStream(entry)) {
                        out.add(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    }
                } catch (Throwable ignored) {}
            }
        } catch (IOException ignored) {}
    }

    static Manifest parse(String json) {
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            // v1 used w/x/y/z codes, which Geyser 2.10+ drops from item text
            if (!o.has("version") || o.get("version").getAsInt() < 2) return null;
            Map<Integer, Part> parts = new HashMap<>();
            for (JsonElement e : o.getAsJsonArray("parts")) {
                JsonObject p = e.getAsJsonObject();
                parts.put(p.get("cp").getAsInt(), new Part(p.get("code").getAsString(), p.get("advance").getAsInt()));
            }
            Map<Integer, Integer> strip = new HashMap<>();
            if (o.has("strip")) {
                for (JsonElement e : o.getAsJsonArray("strip")) {
                    JsonObject s = e.getAsJsonObject();
                    strip.put(s.get("cp").getAsInt(), s.get("advance").getAsInt());
                }
            }
            Map<Integer, Integer> remap = new HashMap<>();
            if (o.has("remap")) {
                for (JsonElement e : o.getAsJsonArray("remap")) {
                    JsonObject r = e.getAsJsonObject();
                    remap.put(r.get("from").getAsInt(), r.get("to").getAsInt());
                }
            }
            if (parts.isEmpty()) return null;
            return new Manifest(
                    o.get("sentinel").getAsString(),
                    Math.max(1, o.get("rows").getAsInt()),
                    o.has("textX") ? o.get("textX").getAsInt() : 0,
                    o.has("spaceWidth") ? Math.max(1, o.get("spaceWidth").getAsInt()) : 4,
                    Map.copyOf(parts),
                    Map.copyOf(strip),
                    Map.copyOf(remap));
        } catch (Throwable t) {
            return null;
        }
    }

    /* ───────────────────────── line rewrite ───────────────────────── */

    /** Java pen over the line prefix: art glyph, negative-space shifts and spaces are removed and measured. */
    static final class LineState {
        final Manifest m;
        int pen;
        Integer firstPart;
        Integer textX;
        boolean prefixDone;

        LineState(Manifest m) {
            this.m = m;
        }

        String process(String s) {
            StringBuilder out = new StringBuilder(s.length());
            int i = 0;
            while (i < s.length()) {
                int cp = s.codePointAt(i);
                int len = Character.charCount(cp);
                if (cp == '§' && i + 1 < s.length()) {
                    out.append(s, i, i + 2);
                    i += 2;
                    continue;
                }
                Part part = m.parts().get(cp);
                Integer adv = part != null ? Integer.valueOf(part.advance()) : m.strip().get(cp);
                if (!prefixDone) {
                    if (part != null) {
                        if (firstPart == null) firstPart = cp;
                        pen += part.advance();
                    } else if (adv != null) {
                        pen += adv;
                    } else if (cp == ' ') {
                        pen += 4;
                    } else {
                        prefixDone = true;
                        textX = pen;
                        out.appendCodePoint(m.remap().getOrDefault(cp, cp));
                    }
                } else if (adv == null) {
                    out.appendCodePoint(m.remap().getOrDefault(cp, cp));
                }
                i += len;
            }
            return out.toString();
        }

        void visibleNonText() {
            if (!prefixDone) {
                prefixDone = true;
                textX = pen;
            }
        }
    }

    record Line(Component component, String code) {}

    static Component map(Component c, LineState st) {
        Component out = c;
        if (c instanceof TextComponent tc) {
            String s = tc.content();
            String ns = st.process(s);
            if (!ns.equals(s)) out = tc.content(ns);
        } else {
            st.visibleNonText();
        }
        List<Component> kids = c.children();
        if (!kids.isEmpty()) {
            List<Component> nk = new ArrayList<>(kids.size());
            boolean changed = false;
            for (Component k : kids) {
                Component mk = map(k, st);
                changed |= mk != k;
                nk.add(mk);
            }
            if (changed) out = out.children(nk);
        }
        return out;
    }

    static Line rewriteLine(Component c, Manifest m) {
        LineState st = new LineState(m);
        Component out = map(c, st);
        String code = st.firstPart != null ? m.parts().get(st.firstPart).code() : NO_ART;
        if (st.textX != null) {
            int n = Math.max(0, Math.round((st.textX - m.textX()) / (float) m.spaceWidth()));
            if (n > 0) out = Component.text(" ".repeat(n)).append(out);
        }
        return new Line(out, code);
    }

    static boolean hasPart(Component c, Manifest m) {
        if (c instanceof TextComponent tc) {
            String s = tc.content();
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                if (m.parts().containsKey(cp)) return true;
                i += Character.charCount(cp);
            }
        }
        for (Component k : c.children()) {
            if (hasPart(k, m)) return true;
        }
        return false;
    }

    /**
     * Header = sentinel + one {@code §d§d} digit code per row (row 0 = name, rows 1.. = lore lines). Geyser's item text
     * writer keeps only Java colour codes and {@code k l o r}, so digits are used and the UI strips the letter codes
     * Geyser / the client put in front.
     */
    static String header(Manifest m, List<String> codes) {
        StringBuilder sb = new StringBuilder(m.sentinel());
        for (int k = 0; k < m.rows(); k++) {
            String code = k < codes.size() ? codes.get(k) : NO_ART;
            for (int j = 0; j < code.length(); j++) sb.append('§').append(code.charAt(j));
        }
        return sb.toString();
    }

    /* ───────────────────────── packets (PacketEvents only) ───────────────────────── */

    private static final class PacketHook {
        private static com.github.retrooper.packetevents.event.PacketListenerCommon listener;

        static void register(BedrockTooltipBridge bridge) {
            unregister();
            // NORMAL runs before BedrockElytraBridge (HIGH), which then tags the rewritten chest item.
            listener = new com.github.retrooper.packetevents.event.PacketListenerAbstract(
                    com.github.retrooper.packetevents.event.PacketListenerPriority.NORMAL) {
                @Override
                public void onPacketSend(com.github.retrooper.packetevents.event.PacketSendEvent event) {
                    Manifest m = bridge.manifest;
                    if (!bridge.started || m == null) return;
                    var type = event.getPacketType();
                    boolean setSlot = type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_SLOT;
                    boolean windowItems = type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.WINDOW_ITEMS;
                    boolean playerInv = type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_PLAYER_INVENTORY;
                    if (!setSlot && !windowItems && !playerInv) return;
                    var user = event.getUser();
                    UUID uid = user == null ? null : user.getUUID();
                    boolean bedrock = uid != null && bridge.plugin.isBedrock(uid);
                    Player p = uid == null ? null : Bukkit.getPlayer(uid);
                    if (bridge.debug) {
                        bridge.dbg(type.getName() + " -> " + (p != null ? p.getName() + " gm=" + p.getGameMode() : "uuid=" + uid)
                                + " bedrock=" + bedrock + " client=" + (user == null ? "?" : user.getClientVersion()));
                    }
                    if (!bedrock) return;
                    // Creative inventories send whole items back to the server: never let the rewrite leak into real items.
                    if (p != null && p.getGameMode() == GameMode.CREATIVE) return;
                    try {
                        if (setSlot) {
                            var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot(event);
                            var item = w.getItem();
                            if (rewrite(bridge, item, m)) {
                                w.setItem(item);
                                event.markForReEncode(true);
                            }
                        } else if (playerInv) {
                            var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPlayerInventory(event);
                            var item = w.getStack();
                            if (rewrite(bridge, item, m)) {
                                w.setStack(item);
                                event.markForReEncode(true);
                            }
                        } else {
                            var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowItems(event);
                            var items = w.getItems();
                            if (items == null) return;
                            boolean any = false;
                            for (var item : items) any |= rewrite(bridge, item, m);
                            if (any) {
                                w.setItems(items);
                                event.markForReEncode(true);
                            }
                        }
                    } catch (Throwable t) {
                        StackTraceElement[] st = t.getStackTrace();
                        bridge.dbg("ERROR " + t + (st.length > 0 ? " at " + st[0] : ""));
                    }
                }
            };
            com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().registerListener(listener);
        }

        static void unregister() {
            if (listener != null) {
                try {
                    com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().unregisterListener(listener);
                } catch (Throwable ignored) {}
                listener = null;
            }
        }

        private static boolean rewrite(BedrockTooltipBridge bridge, com.github.retrooper.packetevents.protocol.item.ItemStack item, Manifest m) {
            if (item == null || item.isEmpty()) return false;
            var ctCustom = com.github.retrooper.packetevents.protocol.component.ComponentTypes.CUSTOM_NAME;
            var ctItem = com.github.retrooper.packetevents.protocol.component.ComponentTypes.ITEM_NAME;
            var ctLore = com.github.retrooper.packetevents.protocol.component.ComponentTypes.LORE;
            Optional<Component> custom = item.getComponent(ctCustom);
            Optional<Component> name = custom.isPresent() ? custom : item.getComponent(ctItem);
            if (name.isEmpty()) return false;
            var loreOpt = item.getComponent(ctLore);
            List<Component> lore = loreOpt.isPresent() && loreOpt.get().getLines() != null ? loreOpt.get().getLines() : List.of();
            boolean found = hasPart(name.get(), m) || lore.stream().anyMatch(l -> hasPart(l, m));
            if (bridge.debug && (found || !lore.isEmpty())) {
                bridge.dbg((custom.isPresent() ? "custom_name " : "item_name ") + cps(name.get())
                        + " | lore=" + lore.size() + (lore.isEmpty() ? "" : " first: " + cps(lore.get(0)))
                        + " | tooltip glyph " + (found ? "FOUND" : "not found"));
            }
            if (!found) return false;

            List<String> codes = new ArrayList<>(lore.size() + 1);
            Line nameLine = rewriteLine(name.get(), m);
            codes.add(nameLine.code());
            List<Component> newLore = new ArrayList<>(lore.size());
            for (Component l : lore) {
                Line line = rewriteLine(l, m);
                codes.add(line.code());
                newLore.add(line.component());
            }
            // Root keeps the original style (MMOItems sets italic:false there; Geyser italicises custom names otherwise)
            // White, undecorated header: Geyser then writes no reset between its digit codes; the name's own style follows.
            Component head = Component.text(header(m, codes), NamedTextColor.WHITE)
                    .decoration(TextDecoration.ITALIC, false).decoration(TextDecoration.BOLD, false).decoration(TextDecoration.OBFUSCATED, false);
            Component newName = Component.empty().style(name.get().style()).append(head).append(nameLine.component());
            if (custom.isPresent()) item.setComponent(ctCustom, newName);
            else item.setComponent(ctItem, newName);
            if (loreOpt.isPresent()) {
                item.setComponent(ctLore, new com.github.retrooper.packetevents.protocol.component.builtin.item.ItemLore(newLore));
            }
            // Geyser writes the item's attribute modifiers ("+6 Attack Damage", from the base item's defaults when the
            // packet has none) as extra lines between the name and the lore, ignoring the hidden tooltip flag. Those
            // lines have no row in the header and push every line below them off its art. An explicit empty list
            // leaves Geyser nothing to write; this only changes what one Bedrock client is sent.
            item.setComponent(com.github.retrooper.packetevents.protocol.component.ComponentTypes.ATTRIBUTE_MODIFIERS,
                    com.github.retrooper.packetevents.protocol.component.builtin.item.ItemAttributeModifiers.EMPTY);
            bridge.dbg("rewrote -> rows " + String.join(" ", codes));
            return true;
        }
    }
}
