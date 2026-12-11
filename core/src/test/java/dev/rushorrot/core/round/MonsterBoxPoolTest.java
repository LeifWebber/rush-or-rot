package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.round.MonsterBoxPool.Fanfare;
import dev.rushorrot.core.round.MonsterBoxPool.Group;
import dev.rushorrot.core.round.MonsterBoxPool.Result;
import java.util.EnumMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MonsterBoxPoolTest {
    private static Map<Group, Integer> groups(int tier) {
        var shares = new EnumMap<Group, Integer>(Group.class);
        MonsterBoxPool.weights(tier).forEach((result, weight) -> shares.merge(result.group(), weight, Integer::sum));
        return shares;
    }

    @Test void everyTierWeighsTheWholeTotal() {
        for (int tier = 0; tier < MonsterBoxPool.TIERS; tier++) {
            assertEquals(MonsterBoxPool.TOTAL, MonsterBoxPool.weights(tier).values().stream().mapToInt(Integer::intValue).sum());
        }
    }

    @Test void groupSharesFollowThePlan() {
        assertEquals(Map.of(Group.ZOMBIES, 20_100, Group.SKELETONS_AND_SPIDERS, 6_000, Group.RARE, 1_500,
                Group.BACKFIRE, 900, Group.NOVELTY, 1_500), groups(0));
        assertEquals(Map.of(Group.ZOMBIES, 11_100, Group.SKELETONS_AND_SPIDERS, 10_500, Group.RARE, 5_100, Group.EPIC, 900,
                Group.BACKFIRE, 900, Group.NOVELTY, 1_500), groups(1));
        assertEquals(Map.of(Group.ZOMBIES, 5_100, Group.SKELETONS_AND_SPIDERS, 7_500, Group.RARE, 10_500, Group.EPIC, 4_500,
                Group.BACKFIRE, 900, Group.NOVELTY, 1_500), groups(2));
        assertEquals(Map.of(Group.ZOMBIES, 2_100, Group.SKELETONS_AND_SPIDERS, 4_500, Group.RARE, 9_000, Group.EPIC, 11_100,
                Group.BOSS_WARDEN, 600, Group.BOSS_WITHER, 300, Group.BACKFIRE, 900, Group.NOVELTY, 1_500), groups(3));
    }

    @Test void bossesOnlyComeFromAnEpicSoulcatcherAtTwoAndOnePercent() {
        for (int tier = 0; tier < 3; tier++) {
            assertFalse(MonsterBoxPool.weights(tier).containsKey(Result.WITHER));
            assertFalse(MonsterBoxPool.weights(tier).containsKey(Result.WARDEN));
        }
        assertEquals(MonsterBoxPool.TOTAL / 100, MonsterBoxPool.weights(3).get(Result.WITHER));
        assertEquals(MonsterBoxPool.TOTAL / 50, MonsterBoxPool.weights(3).get(Result.WARDEN));
        assertEquals(MonsterBoxPool.weights(3), MonsterBoxPool.weights(7), "Higher tiers count as epic");
    }

    @Test void resultsSplitTheirGroupByPercent() {
        assertEquals(5_628, MonsterBoxPool.weights(0).get(Result.ZOMBIE));
        assertEquals(2_010, MonsterBoxPool.weights(0).get(Result.CHICKEN_JOCKEY));
        assertEquals(375, MonsterBoxPool.weights(0).get(Result.CHICKEN));
        assertEquals(225, MonsterBoxPool.weights(0).get(Result.BABY_VILLAGER));
        assertEquals(300, MonsterBoxPool.weights(0).get(Result.CREEPER));
        assertEquals(2_100, MonsterBoxPool.weights(2).get(Result.CREEPER));
        assertEquals(135, MonsterBoxPool.weights(1).get(Result.CHARGED_CREEPER));
        assertEquals(1_665, MonsterBoxPool.weights(3).get(Result.RAVAGER));
    }

    @Test void theBackfireWeighsTheSameAtEveryTierAndIsNoCompanion() {
        for (int tier = 0; tier < MonsterBoxPool.TIERS; tier++) assertEquals(900, MonsterBoxPool.weights(tier).get(Result.IRON_GOLEM));
        assertFalse(Result.IRON_GOLEM.companion());
        assertTrue(Result.ZOMBIE.companion() && Result.WITHER.companion() && Result.BABY_RABBIT.companion());
    }

    @Test void drawsWalkTheWeightsInOrder() {
        int tier = 3;
        int seen = 0;
        for (var entry : MonsterBoxPool.weights(tier).entrySet()) {
            assertEquals(entry.getKey(), MonsterBoxPool.draw(tier, seen));
            assertEquals(entry.getKey(), MonsterBoxPool.draw(tier, seen + entry.getValue() - 1));
            seen += entry.getValue();
        }
        assertEquals(MonsterBoxPool.TOTAL, seen);
        assertThrows(IllegalArgumentException.class, () -> MonsterBoxPool.draw(0, MonsterBoxPool.TOTAL));
        assertThrows(IllegalArgumentException.class, () -> MonsterBoxPool.draw(0, -1));
        assertThrows(IllegalArgumentException.class, () -> MonsterBoxPool.draw(-1, 0));
    }

    @Test void fanfareIsMeasuredAgainstTheBag() {
        assertEquals(Fanfare.NONE, Result.ZOMBIE.fanfare(0));
        assertEquals(Fanfare.NOTABLE, Result.SPIDER_JOCKEY.fanfare(0), "One tier above the bag");
        assertEquals(Fanfare.JACKPOT, Result.CREEPER.fanfare(0), "Two tiers above the bag");
        assertEquals(Fanfare.NONE, Result.SPIDER_JOCKEY.fanfare(1));
        assertEquals(Fanfare.NOTABLE, Result.CREEPER.fanfare(1));
        assertEquals(Fanfare.JACKPOT, Result.RAVAGER.fanfare(1));
        assertEquals(Fanfare.NONE, Result.CREEPER.fanfare(2));
        assertEquals(Fanfare.NOTABLE, Result.RAVAGER.fanfare(2));
        assertEquals(Fanfare.NONE, Result.CREEPER.fanfare(3), "An epic bag rings only for its own group and up");
        assertEquals(Fanfare.NOTABLE, Result.RAVAGER.fanfare(3));
        assertEquals(Fanfare.NOTABLE, Result.RAVAGER.fanfare(7), "Higher tiers count as epic");
        for (int tier = 1; tier < MonsterBoxPool.TIERS; tier++) assertEquals(Fanfare.JACKPOT, Result.CHARGED_CREEPER.fanfare(tier));
        assertEquals(Fanfare.JACKPOT, Result.WITHER.fanfare(3));
        assertEquals(Fanfare.JACKPOT, Result.WARDEN.fanfare(3));
        assertTrue(Result.WITHER.boss() && Result.WARDEN.boss() && !Result.CHARGED_CREEPER.boss());
        for (int tier = 0; tier < MonsterBoxPool.TIERS; tier++) {
            assertEquals(Fanfare.BACKFIRE, Result.IRON_GOLEM.fanfare(tier));
            assertEquals(Fanfare.NONE, Result.VILLAGER.fanfare(tier));
        }
    }
}
