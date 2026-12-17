package dev.rushorrot.fortress;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.notice.Notices;
import org.junit.jupiter.api.Test;

/** {@link FortressDiscoveries}' lines (docs/plan/玩家消息文案.md 下界要塞公布). */
class FortressDiscoveriesTest {
    @Test void aDelayOfWholeMinutesReadsInMinutesAndAnyOtherInSeconds() {
        assertEquals("3 分钟", FortressDiscoveries.duration(180));
        assertEquals("1 分钟", FortressDiscoveries.duration(60));
        assertEquals("90 秒", FortressDiscoveries.duration(90));
        assertEquals("45 秒", FortressDiscoveries.duration(45));
        assertEquals("0 秒", FortressDiscoveries.duration(0));
    }

    @Test void theDiscoverersLineCarriesTheDelayAsKeyInformation() {
        assertEquals("已记下这座下界要塞 · **3 分钟**后向人类公布", FortressDiscoveries.discovered(180));
        assertEquals("已记下这座下界要塞 · 150 秒后向人类公布", Notices.format(FortressDiscoveries.discovered(150)).getString());
    }

    @Test void theRevealNamesTheDiscovererInBoldWithoutCoordinates() {
        assertEquals("[[Alice]] 发现的下界要塞已公布 · 人类可在下界的定位栏查看", FortressDiscoveries.revealed("Alice"));
        assertEquals("Alice 发现的下界要塞已公布 · 人类可在下界的定位栏查看",
                Notices.format(FortressDiscoveries.revealed("A**lice")).getString(), "A name cannot inject markup");
    }
}
