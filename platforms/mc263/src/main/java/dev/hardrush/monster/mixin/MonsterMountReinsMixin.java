package dev.hardrush.monster.mixin;

import dev.hardrush.monster.MonsterMounts;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A monster's own mount is steered by its rider alone (docs/plan/骑兵形态.md §7). With the rider off, the pillion
 * companion left in the saddle would be its first passenger, and {@code Mob.getControllingPassenger} (which
 * {@code AbstractHorse.getControllingPassenger} falls back to without a player in front) would hand it the reins: a
 * camel husk would carry its parched off after the parched's own target. Every use of the controller (travel, AI,
 * {@code isControlledByLocalInstance}) asks this method, so answering "nobody" here is the one place to stop it.
 */
@Mixin(AbstractHorse.class)
public abstract class MonsterMountReinsMixin {
    @Inject(method = "getControllingPassenger", at = @At("HEAD"), cancellable = true)
    private void hardrush$riderOnly(CallbackInfoReturnable<LivingEntity> cir) {
        if (MonsterMounts.reinsWithheld((AbstractHorse) (Object) this)) cir.setReturnValue(null);
    }
}
