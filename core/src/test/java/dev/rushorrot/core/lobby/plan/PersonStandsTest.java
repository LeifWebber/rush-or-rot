package dev.rushorrot.core.lobby.plan;

import static dev.rushorrot.core.lobby.plan.LobbyFunction.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.record.FinisherLook;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The person stands' data (design 自定义假人): styles, pages, figures, and how a plan and a pack carry them. */
class PersonStandsTest {
    private static final PageButton SITE = PageButton.url("个人网站", "https://oksanye.com");
    private static final PageButton GROUP = PageButton.copy("复制群号", "123456");

    // ---- StandStyle ----

    @Test void styleIdsAreStable() {
        assertEquals(List.of("still", "head", "body"), java.util.Arrays.stream(StandLook.values()).map(l -> l.id).toList());
        assertEquals(List.of("standing", "crouching", "swimming", "gliding", "sleeping"), java.util.Arrays.stream(StandPose.values()).map(p -> p.id).toList());
        assertEquals(List.of("站立", "潜行", "趴下", "滑翔", "躺下"), java.util.Arrays.stream(StandPose.values()).map(p -> p.displayName).toList());
        for (var l : StandLook.values()) assertEquals(l, StandLook.byId(l.id).orElseThrow());
        for (var p : StandPose.values()) assertEquals(p, StandPose.byId(p.id).orElseThrow());
        assertTrue(StandPose.byId("fall_flying").isEmpty());
        assertEquals(List.of(StandPose.STANDING, StandPose.CROUCHING), java.util.Arrays.stream(StandPose.values()).filter(StandPose::upright).toList());
    }

    @Test void aStyleHoldsSixSlotsAndOnlyUprightPosesLook() {
        var style = StandStyle.DEFAULT;
        assertEquals(new StandStyle(StandLook.BODY, true, StandPose.STANDING, Collections.nCopies(6, null)), style);
        assertTrue(style.isDefault());
        assertFalse(style.wearsAnything());
        assertEquals(StandLook.HEAD, style.withLook(StandLook.HEAD).effectiveLook());
        assertEquals(StandLook.HEAD, style.withLook(StandLook.HEAD).withPose(StandPose.CROUCHING).effectiveLook());
        for (var lying : List.of(StandPose.SWIMMING, StandPose.GLIDING, StandPose.SLEEPING))
            assertEquals(StandLook.STILL, style.withPose(lying).effectiveLook(), lying.id);
        assertFalse(style.withHittable(false).isDefault());
        var worn = style.withSlot(StandStyle.HEAD, "{\"id\":\"minecraft:diamond_helmet\"}");
        assertTrue(worn.wearsAnything());
        assertEquals("{\"id\":\"minecraft:diamond_helmet\"}", worn.gear().getFirst());
        assertNull(worn.withSlot(StandStyle.HEAD, "").gear().getFirst(), "an empty text is an empty slot");
        assertThrows(IllegalArgumentException.class, () -> style.withGear(List.of("a")));
        assertThrows(IllegalArgumentException.class, () -> style.withSlot(0, "x".repeat(FinisherLook.MAX_ITEM_BYTES + 1)));
        assertFalse(StandStyle.fits("名".repeat(FinisherLook.MAX_ITEM_BYTES / 3 + 1)), "bytes, not characters");
        var book = style.withSlot(StandStyle.MAIN_HAND, "book");
        var copied = book.withGearBesidesMainHand(List.of("h", "c", "l", "f", "sword", "shield"));
        assertEquals(java.util.Arrays.asList("h", "c", "l", "f", "book", "shield"), copied.gear(), "an author keeps the book in hand");
    }

    // ---- PersonPage ----

    @Test void aFittingPageHasNoProblems() {
        var page = new PersonPage("感谢游玩\n喜欢的话点个 Star", List.of(SITE, GROUP));
        assertEquals(List.of(), page.problems());
        assertEquals(page, page.sanitized());
        assertEquals("oksanye.com", SITE.host());
        assertNull(GROUP.host());
        assertEquals(List.of(SITE), page.links());
        assertTrue(PersonPage.EMPTY.isEmpty());
        assertTrue(new PersonPage(" \n", List.of()).isEmpty());
        assertFalse(new PersonPage("", List.of(GROUP)).isEmpty());
        assertEquals(PersonPage.EMPTY, new PersonPage(null, null));
    }

    @Test void theTextIsCountedInCodePoints() {
        var emoji = "😀";
        var exactly = emoji.repeat(PersonPage.MAX_TEXT);
        assertEquals(List.of(), new PersonPage(exactly, List.of()).problems(), "500 code points, 1000 chars");
        var over = exactly + "a";
        assertEquals(1, new PersonPage(over, List.of()).problems().size());
        var cut = new PersonPage(over, List.of()).sanitized().text();
        assertEquals(exactly, cut, "cut at 500 code points, no surrogate pair split");
        assertEquals(PersonPage.MAX_TEXT, cut.codePointCount(0, cut.length()));
        var mixed = "a".repeat(499) + emoji + "b";
        assertEquals("a".repeat(499) + emoji, new PersonPage(mixed, List.of()).sanitized().text());
    }

    @Test void controlCharactersLeaveTheTextButLineBreaksStay() {
        var page = new PersonPage("第一行\r\n第二行\u0007§c红", List.of());
        assertFalse(page.problems().isEmpty());
        assertEquals("第一行\n第二行c红", page.sanitized().text());
    }

    @Test void buttonRules() {
        assertEquals(List.of(), PageButton.url("a", "https://a.b/c?d=e#f").problems());
        assertFalse(PageButton.url("a", "http://a.b").valid(), "plain http");
        assertFalse(PageButton.url("a", "https://").valid(), "no host");
        assertFalse(PageButton.url("a", "https:///path").valid(), "no host");
        assertFalse(PageButton.url("a", "https://a.b/c d").valid(), "whitespace");
        assertFalse(PageButton.url("a", "https://a.b/\tc").valid(), "control");
        assertFalse(PageButton.url("a", "javascript:alert(1)").valid());
        assertFalse(PageButton.url("a", "HTTPS://a.b").valid(), "the scheme as written");
        var longest = "https://a.b/" + "x".repeat(PageButton.MAX_URL - "https://a.b/".length());
        assertTrue(PageButton.url("a", longest).valid());
        assertFalse(PageButton.url("a", longest + "x").valid());
        assertFalse(PageButton.url("", "https://a.b").valid(), "a label is needed");
        assertFalse(PageButton.url("  ", "https://a.b").valid());
        assertTrue(PageButton.url("名".repeat(16), "https://a.b").valid());
        assertFalse(PageButton.url("名".repeat(17), "https://a.b").valid());
        assertTrue(PageButton.copy("群号", "1".repeat(100)).valid());
        assertFalse(PageButton.copy("群号", "1".repeat(101)).valid());
        assertFalse(PageButton.copy("群号", "").valid());
        assertFalse(PageButton.copy("群号", "1\n2").valid());
        assertEquals(new PageButton("", PageButton.Kind.COPY, ""), new PageButton(null, PageButton.Kind.COPY, null));
    }

    @Test void aPageOfFiveButtonsIsRefusedOrCutToFour() {
        var five = List.of(SITE, GROUP, PageButton.url("B 站", "https://space.bilibili.com/515054976"),
                PageButton.url("GitHub", "https://github.com/LeifWebber/rush-or-rot"), PageButton.copy("五", "5"));
        var page = new PersonPage("", five);
        assertEquals(List.of("按钮最多 4 个，现在 5 个"), page.problems());
        assertEquals(five.subList(0, 4), page.sanitized().buttons());
        var broken = new PersonPage("", List.of(PageButton.url("坏", "http://x.y"), SITE, PageButton.copy("", "1"), GROUP));
        assertEquals(2, broken.problems().size());
        assertTrue(broken.problems().getFirst().startsWith("第 1 个按钮："), broken.problems().toString());
        assertEquals(List.of(SITE, GROUP), broken.sanitized().buttons(), "broken buttons go, the rest stay in order");
    }

    // ---- Figure and Credit ----

    @Test void aFigureIsTitledByItsNicknameElseItsPlayerName() {
        var at = new Point(0.5, 65, 0.5, 0);
        assertEquals("小叶", new Figure(at, new Credit("小叶", "LeifWebber", null, null), "").title());
        assertEquals("LeifWebber", new Figure(at, new Credit("", "LeifWebber", null, null), null).title());
        var nobody = new Figure(at, null, null);
        assertEquals("", nobody.title());
        assertTrue(nobody.anonymous());
        assertEquals("", nobody.detail());
        assertEquals(List.of(), new Figure(at, new Credit("名".repeat(32), "a_b", null, null), "说".repeat(32)).problems());
        assertEquals(3, new Figure(at, new Credit("名".repeat(33), "a b", null, null), "说".repeat(33)).problems().size());
        var sanitized = new Figure(at, new Credit("名".repeat(40) + "§", "a b", null, null, new PersonPage("x\u0000", List.of())), "说\n".repeat(20)).sanitized();
        assertEquals("名".repeat(32), sanitized.who().name());
        assertNull(sanitized.who().account());
        var nameless = Figure.sanitized(new Credit("村长", null, new UUID(1, 2), new dev.rushorrot.core.round.PlayerSkin("v", "s")));
        assertNull(nameless.id(), "without a player name nobody was found");
        assertNull(nameless.skin());
        var named = Figure.sanitized(new Credit("小叶", "Leaf", new UUID(1, 2), null));
        assertEquals(new UUID(1, 2), named.id());
        assertEquals("x", sanitized.who().page().text());
        assertEquals("说".repeat(20), sanitized.detail());
        var skin = new dev.rushorrot.core.round.PlayerSkin("dGV4dHVyZXM=", null);
        var id = UUID.fromString("ea28bfd2-7312-44eb-b95d-836259fb0d49");
        var broken = Figure.sanitized(new Credit("小叶", "a b", id, skin));
        assertEquals(new Credit("小叶", null, null, null), broken, "a dropped player name takes the UUID and skin found for it along");
        var kept = new Credit("小叶", "LeifWebber", id, skin);
        assertEquals(kept, Figure.sanitized(kept), "a valid player name keeps them");
    }

    @Test void aCreditKeepsItsPageThroughIdentityAndLines() {
        var page = new PersonPage("粉丝群", List.of(GROUP));
        var credit = new Credit("小叶", "LeifWebber", null, null);
        assertEquals(PersonPage.EMPTY, credit.page());
        var paged = credit.withPage(page);
        var found = paged.withIdentity(new UUID(1, 2), null);
        assertEquals(page, found.page());
        assertTrue(credit.sameLine(paged), "a page is not part of the line");
        assertTrue(new Credit("Leaf", "Leaf", null, null).sameLine(new Credit("Leaf", null, null, null)), "an account the same as the name counts as none");
        var lookalike = new Credit("小叶 @LeifWebber", null, null, null);
        assertEquals(credit.line(), lookalike.line());
        assertFalse(credit.sameLine(lookalike), "a nickname that only reads like the name and account is somebody else");
        assertEquals(credit.line(), paged.line());
        assertEquals(PersonPage.EMPTY, new Credit("a", null, null, null, null).page());
    }

    // ---- LobbyPlan ----

    @Test void stylesAndFiguresBelongToTheirStands() {
        var draft = new LobbyPlanTest.Draft();
        var figure = new Point(-10.5, 65, 30.5, 0);
        var author = new Point(-5.5, 65, 30.5, 0);
        draft.points.put(FIGURE_SLOT, new ArrayList<>(List.of(figure)));
        draft.points.put(AUTHOR_SLOT, new ArrayList<>(List.of(author)));
        var lying = StandStyle.DEFAULT.withPose(StandPose.SLEEPING);
        draft.standStyles.put(figure, lying);
        draft.standStyles.put(author, StandStyle.DEFAULT);
        var who = new Figure(figure, new Credit("小叶", "LeifWebber", null, null), "服主");
        draft.figures.add(who);
        var plan = draft.build();
        assertEquals(Map.of(figure, lying), plan.standStyles(), "a default style is not kept");
        assertEquals(lying, plan.style(figure));
        assertEquals(StandStyle.DEFAULT, plan.style(author));
        assertEquals(who, plan.figure(figure).orElseThrow());
        assertTrue(plan.figure(author).isEmpty());
        var more = plan.withAdditions(List.of(), List.of());
        assertEquals(plan.standStyles(), more.standStyles());
        assertEquals(plan.figures(), more.figures());

        var mod = draft.points.get(MOD_AUTHOR_SLOT).getFirst();
        draft.standStyles.put(mod, lying);
        assertThrows(IllegalArgumentException.class, draft::build, "the mod author's stand is not styled");
        draft.standStyles.remove(mod);
        draft.standStyles.put(new Point(99, 65, 99, 0), StandStyle.DEFAULT);
        assertThrows(IllegalArgumentException.class, draft::build, "even a default style names a stand");
        draft.standStyles.clear();
        draft.figures.add(new Figure(figure, Figure.NOBODY, "又一个"));
        assertThrows(IllegalArgumentException.class, draft::build, "one figure a point");
        draft.figures.clear();
        draft.figures.add(new Figure(author, Figure.NOBODY, ""));
        assertThrows(IllegalArgumentException.class, draft::build, "figures stand on figure stands");
    }

    @Test void figuresGivenToNobodyOrToAnImpossibleNameAreReminded() {
        var draft = new LobbyPlanTest.Draft();
        var empty = new Point(-10.5, 65, 30.5, 0);
        var bare = new Point(-7.5, 65, 30.5, 0);
        var wrong = new Point(-4.5, 65, 30.5, 0);
        var fine = new Point(-1.5, 65, 30.5, 0);
        draft.points.put(FIGURE_SLOT, new ArrayList<>(List.of(empty, bare, wrong, fine)));
        draft.figures.add(new Figure(bare, Figure.NOBODY, "只有说明"));
        draft.figures.add(new Figure(wrong, new Credit("小叶", "叶子", null, null), ""));
        draft.figures.add(new Figure(fine, new Credit("", "LeifWebber", null, null), ""));
        var problems = draft.problems();
        assertEquals(List.of(ProblemKind.FIGURE, ProblemKind.FIGURE, ProblemKind.FIGURE), LobbyPlanTest.kinds(problems));
        assertTrue(problems.stream().allMatch(p -> p.severity() == Severity.WARNING && p.function() == FIGURE_SLOT));
        assertEquals(List.of(empty.cell(), bare.cell(), wrong.cell()), problems.stream().map(Problem::where).toList());
        assertTrue(problems.get(2).message().contains("叶子"), problems.get(2).message());
        assertEquals("【自定义假人】站谁没写清", PublishBlockers.label(problems.getFirst()));
    }

    @Test void figureStandsAreSpacedAndListedAmongPersonStands() {
        assertTrue(BoothSpacing.FUNCTIONS.contains(FIGURE_SLOT));
        assertEquals(List.of(AUTHOR_SLOT, COAUTHOR_SLOT, FIGURE_SLOT), CreditStands.STYLED_FUNCTIONS);
        assertFalse(CreditStands.FUNCTIONS.contains(FIGURE_SLOT));
        assertThrows(IllegalArgumentException.class, () -> CreditStands.role(FIGURE_SLOT));
        assertEquals("可选 · 最多 16 个", dev.rushorrot.core.lobby.workshop.FunctionGuide.count(FIGURE_SLOT));
        assertEquals("署名与人物", dev.rushorrot.core.lobby.workshop.FunctionGuide.Group.of(FIGURE_SLOT).label);
    }

    // ---- ExternalLinks ----

    @Test void externalLinksAreEveryAddressOnceInOrder() {
        var draft = new LobbyPlanTest.Draft();
        var a = new Point(-10.5, 65, 30.5, 0);
        var b = new Point(-7.5, 65, 30.5, 0);
        draft.points.put(FIGURE_SLOT, new ArrayList<>(List.of(a, b)));
        var bili = PageButton.url("B 站", "https://space.bilibili.com/515054976");
        draft.figures.add(new Figure(a, Figure.NOBODY.withPage(new PersonPage("", List.of(bili, GROUP))), ""));
        draft.figures.add(new Figure(b, Figure.NOBODY.withPage(new PersonPage("", List.of(SITE))), ""));
        var credits = new PackCredits(List.of(new Credit("作者", null, null, null, new PersonPage("", List.of(SITE)))),
                List.of(new Credit("共同", null, null, null, new PersonPage("", List.of(PageButton.url("GitHub", "https://github.com"))))));
        assertEquals(List.of("https://oksanye.com", "https://github.com", "https://space.bilibili.com/515054976"),
                ExternalLinks.of(credits, draft.build()));
        assertEquals(List.of(), ExternalLinks.of(PackCredits.EMPTY, new LobbyPlanTest.Draft().build()));
    }

    @Test void installingNamesAtMostTenLinksThenHowManyInAll() {
        assertNull(ExternalLinks.notice(List.of()), "no links, nothing to tell");
        assertEquals("这个大厅带 2 个外部链接：https://a.com、https://b.com", ExternalLinks.notice(List.of("https://a.com", "https://b.com")));
        var ten = new ArrayList<String>();
        for (int i = 1; i <= 10; i++) ten.add("https://" + i + ".com");
        assertEquals("这个大厅带 10 个外部链接：" + String.join("、", ten), ExternalLinks.notice(ten), "ten are all listed");
        var twelve = new ArrayList<>(ten);
        twelve.add("https://11.com");
        twelve.add("https://12.com");
        var told = ExternalLinks.notice(twelve);
        assertEquals("这个大厅带 12 个外部链接：" + String.join("、", ten) + " 等 12 个", told);
        assertFalse(told.contains("https://11.com"), "past ten only the count");
    }

    @Test void aPlansFiguresCanBeReplaced() {
        var draft = new LobbyPlanTest.Draft();
        var a = new Point(-10.5, 65, 30.5, 0);
        draft.points.put(FIGURE_SLOT, new ArrayList<>(List.of(a)));
        draft.figures.add(new Figure(a, new Credit("", "Leaf", null, null), ""));
        var plan = draft.build();
        var found = new Figure(a, new Credit("", "Leaf", new java.util.UUID(1, 2), null), "");
        assertEquals(List.of(found), plan.withFigures(List.of(found)).figures());
        assertEquals(plan.points(FIGURE_SLOT), plan.withFigures(List.of(found)).points(FIGURE_SLOT));
    }

    // ---- BuildManifest ----

    @Test void manifestMarkersCarryPersonStandSettings() {
        var cell = new Cell(0, 0, 0);
        var figureSpec = MarkerSpec.simple(FIGURE_SLOT, Binding.POINT);
        var styled = StandStyle.DEFAULT.withLook(StandLook.HEAD).withHittable(false);
        var marker = new BuildManifest.Marker(figureSpec, cell, 0, styled, new Credit("小叶", "LeifWebber", null, null), "服主");
        assertTrue(marker.configured());
        assertFalse(new BuildManifest.Marker(figureSpec, cell, 0).configured());
        assertEquals("", new BuildManifest.Marker(figureSpec, cell, 0).detail());
        new BuildManifest.Marker(MarkerSpec.simple(AUTHOR_SLOT, Binding.POINT), cell, 0, styled, null, null);
        assertThrows(IllegalArgumentException.class, () -> new BuildManifest.Marker(MarkerSpec.simple(MOD_AUTHOR_SLOT, Binding.POINT), cell, 0, styled, null, null));
        assertThrows(IllegalArgumentException.class, () -> new BuildManifest.Marker(MarkerSpec.simple(AUTHOR_SLOT, Binding.POINT), cell, 0, null, null, "说明"));
        assertThrows(IllegalArgumentException.class, () -> new BuildManifest.Marker(figureSpec, cell, 0, null, new Credit("", "a b", null, null), ""));
        assertThrows(IllegalArgumentException.class, () -> new BuildManifest.Marker(figureSpec, cell, 0, null, null, "说".repeat(33)));
    }
}
