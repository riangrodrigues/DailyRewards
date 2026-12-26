package io.github.riangrodrigues.dailyrewards;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

public final class RewardConfig {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    public static final int MAX_DAYS = 7;

    public record RewardTier(
        int day,
        String name,
        Material material,
        List<String> lore,
        List<String> commands
    ) {}

    private final Duration cooldown;
    private final Duration grace;
    private final Sound claimSound;

    private final String guiTitle;
    private final Material borderMaterial;
    private final Material claimedMaterial;
    private final Material cooldownMaterial;
    private final Material lockedMaterial;

    private final String statusAvailable;
    private final String statusClaimed;
    private final String statusCooldown;
    private final String statusLocked;

    private final String prefix;
    private final String msgClaimed;
    private final String msgOnCooldown;
    private final String msgWrongDay;
    private final String msgReloaded;
    private final String msgResetDone;
    private final String msgPlayerNotFound;
    private final String msgNoPermission;
    private final String msgPlayersOnly;
    private final String msgStorageError;

    private final Map<Integer, RewardTier> tiers;

    private RewardConfig(FileConfiguration cfg, Logger logger) {
        long cooldownHours = Math.max(1L, cfg.getLong("settings.cooldown-hours", 24L));
        long graceHours = Math.max(1L, cfg.getLong("settings.streak-grace-hours", 24L));
        this.cooldown = Duration.ofHours(cooldownHours);
        this.grace = Duration.ofHours(graceHours);
        this.claimSound = parseSound(cfg.getString("settings.claim-sound", "entity.player.levelup"), logger);

        this.guiTitle = cfg.getString("gui.title", "<green><bold>Daily Rewards</bold></green>");
        this.borderMaterial = parseMaterial(cfg.getString("gui.border-material", "GRAY_STAINED_GLASS_PANE"), Material.GRAY_STAINED_GLASS_PANE, logger);
        this.claimedMaterial = parseMaterial(cfg.getString("gui.claimed-material", "LIME_STAINED_GLASS_PANE"), Material.LIME_STAINED_GLASS_PANE, logger);
        this.cooldownMaterial = parseMaterial(cfg.getString("gui.cooldown-material", "CLOCK"), Material.CLOCK, logger);
        this.lockedMaterial = parseMaterial(cfg.getString("gui.locked-material", "IRON_BARS"), Material.IRON_BARS, logger);

        this.statusAvailable = cfg.getString("gui.status.available", "<green><bold>CLICK TO CLAIM</bold></green>");
        this.statusClaimed = cfg.getString("gui.status.claimed", "<gray>Already claimed this cycle</gray>");
        this.statusCooldown = cfg.getString("gui.status.cooldown", "<yellow>Available in <white><time></white></yellow>");
        this.statusLocked = cfg.getString("gui.status.locked", "<red>Locked — claim Day <next_day> first</red>");

        this.prefix = cfg.getString("messages.prefix", "<dark_gray>[<green>Daily</green>]</dark_gray> ");
        this.msgClaimed = cfg.getString("messages.claimed", "<green>You claimed <white><reward></white>! Streak: <gold><streak></gold>.</green>");
        this.msgOnCooldown = cfg.getString("messages.on-cooldown", "<yellow>Come back in <white><time></white>.</yellow>");
        this.msgWrongDay = cfg.getString("messages.wrong-day", "<red>Claim <white>Day <next_day></white> next.</red>");
        this.msgReloaded = cfg.getString("messages.reloaded", "<green>Configuration reloaded.</green>");
        this.msgResetDone = cfg.getString("messages.reset-done", "<green>Reset progress for <white><target></white>.</green>");
        this.msgPlayerNotFound = cfg.getString("messages.player-not-found", "<red>Player <white><target></white> not found.</red>");
        this.msgNoPermission = cfg.getString("messages.no-permission", "<red>No permission.</red>");
        this.msgPlayersOnly = cfg.getString("messages.players-only", "<red>Players only.</red>");
        this.msgStorageError = cfg.getString("messages.storage-error", "<red>Storage error. Try again shortly.</red>");

        Map<Integer, RewardTier> loaded = new LinkedHashMap<>();
        ConfigurationSection rewardsSec = cfg.getConfigurationSection("rewards");
        for (int day = 1; day <= MAX_DAYS; day++) {
            ConfigurationSection daySec = rewardsSec != null ? rewardsSec.getConfigurationSection(String.valueOf(day)) : null;
            if (daySec == null) {
                loaded.put(day, new RewardTier(day, "<green>Day " + day + "</green>", Material.CHEST, List.of(), List.of()));
                continue;
            }
            String name = daySec.getString("name", "<green>Day " + day + "</green>");
            Material mat = parseMaterial(daySec.getString("material", "CHEST"), Material.CHEST, logger);
            List<String> lore = List.copyOf(daySec.getStringList("lore"));
            List<String> cmds = List.copyOf(daySec.getStringList("commands"));
            loaded.put(day, new RewardTier(day, name, mat, lore, cmds));
        }
        this.tiers = Collections.unmodifiableMap(loaded);
    }

    public static RewardConfig load(FileConfiguration cfg, Logger logger) {
        return new RewardConfig(cfg, logger);
    }

    private static Material parseMaterial(String raw, Material fallback, Logger logger) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        Material mat = Material.matchMaterial(raw.trim());
        if (mat == null || !mat.isItem()) {
            logger.warning("Invalid item material '" + raw + "' in config.yml; falling back to " + fallback.name());
            return fallback;
        }
        return mat;
    }

    private static Sound parseSound(String raw, Logger logger) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        NamespacedKey key = NamespacedKey.fromString(normalized);
        Sound sound = key != null ? Registry.SOUNDS.get(key) : null;
        if (sound == null) {
            logger.warning("Unknown sound key '" + raw + "' in config.yml; claim sound disabled.");
        }
        return sound;
    }

    public static Component parseItemText(String miniMessage, TagResolver... resolvers) {
        return Component.empty()
            .decoration(TextDecoration.ITALIC, false)
            .append(MM.deserialize(miniMessage, resolvers));
    }

    public Component message(String template, TagResolver... resolvers) {
        return MM.deserialize(prefix + template, resolvers);
    }

    public Component parse(String template, TagResolver... resolvers) {
        return MM.deserialize(template, resolvers);
    }

    public static String formatDuration(Duration d) {
        long totalSeconds = Math.max(0L, d.getSeconds());
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        if (hours > 0) {
            return hours + "h " + minutes + "m";
        }
        if (minutes > 0) {
            return minutes + "m " + seconds + "s";
        }
        return seconds + "s";
    }

    public Duration cooldown() { return cooldown; }
    public Duration grace() { return grace; }
    public Sound claimSound() { return claimSound; }
    public String guiTitle() { return guiTitle; }
    public Material borderMaterial() { return borderMaterial; }
    public Material claimedMaterial() { return claimedMaterial; }
    public Material cooldownMaterial() { return cooldownMaterial; }
    public Material lockedMaterial() { return lockedMaterial; }
    public String statusAvailable() { return statusAvailable; }
    public String statusClaimed() { return statusClaimed; }
    public String statusCooldown() { return statusCooldown; }
    public String statusLocked() { return statusLocked; }
    public String msgClaimed() { return msgClaimed; }
    public String msgOnCooldown() { return msgOnCooldown; }
    public String msgWrongDay() { return msgWrongDay; }
    public String msgReloaded() { return msgReloaded; }
    public String msgResetDone() { return msgResetDone; }
    public String msgPlayerNotFound() { return msgPlayerNotFound; }
    public String msgNoPermission() { return msgNoPermission; }
    public String msgPlayersOnly() { return msgPlayersOnly; }
    public String msgStorageError() { return msgStorageError; }
    public Map<Integer, RewardTier> tiers() { return tiers; }
    public int maxDays() { return tiers.size(); }
}
