package dev.hardrush.core.record;

import java.util.Objects;
import java.util.UUID;

/**
 * The reigning champion: winner of the most recent credited completion (a trusted first-dragon winner, or a winner
 * an administrator corrected). Uncertain timing keeps the title but not a leaderboard place. {@code defenses} counts
 * the settled rounds after the title round.
 */
public record ChampionRecord(UUID playerId, String playerName, UUID roundId, long roundSequence,
                             long challengeNanos, boolean timingUncertain, long defenses) {
    public ChampionRecord {
        Objects.requireNonNull(playerId); Objects.requireNonNull(playerName); Objects.requireNonNull(roundId);
        if (roundSequence < 1 || challengeNanos < 0 || defenses < 0) throw new IllegalArgumentException("Invalid champion record");
    }
    public long challengeMillis() { return challengeNanos / 1_000_000; }
}
