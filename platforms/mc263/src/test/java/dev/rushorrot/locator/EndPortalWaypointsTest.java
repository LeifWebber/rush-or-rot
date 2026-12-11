package dev.rushorrot.locator;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.round.EndPortalPlace;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/** Which revealed End portal a receiver's marker points at (docs/plan/末地传送门公布.md 3, 只显示最近的一扇). */
class EndPortalWaypointsTest {
    private static final EndPortalPlace WEST = new EndPortalPlace(-100, 30, 0);
    private static final EndPortalPlace EAST = new EndPortalPlace(100, 30, 0);
    private static final List<EndPortalPlace> BOTH = List.of(WEST, EAST);

    private static Vec3 at(double x) { return new Vec3(x + .5, 30.5, .5); }

    @Test void withoutAMarkerTheNearestIsShown() {
        assertEquals(WEST, EndPortalWaypoints.nearest(at(-1), BOTH, null));
        assertEquals(EAST, EndPortalWaypoints.nearest(at(1), BOTH, null));
    }

    @Test void theMarkerStaysUntilAnotherIsTheMarginNearer() {
        // Eight blocks past the middle the other is sixteen nearer: not yet.
        assertEquals(WEST, EndPortalWaypoints.nearest(at(8), BOTH, WEST));
        assertEquals(EAST, EndPortalWaypoints.nearest(at(9), BOTH, WEST));
        // Back the other way the same margin holds, so standing between them never flips it.
        assertEquals(EAST, EndPortalWaypoints.nearest(at(-8), BOTH, EAST));
        assertEquals(WEST, EndPortalWaypoints.nearest(at(-9), BOTH, EAST));
    }

    @Test void aMarkerNoLongerShownGivesWayAtOnce() {
        assertEquals(EAST, EndPortalWaypoints.nearest(at(-50), List.of(EAST), WEST));
    }
}
