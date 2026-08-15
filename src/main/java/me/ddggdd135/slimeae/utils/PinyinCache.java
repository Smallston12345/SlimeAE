package me.ddggdd135.slimeae.utils;

import com.github.houbb.pinyin.constant.enums.PinyinStyleEnum;
import com.github.houbb.pinyin.util.PinyinHelper;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;

/**
 * 拼音轉換結果全局緩存
 * 物品名稱 → 拼音結果映射是確定性的，可以永久緩存。
 * 在 Minecraft 場景下，物品名稱是有限集合，緩存命中率接近 100%。
 */
public final class PinyinCache {
    private static final ConcurrentHashMap<String, String> pinyinFullCache = new ConcurrentHashMap<>(512);
    private static final ConcurrentHashMap<String, String> pinyinFirstLetterCache = new ConcurrentHashMap<>(512);

    private PinyinCache() {}

    /**
     * 獲取完整拼音（帶緩存）
     *
     * @param text 要轉換的文本
     * @return 完整拼音字符串
     */
    @Nonnull
    public static String toPinyinFull(@Nonnull String text) {
        return pinyinFullCache.computeIfAbsent(text, k -> PinyinHelper.toPinyin(k, PinyinStyleEnum.INPUT, ""));
    }

    /**
     * 獲取拼音首字母（帶緩存）
     *
     * @param text 要轉換的文本
     * @return 拼音首字母字符串
     */
    @Nonnull
    public static String toPinyinFirstLetter(@Nonnull String text) {
        return pinyinFirstLetterCache.computeIfAbsent(
                text, k -> PinyinHelper.toPinyin(k, PinyinStyleEnum.FIRST_LETTER, ""));
    }

    /**
     * 清除所有緩存
     */
    public static void clearCache() {
        pinyinFullCache.clear();
        pinyinFirstLetterCache.clear();
    }
}
