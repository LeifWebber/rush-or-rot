package dev.rushorrot.core.record;

import dev.rushorrot.core.round.RoundResult;
import java.util.Objects;
import java.util.UUID;

/**
 * Append-only correction of a historical projection; never an update of terminal evidence.
 *
 * <p>{@link Action#VOID} sets a completed round's result aside: the round stays in the records but crowns nobody and puts
 * no time on the board. {@link Action#UNVOID} restores the projection it set aside. Neither changes the result or the
 * time: their {@code result}, {@code challengeNanos} and {@code timingUncertain} repeat the projection's own.
 */
public record HistoryRevision(UUID operationId, UUID roundId, long expectedEdition, RoundResult result,
                              long challengeNanos, boolean timingUncertain, Action action) {
    public enum Action { CORRECT, VERIFY, VOID, UNVOID }
    public HistoryRevision {
        Objects.requireNonNull(operationId); Objects.requireNonNull(roundId);
        Objects.requireNonNull(result); Objects.requireNonNull(action);
        if (expectedEdition < 1 || expectedEdition >= 1001 || challengeNanos < 0) {
            throw new IllegalArgumentException("Invalid or unbounded history revision");
        }
    }
}
