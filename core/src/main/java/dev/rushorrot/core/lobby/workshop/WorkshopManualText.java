package dev.rushorrot.core.lobby.workshop;

import dev.rushorrot.core.lobby.plan.LobbyPlanValidator;
import java.util.List;

/**
 * The workshop manual, opened from the toolbox (design 工坊标记说明 3): a few tips on laying out a camp so players find
 * their way without reading signs. What each marker does is on the marker itself ({@link FunctionGuide}), and what is
 * still missing is on the checklist; this book only says where things go well. 【】 names a function by its display
 * name. A page stays within what one vanilla book page shows, since a written book never scrolls.
 */
public final class WorkshopManualText {
    public static final String TITLE = "工坊手册";
    private WorkshopManualText() {}

    /** One page: a title the platform sets in bold, a blank line, then the body. */
    public record Page(String title, String body) {
        /** The page as plain text, as a book lays it out. */
        public String text() { return title + "\n\n" + body; }
    }

    public static List<Page> pages() {
        return List.of(
                new Page("建营地的窍门",
                        "玩家进营地会落在【中央落点】，走进【集结区】就算准备；变成怪物后去【怪物庭院】。\n\n"
                                + "把【中央落点】放在营地中间，离集结区别太远，新来的人顺着路就能走过去。"),
                new Page("怪物庭院",
                        "选角展位、【女巫商人】、【追猎目标展位】、翻页、宝库和【庭院落点】都放在庭院里，挨得近一点，怪物要在它们之间来回跑。\n\n"
                                + "【寄存柜】放在宝库旁 " + (int) LobbyPlanValidator.LOCKER_REACH + " 格内，开出的装备不想带，顺手就能存进去。"),
                new Page("复生祭坛",
                        "祭坛别放得太偏，顺着主路逛一圈就能看见。\n\n"
                                + "【祭坛落点】放在祭坛跟前：击杀拿到图腾的怪物会被召到这里，不用再从庭院走过去。\n\n"
                                + "怪物复生前要找【流浪商人】买补给，把它放在祭坛旁 " + (int) LobbyPlanValidator.TRADER_REACH + " 格内。"),
                new Page("其他",
                        "【颁奖台】放在中央落点附近、人常走过的显眼处。\n\n"
                                + "【战绩】、档案、【状态牌】、署名可以放在角落。\n\n"
                                + "设施要让人一眼看出是干什么的，别靠告示牌解释。"));
    }
}
