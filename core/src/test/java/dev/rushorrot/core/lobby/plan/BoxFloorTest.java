package dev.rushorrot.core.lobby.plan;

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

    /** Issue #165: gold scattered sparsely over a box spanning several cubes on every axis, negative ones included. */
    void sparseGold(long seed) {
        var random = new Random(seed);
        for (int i = 0; i < 20; i++)
            blocks.put(new Cell(random.nextInt(-40, 41), random.nextInt(40, 90), random.nextInt(-40, 41)), "minecraft:gold_block");
        // Two cubes thick with gold, so a small limit overflows inside a cube that is not skipped.
        for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) blocks.put(new Cell(x, 64, z), "minecraft:gold_block");
    }
    /** The cubes holding gold, the way a chunk section's palette answers: exactly when one of its blocks is gold. */
    BoxFloor.Materials goldByCube(int[] reads) {
        var cubes = new HashSet<Cell>();
        blocks.forEach((c, id) -> { if (id.equals("minecraft:gold_block")) cubes.add(new Cell(c.x() >> 4, c.y() >> 4, c.z() >> 4)); });
        return new BoxFloor.Materials() {
            @Override public boolean matches(int x, int y, int z) {
                reads[0]++;
                return "minecraft:gold_block".equals(blocks.get(new Cell(x, y, z)));
            }
            @Override public boolean mayMatch(int cx, int cy, int cz) { return cubes.contains(new Cell(cx, cy, cz)); }
        };
    }

    @Test void skippingCubesThatCannotMatchChangesNothing() {
        sparseGold(165);
        var box = Zone.box(new Cell(-3, 50, 5), 37, 30, 37).box();
        for (int limit : new int[] {FloodFill.LIMIT, 100, 40}) {
            int[] reads = {0};
            var plain = BoxFloor.select(world, box, Set.of("minecraft:gold_block"), limit);
            var skipping = BoxFloor.select(box, goldByCube(reads), limit);
            assertEquals(plain, skipping, "Limit " + limit);
            if (limit == FloodFill.LIMIT) {
                assertFalse(plain.overflow());
                assertTrue(plain.cells().size() >= 256, "The thick gold lies in the box: " + plain.cells().size());
                assertTrue(reads[0] < BoxFloor.searched(box).sizeX() * BoxFloor.searched(box).sizeY() * BoxFloor.searched(box).sizeZ() / 2,
                        "Cubes without gold are never read: " + reads[0]);
            } else assertTrue(plain.overflow(), "Limit " + limit + " overflows");
        }
    }

    @Test void aCubeRuledOutIsNotRead() {
        sparseGold(7);
        var box = Zone.box(new Cell(8, 64, 8), 20, 2, 20).box();
        var result = BoxFloor.select(box, new BoxFloor.Materials() {
            @Override public boolean matches(int x, int y, int z) { return "minecraft:gold_block".equals(blocks.get(new Cell(x, y, z))); }
            @Override public boolean mayMatch(int cx, int cy, int cz) { return !(cx == 0 && cz == 0); }
        }, FloodFill.LIMIT);
        assertTrue(result.cells().stream().noneMatch(c -> c.x() >> 4 == 0 && c.z() >> 4 == 0), "Nothing from the ruled-out cube");
        assertTrue(result.cells().stream().anyMatch(c -> c.x() >> 4 != 0 || c.z() >> 4 != 0), "Everything else still: " + result.cells());
    }

    @Test void aSearchAdvancedRowByRowEndsAsSelectDoes() {
        sparseGold(42);
        var box = Zone.box(new Cell(0, 60, 0), 30, 20, 30).box();
        for (int limit : new int[] {FloodFill.LIMIT, 60}) {
            var search = new BoxFloor.Search(box, null, goldByCube(new int[1]), limit);
            int rows = 1;
            while (!search.advance()) rows++;
            assertTrue(search.advance(), "Done stays done");
            assertEquals(BoxFloor.select(world, box, Set.of("minecraft:gold_block"), limit), search.result(), "Limit " + limit);
            assertTrue(rows > 1, "Several rows");
        }
        assertThrows(IllegalStateException.class, () -> new BoxFloor.Search(box, null, (x, y, z) -> false, 1).result());
    }

    @Test void cellsOutsideTheBoundNeverMatch() {
        sparseGold(3);
        var box = Zone.box(new Cell(0, 60, 0), 30, 20, 30).box();
        var within = new Box(new Cell(-5, 0, -100), new Cell(12, 70, 100));
        var all = BoxFloor.select(world, box, Set.of("minecraft:gold_block"), FloodFill.LIMIT).cells();
        var clipped = BoxFloor.select(box, within, goldByCube(new int[1]), FloodFill.LIMIT).cells();
        assertEquals(all.stream().filter(within::contains).collect(Collectors.toSet()), clipped);
        assertEquals(Set.of(), BoxFloor.select(box, new Box(new Cell(100, 0, 100), new Cell(101, 1, 101)), goldByCube(new int[1]), 1).cells());
    }

    @Test void noMatchingBlockGivesAnEmptyFloor() {
        lectureHall();
        var result = BoxFloor.select(world, Zone.box(new Cell(0, 64, 0), 6, 4, 6).box(), Set.of("minecraft:lime_wool"), FloodFill.LIMIT);
        assertTrue(result.cells().isEmpty());
        assertFalse(result.overflow());
    }
}
