package dev.rushorrot.core.lobby;

import static dev.rushorrot.core.lobby.MerchantTalkFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.MerchantTalk.*;
import dev.rushorrot.core.text.RichText.*;
import dev.rushorrot.core.round.Claim;
import dev.rushorrot.core.round.MerchantRecord;
import dev.rushorrot.core.round.MerchantRecord.Memo;
import dev.rushorrot.core.round.MonsterWallet.Dues;
import dev.rushorrot.core.round.ParticipantRole;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** What a right click on the wandering trader brings up, and his words (docs/plan/复生补给解锁与商人对话.md 5). */
class TraderTalkTest {
    @Test void hisGuideComesFirstAndHandsOverTheEmeraldsOwed() {
        var talk = talk(TraderTalk.visit(monster(0, wallet(0, 0, new Dues(4, 68, 108, 0, 0)), seen(Memo.WITCH_GUIDE))));
        assertEquals("流浪商人的碎碎念", talk.title());
        assertEquals(Optional.of(Memo.TRADER_GUIDE), talk.memo());
        assertEquals(3, talk.pages().size());
        assertEquals(List.of("咳咳...", "你好啊，如你所见，我是流浪商人", "（不要问我为什么身边没有羊驼，要问就问这个模组的作者 o.O"),
                text(talk.pages().get(0)));
        assertEquals(new Button("下一页", MerchantTalk.NEXT), talk.pages().get(0).button());
        var gift = talk.pages().get(1);
        assertEquals(List.of("我认识你，你生前可是被悬赏 ★★★★☆ 的人", "很厉害嘛...", "这些绿宝石就当见面礼了"), text(gift));
        assertEquals(new Payout(Claim.DEATH_EMERALDS, 108), gift.payout().orElseThrow());
        assertEquals(new Button("领取", MerchantTalk.NEXT), gift.button());
        var last = talk.pages().get(2);
        assertEquals(List.of("我嘛，当然就是卖卖东西的", "不过和怪物庭院里的女巫不同，", "我只收绿宝石，", "而且卖的都是你复生成人类后要用的东西"),
                text(last));
        assertEquals(new Button("开始购物", MerchantTalk.open(Screen.TRADER_SHELF)), last.button());
        assertTrue(spans(last).anyMatch(new Words("女巫", Look.COIN)::equals), "The witch in the coin's purple");
        assertTrue(spans(last).anyMatch(new Words("复生成人类后要用的东西", Look.BOLD)::equals));
        assertTrue(spans(last).anyMatch(new Item(Icon.EMERALD)::equals));
    }

    @Test void aLowBountyIsWelcomedApartAndNothingOwedSkipsTheGift() {
        var low = TraderTalk.guide(2, 60).pages().get(1);
        assertEquals(List.of("我认识你，你生前被悬赏了 ★★☆☆☆", "挺不容易嘛...", "这些绿宝石就当见面礼了"), text(low));
        assertEquals(List.of("我认识你，你生前可是被悬赏 ★★★☆☆ 的人", "很厉害嘛...", "这些绿宝石就当见面礼了"),
                text(TraderTalk.guide(3, 88).pages().get(1)));
        var claimed = talk(TraderTalk.visit(monster(1, wallet(0, 0, new Dues(4, 0, 0, 0, 0)), MerchantRecord.NONE)));
        assertEquals(2, claimed.pages().size(), "Claimed before he was met: no gift page");
        assertTrue(claimed.pages().stream().allMatch(page -> page.payout().isEmpty()));
    }

    @Test void emeraldsOwedLaterAreOnePageThatOpensTheShelfOnlyToATotemHolder() {
        var owed = wallet(0, 0, new Dues(4, 0, 108, 0, 0));
        var without = talk(TraderTalk.visit(monster(0, owed, seen(Memo.TRADER_GUIDE))));
        assertEquals("流浪商人的对话", without.title());
        assertEquals(Optional.empty(), without.memo());
        var page = without.pages().getFirst();
        assertEquals(List.of("嗨哟，是你啊...", "看你刚刚玩的时候被悬赏了 ★★★★☆", "这些绿宝石给你，就当鼓励啦"), text(page));
        assertEquals(new Payout(Claim.DEATH_EMERALDS, 108), page.payout().orElseThrow());
        assertEquals(new Button("领取", MerchantTalk.CLOSE), page.button());
        var with = talk(TraderTalk.visit(monster(1, owed, seen(Memo.TRADER_GUIDE))));
        assertEquals(new Button("领取", MerchantTalk.open(Screen.TRADER_SHELF)), with.pages().getFirst().button());
    }

    @Test void otherwiseTheShelfOpensAtOnce() {
        for (int charges : new int[] {0, 1}) {
            assertEquals(new Visit.Opens(Screen.TRADER_SHELF),
                    TraderTalk.visit(monster(charges, wallet(3, 3, new Dues(1, 0, 0, 0, 0)), seen(Memo.TRADER_GUIDE))));
        }
        assertThrows(IllegalArgumentException.class, () -> TraderTalk.visit(monster(d -> d.role = ParticipantRole.HUMAN_ACTIVE)));
    }

    @Test void aTalkTurnsPagesUntilItsLastAndAPayoutsButtonClaims() {
        var page = new Page(List.of(), Optional.empty(), Optional.empty(), new Button("下一页", MerchantTalk.NEXT));
        assertThrows(IllegalArgumentException.class, () -> new Talk("t", List.of(page), Optional.empty()), "The last page cannot turn");
        var close = new Page(List.of(), Optional.empty(), Optional.empty(), new Button("x", MerchantTalk.CLOSE));
        assertThrows(IllegalArgumentException.class, () -> new Talk("t", List.of(close, close), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new Page(List.of(), Optional.empty(),
                Optional.of(new Payout(Claim.REBATE, 1)), new Button("好", MerchantTalk.CLOSE)));
        assertThrows(IllegalArgumentException.class, () -> new Payout(Claim.REBATE, 0));
        assertEquals("仅在加入游戏后开放", MerchantTalk.NOT_JOINED);
    }
}
