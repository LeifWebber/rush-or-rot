package dev.hardrush.locator;

import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.RoundSnapshot;
import dev.hardrush.core.round.TotemPlace;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.Vec3i;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.ARGB;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.scores.TeamColor;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointStyleAsset;
import net.minecraft.world.waypoints.WaypointStyleAssets;
import net.minecraft.world.waypoints.WaypointTransmitter;

/**
 * Revival totems on the vanilla locator bar (issue #110 §4), drawn in the one shape a vanilla player never uses: the
 * bowtie. A gold bowtie is a totem lying on the ground; a bowtie of any other colour is a human carrying totems.
 *
 * <p><b>Floor totems.</b> Every registered loose totem is a positional waypoint, keyed by its drop token, sent straight
 * to whoever may take it: an online active human of the round or a monster out hunting, never the human life that
 * released it, and only in the totem's dimension ({@link #visible}). Nothing is sent on events: every tick the set each
 * connection should hold is computed from the committed round and compared with what that connection was sent, and
 * only the difference goes out. A pickup, a return to the witch, a move by the void, the round's end, a change of
 * dimension or of role all show up as that difference. The vanilla client never clears its waypoints on its own, not
 * on a respawn nor on a change of dimension, so removing what no longer belongs is ours. A new connection starts empty.
 *
 * <p><b>Holders.</b> A human carrying totems ({@code RevivalTotems.humanCharges} above zero) transmits a bowtie in its
 * own colour ({@link #holderColor}) instead of vanilla's dot; once it carries none, the icon is vanilla's default
 * again. The icon is the player's own ({@code locator_bar_icon}, saved with the player, copied on respawn and through
 * HardRush's profile swaps), so it is reconciled every tick too, whatever brought a stale bowtie back. It changes as
 * {@code /waypoint modify} changes it: untrack, change, track, since the client only takes a new icon with a new
 * track. Tracking again builds every connection anew through {@code doesSourceIgnoreReceiver}, so
 * {@link PlayerLocator}'s rules still decide who sees the holder. Display only: no rule reads either marker.
 */
public final class TotemWaypoints {
    /** The floor totems' colour: vanilla's gold, the colour of their name and glow. A holder's colour stays clear of it. */
    public static final int GOLD = TextColor.GOLD.getValue() & 0xFFFFFF;
    /** A holder's hue stays at least this many degrees from {@link #GOLD}'s (40°): outside 15° to 65°. */
    static final float GOLD_HUE_MARGIN = 25f;
    private static final float GOLD_HUE = hue(GOLD);

    /** What the markers read from the round runtime. */
    public interface Access {
        /** The committed round. */
        Optional<RoundSnapshot> committed();
        /** {@code RevivalTotems.humanCharges}: the totems an active human of the round carries now; 0 for anyone else. */
        int humanCharges(ServerPlayer player);
    }

    private static final Map<MinecraftServer, TotemWaypoints> INSTANCES = new IdentityHashMap<>();
    private final Access access;
    /** Per connection, the floor totems it was sent and where: what its client holds. */
    private final Map<ServerGamePacketListenerImpl, Map<UUID, TotemPlace>> sent = new IdentityHashMap<>();
    /** Online players whose icon we made a bowtie: their connections are rebuilt once they no longer carry. */
    private final Set<UUID> marked = new HashSet<>();

    private TotemWaypoints(Access access) { this.access = Objects.requireNonNull(access); }

    public static void configure(MinecraftServer server, Access access) { INSTANCES.put(server, new TotemWaypoints(access)); }
    public static void unconfigure(MinecraftServer server) { INSTANCES.remove(server); }

    /** Every tick and every phase, so a round's end, a return to the lobby or a camp body sheds the markers at once. */
    public static void tick(MinecraftServer server) {
        var waypoints = INSTANCES.get(server);
        if (waypoints == null) return;
        var players = List.copyOf(server.getPlayerList().getPlayers());
        waypoints.floor(players, waypoints.access.committed().orElse(null));
        waypoints.holders(players);
    }

    // ---- Floor totems ----

    /**
     * The floor totems each player should see now, by player id, then by drop token: {@code round}'s registered loose
     * totems lying in the dimension the player stands in ({@code dimensions}, by player id, in
     * {@link TotemPlace#dimension}'s form; a player without one is not on the server or has the locator bar off),
     * for an online active human or a monster out hunting other than the human life that released the totem. A player
     * who should see none is absent.
     */
    public static Map<UUID, Map<UUID, TotemPlace>> visible(RoundSnapshot round, Map<UUID, String> dimensions) {
        var visible = new HashMap<UUID, Map<UUID, TotemPlace>>();
        if (round == null || round.looseTotems().isEmpty()) return visible;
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
    static Waypoint.Icon floorIcon() { return icon(WaypointStyleAssets.BOWTIE, Optional.of(GOLD)); }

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
            for (var entry : want.entrySet()) {
                var place = entry.getValue();
                if (place.equals(held.get(entry.getKey()))) continue;
                // A track replaces whatever the client holds under this id, so a moved totem is tracked again.
                player.connection.send(ClientboundTrackedWaypointPacket.addWaypointPosition(entry.getKey(), floorIcon(),
                        new Vec3i(place.x(), place.y(), place.z())));
                held.put(entry.getKey(), place);
            }
        }
    }

    // ---- Holders ----

    private void holders(List<ServerPlayer> players) {
        marked.retainAll(players.stream().map(ServerPlayer::getUUID).toList());
        for (var player : players) {
            var icon = player.waypointIcon();
            if (access.humanCharges(player) > 0) {
                var color = Optional.of(holderColor(player));
                marked.add(player.getUUID());
                if (!icon.style.equals(WaypointStyleAssets.BOWTIE) || !icon.color.equals(color)) {
                    retrack(player, WaypointStyleAssets.BOWTIE, color);
                }
            } else if (marked.remove(player.getUUID()) || icon.style.equals(WaypointStyleAssets.BOWTIE)) {
                // Rebuilt even when a profile swap already put the default back: connections keep the icon they were built with.
                retrack(player, WaypointStyleAssets.DEFAULT, Optional.empty());
            }
        }
    }

    /** As {@code WaypointCommand.mutateIcon}: the client takes a new icon only with a new track. */
    private static void retrack(ServerPlayer player, ResourceKey<WaypointStyleAsset> style, Optional<Integer> color) {
        var manager = player.level().getWaypointManager();
        WaypointTransmitter transmitter = player;
        boolean tracked = manager.transmitters().contains(transmitter);
        if (tracked) manager.untrackWaypoint(transmitter);
        var icon = player.waypointIcon();
        icon.style = style;
        icon.color = color;
        if (tracked) manager.trackWaypoint(transmitter);
    }

    /**
     * The holder's bowtie colour: the colour vanilla would draw the player's dot in ({@link #ownColor}), its hue kept out
     * of gold's ({@link #avoidGold}).
     */
    static int holderColor(ServerPlayer player) {
        var team = Optional.ofNullable(player.getTeam()).flatMap(t -> t.getColor()).map(TotemWaypoints::teamRgb);
        return avoidGold(ownColor(player.getUUID(), team));
    }

    /** {@code Waypoint.Icon.cloneAndAssignStyle}'s team colour, black lifted as vanilla lifts it. */
    private static int teamRgb(TeamColor color) { return color == TeamColor.BLACK ? 0x303030 : color.rgb() & 0xFFFFFF; }

    /**
     * The colour a vanilla client draws a player's dot in when the server names none: the player's team colour
     * ({@code Waypoint.Icon.cloneAndAssignStyle}, server side), otherwise the client's own from the UUID
     * ({@code LocatorBar}: {@code ARGB.setBrightness(ARGB.color(255, uuid.hashCode()), 0.9f)}). RGB without alpha.
     */
    static int ownColor(UUID id, Optional<Integer> team) {
        return team.orElseGet(() -> ARGB.setBrightness(ARGB.color(255, id.hashCode()), 0.9f) & 0xFFFFFF);
    }

    /**
     * {@code rgb} with its hue moved out of gold's: a hue within {@link #GOLD_HUE_MARGIN} degrees of {@link #GOLD}'s goes
     * to the nearer edge of that band, keeping saturation and brightness; any other colour, and a grey (no hue), is
     * returned as it is. A hue exactly on an edge is outside.
     */
    static int avoidGold(int rgb) {
        rgb &= 0xFFFFFF;
        float hue = hue(rgb);
        if (Float.isNaN(hue)) return rgb;
        float offset = offset(hue);
        if (Math.abs(offset) >= GOLD_HUE_MARGIN - 1e-3f) return rgb;
        float side = offset < 0 ? -1 : 1;
        float[] hsv = hsv(rgb);
        // Eight-bit channels round the hue a little; step outward until the result itself is clear of the band.
        for (float extra = 0; ; extra += .5f) {
            int moved = rgb(GOLD_HUE + side * (GOLD_HUE_MARGIN + extra), hsv[1], hsv[2]);
            float movedHue = hue(moved);
            if (Float.isNaN(movedHue) || Math.abs(offset(movedHue)) >= GOLD_HUE_MARGIN - 1e-3f || extra >= 30) return moved;
        }
    }

    /** Signed degrees from gold's hue to {@code hue}, in (-180, 180]. */
    private static float offset(float hue) {
        float d = (hue - GOLD_HUE) % 360f;
        if (d > 180f) d -= 360f;
        if (d <= -180f) d += 360f;
        return d;
    }

    /** Hue in degrees [0, 360); NaN for a grey. */
    static float hue(int rgb) { return hsv(rgb)[0]; }

    private static float[] hsv(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        float delta = max - min;
        float saturation = max == 0 ? 0 : delta / max, value = max / 255f;
        if (delta == 0) return new float[] {Float.NaN, saturation, value};
        float hue;
        if (max == r) hue = (g - b) / delta;
        else if (max == g) hue = 2 + (b - r) / delta;
        else hue = 4 + (r - g) / delta;
        hue *= 60f;
        if (hue < 0) hue += 360f;
        return new float[] {hue, saturation, value};
    }

    private static int rgb(float hue, float saturation, float value) {
        float h = ((hue % 360f) + 360f) % 360f / 60f;
        int sector = (int) Math.floor(h) % 6;
        float f = h - (float) Math.floor(h);
        float p = value * (1 - saturation), q = value * (1 - saturation * f), t = value * (1 - saturation * (1 - f));
        float r, g, b;
        switch (sector) {
            case 0 -> { r = value; g = t; b = p; }
            case 1 -> { r = q; g = value; b = p; }
            case 2 -> { r = p; g = value; b = t; }
            case 3 -> { r = p; g = q; b = value; }
            case 4 -> { r = t; g = p; b = value; }
            default -> { r = value; g = p; b = q; }
        }
        return Math.round(r * 255) << 16 | Math.round(g * 255) << 8 | Math.round(b * 255);
    }

    private static Waypoint.Icon icon(ResourceKey<WaypointStyleAsset> style, Optional<Integer> color) {
        var icon = new Waypoint.Icon();
        icon.style = style;
        icon.color = color;
        return icon;
    }
}
