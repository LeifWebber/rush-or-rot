package dev.hardrush.permission.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.hardrush.permission.WorkshopGrant;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The client learns its operator level (entity events 24–28) and command tree from here: a builder in their draft is
 * told 2 levels, so F3+F4, selectors and completion work; anywhere else the real level.
 */
// TODO: [Refactor] 26.3 sends the level through sendPlayerPermissionLevel(ServerPlayer) reading getProfilePermissions.
// After a Minecraft upgrade check that this is still the only place the level reaches the client, and where vanilla
// calls it (login, respawn, op/deop, cross-level teleport before setServerLevel); DraftCommandScope.resync covers the rest.
@Mixin(PlayerList.class)
public abstract class WorkshopGrantSyncMixin {
    @WrapOperation(method = "sendPlayerPermissionLevel(Lnet/minecraft/server/level/ServerPlayer;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;getProfilePermissions(Lnet/minecraft/server/players/NameAndId;)Lnet/minecraft/server/permissions/LevelBasedPermissionSet;"))
    private LevelBasedPermissionSet hardrush$draftGrant(MinecraftServer server, NameAndId profile, Operation<LevelBasedPermissionSet> original,
            ServerPlayer player) {
        return WorkshopGrant.effective(player, original.call(server, profile));
    }
}
