package dev.rushorrot.core.record;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.record.RecordBreak.Kind;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** How a settled clear compares with the server's and the winner's earlier bests. */
class RecordBreakTest {
    private static final OptionalLong NONE = OptionalLong.empty();

    @Test void anIneligibleClearBreaksNothing() {
        assertEquals(RecordBreak.NONE, RecordBreak.judge(false, 1_000, NONE, NONE));
        assertEquals(RecordBreak.NONE, RecordBreak.judge(false, 1_000, OptionalLong.of(5_000), OptionalLong.of(5_000)));
    }

    @Test void theServersFirstClearIsTheFirstRecord() {
        var first = RecordBreak.judge(true, 61_250, NONE, NONE);
        assertEquals(Kind.FIRST_RECORD, first.kind()); assertTrue(first.serverRecord());
        assertEquals("首个纪录", first.title()); assertEquals("用时 0:01:01.250", first.subtitle());
        assertTrue(first.fasterByMillis().isEmpty());
    }

    @Test void strictlyFasterThanEveryEarlierClearIsANewRecordByTheMillisecond() {
        var faster = RecordBreak.judge(true, 19_999, OptionalLong.of(20_000), OptionalLong.of(30_000));
        assertEquals(Kind.NEW_RECORD, faster.kind()); assertTrue(faster.serverRecord());
        assertEquals(OptionalLong.of(1), faster.fasterByMillis());
        assertEquals("新纪录", faster.title()); assertEquals("快了 0.001 秒", faster.subtitle());
        assertEquals("快了 75.250 秒", RecordBreak.judge(true, 10_000, OptionalLong.of(85_250), NONE).subtitle());
    }

    @Test void equallingTheRecordIsNotBreakingIt() {
        var equal = RecordBreak.judge(true, 20_000, OptionalLong.of(20_000), OptionalLong.of(20_000));
        assertEquals(RecordBreak.NONE, equal);
    }

    @Test void beatingOnlyOnesOwnBestIsAPersonalBest() {
        var personal = RecordBreak.judge(true, 25_000, OptionalLong.of(20_000), OptionalLong.of(26_500));
        assertEquals(Kind.PERSONAL_BEST, personal.kind()); assertFalse(personal.serverRecord());
        assertEquals("", personal.title()); assertEquals("刷新个人最快，快了 1.500 秒", personal.subtitle());
        assertEquals(RecordBreak.NONE, RecordBreak.judge(true, 26_500, OptionalLong.of(20_000), OptionalLong.of(26_500)),
                "Equalling one's own best is not beating it either");
        assertEquals(RecordBreak.NONE, RecordBreak.judge(true, 27_000, OptionalLong.of(20_000), OptionalLong.of(26_500)));
    }

    @Test void aWinnersFirstClearBelowTheRecordIsTheirFirstPersonalBest() {
        var first = RecordBreak.judge(true, 30_000, OptionalLong.of(20_000), NONE);
        assertEquals(Kind.PERSONAL_BEST, first.kind()); assertTrue(first.fasterByMillis().isEmpty());
        assertEquals("首个个人成绩 · 用时 0:00:30.000", first.subtitle());
    }

    @Test void inconsistentValuesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new RecordBreak(Kind.NEW_RECORD, 1, NONE));
        assertThrows(IllegalArgumentException.class, () -> new RecordBreak(Kind.FIRST_RECORD, 1, OptionalLong.of(1)));
        assertThrows(IllegalArgumentException.class, () -> new RecordBreak(Kind.PERSONAL_BEST, 1, OptionalLong.of(0)));
        assertThrows(IllegalArgumentException.class, () -> new RecordBreak(Kind.NONE, 1, NONE));
        assertThrows(IllegalArgumentException.class, () -> RecordBreak.judge(true, -1, NONE, NONE));
    }
}
