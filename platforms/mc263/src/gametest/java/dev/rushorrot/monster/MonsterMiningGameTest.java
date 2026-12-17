package dev.rushorrot.monster;

import dev.rushorrot.gametest.MonsterRoleGameTest;
import dev.rushorrot.gametest.RuntimeFixtures;
import dev.rushorrot.gametest.TestClient;
import dev.rushorrot.gametest.TestEnvironments;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Headless native player/door tests; actual client prediction and appearance remain manual checks. */
public final class MonsterMiningGameTest {
    @GameTest(maxTicks = 200, environment = TestEnvironments.HARD_MOB_GRIEFING)
    public void woodAndCopperDoorsUseNativeDurationWithoutClickResets(GameTestHelper test) {
        try (var f = new Fixture(test)) {
            var doors = new ArrayList<>(Blocks.COPPER_DOOR.asList());
            doors.add(Blocks.OAK_DOOR);
            for (var form : List.of(MonsterForm.ZOMBIE, MonsterForm.DROWNED)) {
                MonsterRoles.select(f.player, "zombie");
                if (form == MonsterForm.DROWNED) MonsterRoles.convert(f.player, form);
                f.emptyHand();
                for (var block : doors) {
                    f.door(block);
                    f.mining(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, f.lower);
                    for (int i = 0; i < 239; i++) {
                        if (i % 4 == 0) f.mining(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, f.lower.above());
                        f.hold(1);
                    }
                    test.assertTrue(f.level.getBlockState(f.lower).is(block)
                            && !f.level.getBlockState(f.lower).getValue(DoorBlock.OPEN), "Door stays closed through tick 239");
                    f.hold(1);
                    test.assertTrue(f.level.getBlockState(f.lower).isAir() && f.level.getBlockState(f.lower.above()).isAir(),
                            "Native break removes both halves at tick 240");
                    f.door(block);
                    f.tick(240);
                    test.assertTrue(f.level.getBlockState(f.lower).is(block), "Completed action cannot destroy a replacement door");
                }
            }
        }
        test.succeed();
    }

    @GameTest(maxTicks = 200, environment = TestEnvironments.HARD_MOB_GRIEFING)
    public void onlyEligibleDoorsAndBodiesCanStartBreaking(GameTestHelper test) {
        try (var f = new Fixture(test)) {
            f.player.setOnGround(true);
            for (var block : List.of(Blocks.IRON_DOOR, Blocks.OAK_TRAPDOOR, Blocks.OAK_FENCE_GATE, Blocks.OAK_PLANKS)) {
                f.door(block);
                f.aimAt(f.lower);
                if (block == Blocks.IRON_DOOR) test.assertFalse(f.use(), "An iron door cannot be knocked or dug");
                else {
                    test.assertTrue(f.use(), "Trapdoors, gates and planks are dug, not knocked: " + block);
                    f.mining(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, f.lower);
                    MonsterMining.clear(f.player);
                }
                f.mining(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, f.lower);
                f.mining(ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, f.lower);
                test.assertTrue(f.level.getBlockState(f.lower).is(block), "One packet pair cannot remove it: " + block);
            }
            f.faceDoor();
            f.door(Blocks.OAK_DOOR);
            // A zombie player knocks as a native zombie does on hard, whatever the world's difficulty (MonsterDifficulty).
            for (var difficulty : List.of(Difficulty.EASY, Difficulty.NORMAL, Difficulty.HARD)) {
                f.level.getServer().setDifficulty(difficulty, true);
                test.assertTrue(f.use(), "A zombie starts a knock on " + difficulty);
                MonsterMining.clear(f.player);
            }
            f.level.getServer().setDifficulty(Difficulty.HARD, true);
            f.griefing(false);
            test.assertFalse(f.use(), "Mob griefing is required");
            f.griefing(true);
            f.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_AXE));
            f.client.clearPackets();
            f.tick(1);
            test.assertFalse(f.clientMode(GameType.SURVIVAL), "Looking at a door with a tool stays in adventure");
            test.assertTrue(f.use(), "A held tool can start a knock");
            f.client.clearPackets();
            f.punch();
            test.assertTrue(f.clientMode(GameType.SURVIVAL), "Punching the door arms mining input");
            f.hold(20);
            test.assertTrue(f.level.getBlockState(f.lower).is(Blocks.OAK_DOOR), "A tool does not shorten the knock");
            f.mining(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, f.lower);
            MonsterMining.clear(f.player);
            f.emptyHand();
            f.open();
            test.assertFalse(f.use(), "Open doors cannot be broken");
            f.door(Blocks.OAK_DOOR);
            for (var kind : List.of("skeleton", "creeper")) {
                MonsterRoles.select(f.player, kind); f.emptyHand();
                test.assertFalse(f.use(), "Other monster roles cannot break doors");
            }
            MonsterRoles.clear(f.player);
            test.assertFalse(f.use(), "Human bodies do not receive the ability");
            MonsterRoles.select(f.player, "zombie"); f.emptyHand();
            f.player.setGameMode(GameType.SPECTATOR);
            test.assertFalse(f.use(), "Spectators cannot break doors");
            f.player.setGameMode(GameType.ADVENTURE);
            test.assertTrue(f.use(), "Eligible zombie can still start afterwards");
        }
        test.succeed();
    }

    @GameTest(maxTicks = 200, environment = TestEnvironments.HARD_MOB_GRIEFING)
    public void interruptionsDiscardProgressAndProtectionIsCheckedWhileBreaking(GameTestHelper test) {
        try (var f = new Fixture(test)) {
            var origin = f.player.position();
            for (int scenario = 0; scenario < 8; scenario++) {
                f.door(Blocks.OAK_DOOR); f.emptyHand();
                f.player.setPosRaw(origin.x, origin.y, origin.z); f.faceDoor();
                test.assertTrue(f.use(), "Start each interruption scenario");
                f.hold(200);
                switch (scenario) {
                    case 0 -> f.player.setYRot(180);
                    case 1 -> f.player.setPosRaw(origin.x, origin.y, origin.z - 3);
                    case 2 -> f.open();
                    case 3 -> f.door(Blocks.BIRCH_DOOR);
                    case 4 -> f.griefing(false);
                    case 5 -> { MonsterRoles.onDisconnect(f.player); MonsterRoles.onJoin(f.player); }
                    case 6 -> MonsterRoles.convert(f.player, MonsterForm.DROWNED);
                    case 7 -> MonsterRoles.useControl(f.player, InteractionHand.MAIN_HAND);
                    default -> throw new AssertionError();
                }
                f.tick(40);
                test.assertFalse(f.level.getBlockState(f.lower).isAir(), "Interruption prevents completion with old progress");
                f.griefing(true);
                f.player.setPosRaw(origin.x, origin.y, origin.z); f.faceDoor(); f.emptyHand(); f.door(Blocks.OAK_DOOR);
                test.assertTrue(f.use(), "Can begin a new attempt");
                f.hold(239);
                test.assertTrue(f.level.getBlockState(f.lower).is(Blocks.OAK_DOOR), "A fresh attempt needs the entire duration");
                f.hold(1);
                test.assertTrue(f.level.getBlockState(f.lower).isAir(), "Fresh attempt completes normally");
            }
            // The world's difficulty changing mid-knock is no interruption: the knock never asked it.
            f.door(Blocks.OAK_DOOR); f.emptyHand();
            f.player.setPosRaw(origin.x, origin.y, origin.z); f.faceDoor();
            test.assertTrue(f.use(), "Begin a knock on hard"); f.hold(200);
            f.level.getServer().setDifficulty(Difficulty.EASY, true);
            f.hold(40);
            test.assertTrue(f.level.getBlockState(f.lower).isAir(), "Easy difficulty midway leaves the knock to finish on time");
            f.level.getServer().setDifficulty(Difficulty.HARD, true);
            f.door(Blocks.OAK_DOOR);
            test.assertTrue(f.use(), "Begin outside protection"); f.hold(200);
            try (var ignored = f.protect()) {
                f.tick(40);
                test.assertTrue(f.level.getBlockState(f.lower).is(Blocks.OAK_DOOR), "New protection cancels an in-progress break");
                test.assertFalse(f.use(), "A protected level cannot start another break");
            }
        }
        test.succeed();
    }

    /**
     * The one test here that waits on real server ticks. Mob griefing has to hold through all 342 of them, which it
     * does as this suite's environment, not by anything the test sets itself.
     */
    @GameTest(maxTicks = 400, environment = TestEnvironments.HARD_MOB_GRIEFING)
    public void regularServerTicksDriveTheAdventurePlayerAction(GameTestHelper test) {
        var f = new Fixture(test);
        boolean[] held = {false};
        test.onEachTick(() -> { if (held[0]) f.punch(); });
        test.runAfterDelay(80, () -> {
            try {
                f.door(Blocks.OAK_DOOR); f.faceDoor();
                f.mining(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, f.lower);
                f.punch();
            } catch (RuntimeException | Error failure) { f.close(); throw failure; }
            test.runAfterDelay(20, () -> {
                try {
                    test.assertTrue(f.level.getBlockState(f.lower).is(Blocks.OAK_DOOR), "A single punch never auto-completes");
                    test.assertTrue(f.client.packets().stream().anyMatch(p -> p instanceof ClientboundBlockDestructionPacket progress
                            && progress.getId() == ~f.player.getId() && progress.getProgress() == -1), "Missing held input clears the owner's cracks");
                    f.mining(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, f.lower);
                    held[0] = true;
                } catch (RuntimeException | Error failure) { f.close(); throw failure; }
                test.runAfterDelay(242, () -> {
                    held[0] = false;
                    try {
                        test.assertTrue(f.level.getBlockState(f.lower).isAir() && f.level.getBlockState(f.lower.above()).isAir(),
                                "Production tick hook and continuous native punches complete the door");
                        test.assertValueEqual(f.player.gameMode.getGameModeForPlayer(), GameType.ADVENTURE, "Body remains in adventure mode");
                    } finally { f.close(); }
                    test.succeed();
                });
            });
        });
    }

    @GameTest(maxTicks = 200, environment = TestEnvironments.HARD_MOB_GRIEFING)
    public void releasingAttackResetsProgressAndRightClickNeverStartsIt(GameTestHelper test) {
        try (var f = new Fixture(test)) {
            f.door(Blocks.OAK_DOOR);
            f.tick(260);
            test.assertTrue(f.level.getBlockState(f.lower).is(Blocks.OAK_DOOR), "Looking without holding attack cannot break a door");
            test.assertValueEqual(f.interact(f.lower), InteractionResult.FAIL, "Old right-click activation has been removed");
            for (var pos : List.of(f.lower, f.lower.above()))
                test.assertTrue(f.client.packets().stream().anyMatch(p -> p instanceof ClientboundBlockUpdatePacket update && update.getPos().equals(pos)),
                        "Rejected right-click corrects both predicted-open halves");
            f.tick(260);
            test.assertTrue(f.level.getBlockState(f.lower).is(Blocks.OAK_DOOR), "Right-click plus looking still does not break it");
            for (var stop : List.of(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK,
                    ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK)) {
                f.mining(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, f.lower);
                f.hold(200);
                f.mining(stop, f.lower);
                f.tick(260);
                test.assertTrue(f.level.getBlockState(f.lower).is(Blocks.OAK_DOOR), "Release or premature finish stops progress immediately");
            }
            f.mining(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, f.lower.above());
            f.hold(239);
            test.assertTrue(f.level.getBlockState(f.lower).is(Blocks.OAK_DOOR), "Restart after release requires a full duration");
            f.hold(1);
            test.assertTrue(f.level.getBlockState(f.lower).isAir(), "Holding for the full duration completes");
        }
        test.succeed();
    }

    @GameTest(maxTicks = 200, environment = TestEnvironments.HARD_MOB_GRIEFING)
    public void inputPacketsKeepAdventureAuthorityAndRestoreMiningAttributes(GameTestHelper test) {
        try (var f = new Fixture(test)) {
            var speed = f.player.getAttribute(Attributes.BLOCK_BREAK_SPEED);
            speed.setBaseValue(2.5);
            f.door(Blocks.OAK_DOOR); f.client.clearPackets(); f.tick(1);
            test.assertValueEqual(f.player.gameMode.getGameModeForPlayer(), GameType.ADVENTURE, "Server game mode stays adventure");
            test.assertFalse(f.player.mayBuild(), "Server never grants building permission");
            test.assertValueEqual(f.player.getDestroySpeed(f.level.getBlockState(f.lower)), 0f, "Vanilla prediction cannot finish early");
            test.assertTrue(f.clientMode(GameType.SURVIVAL), "Only the owner's client receives native mining input mode");
            test.assertTrue(f.client.packets().stream().anyMatch(ClientboundUpdateAttributesPacket.class::isInstance), "Zero mining speed is sent to the owner");
            f.mining(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, f.lower);
            // This test plays its ticks within one step; the connection tick flushes the block-change acknowledgement.
            f.client.tickConnection();
            test.assertTrue(f.client.packets().stream().anyMatch(ClientboundBlockChangedAckPacket.class::isInstance), "Native handler acknowledges prediction sequences");
            f.hold(50);
            test.assertTrue(f.client.packets().stream().anyMatch(p -> p instanceof ClientboundBlockDestructionPacket progress
                    && progress.getId() == ~f.player.getId() && progress.getProgress() > 0), "Owner gets cracks under an ID distinct from local mining");
            f.mining(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, f.lower);
            f.tick(1); // A release is settled on the tick, after the batch it arrived in.
            test.assertTrue(f.client.packets().getLast() instanceof ClientboundBlockUpdatePacket, "Release resynchronizes the door");
            test.assertTrue(f.client.packets().stream().anyMatch(p -> p instanceof ClientboundBlockDestructionPacket progress
                    && progress.getId() == ~f.player.getId() && progress.getProgress() == -1), "Release clears owner progress");
            f.client.clearPackets(); MonsterMining.refreshInput(f.player);
            test.assertTrue(f.clientMode(GameType.SURVIVAL), "Cosmetic respawn can restore the active input mode");
            f.player.setYRot(180); f.tick(1);
            test.assertValueEqual(speed.getValue(), 2.5, "Looking away restores the original attribute without overwriting its base");
            test.assertTrue(f.clientMode(GameType.ADVENTURE), "Looking away restores native adventure input");
            f.faceDoor(); f.tick(1); MonsterRoles.onDisconnect(f.player);
            test.assertValueEqual(speed.getValue(), 2.5, "Disconnect leaves no mining modifier on the body");
            MonsterRoles.onJoin(f.player);
        }
        test.succeed();
    }

    private static final class Fixture implements AutoCloseable {
        final ServerPlayer player;
        final ServerLevel level;
        final BlockPos lower;
        final TestClient client;
        int sequence;

        Fixture(GameTestHelper test) {
            TestEnvironments.requireHardMobGriefing(test.getLevel());
            player = MonsterRoleGameTest.actor(test); level = player.level(); lower = player.blockPosition().south();
            client = new TestClient(level.getServer(), player.getGameProfile());
            client.attach(player);
            MonsterRoles.select(player, "zombie"); emptyHand(); faceDoor();
        }

        void emptyHand() { player.getInventory().setSelectedSlot(0); player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY); }
        void faceDoor() { player.setYRot(0); player.setXRot(0); }
        /** Pitch 0 looks over a one-block-tall target. Tip down until the crosshair actually meets it. */
        void aimAt(BlockPos pos) {
            var eye = player.getEyePosition();
            for (int pitch = 0; pitch <= 80; pitch += 5) {
                player.setXRot(pitch);
                var end = eye.add(player.getLookAngle().scale(8));
                var hit = level.clip(new net.minecraft.world.level.ClipContext(eye, end,
                        net.minecraft.world.level.ClipContext.Block.OUTLINE, net.minecraft.world.level.ClipContext.Fluid.NONE, player));
                if (hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK && hit.getBlockPos().equals(pos)) return;
            }
        }
        void griefing(boolean value) { level.getGameRules().set(GameRules.MOB_GRIEFING, value, level.getServer()); }
        void tick(int count) { for (int i = 0; i < count; i++) MonsterMining.tick(player); }
        void punch() { player.connection.handlePunch(ServerboundPunchPacket.INSTANCE); }
        void hold(int count) { for (int i = 0; i < count; i++) { punch(); MonsterMining.tick(player); } }
        void mining(ServerboundPlayerActionPacket.Action action, BlockPos pos) {
            player.connection.handlePlayerAction(new ServerboundPlayerActionPacket(action, pos, Direction.NORTH, ++sequence));
        }
        boolean use() { return MonsterMining.start(player, lower); }
        boolean clientMode(GameType mode) {
            return client.packets().stream().anyMatch(p -> p instanceof ClientboundGameEventPacket game
                    && game.getEvent() == ClientboundGameEventPacket.CHANGE_GAME_MODE && game.getParam() == mode.getId());
        }
        InteractionResult interact(BlockPos clicked) {
            return UseBlockCallback.EVENT.invoker().interact(player, level, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(clicked), Direction.NORTH, clicked, false));
        }
        void door(Block block) {
            level.setBlockAndUpdate(lower.above(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(lower, Blocks.AIR.defaultBlockState());
            var state = block.defaultBlockState();
            if (block instanceof DoorBlock) {
                state = state.setValue(DoorBlock.FACING, Direction.NORTH);
                level.setBlockAndUpdate(lower, state.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
                level.setBlockAndUpdate(lower.above(), state.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
            } else level.setBlockAndUpdate(lower, state);
        }
        void open() { ((DoorBlock) level.getBlockState(lower).getBlock()).setOpen(player, level, level.getBlockState(lower), lower, true); }
        RuntimeFixtures.Scope protect() {
            return RuntimeFixtures.protection(level.getServer(), candidate -> candidate == level);
        }
        @Override public void close() {
            MonsterRoles.clear(player);
            client.close();
            MonsterRoleGameTest.remove(player);
            TestEnvironments.restoreHardMobGriefing(level);
        }
    }

}
