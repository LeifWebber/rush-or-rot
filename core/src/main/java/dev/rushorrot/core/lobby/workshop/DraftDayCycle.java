package dev.rushorrot.core.lobby.workshop;

/**
 * The clock in the toolbox's environment page (issue 145): one click moves a draft's day on to the next of vanilla's
 * four command time markers, the same ones {@code /time set day|noon|night|midnight} uses (the overworld day timeline,
 * period 24000 ticks).
 */
public final class DraftDayCycle {
    /** Ticks in one overworld day. */
    public static final int DAY_TICKS = 24000;

    /** Vanilla's command time markers of the overworld clock, in the order of a day. */
    public enum Marker {
        DAY("day", "清晨", 1000), NOON("noon", "正午", 6000), NIGHT("night", "黄昏", 13000), MIDNIGHT("midnight", "午夜", 18000);

        /** The marker's path in {@code minecraft:}. */
        public final String id;
        public final String label;
        /** Where in the day the marker sits. */
        public final int ticks;

        Marker(String id, String label, int ticks) { this.id = id; this.label = label; this.ticks = ticks; }

        /** The marker {@code /time set <id>} names. */
        public static java.util.Optional<Marker> byId(String id) {
            for (var marker : values()) if (marker.id.equals(id)) return java.util.Optional.of(marker);
            return java.util.Optional.empty();
        }
    }

    private DraftDayCycle() {}

    /** The tick within the day for a clock's total ticks. */
    public static int timeOfDay(long totalTicks) { return (int) Math.floorMod(totalTicks, (long) DAY_TICKS); }

    /** The first marker after {@code timeOfDay}, wrapping round to the next morning. */
    public static Marker next(int timeOfDay) {
        for (var marker : Marker.values()) if (marker.ticks > timeOfDay) return marker;
        return Marker.DAY;
    }

    /** The last marker the day has passed, the evening's until the next morning. */
    public static Marker current(int timeOfDay) {
        var current = Marker.MIDNIGHT;
        for (var marker : Marker.values()) if (marker.ticks <= timeOfDay) current = marker;
        return current;
    }

    /** The time of day on a 24-hour clock face, to the hour: tick 0 is 6 in the morning. */
    public static String clockFace(int timeOfDay) {
        return (timeOfDay / 1000 + 6) % 24 + " 点";
    }
}
