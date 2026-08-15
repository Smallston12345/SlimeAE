package me.ddggdd135.slimeae.core.items;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItemStack;
import io.github.thebusybiscuit.slimefun4.libraries.dough.items.CustomItemStack;
import me.ddggdd135.guguslimefunlib.items.AdvancedCustomItemStack;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;

public class MenuItems {
    public static final SlimefunItemStack EMPTY = new SlimefunItemStack(
            "_AE_MN_EMPTY_", new AdvancedCustomItemStack(Material.LIGHT_GRAY_STAINED_GLASS_PANE, " "));
    public static final SlimefunItemStack SETTING = new SlimefunItemStack(
            "_AE_MN_SETTING_", new AdvancedCustomItemStack(Material.GREEN_STAINED_GLASS_PANE, "{#Spring_Green}物品設置槽位"));
    public static final SlimefunItemStack PATTERN = new SlimefunItemStack(
            "_AE_MN_PATTERN_", new AdvancedCustomItemStack(Material.GREEN_STAINED_GLASS_PANE, "{#Spring_Green}編碼樣板槽位"));
    public static final SlimefunItemStack CARD = new SlimefunItemStack(
            "_AE_MN_CARD_", new AdvancedCustomItemStack(Material.GREEN_STAINED_GLASS_PANE, "{#Spring_Green}升級卡槽位"));
    public static final SlimefunItemStack STORAGE_CELL = new SlimefunItemStack(
            "_AE_MN_STORAGE_CELL_",
            new AdvancedCustomItemStack(Material.GREEN_STAINED_GLASS_PANE, "{#Spring_Green}存儲元件槽位"));
    public static final SlimefunItemStack DISTANCE = new SlimefunItemStack(
            "_AE_MN_DISTANCE_",
            new AdvancedCustomItemStack(
                    Material.REDSTONE_TORCH, "{#Spring_Green}距離設置", "", "&e用多少數量的物品點擊這裏 就能將距離設置為多少"));

    public static final SlimefunItemStack PAGE_PREVIOUS_STACK = new SlimefunItemStack(
            "_AE_MN_PAGE_PREVIOUS_STACK_", new AdvancedCustomItemStack(Material.RED_STAINED_GLASS_PANE, "&c上一頁"));

    public static final SlimefunItemStack PAGE_NEXT_STACK = new SlimefunItemStack(
            "_AE_MN_PAGE_NEXT_STACK_", new AdvancedCustomItemStack(Material.LIME_STAINED_GLASS_PANE, "&a下一頁"));
    public static final SlimefunItemStack INPUT_MODE = new SlimefunItemStack(
            "_AE_MN_INPUT_MODE_",
            new AdvancedCustomItemStack(Material.LIME_STAINED_GLASS_PANE, "&a輸入模式", "", "&e左側存儲元件的物品將會輸入AE網絡"));

    public static final SlimefunItemStack OUTPUT_MODE = new SlimefunItemStack(
            "_AE_MN_OUTPUT_MODE_",
            new AdvancedCustomItemStack(Material.RED_STAINED_GLASS_PANE, "&a輸出模式", "", "&eAE網絡中的物品將會輸出到左側存儲元件"));

    public static final SlimefunItemStack CHANGE_SORT_STACK = new SlimefunItemStack(
            "_AE_MN_CHANGE_SORT_STACK_", new AdvancedCustomItemStack(Material.BLUE_STAINED_GLASS_PANE, "&e更改排序方式"));

    public static final SlimefunItemStack FILTER_STACK = new SlimefunItemStack(
            "_AE_MN_FILTER_STACK_",
            new AdvancedCustomItemStack(Material.NAME_TAG, "&e設置過濾器", "", "&e右鍵清除過濾器", "&aShift點擊將在粘液書中搜索當前物品"));
    public static final SlimefunItemStack PUSH_BACK = new SlimefunItemStack(
            "_AE_MN_PUSH_BACK_", new AdvancedCustomItemStack(Material.BARRIER, "&c&l點擊將物品返回ME網絡"));
    public static final ItemStack CRAFT_ITEM =
            new CustomItemStack(Material.LIME_STAINED_GLASS_PANE, "&a合成按鈕", "", "&7> 單擊合成");
    public static final ItemStack RECIPE_SELECT =
            new AdvancedCustomItemStack(Material.KNOWLEDGE_BOOK, "&a選擇配方", "", "&e放入材料後點擊", "&e點擊搜索可合成的配方", "&7> 單擊打開");
    public static final ItemStack VANILLA_CRAFTING_TABLE =
            new AdvancedCustomItemStack(Material.CRAFTING_TABLE, "&e原版工作台", "", "&e支持原版工作台配方", "&7> 單擊切換類型");
    public static final ItemStack VANILLA_FURNACE =
            new AdvancedCustomItemStack(Material.FURNACE, "&6原版熔爐", "", "&e支持原版熔爐配方", "&7> 單擊切換類型");
    public static final ItemStack VANILLA_BLAST_FURNACE =
            new AdvancedCustomItemStack(Material.BLAST_FURNACE, "&b原版高爐", "", "&e支持原版高爐配方", "&7> 單擊切換類型");
    public static final ItemStack VANILLA_SMOKER =
            new AdvancedCustomItemStack(Material.SMOKER, "&e原版煙燻爐", "", "&e支持原版煙燻爐配方", "&7> 單擊切換類型");
    public static final ItemStack VANILLA_STONECUTTER = new AdvancedCustomItemStack(
            Material.STONECUTTER, "&7原版切石機", "", "&e支持原版切石機配方", "&a放入材料後自動匹配產物", "&7> 單擊切換類型");
    public static final SlimefunItemStack ACCEPT = new SlimefunItemStack(
            "_AE_MN_ACCEPT_", new AdvancedCustomItemStack(Material.LIME_STAINED_GLASS_PANE, "&a&l確認"));
    public static final SlimefunItemStack CANCEL = new SlimefunItemStack(
            "_AE_MN_CANCEL_", new AdvancedCustomItemStack(Material.RED_STAINED_GLASS_PANE, "&c&l取消"));
    public static final SlimefunItemStack ME_SECURITY_TERMINAL_DESCRIPTION = new SlimefunItemStack(
            "_AE_MN_ME_SECURITY_TERMINAL_DESCRIPTION_",
            new AdvancedCustomItemStack(Material.LIME_STAINED_GLASS_PANE, "&a&l將無線終端放在上方以綁定"));
    public static final SlimefunItemStack CRAFTING_OUTPUT_BORDER = new SlimefunItemStack(
            "_AE_MN_CRAFTING_OUTPUT_BORDER_", new AdvancedCustomItemStack(Material.END_CRYSTAL, "&d配方輸出槽"));
    public static final SlimefunItemStack REVERSED = new SlimefunItemStack(
            "_AE_MN_REVERSED_", new AdvancedCustomItemStack(Material.LIME_STAINED_GLASS_PANE, "&e反向模式", "", "&e點擊切換"));
    public static final SlimefunItemStack FUZZY = new SlimefunItemStack(
            "_AE_MN_FUZZY_", new AdvancedCustomItemStack(Material.LIME_STAINED_GLASS_PANE, "&e模糊模式", "", "&e點擊切換"));
    public static final SlimefunItemStack CANNOT_NOW =
            new SlimefunItemStack("_AE_MN_CANNOT_NOW_", new AdvancedCustomItemStack(Material.BARRIER, "&c&l現在不行"));
    public static final SlimefunItemStack JEG_RECIPE_BUTTON = new SlimefunItemStack(
            "_AE_JEG_RECIPE_BUTTON_", new AdvancedCustomItemStack(Material.KNOWLEDGE_BOOK, "&6配方補全", "&7點擊打開配方補全界面"));
    public static final SlimefunItemStack JEG_FINDING_BUTTON = new SlimefunItemStack(
            "_AE_JEG_FINDING_BUTTON_",
            new AdvancedCustomItemStack(Material.KNOWLEDGE_BOOK, "&6高級物品查找", "&7點擊打開高級物品查找界面"));
    public static final SlimefunItemStack JEG_PATTERN_ENCODE_BUTTON = new SlimefunItemStack(
            "_AE_JEG_PATTERN_ENCODE_BUTTON_",
            new AdvancedCustomItemStack(Material.KNOWLEDGE_BOOK, "&6配方編碼", "&7點擊打開粘液科技指南", "&7選擇物品後自動編碼樣板"));
    public static final NamespacedKey MENU_ITEM = new NamespacedKey(SlimeAEPlugin.getInstance(), "menu_item");
}
