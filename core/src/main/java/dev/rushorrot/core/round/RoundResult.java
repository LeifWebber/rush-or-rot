package dev.rushorrot.core.round;

import java.util.Objects;
import java.util.UUID;

/** Terminal event contract; causal dragon attribution is supplied by platform dev.rushorrot.combat.CombatRuntime. */
public record RoundResult(Kind kind, UUID winner, String reason) {
    public enum Kind { COMPLETED, FAILED, ABORTED }

    /**
     * Reason of an {@link Kind#ABORTED} round the server retired on its own: after a fault it could not be resumed, so
     * it was voided at once instead of holding everybody until an administrator came back.
     */
    public static final String UNRESUMABLE = "UNRESUMABLE_AFTER_FAULT";
    public RoundResult {
        Objects.requireNonNull(kind); Objects.requireNonNull(reason);
        if (reason.isBlank() || reason.length() > 1024) throw new IllegalArgumentException("Invalid result reason");
        if (kind != Kind.COMPLETED && winner != null) throw new IllegalArgumentException("Only completion has a winner");
    }
}
