package me.ddggdd135.slimeae.core.slimefun.terminals;

import com.balugaq.jeg.api.groups.SearchGroup;
import com.balugaq.jeg.implementation.JustEnoughGuide;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.handlers.BlockBreakHandler;
import io.github.thebusybiscuit.slimefun4.implementation.handlers.SimpleBlockBreakHandler;
import io.github.thebusybiscuit.slimefun4.libraries.dough.inventory.InvUtils;
import io.github.thebusybiscuit.slimefun4.utils.ChatUtils;
import io.github.thebusybiscuit.slimefun4.utils.ChestMenuUtils;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import java.text.Collator;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import javax.annotation.Nonnull;
import javax.annotation.OverridingMethodsMustInvokeSuper;
import me.ddggdd135.guguslimefunlib.api.ItemHashMap;
import me.ddggdd135.guguslimefunlib.api.abstracts.TickingBlock;
import me.ddggdd135.guguslimefunlib.api.interfaces.InventoryBlock;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.guguslimefunlib.libraries.colors.CMIChatColor;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.api.interfaces.IItemFilterFindableWithGuide;
import me.ddggdd135.slimeae.api.interfaces.IMEObject;
import me.ddggdd135.slimeae.api.interfaces.IStorage;
import me.ddggdd135.slimeae.api.items.CreativeItemMap;
import me.ddggdd135.slimeae.api.items.ItemRequest;
import me.ddggdd135.slimeae.core.NetworkInfo;
import me.ddggdd135.slimeae.core.items.MenuItems;
import me.ddggdd135.slimeae.core.items.SlimeAEItems;
import me.ddggdd135.slimeae.core.managers.PinnedManager;
import me.ddggdd135.slimeae.utils.ItemUtils;
import me.ddggdd135.slimeae.utils.PinyinCache;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ClickAction;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import net.guizhanss.minecraft.guizhanlib.gugu.minecraft.helpers.inventory.ItemStackHelper;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public class METerminal extends TickingBlock implements IMEObject, InventoryBlock, IItemFilterFindableWithGuide {
    public static final Comparator<Map.Entry<ItemStack, Long>> ALPHABETICAL_SORT = Comparator.comparing(
            itemStackIntegerEntry -> getSortKey(itemStackIntegerEntry.getKey()),
            Collator.getInstance(Locale.CHINA)::compare);

    public static final Comparator<Map.Entry<ItemStack, Long>> NUMERICAL_SORT = Map.Entry.comparingByValue();
    public static final Comparator<Map.Entry<ItemStack, Long>> MATERIAL_SORT = Comparator.comparing(
            itemStackIntegerEntry -> itemStackIntegerEntry.getKey().getType().ordinal(), Integer::compare);
    public static final String PAGE_KEY = "page";
    public static final String SORT_KEY = "sort";
    public static final String FILTER_KEY = "filter";

    // === F1: 搜索結果緩存 ===
    private static final Map<String, List<SlimefunItem>> searchCache = new ConcurrentHashMap<>();
    private static final Map<String, Long> searchCacheTime = new ConcurrentHashMap<>();
    private static final long SEARCH_CACHE_TTL = 5000; // 5秒緩存生存期
    private static final int SEARCH_CACHE_MAX_SIZE = 50; // 最多緩存50個不同的filter

    // === F7: 排序結果緩存（每個終端位置一份） ===
    private static final Map<Location, SortedItemsCache> sortedItemsCacheMap = new ConcurrentHashMap<>();

    // === F8: 每個槽位的上一次顯示狀態緩存 ===
    private static final Map<Location, DisplaySlotCache> displaySlotCacheMap = new ConcurrentHashMap<>();

    private static final Map<ItemStack, String> sortKeyCache = new ConcurrentHashMap<>();
    private static final int SORT_KEY_CACHE_MAX = 20000;

    public int[] getBorderSlots() {
        return new int[] {17, 26};
    }

    public int[] getDisplaySlots() {
        return new int[] {
            0, 1, 2, 3, 4, 5, 6, 7,
            9, 10, 11, 12, 13, 14, 15, 16,
            18, 19, 20, 21, 22, 23, 24, 25,
            27, 28, 29, 30, 31, 32, 33, 34,
            36, 37, 38, 39, 40, 41, 42, 43,
            45, 46, 47, 48, 49, 50, 51, 52
        };
    }

    public int getInputSlot() {
        return 8;
    }

    public int getChangeSort() {
        return 26;
    }

    public int getFilter() {
        return 35;
    }

    public int getPagePrevious() {
        return 44;
    }

    public int getPageNext() {
        return 53;
    }

    @Override
    public boolean isSynchronized() {
        return false;
    }

    @Override
    @OverridingMethodsMustInvokeSuper
    protected void tick(@Nonnull Block block, @Nonnull SlimefunItem item, @Nonnull SlimefunBlockData data) {
        BlockMenu blockMenu = StorageCacheUtils.getMenu(block.getLocation());
        if (blockMenu == null) return;
        if (blockMenu.hasViewer()) updateGui(block);
        NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(block.getLocation());
        if (info == null) return;
        ItemStack itemStack = blockMenu.getItemInSlot(getInputSlot());
        if (itemStack != null && !itemStack.getType().isAir()) info.getStorage().pushItem(itemStack);
    }

    public METerminal(ItemGroup itemGroup, SlimefunItemStack item, RecipeType recipeType, ItemStack[] recipe) {
        super(itemGroup, item, recipeType, recipe);
        createPreset(this);
        addItemHandler(onBlockBreak());
    }

    protected BlockBreakHandler onBlockBreak() {
        return new SimpleBlockBreakHandler() {

            @Override
            public void onBlockBreak(@Nonnull Block b) {
                BlockMenu blockMenu = StorageCacheUtils.getMenu(b.getLocation());

                if (blockMenu != null) {
                    blockMenu.dropItems(b.getLocation(), getInputSlot());
                }
                // 清理緩存，防止內存泄漏
                clearSortedItemsCache(b.getLocation());
            }
        };
    }

    public int getPage(Block block) {
        String value = StorageCacheUtils.getData(block.getLocation(), PAGE_KEY);
        if (value == null || Integer.parseInt(value) < 0) return 0;
        return Integer.parseInt(value);
    }

    public void setPage(Block block, int value) {
        if (value < 0) {
            StorageCacheUtils.setData(block.getLocation(), PAGE_KEY, "0");
            return;
        }
        StorageCacheUtils.setData(block.getLocation(), PAGE_KEY, String.valueOf(value));
    }

    public Comparator<Map.Entry<ItemStack, Long>> getSort(Block block) {
        String value = StorageCacheUtils.getData(block.getLocation(), SORT_KEY);
        if (value == null) return ALPHABETICAL_SORT;
        return int2Sort(Integer.parseInt(value));
    }

    public void setSort(Block block, int value) {
        if (value < 0 || value > 2) {
            StorageCacheUtils.setData(block.getLocation(), SORT_KEY, "0");
            return;
        }
        StorageCacheUtils.setData(block.getLocation(), SORT_KEY, String.valueOf(value));
    }

    @Nonnull
    public String getFilter(@Nonnull Block block) {
        String filter = StorageCacheUtils.getData(block.getLocation(), FILTER_KEY);
        if (filter == null) {
            setFilter(block, "");
            return "";
        }

        return filter;
    }

    public void setFilter(@Nonnull Block block, @Nonnull String filter) {
        StorageCacheUtils.setData(block.getLocation(), FILTER_KEY, filter);
    }

    public void updateGui(@Nonnull Block block) {
        BlockMenu blockMenu = StorageCacheUtils.getMenu(block.getLocation());
        if (blockMenu == null) return;
        if (!blockMenu.hasViewer()) return;

        NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(block.getLocation());
        if (info == null) {
            // 清空顯示槽
            for (int slot : getDisplaySlots()) {
                blockMenu.replaceExistingItem(slot, MenuItems.EMPTY);
                blockMenu.addMenuClickHandler(slot, ChestMenuUtils.getEmptyClickHandler());
            }
            return;
        }

        IStorage networkStorage = info.getStorage();
        ItemHashMap<Long> storage = networkStorage.getStorageUnsafe();

        List<?> viewers = blockMenu.getInventory().getViewers();
        if (viewers.isEmpty()) return;
        Player player = (Player) viewers.get(0);

        // 獲取過濾器
        String filter = getFilter(block).toLowerCase(Locale.ROOT);
        updateFilterButton(blockMenu, filter);
        String sortKey = StorageCacheUtils.getData(block.getLocation(), SORT_KEY);
        int sortId = (sortKey != null) ? Integer.parseInt(sortKey) : 0;

        // F5: 計算存儲內容的輕量級哈希（size + 總量和 + 物品類型哈希）用於髒檢測
        Location loc = block.getLocation();
        int storageSize = storage.size();
        long storageTotalAmount = 0;
        int storageKeyHash = 0;
        for (Map.Entry<ItemStack, Long> entry : storage.entrySet()) {
            storageTotalAmount += entry.getValue();
            storageKeyHash = storageKeyHash * 31 + entry.getKey().getType().hashCode();
        }

        // F7: 檢查排序結果緩存
        SortedItemsCache cachedResult = sortedItemsCacheMap.get(loc);
        List<Map.Entry<ItemStack, Long>> items;
        int pinnedCount = 0;

        if (cachedResult != null
                && cachedResult.isValid(
                        filter,
                        sortId,
                        storageSize,
                        storageTotalAmount,
                        storageKeyHash,
                        storage instanceof CreativeItemMap)) {
            // F5+F7: 緩存命中，數據未變化，複用上次的過濾+排序結果
            items = cachedResult.items;
            pinnedCount = cachedResult.pinnedCount;
        } else {
            // 過濾和排序邏輯
            items = new ArrayList<>(storage.entrySet());
            if (!filter.isEmpty()) {
                if (!SlimeAEPlugin.getJustEnoughGuideIntegration().isLoaded())
                    items.removeIf(x -> doFilterNoJEG(x, filter));
                else {
                    boolean isPinyinSearch = JustEnoughGuide.getConfigManager().isPinyinSearch();
                    // F1: 使用緩存的搜索結果
                    List<SlimefunItem> slimefunItemsList = getCachedFilterItems(player, filter, isPinyinSearch);
                    // F4: List→HashSet 優化 contains 查找為 O(1)
                    Set<SlimefunItem> slimefunItemSet = new HashSet<>(slimefunItemsList);
                    items.removeIf(x -> doFilterWithJEG(x, slimefunItemSet, filter));
                }
            }

            if (storage instanceof CreativeItemMap) items.sort(MATERIAL_SORT);
            else items.sort(getSort(block));

            if (filter.isEmpty()) {
                PinnedManager pinnedManager = SlimeAEPlugin.getPinnedManager();
                List<ItemStack> pinnedItems = pinnedManager.getPinnedItems(player);
                if (pinnedItems == null) pinnedItems = new ArrayList<>();

                for (ItemStack pinned : pinnedItems) {
                    if (!storage.containsKey(pinned)) continue;
                    items.add(0, new AbstractMap.SimpleEntry<>(pinned, storage.get(pinned)));
                    pinnedCount++;
                }
            }

            // 更新緩存
            sortedItemsCacheMap.put(
                    loc,
                    new SortedItemsCache(
                            filter,
                            sortId,
                            storageSize,
                            storageTotalAmount,
                            storageKeyHash,
                            storage instanceof CreativeItemMap,
                            items,
                            pinnedCount));
        }

        // 計算分頁
        int page = getPage(block);
        int maxPage = (int) Math.max(0, Math.ceil(items.size() / (double) getDisplaySlots().length) - 1);
        if (page > maxPage) {
            page = maxPage;
            setPage(block, page);
        }

        // 顯示當前頁的物品
        int startIndex = page * getDisplaySlots().length;
        int endIndex = startIndex + getDisplaySlots().length;

        if (startIndex == endIndex) {
            for (int slot : getDisplaySlots()) {
                blockMenu.replaceExistingItem(slot, MenuItems.EMPTY);
                blockMenu.addMenuClickHandler(slot, ChestMenuUtils.getEmptyClickHandler());
            }
        }

        // F8: 獲取或創建當前位置的顯示槽位緩存
        DisplaySlotCache slotCache = displaySlotCacheMap.computeIfAbsent(loc, k -> new DisplaySlotCache());

        for (int i = 0; i < getDisplaySlots().length && (i + startIndex) < endIndex; i++) {
            int slot = getDisplaySlots()[i];
            if (i + startIndex >= items.size()) {
                // F8: 檢查是否已經是空槽
                if (!slotCache.isEmptySlot(slot)) {
                    blockMenu.replaceExistingItem(slot, MenuItems.EMPTY);
                    blockMenu.addMenuClickHandler(slot, ChestMenuUtils.getEmptyClickHandler());
                    slotCache.markEmpty(slot);
                }
                continue;
            }
            Map.Entry<ItemStack, Long> entry = items.get(i + startIndex);
            ItemStack itemStack = entry.getKey();

            if (itemStack == null || itemStack.getType().isAir()) {
                if (!slotCache.isEmptySlot(slot)) {
                    blockMenu.replaceExistingItem(slot, MenuItems.EMPTY);
                    blockMenu.addMenuClickHandler(slot, ChestMenuUtils.getEmptyClickHandler());
                    slotCache.markEmpty(slot);
                }
                continue;
            }

            boolean isPinned = i < pinnedCount - page * getDisplaySlots().length;
            long amount = entry.getValue();

            // F8: 檢查此槽位的物品和數量是否有變化
            if (slotCache.isUnchanged(slot, itemStack, amount, isPinned)) {
                continue; // 跳過未變化的槽位
            }

            blockMenu.replaceExistingItem(slot, ItemUtils.createDisplayItem(itemStack, amount, true, isPinned));
            blockMenu.addMenuClickHandler(slot, handleGuiClick(block, blockMenu, itemStack));
            slotCache.update(slot, itemStack, amount, isPinned);
        }
    }

    private ChestMenu.AdvancedMenuClickHandler handleGuiClick(Block block, BlockMenu menu, ItemStack display) {
        return new ChestMenu.AdvancedMenuClickHandler() {
            @Override
            public boolean onClick(
                    InventoryClickEvent inventoryClickEvent,
                    Player player,
                    int i,
                    ItemStack cursor,
                    ClickAction clickAction) {
                NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(block.getLocation());
                if (info == null) return false;
                IStorage networkStorage = info.getStorage();
                Inventory playerInventory = player.getInventory();
                ItemStack itemStack = menu.getItemInSlot(i);
                if (itemStack != null
                        && !itemStack.getType().isAir()
                        && !SlimefunUtils.isItemSimilar(itemStack, MenuItems.EMPTY, true, false)) {
                    ItemStack template = display.asQuantity(display.getMaxStackSize());

                    if (SlimefunUtils.isItemSimilar(cursor, SlimeAEItems.AE_TERMINAL_TOPPER, true, false)) {
                        PinnedManager pinnedManager = SlimeAEPlugin.getPinnedManager();
                        List<ItemStack> pinned = pinnedManager.getPinnedItems(player);
                        if (pinned == null) pinned = new ArrayList<>();
                        if (!pinned.contains(template.asOne())) pinnedManager.addPinned(player, template);
                        else pinnedManager.removePinned(player, template);
                        // F7: 置頂變化，使排序緩存失效，讓 tick 刷新 GUI
                        clearSortedItemsCache(block.getLocation());
                        return false;
                    }

                    if (clickAction.isShiftClicked()
                            && InvUtils.fits(
                                    playerInventory,
                                    template,
                                    IntStream.range(0, 36).toArray())) {
                        playerInventory.addItem(networkStorage
                                .takeItem(new ItemRequest(new ItemKey(template), template.getMaxStackSize()))
                                .toItemStacks());
                    } else if (!clickAction.isShiftClicked() && cursor.getType().isAir()
                            || (SlimefunUtils.isItemSimilar(template, cursor, true, false)
                                    && cursor.getAmount() + 1 <= cursor.getMaxStackSize())) {
                        ItemStack[] gotten = networkStorage
                                .takeItem(new ItemRequest(new ItemKey(template), 1))
                                .toItemStacks();
                        if (gotten.length != 0) {
                            ItemStack newCursor = gotten[0];
                            newCursor.add(cursor.getAmount());
                            player.setItemOnCursor(newCursor);
                        }
                    }
                }
                // 性能優化：不再在每次點擊後立即調用 updateGui，
                // 讓 tick 循環自然刷新 GUI，避免快速點擊導致的 TPS 驟降
                clearSortedItemsCache(block.getLocation());
                return false;
            }

            @Override
            public boolean onClick(Player player, int i, ItemStack itemStack, ClickAction clickAction) {
                return false;
            }
        };
    }

    @Override
    public void onNetworkUpdate(Block block, NetworkInfo networkInfo) {}

    @Override
    public int[] getInputSlots() {
        return new int[0];
    }

    @Override
    public int[] getOutputSlots() {
        return new int[0];
    }

    @Override
    @OverridingMethodsMustInvokeSuper
    public void init(@Nonnull BlockMenuPreset preset) {
        for (int slot : getBorderSlots()) {
            preset.addItem(slot, ChestMenuUtils.getBackground());
            preset.addMenuClickHandler(slot, ChestMenuUtils.getEmptyClickHandler());
        }
        preset.setSize(54);
    }

    @Override
    @OverridingMethodsMustInvokeSuper
    public void newInstance(@Nonnull BlockMenu menu, @Nonnull Block block) {
        menu.addMenuOpeningHandler(player -> {
            NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(block.getLocation());
            if (info != null) {
                info.getStorage().invalidateStorageCache();
                info.getStorage().clearTakeAndPushCache();
                info.setNeedsStorageUpdate(true);
                info.setNeedsRecipeUpdate(true);
            }
            clearSortedItemsCache(block.getLocation());
        });

        menu.replaceExistingItem(getPageNext(), MenuItems.PAGE_NEXT_STACK);
        menu.addMenuClickHandler(getPageNext(), (player, i, cursor, clickAction) -> {
            setPage(block, getPage(block) + 1);
            updateGui(block);
            return false;
        });

        menu.replaceExistingItem(getPagePrevious(), MenuItems.PAGE_PREVIOUS_STACK);
        menu.addMenuClickHandler(getPagePrevious(), (player, i, cursor, clickAction) -> {
            setPage(block, getPage(block) - 1);
            updateGui(block);
            return false;
        });

        menu.replaceExistingItem(getChangeSort(), MenuItems.CHANGE_SORT_STACK);
        menu.addMenuClickHandler(getChangeSort(), (player, i, cursor, clickAction) -> {
            String value = StorageCacheUtils.getData(block.getLocation(), SORT_KEY);
            if (value == null) {
                setSort(block, 0);
                return false;
            }
            setSort(block, Integer.parseInt(value) + 1);
            return false;
        });

        menu.replaceExistingItem(getFilter(), MenuItems.FILTER_STACK);
        menu.addMenuClickHandler(getFilter(), (player, i, cursor, clickAction) -> {
            if (clickAction.isShiftClicked()) {
                String filter = getFilter(block);
                if (filter.isEmpty()) {
                    player.sendMessage(CMIChatColor.translate("&c&l你還沒有設置過濾器"));
                    player.closeInventory();
                    return false;
                }

                player.chat("/sf search " + filter);
                return false;
            }

            if (clickAction.isRightClicked()) {
                setFilter(block, "");
                return false;
            }

            player.closeInventory();
            player.sendMessage(ChatColor.YELLOW + "請輸入你想要過濾的物品名稱(顯示名)或類型");
            ChatUtils.awaitInput(player, filter -> {
                if (filter.isBlank()) {
                    return;
                }
                setFilter(block, filter.toLowerCase(Locale.ROOT));
                player.sendMessage(ChatColor.GREEN + "已啓用過濾器");
                menu.open(player);
            });

            return false;
        });

        for (int slot : getDisplaySlots()) {
            menu.replaceExistingItem(slot, MenuItems.EMPTY);
        }

        menu.addMenuClickHandler(getInputSlot(), (player, slot, cursor, clickAction) -> {
            NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(block.getLocation());
            if (info == null) {
                return true;
            }

            ItemStack cursorItem = player.getItemOnCursor();
            if (cursorItem != null && !cursorItem.getType().isAir()) {
                info.getStorage().pushItem(cursorItem);
                player.setItemOnCursor(cursorItem.getAmount() <= 0 ? null : cursorItem);
            }

            ItemStack slotItem = menu.getItemInSlot(getInputSlot());
            if (slotItem != null && !slotItem.getType().isAir()) {
                info.getStorage().pushItem(slotItem);
            }

            return false;
        });

        if (fastInsert()) {
            menu.addPlayerInventoryClickHandler((p, s, itemStack, a) -> {
                if (!a.isShiftClicked() || a.isRightClicked()) {
                    return true;
                }

                // Shift+Left-click
                NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(block.getLocation());
                if (info == null) {
                    return false;
                }

                if (itemStack != null && !itemStack.getType().isAir()) {
                    info.getStorage().pushItem(itemStack);
                }

                return false;
            });
        }

        addJEGFindingButton(menu, getJEGFindingButtonSlot());
    }

    @Override
    public void onNetworkTick(Block block, NetworkInfo networkInfo) {}

    public static Comparator<Map.Entry<ItemStack, Long>> int2Sort(int id) {
        if (id == 0) return ALPHABETICAL_SORT;
        if (id == 1) return NUMERICAL_SORT;
        if (id == 2) return MATERIAL_SORT;
        return ALPHABETICAL_SORT;
    }

    public static String getSortKey(ItemStack item) {
        return sortKeyCache.computeIfAbsent(item, k -> CMIChatColor.stripColor(ItemUtils.getItemName(k)));
    }

    protected boolean doFilterNoJEG(Map.Entry<ItemStack, Long> x, String filter) {
        String itemType = x.getKey().getType().toString().toLowerCase(Locale.ROOT);
        if (itemType.startsWith(filter)) {
            return false;
        }
        String displayName = ItemStackHelper.getDisplayName(x.getKey());
        String cleanName = ChatColor.stripColor(displayName).toLowerCase(Locale.ROOT);

        return !cleanName.contains(filter);
    }

    /**
     * 使用 Set 參數的 JEG 過濾方法 (F4: HashSet 優化)
     */
    protected boolean doFilterWithJEG(Map.Entry<ItemStack, Long> x, Set<SlimefunItem> slimefunItems, String filter) {
        ItemStack item = x.getKey();
        if (item.getType().isItem() && SlimefunItem.getOptionalByItem(item).isEmpty()) {
            String displayName = ItemStackHelper.getDisplayName(item);
            String cleanName = ChatColor.stripColor(displayName).toLowerCase(Locale.ROOT);

            // F2: 使用拼音緩存
            String pyName = PinyinCache.toPinyinFull(cleanName);
            String pyFirstLetter = PinyinCache.toPinyinFirstLetter(cleanName);
            boolean matches = cleanName.contains(filter)
                    || pyName.contains(filter.toLowerCase())
                    || pyFirstLetter.contains(filter.toLowerCase());
            return !matches;
        }
        Optional<SlimefunItem> sfItem = SlimefunItem.getOptionalByItem(item);
        // F4: Set.contains() 是 O(1)
        return sfItem.map(s -> !slimefunItems.contains(s)).orElse(true);
    }

    /**
     * F1: 獲取緩存的搜索結果。
     * 以 filter 字符串為 key，緩存 filterItems() 返回的 List<SlimefunItem>。
     * 當過濾器未變化時（TTL 內），直接複用緩存。
     */
    protected List<SlimefunItem> getCachedFilterItems(Player player, String filter, boolean isPinyinSearch) {
        long now = System.currentTimeMillis();
        Long cachedTime = searchCacheTime.get(filter);
        if (cachedTime != null && (now - cachedTime) < SEARCH_CACHE_TTL) {
            List<SlimefunItem> cached = searchCache.get(filter);
            if (cached != null) return cached;
        }

        SearchGroup group = new SearchGroup(null, player, filter, isPinyinSearch);
        List<SlimefunItem> result = group.filterItems(player, filter, isPinyinSearch);

        // 緩存大小限制，防止內存泄漏
        if (searchCache.size() >= SEARCH_CACHE_MAX_SIZE) {
            clearSearchCache();
        }

        searchCache.put(filter, result);
        searchCacheTime.put(filter, now);
        return result;
    }

    /**
     * 清空搜索緩存
     */
    public static void clearSearchCache() {
        searchCache.clear();
        searchCacheTime.clear();
    }

    /**
     * 清空指定位置的排序結果緩存和顯示槽位緩存
     */
    public static void clearSortedItemsCache(@Nonnull Location loc) {
        sortedItemsCacheMap.remove(loc);
        displaySlotCacheMap.remove(loc);
        lastFilterDisplayMap.remove(loc);
    }

    /**
     * 清空所有排序結果緩存和顯示槽位緩存
     */
    public static void clearAllSortedItemsCache() {
        sortedItemsCacheMap.clear();
        displaySlotCacheMap.clear();
        lastFilterDisplayMap.clear();
        if (sortKeyCache.size() > SORT_KEY_CACHE_MAX) sortKeyCache.clear();
    }

    /**
     * F5+F7: 排序結果緩存內部類
     * 存儲上一次的過濾、排序、置頂結果，避免每 tick 重複計算
     * 使用 storage size + total amount + filter + sort 作為髒檢測條件
     */
    private static class SortedItemsCache {
        final String filter;
        final int sortId;
        final int storageSize;
        final long storageTotalAmount;
        final int storageKeyHash;
        final boolean isCreative;
        final List<Map.Entry<ItemStack, Long>> items;
        final int pinnedCount;
        final long createTime;
        private static final long CACHE_TTL = 500; // 500ms 緩存超時

        SortedItemsCache(
                String filter,
                int sortId,
                int storageSize,
                long storageTotalAmount,
                int storageKeyHash,
                boolean isCreative,
                List<Map.Entry<ItemStack, Long>> items,
                int pinnedCount) {
            this.filter = filter;
            this.sortId = sortId;
            this.storageSize = storageSize;
            this.storageTotalAmount = storageTotalAmount;
            this.storageKeyHash = storageKeyHash;
            this.isCreative = isCreative;
            this.items = items;
            this.pinnedCount = pinnedCount;
            this.createTime = System.currentTimeMillis();
        }

        boolean isValid(
                String filter,
                int sortId,
                int storageSize,
                long storageTotalAmount,
                int storageKeyHash,
                boolean isCreative) {
            if (System.currentTimeMillis() - createTime > CACHE_TTL) return false;
            return this.filter.equals(filter)
                    && this.sortId == sortId
                    && this.storageSize == storageSize
                    && this.storageTotalAmount == storageTotalAmount
                    && this.storageKeyHash == storageKeyHash
                    && this.isCreative == isCreative;
        }
    }

    /**
     * F8: 顯示槽位緩存內部類
     * 記錄每個槽位上一次顯示的物品類型和數量，避免無謂的 replaceExistingItem + createDisplayItem
     */
    private static class DisplaySlotCache {
        // slot -> 編碼：物品類型 + 數量 + 是否置頂
        private final Map<Integer, SlotState> slotStates = new HashMap<>();

        boolean isEmptySlot(int slot) {
            SlotState state = slotStates.get(slot);
            return state != null && state.isEmpty;
        }

        void markEmpty(int slot) {
            slotStates.put(slot, SlotState.EMPTY);
        }

        boolean isUnchanged(int slot, @Nonnull ItemStack itemStack, long amount, boolean isPinned) {
            SlotState state = slotStates.get(slot);
            if (state == null || state.isEmpty) return false;
            return state.amount == amount
                    && state.isPinned == isPinned
                    && state.itemType == itemStack.getType()
                    && state.itemHash == itemStack.hashCode();
        }

        void update(int slot, @Nonnull ItemStack itemStack, long amount, boolean isPinned) {
            slotStates.put(slot, new SlotState(itemStack.getType(), itemStack.hashCode(), amount, isPinned));
        }

        private static class SlotState {
            static final SlotState EMPTY = new SlotState(null, 0, 0, false);

            final org.bukkit.Material itemType;
            final int itemHash;
            final long amount;
            final boolean isPinned;
            final boolean isEmpty;

            SlotState(org.bukkit.Material itemType, int itemHash, long amount, boolean isPinned) {
                this.itemType = itemType;
                this.itemHash = itemHash;
                this.amount = amount;
                this.isPinned = isPinned;
                this.isEmpty = (itemType == null);
            }
        }
    }

    public boolean fastInsert() {
        return true;
    }

    public int getJEGFindingButtonSlot() {
        return 17;
    }

    private static final Map<Location, String> lastFilterDisplayMap = new ConcurrentHashMap<>();

    protected void updateFilterButton(BlockMenu blockMenu, String filter) {
        Location loc = blockMenu.getLocation();
        String last = lastFilterDisplayMap.get(loc);
        if (filter.equals(last)) return;
        lastFilterDisplayMap.put(loc, filter);
        if (filter.isEmpty()) {
            blockMenu.replaceExistingItem(getFilter(), MenuItems.FILTER_STACK);
        } else {
            blockMenu.replaceExistingItem(getFilter(), createSearchingFilterItem(filter));
        }
    }

    private static ItemStack createSearchingFilterItem(String filter) {
        ItemStack item = new ItemStack(Material.NAME_TAG);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(CMIChatColor.translate("&a搜索中: &f" + filter));
            meta.setLore(CMIChatColor.translate(List.of("", "&e左鍵修改過濾器", "&e右鍵清除過濾器", "&aShift點擊將在粘液書中搜索當前物品")));
            meta.addEnchant(Enchantment.LUCK, 1, true);
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
            item.setItemMeta(meta);
        }
        return item;
    }
}
