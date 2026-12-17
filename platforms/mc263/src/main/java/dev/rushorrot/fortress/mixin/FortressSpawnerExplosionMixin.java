package dev.rushorrot.fortress.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.rushorrot.fortress.FortressSpawners;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ServerExplosion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The blocks an explosion is about to blow ({@code ServerExplosion.calculateExplodedPositions}, which {@code explode}
 * both destroys and sets fire to): one a monster player set off leaves a fortress's spawners standing
 * ({@link FortressSpawners#spareFromMonsters}).
 */
@Mixin(ServerExplosion.class)
public abstract class FortressSpawnerExplosionMixin {
    @ModifyReturnValue(method = "calculateExplodedPositions", at = @At("RETURN"))
    private List<BlockPos> ror$spareFortressSpawners(List<BlockPos> positions) {
        return FortressSpawners.spareFromMonsters((ServerExplosion) (Object) this, positions);
    }
}
