package dev.rushorrot.round;

import dev.rushorrot.core.round.Bounty;
import dev.rushorrot.core.round.RoundEngine;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.RoundTransition;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * A {@link RoundSession}'s monster damage crediting (§6.1): per-hit damage is summed here and committed about once per
 * second, never per hit, through the session's event queue.
 *
 * <p>The bounty weight is fixed when the hit lands, so a killing blow keeps the stars its victim died with. Hits are
 * kept in order: the per-human cap counts the earliest damage first, so only consecutive hits on the same victim at the
 * same weight are summed; a hit at another weight opens a new run.
 *
 * <p>Threading follows the session's: all state here is read and written on the server main thread only.
 */
public final class DamageCredit {
    /** The session's gate for a hit: the live view when {@code roundId}'s damage may be credited now, else empty. */
    @FunctionalInterface
    interface Admission { Optional<RoundSnapshot> creditableView(UUID roundId); }

    /** The session's event queue: queues {@code action} at {@code time}; false when the queue refused it. */
    @FunctionalInterface
    interface Events { boolean enqueueAt(long time, Function<RoundEngine, RoundTransition> action); }

    private static final long FLUSH_NANOS = 1_000_000_000L;

    private record DamageKey(UUID round, UUID owner, int life, int sortie, UUID victim, int bountyPermille, long run) {
        RoundEngine.DamageCoins coins(DamageTally tally) {
            return new RoundEngine.DamageCoins(owner, life, sortie, victim, bountyPermille, tally.milli(), tally.gatherHits());
        }
    }
    private record DamageRun(UUID round, UUID owner, int life, int sortie, UUID victim) {}
    /** A run's summed milli-health and the hits among them the skeleton's gathering may count. */
    private record DamageTally(long milli, int gatherHits) {
        DamageTally plus(DamageTally other) {
            return new DamageTally(Math.addExact(milli, other.milli), Math.addExact(gatherHits, other.gatherHits));
        }
    }

    private final Admission admission;
    private final LongSupplier now;
    private final Events events;
    private final Map<DamageKey, DamageTally> damageCoins = new LinkedHashMap<>();
    private final Map<DamageRun, DamageKey> openRuns = new HashMap<>();
    private long nextRun;
    // Flushed credit still waiting in the event queue; applying its event moves it into the pending transition.
    private final List<RoundEngine.QueuedDamageCoins> queuedDamage = new ArrayList<>();
    private long lastFlushNanos;

    /** @param now the session's clock, read on each use */
    DamageCredit(Admission admission, LongSupplier now, Events events) {
        this.admission = Objects.requireNonNull(admission);
        this.now = Objects.requireNonNull(now);
        this.events = Objects.requireNonNull(events);
    }

    /** Milli-health a deployed monster's attack brought on a human of this round, before armour (§6.1). */
    public void recordMonsterDamage(UUID roundId, UUID owner, int life, int sortie, UUID victim, long damageMilli) {
        recordMonsterDamage(roundId, owner, life, sortie, victim, damageMilli, false);
    }

    /**
     * As {@link #recordMonsterDamage(UUID, UUID, int, int, UUID, long)}; {@code gatherHit} when the hit was an arrow
     * from the monster's own bow, one hit the skeleton's gathering may count (docs/plan/骷髅专武.md §5.2). Whether the
     * monster has gathering is the wallet's to decide.
     */
    public void recordMonsterDamage(UUID roundId, UUID owner, int life, int sortie, UUID victim, long damageMilli, boolean gatherHit) {
        if (damageMilli <= 0) return;
        var admitted = admission.creditableView(roundId);
        if (admitted.isEmpty()) return;
        var view = admitted.get();
        int weight = Bounty.permille(view.rules(),
                Bounty.standing(view.rules(), view.participants(), victim).stars());
        var run = new DamageRun(roundId, owner, life, sortie, victim);
        var open = openRuns.get(run);
        var key = open != null && open.bountyPermille() == weight ? open
                : new DamageKey(roundId, owner, life, sortie, victim, weight, nextRun++);
        openRuns.put(run, key);
        damageCoins.merge(key, new DamageTally(damageMilli, gatherHit ? 1 : 0), DamageTally::plus);
    }

    /** Monster damage credit is buffered or queued and has not reached the committed round yet. */
    public boolean pending() { return !damageCoins.isEmpty() || !queuedDamage.isEmpty(); }

    /** Flushes the buffer on the current clock once a second has passed since the last flush. */
    void flushIfDue() {
        long time = now.getAsLong();
        if (damageCoins.isEmpty() || time - lastFlushNanos < FLUSH_NANOS) return;
        flushAt(time);
    }

    /**
     * Queued events run on their own timestamp, and the engine's projection is monotonic. A flush
     * that precedes another event must therefore use that event's time, never a later one.
     */
    void flushAt(long time) {
        if (damageCoins.isEmpty()) return;
        lastFlushNanos = Math.max(lastFlushNanos, time);
        var byRound = new LinkedHashMap<UUID, List<RoundEngine.DamageCoins>>();
        damageCoins.forEach((key, tally) -> byRound.computeIfAbsent(key.round(), ignored -> new ArrayList<>())
                .add(key.coins(tally)));
        damageCoins.clear(); openRuns.clear();
        byRound.forEach((round, entries) -> {
            var queued = new RoundEngine.QueuedDamageCoins(time, round, entries);
            queuedDamage.add(queued);
            if (!events.enqueueAt(time, e -> {
                queuedDamage.remove(queued);
                return e.proposeMonsterDamageCoins(UUID.randomUUID(), round, entries);
            })) queuedDamage.remove(queued);
        });
    }

    /** Drops every buffered and queued credit, for a session whose event queue was cleared with it. */
    void clear() { queuedDamage.clear(); damageCoins.clear(); openRuns.clear(); }

    /** {@code owner}'s share of each flushed credit still in the event queue, at its own event time. */
    List<RoundEngine.QueuedDamageCoins> queuedFor(UUID owner) {
        var queued = new ArrayList<RoundEngine.QueuedDamageCoins>();
        for (var batch : queuedDamage) {
            var own = batch.entries().stream().filter(entry -> entry.owner().equals(owner)).toList();
            if (!own.isEmpty()) queued.add(new RoundEngine.QueuedDamageCoins(batch.time(), batch.roundId(), own));
        }
        return queued;
    }

    /** {@code owner}'s buffered, not yet flushed credit in {@code roundId}. */
    List<RoundEngine.DamageCoins> bufferedFor(UUID roundId, UUID owner) {
        var buffered = new ArrayList<RoundEngine.DamageCoins>();
        damageCoins.forEach((key, tally) -> {
            if (key.round().equals(roundId) && key.owner().equals(owner)) buffered.add(key.coins(tally));
        });
        return buffered;
    }
}
