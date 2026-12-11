package dev.rushorrot.protection.mixin;

import dev.rushorrot.protection.ProtectionRuntime;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.BlockAttachedEntity;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Camp decoration overrides {@code hurtServer} without reaching {@code LivingEntity}'s (ProtectionLivingMixin), and
 * vanilla calls it directly, not through {@code hurtOrSimulate} (ProtectionEntityMixin): {@code Entity.lavaHurt} and
 * {@code Entity.thunderHit}, for two. In 26.3 an armor stand and a block-attached entity
 * (cushion, painting) are then broken and dropped, an item frame drops what it shows first, and a vehicle (boat,
 * raft, minecart) breaks once its damage passes 40. Lobby packs bring all of them into the camp (issue 158), and may
 * set its weather to a thunderstorm; the camp refuses that damage here.
 */
@Mixin({ArmorStand.class, BlockAttachedEntity.class, ItemFrame.class, VehicleEntity.class})
public abstract class ProtectionDecorationMixin {
    @Inject(method = "hurtServer", at = @At("HEAD"), cancellable = true)
    private void hurt(ServerLevel level, DamageSource source, float amount, CallbackInfoReturnable<Boolean> ci) {
        if (ProtectionRuntime.rejectDamage((Entity) (Object) this, source)) ci.setReturnValue(false);
    }
}
