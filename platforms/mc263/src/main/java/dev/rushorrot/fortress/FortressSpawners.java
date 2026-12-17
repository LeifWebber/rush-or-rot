package dev.rushorrot.fortress;

import dev.rushorrot.combat.MonsterCombatRuntime;
import dev.rushorrot.core.round.NetherFortresses;
import dev.rushorrot.core.round.RoundSnapshot;
import dev.rushorrot.core.round.StructurePlace;
import dev.rushorrot.fortress.mixin.BaseSpawnerAccessor;
import dev.rushorrot.fortress.mixin.StructurePieceInvoker;
import dev.rushorrot.monster.MonsterRoles;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;
import net.minecraft.world.phys.Vec3;

/**
 * The blaze spawners of the round's nether fortresses (docs/plan/命运图腾与下界要塞.md §3, §5 搜索、有笼判定、怪物拆笼保护):
 * keeps every spawner removed from the round's nether, answers 命运图腾's search through a {@link FortressIndex} of the
 * nether, and spares a fortress's spawners from what a monster player sets off.
 *
 * <p><b>Removals.</b> Every block change of a loaded level ends in {@code ServerLevel.updatePOIOnBlockStateChange}
 * ({@link #blockChanged}), and so does world generation's on its worker threads, which is left out; a spawner replaced
 * by anything else in a round's nether is reported to the round ({@link Access#report}) on the next tick, and again
 * every tick until the round's committed record holds it (an event queued can still be dropped by a refused write or a
 * recovery); a round's end or a stop drops what is still unreported. This holds from the moment the round's worlds exist, whether anyone searches or not.
 * Until a removal commits it is remembered here, so a search sees it at once.
 *
 * <p><b>Reading the nether.</b> The index reads a candidate's structure start ({@link LevelReader}): from the chunk itself
 * when it is fully loaded, else by holding a {@link #READING} ticket at the level of {@link ChunkStatus#STRUCTURE_STARTS}
 * on it and scheduling that status on its holder, as {@code ServerChunkCache.getChunkFutureMainThread} does without the
 * blocking wait; the result is polled on the server thread and the ticket let go. The start read is the chunk's own
 * (from disk, or generated and saved with the chunk), the one the fortress is later built from.
 *
 * <p><b>Monsters.</b> A spawner in a piece of a fortress of the round's nether ({@link #spared}) survives an explosion a
 * monster player set off ({@link #spareFromMonsters}), its creeper body's included; everything else in the blast goes
 * as usual, and humans' blasts and digging are untouched. A monster's own hands cannot dig any spawner
 * ({@code MonsterDiggable} refuses block entities) nor turn one with an egg ({@code MonsterCompanions.landingOn}).
 */
public final class FortressSpawners {
    /** What the spawners read from, and report to, the round runtime. */
    public interface Access {
        /** The round whose nether {@code level} is, if it is a round's nether: the round its worlds were made for. */
        Optional<UUID> netherRound(ServerLevel level);

        /** The committed round ({@code RoundSession.snapshot()}), whose broken spawners are recorded. */
        Optional<RoundSnapshot> snapshot();

        /**
         * {@code RoundSession.spawnerBroken}: true once nothing is left to report; false while the round takes no event,
         * and the removal is reported again next tick.
         */
        boolean report(UUID roundId, StructurePlace place);
    }

    /**
     * The round {@code level} is the nether of, from the moment its worlds exist until they begin to close: what the round
     * runtime answers {@link Access#netherRound} with. Never the camp, a workshop, or another dimension of the round.
     */
    public static Optional<UUID> roundNether(ServerLevel level) {
        return dev.rushorrot.world.RoundWorldBundle.roundOf(level)
                .filter(round -> dev.rushorrot.world.RoundWorldBundle.semanticDimension(level).equals(net.minecraft.world.level.Level.NETHER));
    }

    /** Holds a candidate's chunk while its structure start is read; let go once read. */
    static final TicketType READING = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING);
    /** The ticket level that lets a chunk reach {@link ChunkStatus#STRUCTURE_STARTS} and no further. */
    static final int READING_LEVEL = ChunkLevel.byStatus(ChunkStatus.STRUCTURE_STARTS);
    /**
     * {@link #READING_LEVEL} as {@code ServerChunkCache.addTicketWithRadius} counts it: a ticket "of radius r" stands at
     * the full chunk level minus r, so a level below full status is a negative radius.
     */
    static final int READING_RADIUS = ChunkLevel.byStatus(FullChunkStatus.FULL) - READING_LEVEL;
    /** Where a fortress's blaze spawner stands in its {@link NetherFortressPieces.MonsterThrone}, as its {@code postProcess} places it. */
    static final int SPAWNER_X = 3, SPAWNER_Y = 5, SPAWNER_Z = 5;

    private record Report(UUID round, StructurePlace place) {}

    private static final Map<MinecraftServer, FortressSpawners> INSTANCES = new IdentityHashMap<>();
    private final Access access;
    /** Removals still to be taken by the round, in the order they happened. */
    private final Set<Report> unreported = new LinkedHashSet<>();
    /** The round {@link #lost}, {@link #index} and {@link #ledger} are for. */
    private UUID round;
    /** Spawners removed in {@link #round}'s nether seen here, committed or not. */
    private final Set<StructurePlace> lost = new HashSet<>();
    private long lostChanges;
    /** The committed broken spawners last seen, by identity: each record is a new set. */
    private Set<StructurePlace> committed = Set.of();
    private long committedChanges;
    private ServerLevel indexed;
    private FortressIndex index;
    private final FortressIndex.Ledger ledger = new FortressIndex.Ledger() {
        @Override public boolean broken(StructurePlace place) { return lost.contains(place) || committed().contains(place); }
        @Override public long version() { committed(); return lostChanges + committedChanges; }
        @Override public void disproved(StructurePlace place) { lose(round, place); }
    };

    private FortressSpawners(Access access) { this.access = Objects.requireNonNull(access); }

    public static void configure(MinecraftServer server, Access access) {
        var previous = INSTANCES.put(server, new FortressSpawners(access));
        if (previous != null) previous.closeIndex();
    }

    /** Drops every unreported removal and lets go of every chunk being read. */
    public static void unconfigure(MinecraftServer server) {
        var spawners = INSTANCES.remove(server);
        if (spawners != null) spawners.closeIndex();
    }

    /** Every tick and phase: offers the unreported removals to the round, and moves the search's reads on. */
    public static void tick(MinecraftServer server) {
        var spawners = INSTANCES.get(server);
        if (spawners != null) spawners.update();
    }

    /**
     * {@code ServerLevel.updatePOIOnBlockStateChange}: the block at {@code pos} of {@code level} just went from
     * {@code before} to {@code after}. A spawner replaced by anything else in a round's nether is kept and reported.
     * Called for every block change of every loaded level and every block world generation writes, so the spawner test
     * comes first.
     */
    public static void blockChanged(ServerLevel level, BlockPos pos, BlockState before, BlockState after) {
        if (!before.is(Blocks.SPAWNER) || after.is(Blocks.SPAWNER)) return;
        // World generation comes here too, on its worker threads (WorldGenRegion.setBlock), when a later structure or
        // feature overwrites a spawner. Nothing here is synchronised, and such a spawner never stood in the world: a
        // fortress's planned place left without one is found when its chunk loads (FortressIndex's loaded check).
        if (!level.getServer().isSameThread()) return;
        var spawners = INSTANCES.get(level.getServer());
        if (spawners == null) return;
        spawners.access.netherRound(level).ifPresent(round -> spawners.lose(round, place(pos)));
    }

    /** {@link #search(ServerLevel, Vec3)} from {@code player}'s feet in its level. */
    public static FortressSearch search(ServerPlayer player) { return search(player.level(), player.position()); }

    /**
     * 命运图腾's search from {@code at} in {@code level}: the nearest fortress that still has a blaze spawner, by the
     * distance from {@code at} to its anchor, looked for ring of candidate regions by ring around {@code at} as far as it
     * takes ({@link FortressIndex}); {@link FortressSearch#SEARCHING} while a candidate that could be nearer is still
     * being read, and {@link FortressSearch#NONE} once every candidate out to {@link FortressIndex#MAX_RINGS} is read and
     * none has one, or when {@code level} is not a round's nether. Light enough for every holder every tick: the heavy
     * part is redone only as reads land, removals change, or once a second. Asks for the unread candidates around
     * {@code at}, read over the following ticks. Server thread.
     */
    public static FortressSearch search(ServerLevel level, Vec3 at) {
        var index = index(level);
        return index == null ? FortressSearch.NONE : index.search(at.x, at.y, at.z);
    }

    /**
     * Whether the fortress started in {@code start} in the round's nether {@code level} still has a blaze spawner (as
     * {@link #search} judges it); empty while no search has read it as a fortress.
     */
    public static Optional<Boolean> caged(ServerLevel level, NetherFortresses.Start start) {
        var index = index(level);
        return index == null ? Optional.empty() : index.caged(start);
    }

    /**
     * Where the fortress started in {@code start} in the round's nether {@code level} planned its blaze spawners (none
     * to two), whether they still stand or not; empty while no search has read it as a fortress.
     */
    public static Optional<List<StructurePlace>> spawners(ServerLevel level, NetherFortresses.Start start) {
        var index = index(level);
        return index == null ? Optional.empty() : index.spawners(start);
    }

    /**
     * Where a fortress's blaze spawners were planned: one in each {@link NetherFortressPieces.MonsterThrone} of
     * {@code start}, at the piece's (3, 5, 5), where its {@code postProcess} places the spawner.
     */
    public static List<StructurePlace> plannedSpawners(StructureStart start) {
        var places = new ArrayList<StructurePlace>();
        for (var piece : start.getPieces()) {
            if (piece instanceof NetherFortressPieces.MonsterThrone)
                places.add(place(((StructurePieceInvoker) piece).ror$worldPos(SPAWNER_X, SPAWNER_Y, SPAWNER_Z)));
        }
        return List.copyOf(places);
    }

    /**
     * Whether a monster player's doing must leave the block {@code state} at {@code pos} standing: a spawner in a piece
     * of a nether fortress of a round's nether. Reads the structure starts around, so ask only of a spawner.
     */
    public static boolean spared(ServerLevel level, BlockPos pos, BlockState state) {
        if (!state.is(Blocks.SPAWNER)) return false;
        var spawners = INSTANCES.get(level.getServer());
        return spawners != null && spawners.access.netherRound(level).isPresent()
                && level.structureManager().getStructureWithPieceAt(pos, structure -> structure.is(BuiltinStructures.FORTRESS)).isValid();
    }

    /**
     * {@code explosion} is about to blow {@code positions}: when a monster player set it off ({@link #monsterCaused}, by
     * the entity that exploded or the one behind it), the {@link #spared} spawners are left out; otherwise, and when
     * there are none, the very same list.
     */
    public static List<BlockPos> spareFromMonsters(ServerExplosion explosion, List<BlockPos> positions) {
        var level = explosion.level();
        var spawners = INSTANCES.get(level.getServer());
        if (positions.isEmpty() || spawners == null || spawners.access.netherRound(level).isEmpty()) return positions;
        List<BlockPos> kept = null;
        Boolean monster = null;
        for (int i = 0; i < positions.size(); i++) {
            var pos = positions.get(i);
            boolean spare = false;
            var state = level.getBlockState(pos);
            if (state.is(Blocks.SPAWNER)) {
                if (monster == null)
                    monster = monsterCaused(explosion.getDirectSourceEntity()) || monsterCaused(explosion.getIndirectSourceEntity());
                spare = monster && spared(level, pos, state);
            }
            if (spare) { if (kept == null) kept = new ArrayList<>(positions.subList(0, i)); }
            else if (kept != null) kept.add(pos);
        }
        return kept == null ? positions : kept;
    }

    /**
     * Whether {@code entity} acts for a monster player: the player, its native body, a companion it let out (and what
     * those bred), or anything stamped with its combat source (its arrows, a creeper its igniter lit, TNT its blast lit).
     */
    static boolean monsterCaused(Entity entity) {
        return entity != null && (MonsterRoles.isMonster(entity) || MonsterRoles.isNativeBody(entity)
                || MonsterRoles.summonOwner(entity) != null || MonsterCombatRuntime.source(entity).isPresent());
    }

    private static StructurePlace place(BlockPos pos) { return new StructurePlace(pos.getX(), pos.getY(), pos.getZ()); }

    /** The index of {@code level} if it is a round's nether, made on first use and dropped with the round. */
    private static FortressIndex index(ServerLevel level) {
        var spawners = INSTANCES.get(level.getServer());
        if (spawners == null) return null;
        var round = spawners.access.netherRound(level).orElse(null);
        return round == null ? null : spawners.index(level, round);
    }

    private FortressIndex index(ServerLevel level, UUID round) {
        forRound(round);
        if (index == null || indexed != level) {
            closeIndex();
            indexed = level;
            index = new FortressIndex(new LevelReader(level), ledger);
        }
        return index;
    }

    /** Everything kept for another round is dropped when {@code round} begins being asked about. */
    private void forRound(UUID round) {
        if (round.equals(this.round)) return;
        this.round = round;
        lost.clear();
        lostChanges++;
        closeIndex();
    }

    private void lose(UUID round, StructurePlace place) {
        forRound(round);
        if (!lost.add(place)) return;
        lostChanges++;
        unreported.add(new Report(round, place));
    }

    /** {@link #round}'s committed broken spawners; noting a change. */
    private Set<StructurePlace> committed() {
        var now = access.snapshot().filter(r -> r.roundId().equals(round))
                .map(r -> r.commons().netherFortresses().brokenSpawners()).orElse(Set.of());
        if (now != committed) { committed = now; committedChanges++; }
        return now;
    }

    private void update() {
        // In order; once the round takes nothing, the rest waits with it. A removal the round has queued stays until
        // the committed round holds it, so one whose event is dropped after all is offered again.
        var live = access.snapshot().orElse(null);
        var reports = unreported.iterator();
        while (reports.hasNext()) {
            var report = reports.next();
            if (!access.report(report.round, report.place)) break;
            if (!awaited(live, report)) reports.remove();
        }
        if (index == null) return;
        // Another round under way, the round over, or this round's worlds no longer ready (closing): the reads stop and
        // their chunks are let go.
        if (!access.netherRound(indexed).map(r -> r.equals(round)).orElse(false)
                || live == null || !live.roundId().equals(round) || !dev.rushorrot.core.round.FortressReveal.worldStands(live)) {
            closeIndex();
            return;
        }
        index.tick();
    }

    /** Whether {@code report}, taken by the round, is still to be seen in the committed {@code live} round. */
    private static boolean awaited(RoundSnapshot live, Report report) {
        if (live == null || !live.roundId().equals(report.round) || !dev.rushorrot.core.round.FortressReveal.worldStands(live)) return false;
        var kept = live.commons().netherFortresses();
        return !kept.spawnerBroken(report.place) && kept.brokenSpawners().size() < NetherFortresses.MAX_BROKEN_SPAWNERS;
    }

    private void closeIndex() {
        if (index != null) index.close();
        index = null;
        indexed = null;
    }

    /** The index's view of one round nether. */
    private static final class LevelReader implements FortressIndex.World {
        private final ServerLevel level;
        private final ServerChunkCache chunks;
        private final Structure fortress;
        private final RandomSpreadStructurePlacement placement;
        private final long seed;

        LevelReader(ServerLevel level) {
            this.level = level;
            this.chunks = level.getChunkSource();
            Holder<Structure> holder = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.FORTRESS);
            this.fortress = holder.value();
            var state = chunks.getGeneratorState();
            // Vanilla's nether places fortresses through nether_complexes alone; another random spread (a data pack's)
            // would only be searched through its first.
            this.placement = state.getPlacementsForStructure(holder).stream()
                    .filter(RandomSpreadStructurePlacement.class::isInstance).map(RandomSpreadStructurePlacement.class::cast)
                    .findFirst().orElse(null);
            this.seed = state.getLevelSeed();
        }

        @Override public int spacing() { return placement == null ? 0 : placement.spacing(); }

        @Override public NetherFortresses.Start candidate(int regionX, int regionZ) {
            int spacing = placement.spacing();
            var chunk = placement.getPotentialStructureChunk(seed, regionX * spacing, regionZ * spacing);
            return new NetherFortresses.Start(chunk.x(), chunk.z());
        }

        @Override public FortressIndex.Read read(NetherFortresses.Start candidate) {
            var loaded = chunks.getChunkNow(candidate.chunkX(), candidate.chunkZ());
            if (loaded != null) {
                var outcome = outcome(loaded);
                return new FortressIndex.Read() {
                    @Override public FortressIndex.Outcome poll() { return outcome; }
                    @Override public void cancel() { }
                };
            }
            return new ChunkRead(new ChunkPos(candidate.chunkX(), candidate.chunkZ()));
        }

        @Override public FortressIndex.Spawner spawner(StructurePlace place) {
            var chunk = chunks.getChunkNow(place.x() >> 4, place.z() >> 4);
            if (chunk == null) return FortressIndex.Spawner.UNKNOWN;
            var pos = new BlockPos(place.x(), place.y(), place.z());
            if (!chunk.getBlockState(pos).is(Blocks.SPAWNER)) return FortressIndex.Spawner.OTHER;
            if (!(chunk.getBlockEntity(pos) instanceof SpawnerBlockEntity spawner)) return FortressIndex.Spawner.UNKNOWN;
            var next = ((BaseSpawnerAccessor) spawner.getSpawner()).ror$nextSpawnData();
            var id = next == null ? Optional.<String>empty() : next.entityToSpawn().getString("id");
            if (id.isEmpty()) return FortressIndex.Spawner.UNKNOWN;
            return EntityType.getKey(net.minecraft.world.entity.EntityTypes.BLAZE).equals(Identifier.tryParse(id.get()))
                    ? FortressIndex.Spawner.BLAZE : FortressIndex.Spawner.OTHER;
        }

        private FortressIndex.Outcome outcome(ChunkAccess chunk) {
            var start = chunk.getStartForStructure(fortress);
            if (start == null || !start.isValid()) return FortressIndex.NOT_FORTRESS;
            return new FortressIndex.Fortress(FortressSite.of(start), plannedSpawners(start));
        }

        /** A chunk not fully loaded, brought to its structure starts under a {@link #READING} ticket. */
        private final class ChunkRead implements FortressIndex.Read {
            private final ChunkPos pos;
            private CompletableFuture<ChunkResult<ChunkAccess>> future;
            private boolean held = true;

            ChunkRead(ChunkPos pos) {
                this.pos = pos;
                chunks.addTicketWithRadius(READING, pos, READING_RADIUS);
            }

            @Override public FortressIndex.Outcome poll() {
                if (future == null) {
                    // The holder appears once the level's chunk source runs its ticket updates, at its next tick.
                    var holder = chunks.chunkMap.getUpdatingChunkIfPresent(pos.pack());
                    if (holder == null || holder.getTicketLevel() > READING_LEVEL) return null;
                    future = holder.scheduleChunkGenerationTask(ChunkStatus.STRUCTURE_STARTS, chunks.chunkMap);
                }
                if (!future.isDone()) return null;
                release();
                if (future.isCompletedExceptionally()) return FortressIndex.FAILED;
                var chunk = future.join().orElse(null);
                return chunk == null ? FortressIndex.FAILED : outcome(chunk);
            }

            @Override public void cancel() { release(); }

            private void release() {
                if (!held) return;
                held = false;
                chunks.removeTicketWithRadius(READING, pos, READING_RADIUS);
            }
        }
    }
}
