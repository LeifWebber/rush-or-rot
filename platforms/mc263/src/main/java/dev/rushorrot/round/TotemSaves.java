package dev.rushorrot.round;

import dev.rushorrot.core.combat.CombatOrigin;
import dev.rushorrot.core.round.Participant;
import dev.rushorrot.core.round.ParticipantRole;
import dev.rushorrot.core.round.RoundEngine;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundTransition;
import dev.rushorrot.core.round.TotemDropSpot;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * A {@link RoundSession}'s in-place revivals (docs/plan/复生图腾掉落.md 2.5): saves already performed in the world, per
 * (player, life), whose {@code TOTEM_SAVE} event has not committed; and the queued event of each with the revival totem
 * it dropped, if any, released on that event's commit callback whatever its outcome.
 *
 * <p>Threading follows the session's: all state here is read and written on the server main thread only.
 */
public final class TotemSaves {
    /** What the session lends the ledger; every method is called on the main thread. */
    interface Line {
        /**
         * Whether a save at {@code now} may be queued: the session takes events (as its event queue requires) within
         * budget and the competition is not locked.
         */
        boolean savesOpen(long now);
        /** The committed round, if any. */
        Optional<RoundSnapshot> committed();
        /** The transition being written, if any. */
        Optional<RoundTransition> pendingTransition();
        /** The session's event queue: queues {@code action} at {@code time}; false when the queue refused it. */
        boolean enqueueAt(long time, Function<RoundEngine, RoundTransition> action);
    }

    private record TotemSaveKey(UUID player, int life) {}
    private record TotemSaveEvent(TotemSaveKey key, Optional<UUID> drop) {}

    private final Line line;
    private final LongSupplier now;
    private final Map<TotemSaveKey, Integer> totemSaves = new LinkedHashMap<>();
    private final Map<UUID, TotemSaveEvent> totemSaveEvents = new LinkedHashMap<>();

    /** @param now the session's clock, read on each use */
    TotemSaves(Line line, LongSupplier now) {
        this.line = Objects.requireNonNull(line);
        this.now = Objects.requireNonNull(now);
    }

    /**
     * An active human's revival totem is about to save it in place from a lethal hit (docs/plan/复生图腾掉落.md 2.5). The
     * world acts at once and the ledger follows, as for deaths: this decides synchronously whether the pop may happen
     * and, when it may, queues {@code TOTEM_SAVE} on the critical event queue. A death of the same body captured
     * afterwards (even in the same tick) closes into a batch that is queued behind it, so the charge is spent first.
     *
     * <p>True only when the save was queued: the session takes events within budget, the competition is not locked,
     * the player is the committed active human of {@code lifeSequence} and still has a committed charge beyond the saves
     * already in flight. The save then counts as in flight ({@link #pendingTotemSaves}) until its event's commit
     * callback, whether it commits, voids or fails. {@code drop} names the revival totem the adapter prepared at the
     * save, and where, registered unless the commit pays it to a monster ({@code RoundEngine.proposeTotemSave}); it is
     * {@linkplain #totemSaveDropInFlight in flight} for as long.
     */
    public boolean captureTotemSave(UUID roundId, UUID playerId, int lifeSequence, Optional<CombatOrigin> killCredit,
            Optional<TotemDropSpot> drop) {
        Objects.requireNonNull(roundId); Objects.requireNonNull(playerId); Objects.requireNonNull(killCredit);
        Objects.requireNonNull(drop);
        long time = now.getAsLong();
        if (!line.savesOpen(time)) return false;
        var committed = line.committed().orElseThrow();
        var player = committed.participants().get(playerId);
        if (!committed.roundId().equals(roundId) || player == null || player.role() != ParticipantRole.HUMAN_ACTIVE
                || player.lifeSequence() != lifeSequence) return false;
        var key = new TotemSaveKey(playerId, lifeSequence);
        if (boundCharges(playerId, player) - totemSaves.getOrDefault(key, 0) < 1) return false;
        UUID eventId = UUID.randomUUID();
        // Counted before queueing: the event may apply and even commit inside enqueueAt.
        totemSaves.merge(key, 1, Integer::sum);
        totemSaveEvents.put(eventId, new TotemSaveEvent(key, drop.map(TotemDropSpot::token)));
        boolean queued = line.enqueueAt(time, e -> {
            try { return e.proposeTotemSave(eventId, roundId, playerId, lifeSequence, killCredit, drop); }
            catch (RuntimeException error) { release(eventId); throw error; }
        });
        if (!queued) release(eventId);
        return queued;
    }

    /** In-place revivals of the player's committed life already performed in the world but not yet committed. */
    public int pendingTotemSaves(UUID playerId) {
        var committed = line.committed();
        if (committed.isEmpty() || totemSaves.isEmpty()) return 0;
        var player = committed.get().participants().get(playerId);
        return player == null ? 0 : totemSaves.getOrDefault(new TotemSaveKey(playerId, player.lifeSequence()), 0);
    }

    /** The player's committed revival charges not already spent by a save in flight: what the held stack shows. */
    public int totemChargesLeft(UUID playerId) {
        var player = line.committed().map(committed -> committed.participants().get(playerId)).orElse(null);
        return player == null ? 0 : Math.max(0, boundCharges(playerId, player) - pendingTotemSaves(playerId));
    }

    /**
     * The committed balance, lowered by a write still in flight that lowers it: an administrator's take that has not
     * committed yet already binds, so a save cannot spend a totem whose removal is being written and then void for free.
     * A save's own write is left out: {@link #totemSaves} already counts it.
     */
    private int boundCharges(UUID playerId, Participant committed) {
        var pending = line.pendingTransition().orElse(null);
        var after = pending == null || totemSaveEvents.containsKey(pending.eventId()) ? null
                : pending.after().participants().get(playerId);
        return after == null ? committed.revivalCharges() : Math.min(committed.revivalCharges(), after.revivalCharges());
    }

    /**
     * Whether {@code token} is the drop of a save whose event has not reached its commit callback: until then the engine
     * may still register it. Released before the committed listener runs, so a listener sees either the registration
     * or a drop that will never be registered.
     */
    public boolean totemSaveDropInFlight(UUID token) {
        Objects.requireNonNull(token);
        return totemSaveEvents.values().stream().anyMatch(event -> event.drop().filter(token::equals).isPresent());
    }

    /** Called on {@code eventId}'s commit callback, whatever its outcome; a no-op for any other event. */
    void release(UUID eventId) {
        var event = totemSaveEvents.remove(eventId);
        if (event != null) totemSaves.computeIfPresent(event.key(), (ignored, count) -> count > 1 ? count - 1 : null);
    }

    void clear() { totemSaves.clear(); totemSaveEvents.clear(); }
}
