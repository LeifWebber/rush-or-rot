package dev.hardrush.permission.mixin;

import dev.hardrush.permission.DraftCommandScope;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Portal;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A draft's edge (issue 145). Nothing standing in a draft, players included, starts a portal's teleport: working out
 * the destination already changes it (an end portal builds the obsidian platform in the real End before anybody
 * moves). And no non-player entity crosses between a draft and another level by any teleport: a command block minecart
 * that got out would run its commands unrestricted, a pearl owned by a round mob would pull the mob in. Players are
 * ProtectionRuntime.rejectMove's (ServerPlayer overrides teleport).
 */
// TODO: [Refactor] 26.3 internals: every portal block (end portal, end gateway, nether portal) starts its teleport
// through Entity.setAsInsidePortal, which no subclass overrides, and every non-player entity changes level through
// Entity.teleport(TeleportTransition) (portals, commands, pearls, passengers). Check both after a Minecraft upgrade.
@Mixin(Entity.class)
public abstract class DraftEntityTeleportMixin {
    @Inject(method = "setAsInsidePortal(Lnet/minecraft/world/level/block/Portal;Lnet/minecraft/core/BlockPos;)V", at = @At("HEAD"), cancellable = true)
    private void hardrush$noPortalsInDrafts(Portal portal, BlockPos pos, CallbackInfo ci) {
        if (DraftCommandScope.refusesPortal((Entity) (Object) this)) ci.cancel();
    }

    @Inject(method = "teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/world/entity/Entity;",
            at = @At("HEAD"), cancellable = true)
    private void hardrush$stayInDraft(TeleportTransition transition, CallbackInfoReturnable<Entity> cir) {
        if (DraftCommandScope.keepsInDraft((Entity) (Object) this, transition)) cir.setReturnValue(null);
    }
}
