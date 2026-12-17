package me.ddggdd135.slimeae.integrations;

import com.balugaq.netex.api.data.SuperRecipe;
import com.ytdd9527.networksexpansion.core.machines.AbstractManualCrafter;
import com.ytdd9527.networksexpansion.implementation.ExpansionItemStacks;
import com.ytdd9527.networksexpansion.implementation.machines.manual.ExpansionWorkbench;
import io.github.sefiraat.networks.slimefun.NetworksSlimefunItemStacks;
import io.github.sefiraat.networks.slimefun.network.NetworkQuantumWorkbench;
import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.utils.SlimefunUtils;
import java.util.List;
import me.ddggdd135.slimeae.api.autocraft.CraftType;
import me.ddggdd135.slimeae.utils.RecipeUtils;
import org.bukkit.inventory.ItemStack;

public final class NetworksExpansionRecipeRegistration {
    public static void register() {
        RecipeUtils.registerType(
                CraftType.NETWORKS_EXPANSION_WORKBENCH,
                ExpansionWorkbench.TYPE,
                SlimefunItem.getByItem(ExpansionItemStacks.NETWORKS_EXPANSION_WORKBENCH));
    }

    public static void registerQuantumWorkbench() {
        RecipeUtils.registerType(
                CraftType.QUANTUM_WORKBENCH,
                NetworkQuantumWorkbench.TYPE,
                SlimefunItem.getByItem(NetworksSlimefunItemStacks.NETWORK_QUANTUM_WORKBENCH));
    }

    private static volatile Boolean abstractManualCrafterAvailable;

    /**
     * NetworksExpansion 2.1.138 起 AbstractManualCrafter 位於 core.machines（舊版在 core.items.machines）；若已安裝的版本不同仍可能找不到（版本不符時會丟 NoClassDefFoundError），
     * 所以先檢查類別是否存在並快取結果，不存在就視為「不是」，讓配方查詢走原本的其他分支。
     */
    private static boolean isAbstractManualCrafterAvailable() {
        Boolean available = abstractManualCrafterAvailable;
        if (available == null) {
            try {
                Class.forName(
                        "com.ytdd9527.networksexpansion.core.machines.AbstractManualCrafter",
                        false,
                        NetworksExpansionRecipeRegistration.class.getClassLoader());
                available = true;
            } catch (ClassNotFoundException | LinkageError e) {
                available = false;
            }
            abstractManualCrafterAvailable = available;
        }
        return available;
    }

    public static boolean isAbstractManualCrafter(SlimefunItem slimefunItem) {
        if (!isAbstractManualCrafterAvailable()) return false;
        try {
            return slimefunItem instanceof AbstractManualCrafter;
        } catch (LinkageError e) {
            abstractManualCrafterAvailable = false;
            return false;
        }
    }

    public static List<ItemStack[]> getInputs(SlimefunItem slimefunItem) {
        AbstractManualCrafter crafter = (AbstractManualCrafter) slimefunItem;
        return crafter.getRecipes().stream().map(SuperRecipe::getInput).toList();
    }

    public static ItemStack[] getOutputs(SlimefunItem slimefunItem, ItemStack[] inputs) {
        AbstractManualCrafter crafter = (AbstractManualCrafter) slimefunItem;
        List<SuperRecipe> recipes = crafter.getRecipes();
        i:
        for (SuperRecipe recipe : recipes) {
            ItemStack[] in = recipe.getInput();
            for (int i = 0; i < Math.max(in.length, inputs.length); i++) {
                ItemStack x = null;
                ItemStack y = null;
                if (in.length > i) {
                    x = in[i];
                }
                if (inputs.length > i) {
                    y = inputs[i];
                }
                if (!SlimefunUtils.isItemSimilar(x, y, true, false)) {
                    continue i;
                }
            }

            return recipe.getOutput();
        }
        return null;
    }
}
