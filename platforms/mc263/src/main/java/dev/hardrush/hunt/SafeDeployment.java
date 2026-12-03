package dev.hardrush.hunt;

import dev.hardrush.core.round.MonsterRole;
import dev.hardrush.protection.ProtectionRuntime;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * A server-thread, read-only ambush search. No ticket, chunk request or terrain edit is used.
 * Each sweep tries its {@link LandingStrategy landing strategies} in order: at sea {@link SeaLanding}; on land
 * {@link WalkLanding}, then {@link BreachLanding}, then {@link NearLanding}. Vanilla walking pathfinding (no building, wooden doors open, safe
 * drops only) decides who can actually be reached within a short walk, and a score picks the best ambush among them.
 */
public final class SafeDeployment {
    public static final int MIN_HUMAN_DISTANCE = 8;
    /**
     * A near landing, on open ground too small for {@link #MIN_HUMAN_DISTANCE}, keeps this far from every human: no
     * landing without a wall in between is ever closer.
     */
    public static final int NEAR_HUMAN_DISTANCE = 5;
    /** A retrack only moves a hunter whose new landing is at least this much closer to the quarry, in blocks. */
    public static final double RETRACK_GAIN = 1;
    /** Near landings are looked for in the columns this far (horizontally) around the quarry, the farthest few judged. */
    static final int NEAR_RADIUS = 8, NEAR_CANDIDATES = 12;
    /** A near landing stands on the quarry's own level: at most this many blocks above or below its feet. */
    static final int NEAR_RISE = 4;
    public static final int MAX_PATH = 24;
    public static final int IDEAL_PATH = 14;
    /** Vanilla skeleton bow range ({@code RangedBowAttackGoal(..., 15.0F)}). */
    public static final int SKELETON_SIGHT = 15;
    public static final int FALLBACK_RADIUS = 32;
    /** Partial paths may wander this far while looking for the closest reachable spot. */
    public static final int FALLBACK_PATH = 40;
    /** Blocks per second; a walking human (about 4.3) already counts as travelling. */
    public static final double MOVING_SPEED = 4.0;
    public static final long FALLBACK_AFTER_NANOS = 5_000_000_000L;
    public static final long DEPLOY_WAIT_NANOS = 60_000_000_000L;
    public static final long RETRACK_WAIT_NANOS = 10_000_000_000L;
    public static final long SWEEP_INTERVAL_NANOS = 2_000_000_000L;
    public static final long TICK_BUDGET_NANOS = 2_000_000L;
    public static final int PATHS_PER_TICK = 4;
    public static final int MAX_VISITED_NODES = 768;
    static final int TRAIL_CANDIDATES = 12, AHEAD_COLUMNS = 8, RING_COLUMNS = 16, OUTER_COLUMNS = 8, FLOORS_PER_COLUMN = 2;
    /** At sea a drowned may only rise from the water this close; it cannot walk, so there is no path to check. */
    public static final int SEA_RADIUS = 20;
    /**
     * Ahead of a cruising quarry a drowned rises at most this far off, and no nearer than {@link #SEA_AHEAD_NEAR}: the
     * boat keeps going between the search and the departure.
     */
    public static final int SEA_AHEAD_RADIUS = 32, SEA_AHEAD_NEAR = 16;
    /** Seconds of the quarry's cruise ahead of it that the drowned rises at, nearest to farthest. */
    static final double SEA_AHEAD_FROM = 2, SEA_AHEAD_TO = 3.5;
    static final int SEA_AHEAD_COLUMNS = 8;
    /** A quarry this far over every spot a walk could land on is up where only a skeleton's arrows reach it. */
    static final double ELEVATED_DROP = 5;
    /** Blocks per second over five seconds: swimming, fishing, drifting or the odd nudge, not rowing. */
    public static final double DRIFTING_SPEED = 2.0;
    /** Water that must cover the head, so the drowned lurks unseen like a native one. */
    public static final int SEA_COVER = 2;
    static final int SEA_COLUMNS = 24;
    /** One sweep never queues more pathfinding than this; earlier sources (trail, ahead, inner ring) win. */
    public static final int MAX_CANDIDATES = 48;
    /** A breach lies this far from the quarry (stance floor to feet), and at least the near one from every human. */
    public static final double BREACH_NEAR = 2, BREACH_FAR = 10;
    /** Open air behind a wall keeps this far from the quarry and from every human instead. */
    public static final double BREACH_OPEN_NEAR = 4;
    /** The distance a breach beside a wall, or above a ceiling, scores best at. */
    static final double BREACH_IDEAL_BESIDE = 4, BREACH_IDEAL_ABOVE = 3;
    /** A breach's exit lies at most this many steps into the quarry's space. */
    public static final int BREACH_STEPS = 12;
    /** Humans farther than this from an open-air breach cannot give it away. */
    public static final double SIGHT_RANGE = 32;
    /** How far the quarry's own space is explored for walls, in blocks and in cells; how many breaches get a sight check. */
    static final int BREACH_RADIUS = 11, BREACH_VISITS = 1024, BREACH_CANDIDATES = 12;
    static final double EPSILON = 1.0E-7;
    private static final Set<ResourceKey<Structure>> LAIRS = Set.of(BuiltinStructures.FORTRESS, BuiltinStructures.BASTION_REMNANT,
            BuiltinStructures.WOODLAND_MANSION, BuiltinStructures.MINESHAFT, BuiltinStructures.MINESHAFT_MESA,
            BuiltinStructures.DESERT_PYRAMID, BuiltinStructures.ANCIENT_CITY, BuiltinStructures.STRONGHOLD,
            BuiltinStructures.TRIAL_CHAMBERS);

    public enum Status { PENDING, FOUND, FAILED }
    /**
     * What kind of landing a search found. {@code WALK}: walking reaches the quarry. {@code FALLBACK}: the closest spot
     * walking could reach, after five seconds. {@code SEA}: under water, where a zombie rises as a drowned.
     * {@code BURROW}: inside a pocket of ground one dig away from the quarry, hollowed out only at departure
     * ({@link HuntBurrows#carve}). {@code BREACH}: in the open air one dig away, behind a wall or on a roof.
     * {@code NEAR}: on open ground within walking reach but only {@link #NEAR_HUMAN_DISTANCE} from every human, when
     * nothing else turned up.
     */
    public enum Landing { WALK, NEAR, FALLBACK, SEA, BURROW, BREACH }
    /**
     * {@code landing} is {@code null} until something is found. {@code position} is the landing's feet (a burrow's
     * floor). For a burrow or breach, {@code above}: through the quarry's ceiling rather than a wall beside it;
     * {@code crawlway}: into a passage one block high. Both are {@code false} for every other landing.
     */
    public record Result(Status status, Vec3 position, int candidates, Landing landing, boolean above, boolean crawlway) {
        public boolean fallback() { return landing == Landing.FALLBACK; }
        public boolean submerged() { return landing == Landing.SEA; }
        /** A pocket to hollow out at departure, announced by silverfish, where companions do not follow. */
        public boolean burrowed() { return landing == Landing.BURROW; }
        /** Open air one dig from the quarry: no carving, the species' call, companions as usual. */
        public boolean breached() { return landing == Landing.BREACH; }
    }

    /**
     * Everything the search may know about its quarry: where it stands and looks, how it moves and where it walked;
     * whether it is out at sea and how fast it has been travelling over the last five seconds; which way it is
     * tunnelling, and whether it lies prone on dry land ({@code crawling}).
     */
    public record Quarry(Vec3 position, Vec3 eye, float yaw, Vec3 velocity, List<Vec3> trail, boolean atSea, Vec3 cruise, Vec3 digging,
                         boolean crawling) {
        public Quarry {
            Objects.requireNonNull(position); Objects.requireNonNull(eye); Objects.requireNonNull(velocity);
            Objects.requireNonNull(cruise); Objects.requireNonNull(digging);
            trail = List.copyOf(trail);
        }
        public Quarry(Vec3 position, Vec3 eye, float yaw, Vec3 velocity, List<Vec3> trail, boolean atSea, Vec3 cruise, Vec3 digging) {
            this(position, eye, yaw, velocity, trail, atSea, cruise, digging, false);
        }
        public Quarry(Vec3 position, Vec3 eye, float yaw, Vec3 velocity, List<Vec3> trail, boolean atSea, Vec3 cruise) {
            this(position, eye, yaw, velocity, trail, atSea, cruise, Vec3.ZERO);
        }
        public Quarry(Vec3 position, Vec3 eye, float yaw, Vec3 velocity, List<Vec3> trail) {
            this(position, eye, yaw, velocity, trail, false, velocity);
        }
        public static Quarry of(ServerPlayer player) {
            return new Quarry(player.position(), player.getEyePosition(), player.getYRot(),
                    HuntTrails.velocity(player), HuntTrails.trail(player), SafeDeployment.atSea(player), HuntTrails.velocity(player, 5),
                    HuntTrails.digging(player), player.getPose() == Pose.SWIMMING && !player.isInWater());
        }
        /** The way it is tunnelling (its last few seconds of mining), else the way it faces; horizontal and unit length. */
        public Vec3 heading() {
            if (digging.horizontalDistanceSqr() > EPSILON) return digging.multiply(1, 0, 1).normalize();
            double radians = Math.toRadians(yaw);
            return new Vec3(-Math.sin(radians), 0, Math.cos(radians));
        }
        /** A still body without footprints, facing south. */
        public static Quarry standing(Vec3 position) {
            return new Quarry(position, position.add(0, 1.62, 0), 0, Vec3.ZERO, List.of());
        }
        /** Afloat or swimming, facing south, travelling at {@code cruise}. */
        public static Quarry afloat(Vec3 position, Vec3 cruise) {
            return new Quarry(position, position.add(0, 1.62, 0), 0, cruise, List.of(), true, cruise);
        }
        public boolean moving() { return velocity.horizontalDistance() >= MOVING_SPEED; }
        /** Slow enough at sea that a drowned rising from the water can still close in. */
        public boolean drifting() { return cruise.horizontalDistance() <= DRIFTING_SPEED; }
        /** {@link #drifting()} of a live player, read from its footprints alone, without building the whole quarry. */
        public static boolean drifting(ServerPlayer player) { return HuntTrails.velocity(player, 5).horizontalDistance() <= DRIFTING_SPEED; }
    }

    /** Not {@linkplain #grounded on the ground}, and in the water or aboard something floating on it. Wading on a riverbed is land. */
    public static boolean atSea(ServerPlayer player) {
        if (grounded(player)) return false;
        if (player.isInWater()) return true;
        if (!player.isPassenger()) return false;
        var below = BlockPos.containing(player.getRootVehicle().position());
        return player.level().getFluidState(below).is(FluidTags.WATER) || player.level().getFluidState(below.below()).is(FluidTags.WATER);
    }

    /**
     * On solid ground: its own feet, or whatever carries it (the bottom of a stack of vehicles). A passenger's own
     * {@code onGround} tells nothing: vanilla clears it on every tick it rides ({@code Player.tick}), and the server
     * never moves a passenger itself ({@code ServerGamePacketListenerImpl.handlePlayerPositionChange} only turns it).
     * What carries it is kept current: by the server's own ticks, or, steered by a player, by that client's vehicle
     * moves ({@code handleMoveVehicle}). A boat is on the ground beached, on ice or run aground in ankle-deep water, and
     * off it afloat. A minecart on rails counts as well: vanilla slides it along the track without ever pressing it
     * down, so its own flag is off there.
     */
    public static boolean grounded(ServerPlayer player) {
        var carrier = player.getRootVehicle();
        return carrier.onGround() || carrier instanceof AbstractMinecart cart && cart.isOnRails();
    }

    private SafeDeployment() {}

    /**
     * Times the search, paces its sweeps and drives each sweep's strategies in order. A sweep's first strategy begins
     * in the sweep's first tick; every later one begins in a tick of its own, after the one before it completed, and is
     * judged from the next tick on. A later strategy only runs when the earlier ones of its sweep found nothing. A walk,
     * sea, breach or near landing is taken the moment its strategy completes; only the far fallback waits until the
     * search is five seconds old.
     */
    public static final class Search {
        private final ServerLevel level;
        private final ServerPlayer player;
        private final MonsterRole kind;
        private final RandomGenerator random;
        private final LongSupplier clock;
        private final long started, wait;
        private final Sweep.Walker walker;
        private final SeaLanding sea;
        private final WalkLanding walk;
        private final BreachLanding breach;
        private final NearLanding near;
        private Quarry quarry;
        private List<Vec3> humans;
        private Status status = Status.PENDING;
        private Candidate found;
        private LandingStrategy foundBy;
        private int candidates;
        /** The sweep in progress, or {@code null} between sweeps. */
        private Sweep sweep;
        private List<LandingStrategy> stages;
        private int stage;
        private boolean begun;
        private long sweepStarted, nextSweep;
        /** This sweep's landing to take at once, from the stage that found it. */
        private Candidate best;
        private LandingStrategy bestBy;
        /** This sweep's closest walkable spot, and the latest sweep's one that answers at five seconds. */
        private Candidate closest, lastClosest;
        private boolean elevated;
        /**
         * Whether the latest completed land sweep's walk found a landing; the search's first sweep counts as if the one
         * before it had. A near landing is only tried once two sweeps in a row walked nowhere: the walk's columns are
         * drawn at random, and one unlucky draw in a cave must not settle for five blocks.
         */
        private boolean walkedLastSweep = true;

        public Search(ServerLevel level, ServerPlayer player, MonsterRole kind, Quarry quarry, List<Vec3> humans,
                      RandomGenerator random, LongSupplier clock) {
            this(level, player, kind, quarry, humans, random, clock, clock.getAsLong(), DEPLOY_WAIT_NANOS);
        }
        /** Re-searching the SAME target life (another dimension, a revoked point) inherits the original start and wait. */
        public Search(ServerLevel level, ServerPlayer player, MonsterRole kind, Quarry quarry, List<Vec3> humans,
                      RandomGenerator random, LongSupplier clock, long startedNanos, long waitNanos) {
            if (waitNanos <= 0) throw new IllegalArgumentException("等待时长必须为正");
            this.level = Objects.requireNonNull(level);
            this.player = Objects.requireNonNull(player);
            this.kind = Objects.requireNonNull(kind);
            this.quarry = Objects.requireNonNull(quarry);
            this.humans = List.copyOf(humans);
            this.random = Objects.requireNonNull(random);
            this.clock = Objects.requireNonNull(clock);
            started = startedNanos;
            wait = waitNanos;
            walker = new Sweep.Walker(level, kind);
            sea = new SeaLanding(level, player);
            walk = new WalkLanding(level, player);
            breach = new BreachLanding(level, player);
            near = new NearLanding(level, player);
        }
        public Result result() {
            return found == null ? new Result(status, null, candidates, null, false, false)
                    : new Result(status, found.point, candidates, found.landing, found.above, found.crawlway);
        }
        public long started() { return started; }
        /**
         * The latest completed sweep on land found no landing at all, while every spot its walk admitted lay five blocks
         * or more under the quarry's feet (and there was at least one): the quarry is up where only arrows reach.
         * Unchanged while a sweep is under way and after a landing is found.
         */
        public boolean elevated() { return elevated; }
        public ServerLevel level() { return level; }
        public Result tick() { return tick(quarry, humans); }

        /** Call once per server tick with the live quarry and all active humans in this dimension. */
        public Result tick(Quarry currentQuarry, List<Vec3> currentHumans) {
            quarry = Objects.requireNonNull(currentQuarry);
            humans = List.copyOf(currentHumans);
            if (sweep != null) sweep.humans(humans);
            if (status != Status.PENDING) return result();
            long tickStarted = clock.getAsLong();
            if (tickStarted - started >= wait) { status = Status.FAILED; return result(); }
            // The previous sweep's closest spot answers at exactly five seconds, without another full sweep.
            if (tickStarted - started >= FALLBACK_AFTER_NANOS && lastClosest != null && !quarry.atSea()) {
                if (walk.revalidate(lastClosest, quarry.position(), humans)) return found(lastClosest, walk);
                lastClosest = null;
            }
            if (sweep == null) {
                if (tickStarted - nextSweep < 0) return result();
                begin(tickStarted);
            }
            var strategy = stages.get(stage);
            if (!begun) {
                begun = true;
                strategy.begin(sweep);
                if (stage > 0) return result();
            }
            if (!strategy.step(sweep, tickStarted)) return result();
            return completed(strategy);
        }

        /** Re-read the player's current body, terrain and live humans immediately before teleport. */
        public boolean revalidate(Vec3 currentTarget, List<Vec3> currentHumans) {
            if (status != Status.FOUND) return false;
            return foundBy.revalidate(found, currentTarget, currentHumans);
        }
        public boolean revalidate() { return revalidate(quarry.position(), humans); }

        /**
         * Whether moving a hunter already out in the world to the found landing brings it any closer: always from another
         * dimension, or when the landing is at least {@link #RETRACK_GAIN} closer to {@code target}. Otherwise only when
         * the landing is one walking reaches the quarry from ({@code WALK} or {@code NEAR}) while the hunter, where it
         * stands, does not reach it the way a walk landing is judged ({@link WalkLanding#reach}: a walk within
         * {@link #MAX_PATH} blocks, or for a skeleton a clear shot within bow range): nearer in a straight line, but with
         * rock in between. A hunter that cannot be walked from at all (no room for its body, no floor) does not reach it.
         * The walk and the shot are judged against this search's latest quarry, with its own pathfinding agent, once.
         */
        public boolean improves(ServerLevel hunterLevel, Vec3 hunter, Vec3 target) {
            if (status != Status.FOUND || hunterLevel != level) return true;
            if (hunter.distanceTo(target) > found.point.distanceTo(target) + RETRACK_GAIN) return true;
            if (found.landing != Landing.WALK && found.landing != Landing.NEAR) return false;
            return !reaches(hunter);
        }

        private boolean reaches(Vec3 hunter) {
            var here = new Sweep(level, player, kind, quarry, humans, random, clock, walker, () -> {}, true);
            // Vanilla starts the walk from the body's own cell (WalkNodeEvaluator.getStart), so that cell and the one
            // above must be open and the one below solid; otherwise this hunter cannot be walked from at all.
            var body = BlockPos.containing(hunter.x, hunter.y + .5, hunter.z);
            if (!Sweep.empty(here.region, body) || !Sweep.empty(here.region, body.above()) || Sweep.empty(here.region, body.below())) return false;
            return Double.isFinite(WalkLanding.reach(here, hunter, here.path(hunter)));
        }

        /** Facing the quarry, so the monster knows which way to go the moment it lands. */
        public float yaw(Vec3 target) {
            var point = found == null ? target : found.point;
            return facing(point, target);
        }

        private Result found(Candidate candidate, LandingStrategy by) {
            found = candidate; foundBy = by; status = Status.FOUND; sweep = null; return result();
        }

        private void begin(long now) {
            sweepStarted = now; best = null; bestBy = null; closest = null;
            sweep = new Sweep(level, player, kind, quarry, humans, random, clock, walker, () -> candidates++, walkedLastSweep);
            stages = sweep.quarry.atSea() ? List.of(sea) : List.of(walk, breach, near);
            stage = 0; begun = false;
        }

        /** The current stage judged its last candidate: take its landing, or move on to the next stage that applies. */
        private Result completed(LandingStrategy strategy) {
            if (strategy.best() != null) { best = strategy.best(); bestBy = strategy; }
            if (strategy == walk) closest = walk.closest();
            if (best == null) {
                while (++stage < stages.size()) {
                    if (stages.get(stage).applies(sweep)) { begun = false; return result(); }
                }
            }
            return finish(clock.getAsLong());
        }

        private Result finish(long now) {
            if (stages.contains(walk)) { elevated = best == null && walk.below(); walkedLastSweep = walk.best() != null; }
            sweep = null;
            if (best != null) return found(best, bestBy);
            if (closest != null) lastClosest = closest;
            if (now - started >= FALLBACK_AFTER_NANOS && closest != null) return found(closest, walk);
            nextSweep = Math.max(now, sweepStarted + SWEEP_INTERVAL_NANOS);
            return result();
        }
    }

    static double length(Path path) {
        double length = 0;
        for (int i = 1; i < path.getNodeCount(); i++) length += path.getNode(i - 1).distanceTo(path.getNode(i));
        return length;
    }

    static float facing(Vec3 from, Vec3 to) {
        return (float) (Mth.atan2(to.z - from.z, to.x - from.x) * Mth.RAD_TO_DEG) - 90;
    }

    /** The block the quarry stands on, even mid-jump. */
    static BlockPos ground(PathNavigationRegion region, Vec3 position) {
        var pos = BlockPos.containing(position);
        for (int i = 0; i < 3 && region.getBlockState(pos.below()).getCollisionShape(region, pos.below()).isEmpty(); i++)
            pos = pos.below();
        return pos;
    }

    /** The listed structure the quarry is inside, read only from already loaded chunks. */
    static StructureStart lair(ServerLevel level, BlockPos pos) {
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return null;
        var registry = level.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        for (var entry : chunk.getAllReferences().entrySet()) {
            var key = registry.getResourceKey(entry.getKey());
            if (key.isEmpty() || !LAIRS.contains(key.get())) continue;
            for (long reference : entry.getValue()) {
                var owner = level.getChunkSource().getChunkNow(net.minecraft.world.level.ChunkPos.getX(reference),
                        net.minecraft.world.level.ChunkPos.getZ(reference));
                var start = owner == null ? null : owner.getStartForStructure(entry.getKey());
                if (start != null && start.isValid()
                        && start.getPieces().stream().anyMatch(piece -> piece.getBoundingBox().isInside(pos))) return start;
            }
        }
        return null;
    }

    /** Within {@code radius} of the quarry, not under a ceiling it is beneath, and at least {@code nearest} from every human. */
    static boolean allowed(ServerLevel level, Vec3 point, Vec3 target, List<Vec3> humans, double radius, double nearest) {
        if (point.distanceToSqr(target) > radius * radius || ProtectionRuntime.protectedLevel(level)) return false;
        // Above a ceiling (the Nether bedrock roof) only when the quarry is up there too.
        int ceiling = level.getMinY() + level.dimensionType().logicalHeight();
        if (target.y < ceiling && point.y >= ceiling) return false;
        for (var human : humans) if (point.distanceToSqr(human) < nearest * nearest) return false;
        return true;
    }

    /** Terrain admission only: vanilla ground semantics, relaxed to other physically supported floors.
     * Uses the real player's current body, never the visual monster's larger spawn box. */
    public static boolean canDeployAt(ServerLevel level, ServerPlayer player, Vec3 point) {
        // The actual body, but never shorter than standing: a crouching hunter must be able to stand up there.
        var actual = player.getBoundingBox().move(point.subtract(player.position()));
        double standing = player.getDimensions(net.minecraft.world.entity.Pose.STANDING).height();
        var body = actual.setMaxY(Math.max(actual.maxY, actual.minY + standing)).deflate(EPSILON);
        var support = body.expandTowards(0, -1, 0);
        // Guard every column the body/support queries can read; never load a missing chunk.
        if (!loaded(level, support) || !level.getWorldBorder().isWithinBounds(BlockPos.containing(point))
                || !level.noBlockCollision(player, body) || !level.noEntityCollision(player, body)) return false;
        var below = BlockPos.containing(point).below();
        var floor = level.getBlockState(below);
        boolean vanillaGround = floor.isValidSpawn(level, below, EntityTypes.PLAYER);
        // Non-spawnable floors (e.g. glass, leaves, slabs) are also usable when the real body
        // has collision support. Do not add block blacklists to vanilla-legal ground.
        if (!vanillaGround && (EntityTypes.PLAYER.isBlockDangerous(floor) || !floor.getFluidState().isEmpty())) return false;
        if (level.noBlockCollision(player, body.move(0, -1, 0))) return false;
        for (var pos : BlockPos.betweenClosed(Mth.floor(body.minX), Mth.floor(body.minY), Mth.floor(body.minZ),
                Mth.floor(body.maxX), Mth.floor(body.maxY), Mth.floor(body.maxZ))) {
            var state = level.getBlockState(pos);
            if (!state.getFluidState().isEmpty() || EntityTypes.PLAYER.isBlockDangerous(state)) return false;
        }
        // The short settling distance onto a slab must not carry the body through lava.
        for (var pos : BlockPos.betweenClosed(Mth.floor(support.minX), Mth.floor(support.minY), Mth.floor(support.minZ),
                Mth.floor(support.maxX), Mth.floor(support.maxY), Mth.floor(support.maxZ))) {
            if (level.getFluidState(pos).is(FluidTags.LAVA)) return false;
        }
        return true;
    }

    /** A standing body wholly under water with {@link #SEA_COVER} more blocks of water overhead; no solid or entity in the way. */
    public static boolean canSubmergeAt(ServerLevel level, ServerPlayer player, Vec3 point) {
        double standing = player.getDimensions(net.minecraft.world.entity.Pose.STANDING).height();
        var body = new AABB(point.x - .3, point.y, point.z - .3, point.x + .3, point.y + standing, point.z + .3).deflate(EPSILON);
        var covered = body.setMaxY(Math.floor(body.maxY) + SEA_COVER + .5);
        if (!loaded(level, covered) || !level.getWorldBorder().isWithinBounds(BlockPos.containing(point))
                || !level.noBlockCollision(player, body) || !level.noEntityCollision(player, body)) return false;
        for (var pos : BlockPos.betweenClosed(Mth.floor(covered.minX), Mth.floor(covered.minY), Mth.floor(covered.minZ),
                Mth.floor(covered.maxX), Mth.floor(covered.maxY), Mth.floor(covered.maxZ)))
            if (!level.getFluidState(pos).is(FluidTags.WATER)) return false;
        return true;
    }

    static boolean loaded(ServerLevel level, AABB box) {
        if (box.minY < level.getMinY() || box.maxY > level.getMaxY()) return false;
        for (int x = Mth.floor(box.minX) >> 4; x <= Mth.floor(box.maxX) >> 4; x++)
            for (int z = Mth.floor(box.minZ) >> 4; z <= Mth.floor(box.maxZ) >> 4; z++)
                if (level.getChunkSource().getChunkNow(x, z) == null) return false;
        return true;
    }
}
