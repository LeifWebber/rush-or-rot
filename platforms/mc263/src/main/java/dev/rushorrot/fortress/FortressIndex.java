package dev.rushorrot.fortress;

import dev.rushorrot.core.round.NetherFortresses;
import dev.rushorrot.core.round.StructurePlace;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * One round nether's fortresses as 命运图腾 searches them (docs/plan/命运图腾与下界要塞.md §3 定位栏与动作栏, §5 搜索、有笼判定):
 * which candidate start chunks hold a fortress, where each fortress's blaze spawners were planned, and, for a searcher,
 * the nearest one in range that still has one. The world is read through {@link World}, the round's broken spawners
 * through {@link Ledger}, so the rules here run in unit tests without a server. Server thread only.
 *
 * <p><b>Candidates.</b> The round nether's fortresses come from one {@code random_spread} structure set (vanilla 26.3's
 * {@code nether_complexes}): at most one start per region of {@link World#spacing} × spacing chunks, in the chunk
 * {@link World#candidate} names. A searcher's range is its own region and {@link #RINGS} rings around it, 7 × 7
 * candidates. Each candidate is read once per index ({@link World#read}), at most {@link #MAX_IN_FLIGHT} at a time and
 * nearest the asking searcher first; whether it is a fortress, and its planned spawners, never change.
 *
 * <p><b>A fortress with a spawner</b> ({@link #caged}) has a planned spawner place the ledger does not hold broken and,
 * where the place's chunk is loaded, the world shows a blaze spawner on; a loaded place showing anything else is
 * reported to the ledger ({@link Ledger#disproved}) and counts as gone. An unloaded or ungenerated place, or one whose
 * spawner is not yet readable, counts as still there.
 *
 * <p><b>Searching.</b> {@link #search} is asked every tick for every searcher, so the survey of a region (its
 * candidates' states and which fortresses still have a spawner) is kept per region and made again only when a read
 * lands, the ledger changes, or {@link #RECHECK_TICKS} have passed (loaded chunks come and go); each search then only
 * measures distances. A fortress found is given as soon as no candidate still being read could be nearer: a
 * fortress's anchor lies within {@link #ANCHOR_REACH} blocks of its start chunk's north-west corner, horizontally.
 */
public final class FortressIndex {
    /** Rings of regions around the searcher's own: 3 makes the 7 × 7 candidates of the search range. */
    public static final int RINGS = 3;
    /** Candidate reads in flight at once. */
    public static final int MAX_IN_FLIGHT = 4;
    /** How long a survey stands before loaded spawners are looked at again. */
    static final int RECHECK_TICKS = 20;
    /** A read still pending this long is given up and asked again. */
    static final int READ_TIMEOUT_TICKS = 20 * 60;
    /** A read that failed is asked again no sooner than this. */
    static final int RETRY_TICKS = 100;
    /** Surveys kept, one per region searched from; the least recently used goes first. */
    static final int MEMOS = 16;
    /**
     * How far east and south of its start chunk's north-west corner a fortress's anchor can lie: vanilla 26.3 starts
     * the fortress's bridge crossing (19 wide) two blocks into the chunk ({@code NetherFortressStructure.generatePieces})
     * and only moves the fortress vertically after ({@code moveInsideHeights}), so its centre is 11.5 blocks in; this
     * bound leaves room to spare.
     */
    static final int ANCHOR_REACH = 32;

    /** Where the index reads the world: the round's nether, or a unit test's script. */
    public interface World {
        /** The structure set's region size in chunks; 0 or less when the level places no fortress at all. */
        int spacing();

        /** The chunk region ({@code regionX}, {@code regionZ}) would start its structure in, as a start. */
        NetherFortresses.Start candidate(int regionX, int regionZ);

        /** Begins reading the structure start of {@code candidate}'s chunk; the read is polled every tick. */
        Read read(NetherFortresses.Start candidate);

        /** What stands at a planned spawner place now, without loading anything. */
        Spawner spawner(StructurePlace place);
    }

    /** A candidate's read under way. */
    public interface Read {
        /** What the read found, or null while it is still reading. */
        Outcome poll();

        /** Gives the read up and releases whatever it holds; never after {@link #poll} gave an outcome. */
        void cancel();
    }

    /** What a read found: not a fortress, a fortress, or nothing (it failed and is asked again later). */
    public sealed interface Outcome permits NotFortress, Fortress, Failed {}

    /** The candidate's chunk starts no fortress: another structure, or none. */
    public record NotFortress() implements Outcome {}

    /** The read failed (its chunk could not be had); the candidate is asked again later. */
    public record Failed() implements Outcome {}

    /** The candidate's chunk starts a fortress: its site, and where its blaze spawners were planned (none to two). */
    public record Fortress(FortressSite site, List<StructurePlace> spawners) implements Outcome {
        public Fortress { Objects.requireNonNull(site); spawners = List.copyOf(spawners); }
    }

    public static final Outcome NOT_FORTRESS = new NotFortress();
    public static final Outcome FAILED = new Failed();

    /** What stands at a planned spawner place, as far as can be told without loading anything. */
    public enum Spawner {
        /** Unloaded, ungenerated, or a spawner whose block entity is not readable yet: still there, as far as is known. */
        UNKNOWN,
        /** A blaze spawner, in a loaded chunk. */
        BLAZE,
        /** Anything else, in a loaded chunk: another block, or a spawner of another mob. */
        OTHER
    }

    /** The round's broken spawners, as the index reads and reports them. */
    public interface Ledger {
        /** Whether a spawner was removed at {@code place} this round, recorded or still being reported. */
        boolean broken(StructurePlace place);

        /** Grows whenever {@link #broken} might answer differently. */
        long version();

        /** {@code place}, planned for a blaze spawner and loaded, holds none: it is to be recorded as broken. */
        void disproved(StructurePlace place);
    }

    private record InFlight(Read read, long since) {}

    /** One region's survey: the caged fortresses and the unread candidates of its range. */
    private record Memo(long version, long made, List<FortressSite> caged, List<NetherFortresses.Start> unread) {}

    private record Region(int x, int z) {}

    private final World world;
    private final Ledger ledger;
    private final Map<NetherFortresses.Start, Outcome> resolved = new HashMap<>();
    private final Map<NetherFortresses.Start, InFlight> reading = new LinkedHashMap<>();
    /** Candidates to read, by how near the searcher that asked for them could find them. */
    private final Map<NetherFortresses.Start, Double> wanted = new HashMap<>();
    /** Failed candidates, by the tick they may be read again. */
    private final Map<NetherFortresses.Start, Long> retry = new HashMap<>();
    private final Map<Region, Memo> memos = new LinkedHashMap<>(MEMOS, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Region, Memo> eldest) { return size() > MEMOS; }
    };
    private long changes;
    private long now;

    public FortressIndex(World world, Ledger ledger) {
        this.world = Objects.requireNonNull(world);
        this.ledger = Objects.requireNonNull(ledger);
    }

    /**
     * The search for a searcher standing at ({@code x}, {@code y}, {@code z}): the nearest fortress in range with a
     * blaze spawner, {@link FortressSearch#SEARCHING} while a candidate still being read could be nearer, or
     * {@link FortressSearch#NONE} once every candidate is read and none has one. Asks for the range's unread candidates.
     */
    public FortressSearch search(double x, double y, double z) {
        int spacing = world.spacing();
        if (spacing <= 0) return FortressSearch.NONE;
        var region = new Region(Math.floorDiv(Math.floorDiv((int) Math.floor(x), 16), spacing),
                Math.floorDiv(Math.floorDiv((int) Math.floor(z), 16), spacing));
        long version = version();
        var memo = memos.get(region);
        if (memo == null || memo.version != version || now - memo.made >= RECHECK_TICKS) {
            memo = survey(region, version, x, z);
            memos.put(region, memo);
        }
        FortressSite best = null;
        double nearest = Double.POSITIVE_INFINITY;
        for (var site : memo.caged) {
            double distance = distance(x, y, z, site.anchor());
            if (distance < nearest) { nearest = distance; best = site; }
        }
        double unread = Double.POSITIVE_INFINITY;
        for (var candidate : memo.unread) unread = Math.min(unread, reach(x, z, candidate));
        if (best != null && nearest <= unread) return new FortressSearch.Found(best);
        return memo.unread.isEmpty() ? FortressSearch.NONE : FortressSearch.SEARCHING;
    }

    /** Whether the fortress started in {@code start} still has a blaze spawner; empty while it is not read as one. */
    public Optional<Boolean> caged(NetherFortresses.Start start) {
        return resolved.get(start) instanceof Fortress fortress ? Optional.of(caged(fortress)) : Optional.empty();
    }

    /** Where the fortress started in {@code start} planned its blaze spawners; empty while it is not read as one. */
    public Optional<List<StructurePlace>> spawners(NetherFortresses.Start start) {
        return resolved.get(start) instanceof Fortress fortress ? Optional.of(fortress.spawners()) : Optional.empty();
    }

    /** What reading {@code start} found, if it was read. */
    public Optional<Outcome> outcome(NetherFortresses.Start start) { return Optional.ofNullable(resolved.get(start)); }

    /** Polls the reads in flight and starts the nearest wanted ones. Every tick. */
    public void tick() {
        now++;
        var landed = reading.entrySet().iterator();
        while (landed.hasNext()) {
            var entry = landed.next();
            var flight = entry.getValue();
            var outcome = flight.read.poll();
            if (outcome == null) {
                if (now - flight.since < READ_TIMEOUT_TICKS) continue;
                flight.read.cancel();
                outcome = FAILED;
            }
            landed.remove();
            if (outcome instanceof Failed) retry.put(entry.getKey(), now + RETRY_TICKS);
            else resolved.put(entry.getKey(), outcome);
            changes++;
        }
        while (reading.size() < MAX_IN_FLIGHT && !wanted.isEmpty()) {
            var next = wanted.entrySet().stream().min(Map.Entry.comparingByValue()).orElseThrow().getKey();
            wanted.remove(next);
            if (resolved.containsKey(next) || reading.containsKey(next)) continue;
            reading.put(next, new InFlight(world.read(next), now));
        }
    }

    /** Gives every read up; the index is not used again. */
    public void close() {
        for (var flight : reading.values()) flight.read.cancel();
        reading.clear();
        wanted.clear();
        memos.clear();
    }

    /** Reads in flight, for tests and diagnostics. */
    public int reading() { return reading.size(); }

    private long version() { return changes + ledger.version(); }

    private Memo survey(Region region, long version, double x, double z) {
        var caged = new ArrayList<FortressSite>();
        var unread = new ArrayList<NetherFortresses.Start>();
        for (int dx = -RINGS; dx <= RINGS; dx++) {
            for (int dz = -RINGS; dz <= RINGS; dz++) {
                var candidate = world.candidate(region.x + dx, region.z + dz);
                var outcome = resolved.get(candidate);
                if (outcome == null) {
                    unread.add(candidate);
                    var again = retry.get(candidate);
                    if (again != null && again > now) continue;
                    retry.remove(candidate);
                    if (!reading.containsKey(candidate)) wanted.put(candidate, reach(x, z, candidate));
                } else if (outcome instanceof Fortress fortress && caged(fortress)) caged.add(fortress.site());
            }
        }
        return new Memo(version, now, List.copyOf(caged), List.copyOf(unread));
    }

    private boolean caged(Fortress fortress) {
        boolean caged = false;
        for (var place : fortress.spawners()) {
            if (ledger.broken(place)) continue;
            switch (world.spawner(place)) {
                case BLAZE, UNKNOWN -> caged = true;
                case OTHER -> ledger.disproved(place);
            }
        }
        return caged;
    }

    /** The nearest a fortress started in {@code candidate} could put its anchor from (x, z), horizontally. */
    static double reach(double x, double z, NetherFortresses.Start candidate) {
        double west = candidate.chunkX() * 16.0, north = candidate.chunkZ() * 16.0;
        double dx = Math.max(0, Math.max(west - x, x - (west + ANCHOR_REACH)));
        double dz = Math.max(0, Math.max(north - z, z - (north + ANCHOR_REACH)));
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** From (x, y, z) to the middle of the block {@code place}. */
    static double distance(double x, double y, double z, StructurePlace place) {
        double dx = place.x() + .5 - x, dy = place.y() + .5 - y, dz = place.z() + .5 - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
