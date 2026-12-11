package dev.rushorrot.core.round;

import java.util.EnumSet;
import java.util.Set;

/**
 * Witch merchant offers. Prices and limits come from the round's immutable rules; a round that
 * predates an offer simply does not stock it. Declaration order is the witch's sortie shelf order, and the camp
 * backpack's: the native trading screen shows seven offers before it scrolls. The revival shelf runs by base price
 * instead, declaration order breaking ties ({@link MonsterCoins#revivalShelf}). Stored rounds name offers by id, never by ordinal.
 */
public enum ShopOffer {
    ADULT_EGG("adultEgg", "成年僵尸刷怪蛋", Kind.CARRIED, MonsterRole.ZOMBIE),
    BABY_EGG("babyEgg", "幼年僵尸刷怪蛋", Kind.CARRIED, MonsterRole.ZOMBIE),
    // What it lets out depends on the soulcatcher's tier (docs/plan/怪物盲盒.md); rounds without a soulcatcher never stock it.
    MONSTER_BOX("monsterBox", "怪物盲盒", Kind.CARRIED, MonsterRole.ZOMBIE),
    // Witch potions (docs/plan/女巫药水与药水盲盒.md) ride the sortie as bound bottles the monster drinks itself; the blind
    // boxes lead them so that every form sees them on the trading screen's first page.
    COMMON_POTION_BOX("commonPotionBox", "普通药水盲盒", Kind.CARRIED, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    RARE_POTION_BOX("rarePotionBox", "稀有药水盲盒", Kind.CARRIED, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    EPIC_POTION_BOX("epicPotionBox", "史诗药水盲盒", Kind.CARRIED, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    SWIFTNESS("swiftness", "迅捷药水", Kind.CARRIED, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    FIRE_RESISTANCE("fireResistance", "抗火药水", Kind.CARRIED, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    // Native undead heal from harming, so the undead get a potion of harming and the creeper one of healing.
    INSTANT_HEALTH("instantHealth", "伤害／治疗药水", Kind.CARRIED, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    ABSORPTION("absorption", "伤害吸收药水", Kind.CARRIED, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    RESISTANCE("resistance", "抗性提升药水", Kind.CARRIED, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    TURTLE_MASTER("turtleMaster", "神龟药水", Kind.CARRIED, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    // The creeper is poisoned too, and its explosion turns the poison into a lingering cloud.
    POISON("poison", "剧毒药水", Kind.CARRIED, MonsterRole.CREEPER),
    SLOWNESS_ARROWS("slownessArrows", "缓慢药箭", Kind.CARRIED, MonsterRole.SKELETON),
    POISON_ARROWS("poisonArrows", "剧毒药箭", Kind.CARRIED, MonsterRole.SKELETON),
    TRIAL_KEY("trialKey", "试炼钥匙", Kind.KEY, MonsterRole.ZOMBIE, MonsterRole.SKELETON),
    OMINOUS_KEY("ominousKey", "不祥试炼钥匙", Kind.KEY, MonsterRole.ZOMBIE, MonsterRole.SKELETON),
    // Each purchase raises the soulcatcher one rarity, in order; the limit is the number of steps.
    SOULCATCHER_TIER("soulcatcherTier", "拘魂袋升阶", Kind.PERMANENT, MonsterRole.ZOMBIE),
    SOULCATCHER_CAPACITY("soulcatcherCapacity", "拘魂袋扩容", Kind.PERMANENT, MonsterRole.ZOMBIE),
    // The skeleton's bow upgrades (docs/plan/骷髅专武.md 第 4 节), one level per purchase; the three share one price
    // ladder ({@link #ladder}).
    ARMS_ASSAULT("armsAssault", "专武 · 冲锋", Kind.PERMANENT, MonsterRole.SKELETON),
    ARMS_STEADY("armsSteady", "专武 · 沉稳", Kind.PERMANENT, MonsterRole.SKELETON),
    ARMS_HEAVY("armsHeavy", "专武 · 重弓", Kind.PERMANENT, MonsterRole.SKELETON),
    // Revival supplies (docs/plan/复生补给与女巫说明.md): only a monster holding a revival totem is offered them. Their
    // shelf runs by base price (MonsterCoins.revivalShelf); declared here in that order at the default prices.
    OAK_LOGS("oakLogs", "橡木原木 ×5", Kind.REVIVAL, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    IRON_BUCKET("ironBucket", "铁桶", Kind.REVIVAL, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    // A bell rung near monster players makes them glow (docs/plan/钟声显形.md); vanilla never crafts one.
    BELL("bell", "钟", Kind.REVIVAL, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    COAL("coal", "煤炭 ×8", Kind.REVIVAL, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    ARROWS("arrows", "箭 ×8", Kind.REVIVAL, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    BREAD("bread", "面包 ×8", Kind.REVIVAL, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    LONGER_BLESSING("longerBlessing", "延长庇护", Kind.REVIVAL, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    BONUS_CHEST("bonusChest", "奖励箱", Kind.REVIVAL, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    IRON_PICKAXE("ironPickaxe", "铁镐", Kind.REVIVAL, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    SHIELD("shield", "盾牌", Kind.REVIVAL, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER),
    FLINT_AND_STEEL("flintAndSteel", "打火石", Kind.REVIVAL, MonsterRole.ZOMBIE, MonsterRole.SKELETON, MonsterRole.CREEPER);

    /**
     * Carried goods ride the next sortie, keys open a camp vault, permanent upgrades last the whole round, and
     * revival supplies go with the human life the altar starts.
     */
    public enum Kind { CARRIED, KEY, PERMANENT, REVIVAL }

    private final String id;
    private final String title;
    private final Kind kind;
    private final Set<MonsterRole> roles;

    ShopOffer(String id, String title, Kind kind, MonsterRole first, MonsterRole... rest) {
        this.id = id; this.title = title; this.kind = kind; this.roles = Set.copyOf(EnumSet.of(first, rest));
    }

    public String id() { return id; }
    public String title() { return title; }
    /** Keys are opened at a camp vault; every other offer is carried into the next sortie. */
    public boolean key() { return kind == Kind.KEY; }
    /** Never queued for a sortie: owned until revival or the next round, and never refunded. */
    public boolean permanent() { return kind == Kind.PERMANENT; }
    /** Bought with a revival totem in hand and delivered to the revived human, never to a sortie. */
    public boolean revival() { return kind == Kind.REVIVAL; }
    /** Revival supplies that take effect where the revived body lands rather than in its backpack. */
    public boolean landing() { return this == BONUS_CHEST || this == LONGER_BLESSING; }
    public Set<MonsterRole> roles() { return roles; }
    /**
     * Every purchase costs the base price: the doubling ladder skips it. Vault keys each open a single random piece, so
     * the camp's gear cap, not a rising price, bounds them; a potion of harming or healing is a staple bought by the bottle.
     * Bread, coal and arrows are staples of the revived life, and each longer blessing adds the same time as the last.
     */
    public boolean flatPrice() {
        return key() || this == INSTANT_HEALTH || this == BREAD || this == COAL || this == ARROWS || this == LONGER_BLESSING;
    }
    /**
     * The offers whose purchases climb one price ladder together, this one included and in declaration order: the next
     * purchase of any of them is priced by how many of all of them were bought ({@link MonsterWallet#ladderBought}).
     * Only the skeleton's three bow upgrades share one; every other offer climbs its own. The rules give each member of
     * a shared ladder the same base price and cap ({@link dev.rushorrot.core.config.RulesConfig}).
     */
    public java.util.List<ShopOffer> ladder() {
        return switch (this) {
            case ARMS_ASSAULT, ARMS_STEADY, ARMS_HEAVY -> ARMS;
            default -> java.util.List.of(this);
        };
    }

    private static final java.util.List<ShopOffer> ARMS = java.util.List.of(ARMS_ASSAULT, ARMS_STEADY, ARMS_HEAVY);

    /** Whether a sortie as {@code role} carries it; revival supplies never ride a sortie. */
    public boolean sellableTo(MonsterRole role) { return !revival() && roles.contains(role); }
    /** A bottle the witch brews, drunk by the monster itself on its next sortie (docs/plan/女巫药水与药水盲盒.md). */
    public boolean potion() {
        return switch (this) {
            case SWIFTNESS, FIRE_RESISTANCE, INSTANT_HEALTH, ABSORPTION, RESISTANCE, TURTLE_MASTER, POISON,
                 COMMON_POTION_BOX, RARE_POTION_BOX, EPIC_POTION_BOX -> true;
            default -> false;
        };
    }
    /** The blind box this offer is, or empty for every other offer. */
    public java.util.Optional<PotionBox> potionBox() {
        return switch (this) {
            case COMMON_POTION_BOX -> java.util.Optional.of(PotionBox.COMMON);
            case RARE_POTION_BOX -> java.util.Optional.of(PotionBox.RARE);
            case EPIC_POTION_BOX -> java.util.Optional.of(PotionBox.EPIC);
            default -> java.util.Optional.empty();
        };
    }
    public String priceKey() { return "coin.price." + id; }
    public String limitKey() { return "coin.limit." + id; }
    /** Optional: the doubling ladder stops climbing at this price; rounds without it double all the way. */
    public String capKey() { return "coin.cap." + id; }

    /**
     * Offers taken off the shelf; a stored count of one is dropped when an older round is read. The charged sortie
     * became a grade of the creeper's ticket ({@link CreeperTicket#CHARGED}).
     */
    public static boolean retired(String id) { return id.equals("regeneration") || id.equals(RETIRED_CHARGED); }

    /** Id of the retired charged-sortie offer, which an older wallet's ticket is upgraded from. */
    static final String RETIRED_CHARGED = "charged";

    public static ShopOffer fromId(String id) {
        for (var offer : values()) if (offer.id.equals(id)) return offer;
        throw new IllegalArgumentException("Unknown shop offer: " + id);
    }
}
