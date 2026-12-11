package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.config.GameMode;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.hunt.PersonalHuntRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BountyTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private final UUID round = UUID.randomUUID();
    private final UUID strong = UUID.randomUUID();
    private final UUID weak = UUID.randomUUID();
    private final UUID monster = UUID.randomUUID();

    private static HumanThreat milestones(int life, String... ids) {
        return new HumanThreat(life, 0, 0, Set.of(ids));
    }

    private static Participant human(UUID id, boolean online, HumanThreat threat) {
        return new Participant(id, id.toString().substring(0, 8), ParticipantRole.HUMAN_ACTIVE, online, false, 0, 0, 1, 0,
                MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false, threat);
    }

    private static Map<UUID, Participant> players(Participant... participants) {
        var players = new LinkedHashMap<UUID, Participant>();
        for (var p : participants) players.put(p.id(), p);
        return players;
    }

    @Test void milestonesAreWeightedAndOnlyScoredOncePerLife() {
        var threat = HumanThreat.NONE.reached(1, "minecraft:story/mine_stone").reached(1, "minecraft:story/mine_diamond")
                .reached(1, "minecraft:story/mine_diamond").reached(1, "minecraft:husbandry/root");
        assertEquals(Set.of("minecraft:story/mine_stone", "minecraft:story/mine_diamond"), threat.milestones());
        assertEquals(5, Bounty.threat(RULES, human(strong, true, threat)));
        assertEquals(5 + 2, Bounty.threat(RULES, human(strong, true, threat.killedMonster(1))), "A kill scores 2, well below milestones");
        assertEquals(5 + 3 + 1, Bounty.threat(RULES, human(strong, true, threat.killedHuman(1, 3).killedHuman(1, 1))),
                "A human's kill scores the victim's stars");
        assertThrows(IllegalArgumentException.class, () -> threat.killedHuman(1, 0));
    }

    @Test void anotherLifesRecordReadsAsEmpty() {
        var old = milestones(1, "minecraft:story/enter_the_end");
        var revived = new Participant(strong, "S", ParticipantRole.HUMAN_ACTIVE, true, false, 0, 0, 2, 0,
                MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false, old);
        assertEquals(0, Bounty.threat(RULES, revived));
        assertEquals(Set.of("minecraft:story/mine_stone"), old.reached(2, "minecraft:story/mine_stone").milestones());
    }

    @Test void starsFollowFixedThresholdsWhateverTheOthersReached() {
        assertEquals(List.of(1, 2, 2, 3, 3, 4, 4, 5), List.of(Bounty.stars(RULES, 7), Bounty.stars(RULES, 8),
                Bounty.stars(RULES, 16), Bounty.stars(RULES, 17), Bounty.stars(RULES, 29), Bounty.stars(RULES, 30),
                Bounty.stars(RULES, 42), Bounty.stars(RULES, 43)));
        // 12 points: the iron age, alone at the top, is still only two stars.
        var iron = milestones(1, "minecraft:story/mine_stone", "minecraft:story/upgrade_tools", "minecraft:story/smelt_iron",
                "minecraft:story/obtain_armor", "minecraft:story/iron_tools", "minecraft:story/lava_bucket", "minecraft:story/form_obsidian");
        var standings = Bounty.standings(RULES, players(human(strong, true, iron), human(weak, true, HumanThreat.NONE)));
        assertEquals(new Bounty.Standing(12, 2, false), standings.get(strong), "Below three stars nobody is the top bounty");
        assertEquals(1, standings.get(weak).stars());
    }

    @Test void theTopBountyIsTheHighestOnlineThreatOfAtLeastThreeStars() {
        // 19: diamonds, the nether, iron, armour, lava and obsidian; 21 with a kill on top.
        var nether = milestones(1, "minecraft:story/mine_diamond", "minecraft:story/enter_the_nether",
                "minecraft:story/smelt_iron", "minecraft:story/obtain_armor", "minecraft:story/iron_tools",
                "minecraft:story/lava_bucket", "minecraft:story/form_obsidian");
        var standings = Bounty.standings(RULES, players(human(strong, true, nether.killedMonster(1)), human(weak, true, nether)));
        assertEquals(new Bounty.Standing(21, 3, true), standings.get(strong));
        assertEquals(new Bounty.Standing(19, 3, false), standings.get(weak));
    }

    @Test void offlineHumansKeepTheirThreatButDoNotSetTheTop() {
        var end = milestones(1, "minecraft:story/enter_the_end", "minecraft:story/follow_ender_eye");
        var nether = milestones(1, "minecraft:story/enter_the_nether", "minecraft:story/mine_diamond",
                "minecraft:story/smelt_iron", "minecraft:story/obtain_armor", "minecraft:story/iron_tools",
                "minecraft:story/lava_bucket", "minecraft:story/form_obsidian");
        var standings = Bounty.standings(RULES, players(human(strong, false, end), human(weak, true, nether)));
        assertEquals(new Bounty.Standing(19, 3, true), standings.get(weak), "The online leader is not pushed down");
        assertEquals(new Bounty.Standing(18, 3, false), standings.get(strong), "An absent human cannot be the top bounty");
    }

    @Test void tiedLeadersShareTheTopBounty() {
        var threat = milestones(1, "minecraft:story/enter_the_end", "minecraft:story/follow_ender_eye");
        var standings = Bounty.standings(RULES, players(human(strong, true, threat), human(weak, true, threat)));
        assertTrue(standings.get(strong).leader());
        assertTrue(standings.get(weak).leader());
    }

    @Test void starMultipliersAndText() {
        assertEquals(List.of(1000, 1250, 1500, 2000, 2500),
                List.of(Bounty.permille(RULES, 1), Bounty.permille(RULES, 2), Bounty.permille(RULES, 3),
                        Bounty.permille(RULES, 4), Bounty.permille(RULES, 5)));
        assertEquals("★★★☆☆", Bounty.starText(3));
        assertThrows(IllegalArgumentException.class, () -> Bounty.starText(0));
    }

    @Test void roundsWithoutBountyKeysKeepThePlainRate() {
        var values = new TreeMap<>(RULES.combatValues());
        values.keySet().removeIf(key -> key.startsWith("bounty."));
        var legacy = new RulesConfig(RULES.schemaVersion(), RULES.mode(), RULES.minecraftVersion(), RULES.difficulty(),
                RULES.generationRule(), values, RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis());
        assertFalse(Bounty.enabled(legacy));
        assertEquals(1000, Bounty.permille(legacy, 5));
        assertTrue(Bounty.standings(legacy, players(human(strong, true, milestones(1, "minecraft:story/enter_the_end")))).isEmpty());
        assertFalse(Bounty.enabled(RULES.withMode(GameMode.NORMAL)), "Normal mode has no monster economy");
    }

    @Test void bountyConfigurationMustBeCompleteAndOrdered() {
        var values = new TreeMap<>(RULES.combatValues());
        values.put("bounty.star3Threat", 8.0);
        assertThrows(IllegalArgumentException.class, () -> new RulesConfig(RULES.schemaVersion(), RULES.mode(),
                RULES.minecraftVersion(), RULES.difficulty(), RULES.generationRule(), values,
                RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis()));
        var partial = new TreeMap<>(RULES.combatValues());
        partial.remove("bounty.star4Threat");
        assertThrows(IllegalArgumentException.class, () -> new RulesConfig(RULES.schemaVersion(), RULES.mode(),
                RULES.minecraftVersion(), RULES.difficulty(), RULES.generationRule(), partial,
                RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis()));
    }

    @Test void roundsSavedWithRelativeBountiesStillDecodeAndReadTheDefaultThresholds() {
        var values = new TreeMap<>(RULES.combatValues());
        values.keySet().removeIf(key -> key.endsWith("Threat"));
        values.put("bounty.floor", 10.0); values.put("bounty.huntedPoints", 1.0); values.put("bounty.killPoints", 3.0);
        values.put("bounty.star2Ratio", 0.2); values.put("bounty.star3Ratio", 0.45); values.put("bounty.star4Ratio", 0.7);
        values.put(RulesConfig.DEFAULTS_REVISION_KEY, 3.0);
        var saved = new RulesConfig(RULES.schemaVersion(), RULES.mode(), RULES.minecraftVersion(), RULES.difficulty(),
                RULES.generationRule(), values, RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis());
        assertTrue(Bounty.enabled(saved));
        assertEquals(5, Bounty.stars(saved, 43));
        var migrated = saved.withEconomyDefaults();
        assertTrue(migrated.combatValues().keySet().stream().noneMatch(key -> key.endsWith("Ratio") || key.equals("bounty.floor")
                || key.equals("bounty.huntedPoints")));
        assertEquals(2.0, migrated.combatValues().get("bounty.killPoints"), "The old default of 3 moves to 2");
        assertEquals(43.0, migrated.combatValues().get("bounty.star5Threat"));
    }

    @Test void pendingRulesDropRetiredCoinBountyKeys() {
        var values = new TreeMap<>(RULES.combatValues());
        values.keySet().removeIf(key -> key.startsWith("bounty."));
        values.put("coin.bounty.netherBonus", 0.5);
        values.put("coin.survival.tier1Minutes", 10.0);
        var stored = new RulesConfig(RULES.schemaVersion(), RULES.mode(), RULES.minecraftVersion(), RULES.difficulty(),
                RULES.generationRule(), values, RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis());
        var upgraded = stored.withEconomyDefaults();
        assertTrue(upgraded.combatValues().keySet().stream().noneMatch(key -> key.startsWith("coin.bounty.") || key.startsWith("coin.survival.")));
        assertTrue(Bounty.enabled(upgraded));
    }

    @Test void huntingFromTheCampScoresNothing() {
        var engine = engine(human(strong, true, HumanThreat.NONE), camp());
        var request = new PersonalHuntRequest(round, monster, 1, 2, MonsterRole.ZOMBIE, strong, 1);
        accept(engine, engine.proposePersonalHunt(UUID.randomUUID(), request, 2));
        assertEquals(HumanThreat.NONE, engine.committed().participants().get(strong).threat());
        var hunter = engine.committed().participants().get(monster);
        assertEquals(ParticipantRole.MONSTER_DEPLOYED, hunter.role());
        assertEquals(Optional.of(strong), hunter.quarry(), "The outing remembers whom it was sent onto");
    }

    @Test void killingADeployedMonsterPlayerScoresTheHumanKiller() {
        var engine = engine(human(strong, true, HumanThreat.NONE), camp());
        accept(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 2));
        var sword = new CombatOrigin(round, UUID.randomUUID(), new CombatActor(strong, ParticipantRole.HUMAN_ACTIVE, 1, 0),
                AttackKind.MELEE, Optional.empty(), List.of());
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(monster, 1, 3, Optional.of(lethal(monster, sword)), true)), null));
        assertEquals(1, engine.committed().participants().get(strong).threat().monsterKills());
        assertEquals(2, Bounty.threat(RULES, engine.committed().participants().get(strong)));
    }

    @Test void aKillerFromAnEarlierLifeScoresNothing() {
        var engine = engine(human(strong, true, HumanThreat.NONE), camp());
        accept(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 2));
        var stale = new CombatOrigin(round, UUID.randomUUID(), new CombatActor(strong, ParticipantRole.HUMAN_ACTIVE, 2, 0),
                AttackKind.MELEE, Optional.empty(), List.of());
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(monster, 1, 3, Optional.of(lethal(monster, stale)), true)), null));
        assertEquals(0, engine.committed().participants().get(strong).threat().monsterKills());
    }

    @Test void killingAnotherHumanScoresTheVictimsStars() {
        // 4 + 5 + 6 + 6 = 21: three stars.
        var nether = milestones(1, "minecraft:story/mine_diamond", "minecraft:story/enter_the_nether",
                "minecraft:story/shiny_gear", "minecraft:nether/obtain_blaze_rod");
        var engine = engine(human(strong, true, nether), human(weak, true, HumanThreat.NONE));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(strong, 1, 0, Optional.of(lethal(strong, attack(weak, 1, AttackKind.MELEE))), true)), null));
        var killer = engine.committed().participants().get(weak);
        assertEquals(3, killer.threat().humanKillPoints());
        assertEquals(0, killer.threat().monsterKills(), "A human is not a monster kill");
        assertEquals(3, Bounty.threat(RULES, killer));
    }

    @Test void aWeakVictimStillScoresOneStar() {
        var engine = engine(human(strong, true, HumanThreat.NONE), human(weak, true, HumanThreat.NONE));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(weak, 1, 0, Optional.of(lethal(weak, attack(strong, 1, AttackKind.ARROW))), true)), null));
        assertEquals(1, Bounty.threat(RULES, engine.committed().participants().get(strong)));
    }

    @Test void humanKillsThatDropNoTotemOrLeaveNoLivingKillerScoreNothing() {
        var third = UUID.randomUUID();
        var engine = engine(human(strong, true, HumanThreat.NONE), human(weak, true, HumanThreat.NONE), human(third, true, HumanThreat.NONE));
        // A credit naming another life of the killer than the one it is living.
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(weak, 1, 0, Optional.of(lethal(weak, attack(strong, 2, AttackKind.ARROW))), true)), null));
        assertEquals(HumanThreat.NONE, engine.committed().participants().get(strong).threat());
        // Felled together by the killer's own TNT: its life ended in the same batch, and its own death is no kill.
        var blast = attack(strong, 1, AttackKind.TNT);
        var batch = UUID.randomUUID();
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(
                new RoundDeath(third, 1, 0, Optional.of(lethal(third, blast, batch)), true),
                new RoundDeath(strong, 1, 0, Optional.of(lethal(strong, blast, batch)), true)), null));
        assertTrue(engine.committed().participants().values().stream().allMatch(p -> p.threat().humanKillPoints() == 0));
    }

    @Test void milestonesFollowTheLifeTheyWereReachedIn() {
        var engine = engine(human(strong, true, HumanThreat.NONE));
        accept(engine, engine.proposeThreatMilestone(UUID.randomUUID(), round, strong, 1, "minecraft:story/mine_diamond"));
        accept(engine, engine.proposeThreatMilestone(UUID.randomUUID(), round, strong, 0, "minecraft:story/enter_the_end"));
        accept(engine, engine.proposeThreatMilestone(UUID.randomUUID(), round, strong, 1, "minecraft:adventure/root"));
        assertEquals(4, Bounty.threat(RULES, engine.committed().participants().get(strong)));
    }

    @Test void damageKeepsTheWeightItLandedWith() {
        var engine = engine(human(strong, true, HumanThreat.NONE), camp());
        accept(engine, engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 2));
        accept(engine, engine.proposeMonsterDamageCoins(UUID.randomUUID(), round,
                List.of(new RoundEngine.DamageCoins(monster, 1, 3, strong, 2500, 4_000))));
        assertEquals(10, engine.committed().participants().get(monster).wallet().coins(), "Four hearts at ×2.5");
        accept(engine, engine.proposeMonsterDamageCoins(UUID.randomUUID(), round,
                List.of(new RoundEngine.DamageCoins(monster, 1, 3, strong, 90_000, 1_000))));
        assertEquals(12, engine.committed().participants().get(monster).wallet().coins(), "A forged weight is capped at five stars");
    }

    @Test void snapshotsRoundTripTheThreat() {
        var threat = new HumanThreat(1, 2, 4, Set.of("minecraft:story/mine_diamond", "minecraft:story/enter_the_nether"));
        var snapshot = new RoundSnapshot(round, 1, 2, 3, RULES, RoundPhase.RUNNING, PauseReason.NONE, 0, 0,
                Map.of(strong, human(strong, true, threat)), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        // The v25 score sits just before the empty v26, v28 and v29 counts, the empty v31 End portals and the heads' two; a life listed there scored something.
        int pointsAt = bytes.length - 4 - 4 - 4 - 4 - RoundSnapshotCodecMigrationTest.STRONGHOLDS - RoundSnapshotCodecMigrationTest.BANKED_SPENDING
                - RoundSnapshotCodecMigrationTest.END_PORTALS;
        assertEquals(4, java.nio.ByteBuffer.wrap(bytes).getInt(pointsAt));
        java.nio.ByteBuffer.wrap(bytes).putInt(pointsAt, 0);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
    }

    @Test void snapshotsRoundTripABountyLock() {
        var locked = new HumanThreat(1, 0, 0, Set.of(), 4);
        var snapshot = new RoundSnapshot(round, 1, 2, 3, RULES, RoundPhase.RUNNING, PauseReason.NONE, 0, 0,
                Map.of(strong, human(strong, true, locked)), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        // The v26 lock sits just before the empty v28 and v29 counts, the empty v31 End portals and the heads' two: a count, an id, then the stars.
        int starsAt = bytes.length - 4 - 4 - 4 - RoundSnapshotCodecMigrationTest.STRONGHOLDS - RoundSnapshotCodecMigrationTest.BANKED_SPENDING
                - RoundSnapshotCodecMigrationTest.END_PORTALS;
        assertEquals(4, java.nio.ByteBuffer.wrap(bytes).getInt(starsAt));
        for (int stars : new int[] {0, 6}) {
            byte[] corrupt = bytes.clone();
            java.nio.ByteBuffer.wrap(corrupt).putInt(starsAt, stars);
            assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(corrupt), String.valueOf(stars));
        }
    }

    @Test void aLockedBountyShowsItsStarsAndRanksByThem() {
        // 19: three stars by threat alone.
        var nether = milestones(1, "minecraft:story/mine_diamond", "minecraft:story/enter_the_nether",
                "minecraft:story/smelt_iron", "minecraft:story/obtain_armor", "minecraft:story/iron_tools",
                "minecraft:story/lava_bucket", "minecraft:story/form_obsidian");
        var raised = human(strong, true, HumanThreat.NONE.lockedAt(1, 5));
        var standings = Bounty.standings(RULES, players(raised, human(weak, true, nether)));
        assertEquals(new Bounty.Standing(0, 5, true), standings.get(strong), "A lock ranks by the stars it shows");
        assertEquals(new Bounty.Standing(19, 3, false), standings.get(weak));
        assertEquals(5, Bounty.stars(RULES, raised));

        var lowered = human(weak, true, nether.lockedAt(1, 2));
        standings = Bounty.standings(RULES, players(lowered, human(strong, true, HumanThreat.NONE)));
        assertEquals(new Bounty.Standing(19, 2, false), standings.get(weak), "Locked below three stars, nobody is the top");
    }

    @Test void aLockHoldsWhileTheLifeScoresAndEndsWithIt() {
        var locked = HumanThreat.NONE.lockedAt(1, 2).reached(1, "minecraft:story/enter_the_end").killedMonster(1).killedHuman(1, 3);
        assertEquals(2, locked.lockedStars(), "Scoring keeps the lock");
        assertEquals(10 + 2 + 3, Bounty.threat(RULES, human(strong, true, locked)), "The life keeps scoring underneath");
        assertEquals(2, Bounty.stars(RULES, human(strong, true, locked)));
        assertFalse(locked.forLife(2).locked(), "A new life starts unlocked");
        assertFalse(locked.lockedAt(1, HumanThreat.UNLOCKED).locked());
        assertEquals(15, Bounty.threat(RULES, human(strong, true, locked.lockedAt(1, HumanThreat.UNLOCKED))));
        assertThrows(IllegalArgumentException.class, () -> HumanThreat.NONE.lockedAt(1, 6));
    }

    @Test void killingALockedHumanScoresItsLockedStars() {
        var engine = engine(human(strong, true, HumanThreat.NONE.lockedAt(1, 5)), human(weak, true, HumanThreat.NONE));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(strong, 1, 0, Optional.of(lethal(strong, attack(weak, 1, AttackKind.MELEE))), true)), null));
        assertEquals(5, engine.committed().participants().get(weak).threat().humanKillPoints());
    }

    private Participant camp() {
        return new Participant(monster, "Monster", ParticipantRole.MONSTER_LOBBY, true, false, 70, 20, 1, 0,
                MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD, 0, 2, Map.of());
    }

    private RoundEngine engine(Participant... participants) {
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, RULES, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players(participants), true, false, null), () -> 0);
        for (var p : participants) accept(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        return engine;
    }

    private CombatOrigin attack(UUID human, int life, AttackKind kind) {
        boolean projectile = kind == AttackKind.ARROW || kind == AttackKind.TNT || kind == AttackKind.END_CRYSTAL;
        return new CombatOrigin(round, UUID.randomUUID(), new CombatActor(human, ParticipantRole.HUMAN_ACTIVE, life, 0),
                kind, projectile ? Optional.of(UUID.randomUUID()) : Optional.empty(), List.of());
    }

    private CombatEvent lethal(UUID victim, CombatOrigin origin) { return lethal(victim, origin, UUID.randomUUID()); }

    private CombatEvent lethal(UUID victim, CombatOrigin origin, UUID batch) {
        var source = Optional.of(origin);
        return new CombatEvent(round, UUID.randomUUID(), batch, 1, victim, source,
                CombatEvent.classify(round, source), "test:lethal", Optional.empty(), Optional.empty(), 20, true, 0);
    }

    private static void accept(RoundEngine engine, RoundTransition transition) { assertTrue(engine.accept(transition)); }
}
