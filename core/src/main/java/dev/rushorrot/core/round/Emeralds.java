package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.Arrays;
import java.util.List;

/**
 * Camp emerald values (docs/plan/流浪商人与绿宝石.md, docs/plan/复生补给解锁与商人对话.md 4), read from the round's
 * immutable rules snapshot. Emeralds are the humans' money in the camp: a dead human's are claimed from the wandering
 * trader, the witch hands a rebate on the coins spent at her and exchanges coins for them, and the wandering trader takes
 * them for revival supplies.
 */
public final class Emeralds {
    /** The emeralds a dead human's monster life begins with, by the stars that human died with. */
    public static final String STARTER_PREFIX = "emerald.starter.star";
    /**
     * Monster coins per emerald, both for the witch's rebate (one emerald per this many coins spent, the odd one dropped)
     * and for her exchange. Fixed on purpose, never a rule: her prices are even so that the rebate leaves nothing over.
     */
    public static final int COINS_PER_EMERALD = 2;

    private Emeralds() {}

    /** The emeralds of a human that died with {@code stars}, granted beside the coin fund ({@link MonsterCoins#starter}). */
    public static int starter(RulesConfig rules, int stars) {
        return rules.intValue(STARTER_PREFIX + HuntPressure.tier(stars));
    }

    /**
     * The wandering trader's revival supplies in his shelf's fixed order (docs/plan/复生补给解锁与商人对话.md 1.2): the
     * stronghold compass first, then the rest by what unlocks them, never by price. Every one is always laid out,
     * locked or not.
     */
    public static final List<ShopOffer> REVIVAL_SHELF = Arrays.stream(ShopOffer.values()).filter(ShopOffer::revival).toList();
}
