package dev.rushorrot.core.round;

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

    /** All participants' held and carried heads together: a bound on the snapshot's size, not a rule of play. */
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

    /** Whether the round already owns as many heads as its snapshot may hold. */
    static boolean full(Map<UUID, Participant> players) {
        return players.values().stream().mapToInt(player -> player.trophies().size()).sum() >= MAX_IN_ROUND;
    }
}
