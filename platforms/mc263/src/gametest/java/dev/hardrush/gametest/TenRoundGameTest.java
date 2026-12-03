package dev.hardrush.gametest;

import dev.hardrush.lobby.CampHonours;
import dev.hardrush.HardRushProperties;
import com.mojang.authlib.GameProfile;
import dev.hardrush.core.api.MonotonicClock;
import dev.hardrush.core.config.GameMode;
import dev.hardrush.core.record.ProgressWrite;
import dev.hardrush.core.round.*;
import dev.hardrush.round.RoundRuntime;
import dev.hardrush.world.LobbyWorld;
import dev.hardrush.round.RoundSession;
import dev.hardrush.book.WrittenBookPort;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.player.ProfileJournal;
import dev.hardrush.player.ProfileTagged;
import dev.hardrush.world.RoundWorldBundle;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;

/** Dedicated headless run: actual runtime listeners, native levels/login/combat, SQLite and profile IO. */
public final class TenRoundGameTest {
    private static volatile AtomicLong accelerated;

    @GameTest(maxTicks = 100000)
    public void winnerCelebrationGathersEveryoneAndEndsOnPoolTimeoutDeathOrDisconnect(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CELEBRATION)) { test.succeed(); return; }
        var f = new Fixture(test);
        test.onEachTick(() -> {
            test.assertFalse(RoundRuntime.sessionState(f.server).filter(s -> s == RoundSession.State.FAILED).isPresent(),
                    "Celebration runtime failed: " + RoundRuntime.status(f.server));
            for (var actor : List.of(f.first, f.offline, f.visitor)) {
                if (actor.player == null) continue;
                // Celebration deaths are replaced by native respawns; follow the live entity.
                var live = f.server.getPlayerList().getPlayer(actor.profile.id());
                if (live != null) actor.player = live;
                actor.client.acknowledge();
            }
        });
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(RoundRuntime.sessionState(f.server)
                .filter(s -> s == RoundSession.State.OPEN).isPresent(), "Runtime bootstrap"))
                .thenExecute(f::installClock);
        f.login(sequence, f.first); f.login(sequence, f.offline);
        int[] life = new int[1];
        f.celebrationRound(sequence, false);
        sequence.thenExecute(() -> {
            f.assertWinnerKit(f.first.player);
            var end = f.worlds.level(Level.END);
            test.assertTrue(f.offline.player.level() == end, "Nether participant is gathered into the End");
            test.assertTrue(f.offline.player.getInventory().contains(stack -> stack.is(Items.DIAMOND))
                    && f.offline.player.getItemBySlot(EquipmentSlot.CHEST).is(Items.DIAMOND_CHESTPLATE), "Gathered body keeps its own round inventory");
            test.assertFalse(f.offline.player.getInventory().contains(stack -> stack.is(Items.FIREWORK_ROCKET)), "Only the winner receives rockets");
            test.assertFalse(PlayerProfiles.isLocked(f.offline.player), "Gathered body is an ordinary survival player");
            test.assertTrue(f.offline.player.distanceToSqr(.5, f.offline.player.getY(), .5) <= 12 * 12, "Gathered body stands around the dragon pool");
        });
        // The fixture winner lands on the island after the kill; let vanilla's damage cooldown expire first.
        sequence.thenIdle(30).thenExecute(() -> {
            float health = f.first.player.getHealth();
            f.offline.player.attack(f.first.player);
            test.assertTrue(f.first.player.getHealth() < health, "Celebration allows native PvP");
            f.first.player.setHealth(f.first.player.getMaxHealth());
            life[0] = f.round().participants().get(f.offline.profile.id()).lifeSequence();
            f.portal(f.offline.player);
        });
        f.login(sequence, f.visitor);
        sequence.thenWaitUntil(() -> f.await(dev.hardrush.celebration.CelebrationRuntime.arena(f.visitor.player), "Late login is gathered as a visitor"))
                .thenExecute(() -> {
                    test.assertTrue(f.offline.player.level() == f.worlds.level(Level.END) && f.round().sequence() == 1 && f.round().phase() != RoundPhase.ROTATING,
                            "A non-winner in the pool goes nowhere and ends nothing");
                    test.assertTrue(f.visitor.player.gameMode.getGameModeForPlayer() == net.minecraft.world.level.GameType.SURVIVAL
                            && f.visitor.player.getInventory().isEmpty() && !PlayerProfiles.isLocked(f.visitor.player), "Visitor is an empty survival body");
                    test.assertFalse(PlayerProfiles.allowVanillaSave(f.visitor.player), "Visitor body never overwrites the vanilla save");
                    f.offline.player.kill(f.offline.player.level());
                })
                .thenWaitUntil(() -> f.await(f.offline.player.isAlive() && f.offline.player.isSpectator()
                        && f.offline.player.level() == f.worlds.level(Level.END), "Celebration death becomes an End spectator"))
                .thenExecute(() -> {
                    var participant = f.round().participants().get(f.offline.profile.id());
                    test.assertValueEqual(participant.lifeSequence(), life[0], "Celebration death changes no life");
                    test.assertValueEqual(participant.role(), ParticipantRole.HUMAN_ACTIVE, "Celebration death changes no role");
                    f.disconnect(f.offline);
                });
        f.login(sequence, f.offline);
        sequence.thenWaitUntil(() -> f.await(dev.hardrush.celebration.CelebrationRuntime.arena(f.offline.player)
                        && f.offline.player.isSpectator(), "Fallen reconnect stays a spectator"))
                .thenExecute(() -> { f.disconnect(f.visitor); f.portal(f.first.player); })
                .thenWaitUntil(() -> f.await(f.round().sequence() == 2 && f.round().phase() == RoundPhase.WAITING
                        && f.profiles.isReady(f.first.profile.id(), f.round()) && f.profiles.isReady(f.offline.profile.id(), f.round()), "Winner in the pool rotates once"))
                .thenExecute(() -> {
                    test.assertValueEqual(f.worlds.state(), RoundWorldBundle.State.CLOSED, "Pool return closes native world IO");
                    // The winner wears the camp honours of #130 back in camp; only the celebration's own kit must not cross.
                    var chest = f.first.player.getItemBySlot(EquipmentSlot.CHEST);
                    test.assertTrue((chest.isEmpty() || CampHonours.is(chest))
                            && !f.first.player.getInventory().contains(stack -> stack.is(Items.FIREWORK_ROCKET) && !CampHonours.is(stack)), "No kit crosses into next round");
                    test.assertFalse(f.offline.player.isSpectator(), "Spectators return as lobby bodies");
                });
        f.celebrationRound(sequence, true);
        sequence.thenExecute(() -> f.advance(89))
                .thenWaitUntil(() -> f.await(f.session.view().orElseThrow().remainingPhaseMillis() == 1_000 && !f.session.mutationPending(), "89 seconds leaves one second"))
                .thenExecute(() -> {
                    test.assertTrue(dev.hardrush.celebration.CelebrationRuntime.arena(f.first.player), "Celebration remains open before deadline");
                    f.advance(1);
                })
                .thenWaitUntil(() -> f.await(f.round().sequence() == 3 && f.round().phase() == RoundPhase.WAITING
                        && f.profiles.isReady(f.first.profile.id(), f.round()), "90-second timeout evacuates and rotates"))
                .thenExecute(() -> {
                    test.assertTrue(LobbyWorld.isLobby(f.first.player.level()) && LobbyWorld.isLobby(f.offline.player.level()), "Timeout returns everyone to the lobby");
                    test.assertValueEqual(f.worlds.state(), RoundWorldBundle.State.CLOSED, "Timeout closes old native IO");
                });
        f.celebrationRound(sequence, true);
        sequence.thenExecute(() -> f.first.player.kill(f.first.player.level()))
                .thenWaitUntil(() -> f.await(f.round().sequence() == 4 && f.round().phase() == RoundPhase.WAITING
                        && f.profiles.isReady(f.first.profile.id(), f.round()) && f.first.player.isAlive(), "Winner death ends the celebration"))
                .thenExecute(() -> test.assertTrue(LobbyWorld.isLobby(f.first.player.level()), "Dead winner is respawned in the lobby"));
        f.celebrationRound(sequence, true);
        sequence.thenExecute(() -> f.disconnect(f.first))
                .thenWaitUntil(() -> f.await(f.round().sequence() == 5 && f.round().phase() == RoundPhase.WAITING
                        && f.profiles.isReady(f.offline.profile.id(), f.round()), "Winner disconnect ends the celebration"))
                .thenExecute(() -> {
                    test.assertTrue(LobbyWorld.isLobby(f.offline.player.level()), "Remaining celebrant returns to the lobby");
                    f.disconnect(f.offline); accelerated = null;
                }).thenSucceed();
    }

    /**
     * The record beat of issue #131 through real celebrations: three seconds after the result titles, a new server record
     * strikes everyone's client with a harmless bolt above the exit portal and names the record; an equalled time
     * ({@link dev.hardrush.core.record.RecordBreak#NONE}) shows nothing; a personal best is the winner's subtitle and
     * chime alone. The record break itself is scripted ({@link dev.hardrush.celebration.CelebrationRuntime#useRecordSource});
     * which clear breaks what is the records' own test.
     */
    @GameTest(maxTicks = 100000)
    public void celebrationRecordBeatStrikesForANewRecordOnlyAndShowsAPersonalBestToTheWinnerAlone(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CELEBRATION_RECORD)) { test.succeed(); return; }
        var f = new Fixture(test);
        var scripted = new java.util.concurrent.atomic.AtomicReference<dev.hardrush.core.record.RecordBreak>();
        TestTeardown.atEnd(test, () -> { dev.hardrush.celebration.CelebrationRuntime.useRecordSource(f.server, null); accelerated = null; });
        test.onEachTick(() -> {
            test.assertFalse(RoundRuntime.sessionState(f.server).filter(s -> s == RoundSession.State.FAILED).isPresent(),
                    "Celebration runtime failed: " + RoundRuntime.status(f.server));
            for (var actor : List.of(f.first, f.offline)) {
                if (actor.player == null) continue;
                var live = f.server.getPlayerList().getPlayer(actor.profile.id());
                if (live != null) actor.player = live;
                actor.client.acknowledge();
            }
        });
        var sequence = test.startSequence().thenWaitUntil(() -> f.await(RoundRuntime.sessionState(f.server)
                        .filter(s -> s == RoundSession.State.OPEN).isPresent(), "Runtime bootstrap"))
                .thenExecute(f::installClock)
                .thenExecute(() -> dev.hardrush.celebration.CelebrationRuntime.useRecordSource(f.server,
                        round -> CompletableFuture.completedFuture(scripted.get())));
        f.login(sequence, f.first); f.login(sequence, f.offline);
        var marks = new int[2];
        // A new server record, 1.25 s faster: both celebrants see the bolt and the title.
        sequence.thenExecute(() -> {
            scripted.set(dev.hardrush.core.record.RecordBreak.judge(true, 60_000, java.util.OptionalLong.of(61_250), java.util.OptionalLong.empty()));
            f.first.client.clearPackets(); f.offline.client.clearPackets();
        });
        f.celebrationRound(sequence, true);
        sequence.thenWaitUntil(() -> f.await(f.titled(f.first, "你获胜了") && f.titled(f.offline, "击败了末影龙"), "Result titles shown"))
                .thenExecute(() -> {
                    test.assertFalse(f.bolt(f.first) || f.bolt(f.offline), "No bolt before the beat");
                    marks[0] = f.server.getTickCount();
                })
                .thenWaitUntil(() -> f.await(f.titled(f.first, "新纪录") && f.titled(f.offline, "新纪录"), "The record's title for everyone"))
                .thenExecute(() -> {
                    test.assertTrue(f.server.getTickCount() - marks[0] >= 50, "The beat follows the result title by about three seconds");
                    for (var actor : List.of(f.first, f.offline)) {
                        test.assertTrue(f.bolt(actor), "A client-only bolt for " + actor.profile.name());
                        test.assertTrue(f.subtitled(actor, "快了 1.250 秒"), "How much faster, to the millisecond");
                    }
                    var end = f.worlds.level(Level.END);
                    test.assertTrue(end.getEntities(net.minecraft.world.entity.EntityTypes.LIGHTNING_BOLT, bolt -> true).isEmpty(),
                            "The bolt never exists on the server: no fire, no damage");
                    var bolt = f.first.client.packets(ClientboundAddEntityPacket.class).stream()
                            .filter(packet -> packet.getType() == net.minecraft.world.entity.EntityTypes.LIGHTNING_BOLT).findFirst().orElseThrow();
                    test.assertTrue(Math.abs(bolt.getX() - .5) < 1e-6 && Math.abs(bolt.getZ() - .5) < 1e-6, "Above the exit portal's pillar");
                    f.portal(f.first.player);
                })
                .thenWaitUntil(() -> f.await(f.round().sequence() == 2 && f.round().phase() == RoundPhase.WAITING
                        && f.profiles.isReady(f.first.profile.id(), f.round()) && f.profiles.isReady(f.offline.profile.id(), f.round()), "Back in camp"));
        // Equalling the record breaks nothing: no bolt, no record title.
        sequence.thenExecute(() -> {
            scripted.set(dev.hardrush.core.record.RecordBreak.judge(true, 60_000, java.util.OptionalLong.of(60_000), java.util.OptionalLong.of(60_000)));
            f.first.client.clearPackets(); f.offline.client.clearPackets();
        });
        f.celebrationRound(sequence, true);
        sequence.thenWaitUntil(() -> f.await(f.titled(f.first, "你获胜了"), "Result title shown"))
                .thenIdle(dev.hardrush.celebration.CelebrationRuntime.RECORD_BEAT_TICKS + 40)
                .thenExecute(() -> {
                    for (var actor : List.of(f.first, f.offline)) {
                        test.assertFalse(f.bolt(actor), "An equalled record strikes nobody");
                        test.assertFalse(f.titled(actor, "新纪录") || f.titled(actor, "首个纪录"), "Nor is it a record");
                    }
                    f.portal(f.first.player);
                })
                .thenWaitUntil(() -> f.await(f.round().sequence() == 3 && f.round().phase() == RoundPhase.WAITING
                        && f.profiles.isReady(f.first.profile.id(), f.round()) && f.profiles.isReady(f.offline.profile.id(), f.round()), "Back in camp again"));
        // The winner's own best only: a subtitle under an empty title and the level-up chime, for the winner alone.
        sequence.thenExecute(() -> {
            scripted.set(dev.hardrush.core.record.RecordBreak.judge(true, 70_000, java.util.OptionalLong.of(60_000), java.util.OptionalLong.of(72_000)));
            f.first.client.clearPackets(); f.offline.client.clearPackets();
        });
        f.celebrationRound(sequence, true);
        sequence.thenWaitUntil(() -> f.await(f.titled(f.first, "你获胜了"), "Result title shown"))
                .thenWaitUntil(() -> f.await(f.subtitled(f.first, "刷新个人最快，快了 2.000 秒"), "The winner's personal best"))
                .thenIdle(20)
                .thenExecute(() -> {
                    test.assertTrue(f.titled(f.first, ""), "Under an empty title");
                    test.assertTrue(f.first.client.packets(ClientboundSoundPacket.class).stream()
                            .anyMatch(packet -> packet.getSound().value() == net.minecraft.sounds.SoundEvents.PLAYER_LEVELUP), "With the level-up chime");
                    test.assertFalse(f.bolt(f.first) || f.bolt(f.offline), "A personal best strikes nobody");
                    test.assertFalse(f.subtitled(f.offline, "刷新个人最快"), "Only the winner reads it");
                    f.portal(f.first.player);
                })
                .thenWaitUntil(() -> f.await(f.round().sequence() == 4 && f.round().phase() == RoundPhase.WAITING
                        && f.profiles.isReady(f.first.profile.id(), f.round()), "Back in camp once more"))
                .thenExecute(() -> { f.disconnect(f.first); f.disconnect(f.offline); })
                .thenSucceed();
    }

    /** Called only by the separately packaged GameTest mixin; ordinary suites retain the system clock. */
    public static long observationTime() {
        if (ServerRestartRegression.clockInstalled()) return ServerRestartRegression.observationTime();
        var clock = accelerated;
        return clock == null ? System.nanoTime() : clock.get();
    }

    @GameTest(maxTicks = 200000)
    public void tenNativeRoundsReleaseWorldsAndKeepOfflineProfilesAndResultsIsolated(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.TEN_ROUNDS)) { test.succeed(); return; }
        test.assertTrue(HardRushProperties.competitionEnabled(), "Dedicated regression requires the real enabled runtime");
        var fixture = new Fixture(test);
        // Outside the wait sequence: failures here are terminal instead of being retried as wait assertions.
        test.onEachTick(() -> test.assertFalse(RoundRuntime.sessionState(fixture.server)
                .filter(state -> state == RoundSession.State.FAILED).isPresent(),
                "Actual runtime failed: " + RoundRuntime.status(fixture.server)));
        var sequence = test.startSequence()
                .thenWaitUntil(() -> fixture.await(RoundRuntime.sessionState(fixture.server)
                        .filter(state -> state == RoundSession.State.OPEN).isPresent(), "Runtime bootstrap"))
                .thenExecute(fixture::installClock);
        fixture.login(sequence, fixture.first);
        fixture.login(sequence, fixture.offline);
        for (int round = 1; round <= 10; round++) fixture.round(sequence, round);
        sequence.thenWaitUntil(() -> fixture.await(fixture.round().phase() == RoundPhase.WAITING
                        && !fixture.session.mutationPending() && fixture.profiles.isReady(fixture.first.profile.id(), fixture.round()),
                "Eleventh round is prepared after the tenth actual release"))
                .thenWaitUntil(() -> fixture.await(Fixture.book(fixture.first.player, fixture.ids.getLast()), "Tenth result's actual book arrives in the eleventh lobby"))
                .thenExecute(() -> fixture.checked = fixture.session.ensureBook(fixture.first.profile.id(), fixture.ids.getLast(), 1).thenApply(java.util.Optional::orElseThrow))
                .thenWaitUntil(() -> fixture.awaitBookAck(fixture.first, fixture.ids.getLast()))
                .thenExecute(fixture::requestFinalHistory)
                .thenWaitUntil(() -> fixture.await(fixture.checked.isDone(), "Final persisted history query"))
                .thenExecute(() -> {
                    fixture.checked.join();
                    fixture.disconnect(fixture.first);
                    fixture.disconnect(fixture.offline);
                    accelerated = null;
                }).thenSucceed();
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final Actor first;
        final Actor offline;
        final Actor visitor;
        final ArrayList<UUID> ids = new ArrayList<>();
        final HashSet<Long> seeds = new HashSet<>();
        final ArrayList<net.minecraft.resources.ResourceKey<Level>> releasedKeys = new ArrayList<>();
        final ArrayList<java.nio.file.Path> manifests = new ArrayList<>();
        RoundSession session;
        PlayerProfiles profiles;
        RoundWorldBundle worlds;
        ServerLevel[] levels;
        EnderDragonFight fight;
        long frozenTime;
        CompletableFuture<?> checked;
        Vec3 savedPosition;
        String savedDimension;
        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            first = new Actor(server, "TenRoundA");
            offline = new Actor(server, "TenRoundB");
            visitor = new Actor(server, "TenRoundC");
        }

        void installClock() {
            session = service("SESSIONS", RoundSession.class);
            profiles = service("PROFILES", PlayerProfiles.class);
            test.assertValueEqual(round().sequence(), 1L, "The dedicated GameTest storage starts at round one");
            test.assertValueEqual(round().rules().mode(), GameMode.NORMAL, "The runtime uses ordinary production rules");
            accelerated = new AtomicLong(System.nanoTime());
            // Reflection is confined to the test artifact, leaving production lifecycle/admission intact.
            try {
                var field = RoundSession.class.getDeclaredField("clock");
                field.setAccessible(true);
                field.set(session, (MonotonicClock) accelerated::get);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }

        void celebrationRound(GameTestSequence sequence, boolean secondInEnd) {
            sequence.thenWaitUntil(() -> await(round().phase() == RoundPhase.WAITING && !session.mutationPending(), "Waiting round"))
                    .thenExecute(() -> { worlds = service("WORLDS", RoundWorldBundle.class); command(first, "hardrush join"); })
                    .thenWaitUntil(() -> await(!session.mutationPending() && round().participants().containsKey(first.profile.id()), "First join"))
                    .thenExecute(() -> command(first, "hardrush ready"))
                    .thenWaitUntil(() -> await(round().phase() == RoundPhase.COUNTDOWN && !session.mutationPending(), "Ready countdown"))
                    .thenExecute(() -> advance(30))
                    .thenWaitUntil(() -> await(round().phase() == RoundPhase.RUNNING && !PlayerProfiles.isLocked(first.player) && !session.mutationPending(), "First admitted"))
                    .thenExecute(() -> command(offline, "hardrush join"))
                    .thenWaitUntil(() -> await(!PlayerProfiles.isLocked(offline.player) && !session.mutationPending(), "Second admitted"))
                    .thenExecute(() -> {
                        for (var actor : List.of(first, offline)) {
                            for (int slot = 0; slot < 36; slot++) actor.player.getInventory().setItem(slot, new ItemStack(Items.DIAMOND, 64));
                            actor.player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
                        }
                        // Exactly enough room for the winner's displaced chestplate and sixteen rocket stacks.
                        for (int slot = 19; slot < 36; slot++) first.player.getInventory().setItem(slot, ItemStack.EMPTY);
                        move(first, worlds.level(Level.END), new Vec3(.5, 128, .5));
                        move(offline, worlds.level(secondInEnd ? Level.END : Level.NETHER), new Vec3(2.5, 128, .5));
                        fight = new EnderDragonFight(false, false, false, Optional.empty(), 0, Optional.empty(),
                                Optional.of(new BlockPos(0, 64, 0)), List.of(), List.of());
                        var end = worlds.level(Level.END);
                        fight.init(end, end.getSeed(), BlockPos.ZERO); fight.skipArenaLoadedCheck(); end.setDragonFight(fight);
                        end.getChunkSource().addTicketWithRadius(net.minecraft.server.level.TicketType.PORTAL, new ChunkPos(0, 0), 3);
                    })
                    .thenWaitUntil(() -> await(fight.dragonUUID() != null && worlds.level(Level.END).getEntity(fight.dragonUUID()) instanceof EnderDragon, "Native first dragon"))
                    .thenExecute(() -> {
                        var dragon = (EnderDragon) worlds.level(Level.END).getEntity(fight.dragonUUID());
                        dragon.snapTo(.5, 68, .5, 0, 0); dragon.setNoAi(true);
                        dragon.getPhaseManager().setPhase(EnderDragonPhase.SITTING_SCANNING); dragon.setHealth(.1f);
                        first.player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD)); first.player.attack(dragon.head);
                    })
                    .thenWaitUntil(() -> await(round().result() != null && dev.hardrush.celebration.CelebrationRuntime.arena(first.player)
                            && dev.hardrush.celebration.CelebrationRuntime.arena(offline.player) && !session.mutationPending(),
                            "Everyone gathered around the winner (winner=" + dev.hardrush.celebration.CelebrationRuntime.arena(first.player)
                                    + " " + first.player.level().dimension().identifier() + ", other=" + dev.hardrush.celebration.CelebrationRuntime.arena(offline.player)
                                    + " " + offline.player.level().dimension().identifier() + ")"));
        }

        void assertWinnerKit(ServerPlayer player) {
            test.assertTrue(player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA)
                    && player.getItemBySlot(EquipmentSlot.CHEST).has(DataComponents.UNBREAKABLE), "Native unbreakable elytra equipped");
            test.assertTrue(player.getInventory().contains(stack -> stack.is(Items.DIAMOND_CHESTPLATE)), "Displaced chestplate kept in the inventory");
            test.assertTrue(player.getInventory().contains(stack -> stack.is(Items.DIAMOND)), "Winner keeps the round inventory");
            var colors = new HashSet<Integer>();
            for (int slot = 0; slot < 36; slot++) {
                var stack = player.getInventory().getItem(slot);
                if (!stack.is(Items.FIREWORK_ROCKET)) continue;
                test.assertValueEqual(stack.getCount(), 16, "Sixteen rockets per color");
                colors.add(stack.get(DataComponents.FIREWORKS).explosions().getFirst().colors().getInt(0));
            }
            test.assertValueEqual(colors.size(), 16, "Sixteen distinct native firework colors");
        }

        void portal(ServerPlayer player) {
            var destination = ((net.minecraft.world.level.block.EndPortalBlock) net.minecraft.world.level.block.Blocks.END_PORTAL)
                    .getPortalDestination(player.level(), player, BlockPos.containing(player.position()));
            test.assertTrue(destination == null, "Native exit portal never moves anyone during the celebration");
        }

        RoundSnapshot round() { return RoundRuntime.snapshot(server).orElseThrow(); }
        /** Whether {@code actor}'s client was shown a title containing {@code text} (exactly empty for ""). */
        boolean titled(Actor actor, String text) {
            return actor.client.packets(ClientboundSetTitleTextPacket.class).stream()
                    .anyMatch(packet -> text.isEmpty() ? packet.text().getString().isEmpty() : packet.text().getString().contains(text));
        }
        boolean subtitled(Actor actor, String text) {
            return actor.client.packets(ClientboundSetSubtitleTextPacket.class).stream().anyMatch(packet -> packet.text().getString().contains(text));
        }
        /** Whether {@code actor}'s client was sent a lightning bolt. */
        boolean bolt(Actor actor) {
            return actor.client.packets(ClientboundAddEntityPacket.class).stream()
                    .anyMatch(packet -> packet.getType() == net.minecraft.world.entity.EntityTypes.LIGHTNING_BOLT);
        }
        void advance(long seconds) { accelerated.addAndGet(TimeUnit.SECONDS.toNanos(seconds)); }
        void await(boolean condition, String message) {
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, message + ": " + RoundRuntime.status(server));
        }

        void login(GameTestSequence sequence, Actor actor) {
            sequence.thenExecute(actor.client::beginLogin)
                    .thenWaitUntil(() -> await(actor.client.finishLogin(), "Native login loads the saved UUID"))
                    .thenExecute(() -> {
                        actor.player = actor.client.player();
                        actor.client.acknowledge();
                        test.assertTrue(PlayerProfiles.isLocked(actor.player), "Actual login is quarantined before any participation");
                        test.assertTrue(actor.player.level() == LobbyWorld.open(server).holdingLevel(), "Saved competition coordinates cannot enter before verification");
                    }).thenWaitUntil(() -> await(profiles.isReady(actor.profile.id(), round()), "Durable native profile conversion"));
        }

        void disconnect(Actor actor) {
            if (actor.player == null) return;
            // HardRush handles the leave on the server thread, at the head of the listener's onDisconnect.
            actor.client.disconnect(Component.literal("Ten-round headless reconnect fixture"));
            test.assertTrue(server.getPlayerList().getPlayer(actor.profile.id()) == null, "Native listener removes the UUID");
            test.assertFalse(profiles.manages(actor.player), "Disconnect releases the profile entry");
            actor.player = null;
        }

        void round(GameTestSequence sequence, int number) {
            if (number == 5) login(sequence, offline);
            sequence.thenWaitUntil(() -> await(round().sequence() == number && round().phase() == RoundPhase.WAITING
                            && !session.mutationPending() && profiles.isReady(first.profile.id(), round()), "Round " + number + " WAITING"))
                    .thenExecute(() -> {
                        worlds = service("WORLDS", RoundWorldBundle.class);
                        test.assertTrue(ids.add(round().roundId()) && new HashSet<>(ids).size() == ids.size(), "Every round has a new UUID");
                        test.assertTrue(seeds.add(round().seed()), "Every actual rotation chooses a new seed");
                        test.assertTrue(round().participants().isEmpty(), "New round has no previous participants");
                        test.assertValueEqual(session.endEntrants(), 0L, "End entrants reset across rounds");
                        levels = new ServerLevel[]{worlds.level(Level.OVERWORLD), worlds.level(Level.NETHER), worlds.level(Level.END)};
                        manifests.add(worlds.manifestPath());
                        for (var level : levels) {
                            test.assertTrue(server.getLevel(level.dimension()) == level && RoundWorldBundle.owns(level), "Three actual levels are registered to this round");
                            test.assertValueEqual(level.getSeed(), round().seed(), "Actual level seed agrees with SQLite");
                        }
                        test.assertTrue(releasedKeys.stream().allMatch(key -> server.getLevel(key) == null), "Previously closed worlds do not return to the server registry");
                        fresh(first);
                        if (number == 5) fresh(offline);
                        if (number == 1) consoleWorldCommandsTargetRound(levels[0]);
                    });
            if (number > 1) {
                sequence.thenWaitUntil(() -> await(book(first.player, ids.get(number - 2)), "Previous result delivered as a real written book"))
                        .thenExecute(() -> checked = session.ensureBook(first.profile.id(), ids.get(number - 2), 1).thenApply(java.util.Optional::orElseThrow))
                        .thenWaitUntil(() -> awaitBookAck(first, ids.get(number - 2)));
            }
            sequence.thenExecute(() -> command(first, "hardrush join"))
                    .thenWaitUntil(() -> await(round().participants().containsKey(first.profile.id()) && !session.mutationPending(), "Join committed"))
                    .thenExecute(() -> command(first, "hardrush ready"))
                    .thenWaitUntil(() -> await(round().phase() == RoundPhase.COUNTDOWN && !session.mutationPending(), "Native command starts countdown"))
                    .thenExecute(() -> advance(30))
                    .thenWaitUntil(() -> await(round().phase() == RoundPhase.RUNNING && !session.mutationPending()
                            && !PlayerProfiles.isLocked(first.player), "Actual runtime admits committed human"))
                    .thenExecute(() -> {
                        test.assertTrue(first.player.level() == levels[0], "Runtime sends the player into this round's real overworld");
                        if (first.stale != null) {
                            int pending = progressPending();
                            session.recordProgress(first.stale);
                            test.assertValueEqual(progressPending(), pending, "Old-round callback cannot even enqueue IO in an unlocked RUNNING round");
                        }
                        test.assertValueEqual(session.endEntrants(), 0L, "Old-round End callback is rejected in an unlocked RUNNING round");
                        test.assertValueEqual(((ProfileTagged) first.player).hardrush$lifeSequence(), 1, "New round begins with its own first life");
                        first.player.getInventory().setItem(2, new ItemStack(Items.DIAMOND, number));
                        first.player.getEnderChestInventory().setItem(0, new ItemStack(Items.EMERALD, number));
                        first.player.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, 12000));
                        first.player.giveExperiencePoints(100);
                        first.player.setRespawnPosition(new ServerPlayer.RespawnConfig(LevelData.RespawnData.of(
                                levels[0].dimension(), worlds.spawn(), 0, 0), true), false);
                        var progress = server.getAdvancements().get(Identifier.parse("minecraft:story/mine_stone"));
                        progress.value().criteria().keySet().forEach(key -> first.player.getAdvancements().award(progress, key));
                        move(first, levels[1], new Vec3(.5, 128, .5));
                        test.assertTrue(first.player.level() == levels[1], "Native transition stays within this round's nether");
                        move(first, levels[0], Vec3.atBottomCenterOf(worlds.spawn()));
                    });
            if (number == 1 || number == 5) {
                sequence.thenExecute(() -> command(offline, "hardrush join"))
                        .thenWaitUntil(() -> await(!session.mutationPending() && !PlayerProfiles.isLocked(offline.player), "Drop-in human profile admission"))
                        .thenExecute(() -> {
                            offline.player.getInventory().setItem(0, new ItemStack(Items.GOLD_INGOT, 7));
                            offline.player.getEnderChestInventory().setItem(0, new ItemStack(Items.LAPIS_LAZULI, 9));
                            offline.player.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, 12000));
                            move(offline, levels[1], new Vec3(40.5, 128, 40.5));
                            disconnect(offline);
                        }).thenWaitUntil(() -> await(!session.mutationPending() && !round().participants().get(offline.profile.id()).online(), "Offline identity is durable"));
            }
            if (number == 3) {
                sequence.thenExecute(() -> {
                    move(first, levels[1], new Vec3(8.5, 128, 8.5));
                    savedPosition = first.player.position(); savedDimension = first.player.level().dimension().identifier().toString();
                    disconnect(first);
                }).thenWaitUntil(() -> await(!session.mutationPending() && !round().participants().get(first.profile.id()).online(), "Same-round disconnect pauses time"));
                login(sequence, first);
                sequence.thenWaitUntil(() -> await(!session.mutationPending() && !PlayerProfiles.isLocked(first.player), "Same-round native reconnect resumes"))
                        .thenExecute(() -> {
                            test.assertValueEqual(first.player.level().dimension().identifier().toString(), savedDimension, "Same-round reconnect restores actual dimension");
                            test.assertTrue(first.player.position().distanceTo(savedPosition) < .02, "Same-round reconnect restores position");
                            test.assertValueEqual(first.player.getInventory().getItem(2).getCount(), 3, "Same-round inventory is preserved");
                            test.assertValueEqual(first.player.getEnderChestInventory().getItem(0).getCount(), 3, "Same-round ender inventory is preserved");
                        });
            }
            if (number == 2) {
                sequence.thenExecute(() -> test.assertTrue(first.player.hurtServer(first.player.level(),
                                first.player.damageSources().genericKill(), Float.MAX_VALUE), "Native ordinary death damage is applied"))
                        .thenWaitUntil(() -> await(!session.mutationPending() && round().participants().get(first.profile.id()).role() == ParticipantRole.HUMAN_RESPAWNING, "Native death commits ordinary respawn role"))
                        .thenExecute(() -> {
                            first.player.connection.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
                            first.player = first.player.connection.player;
                            first.client.acknowledge();
                        }).thenWaitUntil(() -> await(!session.mutationPending() && round().participants().get(first.profile.id()).lifeSequence() == 2
                                && !PlayerProfiles.isLocked(first.player), "Native replacement waits for its durable next life"));
            }
            sequence.thenExecute(() -> {
                advance(number);
                move(first, levels[2], new Vec3(.5, 128, .5));
                fight = new EnderDragonFight(false, false, false, Optional.empty(), 0, Optional.empty(),
                        Optional.of(new BlockPos(0, 64, 0)), List.of(), List.of());
                fight.init(levels[2], levels[2].getSeed(), BlockPos.ZERO);
                fight.skipArenaLoadedCheck(); // No graphical client acknowledges arena chunks in this fixture.
                levels[2].setDragonFight(fight);
                levels[2].getChunkSource().addTicketWithRadius(net.minecraft.server.level.TicketType.PORTAL, new ChunkPos(0, 0), 3);
            }).thenWaitUntil(() -> await(fight.dragonUUID() != null && levels[2].getEntity(fight.dragonUUID()) instanceof EnderDragon,
                    "Actual first dragon is spawned by the native fight"))
                    .thenExecute(() -> {
                        var dragon = (EnderDragon) levels[2].getEntity(fight.dragonUUID());
                        dragon.snapTo(.5, 68, .5, 0, 0); dragon.setOldPosAndRot(); dragon.setNoAi(true);
                        dragon.getPhaseManager().setPhase(EnderDragonPhase.SITTING_SCANNING);
                        dragon.setHealth(.1f); // Existing low-health fixture; actual player attack and causal hooks remain native.
                        first.player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.DIAMOND_SWORD));
                        first.player.attack(dragon.head);
                        test.assertTrue(session.competitionLocked(), "Native first-dragon lethal capture freezes the actual runtime");
                    }).thenWaitUntil(() -> await(round().result() != null && !session.mutationPending(), "Unique native terminal is committed"))
                    .thenExecute(() -> advance(1))
                    .thenWaitUntil(() -> await(round().phase() == RoundPhase.CELEBRATING && !session.mutationPending(), "Unique result is committed and celebration begins"))
                    .thenExecute(() -> {
                        test.assertValueEqual(round().result().winner(), first.profile.id(), "Actual attack UUID is the winner");
                        test.assertValueEqual(round().challengeMillis(), number * 1000L, "Only this round's active interval is scored");
                        frozenTime = round().challengeNanos();
                        checked = session.participants(round().roundId(), 20, 0).thenAccept(roster -> {
                            test.assertValueEqual(roster.size(), number == 1 || number == 5 ? 2 : 1, "Offline players are not fabricated in absent rounds");
                            var a = roster.stream().filter(value -> value.playerId().equals(first.profile.id())).findFirst().orElseThrow();
                            test.assertTrue(a.advancementCount() >= 1 && a.firstEndNanos() == frozenTime, "Native progress and first End entry persist in this round");
                            test.assertValueEqual(a.deathCount(), number == 2 ? 1 : 0, "Native deaths do not leak across rounds");
                            test.assertValueEqual(a.revivalCount(), number == 2 ? 1 : 0, "Native ordinary respawn is counted once");
                        });
                    }).thenWaitUntil(() -> await(checked.isDone(), "Per-round records are read after atomic terminal"))
                    .thenExecute(() -> {
                        checked.join();
                        test.assertTrue(first.client.packets(ClientboundTabListPacket.class).stream().anyMatch(packet -> packet.footer().getString().contains("胜者 TenRoundA")),
                                "Actual runtime publishes the winner through native TAB packets");
                        // A delayed previous progress callback must never count toward the next round.
                        var stale = new ProgressWrite(round().roundId(), UUID.randomUUID(), first.profile.id(), "TenRoundA",
                                Set.of("minecraft:story/upgrade_tools"), "a".repeat(64), true, frozenTime);
                        first.stale = stale;
                        advance(601);
                    }).thenWaitUntil(() -> await(round().sequence() == number + 1 && !session.mutationPending(), "Actual native release creates the next round"))
                    .thenExecute(() -> {
                        test.assertValueEqual(worlds.state(), RoundWorldBundle.State.CLOSED, "Old bundle completed actual native IO close");
                        for (var level : levels) {
                            test.assertTrue(server.getLevel(level.dimension()) == null && !RoundWorldBundle.owns(level), "Each old native level is deregistered and no longer owned");
                            releasedKeys.add(level.dimension());
                        }
                        test.assertTrue(first.player.level() == LobbyWorld.open(server).holdingLevel() && PlayerProfiles.isLocked(first.player), "Actual runtime suspends the player in the permanent lobby");
                        test.assertTrue(Files.exists(worlds.manifestPath()), "Rotation retains every old ownership manifest");
                        assertReleased(worlds);
                        session.recordProgress(first.stale);
                        org.slf4j.LoggerFactory.getLogger("hardrush-round-ten-rounds").info(
                                "Ten-round native round {} released: id={}, seed={}, resultMillis={}, removedDimensions={}, retainedManifests={}",
                                number, ids.getLast(), levels[0].getSeed(), frozenTime / 1_000_000, releasedKeys.size(), manifests.size());
                        // Drop fixture references too; retained identifiers/manifests cannot retain chunk/world objects.
                        worlds = null; levels = null; fight = null; first.client.clearPackets();
                    });
        }

        void fresh(Actor actor) {
            // A past winner's camp honours (#130: the elytra and the endless rocket) belong to camp, not to the round.
            test.assertFalse(actor.player.getInventory().contains(stack -> !stack.isEmpty() && !WrittenBookPort.isHistoryBook(stack) && !CampHonours.is(stack)), "Cross-round ordinary inventory is empty");
            test.assertTrue(actor.player.getEnderChestInventory().isEmpty(), "Cross-round ender inventory is empty");
            test.assertTrue(actor.player.getActiveEffects().isEmpty() && actor.player.totalExperience == 0, "Cross-round effects and XP are cleared");
            test.assertTrue(actor.player.getRespawnConfig() == null, "Cross-round bed or anchor binding is cleared");
            var progress = server.getAdvancements().get(Identifier.parse("minecraft:story/mine_stone"));
            test.assertFalse(actor.player.getAdvancements().getOrStartProgress(progress).hasProgress(), "Cross-round native advancements are cleared");
            test.assertValueEqual(((ProfileTagged) actor.player).hardrush$generation().orElseThrow(),
                    new ProfileJournal.Generation(round().roundId(), round().sequence()), "Profile is stamped for this round only");
        }

        void requestFinalHistory() {
            test.assertValueEqual(round().sequence(), 11L, "Ten complete rotations reached the eleventh round");
            test.assertValueEqual(releasedKeys.size(), 30, "All thirty native dimension registrations were released");
            test.assertTrue(manifests.stream().allMatch(Files::exists), "Every historical manifest is retained");
            checked = session.history(20, 0).thenCombine(session.leaderboard(10, 0), (history, board) -> {
                test.assertValueEqual(history.size(), 10, "Exactly ten unique native results persisted");
                for (int index = 0; index < 10; index++) {
                    var result = history.get(9 - index);
                    test.assertValueEqual(result.roundId(), ids.get(index), "History points to the original native UUID");
                    test.assertValueEqual(result.challengeMillis(), (index + 1) * 1000L, "Scores remain isolated after ten world rotations");
                }
                // One player won all ten: the server-wide board keeps only that player's fastest clear.
                test.assertValueEqual(board.size(), 1, "One board entry per player");
                test.assertValueEqual(board.getFirst().round().roundId(), ids.getFirst(), "The board keeps the fastest clear");
                test.assertTrue(round().participants().isEmpty() && session.endEntrants() == 0, "Late old callbacks cannot populate the eleventh round");
                return null;
            });
        }

        /** The console stands in the unused vanilla overworld; its world-wide commands must reach the round. */
        void consoleWorldCommandsTargetRound(ServerLevel overworld) {
            var clock = overworld.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_CLOCK)
                    .getOrThrow(net.minecraft.world.clock.WorldClocks.OVERWORLD);
            long roundTime = overworld.clockManager().getInstance(clock).totalTicks();
            long vanillaTime = server.overworld().clockManager().getInstance(clock).totalTicks();
            var weather = overworld.getWeatherData();
            boolean raining = weather.isRaining(), thundering = weather.isThundering();
            int clear = weather.getClearWeatherTime(), rain = weather.getRainTime(), thunder = weather.getThunderTime();
            boolean vanillaRaining = server.getWeatherData().isRaining();
            var keepInventory = net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY;
            boolean roundKeep = overworld.getGameRules().get(keepInventory), vanillaKeep = server.getGameRules().get(keepInventory);
            var console = server.createCommandSourceStack().withSuppressedOutput();
            try {
                server.getCommands().performPrefixedCommand(console, "time set " + (roundTime == 17000 ? 18000 : 17000));
                test.assertTrue(overworld.clockManager().getInstance(clock).totalTicks() != roundTime, "Console time command reaches the round");
                test.assertValueEqual(server.overworld().clockManager().getInstance(clock).totalTicks(), vanillaTime, "Console time leaves the vanilla overworld");
                server.getCommands().performPrefixedCommand(console, raining ? "weather clear 600s" : "weather rain 600s");
                test.assertTrue(weather.isRaining() != raining, "Console weather command reaches the round");
                test.assertValueEqual(server.getWeatherData().isRaining(), vanillaRaining, "Console weather leaves the vanilla overworld");
                server.getCommands().performPrefixedCommand(console, "gamerule keep_inventory " + !roundKeep);
                test.assertValueEqual(levels[2].getGameRules().get(keepInventory), !roundKeep, "Console gamerule reaches every round dimension");
                test.assertValueEqual(server.getGameRules().get(keepInventory), !roundKeep, "Console gamerule also sets the rules later rounds copy");
            } finally {
                overworld.getGameRules().set(keepInventory, roundKeep, server);
                server.getGameRules().set(keepInventory, vanillaKeep, null);
                overworld.clockManager().setTotalTicks(clock, roundTime);
                weather.setClearWeatherTime(clear); weather.setRainTime(rain); weather.setThunderTime(thunder);
                weather.setRaining(raining); weather.setThundering(thundering);
            }
        }
        void command(Actor actor, String command) {
            if (SpatialInputFixtures.handle(actor.player, command)) return;
            try { server.getCommands().getDispatcher().execute(command, actor.player.createCommandSourceStack()); }
            catch (Exception error) { throw new IllegalStateException(command, error); }
        }
        void move(Actor actor, ServerLevel level, Vec3 position) {
            actor.player.teleport(new TeleportTransition(level, position, Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            actor.client.acknowledge();
        }
        static boolean book(ServerPlayer player, UUID roundId) {
            return player.getInventory().contains(stack -> WrittenBookPort.isHistoryBook(stack)
                    && stack.get(DataComponents.CUSTOM_DATA).copyTag().getStringOr("hardrush_book_round", "").equals(roundId.toString()));
        }
        void awaitBookAck(Actor actor, UUID sourceRound) {
            // Item insertion precedes save verification/ACK. Query one claim at a time until that barrier commits.
            if (checked.isDone() && !((dev.hardrush.core.record.BookClaim) checked.join()).delivered()) {
                checked = session.ensureBook(actor.profile.id(), sourceRound, 1).thenApply(java.util.Optional::orElseThrow);
            }
            await(checked.isDone() && ((dev.hardrush.core.record.BookClaim) checked.join()).delivered(), "Actual inventory save and durable book ACK");
        }
        void assertReleased(RoundWorldBundle bundle) {
            try {
                for (String name : new String[]{"held", "inFlight", "requested"}) {
                    var field = RoundWorldBundle.class.getDeclaredField(name); field.setAccessible(true);
                    var value = field.get(bundle);
                    test.assertTrue(value instanceof Map<?, ?> map ? map.isEmpty() : ((Collection<?>) value).isEmpty(), "Old world task/ticket references released: " + name);
                }
                var field = RoundWorldBundle.class.getDeclaredField("CLAIMS"); field.setAccessible(true);
                var claims = ((Map<?, ?>) field.get(null)).get(server);
                test.assertTrue(claims == null || !((Map<?, ?>) claims).containsKey(bundle.roundId()), "Static ownership registry no longer retains the old round");
                var closed = RoundWorldBundle.class.getDeclaredField("closedNativeLevels"); closed.setAccessible(true);
                test.assertValueEqual(((Collection<?>) closed.get(bundle)).size(), 3, "Native IO close completed for all three old levels");
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        int progressPending() {
            try {
                var field = RoundSession.class.getDeclaredField("progressPending"); field.setAccessible(true);
                return field.getInt(session);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
        <T> T service(String name, Class<T> type) {
            try {
                var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true);
                return type.cast(((Map<?, ?>) field.get(null)).get(server));
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }
    }

    private static final class Actor {
        final GameProfile profile;
        final TestClient client;
        ServerPlayer player;
        ProgressWrite stale;
        Actor(MinecraftServer server, String name) {
            profile = new GameProfile(UUID.randomUUID(), name);
            client = new TestClient(server, profile);
        }
    }
}
