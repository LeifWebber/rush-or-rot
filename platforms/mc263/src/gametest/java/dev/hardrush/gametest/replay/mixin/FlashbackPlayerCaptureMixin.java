package dev.hardrush.gametest.replay.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.authlib.GameProfile;
import dev.hardrush.gametest.replay.RecordedLocalPlayers;
import net.casual.arcade.replay.io.writer.flashback.FlashbackWriter;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sees the very profile a Flashback writer encodes into its {@code create_local_player} action, after HardRush's
 * compatibility layer has had its say: the writer keeps it in its one profile local and hands it to the action it
 * queues here.
 */
@Mixin(FlashbackWriter.class)
public abstract class FlashbackPlayerCaptureMixin {
    @Inject(method = "writePlayer(Lnet/minecraft/server/level/ServerPlayer;Ljava/util/Collection;)V",
            at = @At(value = "INVOKE", target = "Lnet/casual/arcade/replay/io/writer/flashback/FlashbackWriter;writeActionAsync(Lnet/casual/arcade/replay/util/flashback/FlashbackAction;Lkotlin/jvm/functions/Function1;)Ljava/util/concurrent/CompletableFuture;"))
    private void hardrush$captureLocalPlayer(ServerPlayer player, java.util.Collection<?> packets, CallbackInfo callback,
                                             @Local GameProfile profile) {
        RecordedLocalPlayers.written(((FlashbackWriter) (Object) this).getRecorder(), profile);
    }
}
