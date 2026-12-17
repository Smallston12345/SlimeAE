package me.ddggdd135.slimeae.api.items;

import java.util.concurrent.atomic.AtomicLong;
import javax.annotation.Nonnull;
import me.ddggdd135.guguslimefunlib.items.ItemKey;

/**
 * 記錄「某種物品在任一 ME 存儲元件中出現或消失」的版本號。
 *
 * <p>{@link MEStorageCellCache#getTier(ItemKey)} 只取決於該元件是否含有此物品, 因此只有在
 * 某元件「新增一種物品」或「某種物品被取光」時, 這種物品的寫入順序才可能改變。
 * {@link StorageCollection} 用這個版本號判斷快取的寫入順序是否仍然有效,
 * 而不必每次都重新對所有存儲呼叫 getTier 並排序。
 *
 * <p>只影響「嘗試順序」, 不影響容量判斷 (容量永遠即時檢查), 所以就算版本號漏記,
 * 最壞只是物品暫時放到優先度較低的存儲, 不會遺失或複製。
 */
public final class CellKeyEpochs {
    // 以 ItemKey 雜湊分槽的版本陣列: 大小固定、不需清空、沒有「全域重設」。
    // 不同物品落在同一槽時只會多做一次重新排序 (保守), 不影響正確性。
    private static final int SLOTS = 1 << 16;
    private static final java.util.concurrent.atomic.AtomicLongArray EPOCHS =
            new java.util.concurrent.atomic.AtomicLongArray(SLOTS);
    private static final AtomicLong GLOBAL = new AtomicLong();

    private CellKeyEpochs() {}

    private static int slot(@Nonnull ItemKey key) {
        int h = key.hashCode();
        h ^= (h >>> 16);
        return h & (SLOTS - 1);
    }

    public static void bump(@Nonnull ItemKey key) {
        EPOCHS.incrementAndGet(slot(key));
    }

    /** 外部直接清空元件內容時使用: 讓所有物品的排序失效。 */
    public static void bumpAll() {
        GLOBAL.incrementAndGet();
    }

    /** 此物品目前的版本 (含全域版本)。 */
    public static long of(@Nonnull ItemKey key) {
        return EPOCHS.get(slot(key)) + (GLOBAL.get() << 40);
    }
}
