package dev.hardrush.permission.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.ContextChain;
import com.mojang.brigadier.tree.CommandNode;
import dev.hardrush.permission.DraftCommandScope;
import java.util.ArrayList;
import java.util.Map;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The command allow list of a workshop draft ({@link DraftCommandScope}): checked where every typed command, command
 * block and minecart command meets (performCommand), and applied to the command tree a restricted player is sent.
 */
// TODO: [Refactor] Vanilla internals this depends on, to check after every Minecraft upgrade: performCommand is still
// where chat commands (signed and unsigned), command blocks and minecarts all run (functions never did, which is why
// function, schedule and execute if function stay refused); execute … run still redirects to the root, so a new root
// command in the context chain marks a new invocation; the allow list in DraftCommandRules against new commands
// and new execute subcommands; and DraftGameRules against new game rules and changed ones: a rule stays allowed only
// while MinecraftServer.onGameRuleChanged does nothing for it beyond the draft and every reader takes it from the
// draft's own level. GameRuleCommand must still register each rule as a literal (plain and namespaced id).
@Mixin(Commands.class)
public abstract class DraftCommandGateMixin {
    @WrapOperation(method = "performCommand",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/commands/Commands;finishParsing(Lcom/mojang/brigadier/ParseResults;Ljava/lang/String;Lnet/minecraft/commands/CommandSourceStack;)Lcom/mojang/brigadier/context/ContextChain;"))
    private ContextChain<CommandSourceStack> hardrush$draftAllowList(ParseResults<CommandSourceStack> parse, String command, CommandSourceStack sender,
            Operation<ContextChain<CommandSourceStack>> original) {
        var chain = original.call(parse, command, sender);
        if (chain == null || !DraftCommandScope.restricted(sender)
                || DraftCommandScope.admits(sender, chain.getTopContext(), ((Commands) (Object) this).getDispatcher().getRoot())) return chain;
        sender.sendFailure(Component.literal(DraftCommandScope.REFUSAL));
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @WrapOperation(method = "sendCommands",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/commands/Commands;fillUsableCommands(Lcom/mojang/brigadier/tree/CommandNode;Lcom/mojang/brigadier/tree/CommandNode;Ljava/lang/Object;Ljava/util/Map;)V"))
    private void hardrush$draftCommandTree(CommandNode source, CommandNode target, Object filter, Map converted, Operation<Void> original) {
        if (filter instanceof CommandSourceStack player && DraftCommandScope.restricted(player))
            DraftCommandScope.fillUsable(source, target, filter, converted, new ArrayList<>());
        else original.call(source, target, filter, converted);
    }
}
