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
import java.util.concurrent.atomic.AtomicInteger;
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
            var settled = new AtomicInteger();
            // Two spends back to back: the second waits behind the first's write instead of being refused.
            assertTrue(session.arrowSpent(round, player, 3, 5, now, settled::incrementAndGet));
            assertTrue(session.arrowSpent(round, player, 3, 5, now + 1, settled::incrementAndGet));
            assertEquals(0, settled.get(), "Heard only once committed");
            pump(() -> settled.get() == 2 && !session.mutationPending());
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
            var settled = new AtomicInteger();
            for (int arrow = 0; arrow < 4; arrow++) assertTrue(session.arrowSpent(round, player, 3, 5, now, settled::incrementAndGet));
            pump(() -> settled.get() == 4 && !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state());
            assertEquals(0, reserve(session).at(now).arrows(), "Three spent; the fourth found none and changed nothing");
            // A stale sortie's spend changes nothing either.
            assertTrue(session.arrowSpent(round, player, 3, 4, now + 5_000, settled::incrementAndGet));
            pump(() -> settled.get() == 5 && !session.mutationPending());
            assertEquals(new ArrowReserve(0, now), reserve(session).stock());
        }
    }

    @Test void aChangeOfStarsIsRecordedOnce() throws Exception {
        try (var session = open(seed())) {
            deploy(session, 4);
            var settled = new AtomicInteger();
            assertTrue(session.arrowSpent(round, player, 3, 5, System.currentTimeMillis(), settled::incrementAndGet));
            pump(() -> settled.get() == 1 && !session.mutationPending());
            var answer = new AtomicReference<RoundSession.Reply>();
            var target = session.snapshot().orElseThrow().participants().get(quarry);
            session.adminBountyLock(round, quarry, target.lifeSequence(), 5, "test", "备箭", answer::set);
            pump(() -> answer.get() != null && !session.mutationPending());
            assertTrue(answer.get().success(), answer.get().message());
            assertEquals(1, reserve(session).stars(), "The committed stock is still on the old stars");
            session.arrowRestar(round, player, 3, 5);
            session.arrowRestar(round, player, 3, 5);
            pump(() -> !session.mutationPending() && reserve(session).stars() == 5);
            assertEquals(7, reserve(session).cap());
            assertEquals(2, reserve(session).stock().arrows(), "What was to hand moves along");
            assertEquals(RoundSession.State.OPEN, session.state());
        }
    }

    @Test void nothingIsQueuedOnceTheRoundStops() throws Exception {
        try (var session = open(seed())) {
            deploy(session, 4);
            session.prepareStop();
            assertFalse(session.arrowSpent(round, player, 3, 5, System.currentTimeMillis(), () -> fail("Never queued")));
            assertFalse(session.arrowSpent(UUID.randomUUID(), player, 3, 5, System.currentTimeMillis(), () -> fail("Never queued")));
        }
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
        var participant = new Participant(player, "Monster", ParticipantRole.MONSTER_LOBBY, false, false,
                123, 0, 3, 0, MonsterRole.SKELETON, 0, 4, wallet);
        // The one-star human every sortie hunts.
        var human = new Participant(quarry, "Quarry", ParticipantRole.HUMAN_ACTIVE, false, false, 0, 0, 1, false);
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
