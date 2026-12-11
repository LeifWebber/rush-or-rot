package dev.rushorrot.player.mixin;

import dev.rushorrot.player.PlayerDisconnects;
import dev.rushorrot.player.ServerKicked;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The server-thread leave point; see {@link PlayerDisconnects} for why Fabric's DISCONNECT event is not used. */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class PlayerDisconnectMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = "onDisconnect", at = @At("HEAD"))
    private void ror$disconnected(DisconnectionDetails details, CallbackInfo ci) {
        PlayerDisconnects.fire(player, ((ServerKicked) this).ror$serverKick());
    }
}
