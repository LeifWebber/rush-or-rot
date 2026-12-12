package dev.rushorrot.revival;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.revival.TotemAttendance.Stand;
import java.util.*;
import org.junit.jupiter.api.Test;

/** {@link TotemAttendance}: who counts as near a registered loose totem (issue #110). */
class TotemAttendanceTest {
    private static final String OVERWORLD = "minecraft:overworld", NETHER = "minecraft:the_nether";
    private static final UUID ROUND = UUID.randomUUID(), TOKEN = UUID.randomUUID();
    private static final UUID VICTIM = UUID.randomUUID(), PLAYER = UUID.randomUUID();
    /** The totem lies in block (100, 64, 200): its centre is (100.5, 200.5). */
    private static final TotemPlace PLACE = new TotemPlace(OVERWORLD, 100, 64, 200);
    private static final int RADIUS = TotemExpiry.DEFAULT_RADIUS;

    private static Participant participant(UUID id, ParticipantRole role, boolean online, int life) {
        return new Participant(id, "P", role, online, false, 0, 0, life, 0, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD,
                0, role == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0, Map.of(), MonsterWallet.EMPTY, 0, false);
    }

    private static RoundSnapshot round(RulesConfig rules, Participant... players) {
        var participants = new LinkedHashMap<UUID, Participant>();
        for (var p : players) participants.put(p.id(), p);
        var totem = new LooseTotem(VICTIM, 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), 0, PLACE);
        return new RoundSnapshot(ROUND, 1, 1, 0, rules, RoundPhase.RUNNING, PauseReason.NONE, 0, 0, participants,
                false, false, null, Map.of(TOKEN, totem));
    }

    private static RoundSnapshot round(Participant... players) { return round(RulesConfig.defaults(), players); }

    private static boolean near(RoundSnapshot round, UUID who, Stand stand) {
        return TotemAttendance.attended(round, Map.of(who, stand)).contains(TOKEN);
    }

    private static Participant human() { return participant(PLAYER, ParticipantRole.HUMAN_ACTIVE, true, 1); }

    @Test void anOnlineHumanWithinTheRadiusInTheSameDimensionIsNear() {
        assertTrue(near(round(human()), PLAYER, new Stand(OVERWORLD, 100.5, 200.5)));
        assertTrue(near(round(human()), PLAYER, new Stand(OVERWORLD, 100.5 + RADIUS, 200.5)), "The radius itself counts");
        assertFalse(near(round(human()), PLAYER, new Stand(OVERWORLD, 100.5 + RADIUS + .01, 200.5)), "Just beyond it does not");
        double diagonal = RADIUS / Math.sqrt(2);
        assertTrue(near(round(human()), PLAYER, new Stand(OVERWORLD, 100.5 + diagonal - .01, 200.5 + diagonal - .01)),
                "A circle, not a square");
        assertFalse(near(round(human()), PLAYER, new Stand(OVERWORLD, 100.5 + RADIUS - 1, 200.5 + RADIUS - 1)),
                "The square's corner is outside the circle");
    }

    @Test void onlyHorizontalDistanceCountsBecauseAStandHasNoHeight() {
        // A stand carries no height: someone digging straight down to the totem, or high above it, is near.
        assertTrue(near(round(human()), PLAYER, new Stand(OVERWORLD, 100.5, 200.5 - RADIUS)));
    }

    @Test void anotherDimensionIsNeverNearEvenAtTheSameCoordinates() {
        assertFalse(near(round(human()), PLAYER, new Stand(NETHER, 100.5, 200.5)));
    }

    @Test void theLifeThatReleasedItIsNotNearButItsNextLifeAndItsMonsterAre() {
        var owner = participant(VICTIM, ParticipantRole.HUMAN_ACTIVE, true, 1);
        assertFalse(near(round(owner), VICTIM, new Stand(OVERWORLD, 100.5, 200.5)), "The forced-out life itself");
        var revived = participant(VICTIM, ParticipantRole.HUMAN_ACTIVE, true, 2);
        assertTrue(near(round(revived), VICTIM, new Stand(OVERWORLD, 100.5, 200.5)), "A later life may take it");
        var hunting = participant(VICTIM, ParticipantRole.MONSTER_DEPLOYED, true, 1);
        assertTrue(near(round(hunting), VICTIM, new Stand(OVERWORLD, 100.5, 200.5)), "Its monster out hunting may take it");
    }

    @Test void aMonsterOutHuntingIsNearButNotOneInCamp() {
        var deployed = participant(PLAYER, ParticipantRole.MONSTER_DEPLOYED, true, 1);
        assertTrue(near(round(deployed), PLAYER, new Stand(OVERWORLD, 100.5, 200.5)));
        var camp = participant(PLAYER, ParticipantRole.MONSTER_LOBBY, true, 1);
        assertFalse(near(round(camp), PLAYER, new Stand(OVERWORLD, 100.5, 200.5)));
        for (var role : List.of(ParticipantRole.LOBBY, ParticipantRole.TRANSITION_PENDING,
                ParticipantRole.WITHDRAWN, ParticipantRole.DISQUALIFIED)) {
            assertFalse(near(round(participant(PLAYER, role, true, 1)), PLAYER, new Stand(OVERWORLD, 100.5, 200.5)), role.name());
        }
    }

    @Test void anOfflineParticipantOrAPlayerWithoutAStandOrNotInTheRoundIsNotNear() {
        var offline = participant(PLAYER, ParticipantRole.HUMAN_ACTIVE, false, 1);
        assertFalse(near(round(offline), PLAYER, new Stand(OVERWORLD, 100.5, 200.5)), "Offline in the round");
        assertTrue(TotemAttendance.attended(round(human()), Map.of()).isEmpty(), "Not on the server");
        assertFalse(near(round(human()), UUID.randomUUID(), new Stand(OVERWORLD, 100.5, 200.5)), "Not a participant");
    }

    @Test void oneNearPlayerIsEnoughAndRoundsWithoutCoinsReportNobody() {
        var far = participant(UUID.randomUUID(), ParticipantRole.HUMAN_ACTIVE, true, 1);
        var stands = Map.of(far.id(), new Stand(OVERWORLD, 1000, 1000), PLAYER, new Stand(OVERWORLD, 101, 201));
        assertEquals(Set.of(TOKEN), TotemAttendance.attended(round(far, human()), stands));
        var values = new HashMap<>(RulesConfig.defaults().combatValues());
        values.keySet().removeIf(key -> key.startsWith(dev.rushorrot.core.round.MonsterCoins.STARTER));
        var d = RulesConfig.defaults();
        var noCoins = new RulesConfig(d.minecraftVersion(), d.difficulty(), d.generationRule(), values,
                d.startCountdownMillis(), d.successCelebrationMillis(), d.failureDisplayMillis());
        assertTrue(TotemAttendance.attended(round(noCoins, human()), stands).isEmpty(),
                "Totems never return without coins: nothing to report");
    }

    @Test void theRadiusComesFromTheRules() {
        var values = new HashMap<>(RulesConfig.defaults().combatValues());
        values.put(TotemExpiry.RADIUS_KEY, 8.0);
        var d = RulesConfig.defaults();
        var rules = new RulesConfig(d.minecraftVersion(), d.difficulty(), d.generationRule(), values,
                d.startCountdownMillis(), d.successCelebrationMillis(), d.failureDisplayMillis());
        assertTrue(near(round(rules, human()), PLAYER, new Stand(OVERWORLD, 108.5, 200.5)));
        assertFalse(near(round(rules, human()), PLAYER, new Stand(OVERWORLD, 109, 200.5)));
    }
}
