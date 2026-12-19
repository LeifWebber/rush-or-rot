package dev.rushorrot.lobby.pack;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.ExternalLinks;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

final class SanitizeReportTest {
    @Test void aStrangersLongIdsAreCutAndCounted() {
        var ids = new TreeSet<String>();
        for (int i = 0; i < 2000; i++) ids.add("x:" + String.format("%04d", i) + "字".repeat(30_000));
        var report = new SanitizeReport(0, 1, 0, ids.size(), ids, ids);
        for (var lines : List.of(report.installed(), report.installWarnings())) {
            assertEquals(2, lines.size());
            for (var line : lines) {
                assertTrue(line.endsWith(" 等 2000 种"), line);
                assertEquals(SanitizeReport.SHOWN_IDS, line.split("、").length, line);
                assertTrue(line.length() < SanitizeReport.SHOWN_IDS * (SanitizeReport.SHOWN_ID_LENGTH + 2) + 40, "length " + line.length());
            }
        }
        assertTrue(report.installed().getFirst().startsWith("安装时已移除：x:0000" + "字".repeat(SanitizeReport.SHOWN_ID_LENGTH - 6) + "…、x:0001"),
                report.installed().getFirst());
    }

    @Test void fewShortIdsAreListedWhole() {
        var report = new SanitizeReport(1, 0, 0, 1, Set.of("minecraft:command_block", "minecraft:tnt"), Set.of());
        assertEquals(List.of("安装时将被移除：minecraft:command_block、minecraft:tnt"), report.installWarnings());
        assertEquals("a?b", SanitizeReport.listed(Set.of("a\nb")), "control characters do not reach chat");
    }

    @Test void aNoticeIsCappedFarBelowWhatChatCanCarry() {
        var notice = SanitizeReport.capped("😀".repeat(40_000));
        assertTrue(notice.length() <= SanitizeReport.MAX_NOTICE + 1);
        assertTrue(notice.getBytes(StandardCharsets.UTF_8).length < 65_535 / 3);
        assertFalse(Character.isHighSurrogate(notice.charAt(notice.length() - 2)), "never cut inside a pair");
        assertEquals("短的", SanitizeReport.capped("短的"));
    }

    @Test void theLinksNoticeStaysSmallAtItsLongest() {
        var links = new ArrayList<String>();
        for (int i = 0; i < 64; i++) links.add("https://" + "链".repeat(248) + i);
        var notice = ExternalLinks.notice(links);
        assertTrue(notice.getBytes(StandardCharsets.UTF_8).length < 65_535 / 3, "bytes " + notice.getBytes(StandardCharsets.UTF_8).length);
    }
}
