package dev.hardrush.replay.mixin;

import dev.hardrush.replay.ReplayCompat;
import java.util.function.Consumer;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorder;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Where a player recorder walks the chunks of a snapshot. Applied only by
 * {@link dev.hardrush.replay.ReplayMixinPlugin}.
 */
@Mixin(ReplayPlayerRecorder.class)
public abstract class ReplayPlayerRecorderMixin {
    // TODO: [Refactor] This hooks an internal method of Arcade Replay (ServerReplay's recorder library); it is pinned
    // to ReplayMixinPlugin.VERIFIED_ARCADE_REPLAY, and every upgrade must check that forEachChunk is still called only
    // by ChunkSender.sendChunks, for a snapshot, whose consumer waits on the server thread for each chunk it is handed.
    // Once upstream stops waiting for chunks in a player's snapshot, or offers a setting for it, use that instead and
    // drop this mixin.
    @ModifyVariable(method = "forEachChunk(Ljava/util/function/Consumer;)V", at = @At("HEAD"), argsOnly = true, require = 1)
    private Consumer<ChunkPos> hardrush$snapshotLoadedChunksOnly(Consumer<ChunkPos> send) {
        return ReplayCompat.loadedChunksOnly((ReplayPlayerRecorder) (Object) this, send);
    }
}
