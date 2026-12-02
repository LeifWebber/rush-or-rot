package dev.hardrush.core.record;

import java.util.Objects;
import java.util.UUID;

/**
 * One player on the server-wide fastest-completion board: the player's fastest eligible round
 * ({@link RoundHistory#leaderboardEligible()}). Ranks compare whole milliseconds; equal times share a rank and
 * the next rank skips accordingly. {@code playerName} is the name of the player's most recent participation.
 */
public record LeaderboardEntry(int rank, UUID playerId, String playerName, long challengeNanos,
                               UUID roundId, long roundSequence) {
    public LeaderboardEntry {
        Objects.requireNonNull(playerId); Objects.requireNonNull(playerName); Objects.requireNonNull(roundId);
        if (rank < 1 || challengeNanos < 0 || roundSequence < 1) throw new IllegalArgumentException("Invalid leaderboard entry");
    }
    public long challengeMillis() { return challengeNanos / 1_000_000; }
    /** A record holder ranks first; tied first places are all record holders. */
    public boolean recordHolder() { return rank == 1; }
}
