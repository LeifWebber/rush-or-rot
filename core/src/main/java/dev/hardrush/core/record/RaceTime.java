package dev.hardrush.core.record;

/**
 * A clear time as the records show it, to the millisecond ({@code h:mm:ss.mmm}): the board ranks by milliseconds, so two
 * times that read the same always share a rank. Live clocks keep {@link LibraryText#clock}'s whole seconds.
 */
public final class RaceTime {
    private RaceTime() {}

    public static String format(long millis) {
        if (millis < 0) throw new IllegalArgumentException("Negative duration");
        long seconds = millis / 1_000;
        return seconds / 3_600 + ":" + pad(seconds / 60 % 60, 2) + ":" + pad(seconds % 60, 2) + "." + pad(millis % 1_000, 3);
    }

    private static String pad(long value, int width) {
        var text = Long.toString(value);
        return "0".repeat(Math.max(0, width - text.length())) + text;
    }
}
