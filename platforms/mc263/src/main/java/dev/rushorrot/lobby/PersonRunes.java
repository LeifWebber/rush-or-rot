package dev.rushorrot.lobby;

import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.world.LobbyWorld;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

/**
 * The enchanting runes of the person stands that hold a book (design 作者展位 3.3, 3.5): one tick's runes and sounds of
 * one stand, the same for every viewer near enough.
 * <ul>
 *     <li>nobody to answer: {@code rate} a tick on average, each rising from beside one of {@link #SWIRL_SOURCES}
 *     points circling the statue {@link #SWIRL_NEAR} to {@link #SWIRL_FAR} blocks out, into the book in its hand;</li>
 *     <li>its person close by: {@link #BRIDGE_RUNES} a tick from the book to their chest;</li>
 *     <li>greeting them: {@link #GREETING_RUNES} at once from all round the statue to their chest, and the
 *     enchanting table's sound.</li>
 * </ul>
 *
 * <p>{@code ParticleTypes.ENCHANT} is vanilla's {@code FlyTowardsPositionParticle}: sent with a count of 0, the
 * client multiplies the offsets by the speed (here 1) into the particle's motion {@code d}
 * ({@code ClientPacketListener.handleParticleEvent}); the particle starts at {@code pos + d} and moves in a straight
 * line to {@code pos} over its life, dipping {@link #RUNE_DIP} blocks lower towards the end (its {@code tick}), as
 * the enchanting table's runes, aimed two blocks over the table, settle on its book. So {@code pos} is
 * {@link #RUNE_DIP} over the end and the offsets are the start less {@code pos}.
 */
final class PersonRunes {
    /** Runes a tick on average running to the person close by. */
    static final float BRIDGE_RUNES = 1.5f;
    /** The runes of a greeting, all in its first tick. */
    static final int GREETING_RUNES = 25;
    /** The swirl: points circling the statue that runes rise from, once round in this many ticks, this far out. */
    static final int SWIRL_SOURCES = 3, SWIRL_PERIOD = 100;
    static final double SWIRL_NEAR = 1.5, SWIRL_FAR = 2.5;
    /**
     * An enchanting rune ({@code FlyTowardsPositionParticle}) dips this far below the point it is aimed at by the end
     * of its flight, so it is aimed this far above where it should end.
     */
    private static final double RUNE_DIP = 1.2;
    /** Where a statue's main hand holds its book, from its feet: to its right, forward and up. */
    private static final double HAND_RIGHT = .35, HAND_FORWARD = .2, HAND_UP = .65;

    private final RandomSource random = RandomSource.create();

    /**
     * One tick of runes of the stand on {@code point}, whose runes swirl at {@code rate} and start their turn at
     * {@code phase}: to {@code chest}, greeting first when {@code greeting}, while its person is close by (null when not).
     */
    List<Packet<? super ClientGamePacketListener>> tick(int tick, Point point, double phase, float rate, Vec3 chest, boolean greeting) {
        List<Packet<? super ClientGamePacketListener>> packets = new ArrayList<>();
        var feet = LobbyWorld.position(point);
        var hand = hand(point);
        if (chest != null) {
            if (greeting) {
                packets.add(new ClientboundSoundPacket(Holder.direct(SoundEvents.ENCHANTMENT_TABLE_USE), SoundSource.BLOCKS,
                        feet.x, feet.y + 1, feet.z, 1f, 1f, random.nextLong()));
                for (int i = 0; i < GREETING_RUNES; i++) {
                    double angle = random.nextDouble() * Math.PI * 2;
                    packets.add(rune(round(feet, angle, SWIRL_NEAR + random.nextDouble() * (SWIRL_FAR - SWIRL_NEAR)), chest));
                }
            }
            for (int i = count(BRIDGE_RUNES); i > 0; i--) packets.add(rune(hand.add(jitter(), jitter(), jitter()), chest));
        } else {
            double turn = phase + Math.PI * 2 * (tick % SWIRL_PERIOD) / SWIRL_PERIOD;
            for (int i = count(rate); i > 0; i--) {
                double angle = turn + Math.PI * 2 * random.nextInt(SWIRL_SOURCES) / SWIRL_SOURCES + (random.nextDouble() - .5) * .5;
                packets.add(rune(round(feet, angle, SWIRL_NEAR + random.nextDouble() * (SWIRL_FAR - SWIRL_NEAR)), hand));
            }
        }
        return packets;
    }

    /** {@code rate} on average: its whole part, and one more as often as its fraction. */
    private int count(float rate) { return (int) rate + (random.nextFloat() < rate - (int) rate ? 1 : 0); }

    private double jitter() { return (random.nextDouble() - .5) * .3; }

    /** A spot {@code reach} blocks out from {@code feet} at {@code angle}, somewhere between knee and head height. */
    private Vec3 round(Vec3 feet, double angle, double reach) {
        return feet.add(Math.cos(angle) * reach, .4 + random.nextDouble() * 1.6, Math.sin(angle) * reach);
    }

    /** Where the statue's main hand holds its book, from its stand's facing. */
    private static Vec3 hand(Point point) {
        var feet = LobbyWorld.position(point);
        double yaw = Math.toRadians(point.yaw());
        // Facing yaw, forward is (-sin, cos) and the right hand is (-cos, -sin).
        return feet.add(-Math.cos(yaw) * HAND_RIGHT - Math.sin(yaw) * HAND_FORWARD, HAND_UP, -Math.sin(yaw) * HAND_RIGHT + Math.cos(yaw) * HAND_FORWARD);
    }

    private static ClientboundLevelParticlesPacket rune(Vec3 start, Vec3 end) {
        var aim = end.add(0, RUNE_DIP, 0);
        return new ClientboundLevelParticlesPacket(ParticleTypes.ENCHANT, false, false, aim.x, aim.y, aim.z,
                (float) (start.x - aim.x), (float) (start.y - aim.y), (float) (start.z - aim.z), 1, 0);
    }
}
