package dev.rushorrot.core.lobby.plan;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.CampPlanFixture;
import java.util.*;
import org.junit.jupiter.api.Test;

class FallbackSitesTest {
    private static final Point CENTER = new Point(.5, 65, .5, 180);

    @Test void candidatesRunNearestFirstWithinTheRing() {
        var cells = FallbackSites.candidates(CENTER);
        var origin = CENTER.cell();
        int last = -1;
        for (var c : cells) {
            int d = (c.x() - origin.x()) * (c.x() - origin.x()) + (c.z() - origin.z()) * (c.z() - origin.z());
            assertTrue(d >= 4 && d <= 64, c.toString());
            assertTrue(d >= last, "nearest first");
            assertEquals(65, c.y(), "same layer as the landing");
            last = d;
        }
        // Ties break by z, then x: the first ring cell is due north.
        assertEquals(new Cell(0, 65, -2), cells.getFirst());
        assertEquals(cells.size(), new HashSet<>(cells).size());
    }

    @Test void theNearestFreeCellOutsideZonesAndClearOfFacilitiesWins() {
        var plan = CampPlanFixture.build(0, 65, 0);
        var site = FallbackSites.find(plan, CENTER, List.of(), cell -> true).orElseThrow();
        assertEquals(new Cell(0, 65, -2), site);

        // A cell the world says is blocked is skipped; so is one next to an earlier stand-in.
        var blocked = FallbackSites.find(plan, CENTER, List.of(), cell -> !cell.equals(site)).orElseThrow();
        assertNotEquals(site, blocked);
        var next = FallbackSites.find(plan, CENTER, List.of(site), cell -> true).orElseThrow();
        int dx = next.x() - site.x(), dz = next.z() - site.z();
        assertTrue(dx * dx + dz * dz >= 4, "keeps 2 blocks from the earlier stand-in: " + next);
    }

    @Test void zonesAndOccupiedCellsAreAvoided() {
        // A central landing right beside the assembly circle (centre 0,-16, radius 7) and the status sign.
        var plan = CampPlanFixture.build(0, 65, 0);
        var center = new Point(.5, 65, -7.5, 0);
        var site = FallbackSites.find(plan, center, List.of(), cell -> true).orElseThrow();
        assertFalse(plan.inZone(LobbyFunction.ASSEMBLY, site.x() + .5, site.y(), site.z() + .5, false), "not in the assembly: " + site);
        for (var taken : FallbackSites.occupied(plan)) {
            int dx = taken.x() - site.x(), dy = taken.y() - site.y(), dz = taken.z() - site.z();
            assertTrue(dx * dx + dy * dy + dz * dz >= 4, "clear of " + taken + ": " + site);
        }
    }

    @Test void nothingFreeMeansNoSite() {
        var plan = CampPlanFixture.build(0, 65, 0);
        assertTrue(FallbackSites.find(plan, CENTER, List.of(), cell -> false).isEmpty());
    }

    @Test void facingLooksTowardTheTarget() {
        var cell = new Cell(0, 65, 0);
        assertEquals(0f, FallbackSites.facing(cell, new Point(.5, 65, 5.5, 0)), 1e-4, "south");
        assertEquals(90f, Math.abs(FallbackSites.facing(cell, new Point(-4.5, 65, .5, 0))), 1e-4, "west");
        assertEquals(-90f, FallbackSites.facing(cell, new Point(5.5, 65, .5, 0)), 1e-4, "east");
        assertEquals(180f, Math.abs(FallbackSites.facing(cell, new Point(.5, 65, -4.5, 0))), 1e-4, "north");
    }

    @Test void aPointBetweenBlocksTakesEveryBlockItsBodyOverlaps() {
        var draft = new LobbyPlanTest.Draft();
        draft.point(LobbyFunction.PODIUM, -30, 65, 10);
        var taken = FallbackSites.occupied(draft.build());
        for (var cell : List.of(new Cell(-31, 65, 9), new Cell(-30, 65, 9), new Cell(-31, 65, 10), new Cell(-30, 65, 10)))
            assertTrue(taken.contains(cell), cell.toString());
    }

    // Locker stand-ins (design 寄存柜 6), on the built-in camp without its locker: vaults at (27 65 1) and (29 65 1),
    // inside the courtyard.
    private static final Cell TRIAL = new Cell(27, 65, 1), OMINOUS = new Cell(29, 65, 1);
    private static final double REACH = LobbyPlanValidator.LOCKER_REACH;

    private static LobbyPlan withoutLocker(List<Trigger> vaults) {
        var plan = CampPlanFixture.build(0, 65, 0);
        var triggers = new ArrayList<>(plan.triggers().stream().filter(t -> t.function() != LobbyFunction.LOCKER
                && (vaults == null || (t.function() != LobbyFunction.VAULT && t.function() != LobbyFunction.OMINOUS_VAULT))).toList());
        if (vaults != null) triggers.addAll(vaults);
        return new LobbyPlan(plan.bounds(), triggers, plan.models(), plan.points(), plan.zones(), plan.altarLights(), plan.texts(), plan.seats());
    }
    private static Trigger vault(LobbyFunction f, Cell c) {
        return new Trigger(f, c, "minecraft:vault", new Point(c.x() + .5, c.y() + 1, c.z() + .5, 90));
    }
    private static double distance(Cell a, Cell b) {
        return Math.sqrt(Math.pow(a.x() - b.x(), 2) + Math.pow(a.y() - b.y(), 2) + Math.pow(a.z() - b.z(), 2));
    }
    private static List<Problem> far(LobbyPlan plan, List<FallbackSites.Locker> lockers) {
        var effective = plan.withAdditions(lockers.stream().map(l -> new Trigger(LobbyFunction.LOCKER, l.cell(), "minecraft:ender_chest",
                new Point(l.cell().x() + .5, l.cell().y() + 1, l.cell().z() + .5, l.yaw()))).toList(), List.of());
        return LobbyPlanValidator.validate(effective, 64).stream().filter(p -> p.kind() == ProblemKind.FAR_FROM_LOCKER).toList();
    }

    @Test void aroundRunsNearestFirstWithinReachOnThreeLayers() {
        var cells = FallbackSites.around(TRIAL, REACH);
        double last = 0;
        for (var c : cells) {
            double d = distance(c, TRIAL);
            assertTrue(d > 0 && d <= REACH, c.toString());
            assertTrue(Math.abs(c.y() - TRIAL.y()) <= 1, c.toString());
            assertTrue(d >= last, "nearest first");
            last = d;
        }
        assertEquals(new Cell(27, 65, 0), cells.getFirst(), "the target's layer first, then by z");
    }

    @Test void vaultsSideBySideShareOneLockerBesideThem() {
        var plan = withoutLocker(null);
        var lockers = FallbackSites.lockers(plan, CENTER, List.of(), cell -> true);
        assertEquals(1, lockers.size(), "one locker serves both: " + lockers);
        var cell = lockers.getFirst().cell();
        assertTrue(distance(cell, TRIAL) <= REACH && distance(cell, OMINOUS) <= REACH, "within reach of both: " + cell);
        assertTrue(plan.inZone(LobbyFunction.COURTYARD, cell.x() + .5, cell.y(), cell.z() + .5, false), "the courtyard is no obstacle: " + cell);
        for (var taken : FallbackSites.occupied(plan))
            assertTrue(distance(taken, cell) >= 2, "clear of " + taken + ": " + cell);
        assertEquals(List.of(), far(plan, lockers));
        assertEquals(FallbackSites.Beside.VAULTS, lockers.getFirst().beside(), "beside the vaults");
    }

    @Test void theLockerFacesTheVaultItServes() {
        var plan = withoutLocker(null);
        var locker = FallbackSites.lockers(plan, CENTER, List.of(), cell -> true).getFirst();
        assertEquals(FallbackSites.facing(locker.cell(), new Point(TRIAL.x() + .5, TRIAL.y(), TRIAL.z() + .5, 0)), locker.yaw(), 1e-4);
    }

    @Test void vaultsApartEachGetTheirOwn() {
        var west = new Cell(-26, 65, 15);
        var plan = withoutLocker(List.of(vault(LobbyFunction.VAULT, west), vault(LobbyFunction.OMINOUS_VAULT, OMINOUS)));
        var lockers = FallbackSites.lockers(plan, CENTER, List.of(), cell -> true);
        assertEquals(2, lockers.size(), lockers.toString());
        assertTrue(distance(lockers.get(0).cell(), west) <= REACH, "the trial vault's: " + lockers);
        assertTrue(distance(lockers.get(1).cell(), OMINOUS) <= REACH, "the ominous vault's: " + lockers);
        assertEquals(List.of(), far(plan, lockers));
    }

    @Test void aLockerThePlanAlreadyHasServesItsVault() {
        var plan = withoutLocker(null);
        var own = new Trigger(LobbyFunction.LOCKER, new Cell(28, 65, 3), "minecraft:ender_chest", new Point(28.5, 66, 3.5, 0));
        var with = plan.withAdditions(List.of(own), List.of());
        assertEquals(List.of(), FallbackSites.lockers(with, CENTER, List.of(), cell -> true));
    }

    @Test void noRoomInReachFallsBackToTheNearestRoomFurtherOffAndIsReportedFar() {
        var plan = withoutLocker(null);
        FallbackSites.Ground ground = cell -> distance(cell, TRIAL) > REACH && distance(cell, OMINOUS) > REACH;
        var lockers = FallbackSites.lockers(plan, CENTER, List.of(), ground);
        assertFalse(lockers.isEmpty(), "never left without a locker");
        var first = lockers.getFirst().cell();
        assertTrue(distance(first, TRIAL) <= FallbackSites.LOCKER_SEARCH, "the nearest room further off: " + first);
        assertTrue(distance(first, TRIAL) < 8, "not beside the central landing: " + first);
        assertEquals(FallbackSites.Beside.VAULTS, lockers.getFirst().beside(), "still told as beside the vaults");
        assertFalse(far(plan, lockers).isEmpty(), "acceptance reports the locker as far");
    }

    @Test void noRoomNearAnyVaultFallsBackToTheCentralLanding() {
        var plan = withoutLocker(null);
        FallbackSites.Ground ground = cell -> distance(cell, TRIAL) > FallbackSites.LOCKER_SEARCH && distance(cell, OMINOUS) > FallbackSites.LOCKER_SEARCH;
        var lockers = FallbackSites.lockers(plan, CENTER, List.of(), ground);
        assertEquals(1, lockers.size(), "one locker so there always is one: " + lockers);
        var cell = lockers.getFirst().cell();
        assertEquals(FallbackSites.find(plan, CENTER, List.of(), ground).orElseThrow(), cell, "beside the central landing");
        assertEquals(FallbackSites.facing(cell, CENTER), lockers.getFirst().yaw(), 1e-4, "facing the landing");
        assertEquals(FallbackSites.Beside.CENTRAL, lockers.getFirst().beside(), "told as beside the central landing");
        assertEquals(2, far(plan, lockers).size(), "both vaults are reported far");
    }

    @Test void noRoomAnywhereMeansNoLocker() {
        assertTrue(FallbackSites.lockers(withoutLocker(null), CENTER, List.of(), cell -> false).isEmpty());
    }

    @Test void earlierStandInsAreKeptClearOf() {
        var plan = withoutLocker(null);
        var first = FallbackSites.lockers(plan, CENTER, List.of(), cell -> true).getFirst().cell();
        var next = FallbackSites.lockers(plan, CENTER, List.of(first), cell -> true).getFirst().cell();
        assertTrue(distance(first, next) >= 2, first + " / " + next);
    }

    // Trader stand-ins (design 流浪商人与绿宝石 6), on the built-in camp without its trader: altar landings at
    // (19.5 65 -10.5), (21.5 …) and (23.5 …), the pad's floor around the beacon at (21 65 -15).
    private static final Point ALTAR_LANDING = new Point(19.5, 65, -10.5, 180);

    private static LobbyPlan withoutTrader() {
        var plan = CampPlanFixture.build(0, 65, 0);
        return new LobbyPlan(plan.bounds(), plan.triggers(), plan.models().stream().filter(m -> m.function() != LobbyFunction.TRADER).toList(),
                plan.points(), plan.zones(), plan.altarLights(), plan.texts(), plan.seats());
    }
    private static LobbyPlan withTrader(LobbyPlan plan, FallbackSites.Trader trader) {
        var c = trader.cell();
        return plan.withAdditions(List.of(), List.of(new Model(LobbyFunction.TRADER, new Point(c.x() + .5, c.y(), c.z() + .5, trader.yaw()))));
    }
    /** A cell a body would stand in on the pad, whose floor is the ring at y 65 around the beacon (21 65 -15). */
    private static boolean onThePad(Cell c) {
        return c.x() >= 20 && c.x() <= 22 && c.z() >= -16 && c.z() <= -14 && !(c.x() == 21 && c.z() == -15) && c.y() >= 65;
    }

    @Test void theTraderGoesBesideTheFirstAltarLandingFacingIt() {
        var plan = withoutTrader();
        assertEquals(ALTAR_LANDING, LandingRules.candidates(plan, Landing.ALTAR).getFirst(), "The fixture's first altar landing");
        var trader = FallbackSites.trader(plan, CENTER, List.of(), cell -> true).orElseThrow();
        var cell = trader.cell();
        double d = distance(cell, ALTAR_LANDING.cell());
        assertTrue(d >= FallbackSites.TRADER_MIN && d <= FallbackSites.TRADER_MAX, "2 to 5 blocks from the landing: " + cell);
        assertEquals(new Cell(19, 65, -13), cell, "The nearest acceptable cell, ties by z");
        assertEquals(FallbackSites.facing(cell, ALTAR_LANDING), trader.yaw(), 1e-4, "facing the landing");
        assertEquals(FallbackSites.Beside.ALTAR, trader.beside(), "beside the altar");
        for (var zone : List.of(LobbyFunction.ALTAR_PAD, LobbyFunction.COURTYARD, LobbyFunction.ASSEMBLY))
            assertFalse(plan.inZone(zone, cell.x() + .5, cell.y(), cell.z() + .5, false), "not in the " + zone.id() + ": " + cell);
        for (var taken : FallbackSites.occupied(plan)) assertTrue(distance(taken, cell) >= 2, "clear of " + taken + ": " + cell);
        assertEquals(List.of(), LobbyPlanValidator.validate(withTrader(plan, trader), 64), "A complete camp, near the altar");
    }

    @Test void theTraderNeverStandsOnThePad() {
        var plan = withoutTrader();
        // The world offers only the pad near the altar, and the central landing's ring.
        FallbackSites.Ground ground = cell -> onThePad(cell) || distance(cell, CENTER.cell()) <= FallbackSites.MAX_RADIUS;
        var trader = FallbackSites.trader(plan, CENTER, List.of(), ground).orElseThrow();
        assertFalse(onThePad(trader.cell()), trader.toString());
        assertEquals(FallbackSites.find(plan, CENTER, List.of(), ground).orElseThrow(), trader.cell(), "beside the central landing");
    }

    @Test void noRoomBesideTheFirstAltarLandingTriesTheNext() {
        var plan = withoutTrader();
        var landings = LandingRules.candidates(plan, Landing.ALTAR).stream().map(Point::cell).toList();
        var first = landings.getFirst();
        FallbackSites.Ground ground = cell -> distance(cell, first) > FallbackSites.TRADER_MAX;
        var trader = FallbackSites.trader(plan, CENTER, List.of(), ground).orElseThrow();
        assertTrue(landings.stream().skip(1).anyMatch(l -> distance(trader.cell(), l) <= FallbackSites.TRADER_MAX),
                "beside another altar landing rather than the central one: " + trader + " of " + landings);
        assertEquals(FallbackSites.Beside.ALTAR, trader.beside());
    }

    @Test void noRoomBesideAnyAltarLandingFallsBackToTheCentralLanding() {
        var plan = withoutTrader();
        var landings = LandingRules.candidates(plan, Landing.ALTAR).stream().map(Point::cell).toList();
        FallbackSites.Ground ground = cell -> landings.stream().allMatch(l -> distance(cell, l) > FallbackSites.TRADER_MAX);
        var trader = FallbackSites.trader(plan, CENTER, List.of(), ground).orElseThrow();
        assertEquals(FallbackSites.find(plan, CENTER, List.of(), ground).orElseThrow(), trader.cell(), "beside the central landing");
        assertEquals(FallbackSites.facing(trader.cell(), CENTER), trader.yaw(), 1e-4, "facing the central landing");
        assertEquals(FallbackSites.Beside.CENTRAL, trader.beside(), "told as beside the central landing");
        var far = LobbyPlanValidator.validate(withTrader(plan, trader), 64);
        assertEquals(List.of(ProblemKind.FAR_FROM_TRADER), far.stream().map(Problem::kind).toList(), "acceptance reports it far: " + far);
    }

    @Test void theTraderKeepsClearOfEarlierStandIns() {
        var plan = withoutTrader();
        var first = FallbackSites.trader(plan, CENTER, List.of(), cell -> true).orElseThrow().cell();
        var next = FallbackSites.trader(plan, CENTER, List.of(first), cell -> true).orElseThrow().cell();
        assertTrue(distance(first, next) >= 2, first + " / " + next);
        assertTrue(distance(next, ALTAR_LANDING.cell()) <= FallbackSites.TRADER_MAX, "still beside the altar: " + next);
    }

    @Test void noRoomAnywhereMeansNoTrader() {
        assertTrue(FallbackSites.trader(withoutTrader(), CENTER, List.of(), cell -> false).isEmpty());
    }
}
