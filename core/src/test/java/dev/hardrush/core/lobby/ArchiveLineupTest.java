package dev.hardrush.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.lobby.plan.Point;
import dev.hardrush.core.record.ArchiveRound;
import dev.hardrush.core.record.FinisherLook;
import dev.hardrush.core.record.LeaderboardEntry;
import dev.hardrush.core.record.ParticipantRecord;
import dev.hardrush.core.record.RoundHistory;
import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.RoundResult;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The archive's stands (issue #131): their order, who stands on them for the board and for a round, and the title. */
class ArchiveLineupTest {
    private static final long MINUTE = 60_000_000_000L;

    private static UUID id(int n) { return new UUID(0, n); }

    private static RoundHistory round(long sequence, RoundResult.Kind kind, UUID winner, long nanos) {
        var result = switch (kind) {
            case COMPLETED -> new RoundResult(kind, winner, "FIRST_DRAGON_HUMAN_FINAL_HIT");
            case FAILED -> new RoundResult(kind, null, "ALL_HUMANS_DEAD");
            case ABORTED -> new RoundResult(kind, null, "test");
        };
        return new RoundHistory(UUID.randomUUID(), sequence, 1, RulesConfig.defaults(), result, nanos, false, winner != null, 1, Set.of());
    }

    /** A participant: alive as a human for {@code humanMinutes}, reaching the End at {@code endMinute} (null: never). */
    private static ParticipantRecord p(int n, String name, long humanMinutes, Long endMinute, ParticipantRole role, int kills) {
        return new ParticipantRecord(id(n), name, 0, humanMinutes * MINUTE, 0, 0, 0, endMinute == null ? null : endMinute * MINUTE,
                role, Set.of(), null, kills, kills == 0 ? null : 1L, null, 0, null);
    }

    private static List<String> names(ArchiveLineup.Lineup lineup) {
        return lineup.figures().stream().map(ArchiveLineup.Figure::name).toList();
    }

    @Test void standsFillFromTheHighestThenNearestTheMiddle() {
        var low = new Point(0.5, 64, 0.5, 0);
        var highEdge = new Point(-3.5, 66, 0.5, 0);
        var highMiddle = new Point(0.5, 66, 0.5, 0);
        var mid = new Point(3.5, 65, 0.5, 0);
        var lowFar = new Point(6.5, 64, 0.5, 0);
        var order = ArchiveLineup.order(List.of(low, highEdge, mid, lowFar, highMiddle));
        assertEquals(List.of(highMiddle, highEdge, mid, low, lowFar), order);
        // Ties at the same distance are settled by position, whatever the listing order.
        var left = new Point(-1.5, 64, 0.5, 0);
        var right = new Point(2.5, 64, 0.5, 0);
        assertEquals(ArchiveLineup.order(List.of(left, right)), ArchiveLineup.order(List.of(right, left)));
        assertEquals(List.of(), ArchiveLineup.order(List.of()));
    }

    @Test void theBoardPutsItsFirstPlacesOnTheStands() {
        var rows = new ArrayList<LeaderboardEntry>();
        for (int i = 1; i <= 7; i++) {
            var won = round(i, RoundResult.Kind.COMPLETED, id(i), i * MINUTE);
            rows.add(new LeaderboardEntry(i, id(i), "P" + i, null, won));
        }
        var lineup = ArchiveLineup.board(rows, 5);
        assertEquals(ArchivePages.FASTEST, lineup.page());
        assertEquals(List.of("P1", "P2", "P3", "P4", "P5"), names(lineup));
        assertEquals("第 1 名 · 0:01:00.000", lineup.figures().getFirst().subtitle());
        assertTrue(lineup.figures().stream().allMatch(f -> f.wear().stream().allMatch(java.util.Objects::isNull)));
        assertEquals("全服最快通关榜", lineup.title().sign().getFirst());
        assertEquals("前 5 名", lineup.title().sign().get(1));
        var empty = ArchiveLineup.board(List.of(), 5);
        assertTrue(empty.figures().isEmpty());
        assertEquals("还没有通关成绩", empty.title().sign().get(1));
    }

    @Test void aRoundPutsTheWinnerFirstThenEndHumansThenHumansThenMonsters() {
        var winner = p(1, "Win", 40, 20L, ParticipantRole.HUMAN_ACTIVE, 0);
        var endLate = p(2, "EndLate", 40, 30L, ParticipantRole.HUMAN_ACTIVE, 0);
        var endEarly = p(3, "EndEarly", 40, 10L, ParticipantRole.HUMAN_ACTIVE, 0);
        var longLife = p(4, "Long", 35, null, ParticipantRole.HUMAN_ACTIVE, 0);
        var shortLife = p(5, "Short", 5, null, ParticipantRole.WITHDRAWN, 0);
        // Reached the End, then ended as a monster: grouped with the monsters.
        var fallen = p(6, "Fallen", 15, 12L, ParticipantRole.MONSTER_LOBBY, 0);
        var hunter = p(7, "Hunter", 3, null, ParticipantRole.MONSTER_DEPLOYED, 3);
        var data = new ArchiveRound(round(12, RoundResult.Kind.COMPLETED, id(1), 40 * MINUTE),
                List.of(fallen, shortLife, hunter, endLate, longLife, winner, endEarly), Optional.empty());
        var lineup = ArchiveLineup.round(data, 10);
        assertEquals(new ArchivePages.Round(12), lineup.page());
        assertEquals(List.of("Win", "EndEarly", "EndLate", "Long", "Short", "Hunter", "Fallen"), names(lineup));
    }

    @Test void standsTooFewShowTheFirstAndTheTitleCountsEveryone() {
        var list = new ArrayList<ParticipantRecord>();
        for (int i = 1; i <= 8; i++) list.add(p(i, "P" + i, 50 - i, null, ParticipantRole.HUMAN_ACTIVE, 0));
        var data = new ArchiveRound(round(4, RoundResult.Kind.COMPLETED, id(1), 50 * MINUTE), list, Optional.empty());
        var lineup = ArchiveLineup.round(data, 5);
        assertEquals(List.of("P1", "P2", "P3", "P4", "P5"), names(lineup));
        assertEquals(List.of("第 4 轮", "胜利", "用时 0:50:00", "共 8 人参赛"), lineup.title().sign());
        assertTrue(lineup.title().display().startsWith("第 4 轮 · 胜利"));
        assertTrue(lineup.title().display().contains("共 8 人参赛"));
    }

    @Test void aFailedRoundHasNoWinnerAndStartsWithTheOthers() {
        var a = p(1, "A", 20, null, ParticipantRole.MONSTER_LOBBY, 0);
        var b = p(2, "B", 30, null, ParticipantRole.MONSTER_LOBBY, 1);
        var data = new ArchiveRound(round(3, RoundResult.Kind.FAILED, null, 30 * MINUTE), List.of(a, b), Optional.empty());
        var lineup = ArchiveLineup.round(data, 5);
        assertEquals(List.of("B", "A"), names(lineup));
        assertTrue(lineup.figures().stream().noneMatch(f -> f.subtitle().startsWith("胜者")));
        assertEquals("失败", lineup.title().sign().get(1));
        var aborted = new ArchiveRound(round(5, RoundResult.Kind.ABORTED, null, MINUTE), List.of(a), Optional.empty());
        assertEquals("中止", ArchiveLineup.round(aborted, 5).title().sign().get(1));
    }

    @Test void tiesFallToTheNameThenTheId() {
        var b = p(2, "Same", 10, null, ParticipantRole.HUMAN_ACTIVE, 0);
        var a = p(1, "Same", 10, null, ParticipantRole.HUMAN_ACTIVE, 0);
        var c = p(3, "Abe", 10, null, ParticipantRole.HUMAN_ACTIVE, 0);
        var data = new ArchiveRound(round(2, RoundResult.Kind.FAILED, null, MINUTE), List.of(b, a, c), Optional.empty());
        var ids = ArchiveLineup.round(data, 5).figures().stream().map(ArchiveLineup.Figure::playerId).toList();
        assertEquals(List.of(id(3), id(1), id(2)), ids);
    }

    @Test void subtitlesSayTheMostTellingThing() {
        var winner = p(1, "Win", 40, 20L, ParticipantRole.HUMAN_ACTIVE, 0);
        var pioneer = p(2, "Pioneer", 40, 5L, ParticipantRole.HUMAN_ACTIVE, 0);
        var traveller = p(3, "Traveller", 40, 25L, ParticipantRole.HUMAN_ACTIVE, 0);
        var bigHunter = p(4, "Big", 2, null, ParticipantRole.MONSTER_LOBBY, 4);
        var smallHunter = p(5, "Small", 2, null, ParticipantRole.MONSTER_LOBBY, 1);
        var quiet = p(6, "Quiet", 2, null, ParticipantRole.MONSTER_LOBBY, 0);
        var human = p(7, "Human", 61, null, ParticipantRole.HUMAN_ACTIVE, 0);
        var data = new ArchiveRound(round(9, RoundResult.Kind.COMPLETED, id(1), 37 * MINUTE + 12_084_000_000L),
                List.of(winner, pioneer, traveller, bigHunter, smallHunter, quiet, human), Optional.empty());
        var bySubtitle = new java.util.HashMap<String, String>();
        for (var f : ArchiveLineup.round(data, 10).figures()) bySubtitle.put(f.name(), f.subtitle());
        assertEquals("胜者 · 0:37:12.084", bySubtitle.get("Win"));
        assertEquals("末地先锋", bySubtitle.get("Pioneer"));
        assertEquals("到过末地", bySubtitle.get("Traveller"));
        assertEquals("头号猎手", bySubtitle.get("Big"));
        assertEquals("猎杀 1 人", bySubtitle.get("Small"));
        assertEquals("以怪物身份结束", bySubtitle.get("Quiet"));
        assertEquals("人类存活 1:01:00", bySubtitle.get("Human"));
    }

    @Test void aTimeInDoubtIsMarkedOnTheWinnerAndTheTitleLikeThePodium() {
        var winner = p(1, "Win", 40, 20L, ParticipantRole.HUMAN_ACTIVE, 0);
        var certain = round(6, RoundResult.Kind.COMPLETED, id(1), 37 * MINUTE + 12_084_000_000L);
        var doubtful = new RoundHistory(certain.roundId(), certain.sequence(), certain.seed(), certain.rules(), certain.result(),
                certain.challengeNanos(), true, certain.trustedWinner(), certain.edition(), certain.advancementSetFingerprints());
        var lineup = ArchiveLineup.round(new ArchiveRound(doubtful, List.of(winner), Optional.empty()), 5);
        assertEquals("胜者 · 0:37:12.084（计时存疑）", lineup.figures().getFirst().subtitle());
        assertEquals(List.of("第 6 轮", "胜利（计时存疑）", "用时 0:37:12", "共 1 人参赛"), lineup.title().sign());
        assertEquals("第 6 轮 · 胜利\n用时 0:37:12.084（计时存疑）\n共 1 人参赛", lineup.title().display());
        var plain = ArchiveLineup.round(new ArchiveRound(certain, List.of(winner), Optional.empty()), 5);
        assertEquals("胜者 · 0:37:12.084", plain.figures().getFirst().subtitle());
        assertEquals("第 6 轮 · 胜利\n用时 0:37:12.084\n共 1 人参赛", plain.title().display());
        assertFalse(plain.title().sign().stream().anyMatch(line -> line.contains("存疑")));
    }

    @Test void aVoidedRoundCrownsNobodyOnTheStandsAndSaysSoOnItsTitle() {
        var winner = p(1, "Win", 40, 20L, ParticipantRole.HUMAN_ACTIVE, 0);
        var standing = round(8, RoundResult.Kind.COMPLETED, id(1), 37 * MINUTE);
        var voided = new RoundHistory(standing.roundId(), standing.sequence(), standing.seed(), standing.rules(), standing.result(),
                standing.challengeNanos(), false, true, 2, Set.of(), true, false);
        var look = new FinisherLook(id(1), Arrays.asList("helmet", null, null, null, "sword", null), "bed");
        var lineup = ArchiveLineup.round(new ArchiveRound(voided, List.of(winner), Optional.of(look)), 5);
        assertEquals("第 8 轮", lineup.title().sign().getFirst());
        assertEquals("成绩已作废", lineup.title().sign().get(1));
        assertFalse(lineup.figures().getFirst().subtitle().startsWith("胜者"));
        assertTrue(lineup.figures().getFirst().wear().stream().allMatch(java.util.Objects::isNull), "Nobody is dressed as the winner");
    }

    @Test void theWinnerWearsTheBlowsLookOnlyWhenItIsTheirs() {
        var winner = p(1, "Win", 40, 20L, ParticipantRole.HUMAN_ACTIVE, 0);
        var other = p(2, "Other", 40, null, ParticipantRole.HUMAN_ACTIVE, 0);
        var history = round(7, RoundResult.Kind.COMPLETED, id(1), 40 * MINUTE);
        var look = new FinisherLook(id(1), Arrays.asList("helmet", null, null, null, "sword", null), "bed");
        var dressed = ArchiveLineup.round(new ArchiveRound(history, List.of(other, winner), Optional.of(look)), 5);
        assertEquals(Arrays.asList("helmet", null, null, null, "bed", null), dressed.figures().getFirst().wear());
        assertTrue(dressed.figures().get(1).wear().stream().allMatch(java.util.Objects::isNull), "Only the winner is dressed");
        // An administrator named someone else: the recorded look is not theirs.
        var stranger = new FinisherLook(id(2), Arrays.asList("helmet", null, null, null, null, null), "bed");
        var bare = ArchiveLineup.round(new ArchiveRound(history, List.of(other, winner), Optional.of(stranger)), 5);
        assertTrue(bare.figures().getFirst().wear().stream().allMatch(java.util.Objects::isNull));
    }

    @Test void titleLinesFitASign() {
        var data = new ArchiveRound(round(1234, RoundResult.Kind.COMPLETED, id(1), 99 * 60 * MINUTE),
                List.of(p(1, "W", 1, null, ParticipantRole.HUMAN_ACTIVE, 0)), Optional.empty());
        for (var line : ArchiveLineup.round(data, 1).title().sign()) assertTrue(line.length() <= 14, line);
        for (var line : ArchiveLineup.board(List.of(), 1).title().sign()) assertTrue(line.length() <= 14, line);
    }
}
