package dev.hardrush.core.lobby.plan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class LandingRulesTest {
    /** Every standing point of {@code box}, nearest its centre first: the slow reference. */
    static List<Point> bruteForce(Zone.Volume volume) {
        var box = volume.box();
        var center = volume.center();
        var all = new ArrayList<Point>();
        for (int y = box.min().y(); y <= box.max().y(); y++)
            for (int z = box.min().z(); z <= box.max().z(); z++)
                for (int x = box.min().x(); x <= box.max().x(); x++) all.add(new Point(x + .5, y, z + .5, 0));
        Comparator<Point> order = Comparator.comparingDouble((Point p) -> distance(p, center))
                .thenComparingDouble(Point::y).thenComparingDouble(Point::z).thenComparingDouble(Point::x);
        all.sort(order);
        return all.subList(0, Math.min(LandingRules.RESTORE_CANDIDATES, all.size()));
    }
    static double distance(Point a, Point b) { return Math.sqrt(Math.pow(a.x() - b.x(), 2) + Math.pow(a.y() - b.y(), 2) + Math.pow(a.z() - b.z(), 2)); }

    static LobbyPlan withAssembly(Zone.Volume volume) {
        var draft = new LobbyPlanTest.Draft();
        draft.bounds = new Box(new Cell(-200, -64, -200), new Cell(200, 300, 200));
        draft.zones.put(LobbyFunction.ASSEMBLY, List.of(volume));
        return draft.build();
    }

    @Test void boxOnlyAssemblyHasRestoreLandingsInsideItNearestFirst() {
        var volume = Zone.box(new Cell(0, 64, -16), 3, 2, 3);
        var plan = withAssembly(volume);
        var candidates = LandingRules.candidates(plan, Landing.RESTORE_READY);
        assertEquals(LandingRules.RESTORE_CANDIDATES, candidates.size());
        for (var p : candidates) assertTrue(volume.contains(p.x(), p.y(), p.z(), false), p.toString());
        for (int i = 1; i < candidates.size(); i++)
            assertTrue(distance(candidates.get(i - 1), volume.center()) <= distance(candidates.get(i), volume.center()));
        assertEquals(new Point(0.5, 64, -15.5, 0), candidates.getFirst());
        assertEquals(bruteForce(volume), candidates);
    }

    @Test void matchesTheReferenceForLargeThinAndEvenBoxes() {
        for (var volume : List.of(Zone.box(new Cell(0, 64, 0), 64, 64, 64),
                new Zone.Volume(new Box(new Cell(3, 70, -9), new Cell(4, 70, -8))),
                new Zone.Volume(new Box(new Cell(0, 10, 0), new Cell(0, 40, 0))),
                new Zone.Volume(new Box(new Cell(-6, 0, 1), new Cell(5, 3, 30)))))
            assertEquals(bruteForce(volume), LandingRules.candidates(withAssembly(volume), Landing.RESTORE_READY), volume.toString());
    }

    static LobbyPlan withAssembly(Zone.Floor floor) {
        var draft = new LobbyPlanTest.Draft();
        draft.bounds = new Box(new Cell(-200, -64, -200), new Cell(200, 300, 200));
        draft.zones.put(LobbyFunction.ASSEMBLY, List.of(floor));
        return draft.build();
    }
    static boolean wholly(Zone zone, Point p) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
            if (!zone.contains(Math.floor(p.x()) + dx + .5, p.y(), Math.floor(p.z()) + dz + .5, false)) return false;
        return true;
    }

    /** Issue #162: stepped one-wide rows, the centre over an aisle; no spot has its 3×3 inside, so the cells nearest the centre. */
    @Test void scatteredRowsLandOnTheirOwnCellsNearestTheCentre() {
        var cells = new HashSet<Cell>();
        for (int row = 0; row < 3; row++) for (int x = -4; x <= 4; x++) if (x != 0) cells.add(new Cell(x, 64 + row, 1 + row * 2));
        var floor = new Zone.Floor(cells);
        assertFalse(floor.contains(floor.center().x(), floor.center().y(), floor.center().z(), false), "The centre is over the aisle");
        var candidates = LandingRules.candidates(withAssembly(floor), Landing.RESTORE_READY);
        assertEquals(LandingRules.RESTORE_CANDIDATES, candidates.size());
        for (var p : candidates) {
            assertTrue(cells.contains(new Cell((int) Math.floor(p.x()), (int) p.y() - 1, (int) Math.floor(p.z()))), "On a floor cell: " + p);
            assertFalse(wholly(floor, p));
        }
        for (int i = 1; i < candidates.size(); i++)
            assertTrue(distance(candidates.get(i - 1), floor.center()) <= distance(candidates.get(i), floor.center()));
        assertEquals(floor.anchor(), candidates.getFirst(), "The first landing is the zone's anchor");
    }

    /** Spots whose 3×3 lies wholly in the assembly come first, even farther from the centre; the rest follow. */
    @Test void wholeSpotsComeBeforeNearerEdgeCells() {
        var cells = new HashSet<Cell>();
        // A 3×3 pad far east and a long one-wide strip pulling the centre west of it.
        for (int x = 20; x <= 22; x++) for (int z = -1; z <= 1; z++) cells.add(new Cell(x, 64, z));
        for (int x = -20; x <= 19; x++) cells.add(new Cell(x, 64, 0));
        var floor = new Zone.Floor(cells);
        var candidates = LandingRules.candidates(withAssembly(floor), Landing.RESTORE_READY);
        assertEquals(new Point(21.5, 65, 0.5, 0), candidates.getFirst(), "The pad's middle, the only whole spot");
        assertTrue(wholly(floor, candidates.getFirst()));
        for (var p : candidates.subList(1, candidates.size())) assertFalse(wholly(floor, p), p.toString());
        assertTrue(distance(candidates.get(1), floor.center()) < distance(candidates.getFirst(), floor.center()), "The strip is nearer the centre");
        assertEquals(LandingRules.RESTORE_CANDIDATES, candidates.size());
    }

    @Test void scattersKeepOffThePodiumLikeATargetSlot() {
        var draft = new LobbyPlanTest.Draft();
        draft.point(LobbyFunction.PODIUM, -30.5, 65, 10.5);
        var plan = draft.build();
        assertFalse(LandingRules.clearOfFacilities(plan, -31, 65, 10), "The podium's own block");
        assertFalse(LandingRules.clearOfFacilities(plan, -32, 65, 11), "Right beside it");
        assertTrue(LandingRules.clearOfFacilities(plan, -34, 65, 10), "Two blocks off is free");
    }

    @Test void scattersKeepOffSeats() {
        var draft = new LobbyPlanTest.Draft();
        draft.seats.put(LobbyFunction.ASSEMBLY, List.of(new Seat.Ride(new Point(-30.5, 65, 10.5, 0), 1), new Seat.Bed(new Cell(-30, 65, 20))));
        var plan = draft.build();
        assertFalse(LandingRules.clearOfFacilities(plan, -31, 65, 10), "The cushion's own block");
        assertFalse(LandingRules.clearOfFacilities(plan, -30, 65, 21), "The bed's foot half");
        assertTrue(LandingRules.clearOfFacilities(plan, -34, 65, 10), "Two blocks off is free");
    }

    @Test void scattersKeepRoomAroundAnAltarSeat() {
        var draft = new LobbyPlanTest.Draft();
        draft.seats.put(LobbyFunction.ALTAR_PAD, List.of(new Seat.Bed(new Cell(-30, 65, 10))));
        var plan = draft.build();
        assertFalse(LandingRules.clearOfFacilities(plan, -32, 65, 10), "Two blocks from a bed of rebirth, as from a pad");
        assertTrue(LandingRules.clearOfFacilities(plan, -33, 65, 10), "Three blocks off is free");
    }

    @Test void scattersKeepOffArchiveStandsToo() {
        var draft = new LobbyPlanTest.Draft();
        draft.point(LobbyFunction.ARCHIVE_SLOT, -30.5, 65, 10.5);
        var plan = draft.build();
        assertFalse(LandingRules.clearOfFacilities(plan, -31, 65, 10), "The stand's own block");
        assertTrue(LandingRules.clearOfFacilities(plan, -34, 65, 10), "Two blocks off is free");
    }

    /** The central landing is exactly where the builder put it: a landing in a house never spills outside. */
    @Test void centralLandingNeverScatters() {
        var plan = new LobbyPlanTest.Draft().build();
        var chosen = LandingRules.candidates(plan, Landing.CENTRAL).getFirst();
        var cell = chosen.cell();
        assertFalse(LandingRules.scatters(Landing.CENTRAL));
        assertTrue(LandingRules.clearOfFacilities(plan, cell.x() + 3, cell.y(), cell.z()), "Open floor beside it");
        assertFalse(LandingRules.scatterAllowed(plan, Landing.CENTRAL, chosen, cell.x() + 3, cell.y(), cell.z()), "Still not a central arrival");
        for (var purpose : List.of(Landing.MONSTER, Landing.ALTAR, Landing.RESTORE_READY)) assertTrue(LandingRules.scatters(purpose), purpose.toString());
    }

    @Test void scattersKeepOffEveryBlockOfASlotBetweenBlocks() {
        // A booth on the corner where blocks -31/-30 (x) and 9/10 (z) meet, as on a 2×2 plinth.
        var draft = new LobbyPlanTest.Draft();
        draft.point(LobbyFunction.DISPLAY_SLOT, -30, 65, 10);
        var plan = draft.build();
        assertFalse(LandingRules.clearOfFacilities(plan, -31, 65, 9), "The plinth block farthest from the point's own cell");
        assertFalse(LandingRules.clearOfFacilities(plan, -32, 65, 8), "Diagonally beside that block");
        assertTrue(LandingRules.clearOfFacilities(plan, -33, 65, 9), "Two blocks off is free");
    }

    @Test void anAltarScatterBetweenBlocksSpreadsEvenlyAroundIt() {
        var plan = new LobbyPlanTest.Draft().build();
        var chosen = new Point(-30, 65, 10, 0);
        for (int x : new int[] {-32, -31, -30, -29})
            assertTrue(LandingRules.scatterAllowed(plan, Landing.ALTAR, chosen, x, 65, 10), "Within two blocks: " + x);
        for (int x : new int[] {-33, -28})
            assertFalse(LandingRules.scatterAllowed(plan, Landing.ALTAR, chosen, x, 65, 10), "Beyond two blocks: " + x);
    }
}
