package dev.hardrush.lobby;

import dev.hardrush.core.record.Honour;
import dev.hardrush.core.record.HonourRoll;
import dev.hardrush.disguise.MonsterDisguise;
import dev.hardrush.disguise.mixin.SharedFlagsAccessor;
import dev.hardrush.disguise.mixin.TeamPacketAccessor;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.world.LobbyWorld;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.Team;
import net.minecraft.world.scores.TeamColor;

/**
 * What the camp shows of the honour roll on the players themselves (issue #130), to whoever stands in the camp world
 * or in a workshop draft and to nobody else: a star before every winner's name (with the win count from the second
 * win on), and for the reigning champion and the record holders, for as long as they are in camp
 * ({@link PlayerProfiles#campHonourBody}: a camp human, a camp monster in the courtyard, a builder in its draft), a gold
 * or aqua name with an outline of the same colour, which they see on themselves too (in third person); record holders
 * also throw a few electric sparks at their feet while running or gliding. A winner anywhere else (a round, a camera)
 * keeps only the star.
 *
 * <p>Nothing here touches the server: the names come from one packet-only team per honoured player, sent per camp
 * viewer and taken back the moment the viewer leaves the camp world, so a round's TAB list and name tags stay exactly
 * vanilla. The outline is the glow bit, set in the outbound shared flags of an honoured camp human ({@link #rewrite});
 * the real glowing tag is never set, so it is neither saved nor read by the disguise. The operator's own scoreboard
 * teams keep working: their packets are filtered of the names a viewer currently sees in an honour team (a native
 * client disconnects when told to remove a player from a team it is not in), and every name goes back to its real
 * team when its honour team is taken away.
 */
public final class CampHonourDisplay {
    /** Packet-only honour teams; kept apart from the floor totems' and the creeper booths' teams. */
    static final String TEAM_PREFIX = "hardrush_honour_";
    private static final int FLAG_GLOWING = 6;
    /** Sparks are thrown, and running speed measured, once per this many ticks. */
    private static final int SPARK_INTERVAL = 4;
    /** Horizontal blocks per tick above walking (about 0.216) and at sprinting (about 0.281): only a run sparks. */
    private static final double SPARK_SPEED = 0.25;
    /** Farther than this in one interval is a teleport, not a run. */
    private static final double SPARK_JUMP = 48;

    /** One honour team's look; a change is sent as a team update. */
    private record Look(Component prefix, Component suffix, Optional<TeamColor> color,
            Team.Visibility nameTags, Team.CollisionRule collision) {}

    /** What one camp viewer's client has been told. */
    private static final class Viewer {
        final ServerGamePacketListenerImpl connection;
        /** Shown names and their looks; server thread only. */
        final Map<String, Look> shown = new HashMap<>();
        /** The names currently in an honour team on this client, read by the outbound filter on any thread. */
        final Set<String> names = ConcurrentHashMap.newKeySet();
        Viewer(ServerGamePacketListenerImpl connection) { this.connection = connection; }
    }

    /** Camp viewers by connection; the outbound rewrite reads it from whichever thread sends. */
    private static final Map<ServerGamePacketListenerImpl, Viewer> VIEWERS = new ConcurrentHashMap<>();
    /** Entity id to honoured camp human whose outline every tracker sees. Replaced whole, never mutated. */
    private static volatile Map<Integer, ServerPlayer> glowing = Map.of();

    /** Holds the packet-only teams the packets are built from; never sent as a whole. */
    private final Scoreboard scoreboard = new Scoreboard();
    private final Map<String, PlayerTeam> teams = new HashMap<>();
    /** The world each outlined subject stood in when its flags were last sent. */
    private final Map<Integer, net.minecraft.world.level.Level> glowLevels = new HashMap<>();
    /** Where each record holder stood at the last spark check. */
    private final Map<UUID, Vec3> lastPositions = new HashMap<>();

    CampHonourDisplay() {}

    /** Brings every camp viewer, outline and spark up to date with the roll and the bodies. Server thread. */
    void tick(MinecraftServer server, HonourRoll roll) {
        var players = List.copyOf(server.getPlayerList().getPlayers());
        var wanted = new LinkedHashMap<String, Look>();
        var glows = new HashMap<Integer, ServerPlayer>();
        var sparking = new ArrayList<ServerPlayer>();
        for (var player : players) {
            var honour = roll.honour(player.getUUID()).filter(Honour::any).orElse(null);
            if (honour == null) continue;
            boolean inCamp = PlayerProfiles.campHonourBody(player) && !MonsterDisguise.disguised(player);
            var glow = inCamp ? honour.glow() : Honour.Glow.NONE;
            wanted.put(player.getScoreboardName(), look(server, player.getScoreboardName(), honour, glow));
            if (glow != Honour.Glow.NONE) glows.put(player.getId(), player);
            if (inCamp && honour.sparks()) sparking.add(player);
        }
        var online = new HashSet<ServerGamePacketListenerImpl>();
        for (var player : players) {
            online.add(player.connection);
            if (honourLevel(player.level())) show(server, VIEWERS.computeIfAbsent(player.connection, Viewer::new), wanted);
            else revoke(server, player.connection);
        }
        VIEWERS.keySet().retainAll(online);
        outline(glows);
        sparks(server, sparking);
    }

    /** Where honours are shown: the camp, and a workshop draft, where a builder is still in camp. */
    private static boolean honourLevel(net.minecraft.world.level.Level level) {
        return level instanceof ServerLevel world && (LobbyWorld.isLobby(world) || dev.hardrush.world.LobbyDimension.isWorkshop(world));
    }

    private static Look look(MinecraftServer server, String name, Honour honour, Honour.Glow glow) {
        var real = server.getScoreboard().getPlayersTeam(name);
        Component star = Component.literal(honour.badge() + " ").withStyle(ChatFormatting.YELLOW);
        Component prefix = real == null || real.getPlayerPrefix().getString().isEmpty() ? star
                : Component.empty().append(star).append(real.getPlayerPrefix());
        Component suffix = real == null ? Component.empty() : real.getPlayerSuffix();
        // The name keeps the operator's colour unless the camp glows it; team-relative rules cannot carry over, since
        // every honoured name sits in a team of its own.
        var color = switch (glow) {
            case GOLD -> Optional.of(TeamColor.GOLD);
            case AQUA -> Optional.of(TeamColor.AQUA);
            case NONE -> real == null ? Optional.<TeamColor>empty() : real.getColor();
        };
        var nameTags = real != null && real.getNameTagVisibility() == Team.Visibility.NEVER ? Team.Visibility.NEVER : Team.Visibility.ALWAYS;
        var collision = real != null && real.getCollisionRule() == Team.CollisionRule.NEVER ? Team.CollisionRule.NEVER : Team.CollisionRule.ALWAYS;
        return new Look(prefix, suffix, color, nameTags, collision);
    }

    private PlayerTeam team(String name, Look look) {
        var team = teams.computeIfAbsent(name, member -> {
            var created = scoreboard.addPlayerTeam(TEAM_PREFIX + member);
            scoreboard.addPlayerToTeam(member, created);
            return created;
        });
        if (look != null) dress(team, look);
        return team;
    }

    private static void dress(PlayerTeam team, Look look) {
        team.setPlayerPrefix(look.prefix());
        team.setPlayerSuffix(look.suffix());
        team.setColor(look.color());
        team.setNameTagVisibility(look.nameTags());
        team.setCollisionRule(look.collision());
    }

    /** Sends one viewer what changed since it was last told. */
    private void show(MinecraftServer server, Viewer viewer, Map<String, Look> wanted) {
        for (var name : List.copyOf(viewer.shown.keySet())) if (!wanted.containsKey(name)) hide(server, viewer, name);
        for (var entry : wanted.entrySet()) {
            var before = viewer.shown.put(entry.getKey(), entry.getValue());
            if (entry.getValue().equals(before)) continue;
            // Listed before the team arrives, so a real team's packet sent in between cannot pull the name back.
            viewer.names.add(entry.getKey());
            viewer.connection.send(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team(entry.getKey(), entry.getValue()), before == null));
        }
    }

    /** Removes one name's honour team from a viewer and puts the name back into its real team, if it has one. */
    private void hide(MinecraftServer server, Viewer viewer, String name) {
        viewer.shown.remove(name);
        viewer.names.remove(name);
        viewer.connection.send(ClientboundSetPlayerTeamPacket.createRemovePacket(team(name, null)));
        var real = server.getScoreboard().getPlayersTeam(name);
        if (real != null) viewer.connection.send(ClientboundSetPlayerTeamPacket.createPlayerPacket(real, name, ClientboundSetPlayerTeamPacket.Action.ADD));
    }

    /** The viewer left the camp and the workshops: its client goes back to the server's own teams at once. */
    private void revoke(MinecraftServer server, ServerGamePacketListenerImpl connection) {
        var viewer = VIEWERS.remove(connection);
        if (viewer == null) return;
        for (var name : List.copyOf(viewer.shown.keySet())) hide(server, viewer, name);
    }

    /**
     * Swaps in the new outlined set and resends the current shared flags of whoever starts or stops glowing to its
     * trackers and to itself, so the outline appears or goes at once rather than at the next sneak or sprint. The
     * subject's own client gets the same byte the server would send it natively: a player's dirty entity data always
     * goes to the trackers and to the player ({@code ServerEntity.sendDirtyEntityData}). A subject that has changed
     * worlds while outlined (camp to a workshop draft and back) is told again rather than trusted to have kept the bit.
     */
    private void outline(Map<Integer, ServerPlayer> next) {
        var before = glowing;
        var changed = new HashSet<ServerPlayer>();
        for (var entry : before.entrySet()) if (next.get(entry.getKey()) != entry.getValue()) changed.add(entry.getValue());
        for (var entry : next.entrySet()) {
            if (before.get(entry.getKey()) != entry.getValue()) changed.add(entry.getValue());
            if (glowLevels.put(entry.getKey(), entry.getValue().level()) != entry.getValue().level()) changed.add(entry.getValue());
        }
        glowLevels.keySet().retainAll(next.keySet());
        if (changed.isEmpty()) return;
        glowing = Map.copyOf(next);
        for (var subject : changed) {
            if (subject.isRemoved()) continue;
            var flags = SharedFlagsAccessor.hardrush$sharedFlags();
            var packet = new ClientboundSetEntityDataPacket(subject.getId(),
                    List.of(SynchedEntityData.DataValue.create(flags, subject.getEntityData().get(flags))));
            for (var tracker : PlayerLookup.tracking(subject)) tracker.connection.send(packet);
            // Its own client tracks nobody's copy of it: told directly, and outlined by the rewrite like any viewer.
            if (subject.connection != null && subject.connection.isAcceptingMessages()) subject.connection.send(packet);
        }
    }

    /** A few sparks at a running or gliding record holder's feet, seen only in the camp world. */
    private void sparks(MinecraftServer server, List<ServerPlayer> sparking) {
        var ids = new HashSet<UUID>();
        for (var player : sparking) ids.add(player.getUUID());
        lastPositions.keySet().retainAll(ids);
        if (server.getTickCount() % SPARK_INTERVAL != 0) return;
        for (var player : sparking) {
            var position = player.position();
            var last = lastPositions.put(player.getUUID(), position);
            if (last == null) continue;
            double dx = position.x - last.x, dz = position.z - last.z;
            double distance = Math.sqrt(dx * dx + dz * dz);
            if (distance > SPARK_JUMP) continue;
            if (!player.isFallFlying() && distance < SPARK_SPEED * SPARK_INTERVAL) continue;
            // The camp world and a draft only hold honour viewers, so a level broadcast reaches exactly them.
            ((ServerLevel) player.level()).sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    position.x, position.y + 0.1, position.z, 3, 0.25, 0.05, 0.25, 0.02);
        }
    }

    /**
     * The team packets that bring a client that has only the server's own teams to what {@code observer}'s client is
     * shown of the honours right now: each name it sees in an honour team, in that team, with the look it was last sent.
     * Empty for anyone who is no camp viewer. The server's own team packets lose these names for this observer
     * ({@link #rewrite}), so these name no one twice. Server thread; it only reads, and sends nothing.
     */
    public static List<Packet<?>> restatement(ServerPlayer observer) {
        var viewer = VIEWERS.get(observer.connection);
        if (viewer == null || viewer.shown.isEmpty()) return List.of();
        // Built apart from the live teams, which carry whichever look was last sent to anyone.
        var scoreboard = new Scoreboard();
        var packets = new ArrayList<Packet<?>>(viewer.shown.size());
        for (var entry : viewer.shown.entrySet()) {
            var team = scoreboard.addPlayerTeam(TEAM_PREFIX + entry.getKey());
            scoreboard.addPlayerToTeam(entry.getKey(), team);
            dress(team, entry.getValue());
            packets.add(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true));
        }
        return packets;
    }

    /** The player's connection closed: forget what its client was told. */
    static void disconnected(ServerPlayer player) {
        VIEWERS.remove(player.connection);
    }

    /** The camp service is closing: every viewer goes back to the real teams and every outline goes. */
    void close(MinecraftServer server) {
        for (var connection : List.copyOf(VIEWERS.keySet())) {
            if (connection.isAcceptingMessages()) revoke(server, connection); else VIEWERS.remove(connection);
        }
        outline(Map.of());
        lastPositions.clear();
    }

    /**
     * The outbound part, for every packet a game connection sends (after the disguise has had its say): the operator's
     * team packets lose the names this viewer sees in an honour team, and an honoured camp human's shared flags carry
     * the glow bit. Never mutates the shared packet.
     */
    public static Packet<?> rewrite(ServerPlayer observer, Packet<?> packet) {
        if (packet instanceof ClientboundBundlePacket bundle) return bundle(observer, bundle);
        if (packet instanceof ClientboundSetPlayerTeamPacket team) return filter(observer, team);
        if (packet instanceof ClientboundSetEntityDataPacket data) {
            var subject = glowing.get(data.id());
            if (outlinedFor(observer, subject)) return glow(data, subject);
        }
        return packet;
    }

    /**
     * Whether {@code observer} is shown {@code subject}'s outline; the subject is its own observer too. The outlined set
     * is refreshed once a tick, so a subject admitted to a round in between is still listed: only a camp viewer beside
     * the subject in camp ever sees the bit, never a round's player pairing with a body that has just left camp.
     */
    private static boolean outlinedFor(ServerPlayer observer, ServerPlayer subject) {
        return subject != null && subject.level() == observer.level()
                && honourLevel(observer.level());
    }

    private static Packet<?> bundle(ServerPlayer observer, ClientboundBundlePacket bundle) {
        var outlined = glowing;
        // Every connection's every bundle passes here: leave it untouched unless there is something to change.
        var viewer = VIEWERS.get(observer.connection);
        if (outlined.isEmpty() && (viewer == null || viewer.names.isEmpty())) return bundle;
        // A newly paired subject whose flags are all default comes without a flag byte: one is added after its spawn.
        var paired = new LinkedHashSet<Integer>();
        var children = new ArrayList<Packet<? super ClientGamePacketListener>>();
        boolean changed = false;
        for (var child : bundle.subPackets()) {
            if (child instanceof ClientboundAddEntityPacket spawn && outlinedFor(observer, outlined.get(spawn.getId())))
                paired.add(spawn.getId());
            if (child instanceof ClientboundSetEntityDataPacket data) paired.remove(data.id());
            var replacement = rewrite(observer, child);
            changed |= replacement != child;
            children.add(game(replacement));
        }
        for (int id : paired) {
            var subject = outlined.get(id);
            children.add(glow(new ClientboundSetEntityDataPacket(id, List.of()), subject));
            changed = true;
        }
        return changed ? new ClientboundBundlePacket(children) : bundle;
    }

    @SuppressWarnings("unchecked")
    private static Packet<? super ClientGamePacketListener> game(Packet<?> packet) {
        return (Packet<? super ClientGamePacketListener>) packet;
    }

    /** The flag byte with the glow bit set, added from the subject's current flags when the packet has none. */
    private static ClientboundSetEntityDataPacket glow(ClientboundSetEntityDataPacket data, ServerPlayer subject) {
        var flags = SharedFlagsAccessor.hardrush$sharedFlags();
        var values = new ArrayList<SynchedEntityData.DataValue<?>>(data.packedItems().size() + 1);
        boolean found = false;
        for (var value : data.packedItems()) {
            if (value.id() == flags.id() && value.value() instanceof Byte bits) {
                values.add(SynchedEntityData.DataValue.create(flags, (byte) (bits | 1 << FLAG_GLOWING)));
                found = true;
            } else values.add(value);
        }
        if (!found) values.add(SynchedEntityData.DataValue.create(flags, (byte) (subject.getEntityData().get(flags) | 1 << FLAG_GLOWING)));
        return new ClientboundSetEntityDataPacket(data.id(), values);
    }

    /** The operator's team packet without the names this viewer sees in an honour team; empty lists are harmless. */
    private static Packet<?> filter(ServerPlayer observer, ClientboundSetPlayerTeamPacket team) {
        if (team.getName().startsWith(TEAM_PREFIX) || team.getPlayers().isEmpty()) return team;
        var viewer = VIEWERS.get(observer.connection);
        if (viewer == null || viewer.names.isEmpty()) return team;
        var kept = team.getPlayers().stream().filter(name -> !viewer.names.contains(name)).toList();
        if (kept.size() == team.getPlayers().size()) return team;
        return TeamPacketAccessor.hardrush$create(team.getName(), ((TeamPacketAccessor) team).hardrush$method(), team.getParameters(), kept);
    }
}
