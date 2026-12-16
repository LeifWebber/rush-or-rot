package dev.rushorrot.core.combat;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class DuskPactLessonsTest {
    private static String plain(String markup) { return markup.replace("**", ""); }

    /** Feeds the readings in order and returns the line told at each one, -1 for none. */
    private static List<Integer> told(long... readings) {
        var round = new DuskPactLessons.Round();
        var out = new ArrayList<Integer>();
        for (long seconds : readings) out.add(round.advance(seconds).orElse(-1));
        return out;
    }

    @Test void fourLinesAreTheRequestersWordsAndNoneIsBold() {
        assertEquals(List.of(
                "系统： 黄昏契约结束后，玩家的 PVP 将开始",
                "系统： 在本游戏中，击杀其他玩家，可以获得命运图腾",
                "系统： 持有命运图腾，你将获得一些对通关有关键帮助的能力，以及复生的机会",
                "系统： 同时，你也会成为怪物的首要猎杀目标"),
                DuskPactLessons.LINES.stream().map(DuskPactLessonsTest::plain).toList());
        // The markup has white emphasis only: no bold name marker, no warning opener, no coin or portal tokens.
        for (String line : DuskPactLessons.LINES) {
            assertFalse(line.contains("[["), line);
            assertFalse(line.startsWith("!!"), line);
            assertEquals(1, line.split("\\*\\*", -1).length % 2, "emphasis markers pair up: " + line);
        }
    }
    @Test void thresholdsAreEveryThreeSecondsFromTheWarning() {
        assertEquals(List.of(180, 177, 174, 171), List.of(0, 1, 2, 3).stream().map(DuskPactLessons::threshold).toList());
        assertEquals(4, DuskPactLessons.LINES.size());
    }
    @Test void aCountdownRunningNormallyTellsEachLineOnceInOrder() {
        assertEquals(List.of(-1, -1, 0, -1, -1, 1, -1, -1, 2, -1, -1, 3, -1),
                told(182, 181, 180, 179, 178, 177, 176, 175, 174, 173, 172, 171, 170));
    }
    @Test void aLineWaitsForTheCountdownToCrossItsThresholdFromAbove() {
        assertEquals(0, DuskPactLessons.due(181, 180));
        assertEquals(0, DuskPactLessons.due(181, 178), "a late reading still inside the window");
        assertEquals(-1, DuskPactLessons.due(180, 179), "already below the threshold");
        assertEquals(1, DuskPactLessons.due(178, 177));
        assertEquals(3, DuskPactLessons.due(172, 171));
        assertEquals(-1, DuskPactLessons.due(171, 170));
    }
    @Test void jumpingPastTheWindowTellsNothingAfterwards() {
        // The day was moved from before the warning to deep inside it, or past it altogether.
        assertEquals(-1, DuskPactLessons.due(600, 100));
        assertEquals(-1, DuskPactLessons.due(181, 160), "the jump went over all four windows");
        assertEquals(3, DuskPactLessons.due(181, 170), "landing inside the last window tells that line alone");
        assertEquals(List.of(-1, -1, -1, -1), told(400, 100, 99, 98));
        assertEquals(List.of(-1, -1, -1), told(600, 0, 0));
    }
    @Test void jumpingIntoTheMiddleOfTheWindowTellsOnlyTheLineItLandedOn() {
        assertEquals(List.of(-1, 2, -1), told(400, 174, 173));
    }
    @Test void aPausedClockSendsNoReadingsAndResumingContinuesFromTheLastOne() {
        // Paused at 181 (no readings meanwhile): the first reading after it continues from there.
        assertEquals(List.of(-1, 0, 1), told(181, 180, 177));
        assertEquals(List.of(-1, 0), told(181, 180), "the paused stretch is not counted twice");
    }
    @Test void aLineIsToldOncePerRoundEvenIfTheCountdownCrossesItAgain() {
        // The day is moved back before the warning and runs through it again.
        assertEquals(List.of(-1, 0, -1, -1, -1, 1, -1), told(182, 180, 400, 181, 180, 177, 400),
                "line 0 is not told a second time; line 1 still is, once");
        var round = new DuskPactLessons.Round();
        round.advance(182); round.advance(180); round.advance(400); round.advance(181);
        assertEquals(OptionalInt.empty(), round.advance(180));
    }
    @Test void aNewRoundTellsTheLinesAgain() {
        assertEquals(List.of(-1, 0), told(182, 180));
        assertEquals(List.of(-1, 0), told(182, 180), "each round has its own record");
    }
    @Test void theFirstReadingOnlyStartsTheComparison() {
        // Joining or restarting inside the window: nothing is told until the countdown moves.
        var round = new DuskPactLessons.Round();
        assertEquals(OptionalInt.empty(), round.advance(178));
        assertEquals(OptionalInt.of(1), round.advance(177));
    }
}
