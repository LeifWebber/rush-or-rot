package dev.rushorrot.core.config;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Immutable rules for one round. Only the difficulty belongs to the round: a new round takes {@link #defaults()} at the
 * server's difficulty, and a saved round keeps just its difficulty, so a restored round reads every other value from
 * the build that restores it. Every rules value carries exactly the default key set: a missing or extra key is refused,
 * so no reader needs a fallback and no feature depends on whether a key is present. The adapter must use the matching
 * Minecraft version for native combat and generation semantics.
 */
public record RulesConfig(
        String minecraftVersion,
        Difficulty difficulty,
        String generationRule,
        Map<String, Double> combatValues,
        long startCountdownMillis,
        long successCelebrationMillis,
        long failureDisplayMillis) {
    private static final Set<String> SUPPORTED_VERSIONS = Set.of("26.3");
    /** The longest a completed round celebrates before the next one opens. */
    public static final long MAX_SUCCESS_CELEBRATION_MILLIS = 180_000;

    public RulesConfig {
        Objects.requireNonNull(difficulty, "difficulty");
        minecraftVersion = requireText(minecraftVersion, "minecraftVersion");
        if (!SUPPORTED_VERSIONS.contains(minecraftVersion)) {
            throw new IllegalArgumentException("不支持的 Minecraft 版本: " + minecraftVersion);
        }
        generationRule = requireText(generationRule, "generationRule");
        if (generationRule.length() > 4096) throw new IllegalArgumentException("生成规则描述过长");
        Objects.requireNonNull(combatValues, "combatValues");
        var copy = new TreeMap<String, Double>();
        combatValues.forEach((key, value) -> {
            if (key == null) throw new IllegalArgumentException("战斗参数名不能为空");
            if (value == null || !Double.isFinite(value) || value < 0) {
                throw new IllegalArgumentException("战斗参数必须是有限非负数: " + key);
            }
            // Numerically equal rules must be equal: -0.0 and 0.0 are one value.
            copy.put(key, value == 0 ? 0.0 : value);
        });
        var missing = new TreeSet<>(DEFAULT_COMBAT_VALUES.keySet());
        missing.removeAll(copy.keySet());
        var extra = new TreeSet<>(copy.keySet());
        extra.removeAll(DEFAULT_COMBAT_VALUES.keySet());
        if (!missing.isEmpty() || !extra.isEmpty()) {
            throw new IllegalArgumentException("规则键必须与默认规则完全一致；缺少: " + missing + "，多出: " + extra);
        }
        copy.forEach(RulesConfig::validateCombatValue);
        for (var box : java.util.List.of("negative", "common", "rare", "epic")) {
            if (copy.get("coin.potionBox." + box + "MinSeconds") > copy.get("coin.potionBox." + box + "MaxSeconds")) {
                throw new IllegalArgumentException("盲盒最短时长不能大于最长时长: " + box);
            }
        }
        // A shared price ladder climbs as one: its members share one base price and one cap.
        for (var offer : dev.rushorrot.core.round.ShopOffer.values()) {
            var ladder = offer.ladder();
            if (ladder.size() < 2 || offer != ladder.getFirst()) continue;
            for (var member : ladder) {
                if (!Objects.equals(copy.get(member.priceKey()), copy.get(offer.priceKey()))
                        || !Objects.equals(copy.get(member.capKey()), copy.get(offer.capKey()))) {
                    throw new IllegalArgumentException("共用价格阶梯的商品底价和封顶价必须一致: " + member.priceKey());
                }
            }
        }
        for (var offer : dev.rushorrot.core.round.ShopOffer.values()) {
            if (offer.capped() != copy.containsKey(offer.capKey())) {
                throw new IllegalArgumentException("封顶价只给声明了封顶的商品: " + offer.capKey());
            }
            double price = copy.get(offer.priceKey());
            if (offer.capped() && (offer.flatPrice() || copy.get(offer.capKey()) < price)) {
                throw new IllegalArgumentException("封顶价只用于会翻倍的商品，且不能低于底价: " + offer.capKey());
            }
            // The highest price must still fit the trade's two payment slots, one native stack of coins (64) each; a shared
            // ladder climbs through every member's purchases.
            double limit = offer.ladder().stream().mapToDouble(member -> copy.get(member.limitKey())).sum();
            double top = price * (offer.flatPrice() ? 1 : Math.pow(2, limit - 1));
            if (offer.capped()) top = Math.min(top, copy.get(offer.capKey()));
            int max = dev.rushorrot.core.round.MonsterCoins.MAX_PRICE;
            if (top > max) throw new IllegalArgumentException("最高价不能超过 " + max + ": " + offer.priceKey());
        }
        for (int star = 2; star <= 5; star++) {
            if (copy.get("coin.starter.star" + (star - 1)) > copy.get("coin.starter.star" + star)) {
                throw new IllegalArgumentException("启动资金必须逐级不减");
            }
            if (copy.get("emerald.starter.star" + (star - 1)) > copy.get("emerald.starter.star" + star)) {
                throw new IllegalArgumentException("阵亡发放的绿宝石必须逐级不减");
            }
            if (copy.get("emerald.refit.star" + (star - 1)) > copy.get("emerald.refit.star" + star)) {
                throw new IllegalArgumentException("持图腾阵亡多发的绿宝石必须逐级不减");
            }
        }
        if (copy.get("worth.baseLevel") > copy.get("worth.maxLevel")) {
            throw new IllegalArgumentException("身价基础等级不能超过身价上限");
        }
        if (copy.get("worth.coinsPerLevel") < 1 || copy.get("worth.levelsPerIron") < 1
                || copy.get("worth.permanentPermille") > 1000) {
            throw new IllegalArgumentException("身价投入折算需至少 1 币一级、至少 1 级一个铁锭，永久升级按不超过千分之一千计入");
        }
        if (!(copy.get("bounty.star2Threat") < copy.get("bounty.star3Threat")
                && copy.get("bounty.star3Threat") < copy.get("bounty.star4Threat")
                && copy.get("bounty.star4Threat") < copy.get("bounty.star5Threat"))) {
            throw new IllegalArgumentException("悬赏星级阈值必须逐级递增");
        }
        if (!(copy.get("bounty.star2Multiplier") <= copy.get("bounty.star3Multiplier")
                && copy.get("bounty.star3Multiplier") <= copy.get("bounty.star4Multiplier")
                && copy.get("bounty.star4Multiplier") <= copy.get("bounty.star5Multiplier"))) {
            throw new IllegalArgumentException("悬赏倍率必须逐级不减");
        }
        if (!(copy.get("bounty.totemThreat1") <= copy.get("bounty.totemThreat2")
                && copy.get("bounty.totemThreat2") <= copy.get("bounty.totemThreat3"))) {
            throw new IllegalArgumentException("持有命运图腾的悬赏加成必须逐档不减");
        }
        combatValues = Collections.unmodifiableSortedMap(copy);
        requireDuration(startCountdownMillis, "startCountdownMillis");
        requireDuration(successCelebrationMillis, "successCelebrationMillis");
        if (successCelebrationMillis > MAX_SUCCESS_CELEBRATION_MILLIS) {
            throw new IllegalArgumentException("通关庆祝时长不能超过 " + MAX_SUCCESS_CELEBRATION_MILLIS + " 毫秒");
        }
        requireDuration(failureDisplayMillis, "failureDisplayMillis");
    }

    /** The rules every new round starts from, before the server's difficulty is applied. */
    public static RulesConfig defaults() {
        return new RulesConfig("26.3", Difficulty.HARD, "normal", DEFAULT_COMBAT_VALUES,
                START_COUNTDOWN_MILLIS, 90_000, FAILURE_DISPLAY_MILLIS);
    }

    /**
     * Native role attributes and the round's own timers. A monster's melee reaches {@code monster.meleeReach} blocks
     * from its eyes to the target's hitbox by hand or with a weapon of no reach of its own: past a native mob's
     * (1.1–1.6), short of a human's 3 (docs/plan/怪物近战.md).
     */
    private static final Map<String, Double> BASE_DEFAULTS = Map.ofEntries(
            Map.entry("zombie.maxHealth", 20.0),
            Map.entry("zombie.movementAttribute", 0.23),
            Map.entry("zombie.armor", 2.0),
            Map.entry("zombie.baseMeleeDamage", 3.0),
            Map.entry("zombie.meleeIntervalTicks", 20.0),
            Map.entry("skeleton.maxHealth", 20.0),
            Map.entry("skeleton.movementAttribute", 0.25),
            Map.entry("skeleton.armor", 0.0),
            Map.entry("skeleton.bowChargeTicks", 20.0),
            Map.entry("creeper.maxHealth", 20.0),
            Map.entry("creeper.movementAttribute", 0.25),
            Map.entry("creeper.armor", 0.0),
            Map.entry("creeper.fuseTicks", 30.0),
            Map.entry("creeper.explosionStrength", 3.0),
            Map.entry("monster.meleeReach", 1.8),
            Map.entry("monster.deployCooldownMillis", 45_000.0),
            Map.entry("monster.returnChannelMillis", 4_000.0),
            Map.entry("round.rescueMillis", 90_000.0));

    /** Longer blessings that still lengthen the altar's blessing before it reaches its five-minute cap. */
    private static final int LONGER_BLESSING_STEPS = (int) Math.ceil(
            (double) (dev.rushorrot.core.round.MerchantRecord.MAX_BLESSING_MILLIS - dev.rushorrot.core.round.MerchantRecord.BLESSING_MILLIS)
                    / dev.rushorrot.core.round.MerchantRecord.BLESSING_STEP_MILLIS);

    /** The most vault keys of one kind a sortie window may buy, and their default limit: one stack in the backpack. */
    public static final int MAX_KEY_LIMIT = 64;
    /** The most purchases any other offer's limit may allow; a stored count beyond it was never bought. */
    public static final int MAX_OFFER_LIMIT = 8;

    /** Monster coin economy; an offer's price doubles with each one still held unused (MonsterWallet#bought) unless it is flat-priced. */
    private static final Map<String, Double> COIN_DEFAULTS = Map.ofEntries(
            // A dead human's starting fund, by the stars it died with, claimed from the witch
            // (docs/plan/复生补给解锁与商人对话.md 4.1).
            Map.entry("coin.starter.star1", 8.0), Map.entry("coin.starter.star2", 32.0),
            Map.entry("coin.starter.star3", 52.0), Map.entry("coin.starter.star4", 68.0),
            Map.entry("coin.starter.star5", 80.0),
            // Coins spent at the witch and the creeper booth, across monster lives, that open her totem trade
            // (docs/plan/复生补给解锁与商人对话.md 6). Positive, as every coin value but a chance must be.
            Map.entry("coin.totemSpend", 200.0),
            // One creeper sortie ticket, see docs/plan/苦力怕付费解锁.md, and the charge that powers it.
            Map.entry("coin.creeperUnlock", 30.0),
            Map.entry("coin.creeperCharge", 40.0),
            // Coins for a monster a human killed, by the killer's stars; bought back as sortie upgrades.
            Map.entry("coin.killedByHuman.star1", 12.0), Map.entry("coin.killedByHuman.star2", 15.0),
            Map.entry("coin.killedByHuman.star3", 20.0), Map.entry("coin.killedByHuman.star4", 24.0),
            Map.entry("coin.killedByHuman.star5", 30.0),
            Map.entry("coin.damageCapPerHuman", 20.0),
            Map.entry("coin.arrowsPerBundle", 4.0),
            // Witch potions and blind boxes (docs/plan/女巫药水与药水盲盒.md); the turtle master keeps its native 20 seconds.
            Map.entry("coin.potion.swiftnessSeconds", 300.0),
            Map.entry("coin.potion.fireResistanceSeconds", 300.0),
            Map.entry("coin.potion.absorptionSeconds", 300.0),
            Map.entry("coin.potion.resistanceSeconds", 180.0),
            Map.entry("coin.potion.poisonSeconds", 45.0),
            Map.entry("coin.potionBox.negativePermille", 150.0),
            Map.entry("coin.potionBox.negativeMinSeconds", 20.0), Map.entry("coin.potionBox.negativeMaxSeconds", 45.0),
            Map.entry("coin.potionBox.commonLevelTwoPermille", 100.0),
            Map.entry("coin.potionBox.commonMinSeconds", 90.0), Map.entry("coin.potionBox.commonMaxSeconds", 180.0),
            Map.entry("coin.potionBox.rareLevelTwoPermille", 300.0),
            Map.entry("coin.potionBox.rareMinSeconds", 120.0), Map.entry("coin.potionBox.rareMaxSeconds", 240.0),
            Map.entry("coin.potionBox.epicLevelTwoPermille", 500.0),
            Map.entry("coin.potionBox.epicMinSeconds", 180.0), Map.entry("coin.potionBox.epicMaxSeconds", 300.0),
            Map.entry("coin.price.adultEgg", 8.0), Map.entry("coin.limit.adultEgg", 3.0),
            Map.entry("coin.price.babyEgg", 20.0), Map.entry("coin.limit.babyEgg", 2.0),
            // 26 doubles to 104 on the third box; a fourth would pass the trade's 128-coin ceiling. The witch's prices are even
            // so that her rebate, an emerald per two coins (docs/plan/复生补给解锁与商人对话.md 3.6), leaves nothing over.
            Map.entry("coin.price.monsterBox", 26.0), Map.entry("coin.limit.monsterBox", 3.0),
            Map.entry("coin.price.swiftness", 10.0), Map.entry("coin.limit.swiftness", 1.0),
            Map.entry("coin.price.fireResistance", 6.0), Map.entry("coin.limit.fireResistance", 1.0),
            // Every bottle at the base price: the doubling ladder skips it (ShopOffer.flatPrice).
            Map.entry("coin.price.instantHealth", 4.0), Map.entry("coin.limit.instantHealth", 2.0),
            Map.entry("coin.price.absorption", 12.0), Map.entry("coin.limit.absorption", 1.0),
            Map.entry("coin.price.resistance", 12.0), Map.entry("coin.limit.resistance", 1.0),
            Map.entry("coin.price.turtleMaster", 12.0), Map.entry("coin.limit.turtleMaster", 1.0),
            Map.entry("coin.price.poison", 8.0), Map.entry("coin.limit.poison", 1.0),
            Map.entry("coin.price.commonPotionBox", 6.0), Map.entry("coin.limit.commonPotionBox", 3.0),
            Map.entry("coin.price.rarePotionBox", 12.0), Map.entry("coin.limit.rarePotionBox", 2.0),
            Map.entry("coin.price.epicPotionBox", 26.0), Map.entry("coin.limit.epicPotionBox", 1.0),
            // Every bundle of tipped arrows at the base price too (ShopOffer.flatPrice).
            Map.entry("coin.price.slownessArrows", 8.0), Map.entry("coin.limit.slownessArrows", 2.0),
            Map.entry("coin.price.poisonArrows", 10.0), Map.entry("coin.limit.poisonArrows", 2.0),
            // Keys keep one price and may be bought up to MAX_KEY_LIMIT, a stack in the backpack, so coins bound them.
            Map.entry("coin.price.trialKey", 4.0), Map.entry("coin.limit.trialKey", (double) MAX_KEY_LIMIT),
            Map.entry("coin.price.ominousKey", 8.0), Map.entry("coin.limit.ominousKey", (double) MAX_KEY_LIMIT),
            // 32, then 64 for both the rare and the epic tier: the cap keeps the epic step off 128 (2026-12-11).
            Map.entry("coin.price.soulcatcherTier", 32.0), Map.entry("coin.limit.soulcatcherTier", 3.0),
            Map.entry("coin.cap.soulcatcherTier", 64.0),
            Map.entry("coin.price.soulcatcherCapacity", 20.0), Map.entry("coin.limit.soulcatcherCapacity", 3.0),
            // The skeleton's bow upgrades (docs/plan/骷髅专武.md 第 4.1 节) share one ladder: 16, 32, then 64 for every
            // further level, whichever direction it goes to. Each direction is bought up to its top level.
            Map.entry("coin.price.armsAssault", 16.0), Map.entry("coin.limit.armsAssault", 4.0), Map.entry("coin.cap.armsAssault", 64.0),
            Map.entry("coin.price.armsSteady", 16.0), Map.entry("coin.limit.armsSteady", 4.0), Map.entry("coin.cap.armsSteady", 64.0),
            Map.entry("coin.price.armsHeavy", 16.0), Map.entry("coin.limit.armsHeavy", 4.0), Map.entry("coin.cap.armsHeavy", 64.0),
            // The gathering skill's own cap: hits counted on one human per sortie, apart from coin.damageCapPerHuman.
            Map.entry("coin.gatherCapPerHuman", 20.0));

    /** Camp emeralds (docs/plan/流浪商人与绿宝石.md 7): the humans' money in the camp, spent at the wandering trader. */
    private static final Map<String, Double> EMERALD_DEFAULTS = Map.ofEntries(
            // Owed when a human dies into the camp, by the stars it died with, beside the coin fund; claimed from the
            // wandering trader (docs/plan/复生补给解锁与商人对话.md 4.2).
            Map.entry("emerald.starter.star1", 28.0), Map.entry("emerald.starter.star2", 60.0),
            Map.entry("emerald.starter.star3", 88.0), Map.entry("emerald.starter.star4", 108.0),
            Map.entry("emerald.starter.star5", 128.0),
            // Added to those when the human died holding a revival totem and its belongings were not kept for it: it can
            // neither hunt for coins nor get its things back (docs/plan/持图腾阵亡的绿宝石补偿.md).
            Map.entry("emerald.refit.star1", 8.0), Map.entry("emerald.refit.star2", 32.0),
            Map.entry("emerald.refit.star3", 52.0), Map.entry("emerald.refit.star4", 68.0),
            Map.entry("emerald.refit.star5", 80.0),
            // Revival supplies (docs/plan/复生补给解锁与商人对话.md 1.2), the wandering trader's for emeralds, in his shelf's
            // order. Bread, coal, arrows, fire charges, ender pearls, beds and longer blessings keep one price
            // (ShopOffer.flatPrice); every other one doubles per purchase. Prices are multiples of four but the compass's.
            Map.entry("emerald.price.strongholdCompass", 1.0), Map.entry("emerald.limit.strongholdCompass", 1.0),
            Map.entry("emerald.price.oakLogs", 8.0), Map.entry("emerald.limit.oakLogs", 3.0),
            Map.entry("emerald.price.bread", 20.0), Map.entry("emerald.limit.bread", 3.0),
            Map.entry("emerald.price.bell", 16.0), Map.entry("emerald.limit.bell", 1.0),
            Map.entry("emerald.price.longerBlessing", 20.0), Map.entry("emerald.limit.longerBlessing", 3.0),
            Map.entry("emerald.price.bonusChest", 28.0), Map.entry("emerald.limit.bonusChest", 1.0),
            Map.entry("emerald.price.coal", 20.0), Map.entry("emerald.limit.coal", 3.0),
            Map.entry("emerald.price.ironBucket", 16.0), Map.entry("emerald.limit.ironBucket", 1.0),
            Map.entry("emerald.price.shield", 36.0), Map.entry("emerald.limit.shield", 1.0),
            Map.entry("emerald.price.ironSword", 24.0), Map.entry("emerald.limit.ironSword", 1.0),
            Map.entry("emerald.price.ironAxe", 28.0), Map.entry("emerald.limit.ironAxe", 1.0),
            Map.entry("emerald.price.ironPickaxe", 36.0), Map.entry("emerald.limit.ironPickaxe", 1.0),
            Map.entry("emerald.price.ironHelmet", 16.0), Map.entry("emerald.limit.ironHelmet", 1.0),
            Map.entry("emerald.price.ironChestplate", 28.0), Map.entry("emerald.limit.ironChestplate", 1.0),
            Map.entry("emerald.price.ironLeggings", 24.0), Map.entry("emerald.limit.ironLeggings", 1.0),
            Map.entry("emerald.price.ironBoots", 16.0), Map.entry("emerald.limit.ironBoots", 1.0),
            Map.entry("emerald.price.bow", 24.0), Map.entry("emerald.limit.bow", 1.0),
            Map.entry("emerald.price.arrows", 20.0), Map.entry("emerald.limit.arrows", 3.0),
            Map.entry("emerald.price.diamondSword", 40.0), Map.entry("emerald.limit.diamondSword", 1.0),
            Map.entry("emerald.price.diamondAxe", 48.0), Map.entry("emerald.limit.diamondAxe", 1.0),
            Map.entry("emerald.price.diamondPickaxe", 52.0), Map.entry("emerald.limit.diamondPickaxe", 1.0),
            Map.entry("emerald.price.diamondHelmet", 36.0), Map.entry("emerald.limit.diamondHelmet", 1.0),
            Map.entry("emerald.price.diamondChestplate", 64.0), Map.entry("emerald.limit.diamondChestplate", 1.0),
            Map.entry("emerald.price.diamondLeggings", 56.0), Map.entry("emerald.limit.diamondLeggings", 1.0),
            Map.entry("emerald.price.diamondBoots", 32.0), Map.entry("emerald.limit.diamondBoots", 1.0),
            Map.entry("emerald.price.obsidian", 40.0), Map.entry("emerald.limit.obsidian", 1.0),
            Map.entry("emerald.price.fireCharge", 8.0), Map.entry("emerald.limit.fireCharge", 2.0),
            Map.entry("emerald.price.goldenHelmet", 20.0), Map.entry("emerald.limit.goldenHelmet", 1.0),
            Map.entry("emerald.price.blazeRod", 32.0), Map.entry("emerald.limit.blazeRod", 3.0),
            Map.entry("emerald.price.enderPearl", 24.0), Map.entry("emerald.limit.enderPearl", 6.0),
            Map.entry("emerald.price.bed", 16.0), Map.entry("emerald.limit.bed", 3.0));

    /**
     * Absolute bounty (docs/plan/悬赏分档与追猎强度.md): killing a monster player scores 2, milestones dominate.
     * Stars step at fixed threats that follow the speedrun's stages, and five stars weigh damage at ×2.5.
     */
    private static final Map<String, Double> BOUNTY_DEFAULTS = Map.ofEntries(
            Map.entry("bounty.killPoints", 2.0),
            Map.entry("bounty.star2Threat", 8.0),
            Map.entry("bounty.star3Threat", 17.0),
            Map.entry("bounty.star4Threat", 30.0),
            Map.entry("bounty.star5Threat", 43.0),
            Map.entry("bounty.star2Multiplier", 1.25),
            Map.entry("bounty.star3Multiplier", 1.5),
            Map.entry("bounty.star4Multiplier", 2.0),
            Map.entry("bounty.star5Multiplier", 2.5),
            // The whole threat a human holding one, two, or three and more fate totems carries on top of what its life
            // earned (docs/plan/命运图腾与下界要塞.md 2): the first totem alone lifts a one-star human to three.
            Map.entry("bounty.totemThreat1", 17.0),
            Map.entry("bounty.totemThreat2", 20.0),
            Map.entry("bounty.totemThreat3", 23.0));

    /** Worth runs from level 10 to 30, one level per damage point; a slain body sprays 10 experience per level and leaves a book from level 15. */
    private static final Map<String, Double> WORTH_DEFAULTS = Map.ofEntries(
            Map.entry("worth.baseLevel", 10.0),
            Map.entry("worth.levelsPerDamage", 1.0),
            Map.entry("worth.maxLevel", 30.0),
            Map.entry("worth.xpPerLevel", 10.0),
            Map.entry("worth.bookMinLevel", 15.0));

    /**
     * Kill spoils (issue #106): every 5 coins a sortie carries adds a level, round-long upgrades count a tenth of what
     * they cost, and a slain body drops an iron ingot per 6 levels (2026-12-11: was 7).
     */
    private static final Map<String, Double> SPOILS_DEFAULTS = Map.of(
            "worth.coinsPerLevel", 5.0,
            "worth.permanentPermille", 100.0,
            "worth.levelsPerIron", 6.0);

    /**
     * A deliberate return pauses the sortie, so hunting again may follow at once; a defeat only locks the human
     * who won it (docs/plan/击败锁定与怪物平衡.md). The tracking compass channels five seconds and rests ten after each landing. Natural ground is dug no slower than
     * bare-handed stone (7.5 seconds); a block whose bare-handed time exceeds 30 seconds is too hard to dig.
     * A zombie's soulcatcher holds three creatures before the witch enlarges it. A round whose humans
     * have all left waits three minutes for one of them: long enough to restart a client and rejoin.
     * A mid-round entrant's first life cannot be chosen as a hunt target for five minutes of its own human time.
     */
    private static final Map<String, Double> SORTIE_DEFAULTS = Map.of("monster.returnCooldownMillis", 0.0,
            "monster.retrackCooldownMillis", 10_000.0, "monster.retrackChannelMillis", 5_000.0, "monster.digMillis", 7_500.0,
            "monster.digMaxMillis", 30_000.0, "soulcatcher.capacity", 3.0, "round.reconnectMillis", 180_000.0,
            "entry.lateShelterMillis", 300_000.0);

    /**
     * Loose totems nobody takes return to the witch (issue #110): after 15 minutes of challenge time, extended while
     * someone is within 128 blocks, but by at most 5 minutes. See {@link dev.rushorrot.core.round.TotemExpiry}.
     */
    private static final Map<String, Double> TOTEM_DEFAULTS = dev.rushorrot.core.round.TotemExpiry.DEFAULTS;

    /**
     * A human's End portal is revealed to the humans outside a minute of challenge time after the human entered the End
     * through it (末地传送门公布). See {@link dev.rushorrot.core.round.EndPortalReveal}.
     */
    private static final Map<String, Double> END_PORTAL_DEFAULTS = dev.rushorrot.core.round.EndPortalReveal.DEFAULTS;

    /**
     * A nether fortress is revealed to every human three minutes of challenge time after a human first walked into it
     * (下界要塞的发现与公布). See {@link dev.rushorrot.core.round.FortressReveal}.
     */
    private static final Map<String, Double> FORTRESS_DEFAULTS = dev.rushorrot.core.round.FortressReveal.DEFAULTS;

    /** How long the assembly circle counts down once someone is ready (2026-12-01: 30 seconds became 15). */
    private static final long START_COUNTDOWN_MILLIS = 15_000;

    /** How long a failed round shows "挑战失败，等待下一局" before the next one opens (2026-12-07: 30 seconds became 15). */
    private static final long FAILURE_DISPLAY_MILLIS = 15_000;

    /** Every rule value a round carries, and the only key set a round may carry: the groups above merged. */
    private static final Map<String, Double> DEFAULT_COMBAT_VALUES = merged(BASE_DEFAULTS, COIN_DEFAULTS, EMERALD_DEFAULTS,
            BOUNTY_DEFAULTS, WORTH_DEFAULTS, SPOILS_DEFAULTS, SORTIE_DEFAULTS, TOTEM_DEFAULTS, END_PORTAL_DEFAULTS, FORTRESS_DEFAULTS);

    @SafeVarargs
    private static Map<String, Double> merged(Map<String, Double>... groups) {
        var all = new TreeMap<String, Double>();
        for (var group : groups) {
            group.forEach((key, value) -> {
                if (all.put(key, value) != null) throw new IllegalStateException("默认规则键重复: " + key);
            });
        }
        return Collections.unmodifiableSortedMap(all);
    }

    /** A rule value; every key of the default rules is present in every round's rules. */
    public double value(String key) {
        Double value = combatValues.get(key);
        if (value == null) throw new IllegalArgumentException("规则中没有这个键: " + key);
        return value;
    }

    /** {@link #value} rounded to an int, for counts, coins and levels. */
    public int intValue(String key) {
        return (int) Math.min(Integer.MAX_VALUE, Math.round(value(key)));
    }

    /** {@link #value} rounded to a long, for milliseconds. */
    public long longValue(String key) {
        return Math.round(value(key));
    }

    /** These rules with one value replaced; the key must already exist. */
    public RulesConfig with(String key, double value) {
        return with(Map.of(key, value));
    }

    /** These rules with some values replaced; every key must already exist, so the key set never changes. */
    public RulesConfig with(Map<String, Double> overrides) {
        var values = new TreeMap<>(combatValues);
        overrides.forEach((key, value) -> {
            if (!values.containsKey(key)) throw new IllegalArgumentException("规则中没有这个键: " + key);
            values.put(key, value);
        });
        return new RulesConfig(minecraftVersion, difficulty, generationRule, values,
                startCountdownMillis, successCelebrationMillis, failureDisplayMillis);
    }

    public RulesConfig withDifficulty(Difficulty nextDifficulty) {
        return new RulesConfig(minecraftVersion, Objects.requireNonNull(nextDifficulty), generationRule,
                combatValues, startCountdownMillis, successCelebrationMillis, failureDisplayMillis);
    }

    /** Every value as sorted {@code key=value} lines, for an administrator to read; nothing parses it back. */
    public String displayText() {
        var values = new TreeMap<String, String>();
        values.put("minecraftVersion", minecraftVersion);
        values.put("difficulty", difficulty.name());
        values.put("generationRule", generationRule);
        values.put("startCountdownMillis", Long.toString(startCountdownMillis));
        values.put("successCelebrationMillis", Long.toString(successCelebrationMillis));
        values.put("failureDisplayMillis", Long.toString(failureDisplayMillis));
        combatValues.forEach((key, value) -> values.put("combat." + key, Double.toString(value)));
        var result = new StringBuilder();
        values.forEach((key, value) -> result.append(key).append('=').append(value).append('\n'));
        return result.toString();
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " 不能为空");
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isHighSurrogate(character)) {
                if (++index == value.length() || !Character.isLowSurrogate(value.charAt(index))) {
                    throw new IllegalArgumentException(name + " 含非法 Unicode 字符");
                }
            } else if (Character.isLowSurrogate(character)) {
                throw new IllegalArgumentException(name + " 含非法 Unicode 字符");
            }
        }
        return value;
    }

    private static void requireDuration(long millis, String name) {
        // Timers are converted to nanoseconds. Reject configurations that would overflow.
        if (millis <= 0 || millis > Long.MAX_VALUE / 1_000_000) {
            throw new IllegalArgumentException(name + " 必须是可计时的正毫秒数");
        }
    }

    private static void validateCombatValue(String key, double value) {
        // An immediate re-hunt after a deliberate return is the default, not a misconfiguration.
        if (value == 0 && key.equals("monster.returnCooldownMillis")) return;
        // A totem bonus may be nothing, but is whole threat (docs/plan/命运图腾与下界要塞.md 2).
        if (key.startsWith("bounty.totemThreat")) {
            if (value != Math.rint(value) || value > 1_000_000) {
                throw new IllegalArgumentException("命运图腾的悬赏加成必须是不超过 1000000 的非负整数: " + key);
            }
            return;
        }
        // A blind box chance of zero turns that draw off (docs/plan/女巫药水与药水盲盒.md §3.3).
        boolean chance = key.startsWith("coin.potionBox.") && key.endsWith("Permille");
        // Round-long upgrades may count nothing toward worth.
        boolean share = key.equals("worth.permanentPermille");
        if (value == 0 && !key.endsWith("armor") && !key.endsWith("Resistance") && !chance && !share) {
            throw new IllegalArgumentException("战斗参数必须为正数（护甲／抗性／盲盒概率可为零）: " + key);
        }
        if ((key.endsWith("Health") || key.endsWith("Damage") || key.endsWith("Attribute")
                || key.endsWith("Distance") || key.endsWith("Strength")) && value <= 0) {
            throw new IllegalArgumentException("战斗属性必须为正数: " + key);
        }
        if (key.endsWith("Count") || key.endsWith("Ticks") || key.endsWith("Millis")) {
            long maximum = key.endsWith("Millis") ? Long.MAX_VALUE / 1_000_000 : Integer.MAX_VALUE;
            if (value <= 0 || value != Math.rint(value) || value > maximum) {
                throw new IllegalArgumentException("次数或时间必须是可用的正整数: " + key);
            }
        }
        if (key.startsWith("coin.")
                && (value != Math.rint(value) || value > Integer.MAX_VALUE)) {
            throw new IllegalArgumentException("怪物币参数必须是整数: " + key);
        }
        if (key.startsWith("emerald.")
                && (value != Math.rint(value) || value > Integer.MAX_VALUE)) {
            throw new IllegalArgumentException("绿宝石参数必须是整数: " + key);
        }
        if (key.startsWith("worth.") && (value != Math.rint(value) || value > 1_000_000)) {
            throw new IllegalArgumentException("身价参数必须是不超过 1000000 的整数: " + key);
        }
        if ((key.endsWith("Points") || key.endsWith("Threat")) && key.startsWith("bounty.")
                && (value != Math.rint(value) || value > 1_000_000)) {
            throw new IllegalArgumentException("悬赏分值必须是不超过 1000000 的正整数: " + key);
        }
        if (key.startsWith("bounty.") && key.endsWith("Multiplier") && (value < 1 || value > 100)) {
            throw new IllegalArgumentException("悬赏倍率必须在 1 与 100 之间: " + key);
        }
        // The doubling ladder caps how far a price may climb; flat-priced vault keys are bounded by a stack of keys instead.
        if (offerLimitedBy(key).filter(dev.rushorrot.core.round.ShopOffer::key).isPresent()) {
            if (value > MAX_KEY_LIMIT) throw new IllegalArgumentException("钥匙限购不能超过 " + MAX_KEY_LIMIT + ": " + key);
        } else if (offerLimitedBy(key).isPresent() && value > MAX_OFFER_LIMIT)
            throw new IllegalArgumentException("购买上限不能超过 " + MAX_OFFER_LIMIT + ": " + key);
        // A bow upgrade bought past the top level would be paid for and change nothing.
        if (offerLimitedBy(key).flatMap(dev.rushorrot.core.round.BowArm::of).isPresent() && value > dev.rushorrot.core.round.BowArm.MAX_LEVEL - 1)
            throw new IllegalArgumentException("专武每个方向最多升 " + (dev.rushorrot.core.round.BowArm.MAX_LEVEL - 1) + " 次: " + key);
        // Revival supplies delivered once per life: a second purchase would be paid for and never handed out. The bed
        // never stacks either, but each purchase is handed out as a bed of its own.
        if (OnceDelivered.KEYS.contains(key) && value > 1) throw new IllegalArgumentException("只交付一次的复生补给限购只能为 1: " + key);
        if (key.equals("emerald.limit.longerBlessing") && value > LONGER_BLESSING_STEPS)
            throw new IllegalArgumentException("延长庇护的档数不能超过上限能容纳的 " + LONGER_BLESSING_STEPS + " 档: " + key);
        if (key.startsWith("coin.potionBox.") && key.endsWith("Permille") && value > 1000)
            throw new IllegalArgumentException("盲盒概率以千分比表示，不能超过 1000: " + key);
        if (key.startsWith("coin.potionBox.") && key.endsWith("Seconds") && value > dev.rushorrot.core.round.PotionBox.MAX_SECONDS)
            throw new IllegalArgumentException("盲盒效果时长不能超过 " + dev.rushorrot.core.round.PotionBox.MAX_SECONDS + " 秒: " + key);
        // Positive also by the "Distance" suffix above; stated here so the radius' own rule matches its message.
        if (key.equals(dev.rushorrot.core.round.TotemExpiry.RADIUS_KEY) && (value <= 0 || value != Math.rint(value) || value > 30_000_000)) {
            throw new IllegalArgumentException("图腾判定半径必须是不超过 30000000 的正整数格数: " + key);
        }
        if (key.equals(dev.rushorrot.core.round.FortressReveal.KEY)
                && (value <= 0 || value != Math.rint(value) || value > dev.rushorrot.core.round.FortressReveal.MAX_SECONDS)) {
            throw new IllegalArgumentException("下界要塞公布延迟必须是不超过 " + dev.rushorrot.core.round.FortressReveal.MAX_SECONDS + " 的正整数秒数: " + key);
        }
    }

    /**
     * The limit keys of the revival supplies delivered once per life ({@link #validateCombatValue}); a holder class, so
     * it is ready before any rules built during this class's own initialisation are validated.
     */
    private static final class OnceDelivered {
        static final java.util.Set<String> KEYS = java.util.stream.Stream.of(
            "bonusChest", "ironBucket", "shield", "strongholdCompass",
            "ironSword", "ironAxe", "ironPickaxe", "ironHelmet", "ironChestplate", "ironLeggings", "ironBoots",
            "bow", "diamondSword", "diamondAxe", "diamondPickaxe", "diamondHelmet", "diamondChestplate", "diamondLeggings",
            "diamondBoots", "goldenHelmet").map(id -> "emerald.limit." + id).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static java.util.Optional<dev.rushorrot.core.round.ShopOffer> offerLimitedBy(String key) {
        for (var offer : dev.rushorrot.core.round.ShopOffer.values()) if (offer.limitKey().equals(key)) return java.util.Optional.of(offer);
        return java.util.Optional.empty();
    }
}
