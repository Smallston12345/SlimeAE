package me.ddggdd135.slimeae.core.generations;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Random;
import javax.annotation.Nonnull;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.inventory.ItemStack;

/**
 * 礦物生成器類,用於在世界中生成自定義礦物
 */
public class OreGenerator extends BlockPopulator {
    private final ItemStack item;
    private final String slimefunId;
    private final Material material;
    private final int size;
    private final int height;

    /**
     * 構造一個新的礦物生成器
     *
     * @param itemStack 要生成的礦物物品
     * @param size 礦脈大小
     * @param height 生成的最大高度
     */
    public OreGenerator(ItemStack itemStack, int size, int height) {
        item = itemStack;
        SlimefunItem sf = SlimefunItem.getByItem(itemStack);
        this.slimefunId = sf == null ? null : sf.getId();
        this.material = itemStack.getType();
        this.size = size;
        this.height = height;
    }

    public String getSlimefunId() {
        return slimefunId;
    }

    public Material getMaterial() {
        return material;
    }

    /**
     * 在指定區塊中生成礦物
     *
     * @param world 目標世界
     * @param random 隨機數生成器
     * @param source 目標區塊
     */
    @Override
    public void populate(@Nonnull World world, @Nonnull Random random, @Nonnull Chunk source) {
        int chunkX = source.getX();
        int chunkZ = source.getZ();
        int[] lazy = new int[5 * Math.max(3, size)];
        int[] lazyCount = {0};
        for (int i = 0; i < 5; i++) { // 生成5個礦脈
            int centerX = (chunkX << 4) + random.nextInt(16);
            int centerY = random.nextInt(height);
            int centerZ = (chunkZ << 4) + random.nextInt(16);

            generateVein(world, random, centerX, centerY, centerZ, source, lazy, lazyCount);
        }
        if (lazyCount[0] > 0 && slimefunId != null) {
            try {
                LazyOres.mark(source, slimefunId, lazy, lazyCount[0]);
            } catch (Exception e) {
                // 無法寫入區塊資料: 退回原本的做法, 立刻建立 Slimefun 方塊資料 (正確但較慢)
                BlockDataController controller = Slimefun.getDatabaseManager().getBlockDataController();
                for (int i = 0; i < lazyCount[0]; i++) {
                    int v = lazy[i];
                    int y = (v >>> 8) - 4096;
                    int x = (chunkX << 4) | ((v >>> 4) & 15);
                    int z = (chunkZ << 4) | (v & 15);
                    controller.createBlock(new Location(world, x, y, z), slimefunId);
                }
            }
        }
    }

    private void generateVein(
            World world, Random random, int centerX, int centerY, int centerZ, Chunk chunk, int[] lazy, int[] lazyCount) {
        int x = centerX;
        int y = centerY;
        int z = centerZ;
        int size = random.nextInt(3, this.size);
        int chunkX = chunk.getX() << 4; // 將Chunk的座標左移4位，相當於乘以16
        int chunkZ = chunk.getZ() << 4; // 將Chunk的座標左移4位，相當於乘以16
        for (int i = 0; i < size; i++) {
            int r = random.nextInt(0, 3);
            if (r == 0) {
                x++;
            } else if (r == 1) {
                y++;
            } else if (r == 2) {
                z++;
            }
            if (x >= chunkX && x < chunkX + 16 && z >= chunkZ && z < chunkZ + 16) {
                // 座標在指定的Chunk裏
                generateBlock(world, x, y, z, lazy, lazyCount);
            }
        }
    }

    private void generateBlock(World world, int x, int y, int z, int[] lazy, int[] lazyCount) {
        if (world.getType(x, y, z) != Material.STONE) return;
        if (slimefunId != null) {
            if (LazyOres.isEnabled() && lazyCount[0] < lazy.length) {
                // 只記錄位置, 等玩家挖到時才建立 Slimefun 方塊資料
                lazy[lazyCount[0]++] = LazyOres.pack(x, y, z);
            } else {
                BlockDataController controller = Slimefun.getDatabaseManager().getBlockDataController();
                controller.createBlock(new Location(world, x, y, z), slimefunId);
            }
        }

        world.getBlockAt(x, y, z).setType(material, false);
    }
}
