package dev.hardrush.core.lobby.plan;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class CreditStandsTest {
    private static final PackCredits CREDITS = new PackCredits(List.of(Credit.named("小叶")),
            List.of(Credit.named("A"), Credit.named("B"), Credit.named("C"), Credit.named("D"), Credit.named("E")));

    @Test void standsFillHigherThenNearerTheMiddle() {
        Point low = new Point(0, 64, 0, 0), high = new Point(5, 66, 5, 0), side = new Point(-10, 64, 0, 0), other = new Point(10, 64, 0, 0);
        var order = CreditStands.order(List.of(side, low, high, other));
        assertEquals(high, order.getFirst());
        assertEquals(List.of(low, other, side), order.subList(1, 4), "the middle is a little right of low");
        assertEquals(Credit.named("小叶"), CreditStands.at(LobbyFunction.AUTHOR_SLOT, List.of(low, high), high, CREDITS));
        assertNull(CreditStands.at(LobbyFunction.AUTHOR_SLOT, List.of(low, high), low, CREDITS), "one author, two stands: the second stays empty");
        assertEquals(Credit.named("B"), CreditStands.at(LobbyFunction.COAUTHOR_SLOT, List.of(low, high), low, CREDITS));
        assertNull(CreditStands.at(LobbyFunction.COAUTHOR_SLOT, List.of(low), high, CREDITS), "not one of the stands");
        assertEquals(List.of(high), CreditStands.filled(LobbyFunction.AUTHOR_SLOT, List.of(low, high), CREDITS), "only the first stand is taken");
        assertEquals(List.of(high, low, other, side), CreditStands.filled(LobbyFunction.COAUTHOR_SLOT, List.of(side, low, high, other), CREDITS));
        assertEquals(List.of(), CreditStands.filled(LobbyFunction.AUTHOR_SLOT, List.of(low, high), PackCredits.EMPTY), "nobody, no stand taken");
    }

    @Test void warningsWhenCreditsAndStandsDoNotMatch() {
        assertEquals(List.of("有 5 位共同作者，只放了 3 个共同作者展位，后 2 位不会上展位"), messages(CreditStands.warnings(CREDITS, 1, 3)));
        assertEquals(List.of("放了作者展位，但署名里没有作者，展位会空着", "放了共同作者展位，但署名里没有共同作者，展位会空着"),
                messages(CreditStands.warnings(PackCredits.EMPTY, 2, 1)));
        assertEquals(List.of(), CreditStands.warnings(CREDITS, 0, 0), "no stands, nothing to warn about");
        assertEquals(List.of("有 5 位共同作者，但没有放共同作者展位，他们不会上展位"), messages(CreditStands.warnings(CREDITS, 1, 0)),
                "a pack with stands warns of a group that has none");
        assertEquals(List.of("有 1 位作者，但没有放作者展位，他们不会上展位"), messages(CreditStands.warnings(CREDITS, 0, 5)));
        assertEquals(List.of("放了作者展位，但署名里没有作者，展位会空着"), messages(CreditStands.warnings(new PackCredits(List.of(), List.of()), 1, 0)),
                "nobody of a group without stands: nothing to say of it");
        assertEquals(List.of(), CreditStands.warnings(CREDITS, 2, 5), "more stands than people just leaves some empty");
    }

    private static List<String> messages(List<Problem> problems) {
        assertTrue(problems.stream().allMatch(p -> p.severity() == Severity.WARNING && p.kind() == ProblemKind.CREDITS && p.function() != null));
        return problems.stream().map(Problem::message).toList();
    }

    @Test void creditLines() {
        assertEquals(new Credit("小叶", "LeifWebber", null, null), Credit.parseLine("小叶 @LeifWebber"));
        assertEquals(new Credit("a@b", "c", null, null), Credit.parseLine("a@b @c"), "the last @ splits");
        assertEquals(new Credit("Steve", "Steve", null, null), Credit.parseLine("Steve"));
        assertEquals(new Credit("Steve", "Steve", null, null), Credit.parseLine("@Steve"), "no nickname: the player name is shown");
        // A rest with whitespace is not a player name: the whole line is the name, and no account since it cannot be one.
        assertEquals(new Credit("小叶 @叶 子", null, null, null), Credit.parseLine("小叶 @叶 子"));
        assertEquals(new Credit("mail@", "mail@", null, null), Credit.parseLine("mail@"));
        assertEquals(new Credit("名 @" + "x".repeat(17), null, null, null), Credit.parseLine("名 @" + "x".repeat(17)), "too long for a player name");
        assertEquals("小叶 @LeifWebber", new Credit("小叶", "LeifWebber", null, null).line());
        assertEquals("Steve", Credit.named("Steve").line());
        assertEquals("只有昵称", new Credit("只有昵称", null, null, null).line());
        assertNull(Credit.named("Steve Builder").account(), "a name with a space cannot be an account");
        assertTrue(Credit.isPlayerName("AMing2024"));
        assertFalse(Credit.isPlayerName("小叶"));
    }
}
