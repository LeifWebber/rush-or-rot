package dev.rushorrot.core.round;

/**
 * A stock of reserve arrows (备箭, docs/plan/骷髅专武.md §5.1) as it stood at one moment: {@code arrows} at
 * {@code atEpochMillis}. It is only rewritten when something happens to it (an arrow spent, a new table); in between,
 * {@link #at} works out the stock from the time passed.
 *
 * <p>Below the cap, one arrow comes every interval, counted from {@code atEpochMillis}, until the cap; at or above it
 * nothing comes, and arrows above the cap (left from a higher cap) stay until spent. Pure arithmetic over wall-clock
 * epoch milliseconds; a clock that went back counts as no time passed.
 *
 * @param arrows        the stock at {@code atEpochMillis}
 * @param atEpochMillis the moment of {@code arrows}; below the cap, also where the arrow under way started coming
 */
public record ArrowReserve(int arrows, long atEpochMillis) {
    public ArrowReserve {
        if (arrows < 0 || atEpochMillis < 0) throw new IllegalArgumentException("Invalid arrow reserve");
    }

    /**
     * The stock read at one moment.
     *
     * @param arrows        arrows to hand
     * @param progress      how far the next arrow has come, 0 to 1 (exclusive); 0 while nothing is coming
     * @param nextInMillis  how long until the next arrow; 0 while nothing is coming
     */
    public record Reading(int arrows, double progress, long nextInMillis) {
        /** Whether another arrow is on its way. */
        public boolean recharging() { return nextInMillis > 0; }
    }

    /** A full stock of {@code cap} arrows at {@code now}: nothing coming. */
    public static ArrowReserve full(int cap, long now) {
        requireTable(cap, 1);
        return new ArrowReserve(cap, now);
    }

    /** The stock at {@code now} under a cap of {@code cap} arrows, one every {@code intervalMillis}. */
    public Reading at(long now, int cap, long intervalMillis) {
        var settled = settle(now, cap, intervalMillis);
        if (settled.arrows >= cap) return new Reading(settled.arrows, 0, 0);
        long into = Math.max(0, now - settled.atEpochMillis);
        return new Reading(settled.arrows, (double) into / intervalMillis, intervalMillis - into);
    }

    /**
     * The same stock rewritten at {@code now}: the arrows that came since are counted in, and below the cap the arrow
     * under way keeps the time it has already come; at or above the cap the moment is simply {@code now}.
     */
    public ArrowReserve settle(long now, int cap, long intervalMillis) {
        requireTable(cap, intervalMillis);
        if (now < 0) throw new IllegalArgumentException("Invalid epoch millis");
        if (arrows >= cap) return now == atEpochMillis ? this : new ArrowReserve(arrows, now);
        long elapsed = Math.max(0, now - atEpochMillis);
        long came = elapsed / intervalMillis;
        if (came >= cap - arrows) return new ArrowReserve(cap, now);
        return new ArrowReserve(arrows + (int) came, now - elapsed % intervalMillis);
    }

    /**
     * One arrow spent at {@code now}. A stock at or above the cap had nothing coming, so the next arrow starts coming
     * from {@code now}; below it, the arrow under way keeps coming as it was.
     *
     * @throws IllegalStateException with no arrow to hand
     */
    public ArrowReserve spend(long now, int cap, long intervalMillis) {
        var settled = settle(now, cap, intervalMillis);
        if (settled.arrows == 0) throw new IllegalStateException("No reserve arrow to spend");
        return new ArrowReserve(settled.arrows - 1, settled.arrows >= cap ? now : settled.atEpochMillis);
    }

    /**
     * The stock moved onto a new table at {@code now} (its quarry changed stars): settled under the old cap and
     * interval up to {@code now}, then going on under the new ones. The arrow under way keeps the share of its interval
     * it had come, so a change of table neither loses progress nor makes an arrow out of nothing. Arrows above the new
     * cap stay, with nothing coming until they are spent below it; a stock that was full under the old cap and is
     * below the new one starts its next arrow at {@code now}.
     */
    public ArrowReserve rebase(long now, int oldCap, long oldIntervalMillis, int newCap, long newIntervalMillis) {
        requireTable(newCap, newIntervalMillis);
        var settled = settle(now, oldCap, oldIntervalMillis);
        if (settled.arrows >= newCap || settled.arrows >= oldCap) return new ArrowReserve(settled.arrows, now);
        double share = (double) (now - settled.atEpochMillis) / oldIntervalMillis;
        long into = Math.min(newIntervalMillis - 1, Math.round(share * newIntervalMillis));
        return new ArrowReserve(settled.arrows, Math.max(0, now - into));
    }

    private static void requireTable(int cap, long intervalMillis) {
        if (cap <= 0 || intervalMillis <= 0) throw new IllegalArgumentException("Invalid arrow reserve table");
    }
}
