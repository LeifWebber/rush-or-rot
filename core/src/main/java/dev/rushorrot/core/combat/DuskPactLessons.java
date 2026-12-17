package dev.rushorrot.core.combat;

import java.util.List;
import java.util.OptionalInt;

/**
 * The four teaching lines sent to the whole server as the contract's warning begins, three real seconds apart: at
 * 180, 177, 174 and 171 seconds left. They are told once per round, by the countdown alone: a clock that is paused,
 * jumped over the window, or a player who joins late never makes one up afterwards.
 *
 * <p>The lines are {@code Notices} markup: {@code **…**} is white, everything else gray, and "命运图腾" is gold with
 * its mouse-over wherever it appears.
 */
public final class DuskPactLessons {
    public static final List<String> LINES = List.of(
            "**系统：** 黄昏契约结束后，玩家的 **PVP** 将开始",
            "**系统：** 在本游戏中，击杀其他玩家，可以获得命运图腾",
            "**系统：** 持有命运图腾，你将获得一些对通关有关键帮助的能力，以及**复生的机会**",
            "**系统：** 同时，你也会成为怪物的**首要猎杀目标**");
    /** Seconds left at which the first line is told; each next one is {@link #GAP} seconds later on the countdown. */
    public static final int FIRST_SECONDS = DuskPact.WARNING_SECONDS;
    public static final int GAP = 3;

    private DuskPactLessons() {}

    /** Seconds left at which line {@code index} falls due. */
    public static int threshold(int index) { return FIRST_SECONDS - GAP * index; }

    /**
     * The line that falls due when the countdown runs from {@code previous} to {@code current} seconds left, or -1.
     * Line i is due when the countdown crossed its threshold T (from above T to T or below) and is still above
     * T - {@link #GAP}; so a jump past the whole window tells nothing, and one that lands inside a line's window tells
     * that line alone, never the lines it skipped.
     * The windows do not overlap, so at most one line is due.
     */
    public static int due(long previous, long current) {
        for (int i = 0; i < LINES.size(); i++) {
            long threshold = threshold(i);
            if (previous > threshold && current <= threshold && current > threshold - GAP) return i;
        }
        return -1;
    }

    /** The lines of one round already told, and where the countdown last stood. */
    public static final class Round {
        private static final long UNKNOWN = Long.MIN_VALUE;
        private long previous = UNKNOWN;
        private int told;

        /**
         * Feeds the next reading of a countdown that is running. Pausing needs no call: readings simply stop, and the
         * first one after it is compared with the last before it. The very first reading only starts the comparison.
         *
         * @return the line to tell now, if any; each line is returned at most once
         */
        public OptionalInt advance(long secondsLeft) {
            long before = previous;
            previous = secondsLeft;
            if (before == UNKNOWN) return OptionalInt.empty();
            int index = due(before, secondsLeft);
            if (index < 0 || (told & 1 << index) != 0) return OptionalInt.empty();
            told |= 1 << index;
            return OptionalInt.of(index);
        }
    }
}
