package dev.rushorrot.protection.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.Entity;
import dev.rushorrot.protection.ProtectionRuntime;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A boat or raft in a sealed level stays where it was put: neither gravity, water, a bubble column nor a paddling
 * rider moves it. 26.3's {@code AbstractBoat.tick} moves a boat in this one call, and only while the server is its
 * authority (nobody steers it); a steering client's moves arrive as packets, which the network guards drop
 * ({@link ProtectionRuntime#holdVehicle}). Pushes are refused by ProtectionEntityMixin. Nor does it take in a mob that
 * walks into it, as an idle boat does: a camp boat is a seat for players ({@code SeatAccess}), and a mob from the pack
 * sitting in it would keep it from them.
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
    @WrapOperation(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;startRiding(Lnet/minecraft/world/entity/Entity;)Z"))
    private boolean boards(Entity rider, Entity boat, Operation<Boolean> original) {
        return !ProtectionRuntime.protectedEntity(boat) && original.call(rider, boat);
    }
}
