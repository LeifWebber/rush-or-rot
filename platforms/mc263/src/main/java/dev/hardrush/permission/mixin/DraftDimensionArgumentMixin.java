package dev.hardrush.permission.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.hardrush.permission.DraftCommandScope;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** A restricted source names no dimension but its own draft: {@code execute in}, {@code execute if dimension}, {@code clone from|to}. */
// TODO: [Refactor] 26.3 resolves every dimension argument through DimensionArgument.getDimension (only ExecuteCommand
// and CloneCommands use it). After a Minecraft upgrade check for commands that take a level some other way.
@Mixin(DimensionArgument.class)
public abstract class DraftDimensionArgumentMixin {
    @ModifyReturnValue(method = "getDimension", at = @At("RETURN"))
    private static ServerLevel hardrush$ownDraftOnly(ServerLevel level, CommandContext<CommandSourceStack> context, String name)
            throws CommandSyntaxException {
        DraftCommandScope.requireOwnDimension(context.getSource(), level);
        return level;
    }
}
