package dev.rushorrot.protection.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.rushorrot.protection.ProtectionRuntime;
import net.minecraft.world.entity.decoration.BlockAttachedEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Every 100 ticks (26.3's {@code BlockAttachedEntity.tick}) a cushion, painting or item frame that no longer
 * {@code survives} (its support gone, a painting overlapping another) is discarded and dropped. Camp blocks never
 * change, but a pack can still hang one where nothing holds it; in a sealed level it stays as placed.
 */
@Mixin(BlockAttachedEntity.class)
public abstract class ProtectionHangingMixin {
    @ModifyExpressionValue(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/decoration/BlockAttachedEntity;survives()Z"))
    private boolean survives(boolean survives) {
        return survives || ProtectionRuntime.protectedEntity((BlockAttachedEntity) (Object) this);
    }
}
