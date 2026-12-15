package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Pins what every instance copy of {@link Participant} changes and, through the record components, that it carries
 * every other field over untouched. A field added to the record that some copy forgets to pass on fails here.
 */
class ParticipantCopyTest {
    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID QUARRY = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID HUNTED_1 = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID HUNTED_2 = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-0000000000c3");

    private static final MonsterWallet WALLET = new MonsterWallet(7, true,
            Map.of(ShopOffer.SWIFTNESS, 1), Map.of(ShopOffer.BONUS_CHEST, 2, ShopOffer.SWIFTNESS, 1),
            Map.of(ShopOffer.BABY_EGG, 1), List.of(), List.of(), 3,
            Map.of(HUNTED_1, new MonsterWallet.DamageCredit(1, 2, 3)), "parked-body", 2, CreeperTicket.PLAIN, 99, 21);
    private static final MonsterWallet OTHER_WALLET = new MonsterWallet(11, false,
            Map.of(), Map.of(ShopOffer.SWIFTNESS, 4), Map.of(), List.of(), List.of(), 0, Map.of());
    private static final HumanThreat THREAT = new HumanThreat(3, 2, 0, Set.of());
    private static final MerchantRecord WITCH = new MerchantRecord(true, false, false, 0, 1, Map.of(ShopOffer.IRON_BUCKET, 1), true);
    private static final Trophy HELD = new Trophy(new UUID(7, 1), QUARRY, "Quarry", 3, "nether", 400, "\"held\"", "skin");
    private static final Trophy CARRIED = new Trophy(new UUID(7, 2), OTHER, "Other", 1, "end", 300, "\"carried\"", "");
    private static final Trophies TROPHIES = new Trophies(List.of(HELD), 2, List.of(CARRIED));
    private static final Map<UUID, Long> LOCKS = Map.of(HUNTED_1, 800L, HUNTED_2, 200L);
    private static final PlayerSkin SKIN = new PlayerSkin("textures", "signature");
    private static final MonsterKills KILLS = new MonsterKills(2, 900);
    private static final StructurePlace STRONGHOLD = new StructurePlace(1_200, 30, -640);
    private static final Deeds DEEDS = new Deeds(Set.of(Deed.STONE_AGE, Deed.CRAFTED_IRON_PICKAXE), STRONGHOLD, null);

    /** A monster out on a sortie that is still landing: every field but {@code ready} differs from its default. */
    private static Participant deployed() {
        return Participant.of(ID, "Alpha", d -> {
            d.role = ParticipantRole.MONSTER_DEPLOYED; d.humanNanos = 9_000; d.joinedAtChallengeNanos = 500;
            d.lifeSequence = 3; d.revivalCharges = 4; d.monsterRole = MonsterRole.SKELETON;
            d.monsterCooldownNanos = 7_000; d.monsterDeploymentSequence = 5; d.wallet = WALLET;
            d.lifeHumanNanos = 2_000; d.entering = true; d.threat = THREAT; d.huntLocks = LOCKS; d.merchant = WITCH;
            d.sortie = Sortie.onto(QUARRY); d.shelterWaived = true; d.trophies = TROPHIES; d.skin = SKIN;
            d.monsterKills = KILLS; d.deeds = DEEDS;
        });
    }

    /** A ready lobby player, online, with leftovers from an earlier monster identity. */
    private static Participant lobby(int lifeSequence) {
        return Participant.of(ID, "Bravo", d -> {
            d.online = true; d.ready = true; d.humanNanos = 8_000; d.joinedAtChallengeNanos = 400;
            d.lifeSequence = lifeSequence; d.revivalCharges = 5; d.monsterRole = MonsterRole.CREEPER;
            d.monsterCooldownNanos = 6_000; d.monsterDeploymentSequence = 4; d.wallet = WALLET;
            d.lifeHumanNanos = 1_500; d.threat = THREAT; d.huntLocks = LOCKS; d.merchant = WITCH; d.shelterWaived = true;
            d.trophies = TROPHIES;
        });
    }

    /** A human mid-life, online, whose shelter was never waived. */
    private static Participant human() {
        return Participant.of(ID, "Charlie", d -> {
            d.role = ParticipantRole.HUMAN_ACTIVE; d.online = true; d.humanNanos = 7_000;
            d.joinedAtChallengeNanos = 600; d.lifeSequence = 2; d.revivalCharges = 3; d.monsterCooldownNanos = 5_000;
            d.monsterDeploymentSequence = 6; d.wallet = WALLET; d.lifeHumanNanos = 1_000; d.threat = THREAT;
            d.huntLocks = LOCKS; d.merchant = WITCH; d.trophies = TROPHIES;
        });
    }

    /** A camp monster with revival supplies on order, online and fully admitted. */
    private static Participant camp() {
        return Participant.of(ID, "Delta", d -> {
            d.role = ParticipantRole.MONSTER_LOBBY; d.online = true; d.humanNanos = 6_000;
            d.joinedAtChallengeNanos = 300; d.lifeSequence = 2; d.revivalCharges = 2; d.monsterCooldownNanos = 4_000;
            d.monsterDeploymentSequence = 3; d.wallet = WALLET; d.lifeHumanNanos = 500; d.threat = THREAT;
            d.huntLocks = LOCKS; d.merchant = WITCH; d.shelterWaived = true; d.trophies = TROPHIES;
        });
    }

    private static List<Participant> everyKind() { return List.of(deployed(), lobby(2), human(), camp()); }

    @Test void theBasesBetweenThemLeaveNoFieldAtItsDefault() {
        // A field added to the record must get a non-default value in one of the bases, or this test points at it.
        for (var component : Participant.class.getRecordComponents()) {
            boolean covered = everyKind().stream().anyMatch(base -> !isDefault(value(base, component.getName())));
            assertTrue(covered, "No test base sets " + component.getName() + " to anything but its default");
        }
    }

    @Test void awaitingAdmissionDropsOnlineButStillCountsAsConnected() {
        assertChanged(human(), human().awaitingAdmission(), "online", false, "entering", true);
        assertChanged(lobby(2), lobby(2).awaitingAdmission(), "online", false, "entering", true);
        // Already present but not admitted: nothing changes.
        assertChanged(deployed(), deployed().awaitingAdmission());
        var away = human().withSession("Charlie", false);
        assertChanged(away, away.awaitingAdmission());
        assertFalse(away.awaitingAdmission().entering());
    }

    @Test void withSessionRenamesSetsOnlineAndEndsEntering() {
        for (var base : everyKind()) {
            assertChanged(base, base.withSession("Renamed", false), "name", "Renamed", "online", false, "entering", false);
        }
        var base = human();
        assertChanged(base, base.withSession("Renamed", true), "name", "Renamed", "online", true);
        var entering = deployed();
        assertChanged(entering, entering.withSession("Alpha", true), "online", true, "entering", false);
    }

    @Test void withReadyChangesOnlyReady() {
        var base = lobby(2);
        assertChanged(base, base.withReady(false), "ready", false);
        assertChanged(base, base.withReady(true));
        assertChanged(human(), human().withReady(false));
    }

    @Test void withRoleClearsReadyAndForgetsTheShelterWaiver() {
        // shelterWaived is deliberately not carried over by withRole (it falls to false).
        assertChanged(lobby(2), lobby(2).withRole(ParticipantRole.LOBBY), "ready", false, "shelterWaived", false);
        var base = deployed();
        assertChanged(base, base.withRole(ParticipantRole.HUMAN_ACTIVE),
                "role", ParticipantRole.HUMAN_ACTIVE, "sortie", Sortie.NONE, "shelterWaived", false);
        var human = human();
        assertChanged(human, human.withRole(ParticipantRole.MONSTER_LOBBY),
                "role", ParticipantRole.MONSTER_LOBBY);
    }

    @Test void withRoleNeverDeploysAMonsterThatHasNoQuarry() {
        for (var base : everyKind()) {
            assertThrows(IllegalArgumentException.class, () -> base.withRole(ParticipantRole.MONSTER_DEPLOYED));
        }
    }

    @Test void deployedOnSetsTheRoleAndTheSortieTogether() {
        var onto = new Sortie(Optional.of(OTHER), false, Optional.empty());
        assertChanged(lobby(2), lobby(2).deployedOn(onto),
                "role", ParticipantRole.MONSTER_DEPLOYED, "ready", false, "sortie", onto, "shelterWaived", false);
        var base = deployed();
        assertChanged(base, base.deployedOn(onto), "sortie", onto, "shelterWaived", false);
        assertThrows(IllegalArgumentException.class, () -> camp().deployedOn(Sortie.NONE));
    }

    @Test void accrueAddsToBothSurvivalClocks() {
        for (var base : everyKind()) {
            assertChanged(base, base.accrue(250), "humanNanos", base.humanNanos() + 250,
                    "lifeHumanNanos", base.lifeHumanNanos() + 250);
        }
    }

    @Test void startBeginsAFreshLifeButKeepsTheTotalSurvivalTime() {
        var base = deployed();
        assertChanged(base, base.start(900), "role", ParticipantRole.HUMAN_ACTIVE, "joinedAtChallengeNanos", 900L,
                "lifeHumanNanos", 0L, "entering", false, "sortie", Sortie.NONE, "shelterWaived", false);
        var fresh = lobby(0);
        assertChanged(fresh, fresh.start(900), "role", ParticipantRole.HUMAN_ACTIVE, "ready", false,
                "joinedAtChallengeNanos", 900L, "lifeSequence", 1, "lifeHumanNanos", 0L, "shelterWaived", false);
        var admitted = lobby(2);
        assertChanged(admitted, admitted.start(900), "role", ParticipantRole.HUMAN_ACTIVE, "ready", false,
                "joinedAtChallengeNanos", 900L, "lifeHumanNanos", 0L, "shelterWaived", false);
    }

    @Test void selectMonsterClearsReadyAndChangesTheSelection() {
        var base = lobby(2);
        assertChanged(base, base.selectMonsterRole(MonsterRole.SKELETON), "ready", false, "monsterRole", MonsterRole.SKELETON);
        for (var other : List.of(deployed(), human(), camp())) {
            assertChanged(other, other.selectMonsterRole(MonsterRole.CREEPER), "monsterRole", MonsterRole.CREEPER);
        }
    }

    @Test void monsterLobbyForgetsTheSortieEvenForAParkedBody() {
        var base = deployed();
        assertChanged(base, base.monsterLobby(1_234), "role", ParticipantRole.MONSTER_LOBBY, "monsterCooldownNanos", 1_234L,
                "entering", false, "sortie", Sortie.NONE);
        var unparked = base.withWallet(OTHER_WALLET);
        assertChanged(unparked, unparked.monsterLobby(1_234), "role", ParticipantRole.MONSTER_LOBBY,
                "monsterCooldownNanos", 1_234L, "entering", false, "sortie", Sortie.NONE);
        var lobby = lobby(2);
        assertChanged(lobby, lobby.monsterLobby(0), "role", ParticipantRole.MONSTER_LOBBY, "ready", false,
                "monsterCooldownNanos", 0L, "sortie", Sortie.NONE);
    }

    @Test void deployMonsterClearsCooldownAndSetsOutOnItsQuarry() {
        var onto = Sortie.onto(OTHER);
        var base = deployed();
        assertChanged(base, base.deployMonster(onto), "monsterCooldownNanos", 0L, "monsterDeploymentSequence", 6,
                "entering", false, "sortie", onto);
        var camp = camp();
        assertChanged(camp, camp.deployMonster(onto), "role", ParticipantRole.MONSTER_DEPLOYED, "monsterCooldownNanos", 0L,
                "monsterDeploymentSequence", 4, "sortie", onto);
        var lobby = lobby(2);
        assertChanged(lobby, lobby.deployMonster(onto), "role", ParticipantRole.MONSTER_DEPLOYED, "ready", false,
                "monsterCooldownNanos", 0L, "monsterDeploymentSequence", 5, "sortie", onto);
        assertThrows(IllegalArgumentException.class, () -> camp.deployMonster(Sortie.NONE),
                "No monster leaves the camp without a quarry");
    }

    @Test void aDeployedMonsterCannotBeBuiltWithoutAQuarry() {
        var failure = assertThrows(IllegalArgumentException.class, () -> Participant.of(ID, "Alpha", d -> {
            d.role = ParticipantRole.MONSTER_DEPLOYED; d.online = true; d.joinedAtChallengeNanos = 0;
            d.lifeSequence = 1; d.monsterDeploymentSequence = 1;
        }));
        assertTrue(failure.getMessage().contains("quarry"), failure.getMessage());
    }

    @Test void reviveStartsANewLifeThatForgetsTheMonsterAndTheShelterWaiver() {
        // The witch banks what the monster life spent (WALLET's 21) toward her totem trade.
        var supplied = new MerchantRecord(true, false, false, 0, 3, Map.of(ShopOffer.BONUS_CHEST, 2), false);
        // Online: offline and entering until the platform confirms the landing.
        var base = camp();
        assertChanged(base, base.revive(), "role", ParticipantRole.HUMAN_ACTIVE, "online", false, "lifeSequence", 3,
                "revivalCharges", 1, "monsterCooldownNanos", 0L, "wallet", MonsterWallet.EMPTY, "lifeHumanNanos", 0L,
                "entering", true, "huntLocks", Map.of(), "merchant", supplied, "sortie", Sortie.NONE, "shelterWaived", false, "trophies", new Trophies(List.of(), 3, List.of(HELD)));
        // Offline (still entering) stays offline and not entering.
        var away = deployed();
        assertChanged(away, away.revive(), "role", ParticipantRole.HUMAN_ACTIVE, "lifeSequence", 4,
                "revivalCharges", 3, "monsterCooldownNanos", 0L, "wallet", MonsterWallet.EMPTY, "lifeHumanNanos", 0L,
                "entering", false, "huntLocks", Map.of(),
                "merchant", new MerchantRecord(true, false, false, 0, 4, Map.of(ShopOffer.BONUS_CHEST, 2), false),
                "sortie", Sortie.NONE, "shelterWaived", false, "trophies", new Trophies(List.of(), 4, List.of(HELD)));
        // Nothing revival-related on order and nothing spent: the witch's record stays as it was.
        var plain = deployed().withWallet(OTHER_WALLET);
        assertChanged(plain, plain.revive(), "role", ParticipantRole.HUMAN_ACTIVE, "lifeSequence", 4,
                "revivalCharges", 3, "monsterCooldownNanos", 0L, "wallet", MonsterWallet.EMPTY, "lifeHumanNanos", 0L,
                "entering", false, "huntLocks", Map.of(), "sortie", Sortie.NONE, "shelterWaived", false, "trophies", new Trophies(List.of(), 4, List.of(HELD)));
    }

    @Test void revivalChargesChangeOnlyTheBalance() {
        for (var base : everyKind()) {
            int charges = base.revivalCharges();
            assertChanged(base, base.addRevivalCharges(2), "revivalCharges", charges + 2);
            assertChanged(base, base.removeRevivalCharges(1), "revivalCharges", charges - 1);
            assertChanged(base, base.spendRevivalCharge(), "revivalCharges", charges - 1);
            assertChanged(base, base.withRevivalEntitlement(true), "revivalCharges", Math.max(1, charges));
            assertChanged(base, base.withRevivalEntitlement(false), "revivalCharges", 0);
            var empty = base.removeRevivalCharges(charges);
            assertChanged(empty, empty.withRevivalEntitlement(true), "revivalCharges", 1);
            assertChanged(empty, empty.withRevivalEntitlement(false));
            assertThrows(IllegalStateException.class, empty::spendRevivalCharge);
        }
        assertThrows(IllegalArgumentException.class, () -> deployed().addRevivalCharges(0));
        assertThrows(IllegalArgumentException.class, () -> deployed().addRevivalCharges(Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> deployed().removeRevivalCharges(5));
    }

    @Test void monsterCooldownCopiesChangeOnlyTheCooldown() {
        for (var base : everyKind()) {
            long cooldown = base.monsterCooldownNanos();
            assertChanged(base, base.withMonsterCooldown(42), "monsterCooldownNanos", 42L);
            assertChanged(base, base.elapseMonsterCooldown(1_000), "monsterCooldownNanos", cooldown - 1_000);
            assertChanged(base, base.elapseMonsterCooldown(cooldown + 1), "monsterCooldownNanos", 0L);
        }
        assertThrows(IllegalArgumentException.class, () -> deployed().withMonsterCooldown(-1));
    }

    @Test void waiveShelterChangesOnlyTheWaiver() {
        var base = human();
        assertChanged(base, base.waiveShelter(), "shelterWaived", true);
        assertChanged(deployed(), deployed().waiveShelter());
    }

    @Test void singleFieldReplacementsChangeOnlyThatField() {
        for (var base : everyKind()) {
            assertChanged(base, base.withThreat(HumanThreat.NONE), "threat", HumanThreat.NONE);
            assertChanged(base, base.withTrophies(Trophies.NONE), "trophies", Trophies.NONE);
            assertChanged(base, base.withMerchant(MerchantRecord.NONE), "merchant", MerchantRecord.NONE);
            assertChanged(base, base.withHuntLocks(Map.of(OTHER, 5L)), "huntLocks", Map.of(OTHER, 5L));
            var deeds = base.deeds().with(Deeds.Note.reached(Deed.STRONGHOLD, new StructurePlace(-8, 20, 16)));
            assertChanged(base, base.withDeeds(deeds), "deeds", deeds);
        }
        for (var base : List.of(deployed(), lobby(2), human())) {
            assertChanged(base, base.withWallet(OTHER_WALLET), "wallet", OTHER_WALLET);
        }
        var deployed = deployed();
        var other = Sortie.onto(OTHER);
        assertChanged(deployed, deployed.withSortie(other), "sortie", other);
    }

    @Test void huntLocksMergeAndElapse() {
        for (var base : everyKind()) {
            assertChanged(base, base.withHuntLock(OTHER, 50), "huntLocks", Map.of(HUNTED_1, 800L, HUNTED_2, 200L, OTHER, 50L));
            assertChanged(base, base.withHuntLock(HUNTED_1, 50), "huntLocks", Map.of(HUNTED_1, 50L, HUNTED_2, 200L));
            assertSame(base, base.withHuntLock(OTHER, 0));
            assertChanged(base, base.elapseHuntLocks(300), "huntLocks", Map.of(HUNTED_1, 500L));
            assertSame(base, base.elapseHuntLocks(0));
        }
    }

    @Test void exitCompetitionKeepsOnlyTheHistoryOfAParticipant() {
        for (var base : everyKind()) {
            for (var destination : List.of(ParticipantRole.WITHDRAWN, ParticipantRole.DISQUALIFIED)) {
                assertChanged(base, base.exitCompetition(destination), "role", destination, "online", base.connected(),
                        "ready", false, "revivalCharges", 0, "monsterCooldownNanos", 0L,
                        "wallet", MonsterWallet.EMPTY, "lifeHumanNanos", 0L,
                        "entering", false, "threat", HumanThreat.NONE, "huntLocks", Map.of(), "merchant", MerchantRecord.NONE,
                        "sortie", Sortie.NONE, "shelterWaived", false, "trophies", Trophies.NONE);
            }
        }
        assertThrows(IllegalArgumentException.class, () -> human().exitCompetition(ParticipantRole.LOBBY));
    }

    @Test void withRecordOfCarriesTheRoundsDeeds() {
        var rebuilt = human().withRecordOf(deployed());
        assertEquals(DEEDS, rebuilt.deeds());
        assertEquals(Optional.of(STRONGHOLD), rebuilt.deeds().strongholdReached());
        assertEquals(Deeds.NONE, human().deeds());
    }

    /** Every component not named in {@code changes} must be equal in both; each named one must hold its new value. */
    private static void assertChanged(Participant before, Participant after, Object... changes) {
        assertEquals(0, changes.length % 2, "changes come as name/value pairs");
        var expected = new LinkedHashMap<String, Object>();
        for (int i = 0; i < changes.length; i += 2) expected.put((String) changes[i], changes[i + 1]);
        var seen = new java.util.HashSet<String>();
        for (var component : Participant.class.getRecordComponents()) {
            String name = component.getName();
            seen.add(name);
            Object actual = value(after, name);
            if (expected.containsKey(name)) assertEquals(expected.get(name), actual, "component " + name + " should have been changed");
            else assertEquals(value(before, name), actual, "component " + name + " must be carried over");
        }
        assertTrue(seen.containsAll(expected.keySet()), "unknown component in " + expected.keySet());
    }

    private static Object value(Participant participant, String component) {
        try {
            return Participant.class.getMethod(component).invoke(participant);
        } catch (IllegalAccessException | NoSuchMethodException | InvocationTargetException failure) {
            throw new AssertionError(failure);
        }
    }

    private static boolean isDefault(Object value) {
        if (value == null) return true;
        if (value instanceof Number number) return number.longValue() == 0;
        if (value instanceof Boolean flag) return !flag;
        if (value instanceof Collection<?> collection) return collection.isEmpty();
        if (value instanceof Map<?, ?> map) return map.isEmpty();
        if (value instanceof Enum<?> constant) return constant.ordinal() == 0;
        return value.equals(Sortie.NONE) || value.equals(MerchantRecord.NONE) || value.equals(HumanThreat.NONE)
                || value.equals(MonsterWallet.EMPTY) || value.equals(Trophies.NONE) || value.equals(MonsterKills.NONE);
    }
}
