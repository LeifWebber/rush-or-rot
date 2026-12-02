package dev.hardrush.persistence;

import dev.hardrush.core.combat.CombatEvent;
import dev.hardrush.core.combat.CombatEventCodec;
import dev.hardrush.core.record.*;
import dev.hardrush.core.round.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;

/** Derived indexes and durable observations; every mutation shares the owning store transaction. */
final class SqliteRecordIndex {
    /** Record tables in dependency order, children first; schema 6 drops and rebuilds them without backfilling. */
    static final List<String> TABLES = List.of("round_advancements", "advancement_sets", "progress_events", "book_deliveries",
            "monster_kill_marks", "participant_profiles", "round_winner_looks", "participant_records", "history_rounds");
    private final Connection connection;
    private final String hardrushVersion;
    SqliteRecordIndex(Connection connection, String hardrushVersion) {
        this.connection = connection; this.hardrushVersion = hardrushVersion;
    }

    /** Creates the schema 6 record tables; the caller has dropped any earlier ones. */
    void create() throws SQLException {
        try (var sql = connection.createStatement()) {
            sql.execute("""
                CREATE TABLE history_rounds (
                  round_id TEXT PRIMARY KEY REFERENCES round_snapshots(round_id),
                  round_sequence INTEGER NOT NULL UNIQUE,
                  challenge_millis INTEGER NOT NULL, eligible INTEGER NOT NULL CHECK(eligible IN (0,1)),
                  trusted_winner INTEGER NOT NULL CHECK(trusted_winner IN (0,1)),
                  credited_winner INTEGER NOT NULL CHECK(credited_winner IN (0,1)),
                  winner_id TEXT, hardrush_version TEXT NOT NULL CHECK(length(hardrush_version)<=128),
                  edition INTEGER NOT NULL DEFAULT 1 CHECK(edition BETWEEN 1 AND 1001),
                  payload BLOB NOT NULL, payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32),
                  CHECK(eligible=0 OR winner_id IS NOT NULL), CHECK(credited_winner=0 OR winner_id IS NOT NULL))
                """);
            sql.execute("CREATE INDEX history_fastest ON history_rounds(eligible,winner_id,challenge_millis,round_sequence)");
            sql.execute("CREATE INDEX history_credited ON history_rounds(credited_winner,winner_id,round_sequence)");
            sql.execute("""
                CREATE TABLE participant_records (
                  round_id TEXT NOT NULL REFERENCES round_snapshots(round_id), player_id TEXT NOT NULL,
                  life_sequence INTEGER NOT NULL, first_end_nanos INTEGER, payload BLOB NOT NULL,
                  payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32),
                  dragon_damage REAL NOT NULL DEFAULT 0 CHECK(dragon_damage>=0), dragon_damage_reached INTEGER,
                  monster_kills INTEGER NOT NULL DEFAULT 0 CHECK(monster_kills>=0), monster_kills_reached INTEGER,
                  revival_reached INTEGER, PRIMARY KEY(round_id,player_id))
                """);
            sql.execute("CREATE INDEX participant_end_entries ON participant_records(round_id,first_end_nanos)");
            sql.execute("CREATE INDEX participant_by_player ON participant_records(player_id,round_id)");
            sql.execute("""
                CREATE TABLE progress_events (
                  sequence INTEGER PRIMARY KEY AUTOINCREMENT,event_id TEXT NOT NULL UNIQUE,
                  round_id TEXT NOT NULL REFERENCES round_snapshots(round_id),player_id TEXT NOT NULL,
                  payload BLOB NOT NULL,write_digest BLOB NOT NULL CHECK(length(write_digest)=32))
                """);
            sql.execute("""
                CREATE TABLE round_advancements (
                  round_id TEXT NOT NULL,player_id TEXT NOT NULL,advancement_id TEXT NOT NULL,
                  event_id TEXT NOT NULL REFERENCES progress_events(event_id),
                  PRIMARY KEY(round_id,player_id,advancement_id),
                  FOREIGN KEY(round_id,player_id) REFERENCES participant_records(round_id,player_id))
                """);
            sql.execute("""
                CREATE TABLE advancement_sets (
                  round_id TEXT NOT NULL,player_id TEXT NOT NULL,fingerprint TEXT NOT NULL,
                  event_id TEXT NOT NULL REFERENCES progress_events(event_id),
                  PRIMARY KEY(round_id,player_id,fingerprint),
                  FOREIGN KEY(round_id,player_id) REFERENCES participant_records(round_id,player_id))
                """);
            sql.execute("""
                CREATE TABLE book_deliveries (
                  player_id TEXT NOT NULL,round_id TEXT NOT NULL REFERENCES history_rounds(round_id),
                  edition INTEGER NOT NULL,volume INTEGER NOT NULL,delivered INTEGER NOT NULL CHECK(delivered IN (0,1)),
                  claim_digest BLOB NOT NULL CHECK(length(claim_digest)=32), PRIMARY KEY(player_id,round_id,edition,volume))
                """);
            sql.execute("CREATE INDEX advancement_fingerprint_lookup ON advancement_sets(round_id,fingerprint)");
            // A monster's lethal hit on a victim the committed round still knew as an active human (see markMonsterKill).
            sql.execute("""
                CREATE TABLE monster_kill_marks (
                  event_id TEXT PRIMARY KEY REFERENCES evidence_events(event_id),
                  round_id TEXT NOT NULL REFERENCES round_snapshots(round_id),
                  actor_id TEXT NOT NULL, victim_id TEXT NOT NULL)
                """);
            sql.execute("CREATE INDEX monster_kills_by_round ON monster_kill_marks(round_id,actor_id)");
            sql.execute("""
                CREATE TABLE participant_profiles (
                  round_id TEXT NOT NULL REFERENCES round_snapshots(round_id), player_id TEXT NOT NULL,
                  skin_value TEXT, skin_signature TEXT, PRIMARY KEY(round_id,player_id),
                  CHECK(skin_value IS NOT NULL OR skin_signature IS NULL))
                """);
            sql.execute("CREATE INDEX participant_profiles_by_player ON participant_profiles(player_id)");
            sql.execute("""
                CREATE TABLE round_winner_looks (
                  round_id TEXT PRIMARY KEY REFERENCES round_snapshots(round_id),
                  player_id TEXT NOT NULL, payload TEXT NOT NULL)
                """);
        }
    }

    /**
     * Updates participant observations and, on the round's first result-bearing write ({@code mayRecordHistory}),
     * freezes them together with the settled history row and the per-participant evidence totals.
     */
    void index(SnapshotWrite write, boolean trustedWinner, boolean mayRecordHistory) throws SQLException {
        RoundSnapshot snapshot;
        try { snapshot = RoundSnapshotCodec.decode(write.payload()); }
        catch (IllegalArgumentException opaqueLegacySnapshot) { return; }
        if (!snapshot.roundId().equals(write.roundId()) || snapshot.version() != write.newVersion()) {
            throw new IllegalArgumentException("Record snapshot tags do not match");
        }
        // The first terminal commit owns immutable participant facts and result data.
        if (history(snapshot.roundId()).isPresent()) return;
        Long revision = snapshotRevision(snapshot.roundId());
        for (Participant participant : snapshot.participants().values()) {
            if (participant.joinedAtChallengeNanos() < 0 || participant.lifeSequence() == 0) continue;
            var before = participant(snapshot.roundId(), participant.id());
            int previousLife = participantLife(snapshot.roundId(), participant.id());
            int deaths = before.map(ParticipantRecord::deathCount).orElse(Math.max(0, participant.lifeSequence() - 1));
            int revivals = before.map(ParticipantRecord::revivalCount).orElse(Math.max(0, participant.lifeSequence() - 1));
            Long revivalReached = before.isEmpty() && revivals > 0 ? revision : null;
            if (before.isPresent()) {
                ParticipantRecord previous = before.orElseThrow();
                if (previous.finalRole() == ParticipantRole.HUMAN_ACTIVE
                        && isDeadHuman(participant.role())) deaths = Math.addExact(deaths, 1);
                if (participant.lifeSequence() > previousLife) {
                    revivals = Math.addExact(revivals, participant.lifeSequence() - previousLife);
                    revivalReached = revision;
                }
            } else if (isDeadHuman(participant.role())) deaths = Math.addExact(deaths, 1);
            var record = new ParticipantRecord(participant.id(), before.map(ParticipantRecord::playerName).orElse(participant.name()),
                    before.map(ParticipantRecord::joinedAtChallengeNanos).orElse(participant.joinedAtChallengeNanos()),
                    participant.humanNanos(), deaths, revivals, before.map(ParticipantRecord::advancementCount).orElse(0),
                    before.map(ParticipantRecord::firstEndNanos).orElse(null), participant.role(),
                    before.map(ParticipantRecord::advancementSetFingerprints).orElse(Set.of()));
            saveParticipant(snapshot.roundId(), record, participant.lifeSequence(), revivalReached);
        }
        if (snapshot.result() != null && mayRecordHistory) {
            freezeEvidenceTotals(snapshot.roundId());
            var result = snapshot.result();
            boolean trusted = trustedWinner && result.winner() != null;
            boolean eligible = trusted && !snapshot.timingUncertain() && result.kind() == RoundResult.Kind.COMPLETED;
            boolean credited = trusted && result.kind() == RoundResult.Kind.COMPLETED;
            try (var statement = connection.prepareStatement("""
                INSERT INTO history_rounds(round_id,round_sequence,challenge_millis,eligible,trusted_winner,credited_winner,
                winner_id,hardrush_version,payload,payload_digest) VALUES (?,?,?,?,?,?,?,?,?,?)
                """)) {
                statement.setString(1, snapshot.roundId().toString()); statement.setLong(2, snapshot.sequence());
                statement.setLong(3, snapshot.challengeMillis()); statement.setBoolean(4, eligible); statement.setBoolean(5, trusted);
                statement.setBoolean(6, credited); statement.setString(7, result.winner() == null ? null : result.winner().toString());
                statement.setString(8, Objects.requireNonNull(hardrushVersion, "A writable store requires its HardRush version"));
                statement.setBytes(9, write.payload());
                statement.setBytes(10, RecordEncoding.historyDigest(write.payload(), trusted)); statement.executeUpdate();
            }
        }
    }

    private Long snapshotRevision(UUID round) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT revision FROM round_snapshots WHERE round_id=?")) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) { return rows.next() ? rows.getLong(1) : null; }
        }
    }

    /**
     * Per-participant evidence totals, read in full from this round's evidence (never through the bounded public
     * evidence query). Damage counts only hits on the first dragon whose attribution is an active human; a round
     * without a first-dragon terminal (failure, abort) has no known first dragon and so no damage. Kills count the
     * marks {@link #markMonsterKill} left. Each {@code *_reached} is the evidence sequence of the last increase.
     */
    private void freezeEvidenceTotals(UUID round) throws SQLException {
        var damage = new HashMap<UUID, Double>(); var damageReached = new HashMap<UUID, Long>();
        UUID dragon = firstDragon(round);
        if (dragon != null) {
            try (var statement = connection.prepareStatement(
                    "SELECT sequence,payload,payload_digest FROM evidence_events WHERE round_id=? AND kind='COMBAT' ORDER BY sequence")) {
                statement.setString(1, round.toString());
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) {
                        byte[] payload = rows.getBytes("payload");
                        digest(WriteDigest.payload(payload), rows.getBytes("payload_digest"), "Combat evidence");
                        CombatEvent event;
                        try { event = CombatEventCodec.decode(payload); } catch (IllegalArgumentException opaque) { continue; }
                        if (!event.victimId().equals(dragon) || event.attribution() != CombatEvent.Attribution.HUMAN
                                || !(event.appliedDamage() > 0)) continue;
                        UUID actor = event.origin().orElseThrow().actor().playerId();
                        damage.merge(actor, (double) event.appliedDamage(), Double::sum);
                        damageReached.put(actor, rows.getLong("sequence"));
                    }
                }
            }
        }
        for (var entry : damage.entrySet()) {
            try (var statement = connection.prepareStatement(
                    "UPDATE participant_records SET dragon_damage=?,dragon_damage_reached=? WHERE round_id=? AND player_id=?")) {
                statement.setDouble(1, entry.getValue()); statement.setLong(2, damageReached.get(entry.getKey()));
                statement.setString(3, round.toString()); statement.setString(4, entry.getKey().toString()); statement.executeUpdate();
            }
        }
        try (var statement = connection.prepareStatement("""
                UPDATE participant_records SET
                  monster_kills=(SELECT COUNT(*) FROM monster_kill_marks marks WHERE marks.round_id=participant_records.round_id
                    AND marks.actor_id=participant_records.player_id),
                  monster_kills_reached=(SELECT MAX(evidence.sequence) FROM monster_kill_marks marks JOIN evidence_events evidence USING(event_id)
                    WHERE marks.round_id=participant_records.round_id AND marks.actor_id=participant_records.player_id)
                WHERE round_id=?
                """)) {
            statement.setString(1, round.toString()); statement.executeUpdate();
        }
    }

    private UUID firstDragon(UUID round) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT first_dragon_id FROM round_terminals WHERE round_id=?")) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) { return rows.next() ? UUID.fromString(rows.getString(1)) : null; }
        }
    }

    /**
     * Called as {@code evidence} is inserted, before any later death batch can commit. The committed round snapshot is
     * then the state the lethal hit landed on, so a victim it lists as an active human was a human when killed. Only a
     * lethal hit whose immutable origin is a deployed monster (attribution MONSTER) on another player counts; pending
     * or stale attribution never does.
     */
    void markMonsterKill(EvidenceWrite evidence, Optional<SnapshotData> committed) throws SQLException {
        if (!"COMBAT".equals(evidence.kind()) || committed.isEmpty()) return;
        CombatEvent event; RoundSnapshot round;
        try { event = CombatEventCodec.decode(evidence.payload()); } catch (IllegalArgumentException opaque) { return; }
        if (!event.lethal() || event.attribution() != CombatEvent.Attribution.MONSTER || !event.roundId().equals(evidence.roundId())) return;
        UUID actor = event.origin().orElseThrow().actor().playerId();
        if (actor.equals(event.victimId())) return;
        try { round = RoundSnapshotCodec.decode(committed.orElseThrow().payload()); } catch (IllegalArgumentException opaque) { return; }
        var victim = round.participants().get(event.victimId());
        if (round.result() != null || victim == null || victim.role() != ParticipantRole.HUMAN_ACTIVE) return;
        try (var statement = connection.prepareStatement("INSERT INTO monster_kill_marks VALUES (?,?,?,?)")) {
            statement.setString(1, evidence.eventId().toString()); statement.setString(2, evidence.roundId().toString());
            statement.setString(3, actor.toString()); statement.setString(4, event.victimId().toString()); statement.executeUpdate();
        }
    }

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
        saveParticipant(write.roundId(), new ParticipantRecord(before.playerId(), before.playerName(), before.joinedAtChallengeNanos(),
                before.humanNanos(), before.deathCount(), before.revivalCount(), count, firstEnd, before.finalRole(), fingerprints), player.lifeSequence(), null);
        return CommitResult.APPLIED;
    }

    Optional<RoundHistory> history(UUID roundId) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT * FROM history_rounds WHERE round_id=?")) {
            statement.setString(1, roundId.toString()); try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(history(rows)) : Optional.empty(); }
        }
    }
    List<RoundHistory> histories(int limit, int offset) throws SQLException {
        bounds(limit, offset); var result = new ArrayList<RoundHistory>();
        try (var statement = connection.prepareStatement("SELECT * FROM history_rounds ORDER BY round_sequence DESC LIMIT ? OFFSET ?")) {
            statement.setInt(1, limit); statement.setInt(2, offset);
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(history(rows)); }
        }
        return List.copyOf(result);
    }
    Optional<RoundHistory> bySequence(long sequence, boolean before) throws SQLException {
        if (sequence < 1) throw new IllegalArgumentException("Invalid sequence");
        try (var statement = connection.prepareStatement("SELECT * FROM history_rounds WHERE round_sequence" + (before ? "<? ORDER BY round_sequence DESC LIMIT 1" : "=?"))) {
            statement.setLong(1, sequence); try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(history(rows)) : Optional.empty(); }
        }
    }
    /** A board entry with the history row it came from, which the store verifies before returning the entry. */
    record Ranked(LeaderboardEntry entry, RoundHistory round) {}

    /**
     * The server-wide fastest board: each winner's fastest eligible round (an earlier round wins a same-millisecond
     * tie), ranked by whole milliseconds with gaps after ties. {@code firstOnly} keeps the record holders.
     */
    List<Ranked> leaderboard(int limit, int offset, boolean firstOnly) throws SQLException {
        bounds(limit, offset); var result = new ArrayList<Ranked>();
        try (var statement = connection.prepareStatement("""
            WITH best AS (
              SELECT round_id,challenge_millis,round_sequence,
                ROW_NUMBER() OVER(PARTITION BY winner_id ORDER BY challenge_millis,round_sequence) AS pick
              FROM history_rounds WHERE eligible=1 AND winner_id IS NOT NULL),
            ranked AS (SELECT round_id,challenge_millis,round_sequence,RANK() OVER(ORDER BY challenge_millis) AS placement
              FROM best WHERE pick=1)
            SELECT history.*,ranked.placement FROM ranked JOIN history_rounds history USING(round_id)
            WHERE ranked.placement=1 OR ?=0 ORDER BY ranked.challenge_millis,ranked.round_sequence LIMIT ? OFFSET ?
            """)) {
            statement.setBoolean(1, firstOnly); statement.setInt(2, limit); statement.setInt(3, offset);
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    RoundHistory value = history(rows);
                    if (!value.leaderboardEligible()) throw new SQLException("Leaderboard row is not eligible");
                    UUID winner = value.result().winner();
                    result.add(new Ranked(new LeaderboardEntry(rows.getInt("placement"), winner, latestName(winner),
                            value.challengeNanos(), value.roundId(), value.sequence()), value));
                }
            }
        }
        return List.copyOf(result);
    }
    long leaderboardSize() throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT COUNT(DISTINCT winner_id) FROM history_rounds WHERE eligible=1 AND winner_id IS NOT NULL");
             var rows = statement.executeQuery()) { rows.next(); return rows.getLong(1); }
    }

    /** The reigning champion with its title round, which the store verifies. */
    record Champion(ChampionRecord champion, RoundHistory round) {}

    /** The winner of the latest credited round; every later settled round counts as one defense. */
    Optional<Champion> currentChampion() throws SQLException {
        RoundHistory title;
        try (var statement = connection.prepareStatement(
                "SELECT * FROM history_rounds WHERE credited_winner=1 ORDER BY round_sequence DESC LIMIT 1");
             var rows = statement.executeQuery()) {
            if (!rows.next()) return Optional.empty();
            title = history(rows);
        }
        long defenses;
        try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM history_rounds WHERE round_sequence>?")) {
            statement.setLong(1, title.sequence());
            try (var rows = statement.executeQuery()) { rows.next(); defenses = rows.getLong(1); }
        }
        UUID winner = title.result().winner();
        return Optional.of(new Champion(new ChampionRecord(winner, latestName(winner), title.roundId(), title.sequence(),
                title.challengeNanos(), title.timingUncertain(), defenses), title));
    }

    /** A player's career with the round of the personal best, which the store verifies. */
    record Career(CareerRecord career, Optional<RoundHistory> best) {}

    /** Settled participation only; empty for a player with neither a settled round nor a credited win. */
    Optional<Career> career(UUID player) throws SQLException {
        String id = player.toString();
        long played, endRounds, kills, wins;
        try (var statement = connection.prepareStatement("""
            SELECT COUNT(*),COUNT(records.first_end_nanos),COALESCE(SUM(records.monster_kills),0)
            FROM participant_records records JOIN history_rounds history USING(round_id) WHERE records.player_id=?
            """)) {
            statement.setString(1, id);
            try (var rows = statement.executeQuery()) { rows.next(); played = rows.getLong(1); endRounds = rows.getLong(2); kills = rows.getLong(3); }
        }
        try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM history_rounds WHERE credited_winner=1 AND winner_id=?")) {
            statement.setString(1, id); try (var rows = statement.executeQuery()) { rows.next(); wins = rows.getLong(1); }
        }
        if (played == 0 && wins == 0) return Optional.empty();
        Optional<RoundHistory> best;
        try (var statement = connection.prepareStatement(
                "SELECT * FROM history_rounds WHERE eligible=1 AND winner_id=? ORDER BY challenge_millis,round_sequence LIMIT 1")) {
            statement.setString(1, id);
            try (var rows = statement.executeQuery()) { best = rows.next() ? Optional.of(history(rows)) : Optional.empty(); }
        }
        OptionalInt rank = OptionalInt.empty();
        if (best.isPresent()) {
            try (var statement = connection.prepareStatement("""
                SELECT COUNT(*) FROM (SELECT MIN(challenge_millis) AS fastest FROM history_rounds
                  WHERE eligible=1 AND winner_id IS NOT NULL GROUP BY winner_id) WHERE fastest<?
                """)) {
                statement.setLong(1, best.orElseThrow().challengeMillis());
                try (var rows = statement.executeQuery()) { rows.next(); rank = OptionalInt.of(Math.toIntExact(rows.getLong(1) + 1)); }
            }
        }
        var personal = best.map(round -> new CareerRecord.PersonalBest(round.roundId(), round.sequence(), round.challengeNanos()));
        return Optional.of(new Career(new CareerRecord(player, latestName(player), played, wins, personal, rank, endRounds, kills), best));
    }

    /**
     * The name of the player's most recent settled participation, else of any participation; a corrected winner who
     * never took part is shown by identity.
     */
    private String latestName(UUID player) throws SQLException {
        try (var statement = connection.prepareStatement("""
            SELECT records.* FROM participant_records records LEFT JOIN history_rounds history USING(round_id)
            WHERE records.player_id=? ORDER BY history.round_sequence IS NULL,history.round_sequence DESC,records.rowid DESC LIMIT 1
            """)) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) { return rows.next() ? participant(rows).playerName() : player.toString(); }
        }
    }

    /**
     * Titles of a settled round, derived from the frozen participant facts and the round's current (possibly corrected)
     * credited winner. Ties go to whoever reached the value first; equal End entries keep player order.
     */
    List<RoundHighlight> highlights(UUID round) throws SQLException {
        UUID credited;
        try (var statement = connection.prepareStatement("SELECT credited_winner,winner_id FROM history_rounds WHERE round_id=?")) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) return List.of();
                credited = rows.getBoolean(1) ? UUID.fromString(rows.getString(2)) : null;
            }
        }
        ParticipantRecord pioneer = null, slayer = null, hunter = null, survivor = null;
        double slayerDamage = 0; long slayerReached = Long.MAX_VALUE, hunterReached = Long.MAX_VALUE, survivorReached = Long.MAX_VALUE;
        int hunterKills = 0;
        try (var statement = connection.prepareStatement("SELECT * FROM participant_records WHERE round_id=? ORDER BY player_id")) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    var record = participant(rows);
                    if (record.firstEndNanos() != null && (pioneer == null || record.firstEndNanos() < pioneer.firstEndNanos())) pioneer = record;
                    double damage = rows.getDouble("dragon_damage"); long damageReached = reached(rows, "dragon_damage_reached");
                    if (damage > 0 && (damage > slayerDamage || damage == slayerDamage && damageReached < slayerReached)) {
                        slayer = record; slayerDamage = damage; slayerReached = damageReached;
                    }
                    int kills = rows.getInt("monster_kills"); long killsReached = reached(rows, "monster_kills_reached");
                    if (kills > 0 && (kills > hunterKills || kills == hunterKills && killsReached < hunterReached)) {
                        hunter = record; hunterKills = kills; hunterReached = killsReached;
                    }
                    long revivalReached = reached(rows, "revival_reached");
                    if (record.revivalCount() > 0 && (survivor == null || record.revivalCount() > survivor.revivalCount()
                            || record.revivalCount() == survivor.revivalCount() && revivalReached < survivorReached)) {
                        survivor = record; survivorReached = revivalReached;
                    }
                }
            }
        }
        var result = new ArrayList<RoundHighlight>();
        if (pioneer != null) result.add(new RoundHighlight(RoundHighlight.Title.END_PIONEER, pioneer.playerId(), pioneer.playerName(), pioneer.firstEndNanos()));
        // The winner's own top damage leaves the title empty rather than passing it down.
        if (slayer != null && !slayer.playerId().equals(credited)) {
            result.add(new RoundHighlight(RoundHighlight.Title.DRAGON_SLAYER, slayer.playerId(), slayer.playerName(), slayerDamage));
        }
        if (hunter != null) result.add(new RoundHighlight(RoundHighlight.Title.TOP_HUNTER, hunter.playerId(), hunter.playerName(), hunterKills));
        if (survivor != null) result.add(new RoundHighlight(RoundHighlight.Title.NINE_LIVES, survivor.playerId(), survivor.playerName(), survivor.revivalCount()));
        return List.copyOf(result);
    }
    private static long reached(ResultSet rows, String column) throws SQLException {
        long value = rows.getLong(column); return rows.wasNull() ? Long.MAX_VALUE : value;
    }

    /** Keeps the first profile seen for the player in the round; an over-long or absent value keeps no skin. */
    boolean recordProfile(UUID round, UUID player, String value, String signature) throws SQLException {
        if (value != null && (value.isEmpty() || !ParticipantProfile.fits(value))) value = null;
        if (value == null || signature != null && (signature.isEmpty() || !ParticipantProfile.fits(signature))) signature = null;
        try (var statement = connection.prepareStatement("INSERT OR IGNORE INTO participant_profiles VALUES (?,?,?,?)")) {
            statement.setString(1, round.toString()); statement.setString(2, player.toString());
            statement.setString(3, value); statement.setString(4, signature);
            return statement.executeUpdate() == 1;
        }
    }
    List<ParticipantProfile> profiles(UUID round) throws SQLException {
        var result = new ArrayList<ParticipantProfile>();
        try (var statement = connection.prepareStatement("SELECT * FROM participant_profiles WHERE round_id=? ORDER BY player_id")) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(profile(rows)); }
        }
        return List.copyOf(result);
    }
    /** The player's skin from the most recently recorded round that had one. */
    Optional<ParticipantProfile> latestProfile(UUID player) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT * FROM participant_profiles WHERE player_id=? AND skin_value IS NOT NULL ORDER BY rowid DESC LIMIT 1")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(profile(rows)) : Optional.empty(); }
        }
    }
    private static ParticipantProfile profile(ResultSet rows) throws SQLException {
        try {
            return new ParticipantProfile(UUID.fromString(rows.getString("round_id")), UUID.fromString(rows.getString("player_id")),
                    rows.getString("skin_value"), rows.getString("skin_signature"));
        } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid participant profile", invalid); }
    }
    void saveWinnerLook(UUID round, WinnerLook look) throws SQLException {
        try (var statement = connection.prepareStatement("INSERT INTO round_winner_looks VALUES (?,?,?)")) {
            statement.setString(1, round.toString()); statement.setString(2, look.playerId().toString());
            statement.setString(3, look.payload()); statement.executeUpdate();
        }
    }
    Optional<WinnerLook> winnerLook(UUID round) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT player_id,payload FROM round_winner_looks WHERE round_id=?")) {
            statement.setString(1, round.toString());
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) return Optional.empty();
                try { return Optional.of(new WinnerLook(UUID.fromString(rows.getString(1)), rows.getString(2))); }
                catch (RuntimeException invalid) { throw new SQLException("Invalid winner look", invalid); }
            }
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
    BookClaim ensureClaim(UUID player, UUID round, int edition, int volume) throws SQLException {
        new BookClaim(player, round, edition, volume, false);
        var source = history(round).orElseThrow(() -> new IllegalArgumentException("Books require a completed history round"));
        if (source.edition() != edition) throw new IllegalArgumentException("Book edition does not match history");
        try (var statement = connection.prepareStatement("INSERT OR IGNORE INTO book_deliveries VALUES (?,?,?,?,0,?)")) {
            statement.setString(1, player.toString()); statement.setString(2, round.toString()); statement.setInt(3, edition); statement.setInt(4, volume);
            statement.setBytes(5, RecordEncoding.claimDigest(player, round, edition, volume, false)); statement.executeUpdate();
        }
        return claim(player, round, edition, volume).orElseThrow();
    }
    Optional<BookClaim> latestClaim(UUID player) throws SQLException {
        try (var statement = connection.prepareStatement("""
            SELECT delivery.* FROM book_deliveries delivery JOIN history_rounds history USING(round_id)
            WHERE delivery.player_id=? AND volume=1 ORDER BY history.round_sequence DESC,edition DESC LIMIT 1
            """)) {
            statement.setString(1, player.toString()); try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(claim(rows)) : Optional.empty(); }
        }
    }
    boolean deliver(UUID player, UUID round, int edition, int volume) throws SQLException {
        var current = claim(player, round, edition, volume);
        if (current.isEmpty()) return false; if (current.orElseThrow().delivered()) return true;
        try (var statement = connection.prepareStatement("UPDATE book_deliveries SET delivered=1,claim_digest=? WHERE player_id=? AND round_id=? AND edition=? AND volume=? AND delivered=0")) {
            statement.setBytes(1, RecordEncoding.claimDigest(player, round, edition, volume, true));
            statement.setString(2, player.toString()); statement.setString(3, round.toString()); statement.setInt(4, edition); statement.setInt(5, volume);
            return statement.executeUpdate() == 1;
        }
    }
    private Optional<BookClaim> claim(UUID player, UUID round, int edition, int volume) throws SQLException {
        new BookClaim(player, round, edition, volume, false);
        try (var statement = connection.prepareStatement("SELECT * FROM book_deliveries WHERE player_id=? AND round_id=? AND edition=? AND volume=?")) {
            statement.setString(1, player.toString()); statement.setString(2, round.toString()); statement.setInt(3, edition); statement.setInt(4, volume);
            try (var rows = statement.executeQuery()) { return rows.next() ? Optional.of(claim(rows)) : Optional.empty(); }
        }
    }
    private static BookClaim claim(ResultSet rows) throws SQLException {
        var value = new BookClaim(UUID.fromString(rows.getString("player_id")), UUID.fromString(rows.getString("round_id")),
                rows.getInt("edition"), rows.getInt("volume"), rows.getBoolean("delivered"));
        digest(RecordEncoding.claimDigest(value.playerId(), value.roundId(), value.edition(), value.volume(), value.delivered()), rows.getBytes("claim_digest"), "Book claim");
        return value;
    }
    private RoundHistory history(ResultSet rows) throws SQLException {
        byte[] payload = rows.getBytes("payload"); boolean trusted = rows.getBoolean("trusted_winner");
        long edition = rows.getLong("edition");
        digest(RecordEncoding.historyDigest(payload, trusted, edition), rows.getBytes("payload_digest"), "History");
        RoundSnapshot snapshot;
        try { snapshot = RoundSnapshotCodec.decode(payload); } catch (IllegalArgumentException invalid) { throw new SQLException("Invalid history snapshot", invalid); }
        if (snapshot.result() == null || !snapshot.roundId().toString().equals(rows.getString("round_id"))
                || snapshot.sequence() != rows.getLong("round_sequence")
                || snapshot.challengeMillis() != rows.getLong("challenge_millis")
                || !Objects.equals(snapshot.result().winner() == null ? null : snapshot.result().winner().toString(), rows.getString("winner_id"))) {
            throw new SQLException("History index tags do not match");
        }
        RoundHistory value;
        try {
            value = new RoundHistory(snapshot.roundId(), snapshot.sequence(), snapshot.seed(), snapshot.rules(), snapshot.result(),
                    snapshot.challengeNanos(), snapshot.timingUncertain(), trusted, edition, fingerprints(snapshot.roundId()),
                    rows.getString("hardrush_version"));
        } catch (RuntimeException invalid) { throw new SQLException("Invalid history row", invalid); }
        if (value.leaderboardEligible() != rows.getBoolean("eligible")) throw new SQLException("History eligibility does not match");
        // Credit is a trusted completion, or (only after a revision) one an administrator corrected.
        boolean completedWinner = value.result().kind() == RoundResult.Kind.COMPLETED && value.result().winner() != null;
        boolean credited = rows.getBoolean("credited_winner");
        if (credited ? !completedWinner || !trusted && edition == 1 : completedWinner && trusted) {
            throw new SQLException("History winner credit does not match");
        }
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
    /** {@code revivalReached} is the store revision of a revival increase; null keeps the earlier one. */
    private void saveParticipant(UUID round, ParticipantRecord value, int lifeSequence, Long revivalReached) throws SQLException {
        byte[] payload = RecordEncoding.participant(value);
        try (var statement = connection.prepareStatement("""
            INSERT INTO participant_records(round_id,player_id,life_sequence,first_end_nanos,payload,payload_digest,revival_reached)
            VALUES (?,?,?,?,?,?,?) ON CONFLICT(round_id,player_id) DO UPDATE SET
            life_sequence=excluded.life_sequence,first_end_nanos=excluded.first_end_nanos,payload=excluded.payload,
            payload_digest=excluded.payload_digest,revival_reached=COALESCE(excluded.revival_reached,participant_records.revival_reached)
            """)) {
            statement.setString(1, round.toString()); statement.setString(2, value.playerId().toString()); statement.setInt(3, lifeSequence);
            statement.setObject(4, value.firstEndNanos()); statement.setBytes(5, payload);
            statement.setBytes(6, RecordEncoding.participantDigest(round, lifeSequence, payload)); statement.setObject(7, revivalReached);
            statement.executeUpdate();
        }
    }
    static void bounds(int limit, int offset) {
        if (limit < 1 || limit > 1000 || offset < 0 || offset > 1_000_000) throw new IllegalArgumentException("Query requires limit 1..1000 and offset 0..1000000");
    }
    private static void digest(byte[] actual, byte[] expected, String subject) throws SQLException {
        if (expected == null || expected.length != 32 || !MessageDigest.isEqual(actual, expected)) throw new SQLException(subject + " digest mismatch");
    }
}
