package dev.rushorrot.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class PlaqueLayoutTest {
    @Test void lineWidthTakesTheRoomBesideTheNeighbour() {
        assertEquals(70, PlaqueLayout.lineWidth(2), "Two blocks less a gap");
        assertEquals(110, PlaqueLayout.lineWidth(3));
        assertEquals(PlaqueLayout.WIDEST, PlaqueLayout.lineWidth(Double.POSITIVE_INFINITY), "No neighbour: vanilla's width");
        assertEquals(PlaqueLayout.WIDEST, PlaqueLayout.lineWidth(40));
        assertEquals(PlaqueLayout.NARROWEST, PlaqueLayout.lineWidth(0.5), "Never narrower than a few characters");
    }
    @Test void detailsShowWithinTwelveBlocksAndHideBeyondThirteen() {
        assertTrue(PlaqueLayout.near(false, 12));
        assertFalse(PlaqueLayout.near(false, 12.5), "Not yet shown: twelve blocks");
        assertTrue(PlaqueLayout.near(true, 12.5), "Shown: kept until thirteen");
        assertFalse(PlaqueLayout.near(true, 13.1));
    }
    @Test void theHeadlineStaysPutWhileTheDetailsFitTheRoom() {
        assertEquals(.75, PlaqueLayout.lift(3, 2, false), 1e-9, "Far: the whole room kept free");
        assertEquals(.25, PlaqueLayout.lift(3, 2, true), 1e-9, "Near: two lines filled, the headline where it was");
        assertEquals(0, PlaqueLayout.lift(3, 5, true), 1e-9, "More than the room: the foot on the base, the headline pushed up");
        assertEquals(0, PlaqueLayout.lift(0, 0, false), 1e-9);
        assertThrows(IllegalArgumentException.class, () -> PlaqueLayout.lift(-1, 0, true));
    }
    @Test void aPlaqueGivesUpItsReserveUnderALowCeilingAndStandsAtTheFeetUnderALowerOne() {
        var open = PlaqueLayout.place(Double.POSITIVE_INFINITY, 2, 1, 1);
        assertEquals(new PlaqueLayout.Placement(false, 2), open, "Open sky: over the head, the whole reserve");
        // A person stand's plaque: a headline over two reserved lines needs the third block up free.
        double third = 3 - PlaqueLayout.OVER_HEAD, slab = 2.5 - PlaqueLayout.OVER_HEAD, second = 2 - PlaqueLayout.OVER_HEAD;
        assertEquals(open, PlaqueLayout.place(third, 2, 1, 2), "A ceiling three blocks up leaves all of it");
        assertEquals(open, PlaqueLayout.place(PlaqueLayout.ROOMY - PlaqueLayout.OVER_HEAD, 2, 1, 2), "Exactly the room it takes");
        assertEquals(new PlaqueLayout.Placement(false, 0), PlaqueLayout.place(slab, 2, 1, 0),
                "A slab in the third block: the headline alone fits, right over the head");
        assertEquals(new PlaqueLayout.Placement(true, 1), PlaqueLayout.place(slab, 2, 1, 1),
                "The same slab over a headline and a detail: no room, so at the feet, the headline one line up");
        assertEquals(new PlaqueLayout.Placement(false, 1), PlaqueLayout.place(2 * PlaqueLayout.LINE, 2, 1, 1),
                "Room for two of three lines: the reserve shrinks to what the details take");
        assertEquals(new PlaqueLayout.Placement(true, 2), PlaqueLayout.place(second, 2, 1, 2), "A block right over the head: at the feet");
        assertEquals(new PlaqueLayout.Placement(true, 0), PlaqueLayout.place(-1, 1, 2, 0));
        // Details beyond the reserve push the headline up, so they need their own room too.
        assertEquals(new PlaqueLayout.Placement(false, 1), PlaqueLayout.place(4 * PlaqueLayout.LINE, 1, 1, 3));
        assertEquals(new PlaqueLayout.Placement(true, 3), PlaqueLayout.place(3 * PlaqueLayout.LINE, 1, 1, 3));
        assertThrows(IllegalArgumentException.class, () -> PlaqueLayout.place(1, -1, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> PlaqueLayout.place(1, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> PlaqueLayout.place(Double.NaN, 0, 1, 0));
    }
    @Test void widthsAreThe263ClientsGlyphs() {
        assertEquals(6 * 3 + 4 + 9, PlaqueLayout.width("Abc 中"), "Most ASCII six pixels, a space four, a Chinese character nine");
        assertEquals(6 * 8 + 2 * 3, PlaqueLayout.width("1:23:45.678"), "Digits six, colon and point two");
        assertEquals(2 + 3 + 4, PlaqueLayout.width("il" + "t"));
        assertEquals(4 + 2 + 4, PlaqueLayout.width(" · "));
    }
    @Test void phrasesShareALineWhileTheyFitAndNeverSplit() {
        // 第 4 轮 (9+4+6+4+9 = 32), 1:23:45 (6*5+2*2 = 34), 已守擂 4 轮 (27+4+6+4+9 = 50); a separator is 10.
        var podium = List.of("第 4 轮", "1:23:45", "已守擂 4 轮");
        assertEquals(List.of(3), PlaqueLayout.pack(podium, " · ", 200), "Wide enough: one line");
        assertEquals(List.of(2, 1), PlaqueLayout.pack(podium, " · ", 76), "32 + 10 + 34 fits 76; the third phrase starts a line");
        assertEquals(List.of(1, 1, 1), PlaqueLayout.pack(podium, " · ", 60));
        assertEquals(List.of(1), PlaqueLayout.pack(List.of("第一个屠龙通关的人将站上颁奖台"), "", 60), "A phrase wider than the room stays whole");
        assertEquals(List.of(1, 1), PlaqueLayout.pack(List.of("苦力怕", "只追三星以上"), "", 70), "81 > 70: broken between the two words");
        assertThrows(IllegalArgumentException.class, () -> PlaqueLayout.pack(List.of(), " · ", 100));
    }
}
