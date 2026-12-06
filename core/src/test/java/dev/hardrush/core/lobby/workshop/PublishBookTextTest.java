package dev.hardrush.core.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.lobby.plan.Credit;
import dev.hardrush.core.lobby.plan.PackCredits;
import dev.hardrush.core.lobby.plan.PackLook;
import dev.hardrush.core.lobby.plan.PackManifest;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class PublishBookTextTest {
    @Test
    void pagesReadBackAsWritten() {
        var authors = List.of("Alex", "小明", "Bea");
        var parsed = PublishBookText.parse(PublishBookText.pages("说明", PackCredits.authors(authors), "一段简介\n\n第二段"));
        assertEquals(authors, parsed.credits().names());
        assertEquals("一段简介\n\n第二段", parsed.description());
        assertEquals(List.of(), parsed.notes());
        var pages = PublishBookText.pages("说明", PackCredits.authors(authors), null);
        assertEquals(List.of("说明", PublishBookText.AUTHORS_HEADER + "\n" + PublishBookText.AUTHORS_EXAMPLE + "\nAlex\n小明\nBea\n"
                + PublishBookText.COAUTHORS_HEADER, PublishBookText.DESCRIPTION_HEADER + "\n"), pages);
        assertNull(PublishBookText.parse(pages).description());
        assertEquals(List.of(), PublishBookText.parse(PublishBookText.pages("说明", PackCredits.EMPTY, null)).credits().names());
    }

    @Test
    void linesAreEstimatedAsTheClientWraps() {
        // 114 pixels: 12 Chinese characters of 9, 19 letters of 6.
        assertEquals(1, PublishBookText.lines("字".repeat(12)));
        assertEquals(2, PublishBookText.lines("字".repeat(13)));
        assertEquals(1, PublishBookText.lines("a".repeat(19)));
        assertEquals(2, PublishBookText.lines("a".repeat(20)));
        assertEquals(1, PublishBookText.lines(""));
        assertEquals(2, PublishBookText.lines("a\n"), "a line break at the end opens another line");
        assertEquals(3, PublishBookText.lines("a\n\nb"));
        // Words wrap whole: "aaaaaaaaaa bbbbbbbbbb" is 10 + 1 + 10 letters, wider than a line, so "bbbbbbbbbb" moves down.
        assertEquals(2, PublishBookText.lines("aaaaaaaaaa bbbbbbbbbb"));
        assertEquals(3, PublishBookText.lines("aaaaaaaaaa bbbbbbbbbb cccccccccc"), "each word on its own line, not filled letter by letter");
        assertTrue(PublishBookText.fits("字\n".repeat(12) + "字"));
        assertFalse(PublishBookText.fits("字\n".repeat(13) + "字"), "14 lines are one more than a page offers");
        assertFalse(PublishBookText.fits("a".repeat(PublishBookText.PAGE_CHARACTERS + 1)));
    }

    @Test
    void aLongDescriptionSpansPagesAndReadsBack() {
        var paragraphs = new ArrayList<String>();
        for (int i = 0; paragraphs.stream().mapToInt(String::length).sum() < PackLook.MAX_DESCRIPTION - 120; i++)
            paragraphs.add(i % 3 == 0 ? "" : ("第 " + i + " 段：" + "风吹过营地的旗子，".repeat(1 + i % 5)).strip());
        var description = String.join("\n", paragraphs).strip();
        var pages = PublishBookText.pages("说明", PackCredits.authors(List.of("Alex")), description);
        assertTrue(pages.size() > 4, "the description spans pages: " + pages.size());
        assertAllFit(pages);
        assertTrue(pages.get(2).startsWith(PublishBookText.DESCRIPTION_HEADER), "only the first description page carries the header");
        for (var page : pages.subList(3, pages.size())) assertFalse(page.startsWith("【"), page);
        var parsed = PublishBookText.parse(pages);
        assertEquals(description, parsed.description());
        assertEquals(List.of("Alex"), parsed.credits().names());
        assertEquals(List.of(), parsed.notes());
    }

    @Test
    void aParagraphLongerThanAPageIsCutWhereTheClientWraps() {
        var description = "字".repeat(PackLook.MAX_DESCRIPTION);
        var pages = PublishBookText.pages("说明", PackCredits.authors(List.of()), description);
        assertAllFit(pages);
        assertTrue(pages.size() > 4, "the paragraph runs over pages: " + pages.size());
        var parsed = PublishBookText.parse(pages);
        assertEquals(description, parsed.description(), "it reads back whole");
        assertEquals(List.of(), parsed.notes());
        // Words wrap at spaces, and pages end where lines wrap: no word is cut.
        var words = String.join(" ", Collections.nCopies(150, "word"));
        var english = PublishBookText.pages("说明", PackCredits.authors(List.of()), words);
        assertAllFit(english);
        assertTrue(english.size() > 4);
        for (var page : english.subList(3, english.size())) assertTrue(page.startsWith("word"), page);
        assertEquals(words, PublishBookText.parse(english).description());
        // Characters outside the Basic Multilingual Plane are never split.
        var emoji = "😀".repeat(PackLook.MAX_DESCRIPTION);
        var emojiPages = PublishBookText.pages("说明", PackCredits.authors(List.of()), emoji);
        assertAllFit(emojiPages);
        for (var page : emojiPages) assertFalse(Character.isLowSurrogate(page.charAt(0)), "a page never starts inside a pair");
        assertEquals(emoji, PublishBookText.parse(emojiPages).description());
    }

    @Test
    void creditsOfTheMostAuthorsWithTheLongestNamesSpanPagesWhole() {
        var authors = IntStream.range(0, PackManifest.MAX_AUTHORS)
                .mapToObj(i -> (i % 2 == 0 ? "名" : "W").repeat(PackManifest.MAX_AUTHOR_LENGTH - 2) + String.format("%02d", i)).toList();
        var pages = PublishBookText.pages("说明", PackCredits.authors(authors), "简介");
        assertAllFit(pages);
        int descriptionPage = pages.size() - 1;
        assertTrue(pages.get(descriptionPage).startsWith(PublishBookText.DESCRIPTION_HEADER));
        assertTrue(descriptionPage > 2, "the credits span pages");
        assertTrue(pages.get(1).startsWith(PublishBookText.AUTHORS_HEADER));
        var lines = new ArrayList<String>();
        for (var page : pages.subList(2, descriptionPage)) {
            assertFalse(page.startsWith("【") && !page.startsWith(PublishBookText.COAUTHORS_HEADER), "a credits page after the first has no authors' header: " + page);
            for (var line : page.split("\n")) if (!line.equals(PublishBookText.COAUTHORS_HEADER)) lines.add(line);
        }
        assertTrue(authors.containsAll(lines), "a name is never cut across pages");
        var parsed = PublishBookText.parse(pages);
        assertEquals(authors, parsed.credits().names());
        assertEquals("简介", parsed.description());
    }

    @Test
    void withoutTheDescriptionHeaderPageTwoIsTheCredits() {
        var parsed = PublishBookText.parse(List.of("说明", "Alex\nBea", "简介第一页", "接着写"));
        assertEquals(List.of("Alex", "Bea"), parsed.credits().names());
        assertEquals("简介第一页接着写", parsed.description());
        // The header is looked for on the first non-blank line of each page from page 2.
        parsed = PublishBookText.parse(List.of("【简介】在说明页上", PublishBookText.AUTHORS_HEADER + "\nAlex", "Bea", "\n  【简介】\n正文", "续页"));
        assertEquals(List.of("Alex", "Bea"), parsed.credits().names());
        assertEquals("正文续页", parsed.description());
        parsed = PublishBookText.parse(List.of("说明", PublishBookText.DESCRIPTION_HEADER + "\n只有简介"));
        assertEquals(List.of(), parsed.credits().names());
        assertEquals("只有简介", parsed.description());
        assertEquals(new PublishBookText.Parsed(PackCredits.EMPTY, null, List.of()), PublishBookText.parse(List.of()));
        assertEquals(new PublishBookText.Parsed(PackCredits.EMPTY, null, List.of()), PublishBookText.parse(List.of("说明")));
    }

    @Test
    void theIntroIsCutToOnePage() {
        var intro = String.join("\n", Collections.nCopies(20, "一行"));
        var pages = PublishBookText.pages(intro, PackCredits.authors(List.of("Alex")), null);
        assertAllFit(pages);
        assertEquals(List.of("Alex"), PublishBookText.parse(pages).credits().names());
    }

    @Test
    void clipKeepsTextWithinLines() {
        assertEquals("短名字", PublishBookText.clip("短名字", 1));
        var clipped = PublishBookText.clip("大厅名：" + "名".repeat(64), 2);
        assertTrue(clipped.endsWith("…") && PublishBookText.lines(clipped) <= 2, clipped);
        assertEquals(PublishBookText.lines(clipped), 2, "as much as fits");
        assertTrue(PublishBookText.clip("😀".repeat(40), 1).codePoints().noneMatch(c -> Character.isSurrogate((char) c)), "never half a pair");
    }

    private static void assertAllFit(List<String> pages) {
        assertTrue(pages.size() <= PublishBookText.MAX_PAGES);
        for (var page : pages) {
            assertTrue(PublishBookText.lines(page) <= PublishBookText.PAGE_LINES, "at most 13 lines: " + page);
            assertTrue(page.length() <= PublishBookText.PAGE_CHARACTERS, "at most 1024 characters: " + page);
        }
    }

    @Test
    void onlyALeadingHeaderIsDropped() {
        var parsed = PublishBookText.parseCredits("\n  \n【随便写的页眉】\nAlex\n【不是页眉】\n");
        assertEquals(List.of("Alex", "【不是页眉】"), parsed.credits().names());
        assertEquals(List.of(), parsed.notes());
        assertEquals(List.of("Alex"), PublishBookText.parseCredits("Alex").credits().names(), "a page without the header keeps its first line");
        assertEquals(List.of(), PublishBookText.parseCredits(PublishBookText.AUTHORS_HEADER).credits().names());
        assertEquals("正文", PublishBookText.parseDescription(List.of("正文")).description());
        assertEquals("正文\n【还在】", PublishBookText.parseDescription(List.of("\n【页眉】\n正文\n【还在】")).description());
    }

    @Test
    void namesAreStrippedDeduplicatedAndCut() {
        var longName = "名".repeat(PackManifest.MAX_AUTHOR_LENGTH + 5);
        var parsed = PublishBookText.parseCredits("  Alex  \nBea\nAlex\n\n" + longName);
        assertEquals(List.of("Alex", "Bea", "名".repeat(PackManifest.MAX_AUTHOR_LENGTH)), parsed.credits().names());
        assertEquals(1, parsed.notes().size());
        // Cut by code points: a name of emoji keeps whole characters.
        var emoji = "😀".repeat(PackManifest.MAX_AUTHOR_LENGTH + 1);
        assertEquals("😀".repeat(PackManifest.MAX_AUTHOR_LENGTH), PublishBookText.parseCredits(emoji).credits().names().getFirst());
    }

    @Test
    void atMostTheAuthorLimitIsKept() {
        var names = IntStream.range(0, PackManifest.MAX_AUTHORS + 3).mapToObj(i -> "p" + i).toList();
        var parsed = PublishBookText.parseCredits(String.join("\n", names));
        assertEquals(names.subList(0, PackManifest.MAX_AUTHORS), parsed.credits().names());
        assertEquals(1, parsed.notes().size());
        assertEquals(List.of(), PublishBookText.parseCredits(String.join("\n", names.subList(0, PackManifest.MAX_AUTHORS))).notes());
    }

    @Test
    void controlCharactersAndSectionSignsAreRemoved() {
        assertEquals(List.of("Alex", "Bea"), PublishBookText.parseCredits("A§l\u0000ex\r\n\tBea\u007f").credits().names());
        assertEquals("c红色\n下一行", PublishBookText.parseDescription(List.of("§c红色\r\n下一行\u0001")).description());
    }

    @Test
    void descriptionSpansPagesAndTrimsBlankLines() {
        // Pages run on into each other: a line break between them is the page's own.
        var parsed = PublishBookText.parseDescription(List.of(PublishBookText.DESCRIPTION_HEADER + "\n\n  第一页  \n", "第二页 内 空格   ", "接着写\n\n", "\n"));
        assertEquals("  第一页\n第二页 内 空格   接着写", parsed.description());
        assertEquals(List.of(), parsed.notes());
        assertNull(PublishBookText.parseDescription(List.of()).description());
        assertNull(PublishBookText.parseDescription(List.of(" \n ", "")).description());
    }

    @Test
    void longDescriptionsAreCut() {
        var parsed = PublishBookText.parseDescription(List.of("字".repeat(PackLook.MAX_DESCRIPTION), "多"));
        assertEquals("字".repeat(PackLook.MAX_DESCRIPTION), parsed.description());
        assertEquals(1, parsed.notes().size());
        var exact = PublishBookText.parseDescription(List.of("字".repeat(PackLook.MAX_DESCRIPTION)));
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
        assertEquals(15, PublishBookText.SIGN_TITLE_LENGTH, "BookSignScreen's title box takes 15 characters");
        var longName = "一个名字长到签名框装不下的大厅叫这个";
        assertTrue(longName.length() > PublishBookText.SIGN_TITLE_LENGTH);
        var prefix = longName.substring(0, PublishBookText.SIGN_TITLE_LENGTH);
        assertEquals(longName, PublishBookText.signedName(prefix, longName), "the title field's prefix keeps the long name");
        assertEquals(longName, PublishBookText.signedName("一个名字", longName), "any prefix does");
        assertEquals("别的名字", PublishBookText.signedName("别的名字", longName), "a different title renames");
        // A name that fits the title field is renamed by any other title, its own prefix included.
        assertEquals("短", PublishBookText.signedName("短", "短名字"));
    }

    @Test
    void theTitleFieldLimitIsFifteenUtf16Units() {
        var fifteen = "名".repeat(15);
        assertEquals(fifteen.substring(0, 14), PublishBookText.signedName(fifteen.substring(0, 14), fifteen),
                "a 15-character name fits the field, so a shorter title renames");
        var sixteen = "名".repeat(16);
        assertEquals(sixteen, PublishBookText.signedName(sixteen.substring(0, 15), sixteen), "a 16-character name does not: its first 15 keep it");
        // Counted as the client counts, in UTF-16: 8 emoji are 16 units.
        var emoji = "😀".repeat(8);
        assertEquals(emoji, PublishBookText.signedName("😀".repeat(7), emoji));
        assertEquals("😀".repeat(7), PublishBookText.signedName("😀".repeat(7), "😀".repeat(7) + "a"), "15 units fit the field");
    }

    @Test
    void aSignedTitleIsCutToTheNameLimit() {
        var title = "名".repeat(PackManifest.MAX_NAME + 5);
        assertEquals("名".repeat(PackManifest.MAX_NAME), PublishBookText.signedName(title, "旧大厅"));
    }

    @Test
    void authorsAndCoauthorsReadBackWithTheirNicknames() {
        var credits = new PackCredits(List.of(new Credit("小叶", "LeifWebber", new UUID(0, 1), null), Credit.named("Alex")),
                List.of(Credit.named("Steve_Builder"), Credit.parseLine("阿明 @AMing2024"), new Credit("没有玩家名", null, null, null)));
        var pages = PublishBookText.pages("说明", credits, null);
        assertEquals(PublishBookText.AUTHORS_HEADER + "\n" + PublishBookText.AUTHORS_EXAMPLE + "\n小叶 @LeifWebber\nAlex\n"
                + PublishBookText.COAUTHORS_HEADER + "\nSteve_Builder\n阿明 @AMing2024\n没有玩家名", pages.get(1));
        var read = PublishBookText.parse(pages).credits();
        assertEquals(List.of(new Credit("小叶", "LeifWebber", null, null), new Credit("Alex", "Alex", null, null)), read.authors(), "ids are not in the book");
        assertEquals(List.of(Credit.named("Steve_Builder"), new Credit("阿明", "AMing2024", null, null), new Credit("没有玩家名", "没有玩家名", null, null)),
                read.coauthors());
    }

    @Test
    void creditsWithoutTheCoauthorsHeaderAreAllAuthors() {
        var read = PublishBookText.parseCredits(PublishBookText.AUTHORS_HEADER + "\nAlex\nBea").credits();
        assertEquals(List.of("Alex", "Bea"), read.names());
        assertEquals(List.of(), read.coauthors());
        // Moving a line under the other header moves the person; the example may be deleted or left.
        read = PublishBookText.parseCredits(PublishBookText.AUTHORS_HEADER + "\n" + PublishBookText.COAUTHORS_HEADER + "\nAlex").credits();
        assertEquals(List.of(), read.authors());
        assertEquals(List.of("Alex"), read.coauthors().stream().map(Credit::name).toList());
        // A book written before co-authors: its header is dropped, everything else is an author.
        read = PublishBookText.parseCredits("【署名】一行一位，删掉就不署名\nAlex\nBea").credits();
        assertEquals(List.of("Alex", "Bea"), read.authors().stream().map(Credit::name).toList());
        // The same person twice is credited once, as the first line has them.
        read = PublishBookText.parseCredits(PublishBookText.AUTHORS_HEADER + "\nAlex\n" + PublishBookText.COAUTHORS_HEADER + "\nAlex\nBea").credits();
        assertEquals(List.of("Alex"), read.authors().stream().map(Credit::name).toList());
        assertEquals(List.of("Bea"), read.coauthors().stream().map(Credit::name).toList());
    }

    @Test
    void aLineAsShownIsTheCreditItShowedWhole() {
        // A nickname with an @ and no account reads back, retyped, as nickname A of account B; unchanged, it stays who it was.
        var odd = new Credit("A@B", null, new UUID(0, 7), new dev.hardrush.core.round.PlayerSkin("skin", null));
        var credits = new PackCredits(List.of(odd), List.of(new Credit("小叶", "LeifWebber", new UUID(0, 1), null)));
        var pages = PublishBookText.pages("说明", credits, null);
        assertTrue(pages.get(1).contains("\nA@B\n"), pages.get(1));
        var lines = PublishBookText.shownLines(credits);
        assertEquals(credits, PublishBookText.parse(pages, lines).credits(), "an unchanged book reads back exactly");
        assertEquals(new Credit("A", "B", null, null), PublishBookText.parse(pages).credits().authors().getFirst(), "read as typed, it would be A of B");
        // Moved under the other header, a line is still the same credit; a retyped line is read afresh.
        var moved = PublishBookText.parseCredits(PublishBookText.AUTHORS_HEADER + "\n小叶 @LeifWebber\n" + PublishBookText.COAUTHORS_HEADER
                + "\nA@B\n小叶 @Leif", lines).credits();
        assertEquals(List.of(credits.coauthors().getFirst()), moved.authors());
        assertEquals(List.of(odd, new Credit("小叶", "Leif", null, null)), moved.coauthors());
    }

    @Test
    void withoutTheAuthorsHeaderEveryLineIsAnAuthor() {
        // Design 2.1: no authors' header reads as before co-authors, the co-authors' header line itself dropped.
        var read = PublishBookText.parseCredits("Alex\n" + PublishBookText.COAUTHORS_HEADER + "\nBea\nCy").credits();
        assertEquals(List.of("Alex", "Bea", "Cy"), read.authors().stream().map(Credit::name).toList());
        assertEquals(List.of(), read.coauthors());
        read = PublishBookText.parseCredits(PublishBookText.COAUTHORS_HEADER + "\nBea").credits();
        assertEquals(List.of("Bea"), read.authors().stream().map(Credit::name).toList());
    }
}
