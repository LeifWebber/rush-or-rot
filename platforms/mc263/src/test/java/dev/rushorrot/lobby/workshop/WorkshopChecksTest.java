package dev.rushorrot.lobby.workshop;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** Floors are kept only for drafts somebody builds in (issue #165). */
class WorkshopChecksTest {
    @Test
    void floorsOfDraftsNobodyBuildsInAreDropped() {
        var checks = new WorkshopChecks();
        var a = checks.floors("a");
        checks.floors("b");
        checks.keepFloors(Set.of("a"));
        assertTrue(checks.hasFloors("a"));
        assertFalse(checks.hasFloors("b"), "The draft its last builder left keeps no floors");
        assertSame(a, checks.floors("a"), "A draft still built in keeps its floors");
        checks.forgetFloors("a");
        assertFalse(checks.hasFloors("a"), "An unloading draft keeps no floors");
    }
}
