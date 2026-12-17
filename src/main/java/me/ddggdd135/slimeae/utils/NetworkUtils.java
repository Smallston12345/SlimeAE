package me.ddggdd135.slimeae.utils;

import static me.ddggdd135.slimeae.api.interfaces.IMEObject.Valid_Faces;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.Stack;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.guguslimefunlib.api.ItemHashMap;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.api.autocraft.AutoCraftingTask;
import me.ddggdd135.slimeae.api.autocraft.CraftingRecipe;
import me.ddggdd135.slimeae.api.exceptions.NoEnoughMaterialsException;
import me.ddggdd135.slimeae.api.interfaces.*;
import me.ddggdd135.slimeae.core.NetworkInfo;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.inventory.ItemStack;

public class NetworkUtils {
    private static boolean loadNetworkObject(@Nonnull Location location) {
        if (!location.isChunkLoaded()) return false;
        SlimefunBlockData blockData = StorageCacheUtils.getBlock(location);
        if (blockData == null) {
            removeNetworkObject(location);
            return false;
        }
        SlimefunItem slimefunItem = SlimefunItem.getById(blockData.getSfId());
        if (!(slimefunItem instanceof IMEObject imeObject)) {
            removeNetworkObject(location);
            return false;
        }
        SlimeAEPlugin.getNetworkData().AllNetworkBlocks.put(location, imeObject);
        if (slimefunItem instanceof IMEController controller) {
            SlimeAEPlugin.getNetworkData().AllControllers.put(location, controller);
        } else {
            SlimeAEPlugin.getNetworkData().AllControllers.remove(location);
        }
        if (slimefunItem instanceof IMEStorageObject storageObject) {
            SlimeAEPlugin.getNetworkData().AllStorageObjects.put(location, storageObject);
        } else {
            SlimeAEPlugin.getNetworkData().AllStorageObjects.remove(location);
        }
        if (slimefunItem instanceof IMECraftHolder craftHolder) {
            SlimeAEPlugin.getNetworkData().AllCraftHolders.put(location, craftHolder);
        } else {
            SlimeAEPlugin.getNetworkData().AllCraftHolders.remove(location);
        }
        return true;
    }

    /** 以程式放置 ME 方塊後 (例如 /ae bench), 手動登記到網路資料中。 */
    public static boolean registerNetworkObject(@Nonnull Location location) {
        return loadNetworkObject(location);
    }

    /** 以程式移除 ME 方塊後, 從網路資料中移除。 */
    public static void unregisterNetworkObject(@Nonnull Location location) {
        removeNetworkObject(location);
    }

    private static void removeNetworkObject(@Nonnull Location location) {
        SlimeAEPlugin.getNetworkData().AllNetworkBlocks.remove(location);
        SlimeAEPlugin.getNetworkData().AllControllers.remove(location);
        SlimeAEPlugin.getNetworkData().AllStorageObjects.remove(location);
        SlimeAEPlugin.getNetworkData().AllCraftHolders.remove(location);
    }

    public static void scan(Block block, Set<Location> blocks) {
        Stack<Location> stack = new Stack<>();
        stack.push(block.getLocation());
        while (!stack.empty()) {
            Location next = stack.pop();
            for (BlockFace blockFace : Valid_Faces) {
                Location testLocation = next.clone().add(blockFace.getDirection());
                if (blocks.contains(testLocation)) continue;
                if (SlimeAEPlugin.getNetworkData().AllNetworkBlocks.containsKey(testLocation)) {
                    if (!loadNetworkObject(testLocation)) continue;
                    blocks.add(testLocation);
                    stack.push(testLocation);
                } else {
                    if (loadNetworkObject(testLocation)) {
                        blocks.add(testLocation);
                        stack.push(testLocation);
                    }
                }
            }
        }
    }

    public static Set<Location> scan(Block block) {
        Set<Location> result = new HashSet<>();
        scan(block, result);
        return result;
    }

    @Nullable public static NetworkInfo findNetworkByBFS(Location start) {
        Set<Location> visited = new HashSet<>();
        Stack<Location> stack = new Stack<>();
        stack.push(start);
        visited.add(start);
        while (!stack.empty()) {
            Location next = stack.pop();
            for (BlockFace blockFace : Valid_Faces) {
                Location testLocation = next.clone().add(blockFace.getDirection());
                if (visited.contains(testLocation)) continue;
                if (!SlimeAEPlugin.getNetworkData().AllNetworkBlocks.containsKey(testLocation)) continue;
                if (!loadNetworkObject(testLocation)) continue;
                visited.add(testLocation);
                NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(testLocation);
                if (info != null) return info;
                stack.push(testLocation);
            }
        }
        return null;
    }

    /**
     * 自動合成觸發失敗時, 原本的實作在六條分支上全部靜默返回(其中一條還是空的 catch),
     * 所以「什麼都沒發生」是這個系統唯一的失敗表現方式, 完全無法診斷。
     *
     * <p>這裡把每條放棄的分支都記下原因。輸出全部進 {@link AutoCraftLog} 的獨立檔案
     * (plugins/SlimeAEPlugin/logs/autocraft-0.log), 不進主控台, 所以不需要 debug 開關;
     * 同一個(網路, 物品, 原因)在冷卻時間內只寫一次, 避免檔案被洗爆。
     *
     * <p>真正的例外額外在主控台留一行 WARNING, 因為那很罕見而且通常代表真的壞了。
     */
    public static void doCraft(@Nonnull NetworkInfo networkInfo, @Nonnull ItemStack itemStack, long amount) {
        // 檢查是否已有相同的合成任務
        boolean hasExistingTask = false;
        for (AutoCraftingTask task : networkInfo.getAutoCraftingSessions()) {
            // 檢查配方的所有輸出物品
            for (ItemStack output : task.getRecipe().getOutput()) {
                if (SlimefunUtils.isItemSimilar(output, itemStack, true, false)) {
                    hasExistingTask = true;
                    break;
                }
            }
            if (hasExistingTask) break;
        }

        if (hasExistingTask) {
            logCraftSkipped(networkInfo, itemStack, amount, "EXISTING", () -> "已有相同輸出的任務(可能是卡住沒被清掉的舊任務)");
            return;
        }

        int sessions = networkInfo.getAutoCraftingSessions().size();
        int maxSessions = NetworkInfo.getMaxCraftingSessions();
        if (sessions >= maxSessions) {
            logCraftSkipped(networkInfo, itemStack, amount, "FULL", () -> "任務數已滿 " + sessions + "/" + maxSessions);
            return;
        }

        // 最近才失敗過(沒配方 / 材料不足)的物品, 冷卻期間內不重算。
        // 建立 AutoCraftingTask 會遞迴計算整棵合成樹, 做不出來的物品原本每隔幾秒就被重算一次, 很吃效能。
        CraftBackoffKey backoffKey = backoffKey(networkInfo, itemStack);
        if (isBackingOff(backoffKey)) return;

        CraftingRecipe recipe = networkInfo.getRecipeFor(itemStack);
        if (recipe == null) {
            backoff(backoffKey, NO_RECIPE_BACKOFF_MS);
            logCraftSkipped(
                    networkInfo, itemStack, amount, "NO_RECIPE", () -> "網路中找不到對應的合成配方(樣板遺失或輸出不完全相同)");
            return;
        }

        // 檢查配方輸出是否包含目標物品
        boolean hasMatchingOutput = false;
        int onceAmount = 1;
        for (ItemStack output : recipe.getOutput()) {
            if (SlimefunUtils.isItemSimilar(output, itemStack, true, false)) {
                hasMatchingOutput = true;
                onceAmount = output.getAmount();
                break;
            }
        }

        if (!hasMatchingOutput) {
            backoff(backoffKey, NO_RECIPE_BACKOFF_MS);
            logCraftSkipped(networkInfo, itemStack, amount, "NO_OUTPUT", () -> "找到配方但輸出與目標物品不匹配");
            return;
        }

        try {
            // 創建並啓動新的合成任務
            AutoCraftingTask task = new AutoCraftingTask(networkInfo, recipe, amount / onceAmount);
            if (!task.start()) {
                task.dispose();
                backoff(backoffKey, NO_MATERIALS_BACKOFF_MS);
                logCraftSkipped(
                        networkInfo, itemStack, amount, "START_FALSE", () -> "任務 start() 回傳 false(通常是材料不足)");
            }
        } catch (NoEnoughMaterialsException e) {
            backoff(backoffKey, NO_MATERIALS_BACKOFF_MS);
            // 材料不足是預期中的狀況(玩家還沒備料), 不該用 WARNING 洗版, 但缺什麼必須說清楚
            logCraftSkipped(
                    networkInfo,
                    itemStack,
                    amount,
                    "NO_MATERIALS",
                    () -> "材料不足, 還缺: " + describeMissing(e.getMissingMaterials()));
        } catch (Exception e) {
            // 真正的例外同樣去重, 避免一個壞掉的配方洗爆檔案
            if (shouldLog(networkInfo, itemStack, "EX:" + e.getClass().getName())) {
                String desc = "自動合成任務建立失敗: " + describe(networkInfo, itemStack, amount);
                AutoCraftLog.write(desc, e);
                // 這種是真的壞了, 主控台也留一行, 但堆疊只寫進檔案
                SlimeAEPlugin.getInstance().getLogger().log(Level.WARNING, desc + " (詳見 " + AutoCraftLog.path() + ")");
            }
        }
    }

    // ---- 自動合成失敗冷卻 ----
    // 材料不足: 20 秒後再試 (備料進來後最多晚 20 秒開始合成)
    private static final long NO_MATERIALS_BACKOFF_MS = 20 * 1000L;
    // 找不到配方: 30 秒後再試 (新放入樣板後最多晚 30 秒生效)
    private static final long NO_RECIPE_BACKOFF_MS = 30 * 1000L;

    private record CraftBackoffKey(String controller, ItemKey item) {}

    private static final Map<CraftBackoffKey, Long> CRAFT_BACKOFF_UNTIL = new ConcurrentHashMap<>();

    @Nonnull
    private static CraftBackoffKey backoffKey(@Nonnull NetworkInfo networkInfo, @Nonnull ItemStack itemStack) {
        Location c = networkInfo.getController();
        String controller = (c.getWorld() == null ? "?" : c.getWorld().getName()) + "," + c.getBlockX() + ","
                + c.getBlockY() + "," + c.getBlockZ();
        return new CraftBackoffKey(controller, new ItemKey(itemStack.asOne()));
    }

    private static boolean isBackingOff(@Nonnull CraftBackoffKey key) {
        Long until = CRAFT_BACKOFF_UNTIL.get(key);
        if (until == null) return false;
        if (System.currentTimeMillis() < until) return true;
        CRAFT_BACKOFF_UNTIL.remove(key, until);
        return false;
    }

    private static void backoff(@Nonnull CraftBackoffKey key, long durationMs) {
        if (CRAFT_BACKOFF_UNTIL.size() > 5000) CRAFT_BACKOFF_UNTIL.clear(); // 保險, 避免無限成長
        CRAFT_BACKOFF_UNTIL.put(key, System.currentTimeMillis() + durationMs);
    }

    /** 清除所有自動合成失敗冷卻 (例如玩家剛放入新樣板時可呼叫)。 */
    public static void clearCraftBackoff() {
        CRAFT_BACKOFF_UNTIL.clear();
    }

    /** 同一個(網路, 物品, 原因類別)在冷卻時間內只記錄一次, 否則一個做不出來的配方會每 13 秒洗一行。 */
    private static final long LOG_COOLDOWN_MS = 5 * 60 * 1000L;

    private record LogState(long at) {}

    private static final Map<String, LogState> LOG_STATE = new ConcurrentHashMap<>();

    private static boolean shouldLog(
            @Nonnull NetworkInfo networkInfo, @Nonnull ItemStack itemStack, @Nonnull String reasonKey) {
        Location controller = networkInfo.getController();
        // 用 Material 而不是 Slimefun ID 當 key, 因為取 ID 要讀 NBT, 不值得為了去重每次都做
        String key = controller.getBlockX() + "," + controller.getBlockY() + "," + controller.getBlockZ() + "|"
                + itemStack.getType().name() + "|" + reasonKey;

        long now = System.currentTimeMillis();
        LogState prev = LOG_STATE.get(key);
        if (prev != null && now - prev.at() < LOG_COOLDOWN_MS) return false;

        if (LOG_STATE.size() > 2000) LOG_STATE.clear(); // 保險, 避免無限成長
        LOG_STATE.put(key, new LogState(now));
        return true;
    }

    private static void logCraftSkipped(
            @Nonnull NetworkInfo networkInfo,
            @Nonnull ItemStack itemStack,
            long amount,
            @Nonnull String reasonKey,
            @Nonnull Supplier<String> reason) {
        if (!shouldLog(networkInfo, itemStack, reasonKey)) return;
        // reason 是 Supplier: 被冷卻擋掉時不會付出組字串的代價
        AutoCraftLog.write("跳過 " + describe(networkInfo, itemStack, amount) + " —— " + reason.get());
    }

    @Nonnull
    private static String describe(@Nonnull NetworkInfo networkInfo, @Nonnull ItemStack itemStack, long amount) {
        Location controller = networkInfo.getController();
        String where = controller.getWorld() == null
                ? "?"
                : controller.getWorld().getName() + " " + controller.getBlockX() + "," + controller.getBlockY() + ","
                        + controller.getBlockZ();
        return describeItem(itemStack) + " x" + amount + " @ 控制器 " + where;
    }

    /**
     * Slimefun 物品絕大多數的 Material 都是 PLAYER_HEAD, 直接印 getType() 等於什麼都沒說。
     * 有 Slimefun ID 就印 ID。
     */
    @Nonnull
    private static String describeItem(@Nullable ItemStack itemStack) {
        if (itemStack == null) return "null";
        String id = ItemUtils.getSlimefunId(itemStack);
        return id != null ? id : itemStack.getType().name();
    }

    /** NoEnoughMaterialsException 身上帶著缺料明細, 這是判斷「真的沒料」還是「看不到料」的唯一依據。 */
    @Nonnull
    private static String describeMissing(@Nonnull ItemHashMap<Long> missing) {
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (Map.Entry<ItemKey, Long> entry : missing.keyEntrySet()) {
            if (shown >= 8) {
                sb.append(", ...");
                break;
            }
            if (shown > 0) sb.append(", ");
            sb.append(describeItem(entry.getKey().getItemStack())).append(" x").append(entry.getValue());
            shown++;
        }
        return sb.length() == 0 ? "(例外未提供明細)" : sb.toString();
    }
}
