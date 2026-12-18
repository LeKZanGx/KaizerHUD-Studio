package kz.kaizerconverter.j2b;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Reads Nexo and Oraxen item configs ({@code plugins/<Plugin>/items/**.yml}) for the same facts
 * {@link ServerItemInspector} gets from the running plugin: base material, item_model, custom_model_data
 * and equippable slot/asset. Used when the live read comes back empty or partial (the plugin threw on an
 * item, or had not finished loading), so items keep their real base material instead of a name guess.
 * Mirrors the Desktop app's Nexo/Oraxen YAML parser ({@code src-tauri/src/j2b/parsers.rs}).
 */
public final class ConfigItemReader {

    private ConfigItemReader() {}

    /** Items read from Nexo and Oraxen item configs under {@code pluginsDir}; never throws. */
    public static List<ServerItemInspector.InspectedItem> read(Path pluginsDir, List<String> errors) {
        List<ServerItemInspector.InspectedItem> out = new ArrayList<>();
        if (pluginsDir == null) return out;
        readPlugin(pluginsDir.resolve("Nexo").resolve("items"), "Nexo", "nexo", out, errors);
        readPlugin(pluginsDir.resolve("Oraxen").resolve("items"), "Oraxen", "oraxen", out, errors);
        return out;
    }

    /**
     * Live items first, then every config item the live read did not cover (matched by item_model, then by
     * base material + custom_model_data).
     */
    public static List<ServerItemInspector.InspectedItem> mergeMissing(
            List<ServerItemInspector.InspectedItem> live,
            List<ServerItemInspector.InspectedItem> fromConfig) {
        List<ServerItemInspector.InspectedItem> merged = new ArrayList<>(live);
        Set<String> models = new HashSet<>();
        Set<String> cmds = new HashSet<>();
        for (ServerItemInspector.InspectedItem it : live) {
            if (it.itemModel() != null) models.add(it.itemModel());
            if (it.customModelData() != null) cmds.add(it.baseMaterial() + "|" + it.customModelData());
        }
        for (ServerItemInspector.InspectedItem it : fromConfig) {
            boolean coveredByModel = it.itemModel() != null && models.contains(it.itemModel());
            boolean coveredByCmd = it.customModelData() != null
                    && cmds.contains(it.baseMaterial() + "|" + it.customModelData());
            if (coveredByModel || coveredByCmd) continue;
            merged.add(it);
            if (it.itemModel() != null) models.add(it.itemModel());
            if (it.customModelData() != null) cmds.add(it.baseMaterial() + "|" + it.customModelData());
        }
        return merged;
    }

    private static void readPlugin(Path itemsDir, String plugin, String namespace,
                                   List<ServerItemInspector.InspectedItem> out, List<String> errors) {
        if (!Files.isDirectory(itemsDir)) return;
        List<Path> files;
        try (Stream<Path> walk = Files.walk(itemsDir)) {
            files = walk.filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return n.endsWith(".yml") || n.endsWith(".yaml");
                    })
                    .sorted()
                    .toList();
        } catch (IOException e) {
            if (errors != null) errors.add(plugin + " items folder: " + e.getMessage());
            return;
        }
        // The same id in two files: the one loaded last wins, as in the plugin itself.
        Map<String, ServerItemInspector.InspectedItem> byId = new LinkedHashMap<>();
        for (Path file : files) {
            YamlConfiguration yaml = new YamlConfiguration();
            try {
                yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
            } catch (Exception e) {
                if (errors != null) errors.add(plugin + " " + itemsDir.relativize(file) + ": " + firstLine(e.getMessage()));
                continue;
            }
            for (String id : yaml.getKeys(false)) {
                ConfigurationSection item = yaml.getConfigurationSection(id);
                if (item == null) continue;
                ServerItemInspector.InspectedItem parsed = parseItem(plugin, namespace, id, item);
                if (parsed != null) {
                    byId.remove(id);
                    byId.put(id, parsed);
                }
            }
        }
        out.addAll(byId.values());
    }

    static ServerItemInspector.InspectedItem parseItem(String plugin, String namespace, String id,
                                                        ConfigurationSection item) {
        ConfigurationSection pack = item.getConfigurationSection("Pack");
        if (pack == null) return null;
        String material = item.getString("material", "PAPER").trim().toLowerCase(Locale.ROOT);
        if (material.isEmpty()) material = "paper";
        String baseMat = material.contains(":") ? material : "minecraft:" + material;

        Integer cmd = pack.isInt("custom_model_data") ? Integer.valueOf(pack.getInt("custom_model_data")) : null;

        ConfigurationSection comps = item.getConfigurationSection("Components");
        String itemModel = comps != null ? lower(comps.getString("item_model")) : null;
        // Nexo gives every item an item_model of nexo:<id>; Oraxen only when the config sets one.
        if (itemModel == null && "nexo".equals(namespace)) itemModel = namespace + ":" + id.toLowerCase(Locale.ROOT);
        if (itemModel == null && cmd == null) return null;

        String slot = null;
        String asset = null;
        ConfigurationSection equip = comps != null ? comps.getConfigurationSection("equippable") : null;
        if (equip != null) {
            slot = normalizeSlot(equip.getString("slot"));
            asset = lower(equip.getString("asset_id", equip.getString("model")));
        }
        if (slot == null) {
            if (baseMat.endsWith("_helmet")) slot = "head";
            else if (baseMat.endsWith("_chestplate")) slot = "chest";
            else if (baseMat.endsWith("_leggings")) slot = "legs";
            else if (baseMat.endsWith("_boots")) slot = "feet";
        }

        String name = firstNonBlank(item.getString("itemname"), item.getString("customname"), item.getString("displayname"));
        String displayName = name != null ? stripFormatting(name) : "";
        if (displayName.isBlank()) displayName = ServerItemInspector.prettifyId(id);

        return new ServerItemInspector.InspectedItem(plugin, id, baseMat, itemModel, cmd, displayName, slot, asset, true);
    }

    private static String normalizeSlot(String raw) {
        if (raw == null) return null;
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "HEAD", "HELMET" -> "head";
            case "CHEST", "CHESTPLATE", "BODY" -> "chest";
            case "LEGS", "LEGGINGS" -> "legs";
            case "FEET", "BOOTS" -> "feet";
            default -> null;
        };
    }

    private static String lower(String s) {
        return s == null || s.isBlank() ? null : s.trim().toLowerCase(Locale.ROOT);
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) if (v != null && !v.isBlank()) return v;
        return null;
    }

    /** Drops MiniMessage tags and legacy {@code &x}/{@code §x} codes. */
    static String stripFormatting(String s) {
        return s.replaceAll("<[^<>]*>", "").replaceAll("[&§][0-9a-fk-orA-FK-ORxX#]", "").trim();
    }

    private static String firstLine(String s) {
        if (s == null) return "unreadable";
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }
}
