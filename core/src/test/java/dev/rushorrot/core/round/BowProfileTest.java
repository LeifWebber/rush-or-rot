package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class BowProfileTest {
    @Test
    void baseBowShootsLikeANativeSkeleton() {
        var bow = BowProfile.base(20, 40, 2);
        assertEquals(20, bow.fullDrawTicks());
        assertEquals(40, bow.restTicks());
        assertEquals(1.6, bow.velocity());
        assertEquals(1.6f, (float) bow.velocity());
        assertEquals(6, bow.spread());
    }

    @Test
    void spreadNarrowsWithDifficulty() {
        assertEquals(14, BowProfile.base(20, 20, 0).spread());
        assertEquals(10, BowProfile.base(20, 20, 1).spread());
        assertEquals(6, BowProfile.base(20, 20, 2).spread());
        assertEquals(2, BowProfile.base(20, 20, 3).spread());
    }

    @Test
    void releaseLoosesOnlyOnceFullyDrawn() {
        var bow = BowProfile.base(20, 20, 3);
        assertFalse(bow.fullyDrawn(0));
        assertFalse(bow.fullyDrawn(19));
        assertTrue(bow.fullyDrawn(20));
        assertTrue(bow.fullyDrawn(21));
    }

    @Test
    void rejectsUnusableNumbers() {
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(-1, 20, 1.6, 2));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, -1, 1.6, 2));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 0, 2));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, Double.NaN, 2));
        assertThrows(IllegalArgumentException.class, () -> new BowProfile(20, 20, 1.6, -1));
        assertThrows(IllegalArgumentException.class, () -> BowProfile.base(20, 20, 4));
        assertThrows(IllegalArgumentException.class, () -> BowProfile.base(20, 20, -1));
    }
}
