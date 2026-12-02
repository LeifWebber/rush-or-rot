package dev.hardrush.core.record;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * The winner's appearance at the final blow: the platform's encoded equipment looks and lethal item. Core and
 * persistence never interpret {@code payload}.
 */
public record WinnerLook(UUID playerId, String payload) {
    public static final int MAX_PAYLOAD_BYTES = 65_536;
    public WinnerLook {
        Objects.requireNonNull(playerId); Objects.requireNonNull(payload);
        if (payload.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) throw new IllegalArgumentException("Winner look too large");
    }
}
