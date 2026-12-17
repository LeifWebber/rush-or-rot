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
 * the nearest one that still has one, looked for as far out as it takes. The world is read through {@link World}, the round's broken spawners
 * through {@link Ledger}, so the rules here run in unit tests without a server. Server thread only.
 *
 * <p><b>Candidates.</b> The round nether's fortresses come from one {@code random_spread} structure set (vanilla 26.3's
 * {@code nether_complexes}): at most one start per region of {@link World#spacing} × spacing chunks, in the chunk
 * {@link World#candidate} names. A searcher looks at its own region and the rings of regions around it, nearest ring
 * first. Its own region and the {@link #NEAR_RINGS} rings around it (7 × 7 candidates) are always read, so a searcher
 * walking on finds its neighbours' candidates read already; a farther ring is read only once every nearer candidate is
 * read and no fortress found could be as near as anything in that ring, and never past {@link #MAX_RINGS}. Each
 * candidate is read once per index ({@link World#read}), at most {@link #MAX_IN_FLIGHT} at a time and nearest the asking
 * searcher first; whether it is a fortress, and its planned spawners, never change.
 *
 * <p><b>A fortress with a spawner</b> ({@link #caged}) has a planned spawner place the ledger does not hold broken and,
 * where the place's chunk is loaded, the world shows a blaze spawner on; a loaded place showing anything else is
 * reported to the ledger ({@link Ledger#disproved}) and counts as gone. An unloaded or ungenerated place, or one whose
 * spawner is not yet readable, counts as still there.
 *
 * <p><b>Searching.</b> {@link #search} is asked every tick for every searcher, so the survey of a region (its rings'
 * candidates' states and which fortresses still have a spawner) is kept per region and made again only when a read
 * lands, the ledger changes, or {@link #RECHECK_TICKS} have passed (loaded chunks come and go); each search then only
 * measures distances. A fortress found is given as soon as no candidate still being read, and no ring not looked at yet,
 * could be nearer: a fortress's anchor lies within {@link #ANCHOR_REACH} blocks of its start chunk's north-west corner,
 * horizontally, and a start chunk lies inside its region.
 */
public final class FortressIndex {
    /** Rings of regions around the searcher's own that are always read: 3 makes 7 × 7 candidates, about ±1300 blocks. */
    public static final int NEAR_RINGS = 3;
    /**
     * The farthest ring looked at: 8 makes 17 × 17 candidates, about ±3500 blocks of the nether. A vanilla nether has a
     * fortress with a spawner long before; the bound only keeps a nether without any (a data pack's, or every spawner
     * broken) from being read without end.
     */
    public static final int MAX_RINGS = 8;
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

    /** One ring of a region's survey: its caged fortresses and its unread candidates. */
    private record Ring(List<FortressSite> caged, List<NetherFortresses.Start> unread) {}

    /** One region's survey, ring by ring from the region itself: the near rings at once, the farther as searches need them. */
    private record Memo(long version, long made, List<Ring> rings) {}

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
     * The search for a searcher standing at ({@code x}, {@code y}, {@code z}): the nearest fortress with a blaze spawner
     * out to {@link #MAX_RINGS}, {@link FortressSearch#SEARCHING} while a candidate still being read, or a ring not
     * looked at yet, could hold a nearer one, or {@link FortressSearch#NONE} once every candidate out to
     * {@link #MAX_RINGS} is read and none has one. Asks for the unread candidates it needs.
     */
    public FortressSearch search(double x, double y, double z) {
        int spacing = world.spacing();
        if (spacing <= 0) return FortressSearch.NONE;
        var region = new Region(Math.floorDiv(Math.floorDiv((int) Math.floor(x), 16), spacing),
                Math.floorDiv(Math.floorDiv((int) Math.floor(z), 16), spacing));
        long version = version();
        var memo = memos.get(region);
        if (memo == null || memo.version != version || now - memo.made >= RECHECK_TICKS) {
            memo = new Memo(version, now, new ArrayList<>());
            for (int ring = 0; ring <= NEAR_RINGS; ring++) memo.rings.add(survey(region, ring, x, z));
            memos.put(region, memo);
        }
        double size = spacing * 16.0;
        FortressSite best = null;
        double nearest = Double.POSITIVE_INFINITY, unread = Double.POSITIVE_INFINITY;
        boolean pending = false;
        for (int r = 0; r <= MAX_RINGS; r++) {
            if (r == memo.rings.size()) {
                // A farther ring is read only once everything nearer is: one ring of reads queued at a time.
                if (pending) return FortressSearch.SEARCHING;
                memo.rings.add(survey(region, r, x, z));
            }
            var ring = memo.rings.get(r);
            for (var site : ring.caged) {
                double distance = distance(x, y, z, site.anchor());
                if (distance < nearest) { nearest = distance; best = site; }
            }
            for (var candidate : ring.unread) unread = Math.min(unread, reach(x, z, candidate));
            pending |= !ring.unread.isEmpty();
            if (best != null && nearest <= unread && nearest <= beyond(region, size, r, x, z)) return new FortressSearch.Found(best);
        }
        if (best != null && nearest <= unread) return new FortressSearch.Found(best);
        return pending ? FortressSearch.SEARCHING : FortressSearch.NONE;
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

    /** Ring {@code ring} of {@code region}'s survey, asking for its unread candidates as from (x, z). */
    private Ring survey(Region region, int ring, double x, double z) {
        var caged = new ArrayList<FortressSite>();
        var unread = new ArrayList<NetherFortresses.Start>();
        for (int dx = -ring; dx <= ring; dx++) {
            // The ring's edge: every dz on its west and east columns, only its corners' rows in between.
            int step = dx == -ring || dx == ring ? 1 : Math.max(1, 2 * ring);
            for (int dz = -ring; dz <= ring; dz += step) {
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
        return new Ring(List.copyOf(caged), List.copyOf(unread));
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

    /**
     * The nearest a fortress started outside {@code region}'s rings 0 to {@code ring} could put its anchor from (x, z),
     * horizontally: those rings span {@code size}-block regions, and an anchor lies at most {@link #ANCHOR_REACH}
     * blocks east or south of its start chunk, which lies in its region.
     */
    private static double beyond(Region region, double size, int ring, double x, double z) {
        double west = (region.x - ring) * size, east = (region.x + ring + 1) * size;
        double north = (region.z - ring) * size, south = (region.z + ring + 1) * size;
        return Math.max(0, Math.min(Math.min(x - west - ANCHOR_REACH, east - x), Math.min(z - north - ANCHOR_REACH, south - z)));
    }

    /** From (x, y, z) to the middle of the block {@code place}. */
    static double distance(double x, double y, double z, StructurePlace place) {
        double dx = place.x() + .5 - x, dy = place.y() + .5 - y, dz = place.z() + .5 - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
