package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.api.MonotonicClock;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.MonsterWallet.GearMove;
import dev.rushorrot.core.round.MonsterWallet.GearPiece;
import dev.rushorrot.core.round.MonsterWallet.GearSlot;
import dev.rushorrot.core.round.MonsterWallet.GearState;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Vault gear worn, carried or stored in the camp locker (docs/plan/寄存柜.md). */
class MonsterLockerTest {
    private static final RulesConfig RULES = RulesConfig.defaults();
    private static final Set<MonsterRole> ARMOUR = Set.of(MonsterRole.ZOMBIE, MonsterRole.SKELETON);
    private final UUID round = UUID.randomUUID();
    private final UUID monster = UUID.randomUUID();
    private final MonotonicClock clock = () -> 0;

    private static MonsterWallet zombie(int coins) {
        return MonsterWallet.EMPTY.credit(coins).chooseRole(RULES, MonsterRole.ZOMBIE);
    }

    /** A zombie that opened one trial vault per entry, in order. */
    private static MonsterWallet opened(GearSlot... slots) {
        var wallet = zombie(3 * slots.length);
        for (var ignored : slots) wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3);
        for (var slot : slots) wallet = wallet.openVault(RULES, ShopOffer.TRIAL_KEY, slot,
                slot.armor() ? ARMOUR : Set.of(MonsterRole.ZOMBIE), slot.name().toLowerCase() + wallet.nextGearSerial());
        return wallet;
    }

    private static GearState state(List<GearPiece> gear, int serial) {
        return gear.stream().filter(piece -> piece.serial() == serial).findFirst().orElseThrow().state();
    }

    private static List<Integer> serials(List<GearPiece> gear) {
        return gear.stream().map(GearPiece::serial).toList();
    }

    @Test void everyFreshPieceWaitsInTheBackpackEvenForABareSlot() {
        var wallet = opened(GearSlot.HEAD, GearSlot.MAINHAND, GearSlot.CHEST);
        assertTrue(wallet.gear().stream().allMatch(piece -> piece.state() == GearState.CARRIED), "nothing is put on for the monster");
        var more = wallet.wearGear(0).credit(3).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3)
                .openVault(RULES, ShopOffer.TRIAL_KEY, GearSlot.HEAD, ARMOUR, "helmet");
        assertEquals(GearState.CARRIED, state(more.gear(), 3));
        assertEquals(GearState.WORN, state(more.gear(), 0), "the helmet worn stays on");
    }

    @Test void wearingReplacesTheSlotsWornPieceAndWeaponsAreNeverWorn() {
        var wallet = opened(GearSlot.HEAD, GearSlot.HEAD, GearSlot.MAINHAND).wearGear(0);
        var swapped = wallet.wearGear(1);
        assertEquals(GearState.CARRIED, state(swapped.gear(), 0));
        assertEquals(GearState.WORN, state(swapped.gear(), 1));
        assertEquals(serials(wallet.gear()), serials(swapped.gear()), "serials only tell when a piece was opened");
        assertEquals(swapped, swapped.wearGear(1));
        assertEquals(swapped, swapped.moveGear(1, GearMove.WEAR));
        assertThrows(IllegalArgumentException.class, () -> wallet.wearGear(2));
        // Straight out of the locker onto the body.
        var stored = wallet.storeGear(1);
        assertEquals(GearState.STORED, state(stored.gear(), 1));
        var fromLocker = stored.wearGear(1);
        assertEquals(GearState.WORN, state(fromLocker.gear(), 1));
        assertEquals(GearState.CARRIED, state(fromLocker.gear(), 0));
    }

    @Test void unwearingStoringAndRetrievingMoveOnePieceBetweenBodyBackpackAndLocker() {
        var wallet = opened(GearSlot.HEAD, GearSlot.MAINHAND).wearGear(0);
        var off = wallet.unwearGear(0);
        assertEquals(GearState.CARRIED, state(off.gear(), 0));
        assertThrows(IllegalStateException.class, () -> off.unwearGear(0));
        assertThrows(IllegalStateException.class, () -> wallet.unwearGear(1), "a weapon is never worn");

        var storedWorn = wallet.storeGear(0);
        assertEquals(GearState.STORED, state(storedWorn.gear(), 0), "the body may go straight to the locker");
        var storedWeapon = storedWorn.moveGear(1, GearMove.STORE);
        assertEquals(GearState.STORED, state(storedWeapon.gear(), 1));
        assertThrows(IllegalStateException.class, () -> storedWeapon.storeGear(1));

        var back = storedWeapon.retrieveGear(0).moveGear(1, GearMove.RETRIEVE);
        assertEquals(GearState.CARRIED, state(back.gear(), 0));
        assertEquals(GearState.CARRIED, state(back.gear(), 1));
        assertThrows(IllegalStateException.class, () -> back.retrieveGear(0));
        for (var move : GearMove.values()) {
            assertThrows(IllegalStateException.class, () -> wallet.moveGear(9, move), "no such piece: " + move);
        }
    }

    @Test void theLockerHoldsALargeChestAndRefusesTheNextPiece() {
        var gear = new ArrayList<GearPiece>();
        for (int i = 0; i < MonsterWallet.LOCKER_SLOTS; i++) gear.add(new GearPiece(i, GearSlot.MAINHAND, Set.of(MonsterRole.ZOMBIE), "w" + i, 3, GearState.STORED));
        gear.add(new GearPiece(MonsterWallet.LOCKER_SLOTS, GearSlot.HEAD, ARMOUR, "helmet", 3, GearState.WORN));
        var wallet = new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(), gear, List.of(), gear.size(), Map.of());
        var full = assertThrows(IllegalStateException.class, () -> wallet.storeGear(MonsterWallet.LOCKER_SLOTS));
        assertEquals("寄存柜满了。", full.getMessage());
        var freed = wallet.retrieveGear(0).storeGear(MonsterWallet.LOCKER_SLOTS);
        assertEquals(GearState.STORED, state(freed.gear(), MonsterWallet.LOCKER_SLOTS));
        gear.set(MonsterWallet.LOCKER_SLOTS, gear.getLast().withState(GearState.STORED));
        assertThrows(IllegalArgumentException.class,
                () -> new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(), gear, List.of(), gear.size(), Map.of()));
    }

    @Test void piecesValidateTheirStates() {
        assertThrows(IllegalArgumentException.class,
                () -> new GearPiece(0, GearSlot.MAINHAND, Set.of(MonsterRole.ZOMBIE), "sword", 3, GearState.WORN));
        var a = new GearPiece(0, GearSlot.HEAD, ARMOUR, "a", 3, GearState.WORN);
        var b = new GearPiece(1, GearSlot.HEAD, Set.of(MonsterRole.SKELETON), "b", 3, GearState.WORN);
        assertThrows(IllegalArgumentException.class, () -> new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(),
                List.of(a, b), List.of(), 2, Map.of()), "one worn piece per slot, whichever roles wear it");
        assertThrows(IllegalArgumentException.class, () -> new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(),
                List.of(), List.of(a.withState(GearState.STORED)), 2, Map.of()), "a sortie never carries stored gear");
    }

    @Test void theLockerKeepsMoreThanTheSixteenCarriedPieces() {
        var wallet = zombie(3 * 40);
        for (int i = 0; i < 40; i++) {
            wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3)
                    .openVault(RULES, ShopOffer.TRIAL_KEY, GearSlot.FEET, ARMOUR, "boots" + i);
            if (i % 4 != 0) wallet = wallet.storeGear(i);
        }
        assertEquals(40, wallet.gear().size());
        assertEquals(10, wallet.carriedGear(), "only the pieces outside the locker count");
        assertTrue(wallet.gear().stream().noneMatch(GearPiece::worn));
    }

    @Test void deploymentTakesOnlyWhatIsNotStoredAndCountsOnlyThat() {
        var wallet = opened(GearSlot.HEAD, GearSlot.HEAD, GearSlot.MAINHAND, GearSlot.MAINHAND, GearSlot.CHEST)
                .wearGear(0).storeGear(1).storeGear(3);
        var bow = new GearPiece(wallet.nextGearSerial(), GearSlot.MAINHAND, Set.of(MonsterRole.SKELETON), "bow", 3, GearState.CARRIED);
        var gear = new ArrayList<>(wallet.gear()); gear.add(bow);
        wallet = new MonsterWallet(wallet.coins(), true, wallet.bought(), wallet.order(), wallet.active(), gear, List.of(),
                wallet.nextGearSerial() + 1, Map.of());
        var deployed = wallet.deploy(RULES, MonsterRole.ZOMBIE);
        assertEquals(List.of(0, 2, 4), serials(deployed.activeGear()));
        assertEquals(List.of(GearState.WORN, GearState.CARRIED, GearState.CARRIED),
                deployed.activeGear().stream().map(GearPiece::state).toList(), "each piece leaves as it was");
        assertEquals(List.of(1, 3, 5), serials(deployed.gear()), "stored pieces and the skeleton's bow stay behind");
        assertEquals(3 * 3_000, deployed.sortieInvestment(), "only the three carried keys count");
        var cancelled = deployed.cancelDeploy(RULES);
        assertEquals(wallet.gear(), cancelled.gear(), "a cancelled outing returns every piece as it was");
        assertTrue(cancelled.activeGear().isEmpty());
    }

    @Test void theEngineMovesOnlyACampMonstersOwnCampGear() {
        var wallet = opened(GearSlot.HEAD, GearSlot.HEAD, GearSlot.MAINHAND);
        var engine = engine(wallet);
        accept(engine, engine.proposeGearMove(UUID.randomUUID(), round, monster, 1, 2, 1, GearMove.WEAR));
        assertEquals(GearState.WORN, state(gear(engine), 1));
        accept(engine, engine.proposeGearMove(UUID.randomUUID(), round, monster, 1, 2, 1, GearMove.UNWEAR));
        accept(engine, engine.proposeGearMove(UUID.randomUUID(), round, monster, 1, 2, 2, GearMove.STORE));
        assertEquals(List.of(GearState.CARRIED, GearState.CARRIED, GearState.STORED), gear(engine).stream().map(GearPiece::state).toList());
        accept(engine, engine.proposeGearMove(UUID.randomUUID(), round, monster, 1, 2, 2, GearMove.RETRIEVE));
        assertEquals(GearState.CARRIED, state(gear(engine), 2));
        assertThrows(IllegalStateException.class,
                () -> engine.proposeGearMove(UUID.randomUUID(), round, monster, 1, 1, 0, GearMove.STORE), "a stale deployment");
        assertThrows(IllegalStateException.class,
                () -> engine.proposeGearMove(UUID.randomUUID(), round, monster, 1, 2, 9, GearMove.STORE));

        // A creeper cannot wear armour, but may still sort it.
        var creeper = engine(wallet.chooseRole(RULES, MonsterRole.CREEPER), MonsterRole.CREEPER);
        assertThrows(IllegalStateException.class,
                () -> creeper.proposeGearMove(UUID.randomUUID(), round, monster, 1, 2, 1, GearMove.WEAR));
        accept(creeper, creeper.proposeGearMove(UUID.randomUUID(), round, monster, 1, 2, 0, GearMove.STORE));

        // Out on a sortie, and back with a parked body, the deployed gear is out of reach.
        deploy(engine);
        assertThrows(IllegalStateException.class,
                () -> engine.proposeGearMove(UUID.randomUUID(), round, monster, 1, 3, 0, GearMove.STORE));
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3, "{form:\"ZOMBIE\"}"));
        var parked = engine.view().participants().get(monster);
        int deployment = parked.monsterDeploymentSequence();
        assertThrows(IllegalStateException.class,
                () -> engine.proposeGearMove(UUID.randomUUID(), round, monster, 1, deployment, 0, GearMove.STORE),
                "the parked body holds it");
    }

    private List<GearPiece> gear(RoundEngine engine) {
        return engine.view().participants().get(monster).wallet().gear();
    }

    private RoundEngine engine(MonsterWallet wallet) { return engine(wallet, MonsterRole.ZOMBIE); }

    /** A human and a camp monster whose next deployment is sortie 3. */
    private RoundEngine engine(MonsterWallet wallet, MonsterRole role) {
        UUID human = UUID.randomUUID();
        Map<UUID, Participant> players = new LinkedHashMap<>();
        players.put(human, Participant.of(human, "Human", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 100; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1;
        }));
        players.put(monster, Participant.of(monster, "Monster", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 70; d.joinedAtChallengeNanos = 20;
            d.lifeSequence = 1; d.monsterRole = role; d.monsterDeploymentSequence = 2;
        }).withWallet(wallet));
        var engine = RoundEngine.restore(new RoundSnapshot(round, 1, 2, 0, RULES, RoundPhase.RUNNING, PauseReason.SERVER_STOPPED,
                100, 0, players, true, false, null), clock);
        for (var p : players.values()) accept(engine, engine.proposeOnline(UUID.randomUUID(), p.id(), p.name(), true));
        return engine;
    }

    private static void accept(RoundEngine engine, RoundTransition transition) { assertTrue(engine.accept(transition)); }

    /** Sends the camp monster out as sortie 3, hunting the fixture's human. */
    private void deploy(RoundEngine engine) {
        UUID human = engine.view().participants().values().stream()
                .filter(p -> p.role() == ParticipantRole.HUMAN_ACTIVE).findFirst().orElseThrow().id();
        TestHunts.deploy(engine, round, monster, 1, 2, human, t -> accept(engine, t));
    }

    @Test void atMostSixteenPiecesStayOutOfTheLocker() {
        var slots = new GearSlot[MonsterWallet.MAX_CARRIED_GEAR];
        java.util.Arrays.fill(slots, GearSlot.HEAD);
        var full = opened(slots).credit(3).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3);
        assertEquals(MonsterWallet.MAX_CARRIED_GEAR, full.carriedGear());
        var refused = assertThrows(IllegalStateException.class,
                () -> full.openVault(RULES, ShopOffer.TRIAL_KEY, GearSlot.HEAD, ARMOUR, "helmet"));
        assertTrue(refused.getMessage().contains(String.valueOf(MonsterWallet.MAX_CARRIED_GEAR)), refused.getMessage());
        var stored = full.storeGear(0);
        assertEquals(MonsterWallet.MAX_CARRIED_GEAR - 1, stored.carriedGear(), "a stored piece is not counted");
        var opened = stored.openVault(RULES, ShopOffer.TRIAL_KEY, GearSlot.HEAD, ARMOUR, "helmet");
        assertEquals(MonsterWallet.MAX_CARRIED_GEAR, opened.carriedGear());
        assertThrows(IllegalStateException.class, () -> opened.retrieveGear(0), "taking out a 17th piece is refused");
        assertEquals(GearState.CARRIED, state(opened.storeGear(1).retrieveGear(0).gear(), 0), "with room again it comes out");
    }

    /** {@code count} more trial vaults opened in the camp, each a helmet. */
    private static MonsterWallet openMore(MonsterWallet wallet, int count) {
        wallet = wallet.credit(3 * count);
        for (int i = 0; i < count; i++) {
            wallet = wallet.buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3)
                    .openVault(RULES, ShopOffer.TRIAL_KEY, GearSlot.HEAD, ARMOUR, "helmet" + wallet.nextGearSerial());
        }
        return wallet;
    }

    @Test void theGearAParkedBodySetOutWithCountsTowardTheSixteen() {
        var parked = opened(GearSlot.HEAD, GearSlot.HEAD, GearSlot.MAINHAND, GearSlot.CHEST, GearSlot.FEET, GearSlot.LEGS)
                .deploy(RULES, MonsterRole.ZOMBIE).park("zombie-body");
        assertEquals(6, parked.parkedGear());
        assertEquals(6, parked.carriedGear(), "the camp is empty, but the parked body brings six back");
        assertEquals(0, parked.campCarriedGear());

        var full = openMore(parked, MonsterWallet.MAX_CARRIED_GEAR - 6);
        assertEquals(MonsterWallet.MAX_CARRIED_GEAR, full.carriedGear());
        assertEquals(MonsterWallet.MAX_CARRIED_GEAR - 6, full.campCarriedGear());
        var withKey = full.credit(3).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3);
        assertThrows(IllegalStateException.class, () -> withKey.openVault(RULES, ShopOffer.TRIAL_KEY, GearSlot.HEAD, ARMOUR, "x"),
                "a seventeenth piece is refused though only ten are in the camp");
        int first = full.gear().getFirst().serial();
        var stored = withKey.storeGear(first).openVault(RULES, ShopOffer.TRIAL_KEY, GearSlot.HEAD, ARMOUR, "x");
        assertThrows(IllegalStateException.class, () -> stored.retrieveGear(first), "nor may one come out of the locker");

        // A cancelled resumption returns its gear to the camp; the parked body still holds its six.
        var cancelled = full.deploy(RULES, MonsterRole.ZOMBIE).cancelDeploy(RULES);
        assertEquals(6, cancelled.parkedGear());
        assertEquals(MonsterWallet.MAX_CARRIED_GEAR, cancelled.carriedGear());
        assertEquals(6, full.deploy(RULES, MonsterRole.ZOMBIE).parkedGear(), "a resumed sortie still counts its body");

        // Parked again, the body holds both batches: nothing more opens, even from an empty camp.
        var again = full.deploy(RULES, MonsterRole.ZOMBIE).park("zombie-body-2");
        assertEquals(MonsterWallet.MAX_CARRIED_GEAR, again.parkedGear());
        assertEquals(0, again.campCarriedGear());
        var againWithKey = again.credit(3).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3);
        assertThrows(IllegalStateException.class, () -> againWithKey.openVault(RULES, ShopOffer.TRIAL_KEY, GearSlot.HEAD, ARMOUR, "x"));

        var ended = again.endSortie();
        assertEquals(0, ended.parkedGear(), "a sortie's true end discards the body and its gear");
        assertEquals(0, ended.carriedGear());
        assertEquals(1, ended.credit(3).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.TRIAL_KEY, 3)
                .openVault(RULES, ShopOffer.TRIAL_KEY, GearSlot.HEAD, ARMOUR, "x").carriedGear());
    }

    @Test void parkedGearNeedsAParkedBody() {
        assertThrows(IllegalArgumentException.class, () -> new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(),
                List.of(), List.of(), 0, Map.of(), "", 1, CreeperTicket.NONE, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(),
                List.of(), List.of(), 0, Map.of(), "body", -1, CreeperTicket.NONE, 0, 0));
        assertEquals(0, new MonsterWallet(0, true, Map.of(), Map.of(), Map.of(), List.of(), List.of(), 0, Map.of(), "body")
                .parkedGear());
    }

    @Test void theEngineCountsAReturnsGearAndAnAbandonedPauseClearsIt() {
        var engine = engine(opened(GearSlot.HEAD, GearSlot.MAINHAND, GearSlot.CHEST));
        deploy(engine);
        accept(engine, engine.proposeMonsterReturn(UUID.randomUUID(), round, monster, 1, 3, "{form:\"ZOMBIE\"}"));
        var parked = engine.view().participants().get(monster);
        assertEquals(3, parked.wallet().parkedGear());
        accept(engine, engine.proposeMonsterRole(UUID.randomUUID(), round, monster, 1, parked.monsterDeploymentSequence(),
                MonsterRole.SKELETON));
        var abandoned = engine.view().participants().get(monster).wallet();
        assertFalse(abandoned.hasParkedBody());
        assertEquals(0, abandoned.parkedGear(), "choosing another role gives up the body and the gear it set out with");
    }
}
