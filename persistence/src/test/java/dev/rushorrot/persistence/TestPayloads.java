package dev.rushorrot.persistence;

import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatEventCodec;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.PauseReason;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundSnapshotCodec;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Payloads the store accepts, for tests that only need distinguishable, decodable bytes: the store refuses a snapshot or
 * COMBAT evidence this build cannot decode. {@code marker} tells payloads of one round apart without touching what the
 * store keeps fixed across a round's versions (sequence, seed and rules).
 */
final class TestPayloads {
    private TestPayloads() {}

    /** An empty RUNNING snapshot of {@code round} at {@code version}, whose challenge time is {@code marker}. */
    static byte[] snapshot(UUID round, long version, long marker) {
        return RoundSnapshotCodec.encode(new RoundSnapshot(round, 1, 123, version, RulesConfig.defaults(), RoundPhase.RUNNING,
                PauseReason.NONE, marker, 0, Map.of(), false, false, null));
    }

    /** The snapshot write from {@code previousVersion} to the next version, carrying {@link #snapshot}. */
    static SnapshotWrite write(UUID round, long previousVersion, long marker) {
        return new SnapshotWrite(round, previousVersion, previousVersion + 1, snapshot(round, previousVersion + 1, marker),
                UUID.randomUUID(), "UPDATE");
    }

    /** A pending-attribution, non-lethal hit in {@code round} named {@code event}, observed at {@code marker}. */
    static byte[] combat(UUID round, UUID event, long marker) {
        return CombatEventCodec.encode(new CombatEvent(round, event, UUID.randomUUID(), 1, UUID.randomUUID(), Optional.empty(),
                CombatEvent.Attribution.PENDING_VERIFICATION, "minecraft:generic", Optional.empty(), Optional.empty(),
                1, false, marker));
    }

    /** {@code snapshot} as a newer build would tag it: its schema (after the magic) raised past the one this build reads. */
    static byte[] futureSnapshot(byte[] snapshot) { return raised(snapshot, 4); }

    /** {@code combat} as a newer build would tag it: its leading version raised past the one this build reads. */
    static byte[] futureCombat(byte[] combat) { return raised(combat, 0); }

    private static byte[] raised(byte[] payload, int offset) {
        byte[] future = payload.clone();
        int version = java.nio.ByteBuffer.wrap(future, offset, 4).getInt();
        java.nio.ByteBuffer.wrap(future, offset, 4).putInt(version + 1);
        return future;
    }
}
