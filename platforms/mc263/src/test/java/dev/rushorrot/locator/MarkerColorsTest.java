package dev.rushorrot.locator;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import java.util.*;
import net.minecraft.util.ARGB;
import org.junit.jupiter.api.Test;

/** {@link MarkerColors}: gold is the floor totems' alone (issue #115 §2). */
class MarkerColorsTest {
    @Test void goldIsVanillasGoldAt40Degrees() {
        assertEquals(0xFFAA00, MarkerColors.GOLD);
        assertEquals(40f, MarkerColors.hue(MarkerColors.GOLD), 1e-3);
    }

    @Test void thePaletteIsTwelveDistinctColoursClearOfGold() {
        assertEquals(12, MarkerColors.PALETTE.length);
        assertEquals(12, Arrays.stream(MarkerColors.PALETTE).distinct().count());
        for (int rgb : MarkerColors.PALETTE) {
            float hue = MarkerColors.hue(rgb);
            assertTrue(Float.isNaN(hue) || !MarkerColors.inBand(hue), Integer.toHexString(rgb));
            assertEquals(rgb, MarkerColors.avoidGold(rgb), "Nothing to move: " + Integer.toHexString(rgb));
        }
    }

    @Test void aGoldishColourIsPushedToTheNearerEdgeOfFiveToSeventyFiveDegrees() {
        int gold = MarkerColors.avoidGold(MarkerColors.GOLD);
        assertFalse(MarkerColors.inBand(MarkerColors.hue(gold)), Integer.toHexString(gold));
        int orange = MarkerColors.avoidGold(0xFF8000); // 30°: nearer the red edge
        assertTrue(MarkerColors.hue(orange) <= 5.01f && MarkerColors.hue(orange) > 0, Float.toString(MarkerColors.hue(orange)));
        assertEquals(0xFF, orange >> 16 & 0xFF, "Brightness kept");
        int yellow = MarkerColors.avoidGold(0xFFFF00); // 60°: nearer the green edge
        assertTrue(MarkerColors.hue(yellow) >= 74.99f && MarkerColors.hue(yellow) < 80, Float.toString(MarkerColors.hue(yellow)));
    }

    @Test void coloursOutsideTheBandOrOnItsEdgeAndGreysStayAsTheyAre() {
        for (int rgb : new int[] {0x0000FF, 0x00FF00, 0xFF0000, 0xAA00FF, 0x808080, 0xFFFFFF, 0x000000}) {
            assertEquals(rgb, MarkerColors.avoidGold(rgb), Integer.toHexString(rgb));
        }
        // Exactly 5° and 75°: on the band's edges, which are outside.
        assertEquals(5f, MarkerColors.hue(0xCC1100), 1e-3);
        assertEquals(0xCC1100, MarkerColors.avoidGold(0xCC1100));
        assertEquals(75f, MarkerColors.hue(0x99CC00), 1e-3);
        assertEquals(0x99CC00, MarkerColors.avoidGold(0x99CC00));
    }

    @Test void theVanillaColourIsTheClientsDefaultFromTheUuid() {
        var id = UUID.randomUUID();
        assertEquals(ARGB.setBrightness(ARGB.color(255, id.hashCode()), 0.9f) & 0xFFFFFF, MarkerColors.vanilla(id));
    }

    @Test void noFallbackIsEverGoldish() {
        var random = new Random(115);
        for (int i = 0; i < 5_000; i++) {
            var id = new UUID(random.nextLong(), random.nextLong());
            int own = MarkerColors.vanilla(id), fallback = MarkerColors.fallback(id);
            float hue = MarkerColors.hue(fallback);
            if (Float.isNaN(hue)) continue;
            assertFalse(MarkerColors.inBand(hue), Integer.toHexString(own) + " -> " + Integer.toHexString(fallback));
            if (!MarkerColors.inBand(MarkerColors.hue(own))) assertEquals(own, fallback, "Clear of gold: unchanged");
        }
    }

    @Test void participantsTakeThePaletteInJoinOrderAndEveryoneElseTheirFallback() {
        var ids = new ArrayList<UUID>();
        var players = new LinkedHashMap<UUID, Participant>();
        for (int i = 0; i < 14; i++) {
            var id = new UUID(0, 100 - i); // Ids in the reverse of the join order: the order is the join order's.
            ids.add(id);
            players.put(id, participant(id, ParticipantRole.HUMAN_ACTIVE));
        }
        var lobby = new UUID(0, 1);
        players.put(lobby, participant(lobby, ParticipantRole.LOBBY));
        var round = new RoundSnapshot(UUID.randomUUID(), 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                0, 0, players, false, false, null, RoundCommons.EMPTY, false, ids);
        for (int i = 0; i < 12; i++) assertEquals(MarkerColors.PALETTE[i], MarkerColors.of(round, ids.get(i)), "Slot " + i);
        assertEquals(MarkerColors.fallback(ids.get(12)), MarkerColors.of(round, ids.get(12)), "Past the palette");
        assertEquals(MarkerColors.fallback(lobby), MarkerColors.of(round, lobby), "Still in the lobby");
        var stranger = UUID.randomUUID();
        assertEquals(MarkerColors.fallback(stranger), MarkerColors.of(round, stranger), "No participant");
    }

    static Participant participant(UUID id, ParticipantRole role) {
        boolean lobby = role == ParticipantRole.LOBBY;
        return new Participant(id, "P", role, true, false, 0, lobby ? -1 : 0, lobby ? 0 : 1, 0, MonsterRole.ZOMBIE,
                MonsterDimension.OVERWORLD, 0, role == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0, Map.of(), MonsterWallet.EMPTY, 0, false);
    }
}
