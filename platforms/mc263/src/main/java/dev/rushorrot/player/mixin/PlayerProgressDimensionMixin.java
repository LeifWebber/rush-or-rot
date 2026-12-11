package dev.rushorrot.player.mixin;

import dev.rushorrot.record.ProgressRuntime;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
public abstract class PlayerProgressDimensionMixin {
    @Inject(method = "triggerDimensionChangeTriggers", at = @At("TAIL"))
    private void ror$captureEndPresence(ServerLevel previous, CallbackInfo ci) {
        ProgressRuntime.dimensionChanged((ServerPlayer) (Object) this);
        dev.rushorrot.endportal.EndPortalEntries.dimensionChanged((ServerPlayer) (Object) this, previous);
    }
}
