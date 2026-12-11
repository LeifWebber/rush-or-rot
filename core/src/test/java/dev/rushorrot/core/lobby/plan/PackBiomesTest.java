package dev.rushorrot.core.lobby.plan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PackBiomesTest {
    /** Blocks 0..31 on x and z: two chunks a side, so cells 0..7; two layers from y 64. */
    private static final Box BOUNDS = new Box(new Cell(3, 64, 5), new Cell(20, 70, 30));

    private static PackBiomes grid(String... ids) { return PackBiomes.of(0, 16, 0, 8, 2, 8, ids); }
    private static String[] filled(String id) {
        var ids = new String[8 * 2 * 8];
        Arrays.fill(ids, id);
        return ids;
    }

    @Test void oneBiomeIsOneRun() {
        var biomes = grid(filled("minecraft:snowy_plains"));
        assertEquals(List.of("minecraft:snowy_plains"), biomes.palette());
        assertArrayEquals(new int[]{128, 0}, biomes.runs());
        assertEquals("minecraft:snowy_plains", biomes.uniform().orElseThrow());
        assertEquals(List.of(), biomes.problems(BOUNDS));
    }

    @Test void oneBiomeOverABuildingCoversTheChunksAPackOfItCaptures() {
        // Blocks -19..40 by -3..17: chunks -2..2 by -1..1, in an overworld-type dimension (Y -64..319).
        var bounds = new Box(new Cell(-19, 64, -3), new Cell(40, 90, 17));
        var biomes = PackBiomes.covering(bounds, -64, 384, "minecraft:snowy_plains");
        assertEquals(new PackBiomes(-8, -16, -4, 20, 96, 12, List.of("minecraft:snowy_plains"), new int[]{20 * 96 * 12, 0}), biomes);
        assertEquals(List.of(), biomes.problems(bounds));
        assertEquals("minecraft:snowy_plains", biomes.uniform().orElseThrow());
        // What capturing those chunks cell by cell packs to.
        var ids = new String[20 * 96 * 12];
        Arrays.fill(ids, "minecraft:snowy_plains");
        assertEquals(PackBiomes.of(-8, -16, -4, 20, 96, 12, ids), biomes);
        assertTrue(PackBiomes.validId("terralith:cave/frostfire_caves") && !PackBiomes.validId("snowy_plains") && !PackBiomes.validId(null));
    }

    @Test void cellsComeBackWhereTheyWere() {
        var ids = filled("minecraft:plains");
        ids[0] = "minecraft:cherry_grove";
        // Layer 1, row z = 3, x = 5.
        ids[(1 * 8 + 3) * 8 + 5] = "minecraft:snowy_plains";
        var biomes = grid(ids);
        assertEquals(List.of("minecraft:cherry_grove", "minecraft:plains", "minecraft:snowy_plains"), biomes.palette());
        assertTrue(biomes.uniform().isEmpty());
        assertEquals(List.of(), biomes.problems(BOUNDS));
        var indices = biomes.indices();
        assertEquals("minecraft:cherry_grove", biomes.palette().get(indices[biomes.index(0, 16, 0)]));
        assertEquals("minecraft:snowy_plains", biomes.palette().get(indices[biomes.index(5, 17, 3)]));
        assertEquals("minecraft:plains", biomes.palette().get(indices[biomes.index(4, 17, 3)]));
        assertTrue(biomes.contains(7, 17, 7));
        assertFalse(biomes.contains(8, 17, 7));
        assertFalse(biomes.contains(0, 18, 0));
        assertEquals(biomes, grid(ids));
    }

    @Test void whatAStrangerCouldWriteIsRefused() {
        var good = grid(filled("minecraft:plains"));
        assertFalse(new PackBiomes(-4, 16, 0, 8, 2, 8, good.palette(), good.runs()).problems(BOUNDS).isEmpty(), "outside the pack's chunks");
        assertFalse(new PackBiomes(0, 16, 0, 12, 2, 8, good.palette(), new int[]{192, 0}).problems(BOUNDS).isEmpty(), "wider than the pack's chunks");
        assertFalse(new PackBiomes(0, 600, 0, 8, 2, 8, good.palette(), good.runs()).problems(BOUNDS).isEmpty(), "above the world");
        assertFalse(new PackBiomes(0, 16, 0, 8, 2, 8, good.palette(), new int[]{127, 0}).problems(BOUNDS).isEmpty(), "too few cells");
        assertFalse(new PackBiomes(0, 16, 0, 8, 2, 8, good.palette(), new int[]{128, 1}).problems(BOUNDS).isEmpty(), "index outside the palette");
        assertFalse(new PackBiomes(0, 16, 0, 8, 2, 8, good.palette(), new int[]{-1, 0, 129, 0}).problems(BOUNDS).isEmpty(), "negative run");
        assertFalse(new PackBiomes(0, 16, 0, 8, 2, 8, List.of("Not An Id"), good.runs()).problems(BOUNDS).isEmpty(), "bad id");
        assertFalse(new PackBiomes(0, 16, 0, 8, 2, 8, List.of("minecraft:plains", "minecraft:desert"), good.runs()).problems(BOUNDS).isEmpty(), "unused palette entry");
        assertFalse(new PackBiomes(0, 16, 0, 2000, 2000, 2000, good.palette(), good.runs()).problems(BOUNDS).isEmpty(), "absurd size");
        assertFalse(new PackBiomes(0, 16, 0, 0, 2, 8, good.palette(), good.runs()).problems(BOUNDS).isEmpty(), "empty box");
    }

    @Test void environmentKeepsTheMoonAndTheTimeOfDay() {
        var midnightOnDayNine = PackEnvironment.at(9L * 24000 + 18000, false, PackEnvironment.Weather.THUNDER, true);
        assertEquals(24000 + 18000, midnightOnDayNine.time(), "day nine is day one of the next moon cycle");
        assertEquals(18000, midnightOnDayNine.timeOfDay());
        assertEquals(6000, PackEnvironment.DEFAULT.timeOfDay());
        assertThrows(IllegalArgumentException.class, () -> new PackEnvironment(PackEnvironment.TIME_PERIOD, false, PackEnvironment.Weather.CLEAR, false));
        assertEquals(PackEnvironment.Weather.RAIN, PackEnvironment.Weather.byId("rain").orElseThrow());
        assertTrue(PackEnvironment.Weather.byId("hail").isEmpty());
    }
}
