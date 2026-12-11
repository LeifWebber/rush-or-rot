package dev.rushorrot.player.mixin;

import dev.rushorrot.player.ClientLevelLoad;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tracks the native client's load acknowledgement per level, not only per login. See {@link ClientLevelLoad}.
 *
 * <p>The loaded packet names no level, so one the client sent for the previous level can still be in flight when the
 * respawn packet goes out. Every respawn path (vanilla dimension teleport, {@code PlayerList.respawn}, the owner-skin
 * refresh) follows the respawn packet with a position packet, and the client acknowledges that teleport while handling
 * it, after the respawn. The connection is ordered, so a loaded packet counts only once that acknowledgement arrived.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class PlayerLevelLoadMixin implements ClientLevelLoad {
    @Unique private static final int NO_TELEPORT = Integer.MIN_VALUE;
    @Unique private boolean ror$levelLoading;
    @Unique private int ror$arrivalTeleport = NO_TELEPORT;
    @Unique private boolean ror$arrived;
    @Unique private int ror$levelEpoch;

    @Shadow public abstract boolean hasClientLoaded();

    // RETURN is only reached on the server thread: off-thread calls throw inside vanilla's PacketUtils rescheduling.
    @Inject(method = "handleAcceptTeleportPacket", at = @At("RETURN"))
    private void ror$acceptArrival(ServerboundAcceptTeleportationPacket packet, CallbackInfo ci) {
        if (ror$levelLoading && ror$arrivalTeleport != NO_TELEPORT && packet.id() == ror$arrivalTeleport) ror$arrived = true;
    }

    @Inject(method = "handleAcceptPlayerLoad", at = @At("RETURN"))
    private void ror$acceptLevelLoad(ServerboundPlayerLoadedPacket packet, CallbackInfo ci) {
        // Before the arrival acknowledgement this packet still belongs to the previous level.
        if (ror$arrived) ror$levelLoading = false;
    }

    @Override public boolean ror$levelLoaded() { return !ror$levelLoading && hasClientLoaded(); }

    @Override public int ror$levelEpoch() { return ror$levelEpoch; }

    @Override public void ror$levelChanged() {
        ror$levelEpoch++;
        ror$levelLoading = true;
        ror$arrivalTeleport = NO_TELEPORT;
        ror$arrived = false;
    }

    @Override public void ror$teleportSent(int id) {
        if (ror$levelLoading && ror$arrivalTeleport == NO_TELEPORT) ror$arrivalTeleport = id;
    }
}
