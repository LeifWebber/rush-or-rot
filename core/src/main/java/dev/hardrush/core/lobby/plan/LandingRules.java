package dev.hardrush.core.lobby.plan;

import java.util.*;

/** Where each {@link Landing} may put a player, as pure plan geometry; standing safety is the platform's job. */
public final class LandingRules {
    /** Restore candidates: the assembly cells nearest the zone centres. */
    static final int RESTORE_CANDIDATES = 9;
    /** Only plan features this close vertically to the standing cell matter, so multi-storey lobbies work. */
    static final int LAYER_REACH = 2;

    /**
     * The exact landings for {@code purpose}. Restore landings stand in the assembly zones nearest each zone's centre:
     * on a floor zone's cells, or on any layer of a volume (feet from its bottom up). Points whose 3×3 surroundings lie
     * wholly in the assembly (where {@link #scatterAllowed} may spread arrivals) come first, nearest first; the rest
     * follow, so a scattered floor without such a spot (stepped rows, a lone ring) still lands on its own cells.
     */
    public static List<Point> candidates(LobbyPlan plan, Landing purpose) {
        return switch (purpose) {
            case CENTRAL -> plan.points(LobbyFunction.LANDING_CENTRAL);
            case MONSTER -> plan.points(LobbyFunction.LANDING_MONSTER);
            case ALTAR -> plan.points(LobbyFunction.LANDING_ALTAR).isEmpty()
                    ? plan.points(LobbyFunction.LANDING_MONSTER) : plan.points(LobbyFunction.LANDING_ALTAR);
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

    /**
     * Whether arrivals for {@code purpose} spread around the chosen landing. The central landing does not: it is
     * exactly where the builder put it, so a landing inside a house never spills through the wall; a lobby spreads
     * its arrivals by placing several central landings, which take turns. The others spread only inside what the
     * builder drew (the courtyard, the assembly) or right beside the landing (the altar steps).
     */
    public static boolean scatters(Landing purpose) {
        return purpose != Landing.CENTRAL;
    }

    /**
     * Whether a scatter around {@code chosen} may stand a {@code purpose} arrival in block {@code (x, y, z)}
     * (the feet block); never for a purpose that does not {@link #scatters scatter}. Every purpose keeps clear of
     * facilities ({@link #clearOfFacilities}); only the restore landing may enter the assembly zone (and then wholly
     * inside it), so an arrival never prepares or cancels by accident.
     */
    public static boolean scatterAllowed(LobbyPlan plan, Landing purpose, Point chosen, int x, int y, int z) {
        if (!scatters(purpose) || !clearOfFacilities(plan, x, y, z)) return false;
        if (purpose != Landing.RESTORE_READY && !clearOfAssembly(plan, x, y, z)) return false;
        return switch (purpose) {
            case CENTRAL -> false;
            case MONSTER -> inZone(plan, LobbyFunction.COURTYARD, x, y, z);
            // Two blocks either way of the landing, measured from block centres so one between blocks stays centred too.
            case ALTAR -> Math.abs(x + .5 - chosen.x()) <= 2 && Math.abs(z + .5 - chosen.z()) <= 2;
            case RESTORE_READY -> whollyInAssembly(plan, x, y, z);
        };
    }

    /**
     * Inside the bounds' interior and clear of facilities, seats, target slots, podiums, archive and credit stands and
     * the altar plinth, on a nearby layer.
     */
    static boolean clearOfFacilities(LobbyPlan plan, int x, int y, int z) {
        var bounds = plan.bounds();
        if (x <= bounds.min().x() || x >= bounds.max().x() || z <= bounds.min().z() || z >= bounds.max().z()) return false;
        for (var t : plan.triggers()) {
            if (t.block() != null && near(t.block(), x, y, z, 1)) return false;
            if (near(t.anchor().cell(), x, y, z, 1)) return false;
        }
        for (var m : plan.models()) if (near(m.point(), x, y, z, 1)) return false;
        // A seat's block and its neighbours (a bed's other half among them): nobody lands on a seat or blocks the way to it.
        for (var seat : plan.allSeats()) if (near(seat.cell(), x, y, z, 1)) return false;
        for (var standing : List.of(LobbyFunction.DISPLAY_SLOT, LobbyFunction.PODIUM, LobbyFunction.ARCHIVE_SLOT,
                LobbyFunction.AUTHOR_SLOT, LobbyFunction.COAUTHOR_SLOT))
            for (var p : plan.points(standing)) if (near(p, x, y, z, 1)) return false;
        for (var zone : plan.zones(LobbyFunction.ALTAR_PAD))
            if (zone instanceof Zone.Floor floor && floor.floor().stream().anyMatch(c -> near(c, x, y, z, 2))) return false;
        // An altar of seats (a bed of rebirth, say) keeps the same room around it as a pad.
        for (var seat : plan.seats(LobbyFunction.ALTAR_PAD)) if (near(seat.cell(), x, y, z, 2)) return false;
        return true;
    }

    private static boolean whollyInAssembly(LobbyPlan plan, int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
            if (!inZone(plan, LobbyFunction.ASSEMBLY, x + dx, y, z + dz)) return false;
        return true;
    }
    /** Outside every assembly zone, and more than two blocks (horizontally) from any of its floor cells. */
    private static boolean clearOfAssembly(LobbyPlan plan, int x, int y, int z) {
        if (inZone(plan, LobbyFunction.ASSEMBLY, x, y, z)) return false;
        for (var zone : plan.zones(LobbyFunction.ASSEMBLY)) {
            if (!(zone instanceof Zone.Floor floor)) continue;
            for (var c : floor.floor())
                if (Math.abs(c.y() - y) <= LAYER_REACH && Math.hypot(c.x() - x, c.z() - z) <= 2) return false;
        }
        return true;
    }
    private static boolean inZone(LobbyPlan plan, LobbyFunction f, int x, int y, int z) {
        return plan.inZone(f, x + .5, y, z + .5, false);
    }
    /** Horizontal Chebyshev distance within {@code reach}, on a nearby layer. */
    private static boolean near(Cell c, int x, int y, int z, int reach) {
        return Math.abs(c.y() - y) <= LAYER_REACH && Math.abs(c.x() - x) <= reach && Math.abs(c.z() - z) <= reach;
    }
    /** {@link #near(Cell, int, int, int, int)} for any block a body standing at {@code p} overlaps. */
    private static boolean near(Point p, int x, int y, int z, int reach) {
        for (var c : p.footprint()) if (near(c, x, y, z, reach)) return true;
        return false;
    }
    private LandingRules() {}
}
