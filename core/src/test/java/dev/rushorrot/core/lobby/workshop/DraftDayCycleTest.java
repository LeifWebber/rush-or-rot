package dev.rushorrot.core.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.workshop.DraftDayCycle.Marker;
import org.junit.jupiter.api.Test;

class DraftDayCycleTest {
    @Test
    void markersAreVanillasCommandMarkers() {
        assertEquals(1000, Marker.DAY.ticks);
        assertEquals(6000, Marker.NOON.ticks);
        assertEquals(13000, Marker.NIGHT.ticks);
        assertEquals(18000, Marker.MIDNIGHT.ticks);
    }

    @Test
    void clicksGoRoundTheDay() {
        assertEquals(Marker.NOON, DraftDayCycle.next(Marker.DAY.ticks));
        assertEquals(Marker.NIGHT, DraftDayCycle.next(Marker.NOON.ticks));
        assertEquals(Marker.MIDNIGHT, DraftDayCycle.next(Marker.NIGHT.ticks));
        assertEquals(Marker.DAY, DraftDayCycle.next(Marker.MIDNIGHT.ticks));
        assertEquals(Marker.DAY, DraftDayCycle.next(0));
        assertEquals(Marker.DAY, DraftDayCycle.next(23999));
        assertEquals(Marker.NIGHT, DraftDayCycle.next(9000), "between two markers the next one");
    }

    @Test
    void theCurrentMarkerIsTheLastOnePassed() {
        assertEquals(Marker.NOON, DraftDayCycle.current(6000));
        assertEquals(Marker.NOON, DraftDayCycle.current(12999));
        assertEquals(Marker.MIDNIGHT, DraftDayCycle.current(500), "before the morning it is still the night before");
        assertEquals(Marker.MIDNIGHT, DraftDayCycle.current(23000));
    }

    @Test
    void timeOfDayAndClockFace() {
        assertEquals(6000, DraftDayCycle.timeOfDay(24000L * 5 + 6000));
        assertEquals(23000, DraftDayCycle.timeOfDay(-1000));
        assertEquals("6 点", DraftDayCycle.clockFace(0));
        assertEquals("12 点", DraftDayCycle.clockFace(6000));
        assertEquals("0 点", DraftDayCycle.clockFace(18000));
        assertEquals("5 点", DraftDayCycle.clockFace(23999));
    }
}
