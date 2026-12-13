package dev.rushorrot.monster.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.rushorrot.monster.MonsterBellAlarm;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** A bell resonates for and reveals monster players as it does raiders (docs/plan/钟声显形.md). */
@Mixin(BellBlockEntity.class)
public abstract class MonsterBellMixin {
    /** Both the resonance check (32 blocks) and the glow filter (48 blocks) ask the same raider question. */
    @WrapOperation(method={"areRaidersNearby", "isRaiderWithinRange"}, require=2, at=@At(value="INVOKE",
            target="Lnet/minecraft/world/entity/LivingEntity;is(Lnet/minecraft/tags/TagKey;)Z"))
    private static boolean raider(LivingEntity entity, TagKey<EntityType<?>> tag, Operation<Boolean> original) {
        return original.call(entity, tag) || MonsterBellAlarm.counts(entity);
    }

    /** A monster player glows longer than vanilla's 60 ticks; a vanilla raider keeps them. */
    @ModifyExpressionValue(method="glow", require=1, at=@At(value="CONSTANT", args="intValue=60"))
    private static int glowTicks(int vanillaTicks, @Local(argsOnly=true) LivingEntity raider) {
        return MonsterBellAlarm.glowTicks(raider, vanillaTicks);
    }
}
