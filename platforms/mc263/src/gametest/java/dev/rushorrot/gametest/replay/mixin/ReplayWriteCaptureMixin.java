package dev.rushorrot.gametest.replay.mixin;

import dev.rushorrot.gametest.replay.RecordedPackets;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sees the very packet a recorder hands its writer, after Rush or Rot's compatibility layer has had its say: the recorder
 * prepares its automatic initialization right before writing, once every filter has passed, and writes the parameter
 * it reads here. (Mixin rejects the writer's Kotlin-mangled method name as an injection target.)
 */
@Mixin(ReplayRecorder.class)
public abstract class ReplayWriteCaptureMixin {
    @Inject(method = "record(Lnet/minecraft/network/protocol/Packet;)V",
            at = @At(value = "INVOKE", target = "Lnet/casual/arcade/replay/recorder/ReplayRecorder;runPreAutomaticInitialization()V"))
    private void ror$captureWritten(Packet<?> packet, CallbackInfo callback) {
        RecordedPackets.written((ReplayRecorder) (Object) this, packet);
    }
}
