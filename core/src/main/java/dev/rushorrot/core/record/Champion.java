package dev.rushorrot.core.record;

import dev.rushorrot.core.round.PlayerSkin;
import java.util.Objects;
import java.util.UUID;

/**
 * The reigning champion: the winner of the latest completed round with an established winner, uncertain timing or not.
 *
 * @param round    the round they won
 * @param defenses settled rounds since then, of any result, that did not crown anyone new
 * @param skin     the skin they entered that round with; {@code null} when unknown
 */
public record Champion(UUID playerId, String playerName, PlayerSkin skin, RoundHistory round, long defenses) {
    public Champion {
        Objects.requireNonNull(playerId); Objects.requireNonNull(playerName); Objects.requireNonNull(round);
        if (defenses < 0 || !round.effectiveWinner().map(playerId::equals).orElse(false)) {
            throw new IllegalArgumentException("Invalid champion");
        }
    }
}
