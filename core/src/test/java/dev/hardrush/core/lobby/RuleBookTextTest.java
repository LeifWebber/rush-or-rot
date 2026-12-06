package dev.hardrush.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.config.GameMode;
import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.lobby.plan.Stay;
import java.util.List;
import org.junit.jupiter.api.Test;

class RuleBookTextTest {
    private static List<String> pages(GameMode mode) { return pages(RulesConfig.defaults().withMode(mode)); }
    /** The camp's default shape: pads to stand on. */
    private static List<String> pages(RulesConfig rules) { return RuleBookText.pages(rules, Stay.STAND, Stay.STAND); }

    private static String page(List<String> pages, String title) {
        return pages.stream().filter(page -> page.startsWith(title + "\n")).findFirst().orElse(null);
    }

    @Test void hardcorePactPageAnnouncesTheTotemDropAndNormalDoesNot() {
        assertTrue(page(pages(GameMode.HARDCORE), "黄昏契约").endsWith("日落后，人类被人类击杀时会掉落 1 个复生图腾。"));
        assertFalse(page(pages(GameMode.NORMAL), "黄昏契约").contains("复生图腾"));
    }

    @Test void hardcoreSplitsTheTotemAndRevivalPages() {
        var hardcore = pages(GameMode.HARDCORE);
        var totem = page(hardcore, "复生图腾");
        assertTrue(totem.contains("人类每阵亡一次、每用掉一个图腾，都会放出 1 个：怪物击杀或逼出的直接归怪物，其余掉在原地，"));
        assertTrue(totem.contains("人类和出击中的怪物都能捡，但放出它的那条命捡不回来。"));
        assertTrue(totem.contains("没有被人击杀或逼出时，掉落会公布坐标"));
        assertFalse(totem.contains("转赠"), "Giving a totem away through a spent life is possible, so the book promises nothing");
        assertTrue(totem.contains("阵亡时自己的图腾不会掉落"));
        var revival = page(hardcore, "复生");
        assertTrue(revival.contains("拿在手上阵亡时原地复生，消耗 1 个"));
        assertTrue(revival.contains("营地祭坛站 4 秒复生，可先用怪物币在女巫处买复生补给"));
        assertTrue(page(hardcore, "受害者头颅").contains("复生时自动带走"), "A hunter learns what the head is for");
        assertTrue(revival.contains("持续 90 秒"), "The blessing is 90 seconds before any longer one is bought");
        var coins = page(hardcore, "怪物币");
        assertTrue(coins.contains("药水出击时自己喝，药水盲盒喝下才揭晓；亡灵喝伤害药水会回血"), "The witch's potions are drunk");
        assertEquals(hardcore.indexOf(totem) + 1, hardcore.indexOf(revival));
        assertFalse(hardcore.stream().anyMatch(page -> page.contains("击杀一名人类获得")), "The old kill reward is gone");
        var normal = pages(GameMode.NORMAL);
        assertNull(page(normal, "复生图腾"));
        assertNull(page(normal, "复生"));
        assertNull(page(normal, "受害者头颅"));
    }

    @Test void theTotemWhereaboutsPageNamesTheMarkersTheBlessingAndTheReturnOnlyWithCoins() {
        var hardcore = pages(GameMode.HARDCORE);
        var page = page(hardcore, "图腾去向与幸运");
        assertTrue(page.contains("定位栏上的金色蝴蝶结是地上的图腾，其他蝴蝶结是带着图腾的人类。"), page);
        assertTrue(page.contains("人类带着图腾时获得幸运，击杀掉落如同抢夺。"), page);
        assertTrue(page.contains("地上的图腾 15 分钟没人捡就回到营地，附近有人时多等一会儿。累计消费满 250 币的怪物可以找女巫换。"), page);
        assertEquals(hardcore.indexOf(page(hardcore, "复生")) + 1, hardcore.indexOf(page), "Right after the revival page");
        assertTrue(page(hardcore, "救场").contains("有图腾的怪物可以复生（女巫有货时也能找她换），出击中的怪物可以去捡地上的图腾，也可以从集结区加入。"));

        var values = new java.util.TreeMap<>(RulesConfig.defaults().combatValues());
        values.put("totem.expireMillis", 30_000.0);
        var rules = RulesConfig.defaults();
        rules = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(), rules.generationRule(),
                values, rules.startCountdownMillis(), rules.successCelebrationMillis(), rules.failureDisplayMillis());
        assertTrue(page(pages(rules), "图腾去向与幸运").contains("地上的图腾 30 秒没人捡就回到营地"));

        values = new java.util.TreeMap<>(RulesConfig.defaults().combatValues());
        values.keySet().removeIf(key -> key.startsWith(dev.hardrush.core.round.MonsterCoins.STARTER));
        var noCoins = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(),
                rules.generationRule(), values, rules.startCountdownMillis(), rules.successCelebrationMillis(), rules.failureDisplayMillis());
        assertFalse(dev.hardrush.core.round.MonsterCoins.enabled(noCoins));
        var withoutCoins = page(pages(noCoins), "图腾去向与幸运");
        assertFalse(withoutCoins.contains("营地") || withoutCoins.contains("女巫"), withoutCoins);
        assertFalse(page(pages(noCoins), "救场").contains("女巫"));
        assertNull(page(pages(GameMode.NORMAL), "图腾去向与幸运"));
    }

    @Test void diggingPageReadsTheRoundsCapAndOnlyHardcoreHuntsHaveIt() {
        var hardcore = pages(GameMode.HARDCORE);
        var dig = page(hardcore, "挖掘");
        assertTrue(dig.contains("按住左键挖掘") && dig.contains("一次挖开 1×2"), dig);
        assertTrue(dig.contains("跟人类空手挖一样快") && dig.contains("拿着什么都一样"), dig);
        assertTrue(dig.contains("石头、泥土、下界岩这类天然方块最长 7.5 秒") && dig.contains("不掉落"), dig);
        assertTrue(dig.contains("门、装着东西的方块、矿石和黑曜石这类太硬的方块挖不动"), dig);
        assertTrue(dig.contains("苦力怕挖不动，但爆炸能炸开方块"), dig);
        assertTrue(page(hardcore, "破壁出击").contains("墙后、屋顶上，或者藏进旁边的石头里，挖开一格就到人类身边"));
        assertTrue(page(hardcore, "角色").contains("困难难度下能敲开木门") && !page(hardcore, "角色").contains("空手敲开"),
                page(hardcore, "角色"));
        var values = new java.util.TreeMap<>(RulesConfig.defaults().combatValues());
        values.put("monster.digMillis", 3_000.0);
        var rules = RulesConfig.defaults();
        rules = new RulesConfig(rules.schemaVersion(), rules.mode(), rules.minecraftVersion(), rules.difficulty(), rules.generationRule(),
                values, rules.startCountdownMillis(), rules.successCelebrationMillis(), rules.failureDisplayMillis());
        assertTrue(page(pages(rules), "挖掘").contains("最长 3 秒"));
        assertNull(page(pages(GameMode.NORMAL), "挖掘"));
        assertNull(page(pages(GameMode.NORMAL), "破壁出击"));
    }

    @Test void entryPageNamesTheLateShelterOnlyWhenMonstersHuntAndRevivalPageTheBlessing() {
        var hardcore = page(pages(GameMode.HARDCORE), "开局与加入");
        assertTrue(hardcore.contains("落地后 5 分钟内怪物无法追猎你，离线不计时。"), hardcore);
        assertFalse(hardcore.contains("出生保护"));
        var normal = page(pages(GameMode.NORMAL), "开局与加入");
        assertFalse(normal.contains("追猎") || normal.contains("出生保护"), normal);
        assertTrue(page(pages(GameMode.HARDCORE), "复生").contains("图腾之力庇护"));
    }

    @Test void leavingMidFightCountsAsDeathOnlyInHardcore() {
        assertTrue(page(pages(GameMode.HARDCORE), "离线与救场").contains("人类离线时保留资格，但被玩家打中后 5 秒内断线算作阵亡。"));
        assertTrue(page(pages(GameMode.NORMAL), "离线与救场").contains("人类离线时保留资格。所有人类都离线时"));
    }

    @Test void deathByAMonsterKeepsBelongingsAndTheStarsSetLocksAndSlots() {
        var hardcore = pages(GameMode.HARDCORE);
        assertTrue(page(hardcore, "阵亡").contains("被怪物玩家杀死时，身上的东西和经验都不掉落"));
        var wary = page(hardcore, "提防与满员");
        assertTrue(wary.contains("只有这次追的人类会提防它") && wary.contains("一星 120 秒，五星 30 秒") && wary.contains("几人合打按最高星算") && wary.contains("返回营地不算") && wary.contains("满员时排队"), wary);
        assertFalse(page(hardcore, "悬赏").contains("被怪物从营地追猎"), "Being hunted no longer scores");
        assertTrue(page(hardcore, "悬赏").contains("击杀其他人类按对方星级加分"), "A human's kill of another scores too");
        assertFalse(page(pages(GameMode.NORMAL), "阵亡").contains("怪物玩家"));
    }

    @Test void theHuntPageTellsBothSidesAboutTheLandingOmen() {
        assertTrue(page(pages(GameMode.HARDCORE), "追猎").contains("僵尸和骷髅落地时，目标会听到一声洞穴音；苦力怕悄无声息"));
    }

    @Test void theAvatarPageFollowsTheRolesAndOnlyHardcoreHasIt() {
        var hardcore = pages(GameMode.HARDCORE);
        var avatar = page(hardcore, "化身");
        assertNotNull(avatar);
        assertTrue(avatar.contains("出击落在哪里，就化身当地的怪物") && avatar.contains("下界是僵尸猪灵") && avatar.contains("沼泽是沼骸"), avatar);
        assertTrue(avatar.contains("僵尸猪灵不怕火和熔岩") && avatar.contains("落到下界以外就变回僵尸") && avatar.contains("附近的都会围上来"), avatar);
        assertEquals(hardcore.indexOf(page(hardcore, "角色")) + 1, hardcore.indexOf(avatar), "Right after the roles page");
        assertNull(page(pages(GameMode.NORMAL), "化身"));
    }

    @Test void theCompassHasItsOwnPageWithTheRoundsChannelAndRest() {
        var compass = page(pages(GameMode.HARDCORE), "追迹罗盘");
        assertTrue(compass.contains("边走边引导 5 秒") && compass.contains("冷却 10 秒"), compass);
        assertNull(page(pages(GameMode.NORMAL), "追迹罗盘"));
    }

    @Test void paidCreepersGetTheirOwnPageWithTheRoundsPrice() {
        var encoded = RulesConfig.defaults().encode();
        var custom = RulesConfig.decode(encoded.replace("combat.coin.creeperUnlock=30.0", "combat.coin.creeperUnlock=" + Integer.MAX_VALUE));
        var paidPage = page(pages(custom), "苦力怕解锁");
        assertTrue(paidPage.contains("付 " + Integer.MAX_VALUE + " 怪物币解锁"));
        assertTrue(paidPage.contains("只追三星以上的人类"));
        assertTrue(wrappedLines(paidPage) <= 14);
        assertTrue(page(pages(custom), "角色").endsWith("\n\n苦力怕按住引爆器（打火石）引爆，也能用它点燃原版苦力怕。"));

        var legacy = RulesConfig.decode(encoded.replace("combat.coin.creeperUnlock=30.0\n", ""));
        assertTrue(pages(legacy).stream().noneMatch(text -> text.startsWith("苦力怕解锁")));
    }

    @Test void theWorthPageNamesInvestmentAndSpoilsOnlyWhenTheRoundHasThem() {
        var worth = page(pages(RulesConfig.defaults()), "身价");
        assertEquals("身价\n\n出击时的经验等级就是身价：从 10 级起，出击带上的怪物币开销和伤害人类都会让它上涨，最高 30 级。\n\n"
                + "被玩家击杀时掉出经验和铁锭；满 15 级再掉一本附魔书，身价越高还会掉炼药材料。", worth);
        assertTrue(wrappedLines(worth) <= 14, wrappedLines(worth) + " lines: " + worth);

        var encoded = RulesConfig.defaults().encode();
        for (var key : List.of("coinsPerLevel", "permanentPermille", "levelsPerIron"))
            encoded = encoded.replaceAll("combat\\.worth\\." + key + "=[^\n]*\n", "");
        var legacy = page(pages(RulesConfig.decode(encoded)), "身价");
        assertEquals("身价\n\n出击时的经验等级就是身价：从 10 级起，伤害人类会上涨，最高 30 级。\n\n被玩家击杀时掉出经验，满 15 级再掉一本附魔书。", legacy);
        assertTrue(wrappedLines(legacy) <= 14);
    }

    @Test void everyPageFitsTheFourteenLinesABookShows() {
        // A written book never scrolls: BookViewScreen shows 14 lines of 114 pixels and clips the rest.
        for (var mode : GameMode.values())
            for (var page : pages(mode)) assertTrue(wrappedLines(page) <= 14, wrappedLines(page) + " lines: " + page);
    }

    @Test void theWrapModelBreaksAtTheLastSpaceLikeTheVanillaSplitter() {
        // 12 wide glyphs fill a line; a space earlier on the line takes the break, so " 5 " costs this paragraph a line.
        assertEquals(1, wrappedLines("一二三四五六七八九十一二"));
        assertEquals(2, wrappedLines("一二三四五六七八九十一二三"));
        assertEquals(4, wrappedLines("出击后右键回响碎片，原地不动 5 秒返回营地，物资暂存到下次。"));
    }

    /**
     * An approximation of the vanilla book layout: CJK glyphs and full-width punctuation advance 9 pixels, ASCII
     * uses the default font's advances, and an overflowing line breaks after its last space when it has one.
     * Key placeholders are measured as a typical key name.
     */
    private static int wrappedLines(String page) {
        int lines = 0;
        for (var paragraph : page.replaceAll("\\{key:[^}]*}", "Shift").split("\n", -1)) {
            lines++;
            int width = 0, sinceSpace = -1;
            for (int i = 0; i < paragraph.length(); i++) {
                char c = paragraph.charAt(i);
                int advance = advance(c);
                if (width + advance > 114) {
                    lines++;
                    width = sinceSpace >= 0 ? sinceSpace : 0;
                    sinceSpace = -1;
                }
                width += advance;
                if (c == ' ') sinceSpace = 0;
                else if (sinceSpace >= 0) sinceSpace += advance;
            }
        }
        return lines;
    }

    private static int advance(char c) {
        if (c >= 128) return 9;
        return switch (c) {
            case 'i', '!', '.', ',', ':', ';', '|', '\'' -> 2;
            case 'l', '`' -> 3;
            case ' ', 't', 'I', '[', ']', '(', ')', '{', '}', '*', '"' -> 4;
            case 'f', 'k', '<', '>' -> 5;
            default -> 6;
        };
    }

    @Test void theJoinAndRevivalPagesAreWordedForHowTheCampBuiltItsAssemblyAndAltar() {
        var rules = RulesConfig.defaults().withMode(GameMode.HARDCORE);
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
