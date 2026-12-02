package dev.hardrush.disguise.mixin;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The one byte holding every shared entity flag (on fire, sneaking, sprinting, ..., glowing, gliding). */
@Mixin(Entity.class)
public interface SharedFlagsAccessor {
    @Accessor("DATA_SHARED_FLAGS_ID")
    static EntityDataAccessor<Byte> hardrush$sharedFlags() { throw new AssertionError(); }
}
