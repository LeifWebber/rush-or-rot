package dev.rushorrot.core.round;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A monster's current personal hunt (docs/plan/悬赏分档与追猎强度.md §3–§5). What the hunt brings and how strong its
 * skills are follow its quarry's current stars ({@link HuntPressure#quarryStars}), so nothing about them is kept here.
 *
 * @param quarry  the human it was sent onto from the camp, while it is out; never kept in the camp
 * @param landing committed from the camp, but the platform has not yet confirmed that the body reached its drop
 *                point. Ending a sortie that never landed cancels it: nothing it froze was used, so everything goes
 *                back to the camp with no wait. Only an outing with a quarry can be landing
 */
public record Sortie(Optional<UUID> quarry, boolean landing) {
    public static final Sortie NONE = new Sortie(Optional.empty(), false);

    public Sortie {
        Objects.requireNonNull(quarry);
        if (landing && quarry.isEmpty()) throw new IllegalArgumentException("Invalid sortie");
    }

    /** Sent onto {@code quarry} from the camp; it is {@linkplain #landing landing} until the platform puts it down. */
    public static Sortie onto(UUID quarry) {
        return new Sortie(Optional.of(Objects.requireNonNull(quarry)), true);
    }

    /** The body reached its drop point. */
    Sortie landed() { return new Sortie(quarry, false); }
}
