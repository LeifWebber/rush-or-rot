package dev.rushorrot.fortress;

import dev.rushorrot.core.round.NetherFortresses;
import dev.rushorrot.core.round.StructurePlace;
import java.util.Objects;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;

/**
 * One nether fortress as 下界要塞的发现与公布 knows it (docs/plan/命运图腾与下界要塞.md §5 发现记录、取点): its identity, the
 * chunk its structure start lies in, and the fixed point its markers aim at, the centre of its start bridge crossing
 * standing on the deck. Both come from the {@link StructureStart} alone, the same for every piece of the fortress, every
 * visitor and every restart, whether or not anyone has walked into it. This is not the 要塞指针's point, which stays the
 * blaze spawner platform's ({@code StrongholdCompass.fortressCentre}).
 *
 * <p>Vanilla 26.3 builds a fortress from a {@link NetherFortressPieces.StartPiece} (a {@code BridgeCrossing}, 19 × 10 × 19)
 * added to the pieces before any other ({@code NetherFortressStructure.generatePieces}), and keeps the pieces in that order
 * when it saves and loads the start ({@code PiecesContainer.save}, {@code load}). The deck's bricks are the box's layers
 * 3 and 4, the air above it begins at layer 5.
 */
public record FortressSite(NetherFortresses.Start start, StructurePlace anchor) {
    /** How far above the start bridge's box bottom a player stands on its deck. */
    public static final int DECK_HEIGHT = 5;

    public FortressSite { Objects.requireNonNull(start); Objects.requireNonNull(anchor); }

    /**
     * The site of the fortress {@code start} built: a valid start of {@code minecraft:fortress}. Aims at its start piece,
     * the first piece; should a start lack one (a piece that failed to load), the first piece it has, and with no piece at
     * all the whole structure's box, so a fortress always has a point.
     */
    public static FortressSite of(StructureStart start) {
        var chunk = start.getChunkPos();
        var pieces = start.getPieces();
        var box = pieces.stream().filter(NetherFortressPieces.StartPiece.class::isInstance).findFirst()
                .or(() -> pieces.stream().findFirst())
                .map(piece -> piece.getBoundingBox()).orElseGet(start::getBoundingBox);
        return new FortressSite(new NetherFortresses.Start(chunk.x(), chunk.z()), anchor(box));
    }

    /** The point to aim at for a start bridge in {@code box}: its horizontal centre, standing on its deck. */
    public static StructurePlace anchor(BoundingBox box) {
        var centre = box.getCenter();
        return new StructurePlace(centre.getX(), box.minY() + DECK_HEIGHT, centre.getZ());
    }
}
