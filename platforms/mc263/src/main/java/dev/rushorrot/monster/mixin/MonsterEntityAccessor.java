package dev.rushorrot.monster.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Entity.class)
public interface MonsterEntityAccessor {
    @Invoker("updateFluidInteraction") boolean ror$updateFluidInteraction();
    @Accessor("wasInPowderSnow") boolean ror$wasInPowderSnow();
    @Accessor("wasInPowderSnow") void ror$setWasInPowderSnow(boolean value);
}
