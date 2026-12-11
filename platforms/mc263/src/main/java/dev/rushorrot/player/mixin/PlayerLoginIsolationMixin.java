package dev.rushorrot.player.mixin;

import dev.rushorrot.player.PlayerProfiles;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerList.class)
public abstract class PlayerLoginIsolationMixin {
    @Inject(method = "placeNewPlayer", at = @At("HEAD"))
    private void ror$isolateBeforeLogin(Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo ci) {
        PlayerProfiles.beforeLogin(player);
    }
    @Inject(method = "placeNewPlayer", at = @At("TAIL"))
    private void ror$syncLobbyAfterLogin(Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo ci) {
        PlayerProfiles.afterLogin(player);
        // After vanilla's updateEntireScoreboard, so the packet-only list objective is not covered by the server's.
        dev.rushorrot.revival.TotemTab.joined(player);
    }
    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void ror$preserveUnsafeOriginal(ServerPlayer player, CallbackInfo ci) {
        if (!PlayerProfiles.allowVanillaSave(player)) {
            // DISCONNECT removes the managed entry before vanilla save(). Isolated monster/lobby
            // NBT must stay quarantined, while cumulative statistics are independent of round profiles.
            player.getStats().save();
            ci.cancel();
        }
    }
}
