package dev.rushorrot.gametest.mixin;

import net.minecraft.world.entity.ai.goal.RangedBowAttackGoal;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Test artifact only: the bow goal whose rest between shots {@code AbstractSkeleton.reassessWeaponGoal} sets. */
@Mixin(AbstractSkeleton.class)
public interface SkeletonBowGoalAccessor {
    @Accessor("bowGoal") RangedBowAttackGoal<AbstractSkeleton> ror$bowGoal();
}
