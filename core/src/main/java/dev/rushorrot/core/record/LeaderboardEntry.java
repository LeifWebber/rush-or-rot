package dev.rushorrot.core.record;

import dev.rushorrot.core.round.PlayerSkin;
import java.util.Objects;
import java.util.UUID;

/**
 * One player's place on the server's single fastest-clear board: their best eligible round. Equal milliseconds share a
 * rank and the next rank skips (1, 1, 3).
 *
 * @param skin the skin the player entered that round with; {@code null} when unknown
 */
public record LeaderboardEntry(int rank, UUID playerId, String playerName, PlayerSkin skin, RoundHistory round) {
    public LeaderboardEntry {
        if (rank < 1) throw new IllegalArgumentException("Invalid rank");
        Objects.requireNonNull(playerId); Objects.requireNonNull(playerName); Objects.requireNonNull(round);
        if (!round.leaderboardEligible() || !playerId.equals(round.result().winner())) {
            throw new IllegalArgumentException("A leaderboard entry is its player's own eligible clear");
        }
    }
    public long challengeMillis() { return round.challengeMillis(); }
}
