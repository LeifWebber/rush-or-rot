package dev.hardrush.core.record;

import java.util.Objects;
import java.util.UUID;

/**
 * A title one participant earned in a settled round, derived on read so a corrected winner is always respected.
 * {@code value} is the title's measure: first End entry challenge nanos, damage dealt to the first dragon,
 * humans killed as a monster, or revivals.
 */
public record RoundHighlight(Title title, UUID playerId, String playerName, double value) {
    public enum Title { END_PIONEER, DRAGON_SLAYER, TOP_HUNTER, NINE_LIVES }
    public RoundHighlight {
        Objects.requireNonNull(title); Objects.requireNonNull(playerId); Objects.requireNonNull(playerName);
        if (!Double.isFinite(value) || value < 0) throw new IllegalArgumentException("Invalid highlight value");
    }
}
