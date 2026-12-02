package dev.hardrush.gametest;

import com.mojang.logging.LogUtils;
import dev.hardrush.gametest.mixin.GameTestRunnerAccessor;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import dev.hardrush.gametest.mixin.PathTypeCacheAccessor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Empty, already loaded ground for fixtures that need a place of their own in the GameTest world.
 *
 * <p>Fixtures used to pick distant spots themselves and load them on the server thread: {@code setChunkForced}
 * waits for the chunk to be FULL, and a {@code setBlock} into an unloaded chunk loads it the same way. With chunk
 * generation behind those calls the server thread spent most of a baseline run waiting (issue #127). Here every
 * arena of a level is laid along one band, {@link #BAND_START_X} onwards on {@code z = 0}, in the first gap wide
 * enough between the arenas still in use, and the band keeps the stretch beyond the farthest arena so far loaded in
 * advance. A batch of tests starts only once that stretch is loaded ({@code GameTestRunnerArenaGateMixin}), so its
 * fixtures find their chunks ready instead of generating them while the whole server waits.
 *
 * <p>Arenas are reused: once the test that claimed an arena ends, its stretch is free for the next claim, which first
 * sweeps it ({@link Arena#sweep}). Generating chunks costs far more than sweeping them, and the band stays about as
 * long as the most arenas one batch holds at once instead of growing with every claim of the run. Every chunk an arena
 * ever held stays loaded until the server stops, so a sweep always sees what earlier tests left.
 *
 * <p>Only the GameTest server's own overworld, nether and end take arenas. The test world is
 * {@code FLAT_ALL_DIMENSIONS}: ground at {@code y = 3} and air above in all three, no structures and no animals, so a
 * fresh arena is air above its floor and nothing needs clearing.
 *
 * <p>An arena is released, its tickets removed and its stretch freed, when the test that claimed it ends
 * ({@link TestTeardown}).
 */
public final class TestArenas implements ModInitializer {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** Far from the fixtures that still place themselves (x ≤ about 30 000) and from the origin. */
    public static final int BAND_START_X = 1_000_000;
    public static final int BAND_Z = 0;
    /**
     * How far beyond the farthest arena so far the overworld band is loaded in advance, in blocks. With arenas reused
     * the band only grows when a batch holds more arenas at once than any before it: about 1 450 blocks for the whole
     * baseline, growing by at most about 480 between two batches. 1 024 covers that, and every chunk loaded in advance
     * is one the gate waits for before the first batch (about 4 s on a 4-core machine). Tune from the
     * {@code TestArenas:} summary line: {@code unready_chunks} above 0 means a batch outran the stretch.
     */
    static final int OVERWORLD_AHEAD = 1024;
    /** The nether and end take a few arenas each; their bands load in advance from the start too, just less. */
    static final int OTHER_AHEAD = 512;
    /**
     * Chunk rows ({@code z}) loaded in advance: blocks -80 to 95. An arena's tickets cover its box plus clearance, and a
     * ticking arena's radius-2 tickets keep two more chunks FULL around that. Every fixture keeps its box's half depth
     * plus clearance within 48 blocks (rows -3 to 3), plus 2: -5 to 5. A deeper arena still works; its outer rows load
     * when it is claimed.
     */
    static final int PREWARM_MIN_CHUNK_Z = -5, PREWARM_MAX_CHUNK_Z = 5;
    /** Chunks around an arena's ticket zone that its radius-2 tickets keep FULL; advance loading keeps them too. */
    private static final int HALO = 2;
    /**
     * Advance chunks a band keeps loading at once while a batch runs. The stretch ahead is topped up as the band grows,
     * but a test's own chunk loads (a remote chunk it watches unload, a watcher's view) wait behind every
     * chunk already queued, within that test's tick budget. Trickling keeps that queue short; the gate loads the rest
     * of the stretch in one go between batches, when no test is waiting.
     */
    static final int TRICKLE = 32;
    /** Longest a batch is held back for the advance stretch; past it the batch starts on whatever is ready. */
    static final long GATE_LIMIT_NANOS = TimeUnit.SECONDS.toNanos(30);
    /** Longest a claim blocks the server thread for its unready arena to tick entities; past it the test waits itself. */
    static final long SETTLE_LIMIT_NANOS = TimeUnit.SECONDS.toNanos(20);
    /** Place blocks the way GameTest places structures: no neighbour or shape updates, no side effects. */
    private static final int PLACE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;

    private static final Map<ResourceKey<Level>, Band> BANDS = new LinkedHashMap<>();
    private static int claims, reused, unreadyChunks, prewarmChunks, sweptBlocks, sweptEntities;
    private static int deferredBatches, gateTimeouts, lateSweeps, settled, settleTimeouts;
    private static long gateWaitNanos, settleNanos;
    private static @Nullable Deferred deferred;

    /** A batch held back by the gate, retried at the end of every server tick. */
    private record Deferred(GameTestRunner runner, int batchIndex, long since) {}

    /**
     * Sets a block with {@link #PLACE_FLAGS}. The level forgets the path type it cached for the position only when the
     * change reaches clients, which needs a block ticking chunk; a {@link Arena.Spec#loadedOnly()} arena's chunks need
     * not be.
     */
    private static void place(ServerLevel level, BlockPos pos, BlockState state) {
        level.setBlock(pos, state, PLACE_FLAGS);
        level.getPathTypeCache().invalidate(pos);
    }

    /**
     * Forgets every path type the level cached. On a reused stretch the cache may still hold the earlier arena's
     * blocks, and a fixture writing its own with {@code setBlock} into chunks that do not tick would not clear them
     * (see {@link #place}). The cache only saves recomputing; emptying it changes no result.
     */
    private static void forgetPathTypes(ServerLevel level) {
        Arrays.fill(((PathTypeCacheAccessor) level.getPathTypeCache()).hardrush$pathTypes(), null);
    }

    @Override public void onInitialize() {
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (var band : BANDS.values()) { band.drain(); band.load(TRICKLE); }
            retryDeferredBatch(server);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            if (server instanceof GameTestServer) stop();
        });
    }

    /** Claims an arena in the test's own level. */
    public static Arena claim(GameTestHelper test, Arena.Spec spec) {
        return claim(test, test.getLevel(), spec);
    }

    /**
     * Claims an arena: the ground of {@code spec} is laid and the arena's chunks are held until {@code test} ends.
     * Chunks still loading when it is claimed are loaded on the spot by the first block written there, as fixtures
     * did before; the summary line counts them.
     */
    public static Arena claim(GameTestHelper test, ServerLevel level, Arena.Spec spec) {
        var band = band(level);
        int originX = band.place(spec) - spec.minX();
        var arena = new Arena(band, ++claims, new BlockPos(originX, spec.floorY() + 1, BAND_Z), spec);
        band.take(arena);
        int unready = 0;
        for (var chunk : arena.chunks) if (level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null) unready++;
        unreadyChunks += unready;
        arena.acquire();
        arena.sweep();
        forgetPathTypes(level);
        TestTeardown.atEnd(test, arena::retire);
        if (spec.ground() != null) arena.floor(-1, spec.ground());
        if (unready > 0 && spec.entityTicking()) settle(arena);
        return arena;
    }

    /**
     * Blocks the server thread until an arena claimed on unloaded chunks ticks entities, as {@code getChunk} blocks for
     * one chunk. Its box loads on the spot, but entity ticking also needs the chunks around it, which generate in the
     * background: a test waiting for that itself spends its tick budget meanwhile, and the GameTest server runs its
     * ticks without pause, so on a busy machine a test of 1 200 ticks gave up after 2.5 s. This happens to the first
     * batch that claims in a level (no band was loading yet, so the gate did not hold it) and to an arena past the
     * advance stretch. An arena on advance chunks needs no waiting here: it ticks entities a tick or two later.
     */
    private static void settle(Arena arena) {
        var chunks = arena.level().getChunkSource();
        long start = System.nanoTime();
        while (!arena.entitiesTicking()) {
            if (System.nanoTime() - start > SETTLE_LIMIT_NANOS) {
                settleTimeouts++;
                LOGGER.warn("TestArenas: arena {} still does not tick entities after {} s; its test waits on its own",
                        arena.id(), TimeUnit.NANOSECONDS.toSeconds(SETTLE_LIMIT_NANOS));
                break;
            }
            if (!chunks.pollTask()) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        settled++;
        settleNanos += System.nanoTime() - start;
    }

    /**
     * The level's band, created and loading in advance from the first claim on: suites that claim no arena neither
     * load a band nor hold a batch for one. The first batch with claims meets a band still loading; what it claims
     * beyond the ready chunks loads on the spot, as fixtures did before.
     */
    private static Band band(ServerLevel level) {
        var server = level.getServer();
        if (!(server instanceof GameTestServer)) throw new IllegalStateException("Test arenas exist only in the GameTest world");
        var dimension = level.dimension();
        if (server.getLevel(dimension) != level || !(dimension == Level.OVERWORLD || dimension == Level.NETHER || dimension == Level.END))
            throw new IllegalArgumentException("Test arenas exist only in the GameTest world's own dimensions, not " + dimension.identifier());
        return BANDS.computeIfAbsent(dimension, key -> {
            var band = new Band(level, key == Level.OVERWORLD ? OVERWORLD_AHEAD : OTHER_AHEAD);
            band.extendAhead();
            return band;
        });
    }

    /**
     * {@code GameTestRunner.runBatch} asks this before it places a batch: {@code true} holds the batch back, and this
     * class runs it again at the end of a later tick, once every band's advance stretch is FULL or
     * {@link #GATE_LIMIT_NANOS} has passed.
     */
    public static boolean holdBatch(GameTestRunner runner, int batchIndex, MinecraftServer server) {
        if (!(server instanceof GameTestServer) || BANDS.isEmpty()) return false;
        long now = System.nanoTime();
        var waiting = deferred;
        if (waiting != null && (waiting.runner() != runner || waiting.batchIndex() != batchIndex)) {
            // Not the batch being retried; the runner moved on some other way. Start over for this one.
            gateWaitNanos += now - waiting.since();
            deferred = waiting = null;
        }
        boolean ready = true;
        for (var band : BANDS.values()) {
            band.load(Integer.MAX_VALUE);
            ready &= band.prewarmed();
        }
        if (waiting == null) {
            if (ready) return false;
            deferredBatches++;
            deferred = new Deferred(runner, batchIndex, now);
            return true;
        }
        if (!ready && now - waiting.since() < GATE_LIMIT_NANOS) return true;
        gateWaitNanos += now - waiting.since();
        deferred = null;
        if (!ready) {
            gateTimeouts++;
            int pending = 0;
            for (var band : BANDS.values()) pending += band.pending.size();
            LOGGER.warn("TestArenas: batch {} starts after {} s with {} advance chunks still loading",
                    batchIndex, TimeUnit.NANOSECONDS.toSeconds(GATE_LIMIT_NANOS), pending);
        }
        return false;
    }

    private static void retryDeferredBatch(MinecraftServer server) {
        var waiting = deferred;
        if (waiting == null) return;
        var runner = (GameTestRunnerAccessor) waiting.runner();
        if (runner.hardrush$stopped()) {
            gateWaitNanos += System.nanoTime() - waiting.since();
            deferred = null;
            return;
        }
        runner.hardrush$runBatch(waiting.batchIndex());
    }

    private static void stop() {
        var bands = new StringJoiner(" ");
        for (var band : BANDS.values()) {
            bands.add(band.level.dimension().identifier().getPath() + "=+" + (band.reach + 1 - BAND_START_X));
            band.closed = true;
        }
        var waiting = deferred;
        if (waiting != null) gateWaitNanos += System.nanoTime() - waiting.since();
        LOGGER.info("TestArenas: claims={} reused={} unready_chunks={} prewarm_chunks={} swept_blocks={} swept_entities={} late_sweeps={} settled={} settle_ms={} settle_timeouts={} deferred_batches={} gate_wait_ms={} gate_timeouts={} {}",
                claims, reused, unreadyChunks, prewarmChunks, sweptBlocks, sweptEntities, lateSweeps, settled,
                TimeUnit.NANOSECONDS.toMillis(settleNanos), settleTimeouts, deferredBatches,
                TimeUnit.NANOSECONDS.toMillis(gateWaitNanos), gateTimeouts, bands);
        BANDS.clear();
        claims = reused = unreadyChunks = prewarmChunks = sweptBlocks = sweptEntities = lateSweeps = settled = settleTimeouts = deferredBatches = gateTimeouts = 0;
        gateWaitNanos = settleNanos = 0;
        deferred = null;
    }

    /** One level's row of arenas and the stretch beyond them that is loaded in advance. */
    private static final class Band {
        final ServerLevel level;
        final int ahead;
        /** The flat ground's layers from the bottom of the level, and its top block: sweeps clear everything above. */
        final List<BlockState> ground;
        final int groundTop;
        /** Loads without ticking; one shared instance, since each chunk holds at most one. */
        final TicketType prewarm = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING);
        /** Advance chunks not yet ticketed, in the order they were wanted (west to east, column by column). */
        final LongArrayFIFOQueue queued = new LongArrayFIFOQueue();
        /** Advance chunks ticketed but not yet seen FULL. */
        final LongOpenHashSet pending = new LongOpenHashSet();
        /** Arenas whose tests still run, or that wait to be swept ({@link #retiring}), west to east. */
        final List<Arena> active = new ArrayList<>();
        /** Arenas whose tests ended before a sweep could see their entities; they keep their stretch until it can. */
        final List<Arena> retiring = new ArrayList<>();
        /**
         * Chunks some arena held or ticked blocks in (its ticket zone and one chunk around it): what a later arena may
         * find left there. They keep the advance ticket, so they stay loaded and a sweep sees their blocks and entities.
         */
        final LongOpenHashSet touched = new LongOpenHashSet();
        /** The farthest east edge any arena's box has had. */
        int reach = BAND_START_X - 1;
        /** The last chunk column queued for advance loading. */
        int highChunkX = (BAND_START_X >> 4) - HALO - 1;
        boolean closed;

        Band(ServerLevel level, int ahead) {
            this.level = level; this.ahead = ahead;
            if (!(level.getChunkSource().getGenerator() instanceof FlatLevelSource flat))
                throw new IllegalStateException("Test arenas expect the GameTest world's flat ground in " + level.dimension().identifier());
            ground = List.copyOf(flat.settings().getLayers());
            groundTop = level.getMinY() + ground.size() - 1;
        }

        /**
         * The west edge of the first gap that fits the box of {@code spec} with clearance to the arenas still in use on
         * either side; between two arenas the larger of their clearances applies.
         */
        int place(Arena.Spec spec) {
            int width = spec.maxX() - spec.minX(), minX = BAND_START_X;
            for (var other : active) {
                var box = other.box();
                int gap = Math.max(other.spec.clearance(), spec.clearance());
                if (minX + width + gap < box.minX()) break;
                minX = Math.max(minX, box.maxX() + gap + 1);
            }
            return minX;
        }

        void take(Arena arena) {
            var box = arena.box();
            int index = 0;
            while (index < active.size() && active.get(index).box().minX() < box.minX()) index++;
            active.add(index, arena);
            if (box.maxX() <= reach) reused++;
            reach = Math.max(reach, box.maxX());
            extendAhead();
        }

        void extendAhead() {
            int target = (reach + 1 + ahead) >> 4;
            for (int x = highChunkX + 1; x <= target; x++) for (int z = PREWARM_MIN_CHUNK_Z; z <= PREWARM_MAX_CHUNK_Z; z++)
                queued.enqueue(ChunkPos.pack(x, z));
            highChunkX = Math.max(highChunkX, target);
        }

        /** Sweeps and frees each retiring arena whose entities have become visible. */
        void drain() {
            if (closed) return;
            for (var arena : List.copyOf(retiring)) if (arena.entitiesVisible()) {
                retiring.remove(arena);
                arena.free();
                lateSweeps++;
            }
        }

        /** Tickets queued advance chunks while fewer than {@code limit} are still loading. */
        void load(int limit) {
            if (closed) return;
            if (!pending.isEmpty() && !queued.isEmpty()) prewarmed();
            while (!queued.isEmpty() && pending.size() < limit) {
                long key = queued.dequeueLong();
                level.getChunkSource().addTicketWithRadius(prewarm, new ChunkPos(ChunkPos.getX(key), ChunkPos.getZ(key)), 0);
                pending.add(key);
                prewarmChunks++;
            }
        }

        /** Whether every advance chunk is ticketed and FULL. Must run on the server thread, like {@code getChunkNow}. */
        boolean prewarmed() {
            var chunks = level.getChunkSource();
            pending.removeIf((long key) -> chunks.getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key)) != null);
            return pending.isEmpty() && queued.isEmpty();
        }
    }

    /**
     * A fixture's own stretch of a band. Its box is the space the fixture builds in; its ticket zone, the box widened by
     * its clearance, is held loaded (and ticking, unless {@link Spec#loadedOnly()}) for as long as the arena lives,
     * so entities that stray off the floor keep ticking. No other arena's box reaches into that zone.
     *
     * <p>Positions are offsets from {@link #origin()}, the first air block above the floor at the arena's center.
     */
    public static final class Arena {
        private final Band band;
        private final int id;
        private final BlockPos origin;
        private final Spec spec;
        /** Chunks the box touches. */
        private final List<ChunkPos> chunks = new ArrayList<>();
        /** Chunks of the ticket zone, each with this arena's own ticket. */
        private final List<ChunkPos> zone = new ArrayList<>();
        /**
         * This arena's own ticket type: tickets compare their type by identity, and a second ticket of the same type and
         * level on a chunk is merged into the first, so neighbours sharing a chunk would release each other's.
         */
        private final TicketType ticket;
        private final int radius;
        private boolean released;

        private Arena(Band band, int id, BlockPos origin, Spec spec) {
            this.band = band; this.id = id; this.origin = origin; this.spec = spec;
            ticket = spec.entityTicking()
                    ? new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION | TicketType.FLAG_KEEP_DIMENSION_ACTIVE)
                    : new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING);
            // Radius 2 is FORCED's level 31: entity ticking, with the 5 × 5 FULL chunks that needs.
            radius = spec.entityTicking() ? 2 : 0;
            var box = box();
            for (int x = box.minX() >> 4; x <= box.maxX() >> 4; x++) for (int z = box.minZ() >> 4; z <= box.maxZ() >> 4; z++)
                chunks.add(new ChunkPos(x, z));
            int c = spec.clearance();
            for (int x = (box.minX() - c) >> 4; x <= (box.maxX() + c) >> 4; x++)
                for (int z = (box.minZ() - c) >> 4; z <= (box.maxZ() + c) >> 4; z++) zone.add(new ChunkPos(x, z));
        }

        private void acquire() {
            for (var chunk : zone) band.level.getChunkSource().addTicketWithRadius(ticket, chunk, radius);
        }

        /**
         * Clears what earlier arenas left in this arena's stretch: every entity but players, every block above the
         * ground, and the ground itself where a test dug into it, across the chunks of its ticket zone (they all tick
         * while it lives) but not into another live arena's zone, which holds that arena's own strays. Only chunks an
         * earlier arena touched are looked at; fresh chunks are untouched ground. Runs when the arena is claimed and
         * again when its test ends, so a stretch left beside a live neighbour is cleared once the neighbour goes too.
         * The floor this arena is about to lay is left where an earlier one laid the same: clearing a floating block
         * makes the heightmap and sky light scan its column down to the ground.
         */
        private void sweep() {
            var level = band.level;
            var box = box();
            int c = spec.clearance();
            int minX = (box.minX() - c) & ~15, maxX = ((box.maxX() + c) & ~15) + 15;
            int minZ = (box.minZ() - c) & ~15, maxZ = ((box.maxZ() + c) & ~15) + 15;
            for (var other : band.active) {
                if (other == this) continue;
                var near = other.box();
                if (near.maxX() < box.minX()) minX = Math.max(minX, near.maxX() + other.spec.clearance() + 1);
                else maxX = Math.min(maxX, near.minX() - other.spec.clearance() - 1);
            }
            // Entities first: a block still falling, frozen since its arena's tickets went, would land after the sweep.
            var region = new AABB(minX, level.getMinY(), minZ, maxX + 1, level.getMaxY() + 1, maxZ + 1);
            for (var entity : level.getEntities((Entity) null, region, entity -> !(entity instanceof Player))) {
                entity.discard();
                sweptEntities++;
            }
            var air = Blocks.AIR.defaultBlockState();
            var cursor = new BlockPos.MutableBlockPos();
            for (var pos : zone) {
                if (!band.touched.contains(pos.pack())) continue;
                var chunk = level.getChunkSource().getChunkNow(pos.x(), pos.z());
                if (chunk == null) continue;
                int fromX = Math.max(minX, pos.getMinBlockX()), toX = Math.min(maxX, pos.getMaxBlockX());
                int fromZ = Math.max(minZ, pos.getMinBlockZ()), toZ = Math.min(maxZ, pos.getMaxBlockZ());
                for (int index = 0; index < chunk.getSectionsCount(); index++) {
                    var section = chunk.getSection(index);
                    if (section.hasOnlyAir()) continue;
                    int bottom = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(index));
                    for (int y = Math.max(bottom, band.groundTop + 1); y < bottom + 16; y++)
                        for (int x = fromX; x <= toX; x++) for (int z = fromZ; z <= toZ; z++) {
                            var state = section.getBlockState(x & 15, y & 15, z & 15);
                            if (state.isAir() || state == spec.ground() && y == spec.floorY() && box.isInside(x, y, z)) continue;
                            place(level, cursor.set(x, y, z), air);
                            sweptBlocks++;
                        }
                }
                // Columns dug into the ground: the surface heightmap stands below the ground's top once the rest is air.
                for (int x = fromX; x <= toX; x++) for (int z = fromZ; z <= toZ; z++) {
                    if (chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15) > band.groundTop) continue;
                    for (int y = level.getMinY(); y <= band.groundTop; y++) {
                        var layer = band.ground.get(y - level.getMinY());
                        if (chunk.getBlockState(cursor.set(x, y, z)) == layer) continue;
                        place(level, cursor, layer);
                        sweptBlocks++;
                    }
                }
            }
            // From now on this arena may leave things here too: keep its zone and the chunk around it loaded.
            for (var pos : zone) for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                long key = ChunkPos.pack(pos.x() + dx, pos.z() + dz);
                if (band.touched.add(key)) level.getChunkSource().addTicketWithRadius(band.prewarm, new ChunkPos(pos.x() + dx, pos.z() + dz), 0);
            }
        }

        /** Unique among this run's arenas, for names that must not collide. */
        public int id() { return id; }

        public ServerLevel level() { return band.level; }

        /** The first air block above the floor at the arena's center. */
        public BlockPos origin() { return origin; }

        /** The bottom center of {@link #origin()}: where a player stands at the arena's center. */
        public Vec3 center() { return Vec3.atBottomCenterOf(origin); }

        /** {@link #origin()} offset by the given blocks. */
        public BlockPos pos(int dx, int dy, int dz) { return origin.offset(dx, dy, dz); }

        /** {@link #center()} offset by the given distances. */
        public Vec3 at(double dx, double dy, double dz) { return center().add(dx, dy, dz); }

        /** The arena's box in world coordinates: the floor's layer up to {@link Spec#height()} above it. */
        public BoundingBox box() {
            return new BoundingBox(origin.getX() + spec.minX(), spec.floorY(), origin.getZ() + spec.minZ(),
                    origin.getX() + spec.maxX(), spec.floorY() + spec.height(), origin.getZ() + spec.maxZ());
        }

        /** The chunks the box touches: where the fixture builds and its entities start. */
        public List<ChunkPos> chunks() { return List.copyOf(chunks); }

        /**
         * Whether every chunk of the box ticks entities. Chunks become entity ticking some ticks after they are FULL;
         * tests that spawn entities and need them to tick (or to fire {@code ENTITY_LOAD}) wait for this. The rest of
         * the ticket zone gets there on its own, a few ticks later at most; waiting for all of it would make a test's
         * tick budget pay for chunks nothing of it stands in.
         */
        public boolean entitiesTicking() {
            for (var chunk : chunks) if (!band.level.isPositionEntityTicking(chunk.getMiddleBlockPosition(origin.getY()))) return false;
            return true;
        }

        /** Sets the whole layer {@code dy} above the origin across the box ({@code -1} is the floor). */
        public void floor(int dy, BlockState state) {
            fill(new BlockPos(spec.minX(), dy, spec.minZ()), new BlockPos(spec.maxX(), dy, spec.maxZ()), state);
        }

        /**
         * Sets every block between two offsets from the origin, both included, without neighbour or shape updates;
         * blocks that already have that state are left alone. A block that needs its neighbours told is placed with
         * {@code setBlockAndUpdate} by the caller.
         */
        public void fill(BlockPos from, BlockPos to, BlockState state) {
            var level = band.level;
            var cursor = new BlockPos.MutableBlockPos();
            for (int x = Math.min(from.getX(), to.getX()); x <= Math.max(from.getX(), to.getX()); x++)
                for (int z = Math.min(from.getZ(), to.getZ()); z <= Math.max(from.getZ(), to.getZ()); z++)
                    for (int y = Math.min(from.getY(), to.getY()); y <= Math.max(from.getY(), to.getY()); y++) {
                        cursor.set(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                        if (level.getBlockState(cursor) != state) place(level, cursor, state);
                    }
        }

        /**
         * Turns layers {@code dyFrom} to {@code dyTo} above the origin back to air across the box. A fresh arena is air
         * above its floor already; this is for a test that rebuilds its own arena.
         */
        public void clear(int dyFrom, int dyTo) {
            fill(new BlockPos(spec.minX(), dyFrom, spec.minZ()), new BlockPos(spec.maxX(), dyTo, spec.maxZ()), Blocks.AIR.defaultBlockState());
        }

        /**
         * Its test ended: swept, released, and its stretch free for the next claim. A sweep only finds the entities of
         * chunks whose entities are loaded: until then the level keeps new ones hidden ({@code Visibility.HIDDEN}) and
         * shows them later. A test that ends sooner, typically one that runs in a single tick in an arena claimed before
         * its chunks were ready, leaves its stretch held and unswept until they are ({@link Band#drain()}); otherwise
         * its dropped items would appear in the next arena there and be picked up by that test's players.
         */
        private void retire() {
            if (released) return;
            released = true;
            if (band.closed) { band.active.remove(this); return; }
            if (entitiesVisible()) free();
            else band.retiring.add(this);
        }

        /** Whether every chunk of the ticket zone has its entities loaded, so that a sweep sees them all. */
        private boolean entitiesVisible() {
            for (var chunk : zone) if (!band.level.areEntitiesLoaded(chunk.pack())) return false;
            return true;
        }

        private void free() {
            band.active.remove(this);
            sweep();
            for (var chunk : zone) band.level.getChunkSource().removeTicketWithRadius(ticket, chunk, radius);
        }

        /**
         * What a fixture needs: a box given as inclusive offsets from the arena's origin, the floor's height and block,
         * the clearance kept free of every other arena's box, and whether its chunks tick.
         *
         * @param minX west edge of the box, as an offset from the origin (≤ 0)
         * @param maxX east edge (≥ 0)
         * @param minZ north edge (≤ 0)
         * @param maxZ south edge (≥ 0)
         * @param floorY world height of the floor; the origin is the block above it
         * @param height blocks of the box above the floor
         * @param ground the floor's block, laid across the box when claimed; {@code null} lays nothing
         * @param clearance blocks around the box where no other arena's box lies; between two arenas the larger of
         *        their clearances applies
         * @param entityTicking whether the arena's chunks tick entities, blocks and random ticks
         */
        public record Spec(int minX, int maxX, int minZ, int maxZ, int floorY, int height, @Nullable BlockState ground,
                           int clearance, boolean entityTicking) {
            /** With 13-block actor arenas this keeps neighbours about 25 blocks apart, center to center. */
            public static final int DEFAULT_CLEARANCE = 12;
            /** High above the test structures, which GameTest places from {@code y = 4}. */
            public static final int DEFAULT_FLOOR_Y = 149;
            public static final int DEFAULT_HEIGHT = 8;

            public Spec {
                if (minX > 0 || maxX < 0 || minZ > 0 || maxZ < 0) throw new IllegalArgumentException("The box must contain the origin");
                if (height < 1 || clearance < 0) throw new IllegalArgumentException("Height must be positive, clearance not negative");
            }

            /** A square box {@code 2 × half + 1} wide around the origin, on a smooth stone floor. */
            public static Spec square(int half) { return box(-half, half, -half, half); }

            /** A box of inclusive offsets from the origin, on a smooth stone floor. */
            public static Spec box(int minX, int maxX, int minZ, int maxZ) {
                return new Spec(minX, maxX, minZ, maxZ, DEFAULT_FLOOR_Y, DEFAULT_HEIGHT, Blocks.SMOOTH_STONE.defaultBlockState(),
                        DEFAULT_CLEARANCE, true);
            }

            public Spec floor(int floorY, @Nullable BlockState ground) {
                return new Spec(minX, maxX, minZ, maxZ, floorY, height, ground, clearance, entityTicking);
            }

            public Spec height(int height) {
                return new Spec(minX, maxX, minZ, maxZ, floorY, height, ground, clearance, entityTicking);
            }

            public Spec clearance(int clearance) {
                return new Spec(minX, maxX, minZ, maxZ, floorY, height, ground, clearance, entityTicking);
            }

            /**
             * Chunks this arena loads without ticking them: for fixtures that only read and write blocks. They may tick
             * anyway, held by a ticking neighbour's tickets or near a player.
             */
            public Spec loadedOnly() {
                return new Spec(minX, maxX, minZ, maxZ, floorY, height, ground, clearance, false);
            }
        }

        @Override public String toString() {
            return "Arena#" + id + "@" + origin.toShortString() + " in " + band.level.dimension().identifier();
        }
    }
}
