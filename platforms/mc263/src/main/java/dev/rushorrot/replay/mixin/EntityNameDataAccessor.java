package dev.rushorrot.replay.mixin;

import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The entity data a name tag is drawn from: an entity's custom name, and whether it shows above the head always rather
 * than only under the crosshair. Applied only by {@link dev.rushorrot.replay.ReplayMixinPlugin}, like every caller.
 */
@Mixin(Entity.class)
public interface EntityNameDataAccessor {
    @Accessor("DATA_CUSTOM_NAME")
    static EntityDataAccessor<Optional<Component>> ror$customName() { throw new AssertionError(); }

    @Accessor("DATA_CUSTOM_NAME_VISIBLE")
    static EntityDataAccessor<Boolean> ror$customNameVisible() { throw new AssertionError(); }
}
