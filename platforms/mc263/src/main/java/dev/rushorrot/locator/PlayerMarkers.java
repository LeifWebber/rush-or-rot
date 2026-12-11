package dev.rushorrot.locator;

import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.ToIntFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointStyleAssets;
import net.minecraft.world.waypoints.WaypointTransmitter;

/**
 * The marker each player transmits to others' locator bars during a live round (issue #115): a dot in its round colour
 * ({@link MarkerColors}), or, while it carries revival totems, a bowtie in that same colour at any distance. Outside a
 * live round a player's marker is vanilla's, untouched.
 *
 * <p>Whether a receiver gets a player's marker at all, and how precisely, stays vanilla's and {@link PlayerLocator}'s:
 * {@code LivingEntity.makeWaypointConnectionWith} decides as ever (sneaking, invisibility, a head or pumpkin, ranges,
 * spectators, a monster hidden from humans), and only the connection it returns is swapped
 * ({@link #connection}) for one that sends the round's icon. A holder's connection is a {@link Projected} one: the
 * reference vanilla's tier would send (block, chunk or direction), sent at its {@link Projection} near point so the
 * client draws the bowtie. The player's own icon ({@code locator_bar_icon}, saved with the player) is never written.
 *
 * <p>Every tick the marker each online player should transmit is compared with the one its connections were built
 * with; on a change (the round starts or ends, a first totem picked up, the last one spent or dropped) the player's
 * connections are made again, which replaces what each receiver holds under the player's id: one marker per player,
 * never a dot beside a bowtie. Display only: no rule reads it.
 */
final class PlayerMarkers {
    /** What a player transmits during a live round. */
    record Marker(int color, boolean holder) {
        Waypoint.Icon icon() {
            var icon = new Waypoint.Icon();
            icon.style = holder ? WaypointStyleAssets.BOWTIE : WaypointStyleAssets.DEFAULT;
            icon.color = Optional.of(color);
            return icon;
        }
    }

    /** Online players' markers, as their connections were last built; absent outside a live round. */
    private final Map<UUID, Marker> markers = new HashMap<>();

    /** A round whose markers are the round's: from the start of the race to its end, paused or not. */
    static boolean live(RoundSnapshot round) {
        return round != null && (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE);
    }

    /** The marker {@code player} should transmit now, or null for vanilla's. */
    static Marker marker(RoundSnapshot round, UUID player, int charges) {
        return live(round) ? new Marker(MarkerColors.of(round, player), charges > 0) : null;
    }

    void tick(List<ServerPlayer> players, RoundSnapshot round, ToIntFunction<ServerPlayer> charges) {
        var online = new HashSet<UUID>();
        for (var player : players) {
            var id = player.getUUID();
            online.add(id);
            var want = marker(round, id, charges.applyAsInt(player));
            boolean stale = clearBowtie(player);
            if (!stale && Objects.equals(want, markers.get(id))) continue;
            if (want == null) markers.remove(id); else markers.put(id, want);
            remake(player);
        }
        // Whoever comes back is built afresh: vanilla's marker until the next tick here.
        markers.keySet().retainAll(online);
    }

    /**
     * The bowtie means revival totems, so no player's own icon is one: a bowtie #110 wrote there (saved with the player,
     * copied on respawn and through profile swaps) or a command set goes back to vanilla's default. Whether it did.
     */
    private static boolean clearBowtie(ServerPlayer player) {
        var icon = player.waypointIcon();
        if (!icon.style.equals(WaypointStyleAssets.BOWTIE)) return false;
        icon.style = WaypointStyleAssets.DEFAULT;
        icon.color = Optional.empty();
        return true;
    }

    /**
     * Makes {@code player}'s connections again with its current marker. Only while it transmits at all: one sneaking or
     * hidden is tracked anew, through {@link #connection}, when it shows again.
     */
    private static void remake(ServerPlayer player) {
        var manager = player.level().getWaypointManager();
        if (manager.transmitters().contains(player)) manager.remakeConnections(player);
    }

    /** {@code vanilla}, the connection vanilla made from {@code source} to {@code receiver}, with the round's marker. */
    WaypointTransmitter.Connection connection(LivingEntity source, ServerPlayer receiver, WaypointTransmitter.Connection vanilla) {
        var marker = source instanceof ServerPlayer ? markers.get(source.getUUID()) : null;
        var tier = Tier.of(vanilla);
        if (marker == null || tier == null) return vanilla;
        var icon = marker.icon();
        if (marker.holder()) return new Projected(source, receiver, icon, tier);
        return switch (tier) {
            case BLOCK -> new WaypointTransmitter.EntityBlockConnection(source, icon, receiver);
            case CHUNK -> new WaypointTransmitter.EntityChunkConnection(source, icon, receiver);
            case AZIMUTH -> new WaypointTransmitter.EntityAzimuthConnection(source, icon, receiver);
        };
    }

    /** Vanilla's three precisions for a living source ({@code LivingEntity.makeWaypointConnectionWith}). */
    enum Tier {
        /** Within 332 blocks, the source's chunk in the receiver's view: its block. */
        BLOCK,
        /** Within 332 blocks, its chunk out of view: the chunk's centre, level with the receiver. */
        CHUNK,
        /** Beyond 332 blocks: only the direction. */
        AZIMUTH;

        static Tier of(WaypointTransmitter.Connection connection) {
            if (connection instanceof WaypointTransmitter.EntityBlockConnection) return BLOCK;
            if (connection instanceof WaypointTransmitter.EntityChunkConnection) return CHUNK;
            if (connection instanceof WaypointTransmitter.EntityAzimuthConnection) return AZIMUTH;
            return null;
        }
    }

    /**
     * A holder's bowtie as one receiver sees it: the point its {@link Tier}'s reference projects to ({@link Projection}).
     * It breaks exactly when vanilla's connection of that tier would ({@code WaypointTransmitter.Entity*Connection.isBroken}),
     * so the manager remakes it, through {@link #connection}, on vanilla's schedule and no other: the tier never changes
     * more often than vanilla's, and the new connection's track replaces the old point under the same id.
     */
    static final class Projected implements WaypointTransmitter.Connection {
        private final LivingEntity source;
        private final ServerPlayer receiver;
        private final Waypoint.Icon icon;
        private final Tier tier;
        /** Where the source was at the last update, as vanilla's block and chunk connections remember it. */
        private BlockPos lastBlock;
        private ChunkPos lastChunk;
        /** The point the receiver holds. */
        private BlockPos sent;

        Projected(LivingEntity source, ServerPlayer receiver, Waypoint.Icon icon, Tier tier) {
            this.source = source;
            this.receiver = receiver;
            this.icon = icon;
            this.tier = tier;
            this.lastBlock = source.blockPosition();
            this.lastChunk = source.chunkPosition();
        }

        Tier tier() { return tier; }

        /** What vanilla's connection of this tier tells the receiver, as a point; no more. */
        private Vec3 reference() {
            double eyes = receiver.getEyeY();
            return switch (tier) {
                // The client draws a far entity's block at its centre.
                case BLOCK -> Vec3.atCenterOf(lastBlock);
                // As the client draws a chunk: its middle block's centre, level with the camera.
                case CHUNK -> {
                    var middle = lastChunk.getMiddleBlockPosition(0);
                    yield new Vec3(middle.getX() + .5, eyes, middle.getZ() + .5);
                }
                // As vanilla's angle: from the source's position to the receiver's, level with the camera.
                case AZIMUTH -> new Vec3(source.getX(), eyes, source.getZ());
            };
        }

        /** Whether the reference is a place vanilla would send, which may go as it is when near; not a direction. */
        private boolean exact() { return tier != Tier.AZIMUTH; }

        @Override public void connect() {
            sent = Projection.target(receiver.getEyePosition(), receiver.position(), reference(), exact());
            receiver.connection.send(ClientboundTrackedWaypointPacket.addWaypointPosition(source.getUUID(), icon, sent));
        }

        @Override public void disconnect() {
            receiver.connection.send(ClientboundTrackedWaypointPacket.removeWaypoint(source.getUUID()));
        }

        /** Either end moved (vanilla calls it on any change of position): send a new point if the one held no longer serves. */
        @Override public void update() {
            lastBlock = source.blockPosition();
            lastChunk = source.chunkPosition();
            Projection.resend(receiver.getEyePosition(), receiver.position(), reference(), exact(), sent).ifPresent(point -> {
                sent = point;
                receiver.connection.send(ClientboundTrackedWaypointPacket.updateWaypointPosition(source.getUUID(), icon, point));
            });
        }

        @Override public boolean isBroken() {
            if (WaypointTransmitter.doesSourceIgnoreReceiver(source, receiver)) return true;
            return switch (tier) {
                case BLOCK -> lastBlock.distManhattan(source.blockPosition()) > 1;
                case CHUNK -> lastChunk.getChessboardDistance(source.chunkPosition()) > 1
                        || WaypointTransmitter.isChunkVisible(lastChunk, receiver);
                case AZIMUTH -> WaypointTransmitter.isChunkVisible(source.chunkPosition(), receiver)
                        || !WaypointTransmitter.isReallyFar(source, receiver);
            };
        }
    }
}
