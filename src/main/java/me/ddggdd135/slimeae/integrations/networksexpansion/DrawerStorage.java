package me.ddggdd135.slimeae.integrations.networksexpansion;

import com.balugaq.netex.api.data.ItemContainer;
import com.balugaq.netex.api.data.StorageUnitData;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import com.ytdd9527.networksexpansion.implementation.machines.unit.NetworksDrawer;
import com.ytdd9527.networksexpansion.utils.databases.DataStorage;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import java.util.*;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.guguslimefunlib.api.ItemHashMap;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.guguslimefunlib.items.ItemStackCache;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.api.interfaces.IStorage;
import me.ddggdd135.slimeae.api.items.ItemInfo;
import me.ddggdd135.slimeae.api.items.ItemRequest;
import me.ddggdd135.slimeae.api.items.ItemStorage;
import me.ddggdd135.slimeae.utils.ItemKeyMatcher;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

public class DrawerStorage implements IStorage {
    private StorageUnitData data;
    private boolean isReadOnly;
    private final Location location;
    private final SlimefunBlockData originalBlockData;

    public DrawerStorage(@Nonnull Block block) {
        this(block, false);
    }

    public DrawerStorage(@Nonnull Block block, boolean isReadOnly) {
        if (!SlimeAEPlugin.getNetworksExpansionIntegration().isLoaded())
            throw new RuntimeException("NetworksExpansion is not loaded");
        this.location = block.getLocation();
        SlimefunBlockData blockData = StorageCacheUtils.getBlock(block.getLocation());
        this.originalBlockData = blockData;
        data = NetworksDrawer.getStorageData(block.getLocation());
        this.isReadOnly = isReadOnly;
    }

    private boolean isBlockValid() {
        return originalBlockData != null && StorageCacheUtils.getBlock(location) == originalBlockData;
    }


    // NetworksExpansion 2.1.12x 起 depositItemStack 多了 Location accessor 參數, 舊簽名被移除。
    // 直接呼叫會在新版上 NoSuchMethodError, 所以用 MethodHandle 在執行期挑選存在的簽名。
    private static volatile java.lang.invoke.MethodHandle depositHandle;
    private static volatile boolean depositWithAccessor;

    private static void resolveDeposit() throws ReflectiveOperationException {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.publicLookup();
        try {
            depositHandle = lookup.findVirtual(
                    StorageUnitData.class,
                    "depositItemStack",
                    java.lang.invoke.MethodType.methodType(
                            void.class, Location.class, Map.Entry.class, boolean.class));
            depositWithAccessor = true;
        } catch (NoSuchMethodException e) {
            depositHandle = lookup.findVirtual(
                    StorageUnitData.class,
                    "depositItemStack",
                    java.lang.invoke.MethodType.methodType(void.class, Map.Entry.class, boolean.class));
            depositWithAccessor = false;
        }
    }

    private void deposit(@Nonnull StorageUnitData unit, @Nonnull Map.Entry<ItemStack, Integer> entry) {
        try {
            if (depositHandle == null) resolveDeposit();
            if (depositWithAccessor) depositHandle.invoke(unit, location, entry, true);
            else depositHandle.invoke(unit, entry, true);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException("NetworksExpansion depositItemStack 不相容", t);
        }
    }

    @Override
    public void pushItem(@Nonnull ItemStackCache itemStackCache) {
        if (!isReadOnly && data != null && isBlockValid()) data.depositItemStack(itemStackCache.getItemStack(), true);
    }

    @Override
    public void pushItem(@Nonnull ItemInfo itemInfo) {
        if (!isReadOnly && data != null && isBlockValid()) {
            // 抽屜數量是 int: 單次最多存入 Integer.MAX_VALUE, 超出部分保留在 itemInfo, 避免強轉成負數
            long total = itemInfo.getAmount();
            int batch = (int) Math.min(total, Integer.MAX_VALUE);
            Map.Entry<ItemStack, Integer> entry =
                    new AbstractMap.SimpleEntry<>(itemInfo.getItemKey().getItemStack(), batch);
            deposit(data, entry);
            itemInfo.setAmount(entry.getValue() + (total - batch));
        }
    }

    @Override
    public boolean contains(@Nonnull ItemRequest[] requests) {
        if (data == null || !isBlockValid()) return false;
        List<ItemContainer> items = data.getStoredItems();
        for (ItemRequest request : requests) {
            boolean found = false;
            for (ItemContainer itemContainer : items) {
                if (SlimefunUtils.isItemSimilar(
                        request.getKey().getItemStack(), itemContainer.getSampleDirectly(), true, false)) {
                    if (itemContainer.getAmount() < request.getAmount()) return false;
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        return true;
    }

    @Nonnull
    @Override
    public ItemStorage takeItem(@Nonnull ItemRequest[] requests) {
        if (data == null || !isBlockValid()) return new ItemStorage();

        ItemStorage storage = new ItemStorage();
        for (ItemRequest request : requests) {
            // 請求數量可能超過 int 上限, 先夾住再轉型, 避免變成負數
            int amount = (int) Math.min(request.getAmount(), Integer.MAX_VALUE);

            for (ItemContainer itemContainer : data.getStoredItemsDirectly()) {
                int containerAmount = itemContainer.getAmount();
                if (itemContainer.getSampleDirectly().isSimilar(request.getKey().getItemStack())) {
                    int take = Math.min(amount, containerAmount);
                    if (take > 0) {
                        itemContainer.removeAmount(take);
                        DataStorage.setStoredAmount(data.getId(), itemContainer.getId(), itemContainer.getAmount());

                        storage.addItem(request.getKey(), take);
                    }
                    break;
                }
            }
        }
        return storage;
    }

    @Override
    @Nonnull
    public ItemHashMap<Long> getStorageUnsafe() {
        ItemHashMap<Long> storage = new ItemHashMap<>();
        if (data == null || !isBlockValid()) return storage;
        for (ItemContainer itemContainer : data.getStoredItemsDirectly()) {
            storage.putKey(keyFor(itemContainer), (long) itemContainer.getAmount());
        }

        return storage;
    }

    /**
     * 每個抽屜格 (ItemContainer id) 的 ItemKey 快取。
     *
     * <p>原本 {@code storage.put(sample, ...)} 每次都 {@code new ItemKey(sample)}: asOne() 複製整個物品 (含 NBT)、
     * 解包 NMS、讀取 Slimefun ID。自動合成每次建立任務都會強制重新匯整整個網路, 抽屜裡每種物品都要複製一次,
     * 是 spark 配置分析中 DrawerStorage.getStorageUnsafe → ItemHashMap.put 的來源。
     *
     * <p>ItemContainer 建立時就把樣本固定為數量 1 的複本, 之後不會原地修改。快取以「樣本物件本身」判斷有效:
     * 樣本被換掉時物件不同就重建; 命中時仍以 {@link ItemKeyMatcher#matches} (與 ItemKey#equals 相同規則,
     * 不配置物品) 再確認一次, 與 QuantumStorage#storedKeyFor 相同的保險。
     */
    private record CachedKey(ItemStack source, ItemKey key, @Nullable Object handle) {}

    private static final int KEY_CACHE_LIMIT = 4096;
    private final Map<Integer, CachedKey> keyCache = new java.util.concurrent.ConcurrentHashMap<>();

    @Nonnull
    private ItemKey keyFor(@Nonnull ItemContainer container) {
        ItemStack sample = container.getSampleDirectly();
        CachedKey cached = keyCache.get(container.getId());
        if (cached != null
                && cached.source() == sample
                && ItemKeyMatcher.matches(cached.key(), cached.handle(), sample)) {
            return cached.key();
        }
        ItemKey key = new ItemKey(sample);
        if (keyCache.size() >= KEY_CACHE_LIMIT) keyCache.clear();
        keyCache.put(container.getId(), new CachedKey(sample, key, ItemKeyMatcher.handleOf(key)));
        return key;
    }

    @Override
    public boolean hasVolatileTier() {
        return true;
    }

    /**
     * 抽屜存了哪些材質的快取。原本 getTierStamp / getTier 每次都掃過抽屜所有物品,
     * 抽屜多、種類多的網路單次工作因此特別貴。內容種類數改變時立即重算, 否則最多沿用 20 tick;
     * 過期只會讓寫入「順序」晚一點更新 (容量仍由 pushItem 即時判斷), 不會遺失或複製物品。
     */
    private static final class TypeSnapshot {
        final int typeCount;
        final int tick;
        final long stamp;
        final java.util.BitSet materials;

        TypeSnapshot(int typeCount, int tick, long stamp, java.util.BitSet materials) {
            this.typeCount = typeCount;
            this.tick = tick;
            this.stamp = stamp;
            this.materials = materials;
        }
    }

    private static final int SNAPSHOT_MAX_AGE_TICKS = 20;
    private static final Map<Integer, TypeSnapshot> SNAPSHOTS = new java.util.concurrent.ConcurrentHashMap<>();

    private static int currentTick() {
        try {
            return org.bukkit.Bukkit.getCurrentTick();
        } catch (Throwable t) {
            return (int) (System.currentTimeMillis() / 50);
        }
    }

    private TypeSnapshot snapshot() {
        Collection<ItemContainer> items = data.getStoredItemsDirectly();
        int count = items.size();
        int now = currentTick();
        TypeSnapshot snap = SNAPSHOTS.get(data.getId());
        if (snap != null && snap.typeCount == count && now - snap.tick >= 0 && now - snap.tick < SNAPSHOT_MAX_AGE_TICKS)
            return snap;
        java.util.BitSet materials = new java.util.BitSet();
        long h = 0x9E3779B97F4A7C15L;
        try {
            for (ItemContainer itemContainer : items) {
                ItemStack sample = itemContainer.getSampleDirectly();
                if (sample == null) continue;
                int ordinal = sample.getType().ordinal();
                materials.set(ordinal);
                long x = ordinal + 1L;
                x *= 0xBF58476D1CE4E5B9L;
                x ^= (x >>> 31);
                h += x; // 加法: 與容器順序無關
            }
        } catch (ConcurrentModificationException e) {
            // 其他執行緒正在修改抽屜: 這次不快取, 下次再算
            return new TypeSnapshot(-1, now, h, materials);
        }
        if (SNAPSHOTS.size() > 100_000) SNAPSHOTS.clear();
        snap = new TypeSnapshot(count, now, h, materials);
        SNAPSHOTS.put(data.getId(), snap);
        return snap;
    }

    /** 與 {@link #getTier} 的判斷條件對應: 有效性 + 目前存放的所有材質 (與順序無關的雜湊)。 */
    @Override
    public long getTierStamp() {
        if (data == null || !isBlockValid()) return -1L;
        return snapshot().stamp;
    }

    @Override
    public int getTier(@Nonnull ItemKey itemStack) {
        if (data == null || !isBlockValid()) return -1;
        return snapshot().materials.get(itemStack.getItemStack().getType().ordinal()) ? 3000 : 0;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DrawerStorage that)) return false;
        return Objects.equals(data.getId(), that.data.getId());
    }

    @Override
    public int hashCode() {
        if (data == null) return 0;
        return data.getId();
    }
}
