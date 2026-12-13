package dev.rushorrot.monster;

import dev.rushorrot.core.hunt.BellAlarm;
import dev.rushorrot.gametest.MonsterRoleGameTest;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Blocks;

/**
 * docs/plan/钟声显形.md: vanilla's bell reveals monster players as raiders, every time it rings, for longer than vanilla's
 * raiders and through invisibility. The look stays a manual check.
 */
public final class MonsterBellGameTest {
    /** Vanilla resonates from the fifth tick for forty more, then glows; a margin covers the tick the ring lands in. */
    private static final int REVEAL_TICKS = 50;

    @GameTest(maxTicks = 400)
    public void aRungBellRevealsMonsterPlayersOnlyEveryTime(GameTestHelper test) {
        // Glow handed out at the end of resonance, checked a few ticks later: still well above vanilla's 60.
        int monsterGlowFloor = BellAlarm.GLOW_SECONDS * 20 - REVEAL_TICKS;
        var monster = MonsterRoleGameTest.actor(test);
        // Two more actors join the first one's arena, a few blocks from the bell.
        var partner = MonsterRoleGameTest.actor(test);
        var human = MonsterRoleGameTest.actor(test);
        var level = monster.level();
        var bell = monster.blockPosition().east(2);
        // A native zombie is no raider; a pillager is one and keeps vanilla's glow.
        var natives = new Mob[2];
        Runnable cleanup = () -> {
            for (var mob : natives) if (mob != null) mob.discard();
            level.setBlockAndUpdate(bell, Blocks.AIR.defaultBlockState());
            MonsterRoleGameTest.remove(monster); MonsterRoleGameTest.remove(partner); MonsterRoleGameTest.remove(human);
        };
        test.startSequence()
                .thenIdle(80)
                .thenExecute(guarded(cleanup, () -> {
                    MonsterRoles.select(monster, "zombie");
                    partner.teleportTo(monster.getX(), monster.getY(), monster.getZ() + 4);
                    MonsterRoles.select(partner, "skeleton");
                    partner.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, 2400));
                    human.teleportTo(monster.getX() - 4, monster.getY(), monster.getZ() - 4);
                    natives[0] = still(level, EntityTypes.ZOMBIE.create(level, EntitySpawnReason.MOB_SUMMONED), monster.getX() - 2, monster.getY(), monster.getZ());
                    natives[1] = still(level, EntityTypes.PILLAGER.create(level, EntitySpawnReason.MOB_SUMMONED), monster.getX() - 2, monster.getY(), monster.getZ() + 3);
                    level.setBlockAndUpdate(bell, Blocks.BELL.defaultBlockState());
                    ring(level, bell);
                }))
                .thenIdle(REVEAL_TICKS)
                .thenExecute(guarded(cleanup, () -> {
                    test.assertTrue(monster.hasEffect(MobEffects.GLOWING), "The bell reveals the monster player");
                    test.assertTrue(monster.isCurrentlyGlowing(), "The disguise mirrors the owner's glow");
                    test.assertTrue(monster.getEffect(MobEffects.GLOWING).getDuration() > monsterGlowFloor,
                            "A monster player glows for the rules' time, longer than vanilla's raiders");
                    test.assertTrue(partner.hasEffect(MobEffects.GLOWING), "Every monster player in range glows");
                    test.assertTrue(partner.isInvisible() && partner.isCurrentlyGlowing(),
                            "Invisibility hides no monster player: the disguise mirrors both, so its outline shows");
                    test.assertFalse(human.hasEffect(MobEffects.GLOWING), "A human never glows");
                    test.assertFalse(natives[0].hasEffect(MobEffects.GLOWING), "A native zombie is no raider and stays dark");
                    test.assertTrue(natives[1].hasEffect(MobEffects.GLOWING) && natives[1].getEffect(MobEffects.GLOWING).getDuration() <= 60,
                            "A vanilla raider glows for vanilla's 60 ticks");
                    monster.removeEffect(MobEffects.GLOWING); partner.removeEffect(MobEffects.GLOWING);
                    ring(level, bell);
                }))
                .thenIdle(REVEAL_TICKS)
                .thenExecute(guarded(cleanup, () -> {
                    test.assertTrue(monster.hasEffect(MobEffects.GLOWING) && partner.hasEffect(MobEffects.GLOWING),
                            "A bell never rests: ringing it again reveals again");
                    cleanup.run();
                }))
                .thenSucceed();
    }

    private static Mob still(net.minecraft.server.level.ServerLevel level, Mob mob, double x, double y, double z) {
        mob.setNoAi(true);
        // Kept from burning in a sunlit arena.
        mob.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
        mob.snapTo(x, y, z, 0, 0);
        level.addFreshEntity(mob);
        return mob;
    }

    private static void ring(net.minecraft.server.level.ServerLevel level, BlockPos pos) {
        if (!((BellBlock) Blocks.BELL).attemptToRing(level, pos, Direction.NORTH)) throw new IllegalStateException("The bell did not ring");
    }

    private static Runnable guarded(Runnable cleanup, Runnable step) {
        return () -> {
            try { step.run(); } catch (Throwable failure) { cleanup.run(); throw failure; }
        };
    }

}
