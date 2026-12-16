package dev.rushorrot.locator;

import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.StructurePlace;
import dev.rushorrot.fortress.FortressSite;
import dev.rushorrot.player.PlayerProfiles;
import java.nio.charset.StandardCharsets;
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
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointStyleAssets;

/**
 * The nether fortresses on the locator bar (docs/plan/命运图腾与下界要塞.md §3 定位栏与动作栏): at most one
 * {@linkplain MarkerColors#FORTRESS_RED deep red} bowtie per receiver, always under the same id, sent at its
 * {@link Projection} near point so the client draws the bowtie at any distance.
 *
 * <p>A receiver is an online active human of the live round standing in the round's nether, its level's locator bar on,
 * neither a spectator nor an administrative one. Where a receiver's marker points is the {@link Aim}'s decision, by
 * default {@link #REVEALED}: the nearest fortress revealed this round, none while none is. Each tick the marker each
 * connection should hold is computed and compared with what it holds; only a change goes out, and a change of fortress
 * goes out at once. A new connection starts empty; the vanilla client never clears a waypoint itself, not on a change of
 * dimension either, so leaving the nether, the round's end or a change of role removes it here. Everything comes from
 * the round and the bodies, so a restart rebuilds every marker.
 */
public final class FortressWaypoints {
    /** Every receiver's fortress marker goes by this id: a receiver holds at most one. */
    static final UUID ID = UUID.nameUUIDFromBytes("ror:nether-fortress".getBytes(StandardCharsets.UTF_8));
    /** How much nearer another revealed fortress must be before {@link #REVEALED} leaves the one shown. */
    static final double SWITCH_MARGIN = 16;

    /** What the markers read from the round runtime. */
    public interface Access {
        /** The live round ({@code RoundSession.view()}), whose challenge time is current. */
        Optional<RoundSnapshot> view();
        /** Whether {@code level} is the live round's nether. */
        boolean nether(ServerLevel level);
    }

    /**
     * Where one receiver's fortress marker points: the replaceable decision ({@link #aim(MinecraftServer, Aim)}). Asked
     * every tick for every receiver, so it must be cheap. Whatever it returns is shown: a fortress other than
     * {@code shown} is sent at once, and empty takes the marker away. Any hysteresis is the aim's own, as
     * {@link #REVEALED}'s is.
     */
    @FunctionalInterface
    public interface Aim {
        /**
         * @param player a receiver: an online active human of {@code round}, in its nether, the locator bar on
         * @param round  the live round
         * @param shown  the fortress the receiver's marker points at now, if any
         * @return the fortress to point at, or empty for no marker
         */
        Optional<FortressSite> aim(ServerPlayer player, RoundSnapshot round, Optional<FortressSite> shown);
    }

    /**
     * The public aim: the revealed fortress nearest the receiver's feet by its anchor, kept while still revealed and no
     * other is {@link #SWITCH_MARGIN} blocks nearer; none while none is revealed.
     */
    public static final Aim REVEALED = (player, round, shown) -> nearestRevealed(player.position(), round, shown);

    /** What one connection was sent: the fortress it stands for, and the point it was sent at. */
    private record Sent(ServerGamePacketListenerImpl connection, FortressSite site, BlockPos point) {}

    private static final Map<MinecraftServer, FortressWaypoints> INSTANCES = new IdentityHashMap<>();
    private final Access access;
    private Aim aim = REVEALED;
    private final Map<UUID, Sent> sent = new HashMap<>();

    private FortressWaypoints(Access access) { this.access = Objects.requireNonNull(access); }

    public static void configure(MinecraftServer server, Access access) { INSTANCES.put(server, new FortressWaypoints(access)); }
    public static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    /** Replaces where markers point on {@code server}, configured already; null restores {@link #REVEALED}. */
    public static void aim(MinecraftServer server, Aim aim) {
        var waypoints = INSTANCES.get(server);
        if (waypoints != null) waypoints.aim = aim == null ? REVEALED : aim;
    }

    /** The marker's id, as a test reads it from the packets. */
    public static UUID id() { return ID; }

    /** Every tick and every phase, so a round's end, a change of dimension or of role takes the marker away at once. */
    public static void tick(MinecraftServer server) {
        var waypoints = INSTANCES.get(server);
        if (waypoints != null) waypoints.update(server);
    }

    private void update(MinecraftServer server) {
        var round = access.view().filter(FortressWaypoints::live).orElse(null);
        var players = List.copyOf(server.getPlayerList().getPlayers());
        sent.keySet().removeIf(id -> players.stream().noneMatch(player -> player.getUUID().equals(id)));
        for (var player : players) {
            if (round == null || !receives(player, round)) { hide(player); continue; }
            var was = sent.get(player.getUUID());
            if (was != null && was.connection != player.connection) { sent.remove(player.getUUID()); was = null; }
            var site = aim.aim(player, round, Optional.ofNullable(was).map(Sent::site)).orElse(null);
            if (site == null) hide(player);
            else show(player, was, site);
        }
    }

    private static boolean live(RoundSnapshot round) {
        return round.result() == null && (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE);
    }

    /** Whether {@code player} sees a fortress marker in {@code round}: see the class comment. */
    private boolean receives(ServerPlayer player, RoundSnapshot round) {
        var p = round.participants().get(player.getUUID());
        return p != null && p.online() && p.role() == ParticipantRole.HUMAN_ACTIVE && access.nether(player.level())
                && player.level().getGameRules().get(GameRules.LOCATOR_BAR)
                && !player.isSpectator() && !PlayerProfiles.isAdministrativeSpectator(player);
    }

    /**
     * {@link #REVEALED} for a receiver at {@code feet}: the revealed fortress of {@code round} nearest by its anchor, but
     * {@code shown} while it is still revealed and no other is {@link #SWITCH_MARGIN} blocks nearer.
     */
    public static Optional<FortressSite> nearestRevealed(Vec3 feet, RoundSnapshot round, Optional<FortressSite> shown) {
        FortressSite best = null;
        double bestDistance = Double.MAX_VALUE;
        boolean shownRevealed = false;
        for (var entry : round.commons().netherFortresses().fortresses().entrySet()) {
            var fortress = entry.getValue();
            if (!fortress.revealed()) continue;
            var site = new FortressSite(entry.getKey(), fortress.anchor());
            double distance = feet.distanceTo(centre(site.anchor()));
            if (distance < bestDistance) { best = site; bestDistance = distance; }
            if (shown.isPresent() && shown.get().equals(site)) shownRevealed = true;
        }
        if (shownRevealed && feet.distanceTo(centre(shown.get().anchor())) - bestDistance <= SWITCH_MARGIN) return shown;
        return Optional.ofNullable(best);
    }

    private static Vec3 centre(StructurePlace place) { return Vec3.atCenterOf(new BlockPos(place.x(), place.y(), place.z())); }

    private void show(ServerPlayer player, Sent was, FortressSite site) {
        var eyes = player.getEyePosition();
        var feet = player.position();
        var reference = centre(site.anchor());
        if (was == null || !was.site.equals(site)) {
            // A track replaces whatever the client holds under this id.
            var point = Projection.target(eyes, feet, reference, true);
            player.connection.send(ClientboundTrackedWaypointPacket.addWaypointPosition(ID, icon(), point));
            sent.put(player.getUUID(), new Sent(player.connection, site, point));
        } else {
            Projection.resend(eyes, feet, reference, true, was.point).ifPresent(point -> {
                player.connection.send(ClientboundTrackedWaypointPacket.updateWaypointPosition(ID, icon(), point));
                sent.put(player.getUUID(), new Sent(player.connection, site, point));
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
        icon.color = Optional.of(MarkerColors.FORTRESS_RED);
        return icon;
    }
}
