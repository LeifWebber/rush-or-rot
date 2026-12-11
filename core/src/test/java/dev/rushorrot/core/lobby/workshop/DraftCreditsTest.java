package dev.rushorrot.core.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.plan.Credit;
import dev.rushorrot.core.lobby.plan.PackCredits;
import dev.rushorrot.core.lobby.plan.PackManifest;
import dev.rushorrot.core.lobby.workshop.DraftCredits.Contributor;
import dev.rushorrot.core.round.PlayerSkin;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DraftCreditsTest {
    private static final PlayerSkin SKIN = new PlayerSkin("skin", "sig"), NEWER = new PlayerSkin("newer", null);
    private static final Contributor ALEX = new Contributor(new UUID(0, 1), "Alex", SKIN), BEA = new Contributor(new UUID(0, 2), "Bea", null),
            CY = new Contributor(new UUID(0, 3), "Cy", null);

    private static List<String> names(List<Credit> credits) { return credits.stream().map(Credit::name).toList(); }
    private static PackCredits credits(List<String> authors, List<String> coauthors) {
        return new PackCredits(authors.stream().map(DraftCreditsTest::credit).toList(), coauthors.stream().map(DraftCreditsTest::credit).toList());
    }
    /** {@code 昵称 @玩家名}, or one name for both. */
    private static Credit credit(String line) {
        int at = line.indexOf(" @");
        return at < 0 ? Credit.named(line) : new Credit(line.substring(0, at), line.substring(at + 2), null, null);
    }

    @Test
    void followMakesTheFirstParticipantTheAuthor() {
        var credits = DraftCredits.FOLLOW.resolve(List.of(ALEX, BEA, CY));
        assertEquals(List.of(new Credit("Alex", "Alex", ALEX.id(), SKIN)), credits.authors());
        assertEquals(List.of("Bea", "Cy"), names(credits.coauthors()));
        assertEquals(BEA.id(), credits.coauthors().getFirst().id());
        assertEquals(PackCredits.EMPTY, DraftCredits.FOLLOW.resolve(List.of()));
        assertEquals(1, DraftCredits.FOLLOW.resolve(List.of(ALEX, new Contributor(new UUID(0, 9), "Alex", null))).size(), "one name once");
    }

    @Test
    void seededCreditsKeepTheirPlacesAndPlayers() {
        var original = new Credit("原作者", "Origin", new UUID(1, 1), SKIN);
        var seeded = DraftCredits.seeded(new PackCredits(List.of(original), List.of(Credit.named("bea"))));
        var resolved = seeded.resolve(List.of(BEA, ALEX, new Contributor(original.id(), "Renamed", null)));
        assertEquals(List.of(original), resolved.authors());
        assertEquals(List.of("bea", "Alex"), names(resolved.coauthors()), "Bea is the credited bea; the original author is credited by id");
    }

    @Test
    void anEditedOutParticipantStaysOutWhileNewcomersBecomeCoauthors() {
        var edited = DraftCredits.edited(credits(List.of("Alex"), List.of("外援")), List.of(ALEX.id(), BEA.id()));
        assertEquals(credits(List.of("Alex"), List.of("外援")), edited.resolve(List.of(ALEX, BEA)));
        var withCy = edited.resolve(List.of(ALEX, BEA, CY));
        assertEquals(List.of("外援", "Cy"), names(withCy.coauthors()));
        assertEquals(PackCredits.EMPTY, DraftCredits.edited(PackCredits.EMPTY, List.of(ALEX.id())).resolve(List.of(ALEX)), "removing everyone credits no one");
    }

    @Test
    void atMostTheAuthorLimit() {
        var lines = IntStream.range(0, PackManifest.MAX_AUTHORS).mapToObj(i -> "p" + i).toList();
        var resolved = DraftCredits.seeded(credits(lines.subList(0, 2), lines.subList(2, lines.size()))).resolve(List.of(ALEX));
        assertEquals(lines, resolved.names());
    }

    @Test
    void reconcilingKeepsThePlayerOfAnUnchangedLine() {
        var before = new PackCredits(List.of(new Credit("小叶", "LeifWebber", ALEX.id(), SKIN)), List.of(new Credit("Bea", "Bea", BEA.id(), null)));
        var read = credits(List.of("小叶 @LeifWebber", "Bea"), List.of("叶子 @LeifWebber"));
        var reconciled = DraftCredits.reconcile(read, before);
        assertEquals(new Credit("小叶", "LeifWebber", ALEX.id(), SKIN), reconciled.authors().get(0));
        assertEquals(BEA.id(), reconciled.authors().get(1).id(), "moved to another group, still the same line");
        assertNull(reconciled.coauthors().getFirst().id(), "a changed name is somebody to look up again");
    }

    @Test
    void participantsAreFoundByAccount() {
        var credits = new PackCredits(List.of(new Credit("小A", "alex", null, null), new Credit("Bea", "Bea", BEA.id(), SKIN)), List.of(Credit.named("Stranger")));
        var matched = DraftCredits.matchParticipants(credits, List.of(ALEX, new Contributor(BEA.id(), "Bea", NEWER)));
        assertEquals(new Credit("小A", "alex", ALEX.id(), SKIN), matched.authors().get(0), "case does not matter");
        assertEquals(NEWER, matched.authors().get(1).skin(), "a known participant takes their latest skin");
        assertNull(matched.coauthors().getFirst().id());
        var noSkin = DraftCredits.matchParticipants(new PackCredits(List.of(new Credit("Bea", "Bea", BEA.id(), SKIN)), List.of()), List.of(BEA));
        assertEquals(SKIN, noSkin.authors().getFirst().skin(), "an offline entry keeps the skin we had");
    }

    @Test
    void identitiesFoundOnPublishAreKept() {
        var edited = DraftCredits.edited(credits(List.of("阿明 @AMing2024"), List.of()), List.of());
        var published = new PackCredits(List.of(new Credit("阿明", "AMing2024", CY.id(), SKIN)), List.of());
        assertEquals(CY.id(), edited.withIdentities(published).credits().authors().getFirst().id());
        assertSame(DraftCredits.FOLLOW, DraftCredits.FOLLOW.withIdentities(published));
    }

    @Test
    void aPublishKeepsEachPlayerOnceAuthorsFirstAndDropsSkinsOfTheUnfound() {
        // Two lines that turned out to be the same player: the author's place is kept, wherever the lines stood.
        var found = new PackCredits(List.of(new Credit("小叶", "LeifWebber", ALEX.id(), SKIN), new Credit("Ghost", "Ghost", null, NEWER)),
                List.of(new Credit("Alex", "Alex", ALEX.id(), SKIN), new Credit("Bea", "Bea", BEA.id(), null)));
        var published = DraftCredits.published(found);
        assertEquals(List.of(new Credit("小叶", "LeifWebber", ALEX.id(), SKIN), new Credit("Ghost", "Ghost", null, null)), published.authors(),
                "nobody found for Ghost: no skin, as the default one is what the publish warns of");
        assertEquals(List.of(new Credit("Bea", "Bea", BEA.id(), null)), published.coauthors(), "Alex is credited once, as the author");
        assertEquals(published, DraftCredits.published(published), "the same credits publish the same every time");
    }

    @Test
    void componentsAreCopied() {
        var known = new HashSet<>(Set.of(ALEX.id()));
        var credits = new DraftCredits(PackCredits.EMPTY, known);
        known.clear();
        assertEquals(Set.of(ALEX.id()), credits.known());
        assertNull(DraftCredits.FOLLOW.credits());
    }
}
