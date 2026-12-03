package dev.hardrush.permission.mixin;

import dev.hardrush.permission.DraftCommandScope;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Nothing but a player leaves a draft for another level: a portal there leads into the real End or Nether, and a
 * command block minecart that got out would run its commands unrestricted. Players are PlayerProfiles.rejectBuilderMove's
 * (ServerPlayer overrides this method).
 */
// TODO: [Refactor] 26.3 moves every non-player entity between levels through Entity.teleport(TeleportTransition)
// (portals, commands, passengers). Check after a Minecraft upgrade that no other path changes an entity's level.
@Mixin(Entity.class)
public abstract class DraftEntityTeleportMixin {
    @Inject(method = "teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/world/entity/Entity;",
            at = @At("HEAD"), cancellable = true)
    private void hardrush$stayInDraft(TeleportTransition transition, CallbackInfoReturnable<Entity> cir) {
        if (DraftCommandScope.keepsInDraft((Entity) (Object) this, transition)) cir.setReturnValue(null);
    }
}
