package dev.rushorrot.locator;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.round.TestParticipants;
import java.util.*;
import org.junit.jupiter.api.Test;

/** {@link TotemWaypoints}: who sees which floor totem (issue #110 §4). */
class TotemWaypointsTest {
    private static final String OVERWORLD = "minecraft:overworld", NETHER = "minecraft:the_nether";
    private static final UUID ROUND = UUID.randomUUID();
    private static final UUID VICTIM = UUID.randomUUID(), HUMAN = UUID.randomUUID(), HUNTER = UUID.randomUUID(),
            CAMP = UUID.randomUUID(), OFFLINE = UUID.randomUUID();
    private static final UUID TOKEN = UUID.randomUUID(), OTHER = UUID.randomUUID();
    private static final TotemPlace PLACE = new TotemPlace(OVERWORLD, 10, 64, -20);
    private static final TotemPlace DEEP = new TotemPlace(NETHER, 1, 40, 1);

    private static Participant participant(UUID id, ParticipantRole role, boolean online, int life) {
        return TestParticipants.inRole(role, r -> Participant.of(id, "P", d -> {
            d.role = r; d.online = online; d.joinedAtChallengeNanos = 0; d.lifeSequence = life;
            d.monsterDeploymentSequence = role == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0;
        }));
    }

    private static LooseTotem totem(TotemPlace place) {
        return new LooseTotem(VICTIM, 1, LooseTotem.Source.UNCLAIMED, Optional.empty(), 0, place);
    }

    private static RoundSnapshot round(Map<UUID, LooseTotem> totems, Participant... players) {
        var participants = new LinkedHashMap<UUID, Participant>();
        for (var p : players) participants.put(p.id(), p);
        return new RoundSnapshot(ROUND, 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 0, 0,
                participants, false, false, null, new LinkedHashMap<>(totems));
    }

    private static Participant[] everyone(int victimLife, ParticipantRole victimRole) {
        return new Participant[] {
                participant(VICTIM, victimRole, true, victimLife),
                participant(HUMAN, ParticipantRole.HUMAN_ACTIVE, true, 1),
                participant(HUNTER, ParticipantRole.MONSTER_DEPLOYED, true, 1),
                participant(CAMP, ParticipantRole.MONSTER_LOBBY, true, 1),
                participant(OFFLINE, ParticipantRole.HUMAN_ACTIVE, false, 1)};
    }

    private static Map<UUID, String> allIn(String dimension) {
        var dimensions = new HashMap<UUID, String>();
        for (var id : List.of(VICTIM, HUMAN, HUNTER, CAMP, OFFLINE)) dimensions.put(id, dimension);
        return dimensions;
    }

    @Test void humansAndHuntersInTheTotemsDimensionSeeItAndNobodyElse() {
        var visible = TotemWaypoints.visible(round(Map.of(TOKEN, totem(PLACE)), everyone(1, ParticipantRole.HUMAN_ACTIVE)), allIn(OVERWORLD));
        assertEquals(Map.of(TOKEN, PLACE), visible.get(HUMAN));
        assertEquals(Map.of(TOKEN, PLACE), visible.get(HUNTER));
        assertFalse(visible.containsKey(VICTIM), "The life that released it never takes it back");
        assertFalse(visible.containsKey(CAMP), "A camp monster cannot take it");
        assertFalse(visible.containsKey(OFFLINE), "An offline human is sent nothing");
    }

    @Test void theVictimsNextLifeOrItsMonsterSeeIt() {
        var revived = TotemWaypoints.visible(round(Map.of(TOKEN, totem(PLACE)), everyone(2, ParticipantRole.HUMAN_ACTIVE)), allIn(OVERWORLD));
        assertEquals(Map.of(TOKEN, PLACE), revived.get(VICTIM));
        var hunting = TotemWaypoints.visible(round(Map.of(TOKEN, totem(PLACE)), everyone(1, ParticipantRole.MONSTER_DEPLOYED)), allIn(OVERWORLD));
        assertEquals(Map.of(TOKEN, PLACE), hunting.get(VICTIM));
    }

    @Test void onlyTheTotemsDimensionAndOnlyPlayersOnTheServer() {
        var round = round(Map.of(TOKEN, totem(PLACE), OTHER, totem(DEEP)), everyone(1, ParticipantRole.HUMAN_ACTIVE));
        var dimensions = allIn(OVERWORLD);
        dimensions.put(HUNTER, NETHER);
        dimensions.remove(HUMAN);
        var visible = TotemWaypoints.visible(round, dimensions);
        assertEquals(Map.of(OTHER, DEEP), visible.get(HUNTER), "Only the Nether's totem in the Nether");
        assertFalse(visible.containsKey(HUMAN), "Online in the round but not on the server, or with the locator bar off");
    }

    @Test void aTakenTotemOrAMovedOneReadsFromTheRegistry() {
        var players = everyone(1, ParticipantRole.HUMAN_ACTIVE);
        assertTrue(TotemWaypoints.visible(round(Map.of(), players), allIn(OVERWORLD)).isEmpty(), "Taken or returned: gone for all");
        var moved = new TotemPlace(OVERWORLD, 0, 70, 0);
        var visible = TotemWaypoints.visible(round(Map.of(TOKEN, totem(PLACE).movedTo(moved)), players), allIn(OVERWORLD));
        assertEquals(Map.of(TOKEN, moved), visible.get(HUMAN));
        assertTrue(TotemWaypoints.visible(null, allIn(OVERWORLD)).isEmpty(), "No round, nothing");
    }
}
