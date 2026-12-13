package dev.rushorrot.core.round;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * How hard a human is pressed, by its bounty stars (docs/plan/悬赏分档与追猎强度.md). Monster strength itself stays
 * fixed; what scales is how many monsters may hunt the human at once, how long a fallen monster waits before
 * hunting it again, and what a sortie onto it carries. Every display, gate and kit reads these tables, so tuning
 * the balance happens here alone.
 *
 * <p>Every table is indexed by stars, 1 to {@link Bounty#MAX_STARS}. A sortie reads its quarry's stars as they are now
 * ({@link #quarryStars}): its bow and skills follow the quarry up and down, and hold at the quarry's last stars once it is
 * no longer an active human, while the kit it landed with stays as issued until the next sortie from the camp issues a
 * new one (§5.1).
 */
public final class HuntPressure {
    /** Minimum bounty stars a paid creeper may hunt. */
    public static final int CREEPER_MIN_STARS = 3;

    private static final long[] LOCK_MILLIS = {120_000, 90_000, 60_000, 45_000, 30_000};
    private static final int[] STARTER_ADULT_EGGS = {0, 1, 2, 3, 3};
    private static final int[] RESERVE_ARROWS = {3, 4, 5, 6, 7};
    /** The most reserve arrows any stock holds: the highest cap ({@link #reserveArrows}); a stock above it never existed. */
    public static final int MAX_RESERVE_ARROWS = java.util.Arrays.stream(RESERVE_ARROWS).max().orElseThrow();
    private static final long[] RESERVE_INTERVAL_MILLIS = {4_000, 4_000, 3_000, 3_000, 2_000};

    /**
     * A sortie's spawn armour, rolled like vanilla's {@code Mob.populateDefaultEquipmentSlots}: one chance to wear any,
     * one material for the whole set, pieces from the helmet down with a chance to stop after each.
     *
     * @param materialWeights weights over vanilla's {@code Mob.getEquipmentForSlot} materials (0 leather, 1 copper,
     *                        2 gold, 3 chainmail, 4 iron, 5 diamond); empty means vanilla's own roll, a random base of
     *                        0–2 upgraded three times at 10.87% each
     */
    public record ArmorRoll(float wearChance, float stopChance, Optional<List<Integer>> materialWeights) {
        public static final int MATERIALS = 6;

        public ArmorRoll {
            materialWeights = materialWeights.map(List::copyOf);
            if (wearChance < 0 || wearChance > 1 || stopChance < 0 || stopChance > 1) throw new IllegalArgumentException("Invalid armour chances");
            materialWeights.ifPresent(weights -> {
                if (weights.size() != MATERIALS || weights.stream().anyMatch(weight -> weight < 0) || weights.stream().mapToInt(Integer::intValue).sum() <= 0)
                    throw new IllegalArgumentException("Invalid armour material weights");
            });
        }
    }

    /** Vanilla on hard with local difficulty at its peak: what every sortie wore before stars mattered. */
    private static final ArmorRoll VANILLA = new ArmorRoll(0.15F, 0.1F, Optional.empty());
    private static final ArmorRoll[] ARMOR = {
            VANILLA,
            VANILLA,
            new ArmorRoll(0.4F, 0.1F, Optional.of(List.of(0, 20, 20, 40, 20, 0))),
            new ArmorRoll(0.75F, 0.05F, Optional.of(List.of(0, 0, 0, 40, 50, 10))),
            // A whole set, nine times in ten iron or diamond: at least a full iron set's armour.
            new ArmorRoll(1F, 0F, Optional.of(List.of(0, 0, 0, 10, 75, 15)))};

    private HuntPressure() {}

    /** Bounty stars clamped to the tables' rows. */
    public static int tier(int stars) { return Math.max(1, Math.min(Bounty.MAX_STARS, stars)); }

    /** How many monsters may hunt the human at once, those still searching for a landing included. */
    public static int concurrentHunters(int stars) { return tier(stars); }

    /** How long a monster that fell on a sortie may not be sent onto this human again. */
    public static long lockMillis(int stars) { return LOCK_MILLIS[tier(stars) - 1]; }

    public static long lockNanos(int stars) { return lockMillis(stars) * 1_000_000L; }

    /** Adult zombie eggs a zombie sortie brings of its own; bought eggs come on top. */
    public static int starterAdultEggs(int stars) { return STARTER_ADULT_EGGS[tier(stars) - 1]; }

    /** How many reserve arrows (备箭) a skeleton stocks up to (docs/plan/骷髅专武.md §5.1). */
    public static int reserveArrows(int stars) { return RESERVE_ARROWS[tier(stars) - 1]; }

    /** How long a skeleton takes to stock one more reserve arrow (docs/plan/骷髅专武.md §5.1). */
    public static long reserveIntervalMillis(int stars) { return RESERVE_INTERVAL_MILLIS[tier(stars) - 1]; }

    public static ArmorRoll armor(int stars) { return ARMOR[tier(stars) - 1]; }

    private static final double[] ARMS_PACE_SHARE = {0.40, 0.55, 0.70, 0.85, 1.00};
    private static final double[] ARMS_DAMAGE_SHARE = {0.50, 0.60, 0.70, 0.80, 1.00};

    /**
     * How much of each bow upgrade's gain in pace over level 1 a sortie onto a quarry of {@code stars} brings: the
     * shorter draw and the shorter rest after a shot (docs/plan/骷髅专武.md 第 7 节). The skeleton's bow upgrades only
     * come into their own against five stars, but fewer stars never change where an arrow lands: arrow speed, spread,
     * the longest charge and the held breath are the same whatever the quarry's stars.
     */
    public static double armsPaceShare(int stars) { return ARMS_PACE_SHARE[tier(stars) - 1]; }

    /**
     * How much of each bow upgrade's gain in damage over level 1 a sortie onto a quarry of {@code stars} brings; see
     * {@link #armsPaceShare}.
     */
    public static double armsDamageShare(int stars) { return ARMS_DAMAGE_SHARE[tier(stars) - 1]; }

    /**
     * The stars {@code monster}'s sortie is pressed by, the one place every reader of a sortie's stars asks. While its
     * quarry is the active human it was sent onto, the quarry's current stars, read like every other reader of stars
     * ({@link Bounty#stars(dev.rushorrot.core.config.RulesConfig, Participant)}, so an administrator's lock counts):
     * they move with the quarry up and down. Once the quarry stopped being an active human (it fell, withdrew, was
     * disqualified), the stars it had at that moment ({@link Sortie#quarryFell}), until the sortie ends, even when the
     * quarry comes back to a new life meanwhile. One star for a monster not out on a quarry. A round already settled is
     * frozen, so a sortie gathered into the winner's celebration reads its quarry's stars at the settlement, or at its
     * fall before that.
     */
    public static int quarryStars(RoundSnapshot round, UUID monster) {
        var hunter = round.participants().get(Objects.requireNonNull(monster));
        if (hunter == null || hunter.role() != ParticipantRole.MONSTER_DEPLOYED) return 1;
        var fell = hunter.sortie().quarryFell();
        if (fell.isPresent()) return fell.get();
        return hunter.quarry().map(round.participants()::get)
                .map(quarry -> tier(Bounty.stars(round.rules(), quarry))).orElse(1);
    }
}
