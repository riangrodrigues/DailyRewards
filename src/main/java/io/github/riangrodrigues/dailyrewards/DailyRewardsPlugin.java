package io.github.riangrodrigues.dailyrewards;

import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.logging.Level;

public final class DailyRewardsPlugin extends JavaPlugin {

    private volatile RewardConfig rewardConfig;
    private RewardStore store;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.rewardConfig = RewardConfig.load(getConfig(), getLogger());

        Path dbPath = getDataFolder().toPath().resolve("rewards.db");
        this.store = new RewardStore(dbPath);
        try {
            this.store.init();
        } catch (SQLException e) {
            getLogger().log(Level.SEVERE, "Could not initialize SQLite database; disabling DailyRewards.", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        RewardGui gui = new RewardGui(this);
        getServer().getPluginManager().registerEvents(gui, this);

        PluginCommand cmd = getCommand("daily");
        if (cmd != null) {
            DailyCommand dailyCommand = new DailyCommand(this, gui);
            cmd.setExecutor(dailyCommand);
            cmd.setTabCompleter(dailyCommand);
        }

        getLogger().info("DailyRewards enabled (SQLite async storage ready).");
    }

    @Override
    public void onDisable() {
        if (store != null) {
            store.close();
        }
    }

    public void reloadRewardConfig() {
        reloadConfig();
        this.rewardConfig = RewardConfig.load(getConfig(), getLogger());
    }

    public RewardConfig rewardConfig() {
        return rewardConfig;
    }

    public RewardStore store() {
        return store;
    }
}
