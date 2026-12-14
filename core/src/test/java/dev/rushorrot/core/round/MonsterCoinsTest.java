package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.DamagePort.AttackKind;
import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.combat.CombatActor;
import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MonsterCoinsTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private final UUID round = UUID.randomUUID();
    private final UUID human = UUID.randomUUID();
    private final UUID monster = UUID.randomUUID();
    private final MonotonicClock clock = () -> 0;

    @Test
    void campBagsCoinsAboveTheHighestPriceAndKeepEnoughLooseForAnyTrade() {
        assertEquals(0, MonsterCoins.bags(0));
        assertEquals(0, MonsterCoins.bags(MonsterCoins.MAX_PRICE));
        assertEquals(0, MonsterCoins.bags(MonsterCoins.MAX_PRICE + MonsterCoins.COINS_PER_BAG - 1));
        assertEquals(1, MonsterCoins.bags(MonsterCoins.MAX_PRICE + MonsterCoins.COINS_PER_BAG));
        assertEquals(20, MonsterCoins.bags(335));
        for (int coins = 0; coins < 2000; coins++) {
            int loose = coins - MonsterCoins.bags(coins) * MonsterCoins.COINS_PER_BAG;
            assertTrue(loose >= Math.min(coins, MonsterCoins.MAX_PRICE) && loose < MonsterCoins.MAX_PRICE + MonsterCoins.COINS_PER_BAG,
                    coins + " coins leave " + loose + " loose");
        }
    }

    private static MonsterWallet chosen(int coins) {
        return MonsterWallet.EMPTY.credit(coins).chooseRole();
    }

    @Test void campCoinTransfersPreserveOrdersAndAllowGiftsBeforeRevival() {
        var wallet = chosen(90).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3);
        var engine = engine(humanParticipant(), deployedMonster().withWallet(wallet));
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3));
        accept(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, monster, 1, 0, 1));
        var before = engine.view().participants().get(monster);
        accept(engine, engine.proposeMonsterCoinDrop(UUID.randomUUID(), round, monster, 1, 3, 64));
        var dropped = engine.view().participants().get(monster);
        assertEquals(before.wallet().spendCoins(64), dropped.wallet());
        assertEquals(1, dropped.revivalCharges(), "Coin transfers do not consume revival charges");
        accept(engine, engine.proposeMonsterCoinPickup(UUID.randomUUID(), round, monster, 1, 3, 64));
        assertEquals(before.wallet(), engine.view().participants().get(monster).wallet());
    }

    @Test void coinTransfersRejectOverdrawStaleBodiesHumansDeployedMonstersAndOverflow() {
        var engine = engine(humanParticipant(), deployedMonster().withWallet(chosen(10)));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterCoinDrop(UUID.randomUUID(), round, monster, 1, 3, 1));
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3));
        assertThrows(IllegalArgumentException.class, () -> engine.proposeMonsterCoinDrop(UUID.randomUUID(), round, monster, 1, 3, 11));
        assertThrows(IllegalArgumentException.class, () -> engine.proposeMonsterCoinDrop(UUID.randomUUID(), round, monster, 1, 3, 0));
        assertThrows(IllegalArgumentException.class, () -> engine.proposeMonsterCoinPickup(UUID.randomUUID(), round, monster, 1, 3, -1));
        assertThrows(IllegalArgumentException.class, () -> engine.proposeMonsterCoinPickup(UUID.randomUUID(), round, monster, 1, 3, Integer.MAX_VALUE));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterCoinDrop(UUID.randomUUID(), UUID.randomUUID(), monster, 1, 3, 1));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterCoinDrop(UUID.randomUUID(), round, monster, 2, 3, 1));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterCoinPickup(UUID.randomUUID(), round, monster, 1, 4, 1));
        assertThrows(IllegalStateException.class, () -> engine.proposeMonsterCoinPickup(UUID.randomUUID(), round, human, 1, 0, 1));
        assertEquals(10, engine.view().participants().get(monster).wallet().coins());
        assertFalse(engine.pending());
    }

    @Test void pricesDoubleWithinOneSortieAndStopAtTheLimit() {
        var wallet = chosen(100);
        for (int price : new int[] {8, 16, 32}) {
            assertEquals(price, wallet.nextPrice(RULES, ShopOffer.ADULT_EGG));
            wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, price);
        }
        assertEquals(44, wallet.coins());
        assertEquals(3, wallet.ordered(ShopOffer.ADULT_EGG));
        assertTrue(wallet.soldOut(RULES, ShopOffer.ADULT_EGG));
        var full = wallet;
        assertThrows(IllegalStateException.class, () -> full.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, 64));
        // The next sortie window starts again from the base price.
        var next = wallet.deploy(RULES, MonsterRole.ZOMBIE).endSortie();
        assertEquals(8, next.nextPrice(RULES, ShopOffer.ADULT_EGG));
    }

    @Test void vaultKeysKeepOnePriceUpToAStack() {
        var wallet = chosen(500);
        assertEquals(RulesConfig.MAX_KEY_LIMIT, MonsterCoins.limit(RULES, ShopOffer.TRIAL_KEY));
        assertEquals(RulesConfig.MAX_KEY_LIMIT, MonsterCoins.limit(RULES, ShopOffer.OMINOUS_KEY));
        for (int i = 0; i < RulesConfig.MAX_KEY_LIMIT; i++) {
            assertEquals(3, wallet.nextPrice(RULES, ShopOffer.TRIAL_KEY));
            wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3);
        }
        assertTrue(wallet.soldOut(RULES, ShopOffer.TRIAL_KEY));
        assertEquals(500 - 3 * RulesConfig.MAX_KEY_LIMIT, wallet.coins());
        for (int i = 0; i < 3; i++) wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.OMINOUS_KEY, 8);
        assertEquals(8, wallet.nextPrice(RULES, ShopOffer.OMINOUS_KEY));
        assertEquals(3 * RulesConfig.MAX_KEY_LIMIT + 3 * 8, MonsterCoins.paid(RULES, ShopOffer.TRIAL_KEY,
                RulesConfig.MAX_KEY_LIMIT, RulesConfig.MAX_KEY_LIMIT)
                + MonsterCoins.paid(RULES, ShopOffer.OMINOUS_KEY, 3, 3));
    }

    @Test void onlyFlatPricedKeysMayBeBoughtBeyondTheDoublingLadderCap() {
        var keys = new TreeMap<>(RULES.combatValues());
        keys.put("coin.limit.ominousKey", (double) RulesConfig.MAX_KEY_LIMIT);
        assertDoesNotThrow(() -> rules(keys));
        keys.put("coin.limit.ominousKey", (double) RulesConfig.MAX_KEY_LIMIT + 1);
        var error = assertThrows(IllegalArgumentException.class, () -> rules(keys));
        assertTrue(error.getMessage().contains("钥匙限购不能超过 64"), error.getMessage());
        var eggs = new TreeMap<>(RULES.combatValues());
        eggs.put("coin.limit.adultEgg", 9.0);
        assertThrows(IllegalArgumentException.class, () -> rules(eggs));
    }

    @Test void purchasesRequireAChosenRoleASellableOfferTheShownPriceAndEnoughCoins() {
        var unchosen = MonsterWallet.EMPTY.credit(50);
        assertThrows(IllegalStateException.class, () -> unchosen.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, 8));
        var wallet = chosen(5);
        assertThrows(IllegalStateException.class, () -> wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, 8));
        assertThrows(IllegalStateException.class, () -> chosen(50).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.POISON, 8));
        assertThrows(IllegalStateException.class, () -> chosen(50).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, 16));
    }

    @Test void changingRoleRefundsNothingAndKeepsWhatOnlyTheFormerRoleCarries() {
        var wallet = chosen(100)
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, 8)
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, 16)
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.SWIFTNESS, 10)
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3);
        var skeleton = wallet.chooseRole();
        assertEquals(100 - 8 - 16 - 10 - 3, skeleton.coins(), "nothing is refunded");
        assertEquals(wallet.emeralds(), skeleton.emeralds());
        assertEquals(wallet.order(), skeleton.order(), "the zombie's eggs wait in the camp");
        assertEquals(wallet.bought(), skeleton.bought());
        var creeper = skeleton.chooseRole();
        assertEquals(skeleton.coins(), creeper.coins());
        assertEquals(wallet.order(), creeper.order());
        assertEquals(3, creeper.nextPrice(RULES, ShopOffer.TRIAL_KEY));
        assertEquals(32, creeper.nextPrice(RULES, ShopOffer.ADULT_EGG), "the eggs still count toward their price");

        var asSkeleton = skeleton.deploy(RULES, MonsterRole.SKELETON);
        assertEquals(1, asSkeleton.carried(ShopOffer.SWIFTNESS));
        assertEquals(0, asSkeleton.carried(ShopOffer.ADULT_EGG), "a skeleton never takes the zombie's eggs");
        assertEquals(2, asSkeleton.ordered(ShopOffer.ADULT_EGG));
        assertEquals(1, asSkeleton.ordered(ShopOffer.TRIAL_KEY));
        var back = asSkeleton.endSortie().chooseRole();
        assertEquals(2, back.bought(ShopOffer.ADULT_EGG), "another role's sortie leaves the waiting eggs' count alone");
        assertEquals(0, back.bought(ShopOffer.SWIFTNESS), "the potion the skeleton carried is used up");
        var asZombie = back.deploy(RULES, MonsterRole.ZOMBIE);
        assertEquals(2, asZombie.carried(ShopOffer.ADULT_EGG), "choosing the zombie again brings its eggs along");
        assertEquals(1, asZombie.ordered(ShopOffer.TRIAL_KEY));
        assertEquals(skeleton.coins(), asZombie.coins());
    }

    @Test void openedArmourIsUnwornUntilPutOnAndTakingItOffLeavesTheSlotBare() {
        var wallet = chosen(200)
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3)
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3)
                .openVault(RULES, ShopOffer.TRIAL_KEY, MonsterWallet.GearSlot.HEAD, Set.of(MonsterRole.ZOMBIE), "iron")
                .openVault(RULES, ShopOffer.TRIAL_KEY, MonsterWallet.GearSlot.HEAD, Set.of(MonsterRole.ZOMBIE), "gold");
        assertTrue(wallet.gear().stream().noneMatch(MonsterWallet.GearPiece::worn), "nothing is put on for the monster");
        var iron = wallet.wearGear(0);
        assertEquals(List.of(true, false), worn(iron.gear()));
        assertEquals(wallet.nextGearSerial(), iron.nextGearSerial(), "wearing keeps every serial");
        var gold = iron.moveGear(1, MonsterWallet.GearMove.WEAR);
        assertEquals(List.of(false, true), worn(gold.gear()), "putting one on takes the other of its slot off");
        var deployed = gold.deploy(RULES, MonsterRole.ZOMBIE);
        assertEquals(List.of(false, true), worn(deployed.activeGear()));
        assertEquals(worn(gold.gear()), worn(deployed.cancelDeploy(RULES).gear()), "a cancelled deployment keeps the choice");
        var bare = gold.unwearGear(1);
        assertEquals(List.of(false, false), worn(bare.gear()), "a piece taken off leaves the slot bare");
        assertEquals(List.of(false, false), worn(bare.deploy(RULES, MonsterRole.ZOMBIE).activeGear()));
        assertThrows(IllegalStateException.class, () -> wallet.wearGear(9));
        var sword = chosen(10).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3)
                .openVault(RULES, ShopOffer.TRIAL_KEY, MonsterWallet.GearSlot.MAINHAND, Set.of(MonsterRole.ZOMBIE), "sword");
        assertThrows(IllegalArgumentException.class, () -> sword.wearGear(0));
    }

    private static List<Boolean> worn(List<MonsterWallet.GearPiece> gear) {
        return gear.stream().map(MonsterWallet.GearPiece::worn).toList();
    }

    @Test void deploymentFreezesTheKitKeepsUnopenedKeysAndCancellationRestoresIt() {
        var wallet = chosen(200)
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.BABY_EGG, 20)
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3)
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3)
                .openVault(RULES, ShopOffer.TRIAL_KEY, MonsterWallet.GearSlot.HEAD, Set.of(MonsterRole.ZOMBIE, MonsterRole.SKELETON), "helmet")
                .openVault(RULES, ShopOffer.TRIAL_KEY, MonsterWallet.GearSlot.MAINHAND, Set.of(MonsterRole.SKELETON), "bow");
        assertEquals(200 - 20 - 3 - 3, wallet.coins());
        wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.OMINOUS_KEY, 8)
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.OMINOUS_KEY, 8);
        var deployed = wallet.deploy(RULES, MonsterRole.ZOMBIE);
        assertEquals(158, deployed.coins(), "unopened keys are not refunded");
        assertEquals(wallet.emeralds(), deployed.emeralds());
        assertEquals(2, deployed.ordered(ShopOffer.OMINOUS_KEY), "unopened keys wait in the camp");
        assertEquals(0, deployed.carried(ShopOffer.OMINOUS_KEY));
        assertEquals(1, deployed.carried(ShopOffer.BABY_EGG));
        assertEquals(List.of("helmet"), deployed.activeGear().stream().map(MonsterWallet.GearPiece::item).toList());
        assertEquals(List.of("bow"), deployed.gear().stream().map(MonsterWallet.GearPiece::item).toList());
        var cancelled = deployed.cancelDeploy(RULES);
        assertEquals(1, cancelled.ordered(ShopOffer.BABY_EGG));
        assertEquals(2, cancelled.ordered(ShopOffer.OMINOUS_KEY));
        assertEquals(List.of("helmet", "bow"), cancelled.gear().stream().map(MonsterWallet.GearPiece::item).toList());
        var ended = deployed.endSortie();
        assertTrue(ended.active().isEmpty());
        assertTrue(ended.activeGear().isEmpty());
        assertEquals(Map.of(ShopOffer.OMINOUS_KEY, 2), ended.bought(), "only the waiting keys still count");
        assertEquals(Map.of(ShopOffer.OMINOUS_KEY, 2), ended.order());
        assertEquals(List.of("bow"), ended.gear().stream().map(MonsterWallet.GearPiece::item).toList());
        var opened = ended.openVault(RULES, ShopOffer.OMINOUS_KEY, MonsterWallet.GearSlot.FEET, Set.of(MonsterRole.ZOMBIE), "boots");
        assertEquals(1, opened.ordered(ShopOffer.OMINOUS_KEY), "a key left over opens a vault on the next visit");
    }

    @Test void theKeyLimitCountsOnlyUnopenedKeys() {
        var wallet = chosen(500);
        for (int i = 0; i < 10; i++) wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3);
        for (int i = 0; i < 9; i++)
            wallet = wallet.openVault(RULES, ShopOffer.TRIAL_KEY, MonsterWallet.GearSlot.MAINHAND, Set.of(MonsterRole.ZOMBIE), "sword" + i)
                    .storeGear(i);
        assertEquals(1, wallet.bought(ShopOffer.TRIAL_KEY), "an opened key is used up at once");
        var ended = wallet.deploy(RULES, MonsterRole.ZOMBIE).endSortie();
        assertEquals(1, ended.bought(ShopOffer.TRIAL_KEY));
        assertEquals(1, ended.ordered(ShopOffer.TRIAL_KEY));
        for (int i = 1; i < RulesConfig.MAX_KEY_LIMIT; i++) ended = ended.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3);
        assertTrue(ended.soldOut(RULES, ShopOffer.TRIAL_KEY), "the limit counts unopened keys");
        assertEquals(RulesConfig.MAX_KEY_LIMIT, ended.ordered(ShopOffer.TRIAL_KEY));
    }

    @Test void damageAccumulatesFractionsCapsPerHumanAndAppliesTheBountyAfterTheCap() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var wallet = MonsterWallet.EMPTY.creditDamage(a, 600, 1000, 20_000);
        assertEquals(0, wallet.coins());
        wallet = wallet.creditDamage(a, 600, 1000, 20_000);
        assertEquals(1, wallet.coins());
        wallet = wallet.creditDamage(a, 30_000, 1000, 20_000);
        assertEquals(20, wallet.coins());
        assertEquals(20, wallet.creditDamage(a, 5_000, 1000, 20_000).coins());
        // Another human has an independent cap; the End bounty doubles what was counted.
        wallet = wallet.creditDamage(b, 25_000, 2000, 20_000);
        assertEquals(60, wallet.coins());
        assertEquals(3, MonsterWallet.EMPTY.creditDamage(a, 2_000, 1500, 20_000).coins());
    }

    @Test void everyMonsterLifeStartsWithTheGiftAndRevivalEmptiesTheWallet() {
        var engine = engine(humanParticipant());
        accept(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, human, 1, 0, 1));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(human, 1, 0, Optional.empty())), null));
        var wallet = engine.committed().participants().get(human).wallet();
        assertEquals(6, wallet.coins());
        assertFalse(wallet.roleChosen());
        accept(engine, engine.proposeRevival(UUID.randomUUID(), round, human, 1, 0));
        var revived = engine.committed().participants().get(human);
        assertEquals(MonsterWallet.EMPTY, revived.wallet(), "Coins and paid goods never outlive the monster");
        assertEquals(0, revived.lifeHumanNanos(), "The revived life starts its survival time from zero");
        assertEquals(6, revived.wallet().becameMonster(6, 16).coins(), "The next monster life gets the gift again");
    }

    @Test void theStartingFundFollowsTheStarsTheHumanDiedWith() {
        assertEquals(List.of(6, 10, 15, 22, 30), java.util.stream.IntStream.rangeClosed(1, 5)
                .mapToObj(stars -> MonsterCoins.starter(RULES, stars)).toList());
        assertTrue(MonsterCoins.starter(RULES, 5) >= MonsterCoins.creeperUnlockPrice(RULES), "Five stars can unlock the creeper at once");
        // 15 kills score 30 threat: four stars, whatever the other human's stars.
        var other = Participant.of(UUID.randomUUID(), "Other", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        });
        var engine = engine(humanParticipant().withThreat(new HumanThreat(1, 15, 0, Set.of())), other);
        assertEquals(4, Bounty.standing(RULES, engine.committed().participants(), human).stars());
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(new RoundDeath(human, 1, 0, Optional.empty())), null));
        assertEquals(22, engine.committed().participants().get(human).wallet().coins());
    }

    @Test void theStartingFundIsConfiguredForEveryStarAndNeverFalls() {
        var partial = new TreeMap<>(RULES.combatValues());
        partial.remove(MonsterCoins.STARTER_PREFIX + 3);
        assertThrows(IllegalArgumentException.class, () -> rules(partial));
        var falling = new TreeMap<>(RULES.combatValues());
        falling.put(MonsterCoins.STARTER_PREFIX + 4, 40.0);
        assertThrows(IllegalArgumentException.class, () -> rules(falling));
    }

    @Test void aKillPaysARevivalAndSendsTheHunterBack() {
        var other = Participant.of(UUID.randomUUID(), "Other", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        });
        var engine = engine(humanParticipant(), other, deployedMonster());
        var bite = origin(monster, ParticipantRole.MONSTER_DEPLOYED, 3, AttackKind.MELEE);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(human, 1, 0, Optional.of(lethal(human, bite)))), null));
        var owner = engine.committed().participants().get(monster);
        assertEquals(0, owner.wallet().coins(), "A head pays no bounty: the totem is the reward");
        assertEquals(1, owner.revivalCharges());
        assertEquals(ParticipantRole.MONSTER_LOBBY, owner.role(), "The hunter is sent back to the camp at once");
        for (var attempt : List.<java.util.function.Supplier<RoundTransition>>of(
                () -> TestHunts.propose(engine, round, monster, 1, 3, other.id()),
                () -> engine.proposeMonsterRole(UUID.randomUUID(), round, monster, 1, 3, MonsterRole.SKELETON),
                () -> engine.proposeShopPurchase(UUID.randomUUID(), round, monster, 1, 3, ShopOffer.SWIFTNESS, 10))) {
            var refused = assertThrows(IllegalStateException.class, attempt::get);
            assertEquals(RoundEngine.REVIVAL_FIRST, refused.getMessage());
        }
    }

    @Test void monsterDeathRewardUsesNativePlayerMemoryRegardlessOfTheFinalDamageSource() {
        for (var cause : List.of(Optional.<CombatEvent>empty(),
                Optional.of(lethal(monster, origin(human, ParticipantRole.HUMAN_ACTIVE, 0, AttackKind.MELEE))),
                Optional.of(lethal(monster, origin(human, ParticipantRole.HUMAN_ACTIVE, 0, AttackKind.SUMMON))),
                Optional.of(lethal(monster, origin(UUID.randomUUID(), ParticipantRole.MONSTER_DEPLOYED, 1, AttackKind.MELEE))))) {
            var engine = engine(humanParticipant(), deployedMonster());
            accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                    List.of(new RoundDeath(monster, 1, 3, cause, true)), null));
            var victim = engine.committed().participants().get(monster);
            assertEquals(12, victim.wallet().coins(), "Native player memory alone qualifies the deployed monster");
            assertEquals(ParticipantRole.MONSTER_LOBBY, victim.role());
        }
    }

    @Test void absentOrExpiredNativePlayerMemoryCannotBeReplacedByCombatAttribution() {
        for (var cause : List.of(Optional.<CombatEvent>empty(),
                Optional.of(lethal(monster, origin(human, ParticipantRole.HUMAN_ACTIVE, 0, AttackKind.MELEE))))) {
            var engine = engine(humanParticipant(), deployedMonster());
            accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                    List.of(new RoundDeath(monster, 1, 3, cause, false)), null));
            assertEquals(0, engine.committed().participants().get(monster).wallet().coins());
        }
    }

    @Test void recentPlayerDamageDoesNotGiveHumansTheMonsterDeathReward() {
        var engine = engine(humanParticipant(), deployedMonster());
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(human, 1, 0, Optional.empty(), true)), null));
        assertEquals(6, engine.committed().participants().get(human).wallet().coins(), "Only the transformation gift applies");
    }

    @Test void survivalTimeCountsOnlyTheCurrentOnlineLife() {
        var clock = new long[] {0};
        Map<UUID, Participant> players = new LinkedHashMap<>();
        players.put(human, Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.humanNanos = 5_000; d.joinedAtChallengeNanos = 50;
            d.lifeSequence = 2;
        }));
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, RULES, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), () -> clock[0]);
        clock[0] = 7_000;
        accept(engine, engine.proposeOnline(UUID.randomUUID(), human, "Human", true));
        assertEquals(0, engine.committed().participants().get(human).lifeHumanNanos(), "Offline time is not survival");
        clock[0] = 10_000;
        accept(engine, engine.proposeCheckpoint(UUID.randomUUID(), false));
        var p = engine.committed().participants().get(human);
        assertEquals(3_000, p.lifeHumanNanos());
        assertEquals(8_000, p.humanNanos(), "The cross-life total keeps accumulating separately");
    }

    @Test void aDeathOfTheJustRecalledSortieIsSettledButOtherStaleIdentitiesAreRejected() {
        var engine = engine(humanParticipant(), deployedMonster());
        var bite = origin(monster, ParticipantRole.MONSTER_DEPLOYED, 3, AttackKind.MELEE);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(human, 1, 0, Optional.of(lethal(human, bite)))), null));
        var recalled = engine.committed().participants().get(monster);
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(monster, 1, 3, Optional.empty(), true)), null));
        assertEquals(recalled, engine.committed().participants().get(monster), "The ended sortie is not settled twice");
        assertThrows(IllegalStateException.class, () -> engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(monster, 1, 2, Optional.empty())), null), "An older sortie stays stale");
        assertThrows(IllegalStateException.class, () -> engine.proposeDeathBatch(UUID.randomUUID(), round,
                List.of(new RoundDeath(monster, 2, 3, Optional.empty())), null), "A different life stays stale");
        assertFalse(engine.pending());
    }

    @Test void bufferedDamageSkipsStaleEntriesInsteadOfFailing() {
        var engine = engine(humanParticipant(), deployedMonster());
        accept(engine, engine.proposeMonsterDamageCoins(UUID.randomUUID(), round, List.of(
                new RoundEngine.DamageCoins(monster, 1, 3, human, 1500, 4_000),
                new RoundEngine.DamageCoins(monster, 1, 2, human, 1000, 9_000),
                new RoundEngine.DamageCoins(UUID.randomUUID(), 1, 3, human, 1000, 9_000))));
        assertEquals(6, engine.committed().participants().get(monster).wallet().coins());
        accept(engine, engine.proposeMonsterDamageCoins(UUID.randomUUID(), UUID.randomUUID(), List.of(
                new RoundEngine.DamageCoins(monster, 1, 3, human, 1000, 9_000))));
        assertEquals(6, engine.committed().participants().get(monster).wallet().coins());
    }

    @Test void snapshotsRoundTripTheWallet() {
        var wallet = chosen(80).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3)
                .openVault(RULES, ShopOffer.TRIAL_KEY, MonsterWallet.GearSlot.CHEST, Set.of(MonsterRole.ZOMBIE), "{id:\"chest\"}")
                .buy(RULES, MonsterRole.ZOMBIE, ShopOffer.ADULT_EGG, 8)
                .creditDamage(human, 1_234, 1500, 20_000);
        var player = deployedMonster().withWallet(wallet.deploy(RULES, MonsterRole.ZOMBIE));
        var snapshot = new RoundSnapshot(round, 1, 2, 3, RULES, RoundPhase.RUNNING, PauseReason.NONE, 0, 0,
                Map.of(monster, player), false, false, null);
        assertEquals(snapshot, RoundSnapshotCodec.decode(RoundSnapshotCodec.encode(snapshot)));
        assertEquals(11_000, player.wallet().sortieInvestment(), "the key's price on the chest plus the egg");
        assertEquals(3, player.wallet().activeGear().getFirst().paid());
    }

    @Test void pricesMustFitTwoEmeraldStacksAfterDoubling() {
        var values = new TreeMap<>(RULES.combatValues());
        values.put("coin.price.babyEgg", 70.0);
        assertThrows(IllegalArgumentException.class, () -> new RulesConfig(RULES.minecraftVersion(), RULES.difficulty(), RULES.generationRule(), values,
                RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis()));
    }

    @Test void aCapStopsTheDoublingLadderAndMustSitOnADoublingOfferAtOrAboveItsBase() {
        assertEquals(64, MonsterCoins.price(RULES, ShopOffer.SOULCATCHER_TIER, 2));
        assertEquals(80, MonsterCoins.price(RULES, ShopOffer.SOULCATCHER_CAPACITY, 2), "Offers without a cap keep doubling");
        // A cap lets a base whose plain ladder would pass the trade's ceiling still load.
        var steep = new TreeMap<>(RULES.combatValues());
        steep.put("coin.price.soulcatcherTier", 48.0);
        steep.put("coin.cap.soulcatcherTier", 96.0);
        assertEquals(96, MonsterCoins.price(rules(steep), ShopOffer.SOULCATCHER_TIER, 2));
        for (var bad : List.of(Map.entry("coin.cap.soulcatcherTier", 16.0), Map.entry("coin.cap.instantHealth", 8.0),
                Map.entry("coin.cap.nothing", 8.0))) {
            var values = new TreeMap<>(RULES.combatValues());
            values.put(bad.getKey(), bad.getValue());
            assertThrows(IllegalArgumentException.class, () -> rules(values), bad.getKey());
        }
    }

    @Test void soulcatcherUpgradesLastTheWholeMonsterLifeAndAreNeverQueued() {
        var wallet = chosen(400);
        // The epic step is capped at the rare step's price.
        for (int price : new int[] {32, 64, 64}) wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.SOULCATCHER_TIER, price);
        wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.SOULCATCHER_CAPACITY, 20);
        assertEquals(3, wallet.owned(ShopOffer.SOULCATCHER_TIER));
        assertEquals(0, wallet.ordered(ShopOffer.SOULCATCHER_TIER));
        var topped = wallet;
        var error = assertThrows(IllegalStateException.class,
                () -> topped.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.SOULCATCHER_TIER, 64));
        assertTrue(error.getMessage().contains("升到顶"));
        // Deploying, ending sorties and choosing a role that cannot use it never take an upgrade away.
        wallet = wallet.deploy(RULES, MonsterRole.ZOMBIE).endSortie().chooseRole()
                .chooseRole().deploy(RULES, MonsterRole.ZOMBIE).endSortie();
        assertEquals(3, wallet.owned(ShopOffer.SOULCATCHER_TIER));
        assertEquals(1, wallet.owned(ShopOffer.SOULCATCHER_CAPACITY));
        assertEquals(400 - 32 - 64 - 64 - 20, wallet.coins());
        assertEquals(40, wallet.nextPrice(RULES, ShopOffer.SOULCATCHER_CAPACITY), "The ladder continues across sorties");
        assertThrows(IllegalStateException.class, () -> chosen(100).buy(RULES, MonsterRole.SKELETON, ShopOffer.SOULCATCHER_TIER, 32));
    }

    @Test void theHeadBountyIsGone() {
        assertTrue(RULES.combatValues().keySet().stream().noneMatch(key -> key.startsWith("coin.head")));
    }

    @Test void theCreeperBoothSellsTheUnlockAndTheChargeAndTheWitchNoLongerSellsAChargedSortie() {
        assertEquals(30, MonsterCoins.creeperUnlockPrice(RULES));
        assertEquals(40, MonsterCoins.creeperChargePrice(RULES));
        assertFalse(RULES.combatValues().containsKey("coin.price.charged"));
        assertFalse(RULES.combatValues().containsKey("coin.limit.charged"));
        assertThrows(IllegalArgumentException.class, () -> ShopOffer.fromId("charged"));
    }

    @Test void monsterBoxesDoubleToAHundredAndOnlyZombiesBuyThem() {
        var wallet = chosen(200);
        for (int price : new int[] {25, 50, 100}) wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.MONSTER_BOX, price);
        assertEquals(3, wallet.ordered(ShopOffer.MONSTER_BOX));
        assertTrue(wallet.soldOut(RULES, ShopOffer.MONSTER_BOX));
        assertEquals(3, wallet.deploy(RULES, MonsterRole.ZOMBIE).carried(ShopOffer.MONSTER_BOX));
        assertThrows(IllegalStateException.class, () -> chosen(100).chooseRole()
                .buy(RULES, MonsterRole.SKELETON, ShopOffer.MONSTER_BOX, 25));
    }

    @Test void blindBoxesLeadTheWitchPotionsOnTheShelf() {
        var shelf = java.util.Arrays.asList(ShopOffer.values());
        for (var box : List.of(ShopOffer.COMMON_POTION_BOX, ShopOffer.RARE_POTION_BOX, ShopOffer.EPIC_POTION_BOX))
            assertTrue(shelf.indexOf(box) < shelf.indexOf(ShopOffer.SWIFTNESS), box + " comes before the fixed bottles");
    }

    @Test void longerBlessingsBreadCoalAndArrowsKeepOnePrice() {
        var wallet = MonsterWallet.EMPTY.creditEmeralds(330);
        for (var entry : Map.of(ShopOffer.LONGER_BLESSING, 20, ShopOffer.BREAD, 20, ShopOffer.COAL, 20, ShopOffer.ARROWS, 20).entrySet()) {
            var offer = entry.getKey();
            for (int bought = 0; bought < 3; bought++) wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, offer, entry.getValue());
            assertTrue(wallet.soldOut(RULES, offer), offer + " is sold three times");
        }
        assertEquals(330 - 3 * (20 + 20 + 20 + 20), wallet.emeralds());
        for (var flat : List.of(ShopOffer.FIRE_CHARGE, ShopOffer.ENDER_PEARL, ShopOffer.BED))
            assertEquals(MonsterCoins.price(RULES, flat, 0), MonsterCoins.price(RULES, flat, 2), flat + " keeps one price");
        assertEquals(16, wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.OAK_LOGS, 8).nextPrice(RULES, ShopOffer.OAK_LOGS),
                "Other repeatable supplies still double");
        assertEquals(List.of(32, 64, 128), java.util.stream.IntStream.range(0, 3)
                .mapToObj(n -> MonsterCoins.price(RULES, ShopOffer.BLAZE_ROD, n)).toList(), "Blaze rods: 32, 64, 128");
    }

    @Test void theRevivalShelfKeepsItsFixedOrderWhateverThePrices() {
        assertEquals(List.of(ShopOffer.STRONGHOLD_COMPASS, ShopOffer.OAK_LOGS, ShopOffer.BREAD, ShopOffer.BELL,
                ShopOffer.LONGER_BLESSING, ShopOffer.BONUS_CHEST, ShopOffer.COAL, ShopOffer.IRON_BUCKET, ShopOffer.SHIELD,
                ShopOffer.IRON_SWORD, ShopOffer.IRON_AXE, ShopOffer.IRON_PICKAXE, ShopOffer.IRON_HELMET,
                ShopOffer.IRON_CHESTPLATE, ShopOffer.IRON_LEGGINGS, ShopOffer.IRON_BOOTS, ShopOffer.BOW, ShopOffer.ARROWS,
                ShopOffer.DIAMOND_SWORD, ShopOffer.DIAMOND_AXE, ShopOffer.DIAMOND_PICKAXE, ShopOffer.DIAMOND_HELMET,
                ShopOffer.DIAMOND_CHESTPLATE, ShopOffer.DIAMOND_LEGGINGS, ShopOffer.DIAMOND_BOOTS, ShopOffer.OBSIDIAN,
                ShopOffer.FIRE_CHARGE, ShopOffer.GOLDEN_HELMET, ShopOffer.BLAZE_ROD, ShopOffer.ENDER_PEARL, ShopOffer.BED),
                Emeralds.REVIVAL_SHELF, "The stronghold compass first, then the table of 1.2 top to bottom");
    }

    /** docs/plan/复生补给解锁与商人对话.md 1.2: base price and limit of every revival supply. */
    @Test void revivalSuppliesArePricedAndLimitedByTheTable() {
        var table = new java.util.LinkedHashMap<ShopOffer, List<Integer>>();
        table.put(ShopOffer.STRONGHOLD_COMPASS, List.of(1, 1)); table.put(ShopOffer.OAK_LOGS, List.of(8, 3));
        table.put(ShopOffer.BREAD, List.of(20, 3)); table.put(ShopOffer.BELL, List.of(16, 1));
        table.put(ShopOffer.LONGER_BLESSING, List.of(20, 3)); table.put(ShopOffer.BONUS_CHEST, List.of(28, 1));
        table.put(ShopOffer.COAL, List.of(20, 3)); table.put(ShopOffer.IRON_BUCKET, List.of(16, 1));
        table.put(ShopOffer.SHIELD, List.of(36, 1)); table.put(ShopOffer.IRON_SWORD, List.of(24, 1));
        table.put(ShopOffer.IRON_AXE, List.of(28, 1)); table.put(ShopOffer.IRON_PICKAXE, List.of(36, 1));
        table.put(ShopOffer.IRON_HELMET, List.of(16, 1)); table.put(ShopOffer.IRON_CHESTPLATE, List.of(28, 1));
        table.put(ShopOffer.IRON_LEGGINGS, List.of(24, 1)); table.put(ShopOffer.IRON_BOOTS, List.of(16, 1));
        table.put(ShopOffer.BOW, List.of(24, 1)); table.put(ShopOffer.ARROWS, List.of(20, 3));
        table.put(ShopOffer.DIAMOND_SWORD, List.of(40, 1)); table.put(ShopOffer.DIAMOND_AXE, List.of(48, 1));
        table.put(ShopOffer.DIAMOND_PICKAXE, List.of(52, 1)); table.put(ShopOffer.DIAMOND_HELMET, List.of(36, 1));
        table.put(ShopOffer.DIAMOND_CHESTPLATE, List.of(64, 1)); table.put(ShopOffer.DIAMOND_LEGGINGS, List.of(56, 1));
        table.put(ShopOffer.DIAMOND_BOOTS, List.of(32, 1)); table.put(ShopOffer.OBSIDIAN, List.of(40, 1));
        table.put(ShopOffer.FIRE_CHARGE, List.of(8, 2)); table.put(ShopOffer.GOLDEN_HELMET, List.of(20, 1));
        table.put(ShopOffer.BLAZE_ROD, List.of(32, 3)); table.put(ShopOffer.ENDER_PEARL, List.of(24, 6));
        table.put(ShopOffer.BED, List.of(16, 3));
        assertEquals(Emeralds.REVIVAL_SHELF, List.copyOf(table.keySet()), "Every revival supply is in the table");
        table.forEach((offer, row) -> {
            assertEquals(row.get(0), MonsterCoins.price(RULES, offer, 0), offer + " base price");
            assertEquals(row.get(1), MonsterCoins.limit(RULES, offer), offer + " limit");
        });
        assertThrows(IllegalArgumentException.class, () -> ShopOffer.fromId("flintAndSteel"), "Flint and steel left the shelf");
        assertFalse(RULES.combatValues().containsKey("emerald.price.flintAndSteel"));
    }

    @Test void eachRevivalSupplyIsUnlockedByTheDeedsOfTheTable() {
        assertEquals(List.of(ShopOffer.OAK_LOGS, ShopOffer.BREAD, ShopOffer.BELL, ShopOffer.LONGER_BLESSING, ShopOffer.BONUS_CHEST),
                Emeralds.REVIVAL_SHELF.stream().filter(offer -> offer.unlocked(Deeds.NONE)).toList(), "Five are unconditional");
        assertEquals(java.util.Set.of(Deed.STRONGHOLD, Deed.NETHER_FORTRESS), ShopOffer.STRONGHOLD_COMPASS.unlockedBy());
        var fortress = Deeds.NONE.with(Deeds.Note.reached(Deed.NETHER_FORTRESS, new StructurePlace(1, 2, 3)));
        assertTrue(ShopOffer.STRONGHOLD_COMPASS.unlocked(fortress), "Either structure unlocks the compass");
        assertTrue(ShopOffer.STRONGHOLD_COMPASS.unlocked(Deeds.NONE.with(Deeds.Note.reached(Deed.STRONGHOLD, new StructurePlace(1, 2, 3)))));
        assertEquals(java.util.Set.of(Deed.CRAFTED_DIAMOND_CHESTPLATE), ShopOffer.DIAMOND_CHESTPLATE.unlockedBy());
        var barter = Deeds.NONE.with(Deeds.Note.of(Deed.PIGLIN_BARTER));
        assertTrue(ShopOffer.GOLDEN_HELMET.unlocked(barter) && ShopOffer.OBSIDIAN.unlocked(barter),
                "A piglin barter is a nether exploration too");
        assertFalse(ShopOffer.BLAZE_ROD.unlocked(barter));
        for (var offer : ShopOffer.values()) if (!offer.revival()) assertTrue(offer.unlockedBy().isEmpty(), offer + " is the witch's");
    }

    private static RulesConfig rules(Map<String, Double> values) {
        return new RulesConfig(RULES.minecraftVersion(), RULES.difficulty(),
                RULES.generationRule(), values, RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis());
    }

    /**
     * A human holding a revival totem, killed with {@code emeralds} in the wallet beside what its death brings: a camp
     * monster that may only revive.
     */
    private RoundEngine totemHolder(int emeralds) {
        var other = Participant.of(UUID.randomUUID(), "Other", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        });
        var engine = engine(humanParticipant().withWallet(MonsterWallet.EMPTY.creditEmeralds(emeralds)), other);
        accept(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, human, 1, 0, 1));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(new RoundDeath(human, 1, 0, Optional.empty())), null));
        return engine;
    }

    private void buy(RoundEngine engine, ShopOffer offer, int price) {
        accept(engine, engine.proposeShopPurchase(UUID.randomUUID(), round, human, 1, 0, offer, price));
    }

    @Test void aTotemHolderIsSoldRevivalSuppliesAndNothingElse() {
        var engine = totemHolder(400);
        assertFalse(engine.committed().participants().get(human).wallet().roleChosen(), "No role is needed for supplies");
        buy(engine, ShopOffer.BONUS_CHEST, 28);
        buy(engine, ShopOffer.LONGER_BLESSING, 20);
        buy(engine, ShopOffer.LONGER_BLESSING, 20);
        buy(engine, ShopOffer.LONGER_BLESSING, 20);
        assertThrows(IllegalStateException.class, () -> engine.proposeShopPurchase(UUID.randomUUID(), round, human, 1, 0,
                ShopOffer.LONGER_BLESSING, 20), "Five minutes is the cap");
        assertThrows(IllegalStateException.class, () -> engine.proposeShopPurchase(UUID.randomUUID(), round, human, 1, 0,
                ShopOffer.BONUS_CHEST, 56), "One bonus chest");
        var sortieGoods = assertThrows(Refusal.Exception.class, () -> engine.proposeShopPurchase(UUID.randomUUID(), round, human, 1, 0,
                ShopOffer.SWIFTNESS, 10));
        assertEquals(Refusal.REVIVAL_FIRST, sortieGoods.refusal());
        assertEquals(400 + 16 - 28 - 3 * 20, engine.committed().participants().get(human).wallet().emeralds());
        assertEquals(6, engine.committed().participants().get(human).wallet().coins(), "Supplies take no coins");
    }

    @Test void aLockedSupplyIsRefusedUntilTheHumansDeedUnlocksIt() {
        var other = Participant.of(UUID.randomUUID(), "Other", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        });
        var engine = engine(humanParticipant().withWallet(MonsterWallet.EMPTY.creditEmeralds(200)), other);
        accept(engine, engine.proposeDeed(UUID.randomUUID(), round, human, 1, Deeds.Note.of(Deed.STONE_AGE)));
        accept(engine, engine.proposeAdminGrantRevival(UUID.randomUUID(), round, human, 1, 0, 1));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(new RoundDeath(human, 1, 0, Optional.empty())), null));
        var locked = assertThrows(IllegalStateException.class, () -> engine.proposeShopPurchase(UUID.randomUUID(), round, human, 1, 0,
                ShopOffer.IRON_BUCKET, 16), "来硬的 was never reached");
        assertFalse(locked instanceof Refusal.Exception, "Refused like a supply bought without a totem");
        assertThrows(IllegalStateException.class, () -> engine.proposeShopPurchase(UUID.randomUUID(), round, human, 1, 0,
                ShopOffer.STRONGHOLD_COMPASS, 1), "No stronghold or fortress reached");
        buy(engine, ShopOffer.COAL, 20);
        buy(engine, ShopOffer.OAK_LOGS, 8);
        assertEquals(1, engine.committed().participants().get(human).wallet().bought(ShopOffer.COAL), "石器时代 unlocked the coal");
    }

    @Test void aMonsterWithoutATotemIsNeverSoldRevivalSupplies() {
        var engine = engine(humanParticipant(), deployedMonster().withWallet(chosen(100)));
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3));
        assertThrows(IllegalStateException.class, () -> engine.proposeShopPurchase(UUID.randomUUID(), round, monster, 1, 3, ShopOffer.BREAD, 20));
    }

    @Test void revivalCarriesTheSuppliesIntoTheNewLifeUntilTheyLand() {
        var engine = totemHolder(400);
        buy(engine, ShopOffer.BREAD, 20);
        buy(engine, ShopOffer.BREAD, 20);
        buy(engine, ShopOffer.BONUS_CHEST, 28);
        buy(engine, ShopOffer.LONGER_BLESSING, 20);
        accept(engine, engine.proposeRevival(UUID.randomUUID(), round, human, 1, 0));
        var revived = engine.committed().participants().get(human);
        assertEquals(MonsterWallet.EMPTY, revived.wallet(), "Leftover coins and emeralds still do not outlive the monster");
        assertEquals(Map.of(ShopOffer.BREAD, 2, ShopOffer.BONUS_CHEST, 1, ShopOffer.LONGER_BLESSING, 1), revived.witch().supplyOf(2));
        assertTrue(revived.witch().supplyOf(1).isEmpty());
        assertTrue(revived.witch().landingPending(2));
        assertEquals(160_000, revived.witch().blessingMillis(2), "90 s and one 70 s step");
        assertThrows(IllegalStateException.class, () -> engine.proposeRevivalSupplyLanded(UUID.randomUUID(), round, human, 1));
        accept(engine, engine.proposeRevivalSupplyLanded(UUID.randomUUID(), round, human, 2));
        assertFalse(engine.committed().participants().get(human).witch().landingPending(2));
        assertEquals(160_000, engine.committed().participants().get(human).witch().blessingMillis(2), "Landing keeps the record");
        assertThrows(IllegalStateException.class, () -> engine.proposeRevivalSupplyLanded(UUID.randomUUID(), round, human, 2),
                "Delivered once");
    }

    @Test void aRevivalWithoutSuppliesOwesNothingAtLanding() {
        var engine = totemHolder(0);
        accept(engine, engine.proposeRevival(UUID.randomUUID(), round, human, 1, 0));
        var revived = engine.committed().participants().get(human);
        assertFalse(revived.witch().landingPending(2));
        assertEquals(90_000, revived.witch().blessingMillis(2));
        assertThrows(IllegalStateException.class, () -> engine.proposeRevivalSupplyLanded(UUID.randomUUID(), round, human, 2));
    }

    @Test void theWitchGuideIsSeenOncePerRoundAcrossLives() {
        var engine = totemHolder(0);
        accept(engine, engine.proposeWitchGuideSeen(UUID.randomUUID(), round, human));
        assertThrows(IllegalStateException.class, () -> engine.proposeWitchGuideSeen(UUID.randomUUID(), round, human));
        assertThrows(IllegalStateException.class, () -> engine.proposeWitchGuideSeen(UUID.randomUUID(), UUID.randomUUID(), human));
        accept(engine, engine.proposeRevival(UUID.randomUUID(), round, human, 1, 0));
        accept(engine, engine.proposeDeathBatch(UUID.randomUUID(), round, List.of(new RoundDeath(human, 2, 0, Optional.empty())), null));
        assertTrue(engine.committed().participants().get(human).witch().guideSeen(), "A second death does not repeat the guide");
    }

    @Test void theBlessingGrowsByStepsUpToFiveMinutes() {
        for (int bought = 0; bought <= 4; bought++) {
            var record = bought == 0 ? WitchRecord.NONE : WitchRecord.NONE.supplied(3, Map.of(ShopOffer.LONGER_BLESSING, bought));
            assertEquals(Math.min(300_000, 90_000 + 70_000L * bought), record.blessingMillis(3));
        }
        assertThrows(IllegalArgumentException.class, () -> WitchRecord.NONE.supplied(2, Map.of(ShopOffer.SWIFTNESS, 1)));
        assertThrows(IllegalArgumentException.class, () -> new WitchRecord(false, 0, Map.of(ShopOffer.BREAD, 1), false));
    }

    @Test void eachFormsPermanentUpgradesLeadItsSortieShelf() {
        assertEquals(List.of(ShopOffer.SOULCATCHER_TIER, ShopOffer.SOULCATCHER_CAPACITY, ShopOffer.ADULT_EGG), sortieShelf(MonsterRole.ZOMBIE).subList(0, 3));
        assertEquals(List.of(ShopOffer.ARMS_ASSAULT, ShopOffer.ARMS_STEADY, ShopOffer.ARMS_HEAVY, ShopOffer.COMMON_POTION_BOX),
                sortieShelf(MonsterRole.SKELETON).subList(0, 4));
        assertEquals(ShopOffer.COMMON_POTION_BOX, sortieShelf(MonsterRole.CREEPER).getFirst());
    }

    private static List<ShopOffer> sortieShelf(MonsterRole role) {
        return java.util.Arrays.stream(ShopOffer.values()).filter(offer -> offer.sellableTo(role)).toList();
    }

    @Test void theSoulcatcherGrowsOneCreaturePerEnlargementWithinANativeStack() {
        int base = RULES.intValue(MonsterCoins.SOULCATCHER_CAPACITY);
        assertEquals(base, MonsterCoins.soulcatcherCapacity(RULES, 0));
        assertEquals(base + 3, MonsterCoins.soulcatcherCapacity(RULES, 3));
        assertEquals(99, MonsterCoins.soulcatcherCapacity(RULES, 500));
    }

    @Test void revivalSupplyLimitsCannotSellWhatIsNeverDelivered() {
        for (var key : List.of("emerald.limit.shield", "emerald.limit.bonusChest", "emerald.limit.ironBucket", "emerald.limit.ironPickaxe")) {
            var values = new java.util.HashMap<>(RULES.combatValues());
            values.put(key, 2.0);
            assertThrows(IllegalArgumentException.class, () -> withValues(values), key);
        }
        var values = new java.util.HashMap<>(RULES.combatValues());
        values.put("emerald.limit.longerBlessing", 4.0);
        assertThrows(IllegalArgumentException.class, () -> withValues(values), "A fourth step would pass the cap");
        values.put("emerald.limit.longerBlessing", 3.0);
        assertDoesNotThrow(() -> withValues(values), "Three steps reach five minutes exactly");
    }

    private static RulesConfig withValues(Map<String, Double> values) {
        return new RulesConfig(RULES.minecraftVersion(), RULES.difficulty(),
                RULES.generationRule(), values, RULES.startCountdownMillis(), RULES.successCelebrationMillis(), RULES.failureDisplayMillis());
    }

    @Test void theTraderCallsOnlyWhileARevivalSupplyIsStillAffordable() {
        // The cheapest supply open to everyone is five oak logs at 8 emeralds; the 1-emerald compass waits for its unlock.
        assertFalse(MonsterWallet.EMPTY.creditEmeralds(7).affordsRevivalSupply(RULES, Deeds.NONE), "Seven emeralds buy nothing");
        var found = Deeds.NONE.with(Deeds.Note.reached(Deed.STRONGHOLD, new StructurePlace(1, 2, 3)));
        assertTrue(MonsterWallet.EMPTY.creditEmeralds(1).affordsRevivalSupply(RULES, found), "One buys the unlocked compass");
        assertFalse(MonsterWallet.EMPTY.credit(1000).affordsRevivalSupply(RULES, Deeds.NONE), "Coins buy no revival supply");
        var wallet = MonsterWallet.EMPTY.creditEmeralds(8);
        assertTrue(wallet.affordsRevivalSupply(RULES, Deeds.NONE));
        assertFalse(wallet.revivalSupplied());
        var bought = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.OAK_LOGS, 8);
        assertTrue(bought.revivalSupplied(), "Any supply bought counts");
        assertFalse(MonsterWallet.EMPTY.credit(30).chooseRole().buy(RULES, MonsterRole.ZOMBIE, ShopOffer.SWIFTNESS,
                MonsterCoins.price(RULES, ShopOffer.SWIFTNESS, 0)).revivalSupplied(), "Sortie goods are no revival supply");

        var rich = MonsterWallet.EMPTY.creditEmeralds(10_000);
        for (var offer : Emeralds.REVIVAL_SHELF) {
            if (!offer.unlocked(Deeds.NONE)) continue;
            for (int n = 0; n < MonsterCoins.limit(RULES, offer); n++)
                rich = rich.buy(RULES, MonsterRole.ZOMBIE, offer, rich.nextPrice(RULES, offer));
        }
        assertTrue(rich.emeralds() > 0, "Emeralds are left over");
        assertFalse(rich.affordsRevivalSupply(RULES, Deeds.NONE), "What is open is sold out, and the rest is locked");
        assertTrue(rich.affordsRevivalSupply(RULES, Deeds.NONE.with(Deeds.Note.of(Deed.THE_END))), "An unlock opens more");
    }

    @Test void deployingNeverCarriesRevivalSupplies() {
        var wallet = MonsterWallet.EMPTY.creditEmeralds(100).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.BREAD, 20).chooseRole();
        assertEquals(1, wallet.ordered(ShopOffer.BREAD), "A role choice refunds nothing, revival supplies included");
        assertEquals(80, wallet.emeralds());
        assertEquals(0, wallet.deploy(RULES, MonsterRole.ZOMBIE).carried(ShopOffer.BREAD));
        var kept = MonsterWallet.EMPTY.creditEmeralds(100).chooseRole().buy(RULES, MonsterRole.ZOMBIE, ShopOffer.BREAD, 20)
                .deploy(RULES, MonsterRole.ZOMBIE);
        assertEquals(0, kept.carried(ShopOffer.BREAD));
        assertEquals(1, kept.ordered(ShopOffer.BREAD));
    }

    private Participant humanParticipant() {
        return Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        });
    }

    /** Camp monster at sortie 2; the engine fixture deploys it as sortie 3, hunting {@link #human} if present. */
    private Participant deployedMonster() {
        return Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.monsterDeploymentSequence = 2;
        });
    }

    private RoundEngine engine(Participant... participants) {
        Map<UUID, Participant> players = new LinkedHashMap<>();
        for (var p : participants) players.put(p.id(), p);
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, RULES, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), clock);
        for (var p : participants) accept(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        if (players.containsKey(monster)) {
            UUID quarry = players.containsKey(human) ? human : players.values().stream()
                    .filter(p -> p.role() == ParticipantRole.HUMAN_ACTIVE).findFirst().orElseThrow().id();
            TestHunts.deploy(engine, round, monster, 1, 2, quarry, t -> accept(engine, t));
        }
        return engine;
    }

    private CombatOrigin origin(UUID owner, ParticipantRole role, int sortie, AttackKind kind) {
        return new CombatOrigin(round, UUID.randomUUID(), new CombatActor(owner, role, 1, sortie), kind, Optional.empty(), List.of());
    }

    private CombatEvent lethal(UUID victim, CombatOrigin origin) {
        var source = Optional.of(origin);
        return new CombatEvent(round, UUID.randomUUID(), UUID.randomUUID(), 1, victim, source,
                CombatEvent.classify(round, source), "test:lethal", Optional.empty(), Optional.empty(), 20, true, 0);
    }

    private static void accept(RoundEngine engine, RoundTransition transition) { assertTrue(engine.accept(transition)); }
}
