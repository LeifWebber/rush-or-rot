package dev.hardrush.core.lobby.plan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Issue #162: a box zone with materials keeps only their blocks inside it as floor. */
class BoxFloorTest {
    final Map<Cell, String> blocks = new HashMap<>();
    final BlockLookup world = (x, y, z) -> blocks.getOrDefault(new Cell(x, y, z), BlockLookup.AIR);

    /**
     * A lecture hall on a stone floor at y=63, the marker standing on it at (0, 64, 0): oak-slab rows at z = 1, 3, 5
     * rising one block per row, a stone-brick aisle at x = 0 between their two halves.
     */
    void lectureHall() {
        for (int x = -6; x <= 6; x++) for (int z = -6; z <= 6; z++) blocks.put(new Cell(x, 63, z), "minecraft:stone");
        for (int row = 0; row < 3; row++)
            for (int x = -4; x <= 4; x++) blocks.put(new Cell(x, 64 + row, 1 + row * 2), x == 0 ? "minecraft:stone_bricks" : "minecraft:oak_slab");
    }

    @Test void picksScatteredRowsOnSeveralLayersAndLeavesTheAisle() {
        lectureHall();
        var box = Zone.box(new Cell(0, 64, 0), 6, 4, 6).box();
        var result = BoxFloor.select(world, box, Set.of("minecraft:oak_slab"), FloodFill.LIMIT);
        assertFalse(result.overflow());
        assertEquals(24, result.cells().size(), "Three rows of eight slabs");
        assertTrue(result.cells().stream().allMatch(c -> blocks.get(c).equals("minecraft:oak_slab")));
        assertEquals(Set.of(64, 65, 66), result.cells().stream().map(Cell::y).collect(Collectors.toSet()), "Rows on three layers");
        assertTrue(result.cells().stream().noneMatch(c -> c.x() == 0), "The aisle is no floor");
        var floor = new Zone.Floor(result.cells());
        assertTrue(floor.contains(2.5, 64.5, 1.5, false), "Seated on the first row");
        assertTrue(floor.contains(-3.5, 66.5, 5.5, false), "Seated on the last row");
        assertFalse(floor.contains(0.5, 65, 1.5, false), "Standing in the aisle");
        assertFalse(floor.contains(2.5, 64, 0.5, false), "Standing on the stone floor in front of the rows");
    }

    @Test void theLayerUnderTheMarkerCountsTheOneBelowItDoesNot() {
        blocks.put(new Cell(0, 63, 0), "minecraft:gold_block");
        blocks.put(new Cell(1, 62, 0), "minecraft:gold_block");
        blocks.put(new Cell(1, 66, 1), "minecraft:gold_block");
        blocks.put(new Cell(1, 67, 1), "minecraft:gold_block");
        blocks.put(new Cell(3, 64, 0), "minecraft:gold_block");
        var box = Zone.box(new Cell(0, 64, 0), 2, 2, 2).box();
        var result = BoxFloor.select(world, box, Set.of("minecraft:gold_block"), FloodFill.LIMIT);
        assertEquals(Set.of(new Cell(0, 63, 0), new Cell(1, 66, 1)), result.cells());
        assertEquals(new Box(new Cell(-2, 63, -2), new Cell(2, 66, 2)), BoxFloor.searched(box));
    }

    @Test void overflowStopsAtTheLimit() {
        for (int x = -10; x <= 10; x++) for (int z = -10; z <= 10; z++) blocks.put(new Cell(x, 63, z), "minecraft:stone");
        var box = Zone.box(new Cell(0, 64, 0), 10, 0, 10).box();
        var result = BoxFloor.select(world, box, Set.of("minecraft:stone"), 50);
        assertTrue(result.overflow());
        assertEquals(50, result.cells().size());
        var whole = BoxFloor.select(world, box, Set.of("minecraft:stone"), 21 * 21);
        assertFalse(whole.overflow(), "Exactly at the limit is fine");
        assertEquals(21 * 21, whole.cells().size());
    }

    @Test void noMatchingBlockGivesAnEmptyFloor() {
        lectureHall();
        var result = BoxFloor.select(world, Zone.box(new Cell(0, 64, 0), 6, 4, 6).box(), Set.of("minecraft:lime_wool"), FloodFill.LIMIT);
        assertTrue(result.cells().isEmpty());
        assertFalse(result.overflow());
    }
}
