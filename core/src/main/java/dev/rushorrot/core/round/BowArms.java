package dev.rushorrot.core.round;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * A skeleton's bow upgrades (docs/plan/骷髅专武.md 第 4–7 节): the level of each {@link BowArm} and the skills it has
 * earned. Every table here is indexed by level, 1 to {@link BowArm#MAX_LEVEL}, and gives the full gain over level 1,
 * as a sortie against five stars brings it; a lower tier brings {@link HuntPressure#armsShare its share} of each gain.
 * The three directions add up, never multiply ({@link #profile}).
 *
 * @param skills the skills earned; a skill needs its direction at the top level, and the quiver and the held breath
 *               never come together (only the one earned first is kept, see {@link MonsterWallet#sneakSkill})
 */
public record BowArms(int assault, int steady, int heavy, Set<BowSkill> skills) {
    /** Every direction at level 1 and no skill: the bow as born. */
    public static final BowArms NONE = new BowArms(1, 1, 1, Set.of());

    /** The shortest full draw any upgrade reaches, unless the rules' own draw is shorter still. */
    public static final int MIN_FULL_DRAW_TICKS = 4;

    // Assault: the share of the rules' full draw and of the form's native rest it cuts, and the spread it adds.
    private static final double[] ASSAULT_DRAW_CUT = {0, 0.20, 0.40, 0.55, 0.70};
    private static final double[] ASSAULT_REST_CUT = {0, 0.30, 0.55, 0.80, 1.00};
    private static final double[] ASSAULT_SPREAD = {0, 1, 2, 3, 4};
    // Steady: arrow speed added, the share of the difficulty's spread it cuts, ticks off the draw and the rest each,
    // and damage multiplier added.
    private static final double[] STEADY_VELOCITY = {0, 0.4, 0.8, 1.2, 1.6};
    private static final double[] STEADY_SPREAD_CUT = {0, 0.25, 0.50, 0.75, 1.00};
    private static final double[] STEADY_TICKS = {0, 1, 2, 3, 4};
    private static final double[] STEADY_DAMAGE = {0, 0.08, 0.17, 0.25, 0.33};
    // Heavy: how many seconds the bow may overdraw past a full draw.
    private static final double[] HEAVY_OVERDRAW = {0, 1, 3, 6, 9};

    public BowArms {
        for (int level : new int[] {assault, steady, heavy})
            if (level < 1 || level > BowArm.MAX_LEVEL) throw new IllegalArgumentException("Bow upgrade level out of range: " + level);
        skills = Set.copyOf(Objects.requireNonNull(skills));
        if (skills.contains(BowSkill.QUIVER) && skills.contains(BowSkill.BREATH))
            throw new IllegalArgumentException("A bow keeps only one of the quiver and the held breath");
        for (var skill : skills)
            if (level(skill.arm(), assault, steady, heavy) != BowArm.MAX_LEVEL)
                throw new IllegalArgumentException(skill + " needs " + skill.arm() + " at the top level");
    }

    public int level(BowArm arm) { return level(arm, assault, steady, heavy); }

    private static int level(BowArm arm, int assault, int steady, int heavy) {
        return switch (arm) { case ASSAULT -> assault; case STEADY -> steady; case HEAVY -> heavy; };
    }

    public boolean has(BowSkill skill) { return skills.contains(skill); }

    /** Whether any direction is above level 1. */
    public boolean upgraded() { return assault > 1 || steady > 1 || heavy > 1; }

    /**
     * The bow of a sortie with these upgrades.
     *
     * @param ruleDrawTicks the rules' full draw ({@code skeleton.bowChargeTicks})
     * @param nativeRestTicks the form's native rest between shots on the current difficulty
     * @param difficultyId the native difficulty's id: peaceful 0, easy 1, normal 2, hard 3
     * @param tier the sortie's tier ({@link HuntPressure}), which scales every gain
     */
    public BowProfile profile(int ruleDrawTicks, int nativeRestTicks, int difficultyId, int tier) {
        if (ruleDrawTicks < 0 || nativeRestTicks < 0) throw new IllegalArgumentException("Negative draw or rest");
        double k = HuntPressure.armsShare(tier);
        long steadyTicks = Math.round(STEADY_TICKS[steady - 1] * k);
        long draw = Math.round(ruleDrawTicks * (1 - ASSAULT_DRAW_CUT[assault - 1] * k)) - steadyTicks;
        long rest = Math.round(nativeRestTicks * (1 - ASSAULT_REST_CUT[assault - 1] * k)) - steadyTicks;
        return new BowProfile((int) Math.max(Math.min(ruleDrawTicks, MIN_FULL_DRAW_TICKS), draw), (int) Math.max(0, rest),
                BowProfile.BASE_VELOCITY + STEADY_VELOCITY[steady - 1] * k,
                BowProfile.difficultySpread(difficultyId) * (1 - STEADY_SPREAD_CUT[steady - 1] * k),
                ASSAULT_SPREAD[assault - 1] * k,
                1 + STEADY_DAMAGE[steady - 1] * k,
                HEAVY_OVERDRAW[heavy - 1] * k,
                skills.contains(BowSkill.BREATH) ? 1 + k : 1,
                skills);
    }

    // The full gain of each level, as a sortie against five stars brings it: what the witch's shelf describes.

    /** The share of the rules' full draw the assault upgrade at {@code level} cuts. */
    public static double assaultDrawCut(int level) { return ASSAULT_DRAW_CUT[index(level)]; }
    /** The share of the form's native rest the assault upgrade at {@code level} cuts. */
    public static double assaultRestCut(int level) { return ASSAULT_REST_CUT[index(level)]; }
    /** The spread the assault upgrade at {@code level} adds. */
    public static double assaultSpread(int level) { return ASSAULT_SPREAD[index(level)]; }
    /** The arrow speed the steady upgrade at {@code level} adds to a full draw. */
    public static double steadyVelocity(int level) { return STEADY_VELOCITY[index(level)]; }
    /** The share of the difficulty's spread the steady upgrade at {@code level} cuts. */
    public static double steadySpreadCut(int level) { return STEADY_SPREAD_CUT[index(level)]; }
    /** The ticks the steady upgrade at {@code level} takes off the full draw, and again off the rest. */
    public static double steadyTicks(int level) { return STEADY_TICKS[index(level)]; }
    /** The damage multiplier the steady upgrade at {@code level} adds. */
    public static double steadyDamage(int level) { return STEADY_DAMAGE[index(level)]; }
    /** The seconds past a full draw the heavy upgrade at {@code level} lets the bow overdraw. */
    public static double heavyOverdraw(int level) { return HEAVY_OVERDRAW[index(level)]; }

    private static int index(int level) {
        if (level < 1 || level > BowArm.MAX_LEVEL) throw new IllegalArgumentException("Bow upgrade level out of range: " + level);
        return level - 1;
    }

    /** The upgrades of these levels with the skills they earn, {@code sneak} being the sneaking skill earned first, if any. */
    static BowArms of(int assault, int steady, int heavy, java.util.Optional<BowSkill> sneak) {
        var skills = EnumSet.noneOf(BowSkill.class);
        if (steady == BowArm.MAX_LEVEL) skills.add(BowSkill.GATHER);
        sneak.ifPresent(skills::add);
        return new BowArms(assault, steady, heavy, skills);
    }
}
