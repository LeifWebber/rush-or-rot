package dev.rushorrot.lobby;

import com.mojang.authlib.GameProfile;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.lobby.plan.Landing;
import dev.rushorrot.core.record.HonourRoll;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundPhase;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestProperties;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.record.DeskScreens;
import dev.rushorrot.round.RoundRuntime;
import dev.rushorrot.round.RoundSession;
import dev.rushorrot.world.LobbyWorld;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityEvent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * Issue #131 in the production camp: the champion's crown ceremony and the career cards. Native logins, the real camp
 * and a real hardcore round; only the honour roll ({@link CampHonourRoll#useSource}) and the ceremony ledger
 * ({@link CampCrowning#useLedger}) are scripted, since real crowns need settled rounds with a dragon kill.
 *
 * <p>The champion back in camp sees a dragon egg pop and the others hear a bell and read who took the podium, though not
 * while a totem of undying in the champion's main hand would pop instead of the egg; neither a
 * reconnect nor a restart (the ledger answering "played") plays it again; a round whose winner awaits verification
 * crowns nobody; a champion verified later is crowned when they next return. Sneaking and right-clicking another camp
 * body opens its career once per click, a monster's in the courtyard included; a plain click, or one in a round's world,
 * opens nothing.
 */
public final class CampCeremonyGameTest {
    @GameTest(maxTicks = 40000)
    public void theChampionIsCrownedOnceInCampAndASneakingClickOpensACareer(GameTestHelper test) {
        if (!Boolean.getBoolean(TestProperties.CAMP_CEREMONY)) { test.succeed(); return; }
        var f = new Fixture(test);
        TestTeardown.atEnd(test, f::close);
        test.onEachTick(() -> {
            if (f.clock != null) f.clock.accumulateAndGet(System.nanoTime(), Math::max);
            for (var peer : f.peers) if (peer.client.connected()) peer.client.acknowledge();
        });
        var firstRound = UUID.randomUUID();
        var laterRound = UUID.randomUUID();
        var crownA = new HonourRoll(Map.of(f.a.id(), 1L), Optional.of(new HonourRoll.Crown(f.a.id(), firstRound)), Set.of());
        // A later round whose winner awaits verification is nobody's crown: the records still name the old champion's.
        var pending = new HonourRoll(Map.of(), Optional.empty(), Set.of());
        // An administrator verified the later winner.
        var crownB = new HonourRoll(Map.of(f.a.id(), 1L, f.b.id(), 1L), Optional.of(new HonourRoll.Crown(f.b.id(), laterRound)), Set.of());
        var refs = new Object() { ServerPlayer dead; long dialogs; ItemStack held; };
        var sequence = test.startSequence()
                .thenWaitUntil(() -> f.await(RoundRuntime.sessionState(f.server).filter(s -> s == RoundSession.State.OPEN).isPresent()
                        && LobbyWorld.open(f.server).ready(), "Runtime bootstrap"))
                .thenExecute(f::bind);
        for (var peer : f.peers) peer.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.WAITING && f.idle()
                        && f.peers.stream().allMatch(peer -> PlayerProfiles.canMoveInLobby(peer.player())), "Camp ready"))
                .thenExecute(() -> {
                    CampCrowning.useLedger(f.server, f.ledger);
                    for (var peer : f.peers) peer.client.clearPackets();
                    // A totem of undying in the main hand (a camp revival totem is one) would take the egg's place in the pop.
                    refs.held = f.a.player().getMainHandItem().copy();
                    f.a.player().setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
                    f.roll(crownA);
                })
                .thenWaitUntil(() -> f.await(f.honours().current().equals(crownA), "Crown roll read"))
                .thenIdle(CampCrowning.SETTLE_TICKS + 40)
                .thenExecute(() -> {
                    test.assertTrue(f.a.player().getMainHandItem().is(Items.TOTEM_OF_UNDYING), "The champion still holds the totem");
                    test.assertFalse(f.popped(f.a), "Nothing pops while a totem is in the champion's main hand");
                    test.assertFalse(f.heard(f.b, SoundEvents.BELL_BLOCK), "Nor does the bell ring");
                    for (var peer : f.peers) test.assertFalse(f.struck(peer), "Nor does lightning strike the podium");
                    test.assertFalse(f.ledger.recorded.contains(f.ledger.key(firstRound, f.a.id())), "Nor is it written as played");
                    f.a.player().setItemInHand(InteractionHand.MAIN_HAND, refs.held);
                })
                .thenWaitUntil(() -> f.await(f.popped(f.a) && f.toldOfPodium(f.b) && f.toldOfPodium(f.c), "The champion is crowned in camp"))
                .thenExecute(() -> {
                    test.assertTrue(f.a.client.packets(ClientboundSetPlayerInventoryPacket.class).stream()
                            .anyMatch(packet -> packet.contents().is(Items.DRAGON_EGG)), "The pop shows a dragon egg");
                    test.assertFalse(f.a.player().getMainHandItem().has(DataComponents.DEATH_PROTECTION),
                            "Once the totem left the main hand");
                    test.assertTrue(f.heard(f.a, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE), "To the challenge-complete chime");
                    test.assertFalse(f.heard(f.a, SoundEvents.BELL_BLOCK), "The champion hears no bell");
                    for (var peer : f.peers) test.assertTrue(f.struck(peer), "Lightning strikes the podium for " + peer.client.name());
                    for (var peer : List.of(f.b, f.c)) {
                        test.assertTrue(f.heard(peer, SoundEvents.BELL_BLOCK), "The camp hears the bell: " + peer.client.name());
                        test.assertFalse(f.popped(peer), "Nobody else sees the egg");
                    }
                    test.assertTrue(f.ledger.recorded.contains(f.ledger.key(firstRound, f.a.id())), "The ceremony is written to the ledger");
                    f.a.client.disconnect();
                    for (var peer : f.peers) peer.client.clearPackets();
                });
        // A reconnect does not play it again.
        f.a.login(sequence);
        sequence.thenWaitUntil(() -> f.await(PlayerProfiles.campHumanBody(f.a.player()) && f.idle(), "The champion is back"))
                .thenIdle(CampCrowning.SETTLE_TICKS + 40)
                .thenExecute(() -> {
                    test.assertFalse(f.popped(f.a), "No second ceremony after a reconnect");
                    // The bell is one packet; the podium line is a camp hint, which the hint bar keeps re-showing for its few seconds.
                    test.assertFalse(f.heard(f.b, SoundEvents.BELL_BLOCK), "Nor a second bell");
                    test.assertFalse(f.struck(f.b), "Nor a second strike");
                    // A restart forgets the memory; the ledger then answers, and it was played.
                    var restarted = new Ledger(); restarted.recorded.add(restarted.key(firstRound, f.a.id()));
                    CampCrowning.useLedger(f.server, restarted);
                })
                .thenIdle(CampCrowning.SETTLE_TICKS + 40)
                .thenExecute(() -> {
                    test.assertFalse(f.popped(f.a), "The ledger keeps it played across a restart");
                    CampCrowning.useLedger(f.server, f.ledger);
                    f.roll(pending);
                })
                .thenWaitUntil(() -> f.await(f.honours().current().equals(pending), "Pending roll read"))
                .thenIdle(CampCrowning.SETTLE_TICKS + 40)
                .thenExecute(() -> {
                    for (var peer : f.peers) test.assertFalse(f.popped(peer), "A winner awaiting verification is crowned by nobody");
                    // The later winner is offline when verified: crowned on their next return.
                    f.b.client.disconnect();
                    f.roll(crownB);
                })
                .thenWaitUntil(() -> f.await(f.honours().current().equals(crownB), "Verified roll read"))
                .thenIdle(CampCrowning.SETTLE_TICKS + 20)
                .thenExecute(() -> test.assertFalse(f.toldOfPodium(f.a), "Nothing plays while the champion is away"));
        f.b.login(sequence);
        sequence.thenWaitUntil(() -> f.await(f.popped(f.b) && f.toldOfPodium(f.a), "The verified champion is crowned on return"))
                .thenExecute(() -> {
                    for (var peer : f.peers) test.assertTrue(f.struck(peer), "A new champion's return strikes the podium too: " + peer.client.name());
                    test.assertTrue(f.ledger.recorded.contains(f.ledger.key(laterRound, f.b.id())), "Written for that round and player");
                    for (var peer : f.peers) peer.client.clearPackets();
                    // Career cards: B stands a block from A at the central landing, within a native client's reach. Two arrivals
                    // take the central landings in turn, so placing both there could leave them too far apart to click.
                    f.place(f.a, Landing.CENTRAL); f.beside(f.b, f.a.player());
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    // The native client sends the main hand's try, then the off hand's, for one click: one card.
                    f.interact(f.a, f.b.player(), InteractionHand.MAIN_HAND, true);
                    f.interact(f.a, f.b.player(), InteractionHand.OFF_HAND, true);
                })
                .thenWaitUntil(() -> f.await(DeskScreens.page(f.a.client.packets()).contains(f.b.client.name() + " 的生涯"), "A sneaking click opens the career"))
                .thenIdle(10)
                .thenExecute(() -> {
                    test.assertValueEqual(f.dialogs(f.a), 1L, "One click, one card");
                    refs.dialogs = f.dialogs(f.a);
                    f.interact(f.a, f.b.player(), InteractionHand.MAIN_HAND, false);
                })
                .thenIdle(20)
                .thenExecute(() -> test.assertValueEqual(f.dialogs(f.a), refs.dialogs, "A plain right click opens nothing"));
        // A real hardcore round: A and C enter; a click there is the round's own; A dies into a camp monster.
        sequence.thenExecute(() -> { f.place(f.a, Landing.RESTORE_READY); f.place(f.c, Landing.RESTORE_READY); })
                .thenWaitUntil(() -> f.await(f.ready(f.a) && f.ready(f.c) && f.idle(), "Both prepare"))
                .thenExecute(() -> f.clock.addAndGet(TimeUnit.SECONDS.toNanos(30)))
                .thenWaitUntil(() -> f.await(f.round().phase() == RoundPhase.RUNNING && f.idle()
                        && !PlayerProfiles.isLocked(f.a.player()) && !PlayerProfiles.isLocked(f.c.player()), "Both admitted"))
                .thenExecute(() -> {
                    f.beside(f.c, f.a.player());
                    refs.dialogs = f.dialogs(f.c);
                    f.interact(f.c, f.a.player(), InteractionHand.MAIN_HAND, true);
                })
                .thenIdle(20)
                .thenExecute(() -> {
                    test.assertValueEqual(f.dialogs(f.c), refs.dialogs, "Sneaking and clicking a player in a round's world changes nothing");
                    refs.dead = f.a.player();
                    test.assertTrue(refs.dead.hurtServer((ServerLevel) refs.dead.level(), refs.dead.damageSources().genericKill(), Float.MAX_VALUE),
                            "A dies in the round");
                })
                .thenWaitUntil(() -> f.await(f.participant(f.a).role() == ParticipantRole.MONSTER_LOBBY && f.a.current() != null
                        && f.a.current() != refs.dead && f.a.current().isAlive() && LobbyWorld.isLobby(f.a.current().level()) && f.idle()
                        && f.profiles.isReady(f.a.id(), f.round()) && PlayerProfiles.verifiedLobbyBody(f.a.current()), "A's camp monster body"))
                .thenExecute(() -> {
                    var monster = f.a.current();
                    f.beside(f.b, monster);
                    refs.dialogs = f.dialogs(f.b);
                    f.interact(f.b, monster, InteractionHand.MAIN_HAND, true);
                })
                .thenWaitUntil(() -> f.await(f.dialogs(f.b) > refs.dialogs
                        && DeskScreens.page(f.b.client.packets()).contains(f.a.client.name() + " 的生涯"), "A camp monster's career too"))
                .thenSucceed();
    }

    /** An in-memory ceremony ledger. */
    static final class Ledger implements CampCrowning.Ledger {
        final Set<String> recorded = ConcurrentHashMap.newKeySet();
        String key(UUID round, UUID player) { return round + "/" + player; }
        @Override public CompletionStage<Boolean> played(UUID round, UUID player) {
            return CompletableFuture.completedFuture(recorded.contains(key(round, player)));
        }
        @Override public CompletionStage<?> record(UUID round, UUID player) {
            recorded.add(key(round, player)); return CompletableFuture.completedFuture(null);
        }
    }

    private static final class Fixture {
        final GameTestHelper test;
        final MinecraftServer server;
        final Peer a, b, c;
        final List<Peer> peers;
        final Ledger ledger = new Ledger();
        RoundSession session;
        PlayerProfiles profiles;
        AtomicLong clock;
        String lastStage = "";
        int stageStarted;

        Fixture(GameTestHelper test) {
            this.test = test; server = test.getLevel().getServer();
            a = new Peer("CrownChamp"); b = new Peer("CrownNext"); c = new Peer("CrownCrowd");
            peers = List.of(a, b, c);
        }

        <T> T service(String name, Class<T> type) {
            try {
                var field = RoundRuntime.class.getDeclaredField(name); field.setAccessible(true);
                return type.cast(((Map<?, ?>) field.get(null)).get(server));
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }

        /** The production session and profiles, with the session's clock in this test's hands for the countdown. */
        void bind() {
            session = service("SESSIONS", RoundSession.class);
            profiles = service("PROFILES", PlayerProfiles.class);
            clock = new AtomicLong(System.nanoTime());
            try {
                var last = RoundSession.class.getDeclaredField("lastCheckpointNanos"); last.setAccessible(true); last.set(session, clock.get());
                var ef = RoundSession.class.getDeclaredField("engine"); ef.setAccessible(true); var engine = ef.get(session);
                var boundary = dev.rushorrot.core.round.RoundEngine.class.getDeclaredField("boundary"); boundary.setAccessible(true); boundary.set(engine, clock.get());
                var field = RoundSession.class.getDeclaredField("clock"); field.setAccessible(true); field.set(session, (MonotonicClock) clock::get);
            } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
        }

        void await(boolean condition, String stage) {
            if (!stage.equals(lastStage)) { lastStage = stage; stageStarted = server.getTickCount(); System.out.println("Camp ceremony stage: " + stage); }
            if (!condition && server.getTickCount() - stageStarted > 5000)
                throw new IllegalStateException("Camp ceremony stage timed out: " + stage + "; " + RoundRuntime.status(server));
            java.util.concurrent.locks.LockSupport.parkNanos(2_000_000);
            test.assertTrue(condition, stage + ": " + RoundRuntime.status(server));
        }

        RoundSnapshot round() { return session.snapshot().orElseThrow(); }
        boolean idle() { return !session.mutationPending(); }
        dev.rushorrot.core.round.Participant participant(Peer peer) { return round().participants().get(peer.id()); }
        boolean ready(Peer peer) { var p = participant(peer); return p != null && p.ready(); }
        CampHonourRoll honours() { return LobbyInteractions.get(server).orElseThrow().honours(); }
        void roll(HonourRoll roll) { honours().useSource(() -> CompletableFuture.completedFuture(roll)); }
        void place(Peer peer, Landing landing) { profiles.placeInLobby(peer.player(), landing); peer.client.acknowledge(); }
        /** Stands {@code peer} one block east of {@code other}, in the same world. */
        void beside(Peer peer, ServerPlayer other) {
            peer.player().teleportTo((ServerLevel) other.level(), other.getX() + 1, other.getY(), other.getZ(), Set.of(), 0, 0, true);
            peer.client.acknowledge();
        }

        /** The click a native client sends for a right click on {@code target}, sneaking or not. */
        void interact(Peer peer, ServerPlayer target, InteractionHand hand, boolean sneaking) {
            peer.player().connection.handleInteract(new ServerboundInteractPacket(target.getId(), hand, new Vec3(0, 1, 0), sneaking));
        }

        boolean popped(Peer peer) {
            return peer.client.packets(ClientboundEntityEventPacket.class).stream().anyMatch(event -> event.getEventId() == EntityEvent.PROTECTED_FROM_DEATH);
        }
        /** Whether a packet-only bolt struck every podium point of the camp for this peer. */
        boolean struck(Peer peer) {
            var bolts = peer.client.packets(net.minecraft.network.protocol.game.ClientboundAddEntityPacket.class).stream()
                    .filter(p -> p.getType() == net.minecraft.world.entity.EntityTypes.LIGHTNING_BOLT)
                    .map(p -> new net.minecraft.world.phys.Vec3(p.getX(), p.getY(), p.getZ())).toList();
            var podiums = LobbyWorld.open(server).plan().points(dev.rushorrot.core.lobby.plan.LobbyFunction.PODIUM);
            if (podiums.isEmpty()) throw new AssertionError("The camp has no podium to strike");
            return podiums.stream().allMatch(point -> bolts.stream().anyMatch(bolt -> bolt.distanceToSqr(LobbyWorld.position(point)) < 1e-6));
        }

        boolean toldOfPodium(Peer peer) {
            return peer.client.packets(ClientboundSetActionBarTextPacket.class).stream()
                    .anyMatch(packet -> packet.text().getString().contains("登上了冠军台"));
        }
        boolean heard(Peer peer, net.minecraft.sounds.SoundEvent sound) {
            return peer.client.packets(ClientboundSoundPacket.class).stream().anyMatch(packet -> packet.getSound().value() == sound);
        }
        long dialogs(Peer peer) {
            return peer.client.packets().stream().filter(ClientboundShowDialogPacket.class::isInstance).count();
        }

        void close() {
            LobbyInteractions.get(server).ifPresent(router -> router.honours().useSource(null));
            try { CampCrowning.useLedger(server, null); } catch (IllegalStateException ignored) {}
            peers.forEach(peer -> peer.client.close());
        }

        final class Peer {
            final TestClient client;
            Peer(String name) { client = new TestClient(server, new GameProfile(UUID.randomUUID(), name)); }
            UUID id() { return client.id(); }
            ServerPlayer player() { return client.player(); }
            ServerPlayer current() { return server.getPlayerList().getPlayer(id()); }
            void login(GameTestSequence sequence) {
                sequence.thenExecute(client::beginLogin)
                        .thenWaitUntil(() -> await(client.finishLogin(), "Native login: " + client.name()))
                        .thenExecute(client::acknowledge);
            }
        }
    }
}
