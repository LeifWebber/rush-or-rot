package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.hunt.PersonalHuntRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** docs/plan/悬赏分档与追猎强度.md §3–§5: what a human's stars press it with, and the stars a sortie reads. */
class HuntPressureTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    /** 19 points: three stars. */
    private static final HumanThreat NETHER = new HumanThreat(1, 0, 0, Set.of("minecraft:story/mine_diamond",
            "minecraft:story/enter_the_nether", "minecraft:story/smelt_iron", "minecraft:story/obtain_armor",
            "minecraft:story/iron_tools", "minecraft:story/lava_bucket", "minecraft:story/form_obsidian"));
    private final UUID round = UUID.randomUUID();
    private final UUID strong = UUID.randomUUID();
    private final UUID weak = UUID.randomUUID();
    private final UUID monster = UUID.randomUUID();

    @Test void tablesFollowThePlan() {
        assertEquals(List.of(1, 2, 3, 4, 5), stars(HuntPressure::concurrentHunters));
        assertEquals(List.of(120_000L, 90_000L, 60_000L, 45_000L, 30_000L),
                List.of(1, 2, 3, 4, 5).stream().map(HuntPressure::lockMillis).toList());
        assertEquals(List.of(0, 1, 2, 3, 3), stars(HuntPressure::starterAdultEggs));
        assertEquals(List.of(3, 4, 5, 6, 7), stars(HuntPressure::reserveArrows));
        assertEquals(List.of(4_000L, 4_000L, 3_000L, 3_000L, 2_000L),
                List.of(1, 2, 3, 4, 5).stream().map(HuntPressure::reserveIntervalMillis).toList());
        assertEquals(HuntPressure.armor(1), HuntPressure.armor(2), "One and two stars wear vanilla's own roll");
        assertTrue(HuntPressure.armor(2).materialWeights().isEmpty());
        assertEquals(1F, HuntPressure.armor(5).wearChance());
        assertEquals(0F, HuntPressure.armor(5).stopChance(), "Five stars always wear a whole set");
        assertEquals(1, HuntPressure.tier(0));
        assertEquals(5, HuntPressure.tier(9));
    }

    @Test void fiveStarsWearAtLeastAFullIronSetNineTimesInTen() {
        var weights = HuntPressure.armor(5).materialWeights().orElseThrow();
        int total = weights.stream().mapToInt(Integer::intValue).sum();
        assertEquals(0.9, (double) (weights.get(4) + weights.get(5)) / total, 1e-9, "Iron or diamond");
    }

    @Test void aSortieRemembersOnlyItsQuarryAndAPauseForgetsIt() {
        var engine = engine();
        hunt(engine, strong, 2);
        assertEquals(Sortie.onto(strong), engine.committed().participants().get(monster).sortie());
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3, "body"));
        var camp = engine.committed().participants().get(monster);
        assertEquals("body", camp.wallet().parked());
        assertEquals(Sortie.NONE, camp.sortie(), "A paused body keeps nothing of its hunt in the camp");
        hunt(engine, weak, 3);
        assertEquals(Sortie.onto(weak), engine.committed().participants().get(monster).sortie());
    }

    @Test void aSortieReadsItsQuarrysCurrentStarsBothWays() {
        var engine = engine();
        assertEquals(1, HuntPressure.quarryStars(engine.committed(), monster), "Not out: one star");
        hunt(engine, strong, 2);
        assertEquals(3, HuntPressure.quarryStars(engine.committed(), monster));
        lock(engine, strong, 5);
        assertEquals(5, HuntPressure.quarryStars(engine.committed(), monster), "An administrator's lock counts");
        lock(engine, strong, 1);
        assertEquals(1, HuntPressure.quarryStars(engine.committed(), monster), "Down as well as up");
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3, "body"));
        hunt(engine, weak, 3);
        assertEquals(1, HuntPressure.quarryStars(engine.committed(), monster));
        // A paused sortie resumed onto a stronger human reads its stars at once: nothing holds it down any more.
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 4, "body"));
        lock(engine, strong, HumanThreat.UNLOCKED);
        hunt(engine, strong, 4);
        assertEquals(3, HuntPressure.quarryStars(engine.committed(), monster));
    }

    @Test void aSortieKeepsItsQuarrysStarsFromItsFallUntilItEnds() {
        var engine = engine();
        hunt(engine, strong, 2);
        lock(engine, strong, 5);
        accept(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, strong, 1, 0, 1));
        assertTrue(engine.committed().participants().get(monster).sortie().quarryFell().isEmpty(), "Alive: nothing is kept");
        fall(engine, strong);
        assertEquals(java.util.Optional.of(5), engine.committed().participants().get(monster).sortie().quarryFell());
        assertEquals(5, HuntPressure.quarryStars(engine.committed(), monster), "The quarry's stars at its fall, not one star");
        accept(engine, engine.proposeRevival(UUID.randomUUID(), round, strong, 1, 0));
        assertEquals(ParticipantRole.HUMAN_ACTIVE, engine.committed().participants().get(strong).role());
        assertEquals(5, HuntPressure.quarryStars(engine.committed(), monster), "A new life does not move this sortie");
        accept(engine, engine.proposeAdminBountyLock(UUID.randomUUID(), round, strong, 2, 2));
        assertEquals(5, HuntPressure.quarryStars(engine.committed(), monster), "Nor do the new life's stars");
        // The next sortie reads its quarry's stars as they are, the new life's included.
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3, "body"));
        accept(engine, engine.proposeOnline(UUID.randomUUID(), strong, "strong", true));
        hunt(engine, strong, 2, 3);
        assertEquals(Sortie.onto(strong), engine.committed().participants().get(monster).sortie());
        assertEquals(2, HuntPressure.quarryStars(engine.committed(), monster));
        lock(engine, strong, 2, 4);
        assertEquals(4, HuntPressure.quarryStars(engine.committed(), monster), "Alive again, it follows the quarry");
    }

    @Test void aQuarryLeavingTheRaceAnyOtherWayKeepsItsStarsToo() {
        for (var exit : List.of(ParticipantRole.WITHDRAWN, ParticipantRole.DISQUALIFIED)) {
            var engine = engine();
            hunt(engine, strong, 2);
            accept(engine, engine.proposeParticipationExit(UUID.randomUUID(), round, strong,
                    ParticipantRole.HUMAN_ACTIVE, 1, 0, exit));
            assertEquals(3, HuntPressure.quarryStars(engine.committed(), monster), exit + " keeps the stars it had");
        }
    }

    @Test void aSortieOnAnotherHumanKeepsFollowingItsOwnQuarry() {
        var engine = engine();
        hunt(engine, weak, 2);
        fall(engine, strong);
        assertTrue(engine.committed().participants().get(monster).sortie().quarryFell().isEmpty());
        lock(engine, weak, 4);
        assertEquals(4, HuntPressure.quarryStars(engine.committed(), monster));
    }

    @Test void theReserveStaysOnItsTableWhenTheQuarryFalls() {
        var engine = engine(quiverWallet(RULES));
        hunt(engine, strong, 2);
        land(engine, 3, 1_000);
        accept(engine, engine.proposeArrowSpent(UUID.randomUUID(), round, monster, 1, 3, 1_000));
        fall(engine, strong);
        assertEquals(new Sortie.Reserve(new ArrowReserve(4, 1_000), 3), reserve(engine).orElseThrow(), "The fall keeps the stock");
        assertThrows(IllegalStateException.class, () -> engine.proposeArrowRestar(UUID.randomUUID(), round, monster, 1, 3, 2_000),
                "Still on the three-star table: nothing to move");
        // The three-star interval keeps running: the spent arrow is back three seconds after it was loosed.
        assertEquals(5, reserve(engine).orElseThrow().at(4_000).arrows());
        accept(engine, engine.proposeArrowSpent(UUID.randomUUID(), round, monster, 1, 3, 4_000));
        assertEquals(new Sortie.Reserve(new ArrowReserve(4, 4_000), 3), reserve(engine).orElseThrow());
    }

    @Test void aSkeletonLandsWithAFullReserveByItsQuarrysStars() {
        var engine = engine(quiverWallet(RULES));
        hunt(engine, strong, 2);
        assertTrue(reserve(engine).isEmpty(), "A sortie still landing stocks nothing yet");
        land(engine, 3, 1_000);
        // The nether milestone puts the strong human at three stars: five arrows, one every three seconds.
        assertEquals(new Sortie.Reserve(new ArrowReserve(5, 1_000), 3), reserve(engine).orElseThrow());
    }

    @Test void spendingTakesOneArrowAndTheEngineRefusesAnEmptyReserve() {
        var engine = engine(quiverWallet(RULES));
        hunt(engine, strong, 2);
        land(engine, 3, 1_000);
        for (int arrow = 0; arrow < 5; arrow++) accept(engine, engine.proposeArrowSpent(UUID.randomUUID(), round, monster, 1, 3, 2_000));
        // Spent from full at 2 s: the first arrow back comes 3 s later.
        assertEquals(new Sortie.Reserve(new ArrowReserve(0, 2_000), 3), reserve(engine).orElseThrow());
        var refusal = assertThrows(Refusal.Exception.class, () -> engine.proposeArrowSpent(UUID.randomUUID(), round, monster, 1, 3, 4_999));
        assertEquals(Refusal.NO_ARROWS, refusal.refusal());
        accept(engine, engine.proposeArrowSpent(UUID.randomUUID(), round, monster, 1, 3, 5_000));
        assertEquals(0, reserve(engine).orElseThrow().at(5_000).arrows());
    }

    @Test void aSkeletonWithoutTheSkillStocksNoArrowsAndCannotSpendAny() {
        var engine = engine(MonsterWallet.EMPTY.chooseRole(RULES, MonsterRole.SKELETON));
        hunt(engine, strong, 2);
        land(engine, 3, 1_000);
        assertTrue(reserve(engine).isEmpty());
        assertThrows(IllegalStateException.class, () -> engine.proposeArrowSpent(UUID.randomUUID(), round, monster, 1, 3, 2_000));
        assertThrows(IllegalStateException.class, () -> engine.proposeArrowRestar(UUID.randomUUID(), round, monster, 1, 3, 2_000));
    }

    @Test void theQuarryChangingStarsMovesTheReserveOntoTheNewTableFromThen() {
        var engine = engine(quiverWallet(RULES));
        hunt(engine, strong, 2);
        land(engine, 3, 1_000);
        accept(engine, engine.proposeArrowSpent(UUID.randomUUID(), round, monster, 1, 3, 1_000));
        assertThrows(IllegalStateException.class, () -> engine.proposeArrowRestar(UUID.randomUUID(), round, monster, 1, 3, 2_000),
                "Nothing to move while the stars are the same");
        lock(engine, strong, 5);
        // 1.5 s into a three-second arrow: half of it, so half of the five-star two seconds is left.
        accept(engine, engine.proposeArrowRestar(UUID.randomUUID(), round, monster, 1, 3, 2_500));
        var restarred = reserve(engine).orElseThrow();
        assertEquals(new Sortie.Reserve(new ArrowReserve(4, 1_500), 5), restarred);
        assertEquals(5, restarred.at(3_500).arrows());
        // Down to one star with six arrows to hand: the three above the cap stay, nothing comes.
        accept(engine, engine.proposeArrowSpent(UUID.randomUUID(), round, monster, 1, 3, 9_500));
        lock(engine, strong, 1);
        accept(engine, engine.proposeArrowSpent(UUID.randomUUID(), round, monster, 1, 3, 10_000));
        assertEquals(new Sortie.Reserve(new ArrowReserve(5, 10_000), 1), reserve(engine).orElseThrow());
        assertEquals(5, reserve(engine).orElseThrow().at(60_000).arrows());
    }

    private void land(RoundEngine engine, int sortie, long now) {
        accept(engine, engine.proposeMonsterLanded(UUID.randomUUID(), round, monster, 1, sortie, now));
    }

    private java.util.Optional<Sortie.Reserve> reserve(RoundEngine engine) {
        return engine.committed().participants().get(monster).arrowReserve();
    }

    private void lock(RoundEngine engine, UUID human, int stars) { lock(engine, human, 1, stars); }

    private void lock(RoundEngine engine, UUID human, int life, int stars) {
        accept(engine, engine.proposeAdminBountyLock(UUID.randomUUID(), round, human, life, stars));
    }

    /** {@code human}'s first life ends with nobody credited; the other human keeps the round running. */
    private void fall(RoundEngine engine, UUID human) {
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(human, 1, 0, java.util.Optional.empty())), null));
        assertEquals(ParticipantRole.MONSTER_LOBBY, engine.committed().participants().get(human).role());
    }

    private static List<Integer> stars(java.util.function.IntUnaryOperator table) {
        return List.of(1, 2, 3, 4, 5).stream().map(table::applyAsInt).toList();
    }

    private void hunt(RoundEngine engine, UUID target, int sortie) { hunt(engine, target, 1, sortie); }

    private void hunt(RoundEngine engine, UUID target, int targetLife, int sortie) {
        accept(engine, engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, monster, 1, sortie, MonsterRole.SKELETON, target, targetLife), sortie));
    }

    private static Participant human(UUID id, HumanThreat threat) {
        return Participant.of(id, id.toString().substring(0, 8), d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.joinedAtChallengeNanos = 0; d.lifeSequence = 1;
            d.threat = threat;
        });
    }

    private RoundEngine engine() { return engine(quiverWallet(RULES)); }

    private RoundEngine engine(MonsterWallet wallet) {
        var players = new LinkedHashMap<UUID, Participant>();
        var camp = Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.monsterRole = MonsterRole.SKELETON; d.monsterDeploymentSequence = 2;
            d.wallet = wallet;
        });
        for (var p : List.of(human(strong, NETHER), human(weak, HumanThreat.NONE), camp)) players.put(p.id(), p);
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, RULES, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), () -> 0);
        for (var p : players.values()) accept(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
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

    private static void accept(RoundEngine engine, RoundTransition transition) { assertTrue(engine.accept(transition)); }
}
