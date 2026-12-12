package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;

/**
 * A deployed monster's worth, kept in thousandths of a level and shown on its own experience bar. Worth starts at the
 * base level and grows with the coins the sortie carries (its investment) and its bounty-weighted damage credit. What a
 * slain body leaves for that worth is {@link MonsterSpoils}' business.
 */
public final class MonsterWorth {
    public static final String BASE_LEVEL = "worth.baseLevel";
    public static final String LEVELS_PER_DAMAGE = "worth.levelsPerDamage";
    public static final String MAX_LEVEL = "worth.maxLevel";
    public static final String XP_PER_LEVEL = "worth.xpPerLevel";
    public static final String BOOK_MIN_LEVEL = "worth.bookMinLevel";
    /** Coins of sortie investment per level of worth. */
    public static final String COINS_PER_LEVEL = "worth.coinsPerLevel";
    /** Thousandths of a round-long upgrade's price that each fresh sortie counts as investment. */
    public static final String PERMANENT_PERMILLE = "worth.permanentPermille";
    /** Levels of worth per iron ingot a slain body drops. */
    public static final String LEVELS_PER_IRON = "worth.levelsPerIron";

    private MonsterWorth() {}

    /**
     * Base level, plus levels for each bounty-weighted damage point of this sortie, plus a level per
     * {@link #COINS_PER_LEVEL} coins it carries, in milli-levels, capped.
     */
    public static int milliLevels(RulesConfig rules, MonsterWallet wallet) {
        long weightedMilli = 0;
        for (var credit : wallet.sortieDamage().values()) weightedMilli = Math.addExact(weightedMilli, credit.weightedMilli());
        long milli = Math.addExact(rules.intValue(BASE_LEVEL) * 1000L, Math.multiplyExact(weightedMilli, rules.intValue(LEVELS_PER_DAMAGE)));
        // Investment is in milli-coins, so dividing by coins per level leaves milli-levels.
        milli = Math.addExact(milli, wallet.sortieInvestment() / rules.intValue(COINS_PER_LEVEL));
        return (int) Math.min(milli, rules.intValue(MAX_LEVEL) * 1000L);
    }

    /** The whole level shown on the experience bar. */
    public static int level(int milliLevels) { return milliLevels / 1000; }

    /** The bar fill toward the next level. */
    public static float progress(int milliLevels) { return milliLevels % 1000 / 1000f; }
}
