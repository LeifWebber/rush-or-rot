package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.protection.ProtectionRuntime;
import dev.rushorrot.protection.SeatAccess;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyDimension;
import dev.rushorrot.world.LobbyWorld;
import java.util.ArrayList;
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
import net.minecraft.core.PositionAndRotation;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.attribute.BedRule;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Issue #159 on the production camp: beds and seats of the live camp over real packets, through the camp's own
 * protection and isolation guards, and every way out of the camp standing the player up first.
 */
public final class CampSeatGameTest {
    private static final String REFUSAL = "营地测试：这张床留给别人";

    @GameTest(maxTicks = 60000)
    public void campBedsAndSeatsOverRealPacketsAndEveryWayOutStandsUp(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_SEATS)) { test.succeed(); return; }
        var f = new Fixture(test);
        test.onEachTick(() -> f.clock.accumulateAndGet(System.nanoTime(), Math::max));
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(
                LobbyWorld.open(f.server).ready() && RoundRuntime.sessionState(f.server)
                    .filter(state -> state == RoundSession.State.OPEN).isPresent(), "Camp ready"))
                .thenExecute(f::bind);
        f.a.login(sequence);
        f.b.login(sequence);
        sequence.thenWaitUntil(() -> f.await(RoundRuntime.snapshot(f.server).orElseThrow().phase() == RoundPhase.WAITING
                        && !f.session.mutationPending(), "Round adapters ready"))
                .thenExecute(() -> {
                    f.setUp();
                    f.assertOnlyTheCampChangesItsBeds();
                    f.a.walkTo(f.bedA.south()); f.b.walkTo(f.bedB.south());
                })
                .thenWaitUntil(() -> f.await(f.a.arrived() && f.b.arrived(), "Both stand beside their beds"))
                .thenExecute(() -> {
                    // A zombie right beside the bed: vanilla's "monsters nearby" keeps nobody awake in the camp.
                    var zombie = f.spawn(EntityTypes.ZOMBIE, Vec3.atBottomCenterOf(f.bedA.east(2)));
                    test.assertTrue(f.lobby.getEntitiesOfClass(Monster.class, new AABB(f.bedA).inflate(8, 5, 8)).contains(zombie), "A monster stands within vanilla's range");
                    var respawn = f.a.player.getRespawnConfig();
                    // Noon in the camp: its beds take sleepers at any hour.
                    f.a.useBed(f.bedA);
                    zombie.discard();
                    test.assertTrue(f.a.player.isSleeping() && f.a.player.getSleepingPos().orElseThrow().equals(f.head(f.bedA)), "A lies down at noon beside a zombie");
                    test.assertTrue(f.lobby.getBlockState(f.head(f.bedA)).getValue(AbstractBedBlock.OCCUPIED), "The bed shows as occupied");
                    test.assertTrue(java.util.Objects.equals(respawn, f.a.player.getRespawnConfig()), "A camp bed sets no respawn point");
                    f.b.useBed(f.bedA);
                    test.assertTrue(!f.b.player.isSleeping(), "An occupied bed takes nobody else");
                    f.b.useBed(f.bedB);
                    test.assertTrue(f.b.player.isSleeping(), "B lies down in the other bed");
                    // Time runs in the camp now; a camp full of sleepers must still neither skip it nor wake anyone.
                    f.lobby.getGameRules().set(GameRules.ADVANCE_TIME, true, f.server);
                    f.campTime = f.lobby.getDefaultClockTime(); f.overworldTime = f.server.overworld().getDefaultClockTime();
                })
                .thenIdle(110)
                .thenExecute(() -> {
                    test.assertTrue(f.a.player.isSleeping() && f.b.player.isSleeping(), "Everyone in the camp still sleeps after the full sleep time");
                    test.assertTrue(f.a.player.getSleepTimer() >= 100, "Long enough for vanilla to count the sleep");
                    long camp = f.lobby.getDefaultClockTime() - f.campTime, overworld = f.server.overworld().getDefaultClockTime() - f.overworldTime;
                    test.assertTrue(camp >= 100 && camp < 1000, "The camp's day runs on without a skip: " + camp);
                    test.assertTrue(overworld < 1000, "Nor does the server's day jump: " + overworld);
                    f.lobby.getGameRules().set(GameRules.ADVANCE_TIME, false, f.server);
                    f.a.player.connection.handlePlayerCommand(new ServerboundPlayerCommandPacket(f.a.player, ServerboundPlayerCommandPacket.Action.STOP_SLEEPING));
                    test.assertTrue(!f.a.player.isSleeping() && !f.lobby.getBlockState(f.head(f.bedA)).getValue(AbstractBedBlock.OCCUPIED),
                            "Leaving the bed through the client's button frees it");
                    test.assertTrue(f.b.player.isSleeping(), "The other sleeper stays");
                    f.b.player.connection.handlePlayerCommand(new ServerboundPlayerCommandPacket(f.b.player, ServerboundPlayerCommandPacket.Action.STOP_SLEEPING));
                    // A seat rule's refusal reaches the action bar through the camp's hint line.
                    f.rule = SeatAccess.register(f.server, (player, seat) -> player == f.a.player ? Optional.of(REFUSAL) : Optional.empty());
                    f.a.client.clearPackets();
                    f.a.useBed(f.bedA);
                    test.assertTrue(!f.a.player.isSleeping(), "A refused player stays up");
                })
                .thenWaitUntil(() -> f.await(f.a.client.packets(ClientboundSetActionBarTextPacket.class).stream()
                        .anyMatch(packet -> packet.text().getString().contains(REFUSAL)), "The refusal shows on the action bar"))
                .thenExecute(() -> {
                    f.rule.close();
                    f.cushion = f.spawn(EntityTypes.CUSHION, Vec3.atBottomCenterOf(f.cushionSpot));
                    f.boat = f.spawn(EntityTypes.OAK_BOAT, Vec3.atBottomCenterOf(f.boatSpot));
                    f.a.walkTo(f.cushionSpot.south());
                })
                .thenWaitUntil(() -> f.await(f.a.arrived(), "A stands beside the cushion"))
                .thenExecute(() -> {
                    f.a.interact(f.cushion, true);
                    test.assertTrue(!f.a.player.isPassenger(), "Sneaking does not sit down");
                    f.a.interact(f.cushion, false);
                    test.assertTrue(f.a.player.getVehicle() == f.cushion, "A plain right click sits on the camp's cushion");
                    f.a.sneak(true);
                })
                .thenWaitUntil(() -> f.await(!f.a.player.isPassenger(), "Sneaking gets up again"))
                .thenExecute(() -> { f.a.sneak(false); f.a.walkTo(f.boatSpot.south()); })
                .thenWaitUntil(() -> f.await(f.a.arrived(), "A stands beside the boat"))
                .thenExecute(() -> {
                    f.a.interact(f.boat, false);
                    test.assertTrue(f.a.player.getVehicle() == f.boat, "A sits in the camp's boat");
                    f.boatAt = f.boat.position();
                    f.a.client.clearPackets();
                    f.a.player.connection.handleMoveVehicle(new ServerboundMoveVehiclePacket(PositionAndRotation.of(f.boatAt.add(1.5, 0, 0), f.boat.getYRot(), 0), false));
                    test.assertTrue(f.boat.position().equals(f.boatAt), "Paddling does not move the camp's boat");
                    test.assertTrue(!f.a.client.packets(ClientboundMoveVehiclePacket.class).isEmpty(), "The rider's client is put back");
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    test.assertTrue(f.boat.position().equals(f.boatAt) && f.a.player.getVehicle() == f.boat, "The boat stays put with its rider");
                    f.a.sneak(true);
                })
                .thenWaitUntil(() -> f.await(!f.a.player.isPassenger(), "Sneaking climbs out of the boat"))
                .thenExecute(() -> { f.a.sneak(false); f.a.walkTo(f.cushionSpot.south()); })
                .thenWaitUntil(() -> f.await(f.a.arrived(), "A is back at the cushion"))
                .thenExecute(() -> {
                    f.a.interact(f.cushion, false);
                    test.assertTrue(f.a.player.getVehicle() == f.cushion, "A sits down again");
                    f.a.disconnect();
                })
                .thenWaitUntil(() -> f.await(f.a.player == null || !f.a.player.isAlive() || f.a.player.isRemoved(), "A has left"))
                .thenExecute(() -> {
                    // Vanilla takes a vehicle its only rider leaves with; the camp's cushion stays in the camp.
                    test.assertTrue(!f.cushion.isRemoved() && !f.cushion.isVehicle() && f.cushion.level() == f.lobby, "The cushion stays behind, empty");
                });
        f.a.login(sequence);
        sequence.thenExecute(() -> {
                    test.assertTrue(!f.a.player.isPassenger(), "A comes back standing");
                    f.a.walkTo(f.zoneCushion.south()); f.b.walkTo(f.zoneBed.south());
                })
                .thenWaitUntil(() -> f.await(f.a.arrived() && f.b.arrived(), "Both stand at the assembly's seats"))
                .thenExecute(() -> {
                    f.zoneSeat = f.spawn(EntityTypes.CUSHION, Vec3.atBottomCenterOf(f.zoneCushion));
                    f.a.interact(f.zoneSeat, false);
                    f.b.useBed(f.zoneBed);
                    test.assertTrue(f.a.player.getVehicle() == f.zoneSeat && f.b.player.isSleeping(), "One sits and one lies in the assembly zone");
                })
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && RoundRuntime.snapshot(f.server).orElseThrow().participants().values().stream()
                        .filter(participant -> participant.ready()).count() == 2, "Seated and lying players get ready"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(!PlayerProfiles.isLocked(f.a.player) && !PlayerProfiles.isLocked(f.b.player), "Both admitted to the round"))
                .thenExecute(() -> {
                    for (var peer : List.of(f.a, f.b)) {
                        test.assertTrue(!LobbyWorld.isLobby(peer.player.level()), "Admitted into the round's world");
                        test.assertTrue(!peer.player.isPassenger() && !peer.player.isSleeping() && peer.player.getSleepingPos().isEmpty(), "Stood up before leaving the camp");
                    }
                    test.assertTrue(!f.zoneSeat.isRemoved() && !f.zoneSeat.isVehicle() && f.zoneSeat.level() == f.lobby, "The cushion stays in the camp");
                    test.assertTrue(!f.lobby.getBlockState(f.head(f.zoneBed)).getValue(AbstractBedBlock.OCCUPIED), "The bed is free again");
                    for (var entity : List.<Entity>of(f.cushion, f.boat, f.zoneSeat)) entity.discard();
                    f.a.disconnect(); f.b.disconnect();
                })
                .thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final AtomicLong clock = new AtomicLong(System.nanoTime());
        final Peer a, b;
        RoundSession session;
        ServerLevel lobby;
        BlockPos bedA, bedB, cushionSpot, boatSpot, zoneBed, zoneCushion;
        Entity cushion, boat, zoneSeat;
        Vec3 boatAt;
        long campTime, overworldTime;
        SeatAccess.Registration rule;
        String lastStage;
        int stageStarted;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("CampSeatA"); b = new Peer("CampSeatB");
        }
        @SuppressWarnings("unchecked") <T> T service(String name) {
            try { var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true); return (T) ((Map<?, ?>) field.get(null)).get(server); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void bind() {
            session = service("SESSIONS");
            try { var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true); field.set(session, (MonotonicClock) clock::get); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) {
                lastStage = stage; stageStarted = server.getTickCount();
                System.out.println("Camp seat stage: " + stage);
            }
            if (!condition && server.getTickCount() - stageStarted > 5000) throw new IllegalStateException("Camp seat stage timed out: " + stage
                    + "; " + RoundRuntime.status(server));
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }

        /** Finds free floor for two beds and two seats outside the assembly zone and a bed and a cushion inside it, and lays the beds. */
        void setUp() {
            lobby = LobbyWorld.open(server).holdingLevel();
            test.assertTrue(ProtectionRuntime.protectedLevel(lobby), "The camp is sealed by its production protection");
            var plan = LobbyWorld.open(server).plan();
            Predicate<BlockPos> inZone = pos -> plan.inZone(LobbyFunction.ASSEMBLY, pos.getX() + .5, pos.getY() + .1, pos.getZ() + .5, false)
                    && plan.inZone(LobbyFunction.ASSEMBLY, pos.getX() + .5, pos.getY() + .7, pos.getZ() + .5, false);
            Predicate<BlockPos> outside = pos -> !plan.inZone(LobbyFunction.ASSEMBLY, pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5, true);
            var used = new ArrayList<BlockPos>();
            var central = BlockPos.containing(LobbyPlanFixtures.outsideAssembly(server));
            var assembly = BlockPos.containing(LobbyPlanFixtures.inAssembly(server));
            bedA = free(central, 10, used, outside, 2);
            bedB = free(central, 10, used, outside, 2);
            cushionSpot = free(central, 10, used, outside, 1);
            boatSpot = free(central, 10, used, outside, 1);
            zoneBed = free(assembly, 4, used, inZone, 2);
            zoneCushion = free(assembly, 4, used, inZone, 1);
            ProtectionRuntime.ownedWrite(lobby, () -> {
                for (var foot : List.of(bedA, bedB, zoneBed)) ProtectionGameTest.placeBed(lobby, foot, Direction.NORTH);
            });
        }
        /**
         * The free cell nearest {@code around} (within {@code radius}) where {@code cells} cells northwards are air with
         * air above and sturdy floor below, all accepted by {@code where}, clear of every cell already taken.
         */
        BlockPos free(BlockPos around, int radius, List<BlockPos> used, Predicate<BlockPos> where, int cells) {
            BlockPos best = null;
            for (int dy = -1; dy <= 1; dy++) for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                var pos = around.offset(dx, dy, dz);
                if (best != null && pos.distSqr(around) >= best.distSqr(around)) continue;
                // The player steps up from the south, so that cell has to be standable too.
                boolean ok = standable(pos.south());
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
        BlockPos head(BlockPos foot) { return foot.north(); }
        /** Spawned whatever the camp's difficulty (peaceful refuses monsters), like {@code /summon}. */
        <T extends Entity> T spawn(EntityType<T> type, Vec3 at) {
            var entity = java.util.Objects.requireNonNull(type.create(lobby, new net.minecraft.world.entity.EntitySpawnRequest(EntitySpawnReason.COMMAND, true)));
            entity.snapTo(at.x, at.y, at.z, 0, 0);
            if (!lobby.addFreshEntity(entity)) throw new IllegalStateException("Could not add " + entity);
            return entity;
        }

        /** Only the live camp lies down at any hour without a respawn point; any other lobby dimension keeps vanilla's beds. */
        void assertOnlyTheCampChangesItsBeds() {
            var camp = lobby.environmentAttributes().getValue(EnvironmentAttributes.BED_RULE, Vec3.atCenterOf(bedA));
            var straw = lobby.environmentAttributes().getValue(EnvironmentAttributes.STRAW_BED_RULE, Vec3.atCenterOf(bedA));
            for (var rule : List.of(camp, straw)) {
                test.assertTrue(rule.canSleep() == BedRule.Rule.ALWAYS && rule.canSetSpawn() == BedRule.Rule.NEVER
                        && !rule.destroyOnUse() && !rule.destroyOnLeave(), "The camp's beds: any hour, no respawn point, never destroyed: " + rule);
            }
            var handle = LobbyDimension.openTemporary(server);
            try {
                var other = handle.asLevel();
                test.assertTrue(!LobbyWorld.isLobby(other), "A temporary lobby dimension is not the camp");
                var vanilla = other.environmentAttributes().getValue(EnvironmentAttributes.BED_RULE, Vec3.ZERO);
                test.assertTrue(vanilla.canSleep() == BedRule.Rule.WHEN_DARK && vanilla.canSetSpawn() == BedRule.Rule.ALWAYS,
                        "Another lobby dimension keeps the overworld's bed rule: " + vanilla);
            } finally { handle.delete(); }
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
            void interact(Entity target, boolean sneaking) {
                player.connection.handleInteract(new ServerboundInteractPacket(target.getId(), InteractionHand.MAIN_HAND, Vec3.ZERO, sneaking));
            }
            void sneak(boolean down) {
                player.connection.handlePlayerInput(new ServerboundPlayerInputPacket(new Input(false, false, false, false, false, down, false)));
            }
            void disconnect() {
                client.disconnect(Component.literal("营地座位回归")); player = client.player();
            }
        }
    }
}
