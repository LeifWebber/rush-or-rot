package dev.hardrush.core.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.lobby.plan.PackManifest;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class PublishBookTextTest {
    @Test
    void pagesReadBackAsWritten() {
        var authors = List.of("Alex", "小明", "Bea");
        assertEquals(authors, PublishBookText.parseAuthors(PublishBookText.authorsPage(authors)).authors());
        assertEquals("一段简介\n\n第二段", PublishBookText.parseDescription(List.of(PublishBookText.descriptionPage("一段简介\n\n第二段"))).description());
        assertNull(PublishBookText.parseDescription(List.of(PublishBookText.descriptionPage(null))).description());
    }

    @Test
    void onlyALeadingHeaderIsDropped() {
        var parsed = PublishBookText.parseAuthors("\n  \n【随便写的页眉】\nAlex\n【不是页眉】\n");
        assertEquals(List.of("Alex", "【不是页眉】"), parsed.authors());
        assertEquals(List.of(), parsed.notes());
        assertEquals(List.of("Alex"), PublishBookText.parseAuthors("Alex").authors(), "a page without the header keeps its first line");
        assertEquals(List.of(), PublishBookText.parseAuthors(PublishBookText.AUTHORS_HEADER).authors());
        assertEquals("正文", PublishBookText.parseDescription(List.of("正文")).description());
        assertEquals("正文\n【还在】", PublishBookText.parseDescription(List.of("\n【页眉】\n正文\n【还在】")).description());
    }

    @Test
    void namesAreStrippedDeduplicatedAndCut() {
        var longName = "名".repeat(PackManifest.MAX_AUTHOR_LENGTH + 5);
        var parsed = PublishBookText.parseAuthors("  Alex  \nBea\nAlex\n\n" + longName);
        assertEquals(List.of("Alex", "Bea", "名".repeat(PackManifest.MAX_AUTHOR_LENGTH)), parsed.authors());
        assertEquals(1, parsed.notes().size());
        // Cut by code points: a name of emoji keeps whole characters.
        var emoji = "😀".repeat(PackManifest.MAX_AUTHOR_LENGTH + 1);
        assertEquals("😀".repeat(PackManifest.MAX_AUTHOR_LENGTH), PublishBookText.parseAuthors(emoji).authors().getFirst());
    }

    @Test
    void atMostTheAuthorLimitIsKept() {
        var names = IntStream.range(0, PackManifest.MAX_AUTHORS + 3).mapToObj(i -> "p" + i).toList();
        var parsed = PublishBookText.parseAuthors(String.join("\n", names));
        assertEquals(names.subList(0, PackManifest.MAX_AUTHORS), parsed.authors());
        assertEquals(1, parsed.notes().size());
        assertEquals(List.of(), PublishBookText.parseAuthors(String.join("\n", names.subList(0, PackManifest.MAX_AUTHORS))).notes());
    }

    @Test
    void controlCharactersAndSectionSignsAreRemoved() {
        assertEquals(List.of("Alex", "Bea"), PublishBookText.parseAuthors("A§l\u0000ex\r\n\tBea\u007f").authors());
        assertEquals("c红色\n下一行", PublishBookText.parseDescription(List.of("§c红色\r\n下一行\u0001")).description());
    }

    @Test
    void descriptionSpansPagesAndTrimsBlankLines() {
        var parsed = PublishBookText.parseDescription(List.of(PublishBookText.DESCRIPTION_HEADER + "\n\n  第一页  ", "第二页 内 空格   ", "\n\n"));
        assertEquals("  第一页\n第二页 内 空格", parsed.description());
        assertEquals(List.of(), parsed.notes());
        assertNull(PublishBookText.parseDescription(List.of()).description());
        assertNull(PublishBookText.parseDescription(List.of(" \n ", "")).description());
    }

    @Test
    void longDescriptionsAreCut() {
        var parsed = PublishBookText.parseDescription(List.of("字".repeat(PackManifest.MAX_DESCRIPTION), "多"));
        assertEquals("字".repeat(PackManifest.MAX_DESCRIPTION), parsed.description());
        assertEquals(1, parsed.notes().size());
        var exact = PublishBookText.parseDescription(List.of("字".repeat(PackManifest.MAX_DESCRIPTION)));
        assertEquals(List.of(), exact.notes());
    }

    @Test
    void aSignedTitleNamesTheLobby() {
        assertEquals("新大厅", PublishBookText.signedName("  新大厅 ", "旧大厅"));
        assertEquals("旧大厅", PublishBookText.signedName("旧大厅", "旧大厅"), "signing the same name keeps it");
        assertEquals("旧大厅", PublishBookText.signedName("  ", "旧大厅"), "a blank title keeps the name");
        assertEquals("旧大厅", PublishBookText.signedName("§\u0001", "旧大厅"), "a title of nothing but filtered characters is blank");
        assertEquals("c红色", PublishBookText.signedName("§c红色", "旧大厅"), "section signs go as vanilla drops them, not the code after them");
    }

    @Test
    void aPrefixOfANameTooLongToSignKeepsIt() {
        var longName = "一个名字长到签名框装不下的大厅叫这个";
        assertTrue(longName.codePointCount(0, longName.length()) > PublishBookText.SIGN_TITLE_LENGTH);
        var prefix = longName.substring(0, PublishBookText.SIGN_TITLE_LENGTH);
        assertEquals(longName, PublishBookText.signedName(prefix, longName), "the title field's prefix keeps the long name");
        assertEquals(longName, PublishBookText.signedName("一个名字", longName), "any prefix does");
        assertEquals("别的名字", PublishBookText.signedName("别的名字", longName), "a different title renames");
        // A name that fits the title field is renamed by any other title, its own prefix included.
        assertEquals("短", PublishBookText.signedName("短", "短名字"));
    }

    @Test
    void aSignedTitleIsCutToTheNameLimit() {
        var title = "名".repeat(PackManifest.MAX_NAME + 5);
        assertEquals("名".repeat(PackManifest.MAX_NAME), PublishBookText.signedName(title, "旧大厅"));
    }
}
