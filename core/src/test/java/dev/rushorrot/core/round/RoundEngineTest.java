package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.GameMode;
import dev.rushorrot.core.config.RulesConfig;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RoundEngineTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final class Clock implements MonotonicClock {
        long now;
        public long nanoTime() { return now; }
        void millis(long value) { now += value * 1_000_000; }
    }
    private final Clock clock = new Clock();
    private RoundEngine create() { return RoundEngine.create(UUID.randomUUID(), 1, 123, RulesConfig.defaults().withMode(GameMode.NORMAL), clock); }
    private static void apply(RoundEngine engine, RoundTransition event) { assertTrue(engine.accept(event)); }
    private RoundEngine waiting() {
        RoundEngine engine = create();
        apply(engine, engine.proposeWorldReady(UUID.randomUUID()));
        return engine;
    }
    private RoundEngine running() {
        RoundEngine engine = waiting();
        apply(engine, TestJoins.ready(engine, A, "Alice"));
        clock.millis(30_000);
        apply(engine, TestTicks.tick(engine));
        TestJoins.landAll(engine, t -> apply(engine, t));
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        return engine;
    }

    @Test void incompleteWorldNeverAcceptsAnyEntry() {
        RoundEngine engine = create();
        assertThrows(IllegalStateException.class, () -> TestJoins.ready(engine, A, "Alice"));
        assertThrows(IllegalStateException.class, () -> TestJoins.unready(engine, A, "Alice"));
        assertThrows(IllegalStateException.class, () -> TestJoins.admit(engine, A, "Alice"));
        assertFalse(engine.pending());
        assertTrue(engine.view().participants().isEmpty());
    }

    @Test void countdownCancellationRestartsFifteenSecondsAndStartsOnlyReadyOnlinePlayers() {
        RoundEngine engine = waiting();
        apply(engine, TestJoins.unready(engine, B, "Bob"));
        assertEquals(RoundPhase.WAITING, engine.view().phase(), "Registering without readiness starts nothing");
        apply(engine, TestJoins.ready(engine, A, "Alice"));
        clock.millis(7_000);
        assertEquals(8_000, engine.view().remainingPhaseMillis());
        apply(engine, TestJoins.unready(engine, A, "Alice"));
        assertEquals(RoundPhase.WAITING, engine.view().phase());
        apply(engine, TestJoins.ready(engine, A, "Alice"));
        assertEquals(15_000, engine.view().remainingPhaseMillis());
        clock.millis(15_000);
        apply(engine, TestTicks.tick(engine));
        TestJoins.landAll(engine, t -> apply(engine, t));
        assertEquals(ParticipantRole.HUMAN_ACTIVE, engine.view().participants().get(A).role());
        assertEquals(ParticipantRole.LOBBY, engine.view().participants().get(B).role());
    }

    @Test void finalReadyDisconnectCancelsCountdownAndRenameDoesNotCreateAnotherParticipant() {
        RoundEngine engine = waiting();
        apply(engine, TestJoins.ready(engine, A, "Alice"));
        apply(engine, engine.proposeOnline(UUID.randomUUID(), A, "Alice2", false));
        assertEquals(RoundPhase.WAITING, engine.view().phase());
        apply(engine, engine.proposeOnline(UUID.randomUUID(), A, "Alice3", true));
        assertEquals(1, engine.view().participants().size());
        assertEquals("Alice3", engine.view().participants().get(A).name());
        assertFalse(engine.view().participants().get(A).ready());
    }

    @Test void lagAndSparseTicksUseActualElapsedTimeAndPreserveNanosecondRemainder() {
        RoundEngine engine = running();
        clock.millis(5_200);
        clock.now += 731;
        apply(engine, TestTicks.tick(engine));
        assertEquals(5_200_000_731L, engine.view().challengeNanos());
        assertEquals(5_200_000_731L, engine.view().participants().get(A).humanNanos());
        clock.millis(1_800);
        assertEquals(7_000_000_731L, engine.view().challengeNanos());
    }

    @Test void lateJoiningHumanHasSeparatePersonalTimeAndRoundElapsedJoinOffset() {
        RoundEngine engine = running();
        clock.millis(12_000);
        apply(engine, TestJoins.admit(engine, B, "Bob"));
        clock.millis(4_000); // Finding a landing and reaching it count for nobody.
        apply(engine, TestJoins.landed(engine, B, "Bob"));
        clock.millis(3_000);
        RoundSnapshot current = engine.view();
        assertEquals(19_000, current.challengeMillis());
        assertEquals(12_000_000_000L, current.participants().get(B).joinedAtChallengeNanos());
        assertEquals(3_000_000_000L, current.participants().get(B).humanNanos());
        assertEquals(19_000_000_000L, current.participants().get(A).humanNanos());
    }

    @Test void allHumansOfflinePauseTheClockInARescueThatTheirReconnectEnds() {
        RoundEngine engine = running();
        clock.millis(5_000);
        apply(engine, engine.proposeOnline(UUID.randomUUID(), A, "Alice", false));
        clock.millis(50_000);
        assertEquals(5_000, engine.view().challengeMillis());
        assertEquals(RoundPhase.RESCUE, engine.view().phase());
        assertTrue(engine.view().awaitingReconnect());
        assertEquals(130_000, engine.view().remainingPhaseMillis());
        assertEquals(ParticipantRole.HUMAN_ACTIVE, engine.view().participants().get(A).role());
        apply(engine, engine.proposeOnline(UUID.randomUUID(), A, "Alice", true));
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        assertEquals(0, engine.view().remainingPhaseMillis());
        clock.millis(2_000);
        assertEquals(7_000, engine.view().challengeMillis());
    }

    @Test void verifiedFullCheckpointResumesSameLifeButNeverCountsDowntimeOrClaimsTrustedTiming() {
        var original = running();
        clock.millis(7_000);
        apply(original, original.proposeCheckpoint(UUID.randomUUID(), false));
        var stored = original.committed();
        clock.millis(90_000);
        assertEquals(RoundPhase.RECOVERY_REQUIRED, RoundEngine.restore(stored, clock).view().phase());
        var resumed = RoundEngine.restoreVerifiedCheckpoint(stored, clock);
        assertEquals(RoundPhase.RUNNING, resumed.view().phase());
        assertTrue(resumed.view().timingUncertain());
        assertFalse(resumed.view().cleanShutdown());
        assertFalse(resumed.view().participants().get(A).online());
        clock.millis(100_000);
        assertEquals(7_000, resumed.view().challengeMillis());
        apply(resumed, resumed.proposeOnline(UUID.randomUUID(), A, "Alice", true));
        clock.millis(2_000);
        assertEquals(9_000, resumed.view().challengeMillis());
        assertEquals(stored.participants().get(A).lifeSequence(), resumed.view().participants().get(A).lifeSequence());
        assertThrows(IllegalArgumentException.class, () -> RoundEngine.restoreVerifiedCheckpoint(waiting().committed(), clock));
    }

    @Test void fullCheckpointCopyPauseDoesNotAccrueChallengeOrPersonalTime() {
        var engine = running(); clock.millis(5_000);
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), false));
        clock.millis(9_000); engine.resumeAfterCheckpoint(); clock.millis(2_000);
        assertEquals(7_000, engine.view().challengeMillis());
        assertEquals(7_000_000_000L, engine.view().participants().get(A).humanNanos());
    }

    @Test void deathScreenPausesOnlyDeadHumansWithoutEndingTheRound() {
        RoundEngine engine = running();
        clock.millis(2_000);
        apply(engine, firstLifeDeath(engine));
        clock.millis(30_000);
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
        assertEquals(2_000, engine.view().challengeMillis());
        assertThrows(IllegalStateException.class, () -> TestJoins.admit(engine, A, "Alice"));
        apply(engine, engine.proposeAdmissionRespawn(UUID.randomUUID(), A, 1));
        apply(engine, engine.proposeOnline(UUID.randomUUID(), A, "Alice", true));
        assertThrows(IllegalStateException.class, () -> firstLifeDeath(engine));
        clock.millis(3_000);
        assertEquals(5_000, engine.view().challengeMillis());
        assertEquals(2, engine.view().participants().get(A).lifeSequence());
    }

    @Test void oneDeadHumanDoesNotPauseOtherLiveHumans() {
        RoundEngine engine = running();
        apply(engine, TestJoins.admit(engine, B, "Bob"));
        apply(engine, TestJoins.landed(engine, B, "Bob"));
        apply(engine, firstLifeDeath(engine));
        clock.millis(5_000);
        assertEquals(5_000, engine.view().challengeMillis());
        assertEquals(0, engine.view().participants().get(A).humanNanos());
        assertEquals(5_000_000_000L, engine.view().participants().get(B).humanNanos());
    }

    private static RoundTransition firstLifeDeath(RoundEngine engine) {
        return engine.proposeDeathBatch(UUID.randomUUID(), engine.committed().roundId(),
                List.of(new RoundDeath(A, 1, 0, Optional.empty())), null);
    }

    @Test void writeFailureNeverPublishesProposedParticipantAndHaltsConflictActions() {
        RoundEngine engine = waiting();
        RoundTransition join = TestJoins.ready(engine, A, "Alice");
        assertTrue(engine.pending());
        assertTrue(engine.view().participants().isEmpty());
        assertThrows(IllegalStateException.class, () -> TestJoins.ready(engine, B, "Bob"));
        assertTrue(engine.reject(join, "disk full"));
        assertEquals(RoundPhase.RECOVERY_REQUIRED, engine.view().phase());
        assertTrue(engine.view().participants().isEmpty());
        assertFalse(engine.accept(join));
    }

    @Test void oldRoundOrDuplicateCallbacksCannotCommitCurrentPendingMutation() {
        RoundEngine first = waiting();
        RoundTransition old = TestJoins.ready(first, A, "Alice");
        RoundEngine second = waiting();
        RoundTransition current = TestJoins.ready(second, B, "Bob");
        assertFalse(second.accept(old));
        assertTrue(second.pending());
        assertTrue(second.accept(current));
        assertFalse(second.accept(current));
        assertFalse(second.reject(old, "old failure"));
        assertEquals(ParticipantRole.LOBBY, second.view().participants().get(B).role());
    }

    @Test void cleanStopRestoresCheckpointWithoutCountingDowntimeOrStaleOnlineSessions() {
        RoundEngine engine = running();
        clock.millis(12_345);
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
        RoundSnapshot saved = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed()));
        clock.millis(8_000_000);
        RoundEngine restored = RoundEngine.restore(saved, clock);
        assertEquals(saved.roundId(), restored.view().roundId());
        assertEquals(12_345, restored.view().challengeMillis());
        assertFalse(restored.view().participants().get(A).online());
        apply(restored, restored.proposeOnline(UUID.randomUUID(), A, "Alice", true));
        clock.millis(2_000);
        assertEquals(14_345, restored.view().challengeMillis());
        assertFalse(restored.view().timingUncertain());
    }

    @Test void dirtyStopKeepsDurableTotalsButFlagsRecoveryRatherThanInventingMissingTime() {
        RoundEngine engine = running();
        clock.millis(9_000);
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), false));
        clock.millis(6_000);
        RoundEngine restored = RoundEngine.restore(engine.committed(), clock);
        assertEquals(9_000, restored.view().challengeMillis());
        assertEquals(RoundPhase.RECOVERY_REQUIRED, restored.view().phase());
        assertTrue(restored.view().timingUncertain());
    }

    @Test void anUnresumableRoundIsVoidedByTheServerAndRotates() {
        RoundEngine engine = running();
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), false));
        RoundEngine restored = RoundEngine.restore(engine.committed(), clock);
        assertThrows(IllegalStateException.class, () -> engine.proposeVoidUnresumable(UUID.randomUUID()),
                "Only a quarantined round may be voided this way");
        apply(restored, restored.proposeVoidUnresumable(UUID.randomUUID()));
        assertEquals(RoundPhase.ROTATING, restored.view().phase());
        assertEquals(new RoundResult(RoundResult.Kind.ABORTED, null, RoundResult.UNRESUMABLE), restored.view().result());
        assertTrue(restored.view().timingUncertain());
    }

    @Test void stopKeepsCountdownRemainderAndDoesNotCountServerDowntime() {
        RoundEngine engine = waiting();
        apply(engine, TestJoins.ready(engine, A, "Alice"));
        clock.millis(7_000);
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
        clock.millis(3_000_000);
        RoundEngine restored = RoundEngine.restore(engine.committed(), clock);
        assertEquals(8_000, restored.view().remainingPhaseMillis());
        apply(restored, restored.proposeOnline(UUID.randomUUID(), A, "Alice", true));
        clock.millis(8_000);
        apply(restored, TestTicks.tick(restored));
        TestJoins.landAll(restored, t -> apply(restored, t));
        assertEquals(RoundPhase.RUNNING, restored.view().phase());
        assertEquals(0, restored.view().challengeMillis());
    }

    @Test void terminalHookCapturesTimeBeforeDatabaseLatencyAndKeepsCelebrationOrigin() {
        RoundEngine engine = running();
        clock.millis(8_765);
        RoundTransition finish = engine.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.COMPLETED, A, "verified future dragon event"));
        clock.millis(12_000);
        assertNull(engine.view().result());
        assertEquals(8_765, engine.view().challengeMillis());
        apply(engine, finish);
        assertEquals(8_765, engine.view().challengeMillis());
        assertEquals(78_000, engine.view().remainingPhaseMillis());
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.CELEBRATING, engine.view().phase());
        assertThrows(IllegalStateException.class, () -> engine.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.COMPLETED, A, "duplicate")));
        clock.millis(78_000);
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.ROTATING, engine.view().phase());
    }

    @Test void allReturnedEventPreservesResultAndFrozenTimeAndCannotBeReplayed() {
        RoundEngine engine = running();
        clock.millis(12_345);
        var result = new RoundResult(RoundResult.Kind.COMPLETED, A, "verified hook");
        apply(engine, engine.proposeFinish(UUID.randomUUID(), result));
        clock.millis(2_000);
        apply(engine, engine.proposeCelebrationComplete(UUID.randomUUID()));
        assertEquals(RoundPhase.ROTATING, engine.view().phase());
        assertEquals(0, engine.view().remainingPhaseMillis());
        assertEquals(12_345, engine.view().challengeMillis());
        assertEquals(result, engine.view().result());
        assertThrows(IllegalStateException.class, () -> engine.proposeCelebrationComplete(UUID.randomUUID()));
    }

    @Test void celebrationCompleteCannotFinishAnActiveOrFailedRound() {
        RoundEngine engine = running();
        assertThrows(IllegalStateException.class, () -> engine.proposeCelebrationComplete(UUID.randomUUID()));
        apply(engine, engine.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.FAILED, null, "failed")));
        assertThrows(IllegalStateException.class, () -> engine.proposeCelebrationComplete(UUID.randomUUID()));
        assertEquals(engine.view().rules().failureDisplayMillis(), engine.view().remainingPhaseMillis());
    }

    @Test void legacyFailedCelebrationRestoresAsFailureDisplayWithoutResettingItsTimer() {
        var failed = new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD");
        var stored = new RoundSnapshot(UUID.randomUUID(), 1, 123, 7, RulesConfig.defaults(),
                RoundPhase.CELEBRATING, PauseReason.SERVER_STOPPED, 12_345_000_000L, 17_000_000_000L,
                Map.of(), true, false, failed);
        var engine = RoundEngine.restore(stored, clock);
        clock.millis(100_000); // Time spent offline does not consume the saved display remainder.
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.SETTLING, engine.view().phase());
        assertEquals(17_000, engine.view().remainingPhaseMillis());
        clock.millis(16_999);
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.SETTLING, engine.view().phase());
        assertEquals(1, engine.view().remainingPhaseMillis());
        clock.millis(1);
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.ROTATING, engine.view().phase());
        assertEquals(12_345, engine.view().challengeMillis());
        assertEquals(failed, engine.view().result());
    }

    @Test void oldPendingTenMinuteRulesAreCappedWithoutChangingTheirFingerprint() {
        var defaults = RulesConfig.defaults();
        var legacy = RulesConfig.decode(defaults.encode().replace("successCelebrationMillis=" + defaults.successCelebrationMillis(), "successCelebrationMillis=600000"));
        RoundEngine engine = RoundEngine.create(UUID.randomUUID(), 1, 1, legacy, clock);
        apply(engine, engine.proposeWorldReady(UUID.randomUUID()));
        apply(engine, TestJoins.ready(engine, A, "Alice"));
        clock.millis(30_000);
        apply(engine, TestTicks.tick(engine));
        TestJoins.landAll(engine, t -> apply(engine, t));
        apply(engine, engine.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.COMPLETED, A, "verified hook")));
        assertEquals(180_000, engine.view().remainingPhaseMillis());
        assertEquals(legacy.fingerprint(), engine.view().rules().fingerprint());
        clock.millis(179_999);
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.CELEBRATING, engine.view().phase());
        clock.millis(1);
        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.ROTATING, engine.view().phase());
    }

    @Test void codecIsDeterministicRejectsTruncationAndDoesNotAliasMutablePlayerMap() {
        RoundEngine engine = running();
        apply(engine, TestJoins.admit(engine, B, "Bob"));
        apply(engine, TestJoins.landed(engine, B, "Bob"));
        RoundSnapshot snapshot = engine.committed();
        var reversed = new LinkedHashMap<UUID, Participant>();
        reversed.put(B, snapshot.participants().get(B)); reversed.put(A, snapshot.participants().get(A));
        RoundSnapshot copy = new RoundSnapshot(snapshot.roundId(), snapshot.sequence(), snapshot.seed(), snapshot.version(), snapshot.rules(),
                snapshot.phase(), snapshot.pauseReason(), snapshot.challengeNanos(), snapshot.remainingPhaseNanos(), reversed,
                snapshot.cleanShutdown(), snapshot.timingUncertain(), snapshot.result());
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertArrayEquals(bytes, RoundSnapshotCodec.encode(copy));
        reversed.clear();
        assertEquals(2, copy.participants().size());
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(Arrays.copyOf(bytes, bytes.length - 1)));
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(Arrays.copyOf(bytes, bytes.length + 1)));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.participants().clear());
    }

    @Test void monotonicOriginCanBeNegativeButBackwardsClockFailsClosed() {
        clock.now = -900_000_000;
        RoundEngine engine = running();
        clock.millis(7_000);
        assertEquals(7_000, engine.view().challengeMillis());
        clock.now -= 8_000_000_000L;
        assertThrows(IllegalStateException.class, engine::view);
    }

    @Test void cleanStopDuringSuccessfulCelebrationRestoresDirectlyAsRotating() {
        RoundEngine engine = running();
        clock.millis(4_000);
        var completed = new RoundResult(RoundResult.Kind.COMPLETED, A, "verified hook");
        apply(engine, engine.proposeFinish(UUID.randomUUID(), completed));
        assertEquals(RoundPhase.SETTLING, engine.committed().phase());
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
        RoundEngine settling = RoundEngine.restore(engine.committed(), clock);
        assertEquals(RoundPhase.ROTATING, settling.view().phase());

        apply(engine, TestTicks.tick(engine));
        assertEquals(RoundPhase.CELEBRATING, engine.committed().phase());
        clock.millis(10_000);
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
        RoundEngine restored = RoundEngine.restore(engine.committed(), clock);
        assertEquals(RoundPhase.ROTATING, restored.view().phase());
        assertEquals(0, restored.view().remainingPhaseMillis());
        assertEquals(completed, restored.view().result());
        assertEquals(4_000, restored.view().challengeMillis());

        var dirty = RoundEngine.restoreForRecovery(engine.committed(), clock);
        assertEquals(RoundPhase.RECOVERY_REQUIRED, dirty.view().phase());
    }

    @Test void inconsistentTerminalSnapshotCannotBeLoadedAsAUsableRace() {
        RoundSnapshot current = running().committed();
        assertThrows(IllegalArgumentException.class, () -> new RoundSnapshot(current.roundId(), current.sequence(), current.seed(), current.version(), current.rules(),
                RoundPhase.CELEBRATING, PauseReason.SETTLED, 0, 10, current.participants(), false, false, null));
        assertThrows(IllegalArgumentException.class, () -> new RoundSnapshot(current.roundId(), current.sequence(), current.seed(), current.version(), current.rules(),
                RoundPhase.RUNNING, PauseReason.NONE, 0, 0, current.participants(), false, false,
                new RoundResult(RoundResult.Kind.COMPLETED, A, "inconsistent imported row")));
    }

    @Test void lobbyOnlyParticipantCannotWinButOfflineHumanAttackKeepsAValidWinner() {
        RoundEngine engine = waiting();
        apply(engine, TestJoins.unready(engine, B, "Bob"));
        apply(engine, TestJoins.ready(engine, A, "Alice"));
        clock.millis(30_000);
        apply(engine, TestTicks.tick(engine));
        TestJoins.landAll(engine, t -> apply(engine, t));
        assertThrows(IllegalArgumentException.class, () -> engine.proposeFinish(UUID.randomUUID(),
                new RoundResult(RoundResult.Kind.COMPLETED, B, "invalid lobby attribution")));
        assertFalse(engine.pending());
        apply(engine, engine.proposeOnline(UUID.randomUUID(), A, "Alice", false));
        apply(engine, engine.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.COMPLETED, A, "offline human projectile")));
        assertEquals(A, engine.committed().result().winner());
    }
}
