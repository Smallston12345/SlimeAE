package me.ddggdd135.slimeae.tasks;

import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.api.abstracts.MEChainedBus;
import org.bukkit.Bukkit;
import org.bukkit.Location;

/**
 * 鏈式總線的主執行緒排程器。
 *
 * <p>原本的做法是: 非同步網路 tick 把所有鏈式總線的位置丟進一個 Set, 然後在下一個主執行緒 tick
 * 一口氣把「全部」總線跑完。總線一多, 這一個 tick 就會非常長, 造成 TPS 週期性暴跌。
 *
 * <p>這裡改成 FIFO 佇列 + 每 tick 時間預算: 每個主執行緒 tick 最多只花
 * {@link MEChainedBus#getMaxNanosPerTick()} 處理總線, 沒跑完的留到下一個 tick 接著跑。
 * 由於同一個位置在佇列中只會出現一次 (用 Set 去重), 負載過高時總線只是「跑得比較不頻繁」,
 * 不會堆積, 也不會有總線被餓死 (FIFO)。
 */
public final class ChainedBusDrainer {
    private final Set<Location> pending = ConcurrentHashMap.newKeySet();
    private final Queue<Location> queue = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean scheduled = new AtomicBoolean(false);
    private final Consumer<Location> processor;
    private final String name;

    public ChainedBusDrainer(@Nonnull String name, @Nonnull Consumer<Location> processor) {
        this.name = name;
        this.processor = processor;
    }

    /** 可從任何執行緒呼叫。 */
    public void enqueue(@Nonnull Location location) {
        if (pending.add(location)) {
            queue.add(location);
        } else {
            droppedTicks.increment(); // 舊版: 還在排隊時又輪到它, 這一次直接略過
        }
        scheduleIfNeeded();
    }

    private void scheduleIfNeeded() {
        if (!queue.isEmpty() && scheduled.compareAndSet(false, true)) {
            try {
                Bukkit.getScheduler().runTask(SlimeAEPlugin.getInstance(), this::drain);
            } catch (IllegalStateException | IllegalArgumentException e) {
                // 插件已停用, 無法再排程
                scheduled.set(false);
            }
        }
    }

    private void drain() {
        long start = System.nanoTime();
        try {
            long budget = MEChainedBus.getMaxNanosPerTick();
            long deadline = System.nanoTime() + budget;
            Location location;
            while ((location = queue.poll()) != null) {
                // 先移出 pending, 讓下一輪非同步 tick 可以重新排入
                pending.remove(location);
                try {
                    processor.accept(location);
                    processed.increment();
                } catch (Exception | LinkageError e) {
                    errors.increment();
                    final Location failed = location;
                    SlimeAEPlugin.getInstance()
                            .getLogger()
                            .log(Level.WARNING, e, () -> "處理" + name + "時發生錯誤: " + failed);
                }
                if (budget > 0 && System.nanoTime() >= deadline) break;
            }
        } finally {
            record(System.nanoTime() - start);
            scheduled.set(false);
            scheduleIfNeeded();
        }
    }

    // ================= 以下僅為量測用 (舊版基準, 不改變行為) =================
    private static final java.util.Set<ChainedBusDrainer> ALL = ConcurrentHashMap.newKeySet();
    public static final java.util.concurrent.atomic.LongAdder processed = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder droppedTicks = new java.util.concurrent.atomic.LongAdder();
    public static final java.util.concurrent.atomic.LongAdder errors = new java.util.concurrent.atomic.LongAdder();
    private static final int WINDOW = 1200;
    private static final long[] tickNanos = new long[WINDOW];
    private static final int[] tickStamp = new int[WINDOW];
    private static final int[] backlogAtSecond = new int[60];
    private static final int[] backlogSecondStamp = new int[60];

    static {
        java.util.Arrays.fill(tickStamp, Integer.MIN_VALUE);
        java.util.Arrays.fill(backlogSecondStamp, Integer.MIN_VALUE);
    }

    {
        ALL.add(this);
    }

    private static void record(long nanos) {
        int tick = Bukkit.getCurrentTick();
        int i = Math.floorMod(tick, WINDOW);
        synchronized (tickNanos) {
            if (tickStamp[i] != tick) {
                tickStamp[i] = tick;
                tickNanos[i] = 0;
            }
            tickNanos[i] += nanos;
            int second = Math.floorDiv(tick, 20);
            int sIdx = Math.floorMod(second, 60);
            if (backlogSecondStamp[sIdx] != second) {
                backlogSecondStamp[sIdx] = second;
                backlogAtSecond[sIdx] = pendingCount();
            }
        }
    }

    public static int pendingCount() {
        int n = 0;
        for (ChainedBusDrainer d : ALL) n += d.pending.size();
        return n;
    }

    public static long[] windowStats() {
        int now = Bukkit.getCurrentTick();
        long[] values = new long[WINDOW];
        long sum = 0, max = 0;
        int n = 0;
        synchronized (tickNanos) {
            for (int t = now - WINDOW + 1; t <= now; t++) {
                int i = Math.floorMod(t, WINDOW);
                long v = tickStamp[i] == t ? tickNanos[i] : 0;
                values[n++] = v;
                sum += v;
                if (v > max) max = v;
            }
        }
        java.util.Arrays.sort(values, 0, n);
        long p95 = values[Math.min(n - 1, (int) Math.ceil(n * 0.95) - 1)];
        return new long[] {sum / n, max, p95, n};
    }

    public static int backlogSecondsAgo(int secondsAgo) {
        int second = Math.floorDiv(Bukkit.getCurrentTick(), 20) - secondsAgo;
        int sIdx = Math.floorMod(second, 60);
        synchronized (tickNanos) {
            return backlogSecondStamp[sIdx] == second ? backlogAtSecond[sIdx] : -1;
        }
    }

    public static void resetStats() {
        processed.reset();
        droppedTicks.reset();
        errors.reset();
        synchronized (tickNanos) {
            java.util.Arrays.fill(tickStamp, Integer.MIN_VALUE);
            java.util.Arrays.fill(backlogSecondStamp, Integer.MIN_VALUE);
        }
    }
}
