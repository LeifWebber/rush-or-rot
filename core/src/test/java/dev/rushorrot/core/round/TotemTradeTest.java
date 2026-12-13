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

/** Camp emeralds and the wandering trader's totem trade (docs/plan/流浪商人与绿宝石.md 1, 2.2). */
class TotemTradeTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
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

    private static Participant camp(UUID id, int charges, MonsterWallet wallet) {
        return Participant.of(id, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.revivalCharges = charges; d.monsterDeploymentSequence = 3;
        }).withWallet(wallet);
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

    private static final int THRESHOLD = 256;

    // ---- Where emeralds come from ----

    @Test void aDeadHumanBringsEmeraldsByTheStarsItDiedWith() {
        assertEquals(THRESHOLD, Emeralds.totemThreshold(RULES));
        int[] expected = {16, 32, 48, 64, 80};
        for (int stars = 1; stars <= 5; stars++) {
            var wallet = MonsterWallet.EMPTY.becameMonster(MonsterCoins.starter(RULES, stars), Emeralds.starter(RULES, stars));
            assertEquals(expected[stars - 1], wallet.emeralds(), stars + " stars");
            assertEquals(MonsterCoins.starter(RULES, stars), wallet.coins(), "The coin fund is unchanged");
        }
        // Through the engine: a one-star human dies into the camp with its coin fund and 16 emeralds.
        var engine = engine(0);
        apply(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(human, 1, 0, Optional.empty())), null));
        var dead = engine.view().participants().get(human);
        assertEquals(ParticipantRole.MONSTER_LOBBY, dead.role());
        assertEquals(16, dead.wallet().emeralds());
        assertEquals(MonsterCoins.starter(RULES, 1), dead.wallet().coins());
    }

    @Test void theWitchGivesAnEmeraldBackForEveryCoinSpent() {
        var wallet = MonsterWallet.EMPTY.credit(200).chooseRole();
        int egg = wallet.nextPrice(RULES, ShopOffer.ADULT_EGG);
        wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, egg);
        assertEquals(egg, wallet.emeralds());
        int second = wallet.nextPrice(RULES, ShopOffer.ADULT_EGG);
        wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, second);
        assertEquals(egg + second, wallet.emeralds());
        int key = wallet.nextPrice(RULES, ShopOffer.TRIAL_KEY);
        wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, key);
        assertEquals(egg + second + key, wallet.emeralds());
        // Nothing takes the gift back: a role change, a deployment and the sortie's end keep it.
        assertEquals(egg + second + key, wallet.chooseRole().deploy(RULES, MonsterRole.ZOMBIE).endSortie().emeralds());
        assertEquals(200 - egg - second - key, wallet.coins());
    }

    @Test void theCreeperBoothGivesEmeraldsWhileGiftsIncomeAndAdministratorsDoNot() {
        var wallet = MonsterWallet.EMPTY.credit(100).chooseRole().unlockCreeper(30);
        assertEquals(30, wallet.emeralds(), "The unlock is spending");
        wallet = wallet.chargeCreeper(40);
        assertEquals(70, wallet.emeralds(), "And so is the charge");
        assertEquals(70, wallet.spendCoins(10).emeralds(), "Dropped or taken coins give nothing");
        assertEquals(70, wallet.credit(50).emeralds(), "Income gives nothing");
        assertEquals(70, wallet.struckByLightning().useCreeperTicket().endSortie().emeralds());
    }

    @Test void emeraldsSaturateAndNeverGoNegative() {
        var full = MonsterWallet.EMPTY.creditEmeralds(Integer.MAX_VALUE - 1).creditEmeralds(10);
        assertEquals(Integer.MAX_VALUE, full.emeralds());
        assertThrows(IllegalArgumentException.class, () -> MonsterWallet.EMPTY.creditEmeralds(-1));
        assertThrows(IllegalArgumentException.class, () -> MonsterWallet.EMPTY.creditEmeralds(3).spendEmeralds(4));
        assertEquals(1, MonsterWallet.EMPTY.creditEmeralds(3).spendEmeralds(2).emeralds());
        assertThrows(IllegalArgumentException.class, () -> holding(0, -1));
    }

    @Test void aMonsterDeathKeepsTheEmeraldsAndARevivalEmptiesThem() {
        // A camp monster's sortie ends with its death: the emeralds stay with the player until the altar.
        var wallet = holding(5, 100).deploy(RULES, MonsterRole.ZOMBIE).endSortie();
        assertEquals(100, wallet.emeralds());
        var revived = camp(buyer, 1, holding(5, 100)).revive();
        assertEquals(MonsterWallet.EMPTY, revived.wallet(), "Emeralds never outlive the monster");
    }

    // ---- Revival supplies ----

    @Test void revivalSuppliesCostEmeraldsAndGiveNothingBack() {
        int bread = MonsterCoins.price(RULES, ShopOffer.BREAD, 0);
        var wallet = holding(100, 50).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.BREAD, bread);
        assertEquals(50 - bread, wallet.emeralds(), "Paid in emeralds, with no gift");
        assertEquals(100, wallet.coins(), "Coins are not touched");
        assertEquals(1, wallet.ordered(ShopOffer.BREAD));
        var poor = holding(1000, bread - 1);
        assertEquals(Refusal.NOT_ENOUGH_EMERALDS,
                refusal(() -> poor.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.BREAD, bread)), "Coins do not pay the trader");
        assertEquals(Refusal.NOT_ENOUGH_COINS, refusal(() -> holding(0, 1000).buy(RULES, MonsterRole.ZOMBIE,
                ShopOffer.ADULT_EGG, MonsterCoins.price(RULES, ShopOffer.ADULT_EGG, 0))), "Emeralds do not pay the witch");
        assertEquals(ShopOffer.Currency.EMERALDS, ShopOffer.BREAD.currency());
        assertEquals(ShopOffer.Currency.COINS, ShopOffer.ADULT_EGG.currency());
    }

    @Test void onlyATotemHolderBuysRevivalSuppliesAndOnlyThem() {
        var engine = engine(0, camp(buyer, 0, holding(100, 100)), camp(rival, 1, holding(100, 100)));
        int bread = MonsterCoins.price(RULES, ShopOffer.BREAD, 0);
        assertThrows(IllegalStateException.class, () -> engine.proposeShopPurchase(UUID.randomUUID(), round, buyer, 1, 3,
                ShopOffer.BREAD, bread));
        assertEquals(Refusal.REVIVAL_FIRST, refusal(() -> engine.proposeShopPurchase(UUID.randomUUID(), round, rival, 1, 3,
                ShopOffer.ADULT_EGG, MonsterCoins.price(RULES, ShopOffer.ADULT_EGG, 0))));
        apply(engine, engine.proposeShopPurchase(UUID.randomUUID(), round, rival, 1, 3, ShopOffer.BREAD, bread));
        assertEquals(100 - bread, engine.view().participants().get(rival).wallet().emeralds());
    }

    // ---- The trade ----

    @Test void theThresholdIsAQualificationNotAPrice() {
        var engine = engine(1, camp(buyer, 0, holding(5, THRESHOLD)));
        assertTrue(TotemTrade.availability(engine.view(), buyer).available());
        long total = TotemLedger.total(engine.view());
        var trade = trade(engine, buyer);
        assertEquals("TOTEM_TRADE", trade.eventType());
        apply(engine, trade);
        var after = engine.view().participants().get(buyer);
        assertEquals(THRESHOLD - 1, after.wallet().emeralds(), "Only one emerald is paid");
        assertEquals(5, after.wallet().coins(), "No coin is paid");
        assertEquals(1, after.revivalCharges());
        assertTrue(after.revivalEntitled(), "It now revives at the altar as any holder does");
        assertEquals(0, engine.view().traderTotemStock());
        assertEquals(total, TotemLedger.total(engine.view()));
        assertEquals(Set.of(TotemTrade.Obstacle.HOLDS_TOTEM, TotemTrade.Obstacle.EMERALDS_SHORT, TotemTrade.Obstacle.OUT_OF_STOCK),
                TotemTrade.availability(engine.view(), buyer).obstacles());
        assertEquals(1, TotemTrade.availability(engine.view(), buyer).emeraldsShort());
        // The emeralds that qualified it go on to buy revival supplies.
        int bread = MonsterCoins.price(RULES, ShopOffer.BREAD, 0);
        apply(engine, engine.proposeShopPurchase(UUID.randomUUID(), round, buyer, 1, 3, ShopOffer.BREAD, bread));
        assertEquals(THRESHOLD - 1 - bread, engine.view().participants().get(buyer).wallet().emeralds());
        apply(engine, engine.proposeRevival(UUID.randomUUID(), round, buyer, 1, 3));
        var revived = engine.view().participants().get(buyer);
        assertEquals(ParticipantRole.HUMAN_ACTIVE, revived.role());
        assertEquals(MonsterWallet.EMPTY, revived.wallet(), "Nothing is carried into the next life");
        assertEquals(1, revived.witch().count(revived.lifeSequence(), ShopOffer.BREAD), "The bread goes with it");
    }

    @Test void oneEmeraldShortOfTheThresholdIsRefusedBeforeAnEmptyStock() {
        var engine = engine(1, camp(buyer, 0, holding(5, THRESHOLD - 1)));
        assertEquals(Refusal.TOTEM_EMERALDS_SHORT, refusal(() -> trade(engine, buyer)));
        var availability = TotemTrade.availability(engine.view(), buyer);
        assertEquals(Set.of(TotemTrade.Obstacle.EMERALDS_SHORT), availability.obstacles());
        assertEquals(1, availability.emeraldsShort());

        var empty = engine(0, camp(buyer, 0, holding(5, 16)));
        assertEquals(Refusal.TOTEM_EMERALDS_SHORT, refusal(() -> trade(empty, buyer)), "Both hold: the emeralds are told first");
        var both = TotemTrade.availability(empty.view(), buyer);
        assertEquals(Set.of(TotemTrade.Obstacle.EMERALDS_SHORT, TotemTrade.Obstacle.OUT_OF_STOCK), both.obstacles());
        assertEquals(THRESHOLD - 16, both.emeraldsShort());
        assertFalse(empty.pending());
    }

    @Test void theThresholdFollowsTheRules() {
        var rules = RULES.with(Emeralds.TOTEM_THRESHOLD, 10.0);
        var players = List.of(camp(buyer, 0, holding(0, 10)));
        assertTrue(TotemTrade.rescueInStock(rules, 1, players));
        assertFalse(TotemTrade.rescueInStock(RULES, 1, players));
    }

    @Test void anEmptyStockAndAHolderAreRefused() {
        var empty = engine(0, camp(buyer, 0, holding(5, THRESHOLD)));
        assertEquals(Refusal.TOTEM_OUT_OF_STOCK, refusal(() -> trade(empty, buyer)));
        assertEquals(Set.of(TotemTrade.Obstacle.OUT_OF_STOCK), TotemTrade.availability(empty.view(), buyer).obstacles());

        var holder = engine(1, camp(buyer, 1, holding(5, THRESHOLD)));
        assertEquals(Refusal.REVIVAL_FIRST, refusal(() -> trade(holder, buyer)));
        assertEquals(Set.of(TotemTrade.Obstacle.HOLDS_TOTEM), TotemTrade.availability(holder.view(), buyer).obstacles());
        assertEquals(1, holder.view().traderTotemStock());
    }

    @Test void twoQualifiedMonstersRaceForOneTotemAndOnlyOneGetsIt() {
        var engine = engine(1, camp(buyer, 0, holding(5, THRESHOLD)), camp(rival, 0, holding(5, 400)));
        long total = TotemLedger.total(engine.view());
        var first = trade(engine, buyer);
        assertThrows(IllegalStateException.class, () -> trade(engine, rival), "The first trade is being written");
        apply(engine, first);
        assertEquals(Refusal.TOTEM_OUT_OF_STOCK, refusal(() -> trade(engine, rival)));
        assertEquals(1, engine.view().participants().get(buyer).revivalCharges());
        assertEquals(0, engine.view().participants().get(rival).revivalCharges());
        assertEquals(400, engine.view().participants().get(rival).wallet().emeralds());
        assertEquals(total, TotemLedger.total(engine.view()));
    }

    @Test void staleBodiesAndHumansCannotTrade() {
        var engine = engine(1, camp(buyer, 0, holding(5, THRESHOLD)));
        assertThrows(IllegalStateException.class, () -> engine.proposeTotemTrade(UUID.randomUUID(), UUID.randomUUID(), buyer, 1, 3));
        assertThrows(IllegalStateException.class, () -> engine.proposeTotemTrade(UUID.randomUUID(), round, buyer, 2, 3));
        assertThrows(IllegalStateException.class, () -> engine.proposeTotemTrade(UUID.randomUUID(), round, buyer, 1, 4));
        assertThrows(IllegalStateException.class, () -> engine.proposeTotemTrade(UUID.randomUUID(), round, human, 1, 0));
        assertEquals(Set.of(TotemTrade.Obstacle.NOT_IN_CAMP), TotemTrade.availability(engine.view(), human).obstacles());
        assertEquals(1, engine.view().traderTotemStock());
    }

    @Test void administratorsGiveAndTakeEmeralds() {
        var engine = engine(0, camp(buyer, 0, holding(5, 10)));
        apply(engine, engine.proposeAdminEmeralds(UUID.randomUUID(), round, buyer, 1, 10, 250));
        assertEquals(260, engine.view().participants().get(buyer).wallet().emeralds());
        var taken = engine.proposeAdminEmeralds(UUID.randomUUID(), round, buyer, 1, 260, -60);
        assertEquals("ADMIN_EMERALDS", taken.eventType());
        apply(engine, taken);
        assertEquals(200, engine.view().participants().get(buyer).wallet().emeralds());
        assertEquals(5, engine.view().participants().get(buyer).wallet().coins(), "Coins are not touched");
        assertThrows(IllegalStateException.class, () -> engine.proposeAdminEmeralds(UUID.randomUUID(), round, buyer, 1, 199, 1),
                "A stale balance is refused");
        assertThrows(IllegalArgumentException.class, () -> engine.proposeAdminEmeralds(UUID.randomUUID(), round, buyer, 1, 200, -201));
        assertThrows(IllegalStateException.class, () -> engine.proposeAdminEmeralds(UUID.randomUUID(), round, human, 1, 0, 5),
                "Only monsters hold emeralds");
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

    @Test void aTotemTheTraderCanSellKeepsTheRescueOpen() {
        var engine = engine(1, camp(buyer, 0, holding(5, THRESHOLD)));
        apply(engine, lastHumanDies(engine));
        assertEquals(RoundPhase.RESCUE, engine.view().phase(), "Nobody holds a totem, yet the buyer can get one");
        assertNull(engine.view().result());
        // The buyer trades during the rescue and revives as any holder does.
        apply(engine, trade(engine, buyer));
        assertEquals(0, engine.view().traderTotemStock());
        apply(engine, engine.proposeRevival(UUID.randomUUID(), round, buyer, 1, 3));
        assertEquals(ParticipantRole.HUMAN_ACTIVE, engine.view().participants().get(buyer).role());
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
    }

    @Test void aBuyerOutOnASortieCountsToo() {
        var deployed = camp(buyer, 0, holding(5, 300));
        deployed = TestHunts.deployed(Participant.of(buyer, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.monsterDeploymentSequence = 3;
        }).withWallet(deployed.wallet()));
        assertTrue(TotemTrade.rescueInStock(RULES, 1, List.of(deployed)), "It can come back to the trader and buy");
    }

    @Test void withoutABuyerOrAStockTheRoundFailsAtOnce() {
        for (var setup : List.of(
                engine(1, camp(buyer, 0, holding(5, THRESHOLD - 1))),   // in stock, nobody holds enough emeralds
                engine(0, camp(buyer, 0, holding(5, THRESHOLD))))) {    // nothing in stock
            apply(setup, lastHumanDies(setup));
            assertEquals(RoundPhase.SETTLING, setup.view().phase());
            assertEquals(RoundResult.Kind.FAILED, setup.view().result().kind());
        }
        assertFalse(TotemTrade.rescueInStock(RULES, 1, List.of(Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 50;
            d.lifeSequence = 1;
        }).withWallet(holding(5, THRESHOLD)))), "Only a monster buys");
    }

    @Test void takingTheEmeraldsThatQualifyTheBuyerFailsTheRescueAtOnce() {
        var engine = engine(1, camp(buyer, 0, holding(5, THRESHOLD + 4)));
        apply(engine, lastHumanDies(engine));
        int life = engine.view().participants().get(buyer).lifeSequence();
        apply(engine, engine.proposeAdminCoins(UUID.randomUUID(), round, buyer, life, 5, -5));
        assertEquals(RoundPhase.RESCUE, engine.view().phase(), "Coins have nothing to do with the trader's totem");
        apply(engine, engine.proposeAdminEmeralds(UUID.randomUUID(), round, buyer, life, THRESHOLD + 4, -4));
        assertEquals(RoundPhase.RESCUE, engine.view().phase(), "The threshold is still held");
        apply(engine, engine.proposeAdminEmeralds(UUID.randomUUID(), round, buyer, life, THRESHOLD, -1));
        assertEquals(RoundPhase.SETTLING, engine.view().phase(), "Nobody can buy it any more");
        assertEquals(RoundResult.Kind.FAILED, engine.view().result().kind());
    }

    @Test void theRoundsEndEmptiesTheStock() {
        var engine = engine(2, camp(buyer, 0, holding(5, THRESHOLD)));
        apply(engine, trade(engine, buyer));
        assertEquals(1, engine.view().traderTotemStock());
        apply(engine, engine.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.FAILED, null, "test")));
        assertEquals(0, engine.view().traderTotemStock());
        assertTrue(TotemTrade.availability(engine.view(), buyer).obstacles().contains(TotemTrade.Obstacle.CLOSED));
    }
}
