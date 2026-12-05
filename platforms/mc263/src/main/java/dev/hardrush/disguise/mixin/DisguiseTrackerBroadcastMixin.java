package dev.hardrush.disguise.mixin;

import dev.hardrush.disguise.MonsterDisguise;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Where vanilla sends an entity's update to every player tracking it, each through its connection's observer view: once
 * it has, a disguised player's metadata is what all of them hold, which the disguise's own fallback broadcast must not
 * repeat ({@link MonsterDisguise#noteSentToTrackers}).
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public abstract class DisguiseTrackerBroadcastMixin {
    @Inject(method = "sendToTrackingPlayers(Lnet/minecraft/network/protocol/Packet;)V", at = @At("TAIL"))
    private void hardrush$noteSentToTrackers(Packet<?> packet, CallbackInfo callback) {
        MonsterDisguise.noteSentToTrackers(packet);
    }
}
