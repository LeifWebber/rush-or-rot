package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.RulesConfig;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MonsterRoundTest {
    private final UUID round = UUID.randomUUID();
    private final UUID player = UUID.randomUUID();
    private final UUID survivor = UUID.randomUUID();
    private final Clock clock = new Clock();
    private static class Clock implements MonotonicClock {
        long now;
        public long nanoTime() { return now; }
        void seconds(long seconds) { now += seconds * 1_000_000_000L; }
    }
    private static void apply(RoundEngine engine, RoundTransition event) { assertTrue(engine.accept(event)); }
    private Participant player(RoundEngine engine) { return engine.view().participants().get(player); }
    private RoundEngine monster() {
        var engine = RoundEngine.create(round, 1, 123, RulesConfig.defaults(), clock);
        apply(engine, engine.proposeWorldReady(UUID.randomUUID()));
        apply(engine, TestJoins.ready(engine, player, "Monster"));
        // The survivor starts with the round, so no 初入荒野 shelter keeps the monster from hunting it.
        apply(engine, TestJoins.ready(engine, survivor, "Survivor"));
        clock.seconds(30);
        apply(engine, TestTicks.tick(engine));
        TestJoins.landAll(engine, t -> apply(engine, t));
        clock.seconds(4);
        apply(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(player, 1, 0, Optional.empty())), null));
        return engine;
    }
    /** Hunts the survivor and lands. */
    private void deploy(RoundEngine engine, int expected) {
        TestHunts.deploy(engine, round, player, 1, expected, survivor, t -> apply(engine, t));
    }
    /** Hunts the survivor without landing yet, as before the platform finds the drop point. */
    private void hunt(RoundEngine engine, int expected) {
        apply(engine, hunting(engine, round, 1, expected));
    }
    private RoundTransition hunting(RoundEngine engine, UUID roundId, int life, int expected) {
        return TestHunts.propose(engine, roundId, player, life, expected, survivor);
    }

    @Test void firstDeathStartsFullWaitAndMonsterWaitDoesNotResumeHumanTiming() {
        var engine = monster();
        apply(engine, engine.proposeOnline(UUID.randomUUID(), survivor, "Survivor", false));
        assertEquals(45_000_000_000L, player(engine).monsterCooldownNanos());
        assertEquals(MonsterRole.ZOMBIE, player(engine).monsterRole());
        clock.seconds(44);
        assertEquals(1_000_000_000L, player(engine).monsterCooldownNanos());
        assertEquals(4_000_000_000L, engine.view().challengeNanos());
        assertEquals(PauseReason.RESCUE, engine.view().pauseReason());
        // A monster only sets out onto an online human: the survivor returns for the last second of the wait.
        apply(engine, engine.proposeOnline(UUID.randomUUID(), survivor, "Survivor", true));
        assertThrows(IllegalStateException.class, () -> deploy(engine, 0));
        clock.seconds(1);
        deploy(engine, 0);
        assertEquals(ParticipantRole.MONSTER_DEPLOYED, player(engine).role());
        assertEquals(1, player(engine).monsterDeploymentSequence());
        assertEquals(4_000_000_000L, player(engine).humanNanos());
        assertEquals(5_000_000_000L, engine.view().challengeNanos(), "Only the survivor's second back counts");
    }

    @Test void choicesAndQualificationSurviveOutingsReturnsDeathsAndSessionUpdates() {
        var engine = monster();
        apply(engine, engine.proposeMonsterRole(UUID.randomUUID(), round, player, 1, 0,
                MonsterRole.SKELETON));
        clock.seconds(45);
        deploy(engine, 0);
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterRole(UUID.randomUUID(), round,
                player, 1, 1, MonsterRole.CREEPER));
        apply(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, player, 1, 1));
        assertEquals(0, player(engine).monsterCooldownNanos(), "A deliberate return needs no deploy wait");
        deploy(engine, 1);
        apply(engine, engine.proposeMonsterDeath(UUID.randomUUID(), round, player, 1, 2));
        Participant current = player(engine);
        assertEquals(MonsterRole.SKELETON, current.monsterRole());
        assertEquals(2, current.monsterDeploymentSequence());
        var entitled = Participant.of(player, "Entitled", d -> {
            d.role = current.role(); d.online = true; d.humanNanos = current.humanNanos();
            d.joinedAtChallengeNanos = 0; d.lifeSequence = 1; d.revivalCharges = 1;
            d.monsterRole = current.monsterRole(); d.monsterCooldownNanos = current.monsterCooldownNanos();
            d.monsterDeploymentSequence = 2;
        });
        assertTrue(entitled.withSession("Renamed", false).revivalEntitled());
        assertEquals(MonsterRole.SKELETON, TestHunts.deployed(entitled).monsterRole());
        assertEquals(2, entitled.start(0).monsterDeploymentSequence());
    }

    @Test void currentRoundLifeOutingOnlineAndPhaseAllGateEveryMutation() {
        var engine = monster();
        clock.seconds(45);
        assertThrows(IllegalStateException.class, () -> hunting(engine, UUID.randomUUID(), 1, 0));
        assertThrows(IllegalStateException.class, () -> hunting(engine, round, 2, 0));
        assertThrows(IllegalStateException.class, () -> hunting(engine, round, 1, 3));
        deploy(engine, 0);
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterReturn(UUID.randomUUID(), round, player, 1, 0));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterDeath(UUID.randomUUID(), round, player, 1, 0));
        apply(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, player, 1, 1));
        apply(engine, engine.proposeOnline(UUID.randomUUID(), player, "Offline", false));
        clock.seconds(45);
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterRole(UUID.randomUUID(), round, player, 1, 1,
                MonsterRole.CREEPER));
        assertThrows(IllegalStateException.class, () -> deploy(engine, 1));
        apply(engine, engine.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.FAILED, null, "fixture")));
        assertThrows(IllegalStateException.class, () -> hunting(engine, round, 1, 1));
        assertFalse(engine.pending());
    }

    @Test void outsideDisconnectReturnsToLobbyAndOfflineWaitFreezesUntilReconnect() {
        var engine = monster();
        clock.seconds(45);
        deploy(engine, 0);
        apply(engine, engine.proposeOnline(UUID.randomUUID(), player, "Outside", false));
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(engine).role());
        clock.seconds(90);
        assertEquals(45_000_000_000L, player(engine).monsterCooldownNanos());
        apply(engine, engine.proposeOnline(UUID.randomUUID(), player, "Returned", true));
        clock.seconds(7);
        assertEquals(38_000_000_000L, player(engine).monsterCooldownNanos());
    }

    @Test void cleanRestartPreservesLobbyRemainderAndOutsideReconnectStartsTheFullWait() {
        var engine = monster();
        clock.seconds(11);
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
        clock.seconds(100_000);
        var restored = RoundEngine.restore(RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed())), clock);
        assertEquals(34_000_000_000L, player(restored).monsterCooldownNanos());
        apply(restored, restored.proposeOnline(UUID.randomUUID(), player, "Monster", true));
        apply(restored, restored.proposeOnline(UUID.randomUUID(), survivor, "Survivor", true));
        clock.seconds(34);
        deploy(restored, 0);
        apply(restored, restored.proposeCheckpoint(UUID.randomUUID(), true));
        clock.seconds(100_000);
        restored = RoundEngine.restore(restored.committed(), clock);
        assertEquals(ParticipantRole.MONSTER_DEPLOYED, player(restored).role());
        apply(restored, restored.proposeOnline(UUID.randomUUID(), player, "Monster", true));
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(restored).role());
        assertEquals(45_000_000_000L, player(restored).monsterCooldownNanos());
    }

    @Test void failedOrPendingDurableAdmissionCannotExposeOutsideIdentity() {
        var engine = monster();
        clock.seconds(45);
        var proposal = hunting(engine, round, 1, 0);
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(engine).role());
        assertThrows(IllegalStateException.class, () -> deploy(engine, 0));
        assertTrue(engine.reject(proposal, "disk failure"));
        assertEquals(RoundPhase.RECOVERY_REQUIRED, engine.view().phase());
        assertEquals(0, player(engine).monsterDeploymentSequence());
    }

    @Test void safetyCancellationRefundsCooldownButCannotCancelTheReplacementOuting() {
        var engine = monster();
        clock.seconds(45);
        // The platform's safety recheck cancels a hunt before it lands.
        hunt(engine, 0);
        apply(engine, engine.proposeMonsterDeployCancelled(UUID.randomUUID(), round, player, 1, 1));
        assertEquals(ParticipantRole.MONSTER_LOBBY, player(engine).role());
        assertEquals(0, player(engine).monsterCooldownNanos());
        hunt(engine, 1);
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterDeployCancelled(UUID.randomUUID(), round, player, 1, 1));
        assertEquals(2, player(engine).monsterDeploymentSequence());
    }

    @Test void committedSelectionCodecAndCopiesRetainQualificationAndCounters() {
        Participant chosen = Participant.of(player, "Chosen", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 99; d.joinedAtChallengeNanos = 5;
            d.lifeSequence = 7; d.revivalCharges = 1; d.monsterRole = MonsterRole.CREEPER;
            d.monsterCooldownNanos = 9_999; d.monsterDeploymentSequence = 4;
        });
        var snapshot = new RoundSnapshot(round, 1, 2, 3, RulesConfig.defaults(), RoundPhase.RUNNING,
                PauseReason.NO_ONLINE_HUMANS, 99, 0, Map.of(player, chosen), false, false, null);
        assertEquals(snapshot, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(snapshot)));
        assertEquals(chosen.monsterRole(), chosen.withReady(false).monsterRole());
        assertEquals(chosen.monsterRole(), chosen.withSession("Other", false).monsterRole());
        assertTrue(chosen.monsterLobby(30).revivalEntitled());
        assertTrue(chosen.deployMonster(Sortie.onto(UUID.randomUUID())).revivalEntitled());
    }
}
