package me.ddggdd135.slimeae.tasks;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.api.abstracts.MEChainedBus;
import me.ddggdd135.slimeae.core.NetworkInfo;
import me.ddggdd135.slimeae.utils.PerfStats;
import org.bukkit.Bukkit;
import org.bukkit.Location;

/**
 * 鏈式總線的主執行緒排程器 (P4)。
 *
 * <p>非同步網路 tick 只負責「登記哪些總線該跑了」, 真正碰到方塊與物品欄的工作一律在主執行緒執行
 * (Paper: 存取世界狀態的 Bukkit API 不可在非同步工作中使用)。
 *
 * <ul>
 *   <li><b>共用時間預算</b>: 匯入與匯出兩種鏈式總線共用 {@link MEChainedBus#getMaxNanosPerTick()};
 *       超過就停, 剩下的留到下一個 tick。</li>
 *   <li><b>網路之間公平輪流</b>: 每個網路 (以控制器位置區分) 一條佇列, 輪流從每個網路各取一台總線,
 *       避免一個有上百台總線的大網路把其他網路餓死。</li>
 *   <li><b>保留未完成的工作</b>: 總線還在排隊時又輪到它, 不會重複排隊, 而是記一筆「欠下的 tick」;
 *       真正執行時以「倍率 × 欠下的 tick 數」一次補做 (上限 {@link MEChainedBus#getMaxCatchUpTicks()})。
 *       這讓每分鐘搬運量在尖峰時也不下降, 且批次越大、每個物品分攤的固定成本越低。
 *       超過上限而放棄的 tick 會記在 {@link #droppedTicks}: 這個數字持續增加代表負載真的超出預算,
 *       只是被攤平而不是被解決, <b>不能當成成功</b>。</li>
 * </ul>
 */
public final class ChainedBusDrainer {
    /** 處理器: (總線位置, 欠下的 tick 數 >= 1) */
    public interface Processor {
        void process(@Nonnull Location location, int owedTicks);
    }

    private static final class Job {
        final Location location;
        final ChainedBusDrainer owner;
        Object netKey;
        int owedTicks = 1;
        int deferrals = 0;
        /** 第一次登記的 tick (排回佇列時保留, 用來計算最老工作等了多久) */
        int firstTick = currentTick();

        Job(Location location, ChainedBusDrainer owner) {
            this.location = location;
            this.owner = owner;
        }
    }

    private static final class NetQueue {
        final Object key;
        final ArrayDeque<Job> jobs = new ArrayDeque<>();

        NetQueue(Object key) {
            this.key = key;
        }
    }

    // ---- 共用狀態 (全部以 LOCK 保護; 非同步執行緒 enqueue、主執行緒 drain) ----
    private static final Object LOCK = new Object();
    private static final Map<Location, Job> JOBS = new HashMap<>();
    private static final Map<Object, NetQueue> NETS = new HashMap<>();
    private static final ArrayDeque<NetQueue> ROTATION = new ArrayDeque<>();
    private static final AtomicBoolean scheduled = new AtomicBoolean(false);
    private static final Object NO_NETWORK = new Object();

    // ---- 統計 ----
    public static final LongAdder processed = new LongAdder();
    public static final LongAdder coalesced = new LongAdder();
    public static final LongAdder droppedTicks = new LongAdder();
    public static final LongAdder errors = new LongAdder();
    private static final int WINDOW = 1200; // 60 秒
    private static final long[] tickNanos = new long[WINDOW];
    private static final int[] tickStamp = new int[WINDOW];
    private static final int[] backlogAtSecond = new int[60];
    private static final int[] backlogSecondStamp = new int[60];

    private final Processor processor;
    private final String name;

    public ChainedBusDrainer(@Nonnull String name, @Nonnull Processor processor) {
        this.name = name;
        this.processor = processor;
    }

    /** 可從任何執行緒呼叫。 */
    public void enqueue(@Nonnull Location location, @Nullable NetworkInfo networkInfo) {
        Object netKey = networkInfo != null ? networkInfo.getController() : NO_NETWORK;
        int maxCatchUp = Math.max(1, MEChainedBus.getMaxCatchUpTicks());
        // 閒置降頻: 連續空轉的總線在冷卻期間直接略過 (不累積補做, 它本來就沒事可做)
        IdleState idle = IDLE.get(location);
        if (idle != null && currentTick() < idle.skipUntilTick) {
            idleSkipped.increment();
            return;
        }
        synchronized (LOCK) {
            Job job = JOBS.get(location);
            if (job != null) {
                coalesced.increment();
                if (job.owedTicks < maxCatchUp) job.owedTicks++;
                else droppedTicks.increment();
            } else {
                job = new Job(location, this);
                job.netKey = netKey;
                JOBS.put(location, job);
                NetQueue net = NETS.get(netKey);
                if (net == null) {
                    net = new NetQueue(netKey);
                    NETS.put(netKey, net);
                    ROTATION.addLast(net);
                }
                net.jobs.addLast(job);
            }
        }
        scheduleIfNeeded();
    }

    private static void scheduleIfNeeded() {
        scheduleIfNeeded(0L);
    }

    /**
     * @param delay 0 = 儘快; 1 = 下一個 tick。
     *     注意: Bukkit 在主執行緒 heartbeat 中新增的 delay 0 任務會在「同一個 tick」內接著執行,
     *     所以預算用完後的續跑一定要排到下一個 tick, 否則預算形同虛設 (舊版就是這樣)。
     */
    private static void scheduleIfNeeded(long delay) {
        boolean hasWork;
        synchronized (LOCK) {
            hasWork = !JOBS.isEmpty();
        }
        if (hasWork && scheduled.compareAndSet(false, true)) {
            try {
                if (delay <= 0) {
                    Bukkit.getScheduler().runTask(SlimeAEPlugin.getInstance(), ChainedBusDrainer::drain);
                } else {
                    Bukkit.getScheduler().runTaskLater(SlimeAEPlugin.getInstance(), ChainedBusDrainer::drain, delay);
                }
            } catch (IllegalStateException | IllegalArgumentException e) {
                // 插件已停用, 無法再排程
                scheduled.set(false);
            }
        }
    }

    @Nullable private static Job pollNext() {
        synchronized (LOCK) {
            NetQueue net;
            while ((net = ROTATION.pollFirst()) != null) {
                Job job = net.jobs.pollFirst();
                if (net.jobs.isEmpty()) {
                    NETS.remove(net.key);
                } else {
                    ROTATION.addLast(net); // 輪到下一個網路
                }
                if (job != null) {
                    // 先移出, 讓處理期間的非同步 tick 可以重新登記 (記為新的一筆工作)
                    JOBS.remove(job.location, job);
                    return job;
                }
            }
            return null;
        }
    }

    // 本 tick 已用掉的預算 (同一個 tick 內可能被呼叫多次)
    private static int usedTick = Integer.MIN_VALUE;
    private static long usedNanos = 0;
    private static int usedJobs = 0;

    /** 單次工作預估成本 (每 1 個 tick 份量的 ns, 指數平均); 只在主執行緒讀寫。 */
    private static final Map<Location, Long> UNIT_COST = new HashMap<>();
    /** 預估放不進本 tick 剩餘預算而延後的次數超過此值, 就算超出也照跑, 避免大工作被餓死。 */
    private static final int MAX_DEFERRALS = 2;
    public static final LongAdder deferred = new LongAdder();
    public static final LongAdder splitJobs = new LongAdder();
    public static final LongAdder idleOwedSkipped = new LongAdder();

    // 由 processPending 回報本次的加速倍率 (只用於慢工作紀錄)
    private static int lastMultiplier;

    public static void noteMultiplier(int multiplier) {
        lastMultiplier = multiplier;
    }

    private static void drain() {
        long start = System.nanoTime();
        long budget = MEChainedBus.getMaxNanosPerTick();
        int tick = currentTick();
        if (tick != usedTick) {
            usedTick = tick;
            usedNanos = 0;
            usedJobs = 0;
        }
        int maxJobs = MEChainedBus.getMaxJobsPerTick();
        if ((budget > 0 && usedNanos >= budget) || (maxJobs > 0 && usedJobs >= maxJobs)) {
            // 這個 tick 的預算已經用完: 不做事, 排到下一個 tick
            scheduled.set(false);
            scheduleIfNeeded(1L);
            return;
        }
        boolean outOfBudget = false;
        try {
            long deadline = start + (budget > 0 ? budget - usedNanos : 0);
            Job job;
            while ((job = pollNext()) != null) {
                int owed;
                synchronized (LOCK) {
                    owed = job.owedTicks;
                }
                Long est = UNIT_COST.get(job.location);
                int units = owed;
                if (budget > 0 && est != null && est > 0) {
                    long remaining = deadline - System.nanoTime();
                    // 預估連 1 份都放不進剩餘預算, 且本 tick 已經做過別的工作: 整筆延到下一個 tick,
                    // 不要開始一個註定超時的工作 (8 ms 預算被衝到數十 ms 的主因之一)
                    if (est > remaining && usedJobs > 0 && job.deferrals < MAX_DEFERRALS) {
                        job.deferrals++;
                        deferred.increment();
                        requeue(job, owed);
                        outOfBudget = true;
                        break;
                    }
                    // 補做的 tick 是天然的安全切點: 每一份都是原本就完整、物品守恆的一次搬運
                    if (owed > 1) {
                        long fit = remaining / est;
                        units = (int) Math.max(1, Math.min(owed, fit));
                    }
                }
                job.deferrals = 0;
                lastMultiplier = 0;
                long jobStart = System.nanoTime();
                long movedBefore = movedSoFar();
                try {
                    job.owner.processor.process(job.location, units);
                    processed.increment();
                } catch (Exception | LinkageError e) {
                    errors.increment();
                    final Location failed = job.location;
                    final String name = job.owner.name;
                    SlimeAEPlugin.getInstance()
                            .getLogger()
                            .log(Level.WARNING, e, () -> "處理" + name + "時發生錯誤: " + failed);
                }
                long now = System.nanoTime();
                long nanos = now - jobStart;
                long moved = movedSoFar() - movedBefore;
                long perUnit = nanos / units;
                if (UNIT_COST.size() > 200_000) UNIT_COST.clear();
                UNIT_COST.put(job.location, est == null ? perUnit : (est * 3 + perUnit) / 4);
                if (moved <= 0) {
                    PerfStats.CHAINED_IDLE_RUNS.increment();
                    PerfStats.CHAINED_IDLE_NANOS.add(nanos);
                    markIdle(job.location);
                    // 這一份什麼都沒搬到 -> 狀態沒變, 剩下的補做份量也不會搬到東西, 直接略過
                    if (units < owed) idleOwedSkipped.add(owed - units);
                } else {
                    if (!IDLE.isEmpty()) IDLE.remove(job.location); // 一有搬運就立刻恢復全速
                    if (units < owed) {
                        splitJobs.increment();
                        requeue(job, owed - units);
                    }
                }
                PerfStats.CHAINED_JOB_NANOS.add(nanos);
                recordNetwork(job.netKey, nanos, moved);
                recordSlow(job, units, owed, moved, nanos);
                usedJobs++;
                if ((budget > 0 && now >= deadline) || (maxJobs > 0 && usedJobs >= maxJobs)) {
                    outOfBudget = true;
                    break;
                }
            }
        } finally {
            long spent = System.nanoTime() - start;
            usedNanos += spent;
            record(spent);
            scheduled.set(false);
            // 預算用完 -> 剩下的工作留到下一個 tick; 否則 (佇列清空) 等新的登記再排程
            scheduleIfNeeded(outOfBudget ? 1L : 0L);
        }
    }

    /** 把未做完的補做份量放回佇列 (排在該網路最後, 維持網路間輪流)。與期間新登記的同位置工作合併。 */
    private static void requeue(@Nonnull Job old, int owed) {
        if (owed <= 0) return;
        int maxCatchUp = Math.max(1, MEChainedBus.getMaxCatchUpTicks());
        synchronized (LOCK) {
            Job cur = JOBS.get(old.location);
            if (cur != null) {
                int total = cur.owedTicks + owed;
                if (total > maxCatchUp) {
                    droppedTicks.add(total - maxCatchUp);
                    total = maxCatchUp;
                }
                cur.owedTicks = total;
                cur.deferrals = Math.max(cur.deferrals, old.deferrals);
                if (old.firstTick - cur.firstTick < 0) cur.firstTick = old.firstTick;
                return;
            }
            Job job = new Job(old.location, old.owner);
            job.netKey = old.netKey;
            job.owedTicks = Math.min(owed, maxCatchUp);
            job.deferrals = old.deferrals;
            job.firstTick = old.firstTick;
            JOBS.put(job.location, job);
            Object netKey = job.netKey != null ? job.netKey : NO_NETWORK;
            NetQueue net = NETS.get(netKey);
            if (net == null) {
                net = new NetQueue(netKey);
                NETS.put(netKey, net);
                ROTATION.addLast(net);
            }
            net.jobs.addLast(job);
        }
    }

    // ---- 最慢的單次工作 (用 /ae perf slow 查看) ----
    public static final class SlowJob {
        public final Location location;
        public final String type;
        public final int units;
        public final int owed;
        public final int multiplier;
        public final long moved;
        public final long nanos;
        public final long time;

        SlowJob(Location location, String type, int units, int owed, int multiplier, long moved, long nanos) {
            this.location = location;
            this.type = type;
            this.units = units;
            this.owed = owed;
            this.multiplier = multiplier;
            this.moved = moved;
            this.nanos = nanos;
            this.time = System.currentTimeMillis();
        }
    }

    private static final int SLOW_KEEP = 20;
    private static final java.util.List<SlowJob> SLOWEST = new java.util.ArrayList<>();

    private static void recordSlow(Job job, int units, int owed, long moved, long nanos) {
        if (nanos < 1_000_000L) return; // 只記 >= 1 ms
        synchronized (SLOWEST) {
            if (SLOWEST.size() >= SLOW_KEEP && nanos <= SLOWEST.get(SLOWEST.size() - 1).nanos) return;
            // 同一台總線只保留最慢的一筆, 避免整張表都是同一台
            for (int i = 0; i < SLOWEST.size(); i++) {
                if (SLOWEST.get(i).location.equals(job.location)) {
                    if (SLOWEST.get(i).nanos >= nanos) return;
                    SLOWEST.remove(i);
                    break;
                }
            }
            SLOWEST.add(new SlowJob(job.location, job.owner.name, units, owed, lastMultiplier, moved, nanos));
            SLOWEST.sort((a, b) -> Long.compare(b.nanos, a.nanos));
            while (SLOWEST.size() > SLOW_KEEP) SLOWEST.remove(SLOWEST.size() - 1);
        }
    }

    @Nonnull
    public static java.util.List<SlowJob> slowestJobs() {
        synchronized (SLOWEST) {
            return new java.util.ArrayList<>(SLOWEST);
        }
    }

    private static void record(long nanos) {
        int tick = currentTick();
        int i = Math.floorMod(tick, WINDOW);
        synchronized (tickNanos) {
            if (tickStamp[i] != tick) {
                tickStamp[i] = tick;
                tickNanos[i] = 0;
            }
            tickNanos[i] += nanos;

            int second = Math.floorDiv(tick, 20);
            int s = Math.floorMod(second, 60);
            if (backlogSecondStamp[s] != second) {
                backlogSecondStamp[s] = second;
                backlogAtSecond[s] = pendingCount();
            }
        }
    }

    private static int currentTick() {
        try {
            return Bukkit.getCurrentTick();
        } catch (Throwable t) {
            return (int) (System.currentTimeMillis() / 50);
        }
    }

    public static int pendingCount() {
        synchronized (LOCK) {
            return JOBS.size();
        }
    }

    /** 目前待處理工作中, 等最久的那一筆已等了幾個 tick, 以及欠下的 tick 總數: {最老等待 tick, 欠帳總數} */
    @Nonnull
    public static int[] backlogAge() {
        int now = currentTick();
        int oldest = 0;
        int owed = 0;
        synchronized (LOCK) {
            for (Job job : JOBS.values()) {
                int age = now - job.firstTick;
                if (age > oldest) oldest = age;
                owed += job.owedTicks;
            }
        }
        return new int[] {oldest, owed};
    }

    public static int pendingNetworks() {
        synchronized (LOCK) {
            return NETS.size();
        }
    }

    /** 最近 60 秒的主執行緒耗時統計: [平均 ns/tick, 最大 ns/tick, p95 ns/tick, 取樣 tick 數] */
    @Nonnull
    public static long[] windowStats() {
        int now = currentTick();
        long[] values = new long[WINDOW];
        long sum = 0;
        long max = 0;
        int n = 0;
        synchronized (tickNanos) {
            for (int t = now - WINDOW + 1; t <= now; t++) {
                int i = Math.floorMod(t, WINDOW);
                long v = tickStamp[i] == t ? tickNanos[i] : 0; // 沒有執行的 tick 耗時為 0
                values[n++] = v;
                sum += v;
                if (v > max) max = v;
            }
        }
        java.util.Arrays.sort(values, 0, n);
        long p95 = values[Math.min(n - 1, (int) Math.ceil(n * 0.95) - 1)];
        return new long[] {sum / n, max, p95, n};
    }

    /** 約 N 秒前的待處理數 (沒有資料時回傳 -1) */
    public static int backlogSecondsAgo(int secondsAgo) {
        int second = Math.floorDiv(currentTick(), 20) - secondsAgo;
        int s = Math.floorMod(second, 60);
        synchronized (tickNanos) {
            return backlogSecondStamp[s] == second ? backlogAtSecond[s] : -1;
        }
    }

    // ---- 閒置降頻 ----
    private static final class IdleState {
        int streak;
        volatile int skipUntilTick;
    }

    private static final Map<Location, IdleState> IDLE = new java.util.concurrent.ConcurrentHashMap<>();
    public static final LongAdder idleSkipped = new LongAdder();

    /**
     * 連續空轉 N 次後, 冷卻 min(5 × 2^(N-2), 上限) tick 內不再執行 (N >= 2 才開始)。
     * 冷卻只會讓「沒事可做」的總線晚一點發現新工作 (最多上限 tick), 不會遺失物品。
     */
    private static void markIdle(Location location) {
        int max = MEChainedBus.getIdleBackoffMaxTicks();
        if (max <= 0) return;
        if (IDLE.size() > 200_000) IDLE.clear(); // 保險: 避免已拆除總線的紀錄無限累積
        IdleState st = IDLE.computeIfAbsent(location, k -> new IdleState());
        st.streak++;
        if (st.streak < 2) return;
        int shift = Math.min(10, st.streak - 2);
        int backoff = (int) Math.min((long) max, 5L << shift);
        st.skipUntilTick = currentTick() + backoff;
    }

    /** 目前處於降頻狀態的總線數 */
    public static int idleCount() {
        return IDLE.size();
    }

    // ---- 每個網路的統計 (只在主執行緒寫入) ----
    private static final Map<Object, long[]> NET_STATS = new java.util.concurrent.ConcurrentHashMap<>();

    private static long movedSoFar() {
        return PerfStats.CHAINED_EXPORTED.sum() + PerfStats.CHAINED_IMPORTED.sum();
    }

    private static void recordNetwork(Object netKey, long nanos, long moved) {
        if (netKey == null) netKey = NO_NETWORK;
        long[] st = NET_STATS.computeIfAbsent(netKey, k -> new long[6]);
        st[0] += nanos;
        st[1]++;
        st[2] += Math.max(0, moved);
        if (moved <= 0) {
            st[3]++;
            st[5] += nanos;
        }
        if (nanos > st[4]) st[4] = nanos;
    }

    /** 自上次重設以來, 各網路的 {總耗時 ns, 執行次數, 搬運量, 空轉次數, 單次最長 ns, 空轉耗時 ns}; 鍵為控制器位置。 */
    @Nonnull
    public static Map<Object, long[]> networkStats() {
        Map<Object, long[]> copy = new HashMap<>();
        NET_STATS.forEach((k, v) -> copy.put(k, v.clone()));
        return copy;
    }

    public static void resetStats() {
        NET_STATS.clear();
        idleSkipped.reset();
        processed.reset();
        coalesced.reset();
        droppedTicks.reset();
        errors.reset();
        deferred.reset();
        splitJobs.reset();
        idleOwedSkipped.reset();
        synchronized (SLOWEST) {
            SLOWEST.clear();
        }
        synchronized (tickNanos) {
            java.util.Arrays.fill(tickStamp, Integer.MIN_VALUE);
            java.util.Arrays.fill(backlogSecondStamp, Integer.MIN_VALUE);
        }
    }

    static {
        java.util.Arrays.fill(tickStamp, Integer.MIN_VALUE);
        java.util.Arrays.fill(backlogSecondStamp, Integer.MIN_VALUE);
    }
}
