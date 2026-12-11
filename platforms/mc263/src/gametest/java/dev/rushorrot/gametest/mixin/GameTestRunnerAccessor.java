package dev.rushorrot.gametest.mixin;

import net.minecraft.gametest.framework.GameTestRunner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Test artifact only: {@link dev.rushorrot.gametest.TestArenas} runs a batch its gate held back once its arenas are loaded. */
@Mixin(GameTestRunner.class)
public interface GameTestRunnerAccessor {
    @Accessor("stopped") boolean ror$stopped();

    @Invoker("runBatch") void ror$runBatch(int batchIndex);
}
