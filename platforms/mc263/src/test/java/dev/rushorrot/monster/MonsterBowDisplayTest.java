package dev.rushorrot.monster;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.round.BowArms;
import dev.rushorrot.core.round.BowSkill;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The bow's description of its skills and upgrades (docs/plan/骷髅专武.md §5, §8), from the upgrades, the profile and the tier alone. */
class MonsterBowDisplayTest {
    @Test
    void aBowWithoutUpgradesPointsToTheWitchWhereSheSellsThem() {
        for (int tier = 1; tier <= 5; tier++) {
            var profile = BowArms.NONE.profile(20, 20, 3, tier);
            assertEquals(List.of(MonsterBowDisplay.UPGRADE_HINT), MonsterBowDisplay.armsLines(BowArms.NONE, profile, tier, true));
            assertEquals(List.of(), MonsterBowDisplay.armsLines(BowArms.NONE, profile, tier, false), "Nothing to point to where no upgrade is sold");
        }
        assertEquals("女巫那里能买专武，升级这把弓", MonsterBowDisplay.UPGRADE_HINT);
    }

    @Test
    void anUpgradedBowListsItsLevelsTierAndActualNumbers() {
        var arms = new BowArms(1, 5, 1, Set.of());
        assertEquals(List.of(
                "冲锋 **1** 级 · 沉稳 **5** 级 · 重弓 **1** 级",
                "本次追 **★5**，专武发挥 **100%**",
                "拉满 **0.8** 秒 · 射后间隔 **0.8** 秒 · 箭速 **3.2** · 散布 **0**"),
                MonsterBowDisplay.armsLines(arms, arms.profile(20, 20, 3, 5), 5, true));
    }

    @Test
    void aHeavyBowAlsoTellsItsLongestChargeAsTheExperienceBarCountsIt() {
        var arms = new BowArms(5, 1, 3, Set.of());
        assertEquals(List.of(
                "冲锋 **5** 级 · 沉稳 **1** 级 · 重弓 **3** 级",
                "本次追 **★3**，专武发挥 **70%**",
                "拉满 **0.5** 秒 · 射后间隔 **0.3** 秒 · 箭速 **1.6** · 散布 **4.8**",
                "最长蓄力 **3.1** 秒"),
                MonsterBowDisplay.armsLines(arms, arms.profile(20, 20, 3, 3), 3, false), "The full draw counts as its first second");
        var top = new BowArms(1, 1, 5, Set.of(BowSkill.BREATH));
        assertEquals("最长蓄力 **10** 秒", MonsterBowDisplay.armsLines(top, top.profile(20, 20, 3, 5), 5, true).getLast());
        assertEquals("最长蓄力 **4.6** 秒", MonsterBowDisplay.armsLines(top, top.profile(20, 20, 3, 1), 1, true).getLast());
    }

    @Test
    void aBowWithoutSkillsHasNoSkillLines() {
        var arms = new BowArms(4, 4, 4, Set.of());
        var profile = arms.profile(20, 20, 3, 5);
        assertEquals(List.of(), MonsterBowDisplay.skillLines(profile, true));
        assertEquals(MonsterBowDisplay.armsLines(arms, profile, 5, true), MonsterBowDisplay.lore(arms, profile, 5, true, true));
        var plain = BowArms.NONE.profile(20, 20, 3, 1);
        assertEquals(List.of(MonsterBowDisplay.UPGRADE_HINT), MonsterBowDisplay.lore(BowArms.NONE, plain, 1, true, true));
        assertEquals(List.of(), MonsterBowDisplay.lore(BowArms.NONE, plain, 1, false, true));
    }

    @Test
    void theQuiverExplainsItselfAndSaysWhetherItIsReady() {
        var arms = new BowArms(5, 1, 1, Set.of(BowSkill.QUIVER));
        var profile = arms.profile(20, 20, 3, 5);
        assertEquals("备箭：潜行时拉满弓松手，5 秒内右键连射，共 5 支", MonsterBowDisplay.QUIVER_HOW_TO);
        assertEquals(List.of(MonsterBowDisplay.QUIVER_HOW_TO, "备箭已就绪", MonsterBowDisplay.QUIVER_ONLY), MonsterBowDisplay.skillLines(profile, true));
        assertEquals(List.of(MonsterBowDisplay.QUIVER_HOW_TO, "备箭冷却中", MonsterBowDisplay.QUIVER_ONLY), MonsterBowDisplay.skillLines(profile, false));
        var lore = MonsterBowDisplay.lore(arms, profile, 5, true, false);
        assertEquals(MonsterBowDisplay.skillLines(profile, false), lore.subList(0, 3));
        assertEquals(MonsterBowDisplay.armsLines(arms, profile, 5, true), lore.subList(3, lore.size()), "The upgrades follow the skills");
    }

    @Test
    void theHeldBreathTellsHowMuchFasterItCharges() {
        var arms = new BowArms(1, 1, 5, Set.of(BowSkill.BREATH));
        assertEquals(List.of("屏息：潜行时蓄力速度 ×2", MonsterBowDisplay.BREATH_ONLY), MonsterBowDisplay.skillLines(arms.profile(20, 20, 3, 5), true));
        var partial = arms.profile(20, 20, 3, 1);
        assertEquals("屏息：潜行时蓄力速度 ×" + dev.rushorrot.notice.ItemText.number(partial.chargeRate(true)),
                MonsterBowDisplay.skillLines(partial, true).getFirst(), "The rate is the one this sortie's tier brings");
    }

    @Test
    void gatheringFollowsTheSneakingSkillThenTheQuiversReadiness() {
        var arms = new BowArms(5, 5, 1, Set.of(BowSkill.QUIVER, BowSkill.GATHER));
        assertEquals(List.of(MonsterBowDisplay.QUIVER_HOW_TO, "采集：射中人类额外获得怪物币", "备箭已就绪", MonsterBowDisplay.QUIVER_ONLY),
                MonsterBowDisplay.skillLines(arms.profile(20, 20, 3, 5), true));
        var steady = new BowArms(1, 5, 1, Set.of(BowSkill.GATHER));
        assertEquals(List.of("采集：射中人类额外获得怪物币"), MonsterBowDisplay.skillLines(steady.profile(20, 20, 3, 5), false),
                "Gathering alone has no readiness to tell, and shuts out nothing");
    }

    @Test
    void aBowWithOneSneakingSkillSaysAtOnceThatItWillNotGetTheOther() {
        assertEquals("先有了备箭，重弓升满也没有屏息", MonsterBowDisplay.QUIVER_ONLY);
        assertEquals("先有了屏息，冲锋升满也没有备箭", MonsterBowDisplay.BREATH_ONLY);
        // Said before the other direction is bought at all, so nobody pays its levels for a skill that will not come.
        var quiverOnly = new BowArms(5, 1, 1, Set.of(BowSkill.QUIVER));
        assertEquals(MonsterBowDisplay.QUIVER_ONLY, MonsterBowDisplay.skillLines(quiverOnly.profile(20, 20, 3, 5), true).getLast());
        var breathFirst = new BowArms(5, 5, 5, Set.of(BowSkill.BREATH, BowSkill.GATHER));
        assertEquals(List.of("屏息：潜行时蓄力速度 ×2", "采集：射中人类额外获得怪物币", MonsterBowDisplay.BREATH_ONLY),
                MonsterBowDisplay.skillLines(breathFirst.profile(20, 20, 3, 5), true));
    }
}
