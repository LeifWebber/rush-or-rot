package dev.rushorrot.locator;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.round.TestParticipants;
import java.util.*;
import net.minecraft.util.ARGB;
import org.junit.jupiter.api.Test;

/** {@link MarkerColors}: gold is the floor totems' alone (issue #115 §2), the End's purple the End portals' (末地传送门公布). */
class MarkerColorsTest {
    @Test void goldIsVanillasGoldAt40Degrees() {
        assertEquals(0xFFAA00, MarkerColors.GOLD);
        assertEquals(40f, MarkerColors.hue(MarkerColors.GOLD), 1e-3);
    }

    @Test void endPurpleIsInsideItsOwnBandAndFarFromGold() {
        assertTrue(MarkerColors.END_BAND.contains(MarkerColors.hue(MarkerColors.END_PURPLE)));
        assertFalse(MarkerColors.GOLD_BAND.contains(MarkerColors.hue(MarkerColors.END_PURPLE)));
    }

    @Test void thePaletteIsNineDistinctColoursClearOfBothBands() {
        assertEquals(9, MarkerColors.PALETTE.length);
        assertEquals(9, Arrays.stream(MarkerColors.PALETTE).distinct().count());
        for (int rgb : MarkerColors.PALETTE) {
            float hue = MarkerColors.hue(rgb);
            assertTrue(Float.isNaN(hue) || !MarkerColors.GOLD_BAND.contains(hue) && !MarkerColors.END_BAND.contains(hue),
                    Integer.toHexString(rgb));
            assertEquals(rgb, MarkerColors.GOLD_BAND.avoid(rgb), "Nothing to move: " + Integer.toHexString(rgb));
            assertEquals(rgb, MarkerColors.END_BAND.avoid(rgb), "Nothing to move: " + Integer.toHexString(rgb));
        }
    }

    @Test void aPurplishColourIsPushedToTheNearerEdgeOfTwoFiftyToThreeThirtyDegrees() {
        int purple = MarkerColors.END_BAND.avoid(MarkerColors.END_PURPLE); // 275°: nearer the blue edge
        assertTrue(MarkerColors.hue(purple) <= 250.01f && MarkerColors.hue(purple) > 240, Float.toString(MarkerColors.hue(purple)));
        int magenta = MarkerColors.END_BAND.avoid(0xFF40D0); // 311°: nearer the rose edge
        assertTrue(MarkerColors.hue(magenta) >= 329.99f && MarkerColors.hue(magenta) < 340, Float.toString(MarkerColors.hue(magenta)));
    }

    @Test void aGoldishColourIsPushedToTheNearerEdgeOfFiveToSeventyFiveDegrees() {
        int gold = MarkerColors.GOLD_BAND.avoid(MarkerColors.GOLD);
        assertFalse(MarkerColors.GOLD_BAND.contains(MarkerColors.hue(gold)), Integer.toHexString(gold));
        int orange = MarkerColors.GOLD_BAND.avoid(0xFF8000); // 30°: nearer the red edge
        assertTrue(MarkerColors.hue(orange) <= 5.01f && MarkerColors.hue(orange) > 0, Float.toString(MarkerColors.hue(orange)));
        assertEquals(0xFF, orange >> 16 & 0xFF, "Brightness kept");
        int yellow = MarkerColors.GOLD_BAND.avoid(0xFFFF00); // 60°: nearer the green edge
        assertTrue(MarkerColors.hue(yellow) >= 74.99f && MarkerColors.hue(yellow) < 80, Float.toString(MarkerColors.hue(yellow)));
    }

    @Test void coloursOutsideTheBandOrOnItsEdgeAndGreysStayAsTheyAre() {
        for (int rgb : new int[] {0x0000FF, 0x00FF00, 0xFF0000, 0xAA00FF, 0x808080, 0xFFFFFF, 0x000000}) {
            assertEquals(rgb, MarkerColors.GOLD_BAND.avoid(rgb), Integer.toHexString(rgb));
        }
        // Exactly 5° and 75°: on the band's edges, which are outside.
        assertEquals(5f, MarkerColors.hue(0xCC1100), 1e-3);
        assertEquals(0xCC1100, MarkerColors.GOLD_BAND.avoid(0xCC1100));
        assertEquals(75f, MarkerColors.hue(0x99CC00), 1e-3);
        assertEquals(0x99CC00, MarkerColors.GOLD_BAND.avoid(0x99CC00));
    }

    @Test void theVanillaColourIsTheClientsDefaultFromTheUuid() {
        var id = UUID.randomUUID();
        assertEquals(ARGB.setBrightness(ARGB.color(255, id.hashCode()), 0.9f) & 0xFFFFFF, MarkerColors.vanilla(id));
    }

    @Test void noFallbackIsEverGoldishOrEndPurple() {
        var random = new Random(115);
        for (int i = 0; i < 5_000; i++) {
            var id = new UUID(random.nextLong(), random.nextLong());
            int own = MarkerColors.vanilla(id), fallback = MarkerColors.fallback(id);
            float hue = MarkerColors.hue(fallback);
            if (Float.isNaN(hue)) continue;
            String change = Integer.toHexString(own) + " -> " + Integer.toHexString(fallback);
            assertFalse(MarkerColors.GOLD_BAND.contains(hue), change);
            assertFalse(MarkerColors.END_BAND.contains(hue), change);
            float ownHue = MarkerColors.hue(own);
            if (!MarkerColors.GOLD_BAND.contains(ownHue) && !MarkerColors.END_BAND.contains(ownHue)) {
                assertEquals(own, fallback, "Clear of both bands: unchanged");
            }
        }
    }

    @Test void participantsTakeThePaletteInJoinOrderAndEveryoneElseTheirFallback() {
        var ids = new ArrayList<UUID>();
        var players = new LinkedHashMap<UUID, Participant>();
        int past = MarkerColors.PALETTE.length;
        for (int i = 0; i < past + 2; i++) {
            var id = new UUID(0, 100 - i); // Ids in the reverse of the join order: the order is the join order's.
            ids.add(id);
            players.put(id, participant(id, ParticipantRole.HUMAN_ACTIVE));
        }
        var lobby = new UUID(0, 1);
        players.put(lobby, participant(lobby, ParticipantRole.LOBBY));
        var round = new RoundSnapshot(UUID.randomUUID(), 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE,
                0, 0, players, false, false, null, RoundCommons.EMPTY, false, ids);
        for (int i = 0; i < past; i++) assertEquals(MarkerColors.PALETTE[i], MarkerColors.of(round, ids.get(i)), "Slot " + i);
        assertEquals(MarkerColors.fallback(ids.get(past)), MarkerColors.of(round, ids.get(past)), "Past the palette");
        assertEquals(MarkerColors.fallback(lobby), MarkerColors.of(round, lobby), "Still in the lobby");
        var stranger = UUID.randomUUID();
        assertEquals(MarkerColors.fallback(stranger), MarkerColors.of(round, stranger), "No participant");
    }

    static Participant participant(UUID id, ParticipantRole role) {
        boolean lobby = role == ParticipantRole.LOBBY;
        return TestParticipants.inRole(role, r -> Participant.of(id, "P", d -> {
            d.role = r; d.online = true; d.joinedAtChallengeNanos = lobby ? -1 : 0; d.lifeSequence = lobby ? 0 : 1;
            d.monsterDeploymentSequence = role == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0;
        }));
    }
}
