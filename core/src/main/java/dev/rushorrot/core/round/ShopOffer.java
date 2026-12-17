package dev.rushorrot.core.round;

import java.util.Set;
import java.util.function.Predicate;

/**
 * The camp merchants' offers: the witch's sortie goods, paid in monster coins, and the wandering trader's revival
 * supplies, paid in emeralds ({@link #currency}). Prices and limits come from the round's immutable rules, which price
 * every offer. Declaration order is the witch's shelf order, and the camp backpack's: the native trading screen shows
 * seven offers before it scrolls. Each form's permanent upgrades lead, then its carried goods and keys. The revival
 * supplies are declared in the wandering trader's fixed shelf order ({@link Emeralds#REVIVAL_SHELF}). Stored rounds name
 * offers by id, never by ordinal.
 */
public enum ShopOffer {
    // Each purchase raises the soulcatcher one rarity, in order; the limit is the number of steps.
    SOULCATCHER_TIER("soulcatcherTier", "拘魂袋升阶", Kind.PERMANENT, MonsterRole.ZOMBIE::equals),
    SOULCATCHER_CAPACITY("soulcatcherCapacity", "拘魂袋扩容", Kind.PERMANENT, MonsterRole.ZOMBIE::equals),
    // The skeleton's bow upgrades (docs/plan/骷髅专武.md 第 4 节), one level per purchase; the three share one price
    // ladder ({@link #ladder}).
    ARMS_ASSAULT("armsAssault", "专武 · 冲锋", Kind.PERMANENT, MonsterRole.SKELETON::equals),
    ARMS_STEADY("armsSteady", "专武 · 沉稳", Kind.PERMANENT, MonsterRole.SKELETON::equals),
    ARMS_HEAVY("armsHeavy", "专武 · 重弓", Kind.PERMANENT, MonsterRole.SKELETON::equals),
    ADULT_EGG("adultEgg", "成年僵尸刷怪蛋", Kind.CARRIED, MonsterRole.ZOMBIE::equals),
    BABY_EGG("babyEgg", "幼年僵尸刷怪蛋", Kind.CARRIED, MonsterRole.ZOMBIE::equals),
    // What it lets out depends on the soulcatcher's tier (docs/plan/怪物盲盒.md).
    MONSTER_BOX("monsterBox", "怪物盲盒", Kind.CARRIED, MonsterRole.ZOMBIE::equals),
    // Witch potions (docs/plan/女巫药水与药水盲盒.md) ride the sortie as bound bottles the monster drinks itself; the blind
    // boxes lead them.
    COMMON_POTION_BOX("commonPotionBox", "普通药水盲盒", Kind.CARRIED, MonsterRole.ANY),
    RARE_POTION_BOX("rarePotionBox", "稀有药水盲盒", Kind.CARRIED, MonsterRole.ANY),
    EPIC_POTION_BOX("epicPotionBox", "史诗药水盲盒", Kind.CARRIED, MonsterRole.ANY),
    SWIFTNESS("swiftness", "迅捷药水", Kind.CARRIED, MonsterRole.ANY),
    FIRE_RESISTANCE("fireResistance", "抗火药水", Kind.CARRIED, MonsterRole.ANY),
    // Native undead heal from harming, so the undead get a potion of harming and the creeper one of healing.
    INSTANT_HEALTH("instantHealth", "伤害／治疗药水", Kind.CARRIED, MonsterRole.ANY),
    ABSORPTION("absorption", "伤害吸收药水", Kind.CARRIED, MonsterRole.ANY),
    RESISTANCE("resistance", "抗性提升药水", Kind.CARRIED, MonsterRole.ANY),
    TURTLE_MASTER("turtleMaster", "神龟药水", Kind.CARRIED, MonsterRole.ANY),
    // Only the living are poisoned (the undead shrug it off); a creeper's explosion turns it into a lingering cloud.
    POISON("poison", "剧毒药水", Kind.CARRIED, role -> !role.undead()),
    SLOWNESS_ARROWS("slownessArrows", "缓慢药箭", Kind.CARRIED, MonsterRole.SKELETON::equals),
    POISON_ARROWS("poisonArrows", "剧毒药箭", Kind.CARRIED, MonsterRole.SKELETON::equals),
    TRIAL_KEY("trialKey", "试炼钥匙", Kind.KEY, MonsterRole::handed),
    OMINOUS_KEY("ominousKey", "不祥试炼钥匙", Kind.KEY, MonsterRole::handed),
    // Revival supplies (docs/plan/复生补给解锁与商人对话.md 1.2): the wandering trader sells them for emeralds, only to a
    // monster holding a revival totem, and each but the first five unconditional ones only once its buyer's round deeds
    // unlock it. Declared in his shelf's fixed order (Emeralds.REVIVAL_SHELF). The unlocks are rules of the game, never
    // configuration; prices and limits are the rules'.
    STRONGHOLD_COMPASS("strongholdCompass", "要塞指针", Deed.STRONGHOLD, Deed.NETHER_FORTRESS),
    OAK_LOGS("oakLogs", "橡木原木 ×5"),
    BREAD("bread", "面包 ×8"),
    // A bell rung near monster players makes them glow (docs/plan/钟声显形.md); vanilla never crafts one.
    BELL("bell", "钟"),
    LONGER_BLESSING("longerBlessing", "延长庇护"),
    BONUS_CHEST("bonusChest", "奖励箱"),
    COAL("coal", "煤炭 ×8", Deed.STONE_AGE),
    IRON_BUCKET("ironBucket", "铁桶", Deed.ACQUIRE_HARDWARE),
    SHIELD("shield", "盾牌", Deed.ACQUIRE_HARDWARE),
    IRON_SWORD("ironSword", "铁剑", Deed.ACQUIRE_HARDWARE),
    IRON_AXE("ironAxe", "铁斧", Deed.ACQUIRE_HARDWARE),
    IRON_PICKAXE("ironPickaxe", "铁镐", Deed.CRAFTED_IRON_PICKAXE),
    IRON_HELMET("ironHelmet", "铁头盔", Deed.CRAFTED_IRON_HELMET),
    IRON_CHESTPLATE("ironChestplate", "铁胸甲", Deed.CRAFTED_IRON_CHESTPLATE),
    IRON_LEGGINGS("ironLeggings", "铁护腿", Deed.CRAFTED_IRON_LEGGINGS),
    IRON_BOOTS("ironBoots", "铁靴子", Deed.CRAFTED_IRON_BOOTS),
    BOW("bow", "弓", Deed.TAKE_AIM),
    ARROWS("arrows", "箭 ×8", Deed.TAKE_AIM),
    DIAMOND_SWORD("diamondSword", "钻石剑", Deed.DIAMONDS),
    DIAMOND_AXE("diamondAxe", "钻石斧", Deed.DIAMONDS),
    DIAMOND_PICKAXE("diamondPickaxe", "钻石镐", Deed.CRAFTED_DIAMOND_PICKAXE),
    DIAMOND_HELMET("diamondHelmet", "钻石头盔", Deed.CRAFTED_DIAMOND_HELMET),
    DIAMOND_CHESTPLATE("diamondChestplate", "钻石胸甲", Deed.CRAFTED_DIAMOND_CHESTPLATE),
    DIAMOND_LEGGINGS("diamondLeggings", "钻石护腿", Deed.CRAFTED_DIAMOND_LEGGINGS),
    DIAMOND_BOOTS("diamondBoots", "钻石靴子", Deed.CRAFTED_DIAMOND_BOOTS),
    OBSIDIAN("obsidian", "黑曜石 ×10", Deed.NETHER_EXPLORED),
    FIRE_CHARGE("fireCharge", "烈焰弹", Deed.NETHER_EXPLORED),
    GOLDEN_HELMET("goldenHelmet", "金头盔", Deed.PIGLIN_BARTER),
    // 32, 64, 128: three rods, six blaze powder; the third stops at a native trade's single-payment ceiling.
    BLAZE_ROD("blazeRod", "烈焰棒", Deed.BLAZE_SLAIN),
    ENDER_PEARL("enderPearl", "末影珍珠", Deed.THE_END),
    BED("bed", "床", Deed.THE_END);

    /**
     * Carried goods ride the next sortie, keys open a camp vault, permanent upgrades last the whole round, and
     * revival supplies go with the human life the altar starts.
     */
    public enum Kind { CARRIED, KEY, PERMANENT, REVIVAL }

    /** What an offer is paid with: monster coins at the witch, camp emeralds at the wandering trader. */
    public enum Currency { COINS, EMERALDS }

    private final String id;
    private final String title;
    private final Kind kind;
    private final Set<MonsterRole> roles;
    private final Set<Deed> unlockedBy;

    /**
     * {@code roles}: who may buy it, by trait where it can be ({@link MonsterRole#ANY}, {@link MonsterRole#handed}, the
     * living), so a new role finds the shared shelf stocked; goods of one role's own kit name that role.
     */
    ShopOffer(String id, String title, Kind kind, Predicate<MonsterRole> roles) {
        this.id = id; this.title = title; this.kind = kind; this.roles = MonsterRole.where(roles); this.unlockedBy = Set.of();
    }

    /** A revival supply, unlocked by any one of {@code unlockedBy}; none at all leaves it open to every buyer. */
    ShopOffer(String id, String title, Deed... unlockedBy) {
        this.id = id; this.title = title; this.kind = Kind.REVIVAL; this.roles = MonsterRole.where(MonsterRole.ANY);
        this.unlockedBy = Set.of(unlockedBy);
    }

    public String id() { return id; }
    public String title() { return title; }
    /** Keys are opened at a camp vault; every other offer is carried into the next sortie. */
    public boolean key() { return kind == Kind.KEY; }
    /** Never queued for a sortie: owned until revival or the next round. */
    public boolean permanent() { return kind == Kind.PERMANENT; }
    /** Bought with a revival totem in hand and delivered to the revived human, never to a sortie. */
    public boolean revival() { return kind == Kind.REVIVAL; }
    /**
     * Whether the camp locker takes it ({@link MonsterWallet#moveGoods}): goods a sortie carries and vault keys, which
     * wait in the camp until used. Round-long upgrades are never items and revival supplies belong to the life to come.
     */
    public boolean storable() { return kind == Kind.CARRIED || kind == Kind.KEY; }
    /** Revival supplies are the wandering trader's and cost emeralds; every other offer is the witch's and costs coins. */
    public Currency currency() { return revival() ? Currency.EMERALDS : Currency.COINS; }
    /** Revival supplies that take effect where the revived body lands rather than in its backpack. */
    public boolean landing() { return this == BONUS_CHEST || this == LONGER_BLESSING; }
    public Set<MonsterRole> roles() { return roles; }
    /**
     * The deeds any one of which unlocks this revival supply (docs/plan/复生补给解锁与商人对话.md 1.2); empty for an
     * unconditional one and for every witch's offer.
     */
    public Set<Deed> unlockedBy() { return unlockedBy; }
    /** Whether a buyer with {@code deeds} may take it: always for the witch's offers and the unconditional supplies. */
    public boolean unlocked(Deeds deeds) { return unlockedBy.isEmpty() || unlockedBy.stream().anyMatch(deeds::has); }
    /**
     * Every purchase costs the base price: the doubling ladder skips it. Vault keys each open a single random piece, so
     * the camp's gear cap, not a rising price, bounds them; a potion of harming or healing is a staple bought by the bottle,
     * and the skeleton's tipped arrows by the bundle. Bread, coal, arrows, fire charges, ender pearls and beds are staples
     * of the revived life, and each longer blessing adds the same time as the last.
     */
    public boolean flatPrice() {
        return switch (this) {
            case INSTANT_HEALTH, SLOWNESS_ARROWS, POISON_ARROWS, BREAD, COAL, ARROWS, LONGER_BLESSING, FIRE_CHARGE, ENDER_PEARL,
                 BED -> true;
            default -> key();
        };
    }
    /**
     * The doubling ladder stops at the rules' {@link #capKey cap}: the soulcatcher's tiers and the bow upgrades, whose
     * plain doubling would pass a trade's ceiling. Every other doubling offer climbs to its limit.
     */
    public boolean capped() {
        return this == SOULCATCHER_TIER || this == ARMS_ASSAULT || this == ARMS_STEADY || this == ARMS_HEAVY;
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
    public String priceKey() { return prefix() + ".price." + id; }
    public String limitKey() { return prefix() + ".limit." + id; }

    /** The rules key family of the offer's currency: {@code coin.*} for the witch, {@code emerald.*} for the trader. */
    private String prefix() { return currency() == Currency.EMERALDS ? "emerald" : "coin"; }
    /** Only for a {@linkplain #capped capped} offer: the doubling ladder stops climbing at this price. */
    public String capKey() { return "coin.cap." + id; }

    public static ShopOffer fromId(String id) {
        for (var offer : values()) if (offer.id.equals(id)) return offer;
        throw new IllegalArgumentException("Unknown shop offer: " + id);
    }
}
