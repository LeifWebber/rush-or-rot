package dev.rushorrot.locator;

import dev.rushorrot.core.round.NetherFortresses;
import dev.rushorrot.fortress.FortressSearch;
import dev.rushorrot.fortress.FortressSite;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * One receiver's 命运图腾 fortress guide as a small state machine (docs/plan/命运图腾与下界要塞.md 3 定位栏与动作栏): from
 * what the hands hold, the round's totem balance, the search and where the receiver stands, which fortress the deep red
 * bowtie points at, what the action bar's standing line says, and the one-shot line, if any, owed for a change the
 * player did not make. No server types: {@link TotemFortressGuide} feeds it once a tick for each receiver of
 * {@link FortressWaypoints} and {@link #leave}s it for everyone else.
 *
 * <ul>
 * <li><b>Aiming</b>: a totem in either hand while the balance is above zero (the balance is the authority, the items a
 * projection). The bowtie and the line follow the search alone, never falling back to a revealed fortress: found, the
 * fortress and its coordinates (hidden while the receiver stands in one of its pieces); still searching, or none as far
 * as the search looks, no bowtie and a line saying so. A fortress shown is kept while it still has a spawner and the new nearest is
 * not {@link FortressWaypoints#SWITCH_MARGIN} blocks nearer, so walking along an equal distance does not flicker.</li>
 * <li><b>Cages gone</b>: the fortress aimed at is replaced (by another, or by nothing) because it has no blaze spawner
 * left: told once, {@link Cue#CAGES_GONE}. Walking out of its reach or nearer to another tells nothing.</li>
 * <li><b>Not aiming</b>: the revealed aim, no line.</li>
 * <li><b>Spent</b>: the balance reaches zero while aiming, or within {@link #SPENT_GRACE_TICKS} of the hands letting
 * go (vanilla shrinks the totem in hand at once, the round's balance follows on commit), and the bowtie therefore moves
 * to a revealed fortress other than the one aimed at: told once, {@link Cue#SPENT}. With no revealed fortress the bowtie
 * just goes and nothing is said.</li>
 * </ul>
 */
public final class TotemFortressCourse {
    /** How long after the hands let go a balance reaching zero still counts as the last totem spent in hand. */
    static final int SPENT_GRACE_TICKS = 40;

    /** What the course asks of the world about fortresses, from the receiver's place. */
    public interface Fortresses {
        /** From the receiver to the fortress's anchor, in blocks. */
        double distance(FortressSite site);

        /** Whether the fortress still has a blaze spawner; empty while not known. */
        Optional<Boolean> caged(FortressSite site);
    }

    /** What the standing line says. */
    public enum Line {
        /** Nothing: not aiming, or standing in the fortress aimed at. */
        NONE,
        /** {@link dev.rushorrot.core.round.TotemFortressText#SEARCHING}. */
        SEARCHING,
        /** {@link dev.rushorrot.core.round.TotemFortressText#NONE}. */
        NO_FORTRESS,
        /** The coordinates of {@link Step#marker}. */
        BEARING
    }

    /** A one-shot line owed this tick. */
    public enum Cue {
        /** {@link dev.rushorrot.core.round.TotemFortressText#CAGES_GONE}. */
        CAGES_GONE,
        /** {@link dev.rushorrot.core.round.TotemFortressText#SPENT}. */
        SPENT,
        /** Entering the nether with a totem, none of it in hand: {@link dev.rushorrot.core.round.TotemFortressText#TAKE_UP}. */
        TAKE_UP,
        /** Entering the nether with a totem in hand: {@link dev.rushorrot.core.round.TotemFortressText#HELD}. */
        HELD
    }

    /** One tick's outcome: where the bowtie points, the standing line, and the one-shot line owed. */
    public record Step(Optional<FortressSite> marker, Line line, Optional<Cue> cue) {
        public Step { Objects.requireNonNull(marker); Objects.requireNonNull(line); Objects.requireNonNull(cue); }
    }

    private boolean aiming;
    /** The fortress the totem aimed at last, kept through a search that has not settled; null for none. */
    private FortressSite target;
    /** What the bowtie showed while aiming last; null for none. */
    private FortressSite aimedShown;
    /** Ticks left in which a balance reaching zero counts as spent in hand. */
    private int spentGrace;

    /**
     * One tick of a receiver.
     *
     * @param holding    whether either hand holds a fate totem
     * @param charges    the round's totem balance of this life
     * @param search     the search from the receiver's feet; asked only while aiming
     * @param revealed   the revealed aim for the receiver; asked only while not aiming
     * @param standingIn the fortress the receiver was last found standing in a piece of, if any
     * @param world      the fortresses as seen from the receiver
     */
    public Step step(boolean holding, int charges, Supplier<FortressSearch> search, Supplier<Optional<FortressSite>> revealed,
                     Optional<NetherFortresses.Start> standingIn, Fortresses world) {
        boolean aimingNow = holding && charges > 0;
        if (!aimingNow) {
            var marker = revealed.get();
            Optional<Cue> cue = Optional.empty();
            if (aiming) spentGrace = SPENT_GRACE_TICKS + 1;
            if (spentGrace > 0) {
                spentGrace--;
                if (charges <= 0) {
                    spentGrace = 0;
                    if (marker.isPresent() && !marker.get().equals(aimedShown)) cue = Optional.of(Cue.SPENT);
                }
            }
            aiming = false;
            target = null;
            return new Step(marker, Line.NONE, cue);
        }
        aiming = true;
        spentGrace = 0;
        var result = search.get();
        FortressSite found = result instanceof FortressSearch.Found(var site) ? site : null;
        // Hysteresis: the fortress shown stays while it still has a spawner and the nearest is not clearly nearer.
        if (found != null && target != null && !found.equals(target) && world.caged(target).orElse(false)
                && world.distance(target) - world.distance(found) <= FortressWaypoints.SWITCH_MARGIN) found = target;
        Optional<Cue> cue = Optional.empty();
        if (target != null && !target.equals(found)) {
            if (world.caged(target).filter(caged -> !caged).isPresent()) { cue = Optional.of(Cue.CAGES_GONE); target = null; }
            // Still caged, and nothing settled: kept, so a gone target is still noticed once the search settles.
            else if (!(result instanceof FortressSearch.Searching)) target = null;
        }
        if (found != null) target = found;
        aimedShown = found;
        Line line = found != null ? standingIn.filter(found.start()::equals).isPresent() ? Line.NONE : Line.BEARING
                : result instanceof FortressSearch.Searching ? Line.SEARCHING : Line.NO_FORTRESS;
        return new Step(Optional.ofNullable(found), line, cue);
    }

    /** The receiver is no receiver this tick (out of the nether, the round or the human role, the bar off): all forgotten. */
    public void leave() {
        aiming = false;
        target = null;
        aimedShown = null;
        spentGrace = 0;
    }

    /**
     * The one-shot line for a receiver who just came into the nether from another dimension: how to have the totem point
     * at a fortress when one is carried but not held, what the bowtie stands for when one is held, nothing without one.
     */
    public static Optional<Cue> entered(boolean holding, int charges) {
        if (charges <= 0) return Optional.empty();
        return Optional.of(holding ? Cue.HELD : Cue.TAKE_UP);
    }
}
