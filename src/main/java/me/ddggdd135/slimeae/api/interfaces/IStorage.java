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

    /**
     * 將 ItemInfo 中的物品分批推入存儲。
     *
     * <p>此預設實作只供沒有原生批量寫入能力的存儲使用。它不再一次性把整個數量具體化成
     * ItemStack 陣列(那會產生 amount / maxStackSize 個 ItemStack 複製,並在之後用
     * getAmounts 逐個重新雜湊),而是一批一批推入並在推不動時立即停止。
     *
     * <p>一旦某一批完全推不進去,後續批次也不可能成功,因此立即中止。這使「目標已滿」
     * 的情況從 O(amount / maxStackSize) 降為 O(1)。
     *
     * <p>能夠原生處理 long 數量的實作(例如 MEStorageCellCache)應覆寫此方法。
     */
    default void pushItem(@Nonnull ItemInfo itemInfo) {
        long remaining = itemInfo.getAmount();
        if (remaining <= 0) return;

        ItemStack template = itemInfo.getItemKey().getItemStack();
        if (template == null || template.getType().isAir()) return;

        int maxStackSize = Math.max(1, template.getMaxStackSize());

        while (remaining > 0) {
            // batch 恆 <= maxStackSize, 因此這個 int 轉換不會溢位。
            int batch = (int) Math.min(remaining, maxStackSize);

            // 每一批都新建物品堆。刻意不重複使用同一個物件: 下層 storage
            // (例如 BlockMenu.pushItem) 有可能把傳入的物品堆放進槽位而保留引用,
            // 若之後改動它的數量, 已經插入的物品會跟著變化。
            ItemStack buffer = template.asQuantity(batch);
            pushItem(buffer);

            int pushed = batch - buffer.getAmount();
            if (pushed <= 0) break; // 這一批完全推不進去, 後續也不會成功
            remaining -= pushed;
        }

        itemInfo.setAmount(remaining);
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

    /**
     * {@link #getTier(ItemKey)} 的結果是否會因「不經過 SlimeAE 的內容變動」而改變
     * (例如玩家在量子存儲介面換了物品、桶子被清空)。回傳 true 的存儲, 其
     * {@link #getTierStamp()} 會被 {@link me.ddggdd135.slimeae.api.items.StorageCollection}
     * 每 tick 最多輪詢一次, 以判斷快取的寫入順序是否需要失效。
     */
    default boolean hasVolatileTier() {
        return false;
    }

    /** {@link #getTierMaterial()}: 層級不依任何材質 (例如沒有存放物品) */
    int TIER_MATERIAL_NONE = -1;
    /** {@link #getTierMaterial()}: 無法判斷 / 同時涉及多種材質 (例如抽屜), 變動時讓所有物品的排序失效 */
    int TIER_MATERIAL_UNKNOWN = -2;

    /**
     * getTier 目前「會給出較高層級」的物品材質 (Material#ordinal)。層級改變時, 只有變動前後這兩種
     * 材質的物品需要重新排序。預設為 UNKNOWN (保守: 全部失效)。
     */
    default int getTierMaterial() {
        return TIER_MATERIAL_UNKNOWN;
    }

    /**
     * 是否「只接受 {@link #getTierMaterial()} 那種材質的物品」(量子存儲、桶子)。
     * 回傳 true 時, 寫入順序快取重建時會略過材質不同的這類存儲 (它們本來就放不進去),
     * 只詢問同材質的幾台, 大幅降低存儲很多時的重建成本。必須同時實作 hasVolatileTier / getTierMaterial。
     */
    default boolean acceptsOnlyTierMaterial() {
        return false;
    }

    /**
     * 描述「決定 getTier 的狀態」的廉價指紋。狀態相同 -> 指紋必須相同;
     * 狀態改變 -> 指紋應改變 (偶發碰撞只會讓寫入順序晚一點更新, 不影響正確性)。
     */
    default long getTierStamp() {
        return 0L;
    }
}
