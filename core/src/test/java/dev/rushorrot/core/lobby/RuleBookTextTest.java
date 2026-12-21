package dev.rushorrot.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.text.RichText;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class RuleBookTextTest {
    @Test void theChaptersFollowTheJournalsContents() {
        assertEquals(List.of("序 · 屠龙者", "人类篇", "怪物篇", "悬赏", "暗处的提示", "救场"),
                RuleBookText.CHAPTERS.stream().map(RuleBookText.Chapter::title).toList());
    }

    @Test void everyEntryOpensWithItsBoldHeading() {
        for (var chapter : RuleBookText.CHAPTERS) {
            assertFalse(chapter.epigraph().isBlank(), chapter.title());
            for (var entry : chapter.entries()) {
                var heading = entry.lines().getFirst().spans();
                assertEquals(1, heading.size(), chapter.title());
                assertEquals(RichText.Look.BOLD, ((RichText.Words) heading.getFirst()).look(), chapter.title());
            }
        }
    }

    /** The journal names no number: every figure a player needs is told where it applies, or by the round itself. */
    @Test void theJournalNamesNoNumber() {
        for (var chapter : RuleBookText.CHAPTERS) {
            var text = Stream.concat(Stream.of(chapter.title(), chapter.epigraph()),
                    chapter.entries().stream().flatMap(entry -> entry.lines().stream()).map(RichText.Line::text)).toList();
            for (var line : text) assertFalse(line.chars().anyMatch(Character::isDigit), line);
        }
    }

    /** The currencies and the totem stand inline in their own looks, as the merchants say them. */
    @Test void aCurrencyNamedInlineWearsItsLook() {
        for (var chapter : RuleBookText.CHAPTERS) {
            for (var entry : chapter.entries()) {
                for (var line : entry.lines()) {
                    var spans = line.spans();
                    for (int i = 0; i < spans.size(); i++) {
                        if (!(spans.get(i) instanceof RichText.Item item)) continue;
                        var named = (RichText.Words) spans.get(i + 1);
                        assertEquals(switch (item.icon()) {
                            case TOTEM -> RichText.Look.GILDED;
                            case MONSTER_COIN -> RichText.Look.COIN;
                            case EMERALD -> RichText.Look.EMERALD;
                            default -> fail("Only a currency or the totem stands inline: " + item.icon());
                        }, named.look(), line.text());
                    }
                }
            }
        }
    }

    @Test void aChapterNeedsAnInlineIconAndEntriesWithHeadings() {
        var entry = RichText.beside(RichText.Icon.BONE, RichText.line(RichText.bold("标题")), RichText.words("正文"));
        assertThrows(IllegalArgumentException.class, () -> new RuleBookText.Chapter("章", RichText.Icon.SHIELD, "题记", List.of(entry)));
        assertThrows(IllegalArgumentException.class, () -> new RuleBookText.Chapter("章", RichText.Icon.BONE, "题记", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new RuleBookText.Chapter("章", RichText.Icon.BONE, "题记",
                List.of(RichText.says("没有图标"))));
    }
}
