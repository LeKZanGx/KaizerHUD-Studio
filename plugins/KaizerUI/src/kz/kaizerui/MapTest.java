package kz.kaizerui;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.TitlePart;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Test: a live map on the Bedrock HUD, drawn by JSON UI only (resource pack, no glyphs, no add-on).
 *
 * Every map cell is an image; the server picks its colour picture (textures/kaizerui_map/c??.png) through the
 * SUBTITLE: "KZMgQQ" + 2 letters per cell, 32 x 32 cells, one string (~2 KB). The subtitle is ours alone:
 * KaizerMultiBar sends the HUD data as the title only (its subtitle is null), and the HUD pack hides the whole
 * title panel, subtitle included, while the title holds HUD data. A title from another plugin pauses the map
 * until that title is gone, so its own subtitle shows (and ours never shows under it); then the map is sent again.
 * Only a changed map is sent, so standing still sends nothing.
 *
 * Letters only, and no "#": JSON UI read slices that looked like numbers ("00") or began with "#" wrongly.
 */
final class MapTest {

    static final int CELLS = 32;
    static final String HEAD = "KZMgQQ";
    private static final String HUD_TITLE = "@zelisce/custom_bossbars";
    /** KaizerMultiBar's extra HUD banks: "@kz1:" ... "@kz7:" */
    private static final java.util.regex.Pattern HUD_BANK = java.util.regex.Pattern.compile("@kz\\d+:");
    private static final String PACK_UUID = "5d0a9c3e-71b4-4f2a-8c6d-3e9b1a7f0c42";
    private static final String MODULE_UUID = "a8e4f1c2-6b3d-4e7a-9f05-1c2d3e4f5a6b";

    private final KaizerUIPlugin plugin;
    private final Minimap map;

    private static final class Test {
        int step = 2;
        volatile String last;            // last map string sent
        volatile long pausedUntil;       // another plugin's title is on screen until then (ms)
        volatile long titleMs = 5000;    // how long that plugin's titles stay (from its times packet)
    }

    /** read from the netty thread (packet listener) too */
    private final Map<UUID, Test> tests = new ConcurrentHashMap<>();

    MapTest(KaizerUIPlugin plugin, Minimap map) {
        this.plugin = plugin;
        this.map = map;
    }

    /** on / off */
    String set(Player p, String mode, int step) {
        Test old = tests.remove(p.getUniqueId());
        if (old != null) off(p);
        if (mode.equals("off")) return "&7Map test off.";
        if (!plugin.isBedrock(p)) return "&cThe map test is for Bedrock players (it uses the Bedrock pack).";
        if (!map.settings().mapTest()) return "&cSet &fminimap.map-test: true&c, /kui reload, then rejoin on Bedrock to get the test pack.";
        Test n = new Test();
        n.step = Math.max(1, Math.min(4, step));
        tests.put(p.getUniqueId(), n);
        Impl.start(this);
        return "&aMap test on: " + (CELLS * n.step) + " x " + (CELLS * n.step) + " blocks. &7Rejoin first if you never got KaizerUI_maptest.mcpack.";
    }

    void stop() {
        for (UUID id : tests.keySet()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) off(p);
        }
        tests.clear();
        Impl.stop();
    }

    /** "KZMgOFF": the store keeps it, and the map hides (it shows only "KZMgQQ...") */
    private static void off(Player p) {
        try { p.sendTitlePart(TitlePart.SUBTITLE, Component.text(HEAD.substring(0, 4) + "OFF")); } catch (Throwable ignored) {}
    }

    private static void clear(Player p) {
        try { p.sendTitlePart(TitlePart.SUBTITLE, Component.empty()); } catch (Throwable ignored) {}
    }

    /** called by the minimap every tick */
    void tick(long tick) {
        if (tests.isEmpty() || tick % 4 != 0) return;
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Test>> it = tests.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Test> e = it.next();
            Player p = Bukkit.getPlayer(e.getKey());
            if (p == null || !p.isOnline()) { it.remove(); continue; }
            Test t = e.getValue();
            if (now < t.pausedUntil) continue;   // another plugin's title is showing
            String s = HEAD + cells(map.frameFor(p), t.step);
            if (s.equals(t.last)) continue;     // unchanged: nothing is sent
            t.last = s;
            p.sendTitlePart(TitlePart.SUBTITLE, Component.text(s));
        }
    }

    /* ───────────── packets: other plugins' titles ───────────── */

    /** a title / subtitle went out to this player (netty thread) */
    void onTitlePacket(UUID id, String kind, String plain, int fadeIn, int stay, int fadeOut) {
        Test t = tests.get(id);
        if (t == null) return;
        switch (kind) {
            case "times" -> t.titleMs = (long) (fadeIn + stay + fadeOut) * 50L;
            case "title" -> {
                if (plain == null || plain.isEmpty() || isHud(plain)) return;   // KaizerMultiBar's HUD data
                t.pausedUntil = System.currentTimeMillis() + t.titleMs + 250;
                note(id, "title", plain, t.titleMs);
                // our map data is still the subtitle: the pack hides the title panel while it is, so blank it
                // (the other plugin then shows its title; it sent no subtitle of its own)
                if (t.last != null) {
                    t.last = null;   // send the map again once it is gone
                    Player p = Bukkit.getPlayer(id);
                    if (p != null) Sched.entity(plugin, p, () -> { if (p.isOnline()) clear(p); });
                }
            }
            case "subtitle" -> {
                if (plain == null || plain.isEmpty() || plain.startsWith(HEAD.substring(0, 4))) return;   // ours, or our blank one
                t.pausedUntil = Math.max(t.pausedUntil, System.currentTimeMillis() + t.titleMs + 250);
                note(id, "subtitle", plain, t.titleMs);
                t.last = null;
            }
            case "clear" -> t.last = null;   // a reset wipes our subtitle: send it again
            default -> { }
        }
    }

    private static boolean isHud(String plain) {
        return plain.contains(HUD_TITLE) || HUD_BANK.matcher(plain).find();
    }

    /** console: which title paused the map (once per text) */
    private final java.util.Set<String> noted = ConcurrentHashMap.newKeySet();

    private void note(UUID id, String kind, String plain, long ms) {
        String head = plain.length() > 40 ? plain.substring(0, 40) + "..." : plain;
        if (noted.size() < 50 && noted.add(kind + head)) {
            Bukkit.getLogger().info("[KaizerUI] Map test: paused " + (ms / 1000.0) + " s for another plugin's " + kind + ": \"" + head + "\"");
        }
    }

    private static final class Impl {
        private static com.github.retrooper.packetevents.event.PacketListenerCommon listener;
        private static volatile MapTest owner;

        static void start(MapTest m) {
            owner = m;
            if (listener != null || !CameraHook.available()) return;
            try {
                listener = com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().registerListener(
                        new com.github.retrooper.packetevents.event.PacketListenerAbstract(
                                com.github.retrooper.packetevents.event.PacketListenerPriority.MONITOR) {
                            @Override
                            public void onPacketSend(com.github.retrooper.packetevents.event.PacketSendEvent e) {
                                MapTest mt = owner;
                                if (mt == null || e.getUser() == null || e.getUser().getUUID() == null || e.isCancelled()) return;
                                UUID id = e.getUser().getUUID();
                                if (!mt.tests.containsKey(id)) return;
                                var type = e.getPacketType();
                                try {
                                    if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_TITLE_TEXT) {
                                        var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleText(e);
                                        mt.onTitlePacket(id, "title", plain(w.getTitle()), 0, 0, 0);
                                    } else if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_TITLE_SUBTITLE) {
                                        var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleSubtitle(e);
                                        mt.onTitlePacket(id, "subtitle", plain(w.getSubtitle()), 0, 0, 0);
                                    } else if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.SET_TITLE_TIMES) {
                                        var w = new com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetTitleTimes(e);
                                        mt.onTitlePacket(id, "times", null, w.getFadeInTicks(), w.getStayTicks(), w.getFadeOutTicks());
                                    } else if (type == com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server.CLEAR_TITLES) {
                                        mt.onTitlePacket(id, "clear", null, 0, 0, 0);
                                    }
                                } catch (Throwable ignored) {
                                }
                            }
                        });
            } catch (Throwable t) {
                Bukkit.getLogger().warning("[KaizerUI] Map test could not watch titles: " + t);
            }
        }

        static void stop() {
            owner = null;
            if (listener != null) {
                try { com.github.retrooper.packetevents.PacketEvents.getAPI().getEventManager().unregisterListener(listener); } catch (Throwable ignored) {}
                listener = null;
            }
        }

        private static String plain(Component c) {
            return c == null ? "" : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c);
        }
    }

    /* ───────────── the map ───────────── */

    /** palette index of map cell (col, row): the 128 x 128 frame has the player at pixel 64 */
    private static int cell(byte[] img, int col, int row, int step) {
        if (col == CELLS / 2 && row == CELLS / 2) return -1;   // the player
        int px = 64 + (col - CELLS / 2) * step, py = 64 + (row - CELLS / 2) * step;
        if (px < 0 || py < 0 || px >= Minimap.SIZE || py >= Minimap.SIZE) return 0;
        return img[py * Minimap.SIZE + px] & 0xFF;
    }

    /** Two letters per cell ("aa" = nothing, "zz" = the player) */
    private static String code(int idx) {
        if (idx < 0) return "zz";
        if ((idx >> 2) == 0) idx = 0;
        return "" + (char) ('a' + idx / 26) + (char) ('a' + idx % 26);
    }

    private static String cells(byte[] img, int step) {
        StringBuilder sb = new StringBuilder(CELLS * CELLS * 2);
        for (int r = 0; r < CELLS; r++)
            for (int c = 0; c < CELLS; c++) sb.append(code(cell(img, c, r, step)));
        return sb.toString();
    }

    /** RGB of a map palette index, -1 for none */
    @SuppressWarnings("deprecation")
    static int paletteRgb(int idx) {
        if ((idx >> 2) == 0) return -1;
        try {
            java.awt.Color c = org.bukkit.map.MapPalette.getColor((byte) idx);
            return c.getAlpha() < 128 ? -1 : (c.getRGB() & 0xFFFFFF);
        } catch (Throwable t) {
            return -1;
        }
    }

    /* ───────────── the test pack ───────────── */

    /** plugins/KaizerUI/bedrock/KaizerUI_maptest.mcpack */
    void writePack() {
        File out = new File(new File(plugin.getDataFolder(), "bedrock"), "KaizerUI_maptest.mcpack");
        out.getParentFile().mkdirs();
        String ui = uiJson();
        String manifestTpl = "{\"format_version\":2,\"header\":{\"name\":\"KaizerUI Map Test\",\"description\":\"Live map on the HUD (test)\","
                + "\"uuid\":\"" + PACK_UUID + "\",\"version\":[VER],\"min_engine_version\":[1,21,0]},"
                + "\"modules\":[{\"type\":\"resources\",\"uuid\":\"" + MODULE_UUID + "\",\"version\":[VER]}]}";
        // The game's title panel shows the subtitle as text: hide it while the subtitle is map data. The rule
        // keeps the HUD pack's own one (hide while the title is HUD data), so whichever pack's copy wins,
        // the HUD and the map both stay hidden and other plugins' titles still show.
        String hud = "{\"namespace\":\"hud\","
                + "\"hud_title_text\":{\"bindings\":["
                + "{\"binding_name\":\"#hud_title_text_string\",\"binding_type\":\"global\"},"
                + "{\"binding_name\":\"#hud_subtitle_text_string\",\"binding_type\":\"global\"},"
                + "{\"binding_type\":\"view\",\"source_property_name\":\"((((#hud_title_text_string - '" + HUD_TITLE + "') = #hud_title_text_string)"
                + " and ((#hud_title_text_string - '@kz') = #hud_title_text_string))"
                + " and ((#hud_subtitle_text_string - '" + HEAD.substring(0, 4) + "') = #hud_subtitle_text_string))\",\"target_property_name\":\"#visible\"}]},"
                + "\"root_panel\":{\"modifications\":[{\"array_name\":\"controls\",\"operation\":\"insert_back\",\"value\":[{\"kz_map_store@kaizerui_maptest.store\":{}}]},"
                + "{\"array_name\":\"controls\",\"operation\":\"insert_back\",\"value\":[{\"kz_maptest@kaizerui_maptest.root\":{}}]}]}}";
        try {
            Map<String, byte[]> files = new java.util.LinkedHashMap<>();
            files.put("ui/_ui_defs.json", "{\"ui_defs\":[\"ui/kaizerui_maptest.json\"]}".getBytes(StandardCharsets.UTF_8));
            files.put("ui/hud_screen.json", hud.getBytes(StandardCharsets.UTF_8));
            files.put("ui/kaizerui_maptest.json", ui.getBytes(StandardCharsets.UTF_8));
            files.put("textures/kaizerui_map/c" + code(0) + ".png", png(0x00000000));
            files.put("textures/kaizerui_map/czz.png", png(0xFFFF3030));
            for (int i = 4; i < 256; i++) {
                int rgb = paletteRgb(i);
                if (rgb >= 0) files.put("textures/kaizerui_map/c" + code(i) + ".png", png(0xFF000000 | rgb));
            }
            // the version follows every file, small parts only (large ones stopped Bedrock from joining)
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            for (Map.Entry<String, byte[]> e : files.entrySet()) { crc.update(e.getKey().getBytes(StandardCharsets.UTF_8)); crc.update(e.getValue()); }
            String ver = "1," + (crc.getValue() / 1000 % 1000) + "," + (crc.getValue() % 1000);
            Map<String, byte[]> all = new java.util.LinkedHashMap<>();
            all.put("manifest.json", manifestTpl.replace("VER", ver).getBytes(StandardCharsets.UTF_8));
            all.putAll(files);
            GeyserPacks.writeZip(out.toPath(), all);
        } catch (IOException e) {
            plugin.getLogger().warning("Map test: could not write " + out + ": " + e);
            return;
        }
        GeyserPacks.use(plugin, "maptest", out.toPath());
    }

    private static byte[] png(int argb) throws IOException {
        // 4 x 4: Bedrock showed 1 x 1 pictures as the missing texture
        BufferedImage im = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 4; y++) for (int x = 0; x < 4; x++) im.setRGB(x, y, argb);
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        ImageIO.write(im, "png", b);
        return b.toByteArray();
    }

    private static String pct(double v) {
        return "\"" + String.format(java.util.Locale.ROOT, "%.4f", v) + "%\"";
    }

    /** a size of v% plus 1 px (cells overlap their neighbours a little: no seams) */
    private static String pctPlus(double v) {
        return "\"" + String.format(java.util.Locale.ROOT, "%.4f", v) + "%+1px\"";
    }

    /** one panel reads the subtitle; 32 x 32 pictures each take their 2 letters from it */
    static String uiJson() {
        StringBuilder sb = new StringBuilder(1 << 19);
        sb.append("{\"namespace\":\"kaizerui_maptest\",");
        // the store (as the HUD pack keeps its title): copies the subtitle when it is a new map, and keeps it
        // after the game clears the subtitle, so a still map stays on screen (the copy runs only on
        // visibility_changed: the panel turns visible for that one update, then hides as both are equal)
        sb.append("\"store\":{\"type\":\"panel\",\"size\":[0,0],\"property_bag\":{\"#kzm_saved\":\"\"},\"bindings\":[")
                .append("{\"binding_name\":\"#hud_subtitle_text_string\",\"binding_type\":\"global\"},")
                .append("{\"binding_name\":\"#hud_subtitle_text_string\",\"binding_name_override\":\"#kzm_saved\",\"binding_type\":\"global\",\"binding_condition\":\"visibility_changed\"},")
                .append("{\"binding_type\":\"view\",\"source_property_name\":\"((not (#hud_subtitle_text_string = #kzm_saved)) and (not ((#hud_subtitle_text_string - '")
                .append(HEAD, 0, 4).append("') = #hud_subtitle_text_string)))\",\"target_property_name\":\"#visible\"}]},");
        sb.append("\"root\":{\"type\":\"panel\",\"size\":[\"100%\",\"100%\"],\"layer\":30,\"controls\":[");
        sb.append("{\"grid_map\":{\"type\":\"panel\",\"size\":[96,96],\"anchor_from\":\"top_right\",\"anchor_to\":\"top_right\",\"offset\":[-6,30],\"controls\":[");
        sb.append("{\"bg\":{\"type\":\"image\",\"texture\":\"textures/ui/white_background\",\"color\":[0,0,0],\"alpha\":0.45,\"size\":[\"100%+4px\",\"100%+4px\"],\"layer\":0}},");
        sb.append("{\"kzm\":{\"type\":\"panel\",\"size\":[\"100%\",\"100%\"],\"layer\":1,\"bindings\":[");
        sb.append("{\"binding_type\":\"view\",\"source_control_name\":\"kz_map_store\",\"source_property_name\":\"(#kzm_saved - '§r')\",\"target_property_name\":\"#s\"},");
        sb.append("{\"binding_type\":\"view\",\"source_property_name\":\"(('%.").append(HEAD.length()).append("s' * #s) = '")
                .append(HEAD).append("')\",\"target_property_name\":\"#visible\"}");
        sb.append("],\"controls\":[");
        double cw = 100.0 / CELLS;
        for (int r = 0; r < CELLS; r++) {
            for (int c = 0; c < CELLS; c++) {
                int k = r * CELLS + c, s = HEAD.length() + 2 * k, e = s + 2;
                if (k > 0) sb.append(',');
                sb.append("{\"c").append(k).append("\":{\"type\":\"image\",\"texture\":\"textures/kaizerui_map/caa\",\"keep_ratio\":false,\"size\":[")
                        .append(pctPlus(cw)).append(',').append(pctPlus(cw)).append("],\"offset\":[").append(pct(c * cw)).append(',').append(pct(r * cw))
                        .append("],\"anchor_from\":\"top_left\",\"anchor_to\":\"top_left\",\"bindings\":[{\"binding_type\":\"view\",\"source_control_name\":\"kzm\",")
                        .append("\"resolve_ancestor_scope\":true,\"source_property_name\":\"('textures/kaizerui_map/c' + (('%.")
                        .append(e).append("s' * #s) - ('%.").append(s).append("s' * #s)))\",\"target_property_name\":\"#texture\"}]}}");
            }
        }
        sb.append("]}}]}}]}}");
        return sb.toString();
    }
}
