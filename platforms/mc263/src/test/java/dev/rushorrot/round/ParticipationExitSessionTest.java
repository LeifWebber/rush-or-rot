package dev.rushorrot.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.persistence.SnapshotWrite;
import dev.rushorrot.persistence.SqliteRoundStore;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ParticipationExitSessionTest {
    @TempDir Path directory;
    private final UUID a = UUID.randomUUID(), b = UUID.randomUUID();
    private Path seed() throws Exception {
        directory = directory.toRealPath();
        var path = directory.resolve("rounds.sqlite");
        var rules = RulesConfig.defaults();
        var round = new RoundSnapshot(UUID.randomUUID(), 1, 123, 0, rules, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                0, 0, Map.of(a, Participant.of(a, "Alice", d -> {
                    d.role = ParticipantRole.HUMAN_ACTIVE; d.humanNanos = 12; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
                }),
                    b, Participant.of(b, "Bob", d -> {
                        d.role = ParticipantRole.HUMAN_ACTIVE; d.humanNanos = 34; d.joinedAtChallengeNanos = 0;
                        d.lifeSequence = 1;
                    })), true, false, null);
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            store.commit(new SnapshotWrite(round.roundId(), -1, 0, RoundSnapshotCodec.encode(round), UUID.randomUUID(), "INITIAL"));
        }
        return path;
    }
    private RoundSession open(Path path, LinkedBlockingQueue<Runnable> callbacks) throws Exception {
        var session = TestSessions.open(path, () -> 0, callbacks::add);
        pump(callbacks, () -> session.state() == RoundSession.State.OPEN && !session.mutationPending());
        session.adaptersReady(session.snapshot().orElseThrow().roundId());
        pump(callbacks, () -> !session.mutationPending());
        return session;
    }
    private void exit(RoundSession session, ParticipantRole destination, String actor, String reason,
            AtomicReference<RoundSession.Reply> reply) {
        var round = session.snapshot().orElseThrow(); var p = round.participants().get(a);
        session.requestParticipationExit(round.roundId(), a, p.role(), p.lifeSequence(), p.monsterDeploymentSequence(),
                destination, actor, reason, reply::set);
    }
    @Test void anOfflineAutomaticSanctionAndItsAuditSurviveRestart() throws Exception {
        var path = seed(); var callbacks = new LinkedBlockingQueue<Runnable>();
        try (var session = open(path, callbacks)) {
            var reply = new AtomicReference<RoundSession.Reply>();
            exit(session, ParticipantRole.DISQUALIFIED, "system:anti-cheat", "规则检测到作弊", reply);
            assertTrue(session.participationExitReserved(a));
            assertEquals(ParticipantRole.HUMAN_ACTIVE, session.snapshot().orElseThrow().participants().get(a).role());
            pump(callbacks, () -> reply.get() != null);
            assertTrue(reply.get().success()); assertFalse(session.participationExitReserved(a));
            var audits = query(callbacks, session.records().audits(null, 20, 0));
            assertEquals(1, audits.size());
            assertEquals("system:anti-cheat", audits.getFirst().actor());
            assertEquals("DISQUALIFY", audits.getFirst().action());
            assertTrue(audits.getFirst().beforeValue().contains(a.toString()));
            assertTrue(audits.getFirst().afterValue().contains("DISQUALIFIED"));
        }
        try (var session = open(path, callbacks)) {
            assertEquals(ParticipantRole.DISQUALIFIED, session.snapshot().orElseThrow().participants().get(a).role());
            assertEquals(1, query(callbacks, session.records().audits(null, 20, 0)).size());
        }
    }
    @Test void voluntaryExitIsAuditedWithoutMarkingTheRoundAsCheatingAndDuplicatesDoNotWriteAgain() throws Exception {
        var callbacks = new LinkedBlockingQueue<Runnable>();
        try (var session = open(seed(), callbacks)) {
            var reply = new AtomicReference<RoundSession.Reply>();
            exit(session, ParticipantRole.WITHDRAWN, "player:" + a, "主动观战", reply);
            pump(callbacks, () -> reply.get() != null);
            assertTrue(reply.get().success()); assertFalse(session.snapshot().orElseThrow().timingUncertain());
            reply.set(null); exit(session, ParticipantRole.WITHDRAWN, "player:" + a, "重复点击", reply);
            assertFalse(reply.get().success());
            var audits = query(callbacks, session.records().audits(null, 20, 0));
            assertEquals(1, audits.size()); assertEquals("WITHDRAW", audits.getFirst().action());
        }
    }
    @Test void failedStorageNeverReportsSuccessOrAppliesAnUncommittedExclusion() throws Exception {
        var path = seed(); var callbacks = new LinkedBlockingQueue<Runnable>();
        try (var session = open(path, callbacks)) {
            try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite:" + path);
                    var statement = connection.createStatement()) {
                statement.execute("CREATE TRIGGER participation_exit_failure BEFORE INSERT ON admin_audits "
                        + "BEGIN SELECT RAISE(ABORT, 'intentional audit storage failure'); END");
            }
            var reply = new AtomicReference<RoundSession.Reply>();
            exit(session, ParticipantRole.DISQUALIFIED, "system:anti-cheat", "存储故障夹具", reply);
            pump(callbacks, () -> reply.get() != null);
            assertFalse(reply.get().success());
            assertEquals(RoundSession.State.FAILED, session.state());
            assertEquals(ParticipantRole.HUMAN_ACTIVE, session.snapshot().orElseThrow().participants().get(a).role());
            try (var store = new SqliteRoundStore(path, "test", "test")) {
                assertEquals(ParticipantRole.HUMAN_ACTIVE, RoundSnapshotCodec.decode(store.latest().orElseThrow().payload()).participants().get(a).role());
                assertTrue(store.audits(null, 20, 0).isEmpty(), "The snapshot and audit both roll back");
            }
        }
    }
    @Test void blankReasonCannotCreateAReservationOrAnAudit() throws Exception {
        var callbacks = new LinkedBlockingQueue<Runnable>();
        try (var session = open(seed(), callbacks)) {
            var reply = new AtomicReference<RoundSession.Reply>();
            exit(session, ParticipantRole.DISQUALIFIED, "admin:fixture", " ", reply);
            assertFalse(reply.get().success()); assertFalse(session.participationExitReserved(a));
            assertTrue(query(callbacks, session.records().audits(null, 20, 0)).isEmpty());
        }
    }
    @Test void aSanctionUpgradeAlsoSealsTheAlreadyWithdrawnObserverBeforeCommit() throws Exception {
        var callbacks = new LinkedBlockingQueue<Runnable>();
        try (var session = open(seed(), callbacks)) {
            var reply = new AtomicReference<RoundSession.Reply>();
            exit(session, ParticipantRole.WITHDRAWN, "player:" + a, "主动观战", reply);
            pump(callbacks, () -> reply.get() != null);
            reply.set(null);
            exit(session, ParticipantRole.DISQUALIFIED, "system:anti-cheat", "退出后追加查实处罚", reply);
            assertTrue(session.participationExitReserved(a));
            assertEquals(ParticipantRole.WITHDRAWN, session.snapshot().orElseThrow().participants().get(a).role());
            pump(callbacks, () -> reply.get() != null);
            assertTrue(reply.get().success()); assertFalse(session.participationExitReserved(a));
            assertEquals(ParticipantRole.DISQUALIFIED, session.snapshot().orElseThrow().participants().get(a).role());
            assertEquals(2, query(callbacks, session.records().audits(null, 20, 0)).size());
        }
    }
    @Test void aDisqualifiedCampMonsterLosesItsEntitlementAtTheAltarThroughTheSession() throws Exception {
        var round = UUID.randomUUID(); var path = directory.toRealPath().resolve("monsters.sqlite");
        UUID excluded = UUID.randomUUID(), control = UUID.randomUUID();
        var players = new java.util.LinkedHashMap<UUID, Participant>();
        players.put(a, Participant.of(a, "Alice", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.humanNanos = 12; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        }));
        players.put(excluded, Participant.of(excluded, "Fallen", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.humanNanos = 50; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            d.revivalCharges = 2; d.monsterDeploymentSequence = 1;
        }));
        players.put(control, Participant.of(control, "Control", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.humanNanos = 50; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            d.revivalCharges = 2; d.monsterDeploymentSequence = 1;
        }));
        var snapshot = new RoundSnapshot(round, 1, 123, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                0, 0, players, true, false, null);
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "INITIAL"));
        }
        var callbacks = new LinkedBlockingQueue<Runnable>();
        try (var session = open(path, callbacks)) {
            session.onOnline(excluded, "Fallen", true); pump(callbacks, () -> !session.mutationPending());
            session.onOnline(control, "Control", true); pump(callbacks, () -> !session.mutationPending());
            var exit = new AtomicReference<RoundSession.Reply>();
            session.requestParticipationExit(round, excluded, ParticipantRole.MONSTER_LOBBY, 1, 1,
                    ParticipantRole.DISQUALIFIED, "admin:fixture", "营地怪物被取消资格", exit::set);
            pump(callbacks, () -> exit.get() != null);
            assertTrue(exit.get().success(), exit.get().message());
            var sealed = session.snapshot().orElseThrow().participants().get(excluded);
            assertEquals(ParticipantRole.DISQUALIFIED, sealed.role());
            assertEquals(0, sealed.revivalCharges());
            var refused = new AtomicReference<RoundSession.Reply>();
            session.requestRevival(round, excluded, 1, 1, refused::set);
            pump(callbacks, () -> refused.get() != null);
            assertFalse(refused.get().success(), "The altar no longer accepts a disqualified monster");
            pump(callbacks, () -> !session.mutationPending());
            assertEquals(ParticipantRole.DISQUALIFIED, session.snapshot().orElseThrow().participants().get(excluded).role());
            var revived = new AtomicReference<RoundSession.Reply>();
            session.requestRevival(round, control, 1, 1, revived::set);
            pump(callbacks, () -> revived.get() != null);
            assertTrue(revived.get().success(), revived.get().message());
            assertEquals(ParticipantRole.HUMAN_ACTIVE, session.snapshot().orElseThrow().participants().get(control).role());
        }
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload()).participants();
            assertEquals(ParticipantRole.DISQUALIFIED, saved.get(excluded).role());
            assertEquals(0, saved.get(excluded).revivalCharges());
            assertEquals(2, saved.get(control).lifeSequence());
        }
    }
    private static <T> T query(LinkedBlockingQueue<Runnable> tasks, CompletableFuture<T> future) throws Exception {
        pump(tasks, future::isDone); return future.join();
    }
    private static void pump(LinkedBlockingQueue<Runnable> tasks, BooleanSupplier complete) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!complete.getAsBoolean() && System.nanoTime() < deadline) {
            var task = tasks.poll(20, TimeUnit.MILLISECONDS); if (task != null) task.run();
        }
        assertTrue(complete.getAsBoolean(), "Server callbacks did not finish");
    }
}
