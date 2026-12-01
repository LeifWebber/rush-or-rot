package dev.hardrush.world.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Turns off vanilla spawn protection regardless of {@code spawn-protection} in server.properties: the dusk pact already
 * shelters fresh arrivals, and the vanilla radius only kept non-op players from chopping the trees around spawn.
 * Lobby and other protected areas are guarded separately by {@code ProtectionRuntime}.
 */
@Mixin(DedicatedServer.class)
public abstract class SpawnProtectionMixin {
    @Inject(method = "isUnderSpawnProtection", at = @At("HEAD"), cancellable = true)
    private void hardrush$noSpawnProtection(ServerLevel level, BlockPos pos, Player player, CallbackInfoReturnable<Boolean> cir) {
        cir.setReturnValue(false);
    }
}
