package dev.rushorrot.core.lobby;

import static dev.rushorrot.core.lobby.StandInSpacing.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.StandInSpacing.Flat;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** docs/plan/营地替身.md 2. */
class StandInSpacingTest {
    private static final double EPS = 1e-9;

    private static Flat flat(double x, double z) { return new Flat(x, z); }
    private static double dist(Flat a, Flat b) { return Math.hypot(a.x() - b.x(), a.z() - b.z()); }
    private static void assertAt(double x, double z, Flat actual) {
        assertEquals(x, actual.x(), 1e-7, "x of " + actual);
        assertEquals(z, actual.z(), 1e-7, "z of " + actual);
    }

    @Test void withoutConflictsTheWantedPointIsKept() {
        Flat wanted = flat(3.5, -2.25);
        assertSame(wanted, place(wanted, List.of(flat(0, 0), flat(10, 10)), List.of(flat(7, 7))));
        assertSame(wanted, place(wanted, List.of(), List.of()));
    }

    @Test void exactlyAtTheClearanceIsFine() {
        Flat wanted = flat(1, 0);
        assertSame(wanted, place(wanted, List.of(flat(0, 0)), List.of()));
    }

    @Test void aPointNextToAFigureIsPushedOutToOneBlock() {
        assertAt(1, 0, place(flat(0.4, 0), List.of(flat(0, 0)), List.of()));
        assertAt(0, -1, place(flat(0, -0.2), List.of(flat(0, 0)), List.of()));
        Flat p = place(flat(5.3, 5.3), List.of(flat(5, 5)), List.of());
        assertEquals(BOOTH_CLEARANCE, dist(p, flat(5, 5)), EPS);
        assertTrue(p.x() > 5 && p.z() > 5);
    }

    @Test void aPointOnAFigureGoesToItsPositiveXSide() {
        assertAt(3, 7, place(flat(2, 7), List.of(flat(2, 7)), List.of()));
    }

    @Test void theNearestFigureDecidesTheDirection() {
        // The figure at 2.2 is the nearest (0.7 away): the point is pushed to its far side, towards -x, to x = 1.2.
        Flat p = place(flat(1.5, 0), List.of(flat(0, 0), flat(2.2, 0)), List.of());
        assertAt(1.2, 0, p);
    }

    @Test void anotherStandInMakesTheNewOneStepAside() {
        Flat wanted = flat(10, 10);
        Flat p = place(wanted, List.of(), List.of(flat(10.1, 10)));
        assertTrue(dist(p, flat(10.1, 10)) >= STAND_IN_GAP - EPS);
        assertEquals(STAND_IN_GAP, dist(p, wanted), EPS); // first ring, clockwise from +x
    }

    @Test void theSearchStartsAwayFromTheNearestFigureAndTurnsClockwise() {
        Flat figure = flat(0, 0);
        // Pushed to (0, 1) (south of the figure). The stand-in at the pushed point itself forces a sidestep: the first
        // candidate is straight away from the figure, (0, 1.6).
        Flat p = place(flat(0, 0.5), List.of(figure), List.of(flat(0, 1)));
        assertAt(0, 1.6, p);
        // Block that one too: next is 45 degrees clockwise (x east, z south): angle pi/2 + pi/4 points to -x, +z.
        Flat q = place(flat(0, 0.5), List.of(figure), List.of(flat(0, 1), flat(0.4, 1.9)));
        double r = STAND_IN_GAP;
        assertAt(-r * Math.sqrt(0.5), 1 + r * Math.sqrt(0.5), q);
    }

    @Test void candidatesInsideAFiguresClearanceAreSkipped() {
        // The pushed point (1, 0) is taken; ring 1 candidates towards the figure fall inside its clearance.
        Flat figure = flat(0, 0);
        Flat p = place(flat(0.5, 0), List.of(figure), List.of(flat(1, 0)));
        assertTrue(dist(p, figure) >= BOOTH_CLEARANCE - EPS);
        assertTrue(dist(p, flat(1, 0)) >= STAND_IN_GAP - EPS);
        assertAt(1.6, 0, p);
    }

    @Test void whenCrowdedItGoesToAFurtherRing() {
        List<Flat> others = new ArrayList<>();
        Flat centre = flat(20, 20);
        others.add(centre);
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4;
            others.add(flat(20 + 0.6 * Math.cos(a), 20 + 0.6 * Math.sin(a)));
        }
        Flat p = place(centre, List.of(), others);
        assertEquals(1.2, dist(p, centre), EPS);
        for (Flat o : others) assertTrue(dist(p, o) >= STAND_IN_GAP - EPS);
    }

    @Test void whenSurroundedItFallsBackToThePushedPoint() {
        Flat centre = flat(0.5, 0);
        List<Flat> others = new ArrayList<>();
        Flat pushed = flat(1, 0);
        // Fill the area up to 2.4 blocks around the pushed point with stand-ins on a fine grid.
        for (double x = -2; x <= 4; x += 0.3)
            for (double z = -3; z <= 3; z += 0.3) others.add(flat(x, z));
        Flat p = place(centre, List.of(flat(0, 0)), others);
        assertAt(pushed.x(), pushed.z(), p);
    }

    @Test void theResultAlwaysKeepsItsDistanceWhenAnyFreeSpotExists() {
        List<Flat> booths = List.of(flat(0, 0), flat(2, 0), flat(4, 0));
        List<Flat> others = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Flat p = place(flat(1 + 0.1 * i, 0.2), booths, others);
            for (Flat b : booths) assertTrue(dist(p, b) >= BOOTH_CLEARANCE - EPS, p + " vs " + b);
            for (Flat o : others) assertTrue(dist(p, o) >= STAND_IN_GAP - EPS, p + " vs " + o);
            others.add(p);
        }
    }
}
