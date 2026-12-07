package dev.hardrush.locator;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointStyleAssets;

/**
 * The camp errand on the locator bar (docs/plan/营地去处引导.md 4.1): one bowtie per receiver, in its errand's colour,
 * pointing at where it should head next. The camp has no floor totems and no human carrying any, so there a bowtie only
 * ever means this. Sent at its {@link Projection} near point, so the client draws the bowtie however far the place is.
 *
 * <p>The caller says each tick what a player should see ({@link #show}) or that it should see nothing ({@link #hide});
 * only a change goes out. A new connection starts empty, and the vanilla client never clears a waypoint on its own, not
 * on a change of dimension either, so leaving the camp has to {@link #hide} it.
 */
public final class ErrandWaypoints {
    /** Every receiver's errand marker goes by this id: a receiver holds at most one. */
    static final UUID ID = UUID.nameUUIDFromBytes("hardrush:camp-errand".getBytes(StandardCharsets.UTF_8));

    /** What one connection was sent: the colour and place it stands for, and the point it was sent at. */
    private record Sent(ServerGamePacketListenerImpl connection, int color, Vec3 reference, BlockPos point) {}

    private static final Map<MinecraftServer, Map<UUID, Sent>> SENT = new IdentityHashMap<>();

    private ErrandWaypoints() {}

    /** The marker's id, as a test reads it from the packets. */
    public static UUID id() { return ID; }

    /**
     * Points {@code player}'s bar at {@code reference} in {@code color}. False, with nothing shown, when its level has the
     * locator bar off, as vanilla shows no waypoint there either.
     */
    public static boolean show(ServerPlayer player, Vec3 reference, int color) {
        if (!player.level().getGameRules().get(GameRules.LOCATOR_BAR)) { hide(player); return false; }
        var sent = SENT.computeIfAbsent(player.level().getServer(), server -> new HashMap<>());
        var was = sent.get(player.getUUID());
        var eyes = player.getEyePosition();
        var feet = player.position();
        if (was == null || was.connection != player.connection || was.color != color || !was.reference.equals(reference)) {
            // A track replaces whatever the client holds under this id.
            var point = Projection.target(eyes, feet, reference, true);
            player.connection.send(ClientboundTrackedWaypointPacket.addWaypointPosition(ID, icon(color), point));
            sent.put(player.getUUID(), new Sent(player.connection, color, reference, point));
        } else {
            Projection.resend(eyes, feet, reference, true, was.point).ifPresent(point -> {
                player.connection.send(ClientboundTrackedWaypointPacket.updateWaypointPosition(ID, icon(color), point));
                sent.put(player.getUUID(), new Sent(player.connection, color, reference, point));
            });
        }
        return true;
    }

    /** Takes {@code player}'s marker off its bar, if its connection holds one. */
    public static void hide(ServerPlayer player) {
        var sent = SENT.get(player.level().getServer());
        var was = sent == null ? null : sent.remove(player.getUUID());
        if (was != null && was.connection == player.connection) player.connection.send(ClientboundTrackedWaypointPacket.removeWaypoint(ID));
    }

    /** Forgets whoever left: a returning player's connection is new and holds nothing. */
    public static void retain(MinecraftServer server, Collection<UUID> online) {
        var sent = SENT.get(server);
        if (sent != null) sent.keySet().retainAll(online);
    }

    public static void close(MinecraftServer server) { SENT.remove(server); }

    private static Waypoint.Icon icon(int color) {
        var icon = new Waypoint.Icon();
        icon.style = WaypointStyleAssets.BOWTIE;
        icon.color = Optional.of(color);
        return icon;
    }
}
