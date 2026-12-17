package dev.rushorrot.monster.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.rushorrot.monster.MonsterDifficulty;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.LevelAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The one place vanilla reads a level's difficulty: neither {@code Level} nor {@code ServerLevel} overrides it, and
 * {@code ServerLevel.getCurrentDifficultyAt} builds the local difficulty from it.
 */
@Mixin(LevelAccessor.class)
public interface MonsterDifficultyLevelMixin {
    @ModifyReturnValue(method = "getDifficulty", at = @At("RETURN"))
    private Difficulty asRead(Difficulty actual) { return MonsterDifficulty.seen(actual); }
}
