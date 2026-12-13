package dev.rushorrot.core.lobby;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Where a stand-in may stand in the horizontal plane (docs/plan/营地替身.md 2): clear of every booth figure so that
 * clicking the figure still works, and apart from the other stand-ins. The platform handles height.
 */
public final class StandInSpacing {
    private StandInSpacing() {}

    /** The least horizontal distance to any booth figure. */
    public static final double BOOTH_CLEARANCE = 1.0;
    /** The least horizontal distance to any other stand-in. */
    public static final double STAND_IN_GAP = 0.6;

    private static final double EPSILON = 1e-9;
    private static final int RINGS = 4;
    private static final int DIRECTIONS = 8;

    /** A horizontal position. */
    public record Flat(double x, double z) {
        double distanceTo(Flat o) { return Math.hypot(x - o.x, z - o.z); }
    }

    /**
     * Where the stand-in goes: {@code wanted} moved out of any booth figure's clearance, then, if that is crowded by
     * other stand-ins, the nearest free spot on rings of 0.6 to 2.4 blocks around it. When nothing is free, the point
     * moved out of the clearance.
     *
     * @param booths all booth figures in the camp
     * @param others the stand-ins already placed
     */
    public static Flat place(Flat wanted, List<Flat> booths, List<Flat> others) {
        Objects.requireNonNull(wanted);
        Flat pushed = pushedOut(wanted, booths);
        if (fits(pushed, booths, others)) return pushed;

        double start = nearest(pushed, booths).map(b -> Math.atan2(pushed.z() - b.z(), pushed.x() - b.x())).orElse(0.0);
        for (int ring = 1; ring <= RINGS; ring++) {
            double radius = STAND_IN_GAP * ring;
            for (int i = 0; i < DIRECTIONS; i++) {
                double angle = start + i * Math.PI / 4; // x east, z south: growing angle turns clockwise from above
                Flat candidate = new Flat(pushed.x() + radius * Math.cos(angle), pushed.z() + radius * Math.sin(angle));
                if (fits(candidate, booths, others)) return candidate;
            }
        }
        return pushed;
    }

    private static Flat pushedOut(Flat wanted, List<Flat> booths) {
        Optional<Flat> near = nearest(wanted, booths).filter(b -> b.distanceTo(wanted) < BOOTH_CLEARANCE);
        if (near.isEmpty()) return wanted;
        Flat booth = near.get();
        double dx = wanted.x() - booth.x(), dz = wanted.z() - booth.z();
        double length = Math.hypot(dx, dz);
        if (length == 0) return new Flat(booth.x() + BOOTH_CLEARANCE, booth.z());
        return new Flat(booth.x() + dx / length * BOOTH_CLEARANCE, booth.z() + dz / length * BOOTH_CLEARANCE);
    }

    private static Optional<Flat> nearest(Flat point, List<Flat> booths) {
        return booths.stream().min(Comparator.comparingDouble(b -> b.distanceTo(point)));
    }

    private static boolean fits(Flat point, List<Flat> booths, List<Flat> others) {
        for (Flat b : booths) if (b.distanceTo(point) < BOOTH_CLEARANCE - EPSILON) return false;
        for (Flat o : others) if (o.distanceTo(point) < STAND_IN_GAP - EPSILON) return false;
        return true;
    }
}
