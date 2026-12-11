package dev.rushorrot.core.record;

import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.PlayerSkin;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * First-admission identity and accumulated participation; terminal values remain frozen.
 *
 * @param skin                     the skin the player entered with; {@code null} when the platform knew none
 * @param monsterKills             humans this player killed while a monster, credited like a monster's head
 * @param lastMonsterKillNanos     challenge time of the latest of those kills; {@code null} without any
 * @param lastRevivalNanos         challenge time of the latest revival; {@code null} without any (or unknown in old rounds)
 * @param firstDragonDamage        damage attributed to this player as a human on the round's first dragon; only a round
 *                                 whose first dragon died records any
 * @param lastDragonDamageSequence evidence sequence of this player's latest such hit; {@code null} without any
 */
public record ParticipantRecord(UUID playerId, String playerName, long joinedAtChallengeNanos,
                                long humanNanos, int deathCount, int revivalCount, int advancementCount,
                                Long firstEndNanos, ParticipantRole finalRole,
                                Set<String> advancementSetFingerprints, PlayerSkin skin,
                                int monsterKills, Long lastMonsterKillNanos, Long lastRevivalNanos,
                                double firstDragonDamage, Long lastDragonDamageSequence) {
    public ParticipantRecord {
        Objects.requireNonNull(playerId); Objects.requireNonNull(playerName); Objects.requireNonNull(finalRole);
        if (playerName.isBlank() || playerName.length() > 64 || joinedAtChallengeNanos < 0 || humanNanos < 0
                || deathCount < 0 || revivalCount < 0 || advancementCount < 0 || firstEndNanos != null && firstEndNanos < 0) {
            throw new IllegalArgumentException("Invalid participant record");
        }
        if (monsterKills < 0 || (monsterKills == 0) != (lastMonsterKillNanos == null)
                || lastMonsterKillNanos != null && lastMonsterKillNanos < 0
                || lastRevivalNanos != null && (lastRevivalNanos < 0 || revivalCount == 0)
                || !Double.isFinite(firstDragonDamage) || firstDragonDamage < 0
                || (firstDragonDamage == 0) != (lastDragonDamageSequence == null)
                || lastDragonDamageSequence != null && lastDragonDamageSequence < 0) {
            throw new IllegalArgumentException("Invalid participant honours");
        }
        advancementSetFingerprints = Set.copyOf(advancementSetFingerprints);
        if (advancementSetFingerprints.size() > 64 || advancementSetFingerprints.stream().anyMatch(value -> !value.matches("[0-9a-f]{64}"))) {
            throw new IllegalArgumentException("Invalid or unbounded advancement fingerprints");
        }
    }

    /** A record without a known skin, monster kills, revival time or first-dragon damage. */
    public ParticipantRecord(UUID playerId, String playerName, long joinedAtChallengeNanos,
                             long humanNanos, int deathCount, int revivalCount, int advancementCount,
                             Long firstEndNanos, ParticipantRole finalRole, Set<String> advancementSetFingerprints) {
        this(playerId, playerName, joinedAtChallengeNanos, humanNanos, deathCount, revivalCount, advancementCount,
                firstEndNanos, finalRole, advancementSetFingerprints, null, 0, null, null, 0, null);
    }

    public long humanMillis() { return humanNanos / 1_000_000; }
    public String advancementSetFingerprint() { return advancementSetFingerprints.stream().sorted().reduce((a, b) -> a + "," + b).orElse(""); }
    public boolean reachedEnd() { return firstEndNanos != null; }

    /** The same record with the progress fields a progress event changes. */
    public ParticipantRecord withProgress(int advancements, Long firstEnd, Set<String> fingerprints) {
        return new ParticipantRecord(playerId, playerName, joinedAtChallengeNanos, humanNanos, deathCount, revivalCount,
                advancements, firstEnd, finalRole, fingerprints, skin, monsterKills, lastMonsterKillNanos, lastRevivalNanos,
                firstDragonDamage, lastDragonDamageSequence);
    }
}
