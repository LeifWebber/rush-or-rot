package dev.hardrush.core.record;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.RoundResult;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class LibraryTextTest {
    @Test void preciseTimesKeepEveryMillisecond() {
        assertEquals("0:00:00.000", LibraryText.precise(0));
        assertEquals("0:00:00.007", LibraryText.precise(7));
        assertEquals("0:00:00.070", LibraryText.precise(70));
        assertEquals("1:23:45.678", LibraryText.precise(5_025_678));
        assertEquals("100:00:00.001", LibraryText.precise(360_000_001));
        // Two board places a millisecond apart never read the same.
        assertNotEquals(LibraryText.precise(5_025_678), LibraryText.precise(5_025_679));
        assertThrows(IllegalArgumentException.class, () -> LibraryText.precise(-1));
    }

    @Test void pagesClampIntoTheRowsThereAre() {
        assertEquals(1, LibraryText.pages(0, 10));
        assertEquals(1, LibraryText.pages(10, 10));
        assertEquals(2, LibraryText.pages(11, 10));
        assertEquals(1, LibraryText.clampPage(0, 25, 10));
        assertEquals(1, LibraryText.clampPage(-5, 25, 10));
        assertEquals(2, LibraryText.clampPage(2, 25, 10));
        assertEquals(3, LibraryText.clampPage(99, 25, 10));
        assertEquals(1, LibraryText.clampPage(4, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> LibraryText.pages(-1, 10));
        assertThrows(IllegalArgumentException.class, () -> LibraryText.pages(1, 0));
    }

    @Test void highlightsNameTheirTitleAndFeat() {
        var id = UUID.randomUUID();
        assertEquals("末地先锋", LibraryText.title(RoundHighlight.Title.END_PIONEER));
        assertEquals("屠龙功臣", LibraryText.title(RoundHighlight.Title.DRAGON_SLAYER));
        assertEquals("头号猎手", LibraryText.title(RoundHighlight.Title.TOP_HUNTER));
        assertEquals("九死一生", LibraryText.title(RoundHighlight.Title.NINE_LIVES));
        assertEquals("最早进入末地 · 0:12:03.456",
                LibraryText.feat(new RoundHighlight(RoundHighlight.Title.END_PIONEER, id, "a", 723_456_000_000d)));
        assertEquals("对末影龙造成 123.5 点伤害",
                LibraryText.feat(new RoundHighlight(RoundHighlight.Title.DRAGON_SLAYER, id, "a", 123.45)));
        assertEquals("以怪物身份击杀人类 3 次", LibraryText.feat(new RoundHighlight(RoundHighlight.Title.TOP_HUNTER, id, "a", 3)));
        assertEquals("复生 2 次", LibraryText.feat(new RoundHighlight(RoundHighlight.Title.NINE_LIVES, id, "a", 2)));
    }

    @Test void verdictsAndRolesUseShortWords() {
        assertEquals("成功", LibraryText.verdict(new RoundResult(RoundResult.Kind.COMPLETED, UUID.randomUUID(), "FIRST_DRAGON_HUMAN_FINAL_HIT")));
        assertEquals("失败", LibraryText.verdict(new RoundResult(RoundResult.Kind.FAILED, null, "ALL_HUMANS_DEAD")));
        assertEquals("中止", LibraryText.verdict(new RoundResult(RoundResult.Kind.ABORTED, null, "x")));
        assertEquals("怪物", LibraryText.finalRole(ParticipantRole.MONSTER_DEPLOYED));
        assertEquals("人类", LibraryText.finalRole(ParticipantRole.HUMAN_RESPAWNING));
        assertEquals("困难", LibraryText.difficulty(dev.hardrush.core.config.Difficulty.HARD));
    }
}
