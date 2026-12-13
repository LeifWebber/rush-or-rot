package dev.rushorrot.core.lobby.plan;

import java.util.*;

/**
 * Where stand-in facilities go (design 10.4): on a cell whose own block and the one above are free and that rests on a
 * full block, outside every zone, inside the lobby's bounds and at least 2 blocks from every landing, facility and
 * earlier stand-in. Most go on the first central landing's layer, nearest first within radius 2–8; the locker goes
 * beside the vaults instead ({@link #lockers}, design 寄存柜 6), the trader beside the altar landing ({@link #trader},
 * design 流浪商人与绿宝石 6).
 */
public final class FallbackSites {
    public static final int MIN_RADIUS = 2, MAX_RADIUS = 8;
    /** How far from a vault a locker stand-in may still go when none of its {@link LobbyPlanValidator#LOCKER_REACH} has room. */
    public static final int LOCKER_SEARCH = 16;
    /** How far from an altar landing, block centre to block centre, a trader stand-in goes: 2 to 5 blocks. */
    public static final int TRADER_MIN = 2, TRADER_MAX = 5;
    /** Squared distance a stand-in keeps from everything else. */
    private static final int CLEARANCE_SQR = 4;

    /** The world's answer for one cell: it and the block above are air, and the block below is full and solid. */
    @FunctionalInterface
    public interface Ground { boolean free(Cell cell); }

    private FallbackSites() {}

    /** Every cell within the ring around {@code center}'s cell, nearest first; ties go by z, then x. */
    public static List<Cell> candidates(Point center) {
        var origin = center.cell();
        var cells = new ArrayList<Cell>();
        for (int dz = -MAX_RADIUS; dz <= MAX_RADIUS; dz++)
            for (int dx = -MAX_RADIUS; dx <= MAX_RADIUS; dx++) {
                int d = dx * dx + dz * dz;
                if (d >= MIN_RADIUS * MIN_RADIUS && d <= MAX_RADIUS * MAX_RADIUS) cells.add(origin.offset(dx, 0, dz));
            }
        cells.sort(Comparator.<Cell>comparingInt(c -> sqr(c.x() - origin.x()) + sqr(c.z() - origin.z()))
                .thenComparingInt(Cell::z).thenComparingInt(Cell::x));
        return List.copyOf(cells);
    }

    /** Every cell already taken by a landing, display slot, model, trigger, text slot or altar light. */
    public static List<Cell> occupied(LobbyPlan plan) {
        var taken = new ArrayList<Cell>();
        // A point between blocks (a booth on a 2×2 plinth) takes every block a body standing there overlaps.
        plan.points().values().forEach(points -> points.forEach(p -> taken.addAll(p.footprint())));
        plan.models().forEach(m -> taken.addAll(m.point().footprint()));
        plan.triggers().forEach(t -> taken.add(t.block() != null ? t.block() : t.anchor().cell()));
        plan.texts().forEach(t -> taken.add(t.sign() != null ? t.sign() : t.anchor().cell()));
        taken.addAll(plan.altarLights());
        return taken;
    }

    /**
     * Every cell within {@code reach} of {@code target}, block centre to block centre, on its layer or one up or down,
     * {@code target} itself left out; nearest first, ties on the target's layer first, then by z, then x.
     */
    public static List<Cell> around(Cell target, double reach) {
        int r = (int) Math.floor(reach);
        var cells = new ArrayList<Cell>();
        for (int dy = -1; dy <= 1; dy++)
            for (int dz = -r; dz <= r; dz++)
                for (int dx = -r; dx <= r; dx++) {
                    int d = dx * dx + dy * dy + dz * dz;
                    if (d > 0 && d <= reach * reach) cells.add(target.offset(dx, dy, dz));
                }
        cells.sort(Comparator.<Cell>comparingInt(c -> distanceSqr(c, target)).thenComparingInt(c -> Math.abs(c.y() - target.y()))
                .thenComparingInt(Cell::z).thenComparingInt(Cell::x));
        return List.copyOf(cells);
    }

    /** The nearest acceptable cell, keeping clear of {@code taken} as well as of the plan's own facilities. */
    public static Optional<Cell> find(LobbyPlan plan, Point center, Collection<Cell> taken, Ground ground) {
        return sites(plan, candidates(center), taken, ground, Set.of()).findFirst();
    }

    /**
     * What a stand-in went beside: the place its function prefers (the vaults for the locker, an altar landing for the
     * trader) or, with no room there, the central landing. Tells the operators where to look.
     */
    public enum Beside { VAULTS, ALTAR, CENTRAL }

    /**
     * A locker stand-in, the yaw it faces and what it went beside: toward the vault it serves ({@link Beside#VAULTS}),
     * or the central landing as a last resort ({@link Beside#CENTRAL}).
     */
    public record Locker(Cell cell, float yaw, Beside beside) {}

    /**
     * Where locker stand-ins go (design 寄存柜 6), on {@code plan} that already holds every other stand-in. Each trial
     * and ominous vault, in that order, that no locker (the plan's own or one placed here) comes within
     * {@link LobbyPlanValidator#LOCKER_REACH} of gets one within that reach: the acceptable cell that also serves the
     * most vaults still without a locker, nearest first among equals, so vaults side by side share one. The courtyard,
     * where vaults usually stand, is no obstacle. A vault with no room in reach gets the nearest acceptable cell within
     * {@link #LOCKER_SEARCH} instead, which acceptance then reports as far; and when no vault found room at all, one
     * locker goes beside {@code center} so there always is one. Empty only when even that finds no room.
     */
    public static List<Locker> lockers(LobbyPlan plan, Point center, Collection<Cell> taken, Ground ground) {
        var vaults = new ArrayList<Cell>();
        for (var f : List.of(LobbyFunction.VAULT, LobbyFunction.OMINOUS_VAULT)) vaults.addAll(blocks(plan, f));
        var lockers = new ArrayList<>(blocks(plan, LobbyFunction.LOCKER));
        var avoid = new ArrayList<>(taken);
        var placed = new ArrayList<Locker>();
        var welcome = Set.of(LobbyFunction.COURTYARD);
        for (var vault : vaults) {
            if (served(vault, lockers)) continue;
            var uncovered = vaults.stream().filter(v -> !served(v, lockers)).toList();
            Cell best = null;
            int most = 0;
            for (var cell : sites(plan, around(vault, LobbyPlanValidator.LOCKER_REACH), avoid, ground, welcome).toList()) {
                int serves = (int) uncovered.stream().filter(v -> within(cell, v)).count();
                if (serves > most) { best = cell; most = serves; }
            }
            if (best == null) best = sites(plan, around(vault, LOCKER_SEARCH), avoid, ground, welcome).findFirst().orElse(null);
            if (best == null) continue;
            lockers.add(best);
            avoid.add(best);
            placed.add(new Locker(best, facing(best, new Point(vault.x() + .5, vault.y(), vault.z() + .5, 0)), Beside.VAULTS));
        }
        if (lockers.isEmpty())
            find(plan, center, avoid, ground).ifPresent(cell -> placed.add(new Locker(cell, facing(cell, center), Beside.CENTRAL)));
        return List.copyOf(placed);
    }

    /**
     * A trader stand-in, the yaw it faces and what it went beside: toward the altar landing ({@link Beside#ALTAR}), or
     * the central landing as a last resort ({@link Beside#CENTRAL}).
     */
    public record Trader(Cell cell, float yaw, Beside beside) {}

    /**
     * Where a trader stand-in goes (design 流浪商人与绿宝石 6): the nearest acceptable cell {@link #TRADER_MIN} to
     * {@link #TRADER_MAX} blocks from an altar landing, the plan's first that has room, on its layer or one up or down, facing it. The
     * altar's pads and every other zone are obstacles, so monsters do not trade standing on the altar; only the
     * courtyard is welcome, as for the locker, since an altar built inside it has no cell outside it nearby. With no
     * room at any of them, or no altar landing, it goes beside {@code center} like the other models do. Empty only when neither
     * has room.
     */
    public static Optional<Trader> trader(LobbyPlan plan, Point center, Collection<Cell> taken, Ground ground) {
        for (var landing : LandingRules.candidates(plan, Landing.ALTAR)) {
            var origin = landing.cell();
            var near = around(origin, TRADER_MAX).stream().filter(c -> distanceSqr(c, origin) >= TRADER_MIN * TRADER_MIN).toList();
            var site = sites(plan, near, taken, ground, Set.of(LobbyFunction.COURTYARD)).findFirst();
            if (site.isPresent()) return site.map(cell -> new Trader(cell, facing(cell, landing), Beside.ALTAR));
        }
        return find(plan, center, taken, ground).map(cell -> new Trader(cell, facing(cell, center), Beside.CENTRAL));
    }

    /**
     * The acceptable cells among {@code candidates}, in their order and tested lazily: inside the bounds with the block
     * above, outside every zone but those {@code welcome}, clear of the plan's facilities and {@code taken}, free in the world.
     */
    private static java.util.stream.Stream<Cell> sites(LobbyPlan plan, List<Cell> candidates, Collection<Cell> taken, Ground ground,
            Set<LobbyFunction> welcome) {
        var avoid = new ArrayList<>(occupied(plan));
        avoid.addAll(taken);
        return candidates.stream()
                .filter(cell -> plan.bounds().contains(cell) && plan.bounds().contains(cell.offset(0, 1, 0)))
                .filter(cell -> !inAnyZone(plan, cell, welcome))
                .filter(cell -> avoid.stream().noneMatch(o -> distanceSqr(o, cell) < CLEARANCE_SQR))
                .filter(ground::free);
    }

    /** The yaw that looks from {@code from}'s centre toward {@code to}, in Minecraft's convention (0 = south, 90 = west). */
    public static float facing(Cell from, Point to) {
        double dx = to.x() - (from.x() + .5), dz = to.z() - (from.z() + .5);
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    private static boolean inAnyZone(LobbyPlan plan, Cell cell, Set<LobbyFunction> welcome) {
        for (var entry : plan.zones().entrySet()) {
            if (welcome.contains(entry.getKey())) continue;
            for (var zone : entry.getValue()) if (zone.contains(cell.x() + .5, cell.y(), cell.z() + .5, false)) return true;
        }
        return false;
    }
    /** The blocks {@code f} is bound to. */
    private static List<Cell> blocks(LobbyPlan plan, LobbyFunction f) {
        return plan.triggers(f).stream().map(Trigger::block).filter(Objects::nonNull).toList();
    }
    private static boolean served(Cell vault, List<Cell> lockers) { return lockers.stream().anyMatch(l -> within(l, vault)); }
    /** Within {@link LobbyPlanValidator#LOCKER_REACH}, the way acceptance measures it. */
    private static boolean within(Cell a, Cell b) { return distanceSqr(a, b) <= LobbyPlanValidator.LOCKER_REACH * LobbyPlanValidator.LOCKER_REACH; }
    private static int distanceSqr(Cell a, Cell b) { return sqr(a.x() - b.x()) + sqr(a.y() - b.y()) + sqr(a.z() - b.z()); }
    private static int sqr(int v) { return v * v; }
}
