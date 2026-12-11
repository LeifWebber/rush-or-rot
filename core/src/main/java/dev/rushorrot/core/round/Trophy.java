package dev.rushorrot.core.round;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * A human's head taken by a monster player (docs/plan/猎杀成功与阵亡播报.md 2.2). Texts are opaque to core.
 *
 * @param id             names this head alone: the key of its camp projection, of dropping it and of picking it up
 * @param stars          the victim's stars when it died; 0 in a round without bounties
 * @param dimension      where the victim died: {@code overworld}, {@code nether} or {@code end}
 * @param challengeNanos the challenge time at the death
 * @param epitaph        the platform's encoded death message
 * @param skin           the platform's encoded skin, empty when the victim had none
 */
public record Trophy(UUID id, UUID victim, String victimName, int stars, String dimension,
                     long challengeNanos, String epitaph, String skin) {
    /** The most UTF-8 bytes of {@code epitaph} and of {@code skin}; the platform shortens longer texts beforehand. */
    public static final int MAX_TEXT_BYTES = 4096;
    private static final int MAX_STARS = 5;
    private static final Set<String> DIMENSIONS = Set.of("overworld", "nether", "end");

    public Trophy {
        Objects.requireNonNull(id); Objects.requireNonNull(victim); Objects.requireNonNull(victimName);
        Objects.requireNonNull(dimension); Objects.requireNonNull(epitaph); Objects.requireNonNull(skin);
        Participant.requireName(victimName);
        if (stars < 0 || stars > MAX_STARS) throw new IllegalArgumentException("Invalid trophy stars");
        if (!DIMENSIONS.contains(dimension)) throw new IllegalArgumentException("Invalid trophy dimension");
        if (challengeNanos < 0) throw new IllegalArgumentException("Invalid trophy time");
        if (epitaph.isEmpty() || tooLong(epitaph)) throw new IllegalArgumentException("Invalid trophy epitaph");
        if (tooLong(skin)) throw new IllegalArgumentException("Invalid trophy skin");
    }

    private static boolean tooLong(String text) { return text.getBytes(StandardCharsets.UTF_8).length > MAX_TEXT_BYTES; }
}
