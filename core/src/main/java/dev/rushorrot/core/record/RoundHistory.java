package dev.rushorrot.core.record;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.RoundResult;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A settled round as the records currently tell it: its original result, or the latest administrator revision of it.
 *
 * @param trustedWinner the winner is established: either the first-dragon evidence attributed the kill to them (and an
 *                      administrator may have verified it), or an administrator corrected the result to name them
 * @param voided        an administrator set this round's result aside ({@link HistoryRevision.Action#VOID}): it counts
 *                      as a round nobody cleared, while its result and time stay on record
 * @param corrected     an administrator corrected this round's result at least once ({@link HistoryRevision.Action#CORRECT})
 */
public record RoundHistory(UUID roundId, long sequence, long seed, RulesConfig rules, RoundResult result,
                           long challengeNanos, boolean timingUncertain, boolean trustedWinner,
                           long edition, Set<String> advancementSetFingerprints, boolean voided, boolean corrected) {
    public RoundHistory {
        Objects.requireNonNull(roundId); Objects.requireNonNull(rules); Objects.requireNonNull(result);
        if (sequence < 1 || challengeNanos < 0 || edition < 1) throw new IllegalArgumentException("Invalid history counters");
        if (voided && (result.kind() != RoundResult.Kind.COMPLETED || edition < 2)) {
            throw new IllegalArgumentException("Only a completed round's revision can void it");
        }
        advancementSetFingerprints = Set.copyOf(advancementSetFingerprints);
        if (advancementSetFingerprints.size() > 64 || advancementSetFingerprints.stream().anyMatch(value -> !value.matches("[0-9a-f]{64}"))) {
            throw new IllegalArgumentException("Invalid or unbounded advancement fingerprints");
        }
    }
    /** A history neither voided nor corrected. */
    public RoundHistory(UUID roundId, long sequence, long seed, RulesConfig rules, RoundResult result,
                        long challengeNanos, boolean timingUncertain, boolean trustedWinner,
                        long edition, Set<String> advancementSetFingerprints) {
        this(roundId, sequence, seed, rules, result, challengeNanos, timingUncertain, trustedWinner, edition,
                advancementSetFingerprints, false, false);
    }

    public long challengeMillis() { return challengeNanos / 1_000_000; }

    /** The champion of this round: a completion's winner once established, whatever its timing; nobody once voided. */
    public Optional<UUID> effectiveWinner() {
        return !voided && trustedWinner && result.winner() != null ? Optional.of(result.winner()) : Optional.empty();
    }

    /** A time for the fastest-clear board: an established winner whose timing is not in doubt, never a voided one. */
    public boolean leaderboardEligible() {
        return !voided && result.kind() == RoundResult.Kind.COMPLETED && result.winner() != null && trustedWinner && !timingUncertain;
    }
}
