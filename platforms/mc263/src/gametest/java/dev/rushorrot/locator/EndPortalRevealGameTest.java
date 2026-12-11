package dev.rushorrot.locator;

import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.endportal.EndPortalEntries;
import dev.rushorrot.gametest.TestArenas;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestTeardown;
import io.netty.buffer.Unpooled;
import java.util.*;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndPortalFrameBlock;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.waypoints.TrackedWaypoint;
import net.minecraft.world.waypoints.Waypoint;
import net.minecraft.world.waypoints.WaypointStyleAssets;

/**
 * 末地传送门公布 (docs/plan/末地传送门公布.md) over real blocks and outgoing packets: a human walking into a lit End portal
 * of the overworld is an entry naming the portal's centre, other ways into the End are not; the entry's chat goes to
 * the humans outside the End (with the delay) and the monsters (without), the entrant's line waits for its client to
 * load the End; an entrant leaving the End cancels the countdown; a revealed portal plays its opening sound and shows an
 * End-purple bowtie to the overworld's humans only, goes when the End empties and comes back once it has held a human
 * for the delay; the nearest of two portals is marked. The round is scripted through {@link EndPortalEntries.Access}
 * over the GameTest world's own overworld and End; one sequence, because entries and markers are configured once per
 * server.
 */
public final class EndPortalRevealGameTest {
    private static final String ANNOUNCED_TAIL = " 已进入末地，其使用的传送门位置将在 60 秒后公布";

    @GameTest(maxTicks = 1200)
    public void entriesAreToldAndRevealedPortalsAreMarked(GameTestHelper test) {
        if (RushOrRotProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var overworld = server.overworld();
        var nether = server.getLevel(Level.NETHER);
        var end = server.getLevel(Level.END);
        var script = new Script(overworld, end);
        EndPortalEntries.configure(server, script);
        EndPortalWaypoints.configure(server, script);
        TestTeardown.atEnd(test, () -> { EndPortalEntries.unconfigure(server); EndPortalWaypoints.unconfigure(server); });
        var clients = new ArrayList<TestClient>();
        TestTeardown.atEnd(test, () -> clients.forEach(TestClient::close));
        var frame = TestArenas.claim(test, overworld, TestArenas.Arena.Spec.box(-1, 5, -1, 5)
                .floor(TestArenas.Arena.Spec.DEFAULT_FLOOR_Y, null).height(7)).origin();
        var centre = frame.offset(2, 0, 2);
        var portal = new EndPortalPlace(centre.getX(), centre.getY(), centre.getZ());
        var origin = Vec3.atBottomCenterOf(frame);
        var entrant = join(clients, "HREndE", overworld, origin.add(2, 3, 2));
        var outside = join(clients, "HREndH", overworld, origin.add(100, 1, 2));
        var inside = join(clients, "HREndI", overworld, origin.add(-6, 1, 0));
        var monster = join(clients, "HREndM", overworld, origin.add(4, 1, -6));
        var away = join(clients, "HREndN", nether, new Vec3(.5, 128, .5));
        var rider = join(clients, "HREndR", overworld, origin.add(-6, 1, 6));
        var mount = new Entity[1];
        TestTeardown.atEnd(test, () -> {
            var player = rider.player();
            if (player != null) player.stopRiding();
            if (mount[0] != null) mount[0].discard();
        });
        long delay = EndPortalReveal.delayNanos(RulesConfig.defaults());

        test.startSequence().thenIdle(10).thenExecute(() -> {
            for (var c : List.of(entrant, outside, inside, away)) script.put(c, ParticipantRole.HUMAN_ACTIVE);
            script.put(monster, ParticipantRole.MONSTER_LOBBY);
            // A native portal: twelve frames, the last eye lights the nine portal blocks.
            light(overworld, frame);
            for (int x = 1; x <= 3; x++) for (int z = 1; z <= 3; z++) {
                var block = frame.offset(x, 0, z);
                test.assertTrue(overworld.getBlockState(block).is(Blocks.END_PORTAL), "The last eye lights " + block.toShortString());
                test.assertValueEqual(EndPortalEntries.place(overworld, block), portal, "Every block of the portal names its centre");
            }
            // Any other way into the End is no entry.
            move(inside.player(), end, new Vec3(.5, 100, .5));
            EndPortalEntries.tick(server);
            test.assertFalse(script.reported(inside.id()), "A teleport into the End is not an entry");
            // The entrant steps into the portal; the round takes no event yet.
            script.accepting = false;
            entrant.player().teleportTo(centre.getX() + .5, centre.getY() + .5, centre.getZ() + .5);
        }).thenWaitUntil(() -> test.assertTrue(entrant.player().level() == end, "The portal takes the entrant to the End"))
        .thenExecute(() -> {
            EndPortalEntries.tick(server);
            test.assertFalse(script.reported(entrant.id()), "Refused while the round takes no event");
            var present = EndPortalEntries.inEnd(server, script.round());
            test.assertTrue(present.contains(inside.id()) && !present.contains(entrant.id()),
                    "An entry not yet taken leaves its entrant out of the End's occupants: " + present);
            script.accepting = true;
            EndPortalEntries.tick(server);
            test.assertValueEqual(script.reports.get(entrant.id()), portal, "Reported once taken, naming the portal's centre");
            test.assertTrue(EndPortalEntries.inEnd(server, script.round()).contains(entrant.id()), "Then the entrant counts in the End");

            // Committed: a countdown starts and is told.
            clients.forEach(TestClient::clearPackets);
            var before = script.round();
            var entry = EndPortalReveal.enter(before, entrant.id(), portal);
            test.assertValueEqual(entry.kind(), EndPortalReveal.Kind.ANNOUNCED, "An unknown portal starts counting");
            script.portals = entry.next();
            EndPortalEntries.committed(server, entrant.id(), portal, before, script.round());
            for (var c : List.of(outside, away))
                test.assertValueEqual(chat(c, "已进入末地"), List.of(entrant.name() + ANNOUNCED_TAIL), "A human outside the End: " + c.name());
            test.assertValueEqual(chat(monster, "已进入末地"), List.of(entrant.name() + " 已进入末地"), "A monster: the first half");
            test.assertTrue(chat(inside, "已进入末地").isEmpty(), "Not a human already in the End");
            test.assertTrue(chat(entrant, "已进入末地").isEmpty(), "Not the entrant");
        }).thenWaitUntil(() -> {
            EndPortalEntries.tick(server);
            test.assertTrue(actionBars(entrant, "你使用的传送门位置将在 60 秒后暴露") == 1, "The entrant's line once its client loaded the End");
        }).thenExecute(() -> {
            // The entrant leaves the End: its countdown is cancelled, and nothing is ever shown.
            move(entrant.player(), overworld, origin.add(2, 3, 2));
            script.challenge = delay;
            script.portals = EndPortalReveal.tick(script.round(), EndPortalEntries.inEnd(server, script.round()));
            test.assertTrue(script.portals.portals().isEmpty(), "Every entrant left: the portal is unknown again");
            clients.forEach(TestClient::clearPackets);
            EndPortalWaypoints.tick(server);
            test.assertTrue(clients.stream().noneMatch(c -> !about(c).isEmpty()), "A cancelled portal is never marked");

            // A line owed to an entrant still loading is dropped once it leaves the End.
            entrant.withhold(TestClient.Reply.REPORT_LOADED);
            move(entrant.player(), end, new Vec3(.5, 100, .5));
            var counting = script.with(new EndPortals(Map.of(portal, EndPortals.Portal.counting(0, inside.id())), OptionalLong.of(0)));
            test.assertValueEqual(EndPortalReveal.enter(counting, entrant.id(), portal).kind(), EndPortalReveal.Kind.PENDING,
                    "Entering a portal counting down");
            EndPortalEntries.committed(server, entrant.id(), portal, counting, counting);
            EndPortalEntries.tick(server);
            EndPortalEntries.tick(server);
            move(entrant.player(), overworld, origin.add(2, 3, 2));
            entrant.resume(TestClient.Reply.REPORT_LOADED);
        }).thenIdle(5).thenExecute(() -> {
            EndPortalEntries.tick(server);
            test.assertTrue(actionBars(entrant, "这扇传送门的位置将在 1 秒后暴露") == 0, "Left before loading: the line is dropped");

            // Revealed: the opening sound for the overworld's humans, then the bowtie.
            clients.forEach(TestClient::clearPackets);
            var before = script.with(new EndPortals(Map.of(portal, EndPortals.Portal.counting(0, entrant.id())), OptionalLong.of(0)));
            script.portals = new EndPortals(Map.of(portal, new EndPortals.Portal(true, 0, Set.of())), OptionalLong.of(0));
            EndPortalWaypoints.committed(server, before, script.round());
            EndPortalWaypoints.tick(server);
            for (var c : List.of(outside, entrant))
                test.assertValueEqual(sounds(c), List.of(centre), "The portal's opening sound, once, from its centre, for " + c.name());
            for (var c : List.of(monster, away, inside)) test.assertTrue(sounds(c).isEmpty(), "No sound for " + c.name());
            for (var c : List.of(outside, entrant)) {
                var sent = last(c).orElseThrow(() -> new IllegalStateException("No End portal marker for " + c.name()));
                test.assertTrue(isTrack(sent) && purpleBowtie(sent.waypoint().icon()), "An End-purple bowtie for " + c.name());
                test.assertValueEqual(actionBars(c, "末地传送门位置已出现在你的定位栏"), 1L, "Told the marker appeared: " + c.name());
            }
            test.assertTrue(purpleTerm(entrant), "Only the words 末地传送门 are End-purple on the action bar");
            test.assertTrue(about(outside).size() == 1 && Vec3.atCenterOf(point(last(outside).orElseThrow().waypoint())).distanceTo(outside.player().getEyePosition()) < 64,
                    "Far off, a point near enough for a bowtie");
            for (var c : List.of(monster, away, inside)) test.assertTrue(about(c).isEmpty(), "No marker for " + c.name());

            // The End empties: every marker goes at once.
            clients.forEach(TestClient::clearPackets);
            move(inside.player(), overworld, origin.add(-6, 1, 0));
            EndPortalWaypoints.tick(server);
            for (var c : List.of(outside, entrant)) test.assertTrue(saw(c, "UNTRACK"), "The End emptied: removed for " + c.name());
            // A human is back in the End: shown again only once it has held one for the delay.
            script.portals = new EndPortals(script.portals.portals(), OptionalLong.empty());
            move(inside.player(), end, new Vec3(.5, 100, .5));
            script.portals = new EndPortals(script.portals.portals(), OptionalLong.of(script.challenge));
            clients.forEach(TestClient::clearPackets);
            EndPortalWaypoints.tick(server);
            test.assertTrue(about(outside).isEmpty(), "Not before the End has held a human for the delay");
            script.challenge += delay;
            EndPortalWaypoints.tick(server);
            test.assertTrue(last(outside).filter(EndPortalRevealGameTest::isTrack).isPresent(), "Shown again after the delay");
            test.assertValueEqual(actionBars(outside, "末地传送门位置已出现在你的定位栏"), 1L, "Told again it appeared");

            // A second portal revealed near the outside human, more than the margin nearer: the marker moves, and says so.
            clients.forEach(TestClient::clearPackets);
            var near = BlockPos.containing(outside.player().position()).offset(8, 0, 0);
            var second = new EndPortalPlace(near.getX(), near.getY(), near.getZ());
            var portals = new HashMap<>(script.portals.portals());
            portals.put(second, new EndPortals.Portal(true, script.challenge, Set.of()));
            var beforeSecond = script.round();
            script.portals = new EndPortals(portals, script.portals.occupiedSince());
            EndPortalWaypoints.committed(server, beforeSecond, script.round());
            EndPortalWaypoints.tick(server);
            test.assertValueEqual(sounds(outside), List.of(near), "The marker moves to the new portal: its sound, from it");
            test.assertTrue(sounds(entrant).isEmpty(), "The marker stays on the first portal: no sound from the far new one");
            test.assertTrue(last(outside).filter(p -> isTrack(p) && point(p.waypoint()).equals(near)).isPresent(), "Moved to the nearer portal");
            test.assertValueEqual(actionBars(outside, "定位栏上出现了更近的末地传送门"), 1L, "Told a nearer one appeared");
            test.assertTrue(actionBars(outside, "末地传送门位置已出现在你的定位栏") == 0, "Not that it appeared: the bar held one");
            test.assertTrue(about(entrant).isEmpty() && actionBars(entrant, "定位栏上出现了更近的末地传送门") == 0,
                    "The entrant beside the first portal keeps it, untold");
            // Walking to the first portal moves the marker back silently.
            clients.forEach(TestClient::clearPackets);
            outside.player().teleportTo(centre.getX() + .5, centre.getY() + 1, centre.getZ() + 8.5);
            EndPortalWaypoints.tick(server);
            test.assertTrue(last(outside).filter(p -> isTrack(p) && point(p.waypoint()).equals(centre)).isPresent(), "Back to the first portal");
            test.assertTrue(outside.packets(ClientboundSetActionBarTextPacket.class).isEmpty(), "A walk moves it without a word");

            // The round ends: every marker goes.
            clients.forEach(TestClient::clearPackets);
            script.live = false;
            EndPortalWaypoints.tick(server);
            for (var c : List.of(outside, entrant)) test.assertTrue(saw(c, "UNTRACK"), "The round's end removes it for " + c.name());

            // A player riding through the portal enters too, carried along with its mount.
            var pig = EntityTypes.PIG.create(overworld, EntitySpawnReason.COMMAND);
            test.assertTrue(pig != null, "A mount");
            pig.setNoAi(true);
            pig.setNoGravity(true);
            pig.snapTo(new Vec3(centre.getX() + .5, centre.getY() + .5, centre.getZ() + .5));
            overworld.addFreshEntity(pig);
            mount[0] = pig;
            test.assertTrue(rider.player().startRiding(pig, true, false), "The rider mounts");
        }).thenWaitUntil(() -> test.assertTrue(rider.player().level() == end, "The mount carries its rider to the End"))
        .thenExecute(() -> {
            EndPortalEntries.tick(server);
            test.assertValueEqual(script.reports.get(rider.id()), portal, "A rider's entry names the portal too");
        }).thenSucceed();
    }

    private static TestClient join(List<TestClient> clients, String name, ServerLevel level, Vec3 at) {
        var client = TestClient.named(level.getServer(), name).viewDistance(4);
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

    /** Twelve frames around {@code frame}'s 3 × 3 middle, eleven with an eye; the twelfth eye goes in as a player puts it. */
    private static void light(ServerLevel level, BlockPos frame) {
        for (int i = 1; i <= 3; i++) {
            frameAt(level, frame.offset(i, 0, 0), Direction.SOUTH, i != 1);
            frameAt(level, frame.offset(i, 0, 4), Direction.NORTH, true);
            frameAt(level, frame.offset(0, 0, i), Direction.EAST, true);
            frameAt(level, frame.offset(4, 0, i), Direction.WEST, true);
        }
        var eye = new ItemStack(Items.ENDER_EYE);
        var clicked = frame.offset(1, 0, 0);
        eye.getItem().useOn(new UseOnContext(level, null, InteractionHand.MAIN_HAND, eye,
                new BlockHitResult(Vec3.atCenterOf(clicked), Direction.UP, clicked, false)) {
            @Override public Direction getHorizontalDirection() { return Direction.NORTH; }
        });
    }

    private static void frameAt(ServerLevel level, BlockPos pos, Direction facing, boolean eye) {
        level.setBlockAndUpdate(pos, Blocks.END_PORTAL_FRAME.defaultBlockState()
                .setValue(EndPortalFrameBlock.FACING, facing).setValue(EndPortalFrameBlock.HAS_EYE, eye));
    }

    /** Where the portal-opening sounds sent to {@code client} came from. */
    private static List<BlockPos> sounds(TestClient client) {
        return client.packets(ClientboundLevelEventPacket.class).stream()
                .filter(packet -> packet.getType() == 1038 && packet.isGlobalEvent()).map(ClientboundLevelEventPacket::getPos).toList();
    }

    private static List<String> chat(TestClient client, String containing) {
        return client.packets(ClientboundSystemChatPacket.class).stream().filter(packet -> !packet.overlay())
                .map(packet -> packet.content().getString()).filter(text -> text.contains(containing)).toList();
    }

    private static long actionBars(TestClient client, String text) {
        return client.packets(ClientboundSetActionBarTextPacket.class).stream()
                .filter(packet -> packet.text().getString().equals(text)).count();
    }

    /** The "appeared" line's 末地传送门 is End-purple, and nothing else of it. */
    private static boolean purpleTerm(TestClient client) {
        var purple = TextColor.fromRgb(MarkerColors.END_PURPLE);
        for (var packet : client.packets(ClientboundSetActionBarTextPacket.class)) {
            var parts = packet.text().getSiblings();
            if (!packet.text().getString().equals("末地传送门位置已出现在你的定位栏")) continue;
            return parts.stream().allMatch(part -> part.getString().equals("末地传送门")
                    == purple.equals(part.getStyle().getColor()))
                    && parts.stream().map(Component::getString).anyMatch("末地传送门"::equals);
        }
        return false;
    }

    private static List<ClientboundTrackedWaypointPacket> about(TestClient client) {
        return client.packets(ClientboundTrackedWaypointPacket.class).stream()
                .filter(packet -> packet.waypoint().id().left().filter(EndPortalWaypoints.id()::equals).isPresent()).toList();
    }

    private static Optional<ClientboundTrackedWaypointPacket> last(TestClient client) {
        var packets = about(client);
        return packets.isEmpty() ? Optional.empty() : Optional.of(packets.getLast());
    }

    private static boolean saw(TestClient client, String operation) {
        return about(client).stream().anyMatch(packet -> String.valueOf(packet.operation()).equals(operation));
    }

    private static boolean isTrack(ClientboundTrackedWaypointPacket packet) { return String.valueOf(packet.operation()).equals("TRACK"); }

    private static boolean purpleBowtie(Waypoint.Icon icon) {
        return icon.style.equals(WaypointStyleAssets.BOWTIE) && icon.color.filter(c -> (c & 0xFFFFFF) == MarkerColors.END_PURPLE).isPresent();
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

    /** The live round over the GameTest world's overworld and End, and the entries reported to it. */
    private static final class Script implements EndPortalEntries.Access {
        final UUID roundId = UUID.randomUUID();
        final ServerLevel overworld;
        final ServerLevel end;
        final Map<UUID, Participant> players = new LinkedHashMap<>();
        final Map<UUID, EndPortalPlace> reports = new HashMap<>();
        EndPortals portals = EndPortals.EMPTY;
        long challenge;
        boolean live = true;
        boolean accepting = true;

        Script(ServerLevel overworld, ServerLevel end) { this.overworld = overworld; this.end = end; }

        void put(TestClient client, ParticipantRole role) {
            players.put(client.id(), new Participant(client.id(), client.name(), role, true, false, 0, 0, 1, 0,
                    MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false));
        }

        boolean reported(UUID player) { return reports.containsKey(player); }

        RoundSnapshot round() { return with(portals); }

        RoundSnapshot with(EndPortals state) {
            return new RoundSnapshot(roundId, 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, challenge, 0,
                    new LinkedHashMap<>(players), false, false, null, new RoundCommons(Map.of(), 0, state), false, List.of());
        }

        @Override public Optional<RoundSnapshot> view() { return live ? Optional.of(round()) : Optional.empty(); }
        @Override public boolean overworld(ServerLevel level) { return level == overworld; }
        @Override public boolean end(ServerLevel level) { return level == end; }
        @Override public boolean report(ServerPlayer player, EndPortalPlace place) {
            if (!accepting) return false;
            reports.put(player.getUUID(), place);
            return true;
        }
    }
}
