package dev.rushorrot.core.round;

/**
 * How a monster player's bow shoots during one sortie: the numbers the platform hands to the native shot.
 *
 * @param fullDrawTicks ticks the bow must be held drawn before a release looses an arrow
 * @param restTicks ticks after a shot before the bow may be drawn again
 * @param velocity arrow speed of a full draw, as passed to the native projectile shot
 * @param spread the shot's inaccuracy, as passed to the native projectile shot
 */
public record BowProfile(int fullDrawTicks, int restTicks, double velocity, double spread) {
    /** A native skeleton's arrow speed (AbstractSkeleton.performRangedAttack). */
    static final double BASE_VELOCITY = 1.6;

    public BowProfile {
        if (fullDrawTicks < 0) throw new IllegalArgumentException("fullDrawTicks must not be negative: " + fullDrawTicks);
        if (restTicks < 0) throw new IllegalArgumentException("restTicks must not be negative: " + restTicks);
        if (!Double.isFinite(velocity) || velocity <= 0) throw new IllegalArgumentException("velocity must be positive: " + velocity);
        if (!Double.isFinite(spread) || spread < 0) throw new IllegalArgumentException("spread must not be negative: " + spread);
    }

    /**
     * The bow as born, without upgrades: a native skeleton's arrow speed and its difficulty-scaled spread
     * (AbstractSkeleton.rangedAttackUncertainty).
     *
     * @param nativeRestTicks the native model's own rest between shots for the current difficulty
     * @param difficultyId the native difficulty's id: peaceful 0, easy 1, normal 2, hard 3
     */
    public static BowProfile base(int fullDrawTicks, int nativeRestTicks, int difficultyId) {
        if (difficultyId < 0 || difficultyId > 3) throw new IllegalArgumentException("Unknown difficulty id: " + difficultyId);
        return new BowProfile(fullDrawTicks, nativeRestTicks, BASE_VELOCITY, 14 - difficultyId * 4);
    }

    /** Whether a bow held drawn for {@code heldTicks} looses an arrow on release. */
    public boolean fullyDrawn(int heldTicks) { return heldTicks >= fullDrawTicks; }
}
