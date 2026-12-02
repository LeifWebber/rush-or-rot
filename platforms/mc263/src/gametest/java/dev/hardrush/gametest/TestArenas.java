package dev.hardrush.gametest;

import com.mojang.logging.LogUtils;
import dev.hardrush.gametest.mixin.GameTestRunnerAccessor;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Empty, already loaded ground for fixtures that need a place of their own in the GameTest world.
 *
 * <p>Fixtures used to pick distant spots themselves and load them on the server thread: {@code setChunkForced}
 * waits for the chunk to be FULL, and a {@code setBlock} into an unloaded chunk loads it the same way. With chunk
 * generation behind those calls the server thread spent most of a baseline run waiting (issue #127). Here every
 * arena of a level is laid along one band, {@link #BAND_START_X} onwards on {@code z = 0}, at a cursor that only
 * moves forward, and the band keeps the chunks ahead of its cursor loaded in advance. A batch of tests starts only
 * once that advance stretch is loaded ({@code GameTestRunnerArenaGateMixin}), so its fixtures find their chunks
 * ready instead of generating them while the whole server waits.
 *
 * <p>Only the GameTest server's own overworld, nether and end take arenas. The test world is
 * {@code FLAT_ALL_DIMENSIONS}: ground at {@code y = 3} and air above in all three, no structures and no animals, so a
 * fresh arena is air above its floor and nothing needs clearing. Each run starts from a new world directory and the
 * cursor never goes back, so no arena ever finds another's leftovers.
 *
 * <p>An arena is released, its tickets removed, when the test that claimed it ends ({@link TestTeardown}).
 */
public final class TestArenas implements ModInitializer {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** Far from the fixtures that still place themselves (x ≤ about 30 000) and from the origin. */
    public static final int BAND_START_X = 1_000_000;
    public static final int BAND_Z = 0;
    /**
     * How far ahead of the overworld cursor chunks are loaded in advance, in blocks. A full baseline run lays roughly
     * 5 000 blocks of arenas in the overworld, a batch at most about 3 000. Loading a whole batch's worth in advance
     * held batches back for longer than it saved on a 4-core machine (gate waits of 14 s per baseline at 4 096, 4 s at
     * 1 024, with 36 chunks left to load on the spot): advance chunks generate no faster than the ones a fixture would
     * have waited for, and the stretch left ahead at the end of the run is generated for nothing. Tune from the
     * {@code TestArenas:} summary line.
     */
    static final int OVERWORLD_AHEAD = 1024;
    /** The nether and end take a few arenas each; their bands load in advance from the start too, just less. */
    static final int OTHER_AHEAD = 512;
    /**
     * Chunk rows ({@code z}) loaded in advance: blocks -80 to 79. An arena's tickets cover its box plus clearance, and a
     * ticking arena's radius-2 tickets keep two more chunks FULL around that. An actor (±6 plus 12 clearance) and a
     * skill fixture (±8 plus 32) stay within rows -3 to 2, plus 2: -5 to 4; the secluded actor (±6 plus 36) too.
     */
    static final int PREWARM_MIN_CHUNK_Z = -5, PREWARM_MAX_CHUNK_Z = 4;
    /** Chunks around an arena's ticket zone that its radius-2 tickets keep FULL; advance loading keeps them too. */
    private static final int HALO = 2;
    /** Longest a batch is held back for the advance stretch; past it the batch starts on whatever is ready. */
    static final long GATE_LIMIT_NANOS = TimeUnit.SECONDS.toNanos(30);
    /** Place blocks the way GameTest places structures: no neighbour or shape updates, no side effects. */
    private static final int PLACE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ALL_SIDEEFFECTS;

    private static final Map<ResourceKey<Level>, Band> BANDS = new LinkedHashMap<>();
    private static int claims, unreadyChunks, prewarmChunks;
    private static int deferredBatches, gateTimeouts;
    private static long gateWaitNanos;
    private static @Nullable Deferred deferred;

    /** A batch held back by the gate, retried at the end of every server tick. */
    private record Deferred(GameTestRunner runner, int batchIndex, long since) {}

    @Override public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (server instanceof GameTestServer) for (var dimension : List.of(Level.OVERWORLD, Level.NETHER, Level.END)) band(server.getLevel(dimension));
        });
        ServerTickEvents.END_SERVER_TICK.register(TestArenas::retryDeferredBatch);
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
        int minX = band.lastMaxX + Math.max(band.lastClearance, spec.clearance()) + 1;
        int originX = minX - spec.minX();
        var arena = new Arena(band, ++claims, new BlockPos(originX, spec.floorY() + 1, BAND_Z), spec);
        band.lastMaxX = originX + spec.maxX();
        band.lastClearance = spec.clearance();
        arena.acquire();
        band.retireBehindCursor();
        band.extendAhead();
        for (var chunk : arena.chunks) if (level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null) unreadyChunks++;
        TestTeardown.atEnd(test, arena::close);
        if (spec.ground() != null) arena.floor(-1, spec.ground());
        return arena;
    }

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
        for (var band : BANDS.values()) ready &= band.prewarmed();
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
            bands.add(band.level.dimension().identifier().getPath() + "=+" + (band.lastMaxX + 1 - BAND_START_X));
            band.closed = true;
        }
        var waiting = deferred;
        if (waiting != null) gateWaitNanos += System.nanoTime() - waiting.since();
        LOGGER.info("TestArenas: claims={} unready_chunks={} prewarm_chunks={} deferred_batches={} gate_wait_ms={} gate_timeouts={} {}",
                claims, unreadyChunks, prewarmChunks, deferredBatches, TimeUnit.NANOSECONDS.toMillis(gateWaitNanos), gateTimeouts, bands);
        BANDS.clear();
        claims = unreadyChunks = prewarmChunks = deferredBatches = gateTimeouts = 0;
        gateWaitNanos = 0;
        deferred = null;
    }

    /** One level's row of arenas and the stretch ahead of it that is loaded in advance. */
    private static final class Band {
        final ServerLevel level;
        final int ahead;
        /** Loaded only, never ticked; one shared instance, since each chunk holds at most one. */
        final TicketType prewarm = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING);
        /** Advance chunks not yet seen FULL. */
        final LongOpenHashSet pending = new LongOpenHashSet();
        /** The last arena's east edge and clearance; the next arena keeps the larger clearance from it. */
        int lastMaxX = BAND_START_X - 1, lastClearance;
        /** Chunk columns holding the advance ticket, inclusive; empty while {@code low > high}. */
        int lowChunkX = (BAND_START_X >> 4) - HALO, highChunkX = lowChunkX - 1;
        boolean closed;

        Band(ServerLevel level, int ahead) { this.level = level; this.ahead = ahead; }

        void extendAhead() {
            int target = (lastMaxX + 1 + ahead) >> 4;
            for (int x = highChunkX + 1; x <= target; x++) for (int z = PREWARM_MIN_CHUNK_Z; z <= PREWARM_MAX_CHUNK_Z; z++) {
                level.getChunkSource().addTicketWithRadius(prewarm, new ChunkPos(x, z), 0);
                pending.add(ChunkPos.pack(x, z));
                prewarmChunks++;
            }
            highChunkX = Math.max(highChunkX, target);
        }

        /**
         * Drops the advance ticket west of anything a later arena can reach. A later arena's box starts beyond
         * {@link #lastMaxX} plus clearance, so its ticket zone starts beyond {@code lastMaxX} and its FULL halo
         * {@link #HALO} chunks before that. Chunks an arena took over keep that arena's own tickets.
         */
        void retireBehindCursor() {
            int keep = ((lastMaxX + 1) >> 4) - HALO;
            for (int x = lowChunkX; x < keep && x <= highChunkX; x++) for (int z = PREWARM_MIN_CHUNK_Z; z <= PREWARM_MAX_CHUNK_Z; z++) {
                level.getChunkSource().removeTicketWithRadius(prewarm, new ChunkPos(x, z), 0);
                pending.remove(ChunkPos.pack(x, z));
            }
            lowChunkX = Math.max(lowChunkX, keep);
        }

        /** Whether every advance chunk is FULL. Must run on the server thread, like {@code getChunkNow}. */
        boolean prewarmed() {
            var chunks = level.getChunkSource();
            pending.removeIf((long key) -> chunks.getChunkNow(ChunkPos.getX(key), ChunkPos.getZ(key)) != null);
            return pending.isEmpty();
        }
    }

    /**
     * A fixture's own stretch of a band. Its box is the space the fixture builds in; its ticket zone, the box widened by
     * its clearance, is held loaded (and ticking, unless {@link Spec#loadedOnly()}) for as long as the arena lives,
     * so entities that stray off the floor keep ticking. No other arena's box reaches into that zone.
     *
     * <p>Positions are offsets from {@link #origin()}, the first air block above the floor at the arena's center.
     */
    public static final class Arena implements AutoCloseable {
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

        /** Every chunk the arena holds: its box widened by its clearance. */
        public List<ChunkPos> chunks() { return List.copyOf(zone); }

        /**
         * Whether every chunk the arena holds ticks entities. Chunks become entity ticking some ticks after they are
         * FULL; tests that spawn entities and need them to tick (or to fire {@code ENTITY_LOAD}) wait for this.
         */
        public boolean entitiesTicking() {
            for (var chunk : zone) if (!band.level.isPositionEntityTicking(chunk.getMiddleBlockPosition(origin.getY()))) return false;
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
                        if (level.getBlockState(cursor) != state) level.setBlock(cursor, state, PLACE_FLAGS);
                    }
        }

        /**
         * Turns layers {@code dyFrom} to {@code dyTo} above the origin back to air across the box. A fresh arena is air
         * above its floor already; this is for a test that rebuilds its own arena.
         */
        public void clear(int dyFrom, int dyTo) {
            fill(new BlockPos(spec.minX(), dyFrom, spec.minZ()), new BlockPos(spec.maxX(), dyTo, spec.maxZ()), Blocks.AIR.defaultBlockState());
        }

        /** Releases the arena's chunks now rather than when its test ends. Releasing twice does nothing. */
        @Override public void close() {
            if (released) return;
            released = true;
            if (band.closed) return;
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

            /** Chunks loaded but never ticked: for fixtures that only read and write blocks. */
            public Spec loadedOnly() {
                return new Spec(minX, maxX, minZ, maxZ, floorY, height, ground, clearance, false);
            }
        }

        @Override public String toString() {
            return "Arena#" + id + "@" + origin.toShortString() + " in " + band.level.dimension().identifier();
        }
    }
}
