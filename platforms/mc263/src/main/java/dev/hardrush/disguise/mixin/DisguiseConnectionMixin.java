package dev.hardrush.disguise.mixin;

import dev.hardrush.disguise.MonsterDisguise;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import io.netty.channel.ChannelFutureListener;

@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class DisguiseConnectionMixin {
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;)V", at = @At("HEAD"), cancellable = true)
    private void hardrush$captureCosmeticBatch(Packet<?> packet, ChannelFutureListener listener, CallbackInfo callback) {
        if ((Object) this instanceof ServerGamePacketListenerImpl handler
                && MonsterDisguise.captureCosmeticBatch(handler.player, packet)) callback.cancel();
    }
    @ModifyVariable(
        method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;)V",
        at = @At("HEAD"),
        argsOnly = true
    )
    private Packet<?> hardrush$rewriteDisguisePacket(Packet<?> packet) {
        if ((Object) this instanceof ServerGamePacketListenerImpl handler) {
            // Observer appearance first, then the owner's private bow presentation, then the camp's honours (which
            // leave a disguised body's packets alone: a disguise is never outlined).
            var disguised = dev.hardrush.monster.MonsterBowDisplay.rewrite(handler.player, MonsterDisguise.rewrite(handler.player, packet));
            return dev.hardrush.lobby.CampHonourDisplay.rewrite(handler.player, disguised);
        }
        return packet;
    }
}
