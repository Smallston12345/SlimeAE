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
    public static final LongAdder PUSH_ORDER_REBUILD_TOPOLOGY = new LongAdder();
    public static final LongAdder PUSH_ORDER_REBUILD_VOLATILE = new LongAdder();
    public static final LongAdder PUSH_ORDER_REBUILD_CELL = new LongAdder();
    public static final LongAdder PUSH_ORDER_REBUILD_AGE = new LongAdder();
    public static final LongAdder PUSH_ORDER_VOLATILE_CHANGE = new LongAdder();
    public static final LongAdder REJECT_CACHE_HIT = new LongAdder();

    // 網路全量存量彙總 (遍歷所有存儲)
    public static final LongAdder STORAGE_SUMMARY_REBUILD = new LongAdder();
    public static final LongAdder STORAGE_SUMMARY_NANOS = new LongAdder();
    public static final LongAdder STORAGE_SUMMARY_HINT_HIT = new LongAdder();

    // 一體總線 (IE) 單一方向閒置略過
    public static final LongAdder IE_EXPORT_SKIPPED = new LongAdder();
    public static final LongAdder IE_IMPORT_SKIPPED = new LongAdder();

    // 匯流排空轉 (執行了但一個物品都沒搬)
    public static final LongAdder CHAINED_IDLE_RUNS = new LongAdder();
    public static final LongAdder CHAINED_IDLE_NANOS = new LongAdder();
    public static final LongAdder CHAINED_JOB_NANOS = new LongAdder();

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
        PUSH_ORDER_REBUILD_TOPOLOGY.reset();
        PUSH_ORDER_REBUILD_VOLATILE.reset();
        PUSH_ORDER_REBUILD_CELL.reset();
        PUSH_ORDER_REBUILD_AGE.reset();
        PUSH_ORDER_VOLATILE_CHANGE.reset();
        REJECT_CACHE_HIT.reset();
        STORAGE_SUMMARY_REBUILD.reset();
        STORAGE_SUMMARY_NANOS.reset();
        STORAGE_SUMMARY_HINT_HIT.reset();
        IE_EXPORT_SKIPPED.reset();
        IE_IMPORT_SKIPPED.reset();
        CHAINED_IDLE_RUNS.reset();
        CHAINED_IDLE_NANOS.reset();
        CHAINED_JOB_NANOS.reset();
        KEY_REUSED.reset();
        KEY_CREATED.reset();
        FAST_MATCH.reset();
        TARGET_CACHE_HIT.reset();
        TARGET_CACHE_RESOLVE.reset();
        CHAINED_EXPORTED.reset();
        CHAINED_IMPORTED.reset();
    }
}
