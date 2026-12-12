package dev.rushorrot.core.round;

/**
 * A skill one bow direction grants at its top level (docs/plan/骷髅专武.md 第 5 节). The quiver and the held breath are
 * both set off by drawing while sneaking, so a skeleton keeps only the {@linkplain #sneak one of them} it earned first.
 */
public enum BowSkill {
    /** 备箭: a full draw released while sneaking opens a short window of instant full-power shots. */
    QUIVER,
    /** 采集: a hit on a human earns extra monster coins, under a cap of its own. */
    GATHER,
    /** 屏息: drawing while sneaking charges faster. */
    BREATH;

    /** The direction that grants it. */
    public BowArm arm() {
        return switch (this) { case QUIVER -> BowArm.ASSAULT; case GATHER -> BowArm.STEADY; case BREATH -> BowArm.HEAVY; };
    }

    /** Set off by sneaking: of these, only the one earned first is kept. */
    public boolean sneak() { return this != GATHER; }
}
