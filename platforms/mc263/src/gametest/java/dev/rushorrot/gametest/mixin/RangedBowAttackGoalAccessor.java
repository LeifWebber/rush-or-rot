package dev.rushorrot.gametest.mixin;

import net.minecraft.world.entity.ai.goal.RangedBowAttackGoal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Test artifact only: the ticks a native bow user rests between shots, which vanilla keeps without a getter. */
@Mixin(RangedBowAttackGoal.class)
public interface RangedBowAttackGoalAccessor {
    @Accessor("attackIntervalMin") int ror$attackIntervalMin();
}
