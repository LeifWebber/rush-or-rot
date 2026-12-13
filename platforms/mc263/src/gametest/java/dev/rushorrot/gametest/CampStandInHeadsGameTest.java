package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.lobby.HumanEntry;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.util.List;
import java.util.Map;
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
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * docs/plan/营地替身.md §1 on the production camp, through a hardcore round: a camp monster wears its role's head in
 * everyone else's eyes (zombie head, skeleton skull, creeper head as it switches roles), over a real helmet that stays
 * on the server, while its own client and every camp player who is no camp monster are shown their real equipment.
 */
public final class CampStandInHeadsGameTest {
    private static final Set<Item> HEADS = Set.of(Items.ZOMBIE_HEAD, Items.SKELETON_SKULL, Items.CREEPER_HEAD);

    @GameTest(maxTicks = 60000)
    public void campMonstersWearTheirRoleHeadInOthersEyes(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_STAND_INS)) { test.succeed(); return; }
        var f = new Fixture(test);
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                        && RoundRuntime.sessionState(f.server).filter(state -> state == RoundSession.State.OPEN).isPresent(), "Camp ready"))
                .thenExecute(f::bind);
        for (var peer : f.peers()) peer.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle(), "Round adapters ready"))
                .thenExecute(() -> {
                    f.lobby = LobbyWorld.open(f.server).holdingLevel();
                    test.assertTrue(HumanEntry.pull(f.a.current()).isEmpty(), "A pulled into the assembly");
                    test.assertTrue(HumanEntry.pull(f.b.current()).isEmpty(), "B pulled into the assembly");
                })
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.ready(f.b) && f.idle(), "A and B prepare, C stays out"))
                .thenExecute(() -> {
                    // (d) A camp human is shown as it is: B's real helmet, no head.
                    f.c.besides(f.b.current());
                    f.c.client.clearPackets();
                    f.b.current().setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
                })
                .thenWaitUntil(() -> f.await(f.wore(f.c, f.b.current(), Items.IRON_HELMET), "C sees B's real helmet"))
                .thenExecute(() -> {
                    test.assertFalse(f.woreAnyHead(f.c, f.b.current()), "A camp human wears no role head");
                    f.b.current().setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30));
                })
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && f.idle()
                        && PlayerProfiles.canMoveInLobby(f.c.current()) && !PlayerProfiles.isLocked(f.a.current())
                        && !PlayerProfiles.isLocked(f.b.current()), "The round runs"))
                .thenExecute(() -> test.assertTrue((f.participant(f.c) == null || f.participant(f.c).role() != ParticipantRole.MONSTER_LOBBY)
                        && LobbyWorld.isLobby(f.c.current().level()), "C stays in camp without joining"))
                // The round running does not yet put A's body where it can die: it must stand in the challenge world,
                // past the dimension change and the client's load report (ServerPlayer.isInvulnerableTo), outside camp.
                .thenWaitUntil(() -> f.await(f.idle() && f.killable(f.a), "A stands in the challenge world, open to harm"))
                .thenExecute(() -> f.kill(f.a))
                .thenWaitUntil(() -> f.await(f.inCamp(f.a), "A falls and enters the monster camp"))
                // (a) The default role's head, in C's eyes only.
                .thenExecute(() -> f.c.besides(f.a.current()))
                .thenWaitUntil(() -> f.await(f.wore(f.c, f.a.current(), Items.ZOMBIE_HEAD), "C sees A wearing a zombie head"))
                .thenExecute(() -> test.assertFalse(f.woreAnyHead(f.a, f.a.current()), "A's own client never sees its role head"))
                // (b) Switching roles switches heads.
                .thenExecute(() -> { f.c.client.clearPackets(); HuntInputFixtures.role(f.a.current(), "skeleton"); })
                .thenWaitUntil(() -> f.await(f.participant(f.a).monsterRole() == MonsterRole.SKELETON && f.idle(), "A becomes a skeleton"))
                .thenExecute(() -> f.c.besides(f.a.current()))
                .thenWaitUntil(() -> f.await(f.wore(f.c, f.a.current(), Items.SKELETON_SKULL), "C sees A wearing a skeleton skull"));
        LobbyRuntimeGameTest.preparePaidCreeper(sequence, () -> f.session, f.a.profile.id(), f.b.profile.id(), f::await);
        sequence.thenExecute(() -> { f.c.client.clearPackets(); HuntInputFixtures.role(f.a.current(), "creeper"); })
                .thenWaitUntil(() -> f.await(f.participant(f.a).monsterRole() == MonsterRole.CREEPER && f.idle(), "A becomes a creeper"))
                .thenExecute(() -> f.c.besides(f.a.current()))
                .thenWaitUntil(() -> f.await(f.wore(f.c, f.a.current(), Items.CREEPER_HEAD), "C sees A wearing a creeper head"))
                // (c) A real helmet stays on the server and under the head.
                .thenExecute(() -> { f.c.client.clearPackets(); f.a.current().setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET)); })
                .thenWaitUntil(() -> f.await(f.wore(f.c, f.a.current(), Items.CREEPER_HEAD), "C still sees the creeper head over A's helmet"))
                .thenIdle(5)
                .thenExecute(() -> {
                    test.assertTrue(f.a.current().getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET), "A's real helmet slot keeps the iron helmet");
                    test.assertFalse(f.wore(f.c, f.a.current(), Items.IRON_HELMET), "C is never shown A's real helmet in camp");
                    test.assertFalse(f.woreAnyHead(f.a, f.a.current()), "A's own client never sees its role head");
                })
                // (d) A player who never joined is shown as it is to the camp monster.
                .thenExecute(() -> {
                    f.a.client.clearPackets();
                    f.c.current().setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
                })
                .thenWaitUntil(() -> f.await(f.wore(f.a, f.c.current(), Items.IRON_HELMET), "A sees C's real helmet"))
                .thenExecute(() -> test.assertFalse(f.woreAnyHead(f.a, f.c.current()), "A player who never joined wears no role head"))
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
        String lastStage;
        int stageStarted;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("StandInA"); b = new Peer("StandInB"); c = new Peer("StandInC");
        }
        List<Peer> peers() { return List.of(a, b, c); }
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
                System.out.println("Camp stand-in stage: " + stage);
            }
            if (!condition && server.getTickCount() - stageStarted > 6000) throw new IllegalStateException("Camp stand-in stage timed out: " + stage
                    + "; " + RoundRuntime.status(server));
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }
        dev.rushorrot.core.round.RoundSnapshot round() { return session.snapshot().orElseThrow(); }
        boolean idle() { return !session.mutationPending(); }
        Participant participant(Peer peer) { return round().participants().get(peer.profile.id()); }
        boolean ready(Peer peer) { var p = participant(peer); return p != null && p.ready(); }
        /** Whether a lethal hit on {@code peer}'s body would land: a live round body, settled in its world. */
        boolean killable(Peer peer) {
            var player = peer.current();
            return PlayerProfiles.verifiedRoundBody(player) && !player.isChangingDimension() && player.connection.hasClientLoaded()
                    && !dev.rushorrot.protection.ProtectionRuntime.protectedEntity(player);
        }
        void kill(Peer peer) {
            var player = peer.current();
            test.assertTrue(player.hurtServer((ServerLevel) player.level(), player.damageSources().genericKill(), Float.MAX_VALUE),
                    "Native lethal damage accepted: level=" + player.level().dimension() + ", changingDimension=" + player.isChangingDimension()
                    + ", clientLoaded=" + player.connection.hasClientLoaded() + ", roundBody=" + PlayerProfiles.verifiedRoundBody(player));
        }
        /** A monster of the round whose camp body may move. */
        boolean inCamp(Peer peer) {
            var p = participant(peer); var body = peer.current();
            return idle() && p != null && p.role() == ParticipantRole.MONSTER_LOBBY && body != null && body.isAlive()
                    && LobbyWorld.isLobby(body.level()) && PlayerProfiles.canMoveInLobby(body);
        }
        /** The helmet slots {@code observer}'s client was sent for {@code subject}'s current body. */
        private List<ItemStack> helmets(Peer observer, ServerPlayer subject) {
            return observer.client.packets(ClientboundSetEquipmentPacket.class).stream()
                    .filter(packet -> packet.getEntity() == subject.getId())
                    .flatMap(packet -> packet.getSlots().stream())
                    .filter(slot -> slot.getFirst() == EquipmentSlot.HEAD).map(slot -> slot.getSecond()).toList();
        }
        boolean wore(Peer observer, ServerPlayer subject, Item item) {
            return helmets(observer, subject).stream().anyMatch(stack -> stack.is(item));
        }
        boolean woreAnyHead(Peer observer, ServerPlayer subject) {
            return helmets(observer, subject).stream().anyMatch(stack -> HEADS.contains(stack.getItem()));
        }
        boolean in(LobbyPlan plan, LobbyFunction function, BlockPos pos) {
            return plan.inZone(function, pos.getX() + .5, pos.getY(), pos.getZ() + .5, false);
        }
        boolean standable(BlockPos cell) {
            return lobby.getBlockState(cell).isAir() && lobby.getBlockState(cell.above()).isAir()
                    && lobby.getBlockState(cell.below()).isFaceSturdy(lobby, cell.below(), Direction.UP);
        }
        /** The standable camp floor nearest {@code around} outside the assembly, the courtyard and the altar. */
        BlockPos floorNear(BlockPos around) {
            var plan = LobbyWorld.open(server).plan();
            Predicate<BlockPos> outside = pos -> !in(plan, LobbyFunction.ASSEMBLY, pos) && !in(plan, LobbyFunction.COURTYARD, pos)
                    && !in(plan, LobbyFunction.ALTAR_PAD, pos) && !pos.equals(around);
            int radius = 48;
            BlockPos best = null;
            for (int dy = -3; dy <= 3; dy++) for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                var pos = around.offset(dx, dy, dz);
                if (best != null && pos.distSqr(around) >= best.distSqr(around)) continue;
                if (standable(pos) && outside.test(pos)) best = pos;
            }
            if (best == null) throw new AssertionError("No camp floor for the fixture near " + around);
            return best;
        }

        final class Peer {
            final GameProfile profile;
            final TestClient client;
            ServerPlayer player;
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
            /** Stands on the camp floor nearest {@code other}, outside every zone that would admit or turn it away. */
            void besides(ServerPlayer other) {
                var at = Vec3.atBottomCenterOf(floorNear(other.blockPosition()));
                current().teleportTo(lobby, at.x, at.y, at.z, Set.of(), 0, 0, true);
            }
            void disconnect() { client.disconnect(Component.literal("营地替身回归")); }
        }
    }
}
