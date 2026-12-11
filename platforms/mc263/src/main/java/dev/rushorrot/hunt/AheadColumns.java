package dev.rushorrot.hunt;

import net.minecraft.world.phys.Vec3;

/**
 * Where a monster lands ahead of a quarry travelling fast, rowing at sea ({@link SeaLanding}) or riding on land
 * ({@link WalkLanding}): {@link SafeDeployment#AHEAD_COLUMNS} columns across its course, 45 degrees either side, between
 * {@link SafeDeployment#AHEAD_FROM} and {@link SafeDeployment#AHEAD_TO} seconds of its travel ahead (within
 * {@link SafeDeployment#AHEAD_NEAR} to {@link SafeDeployment#AHEAD_RADIUS} blocks), the distances staggered so
 * neighbouring columns differ. No randomness is drawn. Straight down the course scores best ({@link #bonus}).
 */
final class AheadColumns {
    private static final double[] STAGGER = {0, 2 / 3.0, 1 / 3.0, 1};

    /** One column ahead: its bearing from the quarry, in radians as {@code atan2(z, x)}, and its distance. */
    interface Column { void at(double angle, double radius); }

    private AheadColumns() {}

    /** Every column ahead of a quarry travelling at {@code course} blocks per second, middle-left first. */
    static void each(Vec3 course, Column column) {
        double speed = course.horizontalDistance();
        double near = Math.clamp(speed * SafeDeployment.AHEAD_FROM, SafeDeployment.AHEAD_NEAR, SafeDeployment.AHEAD_RADIUS);
        double far = Math.clamp(speed * SafeDeployment.AHEAD_TO, SafeDeployment.AHEAD_NEAR, SafeDeployment.AHEAD_RADIUS);
        double base = Math.atan2(course.z, course.x);
        for (int i = 0; i < SafeDeployment.AHEAD_COLUMNS; i++) {
            double angle = base + Math.toRadians((i / (double) (SafeDeployment.AHEAD_COLUMNS - 1) - .5) * 90);
            column.at(angle, near + STAGGER[i % STAGGER.length] * (far - near));
        }
    }

    /** Up to half a point for a landing at {@code point} straight down the {@code course} of a quarry at {@code quarry}. */
    static double bonus(Vec3 quarry, Vec3 point, Vec3 course) {
        var away = new Vec3(point.x - quarry.x, 0, point.z - quarry.z);
        if (away.lengthSqr() <= SafeDeployment.EPSILON) return 0;
        return .5 * away.normalize().dot(course.multiply(1, 0, 1).normalize());
    }
}
