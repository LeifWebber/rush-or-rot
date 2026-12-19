package dev.rushorrot.player.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.rushorrot.lobby.pack.MarkerStands;
import dev.rushorrot.lobby.workshop.Toolkit;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ArmorStandItem;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Point and model marker items follow the click on a block's top face to its centre, an edge or a corner
 * ({@link MarkerStands#placement}), where vanilla's {@code ArmorStandItem.useOn} always takes the block's centre. Only
 * the spot changes: vanilla still checks the stand's box there, applies the item's entity data, faces the placer and
 * plays the sound, and every other armor stand item keeps the centre. A custom figure's marker also takes its placer
 * as whom it shows.
 */
@Mixin(ArmorStandItem.class)
public abstract class WorkshopMarkerPlacementMixin {
    @ModifyExpressionValue(method = "useOn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/phys/Vec3;atBottomCenterOf(Lnet/minecraft/core/Vec3i;)Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 ror$markerSpot(Vec3 centre, @Local(argsOnly = true) UseOnContext context) {
        return MarkerStands.placement(context.getItemInHand(), context.getClickedFace(), context.getClickLocation(), centre);
    }

    /**
     * The stand is created at the cell's centre; move it to the spot the box was checked at, keeping vanilla's height.
     * The item's entity data is on it by now: a marker that remembers who placed it learns so here, before it joins
     * the world ({@link Toolkit#placing}).
     */
    @WrapOperation(method = "useOn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/decoration/ArmorStand;snapTo(DDDFF)V"))
    private void ror$standAtSpot(ArmorStand stand, double x, double y, double z, float yRot, float xRot,
                                      Operation<Void> original, @Local Vec3 spot, @Local(argsOnly = true) UseOnContext context) {
        original.call(stand, spot.x, y, spot.z, yRot, xRot);
        Toolkit.placing(context.getPlayer(), stand);
    }
}
