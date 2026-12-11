package dev.rushorrot.persistence;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.*;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.record.*;
import dev.rushorrot.core.round.*;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The server-wide board, champion, careers, score cards and finisher looks of issue #10, read from settled records. */
class HonoursStoreTest {
    private static final String VERSION = "1.2.3-test";
    private static final UUID DRAGON = UUID.fromString("d0000000-0000-0000-0000-000000000001");
    private static final UUID A = UUID.fromString("a0000000-0000-0000-0000-000000000001");
    private static final UUID B = UUID.fromString("b0000000-0000-0000-0000-000000000002");
    private static final UUID C = UUID.fromString("c0000000-0000-0000-0000-000000000003");
    private static final UUID D = UUID.fromString("e0000000-0000-0000-0000-000000000004");
    private static final PlayerSkin SKIN_A = new PlayerSkin("YWxpY2U=", "c2lnbmVk"), SKIN_B = new PlayerSkin("Ym9i", null);
    @TempDir Path directory;
    private Path db;
    private long sequence;

    @BeforeEach void database() throws Exception { db = directory.toRealPath().resolve("honours.sqlite"); }

    private SqliteRoundStore open() throws Exception { return new SqliteRoundStore(db, VERSION); }

    @Test void oneBoardKeepsEachPlayersFastestClearAcrossRulesWithMillisecondRanks() throws Exception {
        try (var store = open()) {
            var rules = RulesConfig.defaults();
            var changed = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                    rules.generationRule(), rules.combatValues(), rules.startCountdownMillis() + 1_000,
                    rules.successCelebrationMillis(), rules.failureDisplayMillis());
            win(store, start(store, rules, false, human(A, "Alice", SKIN_A), human(B, "Bob", SKIN_B)), A, 30_000_000_000L);
            UUID fastest = start(store, changed, false, human(A, "Alice", SKIN_A), human(B, "Bob", SKIN_B));
            win(store, fastest, A, 20_000_000_000L);
            win(store, start(store, rules, false, human(A, "Alice", SKIN_A)), A, 25_000_000_000L);
            // The same millisecond, a few hundred microseconds apart: a shared rank, and the next one skips.
            UUID tie = start(store, rules, false, human(B, "Bob", SKIN_B));
            win(store, tie, B, 20_000_400_000L);
            win(store, start(store, rules, false, human(C, "Carol", null)), C, 21_000_000_000L);

            var board = store.leaderboard(10, 0);
            assertEquals(List.of(A, B, C), board.stream().map(LeaderboardEntry::playerId).toList());
            assertEquals(List.of(1, 1, 3), board.stream().map(LeaderboardEntry::rank).toList());
            assertEquals(List.of(fastest, tie), board.stream().limit(2).map(entry -> entry.round().roundId()).toList());
            assertEquals(changed, board.getFirst().round().rules(), "Other rules stand on the same board");
            assertEquals("Alice", board.getFirst().playerName()); assertEquals(SKIN_A, board.getFirst().skin());
            assertNull(board.get(2).skin());
            assertEquals(3, store.leaderboardSize());
            assertEquals(List.of(B, C), store.leaderboard(2, 1).stream().map(LeaderboardEntry::playerId).toList());
            assertEquals(3, store.leaderboard(1, 2).getFirst().rank());
            assertTrue(store.leaderboard(10, 3).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> store.leaderboard(0, 0));
        }
    }

    @Test void theChampionDefendsThroughAnyOtherResultAndAnUncertainClearCrownsButNeverRanks() throws Exception {
        try (var store = open()) {
            assertTrue(store.champion().isEmpty());
            UUID first = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", null));
            win(store, first, A, 10_000_000_000L);
            end(store, start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A)), RoundResult.Kind.FAILED);
            end(store, start(store, RulesConfig.defaults(), false, human(B, "Bob", null)), RoundResult.Kind.ABORTED);
            var champion = store.champion().orElseThrow();
            assertEquals(A, champion.playerId()); assertEquals(first, champion.round().roundId());
            assertEquals(2, champion.defenses()); assertEquals(SKIN_A, champion.skin()); assertEquals("Alice", champion.playerName());

            UUID uncertain = start(store, RulesConfig.defaults(), true, human(B, "Bob", null));
            win(store, uncertain, B, 5_000_000_000L);
            champion = store.champion().orElseThrow();
            assertEquals(B, champion.playerId()); assertEquals(0, champion.defenses());
            assertEquals(List.of(A), store.leaderboard(10, 0).stream().map(LeaderboardEntry::playerId).toList());
            var career = store.career(B).orElseThrow();
            assertEquals(1, career.championships()); assertTrue(career.personalBest().isEmpty()); assertTrue(career.rank().isEmpty());

            // A completion nobody is established to have won crowns nobody, and the champion has defended once more.
            UUID unknown = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A));
            winUnattributed(store, unknown);
            assertEquals(B, store.champion().orElseThrow().playerId()); assertEquals(1, store.champion().orElseThrow().defenses());
            // An unsettled round is no defence.
            start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A));
            assertEquals(1, store.champion().orElseThrow().defenses());
        }
    }

    @Test void anOwnersCorrectionMovesTheBoardTitlesAndChampionAndMayNameOnlyAParticipant() throws Exception {
        UUID first, second;
        try (var store = open()) {
            first = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", SKIN_B));
            win(store, first, A, 10_000_000_000L);
            second = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", SKIN_B));
            win(store, second, A, 12_000_000_000L);
            assertEquals(2, store.career(A).orElseThrow().championships());

            var stranger = correction(second, 1, C, 9_000_000_000L);
            var refused = assertThrows(IllegalArgumentException.class, () -> store.reviseHistory(stranger, audit(stranger)));
            assertTrue(refused.getMessage().contains("参赛者"), refused.getMessage());
            assertTrue(store.audits(second, 10, 0).isEmpty()); assertEquals(1, store.roundHistory(second).orElseThrow().edition());

            var toBob = correction(second, 1, B, 9_000_000_000L);
            assertEquals(CommitResult.APPLIED, store.reviseHistory(toBob, audit(toBob)));
            assertEquals(List.of(B, A), store.leaderboard(10, 0).stream().map(LeaderboardEntry::playerId).toList());
            assertEquals(9_000, store.leaderboard(10, 0).getFirst().challengeMillis());
            assertEquals(1, store.career(A).orElseThrow().championships()); assertEquals(1, store.career(B).orElseThrow().championships());
            assertEquals(B, store.champion().orElseThrow().playerId());
            assertEquals(B, store.roundListings(10, 0).getFirst().winner().orElseThrow().playerId());

            var toNobody = correction(second, 2, null, 9_000_000_000L);
            assertEquals(CommitResult.APPLIED, store.reviseHistory(toNobody, audit(toNobody)));
            assertEquals(A, store.champion().orElseThrow().playerId()); assertEquals(1, store.champion().orElseThrow().defenses());
            assertEquals(0, store.career(B).orElseThrow().championships());
            assertTrue(store.roundListings(10, 0).getFirst().winner().isEmpty());
        }
        try (var store = open()) {
            // The audited replay still reproduces every projection after reopening.
            assertEquals(3, store.roundHistory(second).orElseThrow().edition());
            assertEquals(List.of(A), store.leaderboard(10, 0).stream().map(LeaderboardEntry::playerId).toList());
        }
    }

    @Test void theHonourRollIsEmptyWithoutSettledWinners() throws Exception {
        try (var store = open()) {
            assertEquals(HonourRoll.EMPTY, store.honourRoll());
            end(store, start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A)), RoundResult.Kind.FAILED);
            assertEquals(HonourRoll.EMPTY, store.honourRoll());
        }
    }

    @Test void theHonourRollCountsEveryWinnersChampionshipsAndNamesTheChampionAndRecordHolders() throws Exception {
        try (var store = open()) {
            var both = new Participant[]{human(A, "Alice", SKIN_A), human(B, "Bob", SKIN_B), human(C, "Carol", null)};
            win(store, start(store, RulesConfig.defaults(), false, both), A, 30_000_000_000L);
            win(store, start(store, RulesConfig.defaults(), false, both), A, 25_000_000_000L);
            win(store, start(store, RulesConfig.defaults(), false, both), B, 40_000_000_000L);
            end(store, start(store, RulesConfig.defaults(), false, both), RoundResult.Kind.FAILED);
            var roll = store.honourRoll();
            assertEquals(Map.of(A, 2L, B, 1L), roll.championships());
            assertEquals(Optional.of(B), roll.champion()); assertEquals(Set.of(A), roll.recordHolders());
            assertTrue(roll.honour(C).isEmpty());
            var alice = roll.honour(A).orElseThrow();
            assertEquals(Honour.Glow.AQUA, alice.glow()); assertEquals("★2", alice.badge());
            assertEquals(Honour.Glow.GOLD, roll.honour(B).orElseThrow().glow());
            assertEquals(store.career(A).orElseThrow().championships(), alice.championships());
        }
    }

    @Test void everyoneTiedForTheFastestClearHoldsTheRecord() throws Exception {
        try (var store = open()) {
            // The same millisecond, a few hundred microseconds apart, shares first place.
            win(store, start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A)), A, 20_000_000_000L);
            win(store, start(store, RulesConfig.defaults(), false, human(B, "Bob", SKIN_B)), B, 20_000_400_000L);
            win(store, start(store, RulesConfig.defaults(), false, human(C, "Carol", null)), C, 21_000_000_000L);
            var roll = store.honourRoll();
            assertEquals(Set.of(A, B), roll.recordHolders());
            assertEquals(Optional.of(C), roll.champion());
            assertEquals(Set.of(A, B, C), roll.championships().keySet());
        }
    }

    @Test void anUncertainClearCountsAsAChampionshipButNeverHoldsTheRecord() throws Exception {
        try (var store = open()) {
            win(store, start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A)), A, 30_000_000_000L);
            win(store, start(store, RulesConfig.defaults(), true, human(B, "Bob", null)), B, 5_000_000_000L);
            var roll = store.honourRoll();
            assertEquals(Map.of(A, 1L, B, 1L), roll.championships());
            assertEquals(Optional.of(B), roll.champion()); assertEquals(Set.of(A), roll.recordHolders());
            var bob = roll.honour(B).orElseThrow();
            assertTrue(bob.champion()); assertFalse(bob.recordHolder());
        }
    }

    @Test void anOwnersCorrectionUpdatesTheHonourRoll() throws Exception {
        try (var store = open()) {
            var both = new Participant[]{human(A, "Alice", SKIN_A), human(B, "Bob", SKIN_B)};
            win(store, start(store, RulesConfig.defaults(), false, both), A, 10_000_000_000L);
            UUID second = start(store, RulesConfig.defaults(), false, both);
            win(store, second, A, 12_000_000_000L);
            assertEquals(Map.of(A, 2L), store.honourRoll().championships());

            revise(store, correction(second, 1, B, 9_000_000_000L));
            var roll = store.honourRoll();
            assertEquals(Map.of(A, 1L, B, 1L), roll.championships());
            assertEquals(Optional.of(B), roll.champion()); assertEquals(Set.of(B), roll.recordHolders());

            revise(store, correction(second, 2, null, 9_000_000_000L));
            roll = store.honourRoll();
            assertEquals(Map.of(A, 1L), roll.championships());
            assertEquals(Optional.of(A), roll.champion()); assertEquals(Set.of(A), roll.recordHolders());
        }
    }

    @Test void theCrownNamesTheChampionsRoundAndAPendingWinnerCrownsNobody() throws Exception {
        try (var store = open()) {
            assertTrue(store.honourRoll().crown().isEmpty());
            UUID first = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A));
            win(store, first, A, 10_000_000_000L);
            assertEquals(Optional.of(new HonourRoll.Crown(A, first)), store.honourRoll().crown());
            UUID pending = start(store, RulesConfig.defaults(), false, human(B, "Bob", null));
            winUnattributed(store, pending);
            assertEquals(Optional.of(new HonourRoll.Crown(A, first)), store.honourRoll().crown(), "A winner awaiting verification is crowned by nobody");
        }
    }

    @Test void eachCrownCeremonyIsRecordedOncePerRoundAndPlayer() throws Exception {
        UUID round;
        try (var store = open()) {
            var both = new Participant[]{human(A, "Alice", SKIN_A), human(B, "Bob", SKIN_B)};
            round = start(store, RulesConfig.defaults(), false, both);
            win(store, round, A, 10_000_000_000L);
            assertFalse(store.crownCeremonyPlayed(round, A));
            assertTrue(store.recordCrownCeremony(round, A));
            assertFalse(store.recordCrownCeremony(round, A), "Recorded once");
            assertTrue(store.crownCeremonyPlayed(round, A));
            // An owner who names another winner leaves the new champion's ceremony still to play.
            assertFalse(store.crownCeremonyPlayed(round, B));
            assertThrows(SQLException.class, () -> store.recordCrownCeremony(UUID.randomUUID(), A), "Only a settled round crowns anyone");
        }
        try (var store = open()) { assertTrue(store.crownCeremonyPlayed(round, A), "The ledger survives a restart"); }
    }

    @Test void schemaSevenGainsAnEmptyCrownLedger() throws Exception {
        UUID round;
        try (var store = open()) {
            round = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A));
            win(store, round, A, 10_000_000_000L);
        }
        LegacySchema.downgradeToSeven(db);
        try (var store = open(); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            try (var rows = sql.executeQuery("PRAGMA user_version")) { rows.next(); assertEquals(SqliteRoundStore.SCHEMA_VERSION, rows.getInt(1)); }
            assertFalse(store.crownCeremonyPlayed(round, A), "The champion of before plays once on the next return");
            assertTrue(store.recordCrownCeremony(round, A));
        }
    }

    @Test void aRecordBreakComparesOnlyWithEarlierEligibleClears() throws Exception {
        try (var store = open()) {
            UUID first = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A));
            win(store, first, A, 20_000_000_000L);
            UUID slowerFirst = start(store, RulesConfig.defaults(), false, human(B, "Bob", SKIN_B));
            win(store, slowerFirst, B, 30_000_000_000L);
            UUID personal = start(store, RulesConfig.defaults(), false, human(B, "Bob", SKIN_B));
            win(store, personal, B, 28_500_000_000L);
            UUID equal = start(store, RulesConfig.defaults(), false, human(B, "Bob", SKIN_B));
            win(store, equal, B, 28_500_000_000L);
            UUID uncertain = start(store, RulesConfig.defaults(), true, human(C, "Carol", null));
            win(store, uncertain, C, 1_000_000_000L);
            UUID faster = start(store, RulesConfig.defaults(), false, human(C, "Carol", null));
            win(store, faster, C, 19_750_000_000L);

            assertEquals(RecordBreak.Kind.FIRST_RECORD, store.recordBreak(first).kind());
            assertEquals(20_000, store.recordBreak(first).millis());
            var bobFirst = store.recordBreak(slowerFirst);
            assertEquals(RecordBreak.Kind.PERSONAL_BEST, bobFirst.kind()); assertTrue(bobFirst.fasterByMillis().isEmpty());
            var bobBetter = store.recordBreak(personal);
            assertEquals(RecordBreak.Kind.PERSONAL_BEST, bobBetter.kind()); assertEquals(OptionalLong.of(1_500), bobBetter.fasterByMillis());
            assertEquals(RecordBreak.NONE, store.recordBreak(equal), "Equalling one's own best breaks nothing");
            assertEquals(RecordBreak.NONE, store.recordBreak(uncertain), "An uncertain time never counts");
            var carol = store.recordBreak(faster);
            assertEquals(RecordBreak.Kind.NEW_RECORD, carol.kind()); assertEquals(OptionalLong.of(250), carol.fasterByMillis());
            assertEquals(RecordBreak.NONE, store.recordBreak(UUID.randomUUID()));
            // Later rounds never change what a round did.
            win(store, start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A)), A, 1_000_000_000L);
            assertEquals(RecordBreak.Kind.FIRST_RECORD, store.recordBreak(first).kind());
            assertEquals(carol, store.recordBreak(faster));
        }
    }

    @Test void theScoreCardNamesItsHighlightsFromSettledRecordsAndItsVersion() throws Exception {
        try (var store = open()) {
            UUID round = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", SKIN_B),
                    player(C, "Carol", ParticipantRole.MONSTER_LOBBY, 1, null, new MonsterKills(2, 150)), human(D, "Dave", null));
            progress(store, round, B, "Bob", 50_000_000_000L);
            progress(store, round, A, "Alice", 60_000_000_000L);
            advance(store, round, 200, human(D, "Dave", null), 2);
            advance(store, round, 300, human(D, "Dave", null), 3);
            hit(store, round, byHuman(B), 50); hit(store, round, byHuman(A), 40); hit(store, round, byHuman(B), 30);
            hit(store, round, null, 500); hit(store, round, byMonster(C), 300);
            var look = new FinisherLook(A, Arrays.asList("helmet", null, "", "boots", "sword", null), "sword");
            win(store, round, A, 70_000_000_000L, look);

            var card = store.roundCard(round).orElseThrow();
            assertEquals(Optional.of(VERSION), card.rushOrRotVersion()); assertEquals(4, card.participantCount());
            assertEquals(A, card.winner().orElseThrow().playerId()); assertEquals(SKIN_A, card.winner().orElseThrow().skin());
            assertEquals(B, card.highlights().endPioneer().orElseThrow().playerId());
            var slayer = card.highlights().dragonSlayer().orElseThrow();
            assertEquals(B, slayer.playerId()); assertEquals(80, slayer.firstDragonDamage(), "Pending and monster damage count for nobody");
            assertEquals(C, card.highlights().topHunter().orElseThrow().playerId());
            var revived = card.highlights().mostRevived().orElseThrow();
            assertEquals(D, revived.playerId()); assertEquals(2, revived.revivalCount()); assertEquals(300, revived.lastRevivalNanos());
            assertEquals(41, store.participantRecord(round, A).orElseThrow().firstDragonDamage());
            assertEquals(0, store.participantRecord(round, C).orElseThrow().firstDragonDamage());
            assertEquals(Optional.of(look), card.finisher());
            assertTrue(store.roundCard(UUID.randomUUID()).isEmpty());

            // The winner's own top damage leaves the title empty.
            UUID own = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", SKIN_B));
            hit(store, own, byHuman(A), 100); hit(store, own, byHuman(B), 50);
            win(store, own, A, 80_000_000_000L);
            assertTrue(store.roundCard(own).orElseThrow().highlights().dragonSlayer().isEmpty());

            // A failed round still has its titles, but no dragon to slay.
            UUID failed = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A),
                    player(C, "Carol", ParticipantRole.MONSTER_LOBBY, 1, null, new MonsterKills(1, 10)));
            hit(store, failed, byHuman(A), 10);
            end(store, failed, RoundResult.Kind.FAILED);
            var titles = store.roundCard(failed).orElseThrow().highlights();
            assertEquals(C, titles.topHunter().orElseThrow().playerId()); assertTrue(titles.dragonSlayer().isEmpty());
        }
    }

    @Test void everyDragonHitCountsBeyondTheEvidenceQueryBound() throws Exception {
        try (var store = open()) {
            UUID round = start(store, RulesConfig.defaults(), false, human(A, "Alice", null), human(B, "Bob", null));
            for (int i = 0; i < 1_100; i++) hit(store, round, byHuman(B), 1);
            hit(store, round, byHuman(A), 500);
            win(store, round, A, 10_000_000_000L);
            assertEquals(1_000, store.evidence(round, "COMBAT", 1_000).size());
            var slayer = store.roundCard(round).orElseThrow().highlights().dragonSlayer().orElseThrow();
            assertEquals(B, slayer.playerId()); assertEquals(1_100, slayer.firstDragonDamage());
        }
    }

    @Test void aCareerSumsEverySettledRoundOfAnyPlayer() throws Exception {
        try (var store = open()) {
            assertTrue(store.career(A).isEmpty());
            UUID first = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A));
            progress(store, first, A, "Alice", 5_000_000_000L);
            win(store, first, A, 10_000_000_000L);
            end(store, start(store, RulesConfig.defaults(), false, human(B, "Bob", null),
                    player(A, "Alice", ParticipantRole.MONSTER_LOBBY, 1, null, new MonsterKills(3, 40))), RoundResult.Kind.FAILED);
            win(store, start(store, RulesConfig.defaults(), true, human(A, "Alicia", null)), A, 3_000_000_000L);
            win(store, start(store, RulesConfig.defaults(), false, human(B, "Bob", null)), B, 5_000_000_000L);
            start(store, RulesConfig.defaults(), false, human(A, "Unsettled", null));

            var career = store.career(A).orElseThrow();
            assertEquals("Alicia", career.latestName()); assertEquals(SKIN_A, career.latestSkin(), "The latest skin known");
            assertEquals(3, career.roundsPlayed()); assertEquals(2, career.championships());
            assertEquals(first, career.personalBest().orElseThrow().roundId()); assertEquals(Optional.of(2), career.rank());
            assertEquals(1, career.endRounds()); assertEquals(3, career.monsterKills());
            var other = store.career(B).orElseThrow();
            assertEquals(Optional.of(1), other.rank()); assertEquals(2, other.roundsPlayed()); assertNull(other.latestSkin());
            assertTrue(store.career(C).isEmpty());
        }
    }

    @Test void theArchiveFindsSettledRoundsAcrossGapsWithEveryParticipantAndTheLook() throws Exception {
        try (var store = open()) {
            assertTrue(store.latestArchiveRound().isEmpty());
            var look = new FinisherLook(A, Arrays.asList("h", null, null, null, "m", null), null);
            UUID first = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", SKIN_B), human(C, "Cid", null));
            win(store, first, A, 1_000_000_000L, look);
            start(store, RulesConfig.defaults(), false, human(A, "Alice", null)); // sequence 2 never settles
            UUID third = start(store, RulesConfig.defaults(), false, human(B, "Bob", null));
            end(store, third, RoundResult.Kind.FAILED);
            start(store, RulesConfig.defaults(), false, human(A, "Alice", null)); // sequence 4 is still running

            var latest = store.latestArchiveRound().orElseThrow();
            assertEquals(third, latest.round().roundId()); assertTrue(latest.finisher().isEmpty());
            assertEquals(List.of(B), latest.participants().stream().map(ParticipantRecord::playerId).toList());

            var at = store.archiveRoundAt(1).orElseThrow();
            assertEquals(first, at.round().roundId()); assertEquals(Optional.of(look), at.finisher());
            assertEquals(List.of(A, B, C), at.participants().stream().map(ParticipantRecord::playerId).toList());
            assertTrue(store.archiveRoundAt(2).isEmpty()); assertTrue(store.archiveRoundAt(99).isEmpty());

            assertEquals(third, store.archiveRoundAfter(1).orElseThrow().round().roundId());
            assertEquals(third, store.archiveRoundAfter(2).orElseThrow().round().roundId());
            assertTrue(store.archiveRoundAfter(3).isEmpty());
            assertEquals(first, store.archiveRoundBefore(3).orElseThrow().round().roundId());
            assertEquals(first, store.archiveRoundBefore(2).orElseThrow().round().roundId());
            assertTrue(store.archiveRoundBefore(1).isEmpty());

            assertEquals(3, store.nextHistoryAfter(1).orElseThrow().sequence());
            assertTrue(store.nextHistoryAfter(3).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> store.nextHistoryAfter(0));
            assertThrows(IllegalArgumentException.class, () -> store.archiveRoundAfter(0));
        }
    }

    @Test void theArchiveRoundVerifiesItsHistoryAndLeavesNoTransactionOpenOnFailure() throws Exception {
        try (var store = open(); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            UUID round = start(store, RulesConfig.defaults(), false, human(A, "Alice", null));
            win(store, round, A, 1_000_000_000L);
            sql.execute("UPDATE history_rounds SET challenge_millis=999");
            assertThrows(SQLException.class, store::latestArchiveRound);
            assertThrows(SQLException.class, () -> store.archiveRoundAt(1));
            // The failed read ended its transaction: the store still writes.
            start(store, RulesConfig.defaults(), false, human(A, "Alice", null));
        }
    }

    @Test void theFinishersLookIsKeptWithTheTerminalAndItsIntegrityChecked() throws Exception {
        try (var store = open(); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            UUID refused = start(store, RulesConfig.defaults(), false, human(A, "Alice", null), human(B, "Bob", null));
            var wrong = new FinisherLook(B, Collections.nCopies(6, null), null);
            assertThrows(IllegalArgumentException.class, () -> win(store, refused, A, 1_000_000_000L, wrong));
            assertTrue(store.roundHistory(refused).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> new FinisherLook(A, List.of("a"), null));

            UUID round = start(store, RulesConfig.defaults(), false, human(A, "Alice", null));
            var look = new FinisherLook(A, Arrays.asList("h", "c", "l", "f", "m".repeat(70_000 / 2), null), null);
            win(store, round, A, 1_000_000_000L, look);
            assertEquals(look, store.terminal(round).orElseThrow().finisher());
            assertEquals(Optional.of(look), store.finisherLook(round));
            UUID bare = start(store, RulesConfig.defaults(), false, human(A, "Alice", null));
            win(store, bare, A, 1_000_000_000L);
            assertNull(store.terminal(bare).orElseThrow().finisher()); assertTrue(store.roundCard(bare).orElseThrow().finisher().isEmpty());

            sql.execute("UPDATE round_finishers SET player_id='" + B + "'");
            assertThrows(SQLException.class, () -> store.finisherLook(round));
            sql.execute("UPDATE round_finishers SET player_id='" + A + "',payload_digest=zeroblob(32)");
            assertThrows(SQLException.class, () -> store.finisherLook(round));
            assertThrows(SQLException.class, () -> store.terminal(round));
        }
    }

    @Test void theIndexedWinnerMustMatchItsHistory() throws Exception {
        try (var store = open(); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            UUID round = start(store, RulesConfig.defaults(), false, human(A, "Alice", null), human(B, "Bob", null));
            win(store, round, A, 1_000_000_000L);
            sql.execute("UPDATE history_rounds SET winner_id='" + B + "'");
            assertThrows(SQLException.class, () -> store.roundHistory(round));
            assertThrows(SQLException.class, () -> store.leaderboard(10, 0));
            sql.execute("UPDATE history_rounds SET winner_id=NULL");
            assertThrows(SQLException.class, () -> store.roundHistory(round));
        }
    }

    @Test void aNewRecordIsAnEligibleClearFasterThanEveryEarlierOne() throws Exception {
        try (var store = open()) {
            UUID first = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A));
            win(store, first, A, 20_000_000_000L);
            UUID slower = start(store, RulesConfig.defaults(), false, human(B, "Bob", SKIN_B));
            win(store, slower, B, 25_000_000_000L);
            UUID uncertain = start(store, RulesConfig.defaults(), true, human(B, "Bob", SKIN_B));
            win(store, uncertain, B, 1_000_000_000L);
            UUID equal = start(store, RulesConfig.defaults(), false, human(C, "Carol", null));
            win(store, equal, C, 20_000_000_000L);
            UUID failed = start(store, RulesConfig.defaults(), false, human(C, "Carol", null));
            end(store, failed, RoundResult.Kind.FAILED);
            UUID pending = start(store, RulesConfig.defaults(), false, human(C, "Carol", null));
            winUnattributed(store, pending);
            UUID faster = start(store, RulesConfig.defaults(), false, human(D, "Dave", null));
            win(store, faster, D, 19_999_000_000L);
            assertTrue(store.recordBreak(first).serverRecord(), "The server's first eligible clear is a record");
            assertFalse(store.recordBreak(slower).serverRecord());
            assertFalse(store.recordBreak(uncertain).serverRecord(), "An uncertain time never sets one");
            assertFalse(store.recordBreak(equal).serverRecord(), "Equalling is not beating");
            assertFalse(store.recordBreak(failed).serverRecord()); assertFalse(store.recordBreak(pending).serverRecord());
            assertTrue(store.recordBreak(faster).serverRecord(), "Beaten by a millisecond");
            assertFalse(store.recordBreak(UUID.randomUUID()).serverRecord());
            // A later faster clear does not take a record away from the round that set it.
            UUID fastest = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A));
            win(store, fastest, A, 1_000_000_000L);
            assertTrue(store.recordBreak(first).serverRecord()); assertTrue(store.recordBreak(fastest).serverRecord());

            var facts = store.reportFacts(faster, A).orElseThrow();
            assertEquals(faster, facts.round().roundId()); assertTrue(facts.newRecord());
            assertEquals(List.of(D), facts.participants().stream().map(ParticipantRecord::playerId).toList());
            assertEquals(List.of(A, D, C), facts.fastest().stream().map(LeaderboardEntry::playerId).toList().subList(0, 3));
            assertTrue(facts.fastest().size() <= dev.rushorrot.core.book.HistoryBookComposer.BOARD_SIZE);
            assertEquals(Optional.of(1), facts.reader().orElseThrow().rank());
            assertTrue(store.reportFacts(faster, UUID.randomUUID()).orElseThrow().reader().isEmpty());
            assertTrue(store.reportFacts(UUID.randomUUID(), A).isEmpty());
        }
    }

    @Test void schemaSixKeepsOnlyFirstVolumeClaimsAsTheAutomaticLedger() throws Exception {
        UUID round;
        try (var store = open()) {
            round = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", null));
            win(store, round, A, 10_000_000_000L);
            store.ensureAutomaticBookClaim(A, round, 1);
            store.ensureAutomaticBookClaim(B, round, 1); store.markBookDelivered(B, round, 1);
        }
        LegacySchema.downgradeToSix(db);
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db)) {
            LegacySchema.insertVolumeClaim(raw, A.toString(), round.toString(), 1, 2, true);
        }
        try (var store = open(); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            try (var rows = sql.executeQuery("PRAGMA user_version")) { rows.next(); assertEquals(SqliteRoundStore.SCHEMA_VERSION, rows.getInt(1)); }
            var columns = new HashSet<String>();
            try (var rows = sql.executeQuery("PRAGMA table_info(book_deliveries)")) { while (rows.next()) columns.add(rows.getString("name")); }
            assertFalse(columns.contains("volume"));
            try (var rows = sql.executeQuery("SELECT COUNT(*) FROM book_deliveries")) { rows.next(); assertEquals(2, rows.getInt(1)); }
            assertFalse(store.latestAutomaticBookClaim(A).orElseThrow().delivered(), "The second volume's delivery is not the report's");
            assertTrue(store.latestAutomaticBookClaim(B).orElseThrow().delivered());
            assertTrue(store.markBookDelivered(A, round, 1));
            assertTrue(store.ensureAutomaticBookClaim(A, round, 1).orElseThrow().delivered());
        }
        // A tampered legacy claim fails the migration instead of being carried over.
        LegacySchema.downgradeToSix(db);
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            sql.execute("UPDATE book_deliveries SET delivered=0");
        }
        assertThrows(SQLException.class, this::open);
    }

    @Test void aCleanlyStoppedSchemaSixServerIsInspectedWithoutMigratingIt() throws Exception {
        UUID round;
        try (var store = open()) {
            round = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A));
            var before = current(store, round);
            var stopped = new RoundSnapshot(round, before.sequence(), before.seed(), 1, before.rules(), RoundPhase.RUNNING,
                    PauseReason.NONE, 200, 0, before.participants(), true, false, null);
            assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, 0, 1, RoundSnapshotCodec.encode(stopped),
                    UUID.randomUUID(), "CLEAN_SHUTDOWN")));
        }
        LegacySchema.downgradeToSix(db);
        var inspected = SqliteRoundStore.inspectLatest(db).orElseThrow();
        assertEquals(round, inspected.roundId());
        assertEquals(1, inspected.version());
        assertTrue(inspected.cleanShutdown(), "The startup checkpoint sees the clean stop, not a crash to recover");
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement();
                var rows = sql.executeQuery("PRAGMA user_version")) {
            rows.next(); assertEquals(6, rows.getInt(1), "Inspection never migrates");
        }
        try (var store = open(); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement();
                var rows = sql.executeQuery("PRAGMA user_version")) {
            rows.next(); assertEquals(SqliteRoundStore.SCHEMA_VERSION, rows.getInt(1), "A read-write open migrates as usual");
        }
        // Below the oldest inspectable schema the snapshot tables may differ, so inspection still refuses.
        LegacySchema.downgradeToFive(db);
        assertThrows(SQLException.class, () -> SqliteRoundStore.inspectLatest(db));
    }

    @Test void schemaFiveMigratesToOneBoardReplayingCorrectionsUnderTheNewTrustRule() throws Exception {
        UUID first, vetoed, stranger, verified, named, failed, active; byte[] activePayload;
        try (var store = open()) {
            first = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", null));
            win(store, first, A, 10_000_000_000L);
            // An owner struck a cheating clear: it must not come back as a trusted record.
            vetoed = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", null));
            win(store, vetoed, A, 5_000_000_000L);
            revise(store, legacyCorrection(vetoed, 1, null, 5_000_000_000L));
            // Schema 5 never checked a corrected winner against the round's participants.
            stranger = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", null));
            win(store, stranger, A, 30_000_000_000L);
            revise(store, legacyCorrection(stranger, 1, B, 25_000_000_000L));
            verified = start(store, RulesConfig.defaults(), true, human(A, "Alice", SKIN_A));
            win(store, verified, A, 7_000_000_000L);
            revise(store, new HistoryRevision(UUID.randomUUID(), verified, 1, new RoundResult(RoundResult.Kind.COMPLETED, A, "checked"),
                    7_000_000_000L, false, HistoryRevision.Action.VERIFY));
            named = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", null));
            win(store, named, A, 20_000_000_000L, new FinisherLook(A, Collections.nCopies(6, null), "bow"));
            revise(store, legacyCorrection(named, 1, B, 15_000_000_000L));
            store.ensureAutomaticBookClaim(A, named, 2);
            failed = start(store, RulesConfig.defaults(), false, human(B, "Bob", null));
            end(store, failed, RoundResult.Kind.FAILED);
            active = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A));
            activePayload = store.load(active).orElseThrow().payload();
        }
        LegacySchema.downgradeToFive(db);
        List<List<Object>> verification;
        try (var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            sql.execute("DELETE FROM participant_records WHERE round_id='" + stranger + "' AND player_id='" + B + "'");
            verification = revisionRows(sql, verified);
        }
        try (var store = open(); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            try (var rows = sql.executeQuery("PRAGMA user_version")) { rows.next(); assertEquals(SqliteRoundStore.SCHEMA_VERSION, rows.getInt(1)); }
            var columns = new HashSet<String>();
            try (var rows = sql.executeQuery("PRAGMA table_info(history_rounds)")) { while (rows.next()) columns.add(rows.getString("name")); }
            assertFalse(columns.contains("rules_fingerprint")); assertTrue(columns.containsAll(Set.of("winner_id", "rush_or_rot_version")));
            try (var rows = sql.executeQuery("SELECT COUNT(*) FROM sqlite_master WHERE name='history_leaderboard'")) { rows.next(); assertEquals(0, rows.getInt(1)); }

            var struck = store.roundHistory(vetoed).orElseThrow();
            assertEquals(2, struck.edition()); assertTrue(struck.effectiveWinner().isEmpty()); assertFalse(struck.leaderboardEligible());
            var demoted = store.roundHistory(stranger).orElseThrow();
            assertEquals(2, demoted.edition()); assertNull(demoted.result().winner()); assertFalse(demoted.trustedWinner());
            assertNull(store.historyRevisions(stranger, 10, 0).getFirst().result().winner());
            var crowned = store.roundHistory(named).orElseThrow();
            assertEquals(2, crowned.edition()); assertEquals(Optional.of(B), crowned.effectiveWinner());
            assertTrue(crowned.timingUncertain()); assertFalse(crowned.leaderboardEligible());
            assertEquals(1, store.historyRevisions(named, 10, 0).size()); assertEquals(1, store.audits(named, 10, 0).size());
            assertEquals(2, store.latestAutomaticBookClaim(A).orElseThrow().edition(), "Book claims stay");
            assertEquals(verification, revisionRows(sql, verified), "A verification chain is untouched");
            assertEquals(Optional.of(A), store.roundHistory(verified).orElseThrow().effectiveWinner());

            // Alice's struck 5 s clear stays off the board; her verified 7 s clear leads it.
            var board = store.leaderboard(10, 0);
            assertEquals(List.of(A), board.stream().map(LeaderboardEntry::playerId).toList());
            assertEquals(verified, board.getFirst().round().roundId());
            var champion = store.champion().orElseThrow();
            assertEquals(B, champion.playerId()); assertEquals(named, champion.round().roundId()); assertEquals(1, champion.defenses());
            assertEquals(2, store.career(A).orElseThrow().championships()); assertEquals(1, store.career(B).orElseThrow().championships());
            assertEquals(B, store.roundCard(named).orElseThrow().winner().orElseThrow().playerId());
            assertTrue(store.roundCard(stranger).orElseThrow().winner().isEmpty());
            // Older rounds record no version, skin or look; their schema-5 participant records still read.
            assertTrue(store.roundCard(first).orElseThrow().rushOrRotVersion().isEmpty());
            assertNull(store.participantRecord(first, A).orElseThrow().skin());
            assertTrue(store.finisherLook(named).isEmpty());
            assertEquals(1, store.history(10, 0).stream().filter(h -> h.roundId().equals(failed)).count());
            assertArrayEquals(activePayload, store.load(active).orElseThrow().payload());

            // The active round settles under the new schema with its version and skins.
            advance(store, active, 500, human(A, "Alice", SKIN_A), 1);
            win(store, active, A, 6_000_000_000L);
            assertEquals(Optional.of(VERSION), store.roundCard(active).orElseThrow().rushOrRotVersion());
            assertEquals(SKIN_A, store.participantRecord(active, A).orElseThrow().skin());
            assertEquals(6_000, store.leaderboard(10, 0).getFirst().challengeMillis());
        }
        try (var store = open()) {
            // Every rewritten chain still replays after reopening, and a later correction extends it.
            var again = correction(named, 2, A, 15_000_000_000L);
            assertEquals(CommitResult.APPLIED, store.reviseHistory(again, audit(again)));
            assertEquals(A, store.champion().orElseThrow().playerId());
            assertEquals(3, store.roundHistory(named).orElseThrow().edition());
        }
    }

    // ---- Voided results ---------------------------------------------------------------------------------------------

    @Test void aVoidedRoundCountsAsUnclearedUntilItsUndoingRestoresItExactly() throws Exception {
        UUID first, record, later; RoundHistory before;
        try (var store = open(); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            first = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", SKIN_B));
            win(store, first, A, 20_000_000_000L);
            record = start(store, RulesConfig.defaults(), false, human(B, "Bob", SKIN_B), human(A, "Alice", SKIN_A));
            progress(store, record, B, "Bob", 5_000_000_000L);
            win(store, record, B, 10_000_000_000L);
            before = store.roundHistory(record).orElseThrow();
            assertEquals(B, store.champion().orElseThrow().playerId());

            revise(store, revision(store, record, HistoryRevision.Action.VOID));
            var voided = store.roundHistory(record).orElseThrow();
            assertTrue(voided.voided()); assertFalse(voided.corrected()); assertEquals(2, voided.edition());
            assertEquals(before.result(), voided.result(), "The result stays on record");
            assertEquals(before.challengeNanos(), voided.challengeNanos()); assertTrue(voided.effectiveWinner().isEmpty());
            try (var rows = sql.executeQuery("SELECT eligible,winner_id,trusted_winner FROM history_rounds WHERE round_id='" + record + "'")) {
                rows.next(); assertFalse(rows.getBoolean(1)); assertNull(rows.getString(2)); assertTrue(rows.getBoolean(3), "Trust is kept for the undoing");
            }
            assertEquals(List.of(A), store.leaderboard(10, 0).stream().map(LeaderboardEntry::playerId).toList());
            assertEquals(1, store.leaderboardSize());
            var champion = store.champion().orElseThrow();
            assertEquals(A, champion.playerId()); assertEquals(first, champion.round().roundId(), "The podium falls back to the last champion");
            var roll = store.honourRoll();
            assertEquals(Map.of(A, 1L), roll.championships()); assertEquals(Optional.of(new HonourRoll.Crown(A, first)), roll.crown());
            assertEquals(Set.of(A), roll.recordHolders());
            var bob = store.career(B).orElseThrow();
            assertEquals(2, bob.roundsPlayed(), "Taking part still counts"); assertEquals(1, bob.endRounds());
            assertEquals(0, bob.championships()); assertTrue(bob.personalBest().isEmpty()); assertTrue(bob.rank().isEmpty());
            assertEquals(RecordBreak.NONE, store.recordBreak(record));
            var listing = store.roundListings(10, 0).getFirst();
            assertEquals(record, listing.round().roundId()); assertTrue(listing.round().voided()); assertTrue(listing.winner().isEmpty());
            assertTrue(store.archiveRoundAt(2).orElseThrow().round().voided());
            assertTrue(store.roundCard(record).orElseThrow().winner().isEmpty());
            assertEquals(OptionalLong.of(20_000), store.recordBefore(3), "A voided clear is no record to race against");

            later = start(store, RulesConfig.defaults(), false, human(C, "Carol", null));
            win(store, later, C, 15_000_000_000L);
            var carol = store.recordBreak(later);
            assertEquals(RecordBreak.Kind.NEW_RECORD, carol.kind()); assertEquals(OptionalLong.of(5_000), carol.fasterByMillis());

            revise(store, revision(store, record, HistoryRevision.Action.UNVOID));
            var restored = store.roundHistory(record).orElseThrow();
            assertEquals(new RoundHistory(before.roundId(), before.sequence(), before.seed(), before.rules(), before.result(),
                    before.challengeNanos(), before.timingUncertain(), before.trustedWinner(), 3, before.advancementSetFingerprints()), restored);
            assertEquals(List.of(B, C, A), store.leaderboard(10, 0).stream().map(LeaderboardEntry::playerId).toList());
            assertEquals(Optional.of(new HonourRoll.Crown(C, later)), store.honourRoll().crown());
            assertEquals(1, store.career(B).orElseThrow().championships());
            assertEquals(RecordBreak.Kind.NEW_RECORD, store.recordBreak(record).kind());
            assertEquals(RecordBreak.Kind.PERSONAL_BEST, store.recordBreak(later).kind(), "Restored, the record stands before the later clear");
            assertEquals(List.of(HistoryRevision.Action.UNVOID, HistoryRevision.Action.VOID),
                    store.historyRevisions(record, 10, 0).stream().map(HistoryRevision::action).toList());
        }
        try (var store = open()) {
            assertEquals(3, store.roundHistory(record).orElseThrow().edition(), "The chain replays after a restart");
            assertFalse(store.roundHistory(record).orElseThrow().voided());
        }
    }

    @Test void onlyACompletedRoundIsVoidedOnceAndAVoidedRoundTakesNoOtherRevision() throws Exception {
        try (var store = open()) {
            UUID failed = start(store, RulesConfig.defaults(), false, human(A, "Alice", null));
            end(store, failed, RoundResult.Kind.FAILED);
            var fail = revision(store, failed, HistoryRevision.Action.VOID);
            assertThrows(IllegalArgumentException.class, () -> store.reviseHistory(fail, audit(fail)));
            UUID aborted = start(store, RulesConfig.defaults(), false, human(A, "Alice", null));
            end(store, aborted, RoundResult.Kind.ABORTED);
            var abort = revision(store, aborted, HistoryRevision.Action.VOID);
            assertThrows(IllegalArgumentException.class, () -> store.reviseHistory(abort, audit(abort)));

            UUID pending = start(store, RulesConfig.defaults(), false, human(B, "Bob", null));
            winUnattributed(store, pending);
            var unvoid = revision(store, pending, HistoryRevision.Action.UNVOID);
            assertThrows(IllegalArgumentException.class, () -> store.reviseHistory(unvoid, audit(unvoid)), "Nothing to restore");
            revise(store, revision(store, pending, HistoryRevision.Action.VOID));
            assertTrue(store.roundHistory(pending).orElseThrow().voided(), "A clear awaiting its winner can be voided too");
            var again = revision(store, pending, HistoryRevision.Action.VOID);
            assertThrows(IllegalArgumentException.class, () -> store.reviseHistory(again, audit(again)));
            var correct = correction(pending, 2, B, 5_000_000_000L);
            assertThrows(IllegalArgumentException.class, () -> store.reviseHistory(correct, audit(correct)), "Restore before correcting");

            UUID clear = start(store, RulesConfig.defaults(), false, human(C, "Carol", null));
            win(store, clear, C, 9_000_000_000L);
            revise(store, revision(store, clear, HistoryRevision.Action.VOID));
            var verify = new HistoryRevision(UUID.randomUUID(), clear, 2, new RoundResult(RoundResult.Kind.COMPLETED, C, "checked"),
                    9_000_000_000L, false, HistoryRevision.Action.VERIFY);
            assertThrows(IllegalArgumentException.class, () -> store.reviseHistory(verify, audit(verify)), "Restore before verifying");
            var current = store.roundHistory(clear).orElseThrow();
            for (var changed : List.of(
                    new HistoryRevision(UUID.randomUUID(), clear, 2, current.result(), 1_000_000_000L, false, HistoryRevision.Action.UNVOID),
                    new HistoryRevision(UUID.randomUUID(), clear, 2, current.result(), current.challengeNanos(), true, HistoryRevision.Action.UNVOID),
                    new HistoryRevision(UUID.randomUUID(), clear, 2, new RoundResult(RoundResult.Kind.COMPLETED, A, "other"),
                            current.challengeNanos(), false, HistoryRevision.Action.UNVOID))) {
                assertThrows(IllegalArgumentException.class, () -> store.reviseHistory(changed, audit(changed)), "An undoing changes nothing else");
            }
            var stale = new HistoryRevision(UUID.randomUUID(), clear, 1, current.result(), current.challengeNanos(), false, HistoryRevision.Action.UNVOID);
            assertEquals(CommitResult.STALE, store.reviseHistory(stale, audit(stale)));
            assertEquals(1, store.audits(clear, 10, 0).size(), "Refusals leave no audit");
            assertTrue(store.audits(failed, 10, 0).isEmpty());
            var restore = revision(store, clear, HistoryRevision.Action.UNVOID);
            revise(store, restore);
            assertEquals(CommitResult.DUPLICATE, store.reviseHistory(restore, audit(restore)));
            var twice = revision(store, clear, HistoryRevision.Action.UNVOID);
            assertThrows(IllegalArgumentException.class, () -> store.reviseHistory(twice, audit(twice)));
            revise(store, new HistoryRevision(UUID.randomUUID(), clear, 3, verify.result(), verify.challengeNanos(), false,
                    HistoryRevision.Action.VERIFY));
            assertTrue(store.roundHistory(clear).orElseThrow().leaderboardEligible(), "Restored, the round verifies as usual");
        }
    }

    @Test void theCorrectedAndVoidedFlagsReplayFromTheRevisionsAndTamperingIsCaught() throws Exception {
        try (var store = open(); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            UUID round = start(store, RulesConfig.defaults(), false, human(A, "Alice", null), human(B, "Bob", null));
            win(store, round, A, 9_000_000_000L);
            assertFalse(store.roundHistory(round).orElseThrow().corrected());
            revise(store, correction(round, 1, B, 8_000_000_000L));
            assertTrue(store.roundHistory(round).orElseThrow().corrected());
            revise(store, revision(store, round, HistoryRevision.Action.VOID));
            var voided = store.roundHistory(round).orElseThrow();
            assertTrue(voided.corrected()); assertTrue(voided.voided());
            sql.execute("UPDATE history_rounds SET corrected=0");
            assertThrows(SQLException.class, () -> store.roundHistory(round));
            sql.execute("UPDATE history_rounds SET corrected=1");
            sql.execute("UPDATE history_rounds SET voided=0");
            assertThrows(SQLException.class, () -> store.roundHistory(round), "The digest covers the voided flag");
            sql.execute("UPDATE history_rounds SET voided=1");
            assertTrue(store.roundHistory(round).orElseThrow().voided());
            revise(store, revision(store, round, HistoryRevision.Action.UNVOID));
            assertTrue(store.roundHistory(round).orElseThrow().corrected(), "Restored, the round is still the corrected one");
            assertEquals(B, store.champion().orElseThrow().playerId());
        }
    }

    @Test void schemaEightGainsTheHistoryFlagsAndTheSeasonTableAndRepeatsSafely() throws Exception {
        UUID corrected, plain;
        try (var store = open()) {
            corrected = start(store, RulesConfig.defaults(), false, human(A, "Alice", null), human(B, "Bob", null));
            win(store, corrected, A, 9_000_000_000L);
            revise(store, correction(corrected, 1, B, 8_000_000_000L));
            plain = start(store, RulesConfig.defaults(), false, human(A, "Alice", null));
            win(store, plain, A, 7_000_000_000L);
        }
        LegacySchema.downgradeToEight(db);
        try (var store = open(); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            try (var rows = sql.executeQuery("PRAGMA user_version")) { rows.next(); assertEquals(SqliteRoundStore.SCHEMA_VERSION, rows.getInt(1)); }
            assertTrue(store.roundHistory(corrected).orElseThrow().corrected(), "An earlier correction is found again");
            assertFalse(store.roundHistory(plain).orElseThrow().corrected());
            assertFalse(store.roundHistory(plain).orElseThrow().voided());
            assertEquals(List.of(Season.FIRST), store.seasons());
            assertEquals(2, store.leaderboard(10, 0).size());
            // A migration interrupted after its DDL but before the version bump runs again over its own result.
            sql.execute("PRAGMA user_version=8");
        }
        try (var store = open()) {
            assertTrue(store.roundHistory(corrected).orElseThrow().corrected());
            revise(store, revision(store, plain, HistoryRevision.Action.VOID));
            assertEquals(1, store.leaderboard(10, 0).size());
        }
    }

    // ---- Seasons ----------------------------------------------------------------------------------------------------

    @Test void aSeasonStartsAfterTheCurrentOneAndNeverTakesASettledRound() throws Exception {
        try (var store = open()) {
            assertEquals(List.of(Season.FIRST), store.seasons());
            assertEquals(Season.FIRST, store.currentSeason()); assertEquals(Season.FIRST, store.seasonOf(7));
            UUID first = start(store, RulesConfig.defaults(), false, human(A, "Alice", null));
            win(store, first, A, 9_000_000_000L);
            UUID running = start(store, RulesConfig.defaults(), false, human(A, "Alice", null));
            assertThrows(IllegalArgumentException.class, () -> store.startSeason(1, seasonAudit()), "Not after the first season's first round");
            assertThrows(IllegalArgumentException.class, () -> store.startSeason(0, seasonAudit()));

            assertThrows(IllegalArgumentException.class, () -> store.startSeason(2, seasonAudit()), "A round under way keeps its season");
            assertThrows(IllegalArgumentException.class, () -> store.startSeason(9, seasonAudit()), "Only the next round may open it");
            var mislabelled = new AdminAudit(UUID.randomUUID(), null, "owner", "ABORT", "新赛季开始", "", "", 5_000);
            assertThrows(IllegalArgumentException.class, () -> store.startSeason(3, mislabelled), "Only a NEW_SEASON audit starts one");
            var audit = seasonAudit();
            assertEquals(CommitResult.APPLIED, store.startSeason(3, audit), "A season started mid-round opens with the next one");
            assertEquals(CommitResult.DUPLICATE, store.startSeason(3, audit));
            assertThrows(EventCollisionException.class, () -> store.startSeason(4, audit));
            var second = new Season(2, 3, audit.occurredAtEpochMillis());
            assertEquals(List.of(Season.FIRST, second), store.seasons());
            assertEquals(second, store.currentSeason());
            assertEquals(Season.FIRST, store.seasonOf(2)); assertEquals(second, store.seasonOf(3)); assertEquals(second, store.seasonOf(99));
            assertEquals(List.of(audit), store.audits(null, 10, 0));
            assertThrows(IllegalArgumentException.class, () -> store.startSeason(3, seasonAudit()), "Not after the current season's first");

            win(store, running, A, 8_000_000_000L);
            UUID third = start(store, RulesConfig.defaults(), false, human(B, "Bob", null));
            end(store, third, RoundResult.Kind.FAILED);
            assertThrows(IllegalArgumentException.class, () -> store.startSeason(3, seasonAudit()), "Round 3 has settled");
            assertEquals(1, store.audits(null, 10, 0).size(), "A refused season leaves no audit");
            assertEquals(CommitResult.APPLIED, store.startSeason(4, seasonAudit()));
            assertEquals(3, store.currentSeason().number());
            assertThrows(IllegalArgumentException.class, () -> store.leaderboard(4, 10, 0), "A season that has not started");
        }
        try (var store = open(); var raw = DriverManager.getConnection("jdbc:sqlite:" + db); var sql = raw.createStatement()) {
            assertEquals(3, store.seasons().size(), "Seasons survive a restart");
            sql.execute("UPDATE seasons SET first_sequence=2 WHERE number=2");
            assertThrows(SQLException.class, store::seasons, "A season must match its audit");
        }
    }

    @Test void everyBoardTitleCareerAndArchivePageCountsOneSeason() throws Exception {
        try (var store = open()) {
            UUID one = start(store, RulesConfig.defaults(), false, human(A, "Alice", SKIN_A), human(B, "Bob", null));
            win(store, one, A, 20_000_000_000L);
            UUID two = start(store, RulesConfig.defaults(), false, human(B, "Bob", null), human(A, "Alice", SKIN_A));
            win(store, two, B, 10_000_000_000L);
            assertEquals(CommitResult.APPLIED, store.startSeason(3, seasonAudit()));

            // A new season starts empty: the podium stands vacant and nobody has a title or a career yet.
            assertTrue(store.leaderboard(10, 0).isEmpty()); assertEquals(0, store.leaderboardSize());
            assertTrue(store.champion().isEmpty()); assertEquals(HonourRoll.EMPTY, store.honourRoll());
            assertTrue(store.career(A).isEmpty()); assertTrue(store.latestArchiveRound().isEmpty());
            assertTrue(store.roundListings(10, 0).isEmpty()); assertTrue(store.history(10, 0).isEmpty());
            assertEquals(OptionalLong.empty(), store.recordBefore(3), "The first round of a season races no record");
            assertEquals(two, store.latestHistoryBefore(3).orElseThrow().roundId(), "The last report still reaches across");

            // The first season keeps everything, to page through as a past season.
            assertEquals(List.of(B, A), store.leaderboard(1, 10, 0).stream().map(LeaderboardEntry::playerId).toList());
            assertEquals(2, store.leaderboardSize(1));
            assertEquals(B, store.champion(1).orElseThrow().playerId());
            assertEquals(Map.of(A, 1L, B, 1L), store.honourRoll(1).championships());
            assertEquals(2, store.career(1, A).orElseThrow().roundsPlayed());
            assertEquals(List.of(two, one), store.roundListings(1, 10, 0).stream().map(listing -> listing.round().roundId()).toList());
            assertEquals(2, store.history(1, 10, 0).size());
            assertEquals(two, store.latestArchiveRound(1).orElseThrow().round().roundId());
            assertTrue(store.archiveRoundAfter(1, 2).isEmpty(), "Paging stops at the season's end");
            assertEquals(OptionalLong.of(20_000), store.recordBefore(2));

            UUID three = start(store, RulesConfig.defaults(), false, human(A, "Alicia", null), human(C, "Carol", null));
            win(store, three, A, 30_000_000_000L);
            assertEquals(RecordBreak.Kind.FIRST_RECORD, store.recordBreak(three).kind(), "A season's first clear is its first record");
            assertEquals(List.of(A), store.leaderboard(10, 0).stream().map(LeaderboardEntry::playerId).toList());
            var champion = store.champion().orElseThrow();
            assertEquals(A, champion.playerId()); assertEquals(0, champion.defenses());
            assertEquals(Map.of(A, 1L), store.honourRoll().championships());
            var career = store.career(A).orElseThrow();
            assertEquals("Alicia", career.latestName()); assertEquals(1, career.roundsPlayed()); assertEquals(1, career.championships());
            assertEquals(three, career.personalBest().orElseThrow().roundId()); assertEquals(Optional.of(1), career.rank());
            assertNull(career.latestSkin(), "Only the season's own rounds are read");
            assertTrue(store.career(B).isEmpty());
            assertEquals(three, store.latestArchiveRound().orElseThrow().round().roundId());
            assertTrue(store.archiveRoundBefore(3).isEmpty(), "Paging stops at the season's start");
            assertTrue(store.archiveRoundAt(2).isEmpty());
            assertEquals(two, store.archiveRoundAt(1, 2).orElseThrow().round().roundId());
            assertEquals(OptionalLong.of(30_000), store.recordBefore(4));
            assertEquals(RecordBreak.Kind.NEW_RECORD, store.recordBreak(two).kind(), "The first season's rounds keep what they did");
            assertEquals(B, store.champion(1).orElseThrow().playerId());
            assertEquals(2, store.leaderboardSize(1));
            var report = store.reportFacts(two, A).orElseThrow();
            assertEquals(2, report.fastest().size(), "A report reads its own round's season");
        }
    }

    @Test void aRoundAlreadyUnderWayWhenTheNextSeasonIsStartedStaysInTheSeasonItBeganIn() throws Exception {
        try (var store = open()) {
            UUID one = start(store, RulesConfig.defaults(), false, human(A, "Alice", null));
            win(store, one, A, 20_000_000_000L);
            UUID running = start(store, RulesConfig.defaults(), false, human(B, "Bob", null));
            assertEquals(CommitResult.APPLIED, store.startSeason(3, seasonAudit()));
            assertEquals(OptionalLong.of(20_000), store.recordBefore(2), "The running round still races its own season's record");
            win(store, running, B, 15_000_000_000L);
            assertEquals(1, store.seasonOf(2).number());
            assertEquals(RecordBreak.Kind.NEW_RECORD, store.recordBreak(running).kind());
            assertTrue(store.leaderboard(10, 0).isEmpty());
            assertEquals(List.of(B, A), store.leaderboard(1, 10, 0).stream().map(LeaderboardEntry::playerId).toList());
        }
    }

    private static HistoryRevision revision(SqliteRoundStore store, UUID round, HistoryRevision.Action action) throws Exception {
        var current = store.roundHistory(round).orElseThrow();
        return new HistoryRevision(UUID.randomUUID(), round, current.edition(), current.result(), current.challengeNanos(),
                current.timingUncertain(), action);
    }

    private static AdminAudit seasonAudit() {
        return new AdminAudit(UUID.randomUUID(), null, "owner", "NEW_SEASON", "新赛季开始", "第 1 赛季", "第 2 赛季", 5_000);
    }

    private static List<List<Object>> revisionRows(java.sql.Statement sql, UUID round) throws SQLException {
        var result = new ArrayList<List<Object>>();
        try (var rows = sql.executeQuery("SELECT payload,write_digest,before_digest,after_digest FROM history_revisions WHERE round_id='" + round + "'")) {
            while (rows.next()) for (int column = 1; column <= 4; column++) result.add(List.of(HexFormat.of().formatHex(rows.getBytes(column))));
        }
        assertFalse(result.isEmpty());
        return result;
    }

    private static void revise(SqliteRoundStore store, HistoryRevision revision) throws Exception {
        assertEquals(CommitResult.APPLIED, store.reviseHistory(revision, audit(revision)));
    }

    /** A correction as schema 5's owner command stored it: always with its timing in doubt. */
    private static HistoryRevision legacyCorrection(UUID round, long edition, UUID winner, long nanos) {
        return new HistoryRevision(UUID.randomUUID(), round, edition, new RoundResult(RoundResult.Kind.COMPLETED, winner, "owner checked"),
                nanos, true, HistoryRevision.Action.CORRECT);
    }

    // ---- Fixtures ---------------------------------------------------------------------------------------------------

    private static Participant player(UUID id, String name, ParticipantRole role, int life, PlayerSkin skin, MonsterKills kills) {
        return new Participant(id, name, role, true, false, 100, 0, life, 0, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD,
                0, 0, Map.of(), MonsterWallet.EMPTY, 0, false, HumanThreat.NONE, Map.of(), WitchRecord.NONE, Sortie.NONE,
                false, Trophies.NONE, skin, kills);
    }

    private static Participant human(UUID id, String name, PlayerSkin skin) {
        return player(id, name, ParticipantRole.HUMAN_ACTIVE, 1, skin, MonsterKills.NONE);
    }

    private UUID start(SqliteRoundStore store, RulesConfig rules, boolean uncertain, Participant... players) throws Exception {
        UUID round = UUID.randomUUID();
        var participants = new LinkedHashMap<UUID, Participant>();
        for (var p : players) participants.put(p.id(), p);
        var snapshot = new RoundSnapshot(round, ++sequence, 123, 0, rules, RoundPhase.RUNNING, PauseReason.NONE, 100, 0,
                participants, false, uncertain, null);
        assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "ROUND_CREATED")));
        return round;
    }

    /** Commits the round at {@code challenge}, with {@code changed} now on life {@code life}. */
    private void advance(SqliteRoundStore store, UUID round, long challenge, Participant changed, int life) throws Exception {
        var before = current(store, round);
        var players = new LinkedHashMap<>(before.participants());
        players.put(changed.id(), new Participant(changed.id(), changed.name(), changed.role(), true, false, 100, 0, life, 0,
                MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false, HumanThreat.NONE,
                Map.of(), WitchRecord.NONE, Sortie.NONE, false, Trophies.NONE, changed.skin(), changed.monsterKills()));
        var after = new RoundSnapshot(round, before.sequence(), before.seed(), before.version() + 1, before.rules(), RoundPhase.RUNNING,
                PauseReason.NONE, challenge, 0, players, false, before.timingUncertain(), null);
        assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, before.version(), after.version(),
                RoundSnapshotCodec.encode(after), UUID.randomUUID(), "CHECKPOINT")));
    }

    private static RoundSnapshot current(SqliteRoundStore store, UUID round) throws Exception {
        return RoundSnapshotCodec.decode(store.load(round).orElseThrow().payload());
    }

    private static void progress(SqliteRoundStore store, UUID round, UUID player, String name, long nanos) throws Exception {
        assertEquals(CommitResult.APPLIED, store.recordProgress(new ProgressWrite(round, UUID.randomUUID(), player, name,
                Set.of("minecraft:story/enter_the_end"), "a".repeat(64), true, nanos)));
    }

    private static CombatOrigin origin(UUID round, UUID id, ParticipantRole role) {
        return new CombatOrigin(round, UUID.randomUUID(), new CombatActor(id, role, 1, role == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0),
                AttackKind.MELEE, Optional.of(id), List.of());
    }

    private record Attacker(UUID id, ParticipantRole role) {}
    private static Attacker byHuman(UUID id) { return new Attacker(id, ParticipantRole.HUMAN_ACTIVE); }
    private static Attacker byMonster(UUID id) { return new Attacker(id, ParticipantRole.MONSTER_DEPLOYED); }

    /** One non-lethal hit on the first dragon; a null attacker is a pending attribution. */
    private static void hit(SqliteRoundStore store, UUID round, Attacker attacker, float damage) throws Exception {
        var source = attacker == null ? Optional.<CombatOrigin>empty() : Optional.of(origin(round, attacker.id(), attacker.role()));
        UUID event = UUID.randomUUID();
        var hit = new CombatEvent(round, event, UUID.randomUUID(), 1, DRAGON, source, CombatEvent.classify(round, source),
                "minecraft:player", Optional.empty(), Optional.empty(), damage, false, 100);
        assertEquals(CommitResult.APPLIED, store.recordEvidence(new EvidenceWrite(round, event, "COMBAT", CombatEventCodec.encode(hit))));
    }

    private static void win(SqliteRoundStore store, UUID round, UUID winner, long nanos) throws Exception { win(store, round, winner, nanos, null); }

    private static void win(SqliteRoundStore store, UUID round, UUID winner, long nanos, FinisherLook look) throws Exception {
        terminal(store, round, Optional.of(origin(round, winner, ParticipantRole.HUMAN_ACTIVE)), nanos, look);
    }

    private static void winUnattributed(SqliteRoundStore store, UUID round) throws Exception {
        terminal(store, round, Optional.empty(), 1_000_000_000L, null);
    }

    private static void terminal(SqliteRoundStore store, UUID round, Optional<CombatOrigin> source, long nanos, FinisherLook look) throws Exception {
        var before = current(store, round);
        var death = new CombatEvent(round, UUID.randomUUID(), UUID.randomUUID(), 1, DRAGON, source, CombatEvent.classify(round, source),
                "minecraft:player", Optional.empty(), Optional.empty(), 1, true, 100);
        var settled = new RoundSnapshot(round, before.sequence(), before.seed(), before.version() + 1, before.rules(), RoundPhase.SETTLING,
                PauseReason.SETTLED, nanos, 0, before.participants(), false, before.timingUncertain(),
                DragonDeathArbiter.adjudicate(before, death, DRAGON));
        assertEquals(CommitResult.APPLIED, store.commitTerminal(new SnapshotWrite(round, before.version(), settled.version(),
                RoundSnapshotCodec.encode(settled), UUID.randomUUID(), "FINISH"),
                new EvidenceWrite(round, death.eventId(), "COMBAT", CombatEventCodec.encode(death)), DRAGON, look));
    }

    private static void end(SqliteRoundStore store, UUID round, RoundResult.Kind kind) throws Exception {
        var before = current(store, round);
        var after = new RoundSnapshot(round, before.sequence(), before.seed(), before.version() + 1, before.rules(), RoundPhase.SETTLING,
                PauseReason.SETTLED, 1_000_000_000L, 0, before.participants(), false, before.timingUncertain(),
                new RoundResult(kind, null, kind == RoundResult.Kind.FAILED ? "ALL_HUMANS_DEAD" : "admin reason"));
        assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, before.version(), after.version(),
                RoundSnapshotCodec.encode(after), UUID.randomUUID(), "FINISH")));
    }

    private static HistoryRevision correction(UUID round, long edition, UUID winner, long nanos) {
        return new HistoryRevision(UUID.randomUUID(), round, edition, new RoundResult(RoundResult.Kind.COMPLETED, winner, "owner checked"),
                nanos, false, HistoryRevision.Action.CORRECT);
    }

    private static AdminAudit audit(HistoryRevision revision) {
        return new AdminAudit(revision.operationId(), revision.roundId(), "owner", "CORRECT_RECORD", "人工核对录像", "before", "after", 1000);
    }
}
