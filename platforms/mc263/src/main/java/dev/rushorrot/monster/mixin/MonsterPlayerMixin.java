package dev.rushorrot.monster.mixin;

import dev.rushorrot.monster.MonsterBow;
import dev.rushorrot.monster.MonsterRoles;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Player.class)
public abstract class MonsterPlayerMixin {
    @Inject(method="tryToStartFallFlying", at=@At("HEAD"), cancellable=true)
    private void noPlayerGliding(CallbackInfoReturnable<Boolean> callback) {
        if (MonsterRoles.isMonster((Player)(Object)this)) callback.setReturnValue(false);
    }
    @Inject(method="hurtArmor", at=@At("HEAD"), cancellable=true)
    private void nativeArmorDurability(DamageSource source, float amount, CallbackInfo callback) {
        if (MonsterRoles.isMonster((Player)(Object)this)) callback.cancel();
    }
    @Inject(method="getHurtSound", at=@At("HEAD"), cancellable=true)
    private void nativeHurtSound(DamageSource source, CallbackInfoReturnable<SoundEvent> callback) {
        if ((Object)this instanceof ServerPlayer player) {
            var sound=MonsterRoles.hurtSound(player);
            if (sound!=null) callback.setReturnValue(sound);
        }
    }
    @Inject(method="getDeathSound", at=@At("HEAD"), cancellable=true)
    private void nativeDeathSound(CallbackInfoReturnable<SoundEvent> callback) {
        if ((Object)this instanceof ServerPlayer player) {
            var sound=MonsterRoles.deathSound(player);
            if (sound!=null) callback.setReturnValue(sound);
        }
    }
    /**
     * Caps a monster's bow arrow (MonsterBow.capArrowDamage) where vanilla 26.3's Player.hurtServer hands the
     * difficulty-scaled damage to the shared LivingEntity path, which then applies the shield, the invulnerability window
     * and armour.
     */
    @ModifyArg(method="hurtServer", at=@At(value="INVOKE", target="Lnet/minecraft/world/entity/Avatar;hurtServer(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z"), index=2)
    private float capBowArrow(ServerLevel level, DamageSource source, float damage) {
        return MonsterBow.capArrowDamage(source, damage);
    }
}
