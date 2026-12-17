package dev.rushorrot.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.lobby.plan.Stay;
import java.util.List;
import org.junit.jupiter.api.Test;

class RuleBookTextTest {
    private static List<String> pages() { return pages(RulesConfig.defaults()); }
    /** The camp's default shape: pads to stand on. */
    private static List<String> pages(RulesConfig rules) { return RuleBookText.pages(rules, Stay.STAND, Stay.STAND); }

    private static String page(List<String> pages, String title) {
        return pages.stream().filter(page -> page.startsWith(title + "\n")).findFirst().orElse(null);
    }

    @Test void thePactPageAnnouncesTheTotemDrop() {
        assertTrue(page(pages(), "黄昏契约").endsWith("日落后，人类被人类击杀时会掉落 1 个命运图腾。"));
    }

    @Test void theFirstPageTellsWhenAnEndPortalIsRevealed() {
        var first = page(pages(), "怪猎速通");
        assertTrue(first.endsWith("有人类进入末地后，其使用的末地传送门在 60 秒后公布给主世界的人类。"), first);
    }

    @Test void theTotemAndRevivalPagesAreSplit() {
        var hardcore = pages();
        var totem = page(hardcore, "命运图腾");
        assertTrue(totem.contains("人类每阵亡一次、每用掉一个图腾，都会放出 1 个：怪物击杀或逼出的直接归怪物，其余掉在原地，"));
        assertTrue(totem.contains("人类和出击中的怪物都能捡，但放出它的那条命捡不回来。"));
        assertTrue(totem.contains("没有被人击杀或逼出时，掉落会公布坐标"));
        assertFalse(totem.contains("转赠"), "Giving a totem away through a spent life is possible, so the book promises nothing");
        assertTrue(totem.contains("阵亡时自己的图腾不会掉落"));
        var revival = page(hardcore, "复生");
        assertTrue(revival.contains("拿在手上阵亡时原地复生，消耗 1 个"));
        assertTrue(revival.contains("营地祭坛站 4 秒复生，可先用绿宝石在流浪商人处买复生补给"));
        assertTrue(page(hardcore, "受害者头颅").contains("复生时自动带走"), "A hunter learns what the head is for");
        assertTrue(revival.contains("持续 90 秒"), "The blessing is 90 seconds before any longer one is bought");
        var coins = page(hardcore, "怪物币");
        assertTrue(coins.contains("药水出击时自己喝，药水盲盒喝下才揭晓；亡灵喝伤害药水会回血"), "The witch's potions are drunk");
        assertTrue(coins.contains("花掉的怪物币，女巫会按每 2 枚返 1 颗绿宝石"), coins);
        assertFalse(coins.contains("赏金") || coins.contains("女巫改卖"), "No head bounty, and the witch sells no revival supplies");
        var emeralds = page(hardcore, "绿宝石");
        assertEquals(hardcore.indexOf(coins) + 1, hardcore.indexOf(emeralds), "Right after the coin page");
        assertTrue(emeralds.contains("流浪商人") && emeralds.contains("不能丢弃或转赠，复生时清空"), emeralds);
        assertTrue(page(hardcore, "悬赏").contains("阵亡时拿到的启动资金和绿宝石也越多"));
        assertEquals(hardcore.indexOf(totem) + 1, hardcore.indexOf(revival));
        assertFalse(hardcore.stream().anyMatch(page -> page.contains("击杀一名人类获得")), "The old kill reward is gone");
    }

    @Test void theTotemWhereaboutsPageNamesTheMarkersTheBlessingAndTheReturn() {
        var hardcore = pages();
        var page = page(hardcore, "图腾去向与幸运");
        assertTrue(page.contains("定位栏上的金色蝴蝶结是地上的图腾，其他蝴蝶结是带着图腾的人类。"), page);
        assertTrue(page.contains("人类带着图腾时获得幸运，击杀掉落如同抢夺。"), page);
        assertTrue(page.contains("地上的图腾 15 分钟没人捡就回到营地，附近有人时多等一会儿。在女巫处消费满 200 怪物币的怪物可找女巫换。"), page);
        assertEquals(hardcore.indexOf(page(hardcore, "复生")) + 1, hardcore.indexOf(page), "Right after the revival page");
        assertTrue(page(hardcore, "救场").contains("有图腾的怪物可以复生（女巫有货时也能找她换），出击中的怪物可以去捡地上的图腾，也可以从集结区加入。"));

        var rules = RulesConfig.defaults().with("totem.expireMillis", 30_000.0);
        assertTrue(page(pages(rules), "图腾去向与幸运").contains("地上的图腾 30 秒没人捡就回到营地"));
    }

    @Test void theFortressPageTellsTheRevealAndTheTotemsGuide() {
        var hardcore = pages();
        var page = page(hardcore, "下界要塞");
        assertTrue(page.contains("有人类走进一座下界要塞后，它会在 3 分钟后公布，下界的人类都能在定位栏上看到深红色蝴蝶结。"), page);
        assertTrue(page.contains("手持命运图腾时，下界的定位栏改指离你最近、仍有烈焰人刷怪笼的要塞，动作栏显示它的坐标。"), page);
        assertTrue(page.contains("怪物玩家毁不掉要塞的刷怪笼。"), page);
        assertEquals(hardcore.indexOf(page(hardcore, "图腾去向与幸运")) + 1, hardcore.indexOf(page), "Right after the totem whereabouts");
        var rules = RulesConfig.defaults().with("fortress.revealSeconds", 45.0);
        assertTrue(page(pages(rules), "下界要塞").contains("它会在 45 秒后公布"));
    }

    @Test void diggingPageReadsTheRoundsCap() {
        var hardcore = pages();
        var dig = page(hardcore, "挖掘");
        assertTrue(dig.contains("按住左键挖掘") && dig.contains("一次挖开 1×2"), dig);
        assertTrue(dig.contains("跟人类空手挖一样快") && dig.contains("拿着什么都一样"), dig);
        assertTrue(dig.contains("石头、泥土、下界岩这类天然方块最长 7.5 秒") && dig.contains("不掉落"), dig);
        assertTrue(dig.contains("门、装着东西的方块、矿石和黑曜石这类太硬的方块挖不动"), dig);
        assertTrue(dig.contains("苦力怕挖不动，但爆炸能炸开方块"), dig);
        assertTrue(page(hardcore, "破壁出击").contains("墙后、屋顶上，或者藏进旁边的石头里，挖开一格就到人类身边"));
        assertTrue(page(hardcore, "角色").contains("能敲开木门（约 12 秒）") && !page(hardcore, "角色").contains("空手敲开")
                        && !page(hardcore, "角色").contains("难度"),
                page(hardcore, "角色"));
        var rules = RulesConfig.defaults().with("monster.digMillis", 3_000.0);
        assertTrue(page(pages(rules), "挖掘").contains("最长 3 秒"));
    }

    @Test void entryPageNamesTheLateShelterAndRevivalPageTheBlessing() {
        var hardcore = page(pages(), "开局与加入");
        assertTrue(hardcore.contains("落地后 5 分钟内怪物无法追猎你，离线不计时。"), hardcore);
        assertFalse(hardcore.contains("出生保护"));
        assertTrue(page(pages(), "复生").contains("图腾之力庇护"));
    }

    @Test void leavingMidFightCountsAsDeath() {
        assertTrue(page(pages(), "离线与救场").contains("人类离线时保留资格，但被玩家打中后 5 秒内断线算作阵亡。"));
    }

    @Test void deathByAMonsterKeepsBelongingsAndTheStarsSetLocksAndSlots() {
        var hardcore = pages();
        assertTrue(page(hardcore, "阵亡").contains("被怪物玩家杀死时，身上的东西和经验都不掉落"));
        var wary = page(hardcore, "提防与满员");
        assertTrue(wary.contains("只有这次追的人类会提防它") && wary.contains("一星 120 秒，五星 30 秒") && wary.contains("几人合打按最高星算") && wary.contains("返回营地不算") && wary.contains("满员时排队"), wary);
        assertFalse(page(hardcore, "悬赏").contains("被怪物从营地追猎"), "Being hunted no longer scores");
        assertTrue(page(hardcore, "悬赏").contains("击杀其他人类按对方星级加分"), "A human's kill of another scores too");
        assertTrue(page(hardcore, "悬赏").contains("身上有命运图腾时，悬赏威胁值上升"), "docs/plan/命运图腾与下界要塞.md 2");
    }

    @Test void theHuntPageTellsBothSidesAboutTheLandingOmen() {
        assertTrue(page(pages(), "追猎").contains("僵尸和骷髅落地时，目标会听到一声洞穴音；苦力怕悄无声息"));
    }

    @Test void theAvatarPageFollowsTheRoles() {
        var hardcore = pages();
        var avatar = page(hardcore, "化身");
        assertNotNull(avatar);
        assertTrue(avatar.contains("出击、循迹落在哪里就化身当地怪物") && avatar.contains("下界是僵尸猪灵") && avatar.contains("沼泽是沼骸"), avatar);
        assertTrue(avatar.contains("僵尸猪灵不怕火和熔岩") && avatar.contains("落到下界以外就变回僵尸") && avatar.contains("附近的都会围上来"), avatar);
        assertEquals(hardcore.indexOf(page(hardcore, "角色")) + 1, hardcore.indexOf(avatar), "Right after the roles page");
    }

    @Test void theCompassHasItsOwnPageWithTheRoundsChannelAndRest() {
        var compass = page(pages(), "追迹罗盘");
        assertTrue(compass.contains("边走边引导 5 秒") && compass.contains("冷却 10 秒"), compass);
    }

    @Test void creepersGetTheirOwnUnlockPageWithTheRoundsPrice() {
        var custom = RulesConfig.defaults().with("coin.creeperUnlock", (double) Integer.MAX_VALUE);
        var paidPage = page(pages(custom), "苦力怕解锁");
        assertTrue(paidPage.contains("付 " + Integer.MAX_VALUE + " 怪物币解锁"));
        assertTrue(paidPage.contains("只追三星以上的人类"));
        assertTrue(wrappedLines(paidPage) <= 14);
        assertTrue(page(pages(custom), "角色").endsWith("\n\n苦力怕按住引爆器（打火石）引爆，也能用它点燃原版苦力怕。"));
    }

    @Test void theWorthPageNamesInvestmentAndSpoils() {
        var worth = page(pages(RulesConfig.defaults()), "身价");
        assertEquals("身价\n\n出击时的经验等级就是身价：从 10 级起，出击带上的怪物币开销和伤害人类都会让它上涨，最高 30 级。\n\n"
                + "被玩家击杀时掉出经验和铁锭；满 15 级再掉一本附魔书。", worth);
        assertTrue(wrappedLines(worth) <= 14, wrappedLines(worth) + " lines: " + worth);
    }

    @Test void everyPageFitsTheFourteenLinesABookShows() {
        // A written book never scrolls: BookViewScreen shows 14 lines of 114 pixels and clips the rest.
        for (var page : pages()) assertTrue(wrappedLines(page) <= 14, wrappedLines(page) + " lines: " + page);
    }

    @Test void theWrapModelBreaksAtTheLastSpaceLikeTheVanillaSplitter() {
        // 12 wide glyphs fill a line; a space earlier on the line takes the break, so " 5 " costs this paragraph a line.
        assertEquals(1, wrappedLines("一二三四五六七八九十一二"));
        assertEquals(2, wrappedLines("一二三四五六七八九十一二三"));
        assertEquals(4, wrappedLines("出击后右键回响碎片，原地不动 5 秒返回营地，物资暂存到下次。"));
    }

    private static int wrappedLines(String page) { return BookLayout.wrappedLines(page); }

    @Test void theJoinAndRevivalPagesAreWordedForHowTheCampBuiltItsAssemblyAndAltar() {
        var rules = RulesConfig.defaults();
        var stood = RuleBookText.pages(rules, Stay.STAND, Stay.STAND);
        assertTrue(page(stood, "开局与加入").contains("在集结区站 4 秒可以空手中途加入"));
        assertTrue(page(stood, "复生").contains("可在营地祭坛站 4 秒复生"));
        var lain = RuleBookText.pages(rules, Stay.LIE, Stay.LIE);
        assertTrue(page(lain, "开局与加入").contains("躺上集结区的床 4 秒可以空手中途加入"));
        assertTrue(page(lain, "复生").contains("可躺上营地祭坛的床 4 秒复生"));
        var sat = RuleBookText.pages(rules, Stay.SIT, Stay.SIT);
        assertTrue(page(sat, "开局与加入").contains("坐上集结区的席位 4 秒可以空手中途加入"));
        assertTrue(page(sat, "复生").contains("可坐上营地祭坛的席位 4 秒复生"));
        var mixed = RuleBookText.pages(rules, Stay.ANY, Stay.ANY);
        assertTrue(page(mixed, "开局与加入").contains("在集结区待满 4 秒可以空手中途加入"));
        assertTrue(page(mixed, "复生").contains("可在营地祭坛待满 4 秒复生"));
        var apart = RuleBookText.pages(rules, Stay.STAND, Stay.LIE);
        assertTrue(page(apart, "开局与加入").contains("在集结区站 4 秒") && page(apart, "复生").contains("可躺上营地祭坛的床 4 秒复生"),
                "The two follow their own plans");
    }
}
