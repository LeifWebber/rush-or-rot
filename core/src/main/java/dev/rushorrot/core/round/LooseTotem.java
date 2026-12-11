package dev.rushorrot.core.round;

import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * A revival totem lying in the world (docs/plan/复生图腾守恒.md 1.1 to 1.4): released by a human life that ended, or by
 * a revival totem that saved one, and not paid to a monster. The snapshot's registry, keyed by the platform's drop
 * token, is the only proof the entity may be picked up. In a coin round a totem nobody takes returns to the witch once
 * it expires ({@link TotemExpiry}); otherwise it never expires, and the round's end clears it.
 *
 * @param victim whose death, or used revival totem, released it: its owner
 * @param victimLife the victim's human life that ended, or that the totem saved
 * @param source a human's qualifying attack, or anything else ({@link Source#UNCLAIMED})
 * @param killer the credited human attacker, present exactly for {@link Source#HUMAN}; it earns nothing by itself
 * @param droppedAtChallengeNanos challenge time of the death batch or totem save that registered it
 * @param place where it lies: where the platform dropped it, or where the void since returned it
 *              ({@link RoundEngine#proposeLooseTotemMoved})
 * @param attendedAtChallengeNanos the latest challenge time, after it expired, at which the platform reported someone
 *                                 near it; empty until then
 */
public record LooseTotem(UUID victim, int victimLife, Source source, Optional<UUID> killer, long droppedAtChallengeNanos,
                         TotemPlace place, OptionalLong attendedAtChallengeNanos) {
    /** Registry bound; registering beyond it evicts the oldest entry instead of failing. */
    public static final int MAX_REGISTERED = 1024;

    /** What released the totem. */
    public enum Source {
        /** A human's qualifying attack ({@link TotemDrop#qualifies}): told without coordinates, the killer is there. */
        HUMAN,
        /** No qualifying attacker at all: an accident, a suicide, the environment; its coordinates are told to all. */
        UNCLAIMED
    }

    public LooseTotem {
        Objects.requireNonNull(victim); Objects.requireNonNull(source); Objects.requireNonNull(killer);
        Objects.requireNonNull(place); Objects.requireNonNull(attendedAtChallengeNanos);
        if (victimLife < 0 || droppedAtChallengeNanos < 0) throw new IllegalArgumentException("Invalid loose totem");
        if (killer.isPresent() != (source == Source.HUMAN)) throw new IllegalArgumentException("Only a human's drop has a killer");
        if (attendedAtChallengeNanos.isPresent() && attendedAtChallengeNanos.getAsLong() < droppedAtChallengeNanos) {
            throw new IllegalArgumentException("A loose totem is attended only after it was dropped");
        }
    }

    /** A freshly registered totem nobody has been reported near yet. */
    public LooseTotem(UUID victim, int victimLife, Source source, Optional<UUID> killer, long droppedAtChallengeNanos,
                      TotemPlace place) {
        this(victim, victimLife, source, killer, droppedAtChallengeNanos, place, OptionalLong.empty());
    }

    /** The same totem, with someone reported near it at {@code challengeNanos}. */
    public LooseTotem attendedAt(long challengeNanos) {
        return new LooseTotem(victim, victimLife, source, killer, droppedAtChallengeNanos, place, OptionalLong.of(challengeNanos));
    }

    /** The same totem, now lying at {@code place} ({@link RoundEngine#proposeLooseTotemMoved}). */
    public LooseTotem movedTo(TotemPlace place) {
        return new LooseTotem(victim, victimLife, source, killer, droppedAtChallengeNanos, place, attendedAtChallengeNanos);
    }

    /**
     * Whether a totem on the ground can still put a human back in a race whose last human is gone: one of {@code
     * registered} lies there, and an online monster of {@code players} is out on a sortie, the only ones who can walk to
     * it and take it ({@link RoundEngine#proposeLooseTotemPickup}). A monster in the camp does not count: it sets out
     * only onto a living human, and there is none. How far the totem lies is not judged; the rescue's deadline is.
     */
    public static boolean rescueInReach(Map<UUID, LooseTotem> registered, Collection<Participant> players) {
        Objects.requireNonNull(registered); Objects.requireNonNull(players);
        return !registered.isEmpty()
                && players.stream().anyMatch(p -> p.role() == ParticipantRole.MONSTER_DEPLOYED && p.online());
    }

    /**
     * Whether {@code taker} is the very human life that released this totem (design 1.4): that life may never take it
     * back. Once it ends (the human became a monster) or a revival started a new one, the same player may.
     */
    public boolean ownedBy(Participant taker) {
        return taker.id().equals(victim) && taker.role() == ParticipantRole.HUMAN_ACTIVE && taker.lifeSequence() == victimLife;
    }
}
