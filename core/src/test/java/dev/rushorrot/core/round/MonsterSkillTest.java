package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.GameMode;
import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MonsterSkillTest {
    private final UUID round = UUID.randomUUID(), player = UUID.randomUUID();
    private final Clock clock = new Clock();
    private static final long NOW = 1_800_000_000_000L;
    private static class Clock implements MonotonicClock {
        long now;
        public long nanoTime() { return now; }
        void seconds(long seconds) { now += seconds * 1_000_000_000L; }
    }
    private static void apply(RoundEngine engine, RoundTransition transition) { assertTrue(engine.accept(transition)); }
    private Participant current(RoundEngine engine) { return engine.view().participants().get(player); }
    private RoundEngine fixture(ParticipantRole role, RulesConfig rules, Map<MonsterSkill, Long> cooldowns) {
        return fixture(role, MonsterRole.SKELETON, rules, cooldowns);
    }
    private RoundEngine fixture(ParticipantRole role, MonsterRole monsterRole, RulesConfig rules, Map<MonsterSkill, Long> cooldowns) {
        return fixture(role, monsterRole, rules, cooldowns, quiverWallet(rules));
    }
    private RoundEngine fixture(ParticipantRole role, MonsterRole monsterRole, RulesConfig rules, Map<MonsterSkill, Long> cooldowns,
                                MonsterWallet wallet) {
        var participant = new Participant(player, "Skill", role, false, false, 123, 0, 3, false,
                monsterRole, MonsterDimension.OVERWORLD, 0, 4, cooldowns).withWallet(wallet);
        var snapshot = new RoundSnapshot(round, 1, 123, 0, rules, RoundPhase.RUNNING,
                PauseReason.SERVER_STOPPED, 123, 0, Map.of(player, participant), true, false, null);
        var engine = RoundEngine.restore(snapshot, clock);
        apply(engine, engine.proposeOnline(UUID.randomUUID(), player, "Skill", true));
        return engine;
    }
    /** A skeleton's wallet with the assault upgrade at its top level, which earns the quiver, and nothing left to spend. */
    private static MonsterWallet quiverWallet(RulesConfig rules) {
        var wallet = MonsterWallet.EMPTY.credit(176).chooseRole(rules, MonsterRole.SKELETON);
        for (int level = 1; level < BowArm.MAX_LEVEL; level++)
            wallet = wallet.buy(rules, MonsterRole.SKELETON, ShopOffer.ARMS_ASSAULT, wallet.nextPrice(rules, ShopOffer.ARMS_ASSAULT));
        assertTrue(wallet.bowArms().has(BowSkill.QUIVER));
        return wallet;
    }
    /** Keep the reservation tests' historical 90-second window independent of production defaults. */
    private static RulesConfig skillRules(long cooldown) {
        var base = RulesConfig.defaults();
        var values = new LinkedHashMap<>(base.combatValues());
        values.put("skeleton.burstCooldownMillis", (double)cooldown);
        return new RulesConfig(base.schemaVersion(), base.mode(), base.minecraftVersion(), base.difficulty(),
                base.generationRule(), values, base.startCountdownMillis(),
                base.successCelebrationMillis(), base.failureDisplayMillis());
    }
    private RoundEngine deployed() {
        var engine = fixture(ParticipantRole.MONSTER_LOBBY, skillRules(90_000), Map.of());
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, player, 3, 4));
        return engine;
    }
    private RoundTransition skill(RoundEngine engine, MonsterSkill skill, long now) {
        return engine.proposeMonsterSkill(UUID.randomUUID(), round, player, 3,
                current(engine).monsterDeploymentSequence(), skill, now);
    }

    @Test void reservationRemainsInvisibleUntilAcceptAndPendingOrRepeatedUsesCannotResetIt() {
        var engine = deployed();
        var pending = skill(engine, MonsterSkill.SKELETON_QUIVER, NOW);
        assertEquals(0, current(engine).monsterSkillRemainingMillis(MonsterSkill.SKELETON_QUIVER, NOW));
        assertEquals(NOW + 90_000, pending.after().participants().get(player).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
        assertThrows(IllegalStateException.class, () -> skill(engine, MonsterSkill.SKELETON_QUIVER, NOW));
        apply(engine, pending);
        assertEquals(90_000, current(engine).monsterSkillRemainingMillis(MonsterSkill.SKELETON_QUIVER, NOW));
        assertThrows(IllegalStateException.class, () -> skill(engine, MonsterSkill.SKELETON_QUIVER, NOW + 89_999));
        apply(engine, skill(engine, MonsterSkill.SKELETON_QUIVER, NOW + 90_000));
        assertEquals(NOW + 180_000, current(engine).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
    }

    @Test void rejectedReservationCannotExposeDeadlineOrBeCompensatedAndReopenUsesStoredState() {
        var engine = deployed();
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
        var stored = engine.committed();
        var reservation = skill(engine, MonsterSkill.SKELETON_QUIVER, NOW);
        assertTrue(engine.reject(reservation, "fixture disk failure"));
        assertEquals(RoundPhase.RECOVERY_REQUIRED, engine.committed().phase());
        assertTrue(current(engine).monsterSkillReadyAtMillis().isEmpty());
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterSkillCancelled(UUID.randomUUID(), round, player,
                3, 5, MonsterSkill.SKELETON_QUIVER, NOW + 90_000, 0));
        var reopened = RoundEngine.restore(RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(stored)), clock);
        assertTrue(current(reopened).monsterSkillReadyAtMillis().isEmpty());
        apply(reopened, reopened.proposeOnline(UUID.randomUUID(), player, "Skill", true));
        clock.seconds(45);
        apply(reopened, reopened.proposeMonsterDeploy(UUID.randomUUID(), round, player, 3, 5));
        apply(reopened, skill(reopened, MonsterSkill.SKELETON_QUIVER, NOW));
        assertEquals(NOW + 90_000, current(reopened).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
    }

    @Test void onlyABowThatEarnedTheQuiverMayOpenIt() {
        var rules = skillRules(90_000);
        // Assault one level short of the top: every number of the upgrade, but not its skill.
        var almost = MonsterWallet.EMPTY.credit(112).chooseRole(rules, MonsterRole.SKELETON);
        for (int level = 1; level < BowArm.MAX_LEVEL - 1; level++)
            almost = almost.buy(rules, MonsterRole.SKELETON, ShopOffer.ARMS_ASSAULT, almost.nextPrice(rules, ShopOffer.ARMS_ASSAULT));
        for (var wallet : List.of(MonsterWallet.EMPTY, almost)) {
            var engine = fixture(ParticipantRole.MONSTER_LOBBY, MonsterRole.SKELETON, rules, Map.of(), wallet);
            apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, player, 3, 4));
            assertThrows(IllegalStateException.class, () -> skill(engine, MonsterSkill.SKELETON_QUIVER, NOW));
            assertFalse(engine.pending());
            assertTrue(current(engine).monsterSkillReadyAtMillis().isEmpty(), "Nothing is reserved for a bow without the quiver");
        }
        var earned = deployed();
        apply(earned, skill(earned, MonsterSkill.SKELETON_QUIVER, NOW));
    }

    @Test void roleRoundLifeDeploymentOnlineAndRunningPhaseAreAllRequired() {
        var engine = deployed();
        var wrongRole = fixture(ParticipantRole.MONSTER_LOBBY, MonsterRole.ZOMBIE, skillRules(90_000), Map.of());
        apply(wrongRole, wrongRole.proposeMonsterDeploy(UUID.randomUUID(), round, player, 3, 4));
        assertThrows(IllegalStateException.class, () -> skill(wrongRole, MonsterSkill.SKELETON_QUIVER, NOW));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterSkill(UUID.randomUUID(), UUID.randomUUID(), player, 3, 5, MonsterSkill.SKELETON_QUIVER, NOW));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterSkill(UUID.randomUUID(), round, player, 4, 5, MonsterSkill.SKELETON_QUIVER, NOW));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterSkill(UUID.randomUUID(), round, player, 3, 4, MonsterSkill.SKELETON_QUIVER, NOW));
        apply(engine, engine.proposeOnline(UUID.randomUUID(), player, "Skill", false));
        assertThrows(IllegalStateException.class, () -> skill(engine, MonsterSkill.SKELETON_QUIVER, NOW));
        apply(engine, engine.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.FAILED, null, "fixture")));
        assertThrows(IllegalStateException.class, () -> skill(engine, MonsterSkill.SKELETON_QUIVER, NOW));
        assertFalse(engine.pending());
        var human = fixture(ParticipantRole.HUMAN_ACTIVE, RulesConfig.defaults(), Map.of());
        assertThrows(IllegalStateException.class, () -> skill(human, MonsterSkill.SKELETON_QUIVER, NOW));
    }

    @Test void activeSkillUsesRoundConfigWhileLegacyDeadlinesSurviveRolesOutingsAndDeath() {
        var engine = fixture(ParticipantRole.MONSTER_LOBBY, skillRules(7_000),
                Map.of(MonsterSkill.ZOMBIE_SUMMON, NOW + 123_000));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, player, 3, 4));
        apply(engine, skill(engine, MonsterSkill.SKELETON_QUIVER, NOW));
        apply(engine, engine.proposeMonsterDeath(UUID.randomUUID(), round, player, 3, 5));
        apply(engine, engine.proposeMonsterRole(UUID.randomUUID(), round, player, 3, 5, MonsterRole.ZOMBIE));
        clock.seconds(45);
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, player, 3, 5));
        assertThrows(IllegalStateException.class, () -> skill(engine, MonsterSkill.SKELETON_QUIVER, NOW + 30_000));
        assertThrows(IllegalStateException.class, () -> skill(engine, MonsterSkill.ZOMBIE_SUMMON, NOW + 30_000));
        assertEquals(Map.of(MonsterSkill.ZOMBIE_SUMMON, NOW + 123_000,
                MonsterSkill.SKELETON_QUIVER, NOW + 7_000), current(engine).monsterSkillReadyAtMillis());
        apply(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, player, 3, 6));
        apply(engine, engine.proposeMonsterRole(UUID.randomUUID(), round, player, 3, 6, MonsterRole.SKELETON));
        clock.seconds(30);
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, player, 3, 6));
        apply(engine, skill(engine, MonsterSkill.SKELETON_QUIVER, NOW + 60_000));
        assertEquals(NOW + 67_000, current(engine).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
        assertEquals(63_000, current(engine).monsterSkillRemainingMillis(MonsterSkill.ZOMBIE_SUMMON, NOW + 60_000));
    }

    @Test void retiredSummonIdAndCooldownCodecRemainReadableButNoNewReservationCanBeMade() {
        assertEquals(MonsterSkill.ZOMBIE_SUMMON, MonsterSkill.fromId("zombie.summon"));
        assertTrue(MonsterSkill.ZOMBIE_SUMMON.retired());
        assertFalse(MonsterSkill.SKELETON_QUIVER.retired());
        var engine = fixture(ParticipantRole.MONSTER_LOBBY, MonsterRole.ZOMBIE, RulesConfig.defaults(),
                Map.of(MonsterSkill.ZOMBIE_SUMMON, NOW + 90_000));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, player, 3, 4));
        var before = engine.committed();
        var decoded = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(before));
        assertEquals(before, decoded);
        assertEquals(45_000, decoded.participants().get(player).monsterSkillRemainingMillis(MonsterSkill.ZOMBIE_SUMMON, NOW + 45_000));
        var rejected = assertThrows(IllegalStateException.class, () -> skill(engine, MonsterSkill.ZOMBIE_SUMMON, NOW + 90_000));
        assertTrue(rejected.getMessage().contains("已退役"));
        assertFalse(engine.pending());
        assertEquals(before, engine.committed());
    }

    @Test void normalNewHumanLifeAndHardcoreDeathKeepTheSameUuidSkillDeadlines() {
        var cooldowns = Map.of(MonsterSkill.ZOMBIE_SUMMON, NOW + 90_000, MonsterSkill.SKELETON_QUIVER, NOW + 20_000);
        var normal = fixture(ParticipantRole.HUMAN_ACTIVE, RulesConfig.defaults().withMode(GameMode.NORMAL), cooldowns);
        apply(normal, normal.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(player, 3, 4, Optional.empty())), null));
        apply(normal, normal.proposeAdmissionRespawn(UUID.randomUUID(), player, 3));
        assertEquals(4, current(normal).lifeSequence());
        assertEquals(cooldowns, current(normal).monsterSkillReadyAtMillis());
        var hardcore = fixture(ParticipantRole.HUMAN_ACTIVE, RulesConfig.defaults(), cooldowns);
        apply(hardcore, hardcore.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(player, 3, 4, Optional.empty())), null));
        assertEquals(cooldowns, current(hardcore).monsterSkillReadyAtMillis());
        var p = current(hardcore);
        assertEquals(cooldowns, p.withSession("Copy", false).monsterSkillReadyAtMillis());
        assertEquals(cooldowns, p.withReady(false).monsterSkillReadyAtMillis());
        assertEquals(cooldowns, p.withRole(ParticipantRole.HUMAN_RESPAWNING).monsterSkillReadyAtMillis());
        assertEquals(cooldowns, p.accrue(1).monsterSkillReadyAtMillis());
        assertEquals(cooldowns, p.start(1).monsterSkillReadyAtMillis());
        assertEquals(cooldowns, p.selectMonster(MonsterRole.CREEPER, MonsterDimension.END).monsterSkillReadyAtMillis());
        assertEquals(cooldowns, p.monsterLobby(1).monsterSkillReadyAtMillis());
        assertEquals(cooldowns, p.deployMonster().monsterSkillReadyAtMillis());
        assertEquals(cooldowns, p.elapseMonsterCooldown(1).monsterSkillReadyAtMillis());
    }

    @Test void codecAndRestartKeepWallDeadlineWhileOfflineAndDowntimeAdvanceRemaining() {
        var engine = deployed();
        apply(engine, skill(engine, MonsterSkill.SKELETON_QUIVER, NOW));
        apply(engine, engine.proposeCheckpoint(UUID.randomUUID(), true));
        var saved = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed()));
        assertEquals(engine.committed(), saved);
        clock.seconds(500);
        var reopened = RoundEngine.restore(saved, clock);
        assertEquals(45_000, current(reopened).monsterSkillRemainingMillis(MonsterSkill.SKELETON_QUIVER, NOW + 45_000));
        assertEquals(0, current(reopened).monsterSkillRemainingMillis(MonsterSkill.SKELETON_QUIVER, NOW + 90_000));
        apply(reopened, reopened.proposeOnline(UUID.randomUUID(), player, "Skill", true));
        assertEquals(NOW + 90_000, current(reopened).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
        clock.seconds(45);
        apply(reopened, reopened.proposeMonsterDeploy(UUID.randomUUID(), round, player, 3, 5));
        apply(reopened, skill(reopened, MonsterSkill.SKELETON_QUIVER, NOW + 500_000));
    }

    @Test void failedEffectCompensationRestoresOldDeadlineAndRejectsStaleNonceOrInvalidRefund() {
        var previous = NOW - 10;
        var engine = fixture(ParticipantRole.MONSTER_LOBBY, skillRules(90_000), Map.of(MonsterSkill.SKELETON_QUIVER, previous));
        apply(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, player, 3, 4));
        apply(engine, skill(engine, MonsterSkill.SKELETON_QUIVER, NOW));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterSkillCancelled(UUID.randomUUID(), round, player, 3, 5,
                MonsterSkill.SKELETON_QUIVER, NOW + 90_000, NOW + 1));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterSkillCancelled(UUID.randomUUID(), round, player, 3, 5,
                MonsterSkill.SKELETON_QUIVER, NOW + 90_000, 0));
        apply(engine, engine.proposeMonsterSkillCancelled(UUID.randomUUID(), round, player, 3, 5,
                MonsterSkill.SKELETON_QUIVER, NOW + 90_000, previous));
        assertEquals(previous, current(engine).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
        apply(engine, skill(engine, MonsterSkill.SKELETON_QUIVER, NOW));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterSkillCancelled(UUID.randomUUID(), round, player, 3, 5,
                MonsterSkill.SKELETON_QUIVER, NOW + 90_000, previous));
        assertEquals(NOW + 90_001, current(engine).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
    }

    @Test void invalidWallTimesAndOverflowFailWithoutPendingMutation() {
        var engine = deployed();
        assertThrows(IllegalArgumentException.class, () -> skill(engine, MonsterSkill.SKELETON_QUIVER, -1));
        assertThrows(IllegalArgumentException.class, () -> skill(engine, MonsterSkill.SKELETON_QUIVER, Long.MAX_VALUE));
        assertFalse(engine.pending());
        assertThrows(IllegalArgumentException.class, () -> current(engine).monsterSkillRemainingMillis(MonsterSkill.SKELETON_QUIVER, -1));
    }

    @Test void theQuiverReservesItsWindowAndTheTiersRestAtOnce() {
        assertEquals(5_000, MonsterSkill.QUIVER_WINDOW_MILLIS);
        var current = RulesConfig.defaults();
        assertEquals(List.of(45_000L, 35_000L, 25_000L, 15_000L, 15_000L), List.of(1, 2, 3, 4, 5).stream()
                .map(tier -> MonsterSkill.SKELETON_QUIVER.cooldownMillis(current, tier)).toList());
        assertEquals(45_000, MonsterSkill.SKELETON_QUIVER.cooldownMillis(current, 0), "An outing with no tier reads one star");
        // A round saved with a single configured cooldown keeps it for an outing with no tier; a tiered sortie reads the table.
        assertEquals(7_000, MonsterSkill.SKELETON_QUIVER.cooldownMillis(skillRules(7_000), 0));
        assertEquals(25_000, MonsterSkill.SKELETON_QUIVER.cooldownMillis(skillRules(7_000), 3));
        assertEquals("skeleton.burst", MonsterSkill.SKELETON_QUIVER.id(), "The persisted ID outlives the triple volley");
        assertEquals(MonsterSkill.SKELETON_QUIVER, MonsterSkill.fromId("skeleton.burst"));
    }
}
