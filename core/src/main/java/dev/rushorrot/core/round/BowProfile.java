package dev.rushorrot.core.round;

/**
 * How a monster player's bow shoots during one sortie: the numbers the platform hands to the native shot.
 *
 * @param fullDrawTicks ticks the bow takes to reach full power ({@link #power})
 * @param restTicks ticks after a shot before the bow may be drawn again
 * @param velocity arrow speed of a full draw, as passed to the native projectile shot; a weaker draw scales it by its power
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

    /** The least power a release looses an arrow at (BowItem.releaseUsing). */
    static final double MIN_POWER = 0.1;

    /**
     * The power of a release after {@code heldTicks} drawn, from 0 to 1: a player's bow curve (BowItem.getPowerForTime)
     * stretched to this bow's draw time. A bow with no draw time is always at full power.
     */
    public double power(int heldTicks) {
        if (fullDrawTicks == 0) return 1;
        double progress = Math.max(0, heldTicks) / (double) fullDrawTicks;
        return Math.min(1, (progress * progress + progress * 2) / 3);
    }

    /** Whether a release after {@code heldTicks} looses an arrow at all; a weaker one looses nothing and rests nothing. */
    public boolean looses(int heldTicks) { return power(heldTicks) >= MIN_POWER; }

    /** Whether the bow is fully drawn after {@code heldTicks}: the volley needs it. */
    public boolean fullyDrawn(int heldTicks) { return heldTicks >= fullDrawTicks; }
}
