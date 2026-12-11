package dev.rushorrot.core.record;

import java.util.Objects;
import java.util.Optional;

/** One settled round in the list of rounds, with its established winner's record when there is one
 * (an old round may lack it). */
public record RoundListing(RoundHistory round, Optional<ParticipantRecord> winner) {
    public RoundListing {
        Objects.requireNonNull(round); Objects.requireNonNull(winner);
        if (winner.isPresent() && !round.effectiveWinner().equals(winner.map(ParticipantRecord::playerId))) {
            throw new IllegalArgumentException("Listing winner does not match the round");
        }
    }
}
