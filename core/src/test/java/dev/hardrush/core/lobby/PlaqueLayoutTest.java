package dev.hardrush.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class PlaqueLayoutTest {
    @Test void lineWidthTakesTheRoomBesideTheNeighbour() {
        assertEquals(70, PlaqueLayout.lineWidth(2), "Two blocks less a gap");
        assertEquals(110, PlaqueLayout.lineWidth(3));
        assertEquals(PlaqueLayout.WIDEST, PlaqueLayout.lineWidth(Double.POSITIVE_INFINITY), "No neighbour: vanilla's width");
        assertEquals(PlaqueLayout.WIDEST, PlaqueLayout.lineWidth(40));
        assertEquals(PlaqueLayout.NARROWEST, PlaqueLayout.lineWidth(0.5), "Never narrower than a few characters");
    }
    @Test void detailsShowWithinTwelveBlocksAndHideBeyondThirteen() {
        assertTrue(PlaqueLayout.near(false, 12));
        assertFalse(PlaqueLayout.near(false, 12.5), "Not yet shown: twelve blocks");
        assertTrue(PlaqueLayout.near(true, 12.5), "Shown: kept until thirteen");
        assertFalse(PlaqueLayout.near(true, 13.1));
    }
    @Test void theHeadlineStaysPutWhileTheDetailsFitTheRoom() {
        assertEquals(.75, PlaqueLayout.lift(3, 2, false), 1e-9, "Far: the whole room kept free");
        assertEquals(.25, PlaqueLayout.lift(3, 2, true), 1e-9, "Near: two lines filled, the headline where it was");
        assertEquals(0, PlaqueLayout.lift(3, 5, true), 1e-9, "More than the room: the foot on the base, the headline pushed up");
        assertEquals(0, PlaqueLayout.lift(0, 0, false), 1e-9);
        assertThrows(IllegalArgumentException.class, () -> PlaqueLayout.lift(-1, 0, true));
    }
}
