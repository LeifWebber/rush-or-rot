package dev.rushorrot.core.round;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The monster a player picks in the courtyard, and every rule that tells one role from another (issue #188): the rest
 * of the code asks these traits rather than naming a role, so a new role is one more constant here plus its base form
 * on the platform ({@code MonsterForm}). Native entity types and names remain the platform adapter's responsibility.
 * <p>
 * Persisted by name and by ordinal bit ({@link RoundSnapshotCodec}): never rename or reorder a constant; append new ones.
 */
public enum MonsterRole {
    //       handed undead heralded paidSortie minQuarryStars
    ZOMBIE(  true,  true,  true,    false,     0),
    SKELETON(true,  true,  true,    false,     0),
    /** No hands, alive, silent, and every sortie paid for; it only hunts well-known humans. */
    CREEPER( false, false, false,   true,      3);

    /** The role a fresh monster is, before it picks one, and whenever none can be read. */
    public static final MonsterRole DEFAULT = ZOMBIE;
    /** Scope of whatever every role may have ({@link #where}). */
    public static final Predicate<MonsterRole> ANY = role -> true;

    private final boolean handed;
    private final boolean undead;
    private final boolean heralded;
    private final boolean paidSortie;
    private final int minQuarryStars;

    MonsterRole(boolean handed, boolean undead, boolean heralded, boolean paidSortie, int minQuarryStars) {
        this.handed = handed; this.undead = undead; this.heralded = heralded;
        this.paidSortie = paidSortie; this.minQuarryStars = minQuarryStars;
    }

    /**
     * Has hands: holds and wears what it is given, so it digs, opens camp vaults with keys, wears vault gear and drinks
     * what only helps a striking hand (strength) or a seeing one (blindness).
     */
    public boolean handed() { return handed; }
    /**
     * Native undead: harming heals it and healing hurts it, poison and regeneration pass it by, and it never drowns.
     * Potions given to it are chosen by this ({@link PotionBrew}, {@link ShopOffer}).
     */
    public boolean undead() { return undead; }
    /** Its landing from the camp sounds an omen to its quarry ({@link dev.rushorrot.core.hunt.HuntOmens}). */
    public boolean heralded() { return heralded; }
    /**
     * Each sortie must be unlocked with coins first (docs/plan/苦力怕付费解锁.md); the ticket goes with a sortie that
     * truly ends. The wallet reads it through {@link MonsterWallet#sortieUnlocked}.
     */
    public boolean paidSortie() { return paidSortie; }
    /**
     * Fewest bounty stars a human it hunts must have; 0 hunts anyone. A role that needs unlocking may only be unlocked
     * while some online human has as many.
     */
    public int minQuarryStars() { return minQuarryStars; }
    /** Whether it may hunt a human of {@code stars}. */
    public boolean hunts(int stars) { return stars >= minQuarryStars; }

    /** The roles {@code scope} admits, in declaration order. */
    public static Set<MonsterRole> where(Predicate<? super MonsterRole> scope) {
        var roles = EnumSet.noneOf(MonsterRole.class);
        for (var role : values()) if (scope.test(role)) roles.add(role);
        return Collections.unmodifiableSet(roles);
    }
}
