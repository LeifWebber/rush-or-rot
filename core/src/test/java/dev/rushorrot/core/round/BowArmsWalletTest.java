package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The skeleton's bow upgrades in the wallet: the shared price ladder, skills and gathering (docs/plan/骷髅专武.md). */
class BowArmsWalletTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private static final MonsterRole SKELETON = MonsterRole.SKELETON;
    private final UUID round = UUID.randomUUID();
    private final UUID human = UUID.randomUUID();
    private final UUID monster = UUID.randomUUID();

    private static MonsterWallet skeleton(int coins) {
        return MonsterWallet.EMPTY.credit(coins).chooseRole(RULES, SKELETON);
    }

    /** Buys {@code offers} in order, each at the price the wallet asks. */
    private static MonsterWallet buy(MonsterWallet wallet, ShopOffer... offers) {
        for (var offer : offers) wallet = wallet.buy(RULES, SKELETON, offer, wallet.nextPrice(RULES, offer));
        return wallet;
    }

    private static ShopOffer[] times(ShopOffer offer, int count) {
        var offers = new ShopOffer[count];
        java.util.Arrays.fill(offers, offer);
        return offers;
    }

    @Test void onlyASkeletonIsSoldThem() {
        for (var arm : BowArm.values()) {
            assertEquals(Set.of(SKELETON), arm.offer().roles());
            assertTrue(arm.offer().permanent());
            assertTrue(MonsterCoins.offered(RULES, arm.offer()));
            assertEquals(4, MonsterCoins.limit(RULES, arm.offer()));
        }
        var zombie = MonsterWallet.EMPTY.credit(100).chooseRole(RULES, MonsterRole.ZOMBIE);
        assertThrows(IllegalStateException.class, () -> zombie.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ARMS_STEADY, 16));
    }

    @Test void theThreeDirectionsClimbOneLadder() {
        var wallet = skeleton(2000);
        assertEquals(16, wallet.nextPrice(RULES, ShopOffer.ARMS_HEAVY));
        wallet = buy(wallet, ShopOffer.ARMS_ASSAULT);
        for (var arm : BowArm.values()) assertEquals(32, wallet.nextPrice(RULES, arm.offer()), "the second level anywhere costs 32");
        wallet = buy(wallet, ShopOffer.ARMS_STEADY);
        for (var arm : BowArm.values()) assertEquals(64, wallet.nextPrice(RULES, arm.offer()));
        wallet = buy(wallet, ShopOffer.ARMS_HEAVY, ShopOffer.ARMS_ASSAULT);
        assertEquals(64, wallet.nextPrice(RULES, ShopOffer.ARMS_STEADY), "the cap holds every further level at 64");
        assertEquals(4, wallet.ladderBought(ShopOffer.ARMS_HEAVY));
        assertEquals(List.of(ShopOffer.SOULCATCHER_TIER), ShopOffer.SOULCATCHER_TIER.ladder(), "other offers climb alone");
        assertEquals(2000 - 176, wallet.coins(), "four levels cost 16 + 32 + 64 + 64");
        assertEquals(new BowArms(3, 2, 2, Set.of()), wallet.bowArms());
    }

    @Test void twelveLevelsCost688AndEachDirectionStopsAtItsTop() {
        var wallet = skeleton(2000);
        wallet = buy(wallet, times(ShopOffer.ARMS_ASSAULT, 4));
        assertEquals(2000 - 176, wallet.coins());
        assertTrue(wallet.soldOut(RULES, ShopOffer.ARMS_ASSAULT));
        assertFalse(wallet.soldOut(RULES, ShopOffer.ARMS_STEADY), "each direction has its own limit");
        var full = wallet;
        assertThrows(IllegalStateException.class, () -> full.buy(RULES, SKELETON, ShopOffer.ARMS_ASSAULT, 64));
        wallet = buy(wallet, times(ShopOffer.ARMS_STEADY, 4));
        assertEquals(2000 - 432, wallet.coins());
        wallet = buy(wallet, times(ShopOffer.ARMS_HEAVY, 4));
        assertEquals(2000 - 688, wallet.coins());
        assertEquals(688, wallet.netSpent());
        assertEquals(new BowArms(5, 5, 5, Set.of(BowSkill.QUIVER, BowSkill.GATHER)), wallet.bowArms());
    }

    @Test void upgradesStayThroughSortiesAndCountOnceTowardWorth() {
        var wallet = buy(skeleton(500), ShopOffer.ARMS_ASSAULT, ShopOffer.ARMS_STEADY, ShopOffer.ARMS_HEAVY);
        var deployed = wallet.deploy(RULES, SKELETON);
        // 16 + 32 + 64 paid, a tenth of it: three members of one ladder are counted as one ladder, never each on its own.
        assertEquals(11_200, deployed.sortieInvestment());
        var back = deployed.endSortie();
        assertEquals(wallet.bowArms(), back.bowArms(), "round-long: a sortie's end keeps them");
        assertEquals(64, back.nextPrice(RULES, ShopOffer.ARMS_ASSAULT), "and the ladder does not restart");
        assertEquals(11_200, back.deploy(RULES, SKELETON).sortieInvestment(), "each fresh sortie counts them again");
        assertEquals(0, back.deploy(RULES, MonsterRole.ZOMBIE).sortieInvestment(), "a zombie sortie carries no bow");
        var once = buy(skeleton(500), times(ShopOffer.ARMS_STEADY, 4)).deploy(RULES, SKELETON);
        assertEquals((16 + 32 + 64 + 64) * 100, once.sortieInvestment());
    }

    @Test void theQuiverWinsWhenAssaultTopsOutFirst() {
        var wallet = buy(skeleton(2000), times(ShopOffer.ARMS_ASSAULT, 4));
        assertEquals(Optional.of(BowSkill.QUIVER), wallet.sneakSkill());
        wallet = buy(wallet, times(ShopOffer.ARMS_HEAVY, 4));
        assertEquals(Optional.of(BowSkill.QUIVER), wallet.sneakSkill(), "heavy reaching level 5 later grants no breath");
        assertEquals(new BowArms(5, 1, 5, Set.of(BowSkill.QUIVER)), wallet.bowArms());
    }

    @Test void theHeldBreathWinsWhenHeavyTopsOutFirst() {
        var wallet = buy(skeleton(2000), ShopOffer.ARMS_ASSAULT, ShopOffer.ARMS_ASSAULT, ShopOffer.ARMS_ASSAULT);
        wallet = buy(wallet, times(ShopOffer.ARMS_HEAVY, 4));
        assertEquals(Optional.of(BowSkill.BREATH), wallet.sneakSkill());
        wallet = buy(wallet, ShopOffer.ARMS_ASSAULT);
        assertEquals(new BowArms(5, 1, 5, Set.of(BowSkill.BREATH)), wallet.bowArms());
    }

    @Test void steadyAloneGathersAndKeepsNoSneakingSkill() {
        var wallet = buy(skeleton(2000), times(ShopOffer.ARMS_STEADY, 3));
        assertEquals(Set.of(), wallet.bowArms().skills());
        wallet = buy(wallet, ShopOffer.ARMS_STEADY);
        assertEquals(Optional.empty(), wallet.sneakSkill());
        assertEquals(Set.of(BowSkill.GATHER), wallet.bowArms().skills());
    }

    @Test void aSneakingSkillNeedsItsDirectionAtTheTop() {
        assertThrows(IllegalArgumentException.class, () -> new MonsterWallet(0, true, Map.of(ShopOffer.ARMS_ASSAULT, 3), Map.of(),
                Map.of(), List.of(), List.of(), 0, Map.of(), "", 0, CreeperTicket.NONE, 0, 0, Map.of(), Optional.of(BowSkill.QUIVER)));
        assertThrows(IllegalArgumentException.class, () -> new MonsterWallet(0, true, Map.of(ShopOffer.ARMS_STEADY, 4), Map.of(),
                Map.of(), List.of(), List.of(), 0, Map.of(), "", 0, CreeperTicket.NONE, 0, 0, Map.of(), Optional.of(BowSkill.GATHER)));
        assertDoesNotThrow(() -> new MonsterWallet(0, true, Map.of(ShopOffer.ARMS_HEAVY, 4), Map.of(),
                Map.of(), List.of(), List.of(), 0, Map.of(), "", 0, CreeperTicket.NONE, 0, 0, Map.of(), Optional.of(BowSkill.BREATH)));
    }

    @Test void revivalEmptiesTheUpgradesAndTheSkill() {
        var wallet = buy(skeleton(2000), times(ShopOffer.ARMS_ASSAULT, 4));
        var skeleton = new Participant(monster, "Monster", ParticipantRole.MONSTER_LOBBY, true, false, 70, 20, 1, 1,
                SKELETON, MonsterDimension.OVERWORLD, 0, 2, Map.of()).withWallet(wallet);
        assertEquals(BowArms.NONE, skeleton.revive().wallet().bowArms());
        assertEquals(Optional.empty(), skeleton.revive().wallet().sneakSkill());
    }

    private static MonsterWallet gatherer() {
        return buy(skeleton(500), times(ShopOffer.ARMS_STEADY, 4)).deploy(RULES, SKELETON);
    }

    @Test void gatheringCountsHitsUnderItsOwnCapTimesTheBounty() {
        var wallet = gatherer();
        int coins = wallet.coins();
        var once = wallet.creditGather(human, 3, 1500, 20_000);
        assertEquals(coins + 4, once.coins(), "3 hits × 1.5 = 4.5: four whole coins");
        assertEquals(new MonsterWallet.DamageCredit(3_000, 4_500, 4), once.sortieGather().get(human));
        var capped = once.creditGather(human, 30, 1500, 20_000);
        assertEquals(coins + 30, capped.coins(), "20 hits at most, × 1.5");
        assertSame(capped, capped.creditGather(human, 1, 1500, 20_000), "nothing past the cap");
        assertEquals(coins + 30 + 20, capped.creditGather(UUID.randomUUID(), 25, 1000, 20_000).coins(), "each human has a cap of its own");
    }

    @Test void gatheringIsApartFromDamageAndFromWorth() {
        var wallet = gatherer();
        var damaged = wallet.creditDamage(human, 20_000, 1000, 20_000);
        var gathered = damaged.creditGather(human, 20, 1000, 20_000);
        assertEquals(damaged.coins() + 20, gathered.coins(), "the damage cap already reached does not hold gathering back");
        assertEquals(damaged.sortieDamage(), gathered.sortieDamage());
        assertEquals(MonsterWorth.milliLevels(RULES, damaged), MonsterWorth.milliLevels(RULES, gathered), "gathering never adds worth");
        assertEquals(gathered.sortieGather(), gathered.endSortie().sortieGather(), "kept until the next sortie, as damage is");
        assertEquals(Map.of(), gathered.endSortie().deploy(RULES, SKELETON).sortieGather(), "a fresh sortie starts over");
        assertEquals(gathered.sortieGather(), gathered.park("body").deploy(RULES, SKELETON).sortieGather(), "a resumed one does not");
        assertEquals(Map.of(), gathered.cancelDeploy(RULES).sortieGather(), "nor does a cancelled fresh one keep it");
    }

    @Test void withoutTheSkillNothingIsGathered() {
        var wallet = buy(skeleton(500), times(ShopOffer.ARMS_STEADY, 3)).deploy(RULES, SKELETON);
        assertSame(wallet, wallet.creditGather(human, 5, 1000, 20_000));
        var gatherer = gatherer();
        assertSame(gatherer, gatherer.creditGather(human, 0, 1000, 20_000));
        assertSame(gatherer, gatherer.creditGather(human, 5, 1000, 0), "a round without the cap gathers nothing");
    }

    @Test void theEngineGathersReportedHitsUnderTheRulesCap() {
        assertEquals(20.0, RULES.combatValues().get(MonsterCoins.GATHER_CAP));
        var human = new Participant(this.human, "Human", ParticipantRole.HUMAN_ACTIVE, true, false, 100, 50, 1, false);
        var skeleton = new Participant(monster, "Monster", ParticipantRole.MONSTER_LOBBY, true, false, 70, 20, 1, 0,
                SKELETON, MonsterDimension.OVERWORLD, 0, 2, Map.of()).withWallet(buy(skeleton(500), times(ShopOffer.ARMS_STEADY, 4)));
        Map<UUID, Participant> players = new LinkedHashMap<>();
        players.put(this.human, human); players.put(monster, skeleton);
        MonotonicClock clock = () -> 0;
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, RULES, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), clock);
        for (var p : players.values()) assertTrue(engine.accept(engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true)));
        assertTrue(engine.accept(engine.proposeMonsterDeploy(UUID.randomUUID(), round, monster, 1, 2)));
        int before = engine.committed().participants().get(monster).wallet().coins();
        assertTrue(engine.accept(engine.proposeMonsterDamageCoins(UUID.randomUUID(), round, List.of(
                new RoundEngine.DamageCoins(monster, 1, 3, this.human, 1000, 2_000, 1),
                new RoundEngine.DamageCoins(monster, 1, 3, this.human, 1000, 0, 25)))));
        var wallet = engine.committed().participants().get(monster).wallet();
        assertEquals(before + 2 + 20, wallet.coins(), "2 damage and 20 of the 26 hits");
        assertEquals(20_000, wallet.sortieGather().get(this.human).countedMilli());
        assertThrows(IllegalArgumentException.class, () -> new RoundEngine.DamageCoins(monster, 1, 3, this.human, 1000, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new RoundEngine.DamageCoins(monster, 1, 3, this.human, 1000, 1, -1));
    }

    private static RulesConfig rules(Map<String, Double> values) {
        return new RulesConfig(RULES.schemaVersion(), RULES.mode(), RULES.minecraftVersion(), RULES.difficulty(),
                RULES.generationRule(), values, RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis());
    }

    @Test void aSharedLadderMustShareItsBasePriceAndCap() {
        var price = new TreeMap<>(RULES.combatValues());
        price.put("coin.price.armsSteady", 20.0);
        assertThrows(IllegalArgumentException.class, () -> rules(price));
        var cap = new TreeMap<>(RULES.combatValues());
        cap.put("coin.cap.armsHeavy", 32.0);
        assertThrows(IllegalArgumentException.class, () -> rules(cap));
        var uncapped = new TreeMap<>(RULES.combatValues());
        uncapped.remove("coin.cap.armsAssault");
        assertThrows(IllegalArgumentException.class, () -> rules(uncapped));
        var partial = new TreeMap<>(RULES.combatValues());
        partial.remove("coin.price.armsHeavy"); partial.remove("coin.limit.armsHeavy"); partial.remove("coin.cap.armsHeavy");
        assertThrows(IllegalArgumentException.class, () -> rules(partial), "a ladder is stocked whole or not at all");
        var none = new TreeMap<>(RULES.combatValues());
        for (var arm : BowArm.values()) { none.remove(arm.offer().priceKey()); none.remove(arm.offer().limitKey()); none.remove(arm.offer().capKey()); }
        assertFalse(MonsterCoins.offered(rules(none), ShopOffer.ARMS_ASSAULT), "a round without them does not stock them");
        var allCheaper = new TreeMap<>(RULES.combatValues());
        for (var arm : BowArm.values()) allCheaper.put(arm.offer().priceKey(), 8.0);
        assertDoesNotThrow(() -> rules(allCheaper));
    }

    @Test void aSharedLadderMustFitTheTradeOverAllItsPurchases() {
        var uncapped = new TreeMap<>(RULES.combatValues());
        for (var arm : BowArm.values()) uncapped.remove(arm.offer().capKey());
        assertThrows(IllegalArgumentException.class, () -> rules(uncapped), "12 doublings of 16 pass the 128-coin ceiling");
        var limits = new TreeMap<>(RULES.combatValues());
        limits.put("coin.limit.armsAssault", 5.0);
        assertThrows(IllegalArgumentException.class, () -> rules(limits), "a fifth level would be paid for and change nothing");
    }

    @Test void storedPendingRulesGainTheNewKeys() {
        var stored = new TreeMap<>(RULES.combatValues());
        for (var arm : BowArm.values()) { stored.remove(arm.offer().priceKey()); stored.remove(arm.offer().limitKey()); stored.remove(arm.offer().capKey()); }
        stored.remove(MonsterCoins.GATHER_CAP);
        var migrated = rules(stored).withEconomyDefaults();
        assertEquals(RULES.combatValues(), migrated.combatValues());
    }
}
