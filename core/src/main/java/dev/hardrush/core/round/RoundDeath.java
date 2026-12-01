package dev.hardrush.core.round;

import dev.hardrush.core.combat.CombatEvent;
import dev.hardrush.core.combat.CombatOrigin;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One native, irreversible player death collected before its outer damage batch closes.
 *
 * <p>{@code cause} is the actual lethal hit; {@code killCredit} is whom the kill is credited to, which
 * the adapter resolves like vanilla's {@code getKillCredit}: the lethal hit's own source, otherwise the
 * last attributed hit within {@link dev.hardrush.core.combat.KillCreditMemory#WINDOW_TICKS}. A fall or
 * burn after a player's hit is therefore still that player's kill.
 *
 * <p>{@code drop} names the revival totem the adapter prepared at this death, and where, for every death that releases
 * one, whoever {@link TotemDrop#release} gave it to when it died: the engine registers it whenever its own judgement on
 * commit drops it, and the adapter then makes sure it lies there.
 *
 * <p>{@code detonation} is present when a deployed creeper's body was spent in its own blast; it decides whom the
 * defeat locks instead of the kill credit alone (docs/plan/击败锁定与怪物平衡.md §1).
 *
 * <p>{@code trophy} is this human's head, prepared by the adapter in case a monster earned the kill; whether one did is
 * decided by {@link TotemDrop#release} on commit alone.
 */
public record RoundDeath(UUID playerId, int lifeSequence, int deploymentSequence,
                         Optional<CombatEvent> cause, Optional<CombatOrigin> killCredit,
                         boolean recentlyHurtByPlayer, Optional<TotemDropSpot> drop, Optional<Detonation> detonation,
                         Optional<Trophy> trophy) {
    /**
     * A creeper player's blast that killed its own body.
     *
     * @param quarry  the human this sortie was deployed onto, when the adapter still knew it
     * @param igniter the human who lit the fuse with a native igniter, when one did; locked whoever the kill credit names
     */
    public record Detonation(Optional<UUID> quarry, Optional<UUID> igniter) {
        public Detonation { Objects.requireNonNull(quarry); Objects.requireNonNull(igniter); }
    }

    /** A death no head was prepared for. */
    public RoundDeath(UUID playerId, int lifeSequence, int deploymentSequence,
                      Optional<CombatEvent> cause, Optional<CombatOrigin> killCredit,
                      boolean recentlyHurtByPlayer, Optional<TotemDropSpot> drop, Optional<Detonation> detonation) {
        this(playerId, lifeSequence, deploymentSequence, cause, killCredit, recentlyHurtByPlayer, drop, detonation, Optional.empty());
    }

    /** A death that was not a creeper's own blast. */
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
        Objects.requireNonNull(drop); Objects.requireNonNull(detonation);
        Objects.requireNonNull(trophy);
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
                Optional.of(spot), detonation, trophy);
    }

    public RoundDeath withCause(CombatEvent event) {
        return new RoundDeath(playerId, lifeSequence, deploymentSequence, Optional.of(event), killCredit, recentlyHurtByPlayer,
                drop, detonation, trophy);
    }

    public RoundDeath withTrophy(Trophy head) {
        return new RoundDeath(playerId, lifeSequence, deploymentSequence, cause, killCredit, recentlyHurtByPlayer,
                drop, detonation, Optional.of(head));
    }
}
