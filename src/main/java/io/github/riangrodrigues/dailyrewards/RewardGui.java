package io.github.riangrodrigues.dailyrewards;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

public final class RewardGui implements Listener {

    private static final int GUI_SIZE = 27;
    private static final int INFO_SLOT = 4;
    private static final int FIRST_DAY_SLOT = 10;

    private final DailyRewardsPlugin plugin;
    private final Set<UUID> inFlightClaims = ConcurrentHashMap.newKeySet();

    public RewardGui(DailyRewardsPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(Player player, RewardStore.PlayerProgress progress) {
        RewardConfig cfg = plugin.rewardConfig();
        RewardStore.CycleView view = RewardStore.evaluate(
            progress,
            Instant.now(),
            cfg.cooldown(),
            cfg.grace(),
            cfg.maxDays()
        );

        MenuHolder holder = new MenuHolder();
        Inventory inv = Bukkit.createInventory(holder, GUI_SIZE, cfg.parse(cfg.guiTitle()));
        holder.inventory = inv;

        ItemStack border = makeBorder(cfg.borderMaterial());
        for (int i = 0; i < GUI_SIZE; i++) {
            inv.setItem(i, border);
        }

        inv.setItem(INFO_SLOT, makeInfoItem(view));

        for (int day = 1; day <= cfg.maxDays(); day++) {
            RewardConfig.RewardTier tier = cfg.tiers().get(day);
            inv.setItem(FIRST_DAY_SLOT + (day - 1), makeDayItem(cfg, tier, view));
        }

        player.openInventory(inv);
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof MenuHolder)) {
            return;
        }
        // Cancel unconditionally (including player-inventory shift-clicks) to prevent item dupes/theft.
        event.setCancelled(true);

        if (event.getClickedInventory() != event.getInventory()) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }

        int slot = event.getRawSlot();
        RewardConfig cfg = plugin.rewardConfig();
        int day = slot - FIRST_DAY_SLOT + 1;
        if (day < 1 || day > cfg.maxDays()) {
            return;
        }

        UUID uuid = player.getUniqueId();
        if (!inFlightClaims.add(uuid)) {
            return;
        }

        plugin.store().tryClaim(uuid, day, cfg.cooldown(), cfg.grace(), cfg.maxDays())
            .whenComplete((outcome, err) -> Bukkit.getScheduler().runTask(plugin, () -> {
                inFlightClaims.remove(uuid);
                if (!player.isOnline()) {
                    return;
                }
                if (err != null) {
                    plugin.getLogger().log(Level.SEVERE, "Failed to process daily reward claim for " + player.getName(), err);
                    player.sendMessage(cfg.message(cfg.msgStorageError()));
                    return;
                }
                handleOutcome(player, cfg, outcome);
            }));
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
        }
    }

    private void handleOutcome(Player player, RewardConfig cfg, RewardStore.ClaimOutcome outcome) {
        switch (outcome.status()) {
            case CLAIMED -> {
                RewardConfig.RewardTier tier = cfg.tiers().get(outcome.expectedOrClaimedDay());
                dispatchRewardCommands(player, tier);
                Sound sound = cfg.claimSound();
                if (sound != null) {
                    player.playSound(player.getLocation(), sound, 1.0f, 1.0f);
                }
                player.sendMessage(cfg.message(
                    cfg.msgClaimed(),
                    Placeholder.parsed("reward", tier.name()),
                    Placeholder.unparsed("streak", String.valueOf(outcome.streak()))
                ));
                open(player, new RewardStore.PlayerProgress(outcome.streak(), Instant.now()));
            }
            case ON_COOLDOWN -> player.sendMessage(cfg.message(
                cfg.msgOnCooldown(),
                Placeholder.unparsed("time", RewardConfig.formatDuration(outcome.remaining()))
            ));
            case WRONG_DAY -> player.sendMessage(cfg.message(
                cfg.msgWrongDay(),
                Placeholder.unparsed("next_day", String.valueOf(outcome.expectedOrClaimedDay()))
            ));
        }
    }

    private void dispatchRewardCommands(Player player, RewardConfig.RewardTier tier) {
        for (String rawCmd : tier.commands()) {
            String cmd = rawCmd.trim();
            if (cmd.startsWith("/")) {
                cmd = cmd.substring(1);
            }
            if (cmd.isEmpty()) {
                continue;
            }
            String resolved = cmd.replace("%player%", player.getName());
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), resolved);
        }
    }

    private ItemStack makeDayItem(RewardConfig cfg, RewardConfig.RewardTier tier, RewardStore.CycleView view) {
        int day = tier.day();
        boolean isClaimed = day <= view.claimedCountInCycle();
        boolean isAvailable = view.canClaim() && day == view.nextDay();
        boolean isCooldownNext = !view.canClaim() && day == view.nextDay() && view.claimedCountInCycle() < cfg.maxDays();

        Material mat;
        String statusLine;
        boolean glint = false;

        if (isClaimed) {
            mat = cfg.claimedMaterial();
            statusLine = cfg.statusClaimed();
        } else if (isAvailable) {
            mat = tier.material();
            statusLine = cfg.statusAvailable();
            glint = true;
        } else if (isCooldownNext) {
            mat = cfg.cooldownMaterial();
            statusLine = cfg.statusCooldown();
        } else {
            mat = cfg.lockedMaterial();
            statusLine = cfg.statusLocked();
        }

        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(RewardConfig.parseItemText(tier.name()));
        if (glint) {
            meta.setEnchantmentGlintOverride(true);
        }

        List<Component> lore = new ArrayList<>();
        for (String line : tier.lore()) {
            lore.add(RewardConfig.parseItemText(line));
        }
        lore.add(Component.empty());
        lore.add(RewardConfig.parseItemText(
            statusLine,
            Placeholder.unparsed("time", RewardConfig.formatDuration(view.remaining())),
            Placeholder.unparsed("next_day", String.valueOf(view.nextDay()))
        ));
        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack makeInfoItem(RewardStore.CycleView view) {
        ItemStack item = new ItemStack(Material.BOOK);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(RewardConfig.parseItemText("<gold><bold>Your Streak</bold></gold>"));

        List<Component> lore = new ArrayList<>();
        lore.add(RewardConfig.parseItemText("<gray>Current streak: <white>" + view.currentStreak() + " day(s)</white></gray>"));
        if (view.canClaim()) {
            lore.add(RewardConfig.parseItemText("<green>Day " + view.nextDay() + " is ready to claim!</green>"));
        } else {
            lore.add(RewardConfig.parseItemText("<yellow>Next claim in: <white>" + RewardConfig.formatDuration(view.remaining()) + "</white></yellow>"));
        }
        meta.lore(lore);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack makeBorder(Material mat) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.empty());
        item.setItemMeta(meta);
        return item;
    }

    private static final class MenuHolder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public @NotNull Inventory getInventory() {
            return inventory;
        }
    }
}
