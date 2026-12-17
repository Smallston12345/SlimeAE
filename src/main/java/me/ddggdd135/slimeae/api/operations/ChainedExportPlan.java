package me.ddggdd135.slimeae.api.operations;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.libraries.dough.collections.Pair;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.slimeae.utils.PerfStats;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import me.mrCookieSlime.Slimefun.api.inventory.DirtyChestMenu;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.inventory.ItemStack;

/**
 * 鏈式匯出總線的「目標與設定」快取 (P3)。
 *
 * <p>原本每次執行都要: 對鏈上每一格做 world.getBlockAt + StorageCacheUtils.getMenu
 * (內含位置字串組裝與雜湊查詢)、合併 9 格過濾設定、配置 [距離][物品種類][] 的槽位陣列。
 * 這些在大部分 tick 之間都不會變。
 *
 * <p><b>只快取「穩定」的部分, 且每次使用前都重新驗證:</b>
 * <ul>
 *   <li>方向、距離、世界、總線位置任一不同 -> 重新解析。</li>
 *   <li>過濾設定: 以 {@code ISettingSlotHolder} 快取清單的物件身分判斷; 設定一改, 清單就被換掉 -> 重新合併。</li>
 *   <li>目標方塊: 每個已快取的機器每次都檢查 (a) BlockMenu 未被鎖定 (Slimefun 移除/搬移方塊時會鎖定),
 *       (b) 方塊資料仍指向同一個 BlockMenu 且未標記移除, (c) 所在區塊仍載入。任一不符 -> 立刻完整重新解析。</li>
 *   <li>新放置的機器: 任何 Slimefun 方塊放置/破壞都會遞增全域版本 {@link #bumpEpoch()},
 *       另外每 {@link #REVALIDATE_TICKS} tick 無條件完整重新解析一次作為保險。</li>
 *   <li>解析時若鏈上有任何一格所在區塊未載入, 這次結果不快取 (下次照舊逐格查詢, 與原本行為一致)。</li>
 * </ul>
 *
 * <p><b>不快取</b>可插入槽位 ({@code getSlotsAccessedByItemTransport}): 它可能依機器當下狀態而變,
 * 每次執行都重新詢問; 只重用陣列容器, 並在機器的 preset 沒有依物品區分槽位時, 每台機器只問一次。
 *
 * <p>只在主執行緒使用快取; 其他執行緒一律走不快取的路徑。
 */
final class ChainedExportPlan {
    // 保險用的無條件重新解析間隔。每次使用前本來就會逐台驗證 (鎖定 / 移除 / 區塊), 且 Slimefun
    // 方塊放置與破壞會立即讓快取失效; 這裡只是為了涵蓋「不觸發事件的程式放置」。
    // 原本 20 tick 太短: 匯流排約每 10 tick 執行一次, 導致一半的執行都在重新解析。
    static final int REVALIDATE_TICKS = 100;
    private static final AtomicLong EPOCH = new AtomicLong();
    private static final Map<Location, ChainedExportPlan> PLANS = new ConcurrentHashMap<>();

    /** preset 是否覆寫了「依物品決定槽位」的方法; 沒覆寫就代表所有物品的槽位都相同。 */
    private static final ClassValue<Boolean> ITEM_DEPENDENT_SLOTS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                Method m = type.getMethod(
                        "getSlotsAccessedByItemTransport",
                        DirtyChestMenu.class,
                        ItemTransportFlow.class,
                        ItemStack.class);
                return m.getDeclaringClass() != BlockMenuPreset.class;
            } catch (Throwable t) {
                return true; // 不確定就當作會依物品而變 (逐一查詢, 與原本相同)
            }
        }
    };

    // ---- 目標 ----
    private World world;
    private int ox, oy, oz;
    private BlockFace dir;
    private int dist;
    private boolean cacheable;
    private int resolvedTick;
    private long resolvedEpoch;
    /** 最後一次被使用 / 驗證通過的 tick (清理久未使用的計畫, 以及 IE 同 tick 共用) */
    private int lastUsedTick;
    private int validatedTick = Integer.MIN_VALUE;

    // 解析結果 (依鏈上順序): 每一格是「已快取的機器」、「沒有機器」或「每次重新查詢」。
    // 「每次重新查詢」用在解析當下區塊未載入、或方塊資料狀態不一致的那幾格:
    // 只有那幾格維持原本逐格查詢的行為, 其餘已載入的部分照常快取 (原本整份計畫都不快取)。
    private static final byte CELL_NONE = 0;
    private static final byte CELL_CACHED = 1;
    private static final byte CELL_DYNAMIC = 2;
    private byte[] cellKind = new byte[0];
    private BlockMenu[] cellMenu = new BlockMenu[0];
    private SlimefunBlockData[] cellData = new SlimefunBlockData[0];
    private boolean[] cellME = new boolean[0];
    private int dynamicCount;
    /** 「每次重新查詢」那幾格所在的區塊; 一旦載入就完整重新解析, 讓它們也能被快取 */
    private int[] dynChunkX = new int[0];
    private int[] dynChunkZ = new int[0];
    private int dynChunkCount;
    /** 鏈線經過的區塊與解析當下的區塊版本 (局部失效) */
    private long[] spanChunks = new long[0];
    private long[] spanEpochs = new long[0];
    private int spanCount;

    // 本次使用的目標 (依鏈上順序, 由解析結果展開)
    int menuCount;
    BlockMenu[] menus = new BlockMenu[0];
    private SlimefunBlockData[] datas = new SlimefunBlockData[0];
    /** 該目標本身是否為 ME 方塊 (鏈式匯入會略過 ME 方塊) */
    boolean[] meTarget = new boolean[0];
    private int[] chunkX = new int[0];
    private int[] chunkZ = new int[0];

    // ---- 設定 ----
    private List<Pair<ItemKey, Integer>> settingsIdentity;
    int uniqueCount;
    ItemKey[] uniqueKeys = new ItemKey[0];
    /** 每種物品在 tickMultiplier = 1 時的單機數量 */
    long[] unitAmounts = new long[0];

    // ---- 每次執行重用的暫存 ----
    int[][][] slots = new int[0][][];

    // ---- 區塊局部版本 ----
    // 原本任何地方放置 / 破壞 Slimefun 方塊都讓「全服」所有鏈式計畫失效。
    // 改成只遞增該方塊所在區塊的版本; 計畫只在自己鏈線經過的區塊版本改變時才重新解析。
    private static final Map<Long, Long> CHUNK_EPOCHS = new ConcurrentHashMap<>();
    private static final AtomicLong CHUNK_SEQ = new AtomicLong();

    private static long chunkKey(@Nonnull World w, int cx, int cz) {
        long h = w.getUID().getLeastSignificantBits() * 0x9E3779B97F4A7C15L;
        return h ^ (((long) cx) << 32) ^ (cz & 0xFFFFFFFFL);
    }

    private static long chunkEpoch(long key) {
        Long v = CHUNK_EPOCHS.get(key);
        return v == null ? 0L : v;
    }

    /** 全部失效 (無法得知位置時使用) */
    static void bumpEpoch() {
        EPOCH.incrementAndGet();
    }

    /** 只讓鏈線經過此位置所在區塊的計畫失效 */
    static void bumpEpoch(@Nonnull Location location) {
        World w = location.getWorld();
        if (w == null) {
            bumpEpoch();
            return;
        }
        if (CHUNK_EPOCHS.size() > 100_000) {
            // 保險: 清空會讓記錄的版本對不上舊值 -> 一律視為失效, 所以同時遞增全域版本
            CHUNK_EPOCHS.clear();
            EPOCH.incrementAndGet();
        }
        CHUNK_EPOCHS.put(chunkKey(w, location.getBlockX() >> 4, location.getBlockZ() >> 4), CHUNK_SEQ.incrementAndGet());
    }

    static void forget(@Nonnull Location busLocation) {
        PLANS.remove(busLocation);
        IMPORT_PLANS.remove(busLocation);
    }

    private static final Map<Location, ChainedExportPlan> IMPORT_PLANS = new ConcurrentHashMap<>();
    private static final List<Pair<ItemKey, Integer>> NO_SETTINGS = java.util.Collections.emptyList();

    // 久未使用的計畫 (總線所在區塊卸載、總線被非正常移除) 會留住 BlockMenu / World 參照, 定期清掉
    private static final int SWEEP_INTERVAL_TICKS = 1200;
    private static final int UNUSED_TICKS = 6000;
    private static int lastSweepTick;

    private static void sweepIfDue(int tick) {
        if (tick - lastSweepTick < SWEEP_INTERVAL_TICKS && tick >= lastSweepTick) return;
        lastSweepTick = tick;
        PLANS.values().removeIf(pl -> tick - pl.lastUsedTick > UNUSED_TICKS || tick < pl.lastUsedTick);
        IMPORT_PLANS.values().removeIf(pl -> tick - pl.lastUsedTick > UNUSED_TICKS || tick < pl.lastUsedTick);
    }

    /**
     * 鏈式匯入用: 只快取「鏈上有哪些機器」(與匯出相同的驗證規則), 沒有過濾設定。
     * 必須在主執行緒呼叫。一體總線 (IE) 若同一個 tick 已經由匯出驗證過目標, 直接共用。
     */
    @Nonnull
    static ChainedExportPlan acquireTargets(
            @Nonnull Location busLocation,
            @Nonnull World world,
            int originX,
            int originY,
            int originZ,
            @Nonnull BlockFace dir,
            int dist) {
        int tick = Bukkit.getCurrentTick();
        ChainedExportPlan shared = PLANS.get(busLocation);
        if (shared != null
                && shared.validatedTick == tick
                && shared.sameGeometry(world, originX, originY, originZ, dir, dist)) {
            PerfStats.TARGET_CACHE_HIT.increment();
            return shared;
        }
        sweepIfDue(tick);
        ChainedExportPlan plan = IMPORT_PLANS.computeIfAbsent(busLocation, l -> new ChainedExportPlan());
        if (plan.settingsIdentity != NO_SETTINGS) plan.mergeSettings(NO_SETTINGS, 0);
        plan.lastUsedTick = tick;
        if (plan.isTargetCacheValid(world, originX, originY, originZ, dir, dist)) {
            PerfStats.TARGET_CACHE_HIT.increment();
            plan.materialize();
        } else {
            PerfStats.TARGET_CACHE_RESOLVE.increment();
            plan.resolveTargets(world, originX, originY, originZ, dir, dist);
        }
        return plan;
    }

    /**
     * 取得可用的計畫。回傳的物件在主執行緒上是該總線專屬的快取; 其他執行緒拿到的是一次性物件。
     */
    @Nonnull
    static ChainedExportPlan acquire(
            @Nonnull Location busLocation,
            @Nonnull World world,
            int originX,
            int originY,
            int originZ,
            @Nonnull BlockFace dir,
            int dist,
            @Nonnull List<Pair<ItemKey, Integer>> settings,
            int slotCount) {
        boolean main = Bukkit.isPrimaryThread();
        ChainedExportPlan plan = main ? PLANS.computeIfAbsent(busLocation, l -> new ChainedExportPlan()) : new ChainedExportPlan();

        if (plan.settingsIdentity != settings) plan.mergeSettings(settings, slotCount);

        if (main) {
            int tick = Bukkit.getCurrentTick();
            sweepIfDue(tick);
            plan.lastUsedTick = tick;
        }
        if (main && plan.isTargetCacheValid(world, originX, originY, originZ, dir, dist)) {
            PerfStats.TARGET_CACHE_HIT.increment();
            plan.materialize();
        } else {
            PerfStats.TARGET_CACHE_RESOLVE.increment();
            plan.resolveTargets(world, originX, originY, originZ, dir, dist);
            if (!main) plan.cacheable = false;
        }
        if (main && plan.cacheable) plan.validatedTick = Bukkit.getCurrentTick();
        plan.ensureSlotScratch();
        return plan;
    }

    private boolean sameGeometry(World w, int x, int y, int z, BlockFace d, int distance) {
        return world == w && ox == x && oy == y && oz == z && dir == d && dist == distance;
    }

    private void mergeSettings(@Nonnull List<Pair<ItemKey, Integer>> settings, int slotCount) {
        ItemKey[] keys = new ItemKey[slotCount];
        long[] amounts = new long[slotCount];
        int count = 0;
        int n = Math.min(slotCount, settings.size());
        for (int i = 0; i < n; i++) {
            Pair<ItemKey, Integer> setting = settings.get(i);
            if (setting == null) continue;
            ItemKey settingKey = setting.getFirstValue();
            ItemStack itemStack = settingKey.getItemStack();
            if (itemStack == null || itemStack.getType().isAir()) continue;

            int found = -1;
            for (int j = 0; j < count; j++) {
                if (keys[j].equals(settingKey)) {
                    found = j;
                    break;
                }
            }
            if (found >= 0) {
                amounts[found] += setting.getSecondValue();
            } else {
                keys[count] = settingKey;
                amounts[count] = setting.getSecondValue();
                count++;
            }
        }
        uniqueKeys = keys;
        unitAmounts = amounts;
        uniqueCount = count;
        settingsIdentity = settings;
        slots = new int[0][][]; // 物品種類數可能改變, 重新配置暫存
    }

    private boolean isTargetCacheValid(World w, int x, int y, int z, BlockFace d, int distance) {
        if (!cacheable) return false;
        if (!sameGeometry(w, x, y, z, d, distance)) return false;
        if (EPOCH.get() != resolvedEpoch) return false;
        int tick = Bukkit.getCurrentTick();
        if (tick - resolvedTick >= REVALIDATE_TICKS || tick < resolvedTick) return false;
        for (int i = 0; i < spanCount; i++) {
            if (chunkEpoch(spanChunks[i]) != spanEpochs[i]) return false;
        }
        for (int i = 0; i < dynChunkCount; i++) {
            if (w.isChunkLoaded(dynChunkX[i], dynChunkZ[i])) return false; // 載入了 -> 重新解析以便快取
        }

        for (int i = 0; i < distance; i++) {
            if (cellKind[i] != CELL_CACHED) continue;
            BlockMenu menu = cellMenu[i];
            SlimefunBlockData data = cellData[i];
            if (menu.locked()) return false;
            if (data.isPendingRemove() || !data.isDataLoaded() || data.getBlockMenu() != menu) return false;
        }
        return true;
    }

    private void ensureCapacity(int distance) {
        if (cellKind.length < distance) {
            cellKind = new byte[distance];
            cellMenu = new BlockMenu[distance];
            cellData = new SlimefunBlockData[distance];
            cellME = new boolean[distance];
            menus = new BlockMenu[distance];
            datas = new SlimefunBlockData[distance];
            meTarget = new boolean[distance];
            chunkX = new int[distance];
            chunkZ = new int[distance];
            dynChunkX = new int[distance];
            dynChunkZ = new int[distance];
            spanChunks = new long[distance];
            spanEpochs = new long[distance];
        }
    }

    private void resolveTargets(World w, int x, int y, int z, BlockFace d, int distance) {
        world = w;
        ox = x;
        oy = y;
        oz = z;
        dir = d;
        dist = distance;
        resolvedEpoch = EPOCH.get();
        resolvedTick = Bukkit.getCurrentTick();
        ensureCapacity(distance);

        int dx = d.getModX();
        int dy = d.getModY();
        int dz = d.getModZ();
        int bx = x + dx;
        int by = y + dy;
        int bz = z + dz;

        dynamicCount = 0;
        dynChunkCount = 0;
        spanCount = 0;
        for (int i = 0; i < distance; i++) {
            int tx = bx + dx * i;
            int ty = by + dy * i;
            int tz = bz + dz * i;
            int cx = tx >> 4;
            int cz = tz >> 4;
            long ck = chunkKey(w, cx, cz);
            if (spanCount == 0 || spanChunks[spanCount - 1] != ck) {
                spanChunks[spanCount] = ck;
                spanEpochs[spanCount] = chunkEpoch(ck);
                spanCount++;
            }
            cellMenu[i] = null;
            cellData[i] = null;
            cellME[i] = false;
            if (!w.isChunkLoaded(cx, cz)) {
                // 未載入: 這一格維持原本「每次查詢」的行為 (不主動載入區塊)
                cellKind[i] = CELL_DYNAMIC;
                dynamicCount++;
                if (dynChunkCount == 0 || dynChunkX[dynChunkCount - 1] != cx || dynChunkZ[dynChunkCount - 1] != cz) {
                    dynChunkX[dynChunkCount] = cx;
                    dynChunkZ[dynChunkCount] = cz;
                    dynChunkCount++;
                }
                continue;
            }
            Location loc = new Location(w, tx, ty, tz);
            // 與原本的 StorageCacheUtils.getMenu(loc) 完全相同的判斷
            BlockMenu menu = StorageCacheUtils.getMenu(loc);
            if (menu == null) {
                cellKind[i] = CELL_NONE;
                continue;
            }
            SlimefunBlockData data = StorageCacheUtils.getBlock(loc);
            if (data == null || data.getBlockMenu() != menu) {
                cellKind[i] = CELL_DYNAMIC; // 狀態不一致: 這一格每次重新查詢
                dynamicCount++;
                continue;
            }
            cellKind[i] = CELL_CACHED;
            cellMenu[i] = menu;
            cellData[i] = data;
            cellME[i] = io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem.getById(data.getSfId())
                    instanceof me.ddggdd135.slimeae.api.interfaces.IMEObject;
        }
        for (int i = distance; i < cellKind.length; i++) {
            cellKind[i] = CELL_NONE;
            cellMenu[i] = null; // 不要留住已移除機器的參照
            cellData[i] = null;
        }
        cacheable = true;
        materialize();
    }

    /** 依解析結果展開本次的目標清單; 「每次重新查詢」的格子在這裡查詢 (與原本逐格查詢相同)。 */
    private void materialize() {
        int count = 0;
        int dx = dir.getModX();
        int dy = dir.getModY();
        int dz = dir.getModZ();
        for (int i = 0; i < dist; i++) {
            byte kind = cellKind[i];
            if (kind == CELL_NONE) continue;
            int tx = ox + dx * (i + 1);
            int tz = oz + dz * (i + 1);
            if (kind == CELL_CACHED) {
                menus[count] = cellMenu[i];
                datas[count] = cellData[i];
                meTarget[count] = cellME[i];
            } else {
                Location loc = new Location(world, tx, oy + dy * (i + 1), tz);
                BlockMenu menu = StorageCacheUtils.getMenu(loc);
                if (menu == null) continue;
                SlimefunBlockData data = StorageCacheUtils.getBlock(loc);
                menus[count] = menu;
                datas[count] = data;
                meTarget[count] = data != null
                        && io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem.getById(data.getSfId())
                                instanceof me.ddggdd135.slimeae.api.interfaces.IMEObject;
            }
            chunkX[count] = tx >> 4;
            chunkZ[count] = tz >> 4;
            count++;
        }
        for (int i = count; i < menus.length; i++) {
            menus[i] = null;
            datas[i] = null;
        }
        menuCount = count;
    }

    private void ensureSlotScratch() {
        if (slots.length < menuCount || (menuCount > 0 && slots[0].length < uniqueCount)) {
            int rows = Math.max(menuCount, slots.length);
            int cols = Math.max(uniqueCount, 1);
            int[][][] n = new int[rows][][];
            for (int i = 0; i < rows; i++) n[i] = new int[cols][];
            slots = n;
        }
    }

    /**
     * 查詢 (並填入暫存) 第 t 台機器對每種物品的可插入槽位。每次執行都重新詢問 (不跨 tick 快取)。
     *
     * @return 是否至少有一種物品有可插入的槽位
     */
    boolean querySlots(int t) {
        BlockMenu menu = menus[t];
        int[][] row = slots[t];
        BlockMenuPreset preset = menu.getPreset();
        boolean hasAny = false;
        if (uniqueCount > 1 && !ITEM_DEPENDENT_SLOTS.get(preset.getClass())) {
            // preset 沒有依物品區分槽位: 結果與物品無關, 每台機器只問一次 (結果與逐一詢問完全相同)
            int[] shared;
            try {
                shared = preset.getSlotsAccessedByItemTransport(menu, ItemTransportFlow.INSERT, uniqueKeys[0].getItemStack());
            } catch (IllegalArgumentException e) {
                shared = null;
            }
            for (int j = 0; j < uniqueCount; j++) row[j] = shared;
            hasAny = shared != null && shared.length > 0;
        } else {
            for (int j = 0; j < uniqueCount; j++) {
                try {
                    row[j] = preset.getSlotsAccessedByItemTransport(
                            menu, ItemTransportFlow.INSERT, uniqueKeys[j].getItemStack());
                } catch (IllegalArgumentException e) {
                    row[j] = null;
                }
                if (row[j] != null && row[j].length > 0) hasAny = true;
            }
        }
        return hasAny;
    }

    /** 用完後清掉槽位陣列參照 (避免暫存留住大型陣列; 陣列本身屬於 preset, 很小) */
    void releaseSlots() {
        for (int t = 0; t < menuCount && t < slots.length; t++) {
            int[][] row = slots[t];
            for (int j = 0; j < row.length; j++) row[j] = null;
        }
    }

    @Nullable static ChainedExportPlan peek(@Nonnull Location busLocation) {
        return PLANS.get(busLocation);
    }
}
