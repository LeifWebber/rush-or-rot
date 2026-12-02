package dev.hardrush.gametest.mixin;

import com.google.common.collect.ImmutableList;
import dev.hardrush.gametest.TestArenas;
import net.minecraft.gametest.framework.GameTestBatch;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Test artifact only: a batch of tests starts once the arenas ahead are loaded ({@link TestArenas#holdBatch}).
 *
 * <p>{@code runBatch} places the whole batch's structures and starts its tests on the server thread, first from
 * {@code GameTestServer.startTests} and then from the listener that sees the previous batch finish. Vanilla offers
 * nothing before the structures are placed, so the batch is held back here, before anything of it happens: no
 * structure is placed, no environment changes and no test is added to the ticker. The runner keeps its state while
 * it waits ({@code stopped} stays {@code false}, so a rerun requested meanwhile is queued as usual), and
 * {@link TestArenas} calls {@code runBatch} with the same index again at the end of a later tick. The index past the
 * last batch (the end of the run, where reruns are scheduled) is never held; the batches of a rerun are held like any
 * other. The GameTest server ends only once every test is done, which no test of a held batch is.
 */
@Mixin(GameTestRunner.class)
public abstract class GameTestRunnerArenaGateMixin {
    @Shadow private ImmutableList<GameTestBatch> batches;
    @Shadow @Final private MinecraftServer server;
    @Shadow private boolean stopped;

    @Inject(method = "runBatch", at = @At("HEAD"), cancellable = true)
    private void hardrush$awaitArenas(int batchIndex, CallbackInfo ci) {
        if (!stopped && batchIndex < batches.size() && TestArenas.holdBatch((GameTestRunner) (Object) this, batchIndex, server)) ci.cancel();
    }
}
