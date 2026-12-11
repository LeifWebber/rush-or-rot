package dev.rushorrot.lobby.pack;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.Box;
import dev.rushorrot.core.lobby.plan.Cell;
import dev.rushorrot.core.lobby.plan.FloodFill;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Issue #165: the light check and the marker view share a marker's floor for one check round. */
class FloorCacheTest {
    static final int PERIOD = 40;
    static final UUID ID = UUID.randomUUID();
    static final Cell AT = new Cell(1, 64, 1);
    static final MarkerSpec SPEC = MarkerSpec.box(LobbyFunction.ASSEMBLY, 6, 4, 6, Set.of("minecraft:oak_slab"));
    static final Box AREA = new Box(new Cell(-100, -64, -100), new Cell(100, 319, 100));

    final FloorCache cache = new FloorCache(PERIOD);
    int searches;

    FloorCache.Floor get(UUID id, Cell at, MarkerSpec spec, Box area, long tick) {
        return cache.get(id, at, spec, area, tick, () -> {
            searches++;
            return new FloorCache.Floor(new FloodFill.Result(Set.of(new Cell(searches, 0, 0)), false), false);
        });
    }

    @Test void oneSearchPerMarkerPerRound() {
        var first = get(ID, AT, SPEC, AREA, 40);
        assertSame(first, get(ID, AT, SPEC, AREA, 50), "The view a few ticks after the check");
        assertSame(first, get(ID, AT, SPEC, AREA, 79), "The last tick of the round");
        assertEquals(1, searches);
        assertNotSame(first, get(ID, AT, SPEC, AREA, 80), "The next round searches again");
        assertEquals(2, searches);
    }

    @Test void aMarkerMovedChangedOrInAnotherAreaIsSearchedAgain() {
        get(ID, AT, SPEC, AREA, 0);
        get(ID, AT.offset(0, 0, 1), SPEC, AREA, 1);
        assertEquals(2, searches, "Moved");
        get(ID, AT.offset(0, 0, 1), MarkerSpec.box(LobbyFunction.ASSEMBLY, 7, 4, 6, Set.of("minecraft:oak_slab")), AREA, 2);
        assertEquals(3, searches, "Resized");
        get(ID, AT.offset(0, 0, 1), MarkerSpec.box(LobbyFunction.ASSEMBLY, 7, 4, 6, Set.of("minecraft:stone")), AREA, 3);
        assertEquals(4, searches, "Another material");
        get(ID, AT.offset(0, 0, 1), MarkerSpec.box(LobbyFunction.ASSEMBLY, 7, 4, 6, Set.of("minecraft:stone")), new Box(new Cell(0, 0, 0), new Cell(9, 9, 9)), 4);
        assertEquals(5, searches, "The draft's range changed");
        get(UUID.randomUUID(), AT, SPEC, AREA, 5);
        assertEquals(6, searches, "Another marker on the same spot");
    }

    @Test void earlierRoundsAreDroppedAndClearForgetsAll() {
        for (int i = 0; i < 10; i++) get(UUID.randomUUID(), AT, SPEC, AREA, 0);
        assertEquals(10, cache.size());
        get(ID, AT, SPEC, AREA, PERIOD);
        assertEquals(1, cache.size(), "Markers gone since leave nothing behind");
        cache.clear();
        assertEquals(0, cache.size());
        get(ID, AT, SPEC, AREA, PERIOD);
        assertEquals(12, searches, "A cleared cache searches again within the round");
    }

    @Test void aFloorPutIsGotBack() {
        var floor = new FloorCache.Floor(new FloodFill.Result(Set.of(AT), true), false);
        cache.put(ID, AT, SPEC, AREA, 0, floor);
        assertSame(floor, get(ID, AT, SPEC, AREA, 0));
        assertEquals(0, searches);
        assertThrows(IllegalArgumentException.class, () -> new FloorCache(0));
    }
}
