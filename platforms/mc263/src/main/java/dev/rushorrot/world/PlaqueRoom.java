package dev.rushorrot.world;

import dev.rushorrot.core.lobby.PlaqueLayout;
import dev.rushorrot.core.lobby.plan.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

/**
 * The room over a stand for the plaque over its figure's head: what {@link PlaqueLayout#place} goes by, in the camp
 * where the plaque is shown and in the workshop where its stand is checked.
 */
public final class PlaqueRoom {
    /** A standing figure's height. A block that ends under this is beside the body, not over the head. */
    private static final double HEAD = 1.8;
    /** How far up a block still counts: past the tallest plaque. */
    private static final int REACH = 6;

    private PlaqueRoom() {}

    /**
     * How far above the feet of a figure on {@code stand} the lowest block over its head begins;
     * {@link Double#POSITIVE_INFINITY} with none within {@link #REACH} blocks.
     *
     * <p>Every column the body stands in counts ({@link Point#footprint}): a plaque is centred on the point and reaches
     * into each. A block counts by its outline, whatever it lets through, since a plaque inside glass, leaves or a
     * hanging lantern reads badly too; a barrier or a structure void, which draw nothing, does not. A column whose chunk
     * is not loaded reads as open, and nothing is loaded to find out.
     */
    public static double over(Level level, Point stand) {
        double head = stand.y() + HEAD, lowest = Double.POSITIVE_INFINITY;
        var pos = new BlockPos.MutableBlockPos();
        for (var cell : stand.footprint()) {
            if (!level.hasChunk(cell.x() >> 4, cell.z() >> 4)) continue;
            for (int y = (int) Math.floor(head); y <= (int) Math.floor(stand.y()) + REACH && !level.isOutsideBuildHeight(y); y++) {
                pos.set(cell.x(), y, cell.z());
                var state = level.getBlockState(pos);
                if (state.isAir() || state.is(Blocks.BARRIER) || state.is(Blocks.STRUCTURE_VOID)) continue;
                var shape = state.getShape(level, pos);
                if (shape.isEmpty() || y + shape.max(Direction.Axis.Y) <= head) continue;
                lowest = Math.min(lowest, Math.max(y + shape.min(Direction.Axis.Y), head));
                break;
            }
        }
        return lowest - stand.y();
    }
}
