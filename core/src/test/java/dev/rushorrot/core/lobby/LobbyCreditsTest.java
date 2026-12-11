package dev.rushorrot.core.lobby;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.PackCredits;
import java.util.List;
import org.junit.jupiter.api.Test;

class LobbyCreditsTest {
    private static PackCredits authors(String... names) { return PackCredits.authors(List.of(names)); }
    private static PackCredits both(List<String> authors, List<String> coauthors) {
        return new PackCredits(authors.stream().map(Credit::named).toList(), coauthors.stream().map(Credit::named).toList());
    }

    @Test void aShortListFitsOnTheAuthorsLine() {
        assertEquals(List.of("大厅：默认营地", "v1", "作者：A、B、C", ""), LobbyCredits.signLines("默认营地", 1, authors("A", "B", "C")));
    }

    @Test void withoutCoauthorsTheAuthorsContinueOnTheLastLine() {
        var lines = LobbyCredits.signLines("营地", 3, authors("Alice", "Bob", "Carol", "Dave"));
        assertEquals("作者：Alice、Bob", lines.get(2));
        assertEquals("Carol、Dave", lines.get(3));
    }

    @Test void authorsAndCoauthorsTakeALineEach() {
        var lines = LobbyCredits.signLines("营地", 2, both(List.of("小叶"), List.of("Bo", "阿明")));
        assertEquals(List.of("大厅：营地", "v2", "作者：小叶", "共同作者：Bo、阿明"), lines);
        var crowded = LobbyCredits.signLines("营地", 2, both(List.of("Alice", "Bob", "Carol", "Dave"), List.of("Eve", "Frank", "Grace", "Heidi")));
        assertTrue(crowded.get(2).startsWith("作者：") && crowded.get(2).endsWith("等"), crowded.toString());
        assertTrue(crowded.get(3).startsWith("共同作者：") && crowded.get(3).endsWith("等"), crowded.toString());
        for (var line : crowded) assertTrue(LobbyCredits.width(line) <= LobbyCredits.SIGN_LINE_WIDTH, line);
        var onlyCoauthors = LobbyCredits.signLines("营地", 2, both(List.of(), List.of("Alice", "Bob", "Carol")));
        assertEquals(List.of("共同作者：Alice", "Bob、Carol"), onlyCoauthors.subList(2, 4));
    }

    @Test void theNicknameIsShown() {
        var credits = new PackCredits(List.of(new Credit("小叶", "LeifWebber", null, null)), List.of());
        assertEquals("作者：小叶", LobbyCredits.signLines("营地", 1, credits).get(2));
    }

    @Test void whatDoesNotFitIsCutWithDeng() {
        var lines = LobbyCredits.signLines("营地", 1, authors("Alice", "Bob", "Carol", "Dave", "Eve", "Frank", "Grace", "Heidi", "Ivan", "Judy"));
        assertTrue(lines.get(3).endsWith("等"), lines.toString());
        assertFalse(lines.get(3).endsWith("、等"), "no dangling separator: " + lines);
        for (var line : lines) assertTrue(LobbyCredits.width(line) <= LobbyCredits.SIGN_LINE_WIDTH, line);
        // A single overlong name is cut too.
        var one = LobbyCredits.signLines("营地", 1, authors("一个特别特别特别特别长的名字"));
        assertTrue(one.get(2).startsWith("作者：一") && one.get(2).endsWith("等"), one.toString());
        assertTrue(LobbyCredits.width(one.get(2)) <= LobbyCredits.SIGN_LINE_WIDTH);
    }

    @Test void longNamesAreCutWithAnEllipsis() {
        var lines = LobbyCredits.signLines("一个名字很长很长很长很长的大厅", 12, PackCredits.EMPTY);
        assertTrue(lines.get(0).endsWith("…") && LobbyCredits.width(lines.get(0)) <= LobbyCredits.SIGN_LINE_WIDTH, lines.get(0));
        assertEquals(List.of("v12", "", ""), lines.subList(1, 4));
    }

    @Test void theDisplayShowsEverything() {
        assertEquals("大厅：默认营地 v1\n作者：A、B、C", LobbyCredits.display("默认营地", 1, authors("A", "B", "C")));
        assertEquals("大厅：营地 v2\n作者：A\n共同作者：B、C", LobbyCredits.display("营地", 2, both(List.of("A"), List.of("B", "C"))));
        assertEquals("大厅：营地 v2\n共同作者：B", LobbyCredits.display("营地", 2, both(List.of(), List.of("B"))));
        assertEquals("大厅：营地 v2", LobbyCredits.display("营地", 2, PackCredits.EMPTY));
    }
}
