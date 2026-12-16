package dev.rushorrot.fortress;

import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.locator.FortressWaypoints;
import dev.rushorrot.locator.MarkerColors;
import dev.rushorrot.revival.StrongholdCompass;
import io.netty.buffer.Unpooled;
import java.util.*;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.TrackedWaypoint;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointStyleAssets;

/**
 * 下界要塞的发现与公布 (docs/plan/命运图腾与下界要塞.md §3) over outgoing packets: the first human walking into a fortress
 * discovers it and is told when it will be revealed; a second only hears the 要塞指针's line and restarts nothing; a
 * monster discovers nothing; the 要塞指针 keeps its blaze platform point. Once revealed, every online player hears it,
 * and the round nether's humans, and only they, get one deep red bowtie pointing at the nearest revealed fortress, gone
 * when they leave the nether or the locator bar is off and back when they return. The round is scripted through
 * {@link StrongholdCompass.Reports} (each report commits at once, as the session's queue would, in order) and
 * {@link FortressWaypoints.Access} over the GameTest world's own nether; one sequence, because the markers are configured
 * once per server.
 */
public final class FortressRevealGameTest {
    private static final String DISCOVERED = "已记下这座下界要塞 · 3 分钟后向人类公布";
    private static final String REVEALED_TAIL = " 发现的下界要塞已公布 · 人类可在下界的定位栏查看";

    @GameTest(maxTicks = 600)
    public void discoveriesAreToldRevealedAndMarked(GameTestHelper test) {
        if (RushOrRotProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var overworld = server.overworld();
        var nether = server.getLevel(Level.NETHER);
        var script = new Script(server, nether);
        FortressWaypoints.configure(server, script);
        TestTeardown.atEnd(test, () -> {
            FortressWaypoints.unconfigure(server);
            FortressDiscoveries.close(server);
            nether.getGameRules().set(GameRules.LOCATOR_BAR, true, server);
        });
        var clients = new ArrayList<TestClient>();
        TestTeardown.atEnd(test, () -> clients.forEach(TestClient::close));
        // Far from the other tests' players in the shared nether.
        var base = new Vec3(3_000.5, 100, 3_000.5);
        var first = join(clients, "HRFortA", nether, base);
        var second = join(clients, "HRFortB", nether, base.add(200, 0, 0));
        var monster = join(clients, "HRFortM", nether, base.add(0, 0, 40));
        var away = join(clients, "HRFortO", overworld, new Vec3(3_000.5, 120, 3_000.5));
        var fortress = fortress(test, new ChunkPos(190, 190), 3_040, 3_040, new BoundingBox(3_100, 64, 3_100, 3_106, 72, 3_108));
        var site = FortressSite.of(fortress);
        var platform = new StructurePlace(3_103, 68, 3_104);
        long delay = FortressReveal.revealNanos(RulesConfig.defaults());

        test.startSequence().thenIdle(5).thenExecute(() -> {
            for (var c : List.of(first, second, away)) script.put(c, ParticipantRole.HUMAN_ACTIVE);
            script.put(monster, ParticipantRole.MONSTER_LOBBY);
            test.assertValueEqual(site.start(), new NetherFortresses.Start(190, 190), "The fortress is its start chunk");
            test.assertValueEqual(site.anchor().y(), fortress.getPieces().getFirst().getBoundingBox().minY() + 5, "On the start bridge's deck");

            // A monster walks in: nothing is discovered, nothing recorded, nothing said.
            clients.forEach(TestClient::clearPackets);
            script.enter(monster, fortress);
            test.assertTrue(script.fortresses.fortresses().isEmpty(), "A monster discovers nothing");
            test.assertTrue(script.deeds(monster).fortressReached().isEmpty(), "Nor is anything recorded for it");
            test.assertTrue(monster.packets(ClientboundSetActionBarTextPacket.class).isEmpty(), "Nor told anything");

            // The first human: the discoverer, told the delay once, and only that.
            script.challenge = 5_000_000_000L;
            script.enter(first, fortress);
            var found = script.fortresses.fortresses().get(site.start());
            test.assertTrue(found != null && found.discoverer().equals(first.id()) && found.discoveredNanos() == script.challenge
                    && !found.revealed(), "Discovered by the first human, now: " + found);
            test.assertValueEqual(found.anchor(), site.anchor(), "Its markers aim at the start bridge");
            test.assertValueEqual(actionBars(first, DISCOVERED), 1L, "The discoverer is told when it will be revealed");
            test.assertValueEqual(actionBars(first, FortressDiscoveries.FOUND), 0L, "And nothing else");
            test.assertValueEqual(script.deeds(first).fortressReached(), Optional.of(platform),
                    "The 要塞指针 still records the blaze platform");

            // The second human, later: the 要塞指针's line only, and the countdown stands.
            script.challenge += 60_000_000_000L;
            script.enter(second, fortress);
            test.assertValueEqual(script.fortresses.fortresses().get(site.start()), found, "Neither discoverer nor time changes");
            test.assertValueEqual(actionBars(second, FortressDiscoveries.FOUND), 1L, "A later visitor hears the 要塞指针's line");
            test.assertValueEqual(actionBars(second, DISCOVERED), 0L, "Never the discoverer's");
            test.assertValueEqual(script.deeds(second).fortressReached(), Optional.of(platform), "Recorded at the same platform");
            // Walking in again records nothing new and says nothing.
            clients.forEach(TestClient::clearPackets);
            script.enter(second, fortress);
            script.enter(first, fortress);
            test.assertTrue(first.packets(ClientboundSetActionBarTextPacket.class).isEmpty()
                    && second.packets(ClientboundSetActionBarTextPacket.class).isEmpty(), "A repeat says nothing");

            // Not revealed yet: no marker for anyone.
            FortressWaypoints.tick(server);
            test.assertTrue(clients.stream().allMatch(c -> about(c).isEmpty()), "Nothing revealed, nothing marked");

            // The delay runs out: everybody hears it, the monster and the overworld's human too.
            script.challenge = found.discoveredNanos() + delay;
            script.tick();
            for (var c : clients)
                test.assertValueEqual(chat(c, REVEALED_TAIL), List.of(first.name() + REVEALED_TAIL), "The reveal is told to " + c.name());
            script.tick();
            test.assertValueEqual(chat(first, REVEALED_TAIL).size(), 1, "Once");

            // The nether's humans get the deep red bowtie; the monster and the overworld's human none.
            FortressWaypoints.tick(server);
            for (var c : List.of(first, second)) {
                var sent = last(c).orElseThrow(() -> new IllegalStateException("No fortress marker for " + c.name()));
                test.assertTrue(isTrack(sent) && redBowtie(sent.waypoint().icon()), "A deep red bowtie for " + c.name());
                test.assertTrue(Vec3.atCenterOf(point(sent.waypoint())).distanceTo(c.player().getEyePosition()) < 64,
                        "Far off, a point near enough for a bowtie: " + c.name());
            }
            for (var c : List.of(monster, away)) test.assertTrue(about(c).isEmpty(), "No marker for " + c.name());

            // A second fortress, revealed near the second human: its marker moves there, the first human's stays.
            clients.forEach(TestClient::clearPackets);
            var near = BlockPos.containing(second.player().position()).offset(10, 0, 0);
            var other = new FortressSite(new NetherFortresses.Start(203, 188), new StructurePlace(near.getX(), near.getY(), near.getZ()));
            script.fortresses = script.fortresses.withFortress(other.start(),
                    new NetherFortresses.Fortress(other.anchor(), second.id(), 0, true));
            FortressWaypoints.tick(server);
            test.assertTrue(last(second).filter(p -> isTrack(p) && point(p.waypoint()).equals(near)).isPresent(),
                    "The second human's marker points at the nearer fortress");
            test.assertTrue(about(first).isEmpty(), "The first human's stays on the nearest to them");

            // The aim is replaceable: a change of target goes out at once, none takes the marker away.
            clients.forEach(TestClient::clearPackets);
            FortressWaypoints.aim(server, (player, round, shown) -> player.getUUID().equals(first.id())
                    ? Optional.of(other) : Optional.empty());
            FortressWaypoints.tick(server);
            test.assertTrue(last(first).filter(FortressRevealGameTest::isTrack).isPresent(), "Retargeted at once, past the margin");
            test.assertTrue(saw(second, "UNTRACK"), "An empty aim takes the marker away");
            FortressWaypoints.aim(server, null);
            clients.forEach(TestClient::clearPackets);
            FortressWaypoints.tick(server);
            test.assertTrue(last(second).filter(FortressRevealGameTest::isTrack).isPresent(), "The public aim is back");

            // Leaving the nether takes the marker away; coming back brings it again.
            clients.forEach(TestClient::clearPackets);
            move(first.player(), overworld, new Vec3(3_000.5, 120, 3_010.5));
            FortressWaypoints.tick(server);
            test.assertTrue(saw(first, "UNTRACK"), "Out of the nether: removed");
            move(first.player(), nether, base);
            FortressWaypoints.tick(server);
            test.assertTrue(last(first).filter(FortressRevealGameTest::isTrack).isPresent(), "Back in the nether: shown again");

            // The locator bar off: nothing; back on: shown again.
            clients.forEach(TestClient::clearPackets);
            nether.getGameRules().set(GameRules.LOCATOR_BAR, false, server);
            FortressWaypoints.tick(server);
            nether.getGameRules().set(GameRules.LOCATOR_BAR, true, server);
            for (var c : List.of(first, second)) test.assertTrue(saw(c, "UNTRACK") && !saw(c, "TRACK"), "The bar off removes it: " + c.name());
            FortressWaypoints.tick(server);
            for (var c : List.of(first, second)) test.assertTrue(last(c).filter(FortressRevealGameTest::isTrack).isPresent(), "Back on: " + c.name());

            // Becoming a monster, and the round's end, take it away.
            clients.forEach(TestClient::clearPackets);
            script.put(second, ParticipantRole.MONSTER_LOBBY);
            FortressWaypoints.tick(server);
            test.assertTrue(saw(second, "UNTRACK") && about(first).isEmpty(), "A monster now: removed, the human's untouched");
            script.live = false;
            FortressWaypoints.tick(server);
            test.assertTrue(saw(first, "UNTRACK"), "The round's end removes it");

            // Every fortress marker went by the one id: never two on a bar.
            for (var c : clients) {
                var ids = c.packets(ClientboundTrackedWaypointPacket.class).stream()
                        .filter(p -> isTrack(p) && redBowtie(p.waypoint().icon())).map(p -> p.waypoint().id()).distinct().toList();
                test.assertTrue(ids.size() <= 1, "One fortress marker at most for " + c.name() + ": " + ids);
            }
        }).thenSucceed();
    }

    /** A fortress whose start bridge sits at ({@code west}, {@code north}) and whose blaze platform fills {@code throne}. */
    private static StructureStart fortress(GameTestHelper test, ChunkPos chunk, int west, int north, BoundingBox throne) {
        var structure = test.getLevel().registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.FORTRESS).value();
        StructurePiece start = new NetherFortressPieces.StartPiece(RandomSource.create(5), west, north);
        StructurePiece platform = new NetherFortressPieces.MonsterThrone(2, throne, Direction.NORTH);
        return new StructureStart(structure, chunk, 0, new PiecesContainer(List.of(start, platform)));
    }

    private static TestClient join(List<TestClient> clients, String name, ServerLevel level, Vec3 at) {
        var client = TestClient.named(level.getServer(), name).viewDistance(2);
        clients.add(client);
        var player = client.place(level);
        player.setGameMode(GameType.SURVIVAL);
        player.setNoGravity(true);
        player.teleportTo(at.x, at.y, at.z);
        return client;
    }

    private static void move(ServerPlayer player, ServerLevel level, Vec3 at) {
        player.teleport(new TeleportTransition(level, at, Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
    }

    private static List<String> chat(TestClient client, String containing) {
        return client.packets(ClientboundSystemChatPacket.class).stream().filter(packet -> !packet.overlay())
                .map(packet -> packet.content().getString()).filter(text -> text.contains(containing)).toList();
    }

    private static long actionBars(TestClient client, String text) {
        return client.packets(ClientboundSetActionBarTextPacket.class).stream()
                .filter(packet -> packet.text().getString().equals(text)).count();
    }

    private static List<ClientboundTrackedWaypointPacket> about(TestClient client) {
        return client.packets(ClientboundTrackedWaypointPacket.class).stream()
                .filter(packet -> packet.waypoint().id().left().filter(FortressWaypoints.id()::equals).isPresent()).toList();
    }

    private static Optional<ClientboundTrackedWaypointPacket> last(TestClient client) {
        var packets = about(client);
        return packets.isEmpty() ? Optional.empty() : Optional.of(packets.getLast());
    }

    private static boolean saw(TestClient client, String operation) {
        return about(client).stream().anyMatch(packet -> String.valueOf(packet.operation()).equals(operation));
    }

    private static boolean isTrack(ClientboundTrackedWaypointPacket packet) { return String.valueOf(packet.operation()).equals("TRACK"); }

    private static boolean redBowtie(Waypoint.Icon icon) {
        return icon.style.equals(WaypointStyleAssets.BOWTIE) && icon.color.filter(c -> (c & 0xFFFFFF) == MarkerColors.FORTRESS_RED).isPresent();
    }

    /** The block a positional waypoint was sent at. */
    private static BlockPos point(TrackedWaypoint waypoint) {
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        waypoint.write(buf);
        if (!buf.readBoolean()) throw new IllegalStateException("Not a UUID waypoint");
        buf.readUUID();
        Waypoint.Icon.STREAM_CODEC.decode(buf);
        if (buf.readVarInt() != 1) throw new IllegalStateException("Not a positional waypoint");
        return new BlockPos(buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
    }

    /**
     * The live round over the GameTest world's nether. Each report commits at once and tells {@link FortressDiscoveries},
     * the way the session's queue commits them one after another, discovery first.
     */
    private static final class Script implements FortressWaypoints.Access, StrongholdCompass.Reports {
        final UUID roundId = UUID.randomUUID();
        final net.minecraft.server.MinecraftServer server;
        final ServerLevel nether;
        final Map<UUID, ParticipantRole> roles = new LinkedHashMap<>();
        final Map<UUID, String> names = new HashMap<>();
        final Map<UUID, Deeds> deeds = new HashMap<>();
        NetherFortresses fortresses = NetherFortresses.EMPTY;
        long challenge;
        boolean live = true;

        Script(net.minecraft.server.MinecraftServer server, ServerLevel nether) { this.server = server; this.nether = nether; }

        void put(TestClient client, ParticipantRole role) {
            roles.put(client.id(), role);
            names.put(client.id(), client.name());
        }

        Deeds deeds(TestClient client) { return deeds.getOrDefault(client.id(), Deeds.NONE); }

        /** {@code client} stands in a piece of {@code fortress} on a check. */
        void enter(TestClient client, StructureStart fortress) {
            StrongholdCompass.fortressEntered(server, round(), this, client.player(), round().participants().get(client.id()), fortress);
        }

        /** The once-a-second tick that reveals fortresses. */
        void tick() {
            var before = round();
            fortresses = FortressReveal.tick(before);
            FortressDiscoveries.committed(server, before, round());
        }

        RoundSnapshot round() {
            var players = new LinkedHashMap<UUID, Participant>();
            roles.forEach((id, role) -> players.put(id, Participant.of(id, names.get(id), d -> {
                d.role = role; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
                d.deeds = deeds.getOrDefault(id, Deeds.NONE);
            })));
            return new RoundSnapshot(roundId, 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, challenge, 0,
                    players, false, false, null, new RoundCommons(Map.of(), 0, EndPortals.EMPTY, fortresses), false, List.of());
        }

        @Override public Optional<RoundSnapshot> view() { return live ? Optional.of(round()) : Optional.empty(); }
        @Override public boolean nether(ServerLevel level) { return level == nether; }

        @Override public boolean fortressDiscovered(UUID round, UUID playerId, int lifeSequence, NetherFortresses.Start start, StructurePlace anchor) {
            var before = round();
            fortresses = FortressReveal.discover(before, playerId, lifeSequence, start, anchor).next();
            FortressDiscoveries.committed(server, before, round());
            return true;
        }

        @Override public boolean deed(UUID round, UUID playerId, int lifeSequence, Deeds.Note note) {
            var before = round();
            if (!RoundEngine.deedChanges(before, playerId, lifeSequence, note)) return false;
            deeds.put(playerId, deeds.getOrDefault(playerId, Deeds.NONE).with(note));
            FortressDiscoveries.committed(server, before, round());
            return true;
        }
    }
}
