package dev.rushorrot.player.mixin;

import dev.rushorrot.player.PlayerProfiles;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.level.storage.ValueInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayer.class)
public abstract class PlayerIsolationEntityMixin {
    @Inject(method = {"loadAndSpawnParentVehicle", "loadAndSpawnEnderPearls"}, at = @At("HEAD"), cancellable = true)
    private void ror$holdLateLoginEntities(ValueInput input, CallbackInfo ci) {
        if (PlayerProfiles.sealed((ServerPlayer) (Object) this)) ci.cancel();
    }
    @Inject(method = "doTick", at = @At("HEAD"), cancellable = true)
    private void ror$holdSimulation(CallbackInfo ci) {
        if (PlayerProfiles.simulationFrozen((ServerPlayer) (Object) this)) ci.cancel();
    }
    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void ror$holdWorldTick(CallbackInfo ci) {
        var player = (ServerPlayer) (Object) this;
        if (PlayerProfiles.simulationFrozen(player)) {
            if (player.connection != null) player.connection.tickClientLoadTimeout();
            ci.cancel();
        }
    }
    @Inject(method = "hurtServer", at = @At("HEAD"), cancellable = true)
    private void ror$holdDamage(ServerLevel level, DamageSource source, float amount, CallbackInfoReturnable<Boolean> ci) {
        if (PlayerProfiles.sealed((ServerPlayer) (Object) this)) ci.setReturnValue(false);
    }
}
