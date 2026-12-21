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
 * What the wandering trader says (docs/plan/复生补给解锁与商人对话.md 5): which of his talks a right click brings up, or his
 * shelf, and their pages. The wording is the requirement owner's; the open parenthesis is deliberate.
 */
public final class TraderTalk {
    /** The title of his guide. */
    public static final String GUIDE_TITLE = "流浪商人的碎碎念";
    /** The title of his other talk. */
    public static final String TITLE = "流浪商人的对话";
    /** The stars at and above which his welcome praises the player. */
    static final int HIGH_STARS = 3;

    private TraderTalk() {}

    /**
     * What a right click on the wandering trader brings up for {@code player}, a monster waiting in this round's camp
     * (5.1): his guide the first time this round, then the emeralds still owed for a death, then his shelf.
     */
    public static Visit visit(Participant player) {
        if (Objects.requireNonNull(player).role() != ParticipantRole.MONSTER_LOBBY) {
            throw new IllegalArgumentException("Only a monster waiting in the camp deals with the wandering trader");
        }
        var dues = player.wallet().dues();
        if (!player.merchant().traderGuideSeen()) return new Visit.Dialog(guide(dues.stars(), dues.starterEmeralds()));
        if (dues.starterEmeralds() > 0) {
            return new Visit.Dialog(emeraldsAgain(dues.stars(), dues.starterEmeralds(), player.revivalEntitled()));
        }
        return new Visit.Opens(Screen.TRADER_SHELF);
    }

    // to ai: 修改这一块需要明确取得用户的同意
    /** His guide (5.2): three pages, the second only while {@code emeralds} are owed for dying with {@code stars}. */
    static Talk guide(int stars, int emeralds) {
        var pages = new ArrayList<Page>();
        pages.add(page(List.of(says(
                "咳咳...",
                "你好啊，如你所见，我是流浪商人",
                "（不要问我为什么身边没有羊驼，要问就问这个模组的作者 o.O")), new Button("下一页", NEXT)));
        if (emeralds > 0) {
            var lines = stars >= HIGH_STARS
                    ? says(line(plain("我认识你，你生前可是被悬赏 " + Bounty.starText(stars) + " 的人")),
                            line(plain("很厉害嘛...")),
                            words("这些", emeralds(), "就当见面礼了"))
                    : says(line(plain("我认识你，你生前被悬赏了 " + Bounty.starText(stars))),
                            line(plain("挺不容易嘛...")),
                            words("这些", emeralds(), "就当见面礼了"));
            pages.add(payout(List.of(lines), Claim.DEATH_EMERALDS, emeralds, NEXT));
        }
        pages.add(page(List.of(says(
                line(plain("我嘛，当然就是卖卖东西的")),
                words("不过和怪物庭院里的", coinLook("女巫"), "不同，"),
                words("我只收", emeralds(), "，"),
                words("而且卖的都是你", bold("复生成人类后要用的东西")))), new Button("开始购物", open(Screen.TRADER_SHELF))));
        return new Talk(GUIDE_TITLE, pages, Optional.of(MerchantRecord.Memo.TRADER_GUIDE));
    }

    /**
     * Emeralds owed after a later death, his guide already shown (5.3): claimed, it opens his shelf to a totem holder and
     * closes for anyone else, who has nothing to buy there yet.
     */
    static Talk emeraldsAgain(int stars, int emeralds, boolean totem) {
        return new Talk(TITLE, List.of(payout(List.of(says(
                line(plain("嗨哟，是你啊...")),
                line(plain("看你刚刚玩的时候被悬赏了 " + Bounty.starText(stars))),
                words("这些", emeralds(), "给你，就当鼓励啦"))),
                Claim.DEATH_EMERALDS, emeralds, totem ? open(Screen.TRADER_SHELF) : CLOSE)), Optional.empty());
    }
}
