package me.ddggdd135.slimeae.core.listeners;

import io.github.thebusybiscuit.slimefun4.api.events.SlimefunBlockBreakEvent;
import io.github.thebusybiscuit.slimefun4.api.events.SlimefunBlockPlaceEvent;
import me.ddggdd135.slimeae.api.operations.ExportOperation;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * 任何 Slimefun 方塊被放置或破壞時, 讓鏈式匯出總線的目標快取失效 (P3)。
 * 只遞增該方塊所在區塊的版本號 (只影響鏈線經過該區塊的總線), 成本可忽略; 真正的重新解析延後到下次該總線執行時才做。
 */
public class ChainedBusCacheListener implements Listener {
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlace(SlimefunBlockPlaceEvent e) {
        ExportOperation.onSlimefunBlockChanged(e.getBlockPlaced().getLocation());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onBreak(SlimefunBlockBreakEvent e) {
        ExportOperation.onSlimefunBlockChanged(e.getBlockBroken().getLocation());
    }
}
