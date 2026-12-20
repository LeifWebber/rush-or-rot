package dev.rushorrot.lobby.pack;

import static dev.rushorrot.core.lobby.plan.LobbyFunction.*;

import dev.rushorrot.core.lobby.plan.*;
import dev.rushorrot.gametest.TestTeardown;
import dev.rushorrot.world.LobbyDimension;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.Cushion;
import net.minecraft.world.entity.decoration.LeashFenceKnotEntity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.entity.vehicle.boat.ChestBoat;
import net.minecraft.world.entity.vehicle.minecart.Minecart;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.ShelfBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import xyz.nucleoid.fantasy.Fantasy;
import xyz.nucleoid.fantasy.RuntimeLevelConfig;
import xyz.nucleoid.fantasy.RuntimeLevelHandle;
import xyz.nucleoid.fantasy.util.VoidChunkGenerator;

/**
 * World ↔ pack, end to end in throwaway void dimensions: build and mark a small lobby, scan it, capture tiles, write
 * and read a pack, upgrade, sanitize for install, place into a second fresh dimension and compare. The floor sits at
 * y = 94 so content straddles tile boundaries on every axis: x and z at 0, y at 96 (a door's halves, the marker on
 * the lectern).
 */
public final class PackRoundTripGameTest {
    private static final int FLOOR = 94, STAND = 95;
    private static final Box AREA = new Box(new Cell(-16, 80, -16), new Cell(16, 112, 16));
    private static final int MAX_SIZE = 256;
    /** 26.1.2's world version, from that release's {@code version.json}. */
    private static final int DATA_VERSION_26_1 = 4790;

    private static final Cell LECTERN = new Cell(-1, STAND, 3), SIGN = new Cell(2, STAND, -2), CHEST = new Cell(-2, STAND, -1),
            DOOR = new Cell(-1, STAND, 6), SLAB = new Cell(7, STAND, -7);

    /** GameTests tick unthrottled; chunk generation and entity IO run on worker threads by wall clock. */
    @GameTest(maxTicks = 60000)
    public void aMarkedLobbyRoundTripsThroughAPackIntoAFreshDimension(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var source = open(server);
        var target = open(server);
        var warmSource = new ChunkWarmup(source.asLevel(), AREA);
        var warmTarget = new ChunkWarmup(target.asLevel(), AREA);
        // Separate actions, so one failing cleanup does not keep the others from running.
        TestTeardown.atEnd(test, source::delete);
        TestTeardown.atEnd(test, target::delete);
        TestTeardown.atEnd(test, warmSource::close);
        TestTeardown.atEnd(test, warmTarget::close);
        test.startSequence()
                .thenWaitUntil(() -> {
                    boolean a = warmSource.tick(), b = warmTarget.tick();
                    test.assertTrue(a && b, "Both void dimensions and their entity sections are loaded: " + warmSource.pending() + " / " + warmTarget.pending());
                })
                .thenExecute(() -> build(source.asLevel()))
                .thenExecute(() -> {
                    Path directory = null;
                    try {
                        directory = Files.createDirectories(server.getWorldPath(LevelResource.ROOT).resolve("ror-test")
                                .resolve("pack-roundtrip-" + UUID.randomUUID()));
                        roundTrip(test, source.asLevel(), target.asLevel(), directory);
                    } catch (IOException | PackException e) {
                        throw new IllegalStateException("Pack round trip failed", e);
                    } finally {
                        deleteRecursively(directory);
                    }
                })
                .thenSucceed();
    }

    /**
     * Issue 158: decorations, what rides what and the items on decorative blocks survive publishing, installing and
     * a new draft from the installed lobby (which reads the installed pack again, for drafts), while a chest boat's
     * cargo is emptied and named in the publish warnings. A boat tied to a fence is tied again, and the installed
     * campfire's food does not cook, a while after placing.
     */
    @GameTest(maxTicks = 60000)
    public void decorationsAndRidersSurvivePublishInstallAndANewDraft(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var source = open(server);
        var target = open(server);
        var draft = open(server);
        var warm = List.of(new ChunkWarmup(source.asLevel(), AREA), new ChunkWarmup(target.asLevel(), AREA), new ChunkWarmup(draft.asLevel(), AREA));
        for (var handle : List.of(source, target, draft)) TestTeardown.atEnd(test, handle::delete);
        for (var w : warm) TestTeardown.atEnd(test, w::close);
        test.startSequence()
                .thenWaitUntil(() -> {
                    boolean ready = true;
                    for (var w : warm) ready &= w.tick();
                    test.assertTrue(ready, "All three void dimensions and their entity sections are loaded");
                })
                .thenExecute(() -> decorate(source.asLevel()))
                .thenExecute(() -> {
                    Path directory = null;
                    try {
                        directory = Files.createDirectories(server.getWorldPath(LevelResource.ROOT).resolve("ror-test")
                                .resolve("pack-decorations-" + UUID.randomUUID()));
                        decorationsRoundTrip(test, source.asLevel(), target.asLevel(), draft.asLevel(), directory);
                    } catch (IOException | PackException e) {
                        throw new IllegalStateException("Decoration round trip failed", e);
                    } finally {
                        deleteRecursively(directory);
                    }
                })
                // Leashes are tied again on the boat's first tick, a lost one drops a lead after 100; food cooks. The
                // warm-up's tickets only load chunks; forcing the boat's and the campfire's lets them tick, as a camp
                // with players in it does. The temporary dimensions go with their forced chunks.
                .thenExecute(() -> {
                    for (var level : List.of(target.asLevel(), draft.asLevel())) {
                        level.setChunkForced(0, -1, true);
                        level.setChunkForced(-1, 0, true);
                    }
                })
                .thenIdle(120)
                .thenExecute(() -> {
                    checkDecorations(test, target.asLevel(), SanitizeMode.INSTALL);
                    checkDecorations(test, draft.asLevel(), SanitizeMode.DRAFT);
                })
                .thenSucceed();
    }

    /**
     * Mobs a builder placed travel with the pack into a fresh lobby dimension, which is peaceful like every camp: a
     * charged creeper (made there at all only because lobby dimensions allow monsters in peaceful), a baby librarian, a
     * red sheep and a horse tied to a fence. They keep their look, stay a while later (peaceful removes no monster
     * there), are told to stay ({@code PersistenceRequired}) and get their spot as their home ({@code CampMobs.settle}; a
     * tied one its fence, as vanilla has it).
     * A wither stays out. One that falls out of the lobby is put back at its home; one without a home goes.
     */
    @GameTest(maxTicks = 60000)
    public void mobsTravelIntoAPeacefulLobbyAndStayThere(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var source = LobbyDimension.openTemporary(server);
        var target = LobbyDimension.openTemporary(server);
        var warm = List.of(new ChunkWarmup(source.asLevel(), AREA), new ChunkWarmup(target.asLevel(), AREA));
        for (var handle : List.of(source, target)) TestTeardown.atEnd(test, handle::delete);
        for (var w : warm) TestTeardown.atEnd(test, w::close);
        var spots = new IdentityHashMap<Entity, BlockPos>();
        test.startSequence()
                .thenWaitUntil(() -> {
                    boolean ready = true;
                    for (var w : warm) ready &= w.tick();
                    test.assertTrue(ready, "Both lobby dimensions and their entity sections are loaded");
                })
                .thenExecute(() -> {
                    test.assertValueEqual(target.asLevel().getDifficulty(), Difficulty.PEACEFUL, "A fresh lobby dimension is peaceful");
                    populate(test, source.asLevel());
                    Path directory = null;
                    try {
                        directory = Files.createDirectories(server.getWorldPath(LevelResource.ROOT).resolve("ror-test")
                                .resolve("pack-mobs-" + UUID.randomUUID()));
                        var scan = MarkerScan.scan(source.asLevel(), AREA, OptionalInt.empty(), MAX_SIZE);
                        test.assertTrue(scan.plan() != null, "The scan found content: " + scan.problems());
                        var bounds = scan.contentBounds();
                        var tiles = PackCapture.captureAll(source.asLevel(), bounds, OptionalInt.empty());
                        var dryRun = SanitizeReport.EMPTY;
                        for (var tile : tiles.values()) dryRun = dryRun.plus(TileSanitizer.sanitize(tile.copy(), SanitizeMode.INSTALL));
                        test.assertValueEqual(dryRun.removedIds(), Set.of("minecraft:wither"), "Only the wither stays out");
                        var manifest = new PackManifest(PackManifest.FORMAT, "mobs", "生物往返", dev.rushorrot.core.lobby.plan.PackCredits.authors(List.of("gametest")), 1,
                                "2026-12-06T00:00:00Z", "test", PackTiles.currentDataVersion(), bounds, null);
                        var file = directory.resolve(manifest.fileName());
                        PackFile.write(file, manifest, scan.plan(), tiles);
                        var prepared = PreparedPack.read(LobbyInstall.Source.file(file), PackLimits.forServer(MAX_SIZE), SanitizeMode.INSTALL);
                        var placed = new ArrayList<Entity>();
                        for (var tile : prepared.tiles().entrySet()) placed.addAll(PackPlacer.place(target.asLevel(), tile.getKey(), tile.getValue(), bounds));
                        dev.rushorrot.world.CampMobs.settle(placed);
                        for (var entity : placed) spots.put(entity, entity.blockPosition());
                    } catch (IOException | PackException e) {
                        throw new IllegalStateException("Mob round trip failed", e);
                    } finally {
                        deleteRecursively(directory);
                    }
                    // Ticking, as a camp with players in it does.
                    target.asLevel().setChunkForced(0, 0, true);
                    target.asLevel().setChunkForced(-1, 0, true);
                })
                .thenIdle(100)
                .thenExecute(() -> checkMobs(test, target.asLevel(), spots))
                .thenSucceed();
    }

    private static final Cell PADDOCK = new Cell(6, STAND, 2);

    private static void populate(GameTestHelper test, ServerLevel level) {
        for (int x = -2; x <= 8; x++)
            for (int z = -2; z <= 8; z++) level.setBlock(new BlockPos(x, FLOOR, z), Blocks.STONE_BRICKS.defaultBlockState(), 3);
        level.setBlock(pos(PADDOCK), Blocks.OAK_FENCE.defaultBlockState(), 3);
        // A monster in a peaceful lobby dimension: vanilla's EntityType.create would refuse it.
        var creeper = EntityTypes.CREEPER.create(level, EntitySpawnReason.SPAWN_ITEM_USE);
        test.assertTrue(creeper != null, "A lobby dimension lets a builder place a monster in peaceful");
        // Charged as lightning would: through its save, the one way in from outside.
        var charged = save(creeper);
        charged.putBoolean("powered", true);
        creeper.load(net.minecraft.world.level.storage.TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), charged));
        put(level, creeper, 0.5, 0.5);
        var villager = put(level, EntityTypes.VILLAGER.create(level, EntitySpawnReason.SPAWN_ITEM_USE), 2.5, 0.5);
        villager.setVillagerData(villager.getVillagerData().withProfession(level.registryAccess(), net.minecraft.world.entity.npc.villager.VillagerProfession.LIBRARIAN).withLevel(3));
        villager.setAge(-24000);
        villager.setNoAi(true);
        var sheep = put(level, EntityTypes.SHEEP.create(level, EntitySpawnReason.SPAWN_ITEM_USE), 4.5, 0.5);
        sheep.setColor(DyeColor.RED);
        var horse = put(level, EntityTypes.HORSE.create(level, EntitySpawnReason.SPAWN_ITEM_USE), 6.5, 4.5);
        horse.setLeashedTo(LeashFenceKnotEntity.getOrCreateKnot(level, pos(PADDOCK)), true);
        put(level, EntityTypes.WITHER.create(level, EntitySpawnReason.COMMAND), 0.5, 6.5).setNoAi(true);
    }

    private static <T extends Entity> T put(ServerLevel level, T entity, double x, double z) {
        if (entity == null) throw new IllegalStateException("No entity to put down");
        entity.snapTo(x, STAND, z, 0, 0);
        level.addFreshEntity(entity);
        return entity;
    }

    private static void checkMobs(GameTestHelper test, ServerLevel level, Map<Entity, BlockPos> spots) {
        var box = new AABB(-8, FLOOR - 4, -8, 12, FLOOR + 8, 12);
        var mobs = level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, box);
        var creeper = mobs.stream().filter(m -> m instanceof net.minecraft.world.entity.monster.Creeper).map(net.minecraft.world.entity.monster.Creeper.class::cast).findFirst();
        test.assertTrue(creeper.isPresent() && creeper.get().isPowered(), "The charged creeper is still there in peaceful: " + mobs);
        var villager = mobs.stream().filter(m -> m instanceof net.minecraft.world.entity.npc.villager.Villager).map(net.minecraft.world.entity.npc.villager.Villager.class::cast).findFirst().orElseThrow();
        test.assertTrue(villager.getVillagerData().profession().is(net.minecraft.world.entity.npc.villager.VillagerProfession.LIBRARIAN)
                && villager.getVillagerData().level() == 3 && villager.isBaby(), "The villager keeps its profession, level and youth: " + villager.getVillagerData());
        test.assertTrue(mobs.stream().anyMatch(m -> m instanceof net.minecraft.world.entity.animal.sheep.Sheep s && s.getColor() == DyeColor.RED), "The sheep is still red");
        var knot = level.getEntitiesOfClass(LeashFenceKnotEntity.class, box).stream().filter(k -> k.getPos().equals(pos(PADDOCK))).toList();
        test.assertTrue(knot.size() == 1 && mobs.stream().anyMatch(m -> m.getType() == EntityTypes.HORSE && m.getLeashHolder() == knot.getFirst()),
                "The horse is tied to its fence again: " + mobs);
        test.assertTrue(mobs.stream().noneMatch(m -> m.getType() == EntityTypes.WITHER), "No wither");
        test.assertValueEqual(mobs.size(), 4, "Four mobs, none doubled: " + mobs);
        for (var mob : mobs) {
            test.assertTrue(mob.isPersistenceRequired(), mob + " is told to stay");
            // A tied mob's home is its knot, as vanilla sets it (PathfinderMob.whenLeashedTo).
            if (mob.isLeashed()) test.assertTrue(mob.hasHome() && mob.getHomePosition().equals(pos(PADDOCK)), mob + " stays by its fence: " + mob.getHomePosition());
            else test.assertTrue(mob.hasHome() && mob.getHomeRadius() == dev.rushorrot.world.CampMobs.HOME_RADIUS
                    && mob.getHomePosition().equals(spots.get(mob)), mob + " has the spot it was placed at as its home: " + mob.getHomePosition() + " / " + spots.get(mob));
            test.assertTrue(mob.getItemBySlot(EquipmentSlot.MAINHAND).isEmpty(), mob + " holds nothing");
        }
        // Fallen out of the lobby: back home. Gone, for a mob without a home.
        var bounds = new Box(new Cell(-2, FLOOR, -2), new Cell(8, STAND + 2, 8));
        var fallen = creeper.get();
        fallen.teleportTo(0.5, FLOOR - 30, 0.5);
        var bat = put(level, EntityTypes.BAT.create(level, EntitySpawnReason.SPAWN_ITEM_USE), 0.5, 0.5);
        // Past the bounds and their flight margin, still in a loaded chunk, where the camp can see it.
        bat.teleportTo(28.5, STAND, 0.5);
        dev.rushorrot.world.CampMobs.rescue(level, bounds);
        test.assertTrue(fallen.blockPosition().equals(fallen.getHomePosition()), "The fallen creeper is back home: " + fallen.blockPosition());
        test.assertTrue(bat.isRemoved(), "A mob without a home that flew off goes");
    }

    private static final Cell SHELF = new Cell(1, STAND, 1), CAMPFIRE = new Cell(-1, STAND, 1), FENCE = new Cell(5, STAND, -5);

    private static void decorate(ServerLevel level) {
        for (int x = -6; x <= 6; x++)
            for (int z = -6; z <= 6; z++) level.setBlock(new BlockPos(x, FLOOR, z), Blocks.STONE_BRICKS.defaultBlockState(), 3);
        level.setBlock(pos(SHELF), Blocks.OAK_SHELF.defaultBlockState(), 3);
        if (level.getBlockEntity(pos(SHELF)) instanceof ShelfBlockEntity shelf) {
            var sword = new ItemStack(Items.DIAMOND_SWORD);
            sword.set(DataComponents.CUSTOM_NAME, Component.literal("展示剑"));
            var data = new CompoundTag(); data.putString("secret", "x");
            sword.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
            shelf.setItem(0, sword);
        }
        // Lit, with beef put on as a player would (30 seconds to cook): installing stops it.
        level.setBlock(pos(CAMPFIRE), Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true), 3);
        if (level.getBlockEntity(pos(CAMPFIRE)) instanceof CampfireBlockEntity campfire) campfire.placeFood(level, null, new ItemStack(Items.BEEF));
        level.setBlock(pos(FENCE), Blocks.OAK_FENCE.defaultBlockState(), 3);

        var cushion = spawn(level, EntityTypes.CUSHION, 2.5, STAND, -2.5);
        spawn(level, EntityTypes.MANNEQUIN, 2.5, STAND, -2.5).startRiding(cushion, true, false);
        var boat = spawn(level, EntityTypes.OAK_BOAT, -2.5, STAND, -2.5);
        var stand = spawn(level, EntityTypes.ARMOR_STAND, -2.5, STAND, -2.5);
        // Its look travels; its living state does not (TileSanitizer keeps an armor stand's look keys only).
        stand.setShowArms(true); stand.setNoBasePlate(true);
        stand.setHeadPose(new net.minecraft.core.Rotations(30, 0, 0));
        stand.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.GLOWING, 100000));
        stand.startRiding(boat, true, false);
        spawn(level, EntityTypes.OAK_CHEST_BOAT, 4.5, STAND, 3.5).setItem(0, new ItemStack(Items.DIAMOND, 5));
        spawn(level, EntityTypes.MINECART, -4.5, STAND, 3.5);
        // A boat tied to the fence. The knot is never saved (noSave); the boat's leash ties it again.
        spawn(level, EntityTypes.SPRUCE_BOAT, 3.5, STAND, -4.5).setLeashedTo(LeashFenceKnotEntity.getOrCreateKnot(level, pos(FENCE)), true);
    }

    private static <T extends Entity> T spawn(ServerLevel level, EntityType<T> type, double x, double y, double z) {
        var entity = type.create(level, EntitySpawnReason.COMMAND);
        if (entity == null) throw new IllegalStateException("Cannot create " + type);
        entity.snapTo(x, y, z, 0, 0);
        level.addFreshEntity(entity);
        return entity;
    }

    private static void decorationsRoundTrip(GameTestHelper test, ServerLevel source, ServerLevel target, ServerLevel draft, Path directory)
            throws IOException, PackException {
        var scan = MarkerScan.scan(source, AREA, OptionalInt.empty(), MAX_SIZE);
        test.assertTrue(scan.plan() != null, "The scan found content: " + scan.problems());
        var bounds = scan.contentBounds();
        var tiles = PackCapture.captureAll(source, bounds, OptionalInt.empty());
        for (var tile : tiles.values())
            for (var entity : tile.getListOrEmpty("entities"))
                test.assertTrue(((CompoundTag) entity).getCompoundOrEmpty("nbt").contains("id"), "Riders travel inside their vehicles only: " + entity);
        var tied = tiles.values().stream().flatMap(t -> t.getListOrEmpty("entities").compoundStream())
                .map(e -> e.getCompoundOrEmpty("nbt")).filter(n -> n.getStringOr("id", "").equals("minecraft:spruce_boat")).toList();
        test.assertTrue(tied.size() == 1 && tied.getFirst().get("leash") instanceof net.minecraft.nbt.IntArrayTag,
                "The tied boat is captured with its leash as a cell: " + tied);
        // What publishing warns about (PackBuild): nothing removed, the chest boat's cargo named.
        var dryRun = SanitizeReport.EMPTY;
        for (var tile : tiles.values()) dryRun = dryRun.plus(TileSanitizer.sanitize(tile.copy(), SanitizeMode.INSTALL));
        test.assertValueEqual(dryRun.installWarnings(), List.of("安装时将清空 1 个容器的物品：minecraft:oak_chest_boat"), "Publish warnings");

        var manifest = new PackManifest(PackManifest.FORMAT, "decorations", "装饰往返", dev.rushorrot.core.lobby.plan.PackCredits.authors(List.of("gametest")), 1,
                "2026-12-06T00:00:00Z", "test", PackTiles.currentDataVersion(), bounds, null);
        var file = directory.resolve(manifest.fileName());
        PackFile.write(file, manifest, scan.plan(), tiles);
        var limits = PackLimits.forServer(MAX_SIZE);
        // Installing, then a new draft from the installed lobby: Workshop reads the installed copy again, for drafts.
        for (var step : List.of(Map.entry(SanitizeMode.INSTALL, target), Map.entry(SanitizeMode.DRAFT, draft))) {
            var prepared = PreparedPack.read(LobbyInstall.Source.file(file), limits, step.getKey());
            for (var tile : prepared.tiles().entrySet()) PackPlacer.place(step.getValue(), tile.getKey(), tile.getValue(), bounds);
        }
    }

    /** What {@link #decorate} built, a while after placing. */
    private static void checkDecorations(GameTestHelper test, ServerLevel level, SanitizeMode mode) {
        var where = mode.name();
        if (!(level.getBlockEntity(pos(SHELF)) instanceof ShelfBlockEntity shelf)) throw new IllegalStateException(where + ": the shelf has its block entity");
        var sword = shelf.getItem(0);
        test.assertTrue(sword.is(Items.DIAMOND_SWORD) && "展示剑".equals(sword.getHoverName().getString()), where + ": the shelf keeps its named sword: " + sword);
        test.assertTrue(!sword.has(DataComponents.CUSTOM_DATA), where + ": the sword's custom data is gone");
        if (!(level.getBlockEntity(pos(CAMPFIRE)) instanceof CampfireBlockEntity campfire)) throw new IllegalStateException(where + ": the campfire has its block entity");
        test.assertTrue(campfire.getItems().getFirst().is(Items.BEEF), where + ": the lit campfire keeps its beef");
        if (mode == SanitizeMode.INSTALL) {
            var saved = campfire.saveWithoutMetadata(level.registryAccess());
            test.assertValueEqual(saved.getIntArray("CookingTotalTimes").orElseThrow()[0], Integer.MAX_VALUE, where + ": cooking is stopped");
        }
        var box = new AABB(-8, FLOOR, -8, 9, FLOOR + 8, 9);
        var entities = level.getEntitiesOfClass(Entity.class, box);
        test.assertTrue(entities.stream().anyMatch(e -> e instanceof Cushion c && c.getFirstPassenger() instanceof Mannequin),
                where + ": the mannequin sits on its cushion: " + entities);
        test.assertTrue(entities.stream().anyMatch(e -> e instanceof Boat b && b.getFirstPassenger() instanceof ArmorStand),
                where + ": the armor stand rides its boat: " + entities);
        var stand = entities.stream().filter(e -> e instanceof ArmorStand).map(ArmorStand.class::cast).findFirst().orElseThrow();
        test.assertTrue(stand.showArms() && !stand.showBasePlate() && stand.getHeadPose().x() == 30,
                where + ": the armor stand keeps its look");
        test.assertTrue(stand.getActiveEffects().isEmpty(), where + ": but not its effects");
        test.assertTrue(entities.stream().anyMatch(e -> e instanceof ChestBoat b && b.isEmpty()), where + ": the chest boat is there, emptied: " + entities);
        test.assertTrue(entities.stream().anyMatch(e -> e instanceof Minecart), where + ": the minecart is there");
        var knots = entities.stream().filter(e -> e instanceof LeashFenceKnotEntity k && k.getPos().equals(pos(FENCE))).toList();
        var spruce = entities.stream().filter(e -> e.getType() == EntityTypes.SPRUCE_BOAT).map(PackRoundTripGameTest::save).toList();
        test.assertValueEqual(knots.size(), 1, where + ": one knot on the fence: " + entities + " / " + spruce);
        test.assertTrue(entities.stream().anyMatch(e -> e instanceof Boat b && b.getType() == EntityTypes.SPRUCE_BOAT && b.getLeashHolder() == knots.getFirst()),
                where + ": the spruce boat is tied to it: " + entities);
        test.assertTrue(entities.stream().noneMatch(e -> e instanceof net.minecraft.world.entity.item.ItemEntity), where + ": no lead, no food dropped: " + entities);
        test.assertValueEqual(entities.size(), 8, where + ": nothing more, nothing doubled");
    }

    @GameTest
    public void aMarkerItemPlacesTheSameMarkerAsSpawningOne(GameTestHelper test) {
        var level = test.getLevel();
        var spec = MarkerSpec.flood(ASSEMBLY, Set.of("minecraft:yellow_wool"));
        var spawnFloor = test.absolutePos(new BlockPos(1, 0, 1));
        var itemFloor = test.absolutePos(new BlockPos(4, 0, 1));
        level.setBlockAndUpdate(spawnFloor, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(itemFloor, Blocks.STONE.defaultBlockState());
        var spawned = MarkerStands.spawn(level, spec, spawnFloor.getX() + .5, spawnFloor.getY() + 1, spawnFloor.getZ() + .5, 0);

        Player player = test.makeMockPlayer(GameType.CREATIVE);
        var stack = MarkerStands.item(spec);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var hit = new BlockHitResult(Vec3.atCenterOf(itemFloor).add(0, .5, 0), Direction.UP, itemFloor, false);
        test.assertTrue(stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit)).consumesAction(), "Vanilla places the marker item");
        var placed = level.getEntitiesOfClass(ArmorStand.class, new AABB(itemFloor.above()), e -> e != spawned);
        test.assertValueEqual(placed.size(), 1, "One armor stand was placed");
        var item = placed.getFirst();

        test.assertValueEqual(MarkerTags.parseMarker(item.entityTags()), new MarkerTags.Ok(spec), "The placed marker parses to the same spec");
        test.assertValueEqual(item.entityTags(), spawned.entityTags(), "Same tags");
        var a = save(spawned);
        var b = save(item);
        for (var key : MarkerStands.data(spec).keySet())
            test.assertValueEqual(b.get(key), a.get(key), "Same " + key + " whether spawned or placed from the item");
        test.assertTrue(item.isSmall() && item.isNoGravity() && !item.showBasePlate() && item.isCustomNameVisible(), "Marker look");
        test.assertValueEqual(item.getCustomName().getString(), "【集结区】连片区域", "Named after the function and its form");
        test.assertTrue(item.getItemBySlot(EquipmentSlot.HEAD).is(Items.CARPET.green()), "Wears the form's icon: " + item.getItemBySlot(EquipmentSlot.HEAD));
        // A fresh item: placing it used this one up.
        var fresh = MarkerStands.item(spec);
        test.assertValueEqual(fresh.get(DataComponents.ITEM_MODEL), new ItemStack(Items.CARPET.green()).get(DataComponents.ITEM_MODEL),
                "The item is drawn as what the stand wears");
        test.assertValueEqual(fresh.getHoverName().getString(), "【集结区】连片区域标记", "The item names the form too");
        test.assertTrue(!item.isPushable(), "Cannot be pushed");
        spawned.discard();
        item.discard();
        test.succeed();
    }

    /**
     * Every marker the toolbox hands out looks like what it places: each form of a function its own icon, which the
     * item is drawn as and the stand wears. A marker from before a look changed gets today's name and head back.
     */
    @GameTest
    public void eachMarkerFormHasItsOwnLook(GameTestHelper test) {
        for (var f : dev.rushorrot.core.lobby.plan.LobbyFunction.values()) {
            var forms = dev.rushorrot.core.lobby.workshop.FunctionGuide.forms(f);
            var icons = new java.util.HashSet<net.minecraft.world.item.Item>();
            for (var spec : forms) {
                var icon = MarkerStands.icon(spec);
                test.assertTrue(icons.add(icon), f.id() + ": two forms look alike: " + icon);
                var stack = MarkerStands.item(spec);
                test.assertTrue(stack.is(Items.ARMOR_STAND), f.id() + ": still an armor stand to vanilla");
                test.assertValueEqual(stack.get(DataComponents.ITEM_MODEL), new ItemStack(icon).get(DataComponents.ITEM_MODEL), f.id() + ": drawn as its icon");
            }
            if (forms.size() == 1) test.assertValueEqual(MarkerStands.title(forms.getFirst()), "【" + f.displayName() + "】", f.id() + ": one form, no form in the name");
        }
        test.assertTrue(MarkerStands.icon(MarkerSpec.simple(ASSEMBLY, Binding.SEAT)) == Items.BED.green(), "The assembly's seat is a green bed");
        test.assertTrue(MarkerStands.icon(MarkerSpec.simple(ROLE_ZOMBIE, Binding.MODEL)) == Items.ZOMBIE_SPAWN_EGG, "A model is its mob's spawn egg");

        var level = test.getLevel();
        var at = test.absolutePos(new BlockPos(1, 1, 1));
        var spec = MarkerSpec.simple(ASSEMBLY, Binding.SEAT);
        var stand = MarkerStands.spawn(level, spec, at.getX() + .5, at.getY(), at.getZ() + .5, 0);
        stand.setCustomName(net.minecraft.network.chat.Component.literal("【集结区】"));
        stand.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.WOOL.lime()));
        MarkerStands.refresh(stand, spec);
        test.assertValueEqual(stand.getCustomName().getString(), "【集结区】席位", "An old marker gets today's name");
        test.assertTrue(stand.getItemBySlot(EquipmentSlot.HEAD).is(Items.BED.green()), "…and today's head");
        stand.discard();
        test.succeed();
    }

    /**
     * Stands whose figure has a block low over its head get one reminder a function, placed at the lowest: their
     * plaques give up room or move to the feet. Three free blocks are enough, and a stand between two blocks answers
     * for both.
     */
    @GameTest
    public void standsUnderALowCeilingAreAReminder(GameTestHelper test) {
        var level = test.getLevel();
        var floor = test.absolutePos(new BlockPos(1, 0, 1));
        var stands = new ArrayList<Point>();
        for (int dx = 0; dx <= 2; dx++) {
            level.setBlockAndUpdate(floor.offset(dx, 0, 0), Blocks.STONE.defaultBlockState());
            stands.add(new Point(floor.getX() + dx + .5, floor.getY() + 1, floor.getZ() + .5, 0));
        }
        test.assertValueEqual(PlanWorldChecks.cramped(level, FIGURE_SLOT, stands), Optional.<Problem>empty(), "Open sky");
        level.setBlockAndUpdate(floor.offset(0, 4, 0), Blocks.STONE.defaultBlockState());
        test.assertValueEqual(PlanWorldChecks.cramped(level, FIGURE_SLOT, stands), Optional.<Problem>empty(), "Three free blocks are room enough");
        level.setBlockAndUpdate(floor.offset(1, 3, 0), Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, net.minecraft.world.level.block.state.properties.SlabType.TOP));
        level.setBlockAndUpdate(floor.offset(2, 3, 0), Blocks.STONE.defaultBlockState());
        var problem = PlanWorldChecks.cramped(level, FIGURE_SLOT, stands).orElseThrow();
        var lowest = stands.get(2).cell();
        test.assertTrue(problem.severity() == Severity.WARNING && problem.kind() == ProblemKind.LOW_CEILING && problem.function() == FIGURE_SLOT
                && problem.where().equals(lowest), "A reminder, at the stand with the least room");
        test.assertValueEqual(problem.message(), "【" + FIGURE_SLOT.displayName() + "】有 2 个头顶不到 3 格高（最矮的在（" + lowest.x() + " " + lowest.y() + " " + lowest.z()
                + "）），铭牌在头顶放不下，会压低或挪到脚前；想让它留在头顶，就把上方空出 3 格", "One reminder for both");
        test.assertValueEqual(PublishBlockers.label(problem), "【" + FIGURE_SLOT.displayName() + "】头顶太矮", "Its words on the status bar");
        var between = new Point(floor.getX() + 1, floor.getY() + 1, floor.getZ() + .5, 0);
        test.assertTrue(PlanWorldChecks.cramped(level, FIGURE_SLOT, List.of(between)).isPresent(), "Between an open column and a low one: the low one counts");
        for (int dx = 0; dx <= 2; dx++) for (int dy = 0; dy <= 4; dy++) level.setBlockAndUpdate(floor.offset(dx, dy, 0), Blocks.AIR.defaultBlockState());
        test.succeed();
    }

    /**
     * Point and model marker items follow the click on a block's top face to its centre, an edge or the corner of a
     * 2×2 plinth, where vanilla always takes the centre; block-bound markers, side faces and plain armor stands keep
     * vanilla's spot, a corner needs all four blocks above the plinth clear, and the standing check asks all four.
     */
    @GameTest
    public void standingMarkersSnapToEdgesAndCornersOfTheClickedBlock(GameTestHelper test) {
        var level = test.getLevel();
        var plinth = test.absolutePos(new BlockPos(1, 0, 1));
        for (int dx = 0; dx <= 1; dx++) for (int dz = 0; dz <= 1; dz++) level.setBlockAndUpdate(plinth.offset(dx, 0, dz), Blocks.STONE.defaultBlockState());
        int x = plinth.getX(), y = plinth.getY() + 1, z = plinth.getZ();
        Player player = test.makeMockPlayer(GameType.CREATIVE);
        var booth = MarkerStands.item(MarkerSpec.simple(DISPLAY_SLOT, Binding.POINT));

        var corner = place(test, player, booth, plinth, Direction.UP, x + .95, z + .95);
        test.assertValueEqual(corner == null ? null : corner.position(), new Vec3(x + 1, y, z + 1), "A click near the corner: where the four blocks meet");
        var at = new Point(corner.getX(), corner.getY(), corner.getZ(), corner.getYRot());
        test.assertValueEqual(PlanWorldChecks.standing(level, DISPLAY_SLOT, at, Severity.ERROR), Optional.<Problem>empty(), "Every block under it is floor");
        level.setBlockAndUpdate(plinth.offset(1, 0, 1), Blocks.AIR.defaultBlockState());
        test.assertTrue(PlanWorldChecks.standing(level, DISPLAY_SLOT, at, Severity.ERROR).isPresent(), "One of the four blocks gone: it cannot be stood on");
        level.setBlockAndUpdate(plinth.offset(1, 0, 1), Blocks.STONE.defaultBlockState());
        corner.discard();

        var edge = place(test, player, booth, plinth, Direction.UP, x + .5, z + .9);
        test.assertValueEqual(edge == null ? null : edge.position(), new Vec3(x + .5, y, z + 1), "A click near the edge: between two blocks");
        edge.discard();
        var centre = place(test, player, booth, plinth, Direction.UP, x + .7, z + .3);
        test.assertValueEqual(centre == null ? null : centre.position(), new Vec3(x + .5, y, z + .5), "Anywhere else: the block's centre");
        centre.discard();
        var model = place(test, player, MarkerStands.item(MarkerSpec.simple(ROLE_ZOMBIE, Binding.MODEL)), plinth, Direction.UP, x + .05, z + .95);
        test.assertValueEqual(model == null ? null : model.position(), new Vec3(x, y, z + 1), "Model markers snap too");
        model.discard();

        var rules = place(test, player, MarkerStands.item(MarkerSpec.simple(RULES, Binding.CLICK)), plinth, Direction.UP, x + .95, z + .95);
        test.assertValueEqual(rules == null ? null : rules.position(), new Vec3(x + .5, y, z + .5), "A marker binding a block stays on it");
        rules.discard();
        var plain = place(test, player, new ItemStack(Items.ARMOR_STAND), plinth, Direction.UP, x + .95, z + .95);
        test.assertValueEqual(plain == null ? null : plain.position(), new Vec3(x + .5, y, z + .5), "A plain armor stand is vanilla's");
        plain.discard();
        var side = place(test, player, booth, plinth, Direction.NORTH, x + .95, z);
        test.assertValueEqual(side == null ? null : side.position(), new Vec3(x + .5, y - 1, z - .5), "A side face places in front of it, centred");
        side.discard();

        level.setBlockAndUpdate(plinth.offset(1, 1, 1), Blocks.STONE.defaultBlockState());
        test.assertTrue(place(test, player, booth, plinth, Direction.UP, x + .95, z + .95) == null, "A corner with one block above taken is refused");
        test.succeed();
    }

    /** Uses {@code stack} on {@code face} of {@code block} at the horizontal click {@code (cx, cz)}; the stand it placed, if any. */
    private static ArmorStand place(GameTestHelper test, Player player, ItemStack stack, BlockPos block, Direction face, double cx, double cz) {
        var level = test.getLevel();
        var before = Set.copyOf(level.getEntitiesOfClass(ArmorStand.class, new AABB(block).inflate(3)));
        player.setItemInHand(InteractionHand.MAIN_HAND, stack.copy());
        double cy = face == Direction.UP ? block.getY() + 1 : block.getY() + .5;
        var hit = new BlockHitResult(new Vec3(cx, cy, cz), face, block, false);
        player.getItemInHand(InteractionHand.MAIN_HAND).useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
        var placed = level.getEntitiesOfClass(ArmorStand.class, new AABB(block).inflate(3), e -> !before.contains(e));
        test.assertTrue(placed.size() <= 1, "At most one stand per click: " + placed);
        return placed.isEmpty() ? null : placed.getFirst();
    }

    /**
     * Issue #162: one box over a lecture hall, oak slabs as its only material. Every stepped row is assembly, the aisle
     * and the floor in front are not, the light check agrees with publishing, and the floor survives pack.json.
     */
    @GameTest(maxTicks = 60000)
    public void aBoxWithMaterialsKeepsTheSteppedRowsAndLeavesTheAisle(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var source = open(server);
        var warm = new ChunkWarmup(source.asLevel(), AREA);
        TestTeardown.atEnd(test, source::delete);
        TestTeardown.atEnd(test, warm::close);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(warm.tick(), "The void dimension and its entity sections are loaded: " + warm.pending()))
                .thenExecute(() -> {
                    var level = source.asLevel();
                    for (int x = -8; x <= 8; x++)
                        for (int z = -8; z <= 8; z++) level.setBlock(new BlockPos(x, FLOOR, z), Blocks.STONE_BRICKS.defaultBlockState(), 3);
                    // Rows at z = 1, 3, 5 rising a block each; a stone-brick aisle at x = 0 splits them.
                    var seats = new HashSet<Cell>();
                    for (int row = 0; row < 3; row++)
                        for (int x = -4; x <= 4; x++) {
                            var cell = new Cell(x, STAND + row, 1 + row * 2);
                            level.setBlock(pos(cell), (x == 0 ? Blocks.STONE_BRICKS : Blocks.OAK_SLAB).defaultBlockState(), 3);
                            if (x != 0) seats.add(cell);
                        }
                    var spec = MarkerSpec.box(ASSEMBLY, 6, 4, 6, Set.of("minecraft:oak_slab"));
                    MarkerStands.spawn(level, spec, .5, STAND, .5, 0);
                    MarkerStands.spawn(level, MarkerSpec.box(COURTYARD, 2, 2, 2), .5, STAND, -6.5, 0);

                    var scan = MarkerScan.scan(level, AREA, OptionalInt.empty(), MAX_SIZE);
                    var plan = scan.plan();
                    test.assertValueEqual(plan.zones(ASSEMBLY), List.<Zone>of(new Zone.Floor(seats)), "The slabs of every row and nothing else");
                    test.assertTrue(scan.problems().stream().noneMatch(p -> p.kind() == ProblemKind.ZONE), "No zone problem: " + scan.problems());
                    test.assertTrue(plan.inZone(ASSEMBLY, 2.5, STAND + .5, 1.5, false), "Seated on the first row");
                    test.assertTrue(plan.inZone(ASSEMBLY, -3.5, STAND + 2.5, 5.5, false), "Seated on the top row");
                    test.assertTrue(!plan.inZone(ASSEMBLY, .5, STAND + 1, 1.5, false), "Not in the aisle");
                    test.assertTrue(!plan.inZone(ASSEMBLY, 2.5, STAND, -.5, false), "Not on the floor in front of the rows");
                    test.assertValueEqual(plan.zones(COURTYARD), List.<Zone>of(Zone.box(new Cell(0, STAND, -7), 2, 2, 2)), "A box without materials is still a box");
                    var anchor = plan.zones(ASSEMBLY).getFirst().anchor();
                    test.assertTrue(plan.inZone(ASSEMBLY, anchor.x(), anchor.y(), anchor.z(), false), "The zone's anchor stands on a seat: " + anchor);
                    var landings = LandingRules.candidates(plan, Landing.RESTORE_READY);
                    test.assertTrue(!landings.isEmpty() && landings.stream().allMatch(p -> plan.inZone(ASSEMBLY, p.x(), p.y(), p.z(), false)),
                            "Restore landings stand on seats: " + landings);

                    test.assertValueEqual(MarkerScan.preview(level, AREA, MAX_SIZE).plan().zones(ASSEMBLY), plan.zones(ASSEMBLY), "The light check sees the same rows");
                    try {
                        var json = LobbyPlanJson.parse(LobbyPlanJson.write(LobbyPlanJson.planToJson(plan)));
                        test.assertValueEqual(LobbyPlanJson.planFromJson(json, plan.bounds()).zones(ASSEMBLY), plan.zones(ASSEMBLY), "pack.json keeps the rows");
                    } catch (PackException e) {
                        throw new IllegalStateException("pack.json round trip failed", e);
                    }
                })
                .thenSucceed();
    }

    /** Issue #165: room for boxes of the largest size, over many chunk sections. */
    private static final Box BIG = new Box(new Cell(-72, 56, -72), new Cell(72, 140, 72));

    /**
     * Issue #165: boxes with materials over many chunk sections, the largest among them. Every floor, the light check's
     * and publishing's, is the one a plain cell-by-cell search finds (overflow included); an empty box is reported at
     * its marker and only there; and a publish scan stepped without a time budget searches the boxes over several steps
     * and ends just as one run in a single call. The times go to the log; nothing depends on them.
     */
    @GameTest(maxTicks = 60000)
    public void bigBoxesWithMaterialsMatchACellByCellSearchAndPublishInSteps(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var source = open(server);
        var warm = new ChunkWarmup(source.asLevel(), BIG);
        TestTeardown.atEnd(test, source::delete);
        TestTeardown.atEnd(test, warm::close);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(warm.tick(), "The void dimension and its entity sections are loaded: " + warm.pending()))
                .thenExecute(() -> {
                    var level = source.asLevel();
                    for (int x = BIG.min().x(); x <= BIG.max().x(); x++)
                        for (int z = BIG.min().z(); z <= BIG.max().z(); z++) level.setBlock(new BlockPos(x, 64, z), Blocks.STONE.defaultBlockState(), 2);
                    // Sparse emerald and gold above the floor, so most sections hold neither and a few hold one or two.
                    var random = new Random(165);
                    for (int i = 0; i < 120; i++)
                        level.setBlock(new BlockPos(random.nextInt(-70, 71), random.nextInt(65, 136), random.nextInt(-70, 71)),
                                (i % 3 == 0 ? Blocks.GOLD_BLOCK : Blocks.EMERALD_BLOCK).defaultBlockState(), 2);
                    var specs = new LinkedHashMap<Cell, MarkerSpec>();
                    specs.put(new Cell(0, 65, 0), MarkerSpec.box(ASSEMBLY, MarkerTags.MAX_BOX, MarkerTags.MAX_BOX, MarkerTags.MAX_BOX, Set.of("minecraft:emerald_block")));
                    specs.put(new Cell(-20, 65, 30), MarkerSpec.box(COURTYARD, 40, 50, 30, Set.of("minecraft:gold_block", "minecraft:emerald_block")));
                    specs.put(new Cell(3, 65, -5), MarkerSpec.box(ALTAR_PAD, MarkerTags.MAX_BOX, MarkerTags.MAX_BOX, MarkerTags.MAX_BOX, Set.of("minecraft:lime_wool")));
                    specs.put(new Cell(0, 65, 7), MarkerSpec.box(ASSEMBLY, MarkerTags.MAX_BOX, 0, MarkerTags.MAX_BOX, Set.of("minecraft:stone")));
                    specs.forEach((c, spec) -> MarkerStands.spawn(level, spec, c.x() + .5, c.y(), c.z() + .5, 0));

                    var expected = new LinkedHashMap<Cell, FloodFill.Result>();
                    specs.forEach((c, spec) -> expected.put(c, cellByCell(level, Zone.box(c, spec.boxX(), spec.boxY(), spec.boxZ()).box(), spec.materials())));
                    test.assertTrue(expected.get(new Cell(0, 65, 0)).cells().size() > 10, "The largest box finds the scattered emerald: " + expected.get(new Cell(0, 65, 0)).cells().size());
                    test.assertTrue(expected.get(new Cell(3, 65, -5)).cells().isEmpty(), "No lime wool anywhere");
                    test.assertTrue(expected.get(new Cell(0, 65, 7)).overflow(), "The stone floor is more than a box may hold");
                    specs.forEach((c, spec) -> test.assertValueEqual(MarkerScan.previewFloor(level, BIG, c, spec), expected.get(c), "The light check's floor at " + c));

                    long started = System.nanoTime();
                    var preview = MarkerScan.preview(level, BIG, MAX_SIZE);
                    long previewNanos = System.nanoTime() - started;
                    started = System.nanoTime();
                    var whole = MarkerScan.scan(level, BIG, OptionalInt.empty(), MAX_SIZE);
                    long scanNanos = System.nanoTime() - started;
                    var stepped = MarkerScan.begin(level, BIG, OptionalInt.empty(), MAX_SIZE);
                    int steps = 1;
                    while (!stepped.step(0)) steps++;
                    test.assertTrue(steps > stepped.total() + 2, "The box searches take steps of their own: " + steps + " steps, " + stepped.total() + " columns");
                    test.assertValueEqual(stepped.result().plan(), whole.plan(), "The stepped scan finds the same plan");
                    test.assertValueEqual(stepped.result().problems(), whole.problems(), "The stepped scan reports the same problems");
                    test.assertValueEqual(stepped.result().contentBounds(), whole.contentBounds(), "The stepped scan finds the same bounds");
                    for (var plan : List.of(whole.plan(), preview.plan())) {
                        test.assertValueEqual(Set.copyOf(plan.zones(ASSEMBLY)), Set.of(new Zone.Floor(expected.get(new Cell(0, 65, 0)).cells()),
                                new Zone.Floor(expected.get(new Cell(0, 65, 7)).cells())), "Both assembly boxes");
                        test.assertValueEqual(plan.zones(COURTYARD), List.<Zone>of(new Zone.Floor(expected.get(new Cell(-20, 65, 30)).cells())), "The courtyard box");
                        test.assertValueEqual(plan.zones(ALTAR_PAD), List.<Zone>of(new Zone.Floor(Set.of())), "The empty box still binds the altar");
                    }
                    var empty = new Cell(3, 65, -5);
                    for (var problems : List.of(whole.problems(), preview.problems())) {
                        var zone = problems.stream().filter(p -> p.kind() == ProblemKind.ZONE && p.function() == ALTAR_PAD).toList();
                        test.assertTrue(zone.size() == 1 && empty.equals(zone.getFirst().where()) && zone.getFirst().message().contains("方框区域是空的")
                                && zone.getFirst().message().contains("minecraft:lime_wool"), "The empty box is reported once, at its marker: " + zone);
                        test.assertTrue(problems.stream().noneMatch(p -> p.kind() == ProblemKind.MISSING && p.function() == ALTAR_PAD),
                                "…and the altar is not missing on top of it: " + problems);
                        test.assertTrue(problems.stream().anyMatch(p -> p.kind() == ProblemKind.ZONE && new Cell(0, 65, 7).equals(p.where())
                                && p.message().contains(String.valueOf(FloodFill.LIMIT))), "The stone box overflows: " + problems);
                    }
                    com.mojang.logging.LogUtils.getLogger().info("[issue-165] {} boxes with materials: light check {} ms, publish scan in one call {} ms, stepped in {} steps",
                            specs.size(), previewNanos / 1_000_000.0, scanNanos / 1_000_000.0, steps);
                })
                .thenSucceed();
    }

    /** The plainest box search: every searched cell inside {@link #BIG}, layer by layer, by z, then x, read from the level. */
    private static FloodFill.Result cellByCell(ServerLevel level, Box box, Set<String> materials) {
        var cells = new LinkedHashSet<Cell>();
        for (int y = box.min().y() - 1; y <= box.max().y(); y++)
            for (int z = box.min().z(); z <= box.max().z(); z++)
                for (int x = box.min().x(); x <= box.max().x(); x++) {
                    var c = new Cell(x, y, z);
                    if (!BIG.contains(c) || !materials.contains(MarkerScan.blockId(level.getBlockState(pos(c))))) continue;
                    if (cells.size() == FloodFill.LIMIT) return new FloodFill.Result(cells, true);
                    cells.add(c);
                }
        return new FloodFill.Result(cells, false);
    }

    private static RuntimeLevelHandle open(net.minecraft.server.MinecraftServer server) {
        var config = new RuntimeLevelConfig().setGenerator(new VoidChunkGenerator(server))
                .setDimensionType(BuiltinDimensionTypes.OVERWORLD).setDifficulty(Difficulty.PEACEFUL)
                .setMirrorOverworldGameRules(false).setShouldTickTime(false)
                .setGameRule(GameRules.SPAWN_MOBS, false).setGameRule(GameRules.RANDOM_TICK_SPEED, 0);
        var handle = Fantasy.get(server).openTemporaryLevel(config);
        handle.setTickWhenEmpty(true);
        return handle;
    }

    private static void build(ServerLevel level) {
        for (int x = -8; x <= 8; x++)
            for (int z = -8; z <= 8; z++) {
                var block = Blocks.STONE_BRICKS;
                if (sq(x + 4) + sq(z + 4) <= 4) block = Blocks.WOOL.lime();
                else if (sq(x - 4) + sq(z + 4) <= 1) block = Blocks.WOOL.red();
                level.setBlock(new BlockPos(x, FLOOR, z), block.defaultBlockState(), 3);
            }
        level.setBlock(pos(LECTERN), Blocks.LECTERN.defaultBlockState(), 3);
        level.setBlock(pos(SIGN), Blocks.OAK_SIGN.defaultBlockState(), 3);
        if (level.getBlockEntity(pos(SIGN)) instanceof SignBlockEntity sign) {
            var lines = List.<Component>of(Component.literal("大厅"), Component.literal("往返"), Component.empty(), Component.empty());
            sign.setText(new SignText(lines, lines, DyeColor.BLACK, false), SignTextSlot.FRONT);
        }
        level.setBlock(pos(CHEST), Blocks.CHEST.defaultBlockState(), 3);
        if (level.getBlockEntity(pos(CHEST)) instanceof ChestBlockEntity chest) chest.setItem(0, new ItemStack(Items.DIAMOND, 3));
        var door = Blocks.OAK_DOOR.defaultBlockState();
        level.setBlock(pos(DOOR), door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER), 18);
        level.setBlock(pos(DOOR).above(), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), 18);
        // Walled in so the water stays in the slab instead of flowing over the floor.
        for (var side : Direction.Plane.HORIZONTAL) level.setBlock(pos(SLAB).relative(side), Blocks.STONE_BRICKS.defaultBlockState(), 3);
        level.setBlock(pos(SLAB), Blocks.STONE_BRICK_SLAB.defaultBlockState().setValue(SlabBlock.WATERLOGGED, true), 3);

        var display = new Display.ItemDisplay(EntityTypes.ITEM_DISPLAY, level);
        display.snapTo(3.5, 96.5, 0.5);
        display.setItemStack(new ItemStack(Items.WRITABLE_BOOK));
        display.addTag(MarkerTags.FUNCTION + HISTORY.id());
        level.addFreshEntity(display);

        MarkerStands.spawn(level, MarkerSpec.flood(ASSEMBLY, Set.of()), -3.5, STAND, -3.5, 0);
        MarkerStands.spawn(level, MarkerSpec.flood(ALTAR_PAD, Set.of()), 4.5, STAND, -3.5, 0);
        MarkerStands.spawn(level, MarkerSpec.box(COURTYARD, 2, 3, 2), 4.5, STAND, 4.5, 0);
        // Three of each landing, the fewest acceptance takes.
        MarkerStands.spawn(level, MarkerSpec.simple(LANDING_CENTRAL, Binding.POINT), 0.5, STAND, 0.5, 90);
        MarkerStands.spawn(level, MarkerSpec.simple(LANDING_CENTRAL, Binding.POINT), 2.5, STAND, 0.5, 90);
        MarkerStands.spawn(level, MarkerSpec.simple(LANDING_CENTRAL, Binding.POINT), 0.5, STAND, -1.5, 90);
        for (double x : new double[]{3.5, 4.5, 5.5}) MarkerStands.spawn(level, MarkerSpec.simple(LANDING_MONSTER, Binding.POINT), x, STAND, 5.5, 180);
        // In front of the red cross, a block from its nearest arm.
        for (double x : new double[]{3.5, 4.5, 5.5}) MarkerStands.spawn(level, MarkerSpec.simple(LANDING_ALTAR, Binding.POINT), x, STAND, -1.5, 180);
        // Beside the courtyard box, where a monster inside it can click the figure.
        MarkerStands.spawn(level, MarkerSpec.simple(DISPLAY_SLOT, Binding.POINT), 7.5, STAND, 4.5, 0);
        MarkerStands.spawn(level, MarkerSpec.simple(RULES, Binding.CLICK), LECTERN.x() + .5, STAND + 1, LECTERN.z() + .5, 0);
        MarkerStands.spawn(level, MarkerSpec.simple(STATUS, Binding.TEXT), SIGN.x() + .5, STAND, SIGN.z() + .5, 0);
        // The honours in the north-west corner: the podium, the archive's three stands and its three lecterns, and the
        // mod author's stand.
        MarkerStands.spawn(level, MarkerSpec.simple(PODIUM, Binding.POINT), -6.5, STAND, 4.5, 0);
        for (double x : new double[]{-7.5, -5.5, -3.5}) MarkerStands.spawn(level, MarkerSpec.simple(ARCHIVE_SLOT, Binding.POINT), x, STAND, 7.5, 0);
        MarkerStands.spawn(level, MarkerSpec.simple(MOD_AUTHOR_SLOT, Binding.POINT), -3.5, STAND, 4.5, 0);
        var archiveButtons = List.of(ARCHIVE_PREV, ARCHIVE_NEXT, ARCHIVE_INDEX);
        for (int i = 0; i < archiveButtons.size(); i++) {
            var lectern = new BlockPos(-7 + 2 * i, STAND, 2);
            level.setBlock(lectern, Blocks.LECTERN.defaultBlockState(), 3);
            MarkerStands.spawnOn(level, MarkerSpec.simple(archiveButtons.get(i), Binding.CLICK), lectern, 0);
        }
    }

    private static void roundTrip(GameTestHelper test, ServerLevel source, ServerLevel target, Path directory)
            throws IOException, PackException {
        // Scan.
        var scan = MarkerScan.scan(source, AREA, OptionalInt.empty(), MAX_SIZE);
        var plan = scan.plan();
        test.assertTrue(plan != null, "The scan found content: " + scan.problems());
        for (var p : scan.problems()) {
            if (p.severity() == Severity.ERROR)
                test.assertTrue(p.kind() == ProblemKind.MISSING && p.function().fallback() != Fallback.NONE,
                        "Only functions with a stand-in are missing: " + p.message());
        }
        test.assertValueEqual(scan.contentBounds(), new Box(new Cell(-8, FLOOR, -8), new Cell(8, 98, 8)),
                "Bounds: the floor, the door top, the marker on the lectern and the courtyard box");
        test.assertValueEqual(floorSize(plan, ASSEMBLY), 13, "The lime disc of radius 2");
        test.assertValueEqual(floorSize(plan, ALTAR_PAD), 5, "The red cross");
        test.assertValueEqual(plan.zones(COURTYARD), List.<Zone>of(Zone.box(new Cell(4, STAND, 4), 2, 3, 2)), "Courtyard box");
        test.assertValueEqual(plan.points(LANDING_CENTRAL), List.of(new Point(0.5, STAND, -1.5, 90), new Point(0.5, STAND, 0.5, 90),
                new Point(2.5, STAND, 0.5, 90)), "Central landing points and facing, in (y, z, x) order");
        test.assertValueEqual(plan.points(LANDING_MONSTER).size(), 3, "Monster landings");
        test.assertValueEqual(plan.points(LANDING_ALTAR), List.of(new Point(3.5, STAND, -1.5, 180), new Point(4.5, STAND, -1.5, 180),
                new Point(5.5, STAND, -1.5, 180)), "Altar landing points and facing");
        test.assertValueEqual(plan.displayCapacity(), 1, "One display slot");
        var rules = plan.triggers(RULES);
        test.assertTrue(rules.size() == 1 && rules.getFirst().block().equals(LECTERN)
                && "minecraft:lectern".equals(rules.getFirst().blockId()), "The marker on the lectern binds the lectern: " + rules);
        var status = plan.texts(STATUS);
        test.assertTrue(status.size() == 1 && SIGN.equals(status.getFirst().sign()), "The marker in the sign's cell binds the sign: " + status);
        var history = plan.triggers(HISTORY);
        test.assertTrue(history.size() == 1 && history.getFirst().block() == null, "The tagged item display is an entity trigger: " + history);

        // The publish scan spread over steps: with no time budget, one chunk column per step, then the markers.
        var stepped = MarkerScan.begin(source, AREA, OptionalInt.empty(), MAX_SIZE);
        test.assertValueEqual(stepped.total(), 9, "The area spans 3×3 chunk columns");
        int steps = 1;
        while (!stepped.step(0)) {
            test.assertValueEqual(stepped.scanned(), steps, "One column per step");
            steps++;
        }
        test.assertValueEqual(steps, 10, "Nine column steps, then the step that resolves the markers");
        test.assertValueEqual(stepped.result().plan(), plan, "The stepped scan finds the same plan");
        test.assertValueEqual(stepped.result().problems(), scan.problems(), "The stepped scan reports the same problems");
        test.assertValueEqual(stepped.result().contentBounds(), scan.contentBounds(), "The stepped scan finds the same bounds");

        // Capture and write.
        var bounds = scan.contentBounds();
        var keys = PackCapture.tiles(bounds, OptionalInt.empty());
        test.assertValueEqual(keys.size(), 8, "Bounds touch 2×2×2 tiles");
        var tiles = new LinkedHashMap<TileKey, CompoundTag>();
        for (var key : keys) PackCapture.capture(source, key, bounds, OptionalInt.empty()).ifPresent(tile -> tiles.put(key, tile));
        test.assertValueEqual(tiles.size(), 6, "The two upper tiles over z < 0 hold nothing and are left out");
        var manifest = new PackManifest(PackManifest.FORMAT, "roundtrip", "往返测试", dev.rushorrot.core.lobby.plan.PackCredits.authors(List.of("gametest")), 1,
                "2026-11-14T00:00:00Z", "test", PackTiles.currentDataVersion(), bounds, null);
        var file = directory.resolve(manifest.fileName());
        PackFile.write(file, manifest, plan, tiles);

        // Read, upgrade, sanitize, place.
        var limits = PackLimits.forServer(MAX_SIZE);
        var contents = PackFile.read(file, limits);
        test.assertValueEqual(contents.plan(), plan, "pack.json keeps the scanned plan");
        var installed = new LinkedHashMap<TileKey, CompoundTag>();
        var report = SanitizeReport.EMPTY;
        for (var entry : contents.tiles().entrySet()) {
            var tile = PackTiles.upgrade(entry.getValue(), NbtUtils.getDataVersion(entry.getValue(), contents.manifest().dataVersion()));
            report = report.plus(TileSanitizer.sanitize(tile, SanitizeMode.INSTALL));
            installed.put(entry.getKey(), tile);
        }
        TileSanitizer.checkTotals(installed.values());
        test.assertValueEqual(report.removedEntities(), 23, "Exactly the twenty-three markers are dropped on install");
        test.assertTrue(report.removedIds().isEmpty() && report.clearedContainers() == 1, "Nothing unsafe; the chest is emptied: " + report);
        for (var entry : installed.entrySet()) PackPlacer.place(target, entry.getKey(), entry.getValue(), contents.manifest().bounds());

        // Compare.
        for (int x = bounds.min().x(); x <= bounds.max().x(); x++)
            for (int y = bounds.min().y(); y <= bounds.max().y(); y++)
                for (int z = bounds.min().z(); z <= bounds.max().z(); z++) {
                    var p = new BlockPos(x, y, z);
                    test.assertValueEqual(target.getBlockState(p), source.getBlockState(p), "Block state at " + p.toShortString());
                }
        test.assertTrue(target.getBlockState(pos(SLAB)).getValue(BlockStateProperties.WATERLOGGED)
                && target.getBlockState(pos(DOOR).above()).getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER, "Water and the upper door half survive");
        test.assertTrue(source.getBlockState(pos(SLAB).relative(Direction.UP)).isAir(), "The fixture's water stayed in its slab");
        if (!(target.getBlockEntity(pos(SIGN)) instanceof SignBlockEntity sign)) throw new IllegalStateException("The sign has its block entity");
        test.assertValueEqual(sign.getText(SignTextSlot.FRONT).getMessages(false).stream().map(Component::getString).toList(),
                List.of("大厅", "往返", "", ""), "Sign text");
        test.assertTrue(source.getBlockEntity(pos(CHEST)) instanceof ChestBlockEntity full && !full.isEmpty(), "The source chest still has its diamonds");
        test.assertTrue(target.getBlockEntity(pos(CHEST)) instanceof ChestBlockEntity empty && empty.isEmpty(), "The installed chest is empty");
        var box = new AABB(bounds.min().x(), bounds.min().y(), bounds.min().z(), bounds.max().x() + 1, bounds.max().y() + 1, bounds.max().z() + 1);
        var entities = target.getEntitiesOfClass(Entity.class, box);
        test.assertTrue(entities.stream().noneMatch(e -> e.entityTags().contains(MarkerTags.MARKER)), "No marker armor stand is installed");
        test.assertTrue(entities.size() == 1 && entities.getFirst() instanceof Display.ItemDisplay display
                && display.entityTags().contains(MarkerTags.FUNCTION + HISTORY.id()) && display.getItemStack().is(Items.WRITABLE_BOOK),
                "The tagged item display is installed: " + entities);
        var rescan = MarkerScan.scan(target, AREA, OptionalInt.empty(), MAX_SIZE);
        test.assertValueEqual(rescan.plan().triggers(HISTORY), history, "The installed entity trigger still scans the same");

        // An older tile upgrades through the DataFixer.
        var older = new LinkedHashMap<>(tiles);
        var first = older.keySet().iterator().next();
        older.put(first, NbtUtils.addDataVersion(tiles.get(first).copy(), DATA_VERSION_26_1));
        var oldFile = directory.resolve("older.rorlobby");
        PackFile.write(oldFile, manifest, plan, older);
        var oldTile = PackFile.read(oldFile, limits).tiles().get(first);
        test.assertValueEqual(NbtUtils.getDataVersion(oldTile, -1), DATA_VERSION_26_1, "The tile keeps its own data version");
        var upgraded = PackTiles.upgrade(oldTile, NbtUtils.getDataVersion(oldTile, manifest.dataVersion()));
        test.assertValueEqual(NbtUtils.getDataVersion(upgraded, -1), PackTiles.currentDataVersion(), "Stamped with this game's version");
        test.assertValueEqual(upgraded.getListOrEmpty("blocks").size(), installed.get(first).getListOrEmpty("blocks").size(), "No block lost");
        test.assertValueEqual(upgraded.get("palette"), installed.get(first).get("palette"), "Same palette after upgrading");
        PackTiles.load(target.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK), upgraded);
    }

    private static int floorSize(LobbyPlan plan, LobbyFunction f) {
        return plan.zones(f).stream().mapToInt(z -> ((Zone.Floor) z).floor().size()).sum();
    }

    private static CompoundTag save(Entity entity) {
        var out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, entity.registryAccess());
        entity.saveWithoutId(out);
        return out.buildResult();
    }

    private static int sq(int v) { return v * v; }
    private static BlockPos pos(Cell c) { return new BlockPos(c.x(), c.y(), c.z()); }

    private static void deleteRecursively(Path directory) {
        if (directory == null) return;
        try (var walk = Files.walk(directory)) {
            for (var path : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // A leftover test directory is harmless.
        }
    }
}
