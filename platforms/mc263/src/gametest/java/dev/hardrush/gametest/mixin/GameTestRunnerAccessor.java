package dev.hardrush.gametest.mixin;

import net.minecraft.gametest.framework.GameTestRunner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Test artifact only: {@link dev.hardrush.gametest.TestArenas} runs a batch its gate held back once its arenas are loaded. */
@Mixin(GameTestRunner.class)
public interface GameTestRunnerAccessor {
    @Accessor("stopped") boolean hardrush$stopped();

    @Invoker("runBatch") void hardrush$runBatch(int batchIndex);
}
