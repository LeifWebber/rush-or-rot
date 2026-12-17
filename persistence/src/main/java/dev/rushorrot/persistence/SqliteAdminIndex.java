package dev.rushorrot.persistence;

import dev.rushorrot.core.record.AdminAudit;
import dev.rushorrot.core.record.HistoryRevision;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.round.RoundResult;

import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Administrator ledger and history projections. The caller owns the surrounding transaction. */
final class SqliteAdminIndex {
    private final Connection connection;
    SqliteAdminIndex(Connection connection) { this.connection = connection; }

    /*
     * The records' tables that a records migration rebuilds, each with {@code %s} for its name: schema 10 had audits
     * reference the live round snapshots and originals without their first-dragon evidence flag.
     */
    static final String ADMIN_AUDITS = """
        CREATE TABLE %s (
          sequence INTEGER PRIMARY KEY AUTOINCREMENT, operation_id TEXT NOT NULL UNIQUE,
          round_id TEXT, actor TEXT NOT NULL, action TEXT NOT NULL,
          reason TEXT NOT NULL, before_value TEXT NOT NULL, after_value TEXT NOT NULL,
          occurred_at_epoch_millis INTEGER NOT NULL CHECK(occurred_at_epoch_millis>=0),
          audit_digest BLOB NOT NULL CHECK(length(audit_digest)=32),
          write_digest BLOB NOT NULL CHECK(length(write_digest)=32))
        """;
    static final List<String> ADMIN_AUDITS_INDEXES = List.of("CREATE INDEX admin_audits_by_round ON admin_audits(round_id,sequence)");
    static final String HISTORY_ORIGINALS = """
        CREATE TABLE %s (
          round_id TEXT PRIMARY KEY REFERENCES history_rounds(round_id), payload BLOB NOT NULL,
          trusted_winner INTEGER NOT NULL CHECK(trusted_winner IN (0,1)),
          payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32),
          first_dragon_evidence INTEGER NOT NULL CHECK(first_dragon_evidence IN (0,1)))
        """;

    /**
     * The administrator ledger, each history's immutable original (written with the history as its round settles) and
     * the audited revisions. Created once with the schema, after the history table, inside the caller's transaction.
     */
    void createTables() throws SQLException {
        try (var sql = connection.createStatement()) {
            sql.execute(ADMIN_AUDITS.formatted("admin_audits"));
            for (String index : ADMIN_AUDITS_INDEXES) sql.execute(index);
            sql.execute(HISTORY_ORIGINALS.formatted("history_originals"));
            sql.execute("""
                CREATE TABLE history_revisions (
                  operation_id TEXT PRIMARY KEY REFERENCES admin_audits(operation_id),
                  round_id TEXT NOT NULL REFERENCES history_originals(round_id), edition INTEGER NOT NULL CHECK(edition BETWEEN 2 AND 1001),
                  payload BLOB NOT NULL, write_digest BLOB NOT NULL CHECK(length(write_digest)=32),
                  before_digest BLOB NOT NULL CHECK(length(before_digest)=32),
                  after_digest BLOB NOT NULL CHECK(length(after_digest)=32),
                  UNIQUE(round_id,edition))
                """);
        }
    }

    /**
     * Keeps the history a round has just settled with as its immutable original, in the settling transaction. Whether
     * the round settled through first-dragon evidence is kept with it, so verifying the records never reads the live
     * round tables, which a live reset may have emptied.
     */
    void captureOriginal(SqliteRecordIndex.SettledOriginal original) throws SQLException {
        try (var statement = connection.prepareStatement("""
            INSERT INTO history_originals(round_id,payload,trusted_winner,payload_digest,first_dragon_evidence) VALUES (?,?,?,?,?)
            """)) {
            statement.setString(1, original.roundId().toString()); statement.setBytes(2, original.payload());
            statement.setBoolean(3, original.trusted());
            statement.setBytes(4, RecordEncoding.originalDigest(original.payload(), original.trusted(), original.firstDragonEvidence()));
            statement.setBoolean(5, original.firstDragonEvidence()); statement.executeUpdate();
        }
    }

    boolean duplicate(AdminAudit audit, byte[] ownerDigest) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT * FROM admin_audits WHERE operation_id=?")) {
            statement.setString(1, audit.operationId().toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) return false;
                AdminAudit stored = audit(rows);
                if (!stored.equals(audit) || !MessageDigest.isEqual(ownerDigest, rows.getBytes("write_digest"))) {
                    throw new EventCollisionException(audit.operationId());
                }
                return true;
            }
        }
    }

    void insert(AdminAudit audit, byte[] ownerDigest) throws SQLException {
        try (var statement = connection.prepareStatement("""
            INSERT INTO admin_audits(operation_id,round_id,actor,action,reason,before_value,after_value,
            occurred_at_epoch_millis,audit_digest,write_digest) VALUES (?,?,?,?,?,?,?,?,?,?)
            """)) {
            statement.setString(1, audit.operationId().toString());
            statement.setString(2, audit.roundId() == null ? null : audit.roundId().toString());
            statement.setString(3, audit.actor()); statement.setString(4, audit.action()); statement.setString(5, audit.reason());
            statement.setString(6, audit.beforeValue()); statement.setString(7, audit.afterValue());
            statement.setLong(8, audit.occurredAtEpochMillis());
            statement.setBytes(9, WriteDigest.payload(RecordEncoding.audit(audit))); statement.setBytes(10, ownerDigest);
            statement.executeUpdate();
        }
    }

    List<AdminAudit> audits(UUID roundId, int limit, int offset) throws SQLException {
        SqliteRecordIndex.bounds(limit, offset); var result = new ArrayList<AdminAudit>();
        String sql = "SELECT * FROM admin_audits" + (roundId == null ? "" : " WHERE round_id=?") + " ORDER BY sequence DESC LIMIT ? OFFSET ?";
        try (var statement = connection.prepareStatement(sql)) {
            int index = 1;
            if (roundId != null) statement.setString(index++, roundId.toString());
            statement.setInt(index++, limit); statement.setInt(index, offset);
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(audit(rows)); }
        }
        return List.copyOf(result);
    }

    private static AdminAudit audit(ResultSet rows) throws SQLException {
        try {
            String round = rows.getString("round_id");
            var value = new AdminAudit(UUID.fromString(rows.getString("operation_id")), round == null ? null : UUID.fromString(round),
                    rows.getString("actor"), rows.getString("action"), rows.getString("reason"),
                    rows.getString("before_value"), rows.getString("after_value"), rows.getLong("occurred_at_epoch_millis"));
            digest(WriteDigest.payload(RecordEncoding.audit(value)), rows.getBytes("audit_digest"), "Admin audit");
            return value;
        } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid administrator audit", invalid); }
    }

    Original original(UUID roundId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT * FROM history_originals WHERE round_id=?")) {
            statement.setString(1, roundId.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new SQLException("History original is missing");
                byte[] payload = rows.getBytes("payload"); boolean trusted = rows.getBoolean("trusted_winner");
                boolean evidence = rows.getBoolean("first_dragon_evidence");
                digest(RecordEncoding.originalDigest(payload, trusted, evidence), rows.getBytes("payload_digest"), "Original history");
                try {
                    var record = RecordEncoding.roundRecord(payload);
                    if (!record.roundId().equals(roundId)) throw new SQLException("Original history tags mismatch");
                    return new Original(record, trusted, evidence, payload);
                } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid original history", invalid); }
            }
        }
    }

    /** A history projection as its revisions leave it: the round record, the trust in its winner and the two admin flags. */
    record Projection(RoundRecord record, boolean trusted, boolean voided, boolean corrected) {
        /** The projection a history starts from: its original, neither voided nor corrected. */
        static Projection of(Original original) { return new Projection(original.record(), original.trusted(), false, false); }
    }

    /** A void and its undoing keep the projection's bytes as they found them; every other revision re-encodes it. */
    static boolean keepsPayload(HistoryRevision request) {
        return request.action() == HistoryRevision.Action.VOID || request.action() == HistoryRevision.Action.UNVOID;
    }

    /**
     * The projection {@code request} leaves after {@code before}. A void or its undoing keeps the record and the trust
     * as they were, and only flips the flag, so undoing a void lands exactly on the projection it set aside. A voided
     * projection takes no other revision.
     */
    static Projection next(Projection before, HistoryRevision request, Original original) {
        if (keepsPayload(request)) {
            boolean voiding = request.action() == HistoryRevision.Action.VOID;
            var record = before.record();
            if (record.result().kind() != RoundResult.Kind.COMPLETED) throw new IllegalArgumentException("只有通关的轮次可以作废");
            if (voiding && before.voided()) throw new IllegalArgumentException("这一轮的成绩已经作废");
            if (!voiding && !before.voided()) throw new IllegalArgumentException("这一轮的成绩没有作废，无需恢复");
            if (!request.result().equals(record.result()) || request.challengeNanos() != record.challengeNanos()
                    || request.timingUncertain() != record.timingUncertain()) {
                throw new IllegalArgumentException("作废和恢复不能改变结果或用时");
            }
            return new Projection(record, before.trusted(), voiding, before.corrected());
        }
        if (before.voided()) throw new IllegalArgumentException("这一轮的成绩已作废，请先恢复再修订");
        return new Projection(before.record().revised(request.result(), request.challengeNanos(), request.timingUncertain()),
                verifiedTrust(request, original), false, before.corrected() || request.action() == HistoryRevision.Action.CORRECT);
    }

    /**
     * Rebuild the projection from its immutable original and each audited revision. Each stored digest covers the bytes
     * written at the time, and the stored bytes are the authority: nothing here asks the current encoder to reproduce
     * them (issue #177 was a build whose encoder no longer could). So the digests are only checked as an unbroken chain
     * from the original's bytes to the stored projection's, while the content is checked by replaying every revision on
     * decoded records and comparing the result with the decoded stored projection.
     */
    Original verifyProjection(RoundHistory history) throws SQLException {
        Original original = original(history.roundId());
        var projection = Projection.of(original); long edition = 1;
        byte[] chain = RecordEncoding.historyDigest(original.payload(), original.trusted());
        try (var statement = connection.prepareStatement("""
            SELECT revisions.*,audits.actor,audits.action,audits.reason,audits.before_value,audits.after_value,
            audits.occurred_at_epoch_millis,audits.audit_digest,audits.write_digest AS owner_digest,
            audits.round_id AS audit_round_id FROM history_revisions revisions
            LEFT JOIN admin_audits audits USING(operation_id) WHERE revisions.round_id=? ORDER BY edition LIMIT 1001
            """)) {
            statement.setString(1, history.roundId().toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    byte[] requestPayload = rows.getBytes("payload");
                    digest(WriteDigest.payload(requestPayload), rows.getBytes("write_digest"), "History revision");
                    digest(WriteDigest.payload(requestPayload), rows.getBytes("owner_digest"), "Revision audit owner");
                    digest(chain, rows.getBytes("before_digest"), "Revision predecessor");
                    HistoryRevision request;
                    try { request = RecordEncoding.revision(requestPayload); }
                    catch (IllegalArgumentException invalid) { throw new SQLException("Invalid history revision", invalid); }
                    if (request.expectedEdition() != edition || rows.getLong("edition") != edition + 1
                            || !request.roundId().equals(history.roundId())
                            || !request.operationId().toString().equals(rows.getString("operation_id"))
                            || !history.roundId().toString().equals(rows.getString("audit_round_id"))) {
                        throw new SQLException("History revision owner or edition mismatch");
                    }
                    // audit() uses revision's round_id, which was checked against the joined audit above.
                    audit(rows);
                    try { projection = next(projection, request, original); }
                    catch (IllegalArgumentException invalid) { throw new SQLException("Invalid revised projection", invalid); }
                    edition++;
                    chain = rows.getBytes("after_digest");
                }
            }
        }
        var record = projection.record();
        if (history.edition() != edition || history.sequence() != record.sequence() || history.seed() != record.seed()
                || !history.rules().equals(record.rules()) || !history.result().equals(record.result())
                || history.challengeNanos() != record.challengeNanos() || history.timingUncertain() != record.timingUncertain()
                || history.trustedWinner() != projection.trusted() || history.voided() != projection.voided()
                || history.corrected() != projection.corrected()) throw new SQLException("History projection does not match its audited revisions");
        try (var statement = connection.prepareStatement("SELECT payload,payload_digest FROM history_rounds WHERE round_id=?")) {
            statement.setString(1, history.roundId().toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new SQLException("Revised history missing");
                byte[] stored = rows.getBytes("payload"), storedDigest = rows.getBytes("payload_digest");
                // Unrevised, the projection is the original byte for byte; revised, it is what the replay rebuilt.
                if (edition == 1 ? !Arrays.equals(original.payload(), stored) : !replays(stored, record)) {
                    throw new SQLException("Revised history payload mismatch");
                }
                digest(RecordEncoding.historyDigest(stored, projection.trusted(), edition, projection.voided()), storedDigest, "Revised history");
                digest(chain, storedDigest, "Revision chain");
            }
        }
        return original;
    }

    /** Whether {@code stored} decodes to {@code replayed}, whatever bytes it was read from. */
    private static boolean replays(byte[] stored, RoundRecord replayed) throws SQLException {
        try { return RecordEncoding.roundRecord(stored).equals(replayed); }
        catch (IllegalArgumentException invalid) { throw new SQLException("Invalid revised history", invalid); }
    }

    void revise(HistoryRevision request, AdminAudit audit, RoundHistory current, Original original) throws SQLException {
        byte[] previous;
        try (var statement = connection.prepareStatement("SELECT payload FROM history_rounds WHERE round_id=?")) {
            statement.setString(1, request.roundId().toString());
            try (var rows = statement.executeQuery()) { if (!rows.next()) throw new SQLException("History missing"); previous = rows.getBytes(1); }
        }
        var before = new Projection(RecordEncoding.roundRecord(previous), current.trustedWinner(), current.voided(), current.corrected());
        var after = next(before, request, original);
        // A void or its undoing keeps the stored bytes exactly as it found them, and so does their digest below.
        byte[] payload = keepsPayload(request) ? previous : RecordEncoding.roundRecord(after.record()); boolean trusted = after.trusted();
        long edition = current.edition() + 1;
        byte[] requestPayload = RecordEncoding.revision(request), ownerDigest = WriteDigest.payload(requestPayload);
        byte[] afterDigest = RecordEncoding.historyDigest(payload, trusted, edition, after.voided());
        insert(audit, ownerDigest);
        try (var statement = connection.prepareStatement("INSERT INTO history_revisions VALUES (?,?,?,?,?,?,?)")) {
            statement.setString(1, request.operationId().toString()); statement.setString(2, request.roundId().toString());
            statement.setLong(3, edition); statement.setBytes(4, requestPayload); statement.setBytes(5, ownerDigest);
            // The predecessor digest is over the stored bytes, as the one before it wrote them.
            statement.setBytes(6, RecordEncoding.historyDigest(previous, current.trustedWinner(), current.edition(), current.voided()));
            statement.setBytes(7, afterDigest); statement.executeUpdate();
        }
        var record = RecordEncoding.roundRecord(payload);
        // The same indexes a first terminal commit writes: the revised result is the one every board and title reads.
        // A void sets both indexes to nobody; its undoing recomputes them from the untouched payload and trust.
        UUID winner = SqliteRecordIndex.winner(record, trusted, after.voided());
        try (var statement = connection.prepareStatement("""
            UPDATE history_rounds SET challenge_millis=?,eligible=?,trusted_winner=?,winner_id=?,payload=?,payload_digest=?,edition=?,
            voided=?,corrected=? WHERE round_id=? AND edition=?
            """)) {
            statement.setLong(1, record.challengeMillis());
            statement.setBoolean(2, SqliteRecordIndex.eligible(record, trusted, after.voided()));
            statement.setBoolean(3, trusted); statement.setString(4, winner == null ? null : winner.toString());
            statement.setBytes(5, payload); statement.setBytes(6, afterDigest); statement.setLong(7, edition);
            statement.setBoolean(8, after.voided()); statement.setBoolean(9, after.corrected());
            statement.setString(10, request.roundId().toString()); statement.setLong(11, request.expectedEdition());
            if (statement.executeUpdate() != 1) throw new SQLException("History edition changed inside its transaction");
        }
    }

    List<HistoryRevision> revisions(UUID roundId, int limit, int offset) throws SQLException {
        SqliteRecordIndex.bounds(limit, offset); var result = new ArrayList<HistoryRevision>();
        try (var statement = connection.prepareStatement("SELECT * FROM history_revisions WHERE round_id=? ORDER BY edition DESC LIMIT ? OFFSET ?")) {
            statement.setString(1, roundId.toString()); statement.setInt(2, limit); statement.setInt(3, offset);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    byte[] payload = rows.getBytes("payload"); digest(WriteDigest.payload(payload), rows.getBytes("write_digest"), "Revision");
                    var request = RecordEncoding.revision(payload);
                    if (!request.roundId().equals(roundId) || request.expectedEdition() + 1 != rows.getLong("edition")
                            || !request.operationId().toString().equals(rows.getString("operation_id"))) throw new SQLException("Revision tags mismatch");
                    result.add(request);
                }
            }
        }
        return List.copyOf(result);
    }

    /**
     * The trust a revision leaves: an administrator's correction establishes the winner it names (the store has checked
     * them against the round's participants); a verification only confirms the original first-dragon winner. A void and
     * its undoing never come here: they keep the trust they found.
     */
    private static boolean verifiedTrust(HistoryRevision request, Original original) {
        if (request.action() == HistoryRevision.Action.CORRECT) return request.result().winner() != null;
        if (request.action() != HistoryRevision.Action.VERIFY) throw new IllegalArgumentException("Not a correction or verification");
        if (!original.trusted() || original.record().result().winner() == null
                || !Objects.equals(request.result().winner(), original.record().result().winner())) {
            throw new IllegalArgumentException("Verification requires the original trusted first-dragon winner");
        }
        return true;
    }

    private static void digest(byte[] actual, byte[] expected, String subject) throws SQLException {
        if (expected == null || expected.length != 32 || !MessageDigest.isEqual(actual, expected)) throw new SQLException(subject + " digest mismatch");
    }

    /**
     * A history's immutable original: its round record and bytes, the trust in its winner and whether its round settled
     * through first-dragon evidence ({@link SqliteRoundStore#commitTerminal}).
     */
    record Original(RoundRecord record, boolean trusted, boolean firstDragonEvidence, byte[] payload) {}
}
