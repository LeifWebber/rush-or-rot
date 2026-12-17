package dev.rushorrot.persistence;

import dev.rushorrot.core.record.HistoryRevision;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundSnapshotCodec;
import dev.rushorrot.core.round.UnsupportedSnapshotSchemaException;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Records schema 10 to 11, run by the store inside its own write transaction, with foreign keys off (SQLite cannot switch
 * them inside a transaction), before it raises the version. Schema 10 kept every history as a whole round snapshot and had
 * the records reference the live round snapshots; schema 11 keeps a {@link RoundRecord} and references nothing live.
 *
 * <p>Everything is checked before anything is written ({@link #verify}, which a probe runs alone): each original's and
 * history's digests, the whole revision chain and its replay, and each original's first-dragon terminal with every row
 * it rests on, exactly as schema 10 verified them. A history in a snapshot format this build no longer reads is
 * {@link UnmigratableRecordsException}; anything else that does not check out is damage. Either way the caller's
 * transaction rolls back and the file is left as it was.
 */
final class RecordsMigration {
    static final int FROM = 10;

    private RecordsMigration() {}

    /** A schema 10 original as schema 11 keeps it, with the snapshot bytes schema 10 chained its digests from. */
    private record Original10(SqliteAdminIndex.Original converted, byte[] legacyPayload) {}

    private record Rewrite(String sql, Object... values) {}

    /**
     * A round's first-dragon terminal as schema 10 kept it in its live tables: the SETTLING snapshot, once the terminal
     * and every event and evidence row it rests on have checked out; empty when the round has none. Damage throws.
     */
    @FunctionalInterface
    interface Terminals { Optional<byte[]> settling(String round) throws SQLException; }

    /**
     * Every check {@link #migrate} makes before it writes, read without writing: {@link UnmigratableRecordsException}
     * when a history is in a snapshot format this build no longer reads, an {@link SQLException} for anything else.
     */
    static void verify(Connection connection, Terminals terminals) throws SQLException { plan(connection, terminals); }

    /** Converts every record and rebuilds the tables whose shape changed, in the caller's transaction. */
    static void migrate(Connection connection, Terminals terminals) throws SQLException {
        var rewrites = plan(connection, terminals);
        rebuild(connection);
        for (var rewrite : rewrites) {
            try (var statement = connection.prepareStatement(rewrite.sql())) {
                for (int index = 0; index < rewrite.values().length; index++) statement.setObject(index + 1, rewrite.values()[index]);
                if (statement.executeUpdate() != 1) throw new SQLException("Migrated row is missing");
            }
        }
    }

    /** Every record verified as schema 10 verified it, and the rewrites that convert it; writes nothing. */
    private static List<Rewrite> plan(Connection connection, Terminals terminals) throws SQLException {
        var originals = originals(connection, terminals);
        var rewrites = new ArrayList<Rewrite>();
        for (var original : originals.entrySet()) {
            var value = original.getValue().converted();
            rewrites.add(new Rewrite("UPDATE history_originals SET payload=?,payload_digest=? WHERE round_id=?", value.payload(),
                    RecordEncoding.originalDigest(value.payload(), value.trusted(), value.firstDragonEvidence()), original.getKey()));
        }
        int histories = 0;
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
                SELECT round_id,payload,payload_digest,trusted_winner,edition,voided,corrected FROM history_rounds
                """)) {
            while (rows.next()) {
                histories++;
                String round = rows.getString("round_id");
                var original = originals.get(round);
                if (original == null) throw new SQLException("Schema 10 history has no original: " + round);
                rewrites.addAll(history(connection, round, original, rows.getBytes("payload"), rows.getBytes("payload_digest"),
                        rows.getBoolean("trusted_winner"), rows.getLong("edition"), rows.getBoolean("voided"), rows.getBoolean("corrected")));
            }
        }
        if (histories != originals.size()) throw new SQLException("Schema 10 originals do not match their histories");
        return rewrites;
    }

    /**
     * Every original, checked against its schema 10 digest, with whether its round settled through first-dragon evidence:
     * schema 10 told that by the round's terminal, which schema 11 no longer reads, and verified the original against it.
     */
    private static Map<String, Original10> originals(Connection connection, Terminals terminals) throws SQLException {
        var result = new HashMap<String, Original10>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
                SELECT round_id,payload,trusted_winner,payload_digest FROM history_originals
                """)) {
            while (rows.next()) {
                String round = rows.getString("round_id");
                byte[] legacy = rows.getBytes("payload");
                boolean trusted = rows.getBoolean("trusted_winner");
                digest(RecordEncoding.historyDigest(legacy, trusted), rows.getBytes("payload_digest"), "Schema 10 original");
                var record = legacyRecord(legacy, round);
                var terminal = terminals.settling(round);
                boolean evidence = terminal.isPresent();
                // Schema 10's own rule: the original is the terminal's SETTLING snapshot byte for byte, ...
                if (evidence && !Arrays.equals(legacy, terminal.orElseThrow())) {
                    throw new SQLException("Schema 10 original does not match its terminal snapshot: " + round);
                }
                // ... and only first-dragon evidence establishes an original winner, and with it, it always does.
                if (evidence ? trusted != (record.result().winner() != null) : trusted) {
                    throw new SQLException("Schema 10 original does not match its first-dragon evidence: " + round);
                }
                var converted = new SqliteAdminIndex.Original(record, trusted, evidence, RecordEncoding.roundRecord(record));
                result.put(round, new Original10(converted, legacy));
            }
        }
        return result;
    }

    /**
     * One history's rewrites: its projection and every revision's digests over the new bytes. The schema 10 chain is
     * verified link by link as the revisions are replayed onto records, and its end must be the stored projection.
     */
    private static List<Rewrite> history(Connection connection, String round, Original10 original, byte[] legacyStored,
                                         byte[] storedDigest, boolean trusted, long storedEdition, boolean voided, boolean corrected)
            throws SQLException {
        var rewrites = new ArrayList<Rewrite>();
        var source = original.converted();
        var projection = SqliteAdminIndex.Projection.of(source);
        byte[] legacyChain = RecordEncoding.historyDigest(original.legacyPayload(), source.trusted());
        byte[] payload = source.payload();
        long edition = 1;
        try (var statement = connection.prepareStatement("""
                SELECT operation_id,edition,payload,before_digest,after_digest FROM history_revisions WHERE round_id=? ORDER BY edition
                """)) {
            statement.setString(1, round);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    digest(legacyChain, rows.getBytes("before_digest"), "Schema 10 revision predecessor");
                    HistoryRevision request;
                    try { request = RecordEncoding.revision(rows.getBytes("payload")); }
                    catch (IllegalArgumentException invalid) { throw new SQLException("Invalid schema 10 history revision", invalid); }
                    if (request.expectedEdition() != edition || rows.getLong("edition") != edition + 1
                            || !request.roundId().toString().equals(round)
                            || !request.operationId().toString().equals(rows.getString("operation_id"))) {
                        throw new SQLException("Schema 10 revision owner or edition mismatch: " + round);
                    }
                    byte[] before = RecordEncoding.historyDigest(payload, projection.trusted(), edition, projection.voided());
                    try { projection = SqliteAdminIndex.next(projection, request, source); }
                    catch (IllegalArgumentException invalid) { throw new SQLException("Invalid schema 10 revised projection", invalid); }
                    if (!SqliteAdminIndex.keepsPayload(request)) payload = RecordEncoding.roundRecord(projection.record());
                    edition++;
                    byte[] after = RecordEncoding.historyDigest(payload, projection.trusted(), edition, projection.voided());
                    rewrites.add(new Rewrite("UPDATE history_revisions SET before_digest=?,after_digest=? WHERE operation_id=?",
                            before, after, rows.getString("operation_id")));
                    legacyChain = rows.getBytes("after_digest");
                }
            }
        }
        // The stored projection is where the verified chain ends, and what the replay rebuilt.
        if (edition != storedEdition || trusted != projection.trusted() || voided != projection.voided()
                || corrected != projection.corrected()) {
            throw new SQLException("Schema 10 history does not match its audited revisions: " + round);
        }
        try { digest(RecordEncoding.historyDigest(legacyStored, trusted, edition, voided), storedDigest, "Schema 10 history"); }
        catch (IllegalArgumentException invalid) { throw new SQLException("Invalid schema 10 voided history", invalid); }
        digest(legacyChain, storedDigest, "Schema 10 revision chain");
        if (edition == 1 ? !Arrays.equals(original.legacyPayload(), legacyStored) : !legacyRecord(legacyStored, round).equals(projection.record())) {
            throw new SQLException("Schema 10 history payload does not match its replay: " + round);
        }
        rewrites.add(new Rewrite("UPDATE history_rounds SET payload=?,payload_digest=? WHERE round_id=?", payload,
                RecordEncoding.historyDigest(payload, projection.trusted(), edition, projection.voided()), round));
        return rewrites;
    }

    /** The record of a schema 10 history snapshot, read by this build's snapshot codec. */
    private static RoundRecord legacyRecord(byte[] payload, String round) throws SQLException {
        RoundSnapshot snapshot;
        try { snapshot = RoundSnapshotCodec.decode(payload); }
        catch (UnsupportedSnapshotSchemaException old) {
            throw new UnmigratableRecordsException(FROM, "轮次 " + round + " 的历史快照为第 " + old.stored() + " 版格式，当前版本只能读第 "
                    + old.supported() + " 版", old);
        } catch (IllegalArgumentException invalid) { throw new SQLException("Schema 10 history snapshot cannot be decoded: " + round, invalid); }
        if (!snapshot.roundId().toString().equals(round) || snapshot.result() == null) {
            throw new SQLException("Schema 10 history snapshot does not match its round: " + round);
        }
        return RoundRecord.of(snapshot);
    }

    /**
     * SQLite's own procedure for changing a table's shape (https://sqlite.org/lang_altertable.html#otheralter): create the
     * new table under another name, copy, drop the old one, rename the new one, recreate its indexes. Dropping a table also
     * drops schema 10's {@code capture_history_original} trigger, which schema 11 replaces by writing the original itself.
     * The caller's foreign keys are off and it runs {@code foreign_key_check} before committing.
     */
    private static void rebuild(Connection connection) throws SQLException {
        rebuild(connection, "history_rounds", SqliteRecordIndex.HISTORY_ROUNDS, null, SqliteRecordIndex.HISTORY_ROUNDS_INDEXES);
        rebuild(connection, "participant_records", SqliteRecordIndex.PARTICIPANT_RECORDS, null, SqliteRecordIndex.PARTICIPANT_RECORDS_INDEXES);
        rebuild(connection, "progress_events", SqliteRecordIndex.PROGRESS_EVENTS, null, List.of());
        rebuild(connection, "admin_audits", SqliteAdminIndex.ADMIN_AUDITS, null, SqliteAdminIndex.ADMIN_AUDITS_INDEXES);
        // Payload and digest are rewritten once the tables are in place; the flag is the one the conversion checked.
        rebuild(connection, "history_originals", SqliteAdminIndex.HISTORY_ORIGINALS, """
                SELECT round_id,payload,trusted_winner,payload_digest,
                    EXISTS(SELECT 1 FROM round_terminals terminal WHERE terminal.round_id=history_originals.round_id)
                FROM history_originals
                """, List.of());
    }

    private static void rebuild(Connection connection, String table, String definition, String select, List<String> indexes)
            throws SQLException {
        String rebuilt = "new_" + table;
        try (var sql = connection.createStatement()) {
            Long sequence = null;
            try (var rows = sql.executeQuery("SELECT seq FROM sqlite_sequence WHERE name='" + table + "'")) {
                if (rows.next()) sequence = rows.getLong(1);
            }
            sql.execute(definition.formatted(rebuilt));
            var columns = new ArrayList<String>();
            try (var rows = sql.executeQuery("PRAGMA table_info(" + rebuilt + ")")) { while (rows.next()) columns.add(rows.getString("name")); }
            String names = String.join(",", columns);
            sql.execute("INSERT INTO " + rebuilt + "(" + names + ") " + (select != null ? select : "SELECT " + names + " FROM " + table));
            sql.execute("DROP TABLE " + table);
            sql.execute("ALTER TABLE " + rebuilt + " RENAME TO " + table);
            for (String index : indexes) sql.execute(index);
            // AUTOINCREMENT never reuses a number the old table handed out.
            if (sequence != null) sql.execute("UPDATE sqlite_sequence SET seq=MAX(seq," + sequence + ") WHERE name='" + table + "'");
        }
    }

    private static void digest(byte[] actual, byte[] expected, String subject) throws SQLException {
        if (expected == null || expected.length != 32 || !MessageDigest.isEqual(actual, expected)) throw new SQLException(subject + " digest mismatch");
    }
}
