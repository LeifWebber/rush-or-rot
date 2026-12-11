package dev.rushorrot.core.lobby.plan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The order the archive's stands are filled in (issue #131, design 4.6). */
class ArchiveStandsTest {
    private static Point at(double x, double y) { return new Point(x, y, 0.5, 180); }

    @Test void unrankedStandsFillFromTheHighestThenNearestTheMiddle() {
        var low = at(0.5, 64);
        var highEdge = at(-3.5, 66);
        var highMiddle = at(0.5, 66);
        var mid = at(3.5, 65);
        var lowFar = at(6.5, 64);
        assertEquals(List.of(highMiddle, highEdge, mid, low, lowFar), ArchiveStands.order(List.of(low, highEdge, mid, lowFar, highMiddle), Map.of()));
        // Ties at the same distance are settled by position, whatever the listing order.
        var left = at(-1.5, 64);
        var right = at(2.5, 64);
        assertEquals(ArchiveStands.order(List.of(left, right), Map.of()), ArchiveStands.order(List.of(right, left), Map.of()));
        assertEquals(List.of(), ArchiveStands.order(List.of(), Map.of()));
    }

    /** The podium the default lobby has: the two second steps tie, and a rank settles which is second. */
    @Test void aRankIsThePlaceItsStandTakes() {
        var top = at(-18.5, 67);
        var stepWest = at(-21.5, 66);
        var stepEast = at(-15.5, 66);
        var lowWest = at(-24.5, 65);
        var lowEast = at(-12.5, 65);
        var stands = List.of(lowWest, lowEast, stepWest, stepEast, top);
        assertEquals(List.of(top, stepWest, stepEast, lowWest, lowEast), ArchiveStands.order(stands, Map.of()));
        assertEquals(List.of(top, stepEast, stepWest, lowWest, lowEast), ArchiveStands.order(stands, Map.of(stepEast, 2)));
        // Only the first and third given: the stands placed by position take the second, fourth and fifth places.
        assertEquals(List.of(lowEast, top, stepWest, stepEast, lowWest), ArchiveStands.order(stands, Map.of(lowEast, 1, stepWest, 3)));
    }

    @Test void aRankNoStandCanTakeGoesLast() {
        var high = at(0.5, 66);
        var mid = at(0.5, 65);
        var low = at(0.5, 64);
        var stands = List.of(high, mid, low);
        assertEquals(List.of(mid, low, high), ArchiveStands.order(stands, Map.of(high, 5)), "Beyond the number of stands");
        var tied = ArchiveStands.order(stands, Map.of(high, 1, low, 1));
        assertEquals(List.of(high, mid, low), tied, "Two of one rank: the one placed first by position keeps it, the other goes last");
    }

    @Test void onlyArchiveStandsTakeARank() {
        assertTrue(ArchiveStands.ranked(LobbyFunction.ARCHIVE_SLOT));
        assertFalse(ArchiveStands.ranked(LobbyFunction.DISPLAY_SLOT));
        assertThrows(IllegalArgumentException.class, () -> MarkerSpec.simple(LobbyFunction.PODIUM, Binding.POINT).withRank(1));
        assertThrows(IllegalArgumentException.class, () -> MarkerSpec.simple(LobbyFunction.ARCHIVE_SLOT, Binding.POINT).withRank(6));
    }
}
