package me.ddggdd135.slimeae.core.bench;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.BlockDataController;
import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Level;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.guguslimefunlib.api.ItemHashMap;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.api.abstracts.MEChainedBus;
import me.ddggdd135.slimeae.api.interfaces.ISettingSlotHolder;
import me.ddggdd135.slimeae.api.interfaces.IStorage;
import me.ddggdd135.slimeae.api.items.CellKeyEpochs;
import me.ddggdd135.slimeae.api.items.ItemInfo;
import me.ddggdd135.slimeae.api.items.MEStorageCellCache;
import me.ddggdd135.slimeae.api.items.StorageCollection;
import me.ddggdd135.slimeae.api.operations.ExportOperation;
import me.ddggdd135.slimeae.core.NetworkInfo;
import me.ddggdd135.slimeae.core.items.SlimeAEItems;
import me.ddggdd135.slimeae.core.slimefun.BenchBuffer;
import me.ddggdd135.slimeae.core.slimefun.MEDrive;
import me.ddggdd135.slimeae.core.slimefun.MEItemStorageCell;
import me.ddggdd135.slimeae.core.slimefun.buses.MEChainedExportBus;
import me.ddggdd135.slimeae.utils.ItemUtils;
import me.ddggdd135.slimeae.utils.NetworkUtils;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * /ae bench —— 一鍵在伺服器中搭建鏈式匯流排壓測場, 並核對物品總數。
 *
 * <p>每個測試網路的配置 (俯視, +X 向右, +Z 向下; 全部在同一高度):
 *
 * <pre>
 *   x: -2   -1    0    1   ...  N-1
 *   z=0  C    =    =    =   ...   =      C=控制器 (上方 -1,+1,0 為驅動器)  = 線纜
 *   z=1       =    E    E   ...   E      E=鏈式匯出 (朝 +Z)
 *   z=2..     =    B    B   ...   B      B=壓測緩衝箱 × 距離 D
 *   z=D+2     =    I    I   ...   I      I=鏈式匯入 (朝 -Z, 從同一排緩衝箱取回)
 *   z=D+3     =    =    =   ...   =
 * </pre>
 *
 * 匯出把 9 種測試物品送進緩衝箱, 匯入再把它們取回網路, 形成封閉迴圈:
 * 「網路存量 + 緩衝箱內容」必須永遠等於注入量, 否則就是物品遺失或複製。
 */
public final class BenchManager {
    public static final int TYPES = 9;
    private static final String FILE = "bench.yml";

    private BenchManager() {}

    // ------------------------------------------------------------------ 資料

    static final class Net {
        Location controller;
        Location drive;
        final List<Location> exportBuses = new ArrayList<>();
        final List<Location> importBuses = new ArrayList<>();
        final List<Location> buffers = new ArrayList<>();
        final List<Location> cables = new ArrayList<>();
        long[] baseline = new long[TYPES];
        boolean seeded;

        List<Location> allBlocks() {
            List<Location> all = new ArrayList<>();
            all.addAll(importBuses);
            all.addAll(exportBuses);
            all.addAll(buffers);
            all.addAll(cables);
            if (drive != null) all.add(drive);
            if (controller != null) all.add(controller);
            return all;
        }
    }

    static final class Site {
        int buses;
        int distance;
        int perSlot;
        boolean full;
        long builtAt;
        final List<Net> nets = new ArrayList<>();
        String worldName;
        final java.util.Set<Long> forcedChunks = new java.util.HashSet<>();
        /** 由壓測場自己設為強制載入的區塊 (原本就強制載入的不動) */
        final java.util.Set<Long> ownForced = new java.util.HashSet<>();
    }

    private static Site site;
    private static boolean loaded;

    // ------------------------------------------------------------------ 測試物品

    /** 9 種測試物品: 含「同材質不同名稱」「同材質只差自訂 NBT」與 Slimefun 物品, 用來驗證 NBT 區分。 */
    @Nonnull
    public static List<ItemStack> testItems() {
        List<ItemStack> items = new ArrayList<>();
        items.add(new ItemStack(Material.COBBLESTONE));

        ItemStack named = new ItemStack(Material.COBBLESTONE);
        ItemMeta nm = named.getItemMeta();
        nm.setDisplayName("§bSlimeAE Bench A");
        named.setItemMeta(nm);
        items.add(named);

        ItemStack pdc = new ItemStack(Material.COBBLESTONE);
        ItemMeta pm = pdc.getItemMeta();
        pm.getPersistentDataContainer()
                .set(new NamespacedKey(SlimeAEPlugin.getInstance(), "bench_variant"), PersistentDataType.INTEGER, 2);
        pdc.setItemMeta(pm);
        items.add(pdc);

        items.add(new ItemStack(Material.IRON_INGOT));
        items.add(new ItemStack(Material.DIAMOND));
        items.add(new ItemStack(Material.REDSTONE));
        items.add(new ItemStack(Material.OAK_LOG));
        items.add(new ItemStack(Material.GLASS));
        items.add(plainCopy(SlimeAEItems.CRYSTAL_CERTUS_QUARTZ));
        return items;
    }

    // ------------------------------------------------------------------ 搭建

    /**
     * @param perType 每種物品注入量; full = true 時忽略, 改為把元件剛好塞滿
     */
    public static void build(
            @Nonnull Location origin,
            int buses,
            int distance,
            int networks,
            long perType,
            boolean full,
            int perSlot,
            @Nonnull Consumer<String> out) {
        if (getSite() != null) {
            out.accept("&c已有一個壓測場, 請先 /ae bench clear");
            return;
        }
        World world = origin.getWorld();
        int ox = origin.getBlockX();
        int oy = origin.getBlockY();
        int oz = origin.getBlockZ();

        Site s = new Site();
        s.buses = buses;
        s.distance = distance;
        s.perSlot = perSlot;
        s.full = full;
        s.builtAt = System.currentTimeMillis();

        // 1. 規劃位置
        for (int k = 0; k < networks; k++) {
            Net n = new Net();
            // 方陣排列, 避免網路數多時拉成一長條超出視距
            int cols = (int) Math.ceil(Math.sqrt(networks));
            int bx = ox + 2 + (k % cols) * (buses + 4);
            int rowZ = oz + (k / cols) * (distance + 6);
            int oz0 = rowZ;
            n.controller = new Location(world, bx - 2, oy, oz0);
            n.drive = new Location(world, bx - 1, oy + 1, oz0);
            for (int x = -1; x < buses; x++) {
                n.cables.add(new Location(world, bx + x, oy, oz0));
                n.cables.add(new Location(world, bx + x, oy, oz0 + distance + 3));
            }
            for (int z = 1; z <= distance + 2; z++) n.cables.add(new Location(world, bx - 1, oy, oz0 + z));
            for (int i = 0; i < buses; i++) {
                n.exportBuses.add(new Location(world, bx + i, oy, oz0 + 1));
                for (int d = 0; d < distance; d++) n.buffers.add(new Location(world, bx + i, oy, oz0 + 2 + d));
                n.importBuses.add(new Location(world, bx + i, oy, oz0 + distance + 2));
            }
            s.nets.add(n);
        }

        // 1b. 強制載入涉及的所有區塊 (壓測期間保持載入, clear 時解除)
        for (Net n : s.nets) {
            for (Location l : n.allBlocks()) {
                long ck = (((long) (l.getBlockX() >> 4)) << 32) ^ ((l.getBlockZ() >> 4) & 0xffffffffL);
                if (s.forcedChunks.add(ck)) {
                    int cx = l.getBlockX() >> 4, cz = l.getBlockZ() >> 4;
                    if (!world.isChunkForceLoaded(cx, cz)) {
                        world.getChunkAt(cx, cz); // 同步載入
                        world.setChunkForceLoaded(cx, cz, true);
                        s.ownForced.add(ck);
                    }
                }
            }
        }
        s.worldName = world.getName();

        // 2. 檢查區域必須全是空氣且區塊已載入
        for (Net n : s.nets) {
            for (Location l : n.allBlocks()) {
                if (!world.isChunkLoaded(l.getBlockX() >> 4, l.getBlockZ() >> 4)) {
                    out.accept("&c區塊未載入: " + fmt(l));
                    releaseForced(s);
                    return;
                }
                if (!l.getBlock().getType().isAir() || StorageCacheUtils.getBlock(l) != null) {
                    out.accept("&c位置不是空的: " + fmt(l) + " (" + l.getBlock().getType() + "), 請換一塊空地 (建議飛到空中)");
                    releaseForced(s);
                    return;
                }
            }
        }

        // 3. 放置方塊
        for (Net n : s.nets) {
            place(n.controller, SlimeAEItems.ME_CONTROLLER);
            place(n.drive, SlimeAEItems.ME_DRIVE);
            for (Location l : n.cables) place(l, SlimeAEItems.ME_GLASS_CABLE);
            for (Location l : n.exportBuses) place(l, SlimeAEItems.ME_CHAINED_EXPORT_BUS);
            for (Location l : n.importBuses) place(l, SlimeAEItems.ME_CHAINED_IMPORT_BUS);
            for (Location l : n.buffers) place(l, SlimeAEItems.BENCH_BUFFER);
        }
        site = s;
        loaded = true;
        save();
        ExportOperation.onSlimefunBlockChanged();
        int total = s.nets.stream().mapToInt(x -> x.allBlocks().size()).sum();
        out.accept("&a已放置 " + total + " 個方塊, 正在設定匯流排與存儲元件...");

        // 4. 下一個 tick 起設定 (等 BlockMenu 初始化完成)
        Bukkit.getScheduler().runTaskLater(SlimeAEPlugin.getInstance(), () -> configure(s, perType, out), 2L);
    }

    private static void configure(Site s, long perType, Consumer<String> out) {
        try {
            MEChainedExportBus exportBus =
                    (MEChainedExportBus) SlimefunItem.getById(SlimeAEItems.ME_CHAINED_EXPORT_BUS.getItemId());
            MEChainedBus importBus = (MEChainedBus) SlimefunItem.getById(SlimeAEItems.ME_CHAINED_IMPORT_BUS.getItemId());
            MEDrive drive = (MEDrive) SlimefunItem.getById(SlimeAEItems.ME_DRIVE.getItemId());
            List<ItemStack> items = testItems();

            for (Net n : s.nets) {
                // 存儲元件: 至少兩個, 讓寫入順序 (P1) 有東西可排
                BlockMenu driveMenu = StorageCacheUtils.getMenu(n.drive);
                if (driveMenu == null) throw new IllegalStateException("驅動器選單尚未建立 " + fmt(n.drive));
                SlimefunItemStack cellType;
                int cellCount;
                if (s.full) {
                    cellType = SlimeAEItems.ME_ITEM_STORAGE_CELL_1M;
                    cellCount = 2;
                } else {
                    cellType = SlimeAEItems.ME_ITEM_STORAGE_CELL_4M;
                    long need = perType * TYPES * 3 / 2;
                    cellCount = (int) Math.max(2, Math.min(12, (need + 4_194_303L) / 4_194_304L));
                }
                int[] cellSlots = drive.getMEItemStorageCellSlots();
                for (int c = 0; c < cellCount && c < cellSlots.length; c++) {
                    // 先放進驅動器, 再對「槽位中的物品」(伺服器原生物品) 指派 UUID 並建立快取,
                    // 與玩家手動放入元件後的狀態一致
                    driveMenu.replaceExistingItem(cellSlots[c], plainCopy(cellType));
                    ItemStack cell = driveMenu.getItemInSlot(cellSlots[c]);
                    if (cell == null || MEItemStorageCell.getStorage(cell) == null) {
                        throw new IllegalStateException("無法建立存儲元件");
                    }
                }

                for (Location l : n.exportBuses) {
                    BlockMenu menu = StorageCacheUtils.getMenu(l);
                    if (menu == null) throw new IllegalStateException("匯出匯流排選單尚未建立 " + fmt(l));
                    exportBus.setDirection(menu, BlockFace.SOUTH);
                    exportBus.setDistance(l, s.distance);
                    int[] slots = exportBus.getSettingSlots();
                    for (int i = 0; i < slots.length && i < items.size(); i++) {
                        ItemUtils.setSettingItem(menu.getInventory(), slots[i], items.get(i).asQuantity(s.perSlot));
                    }
                    ISettingSlotHolder.updateCache(l.getBlock(), exportBus, StorageCacheUtils.getBlock(l));
                }
                for (Location l : n.importBuses) {
                    BlockMenu menu = StorageCacheUtils.getMenu(l);
                    if (menu == null) throw new IllegalStateException("匯入匯流排選單尚未建立 " + fmt(l));
                    importBus.setDirection(menu, BlockFace.NORTH);
                    importBus.setDistance(l, s.distance);
                }

                for (Location l : n.allBlocks()) NetworkUtils.registerNetworkObject(l);
                SlimeAEPlugin.getNetworkData().refreshNetwork(n.controller);
            }
            ExportOperation.onSlimefunBlockChanged();
            out.accept("&a設定完成, 等待網路建立後注入測試物品...");
            waitAndSeed(s, perType, out, 0);
        } catch (Exception e) {
            SlimeAEPlugin.getInstance().getLogger().log(Level.WARNING, "bench 設定失敗", e);
            out.accept("&c設定失敗: " + e.getMessage() + " (詳見後台), 可用 /ae bench clear 清除");
        }
    }

    private static void waitAndSeed(Site s, long perType, Consumer<String> out, int attempt) {
        boolean allReady = true;
        for (Net n : s.nets) {
            if (n.seeded) continue;
            NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(n.controller);
            if (info == null) info = SlimeAEPlugin.getNetworkData().refreshNetwork(n.controller);
            if (info == null || countCells(info) < 2 || !info.getChildren().containsAll(n.importBuses)) {
                allReady = false;
                continue;
            }
            seed(s, n, info, perType);
        }
        if (allReady) {
            save();
            long total = 0;
            for (Net n : s.nets) for (long v : n.baseline) total += v;
            out.accept("&a壓測場就緒: " + s.nets.size() + " 個網路 × " + s.buses + " 組匯流排 × 距離 " + s.distance
                    + ", 共注入 " + total + " 個物品" + (s.full ? " (滿倉模式)" : ""));
            out.accept("&e建議: 先 /ae perf reset, 跑 5~10 分鐘後 /ae perf 與 /ae bench check");
            return;
        }
        if (attempt >= 40) {
            out.accept("&c等待網路建立逾時 (20 秒)。請確認控制器正常後再試 /ae bench check, 或 /ae bench clear");
            save();
            return;
        }
        Bukkit.getScheduler()
                .runTaskLater(SlimeAEPlugin.getInstance(), () -> waitAndSeed(s, perType, out, attempt + 1), 10L);
    }

    private static int countCells(NetworkInfo info) {
        int c = 0;
        for (IStorage st : info.getStorage().getStorages()) if (st instanceof MEStorageCellCache) c++;
        return c;
    }

    private static void seed(Site s, Net n, NetworkInfo info, long perType) {
        List<ItemStack> items = testItems();
        StorageCollection storage = info.getStorage();
        long amount = perType;
        if (s.full) {
            long cap = 0;
            for (IStorage st : storage.getStorages()) {
                if (st instanceof MEStorageCellCache cell) cap += cell.getSize() - cell.getStored();
            }
            amount = cap / TYPES;
        }
        synchronized (info) {
            for (int t = 0; t < TYPES; t++) {
                ItemInfo seed = new ItemInfo(new ItemKey(items.get(t)), amount);
                storage.pushItem(seed);
                n.baseline[t] = amount - seed.getAmount();
                // 推不進去的部分不算入基準 (不會留在任何地方)
            }
        }
        n.seeded = true;
    }

    // ------------------------------------------------------------------ 核對

    /** 核對每個網路「網路存量 + 緩衝箱內容 = 注入量」。必須在主執行緒呼叫。 */
    public static void check(@Nonnull Consumer<String> out) {
        Site s = getSite();
        if (s == null) {
            out.accept("&c目前沒有壓測場, 用 /ae bench build 建立");
            return;
        }
        List<ItemStack> items = testItems();
        ItemKey[] keys = new ItemKey[TYPES];
        for (int t = 0; t < TYPES; t++) keys[t] = new ItemKey(items.get(t));

        long totalDiff = 0;
        boolean allOk = true;
        for (int k = 0; k < s.nets.size(); k++) {
            Net n = s.nets.get(k);
            NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(n.controller);
            if (info == null) {
                out.accept("&c網路 #" + (k + 1) + " 目前不存在 (區塊未載入或控制器異常), 略過");
                allOk = false;
                continue;
            }
            long[] inNet = new long[TYPES];
            long[] inBuf = new long[TYPES];
            Map<String, Long> unknown = new LinkedHashMap<>();

            // 與 NetworkInfo#updateTempStorage 同一把鎖, 避免數到「暫存區 -> 存儲」搬移到一半
            synchronized (info) {
                StorageCollection storage = info.getStorage();
                storage.invalidateStorageCache();
                ItemHashMap<Long> map = storage.getStorageUnsafe();
                for (ItemKey key : map.sourceKeySet()) {
                    Long v = map.getKey(key);
                    if (v == null) continue;
                    int t = indexOf(keys, key);
                    if (t >= 0) inNet[t] += v;
                    else unknown.merge("網路:" + key.getItemStack().getType(), v, Long::sum);
                }
            }
            for (Location l : n.buffers) {
                BlockMenu menu = StorageCacheUtils.getMenu(l);
                if (menu == null) {
                    unknown.merge("緩衝箱不存在", 1L, Long::sum);
                    continue;
                }
                for (int slot : BenchBuffer.SLOTS) {
                    ItemStack it = menu.getItemInSlot(slot);
                    if (it == null || it.getType().isAir()) continue;
                    int t = indexOf(keys, new ItemKey(it));
                    if (t >= 0) inBuf[t] += it.getAmount();
                    else unknown.merge("緩衝箱:" + it.getType(), (long) it.getAmount(), Long::sum);
                }
            }

            out.accept("&6--- 網路 #" + (k + 1) + " ---");
            for (int t = 0; t < TYPES; t++) {
                int leader = indexOf(keys, keys[t]);
                if (leader != t) continue; // 已併入前面「被視為同一種」的物品一起核對
                long expected = 0;
                StringBuilder merged = new StringBuilder();
                for (int u = 0; u < TYPES; u++) {
                    if (indexOf(keys, keys[u]) != t) continue;
                    expected += n.baseline[u];
                    if (u != t) merged.append(u + 1).append(' ');
                }
                long actual = inNet[t] + inBuf[t];
                long diff = actual - expected;
                totalDiff += Math.abs(diff);
                if (diff != 0) allOk = false;
                out.accept(String.format(
                        "%s%d. %s: 注入 %d = 網路 %d + 緩衝 %d %s",
                        diff == 0 ? "&a" : "&c",
                        t + 1,
                        label(items.get(t)) + (merged.length() > 0 ? " (含 #" + merged.toString().trim() + ")" : ""),
                        expected,
                        inNet[t],
                        inBuf[t],
                        diff == 0 ? "✔" : "差 " + (diff > 0 ? "+" : "") + diff));
                if (merged.length() > 0) {
                    out.accept("&e   注意: #" + (t + 1) + " 與 #" + merged.toString().trim()
                            + " 被 ItemKey (GuguSlimefunLib) 判定為同一種物品, 存入網路後會合併成同一種。"
                            + "這是前置庫的比對規則, 不是搬運遺失/複製。");
                }
            }
            if (!unknown.isEmpty()) {
                allOk = false;
                out.accept("&c出現非預期物品 (可能是 NBT 被改變或混入): " + unknown);
            }
        }
        if (allOk) out.accept("&a結果: 物品總數完全一致, 沒有遺失或複製。");
        else out.accept("&c結果: 發現差異 (總絕對差 " + totalDiff + ")。若剛重啟或區塊剛載入, 請過幾秒再核對一次確認。");
        SlimeAEPlugin.getInstance().getLogger().info("[bench] check " + (allOk ? "OK" : "MISMATCH diff=" + totalDiff));
    }

    private static int indexOf(ItemKey[] keys, ItemKey key) {
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(key)) return i;
        return -1;
    }

    private static String label(ItemStack it) {
        ItemMeta m = it.getItemMeta();
        String name = it.getType().name();
        if (m != null && m.hasDisplayName()) name += "(名稱)";
        if (m != null && !m.getPersistentDataContainer().isEmpty() && !m.hasDisplayName()) name += "(自訂NBT)";
        SlimefunItem sf = SlimefunItem.getByItem(it);
        if (sf != null) name = sf.getId();
        return name;
    }

    // ------------------------------------------------------------------ 狀態 / 清除

    public static void status(@Nonnull Consumer<String> out) {
        Site s = getSite();
        if (s == null) {
            out.accept("&e目前沒有壓測場");
            return;
        }
        out.accept("&6壓測場: &f" + s.nets.size() + " 個網路 × " + s.buses + " 組匯流排 × 距離 " + s.distance
                + ", 每格設定 " + s.perSlot + (s.full ? ", 滿倉模式" : ""));
        for (int k = 0; k < s.nets.size(); k++) {
            Net n = s.nets.get(k);
            NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(n.controller);
            out.accept("&e網路 #" + (k + 1) + " 控制器 " + fmt(n.controller) + ": "
                    + (info == null ? "&c未運作" : "&a運作中, 成員 " + info.getChildren().size()));
        }
        out.accept("&7效能數據: /ae perf ; 核對物品: /ae bench check");
    }

    public static void clear(@Nonnull Consumer<String> out) {
        Site s = getSite();
        if (s == null) {
            out.accept("&e目前沒有壓測場");
            return;
        }
        BlockDataController controller = Slimefun.getDatabaseManager().getBlockDataController();
        MEDrive drive = (MEDrive) SlimefunItem.getById(SlimeAEItems.ME_DRIVE.getItemId());
        int removed = 0;
        for (Net n : s.nets) {
            NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(n.controller);
            if (info != null) info.dispose();

            // 刪除測試用存儲元件的資料
            BlockMenu driveMenu = StorageCacheUtils.getMenu(n.drive);
            if (driveMenu != null) {
                for (int slot : drive.getMEItemStorageCellSlots()) {
                    ItemStack cell = driveMenu.getItemInSlot(slot);
                    if (cell == null || !MEItemStorageCell.isStorageCell(cell)) continue;
                    MEStorageCellCache data = MEItemStorageCell.getStorage(cell);
                    if (data == null) continue;
                    data.getStorageUnsafe().clear();
                    SlimeAEPlugin.getStorageCellStorageDataController().delete(data.getStorageData());
                    SlimeAEPlugin.getStorageCellFilterDataController().delete(data.getFilterData());
                }
                CellKeyEpochs.bumpAll();
            }

            for (Location l : n.allBlocks()) {
                ISettingSlotHolder.cache.remove(l);
                ExportOperation.forgetChainedPlan(l);
                NetworkUtils.unregisterNetworkObject(l);
                SlimefunBlockData data = StorageCacheUtils.getBlock(l);
                if (data != null) {
                    controller.removeBlock(l);
                    removed++;
                }
                Block b = l.getBlock();
                if (!b.getType().isAir()) b.setType(Material.AIR, false);
            }
        }
        ExportOperation.onSlimefunBlockChanged();
        releaseForced(s);
        site = null;
        File f = new File(SlimeAEPlugin.getInstance().getDataFolder(), FILE);
        if (f.exists() && !f.delete()) out.accept("&e無法刪除 " + FILE + ", 請手動刪除");
        out.accept("&a已清除壓測場 (移除 " + removed + " 個 Slimefun 方塊, 測試元件資料已刪除)");
    }

    // ------------------------------------------------------------------ 儲存 (重啟後仍可核對 / 清除)

    @Nullable private static Site getSite() {
        if (!loaded) {
            loaded = true;
            site = load();
        }
        return site;
    }

    private static void save() {
        Site s = site;
        if (s == null) return;
        YamlConfiguration y = new YamlConfiguration();
        y.set("buses", s.buses);
        y.set("distance", s.distance);
        y.set("per-slot", s.perSlot);
        y.set("full", s.full);
        y.set("built-at", s.builtAt);
        y.set("world", s.worldName);
        y.set("own-forced-chunks", new ArrayList<>(s.ownForced));
        for (int k = 0; k < s.nets.size(); k++) {
            Net n = s.nets.get(k);
            String p = "nets." + k + ".";
            y.set(p + "controller", fmt(n.controller));
            y.set(p + "drive", fmt(n.drive));
            y.set(p + "export", n.exportBuses.stream().map(BenchManager::fmt).toList());
            y.set(p + "import", n.importBuses.stream().map(BenchManager::fmt).toList());
            y.set(p + "buffers", n.buffers.stream().map(BenchManager::fmt).toList());
            y.set(p + "cables", n.cables.stream().map(BenchManager::fmt).toList());
            List<Long> base = new ArrayList<>();
            for (long v : n.baseline) base.add(v);
            y.set(p + "baseline", base);
            y.set(p + "seeded", n.seeded);
        }
        try {
            y.save(new File(SlimeAEPlugin.getInstance().getDataFolder(), FILE));
        } catch (IOException e) {
            SlimeAEPlugin.getInstance().getLogger().log(Level.WARNING, "無法儲存 " + FILE, e);
        }
    }

    @Nullable private static Site load() {
        File f = new File(SlimeAEPlugin.getInstance().getDataFolder(), FILE);
        if (!f.exists()) return null;
        try {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
            Site s = new Site();
            s.buses = y.getInt("buses");
            s.distance = y.getInt("distance");
            s.perSlot = y.getInt("per-slot");
            s.full = y.getBoolean("full");
            s.builtAt = y.getLong("built-at");
            s.worldName = y.getString("world");
            s.ownForced.addAll(y.getLongList("own-forced-chunks"));
            if (y.getConfigurationSection("nets") == null) return null;
            for (String k : y.getConfigurationSection("nets").getKeys(false)) {
                String p = "nets." + k + ".";
                Net n = new Net();
                n.controller = parse(y.getString(p + "controller"));
                n.drive = parse(y.getString(p + "drive"));
                for (String str : y.getStringList(p + "export")) n.exportBuses.add(parse(str));
                for (String str : y.getStringList(p + "import")) n.importBuses.add(parse(str));
                for (String str : y.getStringList(p + "buffers")) n.buffers.add(parse(str));
                for (String str : y.getStringList(p + "cables")) n.cables.add(parse(str));
                List<Long> base = y.getLongList(p + "baseline");
                for (int t = 0; t < TYPES && t < base.size(); t++) n.baseline[t] = base.get(t);
                n.seeded = y.getBoolean(p + "seeded");
                s.nets.add(n);
            }
            return s;
        } catch (Exception e) {
            SlimeAEPlugin.getInstance().getLogger().log(Level.WARNING, "無法讀取 " + FILE, e);
            return null;
        }
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 把 SlimefunItemStack 轉成伺服器原生的 ItemStack。新版 Paper/Purpur 上直接
     * new ItemStack(slimefunItemStack) 會保留 SlimefunItemStack 當內部物件, 之後 NBT 操作會
     * ClassCastException; 改用「材質 + 複製 meta」建立。
     */
    @Nonnull
    static ItemStack plainCopy(@Nonnull ItemStack source) {
        ItemStack copy = new ItemStack(source.getType(), Math.max(1, source.getAmount()));
        ItemMeta meta = source.getItemMeta();
        if (meta != null) copy.setItemMeta(meta);
        return copy;
    }

    private static void releaseForced(@Nonnull Site s) {
        World w = s.worldName == null ? null : Bukkit.getWorld(s.worldName);
        if (w == null) return;
        for (long ck : s.ownForced) {
            int cx = (int) (ck >> 32);
            int cz = (int) ck;
            w.setChunkForceLoaded(cx, cz, false);
        }
        s.ownForced.clear();
    }

    private static void place(@Nonnull Location l, @Nonnull SlimefunItemStack item) {
        Material m = item.getType();
        if (!m.isBlock() || m.isAir()) m = Material.BARREL;
        l.getBlock().setType(m, false);
        Slimefun.getDatabaseManager().getBlockDataController().createBlock(l, item.getItemId());
    }

    static String fmt(@Nonnull Location l) {
        return l.getWorld().getName() + ";" + l.getBlockX() + ";" + l.getBlockY() + ";" + l.getBlockZ();
    }

    private static Location parse(String s) {
        String[] p = s.split(";");
        return new Location(Bukkit.getWorld(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3]));
    }
}
