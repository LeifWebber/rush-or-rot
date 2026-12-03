package dev.hardrush.persistence;

import dev.hardrush.core.record.*;
import dev.hardrush.core.round.*;
import dev.hardrush.core.combat.CombatEvent;
import dev.hardrush.core.combat.CombatEventCodec;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;

/** Derived indexes and durable observations; every mutation shares the owning store transaction. */
final class SqliteRecordIndex {
    private final Connection connection;
    private final String modVersion;
    SqliteRecordIndex(Connection connection, String modVersion) { this.connection = connection; this.modVersion = modVersion; }

    /** Schema 4's record tables, exactly as that version created them; {@link #migrateHonours} reshapes them for 6. */
    void migrateRecordTables() throws SQLException {
        try (var sql = connection.createStatement()) {
            sql.execute("""
                CREATE TABLE IF NOT EXISTS history_rounds (
                  round_id TEXT PRIMARY KEY REFERENCES round_snapshots(round_id),
                  round_sequence INTEGER NOT NULL UNIQUE, rules_fingerprint TEXT NOT NULL,
                  challenge_millis INTEGER NOT NULL, eligible INTEGER NOT NULL CHECK(eligible IN (0,1)),
                  trusted_winner INTEGER NOT NULL CHECK(trusted_winner IN (0,1)),
                  edition INTEGER NOT NULL DEFAULT 1 CHECK(edition BETWEEN 1 AND 1001),
                  payload BLOB NOT NULL, payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32))
                """);
            // Like every step, safe to repeat over its own later shape: schema 6 dropped the fingerprint.
            if (columns("history_rounds").contains("rules_fingerprint")) {
                sql.execute("CREATE INDEX IF NOT EXISTS history_leaderboard ON history_rounds(rules_fingerprint,eligible,challenge_millis,round_sequence)");
            }
            sql.execute("""
                CREATE TABLE IF NOT EXISTS participant_records (
                  round_id TEXT NOT NULL REFERENCES round_snapshots(round_id), player_id TEXT NOT NULL,
                  life_sequence INTEGER NOT NULL, first_end_nanos INTEGER, payload BLOB NOT NULL,
                  payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32), PRIMARY KEY(round_id,player_id))
                """);
            sql.execute("""
                CREATE TABLE IF NOT EXISTS progress_events (
                  sequence INTEGER PRIMARY KEY AUTOINCREMENT,event_id TEXT NOT NULL UNIQUE,
                  round_id TEXT NOT NULL REFERENCES round_snapshots(round_id),player_id TEXT NOT NULL,
                  payload BLOB NOT NULL,write_digest BLOB NOT NULL CHECK(length(write_digest)=32))
                """);
            sql.execute("CREATE INDEX IF NOT EXISTS participant_end_entries ON participant_records(round_id,first_end_nanos)");
            sql.execute("""
                CREATE TABLE IF NOT EXISTS round_advancements (
                  round_id TEXT NOT NULL,player_id TEXT NOT NULL,advancement_id TEXT NOT NULL,
                  event_id TEXT NOT NULL REFERENCES progress_events(event_id),
                  PRIMARY KEY(round_id,player_id,advancement_id),
                  FOREIGN KEY(round_id,player_id) REFERENCES participant_records(round_id,player_id))
                """);
            sql.execute("""
                CREATE TABLE IF NOT EXISTS advancement_sets (
                  round_id TEXT NOT NULL,player_id TEXT NOT NULL,fingerprint TEXT NOT NULL,
                  event_id TEXT NOT NULL REFERENCES progress_events(event_id),
                  PRIMARY KEY(round_id,player_id,fingerprint),
                  FOREIGN KEY(round_id,player_id) REFERENCES participant_records(round_id,player_id))
                """);
            sql.execute("""
                CREATE TABLE IF NOT EXISTS book_deliveries (
                  player_id TEXT NOT NULL,round_id TEXT NOT NULL REFERENCES history_rounds(round_id),
                  edition INTEGER NOT NULL,volume INTEGER NOT NULL,delivered INTEGER NOT NULL CHECK(delivered IN (0,1)),
                  claim_digest BLOB NOT NULL CHECK(length(claim_digest)=32), PRIMARY KEY(player_id,round_id,edition,volume))
                """);
            sql.execute("CREATE INDEX IF NOT EXISTS advancement_fingerprint_lookup ON advancement_sets(round_id,fingerprint)");
        }
    }

    /**
     * Schema 6: one server-wide board instead of one per rules fingerprint, an indexed established winner, the version
     * that settled each round and the finisher's look. Corrections are replayed under the new trust rule first (see
     * {@link SqliteAdminIndex#migrateCorrections()}). Older rounds record no skins, versions, kills, dragon damage or looks.
     */
    void migrateHonours() throws SQLException {
        var columns = columns("history_rounds");
        try (var sql = connection.createStatement()) {
            sql.execute("DROP INDEX IF EXISTS history_leaderboard");
            if (columns.contains("rules_fingerprint")) sql.execute("ALTER TABLE history_rounds DROP COLUMN rules_fingerprint");
            if (!columns.contains("winner_id")) sql.execute("ALTER TABLE history_rounds ADD COLUMN winner_id TEXT");
            if (!columns.contains("hardrush_version")) sql.execute("ALTER TABLE history_rounds ADD COLUMN hardrush_version TEXT");
        }
        var winners = new LinkedHashMap<String, String>();
        try (var sql = connection.createStatement(); var rows = sql.executeQuery("SELECT round_id,payload,trusted_winner FROM history_rounds")) {
            while (rows.next()) {
                var winner = winner(decodeHistory(rows.getBytes("payload")), rows.getBoolean("trusted_winner"));
                if (winner != null) winners.put(rows.getString("round_id"), winner.toString());
            }
        }
        for (var entry : winners.entrySet()) {
            try (var statement = connection.prepareStatement("UPDATE history_rounds SET winner_id=? WHERE round_id=?")) {
                statement.setString(1, entry.getValue()); statement.setString(2, entry.getKey()); statement.executeUpdate();
            }
        }
        try (var sql = connection.createStatement()) {
            sql.execute("CREATE INDEX IF NOT EXISTS history_by_winner ON history_rounds(winner_id,round_sequence)");
            sql.execute("CREATE INDEX IF NOT EXISTS history_fastest ON history_rounds(eligible,winner_id,challenge_millis,round_sequence)");
            sql.execute("CREATE INDEX IF NOT EXISTS history_crowned ON history_rounds(round_sequence) WHERE winner_id IS NOT NULL");
            sql.execute("CREATE INDEX IF NOT EXISTS participant_by_player ON participant_records(player_id,round_id)");
            sql.execute("""
                CREATE TABLE IF NOT EXISTS round_finishers (
                  round_id TEXT PRIMARY KEY REFERENCES history_rounds(round_id), player_id TEXT NOT NULL,
                  payload BLOB NOT NULL, payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32))
                """);
            sql.execute("PRAGMA user_version=6");
        }
    }

    private Set<String> columns(String table) throws SQLException {
        var result = new HashSet<String>();
        try (var sql = connection.createStatement(); var rows = sql.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rows.next()) result.add(rows.getString("name"));
        }
        return result;
    }

    private static RoundSnapshot decodeHistory(byte[] payload) throws SQLException {
        try {
            var snapshot = RoundSnapshotCodec.decode(payload);
            if (snapshot.result() == null) throw new SQLException("History has no result");
            return snapshot;
        } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid history snapshot", invalid); }
    }

    /** The indexed winner: a result's winner once established, otherwise none. */
    static UUID winner(RoundSnapshot snapshot, boolean trusted) { return winner(snapshot, trusted, false); }

    /** The indexed winner, {@link RoundHistory#effectiveWinner}: nobody for a voided round. */
    static UUID winner(RoundSnapshot snapshot, boolean trusted, boolean voided) {
        return trusted && !voided ? snapshot.result().winner() : null;
    }

    /** The board's rule, {@link RoundHistory#leaderboardEligible}, from the stored projection. */
    static boolean eligible(RoundSnapshot snapshot, boolean trusted) { return eligible(snapshot, trusted, false); }

    /** The board's rule for a projection that may be voided: a voided round is never on the board. */
    static boolean eligible(RoundSnapshot snapshot, boolean trusted, boolean voided) {
        return !voided && snapshot.result().kind() == RoundResult.Kind.COMPLETED && snapshot.result().winner() != null
                && trusted && !snapshot.timingUncertain();
    }

    /**
     * The rounds of one season by sequence, {@code first} inclusive to {@code end} exclusive. Every query that counts
     * toward a board, a title or a career reads one span; {@link #ALL} is every round.
     */
    record Span(long first, long end) {
        static final Span ALL = new Span(1, Long.MAX_VALUE);
        Span { if (first < 1 || end <= first) throw new IllegalArgumentException("Invalid season span"); }
    }
    private static final String IN_SPAN = " round_sequence>=? AND round_sequence<? ";
    private static int bind(PreparedStatement statement, int index, Span span) throws SQLException {
        statement.setLong(index, span.first()); statement.setLong(index + 1, span.end()); return index + 2;
    }

    /**
     * Index one committed snapshot. {@code firstDragonId} is present only for the terminal commit of a first-dragon kill,
     * whose winner the causal evidence establishes and whose damage evidence names the 屠龙功臣.
     */
    void index(SnapshotWrite write, UUID firstDragonId) throws SQLException { index(write, firstDragonId, modVersion); }

    /** {@code settledBy} is the build that settled the round, or null when it is not known (rounds from before schema 4). */
    void index(SnapshotWrite write, UUID firstDragonId, String settledBy) throws SQLException {
        RoundSnapshot snapshot;
        try { snapshot = RoundSnapshotCodec.decode(write.payload()); }
        catch (IllegalArgumentException opaqueLegacySnapshot) { return; }
        if (!snapshot.roundId().equals(write.roundId()) || snapshot.version() != write.newVersion()) {
            throw new IllegalArgumentException("Record snapshot tags do not match");
        }
        // The first terminal commit owns immutable participant facts and result data.
        if (history(snapshot.roundId()).isPresent()) return;
        Map<UUID, DragonShare> dragon = snapshot.result() != null && firstDragonId != null
                ? dragonShares(snapshot.roundId(), firstDragonId) : Map.of();
        for (Participant participant : snapshot.participants().values()) {
            if (participant.joinedAtChallengeNanos() < 0 || participant.lifeSequence() == 0) continue;
            var before = participant(snapshot.roundId(), participant.id());
            int previousLife = participantLife(snapshot.roundId(), participant.id());
            int deaths = before.map(ParticipantRecord::deathCount).orElse(Math.max(0, participant.lifeSequence() - 1));
            int revivals = before.map(ParticipantRecord::revivalCount).orElse(Math.max(0, participant.lifeSequence() - 1));
            if (before.isPresent()) {
                ParticipantRecord previous = before.orElseThrow();
                if (previous.finalRole() == ParticipantRole.HUMAN_ACTIVE
                        && isDeadHuman(participant.role())) deaths = Math.addExact(deaths, 1);
                if (participant.lifeSequence() > previousLife) revivals = Math.addExact(revivals, participant.lifeSequence() - previousLife);
            } else if (isDeadHuman(participant.role())) deaths = Math.addExact(deaths, 1);
            Long lastRevival = before.map(ParticipantRecord::lastRevivalNanos).orElse(null);
            if (before.isPresent() ? participant.lifeSequence() > previousLife : participant.lifeSequence() > 1) lastRevival = snapshot.challengeNanos();
            PlayerSkin skin = participant.skin() != null ? participant.skin() : before.map(ParticipantRecord::skin).orElse(null);
            var kills = participant.monsterKills();
            var share = dragon.get(participant.id());
            var record = new ParticipantRecord(participant.id(), before.map(ParticipantRecord::playerName).orElse(participant.name()),
                    before.map(ParticipantRecord::joinedAtChallengeNanos).orElse(participant.joinedAtChallengeNanos()),
                    participant.humanNanos(), deaths, revivals, before.map(ParticipantRecord::advancementCount).orElse(0),
                    before.map(ParticipantRecord::firstEndNanos).orElse(null), participant.role(),
                    before.map(ParticipantRecord::advancementSetFingerprints).orElse(Set.of()), skin,
                    kills.count(), kills.count() == 0 ? null : kills.lastAtChallengeNanos(), lastRevival,
                    share == null ? 0 : share.damage(), share == null ? null : share.lastSequence());
            saveParticipant(snapshot.roundId(), record, participant.lifeSequence());
        }
        if (snapshot.result() != null) {
            boolean trusted = firstDragonId != null && snapshot.result().winner() != null;
            UUID winner = winner(snapshot, trusted);
            try (var statement = connection.prepareStatement("""
                INSERT INTO history_rounds(round_id,round_sequence,challenge_millis,eligible,trusted_winner,winner_id,hardrush_version,payload,payload_digest)
                VALUES (?,?,?,?,?,?,?,?,?)
                """)) {
                statement.setString(1, snapshot.roundId().toString()); statement.setLong(2, snapshot.sequence());
                statement.setLong(3, snapshot.challengeMillis()); statement.setBoolean(4, eligible(snapshot, trusted));
                statement.setBoolean(5, trusted); statement.setString(6, winner == null ? null : winner.toString());
                statement.setString(7, settledBy); statement.setBytes(8, write.payload());
                statement.setBytes(9, RecordEncoding.historyDigest(write.payload(), trusted)); statement.executeUpdate();
            }
        }
    }

    /** Human-attributed damage per player on {@code dragon}, from every COMBAT evidence row of the round. */
    private Map<UUID, DragonShare> dragonShares(UUID round, UUID dragon) throws SQLException {
        var shares = new HashMap<UUID, DragonShare>();
        try (var statement = connection.prepareStatement("SELECT * FROM evidence_events WHERE round_id=? AND kind='COMBAT' ORDER BY sequence")) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    byte[] payload = rows.getBytes("payload");
                    digest(WriteDigest.payload(payload), rows.getBytes("payload_digest"), "Combat evidence");
                    var write = new EvidenceWrite(round, UUID.fromString(rows.getString("event_id")), "COMBAT", payload);
                    digest(WriteDigest.evidence(write), rows.getBytes("write_digest"), "Combat evidence owner");
                    CombatEvent event;
                    // Evidence is opaque to the store; a payload that is no combat event names nobody.
                    try { event = CombatEventCodec.decode(payload); } catch (IllegalArgumentException opaque) { continue; }
                    // Pending, stale or monster attribution credits nobody.
                    if (!event.roundId().equals(round) || !event.victimId().equals(dragon)
                            || event.attribution() != CombatEvent.Attribution.HUMAN || event.appliedDamage() <= 0) continue;
                    long sequence = rows.getLong("sequence");
                    shares.merge(event.origin().orElseThrow().actor().playerId(), new DragonShare(event.appliedDamage(), sequence),
                            (a, b) -> new DragonShare(a.damage() + b.damage(), Math.max(a.lastSequence(), b.lastSequence())));
                }
            }
        }
        return shares;
    }
    private record DragonShare(double damage, long lastSequence) {}

    private static boolean isDeadHuman(ParticipantRole role) {
        return role == ParticipantRole.HUMAN_RESPAWNING || role.isMonster();
    }

    CommitResult progress(ProgressWrite write, SnapshotData stored) throws SQLException {
        var snapshot = RoundSnapshotCodec.decode(stored.payload());
        Participant player = snapshot.participants().get(write.playerId());
        if (snapshot.result() != null || (snapshot.phase() != RoundPhase.RUNNING && snapshot.phase() != RoundPhase.RESCUE)
                || player == null || !player.online() || player.role() != ParticipantRole.HUMAN_ACTIVE
                || player.lifeSequence() < 1 || player.joinedAtChallengeNanos() < 0
                || write.challengeNanos() < player.joinedAtChallengeNanos()) return CommitResult.STALE;
        var before = participant(write.roundId(), write.playerId()).orElseThrow(() -> new SQLException("Admitted participant index is missing"));
        try (var statement = connection.prepareStatement("SELECT COUNT(DISTINCT fingerprint) AS total, MAX(fingerprint=?) AS present FROM advancement_sets WHERE round_id=?")) {
            statement.setString(1, write.advancementSetFingerprint()); statement.setString(2, write.roundId().toString());
            try (var rows = statement.executeQuery()) {
                rows.next();
                if (!rows.getBoolean("present") && rows.getInt("total") >= 64) throw new SQLException("Advancement set changes exceed per-round query budget");
            }
        }
        byte[] payload = RecordEncoding.progress(write);
        try (var statement = connection.prepareStatement("INSERT INTO progress_events(event_id,round_id,player_id,payload,write_digest) VALUES (?,?,?,?,?)")) {
            statement.setString(1, write.eventId().toString()); statement.setString(2, write.roundId().toString());
            statement.setString(3, write.playerId().toString()); statement.setBytes(4, payload); statement.setBytes(5, WriteDigest.payload(payload));
            statement.executeUpdate();
        }
        for (String id : write.completedAdvancementIds()) {
            try (var statement = connection.prepareStatement("INSERT OR IGNORE INTO round_advancements VALUES (?,?,?,?)")) {
                statement.setString(1, write.roundId().toString()); statement.setString(2, write.playerId().toString());
                statement.setString(3, id); statement.setString(4, write.eventId().toString()); statement.executeUpdate();
            }
        }
        try (var statement = connection.prepareStatement("INSERT OR IGNORE INTO advancement_sets VALUES (?,?,?,?)")) {
            statement.setString(1, write.roundId().toString()); statement.setString(2, write.playerId().toString());
            statement.setString(3, write.advancementSetFingerprint()); statement.setString(4, write.eventId().toString()); statement.executeUpdate();
        }
        var fingerprints = new HashSet<>(before.advancementSetFingerprints()); fingerprints.add(write.advancementSetFingerprint());
        Long firstEnd = before.firstEndNanos() != null ? before.firstEndNanos() : write.enteredEnd() ? write.challengeNanos() : null;
        int count;
        try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM round_advancements WHERE round_id=? AND player_id=?")) {
            statement.setString(1, write.roundId().toString()); statement.setString(2, write.playerId().toString());
            try (var rows = statement.executeQuery()) { rows.next(); count = rows.getInt(1); }
        }
        saveParticipant(write.roundId(), before.withProgress(count, firstEnd, fingerprints), player.lifeSequence());
        return CommitResult.APPLIED;
    }

    Optional<RoundHistory> history(UUID roundId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT * FROM history_rounds WHERE round_id=?")) {
            statement.setString(1, roundId.toString()); try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(history(rows)) : Optional.empty(); }
        }
    }
    List<RoundHistory> histories(Span span, int limit, int offset) throws SQLException {
        bounds(limit, offset); var result = new ArrayList<RoundHistory>();
        try (var statement = connection.prepareStatement("SELECT * FROM history_rounds WHERE" + IN_SPAN + "ORDER BY round_sequence DESC LIMIT ? OFFSET ?")) {
            int index = bind(statement, 1, span); statement.setInt(index, limit); statement.setInt(index + 1, offset);
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(history(rows)); }
        }
        return List.copyOf(result);
    }
    /** Which settled round {@link #bySequence} finds relative to a sequence: that one, the nearest before it, or the nearest after it. */
    enum SequenceMatch {
        AT("=?"), BEFORE("<? ORDER BY round_sequence DESC LIMIT 1"), AFTER(">? ORDER BY round_sequence LIMIT 1");
        private final String clause;
        SequenceMatch(String clause) { this.clause = clause; }
    }
    Optional<RoundHistory> bySequence(long sequence, SequenceMatch match) throws SQLException { return bySequence(sequence, match, Span.ALL); }
    /** As {@link #bySequence(long, SequenceMatch)}, finding only rounds within {@code span}. */
    Optional<RoundHistory> bySequence(long sequence, SequenceMatch match, Span span) throws SQLException {
        if (sequence < 1) throw new IllegalArgumentException("Invalid sequence");
        try (var statement = connection.prepareStatement("SELECT * FROM history_rounds WHERE" + IN_SPAN + "AND round_sequence" + match.clause)) {
            int index = bind(statement, 1, span); statement.setLong(index, sequence);
            try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(history(rows)) : Optional.empty(); }
        }
    }
    List<ParticipantRecord> participants(UUID roundId, int limit, int offset) throws SQLException {
        bounds(limit, offset); var result = new ArrayList<ParticipantRecord>();
        try (var statement = connection.prepareStatement("SELECT * FROM participant_records WHERE round_id=? ORDER BY player_id LIMIT ? OFFSET ?")) {
            statement.setString(1, roundId.toString()); statement.setInt(2, limit); statement.setInt(3, offset);
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(participant(rows)); }
        }
        return List.copyOf(result);
    }
    long participantCount(UUID roundId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM participant_records WHERE round_id=?")) {
            statement.setString(1, roundId.toString()); try (var rows = statement.executeQuery()) { rows.next(); return rows.getLong(1); }
        }
    }
    long endCount(UUID roundId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM participant_records WHERE round_id=? AND first_end_nanos IS NOT NULL")) {
            statement.setString(1, roundId.toString()); try (var rows = statement.executeQuery()) { rows.next(); return rows.getLong(1); }
        }
    }
    /**
     * Schema 7: the ledger records automatic report copies only, one per player, round and edition. A claim of the first
     * volume carries over as that edition's claim; the other volumes (and the desk's copies recorded among them) go.
     */
    /**
     * Schema 6 → 7: the ledger becomes automatic reports only, keyed by edition. Volume 1 rows carry over as the round's
     * automatic report, other volumes are dropped. Schema 6 wrote volume 1 rows for a desk's first claim as well, and a row
     * does not say which delivery made it, so a delivered volume 1 row counts as the automatic report already delivered:
     * a player who only took volume 1 from the desk misses that round's automatic report. Accepted while there are no real
     * users. An undelivered row keeps its operation ({@code HistoryBookService.automaticOperationId}), so a book that reached
     * an inventory but was never acknowledged is found again on retry.
     */
    void migrateBookLedger() throws SQLException {
        var kept = new ArrayList<BookClaim>();
        try (var sql = connection.createStatement(); var rows = sql.executeQuery("SELECT * FROM book_deliveries")) {
            while (rows.next()) {
                var player = UUID.fromString(rows.getString("player_id")); var round = UUID.fromString(rows.getString("round_id"));
                int edition = rows.getInt("edition"), volume = rows.getInt("volume"); boolean delivered = rows.getBoolean("delivered");
                digest(RecordEncoding.volumeClaimDigest(player, round, edition, volume, delivered), rows.getBytes("claim_digest"), "Book claim");
                if (volume == 1) kept.add(new BookClaim(player, round, edition, delivered));
            }
        }
        try (var sql = connection.createStatement()) {
            sql.execute("DROP TABLE book_deliveries");
            sql.execute(BOOK_LEDGER);
        }
        for (var claim : kept) insertClaim(claim);
        try (var sql = connection.createStatement()) { sql.execute("PRAGMA user_version=7"); }
    }
    private static final String BOOK_LEDGER = """
        CREATE TABLE book_deliveries (
          player_id TEXT NOT NULL,round_id TEXT NOT NULL REFERENCES history_rounds(round_id),
          edition INTEGER NOT NULL,delivered INTEGER NOT NULL CHECK(delivered IN (0,1)),
          claim_digest BLOB NOT NULL CHECK(length(claim_digest)=32), PRIMARY KEY(player_id,round_id,edition))
        """;

    /**
     * The claim of {@code round}'s {@code edition}, created when missing; empty when an owner's revision has made that
     * edition stale since the caller read it. That race is ordinary (the next attempt claims the new edition), so it is
     * an answer, not an error a durable caller would take for a storage failure.
     */
    Optional<BookClaim> ensureClaim(UUID player, UUID round, int edition) throws SQLException {
        var key = new BookClaim(player, round, edition, false);
        var source = history(round).orElseThrow(() -> new IllegalArgumentException("Books require a completed history round"));
        if (source.edition() != edition) return Optional.empty();
        if (claim(player, round, edition).isEmpty()) insertClaim(key);
        return claim(player, round, edition);
    }
    private void insertClaim(BookClaim claim) throws SQLException {
        try (var statement = connection.prepareStatement("INSERT INTO book_deliveries VALUES (?,?,?,?,?)")) {
            statement.setString(1, claim.playerId().toString()); statement.setString(2, claim.roundId().toString());
            statement.setInt(3, claim.edition()); statement.setBoolean(4, claim.delivered());
            statement.setBytes(5, RecordEncoding.claimDigest(claim.playerId(), claim.roundId(), claim.edition(), claim.delivered()));
            statement.executeUpdate();
        }
    }
    Optional<BookClaim> latestClaim(UUID player) throws SQLException {
        try (var statement = connection.prepareStatement("""
            SELECT delivery.* FROM book_deliveries delivery JOIN history_rounds history USING(round_id)
            WHERE delivery.player_id=? ORDER BY history.round_sequence DESC,delivery.edition DESC LIMIT 1
            """)) {
            statement.setString(1, player.toString()); try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(claim(rows)) : Optional.empty(); }
        }
    }
    boolean deliver(UUID player, UUID round, int edition) throws SQLException {
        var current = claim(player, round, edition);
        if (current.isEmpty()) return false; if (current.orElseThrow().delivered()) return true;
        try (var statement = connection.prepareStatement("UPDATE book_deliveries SET delivered=1,claim_digest=? WHERE player_id=? AND round_id=? AND edition=? AND delivered=0")) {
            statement.setBytes(1, RecordEncoding.claimDigest(player, round, edition, true));
            statement.setString(2, player.toString()); statement.setString(3, round.toString()); statement.setInt(4, edition);
            return statement.executeUpdate() == 1;
        }
    }
    private Optional<BookClaim> claim(UUID player, UUID round, int edition) throws SQLException {
        new BookClaim(player, round, edition, false);
        try (var statement = connection.prepareStatement("SELECT * FROM book_deliveries WHERE player_id=? AND round_id=? AND edition=?")) {
            statement.setString(1, player.toString()); statement.setString(2, round.toString()); statement.setInt(3, edition);
            try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(claim(rows)) : Optional.empty(); }
        }
    }
    private static BookClaim claim(ResultSet rows) throws SQLException {
        var value = new BookClaim(UUID.fromString(rows.getString("player_id")), UUID.fromString(rows.getString("round_id")),
                rows.getInt("edition"), rows.getBoolean("delivered"));
        digest(RecordEncoding.claimDigest(value.playerId(), value.roundId(), value.edition(), value.delivered()), rows.getBytes("claim_digest"), "Book claim");
        return value;
    }
    private RoundHistory history(ResultSet rows) throws SQLException {
        byte[] payload = rows.getBytes("payload"); boolean trusted = rows.getBoolean("trusted_winner");
        long edition = rows.getLong("edition"); boolean voided = rows.getBoolean("voided");
        // The corrected flag is not digested: verifying the projection replays every revision and checks it there.
        boolean corrected = rows.getBoolean("corrected");
        try { digest(RecordEncoding.historyDigest(payload, trusted, edition, voided), rows.getBytes("payload_digest"), "History"); }
        catch (IllegalArgumentException invalid) { throw new SQLException("Invalid voided history", invalid); }
        RoundSnapshot snapshot;
        try { snapshot = RoundSnapshotCodec.decode(payload); } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid history snapshot", invalid); }
        if (snapshot.result() == null || !snapshot.roundId().toString().equals(rows.getString("round_id"))
                || snapshot.sequence() != rows.getLong("round_sequence")
                || snapshot.challengeMillis() != rows.getLong("challenge_millis")
                || !Objects.equals(Objects.toString(winner(snapshot, trusted, voided), null), rows.getString("winner_id"))) {
            throw new SQLException("History index tags do not match");
        }
        RoundHistory value;
        try {
            value = new RoundHistory(snapshot.roundId(), snapshot.sequence(), snapshot.seed(), snapshot.rules(), snapshot.result(),
                    snapshot.challengeNanos(), snapshot.timingUncertain(), trusted, edition, fingerprints(snapshot.roundId()), voided, corrected);
        } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid history projection", invalid); }
        if (value.leaderboardEligible() != rows.getBoolean("eligible")) throw new SQLException("History eligibility does not match");
        return value;
    }
    private Set<String> fingerprints(UUID round) throws SQLException {
        var result = new HashSet<String>();
        try (var statement = connection.prepareStatement("""
            SELECT sets.*,event.payload,event.write_digest,event.round_id AS owning_round,event.player_id AS owning_player
            FROM advancement_sets sets LEFT JOIN progress_events event USING(event_id) WHERE sets.round_id=?
            GROUP BY sets.fingerprint LIMIT 65
            """)) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    byte[] payload = rows.getBytes("payload"); digest(WriteDigest.payload(payload), rows.getBytes("write_digest"), "Advancement set event");
                    ProgressWrite write;
                    try { write = RecordEncoding.progress(payload); } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid progress event", invalid); }
                    if (!write.roundId().equals(round) || !write.playerId().toString().equals(rows.getString("player_id"))
                            || !write.eventId().toString().equals(rows.getString("event_id"))
                            || !round.toString().equals(rows.getString("owning_round"))
                            || !write.playerId().toString().equals(rows.getString("owning_player"))
                            || !write.advancementSetFingerprint().equals(rows.getString("fingerprint"))) throw new SQLException("Advancement set owner mismatch");
                    result.add(write.advancementSetFingerprint());
                    if (result.size() > 64) throw new SQLException("Advancement set count exceeds per-round query budget");
                }
            }
        }
        return Set.copyOf(result);
    }
    void verifyProgress(UUID eventId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT * FROM progress_events WHERE event_id=?")) {
            statement.setString(1, eventId.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new SQLException("Progress event is missing");
                byte[] payload = rows.getBytes("payload");
                digest(WriteDigest.payload(payload), rows.getBytes("write_digest"), "Progress event");
                ProgressWrite write;
                try { write = RecordEncoding.progress(payload); } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid progress event", invalid); }
                if (!write.eventId().equals(eventId) || !write.roundId().toString().equals(rows.getString("round_id"))
                        || !write.playerId().toString().equals(rows.getString("player_id"))) throw new SQLException("Progress event owner mismatch");
            }
        }
    }
    List<String> advancementIds(UUID round, UUID player, int limit, int offset) throws SQLException {
        bounds(limit, offset); var result = new ArrayList<String>();
        try (var statement = connection.prepareStatement("""
            SELECT fact.*,event.payload,event.write_digest,event.round_id AS owning_round,event.player_id AS owning_player FROM round_advancements fact
            LEFT JOIN progress_events event USING(event_id)
            WHERE fact.round_id=? AND fact.player_id=? ORDER BY advancement_id LIMIT ? OFFSET ?
            """)) {
            statement.setString(1, round.toString()); statement.setString(2, player.toString());
            statement.setInt(3, limit); statement.setInt(4, offset);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    byte[] payload = rows.getBytes("payload"); digest(WriteDigest.payload(payload), rows.getBytes("write_digest"), "Advancement event");
                    ProgressWrite write;
                    try { write = RecordEncoding.progress(payload); } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid progress event", invalid); }
                    String id = rows.getString("advancement_id");
                    if (!write.roundId().equals(round) || !write.playerId().equals(player)
                            || !write.eventId().toString().equals(rows.getString("event_id")) || !write.completedAdvancementIds().contains(id)
                            || !round.toString().equals(rows.getString("owning_round")) || !player.toString().equals(rows.getString("owning_player"))) {
                        throw new SQLException("Advancement owner mismatch");
                    }
                    result.add(id);
                }
            }
        }
        return List.copyOf(result);
    }
    Optional<ParticipantRecord> participant(UUID round, UUID player) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT * FROM participant_records WHERE round_id=? AND player_id=?")) {
            statement.setString(1, round.toString()); statement.setString(2, player.toString());
            try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(participant(rows)) : Optional.empty(); }
        }
    }
    private static ParticipantRecord participant(ResultSet rows) throws SQLException {
        byte[] payload = rows.getBytes("payload");
        digest(RecordEncoding.participantDigest(UUID.fromString(rows.getString("round_id")), rows.getInt("life_sequence"), payload), rows.getBytes("payload_digest"), "Participant");
        try {
            var value = RecordEncoding.participant(payload);
            if (!value.playerId().toString().equals(rows.getString("player_id"))) throw new SQLException("Participant owner mismatch");
            Object firstEnd = rows.getObject("first_end_nanos");
            if (value.firstEndNanos() == null ? firstEnd != null : !(firstEnd instanceof Number number) || number.longValue() != value.firstEndNanos()) {
                throw new SQLException("Participant END index mismatch");
            }
            return value;
        } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid participant payload", invalid); }
    }
    private int participantLife(UUID round, UUID player) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT life_sequence FROM participant_records WHERE round_id=? AND player_id=?")) {
            statement.setString(1, round.toString()); statement.setString(2, player.toString());
            try (var rows = statement.executeQuery()) { return rows.next() ? rows.getInt(1) : 0; }
        }
    }
    private void saveParticipant(UUID round, ParticipantRecord value, int lifeSequence) throws SQLException {
        byte[] payload = RecordEncoding.participant(value);
        try (var statement = connection.prepareStatement("""
            INSERT INTO participant_records VALUES (?,?,?,?,?,?) ON CONFLICT(round_id,player_id) DO UPDATE SET
            life_sequence=excluded.life_sequence,first_end_nanos=excluded.first_end_nanos,payload=excluded.payload,payload_digest=excluded.payload_digest
            """)) {
            statement.setString(1, round.toString()); statement.setString(2, value.playerId().toString()); statement.setInt(3, lifeSequence);
            statement.setObject(4, value.firstEndNanos()); statement.setBytes(5, payload);
            statement.setBytes(6, RecordEncoding.participantDigest(round, lifeSequence, payload)); statement.executeUpdate();
        }
    }
    /**
     * Each player's best eligible clear of one season, ranked by milliseconds: equal times share a rank and the next one
     * skips. Its first two parameters are the season's {@link Span}.
     */
    private static final String BOARD = """
        WITH best AS (SELECT round_id,winner_id,challenge_millis,round_sequence,
            ROW_NUMBER() OVER(PARTITION BY winner_id ORDER BY challenge_millis,round_sequence) AS pick
            FROM history_rounds WHERE eligible=1 AND round_sequence>=? AND round_sequence<?),
        board AS (SELECT round_id,winner_id,challenge_millis,round_sequence,
            RANK() OVER(ORDER BY challenge_millis) AS placement FROM best WHERE pick=1)
        """;

    List<LeaderboardEntry> leaderboard(Span span, int limit, int offset) throws SQLException {
        bounds(limit, offset); var result = new ArrayList<LeaderboardEntry>();
        try (var statement = connection.prepareStatement(BOARD + """
            SELECT history.*,board.placement FROM board JOIN history_rounds history USING(round_id)
            ORDER BY board.challenge_millis,board.round_sequence LIMIT ? OFFSET ?
            """)) {
            int index = bind(statement, 1, span); statement.setInt(index, limit); statement.setInt(index + 1, offset);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    RoundHistory value = history(rows);
                    var winner = participant(value.roundId(), value.result().winner()).orElseThrow(() -> new SQLException("Winner record is missing"));
                    result.add(new LeaderboardEntry(rows.getInt("placement"), winner.playerId(), winner.playerName(), winner.skin(), value));
                }
            }
        }
        return List.copyOf(result);
    }
    long leaderboardSize(Span span) throws SQLException {
        return count("SELECT COUNT(DISTINCT winner_id) FROM history_rounds WHERE eligible=1 AND" + IN_SPAN, span, null);
    }
    Optional<Integer> rank(Span span, UUID player) throws SQLException {
        try (var statement = connection.prepareStatement(BOARD + "SELECT placement FROM board WHERE winner_id=?")) {
            int index = bind(statement, 1, span); statement.setString(index, player.toString());
            try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(rows.getInt(1)) : Optional.empty(); }
        }
    }
    Optional<RoundHistory> personalBest(Span span, UUID player) throws SQLException {
        return one("SELECT * FROM history_rounds WHERE" + IN_SPAN + "AND eligible=1 AND winner_id=? ORDER BY challenge_millis,round_sequence LIMIT 1", span, player);
    }
    /**
     * What {@code round}'s clear did to the records when it was played ({@link RecordBreak#judge}): compared with the
     * server's and its winner's fastest eligible clears of earlier rounds (by sequence) of its own season ({@code span})
     * only, so later rounds never take it away and a season's first clear is its first record.
     */
    RecordBreak recordBreak(RoundHistory round, Span span) throws SQLException {
        if (!round.leaderboardEligible()) return RecordBreak.NONE;
        return RecordBreak.judge(true, round.challengeMillis(), fastestBefore(span, round.sequence(), null),
                fastestBefore(span, round.sequence(), round.result().winner()));
    }
    /** The fastest eligible clear within {@code span} of a round before {@code sequence}, of {@code winner}'s when given. */
    OptionalLong fastestBefore(Span span, long sequence, UUID winner) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT MIN(challenge_millis) FROM history_rounds WHERE eligible=1 AND"
                + IN_SPAN + "AND round_sequence<?" + (winner == null ? "" : " AND winner_id=?"))) {
            int index = bind(statement, 1, span); statement.setLong(index, sequence);
            if (winner != null) statement.setString(index + 1, winner.toString());
            try (var rows = statement.executeQuery()) {
                rows.next();
                long fastest = rows.getLong(1);
                return rows.wasNull() ? OptionalLong.empty() : OptionalLong.of(fastest);
            }
        }
    }

    // ---- Crown ceremonies: the camp's coronation of each champion, played once per round and player ----

    /** Schema 8: the ledger of crown ceremonies already played in camp. */
    void migrateCrownCeremonies() throws SQLException {
        try (var sql = connection.createStatement()) {
            sql.execute("""
                CREATE TABLE IF NOT EXISTS crown_ceremonies (
                  round_id TEXT NOT NULL REFERENCES history_rounds(round_id), player_id TEXT NOT NULL,
                  played_at_millis INTEGER NOT NULL, PRIMARY KEY(round_id,player_id))
                """);
            sql.execute("PRAGMA user_version=8");
        }
    }
    boolean crownCeremonyPlayed(UUID round, UUID player) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT 1 FROM crown_ceremonies WHERE round_id=? AND player_id=?")) {
            statement.setString(1, round.toString()); statement.setString(2, player.toString());
            try (var rows = statement.executeQuery()) { return rows.next(); }
        }
    }
    /** Records the ceremony; false when it was already recorded. The round must be settled. */
    boolean recordCrownCeremony(UUID round, UUID player, long playedAtMillis) throws SQLException {
        try (var statement = connection.prepareStatement("INSERT INTO crown_ceremonies VALUES (?,?,?) ON CONFLICT(round_id,player_id) DO NOTHING")) {
            statement.setString(1, round.toString()); statement.setString(2, player.toString()); statement.setLong(3, playedAtMillis);
            return statement.executeUpdate() == 1;
        }
    }
    Optional<RoundHistory> latestCrowned(Span span) throws SQLException {
        return one("SELECT * FROM history_rounds WHERE" + IN_SPAN + "AND winner_id IS NOT NULL ORDER BY round_sequence DESC LIMIT 1", span, null);
    }
    /** Settled rounds within {@code span} after {@code sequence}. */
    long settledAfter(Span span, long sequence) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM history_rounds WHERE" + IN_SPAN + "AND round_sequence>?")) {
            int index = bind(statement, 1, span); statement.setLong(index, sequence);
            try (var rows = statement.executeQuery()) { rows.next(); return rows.getLong(1); }
        }
    }
    long championships(Span span, UUID player) throws SQLException {
        return count("SELECT COUNT(*) FROM history_rounds WHERE" + IN_SPAN + "AND winner_id=?", span, player);
    }
    /** Each established winner's championship count; the same definition as {@link #championships}, for every winner at once. */
    Map<UUID, Long> allChampionships(Span span) throws SQLException {
        var result = new HashMap<UUID, Long>();
        try (var statement = connection.prepareStatement("SELECT winner_id,COUNT(*) FROM history_rounds WHERE" + IN_SPAN
                + "AND winner_id IS NOT NULL GROUP BY winner_id")) {
            bind(statement, 1, span);
            try (var rows = statement.executeQuery()) { while (rows.next()) result.put(UUID.fromString(rows.getString(1)), rows.getLong(2)); }
        }
        return result;
    }
    /** Everyone sharing first place on the board: ties share rank 1. */
    Set<UUID> recordHolders(Span span) throws SQLException {
        var result = new HashSet<UUID>();
        try (var statement = connection.prepareStatement(BOARD + "SELECT winner_id FROM board WHERE placement=1")) {
            bind(statement, 1, span);
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(UUID.fromString(rows.getString(1))); }
        }
        return result;
    }
    /** Whether any round from {@code sequence} on has settled. */
    boolean settledFrom(long sequence) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT 1 FROM history_rounds WHERE round_sequence>=? LIMIT 1")) {
            statement.setLong(1, sequence); try (var rows = statement.executeQuery()) { return rows.next(); }
        }
    }

    // ---- Seasons: every season after the first, each started by an audited administrator operation ----

    /** Schema 9: the seasons an administrator started; the first season has no row. Safe to repeat. */
    void migrateSeasons() throws SQLException {
        try (var sql = connection.createStatement()) {
            sql.execute("""
                CREATE TABLE IF NOT EXISTS seasons (
                  number INTEGER PRIMARY KEY, first_sequence INTEGER NOT NULL UNIQUE,
                  started_at_epoch_millis INTEGER NOT NULL,
                  operation_id TEXT NOT NULL REFERENCES admin_audits(operation_id))
                """);
        }
    }
    /** Every season by number, the implicit first included; each started season checked against its owning audit. */
    List<Season> seasons() throws SQLException {
        var result = new ArrayList<Season>(); result.add(Season.FIRST);
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
            SELECT seasons.*,audits.occurred_at_epoch_millis,audits.write_digest,audits.operation_id AS audit_operation
            FROM seasons LEFT JOIN admin_audits audits USING(operation_id) ORDER BY number
            """)) {
            while (rows.next()) {
                Season season;
                try {
                    season = new Season(rows.getInt("number"), rows.getLong("first_sequence"), rows.getLong("started_at_epoch_millis"));
                } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid season", invalid); }
                var previous = result.getLast();
                String operation = rows.getString("operation_id");
                if (season.number() != previous.number() + 1 || season.firstSequence() <= previous.firstSequence()
                        || rows.getString("audit_operation") == null
                        || season.startedAtEpochMillis() != rows.getLong("occurred_at_epoch_millis")) {
                    throw new SQLException("Season " + season.number() + " does not follow its predecessor or its audit");
                }
                digest(WriteDigest.payload(RecordEncoding.season(season.firstSequence(), UUID.fromString(operation))),
                        rows.getBytes("write_digest"), "Season audit owner");
                result.add(season);
            }
        }
        return List.copyOf(result);
    }
    /** The season started by {@code operationId}, if one was. */
    Optional<Season> seasonStartedBy(UUID operationId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT number FROM seasons WHERE operation_id=?")) {
            statement.setString(1, operationId.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                int number = rows.getInt(1);
                return seasons().stream().filter(season -> season.number() == number).findFirst();
            }
        }
    }
    void insertSeason(Season season, UUID operationId) throws SQLException {
        try (var statement = connection.prepareStatement("INSERT INTO seasons VALUES (?,?,?,?)")) {
            statement.setInt(1, season.number()); statement.setLong(2, season.firstSequence());
            statement.setLong(3, season.startedAtEpochMillis()); statement.setString(4, operationId.toString());
            statement.executeUpdate();
        }
    }
    /** The rounds of {@code season}, given every season in order. */
    static Span span(List<Season> seasons, int season) {
        for (int index = 0; index < seasons.size(); index++) {
            if (seasons.get(index).number() != season) continue;
            long end = index + 1 < seasons.size() ? seasons.get(index + 1).firstSequence() : Long.MAX_VALUE;
            return new Span(seasons.get(index).firstSequence(), end);
        }
        throw new IllegalArgumentException("No such season: " + season);
    }
    /** The season {@code sequence} belongs to: the latest one starting at or before it. */
    static Season seasonOf(List<Season> seasons, long sequence) {
        if (sequence < 1) throw new IllegalArgumentException("Invalid sequence");
        Season found = seasons.getFirst();
        for (var season : seasons) if (season.firstSequence() <= sequence) found = season;
        return found;
    }
    Optional<String> hardrushVersion(UUID round) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT hardrush_version FROM history_rounds WHERE round_id=?")) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) { return rows.next() ? Optional.ofNullable(rows.getString(1)) : Optional.empty(); }
        }
    }
    /** Every record of one round, for judgements over the whole roster; a round holds at most the snapshot's participants. */
    List<ParticipantRecord> allParticipants(UUID round) throws SQLException {
        var result = new ArrayList<ParticipantRecord>();
        try (var statement = connection.prepareStatement("SELECT * FROM participant_records WHERE round_id=? ORDER BY player_id")) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(participant(rows)); }
        }
        return List.copyOf(result);
    }
    /** One player's records of settled rounds within {@code span}, the latest first. */
    List<ParticipantRecord> settledRecords(Span span, UUID player) throws SQLException {
        var result = new ArrayList<ParticipantRecord>();
        try (var statement = connection.prepareStatement("""
            SELECT participant.* FROM participant_records participant JOIN history_rounds history USING(round_id)
            WHERE participant.player_id=? AND history.round_sequence>=? AND history.round_sequence<?
            ORDER BY history.round_sequence DESC
            """)) {
            statement.setString(1, player.toString()); bind(statement, 2, span);
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(participant(rows)); }
        }
        return List.copyOf(result);
    }
    void saveFinisher(UUID round, FinisherLook look) throws SQLException {
        byte[] payload = RecordEncoding.finisher(round, look);
        try (var statement = connection.prepareStatement("INSERT INTO round_finishers VALUES (?,?,?,?)")) {
            statement.setString(1, round.toString()); statement.setString(2, look.playerId().toString());
            statement.setBytes(3, payload); statement.setBytes(4, WriteDigest.payload(payload)); statement.executeUpdate();
        }
    }
    Optional<FinisherLook> finisher(UUID round) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT * FROM round_finishers WHERE round_id=?")) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                byte[] payload = rows.getBytes("payload");
                digest(WriteDigest.payload(payload), rows.getBytes("payload_digest"), "Finisher look");
                RecordEncoding.Finisher value;
                try { value = RecordEncoding.finisher(payload); } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid finisher look", invalid); }
                if (!value.roundId().equals(round) || !value.look().playerId().toString().equals(rows.getString("player_id"))) {
                    throw new SQLException("Finisher look owner mismatch");
                }
                return Optional.of(value.look());
            }
        }
    }
    /** {@code sql}'s first two parameters are {@code span}, then {@code player} when given. */
    private Optional<RoundHistory> one(String sql, Span span, UUID player) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            int index = bind(statement, 1, span);
            if (player != null) statement.setString(index, player.toString());
            try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(history(rows)) : Optional.empty(); }
        }
    }
    private long count(String sql, Span span, UUID player) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            int index = bind(statement, 1, span);
            if (player != null) statement.setString(index, player.toString());
            try (var rows = statement.executeQuery()) { rows.next(); return rows.getLong(1); }
        }
    }
    static void bounds(int limit, int offset) {
        if (limit < 1 || limit > 1000 || offset < 0 || offset > 1_000_000) throw new IllegalArgumentException("Query requires limit 1..1000 and offset 0..1000000");
    }
    private static void digest(byte[] actual, byte[] expected, String subject) throws SQLException {
        if (expected == null || expected.length != 32 || !MessageDigest.isEqual(actual, expected)) throw new SQLException(subject + " digest mismatch");
    }
}
