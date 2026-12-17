package dev.rushorrot.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.persistence.SnapshotWrite;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Main-thread callbacks and real SQLite persistence without any real Minecraft client. */
class MonsterSessionTest {
    @TempDir Path temporary;
    private final UUID round = UUID.randomUUID(), player = UUID.randomUUID();
    private final AtomicLong clock = new AtomicLong();
    private final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();

    @Test void choiceAdmissionReturnAndDuplicateDeathsAreDurableAndOutingScoped() throws Exception {
        Path path = seed(quarry());
        try (var session = open(path)) {
            online(session, quarry);
            var answer = new AtomicReference<RoundSession.Reply>();
            session.requestMonsterRole(round, player, 3, 4, MonsterRole.SKELETON, answer::set);
            assertNull(answer.get());
            assertEquals(MonsterRole.ZOMBIE, session.snapshot().orElseThrow().participants().get(player).monsterRole());
            pump(() -> answer.get() != null);
            assertTrue(answer.get().success(), answer.get().message());
            deploy(session, 3, 4, quarry);
            assertEquals(5, session.snapshot().orElseThrow().participants().get(player).monsterDeploymentSequence());
            assertEquals(ParticipantRole.MONSTER_DEPLOYED, session.snapshot().orElseThrow().participants().get(player).role());
            session.monsterDeath(round, player, 3, 5);
            session.monsterDeath(round, player, 3, 5);
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(45_000_000_000L, session.snapshot().orElseThrow().participants().get(player).monsterCooldownNanos());
            clock.addAndGet(45_000_000_000L);
            deploy(session, 3, 5, quarry);
            session.monsterDeath(round, player, 3, 5);
            pump(() -> !session.mutationPending());
            assertEquals(ParticipantRole.MONSTER_DEPLOYED, session.snapshot().orElseThrow().participants().get(player).role());
            assertEquals(6, session.snapshot().orElseThrow().participants().get(player).monsterDeploymentSequence());
            request(reply -> session.requestMonsterReturn(round, player, 3, 6, "{\"form\":\"SKELETON\"}", reply));
            var saved = session.snapshot().orElseThrow().participants().get(player);
            assertEquals(MonsterRole.SKELETON, saved.monsterRole());
            assertFalse(saved.revivalEntitled());
        }
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
            assertTrue(saved.cleanShutdown());
            assertEquals(6, saved.participants().get(player).monsterDeploymentSequence());
            assertEquals(0, saved.participants().get(player).monsterCooldownNanos(), "A deliberate return needs no deploy wait");
            assertEquals("{\"form\":\"SKELETON\"}", saved.participants().get(player).wallet().parked(), "The paused body is durable in SQLite");
        }
    }

    @Test void adapterCancellationKeepsOpportunityAndStaleRequestsCannotMutateTheNextOuting() throws Exception {
        try (var session = open(seed(quarry()))) {
            online(session, quarry);
            // Cancelled by the platform's safety recheck before the body landed.
            assertTrue(TestSessions.hunt(session, this::pump, round, player, 3, 4, quarry).success());
            request(reply -> session.requestMonsterDeployCancelled(round, player, 3, 5, reply));
            var cancelled = session.snapshot().orElseThrow().participants().get(player);
            assertEquals(ParticipantRole.MONSTER_LOBBY, cancelled.role());
            assertEquals(0, cancelled.monsterCooldownNanos());
            assertTrue(TestSessions.hunt(session, this::pump, round, player, 3, 5, quarry).success());
            var stale = new AtomicReference<RoundSession.Reply>();
            session.requestMonsterDeployCancelled(round, player, 3, 5, stale::set);
            assertFalse(stale.get().success());
            assertEquals(6, session.snapshot().orElseThrow().participants().get(player).monsterDeploymentSequence());
            assertEquals(RoundSession.State.OPEN, session.state());
        }
    }

    @Test void aDisconnectRacingTheLandingCancelsButOneQueuedBehindTheLandingEndsTheSortie() throws Exception {
        UUID human = UUID.randomUUID();
        var quarry = Participant.of(human, "Human", d -> { d.role = ParticipantRole.HUMAN_ACTIVE; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1; });
        try (var session = open(seed(quarry))) {
            session.onOnline(human, "Human", true);
            pump(() -> !session.mutationPending());
            request(reply -> session.requestMonsterRole(round, player, 3, 4, MonsterRole.ZOMBIE, reply));
            // The hunt's write is still in flight when the monster drops: the disconnect queues behind it.
            var committed = new AtomicReference<RoundSession.Reply>();
            session.requestPersonalHunt(new dev.rushorrot.core.hunt.PersonalHuntRequest(round, player, 3, 4,
                    MonsterRole.ZOMBIE, human, 1), 4, committed::set);
            assertTrue(session.mutationPending());
            session.onOnline(player, "Monster", false);
            pump(() -> committed.get() != null && !session.mutationPending()
                    && session.snapshot().orElseThrow().participants().get(player).role() == ParticipantRole.MONSTER_LOBBY);
            assertTrue(committed.get().success(), committed.get().message());
            var cancelled = session.snapshot().orElseThrow().participants().get(player);
            assertEquals(0, cancelled.monsterCooldownNanos(), "A sortie that never landed is cancelled, not ended");
            assertEquals(5, cancelled.monsterDeploymentSequence());

            session.onOnline(player, "Monster", true);
            pump(() -> !session.mutationPending() && session.snapshot().orElseThrow().participants().get(player).online());
            request(reply -> session.requestPersonalHunt(new dev.rushorrot.core.hunt.PersonalHuntRequest(round, player, 3, 5,
                    MonsterRole.ZOMBIE, human, 1), 5, reply));
            assertTrue(session.snapshot().orElseThrow().participants().get(player).sortie().landing());
            // Landed, then dropped in the same tick: the landing commits first, so the drop ends a used sortie.
            session.monsterLanded(round, player, 3, 6);
            session.onOnline(player, "Monster", false);
            pump(() -> !session.mutationPending()
                    && session.snapshot().orElseThrow().participants().get(player).role() == ParticipantRole.MONSTER_LOBBY);
            assertEquals(45_000_000_000L, session.snapshot().orElseThrow().participants().get(player).monsterCooldownNanos());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
        }
    }

    @Test void bufferedDamagePaysCoinsThatBuyGoodsForTheNextSortie() throws Exception {
        UUID human = UUID.randomUUID();
        // In the round from its start (no 初入荒野 shelter), so the monster can hunt it.
        Path path = seed(Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.humanNanos = 100; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        }));
        try (var session = open(path)) {
            session.onOnline(human, "Human", true);
            pump(() -> !session.mutationPending());
            request(reply -> session.requestMonsterRole(round, player, 3, 4, MonsterRole.ZOMBIE, reply));
            var broke = new AtomicReference<RoundSession.Reply>();
            session.requestShopPurchase(round, player, 3, 4, ShopOffer.FIRE_RESISTANCE, 6, broke::set);
            pump(() -> broke.get() != null);
            assertFalse(broke.get().success(), "No coins yet");
            deploy(session, 3, 4, human);
            session.damageCredit().recordMonsterDamage(round, player, 3, 5, human, 4_000);
            session.damageCredit().recordMonsterDamage(round, player, 3, 5, human, 3_500);
            session.tick();
            assertEquals(0, session.snapshot().orElseThrow().participants().get(player).wallet().coins(), "Hits are batched");
            clock.addAndGet(1_000_000_000L);
            session.tick();
            pump(() -> !session.mutationPending());
            assertEquals(7, session.snapshot().orElseThrow().participants().get(player).wallet().coins());
            request(reply -> session.requestMonsterReturn(round, player, 3, 5, reply));
            request(reply -> session.requestShopPurchase(round, player, 3, 5, ShopOffer.FIRE_RESISTANCE, 6, reply));
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
        }
        try (var session = open(path)) {
            var wallet = session.snapshot().orElseThrow().participants().get(player).wallet();
            assertEquals(1, wallet.coins(), "Seven coins less a six-coin fire resistance");
            assertEquals(1, wallet.ordered(ShopOffer.FIRE_RESISTANCE));
        }
    }

    @Test void coinTransfersCommitBeforeReplyRejectOverlappingWritesAndSurviveReload() throws Exception {
        Path path = seed(true);
        try (var session = open(path)) {
            request(reply -> session.requestMonsterCoinPickup(round, player, 3, 4, 70, reply));
            var thrown = new AtomicReference<RoundSession.Reply>();
            session.requestMonsterCoinDrop(round, player, 3, 4, 64, thrown::set);
            assertNull(thrown.get(), "Floor coins must wait for durable debit");
            assertEquals(70, session.snapshot().orElseThrow().participants().get(player).wallet().coins());
            // A transfer asked while the debit is in flight waits for it and applies to the balance it leaves.
            var overdraw = new AtomicReference<RoundSession.Reply>();
            session.requestMonsterCoinDrop(round, player, 3, 4, 7, overdraw::set);
            assertNull(overdraw.get(), "Coin transfers queue behind the write in flight");
            pump(() -> thrown.get() != null && overdraw.get() != null);
            assertTrue(thrown.get().success(), thrown.get().message());
            assertFalse(overdraw.get().success(), "Seven coins exceed the six the first drop left");
            assertFalse(session.mutationPending());
            assertEquals(6, session.snapshot().orElseThrow().participants().get(player).wallet().coins());
        }
        try (var session = open(path)) {
            var restored = session.snapshot().orElseThrow().participants().get(player);
            assertEquals(6, restored.wallet().coins());
            assertEquals(1, restored.revivalCharges());
        }
    }

    private final UUID quarry = UUID.randomUUID();

    /** A human the monster can hunt: active, outside any shelter, brought online by {@link #online}. */
    private Participant quarry() {
        return Participant.of(quarry, "Quarry", d -> { d.role = ParticipantRole.HUMAN_ACTIVE; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1; });
    }

    private void online(RoundSession session, UUID human) throws Exception {
        session.onOnline(human, "Quarry", true);
        pump(() -> !session.mutationPending());
    }

    private void deploy(RoundSession session, int life, int sortie, UUID target) throws Exception {
        var reply = TestSessions.deploy(session, this::pump, round, player, life, sortie, target);
        assertTrue(reply.success(), reply.message());
    }

    private Path seed(Participant... others) throws Exception { return seed(false, others); }

    /** A camp monster holding a revival may only revive or transfer it, never hunt. */
    private Path seed(boolean entitled, Participant... others) throws Exception {
        var path = temporary.toRealPath().resolve("monster.sqlite");
        var participant = Participant.of(player, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.humanNanos = 123; d.joinedAtChallengeNanos = 0; d.lifeSequence = 3;
            d.revivalCharges = entitled ? 1 : 0; d.monsterDeploymentSequence = 4;
        });
        var players = new java.util.LinkedHashMap<UUID, Participant>();
        players.put(player, participant);
        for (var other : others) players.put(other.id(), other);
        var rules = RulesConfig.defaults();
        var snapshot = new RoundSnapshot(round, 1, 123, 0, rules, RoundPhase.RUNNING,
                PauseReason.SERVER_STOPPED, 123, 0, players, true, false, null);
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "FIXTURE"));
        }
        return path;
    }

    private RoundSession open(Path path) throws Exception {
        var session = TestSessions.open(path, clock::get, callbacks::add);
        pump(() -> session.state() == RoundSession.State.OPEN);
        session.adaptersReady(round);
        pump(() -> !session.mutationPending());
        session.onOnline(player, "Monster", true);
        pump(() -> !session.mutationPending());
        return session;
    }

    private void request(Consumer<Consumer<RoundSession.Reply>> action) throws Exception {
        var answer = new AtomicReference<RoundSession.Reply>();
        action.accept(answer::set);
        pump(() -> answer.get() != null);
        assertTrue(answer.get().success(), answer.get().message());
    }

    private void pump(BooleanSupplier done) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            var callback = callbacks.poll(100, TimeUnit.MILLISECONDS);
            if (callback != null) callback.run();
        }
        assertTrue(done.getAsBoolean(), "server callback timeout");
    }
}
