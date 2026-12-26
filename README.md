# DailyRewards (Paper 1.21+)

A lightweight 7-day daily rewards plugin for **Paper 1.21+** built in **Java 21**, featuring an interactive inventory GUI, streak tracking with grace period, full **MiniMessage** customization, and non-blocking **SQLite** persistence.

> _Add a 15-second gameplay GIF or screenshot of `/daily` here before sharing on BuiltByBit / GitHub._

## Features

- **7-Day Streak GUI (`/daily`)** — Centered 3-row menu showing claimed, claimable (with enchantment glint), cooldown countdown, and locked days, plus a streak summary item.
- **Zero-Dupe Inventory Handling** — Uses a custom `InventoryHolder` and cancels all clicks/drags across top and player inventories, with an in-flight UUID claim lock to prevent double-click race conditions.
- **Async SQLite Storage (WAL Mode)** — All reads and writes run off the main server thread on a serialized background executor, keeping server TPS unaffected while avoiding SQLite write-lock conflicts.
- **Configurable Cooldown & Grace Window** — Default 24h cooldown + 24h grace window (48h total before streak reset), cycling seamlessly back to Day 1 after Day 7 while continuing to increment the player's total streak.
- **100% Editable `config.yml`** — Configure MiniMessage titles, messages, icons, lore, claim sound, and console reward commands (`%player%`) without recompiling, with hot-reload via `/daily reload`.

## Commands & Permissions

| Command | Description | Permission | Default |
| :--- | :--- | :--- | :--- |
| `/daily` | Open the 7-day daily rewards GUI | `dailyrewards.use` | `true` |
| `/daily reload` | Reload `config.yml` without restarting | `dailyrewards.admin` | `op` |
| `/daily reset <player>` | Clear a player's streak and cooldown | `dailyrewards.admin` | `op` |

Aliases: `/dailyrewards`, `/rewards`.

## Requirements

- **Paper 1.21+** (compiled against `1.21.4-R0.1-SNAPSHOT`, `api-version: '1.21'`)
- **Java 21**

## Installation

1. Drop `DailyRewards-1.0.0.jar` into your server's `plugins/` folder.
2. Start the server once to generate `plugins/DailyRewards/config.yml` and `plugins/DailyRewards/rewards.db`.
3. Customize rewards and messages in `config.yml`, then run `/daily reload`.

## Building & Testing

```bash
./gradlew build
```

- Output JAR: `build/libs/DailyRewards-1.0.0.jar`
- Unit tests (`./gradlew test`) run against a temporary SQLite database to verify first-claim validation, cooldown boundaries, 7-day cycle wrap, missed-grace streak reset, persistence across restarts, and admin reset.

## Architecture Notes

- `DailyRewardsPlugin` — Plugin lifecycle, config hot-reload, and clean SQLite shutdown in `onDisable()`.
- `RewardStore` — Dedicated single-thread SQLite executor (`PRAGMA journal_mode=WAL`) + pure `evaluate(...)` streak/cycle state machine.
- `RewardGui` — Custom `InventoryHolder` GUI with per-player in-flight claim lock and main-thread command/sound dispatch.
- `RewardConfig` — Validated immutable config snapshot with safe material/sound fallbacks and MiniMessage formatting.
- `DailyCommand` — Non-blocking `/daily`, `/daily reload`, and `/daily reset <player>` (uses `Bukkit.getOfflinePlayerIfCached` to avoid main-thread lookup stalls).
