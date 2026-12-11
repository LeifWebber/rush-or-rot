package dev.rushorrot.core.round;

/**
 * Humans this participant killed while a monster, credited like the head a monster takes ({@link TotemDrop#release}),
 * and the challenge time of the latest: an equal count goes to whoever reached it first.
 */
public record MonsterKills(int count, long lastAtChallengeNanos) {
    public static final MonsterKills NONE = new MonsterKills(0, -1);

    public MonsterKills {
        if (count < 0 || (count == 0) != (lastAtChallengeNanos == -1) || lastAtChallengeNanos < -1) {
            throw new IllegalArgumentException("Invalid monster kill tally");
        }
    }

    MonsterKills plus(long challengeNanos) {
        return new MonsterKills(Math.addExact(count, 1), Math.max(challengeNanos, lastAtChallengeNanos));
    }
}
