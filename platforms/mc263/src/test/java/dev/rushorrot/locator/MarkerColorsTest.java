package dev.rushorrot.locator;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.round.TestParticipants;
import java.util.*;
import net.minecraft.util.ARGB;
import org.junit.jupiter.api.Test;

/**
 * {@link MarkerColors}: gold is the floor totems' alone (issue #115 §2), the End's purple the End portals' (末地传送门公布),
 * the deep red the nether fortresses' (下界要塞的发现与公布).
 */
class MarkerColorsTest {
    @Test void goldIsVanillasGoldAt40Degrees() {
        assertEquals(0xFFAA00, MarkerColors.GOLD);
        assertEquals(40f, MarkerColors.hue(MarkerColors.GOLD), 1e-3);
    }

    @Test void endPurpleIsInsideItsOwnBandAndFarFromGold() {
        assertTrue(MarkerColors.END_BAND.contains(MarkerColors.hue(MarkerColors.END_PURPLE)));
        assertFalse(MarkerColors.GOLD_BAND.contains(MarkerColors.hue(MarkerColors.END_PURPLE)));
    }

    @Test void fortressRedIsADeepRedInsideItsOwnBandAndClearOfTheOthers() {
        float hue = MarkerColors.hue(MarkerColors.FORTRESS_RED);
        assertTrue(hue > 350 && hue < 360, Float.toString(hue));
        assertTrue(MarkerColors.FORTRESS_BAND.contains(hue));
        assertFalse(MarkerColors.GOLD_BAND.contains(hue));
        assertFalse(MarkerColors.END_BAND.contains(hue));
    }

    @Test void theFortressBandWrapsThroughZeroAndLeavesNoGapBetweenTheBands() {
        for (float hue : new float[] {321, 340, 359.5f, 0, 4, 5, 9}) assertTrue(MarkerColors.FORTRESS_BAND.contains(hue), Float.toString(hue));
        for (float hue : new float[] {319, 10.5f, 120, 200}) assertFalse(MarkerColors.FORTRESS_BAND.contains(hue), Float.toString(hue));
        // Every hue from the End's band's low edge round through 0° to gold's high edge is kept, the edges between included.
        for (float hue = 250.5f; hue < 435; hue += .5f) assertTrue(MarkerColors.reserved(hue % 360), Float.toString(hue % 360));
        for (float hue = 75.5f; hue < 250; hue += .5f) assertFalse(MarkerColors.reserved(hue), Float.toString(hue));
    }

    @Test void thePaletteIsNineDistinctColoursClearOfEveryBand() {
        assertEquals(9, MarkerColors.PALETTE.length);
        assertEquals(9, Arrays.stream(MarkerColors.PALETTE).distinct().count());
        for (int rgb : MarkerColors.PALETTE) {
            float hue = MarkerColors.hue(rgb);
            assertTrue(Float.isNaN(hue) || !MarkerColors.reserved(hue), Integer.toHexString(rgb));
            assertEquals(rgb, MarkerColors.avoid(rgb), "Nothing to move: " + Integer.toHexString(rgb));
        }
        assertFalse(Arrays.stream(MarkerColors.PALETTE).anyMatch(rgb -> rgb == 0xFF4040 || rgb == 0xFF4080), "No red is a player's");
    }

    /** Far enough apart to tell on the bar: in CIELAB, every two palette colours, and each from the three kept colours. */
    @Test void thePaletteColoursStandApartFromEachOtherAndTheKeptColours() {
        int[] kept = {MarkerColors.GOLD, MarkerColors.END_PURPLE, MarkerColors.FORTRESS_RED};
        for (int i = 0; i < MarkerColors.PALETTE.length; i++) {
            int rgb = MarkerColors.PALETTE[i];
            for (int j = i + 1; j < MarkerColors.PALETTE.length; j++)
                assertTrue(deltaE(rgb, MarkerColors.PALETTE[j]) > 20, Integer.toHexString(rgb) + " / " + Integer.toHexString(MarkerColors.PALETTE[j]));
            for (int other : kept) assertTrue(deltaE(rgb, other) > 30, Integer.toHexString(rgb) + " / " + Integer.toHexString(other));
        }
    }

    @Test void aReddishColourLeavesEveryBandForTheNearestFreeHue() {
        int red = MarkerColors.avoid(0xFF4040); // 0°: 75° away from gold's far edge, 110° from the End's
        float hue = MarkerColors.hue(red);
        assertTrue(hue >= 74.99f && hue < 80, Float.toString(hue));
        int rose = MarkerColors.avoid(0xFF4080); // 340°: nearer the End's far edge
        hue = MarkerColors.hue(rose);
        assertTrue(hue <= 250.01f && hue > 245, Float.toString(hue));
        assertEquals(0xFF, Math.max(rose >> 16 & 0xFF, Math.max(rose >> 8 & 0xFF, rose & 0xFF)), "Brightness kept");
    }

    @Test void aPurplishColourLeavesForTheBlueSideSinceTheRoseSideIsKeptOnThroughRed() {
        int purple = MarkerColors.avoid(MarkerColors.END_PURPLE); // 275°: 25° from 250°, 160° round to 75°
        assertTrue(MarkerColors.hue(purple) <= 250.01f && MarkerColors.hue(purple) > 245, Float.toString(MarkerColors.hue(purple)));
        // 311°: nearer the End band's own rose edge (330°), but past it the fortress band goes on: 61° to 250° is nearest.
        int magenta = MarkerColors.avoid(0xFF40D0);
        assertTrue(MarkerColors.hue(magenta) <= 250.01f && MarkerColors.hue(magenta) > 245, Float.toString(MarkerColors.hue(magenta)));
        assertEquals(0xFF, Math.max(magenta >> 16 & 0xFF, Math.max(magenta >> 8 & 0xFF, magenta & 0xFF)), "Brightness kept");
    }

    @Test void aGoldishColourLeavesForTheGreenSideSinceTheRedSideIsKeptForTheFortresses() {
        int gold = MarkerColors.avoid(MarkerColors.GOLD); // 40°
        assertFalse(MarkerColors.reserved(MarkerColors.hue(gold)), Integer.toHexString(gold));
        assertTrue(MarkerColors.hue(gold) >= 74.99f && MarkerColors.hue(gold) < 80, Float.toString(MarkerColors.hue(gold)));
        // 30°: nearer gold's own red edge (5°), but the fortress band lies past it: 45° to 75° is nearest.
        int orange = MarkerColors.avoid(0xFF8000);
        assertTrue(MarkerColors.hue(orange) >= 74.99f && MarkerColors.hue(orange) < 80, Float.toString(MarkerColors.hue(orange)));
        assertEquals(0xFF, Math.max(orange >> 16 & 0xFF, Math.max(orange >> 8 & 0xFF, orange & 0xFF)), "Brightness kept");
        int yellow = MarkerColors.avoid(0xFFFF00); // 60°: nearer the green edge
        assertTrue(MarkerColors.hue(yellow) >= 74.99f && MarkerColors.hue(yellow) < 80, Float.toString(MarkerColors.hue(yellow)));
    }

    @Test void coloursClearOfEveryBandOrOnTheOuterEdgesAndGreysStayAsTheyAre() {
        for (int rgb : new int[] {0x0000FF, 0x00FF00, 0x00FFFF, 0x808080, 0xFFFFFF, 0x000000}) {
            assertEquals(rgb, MarkerColors.avoid(rgb), Integer.toHexString(rgb));
        }
        // Exactly 75° and 250°: the outer edges of the hues kept, which are outside.
        assertEquals(75f, MarkerColors.hue(0x99CC00), 1e-3);
        assertEquals(0x99CC00, MarkerColors.avoid(0x99CC00));
        assertEquals(250f, MarkerColors.hue(0x2200CC), 1e-3);
        assertEquals(0x2200CC, MarkerColors.avoid(0x2200CC));
        // An edge between two bands is inside the next: 5°, gold's red edge, is the fortresses', and pure red too.
        assertEquals(5f, MarkerColors.hue(0xCC1100), 1e-3);
        for (int rgb : new int[] {0xCC1100, 0xFF0000, 0xAA00FF}) {
            int moved = MarkerColors.avoid(rgb);
            assertNotEquals(rgb, moved, Integer.toHexString(rgb));
            assertFalse(MarkerColors.reserved(MarkerColors.hue(moved)), Integer.toHexString(rgb) + " -> " + Integer.toHexString(moved));
        }
    }

    @Test void theVanillaColourIsTheClientsDefaultFromTheUuid() {
        var id = UUID.randomUUID();
        assertEquals(ARGB.setBrightness(ARGB.color(255, id.hashCode()), 0.9f) & 0xFFFFFF, MarkerColors.vanilla(id));
    }

    @Test void noFallbackIsEverGoldishEndPurpleOrFortressRed() {
        var random = new Random(115);
        for (int i = 0; i < 5_000; i++) {
            var id = new UUID(random.nextLong(), random.nextLong());
            int own = MarkerColors.vanilla(id), fallback = MarkerColors.fallback(id);
            float hue = MarkerColors.hue(fallback);
            if (Float.isNaN(hue)) continue;
            String change = Integer.toHexString(own) + " -> " + Integer.toHexString(fallback);
            assertFalse(MarkerColors.GOLD_BAND.contains(hue), change);
            assertFalse(MarkerColors.END_BAND.contains(hue), change);
            assertFalse(MarkerColors.FORTRESS_BAND.contains(hue), change);
            if (!MarkerColors.reserved(MarkerColors.hue(own))) assertEquals(own, fallback, "Clear of every band: unchanged");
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

    /** CIE76 colour difference of two sRGB colours. */
    private static double deltaE(int a, int b) {
        double[] x = lab(a), y = lab(b);
        return Math.sqrt(Math.pow(x[0] - y[0], 2) + Math.pow(x[1] - y[1], 2) + Math.pow(x[2] - y[2], 2));
    }

    private static double[] lab(int rgb) {
        double r = linear(rgb >> 16 & 0xFF), g = linear(rgb >> 8 & 0xFF), b = linear(rgb & 0xFF);
        double fx = f((0.4124 * r + 0.3576 * g + 0.1805 * b) / 0.95047), fy = f(0.2126 * r + 0.7152 * g + 0.0722 * b),
                fz = f((0.0193 * r + 0.1192 * g + 0.9505 * b) / 1.08883);
        return new double[] {116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz)};
    }

    private static double linear(int channel) {
        double c = channel / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static double f(double t) { return t > 0.008856 ? Math.cbrt(t) : 7.787 * t + 16.0 / 116; }

    static Participant participant(UUID id, ParticipantRole role) {
        boolean lobby = role == ParticipantRole.LOBBY;
        return TestParticipants.inRole(role, r -> Participant.of(id, "P", d -> {
            d.role = r; d.online = true; d.joinedAtChallengeNanos = lobby ? -1 : 0; d.lifeSequence = lobby ? 0 : 1;
            d.monsterDeploymentSequence = role == ParticipantRole.MONSTER_DEPLOYED ? 1 : 0;
        }));
    }
}
