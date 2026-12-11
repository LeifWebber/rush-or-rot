package dev.rushorrot.core.lobby.plan;

import java.util.Objects;
import java.util.Optional;

/**
 * The time and weather a lobby pack carries (issue 146): what the draft showed when it was published, and what the
 * installed lobby shows. Biomes travel beside it as {@link PackBiomes}.
 *
 * @param time         where the overworld clock stands, 0 to {@link #TIME_PERIOD} − 1: the tick within the day
 *                     ({@code time % 24000}, 0 is sunrise) and the day within the moon's cycle
 * @param dayCycle     whether the day moves on from there; otherwise the lobby stays at that moment
 * @param weatherCycle whether the weather changes by itself as in a vanilla world; otherwise it stays {@code weather}
 */
public record PackEnvironment(int time, boolean dayCycle, Weather weather, boolean weatherCycle) {
    /** Ticks in one overworld day. */
    public static final int DAY_TICKS = 24000;
    /** The moon's eight days: a clock taken modulo this keeps both the time of day and the moon phase. */
    public static final int TIME_PERIOD = 8 * DAY_TICKS;
    /** What a pack without an environment installs as, and what a new draft starts with: noon, clear, standing still. */
    public static final PackEnvironment DEFAULT = new PackEnvironment(6000, false, Weather.CLEAR, false);

    /** The weather {@code /weather clear|rain|thunder} sets. */
    public enum Weather {
        CLEAR("clear", "晴天"), RAIN("rain", "下雨"), THUNDER("thunder", "雷暴");

        /** How {@code pack.json} spells it. */
        public final String id;
        public final String label;
        Weather(String id, String label) { this.id = id; this.label = label; }

        public static Optional<Weather> byId(String id) {
            for (var weather : values()) if (weather.id.equals(id)) return Optional.of(weather);
            return Optional.empty();
        }
    }

    public PackEnvironment {
        Objects.requireNonNull(weather);
        if (time < 0 || time >= TIME_PERIOD) throw new IllegalArgumentException("时间必须在 0 到 " + (TIME_PERIOD - 1) + " 之间：" + time);
    }

    /** The environment standing at a clock's total ticks. */
    public static PackEnvironment at(long totalTicks, boolean dayCycle, Weather weather, boolean weatherCycle) {
        return new PackEnvironment((int) Math.floorMod(totalTicks, (long) TIME_PERIOD), dayCycle, weather, weatherCycle);
    }

    /** The tick within the day, 0 to 23999. */
    public int timeOfDay() { return time % DAY_TICKS; }
}
