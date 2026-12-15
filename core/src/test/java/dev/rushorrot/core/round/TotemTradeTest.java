package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The witch's totem trade and its spending (docs/plan/复生补给解锁与商人对话.md 6). */
class TotemTradeTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private static final int THRESHOLD = 200;
    private final UUID round = UUID.randomUUID();
    private final UUID human = UUID.randomUUID();
    private final UUID buyer = UUID.randomUUID();
    private final UUID rival = UUID.randomUUID();
    private final MonotonicClock clock = () -> 0;

    private static void apply(RoundEngine engine, RoundTransition event) { assertTrue(engine.accept(event)); }

    private static MonsterWallet holding(int coins, int emeralds) {
        return new MonsterWallet(coins, true, Map.of(), Map.of(), Map.of(), List.of(), List.of(), 0, Map.of(), "", 0,
                CreeperTicket.NONE, 0, emeralds);
    }

    /** A camp monster at sortie 3 whose totem spending is {@code spend}. */
    private static Participant camp(UUID id, int charges, MonsterWallet wallet, int spend) {
        return Participant.of(id, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.revivalCharges = charges; d.monsterDeploymentSequence = 3; d.wallet = wallet;
            d.merchant = MerchantRecord.NONE.spent(spend);
        });
    }

    private RoundEngine engine(int stock, Participant... monsters) {
        var players = new LinkedHashMap<UUID, Participant>();
        players.put(human, Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 50;
            d.lifeSequence = 1;
        }));
        for (var p : monsters) players.put(p.id(), p);
        var stored = new RoundSnapshot(round, 1, 123, 0, RULES, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED, 100, 0,
                players, true, false, null, Map.of(), false, stock);
        var engine = RoundEngine.restore(stored, clock);
        for (var p : players.values()) apply(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        return engine;
    }

    private RoundTransition trade(RoundEngine engine, UUID id) {
        return engine.proposeTotemTrade(UUID.randomUUID(), round, id, 1, 3);
    }

    private static Refusal refusal(Runnable action) {
        return assertThrows(Refusal.Exception.class, action::run).refusal();
    }

    private Participant player(RoundEngine engine, UUID id) { return engine.view().participants().get(id); }

    /** Buys {@code offer} at the witch at its current price. */
    private void buy(RoundEngine engine, UUID id, ShopOffer offer) {
        var p = player(engine, id);
        apply(engine, engine.proposeShopPurchase(UUID.randomUUID(), round, id, p.lifeSequence(), p.monsterDeploymentSequence(),
                offer, p.wallet().nextPrice(RULES, offer)));
    }

    @Test void theThresholdFollowsTheRules() {
        assertEquals(THRESHOLD, TotemTrade.spendThreshold(RULES));
        var rules = RULES.with(TotemTrade.SPEND_KEY, 10.0);
        var players = List.of(camp(buyer, 0, holding(1, 0), 10));
        assertTrue(TotemTrade.rescueInStock(rules, 1, players));
        assertFalse(TotemTrade.rescueInStock(RULES, 1, players));
    }

    @Test void oneCoinBuysATotemAndStartsTheSpendingOver() {
        var engine = engine(1, camp(buyer, 0, holding(5, 7), THRESHOLD + 30));
        long total = TotemLedger.total(engine.view());
        assertTrue(TotemTrade.availability(engine.view(), buyer).available());
        var trade = trade(engine, buyer);
        assertEquals("TOTEM_TRADE", trade.eventType());
        apply(engine, trade);
        var after = player(engine, buyer);
        assertEquals(4, after.wallet().coins(), "One coin is paid");
        assertEquals(7, after.wallet().emeralds(), "No emerald is paid");
        assertEquals(0, after.wallet().dues().spent(), "The coin is no spending: no rebate comes of it");
        assertEquals(0, after.merchant().totemSpend(), "Nothing past the threshold is kept");
        assertEquals(1, after.revivalCharges());
        assertEquals(0, engine.view().witchTotemStock());
        assertEquals(total, TotemLedger.total(engine.view()));
        var availability = TotemTrade.availability(engine.view(), buyer);
        assertEquals(Set.of(TotemTrade.Obstacle.HOLDS_TOTEM, TotemTrade.Obstacle.SPEND_SHORT, TotemTrade.Obstacle.OUT_OF_STOCK),
                availability.obstacles());
        assertEquals(THRESHOLD, availability.spendShort());
    }

    @Test void everyObstacleIsToldAndRefusedInOrder() {
        var short1 = engine(1, camp(buyer, 0, holding(5, 0), THRESHOLD - 1));
        assertEquals(Refusal.TOTEM_SPEND_SHORT, refusal(() -> trade(short1, buyer)));
        assertEquals(Set.of(TotemTrade.Obstacle.SPEND_SHORT), TotemTrade.availability(short1.view(), buyer).obstacles());
        assertEquals(1, TotemTrade.availability(short1.view(), buyer).spendShort());

        var empty = engine(0, camp(buyer, 0, holding(5, 0), 16));
        assertEquals(Refusal.TOTEM_SPEND_SHORT, refusal(() -> trade(empty, buyer)), "Both hold: the spending is told first");
        assertEquals(Set.of(TotemTrade.Obstacle.SPEND_SHORT, TotemTrade.Obstacle.OUT_OF_STOCK),
                TotemTrade.availability(empty.view(), buyer).obstacles());
        assertFalse(empty.pending());

        var stockless = engine(0, camp(buyer, 0, holding(5, 0), THRESHOLD));
        assertEquals(Refusal.TOTEM_OUT_OF_STOCK, refusal(() -> trade(stockless, buyer)));

        var broke = engine(1, camp(buyer, 0, holding(0, 500), THRESHOLD));
        assertEquals(Refusal.NOT_ENOUGH_COINS, refusal(() -> trade(broke, buyer)), "Emeralds do not pay the witch");
        assertEquals(Set.of(TotemTrade.Obstacle.NOT_ENOUGH_COINS), TotemTrade.availability(broke.view(), buyer).obstacles());

        var holder = engine(1, camp(buyer, 1, holding(5, 0), THRESHOLD));
        assertEquals(Refusal.REVIVAL_FIRST, refusal(() -> trade(holder, buyer)));
        assertEquals(Set.of(TotemTrade.Obstacle.HOLDS_TOTEM), TotemTrade.availability(holder.view(), buyer).obstacles());
        assertEquals(1, holder.view().witchTotemStock());

        assertEquals(Set.of(TotemTrade.Obstacle.NOT_IN_CAMP), TotemTrade.availability(holder.view(), human).obstacles());
        assertThrows(IllegalStateException.class, () -> holder.proposeTotemTrade(UUID.randomUUID(), round, human, 1, 0));
    }

    @Test void twoQualifiedMonstersRaceForOneTotemAndOnlyOneGetsIt() {
        var engine = engine(1, camp(buyer, 0, holding(5, 0), THRESHOLD), camp(rival, 0, holding(5, 0), 400));
        long total = TotemLedger.total(engine.view());
        var first = trade(engine, buyer);
        assertThrows(IllegalStateException.class, () -> trade(engine, rival), "The first trade is being written");
        apply(engine, first);
        assertEquals(Refusal.TOTEM_OUT_OF_STOCK, refusal(() -> trade(engine, rival)));
        assertEquals(1, player(engine, buyer).revivalCharges());
        assertEquals(400, player(engine, rival).merchant().totemSpend(), "The loser keeps its spending");
        assertEquals(total, TotemLedger.total(engine.view()));
    }

    @Test void staleBodiesCannotTrade() {
        var engine = engine(1, camp(buyer, 0, holding(5, 0), THRESHOLD));
        assertThrows(IllegalStateException.class, () -> engine.proposeTotemTrade(UUID.randomUUID(), UUID.randomUUID(), buyer, 1, 3));
        assertThrows(IllegalStateException.class, () -> engine.proposeTotemTrade(UUID.randomUUID(), round, buyer, 2, 3));
        assertThrows(IllegalStateException.class, () -> engine.proposeTotemTrade(UUID.randomUUID(), round, buyer, 1, 4));
        assertEquals(1, engine.view().witchTotemStock());
    }

    /**
     * The plan's example (6): 150 coins spent, a totem from a kill, a 75-emerald rebate, a revival; dead again, 50 more
     * spent reach 200, the witch's totem, and this life's rebate is 25 while the spending starts over.
     */
    @Test void theSpendingOutlivesLivesAndOnlyTheWitchsTotemClearsIt() {
        var engine = engine(1, camp(buyer, 0, holding(300, 0), 0));
        // 26 + 8 + 16 + 32 + 20 + 40 + 4 + 4 = 150 at the witch.
        for (var offer : List.of(ShopOffer.MONSTER_BOX, ShopOffer.ADULT_EGG, ShopOffer.ADULT_EGG, ShopOffer.ADULT_EGG,
                ShopOffer.BABY_EGG, ShopOffer.BABY_EGG, ShopOffer.TRIAL_KEY, ShopOffer.TRIAL_KEY)) buy(engine, buyer, offer);
        assertEquals(150, player(engine, buyer).wallet().dues().spent());
        assertEquals(150, player(engine, buyer).merchant().totemSpend());
        // A totem from anywhere but the witch (here an administrator's, as from a kill) leaves the spending be.
        apply(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, buyer, 1, 0, 1));
        assertEquals(150, player(engine, buyer).merchant().totemSpend());
        apply(engine, engine.proposeMerchantClaim(UUID.randomUUID(), round, buyer, 1, 3, Claim.REBATE));
        assertEquals(75, player(engine, buyer).wallet().emeralds());
        apply(engine, engine.proposeRevival(UUID.randomUUID(), round, buyer, 1, 3));
        assertEquals(150, player(engine, buyer).merchant().totemSpend(), "A revival keeps it");
        apply(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(new RoundDeath(buyer, 2, 3, Optional.empty())), null));
        assertEquals(150, player(engine, buyer).merchant().totemSpend(), "And a death");
        assertEquals(TotemTrade.Obstacle.SPEND_SHORT, TotemTrade.availability(engine.view(), buyer).obstacles().iterator().next());
        apply(engine, engine.proposeOnline(UUID.randomUUID(), buyer, "Monster", true));
        apply(engine, engine.proposeAdminCoins(UUID.randomUUID(), round, buyer, 2, 0, 60));
        apply(engine, engine.proposeMonsterRole(UUID.randomUUID(), round, buyer, 2, 3, MonsterRole.ZOMBIE));
        // 26 + 8 + 16 = 50 more.
        for (var offer : List.of(ShopOffer.MONSTER_BOX, ShopOffer.ADULT_EGG, ShopOffer.ADULT_EGG)) buy(engine, buyer, offer);
        assertEquals(THRESHOLD, player(engine, buyer).merchant().totemSpend());
        apply(engine, engine.proposeTotemTrade(UUID.randomUUID(), round, buyer, 2, 3));
        var after = player(engine, buyer);
        assertEquals(0, after.merchant().totemSpend());
        assertEquals(25, after.wallet().dues().rebate(), "This life's rebate is reckoned on its own 50 coins");
        assertEquals(17, after.wallet().coins(), "60 given, 50 spent, 1 for the totem, and the coin fund settled by the totem");
        assertEquals(0, after.wallet().dues().starterCoins());
    }

    @Test void spendingCountsAtTheWitchAndTheCreeperBoothOnly() {
        var wallet = MonsterWallet.EMPTY.credit(100).chooseRole().unlockCreeper(30);
        assertEquals(30, wallet.dues().spent(), "The unlock is spending");
        wallet = wallet.chargeCreeper(40);
        assertEquals(70, wallet.dues().spent(), "And so is the charge");
        assertEquals(70, wallet.spendCoins(10).dues().spent(), "Dropped or taken coins are not");
        assertEquals(70, wallet.credit(50).dues().spent(), "Nor income");
        assertEquals(70, wallet.exchange(5).dues().spent(), "Nor the exchange");
        assertEquals(70, wallet.tradeTotem().dues().spent(), "Nor the totem's coin");
        assertEquals(0, wallet.emeralds(), "Nothing comes back while paying");
        int bread = MonsterCoins.price(RULES, ShopOffer.BREAD, 0);
        assertEquals(0, holding(0, 50).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.BREAD, bread).dues().spent(),
                "Emeralds at the trader are not spending");
        var participant = camp(buyer, 0, MonsterWallet.EMPTY, 5);
        assertEquals(75, participant.withWallet(wallet).merchant().totemSpend(), "The participant's spending follows the wallet's");
        assertEquals(5, participant.withWallet(MonsterWallet.EMPTY.credit(9)).merchant().totemSpend());
    }

    // ---- The rescue (the last human gone) ----

    /** The round's only human dies to nothing in particular; its totem drops unclaimed. */
    private RoundTransition lastHumanDies(RoundEngine engine) {
        var p = engine.view().participants().get(human);
        Optional<dev.rushorrot.core.combat.CombatOrigin> none = Optional.empty();
        var lethal = new CombatEvent(round, UUID.randomUUID(), UUID.randomUUID(), 1, human, none, CombatEvent.classify(round, none),
                "test:actual_lethal", Optional.empty(), Optional.empty(), 20, true, 0);
        var death = new RoundDeath(human, p.lifeSequence(), p.monsterDeploymentSequence(), Optional.of(lethal), none, false,
                Optional.of(new TotemDropSpot(UUID.randomUUID(), new TotemPlace("minecraft:overworld", 0, 64, 0))));
        return engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(death), null);
    }

    @Test void aTotemTheWitchCanSellKeepsTheRescueOpen() {
        var engine = engine(1, camp(buyer, 0, holding(5, 0), THRESHOLD));
        apply(engine, lastHumanDies(engine));
        assertEquals(RoundPhase.RESCUE, engine.view().phase(), "Nobody holds a totem, yet the buyer can get one");
        assertNull(engine.view().result());
        apply(engine, trade(engine, buyer));
        assertEquals(0, engine.view().witchTotemStock());
        apply(engine, engine.proposeRevival(UUID.randomUUID(), round, buyer, 1, 3));
        assertEquals(ParticipantRole.HUMAN_ACTIVE, player(engine, buyer).role());
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
    }

    @Test void onlyCoinsInHandPayTheRescue() {
        var owed = MonsterWallet.EMPTY.becameMonster(1, 8, 28);
        assertFalse(TotemTrade.rescueInStock(RULES, 1, List.of(camp(buyer, 0, owed, THRESHOLD))),
                "A coin fund still waiting at the witch is not in hand");
        var claimed = owed.claim(Claim.STARTER_FUND);
        assertTrue(TotemTrade.rescueInStock(RULES, 1, List.of(camp(buyer, 0, claimed, THRESHOLD))), "Claimed, it is");
        assertFalse(TotemTrade.rescueInStock(RULES, 1, List.of(camp(buyer, 0, MonsterWallet.EMPTY.becameMonster(1, 0, 28), THRESHOLD))),
                "Emeralds do not pay the witch");
        assertFalse(TotemTrade.rescueInStock(RULES, 0, List.of(camp(buyer, 0, claimed, THRESHOLD))), "Nothing in stock");
        assertFalse(TotemTrade.rescueInStock(RULES, 1, List.of(camp(buyer, 0, claimed, THRESHOLD - 1))), "Short of the spending");
    }

    @Test void aBuyerOutOnASortieCountsToo() {
        var deployed = TestHunts.deployed(camp(buyer, 0, holding(5, 0), THRESHOLD));
        assertTrue(TotemTrade.rescueInStock(RULES, 1, List.of(deployed)), "It can come back to the witch and buy");
    }

    @Test void withoutABuyerOrAStockTheRoundFailsAtOnce() {
        for (var setup : List.of(
                engine(1, camp(buyer, 0, holding(5, 0), THRESHOLD - 1)),   // in stock, nobody spent enough
                engine(1, camp(buyer, 0, holding(0, 999), THRESHOLD)),     // in stock, nobody has a coin
                engine(0, camp(buyer, 0, holding(5, 0), THRESHOLD)))) {    // nothing in stock
            apply(setup, lastHumanDies(setup));
            assertEquals(RoundPhase.SETTLING, setup.view().phase());
            assertEquals(RoundResult.Kind.FAILED, setup.view().result().kind());
        }
        assertFalse(TotemTrade.rescueInStock(RULES, 1, List.of(Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 50;
            d.lifeSequence = 1; d.wallet = holding(5, 0); d.merchant = MerchantRecord.NONE.spent(THRESHOLD);
        }))), "Only a monster buys");
    }

    @Test void takingTheLastCoinFailsTheRescueAtOnce() {
        var engine = engine(1, camp(buyer, 0, holding(2, 0), THRESHOLD));
        apply(engine, lastHumanDies(engine));
        apply(engine, engine.proposeAdminEmeralds(UUID.randomUUID(), round, buyer, 1, 0, 5));
        assertEquals(RoundPhase.RESCUE, engine.view().phase(), "Emeralds have nothing to do with the witch's totem");
        apply(engine, engine.proposeAdminCoins(UUID.randomUUID(), round, buyer, 1, 2, -1));
        assertEquals(RoundPhase.RESCUE, engine.view().phase(), "One coin still buys it");
        apply(engine, engine.proposeAdminCoins(UUID.randomUUID(), round, buyer, 1, 1, -1));
        assertEquals(RoundPhase.SETTLING, engine.view().phase(), "Nobody can buy it any more");
        assertEquals(RoundResult.Kind.FAILED, engine.view().result().kind());
    }

    @Test void theRoundsEndEmptiesTheStockAndANewRoundForgetsTheSpending() {
        var engine = engine(2, camp(buyer, 0, holding(5, 0), THRESHOLD));
        apply(engine, trade(engine, buyer));
        assertEquals(1, engine.view().witchTotemStock());
        apply(engine, engine.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.FAILED, null, "test")));
        assertEquals(0, engine.view().witchTotemStock());
        assertTrue(TotemTrade.availability(engine.view(), buyer).obstacles().contains(TotemTrade.Obstacle.CLOSED));
        assertEquals(MerchantRecord.NONE, Participant.joining(buyer, "Monster").merchant(), "A new round's player starts with none");
    }
}
