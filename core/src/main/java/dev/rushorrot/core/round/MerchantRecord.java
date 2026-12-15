package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * What the camp's two merchants remember of one player for the whole round, across lives
 * (docs/plan/复生补给与女巫说明.md, docs/plan/复生补给解锁与商人对话.md): which of their talks the player has already had,
 * the witch's totem spending, and the revival supplies bought from the wandering trader for the human life an altar
 * started.
 *
 * @param witchGuideSeen  the witch's guide (女巫的碎碎念) was shown, closing it unread included; once per round
 * @param witchTotemTalk  the witch's talk to a monster first coming to her with a revival totem was shown; once per round
 * @param traderGuideSeen the wandering trader's guide (流浪商人的碎碎念) was shown: the player has met him this round
 * @param totemSpend      monster coins spent at the witch and the creeper booth this round toward her totem trade
 *                        ({@link TotemTrade}), across monster lives: neither a death nor a revival clears it, only a totem
 *                        bought from her does, and whatever went past the threshold goes with it. Saturates at
 *                        {@link Integer#MAX_VALUE}
 * @param supplyLife      the human life the trader's supplies belong to; 0 when none was ever bought
 * @param supply          the trader's revival supplies of that life, by offer and count
 * @param landed          the landing supplies (bonus chest, longer blessing) have been delivered; the carried ones go
 *                        into the body when the adapter builds that life
 */
public record MerchantRecord(boolean witchGuideSeen, boolean witchTotemTalk, boolean traderGuideSeen, int totemSpend,
                             int supplyLife, Map<ShopOffer, Integer> supply, boolean landed) {
    public static final MerchantRecord NONE = new MerchantRecord(false, false, false, 0, 0, Map.of(), false);

    /** The altar's blessing before any longer blessing was bought, and its cap. */
    public static final long BLESSING_MILLIS = 90_000;
    public static final long BLESSING_STEP_MILLIS = 70_000;
    public static final long MAX_BLESSING_MILLIS = 300_000;

    /** A talk a merchant gives once per round, remembered the moment it opens. */
    public enum Memo {
        /** 女巫的碎碎念. */
        WITCH_GUIDE,
        /** The witch's talk to a monster first coming to her with a revival totem (docs/plan/复生补给解锁与商人对话.md 3.4). */
        WITCH_TOTEM_TALK,
        /** 流浪商人的碎碎念: the player has met the wandering trader. */
        TRADER_GUIDE
    }

    public MerchantRecord {
        var copy = new EnumMap<ShopOffer, Integer>(ShopOffer.class);
        Objects.requireNonNull(supply).forEach((offer, count) -> {
            // No rules sell more of one supply (RulesConfig), and the revival hands them out a stack at a time.
            if (!Objects.requireNonNull(offer).revival() || count == null || count < 0 || count > RulesConfig.MAX_OFFER_LIMIT)
                throw new IllegalArgumentException("Invalid revival supply");
            if (count > 0) copy.put(offer, count);
        });
        supply = Map.copyOf(copy);
        if (supplyLife < 0 || supplyLife == 0 && (!supply.isEmpty() || landed) || totemSpend < 0) {
            throw new IllegalArgumentException("Invalid merchant record");
        }
    }

    /** Whether {@code memo}'s talk was already given this round. */
    public boolean seen(Memo memo) {
        return switch (Objects.requireNonNull(memo)) {
            case WITCH_GUIDE -> witchGuideSeen;
            case WITCH_TOTEM_TALK -> witchTotemTalk;
            case TRADER_GUIDE -> traderGuideSeen;
        };
    }

    /** This record with {@code memo}'s talk given. */
    public MerchantRecord with(Memo memo) {
        return new MerchantRecord(witchGuideSeen || memo == Memo.WITCH_GUIDE, witchTotemTalk || memo == Memo.WITCH_TOTEM_TALK,
                traderGuideSeen || memo == Memo.TRADER_GUIDE, totemSpend, supplyLife, supply, landed);
    }

    /** {@code coins} more spent toward the witch's totem trade. */
    public MerchantRecord spent(int coins) {
        if (coins < 0) throw new IllegalArgumentException("Negative spending");
        if (coins == 0) return this;
        return withTotemSpend((int) Math.min(Integer.MAX_VALUE, (long) totemSpend + coins));
    }

    /** The witch's totem trade starts the spending over; nothing past the threshold is kept. */
    public MerchantRecord totemBought() { return withTotemSpend(0); }

    private MerchantRecord withTotemSpend(int value) {
        return new MerchantRecord(witchGuideSeen, witchTotemTalk, traderGuideSeen, value, supplyLife, supply, landed);
    }

    /** Supplies bought for {@code life}; a life with none still replaces an older life's record. */
    public MerchantRecord supplied(int life, Map<ShopOffer, Integer> goods) {
        if (life <= 0) throw new IllegalArgumentException("Invalid supply life");
        return new MerchantRecord(witchGuideSeen, witchTotemTalk, traderGuideSeen, totemSpend, life, goods, false);
    }

    public MerchantRecord withLanded() {
        return new MerchantRecord(witchGuideSeen, witchTotemTalk, traderGuideSeen, totemSpend, supplyLife, supply, true);
    }

    /** Supplies of {@code life}, or none when they belong to another life. */
    public Map<ShopOffer, Integer> supplyOf(int life) { return life == supplyLife ? supply : Map.of(); }

    public int count(int life, ShopOffer offer) { return supplyOf(life).getOrDefault(offer, 0); }

    /** Whether anything of {@code life}'s supplies still waits for its landing. */
    public boolean landingPending(int life) {
        return !landed && supplyOf(life).keySet().stream().anyMatch(ShopOffer::landing);
    }

    /** The altar's blessing for {@code life}: 90 s, 70 s longer per longer blessing bought, at most five minutes. */
    public long blessingMillis(int life) {
        return Math.min(MAX_BLESSING_MILLIS, BLESSING_MILLIS + BLESSING_STEP_MILLIS * count(life, ShopOffer.LONGER_BLESSING));
    }
}
