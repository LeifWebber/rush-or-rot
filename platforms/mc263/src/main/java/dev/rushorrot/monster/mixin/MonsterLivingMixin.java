package dev.rushorrot.monster.mixin;
import dev.rushorrot.monster.MonsterRoles;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlocksAttacks;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(LivingEntity.class)
public abstract class MonsterLivingMixin {
    /**
     * A shield that blocks an arrow overdrawn long enough is disabled as an axe's blow disables it
     * (docs/plan/骷髅专武.md §4.4). Native blocking disables a shield only for a living direct attacker and never for a
     * projectile (LivingEntity.applyItemBlocking → Player.blockUsingItem → BlocksAttacks.disable), so the same
     * {@code BlocksAttacks.disable} runs here, right after the shield took the blocked damage; the arrow stays blocked.
     */
    @WrapOperation(method="applyItemBlocking", at=@At(value="INVOKE", target="Lnet/minecraft/world/item/component/BlocksAttacks;hurtBlockingItem(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/InteractionHand;F)V"))
    private void overdrawnShieldBreak(BlocksAttacks blocksAttacks, Level level, ItemStack blockingWith, LivingEntity user,
                                      InteractionHand hand, float damageBlocked, Operation<Void> original,
                                      @Local(argsOnly=true) ServerLevel serverLevel, @Local(argsOnly=true) DamageSource source) {
        original.call(blocksAttacks, level, blockingWith, user, hand, damageBlocked);
        if (damageBlocked > 0 && !blockingWith.isEmpty() && dev.rushorrot.monster.MonsterBow.breaksShield(source.getDirectEntity()))
            blocksAttacks.disable(serverLevel, user, dev.rushorrot.core.round.BowProfile.SHIELD_DISABLE_SECONDS, blockingWith);
    }
    @Inject(method="checkTotemDeathProtection", at=@At("HEAD"), cancellable=true)
    // A body without hands (a creeper) holds no totem; the name stays as docs/plan/复生图腾掉落.md cites it.
    private void noCreeperEquipmentProtection(DamageSource source, CallbackInfoReturnable<Boolean> callback) {
        if ((Object)this instanceof ServerPlayer player && MonsterRoles.handless(player)) callback.setReturnValue(false);
    }
    @Inject(method="addEffect(Lnet/minecraft/world/effect/MobEffectInstance;Lnet/minecraft/world/entity/Entity;)Z", at=@At("HEAD"), cancellable=true)
    private void ownEffects(MobEffectInstance effect, net.minecraft.world.entity.Entity source, CallbackInfoReturnable<Boolean> callback) {
        if ((Object)this instanceof ServerPlayer player && MonsterRoles.refusesForeignEffect(player, effect)) callback.setReturnValue(false);
    }
    @Inject(method="canBreatheUnderwater", at=@At("HEAD"), cancellable=true)
    private void undeadBreathing(CallbackInfoReturnable<Boolean> callback) {
        if ((Object)this instanceof ServerPlayer player && MonsterRoles.isUndead(player)) callback.setReturnValue(true);
    }
    @Inject(method="releaseUsingItem", at=@At("HEAD"), cancellable=true)
    private void roleBow(CallbackInfo callback) {
        // A witch potion is let go of natively, like anyone's.
        if ((Object)this instanceof ServerPlayer player && MonsterRoles.isMonster(player)
                && !dev.rushorrot.monster.MonsterPotions.drinking(player)) {
            MonsterRoles.releaseUsingItem(player); callback.cancel();
        }
    }
    @Inject(method="completeUsingItem", at=@At("HEAD"))
    private void witchPotion(CallbackInfo callback) {
        if ((Object)this instanceof ServerPlayer player && MonsterRoles.isMonster(player)) dev.rushorrot.monster.MonsterPotions.finishing(player);
    }
    @Inject(method="isInvertedHealAndHarm", at=@At("HEAD"), cancellable=true)
    private void undeadHealing(CallbackInfoReturnable<Boolean> callback) {
        if ((Object)this instanceof ServerPlayer player && MonsterRoles.isUndead(player)) callback.setReturnValue(true);
    }
    @Inject(method="canFreeze", at=@At("HEAD"), cancellable=true)
    private void nativeFreezing(CallbackInfoReturnable<Boolean> callback) {
        if ((Object)this instanceof ServerPlayer player && MonsterRoles.isMonster(player)) {
            var model = MonsterRoles.nativeModel(player);
            if (model != null) callback.setReturnValue(model.canFreeze());
        }
    }
    @Inject(method="canBeAffected", at=@At("HEAD"), cancellable=true)
    private void nativeEffects(MobEffectInstance effect, CallbackInfoReturnable<Boolean> callback) {
        if ((Object)this instanceof ServerPlayer player && MonsterRoles.isMonster(player)) {
            var model=MonsterRoles.nativeModel(player);
            if (model != null) callback.setReturnValue(model.canBeAffected(effect));
        }
    }
    @Inject(method="dropAllDeathLoot", at=@At("HEAD"), cancellable=true)
    private void noRoleLoot(ServerLevel level, DamageSource source, CallbackInfo callback) {
        var entity=(LivingEntity)(Object)this;
        if (MonsterRoles.isMonster(entity)) {
            MonsterRoles.dropRoleEquipment((ServerPlayer)entity,source);
            dev.rushorrot.monster.MonsterWorthRewards.slain((ServerPlayer)entity,source);
            callback.cancel();
        } else if (dev.rushorrot.monster.MonsterCompanions.isDismissing(entity)) callback.cancel();
    }
}
