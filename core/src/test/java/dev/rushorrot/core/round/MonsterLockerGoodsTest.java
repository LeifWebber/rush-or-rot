package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.MonsterWallet.GearPiece;
import dev.rushorrot.core.round.MonsterWallet.GearSlot;
import dev.rushorrot.core.round.MonsterWallet.GearState;
import dev.rushorrot.core.round.MonsterWallet.GoodsMove;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Sortie goods and vault keys in the camp locker, and purchase limits counted by what is still held
 * (docs/plan/流浪商人与绿宝石.md 第 4、5 节).
 */
class MonsterLockerGoodsTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private static final ShopOffer EGG = ShopOffer.ADULT_EGG; // 8 coins, doubling, at most 3.
    private static final ShopOffer KEY = ShopOffer.TRIAL_KEY; // 3 coins flat.
    private final UUID round = UUID.randomUUID();
    private final UUID monster = UUID.randomUUID();
    private final UUID human = UUID.randomUUID();
    private final MonotonicClock clock = () -> 0;

    private static MonsterWallet zombie(int coins) {
        return MonsterWallet.EMPTY.credit(coins).chooseRole();
    }

    /** A zombie that bought {@code eggs} adult eggs, at 8, 16 and 32. */
    private static MonsterWallet eggs(int eggs) {
        var wallet = zombie(1_000);
        for (int i = 0; i < eggs; i++) wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, EGG, wallet.nextPrice(RULES, EGG));
        return wallet;
    }

    @Test void goodsMoveBetweenTheBackpackAndTheLocker() {
        var wallet = eggs(3);
        var stored = wallet.moveGoods(EGG, 2, GoodsMove.STORE);
        assertEquals(1, stored.ordered(EGG));
        assertEquals(2, stored.stored(EGG));
        assertEquals(3, stored.bought(EGG), "moving goods changes nothing they count toward");
        var back = stored.moveGoods(EGG, 1, GoodsMove.RETRIEVE);
        assertEquals(2, back.ordered(EGG));
        assertEquals(1, back.stored(EGG));
        assertEquals(wallet, back.moveGoods(EGG, 1, GoodsMove.RETRIEVE), "all out again, the locker holds no empty entry");

        assertThrows(IllegalStateException.class, () -> stored.moveGoods(EGG, 2, GoodsMove.STORE), "only one left in the backpack");
        assertThrows(IllegalStateException.class, () -> stored.moveGoods(EGG, 3, GoodsMove.RETRIEVE), "only two in the locker");
        assertThrows(IllegalStateException.class, () -> stored.moveGoods(ShopOffer.BABY_EGG, 1, GoodsMove.STORE), "none bought");
        for (int bad : new int[] {0, -1}) {
            assertThrows(IllegalArgumentException.class, () -> stored.moveGoods(EGG, bad, GoodsMove.STORE));
            assertThrows(IllegalArgumentException.class, () -> stored.moveGoods(EGG, bad, GoodsMove.RETRIEVE));
        }
        // Round-long upgrades and revival supplies are never in the locker.
        var upgraded = zombie(100).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.SOULCATCHER_TIER,
                zombie(100).nextPrice(RULES, ShopOffer.SOULCATCHER_TIER));
        assertThrows(IllegalStateException.class, () -> upgraded.moveGoods(ShopOffer.SOULCATCHER_TIER, 1, GoodsMove.STORE));
        var supplied = new MonsterWallet(0, true, Map.of(ShopOffer.BREAD, 1), Map.of(ShopOffer.BREAD, 1), Map.of(),
                List.of(), List.of(), 0, Map.of());
        var refused = assertThrows(IllegalStateException.class, () -> supplied.moveGoods(ShopOffer.BREAD, 1, GoodsMove.STORE));
        assertEquals("寄存柜只收宝库装备、出击物资和钥匙。", refused.getMessage());
        assertThrows(IllegalArgumentException.class, () -> new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(), List.of(),
                List.of(), 0, Map.of(), "", 0, CreeperTicket.NONE, 0, 0, Map.of(), Map.of(ShopOffer.BREAD, 1)));
        assertTrue(EGG.storable() && KEY.storable() && ShopOffer.POISON_ARROWS.storable());
        assertFalse(ShopOffer.SOULCATCHER_TIER.storable() || ShopOffer.BREAD.storable());
    }

    @Test void gearAndKindsOfGoodsShareTheFiftyFourSlots() {
        var gear = new ArrayList<GearPiece>();
        for (int i = 0; i < MonsterWallet.LOCKER_SLOTS - 1; i++) {
            gear.add(new GearPiece(i, GearSlot.MAINHAND, Set.of(MonsterRole.ZOMBIE), "w" + i, 3, GearState.STORED));
        }
        gear.add(new GearPiece(gear.size(), GearSlot.MAINHAND, Set.of(MonsterRole.ZOMBIE), "spare", 3, GearState.CARRIED));
        var wallet = new MonsterWallet(0, true, Map.of(EGG, 3, KEY, 2), Map.of(EGG, 3, KEY, 2), Map.of(), gear, List.of(),
                gear.size(), Map.of());
        assertEquals(MonsterWallet.LOCKER_SLOTS - 1, wallet.lockerUsed());
        var oneKind = wallet.moveGoods(EGG, 1, GoodsMove.STORE);
        assertEquals(MonsterWallet.LOCKER_SLOTS, oneKind.lockerUsed());
        var full = assertThrows(IllegalStateException.class, () -> oneKind.moveGoods(KEY, 1, GoodsMove.STORE));
        assertEquals("寄存柜满了。", full.getMessage());
        var more = oneKind.moveGoods(EGG, 2, GoodsMove.STORE);
        assertEquals(3, more.stored(EGG), "more of a kind already stored takes no new slot");
        assertEquals(MonsterWallet.LOCKER_SLOTS, more.lockerUsed());
        assertThrows(IllegalStateException.class, () -> more.storeGear(MonsterWallet.LOCKER_SLOTS - 1), "nor does a piece fit");
        var freed = more.moveGoods(EGG, 3, GoodsMove.RETRIEVE);
        assertEquals(GearState.STORED, freed.storeGear(MonsterWallet.LOCKER_SLOTS - 1).gear().getLast().state(),
                "taking a kind out frees its slot");
        assertThrows(IllegalArgumentException.class, () -> new MonsterWallet(0, true, Map.of(EGG, 1, KEY, 1), Map.of(), Map.of(),
                gear.stream().map(piece -> piece.withState(GearState.STORED)).toList(), List.of(), gear.size(), Map.of(),
                "", 0, CreeperTicket.NONE, 0, 0, Map.of(), Map.of(EGG, 1)), "an overfull locker is refused");
    }

    @Test void aSortieTakesOnlyTheBackpacksGoodsAndTheLockerKeepsItsOwn() {
        var wallet = eggs(3).moveGoods(EGG, 2, GoodsMove.STORE);
        var deployed = wallet.deploy(RULES, MonsterRole.ZOMBIE);
        assertEquals(1, deployed.carried(EGG));
        assertEquals(0, deployed.ordered(EGG));
        assertEquals(2, deployed.stored(EGG), "the locker's stay behind");
        assertEquals(2, deployed.cancelDeploy(RULES).stored(EGG));
        assertEquals(1, deployed.cancelDeploy(RULES).ordered(EGG));
        var parked = deployed.park("zombie-body");
        assertEquals(2, parked.stored(EGG));
        var ended = parked.endSortie();
        assertEquals(2, ended.stored(EGG), "a sortie's end keeps what is in the locker");
        assertEquals(0, ended.carried(EGG));
        // Taken out, it rides the next sortie.
        var next = ended.moveGoods(EGG, 2, GoodsMove.RETRIEVE).deploy(RULES, MonsterRole.ZOMBIE);
        assertEquals(2, next.carried(EGG));
        assertEquals(0, next.stored(EGG));
    }

    @Test void aKeyInTheLockerOpensNoVault() {
        var wallet = zombie(10).buy(RULES, MonsterRole.ZOMBIE, KEY, 3).moveGoods(KEY, 1, GoodsMove.STORE);
        var refused = assertThrows(Refusal.Exception.class,
                () -> wallet.openVault(RULES, KEY, GearSlot.HEAD, Set.of(MonsterRole.ZOMBIE), "helmet"));
        assertEquals(Refusal.KEYS_STORED, refused.refusal());
        var opened = wallet.moveGoods(KEY, 1, GoodsMove.RETRIEVE)
                .openVault(RULES, KEY, GearSlot.HEAD, Set.of(MonsterRole.ZOMBIE), "helmet");
        assertEquals(1, opened.gear().size());
        // With none anywhere the refusal is a plain one.
        var none = assertThrows(IllegalStateException.class,
                () -> opened.openVault(RULES, KEY, GearSlot.HEAD, Set.of(MonsterRole.ZOMBIE), "helmet"));
        assertFalse(none instanceof Refusal.Exception);
    }

    @Test void limitsAndPricesCountWhatIsStillHeld() {
        var wallet = eggs(2).moveGoods(EGG, 2, GoodsMove.STORE);
        assertEquals(32, wallet.nextPrice(RULES, EGG), "two in the locker still double the third");
        var three = wallet.buy(RULES, MonsterRole.ZOMBIE, EGG, 32);
        assertTrue(three.soldOut(RULES, EGG), "hoarding in the locker does not get round the limit");

        // The one carried out is used up when the sortie ends; the two stored still count.
        var ended = three.deploy(RULES, MonsterRole.ZOMBIE).endSortie();
        assertEquals(2, ended.bought(EGG));
        assertFalse(ended.soldOut(RULES, EGG));
        assertEquals(32, ended.nextPrice(RULES, EGG));
        // Out on a sortie they still count until it ends.
        var out = ended.moveGoods(EGG, 2, GoodsMove.RETRIEVE).deploy(RULES, MonsterRole.ZOMBIE);
        assertEquals(2, out.bought(EGG));
        assertEquals(2, out.park("zombie-body").bought(EGG));
        var spent = out.endSortie();
        assertEquals(0, spent.bought(EGG));
        assertEquals(8, spent.nextPrice(RULES, EGG), "all used up, the price falls back to the base");
    }

    @Test void theKeyLimitCountsUnopenedKeysWhereverTheyWait() {
        var wallet = zombie(3 * RulesConfig.MAX_KEY_LIMIT);
        for (int i = 0; i < RulesConfig.MAX_KEY_LIMIT; i++) wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, KEY, 3);
        wallet = wallet.moveGoods(KEY, RulesConfig.MAX_KEY_LIMIT - 1, GoodsMove.STORE);
        assertTrue(wallet.soldOut(RULES, KEY));
        var opened = wallet.openVault(RULES, KEY, GearSlot.HEAD, Set.of(MonsterRole.ZOMBIE), "helmet");
        assertEquals(RulesConfig.MAX_KEY_LIMIT - 1, opened.bought(KEY), "the opened key is used up");
        assertFalse(opened.soldOut(RULES, KEY));
        assertEquals(RulesConfig.MAX_KEY_LIMIT - 1, opened.deploy(RULES, MonsterRole.ZOMBIE).endSortie().bought(KEY),
                "keys never ride a sortie, so its end keeps them all");
    }

    @Test void worthCountsGoodsByHowManyRideFromTheBaseOfTheirLadder() {
        // Three eggs bought at 8, 16 and 32, two stored: the one carried counts as the first step, whatever it cost.
        var deployed = eggs(3).moveGoods(EGG, 2, GoodsMove.STORE).deploy(RULES, MonsterRole.ZOMBIE);
        assertEquals(8_000, deployed.sortieInvestment());
        assertEquals(0, deployed.cancelDeploy(RULES).sortieInvestment(), "a cancelled fresh sortie counts nothing");
        assertEquals(8_000 + 16_000, eggs(3).moveGoods(EGG, 1, GoodsMove.STORE).deploy(RULES, MonsterRole.ZOMBIE)
                .sortieInvestment(), "two carried count as the first two steps");

        // Paused with one egg, then two more bought, one of them stored: the resumption carries the second egg above
        // the one the parked body holds.
        var parked = eggs(1).deploy(RULES, MonsterRole.ZOMBIE).park("zombie-body");
        assertEquals(8_000, parked.sortieInvestment());
        var waiting = parked.buy(RULES, MonsterRole.ZOMBIE, EGG, 16).buy(RULES, MonsterRole.ZOMBIE, EGG, 32)
                .moveGoods(EGG, 1, GoodsMove.STORE);
        var resumed = waiting.deploy(RULES, MonsterRole.ZOMBIE);
        assertEquals(1, resumed.carried(EGG));
        assertEquals(8_000 + 16_000, resumed.sortieInvestment());
        var cancelled = resumed.cancelDeploy(RULES);
        assertEquals(8_000, cancelled.sortieInvestment(), "a cancelled resumption takes back exactly what it counted");
        assertEquals(waiting.order(), cancelled.order());
        assertEquals(waiting.stored(), cancelled.stored());
    }

    @Test void revivalEmptiesTheLocker() {
        var wallet = eggs(2).moveGoods(EGG, 2, GoodsMove.STORE);
        var zombie = Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.revivalCharges = 1; d.monsterRole = MonsterRole.ZOMBIE; d.monsterDeploymentSequence = 2;
            d.wallet = wallet;
        });
        assertEquals(Map.of(), zombie.revive().wallet().stored());
    }

    @Test void theEngineMovesACampMonstersGoodsAndRefusesAStoredKey() {
        var wallet = eggs(2).credit(3).buy(RULES, MonsterRole.ZOMBIE, KEY, 3);
        var engine = engine(wallet, MonsterRole.ZOMBIE);
        var stored = engine.proposeGoodsMove(UUID.randomUUID(), round, monster, 1, 2, EGG, 2, GoodsMove.STORE);
        assertEquals("GOODS_STORED", stored.eventType());
        accept(engine, stored);
        accept(engine, engine.proposeGoodsMove(UUID.randomUUID(), round, monster, 1, 2, KEY, 1, GoodsMove.STORE));
        assertEquals(Map.of(EGG, 2, KEY, 1), wallet(engine).stored());
        var refused = assertThrows(Refusal.Exception.class, () -> engine.proposeVaultOpen(UUID.randomUUID(), round, monster,
                1, 2, KEY, GearSlot.HEAD, Set.of(MonsterRole.ZOMBIE), "helmet"));
        assertEquals(Refusal.KEYS_STORED, refused.refusal());
        var retrieved = engine.proposeGoodsMove(UUID.randomUUID(), round, monster, 1, 2, EGG, 1, GoodsMove.RETRIEVE);
        assertEquals("GOODS_RETRIEVED", retrieved.eventType());
        accept(engine, retrieved);
        assertEquals(1, wallet(engine).ordered(EGG));
        assertThrows(IllegalStateException.class,
                () -> engine.proposeGoodsMove(UUID.randomUUID(), round, monster, 1, 1, EGG, 1, GoodsMove.STORE), "a stale deployment");

        // Out on a sortie, nothing moves; the stored egg and key stay behind.
        TestHunts.deploy(engine, round, monster, 1, 2, human, t -> accept(engine, t));
        assertEquals(1, wallet(engine).carried(EGG));
        assertEquals(Map.of(EGG, 1, KEY, 1), wallet(engine).stored());
        assertThrows(IllegalStateException.class,
                () -> engine.proposeGoodsMove(UUID.randomUUID(), round, monster, 1, 3, EGG, 1, GoodsMove.RETRIEVE));

        // A creeper may sort the goods it cannot carry.
        var creeper = engine(wallet.chooseRole(), MonsterRole.CREEPER);
        accept(creeper, creeper.proposeGoodsMove(UUID.randomUUID(), round, monster, 1, 2, EGG, 1, GoodsMove.STORE));
        assertEquals(1, wallet(creeper).stored(EGG));
    }

    private MonsterWallet wallet(RoundEngine engine) {
        return engine.view().participants().get(monster).wallet();
    }

    /** A human and a camp monster whose next deployment is sortie 3. */
    private RoundEngine engine(MonsterWallet wallet, MonsterRole role) {
        Map<UUID, Participant> players = new LinkedHashMap<>();
        players.put(human, Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        }));
        players.put(monster, Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.monsterRole = role; d.monsterDeploymentSequence = 2; d.wallet = wallet;
        }));
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, RULES, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), clock);
        for (var p : players.values()) accept(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        return engine;
    }

    private static void accept(RoundEngine engine, RoundTransition transition) { assertTrue(engine.accept(transition)); }
}
