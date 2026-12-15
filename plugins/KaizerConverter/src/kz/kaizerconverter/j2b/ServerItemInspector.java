package kz.kaizerconverter.j2b;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.EquippableComponent;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Live Paper server item inspector: reads real {@link ItemStack} DataComponents
 * ({@code baseMaterial}, {@code item_model}, {@code custom_model_data}, {@code equippable} slot & asset,
 * {@code displayName}) directly from CraftEngine, ItemsAdder, Nexo, and Oraxen registries in memory —
 * giving Rainbow-level Geyser v2 mapping accuracy WITHOUT launching a Minecraft PC client!
 */
public final class ServerItemInspector {

    public record InspectedItem(
            String sourcePlugin,
            String pluginItemId,
            String baseMaterial,
            String itemModel,
            Integer customModelData,
            String displayName,
            String equipSlot,
            String equipmentAsset,
            boolean allowOffhand
    ) {
        public boolean isElytra() {
            return "minecraft:elytra".equals(baseMaterial)
                    || ("chest".equals(equipSlot) && equipmentAsset != null && equipmentAsset.contains("wing"));
        }

        public boolean isArmor() {
            if (equipSlot == null || equipSlot.isEmpty()) return false;
            return !isElytra() && (equipSlot.equals("head") || equipSlot.equals("chest")
                    || equipSlot.equals("legs") || equipSlot.equals("feet"));
        }
    }

    /**
     * What one item plugin gave back: {@code read} items, {@code failed} that threw, and the first error. An
     * {@code apiError} means the plugin's item API could not be used at all (nothing was read).
     */
    public record PluginStats(String plugin, int read, int failed, String firstError, String apiError) {}

    public record LiveScan(List<InspectedItem> items, List<PluginStats> plugins) {}

    /** Per-plugin tally while reading; one bad item never stops the rest. */
    private static final class Tally {
        final String plugin;
        int read;
        int failed;
        String firstError;
        String apiError;

        Tally(String plugin) { this.plugin = plugin; }

        void fail(String id, Throwable t) {
            failed++;
            if (firstError == null) firstError = id + ": " + describe(t);
        }

        PluginStats stats() { return new PluginStats(plugin, read, failed, firstError, apiError); }
    }

    private ServerItemInspector() {}

    /** Inspects all registered custom items on the live server (returns empty list in headless unit tests). */
    public static List<InspectedItem> inspectLiveServer() {
        return inspect().items();
    }

    /** Like {@link #inspectLiveServer()}, plus what each installed item plugin returned. */
    public static LiveScan inspect() {
        List<InspectedItem> out = new ArrayList<>();
        List<PluginStats> stats = new ArrayList<>();
        try {
            if (Bukkit.getServer() == null) return new LiveScan(out, stats);
        } catch (Throwable t) {
            return new LiveScan(out, stats);
        }
        run("CraftEngine", out, stats, ServerItemInspector::inspectCraftEngine);
        run("ItemsAdder", out, stats, ServerItemInspector::inspectItemsAdder);
        run("Nexo", out, stats, ServerItemInspector::inspectNexo);
        run("Oraxen", out, stats, ServerItemInspector::inspectOraxen);
        return new LiveScan(out, stats);
    }

    private interface Inspector {
        void inspect(List<InspectedItem> out, Tally tally) throws Throwable;
    }

    private static void run(String plugin, List<InspectedItem> out, List<PluginStats> stats, Inspector inspector) {
        if (Bukkit.getPluginManager().getPlugin(plugin) == null) return;
        Tally tally = new Tally(plugin);
        int before = out.size();
        try {
            inspector.inspect(out, tally);
        } catch (Throwable t) {
            tally.apiError = describe(t);
        }
        tally.read = out.size() - before;
        stats.add(tally.stats());
    }

    private static String describe(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String msg = root.getMessage();
        return root.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : " (" + msg.lines().findFirst().orElse("") + ")");
    }

    private static void inspectCraftEngine(List<InspectedItem> out, Tally tally) throws Throwable {
        Class<?> api = Class.forName("net.momirealms.craftengine.bukkit.api.CraftEngineItems");
        Method loaded = api.getMethod("loadedItems");
        Object res = loaded.invoke(null);
        if (!(res instanceof Map<?, ?> map)) return;
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String id = String.valueOf(e.getKey());
            try {
                Object customItem = e.getValue();
                if (customItem == null) continue;
                ItemStack stack = null;
                // CraftEngine 26.x uses buildBukkitItem(); older versions use buildItemStack()
                for (String mName : new String[]{"buildBukkitItem", "buildItemStack"}) {
                    if (stack != null) break;
                    try {
                        Method build = customItem.getClass().getMethod(mName);
                        Object built = build.invoke(customItem);
                        if (built instanceof ItemStack is) stack = is;
                    } catch (Throwable ignored) {}
                }
                if (stack == null) {
                    try {
                        Method build = customItem.getClass().getMethod("buildItemStack", int.class);
                        Object built = build.invoke(customItem, 1);
                        if (built instanceof ItemStack is) stack = is;
                    } catch (Throwable ignored) {}
                }
                if (stack != null && !stack.getType().isAir()) {
                    // Check CraftEngine's clientBoundMaterial() and ItemSettings.equipment()
                    String overrideBaseMat = null;
                    String overrideSlot = null;
                    String overrideAsset = null;
                    try {
                        Object cbMat = customItem.getClass().getMethod("clientBoundMaterial").invoke(customItem);
                        if (cbMat != null) overrideBaseMat = cbMat.toString().toLowerCase(Locale.ROOT);
                    } catch (Throwable ignored) {}
                    try {
                        Object settings = customItem.getClass().getMethod("settings").invoke(customItem);
                        if (settings != null) {
                            Object itemEq = settings.getClass().getMethod("equipment").invoke(settings);
                            if (itemEq != null) {
                                Object eqData = itemEq.getClass().getMethod("equipmentData").invoke(itemEq);
                                if (eqData != null) {
                                    Object slotObj = eqData.getClass().getMethod("slot").invoke(eqData);
                                    if (slotObj != null) overrideSlot = normalizeSlot(slotObj.toString());
                                    Object aid = eqData.getClass().getMethod("assetId").invoke(eqData);
                                    if (aid != null) overrideAsset = aid.toString().toLowerCase(Locale.ROOT);
                                }
                                if (overrideAsset == null) {
                                    Object eqObj = itemEq.getClass().getMethod("equipment").invoke(itemEq);
                                    if (eqObj != null) {
                                        Object aid = eqObj.getClass().getMethod("assetId").invoke(eqObj);
                                        if (aid != null) overrideAsset = aid.toString().toLowerCase(Locale.ROOT);
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                    extractFromStack("CraftEngine", id, stack, overrideBaseMat, overrideSlot, overrideAsset, out);
                }
            } catch (Throwable t) {
                tally.fail(id, t);
            }
        }
    }

    private static void inspectItemsAdder(List<InspectedItem> out, Tally tally) throws Throwable {
        Class<?> cs = Class.forName("dev.lone.itemsadder.api.CustomStack");
        Method getIds = cs.getMethod("getNamespacedIdsInRegistry");
        Method getInst = cs.getMethod("getInstance", String.class);
        Method getStack = cs.getMethod("getItemStack");
        Object ids = getIds.invoke(null);
        if (!(ids instanceof Collection<?> col)) return;
        for (Object idObj : col) {
            String id = String.valueOf(idObj);
            try {
                Object inst = getInst.invoke(null, id);
                if (inst == null) continue;
                Object st = getStack.invoke(inst);
                if (st instanceof ItemStack is && !is.getType().isAir()) {
                    extractFromStack("ItemsAdder", id, is, out);
                }
            } catch (Throwable t) {
                tally.fail(id, t);
            }
        }
    }

    private static void inspectNexo(List<InspectedItem> out, Tally tally) throws Throwable {
        Class<?> api = Class.forName("com.nexomc.nexo.api.NexoItems");
        inspectBuilders("Nexo", api.getMethod("itemNames"), api.getMethod("itemFromId", String.class), out, tally);
    }

    private static void inspectOraxen(List<InspectedItem> out, Tally tally) throws Throwable {
        Class<?> api = Class.forName("io.th0rgal.oraxen.api.OraxenItems");
        inspectBuilders("Oraxen", api.getMethod("getItemNames"), api.getMethod("getItemById", String.class), out, tally);
    }

    /** Nexo / Oraxen: a static id list plus an id -> ItemBuilder lookup whose {@code build()} gives the stack. */
    private static void inspectBuilders(String plugin, Method names, Method byId,
                                        List<InspectedItem> out, Tally tally) throws Throwable {
        Object res = names.invoke(null);
        if (!(res instanceof Collection<?> col)) return;
        for (Object idObj : col) {
            String id = String.valueOf(idObj);
            try {
                Object builder = byId.invoke(null, id);
                if (builder == null) continue;
                Method build = builder.getClass().getMethod("build");
                Object st = build.invoke(builder);
                if (st instanceof ItemStack is && !is.getType().isAir()) {
                    extractFromStack(plugin, id, is, out);
                }
            } catch (Throwable t) {
                tally.fail(id, t);
            }
        }
    }

    private static void extractFromStack(String srcPlugin, String id, ItemStack stack, List<InspectedItem> out) {
        extractFromStack(srcPlugin, id, stack, null, null, null, out);
    }

    private static void extractFromStack(
            String srcPlugin, String id, ItemStack stack,
            String overrideBaseMat, String overrideSlot, String overrideAsset,
            List<InspectedItem> out
    ) {
        String baseMat = (overrideBaseMat != null && !overrideBaseMat.isBlank())
                ? (overrideBaseMat.contains(":") ? overrideBaseMat : "minecraft:" + overrideBaseMat)
                : ("minecraft:" + stack.getType().getKey().getKey().toLowerCase(Locale.ROOT));
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return;

        String itemModel = null;
        try {
            if (meta.hasItemModel()) {
                NamespacedKey mk = meta.getItemModel();
                if (mk != null) itemModel = mk.asString().toLowerCase(Locale.ROOT);
            }
        } catch (Throwable ignored) {}
        // CraftEngine items sometimes apply item_model via clientbound network processor; fallback to plugin item id ("ns:key")
        if (itemModel == null && "CraftEngine".equals(srcPlugin) && id != null && id.contains(":")) {
            itemModel = id.toLowerCase(Locale.ROOT);
        }

        Integer cmd = null;
        try {
            if (meta.hasCustomModelData()) {
                cmd = meta.getCustomModelData();
            }
        } catch (Throwable ignored) {}
        if (cmd == null) {
            try {
                if (meta.hasCustomModelDataComponent()) {
                    var floats = meta.getCustomModelDataComponent().getFloats();
                    if (floats != null && !floats.isEmpty()) {
                        cmd = Math.round(floats.get(0));
                    }
                }
            } catch (Throwable ignored) {}
        }

        if (itemModel == null && cmd == null) return;

        String displayName = prettifyId(id);
        try {
            Component dn = meta.displayName();
            if (dn != null) {
                String plain = PlainTextComponentSerializer.plainText().serialize(dn).trim();
                if (!plain.isEmpty()) displayName = plain;
            }
        } catch (Throwable ignored) {}

        String equipSlot = overrideSlot;
        String equipAsset = overrideAsset;
        try {
            if (meta.hasEquippable()) {
                EquippableComponent eq = meta.getEquippable();
                EquipmentSlot slot = eq.getSlot();
                if (equipSlot == null) equipSlot = normalizeSlot(slot.name());
                NamespacedKey asset = eq.getModel();
                if (equipAsset == null && asset != null) equipAsset = asset.asString().toLowerCase(Locale.ROOT);
            }
        } catch (Throwable ignored) {}

        // Also detect vanilla armor base material slot when equippable wasn't overridden
        if (equipSlot == null) {
            if (baseMat.endsWith("_helmet")) equipSlot = "head";
            else if (baseMat.endsWith("_chestplate")) equipSlot = "chest";
            else if (baseMat.endsWith("_leggings")) equipSlot = "legs";
            else if (baseMat.endsWith("_boots")) equipSlot = "feet";
        }

        out.add(new InspectedItem(srcPlugin, id, baseMat, itemModel, cmd, displayName, equipSlot, equipAsset, true));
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

    /** Indexes live inspected items by itemModel and by "baseMat|cmd" for fast lookup during J2B conversion. */
    public static Map<String, InspectedItem> indexByModel(List<InspectedItem> items) {
        Map<String, InspectedItem> m = new LinkedHashMap<>();
        for (InspectedItem it : items) {
            if (it.itemModel() != null) m.putIfAbsent(it.itemModel(), it);
        }
        return m;
    }

    public static Map<String, InspectedItem> indexByCmd(List<InspectedItem> items) {
        Map<String, InspectedItem> m = new LinkedHashMap<>();
        for (InspectedItem it : items) {
            if (it.customModelData() != null) m.putIfAbsent(it.baseMaterial() + "|" + it.customModelData(), it);
        }
        return m;
    }

    public static String prettifyId(String id) {
        String s = id == null ? "" : id;
        int col = s.indexOf(':');
        if (col >= 0) s = s.substring(col + 1);
        int sl = s.lastIndexOf('/');
        if (sl >= 0) s = s.substring(sl + 1);
        String[] parts = s.replace('-', '_').split("_");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1).toLowerCase(Locale.ROOT));
        }
        return sb.isEmpty() ? "Custom Item" : sb.toString();
    }
}
