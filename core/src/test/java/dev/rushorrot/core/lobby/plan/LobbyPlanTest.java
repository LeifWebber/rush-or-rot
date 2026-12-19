package dev.rushorrot.core.lobby.plan;

import static dev.rushorrot.core.lobby.plan.LobbyFunction.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class LobbyPlanTest {
    static final Box BOUNDS = new Box(new Cell(-50, 0, -50), new Cell(50, 100, 50));

    /** A mutable plan description; {@link #build()} gives a plan that passes validation. */
    static final class Draft {
        Box bounds = BOUNDS;
        final List<Trigger> triggers = new ArrayList<>();
        final List<Model> models = new ArrayList<>();
        final Map<LobbyFunction, List<Point>> points = new EnumMap<>(LobbyFunction.class);
        final Map<LobbyFunction, List<Zone>> zones = new EnumMap<>(LobbyFunction.class);
        final List<Cell> altarLights = new ArrayList<>();
        final List<TextSlot> texts = new ArrayList<>();
        final Map<LobbyFunction, List<Seat>> seats = new EnumMap<>(LobbyFunction.class);
        final Map<Point, Integer> archiveRanks = new HashMap<>();
        final Map<Point, StandStyle> standStyles = new HashMap<>();
        final List<Figure> figures = new ArrayList<>();

        Draft() {
            zone(ASSEMBLY, Zone.box(new Cell(0, 64, -16), 3, 2, 3));
            zone(COURTYARD, Zone.box(new Cell(20, 64, 10), 5, 3, 5));
            zone(ALTAR_PAD, new Zone.Floor(Set.of(new Cell(20, 64, -15), new Cell(21, 64, -15))));
            // Three of each landing, the fewest the workshop accepts.
            for (int i = 0; i < 3; i++) {
                point(LANDING_CENTRAL, 0.5 + 2 * i, 65, 0.5);
                point(LANDING_MONSTER, 16.5 + 3 * i, 65, 13.5);
                point(LANDING_ALTAR, 18.5 + 2 * i, 65, -12.5);
            }
            // Three rows of four inside the courtyard, where a monster can click them.
            for (int i = 0; i < 12; i++) point(DISPLAY_SLOT, 15.5 + i % 4 * 3, 65, 5.5 + i / 4 * 3);
            for (var f : List.of(RULES, HISTORY, PAGE_PREV, PAGE_NEXT)) block(f, -10 - triggers.size(), "minecraft:lectern");
            block(VAULT, 27, "minecraft:vault");
            block(OMINOUS_VAULT, 29, "minecraft:vault");
            block(LOCKER, 28, "minecraft:ender_chest");
            for (var f : List.of(ROLE_ZOMBIE, ROLE_SKELETON, ROLE_CREEPER, MERCHANT)) models.add(new Model(f, new Point(17 + 4 * models.size(), 65, -4, 0)));
            // Beside the altar pad, facing it.
            models.add(new Model(TRADER, new Point(24.5, 65, -14.5, 90)));
            // The honours corner, away from everything else: the podium, the archive's three stands and its
            // buttons, and the mod author's stand.
            point(PODIUM, -20.5, 66, 20.5);
            for (int i = 0; i < 3; i++) point(ARCHIVE_SLOT, -30.5 + 3 * i, 65, 20.5);
            point(MOD_AUTHOR_SLOT, -15.5, 65, 20.5);
            block(ARCHIVE_PREV, -16, "minecraft:stone_button");
            block(ARCHIVE_NEXT, -17, "minecraft:stone_button");
            block(ARCHIVE_INDEX, -18, "minecraft:lectern");
        }
        /** Moves the one trader to {@code (x, y, z)}, for an altar moved away from the draft's own. */
        void trader(double x, double y, double z) {
            models.removeIf(m -> m.function() == TRADER);
            models.add(new Model(TRADER, new Point(x, y, z, 0)));
        }
        void zone(LobbyFunction f, Zone zone) { zones.computeIfAbsent(f, k -> new ArrayList<>()).add(zone); }
        void point(LobbyFunction f, double x, double y, double z) { points.computeIfAbsent(f, k -> new ArrayList<>()).add(new Point(x, y, z, 0)); }
        void block(LobbyFunction f, int x, String id) {
            var cell = new Cell(x, 65, 1);
            triggers.add(new Trigger(f, cell, id, new Point(x + .5, 65, 1.5, 0)));
        }
        LobbyPlan build() { return new LobbyPlan(bounds, triggers, models, points, zones, altarLights, texts, seats, archiveRanks, standStyles, figures); }
        List<Problem> problems() { return LobbyPlanValidator.validate(build(), 256); }
    }

    static List<ProblemKind> kinds(List<Problem> problems) { return problems.stream().map(Problem::kind).toList(); }

    @Test void completePlanHasNoProblems() {
        assertEquals(List.of(), new Draft().problems());
    }
    @Test void displaySlotsAreOrderedByYThenZThenX() {
        var draft = new Draft();
        draft.points.put(DISPLAY_SLOT, new ArrayList<>(List.of(new Point(1, 66, 0, 0), new Point(2, 65, 1, 0), new Point(1, 65, 1, 0), new Point(9, 65, 0, 0))));
        assertEquals(List.of(new Point(9, 65, 0, 0), new Point(1, 65, 1, 0), new Point(2, 65, 1, 0), new Point(1, 66, 0, 0)), draft.build().points(DISPLAY_SLOT));
        assertEquals(4, draft.build().displayCapacity());
    }
    @Test void queriesByFunction() {
        var draft = new Draft();
        draft.altarLights.add(new Cell(20, 70, -15));
        draft.texts.add(new TextSlot(STATUS, new Cell(0, 66, 3), new Point(0.5, 66, 3.5, 0)));
        var plan = draft.build();
        assertEquals(1, plan.count(ALTAR_LIGHT));
        assertEquals(1, plan.count(STATUS));
        assertEquals(1, plan.count(RULES));
        assertEquals(12, plan.count(DISPLAY_SLOT));
        assertEquals(3, plan.count(LANDING_ALTAR));
        assertEquals(new Point(18.5, 65, -12.5, 0), plan.points(LANDING_ALTAR).getFirst());
        assertTrue(plan.inZone(ASSEMBLY, 0.5, 64, -16.5, false));
        assertFalse(plan.inZone(ASSEMBLY, 0.5, 64, 0.5, false));
        assertEquals(Optional.of(plan.zones(ALTAR_PAD).getFirst()), plan.zoneAt(ALTAR_PAD, 21.5, 65, -14.5, false));
        assertTrue(plan.zoneAt(ALTAR_PAD, 22.5, 65, -14.5, false).isEmpty());
        var more = plan.withAdditions(List.of(new Trigger(HISTORY, new Cell(2, 65, 2), "minecraft:lectern", new Point(2.5, 65, 2.5, 0))),
                List.of(new Model(MERCHANT, new Point(3, 65, 3, 0))));
        assertEquals(2, more.count(HISTORY));
        assertEquals(2, more.models(MERCHANT).size());
        assertEquals(1, plan.count(HISTORY));
    }
    @Test void constructorRejectsBindingsAFunctionDoesNotHave() {
        var draft = new Draft();
        draft.points.put(ASSEMBLY, List.of(new Point(0, 0, 0, 0)));
        assertThrows(IllegalArgumentException.class, draft::build);
        var zones = new Draft();
        zones.zones.put(LANDING_CENTRAL, List.of(Zone.box(new Cell(0, 0, 0), 0, 0, 0)));
        assertThrows(IllegalArgumentException.class, zones::build);
        var models = new Draft();
        models.models.add(new Model(RULES, new Point(0, 0, 0, 0)));
        assertThrows(IllegalArgumentException.class, models::build);
        var lights = new Draft();
        lights.triggers.add(new Trigger(ALTAR_LIGHT, new Cell(0, 0, 0), "minecraft:tinted_glass", new Point(0, 0, 0, 0)));
        assertThrows(IllegalArgumentException.class, lights::build);
    }

    @Test void missingRequiredFunctions() {
        var draft = new Draft();
        draft.triggers.removeIf(t -> t.function() == HISTORY);
        draft.points.remove(LANDING_CENTRAL);
        var problems = draft.problems();
        assertEquals(List.of(ProblemKind.MISSING, ProblemKind.MISSING), kinds(problems));
        assertTrue(problems.stream().allMatch(p -> p.severity() == Severity.ERROR));
        assertTrue(problems.stream().anyMatch(p -> p.message().equals("缺少【战绩】：至少需要 1 个，现在 0 个")));
        assertEquals(List.of(HISTORY), LobbyPlanValidator.missingWithFallback(problems));
    }
    @Test void seatsCountTowardTheAssemblyAndItsCapacity() {
        var draft = new Draft();
        draft.zones.remove(ASSEMBLY);
        var missing = draft.problems();
        assertEquals(List.of(ProblemKind.MISSING), kinds(missing));
        assertEquals("缺少【集结区】：放一个集结区区域或绑定一个席位", missing.getFirst().message(), "A function of several forms names each way to bind it");
        draft.seats.put(ASSEMBLY, List.of(new Seat.Ride(new Point(3.5, 65, 3.5, 0), 2), new Seat.Ride(new Point(5.5, 65, 3.5, 0), 1),
                new Seat.Bed(new Cell(7, 65, 3))));
        var plan = draft.build();
        assertEquals(3, plan.count(ASSEMBLY));
        assertEquals(4, plan.seatCapacity(ASSEMBLY), "A plain boat seats two");
        var problems = draft.problems();
        assertEquals(List.of(ProblemKind.CAPACITY), kinds(problems), "Only seats: publishable, with a reminder");
        assertEquals(Severity.WARNING, problems.getFirst().severity());
        assertEquals("【集结区】只有 4 个席位，最多 4 人能准备，建议至少 8 个", problems.getFirst().message());
        draft.zone(ASSEMBLY, Zone.box(new Cell(0, 64, -16), 3, 2, 3));
        assertEquals(List.of(), draft.problems(), "Seats beside a zone hold no limit");
    }
    @Test void eightAssemblySeatsAreEnough() {
        var draft = new Draft();
        draft.zones.remove(ASSEMBLY);
        var seats = new ArrayList<Seat>();
        for (int i = 0; i < 4; i++) seats.add(new Seat.Ride(new Point(3.5 + 2 * i, 65, 3.5, 0), 2));
        draft.seats.put(ASSEMBLY, seats);
        assertEquals(8, draft.build().seatCapacity(ASSEMBLY));
        assertEquals(List.of(), draft.problems(), "Eight places hold a full lobby: no reminder");
        draft.seats.put(ASSEMBLY, new ArrayList<>(seats.subList(0, 3)));
        assertEquals(List.of(ProblemKind.CAPACITY), kinds(draft.problems()), "Six places still get one");
    }
    @Test void anAltarOfSeatsAloneIsComplete() {
        var draft = new Draft();
        draft.zones.remove(ALTAR_PAD);
        var missing = draft.problems();
        assertEquals(List.of(ProblemKind.MISSING), kinds(missing));
        assertEquals("缺少【复生祭坛】：放一个复生祭坛区域或绑定一个席位", missing.getFirst().message());
        var bed = new Seat.Bed(new Cell(20, 64, -15));
        draft.seats.put(ALTAR_PAD, List.of(bed));
        var plan = draft.build();
        assertEquals(1, plan.count(ALTAR_PAD));
        assertEquals(List.of(), draft.problems(), "One bed of rebirth is an altar, with no 'at most N players' reminder");
        assertEquals(List.of(bed.anchor()), plan.anchors(ALTAR_PAD));
        draft.zone(ALTAR_PAD, new Zone.Floor(Set.of(new Cell(30, 64, -15))));
        assertEquals(List.of(new Point(30.5, 65, -14.5, 0), bed.anchor()), draft.build().anchors(ALTAR_PAD), "Pads first, then seats");
        assertEquals(new Presence.InZone(draft.build().zones(ALTAR_PAD).getFirst()).anchor(), new Point(30.5, 65, -14.5, 0));
    }
    @Test void seatsOfTheAssemblyAndTheAltarStayOutOfEachOthersZones() {
        var draft = new Draft();
        draft.seats.put(ALTAR_PAD, List.of(new Seat.Bed(new Cell(0, 64, -16))));
        draft.trader(10.5, 65, -15.5); // Within reach of both the pad and the bed.
        var problems = draft.problems();
        assertEquals(List.of(ProblemKind.ZONE), kinds(problems));
        assertEquals(ALTAR_PAD, problems.getFirst().function());
        assertEquals("【复生祭坛】的席位在【集结区】里，坐上或躺上去会同时触发两边", problems.getFirst().message());
        var cushion = new Draft();
        cushion.seats.put(ASSEMBLY, List.of(new Seat.Ride(new Point(20.5, 65, -14.5, 0), 1)));
        assertEquals(List.of(ProblemKind.ZONE), kinds(cushion.problems()), "An assembly cushion on the altar pad");
        var apart = new Draft();
        apart.seats.put(ALTAR_PAD, List.of(new Seat.Ride(new Point(10.5, 65, 10.5, 0), 1)));
        apart.trader(16.5, 65, -2.5); // Within reach of both the pad and the cushion.
        apart.seats.put(ASSEMBLY, List.of(new Seat.Bed(new Cell(-5, 64, 5))));
        assertEquals(List.of(), apart.problems());
    }
    @Test void seatsStayInBoundsAndABedIsOneSeat() {
        var draft = new Draft();
        draft.seats.put(ASSEMBLY, List.of(new Seat.Bed(new Cell(60, 65, 0))));
        assertEquals(List.of(ProblemKind.BOUNDS), kinds(draft.problems()));
        var twice = new Draft();
        twice.seats.put(ASSEMBLY, List.of(new Seat.Bed(new Cell(7, 65, 3)), new Seat.Bed(new Cell(7, 65, 3))));
        assertThrows(IllegalArgumentException.class, twice::build);
        var wrong = new Draft();
        wrong.seats.put(COURTYARD, List.of(new Seat.Bed(new Cell(7, 65, 3))));
        assertThrows(IllegalArgumentException.class, wrong::build, "The courtyard takes no seats");
        assertThrows(IllegalArgumentException.class, () -> new Seat.Ride(new Point(0, 0, 0, 0), 0));
        var bed = new Seat.Bed(new Cell(7, 65, 3));
        assertEquals(new Cell(7, 65, 3), bed.cell());
        assertEquals(1, bed.capacity());
        assertEquals(Seat.Kind.BED, bed.kind());
        assertEquals(new Presence.OnSeat(bed).anchor(), bed.anchor());
    }
    /** One bed bound to two functions: one sleeper would be at both. Bound twice, the plan itself refuses it. */
    @Test void aBedOfTwoFunctionsIsRefused() {
        var both = new Draft();
        both.seats.put(ASSEMBLY, List.of(new Seat.Bed(new Cell(-5, 64, 5))));
        both.seats.put(ALTAR_PAD, List.of(new Seat.Bed(new Cell(-5, 64, 5))));
        assertThrows(IllegalArgumentException.class, both::build);
    }
    /** Two ride seats on one spot are one entity counted twice, or one rider at two places; a block apart they are two. */
    @Test void rideSeatsOnOneSpotAreRefused() {
        var same = new Draft();
        same.seats.put(ASSEMBLY, List.of(new Seat.Ride(new Point(3.5, 65, 3.5, 0), 1), new Seat.Ride(new Point(3.5, 65.005, 3.5, 90), 2)));
        var problems = same.problems();
        assertEquals(List.of(ProblemKind.MARKER), kinds(problems));
        assertEquals(Severity.ERROR, problems.getFirst().severity());
        assertEquals(new Cell(3, 65, 3), problems.getFirst().where());
        var across = new Draft();
        across.seats.put(ASSEMBLY, List.of(new Seat.Ride(new Point(-5.5, 64, 5.5, 0), 1)));
        across.seats.put(ALTAR_PAD, List.of(new Seat.Ride(new Point(-5.5, 64, 5.5, 0), 1)));
        var crossed = across.problems();
        assertTrue(crossed.stream().anyMatch(p -> p.kind() == ProblemKind.MARKER && p.severity() == Severity.ERROR
                && p.message().contains("【集结区】和【复生祭坛】的席位重合")), crossed.toString());
        var row = new Draft();
        row.seats.put(ASSEMBLY, List.of(new Seat.Ride(new Point(3.5, 65, 3.5, 0), 1), new Seat.Ride(new Point(4.5, 65, 3.5, 0), 1),
                new Seat.Ride(new Point(5.5, 65, 3.5, 0), 1)));
        assertEquals(List.of(), row.problems().stream().filter(p -> p.kind() == ProblemKind.MARKER).toList(), "A row of cushions is fine");
    }
    @Test void countsOutsideTheRange() {
        var draft = new Draft();
        for (int i = 0; i < 16; i++) draft.point(LANDING_CENTRAL, 1.5 + i, 65, 5.5);
        for (int i = 0; i < 5; i++) draft.altarLights.add(new Cell(20, 70 + i, -15));
        var problems = draft.problems();
        assertEquals(List.of(ProblemKind.COUNT, ProblemKind.COUNT), kinds(problems));
        assertEquals(Set.of(LANDING_CENTRAL, ALTAR_LIGHT), Set.of(problems.get(0).function(), problems.get(1).function()));
        assertTrue(LobbyPlanValidator.missingWithFallback(problems).isEmpty());
    }
    @Test void emptyZone() {
        var draft = new Draft();
        draft.zone(COURTYARD, new Zone.Floor(Set.of()));
        assertEquals(List.of(ProblemKind.ZONE), kinds(draft.problems()));
    }
    /** Issue #165: a scan reports empty floors at their markers itself; the validator neither repeats them nor calls the function missing. */
    @Test void emptyZonesAlreadyReportedAreNotReportedAgain() {
        var draft = new Draft();
        draft.zone(COURTYARD, new Zone.Floor(Set.of()));
        assertEquals(List.of(), LobbyPlanValidator.validate(draft.build(), 256, true));
        draft.zones.put(ASSEMBLY, new ArrayList<>(List.of(new Zone.Floor(Set.of()))));
        assertEquals(List.of(), LobbyPlanValidator.validate(draft.build(), 256, true), "The empty zone still counts as the assembly");
        assertEquals(List.of(ProblemKind.ZONE, ProblemKind.ZONE), kinds(LobbyPlanValidator.validate(draft.build(), 256, false)));
    }
    @Test void assemblyMustNotOverlapAltarPadOrCourtyard() {
        var draft = new Draft();
        draft.zone(COURTYARD, Zone.box(new Cell(0, 64, -12), 1, 1, 1));
        assertEquals(List.of(ProblemKind.ZONE), kinds(draft.problems()));
        var altar = new Draft();
        altar.zone(ALTAR_PAD, new Zone.Floor(Set.of(new Cell(0, 63, -16))));
        altar.trader(10.5, 65, -15.5); // Within reach of both pads.
        assertEquals(List.of(ProblemKind.ZONE), kinds(altar.problems()));
        var apart = new Draft();
        apart.zone(ALTAR_PAD, Zone.box(new Cell(24, 64, 14), 1, 1, 1)); // altar pad may share the courtyard
        apart.trader(24.5, 65, 0.5); // Within reach of both pads.
        assertEquals(List.of(), apart.problems());
    }
    @Test void landingsStayOutOfAssemblyAndAltarPad() {
        var draft = new Draft();
        draft.point(LANDING_MONSTER, 0.5, 64, -16.5);
        draft.point(DISPLAY_SLOT, 20.5, 65, -14.5);
        // Both are far from the courtyard too, which has its own test.
        var problems = draft.problems().stream().filter(p -> p.kind() != ProblemKind.OUT_OF_COURTYARD).toList();
        assertEquals(List.of(ProblemKind.ZONE, ProblemKind.ZONE), kinds(problems));
        assertEquals(List.of(LANDING_MONSTER, DISPLAY_SLOT), problems.stream().map(Problem::function).toList());
    }
    /** Design 工坊标记说明 4: monsters hunt from the courtyard, so its display slots and landings belong in or by it. */
    @Test void displaySlotsAndMonsterLandingsBelongToTheCourtyard() {
        // The courtyard spans x 15..25, z 5..15 from y 64; a slot three blocks out is still clicked from inside.
        var near = new Draft();
        near.point(DISPLAY_SLOT, 20.5, 65, 18.5);
        near.point(DISPLAY_SLOT, 27.5, 65, 10.5);
        assertEquals(List.of(), near.problems());

        var far = new Draft();
        far.point(DISPLAY_SLOT, 20.5, 65, 19.5);
        far.point(DISPLAY_SLOT, 40.5, 65, 10.5);
        far.point(DISPLAY_SLOT, 20.5, 70, 10.5);
        far.point(LANDING_MONSTER, 40.5, 65, 0.5);
        var problems = far.problems();
        assertEquals(List.of(ProblemKind.OUT_OF_COURTYARD, ProblemKind.OUT_OF_COURTYARD), kinds(problems));
        var slots = problems.getFirst();
        assertEquals(Severity.ERROR, slots.severity());
        assertEquals(DISPLAY_SLOT, slots.function());
        assertEquals(new Cell(40, 65, 10), slots.where(), "The first in display order");
        assertTrue(slots.message().startsWith("有 3 个【追猎目标展位】离【怪物庭院】超过 3 格"), slots.message());
        var landing = problems.get(1);
        assertEquals(Severity.WARNING, landing.severity());
        assertEquals(LANDING_MONSTER, landing.function());
        assertEquals(new Cell(40, 65, 0), landing.where());
        assertEquals("【庭院落点】不在庭院里", PublishBlockers.label(landing));
        assertEquals("【追猎目标展位】离庭院太远", PublishBlockers.label(slots));
    }
    /** The altar landing is required, and reminded about when no part of the altar is within 8 blocks and 3 up or down. */
    @Test void altarLandingsBelongBesideTheAltar() {
        var none = new Draft();
        none.points.remove(LANDING_ALTAR);
        var missing = none.problems();
        assertEquals(List.of(ProblemKind.MISSING), kinds(missing));
        assertEquals(Severity.ERROR, missing.getFirst().severity());
        assertEquals("缺少【祭坛落点】：至少需要 3 个，现在 0 个", missing.getFirst().message());

        // The pad stands on (20..21, 64, -15): its nearest standing spot is (21.5, 65, -14.5).
        assertEquals(List.of(), farFromAltar(21.5 + 8, 65, -14.5), "Eight blocks across");
        assertEquals(List.of(), farFromAltar(21.5, 68, -10.5), "Three blocks up a dais");
        assertEquals(List.of(), farFromAltar(21.5, 62, -10.5), "Three blocks down");
        var far = farFromAltar(30.5, 65, -14.5);
        assertEquals(1, far.size(), "Nine blocks across");
        var problem = far.getFirst();
        assertEquals(Severity.WARNING, problem.severity());
        assertEquals(new Cell(30, 65, -15), problem.where());
        assertEquals("【祭坛落点】（30 65 -15）离【复生祭坛】太远，怪物去祭坛可能比较折腾", problem.message());
        assertEquals("【祭坛落点】离祭坛太远", PublishBlockers.label(problem));
        assertEquals(1, farFromAltar(21.5, 69, -10.5).size(), "Another storey up");

        // A box pad counts from its nearest column, at any height its feet may stand.
        var box = new Draft();
        box.zones.put(ALTAR_PAD, new ArrayList<>(List.of(Zone.box(new Cell(40, 64, 0), 1, 2, 1))));
        box.trader(44.5, 65, 0.5);
        box.points.put(LANDING_ALTAR, new ArrayList<>(List.of(new Point(45.5, 65, 0.5, 0), new Point(49.5, 69, 0.5, 0), new Point(50.5, 66, 0.5, 0))));
        assertEquals(List.of(new Cell(50, 66, 0)), box.problems().stream().map(Problem::where).toList());

        // So does a bed of rebirth, from where its sleeper lies.
        var bed = new Draft();
        bed.zones.remove(ALTAR_PAD);
        bed.seats.put(ALTAR_PAD, List.of(new Seat.Bed(new Cell(40, 64, -15))));
        bed.trader(42.5, 65, -14.5);
        bed.points.put(LANDING_ALTAR, new ArrayList<>(List.of(new Point(42.5, 65, -14.5, 0), new Point(48.5, 65, -14.5, 0), new Point(40.5, 65, -5.5, 0))));
        assertEquals(List.of(new Cell(40, 65, -6)), bed.problems().stream().map(Problem::where).toList());
    }
    @Test void aMissingLockerBlocksPublishingAndHasAFallback() {
        var draft = new Draft();
        draft.triggers.removeIf(t -> t.function() == LOCKER);
        var problems = draft.problems();
        assertEquals(List.of(ProblemKind.MISSING), kinds(problems), "No locker, no distance reminder either");
        assertEquals(Severity.ERROR, problems.getFirst().severity(), "The workshop does not publish without one");
        assertEquals("缺少【寄存柜】：至少需要 1 个，现在 0 个", problems.getFirst().message());
        assertEquals(List.of(LOCKER), LobbyPlanValidator.missingWithFallback(problems), "An old pack gets a stand-in");
        assertEquals(List.of(new PublishBlockers.Need(LOCKER, Binding.BLOCK, 1, true)), PublishBlockers.needs(problems, f -> 0),
                "The checklist hands out a marker and an ender chest");
    }
    @Test void aVaultFartherThanFiveBlocksFromEveryLockerIsWarnedAbout() {
        // Vaults stand at (27, 65, 1) and (29, 65, 1); the draft's locker sits between them.
        assertEquals(List.of(), farFromLocker(new Cell(32, 65, 1)), "Exactly five blocks from the vault is near enough");
        assertEquals(List.of(), farFromLocker(new Cell(30, 69, 1)), "So is (3, 4, 0) from it, five on the diagonal");
        var far = farFromLocker(new Cell(32, 65, 2));
        assertEquals(1, far.size(), "Just over five, (5, 0, 1), from the vault only: " + far);
        var problem = far.getFirst();
        assertEquals(Severity.WARNING, problem.severity());
        assertEquals(VAULT, problem.function());
        assertEquals(new Cell(27, 65, 1), problem.where(), "Placed at the vault it names");
        assertEquals("寄存柜距离试炼宝库（27 65 1）太远，玩家存东西可能不方便", problem.message());
        assertEquals("【试炼宝库】离寄存柜太远", PublishBlockers.label(problem));

        // Each vault is named on its own, by its own name.
        var ominous = farFromLocker(new Cell(23, 65, 1));
        assertEquals(List.of(OMINOUS_VAULT), ominous.stream().map(Problem::function).toList(), "Six from the ominous vault, four from the other");
        assertEquals("寄存柜距离不祥宝库（29 65 1）太远，玩家存东西可能不方便", ominous.getFirst().message());
        var both = farFromLocker(new Cell(40, 65, 1));
        assertEquals(List.of(VAULT, OMINOUS_VAULT), both.stream().map(Problem::function).toList());
        assertEquals(List.of(new Cell(27, 65, 1), new Cell(29, 65, 1)), both.stream().map(Problem::where).toList());

        // The nearest of several lockers counts.
        var draft = new Draft();
        draft.triggers.removeIf(t -> t.function() == LOCKER);
        // Five from one vault and farther from the other each, so every vault is near only its own nearest.
        for (var c : List.of(new Cell(22, 65, 1), new Cell(34, 65, 1), new Cell(-20, 65, 1)))
            draft.triggers.add(new Trigger(LOCKER, c, "minecraft:ender_chest", new Point(c.x() + .5, 66, c.z() + .5, 0)));
        assertEquals(List.of(), draft.problems(), "Every vault has a locker within five blocks");
    }
    @Test void aMissingTraderBlocksPublishingAndHasAFallback() {
        var draft = new Draft();
        draft.models.removeIf(m -> m.function() == TRADER);
        var problems = draft.problems();
        assertEquals(List.of(ProblemKind.MISSING), kinds(problems), "No trader, no distance reminder either");
        assertEquals(Severity.ERROR, problems.getFirst().severity(), "The workshop does not publish without one");
        assertEquals("缺少【流浪商人】：放一个流浪商人模型或绑定一个点击方块或实体", problems.getFirst().message());
        assertEquals(List.of(TRADER), LobbyPlanValidator.missingWithFallback(problems), "An old pack gets a stand-in");
        assertEquals(List.of(new PublishBlockers.Need(TRADER, Binding.MODEL, 1, false)), PublishBlockers.needs(problems, f -> 0),
                "The checklist hands out a model marker");
    }
    @Test void anAltarFartherThanSixteenBlocksFromEveryTraderIsWarnedAbout() {
        // The pad's floor is (20, 64, -15) and (21, 64, -15): players stand at y 65, the nearer at (21.5, 65, -14.5).
        assertEquals(List.of(), farFromTrader(new Point(37.5, 65, -14.5, 0)), "Exactly sixteen blocks from the pad is near enough");
        assertEquals(List.of(), farFromTrader(new Point(21.5, 65 + 16, -14.5, 0)), "So is sixteen straight up");
        var far = farFromTrader(new Point(37.6, 65, -14.5, 0));
        assertEquals(1, far.size(), "Just over sixteen: " + far);
        var problem = far.getFirst();
        assertEquals(Severity.WARNING, problem.severity());
        assertEquals(TRADER, problem.function());
        var anchor = new Draft().build().zones(ALTAR_PAD).getFirst().anchor().cell();
        assertEquals(anchor, problem.where(), "Placed at the altar it names");
        assertEquals("流浪商人距离复生祭坛（" + anchor.x() + " " + anchor.y() + " " + anchor.z() + "）太远，玩家复生前买补给可能不方便",
                problem.message());
        assertEquals("【流浪商人】离复生祭坛太远", PublishBlockers.label(problem));

        // A trader bound by a click stands at its anchor; the nearest of several traders counts.
        var draft = new Draft();
        draft.models.removeIf(m -> m.function() == TRADER);
        draft.models.add(new Model(TRADER, new Point(-30.5, 65, -14.5, 0)));
        draft.triggers.add(new Trigger(TRADER, new Cell(30, 65, -15), "minecraft:barrel", new Point(30.5, 66, -14.5, 0)));
        assertEquals(List.of(), draft.problems(), "The clicked trader is near the altar");

        // Every altar is checked on its own: a far second pad and a far bed each get a reminder.
        var two = new Draft();
        two.zones.get(ALTAR_PAD).add(Zone.box(new Cell(-40, 64, -40), 1, 2, 1));
        two.seats.put(ALTAR_PAD, List.of(new Seat.Bed(new Cell(40, 64, 40))));
        var reminders = two.problems();
        assertTrue(reminders.stream().allMatch(p -> p.kind() == ProblemKind.FAR_FROM_TRADER), reminders.toString());
        assertEquals(List.of(new Cell(-40, 64, -40), new Cell(40, 64, 40)), reminders.stream().map(Problem::where).toList());
    }
    /** The problems of the draft with its one trader moved to {@code at}, all of them distance reminders. */
    private static List<Problem> farFromTrader(Point at) {
        var draft = new Draft();
        draft.models.removeIf(m -> m.function() == TRADER);
        draft.models.add(new Model(TRADER, at));
        var problems = draft.problems();
        assertTrue(problems.stream().allMatch(p -> p.kind() == ProblemKind.FAR_FROM_TRADER), problems.toString());
        return problems;
    }
    /** The problems of the draft with its one locker moved to {@code at}, all of them distance reminders. */
    private static List<Problem> farFromLocker(Cell at) {
        var draft = new Draft();
        draft.triggers.removeIf(t -> t.function() == LOCKER);
        draft.triggers.add(new Trigger(LOCKER, at, "minecraft:ender_chest", new Point(at.x() + .5, at.y() + 1, at.z() + .5, 0)));
        var problems = draft.problems();
        assertTrue(problems.stream().allMatch(p -> p.kind() == ProblemKind.FAR_FROM_LOCKER), problems.toString());
        return problems;
    }
    private static List<Problem> farFromAltar(double x, double y, double z) {
        var draft = new Draft();
        // Two landings beside the altar besides the one under test, so the count is right.
        draft.points.put(LANDING_ALTAR, new ArrayList<>(List.of(new Point(x, y, z, 0), new Point(20.5, 65, -12.5, 0), new Point(22.5, 65, -12.5, 0))));
        var problems = draft.problems();
        assertTrue(problems.stream().allMatch(p -> p.kind() == ProblemKind.FAR_FROM_ALTAR), problems.toString());
        return problems;
    }
    @Test void aFloorCourtyardReachesTheSlotsBesideIt() {
        var draft = new Draft();
        var floor = new HashSet<Cell>();
        for (int x = 15; x <= 25; x++) for (int z = 5; z <= 15; z++) floor.add(new Cell(x, 64, z));
        draft.zones.put(COURTYARD, new ArrayList<>(List.of(new Zone.Floor(floor))));
        draft.point(DISPLAY_SLOT, 20.5, 66, 18.5);
        assertEquals(List.of(), draft.problems(), "A slot one block up on a plinth beside the floor");
        draft.point(DISPLAY_SLOT, 20.5, 68, 10.5);
        assertEquals(List.of(ProblemKind.OUT_OF_COURTYARD), kinds(draft.problems()), "A slot on a balcony above the floor");
    }
    @Test void boundsSizeAndContent() {
        var draft = new Draft();
        assertEquals(List.of(ProblemKind.BOUNDS), kinds(LobbyPlanValidator.validate(draft.build(), 64)));
        draft.block(RULES, 60, "minecraft:lectern");
        draft.texts.add(new TextSlot(CREDITS, null, new Point(-60, 65, 0, 0)));
        draft.zone(COURTYARD, Zone.box(new Cell(48, 64, 0), 5, 1, 1));
        var problems = draft.problems();
        assertEquals(List.of(ProblemKind.BOUNDS, ProblemKind.BOUNDS, ProblemKind.BOUNDS), kinds(problems));
        assertTrue(problems.stream().allMatch(p -> p.where() != null));
    }
    @Test void fewDisplaySlotsWarn() {
        var draft = new Draft();
        draft.points.put(DISPLAY_SLOT, new ArrayList<>(draft.points.get(DISPLAY_SLOT).subList(0, 5)));
        var problems = draft.problems();
        assertEquals(List.of(ProblemKind.CAPACITY), kinds(problems));
        assertEquals(Severity.WARNING, problems.getFirst().severity());
    }
    @Test void sixDisplaySlotsAreEnough() {
        var draft = new Draft();
        draft.points.put(DISPLAY_SLOT, new ArrayList<>(draft.points.get(DISPLAY_SLOT).subList(0, 6)));
        assertEquals(List.of(), kinds(draft.problems()));
    }

    /** Design 4.6: a rank two stands share blocks publishing at the second; one no stand can reach only warns. */
    @Test void archiveRanks() {
        var draft = new Draft();
        draft.points.remove(ARCHIVE_SLOT);
        for (int i = 0; i < 3; i++) draft.point(ARCHIVE_SLOT, -20.5 + 3 * i, 65, 10.5);
        var stands = draft.points.get(ARCHIVE_SLOT);
        draft.archiveRanks.put(stands.get(2), 1);
        assertEquals(List.of(), draft.problems());
        assertEquals(stands.get(2), draft.build().archiveStands().getFirst());

        draft.archiveRanks.put(stands.get(0), 1);
        var problems = draft.problems();
        assertEquals(List.of(ProblemKind.RANK), kinds(problems));
        assertEquals(Severity.ERROR, problems.getFirst().severity());
        assertNotNull(problems.getFirst().where());

        draft.archiveRanks.put(stands.get(0), 5);
        problems = draft.problems();
        assertEquals(List.of(ProblemKind.RANK), kinds(problems));
        assertEquals(Severity.WARNING, problems.getFirst().severity());
    }
    @Test void onlyArchiveStandsAreRanked() {
        var draft = new Draft();
        draft.archiveRanks.put(draft.points.get(DISPLAY_SLOT).getFirst(), 1);
        assertThrows(IllegalArgumentException.class, draft::build);
    }
    @Test void crowdedStandsAreAReminderOncePerFunction() {
        var draft = new Draft();
        draft.points.put(ARCHIVE_SLOT, new ArrayList<>(List.of(new Point(0.5, 65, 30.5, 0), new Point(2.0, 65, 30.5, 0),
                new Point(3.5, 65, 30.5, 0), new Point(5.0, 66, 30.5, 0))));
        var problems = draft.problems();
        assertEquals(List.of(ProblemKind.CROWDED), kinds(problems), "Crowded stands are publishable, with one reminder");
        assertEquals(Severity.WARNING, problems.getFirst().severity());
        assertEquals(ARCHIVE_SLOT, problems.getFirst().function());
        assertEquals("【档案展位】有 2 对相邻的挨得不到 2 格（最近的在（2 65 30）），头顶的文字会挤在一起，建议拉开或错开一格高度",
                problems.getFirst().message(), "The stand a block higher is no neighbour");
        assertEquals("【档案展位】摆得太密", PublishBlockers.label(problems.getFirst()));
        draft.points.put(ARCHIVE_SLOT, new ArrayList<>(List.of(new Point(0.5, 65, 30.5, 0), new Point(2.5, 65, 30.5, 0),
                new Point(4.5, 65, 30.5, 0))));
        assertEquals(List.of(), draft.problems(), "Two blocks apart is room enough");
    }
}
