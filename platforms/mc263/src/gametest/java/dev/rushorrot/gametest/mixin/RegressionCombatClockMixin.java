package dev.rushorrot.gametest.mixin;

import dev.rushorrot.gametest.TenRoundGameTest;
import dev.rushorrot.combat.CombatRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Test artifact only: native lethal observation must share the accelerated Session clock. */
@Mixin(value = CombatRuntime.class, remap = false)
public abstract class RegressionCombatClockMixin {
    @Redirect(method = "observed", at = @At(value = "INVOKE", target = "Ljava/lang/System;nanoTime()J"))
    private static long ror$regressionClock() { return TenRoundGameTest.observationTime(); }
}
