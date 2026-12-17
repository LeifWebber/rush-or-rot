package dev.rushorrot.core.round;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** {@link TotemFortressText} and the {@link WaypointText} format it shares with the waypoint compasses. */
class TotemFortressTextTest {
    @Test void theBearingIsTheCompassFormatNamingTheFortress() {
        assertEquals("下界要塞 **-372 65 188** · 距离 **463** 格", TotemFortressText.bearing(-372, 65, 188, 300, 352.7, 8),
                "A gap of eight is not spelled out");
        assertEquals("下界要塞 **-372 65 188** · 距离 **463** 格 · 上方 **23** 格", TotemFortressText.bearing(-372, 65, 188, 300, 352.7, 23));
        assertEquals("下界要塞 **0 40 0** · 距离 **5** 格 · 下方 **9** 格", TotemFortressText.bearing(0, 40, 0, 3, 4, -9));
    }

    @Test void theWaypointFormatRoundsTheHorizontalDistance() {
        assertEquals("下界 **1 2 3**", WaypointText.place("下界", 1, 2, 3));
        assertEquals(" · 距离 **2** 格", WaypointText.bearing(1.5, 1.5, 0), "2.12 rounds down");
        assertEquals(" · 距离 **3** 格", WaypointText.bearing(1.8, 1.8, -8), "2.55 rounds up, and minus eight is no gap");
        assertEquals(" · 距离 **0** 格 · 下方 **9** 格", WaypointText.bearing(0, 0, -9));
    }

    @Test void theLinesFitTheActionBar() {
        for (var line : java.util.List.of(TotemFortressText.SEARCHING, TotemFortressText.NONE, TotemFortressText.CAGES_GONE,
                TotemFortressText.SPENT, TotemFortressText.TAKE_UP)) {
            assertTrue(line.length() <= 30, line);
            assertTrue(line.chars().filter(c -> c == '·').count() <= 1, "One separator at most: " + line);
        }
        assertEquals("图腾之力已消散，定位栏改指已公布的下界要塞", TotemFortressText.SPENT);
        assertEquals("拿起命运图腾，将引导你找到要塞", TotemFortressText.TAKE_UP);
        assertEquals("下界找不到带烈焰人刷怪笼的要塞 · 收起图腾查看已公布的要塞", TotemFortressText.NONE);
    }
}
