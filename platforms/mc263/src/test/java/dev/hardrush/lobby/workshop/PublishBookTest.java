package dev.hardrush.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.lobby.plan.PackManifest;
import dev.hardrush.core.lobby.workshop.PublishBookText;
import java.util.List;
import org.junit.jupiter.api.Test;

class PublishBookTest {
    @Test
    void theExplanationFitsOnePageAtWorst() {
        // The longest name, of the widest characters, a file name as long as ids get and a failed last publish.
        var longest = PublishBook.pages(Draft.create("draft1", "名".repeat(PackManifest.MAX_NAME), "空白", 64),
                "a".repeat(32) + "-v" + PackManifest.MAX_VERSION + PackManifest.EXTENSION, true);
        var intro = longest.getFirst();
        assertTrue(PublishBookText.lines(intro) <= PublishBookText.PAGE_LINES, "at most 13 lines: " + intro);
        assertTrue(intro.length() <= PublishBookText.PAGE_CHARACTERS);
        assertTrue(intro.contains("名字较长"), "the hint for names too long to sign survives: " + intro);
        assertTrue(intro.contains("上次发布失败"), intro);
        for (var name : List.of("W".repeat(PackManifest.MAX_NAME), "😀".repeat(PackManifest.MAX_NAME), "大厅")) {
            var page = PublishBook.pages(Draft.create("draft1", name, "空白", 64), null, true).getFirst();
            assertTrue(PublishBookText.lines(page) <= PublishBookText.PAGE_LINES, "at most 13 lines: " + page);
        }
    }

    @Test
    void theHintForLongNamesFollowsTheTitleField() {
        var fits = PublishBook.pages(Draft.create("draft1", "名".repeat(PublishBookText.SIGN_TITLE_LENGTH), "空白", 64), null, false).getFirst();
        assertFalse(fits.contains("名字较长"), fits);
        var longer = PublishBook.pages(Draft.create("draft1", "名".repeat(PublishBookText.SIGN_TITLE_LENGTH + 1), "空白", 64), null, false).getFirst();
        assertTrue(longer.contains("名字较长"), longer);
    }
}
