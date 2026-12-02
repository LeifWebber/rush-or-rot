package dev.hardrush.core.record;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * One player's totals over settled rounds. {@code wins} counts credited completions (see {@link ChampionRecord});
 * {@code best} is the fastest leaderboard-eligible completion and {@code rank} its current board placement, both
 * absent for a player who never set an eligible time.
 */
public record CareerRecord(UUID playerId, String playerName, long roundsPlayed, long wins,
                           Optional<PersonalBest> best, OptionalInt rank, long endRounds, long monsterKills) {
    public record PersonalBest(UUID roundId, long roundSequence, long challengeNanos) {
        public PersonalBest {
            Objects.requireNonNull(roundId);
            if (roundSequence < 1 || challengeNanos < 0) throw new IllegalArgumentException("Invalid personal best");
        }
        public long challengeMillis() { return challengeNanos / 1_000_000; }
    }
    public CareerRecord {
        Objects.requireNonNull(playerId); Objects.requireNonNull(playerName);
        Objects.requireNonNull(best); Objects.requireNonNull(rank);
        if (roundsPlayed < 0 || wins < 0 || endRounds < 0 || monsterKills < 0 || rank.isPresent() && rank.getAsInt() < 1
                || best.isPresent() != rank.isPresent()) throw new IllegalArgumentException("Invalid career record");
    }
}
