package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.lobby.CampErrand;
import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.lobby.CampErrands;
import dev.rushorrot.lobby.HumanEntry;
import dev.rushorrot.locator.ErrandWaypoints;
import dev.rushorrot.locator.MarkerColors;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.revival.RevivalTotems;
import dev.rushorrot.revival.TotemDrops;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * docs/plan/营地去处引导.md on the production camp, through a hardcore round. Before the start, whoever has not prepared is
 * pointed to the assembly all along, however often it has been near, until it prepares; a fallen human outside the
 * courtyard is pointed to the wall of quarries until it steps in; a fallen human holding a totem lands hearing the
 * altar and is pointed there in gold until it stands on the pad.
 */
public final class CampErrandGameTest {
    @GameTest(maxTicks = 60000)
    public void everyoneInCampIsPointedTheWayToItsErrand(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_ERRANDS)) { test.succeed(); return; }
        var f = new Fixture(test);
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                        && RoundRuntime.sessionState(f.server).filter(state -> state == RoundSession.State.OPEN).isPresent(), "Camp ready"))
                .thenExecute(f::bind);
        for (var peer : f.peers()) peer.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle(), "Round adapters ready"))
                .thenExecute(() -> {
                    f.setUp();
                    // A has been pointed there since it logged in: its marker went out then, so keep those packets.
                    f.a.walkTo(f.far);
                })
                .thenWaitUntil(() -> f.await(f.a.arrived() && f.errand(f.a).equals(Optional.of(CampErrand.ASSEMBLY))
                        && f.a.tracked(0x80FF20) && f.a.actionBar("前往 集结区 准备"), "Whoever has not prepared is pointed to the assembly"))
                .thenExecute(() -> { f.a.client.clearPackets(); f.a.walkTo(f.near); })
                .thenWaitUntil(() -> f.await(f.a.arrived(), "A comes near the assembly without stepping in"))
                .thenIdle(5)
                .thenExecute(() -> test.assertTrue(f.errand(f.a).equals(Optional.of(CampErrand.ASSEMBLY)), "Near the assembly is not in it"))
                .thenExecute(() -> f.a.walkTo(f.far))
                .thenWaitUntil(() -> f.await(f.a.arrived() && f.errand(f.a).equals(Optional.of(CampErrand.ASSEMBLY)) && f.a.actionBar("前往 集结区 准备"),
                        "Having been near, A is still called back"))
                // The marker stays on the bar all along: it was never taken off on the way there and back.
                .thenExecute(() -> test.assertFalse(f.a.untracked(), "A's assembly marker came off before A prepared"))
                .thenExecute(() -> test.assertTrue(HumanEntry.pull(f.b.player).isEmpty(), "B pulled into the assembly"))
                .thenWaitUntil(() -> f.await(f.ready(f.b) && f.round().phase() == RoundPhase.COUNTDOWN && f.idle(), "B prepares"))
                .thenWaitUntil(() -> f.await(f.errand(f.a).equals(Optional.of(CampErrand.ASSEMBLY)) && f.errand(f.b).isEmpty(),
                        "The countdown calls A, and B is there already"))
                .thenExecute(() -> {
                    test.assertTrue(HumanEntry.pull(f.a.player).isEmpty(), "A pulled into the assembly");
                    test.assertTrue(HumanEntry.pull(f.c.player).isEmpty(), "C pulled into the assembly");
                })
                .thenWaitUntil(() -> f.await(f.peers().stream().allMatch(f::ready) && f.idle(), "Everyone prepares"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && f.idle()
                        && f.peers().stream().noneMatch(peer -> PlayerProfiles.isLocked(peer.current())), "The round runs"))
                .thenExecute(() -> test.assertTrue(f.peers().stream().allMatch(peer -> f.errand(peer).isEmpty()), "Humans in the challenge have no errand"))
                .thenExecute(() -> {
                    // C falls beside A, so the totem its life releases lies where A stands.
                    var a = f.a.current();
                    f.c.current().teleportTo((ServerLevel) a.level(), a.getX() + 1, a.getY(), a.getZ(), Set.of(), 0, 0, true);
                    f.c.client.acknowledge();
                    f.deathLevel = (ServerLevel) a.level(); f.deathAt = a.position();
                })
                .thenIdle(2)
                .thenExecute(() -> f.kill(f.c))
                .thenWaitUntil(() -> f.await(f.inCamp(f.c), "C falls and enters the monster camp without a totem"))
                .thenExecute(() -> { f.c.client.clearPackets(); f.c.walkTo(f.far); })
                .thenWaitUntil(() -> f.await(f.c.arrived() && f.errand(f.c).equals(Optional.of(CampErrand.HUNT))
                        && f.c.tracked(0x40D8FF) && f.c.actionBar("前往 怪物庭院 追猎") && f.c.particles(ParticleTypes.SOUL_FIRE_FLAME),
                        "A camp monster outside the courtyard is pointed to the wall of quarries"))
                .thenExecute(() -> { f.c.client.clearPackets(); f.c.walkTo(f.courtyard); })
                .thenWaitUntil(() -> f.await(f.c.arrived() && f.errand(f.c).isEmpty() && f.c.untracked(), "In the courtyard the way ends"))
                .thenWaitUntil(() -> {
                    // A takes the totem C's life released, once its pickup delay has passed.
                    f.floorTotem().ifPresent(item -> TotemDrops.touch(f.a.current(), item));
                    f.await(f.participant(f.a).revivalCharges() == 1 && f.idle(), "A takes the floor totem");
                })
                .thenExecute(() -> { f.a.client.clearPackets(); f.kill(f.a); })
                .thenWaitUntil(() -> f.await(f.inCamp(f.a) && f.participant(f.a).revivalCharges() == 1, "A falls with its totem and enters the monster camp"))
                .thenWaitUntil(() -> f.await(f.errand(f.a).equals(Optional.of(CampErrand.ALTAR)) && f.a.tracked(MarkerColors.GOLD)
                        && f.a.particles(ParticleTypes.END_ROD), "A totem holder is pointed to the altar in gold"))
                .thenWaitUntil(() -> f.await(f.a.heard(), "A hears the altar once it has landed"))
                .thenExecute(() -> { f.a.client.clearPackets(); f.a.walkTo(BlockPos.containing(LobbyPlanFixtures.onAltar(f.server))); })
                .thenWaitUntil(() -> f.await(f.a.arrived() && f.errand(f.a).isEmpty() && f.a.untracked(), "On the altar the way ends"))
                .thenExecute(() -> { for (var peer : f.peers()) peer.disconnect(); })
                .thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final AtomicLong clock = new AtomicLong(System.nanoTime());
        final Peer a, b, c;
        RoundSession session;
        ServerLevel lobby;
        /** Camp floor outside the assembly and the courtyard, beyond the assembly's guide range; near it, within that range but outside it. */
        BlockPos far, near, courtyard;
        ServerLevel deathLevel;
        Vec3 deathAt;
        String lastStage;
        int stageStarted;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("ErrandA"); b = new Peer("ErrandB"); c = new Peer("ErrandC");
        }
        List<Peer> peers() { return List.of(a, b, c); }
        LobbyWorld world() { return LobbyWorld.open(server); }
        @SuppressWarnings("unchecked") <T> T service(String name) {
            try { var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true); return (T) ((Map<?, ?>) field.get(null)).get(server); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        /** The session runs on a clock only this fixture advances, so the countdown waits for it. */
        void bind() {
            session = service("SESSIONS");
            clock.set(System.nanoTime());
            try {
                var last = RoundSession.class.getDeclaredField("lastCheckpointNanos"); last.setAccessible(true); last.set(session, clock.get());
                var ef = RoundSession.class.getDeclaredField("engine"); ef.setAccessible(true); var engine = ef.get(session);
                var boundary = dev.rushorrot.core.round.RoundEngine.class.getDeclaredField("boundary"); boundary.setAccessible(true); boundary.set(engine, clock.get());
                var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true); field.set(session, (MonotonicClock) clock::get);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) {
                lastStage = stage; stageStarted = server.getTickCount();
                System.out.println("Camp errand stage: " + stage);
            }
            if (!condition && server.getTickCount() - stageStarted > 6000) throw new IllegalStateException("Camp errand stage timed out: " + stage
                    + "; " + RoundRuntime.status(server) + "; " + peers().stream().map(this::describe).toList());
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }
        dev.rushorrot.core.round.RoundSnapshot round() { return session.snapshot().orElseThrow(); }
        boolean idle() { return !session.mutationPending(); }
        Participant participant(Peer peer) { return round().participants().get(peer.profile.id()); }
        boolean ready(Peer peer) { var p = participant(peer); return p != null && p.ready(); }
        Optional<CampErrand> errand(Peer peer) { return CampErrands.errand(peer.current()); }
        void kill(Peer peer) {
            var player = peer.current();
            test.assertTrue(player.hurtServer((ServerLevel) player.level(), player.damageSources().genericKill(), Float.MAX_VALUE), "Native lethal damage accepted");
        }
        /** A monster of the round whose camp body may move. */
        boolean inCamp(Peer peer) {
            var p = participant(peer); var body = peer.current();
            return idle() && p != null && p.role() == ParticipantRole.MONSTER_LOBBY && body != null && body.isAlive()
                    && LobbyWorld.isLobby(body.level()) && PlayerProfiles.canMoveInLobby(body);
        }
        Optional<ItemEntity> floorTotem() {
            return deathLevel.getEntitiesOfClass(ItemEntity.class, new AABB(BlockPos.containing(deathAt)).inflate(8),
                    item -> RevivalTotems.is(item.getItem())).stream().findFirst();
        }
        String describe(Peer peer) {
            var player = peer.player;
            if (player == null) return "?";
            return player.getScoreboardName() + "{lobby=" + LobbyWorld.isLobby(player.level()) + ", at=" + player.blockPosition()
                    + ", errand=" + CampErrands.errand(player) + "}";
        }

        /** The camp floor the test walks between, found on the installed camp so no camp coordinates are hardcoded. */
        void setUp() {
            lobby = world().holdingLevel();
            var plan = world().plan();
            var circle = LobbyPlanFixtures.inAssembly(server);
            Predicate<BlockPos> outside = pos -> !in(plan, LobbyFunction.ASSEMBLY, pos) && !in(plan, LobbyFunction.COURTYARD, pos)
                    && !in(plan, LobbyFunction.ALTAR_PAD, pos);
            // The assembly guide range, HumanEntry.GUIDE_RANGE_SQR.
            double range = 12;
            var central = BlockPos.containing(LobbyPlanFixtures.outsideAssembly(server));
            far = nearest(central, 48, outside.and(pos -> Vec3.atBottomCenterOf(pos).distanceTo(circle) > range + 4));
            near = nearest(BlockPos.containing(circle), 12, outside.and(pos -> Vec3.atBottomCenterOf(pos).distanceTo(circle) < range - 2));
            courtyard = BlockPos.containing(LobbyPlanFixtures.landing(server, Landing.MONSTER));
            test.assertTrue(in(plan, LobbyFunction.COURTYARD, courtyard), "The camp's courtyard landing stands in its courtyard");
        }
        boolean in(LobbyPlan plan, LobbyFunction function, BlockPos pos) {
            return plan.inZone(function, pos.getX() + .5, pos.getY(), pos.getZ() + .5, false);
        }
        /** The standable cell nearest {@code around} that {@code where} accepts. */
        BlockPos nearest(BlockPos around, int radius, Predicate<BlockPos> where) {
            BlockPos best = null;
            for (int dy = -3; dy <= 3; dy++) for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                var pos = around.offset(dx, dy, dz);
                if (best != null && pos.distSqr(around) >= best.distSqr(around)) continue;
                if (standable(pos) && where.test(pos)) best = pos;
            }
            if (best == null) throw new AssertionError("No camp floor for the fixture near " + around);
            return best;
        }
        boolean standable(BlockPos cell) {
            return lobby.getBlockState(cell).isAir() && lobby.getBlockState(cell.above()).isAir()
                    && lobby.getBlockState(cell.below()).isFaceSturdy(lobby, cell.below(), Direction.UP);
        }

        final class Peer {
            final GameProfile profile;
            final TestClient client;
            ServerPlayer player;
            Vec3 destination;
            Peer(String name) { profile = new GameProfile(UUID.randomUUID(), name); client = new TestClient(server, profile); }
            void login(GameTestSequence sequence) {
                sequence.thenExecute(client::beginLogin)
                        .thenWaitUntil(() -> await(client.finishLogin(), "Native login data loaded"))
                        .thenExecute(() -> { player = client.player(); client.acknowledge(); })
                        .thenWaitUntil(() -> await(PlayerProfiles.canMoveInLobby(player), "Profile verification opens camp movement"));
            }
            /** The live body: a death replaces it. */
            ServerPlayer current() {
                var live = server.getPlayerList().getPlayer(profile.id());
                if (live != null) player = live;
                return player;
            }
            /** Teleports onto {@code cell}, as walking there would end; the client confirms on its next tick. */
            void walkTo(BlockPos cell) {
                destination = Vec3.atBottomCenterOf(cell);
                current().teleportTo(lobby, destination.x, destination.y, destination.z, Set.of(), 0, 0, true);
            }
            boolean arrived() {
                return player.position().distanceToSqr(destination) < .01 && client.position() != null && client.position().distanceToSqr(destination) < .01;
            }
            private List<ClientboundTrackedWaypointPacket> waypoints() {
                return client.packets(ClientboundTrackedWaypointPacket.class).stream()
                        .filter(packet -> packet.waypoint().id().left().filter(ErrandWaypoints.id()::equals).isPresent()).toList();
            }
            /** Whether the errand marker was put on the bar in {@code color}. */
            boolean tracked(int color) {
                return waypoints().stream().anyMatch(packet -> "TRACK".equals(String.valueOf(packet.operation()))
                        && packet.waypoint().icon().color.filter(c -> c == color).isPresent());
            }
            boolean untracked() {
                return waypoints().stream().anyMatch(packet -> "UNTRACK".equals(String.valueOf(packet.operation())));
            }
            boolean particles(net.minecraft.core.particles.ParticleType<?> type) {
                return client.packets(ClientboundLevelParticlesPacket.class).stream().anyMatch(packet -> packet.particle().getType() == type);
            }
            /** Whether the altar's beacon was heard from the altar itself, far louder than 1 only when far away. */
            boolean heard() {
                var altar = CampErrands.altarBase(world().plan(), current().position()).map(LobbyWorld::position).orElseThrow();
                return client.packets(ClientboundSoundPacket.class).stream().anyMatch(packet -> packet.getSound().value() == SoundEvents.BEACON_ACTIVATE
                        && new Vec3(packet.getX(), packet.getY(), packet.getZ()).distanceTo(altar) < .5);
            }
            boolean actionBar(String text) {
                return client.packets(ClientboundSetActionBarTextPacket.class).stream().anyMatch(packet -> packet.text().getString().contains(text));
            }
            void disconnect() { client.disconnect(Component.literal("营地去处回归")); }
        }
    }
}
