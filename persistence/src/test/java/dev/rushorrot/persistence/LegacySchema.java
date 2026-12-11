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
