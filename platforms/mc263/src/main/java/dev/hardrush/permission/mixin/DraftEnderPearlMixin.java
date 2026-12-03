package dev.hardrush.permission.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.hardrush.world.LobbyDimension;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A pearl landing in a workshop draft never carries an owner who is elsewhere (issue 145): a builder can summon one
 * with anybody's UUID as owner, and vanilla pulls the owner across levels. ProtectionRuntime.rejectMove already keeps
 * ordinary players out of drafts, but real operators may come in from anywhere, so a pearl could still pull an operator
 * out of a round's world. Owners standing in the same draft (a builder's own pearl) are unaffected.
 */
// TODO: [Refactor] 26.3's ThrownEnderpearl decides in isAllowedToTeleportOwner(owner, pearlLevel) whether the owner
// may be teleported to the pearl, across levels included. After a Minecraft upgrade check that this is still the one
// place that lets a pearl move its owner.
@Mixin(ThrownEnderpearl.class)
public abstract class DraftEnderPearlMixin {
    @ModifyReturnValue(method = "isAllowedToTeleportOwner", at = @At("RETURN"))
    private static boolean hardrush$noOwnerFromOutsideTheDraft(boolean allowed, Entity owner, Level pearlLevel) {
        return allowed && !(pearlLevel instanceof ServerLevel level && LobbyDimension.isWorkshop(level) && owner.level() != level);
    }
}
