package me.ddggdd135.slimeae.utils;

import java.util.concurrent.atomic.LongAdder;

/**
 * 效能優化用的輕量計數器 (執行緒安全, 幾乎零成本)。由 {@code /ae perf} 讀取,
 * 用來在測試服驗證各項快取是否真的生效。
 */
public final class PerfStats {
    private PerfStats() {}

    // P1: 存儲寫入順序快取
    public static final LongAdder PUSH_ORDER_HIT = new LongAdder();
    public static final LongAdder PUSH_ORDER_BUILD = new LongAdder();

    // P2: ItemKey 重用 / 免建構比對
    public static final LongAdder KEY_REUSED = new LongAdder();
    public static final LongAdder KEY_CREATED = new LongAdder();
    public static final LongAdder FAST_MATCH = new LongAdder();

    // P3: 鏈式匯出目標快取
    public static final LongAdder TARGET_CACHE_HIT = new LongAdder();
    public static final LongAdder TARGET_CACHE_RESOLVE = new LongAdder();

    // 搬運量 (鏈式總線)
    public static final LongAdder CHAINED_EXPORTED = new LongAdder();
    public static final LongAdder CHAINED_IMPORTED = new LongAdder();

    public static void resetAll() {
        PUSH_ORDER_HIT.reset();
        PUSH_ORDER_BUILD.reset();
        KEY_REUSED.reset();
        KEY_CREATED.reset();
        FAST_MATCH.reset();
        TARGET_CACHE_HIT.reset();
        TARGET_CACHE_RESOLVE.reset();
        CHAINED_EXPORTED.reset();
        CHAINED_IMPORTED.reset();
    }
}
