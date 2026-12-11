package dev.rushorrot.protection.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.rushorrot.protection.ProtectionRuntime;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartBehavior;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A minecart of any kind in a sealed level stays where it was put. 26.3 runs all of a minecart's own motion in its
 * behaviour's tick (gravity, rails and powered rails, a rider's push, leaving the track, picking up mobs), so that
 * tick does not run there. Pushes by other entities are refused by ProtectionEntityMixin.
 */
@Mixin(AbstractMinecart.class)
public abstract class ProtectionMinecartMixin {
    @WrapWithCondition(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/vehicle/minecart/MinecartBehavior;tick()V"))
    private boolean moves(MinecartBehavior behavior) {
        var minecart = (AbstractMinecart) (Object) this;
        if (!ProtectionRuntime.protectedEntity(minecart)) return true;
        minecart.setDeltaMovement(Vec3.ZERO);
        return false;
    }
}
