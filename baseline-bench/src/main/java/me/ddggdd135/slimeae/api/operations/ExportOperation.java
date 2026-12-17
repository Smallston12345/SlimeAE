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
        int maxStack = template.getMaxStackSize();
        Material type = template.getType();
        long space = 0;
        for (int slot : inputSlots) {
            ItemStack existing = targetInv.getItemInSlot(slot);
            if (existing == null || existing.getType().isAir()) {
                space += maxStack;
            } else if (existing.getAmount() < maxStack
                    && existing.getType() == type
                    && key.equals(new ItemKey(existing))) {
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
        int maxStack = template.getMaxStackSize();
        Material type = template.getType();
        long space = 0;
        for (int slot : inputSlots) {
            ItemStack existing = inventory.getItem(slot);
            if (existing == null || existing.getType().isAir()) {
                space += maxStack;
            } else if (existing.getAmount() < maxStack
                    && existing.getType() == type
                    && key.equals(new ItemKey(existing))) {
                space += maxStack - existing.getAmount();
            }
            if (space >= limit) return limit;
        }
        return space;
    }

    private static long pushToSlotsDirect(
            BlockMenu targetInv, ItemKey key, ItemStack template, long amount, int[] inputSlots) {
        int maxStack = template.getMaxStackSize();
        long remaining = amount;

        for (int slot : inputSlots) {
            if (remaining <= 0) break;
            ItemStack existing = targetInv.getItemInSlot(slot);
            if (existing == null || existing.getType().isAir()) {
                int toPlace = (int) Math.min(remaining, maxStack);
                targetInv.replaceExistingItem(slot, template.asQuantity(toPlace));
                remaining -= toPlace;
            } else if (key.equals(new ItemKey(existing))) {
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
        int maxStack = template.getMaxStackSize();
        long remaining = amount;

        for (int slot : inputSlots) {
            if (remaining <= 0) break;
            ItemStack existing = inventory.getItem(slot);
            if (existing == null || existing.getType().isAir()) {
                int toPlace = (int) Math.min(remaining, maxStack);
                inventory.setItem(slot, template.asQuantity(toPlace));
                remaining -= toPlace;
            } else if (key.equals(new ItemKey(existing))) {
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

    public static void executeChained(
            @Nonnull BusTickContext context, @Nonnull Block busBlock, @Nonnull ISettingSlotHolder settingHolder) {
        if (context.getDirection() == BlockFace.SELF) return;
        if (!context.isValid()) return;

        List<Pair<ItemKey, Integer>> settings = ensureSettingsCache(busBlock, settingHolder);
        if (settings == null) return;

        IStorage networkStorage = context.getNetworkStorage();
        int tickMultiplier = context.getTickMultiplier();

        int slotCount = settingHolder.getSettingSlots().length;
        int uniqueCount = 0;
        ItemKey[] uniqueKeys = new ItemKey[slotCount];
        long[] baseAmounts = new long[slotCount];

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
                baseAmounts[found] += (long) setting.getSecondValue() * tickMultiplier;
            } else {
                uniqueKeys[uniqueCount] = settingKey;
                baseAmounts[uniqueCount] = (long) setting.getSecondValue() * tickMultiplier;
                uniqueCount++;
            }
        }
        if (uniqueCount == 0) return;

        BlockFace dir = context.getDirection();
        int dx = dir.getModX();
        int dy = dir.getModY();
        int dz = dir.getModZ();
        Block origin = context.getBlock();
        World world = origin.getWorld();
        int bx = origin.getX() + dx;
        int by = origin.getY() + dy;
        int bz = origin.getZ() + dz;
        int chainDist = context.getChainDistance();

        int validCount = 0;
        BlockMenu[] validMenus = new BlockMenu[chainDist];
        int[][][] validSlotArrays = new int[chainDist][uniqueCount][];

        for (int i = 0; i < chainDist; i++) {
            Block target = world.getBlockAt(bx + dx * i, by + dy * i, bz + dz * i);
            BlockMenu targetInv = StorageCacheUtils.getMenu(target.getLocation());
            if (targetInv == null) continue;

            int[][] slotsForTarget = new int[uniqueCount][];
            boolean hasAnySlot = false;
            for (int j = 0; j < uniqueCount; j++) {
                try {
                    slotsForTarget[j] = targetInv
                            .getPreset()
                            .getSlotsAccessedByItemTransport(
                                    targetInv, ItemTransportFlow.INSERT, uniqueKeys[j].getItemStack());
                } catch (IllegalArgumentException e) {
                    slotsForTarget[j] = null;
                }
                if (slotsForTarget[j] != null && slotsForTarget[j].length > 0) hasAnySlot = true;
            }
            if (!hasAnySlot) continue;

            validMenus[validCount] = targetInv;
            validSlotArrays[validCount] = slotsForTarget;
            validCount++;
        }
        if (validCount == 0) return;

        ItemHashMap<Long> storageSnapshot = networkStorage.getStorageUnsafe();
        long[] totalDemand = new long[uniqueCount];
        for (int j = 0; j < uniqueCount; j++) {
            totalDemand[j] = baseAmounts[j] * validCount;
        }

        int reqCount = 0;
        int[] reqIndices = new int[uniqueCount];
        ItemRequest[] batchReqs = new ItemRequest[uniqueCount];

        for (int j = 0; j < uniqueCount; j++) {
            Long available = storageSnapshot.getKey(uniqueKeys[j]);
            if (available == null || available <= 0) continue;
            long actualAmount = Math.min(totalDemand[j], available);
            if (actualAmount <= 0) continue;

            // 先確認鏈上所有目標加起來真的有空間
            ItemStack template = uniqueKeys[j].getItemStack();
            long space = 0;
            for (int t = 0; t < validCount && space < actualAmount; t++) {
                space += countSpaceInSlots(
                        validMenus[t], uniqueKeys[j], template, actualAmount - space, validSlotArrays[t][j]);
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
        for (int r = 0; r < reqCount; r++) {
            int idx = reqIndices[r];
            Long takenAmount = takenMap.getKey(uniqueKeys[idx]);
            if (takenAmount != null && takenAmount > 0) remaining[idx] = takenAmount;
        }

        for (int t = 0; t < validCount; t++) {
            BlockMenu targetInv = validMenus[t];
            for (int j = 0; j < uniqueCount; j++) {
                if (remaining[j] <= 0) continue;
                int[] inputSlots = validSlotArrays[t][j];
                if (inputSlots == null || inputSlots.length == 0) continue;
                long toPush = Math.min(remaining[j], baseAmounts[j]);
                long leftover =
                        pushToSlotsDirect(targetInv, uniqueKeys[j], uniqueKeys[j].getItemStack(), toPush, inputSlots);
                remaining[j] -= (toPush - leftover);
            }
        }

        // 量測用 (舊版基準): 實際匯出量 = 取出量 - 退回量
        long takenTotal = 0;
        for (int r = 0; r < reqCount; r++) {
            Long v = takenMap.getKey(uniqueKeys[reqIndices[r]]);
            if (v != null && v > 0) takenTotal += v;
        }
        long left = 0;
        for (long x : remaining) if (x > 0) left += x;
        if (takenTotal - left > 0) me.ddggdd135.slimeae.utils.PerfStats.CHAINED_EXPORTED.add(takenTotal - left);

        for (int j = 0; j < uniqueCount; j++) {
            if (remaining[j] > 0) {
                networkStorage.pushItem(new ItemInfo(uniqueKeys[j], remaining[j]));
            }
        }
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
