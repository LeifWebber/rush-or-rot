package dev.rushorrot.notice;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.junit.jupiter.api.Test;

/** The totem's name wears gold at every outlet; everything else is drawn as before (issue #110). */
class NoticesTest {
    private static final Style BODY = Style.EMPTY.withColor(ChatFormatting.GRAY).withItalic(false);
    private static final Style KEY = Style.EMPTY.withColor(ChatFormatting.WHITE).withItalic(false);
    private static final Style NAME = KEY.withBold(true);
    private static final Style SEPARATOR = Style.EMPTY.withColor(ChatFormatting.DARK_GRAY).withItalic(false);
    private static final Style COIN = Style.EMPTY.withColor(ChatFormatting.LIGHT_PURPLE).withItalic(false);
    private static final TextColor GOLD = TextColor.fromLegacyFormat(ChatFormatting.GOLD);

    /** The totem's name: gold, and showing what it does on mouse-over wherever it is drawn with a mouse. */
    private static Style gold(Style base) { return base.withColor(GOLD).withHoverEvent(new HoverEvent.ShowText(Notices.totemHover())); }

    private static MutableComponent run(String text, Style style) { return Component.literal(text).setStyle(style); }

    private static MutableComponent joined(Component... parts) {
        var out = Component.empty();
        for (var part : parts) out.append(part);
        return out;
    }

    @Test void textWithoutTheTermIsDrawnExactlyAsBefore() {
        assertEquals(joined(run("你有 ", BODY), run("3", KEY), run(" 枚", BODY), run("怪物币", COIN), run(" ", BODY),
                run("·", SEPARATOR), run(" ", BODY), run("Alex", NAME), run(" 来了", BODY)),
                Notices.format("你有 " + Notices.key(3) + " 枚" + Notices.COINS + " · " + Notices.name("Alex") + " 来了"));
        assertEquals(run("集结区 · 3 人", KEY), Notices.bar("集结区 · **3** 人"));
        assertEquals(run("集结区", BODY), Notices.styled("集结区", BODY));
    }

    @Test void theTermInBodyTextIsGoldAndTheRestKeepsItsStyle() {
        assertEquals(joined(run("获得", BODY), run(Notices.TOTEM, gold(BODY)), run(" ", BODY), run("·", SEPARATOR),
                run(" 拿在手上", BODY)), Notices.format("获得命运图腾 · 拿在手上"));
    }

    @Test void theTermInAKeyIsGoldToo() {
        assertEquals(joined(run("还剩 ", BODY), run("1 个", KEY), run(Notices.TOTEM, gold(KEY)), run("了", KEY)),
                Notices.format("还剩 **1 个命运图腾了**"));
    }

    @Test void everyOccurrenceIsGold() {
        assertEquals(joined(run(Notices.TOTEM, gold(BODY)), run("和", BODY), run(Notices.TOTEM, gold(BODY))),
                Notices.format("命运图腾和命运图腾"));
    }

    @Test void aPlayerNameIsNeverTheTerm() {
        assertEquals(joined(run("命运图腾", NAME), run(" 来了", BODY)), Notices.format("[[命运图腾]] 来了"));
    }

    @Test void aStatusBarStaysWhiteButForTheTerm() {
        var bar = Notices.bar("救场 · 找女巫换**命运图腾**");
        assertEquals(joined(run("救场 · 找女巫换", KEY), run(Notices.TOTEM, gold(KEY))), bar);
        assertEquals("救场 · 找女巫换命运图腾", bar.getString());
    }

    @Test void styledTextOutsideTheMarkupGildsTheTermOnly() {
        assertEquals(run(Notices.TOTEM, gold(Style.EMPTY)), Notices.styled(Notices.TOTEM, Style.EMPTY));
        var line = Notices.styled("险些丧命，靠命运图腾挺了过来", Style.EMPTY);
        assertEquals(List.of(run("险些丧命，靠", Style.EMPTY), run(Notices.TOTEM, gold(Style.EMPTY)),
                run("挺了过来", Style.EMPTY)), line.getSiblings());
        assertEquals("险些丧命，靠命运图腾挺了过来", line.getString());
    }

    @Test void theMouseOverListsWhatTheTotemDoesOneLineEach() {
        assertEquals(String.join("\n", dev.rushorrot.core.round.TotemText.TIPS), Notices.totemHover().getString());
        // The gold name carries it in every outlet, so a chat line, a book page or a dialog needs nothing more.
        for (Component text : List.of(Notices.format("获得命运图腾"), Notices.bar("命运图腾"), Notices.styled("命运图腾", Style.EMPTY))) {
            var hovers = new java.util.ArrayList<HoverEvent>();
            text.visit((style, run) -> { if (style.getHoverEvent() != null) hovers.add(style.getHoverEvent()); return java.util.Optional.empty(); }, Style.EMPTY);
            assertEquals(List.of(new HoverEvent.ShowText(Notices.totemHover())), hovers);
        }
        // Nothing else gets one: a player who happens to bear the name, a warning line, other text.
        var none = new java.util.ArrayList<HoverEvent>();
        for (Component text : List.of(Notices.format("[[命运图腾]]"), Notices.format("集结区 · 3 人"), Notices.format(Notices.WARNING + "命运图腾")))
            text.visit((style, run) -> { if (style.getHoverEvent() != null) none.add(style.getHoverEvent()); return java.util.Optional.empty(); }, Style.EMPTY);
        assertEquals(List.of(), none);
    }

    @Test void plainTextStillDropsEveryMarker() {
        assertEquals("命运图腾 3", Notices.plain("命运图腾 *3*"));
        assertEquals("末地传送门", Notices.plain(Notices.END_PORTAL));
    }

    @Test void theMarkedEndPortalIsTheEndsPurpleAndOnlyWhereMarked() {
        var purple = BODY.withColor(TextColor.fromRgb(dev.rushorrot.locator.MarkerColors.END_PURPLE));
        assertEquals(joined(run("末地传送门", purple), run("位置已出现在你的定位栏", BODY)),
                Notices.format(Notices.END_PORTAL + "位置已出现在你的定位栏"));
        assertEquals(joined(run("定位栏上出现了更近的", BODY), run("末地传送门", purple)),
                Notices.format("定位栏上出现了更近的" + Notices.END_PORTAL));
        assertEquals(joined(run("这扇末地传送门", BODY)), Notices.format("这扇末地传送门"));
        assertEquals(run("末地传送门", KEY), Notices.bar(Notices.END_PORTAL));
    }

    @Test void theMarkedEmeraldsAreGreenAndOnlyWhereMarked() {
        var green = Style.EMPTY.withColor(ChatFormatting.GREEN).withItalic(false);
        assertEquals(joined(run("+", BODY), run("3", KEY), run(" ", BODY), run("绿宝石", green), run("（管理员发放）", BODY)),
                Notices.format("+" + Notices.key(3) + " " + Notices.EMERALDS + "（管理员发放）"));
        assertEquals(joined(run("一颗绿宝石", BODY)), Notices.format("一颗绿宝石"));
        assertEquals("剩下的 3 颗绿宝石", Notices.plain("剩下的 *3* 颗" + Notices.EMERALDS));
        assertFalse(Notices.plain("<<<<绿宝石>>>>").contains(Notices.EMERALDS), "No token survives plain");
    }

    @Test void anyOtherDoubleAngleTextStaysAsItIs() {
        assertEquals(joined(run("草稿 <<示例>> 已保存", BODY)), Notices.format("草稿 <<示例>> 已保存"));
        assertEquals("<<示例>>", Notices.plain("<<示例>>"));
        assertEquals("末地传送门", Notices.plain("<<<<末地传送门>>>>").replace("<", "").replace(">", ""));
        assertFalse(Notices.plain("<<<<末地传送门>>>>").contains(Notices.END_PORTAL), "No token survives plain");
        assertFalse(Notices.plain("<<末地·传送门>>").contains(Notices.END_PORTAL));
    }
}
