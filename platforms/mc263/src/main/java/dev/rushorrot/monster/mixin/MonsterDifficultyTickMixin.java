package dev.rushorrot.monster.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.rushorrot.monster.MonsterDifficulty;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Each entity ticks reading the difficulty of its own side; a rider is asked apart from what it rides. */
@Mixin(ServerLevel.class)
public abstract class MonsterDifficultyTickMixin {
    @WrapOperation(method = "tickNonPassenger", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;tick()V"))
    private void tick(Entity entity, Operation<Void> original) {
        try (var ignored = MonsterDifficulty.as(entity)) { original.call(entity); }
    }

    @WrapOperation(method = "tickPassenger", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;rideTick()V"))
    private void rideTick(Entity entity, Operation<Void> original) {
        try (var ignored = MonsterDifficulty.as(entity)) { original.call(entity); }
    }
}
