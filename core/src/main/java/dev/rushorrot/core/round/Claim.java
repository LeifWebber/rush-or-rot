package dev.rushorrot.core.round;

/**
 * Money a camp merchant hands a monster face to face (docs/plan/复生补给解锁与商人对话.md 4): what is owed waits in the
 * wallet's {@link MonsterWallet.Dues} until claimed ({@link RoundEngine#proposeMerchantClaim}).
 */
public enum Claim {
    /** The coin fund a human's death earns, at the witch: monster coins. */
    STARTER_FUND("启动资金", ShopOffer.Currency.COINS, false),
    /** The emeralds a human's death earns, at the wandering trader. */
    DEATH_EMERALDS("阵亡绿宝石", ShopOffer.Currency.EMERALDS, true),
    /** The witch's rebate on this life's spending, only to a monster holding a revival totem. */
    REBATE("返利", ShopOffer.Currency.EMERALDS, false);

    private final String title;
    private final ShopOffer.Currency currency;
    private final boolean trader;

    Claim(String title, ShopOffer.Currency currency, boolean trader) {
        this.title = title; this.currency = currency; this.trader = trader;
    }

    /** Diagnostic name of what is claimed. */
    public String title() { return title; }

    /** What the claim is paid in: the item its claim block shows. */
    public ShopOffer.Currency currency() { return currency; }

    /** Whether the wandering trader hands it over; otherwise the witch does. */
    public boolean trader() { return trader; }
}
