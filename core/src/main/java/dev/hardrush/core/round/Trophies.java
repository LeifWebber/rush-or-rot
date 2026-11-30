package dev.hardrush.core.round;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The heads one participant owns. {@code held}: in the camp; {@code carried}: went with life {@code carriedLife},
 * until the adapter builds that body.
 */
public record Trophies(List<Trophy> held, int carriedLife, List<Trophy> carried) {
    public static final Trophies NONE = new Trophies(List.of(), 0, List.of());

    /** All participants' held and carried heads together: what a snapshot is read against, not a rule of play. */
    public static final int MAX_IN_ROUND = 256;

    public Trophies {
        held = List.copyOf(held); carried = List.copyOf(carried);
        if (carriedLife < 0 || carriedLife == 0 && !carried.isEmpty()) throw new IllegalArgumentException("Invalid carried life");
        var ids = new HashSet<UUID>();
        if (!Stream.concat(held.stream(), carried.stream()).allMatch(trophy -> ids.add(trophy.id()))) {
            throw new IllegalArgumentException("Duplicate trophy");
        }
    }

    /** The heads that go with the body of life {@code life}. */
    public List<Trophy> carriedBy(int life) { return life == carriedLife ? carried : List.of(); }

    int size() { return held.size() + carried.size(); }

    boolean contains(UUID id) {
        return Stream.concat(held.stream(), carried.stream()).anyMatch(trophy -> trophy.id().equals(id));
    }

    Trophies plusHeld(Trophy trophy) {
        var next = new ArrayList<>(held);
        next.add(trophy);
        return new Trophies(next, carriedLife, carried);
    }

    Trophies minusHeld(UUID id) {
        return new Trophies(held.stream().filter(trophy -> !trophy.id().equals(id)).toList(), carriedLife, carried);
    }

    /** Everything held goes with the new life {@code life}; whatever an earlier life carried is forgotten. */
    Trophies revived(int life) { return held.isEmpty() ? NONE : new Trophies(List.of(), life, held); }

    /** Whether anyone in the round already owns the head {@code id}. */
    static boolean owned(Map<UUID, Participant> players, UUID id) {
        return players.values().stream().anyMatch(player -> player.trophies().contains(id));
    }

    /**
     * Whether the round takes {@code head} on top of {@code players}, the participants of {@code before} with what this
     * event has changed so far. Not a rule of play: a snapshot that cannot be written fails the whole session, so heads
     * stay within {@link #MAX_IN_ROUND} and within {@link RoundSnapshotCodec#TROPHY_ROOM_BYTES} of the snapshot.
     */
    static boolean room(RoundSnapshot before, Map<UUID, Participant> players, Trophy head) {
        if (players.values().stream().mapToInt(player -> player.trophies().size()).sum() >= MAX_IN_ROUND) return false;
        // Heads this event has already taken are not in the encoded snapshot yet.
        long taken = players.values().stream()
                .flatMap(player -> Stream.concat(player.trophies().held().stream(), player.trophies().carried().stream()))
                .filter(trophy -> !owned(before.participants(), trophy.id())).mapToLong(RoundSnapshotCodec::bytes).sum();
        long bytes = RoundSnapshotCodec.encode(before).length + taken + RoundSnapshotCodec.bytes(head);
        return bytes <= RoundSnapshotCodec.TROPHY_ROOM_BYTES;
    }
}
