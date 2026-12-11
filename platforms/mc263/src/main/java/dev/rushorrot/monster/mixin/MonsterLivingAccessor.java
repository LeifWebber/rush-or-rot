package dev.rushorrot.monster.mixin;

import java.util.Map;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LivingEntity.class)
public interface MonsterLivingAccessor {
    @Invoker("detectEquipmentUpdates") void ror$detectEquipmentUpdates();
    /** The living flags byte: bit 0 is "using an item", bit 1 its hand ({@code LocalPlayer.onSyncedDataUpdated}). */
    @Accessor("DATA_LIVING_ENTITY_FLAGS")
    static EntityDataAccessor<Byte> ror$livingFlags() { throw new AssertionError(); }
    @Invoker("collectEquipmentChanges") Map<EquipmentSlot, ItemStack> ror$collectEquipmentChanges(Map<EquipmentSlot, ItemStack> previous);
}
