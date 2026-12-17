package me.ddggdd135.slimeae.api.operations;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.libraries.dough.collections.Pair;
import io.github.thebusybiscuit.slimefun4.libraries.paperlib.PaperLib;
import java.util.List;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.guguslimefunlib.api.ItemHashMap;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.slimeae.api.abstracts.BusTickContext;
import me.ddggdd135.slimeae.api.interfaces.ISettingSlotHolder;
import me.ddggdd135.slimeae.api.interfaces.IStorage;
import me.ddggdd135.slimeae.api.items.ItemInfo;
import me.ddggdd135.slimeae.api.items.ItemRequest;
import me.ddggdd135.slimeae.api.items.ItemStorage;
import me.ddggdd135.slimeae.utils.ItemKeyMatcher;
import me.ddggdd135.slimeae.utils.PerfStats;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public final class ExportOperation {

    private ExportOperation() {}

    /**
     * 計算目標槽位還能容納多少個 template。累計到 limit 就提早返回, 因此回傳值恆 <= limit,
     * 呼叫端加總時不會溢位。
     *
     * <p>用於在 takeItem 之前先確認目標真的有空間。目標塞滿時可以完全跳過
     * 「抽出 -> 塞不進 -> 整批退回網路」這個昂貴的往返。
     *
     * <p><b>相等規則必須與 {@link #pushToSlotsDirect} 完全一致</b>, 否則預查會與實際插入
     * 產生分歧: 高估會退回網路(只是變慢), 低估則會讓匯流排少輸出(功能異常)。因此這裡
     * 沿用同樣的 ItemKey 相等判斷, 只是先用 Material 做一次幾乎免費的預篩, 以避免對明顯
     * 不同的物品建立 ItemKey。槽位集合也直接沿用插入時使用的同一個 inputSlots。
     */
    private static long countSpaceInSlots(
            BlockMenu targetInv, ItemKey key, ItemStack template, long limit, int[] inputSlots) {
        if (limit <= 0 || inputSlots == null) return 0;
        Object keyHandle = ItemKeyMatcher.handleOf(key);
        int maxStack = template.getMaxStackSize();
        Material type = template.getType();
        long space = 0;
        for (int slot : inputSlots) {
            ItemStack existing = targetInv.getItemInSlot(slot);
            if (existing == null || existing.getType().isAir()) {
                space += maxStack;
            } else if (existing.getAmount() < maxStack
                    && existing.getType() == type
                    && ItemKeyMatcher.matches(key, keyHandle, existing)) {
                space += maxStack - existing.getAmount();
            }
            if (space >= limit) return limit;
        }
        return space;
    }

    /** {@link #countSpaceInSlots} 的原版容器版本, 相等規則與 {@link #pushToInventoryDirect} 一致。 */
    private static long countSpaceInInventory(
            Inventory inventory, ItemKey key, ItemStack template, long limit, int[] inputSlots) {
        if (limit <= 0 || inputSlots == null) return 0;
        Object keyHandle = ItemKeyMatcher.handleOf(key);
        int maxStack = template.getMaxStackSize();
        Material type = template.getType();
        long space = 0;
        for (int slot : inputSlots) {
            ItemStack existing = inventory.getItem(slot);
            if (existing == null || existing.getType().isAir()) {
                space += maxStack;
            } else if (existing.getAmount() < maxStack
                    && existing.getType() == type
                    && ItemKeyMatcher.matches(key, keyHandle, existing)) {
                space += maxStack - existing.getAmount();
            }
            if (space >= limit) return limit;
        }
        return space;
    }

    private static long pushToSlotsDirect(
            BlockMenu targetInv, ItemKey key, ItemStack template, long amount, int[] inputSlots) {
        Object keyHandle = ItemKeyMatcher.handleOf(key);
        int maxStack = template.getMaxStackSize();
        long remaining = amount;

        for (int slot : inputSlots) {
            if (remaining <= 0) break;
            ItemStack existing = targetInv.getItemInSlot(slot);
            if (existing == null || existing.getType().isAir()) {
                int toPlace = (int) Math.min(remaining, maxStack);
                targetInv.replaceExistingItem(slot, template.asQuantity(toPlace));
                remaining -= toPlace;
            } else if (existing.getType() == template.getType()
                    && ItemKeyMatcher.matches(key, keyHandle, existing)) {
                int spaceInSlot = maxStack - existing.getAmount();
                if (spaceInSlot > 0) {
                    int toAdd = (int) Math.min(remaining, spaceInSlot);
                    existing.setAmount(existing.getAmount() + toAdd);
                    remaining -= toAdd;
                }
            }
        }
        return remaining;
    }

    private static long pushToInventoryDirect(
            Inventory inventory, ItemKey key, ItemStack template, long amount, int[] inputSlots) {
        Object keyHandle = ItemKeyMatcher.handleOf(key);
        int maxStack = template.getMaxStackSize();
        long remaining = amount;

        for (int slot : inputSlots) {
            if (remaining <= 0) break;
            ItemStack existing = inventory.getItem(slot);
            if (existing == null || existing.getType().isAir()) {
                int toPlace = (int) Math.min(remaining, maxStack);
                inventory.setItem(slot, template.asQuantity(toPlace));
                remaining -= toPlace;
            } else if (existing.getType() == template.getType()
                    && ItemKeyMatcher.matches(key, keyHandle, existing)) {
                int spaceInSlot = maxStack - existing.getAmount();
                if (spaceInSlot > 0) {
                    int toAdd = (int) Math.min(remaining, spaceInSlot);
                    existing.setAmount(existing.getAmount() + toAdd);
                    remaining -= toAdd;
                }
            }
        }
        return remaining;
    }

    public static void executeToBlockMenu(
            @Nonnull BusTickContext context,
            @Nonnull Block busBlock,
            @Nonnull ISettingSlotHolder settingHolder,
            @Nonnull Block target) {
        if (!context.isValid()) return;
        BlockMenu targetInv = StorageCacheUtils.getMenu(target.getLocation());
        if (targetInv == null) return;

        IStorage networkStorage = context.getNetworkStorage();
        List<Pair<ItemKey, Integer>> settings = ensureSettingsCache(busBlock, settingHolder);
        if (settings == null) return;

        int tickMultiplier = context.getTickMultiplier();
        ItemHashMap<Long> storageSnapshot = networkStorage.getStorageUnsafe();

        int slotCount = settingHolder.getSettingSlots().length;
        int uniqueCount = 0;
        ItemKey[] uniqueKeys = new ItemKey[slotCount];
        long[] mergedAmounts = new long[slotCount];

        for (int i = 0; i < slotCount; i++) {
            Pair<ItemKey, Integer> setting = settings.get(i);
            if (setting == null) continue;
            ItemKey settingKey = setting.getFirstValue();
            ItemStack itemStack = settingKey.getItemStack();
            if (itemStack == null || itemStack.getType().isAir()) continue;

            int found = -1;
            for (int j = 0; j < uniqueCount; j++) {
                if (uniqueKeys[j].equals(settingKey)) {
                    found = j;
                    break;
                }
            }
            if (found >= 0) {
                mergedAmounts[found] += (long) setting.getSecondValue() * tickMultiplier;
            } else {
                uniqueKeys[uniqueCount] = settingKey;
                mergedAmounts[uniqueCount] = (long) setting.getSecondValue() * tickMultiplier;
                uniqueCount++;
            }
        }
        if (uniqueCount == 0) return;

        int reqCount = 0;
        int[] reqIndices = new int[uniqueCount];
        ItemRequest[] batchReqs = new ItemRequest[uniqueCount];
        int[][] slotArrays = new int[uniqueCount][];

        for (int i = 0; i < uniqueCount; i++) {
            Long available = storageSnapshot.getKey(uniqueKeys[i]);
            if (available == null || available <= 0) continue;
            int[] inputSlots;
            try {
                inputSlots = targetInv
                        .getPreset()
                        .getSlotsAccessedByItemTransport(
                                targetInv, ItemTransportFlow.INSERT, uniqueKeys[i].getItemStack());
            } catch (IllegalArgumentException e) {
                continue;
            }
            if (inputSlots == null || inputSlots.length == 0) continue;

            long actualAmount = Math.min(mergedAmounts[i], available);
            if (actualAmount <= 0) continue;

            // 先確認目標真的有空間, 否則抽出來只會原封不動退回網路
            ItemStack template = uniqueKeys[i].getItemStack();
            actualAmount = Math.min(
                    actualAmount, countSpaceInSlots(targetInv, uniqueKeys[i], template, actualAmount, inputSlots));
            if (actualAmount <= 0) continue;

            slotArrays[i] = inputSlots;
            reqIndices[reqCount] = i;
            batchReqs[reqCount] = new ItemRequest(uniqueKeys[i], actualAmount);
            reqCount++;
        }
        if (reqCount == 0) return;

        ItemRequest[] finalReqs =
                reqCount == batchReqs.length ? batchReqs : java.util.Arrays.copyOf(batchReqs, reqCount);
        ItemStorage taken = networkStorage.takeItem(finalReqs);
        ItemHashMap<Long> takenMap = taken.getStorageUnsafe();

        for (int r = 0; r < reqCount; r++) {
            int idx = reqIndices[r];
            Long takenAmount = takenMap.getKey(uniqueKeys[idx]);
            if (takenAmount == null || takenAmount <= 0) continue;
            long remainder = pushToSlotsDirect(
                    targetInv, uniqueKeys[idx], uniqueKeys[idx].getItemStack(), takenAmount, slotArrays[idx]);
            if (remainder > 0) {
                networkStorage.pushItem(new ItemInfo(uniqueKeys[idx], remainder));
            }
        }
    }

    public static void executeToVanillaContainer(
            @Nonnull BusTickContext context,
            @Nonnull Block busBlock,
            @Nonnull ISettingSlotHolder settingHolder,
            @Nonnull Block target) {
        if (!context.isValid()) return;
        if (!(PaperLib.getBlockState(target, false).getState() instanceof Container container)) return;

        IStorage networkStorage = context.getNetworkStorage();
        List<Pair<ItemKey, Integer>> settings = ensureSettingsCache(busBlock, settingHolder);
        if (settings == null) return;

        Inventory inventory = container.getInventory();
        int invSize = inventory.getSize();
        int[] inputSlots = new int[invSize];
        for (int s = 0; s < invSize; s++) inputSlots[s] = s;

        int tickMultiplier = context.getTickMultiplier();
        ItemHashMap<Long> storageSnapshot = networkStorage.getStorageUnsafe();

        int slotCount = settingHolder.getSettingSlots().length;
        int uniqueCount = 0;
        ItemKey[] uniqueKeys = new ItemKey[slotCount];
        long[] mergedAmounts = new long[slotCount];

        for (int i = 0; i < slotCount; i++) {
            Pair<ItemKey, Integer> setting = settings.get(i);
            if (setting == null) continue;
            ItemKey settingKey = setting.getFirstValue();
            ItemStack itemStack = settingKey.getItemStack();
            if (itemStack == null || itemStack.getType().isAir()) continue;

            int found = -1;
            for (int j = 0; j < uniqueCount; j++) {
                if (uniqueKeys[j].equals(settingKey)) {
                    found = j;
                    break;
                }
            }
            if (found >= 0) {
                mergedAmounts[found] += (long) setting.getSecondValue() * tickMultiplier;
            } else {
                uniqueKeys[uniqueCount] = settingKey;
                mergedAmounts[uniqueCount] = (long) setting.getSecondValue() * tickMultiplier;
                uniqueCount++;
            }
        }
        if (uniqueCount == 0) return;

        int reqCount = 0;
        int[] reqIndices = new int[uniqueCount];
        ItemRequest[] batchReqs = new ItemRequest[uniqueCount];

        for (int i = 0; i < uniqueCount; i++) {
            Long available = storageSnapshot.getKey(uniqueKeys[i]);
            if (available == null || available <= 0) continue;
            long actualAmount = Math.min(mergedAmounts[i], available);
            if (actualAmount <= 0) continue;

            // 先確認目標真的有空間, 否則抽出來只會原封不動退回網路
            ItemStack template = uniqueKeys[i].getItemStack();
            actualAmount = Math.min(
                    actualAmount, countSpaceInInventory(inventory, uniqueKeys[i], template, actualAmount, inputSlots));
            if (actualAmount <= 0) continue;

            reqIndices[reqCount] = i;
            batchReqs[reqCount] = new ItemRequest(uniqueKeys[i], actualAmount);
            reqCount++;
        }
        if (reqCount == 0) return;

        ItemRequest[] finalReqs =
                reqCount == batchReqs.length ? batchReqs : java.util.Arrays.copyOf(batchReqs, reqCount);
        ItemStorage taken = networkStorage.takeItem(finalReqs);
        ItemHashMap<Long> takenMap = taken.getStorageUnsafe();

        for (int r = 0; r < reqCount; r++) {
            int idx = reqIndices[r];
            Long takenAmount = takenMap.getKey(uniqueKeys[idx]);
            if (takenAmount == null || takenAmount <= 0) continue;
            long remainder = pushToInventoryDirect(
                    inventory, uniqueKeys[idx], uniqueKeys[idx].getItemStack(), takenAmount, inputSlots);
            if (remainder > 0) {
                networkStorage.pushItem(new ItemInfo(uniqueKeys[idx], remainder));
            }
        }
    }

    public static void executeSingleDirection(
            @Nonnull BusTickContext context,
            @Nonnull Block busBlock,
            @Nonnull ISettingSlotHolder settingHolder,
            boolean allowVanilla) {
        if (context.getDirection() == BlockFace.SELF) return;
        Block target = context.getBlock().getRelative(context.getDirection());

        if (allowVanilla) {
            BlockMenu targetMenu = StorageCacheUtils.getMenu(target.getLocation());
            if (targetMenu != null) {
                executeToBlockMenu(context, busBlock, settingHolder, target);
            } else {
                executeToVanillaContainer(context, busBlock, settingHolder, target);
            }
        } else {
            executeToBlockMenu(context, busBlock, settingHolder, target);
        }
    }

    public static void executeMultiDirection(
            @Nonnull BusTickContext context,
            @Nonnull Block busBlock,
            @Nonnull ISettingSlotHolder settingHolder,
            boolean allowVanilla) {
        if (context.getDirections() == null || context.getDirections().isEmpty()) return;
        for (BlockFace face : context.getDirections()) {
            if (face == BlockFace.SELF) continue;
            Block target = context.getBlock().getRelative(face);
            if (allowVanilla) {
                BlockMenu targetMenu = StorageCacheUtils.getMenu(target.getLocation());
                if (targetMenu != null) {
                    executeToBlockMenu(context, busBlock, settingHolder, target);
                } else {
                    executeToVanillaContainer(context, busBlock, settingHolder, target);
                }
            } else {
                executeToBlockMenu(context, busBlock, settingHolder, target);
            }
        }
    }

    /** 鏈式匯出用的存量彙總最長沿用時間 (只影響「要請求多少」, 不影響實際取出與物品正確性) */
    private static final long CHAINED_SNAPSHOT_MAX_AGE_MS = 3000;

    public static void executeChained(
            @Nonnull BusTickContext context, @Nonnull Block busBlock, @Nonnull ISettingSlotHolder settingHolder) {
        if (context.getDirection() == BlockFace.SELF) return;
        if (!context.isValid()) return;

        List<Pair<ItemKey, Integer>> settings = ensureSettingsCache(busBlock, settingHolder);
        if (settings == null) return;

        IStorage networkStorage = context.getNetworkStorage();
        int tickMultiplier = context.getTickMultiplier();
        Block origin = context.getBlock();

        // P3: 目標機器 / 合併後的過濾設定 / 暫存陣列 皆由 ChainedExportPlan 快取並在使用前重新驗證
        ChainedExportPlan plan = ChainedExportPlan.acquire(
                context.getLocation(),
                origin.getWorld(),
                origin.getX(),
                origin.getY(),
                origin.getZ(),
                context.getDirection(),
                context.getChainDistance(),
                settings,
                settingHolder.getSettingSlots().length);
        int uniqueCount = plan.uniqueCount;
        if (uniqueCount == 0 || plan.menuCount == 0) return;
        ItemKey[] uniqueKeys = plan.uniqueKeys;

        long[] baseAmounts = new long[uniqueCount];
        for (int j = 0; j < uniqueCount; j++) baseAmounts[j] = plan.unitAmounts[j] * tickMultiplier;

        try {
            // 可插入槽位每次都重新詢問 (可能依機器狀態而變), 只重用陣列
            int validCount = 0;
            int[] validIdx = new int[plan.menuCount];
            for (int t = 0; t < plan.menuCount; t++) {
                if (plan.querySlots(t)) validIdx[validCount++] = t;
            }
            if (validCount == 0) return;

            // 只用來決定「要請求多少」: 真正取出量由 takeItem 依即時狀態決定, 容許較舊的彙總 (見 getStorageHint)
            ItemHashMap<Long> storageSnapshot = networkStorage
                            instanceof me.ddggdd135.slimeae.api.items.StorageCollection collection
                    ? collection.getStorageHint(CHAINED_SNAPSHOT_MAX_AGE_MS)
                    : networkStorage.getStorageUnsafe();

            int reqCount = 0;
            int[] reqIndices = new int[uniqueCount];
            ItemRequest[] batchReqs = new ItemRequest[uniqueCount];

            for (int j = 0; j < uniqueCount; j++) {
                Long available = storageSnapshot.getKey(uniqueKeys[j]);
                if (available == null || available <= 0) continue;
                long actualAmount = Math.min(baseAmounts[j] * validCount, available);
                if (actualAmount <= 0) continue;

                // 先確認鏈上所有目標加起來真的有空間 (容量永遠即時檢查, 不快取)
                ItemStack template = uniqueKeys[j].getItemStack();
                long space = 0;
                for (int v = 0; v < validCount && space < actualAmount; v++) {
                    int t = validIdx[v];
                    space += countSpaceInSlots(
                            plan.menus[t], uniqueKeys[j], template, actualAmount - space, plan.slots[t][j]);
                }
                actualAmount = Math.min(actualAmount, space);
                if (actualAmount <= 0) continue;

                reqIndices[reqCount] = j;
                batchReqs[reqCount] = new ItemRequest(uniqueKeys[j], actualAmount);
                reqCount++;
            }
            if (reqCount == 0) return;

            ItemRequest[] finalReqs =
                    reqCount == batchReqs.length ? batchReqs : java.util.Arrays.copyOf(batchReqs, reqCount);
            ItemStorage taken = networkStorage.takeItem(finalReqs);
            ItemHashMap<Long> takenMap = taken.getStorageUnsafe();

            long[] remaining = new long[uniqueCount];
            long totalTaken = 0;
            boolean shortfall = false;
            for (int r = 0; r < reqCount; r++) {
                int idx = reqIndices[r];
                Long takenAmount = takenMap.getKey(uniqueKeys[idx]);
                long got = takenAmount == null ? 0 : takenAmount;
                if (got < finalReqs[r].getAmount()) shortfall = true;
                if (got > 0) {
                    remaining[idx] = got;
                    totalTaken += got;
                }
            }
            // 取得的比彙總說的少 -> 彙總已過期 (外部改動), 下次改用重新彙總的結果
            if (shortfall && networkStorage instanceof me.ddggdd135.slimeae.api.items.StorageCollection collection) {
                collection.markStorageHintStale();
            }

            for (int v = 0; v < validCount; v++) {
                int t = validIdx[v];
                BlockMenu targetInv = plan.menus[t];
                for (int j = 0; j < uniqueCount; j++) {
                    if (remaining[j] <= 0) continue;
                    int[] inputSlots = plan.slots[t][j];
                    if (inputSlots == null || inputSlots.length == 0) continue;
                    long toPush = Math.min(remaining[j], baseAmounts[j]);
                    long leftover = pushToSlotsDirect(
                            targetInv, uniqueKeys[j], uniqueKeys[j].getItemStack(), toPush, inputSlots);
                    remaining[j] -= (toPush - leftover);
                }
            }

            long returned = 0;
            for (int j = 0; j < uniqueCount; j++) {
                if (remaining[j] > 0) {
                    returned += remaining[j];
                    ItemInfo back = new ItemInfo(uniqueKeys[j], remaining[j]);
                    networkStorage.pushItem(back);
                    if (back.getAmount() > 0) keepInTempStorage(context, back);
                }
            }
            long exported = totalTaken - returned;
            if (exported > 0) PerfStats.CHAINED_EXPORTED.add(exported);
        } finally {
            plan.releaseSlots();
        }
    }

    /**
     * 退回網路時所有存儲都放不下 (例如取出後有別的東西搶先塞滿) —— 原本這些物品會直接消失。
     * 改放進網路的暫存區 (與 NetworkInfo#updateTempStorage 使用同一把鎖), 之後由網路 tick 自動再寫回存儲。
     */
    private static void keepInTempStorage(@Nonnull BusTickContext context, @Nonnull ItemInfo leftover) {
        me.ddggdd135.slimeae.core.NetworkInfo info = context.getNetworkInfo();
        if (info == null) return;
        synchronized (info) {
            info.getTempStorage().addItem(leftover.getItemKey(), leftover.getAmount(), true);
        }
        leftover.setAmount(0);
    }

    /** 總線被破壞時呼叫, 釋放該總線的快取 */
    public static void forgetChainedPlan(@Nonnull org.bukkit.Location busLocation) {
        ChainedExportPlan.forget(busLocation);
    }

    /** 任何 Slimefun 方塊放置 / 破壞時呼叫, 讓所有鏈式匯出的目標快取在下次使用時重新解析 */
    public static void onSlimefunBlockChanged() {
        ChainedExportPlan.bumpEpoch();
    }

    /** 某位置的 Slimefun 方塊放置 / 破壞: 只讓鏈線經過該區塊的鏈式計畫失效 */
    public static void onSlimefunBlockChanged(@Nonnull org.bukkit.Location location) {
        ChainedExportPlan.bumpEpoch(location);
    }

    @Nullable private static List<Pair<ItemKey, Integer>> ensureSettingsCache(
            @Nonnull Block busBlock, @Nonnull ISettingSlotHolder settingHolder) {
        if (!ISettingSlotHolder.cache.containsKey(busBlock.getLocation())) {
            SlimefunBlockData data = StorageCacheUtils.getBlock(busBlock.getLocation());
            if (data == null) return null;
            ISettingSlotHolder.updateCache(busBlock, settingHolder, data);
        }
        return ISettingSlotHolder.getCache(busBlock.getLocation());
    }
}
