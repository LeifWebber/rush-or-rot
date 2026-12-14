package dev.rushorrot.revival.mixin;

import dev.rushorrot.revival.DeedTracking;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 26.3 {@code ItemStack.onCraftedBy(Player, int)} is what every result slot a player takes a made item from calls:
 * the crafting grids ({@code ResultSlot}, shift-click included), a villager's trade ({@code MerchantResultSlot}), a
 * furnace, a stonecutter and a smithing table. A crafter block calls {@code onCraftedBySystem} instead. 制作过某件物品
 * (docs/plan/复生补给解锁与商人对话.md 1.1) is read here.
 */
@Mixin(ItemStack.class)
public abstract class DeedCraftMixin {
    @Inject(method = "onCraftedBy(Lnet/minecraft/world/entity/player/Player;I)V", at = @At("HEAD"))
    private void ror$crafted(Player player, int craftCount, CallbackInfo ci) {
        DeedTracking.crafted(player, (ItemStack) (Object) this);
    }
}
