package dev.hardrush.gametest.mixin;

import net.minecraft.world.entity.Mob;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Test artifact only: {@code Mob.aiStep}'s daylight step for {@code burn_in_daylight} mobs, run many times within one
 * tick so a test fixes the time of day and weather only for that tick instead of waiting on a 1-in-25 roll per tick.
 */
@Mixin(Mob.class)
public interface MobSunBurnInvoker {
    @Invoker("burnUndead") void hardrush$burnUndead();
}
