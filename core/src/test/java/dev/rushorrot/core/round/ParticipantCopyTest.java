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
    private static final WitchRecord WITCH = new WitchRecord(true, 1, Map.of(ShopOffer.IRON_BUCKET, 1), true, 0);
    private static final Trophy HELD = new Trophy(new UUID(7, 1), QUARRY, "Quarry", 3, "nether", 400, "\"held\"", "skin");
    private static final Trophy CARRIED = new Trophy(new UUID(7, 2), OTHER, "Other", 1, "end", 300, "\"carried\"", "");
    private static final Trophies TROPHIES = new Trophies(List.of(HELD), 2, List.of(CARRIED));
    private static final Map<UUID, Long> LOCKS = Map.of(HUNTED_1, 800L, HUNTED_2, 200L);
    private static final PlayerSkin SKIN = new PlayerSkin("textures", "signature");
    private static final MonsterKills KILLS = new MonsterKills(2, 900);
    private static final StrongholdPlace STRONGHOLD = new StrongholdPlace(1_200, 30, -640);

    /** A monster out on a sortie that is still landing: every field but {@code ready} differs from its default. */
    private static Participant deployed() {
        return new Participant(ID, "Alpha", ParticipantRole.MONSTER_DEPLOYED, false, false,
                9_000, 500, 3, 4, MonsterRole.SKELETON, 7_000, 5,
                Map.of(MonsterSkill.SKELETON_QUIVER, 123_456L), WALLET, 2_000, true, THREAT, LOCKS, WITCH,
                Sortie.onto(QUARRY, 3), true, TROPHIES, SKIN, KILLS, STRONGHOLD);
    }

    /** A ready lobby player, online, with leftovers from an earlier monster identity. */
    private static Participant lobby(int lifeSequence) {
        return new Participant(ID, "Bravo", ParticipantRole.LOBBY, true, true,
                8_000, 400, lifeSequence, 5, MonsterRole.CREEPER, 6_000, 4,
                Map.of(MonsterSkill.SKELETON_QUIVER, 654_321L), WALLET, 1_500, false, THREAT, LOCKS, WITCH,
                Sortie.NONE, true, TROPHIES);
    }

    /** A human mid-life, online, whose shelter was never waived. */
    private static Participant human() {
        return new Participant(ID, "Charlie", ParticipantRole.HUMAN_ACTIVE, true, false,
                7_000, 600, 2, 3, MonsterRole.ZOMBIE, 5_000, 6,
                Map.of(MonsterSkill.SKELETON_QUIVER, 222L), WALLET, 1_000, false,
                THREAT, LOCKS, WITCH, Sortie.NONE, false, TROPHIES);
    }

    /** A camp monster with a paused sortie and revival supplies on order, online and fully admitted. */
    private static Participant camp() {
        return new Participant(ID, "Delta", ParticipantRole.MONSTER_LOBBY, true, false,
                6_000, 300, 2, 2, MonsterRole.ZOMBIE, 4_000, 3,
                Map.of(MonsterSkill.SKELETON_QUIVER, 333L), WALLET, 500, false, THREAT, LOCKS, WITCH,
                new Sortie(Optional.empty(), 3), true, TROPHIES);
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
                "role", ParticipantRole.MONSTER_LOBBY, "sortie", new Sortie(Optional.empty(), 0));
    }

    @Test void withRoleNeverDeploysAMonsterThatHasNoQuarry() {
        for (var base : everyKind()) {
            assertThrows(IllegalArgumentException.class, () -> base.withRole(ParticipantRole.MONSTER_DEPLOYED));
        }
    }

    @Test void deployedOnSetsTheRoleAndTheSortieTogether() {
        var onto = new Sortie(Optional.of(OTHER), 2);
        assertChanged(lobby(2), lobby(2).deployedOn(onto),
                "role", ParticipantRole.MONSTER_DEPLOYED, "ready", false, "sortie", onto, "shelterWaived", false);
        var base = deployed();
        assertChanged(base, base.deployedOn(onto), "sortie", onto, "shelterWaived", false);
        assertThrows(IllegalArgumentException.class, () -> camp().deployedOn(new Sortie(Optional.empty(), 3)),
                "A paused sortie has no quarry to be out on");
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

    @Test void monsterLobbyKeepsAPausedSortieOnlyForAParkedBody() {
        var base = deployed();
        assertChanged(base, base.monsterLobby(1_234), "role", ParticipantRole.MONSTER_LOBBY, "monsterCooldownNanos", 1_234L,
                "entering", false, "sortie", new Sortie(Optional.empty(), 3));
        var unparked = base.withWallet(OTHER_WALLET);
        assertChanged(unparked, unparked.monsterLobby(1_234), "role", ParticipantRole.MONSTER_LOBBY,
                "monsterCooldownNanos", 1_234L, "entering", false, "sortie", Sortie.NONE);
        var lobby = lobby(2);
        assertChanged(lobby, lobby.monsterLobby(0), "role", ParticipantRole.MONSTER_LOBBY, "ready", false,
                "monsterCooldownNanos", 0L, "sortie", Sortie.NONE);
    }

    @Test void deployMonsterClearsCooldownAndSetsOutOnItsQuarry() {
        var onto = Sortie.onto(OTHER, 4);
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
        for (var sortie : List.of(Sortie.NONE, new Sortie(Optional.empty(), 3))) {
            var failure = assertThrows(IllegalArgumentException.class, () -> new Participant(ID, "Alpha",
                    ParticipantRole.MONSTER_DEPLOYED, true, false, 0, 0, 1, 0, MonsterRole.ZOMBIE, 0, 1,
                    Map.of(), MonsterWallet.EMPTY, 0, false, HumanThreat.NONE, Map.of(), WitchRecord.NONE, sortie));
            assertTrue(failure.getMessage().contains("quarry"), failure.getMessage());
        }
        assertThrows(IllegalArgumentException.class, () -> new Participant(ID, "Alpha", ParticipantRole.MONSTER_DEPLOYED,
                true, false, 0, 0, 1, false, MonsterRole.ZOMBIE, 0, 1), "The short constructors are out on no one");
    }

    @Test void reviveStartsANewLifeThatForgetsTheMonsterAndTheShelterWaiver() {
        // The witch banks what the monster life spent (WALLET's 21) toward her totem trade.
        var supplied = new WitchRecord(true, 3, Map.of(ShopOffer.BONUS_CHEST, 2), false, 21);
        // Online: offline and entering until the platform confirms the landing.
        var base = camp();
        assertChanged(base, base.revive(), "role", ParticipantRole.HUMAN_ACTIVE, "online", false, "lifeSequence", 3,
                "revivalCharges", 1, "monsterCooldownNanos", 0L, "wallet", MonsterWallet.EMPTY, "lifeHumanNanos", 0L,
                "entering", true, "huntLocks", Map.of(), "witch", supplied, "sortie", Sortie.NONE, "shelterWaived", false, "trophies", new Trophies(List.of(), 3, List.of(HELD)));
        // Offline (still entering) stays offline and not entering.
        var away = deployed();
        assertChanged(away, away.revive(), "role", ParticipantRole.HUMAN_ACTIVE, "lifeSequence", 4,
                "revivalCharges", 3, "monsterCooldownNanos", 0L, "wallet", MonsterWallet.EMPTY, "lifeHumanNanos", 0L,
                "entering", false, "huntLocks", Map.of(),
                "witch", new WitchRecord(true, 4, Map.of(ShopOffer.BONUS_CHEST, 2), false, 21),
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
            assertChanged(base, base.withWitch(WitchRecord.NONE), "witch", WitchRecord.NONE);
            assertChanged(base, base.withHuntLocks(Map.of(OTHER, 5L)), "huntLocks", Map.of(OTHER, 5L));
            var found = new StrongholdPlace(-8, 20, 16);
            assertChanged(base, base.withStronghold(found), "stronghold", found);
        }
        for (var base : List.of(deployed(), lobby(2), human())) {
            assertChanged(base, base.withWallet(OTHER_WALLET), "wallet", OTHER_WALLET);
        }
        var deployed = deployed();
        var other = Sortie.onto(OTHER, 2);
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

    @Test void skillCooldownsMergeAndClearOnZero() {
        for (var base : everyKind()) {
            var set = new LinkedHashMap<>(base.monsterSkillReadyAtMillis());
            set.put(MonsterSkill.SKELETON_QUIVER, 77L);
            assertChanged(base, base.withMonsterSkillReadyAt(MonsterSkill.SKELETON_QUIVER, 77), "monsterSkillReadyAtMillis", set);
            var cleared = new LinkedHashMap<>(base.monsterSkillReadyAtMillis());
            cleared.remove(MonsterSkill.SKELETON_QUIVER);
            assertChanged(base, base.withMonsterSkillReadyAt(MonsterSkill.SKELETON_QUIVER, 0), "monsterSkillReadyAtMillis", cleared);
        }
    }

    @Test void exitCompetitionKeepsOnlyTheHistoryOfAParticipant() {
        for (var base : everyKind()) {
            for (var destination : List.of(ParticipantRole.WITHDRAWN, ParticipantRole.DISQUALIFIED)) {
                assertChanged(base, base.exitCompetition(destination), "role", destination, "online", base.connected(),
                        "ready", false, "revivalCharges", 0, "monsterCooldownNanos", 0L,
                        "monsterSkillReadyAtMillis", Map.of(), "wallet", MonsterWallet.EMPTY, "lifeHumanNanos", 0L,
                        "entering", false, "threat", HumanThreat.NONE, "huntLocks", Map.of(), "witch", WitchRecord.NONE,
                        "sortie", Sortie.NONE, "shelterWaived", false, "trophies", Trophies.NONE);
            }
        }
        assertThrows(IllegalArgumentException.class, () -> human().exitCompetition(ParticipantRole.LOBBY));
    }

    @Test void withRecordOfCarriesTheStrongholdFound() {
        var rebuilt = human().withRecordOf(deployed());
        assertEquals(STRONGHOLD, rebuilt.stronghold());
        assertEquals(Optional.of(STRONGHOLD), rebuilt.strongholdFound());
        assertEquals(Optional.empty(), human().strongholdFound());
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
        return value.equals(Sortie.NONE) || value.equals(WitchRecord.NONE) || value.equals(HumanThreat.NONE)
                || value.equals(MonsterWallet.EMPTY) || value.equals(Trophies.NONE) || value.equals(MonsterKills.NONE);
    }
}
