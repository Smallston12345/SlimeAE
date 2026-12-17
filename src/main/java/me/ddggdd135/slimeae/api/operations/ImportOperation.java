package me.ddggdd135.slimeae.api.operations;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.libraries.paperlib.PaperLib;
import javax.annotation.Nonnull;
import me.ddggdd135.slimeae.api.abstracts.BusTickContext;
import me.ddggdd135.slimeae.api.interfaces.IMEObject;
import me.ddggdd135.slimeae.api.interfaces.IStorage;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.slimeae.api.items.ItemInfo;
import me.ddggdd135.slimeae.api.items.StorageCollection;
import me.ddggdd135.slimeae.utils.ItemKeyMatcher;
import me.ddggdd135.slimeae.utils.PerfStats;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.item_transport.ItemTransportFlow;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.Furnace;
import org.bukkit.inventory.FurnaceInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public final class ImportOperation {

    private ImportOperation() {}

    /**
     * 同一次匯入中「最近用過的 ItemKey」(P2)。機器輸出槽通常是少數幾種物品輪流出現
     * (例如 A、B、C、A、B、C…), 只記住上一個會幾乎每次都錯過, 因此記住最近 8 種。
     * 先用材質預篩, 再用與 ItemKey#equals 完全相同的規則比對, 自訂 NBT 不同的物品仍會被分開。
     * ItemKey 建好後不會再被修改, 共用是安全的。
     */
    static final class KeyCursor {
        private static final int SIZE = 8;
        private final ItemKey[] keys = new ItemKey[SIZE];
        private final Object[] handles = new Object[SIZE];
        private int next;

        @Nonnull
        ItemKey keyFor(@Nonnull ItemStack stack) {
            org.bukkit.Material type = stack.getType();
            for (int i = 0; i < SIZE; i++) {
                ItemKey k = keys[i];
                if (k == null) break;
                if (k.getItemStack().getType() == type && ItemKeyMatcher.matches(k, handles[i], stack)) {
                    PerfStats.KEY_REUSED.increment();
                    return k;
                }
            }
            PerfStats.KEY_CREATED.increment();
            ItemKey k = new ItemKey(stack);
            keys[next] = k;
            handles[next] = ItemKeyMatcher.handleOf(k);
            next = (next + 1) % SIZE;
            return k;
        }
    }

    private static int moveToNetwork(
            @Nonnull IStorage networkStorage, @Nonnull ItemStack sourceRef, int amount, @Nonnull KeyCursor cursor) {
        int toMove = Math.min(sourceRef.getAmount(), amount);
        if (toMove <= 0) {
            return 0;
        }

        if (networkStorage instanceof StorageCollection collection) {
            ItemKey key = cursor.keyFor(sourceRef);
            // 網路剛剛才整個拒收過這種物品 (存儲已滿), 短時間內不再每 tick 白試所有存儲。
            // 物品只是暫時留在來源機器中, 不會遺失。先判斷再複製, 滿倉時完全不配置物品。
            if (collection.isRecentlyRejected(key)) return 0;
            // 以 (key, 數量) 寫入, 不複製來源物品。來源物品的數量由呼叫端依回傳值扣除。
            ItemInfo info = new ItemInfo(key, toMove);
            collection.pushItem(info);
            long left = Math.max(0L, Math.min(info.getAmount(), toMove));
            return (int) (toMove - left);
        }

        ItemStack moving = sourceRef.asQuantity(toMove);
        networkStorage.pushItem(moving);
        return toMove - moving.getAmount();
    }

    public static void execute(
            @Nonnull BusTickContext context,
            @Nonnull Block target,
            boolean checkNetwork,
            boolean allowVanilla,
            boolean advanced) {
        execute(context, target, checkNetwork, allowVanilla, advanced, new KeyCursor());
    }

    /** @return 實際匯入網路的物品數量 */
    private static int execute(
            @Nonnull BusTickContext context,
            @Nonnull Block target,
            boolean checkNetwork,
            boolean allowVanilla,
            boolean advanced,
            @Nonnull KeyCursor cursor) {
        if (!context.isValid()) return 0;

        SlimefunBlockData slimefunBlockData = StorageCacheUtils.getBlock(target.getLocation());
        if (checkNetwork
                && slimefunBlockData != null
                && SlimefunItem.getById(slimefunBlockData.getSfId()) instanceof IMEObject) {
            return 0;
        }

        // 等同 StorageCacheUtils.getMenu(), 但重用上面已查到的方塊資料, 省一次位置字串查詢。
        // 資料尚未載入時仍走原本的方法 (它會觸發載入並回傳 null)。
        BlockMenu inv;
        if (slimefunBlockData == null) {
            inv = null;
        } else if (slimefunBlockData.isDataLoaded()) {
            inv = slimefunBlockData.getBlockMenu();
        } else {
            inv = StorageCacheUtils.getMenu(target.getLocation());
        }
        if (inv != null) {
            return executeFromBlockMenu(context, inv, advanced, cursor);
        } else if (allowVanilla && PaperLib.getBlockState(target, false).getState() instanceof Container container) {
            return executeFromVanillaContainer(context, container, advanced, cursor);
        }
        return 0;
    }

    private static int executeFromBlockMenu(
            @Nonnull BusTickContext context, @Nonnull BlockMenu inv, boolean advanced, @Nonnull KeyCursor cursor) {
        IStorage networkStorage = context.getNetworkStorage();
        int tickMultiplier = context.getTickMultiplier();

        int[] outputSlots;
        try {
            outputSlots = inv.getPreset().getSlotsAccessedByItemTransport(inv, ItemTransportFlow.WITHDRAW, null);
        } catch (IllegalArgumentException e) {
            outputSlots = inv.getPreset().getSlotsAccessedByItemTransport(ItemTransportFlow.WITHDRAW);
        }
        if (outputSlots == null || outputSlots.length == 0) return 0;

        if (advanced) {
            int budget = 0;
            for (int slot : outputSlots) {
                ItemStack item = inv.getItemInSlot(slot);
                if (item != null && !item.getType().isAir()) {
                    budget = item.getMaxStackSize() * tickMultiplier;
                    break;
                }
            }
            if (budget <= 0) return 0;

            int totalMoved = 0;
            for (int slot : outputSlots) {
                if (totalMoved >= budget) break;
                ItemStack sourceRef = inv.getItemInSlot(slot);
                if (sourceRef == null || sourceRef.getType().isAir()) continue;

                int sourceAmount = sourceRef.getAmount();
                int toImport = Math.min(sourceAmount, budget - totalMoved);
                int moved = moveToNetwork(networkStorage, sourceRef, toImport, cursor);
                if (moved > 0) {
                    int remaining = sourceAmount - moved;
                    if (remaining > 0) {
                        sourceRef.setAmount(remaining);
                    } else {
                        inv.replaceExistingItem(slot, null);
                    }
                }
                totalMoved += moved;
                if (moved < toImport) break;
            }
            return totalMoved;
        } else {
            for (int slot : outputSlots) {
                ItemStack sourceRef = inv.getItemInSlot(slot);
                if (sourceRef == null || sourceRef.getType().isAir()) continue;

                int sourceAmount = sourceRef.getAmount();
                int moved = moveToNetwork(networkStorage, sourceRef, tickMultiplier, cursor);
                if (moved > 0) {
                    int remaining = sourceAmount - moved;
                    if (remaining > 0) {
                        sourceRef.setAmount(remaining);
                    } else {
                        inv.replaceExistingItem(slot, null);
                    }
                }
                return moved;
            }
            return 0;
        }
    }

    private static int executeFromVanillaContainer(
            @Nonnull BusTickContext context, @Nonnull Container container, boolean advanced, @Nonnull KeyCursor cursor) {
        IStorage networkStorage = context.getNetworkStorage();
        int tickMultiplier = context.getTickMultiplier();

        if (container instanceof Furnace furnace) {
            FurnaceInventory fi = furnace.getInventory();
            ItemStack result = fi.getResult();
            if (result == null || result.getType().isAir()) return 0;
            int resultAmount = result.getAmount();
            int maxImport = advanced ? result.getMaxStackSize() * tickMultiplier : tickMultiplier;
            int moved = moveToNetwork(networkStorage, result, maxImport, cursor);
            if (moved > 0) {
                int remaining = resultAmount - moved;
                if (remaining > 0) {
                    result.setAmount(remaining);
                } else {
                    fi.setResult(null);
                }
            }
            return moved;
        }

        Inventory inventory = container.getInventory();
        int size = inventory.getSize();
        if (size == 0) return 0;

        if (advanced) {
            int budget = 0;
            for (int i = 0; i < size; i++) {
                ItemStack item = inventory.getItem(i);
                if (item != null && !item.getType().isAir()) {
                    budget = item.getMaxStackSize() * tickMultiplier;
                    break;
                }
            }
            if (budget <= 0) return 0;

            int totalMoved = 0;
            for (int i = 0; i < size; i++) {
                if (totalMoved >= budget) break;
                ItemStack sourceRef = inventory.getItem(i);
                if (sourceRef == null || sourceRef.getType().isAir()) continue;

                int sourceAmount = sourceRef.getAmount();
                int toImport = Math.min(sourceAmount, budget - totalMoved);
                int moved = moveToNetwork(networkStorage, sourceRef, toImport, cursor);
                if (moved > 0) {
                    int remaining = sourceAmount - moved;
                    if (remaining > 0) {
                        sourceRef.setAmount(remaining);
                    } else {
                        inventory.setItem(i, null);
                    }
                }
                totalMoved += moved;
                if (moved < toImport) break;
            }
            return totalMoved;
        } else {
            for (int i = 0; i < size; i++) {
                ItemStack sourceRef = inventory.getItem(i);
                if (sourceRef == null || sourceRef.getType().isAir()) continue;

                int sourceAmount = sourceRef.getAmount();
                int moved = moveToNetwork(networkStorage, sourceRef, tickMultiplier, cursor);
                if (moved > 0) {
                    int remaining = sourceAmount - moved;
                    if (remaining > 0) {
                        sourceRef.setAmount(remaining);
                    } else {
                        inventory.setItem(i, null);
                    }
                }
                return moved;
            }
            return 0;
        }
    }

    public static void executeSingleDirection(
            @Nonnull BusTickContext context, boolean checkNetwork, boolean allowVanilla) {
        if (context.getDirection() == BlockFace.SELF) return;
        Block target = context.getBlock().getRelative(context.getDirection());
        execute(context, target, checkNetwork, allowVanilla, false);
    }

    public static void executeMultiDirection(
            @Nonnull BusTickContext context, boolean checkNetwork, boolean allowVanilla) {
        if (context.getDirections() == null || context.getDirections().isEmpty()) return;
        for (BlockFace face : context.getDirections()) {
            if (face == BlockFace.SELF) continue;
            Block target = context.getBlock().getRelative(face);
            execute(context, target, checkNetwork, allowVanilla, true);
        }
    }

    public static void executeChained(@Nonnull BusTickContext context, boolean checkNetwork, boolean allowVanilla) {
        if (context.getDirection() == BlockFace.SELF) return;
        if (!context.isValid()) return;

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

        // 鏈上的機器通常產出同一種物品, 整條鏈共用同一個 KeyCursor 以重用 ItemKey
        KeyCursor cursor = new KeyCursor();
        long moved = 0;
        if (allowVanilla == false && org.bukkit.Bukkit.isPrimaryThread()) {
            // 目標快取 (與鏈式匯出相同的驗證規則): 省下每台機器每次兩次的方塊資料查詢
            ChainedExportPlan plan = ChainedExportPlan.acquireTargets(
                    context.getLocation(), world, origin.getX(), origin.getY(), origin.getZ(), dir, chainDist);
            for (int t = 0; t < plan.menuCount; t++) {
                if (checkNetwork && plan.meTarget[t]) continue;
                moved += executeFromBlockMenu(context, plan.menus[t], true, cursor);
            }
            if (moved > 0) PerfStats.CHAINED_IMPORTED.add(moved);
            return;
        }
        for (int i = 0; i < chainDist; i++) {
            Block target = world.getBlockAt(bx + dx * i, by + dy * i, bz + dz * i);
            moved += execute(context, target, checkNetwork, allowVanilla, true, cursor);
        }
        if (moved > 0) PerfStats.CHAINED_IMPORTED.add(moved);
    }
}
