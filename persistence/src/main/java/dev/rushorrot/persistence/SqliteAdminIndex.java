package dev.rushorrot.persistence;

import dev.rushorrot.core.record.AdminAudit;
import dev.rushorrot.core.record.HistoryRevision;
import dev.rushorrot.core.record.RoundHistory;
import dev.rushorrot.core.round.RoundResult;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundSnapshotCodec;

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
    private static final System.Logger LOGGER = System.getLogger("dev.rushorrot.persistence");
    private final Connection connection;
    SqliteAdminIndex(Connection connection) { this.connection = connection; }

    void migrate() throws SQLException {
        boolean editionPresent = false;
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA table_info(history_rounds)")) {
            while (rows.next()) if ("edition".equals(rows.getString("name"))) editionPresent = true;
        }
        try (var sql = connection.createStatement()) {
            if (!editionPresent) sql.execute("ALTER TABLE history_rounds ADD COLUMN edition INTEGER NOT NULL DEFAULT 1 CHECK(edition BETWEEN 1 AND 1001)");
            sql.execute("""
                CREATE TABLE IF NOT EXISTS admin_audits (
                  sequence INTEGER PRIMARY KEY AUTOINCREMENT, operation_id TEXT NOT NULL UNIQUE,
                  round_id TEXT REFERENCES round_snapshots(round_id), actor TEXT NOT NULL, action TEXT NOT NULL,
                  reason TEXT NOT NULL, before_value TEXT NOT NULL, after_value TEXT NOT NULL,
                  occurred_at_epoch_millis INTEGER NOT NULL CHECK(occurred_at_epoch_millis>=0),
                  audit_digest BLOB NOT NULL CHECK(length(audit_digest)=32),
                  write_digest BLOB NOT NULL CHECK(length(write_digest)=32))
                """);
            sql.execute("CREATE INDEX IF NOT EXISTS admin_audits_by_round ON admin_audits(round_id,sequence)");
            sql.execute("""
                CREATE TABLE IF NOT EXISTS history_originals (
                  round_id TEXT PRIMARY KEY REFERENCES history_rounds(round_id), payload BLOB NOT NULL,
                  trusted_winner INTEGER NOT NULL CHECK(trusted_winner IN (0,1)),
                  payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32))
                """);
            sql.execute("""
                INSERT OR IGNORE INTO history_originals SELECT round_id,payload,trusted_winner,payload_digest FROM history_rounds
                """);
            sql.execute("""
                CREATE TRIGGER IF NOT EXISTS capture_history_original AFTER INSERT ON history_rounds
                BEGIN INSERT INTO history_originals VALUES (NEW.round_id,NEW.payload,NEW.trusted_winner,NEW.payload_digest); END
                """);
            sql.execute("""
                CREATE TABLE IF NOT EXISTS history_revisions (
                  operation_id TEXT PRIMARY KEY REFERENCES admin_audits(operation_id),
                  round_id TEXT NOT NULL REFERENCES history_originals(round_id), edition INTEGER NOT NULL CHECK(edition BETWEEN 2 AND 1001),
                  payload BLOB NOT NULL, write_digest BLOB NOT NULL CHECK(length(write_digest)=32),
                  before_digest BLOB NOT NULL CHECK(length(before_digest)=32),
                  after_digest BLOB NOT NULL CHECK(length(after_digest)=32),
                  UNIQUE(round_id,edition))
                """);
            sql.execute("PRAGMA user_version=5");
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
                digest(RecordEncoding.historyDigest(payload, trusted), rows.getBytes("payload_digest"), "Original history");
                try {
                    var snapshot = RoundSnapshotCodec.decode(payload);
                    if (!snapshot.roundId().equals(roundId) || snapshot.result() == null) throw new SQLException("Original history tags mismatch");
                    return new Original(snapshot, trusted, payload);
                } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid original history", invalid); }
            }
        }
    }

    /**
     * Schema 9: a voided flag beside each history, set and cleared only by audited revisions, and a corrected flag that
     * records whether any revision of the round was a correction. Safe to repeat over its own result.
     */
    void migrateVoids() throws SQLException {
        var columns = new java.util.HashSet<String>();
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA table_info(history_rounds)")) {
            while (rows.next()) columns.add(rows.getString("name"));
        }
        try (var sql = connection.createStatement()) {
            if (!columns.contains("voided")) sql.execute("ALTER TABLE history_rounds ADD COLUMN voided INTEGER NOT NULL DEFAULT 0 CHECK(voided IN (0,1))");
            if (!columns.contains("corrected")) sql.execute("ALTER TABLE history_rounds ADD COLUMN corrected INTEGER NOT NULL DEFAULT 0 CHECK(corrected IN (0,1))");
        }
        var corrected = new java.util.TreeSet<String>();
        try (var sql = connection.createStatement(); var rows = sql.executeQuery("SELECT round_id,payload,write_digest FROM history_revisions")) {
            while (rows.next()) {
                byte[] payload = rows.getBytes("payload");
                digest(WriteDigest.payload(payload), rows.getBytes("write_digest"), "History revision");
                HistoryRevision request;
                try { request = RecordEncoding.revision(payload); }
                catch (IllegalArgumentException invalid) { throw new SQLException("Invalid history revision", invalid); }
                if (request.action() == HistoryRevision.Action.CORRECT) corrected.add(rows.getString("round_id"));
            }
        }
        for (String round : corrected) {
            try (var statement = connection.prepareStatement("UPDATE history_rounds SET corrected=1 WHERE round_id=?")) {
                statement.setString(1, round); statement.executeUpdate();
            }
        }
    }

    /** A history projection as its revisions leave it: the snapshot, the trust in its winner and the two admin flags. */
    private record Projection(RoundSnapshot snapshot, boolean trusted, boolean voided, boolean corrected) {}

    /** A void and its undoing keep the projection's bytes as they found them; every other revision re-encodes it. */
    private static boolean keepsPayload(HistoryRevision request) {
        return request.action() == HistoryRevision.Action.VOID || request.action() == HistoryRevision.Action.UNVOID;
    }

    /**
     * The projection {@code request} leaves after {@code before}. A void or its undoing keeps the snapshot and the trust
     * as they were, and only flips the flag, so undoing a void lands exactly on the projection it set aside. A voided
     * projection takes no other revision.
     */
    private static Projection next(Projection before, HistoryRevision request, Original original) {
        if (keepsPayload(request)) {
            boolean voiding = request.action() == HistoryRevision.Action.VOID;
            var snapshot = before.snapshot();
            if (snapshot.result().kind() != RoundResult.Kind.COMPLETED) throw new IllegalArgumentException("只有通关的轮次可以作废");
            if (voiding && before.voided()) throw new IllegalArgumentException("这一轮的成绩已经作废");
            if (!voiding && !before.voided()) throw new IllegalArgumentException("这一轮的成绩没有作废，无需恢复");
            if (!request.result().equals(snapshot.result()) || request.challengeNanos() != snapshot.challengeNanos()
                    || request.timingUncertain() != snapshot.timingUncertain()) {
                throw new IllegalArgumentException("作废和恢复不能改变结果或用时");
            }
            return new Projection(snapshot, before.trusted(), voiding, before.corrected());
        }
        if (before.voided()) throw new IllegalArgumentException("这一轮的成绩已作废，请先恢复再修订");
        return new Projection(projectionSnapshot(before.snapshot(), request), verifiedTrust(request, original),
                false, before.corrected() || request.action() == HistoryRevision.Action.CORRECT);
    }

    /**
     * Rebuild the projection from its immutable original and each audited revision. Each stored digest covers the bytes
     * written at the time, in the snapshot codec schema of that build, which the current encoder cannot reproduce once
     * the schema moves on. So the digests are only checked as an unbroken chain from the original's bytes to the stored
     * projection's, while the content is checked by replaying every revision on decoded snapshots and comparing the result
     * with the decoded stored projection.
     */
    Original verifyProjection(RoundHistory history) throws SQLException {
        Original original = original(history.roundId());
        var projection = new Projection(original.snapshot(), original.trusted(), false, false); long edition = 1;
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
        var snapshot = projection.snapshot();
        if (history.edition() != edition || history.sequence() != snapshot.sequence() || history.seed() != snapshot.seed()
                || !history.rules().equals(snapshot.rules()) || !history.result().equals(snapshot.result())
                || history.challengeNanos() != snapshot.challengeNanos() || history.timingUncertain() != snapshot.timingUncertain()
                || history.trustedWinner() != projection.trusted() || history.voided() != projection.voided()
                || history.corrected() != projection.corrected()) throw new SQLException("History projection does not match its audited revisions");
        try (var statement = connection.prepareStatement("SELECT payload,payload_digest FROM history_rounds WHERE round_id=?")) {
            statement.setString(1, history.roundId().toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new SQLException("Revised history missing");
                byte[] stored = rows.getBytes("payload"), storedDigest = rows.getBytes("payload_digest");
                // Unrevised, the projection is the original byte for byte; revised, it is what the replay rebuilt.
                if (edition == 1 ? !Arrays.equals(original.payload(), stored) : !replays(stored, snapshot)) {
                    throw new SQLException("Revised history payload mismatch");
                }
                digest(RecordEncoding.historyDigest(stored, projection.trusted(), edition, projection.voided()), storedDigest, "Revised history");
                digest(chain, storedDigest, "Revision chain");
            }
        }
        return original;
    }

    /**
     * Whether {@code stored} decodes to {@code replayed}. Snapshots are records of records, immutable collections and
     * values with no array component, so their equality is the snapshot's value whatever schema wrote its bytes.
     */
    private static boolean replays(byte[] stored, RoundSnapshot replayed) throws SQLException {
        try { return RoundSnapshotCodec.decode(stored).equals(replayed); }
        catch (IllegalArgumentException invalid) { throw new SQLException("Invalid revised history", invalid); }
    }

    /**
     * Schema 6 trusts an owner's correction that names a winner; schema 5 replayed every correction as untrusted. A
     * chain without such a correction replays identically and is left untouched. A chain with one is replayed under the
     * new rule, keeping the winner and the timing doubt the owner recorded, and every digest along it is rewritten.
     * Schema 5 never checked a corrected winner against the round's participants: such a correction now names nobody.
     * Audits, revisions and book claims all stay.
     */
    void migrateCorrections() throws SQLException {
        var rounds = new ArrayList<UUID>();
        try (var sql = connection.createStatement();
             var rows = sql.executeQuery("SELECT DISTINCT round_id FROM history_revisions ORDER BY round_id")) {
            while (rows.next()) rounds.add(UUID.fromString(rows.getString(1)));
        }
        for (UUID round : rounds) migrateCorrections(round);
    }

    private record StoredRevision(String operationId, long edition, HistoryRevision request) {}

    private void migrateCorrections(UUID round) throws SQLException {
        var chain = new ArrayList<StoredRevision>();
        try (var statement = connection.prepareStatement("SELECT * FROM history_revisions WHERE round_id=? ORDER BY edition")) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    byte[] payload = rows.getBytes("payload");
                    digest(WriteDigest.payload(payload), rows.getBytes("write_digest"), "History revision");
                    try { chain.add(new StoredRevision(rows.getString("operation_id"), rows.getLong("edition"), RecordEncoding.revision(payload))); }
                    catch (IllegalArgumentException invalid) { throw new SQLException("Invalid history revision", invalid); }
                }
            }
        }
        if (chain.stream().noneMatch(stored -> namesWinner(stored.request()))) return;
        Original original = original(round);
        byte[] payload = original.payload(); boolean trusted = original.trusted(); long edition = 1;
        var reasons = new ArrayList<String>();
        for (var stored : chain) {
            HistoryRevision request = stored.request();
            if (namesWinner(request) && !participant(round, request.result().winner())) {
                request = new HistoryRevision(request.operationId(), request.roundId(), request.expectedEdition(),
                        new RoundResult(request.result().kind(), null, request.result().reason()), request.challengeNanos(),
                        request.timingUncertain(), request.action());
                reasons.add("第 " + stored.edition() + " 版修正的胜者 " + stored.request().result().winner() + " 不是参赛者，改为无胜者");
            } else if (namesWinner(request)) {
                reasons.add("第 " + stored.edition() + " 版修正确立胜者 " + request.result().winner());
            }
            byte[] before = RecordEncoding.historyDigest(payload, trusted, edition);
            try {
                trusted = verifiedTrust(request, original);
                payload = projectionPayload(RoundSnapshotCodec.decode(payload), request);
            } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid revised projection", invalid); }
            byte[] requestPayload = RecordEncoding.revision(request), ownerDigest = WriteDigest.payload(requestPayload);
            try (var statement = connection.prepareStatement("""
                UPDATE history_revisions SET payload=?,write_digest=?,before_digest=?,after_digest=? WHERE operation_id=?
                """)) {
                statement.setBytes(1, requestPayload); statement.setBytes(2, ownerDigest); statement.setBytes(3, before);
                statement.setBytes(4, RecordEncoding.historyDigest(payload, trusted, ++edition));
                statement.setString(5, stored.operationId()); statement.executeUpdate();
            }
            try (var statement = connection.prepareStatement("UPDATE admin_audits SET write_digest=? WHERE operation_id=?")) {
                statement.setBytes(1, ownerDigest); statement.setString(2, stored.operationId()); statement.executeUpdate();
            }
        }
        var snapshot = RoundSnapshotCodec.decode(payload);
        try (var statement = connection.prepareStatement("""
            UPDATE history_rounds SET challenge_millis=?,eligible=?,trusted_winner=?,payload=?,payload_digest=? WHERE round_id=? AND edition=?
            """)) {
            statement.setLong(1, snapshot.challengeMillis()); statement.setBoolean(2, SqliteRecordIndex.eligible(snapshot, trusted));
            statement.setBoolean(3, trusted); statement.setBytes(4, payload);
            statement.setBytes(5, RecordEncoding.historyDigest(payload, trusted, edition));
            statement.setString(6, round.toString()); statement.setLong(7, edition);
            if (statement.executeUpdate() != 1) throw new SQLException("History edition does not match its revisions");
        }
        LOGGER.log(System.Logger.Level.WARNING, "升级到 schema 6：按新规则重写第 " + snapshot.sequence() + " 轮（" + round + "）的修正记录："
                + String.join("；", reasons) + "。最终" + (trusted ? "胜者已确立" : "无确立的胜者")
                + (SqliteRecordIndex.eligible(snapshot, trusted) ? "，计入最快榜" : "，不计入最快榜"));
    }

    private static boolean namesWinner(HistoryRevision request) {
        return request.action() == HistoryRevision.Action.CORRECT && request.result().winner() != null;
    }

    private boolean participant(UUID round, UUID player) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT 1 FROM participant_records WHERE round_id=? AND player_id=?")) {
            statement.setString(1, round.toString()); statement.setString(2, player.toString());
            try (var rows = statement.executeQuery()) { return rows.next(); }
        }
    }

    void revise(HistoryRevision request, AdminAudit audit, RoundHistory current, Original original) throws SQLException {
        byte[] previous;
        try (var statement = connection.prepareStatement("SELECT payload FROM history_rounds WHERE round_id=?")) {
            statement.setString(1, request.roundId().toString());
            try (var rows = statement.executeQuery()) { if (!rows.next()) throw new SQLException("History missing"); previous = rows.getBytes(1); }
        }
        var before = new Projection(RoundSnapshotCodec.decode(previous), current.trustedWinner(), current.voided(), current.corrected());
        var after = next(before, request, original);
        // A void or its undoing keeps the stored bytes, whatever codec schema wrote them, and so does their digest below.
        byte[] payload = keepsPayload(request) ? previous : RoundSnapshotCodec.encode(after.snapshot()); boolean trusted = after.trusted();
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
        var snapshot = RoundSnapshotCodec.decode(payload);
        // The same indexes a first terminal commit writes: the revised result is the one every board and title reads.
        // A void sets both indexes to nobody; its undoing recomputes them from the untouched payload and trust.
        UUID winner = SqliteRecordIndex.winner(snapshot, trusted, after.voided());
        try (var statement = connection.prepareStatement("""
            UPDATE history_rounds SET challenge_millis=?,eligible=?,trusted_winner=?,winner_id=?,payload=?,payload_digest=?,edition=?,
            voided=?,corrected=? WHERE round_id=? AND edition=?
            """)) {
            statement.setLong(1, snapshot.challengeMillis());
            statement.setBoolean(2, SqliteRecordIndex.eligible(snapshot, trusted, after.voided()));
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
        if (!original.trusted() || original.snapshot().result().winner() == null
                || !Objects.equals(request.result().winner(), original.snapshot().result().winner())) {
            throw new IllegalArgumentException("Verification requires the original trusted first-dragon winner");
        }
        return true;
    }

    private static byte[] projectionPayload(RoundSnapshot before, HistoryRevision request) {
        return RoundSnapshotCodec.encode(projectionSnapshot(before, request));
    }

    /** The snapshot a correction or verification leaves: {@code before} with the request's result and timing. */
    private static RoundSnapshot projectionSnapshot(RoundSnapshot before, HistoryRevision request) {
        return new RoundSnapshot(before.roundId(), before.sequence(), before.seed(), before.version(), before.rules(),
                before.phase(), before.pauseReason(), request.challengeNanos(), before.remainingPhaseNanos(), before.participants(),
                before.cleanShutdown(), request.timingUncertain(), request.result());
    }

    private static void digest(byte[] actual, byte[] expected, String subject) throws SQLException {
        if (expected == null || expected.length != 32 || !MessageDigest.isEqual(actual, expected)) throw new SQLException(subject + " digest mismatch");
    }
    record Original(RoundSnapshot snapshot, boolean trusted, byte[] payload) {}
}
