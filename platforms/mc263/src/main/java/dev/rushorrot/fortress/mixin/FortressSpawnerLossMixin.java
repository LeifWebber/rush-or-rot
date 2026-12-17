package dev.rushorrot.fortress.mixin;

import dev.rushorrot.fortress.FortressSpawners;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Every block change of a loaded server level ends here: vanilla 26.3's {@code Level.setBlock} calls
 * {@code updatePOIOnBlockStateChange(pos, old, new)} once the new state stands, whatever changed it (a player breaking
 * it, an explosion, a wither, a command, a piston). World generation comes here as well, on its worker threads
 * ({@code WorldGenRegion.setBlock} calls it for every block it replaces), which is why vanilla's own body hands its work
 * to the server thread. {@link FortressSpawners#blockChanged} keeps the removal of a spawner in the round's nether, and
 * leaves out what is not on the server thread.
 */
@Mixin(ServerLevel.class)
public abstract class FortressSpawnerLossMixin {
    @Inject(method = "updatePOIOnBlockStateChange", at = @At("HEAD"))
    private void ror$spawnerLost(BlockPos pos, BlockState oldState, BlockState newState, CallbackInfo callback) {
        FortressSpawners.blockChanged((ServerLevel) (Object) this, pos, oldState, newState);
    }
}
