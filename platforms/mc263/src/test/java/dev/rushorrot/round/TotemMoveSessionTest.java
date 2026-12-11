package dev.rushorrot.round;

import static org.junit.jupiter.api.Assertions.*;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.persistence.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link RoundSession#looseTotemMoved}: the floor totems' patrol asks every second for a registered totem's new place;
 * the session queues one {@link RoundEngine#TOTEM_MOVED} per token and place, ignores what it cannot move, and never
 * fails over it (issue #110).
 */
class TotemMoveSessionTest {
    private static final TotemPlace DROPPED = new TotemPlace("minecraft:overworld", 0, 64, 0);
    private static final TotemPlace ARRIVAL = new TotemPlace("minecraft:the_end", 100, 49, 0);
    private static final TotemPlace DRIFTED = new TotemPlace("minecraft:the_end", 120, 49, 0);

    @TempDir Path temp;
    final UUID round = UUID.randomUUID(), human = UUID.randomUUID(), victim = UUID.randomUUID(), token = UUID.randomUUID();
    final AtomicLong clock = new AtomicLong();
    final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();
    final List<String> committed = new ArrayList<>();

    @Test void aRegisteredTotemsPlaceIsCommittedOnceHoweverOftenItIsAsked() throws Exception {
        try (var session = open(seed())) {
            // The patrol asks again before the first move commits, and again after.
            for (int i = 0; i < 3; i++) session.looseTotemMoved(round, token, ARRIVAL);
            pump(() -> !session.mutationPending());
            session.looseTotemMoved(round, token, ARRIVAL);
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(List.of(RoundEngine.TOTEM_MOVED), committed, "One move, nothing else");
            assertEquals(ARRIVAL, session.snapshot().orElseThrow().looseTotem(token).orElseThrow().place());
            assertTrue(queuedOnce(session).isEmpty(), "Nothing left waiting");
        }
    }

    @Test void anUnregisteredTokenAnotherRoundOrTheSamePlaceIsIgnored() throws Exception {
        try (var session = open(seed())) {
            session.looseTotemMoved(round, UUID.randomUUID(), ARRIVAL);
            session.looseTotemMoved(UUID.randomUUID(), token, ARRIVAL);
            session.looseTotemMoved(round, token, DROPPED);
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertTrue(committed.isEmpty(), "Nothing committed: " + committed);
            assertEquals(DROPPED, session.snapshot().orElseThrow().looseTotem(token).orElseThrow().place());
        }
    }

    @Test void aMoveQueuedBehindAnotherForTheSameTokenAppliesInOrder() throws Exception {
        try (var session = open(seed())) {
            session.looseTotemMoved(round, token, ARRIVAL);
            assertTrue(session.mutationPending(), "The first move is being written");
            session.looseTotemMoved(round, token, DRIFTED);
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(List.of(RoundEngine.TOTEM_MOVED, RoundEngine.TOTEM_MOVED), committed);
            assertEquals(DRIFTED, session.snapshot().orElseThrow().looseTotem(token).orElseThrow().place());
        }
    }

    @Test void aRecoveryForgetsTheMovesItDropped() throws Exception {
        try (var session = open(seed())) {
            session.looseTotemMoved(round, token, ARRIVAL);
            session.looseTotemMoved(round, token, DRIFTED);
            assertEquals(1, queuedOnce(session).size(), "The second move waits behind the first");
            session.adapterFailure("测试故障", new IllegalStateException("test"));
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.FAILED, session.state());
            var reply = new AtomicReference<RoundSession.Reply>();
            session.recheckStorage("operator", "存储已修复，重新核验", reply::set);
            pump(() -> reply.get() != null);
            assertTrue(reply.get().success(), reply.get().message());
            assertTrue(queuedOnce(session).isEmpty(), "The dropped move's key goes with it");
        }
    }

    @SuppressWarnings("unchecked")
    static Set<String> queuedOnce(RoundSession session) throws Exception {
        var field = RoundSession.class.getDeclaredField("queuedOnce");
        field.setAccessible(true);
        return (Set<String>) field.get(session);
    }

    Path seed() throws Exception {
        Path path = temp.toRealPath().resolve("move-" + UUID.randomUUID() + ".sqlite");
        var player = new Participant(human, "Human", ParticipantRole.HUMAN_ACTIVE, false, false, 100, 0, 1, 0,
                MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false);
        var players = new LinkedHashMap<UUID, Participant>(Map.of(human, player));
        var rules = RulesConfig.defaults();
        var totems = new LinkedHashMap<UUID, LooseTotem>(Map.of(token,
                new LooseTotem(victim, 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), 0, DROPPED)));
        var snapshot = new RoundSnapshot(round, 1, 9, 0, rules, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null, totems);
        try (var store = new SqliteRoundStore(path, "test")) {
            store.savePendingRules(rules.encode().getBytes(StandardCharsets.UTF_8), UUID.randomUUID(), "fixture");
            assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "FIXTURE")));
        }
        return path;
    }

    RoundSession open(Path path) throws Exception {
        var session = TestSessions.open(path, clock::get, callbacks::add);
        pump(() -> session.state() == RoundSession.State.OPEN);
        session.adaptersReady(round);
        pump(() -> !session.mutationPending());
        session.onOnline(human, "Human", true);
        pump(() -> !session.mutationPending());
        session.onCommitted((before, after) -> committed.add(session.committedEventType()));
        return session;
    }

    void pump(BooleanSupplier done) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            var callback = callbacks.poll(100, TimeUnit.MILLISECONDS);
            if (callback != null) callback.run();
        }
        assertTrue(done.getAsBoolean(), "server callback timeout");
    }
}
