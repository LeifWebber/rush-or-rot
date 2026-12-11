package dev.rushorrot.core.round;

import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatOrigin;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One native, irreversible player death collected before its outer damage batch closes.
 *
 * <p>{@code cause} is the actual lethal hit; {@code killCredit} is whom the kill is credited to, which
 * the adapter resolves like vanilla's {@code getKillCredit}: the lethal hit's own source, otherwise the
 * last attributed hit within {@link dev.rushorrot.core.combat.KillCreditMemory#WINDOW_TICKS}. A fall or
 * burn after a player's hit is therefore still that player's kill.
 *
 * <p>{@code drop} names the revival totem the adapter prepared at this death, and where, for every death that releases
 * one, whoever {@link TotemDrop#release} gave it to when it died: the engine registers it whenever its own judgement on
 * commit drops it, and the adapter then makes sure it lies there.
 *
 * <p>{@code trophy} is this human's head, prepared by the adapter in case a monster earned the kill; whether one did is
 * decided by {@link TotemDrop#release} on commit alone.
 *
 * <p>{@code assailants} is everyone who hurt this player within the same window as the kill credit, each by its latest
 * hit ({@link dev.rushorrot.core.combat.KillCreditMemory#assailants}); a human who lit a creeper player's fuse is among
 * them. A deployed monster's fall is as short-lived as the starriest human among them and its quarry say.
 */
public record RoundDeath(UUID playerId, int lifeSequence, int deploymentSequence,
                         Optional<CombatEvent> cause, Optional<CombatOrigin> killCredit,
                         boolean recentlyHurtByPlayer, Optional<TotemDropSpot> drop,
                         Optional<Trophy> trophy, List<CombatOrigin> assailants) {
    /** A death nobody else is remembered to have hurt. */
    public RoundDeath(UUID playerId, int lifeSequence, int deploymentSequence,
                      Optional<CombatEvent> cause, Optional<CombatOrigin> killCredit,
                      boolean recentlyHurtByPlayer, Optional<TotemDropSpot> drop, Optional<Trophy> trophy) {
        this(playerId, lifeSequence, deploymentSequence, cause, killCredit, recentlyHurtByPlayer, drop, trophy, List.of());
    }

    /** A death no head was prepared for. */
    public RoundDeath(UUID playerId, int lifeSequence, int deploymentSequence,
                      Optional<CombatEvent> cause, Optional<CombatOrigin> killCredit,
                      boolean recentlyHurtByPlayer, Optional<TotemDropSpot> drop) {
        this(playerId, lifeSequence, deploymentSequence, cause, killCredit, recentlyHurtByPlayer, drop, Optional.empty());
    }

    /** A death with no revival totem drop prepared. */
    public RoundDeath(UUID playerId, int lifeSequence, int deploymentSequence,
                      Optional<CombatEvent> cause, Optional<CombatOrigin> killCredit, boolean recentlyHurtByPlayer) {
        this(playerId, lifeSequence, deploymentSequence, cause, killCredit, recentlyHurtByPlayer, Optional.empty());
    }

    /** The lethal hit's own source is the credit; no native player-damage memory for the monster death reward. */
    public RoundDeath(UUID playerId, int lifeSequence, int deploymentSequence, Optional<CombatEvent> cause) {
        this(playerId, lifeSequence, deploymentSequence, cause, false);
    }

    /** The lethal hit's own source is the credit. */
    public RoundDeath(UUID playerId, int lifeSequence, int deploymentSequence, Optional<CombatEvent> cause,
                      boolean recentlyHurtByPlayer) {
        this(playerId, lifeSequence, deploymentSequence, cause,
                Objects.requireNonNull(cause).flatMap(CombatEvent::origin), recentlyHurtByPlayer);
    }

    public RoundDeath {
        Objects.requireNonNull(playerId); Objects.requireNonNull(cause); Objects.requireNonNull(killCredit);
        Objects.requireNonNull(drop);
        Objects.requireNonNull(trophy);
        assailants = List.copyOf(assailants);
        if (lifeSequence < 1 || deploymentSequence < 0) throw new IllegalArgumentException("Invalid death identity");
        cause.ifPresent(event -> {
            if (!event.lethal() || !event.victimId().equals(playerId)) {
                throw new IllegalArgumentException("Death cause must be this player's actual lethal event");
            }
        });
        trophy.ifPresent(head -> {
            if (!head.victim().equals(playerId)) throw new IllegalArgumentException("A death's trophy must be this player's head");
        });
    }

    public RoundDeath withDrop(TotemDropSpot spot) {
        return new RoundDeath(playerId, lifeSequence, deploymentSequence, cause, killCredit, recentlyHurtByPlayer,
                Optional.of(spot), trophy, assailants);
    }

    public RoundDeath withCause(CombatEvent event) {
        return new RoundDeath(playerId, lifeSequence, deploymentSequence, Optional.of(event), killCredit, recentlyHurtByPlayer,
                drop, trophy, assailants);
    }

    public RoundDeath withTrophy(Trophy head) {
        return new RoundDeath(playerId, lifeSequence, deploymentSequence, cause, killCredit, recentlyHurtByPlayer,
                drop, Optional.of(head), assailants);
    }
}
