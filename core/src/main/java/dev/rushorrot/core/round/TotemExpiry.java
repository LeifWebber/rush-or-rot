package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.Map;
import java.util.Objects;

/**
 * When a registered loose totem nobody takes returns to the witch (issue #110): in a coin round, every source alike.
 * All times are challenge time, which stands still during a rescue, a pause or while no human is online; that is
 * accepted. With {@code age} the challenge time since the drop:
 * <ul>
 *   <li>below {@link #EXPIRE_KEY the limit} the totem stays;</li>
 *   <li>at {@link #EXTEND_MAX_KEY the extension's cap} past the limit it returns whoever is near;</li>
 *   <li>in between it is expired: while the platform reports someone {@linkplain #RADIUS_KEY near} it, it stays and
 *       remembers when; once nobody is, it returns at once if nobody ever was since it expired, otherwise after
 *       {@link #QUIET_NANOS} without anyone.</li>
 * </ul>
 * Rounds whose rules predate these keys read the defaults. Without coins a registered totem never expires.
 */
public final class TotemExpiry {
    /** Challenge milliseconds a loose totem lies before it may return to the witch. */
    public static final String EXPIRE_KEY = "totem.expireMillis";
    /** Blocks around a loose totem within which the platform counts a player as near it; core never reads it. */
    public static final String RADIUS_KEY = "totem.attendDistance";
    /** Challenge milliseconds past the limit after which the totem returns even with someone near. */
    public static final String EXTEND_MAX_KEY = "totem.extendMaxMillis";

    public static final long DEFAULT_EXPIRE_MILLIS = 900_000;
    public static final int DEFAULT_RADIUS = 128;
    public static final long DEFAULT_EXTEND_MAX_MILLIS = 300_000;
    /** How long an expired totem someone was near must lie unattended before it returns. A rule, not a setting. */
    public static final long QUIET_NANOS = 30_000_000_000L;

    /** The rules' defaults, in the shape {@link RulesConfig}'s default tables take. */
    public static final Map<String, Double> DEFAULTS = Map.of(
            EXPIRE_KEY, (double) DEFAULT_EXPIRE_MILLIS,
            RADIUS_KEY, (double) DEFAULT_RADIUS,
            EXTEND_MAX_KEY, (double) DEFAULT_EXTEND_MAX_MILLIS);

    private TotemExpiry() {}

    /** Whether loose totems of this round ever return to the witch: only where the witch trades for coins. */
    public static boolean enabled(RulesConfig rules) { return MonsterCoins.enabled(rules); }

    public static long expireNanos(RulesConfig rules) {
        return millisToNanos(rules.combatValues().getOrDefault(EXPIRE_KEY, (double) DEFAULT_EXPIRE_MILLIS));
    }

    public static long extendMaxNanos(RulesConfig rules) {
        return millisToNanos(rules.combatValues().getOrDefault(EXTEND_MAX_KEY, (double) DEFAULT_EXTEND_MAX_MILLIS));
    }

    /** The platform's radius, in blocks, for reporting a player near a loose totem. */
    public static int attendRadius(RulesConfig rules) {
        return (int) Math.min(Integer.MAX_VALUE, Math.round(rules.combatValues().getOrDefault(RADIUS_KEY, (double) DEFAULT_RADIUS)));
    }

    /** What one tick does to a registered totem. */
    public enum Verdict {
        /** Nothing changes. */
        KEEP,
        /** Expired, and someone is near: it stays, remembering this challenge time. */
        ATTENDED,
        /** Expired and left alone, or past the extension's cap: it returns to the witch. */
        RETURN
    }

    /**
     * The verdict for {@code totem} at challenge time {@code now}, given whether the platform reported someone near it
     * on this tick. Pure; whether the round expires totems at all is the caller's ({@link #enabled}).
     */
    public static Verdict judge(RulesConfig rules, LooseTotem totem, long now, boolean attended) {
        Objects.requireNonNull(rules); Objects.requireNonNull(totem);
        long age = now - totem.droppedAtChallengeNanos();
        long expire = expireNanos(rules);
        if (age < expire) return Verdict.KEEP;
        if (age >= saturatedAdd(expire, extendMaxNanos(rules))) return Verdict.RETURN;
        if (attended) return Verdict.ATTENDED;
        var last = totem.attendedAtChallengeNanos();
        return last.isEmpty() || now - last.getAsLong() >= QUIET_NANOS ? Verdict.RETURN : Verdict.KEEP;
    }

    private static long millisToNanos(double millis) {
        long whole = Math.round(millis);
        return whole > Long.MAX_VALUE / 1_000_000 ? Long.MAX_VALUE : whole * 1_000_000;
    }

    private static long saturatedAdd(long a, long b) {
        long sum = a + b;
        return ((a ^ sum) & (b ^ sum)) < 0 ? Long.MAX_VALUE : sum;
    }
}
