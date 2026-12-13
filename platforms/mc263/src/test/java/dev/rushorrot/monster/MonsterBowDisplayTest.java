package dev.rushorrot.monster;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.round.BowArms;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The bow's description of its skills and upgrades (docs/plan/骷髅专武.md §5, §8), from the upgrades, the profile and the quarry's stars alone. */
class MonsterBowDisplayTest {
    @Test
    void aBowWithoutUpgradesPointsToTheWitchWhereSheSellsThem() {
        for (int stars = 1; stars <= 5; stars++) {
            var profile = BowArms.NONE.profile(20, 20, 3, stars);
            assertEquals(List.of(MonsterBowDisplay.UPGRADE_HINT), MonsterBowDisplay.armsLines(BowArms.NONE, profile, stars, true));
            assertEquals(List.of(), MonsterBowDisplay.armsLines(BowArms.NONE, profile, stars, false), "Nothing to point to where no upgrade is sold");
        }
        assertEquals("女巫那里能买专武，升级这把弓", MonsterBowDisplay.UPGRADE_HINT);
    }

    @Test
    void anUpgradedBowListsItsLevelsStarsAndActualNumbers() {
        var arms = new BowArms(1, 5, 1);
        assertEquals(List.of(
                "冲锋 **1** 级 · 沉稳 **5** 级 · 重弓 **1** 级",
                "本次追 **★5**：伤害提升 **100%** · 拉弓和间隔的提升 **100%**",
                "拉满 **0.8** 秒 · 射后间隔 **0.8** 秒 · 箭速 **3.2** · 散布 **0** · 伤害 **×1.33**"),
                MonsterBowDisplay.armsLines(arms, arms.profile(20, 20, 3, 5), 5, true));
    }

    @Test
    void aHeavyBowAlsoTellsItsLongestChargeAsTheExperienceBarCountsIt() {
        var arms = new BowArms(5, 1, 3);
        assertEquals(List.of(
                "冲锋 **5** 级 · 沉稳 **1** 级 · 重弓 **3** 级",
                "本次追 **★3**：伤害提升 **70%** · 拉弓和间隔的提升 **70%**",
                "拉满 **0.5** 秒 · 射后间隔 **0.3** 秒 · 箭速 **1.6** · 散布 **6** · 伤害 **×1**",
                "最长蓄力 **4** 秒 · 蓄满伤害 **×1.49**"),
                MonsterBowDisplay.armsLines(arms, arms.profile(20, 20, 3, 3), 3, false), "The full draw counts as its first second");
        var top = new BowArms(1, 1, 5);
        assertEquals("最长蓄力 **10** 秒 · 蓄满伤害 **×3**", MonsterBowDisplay.armsLines(top, top.profile(20, 20, 3, 5), 5, true).getLast());
        var oneStar = MonsterBowDisplay.armsLines(top, top.profile(20, 20, 3, 1), 1, true);
        assertEquals("最长蓄力 **10** 秒 · 蓄满伤害 **×2**", oneStar.getLast(), "Fewer stars charge as long and hit less hard");
        assertEquals("本次追 **★1**：伤害提升 **50%** · 拉弓和间隔的提升 **40%**", oneStar.get(1));
        var both = new BowArms(1, 5, 5);
        assertEquals("最长蓄力 **10** 秒 · 蓄满伤害 **×3.33**", MonsterBowDisplay.armsLines(both, both.profile(20, 20, 3, 5), 5, true).getLast(),
                "The steady upgrade's damage and the overdraw's add up");
    }

    @Test
    void aBowWithoutSkillsHasNoSkillLines() {
        var arms = new BowArms(4, 4, 4);
        var profile = arms.profile(20, 20, 3, 5);
        assertEquals(List.of(), MonsterBowDisplay.skillLines(profile));
        assertEquals(MonsterBowDisplay.armsLines(arms, profile, 5, true), MonsterBowDisplay.lore(arms, profile, 5, true));
        var plain = BowArms.NONE.profile(20, 20, 3, 1);
        assertEquals(List.of(MonsterBowDisplay.UPGRADE_HINT), MonsterBowDisplay.lore(BowArms.NONE, plain, 1, true));
        assertEquals(List.of(), MonsterBowDisplay.lore(BowArms.NONE, plain, 1, false));
    }

    @Test
    void theReserveArrowsExplainThemselvesFirst() {
        var arms = new BowArms(5, 1, 1);
        var profile = arms.profile(20, 20, 3, 5);
        assertEquals("备箭：潜行时单击右键射出，存量见快捷栏第 9 格", MonsterBowDisplay.RESERVE_HOW_TO);
        assertEquals(List.of(MonsterBowDisplay.RESERVE_HOW_TO), MonsterBowDisplay.skillLines(profile));
        var lore = MonsterBowDisplay.lore(arms, profile, 5, true);
        assertEquals(MonsterBowDisplay.skillLines(profile), lore.subList(0, 1));
        assertEquals(MonsterBowDisplay.armsLines(arms, profile, 5, true), lore.subList(1, lore.size()), "The upgrades follow the skills");
    }

    @Test
    void anUpgradedBowGlintsForItsOwnerAndAPlainOneDoesNot() {
        var form = MonsterForm.SKELETON;
        var arms = new BowArms(2, 1, 1);
        assertTrue(MonsterBowDisplay.look(form, arms, false, List.of()).glint(), "Any direction upgraded glints");
        assertFalse(MonsterBowDisplay.look(form, BowArms.NONE, false, List.of()).glint(), "A bow never upgraded does not");
    }

    @Test
    void theHeldBreathTellsHowMuchFasterItCharges() {
        var arms = new BowArms(1, 1, 5);
        assertEquals(List.of("屏息：潜行时蓄力速度 ×2"), MonsterBowDisplay.skillLines(arms.profile(20, 20, 3, 5)));
        assertEquals(List.of("屏息：潜行时蓄力速度 ×2"), MonsterBowDisplay.skillLines(arms.profile(20, 20, 3, 1)),
                "The rate is the same whatever the quarry's stars");
    }

    @Test
    void gatheringFollowsTheSneakingSkills() {
        var arms = new BowArms(5, 5, 1);
        assertEquals(List.of(MonsterBowDisplay.RESERVE_HOW_TO, "采集：射中人类额外获得怪物币"),
                MonsterBowDisplay.skillLines(arms.profile(20, 20, 3, 5)));
        var steady = new BowArms(1, 5, 1);
        assertEquals(List.of("采集：射中人类额外获得怪物币"), MonsterBowDisplay.skillLines(steady.profile(20, 20, 3, 5)));
    }

    @Test
    void aBowWithEveryDirectionAtTheTopListsAllThreeSkills() {
        var all = new BowArms(5, 5, 5);
        assertEquals(List.of(MonsterBowDisplay.RESERVE_HOW_TO, "屏息：潜行时蓄力速度 ×2", "采集：射中人类额外获得怪物币"),
                MonsterBowDisplay.skillLines(all.profile(20, 20, 3, 5)));
    }
}
