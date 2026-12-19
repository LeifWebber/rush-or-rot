package dev.rushorrot.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.Figure;
import dev.rushorrot.core.lobby.plan.LobbyFunction;
import dev.rushorrot.core.lobby.plan.PageButton;
import dev.rushorrot.core.lobby.plan.PersonPage;
import dev.rushorrot.core.lobby.plan.StandLook;
import dev.rushorrot.core.lobby.plan.StandPose;
import dev.rushorrot.core.lobby.plan.StandStyle;
import dev.rushorrot.lobby.pack.StandData;
import java.util.List;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

/** The person stand dialogs' boxes as a client sends them, and what saving them keeps or refuses (design 自定义假人 6.2). */
class StandFormTest {
    private static final UUID LEAF = new UUID(4, 2);
    private static final PersonPage PAGE = new PersonPage("你好", List.of(PageButton.copy("群号", "123")));
    private static final StandData FIGURE = new StandData(StandStyle.DEFAULT.withSlot(StandStyle.HEAD, "{\"id\":\"minecraft:diamond_helmet\"}"),
            new Credit("", "Leaf", LEAF, null, PAGE), "");

    private static CompoundTag typed(String... pairs) {
        var tag = new CompoundTag();
        for (int i = 0; i < pairs.length; i += 2) tag.putString(pairs[i], pairs[i + 1]);
        return tag;
    }

    @Test void aFiguresBoxesBecomeItsSettings() {
        var shown = StandForm.of(FIGURE);
        var values = typed(StandForm.NICKNAME, " 小叶 ", StandForm.DETAIL, "服主", StandForm.LOOK, "head", StandForm.POSE, "sleeping");
        values.putBoolean(StandForm.HITTABLE, false);
        var saved = StandForm.read(values, shown).apply(FIGURE, shown, true);
        assertNull(saved.refusal());
        assertEquals(new Credit("小叶", "Leaf", LEAF, null, PAGE), saved.data().who(), "the player found and the page stay");
        assertEquals("服主", saved.data().detail());
        assertEquals(StandLook.HEAD, saved.data().style().look());
        assertFalse(saved.data().style().hittable());
        assertEquals(StandPose.SLEEPING, saved.data().style().pose());
        assertEquals(FIGURE.style().gear(), saved.data().style().gear(), "the gear is not the page's to change");
        assertFalse(saved.newAccount());
    }

    @Test void aNewPlayerNameForgetsThePlayerFoundForTheOldOne() {
        var shown = StandForm.of(FIGURE);
        var saved = StandForm.read(typed(StandForm.ACCOUNT, "@Other"), shown).apply(FIGURE, shown, true);
        assertEquals("Other", saved.data().who().account(), "a typed @ is dropped");
        assertNull(saved.data().who().id(), "never a new name with the old UUID");
        assertTrue(saved.newAccount());
        var cleared = StandForm.read(typed(StandForm.ACCOUNT, "  "), shown).apply(FIGURE, shown, true);
        assertNull(cleared.data().who().account());
        assertNull(cleared.data().who().id());
        assertFalse(cleared.newAccount(), "nobody to look for");
    }

    @Test void onlyTheBoxesChangedFromThePageAreSaved() {
        var shown = StandForm.of(FIGURE);
        // Meanwhile somebody else named the figure and turned it to look with its head only.
        var meanwhile = FIGURE.withWho(new Credit("别人起的", "Leaf", LEAF, null, PAGE)).withStyle(FIGURE.style().withLook(StandLook.HEAD));
        var values = typed(StandForm.DETAIL, "新说明");
        var saved = StandForm.read(values, shown).apply(meanwhile, shown, true);
        assertEquals("别人起的", saved.data().who().name());
        assertEquals(StandLook.HEAD, saved.data().style().look());
        assertEquals("新说明", saved.data().detail());
    }

    @Test void savingJudgesWhatWasTypedAgainstThePageItWasOpenedOver() {
        var base = StandForm.of(FIGURE);
        assertEquals(StandForm.Saved.UNCHANGED, StandForm.read(new CompoundTag(), base).save(FIGURE, base, true), "Esc writes nothing");
        // Nothing typed differs, so nothing is written, even over what somebody else saved since.
        var meanwhile = FIGURE.withDetail("别人写的");
        assertEquals(SaveOutcome.UNCHANGED, StandForm.read(new CompoundTag(), base).save(meanwhile, base, true).outcome());

        var mine = StandForm.read(typed(StandForm.NICKNAME, "小叶"), base);
        var untouched = mine.save(FIGURE, base, true);
        assertEquals(SaveOutcome.SAVED, untouched.outcome());
        assertEquals("小叶", untouched.data().who().name());

        var merged = mine.save(meanwhile, base, true);
        assertEquals(SaveOutcome.SAVED, merged.outcome(), "another box changed meanwhile is kept, mine written");
        assertEquals("小叶", merged.data().who().name());
        assertEquals("别人写的", merged.data().detail());

        var renamed = FIGURE.withWho(new Credit("别人起的", "Leaf", LEAF, null, PAGE));
        var clash = mine.save(renamed, base, true);
        assertEquals(SaveOutcome.STALE, clash.outcome(), "the same box changed by both is refused");
        assertEquals(SaveOutcome.STALE_TEXT, clash.refusal());
        assertNull(clash.data());

        var styled = FIGURE.withStyle(FIGURE.style().withPose(StandPose.SLEEPING));
        var posed = StandForm.read(typed(StandForm.POSE, "crouching"), base);
        assertEquals(SaveOutcome.STALE, posed.save(styled, base, false).outcome(), "an author's stand too");
        assertEquals(SaveOutcome.SAVED, StandForm.read(typed(StandForm.LOOK, "head"), base).save(styled, base, false).outcome());
        // An author's stand has no person boxes: what they would say is not compared.
        assertEquals(SaveOutcome.UNCHANGED, mine.save(FIGURE, base, false).outcome());

        var refused = StandForm.read(typed(StandForm.NICKNAME, "名".repeat(Figure.MAX_NAME + 1)), base).save(FIGURE, base, true);
        assertEquals(SaveOutcome.REFUSED, refused.outcome());
    }

    @Test void aPageSavedMeanwhileIsNeverUndone() {
        var base = PageForm.of(PAGE);
        assertEquals(PageForm.Read.UNCHANGED, PageForm.read(new CompoundTag(), base).save(base, PAGE), "Esc writes nothing");
        var theirs = new PersonPage("别人写的", PAGE.buttons());
        assertEquals(SaveOutcome.UNCHANGED, PageForm.read(new CompoundTag(), base).save(base, theirs).outcome(), "nor over theirs");

        var mine = PageForm.read(typed(PageForm.label(0), "QQ 群"), base);
        var saved = mine.save(base, PAGE);
        assertEquals(SaveOutcome.SAVED, saved.outcome());
        assertEquals(new PersonPage("你好", List.of(PageButton.copy("QQ 群", "123"))), saved.page());

        var stale = mine.save(base, theirs);
        assertEquals(SaveOutcome.STALE, stale.outcome(), "the page is one thing: no merging row by row");
        assertEquals(SaveOutcome.STALE_TEXT, stale.refusal());

        assertEquals(SaveOutcome.UNCHANGED, PageForm.read(typed(PageForm.TEXT, " 你好 "), base).save(base, PAGE).outcome(),
                "boxes typed differently that make the same page write nothing");
        assertEquals(SaveOutcome.REFUSED, PageForm.read(typed(PageForm.value(0), ""), base).save(base, PAGE).outcome());
    }

    @Test void whatCannotBeKeptIsRefusedAsTyped() {
        var shown = StandForm.of(FIGURE);
        var typed = StandForm.read(typed(StandForm.NICKNAME, "名".repeat(Figure.MAX_NAME + 1), StandForm.ACCOUNT, "a b"), shown);
        var saved = typed.apply(FIGURE, shown, true);
        assertNull(saved.data());
        assertTrue(saved.refusal().contains("游戏 ID") && saved.refusal().contains("昵称最多"), saved.refusal());
        assertEquals("名".repeat(Figure.MAX_NAME + 1), typed.nickname(), "kept as typed for the page to show again");
        assertNotNull(StandForm.read(typed(StandForm.DETAIL, "a§b"), shown).apply(FIGURE, shown, true).refusal(), "no formatting codes");
    }

    @Test void anAuthorsStandTakesItsStyleOnly() {
        var shown = StandForm.of(StandData.NONE);
        var values = typed(StandForm.ACCOUNT, "Somebody", StandForm.POSE, "crouching", StandForm.LOOK, "nonsense");
        var saved = StandForm.read(values, shown).apply(StandData.NONE, shown, false);
        assertEquals(Figure.NOBODY, saved.data().who(), "an author stand shows whom the credits put there");
        assertEquals(StandPose.CROUCHING, saved.data().style().pose());
        assertEquals(StandLook.BODY, saved.data().style().look(), "an option no box offers is what the page showed");
    }

    @Test void aMarkerDescribesWhoAndHow() {
        var lines = StandForm.describe(FIGURE.withWho(FIGURE.who().withPage(PersonPage.EMPTY)).withStyle(FIGURE.style().withPose(StandPose.SWIMMING)),
                LobbyFunction.FIGURE_SLOT, true);
        assertEquals(List.of("站谁：Leaf · 已找到这个玩家", "样式：不转（趴下时不看人） · 可以击打 · 趴下 · 1 件装备", "说明页面：空，右键没有反应"), lines);
        var author = StandData.NONE.withStyle(StandStyle.DEFAULT.withSlot(StandStyle.MAIN_HAND, "{}"));
        assertEquals(List.of("样式：头和身子都转 · 可以击打 · 站立 · 没有装备"), StandForm.describe(author, LobbyFunction.AUTHOR_SLOT, true),
                "an author's main hand holds their book");
    }

    // ---- The page editor ----

    @Test void thePageEditorsRowsBecomeButtons() {
        var shown = PageForm.of(PersonPage.EMPTY);
        var values = typed(PageForm.TEXT, "  第一行\r\n第二行  ", PageForm.label(0), " B 站 ", PageForm.value(0), "https://space.bilibili.com/1 ",
                PageForm.label(2), "群号", PageForm.kind(2), "copy", PageForm.value(2), "123456");
        var read = PageForm.read(values, shown).page();
        assertNull(read.refusal());
        assertEquals(new PersonPage("第一行\n第二行", List.of(PageButton.url("B 站", "https://space.bilibili.com/1"), PageButton.copy("群号", "123456"))),
                read.page(), "an empty row is no button");
        assertEquals(PersonPage.EMPTY, PageForm.read(new CompoundTag(), shown).page().page());
        var page = read.page();
        assertEquals(page, PageForm.read(new CompoundTag(), PageForm.of(page)).page().page(), "a page shown and saved unchanged stays");
    }

    @Test void thePageEditorRefusesRatherThanCuts() {
        var shown = PageForm.of(PersonPage.EMPTY);
        var typed = PageForm.read(typed(PageForm.label(1), "官网", PageForm.value(1), "http://example.com",
                PageForm.label(3), "", PageForm.kind(3), "copy", PageForm.value(3), "没名字"), shown);
        var read = typed.page();
        assertNull(read.page());
        assertTrue(read.refusal().contains("第 2 行按钮：网址必须以 https:// 开头"), read.refusal());
        assertTrue(read.refusal().contains("第 4 行按钮：按钮名称不能是空的"), read.refusal());
        assertEquals("http://example.com", typed.rows().get(1).value(), "kept as typed for the page to show again");
        assertNotNull(PageForm.read(typed(PageForm.TEXT, "字".repeat(PersonPage.MAX_TEXT + 1)), shown).page().refusal());
    }
}
