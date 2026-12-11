package dev.rushorrot.core.lobby.plan;

import java.util.Objects;

/**
 * Being at a function (issue #160): standing in one of its zones, or occupying one of its seats. The platform answers
 * which (LobbyWorld.presence); everything that asks whether a player is at the assembly reads this one answer.
 */
public sealed interface Presence permits Presence.InZone, Presence.OnSeat {
    /**
     * Where effects for this presence play: where the zone itself stands nearest its centre ({@link Zone#anchor}, never
     * over a gap of a scattered floor), or the seat's anchor.
     */
    Point anchor();

    record InZone(Zone zone) implements Presence {
        public InZone { Objects.requireNonNull(zone); }
        @Override public Point anchor() { return zone.anchor(); }
    }

    record OnSeat(Seat seat) implements Presence {
        public OnSeat { Objects.requireNonNull(seat); }
        @Override public Point anchor() { return seat.anchor(); }
    }
}
