package dev.rushorrot.monster.mixin;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
@Mixin(Mob.class)
public interface MonsterMobAccessor {
    @Accessor("targetSelector") GoalSelector ror$targetSelector();
    @Accessor("goalSelector") GoalSelector ror$goalSelector();
}
