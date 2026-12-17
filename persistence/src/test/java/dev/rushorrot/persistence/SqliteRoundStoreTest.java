package dev.rushorrot.persistence;

import dev.rushorrot.core.record.AdminAudit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SqliteRoundStoreTest {
    @TempDir Path temporaryDirectory;
    private Path database;
    private final UUID round = UUID.randomUUID();

    @BeforeEach
    void realDatabasePath() throws IOException {
        // macOS's system temporary path can itself be a symlink; the store accepts only real parents.
        database = temporaryDirectory.toRealPath().resolve("rounds.sqlite");
    }

    @Test
    void snapshotCommitUsesVersionsAndLatestTracksCreationRatherThanLateOldCheckpoints() throws Exception {
        UUID otherRound = UUID.randomUUID();
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            assertTrue(store.latest().isEmpty());
            assertEquals(CommitResult.STALE, store.commit(write(round, 0, 1)));
            assertTrue(store.load(round).isEmpty());
            assertEquals(CommitResult.APPLIED, store.commit(write(round, -1, 10)));
            assertEquals(CommitResult.STALE, store.commit(write(round, -1, 11)));
            assertArrayEquals(payload(round, 0, 10), store.load(round).orElseThrow().payload());
            assertEquals(CommitResult.APPLIED, store.commit(write(otherRound, -1, 20)));
            assertEquals(otherRound, store.latest().orElseThrow().roundId());
            assertEquals(CommitResult.APPLIED, store.commit(write(round, 0, 12)));
            var latest = store.latest().orElseThrow();
            assertEquals(otherRound, latest.roundId(), "A late old-round checkpoint must not become the active round on reopen");
            assertEquals(0, latest.version());
            assertArrayEquals(payload(otherRound, 0, 20), latest.payload());
            assertArrayEquals(payload(round, 1, 12), store.load(round).orElseThrow().payload());
        }
        try (var raw = raw(); var statement = raw.createStatement();
             var rows = statement.executeQuery("SELECT COUNT(*) FROM store_events")) {
            assertTrue(rows.next());
            assertEquals(3, rows.getInt(1), "Stale writes must not leave events");
        }
    }

    @Test
    void undecodableFirstSnapshotOfANewRoundIsRefusedLeavingNoRow() throws Exception {
        UUID event = UUID.randomUUID();
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            var empty = TableCounts.of(database);
            for (byte[] payload : undecodable(round, 0)) {
                var refused = assertThrows(IllegalArgumentException.class, () -> store.commit(new SnapshotWrite(round, -1, 0,
                        payload, event, "ROUND_CREATED", List.of(new PreparedOperation(UUID.randomUUID(), "RESET", 0, bytes("op"))))));
                assertTrue(refused.getMessage().contains("快照负载无法被当前版本解码"), refused.getMessage());
                assertEquals(empty, TableCounts.of(database), "A refused snapshot must leave no row anywhere");
                assertTrue(store.load(round).isEmpty());
                assertTrue(store.latest().isEmpty());
            }
            // The refused event id was never taken.
            var legal = new SnapshotWrite(round, -1, 0, payload(round, 0, 10), event, "ROUND_CREATED");
            assertEquals(CommitResult.APPLIED, store.commit(legal));
            assertArrayEquals(legal.payload(), store.latest().orElseThrow().payload());
        }
    }

    @Test
    void undecodableSnapshotOfAnExistingRoundIsRefusedLeavingItUnchanged() throws Exception {
        UUID event = UUID.randomUUID();
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            store.commit(write(round, -1, 10));
            var committed = TableCounts.of(database);
            for (byte[] payload : undecodable(round, 1)) {
                assertThrows(IllegalArgumentException.class, () -> store.commit(new SnapshotWrite(round, 0, 1, payload, event, "UPDATE")));
                var audit = new AdminAudit(event, round, "admin", "CHECKPOINT", "检查", "0", "1", 1000);
                assertThrows(IllegalArgumentException.class, () -> store.commitAdmin(
                        new SnapshotWrite(round, 0, 1, payload, event, "ADMIN_CHECKPOINT"), audit));
                assertEquals(committed, TableCounts.of(database), "A refused snapshot must leave no row anywhere");
                assertEquals(0, store.load(round).orElseThrow().version());
                assertArrayEquals(payload(round, 0, 10), store.load(round).orElseThrow().payload());
            }
            assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, 0, 1, payload(round, 1, 11), event, "UPDATE")));
        }
    }

    /** Snapshot payloads of {@code round} at {@code version} this build cannot decode: noise, and a newer build's schema. */
    private static byte[][] undecodable(UUID round, long version) {
        return new byte[][] {bytes("not a snapshot"), TestPayloads.futureSnapshot(payload(round, version, 10))};
    }

    @Test
    void identicalEventsReplayAfterLaterCommitsButEventCollisionsRejectEveryChangedField() throws Exception {
        UUID event = UUID.randomUUID();
        var initial = new SnapshotWrite(round, -1, 0, payload(round, 0, 10), event, "ROUND_CREATED");
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            assertEquals(CommitResult.APPLIED, store.commit(initial));
            store.commit(write(round, 0, 11));
            assertEquals(CommitResult.DUPLICATE, store.commit(initial));
            assertThrows(EventCollisionException.class, () -> store.commit(
                    new SnapshotWrite(round, -1, 0, payload(round, 0, 12), event, "ROUND_CREATED")));
            assertThrows(EventCollisionException.class, () -> store.commit(
                    new SnapshotWrite(round, -1, 0, initial.payload(), event, "DIFFERENT_TYPE")));
            assertThrows(EventCollisionException.class, () -> store.commit(
                    new SnapshotWrite(UUID.randomUUID(), -1, 0, initial.payload(), event, "ROUND_CREATED")));
            assertThrows(EventCollisionException.class, () -> store.commit(
                    new SnapshotWrite(round, 0, 1, initial.payload(), event, "ROUND_CREATED")));
            assertArrayEquals(payload(round, 1, 11), store.load(round).orElseThrow().payload());
        }
    }

    @Test
    void operationCollisionRollsBackSnapshotEventAndOtherPreparedOperations() throws Exception {
        UUID existingOperation = UUID.randomUUID();
        UUID newOperation = UUID.randomUUID();
        UUID failedEvent = UUID.randomUUID();
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            store.commit(new SnapshotWrite(round, -1, 0, payload(round, 0, 10), UUID.randomUUID(), "INITIAL",
                    List.of(new PreparedOperation(existingOperation, "RESET", 0, bytes("old")))));
            var failure = new SnapshotWrite(round, 0, 1, payload(round, 1, 11), failedEvent, "RESET",
                    List.of(new PreparedOperation(newOperation, "RESET", 1, bytes("new")),
                            new PreparedOperation(existingOperation, "RESET", 1, bytes("collision"))));
            assertThrows(SQLException.class, () -> store.commit(failure));
            assertEquals(0, store.load(round).orElseThrow().version());
            assertArrayEquals(payload(round, 0, 10), store.load(round).orElseThrow().payload());
            assertEquals(1, store.operations(round).size());
            assertTrue(store.operation(round, newOperation).isEmpty());
            assertEquals(CommitResult.APPLIED, store.commit(
                    new SnapshotWrite(round, 0, 1, payload(round, 1, 12), failedEvent, "RESET")),
                    "The rolled-back event ID must be available for the retry");
        }
    }

    @Test
    void duplicateDigestIncludesPreparedOperationPayloadAndIgnoresListOrdering() throws Exception {
        UUID event = UUID.randomUUID();
        var a = new PreparedOperation(UUID.randomUUID(), "RESET", 0, bytes("a"));
        var b = new PreparedOperation(UUID.randomUUID(), "BOOK", 0, bytes("b"));
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            store.commit(new SnapshotWrite(round, -1, 0, payload(round, 0, 10), event, "INITIAL", List.of(a, b)));
            assertEquals(CommitResult.DUPLICATE, store.commit(
                    new SnapshotWrite(round, -1, 0, payload(round, 0, 10), event, "INITIAL", List.of(b, a))));
            assertThrows(EventCollisionException.class, () -> store.commit(new SnapshotWrite(round, -1, 0,
                    payload(round, 0, 10), event, "INITIAL", List.of(
                            new PreparedOperation(a.operationId(), "RESET", 0, bytes("changed")), b))));
        }
    }

    @Test
    void operationsRecoverAcrossReopenWithMonotonicStageAndIndependentVersionCas() throws Exception {
        UUID operationId = UUID.randomUUID();
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            store.commit(new SnapshotWrite(round, -1, 0, payload(round, 0, 10), UUID.randomUUID(), "INITIAL",
                    List.of(new PreparedOperation(operationId, "PLAYER_RESET", 0, bytes("target")))));
        }
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            var prepared = store.pendingOperations(round).getFirst();
            assertEquals(OperationStage.PREPARED, prepared.stage());
            assertEquals(0, prepared.expectedVersion());
            assertEquals(0, prepared.version());
            assertThrows(IllegalArgumentException.class,
                    () -> store.advanceOperation(round, operationId, 0, OperationStage.VERIFIED));
            assertEquals(OperationAdvanceResult.STALE,
                    store.advanceOperation(UUID.randomUUID(), operationId, 0, OperationStage.APPLIED));
            assertEquals(OperationAdvanceResult.APPLIED,
                    store.advanceOperation(round, operationId, 0, OperationStage.APPLIED));
            assertEquals(OperationAdvanceResult.DUPLICATE,
                    store.advanceOperation(round, operationId, 0, OperationStage.APPLIED));
            store.commit(write(round, 0, 11));
            assertEquals(OperationAdvanceResult.STALE,
                    store.advanceOperation(round, operationId, 0, OperationStage.VERIFIED));
            assertEquals(OperationAdvanceResult.APPLIED,
                    store.advanceOperation(round, operationId, 1, OperationStage.VERIFIED));
            assertEquals(OperationAdvanceResult.DUPLICATE,
                    store.advanceOperation(round, operationId, 1, OperationStage.VERIFIED));
            assertEquals(OperationAdvanceResult.DUPLICATE,
                    store.advanceOperation(round, operationId, 0, OperationStage.APPLIED),
                    "A historical retry must not undo or fail a completed verification");
            assertTrue(store.pendingOperations(round).isEmpty());
            assertEquals(2, store.operation(round, operationId).orElseThrow().version());
            assertThrows(IllegalArgumentException.class,
                    () -> store.advanceOperation(round, operationId, 2, OperationStage.PREPARED));
        }
    }

    @Test
    void nativeWriteLockFailureLeavesNoPartialCommitAndStoreCanRetry() throws Exception {
        try (var store = new SqliteRoundStore(database, 30, "test", "test"); var lock = raw(); var sql = lock.createStatement()) {
            store.commit(write(round, -1, 10));
            lock.setAutoCommit(false);
            sql.executeUpdate("UPDATE round_snapshots SET payload=payload");
            var next = write(round, 0, 11);
            var failure = assertThrows(SQLException.class, () -> store.commit(next));
            assertTrue(failure.getMessage().contains("SQLITE_BUSY"));
            assertArrayEquals(payload(round, 0, 10), store.load(round).orElseThrow().payload());
            lock.rollback();
            assertEquals(CommitResult.APPLIED, store.commit(next));
        }
        try (var store = new SqliteRoundStore(database, "test", "test"); var raw = raw(); var sql = raw.createStatement();
             var check = sql.executeQuery("PRAGMA integrity_check")) {
            assertArrayEquals(payload(round, 1, 11), store.load(round).orElseThrow().payload());
            assertTrue(check.next());
            assertEquals("ok", check.getString(1));
        }
    }

    @Test
    void twoStoreConnectionsSerializeCasSoOnlyOneCompetingWriteCommits() throws Exception {
        try (var first = new SqliteRoundStore(database, "test", "test"); var second = new SqliteRoundStore(database, "test", "test")) {
            first.commit(write(round, -1, 10));
            assertEquals(CommitResult.APPLIED, second.commit(write(round, 0, 11)));
            assertEquals(CommitResult.STALE, first.commit(write(round, 0, 12)));
            assertArrayEquals(payload(round, 1, 11), first.load(round).orElseThrow().payload());
        }
    }

    @Test
    void validByteSnapshotTamperingFailsLoadsAndCasInsteadOfSilentlyChangingState() throws Exception {
        try (var store = new SqliteRoundStore(database, "test", "test"); var raw = raw();
             var tamper = raw.prepareStatement("UPDATE round_snapshots SET payload=? WHERE round_id=?")) {
            store.commit(write(round, -1, 100));
            // A payload the store could decode, swapped in without its digest.
            tamper.setBytes(1, payload(round, 0, 999));
            tamper.setString(2, round.toString());
            assertEquals(1, tamper.executeUpdate());
            assertThrows(SQLException.class, () -> store.load(round));
            assertThrows(SQLException.class, store::latest);
            assertThrows(SQLException.class, () -> store.commit(write(round, 0, 101)));
            try (var sql = raw.createStatement(); var rows = sql.executeQuery("SELECT COUNT(*) FROM store_events")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1), "Rejected reads must not allow an unverified CAS update");
            }
        }
    }

    @Test
    void missingOwningRoundEventIsAnErrorRatherThanAnEmptyOrOlderRound() throws Exception {
        UUID later = UUID.randomUUID();
        try (var store = new SqliteRoundStore(database, "test", "test"); var raw = raw();
             var remove = raw.prepareStatement("DELETE FROM store_events WHERE round_id=?")) {
            store.commit(write(round, -1, 10));
            store.commit(write(later, -1, 20));
            remove.setString(1, later.toString());
            assertEquals(1, remove.executeUpdate());
            assertThrows(SQLException.class, () -> store.load(later));
            assertThrows(SQLException.class, store::latest, "Missing event must not silently reveal an older round");
            assertArrayEquals(payload(round, 0, 10), store.load(round).orElseThrow().payload());
        }
    }

    @Test
    void schemaCreationFailureRollsBackEarlierDdlAndUserVersion() throws Exception {
        try (var raw = raw(); var sql = raw.createStatement()) {
            sql.execute("CREATE TABLE round_snapshots(unrelated TEXT)");
        }
        assertThrows(SQLException.class, () -> new SqliteRoundStore(database, "test", "test"));
        try (var raw = raw(); var sql = raw.createStatement()) {
            try (var rows = sql.executeQuery("PRAGMA user_version")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
            try (var rows = sql.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name='store_events'")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1), "DDL before a creation failure must roll back");
            }
        }
    }

    @Test
    void rejectsNewerSchemasWithoutChangingTheirVersionOrJournalMode() throws Exception {
        try (var raw = raw(); var sql = raw.createStatement()) {
            sql.execute("PRAGMA user_version=" + (SqliteRoundStore.RECORDS_VERSION + 1));
            sql.execute("CREATE TABLE future_data(value TEXT)");
            sql.execute("INSERT INTO future_data VALUES ('preserved')");
        }
        var failure = assertThrows(IncompatibleStoreException.class, () -> new SqliteRoundStore(database, "test", "test"));
        assertTrue(failure.newer());
        assertEquals(SqliteRoundStore.RECORDS_VERSION + 1, failure.storedVersion());
        assertEquals(SqliteRoundStore.RECORDS_VERSION, failure.supportedVersion());
        try (var raw = raw(); var sql = raw.createStatement()) {
            try (var rows = sql.executeQuery("PRAGMA user_version")) { assertTrue(rows.next()); assertEquals(SqliteRoundStore.RECORDS_VERSION + 1, rows.getInt(1)); }
            try (var rows = sql.executeQuery("PRAGMA journal_mode")) { assertTrue(rows.next()); assertEquals("delete", rows.getString(1)); }
            try (var rows = sql.executeQuery("SELECT value FROM future_data")) { assertTrue(rows.next()); assertEquals("preserved", rows.getString(1)); }
        }
    }

    @Test
    void createsAFreshDatabaseAtTheCurrentSchema() throws Exception {
        new SqliteRoundStore(database, "test", "test").close();
        try (var raw = raw(); var sql = raw.createStatement(); var rows = sql.executeQuery("PRAGMA user_version")) {
            assertTrue(rows.next());
            assertEquals(12, rows.getInt(1));
            assertEquals(SqliteRoundStore.RECORDS_VERSION, rows.getInt(1));
        }
        // Reopening a current database creates nothing and changes nothing.
        try (var store = new SqliteRoundStore(database, "test", "test")) { assertTrue(store.latest().isEmpty()); }
    }

    @Test
    void rejectsEverySchemaOlderThanTheMigratableOneWithoutChangingIt() throws Exception {
        for (int version = 1; version < SqliteRoundStore.OLDEST_MIGRATABLE_VERSION; version++) {
            Path old = temporaryDirectory.toRealPath().resolve("schema-" + version + ".sqlite");
            try (var raw = DriverManager.getConnection("jdbc:sqlite:" + old); var sql = raw.createStatement()) {
                sql.execute("CREATE TABLE old_data(value TEXT)");
                sql.execute("INSERT INTO old_data VALUES ('preserved')");
                sql.execute("PRAGMA user_version=" + version);
            }
            var failure = assertThrows(IncompatibleStoreException.class, () -> new SqliteRoundStore(old, "test", "test"));
            assertFalse(failure.newer());
            assertEquals(version, failure.storedVersion());
            assertEquals(SqliteRoundStore.RECORDS_VERSION, failure.supportedVersion());
            assertTrue(failure.getMessage().contains("schema " + version + "，"), failure.getMessage());
            try (var raw = DriverManager.getConnection("jdbc:sqlite:" + old); var sql = raw.createStatement()) {
                try (var rows = sql.executeQuery("PRAGMA user_version")) { assertTrue(rows.next()); assertEquals(version, rows.getInt(1)); }
                try (var rows = sql.executeQuery("PRAGMA journal_mode")) { assertTrue(rows.next()); assertEquals("delete", rows.getString(1)); }
                try (var rows = sql.executeQuery("SELECT value FROM old_data")) { assertTrue(rows.next()); assertEquals("preserved", rows.getString(1)); }
                try (var rows = sql.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name='store_events'")) {
                    assertTrue(rows.next()); assertEquals(0, rows.getInt(1), "An old database gains no tables");
                }
            }
        }
    }

    /**
     * Issue #185: a real old store is in WAL mode and, after an unclean stop, has an unmerged {@code -wal}. Refusing it may
     * checkpoint that WAL into the main file on close, so the promise is unchanged content, not untouched files.
     */
    @Test
    void rejectsAnOlderWalStoreWithAnUnmergedWalKeepingItsContent() throws Exception {
        int version = SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1;
        Path live = temporaryDirectory.toRealPath().resolve("live.sqlite"), old = temporaryDirectory.toRealPath().resolve("old.sqlite");
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + live); var sql = raw.createStatement()) {
            sql.execute("PRAGMA journal_mode=WAL");
            sql.execute("PRAGMA wal_autocheckpoint=0");
            sql.execute("CREATE TABLE old_data(value TEXT)");
            sql.execute("PRAGMA user_version=" + version);
            for (int i = 0; i < 50; i++) sql.execute("INSERT INTO old_data VALUES ('row " + i + "')");
            // Copied while the writer is still open: the files a server leaves behind when it stops uncleanly.
            for (String suffix : new String[] {"", "-wal", "-shm"}) Files.copy(Path.of(live + suffix), Path.of(old + suffix));
        }
        assertTrue(Files.size(Path.of(old + "-wal")) > 0, "The copy must carry an unmerged WAL");

        var failure = assertThrows(IncompatibleStoreException.class, () -> new SqliteRoundStore(old, "test", "test"));
        assertEquals(version, failure.storedVersion());
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + old); var sql = raw.createStatement()) {
            try (var rows = sql.executeQuery("PRAGMA user_version")) { assertTrue(rows.next()); assertEquals(version, rows.getInt(1)); }
            try (var rows = sql.executeQuery("PRAGMA journal_mode")) { assertTrue(rows.next()); assertEquals("wal", rows.getString(1)); }
            try (var rows = sql.executeQuery("SELECT COUNT(*), MIN(value), MAX(value) FROM old_data")) {
                assertTrue(rows.next()); assertEquals(50, rows.getInt(1), "Every row written to the WAL survives the refusal");
                assertEquals("row 0", rows.getString(2)); assertEquals("row 9", rows.getString(3));
            }
            try (var rows = sql.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name='store_events'")) {
                assertTrue(rows.next()); assertEquals(0, rows.getInt(1), "An old database gains no tables");
            }
        }
    }

    @Test
    void theSchemaProbeNamesOnlySchemasThisBuildRefuses() throws Exception {
        new SqliteRoundStore(database, "test", "test").close();
        assertTrue(SqliteRoundStore.incompatibleSchema(database).isEmpty(), "The current schema opens");
        Path blank = temporaryDirectory.toRealPath().resolve("blank.sqlite");
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + blank); var sql = raw.createStatement()) { sql.execute("CREATE TABLE t(v)"); }
        assertTrue(SqliteRoundStore.incompatibleSchema(blank).isEmpty(), "A blank database opens");
        try (var raw = raw(); var sql = raw.createStatement()) { sql.execute("PRAGMA user_version=" + SqliteRoundStore.OLDEST_MIGRATABLE_VERSION); }
        assertTrue(SqliteRoundStore.incompatibleSchema(database).isEmpty(), "The migratable schema opens");
        for (int version : new int[] {1, SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, SqliteRoundStore.RECORDS_VERSION + 1}) {
            try (var raw = raw(); var sql = raw.createStatement()) { sql.execute("PRAGMA user_version=" + version); }
            assertEquals(java.util.OptionalInt.of(version), SqliteRoundStore.incompatibleSchema(database));
        }
        Path noise = temporaryDirectory.toRealPath().resolve("noise.sqlite");
        Files.write(noise, "not a database at all, long enough to fill a header ............................................".getBytes(StandardCharsets.UTF_8));
        assertThrows(SQLException.class, () -> SqliteRoundStore.incompatibleSchema(noise), "Damage is never a version");
        assertThrows(IOException.class, () -> SqliteRoundStore.incompatibleSchema(temporaryDirectory.resolve("missing.sqlite")));
    }

    /** A store killed before its first checkpoint keeps its schema only in the WAL; the probe must read it there. */
    @Test
    void theSchemaProbeReadsAVersionStillInTheWal() throws Exception {
        int version = SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1;
        Path live = temporaryDirectory.toRealPath().resolve("live.sqlite"), old = temporaryDirectory.toRealPath().resolve("old.sqlite");
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + live); var sql = raw.createStatement()) {
            sql.execute("PRAGMA journal_mode=WAL");
            sql.execute("PRAGMA wal_autocheckpoint=0");
            sql.execute("CREATE TABLE old_data(value TEXT)");
            sql.execute("PRAGMA user_version=" + version);
            for (String suffix : new String[] {"", "-wal", "-shm"}) Files.copy(Path.of(live + suffix), Path.of(old + suffix));
        }
        byte[] header = Files.readAllBytes(old);
        assertEquals(0, header.length < 64 ? 0 : java.nio.ByteBuffer.wrap(header, 60, 4).getInt(), "The main file's header still says 0");
        long wal = Files.size(Path.of(old + "-wal"));
        assertEquals(java.util.OptionalInt.of(version), SqliteRoundStore.incompatibleSchema(old));
        assertEquals(wal, Files.size(Path.of(old + "-wal")), "The read-only probe never checkpoints the WAL");
    }

    @Test
    void inspectionRefusesSchemasItNeitherReadsNorMigrates() throws Exception {
        try (var store = new SqliteRoundStore(database, "test", "test")) { store.commit(write(round, -1, 10)); }
        for (int version : new int[] {SqliteRoundStore.OLDEST_MIGRATABLE_VERSION - 1, 1, SqliteRoundStore.RECORDS_VERSION + 1}) {
            try (var raw = raw(); var sql = raw.createStatement()) { sql.execute("PRAGMA user_version=" + version); }
            assertThrows(SQLException.class, () -> SqliteRoundStore.inspectLatest(database));
            try (var raw = raw(); var sql = raw.createStatement(); var rows = sql.executeQuery("PRAGMA user_version")) {
                assertTrue(rows.next()); assertEquals(version, rows.getInt(1), "Inspection never rewrites the version");
            }
        }
    }

    @Test
    void configuresWalAndEnforcesForeignKeys() throws Exception {
        try (var store = new SqliteRoundStore(database, "test", "test"); var raw = raw(); var sql = raw.createStatement()) {
            store.commit(write(round, -1, 10));
            try (var rows = sql.executeQuery("PRAGMA journal_mode")) { assertTrue(rows.next()); assertEquals("wal", rows.getString(1)); }
            // A store-triggered invalid reference proves foreign_keys applies on its actual connection.
            sql.execute("""
                    CREATE TRIGGER fail_fk AFTER UPDATE ON round_snapshots
                    BEGIN INSERT INTO operations VALUES ('invalid', 'missing-round', 'missing-event', 'TEST', 1, x'', 'PREPARED', 0); END
                    """);
            assertThrows(SQLException.class, () -> store.commit(write(round, 0, 11)));
            assertEquals(0, store.load(round).orElseThrow().version());
        }
    }

    @Test
    void rejectsSymbolicLinkDatabaseParentsAndSQLiteSidecars() throws Exception {
        var real = database.getParent();
        var outside = Files.createDirectory(real.resolve("outside"));
        var linkedParent = real.resolve("linked");
        Files.createSymbolicLink(linkedParent, outside);
        assertThrows(IOException.class, () -> new SqliteRoundStore(linkedParent.resolve("escaped.sqlite"), "test", "test"));
        assertFalse(Files.exists(outside.resolve("escaped.sqlite")));
        var target = Files.write(real.resolve("target.sqlite"), bytes("preserve"));
        Files.createSymbolicLink(database, target);
        assertThrows(IOException.class, () -> new SqliteRoundStore(database, "test", "test"));
        Files.delete(database);
        Files.createSymbolicLink(database.resolveSibling("rounds.sqlite-wal"), target);
        assertThrows(IOException.class, () -> new SqliteRoundStore(database, "test", "test"));
        assertEquals("preserve", Files.readString(target));
    }

    @Test
    void refusesSidecarSymlinkIntroducedAfterOpening() throws Exception {
        var target = Files.write(database.getParent().resolve("target"), bytes("preserve"));
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            Files.createSymbolicLink(database.resolveSibling("rounds.sqlite-journal"), target);
            assertThrows(SQLException.class, () -> store.commit(write(round, -1, 10)));
        }
        assertEquals("preserve", Files.readString(target));
    }

    @Test
    void createsMissingDirectoriesButRejectsDirectoryAsDatabaseAndJdbcQueryPaths() throws Exception {
        try (var store = new SqliteRoundStore(database.getParent().resolve("nested/data/rounds.sqlite"), "test", "test")) {
            assertEquals(CommitResult.APPLIED, store.commit(write(round, -1, 10)));
        }
        assertThrows(IOException.class, () -> new SqliteRoundStore(database.getParent(), "test", "test"));
        assertThrows(IOException.class, () -> new SqliteRoundStore(database.resolveSibling("rounds.sqlite?mode=memory"), "test", "test"));
    }

    @Test
    void valueObjectsOwnTheirByteArraysAndValidateVersions() {
        byte[] source = bytes("safe");
        var op = new PreparedOperation(UUID.randomUUID(), "RESET", 0, source);
        var write = new SnapshotWrite(round, -1, 0, source, UUID.randomUUID(), "CREATE", List.of(op));
        var snapshot = new SnapshotData(round, 0, source);
        source[0] = 0;
        write.payload()[0] = 1;
        snapshot.payload()[0] = 1;
        op.payload()[0] = 1;
        assertEquals("safe", text(write.payload()));
        assertEquals("safe", text(snapshot.payload()));
        assertEquals("safe", text(op.payload()));
        assertThrows(IllegalArgumentException.class,
                () -> new SnapshotWrite(round, -1, 1, source, UUID.randomUUID(), "CREATE"));
        assertThrows(IllegalArgumentException.class,
                () -> new SnapshotWrite(round, Long.MAX_VALUE, Long.MIN_VALUE, source, UUID.randomUUID(), "CREATE"));
        assertThrows(IllegalArgumentException.class,
                () -> new SnapshotWrite(round, 0, 1, source, UUID.randomUUID(), "CREATE", List.of(op)));
        assertThrows(IllegalArgumentException.class,
                () -> new SnapshotWrite(round, -1, 0, source, UUID.randomUUID(), "CREATE", List.of(op, op)));
    }

    private Connection raw() throws SQLException { return DriverManager.getConnection("jdbc:sqlite:" + database); }

    private static SnapshotWrite write(UUID round, long previousVersion, long marker) {
        return TestPayloads.write(round, previousVersion, marker);
    }

    private static byte[] payload(UUID round, long version, long marker) { return TestPayloads.snapshot(round, version, marker); }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static String text(byte[] value) { return new String(value, StandardCharsets.UTF_8); }
}
