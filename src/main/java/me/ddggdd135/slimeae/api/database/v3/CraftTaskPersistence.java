package me.ddggdd135.slimeae.api.database.v3;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import me.ddggdd135.guguslimefunlib.api.ItemHashMap;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.api.autocraft.*;
import me.ddggdd135.slimeae.api.items.ItemStorage;
import me.ddggdd135.slimeae.api.items.StorageCollection;
import me.ddggdd135.slimeae.core.NetworkInfo;
import me.ddggdd135.slimeae.utils.ItemUtils;
import org.bukkit.Location;

public class CraftTaskPersistence {
    private static final Logger logger = Logger.getLogger("SlimeAE-CraftTask");
    private final ConnectionManager connMgr;
    private final boolean mysql;

    public CraftTaskPersistence(V3DatabaseManager dbManager) {
        this.connMgr = dbManager.getConnectionManager();
        this.mysql = connMgr.isMysql();
    }

    public void initSchema() {
        try (Connection conn = connMgr.getWriteConnection()) {
            String ddl;
            if (mysql) {
                ddl = "CREATE TABLE IF NOT EXISTS ae_v3_craft_tasks ("
                        + "task_id VARCHAR(36) PRIMARY KEY, "
                        + "controller_world VARCHAR(128) NOT NULL, "
                        + "controller_x INT NOT NULL, "
                        + "controller_y INT NOT NULL, "
                        + "controller_z INT NOT NULL, "
                        + "recipe_data MEDIUMBLOB NOT NULL, "
                        + "task_count BIGINT NOT NULL, "
                        + "steps_data MEDIUMBLOB NOT NULL, "
                        + "deps_data MEDIUMBLOB NOT NULL, "
                        + "completed_idx TEXT NOT NULL, "
                        + "storage_data MEDIUMBLOB NOT NULL, "
                        + "global_fail INT NOT NULL DEFAULT 0, "
                        + "cancel_fail INT NOT NULL DEFAULT 0, "
                        + "is_cancelling TINYINT NOT NULL DEFAULT 0, "
                        + "is_suspended TINYINT NOT NULL DEFAULT 0, "
                        + "created_at BIGINT NOT NULL, "
                        + "suspended_at BIGINT NOT NULL"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";
            } else {
                ddl = "CREATE TABLE IF NOT EXISTS ae_v3_craft_tasks ("
                        + "task_id TEXT PRIMARY KEY, "
                        + "controller_world TEXT NOT NULL, "
                        + "controller_x INTEGER NOT NULL, "
                        + "controller_y INTEGER NOT NULL, "
                        + "controller_z INTEGER NOT NULL, "
                        + "recipe_data BLOB NOT NULL, "
                        + "task_count INTEGER NOT NULL, "
                        + "steps_data BLOB NOT NULL, "
                        + "deps_data BLOB NOT NULL, "
                        + "completed_idx TEXT NOT NULL, "
                        + "storage_data BLOB NOT NULL, "
                        + "global_fail INTEGER NOT NULL DEFAULT 0, "
                        + "cancel_fail INTEGER NOT NULL DEFAULT 0, "
                        + "is_cancelling INTEGER NOT NULL DEFAULT 0, "
                        + "is_suspended INTEGER NOT NULL DEFAULT 0, "
                        + "created_at INTEGER NOT NULL, "
                        + "suspended_at INTEGER NOT NULL)";
            }
            conn.createStatement().execute(ddl);

            String idx;
            if (mysql) {
                idx =
                        "CREATE INDEX idx_craft_tasks_ctrl ON ae_v3_craft_tasks(controller_world, controller_x, controller_y, controller_z)";
                try {
                    conn.createStatement().execute(idx);
                } catch (SQLException ignored) {
                }
            } else {
                idx =
                        "CREATE INDEX IF NOT EXISTS idx_craft_tasks_ctrl ON ae_v3_craft_tasks(controller_world, controller_x, controller_y, controller_z)";
                conn.createStatement().execute(idx);
            }

            try {
                String alter;
                if (mysql) {
                    alter = "ALTER TABLE ae_v3_craft_tasks ADD COLUMN is_suspended TINYINT NOT NULL DEFAULT 0";
                } else {
                    alter = "ALTER TABLE ae_v3_craft_tasks ADD COLUMN is_suspended INTEGER NOT NULL DEFAULT 0";
                }
                conn.createStatement().execute(alter);
            } catch (SQLException ignored) {
            }
        } catch (SQLException e) {
            logger.log(Level.SEVERE, "Failed to create ae_v3_craft_tasks table", e);
        }
    }

    public void save(AutoCraftingTask task) {
        String upsert;
        if (mysql) {
            upsert = "INSERT INTO ae_v3_craft_tasks "
                    + "(task_id, controller_world, controller_x, controller_y, controller_z, "
                    + "recipe_data, task_count, steps_data, deps_data, completed_idx, "
                    + "storage_data, global_fail, cancel_fail, is_cancelling, is_suspended, created_at, suspended_at) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,0,?,?) "
                    + "ON DUPLICATE KEY UPDATE "
                    + "recipe_data=VALUES(recipe_data), task_count=VALUES(task_count), "
                    + "steps_data=VALUES(steps_data), deps_data=VALUES(deps_data), "
                    + "completed_idx=VALUES(completed_idx), storage_data=VALUES(storage_data), "
                    + "global_fail=VALUES(global_fail), cancel_fail=VALUES(cancel_fail), "
                    + "is_cancelling=VALUES(is_cancelling), suspended_at=VALUES(suspended_at)";
        } else {
            upsert = "INSERT INTO ae_v3_craft_tasks "
                    + "(task_id, controller_world, controller_x, controller_y, controller_z, "
                    + "recipe_data, task_count, steps_data, deps_data, completed_idx, "
                    + "storage_data, global_fail, cancel_fail, is_cancelling, is_suspended, created_at, suspended_at) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,0,?,?) "
                    + "ON CONFLICT(task_id) DO UPDATE SET "
                    + "recipe_data=excluded.recipe_data, task_count=excluded.task_count, "
                    + "steps_data=excluded.steps_data, deps_data=excluded.deps_data, "
                    + "completed_idx=excluded.completed_idx, storage_data=excluded.storage_data, "
                    + "global_fail=excluded.global_fail, cancel_fail=excluded.cancel_fail, "
                    + "is_cancelling=excluded.is_cancelling, suspended_at=excluded.suspended_at";
        }
        executeTaskSave(task, upsert);
    }

    public void saveSuspended(AutoCraftingTask task) {
        String upsert;
        if (mysql) {
            upsert = "INSERT INTO ae_v3_craft_tasks "
                    + "(task_id, controller_world, controller_x, controller_y, controller_z, "
                    + "recipe_data, task_count, steps_data, deps_data, completed_idx, "
                    + "storage_data, global_fail, cancel_fail, is_cancelling, is_suspended, created_at, suspended_at) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,1,?,?) "
                    + "ON DUPLICATE KEY UPDATE "
                    + "recipe_data=VALUES(recipe_data), task_count=VALUES(task_count), "
                    + "steps_data=VALUES(steps_data), deps_data=VALUES(deps_data), "
                    + "completed_idx=VALUES(completed_idx), storage_data=VALUES(storage_data), "
                    + "global_fail=VALUES(global_fail), cancel_fail=VALUES(cancel_fail), "
                    + "is_cancelling=VALUES(is_cancelling), is_suspended=1, suspended_at=VALUES(suspended_at)";
        } else {
            upsert = "INSERT INTO ae_v3_craft_tasks "
                    + "(task_id, controller_world, controller_x, controller_y, controller_z, "
                    + "recipe_data, task_count, steps_data, deps_data, completed_idx, "
                    + "storage_data, global_fail, cancel_fail, is_cancelling, is_suspended, created_at, suspended_at) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,1,?,?) "
                    + "ON CONFLICT(task_id) DO UPDATE SET "
                    + "recipe_data=excluded.recipe_data, task_count=excluded.task_count, "
                    + "steps_data=excluded.steps_data, deps_data=excluded.deps_data, "
                    + "completed_idx=excluded.completed_idx, storage_data=excluded.storage_data, "
                    + "global_fail=excluded.global_fail, cancel_fail=excluded.cancel_fail, "
                    + "is_cancelling=excluded.is_cancelling, is_suspended=1, suspended_at=excluded.suspended_at";
        }
        executeTaskSave(task, upsert);
    }

    private void executeTaskSave(AutoCraftingTask task, String sql) {
        try (Connection conn = connMgr.getWriteConnection();
                PreparedStatement ps = conn.prepareStatement(sql)) {
            Location ctrl = task.getNetworkInfo().getController();
            ps.setString(1, task.getTaskId().toString());
            ps.setString(2, ctrl.getWorld().getName());
            ps.setInt(3, ctrl.getBlockX());
            ps.setInt(4, ctrl.getBlockY());
            ps.setInt(5, ctrl.getBlockZ());
            ps.setBytes(6, CraftTaskSerializer.serializeRecipe(task.getRecipe()));
            ps.setLong(7, task.getCount());
            ps.setBytes(8, CraftTaskSerializer.serializeSteps(task.getCraftingSteps()));
            ps.setBytes(9, CraftTaskSerializer.serializeDeps(task.getStepDependencies(), task.getCraftingSteps()));
            ps.setString(
                    10, CraftTaskSerializer.serializeCompletedSteps(task.getCompletedSteps(), task.getCraftingSteps()));
            ps.setBytes(11, CraftTaskSerializer.serializeStorage(task.getStorage()));
            ps.setInt(12, task.getGlobalFailTimes());
            ps.setInt(13, task.getCancelFailTimes());
            ps.setInt(14, task.isCancelling() ? 1 : 0);
            ps.setLong(15, task.getCreatedAt());
            ps.setLong(16, System.currentTimeMillis());
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.SEVERE, "Failed to save craft task " + task.getTaskId(), e);
        }
    }

    public void saveAllSync(Collection<AutoCraftingTask> tasks) {
        for (AutoCraftingTask task : tasks) {
            save(task);
        }
    }

    public void delete(UUID taskId) {
        try (Connection conn = connMgr.getWriteConnection();
                PreparedStatement ps = conn.prepareStatement("DELETE FROM ae_v3_craft_tasks WHERE task_id = ?")) {
            ps.setString(1, taskId.toString());
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.SEVERE, "Failed to delete craft task " + taskId, e);
        }
    }

    /** 每次呼叫最多恢復的任務數（再受 max-tasks 剩餘容量限制），避免單次載入過多 BLOB。 */
    private static final int RESTORE_BATCH_LIMIT = 16;
    /** 正在恢復中的控制器，避免同一控制器重入或並行載入。 */
    private static final java.util.Set<String> RESTORING = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public int tryRestore(NetworkInfo info) {
        Location c = info.getController();
        String key = c.getWorld().getName() + ":" + c.getBlockX() + ":" + c.getBlockY() + ":" + c.getBlockZ();
        if (!RESTORING.add(key)) return 0;
        try {
            return restoreBatch(info);
        } finally {
            RESTORING.remove(key);
        }
    }

    private int restoreBatch(NetworkInfo info) {
        int capacity = Math.min(
                NetworkInfo.getMaxCraftingSessions()
                        - info.getAutoCraftingSessions().size(),
                RESTORE_BATCH_LIMIT);
        // 沒有容量時不碰資料庫；待恢復任務留在資料庫，等有空位的下一輪（NetworkTickerTask 每 160 tick）再處理
        if (capacity <= 0) return 0;

        Location ctrl = info.getController();
        String worldName = ctrl.getWorld().getName();
        int restored = 0;

        Set<UUID> activeTaskIds = new HashSet<>();
        for (AutoCraftingTask t : info.getAutoCraftingSessions()) {
            activeTaskIds.add(t.getTaskId());
        }

        // 只先讀任務 ID（體積很小），再逐筆載入 BLOB，同一時間記憶體中最多只有一筆完整記錄
        List<UUID> candidateIds = queryCandidateIds(worldName, ctrl, capacity + activeTaskIds.size());
        if (candidateIds == null) return 0;

        for (UUID candidateId : candidateIds) {
            if (restored >= capacity) break;
            if (info.isDisposed()) break;
            if (info.getAutoCraftingSessions().size() >= NetworkInfo.getMaxCraftingSessions()) break;

            if (activeTaskIds.contains(candidateId)) {
                delete(candidateId);
                continue;
            }

            TaskRecord rec = loadRecord(candidateId);
            if (rec == null) continue;

            try {
                CraftingRecipe recipe = CraftTaskSerializer.deserializeRecipe(rec.recipeData);
                if (recipe == null) {
                    logger.warning("Cannot restore task " + rec.taskId + ": recipe deserialization failed");
                    quarantine(rec.taskId);
                    continue;
                }

                List<CraftStep> steps = CraftTaskSerializer.deserializeSteps(rec.stepsData);
                if (steps == null || steps.isEmpty()) {
                    logger.warning("Cannot restore task " + rec.taskId + ": steps deserialization failed");
                    quarantine(rec.taskId);
                    continue;
                }

                Map<CraftStep, Set<CraftStep>> deps = CraftTaskSerializer.deserializeDeps(rec.depsData, steps);
                Set<Integer> completedIndices = CraftTaskSerializer.deserializeCompletedIndices(rec.completedIdx);
                Set<CraftStep> completedSteps = new HashSet<>();
                for (int idx : completedIndices) {
                    if (idx >= 0 && idx < steps.size()) {
                        completedSteps.add(steps.get(idx));
                    }
                }
                ItemStorage storage = CraftTaskSerializer.deserializeStorage(rec.storageData);

                for (CraftStep step : steps) {
                    if (step.getVirtualRunning() > 0) {
                        ItemHashMap<Long> refund = new ItemHashMap<>();
                        for (Map.Entry<ItemKey, Long> entry :
                                step.getRecipe().getInputAmounts().keyEntrySet()) {
                            refund.putKey(entry.getKey(), entry.getValue() * step.getVirtualRunning());
                        }
                        storage.addItem(refund);
                        step.setAmount(step.getAmount() + step.getVirtualRunning());
                        step.setVirtualRunning(0);
                        step.setVirtualProcess(0);
                    }

                    Set<Location> toRemove = new HashSet<>();
                    for (Location deviceLoc : step.getRunningDevices()) {
                        if (!deviceLoc.isChunkLoaded()) {
                            ItemHashMap<Long> refund = new ItemHashMap<>();
                            for (Map.Entry<ItemKey, Long> entry :
                                    step.getRecipe().getInputAmounts().keyEntrySet()) {
                                refund.putKey(entry.getKey(), entry.getValue());
                            }
                            storage.addItem(refund);
                            toRemove.add(deviceLoc);
                        }
                    }
                    for (Location loc : toRemove) {
                        step.removeRunningDevice(loc);
                    }
                }

                AutoCraftingTask task = AutoCraftingTask.restore(
                        rec.taskId,
                        info,
                        recipe,
                        rec.taskCount,
                        steps,
                        deps,
                        completedSteps,
                        storage,
                        rec.globalFail,
                        rec.cancelFail,
                        rec.isCancelling,
                        rec.createdAt);

                if (task.start()) {
                    delete(rec.taskId);
                    restored++;
                    logger.info("Restored craft task " + rec.taskId);
                } else {
                    // 網路已失效等原因無法啟動：保留記錄，留待下次再試，並停止本批
                    break;
                }
            } catch (Exception e) {
                logger.log(Level.WARNING, "Failed to restore task " + rec.taskId + ", returning materials", e);
                returnMaterialsFromRecord(rec, info);
                delete(rec.taskId);
            }
        }
        return restored;
    }

    private List<UUID> queryCandidateIds(String worldName, Location ctrl, int limit) {
        List<UUID> ids = new ArrayList<>();
        try (Connection conn = connMgr.getReadConnection();
                PreparedStatement ps = conn.prepareStatement(
                        "SELECT task_id FROM ae_v3_craft_tasks WHERE controller_world = ? AND controller_x = ? "
                                + "AND controller_y = ? AND controller_z = ? AND is_suspended = 1 "
                                + "ORDER BY created_at ASC, task_id ASC LIMIT ?")) {
            ps.setString(1, worldName);
            ps.setInt(2, ctrl.getBlockX());
            ps.setInt(3, ctrl.getBlockY());
            ps.setInt(4, ctrl.getBlockZ());
            ps.setInt(5, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    try {
                        ids.add(UUID.fromString(rs.getString(1)));
                    } catch (IllegalArgumentException e) {
                        logger.warning("Skipping craft task with invalid id: " + rs.getString(1));
                    }
                }
            }
        } catch (SQLException e) {
            logger.log(Level.SEVERE, "Failed to query suspended tasks for " + worldName + " " + ctrl, e);
            return null;
        }
        return ids;
    }

    private TaskRecord loadRecord(UUID taskId) {
        try (Connection conn = connMgr.getReadConnection();
                PreparedStatement ps =
                        conn.prepareStatement("SELECT * FROM ae_v3_craft_tasks WHERE task_id = ? AND is_suspended = 1")) {
            ps.setString(1, taskId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                TaskRecord rec = new TaskRecord();
                rec.taskId = taskId;
                rec.recipeData = rs.getBytes("recipe_data");
                rec.taskCount = rs.getLong("task_count");
                rec.stepsData = rs.getBytes("steps_data");
                rec.depsData = rs.getBytes("deps_data");
                rec.completedIdx = rs.getString("completed_idx");
                rec.storageData = rs.getBytes("storage_data");
                rec.globalFail = rs.getInt("global_fail");
                rec.cancelFail = rs.getInt("cancel_fail");
                rec.isCancelling = rs.getInt("is_cancelling") != 0;
                rec.createdAt = rs.getLong("created_at");
                return rec;
            }
        } catch (SQLException e) {
            logger.log(Level.SEVERE, "Failed to load suspended task " + taskId, e);
            return null;
        }
    }

    /**
     * 無法反序列化的任務不再刪除：標記 is_suspended = 2 並把 suspended_at 設為 0，
     * 之後不會被恢復查詢選中，也不會被 cleanupExpired 清掉，原始 BLOB 保留供人工處理。
     */
    private void quarantine(UUID taskId) {
        try (Connection conn = connMgr.getWriteConnection();
                PreparedStatement ps = conn.prepareStatement(
                        "UPDATE ae_v3_craft_tasks SET is_suspended = 2, suspended_at = 0 WHERE task_id = ?")) {
            ps.setString(1, taskId.toString());
            ps.executeUpdate();
        } catch (SQLException e) {
            logger.log(Level.SEVERE, "Failed to quarantine craft task " + taskId, e);
        }
    }

    public void backupAll() {
        Set<NetworkInfo> allNetworks = new HashSet<>(SlimeAEPlugin.getNetworkData().AllNetworkData);
        for (NetworkInfo info : allNetworks) {
            if (info.isDisposed()) continue;
            for (AutoCraftingTask task : info.getAutoCraftingSessions()) {
                if (task.getTaskState() == TaskState.RUNNING) {
                    try {
                        save(task);
                    } catch (Exception e) {
                        logger.log(Level.WARNING, "Failed to backup task " + task.getTaskId(), e);
                    }
                }
            }
        }
    }

    public void cleanupExpired(long maxAgeMs) {
        long cutoff = System.currentTimeMillis() - maxAgeMs;
        try (Connection conn = connMgr.getWriteConnection();
                PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM ae_v3_craft_tasks WHERE suspended_at < ? AND suspended_at > 0")) {
            ps.setLong(1, cutoff);
            int deleted = ps.executeUpdate();
            if (deleted > 0) {
                logger.info("Cleaned up " + deleted + " expired suspended craft tasks");
            }
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Failed to cleanup expired tasks", e);
        }
    }

    private void returnMaterialsFromRecord(TaskRecord rec, NetworkInfo info) {
        try {
            ItemStorage storage = CraftTaskSerializer.deserializeStorage(rec.storageData);
            ItemHashMap<Long> toReturn = new ItemHashMap<>(storage.getStorageUnsafe());
            StorageCollection currentStorage = info.getStorage();
            currentStorage.clearNotIncluded();
            currentStorage.clearTakeAndPushCache();
            currentStorage.pushItem(toReturn);
            ItemUtils.trim(toReturn);
            if (!toReturn.isEmpty()) {
                synchronized (info) {
                    info.getTempStorage().addItem(toReturn, true);
                }
            }
            currentStorage.invalidateStorageCache();
        } catch (Exception e) {
            logger.log(Level.SEVERE, "Failed to return materials for task " + rec.taskId, e);
        }
    }

    private static class TaskRecord {
        UUID taskId;
        byte[] recipeData;
        long taskCount;
        byte[] stepsData;
        byte[] depsData;
        String completedIdx;
        byte[] storageData;
        int globalFail;
        int cancelFail;
        boolean isCancelling;
        long createdAt;
    }
}
