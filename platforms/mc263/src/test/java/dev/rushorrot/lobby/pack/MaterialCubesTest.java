package dev.rushorrot.lobby.pack;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.Box;
import dev.rushorrot.core.lobby.plan.BoxFloor;
import dev.rushorrot.core.lobby.plan.Cell;
import dev.rushorrot.core.lobby.plan.FloodFill;
import dev.rushorrot.core.lobby.plan.Zone;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Issue #165: a box search that rules out whole chunk sections reads the same floor as one reading every cell the way
 * {@code Level.getBlockState} does.
 */
class MaterialCubesTest {
    /** Like the overworld: sections -4 to 19, y -64 to 319. */
    static final int MIN_SECTION = -4, SECTIONS = 24;

    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    /** Chunk columns made on first write; columns listed in {@code unloaded} are not given out. */
    static final class World implements MaterialCubes.Columns {
        final Map<Long, LevelChunkSection[]> columns = new HashMap<>();
        final Set<Long> unloaded = new java.util.HashSet<>();

        void set(int x, int y, int z, BlockState state) {
            sections(x >> 4, z >> 4)[(y >> 4) - MIN_SECTION].setBlockState(x & 15, y & 15, z & 15, state, false);
        }
        @Override public LevelChunkSection[] sections(int cx, int cz) {
            if (unloaded.contains(key(cx, cz))) return null;
            return columns.computeIfAbsent(key(cx, cz), k -> {
                var out = new LevelChunkSection[SECTIONS];
                for (int i = 0; i < SECTIONS; i++)
                    out[i] = new LevelChunkSection(new PalettedContainer<>(Blocks.AIR.defaultBlockState(), Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY)), null);
                return out;
            });
        }
        @Override public int minSectionY() { return MIN_SECTION; }

        /** What {@code Level.getBlockState} returns; null for an unloaded column. */
        BlockState read(int x, int y, int z) {
            var sections = sections(x >> 4, z >> 4);
            if (sections == null) return null;
            int index = (y >> 4) - MIN_SECTION;
            if (index < 0 || index >= SECTIONS) return Blocks.VOID_AIR.defaultBlockState();
            var section = sections[index];
            return section.hasOnlyAir() ? Blocks.AIR.defaultBlockState() : section.getBlockState(x & 15, y & 15, z & 15);
        }
        static long key(int cx, int cz) { return ((long) cx << 32) ^ (cz & 0xffffffffL); }
    }

    /** The search as it was before #165: every cell asked, inside the area and loaded, then read and compared. */
    static FloodFill.Result everyCell(World world, Box box, Box area, Set<Block> blocks, int limit) {
        return BoxFloor.select(box, (x, y, z) -> {
            if (!area.contains(new Cell(x, y, z))) return false;
            var state = world.read(x, y, z);
            return state != null && blocks.contains(state.getBlock());
        }, limit);
    }
    static FloodFill.Result bySection(World world, Box box, Box area, Set<Block> blocks, int limit) {
        var searched = BoxFloor.searched(box, area);
        return searched == null ? new FloodFill.Result(Set.of(), false)
                : BoxFloor.select(box, area, new MaterialCubes(world, searched, blocks), limit);
    }

    /** A stone floor at y 63 over 160×160 blocks, scattered decorations above, and sparse gold. */
    static World lobby(long seed) {
        var world = new World();
        var random = new Random(seed);
        for (int x = -80; x < 80; x++) for (int z = -80; z < 80; z++) world.set(x, 63, z, Blocks.STONE.defaultBlockState());
        for (int i = 0; i < 2000; i++)
            world.set(random.nextInt(-80, 80), random.nextInt(64, 140), random.nextInt(-80, 80),
                    (random.nextBoolean() ? Blocks.OAK_PLANKS : Blocks.GLASS).defaultBlockState());
        for (int i = 0; i < 60; i++)
            world.set(random.nextInt(-80, 80), random.nextInt(60, 140), random.nextInt(-80, 80), Blocks.GOLD_BLOCK.defaultBlockState());
        return world;
    }

    @Test void readsTheSameFloorAsReadingEveryCell() {
        var world = lobby(165);
        var area = new Box(new Cell(-70, -64, -70), new Cell(70, 319, 70));
        for (var spec : new int[][] {{0, 64, 0, 64, 64}, {5, 70, -3, 20, 10}, {-60, 62, 60, 30, 40}, {0, 300, 0, 10, 30}}) {
            var box = Zone.box(new Cell(spec[0], spec[1], spec[2]), spec[3], spec[4], spec[3]).box();
            for (var blocks : java.util.List.of(Set.of(Blocks.GOLD_BLOCK), Set.of(Blocks.GOLD_BLOCK, Blocks.GLASS), Set.of(Blocks.EMERALD_BLOCK),
                    Set.of(Blocks.AIR), Set.of(Blocks.VOID_AIR, Blocks.STONE)))
                for (int limit : new int[] {FloodFill.LIMIT, 7}) {
                    var expected = everyCell(world, box, area, blocks, limit);
                    assertEquals(expected, bySection(world, box, area, blocks, limit), "Box " + box + " of " + blocks + ", limit " + limit);
                }
        }
    }

    @Test void anUnloadedColumnReadsAsNothingAndSaysSo() {
        var world = lobby(7);
        var area = new Box(new Cell(-70, -64, -70), new Cell(70, 319, 70));
        var box = Zone.box(new Cell(0, 64, 0), 40, 80, 40).box();
        var blocks = Set.of(Blocks.GOLD_BLOCK, Blocks.STONE);
        var all = new MaterialCubes(world, BoxFloor.searched(box, area), blocks);
        assertFalse(all.partial());
        world.unloaded.add(World.key(1, 1));
        var cubes = new MaterialCubes(world, BoxFloor.searched(box, area), blocks);
        assertTrue(cubes.partial());
        assertEquals(everyCell(world, box, area, blocks, FloodFill.LIMIT), BoxFloor.select(box, area, cubes, FloodFill.LIMIT));
        assertTrue(BoxFloor.select(box, area, cubes, FloodFill.LIMIT).cells().stream().noneMatch(c -> c.x() >> 4 == 1 && c.z() >> 4 == 1));
        var outside = Zone.box(new Cell(500, 64, 500), 3, 3, 3).box();
        assertFalse(new MaterialCubes(world, BoxFloor.searched(outside), blocks).partial(), "Columns never written read as empty, not unloaded");
    }

    /**
     * Not an assertion, a measurement (issue #165): eight boxes of the largest size over a built lobby, none holding
     * their material, searched the old way and by section. The times go to the test's standard output.
     */
    @Test void measuresEightLargestBoxesWithoutAMatch() {
        var world = lobby(1);
        var area = new Box(new Cell(-200, -64, -200), new Cell(200, 319, 200));
        var blocks = Set.of(Blocks.EMERALD_BLOCK);
        var boxes = new java.util.ArrayList<Box>();
        for (int i = 0; i < 8; i++) boxes.add(Zone.box(new Cell(i % 2 * 8 - 4, 64, i / 2 * 4 - 6), 64, 64, 64).box());
        long[] best = {Long.MAX_VALUE, Long.MAX_VALUE};
        for (int round = 0; round < 5; round++) {
            long started = System.nanoTime();
            for (var box : boxes) assertTrue(everyCell(world, box, area, blocks, FloodFill.LIMIT).cells().isEmpty());
            best[0] = Math.min(best[0], System.nanoTime() - started);
            started = System.nanoTime();
            for (var box : boxes) assertTrue(bySection(world, box, area, blocks, FloodFill.LIMIT).cells().isEmpty());
            best[1] = Math.min(best[1], System.nanoTime() - started);
        }
        System.out.printf("[issue-165] 8 boxes of radius 64, no match: every cell %.1f ms, by section %.3f ms (best of 5)%n",
                best[0] / 1e6, best[1] / 1e6);
    }
}
