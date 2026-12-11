package dev.rushorrot.core.round;

import java.util.Objects;
import java.util.UUID;

/**
 * The revival totem the platform dropped at a death or a save: its drop token and where it lies. They travel together,
 * so the engine never registers a token without a place.
 */
public record TotemDropSpot(UUID token, TotemPlace place) {
    public TotemDropSpot { Objects.requireNonNull(token); Objects.requireNonNull(place); }
}
