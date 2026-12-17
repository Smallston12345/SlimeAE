package me.ddggdd135.slimeae.utils;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.guguslimefunlib.libraries.matlib.nmsMirror.impl.CraftBukkit;
import me.ddggdd135.guguslimefunlib.libraries.matlib.nmsMirror.impl.NMSItem;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import org.bukkit.inventory.ItemStack;

/**
 * 在「不建立新 ItemKey」的情況下判斷一個 ItemStack 是否與某個 ItemKey 相等 (P2)。
 *
 * <p>{@code key.equals(new ItemKey(stack))} 每次都要: asOne() 複製整個物品 (含 NBT)、
 * 解包 NMS、建立 CraftMirror、讀取 Slimefun ID。而 ItemKey#equals 本身只是
 * {@code ItemStackHelper.matchItem(a.nms, b.nms, false, false)} —— 比較物品種類與自訂 NBT,
 * 不看數量。因此直接拿槽位物品的 NMS handle 比對, 結果與原本完全相同, 但沒有任何複製。
 *
 * <p>安全網:
 * <ul>
 *   <li>前 {@link #VERIFY_SAMPLES} 次比對會同時用原本的慢速方法驗證; 只要有一次不一致
 *       (例如伺服器上的 GuguSlimefunLib 版本行為不同), 就永久改回慢速方法並記錄警告。</li>
 *   <li>任何例外 / 連結錯誤 (類別或欄位不存在) 也會永久改回慢速方法。</li>
 * </ul>
 */
public final class ItemKeyMatcher {
    private static final int VERIFY_SAMPLES = 512;
    private static final AtomicInteger verified = new AtomicInteger();
    private static volatile boolean fastPathEnabled = true;

    private ItemKeyMatcher() {}

    /** 取得 key 對應的 NMS handle, 供同一次搬運中重複使用。失敗時回傳 null (呼叫端會走慢速路徑)。 */
    @Nullable public static Object handleOf(@Nonnull ItemKey key) {
        if (!fastPathEnabled) return null;
        try {
            return CraftBukkit.ITEMSTACK.unwrapToNMS(key.getItemStack());
        } catch (Throwable t) {
            disable(t);
            return null;
        }
    }

    /**
     * 等同於 {@code key.equals(new ItemKey(stack))}。
     *
     * @param keyHandle {@link #handleOf(ItemKey)} 的結果, 可為 null
     */
    public static boolean matches(@Nonnull ItemKey key, @Nullable Object keyHandle, @Nonnull ItemStack stack) {
        if (keyHandle != null && fastPathEnabled) {
            try {
                Object stackHandle = CraftBukkit.ITEMSTACK.unwrapToNMS(stack);
                boolean fast = NMSItem.ITEMSTACK.matchItem(keyHandle, stackHandle, false, false);
                if (verified.get() < VERIFY_SAMPLES && verified.incrementAndGet() <= VERIFY_SAMPLES) {
                    boolean slow = key.equals(new ItemKey(stack));
                    if (slow != fast) {
                        disable(new IllegalStateException("fast/slow ItemKey match disagree for " + stack));
                        return slow;
                    }
                }
                PerfStats.FAST_MATCH.increment();
                return fast;
            } catch (Throwable t) {
                disable(t);
            }
        }
        return key.equals(new ItemKey(stack));
    }

    /**
     * 若 stack 與 previous 相等則直接重用 previous (不可變, 可安全共用), 否則建立新的 ItemKey。
     * 用在同一次搬運中「連續多格是同一種物品」的情況。
     */
    @Nonnull
    public static ItemKey reuseOrCreate(@Nullable ItemKey previous, @Nullable Object previousHandle, @Nonnull ItemStack stack) {
        if (previous != null
                && previous.getItemStack().getType() == stack.getType()
                && matches(previous, previousHandle, stack)) {
            PerfStats.KEY_REUSED.increment();
            return previous;
        }
        PerfStats.KEY_CREATED.increment();
        return new ItemKey(stack);
    }

    public static boolean isFastPathEnabled() {
        return fastPathEnabled;
    }

    private static void disable(Throwable t) {
        if (!fastPathEnabled) return;
        fastPathEnabled = false;
        try {
            SlimeAEPlugin.getInstance()
                    .getLogger()
                    .log(Level.WARNING, "ItemKey 快速比對已停用, 改用原本的比對方式 (功能不受影響, 只是較慢)", t);
        } catch (Throwable ignored) {
            // 插件尚未初始化
        }
    }
}
