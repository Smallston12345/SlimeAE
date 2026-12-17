package me.ddggdd135.slimeae.api.autocraft;

import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.utils.ChestMenuUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.guguslimefunlib.api.AEMenu;
import me.ddggdd135.guguslimefunlib.api.ItemHashMap;
import me.ddggdd135.guguslimefunlib.items.AdvancedCustomItemStack;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.guguslimefunlib.libraries.colors.CMIChatColor;
import me.ddggdd135.guguslimefunlib.libraries.nbtapi.NBT;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.api.events.AutoCraftingTaskDisposingEvent;
import me.ddggdd135.slimeae.api.events.AutoCraftingTaskStartingEvent;
import me.ddggdd135.slimeae.api.exceptions.NoEnoughMaterialsException;
import me.ddggdd135.slimeae.api.interfaces.*;
import me.ddggdd135.slimeae.api.items.ItemRequest;
import me.ddggdd135.slimeae.api.items.ItemStorage;
import me.ddggdd135.slimeae.api.items.StorageCollection;
import me.ddggdd135.slimeae.core.NetworkInfo;
import me.ddggdd135.slimeae.core.items.MenuItems;
import me.ddggdd135.slimeae.utils.AutoCraftLog;
import me.ddggdd135.slimeae.utils.ItemUtils;
import net.Zrips.CMILib.Items.CMIMaterial;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public class AutoCraftingTask implements IDisposable {
    private static final int MAX_LORE_LINES = 15;
    private static final String MORE_ITEMS_INDICATOR = "&7... 還有%d項未顯示";

    public enum StepProcessResult {
        PROGRESSED,
        WAITING,
        BLOCKED
    }

    public static final String CRAFTING_KEY = "auto_crafting";
    private final UUID taskId;
    private final CraftingRecipe recipe;
    private final NetworkInfo info;
    private final long count;
    private final List<CraftStep> craftingSteps;
    private final Map<CraftStep, Set<CraftStep>> stepDependencies;
    private final Set<CraftStep> completedSteps = new HashSet<>();
    private int globalFailTimes;
    private int cancelFailTimes;
    private volatile List<CraftStep> lastActiveSteps = Collections.emptyList();
    private final AEMenu menu;
    private boolean isCancelling = false;
    private final Set<CraftingRecipe> craftingPath = new HashSet<>();
    private ItemStorage storage;
    private volatile TaskState taskState = TaskState.RUNNING;
    private final long createdAt;

    public static boolean shouldIncrementGlobalFail(@Nonnull List<StepProcessResult> results) {
        return !results.isEmpty() && results.stream().allMatch(result -> result == StepProcessResult.BLOCKED);
    }

    public AutoCraftingTask(@Nonnull NetworkInfo info, @Nonnull CraftingRecipe recipe, long count) {
        this.taskId = UUID.randomUUID();
        this.createdAt = System.currentTimeMillis();
        this.info = info;
        this.recipe = recipe;
        this.count = count;

        List<CraftStep> newSteps = null;
        IterativeCraftCalculator successCalculator = null;

        List<CraftStep> usingSteps;
        // 強制使存儲緩存失效，確保獲取最新數據快照
        // （防止 dispose 歸還物品後 F3 緩存仍保存舊數據）
        info.getStorage().invalidateStorageCache();
        info.getStorage().clearNotIncluded();

        ItemHashMap<Long> baseSnapshot = info.getStorage().getStorageUnsafe();

        // === 調試日誌 ===
        java.util.logging.Logger debugLog = SlimeAEPlugin.getInstance().getLogger();
        if (SlimeAEPlugin.isDebug()) {
            debugLog.info("[AutoCraft-Debug] === 開始創建合成任務 ===");
            debugLog.info("[AutoCraft-Debug] 配方輸出: " + ItemUtils.getItemName(recipe.getOutput()[0]) + " x" + count);
            debugLog.info(
                    "[AutoCraft-Debug] recipe在getRecipes中: " + info.getRecipes().contains(recipe));
            debugLog.info("[AutoCraft-Debug] getRecipes大小: " + info.getRecipes().size());
            for (Map.Entry<ItemKey, Long> de : baseSnapshot.keyEntrySet()) {
                if (de.getValue() > 0) {
                    debugLog.info("[AutoCraft-Debug] 存儲內容: "
                            + ItemUtils.getItemName(de.getKey().getItemStack()) + " = " + de.getValue());
                }
            }
        }
        // === 調試日誌結束 ===

        try {
            ItemStorage calcStorage = new ItemStorage(baseSnapshot);
            IterativeCraftCalculator calculator = new IterativeCraftCalculator(info, recipe, count, calcStorage);
            calculator.processAll();
            if (calculator.getState() == IterativeCraftCalculator.State.COMPLETED) {
                newSteps = calculator.getResult();
                if (!checkCraftStepsValid(newSteps, new ItemStorage(baseSnapshot)))
                    throw new IllegalStateException("新版算法出錯，退回舊版算法");
                usingSteps = newSteps;
                successCalculator = calculator;
            } else if (calculator.getFailureException() != null) {
                throw calculator.getFailureException();
            } else {
                throw new IllegalStateException("新版算法出錯，退回舊版算法");
            }
        } catch (Exception ignored) {
            // 新版算法出錯，退回舊版算法
            if (SlimeAEPlugin.isDebug()) {
                debugLog.info("[AutoCraft-Debug] 新版算法異常: " + ignored.getClass().getSimpleName() + " - "
                        + ignored.getMessage());
                if (ignored instanceof NoEnoughMaterialsException nee) {
                    debugLog.info("[AutoCraft-Debug] 新版算法缺失材料:");
                    for (Map.Entry<ItemStack, Long> me :
                            nee.getMissingMaterials().entrySet()) {
                        debugLog.info(
                                "[AutoCraft-Debug]   " + ItemUtils.getItemName(me.getKey()) + " x " + me.getValue());
                    }
                }
                debugLog.info("[AutoCraft-Debug] 回退到舊版算法 match()");
            }
            try {
                usingSteps = match(recipe, count, new ItemStorage(baseSnapshot));
                if (SlimeAEPlugin.isDebug()) {
                    debugLog.info("[AutoCraft-Debug] 舊版算法成功，步驟數: " + usingSteps.size());
                }
            } catch (NoEnoughMaterialsException matchEx) {
                if (SlimeAEPlugin.isDebug()) {
                    debugLog.info("[AutoCraft-Debug] 舊版算法也失敗了! 缺失材料:");
                    for (Map.Entry<ItemStack, Long> me :
                            matchEx.getMissingMaterials().entrySet()) {
                        debugLog.info(
                                "[AutoCraft-Debug]   " + ItemUtils.getItemName(me.getKey()) + " x " + me.getValue());
                    }
                }
                throw matchEx;
            }
        }

        craftingSteps = usingSteps;

        if (successCalculator != null) {
            Map<CraftingRecipe, Set<CraftingRecipe>> recipeDeps = successCalculator.getDependencyMap();
            Map<CraftingRecipe, CraftStep> recipeToStep = new HashMap<>();
            for (CraftStep step : craftingSteps) {
                recipeToStep.put(step.getRecipe(), step);
            }
            Map<CraftStep, Set<CraftStep>> deps = new HashMap<>();
            for (CraftStep step : craftingSteps) {
                Set<CraftingRecipe> recipeDep = recipeDeps.get(step.getRecipe());
                if (recipeDep != null) {
                    Set<CraftStep> stepDep = new HashSet<>();
                    for (CraftingRecipe r : recipeDep) {
                        CraftStep depStep = recipeToStep.get(r);
                        if (depStep != null) {
                            stepDep.add(depStep);
                        }
                    }
                    if (!stepDep.isEmpty()) {
                        deps.put(step, stepDep);
                    }
                }
            }
            this.stepDependencies = deps;
        } else {
            this.stepDependencies = Collections.emptyMap();
        }

        this.storage = new ItemStorage();

        // 所有材料都能拿到
        for (CraftStep step : craftingSteps) {
            for (Map.Entry<ItemKey, Long> entry :
                    step.getRecipe().getInputAmounts().keyEntrySet()) {
                storage.addItem(entry.getKey(), entry.getValue() * step.getAmount());
            }
        }

        for (int i = 0; i < craftingSteps.size() - 1; i++) {
            CraftStep step = craftingSteps.get(i);
            for (Map.Entry<ItemKey, Long> entry :
                    step.getRecipe().getOutputAmounts().keyEntrySet()) {
                storage.takeItem(new ItemRequest(entry.getKey(), entry.getValue() * step.getAmount()));
            }
        }

        ItemHashMap<Long> requested = storage.copyStorage();
        storage = info.getStorage().takeItem(ItemUtils.createRequests(requested));

        ItemHashMap<Long> actual = storage.getStorageUnsafe();
        ItemStorage missingStorage = new ItemStorage();
        for (Map.Entry<ItemKey, Long> entry : requested.keyEntrySet()) {
            long need = entry.getValue();
            long got = actual.getOrDefault(entry.getKey(), 0L);
            if (got < need) {
                missingStorage.addItem(entry.getKey(), need - got);
            }
        }
        if (!missingStorage.getStorageUnsafe().isEmpty()) {
            ItemHashMap<Long> toReturn = new ItemHashMap<>(actual);
            info.getStorage().pushItem(toReturn);
            ItemUtils.trim(toReturn);
            if (!toReturn.isEmpty()) {
                synchronized (info) {
                    info.getTempStorage().addItem(toReturn, true);
                }
            }
            storage = new ItemStorage();
            throw new NoEnoughMaterialsException(missingStorage.getStorageUnsafe());
        }

        String TitleInfo = craftingSteps == newSteps ? "&2(新版算法)" : "&7(舊版算法)";
        menu = new AEMenu("&e合成任務" + TitleInfo);
        menu.setSize(54);
        menu.addMenuCloseHandler(player -> dispose());
    }

    private AutoCraftingTask(
            UUID taskId,
            NetworkInfo info,
            CraftingRecipe recipe,
            long count,
            List<CraftStep> steps,
            Map<CraftStep, Set<CraftStep>> deps,
            Set<CraftStep> completed,
            ItemStorage storage,
            int globalFailTimes,
            int cancelFailTimes,
            boolean isCancelling,
            long createdAt) {
        this.taskId = taskId;
        this.info = info;
        this.recipe = recipe;
        this.count = count;
        this.craftingSteps = steps;
        this.stepDependencies = deps;
        this.completedSteps.addAll(completed);
        this.storage = storage;
        this.globalFailTimes = globalFailTimes;
        this.cancelFailTimes = cancelFailTimes;
        this.isCancelling = isCancelling;
        this.createdAt = createdAt;
        this.menu = new AEMenu("&e合成任務 &d(恢復)");
        this.menu.setSize(54);
        this.menu.addMenuCloseHandler(player -> dispose());
    }

    public static AutoCraftingTask restore(
            UUID taskId,
            NetworkInfo info,
            CraftingRecipe recipe,
            long count,
            List<CraftStep> steps,
            Map<CraftStep, Set<CraftStep>> deps,
            Set<CraftStep> completed,
            ItemStorage storage,
            int globalFailTimes,
            int cancelFailTimes,
            boolean isCancelling,
            long createdAt) {
        return new AutoCraftingTask(
                taskId,
                info,
                recipe,
                count,
                steps,
                deps,
                completed,
                storage,
                globalFailTimes,
                cancelFailTimes,
                isCancelling,
                createdAt);
    }

    public synchronized void suspend() {
        if (taskState != TaskState.RUNNING && taskState != TaskState.CANCELLING) return;
        taskState = TaskState.SUSPENDED;

        for (CraftStep step : craftingSteps) {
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

            if (step.getRecipe().getCraftType().isProcess()) {
                Set<Location> toRemove = new HashSet<>();
                for (Location deviceLoc : step.getRunningDevices()) {
                    Block deviceBlock = deviceLoc.getBlock();
                    var blockData = StorageCacheUtils.getBlock(deviceLoc);
                    if (blockData == null) {
                        ItemHashMap<Long> refund = new ItemHashMap<>();
                        for (Map.Entry<ItemKey, Long> entry :
                                step.getRecipe().getInputAmounts().keyEntrySet()) {
                            refund.putKey(entry.getKey(), entry.getValue());
                        }
                        storage.addItem(refund);
                        toRemove.add(deviceLoc);
                        continue;
                    }
                    SlimefunItem sfItem = SlimefunItem.getById(blockData.getSfId());
                    if (!(sfItem instanceof IMERealCraftDevice device)) {
                        ItemHashMap<Long> refund = new ItemHashMap<>();
                        for (Map.Entry<ItemKey, Long> entry :
                                step.getRecipe().getInputAmounts().keyEntrySet()) {
                            refund.putKey(entry.getKey(), entry.getValue());
                        }
                        storage.addItem(refund);
                        toRemove.add(deviceLoc);
                        continue;
                    }
                    if (device.isFinished(deviceBlock)) {
                        CraftingRecipe finished = device.getFinishedCraftingRecipe(deviceBlock);
                        if (finished != null && finished.equals(step.getRecipe())) {
                            if (collectFinishedOutput(device, deviceBlock, step.getRecipe())) {
                                toRemove.add(deviceLoc);
                            }
                        }
                    }
                }
                for (Location loc : toRemove) {
                    step.removeRunningDevice(loc);
                }
            }
        }

        if (SlimeAEPlugin.getCraftTaskPersistence() != null) {
            SlimeAEPlugin.getCraftTaskPersistence().saveSuspended(this);
        }

        info.getAutoCraftingSessions().remove(this);
    }

    @Nonnull
    public CraftingRecipe getRecipe() {
        return recipe;
    }

    @Nonnull
    public NetworkInfo getNetworkInfo() {
        return info;
    }

    public long getCount() {
        return count;
    }

    public UUID getTaskId() {
        return taskId;
    }

    public TaskState getTaskState() {
        return taskState;
    }

    public Map<CraftStep, Set<CraftStep>> getStepDependencies() {
        return stepDependencies;
    }

    public Set<CraftStep> getCompletedSteps() {
        return completedSteps;
    }

    public ItemStorage getStorage() {
        return storage;
    }

    public int getGlobalFailTimes() {
        return globalFailTimes;
    }

    public int getCancelFailTimes() {
        return cancelFailTimes;
    }

    public boolean isCancelling() {
        return isCancelling;
    }

    public long getCreatedAt() {
        return createdAt;
    }

    @Nonnull
    public List<CraftStep> getCraftingSteps() {
        return craftingSteps;
    }

    private boolean checkCraftStepsValid(List<CraftStep> steps, ItemStorage storage) {
        for (CraftStep step : steps) {
            for (Map.Entry<ItemKey, Long> input :
                    step.getRecipe().getInputAmounts().keyEntrySet()) {
                long amount = input.getValue() * step.getAmount();
                if (amount > storage.getStorageUnsafe().getOrDefault(input.getKey(), 0L)) return false;
                storage.takeItem(new ItemRequest(input.getKey(), amount));
            }
            for (Map.Entry<ItemKey, Long> output :
                    step.getRecipe().getOutputAmounts().keyEntrySet()) {
                storage.addItem(output.getKey(), output.getValue() * step.getAmount());
            }
        }
        return true;
    }

    /**
     * 只在 match() 的遞迴之間傳遞的控制流訊號: 這條展開路徑上的配方形成了環
     * (例如 鐵錠 <- 鐵磚 <- 鐵錠)。
     *
     * <p>繼承 IllegalStateException 是為了維持對外行為不變, 但獨立型別讓 match()
     * 能精準攔截, 不會連帶吃掉別處真正的狀態錯誤。
     */
    private static final class CyclicRecipeException extends IllegalStateException {
        CyclicRecipeException() {
            super("檢測到循環依賴的合成配方");
        }

        @Override
        public synchronized Throwable fillInStackTrace() {
            // 這是控制流訊號不是錯誤, 不需要堆疊; 省掉遞迴中反覆 fillInStackTrace 的開銷
            return this;
        }
    }

    /** 環狀配方是設定問題不是暫時狀況, 同一個產物提醒一次就好, 否則每 13 秒重算就寫一行。 */
    private static final Set<ItemKey> REPORTED_CYCLES = ConcurrentHashMap.newKeySet();

    private List<CraftStep> match(CraftingRecipe recipe, long count, ItemStorage storage) {
        if (!craftingPath.add(recipe)) {
            throw new CyclicRecipeException();
        }

        try {
            if (!info.getRecipes().contains(recipe)) {
                // 配方不可用，記錄所有所需材料作為缺失
                ItemStorage missing = new ItemStorage();
                ItemHashMap<Long> in = recipe.getInputAmounts();
                for (ItemKey key : in.sourceKeySet()) {
                    long amount = storage.getStorageUnsafe().getOrDefault(key, 0L);
                    long need = in.getKey(key) * count;
                    if (amount < need) {
                        missing.addItem(key, need - amount);
                    }
                }
                // 如果所有材料夠用但配方不可用，仍然報告所有輸入為缺失
                if (missing.getStorageUnsafe().isEmpty()) {
                    for (ItemKey key : in.sourceKeySet()) {
                        missing.addItem(key, in.getKey(key) * count);
                    }
                }
                throw new NoEnoughMaterialsException(missing.getStorageUnsafe());
            }

            List<CraftStep> result = new ArrayList<>();
            ItemStorage missing = new ItemStorage();
            ItemHashMap<Long> in = recipe.getInputAmounts();

            // 遍歷所需材料
            for (ItemKey key : in.sourceKeySet()) {
                long amount = storage.getStorageUnsafe().getOrDefault(key, 0L);
                long need = in.getKey(key) * count;

                if (amount >= need) {
                    storage.takeItem(new ItemRequest(key, need));
                } else {
                    long remainingNeed = need - amount;
                    if (amount > 0) {
                        storage.takeItem(new ItemRequest(key, amount));
                    }

                    // 嘗試合成缺少的材料
                    CraftingRecipe craftingRecipe = getRecipe(key.getItemStack());
                    if (craftingRecipe == null) {
                        missing.addItem(new ItemKey(key.getItemStack()), remainingNeed);
                        continue;
                    }

                    ItemHashMap<Long> output = craftingRecipe.getOutputAmounts();
                    ItemHashMap<Long> input = craftingRecipe.getInputAmounts();

                    // 計算需要合成多少次
                    long out = output.getKey(key) - input.getOrDefault(key, 0L);
                    long countToCraft = (long) Math.ceil(remainingNeed / (double) out);

                    try {
                        result.addAll(match(craftingRecipe, countToCraft, storage));
                        for (Map.Entry<ItemKey, Long> o : output.keyEntrySet()) {
                            storage.addItem(o.getKey(), o.getValue() * countToCraft);
                        }
                        storage.takeItem(new ItemRequest(key, remainingNeed));
                    } catch (NoEnoughMaterialsException e) {
                        // 合併子合成缺少的材料
                        for (Map.Entry<ItemStack, Long> entry :
                                e.getMissingMaterials().entrySet()) {
                            missing.addItem(new ItemKey(entry.getKey()), entry.getValue());
                        }
                    } catch (CyclicRecipeException e) {
                        // 這條子路徑繞回自己, 展不開。但那只代表「這個材料沒辦法自動補」,
                        // 不代表整棵合成樹失敗 —— 其他分支還是該照常計算。
                        // 原本這裡沒攔, 例外會一路炸穿建構子, 整個任務直接死掉,
                        // 然後每 13 秒重試一次、再炸一次。
                        missing.addItem(new ItemKey(key.getItemStack()), remainingNeed);
                        if (REPORTED_CYCLES.size() < 500 && REPORTED_CYCLES.add(key)) {
                            AutoCraftLog.write("配方存在環狀依賴, 無法自動展開: "
                                    + ItemUtils.getItemName(key.getItemStack())
                                    + " —— 這條路徑當成缺料處理, 其他分支照常計算");
                        }
                    }
                }
            }

            // 如果有缺少的材料就拋出異常
            if (!missing.getStorageUnsafe().isEmpty()) {
                throw new NoEnoughMaterialsException(missing.getStorageUnsafe());
            }

            result.add(new CraftStep(recipe, count));
            return result;
        } finally {
            // 無論是否成功,都要從路徑中移除當前配方
            craftingPath.remove(recipe);
        }
    }

    @Nullable private CraftingRecipe getRecipe(@Nonnull ItemStack itemStack) {
        return info.getRecipeFor(itemStack);
    }

    public synchronized boolean hasNext() {
        if (craftingSteps.isEmpty()) return false;
        for (CraftStep step : craftingSteps) {
            if (!step.isCompleted()) return true;
        }
        return false;
    }

    @Nonnull
    public List<CraftStep> getActiveSteps() {
        return lastActiveSteps;
    }

    public synchronized void moveNext(int maxDevices) {
        if (!hasNext()) return;

        int parallelism = 1;
        if (NetworkInfo.isParallelEnabled()) {
            parallelism = info.getParallelProcessorCount() + 1;
            parallelism = Math.min(parallelism, NetworkInfo.getMaxParallelism());
        }

        if (stepDependencies.isEmpty()) {
            parallelism = 1;
        }

        List<CraftStep> readySteps = getReadySteps(parallelism);
        if (readySteps.isEmpty()) {
            cleanupCompletedSteps();
            return;
        }

        lastActiveSteps = List.copyOf(readySteps);

        if (isCancelling) {
            handleCancellation();
            menu.getContents();
            if (!menu.getInventory().getViewers().isEmpty()) refreshGUI(54);
            return;
        }

        List<StepProcessResult> results = new ArrayList<>(readySteps.size());

        for (CraftStep step : readySteps) {
            results.add(processStep(step, maxDevices));
        }

        if (results.contains(StepProcessResult.PROGRESSED)) {
            globalFailTimes = 0;
        } else if (shouldIncrementGlobalFail(results)) {
            globalFailTimes++;
        }

        cleanupCompletedSteps();

        if (globalFailTimes >= 32) {
            dispose();
            try {
                new AutoCraftingTask(info, recipe, count).start();
            } catch (Exception ignored) {
            }
            return;
        }

        menu.getContents();
        if (!menu.getInventory().getViewers().isEmpty()) refreshGUI(54);
    }

    private List<CraftStep> getReadySteps(int maxParallelism) {
        List<CraftStep> ready = new ArrayList<>();
        for (CraftStep step : craftingSteps) {
            if (completedSteps.contains(step)) continue;
            if (step.isCompleted()) {
                completedSteps.add(step);
                continue;
            }

            Set<CraftStep> deps = stepDependencies.get(step);
            if (deps == null || completedSteps.containsAll(deps)) {
                ready.add(step);
                if (ready.size() >= maxParallelism) break;
            }
        }
        return ready;
    }

    private void cleanupCompletedSteps() {
        Iterator<CraftStep> it = craftingSteps.iterator();
        while (it.hasNext()) {
            CraftStep step = it.next();
            if (step.isCompleted()) {
                completedSteps.add(step);
                it.remove();
            }
        }
    }

    private boolean collectFinishedOutput(
            @Nonnull IMERealCraftDevice device, @Nonnull Block deviceBlock, @Nonnull CraftingRecipe recipe) {
        ItemStorage output = device.finishCrafting(deviceBlock);
        ItemRequest[] outputRequests = ItemUtils.createRequests(recipe.getOutputAmounts());
        if (!output.contains(outputRequests)) return false;
        storage.addItem(output.getStorageUnsafe());
        return true;
    }

    private void handleCancellation() {
        boolean anyRunning = false;
        for (CraftStep step : craftingSteps) {
            if (step.getRunning() > 0 || step.getVirtualRunning() > 0) {
                anyRunning = true;
                CraftingRecipe nextRecipe = step.getRecipe();
                CraftType craftType = nextRecipe.getCraftType();

                if (craftType.isProcess()) {
                    Set<Location> toRemove = new HashSet<>();
                    for (Location deviceLoc : step.getRunningDevices()) {
                        Block deviceBlock = deviceLoc.getBlock();
                        var blockData = StorageCacheUtils.getBlock(deviceLoc);
                        if (blockData == null) {
                            ItemHashMap<Long> refund = new ItemHashMap<>();
                            for (Map.Entry<ItemKey, Long> entry :
                                    nextRecipe.getInputAmounts().keyEntrySet()) {
                                refund.putKey(entry.getKey(), entry.getValue());
                            }
                            storage.addItem(refund);
                            toRemove.add(deviceLoc);
                            continue;
                        }
                        SlimefunItem sfItem = SlimefunItem.getById(blockData.getSfId());
                        if (!(sfItem instanceof IMERealCraftDevice device)) {
                            ItemHashMap<Long> refund = new ItemHashMap<>();
                            for (Map.Entry<ItemKey, Long> entry :
                                    nextRecipe.getInputAmounts().keyEntrySet()) {
                                refund.putKey(entry.getKey(), entry.getValue());
                            }
                            storage.addItem(refund);
                            toRemove.add(deviceLoc);
                            continue;
                        }
                        if (device.isFinished(deviceBlock)) {
                            CraftingRecipe finished = device.getFinishedCraftingRecipe(deviceBlock);
                            if (finished != null && finished.equals(nextRecipe)) {
                                if (collectFinishedOutput(device, deviceBlock, nextRecipe)) {
                                    toRemove.add(deviceLoc);
                                }
                            }
                        }
                    }
                    for (Location loc : toRemove) {
                        step.removeRunningDevice(loc);
                    }
                }

                if (step.getVirtualRunning() > 0) {
                    ItemHashMap<Long> resultItems = new ItemHashMap<>();
                    for (Map.Entry<ItemKey, Long> entry :
                            nextRecipe.getInputAmounts().keyEntrySet()) {
                        resultItems.putKey(entry.getKey(), entry.getValue() * step.getVirtualRunning());
                    }
                    storage.addItem(resultItems);
                    step.setVirtualRunning(0);
                }
            }
        }

        if (!anyRunning) {
            dispose();
            return;
        }

        cancelFailTimes++;
        if (cancelFailTimes >= 64) {
            for (CraftStep step : craftingSteps) {
                if (step.getRunning() > 0) {
                    CraftingRecipe nextRecipe = step.getRecipe();
                    int remaining = step.getRunning();
                    ItemHashMap<Long> refund = new ItemHashMap<>();
                    for (Map.Entry<ItemKey, Long> entry :
                            nextRecipe.getInputAmounts().keyEntrySet()) {
                        refund.putKey(entry.getKey(), entry.getValue() * remaining);
                    }
                    storage.addItem(refund);
                    for (Location loc : new HashSet<>(step.getRunningDevices())) {
                        step.removeRunningDevice(loc);
                    }
                }
            }
            dispose();
        }
    }

    private StepProcessResult processStep(CraftStep step, int maxDevices) {
        CraftingRecipe nextRecipe = step.getRecipe();
        CraftType craftType = nextRecipe.getCraftType();
        boolean doCraft = !isCancelling;
        boolean hasProgress = false;
        boolean hasWaiting = false;

        if (step.getAmount() <= 0) {
            if (step.isIdle()) {
                return StepProcessResult.BLOCKED;
            }
            doCraft = false;
        }

        List<Location> holderLocations = info.getRecipeToHolders().getOrDefault(nextRecipe, Collections.emptyList());

        if (craftType.isProcess()) {
            Set<Location> invalidDevices = new HashSet<>();
            for (Location deviceLoc : step.getRunningDevices()) {
                Block deviceBlock = deviceLoc.getBlock();
                var blockData = StorageCacheUtils.getBlock(deviceLoc);
                if (blockData == null) {
                    invalidDevices.add(deviceLoc);
                    continue;
                }
                SlimefunItem sfItem = SlimefunItem.getById(blockData.getSfId());
                if (!(sfItem instanceof IMERealCraftDevice device)) {
                    invalidDevices.add(deviceLoc);
                    continue;
                }
                if (device.isFinished(deviceBlock)) {
                    CraftingRecipe finished = device.getFinishedCraftingRecipe(deviceBlock);
                    if (finished != null && finished.equals(nextRecipe)) {
                        if (collectFinishedOutput(device, deviceBlock, finished)) {
                            invalidDevices.add(deviceLoc);
                            hasProgress = true;
                        } else {
                            hasWaiting = true;
                        }
                    } else {
                        hasWaiting = true;
                    }
                } else {
                    hasWaiting = true;
                }
            }
            for (Location loc : invalidDevices) {
                step.removeRunningDevice(loc);
            }

            if (doCraft) {
                Map<Location, Block[]> deviceCache = info.getCachedCraftingDevices();
                for (Location location : holderLocations) {
                    IMECraftHolder holder =
                            SlimeAEPlugin.getNetworkData().AllCraftHolders.get(location);
                    if (holder == null) continue;
                    Block[] devices = deviceCache.get(location);
                    if (devices == null) devices = holder.getCraftingDevices(location.getBlock());
                    for (Block deviceBlock : devices) {
                        if (step.getAmount() <= 0 || step.getRunning() >= maxDevices) break;
                        var blockData = StorageCacheUtils.getBlock(deviceBlock.getLocation());
                        if (blockData == null) continue;
                        SlimefunItem sfItem = SlimefunItem.getById(blockData.getSfId());
                        if (!(sfItem instanceof IMERealCraftDevice device)) continue;
                        if (!device.isSupport(deviceBlock, nextRecipe)) continue;
                        if (device.canStartCrafting(deviceBlock, nextRecipe)) {
                            ItemRequest[] inputRequests = ItemUtils.createRequests(nextRecipe.getInputAmounts());
                            if (storage.contains(inputRequests)) {
                                storage.takeItem(inputRequests);
                                if (device.startCrafting(deviceBlock, nextRecipe)) {
                                    step.addRunningDevice(deviceBlock.getLocation());
                                    step.decreaseAmount(1);
                                    hasProgress = true;
                                } else {
                                    ItemHashMap<Long> refund = new ItemHashMap<>();
                                    for (Map.Entry<ItemKey, Long> re :
                                            nextRecipe.getInputAmounts().keyEntrySet()) {
                                        refund.putKey(re.getKey(), re.getValue());
                                    }
                                    storage.addItem(refund);
                                }
                            }
                        }
                    }
                }
            }
        }

        int totalSpeed = info.getVirtualCraftingDeviceSpeeds().getOrDefault(craftType, 0);
        int used = info.getVirtualCraftingDeviceUsed().getOrDefault(craftType, 0);
        int available = totalSpeed - used;
        if (available > 0) {
            long neededSpeed = Math.min(step.getVirtualRunning() * 4L, maxDevices * 4L);
            int speed = totalSpeed;
            if (speed > maxDevices * 4) speed = maxDevices * 4;
            if (speed > neededSpeed) speed = (int) neededSpeed;
            if (speed > available) speed = available;

            step.addVirtualProcess(speed);
            info.getVirtualCraftingDeviceUsed().put(craftType, used + speed);
        }

        int result = Math.min(step.getVirtualProcess() / 4, step.getVirtualRunning());
        step.setVirtualProcess(step.getVirtualProcess() - result * 4);

        step.setVirtualRunning(step.getVirtualRunning() - result);
        ItemHashMap<Long> outputAmounts = nextRecipe.getOutputAmounts();
        ItemHashMap<Long> inputAmounts = nextRecipe.getInputAmounts();
        ItemHashMap<Long> resultItems = new ItemHashMap<>();
        for (Map.Entry<ItemKey, Long> entry : outputAmounts.keyEntrySet()) {
            resultItems.putKey(entry.getKey(), entry.getValue() * result);
        }
        storage.addItem(resultItems);
        if (result > 0) hasProgress = true;

        long actualAmount = Math.min(maxDevices - step.getVirtualRunning(), step.getAmount());
        if (actualAmount > 0) {
            ItemHashMap<Long> neededItems = new ItemHashMap<>();
            for (Map.Entry<ItemKey, Long> entry : inputAmounts.keyEntrySet()) {
                neededItems.putKey(entry.getKey(), entry.getValue() * actualAmount);
            }

            ItemRequest[] requests = ItemUtils.createRequests(neededItems);
            if (storage.contains(requests)) {
                boolean hasRealDevices = false;
                if (craftType.isProcess()) {
                    for (Location loc : holderLocations) {
                        Block[] devs = info.getCachedCraftingDevices().get(loc);
                        if (devs != null) {
                            for (Block db : devs) {
                                var bd = StorageCacheUtils.getBlock(db.getLocation());
                                if (bd == null) continue;
                                SlimefunItem si = SlimefunItem.getById(bd.getSfId());
                                if (si instanceof IMERealCraftDevice) {
                                    hasRealDevices = true;
                                    break;
                                }
                            }
                        }
                        if (hasRealDevices) break;
                    }
                }
                if (doCraft && (!craftType.isProcess() || !hasRealDevices)) {
                    storage.takeItem(requests);
                    step.setVirtualRunning(step.getVirtualRunning() + (int) actualAmount);
                    step.decreaseAmount(actualAmount);
                    return StepProcessResult.PROGRESSED;
                }
            }
        }

        if (hasProgress) return StepProcessResult.PROGRESSED;
        if (hasWaiting || step.getVirtualRunning() > 0) return StepProcessResult.WAITING;
        return StepProcessResult.BLOCKED;
    }

    public void showGUI(Player player) {
        refreshGUI(54);
        menu.open(player);
    }

    public void refreshGUI(int maxSize) {
        refreshGUI(maxSize, true);
    }

    public void refreshGUI(int maxSize, boolean cancelButton) {
        if (cancelButton) maxSize--;
        List<CraftStep> process = getCraftingSteps();
        List<CraftStep> process2 = new ArrayList<>();
        if (process.size() > maxSize - 1) {
            process2 = process.subList(maxSize, process.size());
            process = process.subList(0, maxSize);
        }

        int filledUpTo = -1;

        for (int i = 0; i < process.size(); i++) {
            CraftStep item = process.get(i);
            ItemStack[] itemStacks = item.getRecipe().getOutput();
            ItemStack itemStack;
            if (itemStacks.length == 1) {
                itemStack = itemStacks[0].clone();
            } else {
                itemStack = new AdvancedCustomItemStack(
                        Material.BARREL,
                        "&e&l多物品",
                        Arrays.stream(itemStacks)
                                .map(x -> "  &e- &f" + ItemUtils.getItemName(x) + "&f x " + x.getAmount() + "次")
                                .toArray(String[]::new));
            }
            ItemMeta meta = itemStack.getItemMeta();
            List<String> lore = meta.getLore();
            if (lore == null) lore = new ArrayList<>();
            lore.add("");
            lore.add("&a計劃合成 &e" + item.getAmount() + "&a次");
            if (item.getRunning() + item.getVirtualRunning() != 0)
                lore.add("&a合成中 &e" + (item.getRunning() + item.getVirtualRunning()));
            meta.setLore(CMIChatColor.translate(lore));
            itemStack.setItemMeta(meta);
            NBT.modify(itemStack, x -> {
                x.setBoolean(CRAFTING_KEY, true);
            });
            menu.replaceExistingItem(i, itemStack);
            menu.addMenuClickHandler(i, ChestMenuUtils.getEmptyClickHandler());
            filledUpTo = i;
        }
        // 優化，防止任務依賴配方過多時 lore 超限
        if (!process2.isEmpty()) {
            ItemStack itemStack = new AdvancedCustomItemStack(Material.BARREL, "&e&l省略" + process2.size() + "項");

            ArrayList<String> lore = new ArrayList<>();
            int maxLines = MAX_LORE_LINES - 1;
            int displayCount = Math.min(process2.size(), maxLines);
            int remaining = process2.size() - displayCount;

            for (CraftStep item : process2.subList(0, displayCount)) {
                CraftingRecipe craftingRecipe = item.getRecipe();
                SlimefunItem slimefunItem =
                        SlimefunItem.getByItem(craftingRecipe.getOutput()[0]);
                if (slimefunItem != null) {
                    lore.add("  - " + CMIChatColor.stripColor(slimefunItem.getItemName()) + " x "
                            + craftingRecipe.getOutput()[0].getAmount());
                } else {
                    lore.add("  - "
                            + CMIMaterial.get(craftingRecipe.getOutput()[0].getType())
                                    .getTranslatedName() + " x "
                            + craftingRecipe.getOutput()[0].getAmount());
                }
            }
            if (remaining > 0) {
                lore.add(CMIChatColor.translate(String.format(MORE_ITEMS_INDICATOR, remaining)));
            }
            ItemMeta meta = itemStack.getItemMeta();
            meta.setLore(CMIChatColor.translate(lore));
            itemStack.setItemMeta(meta);
            NBT.modify(itemStack, x -> {
                x.setBoolean(CRAFTING_KEY, true);
            });
            menu.replaceExistingItem(maxSize - 1, itemStack);
            menu.addMenuClickHandler(maxSize - 1, ChestMenuUtils.getEmptyClickHandler());
            filledUpTo = maxSize - 1;
        }

        // 只清空多餘的槽位（之前有內容但現在不再需要的位置），避免閃爍
        for (int i = filledUpTo + 1; i < maxSize; i++) {
            menu.replaceExistingItem(i, null);
            menu.addMenuClickHandler(i, ChestMenuUtils.getEmptyClickHandler());
        }

        if (cancelButton) {
            menu.replaceExistingItem(maxSize, MenuItems.CANCEL);
            menu.addMenuClickHandler(maxSize, (player, i1, itemStack, clickAction) -> {
                if (isCancelling) {
                    dispose();
                    player.sendMessage(CMIChatColor.translate("&a&l成功強制取消了合成任務"));
                    player.closeInventory();
                    return false;
                }

                isCancelling = true;
                player.sendMessage(CMIChatColor.translate("&a&l開始取消合成任務"));
                player.closeInventory();
                return false;
            });
        }
        // build inventory
        menu.getContents();
    }

    public boolean start() {
        if (!SlimeAEPlugin.getNetworkData().AllNetworkData.contains(info)) return false;

        if (info.getAutoCraftingSessions().contains(this)) return true;

        AutoCraftingTaskStartingEvent e = new AutoCraftingTaskStartingEvent(this);
        Bukkit.getPluginManager().callEvent(e);

        menu.addMenuCloseHandler(player -> {});

        info.getAutoCraftingSessions().add(this);
        return true;
    }

    public AEMenu getMenu() {
        return menu;
    }

    @Override
    public synchronized void dispose() {
        if (taskState == TaskState.DISPOSED) return;
        taskState = TaskState.DISPOSED;

        if (SlimeAEPlugin.getCraftTaskPersistence() != null) {
            SlimeAEPlugin.getCraftTaskPersistence().delete(taskId);
        }

        AutoCraftingTaskDisposingEvent e = new AutoCraftingTaskDisposingEvent(this);
        Bukkit.getPluginManager().callEvent(e);

        info.getAutoCraftingSessions().remove(this);

        // 把材料直接推回 StorageCollection（而非通過 tempStorage 間接轉移），
        // 確保物品立即回到真實存儲中，避免以下問題：
        // 1. tempStorage 的 addItem 與 updateTempStorage 的 takeItem 併發競態導致物品丟失或不可見
        // 2. getStorageUnsafe() 緩存 (F3) 過期導致快照中不含已歸還物品
        // 3. notIncluded 負面緩存導致 takeItem/contains 錯誤跳過已歸還物品
        ItemHashMap<Long> toReturn = new ItemHashMap<>(storage.getStorageUnsafe());

        // === 調試日誌 ===
        java.util.logging.Logger debugLog = SlimeAEPlugin.getInstance().getLogger();
        if (SlimeAEPlugin.isDebug()) {
            debugLog.info("[AutoCraft-Debug] === dispose() 開始歸還物品 ===");
            for (Map.Entry<ItemKey, Long> de : toReturn.keyEntrySet()) {
                if (de.getValue() > 0) {
                    debugLog.info("[AutoCraft-Debug] 待歸還: "
                            + ItemUtils.getItemName(de.getKey().getItemStack()) + " = " + de.getValue());
                }
            }
        }
        // === 調試日誌結束 ===

        StorageCollection currentStorage = info.getStorage();
        currentStorage.clearNotIncluded();
        currentStorage.clearTakeAndPushCache();
        currentStorage.pushItem(toReturn);
        // pushItem 會將剩餘量寫回 toReturn 的 entry 中，
        // 推不進去的物品放入 tempStorage 作為後備
        ItemUtils.trim(toReturn);

        // === 調試日誌 ===
        if (!toReturn.isEmpty()) {
            if (SlimeAEPlugin.isDebug()) {
                debugLog.info("[AutoCraft-Debug] pushItem後仍有剩餘（將放入tempStorage）:");
                for (Map.Entry<ItemKey, Long> de : toReturn.keyEntrySet()) {
                    debugLog.info("[AutoCraft-Debug]   剩餘: "
                            + ItemUtils.getItemName(de.getKey().getItemStack()) + " = " + de.getValue());
                }
            }
            synchronized (info) {
                info.getTempStorage().addItem(toReturn, true);
            }
        } else {
            if (SlimeAEPlugin.isDebug()) {
                debugLog.info("[AutoCraft-Debug] 所有物品已成功推回存儲");
            }
        }
        // === 調試日誌結束 ===

        currentStorage.invalidateStorageCache();

        // === 調試日誌: 驗證歸還後存儲 ===
        if (SlimeAEPlugin.isDebug()) {
            currentStorage.invalidateStorageCache();
            ItemHashMap<Long> afterReturn = currentStorage.getStorageUnsafe();
            debugLog.info("[AutoCraft-Debug] 歸還後存儲快照:");
            for (Map.Entry<ItemKey, Long> de : afterReturn.keyEntrySet()) {
                if (de.getValue() > 0) {
                    debugLog.info("[AutoCraft-Debug]   "
                            + ItemUtils.getItemName(de.getKey().getItemStack()) + " = " + de.getValue());
                }
            }
            debugLog.info("[AutoCraft-Debug] === dispose() 完成 ===");
        }

        Bukkit.getScheduler()
                .runTask(SlimeAEPlugin.getInstance(), () -> menu.getInventory().close());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AutoCraftingTask other)) return false;
        return taskId.equals(other.taskId);
    }

    @Override
    public int hashCode() {
        return taskId.hashCode();
    }
}
