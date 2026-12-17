package dev.rushorrot.notice;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.RulesVersion;
import dev.rushorrot.core.record.SeasonEdition;
import java.util.List;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.Test;

/** The two lines that tell of a season the rules opened (docs/plan/赛季与版本升级.md, section 4). */
class SeasonNoticesTest {
    private static final SeasonEdition THIRD = new SeasonEdition(3, "0.2.0+mc26.3", "0.2.0", true);

    private static Optional<Style> style(Component line, String part) {
        return line.visit((style, text) -> text.equals(part) ? Optional.of(style) : Optional.<Style>empty(), Style.EMPTY);
    }

    @Test void theLinesNameTheReleaseAndSeasonThenLinkTheSeasonsRules() {
        var lines = SeasonNotices.lines(THIRD);
        assertEquals(List.of("系统：「怪猎速通」模组已经升级到 v0.2.0，自动开启第 3 赛季", "系统：该版本的模组规则可见这里"),
                lines.stream().map(Component::getString).toList());
        var white = TextColor.fromLegacyFormat(ChatFormatting.WHITE);
        var gray = TextColor.fromLegacyFormat(ChatFormatting.GRAY);
        for (var line : lines) {
            assertEquals(white, style(line, "系统：").orElseThrow().getColor(), "The speaker is white, as the dusk pact's lessons");
        }
        assertEquals(gray, style(lines.getFirst(), "「怪猎速通」模组已经升级到 v0.2.0，自动开启第 3 赛季").orElseThrow().getColor());
        assertEquals(gray, style(lines.get(1), "该版本的模组规则可见").orElseThrow().getColor());
        var link = style(lines.get(1), SeasonNotices.LINK).orElseThrow();
        assertEquals(TextColor.fromLegacyFormat(ChatFormatting.AQUA), link.getColor());
        assertTrue(link.isUnderlined());
        assertEquals(new ClickEvent.OpenUrl(RulesVersion.url("0.2.0")), link.getClickEvent());
        var hover = assertInstanceOf(HoverEvent.ShowText.class, link.getHoverEvent());
        assertEquals("在浏览器打开：" + RulesVersion.SHEET_TEXT + "（0.2.0 版）", hover.value().getString(), "Mouse-over names the sheet and the version");
    }

    @Test void theLinkFollowsTheSeasonsOwnRulesNotThisBuilds() {
        var older = new SeasonEdition(2, "0.1.5", "0.1.5 修订", true);
        var lines = SeasonNotices.lines(older);
        assertEquals("系统：「怪猎速通」模组已经升级到 v0.1.5，自动开启第 2 赛季", lines.getFirst().getString());
        assertEquals(new ClickEvent.OpenUrl(RulesVersion.url("0.1.5 修订")), style(lines.get(1), SeasonNotices.LINK).orElseThrow().getClickEvent());
    }
}
