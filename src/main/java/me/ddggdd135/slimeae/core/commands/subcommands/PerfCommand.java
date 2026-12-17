package me.ddggdd135.slimeae.core.commands.subcommands;

import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.guguslimefunlib.libraries.colors.CMIChatColor;
import me.ddggdd135.slimeae.api.SubCommand;
import me.ddggdd135.slimeae.api.abstracts.MEChainedBus;
import me.ddggdd135.slimeae.tasks.ChainedBusDrainer;
import me.ddggdd135.slimeae.utils.ItemKeyMatcher;
import me.ddggdd135.slimeae.utils.PerfStats;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;

/**
 * /ae perf [reset] —— 驗收用的效能數據。
 *
 * <p>主要看: 平均 ms/tick 是否 &lt; 2、每分鐘搬運量是否不低於優化前、待處理數是否持續上升、
 * 放棄的 tick 是否持續增加。後兩者持續上升代表負載只是被攤平, 並未真正解決。
 */
public class PerfCommand extends SubCommand {
    private static volatile long resetAtMillis = System.currentTimeMillis();

    @Override
    @Nonnull
    public String getName() {
        return "perf";
    }

    @Override
    @Nonnull
    public String getDescription() {
        return "查看鏈式總線與存儲快取的效能數據";
    }

    @Override
    @Nonnull
    public String getUsage() {
        return "/ae perf [reset|net [數量]|slow]";
    }

    @Override
    public boolean onCommand(
            @Nonnull CommandSender sender, @Nonnull Command command, @Nonnull String s, @Nonnull String[] args) {
        if (!sender.hasPermission("slimeae.admin")) {
            sender.sendMessage(CMIChatColor.translate("&c你沒有權限使用這個命令"));
            return false;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("net")) {
            sendNetworks(sender, args.length >= 3 ? parseInt(args[2], 10) : 10);
            return true;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("slow")) {
            sendSlow(sender);
            return true;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("reset")) {
            PerfStats.resetAll();
            ChainedBusDrainer.resetStats();
            resetAtMillis = System.currentTimeMillis();
            sender.sendMessage(CMIChatColor.translate("&a已重設效能統計"));
            return true;
        }

        double minutes = Math.max(1e-9, (System.currentTimeMillis() - resetAtMillis) / 60000.0);
        long[] w = ChainedBusDrainer.windowStats();
        int backlogNow = ChainedBusDrainer.pendingCount();
        int backlog30 = ChainedBusDrainer.backlogSecondsAgo(30);
        int backlog59 = ChainedBusDrainer.backlogSecondsAgo(59);

        send(sender, "&6========== SlimeAE 效能 (耗時: 最近 1200 遊戲 tick; 次數: 自重設起) ==========");
        send(sender, String.format(
                "&e鏈式總線主執行緒: &f平均 %.2f ms/tick &7| &fp95 %.2f &7| &f最大 %.2f &7(預算 %.1f ms)",
                w[0] / 1e6, w[2] / 1e6, w[1] / 1e6, MEChainedBus.getMaxNanosPerTick() / 1e6));
        send(sender, String.format(
                "&e待處理總線: &f%d &7(30 秒前 %s, 60 秒前 %s) &7| &e網路數: &f%d",
                backlogNow, fmt(backlog30), fmt(backlog59), ChainedBusDrainer.pendingNetworks()));
        int[] age = ChainedBusDrainer.backlogAge();
        send(sender, String.format(
                "&e最老待處理: &f%d tick &7(約 %.1f 秒遊戲時間) &7| &e欠帳 tick 總數: &f%d",
                age[0], age[0] / 20.0, age[1]));
        long runs = ChainedBusDrainer.processed.sum();
        long idle = PerfStats.CHAINED_IDLE_RUNS.sum();
        send(sender, String.format(
                "&e空轉 (執行了但沒搬任何物品): &f%d &7(%.1f%%) &7| &e閒置降頻略過: &f%d &7(目前降頻中 %d 台)",
                idle,
                runs == 0 ? 0.0 : idle * 100.0 / runs,
                ChainedBusDrainer.idleSkipped.sum(),
                ChainedBusDrainer.idleCount()));
        long jobNanos = PerfStats.CHAINED_JOB_NANOS.sum();
        send(sender, String.format(
                "&e空轉耗時佔比: &f%.1f%% &7(空轉次數比例高不代表耗時高; 這個數字低就不必調高閒置上限)",
                jobNanos == 0 ? 0.0 : PerfStats.CHAINED_IDLE_NANOS.sum() * 100.0 / jobNanos));
        send(sender, String.format(
                "&e分段: &f拆開補做 %d 次 &7| &f預估超時延後 %d 次 &7| &f空轉略過補做 %d tick",
                ChainedBusDrainer.splitJobs.sum(),
                ChainedBusDrainer.deferred.sum(),
                ChainedBusDrainer.idleOwedSkipped.sum()));
        send(sender, String.format(
                "&e已執行: &f%d &7| &e合併補做: &f%d &7| &c放棄的 tick: &f%d &7| &c錯誤: &f%d",
                ChainedBusDrainer.processed.sum(),
                ChainedBusDrainer.coalesced.sum(),
                ChainedBusDrainer.droppedTicks.sum(),
                ChainedBusDrainer.errors.sum()));
        send(sender, String.format(
                "&e搬運量 (自重設起 %.1f 分鐘): &f匯出 %d (%.0f/分) &7| &f匯入 %d (%.0f/分)",
                minutes,
                PerfStats.CHAINED_EXPORTED.sum(),
                PerfStats.CHAINED_EXPORTED.sum() / minutes,
                PerfStats.CHAINED_IMPORTED.sum(),
                PerfStats.CHAINED_IMPORTED.sum() / minutes));
        send(sender, "&e寫入順序快取 (P1): &f" + ratio(PerfStats.PUSH_ORDER_HIT, PerfStats.PUSH_ORDER_BUILD));
        send(sender, String.format(
                "&7   重建原因: 拓撲 %d | 量子/桶/抽屜 %d | 元件 %d | 逾時 %d &7| 偵測到外部變動 %d | 放不下負快取命中 %d",
                PerfStats.PUSH_ORDER_REBUILD_TOPOLOGY.sum(),
                PerfStats.PUSH_ORDER_REBUILD_VOLATILE.sum(),
                PerfStats.PUSH_ORDER_REBUILD_CELL.sum(),
                PerfStats.PUSH_ORDER_REBUILD_AGE.sum(),
                PerfStats.PUSH_ORDER_VOLATILE_CHANGE.sum(),
                PerfStats.REJECT_CACHE_HIT.sum()));
        long rebuilds = PerfStats.STORAGE_SUMMARY_REBUILD.sum();
        send(sender, String.format(
                "&e網路存量彙總重建: &f%d 次 (%.0f/分, 平均 %.2f ms) &7| &f匯出沿用快照 %d 次",
                rebuilds,
                rebuilds / minutes,
                rebuilds == 0 ? 0.0 : PerfStats.STORAGE_SUMMARY_NANOS.sum() / 1e6 / rebuilds,
                PerfStats.STORAGE_SUMMARY_HINT_HIT.sum()));
        send(sender, String.format(
                "&e一體總線單方向閒置略過: &f匯出 %d &7| &f匯入 %d",
                PerfStats.IE_EXPORT_SKIPPED.sum(), PerfStats.IE_IMPORT_SKIPPED.sum()));
        send(sender, "&eItemKey 重用 (P2): &f" + ratio(PerfStats.KEY_REUSED, PerfStats.KEY_CREATED)
                + " &7| &e免建構比對: &f" + PerfStats.FAST_MATCH.sum()
                + (ItemKeyMatcher.isFastPathEnabled() ? "" : " &c(已停用, 見後台警告)"));
        send(sender, "&e匯出目標快取 (P3): &f" + ratio(PerfStats.TARGET_CACHE_HIT, PerfStats.TARGET_CACHE_RESOLVE));
        if (backlog59 >= 0 && backlog30 >= 0 && backlogNow > backlog30 && backlog30 > backlog59) {
            send(sender, "&c注意: 待處理數持續上升, 負載超出預算 —— 這不算優化成功。");
        }
        send(sender, "&6================================================");
        return true;
    }

    private static int parseInt(String s, int def) {
        try {
            return Math.max(1, Math.min(50, Integer.parseInt(s)));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** 依主執行緒總耗時排序, 列出最重的網路 (用來找出需要調整的玩家網路)。 */
    private static void sendNetworks(CommandSender sender, int top) {
        double minutes = Math.max(1e-9, (System.currentTimeMillis() - resetAtMillis) / 60000.0);
        java.util.Map<Object, long[]> stats = ChainedBusDrainer.networkStats();
        long totalNanos = 0;
        for (long[] v : stats.values()) totalNanos += v[0];
        List<java.util.Map.Entry<Object, long[]>> list = new java.util.ArrayList<>(stats.entrySet());
        list.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
        send(sender, String.format("&6===== 最耗時的鏈式總線網路 (自重設起 %.1f 分鐘, 共 %d 個網路) =====", minutes, list.size()));
        for (int i = 0; i < Math.min(top, list.size()); i++) {
            java.util.Map.Entry<Object, long[]> e = list.get(i);
            long[] v = e.getValue();
            String where = e.getKey() instanceof org.bukkit.Location l
                    ? l.getWorld().getName() + " " + l.getBlockX() + "," + l.getBlockY() + "," + l.getBlockZ()
                    : "(無網路)";
            send(sender, String.format(
                    "&e%d. &f%s &7| &f佔 %.1f%% &7| 執行 %.0f/分, 空轉 %.0f%% (耗時 %.0f%%) &7| 搬運 %.0f/分 &7| 平均 %.3f ms, 最長 %.2f ms",
                    i + 1,
                    where,
                    totalNanos == 0 ? 0.0 : v[0] * 100.0 / totalNanos,
                    v[1] / minutes,
                    v[1] == 0 ? 0.0 : v[3] * 100.0 / v[1],
                    v[0] == 0 || v.length < 6 ? 0.0 : v[5] * 100.0 / v[0],
                    v[2] / minutes,
                    v[1] == 0 ? 0.0 : v[0] / 1e6 / v[1],
                    v[4] / 1e6));
        }
        send(sender, "&7(座標為控制器位置; 可用 /ae perf reset 重新計算)");
    }

    /** 自重設以來最慢的單次工作 (每台總線只留最慢一筆), 用來直接找到要調整的總線。 */
    private static void sendSlow(CommandSender sender) {
        List<ChainedBusDrainer.SlowJob> list = ChainedBusDrainer.slowestJobs();
        send(sender, "&6===== 最慢的鏈式總線單次工作 (>= 1 ms, 自重設起) =====");
        if (list.isEmpty()) {
            send(sender, "&7沒有超過 1 ms 的工作");
            return;
        }
        long now = System.currentTimeMillis();
        int i = 1;
        for (ChainedBusDrainer.SlowJob j : list) {
            org.bukkit.Location l = j.location;
            send(sender, String.format(
                    "&e%d. &f%.2f ms &7| &f%s %d,%d,%d &7| %s &7| 加速 x%d, 補做 %d/%d &7| 搬運 %d &7| %d 秒前",
                    i++,
                    j.nanos / 1e6,
                    l.getWorld() == null ? "?" : l.getWorld().getName(),
                    l.getBlockX(),
                    l.getBlockY(),
                    l.getBlockZ(),
                    j.type.contains("Export") ? "匯出" : "匯入",
                    j.multiplier,
                    j.units,
                    j.owed,
                    j.moved,
                    (now - j.time) / 1000));
        }
        send(sender, "&7(座標為總線本身; 偶發的單筆可能是 GC 暫停, 同一台反覆出現才是問題)");
    }

    private static String fmt(int v) {
        return v < 0 ? "0" : String.valueOf(v);
    }

    private static String ratio(LongAdder hit, LongAdder miss) {
        long h = hit.sum();
        long m = miss.sum();
        long total = h + m;
        if (total == 0) return "無資料";
        return String.format("命中 %.1f%% (%d / %d)", h * 100.0 / total, h, total);
    }

    private static void send(CommandSender sender, String msg) {
        sender.sendMessage(CMIChatColor.translate(msg));
    }

    @Override
    @Nullable public List<String> onTabComplete(
            @Nonnull CommandSender sender, @Nonnull Command command, @Nonnull String s, @Nonnull String[] args) {
        return args.length == 2 ? List.of("reset", "net", "slow") : List.of();
    }
}
