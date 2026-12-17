package dev.rushorrot.round;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.*;
import dev.rushorrot.core.config.*;
import dev.rushorrot.core.record.*;
import dev.rushorrot.core.round.*;
import dev.rushorrot.persistence.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Real SQLite + asynchronous session, with a fake clock and explicit world-release adapter seam. */
final class RecordsSessionTest {
    @TempDir Path directory;
    private final UUID player = UUID.randomUUID();
    private final AtomicLong clock = new AtomicLong();
    private final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();

    @Test void tenSessionRoundsAndCleanReopensNeverMixStatisticsOrHistoricalBookClaims() throws Exception {
        Path database = seed("ten-rounds.sqlite");
        var rounds = new ArrayList<UUID>();
        for (int number = 1; number <= 10; number++) {
            try (var session = open(database)) {
                var initial = session.snapshot().orElseThrow();
                assertEquals(number, initial.sequence());
                assertEquals(0, session.endEntrants());
                assertTrue(initial.participants().isEmpty());
                session.onOnline(player, "Human" + number, true);
                TestSessions.assemble(session, initial.roundId(), player, "Human" + number, true,
                        result -> assertTrue(result.success(), result.message()));
                pump(() -> !session.mutationPending());
                clock.addAndGet(TimeUnit.SECONDS.toNanos(30));
                session.tick();
                pump(() -> !session.mutationPending());
                assertEquals(RoundPhase.RUNNING, session.snapshot().orElseThrow().phase());
                session.onOnline(player, "Human" + number, true); // Verified profile unlock seam.
                pump(() -> !session.mutationPending());
                assertTrue(session.snapshot().orElseThrow().participants().get(player).online());
                clock.addAndGet(TimeUnit.SECONDS.toNanos(number));
                var live = session.view().orElseThrow();
                rounds.add(live.roundId());
                var progress = new ProgressWrite(live.roundId(), UUID.randomUUID(), player, "Human" + number,
                        Set.of("minecraft:story/mine_stone"), "a".repeat(64), true, live.challengeNanos());
                session.recordProgress(progress);
                // FINISH is accepted before the progress callback runs; the worker must retain the earlier progress.
                UUID dragon = UUID.randomUUID();
                var origin = new CombatOrigin(live.roundId(), UUID.randomUUID(),
                        new CombatActor(player, ParticipantRole.HUMAN_ACTIVE, 1, 0), AttackKind.MELEE, Optional.of(player), List.of());
                var lethal = new CombatEvent(live.roundId(), UUID.randomUUID(), UUID.randomUUID(), 1, dragon,
                        Optional.of(origin), CombatEvent.Attribution.HUMAN, "minecraft:player_attack", Optional.of(player),
                        Optional.of(player), 1, true, clock.get());
                session.terminal().captureDragonDeath(lethal, dragon, null);
                session.terminal().finishDamageBatch(live.roundId(), lethal.batchId());
                pump(() -> session.snapshot().orElseThrow().result() != null && !session.mutationPending());
                assertEquals(1, session.endEntrants());
                var history = await(session.records().history(live.roundId())).orElseThrow();
                assertTrue(history.leaderboardEligible());
                assertEquals(number * 1000L, history.challengeMillis());
                var roster = await(session.records().participants(live.roundId(), 20, 0));
                assertEquals(1, roster.size());
                assertEquals("Human" + number, roster.getFirst().playerName());
                assertEquals(1, roster.getFirst().advancementCount());
                assertEquals(live.challengeNanos(), roster.getFirst().firstEndNanos());
                assertEquals(0, roster.getFirst().deathCount());
                var claim = await(session.ensureBook(player, live.roundId(), 1).thenApply(java.util.Optional::orElseThrow));
                assertFalse(claim.delivered());
                if (number % 2 == 0) assertTrue(await(session.markBookDelivered(player, live.roundId(), 1)));
                clock.addAndGet(TimeUnit.SECONDS.toNanos(601));
                session.tick();
                pump(() -> !session.mutationPending());
                assertEquals(RoundPhase.ROTATING, session.snapshot().orElseThrow().phase());
                session.rotationReady(live.roundId()); // No claim of physical world closure in this test.
                pump(() -> !session.mutationPending());
                assertEquals(number + 1, session.snapshot().orElseThrow().sequence());
                assertEquals(0, session.endEntrants());
                assertTrue(session.snapshot().orElseThrow().participants().isEmpty());
                session.recordProgress(progress); // Late old-round callback cannot seed the new round.
            }
            clock.addAndGet(TimeUnit.DAYS.toNanos(2)); // Offline time must not enter results or countdowns.
        }
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            assertEquals(10, store.history(20, 0).size());
            var board = store.leaderboard(10, 0); // One player won all ten: the board keeps only the fastest.
            assertEquals(1, board.size()); assertEquals(1000L, board.getFirst().challengeMillis());
            for (int i = 0; i < rounds.size(); i++) {
                assertEquals(1, store.endEntrantCount(rounds.get(i)));
                assertEquals((i + 1) % 2 == 0, store.ensureAutomaticBookClaim(player, rounds.get(i), 1).orElseThrow().delivered());
            }
            assertEquals(0, store.endEntrantCount(store.latest().orElseThrow().roundId()));
        }
    }

    @Test void aVoidAndItsUndoingGoThroughTheRevisionPathAndReportWhatTheyDid() throws Exception {
        Path database = seed("void.sqlite");
        try (var session = open(database)) {
            UUID round = winAndRotate(session, 7);
            var history = await(session.records().history(round)).orElseThrow();
            assertEquals(1, await(session.records().leaderboard(10, 0)).size());

            var replies = new ArrayList<RoundSession.Reply>();
            revise(session, history, 1, HistoryRevision.Action.VOID, replies);
            pump(() -> replies.size() == 1);
            assertTrue(replies.getFirst().success(), replies.getFirst().message());
            assertTrue(replies.getFirst().message().startsWith("第 1 轮成绩已作废"), replies.getFirst().message());
            assertTrue(await(session.records().history(round)).orElseThrow().voided());
            assertTrue(await(session.records().leaderboard(10, 0)).isEmpty());
            assertTrue(await(session.records().honourRoll()).champion().isEmpty());
            assertTrue(await(session.records().championStand()).isEmpty());
            assertEquals(RecordBreak.NONE, await(session.records().recordBreak(round)));
            assertTrue(await(session.records().roundListings(10, 0)).getFirst().round().voided());
            assertEquals(1, await(session.records().career(player)).orElseThrow().roundsPlayed());

            revise(session, history, 2, HistoryRevision.Action.VOID, replies);
            pump(() -> replies.size() == 2);
            assertFalse(replies.get(1).success(), "Voided once is enough");

            revise(session, history, 2, HistoryRevision.Action.UNVOID, replies);
            pump(() -> replies.size() == 3);
            assertTrue(replies.get(2).success(), replies.get(2).message());
            assertTrue(replies.get(2).message().startsWith("第 1 轮成绩已恢复"), replies.get(2).message());
            assertEquals(1, await(session.records().leaderboard(10, 0)).size());
            assertEquals(player, await(session.records().honourRoll()).champion().orElseThrow());
            assertEquals(RecordBreak.Kind.FIRST_RECORD, await(session.records().recordBreak(round)).kind());
        }
    }

    @Test void recordQueriesCountTheSeasonInPlayAndASeasonStartedMidRoundWaitsForTheNextRound() throws Exception {
        Path database = seed("seasons.sqlite");
        try (var session = open(database)) {
            UUID first = winAndRotate(session, 5);
            assertEquals(2, session.snapshot().orElseThrow().sequence());
            assertEquals(List.of(Season.FIRST), await(session.records().seasons()));

            // Round 2 is under way in the first season; the season an owner starts now opens with round 3.
            startRunning(session);
            var replies = new ArrayList<RoundSession.Reply>();
            var audit = new AdminAudit(UUID.randomUUID(), null, "owner", "NEW_SEASON", "新赛季", "第 1 赛季", "第 2 赛季", 9_000);
            session.admin().startSeason(3, audit, replies::add);
            pump(() -> replies.size() == 1);
            assertTrue(replies.getFirst().success(), replies.getFirst().message());
            assertEquals("第 2 赛季已开始，从第 3 轮起计入新赛季。", replies.getFirst().message());
            var second = new Season(2, 3, 9_000);
            assertEquals(List.of(Season.FIRST, second), await(session.records().seasons()));
            assertEquals(second, await(session.records().currentSeason()));
            assertEquals(Season.FIRST, await(session.records().seasonInPlay()), "Round 2 stays in the season it began in");
            assertEquals(1, await(session.records().leaderboard(10, 0)).size());
            assertEquals(1, await(session.records().honourRoll()).championships().size());
            assertTrue(await(session.records().career(player)).isPresent());

            session.admin().startSeason(3, new AdminAudit(UUID.randomUUID(), null, "owner", "NEW_SEASON", "又一个", "2", "3", 9_001), replies::add);
            pump(() -> replies.size() == 2);
            assertFalse(replies.get(1).success(), "Round 3 already opens the current season");

            winAndRotate(session, 9);
            assertEquals(3, session.snapshot().orElseThrow().sequence());
            assertEquals(second, await(session.records().seasonInPlay()));
            // The new season starts empty; the first keeps both rounds.
            assertTrue(await(session.records().leaderboard(10, 0)).isEmpty());
            assertTrue(await(session.records().honourRoll()).champion().isEmpty());
            assertTrue(await(session.records().career(player)).isEmpty());
            assertTrue(await(session.records().roundListings(10, 0)).isEmpty());
            assertTrue(await(session.records().history(10, 0)).isEmpty());
            assertTrue(await(session.records().archiveRound(dev.rushorrot.core.lobby.ArchivePages.Seek.latest())).isEmpty());
            assertEquals(1, await(session.records().leaderboard(1, 10, 0)).size());
            assertEquals(2, await(session.records().roundListings(1, 10, 0)).size());
            assertEquals(2, await(session.records().history(1, 10, 0)).size());
            assertEquals(2, await(session.records().career(1, player)).orElseThrow().roundsPlayed());
            assertEquals(first, await(session.records().roundListings(1, 10, 0)).getLast().round().roundId());
        }
    }

    /** Plays the current round to a clear of {@code seconds} by {@link #player}, settles it and rotates to the next one. */
    private UUID winAndRotate(RoundSession session, int seconds) throws Exception {
        if (session.snapshot().orElseThrow().phase() != RoundPhase.RUNNING) startRunning(session);
        session.onOnline(player, "Human", true);
        pump(() -> !session.mutationPending());
        clock.addAndGet(TimeUnit.SECONDS.toNanos(seconds));
        var live = session.view().orElseThrow();
        UUID dragon = UUID.randomUUID();
        var origin = new CombatOrigin(live.roundId(), UUID.randomUUID(),
                new CombatActor(player, ParticipantRole.HUMAN_ACTIVE, 1, 0), AttackKind.MELEE, Optional.of(player), List.of());
        var lethal = new CombatEvent(live.roundId(), UUID.randomUUID(), UUID.randomUUID(), 1, dragon,
                Optional.of(origin), CombatEvent.Attribution.HUMAN, "minecraft:player_attack", Optional.of(player),
                Optional.of(player), 1, true, clock.get());
        session.terminal().captureDragonDeath(lethal, dragon, null);
        session.terminal().finishDamageBatch(live.roundId(), lethal.batchId());
        pump(() -> session.snapshot().orElseThrow().result() != null && !session.mutationPending());
        clock.addAndGet(TimeUnit.SECONDS.toNanos(601));
        session.tick();
        pump(() -> !session.mutationPending());
        session.rotationReady(live.roundId());
        pump(() -> !session.mutationPending() && session.snapshot().orElseThrow().sequence() == live.sequence() + 1);
        session.adaptersReady(session.snapshot().orElseThrow().roundId());
        pump(() -> !session.mutationPending());
        return live.roundId();
    }

    /** Assembles {@link #player} for the current round and counts down until it runs. */
    private void startRunning(RoundSession session) throws Exception {
        var initial = session.snapshot().orElseThrow();
        session.onOnline(player, "Human", true);
        TestSessions.assemble(session, initial.roundId(), player, "Human", true, result -> assertTrue(result.success(), result.message()));
        pump(() -> !session.mutationPending());
        clock.addAndGet(TimeUnit.SECONDS.toNanos(30));
        session.tick();
        pump(() -> !session.mutationPending());
        assertEquals(RoundPhase.RUNNING, session.snapshot().orElseThrow().phase());
    }

    /** Submits a void or an undoing of {@code history} as it stood, with its matching audit. */
    private static void revise(RoundSession session, RoundHistory history, long edition, HistoryRevision.Action action,
                               List<RoundSession.Reply> replies) {
        UUID operation = UUID.randomUUID();
        session.admin().reviseHistory(new HistoryRevision(operation, history.roundId(), edition, history.result(), history.challengeNanos(),
                        history.timingUncertain(), action),
                new AdminAudit(operation, history.roundId(), "owner", action.name() + "_RECORD", "人工核对", "before", "after", 1_000),
                replies::add);
    }

    @Test void failedBookWriteCannotReceiveCleanStopMarkerBeforeItsCallbackRuns() throws Exception {
        Path database = seed("book-fail.sqlite");
        var session = open(database);
        try (var lock = DriverManager.getConnection("jdbc:sqlite:" + database); var sql = lock.createStatement()) {
            sql.execute("CREATE TRIGGER fail_book BEFORE INSERT ON book_deliveries BEGIN SELECT RAISE(ABORT,'fixture'); END");
            // A missing source result is also rejected; either failure is a durable write failure.
            var request = session.ensureBook(player, UUID.randomUUID(), 1).thenApply(java.util.Optional::orElseThrow);
            assertThrows(IllegalStateException.class, session::close);
            assertFalse(request.isDone(), "Main-thread callback was deliberately not drained during shutdown");
        }
        try (var store = new SqliteRoundStore(database, "test", "test")) {
            assertFalse(RoundSnapshotCodec.decode(store.latest().orElseThrow().payload()).cleanShutdown());
        }
    }

    private Path seed(String name) throws Exception {
        return directory.toRealPath().resolve(name);
    }
    private RoundSession open(Path database) throws Exception {
        callbacks.clear();
        var session = TestSessions.open(database, clock::get, callbacks::add);
        pump(() -> session.state() == RoundSession.State.OPEN);
        pump(() -> !session.mutationPending());
        session.adaptersReady(session.snapshot().orElseThrow().roundId());
        pump(() -> !session.mutationPending());
        return session;
    }
    private <T> T await(CompletableFuture<T> future) throws Exception { pump(future::isDone); return future.join(); }
    private void pump(BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (!condition.getAsBoolean() && System.nanoTime() < until) {
            var task = callbacks.poll(20, TimeUnit.MILLISECONDS);
            if (task != null) task.run();
        }
        assertTrue(condition.getAsBoolean(), "Async SQLite callback timed out");
    }
}
