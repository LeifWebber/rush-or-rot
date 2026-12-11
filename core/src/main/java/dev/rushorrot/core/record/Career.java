package dev.rushorrot.core.record;

import dev.rushorrot.core.round.PlayerSkin;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One player's record across every settled round they took part in.
 *
 * @param latestName    the name they played their latest settled round under
 * @param latestSkin    the latest skin known from their settled rounds; {@code null} when none was ever known
 * @param championships settled rounds they are the established winner of, uncertain timing or not
 * @param personalBest  their fastest eligible clear; empty when they have none
 * @param rank          their current place on the fastest-clear board; empty without a clear on it
 * @param endRounds     settled rounds in which they reached the End
 * @param monsterKills  humans they killed while a monster, over every settled round
 */
public record Career(UUID playerId, String latestName, PlayerSkin latestSkin, long roundsPlayed, long championships,
                     Optional<RoundHistory> personalBest, Optional<Integer> rank, long endRounds, long monsterKills) {
    public Career {
        Objects.requireNonNull(playerId); Objects.requireNonNull(latestName);
        Objects.requireNonNull(personalBest); Objects.requireNonNull(rank);
        if (roundsPlayed < 1 || championships < 0 || endRounds < 0 || monsterKills < 0
                || personalBest.isPresent() != rank.isPresent() || rank.isPresent() && rank.get() < 1
                || personalBest.isPresent() && !personalBest.get().leaderboardEligible()) {
            throw new IllegalArgumentException("Invalid career");
        }
    }
}
