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

/** Net spending at the witch and her totem trade (issue #110). */
class TotemTradeTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private final UUID round = UUID.randomUUID();
    private final UUID human = UUID.randomUUID();
    private final UUID buyer = UUID.randomUUID();
    private final UUID rival = UUID.randomUUID();
    private final MonotonicClock clock = () -> 0;

    private static void apply(RoundEngine engine, RoundTransition event) { assertTrue(engine.accept(event)); }

    private static MonsterWallet spent(int coins, int netSpent) {
        return new MonsterWallet(coins, true, Map.of(), Map.of(), Map.of(), List.of(), List.of(), 0, Map.of(), "", 0,
                CreeperTicket.NONE, 0, netSpent);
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

    // ---- Net spending ----

    @Test void purchasesAddTheirPriceAndRefundsTakeItBack() {
        var wallet = MonsterWallet.EMPTY.credit(200).chooseRole(RULES, MonsterRole.ZOMBIE);
        int egg = wallet.nextPrice(RULES, ShopOffer.ADULT_EGG);
        wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, egg);
        int second = wallet.nextPrice(RULES, ShopOffer.ADULT_EGG);
        wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, second);
        assertEquals(egg + second, wallet.netSpent());
        // Buying and returning again and again never climbs toward the trade.
        for (int i = 0; i < 5; i++) {
            wallet = wallet.chooseRole(RULES, MonsterRole.SKELETON);
            assertEquals(0, wallet.netSpent(), "A role change refunds the eggs");
            assertEquals(200, wallet.coins());
            wallet = wallet.chooseRole(RULES, MonsterRole.ZOMBIE)
                    .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, wallet.nextPrice(RULES, ShopOffer.ADULT_EGG));
            assertEquals(egg, wallet.netSpent());
        }
        // An unopened key is refunded at deployment.
        int key = wallet.nextPrice(RULES, ShopOffer.TRIAL_KEY);
        wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, key);
        assertEquals(egg + key, wallet.netSpent());
        assertEquals(egg, wallet.deploy(RULES, MonsterRole.ZOMBIE).netSpent());
    }

    @Test void theCreeperBoothCountsWhileGiftsIncomeAndAdministratorsDoNot() {
        var wallet = MonsterWallet.EMPTY.credit(100).chooseRole(RULES, MonsterRole.CREEPER).unlockCreeper(35);
        assertEquals(35, wallet.netSpent());
        wallet = wallet.chargeCreeper(40);
        assertEquals(75, wallet.netSpent());
        assertEquals(75, wallet.spendCoins(10).netSpent(), "Dropped or taken coins are not spending");
        assertEquals(75, wallet.credit(50).netSpent(), "Income is not spending");
        assertEquals(75, wallet.struckByLightning().useCreeperTicket().endSortie().netSpent());
    }

    // ---- Progress across lives ----

    @Test void aRevivalKeepsTheProgressWhileTheWalletGoes() {
        var monster = camp(buyer, 1, spent(10, 120)).withWitch(WitchRecord.NONE.withSpent(50));
        assertEquals(170, monster.totemSpending());
        var revived = monster.revive();
        assertEquals(MonsterWallet.EMPTY, revived.wallet(), "Coins and goods still never outlive the monster");
        assertEquals(170, revived.witch().spent());
        assertEquals(170, revived.totemSpending());
        // The next monster life spends on top of what the earlier ones did.
        var again = revived.withWallet(spent(10, 30));
        assertEquals(200, again.totemSpending());
    }

    @Test void aRefundInALaterLifeOnlyTakesBackThatLifesSpending() {
        var wallet = MonsterWallet.EMPTY.credit(200).chooseRole(RULES, MonsterRole.ZOMBIE);
        wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, wallet.nextPrice(RULES, ShopOffer.ADULT_EGG));
        var monster = camp(buyer, 0, wallet).withWitch(WitchRecord.NONE.withSpent(200));
        assertTrue(monster.totemSpending() > 200);
        var refunded = monster.withWallet(monster.wallet().chooseRole(RULES, MonsterRole.SKELETON));
        assertEquals(200, refunded.totemSpending(), "Returning this life's eggs leaves the earlier lives' spending alone");
    }

    @Test void aTotemWonAnyOtherWayRevivesWithTheProgressKept() {
        // Its charge came from a kill: the altar takes it, and the witch still remembers what it spent.
        var engine = engine(1, camp(buyer, 1, spent(5, 120)).withWitch(WitchRecord.NONE.withSpent(100)));
        apply(engine, engine.proposeRevival(UUID.randomUUID(), round, buyer, 1, 3));
        var revived = engine.view().participants().get(buyer);
        assertEquals(ParticipantRole.HUMAN_ACTIVE, revived.role());
        assertEquals(220, revived.totemSpending());
        assertEquals(1, engine.view().witchTotemStock(), "Nothing was bought");
    }

    @Test void earlierLivesCountTowardTheTradeAndTheRescue() {
        var engine = engine(1, camp(buyer, 0, spent(5, 10)).withWitch(WitchRecord.NONE.withSpent(240)));
        assertTrue(TotemTrade.availability(engine.view(), buyer).available(), "240 banked and 10 now make 250");
        assertTrue(TotemTrade.rescueInStock(RULES, 1, engine.view().participants().values()));
        var short1 = engine(1, camp(buyer, 0, spent(5, 9)).withWitch(WitchRecord.NONE.withSpent(240)));
        assertEquals(1, TotemTrade.availability(short1.view(), buyer).spentShort());
    }

    @Test void aNewRoundRemembersNoSpending() {
        UUID next = UUID.randomUUID();
        var engine = RoundEngine.create(next, 2, 7, RULES, clock);
        apply(engine, engine.proposeWorldReady(UUID.randomUUID()));
        apply(engine, engine.proposeAssembly(UUID.randomUUID(), next, buyer, "Monster", null, true));
        assertEquals(0, engine.view().participants().get(buyer).totemSpending());
        assertEquals(WitchRecord.NONE, engine.view().participants().get(buyer).witch());
    }

    @Test void villagerLevelsFollowTheVanillaThresholds() {
        int[][] cases = {{0, 1}, {9, 1}, {10, 2}, {69, 2}, {70, 3}, {149, 3}, {150, 4}, {249, 4}, {250, 5}, {10_000, 5}};
        for (var c : cases) assertEquals(c[1], TotemTrade.villagerLevel(c[0]), String.valueOf(c[0]));
        assertEquals(5, TotemTrade.villagerLevel(TotemTrade.SPENT_THRESHOLD));
        assertThrows(IllegalArgumentException.class, () -> TotemTrade.villagerLevel(-1));
    }

    // ---- The trade ----

    @Test void aMonsterThatSpentEnoughBuysTheWitchsTotemForOneCoin() {
        var engine = engine(1, camp(buyer, 0, spent(5, 250)));
        assertTrue(TotemTrade.availability(engine.view(), buyer).available());
        long total = TotemLedger.total(engine.view());
        var trade = trade(engine, buyer);
        assertEquals("TOTEM_TRADE", trade.eventType());
        apply(engine, trade);
        var after = engine.view().participants().get(buyer);
        assertEquals(4, after.wallet().coins());
        assertEquals(0, after.totemSpending(), "The trade uses up the progress, its own coin included");
        assertEquals(1, after.revivalCharges());
        assertTrue(after.revivalEntitled(), "It now revives at the altar as any holder does");
        assertEquals(0, engine.view().witchTotemStock());
        assertEquals(total, TotemLedger.total(engine.view()));
        assertEquals(Set.of(TotemTrade.Obstacle.HOLDS_TOTEM, TotemTrade.Obstacle.SPENT_SHORT, TotemTrade.Obstacle.OUT_OF_STOCK),
                TotemTrade.availability(engine.view(), buyer).obstacles());
        assertEquals(TotemTrade.SPENT_THRESHOLD, TotemTrade.availability(engine.view(), buyer).spentShort(), "The next totem asks the whole sum again");
        apply(engine, engine.proposeRevival(UUID.randomUUID(), round, buyer, 1, 3));
        assertEquals(ParticipantRole.HUMAN_ACTIVE, engine.view().participants().get(buyer).role());
        assertEquals(0, engine.view().participants().get(buyer).totemSpending(), "Nothing is carried into the next life");
    }

    @Test void theTradeAlsoUsesUpWhatEarlierLivesSpent() {
        var engine = engine(1, camp(buyer, 0, spent(5, 60)).withWitch(WitchRecord.NONE.withGuideSeen().withSpent(300)));
        apply(engine, trade(engine, buyer));
        var after = engine.view().participants().get(buyer);
        assertEquals(0, after.totemSpending());
        assertEquals(0, after.witch().spent());
        assertTrue(after.witch().guideSeen(), "The rest of what the witch remembers stays");
        // Revival supplies bought after the trade are spending again, and go with the revival into the next monster life.
        var supplies = after.withWallet(after.wallet().credit(20));
        int bread = supplies.wallet().nextPrice(RULES, ShopOffer.BREAD);
        supplies = supplies.withWallet(supplies.wallet().buy(RULES, MonsterRole.ZOMBIE, ShopOffer.BREAD, bread));
        assertEquals(bread, supplies.revive().totemSpending());
    }

    @Test void tooLittleSpendingIsRefusedBeforeAnEmptyStock() {
        var engine = engine(1, camp(buyer, 0, spent(5, 249)));
        assertEquals(Refusal.TOTEM_SPENT_SHORT, refusal(() -> trade(engine, buyer)));
        var availability = TotemTrade.availability(engine.view(), buyer);
        assertEquals(Set.of(TotemTrade.Obstacle.SPENT_SHORT), availability.obstacles());
        assertEquals(1, availability.spentShort());

        var empty = engine(0, camp(buyer, 0, spent(5, 10)));
        assertEquals(Refusal.TOTEM_SPENT_SHORT, refusal(() -> trade(empty, buyer)), "Both hold: spending is told first");
        var both = TotemTrade.availability(empty.view(), buyer);
        assertEquals(Set.of(TotemTrade.Obstacle.SPENT_SHORT, TotemTrade.Obstacle.OUT_OF_STOCK), both.obstacles());
        assertEquals(240, both.spentShort());
        assertFalse(empty.pending());
    }

    @Test void anEmptyStockACoinlessBuyerAndAHolderAreRefused() {
        var empty = engine(0, camp(buyer, 0, spent(5, 250)));
        assertEquals(Refusal.TOTEM_OUT_OF_STOCK, refusal(() -> trade(empty, buyer)));
        assertEquals(Set.of(TotemTrade.Obstacle.OUT_OF_STOCK), TotemTrade.availability(empty.view(), buyer).obstacles());

        var broke = engine(1, camp(buyer, 0, spent(0, 250)));
        assertEquals(Refusal.NOT_ENOUGH_COINS, refusal(() -> trade(broke, buyer)));
        assertEquals(Set.of(TotemTrade.Obstacle.NOT_ENOUGH_COINS), TotemTrade.availability(broke.view(), buyer).obstacles());

        var holder = engine(1, camp(buyer, 1, spent(5, 250)));
        assertEquals(Refusal.REVIVAL_FIRST, refusal(() -> trade(holder, buyer)));
        assertEquals(1, holder.view().witchTotemStock());
    }

    @Test void twoQualifiedMonstersRaceForOneTotemAndOnlyOneGetsIt() {
        var engine = engine(1, camp(buyer, 0, spent(5, 250)), camp(rival, 0, spent(5, 400)));
        long total = TotemLedger.total(engine.view());
        var first = trade(engine, buyer);
        assertThrows(IllegalStateException.class, () -> trade(engine, rival), "The first trade is being written");
        apply(engine, first);
        assertEquals(Refusal.TOTEM_OUT_OF_STOCK, refusal(() -> trade(engine, rival)));
        assertEquals(1, engine.view().participants().get(buyer).revivalCharges());
        assertEquals(0, engine.view().participants().get(rival).revivalCharges());
        assertEquals(5, engine.view().participants().get(rival).wallet().coins());
        assertEquals(total, TotemLedger.total(engine.view()));
    }

    @Test void staleBodiesAndHumansCannotTrade() {
        var engine = engine(1, camp(buyer, 0, spent(5, 250)));
        assertThrows(IllegalStateException.class, () -> engine.proposeTotemTrade(UUID.randomUUID(), UUID.randomUUID(), buyer, 1, 3));
        assertThrows(IllegalStateException.class, () -> engine.proposeTotemTrade(UUID.randomUUID(), round, buyer, 2, 3));
        assertThrows(IllegalStateException.class, () -> engine.proposeTotemTrade(UUID.randomUUID(), round, buyer, 1, 4));
        assertThrows(IllegalStateException.class, () -> engine.proposeTotemTrade(UUID.randomUUID(), round, human, 1, 0));
        assertEquals(Set.of(TotemTrade.Obstacle.NOT_IN_CAMP), TotemTrade.availability(engine.view(), human).obstacles());
        assertEquals(1, engine.view().witchTotemStock());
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
        var engine = engine(1, camp(buyer, 0, spent(5, 250)));
        apply(engine, lastHumanDies(engine));
        assertEquals(RoundPhase.RESCUE, engine.view().phase(), "Nobody holds a totem, yet the buyer can get one");
        assertNull(engine.view().result());
        // The buyer trades during the rescue and revives as any holder does.
        apply(engine, trade(engine, buyer));
        assertEquals(0, engine.view().witchTotemStock());
        apply(engine, engine.proposeRevival(UUID.randomUUID(), round, buyer, 1, 3));
        assertEquals(ParticipantRole.HUMAN_ACTIVE, engine.view().participants().get(buyer).role());
        assertEquals(RoundPhase.RUNNING, engine.view().phase());
    }

    @Test void aBuyerOutOnASortieCountsToo() {
        var deployed = camp(buyer, 0, spent(5, 300));
        deployed = TestHunts.deployed(Participant.of(buyer, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.monsterDeploymentSequence = 3;
        }).withWallet(deployed.wallet()));
        assertTrue(TotemTrade.rescueInStock(RULES, 1, List.of(deployed)), "It can come back to the witch and buy");
    }

    @Test void withoutABuyerOrAStockTheRoundFailsAtOnce() {
        for (var setup : List.of(
                engine(1, camp(buyer, 0, spent(5, 249))),   // in stock, nobody spent enough
                engine(1, camp(buyer, 0, spent(0, 250))),   // spent enough, no coin left
                engine(0, camp(buyer, 0, spent(5, 250))))) { // nothing in stock
            apply(setup, lastHumanDies(setup));
            assertEquals(RoundPhase.SETTLING, setup.view().phase());
            assertEquals(RoundResult.Kind.FAILED, setup.view().result().kind());
        }
        assertFalse(TotemTrade.rescueInStock(RULES, 1, List.of(Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 50;
            d.lifeSequence = 1;
        }).withWallet(spent(5, 250)))), "Only a monster buys");
    }

    @Test void takingTheCoinsTheBuyerWouldPayWithFailsTheRescueAtOnce() {
        var engine = engine(1, camp(buyer, 0, spent(5, 250)));
        apply(engine, lastHumanDies(engine));
        int life = engine.view().participants().get(buyer).lifeSequence();
        apply(engine, engine.proposeAdminCoins(UUID.randomUUID(), round, buyer, life, 5, -4));
        assertEquals(RoundPhase.RESCUE, engine.view().phase(), "One coin still buys the witch's totem");
        apply(engine, engine.proposeAdminCoins(UUID.randomUUID(), round, buyer, life, 1, -1));
        assertEquals(RoundPhase.SETTLING, engine.view().phase(), "Nobody can buy it any more");
        assertEquals(RoundResult.Kind.FAILED, engine.view().result().kind());
    }

    @Test void theRoundsEndEmptiesTheStock() {
        var engine = engine(2, camp(buyer, 0, spent(5, 250)));
        apply(engine, trade(engine, buyer));
        assertEquals(1, engine.view().witchTotemStock());
        apply(engine, engine.proposeFinish(UUID.randomUUID(), new RoundResult(RoundResult.Kind.FAILED, null, "test")));
        assertEquals(0, engine.view().witchTotemStock());
        assertTrue(TotemTrade.availability(engine.view(), buyer).obstacles().contains(TotemTrade.Obstacle.CLOSED));
    }
}
