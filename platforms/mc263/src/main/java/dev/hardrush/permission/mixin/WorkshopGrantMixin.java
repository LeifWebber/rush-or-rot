package dev.hardrush.permission.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.hardrush.permission.WorkshopGrant;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A builder standing in their own draft holds 2 levels there (issue 145). {@code permissions()} is what every command
 * source, packet check and {@code canUseGameMasterBlocks} of vanilla reads; {@code getProfilePermissions} stays the real
 * operator list.
 */
// TODO: [Refactor] Relies on ServerPlayer.permissions() being the single source of a player's vanilla permissions
// (26.3: createCommandSourceStack, packet handlers, canUseGameMasterBlocks). After a Minecraft upgrade check its callers
// again, and that getProfilePermissions still has no other caller that should see the grant.
@Mixin(ServerPlayer.class)
public abstract class WorkshopGrantMixin {
    @ModifyReturnValue(method = "permissions", at = @At("RETURN"))
    private PermissionSet hardrush$draftGrant(PermissionSet real) {
        return WorkshopGrant.effective((ServerPlayer) (Object) this, real);
    }
}
