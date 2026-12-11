package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.config.RulesConfig;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MonsterSpoilsTest {
    private static final RulesConfig RULES = RulesConfig.defaults();

    @Test void theBodySpraysTenExperiencePerWholeLevel() {
        assertEquals(100, MonsterSpoils.experience(RULES, 10_000));
        assertEquals(100, MonsterSpoils.experience(RULES, 10_999));
        assertEquals(300, MonsterSpoils.experience(RULES, 30_000));
        assertEquals(300, MonsterSpoils.of(RULES, 30_000).experience());
    }

    @Test void fromLevelFifteenTheBookIsEnchantedAtTheBarLevel() {
        assertEquals(0, MonsterSpoils.bookLevel(RULES, 10_000));
        assertEquals(0, MonsterSpoils.bookLevel(RULES, 14_999));
        assertEquals(15, MonsterSpoils.bookLevel(RULES, 15_000));
        assertEquals(22, MonsterSpoils.bookLevel(RULES, 22_500));
        assertEquals(30, MonsterSpoils.bookLevel(RULES, 30_000));
        assertEquals(22, MonsterSpoils.of(RULES, 22_500).bookLevel());
    }

    @Test void anIronIngotPerSixWholeLevels() {
        // 9.999 never happens in play, since worth starts at level 10; it only pins the pure function's floor.
        for (var entry : List.of(Map.entry(9_999, 1), Map.entry(10_000, 1), Map.entry(11_999, 1), Map.entry(12_000, 2),
                Map.entry(23_999, 3), Map.entry(24_000, 4), Map.entry(29_999, 4), Map.entry(30_000, 5))) {
            assertEquals(entry.getValue(), MonsterSpoils.of(RULES, entry.getKey()).ironIngots(), entry.getKey() + " milli-levels");
        }
    }

    @Test void theTableHasNoChanceInIt() {
        assertEquals(new MonsterSpoils.Spoils(300, 30, 5), MonsterSpoils.of(RULES, 30_000));
        assertEquals(MonsterSpoils.of(RULES, 24_500), MonsterSpoils.of(RULES, 24_500));
    }

    @Test void negativeAmountsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new MonsterSpoils.Spoils(-1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new MonsterSpoils.Spoils(0, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new MonsterSpoils.Spoils(0, 0, -1));
    }
}
