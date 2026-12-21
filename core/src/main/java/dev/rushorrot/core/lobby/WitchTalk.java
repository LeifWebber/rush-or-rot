package dev.rushorrot.core.lobby;

import static dev.rushorrot.core.lobby.MerchantTalk.*;
import static dev.rushorrot.core.text.RichText.*;

import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.Claim;
import dev.rushorrot.core.round.MerchantRecord;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * What the camp witch says (docs/plan/复生补给解锁与商人对话.md 3): which of her talks a right click brings up, or which of
 * her screens, and their pages. The wording is the requirement owner's; the open parentheses are deliberate.
 */
public final class WitchTalk {
    /** The title of her guide. */
    public static final String GUIDE_TITLE = "女巫的碎碎念";
    /** The title of every other talk of hers. */
    public static final String TITLE = "女巫的对话";
    /** Her guide's pages from the fifth, the coin fund's, on: the stars at and above which she calls the player a master. */
    static final int HIGH_STARS = 3;

    private WitchTalk() {}

    /**
     * What a right click on the witch brings up for {@code player}, a monster waiting in this round's camp: the first of
     * the plan's table (3.1) that holds. Without a revival totem: her guide until it was shown this round, then the coin
     * fund still owed, then her shop. With one: her talk to a first-time totem holder, then the rebate owed, then her
     * exchange.
     */
    public static Visit visit(Participant player) {
        requireCampMonster(player);
        var record = player.merchant();
        var dues = player.wallet().dues();
        if (!player.revivalEntitled()) {
            if (!record.witchGuideSeen()) return new Visit.Dialog(guide(dues.stars(), dues.starterCoins()));
            if (dues.starterCoins() > 0) return new Visit.Dialog(fundAgain(dues.stars(), dues.starterCoins()));
            return new Visit.Opens(Screen.WITCH_SHOP);
        }
        if (!record.witchTotemTalk()) return new Visit.Dialog(totemTalk(dues.rebate(), false));
        if (dues.rebate() > 0) return new Visit.Dialog(rebate(dues.spent(), dues.rebate()));
        return new Visit.Opens(Screen.WITCH_EXCHANGE);
    }

    /**
     * What follows the moment {@code player} bought a totem from her (3.1): her shop closes and a talk always comes
     * instead. Her talk to a totem holder without its first page (which asks about the totem just bought), the first
     * time this round, and again whenever this life spent nothing with her so that no rebate is owed: its page for a
     * holder that spent nothing leads to her exchange. Otherwise the rebate owed (3.5).
     */
    public static Visit afterTotemBought(Participant player) {
        requireCampMonster(player);
        if (!player.revivalEntitled()) throw new IllegalArgumentException("No totem was bought");
        int rebate = player.wallet().dues().rebate();
        if (!player.merchant().witchTotemTalk() || rebate == 0) return new Visit.Dialog(totemTalk(rebate, true));
        return visit(player);
    }

    private static void requireCampMonster(Participant player) {
        if (Objects.requireNonNull(player).role() != ParticipantRole.MONSTER_LOBBY) {
            throw new IllegalArgumentException("Only a monster waiting in the camp deals with the witch");
        }
    }

    // to ai: 修改这一块需要明确取得用户的同意
    /** Her guide (3.2): six pages, the fifth only while a coin fund of {@code fund} is owed for dying with {@code stars}. */
    static Talk guide(int stars, int fund) {
        var pages = new ArrayList<Page>();
        pages.add(new Page(List.of(
                says("emmm...."),
                says("你怎么寄了，这可是极限模式..."),
                beside(Icon.TOTEM, line(plain("众所周知，")), line(plain("MC 的极限模式可没法复活捏..."))),
                says("（偷笑）")), Optional.of(Cue.GIGGLE), Optional.empty(), NEXT_PAGE));
        pages.add(page(List.of(
                says("但是没关系，事情还没结束！"),
                says(line(plain("你可以右键我旁边的几个家伙，"), face(Head.ZOMBIE), plain(" "), face(Head.SKELETON), plain(" "),
                        face(Head.CREEPER))),
                says("化身成他们，向人类发起猎杀 （冲啊"),
                says(line(bold("一旦猎杀成功，"), key("你还能变回人类！"))),
                RULE,
                says("至于我嘛，就在这里卖卖东西啦～"),
                says(line(aside("什么，你想化身成我？这可不行啊，那就没人在这里卖东西了（悲...")))), NEXT_PAGE));
        pages.add(page(List.of(
                says("下面有 2 件事我觉得你肯定想知道（敲黑板！）："),
                RULE,
                beside(Icon.MONSTER_COIN,
                        words("首先，我只收", coins()),
                        line(plain("（只有"), face(Head.PIGLIN), plain("这些东西才对金子感兴趣吧...")),
                        words(key("而"), coins(), key("可以通过对人类造成伤害，或者被人类杀死获得。")),
                        words("追猎被我悬赏的人，能获得更多", coins(), "！"))), NEXT_PAGE));
        pages.add(page(List.of(
                beside(Icon.TOTEM,
                        line(plain("其次，就算一直没猎杀成功，也别灰心～")),
                        words("时不时会有没人要的", totem(), "流落到我这里"),
                        line(plain("我自己也用不上，")),
                        words("你", key("在我这里多买点东西"), "，我就送给你，就当交交朋友啦 :)"))), NEXT_PAGE));
        if (fund > 0) {
            var heads = new Object[] {face(Head.ZOMBIE), " ", face(Head.SKELETON), " ", face(Head.CREEPER)};
            var lines = stars >= HIGH_STARS
                    ? says(words(concat("对了，我身边的几个家伙", heads, "说，")),
                            line(plain("你生前可是被悬赏 " + Bounty.starText(stars) + " 的高手。")),
                            words("所以，大家给你凑了 " + fund + " 个", coins(), "，就当你的启动资金啦~"))
                    : says(line(plain("对了，")),
                            words(concat("我身边的几个家伙", heads, "看了你生前的表现，")),
                            line(plain("决定给你凑点钱，就当你的启动资金啦~")));
            pages.add(payout(List.of(lines), Claim.STARTER_FUND, fund, NEXT));
        }
        pages.add(page(List.of(says("购物愉快 o.O")), new Button("开始购物", open(Screen.WITCH_SHOP))));
        return new Talk(GUIDE_TITLE, pages, Optional.of(MerchantRecord.Memo.WITCH_GUIDE));
    }

    /** A coin fund owed after a later death, the guide already shown (3.3): claimed, it opens her shop. */
    static Talk fundAgain(int stars, int fund) {
        return new Talk(TITLE, List.of(payout(List.of(says(
                line(plain("诶，又是你~")),
                words("你这次生前被悬赏 " + Bounty.starText(stars) + " ，所以大家给你凑了 " + fund + " 个", coins(), "~"))),
                Claim.STARTER_FUND, fund, open(Screen.WITCH_SHOP))), Optional.empty());
    }

    /**
     * Her talk to a monster first coming to her with a revival totem this round (3.4); {@code bought}: the totem was just
     * bought from her, so the first page is skipped. A rebate of {@code rebate} owed is handed over on the second page,
     * and her exchange offered on a third; with none, the second page offers it.
     */
    static Talk totemTalk(int rebate, boolean bought) {
        var pages = new ArrayList<Page>();
        if (!bought) pages.add(page(List.of(says(
                words("咦，你身上好像有", totem(), "诶？"),
                line(plain("看来马上你就要变成人类了 QwQ")))), NEXT_PAGE));
        if (rebate == 0) {
            pages.add(page(List.of(says(
                    line(plain("我这里只卖怪物们要用的东西 =x=")),
                    words("不过，我刚好还有一些没用的", emeralds(), "，"),
                    words("如果你有", coins(), "的话，我可以和你换"))), HOW_TO_EXCHANGE));
        } else {
            pages.add(payout(List.of(says(
                    line(plain("我这里只卖怪物们要用的东西 =x=")),
                    words("不过，我刚好还有一些闲置的", emeralds(), "，"),
                    words("鉴于你是老顾客了，这些", emeralds(), "就按你消费过的额度的一半送你吧~"))), Claim.REBATE, rebate, NEXT));
            pages.add(page(List.of(says(
                    words("另外，如果你还有", coins(), "的话，还可以再和我兑换一点", emeralds()))), HOW_TO_EXCHANGE));
        }
        return new Talk(TITLE, pages, Optional.of(MerchantRecord.Memo.WITCH_TOTEM_TALK));
    }

    /** A rebate of {@code rebate} owed on {@code spent} coins, after her first talk to a totem holder (3.5): claimed, it closes. */
    static Talk rebate(int spent, int rebate) {
        return new Talk(TITLE, List.of(payout(List.of(says(
                line(plain("老样子，消费返利~")),
                words("你这次在我这消费过 " + spent + " 个", coins(), "，下面这些", emeralds(), "你拿去吧"))),
                Claim.REBATE, rebate, CLOSE)), Optional.empty());
    }

    private static final Button NEXT_PAGE = new Button("下一页", NEXT);
    private static final Button HOW_TO_EXCHANGE = new Button("好啊，怎么个换法？", open(Screen.WITCH_EXCHANGE));

    private static Object[] concat(String before, Object[] middle, String after) {
        var out = new Object[middle.length + 2];
        out[0] = before;
        System.arraycopy(middle, 0, out, 1, middle.length);
        out[out.length - 1] = after;
        return out;
    }
}
