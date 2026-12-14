package dev.rushorrot.core.round;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 本轮事迹 (docs/plan/复生补给解锁与商人对话.md 1.1): what a participant did this round as a living human in the
 * challenge worlds. It outlives every death, monster identity and revival ({@link Participant#withRecordOf}) and is
 * gone with the round; native advancements are revoked with each life, so it never reads them back.
 *
 * <p>{@code done} holds every deed but the places; a place is the structure's point, the newest one reached
 * replacing an earlier one ({@link Deed#STRONGHOLD} as {@code stronghold}, {@link Deed#NETHER_FORTRESS} as
 * {@code fortress}).
 */
public record Deeds(Set<Deed> done, StructurePlace stronghold, StructurePlace fortress) {
    public static final Deeds NONE = new Deeds(Set.of(), null, null);

    public Deeds {
        Objects.requireNonNull(done);
        if (done.stream().anyMatch(Deed::place)) throw new IllegalArgumentException("A place is held as its point");
        done = done.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(done));
    }

    /** One deed to record: a place with the structure's point, any other deed alone. */
    public record Note(Deed deed, StructurePlace place) {
        public Note {
            Objects.requireNonNull(deed);
            if (deed.place() != (place != null)) throw new IllegalArgumentException("Only a place has a point: " + deed);
        }

        public static Note of(Deed deed) { return new Note(deed, null); }

        public static Note reached(Deed structure, StructurePlace place) { return new Note(structure, Objects.requireNonNull(place)); }
    }

    public boolean has(Deed deed) {
        return switch (deed) {
            case STRONGHOLD -> stronghold != null;
            case NETHER_FORTRESS -> fortress != null;
            default -> done.contains(deed);
        };
    }

    /** The stronghold reached last, if any. */
    public Optional<StructurePlace> strongholdReached() { return Optional.ofNullable(stronghold); }

    /** The nether fortress reached last, if any. */
    public Optional<StructurePlace> fortressReached() { return Optional.ofNullable(fortress); }

    /** These deeds with {@code note} recorded; the very same instance when it records nothing new. */
    public Deeds with(Note note) {
        return switch (note.deed()) {
            case STRONGHOLD -> note.place().equals(stronghold) ? this : new Deeds(done, note.place(), fortress);
            case NETHER_FORTRESS -> note.place().equals(fortress) ? this : new Deeds(done, stronghold, note.place());
            default -> {
                var more = EnumSet.of(note.deed());
                // A piglin barter is a nether exploration too (1.1).
                if (note.deed() == Deed.PIGLIN_BARTER) more.add(Deed.NETHER_EXPLORED);
                if (done.containsAll(more)) yield this;
                more.addAll(done);
                yield new Deeds(more, stronghold, fortress);
            }
        };
    }
}
