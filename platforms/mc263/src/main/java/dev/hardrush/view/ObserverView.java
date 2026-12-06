package dev.hardrush.view;

import dev.hardrush.disguise.MonsterDisguise;
import dev.hardrush.lobby.CampHonourDisplay;
import dev.hardrush.monster.MonsterBowDisplay;
import java.util.List;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ServerPlayer;

/**
 * What one player's client is shown of the shared world, packet by packet: monster disguises, the owner's own bow
 * presentation and the camp's honours. Every packet a game connection sends passes here
 * ({@code DisguiseConnectionMixin}), and so does every packet recorded into that player's server-side replay
 * ({@code dev.hardrush.replay.ReplayCompat}), so footage shows what the player saw, also where the recorder builds
 * packets of its own (snapshots) that never reach the connection.
 *
 * <p>A function of the observer and the packet alone: it never mutates the packet, never sends anything and keeps no
 * record of what it returned, so a caller may apply it to a packet that has passed here already and get an equivalent
 * packet back (a live packet is rewritten when sent and again when the replay records it). Bookkeeping about what a
 * client has actually received belongs on the sending path, not here.
 */
public final class ObserverView {
    private ObserverView() {}

    /** Any thread, as packets are sent from any thread; off the server thread each step relies only on what it publishes. */
    public static Packet<?> rewrite(ServerPlayer observer, Packet<?> packet) {
        // Observer appearance first, then the owner's private bow presentation, then the camp's honours (which leave a
        // disguised body's packets alone: a disguise is never outlined).
        var disguised = MonsterBowDisplay.rewrite(observer, MonsterDisguise.rewrite(observer, packet));
        return CampHonourDisplay.rewrite(observer, disguised);
    }

    /**
     * What {@code observer}'s client is shown beyond any packet of the shared world, as packets that tell a client
     * that has only the server's own state the same: the camp's packet-only honour teams. A server-side replay's
     * snapshot rebuilds a client from the server's state alone, each packet passed through {@link #rewrite}, and adds
     * these after it. Server thread; it only reads, and sends nothing.
     */
    public static List<Packet<?>> restatement(ServerPlayer observer) {
        return CampHonourDisplay.restatement(observer);
    }
}
