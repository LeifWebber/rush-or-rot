package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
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
     * Whether {@code id} still counts in {@code state} on {@code round}: a valid human, or one awaited back after a
     * restart ({@link EndPortals#unconfirmed}) who is still an active human and has not been online since.
     */
    private static boolean counts(RoundSnapshot round, EndPortals state, UUID id) {
        var player = round.participants().get(id);
        return validHuman(player) || state.unconfirmed().contains(id) && awaited(player);
    }

    private static boolean awaited(Participant player) {
        return player != null && player.role() == ParticipantRole.HUMAN_ACTIVE && !player.online();
    }

    /**
     * {@code playerId} entered the round's End from the overworld through the portal at {@code place}, judged on
     * {@code round} as captured for the transition ({@link RoundEngine#proposeEndPortalEntry} uses exactly this, so the
     * platform can recompute the same {@link Entry} from the transition's {@code before}).
     *
     * <p>The state is first brought up to the participants as they are now, as the next report would: an occupant or an
     * entrant who no longer counts (died, disconnected since the last report) is gone, a counting portal left without
     * entrants is unknown again, and an End left without occupants was empty. Only then is the entry judged, so an entry
     * made in the second between a lone entrant's death and the next report starts afresh instead of inheriting.
     * Entering also counts the entrant in the End, occupied from now if it was empty.
     */
    public static Entry enter(RoundSnapshot round, UUID playerId, EndPortalPlace place) {
        Objects.requireNonNull(place);
        var state = round.commons().endPortals();
        if (!live(round) || !validHuman(round.participants().get(playerId))) return new Entry(Kind.IGNORED, 0, state);
        long now = round.challengeNanos(), delay = delayNanos(round.rules());
        var occupants = new TreeSet<UUID>();
        for (var id : state.occupants()) if (counts(round, state, id)) occupants.add(id);
        boolean wasEmpty = occupants.isEmpty();
        var portals = new TreeMap<EndPortalPlace, EndPortals.Portal>();
        state.portals().forEach((at, portal) -> {
            if (portal.revealed()) { portals.put(at, portal); return; }
            var entrants = new HashSet<UUID>();
            for (var id : portal.entrants()) if (counts(round, state, id)) entrants.add(id);
            if (!entrants.isEmpty()) portals.put(at, portal.withEntrants(entrants));
        });
        occupants.add(playerId);
        var since = wasEmpty ? OptionalLong.of(now) : state.occupiedSince().isPresent() ? state.occupiedSince() : OptionalLong.of(now);
        var unconfirmed = new TreeSet<UUID>();
        for (var id : state.unconfirmed()) if (awaited(round.participants().get(id))) unconfirmed.add(id);
        var portal = portals.get(place);
        Kind kind;
        long remaining;
        if (portal == null) {
            if (portals.size() >= EndPortals.MAX_PORTALS) return new Entry(Kind.IGNORED, 0, state);
            portals.put(place, EndPortals.Portal.counting(now, playerId));
            kind = Kind.ANNOUNCED;
            remaining = delay;
        } else if (!portal.revealed()) {
            var entrants = new HashSet<>(portal.entrants());
            entrants.add(playerId);
            portals.put(place, portal.withEntrants(entrants));
            kind = Kind.PENDING;
            remaining = remaining(delay, now - portal.sinceNanos());
        } else if (wasEmpty) {
            kind = Kind.ANNOUNCED;
            remaining = delay;
        } else {
            long occupiedFor = now - since.getAsLong();
            kind = occupiedFor < delay ? Kind.PENDING : Kind.VISIBLE;
            remaining = remaining(delay, occupiedFor);
            if (kind == Kind.VISIBLE) remaining = 0;
        }
        var next = new EndPortals(portals, since, occupants, unconfirmed);
        return new Entry(kind, remaining, next.equals(state) ? state : next);
    }

    /**
     * The platform's once-a-second report of who stands in the round's End, applied to {@code round} as captured. The
     * valid humans in {@code inEnd}, and those still awaited back after a restart ({@link EndPortals#unconfirmed}), are
     * the End's occupants; each counting portal keeps only the entrants among them and is forgotten once none is left;
     * the End is occupied from now if it holds an occupant and was not already, and no longer otherwise; then each
     * counting portal whose delay has run out is revealed. Whoever of the awaited is back online, or no longer an active
     * human, is no longer awaited. Outside a live round nothing changes. Returns the very same state when nothing
     * changed.
     */
    public static EndPortals tick(RoundSnapshot round, Set<UUID> inEnd) {
        Objects.requireNonNull(inEnd);
        var state = round.commons().endPortals();
        if (!live(round)) return state;
        long now = round.challengeNanos(), delay = delayNanos(round.rules());
        var unconfirmed = new TreeSet<UUID>();
        // TODO: [Refactor] One awaited back who never returns keeps holding its countdown and the End's occupancy until
        //  it is no longer an active human: the round has no per-participant reconnect deadline to drop it by. Once a
        //  restart records when each body was last confirmed, let the awaiting end after round.reconnectMillis.
        for (var id : state.unconfirmed()) if (awaited(round.participants().get(id))) unconfirmed.add(id);
        var present = new TreeSet<>(unconfirmed);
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
        var next = new EndPortals(portals, occupied, present, unconfirmed);
        return next.equals(state) ? state : next;
    }

    /**
     * How long until the portal at {@code place} is exposed, on the live {@code round}: what remains of its countdown,
     * or, once revealed, of the End's wait before revealed portals show again. Empty when it is showing already, unknown,
     * waiting on an empty End, or the round is not live. The platform tells an entrant this when its client is ready.
     */
    public static OptionalLong remainingNanos(RoundSnapshot round, EndPortalPlace place) {
        if (!live(round)) return OptionalLong.empty();
        var state = round.commons().endPortals();
        var portal = state.portals().get(place);
        if (portal == null) return OptionalLong.empty();
        long now = round.challengeNanos(), delay = delayNanos(round.rules());
        if (!portal.revealed()) return OptionalLong.of(remaining(delay, now - portal.sinceNanos()));
        var since = state.occupiedSince();
        if (since.isEmpty() || now - since.getAsLong() >= delay) return OptionalLong.empty();
        return OptionalLong.of(delay - (now - since.getAsLong()));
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
