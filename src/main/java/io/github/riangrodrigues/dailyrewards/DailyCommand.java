package io.github.riangrodrigues.dailyrewards;

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.logging.Level;

public final class DailyCommand implements CommandExecutor, TabCompleter {

    private final DailyRewardsPlugin plugin;
    private final RewardGui gui;

    public DailyCommand(DailyRewardsPlugin plugin, RewardGui gui) {
        this.plugin = plugin;
        this.gui = gui;
    }

    @Override
    public boolean onCommand(
        @NotNull CommandSender sender,
        @NotNull Command command,
        @NotNull String label,
        @NotNull String[] args
    ) {
        RewardConfig cfg = plugin.rewardConfig();

        if (args.length >= 1) {
            String sub = args[0].toLowerCase(Locale.ROOT);
            if (sub.equals("reload")) {
                if (!sender.hasPermission("dailyrewards.admin")) {
                    sender.sendMessage(cfg.message(cfg.msgNoPermission()));
                    return true;
                }
                plugin.reloadRewardConfig();
                sender.sendMessage(plugin.rewardConfig().message(plugin.rewardConfig().msgReloaded()));
                return true;
            }
            if (sub.equals("reset") && args.length >= 2) {
                if (!sender.hasPermission("dailyrewards.admin")) {
                    sender.sendMessage(cfg.message(cfg.msgNoPermission()));
                    return true;
                }
                handleReset(sender, args[1], cfg);
                return true;
            }
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage(cfg.message(cfg.msgPlayersOnly()));
            return true;
        }
        if (!player.hasPermission("dailyrewards.use")) {
            player.sendMessage(cfg.message(cfg.msgNoPermission()));
            return true;
        }

        plugin.store().load(player.getUniqueId())
            .whenComplete((progress, err) -> Bukkit.getScheduler().runTask(plugin, () -> {
                if (!player.isOnline()) {
                    return;
                }
                if (err != null) {
                    plugin.getLogger().log(Level.SEVERE, "Failed to load daily reward progress for " + player.getName(), err);
                    player.sendMessage(cfg.message(cfg.msgStorageError()));
                    return;
                }
                gui.open(player, progress);
            }));

        return true;
    }

    private void handleReset(CommandSender sender, String targetName, RewardConfig cfg) {
        Player online = Bukkit.getPlayerExact(targetName);
        OfflinePlayer target = online != null ? online : Bukkit.getOfflinePlayerIfCached(targetName);
        if (target == null) {
            sender.sendMessage(cfg.message(cfg.msgPlayerNotFound(), Placeholder.unparsed("target", targetName)));
            return;
        }

        String displayName = target.getName() != null ? target.getName() : targetName;
        plugin.store().reset(target.getUniqueId())
            .whenComplete((ignored, err) -> Bukkit.getScheduler().runTask(plugin, () -> {
                if (err != null) {
                    plugin.getLogger().log(Level.SEVERE, "Failed to reset progress for " + displayName, err);
                    sender.sendMessage(cfg.message(cfg.msgStorageError()));
                    return;
                }
                sender.sendMessage(cfg.message(cfg.msgResetDone(), Placeholder.unparsed("target", displayName)));
            }));
    }

    @Override
    public @Nullable List<String> onTabComplete(
        @NotNull CommandSender sender,
        @NotNull Command command,
        @NotNull String alias,
        @NotNull String[] args
    ) {
        if (!sender.hasPermission("dailyrewards.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return List.of("reload", "reset").stream()
                .filter(opt -> opt.startsWith(prefix))
                .toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("reset")) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream()
                .map(Player::getName)
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix))
                .toList();
        }
        return List.of();
    }
}
