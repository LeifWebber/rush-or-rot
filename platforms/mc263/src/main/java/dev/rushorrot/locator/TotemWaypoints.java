package dev.rushorrot.locator;

import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.TotemPlace;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointStyleAssets;
import net.minecraft.world.waypoints.WaypointTransmitter;

/**
 * Revival totems on the vanilla locator bar (issues #110 §4 and #115), drawn in the one shape a vanilla player never
 * uses, the bowtie, at any distance: a gold bowtie is a totem lying on the ground; a bowtie of any other colour is a
 * human carrying totems, in that player's round colour. Gold is the floor totems' alone ({@link MarkerColors}).
 * Neither is ever in the camp, whose bowties are each player's own way to its errand ({@link ErrandWaypoints}).
 *
 * <p><b>Floor totems.</b> Every registered loose totem is a positional waypoint, keyed by its drop token, sent to whoever
 * may take it: an online active human of the round or a monster out hunting, never the human life that released it,
 * and only in the totem's dimension ({@link #visible}). It is sent at its {@link Projection} near point for that
 * receiver, never its registered place, so the client draws the bowtie however far it is; its place is public anyway,
 * so the point keeps its height and the bar its up and down arrows. Nothing is sent on events: every tick the set each
 * connection should hold is computed from the committed round and compared with what that connection was sent, and
 * only the difference goes out, plus a new point for a totem whose old one no longer serves the receiver where it now
 * stands. A pickup, a return to the witch, a move by the void, the round's end, a change of dimension or of role all
 * show up as that difference. The vanilla client never clears its waypoints on its own, not on a respawn nor on a
 * change of dimension, so removing what no longer belongs is ours. A new connection starts empty.
 *
 * <p><b>Players.</b> Each player's own marker, dot or holder's bowtie, is {@link PlayerMarkers}'s, kept every tick here
 * too. Display only: no rule reads either marker.
 */
public final class TotemWaypoints {
    /** What the markers read from the round runtime. */
    public interface Access {
        /** The committed round. */
        Optional<RoundSnapshot> committed();
        /** {@code RevivalTotems.humanCharges}: the totems an active human of the round carries now; 0 for anyone else. */
        int humanCharges(ServerPlayer player);
    }

    /** A floor totem as one connection holds it: where it lies, and the point that connection was sent for it. */
    private record Sent(TotemPlace place, BlockPos point) {}

    private static final Map<MinecraftServer, TotemWaypoints> INSTANCES = new IdentityHashMap<>();
    private final Access access;
    /** Per connection, the floor totems it was sent: what its client holds. */
    private final Map<ServerGamePacketListenerImpl, Map<UUID, Sent>> sent = new IdentityHashMap<>();
    private final PlayerMarkers players = new PlayerMarkers();

    private TotemWaypoints(Access access) { this.access = Objects.requireNonNull(access); }

    public static void configure(MinecraftServer server, Access access) { INSTANCES.put(server, new TotemWaypoints(access)); }
    public static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    /** Every tick and every phase, so a round's end, a return to the lobby or a camp body sheds the markers at once. */
    public static void tick(MinecraftServer server) {
        var waypoints = INSTANCES.get(server);
        if (waypoints == null) return;
        var players = List.copyOf(server.getPlayerList().getPlayers());
        var round = waypoints.access.committed().orElse(null);
        waypoints.floor(players, round);
        waypoints.players.tick(players, round, waypoints.access::humanCharges);
    }

    /**
     * {@code LivingEntity.makeWaypointConnectionWith}'s connection from {@code source} to {@code receiver}, with the
     * round's marker for a player ({@link PlayerMarkers#connection}); {@code vanilla} itself outside a configured server.
     */
    public static WaypointTransmitter.Connection connection(LivingEntity source, ServerPlayer receiver,
            WaypointTransmitter.Connection vanilla) {
        var waypoints = INSTANCES.get(receiver.level().getServer());
        return waypoints == null ? vanilla : waypoints.players.connection(source, receiver, vanilla);
    }

    // ---- Floor totems ----

    /**
     * The floor totems each player should see now, by player id, then by drop token: {@code round}'s registered loose
     * totems lying in the dimension the player stands in ({@code dimensions}, by player id, in
     * {@link TotemPlace#dimension}'s form; a player without one is not on the server or has the locator bar off),
     * for an online active human or a monster out hunting other than the human life that released the totem, while the
     * round is live ({@link PlayerMarkers#live}: a recovery keeps the registry, but nobody plays and the players' colours
     * are vanilla's again). A player who should see none is absent.
     */
    public static Map<UUID, Map<UUID, TotemPlace>> visible(RoundSnapshot round, Map<UUID, String> dimensions) {
        var visible = new HashMap<UUID, Map<UUID, TotemPlace>>();
        if (!PlayerMarkers.live(round) || round.looseTotems().isEmpty()) return visible;
        for (var p : round.participants().values()) {
            if (!p.online() || p.role() != ParticipantRole.HUMAN_ACTIVE && p.role() != ParticipantRole.MONSTER_DEPLOYED) continue;
            var dimension = dimensions.get(p.id());
            if (dimension == null) continue;
            for (var entry : round.looseTotems().entrySet()) {
                var totem = entry.getValue();
                if (totem.ownedBy(p) || !totem.place().dimension().equals(dimension)) continue;
                visible.computeIfAbsent(p.id(), id -> new HashMap<>()).put(entry.getKey(), totem.place());
            }
        }
        return visible;
    }

    /** A floor totem's icon: a gold bowtie. */
    static Waypoint.Icon floorIcon() {
        var icon = new Waypoint.Icon();
        icon.style = WaypointStyleAssets.BOWTIE;
        icon.color = Optional.of(MarkerColors.GOLD);
        return icon;
    }

    private void floor(List<ServerPlayer> players, RoundSnapshot round) {
        var dimensions = new HashMap<UUID, String>();
        for (var player : players) {
            // As vanilla's own waypoints: none while the receiver's level has the locator bar off.
            if (player.level().getGameRules().get(GameRules.LOCATOR_BAR)) {
                dimensions.put(player.getUUID(), player.level().dimension().identifier().toString());
            }
        }
        var wanted = visible(round, dimensions);
        sent.keySet().removeIf(connection -> players.stream().noneMatch(player -> player.connection == connection));
        for (var player : players) {
            var want = wanted.getOrDefault(player.getUUID(), Map.of());
            var held = sent.computeIfAbsent(player.connection, connection -> new HashMap<>());
            for (var it = held.keySet().iterator(); it.hasNext(); ) {
                var token = it.next();
                if (want.containsKey(token)) continue;
                player.connection.send(ClientboundTrackedWaypointPacket.removeWaypoint(token));
                it.remove();
            }
            var eyes = player.getEyePosition();
            var feet = player.position();
            for (var entry : want.entrySet()) {
                var token = entry.getKey();
                var place = entry.getValue();
                var reference = Vec3.atCenterOf(new BlockPos(place.x(), place.y(), place.z()));
                var was = held.get(token);
                if (was == null || !was.place().equals(place)) {
                    // A track replaces whatever the client holds under this id, so a moved totem is tracked again.
                    var point = Projection.target(eyes, feet, reference, true);
                    player.connection.send(ClientboundTrackedWaypointPacket.addWaypointPosition(token, floorIcon(), point));
                    held.put(token, new Sent(place, point));
                } else {
                    Projection.resend(eyes, feet, reference, true, was.point()).ifPresent(point -> {
                        player.connection.send(ClientboundTrackedWaypointPacket.updateWaypointPosition(token, floorIcon(), point));
                        held.put(token, new Sent(place, point));
                    });
                }
            }
        }
    }
}
