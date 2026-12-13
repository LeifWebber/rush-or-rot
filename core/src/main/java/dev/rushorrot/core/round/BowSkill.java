package dev.rushorrot.core.round;

/**
 * A skill one bow direction grants at its top level (docs/plan/骷髅专武.md 第 5 节). Each comes with its direction alone,
 * so a bow with every direction at the top has all three: the held breath charges the draw while sneaking, and a
 * sneaking release short of a full draw looses a reserve arrow, while one at a full draw is the ordinary arrow.
 */
public enum BowSkill {
    /**
     * 备箭: arrows stocked over time ({@link ArrowReserve}); a sneaking release short of a full draw looses one at full
     * power.
     */
    QUIVER,
    /** 采集: a hit on a human earns extra monster coins, under a cap of its own. */
    GATHER,
    /** 屏息: drawing while sneaking charges faster. */
    BREATH;

    /** The direction that grants it. */
    public BowArm arm() {
        return switch (this) { case QUIVER -> BowArm.ASSAULT; case GATHER -> BowArm.STEADY; case BREATH -> BowArm.HEAVY; };
    }
}
