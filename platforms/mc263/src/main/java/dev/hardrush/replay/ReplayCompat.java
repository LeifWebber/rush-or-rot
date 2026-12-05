package dev.hardrush.replay;

import dev.hardrush.view.ObserverView;
import net.casual.arcade.replay.recorder.ReplayRecorder;
import net.casual.arcade.replay.recorder.player.ReplayPlayerRecorder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;

/**
 * HardRush's part in ServerReplay's footage. A player recorder films what its player's client is shown, but writes
 * more than that client receives: every new chunk of a Flashback replay opens with a snapshot of the surroundings that
 * the recorder builds itself (the player's rejoin, nearby entities' pairing data), and the replay viewer rebuilds the
 * scene from it whenever the timeline jumps. So every packet a player recorder writes is shown to its player here
 * first, exactly as {@code DisguiseConnectionMixin} shows the live ones (issue #153).
 *
 * <p>Loaded only from {@code ReplayRecorderMixin}, so only where {@link ReplayMixinPlugin} found a verified Arcade
 * Replay; nothing else in HardRush refers to this class.
 */
public final class ReplayCompat {
    private ReplayCompat() {}

    /**
     * The packet {@code recorder} writes in place of {@code packet}. A live packet has been rewritten on its way to the
     * client already and is rewritten again here, as is each packet of a bundle after the bundle itself (the recorder
     * records a bundle's packets one by one): the observer view is idempotent, so the footage keeps what the client got.
     */
    public static Packet<?> recorded(ReplayRecorder recorder, Packet<?> packet) {
        // An area recorder films for no one in particular: nothing to show it.
        if (!(recorder instanceof ReplayPlayerRecorder playerRecorder)) return packet;
        var owner = owner(playerRecorder);
        if (owner == null) return packet;
        // What the player's own client is shown. Anything shown only in the footage, never to a client, is a separate
        // step on this result.
        return ObserverView.rewrite(owner, packet);
    }

    /**
     * The online player {@code recorder} films, looked up in the player list rather than through the recorder, which
     * throws while the player is still logging in; never the recorder's rejoin stand-in, which shares its profile.
     * Null off the server thread: a recorder is handed packets there only from a connection sending them to this very
     * player (Arcade's hook in {@code ServerCommonPacketListenerImpl.send}), which has rewritten them already, and the
     * player list is not safe to read there.
     */
    private static ServerPlayer owner(ReplayPlayerRecorder recorder) {
        var server = recorder.getServer();
        if (!server.isSameThread()) return null;
        return server.getPlayerList().getPlayer(recorder.getRecordingPlayerUUID());
    }
}
