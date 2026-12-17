package dev.rushorrot.gametest.mixin;

import dev.rushorrot.gametest.DifficultyProbe;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Test artifact only: a tagged creature records the level's difficulty as it reads it when its tick begins. */
@Mixin(LivingEntity.class)
public abstract class DifficultyProbeMixin {
    @Inject(method = "tick", at = @At("HEAD"))
    private void ror$probe(CallbackInfo ci) {
        var self = (LivingEntity) (Object) this;
        if (!self.level().isClientSide() && self.entityTags().contains(DifficultyProbe.TAG))
            DifficultyProbe.read(self, self.level().getDifficulty());
    }
}
