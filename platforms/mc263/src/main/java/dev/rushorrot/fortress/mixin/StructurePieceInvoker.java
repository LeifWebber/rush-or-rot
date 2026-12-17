package dev.rushorrot.fortress.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** A piece's own coordinates to the world's, by its box and orientation, as its {@code postProcess} places blocks. */
@Mixin(StructurePiece.class)
public interface StructurePieceInvoker {
    @Invoker("getWorldPos") BlockPos.MutableBlockPos ror$worldPos(int x, int y, int z);
}
