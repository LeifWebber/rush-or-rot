package dev.hardrush.world.mixin;

import com.mojang.math.Transformation;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Display.class)
public interface DisplayAccessor {
    @Invoker("setTransformation") void hardrush$setTransformation(Transformation transformation);
    @Invoker("setTransformationInterpolationDuration") void hardrush$setTransformationInterpolationDuration(int ticks);
    @Invoker("setTransformationInterpolationDelay") void hardrush$setTransformationInterpolationDelay(int ticks);
    @Invoker("setBillboardConstraints") void hardrush$setBillboardConstraints(Display.BillboardConstraints constraints);
    @Invoker("setBrightnessOverride") void hardrush$setBrightnessOverride(net.minecraft.util.Brightness brightness);
    /** The transformation that synced data describes, as a client would read it. */
    @Invoker("createTransformation") static Transformation hardrush$createTransformation(SynchedEntityData data) {
        throw new AssertionError("Mixin invoker");
    }
}
