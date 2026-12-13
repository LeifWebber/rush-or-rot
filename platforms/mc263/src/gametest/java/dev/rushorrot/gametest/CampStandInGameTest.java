package dev.rushorrot.gametest;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.lobby.CampStandIn;
import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.lobby.plan.Point;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.lobby.CampStandIns;
import dev.rushorrot.lobby.LobbyInteractions;
import dev.rushorrot.lobby.LobbyRuntime;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.observe.Observation;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.protection.ProtectionRuntime;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.TrailParticleOption;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

/**
 * docs/plan/营地替身.md 2-7 on the production camp, through a hardcore round with test arenas. Humans A (overworld) and B
 * (nether) are hunted; C is the camp monster under test; D, another camp monster, watches the courtyard. In order:
 * C waiting for A draws a grey tether from its own body and leaves no stand-in; C watching A leaves a stand-in raising a
 * spyglass, tied in white to A's figure, then to B's after D-key; a click on it says what C does; holding jump turns
 * the watch into a sortie, the stand-in staying put in its sortie look, tied in red, its plaque showing the body's
 * health; a wound flashes it; a deliberate return lands on it, or on a courtyard landing when it is walled in; a fall
 * shatters it; a disconnect puffs it away.
 */
public final class CampStandInGameTest {
    private static final int GREY = 0xA0A0A0, WHITE = 0xFFFFFF, RED = 0xFF4040;
    private static final byte USING_MAIN_HAND = 1;

    @GameTest(maxTicks = 60000)
    public void standInsShowWhatCampMonstersAreDoing(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_STAND_IN_BODIES)) { test.succeed(); return; }
        var f = new Fixture(test);
        test.onEachTick(f::tick);
        var s = test.startSequence().thenWaitUntil(() -> f.await(RoundRuntime.sessionState(f.server)
                .filter(v -> v == RoundSession.State.OPEN).isPresent() && LobbyWorld.open(f.server).ready(), "bootstrap"))
                .thenExecute(f::bind);
        for (var p : f.peers) p.login(s);
        s.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle(), "worlds ready"))
                .thenExecute(() -> f.peers.forEach(p -> SpatialInputFixtures.enterAssembly(p.player)))
                .thenWaitUntil(() -> f.await(f.peers.stream().allMatch(p -> p.participant() != null && p.participant().ready()) && f.idle(), "four ready"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(31)))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && f.idle()
                        && f.peers.stream().allMatch(p -> !PlayerProfiles.isLocked(p.player)), "four admitted humans"))
                .thenExecute(f::arenas)
                .thenWaitUntil(() -> f.await(f.arenasTicking(), "arenas ticking"))
                .thenExecute(() -> { f.move(f.a, 0); f.move(f.b, 1); f.move(f.c, 2); f.move(f.d, 2); f.kill(f.c); })
                .thenWaitUntil(() -> f.await(f.lobby(f.c), "C falls into the camp"))
                .thenExecute(() -> f.kill(f.d))
                .thenWaitUntil(() -> f.await(f.lobby(f.d), "D falls into the camp"))
                .thenExecute(() -> {
                    f.clearOpeningDrops();
                    f.c.player = f.c.current(); f.d.player = f.d.current();
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(46));
                })
                .thenWaitUntil(() -> f.await(f.idle() && f.c.participant().monsterCooldownNanos() == 0
                        && f.figure(f.d, f.a).isPresent() && f.figure(f.d, f.b).isPresent(), "C may hunt; D's courtyard shows A and B"))
                // Waiting: the body is still in camp, so the grey tether starts at C itself and there is no stand-in.
                .thenExecute(() -> {
                    f.useSearchClock(); f.moveVoid(f.a, 0);
                    f.d.client.clearPackets();
                    f.c.hunt(f.a);
                    test.assertTrue(f.searches().containsKey(f.c.id()), "C waits for a landing beside A");
                })
                .thenWaitUntil(() -> f.await(f.tether(f.d, GREY, f.c.player.position(), f.a), "D sees C's grey tether from C's body to A's figure"))
                .thenExecute(() -> {
                    test.assertTrue(f.standIns().standIn(f.c.id()).isEmpty() && f.standIns().view(f.d.player).isEmpty(), "Waiting in camp leaves no stand-in");
                    f.searchClock.addAndGet(1_000_000_000L); f.c.hunt(f.a);
                    test.assertTrue(f.searches().isEmpty(), "A second click cancels the wait");
                    f.move(f.a, 0);
                })
                // Watching: a stand-in raising a spyglass where C left, tied in white to A's figure.
                .thenExecute(() -> {
                    f.d.client.clearPackets();
                    f.c.watch(f.a);
                    test.assertTrue(Observation.observing(f.c.player), "C watches A");
                    var home = Observation.watching(f.c.player).orElseThrow().home();
                    var stand = f.standIns().standIn(f.c.id()).orElseThrow();
                    test.assertTrue(f.flat(stand, home) <= 1.5 && Math.abs(stand.y() - home.y) < 1, "The stand-in stands where C left: " + stand + " / " + home);
                    f.home = stand;
                })
                .thenWaitUntil(() -> f.await(f.statue(f.d, f.c).isPresent() && f.spawnedNear(f.d, f.statue(f.d, f.c).getAsInt(), f.home)
                        && f.wore(f.d, f.statue(f.d, f.c).getAsInt(), EquipmentSlot.MAINHAND, Items.SPYGLASS)
                        && f.wore(f.d, f.statue(f.d, f.c).getAsInt(), EquipmentSlot.HEAD, Items.ZOMBIE_HEAD)
                        && f.using(f.d, f.statue(f.d, f.c).getAsInt()) && f.tether(f.d, WHITE, f.at(f.home), f.a),
                        "D sees C's stand-in raise a spyglass, wear a zombie head and tie in white to A"))
                // D-key: the watch moves to B, and the tether with it.
                .thenExecute(() -> {
                    f.d.client.clearPackets();
                    f.c.input(new Input(false, false, false, true, false, false, false));
                    f.c.input(new Input(false, false, false, false, false, false, false));
                    test.assertTrue(f.c.player.getCamera() == f.b.player, "D moves C's camera to B");
                })
                .thenWaitUntil(() -> f.await(f.tether(f.d, WHITE, f.at(f.home), f.b), "The white tether turns to B's figure"))
                // A click says what C does.
                .thenExecute(() -> {
                    f.d.player.teleportTo(f.lobbyLevel(), f.home.x(), f.home.y(), f.home.z(), Set.of(), 0, 0, true);
                    f.d.client.acknowledge();
                    f.d.client.clearPackets();
                    HuntInputFixtures.click(f.d.player, f.statue(f.d, f.c).getAsInt(), InteractionHand.MAIN_HAND);
                })
                .thenWaitUntil(() -> f.await(f.actionBar(f.d, CampStandIn.describe(f.c.client.name(), new CampStandIn.Status(Optional.empty(),
                        Optional.of(new CampStandIn.Target(f.b.id(), f.b.client.name())), Optional.empty())).orElseThrow()),
                        "Clicking the stand-in says C watches B"))
                // Holding jump hunts B straight from the camera: the stand-in stays, in its sortie look.
                .thenExecute(() -> {
                    f.watchStatue = f.statue(f.d, f.c).getAsInt();
                    f.d.client.clearPackets();
                    f.c.input(new Input(false, false, false, false, true, false, false));
                    f.searchClock.addAndGet(3_000_000_000L);
                })
                .thenWaitUntil(() -> f.await(f.deployed(f.c, 1) && !Observation.observing(f.c.player), "C hunts B from the camera"))
                .thenExecute(() -> {
                    f.c.input(new Input(false, false, false, false, false, false, false));
                    test.assertValueEqual(f.standIns().standIn(f.c.id()).orElseThrow(), f.home, "The stand-in stays where C left to watch");
                })
                .thenWaitUntil(() -> f.await(f.statue(f.d, f.c).isPresent() && f.statue(f.d, f.c).getAsInt() != f.watchStatue
                        && f.wore(f.d, f.statue(f.d, f.c).getAsInt(), EquipmentSlot.HEAD, Items.ZOMBIE_HEAD)
                        && !f.wore(f.d, f.statue(f.d, f.c).getAsInt(), EquipmentSlot.MAINHAND, Items.SPYGLASS)
                        && f.hearts(f.d, f.statue(f.d, f.c).getAsInt()) && f.tether(f.d, RED, f.at(f.home), f.b),
                        "The stand-in lowers the spyglass, shows C's health and ties in red to B"))
                // A wound flashes it, once the landing's own spawn protection has worn off.
                .thenIdle(70)
                .thenExecute(() -> {
                    f.d.client.clearPackets();
                    f.c.player.setInvulnerableTime(0);
                    test.assertTrue(f.c.player.hurtServer((ServerLevel) f.c.player.level(), f.c.player.damageSources().generic(), 2), "C takes a wound");
                })
                .thenWaitUntil(() -> f.await(f.d.client.packets(ClientboundHurtAnimationPacket.class).stream()
                        .anyMatch(hurt -> hurt.id() == f.statue(f.d, f.c).getAsInt()), "C's wound flashes on its stand-in"))
                // A deliberate return lands on the stand-in.
                .thenExecute(() -> { f.c.player.setHealth(f.c.player.getMaxHealth()); f.returnToCamp(f.c); })
                .thenWaitUntil(() -> f.await(f.lobby(f.c) && f.standIns().standIn(f.c.id()).isEmpty(), "C returns to the camp"))
                .thenExecute(() -> {
                    f.c.player = f.c.current();
                    test.assertTrue(f.flat(f.home, f.c.player.position()) < .05 && Math.abs(f.c.player.getY() - f.home.y()) < .05,
                            "C lands on its stand-in: " + f.c.player.position() + " / " + f.home);
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(121));
                })
                .thenWaitUntil(() -> f.await(f.idle() && f.c.participant().monsterCooldownNanos() == 0, "C may hunt again"));
        // A sortie straight from camp, whose stand-in is walled in before the return.
        f.sortie(s, "walled return");
        s.thenExecute(() -> {
                    var stand = f.standIns().standIn(f.c.id()).orElseThrow();
                    test.assertTrue(f.flat(stand, f.departure) <= 1.5 && Math.abs(stand.y() - f.departure.y) < 1,
                            "The stand-in stands where C left the camp: " + stand + " / " + f.departure);
                    f.home = stand;
                    f.wall(true);
                    f.returnToCamp(f.c);
                })
                .thenWaitUntil(() -> f.await(f.lobby(f.c) && f.standIns().standIn(f.c.id()).isEmpty(), "C returns to a walled-in stand-in"))
                .thenExecute(() -> {
                    f.c.player = f.c.current();
                    test.assertTrue(LobbyPlanFixtures.atLanding(LobbyWorld.open(f.server).plan(), Landing.MONSTER, f.c.player.position()),
                            "A walled-in stand-in sends C to a courtyard landing: " + f.c.player.position());
                    f.wall(false);
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(121));
                })
                .thenWaitUntil(() -> f.await(f.idle() && f.c.participant().monsterCooldownNanos() == 0, "C may hunt a third time"));
        // A fall shatters the stand-in.
        f.sortie(s, "fall");
        s.thenExecute(() -> { f.fallen = f.statue(f.d, f.c).getAsInt(); f.d.client.clearPackets(); f.kill(f.c); })
                .thenWaitUntil(() -> f.await(f.lobby(f.c) && f.standIns().standIn(f.c.id()).isEmpty() && f.removed(f.d, f.fallen)
                        && f.heard(f.d, SoundEvents.ARMOR_STAND_BREAK), "C's fall shatters its stand-in"))
                .thenExecute(() -> {
                    test.assertTrue(f.d.client.packets(ClientboundLevelParticlesPacket.class).stream()
                            .anyMatch(p -> p.particle().getType() == ParticleTypes.ITEM), "The stand-in breaks into rotten flesh");
                    f.c.player = f.c.current();
                    f.clock.addAndGet(TimeUnit.SECONDS.toNanos(121));
                })
                .thenWaitUntil(() -> f.await(f.idle() && f.c.participant().monsterCooldownNanos() == 0
                        && f.c.participant().huntLocks().isEmpty(), "C may hunt a fourth time"));
        // Leaving in mid-air: the stand-in comes down to the floor below. A sneak ends the watch normally: no smoke.
        s.thenExecute(() -> {
                    var selection = HuntInputFixtures.model(f.c.client, f.a.id());
                    f.floor = f.c.player.position();
                    f.c.player.teleportTo(f.lobbyLevel(), f.floor.x, f.floor.y + 3, f.floor.z, Set.of(), 0, 0, true);
                    f.c.client.acknowledge();
                    f.d.client.clearPackets();
                    f.c.player.connection.handleAttack(new ServerboundAttackPacket(selection.entityId()));
                    f.c.client.acknowledge();
                    test.assertTrue(Observation.observing(f.c.player), "C starts watching A from mid-air");
                    var stand = f.standIns().standIn(f.c.id()).orElseThrow();
                    test.assertTrue(stand.y() < f.floor.y + .5 && stand.y() > f.floor.y - 1.1 && f.flat(stand, f.floor) <= 1.5,
                            "The stand-in stands on the floor under where C left in mid-air: " + stand + " / " + f.floor);
                    f.home = stand;
                })
                .thenWaitUntil(() -> f.await(f.statue(f.d, f.c).isPresent() && f.spawnedNear(f.d, f.statue(f.d, f.c).getAsInt(), f.home),
                        "D sees the stand-in of C's mid-air departure on the floor"))
                .thenExecute(() -> {
                    f.fallen = f.statue(f.d, f.c).getAsInt();
                    f.d.client.clearPackets();
                    f.c.input(new Input(false, false, false, false, false, true, false));
                    f.c.input(new Input(false, false, false, false, false, false, false));
                    test.assertFalse(Observation.observing(f.c.player), "A sneak ends the watch");
                })
                .thenWaitUntil(() -> f.await(f.standIns().standIn(f.c.id()).isEmpty() && f.removed(f.d, f.fallen), "The watch's stand-in goes"))
                .thenExecute(() -> test.assertFalse(f.d.client.packets(ClientboundLevelParticlesPacket.class).stream()
                        .anyMatch(p -> p.particle().getType() == ParticleTypes.POOF), "A watch that ends normally leaves without smoke"));
        // A disconnect puffs it away, without a sound.
        f.sortie(s, "disconnect");
        s.thenExecute(() -> { f.fallen = f.statue(f.d, f.c).getAsInt(); f.d.client.clearPackets(); f.c.disconnect(); })
                .thenWaitUntil(() -> f.await(f.standIns().standIn(f.c.id()).isEmpty() && f.removed(f.d, f.fallen)
                        && f.d.client.packets(ClientboundLevelParticlesPacket.class).stream().anyMatch(p -> p.particle().getType() == ParticleTypes.POOF),
                        "C's disconnect puffs its stand-in away"))
                .thenExecute(() -> test.assertFalse(f.heard(f.d, SoundEvents.ARMOR_STAND_BREAK), "Only a fall shatters a stand-in"));
        // C comes back, hunts once more, and the round fails under it: no stand-in outlives the race.
        f.c.login(s);
        // The cooldown only runs while C is online in the camp: skip it only once the round has seen C come back.
        s.thenWaitUntil(() -> f.await(f.lobby(f.c) && f.c.participant().online(), "C reconnects into the camp"))
                .thenExecute(() -> { f.c.player = f.c.current(); f.clock.addAndGet(TimeUnit.SECONDS.toNanos(121)); })
                .thenWaitUntil(() -> f.await(f.idle() && f.c.participant().monsterCooldownNanos() == 0
                        && f.c.participant().huntLocks().isEmpty(), "C may hunt after reconnecting"));
        f.sortie(s, "failed settlement");
        s.thenExecute(() -> { f.fallen = f.statue(f.d, f.c).getAsInt(); f.d.client.clearPackets(); f.kill(f.a); })
                .thenWaitUntil(() -> f.await(f.idle() && f.a.participant().role() != ParticipantRole.HUMAN_ACTIVE, "A falls"))
                .thenExecute(() -> f.kill(f.b))
                .thenWaitUntil(() -> f.await(f.idle() && f.b.participant().role() != ParticipantRole.HUMAN_ACTIVE, "B, the last human, falls"))
                // A rescue may still be open for a totem on the ground: let it run out.
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.HOURS.toNanos(1)))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.SETTLING && f.standIns().standIn(f.c.id()).isEmpty()
                        && f.removed(f.d, f.fallen), "The failed round takes C's stand-in down"))
                .thenIdle(20)
                .thenExecute(() -> {
                    test.assertTrue(f.standIns().standIn(f.c.id()).isEmpty() && f.standIns().view(f.d.player).isEmpty(),
                            "No stand-in comes back while the round settles");
                    for (var p : f.peers) if (p.current() != null) p.disconnect();
                })
                .thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test; final MinecraftServer server;
        final Peer a, b, c, d;
        final List<Peer> peers;
        final AtomicLong clock = new AtomicLong(System.nanoTime()), searchClock = new AtomicLong(1_000_000_000L);
        final ServerLevel[] levels = new ServerLevel[3]; final Vec3[] anchor = new Vec3[3];
        RoundSession session; PlayerProfiles profiles; RoundWorldBundle worlds;
        String stage; int stageAt;
        /** Where C's stand-in stands now; where C stood when it left the camp on a sortie. */
        Point home; Vec3 departure;
        int watchStatue, fallen;
        /** Where C stood on the camp floor before it rose into the air to start watching. */
        Vec3 floor;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("BodyA"); b = new Peer("BodyB"); c = new Peer("BodyC"); d = new Peer("BodyD");
            peers = List.of(a, b, c, d);
        }
        void bind() {
            session = service("SESSIONS", RoundSession.class); profiles = service("PROFILES", PlayerProfiles.class);
            set(session, "clock", (MonotonicClock) clock::get);
        }
        void tick() {
            clock.accumulateAndGet(System.nanoTime(), Math::max);
            for (var p : peers) if (p.client.connected()) p.client.acknowledge();
        }
        void await(boolean ok, String text) {
            if (!Objects.equals(stage, text)) { stage = text; stageAt = server.getTickCount(); System.out.println("CAMP_STAND_IN_STAGE: " + text + "; tick=" + server.getTickCount()); }
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            if (!ok && server.getTickCount() - stageAt > 2000) throw new IllegalStateException("Stage timed out: " + text + ", state=" + RoundRuntime.status(server));
            test.assertTrue(ok, text + ": " + RoundRuntime.status(server));
        }
        RoundSnapshot round() { return RoundRuntime.snapshot(server).orElseThrow(); }
        boolean idle() { return !session.mutationPending(); }
        CampStandIns standIns() { return LobbyInteractions.get(server).orElseThrow().standIns(); }
        ServerLevel lobbyLevel() { return LobbyWorld.open(server).holdingLevel(); }

        // ---- The round ---------------------------------------------------------------------------------------------

        /** C hunts B straight from camp until it lands, its stand-in shown to D with the health on its plaque. */
        void sortie(GameTestSequence s, String why) {
            s.thenExecute(() -> {
                        move(b, 1);
                        searchClock.addAndGet(3_000_000_000L);
                        c.hunt(b);
                        departure = c.player.position();
                        test.assertTrue(searches().containsKey(c.id()), "C hunts B (" + why + ")");
                        d.client.clearPackets();
                    })
                    .thenWaitUntil(() -> await(deployed(c, 1), "C lands beside B (" + why + ")"))
                    .thenWaitUntil(() -> await(statue(d, c).isPresent() && spawnedNear(d, statue(d, c).getAsInt(), standIns().standIn(c.id()).orElseThrow())
                            && wore(d, statue(d, c).getAsInt(), EquipmentSlot.HEAD, Items.ZOMBIE_HEAD) && hearts(d, statue(d, c).getAsInt())
                            && tether(d, RED, at(standIns().standIn(c.id()).orElseThrow()), b),
                            "D sees C's sortie stand-in with its health, tied in red to B (" + why + ")"));
        }
        /** A deliberate return: the echo shard's channel, aged to its end. */
        void returnToCamp(Peer p) {
            test.assertTrue(LobbyRuntime.useReturn(p.player), "The return channel starts");
            try {
                Object binding = binding();
                @SuppressWarnings("unchecked") var channels = (Map<UUID, Object>) field(binding, "channels");
                Object old = channels.get(p.id());
                var constructor = old.getClass().getDeclaredConstructors()[0]; constructor.setAccessible(true);
                var participant = p.participant();
                channels.put(p.id(), constructor.newInstance(p.player, p.player.level(), System.nanoTime() - TimeUnit.SECONDS.toNanos(60),
                        participant.lifeSequence(), participant.monsterDeploymentSequence(), false));
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        /** What the cells a body standing on C's stand-in takes held before {@link #wall} filled them. */
        net.minecraft.world.level.block.state.BlockState[] walled;
        /** Fills the cells a body standing on C's stand-in would take, or puts back what they held. */
        void wall(boolean filled) {
            var camp = lobbyLevel();
            var feet = BlockPos.containing(home.x(), home.y() + .01, home.z());
            var cells = List.of(feet, feet.above());
            if (filled) walled = cells.stream().map(camp::getBlockState).toArray(net.minecraft.world.level.block.state.BlockState[]::new);
            ProtectionRuntime.ownedWrite(camp, () -> {
                for (int i = 0; i < cells.size(); i++) camp.setBlockAndUpdate(cells.get(i), filled ? Blocks.STONE.defaultBlockState() : walled[i]);
            });
        }
        void arenas() {
            worlds = service("WORLDS", RoundWorldBundle.class);
            var kinds = List.of(Level.OVERWORLD, Level.NETHER, Level.END);
            for (int i = 0; i < 3; i++) {
                var level = levels[i] = worlds.level(kinds.get(i));
                level.getGameRules().set(GameRules.SPAWN_MOBS, false, server);
                var center = new BlockPos(worlds.spawn().getX() + 256, i == 0 ? 220 : 80, worlds.spawn().getZ() + 256);
                anchor[i] = Vec3.atBottomCenterOf(center);
                var ticket = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION | TicketType.FLAG_KEEP_DIMENSION_ACTIVE);
                level.getChunkSource().addTicketWithRadius(ticket, new ChunkPos(center.getX() >> 4, center.getZ() >> 4), 7);
                // Isolated fixture arenas only. Production search never generates chunks or terrain.
                for (int x = -67; x <= 67; x++) for (int z = -67; z <= 67; z++) {
                    var feet = center.offset(x, 0, z); level.setBlock(feet.below(), Blocks.STONE.defaultBlockState(), 2);
                    for (int y = 0; y < 3; y++) level.setBlock(feet.above(y), Blocks.AIR.defaultBlockState(), 2);
                    level.setBlock(feet.above(3), Blocks.STONE.defaultBlockState(), 2);
                }
            }
        }
        boolean arenasTicking() {
            for (int i = 0; i < 3; i++) for (int x : new int[]{-67, 67}) for (int z : new int[]{-67, 67})
                if (!levels[i].isPositionEntityTicking(BlockPos.containing(anchor[i]).offset(x, 0, z))) return false;
            return true;
        }
        /** The opening deaths of C and D each left an unclaimed totem in the End arena; nobody may collect them. */
        void clearOpeningDrops() {
            var floor = levels[2].getEntities(net.minecraft.world.level.entity.EntityTypeTest.forClass(net.minecraft.world.entity.item.ItemEntity.class),
                    new net.minecraft.world.phys.AABB(BlockPos.containing(anchor[2])).inflate(8),
                    item -> dev.rushorrot.revival.RevivalTotems.is(item.getItem()));
            floor.forEach(net.minecraft.world.entity.Entity::discard);
            test.assertValueEqual(a.participant().revivalCharges(), 0, "A never stood where they fell");
        }
        void move(Peer p, int dimension) { var pos = anchor[dimension]; p.player.teleportTo(levels[dimension], pos.x, pos.y, pos.z, Set.of(), 0, 0, true); p.client.acknowledge(); }
        void moveVoid(Peer p, int dimension) { var pos = anchor[dimension].add(1800, 80, 1800); p.player.teleportTo(levels[dimension], pos.x, pos.y, pos.z, Set.of(), 0, 0, true); p.client.acknowledge(); }
        void kill(Peer p) { test.assertTrue(p.player.hurtServer((ServerLevel) p.player.level(), p.player.damageSources().genericKill(), Float.MAX_VALUE), "Native lethal damage accepted"); }
        boolean lobby(Peer p) {
            var body = p.current(); return idle() && p.participant().role() == ParticipantRole.MONSTER_LOBBY && body != null && body.isAlive()
                    && body.level() == LobbyWorld.open(server).holdingLevel() && profiles.isReady(p.id(), round());
        }
        boolean deployed(Peer p, int dimension) {
            return idle() && p.participant().role() == ParticipantRole.MONSTER_DEPLOYED && p.player.level() == levels[dimension]
                    && MonsterRoles.isMonster(p.player) && !PlayerProfiles.isLocked(p.player);
        }
        Object binding() { return ((Map<?, ?>) staticField(LobbyRuntime.class, "BINDINGS")).get(server); }
        @SuppressWarnings("unchecked") Map<UUID, Object> searches() { return (Map<UUID, Object>) field(binding(), "searches"); }
        void useSearchClock() { set(binding(), "searchClock", (java.util.function.LongSupplier) searchClock::get); }

        // ---- What D is shown ---------------------------------------------------------------------------------------

        /** Where {@code target}'s hunt figure stands on {@code viewer}'s courtyard page. */
        Optional<Vec3> figure(Peer viewer, Peer target) {
            return Optional.ofNullable(LobbyInteractions.get(server).orElseThrow().projections().figures(viewer.player).get(target.id()));
        }
        OptionalInt statue(Peer viewer, Peer owner) { return standIns().statue(viewer.player, owner.id()); }
        Vec3 at(Point point) { return LobbyWorld.position(point); }
        double flat(Point point, Vec3 position) { return Math.hypot(point.x() - position.x, point.z() - position.z); }
        /**
         * Whether {@code viewer} was sent a trail in {@code color} from chest height over {@code from} to chest height over
         * {@code target}'s figure on its page.
         */
        boolean tether(Peer viewer, int color, Vec3 from, Peer target) {
            var figure = figure(viewer, target).orElse(null);
            if (figure == null) return false;
            var end = figure.add(0, 1.2, 0); var start = from.add(0, 1.2, 0);
            return viewer.client.packets(ClientboundLevelParticlesPacket.class).stream().anyMatch(p -> p.particle() instanceof TrailParticleOption trail
                    && trail.color() == color && trail.target().distanceTo(end) < .6 && new Vec3(p.x(), p.y(), p.z()).distanceTo(start) < .6
                    && p.overrideLimiter() && p.alwaysShow());
        }
        boolean spawnedNear(Peer viewer, int id, Point point) {
            return viewer.client.packets(ClientboundAddEntityPacket.class).stream().anyMatch(add -> add.getId() == id && add.getType() == EntityTypes.MANNEQUIN
                    && new Vec3(add.getX(), add.getY(), add.getZ()).distanceTo(at(point)) < .01);
        }
        /** Whether {@code viewer} was last sent {@code item} in {@code slot} of entity {@code id}. */
        boolean wore(Peer viewer, int id, EquipmentSlot slot, net.minecraft.world.item.Item item) {
            return viewer.client.packets(ClientboundSetEquipmentPacket.class).stream().filter(packet -> packet.getEntity() == id)
                    .flatMap(packet -> packet.getSlots().stream()).filter(pair -> pair.getFirst() == slot)
                    .map(pair -> pair.getSecond()).reduce((first, last) -> last).map(stack -> stack.is(item)).orElse(false);
        }
        /** Whether entity {@code id}'s living flags were last sent as "using the main hand's item". */
        boolean using(Peer viewer, int id) {
            return viewer.client.packets(ClientboundSetEntityDataPacket.class).stream().filter(packet -> packet.id() == id)
                    .flatMap(packet -> packet.packedItems().stream())
                    .filter(value -> value.id() == dev.rushorrot.monster.mixin.MonsterLivingAccessor.ror$livingFlags().id())
                    .map(value -> (Byte) value.value()).reduce((first, last) -> last).filter(flags -> flags == USING_MAIN_HAND).isPresent();
        }
        /** Whether the plaque over statue {@code id} reads the body's health under the name. */
        boolean hearts(Peer viewer, int id) {
            var plaque = standIns().plaque(viewer.player, id);
            return plaque.isPresent() && PlaquePackets.lines(viewer.client, plaque.getAsInt()).stream().anyMatch(line -> line.matches("❤ \\d+/\\d+"));
        }
        boolean removed(Peer viewer, int id) {
            return viewer.client.packets(ClientboundRemoveEntitiesPacket.class).stream().anyMatch(packet -> packet.entityIds().contains(id));
        }
        boolean heard(Peer viewer, net.minecraft.sounds.SoundEvent sound) {
            return viewer.client.packets(ClientboundSoundPacket.class).stream().anyMatch(packet -> packet.getSound().value() == sound);
        }
        boolean actionBar(Peer viewer, String text) {
            return viewer.client.packets(ClientboundSetActionBarTextPacket.class).stream().anyMatch(packet -> packet.text().getString().contains(text));
        }

        // ---- Reflection --------------------------------------------------------------------------------------------

        <T> T service(String name, Class<T> type) { return type.cast(((Map<?, ?>) staticField(RoundRuntime.class, name)).get(server)); }
        static Object staticField(Class<?> type, String name) { try { var f = type.getDeclaredField(name); f.setAccessible(true); return f.get(null); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); } }
        static Object field(Object object, String name) { try { var f = object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); } }
        static void set(Object object, String name, Object value) { try { var f = object.getClass().getDeclaredField(name); f.setAccessible(true); f.set(object, value); } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); } }

        final class Peer {
            final TestClient client; ServerPlayer player;
            Peer(String name) { client = new TestClient(server, new GameProfile(UUID.randomUUID(), name)); }
            UUID id() { return client.id(); }
            Participant participant() { return round().participants().get(id()); }
            ServerPlayer current() { var live = server.getPlayerList().getPlayer(id()); if (live != null) player = live; return live; }
            void login(GameTestSequence s) {
                s.thenExecute(client::beginLogin)
                        .thenWaitUntil(() -> await(client.finishLogin(), "native login " + client.name()))
                        .thenExecute(() -> { player = client.player(); client.acknowledge(); })
                        .thenWaitUntil(() -> await(profiles.isReady(id(), round()), "profile ready " + client.name()));
            }
            void hunt(Peer target) { HuntInputFixtures.hunt(client, target.id()); client.acknowledge(); }
            void watch(Peer target) { HuntInputFixtures.watch(client, target.id()); client.acknowledge(); }
            void input(Input keys) { player.connection.handlePlayerInput(new ServerboundPlayerInputPacket(keys)); client.acknowledge(); }
            void disconnect() { client.disconnect(Component.literal("营地替身回归")); }
        }
    }
}
