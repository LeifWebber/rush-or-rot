package dev.hardrush.protection.mixin;

import java.util.OptionalInt;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The camp's honour rockets: whether one rides a glider, and its native burst without the block it hit. */
@Mixin(FireworkRocketEntity.class)
public interface FireworkRocketAccessor {
    /** The synchronized id of the entity a boosting rocket rides; empty for a free rocket. */
    @Accessor("DATA_ATTACHED_TO_TARGET")
    static EntityDataAccessor<OptionalInt> hardrush$attachedTarget() { throw new AssertionError(); }

    /** The native burst: the client's firework event, the game event, its blast damage, then removal. */
    @Invoker("explode")
    void hardrush$explode(ServerLevel level);
}
