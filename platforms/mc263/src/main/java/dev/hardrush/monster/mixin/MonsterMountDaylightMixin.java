package dev.hardrush.monster.mixin;

import dev.hardrush.monster.MonsterMounts;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A horseman's own zombie horse ({@code burn_in_daylight}) shares its rider's sun immunity (docs/plan/骑兵形态.md §4).
 * {@code Mob.aiStep} → {@code burnUndead} asks {@code isSunBurnTick} before igniting or wearing a sun blocker; only
 * the bound mount is spared, so a horseman egg's or monster box's zombie horse still burns natively.
 */
@Mixin(Mob.class)
public abstract class MonsterMountDaylightMixin {
    @Inject(method = "isSunBurnTick", at = @At("HEAD"), cancellable = true)
    private void hardrush$mountShaded(CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this instanceof AbstractHorse horse && MonsterMounts.isMount(horse)) cir.setReturnValue(false);
    }
}
