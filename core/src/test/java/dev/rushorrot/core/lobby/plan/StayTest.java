package dev.rushorrot.core.lobby.plan;

import static dev.rushorrot.core.lobby.plan.LobbyFunction.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** How the camp's altar and assembly are reached, read from the plan, and the one place that words it. */
class StayTest {
    private static final Seat.Bed BED = new Seat.Bed(new Cell(20, 64, -15));
    private static final Seat.Ride CUSHION = new Seat.Ride(new Point(25.5, 65, -14.5, 0), 1);

    private static LobbyPlanTest.Draft altar(Seat... seats) {
        var draft = new LobbyPlanTest.Draft();
        if (seats.length > 0) draft.seats.put(ALTAR_PAD, List.of(seats));
        return draft;
    }

    @Test void aFunctionOfZonesAloneIsStoodOn() {
        assertEquals(Stay.STAND, Stay.of(altar().build(), ALTAR_PAD));
        assertEquals(Stay.STAND, Stay.of(altar().build(), ASSEMBLY));
    }

    @Test void aFunctionOfBedsAloneIsLainIn() {
        var draft = altar(BED);
        draft.zones.remove(ALTAR_PAD);
        assertEquals(Stay.LIE, Stay.of(draft.build(), ALTAR_PAD));
    }

    @Test void aFunctionOfRidesAloneIsSatAt() {
        var draft = altar(CUSHION, new Seat.Ride(new Point(27.5, 65, -14.5, 0), 2));
        draft.zones.remove(ALTAR_PAD);
        assertEquals(Stay.SIT, Stay.of(draft.build(), ALTAR_PAD));
    }

    @Test void zonesAndSeatsTogetherAreStayedAt() {
        assertEquals(Stay.ANY, Stay.of(altar(BED).build(), ALTAR_PAD), "A pad and a bed");
        assertEquals(Stay.ANY, Stay.of(altar(CUSHION).build(), ALTAR_PAD), "A pad and a cushion");
    }

    @Test void bedsAndRidesTogetherAreStayedAt() {
        var draft = altar(BED, CUSHION);
        draft.zones.remove(ALTAR_PAD);
        assertEquals(Stay.ANY, Stay.of(draft.build(), ALTAR_PAD));
    }

    @Test void aFunctionWithNothingBoundIsStayedAt() {
        assertEquals(Stay.ANY, Stay.of(altar().build(), RULES), "A lectern has neither zones nor seats");
    }

    @Test void anEmptyFloorIsNoZone() {
        var draft = altar(BED);
        draft.zones.put(ALTAR_PAD, List.of(new Zone.Floor(Set.of())));
        assertEquals(Stay.LIE, Stay.of(draft.build(), ALTAR_PAD));
    }

    @Test void everyShapeHasItsOwnWords() {
        assertEquals("站上祭坛", Stay.STAND.onto("祭坛"));
        assertEquals("躺上祭坛的床", Stay.LIE.onto("祭坛"));
        assertEquals("坐上祭坛的席位", Stay.SIT.onto("祭坛"));
        assertEquals("到祭坛待够时间", Stay.ANY.onto("祭坛"));
        assertEquals("站上祭坛 4 秒", Stay.STAND.onto("祭坛", "4 秒"));
        assertEquals("躺上祭坛的床 4 秒", Stay.LIE.onto("祭坛", "4 秒"));
        assertEquals("坐上祭坛的席位 4 秒", Stay.SIT.onto("祭坛", "4 秒"));
        assertEquals("在祭坛待满 4 秒", Stay.ANY.onto("祭坛", "4 秒"));
        assertEquals("在集结区站 4 秒", Stay.STAND.within("集结区", "4 秒"));
        assertEquals("躺上集结区的床 4 秒", Stay.LIE.within("集结区", "4 秒"));
        assertEquals("坐上集结区的席位 4 秒", Stay.SIT.within("集结区", "4 秒"));
        assertEquals("在集结区待满 4 秒", Stay.ANY.within("集结区", "4 秒"));
    }

    /**
     * The words for standing on the altar live in {@link Stay} alone. Anything else that says it is either worded for one
     * seat already ({@code PlayerFeedback.facilityTip} names the seat it points to) or about the pad area on purpose
     * ({@code SeatPlacement.fullness}); a new hard-coded line has to join them here knowingly.
     */
    @Test void noPlayerTextHardCodesStandingOnTheAltar() throws IOException {
        var roots = List.of(Path.of("src/main/java"), Path.of("../platforms/mc263/src/main/java"));
        var found = new java.util.TreeSet<String>();
        for (var root : roots) {
            if (!Files.isDirectory(root)) continue;
            try (var files = Files.walk(root)) {
                for (var file : files.filter(f -> f.toString().endsWith(".java")).collect(Collectors.toList()))
                    if (Files.readString(file).contains("站上祭坛")) found.add(file.getFileName().toString());
            }
        }
        assertEquals(Set.of("Stay.java", "PlayerFeedback.java", "SeatPlacement.java"), found);
    }
}
