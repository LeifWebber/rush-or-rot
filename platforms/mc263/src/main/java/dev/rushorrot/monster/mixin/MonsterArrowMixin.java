package dev.rushorrot.monster.mixin;
import dev.rushorrot.monster.MonsterRoles;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
@Mixin(AbstractArrow.class)
public abstract class MonsterArrowMixin {
    /**
     * An overdrawn arrow's crit is only its particle trail (docs/plan/骷髅专武.md §4.4): its hit skips the native crit's
     * random extra damage, the one read of the flag in AbstractArrow.onHitEntity. The synced flag, and so the trail,
     * stays.
     */
    @WrapOperation(method="onHitEntity", at=@At(value="INVOKE", target="Lnet/minecraft/world/entity/projectile/arrow/AbstractArrow;isCritArrow()Z"))
    private boolean noOverdrawnCritDamage(AbstractArrow arrow, Operation<Boolean> original) {
        return !dev.rushorrot.monster.MonsterBow.overdrawn(arrow) && original.call(arrow);
    }
    @ModifyArg(method="onHitEntity", at=@At(value="INVOKE", target="Lnet/minecraft/world/damagesource/DamageSources;arrow(Lnet/minecraft/world/entity/projectile/arrow/AbstractArrow;Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/damagesource/DamageSource;"), index=1)
    private Entity nativeSource(Entity owner) {
        return MonsterRoles.nativeArrowShooter((AbstractArrow)(Object)this, owner);
    }
}
