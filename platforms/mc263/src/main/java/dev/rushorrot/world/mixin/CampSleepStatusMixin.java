package dev.rushorrot.world.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.rushorrot.world.CampSleep;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.SleepStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Camp sleepers are left out of the players a night skip waits for, as a spectator is ({@link CampSleep#sitsOut}): with
 * none counted, 26.3's {@code ServerLevel.tick} never finds enough of them asleep, so it neither moves the clock nor
 * calls {@code wakeUpAllPlayers}, and {@code announceSleepStatus} has nothing to announce. Chains with the monster
 * players' own wrap of the same call (MonsterSleepStatusMixin).
 */
@Mixin(SleepStatus.class)
public abstract class CampSleepStatusMixin {
    @WrapOperation(method = "update", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;isSpectator()Z"))
    private boolean campSitsOut(ServerPlayer player, Operation<Boolean> original) {
        return original.call(player) || CampSleep.sitsOut(player);
    }
}
