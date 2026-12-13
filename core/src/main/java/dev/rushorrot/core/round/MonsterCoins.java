package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;

/** Monster coin economy values, read from the round's immutable rules snapshot. */
public final class MonsterCoins {
    /** The starting fund a dead human's monster life begins with, by the stars that human died with. */
    public static final String STARTER_PREFIX = "coin.starter.star";
    public static final String CREEPER_UNLOCK = "coin.creeperUnlock";
    /** Paid at the creeper booth to charge an unlocked ticket ({@link CreeperTicket#CHARGED}). */
    public static final String CREEPER_CHARGE = "coin.creeperCharge";
    public static final String KILLED_BY_HUMAN_PREFIX = "coin.killedByHuman.star";
    public static final String HEAD_BOUNTY_PREFIX = "coin.headBounty.star";
    public static final String DAMAGE_CAP = "coin.damageCapPerHuman";
    /**
     * Hits on one human per sortie that the skeleton's gathering skill ({@link BowSkill#GATHER}) counts, kept apart from
     * {@link #DAMAGE_CAP}.
     */
    public static final String GATHER_CAP = "coin.gatherCapPerHuman";
    public static final String ARROWS_PER_BUNDLE = "coin.arrowsPerBundle";
    public static final String SWIFTNESS_SECONDS = "coin.potion.swiftnessSeconds";
    public static final String FIRE_RESISTANCE_SECONDS = "coin.potion.fireResistanceSeconds";
    public static final String ABSORPTION_SECONDS = "coin.potion.absorptionSeconds";
    public static final String RESISTANCE_SECONDS = "coin.potion.resistanceSeconds";
    public static final String POISON_SECONDS = "coin.potion.poisonSeconds";
    /** One trade payment slot holds one native stack (64) of coins; a price above it spills into the second payment slot. */
    public static final int STACK_PRICE = 64;
    /** The highest price a trade can ask: one native stack in each of its two payment slots. */
    public static final int MAX_PRICE = 2 * STACK_PRICE;
    /** What one bag of coins in the camp backpack stands for. */
    public static final int COINS_PER_BAG = 10;

    private MonsterCoins() {}

    /**
     * How many of {@code coins} the camp backpack shows bagged: none up to {@link #MAX_PRICE}, then every full bag above
     * it. The loose rest, {@code MAX_PRICE} to {@code MAX_PRICE + COINS_PER_BAG - 1} of them, always pays any one trade.
     */
    public static int bags(int coins) {
        return coins <= MAX_PRICE ? 0 : (coins - MAX_PRICE) / COINS_PER_BAG;
    }

    /** The starting fund of a human that died with {@code stars} (docs/plan/阵亡启动资金.md). */
    public static int starter(RulesConfig rules, int stars) {
        return rules.intValue(STARTER_PREFIX + HuntPressure.tier(stars));
    }

    public static int creeperUnlockPrice(RulesConfig rules) { return rules.intValue(CREEPER_UNLOCK); }

    public static int creeperChargePrice(RulesConfig rules) { return rules.intValue(CREEPER_CHARGE); }

    /** Coins for a monster a human of {@code killerStars} killed (1 when no human is credited). */
    public static int killedByHuman(RulesConfig rules, int killerStars) {
        return rules.intValue(KILLED_BY_HUMAN_PREFIX + HuntPressure.tier(killerStars));
    }

    /** Coins for killing, or forcing the totem of, a human of {@code stars}. */
    public static int headBounty(RulesConfig rules, int stars) {
        return rules.intValue(HEAD_BOUNTY_PREFIX + HuntPressure.tier(stars));
    }

    /** Base number of creatures a zombie's soulcatcher holds. */
    public static final String SOULCATCHER_CAPACITY = "soulcatcher.capacity";

    /**
     * How many creatures a zombie's soulcatcher holds once the witch has enlarged it {@code enlarged} times. Never above
     * a native stack's 99, the count the witch's shelf shows it as.
     */
    public static int soulcatcherCapacity(RulesConfig rules, int enlarged) {
        return Math.max(1, Math.min(99, rules.intValue(SOULCATCHER_CAPACITY) + enlarged));
    }

    /**
     * The revival supplies {@code rules} stock, cheapest base price first; equal prices keep declaration order. Sorted
     * from the round's own prices, so an operator's retuned price moves the offer along the shelf.
     */
    public static java.util.List<ShopOffer> revivalShelf(RulesConfig rules) {
        return java.util.Arrays.stream(ShopOffer.values()).filter(ShopOffer::revival)
                .sorted(java.util.Comparator.comparingInt(offer -> price(rules, offer, 0))).toList();
    }

    public static int limit(RulesConfig rules, ShopOffer offer) { return rules.intValue(offer.limitKey()); }

    /**
     * Each further purchase within one sortie window doubles the price, except for {@linkplain ShopOffer#flatPrice
     * flat-priced} offers; an offer with a {@linkplain ShopOffer#capKey cap} stops climbing there. {@code bought} counts
     * the purchases of the offer's whole {@linkplain ShopOffer#ladder ladder} ({@link MonsterWallet#ladderBought}).
     */
    public static int price(RulesConfig rules, ShopOffer offer, int bought) {
        if (bought < 0) throw new IllegalArgumentException("Negative purchase count");
        int base = rules.intValue(offer.priceKey());
        if (offer.flatPrice()) return base;
        long doubled = Math.min((long) base << Math.min(bought, 30), Integer.MAX_VALUE);
        return (int) (offer.capped() ? Math.min(doubled, rules.intValue(offer.capKey())) : doubled);
    }

    /**
     * What the latest {@code count} of {@code bought} purchases on {@code offer}'s ladder cost: refunds unwind the most
     * expensive (latest) purchases first.
     */
    public static int refund(RulesConfig rules, ShopOffer offer, int bought, int count) {
        if (count < 0 || count > bought) throw new IllegalArgumentException("Invalid refund count");
        int total = 0;
        for (int i = bought - count; i < bought; i++) total = Math.addExact(total, price(rules, offer, i));
        return total;
    }
}
