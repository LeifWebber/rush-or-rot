package dev.rushorrot.fortress;

import static org.junit.jupiter.api.Assertions.*;

import dev.rushorrot.core.round.NetherFortresses;
import dev.rushorrot.core.round.StructurePlace;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * {@link FortressIndex}: 命运图腾's search over a scripted nether (docs/plan/命运图腾与下界要塞.md §5 搜索、有笼判定). Regions are
 * 27 chunks wide and each region's candidate lies 3 chunks east and 5 south of its corner.
 */
class FortressIndexTest {
    private static final int SPACING = 27;

    /** A nether whose candidates read as scripted, each in one tick unless held. */
    private static class Nether implements FortressIndex.World {
        final Map<NetherFortresses.Start, FortressIndex.Outcome> outcomes = new HashMap<>();
        final Set<NetherFortresses.Start> held = new HashSet<>();
        final Map<StructurePlace, FortressIndex.Spawner> spawners = new HashMap<>();
        final List<NetherFortresses.Start> reads = new ArrayList<>();
        final List<NetherFortresses.Start> cancelled = new ArrayList<>();
        int inFlight, mostInFlight, spawnerLooks;
        boolean failNext;

        @Override public int spacing() { return SPACING; }
        @Override public NetherFortresses.Start candidate(int regionX, int regionZ) { return start(regionX, regionZ); }
        @Override public FortressIndex.Read read(NetherFortresses.Start candidate) {
            reads.add(candidate);
            mostInFlight = Math.max(mostInFlight, ++inFlight);
            boolean fail = failNext;
            failNext = false;
            return new FortressIndex.Read() {
                @Override public FortressIndex.Outcome poll() {
                    if (held.contains(candidate)) return null;
                    inFlight--;
                    return fail ? FortressIndex.FAILED : outcomes.getOrDefault(candidate, FortressIndex.NOT_FORTRESS);
                }
                @Override public void cancel() { inFlight--; cancelled.add(candidate); }
            };
        }
        @Override public FortressIndex.Spawner spawner(StructurePlace place) {
            spawnerLooks++;
            return spawners.getOrDefault(place, FortressIndex.Spawner.UNKNOWN);
        }

        /** A fortress in region ({@code rx}, {@code rz}) whose anchor and spawners are as given. */
        FortressSite fortress(int rx, int rz, StructurePlace anchor, StructurePlace... spawnerPlaces) {
            var site = new FortressSite(start(rx, rz), anchor);
            outcomes.put(site.start(), new FortressIndex.Fortress(site, List.of(spawnerPlaces)));
            return site;
        }
    }

    private static final class Ledger implements FortressIndex.Ledger {
        final Set<StructurePlace> broken = new LinkedHashSet<>();
        final List<StructurePlace> disproved = new ArrayList<>();
        long version;

        void breaks(StructurePlace place) { if (broken.add(place)) version++; }
        @Override public boolean broken(StructurePlace place) { return broken.contains(place); }
        @Override public long version() { return version; }
        @Override public void disproved(StructurePlace place) { disproved.add(place); breaks(place); }
    }

    private static NetherFortresses.Start start(int rx, int rz) { return new NetherFortresses.Start(rx * SPACING + 3, rz * SPACING + 5); }

    /** The middle of region ({@code rx}, {@code rz})'s candidate chunk, in blocks. */
    private static double centre(int region, int offset) { return (region * SPACING + offset) * 16.0 + 8; }

    private final Nether nether = new Nether();
    private final Ledger ledger = new Ledger();
    private final FortressIndex index = new FortressIndex(nether, ledger);

    /** Searches from ({@code x}, 64, {@code z}) and ticks until the search stops searching, at most {@code ticks} times. */
    private FortressSearch settle(double x, double z, int ticks) {
        var search = index.search(x, 64, z);
        for (int i = 0; i < ticks && search instanceof FortressSearch.Searching; i++) {
            index.tick();
            search = index.search(x, 64, z);
        }
        return search;
    }

    /** Long enough for an empty nether to be read out to {@link FortressIndex#MAX_RINGS}. */
    private static final int ALL_THE_WAY = 2000;

    /** Which ring around region ({@code rx}, {@code rz}) the candidate {@code start} is of. */
    private static int ring(NetherFortresses.Start start, int rx, int rz) {
        return Math.max(Math.abs(Math.floorDiv(start.chunkX(), SPACING) - rx), Math.abs(Math.floorDiv(start.chunkZ(), SPACING) - rz));
    }

    @Test void anEmptyNetherIsReadRingByRingOutToTheBoundThenNone() {
        // Block -1 lies in chunk -1, region -1: floor division, not truncation.
        assertEquals(FortressSearch.SEARCHING, settle(-1, -1, 20), "Not none while the near rings are read");
        assertEquals(FortressSearch.NONE, settle(-1, -1, ALL_THE_WAY));
        int rings = FortressIndex.MAX_RINGS, side = 2 * rings + 1;
        var expected = new HashSet<NetherFortresses.Start>();
        for (int rx = -1 - rings; rx <= -1 + rings; rx++) for (int rz = -1 - rings; rz <= -1 + rings; rz++) expected.add(start(rx, rz));
        assertEquals(side * side, expected.size());
        assertEquals(expected, new HashSet<>(nether.reads), "Every candidate out to the bound, none past it");
        assertEquals(side * side, nether.reads.size(), "Each candidate is read once");
        assertTrue(nether.mostInFlight <= FortressIndex.MAX_IN_FLIGHT, "At most four reads at once: " + nether.mostInFlight);
        // The near rings at once, then one ring after another: no read of a farther ring before a nearer one's.
        int reached = FortressIndex.NEAR_RINGS;
        for (var read : nether.reads) {
            int ring = Math.max(ring(read, -1, -1), FortressIndex.NEAR_RINGS);
            assertTrue(ring >= reached, "Ring " + ring + " read after ring " + reached);
            reached = ring;
        }
    }

    @Test void aFortressPastTheNearRingsIsFoundAndNoFartherRingIsRead() {
        double x = centre(0, 3), z = centre(0, 5);
        var far = nether.fortress(6, 0, new StructurePlace((int) centre(6, 3), 60, (int) z), new StructurePlace(0, 0, 0));
        assertEquals(new FortressSearch.Found(far), settle(x, z, ALL_THE_WAY));
        assertEquals(6, nether.reads.stream().mapToInt(read -> ring(read, 0, 0)).max().orElseThrow(),
                "Nothing past its ring could be nearer");
    }

    @Test void aNearerFortressOfAFartherRingWins() {
        // At region 0's east edge: region -4's fortress (ring 4) is 2102 blocks west, region 5's (ring 5) 1786 east.
        double x = 430, z = centre(0, 5);
        nether.fortress(-4, 0, new StructurePlace((int) centre(-4, 3), 60, (int) z), new StructurePlace(0, 0, 0));
        var east = nether.fortress(5, 0, new StructurePlace((int) centre(5, 3), 60, (int) z), new StructurePlace(1, 0, 0));
        assertEquals(new FortressSearch.Found(east), settle(x, z, ALL_THE_WAY));
    }

    @Test void aFartherRingWaitsForEveryNearerCandidate() {
        double x = centre(0, 3), z = centre(0, 5);
        var far = nether.fortress(5, 0, new StructurePlace((int) centre(5, 3), 60, (int) z), new StructurePlace(0, 0, 0));
        nether.held.add(start(-1, 1));
        assertEquals(FortressSearch.SEARCHING, settle(x, z, 200), "One near candidate is still being read");
        assertTrue(nether.reads.stream().allMatch(read -> ring(read, 0, 0) <= FortressIndex.NEAR_RINGS),
                "Nothing past the near rings is asked for meanwhile");
        nether.held.clear();
        assertEquals(new FortressSearch.Found(far), settle(x, z, ALL_THE_WAY));
    }

    @Test void aFortressPastTheBoundIsNotLookedFor() {
        var beyond = nether.fortress(FortressIndex.MAX_RINGS + 1, 0, new StructurePlace((int) centre(FortressIndex.MAX_RINGS + 1, 3), 60, 88),
                new StructurePlace(0, 0, 0));
        assertEquals(FortressSearch.NONE, settle(centre(0, 3), centre(0, 5), ALL_THE_WAY));
        assertFalse(nether.reads.contains(beyond.start()));
    }

    @Test void brokenSpawnersSendTheSearchOutward() {
        // A caged fortress in each of the near rings, then one in ring 5; breaking the nearest each time moves outward.
        double x = centre(0, 3), z = centre(0, 5);
        var spawners = new ArrayList<StructurePlace>();
        var sites = new ArrayList<FortressSite>();
        for (int rx : new int[]{0, 1, 2, 3, 5}) {
            var spawner = new StructurePlace(rx, 0, 0);
            spawners.add(spawner);
            sites.add(nether.fortress(rx, 0, new StructurePlace((int) centre(rx, 3), 60, (int) z), spawner));
        }
        for (int i = 0; i < sites.size(); i++) {
            assertEquals(new FortressSearch.Found(sites.get(i)), settle(x, z, ALL_THE_WAY), "The nearest left, " + i);
            ledger.breaks(spawners.get(i));
        }
        assertEquals(FortressSearch.NONE, settle(x, z, ALL_THE_WAY), "Every one broken, out to the bound");
    }

    @Test void theNearestCandidatesAreReadFirst() {
        index.search(centre(0, 3), 64, centre(0, 5));
        index.tick();
        assertEquals(start(0, 0), nether.reads.getFirst(), "The searcher's own candidate first");
        assertEquals(FortressIndex.MAX_IN_FLIGHT, nether.reads.size());
    }

    @Test void searchingUntilEveryCandidateIsReadThenNone() {
        assertEquals(FortressSearch.SEARCHING, index.search(0, 64, 0));
        nether.held.add(start(3, 3));
        assertEquals(FortressSearch.SEARCHING, settle(0, 64, 100), "One candidate is still being read");
        nether.held.clear();
        assertEquals(FortressSearch.NONE, settle(0, 64, ALL_THE_WAY));
        nether.reads.clear();
        assertEquals(FortressSearch.NONE, settle(0, 64, 3));
        assertTrue(nether.reads.isEmpty(), "Read once, never again");
    }

    @Test void theNearestCagedFortressByItsAnchorIsFound() {
        var near = nether.fortress(1, 0, new StructurePlace(500, 60, 100), new StructurePlace(510, 60, 110));
        nether.fortress(-1, 0, new StructurePlace(-500, 60, 100), new StructurePlace(-510, 60, 110));
        // Nearer, but none of its spawners is left.
        var bare = nether.fortress(0, 1, new StructurePlace(10, 60, 300));
        assertEquals(new FortressSearch.Found(near), settle(10, 0, 100));
        assertEquals(java.util.Optional.of(false), index.caged(bare.start()), "A fortress built without a spawner has none");
        assertEquals(java.util.Optional.of(List.of()), index.spawners(bare.start()));
        assertEquals(java.util.Optional.empty(), index.caged(start(5, 5)), "Farther than needed: not read");
    }

    @Test void aFortressIsFoundBeforeTheFarCandidatesAreRead() {
        var spawner = new StructurePlace(60, 60, 90);
        var near = nether.fortress(0, 0, new StructurePlace(58, 60, 92), spawner);
        // Every candidate but the searcher's own keeps reading.
        for (int rx = -3; rx <= 3; rx++) for (int rz = -3; rz <= 3; rz++) if (rx != 0 || rz != 0) nether.held.add(start(rx, rz));
        var at = new double[]{centre(0, 3), centre(0, 5)};
        assertEquals(new FortressSearch.Found(near), settle(at[0], at[1], 20), "No unread candidate could be nearer");
        // Its last spawner gone: the unread ones could hold the nearest now.
        ledger.breaks(spawner);
        assertEquals(FortressSearch.SEARCHING, index.search(at[0], 64, at[1]));
    }

    @Test void anUnreadCandidateThatCouldBeNearerKeepsSearching() {
        nether.fortress(1, 0, new StructurePlace((int) centre(1, 3), 60, (int) centre(0, 5)), new StructurePlace(0, 0, 0));
        nether.held.add(start(-1, 0));
        // At region 0's west edge, region 1's fortress is 488 blocks off; region -1's unread candidate could be 352.
        double x = 0, z = centre(0, 5);
        assertEquals(FortressSearch.SEARCHING, settle(x, z, 100));
        nether.held.clear();
        assertInstanceOf(FortressSearch.Found.class, settle(x, z, 3));
    }

    @Test void aBrokenSpawnerChangesTheSearchAtOnce() {
        var spawner = new StructurePlace(500, 60, 100);
        var near = nether.fortress(0, 0, new StructurePlace(100, 60, 100), spawner);
        var far = nether.fortress(2, 0, new StructurePlace(900, 60, 100), new StructurePlace(901, 60, 100));
        assertEquals(new FortressSearch.Found(near), settle(100, 100, 100));
        ledger.breaks(spawner);
        // Found before the far candidates were read: they are read now, as they could hold the nearest.
        assertEquals(FortressSearch.SEARCHING, index.search(100, 64, 100), "The survey is made again as the ledger changes");
        assertEquals(new FortressSearch.Found(far), settle(100, 100, 100));
    }

    @Test void theSurveyIsKeptWhileNothingChanges() {
        nether.fortress(0, 0, new StructurePlace(100, 60, 100), new StructurePlace(101, 60, 100));
        settle(100, 100, 100);
        int looks = nether.spawnerLooks;
        for (int i = 0; i < 5; i++) index.search(100 + i, 64, 100);
        assertEquals(looks, nether.spawnerLooks, "Within the same region and second, nothing is looked at again");
        for (int i = 0; i < FortressIndex.RECHECK_TICKS; i++) index.tick();
        index.search(100, 64, 100);
        assertEquals(looks + 1, nether.spawnerLooks, "A second later, loaded spawners are looked at again");
    }

    @Test void aFortressHasASpawnerWhileOneIsNotKnownGone() {
        var a = new StructurePlace(10, 60, 10);
        var b = new StructurePlace(20, 60, 20);
        var site = nether.fortress(0, 0, new StructurePlace(15, 60, 15), a, b);
        settle(15, 15, 100);
        // Neither loaded: both count as there.
        assertEquals(java.util.Optional.of(true), index.caged(site.start()));
        ledger.breaks(a);
        assertEquals(java.util.Optional.of(true), index.caged(site.start()), "One of two broken: still caged");
        nether.spawners.put(b, FortressIndex.Spawner.BLAZE);
        assertEquals(java.util.Optional.of(true), index.caged(site.start()), "Loaded and a blaze spawner");
        nether.spawners.put(b, FortressIndex.Spawner.OTHER);
        assertEquals(java.util.Optional.of(false), index.caged(site.start()), "Loaded and not a blaze spawner: gone");
        assertEquals(List.of(b), ledger.disproved, "And reported as broken");
        assertEquals(java.util.Optional.of(false), index.caged(site.start()));
        assertEquals(List.of(b), ledger.disproved, "Once");
    }

    @Test void aLoadedPlaceNotYetReadableCountsAsThere() {
        var a = new StructurePlace(10, 60, 10);
        var site = nether.fortress(0, 0, new StructurePlace(15, 60, 15), a);
        settle(15, 15, 100);
        nether.spawners.put(a, FortressIndex.Spawner.UNKNOWN);
        assertEquals(java.util.Optional.of(true), index.caged(site.start()));
        assertTrue(ledger.disproved.isEmpty());
    }

    @Test void aFailedReadIsAskedAgainLater() {
        nether.failNext = true;
        index.search(centre(0, 3), 64, centre(0, 5));
        index.tick();
        index.tick();
        var first = nether.reads.getFirst();
        assertEquals(1, nether.reads.stream().filter(first::equals).count());
        for (int i = 0; i < FortressIndex.RETRY_TICKS + FortressIndex.RECHECK_TICKS + 2; i++) { index.search(centre(0, 3), 64, centre(0, 5)); index.tick(); }
        assertEquals(2, nether.reads.stream().filter(first::equals).count(), "Read again after the pause");
        assertEquals(FortressSearch.NONE, settle(centre(0, 3), centre(0, 5), ALL_THE_WAY));
    }

    @Test void aReadPendingTooLongIsCancelledCountedAsFailedAndAskedAgainAfterThePause() {
        var own = start(0, 0);
        double x = centre(0, 3), z = centre(0, 5);
        nether.held.add(own);
        index.search(x, 64, z);
        index.tick();
        assertEquals(List.of(own), nether.reads.stream().filter(own::equals).toList(), "Its read starts on the first tick");
        for (int i = 1; i < FortressIndex.READ_TIMEOUT_TICKS; i++) index.tick();
        assertTrue(nether.cancelled.isEmpty(), "Not given up before the timeout");
        index.tick();
        assertEquals(List.of(own), nether.cancelled, "Given up once, at the timeout");
        assertEquals(java.util.Optional.empty(), index.outcome(own), "A failure, not an outcome");
        assertEquals(0, index.reading());
        nether.held.clear();
        // The pause: searched every tick, the candidate is not asked for again yet.
        for (int i = 0; i < FortressIndex.RETRY_TICKS; i++) { index.search(x, 64, z); index.tick(); }
        assertEquals(1, nether.reads.stream().filter(own::equals).count(), "Not read again within the pause");
        assertEquals(1, nether.cancelled.size());
        for (int i = 0; i < FortressIndex.RECHECK_TICKS + 2; i++) { index.search(x, 64, z); index.tick(); }
        assertEquals(2, nether.reads.stream().filter(own::equals).count(), "Read again once the pause is over");
        assertEquals(FortressSearch.NONE, settle(x, z, ALL_THE_WAY));
        assertEquals(java.util.Optional.of(FortressIndex.NOT_FORTRESS), index.outcome(own));
    }

    @Test void closingGivesUpTheReadsInFlight() {
        nether.held.add(start(0, 0));
        index.search(centre(0, 3), 64, centre(0, 5));
        index.tick();
        index.close();
        assertTrue(nether.cancelled.contains(start(0, 0)));
        assertEquals(0, nether.inFlight);
    }

    @Test void noFortressPlacementMeansNone() {
        var flat = new FortressIndex(new Nether() { @Override public int spacing() { return 0; } }, ledger);
        assertEquals(FortressSearch.NONE, flat.search(0, 64, 0));
    }
}
