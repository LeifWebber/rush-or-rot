package dev.rushorrot.core.round;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The round's End portals as 末地传送门公布 (docs/plan/末地传送门公布.md) knows them; {@link EndPortalReveal} holds the
 * rules that change it. A portal absent from {@link #portals} is unknown; a present one is counting down or revealed.
 * All times are challenge time ({@link RoundSnapshot#challengeNanos}).
 *
 * @param portals        the counting and revealed portals, by place; at most {@link #MAX_PORTALS}. Once full, a further
 *                       portal stays unknown ({@link EndPortalReveal#enter}): a revealed portal is never forgotten and a
 *                       counting one only by its entrants leaving, so the earliest portals keep their place
 * @param occupiedSince  since when the round's End has held a valid human without a break; empty while it holds none
 */
public record EndPortals(Map<EndPortalPlace, Portal> portals, OptionalLong occupiedSince) {
    /** More lit End portals than a round's strongholds could reasonably hold for its players to walk through. */
    public static final int MAX_PORTALS = 64;

    /** No portal known, and nobody in the End. */
    public static final EndPortals EMPTY = new EndPortals(Map.of(), OptionalLong.empty());

    public EndPortals {
        Objects.requireNonNull(portals); Objects.requireNonNull(occupiedSince);
        if (portals.size() > MAX_PORTALS) throw new IllegalArgumentException("Too many End portals");
        portals.forEach((place, portal) -> { Objects.requireNonNull(place); Objects.requireNonNull(portal); });
        if (occupiedSince.isPresent() && occupiedSince.getAsLong() < 0) throw new IllegalArgumentException("Invalid End occupancy");
        portals = Collections.unmodifiableMap(new TreeMap<>(portals));
    }

    /**
     * One known portal.
     *
     * @param revealed  whether its countdown ran out; once revealed it stays so for the round
     * @param sinceNanos when its (last) countdown started
     * @param entrants  the humans who entered the End through it during the countdown and are still there; never empty
     *                  while counting, always empty once revealed
     */
    public record Portal(boolean revealed, long sinceNanos, Set<UUID> entrants) {
        public Portal {
            Objects.requireNonNull(entrants);
            if (sinceNanos < 0) throw new IllegalArgumentException("Invalid End portal countdown");
            if (revealed != entrants.isEmpty()) throw new IllegalArgumentException("A counting End portal needs entrants, a revealed one has none");
            entrants.forEach(Objects::requireNonNull);
            entrants = Collections.unmodifiableSet(new TreeSet<>(entrants));
        }

        /** A countdown started at {@code now} by {@code entrant}. */
        public static Portal counting(long now, UUID entrant) { return new Portal(false, now, Set.of(entrant)); }

        Portal withEntrants(Set<UUID> entrants) { return new Portal(revealed, sinceNanos, entrants); }

        Portal reveal() { return new Portal(true, sinceNanos, Set.of()); }
    }

    EndPortals withPortals(Map<EndPortalPlace, Portal> portals) { return new EndPortals(portals, occupiedSince); }

    EndPortals withOccupiedSince(OptionalLong occupiedSince) { return new EndPortals(portals, occupiedSince); }
}
