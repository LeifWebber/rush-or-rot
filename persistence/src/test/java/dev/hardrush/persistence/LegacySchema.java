package dev.hardrush.persistence;

import dev.hardrush.core.round.RoundSnapshotCodec;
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
     * Schema 5: history keyed by rules fingerprint with no indexed winner, version or finisher looks, and every participant
     * record in its first encoding.
     */
    static void downgradeToFive(Path db) throws Exception {
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            for (String index : List.of("history_by_winner", "history_fastest", "history_crowned", "participant_by_player")) {
                sql.execute("DROP INDEX " + index);
            }
            sql.execute("DROP TABLE round_finishers");
            sql.execute("ALTER TABLE history_rounds DROP COLUMN winner_id");
            sql.execute("ALTER TABLE history_rounds DROP COLUMN hardrush_version");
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
            sql.execute("PRAGMA user_version=5");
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
