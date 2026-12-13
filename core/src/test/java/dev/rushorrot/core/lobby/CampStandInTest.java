package dev.rushorrot.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.CampStandIn.Health;
import dev.rushorrot.core.lobby.CampStandIn.Link;
import dev.rushorrot.core.lobby.CampStandIn.Origin;
import dev.rushorrot.core.lobby.CampStandIn.Plaque;
import dev.rushorrot.core.lobby.CampStandIn.Pose;
import dev.rushorrot.core.lobby.CampStandIn.Sortie;
import dev.rushorrot.core.lobby.CampStandIn.Status;
import dev.rushorrot.core.lobby.CampStandIn.Target;
import dev.rushorrot.core.lobby.CampStandIn.Tether;
import dev.rushorrot.core.lobby.CampStandIn.Tier;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** docs/plan/营地替身.md 2–5. */
class CampStandInTest {
    private static final Target STEVE = new Target(UUID.randomUUID(), "Steve");
    private static final Target ALEX = new Target(UUID.randomUUID(), "Alex");

    private static Status status(Target waiting, Target watching, Sortie sortie) {
        return new Status(Optional.ofNullable(waiting), Optional.ofNullable(watching), Optional.ofNullable(sortie));
    }
    private static Sortie sortie(OptionalDouble distance) {
        return new Sortie(STEVE, "尸壳", OptionalInt.of(18), 13.5f, 20f, 151_999, distance);
    }

    @Test void tetherColoursAndPeriods() {
        assertEquals(0xA0A0A0, Tether.WAIT.color());
        assertEquals(20, Tether.WAIT.period());
        assertEquals(0xFF4040, Tether.SORTIE.color());
        assertEquals(10, Tether.SORTIE.period());
        assertEquals(0xFFFFFF, Tether.WATCH.color());
        assertEquals(10, Tether.WATCH.period());
    }

    @Test void standInLook() {
        assertEquals(Optional.empty(), CampStandIn.standIn(status(null, null, null)));
        assertEquals(Optional.empty(), CampStandIn.standIn(status(STEVE, null, null)));
        assertEquals(Optional.of(Pose.WATCH), CampStandIn.standIn(status(null, STEVE, null)));
        assertEquals(Optional.of(Pose.WATCH), CampStandIn.standIn(status(ALEX, STEVE, null)));
        assertEquals(Optional.of(Pose.SORTIE), CampStandIn.standIn(status(null, null, sortie(OptionalDouble.empty()))));
        assertEquals(Optional.of(Pose.SORTIE), CampStandIn.standIn(status(ALEX, STEVE, sortie(OptionalDouble.empty()))));
    }

    @Test void nothingGoingOnDrawsNoTether() {
        assertEquals(List.of(), CampStandIn.links(status(null, null, null)));
    }

    @Test void waitingDrawsAGreyTetherFromTheBody() {
        assertEquals(List.of(new Link(Origin.BODY, STEVE.id(), Tether.WAIT, false)),
                CampStandIn.links(status(STEVE, null, null)));
    }

    @Test void watchingDrawsAWhiteTetherFromTheStandIn() {
        assertEquals(List.of(new Link(Origin.STAND_IN, STEVE.id(), Tether.WATCH, false)),
                CampStandIn.links(status(null, STEVE, null)));
    }

    @Test void watchingAndWaitingForSomeoneElseDrawsBoth() {
        assertEquals(List.of(new Link(Origin.STAND_IN, STEVE.id(), Tether.WATCH, false),
                        new Link(Origin.STAND_IN, ALEX.id(), Tether.WAIT, false)),
                CampStandIn.links(status(ALEX, STEVE, null)));
    }

    @Test void watchingTheOneWaitedForDrawsOnlyTheWhiteTether() {
        assertEquals(List.of(new Link(Origin.STAND_IN, STEVE.id(), Tether.WATCH, false)),
                CampStandIn.links(status(STEVE, STEVE, null)));
        // Same figure, different Target instance.
        assertEquals(1, CampStandIn.links(status(new Target(STEVE.id(), "Steve"), STEVE, null)).size());
    }

    @Test void aSortieDrawsOnlyTheRedTetherAndOverridesTheRest() {
        var links = CampStandIn.links(status(ALEX, ALEX, sortie(OptionalDouble.empty())));
        assertEquals(List.of(new Link(Origin.STAND_IN, STEVE.id(), Tether.SORTIE, false)), links);
    }

    @Test void theSortieTetherSpeedsUpWithinSixteenBlocks() {
        assertTrue(CampStandIn.links(status(null, null, sortie(OptionalDouble.of(16)))).get(0).fast());
        assertTrue(CampStandIn.links(status(null, null, sortie(OptionalDouble.of(0)))).get(0).fast());
        assertFalse(CampStandIn.links(status(null, null, sortie(OptionalDouble.of(16.01)))).get(0).fast());
        assertFalse(CampStandIn.links(status(null, null, sortie(OptionalDouble.empty()))).get(0).fast());
    }

    @Test void healthRoundsUpAndHasABandPerRatio() {
        assertEquals(new Health(14, 20, Tier.GOOD), CampStandIn.health(13.1f, 20f));
        assertEquals(new Health(10, 20, Tier.GOOD), CampStandIn.health(10f, 20f));
        assertEquals(new Health(20, 20, Tier.GOOD), CampStandIn.health(20f, 20f));
    }

    @Test void healthBandsFollowTheRawRatioNotTheRoundedNumbers() {
        // 9.5/20 = 0.475 is WARN although it displays as 10/20.
        assertEquals(new Health(10, 20, Tier.WARN), CampStandIn.health(9.5f, 20f));
        assertEquals(new Health(5, 20, Tier.WARN), CampStandIn.health(5f, 20f));
        // 4.5/20 = 0.225 is LOW although it displays as 5/20.
        assertEquals(new Health(5, 20, Tier.LOW), CampStandIn.health(4.5f, 20f));
        assertEquals(new Health(1, 20, Tier.LOW), CampStandIn.health(0.1f, 20f));
        assertEquals(new Health(0, 20, Tier.LOW), CampStandIn.health(0f, 20f));
        assertEquals(new Health(0, 20, Tier.LOW), CampStandIn.health(-1f, 20f));
        assertEquals(new Health(21, 21, Tier.GOOD), CampStandIn.health(20.5f, 20.5f));
    }

    @Test void healthSurvivesADegenerateMaximum() {
        assertEquals(new Health(0, 1, Tier.LOW), CampStandIn.health(10f, 0f));
        assertEquals(new Health(0, 1, Tier.LOW), CampStandIn.health(10f, -5f));
        assertEquals(new Health(0, 1, Tier.LOW), CampStandIn.health(0f, 0f));
        assertEquals(new Health(0, 1, Tier.LOW), CampStandIn.health(1f, Float.NaN));
        assertEquals(new Health(0, 20, Tier.LOW), CampStandIn.health(Float.NaN, 20f));
        assertEquals(1, CampStandIn.health(0.5f, 0.2f).max());
    }

    @Test void aSortiePlaqueShowsHealthAndDetails() {
        Plaque p = CampStandIn.plaque("Alex", status(null, null, sortie(OptionalDouble.empty()))).orElseThrow();
        assertEquals("Alex", p.name());
        assertEquals("❤ 14/20", p.status());
        assertEquals(Optional.of(new Health(14, 20, Tier.GOOD)), p.health());
        assertEquals(List.of("追猎 Steve", "尸壳", "身价 18 级"), p.details());
    }

    @Test void aWatchPlaqueNamesTheTargetAndMentionsWaitingOnlyForSomeoneElse() {
        Plaque plain = CampStandIn.plaque("Alex", status(null, STEVE, null)).orElseThrow();
        assertEquals("观察 Steve", plain.status());
        assertEquals(Optional.empty(), plain.health());
        assertEquals(List.of(), plain.details());

        assertEquals(List.of("伺机追猎 Alex"), CampStandIn.plaque("Bob", status(ALEX, STEVE, null)).orElseThrow().details());
        assertEquals(List.of(), CampStandIn.plaque("Bob", status(STEVE, STEVE, null)).orElseThrow().details());
    }

    @Test void noStandInNoPlaque() {
        assertEquals(Optional.empty(), CampStandIn.plaque("Alex", status(null, null, null)));
        assertEquals(Optional.empty(), CampStandIn.plaque("Alex", status(STEVE, null, null)));
    }

    @Test void describeASortie() {
        assertEquals(Optional.of("Alex 化身尸壳追猎 Steve · 身价 18 级 · 已出击 2:31"),
                CampStandIn.describe("Alex", status(null, null, sortie(OptionalDouble.empty()))));
    }

    @Test void aRoundWithoutWorthLeavesTheWorthOut() {
        var s = status(null, null, new Sortie(STEVE, "尸壳", OptionalInt.empty(), 13.5f, 20f, 151_999, OptionalDouble.empty()));
        assertEquals(List.of("追猎 Steve", "尸壳"), CampStandIn.plaque("Alex", s).orElseThrow().details());
        assertEquals(Optional.of("Alex 化身尸壳追猎 Steve · 已出击 2:31"), CampStandIn.describe("Alex", s));
        assertThrows(NullPointerException.class, () -> new Sortie(STEVE, "尸壳", null, 1, 1, 0, OptionalDouble.empty()));
    }

    @Test void describeFormatsTheElapsedTime() {
        var s = status(null, null, new Sortie(STEVE, "僵尸", OptionalInt.of(1), 20, 20, 0, OptionalDouble.empty()));
        assertTrue(CampStandIn.describe("A", s).orElseThrow().endsWith("已出击 0:00"));
        s = status(null, null, new Sortie(STEVE, "僵尸", OptionalInt.of(1), 20, 20, 59_999, OptionalDouble.empty()));
        assertTrue(CampStandIn.describe("A", s).orElseThrow().endsWith("已出击 0:59"));
        s = status(null, null, new Sortie(STEVE, "僵尸", OptionalInt.of(1), 20, 20, 3_599_999, OptionalDouble.empty()));
        assertTrue(CampStandIn.describe("A", s).orElseThrow().endsWith("已出击 59:59"));
        s = status(null, null, new Sortie(STEVE, "僵尸", OptionalInt.of(1), 20, 20, 3_600_000, OptionalDouble.empty()));
        assertTrue(CampStandIn.describe("A", s).orElseThrow().endsWith("已出击 1:00:00"));
        s = status(null, null, new Sortie(STEVE, "僵尸", OptionalInt.of(1), 20, 20, 3_725_000, OptionalDouble.empty()));
        assertTrue(CampStandIn.describe("A", s).orElseThrow().endsWith("已出击 1:02:05"));
        s = status(null, null, new Sortie(STEVE, "僵尸", OptionalInt.of(1), 20, 20, -5, OptionalDouble.empty()));
        assertTrue(CampStandIn.describe("A", s).orElseThrow().endsWith("已出击 0:00"));
    }

    @Test void describeWatching() {
        assertEquals(Optional.of("Alex 正在观察 Steve"), CampStandIn.describe("Alex", status(null, STEVE, null)));
        assertEquals(Optional.of("Alex 正在观察 Steve"), CampStandIn.describe("Alex", status(STEVE, STEVE, null)));
        assertEquals(Optional.of("Bob 正在观察 Steve · 伺机追猎 Alex"), CampStandIn.describe("Bob", status(ALEX, STEVE, null)));
    }

    @Test void describeNothingWithoutAStandIn() {
        assertEquals(Optional.empty(), CampStandIn.describe("Alex", status(null, null, null)));
        assertEquals(Optional.empty(), CampStandIn.describe("Alex", status(STEVE, null, null)));
    }

    @Test void travelTicksFollowDistanceAtAConstantSpeed() {
        assertEquals(20, CampStandIn.travelTicks(10, false));
        assertEquals(10, CampStandIn.travelTicks(10, true));
        assertEquals(21, CampStandIn.travelTicks(10.2, false));
        assertEquals(4, CampStandIn.travelTicks(1, false));
        assertEquals(4, CampStandIn.travelTicks(2, false));
        assertEquals(5, CampStandIn.travelTicks(2.5, false));
    }

    @Test void travelTicksAreClampedAndTolerateBadDistances() {
        assertEquals(4, CampStandIn.travelTicks(0, true));
        assertEquals(4, CampStandIn.travelTicks(-3, false));
        assertEquals(4, CampStandIn.travelTicks(Double.NaN, false));
        assertEquals(200, CampStandIn.travelTicks(100, false));
        assertEquals(200, CampStandIn.travelTicks(1e9, true));
        assertEquals(200, CampStandIn.travelTicks(Double.POSITIVE_INFINITY, false));
    }

    @Test void recordsRejectNulls() {
        assertThrows(NullPointerException.class, () -> new Target(null, "x"));
        assertThrows(NullPointerException.class, () -> new Target(UUID.randomUUID(), null));
        assertThrows(NullPointerException.class, () -> new Sortie(STEVE, null, OptionalInt.of(1), 1, 1, 0, OptionalDouble.empty()));
        assertThrows(NullPointerException.class, () -> new Sortie(STEVE, "x", OptionalInt.of(1), 1, 1, 0, null));
        assertThrows(NullPointerException.class, () -> new Sortie(null, "x", OptionalInt.of(1), 1, 1, 0, OptionalDouble.empty()));
        assertThrows(NullPointerException.class, () -> new Status(null, Optional.empty(), Optional.empty()));
        assertThrows(NullPointerException.class, () -> new Status(Optional.empty(), null, Optional.empty()));
        assertThrows(NullPointerException.class, () -> new Status(Optional.empty(), Optional.empty(), null));
        assertThrows(NullPointerException.class, () -> new Link(null, STEVE.id(), Tether.WAIT, false));
        assertThrows(NullPointerException.class, () -> new Link(Origin.BODY, null, Tether.WAIT, false));
        assertThrows(NullPointerException.class, () -> new Link(Origin.BODY, STEVE.id(), null, false));
        assertThrows(NullPointerException.class, () -> new Health(1, 1, null));
        assertThrows(NullPointerException.class, () -> new Plaque(null, "s", Optional.empty(), List.of()));
        assertThrows(NullPointerException.class, () -> new Plaque("n", null, Optional.empty(), List.of()));
        assertThrows(NullPointerException.class, () -> new Plaque("n", "s", null, List.of()));
        assertThrows(NullPointerException.class, () -> new Plaque("n", "s", Optional.empty(), null));
    }
}
