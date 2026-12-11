package dev.rushorrot.monster.mixin;

import java.util.Map;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LivingEntity.class)
public interface MonsterLivingAccessor {
    @Invoker("detectEquipmentUpdates") void ror$detectEquipmentUpdates();
    @Invoker("collectEquipmentChanges") Map<EquipmentSlot, ItemStack> ror$collectEquipmentChanges(Map<EquipmentSlot, ItemStack> previous);
}
