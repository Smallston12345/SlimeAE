package me.ddggdd135.slimeae.core.generations;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import javax.annotation.Nonnull;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import org.bukkit.Chunk;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * 延遲建立礦石的 Slimefun 方塊資料。
 *
 * <p>原本世界生成時, 每一顆礦石都會立刻呼叫 Slimefun 的 createBlock。Slimefun 的 saveNewBlock
 * 每建立一個方塊都會掃描「全部待寫入的延遲存檔」(同步鎖 + 全表 removeIf), 待寫入量一大
 * (伺服器上機器越多越大), 生成新區塊時就會卡住主執行緒 (實測可佔主執行緒近一半)。
 *
 * <p>改為: 生成時只放置礦石外觀方塊, 並把位置記在「區塊的 PersistentDataContainer」;
 * 玩家真正挖到 (或爆炸波及) 時, 才在事件最前面建立 Slimefun 方塊資料, 之後的掉落流程
 * 與原本完全相同。絕大多數礦石一輩子不會被挖, 也就永遠不需要建立資料。
 */
public final class LazyOres {
    private static volatile boolean enabled = true;

    private LazyOres() {}

    public static void reloadConfig() {
        enabled = SlimeAEPlugin.getInstance().getConfig().getBoolean("world-gen.lazy-ore-data", true);
    }

    public static boolean isEnabled() {
        return enabled;
    }

    @Nonnull
    private static NamespacedKey key(@Nonnull String sfId) {
        return new NamespacedKey(SlimeAEPlugin.getInstance(), "lazy_ore_" + sfId.toLowerCase(Locale.ROOT));
    }

    /** 區塊內座標壓縮: y 16 位 (含偏移) + x 4 位 + z 4 位 */
    static int pack(int x, int y, int z) {
        return ((y + 4096) << 8) | ((x & 15) << 4) | (z & 15);
    }

    /** 生成時呼叫: 記錄這個區塊裡尚未建立資料的礦石位置。 */
    static void mark(@Nonnull Chunk chunk, @Nonnull String sfId, @Nonnull int[] packed, int count) {
        if (count <= 0) return;
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        NamespacedKey k = key(sfId);
        int[] old = pdc.get(k, PersistentDataType.INTEGER_ARRAY);
        int[] merged;
        if (old == null || old.length == 0) {
            merged = Arrays.copyOf(packed, count);
        } else {
            merged = Arrays.copyOf(old, old.length + count);
            System.arraycopy(packed, 0, merged, old.length, count);
        }
        pdc.set(k, PersistentDataType.INTEGER_ARRAY, merged);
    }

    /**
     * 若此方塊是「尚未建立資料的礦石」, 立刻建立 Slimefun 方塊資料並移除標記。
     *
     * @return 是否建立了資料
     */
    public static boolean materializeIfMarked(@Nonnull Block block, @Nonnull Collection<OreGenerator> ores) {
        if (ores.isEmpty()) return false;
        Chunk chunk = block.getChunk();
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        int p = pack(block.getX(), block.getY(), block.getZ());
        for (OreGenerator ore : ores) {
            if (block.getType() != ore.getMaterial()) continue;
            NamespacedKey k = key(ore.getSlimefunId());
            int[] arr = pdc.get(k, PersistentDataType.INTEGER_ARRAY);
            if (arr == null) continue;
            int idx = -1;
            for (int i = 0; i < arr.length; i++) {
                if (arr[i] == p) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) continue;

            // 移除標記 (先移除, 避免重複建立)
            if (arr.length == 1) {
                pdc.remove(k);
            } else {
                int[] n = new int[arr.length - 1];
                System.arraycopy(arr, 0, n, 0, idx);
                System.arraycopy(arr, idx + 1, n, idx, arr.length - idx - 1);
                pdc.set(k, PersistentDataType.INTEGER_ARRAY, n);
            }
            if (StorageCacheUtils.getBlock(block.getLocation()) != null) return false; // 已經有資料
            Slimefun.getDatabaseManager().getBlockDataController().createBlock(block.getLocation(), ore.getSlimefunId());
            return true;
        }
        return false;
    }

    /** 此方塊是否為尚未建立資料的礦石 (不修改任何東西)。 */
    public static boolean isMarked(@Nonnull Block block, @Nonnull Collection<OreGenerator> ores) {
        if (ores.isEmpty()) return false;
        int p = pack(block.getX(), block.getY(), block.getZ());
        PersistentDataContainer pdc = null;
        for (OreGenerator ore : ores) {
            if (block.getType() != ore.getMaterial()) continue;
            if (pdc == null) pdc = block.getChunk().getPersistentDataContainer();
            int[] arr = pdc.get(key(ore.getSlimefunId()), PersistentDataType.INTEGER_ARRAY);
            if (arr == null) continue;
            for (int v : arr) if (v == p) return true;
        }
        return false;
    }
}
