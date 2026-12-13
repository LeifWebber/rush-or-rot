package dev.rushorrot.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.WitchGuideText.*;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class WitchGuideTextTest {
    private static Stream<Words> words() {
        return WitchGuideText.PAGES.stream().flatMap(page -> page.blocks().stream())
                .flatMap(block -> block instanceof Paragraph paragraph ? paragraph.lines().stream() : Stream.empty())
                .flatMap(line -> line.spans().stream()).flatMap(span -> span instanceof Words w ? Stream.of(w) : Stream.empty());
    }

    @Test void theGuideHasFourPagesAndOnlyTheFirstGiggles() {
        assertEquals(4, WitchGuideText.PAGES.size());
        assertEquals(List.of(Optional.of(Cue.GIGGLE), Optional.empty(), Optional.empty(), Optional.empty()),
                WitchGuideText.PAGES.stream().map(Page::cue).toList());
    }

    @Test void theKeyPromisesStandOut() {
        assertEquals(List.of("你还能变回人类！", "而怪物币可以通过对人类造成伤害，或者被人类杀死获得。"),
                words().filter(w -> w.look() == Look.KEY).map(Words::text).toList());
    }

    @Test void theSecondPageShowsTheMonstersBesideTheWitch() {
        var heads = WitchGuideText.PAGES.get(1).blocks().stream()
                .flatMap(block -> block instanceof Paragraph paragraph ? paragraph.lines().stream() : Stream.empty())
                .flatMap(line -> line.spans().stream()).flatMap(span -> span instanceof Face f ? Stream.of(f.head()) : Stream.empty()).toList();
        assertEquals(List.of(Head.ZOMBIE, Head.SKELETON, Head.CREEPER), heads);
        assertTrue(words().anyMatch(w -> w.text().equals("你可以右键我旁边的几个家伙，")));
    }

    @Test void theThirdPageDrawsThePiglinAndSendsTheEmeraldsToTheTrader() {
        var spans = WitchGuideText.PAGES.get(2).blocks().stream()
                .flatMap(block -> block instanceof Paragraph paragraph ? paragraph.lines().stream() : Stream.empty())
                .flatMap(line -> line.spans().stream()).toList();
        assertTrue(spans.contains(new Face(Head.PIGLIN)));
        assertEquals(List.of(Optional.of(WitchGuideText.Icon.MONSTER_COIN), Optional.of(WitchGuideText.Icon.EMERALD)),
                WitchGuideText.PAGES.get(2).blocks().stream()
                        .flatMap(block -> block instanceof Paragraph paragraph && paragraph.icon().isPresent() ? Stream.of(paragraph.icon()) : Stream.empty())
                        .toList());
        assertTrue(spans.contains(new Words("首先，我只收怪物币", Look.PLAIN)));
        assertTrue(spans.contains(new Words("在我这里买东西，我会", Look.PLAIN)));
        assertTrue(spans.contains(new Words("回给你一些绿宝石当赠礼", Look.GILDED)));
        assertTrue(spans.contains(new Words("绿宝石拿去找流浪商人，能换", Look.PLAIN)));
        assertTrue(spans.contains(new Words("复生图腾", Look.BOLD)));
        assertTrue(words().noneMatch(w -> w.text().contains("累计消费")), "The spending threshold is gone");
        assertTrue(words().noneMatch(w -> w.text().contains("猪灵")));
    }

    @Test void theSecondPageKeepsItsOpeningOnOneLine() {
        assertTrue(words().anyMatch(w -> w.text().equals("但是没关系，事情还没结束！")));
    }

    @Test void theLastPageIsJustTheFarewell() {
        assertEquals(List.of(new Paragraph(Optional.empty(), List.of(new Line(List.of(new Words("购物愉快 o.O", Look.PLAIN)))))),
                WitchGuideText.PAGES.getLast().blocks());
    }
}
