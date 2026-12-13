package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** The reserve arrows' stock (docs/plan/骷髅专武.md §5.1): pure arithmetic over epoch milliseconds. */
class ArrowReserveTest {
    private static final int CAP = 5;
    private static final long EVERY = 3_000;

    @Test void aFullStockHasNothingComing() {
        var full = ArrowReserve.full(CAP, 1_000);
        assertEquals(new ArrowReserve.Reading(5, 0, 0), full.at(1_000, CAP, EVERY));
        assertEquals(new ArrowReserve.Reading(5, 0, 0), full.at(1_000_000, CAP, EVERY), "A full stock never grows");
        assertFalse(full.at(1_000, CAP, EVERY).recharging());
    }

    @Test void belowTheCapOneArrowComesEveryIntervalUntilTheCap() {
        var stock = new ArrowReserve(1, 10_000);
        assertEquals(new ArrowReserve.Reading(1, 0, 3_000), stock.at(10_000, CAP, EVERY));
        assertEquals(new ArrowReserve.Reading(1, 0.5, 1_500), stock.at(11_500, CAP, EVERY));
        assertEquals(new ArrowReserve.Reading(2, 0, 3_000), stock.at(13_000, CAP, EVERY));
        var reading = stock.at(17_000, CAP, EVERY);
        assertEquals(3, reading.arrows());
        assertEquals(1_000.0 / 3_000, reading.progress(), 1e-9);
        assertEquals(2_000, reading.nextInMillis());
        assertEquals(new ArrowReserve.Reading(5, 0, 0), stock.at(22_000, CAP, EVERY), "It stops at the cap");
        assertEquals(new ArrowReserve.Reading(5, 0, 0), stock.at(90_000, CAP, EVERY));
    }

    @Test void arrowsAboveTheCapStayAndNothingComesUntilTheyAreSpentBelowIt() {
        var stock = new ArrowReserve(7, 0);
        assertEquals(new ArrowReserve.Reading(7, 0, 0), stock.at(60_000, CAP, EVERY));
        var spent = stock.spend(60_000, CAP, EVERY).spend(61_000, CAP, EVERY);
        assertEquals(new ArrowReserve(5, 61_000), spent);
        assertEquals(new ArrowReserve.Reading(5, 0, 0), spent.at(70_000, CAP, EVERY), "Back at the cap: still nothing comes");
        var below = spent.spend(70_000, CAP, EVERY);
        assertEquals(new ArrowReserve(4, 70_000), below, "The first arrow below the cap starts coming as it is spent");
        assertEquals(5, below.at(73_000, CAP, EVERY).arrows());
    }

    @Test void spendingFromFullStartsTheNextArrowThenAndBelowItKeepsTheOneUnderWay() {
        var full = ArrowReserve.full(CAP, 0);
        var first = full.spend(5_000, CAP, EVERY);
        assertEquals(new ArrowReserve(4, 5_000), first);
        // Shooting does not hold the recharge up: the arrow under way since 5 s keeps coming.
        var second = first.spend(6_000, CAP, EVERY);
        assertEquals(new ArrowReserve(3, 5_000), second);
        assertEquals(new ArrowReserve.Reading(4, 0, 3_000), second.at(8_000, CAP, EVERY));
        // Spending settles what came first: by 11 s two arrows filled it, so the next starts coming as it is spent.
        assertEquals(new ArrowReserve(4, 12_000), second.spend(12_000, CAP, EVERY));
        // Below the cap, what came is counted and the arrow under way keeps its two seconds.
        assertEquals(new ArrowReserve(3, 8_000), second.spend(10_000, CAP, EVERY));
    }

    @Test void anEmptyStockCannotBeSpent() {
        var empty = new ArrowReserve(0, 1_000);
        assertThrows(IllegalStateException.class, () -> empty.spend(3_999, CAP, EVERY));
        assertEquals(new ArrowReserve(0, 4_000), empty.spend(4_000, CAP, EVERY));
    }

    @Test void settlingRewritesTheMomentWithoutChangingTheReading() {
        var stock = new ArrowReserve(1, 10_000);
        var settled = stock.settle(17_000, CAP, EVERY);
        assertEquals(new ArrowReserve(3, 16_000), settled);
        for (long now : new long[] {17_000, 18_500, 30_000})
            assertEquals(stock.at(now, CAP, EVERY), settled.at(now, CAP, EVERY));
    }

    @Test void aClockThatWentBackCountsAsNoTimePassed() {
        var stock = new ArrowReserve(2, 10_000);
        assertEquals(new ArrowReserve.Reading(2, 0, 3_000), stock.at(9_000, CAP, EVERY));
    }

    @Test void spendingOnAClockThatWentBackNeverBringsTheNextArrowEarlier() {
        // One to hand and the next due at 13 s; the clock reads 9 s at the spend.
        var stock = new ArrowReserve(1, 10_000);
        var spent = stock.spend(9_000, CAP, EVERY);
        assertEquals(new ArrowReserve(0, 10_000), spent, "The arrow under way keeps its start");
        assertEquals(0, spent.at(12_999, CAP, EVERY).arrows());
        assertEquals(1, spent.at(13_000, CAP, EVERY).arrows(), "Due when it was due");
        // A full stock spent on a clock behind its moment starts the next arrow at that moment, not before it.
        assertEquals(new ArrowReserve(CAP - 1, 10_000), ArrowReserve.full(CAP, 10_000).spend(9_000, CAP, EVERY));
        // Nor does a move of table on such a clock.
        assertEquals(new ArrowReserve(1, 10_000), stock.rebase(9_000, CAP, EVERY, CAP, EVERY));
    }

    @Test void aNewTableKeepsTheShareOfTheArrowUnderWay() {
        // Two arrows and half of the third under a 4 s interval, moved onto a 2 s one: one second left.
        var stock = new ArrowReserve(2, 10_000);
        var rebased = stock.rebase(12_000, 3, 4_000, 7, 2_000);
        assertEquals(new ArrowReserve(2, 11_000), rebased);
        assertEquals(new ArrowReserve.Reading(2, 0.5, 1_000), rebased.at(12_000, 7, 2_000));
        // And back onto the slow table: the same half, now of four seconds.
        assertEquals(new ArrowReserve(2, 10_000), rebased.rebase(12_000, 7, 2_000, 3, 4_000));
    }

    @Test void aNewTableCountsWhatCameUnderTheOldOneFirst() {
        var stock = new ArrowReserve(0, 0);
        // Seven seconds under four-second arrows: one came, three seconds into the next.
        var rebased = stock.rebase(7_000, 3, 4_000, 5, 3_000);
        assertEquals(1, rebased.at(7_000, 5, 3_000).arrows());
        assertEquals(0.75, rebased.at(7_000, 5, 3_000).progress(), 1e-9);
    }

    @Test void aLowerCapKeepsTheArrowsAboveIt() {
        var stock = ArrowReserve.full(7, 0);
        var rebased = stock.rebase(5_000, 7, 2_000, 3, 4_000);
        assertEquals(new ArrowReserve(7, 5_000), rebased);
        assertEquals(new ArrowReserve.Reading(7, 0, 0), rebased.at(50_000, 3, 4_000));
    }

    @Test void aFullStockUnderAHigherCapStartsItsNextArrowAtTheChange() {
        var stock = ArrowReserve.full(3, 0);
        var rebased = stock.rebase(9_000, 3, 4_000, 7, 2_000);
        assertEquals(new ArrowReserve(3, 9_000), rebased);
        assertEquals(3, rebased.at(10_999, 7, 2_000).arrows(), "No arrow out of nothing");
        assertEquals(4, rebased.at(11_000, 7, 2_000).arrows());
    }

    @Test void invalidValuesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new ArrowReserve(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ArrowReserve(0, -1));
        assertThrows(IllegalArgumentException.class, () -> new ArrowReserve(0, 0).at(0, 0, EVERY));
        assertThrows(IllegalArgumentException.class, () -> new ArrowReserve(0, 0).at(0, CAP, 0));
        assertThrows(IllegalArgumentException.class, () -> new Sortie.Reserve(new ArrowReserve(0, 0), 6));
        // No table fills a stock past the highest cap: more than seven arrows never existed.
        new Sortie.Reserve(new ArrowReserve(HuntPressure.MAX_RESERVE_ARROWS, 0), 1);
        assertThrows(IllegalArgumentException.class, () -> new Sortie.Reserve(new ArrowReserve(HuntPressure.MAX_RESERVE_ARROWS + 1, 0), 5));
    }

    @Test void readingAndSpendingAgainstTheQuarrysStarsMoveTheStockAtThatMoment() {
        // Five stars, empty at 100 s: the next arrow due at 102 s. The quarry is at one star now.
        var reserve = new Sortie.Reserve(new ArrowReserve(0, 100_000), 5);
        assertEquals(1, reserve.at(102_000).arrows(), "On its own table the arrow came at 102 s");
        assertEquals(1, reserve.at(1, 102_000).arrows(), "Moved at 102 s, what came under five stars is kept");
        assertEquals(java.util.Optional.of(new Sortie.Reserve(new ArrowReserve(0, 102_000), 1)), reserve.spend(1, 102_000));
        // Moved at 101.9 s first, the arrow 95% of the way comes 95% into four seconds: at 102.1 s.
        var moved = reserve.restar(1, 101_900);
        assertEquals(new Sortie.Reserve(new ArrowReserve(0, 98_100), 1), moved);
        assertEquals(0, moved.at(1, 102_000).arrows());
        assertTrue(moved.spend(1, 102_000).isEmpty(), "None to hand at 102 s");
        assertEquals(1, moved.at(1, 102_100).arrows());
    }

    @Test void aSortiesReserveReadsTheTableOfItsStars() {
        var reserve = Sortie.Reserve.full(2, 1_000);
        assertEquals(new Sortie.Reserve(new ArrowReserve(4, 1_000), 2), reserve);
        assertSame(reserve, reserve.restar(2, 5_000));
        var spent = reserve.spend(1_000).restar(4, 3_000);
        // Half of a four-second arrow, moved onto three-second arrows at six arrows' cap.
        assertEquals(new Sortie.Reserve(new ArrowReserve(3, 1_500), 4), spent);
        assertEquals(new ArrowReserve.Reading(4, 0, 3_000), spent.at(4_500));
    }
}
