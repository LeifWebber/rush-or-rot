package dev.rushorrot.core.record;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class SeasonTest {
    private static final List<Season> TWO = List.of(Season.FIRST, new Season(2, 37, 1_000));

    @Test void aRoundBelongsToTheLatestSeasonStartingAtOrBeforeIt() {
        assertEquals(1, Season.of(TWO, 36).number());
        assertEquals(2, Season.of(TWO, 37).number());
        assertEquals(2, Season.of(TWO, 90).number());
    }

    @Test void aRoundIsNamedWithItsSeasonOnlyOnceThereIsMoreThanOne() {
        assertEquals("第 5 轮", Season.roundLabel(List.of(Season.FIRST), 5));
        assertEquals("第 1 赛季 · 第 5 轮", Season.roundLabel(TWO, 5));
        assertEquals("第 2 赛季 · 第 37 轮", Season.roundLabel(TWO, 37));
    }
}
