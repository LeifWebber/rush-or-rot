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
        assertEquals(List.of(40_000L, 30_000L, 20_000L, 10_000L, 10_000L),
                List.of(1, 2, 3, 4, 5).stream().map(HuntPressure::quiverCooldownMillis).toList());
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

    @Test void aQuarryNoLongerHumanReadsOneStar() {
        var engine = engine();
        hunt(engine, strong, 2);
        var round = engine.committed();
        var players = new LinkedHashMap<>(round.participants());
        var quarry = players.get(strong);
        players.put(strong, new Participant(strong, quarry.name(), ParticipantRole.MONSTER_LOBBY, true, false, 0, 0, 1, 0,
                MonsterRole.ZOMBIE, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false, quarry.threat()));
        var fallen = new RoundSnapshot(round.roundId(), round.sequence(), round.seed(), round.version(), round.rules(),
                round.phase(), round.pauseReason(), round.challengeNanos(), round.remainingPhaseNanos(), players, true, false, null);
        assertEquals(1, HuntPressure.quarryStars(fallen, monster));
    }

    @Test void aQuiverRestsByItsQuarrysStarsWhenItOpens() {
        var engine = engine();
        hunt(engine, strong, 2);
        accept(engine, engine.proposeMonsterSkill(UUID.randomUUID(), round, monster, 1, 3, MonsterSkill.SKELETON_QUIVER, 1_000));
        // Reserved when the quiver opens: the five-second window, then the three-star rest.
        assertEquals(1_000 + 5_000 + 20_000L, engine.committed().participants().get(monster).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
        // The same sortie, its quarry now locked at one star: the next quiver rests by one star.
        lock(engine, strong, 1);
        accept(engine, engine.proposeMonsterSkill(UUID.randomUUID(), round, monster, 1, 3, MonsterSkill.SKELETON_QUIVER, 100_000));
        assertEquals(100_000 + 5_000 + 40_000L, engine.committed().participants().get(monster).monsterSkillReadyAtMillis().get(MonsterSkill.SKELETON_QUIVER));
    }

    private void lock(RoundEngine engine, UUID human, int stars) {
        accept(engine, engine.proposeAdminBountyLock(UUID.randomUUID(), round, human, 1, stars));
    }

    private static List<Integer> stars(java.util.function.IntUnaryOperator table) {
        return List.of(1, 2, 3, 4, 5).stream().map(table::applyAsInt).toList();
    }

    private void hunt(RoundEngine engine, UUID target, int sortie) {
        accept(engine, engine.proposePersonalHunt(UUID.randomUUID(),
                new PersonalHuntRequest(round, monster, 1, sortie, MonsterRole.SKELETON, target, 1), sortie));
    }

    private static Participant human(UUID id, HumanThreat threat) {
        return new Participant(id, id.toString().substring(0, 8), ParticipantRole.HUMAN_ACTIVE, true, false, 0, 0, 1, 0,
                MonsterRole.ZOMBIE, 0, 0, Map.of(), MonsterWallet.EMPTY, 0, false, threat);
    }

    private RoundEngine engine() {
        var players = new LinkedHashMap<UUID, Participant>();
        var camp = new Participant(monster, "Monster", ParticipantRole.MONSTER_LOBBY, true, false, 70, 20, 1, 0,
                MonsterRole.SKELETON, 0, 2, Map.of(), quiverWallet(RULES));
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
