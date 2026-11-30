package dev.hardrush.locator;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.round.*;
import java.util.*;
import net.minecraft.util.ARGB;
import org.junit.jupiter.api.Test;

/** {@link TotemWaypoints}: who sees which floor totem, and a holder's colour (issue #110 §4). */
class TotemWaypointsTest {
    private static final String OVERWORLD = "minecraft:overworld", NETHER = "minecraft:the_nether";
    private static final UUID ROUND = UUID.randomUUID();
    private static final UUID VICTIM = UUID.randomUUID(), HUMAN = UUID.randomUUID(), HUNTER = UUID.randomUUID(),
            CAMP = UUID.randomUUID(), OFFLINE = UUID.randomUUID();
    private static final UUID TOKEN = UUID.randomUUID(), OTHER = UUID.randomUUID();
    private static final TotemPlace PLACE = new TotemPlace(OVERWORLD, 10, 64, -20);
    private static final TotemPlace DEEP = new TotemPlace(NETHER, 1, 40, 1);

    private static Participant participant(UUID id, ParticipantRole role, boolean online, int life) {
        return new Participant(id, "P", role, online, false, 0, 0, life, 0, MonsterRole.ZOMBIE, MonsterDimension.OVERWORLD,
                0, role == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0, Map.of(), MonsterWallet.EMPTY, 0, false);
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

    // ---- A holder's colour ----

    private static float distanceFromGold(int rgb) {
        float d = Math.abs(TotemWaypoints.hue(rgb) - TotemWaypoints.hue(TotemWaypoints.GOLD)) % 360f;
        return d > 180 ? 360 - d : d;
    }

    @Test void goldIsVanillasGoldAt40Degrees() {
        assertEquals(0xFFAA00, TotemWaypoints.GOLD);
        assertEquals(40f, TotemWaypoints.hue(TotemWaypoints.GOLD), 1e-3);
    }

    @Test void aGoldishColourIsPushedToTheNearerEdgeKeepingItsBrightness() {
        int gold = TotemWaypoints.avoidGold(TotemWaypoints.GOLD);
        assertTrue(distanceFromGold(gold) >= TotemWaypoints.GOLD_HUE_MARGIN - 1e-3, Integer.toHexString(gold));
        int orange = TotemWaypoints.avoidGold(0xFF8000); // 30°: nearer the red edge
        assertTrue(TotemWaypoints.hue(orange) <= 15.01f && TotemWaypoints.hue(orange) > 10, Float.toString(TotemWaypoints.hue(orange)));
        assertEquals(0xFF, orange >> 16 & 0xFF, "Brightness kept");
        int yellow = TotemWaypoints.avoidGold(0xFFFF00); // 60°: nearer the green edge
        assertTrue(TotemWaypoints.hue(yellow) >= 64.99f && TotemWaypoints.hue(yellow) < 70, Float.toString(TotemWaypoints.hue(yellow)));
    }

    @Test void coloursOutsideTheBandOrOnItsEdgeAndGreysStayAsTheyAre() {
        for (int rgb : new int[] {0x0000FF, 0x00FF00, 0xFF0000, 0xAA00FF, 0x808080, 0xFFFFFF, 0x000000}) {
            assertEquals(rgb, TotemWaypoints.avoidGold(rgb), Integer.toHexString(rgb));
        }
        // Exactly 15° and 65°: on the band's edges, which are outside.
        assertEquals(15f, TotemWaypoints.hue(0xFC3F00), 1e-3);
        assertEquals(0xFC3F00, TotemWaypoints.avoidGold(0xFC3F00));
        assertEquals(65f, TotemWaypoints.hue(0xDCF000), 1e-3);
        assertEquals(0xDCF000, TotemWaypoints.avoidGold(0xDCF000));
    }

    @Test void theOwnColourIsTheTeamsOrTheClientsDefaultFromTheUuid() {
        var id = UUID.randomUUID();
        assertEquals(ARGB.setBrightness(ARGB.color(255, id.hashCode()), 0.9f) & 0xFFFFFF, TotemWaypoints.ownColor(id, Optional.empty()));
        assertEquals(0x5555FF, TotemWaypoints.ownColor(id, Optional.of(0x5555FF)));
    }

    @Test void noHolderIsEverDrawnInGold() {
        var random = new Random(110);
        for (int i = 0; i < 2_000; i++) {
            var id = new UUID(random.nextLong(), random.nextLong());
            int own = TotemWaypoints.ownColor(id, Optional.empty());
            int holder = TotemWaypoints.avoidGold(own);
            if (Float.isNaN(TotemWaypoints.hue(holder))) continue;
            assertTrue(distanceFromGold(holder) >= TotemWaypoints.GOLD_HUE_MARGIN - 1e-3,
                    Integer.toHexString(own) + " -> " + Integer.toHexString(holder));
            if (distanceFromGold(own) >= TotemWaypoints.GOLD_HUE_MARGIN) assertEquals(own, holder, "Clear of gold: unchanged");
        }
    }
}
