package dev.rushorrot.core.lobby.plan;

import java.util.*;

/**
 * Resolves a box zone marker with materials into floor cells: every block of those materials in the box, plus the
 * layer under its bottom face (the floor the marker stands on). Cells need not touch nor share a layer, so one box
 * covers a lecture hall's stepped rows and leaves its aisles out. Capped at {@link FloodFill#LIMIT} like a flood.
 *
 * <p>The search visits cells layer by layer from the bottom, each layer by z then x, so on overflow the cells kept are
 * always the first {@code limit} in that order. A box may hold a million cells; {@link Materials#mayMatch} lets the
 * world rule out a whole {@link #CUBE}-sized cube at once without changing the result, and {@link Search} lets the
 * caller spread one search over several calls.
 */
public final class BoxFloor {
    /** The edge of the aligned cubes {@link Materials#mayMatch} is asked about: cube {@code (x >> 4, y >> 4, z >> 4)}. */
    public static final int CUBE = 16;

    /** Whether the block at a position is one of the box's materials. */
    @FunctionalInterface
    public interface Materials {
        boolean matches(int x, int y, int z);

        /**
         * False only when no cell of cube {@code (cx, cy, cz)} (blocks {@code cx * 16} to {@code cx * 16 + 15} and so on)
         * {@link #matches}; the search then skips the cube's cells. True is always safe.
         */
        default boolean mayMatch(int cx, int cy, int cz) { return true; }
    }

    /** The layers searched: the box's own and the one below it, whose tops are the box's bottom face. */
    public static Box searched(Box box) { return new Box(box.min().offset(0, -1, 0), box.max()); }

    /** The {@link #searched} cells inside {@code within} (null: no such bound); null when there are none. */
    public static Box searched(Box box, Box within) {
        var b = searched(box);
        if (within == null) return b;
        if (!b.intersects(within)) return null;
        return new Box(new Cell(Math.max(b.min().x(), within.min().x()), Math.max(b.min().y(), within.min().y()), Math.max(b.min().z(), within.min().z())),
                new Cell(Math.min(b.max().x(), within.max().x()), Math.min(b.max().y(), within.max().y()), Math.min(b.max().z(), within.max().z())));
    }

    /** {@code overflow} means more than {@code limit} cells matched; {@code cells} then holds the first {@code limit}. */
    public static FloodFill.Result select(Box box, Materials materials, int limit) {
        return select(box, null, materials, limit);
    }

    /** {@link #select}, cells outside {@code within} (null: no such bound) never matching. */
    public static FloodFill.Result select(Box box, Box within, Materials materials, int limit) {
        var search = new Search(box, within, materials, limit);
        while (!search.advance()) { }
        return search.result();
    }

    /** {@link #select} by block id, for callers that read the world as ids. */
    public static FloodFill.Result select(BlockLookup world, Box box, Set<String> materials, int limit) {
        return select(box, (x, y, z) -> materials.contains(world.blockId(x, y, z)), limit);
    }

    /**
     * One {@link #select} advanced a row (one layer's line along x) at a time; its {@link #result} is the same as
     * {@link #select}'s however it was advanced.
     */
    public static final class Search {
        private final Materials materials;
        private final int limit;
        private final LinkedHashSet<Cell> cells = new LinkedHashSet<>();
        /** The searched cells inside {@code within}; null when none are. */
        private final Box area;
        private int y, z;
        private FloodFill.Result result;

        public Search(Box box, Box within, Materials materials, int limit) {
            this.materials = materials;
            this.limit = limit;
            area = searched(box, within);
            if (area == null) result = new FloodFill.Result(Set.of(), false);
            else { y = area.min().y(); z = area.min().z(); }
        }

        /** Searches the next row; true once {@link #result} is ready, and on every call after. */
        public boolean advance() {
            if (result != null) return true;
            int x0 = area.min().x(), x1 = area.max().x();
            for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
                if (!materials.mayMatch(cx, y >> 4, z >> 4)) continue;
                for (int x = Math.max(x0, cx << 4), to = Math.min(x1, (cx << 4) + CUBE - 1); x <= to; x++) {
                    if (!materials.matches(x, y, z)) continue;
                    if (cells.size() >= limit) {
                        result = new FloodFill.Result(cells, true);
                        return true;
                    }
                    cells.add(new Cell(x, y, z));
                }
            }
            if (++z > area.max().z()) {
                z = area.min().z();
                if (++y > area.max().y()) result = new FloodFill.Result(cells, false);
            }
            return result != null;
        }

        public FloodFill.Result result() {
            if (result == null) throw new IllegalStateException("search not finished");
            return result;
        }
    }
    private BoxFloor() {}
}
