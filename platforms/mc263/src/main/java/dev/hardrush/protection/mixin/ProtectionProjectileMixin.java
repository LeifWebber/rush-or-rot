package dev.hardrush.protection.mixin;

import dev.hardrush.lobby.CampHonours;
import dev.hardrush.protection.ProtectionRuntime;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ProjectileDeflection;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import net.minecraft.world.entity.projectile.Projectile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Projectile.class)
public abstract class ProtectionProjectileMixin {
    @Inject(method="hitTargetOrDeflectSelf", at=@At("HEAD"), cancellable=true)
    private void hit(HitResult hit, CallbackInfoReturnable<ProjectileDeflection> ci) {
        var projectile = (Projectile)(Object)this;
        // A camp honour rocket boosting a glider rides on until its lifetime ends, whatever it brushes past; a free one
        // bursts natively where it hits. Neither reaches onHitBlock/onHitEntity, so no block reacts to it (targets,
        // bells, decorated pots) and the burst's blast is refused by the camp like any other damage.
        if (projectile instanceof FireworkRocketEntity rocket && CampHonours.campRocket(rocket)) {
            if (!CampHonours.attached(rocket) && rocket.level() instanceof ServerLevel level)
                ((FireworkRocketAccessor) rocket).hardrush$explode(level);
            ci.setReturnValue(ProjectileDeflection.NONE);
            return;
        }
        if (ProtectionRuntime.rejectProjectilePath(projectile)) {
            projectile.discard(); ci.setReturnValue(ProjectileDeflection.NONE);
        }
    }
    @Inject(method="setOwner(Lnet/minecraft/world/entity/Entity;)V", at=@At("TAIL"))
    private void launch(Entity owner, CallbackInfo ci) {
        ProtectionRuntime.projectileCreated((Projectile)(Object)this, owner);
    }
}
