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
    /** What a dead human is owed on top of {@link #STARTER_PREFIX} when it died holding a totem and lost its belongings. */
    public static final String REFIT_PREFIX = "emerald.refit.star";
    /**
     * Monster coins per emerald, both for the witch's rebate (one emerald per this many coins spent, the odd one dropped)
     * and for her exchange. Fixed on purpose, never a rule: her prices are even so that the rebate leaves nothing over.
     */
    public static final int COINS_PER_EMERALD = 2;

    private Emeralds() {}

    /**
     * The emeralds the witch's exchange makes of {@code coins} all at once (a shift-click on her exchange): every whole
     * emerald they buy, the odd coin left over.
     */
    public static int exchangeAll(int coins) { return Math.max(0, coins) / COINS_PER_EMERALD; }

    /**
     * The coins her batch trade asks of {@code coins}: all that make whole emeralds, at most what one trade can ask
     * ({@link MonsterCoins#MAX_PRICE}), and never less than two emeralds' worth, so it is never her single trade again.
     * The trade stays listed when it asks for more than is held, so the native screen's rows never shift.
     */
    public static int exchangeBatch(int coins) {
        return Math.clamp((long) exchangeAll(coins) * COINS_PER_EMERALD, 2 * COINS_PER_EMERALD,
                MonsterCoins.MAX_PRICE / COINS_PER_EMERALD * COINS_PER_EMERALD);
    }

    /** The emeralds of a human that died with {@code stars}, granted beside the coin fund ({@link MonsterCoins#starter}). */
    public static int starter(RulesConfig rules, int stars) {
        return rules.intValue(STARTER_PREFIX + HuntPressure.tier(stars));
    }

    /**
     * The emeralds added to {@link #starter} for a human that died with {@code stars} holding a revival totem, whose
     * belongings were not kept for it (docs/plan/持图腾阵亡的绿宝石补偿.md): it may not hunt for coins before it revives,
     * so this stands in for the coin fund it is never granted, one emerald per coin.
     */
    public static int refit(RulesConfig rules, int stars) {
        return rules.intValue(REFIT_PREFIX + HuntPressure.tier(stars));
    }

    /**
     * The wandering trader's revival supplies in his shelf's fixed order (docs/plan/复生补给解锁与商人对话.md 1.2): the
     * stronghold compass first, then the rest by what unlocks them, never by price. Every one is always laid out,
     * locked or not.
     */
    public static final List<ShopOffer> REVIVAL_SHELF = Arrays.stream(ShopOffer.values()).filter(ShopOffer::revival).toList();
}
