package dev.hardrush.protection.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import dev.hardrush.protection.ProtectionRuntime;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A boat or raft in a sealed level stays where it was put: neither gravity, water, a bubble column nor a paddling
 * rider moves it. 26.3's {@code AbstractBoat.tick} moves a boat in this one call, and only while the server is its
 * authority (nobody steers it); a steering client's moves arrive as packets, which the network guards drop
 * ({@link ProtectionRuntime#holdVehicle}). Pushes are refused by ProtectionEntityMixin.
 */
@Mixin(AbstractBoat.class)
public abstract class ProtectionBoatMixin {
    @WrapWithCondition(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/vehicle/boat/AbstractBoat;move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V"))
    private boolean moves(AbstractBoat boat, MoverType type, Vec3 delta) {
        if (!ProtectionRuntime.protectedEntity(boat)) return true;
        boat.setDeltaMovement(Vec3.ZERO);
        return false;
    }
}
