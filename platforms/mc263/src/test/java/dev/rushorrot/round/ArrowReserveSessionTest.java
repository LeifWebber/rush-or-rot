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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A skeleton's reserve arrows (备箭, docs/plan/骷髅专武.md §5.1) through the real session and SQLite, without Minecraft:
 * the spend is queued behind whatever write is in flight, never refused for it, and its callback hears once it is
 * committed; one the engine refuses commits a checkpoint instead of failing the session.
 */
class ArrowReserveSessionTest {
    @TempDir Path temporary;
    private final UUID round = UUID.randomUUID(), player = UUID.randomUUID(), quarry = UUID.randomUUID();
    private final AtomicLong clock = new AtomicLong();
    private final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();

    @Test void aLandedSkeletonSpendsQueuedArrowsDurably() throws Exception {
        Path path = seed();
        long now;
        try (var session = open(path)) {
            deploy(session, 4);
            var landed = reserve(session);
            // The one-star quarry: a full stock of three.
            assertEquals(3, landed.cap());
            assertEquals(3, landed.at(System.currentTimeMillis()).arrows());
            now = System.currentTimeMillis();
            // Two spends back to back: the second waits behind the first's write instead of being refused.
            assertTrue(session.arrowSpent(round, player, 3, 5, now));
            assertTrue(session.arrowSpent(round, player, 3, 5, now + 1));
            assertEquals(1, queued(session).arrowReserve(player).orElseThrow().at(now + 1).arrows(),
                    "Counted while queued, before either is committed");
            settle(session);
            assertEquals(1, reserve(session).at(now + 1).arrows());
            try (var store = new SqliteRoundStore(path, "test")) {
                var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload()).participants().get(player);
                assertEquals(reserve(session), saved.arrowReserve().orElseThrow(), "The stock is in the stored round");
            }
        }
    }

    @Test void aSpendTheEngineRefusesCommitsACheckpointAndTheSessionGoesOn() throws Exception {
        try (var session = open(seed())) {
            deploy(session, 4);
            long now = System.currentTimeMillis();
            for (int arrow = 0; arrow < 4; arrow++) assertTrue(session.arrowSpent(round, player, 3, 5, now));
            settle(session);
            assertEquals(RoundSession.State.OPEN, session.state());
            assertEquals(0, reserve(session).at(now).arrows(), "Three spent; the fourth found none and changed nothing");
            // A stale sortie's spend changes nothing either.
            assertTrue(session.arrowSpent(round, player, 3, 4, now + 5_000));
            settle(session);
            assertEquals(new ArrowReserve(0, now), reserve(session).stock());
        }
    }

    @Test void aChangeOfStarsIsRecordedOnce() throws Exception {
        try (var session = open(seed())) {
            deploy(session, 4);
            assertTrue(session.arrowSpent(round, player, 3, 5, System.currentTimeMillis()));
            settle(session);
            lock(session, 5);
            assertEquals(1, reserve(session).stars(), "The committed stock is still on the old stars");
            long now = System.currentTimeMillis();
            session.arrowRestar(round, player, 3, 5, now);
            session.arrowRestar(round, player, 3, 5, now + 1);
            assertEquals(1, inFlight(queued(session)).get(player).size(), "Asked twice, queued once");
            settle(session);
            assertEquals(5, reserve(session).stars());
            assertEquals(7, reserve(session).cap());
            assertEquals(2, reserve(session).stock().arrows(), "What was to hand moves along");
            assertEquals(RoundSession.State.OPEN, session.state());
        }
    }

    /**
     * The quarry drops from five stars to one with the stock empty and the next arrow 100 ms away. The move onto the
     * one-star table is queued at 1.9 s but not committed when the skeleton reads its stock at 2 s: the reading counts
     * the queued move at its own moment, so it finds no arrow, exactly as the engine will once it applies the move and
     * then the spend. Settling the committed stock at the read instead (the old reading) would find one, which the
     * engine then refuses after it was loosed.
     */
    @Test void theReadingCountsAQueuedMoveOfStarsAsTheEngineWillApplyIt() throws Exception {
        try (var session = open(seed())) {
            lock(session, 5);
            deploy(session, 4);
            long landed = reserve(session).stock().atEpochMillis();
            assertEquals(5, reserve(session).stars());
            for (int arrow = 0; arrow < 7; arrow++) assertTrue(session.arrowSpent(round, player, 3, 5, landed));
            settle(session);
            assertEquals(new Sortie.Reserve(new ArrowReserve(0, landed), 5), reserve(session), "Empty; the next arrow at 2 s");
            lock(session, 1);
            var committed = reserve(session);
            session.arrowRestar(round, player, 3, 5, landed + 1_900);
            assertTrue(session.mutationPending(), "The move is being written, not committed");
            assertEquals(committed, reserve(session), "The committed stock is still on five stars");
            assertEquals(1, committed.at(1, landed + 2_000).arrows(), "Settled at the read, the old reading finds one");
            var read = session.arrowReserve(player).orElseThrow();
            assertEquals(0, read.at(1, landed + 2_000).arrows(), "Counting the queued move, there is none to hand");
            assertEquals(new Sortie.Reserve(new ArrowReserve(0, landed - 1_900), 1), read,
                    "95% of a two-second arrow is 95% of a four-second one: due at 2.1 s");
            settle(session);
            assertEquals(read, reserve(session), "The engine lands where the reading was");
            assertTrue(read.spend(1, landed + 2_000).isEmpty(), "and would refuse a spend at 2 s");
        }
    }

    /**
     * Online recovery drops the event queue: reserve-arrow events still in it never commit, so the reading forgets them
     * too. The round rolls back to before the sortie, which then comes round again with the same life and sortie.
     */
    @Test void recoveryDropsTheQueuedReserveArrowEventsWithTheQueue() throws Exception {
        Path path = seed();
        Path savePoint = path.resolveSibling("save-point.sqlite");
        try (var store = new SqliteRoundStore(path, "test")) { store.exportCheckpoint(savePoint); }
        var saved = SqliteRoundStore.inspectLatest(savePoint).orElseThrow();
        try (var session = open(path)) {
            deploy(session, 4);
            long now = System.currentTimeMillis();
            assertTrue(session.arrowSpent(round, player, 3, 5, now));
            assertTrue(session.arrowSpent(round, player, 3, 5, now));
            assertTrue(session.mutationPending(), "The first spend is being written, the second waits behind it");
            session.adapterFailure("测试故障", new IllegalStateException("test"));
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.FAILED, session.state());

            session.suspendForOnlineRecovery();
            for (var suffix : java.util.List.of("", "-wal", "-shm")) java.nio.file.Files.deleteIfExists(Path.of(path + suffix));
            java.nio.file.Files.copy(savePoint, path);
            session.reloadOnlineCheckpoint(saved, "console:test", 1234);
            assertTrue(inFlight(session).isEmpty(), "The queued events' records go with the queue");
            session.adaptersReady(round);
            pump(() -> !session.mutationPending());
            session.onOnline(player, "Monster", true);
            pump(() -> !session.mutationPending());
            session.onOnline(quarry, "Quarry", true);
            pump(() -> !session.mutationPending());
            deploy(session, 4);
            assertEquals(reserve(session), session.arrowReserve(player).orElseThrow(), "The same sortie again reads its stock as committed");
            assertEquals(3, reserve(session).at(System.currentTimeMillis()).arrows(), "Full");
        }
    }

    /**
     * The winner's celebration takes the stock over on the stars of the settled round: a move of stars the round never
     * recorded is made at the takeover, so the celebration fills toward the new cap at the new interval.
     */
    @Test void theCelebrationTakesTheStockOverOnTheRoundsStars() throws Exception {
        try (var session = open(seed())) {
            deploy(session, 4);
            lock(session, 5);
            assertEquals(1, reserve(session).stars(), "Recorded on one star");
            long now = System.currentTimeMillis();
            var taken = dev.rushorrot.celebration.CelebrationRuntime.takeOver(session, player, now).orElseThrow();
            assertEquals(5, taken.stars(), "Taken over on the round's five stars");
            assertEquals(reserve(session).restar(5, now), taken);
        }
    }

    @Test void nothingIsQueuedOnceTheRoundStops() throws Exception {
        try (var session = open(seed())) {
            deploy(session, 4);
            session.prepareStop();
            assertFalse(session.arrowSpent(round, player, 3, 5, System.currentTimeMillis()));
            assertFalse(session.arrowSpent(UUID.randomUUID(), player, 3, 5, System.currentTimeMillis()));
            assertTrue(inFlight(session).isEmpty(), "A spend the queue refused is not counted");
        }
    }

    /** Waits until every queued reserve-arrow event is committed. */
    private void settle(RoundSession session) throws Exception {
        pump(() -> !session.mutationPending() && inFlight(session).isEmpty());
        assertEquals(reserve(session), session.arrowReserve(player).orElseThrow(), "Nothing left in flight");
    }

    private void lock(RoundSession session, int stars) throws Exception {
        var answer = new AtomicReference<RoundSession.Reply>();
        var target = session.snapshot().orElseThrow().participants().get(quarry);
        session.admin().adminBountyLock(round, quarry, target.lifeSequence(), stars, "test", "备箭", answer::set);
        pump(() -> answer.get() != null && !session.mutationPending());
        assertTrue(answer.get().success(), answer.get().message());
    }

    /** {@code session} itself, once it holds reserve-arrow events in flight. */
    private RoundSession queued(RoundSession session) {
        assertFalse(inFlight(session).isEmpty(), "Events are in flight");
        return session;
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, java.util.ArrayDeque<?>> inFlight(RoundSession session) {
        try {
            var field = RoundSession.class.getDeclaredField("arrowsInFlight");
            field.setAccessible(true);
            return (Map<UUID, java.util.ArrayDeque<?>>) field.get(session);
        } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
    }

    private Sortie.Reserve reserve(RoundSession session) {
        return session.snapshot().orElseThrow().participants().get(player).arrowReserve().orElseThrow();
    }

    private Path seed() throws Exception {
        var path = temporary.toRealPath().resolve("arrow-reserve.sqlite");
        var base = RulesConfig.defaults();
        // The reserve arrows are earned: assault at its top level (docs/plan/骷髅专武.md §5.1).
        var wallet = MonsterWallet.EMPTY.credit(176).chooseRole(base, MonsterRole.SKELETON);
        for (int level = 1; level < BowArm.MAX_LEVEL; level++)
            wallet = wallet.buy(base, MonsterRole.SKELETON, ShopOffer.ARMS_ASSAULT, wallet.nextPrice(base, ShopOffer.ARMS_ASSAULT));
        var armed = wallet;
        var participant = Participant.of(player, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.humanNanos = 123; d.joinedAtChallengeNanos = 0; d.lifeSequence = 3;
            d.monsterRole = MonsterRole.SKELETON; d.monsterDeploymentSequence = 4; d.wallet = armed;
        });
        // The one-star human every sortie hunts.
        var human = Participant.of(quarry, "Quarry", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        });
        var snapshot = new RoundSnapshot(round, 1, 123, 0, base, RoundPhase.RUNNING,
                PauseReason.SERVER_STOPPED, 123, 0, Map.of(player, participant, quarry, human), true, false, null);
        try (var store = new SqliteRoundStore(path, "test")) {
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
        session.onOnline(quarry, "Quarry", true);
        pump(() -> !session.mutationPending());
        return session;
    }

    private void deploy(RoundSession session, int sortie) throws Exception {
        var reply = TestSessions.deploy(session, this::pump, round, player, 3, sortie, quarry);
        assertTrue(reply.success(), reply.message());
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
