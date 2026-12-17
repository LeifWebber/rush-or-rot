package dev.rushorrot.persistence;

import dev.rushorrot.core.config.Difficulty;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.core.round.RoundSnapshot;
import java.util.Objects;
import java.util.UUID;

/**
 * What the records keep of a settled round: exactly the fields a {@link dev.rushorrot.core.record.RoundHistory} reads,
 * stored in its own encoding ({@link RecordEncoding#roundRecord}) so that a change of the round snapshot format never
 * touches the records. Of the round's rules only its difficulty is kept, as a snapshot keeps it.
 */
record RoundRecord(UUID roundId, long sequence, long seed, Difficulty difficulty, RoundResult result,
                   long challengeNanos, boolean timingUncertain) {
    RoundRecord {
        Objects.requireNonNull(roundId); Objects.requireNonNull(difficulty); Objects.requireNonNull(result);
        if (sequence < 1 || challengeNanos < 0) throw new IllegalArgumentException("Invalid round record counters");
    }

    /** The record of a settled snapshot. */
    static RoundRecord of(RoundSnapshot settled) {
        if (settled.result() == null) throw new IllegalArgumentException("Only a settled round has a record");
        return new RoundRecord(settled.roundId(), settled.sequence(), settled.seed(), settled.rules().difficulty(), settled.result(),
                settled.challengeNanos(), settled.timingUncertain());
    }

    /** This build's rules at the round's difficulty, as a snapshot of the round decodes them. */
    RulesConfig rules() { return RulesConfig.defaults().withDifficulty(difficulty); }

    long challengeMillis() { return challengeNanos / 1_000_000; }

    /** The record a correction or verification leaves: this one with another result and timing. */
    RoundRecord revised(RoundResult revisedResult, long revisedNanos, boolean revisedUncertain) {
        return new RoundRecord(roundId, sequence, seed, difficulty, revisedResult, revisedNanos, revisedUncertain);
    }
}
