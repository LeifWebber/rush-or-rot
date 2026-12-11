package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.lobby.plan.Cell;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.LobbyPlan;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.lobby.plan.Seat;
import dev.rushorrot.core.lobby.plan.Zone;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.lobby.CampErrands;
import dev.rushorrot.lobby.HumanEntry;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.lobby.RevivalAltar;
import dev.rushorrot.notice.Notices;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.protection.ProtectionRuntime;
import dev.rushorrot.revival.RevivalTotems;
import dev.rushorrot.revival.TotemDrops;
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
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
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
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Issue #161 on the production camp, through a hardcore round: an altar of seats alone (a bed of rebirth and a cushion),
 * swapped into the live plan. A monster holding a revival totem sees the beam over the bed, starts the rite by sitting
 * or lying down, cancels it by getting up without spending its totem, and revives after lying the full time, the bed
 * free again; a monster without a totem may neither lie nor sit there, and is told why.
 */
public final class AltarSeatGameTest {
    @GameTest(maxTicks = 60000)
    public void aBedOfRebirthRevivesWhoLiesInItWithATotem(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.ALTAR_SEATS)) { test.succeed(); return; }
        var f = new Fixture(test);
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(LobbyWorld.open(f.server).ready()
                        && RoundRuntime.sessionState(f.server).filter(state -> state == RoundSession.State.OPEN).isPresent(), "Camp ready"))
                .thenExecute(f::bind);
        for (var peer : f.peers()) peer.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle(), "Round adapters ready"))
                .thenExecute(() -> {
                    for (var peer : f.peers()) {
                        test.assertTrue(HumanEntry.pull(peer.player).isEmpty(), "Pulled into the assembly: " + peer.profile.name());
                        peer.client.acknowledge();
                    }
                })
                .thenWaitUntil(() -> f.await(f.peers().stream().allMatch(f::ready) && f.round().phase() == RoundPhase.COUNTDOWN && f.idle(), "Everyone prepares"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && f.idle()
                        && f.peers().stream().noneMatch(peer -> PlayerProfiles.isLocked(peer.current())), "The round runs"))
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
                .thenWaitUntil(() -> {
                    // A takes the totem C's life released, once its pickup delay has passed.
                    f.floorTotem().ifPresent(item -> TotemDrops.touch(f.a.current(), item));
                    f.await(f.participant(f.a).revivalCharges() == 1 && f.idle(), "A takes the floor totem");
                })
                .thenExecute(() -> f.kill(f.a))
                .thenWaitUntil(() -> f.await(f.inCamp(f.a) && f.participant(f.a).revivalCharges() == 1, "A falls with its totem and enters the monster camp"))
                .thenExecute(() -> {
                    f.setUp();
                    test.assertValueEqual(f.participant(f.c).revivalCharges(), 0, "C holds no totem");
                    f.a.walkTo(f.bedSpot.south());
                })
                .thenWaitUntil(() -> f.await(f.a.arrived(), "A beside the bed of rebirth"))
                .thenExecute(() -> {
                    var base = CampErrands.altarBase(f.world().plan(), f.a.player.position()).orElseThrow();
                    test.assertValueEqual(base, f.bed().anchor(), "The beam rises from the bed's anchor");
                    f.a.client.clearPackets();
                })
                .thenWaitUntil(() -> f.await(f.a.client.packets(ClientboundLevelParticlesPacket.class).stream()
                        .anyMatch(p -> p.particle().getType() == ParticleTypes.END_ROD
                                && Math.abs(p.x() - f.bed().anchor().x()) < 1e-6 && Math.abs(p.z() - f.bed().anchor().z()) < 1e-6),
                        "The totem holder sees the beam over the bed"))
                // A bed and a cushion make the altar neither something to stand on nor to lie in: the totem says "stay".
                .thenWaitUntil(() -> f.await(f.totemUsage(f.a).equals("在祭坛待满 " + RevivalAltar.DWELL_TICKS / 20 + " 秒，重返人间"),
                        "A's totem tells to stay at the altar, neither standing nor lying"))
                // A monster without a totem may neither lie nor sit at the altar.
                .thenExecute(() -> f.c.walkTo(f.bedSpot.south().east()))
                .thenWaitUntil(() -> f.await(f.c.arrived(), "C beside the bed"))
                .thenExecute(() -> {
                    f.c.client.clearPackets();
                    f.c.useBed(f.bedSpot);
                    test.assertTrue(!f.c.player.isSleeping(), "A monster without a totem cannot lie in the altar's bed");
                })
                .thenWaitUntil(() -> f.await(f.c.actionBar("你没有复生图腾"), "The bed says why"))
                .thenExecute(() -> f.c.walkTo(f.cushionSpot.south()))
                .thenWaitUntil(() -> f.await(f.c.arrived(), "C beside the altar's cushion"))
                .thenExecute(() -> {
                    f.c.client.clearPackets();
                    f.c.interact(f.cushion);
                    test.assertTrue(!f.c.player.isPassenger(), "A monster without a totem cannot sit on the altar's cushion");
                    f.c.walkTo(f.bedSpot.south().east());
                })
                .thenWaitUntil(() -> f.await(f.c.actionBar("你没有复生图腾") && f.c.arrived(), "The cushion says why"))
                // Sitting is being at the altar; getting up cancels and spends nothing.
                .thenExecute(() -> f.a.walkTo(f.cushionSpot.south()))
                .thenWaitUntil(() -> f.await(f.a.arrived(), "A beside the altar's cushion"))
                .thenExecute(() -> {
                    f.a.interact(f.cushion);
                    test.assertTrue(f.a.player.getVehicle() == f.cushion, "A sits on the altar's cushion");
                })
                .thenWaitUntil(() -> f.await(RevivalAltar.channeling(f.a.player) && f.hint(f.a).equals("复生仪式进行中 · 潜行起身取消"),
                        "Sitting at the altar starts the rite, which tells how to cancel from a seat"))
                .thenExecute(() -> f.a.sneak(true))
                .thenWaitUntil(() -> f.await(!f.a.player.isPassenger(), "A gets up"))
                .thenExecute(() -> f.a.sneak(false))
                .thenWaitUntil(() -> f.await(!RevivalAltar.channeling(f.a.player), "Getting up cancels the rite"))
                .thenExecute(() -> {
                    test.assertTrue(f.participant(f.a).revivalCharges() == 1 && f.participant(f.a).role() == ParticipantRole.MONSTER_LOBBY,
                            "A cancelled rite spends nothing");
                    f.a.walkTo(f.bedSpot.south());
                })
                // Lying is being at the altar; leaving the bed cancels and spends nothing.
                .thenWaitUntil(() -> f.await(f.a.arrived(), "A back beside the bed"))
                .thenExecute(() -> {
                    f.a.useBed(f.bedSpot);
                    test.assertTrue(f.a.player.isSleeping(), "A monster with a totem lies down in the bed of rebirth at noon");
                })
                .thenWaitUntil(() -> f.await(RevivalAltar.channeling(f.a.player) && f.hint(f.a).equals("复生仪式进行中 · 点击“离开床”取消"),
                        "Lying at the altar starts the rite, which tells how to cancel from a bed"))
                .thenExecute(() -> {
                    f.a.player.connection.handlePlayerCommand(new ServerboundPlayerCommandPacket(f.a.player, ServerboundPlayerCommandPacket.Action.STOP_SLEEPING));
                    test.assertTrue(!f.a.player.isSleeping(), "A leaves the bed");
                })
                .thenWaitUntil(() -> f.await(!RevivalAltar.channeling(f.a.player), "Leaving the bed cancels the rite"))
                .thenExecute(() -> {
                    test.assertTrue(f.participant(f.a).revivalCharges() == 1 && f.participant(f.a).role() == ParticipantRole.MONSTER_LOBBY,
                            "A cancelled rite spends nothing");
                    test.assertFalse(f.bedOccupied(), "The bed is free again");
                    f.a.walkTo(f.bedSpot.south());
                })
                .thenWaitUntil(() -> f.await(f.a.arrived(), "A beside the bed once more"))
                .thenExecute(() -> {
                    f.life = f.participant(f.a).lifeSequence();
                    f.a.useBed(f.bedSpot);
                    test.assertTrue(f.a.player.isSleeping(), "A lies down again");
                })
                .thenWaitUntil(() -> f.await(f.participant(f.a).role() == ParticipantRole.HUMAN_ACTIVE && f.participant(f.a).lifeSequence() == f.life + 1
                        && !PlayerProfiles.isLocked(f.a.current()) && f.idle(), "Lying the full time revives A"))
                .thenExecute(() -> {
                    var a = f.a.current();
                    test.assertValueEqual(f.participant(f.a).revivalCharges(), 0, "The revival spent the one totem");
                    test.assertTrue(!LobbyWorld.isLobby(a.level()) && !a.isSleeping() && !a.isPassenger(), "A wakes standing in the challenge");
                    test.assertFalse(f.bedOccupied(), "The bed of rebirth is free again");
                    f.restore();
                    f.cushion.discard();
                    for (var peer : f.peers()) peer.disconnect();
                })
                .thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final AtomicLong clock = new AtomicLong(System.nanoTime());
        final Peer a, b, c;
        RoundSession session;
        ServerLevel lobby;
        LobbyPlan original;
        BlockPos bedSpot, cushionSpot;
        Entity cushion;
        ServerLevel deathLevel;
        Vec3 deathAt;
        int life;
        String lastStage;
        int stageStarted;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("AltarA"); b = new Peer("AltarB"); c = new Peer("AltarC");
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
                System.out.println("Altar seat stage: " + stage);
            }
            if (!condition && server.getTickCount() - stageStarted > 6000) throw new IllegalStateException("Altar seat stage timed out: " + stage
                    + "; " + RoundRuntime.status(server) + "; " + peers().stream().map(this::describe).toList());
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }
        dev.rushorrot.core.round.RoundSnapshot round() { return session.snapshot().orElseThrow(); }
        boolean idle() { return !session.mutationPending(); }
        Participant participant(Peer peer) { return round().participants().get(peer.profile.id()); }
        boolean ready(Peer peer) { var p = participant(peer); return p != null && p.ready(); }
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
        java.util.Optional<ItemEntity> floorTotem() {
            return deathLevel.getEntitiesOfClass(ItemEntity.class, new AABB(BlockPos.containing(deathAt)).inflate(8),
                    item -> RevivalTotems.is(item.getItem())).stream().findFirst();
        }
        /** What a timed-out stage saw of {@code peer}: where it is, what it rides, its rite and its action bar line. */
        String describe(Peer peer) {
            var player = peer.player;
            if (player == null) return "?";
            return player.getScoreboardName() + "{lobby=" + LobbyWorld.isLobby(player.level()) + ", vehicle=" + player.getVehicle()
                    + ", sleeping=" + player.isSleeping() + ", channeling=" + RevivalAltar.channeling(player)
                    + ", altar=" + LobbyInteractions.get(server).flatMap(r -> r.hints(player).offered("altar", System.nanoTime() / 1_000_000)).orElse("")
                    + ", landings=" + dev.rushorrot.world.FarLandings.prepared(server) + ", bar="
                    + LobbyInteractions.get(server).flatMap(r -> r.hints(player).current(System.nanoTime() / 1_000_000)).orElse("") + "}";
        }
        /**
         * The first description line of the revival totem {@code peer} holds, which is also its held hint; {@code "?"}
         * and the line when the two differ, empty without a totem.
         */
        String totemUsage(Peer peer) {
            var player = peer.current();
            var inventory = player.getInventory();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                var stack = inventory.getItem(i);
                if (!RevivalTotems.is(stack)) continue;
                var line = stack.get(DataComponents.LORE).lines().getFirst().getString();
                return RevivalTotems.heldHint(player, stack).map(hint -> Notices.format(hint).getString()).filter(line::equals).orElse("?" + line);
            }
            return "";
        }
        /**
         * The altar's own action bar line for the player now. Not the line on top of the bar: one-shot notices outrank
         * it for seconds of wall-clock time (the witch's call, and the camp arrival's altar line when its sequence ends
         * after the player already sat down), while a rite lasts 80 ticks however fast the server runs them. The
         * altar's line itself holds for 150 ms, renewed on every altar tick; a test step runs a tick later, which under
         * load is longer than that, so the altar ticks once more first, as LobbyRuntimeGameTest does. Within a rite
         * that only adds one dwell tick.
         */
        String hint(Peer peer) {
            RevivalAltar.tick(server, round(), session);
            return LobbyInteractions.get(server).orElseThrow().hints(peer.player).offered("altar", System.nanoTime() / 1_000_000).orElse("");
        }
        Seat.Bed bed() { return new Seat.Bed(new Cell(bedSpot.getX(), bedSpot.getY(), bedSpot.getZ() - 1)); }
        boolean bedOccupied() { return lobby.getBlockState(bedSpot.north()).getValue(AbstractBedBlock.OCCUPIED); }

        /**
         * A bed (its foot at {@code bedSpot}, facing north) and a cushion on free camp floor, apart from each other and
         * outside the assembly, are all of the altar; the plan loses its altar pads.
         */
        void setUp() {
            lobby = world().holdingLevel();
            test.assertTrue(ProtectionRuntime.protectedLevel(lobby), "The camp is sealed by its production protection");
            original = world().plan();
            Predicate<BlockPos> outside = pos -> !original.inZone(LobbyFunction.ASSEMBLY, pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5, true);
            var used = new ArrayList<BlockPos>();
            var central = BlockPos.containing(LobbyPlanFixtures.outsideAssembly(server));
            bedSpot = free(central, 10, used, outside, 2);
            var bedHead = bedSpot.north();
            cushionSpot = free(central, 12, used, outside.and(pos -> pos.distManhattan(bedHead) >= 7), 1);
            ProtectionRuntime.ownedWrite(lobby, () -> ProtectionGameTest.placeBed(lobby, bedSpot, Direction.NORTH));
            cushion = spawn(EntityTypes.CUSHION, Vec3.atBottomCenterOf(cushionSpot));
            cushion.addTag(MarkerTags.FUNCTION + LobbyFunction.ALTAR_PAD.id());
            var zones = new EnumMap<LobbyFunction, List<Zone>>(LobbyFunction.class);
            zones.putAll(original.zones()); zones.remove(LobbyFunction.ALTAR_PAD);
            set(new LobbyPlan(original.bounds(), original.triggers(), original.models(), original.points(), zones,
                    original.altarLights(), original.texts(), original.seats()).withSeats(LobbyFunction.ALTAR_PAD,
                    List.of(bed(), new Seat.Ride(new Point(cushion.getX(), cushion.getY(), cushion.getZ(), cushion.getYRot()), 1))));
        }
        void restore() { set(original); }
        void set(LobbyPlan plan) {
            try { var field = LobbyWorld.class.getDeclaredField("plan"); field.setAccessible(true); field.set(world(), plan); }
            catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        /** The free cell nearest {@code around} where {@code cells} cells northwards (and the cell south) are standable, clear of {@code used}. */
        BlockPos free(BlockPos around, int radius, List<BlockPos> used, Predicate<BlockPos> where, int cells) {
            BlockPos best = null;
            for (int dy = -1; dy <= 1; dy++) for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                var pos = around.offset(dx, dy, dz);
                if (best != null && pos.distSqr(around) >= best.distSqr(around)) continue;
                boolean ok = standable(pos.south()) && standable(pos.south().east()) && used.stream().noneMatch(taken -> taken.distManhattan(pos.south()) < 2);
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
            /** The live body: a death replaces it. */
            ServerPlayer current() {
                var live = server.getPlayerList().getPlayer(profile.id());
                if (live != null) player = live;
                return player;
            }
            /** Teleports beside {@code cell}, as walking there would end; the client confirms on its next tick. */
            void walkTo(BlockPos cell) {
                destination = Vec3.atBottomCenterOf(cell);
                current().teleportTo(lobby, destination.x, destination.y, destination.z, Set.of(), 0, 0, true);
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
            void disconnect() { client.disconnect(Component.literal("祭坛席位回归")); }
        }
    }
}
