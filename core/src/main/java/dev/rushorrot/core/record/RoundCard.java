package dev.rushorrot.core.record;

import java.util.Objects;
import java.util.Optional;

/**
 * Everything one settled round's score card shows.
 *
 * @param rushOrRotVersion the mod version that settled the round; empty for rounds older than its recording
 * @param winner          the established winner's record, when there is one
 * @param finisher        how the first dragon's killer looked at the blow; empty when not captured
 */
public record RoundCard(RoundHistory round, Optional<String> rushOrRotVersion, long participantCount,
                        Optional<ParticipantRecord> winner, RoundHighlights highlights, Optional<FinisherLook> finisher) {
    public RoundCard {
        Objects.requireNonNull(round); Objects.requireNonNull(rushOrRotVersion); Objects.requireNonNull(winner);
        Objects.requireNonNull(highlights); Objects.requireNonNull(finisher);
        if (participantCount < 0) throw new IllegalArgumentException("Negative participant count");
        if (winner.isPresent() && !round.effectiveWinner().equals(winner.map(ParticipantRecord::playerId))) {
            throw new IllegalArgumentException("Card winner does not match the round");
        }
    }
}
