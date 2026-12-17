package me.ddggdd135.slimeae.core.listeners;

import java.util.List;
import me.ddggdd135.slimeae.core.generations.LazyOres;
import me.ddggdd135.slimeae.core.generations.OreGenerator;
import me.ddggdd135.slimeae.core.generations.SlimefunBlockPopulator;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityExplodeEvent;

/**
 * 延遲礦石: 在任何人處理事件之前 (LOWEST), 把「尚未建立資料的礦石」補建成 Slimefun 方塊,
 * 之後 Slimefun 與 SlimeAE 的掉落流程看到的就和原本完全一樣。
 */
public class LazyOreListener implements Listener {
    private static List<OreGenerator> ores() {
        return SlimefunBlockPopulator.getGenerators();
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        LazyOres.materializeIfMarked(e.getBlock(), ores());
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        List<OreGenerator> ores = ores();
        for (Block b : e.blockList()) LazyOres.materializeIfMarked(b, ores);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        List<OreGenerator> ores = ores();
        for (Block b : e.blockList()) LazyOres.materializeIfMarked(b, ores);
    }

    // Slimefun 方塊不能被活塞推動; 尚未建立資料的礦石比照辦理 (否則標記會和方塊分離)
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        List<OreGenerator> ores = ores();
        for (Block b : e.getBlocks()) {
            if (LazyOres.isMarked(b, ores)) {
                e.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        List<OreGenerator> ores = ores();
        for (Block b : e.getBlocks()) {
            if (LazyOres.isMarked(b, ores)) {
                e.setCancelled(true);
                return;
            }
        }
    }
}
