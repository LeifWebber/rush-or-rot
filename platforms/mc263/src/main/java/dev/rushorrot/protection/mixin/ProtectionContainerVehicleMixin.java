package dev.rushorrot.protection.mixin;

import dev.rushorrot.protection.ProtectionRuntime;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.boat.AbstractChestBoat;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecartContainer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A chest boat, chest raft or container minecart in a sealed level never opens: it makes no menu, so
 * {@code ServerPlayer.openMenu} opens nothing, whichever way it was asked (a sneaking right click, a click on a full
 * chest boat, the inventory key while sitting in one). The network guards already keep those clicks away; this holds
 * whatever reaches vanilla anyway, since camp seats let plain clicks on chest boats through.
 */
@Mixin({AbstractChestBoat.class, AbstractMinecartContainer.class})
public abstract class ProtectionContainerVehicleMixin {
    @Inject(method = "createMenu(ILnet/minecraft/world/entity/player/Inventory;Lnet/minecraft/world/entity/player/Player;)Lnet/minecraft/world/inventory/AbstractContainerMenu;",
            at = @At("HEAD"), cancellable = true)
    private void sealed(int containerId, Inventory inventory, Player player, CallbackInfoReturnable<AbstractContainerMenu> ci) {
        if (ProtectionRuntime.protectedEntity((Entity) (Object) this)) ci.setReturnValue(null);
    }
}
