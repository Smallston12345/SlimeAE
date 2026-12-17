package me.ddggdd135.slimeae.core.slimefun.buses;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import java.util.HashMap;
import java.util.Map;
import javax.annotation.Nonnull;
import me.ddggdd135.slimeae.api.abstracts.BusTickContext;
import me.ddggdd135.slimeae.api.abstracts.MEChainedBus;
import me.ddggdd135.slimeae.api.operations.ExportOperation;
import me.ddggdd135.slimeae.api.operations.ImportOperation;
import me.ddggdd135.slimeae.utils.PerfStats;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

public class MEChainedIEBus extends MEChainedExportBus {
    public MEChainedIEBus(ItemGroup itemGroup, SlimefunItemStack item, RecipeType recipeType, ItemStack[] recipe) {
        super(itemGroup, item, recipeType, recipe);
    }

    /**
     * 一體總線兩個方向各自的閒置降頻 (只在主執行緒使用)。
     *
     * <p>原本整台總線只要任一方向有搬到東西就不會降頻, 例如匯入一直有貨、匯出端長期缺貨時,
     * 匯出那一半每次都白做 (要彙總網路存量、掃描目標空間)。改成兩個方向各自計算連續空轉次數,
     * 空轉的那一方向暫停一段時間 (上限與 chained-bus.idle-backoff-max-ticks 相同),
     * 另一方向照常執行; 先匯出後匯入的順序不變。暫停只會讓「沒事可做」的方向晚一點發現新工作, 不會遺失物品。
     */
    private static final class DirectionIdle {
        int exportStreak;
        int exportSkipUntil;
        int importStreak;
        int importSkipUntil;
    }

    private static final Map<Location, DirectionIdle> IDLE = new HashMap<>();

    private static int backoffTicks(int streak) {
        int max = MEChainedBus.getIdleBackoffMaxTicks();
        if (max <= 0 || streak < 2) return 0;
        int shift = Math.min(10, streak - 2);
        return (int) Math.min((long) max, 5L << shift);
    }

    @Override
    public void onMEBusTick(
            @Nonnull Block block, @Nonnull SlimefunItem item, @Nonnull SlimefunBlockData data, BusTickContext context) {
        if (!Bukkit.isPrimaryThread()) {
            ExportOperation.executeChained(context, block, this);
            ImportOperation.executeChained(context, true, false);
            return;
        }
        Location loc = block.getLocation();
        int tick = Bukkit.getCurrentTick();
        if (IDLE.size() > 100_000) IDLE.clear();
        DirectionIdle st = IDLE.computeIfAbsent(loc, k -> new DirectionIdle());

        if (tick >= st.exportSkipUntil || tick < st.exportSkipUntil - 4096) {
            long before = PerfStats.CHAINED_EXPORTED.sum();
            ExportOperation.executeChained(context, block, this);
            if (PerfStats.CHAINED_EXPORTED.sum() > before) {
                st.exportStreak = 0;
            } else {
                st.exportStreak++;
                st.exportSkipUntil = tick + backoffTicks(st.exportStreak);
            }
        } else {
            PerfStats.IE_EXPORT_SKIPPED.increment();
        }

        if (tick >= st.importSkipUntil || tick < st.importSkipUntil - 4096) {
            long before = PerfStats.CHAINED_IMPORTED.sum();
            ImportOperation.executeChained(context, true, false);
            if (PerfStats.CHAINED_IMPORTED.sum() > before) {
                st.importStreak = 0;
            } else {
                st.importStreak++;
                st.importSkipUntil = tick + backoffTicks(st.importStreak);
            }
        } else {
            PerfStats.IE_IMPORT_SKIPPED.increment();
        }
    }

    /** 總線被破壞時清掉紀錄 */
    public static void forgetIdle(@Nonnull Location location) {
        if (Bukkit.isPrimaryThread()) IDLE.remove(location);
    }
}
