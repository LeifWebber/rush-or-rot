package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.hunt.PersonalHuntRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * docs/plan/悬赏分档与追猎强度.md §3, §4 and §6: a monster that falls on a sortie is locked from its quarry alone, for
 * as long as the starriest of the quarry and the humans who took part in the death say; a return locks nobody; a
 * human's stars cap how many monsters hunt it at once and price its head.
 */
class HuntLockTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    /** One star: the longest lock. */
    private static final long LOCK = 120_000_000_000L;
    private final UUID round = UUID.randomUUID();
    private final UUID quarry = UUID.randomUUID();
    private final UUID killer = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final UUID monster = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();
    private final long[] now = {0};

    /** 19 points: three stars. */
    private static final HumanThreat NETHER = new HumanThreat(1, 0, 0, java.util.Set.of("minecraft:story/mine_diamond",
            "minecraft:story/enter_the_nether", "minecraft:story/smelt_iron", "minecraft:story/obtain_armor",
            "minecraft:story/iron_tools", "minecraft:story/lava_bucket", "minecraft:story/form_obsidian"));

    @Test void anotherHumansKillLocksOnlyTheQuarryAndBenchesNoOne() {
        var engine = deployed(HumanThreat.NONE, HumanThreat.NONE);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(death(Optional.of(sword(killer)))), null));
        var p = engine.committed().participants().get(monster);
        assertEquals(ParticipantRole.MONSTER_LOBBY, p.role());
        assertEquals(Optional.empty(), p.quarry());
        assertEquals(0, p.monsterCooldownNanos(), "A defeat no longer benches the monster");
        assertEquals(Map.of(quarry, LOCK), p.huntLocks(), "The killer was not this sortie's quarry");
        assertEquals(12, p.wallet().coins(), "A one-star killer pays twelve coins");
    }

    @Test void theLockFollowsTheQuarrysStarsAndTheCoinsTheKillers() {
        var engine = deployed(NETHER, HumanThreat.NONE);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(death(Optional.of(sword(killer)))), null));
        var p = engine.committed().participants().get(monster);
        assertEquals(Map.of(quarry, 60_000_000_000L), p.huntLocks(), "Three stars lock for a minute");
        assertEquals(12, p.wallet().coins(), "A one-star killer pays twelve");
    }

    @Test void theQuarrysOwnKillLocksItOnce() {
        var engine = deployed(HumanThreat.NONE, HumanThreat.NONE);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(death(Optional.of(sword(quarry)))), null));
        assertEquals(Map.of(quarry, LOCK), engine.committed().participants().get(monster).huntLocks());
    }

    @Test void aGangUpLocksTheQuarryForAsShortAsItsStarriestMemberSays() {
        var engine = deployed(HumanThreat.NONE, NETHER);
        var death = new RoundDeath(monster, 1, 3, Optional.empty(), Optional.of(sword(other)), true, Optional.empty(),
                Optional.empty(), List.of(sword(killer), sword(other)));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(death), null));
        assertEquals(Map.of(quarry, 60_000_000_000L), engine.committed().participants().get(monster).huntLocks(),
                "A three-star helper's hit sets the quarry's lock, and only the quarry is wary");
    }

    @Test void aStarrierQuarryIsNeverLengthenedByAWeakerHelper() {
        var engine = deployed(NETHER, HumanThreat.NONE);
        var death = new RoundDeath(monster, 1, 3, Optional.empty(), Optional.of(sword(killer)), true, Optional.empty(),
                Optional.empty(), List.of(sword(killer)));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(death), null));
        assertEquals(Map.of(quarry, 60_000_000_000L), engine.committed().participants().get(monster).huntLocks());
    }

    @Test void aStarryKillCreditAloneAlsoShortensTheLock() {
        var engine = deployed(HumanThreat.NONE, NETHER);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(death(Optional.of(sword(killer)))), null));
        var p = engine.committed().participants().get(monster);
        assertEquals(Map.of(quarry, 60_000_000_000L), p.huntLocks());
        assertEquals(20, p.wallet().coins(), "A three-star killer pays twenty");
    }

    @Test void aStaleLifeOrAMonsterAmongTheAssailantsDoesNotCount() {
        var engine = deployed(HumanThreat.NONE, NETHER);
        var oldLife = new CombatOrigin(round, UUID.randomUUID(), new CombatActor(killer, ParticipantRole.HUMAN_ACTIVE, 2, 0),
                AttackKind.MELEE, Optional.empty(), List.of());
        var death = new RoundDeath(monster, 1, 3, Optional.empty(), Optional.empty(), false, Optional.empty(),
                Optional.empty(), List.of(oldLife));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(death), null));
        assertEquals(Map.of(quarry, LOCK), engine.committed().participants().get(monster).huntLocks());
    }

    @Test void anEnvironmentalDeathStillLocksTheQuarry() {
        var engine = deployed(HumanThreat.NONE, HumanThreat.NONE);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(death(Optional.empty())), null));
        var p = engine.committed().participants().get(monster);
        assertEquals(Map.of(quarry, LOCK), p.huntLocks());
        assertEquals(0, p.monsterCooldownNanos());
        assertEquals(0, p.wallet().coins(), "Nobody hit it: no coins");
    }

    @Test void aDeliberateReturnLocksNobody() {
        var engine = deployed(HumanThreat.NONE, HumanThreat.NONE);
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3));
        var p = engine.committed().participants().get(monster);
        assertTrue(p.huntLocks().isEmpty());
        assertEquals(Optional.empty(), p.quarry());
        accept(engine, engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, monster, 1, 3, MonsterRole.ZOMBIE, quarry, 1), 3));
    }

    @Test void theLockedQuarryCannotBeHuntedButTheKillerCanAtOnce() {
        var engine = deployed(HumanThreat.NONE, HumanThreat.NONE);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(death(Optional.of(sword(killer)))), null));
        var refused = assertThrows(Refusal.Exception.class, () -> engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, monster, 1, 3, MonsterRole.ZOMBIE, quarry, 1), 3));
        assertEquals(Refusal.HUNT_LOCKED, refused.refusal());
        accept(engine, engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, monster, 1, 3, MonsterRole.ZOMBIE, killer, 1), 3));
        assertEquals(ParticipantRole.MONSTER_DEPLOYED, engine.committed().participants().get(monster).role());
    }

    @Test void theLockRunsWhileHuntingOthersAndIsForgottenWhenSpent() {
        var engine = deployed(HumanThreat.NONE, HumanThreat.NONE);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(death(Optional.of(sword(killer)))), null));
        accept(engine, engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, monster, 1, 3, MonsterRole.ZOMBIE, other, 1), 3));
        now[0] = 30_000_000_000L;
        assertEquals(90_000_000_000L, engine.view().participants().get(monster).huntLockNanos(quarry));
        now[0] = 121_000_000_000L;
        assertTrue(engine.view().participants().get(monster).huntLocks().isEmpty());
    }

    @Test void eachDefeatLocksOnlyThatSortiesQuarry() {
        var engine = deployed(HumanThreat.NONE, HumanThreat.NONE);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(death(Optional.of(sword(killer)))), null));
        now[0] = 20_000_000_000L;
        accept(engine, engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, monster, 1, 3, MonsterRole.ZOMBIE, other, 1), 3));
        accept(engine, engine.proposeMonsterLanded(UUID.randomUUID(), round, monster, 1, 4, 0));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(monster, 1, 4, Optional.empty(), Optional.of(sword(killer)), true)), null));
        assertEquals(0, engine.committed().participants().get(monster).huntLockNanos(killer));
        assertEquals(LOCK, engine.committed().participants().get(monster).huntLockNanos(other));
        assertEquals(100_000_000_000L, engine.committed().participants().get(monster).huntLockNanos(quarry));
    }

    @Test void aSecondDefeatOnTheSameQuarryRestartsTheLockWithoutStacking() {
        var engine = deployed(HumanThreat.NONE, HumanThreat.NONE);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(death(Optional.empty())), null));
        now[0] = 20_000_000_000L;
        accept(engine, engine.proposeAdminHuntUnlock(UUID.randomUUID(), round, monster, quarry));
        accept(engine, engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, monster, 1, 3, MonsterRole.ZOMBIE, quarry, 1), 3));
        accept(engine, engine.proposeMonsterLanded(UUID.randomUUID(), round, monster, 1, 4, 0));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(monster, 1, 4, Optional.empty(), Optional.empty(), false)), null));
        assertEquals(LOCK, engine.committed().participants().get(monster).huntLockNanos(quarry));
    }

    @Test void aHumansStarsCapTheMonstersOutOnIt() {
        var engine = deployed(NETHER, HumanThreat.NONE);
        accept(engine, engine.proposeOnline(UUID.randomUUID(), second, "Second", true));
        accept(engine, engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, second, 1, 0, MonsterRole.ZOMBIE, quarry, 1), 0));
        assertEquals(2, RoundEngine.huntersOn(engine.committed(), quarry), "Three stars take two at once here");
        var engineOne = deployed(HumanThreat.NONE, HumanThreat.NONE);
        accept(engineOne, engineOne.proposeOnline(UUID.randomUUID(), second, "Second", true));
        var full = assertThrows(Refusal.Exception.class, () -> engineOne.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, second, 1, 0, MonsterRole.ZOMBIE, quarry, 1), 0));
        assertEquals(Refusal.HUNT_FULL, full.refusal());
    }

    @Test void aTotemRaisesTheCapAndSpendingItLowersItForNewHuntsOnly() {
        // docs/plan/命运图腾与下界要塞.md 2: no score but a totem is three stars, which two monsters may hunt at once.
        var engine = deployed(HumanThreat.NONE, HumanThreat.NONE, 1);
        accept(engine, engine.proposeOnline(UUID.randomUUID(), second, "Second", true));
        accept(engine, engine.proposeTotemSave(UUID.randomUUID(), round, quarry, 1, Optional.empty(), Optional.empty()));
        // Back to one star: the monster already out keeps hunting, a second one is refused.
        assertEquals(1, RoundEngine.huntersOn(engine.committed(), quarry));
        assertEquals(ParticipantRole.MONSTER_DEPLOYED, engine.committed().participants().get(monster).role());
        var full = assertThrows(Refusal.Exception.class, () -> engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, second, 1, 0, MonsterRole.ZOMBIE, quarry, 1), 0));
        assertEquals(Refusal.HUNT_FULL, full.refusal());

        var held = deployed(HumanThreat.NONE, HumanThreat.NONE, 1);
        accept(held, held.proposeOnline(UUID.randomUUID(), second, "Second", true));
        accept(held, held.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, second, 1, 0, MonsterRole.ZOMBIE, quarry, 1), 0));
        assertEquals(2, RoundEngine.huntersOn(held.committed(), quarry), "Held, the totem's three stars take two");
        accept(held, held.proposeTotemSave(UUID.randomUUID(), round, quarry, 1, Optional.empty(), Optional.empty()));
        assertEquals(2, RoundEngine.huntersOn(held.committed(), quarry), "Both monsters out keep hunting when it falls to one star");
    }

    @Test void aHumansHeadPaysNoCoinsOnlyItsTotem() {
        for (var threat : List.of(HumanThreat.NONE, NETHER)) {
            var engine = deployed(threat, HumanThreat.NONE);
            int coins = engine.committed().participants().get(monster).wallet().coins();
            var claw = new CombatOrigin(round, UUID.randomUUID(), new CombatActor(monster, ParticipantRole.MONSTER_DEPLOYED, 1, 3),
                    AttackKind.MELEE, Optional.empty(), List.of());
            accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                    List.of(new RoundDeath(quarry, 1, 0, Optional.empty(), Optional.of(claw), false)), null));
            var p = engine.committed().participants().get(monster);
            assertEquals(coins, p.wallet().coins(), "No head bounty, whatever the stars");
            assertEquals(1, p.revivalCharges(), "The kill still pays its totem");
        }
    }

    @Test void disconnectingStillBenchesTheMonster() {
        var engine = deployed(HumanThreat.NONE, HumanThreat.NONE);
        accept(engine, engine.proposeOnline(UUID.randomUUID(), monster, "Monster", false));
        assertEquals(45_000_000_000L, engine.committed().participants().get(monster).monsterCooldownNanos());
    }

    @Test void revivingForgetsTheLocks() {
        var p = camp().withHuntLock(killer, LOCK).addRevivalCharges(1);
        assertTrue(p.revive().huntLocks().isEmpty());
    }

    private RoundDeath death(Optional<CombatOrigin> credit) {
        return new RoundDeath(monster, 1, 3, Optional.empty(), credit, credit.isPresent());
    }

    private CombatOrigin sword(UUID human) {
        return new CombatOrigin(round, UUID.randomUUID(), new CombatActor(human, ParticipantRole.HUMAN_ACTIVE, 1, 0),
                AttackKind.MELEE, Optional.empty(), List.of());
    }

    private static Participant human(UUID id, HumanThreat threat) {
        return Participant.of(id, id.toString().substring(0, 8), d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            d.threat = threat;
        });
    }

    private Participant camp() {
        return Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.monsterDeploymentSequence = 2;
        });
    }

    /** A monster out on its third sortie, hunting {@link #quarry}; a second monster waits in the camp. */
    private RoundEngine deployed(HumanThreat quarryThreat, HumanThreat killerThreat) {
        return deployed(quarryThreat, killerThreat, 0);
    }

    /** As {@link #deployed(HumanThreat, HumanThreat)}, the quarry holding {@code quarryTotems} fate totems. */
    private RoundEngine deployed(HumanThreat quarryThreat, HumanThreat killerThreat, int quarryTotems) {
        var players = new LinkedHashMap<UUID, Participant>();
        var waiting = Participant.of(second, "Second", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1;
        });
        var hunted = quarryTotems == 0 ? human(quarry, quarryThreat) : human(quarry, quarryThreat).addRevivalCharges(quarryTotems);
        for (var p : List.of(hunted, human(killer, killerThreat), human(other, HumanThreat.NONE), camp(), waiting))
            players.put(p.id(), p);
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, RULES, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), () -> now[0]);
        for (var p : players.values()) accept(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        accept(engine, engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, monster, 1, 2, MonsterRole.ZOMBIE, quarry, 1), 2));
        accept(engine, engine.proposeMonsterLanded(UUID.randomUUID(), round, monster, 1, 3, 0));
        return engine;
    }

    private static void accept(RoundEngine engine, RoundTransition transition) { assertTrue(engine.accept(transition)); }
}
