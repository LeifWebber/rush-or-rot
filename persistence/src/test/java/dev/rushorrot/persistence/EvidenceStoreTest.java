package dev.rushorrot.persistence;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class EvidenceStoreTest {
    @TempDir Path root;
    private SnapshotWrite initial(UUID round) {
        return new SnapshotWrite(round, -1, 0, TestPayloads.snapshot(round, 0, 1), UUID.randomUUID(), "PREPARING");
    }

    @Test void evidenceIsDurableIdempotentBoundedAndDoesNotChangeStateVersion() throws Exception {
        Path database = root.toRealPath().resolve("evidence.sqlite");
        UUID round = UUID.randomUUID(), event = UUID.randomUUID();
        var write = new EvidenceWrite(round, event, "COMBAT", TestPayloads.combat(round, event, 1));
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            assertThrows(java.sql.SQLException.class, () -> store.recordEvidence(write));
            store.commit(initial(round));
            assertEquals(CommitResult.APPLIED, store.recordEvidence(write));
            assertEquals(CommitResult.DUPLICATE, store.recordEvidence(write));
            assertEquals(0, store.load(round).orElseThrow().version());
            assertThrows(EventCollisionException.class, () -> store.recordEvidence(
                    new EvidenceWrite(round, event, "COMBAT", TestPayloads.combat(round, event, 2))));
            assertThrows(IllegalArgumentException.class, () -> store.evidence(round, "COMBAT", 1001));
            assertEquals(1, store.evidence(round, "COMBAT", 1).size());
            assertThrows(EventCollisionException.class, () -> store.commit(
                    new SnapshotWrite(round, 0, 1, TestPayloads.snapshot(round, 1, 2), event, "CHECKPOINT")));
        }
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            assertArrayEquals(write.payload(), store.evidence(round, "COMBAT", 1).getFirst().payload());
            assertEquals(CommitResult.DUPLICATE, store.recordEvidence(write));
        }
    }

    @Test void corruptedEvidenceStopsQueryInsteadOfReturningGuessedAttribution() throws Exception {
        Path database = root.toRealPath().resolve("corrupt.sqlite");
        UUID round = UUID.randomUUID(), event = UUID.randomUUID();
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            store.commit(initial(round));
            store.recordEvidence(new EvidenceWrite(round, event, "COMBAT", TestPayloads.combat(round, event, 1)));
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database); var sql = connection.createStatement()) {
                sql.execute("UPDATE evidence_events SET payload=X'04'");
            }
            assertThrows(java.sql.SQLException.class, () -> store.evidence(round, "COMBAT", 10));
        }
    }

    @Test void undecodableCombatEvidenceIsRefusedBeforeAnyRowIsWritten() throws Exception {
        Path database = root.toRealPath().resolve("refused.sqlite");
        UUID round = UUID.randomUUID(), event = UUID.randomUUID();
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            store.commit(initial(round));
            var before = TableCounts.of(database);
            for (byte[] payload : new byte[][] {"not combat".getBytes(StandardCharsets.UTF_8),
                    TestPayloads.futureCombat(TestPayloads.combat(round, event, 1))}) {
                var refused = assertThrows(IllegalArgumentException.class,
                        () -> store.recordEvidence(new EvidenceWrite(round, event, "COMBAT", payload)));
                assertTrue(refused.getMessage().contains("战斗证据无法被当前版本解码"), refused.getMessage());
                assertEquals(before, TableCounts.of(database), "Refused evidence must leave no row anywhere");
                assertTrue(store.evidence(round, "COMBAT", 10).isEmpty());
            }
            // The refused event id was never taken: the decodable evidence under it is new.
            assertEquals(CommitResult.APPLIED, store.recordEvidence(
                    new EvidenceWrite(round, event, "COMBAT", TestPayloads.combat(round, event, 1))));
        }
    }

    @Test void combatEvidenceOfAnotherRoundIsRefusedBeforeAnyRowIsWritten() throws Exception {
        Path database = root.toRealPath().resolve("other-round.sqlite");
        UUID labelled = UUID.randomUUID(), content = UUID.randomUUID(), event = UUID.randomUUID();
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            store.commit(initial(labelled)); store.commit(initial(content));
            var before = TableCounts.of(database);
            var refused = assertThrows(IllegalArgumentException.class, () -> store.recordEvidence(
                    new EvidenceWrite(labelled, event, "COMBAT", TestPayloads.combat(content, event, 1))));
            assertTrue(refused.getMessage().contains("战斗证据内容与写入标签不一致"), refused.getMessage());
            assertEquals(before, TableCounts.of(database), "Refused evidence must leave no row anywhere");
        }
    }

    @Test void combatEvidenceOfAnotherEventIsRefusedBeforeAnyRowIsWritten() throws Exception {
        Path database = root.toRealPath().resolve("other-event.sqlite");
        UUID round = UUID.randomUUID(), labelled = UUID.randomUUID(), content = UUID.randomUUID();
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            store.commit(initial(round));
            var before = TableCounts.of(database);
            var refused = assertThrows(IllegalArgumentException.class, () -> store.recordEvidence(
                    new EvidenceWrite(round, labelled, "COMBAT", TestPayloads.combat(round, content, 1))));
            assertTrue(refused.getMessage().contains("战斗证据内容与写入标签不一致"), refused.getMessage());
            assertEquals(before, TableCounts.of(database), "Refused evidence must leave no row anywhere");
            // Neither id was taken: the evidence filed under its own event id is new.
            assertEquals(CommitResult.APPLIED, store.recordEvidence(
                    new EvidenceWrite(round, content, "COMBAT", TestPayloads.combat(round, content, 1))));
        }
    }

    @Test void evidenceOfAnyOtherKindStaysOpaqueToTheStore() throws Exception {
        Path database = root.toRealPath().resolve("opaque.sqlite");
        UUID round = UUID.randomUUID();
        byte[] opaque = "not combat".getBytes(StandardCharsets.UTF_8);
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            store.commit(initial(round));
            assertEquals(CommitResult.APPLIED, store.recordEvidence(new EvidenceWrite(round, UUID.randomUUID(), "NOTE", opaque)));
            assertArrayEquals(opaque, store.evidence(round, "NOTE", 10).getFirst().payload());
        }
    }
}
