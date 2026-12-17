package dev.rushorrot.round;

import static org.junit.jupiter.api.Assertions.*;
import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.*;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.persistence.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DeathBatchSessionTest {
    private static final dev.rushorrot.core.round.TotemPlace PLACE = new dev.rushorrot.core.round.TotemPlace("minecraft:overworld", 0, 64, 0);

    @TempDir Path temp;
    final UUID round = UUID.randomUUID(), hunter = UUID.randomUUID(), victim = UUID.randomUUID();
    final AtomicLong clock = new AtomicLong();
    final LinkedBlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();

    @Test void humanKillCommitsOnceWithoutPayingTheKillerOrDroppingATotemBeforeThePlatformDropsOne() throws Exception {
        Path path = seed(ParticipantRole.HUMAN_ACTIVE);
        try (var session = open(path)) {
            UUID batch = UUID.randomUUID();
            var origin = new CombatOrigin(round, UUID.randomUUID(), new CombatActor(hunter, ParticipantRole.HUMAN_ACTIVE, 1, 0),
                    AttackKind.MELEE, Optional.empty(), List.of());
            var cause = new CombatEvent(round, UUID.randomUUID(), batch, 1, victim, Optional.of(origin),
                    CombatEvent.Attribution.HUMAN, "minecraft:player_attack", Optional.of(hunter), Optional.of(hunter),
                    20, true, clock.get());
            session.terminal().captureDeath(round, victim, 1, 0, batch, cause.origin(), false);
            session.terminal().captureLethalEvidence(cause);
            session.terminal().captureLethalEvidence(cause);
            session.terminal().finishDamageBatch(round, batch);
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            var committed = session.snapshot().orElseThrow();
            assertEquals(0, committed.participants().get(hunter).revivalCharges(), "A human kill no longer pays the killer");
            assertEquals(ParticipantRole.HUMAN_ACTIVE, committed.participants().get(hunter).role());
            assertEquals(ParticipantRole.MONSTER_LOBBY, committed.participants().get(victim).role());
            // This adapter drops no totem yet and passes no token, so nothing is registered.
            assertTrue(committed.looseTotems().isEmpty());
            session.terminal().finishDamageBatch(round, batch);
            assertFalse(session.mutationPending());
        }
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
            assertEquals(0, saved.participants().get(hunter).revivalCharges());
            assertEquals(1, saved.participants().get(hunter).lifeSequence());
            assertEquals(1, store.participantRecord(round, victim).orElseThrow().deathCount());
        }
    }

    @Test void droppedTotemRegistersOnCommitIsTakenOnceAndLaterRevivalConsumesItExactlyOnce() throws Exception {
        Path path = seed(ParticipantRole.HUMAN_ACTIVE);
        UUID token = UUID.randomUUID();
        try (var session = open(path)) {
            UUID batch = UUID.randomUUID();
            var origin = new CombatOrigin(round, UUID.randomUUID(), new CombatActor(hunter, ParticipantRole.HUMAN_ACTIVE, 1, 0),
                    AttackKind.MELEE, Optional.empty(), List.of());
            var cause = new CombatEvent(round, UUID.randomUUID(), batch, 1, victim, Optional.of(origin),
                    CombatEvent.Attribution.HUMAN, "minecraft:player_attack", Optional.of(hunter), Optional.of(hunter),
                    20, true, clock.get());
            assertTrue(session.terminal().captureDeath(round, victim, 1, 0, batch, cause.origin(), false, Optional.of(new dev.rushorrot.core.round.TotemDropSpot(token, PLACE))));
            assertFalse(session.terminal().captureDeath(round, victim, 1, 0, batch, cause.origin(), false, Optional.of(new dev.rushorrot.core.round.TotemDropSpot(UUID.randomUUID(), PLACE))),
                    "The same death is captured once; a second drop would not be registered");
            session.terminal().captureLethalEvidence(cause);
            session.terminal().finishDamageBatch(round, batch);
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            var committed = session.snapshot().orElseThrow();
            assertEquals(Set.of(token), committed.looseTotems().keySet(), "The platform's drop token is registered");
            assertEquals(victim, committed.looseTotems().get(token).victim());
            assertEquals(0, committed.participants().get(hunter).revivalCharges(), "The killer earns nothing by itself");

            var taken = new AtomicReference<RoundSession.Reply>();
            session.requestLooseTotemPickup(round, token, hunter, 1, 0, taken::set);
            pump(() -> taken.get() != null);
            assertTrue(taken.get().success(), taken.get().message());
            committed = session.snapshot().orElseThrow();
            assertEquals(1, committed.participants().get(hunter).revivalCharges());
            assertTrue(committed.looseTotems().isEmpty(), "A taken totem leaves the registry");
            var again = new AtomicReference<RoundSession.Reply>();
            session.requestLooseTotemPickup(round, token, hunter, 1, 0, again::set);
            pump(() -> again.get() != null);
            assertFalse(again.get().success(), "The same token cannot be taken twice");
            assertEquals(1, session.snapshot().orElseThrow().participants().get(hunter).revivalCharges());

            UUID later = UUID.randomUUID();
            session.terminal().captureDeath(round, hunter, 1, 0, later, Optional.empty(), false);
            session.terminal().finishDamageBatch(round, later);
            pump(() -> !session.mutationPending());
            assertEquals(RoundPhase.RESCUE, session.snapshot().orElseThrow().phase());
            assertEquals(1, session.snapshot().orElseThrow().participants().get(hunter).revivalCharges(), "The charge goes along to camp");
            var reply = new AtomicReference<RoundSession.Reply>();
            session.requestRevival(round, hunter, 1, 0, reply::set);
            pump(() -> reply.get() != null);
            assertTrue(reply.get().success(), reply.get().message());
            assertEquals(0, session.snapshot().orElseThrow().participants().get(hunter).revivalCharges());
            var duplicate = new AtomicReference<RoundSession.Reply>();
            session.requestRevival(round, hunter, 1, 0, duplicate::set);
            pump(() -> duplicate.get() != null);
            assertFalse(duplicate.get().success(), "A spent charge cannot revive again");
        }
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
            assertEquals(0, saved.participants().get(hunter).revivalCharges());
            assertEquals(2, saved.participants().get(hunter).lifeSequence());
            assertTrue(saved.looseTotems().isEmpty());
            assertEquals(1, store.participantRecord(round, hunter).orElseThrow().revivalCount());
            assertEquals(1, store.participantRecord(round, victim).orElseThrow().deathCount());
        }
    }

    @Test void aCapturedHeadSurvivesTheEvidenceAndIsDroppedAndTakenThroughTheSession() throws Exception {
        Path path = seed();
        var head = new Trophy(UUID.randomUUID(), victim, "Human", 1, "overworld", 100, "\"epitaph\"", "");
        try (var session = open(path)) {
            UUID batch = UUID.randomUUID();
            assertTrue(session.terminal().captureDeath(round, victim, 1, 0, batch, lethal(batch).origin(), false, Optional.empty(),
                    Optional.of(head)));
            session.terminal().captureLethalEvidence(lethal(batch));
            session.terminal().finishDamageBatch(round, batch);
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            assertEquals(List.of(head), session.snapshot().orElseThrow().participants().get(hunter).trophies().held());
            var dropped = new AtomicReference<RoundSession.Reply>();
            session.requestTrophyDrop(round, hunter, 1, 1, head.id(), dropped::set);
            pump(() -> dropped.get() != null);
            assertTrue(dropped.get().success(), dropped.get().message());
            assertEquals(Trophies.NONE, session.snapshot().orElseThrow().participants().get(hunter).trophies());
            var again = new AtomicReference<RoundSession.Reply>();
            session.requestTrophyDrop(round, hunter, 1, 1, head.id(), again::set);
            pump(() -> again.get() != null);
            assertFalse(again.get().success(), "A head already dropped is not there to drop");
            var taken = new AtomicReference<RoundSession.Reply>();
            session.requestTrophyPickup(round, hunter, 1, 1, head, taken::set);
            pump(() -> taken.get() != null);
            assertTrue(taken.get().success(), taken.get().message());
        }
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            var saved = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
            assertEquals(List.of(head), saved.participants().get(hunter).trophies().held());
        }
    }

    @Test void lethalEvidenceAndSelfDeathCommitBeforeRescueAndDuplicateRevivalCannotConsumeAgain() throws Exception {
        Path path = seed();
        try (var session = open(path)) {
            UUID batch = UUID.randomUUID();
            session.terminal().captureDeath(round, victim, 1, 0, batch, lethal(batch).origin(), false);
            session.terminal().captureDeath(round, hunter, 1, 1, batch, Optional.empty(), false);
            assertFalse(session.mutationPending(), "Native batch must close before any partial identity is published");
            session.terminal().captureLethalEvidence(lethal(batch));
            session.terminal().finishDamageBatch(round, batch);
            assertEquals(ParticipantRole.HUMAN_ACTIVE, session.snapshot().orElseThrow().participants().get(victim).role());
            session.terminal().captureDeath(round, victim, 1, 0, batch, lethal(batch).origin(), false);
            session.terminal().captureLethalEvidence(lethal(batch));
            session.terminal().finishDamageBatch(round, batch);
            pump(() -> !session.mutationPending());
            assertEquals(RoundSession.State.OPEN, session.state(), session.problem());
            var saved = session.snapshot().orElseThrow();
            assertEquals(RoundPhase.RESCUE, saved.phase());
            assertTrue(saved.participants().get(hunter).revivalEntitled());
            assertEquals(ParticipantRole.MONSTER_LOBBY, saved.participants().get(hunter).role());
            long version = saved.version();
            session.terminal().finishDamageBatch(round, batch);
            assertEquals(version, session.snapshot().orElseThrow().version());
            clock.addAndGet(TimeUnit.SECONDS.toNanos(59));
            var first = new AtomicReference<RoundSession.Reply>();
            var duplicate = new AtomicReference<RoundSession.Reply>();
            session.requestRevival(round, hunter, 1, 1, first::set);
            session.requestRevival(round, hunter, 1, 1, duplicate::set);
            assertNull(duplicate.get(), "A repeat waits behind the first revival instead of being turned away as busy");
            // Accepted before the deadline: the SQLite worker's latency cannot invalidate admission.
            clock.addAndGet(TimeUnit.SECONDS.toNanos(2));
            assertFalse(session.competitionLocked(), "A valid accepted revival reserves continuation across its IO delay");
            session.tick();
            pump(() -> first.get() != null && duplicate.get() != null);
            assertTrue(first.get().success(), first.get().message());
            assertFalse(duplicate.get().success(), "The repeat meets the life the first revival already started");
            assertFalse(session.mutationPending(), "The refused repeat writes nothing");
            saved = session.snapshot().orElseThrow();
            assertEquals(RoundPhase.RUNNING, saved.phase());
            assertEquals(2, saved.participants().get(hunter).lifeSequence());
            assertFalse(saved.participants().get(hunter).revivalEntitled());
            assertFalse(saved.participants().get(hunter).online(), "Human clock waits for the profile adapter");
            assertTrue(saved.participants().get(hunter).connected());
            // Leaving before the adapter unlocks the new life must still reach the engine, or nobody waits for it.
            session.onOnline(hunter, "Hunter", false);
            pump(() -> !session.mutationPending());
            assertEquals(RoundPhase.RESCUE, session.snapshot().orElseThrow().phase());
            assertTrue(session.snapshot().orElseThrow().awaitingReconnect());
        }
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            var snapshot = RoundSnapshotCodec.decode(store.latest().orElseThrow().payload());
            assertEquals(2, snapshot.participants().get(hunter).lifeSequence());
            assertEquals(1, store.participantRecord(round, hunter).orElseThrow().revivalCount());
            assertEquals(1, store.participantRecord(round, victim).orElseThrow().deathCount());
        }
    }

    @Test void rescueDeadlineSurvivesNormalReopenAndRejectsLateAdmission() throws Exception {
        Path path = seed();
        try (var session = open(path)) {
            UUID batch = UUID.randomUUID();
            session.terminal().captureDeath(round, victim, 1, 0, batch, lethal(batch).origin(), false);
            session.terminal().captureLethalEvidence(lethal(batch));
            session.terminal().finishDamageBatch(round, batch);
            pump(() -> !session.mutationPending());
            // The kill's revival sent the hunter straight back to the camp while rescue runs.
            assertEquals(ParticipantRole.MONSTER_LOBBY, session.snapshot().orElseThrow().participants().get(hunter).role());
            clock.addAndGet(TimeUnit.SECONDS.toNanos(20));
        }
        try (var session = open(path)) {
            assertEquals(70_000, session.view().orElseThrow().remainingPhaseMillis());
            clock.addAndGet(TimeUnit.SECONDS.toNanos(69));
            var selection = new AtomicReference<RoundSession.Reply>();
            session.requestMonsterCoinPickup(round, hunter, 1, 1, 1, selection::set);
            assertTrue(session.mutationPending());
            clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            assertTrue(session.competitionLocked(), "An unrelated pending write must not extend the rescue deadline");
            pump(() -> selection.get() != null);
            var reply = new AtomicReference<RoundSession.Reply>();
            session.requestRevival(round, hunter, 1, 1, reply::set);
            assertFalse(reply.get().success());
            session.tick();
            pump(() -> !session.mutationPending());
            assertEquals(RoundResult.Kind.FAILED, session.snapshot().orElseThrow().result().kind());
            clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            session.tick();
            pump(() -> !session.mutationPending());
            var failed = session.snapshot().orElseThrow();
            assertEquals(RoundPhase.SETTLING, failed.phase());
            long display = failed.rules().failureDisplayMillis();
            assertEquals(display - 1_000, failed.remainingPhaseMillis());
            assertTrue(dev.rushorrot.core.record.RoundTab.from(failed, 0, null).header().contains("挑战失败"));
            clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(display - 2_000));
            session.tick();
            pump(() -> !session.mutationPending());
            assertEquals(RoundPhase.SETTLING, session.snapshot().orElseThrow().phase());
            assertEquals(1_000, session.snapshot().orElseThrow().remainingPhaseMillis());
            clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
            session.tick();
            pump(() -> !session.mutationPending());
            assertEquals(RoundPhase.ROTATING, session.snapshot().orElseThrow().phase());
            assertEquals(failed.result(), session.snapshot().orElseThrow().result());
        }
    }

    CombatEvent lethal(UUID batch) {
        var origin = new CombatOrigin(round, UUID.randomUUID(), new CombatActor(hunter, ParticipantRole.MONSTER_DEPLOYED, 1, 1),
                AttackKind.CREEPER, Optional.empty(), List.of());
        return new CombatEvent(round, UUID.randomUUID(), batch, 1, victim, Optional.of(origin), CombatEvent.Attribution.MONSTER,
                "minecraft:explosion", Optional.empty(), Optional.empty(), 20, true, clock.get());
    }
    @Test void revivalQueuedBeforeTheRescueDeadlineIsJudgedAtItsArrivalNotItsTurn() throws Exception {
        try (var session = open(seed())) {
            UUID batch = UUID.randomUUID();
            session.terminal().captureDeath(round, victim, 1, 0, batch, lethal(batch).origin(), false);
            session.terminal().captureDeath(round, hunter, 1, 1, batch, Optional.empty(), false);
            session.terminal().captureLethalEvidence(lethal(batch));
            session.terminal().finishDamageBatch(round, batch);
            pump(() -> !session.mutationPending());
            assertEquals(RoundPhase.RESCUE, session.snapshot().orElseThrow().phase());
            clock.addAndGet(TimeUnit.SECONDS.toNanos(59));
            session.tick(); // A checkpoint in flight when the player asks.
            assertTrue(session.mutationPending());
            var revival = new AtomicReference<RoundSession.Reply>();
            session.requestRevival(round, hunter, 1, 1, revival::set);
            assertNull(revival.get(), "Waits behind the checkpoint");
            // The deadline passes while it waits; it was asked in time.
            clock.addAndGet(TimeUnit.SECONDS.toNanos(2));
            pump(() -> revival.get() != null && !session.mutationPending());
            assertTrue(revival.get().success(), revival.get().message());
            var saved = session.snapshot().orElseThrow();
            assertEquals(RoundPhase.RUNNING, saved.phase());
            assertEquals(2, saved.participants().get(hunter).lifeSequence());
        }
    }

    Path seed() throws Exception {
        return seed(ParticipantRole.MONSTER_LOBBY);
    }
    Path seed(ParticipantRole hunterRole) throws Exception {
        Path path = temp.toRealPath().resolve("batch.sqlite");
        var monster = Participant.of(hunter, "Hunter", d -> {
            d.role = hunterRole; d.humanNanos = 100; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        });
        var human = Participant.of(victim, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.humanNanos = 100; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
        });
        var rules = RulesConfig.defaults();
        var snapshot = new RoundSnapshot(round, 1, 9, 0, rules, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, Map.of(hunter, monster, victim, human), true, false, null);
        try (var store = new SqliteRoundStore(path, "test", "test")) {
            assertEquals(CommitResult.APPLIED, store.commit(new SnapshotWrite(round, -1, 0, RoundSnapshotCodec.encode(snapshot), UUID.randomUUID(), "FIXTURE")));
        }
        return path;
    }
    RoundSession open(Path path) throws Exception {
        var session = TestSessions.open(path, clock::get, callbacks::add);
        pump(() -> session.state() == RoundSession.State.OPEN);
        session.adaptersReady(round);
        pump(() -> !session.mutationPending());
        // A human that can be hunted is playing; left offline, the round would be waiting for it instead.
        if (session.snapshot().orElseThrow().participants().get(victim).role() == ParticipantRole.HUMAN_ACTIVE) {
            session.onOnline(victim, "Human", true);
            pump(() -> !session.mutationPending());
        }
        session.onOnline(hunter, "Hunter", true);
        pump(() -> !session.mutationPending());
        var monster = session.snapshot().orElseThrow().participants().get(hunter);
        if (monster.role().isMonster() && monster.monsterDeploymentSequence() == 0) {
            var reply = TestSessions.deploy(session, this::pump, round, hunter, 1, 0, victim);
            assertTrue(reply.success(), reply.message());
        }
        return session;
    }
    void pump(BooleanSupplier done) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            var callback = callbacks.poll(100, TimeUnit.MILLISECONDS);
            if (callback != null) callback.run();
        }
        assertTrue(done.getAsBoolean(), "server callback timeout");
    }
}
