package dev.rushorrot.player.mixin;

import dev.rushorrot.monster.MonsterRoles;
import dev.rushorrot.player.PlayerProfiles;
import dev.rushorrot.record.ProgressRuntime;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerAdvancements.class)
public abstract class PlayerAdvancementIsolationMixin {
    @Shadow private ServerPlayer player;
    @Inject(method = "award", at = @At("HEAD"), cancellable = true)
    private void ror$holdProgress(AdvancementHolder holder, String criterion, CallbackInfoReturnable<Boolean> ci) {
        if (PlayerProfiles.isLocked(player) || MonsterRoles.isMonster(player)
                || dev.rushorrot.celebration.CelebrationRuntime.sealsProgress(player)) ci.setReturnValue(false);
    }

    @Inject(method = "award", at = @At("RETURN"))
    private void ror$completedProgress(AdvancementHolder holder, String criterion, CallbackInfoReturnable<Boolean> ci) {
        ProgressRuntime.advancementAwarded(player, holder, ci.getReturnValue());
        dev.rushorrot.bounty.BountyRuntime.advancementAwarded(player, holder, ci.getReturnValue());
        dev.rushorrot.revival.DeedTracking.advancementAwarded(player, holder, ci.getReturnValue());
    }
}
