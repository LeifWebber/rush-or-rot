package dev.rushorrot;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** The rules version the build generated is the title of the rules sheet's newest section, and links to it. */
class RulesVersionTest {
    @Test void theRulesVersionIsTheFirstSectionOfTheRulesSheet() throws Exception {
        Path sheet = Path.of(System.getProperty("ror.repository"), "docs/规则公示/规则与数值说明.md");
        String heading = Files.readAllLines(sheet, StandardCharsets.UTF_8).stream().filter(line -> line.startsWith("## "))
                .findFirst().orElseThrow().substring(3).trim();
        assertEquals(heading, RulesVersion.version());
    }

    @Test void theLinkOpensTheVersionsSectionOfTheSheet() {
        assertEquals(RulesVersion.version().toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}\\p{N} _-]", "").replace(' ', '-'),
                RulesVersion.anchor());
        String url = RulesVersion.url().toString();
        assertEquals(RulesVersion.SHEET_URL + "#" + RulesVersion.anchor(), url);
        assertTrue(url.startsWith("https://github.com/LeifWebber/rush-or-rot/blob/main/docs/%E8%A7%84%E5%88%99%E5%85%AC%E7%A4%BA/"), url);
        assertFalse(url.contains("%23"), "The anchor's # is never encoded: " + url);
    }

    @Test void theReleaseDropsOnlyTheBuildMetadata() {
        assertEquals("0.1.0-alpha", ModVersion.release("0.1.0-alpha+mc26.3"));
        assertEquals("0.2.0", ModVersion.release("0.2.0"));
    }
}
