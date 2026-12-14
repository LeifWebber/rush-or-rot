package dev.rushorrot.core.lobby;

import static dev.rushorrot.core.lobby.MerchantTalkFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.lobby.AltarReminder.Kind;
import dev.rushorrot.core.round.Deed;
import dev.rushorrot.core.round.Deeds;
import dev.rushorrot.core.round.Emeralds;
import dev.rushorrot.core.round.MerchantRecord;
import dev.rushorrot.core.round.MonsterCoins;
import dev.rushorrot.core.round.MonsterRole;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.MonsterWallet.Dues;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ShopOffer;
import dev.rushorrot.core.round.StructurePlace;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** What the revival altar reminds a monster of (docs/plan/复生补给解锁与商人对话.md 7). */
class AltarReminderTest {
    private static final RulesConfig RULES = RulesConfig.defaults();

    private static Participant holder(MonsterWallet wallet, Deeds deeds) {
        return monster(d -> { d.revivalCharges = 1; d.wallet = wallet; d.deeds = deeds; });
    }

    private static Optional<AltarReminder> remind(MonsterWallet wallet) { return remind(wallet, Deeds.NONE); }

    private static Optional<AltarReminder> remind(MonsterWallet wallet, Deeds deeds) {
        return AltarReminder.of(RULES, holder(wallet, deeds), "下床");
    }

    @Test void somethingOwedIsToldFirstEveryTime() {
        assertEquals(Optional.of(new AltarReminder(Kind.WITCH_OWES, "系统：女巫那里似乎有东西要给你，去看看？")),
                remind(wallet(0, 500, new Dues(1, 0, 0, 2, 0))));
        assertEquals(Optional.of(new AltarReminder(Kind.TRADER_OWES, "系统：流浪商人那里似乎有东西要给你，去看看？")),
                remind(wallet(0, 0, new Dues(1, 0, 28, 1, 0))), "An odd coin is no rebate");
        assertEquals(Optional.of(new AltarReminder(Kind.BOTH_OWE, "系统：女巫和流浪商人那里似乎都有东西要给你，去看看？")),
                remind(wallet(0, 0, new Dues(1, 0, 28, 2, 0))));
        var supplied = wallet(0, 500, new Dues(1, 0, 28, 0, 0)).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.BREAD, 20);
        assertEquals(Kind.TRADER_OWES, remind(supplied).orElseThrow().kind(), "Even with a supply bought");
    }

    @Test void enoughEmeraldsForAnUnlockedSupplyBringTheTradersCall() {
        // The cheapest supply open to everyone is five oak logs at 8 emeralds; the 1-emerald compass waits for its unlock.
        assertEquals(Optional.of(new AltarReminder(Kind.SUPPLY_AFFORDED,
                "流浪商人：剩下的 **8** 颗<<绿宝石>>，复生后可就带不走了～ 下床来我这买点补给？")), remind(wallet(0, 8, Dues.NONE)));
        assertEquals(Optional.empty(), remind(wallet(1, 7, Dues.NONE)), "Seven emeralds and an odd coin buy nothing");
        var found = Deeds.NONE.with(Deeds.Note.reached(Deed.STRONGHOLD, new StructurePlace(1, 2, 3)));
        assertEquals(Kind.SUPPLY_AFFORDED, remind(wallet(0, 1, Dues.NONE), found).orElseThrow().kind(), "One buys the unlocked compass");
        var bought = wallet(0, 8, Dues.NONE).buy(RULES, MonsterRole.ZOMBIE, ShopOffer.OAK_LOGS, 8).creditEmeralds(100);
        assertEquals(Optional.empty(), remind(bought), "Only while this life bought no supply");
    }

    @Test void coinsTheWitchWouldExchangeCountTwoForAnEmerald() {
        assertEquals(Optional.of(new AltarReminder(Kind.SUPPLY_AFTER_EXCHANGE, "系统：身上的怪物币还能找女巫换成绿宝石买补给，去看看？")),
                remind(wallet(2, 7, Dues.NONE)));
        assertEquals(Kind.SUPPLY_AFTER_EXCHANGE, remind(wallet(16, 0, Dues.NONE)).orElseThrow().kind());
        assertEquals(Optional.empty(), remind(wallet(15, 0, Dues.NONE)));
    }

    @Test void whatIsSoldOutOrLockedNeverCounts() {
        var rich = wallet(0, 10_000, Dues.NONE);
        for (var offer : Emeralds.REVIVAL_SHELF) {
            if (!offer.unlocked(Deeds.NONE)) continue;
            for (int n = 0; n < MonsterCoins.limit(RULES, offer); n++) rich = rich.buy(RULES, MonsterRole.ZOMBIE, offer, rich.nextPrice(RULES, offer));
        }
        // Bought out, the wallet is supplied: the call is over anyway. Without the purchases on order, only what is
        // locked remains, and that never counts.
        var emptied = new MonsterWallet(0, true, rich.bought(), java.util.Map.of(), java.util.Map.of(), java.util.List.of(),
                java.util.List.of(), 0, java.util.Map.of(), "", 0, dev.rushorrot.core.round.CreeperTicket.NONE, 0, rich.emeralds());
        assertEquals(Optional.empty(), remind(emptied), "What is open is sold out, and the rest is locked");
        assertEquals(Kind.SUPPLY_AFFORDED, remind(emptied, Deeds.NONE.with(Deeds.Note.of(Deed.THE_END))).orElseThrow().kind(),
                "An unlock opens more");
    }

    @Test void totemLinesAndTheReturnNoticeAreTheOwners() {
        var shelf = WitchTotemText.shelf(new dev.rushorrot.core.round.TotemTrade.Availability(java.util.Set.of(), 0), 3, 200);
        assertFalse(shelf.soldOut());
        assertEquals(java.util.List.of("女巫手上有 **3** 个", "换到后可以在复生祭坛复生"), shelf.lore());
        var both = WitchTotemText.shelf(new dev.rushorrot.core.round.TotemTrade.Availability(java.util.Set.of(
                dev.rushorrot.core.round.TotemTrade.Obstacle.SPEND_SHORT, dev.rushorrot.core.round.TotemTrade.Obstacle.OUT_OF_STOCK), 50), 0, 200);
        assertTrue(both.soldOut());
        assertEquals(java.util.List.of("在我这里消费满 **200** 怪物币才可以兑换这个哦 ~（还差 **50**）", "女巫手上还没有复生图腾",
                "换到后可以在复生祭坛复生"), both.lore());
        var broke = WitchTotemText.shelf(new dev.rushorrot.core.round.TotemTrade.Availability(java.util.Set.of(
                dev.rushorrot.core.round.TotemTrade.Obstacle.NOT_ENOUGH_COINS), 0), 1, 200);
        assertTrue(broke.soldOut());
        assertEquals(java.util.List.of("女巫手上有 **1** 个", "换到后可以在复生祭坛复生"), broke.lore(),
                "Short only of the coin it costs: no reason of its own, struck out all the same");
        assertEquals("女巫那里多了 **2** 个复生图腾 · 在她那里消费满 **200** 怪物币可换取", WitchTotemText.stocked(2, 200));
        assertEquals(MerchantRecord.NONE, holder(MonsterWallet.EMPTY, Deeds.NONE).merchant());
    }
}
