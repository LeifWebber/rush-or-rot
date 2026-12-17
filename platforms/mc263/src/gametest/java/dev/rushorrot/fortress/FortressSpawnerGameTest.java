package dev.rushorrot.fortress;

import dev.rushorrot.RushOrRotProperties;
import dev.rushorrot.core.config.RulesConfig;
import dev.rushorrot.core.round.*;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.monster.MonsterDiggable;
import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.world.RoundWorldBundle;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SpawnerBlockEntity;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;
import net.minecraft.world.phys.Vec3;

/**
 * 下界要塞的有笼判定与怪物拆笼保护 (docs/plan/命运图腾与下界要塞.md §3, §5) on a disposable round's real nether, as
 * {@code StrongholdCompassGameTest} opens one. 命运图腾's search reads the real candidates around the origin through
 * {@code STRUCTURE_STARTS} and settles; three of those candidates are first given fixture fortresses (two blaze
 * spawners; one spawner turned to zombies; none at all) in their fully loaded start chunks. Then: a human's digging and
 * blast are recorded once, a removal waits while the round takes no event, a fortress keeps its spawner until its last
 * goes, a loaded spawner of another mob is corrected to broken, a monster's creeper blast and a companion's blast leave
 * the fortress's spawner while the ground beside it goes, a monster cannot dig it, and spawners elsewhere are not the
 * nether's. With the near fixtures emptied, the search goes on out to a fourth fixture past the near rings; with that one
 * dug too, it says none only once it has read out to its bound. The round is scripted through
 * {@link FortressSpawners.Access}; one sequence, because the spawners are configured once per server.
 */
public final class FortressSpawnerGameTest {
    /** Holds the fixture chunks fully loaded, without blocking the server thread while they generate. */
    private static final TicketType FIXTURE = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING);

    @GameTest(maxTicks = 24000)
    public void spawnersAreKeptSearchedAndSparedFromMonsters(GameTestHelper test) {
        if (RushOrRotProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var bundle = RoundWorldBundle.open(server, RoundEngine.create(UUID.randomUUID(), 1, 12345, RulesConfig.defaults(), () -> 0).committed());
        var script = new Script(bundle.roundId());
        var f = new Object() {
            ServerLevel nether; Structure structure; final List<ChunkPos> held = new ArrayList<>();
            CompletableFuture<?> loads, closed;
            StructureStart two, zombie, bare, far;
            FortressSite twoSite, zombieSite, bareSite, farSite;
            BlockPos a, b, z, c, beside, ground;
        };
        TestTeardown.atEnd(test, () -> {
            FortressSpawners.unconfigure(server);
            if (f.nether != null) for (var chunk : f.held) f.nether.getChunkSource().removeTicketWithRadius(FIXTURE, chunk, 0);
            if (f.closed == null) bundle.saveAndClose();
        });
        test.startSequence().thenWaitUntil(() -> {
            bundle.tick();
            if (bundle.failure().isPresent()) throw new IllegalStateException(bundle.failure().orElseThrow());
            pace();
            test.assertTrue(bundle.ready(), "The round worlds are prepared");
        }).thenExecute(() -> {
            f.nether = bundle.level(Level.NETHER);
            f.nether.getGameRules().set(GameRules.MOB_GRIEFING, true, server);
            FortressSpawners.configure(server, script);
            f.structure = f.nether.registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.FORTRESS).value();
            // Three candidates of the origin's near rings and one of its fifth ring, loaded fully before anything reads
            // them. A GameTest server generates no structures: these are the nether's only fortresses.
            var loads = new ArrayList<CompletableFuture<?>>();
            for (var region : List.of(new int[]{1, 1}, new int[]{1, 2}, new int[]{2, 1}, new int[]{5, 0})) {
                var chunk = candidate(f.nether, region[0], region[1]);
                f.held.add(chunk);
                loads.add(f.nether.getChunkSource().addTicketAndLoadWithRadius(FIXTURE, chunk, 0));
            }
            f.loads = CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new));
        }).thenWaitUntil(() -> {
            pace();
            test.assertTrue(f.loads.isDone() && f.held.stream().allMatch(c -> f.nether.getChunkSource().getChunkNow(c.x(), c.z()) != null),
                    "The fixture chunks are loaded");
        }).thenExecute(() -> {
            var level = f.nether;
            // Two blaze spawners, in two thrones of the first chunk, walled in nether bricks so nothing flows in.
            var one = f.held.get(0);
            int west = one.getMinBlockX(), north = one.getMinBlockZ();
            fill(level, new BlockPos(west, 64, north), new BlockPos(west + 15, 75, north + 11), Blocks.NETHER_BRICKS.defaultBlockState());
            f.two = install(level, f.structure, one, new BoundingBox(west + 1, 64, north + 1, west + 7, 71, north + 9),
                    new BoundingBox(west + 8, 64, north + 1, west + 14, 71, north + 9));
            f.a = new BlockPos(west + 4, 69, north + 4);
            f.b = new BlockPos(west + 11, 69, north + 4);
            test.assertValueEqual(FortressSpawners.plannedSpawners(f.two), List.of(place(f.a), place(f.b)),
                    "A throne plans its spawner at its (3, 5, 5), facing north");
            spawner(level, f.a, EntityTypes.BLAZE);
            spawner(level, f.b, EntityTypes.BLAZE);
            f.beside = f.b.south();
            f.ground = f.b.south(2);
            level.setBlockAndUpdate(f.beside, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(f.ground, Blocks.NETHERRACK.defaultBlockState());
            // A spawner turned to zombies, in the second chunk.
            var second = f.held.get(1);
            f.zombie = install(level, f.structure, second, new BoundingBox(second.getMinBlockX() + 1, 64, second.getMinBlockZ() + 1,
                    second.getMinBlockX() + 7, 71, second.getMinBlockZ() + 9));
            f.z = new BlockPos(second.getMinBlockX() + 4, 69, second.getMinBlockZ() + 4);
            spawner(level, f.z, EntityTypes.ZOMBIE);
            // No throne at all, in the third.
            f.bare = install(level, f.structure, f.held.get(2));
            // One blaze spawner, past the near rings.
            var far = f.held.get(3);
            int farWest = far.getMinBlockX(), farNorth = far.getMinBlockZ();
            fill(level, new BlockPos(farWest, 64, farNorth), new BlockPos(farWest + 8, 75, farNorth + 11), Blocks.NETHER_BRICKS.defaultBlockState());
            f.far = install(level, f.structure, far, new BoundingBox(farWest + 1, 64, farNorth + 1, farWest + 7, 71, farNorth + 9));
            f.c = new BlockPos(farWest + 4, 69, farNorth + 4);
            spawner(level, f.c, EntityTypes.BLAZE);
            f.twoSite = FortressSite.of(f.two);
            f.zombieSite = FortressSite.of(f.zombie);
            f.bareSite = FortressSite.of(f.bare);
            f.farSite = FortressSite.of(f.far);
            test.assertTrue(script.reports.stream().noneMatch(Set.of(place(f.a), place(f.b), place(f.z), place(f.c))::contains),
                    "Placing spawners removes none");

            // Not a round's nether: nothing to search. The round's nether: searching at first.
            test.assertValueEqual(FortressSpawners.search(test.getLevel(), Vec3.ZERO), FortressSearch.NONE, "No search outside the round's nether");
            test.assertValueEqual(FortressSpawners.search(level, origin()), FortressSearch.SEARCHING, "Nothing read yet");
        }).thenWaitUntil(() -> {
            FortressSpawners.tick(server);
            pace();
            test.assertFalse(FortressSpawners.search(f.nether, origin()) instanceof FortressSearch.Searching, "The real candidates are read");
            // A fortress is found as soon as nothing unread could be nearer; the rest of the range is still being read.
            for (var site : List.of(f.twoSite, f.zombieSite, f.bareSite))
                test.assertTrue(FortressSpawners.spawners(f.nether, site.start()).isPresent(), "The fixtures are read");
        }).thenExecute(() -> {
            var level = f.nether;
            var result = FortressSpawners.search(level, origin());
            test.assertTrue(result instanceof FortressSearch.Found, "Found: " + result);
            var found = (FortressSearch.Found) result;
            test.assertValueEqual(FortressSpawners.caged(level, found.site().start()), Optional.of(true), "What is found still has a spawner");
            test.assertTrue(FortressSpawners.spawners(level, found.site().start()).isPresent(), "And its planned spawners are known");
            // The fixtures, read from their loaded chunks.
            test.assertValueEqual(FortressSpawners.spawners(level, f.twoSite.start()), Optional.of(List.of(place(f.a), place(f.b))), "Two planned");
            test.assertValueEqual(FortressSpawners.caged(level, f.twoSite.start()), Optional.of(true), "Two blaze spawners");
            test.assertValueEqual(FortressSpawners.caged(level, f.bareSite.start()), Optional.of(false), "Built without a spawner: none");
            test.assertValueEqual(FortressSpawners.caged(level, f.zombieSite.start()), Optional.of(false), "A zombie spawner is no blaze spawner");
            FortressSpawners.tick(server);
            test.assertTrue(script.reports.contains(place(f.z)), "Loaded and not a blaze spawner: corrected to broken");
            test.assertFalse(script.reports.contains(place(f.a)) || script.reports.contains(place(f.b)), "The blaze spawners are not");
        }).thenWaitUntil(() -> {
            FortressSpawners.tick(server);
            pace();
            test.assertValueEqual(FortressSpawners.search(f.nether, at(f.twoSite)), new FortressSearch.Found(f.twoSite),
                    "From its deck, the two-spawner fortress");
        }).thenExecute(() -> {
            var level = f.nether;
            // A human digs one: recorded, and the other still counts.
            level.destroyBlock(f.a, false);
            FortressSpawners.tick(server);
            test.assertTrue(script.reports.contains(place(f.a)), "A dug spawner is recorded");
            test.assertValueEqual(FortressSpawners.caged(level, f.twoSite.start()), Optional.of(true), "One left");
            test.assertValueEqual(FortressSpawners.search(level, at(f.twoSite)), new FortressSearch.Found(f.twoSite), "Still the target");
            // The same place again: recorded once.
            spawner(level, f.a, EntityTypes.BLAZE);
            level.destroyBlock(f.a, false);
            FortressSpawners.tick(server);
            test.assertValueEqual(script.reports.stream().filter(place(f.a)::equals).count(), 1L, "Recorded once");
            // While the round takes no event, the removal waits.
            var waiting = f.a.below(3);
            spawner(level, waiting, EntityTypes.BLAZE);
            script.saving = true;
            level.setBlockAndUpdate(waiting, Blocks.NETHER_BRICKS.defaultBlockState());
            FortressSpawners.tick(server);
            test.assertFalse(script.reports.contains(place(waiting)), "Not taken while saving");
            script.saving = false;
            FortressSpawners.tick(server);
            test.assertTrue(script.reports.contains(place(waiting)), "Taken on a later tick");
            // Taken, but its event dropped before it committed (a refused write, a recovery): offered again every
            // tick until the committed round holds it, then no more.
            var dropped = f.a.below(4);
            spawner(level, dropped, EntityTypes.BLAZE);
            script.dropping = true;
            level.setBlockAndUpdate(dropped, Blocks.NETHER_BRICKS.defaultBlockState());
            for (int i = 0; i < 3; i++) FortressSpawners.tick(server);
            test.assertValueEqual(script.offered(place(dropped)), 3L, "Offered again every tick while the round does not hold it");
            test.assertFalse(script.reports.contains(place(dropped)), "Not committed yet");
            script.dropping = false;
            // The tick that commits it, then the one that sees it committed.
            FortressSpawners.tick(server);
            FortressSpawners.tick(server);
            test.assertTrue(script.reports.contains(place(dropped)), "Committed");
            long settled = script.offered(place(dropped));
            for (int i = 0; i < 3; i++) FortressSpawners.tick(server);
            test.assertValueEqual(script.offered(place(dropped)), settled, "No longer offered once the committed round holds it");
            test.assertValueEqual(script.reports.stream().filter(place(dropped)::equals).count(), 1L, "Recorded once");

            // World generation's worker threads reach the same hook: a change off the server thread is no removal.
            var stray = f.a.below(5);
            spawner(level, stray, EntityTypes.BLAZE);
            var worker = new Thread(() -> FortressSpawners.blockChanged(level, stray, Blocks.SPAWNER.defaultBlockState(),
                    Blocks.AIR.defaultBlockState()), "fixture-worldgen");
            worker.start();
            try { worker.join(); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
            FortressSpawners.tick(server);
            FortressSpawners.tick(server);
            test.assertValueEqual(script.offered(place(stray)), 0L, "A change off the server thread is not reported");
            // The very same call on the server thread is.
            FortressSpawners.blockChanged(level, stray, Blocks.SPAWNER.defaultBlockState(), Blocks.AIR.defaultBlockState());
            FortressSpawners.tick(server);
            test.assertTrue(script.reports.contains(place(stray)), "On the server thread the same call is reported");

            // A monster's creeper blast beside the last spawner: the ground goes, the spawner stays.
            var centre = Vec3.atCenterOf(f.beside);
            var body = EntityTypes.CREEPER.create(level, EntitySpawnReason.COMMAND);
            body.setPos(centre);
            MonsterRoles.nativeCreeperBlast(body, UUID.randomUUID(), centre, 6);
            test.assertTrue(level.getBlockState(f.b).is(Blocks.SPAWNER), "The creeper player's blast spares the fortress's spawner");
            test.assertTrue(level.getBlockState(f.ground).isAir(), "But not the ground beside it");
            // A companion's blast, the creeper a monster let out: the same.
            level.setBlockAndUpdate(f.ground, Blocks.NETHERRACK.defaultBlockState());
            var companion = EntityTypes.CREEPER.create(level, EntitySpawnReason.COMMAND);
            companion.setPos(centre);
            companion.entityTags().add("ror.summon-owner=" + UUID.randomUUID());
            test.assertTrue(MonsterRoles.summonOwner(companion) != null, "A companion");
            level.explode(companion, centre.x, centre.y, centre.z, 6, Level.ExplosionInteraction.MOB);
            test.assertTrue(level.getBlockState(f.b).is(Blocks.SPAWNER), "A companion's blast spares it too");
            test.assertTrue(level.getBlockState(f.ground).isAir(), "But not the ground");
            // A monster's hands: the spawner holds a block entity and is never diggable; the ground is.
            level.setBlockAndUpdate(f.ground, Blocks.NETHERRACK.defaultBlockState());
            test.assertValueEqual(MonsterDiggable.verdict(level, f.b, 150, 600), MonsterDiggable.Verdict.CONTAINER, "A monster cannot dig it");
            test.assertValueEqual(MonsterDiggable.verdict(level, f.ground, 150, 600), MonsterDiggable.Verdict.DIGGABLE, "The ground it can");
            FortressSpawners.tick(server);
            test.assertFalse(script.reports.contains(place(f.b)), "Nothing removed, nothing recorded");

            // A human's blast takes the last one: recorded, and the fortress has none left.
            level.explode(null, centre.x, centre.y, centre.z, 6, Level.ExplosionInteraction.TNT);
            test.assertTrue(level.getBlockState(f.b).isAir(), "A human's blast takes it");
            FortressSpawners.tick(server);
            test.assertTrue(script.reports.contains(place(f.b)), "Recorded");
            test.assertValueEqual(FortressSpawners.caged(level, f.twoSite.start()), Optional.of(false), "No spawner left");

            // Spawners outside the round's nether are none of its business.
            int before = script.reports.size();
            var overworld = bundle.level(Level.OVERWORLD);
            var high = bundle.spawn().above(20);
            overworld.setBlockAndUpdate(high, Blocks.SPAWNER.defaultBlockState());
            overworld.setBlockAndUpdate(high, Blocks.AIR.defaultBlockState());
            var here = test.absolutePos(new BlockPos(1, 2, 1));
            test.getLevel().setBlockAndUpdate(here, Blocks.SPAWNER.defaultBlockState());
            test.getLevel().setBlockAndUpdate(here, Blocks.AIR.defaultBlockState());
            FortressSpawners.tick(server);
            test.assertValueEqual(script.reports.size(), before, "Neither the round's overworld nor another level's spawner is recorded");
        }).thenWaitUntil(() -> {
            FortressSpawners.tick(server);
            pace();
            var result = FortressSpawners.search(f.nether, at(f.twoSite));
            test.assertFalse(result instanceof FortressSearch.Searching, "Settled again: " + result);
            // Neither the emptied fortress nor the others without a spawner: the search goes on out to the far one.
            test.assertValueEqual(result, new FortressSearch.Found(f.farSite), "The caged fortress past the near rings");
        }).thenWaitUntil(() -> {
            FortressSpawners.tick(server);
            pace();
            test.assertValueEqual(FortressSpawners.search(f.nether, origin()), new FortressSearch.Found(f.farSite),
                    "From the origin too, past the near rings");
        }).thenExecute(() -> {
            test.assertTrue(ring(f.nether, f.farSite.start()) > FortressIndex.NEAR_RINGS, "The far fixture lies past the near rings");
            // Its spawner dug: no caged fortress is left anywhere, and the search says so once it has looked out to its bound.
            f.nether.destroyBlock(f.c, false);
            FortressSpawners.tick(server);
            test.assertTrue(script.reports.contains(place(f.c)), "Recorded");
        }).thenWaitUntil(() -> {
            FortressSpawners.tick(server);
            pace();
            // The index says none only once every candidate out to its bound is read (FortressIndexTest): here, real chunks.
            test.assertValueEqual(FortressSpawners.search(f.nether, origin()), FortressSearch.NONE, "None, out to the bound");
        }).thenExecute(() -> {
            FortressSpawners.unconfigure(server);
            for (var chunk : f.held) f.nether.getChunkSource().removeTicketWithRadius(FIXTURE, chunk, 0);
            f.held.clear();
            f.closed = bundle.saveAndClose().toCompletableFuture();
        }).thenWaitUntil(() -> {
            bundle.tick();
            if (f.closed.isCompletedExceptionally()) f.closed.join();
            pace();
            test.assertTrue(f.closed.isDone(), "The disposable round closes");
        }).thenSucceed();
    }

    /** Where the search starts from: the round nether's origin, on the bridge height of fortresses. */
    private static Vec3 origin() { return new Vec3(.5, 64, .5); }

    /** Standing on a fortress's start bridge. */
    private static Vec3 at(FortressSite site) { return Vec3.atBottomCenterOf(new BlockPos(site.anchor().x(), site.anchor().y(), site.anchor().z())); }

    private static StructurePlace place(BlockPos pos) { return new StructurePlace(pos.getX(), pos.getY(), pos.getZ()); }

    /** The chunk region ({@code rx}, {@code rz}) of the level's fortress placement starts its structure in. */
    private static ChunkPos candidate(ServerLevel level, int rx, int rz) {
        var placement = placement(level);
        return placement.getPotentialStructureChunk(level.getChunkSource().getGeneratorState().getLevelSeed(),
                rx * placement.spacing(), rz * placement.spacing());
    }

    /** Which ring of regions around {@link #origin}'s, region (0, 0), the fortress started in {@code start} is of. */
    private static int ring(ServerLevel level, NetherFortresses.Start start) {
        int spacing = placement(level).spacing();
        return Math.max(Math.abs(Math.floorDiv(start.chunkX(), spacing)), Math.abs(Math.floorDiv(start.chunkZ(), spacing)));
    }

    private static RandomSpreadStructurePlacement placement(ServerLevel level) {
        var fortress = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.FORTRESS);
        return level.getChunkSource().getGeneratorState().getPlacementsForStructure(fortress).stream()
                .filter(RandomSpreadStructurePlacement.class::isInstance).map(RandomSpreadStructurePlacement.class::cast)
                .findFirst().orElseThrow();
    }

    /**
     * A fortress started in {@code chunk} (its start bridge two blocks in, as vanilla's), with a north-facing blaze
     * throne in each of {@code thrones}, made the chunk's own fortress start and found there by its pieces.
     */
    private static StructureStart install(ServerLevel level, Structure structure, ChunkPos chunk, BoundingBox... thrones) {
        var pieces = new ArrayList<StructurePiece>();
        pieces.add(new NetherFortressPieces.StartPiece(RandomSource.create(5), chunk.getBlockX(2), chunk.getBlockZ(2)));
        for (var box : thrones) pieces.add(new NetherFortressPieces.MonsterThrone(2, box, Direction.NORTH));
        var start = new StructureStart(structure, chunk, 0, new PiecesContainer(pieces));
        var access = level.getChunk(chunk.x(), chunk.z());
        access.setStartForStructure(structure, start);
        access.addReferenceForStructure(structure, chunk.pack());
        return start;
    }

    private static void spawner(ServerLevel level, BlockPos pos, net.minecraft.world.entity.EntityType<?> type) {
        level.setBlockAndUpdate(pos, Blocks.SPAWNER.defaultBlockState());
        if (!(level.getBlockEntity(pos) instanceof SpawnerBlockEntity spawner)) throw new IllegalStateException("No spawner at " + pos);
        spawner.setEntityId(type, level.getRandom());
    }

    private static void fill(ServerLevel level, BlockPos from, BlockPos to, net.minecraft.world.level.block.state.BlockState state) {
        for (var pos : BlockPos.betweenClosed(from, to)) level.setBlock(pos, state, 2);
    }

    /** Gives native asynchronous chunk and region IO time between accelerated GameTest ticks. */
    private static void pace() {
        try { Thread.sleep(4); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new IllegalStateException(error); }
    }

    /**
     * The round, as far as its broken spawners go: each report commits at once unless the round is saving (refused) or
     * dropping (taken, never committed).
     */
    private static final class Script implements FortressSpawners.Access {
        final UUID roundId;
        NetherFortresses fortresses = NetherFortresses.EMPTY;
        boolean saving;
        /** The round takes each report but commits none of them, as when its queued event is dropped after all. */
        boolean dropping;
        final List<StructurePlace> reports = new ArrayList<>();
        /** Every report the round took, committed or not. */
        final List<StructurePlace> taken = new ArrayList<>();

        Script(UUID roundId) { this.roundId = roundId; }

        RoundSnapshot round() {
            return new RoundSnapshot(roundId, 1, 1, 0, RulesConfig.defaults(), RoundPhase.RUNNING, PauseReason.NONE, 0, 0,
                    new LinkedHashMap<>(), false, false, null, new RoundCommons(Map.of(), 0, EndPortals.EMPTY, fortresses), false, List.of());
        }

        long offered(StructurePlace place) { return taken.stream().filter(place::equals).count(); }

        @Override public Optional<UUID> netherRound(ServerLevel level) { return FortressSpawners.roundNether(level).filter(roundId::equals); }
        @Override public Optional<RoundSnapshot> snapshot() { return Optional.of(round()); }
        @Override public boolean report(UUID round, StructurePlace place) {
            if (!round.equals(roundId)) return true;
            if (saving) return false;
            taken.add(place);
            if (dropping) return true;
            var next = FortressReveal.recordBrokenSpawner(round(), place);
            if (next != fortresses) reports.add(place);
            fortresses = next;
            return true;
        }
    }
}
