package dev.rushorrot.persistence;

import static dev.rushorrot.persistence.RoundsV10FixtureGenerator.A;
import static dev.rushorrot.persistence.RoundsV10FixtureGenerator.LAST_SEQUENCE;
import static dev.rushorrot.persistence.RoundsV10FixtureGenerator.PLAYERS;
import static dev.rushorrot.persistence.RoundsV10FixtureGenerator.round;
import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.record.AdminAudit;
import dev.rushorrot.core.record.HistoryRevision;
import dev.rushorrot.core.record.Season;
import dev.rushorrot.core.round.PauseReason;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundSnapshotCodec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Records schema 10 to 11 and on to 12 on a database a schema 10 server left ({@link RoundsV10FixtureGenerator}), 11 to 12
 * alone, the live reset that keeps every record, and the probe that tells the cases apart.
 */
class RecordsMigrationTest {
    private static final List<String> LIVE_TABLES = List.of("store_events", "round_snapshots", "operations", "evidence_events", "round_terminals");
    private static final List<String> UNSETTLED_RESIDUE = List.of("participant_records", "progress_events", "round_advancements", "advancement_sets");

    @TempDir Path directory;
    private Path db;

    @BeforeEach void copyFixture() throws Exception {
        db = directory.toRealPath().resolve("rounds.sqlite");
        Files.copy(Path.of(getClass().getResource("/fixtures/rounds-v10.sqlite").toURI()), db);
    }

    private static String expected() throws Exception {
        return Files.readString(Path.of(RecordsMigrationTest.class.getResource("/fixtures/rounds-v10.expected.txt").toURI()));
    }

    // ---- Migration --------------------------------------------------------------------------------------------------

    @Test void aSchema10DatabaseMigratesShowingEveryRecordAsThatBuildDid() throws Exception {
        assertEquals(10, userVersion(db));
        var sequences = sequences(db);
        // A read-only look neither migrates nor needs to.
        var inspected = SqliteRoundStore.inspectLatest(db).orElseThrow();
        assertEquals(round(10), inspected.roundId()); assertEquals(RoundPhase.RUNNING, inspected.phase());
        assertEquals(10, userVersion(db));

        try (var store = new SqliteRoundStore(db, "1.0.0-test", "test")) {
            assertEquals(expected(), FixtureDump.of(store, PLAYERS, LAST_SEQUENCE));
            store.checkIntegrity();
            // The round in play is still the one to resume, with what it recorded so far.
            var latest = store.latest().orElseThrow();
            assertEquals(round(10), latest.roundId());
            var running = RoundSnapshotCodec.decode(latest.payload());
            assertEquals(10, running.sequence()); assertEquals(RoundPhase.RUNNING, running.phase());
            assertEquals(1, store.participantRecord(round(10), A).orElseThrow().advancementCount());
            assertEquals(11, store.nextRoundSequence());
            assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round(10), latest.version(), latest.version() + 1,
                    RoundSnapshotCodec.encode(new RoundSnapshot(running.roundId(), running.sequence(), running.seed(), latest.version() + 1,
                            running.rules(), running.phase(), running.pauseReason(), running.challengeNanos() + 1, running.remainingPhaseNanos(),
                            running.participants(), running.cleanShutdown(), running.timingUncertain(), null)), UUID.randomUUID(), "CHECKPOINT")));
        }
        assertEquals(SqliteRoundStore.RECORDS_VERSION, userVersion(db));
        try (var raw = raw(db); var sql = raw.createStatement()) {
            try (var rows = sql.executeQuery("SELECT version FROM live_schema")) { assertTrue(rows.next()); assertEquals(1, rows.getInt(1)); }
            // Settled through first-dragon evidence exactly when schema 10 kept a terminal: every win, the unattributed round 8 too.
            var evidence = new TreeMap<String, Boolean>();
            try (var rows = sql.executeQuery("SELECT round_id,first_dragon_evidence FROM history_originals")) {
                while (rows.next()) evidence.put(rows.getString(1), rows.getBoolean(2));
            }
            var expected = new TreeMap<String, Boolean>();
            for (int sequence : new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9}) expected.put(round(sequence).toString(), sequence != 2 && sequence != 3);
            assertEquals(expected, evidence);
            // Schema 12's season editions and notices start empty: the session records the running build's edition.
            for (String table : List.of("season_editions", "season_notices")) {
                try (var rows = sql.executeQuery("SELECT COUNT(*) FROM " + table)) { rows.next(); assertEquals(0, rows.getInt(1), table); }
            }
            // Every history is a round record now, none a snapshot.
            for (String table : List.of("history_rounds", "history_originals")) {
                try (var rows = sql.executeQuery("SELECT payload FROM " + table)) {
                    while (rows.next()) assertDoesNotThrow(() -> RecordEncoding.roundRecord(rows.getBytes(1)), table);
                }
            }
        }
        // AUTOINCREMENT keeps counting where the rebuilt tables left off.
        assertEquals(sequences, sequences(db));
        assertEquals(schema(fresh()), schema(db), "A migrated database has exactly the tables, keys and indexes of a fresh one");
        // Reopening migrates nothing again and still shows the same records.
        try (var store = new SqliteRoundStore(db, "1.0.0-test", "test")) { assertEquals(expected(), FixtureDump.of(store, PLAYERS, LAST_SEQUENCE)); }
        assertEquals(new StoreProbe(StoreProbe.Records.CURRENT, SqliteRoundStore.RECORDS_VERSION, true), SqliteRoundStore.probe(db));
    }

    @Test void aSchema11DatabaseGainsEmptySeasonEditionsAndNoticesAndShowsTheSameRecords() throws Exception {
        new SqliteRoundStore(db, "test", "test").close();
        // Schema 11 is schema 12 without its two new tables.
        try (var raw = raw(db); var sql = raw.createStatement()) {
            sql.execute("DROP TABLE season_editions"); sql.execute("DROP TABLE season_notices"); sql.execute("PRAGMA user_version=11");
        }
        var counts = TableCounts.of(db);
        var probe = SqliteRoundStore.probe(db);
        assertEquals(new StoreProbe(StoreProbe.Records.MIGRATABLE, 11, true), probe);
        assertTrue(probe.opens());
        assertTrue(SqliteRoundStore.currentEdition(db).isEmpty(), "Schema 11 keeps no editions");
        assertEquals(round(10), SqliteRoundStore.inspectLatest(db).orElseThrow().roundId(), "Read-only inspection reads schema 11");
        assertEquals(11, userVersion(db), "Nothing read-only migrates");

        try (var store = new SqliteRoundStore(db, "test", "test")) {
            assertEquals(expected(), FixtureDump.of(store, PLAYERS, LAST_SEQUENCE));
            assertEquals(List.of(), store.seasonEditions());
            assertFalse(store.noticeSeen(2, A));
            assertEquals(round(10), store.latest().orElseThrow().roundId(), "The round in play survives");
        }
        assertEquals(SqliteRoundStore.RECORDS_VERSION, userVersion(db));
        var after = TableCounts.of(db);
        assertEquals(0, after.remove("season_editions")); assertEquals(0, after.remove("season_notices"));
        assertEquals(counts, after);
        assertEquals(schema(fresh()), schema(db), "A migrated database has exactly the tables, keys and indexes of a fresh one");
    }

    @Test void aHistoryInASnapshotFormatThisBuildNoLongerReadsLeavesTheFileAsItWas() throws Exception {
        try (var raw = raw(db); var sql = raw.createStatement()) {
            // Round 1 is unrevised: its history and original are the same snapshot bytes, under the schema 10 digest.
            byte[] payload;
            try (var rows = sql.executeQuery("SELECT payload FROM history_rounds WHERE round_id='" + round(1) + "'")) { rows.next(); payload = rows.getBytes(1); }
            byte[] old = TestPayloads.futureSnapshot(payload);
            for (String table : List.of("history_rounds", "history_originals")) {
                try (var statement = raw.prepareStatement("UPDATE " + table + " SET payload=?,payload_digest=? WHERE round_id=?")) {
                    statement.setBytes(1, old); statement.setBytes(2, RecordEncoding.historyDigest(old, true));
                    statement.setString(3, round(1).toString()); assertEquals(1, statement.executeUpdate());
                }
            }
        }
        var counts = TableCounts.of(db);
        var probe = SqliteRoundStore.probe(db);
        assertEquals(StoreProbe.Records.UNMIGRATABLE, probe.records()); assertTrue(probe.discardsRecords());
        var refused = assertThrows(UnmigratableRecordsException.class, () -> new SqliteRoundStore(db, "test", "test"));
        assertEquals(10, refused.storedVersion());
        assertThrows(UnmigratableRecordsException.class, () -> SqliteRoundStore.resetLive(db));
        assertEquals(10, userVersion(db), "The migration rolled back");
        assertEquals(counts, TableCounts.of(db));
        try (var raw = raw(db); var sql = raw.createStatement();
             var rows = sql.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name IN ('live_schema','new_history_rounds')")) {
            rows.next(); assertEquals(0, rows.getInt(1));
        }
    }

    @Test void damagedSchema10RecordsAreNeverMigrated() throws Exception {
        try (var raw = raw(db); var sql = raw.createStatement()) {
            sql.execute("UPDATE history_revisions SET before_digest=zeroblob(32) WHERE round_id='" + round(4) + "'");
        }
        // The probe makes the migration's own checks, so a start sets such a database aside rather than failing to migrate it.
        var probed = assertThrows(SQLException.class, () -> SqliteRoundStore.probe(db));
        assertFalse(probed instanceof UnmigratableRecordsException, "Damage is not an old format");
        assertTrue(probed.getMessage().contains("Schema 10 revision predecessor digest mismatch"), probed.getMessage());
        var damaged = assertThrows(SQLException.class, () -> new SqliteRoundStore(db, "test", "test"));
        assertFalse(damaged instanceof UnmigratableRecordsException, "Damage is not an old format");
        assertTrue(damaged.getMessage().contains("Schema 10 revision predecessor digest mismatch"), damaged.getMessage());
        assertEquals(10, userVersion(db));
    }

    // Schema 10 verified each original against its first-dragon terminal and every row the terminal rests on; so does the
    // migration, and a terminal that does not check out is damage, never an old format.

    @Test void aTerminalNamingAnotherDragonIsNeverMigrated() throws Exception {
        refusedAsDamage("UPDATE round_terminals SET first_dragon_id='" + UUID.randomUUID() + "' WHERE round_id='" + round(1) + "'",
                "Terminal payload or tags are invalid");
    }

    @Test void aTerminalWhoseSnapshotIsNotItsWriteIsNeverMigrated() throws Exception {
        byte[] other = TestPayloads.snapshot(round(1), 0, 99);
        try (var raw = raw(db); var update = raw.prepareStatement("UPDATE round_terminals SET payload=?,payload_digest=? WHERE round_id=?")) {
            update.setBytes(1, other); update.setBytes(2, WriteDigest.payload(other)); update.setString(3, round(1).toString());
            assertEquals(1, update.executeUpdate());
        }
        refusedAsDamage(null, "Terminal event snapshot payload digest is missing or does not match");
    }

    @Test void aTerminalWhoseEvidenceDigestIsWrongIsNeverMigrated() throws Exception {
        refusedAsDamage("UPDATE evidence_events SET write_digest=zeroblob(32) WHERE event_id=(SELECT combat_event_id FROM round_terminals WHERE round_id='"
                + round(1) + "')", "Terminal labels or owning write digests do not match");
    }

    @Test void anOriginalThatIsNotItsTerminalsSnapshotIsDamage() throws Exception {
        try (var raw = raw(db)) {
            var refused = assertThrows(SQLException.class, () -> RecordsMigration.verify(raw, round -> Optional.of(new byte[] {1})));
            assertFalse(refused instanceof UnmigratableRecordsException);
            assertTrue(refused.getMessage().startsWith("Schema 10 original does not match its terminal snapshot"), refused.getMessage());
        }
    }

    /** {@code damage} (when given) leaves a database neither the probe passes nor a writing open migrates, nor changes. */
    private void refusedAsDamage(String damage, String reason) throws Exception {
        if (damage != null) try (var raw = raw(db); var sql = raw.createStatement()) { assertEquals(1, sql.executeUpdate(damage)); }
        String before = contents(db);
        for (var attempt : List.<org.junit.jupiter.api.function.Executable>of(() -> SqliteRoundStore.probe(db),
                () -> new SqliteRoundStore(db, "test", "test").close(), () -> SqliteRoundStore.resetLive(db))) {
            var refused = assertThrows(SQLException.class, attempt);
            assertFalse(refused instanceof UnmigratableRecordsException, "Damage is not an old format");
            assertTrue(chain(refused).contains(reason), chain(refused));
        }
        assertEquals(10, userVersion(db));
        assertEquals(before, contents(db), "Refused, the file holds what it held");
    }

    private static String chain(Throwable failure) {
        var text = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) text.append(cause.getMessage()).append(" <- ");
        return text.toString();
    }

    /** Every row of every table, as text: equal contents mean nothing was written. */
    private static String contents(Path database) throws SQLException {
        var out = new StringBuilder();
        try (var raw = raw(database); var sql = raw.createStatement()) {
            var tables = new ArrayList<String>();
            try (var rows = sql.executeQuery("SELECT name, sql FROM sqlite_master ORDER BY type, name")) {
                while (rows.next()) { out.append(rows.getString(2)).append('\n'); tables.add(rows.getString(1)); }
            }
            for (String table : tables) {
                try (var rows = sql.executeQuery("SELECT * FROM \"" + table + "\" ORDER BY 1")) {
                    int columns = rows.getMetaData().getColumnCount();
                    while (rows.next()) {
                        for (int column = 1; column <= columns; column++) {
                            Object value = rows.getObject(column);
                            out.append(value instanceof byte[] bytes ? java.util.HexFormat.of().formatHex(bytes) : String.valueOf(value)).append('|');
                        }
                        out.append('\n');
                    }
                } catch (SQLException index) { /* an index or trigger: its definition is enough */ }
            }
        }
        return out.toString();
    }

    // ---- Live reset -------------------------------------------------------------------------------------------------

    @Test void aLiveResetDropsTheRoundInPlayAndKeepsEveryRecord() throws Exception {
        new SqliteRoundStore(db, "test", "test").close();
        var before = TableCounts.of(db);
        var residue = new TreeMap<String, Integer>();
        try (var raw = raw(db); var sql = raw.createStatement()) {
            for (String table : UNSETTLED_RESIDUE) {
                try (var rows = sql.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE round_id='" + round(10) + "'")) {
                    rows.next(); residue.put(table, rows.getInt(1));
                }
            }
        }
        assertTrue(residue.get("participant_records") > 0 && residue.get("progress_events") > 0, "The running round left records");

        SqliteRoundStore.resetLive(db);
        var after = TableCounts.of(db);
        for (String table : LIVE_TABLES) assertEquals(0, after.get(table), table);
        for (var table : after.keySet()) {
            if (LIVE_TABLES.contains(table) || table.equals("sqlite_sequence")) continue;
            assertEquals(before.get(table) - residue.getOrDefault(table, 0), after.get(table), table);
        }
        try (var raw = raw(db); var sql = raw.createStatement()) {
            for (String table : UNSETTLED_RESIDUE) {
                try (var rows = sql.executeQuery("SELECT COUNT(*) FROM " + table + " WHERE round_id NOT IN (SELECT round_id FROM history_rounds)")) {
                    rows.next(); assertEquals(0, rows.getInt(1), table);
                }
            }
        }
        assertEquals(new StoreProbe(StoreProbe.Records.CURRENT, SqliteRoundStore.RECORDS_VERSION, true), SqliteRoundStore.probe(db));
        assertTrue(SqliteRoundStore.inspectLatest(db).isEmpty());

        try (var store = new SqliteRoundStore(db, "test", "test")) {
            store.checkIntegrity();
            assertEquals(expected(), FixtureDump.of(store, PLAYERS, LAST_SEQUENCE), "Every record reads and verifies without the live tables");
            assertTrue(store.latest().isEmpty());
            // Verification needs only the original's first-dragon evidence.
            var one = store.roundHistory(round(1)).orElseThrow();
            var verify = new HistoryRevision(UUID.randomUUID(), round(1), one.edition(), one.result(), one.challengeNanos(), false,
                    HistoryRevision.Action.VERIFY);
            assertEquals(CommitResult.APPLIED, store.reviseHistory(verify, audit(verify.operationId(), round(1), "HISTORY_VERIFY")));
            assertEquals(2, store.roundHistory(round(1)).orElseThrow().edition());
            var two = store.roundHistory(round(2)).orElseThrow();
            var refused = new HistoryRevision(UUID.randomUUID(), round(2), two.edition(), new RoundResult(RoundResult.Kind.COMPLETED, A, "x"),
                    1, false, HistoryRevision.Action.VERIFY);
            assertThrows(IllegalArgumentException.class, () -> store.reviseHistory(refused, audit(refused.operationId(), round(2), "HISTORY_VERIFY")));

            // The next round continues the count: after round 9, the last settled; the dropped round 10 never counted.
            assertEquals(10, store.nextRoundSequence());
            assertThrows(IllegalArgumentException.class, () -> store.startSeason(11, seasonAudit()), "Only the next round may open a season");
            var third = seasonAudit();
            assertEquals(CommitResult.APPLIED, store.startSeason(10, third));
            assertEquals(new Season(3, 10, third.occurredAtEpochMillis()), store.currentSeason());
            assertEquals(10, store.nextRoundSequence());
            assertThrows(IllegalArgumentException.class, () -> store.startSeason(10, seasonAudit()), "Not after the current season's first");

            // A round opened after the reset settles into the records like any other.
            UUID next = UUID.randomUUID();
            var opened = new RoundSnapshot(next, store.nextRoundSequence(), 5, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                    100, 0, Map.of(), false, false, null);
            assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(next, -1, 0, RoundSnapshotCodec.encode(opened), UUID.randomUUID(), "ROUND_CREATED")));
            assertEquals(11, store.nextRoundSequence());
            var failed = new RoundSnapshot(next, 10, 5, 1, RulesConfig.defaults(), RoundPhase.SETTLING, PauseReason.SETTLED, 200, 0, Map.of(),
                    false, false, new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD"));
            assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(next, 0, 1, RoundSnapshotCodec.encode(failed), UUID.randomUUID(), "FINISH")));
            assertEquals(List.of(next), store.history(3, 10, 0).stream().map(h -> h.roundId()).toList());
        }
    }

    @Test void aLiveResetOfASchema10DatabaseMigratesItFirst() throws Exception {
        SqliteRoundStore.resetLive(db);
        assertEquals(SqliteRoundStore.RECORDS_VERSION, userVersion(db));
        try (var store = new SqliteRoundStore(db, "test", "test")) {
            assertTrue(store.latest().isEmpty());
            assertEquals(expected(), FixtureDump.of(store, PLAYERS, LAST_SEQUENCE));
        }
    }

    /** An administrator snapshot's audit outlives its owning event: retrying it after a reset is still a duplicate. */
    @Test void anAuditedAdministratorSnapshotRetriedAfterALiveResetIsADuplicate() throws Exception {
        Path fresh = directory.toRealPath().resolve("admin.sqlite");
        UUID round = UUID.randomUUID(), operation = UUID.randomUUID();
        var created = new RoundSnapshot(round, 1, 5, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 100, 0, Map.of(),
                false, false, null);
        var checkpoint = new RoundSnapshot(round, 1, 5, 1, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 200, 0, Map.of(),
                false, false, null);
        var write = new SnapshotWrite(round, 0, 1, RoundSnapshotCodec.encode(checkpoint), operation, "ADMIN_CHECKPOINT");
        var audit = audit(operation, round, "CHECKPOINT");
        try (var store = new SqliteRoundStore(fresh, "test", "test")) {
            store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(created), UUID.randomUUID(), "ROUND_CREATED"));
            assertEquals(CommitResult.APPLIED, store.commitAdmin(write, audit));
        }
        SqliteRoundStore.resetLive(fresh);
        try (var store = new SqliteRoundStore(fresh, "test", "test")) {
            assertEquals(CommitResult.DUPLICATE, store.commitAdmin(write, audit));
            assertEquals(List.of(audit), store.audits(round, 10, 0));
            assertEquals(1, store.nextRoundSequence(), "Nothing settled and no season started");
        }
    }

    // ---- Probe ------------------------------------------------------------------------------------------------------

    @Test void theProbeTellsCurrentMigratableNewerObsoleteAndIncompatibleLiveDataApart() throws Exception {
        assertEquals(new StoreProbe(StoreProbe.Records.MIGRATABLE, 10, true), SqliteRoundStore.probe(db));
        assertEquals(10, userVersion(db), "Probing never migrates");

        Path current = fresh();
        try (var store = new SqliteRoundStore(current, "test", "test")) {
            store.commit(new SnapshotWrite(round(1), -1, 0, TestPayloads.snapshot(round(1), 0, 10), UUID.randomUUID(), "ROUND_CREATED"));
        }
        var opens = SqliteRoundStore.probe(current);
        assertEquals(new StoreProbe(StoreProbe.Records.CURRENT, SqliteRoundStore.RECORDS_VERSION, true), opens);
        assertTrue(opens.opens()); assertFalse(opens.needsLiveReset()); assertFalse(opens.discardsRecords());

        Path newer = copy(current, "newer.sqlite");
        setUserVersion(newer, SqliteRoundStore.RECORDS_VERSION + 1);
        var future = SqliteRoundStore.probe(newer);
        assertEquals(new StoreProbe(StoreProbe.Records.NEWER, SqliteRoundStore.RECORDS_VERSION + 1, false), future);
        assertTrue(future.discardsRecords());
        assertThrows(IncompatibleStoreException.class, () -> SqliteRoundStore.resetLive(newer));

        Path obsolete = directory.toRealPath().resolve("obsolete.sqlite");
        try (var raw = raw(obsolete); var sql = raw.createStatement()) { sql.execute("CREATE TABLE old_data(v)"); sql.execute("PRAGMA user_version=9"); }
        assertEquals(new StoreProbe(StoreProbe.Records.OBSOLETE, 9, false), SqliteRoundStore.probe(obsolete));

        // Live tables of another live version.
        Path otherLive = copy(current, "other-live.sqlite");
        try (var raw = raw(otherLive); var sql = raw.createStatement()) { sql.execute("UPDATE live_schema SET version=2"); }
        var reset = SqliteRoundStore.probe(otherLive);
        assertEquals(new StoreProbe(StoreProbe.Records.CURRENT, SqliteRoundStore.RECORDS_VERSION, false), reset);
        assertTrue(reset.needsLiveReset()); assertFalse(reset.opens());
        var refused = assertThrows(IncompatibleLiveDataException.class, () -> new SqliteRoundStore(otherLive, "test", "test"));
        assertEquals(2, refused.storedVersion()); assertEquals(SqliteRoundStore.LIVE_VERSION, refused.supportedVersion());
        assertThrows(IncompatibleLiveDataException.class, () -> SqliteRoundStore.inspectLatest(otherLive));
        SqliteRoundStore.resetLive(otherLive);
        assertEquals(new StoreProbe(StoreProbe.Records.CURRENT, SqliteRoundStore.RECORDS_VERSION, true), SqliteRoundStore.probe(otherLive));

        // A latest snapshot in a format this build no longer reads.
        Path oldSnapshot = copy(current, "old-snapshot.sqlite");
        try (var raw = raw(oldSnapshot); var sql = raw.createStatement()) {
            byte[] payload;
            try (var rows = sql.executeQuery("SELECT payload FROM round_snapshots")) { rows.next(); payload = rows.getBytes(1); }
            byte[] old = TestPayloads.futureSnapshot(payload);
            try (var snapshot = raw.prepareStatement("UPDATE round_snapshots SET payload=?");
                 var event = raw.prepareStatement("UPDATE store_events SET payload_digest=?")) {
                snapshot.setBytes(1, old); snapshot.executeUpdate();
                event.setBytes(1, WriteDigest.payload(old)); event.executeUpdate();
            }
        }
        assertEquals(new StoreProbe(StoreProbe.Records.CURRENT, SqliteRoundStore.RECORDS_VERSION, false), SqliteRoundStore.probe(oldSnapshot));
        SqliteRoundStore.resetLive(oldSnapshot);
        assertEquals(new StoreProbe(StoreProbe.Records.CURRENT, SqliteRoundStore.RECORDS_VERSION, true), SqliteRoundStore.probe(oldSnapshot));

        Path blank = directory.toRealPath().resolve("blank.sqlite");
        try (var raw = raw(blank); var sql = raw.createStatement()) { sql.execute("CREATE TABLE t(v)"); }
        assertEquals(new StoreProbe(StoreProbe.Records.CURRENT, 0, true), SqliteRoundStore.probe(blank));
        Path noise = directory.toRealPath().resolve("noise.sqlite");
        Files.write(noise, "not a database at all, long enough to fill a header ............................................".getBytes(StandardCharsets.UTF_8));
        assertThrows(SQLException.class, () -> SqliteRoundStore.probe(noise), "Damage is never a version");
        assertThrows(IOException.class, () -> SqliteRoundStore.probe(directory.resolve("missing.sqlite")));
    }

    // ---- Helpers ----------------------------------------------------------------------------------------------------

    private Path fresh() throws Exception {
        Path fresh = directory.toRealPath().resolve("fresh-" + UUID.randomUUID() + ".sqlite");
        new SqliteRoundStore(fresh, "test", "test").close();
        return fresh;
    }

    private Path copy(Path source, String name) throws Exception {
        Path target = directory.toRealPath().resolve(name);
        try (var store = new SqliteRoundStore(source, "test", "test")) { store.exportCheckpoint(target); }
        return target;
    }

    private static AdminAudit audit(UUID operation, UUID round, String action) {
        return new AdminAudit(operation, round, "owner", action, "人工核对", "before", "after", 2_000);
    }

    private static AdminAudit seasonAudit() {
        return new AdminAudit(UUID.randomUUID(), null, "owner", "NEW_SEASON", "新赛季开始", "第 2 赛季", "第 3 赛季", 9_000);
    }

    private static Connection raw(Path database) throws SQLException { return DriverManager.getConnection("jdbc:sqlite:" + database); }

    private static int userVersion(Path database) throws SQLException {
        try (var raw = raw(database); var sql = raw.createStatement(); var rows = sql.executeQuery("PRAGMA user_version")) {
            rows.next(); return rows.getInt(1);
        }
    }

    private static void setUserVersion(Path database, int version) throws SQLException {
        try (var raw = raw(database); var sql = raw.createStatement()) { sql.execute("PRAGMA user_version=" + version); }
    }

    /** The AUTOINCREMENT counters of the record tables a migration rebuilds. */
    private static Map<String, Long> sequences(Path database) throws SQLException {
        var result = new TreeMap<String, Long>();
        try (var raw = raw(database); var sql = raw.createStatement();
             var rows = sql.executeQuery("SELECT name,seq FROM sqlite_sequence WHERE name IN ('progress_events','admin_audits')")) {
            while (rows.next()) result.put(rows.getString(1), rows.getLong(2));
        }
        assertEquals(2, result.size());
        return result;
    }

    /** Every table's columns, foreign keys and indexes, and every trigger, as SQLite reports them. */
    private static String schema(Path database) throws SQLException {
        var out = new StringBuilder();
        try (var raw = raw(database); var sql = raw.createStatement()) {
            var tables = new ArrayList<String>();
            try (var rows = sql.executeQuery("SELECT type,name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' ORDER BY type,name")) {
                while (rows.next()) {
                    out.append(rows.getString(1)).append(' ').append(rows.getString(2)).append('\n');
                    if (rows.getString(1).equals("table")) tables.add(rows.getString(2));
                }
            }
            for (String table : tables) {
                for (String pragma : List.of("table_info", "foreign_key_list", "index_list")) {
                    try (var rows = sql.executeQuery("PRAGMA " + pragma + "(" + table + ")")) {
                        var lines = new ArrayList<String>();
                        int columns = rows.getMetaData().getColumnCount();
                        while (rows.next()) {
                            var line = new StringBuilder(table + " " + pragma + ":");
                            for (int column = 1; column <= columns; column++) {
                                // index_list's first column is its position, which follows creation order.
                                if (pragma.equals("index_list") && column == 1) continue;
                                line.append(' ').append(rows.getString(column));
                            }
                            lines.add(line.toString());
                        }
                        lines.sort(null);
                        for (String line : lines) out.append(line).append('\n');
                    }
                }
            }
            try (var rows = sql.executeQuery("SELECT name,sql FROM sqlite_master WHERE type='index' AND sql IS NOT NULL ORDER BY name")) {
                while (rows.next()) out.append(rows.getString(1)).append(": ").append(rows.getString(2)).append('\n');
            }
        }
        return out.toString();
    }
}
