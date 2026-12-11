package dev.rushorrot.core.lobby.plan;

import java.util.ArrayList;
import java.util.List;

/**
 * An entity's feet position and facing, in absolute world coordinates. A point need not sit at a block's centre: the
 * workshop snaps point and model markers to half blocks ({@link #snapToHalfBlock}), so a booth can stand between the
 * four blocks of a 2×2 plinth.
 */
public record Point(double x, double y, double z, float yaw) {
    /** Half a player's width: how far a body standing here reaches past the point on each horizontal axis. */
    public static final double HALF_WIDTH = .3;
    /**
     * How far from a block's edge, as a fraction of the block, a click on its top face still snaps to that edge
     * rather than the centre. Per axis, so the centre takes the middle 0.6 × 0.6 of the face, each corner 0.2 × 0.2.
     */
    public static final double EDGE_BAND = .2;

    /** The block the feet are inside. */
    public Cell cell() { return new Cell((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z)); }

    /**
     * The feet-level blocks a player standing here overlaps: one at a block's centre, two on the line between two
     * blocks, four at the corner where four meet. Anything that keeps a point clear or asks whether it can be stood on
     * goes by these, not by {@link #cell()} alone.
     */
    public List<Cell> footprint() {
        int y0 = (int) Math.floor(y);
        var cells = new ArrayList<Cell>(4);
        for (int cz = low(z); cz <= high(z); cz++)
            for (int cx = low(x); cx <= high(x); cx++) cells.add(new Cell(cx, y0, cz));
        return List.copyOf(cells);
    }
    private static int low(double v) { return (int) Math.floor(v - HALF_WIDTH); }
    // A body reaching exactly to a block's face does not overlap that block.
    private static int high(double v) { return (int) Math.ceil(v + HALF_WIDTH) - 1; }

    /**
     * A clicked coordinate on a block's top face, snapped to that block's centre, or to its edge when the click lies
     * within {@link #EDGE_BAND} of it: the whole, half or next whole block.
     */
    public static double snapToHalfBlock(double clicked) {
        double block = Math.floor(clicked), within = clicked - block;
        if (within < EDGE_BAND) return block;
        if (within > 1 - EDGE_BAND) return block + 1;
        return block + .5;
    }
}
