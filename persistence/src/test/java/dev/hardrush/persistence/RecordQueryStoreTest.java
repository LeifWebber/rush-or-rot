package dev.hardrush.persistence;

import static org.junit.jupiter.api.Assertions.*;
import dev.hardrush.core.api.DamagePort.AttackKind;
import dev.hardrush.core.combat.*;
import dev.hardrush.core.config.*;
import dev.hardrush.core.record.*;
import dev.hardrush.core.round.*;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Issue #10 queries: one server-wide board, the champion, careers, round highlights and stored looks. */
class RecordQueryStoreTest {
    private static final String VERSION = "1.4.2-test";
    @TempDir Path directory;
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), m = UUID.randomUUID();
    private final Map<UUID, UUID> dragons = new HashMap<>();
    private Path database() throws Exception { return directory.toRealPath().resolve("records.sqlite"); }

    @Test void oneBoardKeepsEachPlayersFastestAcrossRulesWithMillisecondTiesAndGaps() throws Exception {
        try (var store = new SqliteRoundStore(database(), VERSION)) {
            var defaults = RulesConfig.defaults(); var normal = defaults.withMode(GameMode.NORMAL);
            UUID first = won(store, 1, defaults, a, "Alice", 20_000_000);
            UUID fastest = won(store, 2, defaults, a, "Alice", 12_000_001);
            won(store, 3, defaults, a, "Alice", 15_000_000);
            UUID other = won(store, 4, normal, b, "Bob", 30_000_000);
            UUID tied = won(store, 5, normal, c, "Carol", 12_999_999);
            won(store, 6, defaults, a, "Alice", 12_500_000); // Same millisecond as round 2: the earlier round stays.
            UUID renamed = UUID.randomUUID(); create(store, renamed, 7, defaults, false, Map.of(a, "Alicia")); fail(store, renamed);

            var board = store.leaderboard(10, 0);
            assertEquals(List.of(a, c, b), board.stream().map(LeaderboardEntry::playerId).toList());
            assertEquals(List.of(1, 1, 3), board.stream().map(LeaderboardEntry::rank).toList());
            assertEquals(List.of(fastest, tied, other), board.stream().map(LeaderboardEntry::roundId).toList());
            assertEquals(List.of(2L, 5L, 4L), board.stream().map(LeaderboardEntry::roundSequence).toList());
            assertEquals(12_000_001, board.getFirst().challengeNanos());
            assertEquals("Alicia", board.getFirst().playerName(), "the name of the player's most recent participation");
            assertEquals(3, store.leaderboardSize());
            assertEquals(List.of(c), store.leaderboard(1, 1).stream().map(LeaderboardEntry::playerId).toList());
            assertTrue(store.leaderboard(10, 3).isEmpty());
            assertEquals(List.of(a, c), store.recordHolders().stream().map(LeaderboardEntry::playerId).toList());
            assertEquals(VERSION, store.roundHistory(first).orElseThrow().hardrushVersion());
        }
    }

    @Test void championDefendsThroughFailuresUntilTheNextCreditedWinnerEvenWithUncertainTiming() throws Exception {
        try (var store = new SqliteRoundStore(database(), VERSION)) {
            assertTrue(store.currentChampion().isEmpty());
            UUID title = won(store, 1, RulesConfig.defaults(), a, "Alice", 10_000_000);
            var champion = store.currentChampion().orElseThrow();
            assertEquals(a, champion.playerId()); assertEquals(title, champion.roundId()); assertEquals(0, champion.defenses());
            for (long sequence = 2; sequence <= 3; sequence++) {
                UUID failed = UUID.randomUUID(); create(store, failed, sequence, RulesConfig.defaults(), false, Map.of(a, "Alice", b, "Bob"));
                fail(store, failed);
            }
            champion = store.currentChampion().orElseThrow();
            assertEquals(a, champion.playerId()); assertEquals(1, champion.roundSequence()); assertEquals(2, champion.defenses());
            assertEquals("Alice", champion.playerName()); assertEquals(10_000_000, champion.challengeNanos());

            UUID uncertain = UUID.randomUUID(); create(store, uncertain, 4, RulesConfig.defaults(), true, Map.of(b, "Bob"));
            finish(store, uncertain, b, 9_000_000, null);
            champion = store.currentChampion().orElseThrow();
            assertEquals(b, champion.playerId()); assertEquals(4, champion.roundSequence()); assertEquals(0, champion.defenses());
            assertTrue(champion.timingUncertain());
            assertEquals(List.of(a), store.leaderboard(10, 0).stream().map(LeaderboardEntry::playerId).toList(), "uncertain timing stays off the board");
        }
    }

    @Test void correctingAWinnerMovesBoardWinsChampionAndDragonSlayer() throws Exception {
        Path db = database();
        try (var store = new SqliteRoundStore(db, VERSION); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            UUID older = won(store, 1, RulesConfig.defaults(), a, "Alice", 15_000_000);
            UUID latest = UUID.randomUUID(); create(store, latest, 2, RulesConfig.defaults(), false, Map.of(a, "Alice", b, "Bob"));
            dragonHit(store, latest, a, 40); dragonHit(store, latest, b, 5);
            finish(store, latest, a, 10_000_000, null);
            assertEquals(latest, store.leaderboard(10, 0).getFirst().roundId());
            assertEquals(2, store.career(a).orElseThrow().wins()); assertEquals(0, store.career(b).orElseThrow().wins());
            assertEquals(a, store.currentChampion().orElseThrow().playerId());
            assertTrue(titles(store.highlights(latest)).isEmpty(), "the winner's own top damage leaves no dragon slayer");

            var request = new HistoryRevision(UUID.randomUUID(), latest, 1,
                    new RoundResult(RoundResult.Kind.COMPLETED, b, "checked evidence"), 10_000_000, true, HistoryRevision.Action.CORRECT);
            assertEquals(CommitResult.APPLIED, store.reviseHistory(request,
                    new AdminAudit(request.operationId(), latest, "admin", "CORRECT_RECORD", "人工核对", "a", "b", 1000)));

            var board = store.leaderboard(10, 0);
            assertEquals(1, board.size()); assertEquals(a, board.getFirst().playerId()); assertEquals(older, board.getFirst().roundId());
            assertEquals(1, store.career(a).orElseThrow().wins()); assertEquals(1, store.career(b).orElseThrow().wins());
            var champion = store.currentChampion().orElseThrow();
            assertEquals(b, champion.playerId()); assertEquals(latest, champion.roundId()); assertTrue(champion.timingUncertain());
            var slayer = store.highlights(latest).stream().filter(h -> h.title() == RoundHighlight.Title.DRAGON_SLAYER).findFirst().orElseThrow();
            assertEquals(a, slayer.playerId()); assertEquals(41, slayer.value(), 1e-6, "40 earlier plus the final hit");

            sql.execute("UPDATE history_rounds SET credited_winner=0 WHERE round_id='" + latest + "'");
            assertThrows(SQLException.class, () -> store.roundHistory(latest));
            assertThrows(SQLException.class, () -> store.highlights(latest));
        }
    }

    @Test void dragonSlayerCountsOnlyHumanDamageOnTheFirstDragonAndSkipsTheWinner() throws Exception {
        try (var store = new SqliteRoundStore(database(), VERSION)) {
            UUID helped = UUID.randomUUID();
            create(store, helped, 1, RulesConfig.defaults(), false, Map.of(a, "Alice", b, "Bob"), Map.of(m, monster(m)));
            dragonHit(store, helped, b, 30); dragonHit(store, helped, a, 5);
            hit(store, helped, m, ParticipantRole.MONSTER_DEPLOYED, dragons.get(helped), 100, false);
            hit(store, helped, null, null, dragons.get(helped), 200, false);
            hit(store, helped, a, ParticipantRole.HUMAN_ACTIVE, UUID.randomUUID(), 300, false); // Another entity, not the first dragon.
            finish(store, helped, a, 10_000_000, null);
            var slayer = store.highlights(helped).stream().filter(h -> h.title() == RoundHighlight.Title.DRAGON_SLAYER).toList();
            assertEquals(1, slayer.size()); assertEquals(b, slayer.getFirst().playerId()); assertEquals(30, slayer.getFirst().value(), 1e-6);

            UUID tie = UUID.randomUUID(); create(store, tie, 2, RulesConfig.defaults(), false, Map.of(a, "Alice", b, "Bob", c, "Carol"));
            dragonHit(store, tie, c, 10); dragonHit(store, tie, b, 10);
            finish(store, tie, a, 10_000_000, null);
            assertEquals(c, store.highlights(tie).stream().filter(h -> h.title() == RoundHighlight.Title.DRAGON_SLAYER)
                    .findFirst().orElseThrow().playerId(), "equal damage goes to whoever reached it first");

            UUID solo = UUID.randomUUID(); create(store, solo, 3, RulesConfig.defaults(), false, Map.of(a, "Alice", b, "Bob"));
            dragonHit(store, solo, a, 50); dragonHit(store, solo, b, 10);
            finish(store, solo, a, 10_000_000, null);
            assertFalse(titles(store.highlights(solo)).contains(RoundHighlight.Title.DRAGON_SLAYER), "not passed down to the runner-up");
        }
    }

    @Test void wipedOutFailureHasHighlightsButNoBoardPlaceAndMonsterKillsNeedAHumanVictim() throws Exception {
        try (var store = new SqliteRoundStore(database(), VERSION)) {
            UUID round = UUID.randomUUID();
            create(store, round, 1, RulesConfig.defaults().withMode(GameMode.NORMAL), false,
                    Map.of(a, "Alice", b, "Bob", c, "Carol"), Map.of(m, monster(m)));
            store.recordProgress(new ProgressWrite(round, UUID.randomUUID(), a, "Alice", Set.of(), "a".repeat(64), true, 500));
            store.recordProgress(new ProgressWrite(round, UUID.randomUUID(), b, "Bob", Set.of(), "a".repeat(64), true, 300));

            hit(store, round, m, ParticipantRole.MONSTER_DEPLOYED, a, 20, true);          // Counts: Alice was human.
            update(store, round, players -> with(players, a, ParticipantRole.HUMAN_RESPAWNING, 1));
            hit(store, round, m, ParticipantRole.MONSTER_DEPLOYED, a, 20, true);          // Alice was no longer human.
            hit(store, round, null, null, b, 20, true);                                    // Pending attribution never counts.
            hit(store, round, m, ParticipantRole.MONSTER_DEPLOYED, m, 20, true);          // Itself.
            hit(store, round, m, ParticipantRole.MONSTER_DEPLOYED, b, 2, false);          // Not lethal.
            update(store, round, players -> with(players, a, ParticipantRole.HUMAN_ACTIVE, 2)); // Alice revives first.
            update(store, round, players -> with(players, c, ParticipantRole.HUMAN_RESPAWNING, 1));
            update(store, round, players -> with(players, c, ParticipantRole.HUMAN_ACTIVE, 2)); // Carol revives later.
            hit(store, round, m, ParticipantRole.MONSTER_DEPLOYED, b, 20, true);          // Counts.
            update(store, round, players -> {
                var all = new LinkedHashMap<>(players);
                for (UUID human : List.of(a, b, c)) all = new LinkedHashMap<>(with(all, human, ParticipantRole.HUMAN_RESPAWNING, all.get(human).lifeSequence()));
                return all;
            });
            fail(store, round);

            var highlights = store.highlights(round);
            assertEquals(List.of(RoundHighlight.Title.END_PIONEER, RoundHighlight.Title.TOP_HUNTER, RoundHighlight.Title.NINE_LIVES), titles(highlights));
            assertEquals(b, highlights.get(0).playerId()); assertEquals(300, highlights.get(0).value(), 1e-6);
            assertEquals(m, highlights.get(1).playerId()); assertEquals(2, highlights.get(1).value(), 1e-6); assertEquals("Mob", highlights.get(1).playerName());
            assertEquals(a, highlights.get(2).playerId(), "equal revivals go to whoever revived first"); assertEquals(1, highlights.get(2).value(), 1e-6);
            assertTrue(store.leaderboard(10, 0).isEmpty()); assertTrue(store.currentChampion().isEmpty());
            assertEquals(2, store.career(m).orElseThrow().monsterKills());

            UUID active = UUID.randomUUID(); create(store, active, 2, RulesConfig.defaults(), false, Map.of(a, "Alice"));
            assertTrue(store.highlights(active).isEmpty(), "an unsettled round has no titles");
        }
    }

    @Test void careerCountsSettledRoundsCreditedWinsBestRankEndEntriesAndLatestName() throws Exception {
        try (var store = new SqliteRoundStore(database(), VERSION)) {
            UUID first = UUID.randomUUID(); create(store, first, 1, RulesConfig.defaults(), false, Map.of(a, "Alice", b, "Bob"));
            store.recordProgress(new ProgressWrite(first, UUID.randomUUID(), a, "Alice", Set.of(), "a".repeat(64), true, 400));
            finish(store, first, a, 20_000_000, null);
            UUID fast = won(store, 2, RulesConfig.defaults(), b, "Bob", 5_000_000);
            UUID best = UUID.randomUUID(); create(store, best, 3, RulesConfig.defaults(), false, Map.of(a, "Alice2"));
            store.recordProgress(new ProgressWrite(best, UUID.randomUUID(), a, "Alice2", Set.of(), "a".repeat(64), true, 400));
            finish(store, best, a, 8_000_000, null);
            UUID unknown = UUID.randomUUID(); create(store, unknown, 4, RulesConfig.defaults(), false, Map.of(a, "Alice3"));
            finish(store, unknown, null, 1_000_000, null); // Pending attribution: played, not won, not on the board.
            UUID running = UUID.randomUUID(); create(store, running, 5, RulesConfig.defaults(), false, Map.of(a, "Alice4"));

            var career = store.career(a).orElseThrow();
            assertEquals(3, career.roundsPlayed()); assertEquals(2, career.wins());
            assertEquals(best, career.best().orElseThrow().roundId()); assertEquals(3, career.best().orElseThrow().roundSequence());
            assertEquals(8_000_000, career.best().orElseThrow().challengeNanos()); assertEquals(2, career.rank().getAsInt());
            assertEquals(2, career.endRounds()); assertEquals(0, career.monsterKills());
            assertEquals("Alice3", career.playerName(), "the most recent settled participation names the player");
            var other = store.career(b).orElseThrow();
            assertEquals(2, other.roundsPlayed()); assertEquals(1, other.wins()); assertEquals(fast, other.best().orElseThrow().roundId());
            assertEquals(1, other.rank().getAsInt()); assertEquals(0, other.endRounds());
            assertTrue(store.career(c).isEmpty());
        }
    }

    @Test void profilesKeepTheFirstSkinPerRoundAndWinnerLooksOnlyForTheWinner() throws Exception {
        Path db = database(); UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        try (var store = new SqliteRoundStore(db, VERSION)) {
            create(store, first, 1, RulesConfig.defaults(), false, Map.of(a, "Alice", b, "Bob"));
            assertEquals(CommitResult.APPLIED, store.recordParticipantProfile(first, a, "skin-a", "sig-a"));
            assertEquals(CommitResult.DUPLICATE, store.recordParticipantProfile(first, a, "other", "other"));
            assertEquals(CommitResult.APPLIED, store.recordParticipantProfile(first, b, null, "orphan-signature"));
            assertEquals(CommitResult.STALE, store.recordParticipantProfile(UUID.randomUUID(), a, "skin", null));
            assertEquals(List.of(new ParticipantProfile(first, a, "skin-a", "sig-a"), new ParticipantProfile(first, b, null, null)),
                    store.participantProfiles(first).stream().sorted(Comparator.comparing(p -> p.playerId().equals(a) ? 0 : 1)).toList());
            var look = new WinnerLook(a, "{\"head\":\"minecraft:diamond_helmet\"}");
            finish(store, first, a, 10_000_000, look);
            assertEquals(look, store.winnerLook(first).orElseThrow());

            create(store, second, 2, RulesConfig.defaults(), false, Map.of(a, "Alice", b, "Bob"));
            String oversized = "x".repeat(ParticipantProfile.MAX_TEXT_BYTES + 1);
            assertEquals(CommitResult.APPLIED, store.recordParticipantProfile(second, a, oversized, "sig"));
            assertEquals(CommitResult.APPLIED, store.recordParticipantProfile(second, b, "skin-b2", null));
            assertEquals(new ParticipantProfile(second, a, null, null), store.participantProfiles(second).stream()
                    .filter(p -> p.playerId().equals(a)).findFirst().orElseThrow());
            finish(store, second, a, 10_000_000, new WinnerLook(b, "not the winner"));
            assertTrue(store.winnerLook(second).isEmpty());
            assertEquals(new ParticipantProfile(first, a, "skin-a", "sig-a"), store.latestProfile(a).orElseThrow(),
                    "a round without a usable skin does not hide the earlier one");
            assertEquals(new ParticipantProfile(second, b, "skin-b2", null), store.latestProfile(b).orElseThrow());
            assertTrue(store.latestProfile(c).isEmpty());

            UUID unknown = UUID.randomUUID(); create(store, unknown, 3, RulesConfig.defaults(), false, Map.of(a, "Alice"));
            finish(store, unknown, null, 10_000_000, new WinnerLook(a, "no verified winner"));
            assertTrue(store.winnerLook(unknown).isEmpty());
        }
        try (var store = new SqliteRoundStore(db, VERSION)) {
            assertEquals(2, store.participantProfiles(first).size());
            assertTrue(store.winnerLook(second).isEmpty()); assertEquals(a, store.winnerLook(first).orElseThrow().playerId());
        }
        assertThrows(IllegalArgumentException.class, () -> new SqliteRoundStore(db, " "));
        assertThrows(NullPointerException.class, () -> new SqliteRoundStore(db, null));
    }

    @Test void schemaFiveUpgradeKeepsTheRoundInProgressDropsOldRecordsAndMatchesAFreshSchema() throws Exception {
        Path db = database(); UUID settled = UUID.randomUUID(), running = UUID.randomUUID();
        try (var store = new SqliteRoundStore(db, VERSION)) {
            won(store, settled, 1, RulesConfig.defaults(), a, "Alice", 10_000_000);
            create(store, running, 2, RulesConfig.defaults(), false, Map.of(a, "Alice", b, "Bob"));
            update(store, running, players -> with(players, b, ParticipantRole.HUMAN_RESPAWNING, 1));
            dragonHit(store, running, a, 12);
        }
        downgradeToFive(db);
        var inspected = SqliteRoundStore.inspectLatest(db).orElseThrow();
        assertEquals(running, inspected.roundId()); assertEquals(1, inspected.version());
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            sql.execute("CREATE TABLE history_fastest(blocking TEXT)"); // Makes the schema 6 DDL fail part way.
        }
        assertThrows(SQLException.class, () -> new SqliteRoundStore(db, VERSION));
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            assertEquals(5, userVersion(sql)); assertTrue(columns(sql, "history_rounds").contains("rules_fingerprint"), "failure rolls back");
            sql.execute("DROP TABLE history_fastest");
        }

        try (var store = new SqliteRoundStore(db, VERSION)) {
            assertEquals(1, store.load(running).orElseThrow().version());
            assertEquals(1, store.evidence(running, "COMBAT", 10).size());
            assertTrue(store.roundHistory(settled).isEmpty()); assertTrue(store.history(10, 0).isEmpty());
            assertTrue(store.leaderboard(10, 0).isEmpty()); assertTrue(store.audits(null, 10, 0).isEmpty());
            assertEquals(2, store.participantCount(running), "the round in progress keeps recording its participants");
            assertEquals(1, store.participantRecord(running, b).orElseThrow().deathCount());
            finish(store, running, a, 20_000_000, null);
            var history = store.roundHistory(running).orElseThrow();
            assertEquals(VERSION, history.hardrushVersion()); assertTrue(history.leaderboardEligible());
            assertEquals(List.of(running), store.leaderboard(10, 0).stream().map(LeaderboardEntry::roundId).toList());
        }
        Path fresh = directory.toRealPath().resolve("fresh.sqlite");
        try (var store = new SqliteRoundStore(fresh, VERSION)) { assertTrue(store.latest().isEmpty()); }
        try (var upgraded = DriverManager.getConnection("jdbc:sqlite:" + db); var created = DriverManager.getConnection("jdbc:sqlite:" + fresh);
             var left = upgraded.createStatement(); var right = created.createStatement()) {
            assertEquals(SqliteRoundStore.SCHEMA_VERSION, userVersion(left)); assertEquals(SqliteRoundStore.SCHEMA_VERSION, userVersion(right));
            assertEquals(schema(right), schema(left));
            var history = columns(left, "history_rounds");
            assertTrue(history.containsAll(List.of("winner_id", "credited_winner", "hardrush_version")));
            assertFalse(history.contains("rules_fingerprint"));
            assertTrue(columns(left, "participant_records").containsAll(List.of("dragon_damage", "dragon_damage_reached",
                    "monster_kills", "monster_kills_reached", "revival_reached")));
        }
    }

    // --- fixtures ---

    private UUID won(SqliteRoundStore store, long sequence, RulesConfig rules, UUID winner, String name, long nanos) throws Exception {
        UUID round = UUID.randomUUID(); won(store, round, sequence, rules, winner, name, nanos); return round;
    }
    private void won(SqliteRoundStore store, UUID round, long sequence, RulesConfig rules, UUID winner, String name, long nanos) throws Exception {
        create(store, round, sequence, rules, false, Map.of(winner, name));
        finish(store, round, winner, nanos, null);
    }
    private void create(SqliteRoundStore store, UUID round, long sequence, RulesConfig rules, boolean uncertain,
                        Map<UUID, String> humans) throws Exception {
        create(store, round, sequence, rules, uncertain, humans, Map.of());
    }
    private void create(SqliteRoundStore store, UUID round, long sequence, RulesConfig rules, boolean uncertain,
                        Map<UUID, String> humans, Map<UUID, Participant> others) throws Exception {
        var players = new LinkedHashMap<UUID, Participant>();
        humans.forEach((id, name) -> players.put(id, new Participant(id, name, ParticipantRole.HUMAN_ACTIVE, true, false, 100, 0, 1, false)));
        players.putAll(others);
        var snapshot = new RoundSnapshot(round, sequence, 123, 0, rules, RoundPhase.RUNNING, PauseReason.NONE, 100, 0, players, false, uncertain, null);
        assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "ROUND_CREATED")));
        dragons.put(round, UUID.randomUUID());
    }
    private static Participant monster(UUID id) {
        return new Participant(id, "Mob", ParticipantRole.MONSTER_DEPLOYED, true, false, 0, 0, 1, false,
                MonsterRole.SKELETON, MonsterDimension.OVERWORLD, 0, 1);
    }
    private static Map<UUID, Participant> with(Map<UUID, Participant> players, UUID id, ParticipantRole role, int life) {
        var all = new LinkedHashMap<>(players); var before = players.get(id);
        all.put(id, new Participant(id, before.name(), role, true, false, before.humanNanos(), before.joinedAtChallengeNanos(), life, false));
        return all;
    }
    private RoundSnapshot current(SqliteRoundStore store, UUID round) throws Exception {
        return RoundSnapshotCodec.decode(store.load(round).orElseThrow().payload());
    }
    private void update(SqliteRoundStore store, UUID round, UnaryOperator<Map<UUID, Participant>> change) throws Exception {
        var before = current(store, round);
        var after = new RoundSnapshot(round, before.sequence(), before.seed(), before.version() + 1, before.rules(), before.phase(),
                before.pauseReason(), before.challengeNanos(), 0, change.apply(before.participants()), false, before.timingUncertain(), null);
        assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, before.version(), after.version(),
                RoundSnapshotCodec.encode(after), UUID.randomUUID(), "DEATH_BATCH")));
    }
    private void fail(SqliteRoundStore store, UUID round) throws Exception {
        var before = current(store, round);
        var after = new RoundSnapshot(round, before.sequence(), before.seed(), before.version() + 1, before.rules(), RoundPhase.SETTLING,
                PauseReason.SETTLED, before.challengeNanos(), 0, before.participants(), false, before.timingUncertain(),
                new RoundResult(RoundResult.Kind.FAILED, null, "all humans fell"));
        assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, before.version(), after.version(),
                RoundSnapshotCodec.encode(after), UUID.randomUUID(), "FINISH")));
    }
    /** {@code winner} null finishes with an unattributed final hit. */
    private void finish(SqliteRoundStore store, UUID round, UUID winner, long nanos, WinnerLook look) throws Exception {
        var before = current(store, round); UUID dragon = dragons.get(round);
        var death = event(round, winner, winner == null ? null : ParticipantRole.HUMAN_ACTIVE, dragon, 1, true);
        var settled = new RoundSnapshot(round, before.sequence(), before.seed(), before.version() + 1, before.rules(), RoundPhase.SETTLING,
                PauseReason.SETTLED, nanos, 0, before.participants(), false, before.timingUncertain(),
                DragonDeathArbiter.adjudicate(before, death, dragon));
        assertEquals(CommitResult.APPLIED, store.commitTerminal(new SnapshotWrite(round, before.version(), settled.version(),
                RoundSnapshotCodec.encode(settled), UUID.randomUUID(), "FINISH"),
                new EvidenceWrite(round, death.eventId(), "COMBAT", CombatEventCodec.encode(death)), dragon, look));
    }
    private void dragonHit(SqliteRoundStore store, UUID round, UUID actor, float damage) throws Exception {
        hit(store, round, actor, ParticipantRole.HUMAN_ACTIVE, dragons.get(round), damage, false);
    }
    private void hit(SqliteRoundStore store, UUID round, UUID actor, ParticipantRole identity, UUID victim, float damage, boolean lethal) throws Exception {
        var event = event(round, actor, identity, victim, damage, lethal);
        assertEquals(CommitResult.APPLIED, store.recordEvidence(new EvidenceWrite(round, event.eventId(), "COMBAT", CombatEventCodec.encode(event))));
    }
    private static CombatEvent event(UUID round, UUID actor, ParticipantRole identity, UUID victim, float damage, boolean lethal) {
        var origin = actor == null ? Optional.<CombatOrigin>empty() : Optional.of(new CombatOrigin(round, UUID.randomUUID(),
                new CombatActor(actor, identity, 1, identity == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0), AttackKind.MELEE,
                Optional.of(actor), List.of()));
        return new CombatEvent(round, UUID.randomUUID(), UUID.randomUUID(), 1, victim, origin, CombatEvent.classify(round, origin),
                "minecraft:player", Optional.ofNullable(actor), Optional.ofNullable(actor), damage, lethal, 100);
    }
    private static List<RoundHighlight.Title> titles(List<RoundHighlight> highlights) {
        return highlights.stream().map(RoundHighlight::title).toList();
    }

    /** Rebuilds the record and administrator tables as schema 5 left them, with rows that must not survive. */
    private static void downgradeToFive(Path db) throws Exception {
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            for (String table : SqliteAdminIndex.TABLES) sql.execute("DROP TABLE " + table);
            for (String table : SqliteRecordIndex.TABLES) sql.execute("DROP TABLE " + table);
            sql.execute("""
                CREATE TABLE history_rounds (
                  round_id TEXT PRIMARY KEY REFERENCES round_snapshots(round_id),
                  round_sequence INTEGER NOT NULL UNIQUE, rules_fingerprint TEXT NOT NULL,
                  challenge_millis INTEGER NOT NULL, eligible INTEGER NOT NULL CHECK(eligible IN (0,1)),
                  trusted_winner INTEGER NOT NULL CHECK(trusted_winner IN (0,1)),
                  edition INTEGER NOT NULL DEFAULT 1 CHECK(edition BETWEEN 1 AND 1001),
                  payload BLOB NOT NULL, payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32))
                """);
            sql.execute("CREATE INDEX history_leaderboard ON history_rounds(rules_fingerprint,eligible,challenge_millis,round_sequence)");
            sql.execute("""
                CREATE TABLE participant_records (
                  round_id TEXT NOT NULL REFERENCES round_snapshots(round_id), player_id TEXT NOT NULL,
                  life_sequence INTEGER NOT NULL, first_end_nanos INTEGER, payload BLOB NOT NULL,
                  payload_digest BLOB NOT NULL CHECK(length(payload_digest)=32), PRIMARY KEY(round_id,player_id))
                """);
            sql.execute("CREATE INDEX participant_end_entries ON participant_records(round_id,first_end_nanos)");
            sql.execute("CREATE TABLE progress_events (sequence INTEGER PRIMARY KEY AUTOINCREMENT,event_id TEXT NOT NULL UNIQUE,"
                    + "round_id TEXT NOT NULL,player_id TEXT NOT NULL,payload BLOB NOT NULL,write_digest BLOB NOT NULL)");
            sql.execute("CREATE TABLE book_deliveries (player_id TEXT NOT NULL,round_id TEXT NOT NULL REFERENCES history_rounds(round_id),"
                    + "edition INTEGER NOT NULL,volume INTEGER NOT NULL,delivered INTEGER NOT NULL,claim_digest BLOB NOT NULL,"
                    + "PRIMARY KEY(player_id,round_id,edition,volume))");
            sql.execute("CREATE TABLE admin_audits (sequence INTEGER PRIMARY KEY AUTOINCREMENT, operation_id TEXT NOT NULL UNIQUE, round_id TEXT,"
                    + " actor TEXT NOT NULL, action TEXT NOT NULL, reason TEXT NOT NULL, before_value TEXT NOT NULL, after_value TEXT NOT NULL,"
                    + " occurred_at_epoch_millis INTEGER NOT NULL, audit_digest BLOB NOT NULL, write_digest BLOB NOT NULL)");
            sql.execute("CREATE TABLE history_originals (round_id TEXT PRIMARY KEY REFERENCES history_rounds(round_id), payload BLOB NOT NULL,"
                    + " trusted_winner INTEGER NOT NULL, payload_digest BLOB NOT NULL)");
            sql.execute("CREATE TRIGGER capture_history_original AFTER INSERT ON history_rounds"
                    + " BEGIN INSERT INTO history_originals VALUES (NEW.round_id,NEW.payload,NEW.trusted_winner,NEW.payload_digest); END");
            sql.execute("CREATE TABLE history_revisions (operation_id TEXT PRIMARY KEY, round_id TEXT NOT NULL, edition INTEGER NOT NULL,"
                    + " payload BLOB NOT NULL, write_digest BLOB NOT NULL, before_digest BLOB NOT NULL, after_digest BLOB NOT NULL)");
            sql.execute("INSERT INTO history_rounds SELECT round_id,1,'" + "f".repeat(64) + "',10,1,1,1,payload,zeroblob(32)"
                    + " FROM round_snapshots WHERE round_id IN (SELECT round_id FROM round_terminals)");
            sql.execute("INSERT INTO participant_records SELECT round_id,'" + UUID.randomUUID() + "',1,NULL,x'00',zeroblob(32) FROM round_snapshots");
            sql.execute("INSERT INTO admin_audits VALUES (NULL,'" + UUID.randomUUID() + "',NULL,'admin','RULES','r','a','b',1,zeroblob(32),zeroblob(32))");
            sql.execute("PRAGMA user_version=5");
        }
    }
    private static int userVersion(Statement sql) throws SQLException {
        try (var rows = sql.executeQuery("PRAGMA user_version")) { rows.next(); return rows.getInt(1); }
    }
    private static List<String> columns(Statement sql, String table) throws SQLException {
        var result = new ArrayList<String>();
        try (var rows = sql.executeQuery("PRAGMA table_info(" + table + ")")) { while (rows.next()) result.add(rows.getString("name")); }
        return result;
    }
    /** Every schema object by type and name with its normalized DDL. */
    private static Map<String, String> schema(Statement sql) throws SQLException {
        var result = new TreeMap<String, String>();
        try (var rows = sql.executeQuery("SELECT type,name,sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'")) {
            while (rows.next()) result.put(rows.getString(1) + ":" + rows.getString(2),
                    rows.getString(3) == null ? "" : rows.getString(3).replaceAll("\\s+", " ").replace("IF NOT EXISTS ", ""));
        }
        return result;
    }
}
