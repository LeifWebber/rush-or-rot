package dev.rushorrot.core.record;

import java.util.Objects;
import java.util.UUID;

/** The automatic report of one round edition owed to one player, and whether it has been durably delivered. */
public record BookClaim(UUID playerId, UUID roundId, int edition, boolean delivered) {
    public BookClaim {
        Objects.requireNonNull(playerId); Objects.requireNonNull(roundId);
        if (edition < 1) throw new IllegalArgumentException("Invalid book key");
    }
}
