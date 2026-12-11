package dev.rushorrot.core.lobby.plan;

import java.util.Objects;

/**
 * A seat binding ({@link Binding#SEAT}, issue #160): something vanilla lets a player sit on or lie in, which counts as
 * being at its function for whoever occupies it. Unrelated to {@code CourtyardSeats}, the courtyard's display order.
 * The plan keeps seats by function, like zones; the platform tells which seat a player occupies and whether it is free.
 */
public sealed interface Seat permits Seat.Ride, Seat.Bed {
    /** What a player does with a seat, which is also what batch binding groups by. */
    enum Kind {
        /** Sits on an entity: cushions, boats and rafts (chest ones too), the plain minecart. */
        RIDE("骑乘类"),
        /** Lies in a bed. */
        BED("睡眠类");

        private final String displayName;
        Kind(String displayName) { this.displayName = displayName; }
        public String displayName() { return displayName; }
    }

    Kind kind();
    /** How many players it holds at once: two in a plain boat or raft, one otherwise. */
    int capacity();
    /** Where hints and placements point: the entity's feet, or the top of the bed's head half. */
    Point anchor();
    /** The block the seat takes up, which arrivals keep clear of. */
    default Cell cell() { return anchor().cell(); }

    /** A seat entity, found at {@code anchor} by its function tag; the runtime matches it by position. */
    record Ride(Point anchor, int capacity) implements Seat {
        public Ride {
            Objects.requireNonNull(anchor);
            if (capacity < 1) throw new IllegalArgumentException("a seat holds at least one player");
        }
        @Override public Kind kind() { return Kind.RIDE; }
    }

    /** One bed, by its head half (where vanilla lays a sleeper down, whichever half was clicked). */
    record Bed(Cell head) implements Seat {
        public Bed { Objects.requireNonNull(head); }
        @Override public Kind kind() { return Kind.BED; }
        @Override public int capacity() { return 1; }
        @Override public Point anchor() { return new Point(head.x() + .5, head.y() + 1, head.z() + .5, 0); }
        @Override public Cell cell() { return head; }
    }
}
