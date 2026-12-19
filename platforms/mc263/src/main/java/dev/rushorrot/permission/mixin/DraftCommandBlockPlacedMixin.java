package dev.rushorrot.permission.mixin;

import dev.rushorrot.permission.DraftCommandScope;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.CommandBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A builder who places a command block in a draft is told it will not be published (all three kinds share this class). */
@Mixin(CommandBlock.class)
public abstract class DraftCommandBlockPlacedMixin {
    @Inject(method = "setPlacedBy", at = @At("TAIL"))
    private void ror$notPublished(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity by, ItemStack itemStack, CallbackInfo ci) {
        DraftCommandScope.placedCommandBlock(level, by);
    }
}
