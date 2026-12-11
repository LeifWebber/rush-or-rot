package dev.rushorrot.core.round;

import java.util.Collections;
import java.util.HashSet;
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
 * @param occupants      the humans counted in the End by the last report or entry; whoever of them is no longer a valid
 *                       human (dead, disconnected) since is no longer in it, even before the next report says so
 * @param unconfirmed    humans who counted (as an occupant or a counting portal's entrant) when the round was restored
 *                       after a restart, and have not been online since: nobody could reconnect while the server was
 *                       down, so until they are back their absence neither cancels a countdown nor empties the End
 */
public record EndPortals(Map<EndPortalPlace, Portal> portals, OptionalLong occupiedSince, Set<UUID> occupants, Set<UUID> unconfirmed) {
    /**
     * As many lit End portals as a round's overworld has strongholds: vanilla 26.3's {@code strongholds} structure set
     * places 128 ({@code data/minecraft/worldgen/structure_set/strongholds.json}, {@code placement.count}), each with one
     * portal room.
     */
    public static final int MAX_PORTALS = 128;

    /** No portal known, and nobody in the End. */
    public static final EndPortals EMPTY = new EndPortals(Map.of(), OptionalLong.empty());

    /** Portals with nobody counted in the End and nobody awaited back. */
    public EndPortals(Map<EndPortalPlace, Portal> portals, OptionalLong occupiedSince) {
        this(portals, occupiedSince, Set.of(), Set.of());
    }

    public EndPortals {
        Objects.requireNonNull(portals); Objects.requireNonNull(occupiedSince);
        Objects.requireNonNull(occupants); Objects.requireNonNull(unconfirmed);
        if (portals.size() > MAX_PORTALS) throw new IllegalArgumentException("Too many End portals");
        portals.forEach((place, portal) -> { Objects.requireNonNull(place); Objects.requireNonNull(portal); });
        if (occupiedSince.isPresent() && occupiedSince.getAsLong() < 0) throw new IllegalArgumentException("Invalid End occupancy");
        occupants.forEach(Objects::requireNonNull);
        unconfirmed.forEach(Objects::requireNonNull);
        portals = Collections.unmodifiableMap(new TreeMap<>(portals));
        occupants = Collections.unmodifiableSet(new TreeSet<>(occupants));
        unconfirmed = Collections.unmodifiableSet(new TreeSet<>(unconfirmed));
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

    /**
     * As restored after a restart: everyone who counted (an occupant, a counting portal's entrant) is awaited back
     * ({@link #unconfirmed}), so the first reports, made before anyone could reconnect, do not cancel or empty anything.
     */
    EndPortals awaitingReturn() {
        var awaited = new HashSet<>(unconfirmed);
        awaited.addAll(occupants);
        portals.values().forEach(portal -> awaited.addAll(portal.entrants()));
        return awaited.equals(unconfirmed) ? this : new EndPortals(portals, occupiedSince, occupants, awaited);
    }
}
