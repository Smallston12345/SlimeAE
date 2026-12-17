package me.ddggdd135.slimeae.core.slimefun.terminals;

import com.xzavier0722.mc.plugin.slimefun4.storage.controller.SlimefunBlockData;
import com.xzavier0722.mc.plugin.slimefun4.storage.util.StorageCacheUtils;
import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import io.github.thebusybiscuit.slimefun4.core.handlers.BlockBreakHandler;
import io.github.thebusybiscuit.slimefun4.implementation.handlers.SimpleBlockBreakHandler;
import io.github.thebusybiscuit.slimefun4.libraries.dough.inventory.InvUtils;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import javax.annotation.OverridingMethodsMustInvokeSuper;
import me.ddggdd135.guguslimefunlib.items.ItemKey;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.api.autocraft.CraftingRecipe;
import me.ddggdd135.slimeae.api.interfaces.IRecipeCompletableWithGuide;
import me.ddggdd135.slimeae.api.interfaces.IStorage;
import me.ddggdd135.slimeae.api.items.ItemRequest;
import me.ddggdd135.slimeae.core.NetworkInfo;
import me.ddggdd135.slimeae.core.items.MenuItems;
import me.ddggdd135.slimeae.utils.ItemUtils;
import me.ddggdd135.slimeae.utils.RecipeUtils;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ChestMenu;
import me.mrCookieSlime.CSCoreLibPlugin.general.Inventory.ClickAction;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public class MECraftingTerminal extends METerminal implements IRecipeCompletableWithGuide {
    /**
     * 每個合成終端最近一次的匹配結果。
     * matchRecipe 會被 tick、GUI 刷新以及每次點擊反覆調用，
     * 合成網格沒有變化時直接復用上次結果，避免重複走配方匹配。
     * 未匹配到配方（null）同樣會被緩存，否則放著一堆湊不出配方的材料時每 tick 都要白掃一遍。
     */
    private static final Map<Location, CraftMatchCache> craftMatchCacheMap = new ConcurrentHashMap<>();

    /** grid 為合成網格快照，recipe 可能為 null（表示這個網格湊不出配方）。 */
    private record CraftMatchCache(ItemStack[] grid, CraftingRecipe recipe) {
        private boolean matches(ItemStack[] current) {
            if (current.length != grid.length) return false;
            for (int i = 0; i < grid.length; i++) {
                ItemStack cached = grid[i];
                ItemStack now = current[i];
                boolean cachedAir = cached == null || cached.getType().isAir();
                boolean nowAir = now == null || now.getType().isAir();

                if (cachedAir || nowAir) {
                    if (cachedAir != nowAir) return false;
                    continue;
                }
                // 數量也要比對：配方匹配時 isItemSimilar 帶 checkAmount，數量變化可能改變匹配結果
                if (cached.getAmount() != now.getAmount()) return false;
                if (!cached.isSimilar(now)) return false;
            }
            return true;
        }

        private static CraftMatchCache of(ItemStack[] current, @Nullable CraftingRecipe recipe) {
            ItemStack[] snapshot = new ItemStack[current.length];
            for (int i = 0; i < current.length; i++) {
                ItemStack item = current[i];
                // 必須拷貝：getItemInSlot 返回的是庫存中的活引用，doCraft 會直接改它的數量
                snapshot[i] = item == null ? null : item.clone();
            }
            return new CraftMatchCache(snapshot, recipe);
        }
    }

    public static void clearCraftMatchCache(@Nonnull Location location) {
        craftMatchCacheMap.remove(location);
    }

    public MECraftingTerminal(ItemGroup itemGroup, SlimefunItemStack item, RecipeType recipeType, ItemStack[] recipe) {
        super(itemGroup, item, recipeType, recipe);
    }

    @Override
    public int[] getBorderSlots() {
        return new int[] {0, 1, 3, 4, 5, 14, 23, 32, 33, 34, 35, 41, 42, 44, 45, 47, 49, 50, 51, 52, 53};
    }

    @Override
    public int[] getDisplaySlots() {
        return new int[] {9, 10, 11, 12, 13, 18, 19, 20, 21, 22, 27, 28, 29, 30, 31, 36, 37, 38, 39, 40};
    }

    @Override
    public int getInputSlot() {
        return 2;
    }

    @Override
    public int getChangeSort() {
        return 47;
    }

    @Override
    public int getFilter() {
        return 45;
    }

    @Override
    public int getPagePrevious() {
        return 46;
    }

    @Override
    public int getPageNext() {
        return 48;
    }

    public int[] getCraftSlots() {
        return new int[] {6, 7, 8, 15, 16, 17, 24, 25, 26};
    }

    public int getCraftOutputSlot() {
        return 43;
    }

    public int getReturnItemSlot() {
        return 52;
    }

    @Override
    @OverridingMethodsMustInvokeSuper
    public void init(@Nonnull BlockMenuPreset preset) {
        super.init(preset);
        preset.addItem(getReturnItemSlot(), MenuItems.PUSH_BACK);
    }

    @Override
    @OverridingMethodsMustInvokeSuper
    public void newInstance(@Nonnull BlockMenu blockMenu, @Nonnull Block block) {
        super.newInstance(blockMenu, block);
        blockMenu.replaceExistingItem(getCraftOutputSlot(), MenuItems.EMPTY);
        blockMenu.addMenuClickHandler(getCraftOutputSlot(), new ChestMenu.AdvancedMenuClickHandler() {
            @Override
            public boolean onClick(
                    InventoryClickEvent inventoryClickEvent,
                    Player player,
                    int i,
                    ItemStack cursor,
                    ClickAction clickAction) {
                NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(block.getLocation());
                if (info == null) return false;
                ItemStack matched = matchItem(block);
                if (matched == null || matched.getType().isAir()) return false;
                if (cursor.getType().isAir() || SlimefunUtils.isItemSimilar(matched, cursor, true, false)) {
                    if (inventoryClickEvent.isShiftClick()) {
                        Inventory playerInventory = player.getInventory();
                        int count = 0;
                        while (matched != null
                                && !matched.getType().isAir()
                                && InvUtils.fits(
                                        playerInventory,
                                        matched,
                                        IntStream.range(0, playerInventory.getSize())
                                                .toArray())
                                && count < 64) {
                            doCraft(block);
                            playerInventory.addItem(matched);
                            matched = matchItem(block);
                            count++;
                        }
                        updateCraftingGui(block);
                    } else if (inventoryClickEvent.isLeftClick()
                            && cursor.getAmount() + matched.getAmount() <= matched.getMaxStackSize()) {
                        if (cursor.getType().isAir()
                                || (SlimefunUtils.isItemSimilar(matched, cursor, true, false)
                                        && cursor.getAmount() + matched.getAmount() <= cursor.getMaxStackSize())) {
                            ItemStack newCursor = matched.clone();
                            newCursor.add(cursor.getAmount());
                            player.setItemOnCursor(newCursor);
                            doCraft(block);
                            updateCraftingGui(block);
                        }
                    }
                }
                return false;
            }

            @Override
            public boolean onClick(Player player, int i, ItemStack itemStack, ClickAction clickAction) {
                return false;
            }
        });
        blockMenu.addMenuClickHandler(getReturnItemSlot(), (player, i, itemStack, clickAction) -> {
            NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(block.getLocation());
            if (info == null) return false;
            IStorage networkStorage = info.getStorage();
            for (int slot : getCraftSlots()) {
                ItemStack item = blockMenu.getItemInSlot(slot);
                if (item != null && !item.getType().isAir()) networkStorage.pushItem(item);
            }
            return false;
        });

        addJEGRecipeButton(blockMenu, getJEGRecipeButtonSlot());
    }

    @Override
    @OverridingMethodsMustInvokeSuper
    protected void tick(@Nonnull Block block, @Nonnull SlimefunItem item, @Nonnull SlimefunBlockData data) {
        super.tick(block, item, data);
        BlockMenu blockMenu = StorageCacheUtils.getMenu(block.getLocation());
        if (blockMenu == null) return;
        if (blockMenu.hasViewer()) updateCraftingGui(block);
    }

    public void updateCraftingGui(@Nonnull Block block) {
        BlockMenu inv = StorageCacheUtils.getMenu(block.getLocation());
        if (inv == null) return;
        ItemStack matched = matchItem(block);
        if (matched == null) {
            inv.replaceExistingItem(getCraftOutputSlot(), MenuItems.EMPTY);
            return;
        }
        inv.replaceExistingItem(getCraftOutputSlot(), ItemUtils.createDisplayItem(matched, matched.getAmount(), false));
    }

    public void doCraft(@Nonnull Block block) {
        BlockMenu blockMenu = StorageCacheUtils.getMenu(block.getLocation());
        if (blockMenu == null) return;
        NetworkInfo info = SlimeAEPlugin.getNetworkData().getNetworkInfo(block.getLocation());
        if (info == null) return;
        CraftingRecipe recipe = matchRecipe(block);
        if (recipe == null) return;
        IStorage networkStorage = info.getStorage();
        ItemStack[] input = recipe.getInput();
        for (int i = 0; i < getCraftSlots().length; i++) {
            ItemStack itemStack = blockMenu.getItemInSlot(getCraftSlots()[i]);
            if (itemStack == null || itemStack.getType().isAir()) continue;
            if (input.length > i) itemStack.setAmount(itemStack.getAmount() - input[i].getAmount());
            else {
                itemStack.setAmount(itemStack.getAmount() - 1);
                continue;
            }
            if (itemStack.getAmount() == 0) {
                ItemStack[] gotten = networkStorage
                        .takeItem(new ItemRequest(new ItemKey(input[i]), input[i].getAmount()))
                        .toItemStacks();
                if (gotten.length != 0) itemStack.setAmount(gotten[0].getAmount());
            }
        }
    }

    @Nullable public ItemStack matchItem(@Nonnull Block block) {
        CraftingRecipe recipe = matchRecipe(block);

        if (recipe == null || recipe.getOutput().length != 1) return null;
        return recipe.getOutput()[0].clone();
    }

    @Nullable public CraftingRecipe matchRecipe(@Nonnull Block block) {
        Location location = block.getLocation();
        BlockMenu inv = StorageCacheUtils.getMenu(location);
        if (inv == null) return null;

        int[] craftSlots = getCraftSlots();
        ItemStack[] inputs = new ItemStack[craftSlots.length];
        for (int i = 0; i < craftSlots.length; i++) {
            inputs[i] = inv.getItemInSlot(craftSlots[i]);
        }

        CraftMatchCache cached = craftMatchCacheMap.get(location);
        if (cached != null && cached.matches(inputs)) return cached.recipe();

        CraftingRecipe recipe = RecipeUtils.getRecipe(inputs, RecipeUtils.CRAFTING_TABLE_TYPES);
        craftMatchCacheMap.put(location, CraftMatchCache.of(inputs, recipe));
        return recipe;
    }

    @Override
    protected BlockBreakHandler onBlockBreak() {
        return new SimpleBlockBreakHandler() {

            @Override
            public void onBlockBreak(@Nonnull Block b) {
                clearCraftMatchCache(b.getLocation());
                BlockMenu blockMenu = StorageCacheUtils.getMenu(b.getLocation());

                if (blockMenu != null) {
                    blockMenu.dropItems(b.getLocation(), getInputSlot());
                    blockMenu.dropItems(b.getLocation(), getCraftSlots());
                }
            }
        };
    }

    @Override
    public boolean fastInsert() {
        return super.fastInsert();
    }

    @Override
    public int[] getIngredientSlots() {
        return getCraftSlots();
    }

    public int getJEGRecipeButtonSlot() {
        return 53;
    }

    @Override
    public int getJEGFindingButtonSlot() {
        return 49;
    }
}
