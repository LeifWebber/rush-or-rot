package dev.rushorrot.locator;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.round.NetherFortresses;
import dev.rushorrot.core.round.StructurePlace;
import dev.rushorrot.fortress.FortressSearch;
import dev.rushorrot.fortress.FortressSite;
import dev.rushorrot.locator.TotemFortressCourse.Cue;
import dev.rushorrot.locator.TotemFortressCourse.Line;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** {@link TotemFortressCourse}: what one receiver's bowtie, standing line and one-shot lines do, tick by tick. */
class TotemFortressCourseTest {
    private static final FortressSite A = site(1, 100), B = site(2, 500), C = site(3, 900), R = site(9, 50);

    private static FortressSite site(int chunk, int x) {
        return new FortressSite(new NetherFortresses.Start(chunk, 0), new StructurePlace(x, 70, 0));
    }

    /** The receiver's world: the search's answer, the revealed aim, spawners and distances; all scripted. */
    private static final class World implements TotemFortressCourse.Fortresses {
        FortressSearch search = FortressSearch.SEARCHING;
        Optional<FortressSite> revealed = Optional.empty();
        Optional<NetherFortresses.Start> standingIn = Optional.empty();
        final Map<FortressSite, Boolean> caged = new HashMap<>();
        final Map<FortressSite, Double> distance = new HashMap<>();
        int searches, reveals;

        @Override public double distance(FortressSite site) { return distance.getOrDefault(site, 1_000.0); }
        @Override public Optional<Boolean> caged(FortressSite site) { return Optional.ofNullable(caged.get(site)); }

        TotemFortressCourse.Step step(TotemFortressCourse course, boolean holding, int charges) {
            return course.step(holding, charges, () -> { searches++; return search; }, () -> { reveals++; return revealed; },
                    standingIn, this);
        }

        void found(FortressSite site) { search = new FortressSearch.Found(site); caged.put(site, true); }
    }

    private static void assertStep(TotemFortressCourse.Step step, Optional<FortressSite> marker, Line line, Optional<Cue> cue) {
        assertEquals(marker, step.marker(), "marker");
        assertEquals(line, step.line(), "line");
        assertEquals(cue, step.cue(), "cue");
    }

    @Test void heldItPointsAtTheSearchsFortressWithItsCoordinatesAndPutAwayTheRevealedOne() {
        var world = new World();
        var course = new TotemFortressCourse();
        world.revealed = Optional.of(R);
        world.found(A);
        assertStep(world.step(course, false, 1), Optional.of(R), Line.NONE, Optional.empty());
        assertEquals(0, world.searches, "Not held: no search");
        assertStep(world.step(course, true, 1), Optional.of(A), Line.BEARING, Optional.empty());
        assertEquals(1, world.reveals, "Held: the revealed aim is not asked");
        // Put away: the revealed one at once, and nothing said; the balance is still there.
        assertStep(world.step(course, false, 1), Optional.of(R), Line.NONE, Optional.empty());
        for (int i = 0; i < 60; i++) assertTrue(world.step(course, false, 1).cue().isEmpty(), "Putting it away says nothing");
    }

    @Test void searchingAndNoneShowNoBowtieAndNeverFallBack() {
        var world = new World();
        var course = new TotemFortressCourse();
        world.revealed = Optional.of(R);
        assertStep(world.step(course, true, 2), Optional.empty(), Line.SEARCHING, Optional.empty());
        world.search = FortressSearch.NONE;
        assertStep(world.step(course, true, 2), Optional.empty(), Line.NO_FORTRESS, Optional.empty());
        assertEquals(0, world.reveals, "Held, the revealed fortress is never the fallback");
    }

    @Test void anEmptyBalanceIsNoAimWhateverTheHandsHold() {
        var world = new World();
        var course = new TotemFortressCourse();
        world.found(A);
        assertStep(world.step(course, true, 0), Optional.empty(), Line.NONE, Optional.empty());
        assertEquals(0, world.searches);
    }

    @Test void standingInTheFortressAimedAtHidesTheCoordinatesOnly() {
        var world = new World();
        var course = new TotemFortressCourse();
        world.found(A);
        world.standingIn = Optional.of(A.start());
        assertStep(world.step(course, true, 1), Optional.of(A), Line.NONE, Optional.empty());
        world.standingIn = Optional.of(B.start());
        assertStep(world.step(course, true, 1), Optional.of(A), Line.BEARING, Optional.empty());
        world.standingIn = Optional.empty();
        assertStep(world.step(course, true, 1), Optional.of(A), Line.BEARING, Optional.empty());
    }

    @Test void walkingToAnotherFortressMovesTheBowtieSilentlyPastTheMargin() {
        var world = new World();
        var course = new TotemFortressCourse();
        world.found(A);
        world.distance.put(A, 300.0);
        world.step(course, true, 1);
        // B is nearest now, but within the margin of A, which still has a spawner: A stays.
        world.found(B);
        world.distance.put(B, 300.0 - FortressWaypoints.SWITCH_MARGIN);
        assertStep(world.step(course, true, 1), Optional.of(A), Line.BEARING, Optional.empty());
        // Clearly nearer: B, and nothing said.
        world.distance.put(B, 200.0);
        assertStep(world.step(course, true, 1), Optional.of(B), Line.BEARING, Optional.empty());
        // Out of range of any: none, silently.
        world.search = FortressSearch.NONE;
        assertStep(world.step(course, true, 1), Optional.empty(), Line.NO_FORTRESS, Optional.empty());
    }

    @Test void theLastSpawnerGoneMovesOnAndTellsItOnce() {
        var world = new World();
        var course = new TotemFortressCourse();
        world.found(A);
        world.step(course, true, 1);
        // One of two spawners dug: A still has one, still the target.
        assertStep(world.step(course, true, 1), Optional.of(A), Line.BEARING, Optional.empty());
        // The last one: the search finds B, and A is told gone.
        world.caged.put(A, false);
        world.found(B);
        world.distance.put(B, 2_000.0);
        assertStep(world.step(course, true, 1), Optional.of(B), Line.BEARING, Optional.of(Cue.CAGES_GONE));
        assertStep(world.step(course, true, 1), Optional.of(B), Line.BEARING, Optional.empty());
        // B's last one, with nothing else in range: told, and no bowtie.
        world.caged.put(B, false);
        world.search = FortressSearch.NONE;
        assertStep(world.step(course, true, 1), Optional.empty(), Line.NO_FORTRESS, Optional.of(Cue.CAGES_GONE));
        assertStep(world.step(course, true, 1), Optional.empty(), Line.NO_FORTRESS, Optional.empty());
    }

    @Test void aGoneTargetIsStillToldWhenTheSearchSettlesAfterAWhile() {
        var world = new World();
        var course = new TotemFortressCourse();
        world.found(A);
        world.step(course, true, 1);
        world.search = FortressSearch.SEARCHING;
        assertStep(world.step(course, true, 1), Optional.empty(), Line.SEARCHING, Optional.empty());
        world.caged.put(A, false);
        world.found(C);
        assertStep(world.step(course, true, 1), Optional.of(C), Line.BEARING, Optional.of(Cue.CAGES_GONE));
    }

    @Test void spentInHandTheBowtieGoesBackToTheRevealedFortressAndSaysSoOnce() {
        var world = new World();
        var course = new TotemFortressCourse();
        world.revealed = Optional.of(R);
        world.found(A);
        world.step(course, true, 1);
        // Vanilla shrinks the totem in hand at once; the round's balance follows a few ticks later.
        for (int i = 0; i < 5; i++) assertStep(world.step(course, false, 1), Optional.of(R), Line.NONE, Optional.empty());
        assertStep(world.step(course, false, 0), Optional.of(R), Line.NONE, Optional.of(Cue.SPENT));
        assertStep(world.step(course, false, 0), Optional.of(R), Line.NONE, Optional.empty());
    }

    @Test void spentIsToldOnlyWhenTheBowtieChangesForIt() {
        var world = new World();
        var course = new TotemFortressCourse();
        // The balance hits zero with the item still showing in hand.
        world.revealed = Optional.of(R);
        world.found(A);
        world.step(course, true, 1);
        assertStep(world.step(course, true, 0), Optional.of(R), Line.NONE, Optional.of(Cue.SPENT));
        // Spent with no revealed fortress: the bowtie just goes, nothing said.
        world.revealed = Optional.empty();
        world.step(course, true, 1);
        assertStep(world.step(course, false, 0), Optional.empty(), Line.NONE, Optional.empty());
        // Spent while aiming at the revealed fortress itself: the bowtie stays, nothing said.
        world.revealed = Optional.of(A);
        world.step(course, true, 1);
        assertStep(world.step(course, false, 0), Optional.of(A), Line.NONE, Optional.empty());
        // Spent while the search had nothing: the revealed one appears, which is a change.
        world.revealed = Optional.of(R);
        world.search = FortressSearch.NONE;
        world.step(course, true, 1);
        assertStep(world.step(course, false, 0), Optional.of(R), Line.NONE, Optional.of(Cue.SPENT));
    }

    @Test void aBalanceLostLongAfterPuttingItAwayIsNoSpentTotem() {
        var world = new World();
        var course = new TotemFortressCourse();
        world.revealed = Optional.of(R);
        world.found(A);
        world.step(course, true, 1);
        for (int i = 0; i <= TotemFortressCourse.SPENT_GRACE_TICKS; i++) world.step(course, false, 1);
        assertStep(world.step(course, false, 0), Optional.of(R), Line.NONE, Optional.empty());
    }

    @Test void leavingForgetsEverything() {
        var world = new World();
        var course = new TotemFortressCourse();
        world.revealed = Optional.of(R);
        world.found(A);
        world.step(course, true, 1);
        course.leave();
        // Back: A's spawners gone meanwhile is nothing to tell, and a balance spent away is no spent totem.
        world.caged.put(A, false);
        world.found(B);
        assertStep(world.step(course, true, 1), Optional.of(B), Line.BEARING, Optional.empty());
        course.leave();
        assertStep(world.step(course, false, 0), Optional.of(R), Line.NONE, Optional.empty());
    }

    @Test void enteringTheNetherTellsHowToAimOnlyWhenNotHeld() {
        assertEquals(Optional.of(Cue.TAKE_UP), TotemFortressCourse.entered(false, 2));
        assertEquals(Optional.empty(), TotemFortressCourse.entered(true, 1), "Held: the bearing speaks for itself");
        assertEquals(Optional.empty(), TotemFortressCourse.entered(true, 0), "No totem, nothing to say");
        assertEquals(Optional.empty(), TotemFortressCourse.entered(false, 0));
    }
}
