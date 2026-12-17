package dev.rushorrot.monster.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.rushorrot.monster.MonsterDifficulty;
import net.minecraft.world.entity.projectile.hurtingprojectile.WitherSkull;
import net.minecraft.world.phys.EntityHitResult;
import org.spongepowered.asm.mixin.Mixin;

/** A wither skull withers whoever it hit for as long as the difficulty says, read after the damage is dealt. */
@Mixin(WitherSkull.class)
public abstract class MonsterDifficultySkullMixin {
    @WrapMethod(method = "onHitEntity")
    private void strike(EntityHitResult hit, Operation<Void> original) {
        try (var ignored = MonsterDifficulty.striking(hit.getEntity())) {
            original.call(hit);
        }
    }
}
