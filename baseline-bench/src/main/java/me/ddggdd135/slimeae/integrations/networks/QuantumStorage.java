package me.ddggdd135.slimeae.integrations.networks;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.sefiraat.networks.network.stackcaches.QuantumCache;
import io.github.sefiraat.networks.slimefun.network.NetworkQuantumStorage;
import io.github.sefiraat.networks.utils.StackUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import javax.annotation.Nonnull;
import me.ddggdd135.guguslimefunlib.api.ItemHashMap;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.guguslimefunlib.items.ItemStackCache;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.api.interfaces.IStorage;
import me.ddggdd135.slimeae.api.items.ItemInfo;
import me.ddggdd135.slimeae.api.items.ItemRequest;
import me.ddggdd135.slimeae.api.items.ItemStorage;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

public class QuantumStorage implements IStorage {
    private QuantumCache quantumCache;
    private BlockMenu blockMenu;
    private boolean isReadOnly;
    private final Location location;
    private final SlimefunBlockData originalBlockData;

    public QuantumStorage(@Nonnull Block block) {
        this(block, false);
    }

    public QuantumStorage(@Nonnull Block block, boolean isReadOnly) {
        if (!(SlimeAEPlugin.getNetworksIntegration().isLoaded()
                || SlimeAEPlugin.getNetworksExpansionIntegration().isLoaded()))
            throw new RuntimeException("Networks is not loaded");

        this.location = block.getLocation();
        SlimefunBlockData blockData = StorageCacheUtils.getBlock(block.getLocation());
        this.originalBlockData = blockData;
        if (blockData != null && SlimefunItem.getById(blockData.getSfId()) instanceof NetworkQuantumStorage) {
            blockMenu = blockData.getBlockMenu();
            quantumCache = NetworkQuantumStorage.getCaches().get(block.getLocation());
        }

        this.isReadOnly = isReadOnly;
    }

    // 同一 tick 內「這個方塊還在不在」的答案不會變, 但 getTier() 和 pushItem() 各會問一次,
    // 而一次 drainPendingSync 會 push 很多次。每問一次就跑一趟 StorageCacheUtils.getBlock()
    // (內含字串 key 組裝 + HashMap 查詢), 在 profiler 上是純浪費。這裡按 tick 記住答案。
    //
    // 快取一個 tick 不會讓判斷變得更不可靠: 原本的檢查本來就是盡力而為 —— 方塊可能在檢查
    // 通過後的下一奈秒被破壞。真正的保護是方塊被破壞時網路會重建 StorageCollection。
    private volatile int validCheckTick = Integer.MIN_VALUE;
    private volatile boolean validCheckResult;

    private boolean isBlockValid() {
        if (originalBlockData == null) return false;

        int tick = Bukkit.getCurrentTick();
        if (tick == validCheckTick) return validCheckResult;

        boolean valid = StorageCacheUtils.getBlock(location) == originalBlockData;
        // 先寫結果再寫 tick, 讓併發讀者看到新 tick 時保證也看得到對應的結果
        validCheckResult = valid;
        validCheckTick = tick;
        return valid;
    }

    @Override
    public void pushItem(@Nonnull ItemStackCache itemStackCache) {
        if (isReadOnly || quantumCache == null || !isBlockValid()) return;
        ItemStack itemStack = itemStackCache.getItemStack();

        if (quantumCache.getItemStack() == null) {
            return;
        }

        if (NetworkQuantumStorage.isBlacklisted(itemStack)) {
            return;
        }
        if (StackUtils.itemsMatch(quantumCache, itemStack)) {
            int leftover = quantumCache.increaseAmount(itemStack.getAmount());
            itemStack.setAmount(leftover);
        }
    }

    @Override
    public void pushItem(@Nonnull ItemInfo itemInfo) {
        if (isReadOnly || quantumCache == null || !isBlockValid()) return;

        ItemKey itemKey = itemInfo.getItemKey();
        ItemStack itemStack = itemKey.getItemStack();

        if (quantumCache.getItemStack() == null) {
            return;
        }

        if (NetworkQuantumStorage.isBlacklisted(itemStack)) {
            return;
        }
        if (StackUtils.itemsMatch(quantumCache, itemStack)) {
            long toDeposit = itemInfo.getAmount();
            long remaining = toDeposit;
            // increaseAmount 接受 int，需要分批推入
            while (remaining > 0) {
                int batch = (int) Math.min(remaining, Integer.MAX_VALUE);
                int leftover = quantumCache.increaseAmount(batch);
                remaining = remaining - batch + leftover;
                // 如果有放不下的，説明已滿，停止推入
                if (leftover > 0) {
                    break;
                }
            }
            itemInfo.setAmount(remaining);
        }
    }

    @Override
    public boolean contains(@Nonnull ItemRequest[] requests) {
        if (quantumCache == null || !isBlockValid()) return false;
        long stored = quantumCache.getAmount();
        if (stored <= 0) return false;

        ItemStack storedItem = quantumCache.getItemStack();
        boolean toReturn = true;
        for (ItemRequest request : requests) {
            if (StackUtils.itemsMatch(request.getKey().getItemStack(), storedItem, true, false)) {
                toReturn = toReturn && stored >= request.getAmount();
            }
        }
        return toReturn;
    }

    @Override
    @Nonnull
    public ItemStorage takeItem(@Nonnull ItemRequest[] requests) {
        ItemStorage toReturn = new ItemStorage();
        if (quantumCache == null || quantumCache.getAmount() <= 0 || !isBlockValid()) return toReturn;
        ItemStack storedItem = quantumCache.getItemStack();
        if (storedItem == null || storedItem.getType().isAir()) return toReturn;

        ItemRequest vaild = null;
        for (ItemRequest request : requests) {
            if (StackUtils.itemsMatch(storedItem, request.getKey().getItemStack())) {
                vaild = request;
                break;
            }
        }

        if (vaild == null) return toReturn;

        int amount = (int) vaild.getAmount();
        int gotten;
        if (quantumCache.getAmount() < amount) {
            gotten = (int) Math.min(quantumCache.getAmount(), amount);
            toReturn.addItem(new ItemKey(storedItem.asOne()), gotten);
            quantumCache.setAmount(0);
        } else {
            quantumCache.setAmount((int) (quantumCache.getAmount() - amount));
            toReturn.addItem(new ItemKey(storedItem.asOne()), amount);
        }

        return toReturn;
    }

    @Override
    @Nonnull
    public ItemHashMap<Long> getStorageUnsafe() {
        ItemHashMap<Long> storage = new ItemHashMap<>();
        if (quantumCache == null || !isBlockValid()) return storage;
        long amount = quantumCache.getAmount();

        if (amount <= 0) return storage;
        ItemStack itemStack = quantumCache.getItemStack();
        if (itemStack != null && !itemStack.getType().isAir()) storage.put(itemStack.asOne(), amount);
        return storage;
    }

    @Override
    public int getTier(@Nonnull ItemKey itemStack) {
        if (quantumCache == null || quantumCache.getAmount() < 0 || !isBlockValid()) return -1;
        ItemStack storedItem = quantumCache.getItemStack();
        if (storedItem == null || storedItem.getType().isAir()) return -1;
        if (storedItem.getType() == itemStack.getItemStack().getType()) return 2000;

        return 0;
    }

    public void sync() {
        if (quantumCache != null && StorageCacheUtils.getBlock(blockMenu.getLocation()) != null)
            NetworkQuantumStorage.syncBlock(blockMenu.getLocation(), quantumCache);
    }
}
