package dev.rushorrot.core.lobby.plan;

import java.util.*;

/**
 * Where each {@link Landing} may put a player, as pure plan geometry; standing safety is the platform's job. Every
 * landing is exact: an arrival stands on one of these points and is never scattered around it, because a scatter
 * cannot see walls and in a built lobby would land players outside the room the builder meant. Arrivals spread by
 * taking the points in turn instead, which is why the workshop asks for at least three of each landing marker.
 */
public final class LandingRules {
    /** Each landing marker's minimum: three keep players arriving together from standing inside one another. */
    public static final int MIN_LANDINGS = 3;
    /** Restore candidates: the assembly cells nearest the zone centres. */
    static final int RESTORE_CANDIDATES = 9;

    /**
     * The exact landings for {@code purpose}. Restore landings stand in the assembly zones nearest each zone's centre:
     * on a floor zone's cells, or on any layer of a volume (feet from its bottom up). Points whose 3×3 surroundings lie
     * wholly in the assembly come first, nearest first, so a restored player does not stand on the zone's edge; the
     * rest follow, so a floor without such a spot (stepped rows, a lone ring) still lands on its own cells.
     */
    public static List<Point> candidates(LobbyPlan plan, Landing purpose) {
        return switch (purpose) {
            case CENTRAL -> plan.points(LobbyFunction.LANDING_CENTRAL);
            case MONSTER -> plan.points(LobbyFunction.LANDING_MONSTER);
            case ALTAR -> plan.points(LobbyFunction.LANDING_ALTAR);
            case RESTORE_READY -> restoreCandidates(plan);
        };
    }

    private record Ranked(Point point, boolean wholly, double distance) {
        static final Comparator<Ranked> ORDER = Comparator.comparing((Ranked r) -> !r.wholly()).thenComparingDouble(Ranked::distance)
                .thenComparingDouble((Ranked r) -> r.point().y()).thenComparingDouble(r -> r.point().z()).thenComparingDouble(r -> r.point().x());
        static Ranked of(LobbyPlan plan, Point stand, Point center) {
            double dx = stand.x() - center.x(), dy = stand.y() - center.y(), dz = stand.z() - center.z();
            var feet = stand.cell();
            return new Ranked(stand, whollyInAssembly(plan, feet.x(), feet.y(), feet.z()), Math.sqrt(dx * dx + dy * dy + dz * dz));
        }
    }

    /** The live lobby asks for restore landings every tick; plans are immutable, so the last one's answer is kept. */
    private record Cached(LobbyPlan plan, List<Point> points) {}
    private static volatile Cached lastRestore;

    private static List<Point> restoreCandidates(LobbyPlan plan) {
        var cached = lastRestore;
        if (cached != null && cached.plan() == plan) return cached.points();
        var ranked = new ArrayList<Ranked>();
        for (var zone : plan.zones(LobbyFunction.ASSEMBLY)) {
            switch (zone) {
                case Zone.Floor floor when !floor.isEmpty() -> {
                    var center = floor.center();
                    for (var c : floor.floor()) ranked.add(Ranked.of(plan, Zone.Floor.standing(c), center));
                }
                case Zone.Volume volume -> ranked.addAll(nearest(plan, volume));
                default -> {}
            }
        }
        // Ties break by position so the order never depends on set iteration.
        ranked.sort(Ranked.ORDER);
        var points = ranked.stream().limit(RESTORE_CANDIDATES).map(Ranked::point).toList();
        lastRestore = new Cached(plan, points);
        return points;
    }

    private static final Comparator<Ranked> BY_DISTANCE = Comparator.comparingDouble(Ranked::distance)
            .thenComparingDouble((Ranked r) -> r.point().y()).thenComparingDouble(r -> r.point().z()).thenComparingDouble(r -> r.point().x());

    /**
     * The {@link #RESTORE_CANDIDATES} standing points of {@code volume} nearest its centre, without enumerating a box
     * that may hold a million columns: grows a cube around the centre until it holds enough points no farther than
     * its half-width, since every point that near lies inside the cube.
     */
    private static List<Ranked> nearest(LobbyPlan plan, Zone.Volume volume) {
        var box = volume.box();
        var center = volume.center();
        int cx = (int) Math.floor(center.x()), cz = (int) Math.floor(center.z());
        long widest = Math.max(box.sizeY(), Math.max(box.sizeX(), box.sizeZ()));
        for (int r = 1; ; r++) {
            var found = new ArrayList<Ranked>();
            boolean whole = r >= widest;
            for (int y = box.min().y(); y <= Math.min(box.max().y(), box.min().y() + r); y++)
                for (int z = Math.max(box.min().z(), cz - r - 1); z <= Math.min(box.max().z(), cz + r); z++)
                    for (int x = Math.max(box.min().x(), cx - r - 1); x <= Math.min(box.max().x(), cx + r); x++) {
                        var ranked = Ranked.of(plan, new Point(x + .5, y, z + .5, 0), center);
                        if (whole || ranked.distance() <= r) found.add(ranked);
                    }
            if (found.size() >= RESTORE_CANDIDATES || whole) {
                found.sort(BY_DISTANCE);
                return found.subList(0, Math.min(RESTORE_CANDIDATES, found.size()));
            }
        }
    }

    private static boolean whollyInAssembly(LobbyPlan plan, int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
            if (!inZone(plan, LobbyFunction.ASSEMBLY, x + dx, y, z + dz)) return false;
        return true;
    }
    private static boolean inZone(LobbyPlan plan, LobbyFunction f, int x, int y, int z) {
        return plan.inZone(f, x + .5, y, z + .5, false);
    }
    private LandingRules() {}
}
