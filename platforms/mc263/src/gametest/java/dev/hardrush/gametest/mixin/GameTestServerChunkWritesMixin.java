package dev.hardrush.gametest.mixin;

import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Test artifact only: the GameTest server does not wait for the disk on every chunk write.
 *
 * <p>Vanilla {@code forceSynchronousWrites} answers {@code true} unless a subclass says otherwise. The dedicated
 * server asks {@code sync-chunk-writes} and the integrated one the client's options; the GameTest server overrides
 * nothing, so its region files open with {@code DSYNC} and each chunk write returns only once the disk confirmed it.
 * A baseline run leaves about 400 MB of chunks, and where a synchronous write costs milliseconds (WSL 2 managed
 * about 250 a second) saving them at shutdown took five to six minutes of a nine-minute run.
 *
 * <p>A stopping server still saves the whole world, so a failed run keeps its evidence; only surviving a machine
 * crash mid-run is given up, which no GameTest relies on. The regressions that kill a real server
 * ({@code scripts/server-crash.py}, {@code scripts/server-restart.py}) run the dedicated server, whose own setting
 * this never reaches.
 */
@Mixin(MinecraftServer.class)
public abstract class GameTestServerChunkWritesMixin {
    @Inject(method = "forceSynchronousWrites", at = @At("HEAD"), cancellable = true)
    private void hardrush$bufferGameTestChunkWrites(CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof GameTestServer) cir.setReturnValue(false);
    }
}
