package dev.rushorrot.monster.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.rushorrot.monster.MonsterRest;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** A monster player near the bed counts as one of the native "monsters nearby" ({@link MonsterRest}). */
@Mixin(ServerPlayer.class)
public abstract class MonsterRestMixin {
    /** The only list check in the method: whether the native monster search around the bed came back empty. */
    @ModifyExpressionValue(method = "startSleepInBed", at = @At(value = "INVOKE", target = "Ljava/util/List;isEmpty()Z"))
    private boolean noMonsterPlayerNearby(boolean noMonsters, @Local(argsOnly = true) BlockPos bed) {
        return noMonsters && !MonsterRest.disturbs((ServerPlayer) (Object) this, bed);
    }
}
