package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatOrigin;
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
        return Participant.of(id, id.toString().substring(0, 8), d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = online; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1; d.threat = threat;
        });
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
        var revived = Participant.of(strong, "S", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 2;
            d.threat = old;
        });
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

    @Test void bountyConfigurationMustBeCompleteAndOrdered() {
        var values = new TreeMap<>(RULES.combatValues());
        values.put("bounty.star3Threat", 8.0);
        assertThrows(IllegalArgumentException.class, () -> new RulesConfig(RULES.minecraftVersion(), RULES.difficulty(), RULES.generationRule(), values,
                RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis()));
        var partial = new TreeMap<>(RULES.combatValues());
        partial.remove("bounty.star4Threat");
        assertThrows(IllegalArgumentException.class, () -> new RulesConfig(RULES.minecraftVersion(), RULES.difficulty(), RULES.generationRule(), partial,
                RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis()));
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
        TestHunts.deploy(engine, round, monster, 1, 2, strong, t -> accept(engine, t));
        var sword = new CombatOrigin(round, UUID.randomUUID(), new CombatActor(strong, ParticipantRole.HUMAN_ACTIVE, 1, 0),
                AttackKind.MELEE, Optional.empty(), List.of());
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(monster, 1, 3, Optional.of(lethal(monster, sword)), true)), null));
        assertEquals(1, engine.committed().participants().get(strong).threat().monsterKills());
        assertEquals(2, Bounty.threat(RULES, engine.committed().participants().get(strong)));
    }

    @Test void aKillerFromAnEarlierLifeScoresNothing() {
        var engine = engine(human(strong, true, HumanThreat.NONE), camp());
        TestHunts.deploy(engine, round, monster, 1, 2, strong, t -> accept(engine, t));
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
        TestHunts.deploy(engine, round, monster, 1, 2, strong, t -> accept(engine, t));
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
        // The human's only record ends with its threat: the human kill score, the locked stars, then the milestones.
        int milestones = 4 + threat.milestones().stream().mapToInt(id -> 4 + id.length()).sum();
        int pointsAt = bytes.length - RoundSnapshotCodecTest.roundTail(snapshot) - RoundSnapshotCodecTest.AFTER_THREAT
                - milestones - 4 - 4;
        assertEquals(4, java.nio.ByteBuffer.wrap(bytes).getInt(pointsAt));
        java.nio.ByteBuffer.wrap(bytes).putInt(pointsAt, -1);
        assertThrows(IllegalArgumentException.class, () -> RoundSnapshotCodec.decode(bytes));
    }

    @Test void snapshotsRoundTripABountyLock() {
        var locked = new HumanThreat(1, 0, 0, Set.of(), 4);
        var snapshot = new RoundSnapshot(round, 1, 2, 3, RULES, RoundPhase.RUNNING, PauseReason.NONE, 0, 0,
                Map.of(strong, human(strong, true, locked)), false, false, null);
        byte[] bytes = RoundSnapshotCodec.encode(snapshot);
        assertEquals(snapshot, RoundSnapshotCodec.decode(bytes));
        // The human's only record ends with its threat: the locked stars, then an empty milestone count.
        int starsAt = bytes.length - RoundSnapshotCodecTest.roundTail(snapshot) - RoundSnapshotCodecTest.AFTER_THREAT - 4 - 4;
        assertEquals(4, java.nio.ByteBuffer.wrap(bytes).getInt(starsAt));
        for (int stars : new int[] {-1, 6}) {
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

    // docs/plan/命运图腾与下界要塞.md 2: fate totems held add to the threat, read from the totem balance.

    /** A human of {@code points} earned threat (scored as human kills, any amount) holding {@code charges} totems. */
    private static Participant holder(UUID id, boolean online, int points, int charges) {
        return Participant.of(id, id.toString().substring(0, 8), d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = online; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1; d.threat = new HumanThreat(1, 0, points, Set.of()); d.revivalCharges = charges;
        });
    }

    @Test void theTotemBonusFollowsTheCountHeld() {
        assertEquals(List.of(0, 17, 20, 23, 23), java.util.stream.IntStream.rangeClosed(0, 4)
                .mapToObj(charges -> Bounty.totemThreat(RULES, charges)).toList());
        assertThrows(IllegalArgumentException.class, () -> Bounty.totemThreat(RULES, -1));
        for (int charges = 0; charges <= 4; charges++) {
            var player = holder(strong, true, 5, charges);
            assertEquals(5 + Bounty.totemThreat(RULES, charges), Bounty.threat(RULES, player), charges + " totems");
            assertEquals(5, Bounty.earnedThreat(RULES, player), "The bonus is never scored into the life");
        }
        var custom = RULES.with(Map.of(Bounty.TOTEM_THREAT1, 0.0, Bounty.TOTEM_THREAT2, 4.0, Bounty.TOTEM_THREAT3, 9.0));
        assertEquals(List.of(0, 0, 4, 9, 9), java.util.stream.IntStream.rangeClosed(0, 4)
                .mapToObj(charges -> Bounty.totemThreat(custom, charges)).toList());
    }

    @Test void theFirstTotemMovesEveryBandAsThePlanTabulates() {
        // Earned threat -> stars without a totem, then with one: the table of docs/plan/命运图腾与下界要塞.md 2.
        int[][] rows = {{0, 1, 3}, {7, 1, 3}, {8, 2, 3}, {12, 2, 3}, {13, 2, 4}, {16, 2, 4}, {17, 3, 4}, {25, 3, 4},
                {26, 3, 5}, {29, 3, 5}, {30, 4, 5}, {42, 4, 5}, {43, 5, 5}, {100, 5, 5}};
        for (int[] row : rows) {
            assertEquals(row[1], Bounty.stars(RULES, holder(strong, true, row[0], 0)), row[0] + " without a totem");
            var holding = holder(strong, true, row[0], 1);
            assertEquals(row[0] + 17, Bounty.threat(RULES, holding), row[0] + " with one");
            assertEquals(row[2], Bounty.stars(RULES, holding), row[0] + " with one");
            assertEquals(row[2], Bounty.standing(RULES, players(holding), strong).stars(), row[0] + " on the board");
        }
    }

    @Test void spendingATotemDropsTheBonusAndGainingOneRaisesItAgainKeepingTheLifesScore() {
        // 20 earned: three stars; the totems lift it to 37, 40, then 43 (five stars).
        var player = holder(strong, true, 20, 0);
        assertEquals(3, Bounty.stars(RULES, player));
        player = player.addRevivalCharges(1);
        assertEquals(37, Bounty.threat(RULES, player)); assertEquals(4, Bounty.stars(RULES, player));
        player = player.addRevivalCharges(1);
        assertEquals(40, Bounty.threat(RULES, player)); assertEquals(4, Bounty.stars(RULES, player));
        player = player.addRevivalCharges(1);
        assertEquals(43, Bounty.threat(RULES, player)); assertEquals(5, Bounty.stars(RULES, player));
        player = player.spendRevivalCharge();
        assertEquals(40, Bounty.threat(RULES, player), "One spent: back to 40"); assertEquals(4, Bounty.stars(RULES, player));
        player = player.removeRevivalCharges(2);
        assertEquals(20, Bounty.threat(RULES, player), "The last one gone keeps what the life earned");
        assertEquals(3, Bounty.stars(RULES, player));
        player = player.withThreat(player.threat().killedMonster(1)).addRevivalCharges(1);
        assertEquals(22 + 17, Bounty.threat(RULES, player), "Scoring goes on beside the bonus");
    }

    @Test void starsHoldingAnotherCountTellTheTotemsFromTheScore() {
        var player = holder(strong, true, 9, 1);
        assertEquals(3, Bounty.stars(RULES, player));
        assertEquals(2, Bounty.starsHolding(RULES, player, 0), "Without the totem its score alone is two stars");
        assertEquals(4, Bounty.starsHolding(RULES, player, 3));
        var locked = player.withThreat(player.threat().lockedAt(1, 5));
        assertEquals(5, Bounty.starsHolding(RULES, locked, 0), "A lock holds whatever the count");
    }

    @Test void onlyAnActiveHumanCarriesTheBonus() {
        var camp = Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.lifeSequence = 1; d.revivalCharges = 3;
        });
        assertEquals(0, Bounty.threat(RULES, camp));
        assertEquals(1, Bounty.stars(RULES, camp));
        assertFalse(Bounty.standings(RULES, players(camp)).containsKey(monster));
    }

    @Test void anAltarRevivalCountsTheTotemsLeftFromTheLanding() {
        var engine = engine(holder(strong, true, 30, 2), human(weak, true, HumanThreat.NONE));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(strong, 1, 0, Optional.empty(), true)), null));
        var dead = engine.committed().participants().get(strong);
        assertEquals(ParticipantRole.MONSTER_LOBBY, dead.role());
        assertEquals(2, dead.revivalCharges());
        assertEquals(1, Bounty.stars(RULES, dead), "A monster has no bonus");
        accept(engine, engine.proposeRevival(UUID.randomUUID(), round, strong, 1, dead.monsterDeploymentSequence()));
        accept(engine, TestJoins.landed(engine, strong, dead.name()));
        var revived = engine.committed().participants().get(strong);
        assertEquals(2, revived.lifeSequence());
        assertEquals(1, revived.revivalCharges(), "The altar spent one");
        assertEquals(0, Bounty.earnedThreat(RULES, revived), "The new life earned nothing yet");
        assertEquals(17, Bounty.threat(RULES, revived));
        assertEquals(new Bounty.Standing(17, 3, true), Bounty.standing(RULES, engine.committed().participants(), strong),
                "Three stars, and the top bounty, the moment it lands");
    }

    @Test void aLockStillOutranksTheBonus() {
        var locked = holder(strong, true, 20, 3).withThreat(new HumanThreat(1, 0, 20, Set.of()).lockedAt(1, 2));
        assertEquals(43, Bounty.threat(RULES, locked), "The bonus still counts in the threat underneath");
        assertEquals(2, Bounty.stars(RULES, locked));
        var raised = holder(strong, true, 0, 0).withThreat(HumanThreat.NONE.lockedAt(1, 5));
        var standings = Bounty.standings(RULES, players(raised, holder(weak, true, 43, 3)));
        assertEquals(new Bounty.Standing(0, 5, false), standings.get(strong), "Same stars: the higher threat ranks first");
        assertEquals(new Bounty.Standing(66, 5, true), standings.get(weak));
    }

    @Test void theBonusRanksTheTopBountyAmongEqualStars() {
        // 43 earned against 30 earned plus a totem's 17: both five stars, the bonus ranks first.
        var standings = Bounty.standings(RULES, players(holder(strong, true, 43, 0), holder(weak, true, 30, 1)));
        assertEquals(new Bounty.Standing(43, 5, false), standings.get(strong));
        assertEquals(new Bounty.Standing(47, 5, true), standings.get(weak), "Even past five stars the bonus ranks");
        // 26 plus a totem ties 43 earned: both are the top bounty.
        standings = Bounty.standings(RULES, players(holder(strong, true, 43, 0), holder(weak, true, 26, 1)));
        assertTrue(standings.get(strong).leader());
        assertTrue(standings.get(weak).leader());
        // A totem alone makes three stars, the top bounty's least; holding one does not promise the top.
        standings = Bounty.standings(RULES, players(holder(strong, true, 0, 1), holder(weak, true, 7, 0)));
        assertEquals(new Bounty.Standing(17, 3, true), standings.get(strong));
        standings = Bounty.standings(RULES, players(holder(strong, true, 0, 1), holder(weak, true, 30, 0)));
        assertFalse(standings.get(strong).leader());
        assertTrue(standings.get(weak).leader());
    }

    @Test void killingATotemHolderScoresTheStarsItHeldBeforeDying() {
        var engine = engine(holder(strong, true, 0, 1), human(weak, true, HumanThreat.NONE));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(strong, 1, 0, Optional.of(lethal(strong, attack(weak, 1, AttackKind.MELEE))), true)), null));
        assertEquals(3, engine.committed().participants().get(weak).threat().humanKillPoints(),
                "One star by its own score, three by its totem");
    }

    @Test void aTotemSaveInHandOwesNoDeathPaymentAndDropsTheBonus() {
        var engine = engine(holder(strong, true, 0, 1), human(weak, true, HumanThreat.NONE));
        accept(engine, engine.proposeTotemSave(UUID.randomUUID(), round, strong, 1, Optional.empty(), Optional.empty()));
        var saved = engine.committed().participants().get(strong);
        assertEquals(ParticipantRole.HUMAN_ACTIVE, saved.role());
        assertEquals(MonsterWallet.Dues.NONE, saved.wallet().dues(), "Not a death: nothing owed at the trader");
        assertEquals(1, Bounty.stars(RULES, saved));
    }

    @Test void theTotemBonusesMustBeWholeNonNegativeAndNeverFall() {
        assertEquals(17, RULES.intValue(Bounty.TOTEM_THREAT1));
        assertEquals(20, RULES.intValue(Bounty.TOTEM_THREAT2));
        assertEquals(23, RULES.intValue(Bounty.TOTEM_THREAT3));
        assertEquals(0, RULES.with(Map.of(Bounty.TOTEM_THREAT1, 0.0, Bounty.TOTEM_THREAT2, 0.0, Bounty.TOTEM_THREAT3, 0.0))
                .intValue(Bounty.TOTEM_THREAT3), "No bonus at all is allowed");
        assertEquals(20, RULES.with(Bounty.TOTEM_THREAT1, 20.0).intValue(Bounty.TOTEM_THREAT1), "Equal steps are allowed");
        assertThrows(IllegalArgumentException.class, () -> RULES.with(Bounty.TOTEM_THREAT1, -1.0));
        assertThrows(IllegalArgumentException.class, () -> RULES.with(Bounty.TOTEM_THREAT2, 16.0), "Falling from one to two");
        assertThrows(IllegalArgumentException.class, () -> RULES.with(Bounty.TOTEM_THREAT3, 19.0), "Falling from two to three");
        assertThrows(IllegalArgumentException.class, () -> RULES.with(Bounty.TOTEM_THREAT2, 18.5));
        var partial = new TreeMap<>(RULES.combatValues());
        partial.remove(Bounty.TOTEM_THREAT2);
        assertThrows(IllegalArgumentException.class, () -> new RulesConfig(RULES.minecraftVersion(), RULES.difficulty(), RULES.generationRule(), partial,
                RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis()));
    }

    @Test void aSavedRoundReadsTheBonusFromTheBuildThatRestoresIt() {
        // Rules travel as their difficulty alone, so a round saved before the bonus existed restores with its defaults.
        var snapshot = new RoundSnapshot(round, 1, 2, 3, RULES, RoundPhase.RUNNING, PauseReason.NONE, 0, 0,
                Map.of(strong, holder(strong, true, 0, 1)), false, false, null);
        var restored = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(snapshot));
        assertEquals(17, restored.rules().intValue(Bounty.TOTEM_THREAT1));
        assertEquals(3, Bounty.stars(restored.rules(), restored.participants().get(strong)));
    }

    private Participant camp() {
        return Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.monsterDeploymentSequence = 2;
        });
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
