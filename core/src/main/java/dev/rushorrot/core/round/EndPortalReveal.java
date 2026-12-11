package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 末地传送门公布 (docs/plan/末地传送门公布.md): once a human enters the round's End through a portal, that portal is
 * revealed to the humans still outside after {@linkplain #delayNanos a delay}, and revealed portals show only while the
 * End has held a valid human for that long. A valid human is a participant who is {@link ParticipantRole#HUMAN_ACTIVE}
 * and online. All times are challenge time, so a pause, a rescue or a round without online humans freezes every
 * countdown; that is intended. Pure functions over {@link EndPortals}; {@link RoundEngine} applies them.
 */
public final class EndPortalReveal {
    /** Challenge milliseconds between a human entering the End through a portal and that portal being revealed. */
    public static final String KEY = "endPortal.revealDelayMillis";
    public static final long DEFAULT_MILLIS = 60_000;

    /** The rules' defaults, in the shape {@link RulesConfig}'s default tables take. */
    public static final Map<String, Double> DEFAULTS = Map.of(KEY, (double) DEFAULT_MILLIS);

    private EndPortalReveal() {}

    /** The reveal delay; rounds whose rules predate the key read the default. */
    public static long delayNanos(RulesConfig rules) {
        return Math.multiplyExact(rules.combatValues().getOrDefault(KEY, (double) DEFAULT_MILLIS).longValue(), 1_000_000L);
    }

    /** The delay in whole seconds, rounded up, as players are told it. */
    public static long delaySeconds(RulesConfig rules) { return Math.max(1, (delayNanos(rules) + 999_999_999L) / 1_000_000_000L); }

    /** What an entry means for the platform's messages. */
    public enum Kind {
        /**
         * The portal starts counting (it was unknown), or a revealed one starts showing again (the End was empty):
         * broadcast the entry, and tell the entrant the portal is exposed after the full delay.
         */
        ANNOUNCED,
        /** The portal is already counting down or about to show again: tell the entrant only how long remains. */
        PENDING,
        /** The portal is revealed and showing: nothing to say. */
        VISIBLE,
        /** Not a valid human, not a live round, or no room for another portal: nothing changes and nothing is said. */
        IGNORED
    }

    /**
     * The result of one entry.
     *
     * @param remainingNanos challenge time until the portal is exposed: the full delay when {@link Kind#ANNOUNCED}, what
     *                       remains when {@link Kind#PENDING} (zero if it is due on the next tick), zero otherwise
     * @param next           the round's End portals after the entry
     */
    public record Entry(Kind kind, long remainingNanos, EndPortals next) {
        public Entry {
            Objects.requireNonNull(kind); Objects.requireNonNull(next);
            if (remainingNanos < 0) throw new IllegalArgumentException("Invalid remaining time");
        }
    }

    /** Whether {@code player} counts toward the End's occupancy and a portal's entrants. */
    public static boolean validHuman(Participant player) {
        return player != null && player.role() == ParticipantRole.HUMAN_ACTIVE && player.online();
    }

    /**
     * {@code playerId} entered the round's End from the overworld through the portal at {@code place}, judged on
     * {@code round} as captured for the transition ({@link RoundEngine#proposeEndPortalEntry} uses exactly this, so the
     * platform can recompute the same {@link Entry} from the transition's {@code before}). Entering also marks the End
     * occupied from now if it was empty.
     */
    public static Entry enter(RoundSnapshot round, UUID playerId, EndPortalPlace place) {
        Objects.requireNonNull(place);
        var state = round.commons().endPortals();
        if (!live(round) || !validHuman(round.participants().get(playerId))) return new Entry(Kind.IGNORED, 0, state);
        long now = round.challengeNanos(), delay = delayNanos(round.rules());
        var occupied = state.occupiedSince().isPresent() ? state : state.withOccupiedSince(OptionalLong.of(now));
        var portal = state.portals().get(place);
        var portals = new TreeMap<>(state.portals());
        if (portal == null) {
            if (portals.size() >= EndPortals.MAX_PORTALS) return new Entry(Kind.IGNORED, 0, state);
            portals.put(place, EndPortals.Portal.counting(now, playerId));
            return new Entry(Kind.ANNOUNCED, delay, occupied.withPortals(portals));
        }
        if (!portal.revealed()) {
            var entrants = new HashSet<>(portal.entrants());
            entrants.add(playerId);
            portals.put(place, portal.withEntrants(entrants));
            return new Entry(Kind.PENDING, remaining(delay, now - portal.sinceNanos()), occupied.withPortals(portals));
        }
        if (state.occupiedSince().isEmpty()) return new Entry(Kind.ANNOUNCED, delay, occupied);
        long occupiedFor = now - state.occupiedSince().getAsLong();
        return occupiedFor < delay ? new Entry(Kind.PENDING, remaining(delay, occupiedFor), state) : new Entry(Kind.VISIBLE, 0, state);
    }

    /**
     * The platform's once-a-second report of who stands in the round's End, applied to {@code round} as captured: each
     * counting portal keeps only the entrants still valid humans in {@code inEnd} and is forgotten once none is left; the
     * End is occupied from now if a valid human is in it and was not already, and no longer otherwise; then each
     * counting portal whose delay has run out is revealed. Outside a live round nothing changes. Returns the very same
     * state when nothing changed.
     */
    public static EndPortals tick(RoundSnapshot round, Set<UUID> inEnd) {
        Objects.requireNonNull(inEnd);
        var state = round.commons().endPortals();
        if (!live(round)) return state;
        long now = round.challengeNanos(), delay = delayNanos(round.rules());
        var present = new HashSet<UUID>();
        for (var id : inEnd) if (validHuman(round.participants().get(id))) present.add(id);
        var portals = new TreeMap<EndPortalPlace, EndPortals.Portal>();
        state.portals().forEach((place, portal) -> {
            if (portal.revealed()) { portals.put(place, portal); return; }
            var entrants = new HashSet<>(portal.entrants());
            entrants.retainAll(present);
            if (entrants.isEmpty()) return; // Every entrant left: the countdown is cancelled and the portal unknown again.
            portals.put(place, now - portal.sinceNanos() >= delay ? portal.reveal() : portal.withEntrants(entrants));
        });
        var occupied = present.isEmpty() ? OptionalLong.empty()
                : state.occupiedSince().isPresent() ? state.occupiedSince() : OptionalLong.of(now);
        var next = new EndPortals(portals, occupied);
        return next.equals(state) ? state : next;
    }

    /**
     * The revealed portals to show now, by place: all of them once the End has held a valid human for the delay, none
     * otherwise. {@code now} is the current challenge time.
     */
    public static List<EndPortalPlace> visible(EndPortals state, long now, long delayNanos) {
        var since = state.occupiedSince();
        if (since.isEmpty() || now - since.getAsLong() < delayNanos) return List.of();
        return state.portals().entrySet().stream().filter(e -> e.getValue().revealed()).map(Map.Entry::getKey).toList();
    }

    /**
     * {@link #visible(EndPortals, long, long)} for {@code round}: pass the live view ({@code RoundEngine.view()}), whose
     * challenge time is current, rather than the last commit, which lags it by up to a tick.
     */
    public static List<EndPortalPlace> visible(RoundSnapshot round) {
        return visible(round.commons().endPortals(), round.challengeNanos(), delayNanos(round.rules()));
    }

    /**
     * The portals a commit revealed for the first time, by place: revealed in {@code after} but not in {@code before}.
     * Only a tick reveals a portal and nothing un-reveals one within a round, so this holds for any commit.
     */
    public static List<EndPortalPlace> newlyRevealed(RoundSnapshot before, RoundSnapshot after) {
        if (!before.roundId().equals(after.roundId())) return List.of();
        var earlier = before.commons().endPortals().portals();
        return after.commons().endPortals().portals().entrySet().stream()
                .filter(e -> e.getValue().revealed())
                .filter(e -> { var was = earlier.get(e.getKey()); return was == null || !was.revealed(); })
                .map(Map.Entry::getKey).toList();
    }

    private static boolean live(RoundSnapshot round) {
        return round.result() == null && (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE);
    }

    private static long remaining(long delay, long elapsed) { return Math.max(0, delay - elapsed); }
}
