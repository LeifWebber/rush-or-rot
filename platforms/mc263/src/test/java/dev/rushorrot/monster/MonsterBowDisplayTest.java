package dev.rushorrot.monster;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.round.BowArms;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The bow's description of its upgrades (docs/plan/骷髅专武.md §8), from the upgrades, the profile and the tier alone. */
class MonsterBowDisplayTest {
    @Test
    void aBowWithoutUpgradesPointsToTheWitch() {
        for (int tier = 1; tier <= 5; tier++)
            assertEquals(List.of(MonsterBowDisplay.UPGRADE_HINT), MonsterBowDisplay.armsLines(BowArms.NONE, BowArms.NONE.profile(20, 20, 3, tier), tier));
        assertEquals("女巫那里能买专武，升级这把弓", MonsterBowDisplay.UPGRADE_HINT);
    }

    @Test
    void anUpgradedBowListsItsLevelsTierAndActualNumbers() {
        var arms = new BowArms(1, 5, 1, Set.of());
        assertEquals(List.of(
                "冲锋 **1** 级 · 沉稳 **5** 级 · 重弓 **1** 级",
                "本次追 **★5**，专武发挥 **100%**",
                "拉满 **0.8** 秒 · 射后间隔 **0.8** 秒 · 箭速 **3.2** · 散布 **0**"),
                MonsterBowDisplay.armsLines(arms, arms.profile(20, 20, 3, 5), 5));
    }

    @Test
    void aHeavyBowAlsoTellsItsLongestOverdraw() {
        var arms = new BowArms(5, 1, 3, Set.of());
        assertEquals(List.of(
                "冲锋 **5** 级 · 沉稳 **1** 级 · 重弓 **3** 级",
                "本次追 **★3**，专武发挥 **70%**",
                "拉满 **0.5** 秒 · 射后间隔 **0.3** 秒 · 箭速 **1.6** · 散布 **4.8**",
                "超蓄最长 **2.1** 秒"),
                MonsterBowDisplay.armsLines(arms, arms.profile(20, 20, 3, 3), 3));
    }
}
