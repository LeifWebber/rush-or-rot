package dev.rushorrot.persistence;

import dev.rushorrot.core.record.HistoryRevision;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundSnapshotCodec;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;

/**
 * Snapshot and round record bytes this build reads but its encoders never write, standing for whatever another build's
 * encoder left in a database (issue #177). The store has to treat stored bytes as the authority and must never need to
 * reproduce them.
 */
final class ForeignEncoding {
    private ForeignEncoding() {}

    /**
     * {@code current} with its first participant's online flag written as 2 instead of 1: any non-zero byte reads as
     * true, so the snapshot decodes to the same value from different bytes. Only for a snapshot whose first participant
     * is online.
     */
    static byte[] of(byte[] current) {
        var in = ByteBuffer.wrap(current);
        in.position(4 + 4 + 16 + 8 + 8 + 8);
        for (int i = 0; i < 3; i++) skipText(in); // Difficulty, phase, pause reason.
        in.position(in.position() + 8 + 8 + 1 + 1);
        if (in.getInt() < 1) throw new IllegalArgumentException("Expected a participant");
        in.position(in.position() + 16);
        skipText(in); skipText(in); // Name, role.
        int online = in.position();
        if (current[online] != 1) throw new IllegalArgumentException("Expected an online first participant");
        byte[] foreign = current.clone();
        foreign[online] = 2;
        if (!RoundSnapshotCodec.decode(foreign).equals(RoundSnapshotCodec.decode(current))) {
            throw new IllegalStateException("The foreign bytes no longer decode to the same snapshot");
        }
        return foreign;
    }

    private static void skipText(ByteBuffer in) { int length = in.getInt(); in.position(in.position() + length); }

    /**
     * {@code current}, a {@linkplain RecordEncoding#roundRecord round record}, with its winner-present flag written as 2
     * instead of 1: the same record from different bytes. Only for a record with a winner.
     */
    static byte[] ofRecord(byte[] current) {
        var in = ByteBuffer.wrap(current);
        skipUtf(in); in.position(in.position() + 16 + 8 + 8);
        skipUtf(in); skipUtf(in); // Difficulty, result kind.
        int present = in.position();
        if (current[present] != 1) throw new IllegalArgumentException("Expected a record with a winner");
        byte[] foreign = current.clone();
        foreign[present] = 2;
        if (!RecordEncoding.roundRecord(foreign).equals(RecordEncoding.roundRecord(current))) {
            throw new IllegalStateException("The foreign bytes no longer decode to the same record");
        }
        return foreign;
    }

    private static void skipUtf(ByteBuffer in) { int length = in.getShort() & 0xffff; in.position(in.position() + length); }

    /**
     * Every history with a winner as a build with another round record encoder left it: its original, and each
     * correction's and verification's projection, in {@linkplain #ofRecord foreign} bytes, every digest along the chain
     * and the projection's own over those bytes. A void and its undoing keep the bytes they found, as every build does.
     */
    static void reviseRecords(Path db) throws Exception {
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db)) {
            var rounds = new ArrayList<String>();
            try (var sql = raw.createStatement(); var rows = sql.executeQuery("SELECT DISTINCT round_id FROM history_revisions")) {
                while (rows.next()) rounds.add(rows.getString(1));
            }
            for (String round : rounds) {
                byte[] payload; boolean trusted, evidence, voided = false;
                try (var statement = raw.prepareStatement("SELECT payload,trusted_winner,first_dragon_evidence FROM history_originals WHERE round_id=?")) {
                    statement.setString(1, round);
                    try (var rows = statement.executeQuery()) { rows.next(); payload = ofRecord(rows.getBytes(1)); trusted = rows.getBoolean(2); evidence = rows.getBoolean(3); }
                }
                try (var statement = raw.prepareStatement("UPDATE history_originals SET payload=?,payload_digest=? WHERE round_id=?")) {
                    statement.setBytes(1, payload); statement.setBytes(2, RecordEncoding.originalDigest(payload, trusted, evidence));
                    statement.setString(3, round); statement.executeUpdate();
                }
                var chain = new ArrayList<Object[]>();
                try (var statement = raw.prepareStatement("SELECT operation_id,payload FROM history_revisions WHERE round_id=? ORDER BY edition")) {
                    statement.setString(1, round);
                    try (var rows = statement.executeQuery()) { while (rows.next()) chain.add(new Object[] {rows.getString(1), rows.getBytes(2)}); }
                }
                long edition = 1;
                for (var link : chain) {
                    var request = RecordEncoding.revision((byte[]) link[1]);
                    byte[] before = RecordEncoding.historyDigest(payload, trusted, edition, voided);
                    switch (request.action()) {
                        case VOID -> voided = true;
                        case UNVOID -> voided = false;
                        case CORRECT, VERIFY -> {
                            payload = ofRecord(RecordEncoding.roundRecord(RecordEncoding.roundRecord(payload)
                                    .revised(request.result(), request.challengeNanos(), request.timingUncertain())));
                            trusted = request.action() == HistoryRevision.Action.VERIFY || request.result().winner() != null;
                        }
                    }
                    try (var statement = raw.prepareStatement("UPDATE history_revisions SET before_digest=?,after_digest=? WHERE operation_id=?")) {
                        statement.setBytes(1, before); statement.setBytes(2, RecordEncoding.historyDigest(payload, trusted, ++edition, voided));
                        statement.setString(3, (String) link[0]); statement.executeUpdate();
                    }
                }
                try (var statement = raw.prepareStatement("UPDATE history_rounds SET payload=?,payload_digest=? WHERE round_id=?")) {
                    statement.setBytes(1, payload); statement.setBytes(2, RecordEncoding.historyDigest(payload, trusted, edition, voided));
                    statement.setString(3, round); statement.executeUpdate();
                }
            }
        }
    }

    /**
     * Records schema 10 only ({@link RoundsV10FixtureGenerator}): every revised history as a build with that other snapshot
     * encoder left it, when histories were whole snapshots: each correction's and verification's projection
     * in {@linkplain #of foreign} bytes, every digest along the chain and the projection's own over those bytes. A void
     * and its undoing keep the bytes they found, as every build does.
     */
    static void revise(Path db) throws Exception {
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db)) {
            var rounds = new ArrayList<String>();
            try (var sql = raw.createStatement(); var rows = sql.executeQuery("SELECT DISTINCT round_id FROM history_revisions")) {
                while (rows.next()) rounds.add(rows.getString(1));
            }
            for (String round : rounds) {
                byte[] payload; boolean trusted, voided = false;
                try (var statement = raw.prepareStatement("SELECT payload,trusted_winner FROM history_originals WHERE round_id=?")) {
                    statement.setString(1, round);
                    try (var rows = statement.executeQuery()) { rows.next(); payload = rows.getBytes(1); trusted = rows.getBoolean(2); }
                }
                var chain = new ArrayList<Object[]>();
                try (var statement = raw.prepareStatement("SELECT operation_id,payload FROM history_revisions WHERE round_id=? ORDER BY edition")) {
                    statement.setString(1, round);
                    try (var rows = statement.executeQuery()) { while (rows.next()) chain.add(new Object[] {rows.getString(1), rows.getBytes(2)}); }
                }
                long edition = 1;
                for (var link : chain) {
                    var request = RecordEncoding.revision((byte[]) link[1]);
                    byte[] before = RecordEncoding.historyDigest(payload, trusted, edition, voided);
                    switch (request.action()) {
                        case VOID -> voided = true;
                        case UNVOID -> voided = false;
                        case CORRECT, VERIFY -> {
                            var prior = RoundSnapshotCodec.decode(payload);
                            payload = of(RoundSnapshotCodec.encode(new RoundSnapshot(prior.roundId(), prior.sequence(), prior.seed(),
                                    prior.version(), prior.rules(), prior.phase(), prior.pauseReason(), request.challengeNanos(),
                                    prior.remainingPhaseNanos(), prior.participants(), prior.cleanShutdown(), request.timingUncertain(),
                                    request.result())));
                            trusted = request.action() == HistoryRevision.Action.VERIFY || request.result().winner() != null;
                        }
                    }
                    try (var statement = raw.prepareStatement("UPDATE history_revisions SET before_digest=?,after_digest=? WHERE operation_id=?")) {
                        statement.setBytes(1, before); statement.setBytes(2, RecordEncoding.historyDigest(payload, trusted, ++edition, voided));
                        statement.setString(3, (String) link[0]); statement.executeUpdate();
                    }
                }
                try (var statement = raw.prepareStatement("UPDATE history_rounds SET payload=?,payload_digest=? WHERE round_id=?")) {
                    statement.setBytes(1, payload); statement.setBytes(2, RecordEncoding.historyDigest(payload, trusted, edition, voided));
                    statement.setString(3, round); statement.executeUpdate();
                }
            }
        }
    }
}
