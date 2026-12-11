package dev.rushorrot.protection.mixin;

import dev.rushorrot.protection.ProtectionRuntime;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.decoration.Cushion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A cushion's own {@code thunderHit} (26.3) kills it and drops its item without dealing any damage, so
 * ProtectionDecorationMixin never sees it. Other entities go through {@code Entity.thunderHit}, whose fire and damage
 * are refused already. A pack may give the camp a thunderstorm.
 */
@Mixin(Cushion.class)
public abstract class ProtectionCushionMixin {
    @Inject(method = "thunderHit", at = @At("HEAD"), cancellable = true)
    private void thunder(ServerLevel level, LightningBolt bolt, CallbackInfo ci) {
        if (ProtectionRuntime.protectedEntity((Cushion) (Object) this)) ci.cancel();
    }
}
