package dev.rushorrot.fortress;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.round.NetherFortresses;
import dev.rushorrot.core.round.StructurePlace;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** {@link FortressSite}: a fortress is its start chunk, and its markers aim at its start bridge's deck centre (§5 取点). */
class FortressSiteTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void theAnchorIsTheBoxsHorizontalCentreFiveAboveItsBottom() {
        // A start bridge crossing is 19 × 10 × 19: its deck's air begins five above the bottom.
        assertEquals(new StructurePlace(-91, 53, 209), FortressSite.anchor(new BoundingBox(-100, 48, 200, -82, 57, 218)));
    }

    @Test void theSiteIsTheStartChunkAndTheStartBridgesDeck() {
        var start = new NetherFortressPieces.StartPiece(RandomSource.create(7), 12 * 16 + 2, -40 * 16 + 2);
        var box = start.getBoundingBox();
        assertEquals(19, box.getXSpan());
        assertEquals(10, box.getYSpan());
        assertEquals(19, box.getZSpan());
        StructurePiece throne = new NetherFortressPieces.MonsterThrone(2, new BoundingBox(400, 64, 400, 406, 72, 408), Direction.NORTH);
        var expected = new FortressSite(new NetherFortresses.Start(12, -40),
                new StructurePlace(box.getCenter().getX(), box.minY() + 5, box.getCenter().getZ()));
        assertEquals(expected, FortressSite.of(structure(new ChunkPos(12, -40), start, throne)), "The start piece first, as vanilla builds it");
        assertEquals(expected, FortressSite.of(structure(new ChunkPos(12, -40), throne, start)), "The start piece wherever it is");
        assertEquals(new FortressSite(new NetherFortresses.Start(3, 4), new StructurePlace(403, 69, 404)),
                FortressSite.of(structure(new ChunkPos(3, 4), throne)), "Without a start piece, the first piece there is");
    }

    private static StructureStart structure(ChunkPos chunk, StructurePiece... pieces) {
        return new StructureStart(null, chunk, 0, new PiecesContainer(List.of(pieces)));
    }
}
