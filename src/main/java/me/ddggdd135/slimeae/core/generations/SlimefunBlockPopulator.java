package me.ddggdd135.slimeae.core.generations;

import io.github.thebusybiscuit.slimefun4.api.items.SlimefunItem;
import io.github.thebusybiscuit.slimefun4.implementation.Slimefun;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import javax.annotation.Nonnull;
import me.ddggdd135.slimeae.SlimeAEPlugin;
import me.ddggdd135.slimeae.core.recipes.SlimefunAERecipeTypes;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.generator.BlockPopulator;

public class SlimefunBlockPopulator extends BlockPopulator {
    private static boolean enableOreGen;
    private static volatile List<OreGenerator> generators = null;

    public static void reloadConfig() {
        enableOreGen = SlimeAEPlugin.getInstance().getConfig().getBoolean("world-gen.enable-ore-gen", true);
        LazyOres.reloadConfig();
    }

    /** 所有世界生成礦物 (只建立一次, 原本每個新區塊都要掃描全部 Slimefun 物品)。 */
    @Nonnull
    public static List<OreGenerator> getGenerators() {
        List<OreGenerator> list = generators;
        if (list != null) return list;
        List<OreGenerator> tmp = new ArrayList<>();
        for (SlimefunItem slimefunItem : Slimefun.getRegistry().getEnabledSlimefunItems()) {
            if (slimefunItem.getRecipeType() == SlimefunAERecipeTypes.WORLD_GENERATING) {
                tmp.add(new OreGenerator(slimefunItem.getItem(), 8, 64));
            }
        }
        list = Collections.unmodifiableList(tmp);
        generators = list;
        return list;
    }

    @Override
    public void populate(@Nonnull World world, @Nonnull Random random, @Nonnull Chunk source) {
        // 使用緩存的配置值
        if (!enableOreGen) {
            return;
        }

        try {
            for (OreGenerator generator : getGenerators()) {
                generator.populate(world, random, source);
            }
        } catch (Exception ignored) {
        }
    }
}
