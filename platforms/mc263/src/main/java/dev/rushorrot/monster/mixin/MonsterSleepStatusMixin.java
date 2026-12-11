package dev.rushorrot.monster.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.rushorrot.monster.MonsterRest;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.SleepStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** A monster player is left out of the players a night skip waits for, as a spectator is ({@link MonsterRest}). */
@Mixin(SleepStatus.class)
public abstract class MonsterSleepStatusMixin {
    @WrapOperation(method = "update", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerPlayer;isSpectator()Z"))
    private boolean sitsOut(ServerPlayer player, Operation<Boolean> original) {
        return original.call(player) || MonsterRest.sitsOut(player);
    }
}
