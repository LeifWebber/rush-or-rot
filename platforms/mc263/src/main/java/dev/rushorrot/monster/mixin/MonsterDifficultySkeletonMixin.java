package dev.rushorrot.monster.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.rushorrot.monster.MonsterDifficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.skeleton.AbstractSkeleton;
import org.spongepowered.asm.mixin.Mixin;

/**
 * A skeleton fixes its rest between shots from the difficulty whenever it is loaded or its equipment changes, off its
 * tick, and keeps it until the next time: a companion's is hard's however it came to work it out. A skeleton not of
 * the monster side reads whatever its caller reads.
 */
@Mixin(AbstractSkeleton.class)
public abstract class MonsterDifficultySkeletonMixin {
    @WrapMethod(method = "reassessWeaponGoal")
    private void rest(Operation<Void> original) {
        if (!MonsterDifficulty.side((Entity) (Object) this)) { original.call(); return; }
        try (var hard = MonsterDifficulty.pin()) { original.call(); }
    }
}
