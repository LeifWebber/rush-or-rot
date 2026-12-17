package dev.rushorrot.persistence;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MonsterSnapshotPersistenceTest {
    @TempDir Path temporary;

    @Test void sqliteReopenKeepsMonsterSelectionRemainingCooldownEligibilityAndOutingLabels() throws Exception {
        UUID round = UUID.randomUUID(), id = UUID.randomUUID(), quarry = UUID.randomUUID();
        var selected = Participant.of(id, "Saved", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 123; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 2; d.monsterRole = MonsterRole.SKELETON; d.monsterCooldownNanos = 19_000_000_000L;
            d.monsterDeploymentSequence = 7;
        });
        // The human the monster hunts once its wait is over.
        var human = Participant.of(quarry, "Quarry", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        });
        var snapshot = new RoundSnapshot(round, 1, 123, 0, RulesConfig.defaults(), RoundPhase.RUNNING,
                PauseReason.SERVER_STOPPED, 123, 0, Map.of(id, selected, quarry, human), true, false, null);
        var path = temporary.toRealPath().resolve("monster.sqlite");
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, -1, 0,
                    RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "MONSTER_STOP")));
        }
        var clock = new AtomicLong(999_000_000_000L);
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            var stored = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
            assertEquals(snapshot, stored);
            var engine = RoundEngine.restore(stored, clock::get);
            assertEquals(selected.monsterCooldownNanos(), engine.view().participants().get(id).monsterCooldownNanos());
            var online = engine.proposeOnline(UUID.randomUUID(), id, "Renamed", true);
            persist(store, engine, online);
            persist(store, engine, engine.proposeOnline(UUID.randomUUID(), quarry, "Quarry", true));
            clock.addAndGet(19_000_000_000L);
            var deploy = TestHunts.propose(engine, round, id, 2, 7, quarry);
            persist(store, engine, deploy);
            assertEquals(CommitResult.DUPLICATE, store.commit(write(deploy)));
            persist(store, engine, TestHunts.landed(engine, round, id));
            assertEquals(8, engine.committed().participants().get(id).monsterDeploymentSequence());
            var stop = engine.proposeCheckpoint(UUID.randomUUID(), true);
            persist(store, engine, stop);
        }
        clock.addAndGet(500_000_000_000L);
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            var engine = RoundEngine.restore(RoundSnapshotCodec.decode(store.latest().orElseThrow().payload()), clock::get);
            var reconnect = engine.proposeOnline(UUID.randomUUID(), id, "Renamed", true);
            persist(store, engine, reconnect);
            Participant monster = engine.committed().participants().get(id);
            assertEquals(ParticipantRole.MONSTER_LOBBY, monster.role());
            assertEquals(45_000_000_000L, monster.monsterCooldownNanos());
            assertEquals(MonsterRole.SKELETON, monster.monsterRole());
            // Only a monster without a pending revival may hunt; the flag itself survives the reopen.
            assertFalse(monster.revivalEntitled());
            assertEquals(123, monster.humanNanos());
            assertThrows(IllegalStateException.class, () -> engine.proposeMonsterDeath(UUID.randomUUID(), round, id, 2, 7));
        }
    }

    private static SnapshotWrite write(RoundTransition transition) {
        return new SnapshotWrite(transition.after().roundId(), transition.before().version(), transition.after().version(),
                RoundSnapshotCodec.encode(transition.after()), transition.eventId(), transition.eventType());
    }

    private static void persist(SqliteRoundStore store, RoundEngine engine, RoundTransition transition) throws Exception {
        assertEquals(CommitResult.APPLIED, store.commit(write(transition)));
        assertTrue(engine.accept(transition));
    }
}
