package dev.rushorrot.core.round;

import java.util.Objects;

/**
 * Where a revival totem was registered to lie, independent of Minecraft types: the platform's dimension identifier (a
 * level key such as {@code minecraft:overworld}, or a round world's own key) and a block position. Core never
 * interprets it; it travels with the registration so a waypoint or an announcement still knows it after a restart.
 */
public record TotemPlace(String dimension, int x, int y, int z) {
    /** Longest dimension identifier kept; a level key is far shorter. */
    public static final int MAX_DIMENSION_LENGTH = 256;

    public TotemPlace {
        Objects.requireNonNull(dimension);
        if (dimension.isEmpty() || dimension.length() > MAX_DIMENSION_LENGTH) throw new IllegalArgumentException("Invalid totem dimension");
    }
}
