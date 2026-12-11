package dev.rushorrot.core.round;

import dev.rushorrot.core.config.GameMode;
import dev.rushorrot.core.config.RulesConfig;

/** Monster coin economy values, read from the round's immutable rules snapshot. */
public final class MonsterCoins {
    /** Rounds saved before the starting fund followed the dead human's stars paid this flat amount. */
    public static final String STARTER = "coin.starter";
    /** The starting fund a dead human's monster life begins with, by the stars that human died with. */
    public static final String STARTER_PREFIX = "coin.starter.star";
    public static final String CREEPER_UNLOCK = "coin.creeperUnlock";
    /** Paid at the creeper booth to charge an unlocked ticket ({@link CreeperTicket#CHARGED}). */
    public static final String CREEPER_CHARGE = "coin.creeperCharge";
    /** Rounds saved before stars decided it paid this flat amount for every monster a human killed. */
    public static final String KILLED_BY_HUMAN = "coin.killedByHuman";
    public static final String KILLED_BY_HUMAN_PREFIX = "coin.killedByHuman.star";
    public static final String HEAD_BOUNTY_PREFIX = "coin.headBounty.star";
    public static final String DAMAGE_CAP = "coin.damageCapPerHuman";
    /**
     * Hits on one human per sortie that the skeleton's gathering skill ({@link BowSkill#GATHER}) counts, kept apart from
     * {@link #DAMAGE_CAP}; rounds without it gather nothing.
     */
    public static final String GATHER_CAP = "coin.gatherCapPerHuman";
    public static final String ARROWS_PER_BUNDLE = "coin.arrowsPerBundle";
    public static final String SWIFTNESS_SECONDS = "coin.potion.swiftnessSeconds";
    public static final String FIRE_RESISTANCE_SECONDS = "coin.potion.fireResistanceSeconds";
    public static final String ABSORPTION_SECONDS = "coin.potion.absorptionSeconds";
    public static final String RESISTANCE_SECONDS = "coin.potion.resistanceSeconds";
    public static final String POISON_SECONDS = "coin.potion.poisonSeconds";
    /** One trade slot holds one native emerald stack; a price above it spills into the second payment slot. */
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

    /** Rounds saved before the economy existed keep playing without it. */
    public static boolean enabled(RulesConfig rules) {
        return rules.mode() == GameMode.HARDCORE
                && (rules.combatValues().containsKey(STARTER) || rules.combatValues().containsKey(STARTER_PREFIX + 1));
    }

    /**
     * The starting fund of a human that died with {@code stars} (docs/plan/阵亡启动资金.md); rounds saved before it
     * followed the stars pay their flat amount whatever the stars.
     */
    public static int starter(RulesConfig rules, int stars) {
        Double value = rules.combatValues().get(STARTER_PREFIX + HuntPressure.tier(stars));
        return value != null ? (int) Math.round(value) : amount(rules, STARTER);
    }

    public static boolean creeperPaid(RulesConfig rules) {
        return enabled(rules) && Bounty.enabled(rules) && rules.combatValues().containsKey(CREEPER_UNLOCK);
    }

    public static int creeperUnlockPrice(RulesConfig rules) { return amount(rules, CREEPER_UNLOCK); }

    /** Rounds saved before the booth sold a charge cannot charge a creeper there. */
    public static boolean creeperChargeable(RulesConfig rules) {
        return creeperPaid(rules) && rules.combatValues().containsKey(CREEPER_CHARGE);
    }

    public static int creeperChargePrice(RulesConfig rules) { return amount(rules, CREEPER_CHARGE); }

    public static int amount(RulesConfig rules, String key) {
        Double value = rules.combatValues().get(key);
        if (value == null) throw new IllegalStateException("本轮规则缺少怪物币参数：" + key);
        return (int) Math.min(Integer.MAX_VALUE, Math.round(value));
    }

    /** Coins for a monster a human of {@code killerStars} killed (1 when no human is credited). */
    public static int killedByHuman(RulesConfig rules, int killerStars) {
        Double value = rules.combatValues().get(KILLED_BY_HUMAN_PREFIX + HuntPressure.tier(killerStars));
        return value != null ? (int) Math.round(value) : amount(rules, KILLED_BY_HUMAN);
    }

    /** Coins for killing, or forcing the totem of, a human of {@code stars}; nothing in rounds without head bounties. */
    public static int headBounty(RulesConfig rules, int stars) {
        Double value = rules.combatValues().get(HEAD_BOUNTY_PREFIX + HuntPressure.tier(stars));
        return value == null ? 0 : (int) Math.round(value);
    }

    /** Base number of creatures a zombie's soulcatcher holds; rounds without it carry no soulcatcher. */
    public static final String SOULCATCHER_CAPACITY = "soulcatcher.capacity";

    public static boolean soulcatcher(RulesConfig rules) { return rules.combatValues().containsKey(SOULCATCHER_CAPACITY); }

    /**
     * Rounds saved before an offer existed have neither its price nor its limit, and the witch never stocks it. The
     * monster box draws by the soulcatcher's tier, so a round without a soulcatcher does not stock it either.
     */
    public static boolean offered(RulesConfig rules, ShopOffer offer) {
        return rules.combatValues().containsKey(offer.priceKey()) && rules.combatValues().containsKey(offer.limitKey())
                && (offer.potionBox().isEmpty() || PotionBox.configured(rules))
                && (offer != ShopOffer.MONSTER_BOX || soulcatcher(rules));
    }

    /**
     * The revival supplies {@code rules} stock, cheapest base price first; equal prices keep declaration order. Sorted
     * from the round's own prices, so an operator's retuned price moves the offer along the shelf.
     */
    public static java.util.List<ShopOffer> revivalShelf(RulesConfig rules) {
        return java.util.Arrays.stream(ShopOffer.values()).filter(offer -> offer.revival() && offered(rules, offer))
                .sorted(java.util.Comparator.comparingInt(offer -> price(rules, offer, 0))).toList();
    }

    public static int limit(RulesConfig rules, ShopOffer offer) { return amount(rules, offer.limitKey()); }

    /**
     * Each further purchase within one sortie window doubles the price, except for {@linkplain ShopOffer#flatPrice
     * flat-priced} offers; an offer with a {@linkplain ShopOffer#capKey cap} stops climbing there. {@code bought} counts
     * the purchases of the offer's whole {@linkplain ShopOffer#ladder ladder} ({@link MonsterWallet#ladderBought}).
     */
    public static int price(RulesConfig rules, ShopOffer offer, int bought) {
        if (bought < 0) throw new IllegalArgumentException("Negative purchase count");
        int base = amount(rules, offer.priceKey());
        if (offer.flatPrice()) return base;
        long doubled = Math.min((long) base << Math.min(bought, 30), Integer.MAX_VALUE);
        Double cap = rules.combatValues().get(offer.capKey());
        return (int) (cap == null ? doubled : Math.min(doubled, Math.round(cap)));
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
