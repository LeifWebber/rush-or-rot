package dev.hardrush.core.record;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * A participant's skin ({@code textures} property) as first seen in a round. Offline servers have no signed skin,
 * so either text may be absent. Texts are opaque to core and bounded by {@link #MAX_TEXT_BYTES}.
 */
public record ParticipantProfile(UUID roundId, UUID playerId, String skinValue, String skinSignature) {
    public static final int MAX_TEXT_BYTES = dev.hardrush.core.round.Trophy.MAX_TEXT_BYTES;
    public ParticipantProfile {
        Objects.requireNonNull(roundId); Objects.requireNonNull(playerId);
        if (!fits(skinValue) || !fits(skinSignature) || skinValue == null && skinSignature != null) {
            throw new IllegalArgumentException("Invalid participant profile");
        }
    }
    /** Whether {@code text} is absent or short enough to keep. */
    public static boolean fits(String text) {
        return text == null || text.getBytes(StandardCharsets.UTF_8).length <= MAX_TEXT_BYTES;
    }
}
