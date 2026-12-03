package dev.hardrush.player;

import dev.hardrush.player.mixin.PlayerRespawnConnectionAccessor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/** A death respawn the server performs itself, finished the way vanilla's respawn request finishes it. */
public final class NativeRespawn {
    private NativeRespawn() {}

    /**
     * Replaces {@code player} through {@code PlayerList.respawn} as an ordinary death respawn, then performs the steps
     * vanilla's packet handler owns after that call returns ({@code ServerGamePacketListenerImpl.handleClientCommand}):
     * the connection follows the new entity, forgets the old one's position and restarts its client-load timer. Without
     * them the connection keeps driving the removed entity. Vanilla's checks before the call (the player is dead) and its
     * game-mode change after it (hardcore spectators) stay with the caller.
     */
    public static ServerPlayer respawn(ServerPlayer player) {
        var replacement = player.level().getServer().getPlayerList().respawn(player, false, Entity.RemovalReason.KILLED);
        replacement.connection.player = replacement;
        replacement.connection.resetPosition();
        ((PlayerRespawnConnectionAccessor) replacement.connection).hardrush$restartClientLoadTimerAfterRespawn();
        return replacement;
    }
}
