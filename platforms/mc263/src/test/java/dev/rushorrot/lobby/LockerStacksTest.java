package dev.rushorrot.lobby;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Goods shown in the camp backpack and the locker, counted by the pieces each stack stands for. */
class LockerStacksTest {
    private static final LockerStacks EGGS = new LockerStacks(1, 64);
    private static final LockerStacks ARROWS = new LockerStacks(8, 64);
    private static final LockerStacks BOTTLES = new LockerStacks(1, 1);

    @Test void oneItemPerPieceCountsAnyPart() {
        assertEquals(3, EGGS.items(3));
        assertFalse(EGGS.whole(3));
        assertEquals(0, EGGS.mark(3), "a stack its count tells carries no mark");
        assertEquals(LockerStacks.Counted.of(1), EGGS.count(1, 0));
        assertEquals(LockerStacks.Counted.of(3), EGGS.count(3, 0));
        assertEquals(64, EGGS.items(64), "a full stack of keys still shows them all");
        assertFalse(EGGS.whole(64));
        assertEquals(LockerStacks.Counted.of(64), EGGS.count(64, 0));
    }

    @Test void bundlesCountOnlyWhole() {
        assertEquals(16, ARROWS.items(2));
        assertEquals(LockerStacks.Counted.of(1), ARROWS.count(8, 0));
        assertEquals(LockerStacks.Counted.of(2), ARROWS.count(16, 0));
        for (int items : new int[] {1, 4, 9, 15}) {
            var counted = ARROWS.count(items, 0);
            assertTrue(counted.refused(), String.valueOf(items));
            assertEquals(LockerStacks.BUNDLES, counted.refusal());
            assertEquals(0, counted.pieces());
        }
    }

    @Test void aStackStandingForMoreCarriesItsPieces() {
        assertEquals(1, BOTTLES.items(3));
        assertTrue(BOTTLES.whole(3));
        assertFalse(BOTTLES.whole(1));
        assertEquals(3, BOTTLES.mark(3));
        assertEquals(0, BOTTLES.mark(1), "one bottle is told by its count");
        assertEquals(LockerStacks.Counted.of(3), BOTTLES.count(1, 3), "the one bottle shown is all three");
        assertEquals(LockerStacks.Counted.of(1), BOTTLES.count(1, 0));
        // More bundles than a stack holds: only the whole stack counts.
        assertEquals(64, ARROWS.items(9));
        assertTrue(ARROWS.whole(9));
        assertEquals(9, ARROWS.mark(9));
        assertEquals(LockerStacks.Counted.of(9), ARROWS.count(64, 9));
    }

    @Test void aPartOfAWholeStackIsRefused() {
        // Split by a right click, both halves keep the mark of the whole.
        for (int items : new int[] {8, 32, 63}) assertEquals(LockerStacks.WHOLE, ARROWS.count(items, 9).refusal(), String.valueOf(items));
        // A mark no whole stack carries is no count either.
        assertEquals(LockerStacks.WHOLE, ARROWS.count(16, 2).refusal());
        assertEquals(LockerStacks.WHOLE, BOTTLES.count(1, 1).refusal());
    }

    @Test void whatIsShownCountsAsWhatItShows() {
        for (var shape : new LockerStacks[] {EGGS, ARROWS, BOTTLES, new LockerStacks(1, 16)}) {
            for (int pieces = 1; pieces <= 100; pieces++) {
                var counted = shape.count(shape.items(pieces), shape.mark(pieces));
                assertEquals(LockerStacks.Counted.of(pieces), counted, shape + " showing " + pieces);
            }
        }
    }

    @Test void impossibleCountsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new LockerStacks(0, 64));
        assertThrows(IllegalArgumentException.class, () -> new LockerStacks(1, 0));
        assertThrows(IllegalArgumentException.class, () -> EGGS.items(-1));
        assertThrows(IllegalArgumentException.class, () -> EGGS.count(0, 0));
        assertThrows(IllegalArgumentException.class, () -> EGGS.count(3, -1));
        assertEquals(0, EGGS.items(0));
    }
}
