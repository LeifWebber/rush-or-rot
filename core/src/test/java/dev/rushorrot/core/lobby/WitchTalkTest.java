package dev.rushorrot.core.lobby;

import static dev.rushorrot.core.lobby.MerchantTalkFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.MerchantTalk.*;
import dev.rushorrot.core.text.RichText.*;
import dev.rushorrot.core.round.Claim;
import dev.rushorrot.core.round.MerchantRecord;
import dev.rushorrot.core.round.MerchantRecord.Memo;
import dev.rushorrot.core.round.MonsterWallet;
import dev.rushorrot.core.round.MonsterWallet.Dues;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** What a right click on the witch brings up, and her words (docs/plan/复生补给解锁与商人对话.md 3). */
class WitchTalkTest {
    private static final MonsterWallet BROKE = wallet(0, 0, Dues.NONE);

    // ---- 3.1, row by row ----

    @Test void withoutATotemHerGuideComesFirstEveryLifeUntilShown() {
        var visit = WitchTalk.visit(monster(0, wallet(0, 0, new Dues(4, 68, 108, 0, 0)), MerchantRecord.NONE));
        var talk = talk(visit);
        assertEquals("女巫的碎碎念", talk.title());
        assertEquals(Optional.of(Memo.WITCH_GUIDE), talk.memo());
        assertEquals(6, talk.pages().size(), "With a fund owed, the fifth page hands it over");
        assertEquals(new Payout(Claim.STARTER_FUND, 68), talk.pages().get(4).payout().orElseThrow());
        assertEquals(MerchantTalk.NEXT, talk.pages().get(4).button().then(), "Claiming turns to the farewell");
        assertEquals(new Button("开始购物", MerchantTalk.open(Screen.WITCH_SHOP)), talk.pages().getLast().button());

        var none = talk(WitchTalk.visit(monster(0, BROKE, MerchantRecord.NONE)));
        assertEquals(5, none.pages().size(), "With nothing owed, no fund page");
        assertTrue(none.pages().stream().allMatch(page -> page.payout().isEmpty()));
    }

    @Test void aFundOwedAfterTheGuideIsOnePageThatOpensTheShop() {
        var talk = talk(WitchTalk.visit(monster(0, wallet(0, 0, new Dues(4, 68, 108, 0, 0)), seen(Memo.WITCH_GUIDE))));
        assertEquals("女巫的对话", talk.title());
        assertEquals(Optional.empty(), talk.memo());
        assertEquals(1, talk.pages().size());
        var page = talk.pages().getFirst();
        assertEquals(List.of("诶，又是你~", "你这次生前被悬赏 ★★★★☆ ，所以大家给你凑了 68 个怪物币~"), text(page));
        assertEquals(new Payout(Claim.STARTER_FUND, 68), page.payout().orElseThrow());
        assertEquals(new Button("领取", MerchantTalk.open(Screen.WITCH_SHOP)), page.button());
    }

    @Test void otherwiseTheShopOpensAtOnce() {
        assertEquals(new Visit.Opens(Screen.WITCH_SHOP), WitchTalk.visit(monster(0, wallet(5, 0, new Dues(1, 0, 28, 4, 0)),
                seen(Memo.WITCH_GUIDE))), "Emeralds owed elsewhere, a rebate without a totem: nothing of hers to hand over");
    }

    @Test void aTotemHoldersFirstVisitIsHerTotemTalkEvenBeforeHerGuide() {
        var talk = talk(WitchTalk.visit(monster(1, BROKE, MerchantRecord.NONE)));
        assertEquals("女巫的对话", talk.title());
        assertEquals(Optional.of(Memo.WITCH_TOTEM_TALK), talk.memo());
        assertEquals(2, talk.pages().size(), "Nothing spent: two pages");
        assertEquals(List.of("咦，你身上好像有命运图腾诶？", "看来马上你就要变成人类了 QwQ"), text(talk.pages().getFirst()));
        assertEquals(new Button("下一页", MerchantTalk.NEXT), talk.pages().getFirst().button());
        assertEquals(List.of("我这里只卖怪物们要用的东西 =x=", "不过，我刚好还有一些没用的绿宝石，", "如果你有怪物币的话，我可以和你换"),
                text(talk.pages().get(1)));
        assertEquals(new Button("好啊，怎么个换法？", MerchantTalk.open(Screen.WITCH_EXCHANGE)), talk.pages().get(1).button());
    }

    @Test void aTotemHolderThatSpentHereGetsTheRebateOnTheSecondPage() {
        var talk = talk(WitchTalk.visit(monster(1, wallet(0, 0, new Dues(2, 0, 60, 150, 0)), seen(Memo.WITCH_GUIDE))));
        assertEquals(3, talk.pages().size());
        var rebate = talk.pages().get(1);
        assertEquals(List.of("我这里只卖怪物们要用的东西 =x=", "不过，我刚好还有一些闲置的绿宝石，",
                "鉴于你是老顾客了，这些绿宝石就按你消费过的额度的一半送你吧~"), text(rebate));
        assertEquals(new Payout(Claim.REBATE, 75), rebate.payout().orElseThrow());
        assertEquals("x 75", rebate.payout().orElseThrow().count());
        assertEquals(Icon.EMERALD, rebate.payout().orElseThrow().icon());
        assertEquals(new Button("领取", MerchantTalk.NEXT), rebate.button());
        assertEquals(List.of("另外，如果你还有怪物币的话，还可以再和我兑换一点绿宝石"), text(talk.pages().get(2)));
        assertEquals(new Button("好啊，怎么个换法？", MerchantTalk.open(Screen.WITCH_EXCHANGE)), talk.pages().get(2).button());
    }

    @Test void aRebateOwedLaterIsOnePageThatCloses() {
        var talk = talk(WitchTalk.visit(monster(1, wallet(0, 0, new Dues(2, 0, 0, 51, 0)), seen(Memo.WITCH_TOTEM_TALK))));
        assertEquals("女巫的对话", talk.title());
        assertEquals(Optional.empty(), talk.memo());
        var page = talk.pages().getFirst();
        assertEquals(List.of("老样子，消费返利~", "你这次在我这消费过 51 个怪物币，下面这些绿宝石你拿去吧"), text(page));
        assertEquals(new Payout(Claim.REBATE, 25), page.payout().orElseThrow());
        assertEquals(new Button("领取", MerchantTalk.CLOSE), page.button());
    }

    @Test void otherwiseATotemHolderGetsTheExchange() {
        assertEquals(new Visit.Opens(Screen.WITCH_EXCHANGE),
                WitchTalk.visit(monster(1, wallet(9, 0, new Dues(2, 0, 0, 51, 25)), seen(Memo.WITCH_TOTEM_TALK))));
    }

    @Test void aTotemBoughtFromHerSkipsTheQuestionAboutIt() {
        var first = talk(WitchTalk.afterTotemBought(monster(1, wallet(0, 0, new Dues(1, 0, 0, 40, 0)), seen(Memo.WITCH_GUIDE))));
        assertEquals(Optional.of(Memo.WITCH_TOTEM_TALK), first.memo());
        assertEquals(2, first.pages().size(), "The rebate and the exchange, without the question");
        assertEquals(new Payout(Claim.REBATE, 20), first.pages().getFirst().payout().orElseThrow());
        var none = talk(WitchTalk.afterTotemBought(monster(1, BROKE, MerchantRecord.NONE)));
        assertEquals(1, none.pages().size());
        assertTrue(text(none.pages().getFirst()).getFirst().startsWith("我这里只卖"));
        var later = talk(WitchTalk.afterTotemBought(monster(1, wallet(0, 0, new Dues(1, 0, 0, 40, 0)), seen(Memo.WITCH_TOTEM_TALK))));
        assertEquals(new Payout(Claim.REBATE, 20), later.pages().getFirst().payout().orElseThrow(), "Not the first time: 3.5");
        // Not the first time and nothing spent this life (the spending was earlier lives'): the same single page, never
        // her exchange unannounced.
        var laterNone = talk(WitchTalk.afterTotemBought(monster(1, BROKE, seen(Memo.WITCH_TOTEM_TALK))));
        assertEquals(none.pages(), laterNone.pages());
        assertEquals(new Button("好啊，怎么个换法？", new Then.Open(Screen.WITCH_EXCHANGE)), laterNone.pages().getFirst().button());
        assertThrows(IllegalArgumentException.class, () -> WitchTalk.afterTotemBought(monster(0, BROKE, MerchantRecord.NONE)));
    }

    @Test void onlyACampMonsterDealsWithHer() {
        assertThrows(IllegalArgumentException.class,
                () -> WitchTalk.visit(monster(d -> d.role = dev.rushorrot.core.round.ParticipantRole.HUMAN_ACTIVE)));
    }

    // ---- Her guide's words (3.2) ----

    @Test void theGuidesWordsAreTheOwners() {
        var pages = WitchTalk.guide(4, 68).pages();
        assertEquals(List.of(Optional.of(Cue.GIGGLE), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty()),
                pages.stream().map(Page::cue).toList());
        assertEquals(List.of("emmm....", "你怎么寄了，这可是极限模式...", "众所周知，", "MC 的极限模式可没法复活捏...", "（偷笑）"),
                text(pages.get(0)));
        assertEquals(List.of("但是没关系，事情还没结束！", "你可以右键我旁边的几个家伙，  ", "化身成他们，向人类发起猎杀 （冲啊",
                "一旦猎杀成功，你还能变回人类！", "---", "至于我嘛，就在这里卖卖东西啦～",
                "什么，你想化身成我？这可不行啊，那就没人在这里卖东西了（悲..."), text(pages.get(1)));
        assertEquals(List.of("下面有 2 件事我觉得你肯定想知道（敲黑板！）：", "---", "首先，我只收怪物币", "（只有这些东西才对金子感兴趣吧...",
                "而怪物币可以通过对人类造成伤害，或者被人类杀死获得。", "追猎被我悬赏的人，能获得更多怪物币！"), text(pages.get(2)));
        assertEquals(List.of("其次，就算一直没猎杀成功，也别灰心～", "时不时会有没人要的命运图腾流落到我这里", "我自己也用不上，",
                "你在我这里多买点东西，我就送给你，就当交交朋友啦 :)"), text(pages.get(3)));
        assertEquals(List.of("对了，我身边的几个家伙  说，", "你生前可是被悬赏 ★★★★☆ 的高手。",
                "所以，大家给你凑了 68 个怪物币，就当你的启动资金啦~"), text(pages.get(4)));
        assertEquals(List.of("购物愉快 o.O"), text(pages.get(5)));
        for (int i = 0; i < 4; i++) assertEquals(new Button("下一页", MerchantTalk.NEXT), pages.get(i).button());
    }

    @Test void aLowBountysFundIsWordedApart() {
        var page = WitchTalk.guide(2, 32).pages().get(4);
        assertEquals(List.of("对了，", "我身边的几个家伙  看了你生前的表现，", "决定给你凑点钱，就当你的启动资金啦~"), text(page));
        assertEquals(new Payout(Claim.STARTER_FUND, 32), page.payout().orElseThrow());
        assertEquals(3, spans(page).filter(span -> span instanceof Face).count(), "The zombie, the skeleton and the creeper");
        assertTrue(text(WitchTalk.guide(3, 52).pages().get(4)).get(1).contains("高手"), "Three stars are high");
    }

    @Test void theKeywordsWearTheirColoursAndTheirItems() {
        var pages = WitchTalk.guide(4, 68).pages();
        var fourth = pages.get(3);
        assertEquals(Optional.of(Icon.TOTEM), ((Paragraph) fourth.blocks().getFirst()).icon());
        assertTrue(spans(fourth).anyMatch(new Words("在我这里多买点东西", Look.KEY)::equals));
        assertEquals(List.of(new Item(Icon.TOTEM), new Words("命运图腾", Look.GILDED)), following(fourth, Icon.TOTEM));
        // Every coin, emerald and totem named in any of her talks has its item right before it.
        for (var talk : List.of(WitchTalk.guide(4, 68), WitchTalk.fundAgain(1, 8), WitchTalk.totemTalk(0, false),
                WitchTalk.totemTalk(5, false), WitchTalk.rebate(10, 5))) {
            for (var page : talk.pages()) {
                var spans = spans(page).toList();
                for (int i = 0; i < spans.size(); i++) {
                    if (!(spans.get(i) instanceof Words words)) continue;
                    var expected = switch (words.text()) {
                        case "怪物币" -> Icon.MONSTER_COIN;
                        case "绿宝石" -> Icon.EMERALD;
                        case "命运图腾" -> Icon.TOTEM;
                        default -> null;
                    };
                    if (expected == null) {
                        assertFalse(words.text().contains("怪物币") || words.text().contains("绿宝石") || words.text().contains("命运图腾"),
                                "A keyword stands alone: " + words.text());
                        continue;
                    }
                    assertEquals(new Item(expected), spans.get(i - 1), words.text());
                    assertEquals(switch (expected) { case MONSTER_COIN -> Look.COIN; case EMERALD -> Look.EMERALD; case TOTEM -> Look.GILDED; default -> throw new AssertionError(expected); },
                            words.look());
                }
            }
        }
    }

    private static List<Span> following(Page page, Icon icon) {
        var spans = spans(page).toList();
        int at = spans.indexOf(new Item(icon));
        return spans.subList(at, at + 2);
    }
}
