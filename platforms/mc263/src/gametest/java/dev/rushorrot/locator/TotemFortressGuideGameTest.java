package dev.rushorrot.locator;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.lobby.LobbyHints;
import dev.rushorrot.core.round.*;
import dev.rushorrot.fortress.FortressSearch;
import dev.rushorrot.fortress.FortressSite;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestProperties;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.revival.RevivalTotems;
import io.netty.buffer.Unpooled;
import java.util.*;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.TrackedWaypoint;
import net.minecraft.world.waypoints.Waypoint;

/**
 * 命运图腾's fortress guide (docs/plan/命运图腾与下界要塞.md 3 定位栏与动作栏, 6 开发验收 3) over the real fortress markers
 * and outgoing packets: a human of the nether holding a totem in either hand has the one deep red bowtie point at the
 * nearest fortress that still has a blaze spawner, not at a nearer revealed one without; putting it away brings the
 * revealed one back; the action bar's standing line gives the coordinates and hides inside the fortress; a fortress losing
 * its last spawner moves the bowtie on and says so once; searching and none show no bowtie and say so; the last totem
 * spent says the bowtie went back; entering the nether tells how to aim. The search, the spawners and where a player
 * stands are scripted ({@link TotemFortressGuide.Fortresses}; {@code FortressSpawnerGameTest} covers the real ones), the
 * round through {@link FortressWaypoints.Access}, and each player's action bar is an arbiter of the test's own. Its own
 * JVM ({@code -ProrTotemFortressGuide=true}): it binds the server's one fortress marker aim, which the baseline's
 * {@code FortressRevealGameTest} configures too.
 */
public final class TotemFortressGuideGameTest {
    @GameTest(maxTicks = 600)
    public void aHeldTotemPointsAtTheNearestCagedFortressAndTellsItsWay(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.TOTEM_FORTRESS_GUIDE)) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var overworld = server.overworld();
        var nether = server.getLevel(Level.NETHER);
        var script = new Script(nether);
        FortressWaypoints.configure(server, script);
        FortressWaypoints.aim(server, TotemFortressGuide.configure(server, script, script, player -> Optional.of(script.hints(player))));
        var clients = new ArrayList<TestClient>();
        TestTeardown.atEnd(test, () -> {
            TotemFortressGuide.unconfigure(server);
            FortressWaypoints.unconfigure(server);
            clients.forEach(TestClient::close);
        });
        var base = new Vec3(-3_000.5, 100, -3_000.5);
        var alice = join(clients, "TFGuideA", nether, base);
        var otto = join(clients, "TFGuideO", overworld, new Vec3(-3_000.5, 120, -3_000.5));
        // A revealed fortress 40 blocks east without a spawner; B 300 north and 30 below with one, nobody's found it; C west.
        var r = site(190, -2_960, 100, -3_001);
        var b = site(191, -3_001, 70, -3_301);
        var c = site(192, -3_401, 100, -3_001);
        var f = new Object() { ServerPlayer o; };

        test.startSequence().thenExecute(() -> {
            script.put(alice, ParticipantRole.HUMAN_ACTIVE, 1);
            script.put(otto, ParticipantRole.HUMAN_ACTIVE, 2);
            script.reveal(r);
            script.caged.put(r.start(), false);
            script.caged.put(b.start(), true);
            script.caged.put(c.start(), true);
            script.search.put(alice.id(), new FortressSearch.Found(b));
            var a = alice.player();

            // Nothing in hand: the revealed fortress, and no line.
            script.step(server, clients);
            test.assertTrue(pointsAt(alice, r), "Empty hands: the revealed fortress");
            test.assertTrue(script.line(a).isEmpty(), "Empty hands: no line");

            // A totem in the main hand: the caged fortress, not the nearer revealed one without a spawner.
            a.setItemInHand(InteractionHand.MAIN_HAND, totem());
            script.step(server, clients);
            test.assertTrue(pointsAt(alice, b), "Held: the nearest caged fortress");
            test.assertValueEqual(script.line(a), Optional.of("下界要塞 **-3001 70 -3301** · 距离 **300** 格 · 下方 **30** 格"),
                    "The same fortress's coordinates, distance and height gap");

            // Put away: back to the revealed one at once, the line gone, nothing said.
            a.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            script.step(server, clients);
            test.assertTrue(pointsAt(alice, r), "Put away: the revealed fortress again");
            test.assertTrue(script.line(a).isEmpty(), "Put away: no line");
            test.assertTrue(script.cue(a).isEmpty(), "Put away: nothing said");

            // The off hand counts the same; and the receiver is about to stand in B.
            script.standing.put(alice.id(), b.start());
            a.setItemInHand(InteractionHand.OFF_HAND, totem());
            script.step(server, clients);
            test.assertTrue(pointsAt(alice, b), "The off hand aims too");
        }).thenIdle(TotemFortressGuide.STANDING_INTERVAL + 1).thenExecute(() -> {
            var a = alice.player();
            // The look is due again and made after this tick's aim, so it takes effect the tick after: the coordinates
            // hide, the bowtie stays.
            script.step(server, clients);
            script.step(server, clients);
            test.assertTrue(script.line(a).isEmpty(), "Inside the fortress aimed at: no coordinates");
            test.assertTrue(about(alice).isEmpty(), "The bowtie stays where it was");
            script.standing.remove(alice.id());
        }).thenIdle(TotemFortressGuide.STANDING_INTERVAL + 1).thenExecute(() -> {
            var a = alice.player();
            script.step(server, clients);
            script.step(server, clients);
            test.assertTrue(script.line(a).filter(line -> line.startsWith("下界要塞 **-3001 70 -3301**")).isPresent(),
                    "Out again: the coordinates are back");

            // B's last spawner goes: the bowtie moves to C, and the holder is told once.
            script.caged.put(b.start(), false);
            script.search.put(alice.id(), new FortressSearch.Found(c));
            script.step(server, clients);
            test.assertTrue(pointsAt(alice, c), "Moved on to the next caged fortress");
            test.assertValueEqual(script.cue(a), Optional.of(TotemFortressText.CAGES_GONE), "Told the spawners are gone");
            script.hints(a).clear(TotemFortressGuide.CUE);
            script.step(server, clients);
            test.assertTrue(script.cue(a).isEmpty(), "Told once");
            test.assertTrue(script.line(a).filter(line -> line.startsWith("下界要塞 **-3401 100 -3001**")).isPresent(),
                    "The new target's coordinates");

            // None as far as the search looks: no bowtie and no fall back to the revealed one; still searching: no bowtie either.
            script.search.put(alice.id(), FortressSearch.NONE);
            script.step(server, clients);
            test.assertTrue(saw(alice, "UNTRACK") && !saw(alice, "TRACK"), "None: the bowtie goes");
            test.assertValueEqual(script.line(a), Optional.of(TotemFortressText.NONE), "None: said so");
            script.search.put(alice.id(), FortressSearch.SEARCHING);
            script.step(server, clients);
            test.assertTrue(about(alice).isEmpty(), "Searching: still none");
            test.assertValueEqual(script.line(a), Optional.of(TotemFortressText.SEARCHING), "Searching: said so");

            // The last totem spent in hand: vanilla takes the item at once, the balance follows; the revealed one is back.
            script.search.put(alice.id(), new FortressSearch.Found(c));
            script.step(server, clients);
            test.assertTrue(pointsAt(alice, c), "Aiming at C again");
            a.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
            script.step(server, clients);
            test.assertTrue(pointsAt(alice, r), "The item gone: the revealed fortress");
            test.assertTrue(script.cue(a).isEmpty(), "Not spent yet as far as the round knows");
            // A line of Notices' own is on the bar as the round takes the spending in (the totem's save, say): the
            // one-shot line waits behind it rather than share its seconds unseen.
            script.hints(a).offer("notice", LobbyHints.Priority.NOTICE, "图腾救了你一命", Script.now() + NOTICE_LEASE_MILLIS);
            script.put(alice, ParticipantRole.HUMAN_ACTIVE, 0);
            script.step(server, clients);
            test.assertTrue(script.cue(a).isEmpty(), "Not shown while the notice line is still up");
        }).thenWaitUntil(() -> test.assertValueEqual(script.cue(alice.player()), Optional.of(TotemFortressText.SPENT),
                "Spent: said once the round has it and the notice line has faded")).thenExecute(() -> {
            var a = alice.player();
            test.assertTrue(script.hints(a).offered("notice", Script.now()).isEmpty(), "Only after the notice line expired");
            test.assertTrue(script.line(a).isEmpty(), "No line without a totem");

            // Otto, in the overworld with two totems and none in hand, comes into the nether.
            f.o = otto.player();
            script.step(server, clients);
            move(f.o, nether, base.add(0, 0, 20));
            script.step(server, clients);
            test.assertTrue(script.cue(f.o).isEmpty(), "The entry line waits for the loading screen");
        }).thenIdle(TotemFortressGuide.ENTRY_DELAY_TICKS + 1).thenExecute(() -> {
            test.assertValueEqual(script.cue(f.o), Optional.of(TotemFortressText.TAKE_UP), "Carried, not held: take it up");
            script.hints(f.o).clear(TotemFortressGuide.CUE);
            // Out and in again, holding it now.
            move(f.o, overworld, new Vec3(-3_000.5, 120, -3_000.5));
            script.step(server, clients);
            f.o.setItemInHand(InteractionHand.MAIN_HAND, totem());
            move(f.o, nether, base.add(0, 0, 20));
            script.step(server, clients);
        }).thenIdle(TotemFortressGuide.ENTRY_DELAY_TICKS + 1).thenExecute(() -> {
            test.assertValueEqual(script.cue(f.o), Optional.of(TotemFortressText.HELD), "Held: what the bowtie stands for");
            // Leaving the nether takes the line away at once.
            script.search.put(otto.id(), new FortressSearch.Found(c));
            script.step(server, clients);
            test.assertTrue(script.line(f.o).isPresent(), "Held in the nether: a line");
            move(f.o, overworld, new Vec3(-3_000.5, 120, -3_000.5));
            script.step(server, clients);
            test.assertTrue(script.line(f.o).isEmpty(), "Out of the nether: no line");
            test.assertTrue(saw(otto, "UNTRACK"), "And the bowtie with it");
        }).thenSucceed();
    }

    /** A {@code Notices} line short enough to fade within the test, long enough to stand through the step that follows. */
    private static final long NOTICE_LEASE_MILLIS = 100;

    private static ItemStack totem() { return RevivalTotems.offered(List.of("测试用")); }

    private static FortressSite site(int chunk, int x, int y, int z) {
        return new FortressSite(new NetherFortresses.Start(chunk, chunk), new StructurePlace(x, y, z));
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

    /** The fortress marker packets {@code client} received since the last step. */
    private static List<ClientboundTrackedWaypointPacket> about(TestClient client) {
        return client.packets(ClientboundTrackedWaypointPacket.class).stream()
                .filter(packet -> packet.waypoint().id().left().filter(FortressWaypoints.id()::equals).isPresent()).toList();
    }

    private static boolean saw(TestClient client, String operation) {
        return about(client).stream().anyMatch(packet -> String.valueOf(packet.operation()).equals(operation));
    }

    /** Whether the last step tracked {@code client}'s marker at {@code site}, as {@link FortressWaypoints} projects it. */
    private static boolean pointsAt(TestClient client, FortressSite site) {
        var packets = about(client);
        if (packets.isEmpty() || !String.valueOf(packets.getLast().operation()).equals("TRACK")) return false;
        var player = client.player();
        var anchor = site.anchor();
        var expected = Projection.target(player.getEyePosition(), player.position(),
                Vec3.atCenterOf(new BlockPos(anchor.x(), anchor.y(), anchor.z())), true);
        return point(packets.getLast().waypoint()).equals(expected);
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

    /** The live round over the GameTest world's nether, the scripted fortresses, and each player's action bar arbiter. */
    private static final class Script implements FortressWaypoints.Access, TotemFortressGuide.Fortresses {
        final UUID roundId = UUID.randomUUID();
        final ServerLevel nether;
        final Map<UUID, Participant> players = new LinkedHashMap<>();
        final Map<UUID, FortressSearch> search = new HashMap<>();
        final Map<NetherFortresses.Start, Boolean> caged = new HashMap<>();
        final Map<UUID, NetherFortresses.Start> standing = new HashMap<>();
        final Map<UUID, LobbyHints> hints = new HashMap<>();
        NetherFortresses fortresses = NetherFortresses.EMPTY;

        Script(ServerLevel nether) { this.nether = nether; }

        void put(TestClient client, ParticipantRole role, int charges) {
            players.put(client.id(), Participant.of(client.id(), client.name(), d -> {
                d.role = role; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1; d.revivalCharges = charges;
            }));
        }

        void reveal(FortressSite site) {
            fortresses = fortresses.withFortress(site.start(), new NetherFortresses.Fortress(site.anchor(), UUID.randomUUID(), 0, true));
        }

        LobbyHints hints(ServerPlayer player) { return hints.computeIfAbsent(player.getUUID(), id -> new LobbyHints()); }

        /** The standing line {@code player} is offered now, whatever outranks it. */
        Optional<String> line(ServerPlayer player) { return hints(player).offered(TotemFortressGuide.LINE, now()); }

        /** The one-shot line {@code player} would see now, once the bar is free of a wait. */
        Optional<String> cue(ServerPlayer player) {
            var arbiter = hints(player);
            // current() lets a waiting line in once uncovered; offered() then reads it.
            arbiter.current(now());
            return arbiter.offered(TotemFortressGuide.CUE, now());
        }

        /** One tick of the markers and the guide, as the round runtime runs them, after clearing every client's packets. */
        void step(MinecraftServer server, List<TestClient> clients) {
            clients.forEach(TestClient::clearPackets);
            FortressWaypoints.tick(server);
            TotemFortressGuide.tick(server);
        }

        static long now() { return System.nanoTime() / 1_000_000; }

        RoundSnapshot round() {
            return new RoundSnapshot(roundId, 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 0, 0,
                    new LinkedHashMap<>(players), false, false, null, new RoundCommons(Map.of(), 0, EndPortals.EMPTY, fortresses), false, List.of());
        }

        @Override public Optional<RoundSnapshot> view() { return Optional.of(round()); }
        @Override public boolean nether(ServerLevel level) { return level == nether; }

        @Override public FortressSearch search(ServerPlayer player) { return search.getOrDefault(player.getUUID(), FortressSearch.SEARCHING); }
        @Override public Optional<Boolean> caged(ServerLevel level, NetherFortresses.Start start) { return Optional.ofNullable(caged.get(start)); }
        @Override public Optional<NetherFortresses.Start> standingIn(ServerPlayer player) { return Optional.ofNullable(standing.get(player.getUUID())); }
    }
}
