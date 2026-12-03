package dev.hardrush.permission.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.hardrush.permission.DraftCommandScope;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Selectors of a restricted source find entities of its own draft only: {@code @a @e @p @r @n} search that level alone
 * (so sorting and limits pick among the draft's entities), names, UUIDs and {@code @s} are cut down afterwards. Command
 * arguments, score holders, profiles and text components all resolve through these two methods.
 */
// TODO: [Refactor] Depends on EntitySelector.findEntities/findPlayers being where every selector resolves, and on
// isWorldLimited() choosing between the sender's level and all levels. Check both after a Minecraft upgrade.
@Mixin(EntitySelector.class)
public abstract class DraftEntitySelectorMixin {
    @ModifyExpressionValue(method = {"findEntities", "findPlayers"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/commands/arguments/selector/EntitySelector;isWorldLimited()Z"))
    private boolean hardrush$searchOwnDraft(boolean worldLimited, CommandSourceStack sender) {
        return worldLimited || DraftCommandScope.restricted(sender);
    }

    @ModifyReturnValue(method = "findEntities", at = @At("RETURN"))
    private List<? extends Entity> hardrush$ownDraftEntities(List<? extends Entity> found, CommandSourceStack sender) {
        return DraftCommandScope.sameDraft(sender, found);
    }

    @ModifyReturnValue(method = "findPlayers", at = @At("RETURN"))
    private List<ServerPlayer> hardrush$ownDraftPlayers(List<ServerPlayer> found, CommandSourceStack sender) {
        return DraftCommandScope.sameDraft(sender, found);
    }
}
