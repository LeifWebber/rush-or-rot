package dev.rushorrot.core.lobby;

/**
 * The shared archive's timing, in server ticks: turns at least {@link #TURN_GAP} apart for everyone together (clicks
 * in between are ignored), and the board back after {@link #IDLE_RETURN} without anyone using the archive.
 */
public final class ArchivePacing {
    /** About half a second between two turns of the shared pages. */
    public static final int TURN_GAP = 10;
    /** Thirty seconds without a turn or a look at the round list. */
    public static final int IDLE_RETURN = 600;

    private long lastTurn = Long.MIN_VALUE / 2, lastUse;

    /** Whether a turn may happen at {@code tick}; taking it starts the gap and counts as use. */
    public boolean turn(long tick) {
        if (tick - lastTurn < TURN_GAP) return false;
        lastTurn = tick;
        lastUse = tick;
        return true;
    }

    /** Someone used the archive without turning it (opened the round list): the idle time starts again. */
    public void use(long tick) { lastUse = tick; }

    /** Whether a page other than the board has gone unused long enough to give way to it. */
    public boolean idle(long tick, boolean onBoard) { return !onBoard && tick - lastUse >= IDLE_RETURN; }
}
