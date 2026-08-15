package me.ddggdd135.slimeae.api.interfaces;

import java.util.Map;
import javax.annotation.Nonnull;
import me.ddggdd135.guguslimefunlib.api.ItemHashMap;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.guguslimefunlib.items.ItemStackCache;
import me.ddggdd135.slimeae.api.annotation.Unsafe;
import me.ddggdd135.slimeae.api.items.ItemInfo;
import me.ddggdd135.slimeae.api.items.ItemRequest;
import me.ddggdd135.slimeae.api.items.ItemStorage;
import me.ddggdd135.slimeae.utils.ItemUtils;
import org.bukkit.inventory.ItemStack;

/**
 * 存儲接口,定義了物品存儲的基本操作
 */
public interface IStorage {

    /**
     * 將物品推送到存儲中
     * @param itemStackCache 要存儲的物品
     */
    void pushItem(@Nonnull ItemStackCache itemStackCache);

    /**
     *
     * @param itemStacks 要存儲的物品
     */
    default void pushItem(@Nonnull ItemStackCache[] itemStacks) {
        for (ItemStackCache itemStack : itemStacks) pushItem(itemStack);
    }

    /**
     * 將物品推送到存儲中
     * @param itemStack 要存儲的物品
     */
    default void pushItem(@Nonnull ItemStack itemStack) {
        pushItem(new ItemStackCache(itemStack));
    }

    /**
     *
     * @param itemStacks 要存儲的物品
     */
    default void pushItem(@Nonnull ItemStack[] itemStacks) {
        for (ItemStack itemStack : itemStacks) pushItem(itemStack);
    }

    default void pushItem(@Nonnull ItemInfo itemInfo) {
        ItemStack[] itemStacks = ItemUtils.createItems(itemInfo.getItemKey().getItemStack(), itemInfo.getAmount());
        pushItem(itemStacks);
        itemStacks = ItemUtils.trimItems(itemStacks);
        itemInfo.setAmount(ItemUtils.getAmounts(itemStacks).getOrDefault(itemInfo.getItemKey(), 0L));
    }

    default void pushItem(@Nonnull ItemHashMap<Long> storage) {
        for (Map.Entry<ItemKey, Long> entry : storage.keyEntrySet()) {
            ItemInfo itemInfo = new ItemInfo(entry.getKey(), entry.getValue());
            pushItem(itemInfo);
            entry.setValue(itemInfo.getAmount());
        }
    }

    /**
     * 檢查是否包含指定的物品請求
     * @param requests 物品請求數組
     * @return 是否包含所有請求的物品
     */
    boolean contains(@Nonnull ItemRequest[] requests);

    /**
     * 檢查是否包含單個物品請求
     * @param request 物品請求
     * @return 是否包含請求的物品
     */
    default boolean contains(@Nonnull ItemRequest request) {
        return contains(new ItemRequest[] {request});
    }

    /**
     * 嘗試從存儲中提取物品
     * @param requests 物品請求數組
     * @return 成功提取的物品數組
     */
    @Nonnull
    ItemStorage takeItem(@Nonnull ItemRequest[] requests);

    /**
     * 嘗試從存儲中提取單個物品
     * @param request 物品請求
     * @return 成功提取的物品數組
     */
    @Nonnull
    default ItemStorage takeItem(@Nonnull ItemRequest request) {
        return takeItem(new ItemRequest[] {request});
    }

    /**
     * 獲取存儲中的所有物品及其數量
     * @return 物品到數量的映射
     */
    @Nonnull
    @Unsafe
    ItemHashMap<Long> getStorageUnsafe();

    @Nonnull
    default ItemHashMap<Long> copyStorage() {
        return new ItemHashMap<>(getStorageUnsafe());
    }

    /**
     * 獲取物品的存儲等級
     * @param key 要檢查的物品
     * @return 物品的存儲等級
     */
    default int getTier(@Nonnull ItemKey key) {
        return 0;
    }
}
