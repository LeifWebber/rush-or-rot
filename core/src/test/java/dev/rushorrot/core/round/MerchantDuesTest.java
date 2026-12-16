package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What the camp's merchants owe a monster, and how it is claimed (docs/plan/复生补给解锁与商人对话.md 4). */
class MerchantDuesTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private final UUID round = UUID.randomUUID();
    private final UUID human = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final MonotonicClock clock = () -> 0;

    private static void apply(RoundEngine engine, RoundTransition event) { assertTrue(engine.accept(event)); }

    private static Refusal refusal(Runnable action) {
        return assertThrows(Refusal.Exception.class, action::run).refusal();
    }

    private Participant humanLife(UUID id, int charges) {
        return Participant.of(id, "Human" + id.toString().substring(0, 4), d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1; d.revivalCharges = charges;
        });
    }

    /** {@link #human} with {@code charges}, and {@link #other} who keeps the round running. */
    private RoundEngine engine(int charges) {
        var players = new LinkedHashMap<UUID, Participant>();
        players.put(human, humanLife(human, charges));
        players.put(other, humanLife(other, 0));
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, RULES, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), clock);
        for (var p : players.values()) apply(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        return engine;
    }

    /** {@link #human} dies into the camp, online again. */
    private RoundEngine dead(int charges) {
        var engine = engine(charges);
        apply(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(new RoundDeath(human, 1, 0, Optional.empty())), null));
        return engine;
    }

    private Participant player(RoundEngine engine) { return engine.view().participants().get(human); }

    private RoundTransition claim(RoundEngine engine, Claim claim) {
        return engine.proposeMerchantClaim(UUID.randomUUID(), round, human, 1, 0, claim);
    }

    @Test void aDeathOwesTheFundAndTheEmeraldsButPaysNothing() {
        var engine = dead(0);
        var wallet = player(engine).wallet();
        assertEquals(0, wallet.coins());
        assertEquals(0, wallet.emeralds());
        assertEquals(new MonsterWallet.Dues(1, 8, 28, 0, 0), wallet.dues());
        int[] coins = {8, 32, 52, 68, 80}, emeralds = {28, 60, 88, 108, 128};
        for (int stars = 1; stars <= 5; stars++) {
            assertEquals(coins[stars - 1], MonsterCoins.starter(RULES, stars));
            assertEquals(emeralds[stars - 1], Emeralds.starter(RULES, stars));
        }
    }

    @Test void dyingWithATotemOwesNoFundButMoreEmeraldsWhenItsBelongingsAreLost() {
        var wallet = player(dead(1)).wallet();
        // The totem alone lifts the one-star human to three (docs/plan/命运图腾与下界要塞.md 2), and it dies at three.
        assertEquals(new MonsterWallet.Dues(3, 0, 88 + 52, 0, 0), wallet.dues(), "docs/plan/持图腾阵亡的绿宝石补偿.md");
        assertEquals(0, wallet.coins(), "No coins: the emeralds stand in for the fund");
        int[] refit = {8, 32, 52, 68, 80};
        for (int stars = 1; stars <= 5; stars++) assertEquals(refit[stars - 1], Emeralds.refit(RULES, stars));
    }

    @Test void eachDueIsClaimedOnceFromTheMerchantWhoOwesIt() {
        var engine = dead(0);
        var fund = claim(engine, Claim.STARTER_FUND);
        assertEquals("MERCHANT_CLAIM_STARTER_FUND", fund.eventType());
        apply(engine, fund);
        assertEquals(8, player(engine).wallet().coins());
        assertEquals(0, Participant.starterFundSettled(fund.before().participants().get(human), player(engine)),
                "A claim is not the fund settling by itself");
        assertEquals(Refusal.NOTHING_TO_CLAIM, refusal(() -> claim(engine, Claim.STARTER_FUND)));
        apply(engine, claim(engine, Claim.DEATH_EMERALDS));
        assertEquals(28, player(engine).wallet().emeralds());
        assertEquals(new MonsterWallet.Dues(1, 0, 0, 0, 0), player(engine).wallet().dues());
        assertEquals(Refusal.NOTHING_TO_CLAIM, refusal(() -> claim(engine, Claim.DEATH_EMERALDS)));
        assertThrows(IllegalStateException.class, () -> claim(engine, Claim.REBATE), "The rebate waits for a totem");
        assertThrows(IllegalStateException.class, () -> engine.proposeMerchantClaim(UUID.randomUUID(), round, other, 1, 0,
                Claim.STARTER_FUND), "A human claims nothing");
        assertThrows(IllegalStateException.class, () -> engine.proposeMerchantClaim(UUID.randomUUID(), round, human, 2, 0,
                Claim.STARTER_FUND), "A stale life claims nothing");
    }

    @Test void aTotemSettlesTheFundStillOwedInTheSameChange() {
        var engine = dead(0);
        var before = player(engine);
        var grant = engine.proposeAdminGrantRevival(UUID.randomUUID(), round, human, 1, 0, 1);
        apply(engine, grant);
        var after = player(engine);
        assertEquals(8, after.wallet().coins());
        assertEquals(0, after.wallet().dues().starterCoins());
        assertEquals(28, after.wallet().dues().starterEmeralds(), "The trader's emeralds still wait");
        assertEquals(8, Participant.starterFundSettled(before, after));
        assertEquals(8, Participant.starterFundSettled(grant.before().participants().get(human), grant.after().participants().get(human)));
        assertEquals(Refusal.NOTHING_TO_CLAIM, refusal(() -> claim(engine, Claim.STARTER_FUND)));
        // Every path to a totem goes through the participant, whatever adds the charge.
        var owed = Participant.of(human, "M", d -> {
            d.role = ParticipantRole.MONSTER_DEPLOYED; d.lifeSequence = 1; d.joinedAtChallengeNanos = 0;
            d.wallet = MonsterWallet.EMPTY.becameMonster(5, 80, 128); d.sortie = Sortie.onto(other);
        });
        var killed = owed.addRevivalCharges(1);
        assertEquals(80, killed.wallet().coins());
        assertEquals(80, Participant.starterFundSettled(owed, killed));
        assertEquals(0, Participant.starterFundSettled(owed, owed.withWallet(owed.wallet().credit(3))), "No totem, nothing settled");
    }

    @Test void aRevivalVoidsEverythingOwed() {
        var engine = dead(0);
        apply(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, human, 1, 0, 1));
        assertEquals(28, player(engine).wallet().dues().starterEmeralds());
        apply(engine, engine.proposeRevival(UUID.randomUUID(), round, human, 1, 0));
        assertEquals(MonsterWallet.EMPTY, player(engine).wallet(), "Owed emeralds go with the coins and the emeralds");
        assertEquals(MonsterWallet.Dues.NONE, player(engine).wallet().dues());
    }

    @Test void theRebateDropsTheOddCoinAndIsClaimedInParts() {
        var wallet = MonsterWallet.EMPTY.credit(100).chooseRole().unlockCreeper(7);
        assertEquals(3, wallet.dues().rebate(), "Seven coins earn three emeralds");
        wallet = wallet.claim(Claim.REBATE);
        assertEquals(3, wallet.emeralds());
        assertEquals(0, wallet.dues().rebate());
        wallet = wallet.chargeCreeper(1);
        assertEquals(1, wallet.dues().rebate(), "The odd coin counts once another joins it");
        wallet = wallet.claim(Claim.REBATE);
        assertEquals(4, wallet.emeralds());
        assertEquals(new MonsterWallet.Dues(0, 0, 0, 8, 4), wallet.dues());
        var empty = wallet;
        assertEquals(Refusal.NOTHING_TO_CLAIM, refusal(() -> empty.claim(Claim.REBATE)));
        assertThrows(IllegalArgumentException.class, () -> new MonsterWallet.Dues(0, 0, 0, 8, 5), "No more than earned");
        assertThrows(IllegalArgumentException.class, () -> new MonsterWallet.Dues(0, 8, 0, 0, 0), "Owed money names its stars");
        assertThrows(IllegalArgumentException.class, () -> new MonsterWallet.Dues(6, 8, 0, 0, 0));
    }

    @Test void theRebateIsClaimedOnlyWithATotem() {
        var engine = dead(0);
        apply(engine, claim(engine, Claim.STARTER_FUND));
        apply(engine, engine.proposeMonsterRole(UUID.randomUUID(), round, human, 1, 0, MonsterRole.ZOMBIE));
        apply(engine, engine.proposeShopPurchase(UUID.randomUUID(), round, human, 1, 0, ShopOffer.ADULT_EGG, 8));
        assertEquals(4, player(engine).wallet().dues().rebate());
        assertThrows(IllegalStateException.class, () -> claim(engine, Claim.REBATE));
        apply(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, human, 1, 0, 1));
        apply(engine, claim(engine, Claim.REBATE));
        assertEquals(4, player(engine).wallet().emeralds());
        assertEquals(Refusal.NOTHING_TO_CLAIM, refusal(() -> claim(engine, Claim.REBATE)));
    }

    @Test void aTotemHolderExchangesTwoCoinsForAnEmerald() {
        var engine = dead(0);
        assertThrows(IllegalStateException.class, () -> engine.proposeEmeraldExchange(UUID.randomUUID(), round, human, 1, 0, 1),
                "Only for a totem holder");
        apply(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, human, 1, 0, 1));
        apply(engine, engine.proposeAdminCoins(UUID.randomUUID(), round, human, 1, 8, -3));
        var exchange = engine.proposeEmeraldExchange(UUID.randomUUID(), round, human, 1, 0, 2);
        assertEquals("EMERALD_EXCHANGE", exchange.eventType());
        apply(engine, exchange);
        var wallet = player(engine).wallet();
        assertEquals(1, wallet.coins(), "The odd coin is left");
        assertEquals(2, wallet.emeralds());
        assertEquals(0, wallet.dues().spent(), "No spending, so no rebate");
        assertEquals(0, player(engine).merchant().totemSpend());
        assertEquals(Refusal.NOT_ENOUGH_COINS, refusal(() -> engine.proposeEmeraldExchange(UUID.randomUUID(), round, human, 1, 0, 1)));
        assertThrows(IllegalArgumentException.class, () -> MonsterWallet.EMPTY.credit(10).exchange(0));
    }

    @Test void memosAreRecordedOnceEach() {
        var record = MerchantRecord.NONE;
        for (var memo : MerchantRecord.Memo.values()) {
            assertFalse(record.seen(memo));
            record = record.with(memo);
            assertTrue(record.seen(memo));
        }
        assertEquals(new MerchantRecord(true, true, true, 0, 0, Map.of(), false), record);
        assertEquals(Integer.MAX_VALUE, MerchantRecord.NONE.spent(Integer.MAX_VALUE).spent(5).totemSpend(), "Saturates");
        assertEquals(0, MerchantRecord.NONE.spent(300).totemBought().totemSpend());
    }
}
