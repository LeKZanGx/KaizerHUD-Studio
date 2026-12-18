package kz.kaizercore;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Optional zero-dependency reflection bridge for zAuctionHouse (v4+).
 * Powers live player-market templates (e.g. {@code kaizer_market}) in both
 * Java Real Mouse (Dialog) and Bedrock Dynamic HUD with real listings, search,
 * categories, sorting, pagination, buying, selling, canceling, and claiming.
 */
final class AuctionHook implements Listener {

    static final int PAGE_SIZE = 20;
    private static final long SNAPSHOT_TTL_MS = 250L;
    private static final DecimalFormat COMMA = new DecimalFormat("#,##0.##");
    private static final LegacyComponentSerializer AMP_HEX_SER = LegacyComponentSerializer.builder()
            .character('&').hexColors().build();

    private final KaizerCorePlugin plugin;
    private final Map<UUID, ViewState> views = new ConcurrentHashMap<>();
    private final Map<UUID, Long> suppressChestUntilMs = new ConcurrentHashMap<>();

    // Cached reflection handles for zAuctionHouse v4
    private volatile boolean probed;
    private volatile boolean available;
    private volatile Plugin zahPlugin;
    private volatile Object auctionManager;
    private volatile Object purchaseService;
    private volatile Object removeService;
    private volatile Object claimService;
    private volatile Object stListed, stExpired, stPurchased;
    private volatile Object statusAvailable, statusPurchaseConfirm;
    private volatile Method mGetItems;
    private volatile Method mPurchaseItem;
    private volatile Method mRemoveSelling, mRemoveExpired, mRemovePurchased;
    private volatile Method mClaimMoney;
    // Item methods
    private volatile Method mItemId, mSellerUuid, mSellerName, mBuyerUuid, mPrice, mFormattedPrice;
    private volatile Method mRemainingTime, mCreatedAt, mExpiredAt, mIsExpired, mAmount, mItemDisplay, mCategories;
    private volatile Method mGetItemStack, mBuildItemStack, mCategoryId;
    private volatile Method mGetStatus, mSetStatus, mTryReserve;

    private static final class ViewState {
        String tab = "market";       // market | my | expired
        String category = "all";     // all | weapons | tools | ores | blocks | food | potions | misc
        String sort = "newest";      // newest | price_asc | price_desc | expiring
        String search = "";
        int page = 1;
        int selectedSlot = 1;
        int selectedItemId = -1;
        long snapshotMs;
        Snapshot snapshot;
    }

    static final class Listing {
        final Object handle;
        final String source;         // listed | expired | purchased
        final int id;
        final UUID sellerUuid;
        final String sellerName;
        final BigDecimal price;
        final String formattedPrice;
        final String shortPrice;
        final String unitPrice;
        final String remainingShort;
        final String remainingFull;
        final String listedAgo;
        final long createdMs;
        final long expiredMs;
        final int amount;
        final String displayName;
        final String styledName;
        final ItemStack stack;
        final Set<String> categories;
        final boolean isBid;

        Listing(Object handle, String source, int id, UUID sellerUuid, String sellerName,
                BigDecimal price, String formattedPrice, String shortPrice, String unitPrice,
                String remainingShort, String remainingFull, String listedAgo,
                long createdMs, long expiredMs, int amount, String displayName, String styledName,
                ItemStack stack, Set<String> categories, boolean isBid) {
            this.handle = handle;
            this.source = source;
            this.id = id;
            this.sellerUuid = sellerUuid;
            this.sellerName = sellerName;
            this.price = price;
            this.formattedPrice = formattedPrice;
            this.shortPrice = shortPrice;
            this.unitPrice = unitPrice;
            this.remainingShort = remainingShort;
            this.remainingFull = remainingFull;
            this.listedAgo = listedAgo;
            this.createdMs = createdMs;
            this.expiredMs = expiredMs;
            this.amount = amount;
            this.displayName = displayName;
            this.styledName = styledName;
            this.stack = stack;
            this.categories = categories;
            this.isBid = isBid;
        }
    }

    private static final class Snapshot {
        final List<Listing> pageItems;
        final int totalItems;
        final int page;
        final int totalPages;
        final int selectedIndex; // 0..19 or -1
        final Listing selected;

        Snapshot(List<Listing> pageItems, int totalItems, int page, int totalPages, int selectedIndex, Listing selected) {
            this.pageItems = pageItems;
            this.totalItems = totalItems;
            this.page = page;
            this.totalPages = totalPages;
            this.selectedIndex = selectedIndex;
            this.selected = selected;
        }
    }

    AuctionHook(KaizerCorePlugin plugin) {
        this.plugin = plugin;
    }

    void resetProbe() {
        probed = false;
        available = false;
        views.clear();
    }

    private static volatile boolean itemNameMetaChecked;
    private static volatile Method mHasItemName;
    private static volatile Method mItemName;

    void clearPlayer(UUID uuid) {
        if (uuid != null) {
            views.remove(uuid);
            suppressChestUntilMs.remove(uuid);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryOpen(InventoryOpenEvent ev) {
        if (ev.getPlayer() == null) return;
        Long until = suppressChestUntilMs.get(ev.getPlayer().getUniqueId());
        if (until != null) {
            if (System.currentTimeMillis() < until) {
                ev.setCancelled(true);
            } else {
                suppressChestUntilMs.remove(ev.getPlayer().getUniqueId(), until);
            }
        }
    }

    void invalidatePlayer(UUID uuid) {
        if (uuid == null) return;
        ViewState vs = views.get(uuid);
        if (vs != null) {
            vs.snapshotMs = 0L;
            vs.snapshot = null;
        }
    }

    void invalidateAll() {
        for (ViewState vs : views.values()) {
            vs.snapshotMs = 0L;
            vs.snapshot = null;
        }
    }

    boolean available() {
        if (!probed) probe();
        return available && zahPlugin != null && zahPlugin.isEnabled();
    }

    private synchronized void probe() {
        if (probed) return;
        probed = true;
        try {
            Plugin p = Bukkit.getPluginManager().getPlugin("zAuctionHouse");
            if (p == null || !p.isEnabled()) return;
            ClassLoader cl = p.getClass().getClassLoader();
            Class<?> cPlugin = Class.forName("fr.maxlego08.zauctionhouse.api.AuctionPlugin", false, cl);
            if (!cPlugin.isInstance(p)) return;
            Object mgr = cPlugin.getMethod("getAuctionManager").invoke(p);
            if (mgr == null) return;

            Class<?> cMgr = Class.forName("fr.maxlego08.zauctionhouse.api.AuctionManager", false, cl);
            Class<?> cStorage = Class.forName("fr.maxlego08.zauctionhouse.api.item.StorageType", false, cl);
            Class<?> cItem = Class.forName("fr.maxlego08.zauctionhouse.api.item.Item", false, cl);
            Class<?> cAuctionItem = Class.forName("fr.maxlego08.zauctionhouse.api.item.items.AuctionItem", false, cl);
            Class<?> cCat = Class.forName("fr.maxlego08.zauctionhouse.api.category.Category", false, cl);
            Class<?> cPurchase = Class.forName("fr.maxlego08.zauctionhouse.api.services.AuctionPurchaseService", false, cl);
            Class<?> cRemove = Class.forName("fr.maxlego08.zauctionhouse.api.services.AuctionRemoveService", false, cl);
            Class<?> cClaim = Class.forName("fr.maxlego08.zauctionhouse.api.services.AuctionClaimService", false, cl);

            @SuppressWarnings({"unchecked", "rawtypes"})
            Object listed = Enum.valueOf((Class<Enum>) cStorage, "LISTED");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object expired = Enum.valueOf((Class<Enum>) cStorage, "EXPIRED");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object purchased = Enum.valueOf((Class<Enum>) cStorage, "PURCHASED");

            this.zahPlugin = p;
            this.auctionManager = mgr;
            this.purchaseService = cMgr.getMethod("getPurchaseService").invoke(mgr);
            this.removeService = cMgr.getMethod("getRemoveService").invoke(mgr);
            this.claimService = cMgr.getMethod("getClaimService").invoke(mgr);
            this.stListed = listed;
            this.stExpired = expired;
            this.stPurchased = purchased;
            this.mGetItems = cMgr.getMethod("getItems", cStorage);
            this.mPurchaseItem = cPurchase.getMethod("purchaseItem", Player.class, cItem);
            this.mRemoveSelling = cRemove.getMethod("removeSellingItem", Player.class, cItem);
            this.mRemoveExpired = cRemove.getMethod("removeExpiredItem", Player.class, cItem);
            this.mRemovePurchased = cRemove.getMethod("removePurchasedItem", Player.class, cItem);
            this.mClaimMoney = cClaim.getMethod("claimMoney", Player.class);

            this.mItemId = cItem.getMethod("getId");
            this.mSellerUuid = cItem.getMethod("getSellerUniqueId");
            this.mSellerName = cItem.getMethod("getSellerName");
            this.mBuyerUuid = cItem.getMethod("getBuyerUniqueId");
            this.mPrice = cItem.getMethod("getPrice");
            this.mFormattedPrice = cItem.getMethod("getFormattedPrice");
            this.mRemainingTime = cItem.getMethod("getRemainingTime");
            this.mCreatedAt = cItem.getMethod("getCreatedAt");
            this.mExpiredAt = cItem.getMethod("getExpiredAt");
            this.mIsExpired = cItem.getMethod("isExpired");
            this.mAmount = cItem.getMethod("getAmount");
            this.mItemDisplay = cItem.getMethod("getItemDisplay");
            this.mCategories = cItem.getMethod("getCategories");
            this.mBuildItemStack = cItem.getMethod("buildItemStack", Player.class);
            this.mGetItemStack = cAuctionItem.getMethod("getItemStack");
            this.mCategoryId = cCat.getMethod("getId");
            try {
                Class<?> cStatus = Class.forName("fr.maxlego08.zauctionhouse.api.item.ItemStatus", false, cl);
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object avail = Enum.valueOf((Class<Enum>) cStatus, "AVAILABLE");
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object pConf = Enum.valueOf((Class<Enum>) cStatus, "IS_PURCHASE_CONFIRM");
                this.statusAvailable = avail;
                this.statusPurchaseConfirm = pConf;
                this.mGetStatus = cItem.getMethod("getStatus");
                this.mSetStatus = cItem.getMethod("setStatus", cStatus);
                try { this.mTryReserve = cItem.getMethod("tryReserve", cStatus, UUID.class); } catch (NoSuchMethodException ignored) {}
            } catch (Throwable ignored) {}

            this.available = true;
            plugin.getLogger().info("Hooked into zAuctionHouse v" + p.getPluginMeta().getVersion() + " for live Kaizer Market menus.");
        } catch (Throwable t) {
            this.available = false;
        }
    }

    private ViewState state(UUID id) {
        return views.computeIfAbsent(id, k -> new ViewState());
    }

    private Snapshot snapshot(Player p) {
        ViewState vs = state(p.getUniqueId());
        long now = System.currentTimeMillis();
        if (vs.snapshot != null && (now - vs.snapshotMs) < SNAPSHOT_TTL_MS) {
            return vs.snapshot;
        }
        List<Listing> all = fetchListings(p, vs);
        int total = all.size();
        int totalPages = Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
        if (vs.page < 1) vs.page = 1;
        if (vs.page > totalPages) vs.page = totalPages;
        int start = (vs.page - 1) * PAGE_SIZE;
        int end = Math.min(total, start + PAGE_SIZE);
        List<Listing> pageItems = start < end ? new ArrayList<>(all.subList(start, end)) : List.of();

        int selIdx = -1;
        if (vs.selectedItemId >= 0) {
            for (int i = 0; i < pageItems.size(); i++) {
                if (pageItems.get(i).id == vs.selectedItemId) { selIdx = i; break; }
            }
        }
        if (selIdx < 0 && !pageItems.isEmpty()) {
            selIdx = Math.max(0, Math.min(pageItems.size() - 1, vs.selectedSlot - 1));
            vs.selectedItemId = pageItems.get(selIdx).id;
            vs.selectedSlot = selIdx + 1;
        } else if (pageItems.isEmpty()) {
            vs.selectedItemId = -1;
        }
        Listing sel = selIdx >= 0 && selIdx < pageItems.size() ? pageItems.get(selIdx) : null;
        Snapshot snap = new Snapshot(pageItems, total, vs.page, totalPages, selIdx, sel);
        vs.snapshot = snap;
        vs.snapshotMs = now;
        return snap;
    }

    private List<Listing> fetchListings(Player p, ViewState vs) {
        if (!available()) return List.of();
        List<Listing> out = new ArrayList<>();
        UUID uid = p.getUniqueId();
        try {
            if ("expired".equals(vs.tab)) {
                collectItems(p, stExpired, "expired", uid, false, out);
                collectItems(p, stPurchased, "purchased", uid, true, out);
            } else {
                collectItems(p, stListed, "listed", "my".equals(vs.tab) ? uid : null, false, out);
            }
        } catch (Throwable ignored) {}

        // Filter by category and search
        String cat = vs.category == null ? "all" : vs.category.toLowerCase(Locale.ROOT);
        String q = vs.search == null ? "" : vs.search.trim().toLowerCase(Locale.ROOT);
        if (!"all".equals(cat) || !q.isEmpty()) {
            out.removeIf(l -> (!"all".equals(cat) && !matchesCategory(l, cat)) || (!q.isEmpty() && !matchesSearch(l, q)));
        }

        // Sort
        Comparator<Listing> cmp = switch (vs.sort) {
            case "price_asc" -> Comparator.comparing(l -> l.price);
            case "price_desc" -> Comparator.comparing((Listing l) -> l.price).reversed();
            case "expiring" -> Comparator.comparingLong(l -> l.expiredMs <= 0 ? Long.MAX_VALUE : l.expiredMs);
            default -> Comparator.comparingLong((Listing l) -> l.createdMs).reversed();
        };
        out.sort(cmp.thenComparingInt(l -> l.id));
        return out;
    }

    @SuppressWarnings("unchecked")
    private void collectItems(Player viewer, Object storageType, String source, UUID ownerFilter, boolean byBuyer, List<Listing> out) throws Exception {
        Object rawList = mGetItems.invoke(auctionManager, storageType);
        if (!(rawList instanceof List<?> items)) return;
        long now = System.currentTimeMillis();
        for (Object it : items) {
            if (it == null) continue;
            UUID sellerUuid = (UUID) mSellerUuid.invoke(it);
            UUID buyerUuid = (UUID) mBuyerUuid.invoke(it);
            if (ownerFilter != null) {
                if (byBuyer) {
                    if (!ownerFilter.equals(buyerUuid)) continue;
                } else {
                    if (!ownerFilter.equals(sellerUuid)) continue;
                }
            }
            if ("listed".equals(source)) {
                Boolean exp = (Boolean) mIsExpired.invoke(it);
                if (Boolean.TRUE.equals(exp)) continue;
            }
            int id = ((Number) mItemId.invoke(it)).intValue();
            String sellerName = strOr((String) mSellerName.invoke(it), "Unknown");
            BigDecimal price = (BigDecimal) mPrice.invoke(it);
            if (price == null) price = BigDecimal.ZERO;
            String fmtPrice = stripColors(strOr((String) mFormattedPrice.invoke(it), COMMA.format(price)));
            int amt = Math.max(1, ((Number) mAmount.invoke(it)).intValue());
            BigDecimal unit = price.divide(BigDecimal.valueOf(amt), 2, RoundingMode.HALF_UP);
            Date created = (Date) mCreatedAt.invoke(it);
            Date expired = (Date) mExpiredAt.invoke(it);
            long createdMs = created != null ? created.getTime() : now;
            long expiredMs = expired != null ? expired.getTime() : 0L;

            ItemStack stack = null;
            try {
                if (mGetItemStack.getDeclaringClass().isInstance(it)) {
                    stack = (ItemStack) mGetItemStack.invoke(it);
                }
            } catch (Throwable ignored) {}
            if (stack == null) {
                try { stack = (ItemStack) mBuildItemStack.invoke(it, viewer); } catch (Throwable ignored) {}
            }
            if (stack == null || stack.getType().isAir()) continue;
            stack = stack.clone();

            String rawItemDisplay = (String) mItemDisplay.invoke(it);
            String display = extractDisplayName(stack, rawItemDisplay);
            String styled = extractStyledDisplayName(stack, rawItemDisplay, display);
            Set<String> cats = new java.util.HashSet<>();
            try {
                Object rawCats = mCategories.invoke(it);
                if (rawCats instanceof Iterable<?> iter) {
                    for (Object c : iter) {
                        if (c == null) continue;
                        String cid = (String) mCategoryId.invoke(c);
                        if (cid != null && !cid.isBlank()) cats.add(cid.trim().toLowerCase(Locale.ROOT));
                    }
                }
            } catch (Throwable ignored) {}

            boolean isBid = it.getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("bid");
            String remShort = expiredMs > now ? formatShortDuration(expiredMs - now) : ("listed".equals(source) ? "0m" : "Expired");
            String remFull = expiredMs > now ? formatFullDuration(expiredMs - now) : ("listed".equals(source) ? "0m" : "Expired");
            String ago = formatAgo(Math.max(0L, now - createdMs));

            out.add(new Listing(
                    it, source, id, sellerUuid, sellerName, price, fmtPrice,
                    formatCompact(price), COMMA.format(unit),
                    remShort, remFull, ago, createdMs, expiredMs, amt, display, styled, stack, cats, isBid
            ));
        }
    }

    private static boolean matchesCategory(Listing l, String cat) {
        if (l.categories.contains(cat)) return true;
        Material m = l.stack.getType();
        String k = m.getKey().getKey().toLowerCase(Locale.ROOT);
        return switch (cat) {
            case "weapons" -> k.endsWith("_sword") || k.endsWith("_axe") || k.contains("bow")
                    || k.equals("trident") || k.equals("mace") || k.equals("shield")
                    || k.endsWith("_helmet") || k.endsWith("_chestplate") || k.endsWith("_leggings")
                    || k.endsWith("_boots") || k.equals("elytra") || k.equals("totem_of_undying")
                    || l.categories.contains("combat") || l.categories.contains("armor");
            case "tools" -> k.endsWith("_pickaxe") || k.endsWith("_shovel") || k.endsWith("_hoe")
                    || k.equals("fishing_rod") || k.equals("shears") || k.equals("flint_and_steel")
                    || k.equals("compass") || k.equals("clock") || k.equals("spyglass") || k.equals("brush");
            case "ores" -> k.contains("diamond") || k.contains("emerald") || k.contains("netherite")
                    || k.contains("gold") || k.contains("iron") || k.contains("copper")
                    || k.contains("coal") || k.contains("lapis") || k.contains("redstone")
                    || k.contains("quartz") || k.contains("amethyst") || k.contains("ancient_debris")
                    || k.equals("beacon") || k.equals("nether_star");
            case "blocks" -> m.isBlock() && !k.contains("shulker");
            case "food" -> m.isEdible() || k.contains("apple") || k.contains("carrot") || k.contains("bread")
                    || k.contains("cake") || k.contains("cookie") || k.contains("stew") || k.contains("soup")
                    || k.contains("berries") || k.equals("wheat") || k.equals("melon_slice") || k.equals("honey_bottle");
            case "potions" -> k.contains("potion") || k.contains("enchanted_book") || k.equals("experience_bottle")
                    || k.equals("blaze_rod") || k.equals("nether_wart") || k.equals("ghast_tear")
                    || k.equals("magma_cream") || k.equals("dragon_breath");
            case "misc" -> !matchesCategory(l, "weapons") && !matchesCategory(l, "tools")
                    && !matchesCategory(l, "ores") && !matchesCategory(l, "blocks")
                    && !matchesCategory(l, "food") && !matchesCategory(l, "potions");
            default -> true;
        };
    }

    private static boolean matchesSearch(Listing l, String q) {
        if (l.displayName.toLowerCase(Locale.ROOT).contains(q)) return true;
        if (l.sellerName.toLowerCase(Locale.ROOT).contains(q)) return true;
        if (l.stack.getType().getKey().getKey().toLowerCase(Locale.ROOT).contains(q)) return true;
        ItemMeta meta = l.stack.getItemMeta();
        if (meta != null && meta.hasLore()) {
            List<Component> lore = meta.lore();
            if (lore != null) {
                for (Component c : lore) {
                    if (PlainTextComponentSerializer.plainText().serialize(c).toLowerCase(Locale.ROOT).contains(q)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /* ───────────────────── Live Item & Var Resolution ───────────────────── */

    ItemStack resolveItem(Player p, String spec) {
        if (p == null || spec == null || !available()) return null;
        String s = spec.trim().toLowerCase(Locale.ROOT);
        Snapshot snap = snapshot(p);
        if ("selected".equals(s)) {
            return snap.selected != null ? snap.selected.stack.clone() : null;
        }
        if (s.startsWith("slot:")) {
            try {
                int idx = Integer.parseInt(s.substring(5).trim()) - 1;
                if (idx >= 0 && idx < snap.pageItems.size()) {
                    return snap.pageItems.get(idx).stack.clone();
                }
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    /** Builds a rich Adventure tooltip for Java Real Mouse hover zones (full lore + enchants + market info). */
    Component richTooltip(Player p, String spec) {
        if (p == null || spec == null) return null;
        if (!available()) {
            return Component.text("zAuctionHouse is not available", NamedTextColor.RED);
        }
        Snapshot snap = snapshot(p);
        Listing l = null;
        String s = spec.trim().toLowerCase(Locale.ROOT);
        if ("selected".equals(s)) {
            l = snap.selected;
        } else if (s.startsWith("slot:")) {
            try {
                int idx = Integer.parseInt(s.substring(5).trim()) - 1;
                if (idx >= 0 && idx < snap.pageItems.size()) l = snap.pageItems.get(idx);
            } catch (NumberFormatException ignored) {}
        }
        if (l == null) return null;

        var b = Component.text();
        ItemMeta meta = l.stack.getItemMeta();
        Component metaTitle = decodeHexComp(readItemTitleComponent(meta));
        if (metaTitle != null) {
            b.append(metaTitle);
        } else {
            b.append(Component.text(l.displayName, NamedTextColor.AQUA));
        }
        if (l.amount > 1) {
            b.append(Component.text(" x" + l.amount, NamedTextColor.GRAY));
        }
        if (meta != null && meta.hasEnchants()) {
            for (Map.Entry<Enchantment, Integer> en : meta.getEnchants().entrySet()) {
                b.append(Component.newline())
                 .append(Component.text(prettyMaterial(en.getKey().getKey().getKey()) + " " + en.getValue(), NamedTextColor.GRAY));
            }
        }
        if (meta != null && meta.hasLore()) {
            List<Component> lore = meta.lore();
            if (lore != null) {
                int shown = 0;
                for (Component line : lore) {
                    if (++shown > 14) {
                        b.append(Component.newline()).append(Component.text("...", NamedTextColor.DARK_GRAY));
                        break;
                    }
                    b.append(Component.newline()).append(decodeHexComp(line));
                }
            }
        }
        b.append(Component.newline()).append(Component.text("────────────────", NamedTextColor.DARK_GRAY).font(net.kyori.adventure.key.Key.key("minecraft:default")))
         .append(Component.newline()).append(Component.text("Seller: ", NamedTextColor.GRAY).font(net.kyori.adventure.key.Key.key("minecraft:default"))).append(Component.text(l.sellerName, NamedTextColor.WHITE).font(net.kyori.adventure.key.Key.key("minecraft:default")))
         .append(Component.newline()).append(Component.text("Price: ", NamedTextColor.GRAY).font(net.kyori.adventure.key.Key.key("minecraft:default"))).append(Component.text(l.formattedPrice, NamedTextColor.GOLD).font(net.kyori.adventure.key.Key.key("minecraft:default")))
         .append(Component.newline()).append(Component.text("Expires: ", NamedTextColor.GRAY).font(net.kyori.adventure.key.Key.key("minecraft:default"))).append(Component.text(l.remainingFull, NamedTextColor.YELLOW).font(net.kyori.adventure.key.Key.key("minecraft:default")));
        return b.build().decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    /** Resolves {@code ah_*} placeholder variables (without braces). Returns null if unknown key. */
    String resolveVar(Player p, String key) {
        if (p == null || key == null || !key.startsWith("ah_")) return null;
        ViewState vs = state(p.getUniqueId());
        if (!available()) {
            return switch (key) {
                case "ah_installed" -> "false";
                case "ah_tab" -> vs.tab;
                case "ah_tab_label" -> tabLabel(vs.tab);
                case "ah_page" -> "1";
                case "ah_pages" -> "1";
                case "ah_page_text" -> "1 / 1";
                case "ah_total" -> "0";
                case "ah_sort" -> vs.sort;
                case "ah_sort_label" -> sortLabel(vs.sort);
                case "ah_search" -> vs.search;
                case "ah_search_display" -> vs.search.isEmpty() ? "Search..." : vs.search;
                case "ah_cat" -> vs.category;
                case "ah_sel_has" -> "false";
                case "ah_sel_name" -> "Requires zAuctionHouse";
                case "ah_sel_tag" -> "OFFLINE";
                case "ah_sel_btn" -> "NO zAH";
                case "ah_sel_seller", "ah_sel_price", "ah_sel_unit_price", "ah_sel_time", "ah_sel_listed", "ah_sel_qty" -> "-";
                default -> key.endsWith("_present") || key.endsWith("_selected") ? "false" : "";
            };
        }

        Snapshot snap = snapshot(p);
        switch (key) {
            case "ah_installed": return "true";
            case "ah_tab": return vs.tab;
            case "ah_tab_label": return tabLabel(vs.tab);
            case "ah_cat": return vs.category;
            case "ah_sort": return vs.sort;
            case "ah_sort_label": return sortLabel(vs.sort);
            case "ah_search": return vs.search;
            case "ah_search_display": return vs.search.isEmpty() ? "Search..." : vs.search;
            case "ah_page": return String.valueOf(snap.page);
            case "ah_pages": return String.valueOf(snap.totalPages);
            case "ah_page_text": return snap.page + " / " + snap.totalPages;
            case "ah_total": return String.valueOf(snap.totalItems);
            case "ah_sel_has": return snap.selected != null ? "true" : "false";
            case "ah_sel_name":
                if (snap.selected == null) return snap.totalItems == 0 ? "No items in this category" : "Select an item";
                return trimStyled(snap.selected.styledName, 15);
            case "ah_sel_qty": return snap.selected != null ? ("x" + snap.selected.amount) : "";
            case "ah_sel_tag":
                if (snap.selected == null) return tabLabel(vs.tab);
                if ("expired".equals(vs.tab)) return "EXPIRED";
                if ("my".equals(vs.tab)) return "MY ITEM";
                return snap.selected.isBid ? "BID" : "MARKET";
            case "ah_sel_seller": return snap.selected != null ? snap.selected.sellerName : "-";
            case "ah_sel_price": return snap.selected != null ? snap.selected.formattedPrice : "-";
            case "ah_sel_unit_price": return snap.selected != null ? snap.selected.unitPrice : "-";
            case "ah_sel_time": return snap.selected != null ? snap.selected.remainingFull : "-";
            case "ah_sel_listed": return snap.selected != null ? snap.selected.listedAgo : "-";
            case "ah_sel_btn":
                if (snap.selected == null) return "No Item";
                if ("my".equals(vs.tab)) return "Cancel Listing";
                if ("expired".equals(vs.tab)) return "Claim Item";
                if (p.getUniqueId().equals(snap.selected.sellerUuid)) return "Cancel Listing";
                return "BUY " + snap.selected.shortPrice;
            case "ah_sel_tip":
                if (snap.selected == null) return "";
                return snap.selected.displayName + " | " + snap.selected.formattedPrice;
        }

        // Per-slot variables: ah_s1_price .. ah_s20_tip
        if (key.startsWith("ah_s")) {
            int us = key.indexOf('_', 4);
            if (us > 4) {
                try {
                    int idx = Integer.parseInt(key.substring(4, us)) - 1;
                    String field = key.substring(us + 1);
                    Listing l = (idx >= 0 && idx < snap.pageItems.size()) ? snap.pageItems.get(idx) : null;
                    return switch (field) {
                        case "present" -> l != null ? "true" : "false";
                        case "selected" -> (l != null && idx == snap.selectedIndex) ? "true" : "false";
                        case "name" -> l != null ? l.displayName : "";
                        case "price" -> l != null ? l.shortPrice : "";
                        case "qty" -> (l != null && l.amount > 1) ? String.valueOf(l.amount) : "";
                        case "time" -> l != null ? l.remainingShort : "";
                        case "badge" -> (l != null && l.isBid) ? "BID" : "";
                        case "seller" -> l != null ? l.sellerName : "";
                        case "tip" -> l != null ? (l.displayName + (l.amount > 1 ? " x" + l.amount : "") + " - " + l.formattedPrice + " (" + l.sellerName + ")") : "";
                        default -> "";
                    };
                } catch (NumberFormatException ignored) {}
            }
        }
        return null;
    }

    /* ───────────────────── Actions (`ah:*`) ───────────────────── */

    /** True when clicking {@code ah:action} will spend money buying another player's listing (should open confirm page). */
    boolean shouldConfirmBuy(Player p) {
        if (p == null || !available()) return false;
        ViewState vs = state(p.getUniqueId());
        if ("expired".equals(vs.tab) || "my".equals(vs.tab)) return false;
        Snapshot snap = snapshot(p);
        Listing sel = snap.selected;
        return sel != null && !p.getUniqueId().equals(sel.sellerUuid);
    }

    void handleAction(Player p, String rawArg, Runnable onAsyncRefresh) {
        if (p == null) return;
        String arg = rawArg == null ? "" : rawArg.trim();
        int col = arg.indexOf(':');
        String cmd = (col < 0 ? arg : arg.substring(0, col)).trim().toLowerCase(Locale.ROOT);
        String val = col < 0 ? "" : arg.substring(col + 1).trim();
        ViewState vs = state(p.getUniqueId());

        switch (cmd) {
            case "tab" -> {
                String t = val.toLowerCase(Locale.ROOT);
                if (!t.equals("market") && !t.equals("my") && !t.equals("expired")) t = "market";
                vs.tab = t;
                vs.page = 1;
                vs.selectedSlot = 1;
                vs.selectedItemId = -1;
                vs.snapshotMs = 0L;
            }
            case "cat" -> {
                vs.category = val.isEmpty() ? "all" : val.toLowerCase(Locale.ROOT);
                vs.page = 1;
                vs.selectedSlot = 1;
                vs.selectedItemId = -1;
                vs.snapshotMs = 0L;
            }
            case "sort" -> {
                if ("next".equalsIgnoreCase(val) || val.isEmpty()) {
                    vs.sort = switch (vs.sort) {
                        case "newest" -> "price_asc";
                        case "price_asc" -> "price_desc";
                        case "price_desc" -> "expiring";
                        default -> "newest";
                    };
                } else {
                    vs.sort = val.toLowerCase(Locale.ROOT);
                }
                vs.page = 1;
                vs.snapshotMs = 0L;
            }
            case "page" -> {
                Snapshot snap = snapshot(p);
                if ("prev".equalsIgnoreCase(val)) {
                    vs.page = Math.max(1, snap.page - 1);
                } else if ("next".equalsIgnoreCase(val)) {
                    vs.page = Math.min(snap.totalPages, snap.page + 1);
                } else {
                    try { vs.page = Math.max(1, Integer.parseInt(val)); } catch (NumberFormatException ignored) {}
                }
                vs.selectedSlot = 1;
                vs.selectedItemId = -1;
                vs.snapshotMs = 0L;
            }
            case "search" -> {
                vs.search = val;
                vs.page = 1;
                vs.selectedSlot = 1;
                vs.selectedItemId = -1;
                vs.snapshotMs = 0L;
            }
            case "clearsearch" -> {
                vs.search = "";
                vs.page = 1;
                vs.snapshotMs = 0L;
            }
            case "select" -> {
                try {
                    int slot = Math.max(1, Math.min(PAGE_SIZE, Integer.parseInt(val)));
                    Snapshot snap = snapshot(p);
                    if (slot - 1 < snap.pageItems.size()) {
                        vs.selectedSlot = slot;
                        vs.selectedItemId = snap.pageItems.get(slot - 1).id;
                        vs.snapshotMs = 0L;
                    }
                } catch (NumberFormatException ignored) {}
            }
            case "sell" -> {
                if (!available()) {
                    p.sendMessage(Texts.component("&cPlugin zAuctionHouse is not installed."));
                    return;
                }
                ItemStack hand = p.getInventory().getItemInMainHand();
                if (hand == null || hand.getType().isAir()) {
                    p.sendMessage(Texts.component("&cPlease hold the item you want to sell in your main hand."));
                    Actions.playSound(p, "minecraft:entity.villager.no;0.9;1.0");
                    return;
                }
                String cleanPrice = val.replace(",", "").replace("$", "").trim();
                double num;
                try { num = Double.parseDouble(cleanPrice); } catch (NumberFormatException ex) { num = -1; }
                if (num <= 0 || !Double.isFinite(num)) {
                    p.sendMessage(Texts.component("&cPlease enter a valid price greater than 0."));
                    Actions.playSound(p, "minecraft:entity.villager.no;0.9;1.0");
                    return;
                }
                String cmdStr = "ah sell " + (num == Math.floor(num) ? String.valueOf((long) num) : cleanPrice);
                Sched.entity(plugin, p, () -> {
                    if (!p.isOnline()) return;
                    p.performCommand(cmdStr);
                    invalidateAll();
                    Sched.entityLater(plugin, p, 4, () -> {
                        invalidateAll();
                        if (onAsyncRefresh != null) onAsyncRefresh.run();
                    });
                });
            }
            case "claimmoney" -> {
                if (!available() || claimService == null) return;
                try {
                    @SuppressWarnings("unchecked")
                    CompletableFuture<?> fut = (CompletableFuture<?>) mClaimMoney.invoke(claimService, p);
                    if (fut != null) {
                        fut.whenComplete((res, err) -> Sched.entity(plugin, p, () -> {
                            invalidateAll();
                            if (onAsyncRefresh != null) onAsyncRefresh.run();
                        }));
                    }
                } catch (Throwable ignored) {}
            }
            case "action" -> {
                if (!available()) {
                    p.sendMessage(Texts.component("&cPlugin zAuctionHouse is not installed."));
                    return;
                }
                Snapshot snap = snapshot(p);
                Listing sel = snap.selected;
                if (sel == null) {
                    Actions.playSound(p, "minecraft:entity.villager.no;0.9;1.0");
                    return;
                }
                try {
                    // Suppress zAuctionHouse's auto-opened vanilla chest GUI (openMainAuction) during in-place Kaizer Market actions
                    suppressChestUntilMs.put(p.getUniqueId(), System.currentTimeMillis() + 2500L);
                    CompletableFuture<?> fut;
                    boolean isOwn = p.getUniqueId().equals(sel.sellerUuid);
                    boolean didReserve = false;
                    if ("expired".equals(vs.tab)) {
                        if ("purchased".equals(sel.source)) {
                            fut = (CompletableFuture<?>) mRemovePurchased.invoke(removeService, p, sel.handle);
                        } else {
                            fut = (CompletableFuture<?>) mRemoveExpired.invoke(removeService, p, sel.handle);
                        }
                    } else if ("my".equals(vs.tab) || isOwn) {
                        fut = (CompletableFuture<?>) mRemoveSelling.invoke(removeService, p, sel.handle);
                    } else {
                        // zAuctionHouse v4 PurchaseService requires ItemStatus.IS_PURCHASE_CONFIRM before purchaseItem()
                        if (statusPurchaseConfirm != null && mGetStatus != null && mSetStatus != null) {
                            Object curSt = mGetStatus.invoke(sel.handle);
                            if (curSt == statusAvailable) {
                                boolean okRes = true;
                                if (mTryReserve != null) {
                                    Object r = mTryReserve.invoke(sel.handle, statusPurchaseConfirm, p.getUniqueId());
                                    okRes = Boolean.TRUE.equals(r);
                                } else {
                                    mSetStatus.invoke(sel.handle, statusPurchaseConfirm);
                                }
                                if (!okRes) {
                                    p.sendMessage(Texts.component("&cThis listing is currently being processed. Please try again."));
                                    Actions.playSound(p, "minecraft:entity.villager.no;0.9;1.0");
                                    invalidateAll();
                                    if (onAsyncRefresh != null) onAsyncRefresh.run();
                                    return;
                                }
                                didReserve = true;
                            } else if (curSt != statusPurchaseConfirm) {
                                p.sendMessage(Texts.component("&cThis item is no longer available."));
                                Actions.playSound(p, "minecraft:entity.villager.no;0.9;1.0");
                                invalidateAll();
                                if (onAsyncRefresh != null) onAsyncRefresh.run();
                                return;
                            }
                        }
                        fut = (CompletableFuture<?>) mPurchaseItem.invoke(purchaseService, p, sel.handle);
                    }
                    final boolean reservedByUs = didReserve;
                    final Object itemHandle = sel.handle;
                    if (fut != null) {
                        fut.whenComplete((res, err) -> Sched.entity(plugin, p, () -> {
                            boolean ok = (err == null && res != null && readResultSuccess(res));
                            if (reservedByUs && !ok && statusAvailable != null && mGetStatus != null && mSetStatus != null) {
                                try {
                                    if (mGetStatus.invoke(itemHandle) == statusPurchaseConfirm) {
                                        mSetStatus.invoke(itemHandle, statusAvailable);
                                    }
                                } catch (Throwable ignored) {}
                            }
                            if (err != null) {
                                p.sendMessage(Texts.component("&cTransaction failed: " + err.getMessage()));
                                Actions.playSound(p, "minecraft:entity.villager.no;0.9;1.0");
                            } else if (res != null) {
                                Actions.playSound(p, ok
                                        ? "minecraft:entity.experience_orb.pickup;0.9;1.2"
                                        : "minecraft:entity.villager.no;0.9;1.0");
                            }
                            invalidateAll();
                            if (onAsyncRefresh != null) onAsyncRefresh.run();
                        }));
                    }
                } catch (Throwable t) {
                    p.sendMessage(Texts.component("&cTransaction failed: " + t.getMessage()));
                    Actions.playSound(p, "minecraft:entity.villager.no;0.9;1.0");
                }
            }
            default -> {}
        }
    }

    private static boolean readResultSuccess(Object res) {
        try {
            Object v = res.getClass().getMethod("isSuccess").invoke(res);
            return Boolean.TRUE.equals(v);
        } catch (Throwable ignored) {
            return true;
        }
    }

    /* ───────────────────── Formatting Helpers ───────────────────── */

    private static String tabLabel(String tab) {
        return switch (tab == null ? "market" : tab) {
            case "my" -> "MY ITEMS";
            case "expired" -> "EXPIRED";
            default -> "MARKET";
        };
    }

    private static String sortLabel(String sort) {
        return switch (sort == null ? "newest" : sort) {
            case "price_asc" -> "Cheapest";
            case "price_desc" -> "Priciest";
            case "expiring" -> "Expiring";
            default -> "Newest";
        };
    }

    private static String formatCompact(BigDecimal n) {
        if (n == null) return "0";
        double v = n.doubleValue();
        if (v >= 1_000_000.0) {
            double m = v / 1_000_000.0;
            return (m == Math.floor(m) ? String.valueOf((long) m) : String.format(Locale.US, "%.1f", m)) + "M";
        }
        if (v >= 100_000.0) {
            double k = v / 1_000.0;
            return (k == Math.floor(k) ? String.valueOf((long) k) : String.format(Locale.US, "%.1f", k)) + "K";
        }
        return COMMA.format(n);
    }

    private static String formatShortDuration(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long d = sec / 86400L;
        if (d > 0) return d + "d";
        long h = sec / 3600L;
        if (h > 0) return h + "h";
        long m = Math.max(1L, sec / 60L);
        return m + "m";
    }

    private static String formatFullDuration(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long d = sec / 86400L;
        long h = (sec % 86400L) / 3600L;
        long m = (sec % 3600L) / 60L;
        if (d > 0) return d + "d " + h + "h";
        if (h > 0) return h + "h " + m + "m";
        return Math.max(1L, m) + "m";
    }

    private static String formatAgo(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long d = sec / 86400L;
        if (d > 0) return d + "d ago";
        long h = sec / 3600L;
        if (h > 0) return h + "h ago";
        long m = sec / 60L;
        if (m > 0) return m + "m ago";
        return "Just now";
    }

    private static Component readItemTitleComponent(ItemMeta meta) {
        if (meta == null) return null;
        if (meta.hasDisplayName() && meta.displayName() != null) return meta.displayName();
        if (!itemNameMetaChecked) {
            itemNameMetaChecked = true;
            try {
                mHasItemName = ItemMeta.class.getMethod("hasItemName");
                mItemName = ItemMeta.class.getMethod("itemName");
            } catch (Throwable ignored) {}
        }
        if (mHasItemName != null && mItemName != null) {
            try {
                if (Boolean.TRUE.equals(mHasItemName.invoke(meta))) {
                    Object comp = mItemName.invoke(meta);
                    if (comp instanceof Component c) return c;
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private Component decodeHexComp(Component comp) {
        if (comp == null) return null;
        BedrockHex bh = plugin.bedrockHex();
        if (bh == null || bh.engine() == null) return comp;
        return bh.engine().decodeComponent(comp);
    }

    private String extractDisplayName(ItemStack stack, String fallback) {
        Component titleComp = decodeHexComp(readItemTitleComponent(stack.getItemMeta()));
        if (titleComp != null) {
            String s = stripColors(stripPua(PlainTextComponentSerializer.plainText().serialize(titleComp))).trim();
            if (!s.isEmpty()) return s;
        }
        if (fallback != null && !fallback.isBlank() && !fallback.contains("<lang:")) {
            String clean = stripColors(stripPua(fallback)).replaceFirst("^x\\d+\\s+", "").trim();
            if (!clean.isEmpty()) return clean;
        }
        return prettyMaterial(stack.getType().getKey().getKey());
    }

    private String extractStyledDisplayName(ItemStack stack, String fallback, String plainFallback) {
        Component titleComp = decodeHexComp(readItemTitleComponent(stack.getItemMeta()));
        if (titleComp != null) {
            String s = stripPua(AMP_HEX_SER.serialize(titleComp)).trim();
            if (!stripColors(s).trim().isEmpty()) return s;
        }
        if (fallback != null && !fallback.isBlank() && !fallback.contains("<lang:")) {
            String s = stripPua(fallback).replaceFirst("^x\\d+\\s+", "").trim();
            if (!stripColors(s).trim().isEmpty()) return s;
        }
        return plainFallback;
    }

    /** Removes PUA/tooltip-art glyphs (BMP PUA, Hangul art blocks, icon blocks) and normalizes small-caps to ASCII. */
    static String stripPua(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        boolean lastSpace = false;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            // Map Unicode Small Caps (used by MMOItems / custom servers) to clean ASCII uppercase
            char sc = mapSmallCap(cp);
            if (sc != 0) {
                sb.append(sc);
                lastSpace = false;
                continue;
            }
            // Strip BMP PUA, Yi/Hangul tooltip-art ranges, Telugu/Cherokee icon glyphs, supplementary PUA
            if ((cp >= 0xE000 && cp <= 0xF8FF)
                    || (cp >= 0xA000 && cp <= 0xD7AF)
                    || (cp >= 0x0C00 && cp <= 0x0C7F)
                    || (cp >= 0x13A0 && cp <= 0x13FF)
                    || cp >= 0xF0000) {
                continue;
            }
            if (cp == ' ' || cp == '\u00A0' || cp == '\u200B') {
                if (!lastSpace && sb.length() > 0) {
                    sb.append(' ');
                    lastSpace = true;
                }
                continue;
            }
            sb.appendCodePoint(cp);
            lastSpace = false;
        }
        return sb.toString().trim();
    }

    private static char mapSmallCap(int cp) {
        return switch (cp) {
            case 0x1D00 -> 'A'; case 0x0299 -> 'B'; case 0x1D04 -> 'C'; case 0x1D05 -> 'D';
            case 0x1D07 -> 'E'; case 0xA730 -> 'F'; case 0x0262 -> 'G'; case 0x029C -> 'H';
            case 0x026A -> 'I'; case 0x1D0A -> 'J'; case 0x1D0B -> 'K'; case 0x029F -> 'L';
            case 0x1D0D -> 'M'; case 0x0274 -> 'N'; case 0x1D0F -> 'O'; case 0x1D18 -> 'P';
            case 0xA7AF -> 'Q'; case 0x0280 -> 'R'; case 0xA731 -> 'S'; case 0x1D1B -> 'T';
            case 0x1D1C -> 'U'; case 0x1D20 -> 'V'; case 0x1D21 -> 'W'; case 0x028F -> 'Y';
            case 0x1D22 -> 'Z';
            default -> 0;
        };
    }

    private static Component cleanComponent(Component comp) {
        if (comp == null) return Component.empty();
        if (comp instanceof TextComponent tc) {
            String cleaned = stripPua(tc.content());
            // If raw text itself had bare #RRGGBB hex codes, parse them into real colors
            Component base = cleaned.indexOf('#') >= 0
                    ? Texts.component(cleaned).mergeStyle(tc)
                    : tc.content(cleaned);
            List<Component> kids = tc.children();
            if (kids.isEmpty()) return base;
            List<Component> outKids = new ArrayList<>(kids.size());
            for (Component k : kids) outKids.add(cleanComponent(k));
            return base.children(outKids);
        }
        List<Component> kids = comp.children();
        if (kids.isEmpty()) return comp;
        List<Component> outKids = new ArrayList<>(kids.size());
        for (Component k : kids) outKids.add(cleanComponent(k));
        return comp.children(outKids);
    }

    private static String prettyMaterial(String key) {
        if (key == null || key.isEmpty()) return "Item";
        String[] parts = key.toLowerCase(Locale.ROOT).split("_");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }

    private static String stripColors(String s) {
        if (s == null) return "";
        return s.replaceAll("[§&][xX]([§&][0-9a-fA-F]){6}", "")
                .replaceAll("[§&]#[0-9a-fA-F]{6}", "")
                .replaceAll("#[0-9a-fA-F]{6}", "")
                .replaceAll("[§&][0-9a-fA-Fk-oK-OrRxX]", "");
    }

    private static String trimStyled(String s, int maxVisible) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        int vis = 0;
        int i = 0;
        int len = s.length();
        boolean truncated = false;
        while (i < len) {
            char c = s.charAt(i);
            if ((c == '&' || c == '§') && i + 1 < len) {
                char n = s.charAt(i + 1);
                if (n == '#' && i + 7 < len) {
                    sb.append(s, i, i + 8);
                    i += 8;
                    continue;
                }
                sb.append(c).append(n);
                i += 2;
                continue;
            }
            if (c == '#' && i + 6 < len && isHex6(s, i + 1)) {
                sb.append('&').append(s, i, i + 7);
                i += 7;
                continue;
            }
            if (vis >= maxVisible) {
                truncated = true;
                break;
            }
            sb.append(c);
            vis++;
            i++;
        }
        if (truncated) sb.append("…");
        return sb.toString();
    }

    private static boolean isHex6(String s, int start) {
        if (start + 6 > s.length()) return false;
        for (int i = 0; i < 6; i++) {
            char ch = s.charAt(start + i);
            boolean ok = (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
            if (!ok) return false;
        }
        return true;
    }

    private static String trimLen(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, Math.max(1, max - 1)) + "…";
    }

    private static String strOr(String s, String def) {
        return (s == null || s.isBlank()) ? def : s;
    }
}
