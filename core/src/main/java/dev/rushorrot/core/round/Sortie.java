package dev.rushorrot.core.round;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A monster's current personal hunt (docs/plan/悬赏分档与追猎强度.md §3–§5). What the hunt brings and how strong its
 * skills are follow its quarry's current stars ({@link HuntPressure#quarryStars}), so nothing about them is kept here;
 * the one exception is a skeleton's reserve arrows, a stock that builds up over the sortie.
 *
 * @param quarry  the human it was sent onto from the camp, while it is out; never kept in the camp
 * @param landing committed from the camp, but the platform has not yet confirmed that the body reached its drop
 *                point. Ending a sortie that never landed cancels it: nothing it froze was used, so everything goes
 *                back to the camp with no wait. Only an outing with a quarry can be landing
 * @param reserve the reserve arrows (备箭, docs/plan/骷髅专武.md §5.1) of a landed skeleton whose bow has them; full at
 *                every landing, a resumed sortie's too, and never kept in the camp
 */
public record Sortie(Optional<UUID> quarry, boolean landing, Optional<Reserve> reserve) {
    public static final Sortie NONE = new Sortie(Optional.empty(), false, Optional.empty());

    public Sortie {
        Objects.requireNonNull(quarry); Objects.requireNonNull(reserve);
        if (landing && quarry.isEmpty() || reserve.isPresent() && (landing || quarry.isEmpty()))
            throw new IllegalArgumentException("Invalid sortie");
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

        /** One arrow spent at {@code now}; {@link IllegalStateException} with none to hand. */
        public Reserve spend(long now) { return new Reserve(stock.spend(now, cap(), intervalMillis()), stars); }

        public int cap() { return HuntPressure.reserveArrows(stars); }
        public long intervalMillis() { return HuntPressure.reserveIntervalMillis(stars); }
    }

    /** Sent onto {@code quarry} from the camp; it is {@linkplain #landing landing} until the platform puts it down. */
    public static Sortie onto(UUID quarry) {
        return new Sortie(Optional.of(Objects.requireNonNull(quarry)), true, Optional.empty());
    }

    /** The body reached its drop point, with {@code reserve} if its bow stocks reserve arrows. */
    Sortie landed(Optional<Reserve> reserve) { return new Sortie(quarry, false, reserve); }

    Sortie withReserve(Reserve value) { return new Sortie(quarry, landing, Optional.of(value)); }
}
