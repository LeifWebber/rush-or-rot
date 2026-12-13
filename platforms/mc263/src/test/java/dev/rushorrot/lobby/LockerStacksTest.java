package dev.rushorrot.lobby;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Goods moved between the camp backpack and the locker, counted from the items moved. */
class LockerStacksTest {
    private static final LockerStacks EGGS = new LockerStacks(1, 64);
    private static final LockerStacks ARROWS = new LockerStacks(8, 64);
    private static final LockerStacks BOTTLES = new LockerStacks(1, 1);

    @Test void oneItemPerPieceMovesAnyPart() {
        assertEquals(3, EGGS.items(3));
        assertFalse(EGGS.whole(3));
        assertEquals(LockerStacks.Moved.of(1), EGGS.moved(3, 1));
        assertEquals(LockerStacks.Moved.of(3), EGGS.moved(3, 3));
        assertEquals(64, EGGS.items(64), "a full stack of keys still shows them all");
        assertFalse(EGGS.whole(64));
    }

    @Test void bundlesMoveOnlyWhole() {
        assertEquals(16, ARROWS.items(2));
        assertEquals(LockerStacks.Moved.of(1), ARROWS.moved(2, 8));
        assertEquals(LockerStacks.Moved.of(2), ARROWS.moved(2, 16));
        for (int items : new int[] {1, 4, 9, 15}) {
            var moved = ARROWS.moved(2, items);
            assertTrue(moved.refused(), String.valueOf(items));
            assertEquals(LockerStacks.BUNDLES, moved.refusal());
            assertEquals(0, moved.pieces());
        }
    }

    @Test void aStackStandingForMoreMovesAllOfThem() {
        assertEquals(1, BOTTLES.items(3));
        assertTrue(BOTTLES.whole(3));
        assertFalse(BOTTLES.whole(1));
        assertEquals(LockerStacks.Moved.of(3), BOTTLES.moved(3, 1), "the one bottle shown is all three");
        assertEquals(LockerStacks.Moved.of(1), BOTTLES.moved(1, 1));
        // More bundles than a stack holds: only the whole stack moves.
        assertEquals(64, ARROWS.items(9));
        assertTrue(ARROWS.whole(9));
        assertEquals(LockerStacks.Moved.of(9), ARROWS.moved(9, 64));
        assertEquals(LockerStacks.WHOLE, ARROWS.moved(9, 8).refusal());
    }

    @Test void impossibleCountsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new LockerStacks(0, 64));
        assertThrows(IllegalArgumentException.class, () -> new LockerStacks(1, 0));
        assertThrows(IllegalArgumentException.class, () -> EGGS.items(-1));
        assertThrows(IllegalArgumentException.class, () -> EGGS.moved(3, 0));
        assertThrows(IllegalArgumentException.class, () -> EGGS.moved(3, 4), "more than is shown there");
        assertEquals(0, EGGS.items(0));
    }
}
