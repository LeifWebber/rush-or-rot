package dev.rushorrot.core.round;

import java.util.Optional;

/**
 * One direction of the skeleton's bow upgrades (docs/plan/骷髅专武.md 第 4 节). Each starts at level 1; every purchase of
 * its {@link #offer} adds a level, up to {@link #MAX_LEVEL}, where it grants its {@link #skill}.
 */
public enum BowArm {
    /** Short draw, fast shots, wider spread. */
    ASSAULT(ShopOffer.ARMS_ASSAULT),
    /** Faster, steadier, harder arrows. */
    STEADY(ShopOffer.ARMS_STEADY),
    /** Draws on past a full draw (overdraw). */
    HEAVY(ShopOffer.ARMS_HEAVY);

    public static final int MAX_LEVEL = 5;

    private final ShopOffer offer;

    BowArm(ShopOffer offer) { this.offer = offer; }

    /** The witch's offer that raises this direction by one level. */
    public ShopOffer offer() { return offer; }

    /** The skill this direction grants at {@link #MAX_LEVEL}. */
    public BowSkill skill() {
        return switch (this) { case ASSAULT -> BowSkill.QUIVER; case STEADY -> BowSkill.GATHER; case HEAVY -> BowSkill.BREATH; };
    }

    /** The level after {@code bought} purchases of its offer. */
    public static int level(int bought) {
        if (bought < 0) throw new IllegalArgumentException("Negative purchase count");
        return Math.min(MAX_LEVEL, 1 + bought);
    }

    /** The direction {@code offer} upgrades, if it is one of the bow upgrades. */
    public static Optional<BowArm> of(ShopOffer offer) {
        for (var arm : values()) if (arm.offer == offer) return Optional.of(arm);
        return Optional.empty();
    }
}
