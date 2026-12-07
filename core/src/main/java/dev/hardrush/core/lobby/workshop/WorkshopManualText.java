package dev.hardrush.core.lobby.workshop;

import java.util.List;

/**
 * The workshop manual, opened from the toolbox (design 工坊标记说明 3): how the camp works, area by area, so a builder
 * sees which markers belong together and why. A single marker's details are on the marker itself ({@link FunctionGuide});
 * this book is the story connecting them. A page stays within what one vanilla book page shows, since a written book
 * never scrolls.
 */
public final class WorkshopManualText {
    public static final String TITLE = "工坊手册";
    private WorkshopManualText() {}

    public static List<String> pages() {
        return List.of(
                "工坊手册\n\n大厅里的设施都靠标记绑定：从工具箱领标记放下，或者拿绑定杖右键方块、实体。\n\n"
                        + "手里拿着标记时，动作栏会说它是做什么的；在背包里悬停可以看完整说明。右键放好的标记也能查看。",
                "检查与发布\n\n快捷栏第 7 格是验收清单，右键查看还缺什么、哪里不对。\n\n"
                        + "步行预览可以检查走位、跳跃和门；设施要装进正式大厅才会响应。\n\n后面几页按区域讲营地是怎么运转的。",
                "人类入场\n\n玩家进营地时落在【中央落点】。\n\n开局前人类走进【集结区】即准备，走出即取消；"
                        + "挑战开始后，在集结区站一会儿可以中途加入。\n\n中央落点不能放在集结区里，否则一落地就误准备。",
                "怪物庭院（一）\n\n极限挑战中阵亡的人类变成怪物，出现在【庭院落点】。\n\n"
                        + "怪物在角色展位选僵尸、骷髅或苦力怕，找【女巫商人】买增强，用钥匙开【试炼宝库】。",
                "怪物庭院（二）\n\n每个人类在【追猎目标展位】上有一个模型，怪物右键模型出击追猎；人多时用【上一页】【下一页】翻看。\n\n"
                        + "怪物要站在【怪物庭院】里才能追猎，所以展位要放在庭院里或离它 3 格内，庭院落点也放在庭院里。",
                "复生祭坛\n\n怪物击杀换得复生图腾后，被召到【祭坛落点】，没有祭坛落点就回庭院落点。\n\n"
                        + "带着图腾站上【复生祭坛】几秒就能重返人间。挑战进行时，【祭坛光柱】的遮光玻璃换成黄玻璃，信标光柱亮起。",
                "告示\n\n【规则】【战绩】是右键触发的设施，可以绑在讲台、雕像或点击范围上；不放时安装会补临时讲台。\n\n"
                        + "【状态牌】是告示牌或文字展示实体，模组写入营地现在的阶段和模式。",
                "荣誉与档案（可选）\n\n【颁奖台】站着现任冠军。\n\n【档案展位】默认展示最快通关榜；【档案上一轮】【档案下一轮】【档案目录】换成某一轮的成绩，"
                        + "【档案标题牌】说明正在展示什么。",
                "署名（可选）\n\n【署名牌】写入大厅名、版本和作者。\n\n【作者展位】【共同作者展位】站着署名里的作者本人，按署名顺序排。\n\n"
                        + "署名在工具箱的“大厅信息”里填写。");
    }
}
