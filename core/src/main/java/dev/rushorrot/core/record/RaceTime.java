package dev.rushorrot.core.record;

/**
 * A clear time as the records show it, to the millisecond ({@code h:mm:ss.mmm}): the board ranks by milliseconds, so two
 * times that read the same always share a rank. Live clocks keep {@link RecordText#clock}'s whole seconds.
 */
public final class RaceTime {
    private RaceTime() {}

    /** The mark of a time the round could not measure for certain, as a phrase of its own. */
    public static final String IN_DOUBT = "计时存疑";

    public static String format(long millis) {
        if (millis < 0) throw new IllegalArgumentException("Negative duration");
        long seconds = millis / 1_000;
        return seconds / 3_600 + ":" + pad(seconds / 60 % 60, 2) + ":" + pad(seconds % 60, 2) + "." + pad(millis % 1_000, 3);
    }

    /**
     * A time an administrator typed, {@code h:mm:ss} or {@code h:mm:ss.mmm} (one to three decimals); empty when it is not
     * one. Minutes and seconds take two digits below 60, as {@link #format} writes them.
     */
    public static java.util.OptionalLong parse(String text) {
        var match = java.util.regex.Pattern.compile("(\\d{1,4}):([0-5]\\d):([0-5]\\d)(?:\\.(\\d{1,3}))?").matcher(text.strip());
        if (!match.matches()) return java.util.OptionalLong.empty();
        long millis = match.group(4) == null ? 0 : Long.parseLong((match.group(4) + "00").substring(0, 3));
        return java.util.OptionalLong.of(((Long.parseLong(match.group(1)) * 60 + Long.parseLong(match.group(2))) * 60
                + Long.parseLong(match.group(3))) * 1_000 + millis);
    }

    private static String pad(long value, int width) {
        var text = Long.toString(value);
        return "0".repeat(Math.max(0, width - text.length())) + text;
    }
}
