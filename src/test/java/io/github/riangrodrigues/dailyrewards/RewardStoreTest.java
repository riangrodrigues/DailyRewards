package io.github.riangrodrigues.dailyrewards;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RewardStoreTest {

    private static final Duration COOLDOWN = Duration.ofHours(24);
    private static final Duration GRACE = Duration.ofHours(24);
    private static final int MAX_DAYS = 7;

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant start) {
            this.current = start;
        }

        void advance(Duration delta) {
            this.current = this.current.plus(delta);
        }

        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return current; }
    }

    @Test
    void fullCycleCooldownWrapResetAndPersistence(@TempDir Path tempDir) throws Exception {
        Path dbFile = tempDir.resolve("rewards.db");
        MutableClock clock = new MutableClock(Instant.parse("2026-12-25T12:00:00Z"));
        UUID player = UUID.randomUUID();

        try (RewardStore store = new RewardStore(dbFile, clock)) {
            store.init();

            // Fresh player cannot skip straight to Day 2
            var wrongDay = store.tryClaim(player, 2, COOLDOWN, GRACE, MAX_DAYS).join();
            assertEquals(RewardStore.ClaimStatus.WRONG_DAY, wrongDay.status());
            assertEquals(1, wrongDay.expectedOrClaimedDay());

            // Day 1 claim succeeds
            var day1 = store.tryClaim(player, 1, COOLDOWN, GRACE, MAX_DAYS).join();
            assertEquals(RewardStore.ClaimStatus.CLAIMED, day1.status());
            assertEquals(1, day1.streak());

            // Claiming 23h59m later is blocked by cooldown with 1m remaining
            clock.advance(Duration.ofHours(23).plusMinutes(59));
            var early = store.tryClaim(player, 2, COOLDOWN, GRACE, MAX_DAYS).join();
            assertEquals(RewardStore.ClaimStatus.ON_COOLDOWN, early.status());
            assertEquals(Duration.ofMinutes(1), early.remaining());

            // 1 minute later (24h elapsed) Day 2 succeeds
            clock.advance(Duration.ofMinutes(1));
            var day2 = store.tryClaim(player, 2, COOLDOWN, GRACE, MAX_DAYS).join();
            assertEquals(RewardStore.ClaimStatus.CLAIMED, day2.status());
            assertEquals(2, day2.streak());

            // Progress through Days 3..7
            for (int day = 3; day <= 7; day++) {
                clock.advance(COOLDOWN);
                var res = store.tryClaim(player, day, COOLDOWN, GRACE, MAX_DAYS).join();
                assertEquals(RewardStore.ClaimStatus.CLAIMED, res.status());
                assertEquals(day, res.streak());
            }

            // Right after Day 7, all 7 days show claimed during cooldown
            var afterDay7 = store.load(player).join();
            var viewCooldown = RewardStore.evaluate(afterDay7, clock.instant().plus(Duration.ofHours(2)), COOLDOWN, GRACE, MAX_DAYS);
            assertFalse(viewCooldown.canClaim());
            assertEquals(7, viewCooldown.claimedCountInCycle());
            assertEquals(Duration.ofHours(22), viewCooldown.remaining());

            // After cooldown expires, board wraps cleanly back to Day 1 while streak climbs to 8
            clock.advance(COOLDOWN);
            var cycle2Day1 = store.tryClaim(player, 1, COOLDOWN, GRACE, MAX_DAYS).join();
            assertEquals(RewardStore.ClaimStatus.CLAIMED, cycle2Day1.status());
            assertEquals(8, cycle2Day1.streak());
        }

        // Reopen DB from disk to verify persistence and grace-period reset
        try (RewardStore reopened = new RewardStore(dbFile, clock)) {
            reopened.init();

            var loaded = reopened.load(player).join();
            assertEquals(8, loaded.streak());

            // Missing the 48h window resets streak to Day 1
            clock.advance(Duration.ofHours(48).plusSeconds(1));
            var viewReset = RewardStore.evaluate(loaded, clock.instant(), COOLDOWN, GRACE, MAX_DAYS);
            assertTrue(viewReset.canClaim());
            assertEquals(0, viewReset.currentStreak());
            assertEquals(1, viewReset.nextDay());

            var afterBreak = reopened.tryClaim(player, 1, COOLDOWN, GRACE, MAX_DAYS).join();
            assertEquals(RewardStore.ClaimStatus.CLAIMED, afterBreak.status());
            assertEquals(1, afterBreak.streak());

            // Admin reset clears progress completely
            reopened.reset(player).join();
            assertEquals(RewardStore.PlayerProgress.EMPTY, reopened.load(player).join());
        }
    }
}
