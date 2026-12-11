package dev.rushorrot.persistence;

import dev.rushorrot.core.combat.CombatEventCodec;
import dev.rushorrot.core.record.FinisherLook;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable original SETTLING snapshot and actual causal evidence, even after later checkpoints.
 *
 * @param finisher the first dragon's killer's look at the blow; {@code null} when the platform captured none
 */
public record TerminalData(SnapshotWrite snapshot, EvidenceWrite evidence, UUID firstDragonId, FinisherLook finisher) {
    public TerminalData {
        Objects.requireNonNull(snapshot); Objects.requireNonNull(evidence); Objects.requireNonNull(firstDragonId);
    }
    public UUID roundId() { return snapshot.roundId(); }
    public UUID eventId() { return snapshot.eventId(); }
    public long capturedNanos() { return CombatEventCodec.decode(evidence.payload()).observedNanoTime(); }
}
