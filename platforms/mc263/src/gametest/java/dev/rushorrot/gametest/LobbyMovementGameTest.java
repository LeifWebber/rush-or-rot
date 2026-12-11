package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.BookPort;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.api.OperationTag;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.book.WrittenBookPort;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.world.LobbyWorld;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Real native login, movement packets and entity tracking, with two embedded connections and no client. */
public final class LobbyMovementGameTest {
    @GameTest(maxTicks = 60000)
    public void sharedAdventureLobbyTracksMovementAndKeepsRecoveryAndCompetitionIsolated(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.LOBBY_MOVEMENT)) { test.succeed(); return; }
        var f = new Fixture(test);
        test.onEachTick(() -> f.clock.accumulateAndGet(System.nanoTime(), Math::max));
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(
                LobbyWorld.open(f.server).ready() && RoundRuntime.sessionState(f.server)
                    .filter(state -> state == RoundSession.State.OPEN).isPresent(), "Shared lobby ready"))
                .thenExecute(f::bind);
        f.a.login(sequence);
        f.b.login(sequence);
        sequence.thenWaitUntil(() -> f.await(RoundRuntime.snapshot(f.server).orElseThrow().phase() == RoundPhase.WAITING
                        && !f.session.mutationPending(), "Round adapters ready"))
                .thenWaitUntil(() -> f.await(f.b.client.sawEntity(f.a.player), "Native entity tracker introduces the first peer to the second"))
                .thenExecute(() -> {
                    f.assertLobby();
                    test.assertTrue(f.a.player.level() != f.server.overworld(), "The original overworld is preserved separately");
                    test.assertTrue(f.a.player.level().getChunkSource().getGenerator() instanceof xyz.nucleoid.fantasy.util.VoidChunkGenerator, "The installed lobby is a void world");
                    test.assertTrue(f.a.player.level().getBlockState(BlockPos.containing(LobbyPlanFixtures.outsideAssembly(f.server)).below()).is(Blocks.STONE_BRICKS), "Built camp central floor");
                    test.assertTrue(LobbyPlanFixtures.atCentralLanding(LobbyWorld.open(f.server).plan(), f.a.player.position()),
                            "Arrival stands exactly on a central landing: " + f.a.player.position());
                    test.assertTrue(dev.rushorrot.world.RoundWorldBundle.safeStanding(f.a.player.level(), f.a.player.blockPosition()), "Arrival stands on the camp floor");
                    f.b.observedFrom = f.b.client.packets().size();
                    f.a.move(.6, 0, 45, 15, true);
                    test.assertValueEqual(f.a.player.getYRot(), 45f, "The native move packet updates yaw");
                })
                .thenWaitUntil(() -> f.await(f.b.seesMovement(f.a.player, true, true), "The other connection receives actual position and rotation updates"))
                .thenExecute(() -> {
                    f.a.player.connection.handlePlayerCommand(new ServerboundPlayerCommandPacket(f.a.player, ServerboundPlayerCommandPacket.Action.START_SPRINTING));
                    test.assertTrue(f.a.player.isSprinting(), "Lobby sprint command reaches vanilla");
                    f.a.player.connection.handlePlayerInput(new ServerboundPlayerInputPacket(new Input(true, false, false, false, true, false, true)));
                    test.assertTrue(f.a.player.getLastClientInput().jump(), "Lobby jump input reaches vanilla");
                    f.b.observedFrom = f.b.client.packets().size();
                    f.a.move(.2, .42, 90, 0, false);
                })
                .thenWaitUntil(() -> f.await(f.b.seesMovement(f.a.player, true, false), "Native jump movement reaches the observer"))
                .thenExecute(() -> {
                    f.a.player.connection.handlePlayerCommand(new ServerboundPlayerCommandPacket(f.a.player, ServerboundPlayerCommandPacket.Action.STOP_SPRINTING));
                    f.a.player.connection.handlePlayerInput(new ServerboundPlayerInputPacket(new Input(false, false, false, false, false, true, false)));
                    test.assertTrue(f.a.player.isShiftKeyDown() && !f.a.player.isSprinting(), "Sneak and stop-sprinting reach vanilla");
                    f.assertProtectionAndUi();
                    var position = f.a.player.position();
                    f.profiles.returnToLobby(f.a.player); f.profiles.returnToLobby(f.a.player);
                    test.assertTrue(f.a.player.position().distanceToSqr(position) < .000001, "Repeated return checks do not reset a normal lobby position");
                    // Walking off a void lobby's edge: below the lowest block, past the margin.
                    var lobby = LobbyWorld.open(f.server);
                    f.a.player.teleportTo(lobby.holdingLevel(), f.a.player.getX(), lobby.plan().bounds().min().y() - LobbyWorld.FALL_MARGIN - 4,
                            f.a.player.getZ(), java.util.Set.of(), 0, 0, true);
                })
                .thenWaitUntil(() -> f.await(LobbyWorld.isLobby(f.a.player.level())
                        && f.a.player.getY() >= LobbyWorld.open(f.server).plan().bounds().min().y(), "A player who falls out of the lobby is put back"))
                .thenExecute(() -> {
                    test.assertTrue(dev.rushorrot.world.RoundWorldBundle.safeStanding(f.a.player.level(), f.a.player.blockPosition())
                            && LobbyPlanFixtures.atCentralLanding(LobbyWorld.open(f.server).plan(), f.a.player.position()),
                            "The fallen player stands at the central landing again: " + f.a.player.position());
                    test.assertTrue(PlayerProfiles.canMoveInLobby(f.a.player), "Rescue keeps the lobby body");
                    SpatialInputFixtures.enterAssembly(f.a.player);
                })
                .thenWaitUntil(() -> f.await(RoundRuntime.snapshot(f.server).orElseThrow().phase() == RoundPhase.COUNTDOWN
                        && !f.session.mutationPending(), "Countdown committed"))
                .thenExecute(() -> { f.assertLobby(); f.a.move(.2, 0, 180, 0, false); f.a.disconnect(); });
        f.a.login(sequence);
        sequence.thenWaitUntil(() -> f.await(!f.session.mutationPending() && RoundRuntime.snapshot(f.server).orElseThrow()
                        .participants().get(f.a.profile.id()).online(), "Reconnect online committed"))
                .thenExecute(() -> { f.assertLobby(); SpatialInputFixtures.enterAssembly(f.a.player); })
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && RoundRuntime.snapshot(f.server).orElseThrow()
                        .participants().get(f.a.profile.id()).ready(), "Reconnected peer readied"))
                .thenExecute(() -> SpatialInputFixtures.enterAssembly(f.b.player))
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && RoundRuntime.snapshot(f.server).orElseThrow().participants().containsKey(f.b.profile.id()), "Second join committed"))
                .thenWaitUntil(() -> f.await(!f.session.mutationPending() && RoundRuntime.snapshot(f.server).orElseThrow()
                        .participants().get(f.b.profile.id()).ready(), "Second ready committed"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(!PlayerProfiles.isLocked(f.a.player) && !PlayerProfiles.isLocked(f.b.player), "Both competition profiles admitted"))
                .thenExecute(() -> {
                    for (var peer : List.of(f.a, f.b)) {
                        test.assertValueEqual(peer.player.gameMode.getGameModeForPlayer(), GameType.SURVIVAL, "Adventure never leaks into competition");
                        test.assertTrue(peer.player.getAbilities().mayBuild, "Competition restores survival building");
                    }
                    f.a.player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
                    // A storage that keeps refusing audits fails the server's own recheck, so the session stays failed.
                    f.io = f.sql("CREATE TRIGGER lobby_refuse_audit BEFORE INSERT ON admin_audits BEGIN SELECT RAISE(ABORT,'Injected storage failure'); END");
                })
                .thenWaitUntil(() -> f.await(f.io.isDone(), "Storage fault installed"))
                .thenExecute(() -> { f.io.join(); f.session.adapterFailure("大厅移动回归的故障隔离验证", new IllegalStateException("intentional test failure")); })
                .thenWaitUntil(() -> f.await(LobbyWorld.isLobby(f.a.player.level()) && PlayerProfiles.isLocked(f.a.player), "Failed round returns to the permanent lobby"))
                // Waiting for an owner never pins anybody in place: the camp bodies walk on while the storage stays broken.
                .thenWaitUntil(() -> f.await(dev.rushorrot.storage.RecoveryRuntime.autoVoidStalled(f.server)
                        && PlayerProfiles.canMoveInLobby(f.a.player) && PlayerProfiles.canMoveInLobby(f.b.player),
                        "Failed session keeps camp movement while the automatic recheck is refused"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.session.state(), RoundSession.State.FAILED, "The session still waits for a working storage");
                    f.a.move(.2, 0, 60, 0, true); f.b.move(-.2, 0, 120, 0, true);
                    f.io = f.sql("DROP TRIGGER lobby_refuse_audit");
                })
                .thenWaitUntil(() -> f.await(f.io.isDone(), "Storage repaired"))
                .thenExecute(() -> f.io.join())
                // The next automatic recheck passes and the round it leaves is voided on its own.
                .thenWaitUntil(() -> f.await(RoundRuntime.snapshot(f.server).orElseThrow().sequence() == 2
                        && RoundRuntime.snapshot(f.server).orElseThrow().phase() == RoundPhase.WAITING
                        && PlayerProfiles.canMoveInLobby(f.a.player) && PlayerProfiles.canMoveInLobby(f.b.player), "Rotation returns verified peers to the same lobby"))
                .thenExecute(() -> { f.assertLobby(); f.a.move(.2, 0, 30, 0, true); f.a.disconnect(); f.b.disconnect(); })
                .thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        java.util.concurrent.CompletableFuture<?> io;
        java.util.concurrent.CompletableFuture<Void> sql(String statement) {
            var database = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve(dev.rushorrot.storage.RoundStoragePaths.DATABASE);
            return java.util.concurrent.CompletableFuture.runAsync(() -> {
                try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite:" + database); var sql = connection.createStatement()) { sql.execute(statement); }
                catch (java.sql.SQLException error) { throw new java.util.concurrent.CompletionException(error); }
            });
        }
        final AtomicLong clock = new AtomicLong(System.nanoTime());
        final Peer a, b;
        RoundSession session;
        PlayerProfiles profiles;
        String lastStage;
        int stageStarted;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("LobbyMovingA"); b = new Peer("LobbyMovingB");
        }
        @SuppressWarnings("unchecked") <T> T service(String name) {
            try { var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true); return (T) ((Map<?, ?>) field.get(null)).get(server); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void bind() {
            session = service("SESSIONS"); profiles = service("PROFILES");
            try { var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true); field.set(session, (MonotonicClock) clock::get); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) {
                lastStage = stage; stageStarted = server.getTickCount();
                System.out.println("Lobby movement stage: " + stage);
            }
            if (!condition && server.getTickCount() - stageStarted > 5000) throw new IllegalStateException("Lobby stage timed out: " + stage
                    + "; " + RoundRuntime.status(server) + "; " + RoundRuntime.snapshot(server).orElseThrow().participants());
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }
        void assertLobby() {
            for (var peer : List.of(a, b)) {
                test.assertTrue(LobbyWorld.isLobby(peer.player.level()) && PlayerProfiles.canMoveInLobby(peer.player), "Healthy verified peers share the active lobby");
                test.assertTrue(PlayerProfiles.isLocked(peer.player), "Movement does not grant competition admission");
                test.assertValueEqual(peer.player.gameMode.getGameModeForPlayer(), GameType.ADVENTURE, "Every lobby peer is in adventure mode");
                test.assertFalse(peer.player.getAbilities().mayBuild || peer.player.getAbilities().mayfly, "Lobby abilities are authoritative");
            }
            test.assertTrue(a.player.level() == b.player.level(), "Both peers belong to the same native level");
        }
        void assertProtectionAndUi() {
            var floor = BlockPos.containing(a.player.position()).below(2);
            // The jump can leave feet above the ground; target the camp floor under the spawn's layer directly.
            floor = new BlockPos(floor.getX(), LobbyWorld.open(server).holdingLevel().getRespawnData().pos().getY() - 1, floor.getZ());
            var original = a.player.level().getBlockState(floor);
            a.player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, floor, Direction.UP, 1));
            test.assertFalse(a.player.gameMode.destroyBlock(floor), "Native block breaking cannot bypass lobby protection");
            a.player.getInventory().setItem(0, new ItemStack(Items.STONE));
            a.player.connection.handleUseItemOn(new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(floor), Direction.UP, floor, false), 2));
            test.assertTrue(a.player.level().getBlockState(floor).equals(original) && a.player.level().getBlockState(floor.above()).isAir(), "Both block packets leave terrain unchanged");
            test.assertFalse(a.player.hurtServer(a.player.level(), a.player.damageSources().playerAttack(b.player), 5), "Lobby bodies cannot be damaged");
            a.player.getInventory().clearContent();
            var book = HistoryBookGameTest.simpleBook("大厅测试历史书", "只读历史");
            a.player.getInventory().setItem(0, WrittenBookPort.createItem(new OperationTag(book.roundId(), UUID.randomUUID(), 1), book,
                    BookPort.Copy.MANUAL, a.player.registryAccess()));
            int before = a.client.packets().size();
            a.player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 3, 0, 0));
            var packets = a.client.packets();
            test.assertTrue(packets.subList(before, packets.size()).stream().anyMatch(ClientboundOpenBookPacket.class::isInstance), "History book still opens through the actual use-item packet");
            a.player.getInventory().clearContent();
        }
        final class Peer {
            final GameProfile profile;
            final TestClient client;
            ServerPlayer player;
            int observedFrom;
            Peer(String name) { profile = new GameProfile(UUID.randomUUID(), name); client = new TestClient(server, profile); }
            void login(GameTestSequence sequence) {
                sequence.thenExecute(client::beginLogin)
                        .thenWaitUntil(() -> await(client.finishLogin(), "Native login data loaded"))
                        .thenExecute(() -> {
                            player = client.player(); client.acknowledge();
                            test.assertTrue(PlayerProfiles.isLocked(player), "Native login begins in quarantine");
                            assertFrozen();
                        }).thenWaitUntil(() -> await(PlayerProfiles.canMoveInLobby(player), "Profile verification opens lobby movement"));
            }
            void assertFrozen() {
                var position = player.position();
                client.move(new Vec3(.4, 0, 0), 40, 0, true);
                test.assertTrue(player.position().distanceToSqr(position) < .000001 && !PlayerProfiles.canMoveInLobby(player), "Pending or failed profiles cannot move");
                client.acknowledge();
            }
            void move(double x, double y, float yaw, float pitch, boolean ground) {
                client.move(new Vec3(x, y, 0), yaw, pitch, ground);
                var target = client.position();
                test.assertTrue(player.position().distanceToSqr(target) < .000001, "Actual inbound movement reaches the server position: target="
                        + target + ", actual=" + player.position() + ", loaded=" + player.connection.hasClientLoaded()
                        + ", mobile=" + PlayerProfiles.canMoveInLobby(player));
            }
            boolean seesMovement(ServerPlayer other, boolean position, boolean rotation) {
                var packets = client.packets();
                return packets.subList(observedFrom, packets.size()).stream().anyMatch(packet -> packet instanceof ClientboundMoveEntityPacket move
                            && move.getEntity(player.level()) == other && (!position || move.hasPosition()) && (!rotation || move.hasRotation())
                        || packet instanceof ClientboundEntityPositionSyncPacket sync && sync.id() == other.getId()
                            && (!position || sync.hasPosition()) && (!rotation || sync.hasRotation()));
            }
            void disconnect() {
                client.disconnect(Component.literal("大厅原生重连回归")); player = client.player();
            }
        }
    }
}
