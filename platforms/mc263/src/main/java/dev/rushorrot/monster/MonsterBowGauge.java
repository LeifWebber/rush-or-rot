package dev.rushorrot.monster;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.server.level.ServerPlayer;

/**
 * The experience bar a skeleton's bow borrows for a reading of its own (docs/plan/骷髅专武.md §8): the overdraw's
 * milliseconds now, the quiver's arrows later. The bar normally shows the monster's worth; while borrowed, every
 * experience packet the owner receives shows the reading instead, whatever sent it (the worth's update, a skin
 * refresh, vanilla's own resend), and the real experience never changes. Showing the reading again only needs a packet
 * of the real values, which the rewrite turns into the reading; {@link #clear} sends one that is left as it is.
 */
public final class MonsterBowGauge {
    /** The level number and the bar's fill shown in place of the real ones. */
    private record Reading(int level, float progress) {}

    private static final Map<UUID, Reading> READINGS = new ConcurrentHashMap<>();
    private MonsterBowGauge() {}

    /** Server thread. Borrows the owner's bar for {@code level} and {@code progress} (0 to 1); sends only on a change. */
    static void show(ServerPlayer player, int level, float progress) {
        var reading = new Reading(Math.max(0, level), Math.clamp(progress, 0F, 1F));
        if (reading.equals(READINGS.put(player.getUUID(), reading))) return;
        resend(player);
    }

    /** Server thread. Gives the owner's bar back to the real experience, sending it once if it was borrowed. */
    static void clear(ServerPlayer player) {
        if (READINGS.remove(player.getUUID()) != null) resend(player);
    }

    static void clearAll() { READINGS.clear(); }

    /** The real values; while the bar is borrowed the rewrite turns them into the reading on the way out. */
    private static void resend(ServerPlayer player) {
        player.connection.send(new ClientboundSetExperiencePacket(player.experienceProgress, player.totalExperience, player.experienceLevel));
    }

    /** Any thread. The owner's experience packets show the reading while the bar is borrowed; never mutates the packet. */
    public static Packet<?> rewrite(ServerPlayer owner, Packet<?> packet) {
        var reading = READINGS.get(owner.getUUID());
        if (reading == null) return packet;
        if (packet instanceof ClientboundSetExperiencePacket experience)
            return new ClientboundSetExperiencePacket(reading.progress(), experience.getTotalExperience(), reading.level());
        if (packet instanceof ClientboundBundlePacket bundle) {
            List<Packet<? super ClientGamePacketListener>> rewritten = new ArrayList<>();
            boolean changed = false;
            for (Packet<? super ClientGamePacketListener> child : bundle.subPackets()) {
                Packet<?> replacement = rewrite(owner, child);
                changed |= replacement != child;
                @SuppressWarnings("unchecked") var game = (Packet<? super ClientGamePacketListener>) replacement;
                rewritten.add(game);
            }
            return changed ? new ClientboundBundlePacket(rewritten) : packet;
        }
        return packet;
    }
}
