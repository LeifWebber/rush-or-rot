package dev.rushorrot.world.mixin;

import com.mojang.math.Transformation;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Display.class)
public interface DisplayAccessor {
    @Invoker("setTransformation") void ror$setTransformation(Transformation transformation);
    @Invoker("setTransformationInterpolationDuration") void ror$setTransformationInterpolationDuration(int ticks);
    @Invoker("setTransformationInterpolationDelay") void ror$setTransformationInterpolationDelay(int ticks);
    @Invoker("setBillboardConstraints") void ror$setBillboardConstraints(Display.BillboardConstraints constraints);
    @Invoker("setBrightnessOverride") void ror$setBrightnessOverride(net.minecraft.util.Brightness brightness);
    /** The transformation that synced data describes, as a client would read it. */
    @Invoker("createTransformation") static Transformation ror$createTransformation(SynchedEntityData data) {
        throw new AssertionError("Mixin invoker");
    }
}
