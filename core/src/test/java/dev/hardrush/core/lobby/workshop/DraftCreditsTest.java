package dev.hardrush.core.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import dev.hardrush.core.lobby.plan.PackManifest;
import dev.hardrush.core.lobby.workshop.DraftCredits.Contributor;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DraftCreditsTest {
    private static final Contributor ALEX = new Contributor(new UUID(0, 1), "Alex"), BEA = new Contributor(new UUID(0, 2), "Bea"),
            CY = new Contributor(new UUID(0, 3), "Cy");

    @Test
    void followCreditsEveryParticipant() {
        assertEquals(List.of("Alex", "Bea"), DraftCredits.FOLLOW.authors(List.of(ALEX, BEA)));
        assertEquals(List.of(), DraftCredits.FOLLOW.authors(List.of()));
        assertEquals(List.of("Alex"), DraftCredits.FOLLOW.authors(List.of(ALEX, new Contributor(new UUID(0, 9), "Alex"))), "one name once");
    }

    @Test
    void seededCreditsKeepTheOriginalAuthorsFirst() {
        var credits = DraftCredits.seeded(List.of("原作者", "Bea"));
        assertEquals(List.of("原作者", "Bea", "Alex"), credits.authors(List.of(BEA, ALEX)));
    }

    @Test
    void anEditedOutParticipantStaysOutWhileNewcomersAreAdded() {
        var credits = DraftCredits.edited(List.of("Alex", "外援"), List.of(ALEX.id(), BEA.id()));
        assertEquals(List.of("Alex", "外援"), credits.authors(List.of(ALEX, BEA)));
        assertEquals(List.of("Alex", "外援", "Cy"), credits.authors(List.of(ALEX, BEA, CY)));
        assertEquals(List.of(), DraftCredits.edited(List.of(), List.of(ALEX.id())).authors(List.of(ALEX)), "removing everyone credits no one");
    }

    @Test
    void atMostTheAuthorLimit() {
        var lines = IntStream.range(0, PackManifest.MAX_AUTHORS).mapToObj(i -> "p" + i).toList();
        assertEquals(lines, DraftCredits.seeded(lines).authors(List.of(ALEX)));
    }

    @Test
    void componentsAreCopied() {
        var lines = new ArrayList<>(List.of("Alex"));
        var known = new HashSet<>(Set.of(ALEX.id()));
        var credits = new DraftCredits(lines, known);
        lines.add("Bea");
        known.clear();
        assertEquals(List.of("Alex"), credits.lines());
        assertEquals(Set.of(ALEX.id()), credits.known());
        assertNull(DraftCredits.FOLLOW.lines());
    }
}
