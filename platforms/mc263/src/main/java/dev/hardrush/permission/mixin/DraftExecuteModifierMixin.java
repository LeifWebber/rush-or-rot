package dev.hardrush.permission.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.brigadier.ResultConsumer;
import com.mojang.brigadier.context.CommandContext;
import dev.hardrush.permission.DraftCommandScope;
import java.util.Collection;
import net.minecraft.commands.execution.tasks.BuildContexts;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Every {@code execute} modifier (as, at, in, on, positioned, summon …) turns one source into new ones here. A
 * restricted source keeps only those still in its draft: {@code execute on owner} and its kin find entities without a
 * selector, and the dimension argument already refuses {@code execute in}.
 */
// TODO: [Refactor] Depends on BuildContexts.execute running every non-custom redirect modifier through
// ContextChain.runModifier (26.3). Custom modifiers (execute if function, return run) bypass it; the allow list refuses
// those today. Check after a Minecraft upgrade, together with any new execute subcommand.
@Mixin(BuildContexts.class)
public abstract class DraftExecuteModifierMixin {
    @SuppressWarnings({"unchecked", "rawtypes"})
    @WrapOperation(method = "execute",
            at = @At(value = "INVOKE", target = "Lcom/mojang/brigadier/context/ContextChain;runModifier(Lcom/mojang/brigadier/context/CommandContext;Ljava/lang/Object;Lcom/mojang/brigadier/ResultConsumer;Z)Ljava/util/Collection;"))
    private Collection hardrush$stayInDraft(CommandContext context, Object source, ResultConsumer consumer, boolean forked, Operation<Collection> original) {
        return DraftCommandScope.stayInDraft(source, original.call(context, source, consumer, forked));
    }
}
