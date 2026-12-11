package dev.rushorrot.core.record;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundResult;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The round's four titles (issue #10): who earns each, ties to whoever got there first, and none for nobody. */
class RoundHighlightsTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID C = UUID.fromString("00000000-0000-0000-0000-00000000000c");

    private static RoundHistory round(UUID winner, boolean trusted) {
        var result = winner == null ? new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD")
                : new RoundResult(RoundResult.Kind.COMPLETED, winner, "FIRST_DRAGON_HUMAN_FINAL_HIT");
        return new RoundHistory(UUID.randomUUID(), 1, 1, RulesConfig.defaults(), result, 1_000_000, false, trusted, 1, Set.of());
    }

    private static ParticipantRecord record(UUID id, Long firstEnd, int revivals, Long lastRevival, int kills, Long lastKill,
                                            double damage, Long lastHit) {
        return new ParticipantRecord(id, "P" + id.toString().substring(35), 0, 1, revivals, revivals, 0, firstEnd,
                ParticipantRole.HUMAN_ACTIVE, Set.of(), null, kills, lastKill, lastRevival, damage, lastHit);
    }

    private static ParticipantRecord plain(UUID id) { return record(id, null, 0, null, 0, null, 0, null); }

    @Test void eachTitleGoesToItsLeader() {
        var a = record(A, 9_000L, 1, 5L, 3, 7L, 40, 2L);
        var b = record(B, 3_000L, 2, 9L, 1, 1L, 90, 8L);
        var c = record(C, null, 0, null, 0, null, 10, 3L);
        var titles = RoundHighlights.of(round(C, true), List.of(a, b, c));
        assertEquals(Optional.of(b), titles.endPioneer());
        assertEquals(Optional.of(b), titles.dragonSlayer());
        assertEquals(Optional.of(a), titles.topHunter());
        assertEquals(Optional.of(b), titles.mostRevived());
    }

    @Test void aTitleNobodyEarnedIsAbsentEvenInAFailedRound() {
        assertEquals(RoundHighlights.NONE, RoundHighlights.of(round(null, false), List.of(plain(A), plain(B))));
        assertEquals(RoundHighlights.NONE, RoundHighlights.of(round(null, false), List.of()));
        var failed = RoundHighlights.of(round(null, false), List.of(record(A, null, 1, 4L, 2, 6L, 0, null), plain(B)));
        assertEquals(A, failed.topHunter().orElseThrow().playerId());
        assertEquals(A, failed.mostRevived().orElseThrow().playerId());
        assertTrue(failed.endPioneer().isEmpty()); assertTrue(failed.dragonSlayer().isEmpty());
    }

    @Test void equalScoresGoToWhoeverReachedThemFirstThenTheSmallerId() {
        var early = record(B, 5L, 2, 100L, 2, 50L, 30, 4L);
        var late = record(A, 5L, 2, 200L, 2, 60L, 30, 9L);
        var titles = RoundHighlights.of(round(C, true), List.of(late, early));
        assertEquals(B, titles.mostRevived().orElseThrow().playerId());
        assertEquals(B, titles.topHunter().orElseThrow().playerId());
        assertEquals(B, titles.dragonSlayer().orElseThrow().playerId());
        // Entered the End at the same moment: the smaller id, so the answer never depends on order.
        assertEquals(A, titles.endPioneer().orElseThrow().playerId());
        // An old round's unknown revival time comes after every known one.
        var unknown = record(A, null, 2, null, 0, null, 0, null);
        assertEquals(B, RoundHighlights.of(round(C, true), List.of(unknown, early)).mostRevived().orElseThrow().playerId());
    }

    @Test void theWinnerTakesNoDragonSlayerTitleAndNobodyElseInheritsIt() {
        var winner = record(A, null, 0, null, 0, null, 80, 5L);
        var helper = record(B, null, 0, null, 0, null, 50, 3L);
        assertTrue(RoundHighlights.of(round(A, true), List.of(winner, helper)).dragonSlayer().isEmpty());
        // Without an established winner (or once a correction names another), the top damage is the title.
        assertEquals(A, RoundHighlights.of(round(A, false), List.of(winner, helper)).dragonSlayer().orElseThrow().playerId());
        assertEquals(A, RoundHighlights.of(round(B, true), List.of(winner, helper)).dragonSlayer().orElseThrow().playerId());
    }

    @Test void raceTimesShowMilliseconds() {
        assertEquals("0:00:00.000", RaceTime.format(0));
        assertEquals("1:23:45.678", RaceTime.format(5_025_678));
        assertEquals("0:00:01.001", RaceTime.format(1_001));
        assertEquals("100:00:00.009", RaceTime.format(360_000_009));
        assertThrows(IllegalArgumentException.class, () -> RaceTime.format(-1));
    }
}
