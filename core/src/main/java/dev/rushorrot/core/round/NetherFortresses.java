package dev.rushorrot.core.round;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * The round's nether fortresses as 下界要塞的发现与公布 (docs/plan/命运图腾与下界要塞.md §3, §5) knows them; {@link FortressReveal}
 * holds the rules that change it. A fortress absent from {@link #fortresses} is undiscovered; a present one was first
 * walked into by {@link Fortress#discoverer} and is counting down or revealed. All times are challenge time
 * ({@link RoundSnapshot#challengeNanos}).
 *
 * @param fortresses     the discovered fortresses by structure start, in the order they were discovered; at most
 *                       {@link #MAX_FORTRESSES}. Once full, a further fortress stays undiscovered
 *                       ({@link FortressReveal#discover}); a discovered one is never forgotten within the round
 * @param brokenSpawners the blocks of the round's nether where a spawner was removed this round, whatever structure (if
 *                       any) it stood in, as block positions; at most {@link #MAX_BROKEN_SPAWNERS}. Once full, a further
 *                       one is not recorded ({@link FortressReveal#recordBrokenSpawner})
 */
public record NetherFortresses(Map<Start, Fortress> fortresses, Set<StructurePlace> brokenSpawners) {
    /**
     * Far more fortresses than a round's humans can walk into: vanilla 26.3's {@code nether_complexes} structure set
     * spaces one fortress or bastion per 27×27 chunk region (432 blocks), so this covers a nether square close to 10 000 blocks
     * (80 000 overworld blocks) wide even if every region held a fortress.
     */
    public static final int MAX_FORTRESSES = 512;

    /**
     * Far more spawners than a round's nether loses: a fortress has at most two blaze spawners, a bastion's treasure room
     * one magma cube spawner, and survival players cannot place one.
     */
    public static final int MAX_BROKEN_SPAWNERS = 2048;

    /** By x, then y, then z: the order snapshots write broken spawners in. */
    static final Comparator<StructurePlace> BLOCK_ORDER = Comparator.comparingInt(StructurePlace::x)
            .thenComparingInt(StructurePlace::y).thenComparingInt(StructurePlace::z);

    /** No fortress discovered and no spawner broken. */
    public static final NetherFortresses EMPTY = new NetherFortresses(Map.of(), Set.of());

    public NetherFortresses {
        Objects.requireNonNull(fortresses); Objects.requireNonNull(brokenSpawners);
        if (fortresses.size() > MAX_FORTRESSES) throw new IllegalArgumentException("Too many nether fortresses");
        if (brokenSpawners.size() > MAX_BROKEN_SPAWNERS) throw new IllegalArgumentException("Too many broken spawners");
        fortresses.forEach((start, fortress) -> { Objects.requireNonNull(start); Objects.requireNonNull(fortress); });
        brokenSpawners.forEach(Objects::requireNonNull);
        fortresses = Collections.unmodifiableMap(new LinkedHashMap<>(fortresses));
        var sorted = new TreeSet<>(BLOCK_ORDER);
        sorted.addAll(brokenSpawners);
        brokenSpawners = Collections.unmodifiableSet(sorted);
    }

    /**
     * A nether fortress's identity: the chunk its structure start lies in, the same for every piece of it and stable
     * across restarts and reloads.
     */
    public record Start(int chunkX, int chunkZ) {}

    /**
     * One discovered fortress.
     *
     * @param anchor          the fixed point markers aim at (the start bridge crossing's centre, docs §5 取点)
     * @param discoverer      the participant who first walked into it as an active human this round
     * @param discoveredNanos the challenge time of that discovery, from which its reveal counts
     * @param revealed        whether its countdown ran out; once revealed it stays so for the round
     */
    public record Fortress(StructurePlace anchor, UUID discoverer, long discoveredNanos, boolean revealed) {
        public Fortress {
            Objects.requireNonNull(anchor); Objects.requireNonNull(discoverer);
            if (discoveredNanos < 0) throw new IllegalArgumentException("Invalid fortress discovery time");
        }

        Fortress reveal() { return new Fortress(anchor, discoverer, discoveredNanos, true); }
    }

    /** These fortresses with {@code start} discovered as {@code fortress}, or replaced by it. */
    public NetherFortresses withFortress(Start start, Fortress fortress) {
        var next = new LinkedHashMap<>(fortresses);
        next.put(start, fortress);
        return new NetherFortresses(next, brokenSpawners);
    }

    /** These fortresses with a spawner removed at {@code place}; the very same state when it is recorded already. */
    public NetherFortresses withBrokenSpawner(StructurePlace place) {
        Objects.requireNonNull(place);
        if (brokenSpawners.contains(place)) return this;
        var next = new TreeSet<>(BLOCK_ORDER);
        next.addAll(brokenSpawners);
        next.add(place);
        return new NetherFortresses(fortresses, next);
    }

    /** Whether a spawner was removed at {@code place} this round. */
    public boolean spawnerBroken(StructurePlace place) { return brokenSpawners.contains(place); }
}
