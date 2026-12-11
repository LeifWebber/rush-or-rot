package dev.rushorrot.core.lobby.plan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class BoothSpacingTest {
    @Test void nearestCountsOnlyNeighboursOnTheSameLevel() {
        var stands = List.of(new Point(0, 65, 0, 0), new Point(3, 65, 4, 0), new Point(1, 66, 0, 0), new Point(20, 65, 0, 0));
        var nearest = BoothSpacing.nearest(stands);
        assertEquals(5, nearest[0], 1e-9, "Diagonal distance, ignoring the stand a block higher");
        assertEquals(5, nearest[1], 1e-9);
        assertEquals(Double.POSITIVE_INFINITY, nearest[2], "Alone on its level");
        assertEquals(Math.hypot(17, 4), nearest[3], 1e-9);
    }
    @Test void aLonelyStandHasNoNeighbour() {
        assertEquals(Double.POSITIVE_INFINITY, BoothSpacing.nearest(List.of(new Point(0, 65, 0, 0)))[0]);
        assertEquals(0, BoothSpacing.nearest(List.of()).length);
    }
    @Test void crowdedPairsComeClosestFirst() {
        var a = new Point(0, 65, 0, 0); var b = new Point(1.5, 65.5, 0, 0); var c = new Point(1.5, 65, 1, 0); var d = new Point(10, 65, 0, 0);
        var pairs = BoothSpacing.crowded(List.of(a, b, c, d));
        assertEquals(3, pairs.size());
        assertEquals(new BoothSpacing.Pair(b, c, 1), pairs.getFirst());
        assertTrue(BoothSpacing.crowded(List.of(a, new Point(2, 65, 0, 0))).isEmpty(), "Exactly two blocks apart is not crowded");
    }
}
