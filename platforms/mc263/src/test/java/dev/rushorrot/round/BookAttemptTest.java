package dev.rushorrot.round;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.book.HistoryBookService.Status;
import org.junit.jupiter.api.Test;

class BookAttemptTest {
    @Test void aSettledReportIsLookedAtAgainOnceTheRecordsChange() {
        var attempt = new RoundRuntime.BookAttempt();
        assertTrue(attempt.due(0));
        attempt.begin();
        assertFalse(attempt.due(Long.MAX_VALUE), "One attempt at a time");
        attempt.settle(Status.DELIVERED, 0);
        assertFalse(attempt.due(Long.MAX_VALUE), "A delivered report is settled");
        // An owner's revision makes a new edition: players in camp must get it without reconnecting.
        attempt.recheck();
        assertTrue(attempt.due(0), "A records change makes it due at once");
    }

    @Test void aRevisionDuringAnAttemptKeepsItUnsettled() {
        var attempt = new RoundRuntime.BookAttempt();
        attempt.begin();
        attempt.recheck();
        attempt.settle(Status.ALREADY_DELIVERED, 0);
        assertTrue(attempt.due(RoundRuntime.BookAttempt.RETRY_NANOS), "The answer may predate the new edition, so it asks again");
        attempt.begin();
        attempt.settle(Status.ALREADY_DELIVERED, 0);
        assertFalse(attempt.due(Long.MAX_VALUE));
    }

    @Test void failuresAndAFullInventoryRetryLater() {
        var attempt = new RoundRuntime.BookAttempt();
        attempt.begin();
        attempt.settle(Status.INVENTORY_FULL, 100);
        assertFalse(attempt.due(100));
        assertTrue(attempt.due(100 + RoundRuntime.BookAttempt.RETRY_NANOS));
        attempt.begin();
        attempt.settle(null, 100);
        assertTrue(attempt.due(100 + RoundRuntime.BookAttempt.RETRY_NANOS));
    }
}
