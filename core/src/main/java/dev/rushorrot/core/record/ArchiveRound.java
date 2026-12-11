package dev.rushorrot.core.record;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One settled round as the camp's archive (档案区) shows it: the round, every one of its participants, and how the first
 * dragon's killer looked at the blow when that was captured.
 */
public record ArchiveRound(RoundHistory round, List<ParticipantRecord> participants, Optional<FinisherLook> finisher) {
    public ArchiveRound {
        Objects.requireNonNull(round); Objects.requireNonNull(finisher);
        participants = List.copyOf(participants);
    }

    /** The round's standout titles, judged from these records like the score card's. */
    public RoundHighlights highlights() { return RoundHighlights.of(round, participants); }
}
