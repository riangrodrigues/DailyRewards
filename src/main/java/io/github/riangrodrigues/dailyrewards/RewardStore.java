package io.github.riangrodrigues.dailyrewards;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Async SQLite persistence for player daily reward streaks.
 *
 * <p>ponytail: Uses a single-server SQLite file serialized on one dedicated daemon thread
 * (zero Hikari/MySQL shading overhead, zero SQLite write-lock races, never touches the Paper main thread).
 * Ceiling: single backend server; upgrade path for multi-server Velocity/Bungee networks is swapping
 * the JDBC URL/Connection for a HikariCP MySQL/PostgreSQL pool.</p>
 */
public final class RewardStore implements AutoCloseable {

    public record PlayerProgress(int streak, Instant lastClaim) {
        public static final PlayerProgress EMPTY = new PlayerProgress(0, null);
    }

    public record CycleView(
        int currentStreak,
        boolean canClaim,
        int claimedCountInCycle,
        int nextDay,
        Duration remaining
    ) {}

    public enum ClaimStatus {
        CLAIMED,
        ON_COOLDOWN,
        WRONG_DAY
    }

    public record ClaimOutcome(
        ClaimStatus status,
        int streak,
        int expectedOrClaimedDay,
        Duration remaining
    ) {}

    private final Path dbPath;
    private final Clock clock;
    private final ExecutorService executor;
    private Connection connection;

    public RewardStore(Path dbPath) {
        this(dbPath, Clock.systemUTC());
    }

    public RewardStore(Path dbPath, Clock clock) {
        this.dbPath = dbPath;
        this.clock = clock;
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "DailyRewards-SQLite");
            t.setDaemon(true);
            return t;
        });
    }

    public void init() throws SQLException {
        try {
            CompletableFuture.runAsync(() -> {
                try {
                    openAndMigrate();
                } catch (SQLException e) {
                    throw new CompletionException(e);
                }
            }, executor).join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof SQLException sqlEx) {
                throw sqlEx;
            }
            throw new SQLException("Failed to initialize SQLite storage", e);
        }
    }

    private void openAndMigrate() throws SQLException {
        connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL");
            stmt.execute("PRAGMA synchronous=NORMAL");
            stmt.execute("PRAGMA busy_timeout=5000");
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS daily_rewards (
                    uuid TEXT PRIMARY KEY,
                    streak INTEGER NOT NULL,
                    last_claim_epoch_ms INTEGER NOT NULL
                )
                """);
        }
    }

    public CompletableFuture<PlayerProgress> load(UUID uuid) {
        return CompletableFuture.supplyAsync(() -> readSync(uuid), executor);
    }

    public CompletableFuture<ClaimOutcome> tryClaim(
        UUID uuid,
        int clickedDay,
        Duration cooldown,
        Duration grace,
        int maxDays
    ) {
        return CompletableFuture.supplyAsync(() -> {
            PlayerProgress current = readSync(uuid);
            Instant now = clock.instant();
            CycleView view = evaluate(current, now, cooldown, grace, maxDays);

            if (!view.canClaim()) {
                return new ClaimOutcome(ClaimStatus.ON_COOLDOWN, view.currentStreak(), view.nextDay(), view.remaining());
            }
            if (clickedDay != view.nextDay()) {
                return new ClaimOutcome(ClaimStatus.WRONG_DAY, view.currentStreak(), view.nextDay(), Duration.ZERO);
            }

            int updatedStreak = view.currentStreak() + 1;
            writeSync(uuid, updatedStreak, now);
            return new ClaimOutcome(ClaimStatus.CLAIMED, updatedStreak, clickedDay, Duration.ZERO);
        }, executor);
    }

    public CompletableFuture<Void> reset(UUID uuid) {
        return CompletableFuture.runAsync(() -> deleteSync(uuid), executor);
    }

    public static CycleView evaluate(
        PlayerProgress progress,
        Instant now,
        Duration cooldown,
        Duration grace,
        int maxDays
    ) {
        if (maxDays < 1) {
            throw new IllegalArgumentException("maxDays must be >= 1");
        }
        if (progress.lastClaim() == null || progress.streak() <= 0) {
            return new CycleView(0, true, 0, 1, Duration.ZERO);
        }

        Duration elapsed = Duration.between(progress.lastClaim(), now);
        if (elapsed.isNegative()) {
            elapsed = Duration.ZERO;
        }

        if (elapsed.compareTo(cooldown) < 0) {
            int claimedInCycle = ((progress.streak() - 1) % maxDays) + 1;
            int nextDay = (claimedInCycle == maxDays) ? 1 : claimedInCycle + 1;
            return new CycleView(progress.streak(), false, claimedInCycle, nextDay, cooldown.minus(elapsed));
        }

        Duration maxWindow = cooldown.plus(grace);
        if (elapsed.compareTo(maxWindow) > 0) {
            return new CycleView(0, true, 0, 1, Duration.ZERO);
        }

        int claimedInCycle = progress.streak() % maxDays;
        int nextDay = claimedInCycle + 1;
        return new CycleView(progress.streak(), true, claimedInCycle, nextDay, Duration.ZERO);
    }

    private PlayerProgress readSync(UUID uuid) {
        String sql = "SELECT streak, last_claim_epoch_ms FROM daily_rewards WHERE uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return PlayerProgress.EMPTY;
                }
                int streak = rs.getInt("streak");
                long epochMs = rs.getLong("last_claim_epoch_ms");
                return new PlayerProgress(streak, Instant.ofEpochMilli(epochMs));
            }
        } catch (SQLException e) {
            throw new CompletionException(e);
        }
    }

    private void writeSync(UUID uuid, int streak, Instant lastClaim) {
        String sql = """
            INSERT INTO daily_rewards (uuid, streak, last_claim_epoch_ms)
            VALUES (?, ?, ?)
            ON CONFLICT(uuid) DO UPDATE SET
                streak = excluded.streak,
                last_claim_epoch_ms = excluded.last_claim_epoch_ms
            """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.setInt(2, streak);
            ps.setLong(3, lastClaim.toEpochMilli());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new CompletionException(e);
        }
    }

    private void deleteSync(UUID uuid) {
        String sql = "DELETE FROM daily_rewards WHERE uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, uuid.toString());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new CompletionException(e);
        }
    }

    @Override
    public void close() {
        executor.execute(() -> {
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException ignored) {
                }
            }
        });
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
