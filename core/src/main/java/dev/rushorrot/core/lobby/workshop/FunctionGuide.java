package dev.rushorrot.core.lobby.workshop;

import static dev.rushorrot.core.lobby.plan.LobbyFunction.*;

import dev.rushorrot.core.lobby.plan.Binding;
import dev.rushorrot.core.lobby.plan.CreditStands;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.LobbyPlanValidator;
import dev.rushorrot.core.lobby.plan.MarkerSpec;
import dev.rushorrot.core.lobby.plan.MarkerTags;
import dev.rushorrot.core.lobby.plan.ZoneShape;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * What the workshop tells a builder about each lobby function (design 工坊标记说明): what it is in a round, what it
 * asks of the rest of the lobby, how many it takes and how its marker is placed. Marker items, the toolbox, the
 * wand's menus, a right-clicked marker and the held-item hint all read it here, so they never disagree.
 *
 * <p>Every text is plain: no markup, at most {@link #LINE} characters a line, so it reads the same in a menu's gray
 * lore, an item's description and the action bar.
 */
public final class FunctionGuide {
    /** The widest a line may be, in characters, to keep tooltips narrow. */
    public static final int LINE = 26;

    private FunctionGuide() {}

    /**
     * The toolbox's categories: the lobby's areas as a player meets them, so the markers that work together sit on
     * one page (the courtyard, its landing and its booths). Every function belongs to exactly one.
     */
    public enum Group {
        ENTRY("人类入场", "人类进营地、准备开局的地方", List.of(ASSEMBLY, LANDING_CENTRAL)),
        COURTYARD("怪物庭院", "怪物待命、选角色、发起追猎的地方",
                List.of(LobbyFunction.COURTYARD, LANDING_MONSTER, DISPLAY_SLOT, PAGE_PREV, PAGE_NEXT,
                        ROLE_ZOMBIE, ROLE_SKELETON, ROLE_CREEPER, MERCHANT, VAULT, OMINOUS_VAULT, LOCKER)),
        ALTAR("复生祭坛", "怪物带着命运图腾重返人间的地方", List.of(ALTAR_PAD, LANDING_ALTAR, ALTAR_LIGHT, TRADER)),
        NOTICES("告示", "规则、战绩和营地状态", List.of(RULES, HISTORY, STATUS)),
        HONOURS("荣誉与档案", "冠军和历届成绩", List.of(PODIUM, ARCHIVE_SLOT, ARCHIVE_PREV, ARCHIVE_NEXT, ARCHIVE_INDEX, ARCHIVE_TITLE)),
        CREDITS("署名与人物", "大厅和模组的作者，以及营地里的人物", List.of(LobbyFunction.CREDITS, AUTHOR_SLOT, COAUTHOR_SLOT, MOD_AUTHOR_SLOT, FIGURE_SLOT));

        public final String label, summary;
        public final List<LobbyFunction> functions;

        Group(String label, String summary, List<LobbyFunction> functions) {
            this.label = label; this.summary = summary; this.functions = functions;
        }

        public static Group of(LobbyFunction function) {
            return Arrays.stream(values()).filter(g -> g.functions.contains(function)).findFirst().orElseThrow();
        }
    }

    /** One sentence: what the function is in a round. Also the marker's held-item hint and its description's first line. */
    public static String purpose(LobbyFunction function) {
        return switch (function) {
            case ASSEMBLY -> "开局前人类走进来即准备，走出即取消";
            case LANDING_CENTRAL -> "刚进营地、比赛结束回营的玩家落在这里";
            case COURTYARD -> "阵亡变成怪物的玩家在这里待命、发起追猎";
            case LANDING_MONSTER -> "怪物回到营地时出现在这里";
            case DISPLAY_SLOT -> "每个人类的模型站一格，怪物右键模型追猎";
            case PAGE_PREV -> "怪物右键翻看上一页人类模型";
            case PAGE_NEXT -> "怪物右键翻看下一页人类模型";
            case ROLE_ZOMBIE -> "怪物右键选择化身僵尸";
            case ROLE_SKELETON -> "怪物右键选择化身骷髅";
            case ROLE_CREEPER -> "怪物右键选择化身苦力怕";
            case MERCHANT -> "怪物右键女巫，用怪物币买出击增强";
            case TRADER -> "怪物右键流浪商人，用绿宝石换复生补给";
            case VAULT -> "怪物手持试炼钥匙右键，开出一件装备";
            case OMINOUS_VAULT -> "怪物手持不祥试炼钥匙右键，开出一件装备";
            case LOCKER -> "怪物把这次不想带的宝库装备、出击物资和钥匙存进去";
            case ALTAR_PAD -> "带着命运图腾的怪物站上去几秒，重返人间";
            case LANDING_ALTAR -> "击杀换得命运图腾的怪物被召到这里";
            case ALTAR_LIGHT -> "挑战进行时换成黄玻璃，信标光柱亮起";
            case RULES -> "右键打开规则书";
            case HISTORY -> "右键查看历届战绩、领取战报";
            case STATUS -> "模组写入营地状态：当前阶段和模式";
            case PODIUM -> "现任冠军的模型站在这里";
            case ARCHIVE_SLOT -> "档案区的人像站在这里，默认是最快通关榜";
            case ARCHIVE_PREV -> "右键让档案区翻到上一轮";
            case ARCHIVE_NEXT -> "右键让档案区翻到下一轮";
            case ARCHIVE_INDEX -> "右键打开历届轮次，选一轮放上档案区";
            case ARCHIVE_TITLE -> "模组写入档案区正在展示什么";
            case CREDITS -> "模组写入大厅名、版本和作者署名";
            case AUTHOR_SLOT -> "本大厅的作者本人站在这里";
            case COAUTHOR_SLOT -> "本大厅的共同作者本人站在这里";
            case MOD_AUTHOR_SLOT -> "怪猎速通的模组作者 " + CreditStands.MOD_AUTHOR.name() + " 站在这里";
            case FIGURE_SLOT -> "你指定的玩家站在这里，右键看他的说明";
        };
    }

    /** What the function asks of the rest of the lobby, or what is easy to get wrong; at most two lines. */
    public static List<String> tips(LobbyFunction function) {
        return switch (function) {
            case ASSEMBLY -> List.of("挑战中站在里面一会儿，可以中途加入", "床、坐垫、船也能用绑定杖绑成席位");
            case LANDING_CENTRAL -> List.of("玩家正好落在这一格，不会散开", "轮流使用，免得多人同时传送时叠在一起");
            case COURTYARD -> List.of("追猎目标展位要在庭院里，或离庭院 3 格内", "怪物出发前走出庭院，追猎会取消");
            case LANDING_MONSTER -> List.of("放在【怪物庭院】里，怪物正好落在这一格", "轮流使用，免得多人同时传送时叠在一起");
            case DISPLAY_SLOT -> List.of("要在【怪物庭院】里，或离庭院 3 格内", "从低到高、从北到南、从西到东排");
            case PAGE_PREV, PAGE_NEXT -> List.of("只对自己生效；人类比展位多时才用得上");
            case ROLE_CREEPER -> List.of("挑战中要先花怪物币解锁");
            case VAULT, OMINOUS_VAULT -> List.of("只有僵尸和骷髅能开，钥匙向女巫购买");
            case LOCKER -> List.of("建议放在宝库旁 " + (int) LobbyPlanValidator.LOCKER_REACH + " 格内");
            case TRADER -> List.of("放在复生祭坛旁，" + (int) LobbyPlanValidator.TRADER_REACH + " 格以内");
            case ALTAR_PAD -> List.of("床、坐垫、船也能用绑定杖绑成席位", "不能和【集结区】重叠");
            case LANDING_ALTAR -> List.of("放在祭坛跟前 8 格内，别压在祭坛上", "轮流使用，免得多人同时传送时叠在一起");
            case ALTAR_LIGHT -> List.of("放在信标正上方的遮光玻璃上");
            case STATUS, ARCHIVE_TITLE, CREDITS -> List.of("告示牌或文字展示实体都可以");
            case PODIUM -> List.of("还没有冠军时站着一枚龙蛋");
            case ARCHIVE_SLOT -> List.of("潜行右键标记，可以指定第 1–5 名站哪里");
            case ARCHIVE_PREV, ARCHIVE_NEXT, ARCHIVE_INDEX -> List.of("全营地看到的是同一轮");
            case AUTHOR_SLOT, COAUTHOR_SLOT -> List.of("按署名顺序依次站人，多出的展位空着", "潜行右键标记，设置姿势、看人方式和装备");
            case MOD_AUTHOR_SLOT -> List.of("和大厅署名无关，每个展位都站着模组作者");
            case FIGURE_SLOT -> List.of("潜行右键标记，设置站谁、姿势和说明页面", "发布后认准这位玩家，改名也不会换人");
            case ROLE_ZOMBIE, ROLE_SKELETON, MERCHANT, RULES, HISTORY -> List.of();
        };
    }

    /** Whether the lobby needs the function and how many, from {@link LobbyFunction}'s own rules. */
    public static String count(LobbyFunction function) {
        boolean bounded = function.max() != Integer.MAX_VALUE;
        if (!function.required()) return bounded ? "可选 · 最多 " + function.max() + " 个" : "可选";
        return switch (function.fallback()) {
            case NONE -> "必需 · " + (bounded ? function.min() + "–" + function.max() + " 个" : "至少 " + function.min() + " 个");
            case LECTERN -> "必需 · 不放时安装会补一个临时讲台";
            case SIGN -> "必需 · 不放时安装会补一个临时告示牌";
            case MODEL -> "必需 · 不放时安装会补一个临时模型";
            case VAULT -> "必需 · 不放时安装会补一个临时宝库";
            case ENDER_CHEST -> "必需 · 不放时安装会在宝库旁补一个临时寄存柜";
            case ALTAR_MODEL -> "必需 · 不放时安装会在祭坛旁补一个临时模型";
        };
    }

    /** How the marker {@code spec} is placed. */
    public static List<String> placement(MarkerSpec spec) {
        return switch (spec.binding()) {
            case ZONE -> spec.shape() == ZoneShape.FLOOD
                    ? List.of("放在地板上：同一层相连的同材质方块都算", "手持方块右键标记可加入更多材质")
                    : List.of("以标记为底面中心的方框，默认 5×3×5", "空手右键标记调整大小", "手持方块右键标记：只算方框里这些材质");
            case POINT -> List.of("放在要站人的地方，朝向就是面朝的方向", BETWEEN_BLOCKS);
            case MODEL -> List.of("放在模型要站的地方，模组在这里显示模型", BETWEEN_BLOCKS);
            case CLICK -> List.of("放在方块上：右键那个方块触发", "也可以用绑定杖直接点方块或实体");
            case BLOCK -> List.of("放在指定类型的方块上");
            case TEXT -> List.of("放在告示牌上，模组把文字写进去");
            case SEAT -> List.of("放在床上：躺上这张床就算在场", "坐垫、船和矿车用绑定杖直接点它们");
        };
    }
    /** Point and model markers follow the click to an edge or corner of the block's top. */
    static final String BETWEEN_BLOCKS = "点方块顶面靠边或靠角，会放在两格或四格中间";

    /**
     * A marker item's whole description, which its toolbox button shows too: the purpose, the tips, how many, then
     * after a blank line how to place it.
     */
    public static List<String> lore(MarkerSpec spec) {
        var f = spec.function();
        var lines = new ArrayList<String>();
        lines.add(purpose(f));
        for (var tip : tips(f)) lines.add("· " + tip);
        lines.add(count(f));
        lines.add("");
        lines.addAll(placement(spec));
        return List.copyOf(lines);
    }

    /** The name of a binding form: {@code 连片区域} and {@code 方框区域} for zones, else the binding's name. */
    public static String formName(MarkerSpec spec) {
        if (spec.binding() != Binding.ZONE) return MarkerTags.bindingName(spec.binding());
        return spec.shape() == ZoneShape.FLOOD ? "连片区域" : "方框区域";
    }

    /**
     * Every marker the toolbox hands out for {@code function}, one per form: its bindings in {@link Binding} order, a
     * zone as both shapes ({@link #newZone}).
     */
    public static List<MarkerSpec> forms(LobbyFunction function) {
        var out = new ArrayList<MarkerSpec>();
        for (var binding : Binding.values()) {
            if (!function.bindings().contains(binding)) continue;
            if (binding == Binding.ZONE) { out.add(newZone(function, ZoneShape.FLOOD)); out.add(newZone(function, ZoneShape.BOX)); }
            else out.add(MarkerSpec.simple(function, binding));
        }
        return List.copyOf(out);
    }

    /** A fresh zone marker of {@code shape}, as the toolbox hands it out: no materials, a box 5×3×5. */
    public static MarkerSpec newZone(LobbyFunction function, ZoneShape shape) {
        return shape == ZoneShape.FLOOD ? MarkerSpec.flood(function, Set.of()) : MarkerSpec.box(function, 2, 2, 2);
    }

    /**
     * The form a marker's name carries ({@link #formName}), or nothing for a function with a single form: {@code 席位}
     * tells the assembly's seat from its zones, while {@code 【规则】点击} would only add noise.
     */
    public static String formLabel(MarkerSpec spec) {
        return forms(spec.function()).size() > 1 ? formName(spec) : "";
    }
}
