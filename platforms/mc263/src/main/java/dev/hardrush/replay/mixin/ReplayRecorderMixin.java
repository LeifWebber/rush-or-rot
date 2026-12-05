package dev.hardrush.replay.mixin;

import dev.hardrush.replay.ReplayCompat;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * The one point every packet of a replay passes before it is written: live packets, snapshots, rejoins, the recorder's
 * own player, the hotbar tracker. Applied only by {@link dev.hardrush.replay.ReplayMixinPlugin}.
 */
@Mixin(ReplayRecorder.class)
public abstract class ReplayRecorderMixin {
    // TODO: [Refactor] This hooks an internal method of Arcade Replay (ServerReplay's recorder library), named after
    // its Kotlin source; it is pinned to the versions in ReplayMixinPlugin.VERIFIED_ARCADE_REPLAY, and every upgrade
    // must check that record(Packet) is still where each packet is written before widening them. Once upstream offers
    // a supported way to transform recorded packets (GitHub issue #157), use that instead and drop this mixin.
    @ModifyVariable(method = "record(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"), argsOnly = true, require = 1)
    private Packet<?> hardrush$recordAsObserved(Packet<?> packet) {
        return ReplayCompat.recorded((ReplayRecorder) (Object) this, packet);
    }
}
