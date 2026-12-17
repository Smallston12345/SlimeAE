package me.ddggdd135.slimeae.api.items;

import it.unimi.dsi.fastutil.objects.ObjectIntImmutablePair;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.guguslimefunlib.api.ItemHashMap;
import me.ddggdd135.guguslimefunlib.api.ItemHashSet;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.guguslimefunlib.items.ItemStackCache;
import me.ddggdd135.slimeae.api.ConcurrentHashSet;
import me.ddggdd135.slimeae.api.interfaces.IStorage;
import me.ddggdd135.slimeae.utils.ItemUtils;
import me.ddggdd135.slimeae.utils.PerfStats;
import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;

public class StorageCollection implements IStorage {
    private final Set<IStorage> storages;
    private final Map<ItemKey, IStorage> takeCache;
    private final Map<ItemKey, IStorage> pushCache;
    private final ItemHashSet notIncluded;

    private volatile ItemHashMap<Long> cachedStorage = null;
    private volatile Map<ItemKey, List<IStorage>> itemToStorageIndex = null;
    private volatile long lastCacheTime = 0;
    // 全量彙總 (遍歷所有存儲) 很貴; 經由本集合的存取都會用 adjustCache 即時修正快取,
    // 只有外部直接改動存儲 (例如從 Networks 介面拿東西) 才需要靠重建來同步, 1 秒延遲可接受。
    private static final long STORAGE_CACHE_INTERVAL = 1000;

    // pushItem 用: 每種物品的「存儲嘗試順序」快取 (P1)。
    //
    // 同一網路在同一「拓撲版本 + 相關層級版本」下, 同一種物品的多次寫入共用同一份不可變排序。
    // 失效條件 (全部都是「只讓受影響的物品」失效, 不再整個網路一起重算):
    //   1. 拓撲: 存儲增減 (topologyVersion)。網路結構改變 (加入/移除/斷線/分裂/升級) 時
    //      NetworkData 會直接重建整個 StorageCollection, 快取自然清空。
    //      注意: invalidateStorageCache() 只代表「存量快照要重算」, 不再讓排序失效
    //      (自動合成會頻繁呼叫它, 原本因此一直整批重建排序)。
    //   2. ME 元件: 某元件新增 / 取光某種物品 -> CellKeyEpochs 對「該物品」遞增版本。
    //   3. 量子存儲 / 桶 / 抽屜: 可能在 SlimeAE 之外改變 (玩家操作介面、方塊破壞、區塊卸載)。
    //      以輪詢偵測, 但每個 tick 只檢查一小批 (VOLATILE_POLL_PER_TICK 個), 並只讓
    //      「變動前後材質」相關的物品失效; 無法判斷材質的 (抽屜) 才讓全部失效。
    //   4. 保險: 快取最長存活 PUSH_ORDER_MAX_AGE (30 秒), 並保留慢速正確路徑 (重新排序)。
    // 注意: 這裡只快取「嘗試順序」, 絕不快取「能不能寫入」。每次寫入仍由各存儲即時檢查容量。
    private static final long PUSH_ORDER_MAX_AGE = 30000; // 失效條件已精確, 這只是保險
    private static final int PUSH_ORDER_CACHE_LIMIT = 65536;
    private static final int VOLATILE_POLL_PER_TICK = 32;
    private final Map<ItemKey, PushOrder> pushOrderCache = new ConcurrentHashMap<>();

    private static final class PushOrder {
        final IStorage[] order;
        final long topologyVersion;
        final long materialEpoch;
        final long allEpoch;
        final long cellEpoch;
        final long time;

        PushOrder(IStorage[] order, long topologyVersion, long materialEpoch, long allEpoch, long cellEpoch, long time) {
            this.order = order;
            this.topologyVersion = topologyVersion;
            this.materialEpoch = materialEpoch;
            this.allEpoch = allEpoch;
            this.cellEpoch = cellEpoch;
            this.time = time;
        }
    }

    /** 只在存儲增減時遞增 (與存量快照的 changeVersion 分開)。 */
    private volatile long topologyVersion = 0;

    // ---- 量子 / 桶 / 抽屜 的輪詢狀態 (以 volatileLock 保護) ----
    private final Object volatileLock = new Object();
    private IStorage[] volatileStorages = new IStorage[0];
    private long[] volatileStamps = new long[0];
    private int[] volatileMaterials = new int[0];
    private long volatileListVersion = -1;
    private int volatileCursor = 0;
    private int volatilePollTick = Integer.MIN_VALUE;
    // 「只接受自己存放材質」的存儲 (量子 / 桶), 依材質分組的索引; 材質有變動時才重建
    private Map<Integer, IStorage[]> materialIndex = new java.util.HashMap<>();
    private boolean materialIndexDirty = true;
    /** 以材質 ordinal 為索引的層級版本; 最後一格 (ALL) 代表「全部物品」。 */
    private final long[] materialEpochs = new long[org.bukkit.Material.values().length + 1];
    private static final int ALL = org.bukkit.Material.values().length;

    // 匯入總線用: 某種物品最近「一個都推不進去」(網路滿了) 的時間。在這段時間內匯入總線直接跳過,
    // 不再每 tick 把所有存儲白試一輪。只影響匯入總線 (物品留在來源機器裡), 不會吞物品。
    private static final long REJECT_TTL = 1000;
    // 只在「儲存狀態版本」沒變時有效: 記錄當時的取出版本與拓撲版本, 期間只要有任何物品被取出
    // (可能騰出空間) 或存儲增減, 這筆「放不下」就作廢, 下次照常嘗試寫入。
    private final Map<ItemKey, Rejection> rejectedAt = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong takeEpoch = new java.util.concurrent.atomic.AtomicLong();

    private static final class Rejection {
        final long time;
        final long takeEpoch;
        final long topology;

        Rejection(long time, long takeEpoch, long topology) {
            this.time = time;
            this.takeEpoch = takeEpoch;
            this.topology = topology;
        }
    }

    private void markRejected(@Nonnull ItemKey key) {
        rejectedAt.put(key, new Rejection(System.currentTimeMillis(), takeEpoch.get(), topologyVersion));
    }

    private volatile long changeVersion = 0;
    private volatile long cachedVersion = -1;

    public StorageCollection(@Nonnull IStorage... storages) {
        this.storages = new ConcurrentHashSet<>();
        this.takeCache = new ConcurrentHashMap<>();
        this.pushCache = new ConcurrentHashMap<>();
        this.notIncluded = new ItemHashSet();
        for (IStorage storage : storages) {
            addStorage(storage);
        }
    }

    public Set<IStorage> getStorages() {
        return storages;
    }

    public void addStorage(@Nullable IStorage storage) {
        if (storage == null) return;
        if (storage instanceof StorageCollection storageCollection) {
            storages.addAll(storageCollection.getStorages());
            topologyVersion++;
            invalidateStorageCache();
            return;
        }
        storages.add(storage);
        notIncluded.clear();
        topologyVersion++;
        invalidateStorageCache();
    }

    public boolean removeStorage(@Nonnull IStorage storage) {
        if (storage instanceof StorageCollection storageCollection) {
            boolean result = false;
            for (IStorage iStorage : storageCollection.getStorages()) {
                result |= removeStorage(iStorage);
            }

            return result;
        }
        takeCache.values().removeIf(v -> v == storage);
        pushCache.values().removeIf(v -> v == storage);

        boolean removed = storages.remove(storage);
        if (removed) {
            topologyVersion++;
            invalidateStorageCache();
        }
        return removed;
    }

    public void pushItem(@Nonnull ItemStackCache itemStackCache) {
        ItemStack itemStack = itemStackCache.getItemStack();
        ItemKey key = itemStackCache.getItemKey();
        int originalAmount = itemStack.getAmount();
        pushItem0(itemStackCache, itemStack, key);

        if (originalAmount > 0) {
            if (!itemStack.getType().isAir() && itemStack.getAmount() == originalAmount) {
                markRejected(key);
            } else if (!rejectedAt.isEmpty()) {
                rejectedAt.remove(key);
            }
        }
    }

    /**
     * 此物品最近是否被整個網路拒收 (所有存儲都放不下)。給匯入總線用來跳過無意義的嘗試。
     */
    public boolean isRecentlyRejected(@Nonnull ItemKey key) {
        if (rejectedAt.isEmpty()) return false;
        Rejection r = rejectedAt.get(key);
        if (r == null) return false;
        if (System.currentTimeMillis() - r.time < REJECT_TTL
                && r.takeEpoch == takeEpoch.get()
                && r.topology == topologyVersion) {
            PerfStats.REJECT_CACHE_HIT.increment();
            return true;
        }
        rejectedAt.remove(key, r);
        return false;
    }

    /**
     * 輪詢一小批「可能在 SlimeAE 之外改變層級」的存儲; 有變動就遞增對應材質的版本。
     * 每個 tick 最多執行一次, 每次最多檢查 VOLATILE_POLL_PER_TICK 個, 整體成本與存儲總數脫鉤。
     */
    private void pollVolatileStorages() {
        int tick;
        try {
            tick = Bukkit.getCurrentTick();
        } catch (Throwable t) {
            return; // 非 Paper 環境: 只靠保險存活時間
        }
        synchronized (volatileLock) {
            long topo = topologyVersion;
            if (tick == volatilePollTick && volatileListVersion == topo) return;
            volatilePollTick = tick;

            if (volatileListVersion != topo) {
                List<IStorage> tmp = new ArrayList<>();
                for (IStorage storage : storages) {
                    if (storage.hasVolatileTier()) tmp.add(storage);
                }
                volatileStorages = tmp.toArray(new IStorage[0]);
                volatileStamps = new long[volatileStorages.length];
                volatileMaterials = new int[volatileStorages.length];
                for (int i = 0; i < volatileStorages.length; i++) {
                    volatileStamps[i] = safeStamp(volatileStorages[i]);
                    volatileMaterials[i] = safeMaterial(volatileStorages[i]);
                }
                volatileListVersion = topo;
                materialIndexDirty = true;
                volatileCursor = 0;
                return;
            }

            int n = volatileStorages.length;
            if (n == 0) return;
            int count = Math.min(n, VOLATILE_POLL_PER_TICK);
            for (int c = 0; c < count; c++) {
                int i = volatileCursor;
                volatileCursor = (volatileCursor + 1) % n;
                long stamp = safeStamp(volatileStorages[i]);
                if (stamp == volatileStamps[i]) continue;
                int oldMat = volatileMaterials[i];
                int newMat = safeMaterial(volatileStorages[i]);
                volatileStamps[i] = stamp;
                volatileMaterials[i] = newMat;
                if (oldMat != newMat) materialIndexDirty = true;
                bumpMaterial(oldMat);
                bumpMaterial(newMat);
                PerfStats.PUSH_ORDER_VOLATILE_CHANGE.increment();
            }
        }
    }

    private void bumpMaterial(int mat) {
        if (mat == IStorage.TIER_MATERIAL_NONE) return;
        if (mat < 0 || mat >= ALL) materialEpochs[ALL]++;
        else materialEpochs[mat]++;
    }

    private static long safeStamp(IStorage storage) {
        try {
            return storage.getTierStamp();
        } catch (Exception e) {
            return -1;
        }
    }

    private static int safeMaterial(IStorage storage) {
        try {
            return storage.getTierMaterial();
        } catch (Exception e) {
            return IStorage.TIER_MATERIAL_UNKNOWN;
        }
    }

    private static final IStorage[] NO_STORAGES = new IStorage[0];

    /** 目前存放此材質的「只接受自己材質」存儲。材質變動由輪詢偵測 (最多延遲一輪)。 */
    @Nonnull
    private IStorage[] sameMaterialStorages(int mat) {
        synchronized (volatileLock) {
            if (volatileListVersion != topologyVersion) {
                // 拓撲剛變動、尚未輪詢: 保守地讓本次走完整路徑
                List<IStorage> all = new ArrayList<>();
                for (IStorage storage : storages) if (storage.acceptsOnlyTierMaterial()) all.add(storage);
                return all.toArray(NO_STORAGES);
            }
            if (materialIndexDirty) {
                Map<Integer, List<IStorage>> tmp = new java.util.HashMap<>();
                for (int i = 0; i < volatileStorages.length; i++) {
                    IStorage st = volatileStorages[i];
                    if (!st.acceptsOnlyTierMaterial()) continue;
                    int m = volatileMaterials[i];
                    if (m == IStorage.TIER_MATERIAL_NONE) continue;
                    tmp.computeIfAbsent(m, k -> new ArrayList<>()).add(st);
                }
                Map<Integer, IStorage[]> idx = new java.util.HashMap<>();
                tmp.forEach((k, v) -> idx.put(k, v.toArray(NO_STORAGES)));
                // 材質無法判斷的也放進每次查詢 (保守)
                materialIndex = idx;
                materialIndexDirty = false;
            }
            IStorage[] exact = materialIndex.get(mat);
            IStorage[] unknown = materialIndex.get(IStorage.TIER_MATERIAL_UNKNOWN);
            if (unknown == null) return exact == null ? NO_STORAGES : exact;
            if (exact == null) return unknown;
            IStorage[] both = java.util.Arrays.copyOf(exact, exact.length + unknown.length);
            System.arraycopy(unknown, 0, both, exact.length, unknown.length);
            return both;
        }
    }

    // 「不限材質」的存儲 (ME 元件、抽屜…) 依拓撲版本預先整理成陣列: 重建排序時不必再走過
    // 全部存儲 (上千台量子存儲時, 原本每次重建都要逐一問一遍 acceptsOnlyTierMaterial)
    private volatile IStorage[] generalStorages = new IStorage[0];
    private volatile long generalTopology = Long.MIN_VALUE;

    @Nonnull
    private IStorage[] generalStorages(long topo) {
        if (generalTopology == topo) return generalStorages;
        List<IStorage> list = new ArrayList<>();
        for (IStorage storage : storages) {
            if (!storage.acceptsOnlyTierMaterial()) list.add(storage);
        }
        IStorage[] arr = list.toArray(new IStorage[0]);
        generalStorages = arr;
        generalTopology = topo;
        return arr;
    }

    @Nonnull
    private IStorage[] getPushOrder(@Nonnull ItemKey key) {
        long now = System.currentTimeMillis();
        pollVolatileStorages();
        long topo = topologyVersion;
        int mat = key.getItemStack().getType().ordinal();
        long matEpoch;
        long allEpoch;
        synchronized (volatileLock) {
            matEpoch = materialEpochs[mat];
            allEpoch = materialEpochs[ALL];
        }
        long cellEpoch = CellKeyEpochs.of(key);

        PushOrder cached = pushOrderCache.get(key);
        if (cached != null) {
            if (cached.topologyVersion == topo
                    && cached.materialEpoch == matEpoch
                    && cached.allEpoch == allEpoch
                    && cached.cellEpoch == cellEpoch
                    && now - cached.time < PUSH_ORDER_MAX_AGE) {
                PerfStats.PUSH_ORDER_HIT.increment();
                return cached.order;
            }
            if (cached.topologyVersion != topo) PerfStats.PUSH_ORDER_REBUILD_TOPOLOGY.increment();
            else if (cached.materialEpoch != matEpoch || cached.allEpoch != allEpoch)
                PerfStats.PUSH_ORDER_REBUILD_VOLATILE.increment();
            else if (cached.cellEpoch != cellEpoch) PerfStats.PUSH_ORDER_REBUILD_CELL.increment();
            else PerfStats.PUSH_ORDER_REBUILD_AGE.increment();
        }
        PerfStats.PUSH_ORDER_BUILD.increment();

        List<ObjectIntImmutablePair<IStorage>> sorted = new ArrayList<>();
        // 計算每個 storage 的 tier。
        // 「只接受自己存放材質」的存儲 (量子 / 桶) 不逐一詢問: 材質不同的永遠放不進去 (桶子原本就回傳 -1,
        // 量子原本回傳 0 但 pushItem 一定拒收), 直接從材質索引取出同材質的幾台再問 getTier。
        // 存儲很多時 (例如上千台量子存儲), 這讓重建成本從 O(全部存儲) 降到 O(元件 + 同材質存儲)。
        for (IStorage storage : generalStorages(topo)) {
            int totalTier = storage.getTier(key);
            if (totalTier < 0) continue;
            sorted.add(new ObjectIntImmutablePair<>(storage, totalTier));
        }
        IStorage[] sameMaterial = sameMaterialStorages(mat);
        for (IStorage storage : sameMaterial) {
            int totalTier = storage.getTier(key); // 即時確認, 索引過期也不會放錯
            if (totalTier < 0) continue;
            sorted.add(new ObjectIntImmutablePair<>(storage, totalTier));
        }
        // 根據 tier 由高到低排序
        sorted.sort(Comparator.<ObjectIntImmutablePair<IStorage>>comparingInt(ObjectIntImmutablePair::rightInt)
                .reversed());

        IStorage[] order = new IStorage[sorted.size()];
        for (int i = 0; i < order.length; i++) order[i] = sorted.get(i).left();

        // 優先順序可能已改變: 「上次成功寫入的存儲」捷徑也要一併作廢, 否則它會繞過新的優先順序
        if (cached != null) pushCache.remove(key);

        if (pushOrderCache.size() >= PUSH_ORDER_CACHE_LIMIT) {
            // 先淘汰久未使用 (建立超過 5 秒) 的項目, 仍然太多才全部清空
            long cutoff = now - 5000;
            pushOrderCache.values().removeIf(o -> o.time < cutoff);
            if (pushOrderCache.size() >= PUSH_ORDER_CACHE_LIMIT) pushOrderCache.clear();
        }
        pushOrderCache.put(key, new PushOrder(order, topo, matEpoch, allEpoch, cellEpoch, now));
        return order;
    }

    private void pushItem0(@Nonnull ItemStackCache itemStackCache, @Nonnull ItemStack itemStack, @Nonnull ItemKey key) {
        if (notIncluded.contains(key)) notIncluded.remove(key);

        int amountBefore = itemStack.getAmount();
        // 先驗證 / 取得寫入順序: 若優先順序已失效, 這一步會順便作廢 pushCache 捷徑
        IStorage[] order = getPushOrder(key);
        IStorage pushStorage = pushCache.get(key);
        if (pushStorage != null) {
            pushStorage.pushItem(itemStackCache);
            int pushed = amountBefore - itemStack.getAmount();
            if (pushed > 0) adjustCache(key, pushed);
        }

        if (itemStack.getType().isAir() || itemStack.getAmount() == 0) return;

        for (IStorage candidate : order) {
            // pushStorage 剛才已經試過且沒吃下, 不必再試一次
            if (candidate == pushStorage) continue;
            int beforeAmount = itemStack.getAmount();
            candidate.pushItem(itemStackCache);
            int pushed = beforeAmount - itemStack.getAmount();
            if (pushed > 0) {
                // 只記住真的吃下物品的 storage; 記住一個滿的 storage 會讓下一次
                // 呼叫先白試它一輪
                pushCache.put(key, candidate);
                adjustCache(key, pushed);
            }
            if (itemStack.getType().isAir() || itemStack.getAmount() == 0) return;
        }
    }

    public void pushItem(@Nonnull ItemInfo itemInfo) {
        long originalAmount = itemInfo.getAmount();
        pushInfo0(itemInfo);
        if (originalAmount > 0) {
            if (itemInfo.getAmount() == originalAmount) {
                markRejected(itemInfo.getItemKey());
            } else if (!rejectedAt.isEmpty()) {
                rejectedAt.remove(itemInfo.getItemKey());
            }
        }
    }

    private void pushInfo0(@Nonnull ItemInfo itemInfo) {
        ItemKey key = itemInfo.getItemKey();

        if (notIncluded.contains(key)) notIncluded.remove(key);

        long amountBefore = itemInfo.getAmount();
        IStorage[] order = getPushOrder(key);
        IStorage pushStorage = pushCache.get(key);
        if (pushStorage != null) {
            pushStorage.pushItem(itemInfo);
            long pushed = amountBefore - itemInfo.getAmount();
            if (pushed > 0) adjustCache(key, pushed);
        }

        if (itemInfo.isEmpty()) return;

        for (IStorage candidate : order) {
            // pushStorage 剛才已經試過且沒吃下, 不必再試一次
            if (candidate == pushStorage) continue;
            long beforeAmount = itemInfo.getAmount();
            candidate.pushItem(itemInfo);
            long pushed = beforeAmount - itemInfo.getAmount();
            if (pushed > 0) {
                // 只記住真的吃下物品的 storage; 記住一個滿的 storage 會讓下一次
                // 呼叫先白試它一輪
                pushCache.put(key, candidate);
                adjustCache(key, pushed);
            }
            if (itemInfo.isEmpty()) return;
        }
    }

    public boolean contains(@Nonnull ItemRequest[] requests) {
        ItemHashMap<Long> storage = getStorageUnsafe();
        for (ItemRequest request : requests) {
            if (notIncluded.contains(request.getKey())) return false;
            if (!ItemUtils.contains(storage, request)) {
                notIncluded.add(request.getKey());
                return false;
            }
        }
        return requests.length != 0;
    }

    @Nonnull
    public ItemStorage takeItem(@Nonnull ItemRequest[] requests) {
        ItemStorage found = new ItemStorage();

        long[] remaining = new long[requests.length];
        for (int i = 0; i < requests.length; i++) {
            remaining[i] = requests[i].getAmount();
        }

        Map<IStorage, List<int[]>> cacheGroups = new HashMap<>();
        for (int i = 0; i < requests.length; i++) {
            if (remaining[i] <= 0) continue;
            IStorage cached = takeCache.get(requests[i].getKey());
            if (cached == null) continue;
            cacheGroups.computeIfAbsent(cached, k -> new ArrayList<>()).add(new int[] {i});
        }
        for (Map.Entry<IStorage, List<int[]>> group : cacheGroups.entrySet()) {
            List<int[]> idxList = group.getValue();
            ItemRequest[] subReqs = new ItemRequest[idxList.size()];
            for (int j = 0; j < idxList.size(); j++) {
                int idx = idxList.get(j)[0];
                subReqs[j] = new ItemRequest(requests[idx].getKey(), remaining[idx]);
            }
            ItemStorage result = group.getKey().takeItem(subReqs);
            ItemHashMap<Long> resultMap = result.getStorageUnsafe();
            for (int j = 0; j < idxList.size(); j++) {
                int idx = idxList.get(j)[0];
                long takenAmount = resultMap.getOrDefault(requests[idx].getKey(), 0L);
                if (takenAmount > 0) {
                    found.addItem(requests[idx].getKey(), takenAmount);
                    remaining[idx] -= takenAmount;
                }
            }
        }

        boolean allSatisfied = true;
        for (long r : remaining) {
            if (r > 0) {
                allSatisfied = false;
                break;
            }
        }

        if (!allSatisfied) {
            Map<ItemKey, List<IStorage>> index = itemToStorageIndex;
            Set<IStorage> relevantStorages = null;
            if (index != null) {
                relevantStorages = new LinkedHashSet<>();
                for (int i = 0; i < requests.length; i++) {
                    if (remaining[i] <= 0) continue;
                    List<IStorage> candidates = index.get(requests[i].getKey());
                    if (candidates != null) relevantStorages.addAll(candidates);
                }
            }
            Iterable<IStorage> toScan = relevantStorages != null ? relevantStorages : storages;
            for (IStorage storage : toScan) {
                List<ItemRequest> subRequests = new ArrayList<>();
                int[] indices = new int[requests.length];
                int subCount = 0;
                for (int i = 0; i < requests.length; i++) {
                    if (remaining[i] > 0) {
                        indices[subCount] = i;
                        subRequests.add(new ItemRequest(requests[i].getKey(), remaining[i]));
                        subCount++;
                    }
                }
                if (subRequests.isEmpty()) break;

                ItemStorage result = storage.takeItem(subRequests.toArray(new ItemRequest[0]));
                ItemHashMap<Long> resultStorage = result.getStorageUnsafe();

                for (int j = 0; j < subCount; j++) {
                    int idx = indices[j];
                    Long takenAmount = resultStorage.getKey(requests[idx].getKey());
                    if (takenAmount != null && takenAmount > 0) {
                        found.addItem(requests[idx].getKey(), takenAmount);
                        remaining[idx] -= takenAmount;
                        takeCache.put(requests[idx].getKey(), storage);
                    }
                }

                allSatisfied = true;
                for (long r : remaining) {
                    if (r > 0) {
                        allSatisfied = false;
                        break;
                    }
                }
                if (allSatisfied) break;
            }

            if (!allSatisfied && relevantStorages != null) {
                for (IStorage storage : storages) {
                    if (relevantStorages.contains(storage)) continue;
                    List<ItemRequest> subRequests = new ArrayList<>();
                    int[] indices = new int[requests.length];
                    int subCount = 0;
                    for (int i = 0; i < requests.length; i++) {
                        if (remaining[i] > 0) {
                            indices[subCount] = i;
                            subRequests.add(new ItemRequest(requests[i].getKey(), remaining[i]));
                            subCount++;
                        }
                    }
                    if (subRequests.isEmpty()) break;

                    ItemStorage result = storage.takeItem(subRequests.toArray(new ItemRequest[0]));
                    ItemHashMap<Long> resultStorage = result.getStorageUnsafe();

                    for (int j = 0; j < subCount; j++) {
                        int idx = indices[j];
                        Long takenAmount = resultStorage.getKey(requests[idx].getKey());
                        if (takenAmount != null && takenAmount > 0) {
                            found.addItem(requests[idx].getKey(), takenAmount);
                            remaining[idx] -= takenAmount;
                            takeCache.put(requests[idx].getKey(), storage);
                        }
                    }

                    allSatisfied = true;
                    for (long r : remaining) {
                        if (r > 0) {
                            allSatisfied = false;
                            break;
                        }
                    }
                    if (allSatisfied) break;
                }
            }
        }

        for (int i = 0; i < requests.length; i++) {
            if (remaining[i] > 0) {
                notIncluded.add(requests[i].getKey());
            } else {
                notIncluded.remove(requests[i].getKey());
            }
        }

        ItemHashMap<Long> foundStorage = found.getStorageUnsafe();
        for (ItemKey key : foundStorage.sourceKeySet()) {
            Long takenAmount = foundStorage.getKey(key);
            if (takenAmount != null && takenAmount > 0) {
                adjustCache(key, -takenAmount);
                takeEpoch.incrementAndGet(); // 有空間被騰出, 所有「放不下」的負快取作廢
            }
        }

        return found;
    }

    public void invalidateStorageCache() {
        changeVersion++;
        rejectedAt.clear();
    }

    private final Object cacheLock = new Object();

    private void adjustCache(@Nonnull ItemKey key, long delta) {
        synchronized (cacheLock) {
            ItemHashMap<Long> cached = cachedStorage;
            if (cached == null || cached instanceof CreativeItemMap) return;
            Long current = cached.getKey(key);
            long newValue = (current != null ? current : 0L) + delta;
            if (newValue <= 0) {
                cached.removeKey(key);
            } else {
                cached.putKey(key, newValue);
            }
        }
    }

    public void clearNotIncluded() {
        notIncluded.clear();
    }

    public void clearTakeAndPushCache() {
        takeCache.clear();
        pushCache.clear();
        pushOrderCache.clear();
        rejectedAt.clear();
    }

    @Override
    public @Nonnull ItemHashMap<Long> getStorageUnsafe() {
        long currentVersion = changeVersion;
        ItemHashMap<Long> cached = cachedStorage;
        if (cached != null && cachedVersion == currentVersion) {
            long now = System.currentTimeMillis();
            if ((now - lastCacheTime) < STORAGE_CACHE_INTERVAL) {
                return cached;
            }
        }

        long rebuildStart = System.nanoTime();
        PerfStats.STORAGE_SUMMARY_REBUILD.increment();
        ItemHashMap<Long> result = new ItemHashMap<>();
        Map<ItemKey, List<IStorage>> newIndex = new HashMap<>();

        for (IStorage storage : storages) {
            ItemHashMap<Long> tmp = storage.getStorageUnsafe();
            if (tmp instanceof CreativeItemMap) {
                itemToStorageIndex = null;
                return tmp;
            }
            for (ItemKey itemKey : tmp.sourceKeySet()) {
                Long currentValue = tmp.getKey(itemKey);
                if (currentValue == null) {
                    continue;
                }

                newIndex.computeIfAbsent(itemKey, k -> new ArrayList<>()).add(storage);

                Long existingValue = result.getKey(itemKey);
                if (existingValue != null) {
                    result.putKey(itemKey, existingValue + currentValue);
                } else {
                    result.putKey(itemKey, currentValue);
                }
            }
        }

        itemToStorageIndex = newIndex;
        cachedStorage = result;
        lastCacheTime = System.currentTimeMillis();
        cachedVersion = currentVersion;
        PerfStats.STORAGE_SUMMARY_NANOS.add(System.nanoTime() - rebuildStart);
        return result;
    }

    /**
     * 只用來「決定要請求多少」的近似存量 (鏈式匯出用)。
     *
     * <p>全量彙總要遍歷網路內所有存儲, 是鏈式匯出最貴的一步; 但匯出只需要知道「大概有沒有、有多少」,
     * 真正取出多少一律由 {@link #takeItem} 依各存儲即時狀態決定 (可部分成功), 所以這裡容許較舊的快照:
     * 經由本集合的存取都會用 adjustCache 即時修正它, 只有不經過 SlimeAE 的外部改動會晚最多
     * {@code maxAgeMillis} 才反映 (例如外部塞進網路的物品晚幾秒才開始被匯出)。
     * 不會造成多取、少給或遺失: 快照多報 -> take 取得較少, 取到多少就送多少; 快照少報 -> 這次少匯出。
     */
    /** 發現近似存量與實際不符時呼叫: 下一次 {@link #getStorageHint} 會重新彙總。 */
    public void markStorageHintStale() {
        lastCacheTime = 0;
    }

    public @Nonnull ItemHashMap<Long> getStorageHint(long maxAgeMillis) {
        ItemHashMap<Long> cached = cachedStorage;
        if (cached != null && System.currentTimeMillis() - lastCacheTime < maxAgeMillis) {
            PerfStats.STORAGE_SUMMARY_HINT_HIT.increment();
            return cached;
        }
        return getStorageUnsafe();
    }

    @Override
    public int getTier(@Nonnull ItemKey itemStack) {
        int tier = Integer.MIN_VALUE;
        for (IStorage storage : storages) {
            tier = Math.max(tier, storage.getTier(itemStack));
        }

        return tier;
    }
}
