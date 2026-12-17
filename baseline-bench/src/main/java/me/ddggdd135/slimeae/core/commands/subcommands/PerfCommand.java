package me.ddggdd135.slimeae.core.commands.subcommands;

import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.guguslimefunlib.libraries.colors.CMIChatColor;
import me.ddggdd135.slimeae.api.SubCommand;
import me.ddggdd135.slimeae.api.abstracts.MEChainedBus;
import me.ddggdd135.slimeae.tasks.ChainedBusDrainer;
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
        return "/ae perf [reset]";
    }

    @Override
    public boolean onCommand(
            @Nonnull CommandSender sender, @Nonnull Command command, @Nonnull String s, @Nonnull String[] args) {
        if (!sender.hasPermission("slimeae.admin")) {
            sender.sendMessage(CMIChatColor.translate("&c你沒有權限使用這個命令"));
            return false;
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

        send(sender, "&6===== SlimeAE 效能 [舊版基準] (最近 60 秒) =====");
        send(sender, String.format(
                "&e鏈式總線主執行緒: &f平均 %.2f ms/tick &7| &fp95 %.2f &7| &f最大 %.2f &7(預算 %.1f ms)",
                w[0] / 1e6, w[2] / 1e6, w[1] / 1e6, MEChainedBus.getMaxNanosPerTick() / 1e6));
        send(sender, String.format(
                "&e待處理總線: &f%d &7(30 秒前 %s, 60 秒前 %s)", backlogNow, fmt(backlog30), fmt(backlog59)));
        send(sender, String.format(
                "&e已執行: &f%d &7| &c排隊中被略過的 tick: &f%d &7| &c錯誤: &f%d",
                ChainedBusDrainer.processed.sum(),
                ChainedBusDrainer.droppedTicks.sum(),
                ChainedBusDrainer.errors.sum()));
        send(sender, String.format(
                "&e搬運量 (自重設起 %.1f 分鐘): &f匯出 %d (%.0f/分) &7| &f匯入 %d (%.0f/分)",
                minutes,
                PerfStats.CHAINED_EXPORTED.sum(),
                PerfStats.CHAINED_EXPORTED.sum() / minutes,
                PerfStats.CHAINED_IMPORTED.sum(),
                PerfStats.CHAINED_IMPORTED.sum() / minutes));
        send(sender, "&7(舊版基準: 無 P1~P4 優化, 不顯示快取命中率)");
        if (backlog59 >= 0 && backlog30 >= 0 && backlogNow > backlog30 && backlog30 > backlog59) {
            send(sender, "&c注意: 待處理數持續上升, 負載超出預算 —— 這不算優化成功。");
        }
        send(sender, "&6================================================");
        return true;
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
        return args.length == 2 ? List.of("reset") : List.of();
    }
}
