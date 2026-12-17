package dev.rushorrot.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.*;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.persistence.SnapshotWrite;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A player's request asked while another write is in flight waits in the session's queue and is proposed against the
 * round as committed by the time it reaches the head; its reply runs exactly once whatever happens meanwhile.
 * Real SQLite, a manually pumped main thread: a write stays in flight until {@link #pump}.
 */
class RequestQueueSessionTest {
    @TempDir Path temporary;
    private final UUID round = UUID.randomUUID(), monster = UUID.randomUUID(), human = UUID.randomUUID(), dragon = UUID.randomUUID();
    private final AtomicLong clock = new AtomicLong();
    private final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();
    private final List<String> diagnostics = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Test void requestAskedDuringAWriteWaitsForItAndCommitsWithOneReply() throws Exception {
        try (var session = open(seed())) {
            var first = new Answer(); var queued = new Answer();
            session.requestMonsterCoinPickup(round, monster, 3, 4, 10, first);
            assertTrue(session.mutationPending());
            session.requestMonsterCoinPickup(round, monster, 3, 4, 5, queued);
            assertEquals(0, queued.count(), "Queued, not turned away as busy");
            pump(() -> first.count() > 0 && queued.count() > 0 && !session.mutationPending());
            assertTrue(first.reply().success(), first.reply().message());
            assertTrue(queued.reply().success(), queued.reply().message());
            settle();
            assertEquals(1, first.count()); assertEquals(1, queued.count());
            assertEquals(15, coins(session));
        }
    }

    @Test void requestNoLongerValidAtTheHeadIsRefusedAndTheQueueMovesOn() throws Exception {
        try (var session = open(seed())) {
            request(reply -> session.requestMonsterCoinPickup(round, monster, 3, 4, 70, reply));
            var drop = new Answer(); var overdraw = new Answer(); var later = new Answer();
            session.requestMonsterCoinDrop(round, monster, 3, 4, 64, drop);
            session.requestMonsterCoinDrop(round, monster, 3, 4, 7, overdraw);
            session.requestMonsterCoinDrop(round, monster, 3, 4, 3, later);
            session.onOnline(human, "Human", false); // A critical event queued behind them.
            pump(() -> drop.count() > 0 && overdraw.count() > 0 && later.count() > 0 && !session.mutationPending()
                    && !session.snapshot().orElseThrow().participants().get(human).online());
            assertTrue(drop.reply().success(), drop.reply().message());
            assertFalse(overdraw.reply().success(), "Seven coins exceed the six the first drop left");
            assertTrue(later.reply().success(), later.reply().message());
            settle();
            assertEquals(1, overdraw.count());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(3, coins(session));
        }
    }

    @Test void stopBoundaryAtTheHeadFreezesTheQueuedRequest() throws Exception {
        try (var session = open(seed())) {
            var first = new Answer(); var queued = new Answer();
            session.requestMonsterCoinPickup(round, monster, 3, 4, 10, first);
            session.requestMonsterCoinPickup(round, monster, 3, 4, 5, queued);
            session.prepareStop();
            pump(() -> first.count() > 0 && queued.count() > 0);
            assertTrue(first.reply().success(), first.reply().message());
            assertEquals(Refusal.FROZEN, queued.reply().refusal(), queued.reply().message());
            assertFalse(session.mutationPending());
            assertEquals(10, coins(session));
        }
    }

    @Test void terminalCandidateAtTheHeadFreezesTheQueuedRequestAndTheTerminalBatchCommits() throws Exception {
        Path path = seed();
        try (var session = open(path)) {
            var first = new Answer(); var queued = new Answer();
            clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            session.requestMonsterCoinPickup(round, monster, 3, 4, 10, first);
            clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            session.requestMonsterCoinPickup(round, monster, 3, 4, 5, queued);
            // The dragon dies after the request was queued, while the first write is still in flight.
            clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            var death = dragonDeath();
            session.terminal().captureDragonDeath(death, dragon, null);
            assertEquals(death.batchId(), session.terminal().terminalBatchId().orElseThrow());
            session.terminal().finishDamageBatch(round, death.batchId());
            clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            pump(() -> first.count() > 0 && queued.count() > 0 && !session.mutationPending()
                    && session.snapshot().orElseThrow().result() != null);
            assertTrue(first.reply().success(), first.reply().message());
            assertEquals(Refusal.FROZEN, queued.reply().refusal(), queued.reply().message());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            var settled = session.snapshot().orElseThrow();
            assertEquals(human, settled.result().winner());
            assertEquals(123 + TimeUnit.SECONDS.toNanos(3), settled.challengeNanos(), "Timed at the dragon's death, not at the commit");
            assertEquals(10, coins(session));
        }
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
            assertEquals(human, saved.result().winner());
            assertEquals(10, saved.participants().get(monster).wallet().coins());
        }
    }

    @Test void throwingRefusalReplyDoesNotStopTheQueue() throws Exception {
        try (var session = open(seed())) {
            var first = new Answer(); var later = new Answer();
            session.requestMonsterCoinPickup(round, monster, 3, 4, 10, first);
            session.requestMonsterCoinDrop(round, monster, 3, 4, 50, reply -> { throw new IllegalStateException("fixture reply failure"); });
            session.requestMonsterCoinPickup(round, monster, 3, 4, 5, later);
            pump(() -> later.count() > 0 && !session.mutationPending());
            assertTrue(later.reply().success(), later.reply().message());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(15, coins(session));
            assertTrue(diagnostics.contains("玩家请求回调失败"), diagnostics.toString());
        }
    }

    @Test void throwingReplyOfAFaultingRequestStillFailsTheSession() throws Exception {
        try (var session = open(seed())) {
            var first = new Answer(); var behind = new Answer();
            session.requestMonsterCoinPickup(round, monster, 3, 4, 10, first);
            // A null head breaks the rules' own contract: not a refusal but a fault.
            session.requestTrophyPickup(round, monster, 3, 4, null, reply -> { throw new IllegalStateException("fixture reply failure"); });
            session.requestMonsterCoinPickup(round, monster, 3, 4, 5, behind);
            pump(() -> first.count() > 0 && behind.count() > 0);
            assertTrue(first.reply().success(), first.reply().message());
            assertEquals(RoundSession.State.FAILED, session.state());
            assertEquals(Refusal.SUSPENDED, behind.reply().refusal(), behind.reply().message());
            assertEquals(10, coins(session));
        }
    }

    @Test void closeWithBufferedDamageFreezesQueuedRequestsBeforeTheFinalFlush() throws Exception {
        Path path = seed();
        var first = new Answer(); var queued = new Answer();
        try (var session = open(path)) {
            session.damageCredit().recordMonsterDamage(round, monster, 3, 4, human, 2_000);
            assertTrue(session.damageCredit().pending());
            session.requestMonsterCoinPickup(round, monster, 3, 4, 10, first);
            session.requestMonsterCoinPickup(round, monster, 3, 4, 5, queued);
            session.close();
            assertEquals(1, queued.count());
            assertEquals(Refusal.FROZEN, queued.reply().refusal(), queued.reply().message());
        }
        try (var session = open(path)) {
            // Ten picked up in flight and two credited for the buffered damage at the stop; the queued five never.
            assertEquals(12, coins(session), "The queued pickup is never proposed, before or after the flush");
        }
    }

    @Test void readyRequestQueuedWhileThePlayerLeavesTheCircleIsRefused() throws Exception {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var inside = java.util.concurrent.ConcurrentHashMap.<UUID>newKeySet();
        inside.add(a); inside.add(b);
        try (var session = open(seedWaiting(), false)) {
            session.assemblyGuard(inside::contains);
            var first = new Answer(); var queued = new Answer();
            TestSessions.assemble(session, round, b, "B", true, first);
            assertTrue(session.mutationPending());
            TestSessions.assemble(session, round, a, "A", true, queued);
            assertEquals(0, queued.count());
            inside.remove(a);
            pump(() -> first.count() > 0 && queued.count() > 0 && !session.mutationPending());
            assertTrue(first.reply().success(), first.reply().message());
            assertEquals(Refusal.LEFT_ASSEMBLY, queued.reply().refusal(), queued.reply().message());
            var saved = session.snapshot().orElseThrow().participants().get(a);
            assertTrue(saved == null || !saved.ready(), "Never recorded ready");
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
        }
    }

    @Test void sessionFailureSuspendsEveryQueuedRequestOnce() throws Exception {
        Path path = seed();
        try (var session = open(path)) {
            try (var raw = DriverManager.getConnection("jdbc:sqlite:" + path); var sql = raw.createStatement()) {
                sql.execute("CREATE TRIGGER fail_all BEFORE INSERT ON store_events "
                        + "BEGIN SELECT RAISE(FAIL, 'fixture storage failure'); END");
                var first = new Answer(); var queued = new Answer(); var behind = new Answer();
                session.requestMonsterCoinPickup(round, monster, 3, 4, 10, first);
                session.requestMonsterCoinPickup(round, monster, 3, 4, 5, queued);
                session.requestMonsterCoinPickup(round, monster, 3, 4, 1, behind);
                pump(() -> first.count() > 0 && queued.count() > 0 && behind.count() > 0);
                assertEquals(RoundSession.State.FAILED, session.state());
                assertFalse(first.reply().success());
                assertEquals(Refusal.SUSPENDED, queued.reply().refusal(), queued.reply().message());
                assertEquals(Refusal.SUSPENDED, behind.reply().refusal(), behind.reply().message());
                settle();
                assertEquals(1, first.count()); assertEquals(1, queued.count()); assertEquals(1, behind.count());
                sql.execute("DROP TRIGGER fail_all");
            }
        }
    }

    @Test void closeFreezesQueuedRequestsWithoutProposingThem() throws Exception {
        Path path = seed();
        var first = new Answer(); var queued = new Answer();
        try (var session = open(path)) {
            session.requestMonsterCoinPickup(round, monster, 3, 4, 10, first);
            session.requestMonsterCoinPickup(round, monster, 3, 4, 5, queued);
            session.close();
            assertEquals(1, queued.count());
            assertEquals(Refusal.FROZEN, queued.reply().refusal(), queued.reply().message());
        }
        try (var session = open(path)) {
            assertEquals(10, coins(session), "The write in flight commits at the stop; the queued pickup never does");
        }
    }

    @Test void requestsBeyondTheQueueBudgetAreBusyWithoutFailingTheSession() throws Exception {
        try (var session = open(seed())) {
            var first = new Answer();
            session.requestMonsterCoinPickup(round, monster, 3, 4, 10, first);
            var queued = new ArrayList<Answer>();
            for (int i = 0; i < 64; i++) {
                var answer = new Answer();
                queued.add(answer);
                session.requestMonsterCoinPickup(round, monster, 3, 4, 1, answer);
            }
            var overflow = new Answer();
            session.requestMonsterCoinPickup(round, monster, 3, 4, 1, overflow);
            assertEquals(Refusal.BUSY, overflow.reply().refusal(), overflow.reply().message());
            assertTrue(queued.stream().allMatch(answer -> answer.count() == 0));
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            pump(() -> queued.stream().allMatch(answer -> answer.count() > 0) && !session.mutationPending());
            assertTrue(queued.stream().allMatch(answer -> answer.count() == 1 && answer.reply().success()));
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(74, coins(session));
        }
    }

    @Test void queuedEntryReservesTheJoinerUntilItCommitsOrIsRefused() throws Exception {
        UUID joiner = UUID.randomUUID();
        try (var session = open(seed())) {
            var first = new Answer(); var join = new Answer();
            session.requestMonsterCoinPickup(round, monster, 3, 4, 10, first);
            TestSessions.join(session, joiner, "Joiner", join);
            assertEquals(0, join.count());
            assertTrue(session.admissionReserved(joiner), "Reserved while the entry waits in the queue");
            assertFalse(session.admissionReserved(monster));
            pump(() -> join.count() > 0 && !session.mutationPending());
            assertTrue(join.reply().success(), join.reply().message());
            assertFalse(session.admissionReserved(joiner));
            assertEquals(ParticipantRole.HUMAN_ACTIVE, session.snapshot().orElseThrow().participants().get(joiner).role());

            // An entry the rules refuse at the head (the human already plays) releases the reservation too.
            var again = new Answer(); var refused = new Answer();
            session.requestMonsterCoinPickup(round, monster, 3, 4, 1, again);
            TestSessions.join(session, human, "Human", refused);
            assertTrue(session.admissionReserved(human));
            pump(() -> refused.count() > 0 && !session.mutationPending());
            assertFalse(refused.reply().success());
            assertFalse(session.admissionReserved(human));
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
        }
    }

    @Test void requestsAskedFromRepliesQueueInOrderWithoutNestingWrites() throws Exception {
        try (var session = open(seed())) {
            request(reply -> session.requestMonsterCoinPickup(round, monster, 3, 4, 70, reply));
            var drop = new Answer(); var overdraw = new Answer(); var pickup = new Answer();
            var fromRefusal = new Answer(); var fromSuccess = new Answer();
            var order = new ArrayList<String>();
            session.requestMonsterCoinDrop(round, monster, 3, 4, 64, drop);
            // Refused at the head inside the drain loop: the request it asks joins the tail.
            var nestedStarted = new java.util.concurrent.atomic.AtomicBoolean(true);
            session.requestMonsterCoinDrop(round, monster, 3, 4, 7, reply -> {
                overdraw.accept(reply);
                session.requestMonsterCoinPickup(round, monster, 3, 4, 2, r -> { order.add("fromRefusal"); fromRefusal.accept(r); });
                // Still inside the drain loop: nothing may start a write here, not even the pickup already waiting.
                nestedStarted.set(session.mutationPending());
            });
            // Answered from its commit callback: the request it asks follows the one already waiting.
            session.requestMonsterCoinPickup(round, monster, 3, 4, 1, reply -> {
                order.add("pickup"); pickup.accept(reply);
                session.requestMonsterCoinPickup(round, monster, 3, 4, 4, r -> { order.add("fromSuccess"); fromSuccess.accept(r); });
            });
            pump(() -> fromRefusal.count() > 0 && fromSuccess.count() > 0 && !session.mutationPending());
            settle();
            assertFalse(overdraw.reply().success());
            assertFalse(nestedStarted.get(), "A reply's request is left to the running drain, not drained within it");
            for (var answer : List.of(drop, overdraw, pickup, fromRefusal, fromSuccess)) assertEquals(1, answer.count());
            for (var answer : List.of(drop, pickup, fromRefusal, fromSuccess)) assertTrue(answer.reply().success(), answer.reply().message());
            assertEquals(List.of("pickup", "fromRefusal", "fromSuccess"), order);
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(6 + 1 + 2 + 4, coins(session));
        }
    }

    /** Counts its replies and keeps the last one. */
    private static final class Answer implements Consumer<RoundSession.Reply> {
        private final AtomicInteger count = new AtomicInteger();
        private final AtomicReference<RoundSession.Reply> reply = new AtomicReference<>();
        @Override public void accept(RoundSession.Reply value) { reply.set(value); count.incrementAndGet(); }
        int count() { return count.get(); }
        RoundSession.Reply reply() { return reply.get(); }
    }

    private int coins(RoundSession session) {
        return session.snapshot().orElseThrow().participants().get(monster).wallet().coins();
    }

    /** The human's arrow killed the first dragon now. */
    private CombatEvent dragonDeath() {
        var actor = new CombatActor(human, ParticipantRole.HUMAN_ACTIVE, 1, 0);
        var origin = new CombatOrigin(round, UUID.randomUUID(), actor, AttackKind.ARROW, Optional.of(UUID.randomUUID()), List.of());
        return new CombatEvent(round, UUID.randomUUID(), UUID.randomUUID(), 1, dragon, Optional.of(origin),
                CombatEvent.Attribution.HUMAN, "minecraft:arrow", origin.directEntityId(), Optional.of(human), 1, true, clock.get());
    }

    /** A camp monster (life 3, sortie 4) and an active human in a running round. */
    private Path seed() throws Exception {
        var path = temporary.toRealPath().resolve("queue.sqlite");
        var players = new java.util.LinkedHashMap<UUID, Participant>();
        players.put(monster, Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.humanNanos = 123; d.joinedAtChallengeNanos = 0; d.lifeSequence = 3;
            d.monsterDeploymentSequence = 4;
        }));
        players.put(human, Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        }));
        var snapshot = new RoundSnapshot(round, 1, 123, 0, RulesConfig.defaults(), RoundPhase.RUNNING,
                PauseReason.SERVER_STOPPED, 123, 0, players, true, false, null);
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "FIXTURE"));
        }
        return path;
    }

    /** A lobby round waiting for players to assemble; nobody registered yet. */
    private Path seedWaiting() throws Exception {
        var path = temporary.toRealPath().resolve("waiting.sqlite");
        var snapshot = new RoundSnapshot(round, 1, 123, 0, RulesConfig.defaults(), RoundPhase.WAITING,
                PauseReason.SERVER_STOPPED, 0, 0, Map.of(), true, false, null);
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "FIXTURE"));
        }
        return path;
    }

    private RoundSession open(Path path) throws Exception { return open(path, true); }

    private RoundSession open(Path path, boolean running) throws Exception {
        var session = TestSessions.open(path, clock::get, callbacks::add, (message, error) -> diagnostics.add(message), false, "");
        pump(() -> session.state() == RoundSession.State.OPEN);
        session.adaptersReady(round);
        pump(() -> !session.mutationPending());
        if (!running) return session;
        session.onOnline(human, "Human", true);
        pump(() -> !session.mutationPending());
        session.onOnline(monster, "Monster", true);
        pump(() -> !session.mutationPending());
        return session;
    }

    private void request(Consumer<Consumer<RoundSession.Reply>> action) throws Exception {
        var answer = new Answer();
        action.accept(answer);
        pump(() -> answer.count() > 0);
        assertTrue(answer.reply().success(), answer.reply().message());
    }

    /** Runs whatever callbacks are still queued, so a late duplicate reply would show. */
    private void settle() throws Exception {
        Runnable callback;
        while ((callback = callbacks.poll(200, TimeUnit.MILLISECONDS)) != null) callback.run();
    }

    private void pump(BooleanSupplier done) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            var callback = callbacks.poll(100, TimeUnit.MILLISECONDS);
            if (callback != null) callback.run();
        }
        assertTrue(done.getAsBoolean(), "server callback timeout");
    }
}
