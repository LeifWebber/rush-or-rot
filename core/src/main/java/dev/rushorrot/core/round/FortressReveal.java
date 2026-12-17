package dev.rushorrot.core.round;

import dev.rushorrot.core.config.RulesConfig;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 下界要塞的发现与公布 (docs/plan/命运图腾与下界要塞.md §3): the first participant to walk into a nether fortress as an active
 * human discovers it, and {@linkplain #revealNanos a delay} of challenge time later it is revealed to every human for the
 * rest of the round. Each fortress counts on its own; later visitors neither restart its countdown nor take it over, and
 * nothing its discoverer does afterwards (leaving, dying, disconnecting) cancels it. Challenge time freezes with a pause,
 * a rescue or a round without online humans, and every countdown with it. Also records the spawners removed from the
 * round's nether (§5 有笼判定). Pure functions over {@link NetherFortresses}; {@link RoundEngine} applies them.
 */
public final class FortressReveal {
    /** Challenge seconds between a fortress's discovery and its reveal. */
    public static final String KEY = "fortress.revealSeconds";
    public static final long DEFAULT_SECONDS = 180;

    /** The rules' defaults, in the shape {@link RulesConfig}'s default tables take. */
    public static final Map<String, Double> DEFAULTS = Map.of(KEY, (double) DEFAULT_SECONDS);

    /** The largest delay {@link RulesConfig} accepts: a day of challenge time, far beyond any round. */
    public static final long MAX_SECONDS = 86_400;

    private FortressReveal() {}

    /** The reveal delay in whole seconds, as players are told it. */
    public static long revealSeconds(RulesConfig rules) { return rules.longValue(KEY); }

    /** The reveal delay. */
    public static long revealNanos(RulesConfig rules) { return Math.multiplyExact(revealSeconds(rules), 1_000_000_000L); }

    /** What a report of a human walking into a fortress means. */
    public enum Kind {
        /** The fortress was undiscovered: the reporter is its discoverer, and its countdown starts now. */
        DISCOVERED,
        /** Someone discovered it before, the reporter perhaps: nothing changes. */
        KNOWN,
        /** Not a reporter who may discover, not a live round, or no room for another fortress: nothing changes. */
        IGNORED
    }

    /** The result of one report: its {@link Kind} and the round's fortresses after it. */
    public record Discovery(Kind kind, NetherFortresses next) {
        public Discovery { Objects.requireNonNull(kind); Objects.requireNonNull(next); }
    }

    /** A fortress a commit revealed: who discovered it, and where markers aim. */
    public record Reveal(NetherFortresses.Start start, UUID discoverer, StructurePlace anchor) {
        public Reveal { Objects.requireNonNull(start); Objects.requireNonNull(discoverer); Objects.requireNonNull(anchor); }
    }

    /**
     * Whether {@code playerId}'s life {@code lifeSequence} may discover a fortress on {@code round}: the same conditions
     * as recording a fortress among their deeds ({@link RoundEngine#deedChanges}), a live round and that life of an
     * active human. A monster, a spectator or anyone outside the round never discovers one.
     */
    public static boolean mayDiscover(RoundSnapshot round, UUID playerId, int lifeSequence) {
        var player = round.participants().get(playerId);
        return live(round) && player != null && player.role() == ParticipantRole.HUMAN_ACTIVE && player.lifeSequence() == lifeSequence;
    }

    /**
     * {@code playerId}'s life {@code lifeSequence} walked into the fortress started in {@code start}, whose markers aim at
     * {@code anchor}, judged on {@code round} as captured for the transition ({@link RoundEngine#proposeFortressDiscovery}
     * applies exactly this, so the platform can recompute the same {@link Discovery} from the transition's
     * {@code before}). The first such report discovers the fortress at the round's current challenge time; any later
     * one, whoever makes it, changes nothing, not even the anchor.
     */
    public static Discovery discover(RoundSnapshot round, UUID playerId, int lifeSequence,
            NetherFortresses.Start start, StructurePlace anchor) {
        Objects.requireNonNull(start); Objects.requireNonNull(anchor);
        var state = round.commons().netherFortresses();
        if (!mayDiscover(round, playerId, lifeSequence)) return new Discovery(Kind.IGNORED, state);
        if (state.fortresses().containsKey(start)) return new Discovery(Kind.KNOWN, state);
        if (state.fortresses().size() >= NetherFortresses.MAX_FORTRESSES) return new Discovery(Kind.IGNORED, state);
        var fortress = new NetherFortresses.Fortress(anchor, playerId, round.challengeNanos(), false);
        return new Discovery(Kind.DISCOVERED, state.withFortress(start, fortress));
    }

    /**
     * The once-a-second tick on {@code round} as captured: every discovered fortress whose delay has run out by its
     * challenge time is revealed. Outside a live round nothing changes. Returns the very same state when nothing changed.
     */
    public static NetherFortresses tick(RoundSnapshot round) {
        var state = round.commons().netherFortresses();
        if (!live(round)) return state;
        long now = round.challengeNanos(), delay = revealNanos(round.rules());
        Map<NetherFortresses.Start, NetherFortresses.Fortress> next = null;
        for (var entry : state.fortresses().entrySet()) {
            var fortress = entry.getValue();
            if (fortress.revealed() || now - fortress.discoveredNanos() < delay) continue;
            if (next == null) next = new LinkedHashMap<>(state.fortresses());
            next.put(entry.getKey(), fortress.reveal());
        }
        return next == null ? state : new NetherFortresses(next, state.brokenSpawners());
    }

    /**
     * The fortresses a commit revealed for the first time, in discovery order: revealed in {@code after} but not in
     * {@code before}. Only a tick reveals a fortress and nothing un-reveals one within a round, so this holds for any
     * commit; the platform's commit listener broadcasts these.
     */
    public static List<Reveal> newlyRevealed(RoundSnapshot before, RoundSnapshot after) {
        if (!before.roundId().equals(after.roundId())) return List.of();
        var earlier = before.commons().netherFortresses().fortresses();
        return after.commons().netherFortresses().fortresses().entrySet().stream()
                .filter(e -> e.getValue().revealed())
                .filter(e -> { var was = earlier.get(e.getKey()); return was == null || !was.revealed(); })
                .map(e -> new Reveal(e.getKey(), e.getValue().discoverer(), e.getValue().anchor())).toList();
    }

    /**
     * Whether {@code round}'s world still stands, so a spawner removed from its nether counts: any phase before the round
     * is settled, recovery aside. A spawner may be removed by anyone or anything (a human, a monster, an explosion, a
     * wither, a command), so no player is asked for.
     */
    public static boolean worldStands(RoundSnapshot round) {
        return round.result() == null && switch (round.phase()) {
            case PREPARING, WAITING, COUNTDOWN, RUNNING, RESCUE -> true;
            case SETTLING, CELEBRATING, ROTATING, RECOVERY_REQUIRED -> false;
        };
    }

    /**
     * A spawner was removed at {@code place} in {@code round}'s nether: recorded once ({@link RoundEngine#proposeSpawnerBroken}
     * applies exactly this). The very same state when it is recorded already, the world no longer stands, or the record
     * is full.
     */
    public static NetherFortresses recordBrokenSpawner(RoundSnapshot round, StructurePlace place) {
        Objects.requireNonNull(place);
        var state = round.commons().netherFortresses();
        if (!worldStands(round) || state.spawnerBroken(place)
                || state.brokenSpawners().size() >= NetherFortresses.MAX_BROKEN_SPAWNERS) return state;
        return state.withBrokenSpawner(place);
    }

    /** Whether a spawner was removed at {@code place} in {@code round}'s nether this round. */
    public static boolean spawnerBroken(RoundSnapshot round, StructurePlace place) {
        return round.commons().netherFortresses().spawnerBroken(place);
    }

    private static boolean live(RoundSnapshot round) {
        return round.result() == null && (round.phase() == RoundPhase.RUNNING || round.phase() == RoundPhase.RESCUE);
    }
}
