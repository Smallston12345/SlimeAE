package me.ddggdd135.slimeae.core.slimefun;

import io.github.thebusybiscuit.slimefun4.api.items.ItemGroup;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.api.recipes.RecipeType;
import javax.annotation.Nonnull;
import me.ddggdd135.guguslimefunlib.api.interfaces.InventoryBlock;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenu;
import me.mrCookieSlime.Slimefun.api.inventory.BlockMenuPreset;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

/**
 * 壓測用緩衝箱 (/ae bench)。54 格, 全部槽位同時可被物流插入與取出。
 * 刻意「不是」ME 方塊, 這樣鏈式匯入匯流排才會從它取物 (匯入會略過 ME 方塊)。
 * 沒有合成配方, 只由 /ae bench build 放置。
 */
public class BenchBuffer extends SlimefunItem implements InventoryBlock {
    public static final int[] SLOTS = new int[54];

    static {
        for (int i = 0; i < SLOTS.length; i++) SLOTS[i] = i;
    }

    public BenchBuffer(ItemGroup itemGroup, SlimefunItemStack item, RecipeType recipeType, ItemStack[] recipe) {
        super(itemGroup, item, recipeType, recipe);
        createPreset(this);
    }

    @Override
    public int[] getInputSlots() {
        return SLOTS;
    }

    @Override
    public int[] getOutputSlots() {
        return SLOTS;
    }

    @Override
    public void init(@Nonnull BlockMenuPreset preset) {
        preset.setSize(6 * 9);
    }

    @Override
    public void newInstance(@Nonnull BlockMenu menu, @Nonnull Block block) {}
}
