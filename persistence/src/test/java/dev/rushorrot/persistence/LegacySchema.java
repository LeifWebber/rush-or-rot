package dev.rushorrot.persistence;

import dev.rushorrot.core.record.HistoryRevision;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundSnapshotCodec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;

/** Rewrites a current database into an older schema's shape, as that schema's build left it, for migration tests. */
final class LegacySchema {
    private LegacySchema() {}

    /**
     * Schema 5: history keyed by rules fingerprint with no indexed winner, version or finisher looks, every participant
     * record in its first encoding, and every correction replayed as untrusted.
     */
    static void downgradeToFive(Path db) throws Exception {
        downgradeToSix(db);
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            for (String index : List.of("history_by_winner", "history_fastest", "history_crowned", "participant_by_player")) {
                sql.execute("DROP INDEX " + index);
            }
            sql.execute("DROP TABLE round_finishers");
            sql.execute("ALTER TABLE history_rounds DROP COLUMN winner_id");
            sql.execute("ALTER TABLE history_rounds DROP COLUMN rush_or_rot_version");
            sql.execute("ALTER TABLE history_rounds ADD COLUMN rules_fingerprint TEXT NOT NULL DEFAULT ''");
            var rounds = new ArrayList<String[]>();
            try (var rows = sql.executeQuery("SELECT round_id,payload FROM history_rounds")) {
                while (rows.next()) rounds.add(new String[] {rows.getString(1), RoundSnapshotCodec.decode(rows.getBytes(2)).rules().fingerprint()});
            }
            for (var round : rounds) {
                try (var statement = raw.prepareStatement("UPDATE history_rounds SET rules_fingerprint=? WHERE round_id=?")) {
                    statement.setString(1, round[1]); statement.setString(2, round[0]); statement.executeUpdate();
                }
            }
            sql.execute("CREATE INDEX history_leaderboard ON history_rounds(rules_fingerprint,eligible,challenge_millis,round_sequence)");
            var participants = new ArrayList<Object[]>();
            try (var rows = sql.executeQuery("SELECT round_id,player_id,life_sequence,payload FROM participant_records")) {
                while (rows.next()) participants.add(new Object[] {rows.getString(1), rows.getString(2), rows.getInt(3), rows.getBytes(4)});
            }
            for (var row : participants) {
                byte[] payload = versionOne((byte[]) row[3]);
                try (var statement = raw.prepareStatement("UPDATE participant_records SET payload=?,payload_digest=? WHERE round_id=? AND player_id=?")) {
                    statement.setBytes(1, payload);
                    statement.setBytes(2, RecordEncoding.participantDigest(UUID.fromString((String) row[0]), (int) row[2], payload));
                    statement.setString(3, (String) row[0]); statement.setString(4, (String) row[1]); statement.executeUpdate();
                }
            }
            replayCorrectionsAsFive(raw);
            sql.execute("PRAGMA user_version=5");
        }
    }

    /** Schema 8: no voided or corrected flags on history, no seasons. Only a database without voids can be downgraded. */
    static void downgradeToEight(Path db) throws Exception {
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            try (var rows = sql.executeQuery("SELECT COUNT(*) FROM history_rounds WHERE voided=1")) {
                rows.next(); if (rows.getInt(1) != 0) throw new IllegalStateException("Schema 8 knew no voided history");
            }
            sql.execute("DROP TABLE IF EXISTS seasons");
            sql.execute("ALTER TABLE history_rounds DROP COLUMN voided");
            sql.execute("ALTER TABLE history_rounds DROP COLUMN corrected");
            sql.execute("PRAGMA user_version=8");
        }
    }

    /** Schema 7: no ledger of crown ceremonies yet. */
    static void downgradeToSeven(Path db) throws Exception {
        downgradeToEight(db);
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            sql.execute("DROP TABLE IF EXISTS crown_ceremonies");
            sql.execute("PRAGMA user_version=7");
        }
    }

    /** Schema 6: the book ledger keyed each claim by volume as well, every claim being the first volume. */
    static void downgradeToSix(Path db) throws Exception {
        downgradeToSeven(db);
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            var claims = new ArrayList<Object[]>();
            try (var rows = sql.executeQuery("SELECT player_id,round_id,edition,delivered FROM book_deliveries")) {
                while (rows.next()) claims.add(new Object[] {rows.getString(1), rows.getString(2), rows.getInt(3), rows.getBoolean(4)});
            }
            sql.execute("DROP TABLE book_deliveries");
            sql.execute("""
                CREATE TABLE book_deliveries (
                  player_id TEXT NOT NULL,round_id TEXT NOT NULL REFERENCES history_rounds(round_id),
                  edition INTEGER NOT NULL,volume INTEGER NOT NULL,delivered INTEGER NOT NULL CHECK(delivered IN (0,1)),
                  claim_digest BLOB NOT NULL CHECK(length(claim_digest)=32), PRIMARY KEY(player_id,round_id,edition,volume))
                """);
            for (var claim : claims) insertVolumeClaim(raw, (String) claim[0], (String) claim[1], (int) claim[2], 1, (boolean) claim[3]);
            sql.execute("PRAGMA user_version=6");
        }
    }

    /** A schema 6 ledger row, as that build wrote it. */
    static void insertVolumeClaim(java.sql.Connection raw, String player, String round, int edition, int volume, boolean delivered) throws Exception {
        try (var statement = raw.prepareStatement("INSERT INTO book_deliveries VALUES (?,?,?,?,?,?)")) {
            statement.setString(1, player); statement.setString(2, round); statement.setInt(3, edition); statement.setInt(4, volume);
            statement.setBoolean(5, delivered);
            statement.setBytes(6, RecordEncoding.volumeClaimDigest(UUID.fromString(player), UUID.fromString(round), edition, volume, delivered));
            statement.executeUpdate();
        }
    }

    /** Schema 5 replayed an owner's correction as untrusted, whatever winner it named; a verification was trusted. */
    private static void replayCorrectionsAsFive(java.sql.Connection raw) throws Exception {
        var rounds = new ArrayList<String>();
        try (var sql = raw.createStatement(); var rows = sql.executeQuery("SELECT DISTINCT round_id FROM history_revisions")) {
            while (rows.next()) rounds.add(rows.getString(1));
        }
        for (String round : rounds) {
            byte[] payload; boolean trusted;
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
                byte[] before = RecordEncoding.historyDigest(payload, trusted, edition);
                trusted = request.action() != HistoryRevision.Action.CORRECT;
                var prior = RoundSnapshotCodec.decode(payload);
                payload = RoundSnapshotCodec.encode(new RoundSnapshot(prior.roundId(), prior.sequence(), prior.seed(), prior.version(),
                        prior.rules(), prior.phase(), prior.pauseReason(), request.challengeNanos(), prior.remainingPhaseNanos(),
                        prior.participants(), prior.cleanShutdown(), request.timingUncertain(), request.result()));
                try (var statement = raw.prepareStatement("UPDATE history_revisions SET before_digest=?,after_digest=? WHERE operation_id=?")) {
                    statement.setBytes(1, before); statement.setBytes(2, RecordEncoding.historyDigest(payload, trusted, ++edition));
                    statement.setString(3, (String) link[0]); statement.executeUpdate();
                }
            }
            try (var statement = raw.prepareStatement("UPDATE history_rounds SET eligible=?,trusted_winner=?,payload_digest=? WHERE round_id=?")) {
                statement.setBoolean(1, SqliteRecordIndex.eligible(RoundSnapshotCodec.decode(payload), trusted)); statement.setBoolean(2, trusted);
                statement.setBytes(3, RecordEncoding.historyDigest(payload, trusted, edition)); statement.setString(4, round); statement.executeUpdate();
            }
        }
    }

    /**
     * Every revised history as a build whose snapshot codec wrote {@code older} bytes left it: each correction's and
     * verification's projection encoded by that codec, every digest along the chain and the projection's own over those
     * bytes. A void and its undoing keep the bytes they found, as every build did.
     */
    static void reviseUnderCodec(Path db, java.util.function.UnaryOperator<byte[]> older) throws Exception {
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
                            payload = older.apply(RoundSnapshotCodec.encode(new RoundSnapshot(prior.roundId(), prior.sequence(), prior.seed(),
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

    /**
     * {@code current} as snapshot codec schema 30 wrote it: no bow skill or gathered hits in any wallet (schema 32) and
     * no End portal section (schema 31). Only for a round whose wallets hold neither, whose End is empty and that has
     * no heads.
     */
    static byte[] snapshotAsSchemaThirty(byte[] current) {
        var in = java.nio.ByteBuffer.wrap(current);
        if (in.getInt(4) != 32) throw new IllegalArgumentException("Expected a schema 32 snapshot");
        var out = new ByteArrayOutputStream();
        copy(in, out, 4 + 4 + 16 + 8 + 8 + 8);
        for (int i = 0; i < 3; i++) copyText(in, out); // Rules, phase, pause reason.
        copy(in, out, 8 + 8 + 1 + 1);
        for (int participants = copyInt(in, out); participants > 0; participants--) {
            copy(in, out, 16); copyText(in, out); copyText(in, out);
            copy(in, out, 1 + 1 + 8 + 8 + 4 + 4);
            copyText(in, out); copyText(in, out);
            copy(in, out, 8 + 4);
            for (int skills = copyInt(in, out); skills > 0; skills--) { copyText(in, out); copy(in, out, 8); }
            copy(in, out, 4 + 1 + 4);
            for (int map = 0; map < 3; map++) for (int n = copyInt(in, out); n > 0; n--) { copyText(in, out); copy(in, out, 4); }
            for (int list = 0; list < 2; list++) for (int n = copyInt(in, out); n > 0; n--) {
                copy(in, out, 4); copyText(in, out); copy(in, out, 4); copyText(in, out); copy(in, out, 4 + 1);
            }
            for (int n = copyInt(in, out); n > 0; n--) copy(in, out, 16 + 8 + 8 + 4);
            copyText(in, out);
            copy(in, out, 1 + 8 + 4 + 4); // Creeper ticket, investment, net spending, parked gear (schema 30).
            if (in.get() != 0 || in.getInt() != 0) throw new IllegalArgumentException("Schema 30 has no bow skill or gathering");
            copy(in, out, 8); // Life human time.
        }
        int endPortals = 1 + 4 + 4 + 4, trophies = 4 + 4;
        int at = in.position(), end = current.length - trophies - endPortals;
        var tail = java.nio.ByteBuffer.wrap(current, end, endPortals + trophies);
        if (tail.get() != 0 || tail.getInt() != 0 || tail.getInt() != 0 || tail.getInt() != 0 || tail.getInt() != 0 || tail.getInt() != 0) {
            throw new IllegalArgumentException("Schema 30 knows no End portal; only a round without heads");
        }
        out.write(current, at, end - at);
        out.write(current, current.length - trophies, trophies);
        byte[] older = out.toByteArray();
        java.nio.ByteBuffer.wrap(older).putInt(4, 30);
        return older;
    }

    private static void copy(java.nio.ByteBuffer in, ByteArrayOutputStream out, int length) {
        byte[] bytes = new byte[length]; in.get(bytes); out.writeBytes(bytes);
    }
    private static int copyInt(java.nio.ByteBuffer in, ByteArrayOutputStream out) {
        int value = in.getInt(); out.writeBytes(java.nio.ByteBuffer.allocate(4).putInt(value).array()); return value;
    }
    private static void copyText(java.nio.ByteBuffer in, ByteArrayOutputStream out) { copy(in, out, copyInt(in, out)); }

    /** A participant record as schema 5 encoded it: no skin, monster kills, revival time or dragon damage. */
    static byte[] versionOne(byte[] current) throws Exception {
        var value = RecordEncoding.participant(current);
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeUTF("HR_PARTICIPANT_1");
            out.writeLong(value.playerId().getMostSignificantBits()); out.writeLong(value.playerId().getLeastSignificantBits());
            out.writeUTF(value.playerName()); out.writeLong(value.joinedAtChallengeNanos()); out.writeLong(value.humanNanos());
            out.writeInt(value.deathCount()); out.writeInt(value.revivalCount()); out.writeInt(value.advancementCount());
            out.writeBoolean(value.firstEndNanos() != null); if (value.firstEndNanos() != null) out.writeLong(value.firstEndNanos());
            out.writeUTF(value.finalRole().name());
            var sets = new TreeSet<>(value.advancementSetFingerprints());
            out.writeInt(sets.size()); for (String set : sets) out.writeUTF(set);
        }
        return bytes.toByteArray();
    }
}
