package dev.rushorrot.round;

import dev.rushorrot.core.combat.CombatEvent;
import dev.rushorrot.core.combat.CombatEventCodec;
import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.record.FinisherLook;
import dev.rushorrot.core.round.DragonDeathArbiter;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundDeath;
import dev.rushorrot.core.round.RoundEngine;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundTransition;
import dev.rushorrot.core.round.TotemDropSpot;
import dev.rushorrot.core.round.Trophy;
import dev.rushorrot.persistence.EvidenceWrite;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * A {@link RoundSession}'s round end and death evidence: the deaths captured in the world, gathered into damage batches
 * until each batch closes and queues as one death batch, and the terminal candidate, the verified first dragon's death,
 * whose batch closes the round.
 *
 * <p>The candidate is the session's freeze: from its capture ({@link #frozen()}) new competitive actions, admin
 * transitions and further dragon deaths are refused; while its batch is not yet queued ({@link #awaitingQueue()}) the
 * tick and connection changes stand still, and a stop closes that batch ({@link #finishTerminalBatch()}) in place of
 * the ordinary damage flush. Once queued, no further death is taken. The terminal write carries the candidate's
 * evidence ({@link #terminalWrite}); a new round or a recovery {@linkplain #reset() resets} it all.
 *
 * <p>Threading follows the session's: all state here is read and written on the server main thread, with one
 * inherited exception: {@link #terminalWrite} is read on the IO thread by the session's commit, after the main thread
 * handed it the write, as the session always did.
 */
public final class RoundTerminal {
    /** What the session lends the terminal; every method is called on the main thread. */
    interface Line {
        /** The committed round, if any. */
        Optional<RoundSnapshot> committed();
        /** The session's guard for {@code event}'s dragon death, asking {@link #frozen()} in its place: true refuses. */
        boolean dragonDeathRefused(CombatEvent event);
        /** The session's guard for a death in {@code roundId}, before the terminal's own: true refuses. */
        boolean deathRefused(UUID roundId);
        /** Credits buffered monster damage at {@code time}, ahead of a batch queued at it. */
        void flushDamageAt(long time);
        /** The session's event queue: queues {@code action} at {@code time}; false when the queue refused it. */
        boolean enqueueAt(long time, Function<RoundEngine, RoundTransition> action);
    }

    /** What the round's terminal write records besides the snapshot. */
    record TerminalWrite(EvidenceWrite evidence, UUID firstDragonId, FinisherLook finisher) {}

    private record DeathIdentity(int life, int deployment) {}

    private final Line line;
    private final LongSupplier now;
    private CombatEvent terminalCandidate;
    private UUID firstDragonId;
    private FinisherLook terminalFinisher;
    private boolean terminalQueued;
    private final Map<UUID, Map<UUID, RoundDeath>> deathBatches = new LinkedHashMap<>();
    private final Map<UUID, DeathIdentity> capturedDeaths = new LinkedHashMap<>();

    /** @param now the session's clock, read on each use */
    RoundTerminal(Line line, LongSupplier now) {
        this.line = Objects.requireNonNull(line);
        this.now = Objects.requireNonNull(now);
    }

    /** A first dragon's death is captured: the round is frozen for its end. */
    boolean frozen() { return terminalCandidate != null; }

    /** The captured dragon death's batch has not been queued yet. */
    boolean awaitingQueue() { return terminalCandidate != null && !terminalQueued; }

    /** Deaths are captured whose batch has not closed. */
    boolean deathsPending() { return !deathBatches.isEmpty(); }

    /** Closes the captured dragon death's batch now; the caller has asked {@link #awaitingQueue()}. */
    void finishTerminalBatch() { finishDamageBatch(terminalCandidate.roundId(), terminalCandidate.batchId()); }

    /**
     * The terminal evidence for a write deciding {@code after}'s result, empty with no candidate. Only the winner's look
     * is kept: a kill the arbiter credited to nobody has no finisher to show.
     */
    Optional<TerminalWrite> terminalWrite(RoundSnapshot after) {
        if (terminalCandidate == null) return Optional.empty();
        return Optional.of(new TerminalWrite(new EvidenceWrite(terminalCandidate.roundId(), terminalCandidate.eventId(),
                "COMBAT", CombatEventCodec.encode(terminalCandidate)), firstDragonId,
                terminalFinisher != null && terminalFinisher.playerId().equals(after.result().winner()) ? terminalFinisher : null));
    }

    /** Forgets the candidate and every captured death, for a new round or a recovered one. */
    void reset() {
        terminalCandidate = null;
        firstDragonId = null;
        terminalFinisher = null;
        terminalQueued = false;
        deathBatches.clear();
        capturedDeaths.clear();
    }

    public Optional<UUID> terminalBatchId() {
        return terminalCandidate == null ? Optional.empty() : Optional.of(terminalCandidate.batchId());
    }

    /**
     * Called only after the platform verifies the native first dragon and its irreversible death. {@code finisher} is the
     * killer's look at the blow, recorded with the terminal; {@code null} when not captured.
     */
    public void captureDragonDeath(CombatEvent event, UUID dragonId, FinisherLook finisher) {
        Objects.requireNonNull(event); Objects.requireNonNull(dragonId);
        if (line.dragonDeathRefused(event)) return;
        // Validate before locking; source identity is frozen at attack creation, not checked against today's role.
        DragonDeathArbiter.adjudicate(line.committed().orElseThrow(), event, dragonId);
        terminalCandidate = event;
        firstDragonId = dragonId;
        terminalFinisher = finisher;
    }

    /**
     * Native AFTER_DEATH runs before hurtServer returns its immutable lethal evidence. killCredit is the
     * vanilla-style kill credit resolved at death; recentlyHurtByPlayer is the native getLastHurtByPlayer()
     * memory at death, naming someone other than the victim.
     */
    public void captureDeath(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, UUID batchId,
            Optional<CombatOrigin> killCredit, boolean recentlyHurtByPlayer) {
        captureDeath(roundId, playerId, lifeSequence, deploymentSequence, batchId, killCredit, recentlyHurtByPlayer, Optional.empty());
    }

    /**
     * As above; {@code drop} names the revival totem the adapter prepared at this death, and where
     * ({@link RoundDeath#drop}). Returns whether the death was taken into a batch: a refused death drops nothing.
     * The batch may commit before this returns when it closes at once and the write completes on this thread.
     */
    public boolean captureDeath(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, UUID batchId,
            Optional<CombatOrigin> killCredit, boolean recentlyHurtByPlayer, Optional<TotemDropSpot> drop) {
        return captureDeath(roundId, playerId, lifeSequence, deploymentSequence, batchId, killCredit, recentlyHurtByPlayer,
                drop, Optional.empty());
    }

    /** As above; {@code trophy} is the dying human's head, given only if the engine credits a monster ({@link RoundDeath#trophy}). */
    public boolean captureDeath(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, UUID batchId,
            Optional<CombatOrigin> killCredit, boolean recentlyHurtByPlayer, Optional<TotemDropSpot> drop,
            Optional<Trophy> trophy) {
        return captureDeath(roundId, playerId, lifeSequence, deploymentSequence, batchId, killCredit, recentlyHurtByPlayer,
                drop, trophy, List.of());
    }

    /** As above; {@code assailants} is everyone recently remembered to have hurt the player ({@link RoundDeath#assailants}). */
    public boolean captureDeath(UUID roundId, UUID playerId, int lifeSequence, int deploymentSequence, UUID batchId,
            Optional<CombatOrigin> killCredit, boolean recentlyHurtByPlayer, Optional<TotemDropSpot> drop,
            Optional<Trophy> trophy, List<CombatOrigin> assailants) {
        Objects.requireNonNull(killCredit); Objects.requireNonNull(drop);
        Objects.requireNonNull(trophy); Objects.requireNonNull(assailants);
        if (line.deathRefused(roundId) || terminalQueued) return false;
        var participant = line.committed().orElseThrow().participants().get(playerId);
        var identity = new DeathIdentity(lifeSequence, deploymentSequence);
        if (participant == null || participant.lifeSequence() != lifeSequence
                || participant.monsterDeploymentSequence() != deploymentSequence
                || participant.role() != ParticipantRole.HUMAN_ACTIVE && participant.role() != ParticipantRole.MONSTER_DEPLOYED
                || identity.equals(capturedDeaths.get(playerId))) return false;
        capturedDeaths.put(playerId, identity);
        UUID batch = batchId == null ? UUID.randomUUID() : batchId;
        var death = new RoundDeath(playerId, lifeSequence, deploymentSequence, Optional.empty(), killCredit, recentlyHurtByPlayer,
                drop, trophy, assailants);
        boolean taken = deathBatches.computeIfAbsent(batch, ignored -> new LinkedHashMap<>()).putIfAbsent(playerId, death) == null;
        if (batchId == null) finishDamageBatch(roundId, batch);
        return taken;
    }

    public void captureLethalEvidence(CombatEvent event) {
        if (!event.lethal()) return;
        var deaths = deathBatches.get(event.batchId());
        var death = deaths == null ? null : deaths.get(event.victimId());
        if (death != null) deaths.put(event.victimId(), death.withCause(event));
    }

    /** All victims, rewards and self-death commit once, before rescue or completion is published. */
    public void finishDamageBatch(UUID roundId, UUID batchId) {
        var committed = line.committed();
        if (committed.isEmpty() || !committed.get().roundId().equals(roundId)) return;
        boolean completes = terminalCandidate != null && !terminalQueued
                && terminalCandidate.roundId().equals(roundId) && terminalCandidate.batchId().equals(batchId);
        var deaths = deathBatches.remove(batchId);
        if (!completes && (deaths == null || deaths.isEmpty())) return;
        if (completes) terminalQueued = true;
        var terminal = completes ? terminalCandidate : null;
        var dragon = firstDragonId;
        var victims = deaths == null ? List.<RoundDeath>of() : List.copyOf(deaths.values());
        long time = completes ? terminal.observedNanoTime() : now.getAsLong();
        // Damage dealt before these deaths is credited first, on the batch's own timestamp: the
        // first dragon's batch replays the earlier observed time and must not follow a later event.
        line.flushDamageAt(time);
        line.enqueueAt(time, e -> e.proposeDeathBatch(UUID.randomUUID(), roundId, victims,
                terminal == null ? null : DragonDeathArbiter.adjudicate(e.committed(), terminal, dragon)));
    }
}
