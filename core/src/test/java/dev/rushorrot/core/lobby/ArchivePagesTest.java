package dev.rushorrot.core.lobby;

import static dev.rushorrot.core.lobby.ArchivePages.Direction.NEWER;
import static dev.rushorrot.core.lobby.ArchivePages.Direction.OLDER;
import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.lobby.ArchivePages.Round;
import dev.rushorrot.core.lobby.ArchivePages.Seek;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The archive's paging (issue #131): board, latest round, earlier rounds, and no wrapping at either end. */
class ArchivePagesTest {
    @Test void olderFromTheBoardIsTheLatestRoundAndNewerLeadsNowhere() {
        assertEquals(Optional.of(Seek.latest()), ArchivePages.seek(ArchivePages.FASTEST, OLDER));
        assertEquals(Optional.empty(), ArchivePages.seek(ArchivePages.FASTEST, NEWER));
    }

    @Test void fromARoundTheButtonsLookBeforeAndAfterIt() {
        assertEquals(Optional.of(new Seek(Seek.Kind.BEFORE, 5)), ArchivePages.seek(new Round(5), OLDER));
        assertEquals(Optional.of(new Seek(Seek.Kind.AFTER, 5)), ArchivePages.seek(new Round(5), NEWER));
    }

    @Test void pastTheNewestRoundIsTheBoardAndPastTheOldestIsTheEnd() {
        assertEquals(Optional.of(ArchivePages.FASTEST), ArchivePages.withoutRound(new Round(9), NEWER));
        assertEquals(Optional.empty(), ArchivePages.withoutRound(new Round(1), OLDER));
        // No round at all: older from the board ends there.
        assertEquals(Optional.empty(), ArchivePages.withoutRound(ArchivePages.FASTEST, OLDER));
    }

    @Test void rereadingKeepsTheSameRound() {
        assertEquals(Optional.of(Seek.at(3)), ArchivePages.reread(new Round(3)));
        assertEquals(Optional.empty(), ArchivePages.reread(ArchivePages.FASTEST));
    }

    @Test void invalidValuesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Round(0));
        assertThrows(IllegalArgumentException.class, () -> new Seek(Seek.Kind.AT, 0));
        assertThrows(IllegalArgumentException.class, () -> new Seek(Seek.Kind.LATEST, 4));
    }

    @Test void turnsKeepTheirGapAndTheBoardReturnsAfterThirtySeconds() {
        var pacing = new ArchivePacing();
        assertTrue(pacing.turn(100));
        assertFalse(pacing.turn(100 + ArchivePacing.TURN_GAP - 1), "Too soon after the last turn");
        assertTrue(pacing.turn(100 + ArchivePacing.TURN_GAP));
        long last = 100 + ArchivePacing.TURN_GAP;
        assertFalse(pacing.idle(last + ArchivePacing.IDLE_RETURN - 1, false));
        assertTrue(pacing.idle(last + ArchivePacing.IDLE_RETURN, false));
        assertFalse(pacing.idle(last + ArchivePacing.IDLE_RETURN, true), "The board never gives way to itself");
        pacing.use(last + 500);
        assertFalse(pacing.idle(last + ArchivePacing.IDLE_RETURN, false), "Opening the round list counts as use");
        assertTrue(pacing.idle(last + 500 + ArchivePacing.IDLE_RETURN, false));
    }
}
