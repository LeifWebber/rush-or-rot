package dev.rushorrot.locator;

import dev.rushorrot.core.round.EndPortalPlace;
import dev.rushorrot.core.round.EndPortalReveal;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.player.PlayerProfiles;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointStyleAssets;

/**
 * Revealed End portals on the locator bar (docs/plan/末地传送门公布.md 3): one End-purple bowtie per receiver, pointing at
 * the nearest portal shown, sent at its {@link Projection} near point so the client draws the bowtie at any distance.
 *
 * <p>A receiver is an online active human of the live round standing in the round's overworld, its level's locator
 * bar on, and not an administrative spectator. The portals shown are {@link EndPortalReveal#visible} on the live round,
 * and only while an online active human's body stands in the round's End right now, so an End emptied takes every
 * marker away at once instead of on the next commit. Each tick the marker each connection should hold is computed and
 * compared with what it holds; only a change goes out. A new connection starts empty; the vanilla client never clears a
 * waypoint itself, not on a change of dimension either, so leaving the overworld, the round's end or a change of role
 * removes it here.
 *
 * <p>A receiver whose bar gains the marker is told so on the action bar; one whose marker moves to a portal that has
 * just come to show (a first reveal or a reshow) is told a nearer one appeared. Walking to where another portal is
 * nearer moves the marker silently, and only once that portal is {@link #SWITCH_MARGIN} blocks nearer than the one
 * shown. A receiver whose marker comes to point at a portal just revealed for the first time ({@link #committed}) also
 * hears vanilla's portal-opening sound from it, once; a receiver whose marker stays on another portal does not.
 */
public final class EndPortalWaypoints {
    /** Every receiver's End portal marker goes by this id: a receiver holds at most one. */
    static final UUID ID = UUID.nameUUIDFromBytes("ror:end-portal".getBytes(StandardCharsets.UTF_8));
    /** How much nearer another portal shown must be before the marker leaves the one it shows. */
    static final double SWITCH_MARGIN = 16;
    public static final String SHOWN = Notices.END_PORTAL + "位置已出现在你的定位栏";
    public static final String NEARER = "定位栏上出现了更近的" + Notices.END_PORTAL;

    /** What the markers read from the round runtime. */
    public interface Access {
        /** The live round ({@code RoundSession.view()}), whose challenge time is current. */
        Optional<RoundSnapshot> view();
        /** Whether {@code level} is the live round's overworld. */
        boolean overworld(ServerLevel level);
        /** Whether {@code level} is the live round's End. */
        boolean end(ServerLevel level);
    }

    /** What one connection was sent: the portal it stands for, and the point it was sent at. */
    private record Sent(ServerGamePacketListenerImpl connection, EndPortalPlace place, BlockPos point) {}

    private static final Map<MinecraftServer, EndPortalWaypoints> INSTANCES = new IdentityHashMap<>();
    private final Access access;
    private final Map<UUID, Sent> sent = new HashMap<>();
    /** The portals shown on the last tick, so a portal that has just come to show can be told apart. */
    private Set<EndPortalPlace> shown = Set.of();
    /** Portals revealed for the first time by commits since the last tick. */
    private final Set<EndPortalPlace> firstRevealed = new HashSet<>();

    private EndPortalWaypoints(Access access) { this.access = Objects.requireNonNull(access); }

    public static void configure(MinecraftServer server, Access access) { INSTANCES.put(server, new EndPortalWaypoints(access)); }
    public static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    /** The marker's id, as a test reads it from the packets. */
    public static UUID id() { return ID; }

    /** Every tick and every phase, so a round's end, a change of dimension or of role takes the marker away at once. */
    public static void tick(MinecraftServer server) {
        var waypoints = INSTANCES.get(server);
        if (waypoints != null) waypoints.update(server);
    }

    /**
     * After every commit: remembers the portals it revealed for the first time ({@link EndPortalReveal#newlyRevealed}),
     * so the next tick plays vanilla's portal-opening sound ({@link LevelEvent#SOUND_END_PORTAL_SPAWN}, as the last eye
     * of ender placed in a frame plays it) to each receiver whose marker then comes to point at one of them, heard from
     * its direction. Sent to them one by one: {@code ServerLevel.globalLevelEvent} would play it to the whole server. A
     * reshow plays nothing.
     */
    public static void committed(MinecraftServer server, RoundSnapshot before, RoundSnapshot after) {
        var waypoints = INSTANCES.get(server);
        if (waypoints != null) waypoints.firstRevealed.addAll(EndPortalReveal.newlyRevealed(before, after));
    }

    private void update(MinecraftServer server) {
        var round = access.view().orElse(null);
        var players = List.copyOf(server.getPlayerList().getPlayers());
        sent.keySet().removeIf(id -> players.stream().noneMatch(player -> player.getUUID().equals(id)));
        var showing = round == null ? List.<EndPortalPlace>of() : showing(server, round);
        var fresh = new HashSet<>(showing);
        fresh.removeAll(shown);
        shown = Set.copyOf(showing);
        var receivers = round == null || showing.isEmpty() ? Set.<ServerPlayer>of() : Set.copyOf(receivers(server, round));
        for (var player : players) {
            if (!receivers.contains(player)) { hide(player); continue; }
            var was = sent.get(player.getUUID());
            if (was != null && was.connection != player.connection) { sent.remove(player.getUUID()); was = null; }
            var place = nearest(player.position(), showing, was == null ? null : was.place);
            show(player, was, place);
            if (was == null) Notices.hint(player, SHOWN);
            else if (!was.place.equals(place) && fresh.contains(place)) Notices.hint(player, NEARER);
            if ((was == null || !was.place.equals(place)) && firstRevealed.contains(place)) {
                player.connection.send(new ClientboundLevelEventPacket(LevelEvent.SOUND_END_PORTAL_SPAWN,
                        new BlockPos(place.x(), place.y(), place.z()), 0, true));
            }
        }
        // A first reveal sounds on the tick it first shows, or never: a portal hidden then is only reshown later.
        firstRevealed.clear();
    }

    /**
     * The portals to show for {@code round}: {@link EndPortalReveal#visible}, while the round is live and an online active
     * human's body stands in its End now; none otherwise.
     */
    private List<EndPortalPlace> showing(MinecraftServer server, RoundSnapshot round) {
        if (round.result() != null || round.phase() != RoundPhase.RUNNING && round.phase() != RoundPhase.RESCUE) return List.of();
        var visible = EndPortalReveal.visible(round);
        if (visible.isEmpty()) return visible;
        for (var player : server.getPlayerList().getPlayers()) {
            var p = round.participants().get(player.getUUID());
            if (EndPortalReveal.validHuman(p) && access.end(player.level())
                    && !PlayerProfiles.isAdministrativeSpectator(player)) return visible;
        }
        return List.of();
    }

    /** Who of {@code round} sees the portals shown: see the class comment. */
    private List<ServerPlayer> receivers(MinecraftServer server, RoundSnapshot round) {
        return server.getPlayerList().getPlayers().stream().filter(player -> {
            var p = round.participants().get(player.getUUID());
            return p != null && p.online() && p.role() == ParticipantRole.HUMAN_ACTIVE && access.overworld(player.level())
                    && player.level().getGameRules().get(GameRules.LOCATOR_BAR)
                    && !PlayerProfiles.isAdministrativeSpectator(player);
        }).toList();
    }

    /**
     * The portal of {@code showing} (never empty) to mark for a receiver at {@code feet}: the nearest by its centre, but
     * {@code current} while it is still shown and no other is {@link #SWITCH_MARGIN} blocks nearer.
     */
    static EndPortalPlace nearest(Vec3 feet, List<EndPortalPlace> showing, EndPortalPlace current) {
        EndPortalPlace best = null;
        double bestDistance = Double.MAX_VALUE;
        for (var place : showing) {
            double distance = feet.distanceTo(centre(place));
            if (distance < bestDistance) { best = place; bestDistance = distance; }
        }
        if (current != null && showing.contains(current) && feet.distanceTo(centre(current)) - bestDistance <= SWITCH_MARGIN) return current;
        return best;
    }

    private static Vec3 centre(EndPortalPlace place) { return Vec3.atCenterOf(new BlockPos(place.x(), place.y(), place.z())); }

    private void show(ServerPlayer player, Sent was, EndPortalPlace place) {
        var eyes = player.getEyePosition();
        var feet = player.position();
        var reference = centre(place);
        if (was == null || !was.place.equals(place)) {
            // A track replaces whatever the client holds under this id.
            var point = Projection.target(eyes, feet, reference, true);
            player.connection.send(ClientboundTrackedWaypointPacket.addWaypointPosition(ID, icon(), point));
            sent.put(player.getUUID(), new Sent(player.connection, place, point));
        } else {
            Projection.resend(eyes, feet, reference, true, was.point).ifPresent(point -> {
                player.connection.send(ClientboundTrackedWaypointPacket.updateWaypointPosition(ID, icon(), point));
                sent.put(player.getUUID(), new Sent(player.connection, place, point));
            });
        }
    }

    private void hide(ServerPlayer player) {
        var was = sent.remove(player.getUUID());
        if (was != null && was.connection == player.connection) player.connection.send(ClientboundTrackedWaypointPacket.removeWaypoint(ID));
    }

    private static Waypoint.Icon icon() {
        var icon = new Waypoint.Icon();
        icon.style = WaypointStyleAssets.BOWTIE;
        icon.color = Optional.of(MarkerColors.END_PURPLE);
        return icon;
    }
}
