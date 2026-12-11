package dev.rushorrot.protection.mixin;

import dev.rushorrot.protection.LobbyInteractive;
import dev.rushorrot.protection.ProtectionRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Protects native fluid, explosion, fire and block-update paths as well as player edits. */
@Mixin(Level.class)
public abstract class ProtectionWorldMixin {
    @Inject(method="setBlock", at=@At("HEAD"), cancellable=true)
    private void set(BlockPos pos, BlockState state, int flags, int recursion, CallbackInfoReturnable<Boolean> ci) {
        if ((Object)this instanceof ServerLevel level && ProtectionRuntime.protectedLevel(level)
                && !ProtectionRuntime.ownedWriting(level) && !sameInteractive(level, pos, state)) ci.setReturnValue(false);
    }
    /** Door, button, lamp and similar state changes of the same block are the lobby's interactive decoration. */
    private static boolean sameInteractive(ServerLevel level, BlockPos pos, BlockState next) {
        BlockState old = level.getBlockState(pos);
        return old.is(next.getBlock()) && LobbyInteractive.propagates(old);
    }
    @Inject(method="destroyBlock", at=@At("HEAD"), cancellable=true)
    private void destroy(BlockPos pos, boolean drop, Entity entity, int recursion, CallbackInfoReturnable<Boolean> ci) {
        if ((Object)this instanceof ServerLevel level && ProtectionRuntime.protectedLevel(level)) ci.setReturnValue(false);
    }
}
