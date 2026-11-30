package dev.hardrush.revival.mixin;

import dev.hardrush.revival.TotemLooting;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The attacker's Looting as vanilla's loot reads it: {@code enchanted_count_increase} and
 * {@code random_chance_with_enchanted_bonus} are this method's only callers. The rule is {@link TotemLooting}'s.
 */
@Mixin(EnchantmentHelper.class)
public abstract class TotemLootingMixin {
    @Inject(method = "getEnchantmentLevel(Lnet/minecraft/core/Holder;Lnet/minecraft/world/entity/LivingEntity;)I",
            at = @At("RETURN"), cancellable = true)
    private static void hardrush$totemLooting(Holder<Enchantment> enchantment, LivingEntity entity, CallbackInfoReturnable<Integer> cir) {
        int vanilla = cir.getReturnValueI();
        int level = TotemLooting.level(enchantment, entity, vanilla);
        if (level != vanilla) cir.setReturnValue(level);
    }
}
