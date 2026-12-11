package dev.rushorrot.core.round;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * What one human life has shown of its strength: monster players it killed, the points its kills of other humans
 * scored (each worth the victim's stars at death) and the progress milestones it reached. Bound to {@code lifeSequence}: a record of another life reads as an empty one, so no death or
 * revival path has to clear it. Being hunted scores nothing: stars now decide how hard a human is pressed,
 * so a weak human harassed often must not climb into more pressure (docs/plan/悬赏分档与追猎强度.md).
 *
 * <p>{@code lockedStars} is an administrator's lock on this life's stars, {@link #UNLOCKED} when none: the record
 * keeps counting underneath, but the stars read as locked until the lock is lifted or the life ends.
 */
public record HumanThreat(int lifeSequence, int monsterKills, int humanKillPoints, Set<String> milestones, int lockedStars) {
    public static final int UNLOCKED = 0;
    public static final HumanThreat NONE = new HumanThreat(0, 0, 0, Set.of());

    public HumanThreat {
        milestones = Set.copyOf(milestones);
        if (lifeSequence < 0 || monsterKills < 0 || humanKillPoints < 0) throw new IllegalArgumentException("Invalid human threat");
        if (!Bounty.MILESTONES.keySet().containsAll(milestones)) throw new IllegalArgumentException("Unknown threat milestone");
        if (lockedStars != UNLOCKED && (lockedStars < 1 || lockedStars > Bounty.MAX_STARS)) {
            throw new IllegalArgumentException("Invalid locked bounty stars");
        }
    }

    public HumanThreat(int lifeSequence, int monsterKills, int humanKillPoints, Set<String> milestones) {
        this(lifeSequence, monsterKills, humanKillPoints, milestones, UNLOCKED);
    }

    public boolean locked() { return lockedStars != UNLOCKED; }

    /** This life's record, or an empty one when the stored record belongs to another life. */
    public HumanThreat forLife(int life) {
        return lifeSequence == life ? this : new HumanThreat(life, 0, 0, Set.of());
    }

    /** This life's record with its stars locked at {@code stars}, or released with {@link #UNLOCKED}. */
    HumanThreat lockedAt(int life, int stars) {
        var current = forLife(life);
        return new HumanThreat(life, current.monsterKills, current.humanKillPoints, current.milestones, stars);
    }

    HumanThreat killedMonster(int life) {
        var current = forLife(life);
        int kills = current.monsterKills == Integer.MAX_VALUE ? current.monsterKills : current.monsterKills + 1;
        return new HumanThreat(life, kills, current.humanKillPoints, current.milestones, current.lockedStars);
    }

    /** A kill of another human scores the victim's stars at death, so felling a strong rival counts for more. */
    HumanThreat killedHuman(int life, int victimStars) {
        if (victimStars < 1 || victimStars > Bounty.MAX_STARS) throw new IllegalArgumentException("Invalid bounty stars");
        var current = forLife(life);
        int points = (int) Math.min(Integer.MAX_VALUE, (long) current.humanKillPoints + victimStars);
        return new HumanThreat(life, current.monsterKills, points, current.milestones, current.lockedStars);
    }

    /** Unchanged when the milestone is not scored or already counted for this life. */
    HumanThreat reached(int life, String advancement) {
        Objects.requireNonNull(advancement);
        var current = forLife(life);
        if (!Bounty.MILESTONES.containsKey(advancement) || current.milestones.contains(advancement)) return current;
        var reached = new HashSet<>(current.milestones);
        reached.add(advancement);
        return new HumanThreat(life, current.monsterKills, current.humanKillPoints, reached, current.lockedStars);
    }
}
