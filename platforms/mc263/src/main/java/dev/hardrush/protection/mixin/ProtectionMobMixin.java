package dev.hardrush.protection.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.hardrush.protection.ProtectionRuntime;
import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A mob in a sealed level picks nothing up: a monster coin or a victim's head lying in the camp moves only through
 * {@code CampTransfers}, and a zombie, fox, allay, piglin or villager taking one would lose it. Every mob's pickup runs in
 * {@code Mob.aiStep}, behind {@code canPickUpLoot()} and the level's {@code mob_griefing}, whichever rules an operator sets.
 */
// TODO: [Refactor] 26.3 has every mob pick items up in Mob.aiStep's one loop (subclasses override canPickUpLoot,
// wantsToPickUp and pickUpItem, not the loop). After a Minecraft upgrade check that no mob picks items up elsewhere.
@Mixin(Mob.class)
public abstract class ProtectionMobMixin {
    @ModifyExpressionValue(method = "aiStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Mob;canPickUpLoot()Z"))
    private boolean hardrush$noPickupInSealedLevel(boolean canPickUp) {
        return canPickUp && !ProtectionRuntime.protectedEntity((Mob) (Object) this);
    }
}
