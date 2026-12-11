package dev.rushorrot.monster;

import com.mojang.datafixers.util.Either;
import dev.rushorrot.gametest.MonsterRoleGameTest;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.SleepStatus;
import net.minecraft.util.Unit;
import net.minecraft.world.attribute.BedRule;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BedPart;

/** A deployed monster player never holds up the humans' night skip, but keeps them awake from close by ({@link MonsterRest}). */
public final class MonsterRestGameTest {
    /** Sleeping is allowed whatever the hour, so the shared test level's clock stays as it is; no spawn point is set. */
    private static final BedRule ANY_HOUR = new BedRule(BedRule.Rule.ALWAYS, BedRule.Rule.NEVER, false, false, Optional.empty());

    @GameTest(maxTicks = 200)
    public void monsterPlayersSitOutSleepButKeepNearbyHumansAwake(GameTestHelper test) {
        var monster = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        var level = human.level();
        var center = human.blockPosition();
        var head = center.east(3);
        var foot = head.west();
        Runnable cleanup = () -> {
            if (human.isSleeping()) human.stopSleepInBed(true, true);
            level.setBlockAndUpdate(head, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(foot, Blocks.AIR.defaultBlockState());
            MonsterRoleGameTest.remove(monster); MonsterRoleGameTest.remove(human);
        };
        test.startSequence()
                .thenIdle(80)
                .thenExecute(guarded(cleanup, () -> {
                    test.assertValueEqual(needed(human, monster), 2, "Before it turns, the monster's player counts like any other");
                    MonsterRoles.select(monster, "zombie");
                    test.assertValueEqual(needed(human, monster), 1, "A monster player sits out the count a night skip waits for");

                    var bed = Blocks.BED.pick(DyeColor.RED).defaultBlockState().setValue(AbstractBedBlock.FACING, Direction.EAST);
                    level.setBlockAndUpdate(head, bed.setValue(AbstractBedBlock.PART, BedPart.HEAD));
                    level.setBlockAndUpdate(foot, bed.setValue(AbstractBedBlock.PART, BedPart.FOOT));

                    stand(monster, head.south(4));
                    test.assertTrue(sleep(human, head).left().equals(Optional.of(Player.BedSleepingProblem.NOT_SAFE)),
                            "A monster player 4 blocks from the bed is one of the monsters nearby");

                    stand(monster, center.west(6));
                    test.assertTrue(sleep(human, head).right().isPresent() && human.isSleeping(),
                            "A monster player 9 blocks away is beyond the native 8-block reach");
                    // Woken in the same tick: the shared level never sees enough sleepers to skip the night.
                    human.stopSleepInBed(true, true);

                    stand(monster, head.south(4));
                    MonsterRoles.clear(monster);
                    test.assertTrue(sleep(human, head).right().isPresent(), "Once it leaves the monster form it disturbs nobody");
                    cleanup.run();
                }))
                .thenSucceed();
    }

    /** Sleepers a night skip needs at 100% among these players, counted by vanilla's own status. */
    private static int needed(ServerPlayer... players) {
        var status = new SleepStatus();
        status.update(List.of(players));
        return status.sleepersNeeded(100);
    }

    private static void stand(ServerPlayer player, BlockPos pos) {
        player.teleportTo(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
    }

    private static Either<Player.BedSleepingProblem, Unit> sleep(ServerPlayer player, BlockPos head) {
        return player.startSleepInBed((AbstractBedBlock) Blocks.BED.pick(DyeColor.RED), player.level().getBlockState(head), ANY_HOUR, head);
    }

    private static Runnable guarded(Runnable cleanup, Runnable step) {
        return () -> {
            try { step.run(); } catch (Throwable failure) { cleanup.run(); throw failure; }
        };
    }
}
