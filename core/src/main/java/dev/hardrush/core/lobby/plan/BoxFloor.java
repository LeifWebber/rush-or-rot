package dev.hardrush.core.lobby.plan;

import java.util.*;

/**
 * Resolves a box zone marker with materials into floor cells: every block of those materials in the box, plus the
 * layer under its bottom face (the floor the marker stands on). Cells need not touch nor share a layer, so one box
 * covers a lecture hall's stepped rows and leaves its aisles out. Capped at {@link FloodFill#LIMIT} like a flood.
 */
public final class BoxFloor {
    /** Whether the block at a position is one of the box's materials. */
    @FunctionalInterface
    public interface Materials {
        boolean matches(int x, int y, int z);
    }

    /** The layers searched: the box's own and the one below it, whose tops are the box's bottom face. */
    public static Box searched(Box box) { return new Box(box.min().offset(0, -1, 0), box.max()); }

    /** {@code overflow} means more than {@code limit} cells matched; {@code cells} then holds the first {@code limit}. */
    public static FloodFill.Result select(Box box, Materials materials, int limit) {
        var area = searched(box);
        var cells = new LinkedHashSet<Cell>();
        for (int y = area.min().y(); y <= area.max().y(); y++)
            for (int z = area.min().z(); z <= area.max().z(); z++)
                for (int x = area.min().x(); x <= area.max().x(); x++) {
                    if (!materials.matches(x, y, z)) continue;
                    if (cells.size() >= limit) return new FloodFill.Result(cells, true);
                    cells.add(new Cell(x, y, z));
                }
        return new FloodFill.Result(cells, false);
    }

    /** {@link #select} by block id, for callers that read the world as ids. */
    public static FloodFill.Result select(BlockLookup world, Box box, Set<String> materials, int limit) {
        return select(box, (x, y, z) -> materials.contains(world.blockId(x, y, z)), limit);
    }
    private BoxFloor() {}
}
