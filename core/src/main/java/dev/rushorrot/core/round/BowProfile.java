package dev.rushorrot.core.round;

import java.util.Objects;
import java.util.Set;

/**
 * How a monster player's bow shoots during one sortie: the numbers the platform hands to the native shot
 * (docs/plan/骷髅专武.md 第 3、4、6 节). A sortie's bow upgrades are fixed when it sets out, so one profile serves the
 * whole sortie; {@link BowArms#profile} builds it.
 *
 * <p><b>Charge</b> is how far the bow has been drawn, in ticks, and may be fractional: the platform adds
 * {@link #chargeRate} to it every tick the bow stays drawn. Up to {@link #fullDrawTicks} it is the draw itself; past it,
 * only a bow with {@link #overdrawSeconds} keeps charging, and the overdraw {@code c} (seconds past the full draw) is
 * what strengthens the arrow ({@link #shot}). Every query below takes the charge and clamps it to what the bow allows.
 *
 * @param fullDrawTicks ticks the bow takes to reach full power ({@link #power})
 * @param restTicks ticks after a shot before the bow may be drawn again
 * @param velocity arrow speed of a full draw without overdraw, as passed to the native projectile shot; a weaker draw
 *                 scales it by its power
 * @param difficultySpread the part of the shot's inaccuracy that comes from the difficulty, after the steady upgrade's
 *                         cut; overdraw narrows it further
 * @param addedSpread inaccuracy the assault upgrade adds; a reserve arrow leaves it out ({@link #quiverShot})
 * @param damageMultiplier what the steady upgrade multiplies the native arrow damage by; overdraw adds to it
 * @param overdrawSeconds how many seconds past a full draw the bow may go on charging; 0 without the heavy upgrade
 * @param overdrawDamageShare how much of the overdraw's gain in damage this sortie brings, above 0 and at most 1
 *                            ({@link HuntPressure#armsDamageShare}); everything else the overdraw does is the same on
 *                            every sortie. Always 1 on a bow that cannot overdraw
 * @param skills the bow skills this sortie has
 */
public record BowProfile(int fullDrawTicks, int restTicks, double velocity, double difficultySpread, double addedSpread,
                         double damageMultiplier, double overdrawSeconds, double overdrawDamageShare, Set<BowSkill> skills) {
    /** A native skeleton's arrow speed (AbstractSkeleton.performRangedAttack). */
    public static final double BASE_VELOCITY = 1.6;
    /** No arrow flies faster, overdraw included. */
    public static final double MAX_VELOCITY = 5.0;
    /**
     * Overdraw from which an arrow knocks back like Punch I, from which it disables a shield, and from which it knocks
     * back like Punch II. The heavy upgrade's third level reaches the shield break, its fourth Punch II.
     */
    public static final double PUNCH_ONE_SECONDS = 1, SHIELD_BREAK_SECONDS = 3, PUNCH_TWO_SECONDS = 4;
    /** Charge per tick while sneaking with {@link BowSkill#BREATH}. */
    public static final double BREATH_CHARGE_RATE = 2;
    /**
     * The most server ticks between pressing use and letting go that still count as a click (docs/plan/骷髅专武.md
     * §5.1): a sneaking click looses a reserve arrow however far the bow got in that time. Every direction at the top
     * draws fully in 4 ticks against five stars, and the held breath doubles a sneaking draw, so a 2-tick click would
     * otherwise read as a full draw.
     */
    public static final int CLICK_TICKS = 3;
    /** How long a shield an overdrawn arrow breaks stays disabled, as an axe's blow disables it (Items.AXE's weapon). */
    public static final float SHIELD_DISABLE_SECONDS = 5;
    /** Charge counts in ticks; overdraw in seconds. */
    static final int TICKS_PER_SECOND = 20;
    /** Slack for fractional charge summed tick by tick, so a threshold reached on paper is reached. */
    private static final double EPSILON = 1e-9;

    /** Overdraw in seconds, and what it does at each point; between points it is interpolated linearly. */
    private static final double[] OVERDRAW_SECONDS = {0, 1, 3, 6, 9};
    private static final double[] OVERDRAW_VELOCITY = {0, 0.6, 1.4, 2.4, 3.4};
    private static final double[] OVERDRAW_SPREAD_KEPT = {1, 0.75, 0.50, 0.25, 0};
    private static final double[] OVERDRAW_DAMAGE = {1.0, 1.3, 1.7, 2.2, 3.0};

    public BowProfile {
        if (fullDrawTicks < 0) throw new IllegalArgumentException("fullDrawTicks must not be negative: " + fullDrawTicks);
        if (restTicks < 0) throw new IllegalArgumentException("restTicks must not be negative: " + restTicks);
        if (!Double.isFinite(velocity) || velocity <= 0 || velocity > MAX_VELOCITY)
            throw new IllegalArgumentException("velocity must be positive and at most " + MAX_VELOCITY + ": " + velocity);
        if (!Double.isFinite(difficultySpread) || difficultySpread < 0)
            throw new IllegalArgumentException("difficultySpread must not be negative: " + difficultySpread);
        if (!Double.isFinite(addedSpread) || addedSpread < 0) throw new IllegalArgumentException("addedSpread must not be negative: " + addedSpread);
        if (!Double.isFinite(damageMultiplier) || damageMultiplier <= 0)
            throw new IllegalArgumentException("damageMultiplier must be positive: " + damageMultiplier);
        if (!Double.isFinite(overdrawSeconds) || overdrawSeconds < 0 || overdrawSeconds > OVERDRAW_SECONDS[OVERDRAW_SECONDS.length - 1])
            throw new IllegalArgumentException("overdrawSeconds out of range: " + overdrawSeconds);
        if (!Double.isFinite(overdrawDamageShare) || overdrawDamageShare <= 0 || overdrawDamageShare > 1)
            throw new IllegalArgumentException("overdrawDamageShare must be above 0 and at most 1: " + overdrawDamageShare);
        // A bow that cannot overdraw has no overdraw damage to share: the same bow whatever the quarry's stars.
        if (overdrawSeconds == 0) overdrawDamageShare = 1;
        skills = Set.copyOf(Objects.requireNonNull(skills));
    }

    /**
     * The bow as born, without upgrades: a native skeleton's arrow speed and its difficulty-scaled spread
     * (AbstractSkeleton.rangedAttackUncertainty). {@link BowArms#NONE} builds the same profile at every star count.
     *
     * @param nativeRestTicks the native model's own rest between shots for the current difficulty
     * @param difficultyId the native difficulty's id: peaceful 0, easy 1, normal 2, hard 3
     */
    public static BowProfile base(int fullDrawTicks, int nativeRestTicks, int difficultyId) {
        return new BowProfile(fullDrawTicks, nativeRestTicks, BASE_VELOCITY, difficultySpread(difficultyId), 0, 1, 0, 1, Set.of());
    }

    /** A native skeleton's spread on {@code difficultyId} (AbstractSkeleton.rangedAttackUncertainty). */
    static double difficultySpread(int difficultyId) {
        if (difficultyId < 0 || difficultyId > 3) throw new IllegalArgumentException("Unknown difficulty id: " + difficultyId);
        return 14 - difficultyId * 4;
    }

    /** The least power a release looses an arrow at (BowItem.releaseUsing). */
    static final double MIN_POWER = 0.1;

    /**
     * The power of a release at {@code charge}, from 0 to 1: a player's bow curve (BowItem.getPowerForTime) stretched to
     * this bow's draw time. A bow with no draw time is always at full power.
     */
    public double power(double charge) {
        if (fullDrawTicks == 0) return 1;
        double progress = Math.max(0, charge) / fullDrawTicks;
        return Math.min(1, (progress * progress + progress * 2) / 3);
    }

    /** Whether a release at {@code charge} looses an arrow at all; a weaker one looses nothing and rests nothing. */
    public boolean looses(double charge) { return power(charge) >= MIN_POWER; }

    /**
     * Whether the bow is fully drawn at {@code charge}: overdraw needs it, and a sneaking release short of it looses a
     * reserve arrow instead ({@link #quiverShot}).
     */
    public boolean fullyDrawn(double charge) { return charge >= fullDrawTicks - EPSILON; }

    /**
     * Whether a sneaking release, {@code heldTicks} after use was pressed and at {@code charge}, asks for a reserve arrow
     * (docs/plan/骷髅专武.md §5.1): a click ({@link #CLICK_TICKS} or fewer ticks held) always does, judged by the ticks
     * held and not the charge; a longer draw only short of the full draw. With none to hand the release is the
     * ordinary one.
     */
    public boolean asksReserve(int heldTicks, double charge) { return heldTicks <= CLICK_TICKS || !fullyDrawn(charge); }

    /** The inaccuracy of an ordinary shot without overdraw. */
    public double spread() { return difficultySpread + addedSpread; }

    /** The inaccuracy of a reserve arrow (备箭): the assault upgrade's added spread does not apply. */
    public double quiverSpread() { return difficultySpread; }

    public boolean has(BowSkill skill) { return skills.contains(skill); }

    /** Charge per tick while the bow is drawn; only the held breath, while sneaking, draws faster. */
    public double chargeRate(boolean sneaking) { return sneaking && has(BowSkill.BREATH) ? BREATH_CHARGE_RATE : 1; }

    /** The most charge the bow holds: a full draw, plus the overdraw it allows. */
    public double maxCharge() { return fullDrawTicks + overdrawSeconds * TICKS_PER_SECOND; }

    /**
     * The charge of a draw held for {@code heldTicks}, of which sneaking with the held breath added {@code sneakBonus}
     * beyond one per tick ({@link #chargeRate} − 1 for each such tick), capped at {@link #maxCharge}. Without a bonus it
     * is the ticks held, as far as the bow goes.
     */
    public double charge(int heldTicks, double sneakBonus) { return Math.min(maxCharge(), Math.max(0, heldTicks) + sneakBonus); }

    /** Whether charging further still adds anything: false once the bow is at {@link #maxCharge}. */
    public boolean charging(double charge) { return charge < maxCharge() - EPSILON; }

    /** Seconds of overdraw at {@code charge}: 0 until the full draw, at most {@link #overdrawSeconds}. */
    public double overdraw(double charge) {
        if (!fullyDrawn(charge)) return 0;
        return Math.max(0, Math.min(overdrawSeconds, (charge - fullDrawTicks) / TICKS_PER_SECOND));
    }

    /**
     * The charge shown as milliseconds on the experience bar's level: 1000 at a full draw and another 1000 per second of
     * overdraw, so Punch I, the shield break and Punch II read as 2000, 4000 and 5000. Below a full draw it counts up to
     * 1000.
     */
    public int chargeMillis(double charge) {
        if (!fullyDrawn(charge)) return fullDrawTicks == 0 ? 0 : (int) Math.round(1000 * Math.max(0, charge) / fullDrawTicks);
        return (int) Math.round(1000 * (1 + overdraw(charge)));
    }

    /** How far the overdraw is toward {@link #overdrawSeconds}, from 0 to 1: the experience bar's fill. */
    public double overdrawProgress(double charge) {
        return overdrawSeconds == 0 ? 0 : Math.min(1, overdraw(charge) / overdrawSeconds);
    }

    /**
     * One arrow's numbers: everything the platform needs to loose it.
     *
     * @param power the release's power, from 0 to 1, as the native model's arrow is made with
     * @param velocity arrow speed, as passed to the native projectile shot
     * @param spread inaccuracy, as passed to the native projectile shot
     * @param damageMultiplier what the native arrow damage is multiplied by
     * @param baseDamageScale what the native arrow's base damage is multiplied by, so that its hit does about what a
     *                        native skeleton's arrow of the same power would, times {@code damageMultiplier} (§4.3). A
     *                        native hit is {@code ceil(speed × baseDamage)} (AbstractArrow.onHitEntity), so a faster
     *                        arrow would otherwise hit harder; this scales the speed back out to {@link #BASE_VELOCITY}.
     *                        Exactly 1 for a bow without upgrades.
     * @param overdrawn whether the arrow was overdrawn at all: it trails crit particles for show
     * @param punch the Punch level the arrow knocks back with: 0, 1 or 2
     * @param breaksShield whether a shield that blocks it is disabled, as an axe disables it
     */
    public record Shot(double power, double velocity, double spread, double damageMultiplier, double baseDamageScale,
                       boolean overdrawn, int punch, boolean breaksShield) {}

    /** The arrow a release at {@code charge} looses; meaningful only where it {@link #looses} one. */
    public Shot shot(double charge) {
        double c = overdraw(charge);
        double power = power(charge);
        // The speed of this draw at full power; a weaker draw scales speed and native damage alike, so power cancels out.
        double fullSpeed = Math.min(MAX_VELOCITY, velocity + interpolate(OVERDRAW_VELOCITY, c));
        // The overdraw's gain adds to the steady upgrade's, never multiplies it: both at the top are 1 + 0.33 + 2, not
        // 1.33 × 3. Fewer stars keep the overdraw's speed, spread and thresholds, and bring only a share of its damage.
        double damage = damageMultiplier + (interpolate(OVERDRAW_DAMAGE, c) - 1) * overdrawDamageShare;
        int punch = c >= PUNCH_TWO_SECONDS - EPSILON ? 2 : c >= PUNCH_ONE_SECONDS - EPSILON ? 1 : 0;
        return new Shot(power, fullSpeed * power, difficultySpread * interpolate(OVERDRAW_SPREAD_KEPT, c) + addedSpread,
                damage, damage * BASE_VELOCITY / fullSpeed, c > 0, punch, c >= SHIELD_BREAK_SECONDS - EPSILON);
    }

    /**
     * A reserve arrow (备箭, docs/plan/骷髅专武.md §5.1): a full draw without overdraw or the assault upgrade's added
     * spread, however short the draw that loosed it.
     */
    public Shot quiverShot() {
        return new Shot(1, velocity, quiverSpread(), damageMultiplier, damageMultiplier * BASE_VELOCITY / velocity, false, 0, false);
    }

    private static double interpolate(double[] values, double seconds) {
        if (seconds <= 0) return values[0];
        for (int i = 1; i < OVERDRAW_SECONDS.length; i++) {
            if (seconds <= OVERDRAW_SECONDS[i]) {
                double t = (seconds - OVERDRAW_SECONDS[i - 1]) / (OVERDRAW_SECONDS[i] - OVERDRAW_SECONDS[i - 1]);
                return values[i - 1] + (values[i] - values[i - 1]) * t;
            }
        }
        return values[values.length - 1];
    }
}
