package dev.hardrush.locator.mixin;

import dev.hardrush.locator.TotemWaypoints;
import java.util.Optional;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.waypoints.WaypointTransmitter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LivingEntity.class)
public abstract class LivingEntityWaypointMixin {
    // Vanilla and PlayerLocator still decide whether and how precisely; only what the connection sends is the round's.
    @Inject(method = "makeWaypointConnectionWith", at = @At("RETURN"), cancellable = true)
    private void hardrush$roundMarker(ServerPlayer receiver,
            CallbackInfoReturnable<Optional<WaypointTransmitter.Connection>> callback) {
        var connection = callback.getReturnValue();
        if (connection.isEmpty()) return;
        var source = (LivingEntity) (Object) this;
        callback.setReturnValue(Optional.of(TotemWaypoints.connection(source, receiver, connection.get())));
    }
}
