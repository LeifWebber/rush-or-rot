package dev.rushorrot.notice;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * The players who joined and still wait for their season notice to be looked up, by when to try: at once on joining, then
 * every {@link #RETRY_NANOS} while the round session cannot answer yet (it is still opening after a start), for at most
 * {@link #WINDOW_NANOS} after the join. Each attempt carries the ticket of its join, so one that ends after the player
 * left and joined again never settles the newer join. Main thread only; time is any monotonic nanosecond clock.
 */
final class NoticeRetries {
    static final long RETRY_NANOS = TimeUnit.SECONDS.toNanos(5);
    static final long WINDOW_NANOS = TimeUnit.MINUTES.toNanos(2);

    /** One attempt to make: {@code player}'s, for the join {@code ticket} names. */
    record Due(UUID player, long ticket) {}

    private record Waiting(long ticket, long joinedAt, long nextAt, boolean attempting) {}

    private final Map<UUID, Waiting> waiting = new LinkedHashMap<>();
    private long tickets;

    /** {@code player} joined: their first attempt is due at once, and any earlier join's is forgotten. */
    void joined(UUID player, long now) {
        waiting.put(Objects.requireNonNull(player), new Waiting(++tickets, now, now, false));
    }

    /** The attempts due at {@code now}, each now under way until it is {@link #settled} or found {@link #unavailable}. */
    List<Due> due(long now) {
        var due = new ArrayList<Due>();
        for (var entry : waiting.entrySet()) {
            var value = entry.getValue();
            if (value.attempting() || now - value.nextAt() < 0) continue;
            entry.setValue(new Waiting(value.ticket(), value.joinedAt(), value.nextAt(), true));
            due.add(new Due(entry.getKey(), value.ticket()));
        }
        return due;
    }

    /** The session could not answer {@code due}: try again in {@link #RETRY_NANOS}, unless that is past the window. */
    void unavailable(Due due, long now) {
        var value = waiting.get(due.player());
        if (value == null || value.ticket() != due.ticket()) return;
        long next = now + RETRY_NANOS;
        if (next - value.joinedAt() > WINDOW_NANOS) waiting.remove(due.player());
        else waiting.put(due.player(), new Waiting(value.ticket(), value.joinedAt(), next, false));
    }

    /** {@code due} is over: told, not due, failed, or the player left. */
    void settled(Due due) {
        var value = waiting.get(due.player());
        if (value != null && value.ticket() == due.ticket()) waiting.remove(due.player());
    }

    /** Whether {@code player} still waits for an attempt or has one under way. */
    boolean waiting(UUID player) { return waiting.containsKey(player); }
}
