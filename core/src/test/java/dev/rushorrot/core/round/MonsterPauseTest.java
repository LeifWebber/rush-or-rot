package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MonsterPauseTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private static final String BODY = "{form:\"ZOMBIE\"}";
    private final UUID round = UUID.randomUUID();
    private final UUID human = UUID.randomUUID();
    private final UUID monster = UUID.randomUUID();
    private final MonotonicClock clock = () -> 0;

    @Test void deliberateReturnPausesTheSortieWithoutCooldown() {
        var engine = engine(RULES, MonsterWallet.EMPTY.credit(40).chooseRole()
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, 8));
        accept(engine, engine.proposeMonsterDamageCoins(UUID.randomUUID(), round,
                List.of(new RoundEngine.DamageCoins(monster, 1, 3, human, 1000, 20_000))));
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3, BODY));

        var paused = engine.view().participants().get(monster);
        assertEquals(ParticipantRole.MONSTER_LOBBY, paused.role());
        assertEquals(0, paused.monsterCooldownNanos());
        assertEquals(BODY, paused.wallet().parked());
        assertTrue(paused.wallet().active().isEmpty(), "The parked body holds what the sortie carried");
        assertEquals(1, paused.wallet().bought(ShopOffer.ADULT_EGG), "The price ladder continues through the pause");
        assertEquals(20_000, paused.wallet().sortieDamage().get(human).countedMilli());

        // Only goods bought during the pause are frozen for the resumed deployment.
        accept(engine, engine.proposeShopPurchase(UUID.randomUUID(), round, monster, 1, 3, ShopOffer.ADULT_EGG, 16));
        TestHunts.deploy(engine, round, monster, 1, 3, human, t -> accept(engine, t));
        var resumed = engine.view().participants().get(monster);
        assertEquals(1, resumed.wallet().carried(ShopOffer.ADULT_EGG));
        assertEquals(BODY, resumed.wallet().parked(), "The resumed deployment rebuilds from the parked body");
        assertEquals(20_000, resumed.wallet().sortieDamage().get(human).countedMilli(), "Damage caps span the whole sortie");

        // The cap still counts the damage dealt before the pause.
        accept(engine, engine.proposeMonsterDamageCoins(UUID.randomUUID(), round,
                List.of(new RoundEngine.DamageCoins(monster, 1, 4, human, 1000, 5_000))));
        assertEquals(20_000, engine.view().participants().get(monster).wallet().sortieDamage().get(human).countedMilli());

        accept(engine, engine.proposeMonsterDeath(UUID.randomUUID(), round, monster, 1, 4));
        var dead = engine.view().participants().get(monster);
        assertFalse(dead.wallet().hasParkedBody(), "Death ends the sortie");
        assertEquals(RoundEngine.deployCooldownNanos(RULES), dead.monsterCooldownNanos());
        assertEquals(0, dead.wallet().bought(ShopOffer.ADULT_EGG));
    }

    @Test void choosingAnotherRoleAbandonsThePause() {
        var engine = engine(RULES, MonsterWallet.EMPTY.chooseRole());
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3, BODY));
        accept(engine, engine.proposeMonsterRole(UUID.randomUUID(), round, monster, 1, 3, MonsterRole.ZOMBIE));
        assertTrue(engine.view().participants().get(monster).wallet().hasParkedBody(), "The same role keeps its pause");
        accept(engine, engine.proposeMonsterRole(UUID.randomUUID(), round, monster, 1, 3, MonsterRole.SKELETON));
        assertFalse(engine.view().participants().get(monster).wallet().hasParkedBody());
    }

    @Test void choosingAnotherRoleKeepsWhatThePauseBoughtWithoutARefund() {
        var engine = engine(RULES, MonsterWallet.EMPTY.credit(40).chooseRole()
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, 8));
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3, BODY));
        accept(engine, engine.proposeShopPurchase(UUID.randomUUID(), round, monster, 1, 3, ShopOffer.ADULT_EGG, 16));
        accept(engine, engine.proposeMonsterRole(UUID.randomUUID(), round, monster, 1, 3, MonsterRole.SKELETON));
        var skeleton = engine.view().participants().get(monster).wallet();
        assertFalse(skeleton.hasParkedBody(), "The pause is abandoned with the egg it carried");
        assertEquals(40 - 8 - 16, skeleton.coins(), "Nothing is refunded");
        assertEquals(1, skeleton.ordered(ShopOffer.ADULT_EGG), "The egg bought during the pause waits for the zombie");
        assertEquals(1, skeleton.bought(ShopOffer.ADULT_EGG), "Only the waiting egg still counts toward the ladder");
        accept(engine, engine.proposeMonsterRole(UUID.randomUUID(), round, monster, 1, 3, MonsterRole.ZOMBIE));
        TestHunts.deploy(engine, round, monster, 1, 3, human, t -> accept(engine, t));
        assertEquals(1, engine.view().participants().get(monster).wallet().carried(ShopOffer.ADULT_EGG));
    }

    @Test void deployCancellationKeepsThePausedSortie() {
        var engine = engine(RULES, MonsterWallet.EMPTY.chooseRole());
        accept(engine, engine.proposeMonsterDamageCoins(UUID.randomUUID(), round,
                List.of(new RoundEngine.DamageCoins(monster, 1, 3, human, 1000, 3_000))));
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3, BODY));
        // Cancelled by the platform's safety recheck before it lands.
        accept(engine, TestHunts.propose(engine, round, monster, 1, 3, human));
        accept(engine, engine.proposeMonsterDeployCancelled(UUID.randomUUID(), round, monster, 1, 4));
        var camp = engine.view().participants().get(monster).wallet();
        assertEquals(BODY, camp.parked());
        assertEquals(3_000, camp.sortieDamage().get(human).countedMilli());
    }

    @Test void returnWithoutBodyEndsTheSortieAndCooldownsFollowRules() {
        var values = new TreeMap<>(RULES.combatValues());
        values.put("monster.deployCooldownMillis", 12_000.0);
        values.put("monster.returnCooldownMillis", 4_000.0);
        var rules = rules(values);
        var engine = engine(rules, MonsterWallet.EMPTY.chooseRole());
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3));
        var returned = engine.view().participants().get(monster);
        assertFalse(returned.wallet().hasParkedBody());
        assertEquals(4_000_000_000L, returned.monsterCooldownNanos());
        assertEquals(12_000_000_000L, RoundEngine.deployCooldownNanos(rules));

        assertEquals(10_000L, RoundEngine.retrackCooldownMillis(RULES), "New rounds rest the compass ten seconds");
        values.put("monster.retrackCooldownMillis", 7_000.0);
        assertEquals(7_000L, RoundEngine.retrackCooldownMillis(rules(values)));
        assertEquals(7_500L, RoundEngine.digMillis(RULES), "New rounds cap natural ground at bare-handed stone");
        values.put("monster.digMillis", 3_000.0);
        assertEquals(3_000L, RoundEngine.digMillis(rules(values)));
        assertEquals(30_000L, RoundEngine.digMaxMillis(RULES), "New rounds stop at thirty seconds of bare-handed work");
        values.put("monster.digMaxMillis", 12_000.0);
        assertEquals(12_000L, RoundEngine.digMaxMillis(rules(values)));
        assertThrows(IllegalArgumentException.class, () -> {
            var invalid = new TreeMap<>(RULES.combatValues());
            invalid.put("monster.deployCooldownMillis", 0.0);
            rules(invalid);
        });
    }

    @Test void parkedBodySurvivesTheSnapshotCodec() {
        var engine = engine(RULES, MonsterWallet.EMPTY.chooseRole());
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3, BODY));
        var decoded = RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(engine.committed()));
        assertEquals(BODY, decoded.participants().get(monster).wallet().parked());
        assertThrows(IllegalArgumentException.class, () -> MonsterWallet.EMPTY.park(""));
        assertThrows(IllegalArgumentException.class, () -> MonsterWallet.EMPTY.park("x".repeat(MonsterWallet.MAX_PARKED_TEXT + 1)));
    }

    @Test void aCancelledResumptionTakesBackOnlyTheInvestmentItFroze() {
        var engine = engine(RULES, MonsterWallet.EMPTY.credit(40).chooseRole()
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, 8));
        assertEquals(8_000, engine.view().participants().get(monster).wallet().sortieInvestment());
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3, BODY));
        accept(engine, engine.proposeShopPurchase(UUID.randomUUID(), round, monster, 1, 3, ShopOffer.ADULT_EGG, 16));
        accept(engine, TestHunts.propose(engine, round, monster, 1, 3, human));
        assertEquals(24_000, engine.view().participants().get(monster).wallet().sortieInvestment());
        accept(engine, engine.proposeMonsterDeployCancelled(UUID.randomUUID(), round, monster, 1, 4));
        var camp = engine.view().participants().get(monster).wallet();
        assertEquals(8_000, camp.sortieInvestment(), "Back to the paused sortie's investment");
        assertEquals(1, camp.ordered(ShopOffer.ADULT_EGG));
    }

    private static RulesConfig rules(Map<String, Double> values) {
        return new RulesConfig(RULES.minecraftVersion(), RULES.difficulty(),
                RULES.generationRule(), values, RULES.startCountdownMillis(),
                RULES.successCelebrationMillis(), RULES.failureDisplayMillis());
    }

    /** A human and a monster deployed onto it as sortie 3. */
    private RoundEngine engine(RulesConfig rules, MonsterWallet wallet) {
        Map<UUID, Participant> players = new LinkedHashMap<>();
        players.put(human, Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        }));
        players.put(monster, Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.monsterDeploymentSequence = 2;
        }).withWallet(wallet));
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, rules, RoundPhase.RUNNING, dev.rushorrot.core.round.PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), clock);
        for (var p : players.values()) accept(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        TestHunts.deploy(engine, round, monster, 1, 2, human, t -> accept(engine, t));
        return engine;
    }

    private static void accept(RoundEngine engine, RoundTransition transition) { assertTrue(engine.accept(transition)); }
}
