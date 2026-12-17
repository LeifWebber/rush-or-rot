package dev.rushorrot.notice;

import static dev.rushorrot.notice.NoticeRetries.RETRY_NANOS;
import static dev.rushorrot.notice.NoticeRetries.WINDOW_NANOS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** When a joining player's season notice is looked up: at once, then every five seconds while the session opens, for two minutes. */
class NoticeRetriesTest {
    private static final UUID A = UUID.randomUUID();
    private static final UUID B = UUID.randomUUID();

    @Test void aJoinIsAttemptedAtOnceAndOnlyOnceWhileItsAttemptIsUnderWay() {
        var retries = new NoticeRetries();
        retries.joined(A, 100);
        var due = retries.due(100);
        assertEquals(List.of(A), due.stream().map(NoticeRetries.Due::player).toList());
        assertEquals(List.of(), retries.due(100 + WINDOW_NANOS), "Under way: never attempted twice at once");
        retries.settled(due.getFirst());
        assertFalse(retries.waiting(A));
        assertEquals(List.of(), retries.due(100 + WINDOW_NANOS));
    }

    @Test void anUnavailableSessionIsAskedAgainEveryFiveSecondsForTwoMinutes() {
        var retries = new NoticeRetries();
        long now = 0;
        retries.joined(A, now);
        int attempts = 0;
        while (true) {
            var due = retries.due(now);
            if (due.isEmpty()) {
                if (!retries.waiting(A)) break;
                assertTrue(retries.due(now + RETRY_NANOS - 1).isEmpty(), "Not before five seconds have passed");
                now += RETRY_NANOS;
                continue;
            }
            attempts++;
            retries.unavailable(due.getFirst(), now);
        }
        assertEquals(1 + WINDOW_NANOS / RETRY_NANOS, attempts, "At once, then every five seconds up to two minutes after the join");
        assertTrue(now <= WINDOW_NANOS);
    }

    @Test void anAttemptOfAnEarlierJoinNeverSettlesALaterOne() {
        var retries = new NoticeRetries();
        retries.joined(A, 0);
        retries.joined(B, 0);
        var first = retries.due(0);
        assertEquals(2, first.size());
        // A leaves and joins again before their first attempt ends.
        retries.joined(A, 10);
        retries.settled(first.getFirst());
        retries.unavailable(first.getFirst(), 10);
        assertTrue(retries.waiting(A), "The new join still waits");
        assertEquals(List.of(A), retries.due(10).stream().map(NoticeRetries.Due::player).toList());
        retries.settled(first.get(1));
        assertFalse(retries.waiting(B));
    }
}
