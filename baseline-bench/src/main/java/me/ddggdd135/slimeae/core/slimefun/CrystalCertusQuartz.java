package me.ddggdd135.slimeae.core.slimefun;

import io.github.thebusybiscuit.slimefun4.api.geo.GEOResource;
import javax.annotation.Nonnull;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * 賽特斯石英水晶資源生成器
 * 實現了 GEOResource 接口以支持 GEO Miner 挖掘
 */
public class CrystalCertusQuartz implements GEOResource {

    private final NamespacedKey key;
    private final ItemStack item;

    /**
     * 構造一個新的賽特斯石英水晶資源生成器
     *
     * @param plugin 插件實例
     * @param item 賽特斯石英水晶物品
     */
    public CrystalCertusQuartz(Plugin plugin, ItemStack item) {
        this.key = new NamespacedKey(plugin, "crystal_certus_quartz");
        this.item = item;
    }

    /**
     * 獲取資源的唯一標識符
     * @return 資源的 NamespacedKey
     */
    @Override
    @Nonnull
    public NamespacedKey getKey() {
        return key;
    }

    /**
     * 獲取資源對應的物品
     * @return 資源物品的副本
     */
    @Override
    @Nonnull
    public ItemStack getItem() {
        return item.clone();
    }

    /**
     * 獲取資源的顯示名稱
     * @return 資源名稱
     */
    @Override
    @Nonnull
    public String getName() {
        return "賽特斯石英水晶";
    }

    /**
     * 檢查是否可以通過 GEO Miner 獲得
     * @return 是否可以通過 GEO Miner 獲得
     */
    @Override
    public boolean isObtainableFromGEOMiner() {
        return true;
    }

    /**
     * 獲取在指定環境和生物羣系中的默認生成量
     *
     * @param environment 世界環境類型
     * @param biome 生物羣系
     * @return 默認生成量
     */
    @Override
    public int getDefaultSupply(@Nonnull World.Environment environment, @Nonnull Biome biome) {
        if (environment == World.Environment.NORMAL) {
            return 5;
        } else {
            return 0;
        }
    }

    /**
     * 獲取生成量的最大偏差值
     * @return 最大偏差值
     */
    @Override
    public int getMaxDeviation() {
        return 3;
    }
}
