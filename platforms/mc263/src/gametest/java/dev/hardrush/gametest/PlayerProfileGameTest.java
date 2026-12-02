package dev.hardrush.gametest;

import dev.hardrush.HardRushProperties;
import com.mojang.authlib.GameProfile;
import dev.hardrush.core.config.GameMode;
import dev.hardrush.core.config.RulesConfig;
import dev.hardrush.core.round.Participant;
import dev.hardrush.core.round.ParticipantRole;
import dev.hardrush.core.round.PauseReason;
import dev.hardrush.core.round.RoundPhase;
import dev.hardrush.core.round.RoundSnapshot;
import dev.hardrush.player.PlayerProfiles;
import dev.hardrush.player.ProfileJournal;
import dev.hardrush.player.ProfileTagged;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

/** Server-only fixtures; no graphical clients, screenshots or computer-use interaction. */
public final class PlayerProfileGameTest {
    /** Only fixture terrain: fresh admission now requires a real loaded safe standing volume. */
    private static void fixtureStanding(GameTestHelper test, Vec3 position) {
        var pos = net.minecraft.core.BlockPos.containing(position); var level = test.getLevel();
        level.getChunkAt(pos).setBlockState(pos.below(), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 2);
        level.getChunkAt(pos).setBlockState(pos, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
        level.getChunkAt(pos).setBlockState(pos.above(), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
    }
    private enum CelebrationBody { MONSTER, DEAD, LOBBY }

    @GameTest(maxTicks = 2000)
    public void gatheredMonsterKeepsItsBodyAndIsSealedOnReturn(GameTestHelper test) {
        celebrationBody(test, CelebrationBody.MONSTER);
    }

    @GameTest(maxTicks = 2000)
    public void celebrationDeathRespawnsAsSpectatorWithoutCompetitiveRevival(GameTestHelper test) {
        celebrationBody(test, CelebrationBody.DEAD);
    }

    @GameTest(maxTicks = 2000)
    public void lobbyVisitorBodyNeverTouchesItsSealedSuspension(GameTestHelper test) {
        celebrationBody(test, CelebrationBody.LOBBY);
    }

    private static void celebrationBody(GameTestHelper test, CelebrationBody kind) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = test.makeMockServerPlayerInLevel();
        var body = new ServerPlayer[]{player};
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(2, 3, 2)));
        fixtureStanding(test, position);
        var root = server.getWorldPath(LevelResource.ROOT).resolve("hardrush/profile-tests/" + UUID.randomUUID());
        var profiles = new PlayerProfiles(server, root, test::getLevel, () -> position);
        var initial = round(UUID.randomUUID(), 1, player, GameMode.NORMAL);
        var celebrating = new RoundSnapshot(initial.roundId(), initial.sequence(), initial.seed(), initial.version(), initial.rules(),
                RoundPhase.CELEBRATING, PauseReason.SETTLED, 123, 90_000_000_000L, initial.participants(), false, false,
                new dev.hardrush.core.round.RoundResult(dev.hardrush.core.round.RoundResult.Kind.COMPLETED, player.getUUID(), "verified fixture"));
        var next = round(UUID.randomUUID(), 2, player, GameMode.NORMAL);
        profiles.onLogin(player); profiles.tick(initial);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), initial), "Source profile verified"))
                .thenExecute(() -> {
                    if (kind != CelebrationBody.LOBBY) {
                        test.assertTrue(profiles.admit(player, initial, test.getLevel(), position, l -> l == test.getLevel()), "Committed initial admission");
                    }
                    player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 23));
                    player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
                    if (kind == CelebrationBody.MONSTER) dev.hardrush.monster.MonsterRoles.select(player, "skeleton");
                    switch (kind) {
                        case MONSTER -> {
                            profiles.moveIntoCelebration(player, test.getLevel(), position, 90);
                            test.assertTrue(dev.hardrush.monster.MonsterRoles.isMonster(player), "Gathered monster keeps its form");
                            test.assertFalse(PlayerProfiles.isLocked(player), "Gathered body stays playable");
                        }
                        case DEAD -> {
                            player.setHealth(0);
                            body[0] = profiles.respawnInCelebration(player, celebrating, test.getLevel(), position, 0, GameType.SPECTATOR);
                            test.assertTrue(body[0] != player && body[0].isAlive() && body[0].isSpectator(), "Dead body is natively replaced by a spectator");
                        }
                        case LOBBY -> {
                            body[0] = profiles.enterCelebrationAsGuest(player, celebrating, test.getLevel(), position, 0, GameType.SURVIVAL);
                            test.assertTrue(body[0].getInventory().isEmpty() && body[0].getItemBySlot(EquipmentSlot.CHEST).isEmpty(), "Visitor starts empty-handed");
                            test.assertValueEqual(body[0].gameMode.getGameModeForPlayer(), GameType.SURVIVAL, "Visitor is a survival body");
                        }
                    }
                    test.assertTrue(profiles.isReady(player.getUUID(), celebrating), "Celebration body keeps its verified generation");
                    // This fixture's local service is not installed, so static lock/save checks only apply to real bodies here;
                    // the installed runtime path for visitors is covered by the celebration regression.
                    if (kind == CelebrationBody.MONSTER) test.assertFalse(PlayerProfiles.isLocked(body[0]), "Celebration body is not locked");
                    test.assertValueEqual(celebrating.participants(), initial.participants(), "Ceremony has no competitive identity/life transition");
                    body[0] = profiles.finishCelebration(body[0], celebrating);
                    profiles.tick(celebrating);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), celebrating), "Lobby suspension verified"))
                .thenExecute(() -> {
                    test.assertFalse(dev.hardrush.monster.MonsterRoles.isMonster(body[0]), "Lobby body has no monster form");
                    test.assertFalse(body[0].isSpectator(), "Lobby body is never a spectator");
                    test.assertTrue(body[0].getItemBySlot(EquipmentSlot.CHEST).isEmpty() && body[0].getInventory().isEmpty(), "Lobby shows no celebration gear");
                    profiles.tick(next);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), next), "Next generation verified"))
                .thenExecute(() -> {
                    try {
                        var bytes = new ProfileJournal(root).archived(player.getUUID(), java.util.Optional.of(new ProfileJournal.Generation(initial.roundId(), 1)));
                        var archived = net.minecraft.nbt.NbtIo.readCompressed(new java.io.ByteArrayInputStream(bytes), net.minecraft.nbt.NbtAccounter.create(16 * 1024 * 1024));
                        boolean diamonds = archived.getListOrEmpty("Inventory").toString().contains("minecraft:diamond\"");
                        // A real body is sealed as it left the celebration; a guest never replaces its sealed suspension.
                        test.assertValueEqual(diamonds, kind == CelebrationBody.MONSTER, "Archive reflects only a real gathered body");
                        profiles.close();
                    } catch (Exception error) { throw new IllegalStateException(error); }
                    ((ProfileTagged) body[0]).hardrush$isolated(false);
                    server.getPlayerList().remove(body[0]);
                }).thenSucceed();
    }
    @GameTest(maxTicks = 1000)
    public void preparedResetSnapshotRecoversWithoutResettingAgain(GameTestHelper test) {
        recoverPersistedReset(test, ProfileJournal.Phase.PREPARED);
    }

    @GameTest(maxTicks = 1000)
    public void appliedResetSnapshotRecoversWithoutResettingAgain(GameTestHelper test) {
        recoverPersistedReset(test, ProfileJournal.Phase.APPLIED);
    }

    @GameTest(maxTicks = 1000)
    public void verifiedResetSnapshotRecoversAnOlderVanillaMarkerWithoutResettingAgain(GameTestHelper test) {
        recoverPersistedReset(test, ProfileJournal.Phase.VERIFIED);
    }

    private static void recoverPersistedReset(GameTestHelper test, ProfileJournal.Phase phase) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = test.makeMockServerPlayerInLevel();
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1)));
        fixtureStanding(test, position);
        var root = server.getWorldPath(LevelResource.ROOT).resolve("hardrush/profile-tests/" + UUID.randomUUID());
        var round = round(UUID.randomUUID(), 1, player, GameMode.NORMAL);
        var generation = new ProfileJournal.Generation(round.roundId(), round.sequence());
        String suspension = UUID.randomUUID().toString();
        player.getInventory().setItem(0, new ItemStack(Items.EMERALD, 11));
        var originalOutput = net.minecraft.world.level.storage.TagValueOutput.createWithContext(net.minecraft.util.ProblemReporter.DISCARDING, player.registryAccess());
        player.saveWithoutId(originalOutput);
        var original = originalOutput.buildResult().copy();
        PlayerProfiles.resetForNewRound(player, generation);
        ((ProfileTagged) player).hardrush$suspensionId(suspension);
        var resetOutput = net.minecraft.world.level.storage.TagValueOutput.createWithContext(net.minecraft.util.ProblemReporter.DISCARDING, player.registryAccess());
        player.saveWithoutId(resetOutput);
        var reset = resetOutput.buildResult().copy();
        reset.putBoolean("hardrush_fresh_profile", true);
        // Models a native player file older than the conversion's already durable target snapshot.
        player.load(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, player.registryAccess(), original));
        ((ProfileTagged) player).hardrush$clearLoadedProfile();
        var seed = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                var journal = new ProfileJournal(root);
                var oldBytes = new java.io.ByteArrayOutputStream();
                net.minecraft.nbt.NbtIo.writeCompressed(original, oldBytes);
                journal.prepare(player.getUUID(), java.util.Optional.empty(), generation, oldBytes.toByteArray());
                var resetBytes = new java.io.ByteArrayOutputStream();
                net.minecraft.nbt.NbtIo.writeCompressed(reset, resetBytes);
                journal.suspend(player.getUUID(), generation, resetBytes.toByteArray());
                if (phase != ProfileJournal.Phase.PREPARED) journal.advance(player.getUUID(), generation, ProfileJournal.Phase.PREPARED, ProfileJournal.Phase.APPLIED);
                if (phase == ProfileJournal.Phase.VERIFIED) journal.advance(player.getUUID(), generation, ProfileJournal.Phase.APPLIED, ProfileJournal.Phase.VERIFIED);
            } catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
        });
        var profiles = new PlayerProfiles(server, root, test::getLevel, () -> position);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(seed.isDone(), "Previous writer's target snapshot is durable"))
                .thenExecute(() -> { seed.join(); profiles.onLogin(player); profiles.tick(round); })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), round), "Existing reset snapshot recovered and verified"))
                .thenExecute(() -> {
                    test.assertValueEqual(((ProfileTagged) player).hardrush$suspensionId(), suspension, "Recovery reuses the exact reset identity instead of resetting again");
                    test.assertTrue(player.getInventory().isEmpty(), "Older vanilla inventory cannot leak into recovered fresh life");
                    test.assertTrue(PlayerProfiles.isLocked(player), "Profile verification alone does not admit gameplay");
                    test.assertTrue(profiles.admit(player, round, test.getLevel(), position, level -> level == test.getLevel()), "Committed participant may enter the recovered fresh life");
                    test.assertTrue(player.getInventory().isEmpty(), "Fresh admission keeps the recovered empty inventory");
                    try {
                        test.assertValueEqual(new ProfileJournal(root).transition(player.getUUID()).orElseThrow().phase(), ProfileJournal.Phase.VERIFIED, "Recovery completes the same generation");
                        profiles.close();
                    } catch (Exception error) { throw new IllegalStateException(error); }
                    server.getPlayerList().remove(player);
                }).thenSucceed();
    }

    @GameTest(maxTicks = 1000)
    public void preparedConversionWithoutTargetSnapshotRetainsQuarantineAndOldInventory(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = test.makeMockServerPlayerInLevel();
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1)));
        fixtureStanding(test, position);
        var root = server.getWorldPath(LevelResource.ROOT).resolve("hardrush/profile-tests/" + UUID.randomUUID());
        var round = round(UUID.randomUUID(), 1, player, GameMode.NORMAL);
        player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 13));
        var generation = new ProfileJournal.Generation(round.roundId(), round.sequence());
        var seed = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try { new ProfileJournal(root).prepare(player.getUUID(), java.util.Optional.empty(), generation, new byte[]{7}); }
            catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
        });
        var profiles = new PlayerProfiles(server, root, test::getLevel, () -> position);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(seed.isDone(), "Interrupted PREPARED boundary is durable"))
                .thenExecute(() -> { seed.join(); profiles.onLogin(player); profiles.tick(round); })
                .thenWaitUntil(() -> test.assertTrue(profiles.failure(player.getUUID()).isPresent(), "Uncertain conversion fails closed"))
                .thenExecute(() -> {
                    test.assertTrue(!profiles.isReady(player.getUUID(), round) && PlayerProfiles.isLocked(player), "Uncertain player stays locked in the lobby");
                    test.assertTrue(!profiles.admit(player, round, test.getLevel(), position, level -> level == test.getLevel()), "An already committed participant cannot bypass quarantine");
                    test.assertTrue(player.getInventory().getItem(0).is(Items.DIAMOND) && player.getInventory().getItem(0).getCount() == 13, "Recovery does not repeat a destructive reset");
                    try {
                        test.assertValueEqual(new ProfileJournal(root).transition(player.getUUID()).orElseThrow().phase(), ProfileJournal.Phase.PREPARED, "Uncertainty never advances to APPLIED");
                        try { profiles.close(); }
                        catch (java.io.IOException expected) { test.assertTrue(expected.getMessage().contains("后台写入失败"), "Failed conversion prevents a clean stop marker"); }
                    } catch (Exception error) { throw new IllegalStateException(error); }
                    ((ProfileTagged) player).hardrush$isolated(false);
                    server.getPlayerList().remove(player);
                }).thenSucceed();
    }

    /** A failed round returns deployed monsters to the peaceful lobby; the next tick must not rebuild a monster there. */
    @GameTest(maxTicks = 100)
    public void lobbyReturnLeavesMonsterFormBeforeThePeacefulLobby(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = MonsterRoleGameTest.actor(test);
        var position = player.position();
        var difficulty = server.getWorldData().getDifficulty();
        var profiles = new PlayerProfiles(server, server.getWorldPath(LevelResource.ROOT)
                .resolve("hardrush/profile-tests/" + UUID.randomUUID()), test::getLevel, () -> position);
        try {
            dev.hardrush.monster.MonsterRoles.select(player, "zombie");
            test.assertTrue(dev.hardrush.monster.MonsterRoles.isMonster(player), "Fixture deploys a monster");
            server.setDifficulty(net.minecraft.world.Difficulty.PEACEFUL, true);
            profiles.returnToLobby(player);
            test.assertFalse(dev.hardrush.monster.MonsterRoles.isMonster(player), "Lobby return leaves the monster form");
            test.assertTrue(dev.hardrush.disguise.MonsterDisguise.status(player).startsWith("disguise=off"),
                    "Lobby return clears the observer disguise");
            dev.hardrush.monster.MonsterRoles.tick(server);
            dev.hardrush.disguise.MonsterDisguise.tick(server);
            profiles.close();
        } catch (Exception error) { throw new IllegalStateException(error); }
        finally {
            server.setDifficulty(difficulty, true);
            ((ProfileTagged) player).hardrush$isolated(false);
            MonsterRoleGameTest.remove(player);
        }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void connectedSuspensionMovesNativePlayerMembershipBeforeWorldRelease(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = test.makeMockServerPlayerInLevel();
        var previous = server.getLevel(net.minecraft.world.level.Level.NETHER);
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1)));
        fixtureStanding(test, position);
        var profiles = new PlayerProfiles(server, server.getWorldPath(LevelResource.ROOT)
                .resolve("hardrush/profile-tests/" + UUID.randomUUID()), test::getLevel, () -> position);
        try {
            player.teleportTo(previous, .5, 128, .5, java.util.Set.of(), 0, 0, true);
            test.assertTrue(previous.players().contains(player), "Native source dimension owns the connected player before suspension");
            profiles.returnToLobby(player);
            test.assertTrue(player.level() == test.getLevel(), "Connected suspension moves the player into the lobby");
            test.assertFalse(previous.players().contains(player), "The native source player list is evacuated before any close gate");
            test.assertTrue(test.getLevel().players().contains(player), "Vanilla teleport registers the player in the destination list");
            profiles.returnToLobby(player);
            test.assertFalse(previous.players().contains(player), "Repeated suspension cannot restore stale source membership");
            profiles.close();
        } catch (Exception error) { throw new IllegalStateException(error); }
        finally {
            ((ProfileTagged) player).hardrush$isolated(false);
            server.getPlayerList().remove(player);
        }
        test.succeed();
    }

    @GameTest(maxTicks = 100)
    public void shutdownRejectsAProfileWriteFailureBeforeItsMainThreadCallback(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = test.makeMockServerPlayerInLevel();
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1)));
        fixtureStanding(test, position);
        var root = server.getWorldPath(LevelResource.ROOT).resolve("hardrush/profile-tests/" + UUID.randomUUID());
        var blockedPlayerDirectory = root.resolve(player.getUUID().toString());
        try {
            java.nio.file.Files.createDirectories(root);
            java.nio.file.Files.writeString(blockedPlayerDirectory, "retain-this-failed-profile-fixture");
        } catch (java.io.IOException error) { throw new IllegalStateException(error); }
        var heldCallbacks = new java.util.ArrayDeque<Runnable>();
        var profiles = new PlayerProfiles(server, root, test::getLevel, () -> position, heldCallbacks::add);
        try {
            profiles.onLogin(player);
            profiles.tick(round(UUID.randomUUID(), 1, player, GameMode.NORMAL));
            // Explicitly hold callbacks: a completed future may otherwise run whenComplete inline on this thread.
            test.assertTrue(profiles.failure(player.getUUID()).isEmpty(), "Main-thread failure callback has not run before shutdown starts");
            boolean refused = false;
            try { profiles.close(); }
            catch (java.io.IOException expected) { refused = expected.getMessage().contains("后台写入失败"); }
            test.assertTrue(refused, "A drained failed archive write forbids a normal-stop success even before its callback runs");
            test.assertValueEqual(java.nio.file.Files.readString(blockedPlayerDirectory), "retain-this-failed-profile-fixture",
                    "A failed player directory remains intact for recovery");
        } catch (Exception error) { throw new IllegalStateException(error); }
        finally {
            ((ProfileTagged) player).hardrush$isolated(false);
            server.getPlayerList().remove(player);
        }
        test.succeed();
    }

    @GameTest(maxTicks = 1000)
    public void celebrationReconnectRestoresOneSuspensionAndClosesTheOldContainer(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = test.makeMockServerPlayerInLevel();
        var lobby = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1)));
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(4, 2, 4)));
        fixtureStanding(test, position);
        var root = server.getWorldPath(LevelResource.ROOT).resolve("hardrush/profile-tests/" + UUID.randomUUID());
        var profiles = new PlayerProfiles(server, root, test::getLevel, () -> lobby);
        var initial = round(UUID.randomUUID(), 1, player, GameMode.NORMAL);
        var celebrating = new RoundSnapshot(initial.roundId(), initial.sequence(), initial.seed(), initial.version(), initial.rules(),
                RoundPhase.CELEBRATING, PauseReason.SETTLED, 123_000_000_000L, 500_000_000_000L,
                initial.participants(), false, false, new dev.hardrush.core.round.RoundResult(
                        dev.hardrush.core.round.RoundResult.Kind.COMPLETED, player.getUUID(), "可信首龙攻击"));
        var shared = new net.minecraft.world.SimpleContainer(27);
        shared.setItem(0, new ItemStack(Items.EMERALD, 5));
        profiles.onLogin(player);
        profiles.tick(initial);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), initial), "Initial profile ready"))
                .thenExecute(() -> {
                    test.assertTrue(!profiles.admitCelebration(player, celebrating, test.getLevel(), position, level -> level == test.getLevel()),
                            "A fresh lobby entrant cannot be admitted to a finished round");
                    test.assertTrue(profiles.admit(player, initial, test.getLevel(), position, level -> level == test.getLevel()), "Human entered during the live race");
                    player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
                    player.containerMenu = net.minecraft.world.inventory.ChestMenu.threeRows(42, player.getInventory(), shared);
                    player.containerMenu.setCarried(new ItemStack(Items.GOLD_INGOT, 2));
                    profiles.returnToLobby(player);
                    test.assertTrue(player.containerMenu == player.inventoryMenu && player.inventoryMenu.getCarried().isEmpty(),
                            "Suspension closes the old container synchronously before world evacuation");
                    test.assertTrue(shared.getItem(0).is(Items.EMERALD) && shared.getItem(0).getCount() == 5,
                            "Shared chest contents remain in their old world rather than entering the player snapshot");
                    profiles.tick(celebrating);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), celebrating), "Same-round celebration suspension is durable"))
                .thenExecute(() -> {
                    test.assertTrue(profiles.admitCelebration(player, celebrating, test.getLevel(), lobby, level -> level == test.getLevel()),
                            "An existing active human may restore to inspect celebration results");
                    test.assertTrue(!PlayerProfiles.isLocked(player) && player.position().distanceTo(position) < .01,
                            "Celebration restoration unlocks movement at the original same-round position");
                    test.assertTrue(player.getInventory().getItem(0).is(Items.DIAMOND) && player.getInventory().getItem(0).getCount() == 3,
                            "One same-round human inventory is restored");
                    test.assertTrue(player.inventoryMenu.getCarried().is(Items.GOLD_INGOT) && player.inventoryMenu.getCarried().getCount() == 2,
                            "The captured cursor stack is restored once after its old menu was closed");
                    test.assertValueEqual(celebrating.challengeNanos(), 123_000_000_000L, "Profile restoration does not mutate settled race time");
                    profiles.returnToLobby(player);
                    profiles.tick(celebrating);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), celebrating), "Second suspension is durable"))
                .thenExecute(() -> {
                    test.assertTrue(profiles.admitCelebration(player, celebrating, test.getLevel(), lobby, level -> level == test.getLevel()), "Repeated celebration reentry stays in this life");
                    test.assertTrue(player.inventoryMenu.getCarried().getCount() == 2, "Repeated suspension cannot duplicate the cursor item");
                    try { profiles.close(); } catch (Exception error) { throw new IllegalStateException(error); }
                    server.getPlayerList().remove(player);
                }).thenSucceed();
    }

    @GameTest(maxTicks = 1200)
    public void resetSuspensionReconnectAndThreeOfflineRounds(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = test.makeMockServerPlayerInLevel();
        var lobbyPosition = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1)));
        fixtureStanding(test, lobbyPosition);
        var spawnPosition = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(4, 2, 4)));
        fixtureStanding(test, spawnPosition);
        var root = server.getWorldPath(LevelResource.ROOT).resolve("hardrush/profile-tests/" + UUID.randomUUID());
        var profiles = new PlayerProfiles(server, root, test::getLevel, () -> lobbyPosition);
        var first = round(UUID.randomUUID(), 1, player, GameMode.NORMAL);
        var fourth = round(UUID.randomUUID(), 4, player, GameMode.NORMAL);
        var progress = server.getAdvancements().get(Identifier.parse("minecraft:story/mine_stone"));
        var criterion = progress.value().criteria().keySet().iterator().next();
        player.getInventory().setItem(0, new ItemStack(Items.EMERALD, 7));
        player.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
        player.getEnderChestInventory().setItem(0, new ItemStack(Items.DIAMOND, 9));
        player.inventoryMenu.setCarried(new ItemStack(Items.GOLD_INGOT, 2));
        player.inventoryMenu.getCraftSlots().setItem(0, new ItemStack(Items.OAK_LOG, 3));
        player.giveExperiencePoints(100);
        player.getFoodData().setFoodLevel(4);
        player.addEffect(new MobEffectInstance(MobEffects.POISON, 200, 0));
        player.getAbilities().mayfly = true;
        player.getAbilities().flying = true;
        player.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(.6);
        player.getAdvancements().award(progress, criterion);
        player.awardRecipes(server.getRecipeManager().getRecipes());
        player.awardStat(Stats.CUSTOM.get(Stats.JUMP), 11);
        profiles.onLogin(player);
        test.assertTrue(PlayerProfiles.isLocked(player), "Isolation opens before any asynchronous file result");
        test.assertTrue(!PlayerProfiles.allowVanillaSave(player), "Unsealed state cannot overwrite vanilla files with lobby coordinates");
        player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(
                ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS, player.blockPosition(), Direction.UP, 0));
        test.assertTrue(player.getInventory().getItem(0).is(Items.EMERALD), "An old item cannot be dropped during archive preparation");
        profiles.tick(first);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), first), "Archive/reset journal verified: " + profiles.failure(player.getUUID())))
                .thenExecute(() -> {
                    test.assertTrue(player.getInventory().isEmpty() && player.getEnderChestInventory().isEmpty(), "Cross-round inventory and ender storage cleared");
                    test.assertTrue(player.inventoryMenu.getCarried().isEmpty() && player.inventoryMenu.getCraftSlots().isEmpty(), "Cursor and crafting slots cleared");
                    test.assertValueEqual(player.totalExperience, 0, "Cross-round experience cleared");
                    test.assertTrue(player.getActiveEffects().isEmpty() && !player.getAbilities().mayfly && !player.getAbilities().flying, "Effects and flight privileges reset");
                    test.assertTrue(Math.abs(player.getAttribute(Attributes.MOVEMENT_SPEED).getBaseValue() - .1) < .00001,
                            "Human base movement matches vanilla float default");
                    test.assertValueEqual(player.getFoodData().getFoodLevel(), 20, "Human hunger restored");
                    test.assertTrue(!player.getAdvancements().getOrStartProgress(progress).hasProgress(), "Cross-round advancement cache cleared");
                    test.assertTrue(player.getRecipeBook().pack().known().isEmpty() && player.getRecipeBook().pack().highlight().isEmpty(), "Recipe and notification caches cleared");
                    test.assertValueEqual(player.getStats().getValue(Stats.CUSTOM.get(Stats.JUMP)), 11, "Cumulative vanilla statistics retained");
                    test.assertTrue(!profiles.admit(player, life(first, ParticipantRole.MONSTER_LOBBY, 1, true), test.getLevel(), spawnPosition, level -> level == test.getLevel()), "A monster identity cannot use human admission");
                    test.assertTrue(profiles.admit(player, first, test.getLevel(), spawnPosition, level -> level == test.getLevel()), "Committed normal human enters only after profile verification");
                    test.assertTrue(!PlayerProfiles.isLocked(player), "Admitted participant is unlocked");
                    player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
                    player.getEnderChestInventory().setItem(0, new ItemStack(Items.EMERALD, 5));
                    player.giveExperiencePoints(42);
                    player.setRespawnPosition(new ServerPlayer.RespawnConfig(LevelData.RespawnData.of(test.getLevel().dimension(), player.blockPosition(), 0, 0), false), false);
                    player.getAdvancements().award(progress, criterion);
                    test.assertTrue(!((ProfileTagged) player).hardrush$isolated(), "Admitted profile remains active before suspension: " + profiles.diagnostic(player.getUUID()));
                    profiles.returnToLobby(player);
                    profiles.returnToLobby(player);
                    profiles.tick(first);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), first), "Same-generation suspension is durable"))
                .thenExecute(() -> {
                    try {
                        var stored = new ProfileJournal(root).suspended(player.getUUID(), new ProfileJournal.Generation(first.roundId(), 1)).orElseThrow();
                        var snapshot = net.minecraft.nbt.NbtIo.readCompressed(new java.io.ByteArrayInputStream(stored), net.minecraft.nbt.NbtAccounter.defaultQuota());
                        test.assertTrue(snapshot.getListOrEmpty("Inventory").toString().contains("minecraft:diamond"),
                                "Durable same-round snapshot includes the current inventory: " + snapshot.getListOrEmpty("Inventory")
                                + "; fresh=" + snapshot.getBooleanOr("hardrush_fresh_profile", true)
                                + "; stored-id=" + snapshot.getStringOr("hardrush_suspension_id", "")
                                + "; live-id=" + ((ProfileTagged) player).hardrush$suspensionId()
                                + "; " + profiles.diagnostic(player.getUUID()));
                    } catch (java.io.IOException error) { throw new IllegalStateException(error); }
                    test.assertTrue(profiles.admit(player, first, test.getLevel(), lobbyPosition, level -> level == test.getLevel()), "Same-round reentry restores suspension");
                    test.assertTrue(player.getInventory().getItem(0).is(Items.DIAMOND) && player.getInventory().getItem(0).getCount() == 3, "Same-round inventory survives repeated lobby calls");
                    test.assertTrue(player.getEnderChestInventory().getItem(0).is(Items.EMERALD), "Same-round ender chest survives");
                    test.assertValueEqual(player.totalExperience, 42, "Same-round experience is preserved without duplicate advancement rewards");
                    test.assertTrue(player.getRespawnConfig() != null && player.position().distanceTo(spawnPosition) < .01, "Same-round bed configuration and original position survive");
                    test.assertTrue(player.getAdvancements().getOrStartProgress(progress).isDone(), "Same-round exact advancement state restored");
                    profiles.onDisconnect(player);
                    profiles.onLogin(player);
                    profiles.tick(fourth);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), fourth), "Offline player converts directly from round 1 to round 4: " + profiles.failure(player.getUUID())))
                .thenExecute(() -> {
                    test.assertTrue(player.getInventory().isEmpty() && player.getEnderChestInventory().isEmpty(), "No old item survives three offline rounds");
                    test.assertTrue(player.getRespawnConfig() == null && player.getActiveEffects().isEmpty(), "Old spawn and effects cannot leak");
                    test.assertTrue(!player.getAdvancements().getOrStartProgress(progress).hasProgress(), "No old advancement leaks");
                    test.assertValueEqual(((ProfileTagged) player).hardrush$generation().orElseThrow(),
                            new ProfileJournal.Generation(fourth.roundId(), 4), "Persisted player marker uses the new generation");
                    try {
                        var archive = new ProfileJournal(root).archived(player.getUUID(), java.util.Optional.of(new ProfileJournal.Generation(first.roundId(), 1)));
                        test.assertTrue(archive.length > 0, "Old first-round player state is sealed for recovery");
                        profiles.close();
                    } catch (Exception error) { throw new IllegalStateException(error); }
                    ((ProfileTagged) player).hardrush$isolated(false);
                    server.getPlayerList().remove(player);
                }).thenSucceed();
    }

    @GameTest(maxTicks = 100)
    public void loginCaptureBeforeConnectionHasNoNetworkingDependency(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = new ServerPlayer(server, test.getLevel(), new GameProfile(UUID.randomUUID(), "profile-login-test"), TestClients.information());
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1)));
        fixtureStanding(test, position);
        var profiles = new PlayerProfiles(server, server.getWorldPath(LevelResource.ROOT)
                .resolve("hardrush/profile-tests/" + UUID.randomUUID()), test::getLevel, () -> position);
        try {
            player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 2));
            player.inventoryMenu.setCarried(new ItemStack(Items.GOLD_INGOT, 3));
            profiles.onLogin(player);
            test.assertTrue(player.connection == null, "Fixture exercises the actual pre-connection stage");
            test.assertTrue(((ProfileTagged) player).hardrush$isolated(), "Connectionless login is already gated");
            test.assertTrue(player.position().distanceTo(position) < .01, "Login packet will initially use the safe lobby location");
            test.assertTrue(player.getInventory().getItem(0).is(Items.DIAMOND), "Old state remains intact until its archive is sealed");
            test.assertTrue(player.inventoryMenu.getCarried().is(Items.GOLD_INGOT), "Connectionless capture defers menu listeners until onConnected rather than sending recipe packets");
            profiles.close();
        } catch (Exception error) { throw new IllegalStateException(error); }
        test.succeed();
    }

    @GameTest(maxTicks = 1000)
    public void suspendedStopRestoresLatestStateInsteadOfOlderVanillaFile(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = test.makeMockServerPlayerInLevel();
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2)));
        fixtureStanding(test, position);
        var root = server.getWorldPath(LevelResource.ROOT).resolve("hardrush/profile-tests/" + UUID.randomUUID());
        var service = new PlayerProfiles[]{new PlayerProfiles(server, root, test::getLevel, () -> position)};
        var round = round(UUID.randomUUID(), 1, player, GameMode.NORMAL);
        var oldVanilla = new net.minecraft.nbt.CompoundTag[1];
        service[0].onLogin(player);
        service[0].tick(round);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(service[0].isReady(player.getUUID(), round), "Initial profile verified"))
                .thenExecute(() -> {
                    test.assertTrue(service[0].admit(player, round, test.getLevel(), position, level -> level == test.getLevel()), "Initial committed identity admitted");
                    player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
                    var output = net.minecraft.world.level.storage.TagValueOutput.createWithContext(net.minecraft.util.ProblemReporter.DISCARDING, player.registryAccess());
                    player.saveWithoutId(output);
                    oldVanilla[0] = output.buildResult().copy();
                    player.getInventory().setItem(1, new ItemStack(Items.IRON_INGOT, 7));
                    service[0].returnToLobby(player);
                })
                .thenWaitUntil(() -> test.assertTrue(service[0].isReady(player.getUUID(), round), "Latest suspension captured before stop"))
                .thenExecute(() -> {
                    try { service[0].close(); } catch (Exception error) { throw new IllegalStateException(error); }
                    // Models a vanilla playerdata checkpoint from before the lobby save was permitted.
                    player.load(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, player.registryAccess(), oldVanilla[0]));
                    test.assertTrue(player.getInventory().getItem(1).isEmpty(), "Fixture loaded an older vanilla inventory");
                    service[0] = new PlayerProfiles(server, root, test::getLevel, () -> position);
                    service[0].onLogin(player);
                    service[0].tick(round);
                })
                .thenWaitUntil(() -> test.assertTrue(service[0].isReady(player.getUUID(), round), "Persisted suspension wins over stale vanilla marker: " + service[0].failure(player.getUUID())))
                .thenExecute(() -> {
                    test.assertTrue(service[0].admit(player, round, test.getLevel(), position, level -> level == test.getLevel()), "Reopened normal identity restores durable snapshot");
                    test.assertTrue(player.getInventory().getItem(1).is(Items.IRON_INGOT) && player.getInventory().getItem(1).getCount() == 7, "Latest items survive a normal stop while isolated");
                    try { service[0].close(); } catch (Exception error) { throw new IllegalStateException(error); }
                    server.getPlayerList().remove(player);
                }).thenSucceed();
    }

    /** Issue 27: a book handed to a camp body is sealed with it, so neither a reconnect nor the next entry takes it back. */
    @GameTest(maxTicks = 1000)
    public void campBookSurvivesReconnectAndReentry(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = test.makeMockServerPlayerInLevel();
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2)));
        fixtureStanding(test, position);
        var profiles = new PlayerProfiles(server, server.getWorldPath(LevelResource.ROOT)
                .resolve("hardrush/profile-tests/" + UUID.randomUUID()), test::getLevel, () -> position);
        var round = round(UUID.randomUUID(), 1, player, GameMode.NORMAL);
        var port = new dev.hardrush.book.WrittenBookPort(server, (scope, id) -> true,
                new dev.hardrush.book.BookInventorySaver(server, () -> java.util.Optional.of(profiles)));
        var automatic = new dev.hardrush.core.api.OperationTag(round.roundId(), UUID.randomUUID(), 1);
        var manual = new dev.hardrush.core.api.OperationTag(round.roundId(), UUID.randomUUID(), 1);
        var book = HistoryBookGameTest.simpleBook("第 1 轮战报", "战绩");
        var delivery = new java.util.ArrayList<java.util.concurrent.CompletableFuture<dev.hardrush.core.api.OperationResult<dev.hardrush.core.api.BookPort.Delivery>>>();
        Runnable deliveredOnce = () -> test.assertTrue(delivery.getLast().isDone()
                && delivery.getLast().join().value().orElse(null) == dev.hardrush.core.api.BookPort.Delivery.DELIVERED,
                "Delivery acknowledged: " + (delivery.getLast().isDone() ? delivery.getLast().join() : "pending"));
        profiles.onLogin(player);
        profiles.tick(round);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), round), "Fresh camp body verified"))
                .thenExecute(() -> {
                    test.assertTrue(player.getInventory().isEmpty(), "A fresh life starts empty-handed");
                    delivery.add(port.deliver(automatic, player.getUUID(), book, dev.hardrush.core.api.BookPort.Copy.AUTOMATIC).toCompletableFuture());
                })
                .thenWaitUntil(deliveredOnce)
                .thenExecute(() -> delivery.add(port.deliver(automatic, player.getUUID(), book, dev.hardrush.core.api.BookPort.Copy.AUTOMATIC).toCompletableFuture()))
                .thenWaitUntil(deliveredOnce)
                .thenExecute(() -> {
                    test.assertValueEqual(historyBooks(player), 1, "Retrying the same delivery adds no second book");
                    profiles.onDisconnect(player);
                    profiles.onLogin(player);
                    profiles.tick(round);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), round), "Reconnected camp body verified: " + profiles.failure(player.getUUID())))
                .thenExecute(() -> {
                    test.assertValueEqual(historyBooks(player), 1, "The camp book survives a reconnect of a fresh body");
                    test.assertTrue(profiles.admit(player, round, test.getLevel(), position, level -> level == test.getLevel()), "Fresh life enters");
                    test.assertValueEqual(historyBooks(player), 1, "The fresh life enters with its camp book");
                    profiles.returnToLobby(player);
                    profiles.tick(round);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), round), "Resumed camp body verified"))
                .thenExecute(() -> delivery.add(port.deliver(manual, player.getUUID(), book, dev.hardrush.core.api.BookPort.Copy.MANUAL).toCompletableFuture()))
                .thenWaitUntil(deliveredOnce)
                .thenExecute(() -> {
                    test.assertValueEqual(historyBooks(player), 2, "A resumed camp body receives the library copy");
                    test.assertTrue(profiles.admit(player, round, test.getLevel(), position, level -> level == test.getLevel()), "Same-round life re-enters");
                    test.assertValueEqual(historyBooks(player), 2, "Re-entry restores the suspension with the camp book in it");
                    try { profiles.close(); } catch (Exception error) { throw new IllegalStateException(error); }
                    server.getPlayerList().remove(player);
                }).thenSucceed();
    }

    /** A monster or excluded camp body is rebuilt on every reconnect; its sealed camp book comes back each time. */
    @GameTest(maxTicks = 1000)
    public void campBookSurvivesMonsterAndExclusionRebuilds(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var fixture = new BookFixture(test, GameMode.HARDCORE);
        var player = fixture.player;
        var profiles = fixture.profiles;
        var monster = life(fixture.round, ParticipantRole.MONSTER_LOBBY, 1, true);
        var withdrawn = life(fixture.round, ParticipantRole.WITHDRAWN, 1, true);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), fixture.round), "Fresh camp body verified"))
                .thenExecute(() -> test.assertTrue(profiles.enterMonsterLobby(player, monster), "Camp body becomes a lobby monster"))
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), monster), "Monster lobby sealed"))
                .thenExecute(() -> fixture.deliver(fixture.automatic))
                .thenWaitUntil(fixture::delivered)
                .thenExecute(() -> fixture.reconnect(monster))
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), monster), "Reconnected monster verified"))
                .thenExecute(() -> test.assertTrue(profiles.enterMonsterLobby(player, monster), "Reconnect rebuilds the monster lobby"))
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), monster), "Rebuilt monster lobby sealed"))
                .thenExecute(() -> {
                    test.assertValueEqual(historyBooks(player), 1, "The monster keeps its camp book through the rebuild");
                    profiles.reconcileParticipationExit(player, withdrawn);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), withdrawn), "Withdrawn body sealed"))
                .thenExecute(() -> {
                    test.assertValueEqual(historyBooks(player), 1, "Withdrawing keeps the camp book");
                    fixture.reconnect(withdrawn);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), withdrawn), "Reconnected withdrawn body verified"))
                .thenExecute(() -> profiles.reconcileParticipationExit(player, withdrawn))
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), withdrawn), "Rebuilt withdrawn body sealed"))
                .thenExecute(() -> {
                    test.assertValueEqual(historyBooks(player), 1, "A withdrawn reconnect keeps exactly one camp book");
                    fixture.close();
                }).thenSucceed();
    }

    /** A failed book write stays a retryable delivery; it must not block later checkpoints or a normal stop. */
    @GameTest(maxTicks = 1000)
    public void failedCampBookWriteStaysRetryable(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var fixture = new BookFixture(test, GameMode.NORMAL);
        var player = fixture.player;
        var suspension = fixture.root.resolve(player.getUUID().toString()).resolve("suspended-" + fixture.round.roundId() + ".bin");
        var saved = new byte[1][];
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(fixture.profiles.isReady(player.getUUID(), fixture.round), "Fresh camp body verified"))
                .thenExecute(() -> {
                    try {
                        // A non-empty directory where the suspension lives makes its atomic replacement fail.
                        saved[0] = java.nio.file.Files.readAllBytes(suspension);
                        java.nio.file.Files.delete(suspension);
                        java.nio.file.Files.createDirectories(suspension.resolve("blocker"));
                    } catch (java.io.IOException error) { throw new IllegalStateException(error); }
                    fixture.deliver(fixture.automatic);
                })
                .thenWaitUntil(() -> test.assertTrue(fixture.last().isDone(), "Failed delivery answered"))
                .thenExecute(() -> {
                    test.assertValueEqual(fixture.last().join().outcome(), dev.hardrush.core.api.OperationResult.Outcome.RETRYABLE_FAILURE,
                            "An unsealed book stays pending");
                    try {
                        java.nio.file.Files.delete(suspension.resolve("blocker"));
                        java.nio.file.Files.delete(suspension);
                        java.nio.file.Files.write(suspension, saved[0]);
                    } catch (java.io.IOException error) { throw new IllegalStateException(error); }
                    fixture.deliver(fixture.automatic);
                })
                .thenWaitUntil(fixture::delivered)
                .thenExecute(() -> {
                    test.assertValueEqual(historyBooks(player), 1, "The retry seals the same book once");
                    try { fixture.profiles.flushForFullCheckpoint(); }
                    catch (Exception error) { throw new IllegalStateException("A retried book write blocked the full checkpoint", error); }
                    fixture.close();
                }).thenSucceed();
    }

    /** Entry puts each crafting-table stack into a free slot, so a book may not take the last one. */
    @GameTest(maxTicks = 1000)
    public void campBookLeavesRoomForCraftingTableInput(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var fixture = new BookFixture(test, GameMode.NORMAL);
        var player = fixture.player;
        var profiles = fixture.profiles;
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), fixture.round), "Fresh camp body verified"))
                .thenExecute(() -> {
                    test.assertTrue(fixture.admit(), "Fresh life enters");
                    for (int slot = 0; slot < 35; slot++) player.getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
                    var table = test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1));
                    player.openMenu(new net.minecraft.world.SimpleMenuProvider((id, inventory, owner) -> new net.minecraft.world.inventory.CraftingMenu(
                            id, inventory, net.minecraft.world.inventory.ContainerLevelAccess.create(test.getLevel(), table)), net.minecraft.network.chat.Component.literal("table")));
                    ((net.minecraft.world.inventory.CraftingMenu) player.containerMenu).getInputGridSlots().getFirst().set(new ItemStack(Items.OAK_LOG, 3));
                    profiles.returnToLobby(player);
                    profiles.tick(fixture.round);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), fixture.round), "Resumed camp body verified"))
                .thenExecute(() -> fixture.deliver(fixture.automatic))
                .thenWaitUntil(() -> test.assertTrue(fixture.last().isDone(), "Delivery answered"))
                .thenExecute(() -> {
                    test.assertValueEqual(fixture.last().join().outcome(), dev.hardrush.core.api.OperationResult.Outcome.RETRYABLE_FAILURE,
                            "The last free slot stays reserved for the crafting-table input");
                    test.assertTrue(fixture.admit(), "The same life still enters: " + profiles.failure(player.getUUID()));
                    int logs = 0;
                    for (int slot = 0; slot < 36; slot++) if (player.getInventory().getItem(slot).is(Items.OAK_LOG)) logs += player.getInventory().getItem(slot).getCount();
                    test.assertValueEqual(logs, 3, "Crafting-table input comes back");
                    test.assertValueEqual(historyBooks(player), 0, "The pending book is not smuggled in");
                    fixture.close();
                }).thenSucceed();
    }

    /** After a crash the vanilla file can predate a sealed camp book; a resumed camp body still shows it, once. */
    @GameTest(maxTicks = 1000)
    public void resumedCampBodyShowsSealedBookAfterStaleVanillaFile(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var fixture = new BookFixture(test, GameMode.NORMAL);
        var player = fixture.player;
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(fixture.profiles.isReady(player.getUUID(), fixture.round), "Fresh camp body verified"))
                .thenExecute(() -> {
                    test.assertTrue(fixture.admit(), "Fresh life enters");
                    fixture.profiles.returnToLobby(player);
                    fixture.profiles.tick(fixture.round);
                })
                .thenWaitUntil(() -> test.assertTrue(fixture.profiles.isReady(player.getUUID(), fixture.round), "Resumed camp body verified"))
                .thenExecute(() -> fixture.deliver(fixture.automatic))
                .thenWaitUntil(fixture::delivered)
                .thenExecute(() -> {
                    // Models the vanilla .dat from before the delivery, loaded after a crash.
                    for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
                        if (dev.hardrush.book.WrittenBookPort.isHistoryBook(player.getInventory().getItem(slot))) player.getInventory().setItem(slot, ItemStack.EMPTY);
                    }
                    fixture.restart();
                })
                .thenWaitUntil(() -> test.assertTrue(fixture.profiles.isReady(player.getUUID(), fixture.round), "Restarted camp body verified"))
                .thenExecute(() -> {
                    test.assertValueEqual(historyBooks(player), 1, "The camp body shows the sealed book");
                    test.assertTrue(fixture.admit(), "The same life re-enters");
                    test.assertValueEqual(historyBooks(player), 1, "Re-entry gives exactly one book");
                    fixture.close();
                }).thenSucceed();
    }

    /**
     * Issue 16: each player keeps only the newest automatic report, in the live camp body and in its sealed suspension
     * alike, so neither a reconnect nor an entry brings a replaced one back; a desk copy stays through all of it.
     */
    @GameTest(maxTicks = 1000)
    public void campKeepsOnlyTheNewestAutomaticReportAndEveryDeskCopy(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var fixture = new BookFixture(test, GameMode.NORMAL);
        var player = fixture.player;
        var automatic = dev.hardrush.core.api.BookPort.Copy.AUTOMATIC;
        var reports = new java.util.ArrayList<dev.hardrush.core.api.BookPort.Book>();
        for (int round = 1; round <= 3; round++) reports.add(HistoryBookGameTest.simpleBook(UUID.randomUUID(), round, 1, "第 " + round + " 轮战报", "战报"));
        var desk = new dev.hardrush.core.api.OperationTag(fixture.round.roundId(), UUID.randomUUID(), 1);
        java.util.function.IntConsumer onlyNewest = sequence -> {
            test.assertValueEqual(automaticReports(player), 1, "Exactly one automatic report");
            test.assertValueEqual(newestSequence(player), (long) sequence, "It is the newest one");
            test.assertValueEqual(historyBooks(player), 2, "The desk copy is still there");
        };
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(fixture.profiles.isReady(player.getUUID(), fixture.round), "Fresh camp body verified"))
                .thenExecute(() -> fixture.deliver(new dev.hardrush.core.api.OperationTag(fixture.round.roundId(), UUID.randomUUID(), 1), reports.get(0), automatic))
                .thenWaitUntil(fixture::delivered)
                .thenExecute(() -> fixture.deliver(desk, reports.get(0), dev.hardrush.core.api.BookPort.Copy.MANUAL))
                .thenWaitUntil(fixture::delivered)
                .thenExecute(() -> fixture.deliver(new dev.hardrush.core.api.OperationTag(fixture.round.roundId(), UUID.randomUUID(), 1), reports.get(1), automatic))
                .thenWaitUntil(fixture::delivered)
                .thenExecute(() -> {
                    onlyNewest.accept(2);
                    // The last free slots fill up; the old report's slot is the new one's.
                    for (int slot = 0; slot < 36; slot++) {
                        if (player.getInventory().getItem(slot).isEmpty()) player.getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
                    }
                    fixture.deliver(new dev.hardrush.core.api.OperationTag(fixture.round.roundId(), UUID.randomUUID(), 1), reports.get(2), automatic);
                })
                .thenWaitUntil(fixture::delivered)
                .thenExecute(() -> {
                    onlyNewest.accept(3);
                    fixture.reconnect(fixture.round);
                })
                .thenWaitUntil(() -> test.assertTrue(fixture.profiles.isReady(player.getUUID(), fixture.round), "Reconnected camp body verified: " + fixture.profiles.failure(player.getUUID())))
                .thenExecute(() -> {
                    onlyNewest.accept(3);
                    test.assertTrue(fixture.admit(), "Fresh life enters with its sealed books");
                    onlyNewest.accept(3);
                    fixture.close();
                }).thenSucceed();
    }

    /**
     * The old report sits in the offhand of a sealed camp body whose main inventory is full: the new one takes the
     * offhand in the suspension too (as it does live), rather than waiting forever for a free main slot; and a report
     * the sealed offhand already holds is never sealed a second time.
     */
    @GameTest(maxTicks = 1000)
    public void campSealsANewReportIntoTheOffhandTheOldOneLeaves(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var fixture = new BookFixture(test, GameMode.NORMAL);
        var player = fixture.player;
        var registries = test.getLevel().registryAccess();
        var automatic = dev.hardrush.core.api.BookPort.Copy.AUTOMATIC;
        java.util.function.Predicate<ItemStack> superseded = dev.hardrush.book.WrittenBookPort::isAutomaticReport;
        var first = HistoryBookGameTest.simpleBook(UUID.randomUUID(), 1, 1, "第 1 轮战报", "旧");
        var second = HistoryBookGameTest.simpleBook(UUID.randomUUID(), 2, 1, "第 2 轮战报", "新");
        var seals = new java.util.ArrayList<java.util.concurrent.CompletableFuture<Boolean>>();
        Runnable sealed = () -> test.assertTrue(seals.stream().allMatch(seal -> seal.isDone() && seal.join()), "Every seal is on disk");
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(fixture.profiles.isReady(player.getUUID(), fixture.round), "Fresh camp body verified"))
                .thenExecute(() -> {
                    var old = dev.hardrush.book.WrittenBookPort.createItem(fixture.automatic, first, automatic, registries);
                    player.getInventory().setItem(Inventory.SLOT_OFFHAND, old);
                    seals.add(fixture.profiles.sealLobbyDelivery(player, Inventory.SLOT_OFFHAND, old, superseded).toCompletableFuture());
                    for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
                        if (!player.getInventory().getItem(slot).isEmpty()) continue;
                        var filler = new ItemStack(Items.COBBLESTONE, 1 + slot);
                        player.getInventory().setItem(slot, filler);
                        seals.add(fixture.profiles.sealLobbyDelivery(player, slot, filler, stack -> false).toCompletableFuture());
                    }
                })
                .thenWaitUntil(sealed)
                .thenExecute(() -> fixture.deliver(new dev.hardrush.core.api.OperationTag(fixture.round.roundId(), UUID.randomUUID(), 1), second, automatic))
                .thenWaitUntil(fixture::delivered)
                .thenExecute(() -> {
                    test.assertValueEqual(newestSequence(player), 2L, "The new report is live");
                    test.assertTrue(dev.hardrush.book.WrittenBookPort.isAutomaticReport(player.getInventory().getItem(Inventory.SLOT_OFFHAND)),
                            "In the offhand the old one left");
                    // Sealing the same report again, even naming a main slot, finds it in the sealed offhand.
                    seals.add(fixture.profiles.sealLobbyDelivery(player, 0, player.getInventory().getItem(Inventory.SLOT_OFFHAND).copy(), superseded)
                            .toCompletableFuture());
                })
                .thenWaitUntil(sealed)
                .thenExecute(() -> fixture.reconnect(fixture.round))
                .thenWaitUntil(() -> test.assertTrue(fixture.profiles.isReady(player.getUUID(), fixture.round),
                        "Reconnected camp body verified: " + fixture.profiles.failure(player.getUUID())))
                .thenExecute(() -> {
                    test.assertValueEqual(automaticReports(player), 1, "The suspension holds one report");
                    test.assertValueEqual(newestSequence(player), 2L, "Round 2's");
                    test.assertTrue(dev.hardrush.book.WrittenBookPort.isAutomaticReport(player.getInventory().getItem(Inventory.SLOT_OFFHAND)),
                            "Sealed in the offhand");
                    test.assertTrue(player.getInventory().getItem(0).is(Items.COBBLESTONE), "The main inventory is as it was");
                    fixture.close();
                }).thenSucceed();
    }

    /**
     * A report sealed in the camp body's offhand belongs to the person like any other camp book: the body rebuilt for a
     * new role (a lobby monster, then withdrawn) gets it back, exactly once.
     */
    @GameTest(maxTicks = 1000)
    public void aReportSealedInTheOffhandSurvivesRoleRebuildsOnce(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var fixture = new BookFixture(test, GameMode.HARDCORE);
        var player = fixture.player;
        var profiles = fixture.profiles;
        var monster = life(fixture.round, ParticipantRole.MONSTER_LOBBY, 1, true);
        var withdrawn = life(fixture.round, ParticipantRole.WITHDRAWN, 1, true);
        var report = HistoryBookGameTest.simpleBook(UUID.randomUUID(), 1, 1, "第 1 轮战报", "战报");
        var item = dev.hardrush.book.WrittenBookPort.createItem(fixture.automatic, report, dev.hardrush.core.api.BookPort.Copy.AUTOMATIC,
                test.getLevel().registryAccess());
        var seal = new java.util.concurrent.CompletableFuture[1];
        Runnable once = () -> {
            test.assertValueEqual(historyBooks(player), 1, "Exactly one book");
            test.assertValueEqual(automaticReports(player), 1, "And it is the report");
            test.assertValueEqual(newestSequence(player), 1L, "Round 1's");
        };
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), fixture.round), "Fresh camp body verified"))
                .thenExecute(() -> {
                    player.getInventory().setItem(Inventory.SLOT_OFFHAND, item.copy());
                    seal[0] = profiles.sealLobbyDelivery(player, Inventory.SLOT_OFFHAND, item, dev.hardrush.book.WrittenBookPort::isAutomaticReport)
                            .toCompletableFuture();
                })
                .thenWaitUntil(() -> test.assertTrue(seal[0].isDone() && Boolean.TRUE.equals(seal[0].join()), "Sealed in the offhand"))
                .thenExecute(() -> fixture.reconnect(fixture.round))
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), fixture.round), "Reconnected camp body verified"))
                .thenExecute(() -> {
                    once.run();
                    test.assertTrue(profiles.enterMonsterLobby(player, monster), "Camp body becomes a lobby monster");
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), monster), "Monster lobby sealed"))
                .thenExecute(() -> {
                    once.run();
                    fixture.reconnect(monster);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), monster), "Reconnected monster verified"))
                .thenExecute(() -> test.assertTrue(profiles.enterMonsterLobby(player, monster), "Reconnect rebuilds the monster lobby"))
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), monster), "Rebuilt monster lobby sealed"))
                .thenExecute(() -> {
                    once.run();
                    profiles.reconcileParticipationExit(player, withdrawn);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player.getUUID(), withdrawn), "Withdrawn body sealed"))
                .thenExecute(() -> {
                    once.run();
                    fixture.close();
                }).thenSucceed();
    }

    private static int automaticReports(ServerPlayer player) {
        int count = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            if (dev.hardrush.book.WrittenBookPort.isAutomaticReport(player.getInventory().getItem(slot))) count++;
        }
        return count;
    }

    private static long newestSequence(ServerPlayer player) {
        var stacks = new java.util.ArrayList<ItemStack>();
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) stacks.add(player.getInventory().getItem(slot));
        return dev.hardrush.book.WrittenBookPort.newestAutomaticReport(stacks)
                .map(stack -> stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA).copyTag().getLongOr("hardrush_book_sequence", 0))
                .orElse(0L);
    }

    /** One player, a local profile service and the real book port and saver bound to it. */
    private static final class BookFixture {
        final GameTestHelper test;
        final ServerPlayer player;
        final java.nio.file.Path root;
        final Vec3 position;
        final RoundSnapshot round;
        final dev.hardrush.core.api.OperationTag automatic;
        final dev.hardrush.core.api.BookPort.Book book = HistoryBookGameTest.simpleBook("第 1 轮战报", "战绩");
        final java.util.List<java.util.concurrent.CompletableFuture<dev.hardrush.core.api.OperationResult<dev.hardrush.core.api.BookPort.Delivery>>> deliveries = new java.util.ArrayList<>();
        PlayerProfiles profiles;
        dev.hardrush.book.WrittenBookPort port;

        BookFixture(GameTestHelper test, GameMode mode) {
            this.test = test;
            var server = test.getLevel().getServer();
            player = test.makeMockServerPlayerInLevel();
            position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2)));
            fixtureStanding(test, position);
            root = server.getWorldPath(LevelResource.ROOT).resolve("hardrush/profile-tests/" + UUID.randomUUID());
            round = round(UUID.randomUUID(), 1, player, mode);
            automatic = new dev.hardrush.core.api.OperationTag(round.roundId(), UUID.randomUUID(), 1);
            open();
            profiles.onLogin(player);
            profiles.tick(round);
        }

        private void open() {
            var server = test.getLevel().getServer();
            var service = new PlayerProfiles(server, root, test::getLevel, () -> position);
            profiles = service;
            port = new dev.hardrush.book.WrittenBookPort(server, (scope, id) -> true,
                    new dev.hardrush.book.BookInventorySaver(server, () -> java.util.Optional.of(service)));
        }

        void deliver(dev.hardrush.core.api.OperationTag tag) { deliver(tag, book, dev.hardrush.core.api.BookPort.Copy.AUTOMATIC); }
        void deliver(dev.hardrush.core.api.OperationTag tag, dev.hardrush.core.api.BookPort.Book report, dev.hardrush.core.api.BookPort.Copy copy) {
            deliveries.add(port.deliver(tag, player.getUUID(), report, copy).toCompletableFuture());
        }
        java.util.concurrent.CompletableFuture<dev.hardrush.core.api.OperationResult<dev.hardrush.core.api.BookPort.Delivery>> last() { return deliveries.getLast(); }
        void delivered() {
            test.assertTrue(last().isDone() && last().join().value().orElse(null) == dev.hardrush.core.api.BookPort.Delivery.DELIVERED,
                    "Delivery acknowledged: " + (last().isDone() ? last().join() : "pending"));
        }
        boolean admit() { return profiles.admit(player, round, test.getLevel(), position, level -> level == test.getLevel()); }
        void reconnect(RoundSnapshot snapshot) {
            profiles.onDisconnect(player);
            profiles.onLogin(player);
            profiles.tick(snapshot);
        }
        void restart() {
            try { profiles.close(); } catch (Exception error) { throw new IllegalStateException(error); }
            open();
            profiles.onLogin(player);
            profiles.tick(round);
        }
        void close() {
            try { profiles.close(); } catch (Exception error) { throw new IllegalStateException("Normal stop refused", error); }
            test.getLevel().getServer().getPlayerList().remove(player);
        }
    }

    private static int historyBooks(ServerPlayer player) {
        int count = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            if (dev.hardrush.book.WrittenBookPort.isHistoryBook(player.getInventory().getItem(slot))) count++;
        }
        return count;
    }

    @GameTest(maxTicks = 1000)
    public void normalRespawnWaitsForCommittedLifeAndKeepsVanillaDestination(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = new ServerPlayer[]{test.makeMockServerPlayerInLevel()};
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2)));
        fixtureStanding(test, position);
        var profiles = new PlayerProfiles(server, server.getWorldPath(LevelResource.ROOT)
                .resolve("hardrush/profile-tests/" + UUID.randomUUID()), test::getLevel, () -> position);
        var initial = round(UUID.randomUUID(), 1, player[0], GameMode.NORMAL);
        var destination = new Vec3[1];
        profiles.onLogin(player[0]);
        profiles.tick(initial);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player[0].getUUID(), initial), "Initial archive verified"))
                .thenExecute(() -> {
                    test.assertTrue(profiles.admit(player[0], initial, test.getLevel(), position, level -> level == test.getLevel()), "Initial human admitted");
                    player[0].getEnderChestInventory().setItem(0, new ItemStack(Items.EMERALD, 6));
                    test.setBlock(2, 1, 2, net.minecraft.world.level.block.Blocks.STONE);
                    player[0].setRespawnPosition(new ServerPlayer.RespawnConfig(LevelData.RespawnData.of(
                            test.getLevel().dimension(), test.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2)), 0, 0), true), false);
                    var previous = player[0];
                    player[0] = server.getPlayerList().respawn(previous, false, net.minecraft.world.entity.Entity.RemovalReason.KILLED);
                    destination[0] = player[0].position();
                    profiles.onRespawn(previous, player[0], life(initial, ParticipantRole.HUMAN_RESPAWNING, 1, false));
                    test.assertTrue(PlayerProfiles.isLocked(player[0]), "Native respawn remains isolated before replacement life commits");
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player[0].getUUID(), initial), "Native newborn suspension is durable"))
                .thenExecute(() -> {
                    test.assertTrue(!profiles.confirmRespawn(player[0], life(initial, ParticipantRole.HUMAN_RESPAWNING, 1, false)), "Uncommitted respawn role cannot unlock");
                    test.assertTrue(!profiles.confirmRespawn(player[0], life(initial, ParticipantRole.HUMAN_ACTIVE, 1, false)), "An old life callback cannot unlock the replacement");
                    test.assertTrue(profiles.confirmRespawn(player[0], life(initial, ParticipantRole.HUMAN_ACTIVE, 2, false)), "Committed replacement life unlocks before online time is recorded");
                    test.assertTrue(!PlayerProfiles.isLocked(player[0]), "Replacement unlocks only after durable identity");
                    test.assertTrue(player[0].position().distanceTo(destination[0]) < .001, "Confirmation leaves the vanilla bed/anchor destination intact");
                    test.assertTrue(player[0].getEnderChestInventory().getItem(0).is(Items.EMERALD)
                            && player[0].getEnderChestInventory().getItem(0).getCount() == 6, "Ordinary death keeps this round's ender storage");
                    try { profiles.close(); } catch (Exception error) { throw new IllegalStateException(error); }
                    server.getPlayerList().remove(player[0]);
                }).thenSucceed();
    }

    private static RoundSnapshot life(RoundSnapshot original, ParticipantRole role, int life, boolean online) {
        var source = original.participants().values().iterator().next();
        var participant = new Participant(source.id(), source.name(), role, online, false, 0, 0, life, false);
        return new RoundSnapshot(original.roundId(), original.sequence(), original.seed(), original.version(), original.rules(),
                original.phase(), online ? PauseReason.NONE : PauseReason.NO_ONLINE_HUMANS, 0, 0,
                Map.of(participant.id(), participant), false, false, null);
    }

    @GameTest(maxTicks = 1000)
    public void deadHumanReconnectAllowsOnlyNativeRespawnThenWaitsForNewLife(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = new ServerPlayer[]{test.makeMockServerPlayerInLevel()};
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2)));
        fixtureStanding(test, position);
        var profiles = new PlayerProfiles(server, server.getWorldPath(LevelResource.ROOT)
                .resolve("hardrush/profile-tests/" + UUID.randomUUID()), test::getLevel, () -> position);
        var initial = round(UUID.randomUUID(), 1, player[0], GameMode.NORMAL);
        var dead = life(initial, ParticipantRole.HUMAN_RESPAWNING, 1, false);
        profiles.onLogin(player[0]);
        profiles.tick(initial);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player[0].getUUID(), initial), "Initial profile verified"))
                .thenExecute(() -> {
                    test.assertTrue(profiles.admit(player[0], initial, test.getLevel(), position, level -> level == test.getLevel()), "Initial committed human admitted");
                    player[0].getEnderChestInventory().setItem(0, new ItemStack(Items.EMERALD, 4));
                    test.setBlock(2, 1, 2, net.minecraft.world.level.block.Blocks.STONE);
                    player[0].setRespawnPosition(new ServerPlayer.RespawnConfig(LevelData.RespawnData.of(
                            test.getLevel().dimension(), test.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2)), 0, 0), true), false);
                    player[0].setHealth(0);
                    player[0].die(player[0].damageSources().genericKill());
                    profiles.onDisconnect(player[0]);
                    profiles.onLogin(player[0]);
                    profiles.tick(dead);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player[0].getUUID(), dead), "Reconnected dead profile verified"))
                .thenExecute(() -> {
                    test.assertTrue(!PlayerProfiles.isRespawnAllowed(player[0]), "A login cannot respawn before committed dead identity is checked");
                    test.assertTrue(profiles.permitRespawn(player[0], dead, level -> level == test.getLevel()), "Committed dead human regains this round's respawn context");
                    test.assertTrue(PlayerProfiles.isLocked(player[0]) && PlayerProfiles.isRespawnAllowed(player[0]), "Only respawn is permitted; gameplay remains locked");
                    var previous = player[0];
                    previous.connection.handleClientCommand(new net.minecraft.network.protocol.game.ServerboundClientCommandPacket(
                            net.minecraft.network.protocol.game.ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
                    player[0] = previous.connection.player;
                    test.assertTrue(player[0] != previous, "The permitted packet follows vanilla's actual replacement path");
                    profiles.onRespawn(previous, player[0], dead);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(player[0].getUUID(), dead), "Reconnected player's replacement snapshot is durable"))
                .thenExecute(() -> {
                    test.assertTrue(PlayerProfiles.isLocked(player[0]) && !PlayerProfiles.isRespawnAllowed(player[0]), "Newborn cannot request a second respawn while its identity commits");
                    test.assertTrue(profiles.confirmRespawn(player[0], life(initial, ParticipantRole.HUMAN_ACTIVE, 2, false)), "Committed next life unlocks the native replacement");
                    test.assertTrue(player[0].getEnderChestInventory().getItem(0).is(Items.EMERALD)
                            && ((ProfileTagged) player[0]).hardrush$lifeSequence() == 2, "Same-round storage and authoritative life survive the death-screen reconnect");
                    try { profiles.close(); } catch (Exception error) { throw new IllegalStateException(error); }
                    server.getPlayerList().remove(player[0]);
                }).thenSucceed();
    }

    @GameTest(maxTicks = 1000)
    public void persistedNativeNewbornFinishesExistingLifeWithoutRespawningAgain(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var player = new ServerPlayer[]{test.makeMockServerPlayerInLevel()};
        var position = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2)));
        fixtureStanding(test, position);
        var root = server.getWorldPath(LevelResource.ROOT).resolve("hardrush/profile-tests/" + UUID.randomUUID());
        var profiles = new PlayerProfiles[]{new PlayerProfiles(server, root, test::getLevel, () -> position)};
        var initial = round(UUID.randomUUID(), 1, player[0], GameMode.NORMAL);
        var dead = life(initial, ParticipantRole.HUMAN_RESPAWNING, 1, false);
        var bornPosition = new Vec3[1];
        profiles[0].onLogin(player[0]);
        profiles[0].tick(initial);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(profiles[0].isReady(player[0].getUUID(), initial), "Initial profile verified"))
                .thenExecute(() -> {
                    test.assertTrue(profiles[0].admit(player[0], initial, test.getLevel(), position, level -> level == test.getLevel()), "Initial human admitted");
                    var previous = player[0];
                    player[0] = server.getPlayerList().respawn(previous, false, net.minecraft.world.entity.Entity.RemovalReason.KILLED);
                    bornPosition[0] = player[0].position();
                    profiles[0].onRespawn(previous, player[0], dead);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles[0].isReady(player[0].getUUID(), dead), "Native newborn stamped and persisted"))
                .thenExecute(() -> {
                    try { profiles[0].close(); } catch (Exception error) { throw new IllegalStateException(error); }
                    profiles[0] = new PlayerProfiles(server, root, test::getLevel, () -> position);
                    profiles[0].onLogin(player[0]);
                    profiles[0].tick(dead);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles[0].isReady(player[0].getUUID(), dead), "Saved newborn reopened against the older durable dead role"))
                .thenExecute(() -> {
                    test.assertTrue(profiles[0].permitRespawn(player[0], dead, level -> level == test.getLevel()), "Stamped newborn can resume its pending identity commit");
                    test.assertTrue(profiles[0].respawnCommitPending(player[0], dead) && !PlayerProfiles.isRespawnAllowed(player[0]), "Existing life needs one durable commit rather than a second native respawn");
                    test.assertTrue(profiles[0].confirmRespawn(player[0], life(initial, ParticipantRole.HUMAN_ACTIVE, 2, false)), "Existing second life is confirmed");
                    test.assertValueEqual(((ProfileTagged) player[0]).hardrush$lifeSequence(), 2, "Restart does not allocate a third life");
                    test.assertTrue(player[0].position().distanceTo(bornPosition[0]) < .01, "Existing vanilla newborn position survives recovery");
                    try { profiles[0].close(); } catch (Exception error) { throw new IllegalStateException(error); }
                    server.getPlayerList().remove(player[0]);
                }).thenSucceed();
    }

    @GameTest(maxTicks = 1000)
    public void preConnectionFallbackRetainsSavedDimensionPositionAndRotation(GameTestHelper test) {
        if (!HardRushProperties.competitionEnabled()) { test.succeed(); return; }
        var server = test.getLevel().getServer();
        var identity = UUID.randomUUID();
        var profile = new GameProfile(identity, "profile-pending-world");
        var player = new ServerPlayer(server, test.getLevel(), profile, TestClients.information());
        var root = server.getWorldPath(LevelResource.ROOT).resolve("hardrush/profile-tests/" + UUID.randomUUID());
        var round = round(UUID.randomUUID(), 1, player, GameMode.NORMAL);
        var generation = new ProfileJournal.Generation(round.roundId(), 1);
        var suspensionId = UUID.randomUUID().toString();
        var savedPosition = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(4, 3, 4)));
        var lobbyPosition = Vec3.atBottomCenterOf(test.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1)));
        fixtureStanding(test, lobbyPosition);
        player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
        ((ProfileTagged) player).hardrush$generation(generation);
        ((ProfileTagged) player).hardrush$lifeSequence(1);
        ((ProfileTagged) player).hardrush$suspensionId(suspensionId);
        player.setPos(savedPosition);
        player.setYRot(73);
        player.setXRot(14);
        var output = net.minecraft.world.level.storage.TagValueOutput.createWithContext(net.minecraft.util.ProblemReporter.DISCARDING, player.registryAccess());
        player.saveWithoutId(output);
        var saved = output.buildResult().copy();
        saved.putString("Dimension", "hardrush:profile_pending_world");
        var seed = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                var journal = new ProfileJournal(root);
                journal.prepare(identity, java.util.Optional.empty(), generation, new byte[]{1});
                journal.advance(identity, generation, ProfileJournal.Phase.PREPARED, ProfileJournal.Phase.APPLIED);
                journal.advance(identity, generation, ProfileJournal.Phase.APPLIED, ProfileJournal.Phase.VERIFIED);
                var bytes = new java.io.ByteArrayOutputStream();
                net.minecraft.nbt.NbtIo.writeCompressed(saved, bytes);
                journal.suspend(identity, generation, bytes.toByteArray());
            } catch (Exception error) { throw new java.util.concurrent.CompletionException(error); }
        });
        var profiles = new PlayerProfiles(server, root, test::getLevel, () -> lobbyPosition);
        test.startSequence()
                .thenWaitUntil(() -> test.assertTrue(seed.isDone(), "Previous generation's verified file fixture prepared"))
                .thenExecute(() -> {
                    seed.join();
                    test.assertTrue(server.getLevel(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                            Identifier.parse("hardrush:profile_pending_world"))) == null, "Saved round dimension has not reopened yet");
                    player.load(net.minecraft.world.level.storage.TagValueInput.create(net.minecraft.util.ProblemReporter.DISCARDING, player.registryAccess(), saved));
                    // Models PrepareSpawnTask's safe-level fallback before placeNewPlayer.
                    player.setServerLevel(test.getLevel());
                    player.setPos(lobbyPosition);
                    player.setYRot(0);
                    player.setXRot(0);
                    profiles.onLogin(player);
                    new TestClient(server, profile).place(player);
                    ((ProfileTagged) player).hardrush$isolated(true);
                    profiles.onConnected(player);
                    profiles.tick(round);
                })
                .thenWaitUntil(() -> test.assertTrue(profiles.isReady(identity, round), "Login state sealed while the saved dimension is still unopened"))
                .thenExecute(() -> {
                    try {
                        var payload = new ProfileJournal(root).suspended(identity, generation).orElseThrow();
                        var captured = net.minecraft.nbt.NbtIo.readCompressed(new java.io.ByteArrayInputStream(payload), net.minecraft.nbt.NbtAccounter.defaultQuota());
                        test.assertValueEqual(captured.getStringOr("Dimension", ""), "hardrush:profile_pending_world", "Lobby fallback cannot overwrite the saved round dimension");
                        var position = captured.getListOrEmpty("Pos");
                        test.assertTrue(Math.abs(position.getDoubleOr(0, 0) - savedPosition.x) < .001
                                && Math.abs(position.getDoubleOr(1, 0) - savedPosition.y) < .001
                                && Math.abs(position.getDoubleOr(2, 0) - savedPosition.z) < .001, "Lobby fallback cannot overwrite the saved round coordinates");
                        test.assertValueEqual(captured.getListOrEmpty("Rotation").getFloatOr(0, 0), 73f, "Saved yaw preserved");
                        test.assertTrue(captured.getListOrEmpty("Inventory").toString().contains("minecraft:diamond"), "Selective coordinate recovery preserves current loaded inventory");
                        profiles.close();
                    } catch (Exception error) { throw new IllegalStateException(error); }
                    ((ProfileTagged) player).hardrush$isolated(false);
                    server.getPlayerList().remove(player);
                }).thenSucceed();
    }

    private static RoundSnapshot round(UUID roundId, long sequence, ServerPlayer player, GameMode mode) {
        var participant = new Participant(player.getUUID(), player.getScoreboardName(), ParticipantRole.HUMAN_ACTIVE,
                true, false, 0, 0, 1, false);
        return new RoundSnapshot(roundId, sequence, 17, 1, RulesConfig.defaults().withMode(mode), RoundPhase.RUNNING,
                PauseReason.NONE, 0, 0, Map.of(player.getUUID(), participant), false, false, null);
    }
}
