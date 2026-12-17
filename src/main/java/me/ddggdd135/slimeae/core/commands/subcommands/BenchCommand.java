package me.ddggdd135.slimeae.core.commands.subcommands;

import java.util.List;
import java.util.function.Consumer;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import me.ddggdd135.guguslimefunlib.libraries.colors.CMIChatColor;
import me.ddggdd135.slimeae.api.SubCommand;
import me.ddggdd135.slimeae.core.bench.BenchManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * /ae bench build [匯流排數=16] [距離=16] [網路數=1] [每種物品數量|full=100000] [每格設定數量=16]
 * /ae bench check | status | clear
 */
public class BenchCommand extends SubCommand {
    @Override
    @Nonnull
    public String getName() {
        return "bench";
    }

    @Override
    @Nonnull
    public String getDescription() {
        return "一鍵搭建鏈式匯流排壓測場並核對物品總數 (僅限測試服)";
    }

    @Override
    @Nonnull
    public String getUsage() {
        return "/ae bench <build [匯流排數] [距離] [網路數] [每種數量|full] [每格設定數]|check|status|clear>";
    }

    @Override
    public boolean onCommand(
            @Nonnull CommandSender sender, @Nonnull Command command, @Nonnull String s, @Nonnull String[] args) {
        if (!sender.hasPermission("slimeae.admin")) {
            sender.sendMessage(CMIChatColor.translate("&c你沒有權限使用這個命令"));
            return false;
        }
        Consumer<String> out = msg -> sender.sendMessage(CMIChatColor.translate(msg));
        if (args.length < 2) {
            out.accept("&e用法: " + getUsage());
            return false;
        }
        switch (args[1].toLowerCase()) {
            case "build" -> {
                if (!(sender instanceof Player player)) {
                    out.accept("&c請在遊戲內執行 (會在你腳下往 +X / +Z 方向搭建)");
                    return false;
                }
                try {
                    int buses = clamp(arg(args, 2, 16), 1, 64);
                    int distance = clamp(arg(args, 3, 16), 1, 64);
                    int networks = clamp(arg(args, 4, 1), 1, 32);
                    boolean full = args.length > 5 && args[5].equalsIgnoreCase("full");
                    long perType = full ? 0 : Math.max(1, argLong(args, 5, 100_000L));
                    int perSlot = clamp(arg(args, 6, 16), 1, 64);
                    long blocks = (long) networks * ((long) buses * (distance + 2) + 2L * (buses + 1) + distance + 4);
                    if (blocks > 20000) {
                        out.accept("&e注意: 約 " + blocks + " 個方塊, 放置當下伺服器會卡住幾秒, 屬正常現象");
                    }
                    out.accept("&e開始搭建: " + networks + " 個網路 × " + buses + " 組匯流排 × 距離 " + distance
                            + (full ? ", 滿倉模式" : ", 每種物品 " + perType) + ", 每格設定 " + perSlot);
                    BenchManager.build(player.getLocation(), buses, distance, networks, perType, full, perSlot, out);
                } catch (NumberFormatException e) {
                    out.accept("&c參數必須是數字: " + e.getMessage());
                }
            }
            case "check" -> BenchManager.check(out);
            case "status" -> BenchManager.status(out);
            case "clear" -> BenchManager.clear(out);
            default -> out.accept("&e用法: " + getUsage());
        }
        return true;
    }

    private static int arg(String[] args, int i, int def) {
        return args.length > i ? Integer.parseInt(args[i]) : def;
    }

    private static long argLong(String[] args, int i, long def) {
        return args.length > i ? Long.parseLong(args[i]) : def;
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    @Override
    @Nullable public List<String> onTabComplete(
            @Nonnull CommandSender sender, @Nonnull Command command, @Nonnull String s, @Nonnull String[] args) {
        if (args.length == 2) return List.of("build", "check", "status", "clear");
        if (args.length > 2 && args[1].equalsIgnoreCase("build")) {
            return switch (args.length) {
                case 3 -> List.of("16", "32", "64");
                case 4 -> List.of("16", "32", "64");
                case 5 -> List.of("1", "4", "9", "16", "32");
                case 6 -> List.of("100000", "full");
                case 7 -> List.of("16", "64");
                default -> List.of();
            };
        }
        return List.of();
    }
}
