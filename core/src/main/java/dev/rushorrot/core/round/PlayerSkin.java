package dev.rushorrot.core.round;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * A player's {@code textures} profile property as the platform saw it when the player entered a round. Opaque to core:
 * {@code value} is the base64 texture payload, {@code signature} Mojang's signature of it, absent on offline servers.
 */
public record PlayerSkin(String value, String signature) {
    /** The most UTF-8 bytes of {@code value} and of {@code signature}; real textures are well below this. */
    public static final int MAX_BYTES = 8192;

    public PlayerSkin {
        Objects.requireNonNull(value);
        if (value.isEmpty() || tooLong(value) || signature != null && (signature.isEmpty() || tooLong(signature))) {
            throw new IllegalArgumentException("Invalid player skin");
        }
    }

    private static boolean tooLong(String text) { return text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES; }
}
