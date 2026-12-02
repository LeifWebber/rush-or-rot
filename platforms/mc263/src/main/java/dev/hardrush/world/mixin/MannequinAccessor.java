package dev.hardrush.world.mixin;

import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.decoration.Mannequin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * The line a vanilla client draws under a mannequin's name ({@code ClientMannequin#belowNameDisplay}); vanilla keeps
 * its setters private. It defaults to the translated "Mannequin" label, which every packet-only model must either
 * replace or hide.
 */
@Mixin(Mannequin.class)
public interface MannequinAccessor {
    @Invoker("setDescription") void hardrush$setDescription(Component description);
    @Invoker("setHideDescription") void hardrush$setHideDescription(boolean hide);
}
