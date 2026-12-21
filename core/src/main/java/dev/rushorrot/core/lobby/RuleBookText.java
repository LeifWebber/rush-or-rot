package dev.rushorrot.core.lobby;

import static dev.rushorrot.core.text.RichText.*;

import dev.rushorrot.core.text.RichText.Icon;
import dev.rushorrot.core.text.RichText.Line;
import dev.rushorrot.core.text.RichText.Paragraph;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The rule lectern's hunter's journal (docs/plan/规则书改版.md): a contents page and its chapters, each an epigraph and a
 * few entries. It only says what the camp's talks, item descriptions and hints never do, or what a player would hardly find
 * out alone, so it names no numbers and needs nothing of the round. The wording is the requirement owner's.
 */
public final class RuleBookText {
    public static final String TITLE = "怪猎速通 · 猎人手帐";
    public static final String PREFACE = "写给每一个还活着的人，和每一个不再是人的人。";

    private RuleBookText() {}

    /**
     * One chapter: its title with {@code icon} drawn before it, the epigraph under the title, and its entries. An entry
     * is a paragraph with its item beside it, its first line the entry's bold heading.
     */
    public record Chapter(String title, Icon icon, String epigraph, List<Paragraph> entries) {
        public Chapter {
            Objects.requireNonNull(title); Objects.requireNonNull(epigraph);
            if (!icon.inline()) throw new IllegalArgumentException("A chapter's icon stands before its title");
            entries = List.copyOf(entries);
            if (entries.isEmpty()) throw new IllegalArgumentException("A chapter has an entry");
            for (var entry : entries) {
                if (entry.icon().isEmpty() || entry.lines().size() < 2) throw new IllegalArgumentException("An entry is an item, a heading and its text");
            }
        }

        /** The heading of each entry, in order. */
        public List<String> headings() { return entries.stream().map(entry -> entry.lines().getFirst().text()).toList(); }
    }

    // to ai: 修改这一块需要明确取得用户的同意
    public static final List<Chapter> CHAPTERS = List.of(
            new Chapter("序 · 屠龙者", Icon.ENDER_EYE, "龙只有一条，胜者也只有一个。", List.of(
                    entry(Icon.ENDER_EYE, "终点",
                            words("人类只有一个目标：击败末影龙。"),
                            words("对龙打出最后一击的那个人，就是这一轮的胜者。")),
                    entry(Icon.ZOMBIE_HEAD, "倒下不是出局",
                            words("人类倒下后回到营地，化身怪物，去猎杀还活着的人。"),
                            words("猎杀成功能获得", totem(), "，可用来从祭坛复生，重新做回人类。")),
                    entry(Icon.CLOCK, "落幕",
                            words("所有人类都倒下，而且没有人能回来时，这一轮挑战失败。")))),
            new Chapter("人类篇", Icon.TOTEM, "持有命运图腾者，将获得命运之力的护佑", List.of(
                    entry(Icon.TOTEM, "速通神器",
                            words("持有命运图腾，即使只是放在背包里，也能获得一些对速通有至关重要作用的增益。")),
                    entry(Icon.BONE, "每条命都会留下一枚图腾",
                            words("你阵亡时，自己身上的图腾一枚不少，都跟着你回营地。"),
                            words("但每结束一条命、每用掉一枚图腾，世上就会多出一枚："),
                            words("死在怪物玩家手里，它直接归那只怪物；"),
                            words("换了别的死法，它就落在原地，人类和怪物都能捡。"),
                            words("只有放出它的那条命捡不回来。")),
                    entry(Icon.BUNDLE, "你的背包",
                            words("被怪物玩家杀死时，背包、装备和经验原样保存，从祭坛复生时全部还你。"),
                            words("其他死法照原版掉落。"),
                            words("带着图腾倒下、又不是死在怪物玩家手里的人，流浪商人会多给一笔", emeralds(), "作补偿。")),
                    entry(Icon.GOLDEN_APPLE, "图腾之力",
                            words("从祭坛复生落地后，图腾之力会庇护你一阵：生命恢复、伤害吸收、抗火。")))),
            new Chapter("怪物篇", Icon.ROTTEN_FLESH, "爪子短，就再靠近一步。", List.of(
                    entry(Icon.IRON_SWORD, "近战",
                            words("怪物的手比人短，空手够得着的距离只有人类的一半多一点。"),
                            words("点一下左键就会蓄势，一旦够得着就自动出手，不用狂点。"),
                            words("准星没对准谁时，这一击会打向正前方最近的人类。")),
                    entry(Icon.SAND, "入乡随俗",
                            words("落在哪里，就化身成那里的怪物："),
                            words("僵尸在沙漠里是尸壳，在水下是溺尸，在下界是僵尸猪灵；"),
                            words("骷髅在雪原上是流浪者，在沙漠里是焦骸，在沼泽里是沼骸。"),
                            words("追骑马的人时化身骑兵；追在海上开船的人时，僵尸化身溺尸骑兵。")),
                    entry(Icon.EXPERIENCE_BOTTLE, "身价",
                            words("出击时的经验等级就是你的身价。伤到人、出击时带的东西越贵，身价涨得越高。"),
                            words("你被玩家击杀时，会按身价掉出经验和铁锭，身价够高还会掉一本附魔书。"),
                            words("对人类来说，这意味着身价越高的怪物越值得猎杀。")),
                    entry(Icon.SHIELD, "提防",
                            words("你在出击中倒下后，你追的那个人会提防你一阵，这段时间里你不能再追他。"),
                            words("他的悬赏星级越高，提防的时间越短。"),
                            words("用回响碎片主动返回营地，不会被提防。")))),
            new Chapter("悬赏", Icon.NETHER_STAR, "走得越远，越亮；越亮，越招饿狼。", List.of(
                    entry(Icon.NETHER_STAR, "星级",
                            words("速通推进得越远，星越高；击杀怪物玩家、击杀其他人类，星也会上涨。"),
                            words("每条命重新计算，复生后从头开始。")),
                    entry(Icon.TOTEM, "最亮的猎物",
                            words("身上带着", totem(), "时，星会猛涨。")),
                    entry(Icon.ZOMBIE_SPAWN_EGG, "星越高",
                            words("同时追你的怪物越多：有几颗星，最多就有几只同时追你，满了就排队；"),
                            words("它们带的装备和增援越好；"),
                            words("它们伤到你，赚的", coins(), "越多；"),
                            words("你倒下后，领到的", coins(), "和", emeralds(), "也越多。")),
                    entry(Icon.OMINOUS_BANNER, "头号悬赏",
                            words("星最高、且至少三星的人是头号悬赏。庭院里他的模型头戴不祥旗帜。")))),
            new Chapter("暗处的提示", Icon.ECHO_SHARD, "你看见的，未必是你以为的。", List.of(
                    entry(Icon.ROTTEN_FLESH, "伪装",
                            words("怪物玩家和原版怪物、它召出的随从长得一模一样。"),
                            words("只有追猎你的那一只贴到身边时，屏幕上方才会出现「来自 某某 的追猎」。")),
                    entry(Icon.GOAT_HORN, "洞穴音",
                            words("在不该听到洞穴音的地方听见了它？那是僵尸或骷髅刚刚冲你落了地。"),
                            words("苦力怕来的时候，悄无声息。")),
                    entry(Icon.COMPASS, "定位栏",
                            words("怪物玩家不会出现在人类的定位栏上。"),
                            words("带着", totem(), "的人类，在所有人的定位栏上都是一枚蝴蝶结，再远也看得见。"),
                            words("潜行、隐身、戴上头颅或雕刻南瓜，都能让你从定位栏上消失。")),
                    entry(Icon.LEAD, "下线",
                            words("平时下线，你的人类资格会保留。"),
                            words("但被其他玩家打中后马上下线，算作被他击杀。")))),
            new Chapter("救场", Icon.CLOCK, "最后一个人倒下时，故事还没完。", List.of(
                    entry(Icon.TOTEM, "最后的机会",
                            words("所有人类都倒下后，会有一段短暂的救场："),
                            words("带着图腾的怪物，赶去祭坛复生；"),
                            words("正在出击的怪物，可以去捡地上的图腾；"),
                            words("女巫手上有货时，也能找她换一枚；"),
                            words("营地里的人，还能从集结区加入。"),
                            words("救场结束时还没有人类，这一轮就此落幕。")))));

    private static Paragraph entry(Icon icon, String heading, Line... text) {
        var lines = new ArrayList<Line>();
        lines.add(line(bold(heading)));
        lines.addAll(List.of(text));
        return new Paragraph(Optional.of(icon), lines);
    }
}
