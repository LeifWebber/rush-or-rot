package dev.rushorrot.core.lobby.plan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class PointTest {
    @Test void aClickSnapsToTheCentreUnlessItIsNearAnEdge() {
        assertEquals(10.5, Point.snapToHalfBlock(10.5));
        assertEquals(10.5, Point.snapToHalfBlock(10.21));
        assertEquals(10.5, Point.snapToHalfBlock(10.79));
        assertEquals(10, Point.snapToHalfBlock(10.19));
        assertEquals(11, Point.snapToHalfBlock(10.81));
        assertEquals(11, Point.snapToHalfBlock(11.0), "The face's far edge is the next block's near edge");
        assertEquals(-10, Point.snapToHalfBlock(-10.1), "Negative coordinates snap the same way");
        assertEquals(-10.5, Point.snapToHalfBlock(-10.5));
        assertEquals(-11, Point.snapToHalfBlock(-10.9));
    }

    @Test void aFootprintCoversTheBlocksABodyOverlaps() {
        assertEquals(List.of(new Cell(10, 65, 20)), new Point(10.5, 65, 20.5, 0).footprint(), "A block's centre");
        assertEquals(List.of(new Cell(9, 65, 20), new Cell(10, 65, 20)), new Point(10, 65, 20.5, 0).footprint(), "Between two blocks");
        assertEquals(List.of(new Cell(9, 65, 19), new Cell(10, 65, 19), new Cell(9, 65, 20), new Cell(10, 65, 20)),
                new Point(10, 65, 20, 0).footprint(), "Where four meet");
        assertEquals(List.of(new Cell(-11, 65, -1)), new Point(-10.5, 65.2, -0.5, 0).footprint(), "Negative coordinates, feet on a slab");
        assertEquals(List.of(new Cell(10, 65, 20)), new Point(10.7, 65, 20.5, 0).footprint(), "Reaching exactly to a face does not cross it");
    }
}
