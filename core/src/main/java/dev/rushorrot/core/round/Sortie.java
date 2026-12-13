package dev.rushorrot.core.round;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A monster's current personal hunt (docs/plan/悬赏分档与追猎强度.md §3–§5). What the hunt brings and how strong its
 * skills are follow its quarry's stars ({@link HuntPressure#quarryStars}): the current ones while the quarry is an active
 * human, and once it no longer is, the ones it had at that moment ({@code quarryFell}). Beyond that nothing about them is
 * kept here; the one exception is a skeleton's reserve arrows, a stock that builds up over the sortie.
 *
 * @param quarry  the human it was sent onto from the camp, while it is out: every deployed monster has one
 *                ({@link Participant}); never kept in the camp
 * @param landing committed from the camp, but the platform has not yet confirmed that the body reached its drop
 *                point. Ending a sortie that never landed cancels it: nothing it froze was used, so everything goes
 *                back to the camp with no wait. Only an outing with a quarry can be landing
 * @param reserve the reserve arrows (备箭, docs/plan/骷髅专武.md §5.1) of a landed skeleton whose bow has them; full at
 *                every landing, a resumed sortie's too, and never kept in the camp
 * @param quarryFell the quarry's stars at the moment it stopped being an active human (fell, withdrew, was disqualified)
 *                   while this sortie was out on it; the sortie reads them until it ends, a new life of the quarry's
 *                   included. Empty while the quarry is still the active human it was sent onto
 */
public record Sortie(Optional<UUID> quarry, boolean landing, Optional<Reserve> reserve, Optional<Integer> quarryFell) {
    public static final Sortie NONE = new Sortie(Optional.empty(), false, Optional.empty(), Optional.empty());

    public Sortie {
        Objects.requireNonNull(quarry); Objects.requireNonNull(reserve); Objects.requireNonNull(quarryFell);
        if (landing && quarry.isEmpty() || reserve.isPresent() && (landing || quarry.isEmpty())
                || quarryFell.isPresent() && (quarry.isEmpty() || quarryFell.get() < 1 || quarryFell.get() > Bounty.MAX_STARS))
            throw new IllegalArgumentException("Invalid sortie");
    }

    public Sortie(Optional<UUID> quarry, boolean landing, Optional<Reserve> reserve) {
        this(quarry, landing, reserve, Optional.empty());
    }

    /**
     * The reserve arrows and the quarry's stars whose table ({@link HuntPressure#reserveArrows},
     * {@link HuntPressure#reserveIntervalMillis}) they were last settled under. The quarry changing stars moves the
     * stock onto the new table from that moment on ({@link #restar}).
     */
    public record Reserve(ArrowReserve stock, int stars) {
        public Reserve {
            Objects.requireNonNull(stock);
            if (stars < 1 || stars > Bounty.MAX_STARS) throw new IllegalArgumentException("Invalid reserve stars");
            // Arrows above a lower cap stay, but never above the highest one: no table ever filled a stock past it.
            if (stock.arrows() > HuntPressure.MAX_RESERVE_ARROWS) throw new IllegalArgumentException("Invalid reserve arrows");
        }

        /** A full stock against a quarry of {@code stars}, at {@code now}. */
        public static Reserve full(int stars, long now) {
            return new Reserve(ArrowReserve.full(HuntPressure.reserveArrows(stars), now), HuntPressure.tier(stars));
        }

        /** The stock at {@code now}, on the table it is on. */
        public ArrowReserve.Reading at(long now) { return stock.at(now, cap(), intervalMillis()); }

        /** The stock moved onto the table of a quarry of {@code newStars} at {@code now}; itself when the stars are the same. */
        public Reserve restar(int newStars, long now) {
            int tier = HuntPressure.tier(newStars);
            if (tier == stars) return this;
            return new Reserve(stock.rebase(now, cap(), intervalMillis(), HuntPressure.reserveArrows(tier),
                    HuntPressure.reserveIntervalMillis(tier)), tier);
        }

        /** One arrow spent at {@code now}, on the table it is on; {@link IllegalStateException} with none to hand. */
        public Reserve spend(long now) { return new Reserve(stock.spend(now, cap(), intervalMillis()), stars); }

        /**
         * The stock read at {@code now} against a quarry of {@code quarryStars}: settled on the table it is on up to
         * {@code now}, then moved onto that quarry's table ({@link #restar}). The one reading the engine spends against
         * and the platform shows, each with the stars of the round it holds.
         */
        public ArrowReserve.Reading at(int quarryStars, long now) { return restar(quarryStars, now).at(now); }

        /**
         * One arrow spent at {@code now} against a quarry of {@code quarryStars}: settled and moved onto that quarry's
         * table ({@link #restar}), then spent; empty with none to hand, the stock then left as it was. The engine's spend
         * ({@code RoundEngine.proposeArrowSpent}) and the platform's reading of the spends it has queued both come here.
         */
        public java.util.Optional<Reserve> spend(int quarryStars, long now) {
            var moved = restar(quarryStars, now);
            return moved.at(now).arrows() == 0 ? java.util.Optional.empty() : java.util.Optional.of(moved.spend(now));
        }

        public int cap() { return HuntPressure.reserveArrows(stars); }
        public long intervalMillis() { return HuntPressure.reserveIntervalMillis(stars); }
    }

    /** Sent onto {@code quarry} from the camp; it is {@linkplain #landing landing} until the platform puts it down. */
    public static Sortie onto(UUID quarry) {
        return new Sortie(Optional.of(Objects.requireNonNull(quarry)), true, Optional.empty(), Optional.empty());
    }

    /** The body reached its drop point, with {@code reserve} if its bow stocks reserve arrows. */
    Sortie landed(Optional<Reserve> reserve) { return new Sortie(quarry, false, reserve, quarryFell); }

    Sortie withReserve(Reserve value) { return new Sortie(quarry, landing, Optional.of(value), quarryFell); }

    /** The quarry stopped being an active human with {@code stars}; a sortie that already holds its quarry's fall keeps it. */
    Sortie quarryFellAt(int stars) {
        return quarryFell.isPresent() ? this : new Sortie(quarry, landing, reserve, Optional.of(HuntPressure.tier(stars)));
    }
}
