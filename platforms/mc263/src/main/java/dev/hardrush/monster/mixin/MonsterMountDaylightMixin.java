package dev.hardrush.monster.mixin;

import dev.hardrush.monster.MonsterMounts;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A rider's own zombie horse or zombie nautilus ({@code burn_in_daylight}) shares its rider's sun immunity
 * (docs/plan/骑兵形态.md §4, docs/plan/溺尸骑兵.md §3). {@code Mob.aiStep} → {@code burnUndead} asks {@code isSunBurnTick}
 * before igniting or wearing a sun blocker; only the bound mount is spared, so a rider egg's or monster box's mount
 * still burns natively.
 */
@Mixin(Mob.class)
public abstract class MonsterMountDaylightMixin {
    @Inject(method = "isSunBurnTick", at = @At("HEAD"), cancellable = true)
    private void hardrush$mountShaded(CallbackInfoReturnable<Boolean> cir) {
        if (MonsterMounts.isMount((Mob) (Object) this)) cir.setReturnValue(false);
    }
}
