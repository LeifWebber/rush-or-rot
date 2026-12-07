package dev.hardrush.replay.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.authlib.GameProfile;
import dev.hardrush.replay.ReplayCompat;
import net.casual.arcade.replay.io.writer.flashback.FlashbackChunkedWriter;
import net.casual.arcade.replay.io.writer.flashback.FlashbackWriter;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Where a Flashback replay is set up: its metadata, whose name is the title of the replay in Flashback's list, and the
 * player it is filmed from ({@code create_local_player}), whose profile carries the skin the viewer draws it in. Applied
 * only by {@link dev.hardrush.replay.ReplayMixinPlugin}.
 */
@Mixin(FlashbackWriter.class)
public abstract class FlashbackWriterMixin {
    @Shadow @Final private FlashbackChunkedWriter writer;

    // TODO: [Refactor] This rewrites the metadata Arcade Replay (ServerReplay's recorder library) creates in its
    // constructor, where it always names the replay "Unnamed"; it is pinned to ReplayMixinPlugin.VERIFIED_ARCADE_REPLAY,
    // and every upgrade must check that the metadata is still created there and only copied afterwards. Once upstream
    // lets a recorder name its Flashback replay (GitHub issue #157), use that instead.
    @Inject(method = "<init>", at = @At("RETURN"), require = 1)
    private void hardrush$nameReplay(CallbackInfo ci) {
        var titled = ReplayCompat.titled(((FlashbackWriter) (Object) this).getRecorder(), writer.getMeta());
        ((FlashbackChunkedWriterAccessor) (Object) writer).hardrush$setMeta(titled);
    }

    // TODO: [Refactor] This hooks an internal method of Arcade Replay (ServerReplay's recorder library) and the one
    // getGameProfile() call in it; it is pinned to the versions in ReplayMixinPlugin.VERIFIED_ARCADE_REPLAY, and every
    // upgrade must check that writePlayer still takes the created player's profile from that call before widening them.
    // Once upstream offers a supported way to choose the filmed player's profile (GitHub issue #157), use that instead.
    @ModifyExpressionValue(method = "writePlayer(Lnet/minecraft/server/level/ServerPlayer;Ljava/util/Collection;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;getGameProfile()Lcom/mojang/authlib/GameProfile;"),
            require = 1)
    private GameProfile hardrush$writeAsSeenBySelf(GameProfile profile, @Local(argsOnly = true) ServerPlayer player) {
        return ReplayCompat.localPlayerProfile(((FlashbackWriter) (Object) this).getRecorder(), player, profile);
    }
}
