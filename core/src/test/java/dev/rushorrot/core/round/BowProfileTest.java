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
    void powerFollowsThePlayersBowCurve() {
        var bow = BowProfile.base(20, 20, 3);
        assertFalse(bow.looses(2), "Two ticks are too weak to loose an arrow");
        assertTrue(bow.looses(3), "Three ticks loose a weak arrow");
        assertEquals(0.07, bow.power(2), 1e-9);
        assertEquals(0.1075, bow.power(3), 1e-9);
        assertEquals((0.25 + 1) / 3, bow.power(10), 1e-9);
        assertEquals(1, bow.power(20));
        assertEquals(1, bow.power(200), "Power never exceeds a full draw");
        assertEquals(0, bow.power(0));
        assertFalse(bow.looses(0));
    }

    @Test
    void aShorterDrawScalesTheCurve() {
        var quick = BowProfile.base(10, 20, 3);
        var normal = BowProfile.base(20, 20, 3);
        assertEquals(normal.power(10), quick.power(5), 1e-9);
        assertEquals(normal.power(4), quick.power(2), 1e-9);
        assertEquals(1, quick.power(10));
        assertTrue(quick.fullyDrawn(10));
        assertFalse(quick.looses(1));
        assertTrue(quick.looses(2));
    }

    @Test
    void aBowWithoutDrawTimeIsAlwaysAtFullPower() {
        var instant = new BowProfile(0, 20, 1.6, 2);
        assertEquals(1, instant.power(0));
        assertTrue(instant.looses(0));
        assertTrue(instant.fullyDrawn(0));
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
