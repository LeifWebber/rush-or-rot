package dev.hardrush.protection.mixin;

import dev.hardrush.protection.ProtectionRuntime;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * An armour stand overrides {@code hurtServer} without calling the living entity's, so {@link ProtectionLivingMixin}
 * never sees its damage: an explosion breaks it outright. Lobby packs may carry decorative stands, and a winner's
 * firework burst in camp deals explosion damage to every living entity in reach; the camp refuses it here too.
 */
@Mixin(ArmorStand.class)
public abstract class ProtectionArmorStandMixin {
    @Inject(method = "hurtServer", at = @At("HEAD"), cancellable = true)
    private void hurt(ServerLevel level, DamageSource source, float amount, CallbackInfoReturnable<Boolean> ci) {
        if (ProtectionRuntime.rejectDamage((ArmorStand) (Object) this, source)) ci.setReturnValue(false);
    }
}
