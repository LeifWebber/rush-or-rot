package dev.rushorrot.core.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.PackManifest;
import dev.rushorrot.core.lobby.plan.PageButton;
import dev.rushorrot.core.lobby.plan.PersonPage;
import dev.rushorrot.core.round.PlayerSkin;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CreditsEditTest {
    private static final Credit ALEX = new Credit("Alex", "Alex", new UUID(0, 1), new PlayerSkin("skin", "sig"));
    private static final Credit BEA = new Credit("Bea", "Bea", new UUID(0, 2), null), CY = new Credit("Cy", "Cy", new UUID(0, 3), null);
    private static final PackCredits CREDITS = new PackCredits(List.of(ALEX), List.of(BEA, CY));

    @Test void aNicknameAndAPlayerNameAreTypedApart() {
        var added = CreditsEdit.add(CREDITS, " 三葉Leaves ", "3Leaves", false);
        assertFalse(added.refused());
        assertEquals(new Credit("三葉Leaves", "3Leaves", null, null), added.credits().coauthors().getLast());
        assertEquals(new Credit("3Leaves", "3Leaves", null, null), CreditsEdit.add(CREDITS, "", "@3Leaves", true).credits().authors().getLast(),
                "no nickname shows the player name; a typed @ is dropped");
        assertEquals(new Credit("只有昵称", null, null, null), CreditsEdit.add(CREDITS, "只有昵称", " ", true).credits().authors().getLast());
        assertEquals(new Credit("a b", null, null, null), CreditsEdit.add(CREDITS, "a\nb§", "", true).credits().authors().getLast(), "typed text is cleaned");
    }

    @Test void whatCannotBeKeptIsRefusedNotCut() {
        assertTrue(CreditsEdit.add(CREDITS, "", "", true).refused());
        assertTrue(CreditsEdit.add(CREDITS, "小叶", "叶子", true).refused(), "not a player name");
        assertTrue(CreditsEdit.add(CREDITS, "小叶", "a b", true).refused());
        assertTrue(CreditsEdit.add(CREDITS, "小叶", "x".repeat(17), true).refused());
        assertTrue(CreditsEdit.add(CREDITS, "名".repeat(PackManifest.MAX_AUTHOR_LENGTH + 1), "", true).refused());
        assertFalse(CreditsEdit.add(CREDITS, "名".repeat(PackManifest.MAX_AUTHOR_LENGTH), "", true).refused());
        assertTrue(CreditsEdit.add(CREDITS, "另一个名字", "alex", false).refused(), "the same player twice, whatever the case");
        assertTrue(CreditsEdit.add(CREDITS, "Bea", "", true).refused(), "written alike");
        assertSame(CREDITS, CreditsEdit.add(CREDITS, "", "", true).credits(), "a refusal changes nothing");
        var full = new ArrayList<Credit>();
        for (int i = 0; i < PackManifest.MAX_AUTHORS; i++) full.add(new Credit("人" + i, null, null, null));
        assertTrue(CreditsEdit.add(new PackCredits(full, List.of()), "多一位", "", true).refused());
    }

    @Test void aChangedPersonKeepsTheirPlayerWhileThePlayerNameStays() {
        var renamed = CreditsEdit.change(CREDITS, ALEX, "小A", "alex", true).credits();
        assertEquals(List.of(new Credit("小A", "alex", ALEX.id(), ALEX.skin())), renamed.authors(), "in place, the same player");
        var other = CreditsEdit.change(CREDITS, ALEX, "小A", "Someone", true).credits();
        assertEquals(new Credit("小A", "Someone", null, null), other.authors().getFirst(), "another player name is looked up afresh");
        assertNull(CreditsEdit.change(CREDITS, ALEX, "小A", "", true).credits().authors().getFirst().id(), "no player name: nobody to find");
        assertFalse(CreditsEdit.change(CREDITS, BEA, "Bea", "Bea", false).refused(), "saving a person as they are clashes with nobody");
        assertTrue(CreditsEdit.change(CREDITS, BEA, "Bea", "Cy", false).refused(), "but taking somebody else's player does");
    }

    @Test void changingTheRoleMovesToTheOtherGroup() {
        var promoted = CreditsEdit.change(CREDITS, CY, "Cy", "Cy", true).credits();
        assertEquals(List.of(ALEX, CY), promoted.authors());
        assertEquals(List.of(BEA), promoted.coauthors());
        var kept = CreditsEdit.change(CREDITS, BEA, "B", "Bea", false).credits();
        assertEquals(List.of("B", "Cy"), kept.coauthors().stream().map(Credit::name).toList(), "the same role keeps the place");
        assertTrue(CreditsEdit.author(CREDITS, ALEX));
        assertFalse(CreditsEdit.author(CREDITS, BEA));
    }

    @Test void removingAndMovingForward() {
        assertEquals(new PackCredits(List.of(), List.of(BEA, CY)), CreditsEdit.remove(CREDITS, ALEX).credits());
        assertEquals(List.of(CY, BEA), CreditsEdit.forward(CREDITS, CY).credits().coauthors());
        assertEquals(CREDITS, CreditsEdit.forward(CREDITS, BEA).credits(), "the first co-author stays a co-author");
        assertEquals(CREDITS, CreditsEdit.forward(CREDITS, ALEX).credits());
    }

    @Test void somebodyAlreadyChangedOrGoneIsRefused() {
        var stale = new Credit("Alex", "Alex", null, null);
        assertEquals(CreditsEdit.GONE, CreditsEdit.change(CREDITS, stale, "x", "", true).refusal());
        assertEquals(CreditsEdit.GONE, CreditsEdit.remove(CREDITS, stale).refusal());
        assertEquals(CreditsEdit.GONE, CreditsEdit.forward(CREDITS, stale).refusal());
    }

    @Test void typedTextIsCleaned() {
        assertEquals("a b", InfoText.line(" a\nb\u0007 "));
        assertEquals("一行\n\n二行", InfoText.text("一行  \r\n\n二行§"));
    }

    @Test void editingSomebodyKeepsTheirPage() {
        var page = new PersonPage("粉丝群", List.of(PageButton.copy("复制群号", "123456")));
        var paged = BEA.withPage(page);
        var credits = new PackCredits(List.of(ALEX), List.of(paged, CY));
        var renamed = CreditsEdit.change(credits, paged, "小B", "Bea", false).credits().coauthors().getFirst();
        assertEquals(page, renamed.page(), "a new nickname");
        assertEquals(BEA.id(), renamed.id());
        var other = CreditsEdit.change(credits, paged, "小B", "Bea2", true).credits().authors().getLast();
        assertEquals(page, other.page(), "another player name, and moved to the authors");
        assertNull(other.id());
        var moved = CreditsEdit.forward(credits, CY).credits().coauthors();
        assertEquals(List.of(CY, paged), moved, "moving somebody else keeps the page where it was");
        assertEquals(page, DraftCredits.published(new PackCredits(List.of(new Credit("x", "x", null, new dev.rushorrot.core.round.PlayerSkin("s", null), page)), List.of()))
                .authors().getFirst().page(), "a credit nobody was found for keeps its page");
    }

    @Test void aPersonsPageIsChangedInPlaceAndCheckedFirst() {
        var page = new PersonPage("欢迎来玩", List.of(PageButton.url("B 站", "https://space.bilibili.com/1"), PageButton.copy("群号", "123")));
        var changed = CreditsEdit.page(CREDITS, BEA, page);
        assertFalse(changed.refused());
        assertEquals(List.of(BEA.withPage(page), CY), changed.credits().coauthors(), "in place, the rest untouched");
        assertEquals(List.of(ALEX), changed.credits().authors());
        assertEquals(BEA.withPage(page), changed.person(), "the outcome names whom it changed");
        assertEquals(BEA.id(), changed.person().id(), "the player found stays");

        var http = CreditsEdit.page(CREDITS, BEA, new PersonPage("", List.of(PageButton.url("站", "http://example.com"))));
        assertTrue(http.refused());
        assertTrue(http.refusal().contains("第 1 个按钮") && http.refusal().contains("https://"), http.refusal());
        assertSame(CREDITS, http.credits(), "a refusal changes nothing");
        assertEquals(CreditsEdit.GONE, CreditsEdit.page(CREDITS, new Credit("不在", null, null, null), page).refusal());
        assertTrue(CreditsEdit.page(CREDITS, BEA, PersonPage.EMPTY).credits().coauthors().getFirst().page().isEmpty(), "an empty page clears it");
    }

    @Test void addingAndChangingNameWhomTheyPut() {
        assertEquals(new Credit("新人", "NewOne", null, null), CreditsEdit.add(CREDITS, "新人", "NewOne", false).person());
        assertEquals(new Credit("阿碧", "Bea", BEA.id(), null), CreditsEdit.change(CREDITS, BEA, "阿碧", "Bea", false).person());
        assertNull(CreditsEdit.remove(CREDITS, BEA).person());
        assertNull(CreditsEdit.add(CREDITS, "", "", true).person());
    }
}
