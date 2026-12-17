package dev.rushorrot.core.round;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A proposed mutation becomes public only after the snapshot transaction succeeds.
 *
 * @param totemReleases where the totem each human life it struck released went ({@link TotemDrop#release}), by victim
 *                      in the order the engine applied them: what a death batch or a totem save decided, which the
 *                      snapshots alone cannot tell apart when several fall at once ({@link TotemClaims}). Empty for
 *                      every other event. Memory only: it is never written with the snapshot.
 */
public record RoundTransition(UUID eventId, String eventType, RoundSnapshot before,
                              RoundSnapshot after, long capturedNanos, Map<UUID, TotemDrop.Release> totemReleases) {
    public RoundTransition {
        Objects.requireNonNull(eventId); Objects.requireNonNull(eventType);
        Objects.requireNonNull(before); Objects.requireNonNull(after);
        if (!before.roundId().equals(after.roundId()) || after.version() != before.version() + 1) {
            throw new IllegalArgumentException("Invalid transition revision");
        }
        totemReleases = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(totemReleases));
    }

    public RoundTransition(UUID eventId, String eventType, RoundSnapshot before, RoundSnapshot after, long capturedNanos) {
        this(eventId, eventType, before, after, capturedNanos, Map.of());
    }
}
