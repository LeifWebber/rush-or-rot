package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.Seat;
import dev.rushorrot.core.lobby.plan.Zone;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.lobby.HumanEntry;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.protection.ProtectionRuntime;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Issue #160 on the production camp: an assembly of seats alone (two cushions, a boat for two and a bed), swapped into
 * the live plan, prepares, cancels, starts, joins mid-round and pulls players over real packets; a full assembly says
 * so, and a fallen player (a monster in this hardcore round) may neither sit nor lie down on it.
 */
public final class AssemblySeatGameTest {
    @GameTest(maxTicks = 60000)
    public void seatsAloneMakeAnAssembly(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.ASSEMBLY_SEATS)) { test.succeed(); return; }
        var f = new Fixture(test);
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                        && RoundRuntime.sessionState(f.server).filter(state -> state == RoundSession.State.OPEN).isPresent(), "Camp ready"))
                .thenExecute(f::bind);
        for (var peer : f.peers()) peer.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle(), "Round adapters ready"))
                .thenExecute(() -> {
                    f.setUp();
                    test.assertFalse(f.world().safeLanding(dev.rushorrot.core.lobby.plan.Landing.RESTORE_READY), "A seats-only assembly has no zone to land in");
                    f.respawn = f.b.player.getRespawnConfig();
                    // A row of cushions a block apart, as a meeting room has them: each one its own seat.
                    f.swap(f.rowSeats());
                    f.a.walkTo(f.rowSpot.south()); f.b.walkTo(f.rowSpot.south());
                })
                .thenWaitUntil(() -> f.await(f.a.arrived() && f.b.arrived(), "A and B beside the row of cushions"))
                .thenExecute(() -> {
                    var world = f.world();
                    var seats = f.rowSeats();
                    for (int i = 0; i < f.row.size(); i++)
                        test.assertValueEqual(world.seat(f.row.get(i), LobbyFunction.ASSEMBLY), java.util.Optional.<Seat>of(seats.get(i)), "Cushion " + i + " is its own seat");
                    f.a.interact(f.row.get(1));
                    test.assertTrue(f.a.player.getVehicle() == f.row.get(1), "A sits on the middle cushion");
                    test.assertValueEqual(world.seatOf(f.a.player, LobbyFunction.ASSEMBLY), java.util.Optional.<Seat>of(seats.get(1)), "Sitting on the middle one counts as the middle one");
                    test.assertValueEqual(List.of(world.occupants(LobbyFunction.ASSEMBLY, seats.get(0)), world.occupants(LobbyFunction.ASSEMBLY, seats.get(1)),
                            world.occupants(LobbyFunction.ASSEMBLY, seats.get(2))), List.of(0, 1, 0), "Only the middle one is taken");
                    // The first cushion's entity goes: its seat has nobody's entity, the others are as they were.
                    f.row.getFirst().discard();
                    test.assertTrue(world.seatEntity(LobbyFunction.ASSEMBLY, (Seat.Ride) seats.get(0)).isEmpty(), "The neighbour does not stand in for the missing cushion");
                    test.assertValueEqual(world.seatOf(f.a.player, LobbyFunction.ASSEMBLY), java.util.Optional.<Seat>of(seats.get(1)), "A still sits on the middle one");
                    f.b.interact(f.row.get(2));
                    test.assertValueEqual(world.seatOf(f.b.player, LobbyFunction.ASSEMBLY), java.util.Optional.<Seat>of(seats.get(2)), "B sits on the last one");
                    test.assertValueEqual(world.seatCount(LobbyFunction.ASSEMBLY), new LobbyWorld.SeatCount(3, 3), "Two seated and the missing one counted as taken");
                })
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.ready(f.b) && f.idle(), "Each cushion of the row prepares its own rider"))
                .thenExecute(() -> {
                    // Seated at the assembly, a player is nowhere else, even where its seat reaches over the altar's pads.
                    var cushion = f.row.get(1).blockPosition();
                    var pads = new EnumMap<LobbyFunction, List<Zone>>(LobbyFunction.class);
                    pads.putAll(f.world().plan().zones());
                    pads.put(LobbyFunction.ALTAR_PAD, List.of(Zone.box(new dev.rushorrot.core.lobby.plan.Cell(cushion.getX() - 1, cushion.getY() - 1, cushion.getZ() - 1), 3, 3, 3)));
                    var live = f.world().plan();
                    f.set(new LobbyPlan(live.bounds(), live.triggers(), live.models(), live.points(), pads, live.altarLights(), live.texts(), live.seats()));
                    test.assertTrue(f.world().presence(f.a.player, LobbyFunction.ASSEMBLY, false).orElse(null) instanceof dev.rushorrot.core.lobby.plan.Presence.OnSeat,
                            "A is at the assembly on its seat");
                    test.assertTrue(f.world().presence(f.a.player, LobbyFunction.ALTAR_PAD, true).isEmpty(), "and not at the altar its seat stands in");
                    f.set(live);
                    for (var peer : List.of(f.a, f.b)) peer.sneak(true);
                })
                .thenWaitUntil(() -> f.await(!f.a.player.isPassenger() && !f.b.player.isPassenger(), "A and B get up from the row"))
                .thenExecute(() -> { for (var peer : List.of(f.a, f.b)) peer.sneak(false); })
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && !f.ready(f.a) && !f.ready(f.b) && f.idle(), "Standing up from the row cancels"))
                .thenExecute(() -> {
                    for (var cushion : f.row) cushion.discard();
                    f.swap(f.seats());
                    f.a.walkTo(f.cushion1Spot.south()); f.b.walkTo(f.bedSpot.south());
                })
                .thenWaitUntil(() -> f.await(f.a.arrived() && f.b.arrived(), "A and B beside their seats"))
                .thenExecute(() -> {
                    f.a.interact(f.cushion1);
                    f.b.useBed(f.bedSpot);
                    test.assertTrue(f.a.player.getVehicle() == f.cushion1, "A sits on an assembly cushion");
                    test.assertTrue(f.b.player.isSleeping(), "B lies down at noon in an assembly bed");
                    test.assertTrue(Objects.equals(f.respawn, f.b.player.getRespawnConfig()), "The assembly's bed sets no respawn point");
                })
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.ready(f.b) && f.round().phase() == RoundPhase.COUNTDOWN && f.idle(), "Sitting and lying prepare"))
                .thenWaitUntil(() -> f.await(f.hint(f.a).equals("已准备 · 潜行起身会取消准备") && f.hint(f.b).equals("已准备 · 点击“离开床”会取消准备"),
                        "Each seat tells how to get up"))
                .thenExecute(() -> {
                    f.cancels.clear();
                    f.a.interact(f.cushion2);
                    test.assertTrue(f.a.player.getVehicle() == f.cushion2 && !f.cushion1.isVehicle(), "A moves straight to the other cushion");
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    test.assertTrue(f.ready(f.a) && !f.cancels.contains(f.a.profile.id()), "Changing seats keeps A ready");
                    f.b.player.connection.handlePlayerCommand(new ServerboundPlayerCommandPacket(f.b.player, ServerboundPlayerCommandPacket.Action.STOP_SLEEPING));
                    test.assertTrue(!f.b.player.isSleeping(), "B gets up");
                    f.b.walkTo(f.boatSpot.south()); f.c.walkTo(f.boatSpot.south());
                })
                .thenWaitUntil(() -> f.await(f.b.arrived() && f.c.arrived(), "B and C beside the boat"))
                .thenExecute(() -> {
                    f.b.interact(f.boat); f.c.interact(f.boat);
                    test.assertTrue(f.b.player.getVehicle() == f.boat && f.c.player.getVehicle() == f.boat, "Both sit in the boat");
                })
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.ready(f.b) && f.ready(f.c) && f.idle(), "Both boat passengers are ready"))
                .thenExecute(() -> {
                    // The cushion A left and the bed B left are no longer seats: three of three taken.
                    f.swap(List.of(f.ride(f.cushion2, 1), f.ride(f.boat, 2)));
                    f.d.walkTo(f.boatSpot.south());
                })
                .thenWaitUntil(() -> f.await(f.d.arrived(), "D beside the full boat"))
                .thenExecute(() -> { f.d.client.clearPackets(); f.d.interact(f.boat); test.assertTrue(!f.d.player.isPassenger(), "A full boat takes nobody else"); })
                .thenWaitUntil(() -> f.await(f.d.actionBar("席位已满（已就座 3 / 共 3 席）"), "A full assembly says so"))
                .thenExecute(() -> {
                    f.swap(f.seats());
                    for (var peer : List.of(f.a, f.b, f.c)) peer.sneak(true);
                })
                .thenWaitUntil(() -> f.await(!f.a.player.isPassenger() && !f.b.player.isPassenger() && !f.c.player.isPassenger(), "Everyone gets up"))
                .thenExecute(() -> { for (var peer : List.of(f.a, f.b, f.c)) peer.sneak(false); })
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && !f.ready(f.a) && !f.ready(f.b) && !f.ready(f.c) && f.idle(),
                        "Nobody seated cancels the countdown"))
                .thenExecute(() -> { f.a.walkTo(f.cushion1Spot.south()); f.b.walkTo(f.bedSpot.south()); })
                .thenWaitUntil(() -> f.await(f.a.arrived() && f.b.arrived(), "A and B back at their seats"))
                .thenExecute(() -> { f.a.interact(f.cushion1); f.b.useBed(f.bedSpot); })
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.ready(f.b) && f.round().phase() == RoundPhase.COUNTDOWN && f.idle(), "Seated again, ready again"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && !PlayerProfiles.isLocked(f.a.player)
                        && !PlayerProfiles.isLocked(f.b.player) && f.idle(), "The seated start the round"))
                .thenExecute(() -> {
                    for (var peer : List.of(f.a, f.b))
                        test.assertTrue(!LobbyWorld.isLobby(peer.player.level()) && !peer.player.isPassenger() && !peer.player.isSleeping(), "Admitted standing");
                    test.assertTrue(!f.cushion1.isVehicle() && !f.lobby.getBlockState(f.bedSpot.north()).getValue(AbstractBedBlock.OCCUPIED), "The seats are free again");
                    f.c.walkTo(f.cushion1Spot.south()); f.d.walkTo(f.cushion2Spot.south());
                })
                .thenWaitUntil(() -> f.await(f.c.arrived() && f.d.arrived(), "C and D beside the cushions"))
                .thenExecute(() -> { f.c.interact(f.cushion1); f.d.interact(f.cushion2); })
                .thenIdle(20)
                .thenExecute(() -> {
                    test.assertTrue(HumanEntry.guiding(f.c.player) && HumanEntry.guiding(f.d.player), "Sitting mid-round starts the join");
                    test.assertValueEqual(f.hint(f.c), "继续坐着 · 潜行起身取消", "The join tells how to cancel from a seat");
                    f.d.sneak(true);
                })
                .thenWaitUntil(() -> f.await(!f.d.player.isPassenger(), "D gets up"))
                .thenExecute(() -> f.d.sneak(false))
                .thenIdle(2)
                .thenExecute(() -> test.assertFalse(HumanEntry.guiding(f.d.player), "Getting up cancels the join"))
                .thenWaitUntil(() -> f.await(!PlayerProfiles.isLocked(f.c.player) && f.life(f.c) == 1 && f.idle(), "Four seated seconds join mid-round"))
                .thenExecute(() -> {
                    test.assertTrue(PlayerProfiles.isLocked(f.d.player) && f.life(f.d) == 0, "D, who got up, did not join");
                    test.assertTrue(!f.c.player.isPassenger() && !LobbyWorld.isLobby(f.c.player.level()), "C joined standing");
                    test.assertTrue(HumanEntry.pull(f.d.player).isEmpty(), "The administrator pulls D into the assembly");
                    test.assertTrue(f.d.player.getVehicle() == f.cushion1, "Pulled onto the first free seat: " + f.d.player.getVehicle());
                })
                .thenWaitUntil(() -> f.await(!PlayerProfiles.isLocked(f.d.player) && f.life(f.d) == 1 && f.idle(), "The pulled player joins from the seat"))
                .thenExecute(() -> f.a.player.hurtServer(f.a.player.level(), f.a.player.damageSources().genericKill(), Float.MAX_VALUE))
                .thenWaitUntil(() -> {
                    f.a.player = f.server.getPlayerList().getPlayer(f.a.profile.id());
                    f.await(f.idle() && f.round().participants().get(f.a.profile.id()).role() == ParticipantRole.MONSTER_LOBBY
                            && PlayerProfiles.canMoveInLobby(f.a.player), "A falls and enters the monster camp");
                })
                .thenExecute(() -> f.a.walkTo(f.bedSpot.south()))
                .thenWaitUntil(() -> f.await(f.a.arrived(), "The monster beside the assembly's bed"))
                .thenExecute(() -> {
                    f.a.client.clearPackets();
                    f.a.useBed(f.bedSpot);
                    test.assertTrue(!f.a.player.isSleeping(), "A monster cannot lie in an assembly bed");
                })
                .thenWaitUntil(() -> f.await(f.a.actionBar("阵亡后不能从这里加入"), "The bed says why"))
                .thenExecute(() -> f.a.walkTo(f.cushion2Spot.south()))
                .thenWaitUntil(() -> f.await(f.a.arrived(), "The monster beside an assembly cushion"))
                .thenExecute(() -> {
                    f.a.interact(f.cushion2);
                    test.assertTrue(!f.a.player.isPassenger(), "A monster cannot sit on an assembly cushion");
                    f.oldRound = f.round().roundId();
                    f.session.admin().adminAbort("gametest", "席位换轮", reply -> { });
                })
                .thenWaitUntil(() -> {
                    f.clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(50));
                    f.b.player = f.server.getPlayerList().getPlayer(f.b.profile.id());
                    f.await(!f.round().roundId().equals(f.oldRound) && f.round().phase() == RoundPhase.WAITING && f.b.player != null
                            && LobbyWorld.isLobby(f.b.player.level()) && PlayerProfiles.canMoveInLobby(f.b.player) && f.idle(), "The next round opens with B in camp");
                })
                .thenExecute(() -> {
                    // A new round asks for a fresh intention, as it does of whoever stood in the circle: the rotation
                    // stood everyone up and put them on the camp landing, so nobody is ready until they sit down again.
                    test.assertTrue(!f.b.player.isPassenger() && !f.ready(f.b), "The next round starts with B standing and not ready");
                    test.assertTrue(f.b.player.startRiding(f.cushion1), "B sits on an assembly cushion");
                })
                .thenWaitUntil(() -> f.await(f.b.player.getVehicle() == f.cushion1 && f.ready(f.b) && f.idle(), "B is ready for the next round from the cushion"))
                .thenExecute(() -> {
                    f.restore();
                    for (var entity : List.of(f.cushion1, f.cushion2, f.boat)) entity.discard();
                    for (var peer : f.peers()) peer.disconnect();
                })
                .thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final AtomicLong clock = new AtomicLong(System.nanoTime());
        final Peer a, b, c, d;
        final Set<UUID> cancels = java.util.concurrent.ConcurrentHashMap.newKeySet();
        RoundSession session;
        ServerLevel lobby;
        LobbyPlan original;
        BlockPos cushion1Spot, cushion2Spot, boatSpot, bedSpot, rowSpot;
        Entity cushion1, cushion2, boat;
        /** Three cushions in a row, a block apart, northwards from {@link #rowSpot}. */
        final List<Entity> row = new ArrayList<>();
        UUID oldRound;
        ServerPlayer.RespawnConfig respawn;
        String lastStage;
        int stageStarted;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("SeatA"); b = new Peer("SeatB"); c = new Peer("SeatC"); d = new Peer("SeatD");
        }
        List<Peer> peers() { return List.of(a, b, c, d); }
        LobbyWorld world() { return LobbyWorld.open(server); }
        @SuppressWarnings("unchecked") <T> T service(String name) {
            try { var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true); return (T) ((Map<?, ?>) field.get(null)).get(server); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        /** The session runs on a clock only this fixture advances, so a countdown waits for the stages in between. */
        void bind() {
            session = service("SESSIONS");
            // From now, not from when the fixture was built: the engine has read the real clock since, and its own must never run behind that.
            clock.set(System.nanoTime());
            try {
                var last = RoundSession.class.getDeclaredField("lastCheckpointNanos"); last.setAccessible(true); last.set(session, clock.get());
                var ef = RoundSession.class.getDeclaredField("engine"); ef.setAccessible(true); var engine = ef.get(session);
                var boundary = dev.rushorrot.core.round.RoundEngine.class.getDeclaredField("boundary"); boundary.setAccessible(true); boundary.set(engine, clock.get());
                var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true); field.set(session, (MonotonicClock) clock::get);
                var listener = RoundSession.class.getDeclaredField("committedListener"); listener.setAccessible(true);
                @SuppressWarnings("unchecked") var committed = (java.util.function.BiConsumer<dev.rushorrot.core.round.RoundSnapshot, dev.rushorrot.core.round.RoundSnapshot>) listener.get(session);
                session.onCommitted((before, after) -> {
                    committed.accept(before, after);
                    for (var entry : before.participants().entrySet()) {
                        var next = after.participants().get(entry.getKey());
                        if (entry.getValue().ready() && next != null && !next.ready()) cancels.add(entry.getKey());
                    }
                });
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) {
                lastStage = stage; stageStarted = server.getTickCount();
                System.out.println("Assembly seat stage: " + stage);
            }
            if (!condition && server.getTickCount() - stageStarted > 5000) throw new IllegalStateException("Assembly seat stage timed out: " + stage
                    + "; " + RoundRuntime.status(server));
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }
        dev.rushorrot.core.round.RoundSnapshot round() { return session.snapshot().orElseThrow(); }
        boolean idle() { return !session.mutationPending(); }
        boolean ready(Peer peer) { var p = round().participants().get(peer.profile.id()); return p != null && p.ready(); }
        int life(Peer peer) { var p = round().participants().get(peer.profile.id()); return p == null ? 0 : p.lifeSequence(); }
        String hint(Peer peer) {
            HumanEntry.tick(server);
            var hints = LobbyInteractions.get(server).orElseThrow().hints(peer.player);
            hints.clear("notice");
            return hints.current(System.nanoTime() / 1_000_000).orElse("");
        }

        /**
         * Two cushions, a boat and a bed on free camp floor outside the assembly, all of the assembly's seats; the plan
         * loses its assembly zones, so the seats are all there is of it.
         */
        void setUp() {
            lobby = world().holdingLevel();
            test.assertTrue(ProtectionRuntime.protectedLevel(lobby), "The camp is sealed by its production protection");
            original = world().plan();
            Predicate<BlockPos> outside = pos -> !original.inZone(LobbyFunction.ASSEMBLY, pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5, true);
            var used = new ArrayList<BlockPos>();
            var central = BlockPos.containing(LobbyPlanFixtures.outsideAssembly(server));
            cushion1Spot = free(central, 10, used, outside, 1);
            cushion2Spot = free(cushion1Spot, 6, used, outside, 1);
            boatSpot = free(central, 10, used, outside, 1);
            bedSpot = free(central, 10, used, outside, 2);
            rowSpot = free(central, 12, used, outside, 3);
            ProtectionRuntime.ownedWrite(lobby, () -> ProtectionGameTest.placeBed(lobby, bedSpot, Direction.NORTH));
            cushion1 = seat(EntityTypes.CUSHION, cushion1Spot);
            cushion2 = seat(EntityTypes.CUSHION, cushion2Spot);
            boat = seat(EntityTypes.OAK_BOAT, boatSpot);
            for (int i = 0; i < 3; i++) row.add(seat(EntityTypes.CUSHION, rowSpot.north(i)));
            swap(seats());
        }
        List<Seat> seats() {
            return List.of(ride(cushion1, 1), ride(cushion2, 1), ride(boat, 2), new Seat.Bed(new dev.rushorrot.core.lobby.plan.Cell(bedSpot.getX(), bedSpot.getY(), bedSpot.getZ() - 1)));
        }
        /** The row's seats, recorded when the row was placed: one stays in the plan after its cushion is gone. */
        List<Seat> rowSeats() {
            if (rowRecorded == null) rowRecorded = row.stream().map(e -> ride(e, 1)).toList();
            return rowRecorded;
        }
        List<Seat> rowRecorded;
        Seat ride(Entity entity, int capacity) {
            return new Seat.Ride(new Point(entity.getX(), entity.getY(), entity.getZ(), entity.getYRot()), capacity);
        }
        /** The live plan, its assembly zones dropped and {@code seats} its assembly's seats. */
        void swap(List<Seat> seats) {
            var zones = new EnumMap<LobbyFunction, List<Zone>>(LobbyFunction.class);
            zones.putAll(original.zones()); zones.remove(LobbyFunction.ASSEMBLY);
            set(new LobbyPlan(original.bounds(), original.triggers(), original.models(), original.points(), zones,
                    original.altarLights(), original.texts(), Map.of()).withSeats(LobbyFunction.ASSEMBLY, seats));
        }
        void restore() { set(original); }
        void set(LobbyPlan plan) {
            try { var field = LobbyWorld.class.getDeclaredField("plan"); field.setAccessible(true); field.set(world(), plan); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        /** A seat entity of {@code type} on {@code cell}, tagged for the assembly as the workshop's wand would. */
        Entity seat(EntityType<?> type, BlockPos cell) {
            var entity = spawn(type, Vec3.atBottomCenterOf(cell));
            entity.addTag(MarkerTags.FUNCTION + LobbyFunction.ASSEMBLY.id());
            return entity;
        }
        /** The free cell nearest {@code around} where {@code cells} cells northwards (and the cell south) are standable, clear of {@code used}. */
        BlockPos free(BlockPos around, int radius, List<BlockPos> used, Predicate<BlockPos> where, int cells) {
            BlockPos best = null;
            for (int dy = -1; dy <= 1; dy++) for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                var pos = around.offset(dx, dy, dz);
                if (best != null && pos.distSqr(around) >= best.distSqr(around)) continue;
                boolean ok = standable(pos.south()) && used.stream().noneMatch(taken -> taken.distManhattan(pos.south()) < 2);
                for (int i = 0; i < cells && ok; i++) {
                    var cell = pos.north(i);
                    ok = standable(cell) && where.test(cell) && used.stream().noneMatch(taken -> taken.distManhattan(cell) < 3);
                }
                if (ok) best = pos;
            }
            if (best == null) throw new AssertionError("No free camp floor for a fixture near " + around);
            for (int i = 0; i < cells; i++) used.add(best.north(i));
            return best;
        }
        boolean standable(BlockPos cell) {
            return lobby.getBlockState(cell).isAir() && lobby.getBlockState(cell.above()).isAir()
                    && lobby.getBlockState(cell.below()).isFaceSturdy(lobby, cell.below(), Direction.UP);
        }
        <T extends Entity> T spawn(EntityType<T> type, Vec3 at) {
            var entity = Objects.requireNonNull(type.create(lobby, new net.minecraft.world.entity.EntitySpawnRequest(EntitySpawnReason.COMMAND, true)));
            entity.snapTo(at.x, at.y, at.z, 0, 0);
            if (!lobby.addFreshEntity(entity)) throw new IllegalStateException("Could not add " + entity);
            return entity;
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
            /** Teleports beside {@code cell}, as walking there would end; the client confirms on its next tick. */
            void walkTo(BlockPos cell) {
                destination = Vec3.atBottomCenterOf(cell);
                player.teleportTo(lobby, destination.x, destination.y, destination.z, Set.of(), 0, 0, true);
            }
            boolean arrived() {
                return player.position().distanceToSqr(destination) < .01 && client.position() != null && client.position().distanceToSqr(destination) < .01;
            }
            void useBed(BlockPos foot) {
                player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                        new BlockHitResult(Vec3.atCenterOf(foot), Direction.UP, foot, false), 0));
            }
            void interact(Entity target) {
                player.connection.handleInteract(new ServerboundInteractPacket(target.getId(), InteractionHand.MAIN_HAND, Vec3.ZERO, false));
            }
            void sneak(boolean down) {
                player.connection.handlePlayerInput(new ServerboundPlayerInputPacket(new Input(false, false, false, false, false, down, false)));
            }
            boolean actionBar(String text) {
                return client.packets(ClientboundSetActionBarTextPacket.class).stream().anyMatch(packet -> packet.text().getString().contains(text));
            }
            void disconnect() { client.disconnect(Component.literal("集结区席位回归")); }
        }
    }
}
