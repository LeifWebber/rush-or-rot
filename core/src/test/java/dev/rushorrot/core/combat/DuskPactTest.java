package dev.rushorrot.core.combat;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DuskPactTest {
    private DuskPact.Display display(long ticks) { return DuskPact.display(ticks, 0, 1, 20, false); }

    @Test void changesAt180And60RealSeconds() {
        assertEquals(DuskPact.Color.GREEN, display(9_399).color());
        assertFalse(display(9_399).bar());
        assertEquals("夜幕将至，契约保护即将解除 · 03:00", display(9_400).text());
        assertTrue(display(9_400).bar());
        assertEquals(1, display(9_400).progress());
        assertEquals(DuskPact.Color.YELLOW, display(11_799).color());
        assertEquals(DuskPact.Color.RED, display(11_800).color());
        assertEquals("准备作战", display(11_800).text());
        assertEquals("准备作战", display(12_779).text());
        assertEquals("准备作战 · 10", display(12_800).text());
        assertEquals("准备作战 · 1", display(12_999).text());
        assertEquals(1, display(12_999).seconds());
        assertEquals(0, display(13_000).progress());
    }
    @Test void tabAndBlockedHintCarryTheCountdownBeforeTheBarAppears() {
        assertEquals("黄昏契约 · 日落前暂息纷争 · 10:50", display(0).tab());
        assertEquals("黄昏契约生效中，不能攻击其他玩家 · 10:50", display(0).blocked());
        assertEquals("黄昏契约 · 日落前暂息纷争 · 00:45", display(12_100).tab());
    }
    @Test void convertsRealSecondsUsingBothClockAndServerRate() {
        assertEquals(180, DuskPact.display(5_800, 0, 2, 20, false).seconds());
        assertEquals(180, DuskPact.display(5_800, 0, 1, 40, false).seconds());
        assertEquals(180, DuskPact.display(11_200, 0, 1, 10, false).seconds());
        assertEquals(1, DuskPact.display(12_980, .5F, 1, 20, false).seconds());
    }
    @Test void pausedDayHasNoCountdownBarOrFinalWarning() {
        for (var display : new DuskPact.Display[]{DuskPact.display(12_990, 0, 1, 20, true),
                DuskPact.display(12_990, 0, 0, 20, false)}) {
            assertFalse(display.advancing());
            assertEquals(DuskPact.Color.GREEN, display.color());
            assertFalse(display.bar());
            assertTrue(display.tab().endsWith("昼夜暂停"));
            assertEquals(DuskPact.BLOCKED, display.blocked());
        }
    }
    @Test void releaseSubtitleCallsForTheHunt() {
        assertEquals("夜幕降临，击杀人类，夺取命运图腾！", DuskPact.RELEASED_SUBTITLE);
        assertEquals("黄昏契约已解除", DuskPact.RELEASED);
    }
    @Test void warningSaysTheProtectionIsEnding() {
        var warning = display(9_400);
        assertEquals("夜幕将至，契约保护即将解除 · 03:00", warning.text());
        assertEquals(DuskPact.Color.YELLOW, warning.color());
    }
}
