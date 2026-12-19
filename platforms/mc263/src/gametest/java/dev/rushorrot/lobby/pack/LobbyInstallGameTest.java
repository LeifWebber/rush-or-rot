package dev.rushorrot.lobby.pack;

import dev.rushorrot.core.lobby.plan.*;
import dev.rushorrot.world.LobbyDimension;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;

/**
 * {@link LobbyInstall} end to end, outside the live lobby: each test installs into its own storage directory and its own
 * dimension, so it runs in the default suite next to everything else. Restarting onto an existing install is covered by
 * the restart and crash regressions, which reopen a real {@code current.json} in a new JVM.
 */
public final class LobbyInstallGameTest {
    private static final int MAX_SIZE = 256;
    /**
     * Every marker of the default pack: 3 zones, 36 points (three of each landing, the podium, the five archive stands and the mod author's stand among them), 5 models
     * (the trader beside the altar among them), 10 triggers (the locker between the vaults among them), the altar light, the status sign
     * and the archive's title sign.
     */
    private static final int DEFAULT_MARKERS = 57;

    /** GameTests tick unthrottled; chunk generation and entity IO run on worker threads by wall clock. */
    @GameTest(maxTicks = 60000)
    public void theDefaultPackInstallsWithEveryRequiredFunction(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var directory = scratch(server, "lobby-install");
        var storage = new LobbyStorage(directory);
        var key = testKey();
        var install = new LobbyInstall(server, storage, LobbyInstall.Source.builtIn(), 1, key, MAX_SIZE, OptionalInt.empty());
        var outcome = new AtomicReference<LobbyInstall.Outcome>();
        test.startSequence()
                .thenWaitUntil(() -> {
                    if (outcome.get() == null) install.tick(true).ifPresent(outcome::set);
                    test.assertTrue(outcome.get() != null, "Installing: " + install.placedTiles() + " tiles placed");
                })
                .thenExecute(() -> {
                    if (!(outcome.get() instanceof LobbyInstall.Outcome.Installed done))
                        throw new AssertionError("The default pack installs: " + outcome.get());
                    // The default pack has every required function itself, the locker included (design 寄存柜 6).
                    test.assertValueEqual(done.fallbacks(), FallbackFacilities.Placed.NONE, "The default pack needs no stand-in");
                    try {
                        check(test, storage, key, done);
                    } catch (IOException | PackException e) {
                        throw new IllegalStateException(e);
                    } finally {
                        done.chunks().close();
                        done.handle().delete();
                        deleteRecursively(directory);
                    }
                })
                .thenSucceed();
    }

    private static void check(GameTestHelper test, LobbyStorage storage, ResourceKey<Level> key, LobbyInstall.Outcome.Installed done)
            throws IOException, PackException {
        var installation = done.installation();
        var plan = installation.plan();
        var level = done.handle().asLevel();
        test.assertTrue(level.dimension().equals(key) && installation.dimension().equals(key.identifier().toString()), "Installed into the requested dimension");
        test.assertValueEqual(installation.seq(), 1, "Sequence");
        test.assertValueEqual(installation.pack().id(), "default", "Pack id");
        test.assertValueEqual(installation.pack().name(), "默认营地", "Pack name");

        // Every required function is there, and the recorded plan passes acceptance on the placed world.
        for (var f : LobbyFunction.values())
            if (f.required()) test.assertTrue(plan.count(f) >= f.min(), "The default lobby has 【" + f.displayName() + "】");
        var problems = new ArrayList<>(LobbyPlanValidator.validate(plan, MAX_SIZE));
        problems.addAll(PlanWorldChecks.check(level, plan));
        test.assertValueEqual(problems, List.<Problem>of(), "No acceptance problem, not even a warning");
        test.assertValueEqual(done.warnings(), List.<Problem>of(), "The install reported no warning");
        var locker = plan.triggers(LobbyFunction.LOCKER);
        // The pack's own locker, between the two vaults it serves (design 寄存柜 6).
        test.assertValueEqual(locker.size(), 1, "One locker, the pack's own");
        var cell = locker.getFirst().block();
        boolean near = java.util.stream.Stream.of(LobbyFunction.VAULT, LobbyFunction.OMINOUS_VAULT).flatMap(v -> plan.triggers(v).stream())
                .map(dev.rushorrot.core.lobby.plan.Trigger::block).filter(java.util.Objects::nonNull)
                .allMatch(v -> Math.sqrt(Math.pow(v.x() - cell.x(), 2) + Math.pow(v.y() - cell.y(), 2) + Math.pow(v.z() - cell.z(), 2))
                        <= LobbyPlanValidator.LOCKER_REACH);
        test.assertTrue(near, "The default pack's locker stands within reach of both vaults: " + cell);
        var chest = new BlockPos(cell.x(), cell.y(), cell.z());
        test.assertTrue(level.getBlockState(chest).is(Blocks.ENDER_CHEST), "The locker is the pack's ender chest at " + chest);

        // Markers are stripped; nothing unsafe was in the pack.
        test.assertValueEqual(done.sanitized().removedEntities(), DEFAULT_MARKERS, "Every marker is stripped on install");
        test.assertTrue(done.sanitized().removedIds().isEmpty() && done.sanitized().removedBlocks() == 0, "Nothing unsafe: " + done.sanitized());
        var b = plan.bounds();
        var box = new AABB(b.min().x(), b.min().y(), b.min().z(), b.max().x() + 1, b.max().y() + 1, b.max().z() + 1);
        test.assertTrue(level.getEntitiesOfClass(Entity.class, box, e -> e.entityTags().contains(MarkerTags.MARKER)).isEmpty(), "No marker armor stand is installed");

        // The camp itself: the altar's beacon under its tinted glass, the status sign's text.
        var light = plan.altarLights().getFirst();
        test.assertTrue(level.getBlockState(new BlockPos(light.x(), light.y() - 1, light.z())).is(Blocks.BEACON), "The beacon stands under the altar light");
        // The podium beside the record desk stands on its own block, facing the path.
        var podium = plan.points(LobbyFunction.PODIUM);
        test.assertValueEqual(podium.size(), 1, "One podium");
        test.assertTrue(podium.getFirst().cell().equals(new Cell(-19, 66, 3)) && Math.abs(net.minecraft.util.Mth.wrapDegrees(podium.getFirst().yaw())) == 180,
                "The podium stands east of the record desk, facing north: " + podium);
        test.assertTrue(level.getBlockState(new BlockPos(-19, 65, 3)).is(Blocks.CHISELED_STONE_BRICKS), "The podium's base block");
        // The archive south of the record desk: five stands, one of each control and the title sign.
        test.assertValueEqual(plan.points(LobbyFunction.ARCHIVE_SLOT).size(), 5, "Archive stands");
        for (var f : List.of(LobbyFunction.ARCHIVE_PREV, LobbyFunction.ARCHIVE_NEXT, LobbyFunction.ARCHIVE_INDEX, LobbyFunction.ARCHIVE_TITLE))
            test.assertValueEqual(plan.count(f), 1, "One 【" + f.displayName() + "】");
        var status = plan.texts(LobbyFunction.STATUS).getFirst().sign();
        if (!(level.getBlockEntity(new BlockPos(status.x(), status.y(), status.z())) instanceof SignBlockEntity sign))
            throw new AssertionError("The status sign has its block entity");
        test.assertValueEqual(sign.getText(SignTextSlot.FRONT).getMessages(false).getFirst().getString(), "怪猎速通营地", "The status sign keeps its text");

        // Recorded: the copy is the jar's pack byte for byte, and current.json reads back as the same install.
        byte[] shipped;
        try (var in = LobbyInstall.Source.builtIn().open()) { shipped = in.readAllBytes(); }
        test.assertTrue(Arrays.equals(Files.readAllBytes(storage.installed(1)), shipped), "installed/1.rorlobby is the shipped pack");
        test.assertValueEqual(installation.pack().sha256(), PackFile.sha256(storage.installed(1)), "current.json names the copy's SHA-256");
        test.assertValueEqual(storage.readCurrent(), Optional.of(installation), "current.json reads back as the same install");
    }

    @GameTest(maxTicks = 60000)
    public void aPackMissingARequiredFunctionFailsAndLeavesNothingBehind(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var directory = scratch(server, "lobby-install-broken");
        var storage = new LobbyStorage(directory);
        var key = testKey();
        Path broken;
        try (var in = LobbyInstall.Source.builtIn().open()) {
            var contents = PackFile.read(in, PackLimits.forServer(MAX_SIZE));
            var plan = contents.plan();
            // Without its altar landing: a function with no stand-in, so this must fail acceptance.
            var points = new EnumMap<>(plan.points());
            points.remove(LobbyFunction.LANDING_ALTAR);
            var withoutLanding = new LobbyPlan(plan.bounds(), plan.triggers(), plan.models(), points, plan.zones(), plan.altarLights(), plan.texts(), plan.seats());
            broken = directory.resolve("packs/broken.rorlobby");
            PackFile.write(broken, contents.manifest(), withoutLanding, contents.tiles());
        } catch (IOException | PackException e) {
            throw new IllegalStateException(e);
        }
        var install = new LobbyInstall(server, storage, LobbyInstall.Source.file(broken), 1, key, MAX_SIZE, OptionalInt.empty());
        var outcome = new AtomicReference<LobbyInstall.Outcome>();
        test.startSequence()
                .thenWaitUntil(() -> {
                    if (outcome.get() == null) install.tick(true).ifPresent(outcome::set);
                    test.assertTrue(outcome.get() != null, "Installing: " + install.placedTiles() + " tiles placed");
                })
                .thenExecute(() -> {
                    if (!(outcome.get() instanceof LobbyInstall.Outcome.Failed failed)) throw new AssertionError("A pack without an altar landing fails: " + outcome.get());
                    test.assertTrue(failed.reason().contains("缺少【祭坛落点】"), "The reason names the missing function: " + failed.reason());
                    test.assertTrue(install.tick(true).isEmpty(), "The outcome is reported once");
                })
                // Fantasy deletes the dimension on a later tick.
                .thenWaitUntil(() -> test.assertTrue(server.getLevel(key) == null, "The new dimension is deleted"))
                .thenExecute(() -> {
                    test.assertFalse(Files.exists(storage.current()) || Files.exists(storage.installed(1)), "Nothing was recorded");
                    test.assertFalse(Files.exists(storage.staging(1)), "The staging copy is deleted");
                    deleteRecursively(directory);
                })
                .thenSucceed();
    }

    /** Issue 151: map pictures a pack may not carry refuse the whole pack before a dimension or a map id is touched. */
    @GameTest(maxTicks = 60000)
    public void aPackWithTooManyMapPicturesIsRefused(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var directory = scratch(server, "lobby-install-maps");
        var storage = new LobbyStorage(directory);
        var key = testKey();
        Path crowded;
        try (var in = LobbyInstall.Source.builtIn().open()) {
            var contents = PackFile.read(in, PackLimits.forServer(MAX_SIZE));
            var sheets = Collections.nCopies(PackMaps.MAX_SHEETS + 1, new PackMaps.Sheet(0, 0, 0, new byte[PackMaps.PIXELS]));
            crowded = directory.resolve("packs/crowded.rorlobby");
            PackFile.write(crowded, contents.manifest(), contents.plan(), contents.environment(), contents.biomes(), new PackMaps(sheets), contents.tiles());
        } catch (IOException | PackException e) {
            throw new IllegalStateException(e);
        }
        var install = new LobbyInstall(server, storage, LobbyInstall.Source.file(crowded), 1, key, MAX_SIZE, OptionalInt.empty());
        var outcome = new AtomicReference<LobbyInstall.Outcome>();
        test.startSequence()
                .thenWaitUntil(() -> {
                    if (outcome.get() == null) install.tick(true).ifPresent(outcome::set);
                    test.assertTrue(outcome.get() != null, "Reading the crowded pack");
                })
                .thenExecute(() -> {
                    if (!(outcome.get() instanceof LobbyInstall.Outcome.Failed failed)) throw new AssertionError("A pack with too many maps fails: " + outcome.get());
                    test.assertTrue(failed.reason().contains("maps.nbt"), "The reason names the entry: " + failed.reason());
                    test.assertTrue(server.getLevel(key) == null, "No dimension was opened for it");
                    test.assertFalse(Files.exists(storage.current()) || Files.exists(storage.installed(1)), "Nothing was recorded");
                })
                .thenWaitUntil(() -> test.assertFalse(Files.exists(storage.staging(1)), "The staging copy is deleted"))
                .thenExecute(() -> deleteRecursively(directory))
                .thenSucceed();
    }

    /**
     * A pack lacking four functions with different stand-ins installs: a lectern, a written sign, a model point and a
     * vault beside the central landing. Nothing is recorded while the switch is not allowed.
     */
    @GameTest(maxTicks = 60000)
    public void missingFunctionsGetStandInsAndNothingIsRecordedBeforeTheSwitch(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var directory = scratch(server, "lobby-install-fallback");
        var storage = new LobbyStorage(directory);
        var key = testKey();
        // The locker is taken out with the rest, so its stand-ins stay covered now that the default pack has its own;
        // its ender chest stays in the tiles, unbound, so the stand-ins have to find other room beside the vaults.
        // So is the trader, which goes beside the altar landing.
        var missing = List.of(LobbyFunction.HISTORY, LobbyFunction.PAGE_NEXT, LobbyFunction.ROLE_ZOMBIE, LobbyFunction.OMINOUS_VAULT, LobbyFunction.LOCKER,
                LobbyFunction.TRADER);
        Path partial;
        try (var in = LobbyInstall.Source.builtIn().open()) {
            var contents = PackFile.read(in, PackLimits.forServer(MAX_SIZE));
            var plan = contents.plan();
            var reduced = new LobbyPlan(plan.bounds(), plan.triggers().stream().filter(t -> !missing.contains(t.function())).toList(),
                    plan.models().stream().filter(m -> !missing.contains(m.function())).toList(), plan.points(), plan.zones(),
                    plan.altarLights(), plan.texts(), plan.seats());
            partial = directory.resolve("packs/partial.rorlobby");
            PackFile.write(partial, contents.manifest(), reduced, contents.tiles());
        } catch (IOException | PackException e) {
            throw new IllegalStateException(e);
        }
        var install = new LobbyInstall(server, storage, LobbyInstall.Source.file(partial), 1, key, MAX_SIZE, OptionalInt.empty());
        var outcome = new AtomicReference<LobbyInstall.Outcome>();
        var allowed = new boolean[1];
        var original = new String[1];
        test.startSequence()
                .thenWaitUntil(() -> {
                    if (outcome.get() == null) install.tick(false).ifPresent(outcome::set);
                    test.assertTrue(outcome.get() != null || install.stage() == LobbyInstall.Stage.READY, "Building: " + install.stage());
                })
                .thenExecute(() -> {
                    test.assertTrue(outcome.get() == null, "Built, waiting: " + outcome.get());
                    for (int i = 0; i < 5; i++) test.assertTrue(install.tick(false).isEmpty(), "Still waiting for the switch");
                    test.assertTrue(install.waitingNanos() > 0, "Counts how long it has waited");
                    test.assertFalse(Files.exists(storage.current()) || Files.exists(storage.installed(1)), "Nothing is recorded while waiting");
                    // The library file is replaced while the built lobby waits: the recorded copy must still be the
                    // pack that was read and placed, not the new file.
                    try {
                        original[0] = PackFile.sha256(partial);
                        try (var in = LobbyInstall.Source.builtIn().open()) { LobbyStorage.writeAtomically(partial, in); }
                        test.assertFalse(PackFile.sha256(partial).equals(original[0]), "The library file now holds another pack");
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                    allowed[0] = true;
                })
                .thenWaitUntil(() -> {
                    if (outcome.get() == null) install.tick(allowed[0]).ifPresent(outcome::set);
                    test.assertTrue(outcome.get() != null, "Committing");
                })
                .thenExecute(() -> {
                    if (!(outcome.get() instanceof LobbyInstall.Outcome.Installed done)) throw new AssertionError("The partial pack installs: " + outcome.get());
                    try {
                        var level = done.handle().asLevel();
                        var plan = done.installation().plan();
                        test.assertValueEqual(EnumSet.copyOf(done.fallbacks().functions()), EnumSet.copyOf(missing), "Every missing function got a stand-in");
                        var central = LandingRules.candidates(plan, Landing.CENTRAL).getFirst();
                        for (var f : missing) if (f != LobbyFunction.LOCKER) test.assertValueEqual(plan.count(f), 1, "The effective plan has 【" + f.displayName() + "】");
                        var expected = Map.of(LobbyFunction.HISTORY, Blocks.LECTERN, LobbyFunction.PAGE_NEXT, Blocks.OAK_SIGN, LobbyFunction.OMINOUS_VAULT, Blocks.VAULT);
                        expected.forEach((f, block) -> {
                            var cell = plan.triggers(f).getFirst().block();
                            var pos = new BlockPos(cell.x(), cell.y(), cell.z());
                            test.assertTrue(level.getBlockState(pos).is(block), f.id() + " stand-in is " + block + " at " + pos);
                            double dx = cell.x() + .5 - central.x(), dz = cell.z() + .5 - central.z();
                            test.assertTrue(dx * dx + dz * dz <= 81, f.id() + " stands beside the central landing");
                        });
                        // The locker goes beside the vaults instead (design 寄存柜 6): the pack's trial vault and the
                        // ominous stand-in by the landing each get one within reach unless one already serves both.
                        var lockers = plan.triggers(LobbyFunction.LOCKER).stream().map(Trigger::block).toList();
                        test.assertTrue(!lockers.isEmpty() && lockers.size() <= 2, "One locker stand-in per group of vaults: " + lockers);
                        for (var c : lockers) test.assertTrue(level.getBlockState(new BlockPos(c.x(), c.y(), c.z())).is(Blocks.ENDER_CHEST),
                                "An ender chest stands in for the locker at " + c);
                        for (var v : List.of(LobbyFunction.VAULT, LobbyFunction.OMINOUS_VAULT)) {
                            var at = plan.triggers(v).getFirst().block();
                            test.assertTrue(lockers.stream().anyMatch(c -> Math.pow(c.x() - at.x(), 2) + Math.pow(c.y() - at.y(), 2) + Math.pow(c.z() - at.z(), 2)
                                    <= LobbyPlanValidator.LOCKER_REACH * LobbyPlanValidator.LOCKER_REACH), "A locker within reach of " + v.id() + " at " + at + ": " + lockers);
                        }
                        test.assertFalse(done.warnings().stream().anyMatch(p -> p.kind() == ProblemKind.FAR_FROM_LOCKER), "No vault is far from a locker: " + done.warnings());
                        // The trader goes beside the first altar landing (design 流浪商人与绿宝石 6), facing it.
                        var altar = LandingRules.candidates(plan, Landing.ALTAR).getFirst();
                        var traders = plan.models(LobbyFunction.TRADER);
                        test.assertValueEqual(traders.size(), 1, "One trader stand-in");
                        var trader = traders.getFirst().point();
                        var cell = trader.cell();
                        double away = Math.sqrt(Math.pow(cell.x() - altar.cell().x(), 2) + Math.pow(cell.y() - altar.cell().y(), 2)
                                + Math.pow(cell.z() - altar.cell().z(), 2));
                        test.assertTrue(away >= FallbackSites.TRADER_MIN && away <= FallbackSites.TRADER_MAX,
                                "The trader stands 2 to 5 blocks from the altar landing " + altar + ": " + trader);
                        test.assertTrue(Math.abs(net.minecraft.util.Mth.wrapDegrees(trader.yaw() - FallbackSites.facing(cell, altar))) < .01,
                                "The trader faces the altar landing: " + trader);
                        test.assertFalse(plan.inZone(LobbyFunction.ALTAR_PAD, trader.x(), trader.y(), trader.z(), false), "Not on the altar pad: " + trader);
                        test.assertFalse(done.warnings().stream().anyMatch(p -> p.kind() == ProblemKind.FAR_FROM_TRADER), "No altar is far from a trader: " + done.warnings());
                        // The operators are told where the trader and the locker actually went.
                        var sites = done.fallbacks().sites();
                        test.assertTrue(sites.contains(new FallbackFacilities.Site(LobbyFunction.TRADER, FallbackSites.Beside.ALTAR))
                                && sites.contains(new FallbackFacilities.Site(LobbyFunction.LOCKER, FallbackSites.Beside.VAULTS)), "Told beside the altar and the vaults: " + sites);
                        var vault = plan.triggers(LobbyFunction.OMINOUS_VAULT).getFirst().block();
                        test.assertTrue(level.getBlockState(new BlockPos(vault.x(), vault.y(), vault.z()))
                                .getValue(net.minecraft.world.level.block.VaultBlock.OMINOUS), "The ominous vault stand-in is ominous");
                        var sign = plan.triggers(LobbyFunction.PAGE_NEXT).getFirst().block();
                        if (!(level.getBlockEntity(new BlockPos(sign.x(), sign.y(), sign.z())) instanceof SignBlockEntity entity))
                            throw new AssertionError("The paging sign has its block entity");
                        test.assertValueEqual(entity.getText(SignTextSlot.FRONT).getMessages(false).get(1).getString(), "下一页", "The sign names its page");
                        test.assertValueEqual(plan.models(LobbyFunction.ROLE_ZOMBIE).size(), 1, "The zombie role gets a model point");
                        test.assertValueEqual(storage.readCurrent().orElseThrow().plan(), plan, "current.json records the effective plan");
                        test.assertValueEqual(PackFile.sha256(storage.installed(1)), original[0], "installed/1.rorlobby is the pack the install started from");
                        test.assertValueEqual(done.installation().pack().sha256(), original[0], "current.json names that pack's SHA-256");
                        test.assertFalse(Files.exists(storage.staging(1)), "The staging copy became the installed copy");
                    } catch (IOException | PackException e) {
                        throw new IllegalStateException(e);
                    } finally {
                        done.chunks().close();
                        done.handle().delete();
                        deleteRecursively(directory);
                    }
                })
                .thenSucceed();
    }

    /**
     * The only 【规则】 bound to an end crystal (written straight into a pack, past publishing): installing removes the
     * crystal, so the binding must count as missing and get its lectern stand-in, not stay in the plan pointing at
     * nothing.
     */
    @GameTest(maxTicks = 60000)
    public void anEntityTriggerTheSanitizerRemovesGetsAStandIn(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var directory = scratch(server, "lobby-install-villager");
        var storage = new LobbyStorage(directory);
        var key = testKey();
        Path pack;
        Point anchor;
        try (var in = LobbyInstall.Source.builtIn().open()) {
            var contents = PackFile.read(in, PackLimits.forServer(MAX_SIZE));
            var plan = contents.plan();
            anchor = plan.triggers(LobbyFunction.RULES).getFirst().anchor();
            var tileKey = TileKey.of((int) Math.floor(anchor.x()), (int) Math.floor(anchor.y()), (int) Math.floor(anchor.z()));
            var tiles = new HashMap<>(contents.tiles());
            var tile = tiles.get(tileKey).copy();
            var nbt = new CompoundTag();
            nbt.putString("id", "minecraft:end_crystal");
            var tags = new ListTag();
            tags.add(StringTag.valueOf(MarkerTags.FUNCTION + LobbyFunction.RULES.id()));
            nbt.put("Tags", tags);
            var entity = new CompoundTag();
            var pos = new ListTag();
            pos.add(DoubleTag.valueOf(anchor.x() - tileKey.originX()));
            pos.add(DoubleTag.valueOf(anchor.y() - tileKey.originY()));
            pos.add(DoubleTag.valueOf(anchor.z() - tileKey.originZ()));
            entity.put("pos", pos);
            var blockPos = new ListTag();
            blockPos.add(IntTag.valueOf(anchor.cell().x() - tileKey.originX()));
            blockPos.add(IntTag.valueOf(anchor.cell().y() - tileKey.originY()));
            blockPos.add(IntTag.valueOf(anchor.cell().z() - tileKey.originZ()));
            entity.put("blockPos", blockPos);
            entity.put("nbt", nbt);
            var entities = tile.getListOrEmpty("entities").copy();
            entities.add(entity);
            tile.put("entities", entities);
            tiles.put(tileKey, tile);
            var triggers = new ArrayList<>(plan.triggers().stream().filter(t -> t.function() != LobbyFunction.RULES).toList());
            triggers.add(new Trigger(LobbyFunction.RULES, null, null, anchor));
            var villagerRules = new LobbyPlan(plan.bounds(), triggers, plan.models(), plan.points(), plan.zones(), plan.altarLights(), plan.texts(), plan.seats());
            pack = directory.resolve("packs/villager.rorlobby");
            PackFile.write(pack, contents.manifest(), villagerRules, tiles);
        } catch (IOException | PackException e) {
            throw new IllegalStateException(e);
        }
        var install = new LobbyInstall(server, storage, LobbyInstall.Source.file(pack), 1, key, MAX_SIZE, OptionalInt.empty());
        var outcome = new AtomicReference<LobbyInstall.Outcome>();
        test.startSequence()
                .thenWaitUntil(() -> {
                    if (outcome.get() == null) install.tick(true).ifPresent(outcome::set);
                    test.assertTrue(outcome.get() != null, "Installing: " + install.placedTiles() + " tiles placed");
                })
                .thenExecute(() -> {
                    if (!(outcome.get() instanceof LobbyInstall.Outcome.Installed done)) throw new AssertionError("The pack installs: " + outcome.get());
                    try {
                        var level = done.handle().asLevel();
                        var plan = done.installation().plan();
                        test.assertTrue(done.sanitized().removedIds().contains("minecraft:end_crystal"), "The crystal is removed: " + done.sanitized());
                        test.assertTrue(done.fallbacks().functions().contains(LobbyFunction.RULES), "The rules get a stand-in: " + done.fallbacks().functions());
                        var rules = plan.triggers(LobbyFunction.RULES);
                        test.assertValueEqual(rules.size(), 1, "Only the stand-in is recorded: " + rules);
                        var cell = rules.getFirst().block();
                        test.assertTrue(cell != null && level.getBlockState(new BlockPos(cell.x(), cell.y(), cell.z())).is(Blocks.LECTERN),
                                "The stand-in is a lectern: " + rules.getFirst());
                        test.assertTrue(done.warnings().stream().anyMatch(p -> p.kind() == ProblemKind.MARKER && p.function() == LobbyFunction.RULES),
                                "The lost binding is reported: " + done.warnings());
                    } finally {
                        done.chunks().close();
                        done.handle().delete();
                        deleteRecursively(directory);
                    }
                })
                .thenSucceed();
    }

    /**
     * Issue 167: the plan is the one word on what placed entities do. A pack (written by hand, past publishing) whose
     * tiles carry function tags its plan does not record: a second assembly seat beside a recorded one, a 【规则】
     * interaction box, a 【状态牌】 text display. Installing keeps them as decoration without any {@code ror.*} tag,
     * warns about each, and the recorded seat keeps its entity even once the unrecorded one is nearer its anchor.
     */
    @GameTest(maxTicks = 60000)
    public void entitiesTheirPlanDoesNotRecordLoseTheirFunctionTags(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var directory = scratch(server, "lobby-install-unplanned");
        var storage = new LobbyStorage(directory);
        var key = testKey();
        Path pack;
        Point anchor;
        Cell cushionCell;
        try (var in = LobbyInstall.Source.builtIn().open()) {
            var contents = PackFile.read(in, PackLimits.forServer(MAX_SIZE));
            var plan = contents.plan();
            // The central landing's cell has a floor and room to stand: the recorded minecart seat 0.3 blocks east of
            // the cell's bottom centre, where the unrecorded cushion hangs.
            cushionCell = plan.points(LobbyFunction.LANDING_CENTRAL).getFirst().cell();
            anchor = new Point(cushionCell.x() + .8, cushionCell.y(), cushionCell.z() + .5, 0);
            var tiles = new HashMap<>(contents.tiles());
            var minecart = tagged("minecraft:minecart", LobbyFunction.ASSEMBLY);
            minecart.putBoolean("NoGravity", true);
            addEntity(tiles, minecart, anchor.x(), anchor.y(), anchor.z());
            var cushion = tagged("minecraft:cushion", LobbyFunction.ASSEMBLY);
            cushion.put("block_pos", new net.minecraft.nbt.IntArrayTag(new int[] {0, 0, 0}));
            addEntity(tiles, cushion, cushionCell.x() + .5, cushionCell.y(), cushionCell.z() + .5);
            var box = tagged("minecraft:interaction", LobbyFunction.RULES);
            addEntity(tiles, box, anchor.x(), anchor.y(), anchor.z() - 1.5);
            var display = tagged("minecraft:text_display", LobbyFunction.STATUS);
            addEntity(tiles, display, anchor.x(), anchor.y() + 1.5, anchor.z());
            var seats = new EnumMap<LobbyFunction, List<Seat>>(LobbyFunction.class);
            seats.putAll(plan.seats());
            var assembly = new ArrayList<>(plan.seats(LobbyFunction.ASSEMBLY));
            assembly.add(new Seat.Ride(anchor, 1));
            seats.put(LobbyFunction.ASSEMBLY, assembly);
            var withSeat = new LobbyPlan(plan.bounds(), plan.triggers(), plan.models(), plan.points(), plan.zones(), plan.altarLights(), plan.texts(), seats);
            pack = directory.resolve("packs/unplanned.rorlobby");
            PackFile.write(pack, contents.manifest(), withSeat, tiles);
        } catch (IOException | PackException e) {
            throw new IllegalStateException(e);
        }
        var install = new LobbyInstall(server, storage, LobbyInstall.Source.file(pack), 1, key, MAX_SIZE, OptionalInt.empty());
        var outcome = new AtomicReference<LobbyInstall.Outcome>();
        test.startSequence()
                .thenWaitUntil(() -> {
                    if (outcome.get() == null) install.tick(true).ifPresent(outcome::set);
                    test.assertTrue(outcome.get() != null, "Installing: " + install.placedTiles() + " tiles placed");
                })
                .thenExecute(() -> {
                    if (!(outcome.get() instanceof LobbyInstall.Outcome.Installed done)) throw new AssertionError("The pack installs: " + outcome.get());
                    try {
                        var level = done.handle().asLevel();
                        var plan = done.installation().plan();
                        var ride = new Seat.Ride(anchor, 1);
                        test.assertTrue(plan.seats(LobbyFunction.ASSEMBLY).contains(ride), "The recorded seat stays in the plan: " + plan.seats(LobbyFunction.ASSEMBLY));
                        var minecart = at(test, level, net.minecraft.world.entity.EntityTypes.MINECART, anchor.x(), anchor.y(), anchor.z());
                        var cushion = at(test, level, net.minecraft.world.entity.EntityTypes.CUSHION, cushionCell.x() + .5, cushionCell.y(), cushionCell.z() + .5);
                        var box = at(test, level, net.minecraft.world.entity.EntityTypes.INTERACTION, anchor.x(), anchor.y(), anchor.z() - 1.5);
                        var display = at(test, level, net.minecraft.world.entity.EntityTypes.TEXT_DISPLAY, anchor.x(), anchor.y() + 1.5, anchor.z());
                        test.assertValueEqual(minecart.entityTags(), Set.of(MarkerTags.FUNCTION + LobbyFunction.ASSEMBLY.id()), "The recorded seat keeps its tag");
                        var seats = plan.seats(LobbyFunction.ASSEMBLY);
                        test.assertTrue(dev.rushorrot.world.SeatEntities.entity(level, LobbyFunction.ASSEMBLY, ride, seats, dev.rushorrot.world.SeatEntities.PLACED)
                                .orElse(null) == minecart, "The recorded seat pairs with its minecart");
                        for (var e : List.of(cushion, box, display))
                            test.assertTrue(e.entityTags().stream().noneMatch(MarkerTags::ours), e.getType() + " stays as decoration, untagged: " + e.entityTags());
                        test.assertTrue(MarkerTags.trigger(box.entityTags(), false).isEmpty(), "Right-clicking the box triggers nothing");
                        // The minecart drifts (as a boat settling would) farther from its anchor than the cushion: the
                        // camp's looser pairing still finds only the recorded one.
                        double cushionDistance = Math.sqrt(cushion.position().distanceToSqr(anchor.x(), anchor.y(), anchor.z()));
                        test.assertTrue(cushionDistance < dev.rushorrot.world.SeatEntities.LIVE, "The cushion is within the camp's pairing range: " + cushionDistance);
                        double drift = (cushionDistance + dev.rushorrot.world.SeatEntities.LIVE) / 2;
                        minecart.setPos(anchor.x() + drift, anchor.y(), anchor.z());
                        test.assertTrue(dev.rushorrot.world.SeatEntities.entity(level, LobbyFunction.ASSEMBLY, ride, seats, dev.rushorrot.world.SeatEntities.LIVE)
                                .orElse(null) == minecart, "The nearer unrecorded cushion does not take the seat");
                        test.assertTrue(dev.rushorrot.world.SeatEntities.seat(cushion, LobbyFunction.ASSEMBLY, seats, dev.rushorrot.world.SeatEntities.LIVE).isEmpty(),
                                "The cushion is no seat");
                        for (var f : List.of(LobbyFunction.ASSEMBLY, LobbyFunction.RULES, LobbyFunction.STATUS))
                            test.assertTrue(done.warnings().stream().anyMatch(p -> p.kind() == ProblemKind.MARKER && p.function() == f
                                    && p.message().contains("不在大厅包记录的功能里")), "Stripping 【" + f.displayName() + "】 is reported: " + done.warnings());
                    } finally {
                        done.chunks().close();
                        done.handle().delete();
                        deleteRecursively(directory);
                    }
                })
                .thenSucceed();
    }
    /**
     * Reconciling, the cases a box query and a per-record nearest pick got wrong (a pack written by hand):
     * <ul>
     * <li>an unrecorded 【状态牌】 text display cut by a cell on the bounds' top layer but standing above them is
     * stripped all the same;</li>
     * <li>two recorded 【状态牌】 text displays at one spot both stay, each paired with one of the two entities there;</li>
     * <li>two recorded 【规则】 entity triggers at one spot with one interaction box there: one keeps it, the other counts
     * as gone;</li>
     * <li>the only 【试炼宝库】 recorded as a trigger without a block (vaults bind to blocks only): the install goes on,
     * warns, and places a stand-in vault.</li>
     * </ul>
     */
    @GameTest(maxTicks = 60000)
    public void reconcilingPairsOneToOneAndReachesPastTheBounds(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var directory = scratch(server, "lobby-install-reconcile");
        var storage = new LobbyStorage(directory);
        var key = testKey();
        Path pack;
        Point texts, rules, vault;
        double aboveX, aboveY, aboveZ;
        try (var in = LobbyInstall.Source.builtIn().open()) {
            var contents = PackFile.read(in, PackLimits.forServer(MAX_SIZE));
            var plan = contents.plan();
            var bounds = plan.bounds();
            var c = plan.points(LobbyFunction.LANDING_CENTRAL).getFirst().cell();
            texts = new Point(c.x() + .5, c.y() + 2.5, c.z() + .5, 0);
            rules = new Point(c.x() + .5, c.y() + 1, c.z() - 1.5, 0);
            vault = new Point(c.x() - 1.5, c.y(), c.z() + .5, 0);
            var tiles = new HashMap<>(contents.tiles());
            addEntity(tiles, tagged("minecraft:text_display", LobbyFunction.STATUS), texts.x(), texts.y(), texts.z());
            addEntity(tiles, tagged("minecraft:text_display", LobbyFunction.STATUS), texts.x(), texts.y(), texts.z());
            addEntity(tiles, tagged("minecraft:interaction", LobbyFunction.RULES), rules.x(), rules.y(), rules.z());
            // The tile holding the landing's column at the bounds' top layer; the display's pos is as high above its
            // cell as the sanitizer lets it be, past the bounds' top.
            var top = new Cell(c.x(), bounds.max().y(), c.z());
            var topKey = TileKey.of(top.x(), top.y(), top.z());
            if (!tiles.containsKey(topKey)) throw new IllegalStateException("The default pack has no tile at " + topKey);
            aboveX = top.x() + .5;
            aboveY = topKey.originY() + TileKey.SIZE + .5;
            aboveZ = top.z() + .5;
            if (aboveY < bounds.max().y() + 1) throw new IllegalStateException("The display must stand above the bounds");
            addEntityAt(tiles, topKey, tagged("minecraft:text_display", LobbyFunction.STATUS), aboveX, aboveY, aboveZ, top);
            var triggers = new ArrayList<>(plan.triggers().stream().filter(t -> t.function() != LobbyFunction.VAULT).toList());
            triggers.add(new Trigger(LobbyFunction.RULES, null, null, rules));
            triggers.add(new Trigger(LobbyFunction.RULES, null, null, rules));
            triggers.add(new Trigger(LobbyFunction.VAULT, null, null, vault));
            var textSlots = new ArrayList<>(plan.texts());
            textSlots.add(new TextSlot(LobbyFunction.STATUS, null, texts));
            textSlots.add(new TextSlot(LobbyFunction.STATUS, null, texts));
            var edited = new LobbyPlan(bounds, triggers, plan.models(), plan.points(), plan.zones(), plan.altarLights(), textSlots, plan.seats());
            pack = directory.resolve("packs/reconcile.rorlobby");
            PackFile.write(pack, contents.manifest(), edited, tiles);
        } catch (IOException | PackException e) {
            throw new IllegalStateException(e);
        }
        var install = new LobbyInstall(server, storage, LobbyInstall.Source.file(pack), 1, key, MAX_SIZE, OptionalInt.empty());
        var outcome = new AtomicReference<LobbyInstall.Outcome>();
        test.startSequence()
                .thenWaitUntil(() -> {
                    if (outcome.get() == null) install.tick(true).ifPresent(outcome::set);
                    test.assertTrue(outcome.get() != null, "Installing: " + install.placedTiles() + " tiles placed");
                })
                .thenExecute(() -> {
                    if (!(outcome.get() instanceof LobbyInstall.Outcome.Installed done)) throw new AssertionError("The pack installs: " + outcome.get());
                    try {
                        var level = done.handle().asLevel();
                        var plan = done.installation().plan();
                        var above = at(test, level, net.minecraft.world.entity.EntityTypes.TEXT_DISPLAY, aboveX, aboveY, aboveZ);
                        test.assertTrue(above.entityTags().stream().noneMatch(MarkerTags::ours), "The display above the bounds is stripped: " + above.entityTags());
                        var displays = level.getEntitiesOfClass(Entity.class, new AABB(texts.x(), texts.y(), texts.z(), texts.x(), texts.y(), texts.z()).inflate(.1),
                                e -> e.getType() == net.minecraft.world.entity.EntityTypes.TEXT_DISPLAY);
                        test.assertValueEqual(displays.size(), 2, "Both displays stand at one spot");
                        for (var d : displays)
                            test.assertValueEqual(d.entityTags(), Set.of(MarkerTags.FUNCTION + LobbyFunction.STATUS.id()), "Each recorded display keeps its tag");
                        test.assertValueEqual(plan.texts(LobbyFunction.STATUS).stream().filter(t -> t.sign() == null && t.anchor().equals(texts)).count(), 2L,
                                "Both display records stay: " + plan.texts(LobbyFunction.STATUS));
                        test.assertValueEqual(plan.triggers(LobbyFunction.RULES).stream().filter(t -> t.block() == null && t.anchor().equals(rules)).count(), 1L,
                                "One interaction box keeps one record: " + plan.triggers(LobbyFunction.RULES));
                        var box = at(test, level, net.minecraft.world.entity.EntityTypes.INTERACTION, rules.x(), rules.y(), rules.z());
                        test.assertValueEqual(box.entityTags(), Set.of(MarkerTags.FUNCTION + LobbyFunction.RULES.id()), "The box keeps its tag");
                        test.assertTrue(done.warnings().stream().anyMatch(p -> p.kind() == ProblemKind.MARKER && p.function() == LobbyFunction.RULES
                                && p.message().contains("安装后不在了")), "The record left without an entity is reported: " + done.warnings());
                        test.assertTrue(done.fallbacks().functions().contains(LobbyFunction.VAULT), "The vault gets a stand-in: " + done.fallbacks().functions());
                        test.assertTrue(plan.triggers(LobbyFunction.VAULT).stream().allMatch(t -> t.block() != null), "Only block vaults are recorded: " + plan.triggers(LobbyFunction.VAULT));
                        test.assertTrue(done.warnings().stream().anyMatch(p -> p.kind() == ProblemKind.MARKER && p.function() == LobbyFunction.VAULT
                                && p.message().contains("安装后不在了")), "The blockless vault record is reported: " + done.warnings());
                        test.assertTrue(done.warnings().stream().anyMatch(p -> p.kind() == ProblemKind.MARKER && p.function() == LobbyFunction.STATUS
                                && p.message().contains("不在大厅包记录的功能里")), "Stripping the display above is reported: " + done.warnings());
                    } finally {
                        done.chunks().close();
                        done.handle().delete();
                        deleteRecursively(directory);
                    }
                })
                .thenSucceed();
    }
    /** Adds {@code nbt} to tile {@code tileKey}, standing at world ({@code x}, {@code y}, {@code z}), cut by world cell {@code cell}. */
    private static void addEntityAt(Map<TileKey, CompoundTag> tiles, TileKey tileKey, CompoundTag nbt, double x, double y, double z, Cell cell) {
        var tile = tiles.get(tileKey).copy();
        var pos = new ListTag();
        pos.add(DoubleTag.valueOf(x - tileKey.originX()));
        pos.add(DoubleTag.valueOf(y - tileKey.originY()));
        pos.add(DoubleTag.valueOf(z - tileKey.originZ()));
        var blockPos = new ListTag();
        blockPos.add(IntTag.valueOf(cell.x() - tileKey.originX()));
        blockPos.add(IntTag.valueOf(cell.y() - tileKey.originY()));
        blockPos.add(IntTag.valueOf(cell.z() - tileKey.originZ()));
        var entry = new CompoundTag();
        entry.put("pos", pos);
        entry.put("blockPos", blockPos);
        entry.put("nbt", nbt);
        var entities = tile.getListOrEmpty("entities").copy();
        entities.add(entry);
        tile.put("entities", entities);
        tiles.put(tileKey, tile);
    }
    private static CompoundTag tagged(String id, LobbyFunction f) {
        var nbt = new CompoundTag();
        nbt.putString("id", id);
        var tags = new ListTag();
        tags.add(StringTag.valueOf(MarkerTags.FUNCTION + f.id()));
        nbt.put("Tags", tags);
        return nbt;
    }
    /** Adds {@code nbt} to the tile holding world position ({@code x}, {@code y}, {@code z}). */
    private static void addEntity(Map<TileKey, CompoundTag> tiles, CompoundTag nbt, double x, double y, double z) {
        int bx = (int) Math.floor(x), by = (int) Math.floor(y), bz = (int) Math.floor(z);
        var tileKey = TileKey.of(bx, by, bz);
        var original = tiles.get(tileKey);
        if (original == null) throw new IllegalStateException("The default pack has no tile at " + tileKey);
        var tile = original.copy();
        var pos = new ListTag();
        pos.add(DoubleTag.valueOf(x - tileKey.originX()));
        pos.add(DoubleTag.valueOf(y - tileKey.originY()));
        pos.add(DoubleTag.valueOf(z - tileKey.originZ()));
        var blockPos = new ListTag();
        blockPos.add(IntTag.valueOf(bx - tileKey.originX()));
        blockPos.add(IntTag.valueOf(by - tileKey.originY()));
        blockPos.add(IntTag.valueOf(bz - tileKey.originZ()));
        var entry = new CompoundTag();
        entry.put("pos", pos);
        entry.put("blockPos", blockPos);
        entry.put("nbt", nbt);
        var entities = tile.getListOrEmpty("entities").copy();
        entities.add(entry);
        tile.put("entities", entities);
        tiles.put(tileKey, tile);
    }
    /** The entity of {@code type} nearest ({@code x}, {@code y}, {@code z}), within half a block. */
    private static Entity at(GameTestHelper test, net.minecraft.server.level.ServerLevel level, net.minecraft.world.entity.EntityType<?> type,
            double x, double y, double z) {
        var found = level.getEntitiesOfClass(Entity.class, new AABB(x, y, z, x, y, z).inflate(.5), e -> e.getType() == type).stream()
                .min(Comparator.comparingDouble(e -> e.position().distanceToSqr(x, y, z)));
        test.assertTrue(found.isPresent(), "A " + type + " at " + x + " " + y + " " + z);
        return found.orElseThrow();
    }

    /** Publishing refuses the same binding up front: a villager goes into the pack, but carries no function. */
    @GameTest
    public void publishingRefusesTriggersOnEntitiesInstallingRemoves(GameTestHelper test) {
        var level = test.getLevel();
        var at = test.absolutePos(new BlockPos(1, 1, 1));
        level.setBlockAndUpdate(at.below(), Blocks.STONE.defaultBlockState());
        var villager = test.spawn(net.minecraft.world.entity.EntityTypes.VILLAGER, new BlockPos(1, 1, 1));
        villager.setNoAi(true);
        villager.addTag(MarkerTags.FUNCTION + LobbyFunction.RULES.id());
        var area = new Box(new Cell(at.getX() - 1, at.getY() - 1, at.getZ() - 1), new Cell(at.getX() + 1, at.getY() + 2, at.getZ() + 1));
        var scan = MarkerScan.scan(level, area, OptionalInt.empty(), MAX_SIZE);
        test.assertTrue(scan.problems().stream().anyMatch(p -> p.kind() == ProblemKind.MARKER && p.severity() == Severity.ERROR
                && p.function() == LobbyFunction.RULES && p.message().contains("minecraft:villager") && p.message().contains("生物会走动")),
                "The villager binding is an error: " + scan.problems());
        test.assertTrue(scan.plan() == null || scan.plan().triggers(LobbyFunction.RULES).isEmpty(), "…and not a trigger");
        villager.discard();
        test.succeed();
    }

    /**
     * Issue #168: what players sit on is told by Java type ({@code LobbyInteractive.seatType}: cushions, every boat and
     * raft, the plain minecart), what a pack carries by a fixed id list. A boat a later version adds would be a seat
     * the wand binds and installing drops; every seat type must be packable. One instance of each registered type,
     * never added to the level.
     */
    @GameTest
    public void everySeatTypeIsPackable(GameTestHelper test) {
        var level = test.getLevel();
        var seats = new TreeSet<String>();
        var missing = new TreeSet<String>();
        for (var type : net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE) {
            var entity = type.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
            if (entity == null || !dev.rushorrot.protection.LobbyInteractive.seatType(entity)) continue;
            var id = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
            seats.add(id);
            if (!TileSanitizer.PACKABLE_ENTITIES.contains(id)) missing.add(id);
        }
        test.assertTrue(seats.containsAll(Set.of("minecraft:cushion", "minecraft:oak_boat", "minecraft:bamboo_raft", "minecraft:minecart")),
                "The seat types are found: " + seats);
        test.assertTrue(missing.isEmpty(), "Seat types a pack cannot carry: " + missing);
        test.succeed();
    }

    @GameTest
    public void startupCleanupKeepsOnlyTheCurrentAndLoadedLobbies(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var root = scratch(server, "lobby-cleanup");
        var dimensions = LobbyDimension.namespaceFolder(root);
        try {
            for (var name : List.of("lobby_1/region", "lobby_3/region", "lobby_4", "workshop_draft/region", "round_x/overworld"))
                Files.createDirectories(dimensions.resolve(name));
            Files.writeString(dimensions.resolve("lobby_1/region/r.0.0.mca"), "old");
            var storage = new LobbyStorage(root.resolve("rush_or_rot/lobby"));
            Files.createDirectories(storage.installed(7).getParent());
            Files.writeString(storage.installed(7), "copy");
            Files.writeString(storage.staging(9), "cut short");

            int highest = storage.cleanup(root, OptionalInt.of(3), Set.of("lobby_4"));
            test.assertValueEqual(highest, 7, "The highest sequence counts installed copies too, so numbers are never reused");
            test.assertFalse(Files.exists(dimensions.resolve("lobby_1")), "A stale lobby is deleted");
            test.assertTrue(Files.isDirectory(dimensions.resolve("lobby_3/region")), "The current lobby is kept");
            test.assertTrue(Files.isDirectory(dimensions.resolve("lobby_4")), "A loaded dimension is never deleted");
            test.assertTrue(Files.isDirectory(dimensions.resolve("workshop_draft/region")) && Files.isDirectory(dimensions.resolve("round_x/overworld")),
                    "Other dimensions are not the lobby's to delete");
            test.assertFalse(Files.exists(storage.staging(9)), "A staging copy an interrupted install left is deleted");
            test.assertTrue(Files.exists(storage.installed(7)), "Installed copies stay");

            test.assertValueEqual(storage.cleanup(root, OptionalInt.empty(), Set.of()), 7, "Without a current lobby every lobby goes");
            test.assertFalse(Files.exists(dimensions.resolve("lobby_3")) || Files.exists(dimensions.resolve("lobby_4")), "Every lobby directory is gone");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } finally {
            deleteRecursively(root);
        }
        test.succeed();
    }

    private static Path scratch(MinecraftServer server, String name) {
        try {
            return Files.createDirectories(server.getWorldPath(LevelResource.ROOT).resolve("ror-test").resolve(name + "-" + UUID.randomUUID()))
                    .toAbsolutePath().normalize();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ResourceKey<Level> testKey() {
        return ResourceKey.create(Registries.DIMENSION,
                Identifier.fromNamespaceAndPath("rush_or_rot_test", "lobby_" + UUID.randomUUID().toString().replace("-", "")));
    }

    private static void deleteRecursively(Path directory) {
        try (var walk = Files.walk(directory)) {
            for (var path : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // A leftover test directory is harmless.
        }
    }
}
