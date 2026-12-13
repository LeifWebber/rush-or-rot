package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Camp emerald values (docs/plan/流浪商人与绿宝石.md), read from the round's immutable rules snapshot. Emeralds are the
 * humans' money in the camp: a dead human brings some along, the witch gives one back for each monster coin spent, and
 * the wandering trader takes them for revival supplies and his totem trade.
 */
public final class Emeralds {
    /** The emeralds a dead human's monster life begins with, by the stars that human died with. */
    public static final String STARTER_PREFIX = "emerald.starter.star";
    /** Emeralds a monster must hold to trade the wandering trader for a revival totem. */
    public static final String TOTEM_THRESHOLD = "emerald.totemThreshold";
    /** The witch's gift: emeralds per monster coin spent. Fixed on purpose, never a rule. */
    public static final int GIFT_PER_COIN = 1;

    private Emeralds() {}

    /** The emeralds of a human that died with {@code stars}, granted beside the coin fund ({@link MonsterCoins#starter}). */
    public static int starter(RulesConfig rules, int stars) {
        return rules.intValue(STARTER_PREFIX + HuntPressure.tier(stars));
    }

    /** Emeralds held that open the totem trade ({@link TotemTrade}). */
    public static int totemThreshold(RulesConfig rules) { return rules.intValue(TOTEM_THRESHOLD); }

    /**
     * The revival supplies {@code rules} stock, cheapest base price first; equal prices keep declaration order. Sorted
     * from the round's own prices, so an operator's retuned price moves the offer along the shelf.
     */
    public static List<ShopOffer> revivalShelf(RulesConfig rules) {
        return Arrays.stream(ShopOffer.values()).filter(ShopOffer::revival)
                .sorted(Comparator.comparingInt(offer -> MonsterCoins.price(rules, offer, 0))).toList();
    }
}
