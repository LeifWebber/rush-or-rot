package dev.rushorrot.core.lobby.plan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PackMapsTest {
    private static PackMaps.Sheet sheet(int scale, int x, int z, int pixels) { return new PackMaps.Sheet(scale, x, z, new byte[pixels]); }
    private static PackMaps.Sheet sheet() { return sheet(0, 0, 0, PackMaps.PIXELS); }

    @Test void aWallOfMapsIsAcceptable() {
        assertEquals(List.of(), new PackMaps(List.of(sheet(), sheet(4, -30_000_000, 30_000_000, PackMaps.PIXELS))).problems());
        assertEquals(List.of(), new PackMaps(Collections.nCopies(PackMaps.MAX_SHEETS, sheet())).problems());
    }

    @Test void sheetsAreComparedByPicture() {
        var colors = new byte[PackMaps.PIXELS];
        colors[5] = 34;
        var a = new PackMaps.Sheet(1, 64, -64, colors);
        assertEquals(a, new PackMaps.Sheet(1, 64, -64, colors.clone()));
        assertEquals(a.hashCode(), new PackMaps.Sheet(1, 64, -64, colors.clone()).hashCode());
        assertNotEquals(a, sheet(1, 64, -64, PackMaps.PIXELS));
        // Neither the array handed in nor the one handed out is the sheet's own.
        colors[5] = 0;
        a.colors()[5] = 0;
        assertEquals(34, a.colors()[5]);
    }

    @Test void noneOrTooManyAreRefused() {
        assertFalse(new PackMaps(List.of()).problems().isEmpty());
        var problems = new PackMaps(Collections.nCopies(PackMaps.MAX_SHEETS + 1, sheet())).problems();
        assertEquals(1, problems.size());
        assertTrue(problems.getFirst().contains("最多 " + PackMaps.MAX_SHEETS), problems.toString());
    }

    @Test void aPictureOfAnotherSizeIsRefused() {
        for (int pixels : new int[]{0, PackMaps.PIXELS - 1, PackMaps.PIXELS + 1, 4 * PackMaps.PIXELS})
            assertFalse(new PackMaps(List.of(sheet(), sheet(0, 0, 0, pixels))).problems().isEmpty(), pixels + " pixels");
    }

    @Test void scaleAndCentreStayInsideVanillasLimits() {
        for (int scale : new int[]{-1, 5, 127, Integer.MIN_VALUE})
            assertFalse(new PackMaps(List.of(sheet(scale, 0, 0, PackMaps.PIXELS))).problems().isEmpty(), "scale " + scale);
        for (int at : new int[]{30_000_001, -30_000_001, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertFalse(new PackMaps(List.of(sheet(0, at, 0, PackMaps.PIXELS))).problems().isEmpty(), "x " + at);
            assertFalse(new PackMaps(List.of(sheet(0, 0, at, PackMaps.PIXELS))).problems().isEmpty(), "z " + at);
        }
    }

    @Test void manyBadSheetsGiveOneReason() {
        var bad = new ArrayList<PackMaps.Sheet>();
        for (int i = 0; i < PackMaps.MAX_SHEETS; i++) bad.add(sheet(9, 0, 0, 3));
        assertEquals(1, new PackMaps(bad).problems().size());
    }
}
