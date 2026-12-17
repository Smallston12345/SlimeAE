package me.ddggdd135.slimeae.core.slimefun.buses;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import javax.annotation.Nonnull;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.api.abstracts.BusTickContext;
import me.ddggdd135.slimeae.api.abstracts.MEChainedBus;
import me.ddggdd135.slimeae.api.operations.ImportOperation;
import me.ddggdd135.slimeae.core.NetworkInfo;
import me.ddggdd135.slimeae.tasks.ChainedBusDrainer;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

public class MEChainedImportBus extends MEChainedBus {
    private static final ChainedBusDrainer DRAINER = new ChainedBusDrainer("MEChainedImportBus", MEChainedImportBus::processPending);

    @Override
    public boolean isSynchronized() {
        return false;
    }

    public MEChainedImportBus(ItemGroup itemGroup, SlimefunItemStack item, RecipeType recipeType, ItemStack[] recipe) {
        super(itemGroup, item, recipeType, recipe);
    }

    @Override
    public void onNetworkUpdate(Block block, NetworkInfo networkInfo) {}

    @Override
    public void onNetworkTimeConsumingTick(Block block, NetworkInfo networkInfo) {
        if (!MEChainedImportBus.isAsync()) {
            return;
        }

        DRAINER.enqueue(block.getLocation(), networkInfo);
    }

    @Override
    public void onMEBusTick(
            @Nonnull Block block, @Nonnull SlimefunItem item, @Nonnull SlimefunBlockData data, BusTickContext context) {
        ImportOperation.executeChained(context, true, false);
    }

    private static void processPending(Location location, int owedTicks) {
        SlimefunBlockData data = StorageCacheUtils.getBlock(location);
        if (data == null) {
            return;
        }

        SlimefunItem item = SlimefunItem.getById(data.getSfId());
        if (!(item instanceof MEChainedImportBus bus)) {
            return;
        }

        BlockMenu blockMenu = data.getBlockMenu();
        if (blockMenu == null) {
            return;
        }

        NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(location);
        if (info == null) {
            return;
        }

        Block block = location.getBlock();
        // 排隊期間累積的 tick 一併補做 (P4), 讓每分鐘搬運量不因分攤而下降
        int accel = bus.computeAccelerationMultiplier(block, bus, data);
        ChainedBusDrainer.noteMultiplier(accel);
        int totalMultiplier = accel * Math.max(1, owedTicks);
        BusTickContext context = new BusTickContext.Builder()
                .block(block)
                .blockMenu(blockMenu)
                .networkInfo(info)
                .direction(bus.getDirection(blockMenu))
                .chainDistance(bus.getDistance(location))
                .tickMultiplier(totalMultiplier)
                .build();
        bus.onMEBusTick(block, bus, data, context);
    }
}
